package kelpline

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** The pages of the settings, besides those that are found elsewhere as well. */
enum class Part(val word: String, val about: String, val icon: Icon) {
    Themes("Themes", "Ready-made looks that change the whole app", Icons.star),
    Colours("Colours", "From the song, or your own", Icons.palette),
    Background("Background", "Light, stars, a horizon and more", Icons.picture),
    Song("The song and its bar", "Records, tapes, the line and where it all is", Icons.disc),
    Shapes("Panels, lists and text", "Glass, corners, letters and sizes", Icons.panels),
    Kept("Your looks", "Keep them, and share them with your PC", Icons.heart),
    Playing("Playing", "Explicit songs, a timer, and what never plays", Icons.play),
    Words("Lyrics", "When the words light up", Icons.lyrics),
    Everything("Save everything", "Lists, looks and settings in one file", Icons.save),
    About("About and updates", "New versions, privacy and where things come from", Icons.about),
}

/** Something that can be looked for in the settings, with other words for it. */
private class Find(val name: String, val also: String, val place: Place)

private val FINDER: List<Find> = buildList {
    fun on(part: Part, vararg all: Pair<String, String>) = all.forEach { (name, also) -> add(Find(name, "$also ${part.word}", Place.Options(part))) }
    add(Find("Your account", "log in out sign spotify premium connect password", Place.Account))
    add(Find("More ways to log in", "client id code browser developer", Place.Account))
    add(Find("Equaliser", "bass treble sound bands preset boost", Place.Sound))
    add(Find("Extra volume", "louder loud quiet amplifier boost", Place.Sound))
    add(Find("Downloads", "offline internet save files pc computer copy free", Place.Downloads))
    add(Find("Copy from my PC", "computer transfer wifi files", Place.Door))
    add(Find("Free music", "download archive creative commons", Place.Free))
    add(Find("Music on this phone", "files own mp3 local", Place.Files))
    add(Find("Playlist from a list", "paste import text", Place.Paste))
    add(Find("Play on another device", "speaker television computer connect", Place.Devices))
    on(Part.Themes, "Themes" to "look skin style design ready")
    on(
        Part.Colours, "Colours" to "color own hue rainbow song cover", "Light or dark" to "mode white black bright night day",
        "Strength of the colours" to "saturation vivid pale color", "Which of them" to "cover single contrast opposites prism blend",
    )
    on(
        Part.Background, "Background" to "backdrop wallpaper stars horizon rays waves dots light", "Glow" to "bright light",
        "Movement" to "animation motion still calm battery", "Moves while nothing plays" to "drift always animation",
    )
    on(
        Part.Song, "The cover" to "record vinyl turntable photo frame polaroid tape cassette", "The line of the song" to "seek bar wave blocks thin progress",
        "Where the song is" to "player bar bottom top beside mini", "Large covers" to "big size",
    )
    on(
        Part.Shapes, "Panels" to "glass solid lines transparent see-through", "Round corners" to "radius square", "Lines around panels" to "border edge",
        "Hard shadows" to "shadow comic", "Lists" to "rows compact roomy height", "Lines between songs" to "separator divider",
        "Text" to "font letters typewriter serif", "Titles" to "font size large small heading", "Text colour" to "ink tinted",
    )
    on(Part.Kept, "Your looks" to "save keep share copy paste export import")
    on(
        Part.Playing, "Every song as loud as the others" to "replaygain normalise volume loudness level quiet", "Explicit songs" to "skip clean swearing", "Stop the music later" to "sleep timer night alarm",
        "Never played" to "block hide ban artist song",
    )
    on(Part.Words, "Earlier or later words" to "delay offset sync timing karaoke")
    on(Part.Everything, "Save everything to a file" to "backup export copy new phone pc", "Bring it back from a file" to "restore import backup")
    on(Part.About, "Updates" to "new version download install upgrade ota", "About Kelpline" to "version privacy licence open source data")
}

