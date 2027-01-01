package kelpline

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalTextApi::class)
val Sofia = FontFamily(
    listOf(400, 600, 700, 800).map {
        Font(R.font.sofia, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
    }
)

/** Text whose colour is asked for while drawing. One that `glides` passes by if it is too long, instead of being cut off. */
@Composable
fun Words(
    text: String, modifier: Modifier = Modifier, size: Int = 15, weight: Int = 400, lines: Int = 1,
    align: TextAlign = TextAlign.Start, glides: Boolean = false, color: (() -> Color)? = null,
) {
    val paint = LocalPaint.current
    BasicText(
        text, if (glides && paint.moves) modifier.basicMarquee(iterations = 3, repeatDelayMillis = 2500, initialDelayMillis = 2500) else modifier,
        style = TextStyle(
            fontFamily = if (size >= 20) paint.titleFont else paint.font, fontSize = size.sp, fontWeight = FontWeight(weight),
            lineHeight = (size * 1.3f).sp, textAlign = align,
        ),
        overflow = if (glides && paint.moves) TextOverflow.Clip else TextOverflow.Ellipsis, maxLines = lines,
        color = ColorProducer { color?.invoke() ?: paint.text },
    )
}

fun Paint.round(dp: Int): Shape = RoundedCornerShape((dp * corners).dp)

/** Can be pressed, and shows it. */
fun Modifier.press(shape: Shape = CircleShape, name: String? = null, held: (() -> Unit)? = null, pressed: () -> Unit) = composed {
    val paint = LocalPaint.current
    val touch = remember { MutableInteractionSource() }
    val down by touch.collectIsPressedAsState()
    val lit by animateFloatAsState(if (down) 1f else 0f, label = "press")
    // Nothing is cut off here, as the light of lyrics reaches further than their line.
    drawBehind { if (lit > 0f) drawOutline(shape.createOutline(size, layoutDirection, this), paint.wash(0.12f * lit)) }
        .then(if (name != null) Modifier.semantics { contentDescription = name } else Modifier)
        .combinedClickable(touch, null, role = Role.Button, onLongClick = held, onClick = pressed)
}

/** The dark ground with soft light in the song's colours, and what the look has on top of it. */
fun Modifier.lights(paint: Paint) = drawBehind {
    drawRect(paint.ground)
    val turn = paint.drift * 6.2831855f
    val (w, h) = size
    fun light(i: Int, x: Float, y: Float, far: Float) {
        val sway = Offset(kotlin.math.sin(turn + i * 1.7f) * w * 0.12f, kotlin.math.cos(turn + i * 2.3f) * h * 0.05f)
        val color = paint.light(i)
        val at = Offset(w * x, h * y) + sway
        drawRect(
            Brush.radialGradient(
                0f to color, 0.45f to color.copy(alpha = 0.55f), 1f to color.copy(alpha = 0f),
                center = at, radius = h * far,
            )
        )
    }
    light(0, 0.0f, 0.02f, 0.5f)
    light(1, 1.0f, 0.24f, 0.42f)
    light(2, 0.05f, 0.72f, 0.42f)
    light(3, 0.95f, 1.0f, 0.5f)
    backdrop(paint)
}

@Composable
fun Title(text: String, modifier: Modifier = Modifier, size: Int = 21) =
    Words(text, modifier.padding(horizontal = 18.dp, vertical = 10.dp).semantics { heading() }, (size * LocalPaint.current.titles).toInt(), 700, 2)

/** The title of a page that one goes back from. */
@Composable
fun Back(name: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    IconButton(Icons.back, "Back", Modifier.padding(start = 8.dp)) { App.it.back() }
    Title(name, Modifier.weight(1f), 26)
}

@Composable
fun IconButton(
    icon: Icon, name: String, modifier: Modifier = Modifier, side: Dp = 44.dp, glyph: Dp = 22.dp,
    on: Boolean = false, color: (() -> Color)? = null, pressed: () -> Unit,
) {
    val paint = LocalPaint.current
    Box(modifier.size(side).press(CircleShape, name, pressed = pressed).then(if (on) Modifier.semantics { stateDescription = "On" } else Modifier), Alignment.Center) {
        if (on) Box(Modifier.size(side - 6.dp).drawBehind { drawCircle(paint.accent.copy(alpha = 0.16f)) })
        Glyph(icon, side = glyph) { color?.invoke() ?: if (on) paint.accent else paint.text }
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(4.dp).drawBehind { drawCircle(paint.accent) })
    }
}

