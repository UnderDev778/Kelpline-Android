package kelpline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/** The ready-made looks: first those that are built differently, then those in other colours. */
fun LazyListScope.themes(all: List<Pair<String, Colours>>) {
    fun isBuilt(look: JSONObject) = look.optString("stand") != "plain" || look.optString("backdrop") != "light" || look.optString("line") != "bar"
    val (built, plain) = all.partition { (_, colours) -> isBuilt(colours.look) }
    fun some(title: String, about: String, looks: List<Pair<String, Colours>>) {
        if (looks.isEmpty()) return
        item(title) {
            Title(title)
            Words(about, Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp), 14, lines = 3, color = { App.it.paint.muted })
        }
        items(looks.chunked(2), { it.first().first }) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp)) {
                row.forEach { (skin, colours) -> Theme(skin, colours, Modifier.weight(1f)) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    some("Built differently", "Records, tapes, stars and other shapes, with bars and lists of their own.", built)
    some("In other colours", "Most of them take the colours of the song.", plain)
}

/** A look as a small picture of the song's page, which shows what it changes. */
@Composable
private fun Theme(skin: String, colours: Colours, modifier: Modifier) {
    val app = App.it
    val paint = LocalPaint.current
    val on = app.look.optString("skin", "kelp") == skin
    val small = remember(colours) { Paint(colours).apply { time = 9f; turned = 0.6f } }
    Column(modifier.press(paint.round(18), "Look ${nameOf(skin)}") { app.wear { keys().asSequence().toList().forEach(::remove); put("skin", skin) } }) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.78f).clip(paint.round(18)).lights(small).drawBehind {
            preview(small)
            if (on) drawRoundRect(paint.accent, cornerRadius = CornerRadius(18.dp.toPx() * paint.corners), style = Stroke(6.dp.toPx()))
        })
        Row(Modifier.padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(nameOf(skin), Modifier.weight(1f), TextStyle(fontFamily = small.titleFont, fontSize = 16.sp, fontWeight = FontWeight(if (on) 800 else 600)), color = { if (on) paint.accent else paint.text })
            if (on) Glyph(Icons.check, side = 18.dp) { paint.accent }
        }
    }
}

private fun DrawScope.preview(small: Paint) {
    val dp = size.width / 100
    fun round(by: Float) = CornerRadius(by * dp * small.corners)
    fun art(at: Offset, side: Float) = drawRoundRect(Brush.linearGradient(listOf(small.accent, small.second), at, at + Offset(side, side)), at, Size(side, side), round(3f))
    val top = if (small.player == "top") 22f else 9f
    if (small.player == "top") {
        drawRoundRect(small.sheet, Offset(5 * dp, 6 * dp), Size(90 * dp, 12 * dp), round(6f))
        art(Offset(8 * dp, 8.5f * dp), 7 * dp)
        drawRoundRect(small.text, Offset(19 * dp, 11 * dp), Size(30 * dp, 2 * dp), round(1f))
    }
    val big = if (small.big) 60f else 50f
    when (small.stand) {
        "record" -> {
            record(small, Offset((50 + big * 0.24f) * dp, (top + big / 2) * dp), big * 0.42f * dp, small.turned)
            art(Offset((50 - big * 0.62f) * dp, (top + big * 0.06f) * dp), big * 0.88f * dp)
        }
        "frame" -> {
            drawRoundRect(Color(0xFFF8F5EE), Offset((50 - big / 2) * dp, top * dp), Size(big * dp, big * 1.12f * dp), CornerRadius(1.5f * dp))
            art(Offset((50 - big / 2 + 4) * dp, (top + 4) * dp), (big - 8) * dp)
        }
        "tape" -> {
            art(Offset((50 - big * 0.36f) * dp, top * dp), big * 0.72f * dp)
            translate((50 - 24) * dp, (top + big * 0.78f) * dp) { inset(0f, 0f, size.width - 48 * dp, size.height - 19 * dp) { tape(small, small.turned, 0.3f) } }
        }
        else -> art(Offset((50 - big / 2) * dp, top * dp), big * dp)
    }
    val under = top + big * 1.12f + 7
    val tall = 2.6f * small.titles
    drawRoundRect(small.text, Offset(12 * dp, under * dp), Size(38 * small.titles * dp, tall * dp), round(1.5f))
    drawRoundRect(small.muted, Offset(12 * dp, (under + 5) * dp), Size(26 * dp, 2 * dp), round(1f))
    // Its line, a little coarser than it is.
    translate(12 * dp, (under + 8) * dp) {
        inset(0f, 0f, size.width - 76 * dp, size.height - 10 * dp) {
            when (small.line) {
                "wave" -> { val heights = outline("a small one", 26); for (i in 0 until 26) drawRect(if (i < 12) small.accent else small.wash(0.2f), Offset(i * 2.92f * dp, 5 * dp * (1 - heights[i])), Size(1.7f * dp, 10 * dp * heights[i])) }
                "blocks" -> for (i in 0 until 12) drawRoundRect(if (i < 6) small.accent else small.wash(0.2f), Offset(i * 6.4f * dp, 3 * dp), Size(4.8f * dp, 4 * dp), round(1f))
                "thin" -> line(small, 0.45f, 0.8f * dp, 1.8f * dp)
                else -> line(small, 0.45f, 2.2f * dp, 3f * dp)
            }
        }
    }
    // The bar with the tabs: a pill of glass, or attached to the edge.
    val bottom = size.height
    if (small.surface == "glass") {
        val wide = if (small.player == "floating") 62f else 84f
        drawRoundRect(small.wash(0.16f), Offset(8 * dp, bottom - 17 * dp), Size(wide * dp, 11 * dp), CornerRadius(6 * dp * small.corners))
        if (small.player == "floating") drawRoundRect(small.wash(0.16f), Offset(74 * dp, bottom - 17 * dp), Size(18 * dp, 11 * dp), CornerRadius(6 * dp * small.corners))
    } else {
        drawRect(small.sheet, Offset(0f, bottom - 13 * dp), Size(size.width, 13 * dp))
        drawRect(small.rule, Offset(0f, bottom - 13 * dp), Size(size.width, 0.8f * dp))
    }
    for (i in 0 until 4) {
        val wide = if (small.surface == "glass") (if (small.player == "floating") 62f else 84f) else 100f
        val from = if (small.surface == "glass") 8f else 0f
        val y = bottom - (if (small.surface == "glass") 11.5f else 6.5f) * dp
        drawCircle(if (i == 0) small.accent else small.muted, 1.8f * dp, Offset((from + wide * (i + 0.5f) / 4) * dp, y))
    }
}

