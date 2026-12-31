package kelpline

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** How large such a file may be. Thousands of songs need a few megabytes. */
private const val MOST = 64 * 1024 * 1024

/**
 * Everything that is only on this phone, in one file: playlists, liked songs, looks, sounds and
 * settings. The Windows app reads and writes the same. The sign-in is never in it.
 */
object Backup {
    suspend fun save(to: Uri) = App.it.run {
        val all = taken().put("library", Core.call("library"))
        withContext(Dispatchers.IO) {
            try {
                (contentResolver.openOutputStream(to, "wt") ?: throw IOException("Android refuses it")).use { it.write(all.toString().toByteArray()) }
            } catch (e: Exception) {
                throw Core.Problem("The file couldn't be written: ${e.message}")
            }
        }
    }

    /** Returns what has come, in words. */
    suspend fun bring(from: Uri): String = App.it.run {
        val text = withContext(Dispatchers.IO) {
            try {
                (contentResolver.openInputStream(from) ?: throw IOException("Android refuses it")).use { file ->
                    file.readNBytesOrFewer(MOST + 1).also { if (it.size > MOST) throw IOException("it is too large") }.decodeToString()
                }
            } catch (e: Exception) {
                throw Core.Problem("The file couldn't be read: ${e.message}")
            }
        }
        val all = try { JSONObject(text) } catch (_: JSONException) { JSONObject() }
        if (all.optInt("kelpline") < 1) throw Core.Problem("This isn't a file that Kelpline has saved.")
        // Songs on this phone only come back if they are still there.
        val here = JSONArray(files().map { it.uri })
        val came = Core.thing("take_in", "library" to (all.optJSONObject("library") ?: JSONObject()), "files" to here)
        try {
            take(all)
        } catch (_: JSONException) {
            throw Core.Problem("A part of this file is damaged. Your music is back, but not all of your settings.")
        }
        val (songs, lists) = came.getInt("songs") to came.getInt("lists")
        if (songs + lists == 0) "Your settings are back. All of your music was here already."
        else "Your settings are back, with ${many(songs, "liked song")} and ${many(lists, "playlist")}."
    }

    private fun many(count: Int, what: String) = if (count == 1) "one $what" else "$count ${what}s"

    private fun java.io.InputStream.readNBytesOrFewer(most: Int): ByteArray {
        val all = java.io.ByteArrayOutputStream()
        val piece = ByteArray(64 * 1024)
        while (all.size() < most) {
            val n = read(piece, 0, minOf(piece.size, most - all.size()))
            if (n < 0) break
            all.write(piece, 0, n)
        }
        return all.toByteArray()
    }
}

@Composable
fun BackupPart() {
    val app = App.it
    val paint = LocalPaint.current
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { to ->
        if (to != null) app.change("Everything is in that file now") { Backup.save(to) }
    }
    val bring = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from ->
        if (from != null) app.change { app.said = Backup.bring(from) }
    }
    Card {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
            Words("One file with your playlists and liked songs in Kelpline, your looks, sounds and settings. Keep it somewhere else, or open it in Kelpline on another phone or your PC.", size = 15, lines = 6, color = { paint.muted })
            TextButton("Save everything to a file", Modifier.fillMaxWidth(), main = true, icon = Icons.save) { save.launch("Kelpline ${LocalDate.now()}.json") }
            TextButton("Bring it back from a file", Modifier.fillMaxWidth(), icon = Icons.files) { bring.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            Words("Songs and playlists that are here stay, and the settings become those of the file. Your sign-in with Spotify is never in it, and neither are your music files.", size = 14, lines = 4, color = { paint.muted })
        }
    }
}
