package kelpline

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import org.json.JSONObject

/** One set of colours, as the shared part works them out from a cover and a look. */
class Colours(from: JSONObject) {
    private val all = NAMES.map { Color(from.getLong(it)) } +
        from.getJSONArray("lights").let { lights -> List(4) { Color(lights.getLong(it)) } }
    val light = from.getBoolean("light")
    val look: JSONObject = from.getJSONObject("look")

    operator fun get(i: Int) = all[i]

    companion object {
        val NAMES = listOf("ground", "accent", "second", "text", "muted", "sheet", "raised", "rule", "on_accent", "fault")
        val SIZE = NAMES.size + 4
    }
}

/**
 * The colours of the whole app. They move from one song's to the next, and are only read
 * while drawing, so that nothing needs a new layout for it.
 */
class Paint(first: Colours) {
    private var from = first
    var to by mutableStateOf(first)
        private set
    private val part = Animatable(1f)
    /** Where the lights are on their way, in turns. */
    var drift by mutableFloatStateOf(0f)

    private fun at(i: Int): Color = part.value.let { if (it >= 1f) to[i] else lerp(from[i], to[i], it) }

    val ground get() = at(0)
    val accent get() = at(1)
    val second get() = at(2)
    val text get() = at(3)
    val muted get() = at(4)
    val sheet get() = at(5)
    val raised get() = at(6)
    val rule get() = at(7)
    val onAccent get() = at(8)
    val fault get() = at(9)
    fun light(i: Int) = at(10 + i)
    /** See-through white on dark looks, and black on light ones. */
    fun wash(strength: Float) = (if (to.light) Color(0xFF291F17) else Color.White).copy(alpha = strength)

    private val look get() = to.look
    val surface: String get() = look.optString("surface", "glass")
    val corners: Float get() = look.optInt("corners", 70) / 70f
    val border: Float get() = look.optInt("border", 10) / 10f
    val font: FontFamily get() = fontOf(look.optString("font"))
    val titleFont: FontFamily get() = fontOf(look.optString("title_font"))
    val slim: Boolean get() = look.optString("rows") == "compact" || look.optString("rows") == "slim"

    suspend fun go(new: Colours) {
        if (part.value < 1f) part.snapTo(1f)
        from = to
        part.snapTo(0f)
        to = new
        part.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
    }
}

val LocalPaint = staticCompositionLocalOf<Paint> { error("no colours") }

/** Phones don't have the fonts of Windows, so these are the ones most like them. */
private fun fontOf(name: String): FontFamily = when (name) {
    "georgia" -> FontFamily.Serif
    "consolas" -> FontFamily.Monospace
    "segoe", "bahnschrift", "verdana" -> FontFamily.SansSerif
    else -> Sofia
}
