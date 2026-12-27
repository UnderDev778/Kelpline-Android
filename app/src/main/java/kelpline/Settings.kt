package kelpline

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/** Look, sound, account and everything else that can be set. */
@Composable
fun LookPage() {
    val app = App.it
    val paint = LocalPaint.current
    LaunchedEffect(Unit) { app.showLooks() }
    LazyColumn(Modifier.fillMaxSize().testTag("look"), contentPadding = room()) {
        item { Title("Settings", size = 28) }
        item { AccountCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        item { Entry(Icons.equaliser, "Equaliser", if (app.sound.on) "On" else "Bass boost, extra volume and more") { app.go(Place.Sound) } }
        item { Title("Look") }
        items(app.looks.chunked(3)) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp)) {
                row.forEach { (skin, colours) -> Skin(skin, colours, Modifier.weight(1f)) }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        item { Colour() }
        item { Shapes() }
        item { SavedLooks() }
        item { Title("Never played") }
        item {
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().glass(paint).padding(vertical = 10.dp)) {
                Choose("Explicit songs", listOf("Play them, as always" to false, "Skip them" to true), app.skipExplicit) { app.skipExplicit(it) }
                if (app.never.isEmpty()) Words("Hold a song to never play it or its artist again.", Modifier.padding(horizontal = 18.dp, vertical = 8.dp), 14, lines = 3, color = { paint.muted })
                app.never.forEach { (uri, name) ->
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Words(name, Modifier.weight(1f), 16)
                        IconButton(Icons.close, "Play $name again", side = 40.dp, glyph = 18.dp, color = { paint.muted }) { app.neverPlay(uri, null) }
                    }
                }
            }
        }
        item { Title("About") }
        item {
            Column(Modifier.padding(horizontal = 16.dp).glass(paint).padding(18.dp), Arrangement.spacedBy(8.dp)) {
                Words("Kelpline 0.1 for Android", weight = 700)
                Words("Open source, and nothing is collected. The words of songs come from LRCLIB, and search and suggestions without an account from Apple's and ListenBrainz' open catalogues.", size = 14, lines = 6, color = { paint.muted })
                Words("Kelpline is not made or approved by Spotify.", size = 14, lines = 2, color = { paint.muted })
            }
        }
    }
}

/** A few answers, of which one is on. */
@Composable
private fun <T> Choose(name: String, answers: List<Pair<String, T>>, now: T, change: (T) -> Unit) {
    val paint = LocalPaint.current
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Words(name, Modifier.padding(bottom = 8.dp), weight = 600)
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            answers.forEach { (word, answer) ->
                val on = answer == now
                Box(
                    Modifier.height(38.dp).clip(paint.round(14)).drawBehind { drawRect(if (on) paint.accent else paint.wash(0.08f)) }
                        .press(paint.round(14)) { change(answer) }.padding(horizontal = 15.dp),
                    Alignment.Center,
                ) { Words(word, size = 14, weight = 600, color = { if (on) paint.onAccent else paint.text }) }
            }
        }
    }
}

@Composable
private fun Colour() {
    val app = App.it
    val paint = LocalPaint.current
    val worn = paint.to.look
    val own = worn.optString("colours") == "own"
    Column(Modifier.padding(16.dp).glass(paint).padding(vertical = 10.dp)) {
        Choose("Colours", listOf("From the song" to false, "My own" to true), own) { app.wear { put("colours", if (it) "own" else "song") } }
        if (own) {
            Slider("Exact colour", worn.optInt("hue"), 0..359, RAINBOW) { app.wear { put("hue", it) } }
            Slider("How far apart the colours are", worn.optInt("spread"), 0..90) { app.wear { put("spread", it) } }
        } else {
            Choose("Which of them", listOf("The cover's" to "cover", "Only one" to "single", "Opposites" to "contrast", "All around" to "prism"), worn.optString("blend")) { app.wear { put("blend", it) } }
        }
        Choose("Background", listOf("Dark" to "dark", "Light" to "light"), worn.optString("mode")) { app.wear { put("mode", it) } }
        Slider("Glow", worn.optInt("glow", 100), 0..100) { app.wear { put("glow", it) } }
        Slider("Strength", worn.optInt("strength", 100), 0..160) { app.wear { put("strength", it) } }
    }
}

private val RAINBOW = List(7) { Color.hsv(it * 60f % 360f, 0.55f, 0.95f) }

