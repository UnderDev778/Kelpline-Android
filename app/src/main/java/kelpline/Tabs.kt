package kelpline

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private class TabOf(val place: Place, val icon: Icon, val name: String)

private val TABS = listOf(
    TabOf(Place.Home, Icons.home, "Home"), TabOf(Place.Search, Icons.search, "Search"),
    TabOf(Place.Library, Icons.disc, "Library"), TabOf(Place.Look, Icons.settings, "Settings"),
)

/** How far around the drop its glass sees. */
private val AROUND = 44.dp

/**
 * Bends what is behind a drop of glass. Its middle is a little larger. Towards the rim the
 * glass gets steep, so that one sees what lies around the drop there, with the colours apart.
 */
private const val GLASS = """
uniform shader content;
uniform float2 size;
uniform float pad;
uniform float lift;

float box(float2 p, float2 mid, float r) {
    float2 q = abs(p) - mid + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 at) {
    float2 mid = size * 0.5;
    float2 p = at - pad - mid;
    float bow = min(mid.x, mid.y);
    float d = box(p, mid, bow);
    if (d > 0.5) return half4(0.0);
    float2 e = float2(1.0, 0.0);
    float2 away = normalize(float2(
        box(p + e.xy, mid, bow) - box(p - e.xy, mid, bow),
        box(p + e.yx, mid, bow) - box(p - e.yx, mid, bow)) + 0.0001);
    float steep = 1.0 - clamp(-d / (bow * 0.46), 0.0, 1.0);
    float bend = (1.0 - sqrt(max(1.0 - steep * steep, 0.0))) * bow * 0.95 * lift;
    float2 from = pad + mid + p * (1.0 - 0.10 * lift);
    half4 color;
    color.r = content.eval(from + away * bend * 1.12).r;
    color.g = content.eval(from + away * bend).g;
    color.b = content.eval(from + away * bend * 0.88).b;
    float light = dot(away, normalize(float2(-0.6, -0.8)));
    float line = smoothstep(3.4, 0.6, -d);
    color.rgb += half3(line * lift * (0.16 + 0.62 * light * light));
    color.rgb += half3(0.03 * lift * steep);
    color.a = 1.0;
    float whole = clamp(0.5 - d, 0.0, 1.0);
    return half4(color.rgb * whole, whole);
}
"""

/**
 * The pages at the bottom. Hold one and a drop of glass comes off the bar, which follows the
 * finger and goes to the page it is let go on.
 */
