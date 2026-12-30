package kelpline

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How much each pitch is raised, from the ten bands, as a smooth line through all of them that
 * never goes beyond them. `at` counts in bands. The sound is made from the same line, so what
 * is drawn is what is heard.
 */
fun smooth(bands: List<Int>, at: Float): Float {
    val x = at.coerceIn(0f, bands.lastIndex.toFloat())
    val i = x.toInt().coerceAtMost(bands.lastIndex - 1)
    fun step(k: Int) = (bands[k + 1] - bands[k]).toFloat()
    // How steep the line is at a band: flat at the ends and wherever it turns.
    fun slope(k: Int): Float {
        if (k == 0 || k == bands.lastIndex) return 0f
        val (before, after) = step(k - 1) to step(k)
        return if (before * after <= 0f) 0f else 2f / (1f / before + 1f / after)
    }
    val t = x - i
    val (t2, t3) = t * t to t * t * t
    return bands[i] * (2 * t3 - 3 * t2 + 1) + slope(i) * (t3 - 2 * t2 + t) + bands[i + 1] * (-2 * t3 + 3 * t2) + slope(i + 1) * (t3 - t2)
}

/** The equaliser: a line to be pulled, ready-made sounds, and the two things most people want. */
@Composable
fun SoundPage() {
    val app = App.it
    val sound = app.sound
    val paint = LocalPaint.current
    LazyColumn(Modifier.fillMaxSize().testTag("sound"), contentPadding = room()) {
        item { Back("Equaliser") }
        if (!sound.possible) return@LazyColumn item { Note("This needs Android 9 or newer.") }
        item { Card { Switch("Equaliser", sound.on, sound.name ?: "Your own sound") { sound.turn(it) } } }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 7.dp).fillMaxWidth().glass(paint).padding(horizontal = 10.dp, vertical = 14.dp)) {
                Curve(sound)
                Row(Modifier.padding(top = 10.dp, start = 6.dp, end = 6.dp), Arrangement.spacedBy(10.dp)) {
                    HoldButton("Hold to hear it without", Modifier.weight(1f)) { sound.compare(it) }
                    TextButton("Flat") { sound.choose(List(Sound.PITCHES.size) { 0 }) }
                }
            }
        }
        item {
            Title("Ready-made")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(sound.ready) { (name, bands) -> Ready(name, bands, sound.on && bands == sound.bands) { sound.choose(bands) } }
            }
        }
        item {
            Card {
                Slider("Bass", sound.bass, -12..12, shown = ::decibels) { sound.bass(it) }
                Slider("Treble", sound.treble, -12..12, shown = ::decibels) { sound.treble(it) }
                Slider("Extra volume", sound.volume, 100..Sound.MOST, shown = { "$it%" }) { sound.louder(it) }
                Words("Past 100% it gets louder than the song was made. Turn the phone down first, as this can hurt your ears.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), 14, lines = 4, color = { paint.muted })
            }
        }
        item {
            Card {
                Words("Your sounds", Modifier.padding(horizontal = 18.dp, vertical = 6.dp), 16, 600)
                sound.kept.forEach { (name, bands) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val on = sound.on && bands == sound.bands
                        Words(name, Modifier.weight(1f).press(paint.round(12)) { sound.choose(bands) }.padding(10.dp), 16, 600, color = { if (on) paint.accent else paint.text })
                        IconButton(Icons.close, "Forget $name", side = 40.dp, glyph = 18.dp, color = { paint.muted }) { sound.forget(name) }
                    }
                }
                NameField("Name of this sound", "Keep") { sound.keep(it); app.said = "Kept" }
            }
        }
        item { Note(sound.problem ?: "While a song from Spotify plays, this changes the sound of the whole phone. It stops together with the music.") }
    }
}

private fun decibels(value: Int) = if (value > 0) "+$value dB" else "$value dB"

