package kelpline

import android.content.ContentUris
import android.content.ContentValues
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Songs that are kept on this phone and play without internet: the user's own, those from
 * their PC, and music that is free to download. They are plain files in the phone's Music
 * folder, so other apps can play them too, and they stay when Kelpline goes.
 */
class Downloads(private val scope: CoroutineScope) {
    /** A song that is on its way, or waits for that. */
    class Coming(val song: Song) {
        /** From 0 to 1, and less than 0 while it waits. */
        var part by mutableFloatStateOf(-1f)
    }

    var coming by mutableStateOf<List<Coming>>(emptyList())
        private set
    /** The addresses of free songs that were kept since the app began. */
    var got by mutableStateOf<Set<String>>(emptySet())
        private set
    private var work: Job? = null

    /** The checks' copy has a folder of its own. */
    val folder by lazy { if (App.it.checking) "Kelpline check" else "Kelpline" }
    private val waiting by lazy { File(App.it.cacheDir, "coming").apply { mkdirs() } }
    private val resolver get() = App.it.contentResolver

    /** Downloads free songs, one after the other. */
    fun get(songs: List<Song>) {
        coming = coming + songs.filter { song -> song.uri !in got && coming.none { it.song.uri == song.uri } }.map(::Coming)
        if (work?.isActive != true) work = scope.launch { while (coming.isNotEmpty()) next(coming.first()) }
    }

    fun stop() {
        coming = emptyList()
        scope.launch { Core.call("fetch_stop") }
    }

    private suspend fun next(now: Coming) {
        val file = File(waiting, "free")
        now.part = 0f
        try {
            coroutineScope {
                val fetching = async { Core.call("fetch", "uri" to now.song.uri, "to" to file.path) }
                while (fetching.isActive) {
                    delay(250)
                    val way = Core.thing("fetching")
                    val whole = way.optLong("whole")
                    if (whole > 0) now.part = way.optLong("done") / whole.toFloat()
                }
                fetching.await()
            }
            val name = listOf(now.song.by, now.song.name).filter { it.isNotBlank() }.joinToString(" - ")
            keep(file, "$name.mp3")
            got = got + now.song.uri
            App.it.refresh()
        } catch (problem: Core.Problem) {
            // Nothing is said about what the user stopped.
            if (now in coming) App.it.said = "${now.song.name}: ${problem.message}"
        } finally {
            file.delete()
            coming = coming - now
        }
    }