private val RAINBOW = List(7) { Color.hsv(it * 60f % 360f, 0.55f, 0.95f) }

@Composable
fun ColourPart() {
    val app = App.it
    val worn = LocalPaint.current.to.look
    val own = worn.optString("colours") == "own"
    Card {
        Choose("Colours", listOf("From the song" to false, "My own" to true), own) { app.wear { put("colours", if (it) "own" else "song") } }
        if (own) {
            Slider("Exact colour", worn.optInt("hue"), 0..359, RAINBOW) { app.wear { put("hue", it) } }
            Slider("How far apart the colours are", worn.optInt("spread"), 0..90) { app.wear { put("spread", it) } }
        } else {
            Choose("Which of them", listOf("The cover's" to "cover", "Only one" to "single", "Opposites" to "contrast", "All around" to "prism"), worn.optString("blend")) { app.wear { put("blend", it) } }
        }
        Slider("Strength of the colours", worn.optInt("strength", 100), 0..160) { app.wear { put("strength", it) } }
        Choose("Light or dark", listOf("Dark" to "dark", "Light" to "light"), worn.optString("mode")) { app.wear { put("mode", it) } }
    }
}

@Composable
fun BackgroundPart() {
    val app = App.it
    val worn = LocalPaint.current.to.look
    Column {
        Card {
            Choose(
                "Background", listOf("Light" to "light", "Stars" to "stars", "Horizon" to "horizon", "Rays" to "rays", "Waves" to "waves", "Dots" to "dots"),
                worn.optString("backdrop"), "It is drawn behind every page, in the colours of the look.",
            ) { app.wear { put("backdrop", it) } }
            Slider("Glow", worn.optInt("glow", 100), 0..100) { app.wear { put("glow", it) } }
        }
        Card {
            Switch("Movement", worn.optString("movement", "full") == "full", "The background moves with the music, and glass shines with the phone. Off saves a little battery.") { app.wear { put("movement", if (it) "full" else "calm") } }
            Switch("Moves while nothing plays", worn.optBoolean("always_drift")) { app.wear { put("always_drift", it) } }
        }
    }
}