/** The line of the equaliser. Every band is a point on it that can be pulled up and down. */
@Composable
private fun Curve(sound: Sound) {
    val paint = LocalPaint.current
    val haptic = LocalHapticFeedback.current
    var held by remember { mutableIntStateOf(-1) }
    val lit by animateFloatAsState(if (sound.on) 1f else 0.35f, label = "curve")
    val last = Sound.PITCHES.lastIndex
    Box(
        Modifier.fillMaxWidth().height(230.dp).testTag("curve").pointerInput(Unit) {
            val edge = 18.dp.toPx()
            fun value(y: Float) = (12 - ((y - edge) / (size.height - 2 * edge)).coerceIn(0f, 1f) * 24).roundToInt()
            awaitEachGesture {
                val first = awaitFirstDown()
                val near = ((first.position.x - edge) / (size.width - 2 * edge) * last).roundToInt().coerceIn(0, last)
                val y = edge + (12 - sound.bands[near]) / 24f * (size.height - 2 * edge)
                val onPoint = abs(first.position.y - y) < 40.dp.toPx()
                // Beside a point the page can still be scrolled, and a short press puts it there.
                if (!onPoint) {
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    up.consume()
                    return@awaitEachGesture sound.band(near, value(up.position.y))
                }
                first.consume()
                held = near
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                val off = y - first.position.y
                var now = sound.bands[near]
                drag(first.id) { touch ->
                    touch.consume()
                    val to = value(touch.position.y + off)
                    if (to != now) {
                        now = to
                        if (to == 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        sound.band(near, to)
                    }
                }
                held = -1
            }
        }.drawBehind {
            val edge = 18.dp.toPx()
            val (wide, tall) = size.width - 2 * edge to size.height - 2 * edge
            fun at(band: Float, value: Float) = Offset(edge + wide * band / last, edge + (12 - value) / 24f * tall)
            for (value in listOf(12f, 6f, 0f, -6f, -12f)) {
                val y = at(0f, value).y
                drawLine(paint.wash(if (value == 0f) 0.22f else 0.07f), Offset(edge * 0.4f, y), Offset(size.width - edge * 0.4f, y), 1.dp.toPx())
            }
            val color = lerp(paint.muted, paint.accent, ((lit - 0.35f) / 0.65f).coerceIn(0f, 1f))
            val path = Path()
            for (i in 0..90) at(i / 90f * last, smooth(sound.bands, i / 90f * last)).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) }
            val under = Path().apply { addPath(path); lineTo(edge + wide, at(0f, 0f).y); lineTo(edge, at(0f, 0f).y); close() }
            drawPath(under, color.copy(alpha = 0.18f * lit))
            drawPath(path, Brush.horizontalGradient(listOf(lerp(paint.muted, paint.second, lit), color)), style = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            sound.bands.forEachIndexed { i, value ->
                val middle = at(i.toFloat(), value.toFloat())
                if (i == held) {
                    drawLine(color.copy(alpha = 0.4f), Offset(middle.x, edge * 0.4f), Offset(middle.x, size.height - edge * 0.4f), 1.dp.toPx())
                    drawCircle(color.copy(alpha = 0.25f), 19.dp.toPx(), middle)
                }
                drawCircle(paint.ground, 8.5.dp.toPx(), middle)
                drawCircle(color, 6.5.dp.toPx(), middle)
            }
        }
    )
    Row(Modifier.padding(horizontal = 2.dp)) {
        Sound.PITCHES.forEachIndexed { i, pitch ->
            val value = sound.bands[i]
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
                contentDescription = "$pitch hertz"
                stateDescription = decibels(value)
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), -12f..12f, 23)
                setProgress { sound.band(i, it.roundToInt()); true }
            }, horizontalAlignment = Alignment.CenterHorizontally) {
                Words(if (pitch < 1000) "$pitch" else "${pitch / 1000}k", size = 12, color = { paint.muted }, align = TextAlign.Center)
                Words(if (value > 0) "+$value" else "$value", size = 12, weight = 700, color = { if (i == held) paint.accent else paint.text })
            }
        }
    }
}

/** A ready-made sound with its line as a picture. */
@Composable
private fun Ready(name: String, bands: List<Int>, on: Boolean, pressed: () -> Unit) {
    val paint = LocalPaint.current
    Column(
        Modifier.width(118.dp).clip(paint.round(16)).drawBehind { drawRect(if (on) paint.accent.copy(alpha = 0.22f) else paint.wash(0.07f)) }
            .press(paint.round(16), pressed = pressed).semantics { selected = on }.padding(12.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(38.dp).drawBehind {
            val path = Path()
            for (i in 0..40) {
                val y = size.height * (0.5f - smooth(bands, i / 40f * bands.lastIndex) / 24f)
                if (i == 0) path.moveTo(0f, y) else path.lineTo(size.width * i / 40f, y)
            }
            drawLine(paint.wash(0.12f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
            drawPath(path, if (on) paint.accent else paint.muted, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        })
        Words(name, Modifier.padding(top = 8.dp), 14, if (on) 700 else 600)
    }
}

/** Does something for as long as it is held. */
@Composable
private fun HoldButton(text: String, modifier: Modifier, held: (Boolean) -> Unit) {
    val paint = LocalPaint.current
    var down by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { held(false) } }
    Box(
        modifier.height(48.dp).semantics {
            role = Role.Button
            // Nobody can hold it with a screen reader, so there it lasts for a moment.
            onClick("Hear it without for three seconds") { scope.launch { held(true); delay(3000); held(false) }; true }
        }.glass(paint, 18.dp).clip(paint.round(18)).drawBehind { if (down) drawRect(paint.accent.copy(alpha = 0.22f)) }.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown().consume()
                down = true
                held(true)
                try {
                    waitForUpOrCancellation()
                } finally {
                    down = false
                    held(false)
                }
            }
        },
        Alignment.Center,
    ) { Words(text, size = 15, weight = 700) }
}