/** The front page of the settings. Everything that can be set is one page further, or two. */
@Composable
fun LookPage() {
    val app = App.it
    val paint = LocalPaint.current
    var text by rememberSaveable { mutableStateOf("") }
    val words = text.lowercase().split(' ').filter { it.isNotBlank() }
    LazyColumn(Modifier.fillMaxSize().testTag("look"), contentPadding = room()) {
        item { Title("Settings", size = 28) }
        item { SearchField(text, "Find a setting") { text = it } }
        if (words.isNotEmpty()) {
            val found = FINDER.filter { one -> words.all { it in one.name.lowercase() || it in one.also.lowercase() } }
            if (found.isEmpty()) item { Note("There is no setting for “$text”.") }
            items(found, { it.name }) { one ->
                val page = when (val place = one.place) {
                    is Place.Options -> place.part.icon to place.part.word
                    Place.Account -> Icons.person to "Account"
                    Place.Sound -> Icons.equaliser to "Equaliser"
                    Place.Devices -> Icons.devices to "Devices"
                    else -> Icons.save to "Music"
                }
                Entry(page.first, one.name, page.second) { app.go(one.place) }
            }
            return@LazyColumn
        }
        item { Me() }
        item {
            Group("Sound") {
                Go(Icons.equaliser, "Equaliser and volume", if (!app.sound.on) "Off" else app.sound.name ?: "Your own") { app.go(Place.Sound) }
                Go(Part.Playing)
                Go(Part.Words)
            }
        }
        item {
            Group("Look") {
                Go(Part.Themes, nameOf(paint.to.look.optString("skin", "kelp")))
                listOf(Part.Colours, Part.Background, Part.Song, Part.Shapes).forEach { Go(it) }
                Go(Part.Kept, when (val many = app.savedLooks.size) { 0 -> Part.Kept.about; 1 -> "One is kept"; else -> "$many are kept" })
            }
        }
        item {
            Group("Music") {
                Go(Icons.save, "Downloads", "Songs that play without internet") { app.go(Place.Downloads) }
                Go(Icons.files, "On this phone", "Your own music files") { app.go(Place.Files) }
                Go(Icons.enqueue, "Playlist from a list", "Copied from anywhere") { app.go(Place.Paste) }
            }
        }
        item {
            Group("Kelpline") {
                Go(Part.Everything)
                Go(Part.About, app.updates.new?.let { "Version ${it.number} is here" } ?: Part.About.about)
            }
        }
    }
}

fun nameOf(skin: String) = skin.replaceFirstChar { it.uppercase() }

/** Whose account it is, on top of the settings. */
@Composable
private fun Me() {
    val app = App.it
    val paint = LocalPaint.current
    val person = app.account
    if (person == null) return AccountCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().glass(paint).press(paint.round(20)) { app.go(Place.Account) }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (person.image != null) Cover(person.image, CircleShape, Modifier.size(52.dp), Covers.SMALL)
        else Box(Modifier.size(52.dp).drawBehind { drawCircle(paint.accent.copy(alpha = 0.25f)) }, Alignment.Center) { Glyph(Icons.person, side = 26.dp) { paint.accent } }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Words(person.name, size = 19, weight = 700)
            Words(if (app.freeAccount) "Spotify Free, which can't play here" else "Your Spotify account", size = 14, color = { paint.muted })
        }
        Glyph(Icons.onward, side = 20.dp) { paint.muted }
    }
}

/** Settings that belong together, on one panel. */
@Composable
private fun Group(name: String?, content: @Composable () -> Unit) {
    val paint = LocalPaint.current
    Column {
        if (name != null) Words(name, Modifier.padding(start = 28.dp, top = 16.dp, bottom = 6.dp).semantics { heading() }, 14, 700, color = { paint.accent })
        else Spacer(Modifier.height(16.dp))
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().glass(paint).padding(vertical = 6.dp)) { content() }
    }
}

@Composable
private fun Go(part: Part, now: String = part.about) = Go(part.icon, part.word, now) { App.it.go(Place.Options(part)) }

@Composable
private fun Go(icon: Icon, name: String, now: String, pressed: () -> Unit) {
    val paint = LocalPaint.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).press(paint.round(14), pressed = pressed).padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon) { paint.accent }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Words(name, size = 17, weight = 600)
            Words(now, size = 14, color = { paint.muted })
        }
        Glyph(Icons.onward, side = 18.dp) { paint.muted }
    }
}