/** A button with words on it. The one for the main thing to do is filled. */
@Composable
fun TextButton(text: String, modifier: Modifier = Modifier, main: Boolean = false, icon: Icon? = null, pressed: () -> Unit) {
    val paint = LocalPaint.current
    val shape = paint.round(18)
    Row(
        modifier.height(48.dp).clip(shape)
            .then(if (main) Modifier.drawBehind { drawRect(Brush.horizontalGradient(listOf(paint.second, paint.accent))) } else Modifier.glass(paint, 18.dp))
            .press(shape, pressed = pressed).padding(horizontal = 20.dp),
        Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        val color = { if (main) paint.onAccent else paint.text }
        if (icon != null) Glyph(icon, side = 20.dp, color = color)
        Words(text, size = 16, weight = 700, color = color)
    }
}

@Composable
fun SongRow(song: Song, modifier: Modifier = Modifier, list: String? = null, number: Int? = null, pressed: () -> Unit) {
    val paint = LocalPaint.current
    val app = App.it
    val on = app.player.song?.uri == song.uri
    val shape = paint.round(14)
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp)
            .press(shape, held = { app.menu = song to list }) {
                if (app.player.canPlay(song)) pressed()
                else app.refuse(song)
            }.drawBehind {
                if (paint.lines) drawRect(paint.rule, Offset(10.dp.toPx(), size.height - 1.dp.toPx()), Size(size.width - 20.dp.toPx(), 1.dp.toPx()))
            }.padding(horizontal = 10.dp, vertical = if (paint.slim) 5.dp else if (paint.roomy) 12.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) Words("$number", Modifier.width(30.dp), 14, color = { paint.muted })
        else Cover(song.small, paint.round(9), Modifier.size(if (paint.slim) 40.dp else if (paint.roomy) 58.dp else 48.dp), Covers.SMALL)
        Column(Modifier.weight(1f).padding(start = if (number != null) 0.dp else 12.dp)) {
            val faint = if (app.player.canPlay(song)) 1f else 0.45f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Words(song.name, Modifier.weight(1f, fill = false), 16, 600, color = { (if (on) paint.accent else paint.text).copy(alpha = faint) })
                if (song.explicit) Explicit()
                // It also plays without internet.
                if (!song.isKept && app.here(song) != null) Glyph(Icons.save, Modifier.padding(start = 6.dp).semantics { contentDescription = "On this phone" }, 15.dp) { paint.accent }
            }
            Words(song.by, size = 14, color = { paint.muted.copy(alpha = faint) })
        }
        if (song.ms > 0) Words(clock(song.ms), Modifier.padding(horizontal = 6.dp), 13, color = { paint.muted })
        IconButton(Icons.dots, "More about ${song.name}", side = 40.dp, glyph = 20.dp, color = { paint.muted }) { app.menu = song to list }
    }
}

/** The place of a song that is still on its way from Spotify. It is as tall as the song will be. */
@Composable
fun Blank() {
    val paint = LocalPaint.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = if (paint.slim) 5.dp else if (paint.roomy) 12.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(if (paint.slim) 40.dp else if (paint.roomy) 58.dp else 48.dp).clip(paint.round(9)).drawBehind { drawRect(paint.raised) })
        Box(Modifier.padding(start = 12.dp).height(34.dp).width(190.dp).drawBehind {
            val round = CornerRadius(5.dp.toPx())
            drawRoundRect(paint.wash(0.09f), Offset(0f, 2.dp.toPx()), Size(size.width, 12.dp.toPx()), round)
            drawRoundRect(paint.wash(0.06f), Offset(0f, 21.dp.toPx()), Size(size.width * 0.6f, 10.dp.toPx()), round)
        })
    }
}

/** The mark of explicit songs. */
@Composable
fun Explicit() {
    val paint = LocalPaint.current
    Box(
        Modifier.padding(start = 7.dp).size(16.dp).drawBehind { drawRoundRect(paint.muted, cornerRadius = CornerRadius(4.dp.toPx()), style = Stroke(1.dp.toPx())) }
            .semantics { contentDescription = "Explicit" },
        Alignment.Center,
    ) { Words("E", size = 10, weight = 700, color = { paint.muted }) }
}

@Composable
fun TileView(tile: Tile, wide: Dp, modifier: Modifier = Modifier, pressed: () -> Unit) {
    val paint = LocalPaint.current
    val shape = if (tile.isArtist) CircleShape else paint.round(16)
    Column(modifier.width(wide).press(RoundedCornerShape(4.dp), pressed = pressed)) {
        Cover(tile.image, shape, Modifier.size(wide))
        val align = if (tile.isArtist) TextAlign.Center else TextAlign.Start
        Words(tile.name, Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp, end = 2.dp), 15, 600, align = align)
        if (tile.detail.isNotEmpty()) Words(tile.detail, Modifier.fillMaxWidth().padding(horizontal = 2.dp), 13, align = align, color = { paint.muted })
    }
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    val paint = LocalPaint.current
    Words(text, modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp), 15, lines = 6, align = TextAlign.Center, color = { paint.muted })
}

fun clock(ms: Long): String = (ms / 1000).let { "%d:%02d".format(it / 60, it % 60) }
