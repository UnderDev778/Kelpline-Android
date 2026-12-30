package kelpline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray

private class Wanted(val artist: String, val title: String) {
    /** The song that was found, or nothing. */
    var song by mutableStateOf<Song?>(null)
    var sure by mutableStateOf(true)
    var asked by mutableStateOf(false)
}

/** Makes a playlist from a list that was copied somewhere else. */
@Composable
fun PastePage() {
    val app = App.it
    val paint = LocalPaint.current
    val clipboard = LocalClipboardManager.current
    var text by rememberSaveable { mutableStateOf("") }
    val memory = LocalMemory.current
    val lines = remember(memory) { memory.keep("lines") { mutableStateListOf<Wanted>() } }
    var problem by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(text, again) {
        problem = null
        // Coming back finds what was found before.
        if (text == memory["text"]) return@LaunchedEffect
        memory["text"] = null
        lines.clear()
        if (text.isBlank()) return@LaunchedEffect
        delay(300)
        lines += (Core.call("read_list", "text" to text) as JSONArray).things().map { Wanted(it.optString("artist"), it.optString("title")) }
        try {
            for (line in lines.toList()) {
                var found = Core.thing("choose", "artist" to line.artist, "title" to line.title)
                while (found.has("wait")) {
                    delay(found.getLong("wait") * 1000)
                    found = Core.thing("choose", "artist" to line.artist, "title" to line.title)
                }
                line.song = found.optJSONObject("song")?.let(::songOf)
                line.sure = found.optBoolean("sure", true)
                line.asked = true
                delay(120)
            }
            memory["text"] = text
        } catch (e: Core.Problem) {
            problem = e.message
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("paste"), contentPadding = room()) {
        item { Back("Playlist from a list") }
        item { Words("Copy a list of songs anywhere, one in each line, such as “Artist - Title”. Kelpline finds them.", Modifier.padding(horizontal = 18.dp), 15, lines = 4, color = { paint.muted }) }
        item {
            Column(Modifier.padding(16.dp).glass(paint).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth().height(110.dp)) {
                    if (text.isEmpty()) Words("Your list", size = 15, color = { paint.muted })
                    BasicTextField(text, { text = it }, Modifier.fillMaxSize().testTag("list"), cursorBrush = SolidColor(paint.accent), textStyle = TextStyle(color = paint.text, fontSize = 15.sp, fontFamily = Sofia))
                }
                TextButton("Paste") { text = clipboard.getText()?.text.orEmpty() }
            }
        }
        if (lines.isNotEmpty()) {
            val done = lines.count { it.asked }
            val songs = lines.mapNotNull { it.song }.distinctBy { it.uri }
            item {
                val missing = lines.count { it.asked && it.song == null }
                Words(
                    if (done < lines.size && problem == null) "Looking for each song, $done of ${lines.size}." else "${songs.size} found" + if (missing > 0) ", $missing not found" else "",
                    Modifier.padding(horizontal = 18.dp, vertical = 6.dp), weight = 600,
                )
            }
            if (done == lines.size && songs.isNotEmpty()) item {
                NameField("Name of the playlist", "Create") { name ->
                    app.change("$name is ready") {
                        val new = tileOf(Core.thing("create", "name" to name))
                        Core.call("add_all", "uri" to new.uri, "uris" to JSONArray(songs.map { it.uri }))
                        app.back()
                        app.open(new)
                    }
                }
            }
            items(lines) { line ->
                val song = line.song
                if (song != null) SongRow(song) { app.player.play(listOf(song), 0, "Found") }
                else Words(listOf(line.artist, line.title).filter { it.isNotEmpty() }.joinToString(" - ") + if (line.asked) "  (not found)" else "", Modifier.padding(horizontal = 18.dp, vertical = 12.dp), 15, color = { paint.muted })
            }
        }
        problem?.let { why ->
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Note(why)
                    TextButton("Try again") { again++ }
                }
            }
        }
    }
}