/** One page of the settings. */
@Composable
fun OptionsPage(part: Part) {
    val app = App.it
    LaunchedEffect(Unit) { if (part == Part.Themes) app.showLooks() }
    LazyColumn(Modifier.fillMaxSize().testTag("options"), contentPadding = room()) {
        item { Back(part.word) }
        when (part) {
            Part.Themes -> themes(app.looks)
            Part.Colours -> item { ColourPart() }
            Part.Background -> item { BackgroundPart() }
            Part.Song -> item { SongPart() }
            Part.Shapes -> item { ShapesPart() }
            Part.Kept -> item { KeptPart() }
            Part.Playing -> item { PlayingPart() }
            Part.Words -> item { WordsPart() }
            Part.Everything -> item { BackupPart() }
            Part.About -> {
                item { UpdatesPart() }
                item { AboutPart() }
            }
        }
    }
}

/** A panel with settings on it. */
@Composable
fun Card(content: @Composable () -> Unit) =
    Column(Modifier.padding(horizontal = 16.dp, vertical = 7.dp).fillMaxWidth().glass(LocalPaint.current).padding(vertical = 10.dp)) { content() }

/** A setting with a few answers, of which one is on. */
@Composable
fun <T> Choose(name: String, answers: List<Pair<String, T>>, now: T, about: String? = null, change: (T) -> Unit) {
    val paint = LocalPaint.current
    Column(Modifier.padding(vertical = 8.dp)) {
        Words(name, Modifier.padding(horizontal = 18.dp), 16, 600)
        if (about != null) Words(about, Modifier.padding(start = 18.dp, end = 18.dp, top = 2.dp), 14, lines = 4, color = { paint.muted })
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp)) {
            answers.forEach { (word, answer) -> Chip(word, answer == now) { change(answer) } }
        }
    }
}

@Composable
fun Chip(word: String, on: Boolean, pressed: () -> Unit) {
    val paint = LocalPaint.current
    Box(
        Modifier.height(40.dp).clip(paint.round(14)).drawBehind { drawRect(if (on) paint.accent else paint.wash(0.08f)) }
            .press(paint.round(14), pressed = pressed).padding(horizontal = 15.dp).semantics { selected = on },
        Alignment.Center,
    ) { Words(word, size = 14, weight = 600, color = { if (on) paint.onAccent else paint.text }) }
}

/** A setting that is on or off. */
@Composable
fun Switch(name: String, on: Boolean, about: String? = null, change: (Boolean) -> Unit) {
    val paint = LocalPaint.current
    val lit by animateFloatAsState(if (on) 1f else 0f, label = "switch")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).press(paint.round(14)) { change(!on) }.semantics { toggleableState = ToggleableState(on) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Words(name, size = 16, weight = 600, lines = 2)
            if (about != null) Words(about, size = 14, lines = 4, color = { paint.muted })
        }
        Box(Modifier.size(50.dp, 30.dp).drawBehind {
            val round = CornerRadius(size.height / 2 * paint.corners.coerceAtMost(1f))
            drawRoundRect(lerp(paint.wash(0.16f), paint.accent, lit), cornerRadius = round)
            val side = size.height - 8.dp.toPx()
            val x = 4.dp.toPx() + (size.width - size.height) * lit
            drawRoundRect(lerp(paint.text, paint.onAccent, lit), Offset(x, 4.dp.toPx()), Size(side, side), CornerRadius(side / 2 * paint.corners.coerceAtMost(1f)))
        })
    }
}