@Composable
private fun Shapes() {
    val app = App.it
    val paint = LocalPaint.current
    val worn = paint.to.look
    val fonts = listOf("Sofia" to "sofia", "Phone" to "segoe", "Serif" to "georgia", "Typewriter" to "consolas")
    fun known(font: String) = if (font == "bahnschrift" || font == "verdana") "segoe" else font
    Column(Modifier.padding(horizontal = 16.dp).glass(paint).padding(vertical = 10.dp)) {
        Choose("Panels", listOf("Glass" to "glass", "Solid" to "solid", "Only lines" to "bare"), worn.optString("surface")) { app.wear { put("surface", it) } }
        Slider("Round corners", worn.optInt("corners", 70), 0..150) { app.wear { put("corners", it) } }
        Slider("Lines", worn.optInt("border", 10), 0..40) { app.wear { put("border", it) } }
        Choose("Lists", listOf("Normal" to "normal", "Compact" to "compact"), if (paint.slim) "compact" else "normal") { app.wear { put("rows", it) } }
        Choose("Text", fonts, known(worn.optString("font"))) { app.wear { put("font", it) } }
        Choose("Titles", fonts, known(worn.optString("title_font"))) { app.wear { put("title_font", it) } }
        Choose("Text colour", listOf("Plain" to "plain", "With the song's colour" to "tinted"), worn.optString("ink")) { app.wear { put("ink", it) } }
    }
}

/** Looks can be kept, and go to and from the PC as text. */
@Composable
private fun SavedLooks() {
    val app = App.it
    val paint = LocalPaint.current
    val clipboard = LocalClipboardManager.current
    Column(Modifier.padding(16.dp).glass(paint).padding(vertical = 14.dp)) {
        Words("Your looks", Modifier.padding(horizontal = 18.dp), 17, 700)
        app.savedLooks.forEach { (name, look) ->
            Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(name, Modifier.weight(1f).press(paint.round(12)) { app.wearWhole(look) }.padding(10.dp), 16)
                IconButton(Icons.close, "Forget $name", side = 40.dp, glyph = 18.dp, color = { paint.muted }) { app.forgetLook(name) }
            }
        }
        NameField("Name of this look", "Keep") { app.saveLook(it); app.said = "Kept" }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(10.dp)) {
            TextButton("Copy it", icon = Icons.enqueue) {
                app.change("Copied. Paste it in Kelpline on the PC or send it to a friend.") { clipboard.setText(AnnotatedString(Core.call("look_text", "look" to paint.to.look) as String)) }
            }
            TextButton("Paste one") {
                val text = clipboard.getText()?.text.orEmpty()
                app.change { app.wearWhole(Core.thing("look_read", "text" to text)) }
            }
        }
    }
}

@Composable
private fun Skin(skin: String, colours: Colours, modifier: Modifier) {
    val app = App.it
    val paint = LocalPaint.current
    val on = app.look.optString("skin", "kelp") == skin
    val small = remember(colours) { Paint(colours) }
    Column(modifier.press(paint.round(16), "Look $skin") { app.wear { keys().asSequence().toList().forEach(::remove); put("skin", skin) } }) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.82f).clip(paint.round(16)).lights(small).drawBehind {
                val step = 4.dp.toPx()
                val round = CornerRadius(5.dp.toPx() * small.corners)
                drawRoundRect(small.wash(0.12f), Offset(step * 2, step * 2), Size(size.width - step * 4, size.height * 0.52f), round)
                drawRoundRect(small.sheet.copy(alpha = 0.7f), Offset(step * 2, size.height * 0.72f), Size(size.width - step * 4, size.height * 0.2f), round)
                drawRoundRect(Brush.horizontalGradient(listOf(small.second, small.accent)), Offset(step * 4, size.height * 0.81f), Size(size.width * 0.5f, step), CornerRadius(step))
                drawRoundRect(small.text, Offset(step * 4, step * 4), Size(size.width * 0.4f, step), CornerRadius(step))
                drawRoundRect(small.muted, Offset(step * 4, step * 6), Size(size.width * 0.26f, step * 0.8f), CornerRadius(step))
                if (on) drawRoundRect(paint.accent, cornerRadius = CornerRadius(16.dp.toPx() * paint.corners), style = Stroke(5.dp.toPx()))
            }
        )
        Words(skin.replaceFirstChar { it.uppercase() }, Modifier.padding(6.dp), 14, if (on) 700 else 400, color = { if (on) paint.accent else paint.text })
    }
}

@Composable
private fun Slider(name: String, value: Int, range: IntRange, track: List<Color>? = null, change: (Int) -> Unit) {
    val paint = LocalPaint.current
    var held by remember { mutableStateOf<Int?>(null) }
    val shown = held ?: value
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row { Words(name, Modifier.weight(1f), weight = 600); Words("$shown", color = { paint.muted }) }
        Box(
            Modifier.fillMaxWidth().height(34.dp).pointerInput(range) {
                fun at(x: Float) = (range.first + (x / size.width).coerceIn(0f, 1f) * (range.last - range.first)).toInt()
                detectHorizontalDragGestures(
                    onDragEnd = { held?.let(change); held = null }, onDragCancel = { held = null },
                ) { touch, _ -> held = at(touch.position.x) }
            }.pointerInput(range) {
                detectTapGestures { change((range.first + it.x / size.width * (range.last - range.first)).toInt()) }
            }.drawBehind {
                val part = (shown - range.first) / (range.last - range.first).toFloat()
                if (track == null) return@drawBehind line(paint, part, 5.dp.toPx(), 8.dp.toPx())
                val thick = 8.dp.toPx()
                drawRoundRect(Brush.horizontalGradient(track), Offset(0f, (size.height - thick) / 2), Size(size.width, thick), CornerRadius(thick / 2))
                drawCircle(Color.White, 10.dp.toPx(), Offset((size.width * part).coerceIn(10.dp.toPx(), size.width - 10.dp.toPx()), size.height / 2))
            }
        )
    }
}

