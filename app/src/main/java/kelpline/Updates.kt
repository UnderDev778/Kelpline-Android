package kelpline

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A version of Kelpline, with what its author wrote about it. */
class Version(val number: String, val notes: String, val page: String, val size: Long)

/**
 * Newer versions of Kelpline: looking for them, downloading and installing them. Android lets
 * a version only go over one that was signed with the same key, so that is looked at first.
 */
class Updates(private val app: App, private val kept: SharedPreferences) {
    enum class Step { Idle, Looking, Coming, Installing }

    /** The version that runs. */
    val number: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    var byItself by mutableStateOf(kept.getBoolean("updates", true))
        private set
    /** The newer version, once one was found. */
    var new by mutableStateOf<Version?>(null)
        private set
    var step by mutableStateOf(Step.Idle)
        private set
    /** How much of it is here, from 0 to 1. */
    var part by mutableFloatStateOf(0f)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    /** Whether it was looked for just now, and there is nothing newer. */
    var newest by mutableStateOf(false)
        private set
    /** The version that the user doesn't want to be asked about again. */
    var later by mutableStateOf(kept.getString("update_later", null))
        private set
    /** What came with this version, until the user has seen it. */
    var fresh by mutableStateOf<Version?>(null)
        private set

    private val folder = File(app.cacheDir, "update")
    /** The download that goes on. */
    private var work: Job? = null
    /** Android's question, if it came while nobody looked at Kelpline. It can only be shown then. */
    private var question: Intent? = null

    init {
        val before = kept.getString("version", null)
        if (before != number) {
            kept.edit().putString("version", number).putBoolean("update_waits", false).apply()
            if (before != null) fresh = kept.getString("update_notes", null)?.let(::JSONObject)?.takeIf { it.optString("number") == number }
                ?.let { Version(number, it.optString("notes"), it.optString("page"), 0) } ?: Version(number, "", "", 0)
            app.scope.launch(Dispatchers.IO) { folder.deleteRecursively() }
        }
    }

    fun byItself(to: Boolean) {
        byItself = to
        kept.edit().putBoolean("updates", to).apply()
    }

    fun later() {
        later = new?.number
        kept.edit().putString("update_later", later).apply()
    }

    fun seenNews() { fresh = null }

    /** The user looks at Kelpline, maybe coming back from Android's settings. */
    fun seen() {
        if (kept.getBoolean("update_waits", false)) {
            waits(false)
            if (!app.packageManager.canRequestPackageInstalls()) problem = MAY
            // Android may have ended Kelpline while its settings were open. What was downloaded is still there.
            else app.scope.launch { if (new == null) find(true); get() }
            return
        }
        question?.let { ask ->
            question = null
            return show(ask)
        }
        // Who closes Android's question without an answer comes back to the button. While Android
        // still works on it there is none.
        if (step == Step.Installing) app.scope.launch {
            do delay(2500) while (app.packageManager.packageInstaller.mySessions.any { it.isActive })
            if (step == Step.Installing) step = Step.Idle
        }
        val passed = System.currentTimeMillis() - kept.getLong("update_looked", 0)
        if (byItself && !app.checking && passed !in 0 until DAY) look(false)
    }

    private fun waits(to: Boolean) = kept.edit().putBoolean("update_waits", to).commit()

    fun look(byHand: Boolean = true) {
        if (step == Step.Idle) app.scope.launch { find(byHand) }
    }

    private suspend fun find(byHand: Boolean) {
        step = Step.Looking
        problem = null
        newest = false
        try {
            val found = Core.call("update", "version" to number) as? JSONObject
            kept.edit().putLong("update_looked", System.currentTimeMillis()).apply()
            new = found?.let { Version(it.getString("version"), it.optString("notes"), it.optString("page"), it.optLong("size")) }
            newest = new == null
        } catch (trouble: Core.Problem) {
            // Nobody asked for it, so nobody has to hear that it didn't work. It is tried again in an hour.
            if (byHand) problem = trouble.message
            else kept.edit().putLong("update_looked", System.currentTimeMillis() - DAY + HOUR).apply()
        } finally {
            step = Step.Idle
        }
    }

    /** Downloads the new version and gives it to Android. */
    fun get() {
        val wanted = new ?: return
        if (step != Step.Idle) return
        step = Step.Coming
        part = 0f
        problem = null
        work = app.scope.launch {
            try {
                val file = coroutineScope {
                    val coming = async { Core.call("update_fetch", "folder" to folder.path) as String }
                    while (coming.isActive) {
                        delay(200)
                        part = (Core.call("update_way") as Number).toFloat() / wanted.size.coerceAtLeast(1)
                    }
                    File(coming.await())
                }
                val told = JSONObject().put("number", wanted.number).put("notes", wanted.notes).put("page", wanted.page)
                kept.edit().putString("update_notes", told.toString()).apply()
                install(file)
            } catch (trouble: Core.Problem) {
                step = Step.Idle
                if (trouble.message != STOPPED) problem = trouble.message
            } catch (trouble: LinkageError) {
                // Something of this phone's own is missing. The button has to come back all the same.
                step = Step.Idle
                problem = "Android couldn't take the new version: ${trouble.message}"
            }
        }
    }