@Composable
fun Tabs(behind: GraphicsLayer, modifier: Modifier = Modifier, attached: Boolean = false) {
    val app = App.it
    val paint = LocalPaint.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val view = LocalViewConfiguration.current
    val main = app.places.lastOrNull { place -> TABS.any { it.place == place } }
    val on = TABS.indexOfFirst { it.place == main }.coerceAtLeast(0)
    // Where the drop is, counted in tabs, how far it is off the bar, and how fast it goes.
    val at = remember { Animatable(on.toFloat()) }
    val lift = remember { Animatable(0f) }
    val speed = remember { Animatable(0f) }
    var held by remember { mutableStateOf(false) }
    var over by remember { mutableIntStateOf(on) }
    var corner by remember { mutableStateOf(Offset.Zero) }
    val bar = rememberGraphicsLayer()
    val lit = rememberGraphicsLayer()
    val mist = rememberGraphicsLayer()
    val drop = rememberGraphicsLayer()
    val glass = remember { if (Build.VERSION.SDK_INT >= 33) RuntimeShader(GLASS) else null }

    LaunchedEffect(on) { if (!held) at.animateTo(on.toFloat(), spring(0.72f, 420f)) }

    Box(
        modifier.fillMaxWidth().height(64.dp).graphicsLayer {
            // The whole bar comes up a little under the finger.
            val up = 1f + 0.025f * lift.value
            scaleX = up
            scaleY = up
        }.then(if (attached) Modifier else Modifier.frosted(behind, paint, 32.dp)).onGloballyPositioned { corner = it.positionInRoot() }.pointerInput(Unit) {
            // The bar gets narrower when the song is beside it.
            fun wide() = size.width / TABS.size.toFloat()
            fun tabAt(x: Float) = (x / wide()).toInt().coerceIn(TABS.indices)
            fun placeOf(x: Float) = (x / wide() - 0.5f).coerceIn(-0.06f, TABS.size - 0.94f)
            awaitEachGesture {
                val first = awaitFirstDown()
                first.consume()
                val start = tabAt(first.position.x)
                // A short press goes there, and a longer one or a slide lifts the drop off.
                val early = withTimeoutOrNull(HOLD) {
                    var up: Boolean? = null
                    while (up == null) {
                        val now = awaitPointerEvent().changes.first()
                        if (now.changedToUp()) up = true
                        else if (abs(now.position.x - first.position.x) > view.touchSlop) up = false
                    }
                    up
                } ?: false
                if (early) {
                    app.goMain(TABS[start].place)
                    return@awaitEachGesture
                }
                held = true
                over = start
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                scope.launch { lift.animateTo(1f, spring(0.5f, 480f)) }
                var x = first.position.x
                scope.launch { at.animateTo(placeOf(x), spring(0.72f, 620f)) }
                while (true) {
                    val now = awaitPointerEvent().changes.first()
                    now.consume()
                    val passed = (now.uptimeMillis - now.previousUptimeMillis).coerceAtLeast(1)
                    val fast = (now.position.x - x) / passed / density
                    x = now.position.x
                    scope.launch { speed.animateTo(fast, spring(0.8f, 300f)) }
                    scope.launch { at.animateTo(placeOf(x), spring(0.8f, 1300f)) }
                    if (tabAt(x) != over) {
                        over = tabAt(x)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    if (now.changedToUp() || !now.pressed) break
                }
                held = false
                app.goMain(TABS[over].place)
                scope.launch { speed.animateTo(0f, spring(0.4f, 300f)) }
                scope.launch { at.animateTo(over.toFloat(), spring(0.6f, 360f)) }
                scope.launch { lift.animateTo(0f, spring(0.75f, 240f)) }
            }
        }.drawWithContent {
            // Inside of layers, `size` is that of the layer.
            val room = size
            val up = lift.value.coerceIn(0f, 1.25f)
            val wide = size.width / TABS.size
            // It gets longer and flatter the faster it goes, and springs back.
            val stretch = (abs(speed.value) * 0.16f).coerceAtMost(0.30f) * up
            val inset = 5.dp.toPx() * (1f - up)
            val w = (wide * (1f + 0.36f * up) - 2 * inset) * (1f + stretch)
            val h = (size.height * (1f + 0.16f * up) - 2 * inset) * (1f - 0.35f * stretch)
            val half = Size(w, h) / 2f
            // At rest it stays inside the bar, and off it a little may reach over the end.
            val edge = half.width - (if (up > 0f) 6.dp.toPx() * up else 0f) + inset
            val middle = ((at.value + 0.5f) * wide).coerceIn(edge, size.width - edge)
            val from = Offset(middle - half.width, size.height / 2 - half.height)
            val round = CornerRadius(minOf(half.width, half.height))
            val rest = (1f - up).coerceIn(0f, 1f)
            drawRoundRect(paint.wash(0.11f * rest), from, Size(w, h), round)
            // Its light on the bar.
            if (up > 0.01f) drawRoundRect(
                Brush.radialGradient(listOf(paint.wash(0.20f * up), paint.wash(0f)), Offset(middle, size.height / 2), wide * 1.25f),
                cornerRadius = CornerRadius(size.height / 2),
            )
            bar.record { this@drawWithContent.drawContent() }
            drawLayer(bar)
            // In the glass everything has the colour of the song.
            lit.colorFilter = ColorFilter.tint(paint.accent)
            lit.record { drawLayer(bar) }
            if (up < 0.01f || glass == null || Build.VERSION.SDK_INT < 33) {
                clipPath(Path().apply { addRoundRect(RoundRect(Rect(from, Size(w, h)), round)) }) {
                    if (glass == null) drawRect(paint.wash(0.18f * up))
                    drawLayer(lit)
                }
                return@drawWithContent
            }
            val pad = AROUND.toPx()
            val whole = IntSize((w + 2 * pad).toInt(), (h + 2 * pad).toInt())
            val soft = (2f + 5f * rest).dp.toPx()
            mist.renderEffect = BlurEffect(soft, soft, TileMode.Clamp)
            mist.record(size = whole) { translate(pad - corner.x - from.x, pad - corner.y - from.y) { drawLayer(behind) } }
            glass.setFloatUniform("size", w, h)
            glass.setFloatUniform("pad", pad)
            glass.setFloatUniform("lift", up)
            drop.renderEffect = RenderEffect.createRuntimeShaderEffect(glass, "content").asComposeRenderEffect()
            drop.record(size = whole) {
                // Below the screen there is nothing to be seen.
                drawRect(paint.light(3))
                drawLayer(mist)
                // Where the bar is behind it, it is a little darker, as the bar is.
                val here = Offset(pad - from.x, pad - from.y)
                drawRoundRect(paint.sheet.copy(alpha = 0.42f), here, room, CornerRadius(room.height / 2))
                drawRect(paint.wash(0.10f))
                translate(here.x, here.y) { scale(1.06f, Offset(middle, room.height / 2)) { drawLayer(lit) } }
            }
            translate(from.x - pad, from.y - pad) { drawLayer(drop) }
        },
    ) {
        Row(Modifier.fillMaxSize()) {
            TABS.forEachIndexed { i, tab ->
                Column(
                    Modifier.weight(1f).fillMaxSize().semantics {
                        contentDescription = tab.name
                        role = Role.Tab
                        selected = i == on
                        onClick { app.goMain(tab.place); true }
                    },
                    Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                ) {
                    Glyph(tab.icon, side = 25.dp) { paint.text }
                    Words(tab.name, size = 11, weight = 600)
                }
            }
        }
    }
}

/** How long a finger stays down before the drop comes off, in milliseconds. */
private const val HOLD = 170L
