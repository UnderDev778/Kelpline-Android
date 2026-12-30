package kelpline

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * What can be drawn behind the panels and beside the cover, the same as in the Windows app:
 * stars, a horizon, rays, waves and dots, and a record or a tape that turn while music plays.
 * It is all simple shapes in the colours of the light, which text can be read on.
 */

private const val TURN = (2 * PI).toFloat()

/** A number between 0 and 1 that is always the same for the same place in a row. */
fun chance(seed: Int): Float {
    var n = (seed * 0x9E3779B9.toInt()) xor 0x5BD1E995
    n = (n xor (n ushr 15)) * 0x85EBCA6B.toInt()
    n = (n xor (n ushr 13)) * 0xC2B2AE35.toInt()
    return ((n xor (n ushr 16)).toLong() and 0xFFFFFFFFL) / 4294967295f
}

private fun part(of: Float) = of - kotlin.math.floor(of)

fun DrawScope.backdrop(paint: Paint) {
    val time = paint.time
    when (paint.backdrop) {
        "stars" -> stars(paint, time)
        "horizon" -> clipRect { horizon(paint, time) }
        "rays" -> clipRect { rays(paint, time) }
        "waves" -> waves(paint, time)
        "dots" -> clipRect { dots(paint, time) }
    }
}

private fun DrawScope.stars(paint: Paint, time: Float) {
    val away = if (paint.to.light) Color.Black else Color.White
    val scale = (maxOf(size.width, size.height) / 1280f / density).coerceAtLeast(0.35f) * density
    for (i in 0 until 130) {
        val near = chance(i * 3 + 2)
        // The near ones move a little faster, and each has its own rhythm.
        val x = part(chance(i * 3) + time * 0.0016f * (0.3f + near))
        val bright = 0.55f + 0.45f * sin(time * (0.5f + near) + near * 40f)
        val color = lerp(paint.light(i % 4), away, 0.42f).copy(alpha = ((0.25f + 0.6f * near) * bright).coerceIn(0f, 1f))
        drawCircle(color, (0.7f + 1.3f * near * near) * scale, Offset(x * size.width, chance(i * 3 + 1) * size.height))
    }
}

private fun DrawScope.horizon(paint: Paint, time: Float) {
    val (w, h) = size
    val level = h * 0.6f
    val sun = minOf(h * 0.27f, w * 0.38f)
    drawCircle(paint.light(0).copy(alpha = 0.95f), sun, Offset(w / 2, level - sun * 0.35f))
    // The sun is cut into slices that get thicker further down.
    for (i in 0 until 6) {
        val far = i / 6f
        drawRect(paint.ground, Offset(w / 2 - sun, level - sun * 0.75f * (1 - far)), Size(sun * 2, sun * (0.02f + 0.05f * far)))
    }
    drawRect(paint.ground, Offset(0f, level), Size(w, h - level))
    val color = paint.light(1)
    val line = (h / 700f).coerceIn(0.5f, 2f * density)
    val on = part(time * 0.35f)
    for (i in 0 until 13) {
        // They come closer, and faster the closer they are.
        val near = ((i + on) / 13f).pow(2.4f)
        drawRect(color.copy(alpha = (0.35f + 0.6f * near).coerceAtMost(1f)), Offset(0f, level + (h - level) * near), Size(w, line))
    }
    for (i in -14..14) drawLine(color.copy(alpha = 0.7f), Offset(w / 2 + i * w * 0.028f, level), Offset(w / 2 + i * w * 0.16f, h), line)
}