    /** Stops at once. A connection that hangs would only notice it much later. */
    fun stop() {
        if (step != Step.Coming) return
        work?.cancel()
        step = Step.Idle
        app.scope.launch { Core.call("update_stop") }
    }

    private suspend fun install(file: File) {
        if (!app.packageManager.canRequestPackageInstalls()) {
            // Android asks for this once. It goes on by itself when the user comes back.
            step = Step.Idle
            waits(true)
            val ask = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
            if (runCatching { app.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) problem = MAY
            return
        }
        step = Step.Installing
        // Android ends Kelpline for this, so the place in the song is kept now.
        app.player.keep()
        try {
            withContext(Dispatchers.IO) {
                check(file)
                give(file)
            }
        } catch (trouble: IOException) {
            throw Core.Problem("Android couldn't take the new version: ${trouble.message}")
        } catch (trouble: RuntimeException) {
            // Phones have installers of their own, which say no in many ways.
            throw Core.Problem("Android couldn't take the new version: ${trouble.message}")
        }
    }

    private fun check(file: File) {
        val there = app.packageManager.getPackageArchiveInfo(file.path, KEYS)
        if (there == null || there.packageName != app.packageName) {
            file.delete()
            throw Core.Problem("The new version is damaged. Try it again.")
        }
        val own = keysOf(app.packageManager.getPackageInfo(app.packageName, KEYS))
        val new = keysOf(there)
        // Some versions of Android don't tell the keys of a file. Then it finds out by itself.
        if (own.isNotEmpty() && new.isNotEmpty() && own.none { it in new }) throw Core.Problem(OTHER_KEY)
    }

    internal fun keysOf(info: PackageInfo): Set<String> {
        @Suppress("DEPRECATION") val old = info.signatures
        val all = if (Build.VERSION.SDK_INT < 28) old else info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory } ?: old
        return all.orEmpty().map { key -> MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    private fun give(file: File) {
        val installer = app.packageManager.packageInstaller
        // What was begun and never finished only takes up room.
        installer.mySessions.filterNot { it.isActive }.forEach { old -> runCatching { installer.abandonSession(old.sessionId) } }
        val how = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            // After the first time Android needn't ask again.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(how)
        installer.openSession(id).use { session ->
            session.openWrite("kelpline", 0, file.length()).use { to ->
                file.inputStream().use { it.copyTo(to, 256 * 1024) }
                session.fsync(to)
            }
            // Android writes its answer into it, so it can't be a fixed one.
            val open = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val answer = PendingIntent.getBroadcast(app, id, Intent(app, UpdateNews::class.java), PendingIntent.FLAG_UPDATE_CURRENT or open)
            session.commit(answer.intentSender)
        }
    }

    /** What Android says about installing it. */
    fun hear(news: Intent) {
        val status = news.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val ask = IntentCompat.getParcelableExtra(news, Intent.EXTRA_INTENT, Intent::class.java) ?: return
            return if (app.seen) show(ask) else question = ask
        }
        hear(status, news.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }

    private fun show(ask: Intent) {
        if (runCatching { app.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) hear(PackageInstaller.STATUS_FAILURE, null)
    }

    private fun hear(status: Int, words: String?) {
        step = Step.Idle
        problem = when (status) {
            PackageInstaller.STATUS_SUCCESS -> null
            // The user said no, and knows it.
            PackageInstaller.STATUS_FAILURE_ABORTED -> null
            PackageInstaller.STATUS_FAILURE_CONFLICT -> OTHER_KEY
            PackageInstaller.STATUS_FAILURE_STORAGE -> "There is no room left on this phone."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Something on this phone blocks installing it, maybe Play Protect."
            else -> "Android couldn't install it${words?.let { ": $it" }.orEmpty()}"
        }
    }

    internal companion object {
        const val HOUR = 60 * 60 * 1000L
        const val DAY = 24 * HOUR
        const val STOPPED = "Stopped."
        const val MAY = "Android has to let Kelpline install its own updates. Press the button again and switch that on."
        const val OTHER_KEY = "This version was signed with another key, so Android can't put it over this one. Save everything to a file in the settings, remove Kelpline, and install the new version from its page."
        // Before Android 14 some versions only look at the keys of a file for the older of the two.
        @Suppress("DEPRECATION")
        val KEYS = PackageManager.GET_SIGNATURES or if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
    }
}

/** Android's answers about an update. Only Android itself can send them. */
class UpdateNews : BroadcastReceiver() {
    override fun onReceive(context: Context, news: Intent) = App.it.updates.hear(news)
}

/** What is written about a version. It is made for GitHub, and only its headings and points are kept. */
@Composable
fun Notes(text: String, most: Int = Int.MAX_VALUE) {
    val paint = LocalPaint.current
    val lines = remember(text) {
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
            val plain = line.replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1").replace("**", "").replace("`", "")
            if (plain.startsWith("#")) plain.trimStart('#').trim() to true else plain.replace(Regex("^[-*] "), "•  ") to false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        lines.take(most).forEach { (line, heading) ->
            Words(line, Modifier.padding(top = if (heading) 6.dp else 0.dp), if (heading) 15 else 14, if (heading) 700 else 400, if (heading) 2 else 12, color = { if (heading) paint.text else paint.muted })
        }
    }
}

/** The newer version, with the one button for all of it. */
@Composable
fun UpdateCard(modifier: Modifier = Modifier, later: Boolean = false) {
    val updates = App.it.updates
    val paint = LocalPaint.current
    val context = LocalContext.current
    val new = updates.new ?: return
    var whole by remember(new.number) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.save) { paint.accent }
            Words("Kelpline ${new.number} is here", Modifier.weight(1f).padding(start = 12.dp), 17, 700)
            if (later) IconButton(Icons.close, "Not now", side = 36.dp, glyph = 18.dp, color = { paint.muted }) { updates.later() }
        }
        if (new.notes.isNotBlank()) {
            Notes(new.notes, if (whole) Int.MAX_VALUE else 3)
            if (!whole) Words("Read all of it", Modifier.press(paint.round(10)) { whole = true }.padding(vertical = 8.dp), 14, 600, color = { paint.accent })
        }
        updates.problem?.let { Words(it, size = 14, weight = 600, lines = 6, color = { paint.fault }) }
        when (updates.step) {
            Updates.Step.Coming -> Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 14.dp), Arrangement.spacedBy(8.dp)) {
                    Words("Downloading, ${(updates.part * 100).toInt().coerceIn(0, 100)} %", size = 14, color = { paint.muted })
                    Spacer(Modifier.fillMaxWidth().height(4.dp).drawBehind { line(paint, updates.part, 4.dp.toPx(), 0f) })
                }
                TextButton("Stop") { updates.stop() }
            }
            Updates.Step.Installing -> Words("Android installs it. Kelpline closes for that, and can be opened again right after.", size = 14, lines = 4, color = { paint.muted })
            else -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton("Update, ${"%.1f".format(new.size / 1e6)} MB", Modifier.weight(1f), main = true) { updates.get() }
                if (updates.problem != null) TextButton("Its page") { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(new.page))) }
            }
        }
    }
}

/** What is new in this version, right after it was installed. */
@Composable
fun FreshCard(modifier: Modifier = Modifier) {
    val paint = LocalPaint.current
    val updates = App.it.updates
    val fresh = updates.fresh ?: return
    var whole by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.check) { paint.accent }
            Words("This is Kelpline ${fresh.number} now", Modifier.weight(1f).padding(start = 12.dp), 17, 700)
            IconButton(Icons.close, "Close", side = 36.dp, glyph = 18.dp, color = { paint.muted }) { updates.seenNews() }
        }
        if (fresh.notes.isNotBlank()) {
            Notes(fresh.notes, if (whole) Int.MAX_VALUE else 4)
            if (!whole) Words("Read all of it", Modifier.press(paint.round(10)) { whole = true }.padding(vertical = 8.dp), 14, 600, color = { paint.accent })
        }
    }
}

/** The settings for it, on the page about Kelpline. */
@Composable
fun UpdatesPart() {
    val updates = App.it.updates
    val paint = LocalPaint.current
    UpdateCard(Modifier.padding(horizontal = 16.dp, vertical = 7.dp))
    Card {
        Switch("Look for new versions", updates.byItself, "Once a day, when you open Kelpline. It asks GitHub, and tells it nothing about you.") { updates.byItself(it) }
        Row(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            TextButton(if (updates.step == Updates.Step.Looking) "Looking…" else "Look now") { updates.look() }
            if (updates.new == null) (updates.problem ?: if (updates.newest) "You have the newest version." else null)?.let { told ->
                Words(told, Modifier.weight(1f), 14, lines = 4, color = { if (updates.problem != null) paint.fault else paint.muted })
            }
        }
    }
}
