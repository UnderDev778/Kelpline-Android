package kelpline

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import android.os.Build
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** How long a line takes to go dark after it was sung, and a word to calm down. */
private const val FADE = 700
private const val CALM = 900.0
/** How far down the page the sung line is. */
private const val FOCUS = 0.34f
/** The page goes to a line a little early, as people read ahead. The words wait. */
private const val EARLY = 260
/** How long the page stays where the user has moved it to. */
private const val LEFT_ALONE = 4000L

/** From 0 to 1 without a hard start or end. */
private fun ease(part: Double) = part.coerceIn(0.0, 1.0).let { (it * it * (3 - 2 * it)).toFloat() }

/**
 * The light on a line at this time. It goes through each word letter by letter, for as long
 * as the word is sung, in the same way as in the Windows app.
 */
private fun lit(verse: Verse, ms: Double, color: (light: Float, glow: Float) -> Color): AnnotatedString = buildAnnotatedString {
    fun put(text: String, light: Float, glow: Float) = withStyle(SpanStyle(color = color(light, glow))) { append(text) }
    for (word in verse.words) when {
        ms <= word.from -> put(word.text, 0f, 0f)
        ms >= word.to -> put(word.text, 1f, 1f - 0.45f * ease((ms - word.to) / CALM))
        else -> {
            val part = (ms - word.from) / (word.to - word.from)
            val letters = word.text.codePointCount(0, word.text.length)
            var at = 0
            for (i in 0 until letters) {
                val end = word.text.offsetByCodePoints(at, 1)
                val light = ease((part * (letters + 1.5) - i) / 1.5)
                put(word.text.substring(at, end), light, light)
                at = end
            }
        }
    }
}

@Composable
fun LyricsPage(song: Song, player: Player) {
    val lyrics by produceState<Lyrics>(Lyrics.Looking, song.uri, song.name) {
        value = Lyrics.Looking
        value = lyricsOf(song.copy(ms = song.ms.takeIf { it > 0 } ?: player.length))
    }
    when (val now = lyrics) {
        Lyrics.Looking -> Middle("Looking for the words…")
        is Lyrics.Silent -> Middle(now.why)
        is Lyrics.Plain -> LazyColumn(Modifier.fillMaxSize().fading(), contentPadding = PaddingValues(26.dp, 40.dp)) {
            item { Words("Without times, as nobody has added them yet", Modifier.padding(bottom = 16.dp), 14, lines = 2, color = { App.it.paint.muted }) }
            itemsIndexed(now.lines) { _, line -> Words(line, Modifier.padding(vertical = 5.dp), 21, 600, lines = 4) }
        }
        is Lyrics.Timed -> Timed(now.lines, player)
    }
}

@Composable
private fun Middle(text: String) = Box(Modifier.fillMaxSize(), Alignment.Center) { Note(text) }

/** The text fades out at the top and the bottom. */
private fun Modifier.fading() = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
    drawContent()
    val soft = Brush.verticalGradient(0f to Color.Transparent, 0.1f to Color.Black, 0.86f to Color.Black, 1f to Color.Transparent)
    drawRect(soft, blendMode = BlendMode.DstIn)
}

