package kelpline

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A line drawing in a box of 20 by 20, the same as in the Windows app. */
class Icon(
    shape: String,
    val filled: Boolean = false,
    val width: Float = 1.5f,
    val round: Boolean = false,
) {
    val path by lazy { PathParser().parsePathString(shape).toPath() }
}

object Icons {
    val files = Icon("M3.5 15.5v-11h4.6l1.6 2h6.8v9zM8.4 13.4a1.2 1.2 0 1 0 0-.01M9.6 13.2V9.4l2.8-.6")
    val home = Icon("M3.5 9.5L10 4l6.5 5.5M5.5 8.5V16h3.2v-4.2h2.6V16h3.2V8.5")
    val devices = Icon("M3 4.5h9.5v7H3zM2 14.5h8M13 8.5h4v8h-4zM15 14.2v.1")
    val phone = Icon("M6 3h8v14H6zM9.5 14.8h1")
    val speaker = Icon("M3.5 8v4h2.7l4 3.3V4.7L6.2 8zM13 7.6a3.6 3.6 0 0 1 0 4.8M15.2 5.4a6.6 6.6 0 0 1 0 9.2")
    val down = Icon("M5.5 8l4.5 4.5L14.5 8")
    val onward = Icon("M8 5.5l4.5 4.5L8 14.5")
    val check = Icon("M4.5 10.5l3.4 3.4 7.6-7.8")
    val lyrics = Icon("M4 5h12M4 8.5h7M4 12h12M4 15.5h5")
    val minus = Icon("M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM6.8 10h6.4")
    val play = Icon("M6 4v12l9-6z", filled = true)
    val pause = Icon("M6.5 4.5v11M13.5 4.5v11")
    val shuffle = Icon("M3 6h3l7 8h3M3 14h3l2-2.3M11 8.3L13 6h3M14.5 4L17 6l-2.5 2M14.5 12l2.5 2-2.5 2")
    val repeat = Icon("M4 11V6h11M13 3.5L15.5 6 13 8.5M16 9v5H5M7 11.5L4.5 14 7 16.5")
    val repeatOne = Icon("M4 11V6h11M13 3.5L15.5 6 13 8.5M16 9v5H5M7 11.5L4.5 14 7 16.5M10 9v2.5")
    val previous = Icon("M4.5 4.5v11M15 5v10l-7-5z")
    val next = Icon("M15.5 4.5v11M5 5v10l7-5z")
    val search = Icon("M8.5 3a5.5 5.5 0 1 0 0 11 5.5 5.5 0 0 0 0-11zM12.7 12.7L17 17")
    val back = Icon("M12 4.5L6.5 10l5.5 5.5")
    val settings = Icon("M4 6h5M13 6h3M4 14h3M11 14h5M11 4v4M9 12v4")
    val queue = Icon("M4 5.5h12M4 10h7M4 14.5h5M14 9.5v7l3.5-3.5z")
    val heart = Icon("M10 16.5L3.8 10.2a3.8 3.8 0 0 1 5.4-5.4l.8.9.8-.9a3.8 3.8 0 0 1 5.4 5.4z")
    val heartFull = Icon("M10 16.5L3.8 10.2a3.8 3.8 0 0 1 5.4-5.4l.8.9.8-.9a3.8 3.8 0 0 1 5.4 5.4z", filled = true)
    val dots = Icon("M4.5 10h.01M10 10h.01M15.5 10h.01", width = 2.4f, round = true)
    val add = Icon("M10 4.5v11M4.5 10h11")
    val plus = Icon("M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM10 6.8v6.4M6.8 10h6.4")
    val kept = Icon("M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM6.9 10.2l2.2 2.2 4.1-4.4")
    val person = Icon("M10 3.5a3.2 3.2 0 1 0 0 6.4 3.2 3.2 0 0 0 0-6.4zM4 16.5c.6-3 3-4.4 6-4.4s5.4 1.4 6 4.4")
    val disc = Icon("M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM10 8.4a1.6 1.6 0 1 0 0 3.2 1.6 1.6 0 0 0 0-3.2z")
    val link = Icon("M8.5 11.5l3-3M9 6l1.8-1.8a3.5 3.5 0 0 1 5 5L14 11M11 14l-1.8 1.8a3.5 3.5 0 0 1-5-5L6 9")
    val note = Icon("M8 15.2V5l7-1.5v10.2M8 15.2a2 2 0 1 1-4 0 2 2 0 0 1 4 0zM15 13.7a2 2 0 1 1-4 0 2 2 0 0 1 4 0z")
    val grip = Icon("M4.5 7.5h11M4.5 12.5h11")
    val enqueue = Icon("M4 5.5h12M4 10h6M4 14.5h5M14 9.5v7M10.5 13h7")
    val star = Icon("M10 3.2l2 4.4 4.8.5-3.6 3.2 1 4.7L10 13.6 5.8 16l1-4.7L3.2 8.1 8 7.6z")
    val leave = Icon("M8.5 4H4v12h4.5M8.5 10H16M13 7l3 3-3 3")
    val out = Icon("M11 4h5v5M16 4l-7 7M13 11.5V16H4V7h4.5")
    val close = Icon("M5.5 5.5l9 9M14.5 5.5l-9 9")
    val equaliser = Icon("M5 3.5v5M5 12.5v4M10 3.5v8M10 15.5v1M15 3.5v2M15 9.5v7M3.2 10.5h3.6M8.2 13.5h3.6M13.2 7.5h3.6")
    val television = Icon("M2.5 5.5h15v9.5h-15zM6.5 17.5h7M7 2.5l3 3 3-3")
    val loudspeaker = Icon("M5 2.5h10v15H5zM10 9.3a2.7 2.7 0 1 0 0 5.4 2.7 2.7 0 0 0 0-5.4zM10 5.6v.1")
    val computer = Icon("M3 4.5h14v9H3zM7.5 16.5h5M10 13.5v3")
    val save = Icon("M10 3v9.5M6 8.8l4 4 4-4M4 16.5h12")
    val palette = Icon("M10 3a7 7 0 1 0 0 14c1.3 0 1.7-.9 1.2-1.8-.6-1.1 0-2.2 1.3-2.2H15a2 2 0 0 0 2-2.2C16.6 6 13.7 3 10 3zM6.3 9.5v.1M8.6 6.3v.1M12.4 6.5v.1")
    val picture = Icon("M3 4.5h14v11H3zM3 13l4-4 3.5 3.5 2-2L17 14.5M13 7.6v.1")
    val panels = Icon("M3 4h14v5H3zM3 12h6v4H3zM12 12h5v4h-5z")
    val about = Icon("M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM10 9.2v4.3M10 6.4v.1")
    val clock = Icon("M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM10 6v4.3l3 1.8")
    val bin = Icon("M4 5.5h12M8 5.5V3.5h4v2M5.5 5.5l.7 11h7.6l.7-11M8.5 8.5v5M11.5 8.5v5")
    val block = Icon("M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM5.2 5.2l9.6 9.6")
}

/** The colour is asked for while drawing, so that it can change without a new layout. */
@Composable
fun Glyph(icon: Icon, modifier: Modifier = Modifier, side: Dp = 22.dp, color: () -> Color) {
    Spacer(
        modifier.size(side).drawBehind { glyph(icon, color()) }
    )
}

/** Draws it as large as there is room. */
fun DrawScope.glyph(icon: Icon, color: Color) = scale(size.width / 20f, Offset.Zero) {
    val line = Stroke(icon.width, cap = if (icon.round) StrokeCap.Round else StrokeCap.Square)
    if (icon.filled) drawPath(icon.path, color, style = Fill)
    drawPath(icon.path, color, style = line)
}
