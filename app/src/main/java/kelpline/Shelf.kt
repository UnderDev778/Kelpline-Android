package kelpline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

/**
 * What the pages read from the user's account, kept for the times without internet: playlists,
 * liked songs, albums and the home page. Only names and addresses are in it, and never music.
 */
object Shelf {
    /** Nobody wants to see last year's list. */
    private const val OLDEST = 60L * 24 * 60 * 60 * 1000
    private lateinit var folder: File

    fun begin(context: Context) {
        folder = File(context.noBackupFilesDir, "shelf")
    }

    /** Asks as `Core.call` does. Without internet the answer from the last time has to do. */
    suspend fun call(what: String, vararg with: Pair<String, Any?>): Any? {
        val app = App.it
        val file = File(folder, mark("$what ${JSONObject(with.toMap())}"))
        // The account is only missing because Spotify can't be reached, so the library without one is the wrong one.
        if (app.absent) read(file)?.let { return it }
        return try {
            val own = app.account != null
            Core.call(what, *with).also { if (own && it != null) write(file, it) }
        } catch (problem: Core.Problem) {
            read(file)?.takeIf { app.offline && app.signedIn } ?: throw problem
        }
    }

    suspend fun thing(what: String, vararg with: Pair<String, Any?>) = call(what, *with) as JSONObject

    private fun mark(text: String) = MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private suspend fun read(file: File): Any? = withContext(Dispatchers.IO) {
        runCatching { if (file.exists()) JSONTokener(file.readText()).nextValue() else null }.getOrNull()
    }

    private suspend fun write(file: File, what: Any) = withContext(Dispatchers.IO) {
        // Without it there is only less to see without internet.
        runCatching {
            folder.mkdirs()
            val new = File(folder, "${file.name}.${System.nanoTime()}.new")
            new.writeText(what.toString())
            new.renameTo(file)
        }
    }

    /** Throws away what wasn't read for a long time. */
    fun tidy() {
        val now = System.currentTimeMillis()
        folder.listFiles().orEmpty().filter { now - it.lastModified() > OLDEST }.forEach { it.delete() }
    }

    /** It belongs to an account, and goes with it. */
    fun forget() {
        folder.deleteRecursively()
    }
}

/** Tells whether the phone has internet, now and whenever that changes. It comes on a thread of its own. */
fun watchInternet(context: Context, tell: (Boolean) -> Unit) {
    val service = context.getSystemService(ConnectivityManager::class.java)
    fun has(network: Network?) = service.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    tell(has(service.activeNetwork))
    service.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = tell(true)
        override fun onLost(network: Network) = tell(false)
    })
}
