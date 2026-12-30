package kelpline

import android.content.Context
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlin.math.abs

/** How a rounded shape is measured, which both kinds of glass need. */
const val SHAPE = """
float box(float2 p, float2 mid, float r) {
    float2 q = abs(p) - mid + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
float2 outward(float2 p, float2 mid, float r) {
    float2 e = float2(1.0, 0.0);
    return normalize(float2(
        box(p + e.xy, mid, r) - box(p - e.xy, mid, r),
        box(p + e.yx, mid, r) - box(p - e.yx, mid, r)) + 0.0001);
}
"""

/**
 * A slab of glass over what is behind it. In the middle one looks straight through. Towards the
 * rim it curves down, so that one sees around the edge there, with the colours a little apart.
 * The rim catches the light on the side that is turned to it, and faintly on the other one.
 */
private const val SLAB = """
uniform shader content;
uniform float2 size;
uniform float pad;
uniform float corner;
uniform float rim;
uniform float2 sun;
uniform float dp;
layout(color) uniform half4 tint;
$SHAPE
half4 main(float2 at) {
    float2 mid = size * 0.5;
    float2 p = at - pad - mid;
    float d = box(p, mid, corner);
    if (d > 0.5) return half4(0.0);
    float2 away = outward(p, mid, max(corner, rim));
    float steep = 1.0 - clamp(-d / rim, 0.0, 1.0);
    float bend = (1.0 - sqrt(max(1.0 - steep * steep, 0.0))) * rim * 1.25;
    half3 color;
    color.r = content.eval(at + away * bend * 1.10).r;
    color.g = content.eval(at + away * bend).g;
    color.b = content.eval(at + away * bend * 0.90).b;
    // Glass this thick makes colours stronger.
    half grey = dot(color, half3(0.2126, 0.7152, 0.0722));
    color = clamp(mix(half3(grey), color, 1.35), 0.0, 1.0);
    color = mix(color, tint.rgb, tint.a);
    float light = dot(away, sun);
    float line = smoothstep(1.7 * dp, 0.3 * dp, -d);
    float glow = steep * steep;
    color += half3(line * (0.10 + 0.50 * max(light, 0.0) * max(light, 0.0) + 0.22 * max(-light, 0.0)));
    color += half3(glow * 0.10 * max(light, 0.0));
    color -= half3(glow * 0.10 * max(-light, 0.0));
    float whole = clamp(0.5 - d, 0.0, 1.0);
    return half4(clamp(color, 0.0, 1.0) * whole, whole);
}
"""

/** Where the light comes from: above and a little to the left, and it turns with the phone. */
fun Paint.sun(): Offset {
    val to = Offset(-0.5f + tilt.x, -0.86f + tilt.y)
    val far = to.getDistance().coerceAtLeast(0.01f)
    return to / far
}

/** Moves the light on the glass with the phone, while the app is in sight and has glass. */
@Composable
fun FollowTilt(paint: Paint) {
    val context = LocalContext.current
    if (paint.surface != "glass" || !paint.moves) return
    LifecycleStartEffect(Unit) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val hear = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                val to = Offset((-event.values[0] / 9.81f).coerceIn(-1f, 1f), ((event.values[1] - 6f) / 9.81f).coerceIn(-0.6f, 0.6f))
                val next = paint.tilt + (to - paint.tilt) * 0.3f
                // A phone that is held still draws nothing again.
                if (abs(next.x - paint.tilt.x) + abs(next.y - paint.tilt.y) > 0.012f) paint.tilt = next
            }
        }
        sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { sensors.registerListener(hear, it, SensorManager.SENSOR_DELAY_UI) }
        onStopOrDispose { sensors.unregisterListener(hear) }
    }
}

/** A see-through panel. It lies on the page, so what glass does to the light is painted on it. */
fun Modifier.glass(paint: Paint, corner: Dp = 20.dp, strength: Float = 0.055f) = drawBehind {
    val round = CornerRadius(corner.toPx() * paint.corners)
    if (paint.hard && paint.surface == "solid") drawRoundRect(Color.Black.copy(alpha = if (paint.to.light) 0.85f else 0.6f), Offset(5.dp.toPx(), 5.dp.toPx()), cornerRadius = round)
    when (paint.surface) {
        "solid" -> drawRoundRect(paint.sheet, cornerRadius = round)
        "bare" -> {}
        else -> drawRoundRect(Brush.verticalGradient(listOf(paint.wash(strength * 1.5f), paint.wash(strength * 0.75f))), cornerRadius = round)
    }
    edge(paint, round)
}

