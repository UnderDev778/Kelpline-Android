package kelpline

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How far the page of the song is pulled up, from 0 to 1. */
class Curtain {
    val part = Animatable(0f)
    private val soft = spring<Float>(Spring.DampingRatioNoBouncy, 380f)

    suspend fun open() = part.animateTo(1f, soft)
    suspend fun close() = part.animateTo(0f, soft)
    suspend fun settle(speed: Float) = part.animateTo(
        when {
            speed < -900f -> 1f
            speed > 900f -> 0f
            else -> if (part.value > 0.5f) 1f else 0f
        },
        soft, -speed / 2400f,
    )
}

@Composable
fun Modifier.pulls(curtain: Curtain, tall: Float): Modifier {
    val scope = rememberCoroutineScope()
    val drag = rememberDraggableState { by -> scope.launch { curtain.part.snapTo((curtain.part.value - by / tall).coerceIn(0f, 1f)) } }
    return draggable(drag, Orientation.Vertical, onDragStopped = { speed -> curtain.settle(speed) })
}

@Composable
private fun rememberPlace(player: Player, every: Long = 250) = produceState(player.position(), player.song, player.playing, player.length) {
    while (true) {
        value = player.position()
        if (!player.playing) break
        delay(every)
    }
}

/** The line of the song, flowing from the second colour into the first. */
fun DrawScope.line(paint: Paint, part: Float, thick: Float, knob: Float) {
    val y = size.height / 2
    val round = CornerRadius(thick / 2)
    drawRoundRect(paint.wash(0.16f), Offset(0f, y - thick / 2), Size(size.width, thick), round)
    val far = size.width * part.coerceIn(0f, 1f)
    drawRoundRect(Brush.horizontalGradient(listOf(paint.second, paint.accent), endX = far.coerceAtLeast(1f)), Offset(0f, y - thick / 2), Size(far, thick), round)
    if (knob > 0f) drawCircle(paint.accent, knob, Offset(far.coerceIn(knob, size.width - knob), y))
}

/** The song at the bottom of every page. */
@Composable
fun Mini(modifier: Modifier = Modifier, open: () -> Unit) {
    val app = App.it
    val player = app.player
    val paint = LocalPaint.current
    val song = player.song ?: return
    val place = rememberPlace(player, 500)
    Column(modifier.fillMaxWidth().press(paint.round(28), "Open the song", pressed = open)) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(3.dp).drawBehind {
            line(paint, if (player.length > 0) place.value / player.length.toFloat() else 0f, 2.5.dp.toPx(), 0f)
        })
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(song.small, paint.round(10), Modifier.size(46.dp), Covers.SMALL)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Words(song.name, size = 16, weight = 700)
                Words(song.by, size = 14, color = { paint.muted })
            }
            IconButton(if (app.loved) Icons.heartFull else Icons.heart, if (app.loved) "Take it out of Liked songs" else "Like it", color = { if (app.loved) paint.accent else paint.text }) { app.like(song, !app.loved) }
            IconButton(if (player.playing) Icons.pause else Icons.play, if (player.playing) "Pause" else "Play") { player.toggle() }
        }
    }
}

private enum class Side { Cover, Words, Next }

/** The page of the song, which is pulled up from the bottom. */
@Composable
fun NowPage(curtain: Curtain) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val tall = constraints.maxHeight.toFloat()
    val app = App.it
    val player = app.player
    val paint = LocalPaint.current
    val scope = rememberCoroutineScope()
    var side by rememberSaveable { mutableStateOf(Side.Cover) }
    val song = player.song
    val shown by remember { derivedStateOf { curtain.part.value > 0.001f } }
    if (song == null || !shown) return@BoxWithConstraints
    BackHandler { if (side != Side.Cover) side = Side.Cover else scope.launch { curtain.close() } }
    Column(
        Modifier.fillMaxSize().graphicsLayer {
            translationY = tall * (1f - curtain.part.value)
            alpha = (curtain.part.value * 4f).coerceAtMost(1f)
        }.lights(paint).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .pulls(curtain, tall).statusBarsPadding().navigationBarsPadding().testTag("now"),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Icons.down, "Close the song") { scope.launch { curtain.close() } }
            Words(player.away?.let { "Playing on ${it.name}" } ?: player.from.ifEmpty { "Now playing" }, Modifier.weight(1f), 15, 600, align = TextAlign.Center, color = { paint.muted })
            IconButton(Icons.dots, "More about this song") { app.menu = song to null }
        }
        Crossfade(side, Modifier.weight(1f).fillMaxWidth(), tween(280), label = "side") { now ->
            when (now) {
                Side.Cover -> Big(song, player)
                Side.Words -> LyricsPage(song, player)
                Side.Next -> UpNext(player)
            }
        }
        Row(Modifier.padding(start = 26.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Words(song.name, size = 25, weight = 800)
                Words(song.by, size = 17, color = { paint.muted })
            }
            IconButton(if (app.loved) Icons.heartFull else Icons.heart, if (app.loved) "Take it out of Liked songs" else "Like it", side = 52.dp, glyph = 27.dp, color = { if (app.loved) paint.accent else paint.text }) { app.like(song, !app.loved) }
        }
        SeekLine(player)
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButton(Icons.shuffle, "Shuffle", side = 50.dp, on = player.shuffle) { player.changeShuffle() }
            IconButton(Icons.previous, "Previous song", side = 60.dp, glyph = 30.dp) { player.previous() }
            Box(
                Modifier.size(76.dp).clip(CircleShape).drawBehind { drawRect(Brush.linearGradient(listOf(paint.accent, paint.second))) }
                    .press(CircleShape, if (player.playing) "Pause" else "Play") { player.toggle() },
                Alignment.Center,
            ) { Glyph(if (player.playing) Icons.pause else Icons.play, side = 34.dp) { paint.onAccent } }
            IconButton(Icons.next, "Next song", side = 60.dp, glyph = 30.dp) { player.next() }
            IconButton(if (player.repeat == Repeat.One) Icons.repeatOne else Icons.repeat, "Repeat", side = 50.dp, on = player.repeat != Repeat.Off) { player.changeRepeat() }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
            Tab(Icons.lyrics, "Lyrics", side == Side.Words, Modifier.weight(1f)) { side = if (side == Side.Words) Side.Cover else Side.Words }
            Tab(Icons.queue, "Up next", side == Side.Next, Modifier.weight(1f)) { side = if (side == Side.Next) Side.Cover else Side.Next }
            IconButton(Icons.equaliser, "Equaliser", side = 46.dp, on = app.sound.on) {
                scope.launch { curtain.close() }
                app.go(Place.Sound)
            }
            if (app.account != null) IconButton(Icons.devices, "Play on another device", side = 46.dp, on = player.away != null) {
                scope.launch { curtain.close() }
                app.go(Place.Devices)
            }
        }
    }
}