/** A setting that is a number. It changes once it is let go. */
@Composable
fun Slider(name: String, value: Int, range: IntRange, track: List<Color>? = null, shown: (Int) -> String = { "$it" }, change: (Int) -> Unit) {
    val paint = LocalPaint.current
    var held by remember { mutableStateOf<Int?>(null) }
    val now = held ?: value
    val go by rememberUpdatedState(change)
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row { Words(name, Modifier.weight(1f), 16, 600); Words(shown(now), size = 15, color = { paint.muted }) }
        Box(
            Modifier.fillMaxWidth().height(38.dp).semantics {
                contentDescription = name
                progressBarRangeInfo = ProgressBarRangeInfo(now.toFloat(), range.first.toFloat()..range.last.toFloat())
                setProgress { to -> go(to.toInt().coerceIn(range)); true }
            }.pointerInput(range) {
                fun at(x: Float) = (range.first + (x / size.width).coerceIn(0f, 1f) * (range.last - range.first)).roundToInt()
                detectHorizontalDragGestures(onDragEnd = { held?.let(go); held = null }, onDragCancel = { held = null }) { touch, _ -> held = at(touch.position.x) }
            }.pointerInput(range) {
                detectTapGestures { go((range.first + it.x / size.width * (range.last - range.first)).roundToInt().coerceIn(range)) }
            }.drawBehind {
                val part = (now - range.first) / (range.last - range.first).toFloat()
                if (track == null) return@drawBehind line(paint, part, 5.dp.toPx(), 9.dp.toPx())
                val thick = 10.dp.toPx()
                drawRoundRect(Brush.horizontalGradient(track), Offset(0f, (size.height - thick) / 2), Size(size.width, thick), CornerRadius(thick / 2))
                drawCircle(Color.White, 11.dp.toPx(), Offset((size.width * part).coerceIn(11.dp.toPx(), size.width - 11.dp.toPx()), size.height / 2))
            }
        )
    }
}

@Composable
private fun PlayingPart() {
    val app = App.it
    val paint = LocalPaint.current
    Column {
        Card { Switch("Every song as loud as the others", app.even, "For your own files that say how loud they are, as many do. Loud ones are turned down.") { app.even(it) } }
        Card { Switch("Skip explicit songs", app.skipExplicit, "Songs that you press yourself always play.") { app.skipExplicit(it) } }
        Card {
            val times = listOf("Off" to 0, "15 minutes" to 15, "30 minutes" to 30, "45 minutes" to 45, "An hour" to 60, "After this song" to -1)
            Choose("Stop the music later", times, app.player.stopping) { app.player.stopLater(it) }
        }
        Card {
            Words("Never played", Modifier.padding(horizontal = 18.dp, vertical = 8.dp), 16, 600)
            if (app.never.isEmpty()) Words("Hold a song anywhere to never play it or its artist again. It is then listed here.", Modifier.padding(start = 18.dp, end = 18.dp, bottom = 8.dp), 14, lines = 3, color = { paint.muted })
            app.never.forEach { (uri, name) ->
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(name, Modifier.weight(1f), 16)
                    IconButton(Icons.close, "Play $name again", side = 40.dp, glyph = 18.dp, color = { paint.muted }) { app.neverPlay(uri, null) }
                }
            }
        }
    }
}

@Composable
private fun WordsPart() {
    val app = App.it
    val paint = LocalPaint.current
    Card {
        Slider("Earlier or later words", app.wordsEarly / 100, -30..30, shown = { if (it == 0) "On time" else "%.1f s %s".format(abs(it) / 10f, if (it > 0) "earlier" else "later") }) { app.time(it * 100) }
        Words("Bluetooth headphones play a little late. If the words light up too early for you, make them later.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), 14, lines = 4, color = { paint.muted })
        if (app.wordsEarly != 0) TextButton("On time", Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) { app.time(0) }
    }
}

@Composable
private fun AboutPart() {
    val app = App.it
    val paint = LocalPaint.current
    Card {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
            Words("Kelpline ${app.updates.number} for Android", size = 18, weight = 700)
            Words("Open source, and nothing is collected about you.", size = 15, lines = 3)
            Words("Your account and your playlists come from Spotify. The words of songs come from LRCLIB. Search and suggestions without an account come from the open catalogues of Apple and ListenBrainz, and free music from the Internet Archive.", size = 14, lines = 8, color = { paint.muted })
            Words("Kelpline is not made or approved by Spotify.", size = 14, lines = 2, color = { paint.muted })
        }
    }
}