    /** Copies files that the user has chosen. Returns how many are there now. */
    suspend fun copy(files: List<Uri>): Int = withContext(Dispatchers.IO) {
        files.count { from ->
            val about = resolver.query(from, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { row ->
                if (row.moveToFirst()) row.getString(0).orEmpty() to row.getLong(1) else null
            } ?: ("Song" to 0L)
            val name = about.first.ifEmpty { "Song" }.let { name ->
                if ('.' in name) name else "$name.${KINDS.entries.firstOrNull { it.value == resolver.getType(from) }?.key ?: "mp3"}"
            }
            try {
                resolver.openInputStream(from)?.use { write(it, name, about.second) } != null
            } catch (_: SecurityException) {
                throw Core.Problem("Android doesn't let Kelpline read $name.")
            } catch (e: IOException) {
                throw Core.Problem(why(e))
            } catch (e: RuntimeException) {
                // Phones have media services of their own, which say no in many ways.
                throw Core.Problem(why(e))
            }
        }
    }

    /** Takes a file that has come into the Music folder. */
    suspend fun keep(file: File, name: String) = withContext(Dispatchers.IO) {
        try {
            file.inputStream().use { write(it, name, file.length()) }
        } catch (e: IOException) {
            throw Core.Problem(why(e))
        } catch (e: RuntimeException) {
            throw Core.Problem(why(e))
        }
    }

    // Songs from the PC.

    private var door: Job? = null
    /** What has to be typed on the PC, while its page is open. */
    var address by mutableStateOf<String?>(null)
        private set
    var trouble by mutableStateOf<String?>(null)
        private set
    /** The song that is on its way from the PC, and how much of it is here. */
    var arriving by mutableStateOf<Pair<String, Float>?>(null)
        private set
    /** The names of those that have come since the page was opened. */
    var arrived by mutableStateOf<List<String>>(emptyList())
        private set

    /** Lets songs come from a PC in the same network, until `shut`. */
    fun open() {
        door?.cancel()
        // The one before puts away what has come, and only then is it the turn of the next.
        door = scope.launch { turn.withLock { listen() } }
    }

    private val turn = Mutex()

    private suspend fun listen() {
        trouble = null
        try {
            address = Core.call("door", "ip" to home().orEmpty(), "folder" to File(App.it.cacheDir, "door").path) as String
            while (true) {
                delay(500)
                // What has come whole is put away, even if the page is left meanwhile.
                val open = withContext(NonCancellable) {
                    val news = Core.thing("door_news")
                    arriving = news.optJSONObject("coming")?.let { it.optString("name") to it.optDouble("part").toFloat() }
                    put(news)
                    news.optBoolean("open")
                }
                if (!open) throw Core.Problem("Somebody tried many wrong addresses, so the page was closed.")
            }
        } catch (e: Core.Problem) {
            trouble = e.message
        } finally {
            address = null
            arriving = null
            withContext(NonCancellable) { put(Core.thing("door_shut")) }
        }
    }

    fun shut() {
        door?.cancel()
        arrived = emptyList()
    }

    private suspend fun put(news: JSONObject) {
        for (song in news.optJSONArray("songs").things()) {
            val file = File(song.getString("file"))
            try {
                keep(file, song.getString("name"))
                arrived = arrived + song.getString("name")
                App.it.refresh()
            } catch (e: Core.Problem) {
                App.it.said = "${song.getString("name")}: ${e.message}"
            }
            file.delete()
        }
    }

    private fun why(e: Exception) =
        if (App.it.filesDir.usableSpace < 20_000_000) "There is no room left on this phone." else "The song can't be kept: ${e.message}"

    private suspend fun write(from: InputStream, wanted: String, size: Long) {
        val name = wanted.map { if (it in "/\\:*?\"<>|" || it.isISOControl()) '-' else it }.joinToString("").takeLast(150)
        if (Build.VERSION.SDK_INT < 29) return writeOld(from, name)
        if (size > 0 && isThere(name, size)) return
        val about = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, KINDS[name.substringAfterLast('.').lowercase()] ?: "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$folder")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val new = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), about) ?: throw IOException("Android refuses it")
        try {
            (resolver.openOutputStream(new) ?: throw IOException("Android refuses it")).use { from.copyTo(it, 256 * 1024) }
            // Only now others see it, and Android reads the name of the song and its artist.
            resolver.update(new, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(new, null, null)
            throw e
        }
    }

    private fun isThere(name: String, size: Long): Boolean {
        val which = "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.SIZE} = ? AND ${MediaStore.Audio.Media.DATA} LIKE '%/Music/$folder/%'"
        val row = resolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID), which, arrayOf(name, "$size"), null)
        return row?.use { it.count > 0 } == true
    }

    /** Before Android 10 it is written by itself, and Android is told about it. */
    private suspend fun writeOld(from: InputStream, name: String) {
        @Suppress("DEPRECATION")
        val there = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), folder).apply { mkdirs() }
        val file = generateSequence(0) { it + 1 }.map { i -> File(there, if (i == 0) name else "$i $name") }.first { !it.exists() }
        try {
            file.outputStream().use { from.copyTo(it, 256 * 1024) }
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        suspendCancellableCoroutine { go -> MediaScannerConnection.scanFile(App.it, arrayOf(file.path), null) { _, _ -> if (go.isActive) go.resume(Unit) } }
    }

    /** Deletes a song from the phone. Android only allows it for what Kelpline put there. */
    fun delete(song: Song) = App.it.change("${song.name} is gone from this phone") {
        val gone = withContext(Dispatchers.IO) {
            try {
                resolver.delete(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, song.uri.substringAfterLast('/').toLong()), null, null)
            } catch (_: SecurityException) {
                0
            }
        }
        if (gone == 0) throw Core.Problem("Android doesn't let Kelpline delete this one. Your phone's Files app can, in Music, $folder.")
    }

    companion object {
        /** Songs by the endings of their names. */
        val KINDS = mapOf(
            "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "flac" to "audio/flac", "ogg" to "audio/ogg",
            "oga" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/x-wav",
        )

        /**
         * This phone's address in the network at home, or in the one that it makes itself. The
         * one that its mobile provider gives it is never used.
         */
        fun home(): String? = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { card -> HOME.indexOfFirst { card.name.startsWith(it) } }
            .filter { card -> HOME.any { card.name.startsWith(it) } }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress

        /** What Android calls Wi-Fi, its own hotspot, a cable to a router and one to a PC. */
        private val HOME = listOf("wlan", "swlan", "ap", "softap", "eth", "rndis", "usb", "ncm")
    }
}