/** Ten bands and what is ready-made, the same as in the Windows app. */
@Composable
fun SoundPage() {
    val app = App.it
    val sound = app.sound
    val paint = LocalPaint.current
    val curves by produceState<List<Pair<String, List<Int>>>>(emptyList()) {
        val all = Core.call("curves") as JSONArray
        value = List(all.length()) { i ->
            val curve = all.getJSONArray(i)
            val bands = curve.getJSONArray(1)
            curve.getString(0) to List(bands.length()) { bands.getInt(it) }
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("sound"), contentPadding = room()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(Icons.back, "Back", Modifier.padding(start = 8.dp)) { app.back() }
                Title("Equaliser", Modifier.weight(1f), 26)
                TextButton(if (sound.on) "On" else "Off", Modifier.padding(end = 16.dp), main = sound.on) { sound.turn(!sound.on) }
            }
        }
        if (!sound.possible) return@LazyColumn item { Note("This needs Android 9 or newer.") }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                curves.forEach { (name, bands) ->
                    val on = sound.on && bands == sound.bands
                    Box(
                        Modifier.height(40.dp).clip(paint.round(14)).drawBehind { drawRect(if (on) paint.accent else paint.wash(0.08f)) }
                            .press(paint.round(14)) { sound.choose(bands) }.padding(horizontal = 16.dp),
                        Alignment.Center,
                    ) { Words(name, size = 15, weight = 600, color = { if (on) paint.onAccent else paint.text }) }
                }
            }
        }
        item {
            Row(Modifier.padding(16.dp, 6.dp).fillMaxWidth().glass(paint).padding(horizontal = 8.dp, vertical = 14.dp)) {
                Sound.PITCHES.forEachIndexed { i, pitch -> Band(pitch, sound.bands[i], sound.on, Modifier.weight(1f)) { sound.band(i, it) } }
            }
        }
        item {
            Column(Modifier.padding(16.dp, 8.dp).glass(paint).padding(vertical = 10.dp)) {
                Slider("Extra volume in percent", sound.volume, 100..Sound.MOST) { sound.louder(it) }
                Words("Past 100 it gets louder than the song was made. Turn the phone down first, as this can hurt your ears.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), 14, lines = 4, color = { paint.muted })
            }
        }
        item { Note(sound.problem ?: "While a song from Spotify plays, this changes the sound of the whole phone. It stops together with the music.") }
    }
}

/** One slider of the equaliser, from 12 decibels less to 12 more. */
@Composable
private fun Band(pitch: Int, value: Int, on: Boolean, modifier: Modifier, change: (Int) -> Unit) {
    val paint = LocalPaint.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Words(if (value > 0) "+$value" else "$value", size = 12, weight = 600, color = { if (on) paint.text else paint.muted })
        Box(
            Modifier.fillMaxWidth().height(190.dp).pointerInput(Unit) {
                fun at(y: Float) = (12 - (y / size.height).coerceIn(0f, 1f) * 24).let { kotlin.math.round(it).toInt() }
                detectVerticalDragGestures { touch, _ -> touch.consume(); change(at(touch.position.y)) }
            }.pointerInput(Unit) {
                detectTapGestures { change(kotlin.math.round(12 - it.y / size.height * 24).toInt()) }
            }.drawBehind {
                val x = size.width / 2
                val knob = 8.dp.toPx()
                val room = size.height - 2 * knob
                val y = knob + room * (12 - value) / 24f
                val zero = knob + room / 2
                val thick = 5.dp.toPx()
                val round = CornerRadius(thick / 2)
                drawRoundRect(paint.wash(0.14f), Offset(x - thick / 2, knob), Size(thick, room), round)
                val color = if (on) paint.accent else paint.muted
                drawRoundRect(color, Offset(x - thick / 2, minOf(y, zero)), Size(thick, kotlin.math.abs(y - zero)), round)
                drawCircle(color, knob, Offset(x, y))
            }
        )
        Words(if (pitch < 1000) "$pitch" else "${pitch / 1000}k", size = 12, color = { paint.muted }, align = TextAlign.Center)
    }
}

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
    val lines = remember { mutableStateListOf<Wanted>() }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        lines.clear()
        problem = null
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
        } catch (e: Core.Problem) {
            problem = e.message
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("paste"), contentPadding = room()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(Icons.back, "Back", Modifier.padding(start = 8.dp)) { app.back() }
                Title("Playlist from a list", size = 26)
            }
        }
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
        problem?.let { why -> item { Note(why) } }
    }
}