@Composable
private fun Timed(lines: List<Verse>, player: Player) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val app = App.it
    val view = LocalView.current
    val list = rememberLazyListState()
    val tall = maxHeight
    // Follows what the player says, without its small jumps.
    var time by remember(lines) { mutableDoubleStateOf(player.position().toDouble() + app.wordsEarly) }
    LaunchedEffect(lines, player.playing, app.wordsEarly) {
        var last = withFrameMillis { it }
        time = player.position().toDouble() + app.wordsEarly
        while (true) withFrameMillis { now ->
            val told = player.position().toDouble() + app.wordsEarly
            val expected = time + if (player.playing) (now - last).toDouble() else 0.0
            last = now
            val off = told - expected
            time = if (kotlin.math.abs(off) > 200) told else expected + off * 0.08
        }
    }
    val sung by remember(lines) { derivedStateOf { lines.binarySearchBy(time.toLong()) { it.at }.let { if (it < 0) -it - 2 else it } } }
    val ahead by remember(lines) { derivedStateOf { lines.binarySearchBy(time.toLong() + EARLY) { it.at }.let { if (it < 0) -it - 2 else it } } }

    val dragged by list.interactionSource.collectIsDraggedAsState()
    var left by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dragged) { if (dragged) left = Long.MAX_VALUE else if (left != 0L) left = System.currentTimeMillis() + LEFT_ALONE }
    var first by remember(lines) { mutableLongStateOf(1L) }
    LaunchedEffect(ahead, lines) {
        if (System.currentTimeMillis() < left) return@LaunchedEffect
        val to = ahead.coerceAtLeast(0)
        val seen = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == to }
        if (first == 1L || seen == null) list.scrollToItem(to) else list.animateScrollBy(seen.offset.toFloat(), tween(520, easing = FastOutSlowInEasing))
        first = 0L
    }
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LazyColumn(
        Modifier.fillMaxSize().fading().testTag("lyrics"), list,
        contentPadding = PaddingValues(top = tall * FOCUS, bottom = tall * 0.6f),
    ) {
        itemsIndexed(lines) { i, line ->
            Line(line, i == sung, { time }) { left = 0L; player.seek((line.at - app.wordsEarly).coerceAtLeast(0)) }
        }
    }
    Row(Modifier.align(Alignment.TopEnd).padding(end = 18.dp).glass(app.paint, 18.dp, 0.09f), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Icons.minus, "Words later", side = 38.dp, glyph = 18.dp, color = { app.paint.muted }) { app.time(app.wordsEarly - 100) }
        val off = app.wordsEarly
        Words(if (off == 0) "Timing" else "%+.1f s".format(off / 1000f), size = 14, color = { app.paint.muted })
        IconButton(Icons.add, "Words earlier", side = 38.dp, glyph = 18.dp, color = { app.paint.muted }) { app.time(app.wordsEarly + 100) }
    }
}

/**
 * The light around letters: the letters themselves, blurred twice, wide and close by. Android
 * keeps every shadow of a text that it ever drew for a while, and here each picture has another
 * one. These two are made anew in the same place, which takes far less memory.
 */
@Composable
private fun Halo(text: AnnotatedString, style: TextStyle, strength: Float) {
    if (Build.VERSION.SDK_INT < 31) {
        val far = with(LocalDensity.current) { 15.dp.toPx() }
        val color = LocalPaint.current.accent.copy(alpha = 0.6f * strength)
        return BasicText(text, style = style.copy(shadow = Shadow(color, Offset.Zero, far)))
    }
    for ((far, alpha) in listOf(17.dp to 1f, 6.dp to 0.9f)) BasicText(
        text,
        Modifier.graphicsLayer {
            renderEffect = BlurEffect(far.toPx(), far.toPx(), TileMode.Decal)
            this.alpha = alpha * strength
        },
        style = style,
    )
}

@Composable
private fun Line(verse: Verse, sung: Boolean, time: () -> Double, pressed: () -> Unit) {
    val paint = LocalPaint.current
    val on by animateFloatAsState(if (sung) 1f else 0f, tween(if (sung) 180 else FADE), label = "line")
    val style = TextStyle(fontFamily = paint.titleFont, fontSize = 29.sp, lineHeight = 37.sp, fontWeight = FontWeight(800))
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).press(paint.round(16), pressed = pressed).padding(horizontal = 14.dp, vertical = 8.dp)) {
        val dim = paint.text.copy(alpha = 0.36f)
        when {
            verse.text.isBlank() -> BasicText("•  •  •", style = style.copy(color = lerp(dim, paint.accent, on)))
            sung -> {
                Halo(lit(verse, time()) { _, glow -> paint.accent.copy(alpha = glow) }, style, 1f)
                BasicText(lit(verse, time()) { light, _ -> lerp(dim, paint.accent, light) }, style = style)
            }
            // The light goes out slowly.
            on > 0f -> {
                Halo(AnnotatedString(verse.text), style.copy(color = paint.accent.copy(alpha = 0.55f)), on)
                BasicText(verse.text, style = style.copy(color = lerp(dim, paint.accent, on)))
            }
            else -> BasicText(verse.text, style = style.copy(color = dim))
        }
    }
}