@Composable
fun SongPart() {
    val app = App.it
    val worn = LocalPaint.current.to.look
    Card {
        Choose("The cover", listOf("Plain" to "plain", "Record" to "record", "Photo" to "frame", "Tape" to "tape"), worn.optString("stand"), "On the page of the song. Records and tapes turn while it plays.") { app.wear { put("stand", it) } }
        Choose("The line of the song", listOf("Bar" to "bar", "Wave" to "wave", "Blocks" to "blocks", "Thin" to "thin"), worn.optString("line"), "Each song has a wave of its own. It is made up, not measured.") { app.wear { put("line", it) } }
        Choose("Where the song is", listOf("Above the tabs" to "docked", "Beside them" to "floating", "On top" to "top"), worn.optString("player"), "While you look at other pages.") { app.wear { put("player", it) } }
        Switch("Large covers", worn.optBoolean("big_card"), "On the page of the song, and on the home page.") { app.wear { put("big_card", it) } }
    }
}

@Composable
fun ShapesPart() {
    val app = App.it
    val paint = LocalPaint.current
    val worn = paint.to.look
    val fonts = listOf("Sofia" to "sofia", "Phone" to "segoe", "Serif" to "georgia", "Typewriter" to "consolas")
    fun known(font: String) = if (font == "bahnschrift" || font == "verdana") "segoe" else font
    Column {
        Card {
            Choose("Panels", listOf("Glass" to "glass", "Solid" to "solid", "Only lines" to "bare"), worn.optString("surface"), "With glass the bars float, and bend what is behind them. The others lie at the edge.") { app.wear { put("surface", it) } }
            Slider("Round corners", worn.optInt("corners", 70), 0..150) { app.wear { put("corners", it) } }
            Slider("Lines around panels", worn.optInt("border", 10), 0..40) { app.wear { put("border", it) } }
            if (paint.surface == "solid") Switch("Hard shadows", paint.hard, "As in a comic.") { app.wear { put("shadow", if (it) "hard" else "soft") } }
        }
        Card {
            Choose("Lists", listOf("Compact" to "compact", "Normal" to "normal", "Roomy" to "roomy"), if (paint.slim) "compact" else if (paint.roomy) "roomy" else "normal") { app.wear { put("rows", it) } }
            Switch("Lines between songs", paint.lines) { app.wear { put("row_lines", it) } }
        }
        Card {
            Choose("Text", fonts, known(worn.optString("font"))) { app.wear { put("font", it) } }
            Choose("Titles", fonts, known(worn.optString("title_font"))) { app.wear { put("title_font", it) } }
            Choose("Size of titles", listOf("Small" to "small", "Normal" to "normal", "Large" to "large"), worn.optString("titles")) { app.wear { put("titles", it) } }
            Choose("Text colour", listOf("Plain" to "plain", "With the song's colour" to "tinted"), worn.optString("ink")) { app.wear { put("ink", it) } }
        }
    }
}

/** Looks can be kept, and go to and from the PC as text. */
@Composable
fun KeptPart() {
    val app = App.it
    val paint = LocalPaint.current
    val clipboard = LocalClipboardManager.current
    Column {
        Card {
            if (app.savedLooks.isEmpty()) Words("Give the look you have now a name, and you can come back to it.", Modifier.padding(horizontal = 18.dp, vertical = 8.dp), 15, lines = 3, color = { paint.muted })
            app.savedLooks.forEach { (name, look) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(name, Modifier.weight(1f).press(paint.round(12)) { app.wearWhole(look) }.padding(10.dp), 16, 600)
                    IconButton(Icons.close, "Forget $name", side = 40.dp, glyph = 18.dp, color = { paint.muted }) { app.forgetLook(name) }
                }
            }
            NameField("Name of this look", "Keep") { app.saveLook(it); app.said = "Kept" }
        }
        Card {
            Words("To and from your PC", Modifier.padding(horizontal = 18.dp, vertical = 6.dp), 16, 600)
            Words("A look can be copied as text. Kelpline on the PC understands it, and so does a friend's.", Modifier.padding(horizontal = 18.dp), 14, lines = 3, color = { paint.muted })
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp)) {
                TextButton("Copy this look", icon = Icons.enqueue) {
                    app.change("Copied. Paste it in Kelpline on the PC or send it to a friend.") { clipboard.setText(AnnotatedString(Core.call("look_text", "look" to paint.to.look) as String)) }
                }
                TextButton("Paste one") {
                    val text = clipboard.getText()?.text.orEmpty()
                    app.change { app.wearWhole(Core.thing("look_read", "text" to text)) }
                }
            }
        }
    }
}