/** The line around a panel. On glass it is light that the rim catches. */
fun DrawScope.edge(paint: Paint, round: CornerRadius) {
    val wide = paint.border.dp.toPx()
    if (wide <= 0f) return
    val half = Offset(wide / 2, wide / 2)
    val inner = Size(size.width - wide, size.height - wide)
    if (paint.surface != "glass") return drawRoundRect(paint.rule, half, inner, round, style = Stroke(wide))
    val middle = Offset(size.width / 2, size.height / 2)
    val sun = paint.sun() * (size.minDimension / 2 + size.maxDimension * 0.2f)
    val brush = Brush.linearGradient(
        0f to paint.wash(0.34f), 0.4f to paint.wash(0.07f), 0.7f to paint.wash(0.05f), 1f to paint.wash(0.17f),
        start = middle + sun, end = middle - sun,
    )
    drawRoundRect(brush, half, inner, round, style = Stroke(wide))
}

/** A bar that lies at the edge of the screen, for looks without glass. */
fun Modifier.ledge(paint: Paint, top: Boolean) = drawBehind {
    drawRect(paint.sheet.copy(alpha = 0.98f))
    val wide = (if (paint.hard) maxOf(paint.border, 2f) else paint.border).dp.toPx()
    drawRect(if (paint.hard) paint.text else paint.rule, Offset(0f, if (top) size.height - wide else 0f), Size(size.width, wide))
}

/** What is behind frosted panels is drawn into this. */
fun Modifier.seenThrough(layer: GraphicsLayer) = drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

/** How far around a panel its rim sees. */
private val AROUND = 30.dp

/**
 * A panel over the pages. With glass it bends and blurs what is behind it. Before Android 13 it
 * only blurs it, and before Android 12 it is just less see-through.
 */
fun Modifier.frosted(behind: GraphicsLayer, paint: Paint, corner: Dp, blur: Dp = 14.dp) = composed {
    val slab = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }
    val shader = remember { if (Build.VERSION.SDK_INT >= 33) RuntimeShader(SLAB) else null }
    val canBlur = Build.VERSION.SDK_INT >= 31 && paint.surface == "glass"
    // Only the panel is cut round. What lies on it may reach over its edge.
    onGloballyPositioned { at = it.positionInRoot() }.drawBehind {
        // Where the panel ends at the screen's edge it isn't round.
        val round = CornerRadius((corner.toPx() * paint.corners).coerceAtMost(size.minDimension / 2))
        if (!canBlur) {
            drawRoundRect(paint.sheet.copy(alpha = 0.97f), cornerRadius = round)
            return@drawBehind edge(paint, round)
        }
        // A little shade under it lifts it off the page.
        drawRoundRect(Color.Black.copy(alpha = 0.10f), Offset(0f, 3.dp.toPx()), cornerRadius = round)
        val soft = blur.toPx()
        if (shader == null || Build.VERSION.SDK_INT < 33) {
            slab.renderEffect = BlurEffect(soft, soft, TileMode.Clamp)
            slab.setRoundRectOutline(cornerRadius = round.x)
            slab.clip = true
            slab.record(size = IntSize(size.width.toInt(), size.height.toInt())) { translate(-at.x, -at.y) { drawLayer(behind) } }
            drawLayer(slab)
            drawRoundRect(paint.sheet.copy(alpha = 0.5f), cornerRadius = round)
            return@drawBehind edge(paint, round)
        }
        val pad = AROUND.toPx()
        slab.renderEffect = bent(shader, size, pad, round.x, soft, paint, density)
        slab.record(size = IntSize((size.width + 2 * pad).toInt(), (size.height + 2 * pad).toInt())) {
            // Beyond the screen there is nothing to be seen.
            drawRect(paint.light(3))
            translate(pad - at.x, pad - at.y) { drawLayer(behind) }
        }
        translate(-pad, -pad) { drawLayer(slab) }
    }
}

@RequiresApi(33)
private fun bent(shader: RuntimeShader, size: Size, pad: Float, corner: Float, soft: Float, paint: Paint, density: Float) = shader.run {
    setFloatUniform("size", size.width, size.height)
    setFloatUniform("pad", pad)
    setFloatUniform("corner", corner)
    setFloatUniform("rim", minOf(18f * density, size.minDimension * 0.42f))
    paint.sun().let { setFloatUniform("sun", it.x, it.y) }
    setFloatUniform("dp", density)
    val sheet = paint.sheet
    setColorUniform("tint", android.graphics.Color.valueOf(sheet.red, sheet.green, sheet.blue, 0.46f))
    // It is blurred first and bent after that, so that the bend itself stays sharp.
    RenderEffect.createChainEffect(
        RenderEffect.createRuntimeShaderEffect(this, "content"),
        RenderEffect.createBlurEffect(soft, soft, Shader.TileMode.CLAMP),
    ).asComposeRenderEffect()
}