private fun DrawScope.rays(paint: Paint, time: Float) {
    val far = hypot(size.width, size.height) * 1.2f
    val middle = Offset(size.width / 2, size.height * 1.04f)
    val step = TURN / 12
    for (i in 0 until 12) {
        val from = i * step + time * 0.02f
        fun end(angle: Float) = middle + Offset(cos(angle) * far, sin(angle) * far)
        val path = Path().apply {
            moveTo(middle.x, middle.y)
            end(from).let { lineTo(it.x, it.y) }
            end(from + step / 2).let { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, paint.light(i % 2 * 2).copy(alpha = 0.55f))
    }
}

/** How high a wave is at a place along it, around 0 and at most 1. */
private fun swell(layer: Int, along: Float, time: Float): Float {
    val slow = time * (0.16f + 0.05f * layer)
    val one = sin(along * TURN * (1.1f + 0.35f * layer) + slow + layer * 1.9f)
    val two = sin(along * TURN * (2.3f - 0.3f * layer) - slow * 1.4f + layer)
    return 0.65f * one + 0.35f * two
}

private fun DrawScope.waves(paint: Paint, time: Float) {
    val (w, h) = size
    for (layer in 0 until 4) {
        val level = h * (0.46f + 0.14f * layer)
        val path = Path().apply {
            moveTo(0f, h)
            for (i in 0..28) lineTo(i / 28f * w, level + swell(layer, i / 28f, time) * h * 0.04f)
            lineTo(w, h)
            close()
        }
        drawPath(path, paint.light(layer).copy(alpha = 0.6f))
    }
}

private fun DrawScope.dots(paint: Paint, time: Float) {
    // As many whatever the size, so that a large screen isn't more work.
    val across = 20
    val step = size.width / across
    for (row in 0..ceil(size.height / step).toInt()) for (column in 0..across) {
        val x = (column + if (row % 2 == 0) 0f else 0.5f) * step
        val y = row * step
        // They grow towards a corner, and a slow wave goes through them.
        val far = (x / size.width * 0.45f + y / size.height * 0.55f).coerceAtMost(1f)
        val wave = 0.5f + 0.5f * sin(far * 9f - time * 0.5f)
        drawCircle(paint.light((row + column) % 3).copy(alpha = 0.7f), step * (0.05f + 0.3f * far * (0.6f + 0.4f * wave)), Offset(x, y))
    }
}

/** A record. Whatever should lie on top of it is drawn afterwards. */
fun DrawScope.record(paint: Paint, middle: Offset, radius: Float, turned: Float) {
    drawCircle(lerp(Color(0xFF0C0C0E), paint.accent, 0.05f), radius, middle)
    for (i in 0 until 9) {
        val strength = if (i % 4 == 0) 0.16f else 0.07f
        drawCircle(Color.White.copy(alpha = strength), radius * (0.97f - i * 0.058f), middle, style = Stroke(density.coerceAtMost(radius * 0.02f)))
    }
    // Light on the grooves shows that it turns.
    for ((turn, wide, strength) in LIGHT) {
        val angle = turned * 1.9f + turn
        val path = Path().apply {
            moveTo(middle.x, middle.y)
            for (i in 0..4) (angle - wide + wide * 0.5f * i).let { lineTo(middle.x + cos(it) * radius * 0.985f, middle.y + sin(it) * radius * 0.985f) }
            close()
        }
        drawPath(path, Color.White.copy(alpha = strength))
    }
    drawCircle(paint.accent, radius * 0.34f, middle)
    drawCircle(paint.ground, radius * 0.035f, middle)
}

private val LIGHT = listOf(Triple(0f, 0.17f, 0.2f), Triple(PI.toFloat(), 0.12f, 0.13f), Triple(PI.toFloat() * 0.6f, 0.05f, 0.1f))

/** A tape as large as what it is drawn in. It goes from one reel to the other with the song. */
fun DrawScope.tape(paint: Paint, turned: Float, played: Float) {
    val (w, h) = size
    val edge = h * 0.1f
    val body = lerp(Color(0xFF2A2A2E), paint.accent, 0.08f)
    drawRoundRect(body, cornerRadius = CornerRadius(h * 0.1f))
    drawRoundRect(Brush.horizontalGradient(listOf(paint.second, paint.accent)), Offset(edge, edge), Size(w - 2 * edge, h * 0.16f), CornerRadius(h * 0.04f))
    val at = Offset(w * 0.17f, h * 0.33f)
    val window = Size(w * 0.66f, h * 0.56f)
    val dark = lerp(Color(0xFF141417), paint.accent, 0.05f)
    val path = Path().apply { addRoundRect(RoundRect(Rect(at, window), CornerRadius(h * 0.08f))) }
    drawPath(path, dark)
    clipRect(at.x, at.y, at.x + window.width, at.y + window.height) {
        val hub = window.height * 0.24f
        // What is wound on a reel is an area, so it grows more slowly the more there is.
        val full = listOf(sqrt((1 - played).coerceAtLeast(0f)), sqrt(played.coerceIn(0f, 1f)))
        full.forEachIndexed { i, wound ->
            val middle = Offset(at.x + window.width * if (i == 0) 0.24f else 0.76f, at.y + window.height / 2)
            drawCircle(Color(0xFF2B1D17), hub + (window.height * 0.62f - hub) * wound, middle)
            drawCircle(Color(0xFFE8E5E1), hub, middle)
            for (tooth in 0 until 6) {
                val angle = turned * 1.7f + tooth * TURN / 6
                drawCircle(dark, hub * 0.17f, middle + Offset(cos(angle), sin(angle)) * (hub * 0.66f))
            }
            drawCircle(dark, hub * 0.3f, middle)
        }
    }
}

/**
 * How tall each bar of a song's line is, from 0 to 1. It is made up from the song's address,
 * so a song always has the same one. Nobody measures the song for it.
 */
fun outline(uri: String, bars: Int): FloatArray {
    val seed = uri.toByteArray().fold(7) { all, byte -> all * 31 + (byte.toInt() and 0xFF) }
    // Loud and quiet stretches, with a little of everything in between.
    fun at(place: Float, salt: Int): Float {
        val low = place.toInt()
        val from = chance(seed + salt + low)
        return from + (chance(seed + salt + low + 1) - from) * (place - low)
    }
    return FloatArray(bars) { i ->
        val along = i / bars.toFloat()
        val whole = at(along * 9, 0) * 0.55f + at(along * 47, 1000) * 0.25f
        val ends = minOf(along * 14, (1 - along) * 14, 1f)
        ((whole + chance(seed + 5000 + i) * 0.35f) * (0.35f + 0.65f * ends)).coerceIn(0.12f, 1f)
    }
}

/** The line of a song as many small bars: with the heights that belong to it, or as blocks. */
fun DrawScope.bars(paint: Paint, part: Float, heights: FloatArray?) {
    val (wide, apart) = if (heights == null) 10f to 3f else 3f to 2f
    val step = (wide + apart) * density
    val count = (size.width / step).toInt().coerceAtLeast(1)
    val round = CornerRadius(if (heights == null) 2f * density * paint.corners else 1.5f * density)
    for (i in 0 until count) {
        val along = (i + 0.5f) / count
        val tall = if (heights == null) 10f * density else (24f * density * heights[(along * heights.size).toInt().coerceIn(heights.indices)]).coerceAtLeast(3f * density)
        val color = if (along <= part) lerp(paint.second, paint.accent, along / part.coerceAtLeast(0.01f)) else paint.wash(0.2f)
        drawRoundRect(color, Offset(step * i, (size.height - tall) / 2), Size(wide * density, tall), round)
    }
}