@Composable
private fun Tab(icon: Icon, name: String, on: Boolean, modifier: Modifier, pressed: () -> Unit) {
    val paint = LocalPaint.current
    val lit by animateFloatAsState(if (on) 1f else 0f, label = "tab")
    Row(
        modifier.height(46.dp).glass(paint, 18.dp, 0.07f).clip(paint.round(18)).drawBehind { drawRect(paint.accent.copy(alpha = 0.18f * lit)) }.press(paint.round(18), pressed = pressed),
        Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Glyph(icon, side = 20.dp) { if (on) paint.accent else paint.text }
        Words(name, size = 15, weight = 600, color = { if (on) paint.accent else paint.text })
    }
}

@Composable
private fun Big(song: Song, player: Player) = Box(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 10.dp), Alignment.Center) {
    val paint = LocalPaint.current
    val size by animateFloatAsState(if (player.playing) 1f else 0.9f, spring(0.7f, 260f), label = "cover")
    Box(
        Modifier.squareIn().graphicsLayer { scaleX = size; scaleY = size }.drawBehind {
            // Light of the song around its cover.
            val far = this.size.width * 0.78f
            drawCircle(Brush.radialGradient(listOf(paint.accent.copy(alpha = 0.30f), paint.accent.copy(alpha = 0f)), radius = far), far)
        }
    ) { Cover(song.image, paint.round(26), Modifier.fillMaxSize(), Covers.LARGE) }
}

/** As large a square as fits. */
private fun Modifier.squareIn() = layout { measurable, room ->
    val side = minOf(room.maxWidth, room.maxHeight)
    val whole = measurable.measure(Constraints.fixed(side, side))
    layout(side, side) { whole.place(0, 0) }
}

@Composable
private fun SeekLine(player: Player) {
    val paint = LocalPaint.current
    val place = rememberPlace(player)
    var held by remember { mutableFloatStateOf(-1f) }
    val part = { if (held >= 0f) held else if (player.length > 0) place.value / player.length.toFloat() else 0f }
    Column(Modifier.padding(horizontal = 26.dp, vertical = 4.dp)) {
        Box(
            Modifier.fillMaxWidth().height(30.dp).pointerInput(player.song) {
                awaitEachGesture {
                    val first = awaitFirstDown()
                    held = (first.position.x / size.width).coerceIn(0f, 1f)
                    horizontalDrag(first.id) { held = (it.position.x / size.width).coerceIn(0f, 1f); it.consume() }
                    player.seek((held * player.length).toLong())
                    held = -1f
                }
            }.drawBehind { line(paint, part(), 5.dp.toPx(), if (held >= 0f) 10.dp.toPx() else 7.dp.toPx()) }.testTag("line")
        )
        Row {
            Words(clock((part() * player.length).toLong()), Modifier.weight(1f), 13, color = { paint.muted })
            Words(clock(player.length), size = 13, color = { paint.muted })
        }
    }
}

@Composable
private fun UpNext(player: Player) {
    val paint = LocalPaint.current
    val next = player.upNext
    LazyColumn(Modifier.fillMaxSize().testTag("next"), contentPadding = PaddingValues(vertical = 8.dp)) {
        item { Title("Up next") }
        if (next.isEmpty()) item {
            Note("Nothing follows this song. Hold any song to add it.")
        }
        itemsIndexed(next) { i, song ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val at = player.at + 1 + i
                Row(
                    Modifier.weight(1f).padding(start = 8.dp).press(paint.round(14)) { player.go(at) }.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(song.small, paint.round(9), Modifier.size(46.dp), Covers.SMALL)
                    Column(Modifier.padding(start = 12.dp)) {
                        Words(song.name, size = 16, weight = 600)
                        Words(song.by, size = 14, color = { paint.muted })
                    }
                }
                IconButton(Icons.close, "Take ${song.name} out", Modifier.padding(end = 8.dp), glyph = 18.dp, color = { paint.muted }) { player.takeOut(at) }
            }
        }
    }
}
