package kelpline

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.roundToInt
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
private fun rememberPlace(player: Player, every: Long = 250) = produceState(player.position(), player.song, player.playing, player.length, player.marks) {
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

/** The song beside the tabs, for looks that leave more room for the pages. */
@Composable
fun Bubble(modifier: Modifier = Modifier, open: () -> Unit) {
    val player = App.it.player
    val paint = LocalPaint.current
    val song = player.song ?: return
    val place = rememberPlace(player, 500)
    Row(modifier.height(64.dp).press(paint.round(28), "Open the song", pressed = open).padding(start = 10.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(song.small, paint.round(10), Modifier.size(44.dp), Covers.SMALL)
        // There is no room for a line, so the place in the song goes around the button.
        Box(Modifier.padding(start = 4.dp).size(44.dp).drawBehind {
            val thick = 2.5.dp.toPx()
            val room = Size(size.width - thick - 6.dp.toPx(), size.height - thick - 6.dp.toPx())
            val from = Offset((size.width - room.width) / 2, (size.height - room.height) / 2)
            drawArc(paint.wash(0.16f), 0f, 360f, false, from, room, style = Stroke(thick))
            val part = if (player.length > 0) place.value / player.length.toFloat() else 0f
            drawArc(paint.accent, -90f, 360f * part.coerceIn(0f, 1f), false, from, room, style = Stroke(thick, cap = StrokeCap.Round))
        }, Alignment.Center) {
            IconButton(if (player.playing) Icons.pause else Icons.play, if (player.playing) "Pause" else "Play", glyph = 18.dp) { player.toggle() }
        }
    }
}

/** The song at the bottom of every page, or on top of it. */
@Composable
fun Mini(modifier: Modifier = Modifier, open: () -> Unit) {
    val app = App.it
    val player = app.player
    val paint = LocalPaint.current
    val song = player.song ?: return
    val place = rememberPlace(player, 500)
    val scope = rememberCoroutineScope()
    // A swipe to the side goes to the next song or the one before.
    val slide = remember { Animatable(0f) }
    val far = with(LocalDensity.current) { 64.dp.toPx() }
    val drag = rememberDraggableState { by -> scope.launch { slide.snapTo((slide.value + by).coerceIn(-far * 1.5f, far * 1.5f)) } }
    val swiped = Modifier.draggable(drag, Orientation.Horizontal, onDragStopped = { speed ->
        when {
            slide.value < -far || slide.value < 0 && speed < -1200 -> player.next()
            slide.value > far || slide.value > 0 && speed > 1200 -> player.previous()
        }
        slide.animateTo(0f, spring(0.8f, 500f))
    })
    Row(
        modifier.then(swiped).fillMaxWidth().press(paint.round(28), "Open the song", pressed = open).padding(start = 10.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val along = Modifier.graphicsLayer { translationX = slide.value * 0.6f; alpha = 1f - 0.7f * abs(slide.value) / (far * 1.5f) }
        Cover(song.small, paint.round(12), along.size(50.dp), Covers.SMALL)
        // The line belongs to the name. At the edge of the bar its round corners would cut it off.
        Column(Modifier.weight(1f).then(along).padding(start = 12.dp, end = 8.dp)) {
            Words(song.name, size = 16, weight = 700)
            Words(song.by, size = 13, color = { paint.muted })
            Box(Modifier.fillMaxWidth().padding(top = 7.dp).height(3.dp).drawBehind {
                line(paint, if (player.length > 0) place.value / player.length.toFloat() else 0f, 3.dp.toPx(), 0f)
            })
        }
        if (app.canLike(song)) IconButton(if (app.loved) Icons.heartFull else Icons.heart, if (app.loved) "Take it out of Liked songs" else "Like it", color = { if (app.loved) paint.accent else paint.text }) { app.like(song, !app.loved) }
        IconButton(if (player.playing) Icons.pause else Icons.play, if (player.playing) "Pause" else "Play") { player.toggle() }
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
    BackHandler(app.menu == null && app.visit == null) { if (side != Side.Cover) side = Side.Cover else scope.launch { curtain.close() } }
    Column(
        Modifier.fillMaxSize().graphicsLayer {
            translationY = tall * (1f - curtain.part.value)
            alpha = (curtain.part.value * 4f).coerceAtMost(1f)
        }.lights(paint).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .pulls(curtain, tall).windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).statusBarsPadding().navigationBarsPadding().testTag("now"),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Icons.down, "Close the song") { scope.launch { curtain.close() } }
            Words(player.away?.let { "Playing on ${it.name}" } ?: player.from.ifEmpty { "Now playing" }, Modifier.weight(1f), 15, 600, align = TextAlign.Center, color = { paint.muted })
            IconButton(Icons.dots, "More about this song") { app.menu = song to null }
        }
        val sides: @Composable (Modifier) -> Unit = { modifier ->
            Crossfade(side, modifier, tween(280), label = "side") { now ->
                when (now) {
                    Side.Cover -> Big(song, player)
                    Side.Words -> LyricsPage(song, player)
                    Side.Next -> UpNext(player)
                }
            }
        }
        // A phone on its side has room beside the cover, and none under it.
        if (this@BoxWithConstraints.maxWidth > this@BoxWithConstraints.maxHeight) Row(Modifier.weight(1f).fillMaxWidth()) {
            sides(Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.weight(1.1f).fillMaxHeight(), Arrangement.Center) { Controls(song, curtain, side) { side = it } }
        } else {
            sides(Modifier.weight(1f).fillMaxWidth())
            Controls(song, curtain, side) { side = it }
        }
    }
}

/** What is under the cover: the song's name, its line and the buttons. */
@Composable
private fun Controls(song: Song, curtain: Curtain, side: Side, change: (Side) -> Unit) {
    val app = App.it
    val player = app.player
    val paint = LocalPaint.current
    val scope = rememberCoroutineScope()
    Column {
        Row(Modifier.padding(start = 26.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Words(song.name, size = 25, weight = 800, glides = true)
                Words(song.by, size = 17, glides = true, color = { paint.muted })
            }
            if (app.canLike(song)) IconButton(if (app.loved) Icons.heartFull else Icons.heart, if (app.loved) "Take it out of Liked songs" else "Like it", side = 52.dp, glyph = 27.dp, color = { if (app.loved) paint.accent else paint.text }) { app.like(song, !app.loved) }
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
            IconButton(if (player.repeat == Repeat.One) Icons.repeatOne else Icons.repeat, when (player.repeat) { Repeat.Off -> "Repeat"; Repeat.All -> "Repeats the list"; Repeat.One -> "Repeats this song" }, side = 50.dp, on = player.repeat != Repeat.Off) { player.changeRepeat() }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
            Tab(Icons.lyrics, "Lyrics", side == Side.Words, Modifier.weight(1f)) { change(if (side == Side.Words) Side.Cover else Side.Words) }
            Tab(Icons.queue, "Up next", side == Side.Next, Modifier.weight(1f)) { change(if (side == Side.Next) Side.Cover else Side.Next) }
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

/** The cover, with whatever the look puts around it: a record, a photo's frame or a tape. */
@Composable
private fun Big(song: Song, player: Player) {
    val paint = LocalPaint.current
    val size by animateFloatAsState(if (player.playing) 1f else 0.9f, spring(0.7f, 260f), label = "cover")
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = if (paint.big) 12.dp else 26.dp, vertical = 10.dp), Alignment.Center) {
        val room = minOf(maxWidth, maxHeight)
        val still = Modifier.graphicsLayer { scaleX = size; scaleY = size }
        when (paint.stand) {
            "record" -> Box(still.size(room).drawBehind {
                val radius = this.size.width * 0.385f
                record(paint, Offset(this.size.width - radius, this.size.height / 2), radius, paint.turned)
            }, Alignment.CenterStart) { Cover(song.image, paint.round(8), Modifier.size(room * 0.82f), Covers.LARGE) }
            "frame" -> Frame(song, still, minOf(maxWidth, maxHeight - 62.dp))
            "tape" -> {
                val tall = 92.dp
                val side = minOf(maxWidth, maxHeight - tall - 16.dp)
                val place = rememberPlace(player, 1000)
                Column(still, Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                    Cover(song.image, paint.round(8), Modifier.size(side), Covers.LARGE)
                    Box(Modifier.size(minOf(side, 250.dp), tall).drawBehind { tape(paint, paint.turned, if (player.length > 0) place.value / player.length.toFloat() else 0f) })
                }
            }
            else -> Box(still.size(room).drawBehind {
                // Light of the song around its cover.
                val far = this.size.width * 0.78f
                drawCircle(Brush.radialGradient(listOf(paint.accent.copy(alpha = 0.30f), paint.accent.copy(alpha = 0f)), radius = far), far)
            }) { Cover(song.image, paint.round(26), Modifier.fillMaxSize(), Covers.LARGE) }
        }
    }
}

/** The cover in a frame like a photo's, with the song's name written under it. */
@Composable
private fun Frame(song: Song, modifier: Modifier, wide: Dp) {
    Column(
        modifier.width(wide).drawBehind {
            drawRoundRect(Color.Black.copy(alpha = 0.28f), Offset(0f, 7.dp.toPx()), cornerRadius = CornerRadius(5.dp.toPx()))
            drawRoundRect(Color(0xFFF8F5EE), cornerRadius = CornerRadius(4.dp.toPx()))
        }.padding(14.dp),
    ) {
        Cover(song.image, RoundedCornerShape(2.dp), Modifier.size(wide - 28.dp), Covers.LARGE)
        Words(song.name, Modifier.fillMaxWidth().padding(top = 13.dp, bottom = 3.dp), 20, 700, align = TextAlign.Center, color = { Color(0xFF2B2018) })
    }
}

@Composable
private fun SeekLine(player: Player) {
    val paint = LocalPaint.current
    val place = rememberPlace(player)
    var held by remember { mutableFloatStateOf(-1f) }
    val heights = remember(player.song?.uri) { outline(player.song?.uri.orEmpty(), 120) }
    val part = { if (held >= 0f) held else if (player.length > 0) place.value / player.length.toFloat() else 0f }
    Column(Modifier.padding(horizontal = 26.dp, vertical = 4.dp)) {
        Box(
            Modifier.fillMaxWidth().height(40.dp).semantics {
                contentDescription = "Place in the song"
                stateDescription = "${clock(place.value)} of ${clock(player.length)}"
                progressBarRangeInfo = ProgressBarRangeInfo(part().coerceIn(0f, 1f), 0f..1f)
                setProgress { player.seek((it * player.length).toLong()); true }
            }.pointerInput(player.song) {
                awaitEachGesture {
                    val first = awaitFirstDown()
                    held = (first.position.x / size.width).coerceIn(0f, 1f)
                    try {
                        // What another finger or a call broke off changes nothing.
                        if (horizontalDrag(first.id) { held = (it.position.x / size.width).coerceIn(0f, 1f); it.consume() }) player.seek((held * player.length).toLong())
                    } finally {
                        held = -1f
                    }
                }
            }.drawBehind {
                val touched = held >= 0f
                when (paint.line) {
                    "wave" -> bars(paint, part(), heights)
                    "blocks" -> bars(paint, part(), null)
                    "thin" -> line(paint, part(), 2.dp.toPx(), if (touched) 8.dp.toPx() else 4.dp.toPx())
                    else -> line(paint, part(), 5.dp.toPx(), if (touched) 10.dp.toPx() else 7.dp.toPx())
                }
            }.testTag("line")
        )
        Row {
            Words(clock((part() * player.length).toLong()), Modifier.weight(1f), 13, color = { paint.muted })
            Words(clock(player.length), size = 13, color = { paint.muted })
        }
    }
}

/** How tall a row of the queue is. They are all the same, so that it is clear where a moved one goes. */
private val ROW = 62.dp

@Composable
private fun UpNext(player: Player) {
    val paint = LocalPaint.current
    val haptic = LocalHapticFeedback.current
    val next = player.upNext
    val tall = with(LocalDensity.current) { ROW.toPx() }
    // The row that is being moved, counted from the next song, and how far it is from its place.
    var held by remember { mutableIntStateOf(-1) }
    var way by remember { mutableFloatStateOf(0f) }
    // The next song began meanwhile, so the rows are others.
    LaunchedEffect(player.at, next.size) { held = -1 }
    fun goal() = (held + (way / tall).roundToInt()).coerceIn(0, player.upNext.lastIndex.coerceAtLeast(0))
    LazyColumn(Modifier.fillMaxSize().testTag("next"), contentPadding = PaddingValues(vertical = 8.dp)) {
        item { Title("Up next") }
        if (next.isEmpty()) item {
            Note("Nothing follows this song. Hold any song to add it.")
        }
        itemsIndexed(next) { i, song ->
            val at = player.at + 1 + i
            val aside = when {
                held < 0 || i == held -> 0f
                i in held + 1..goal() -> -tall
                i in goal() until held -> tall
                else -> 0f
            }
            // Once it is let go the rows are in their new order already, so nothing may move then.
            val shift by animateFloatAsState(aside, if (held < 0) snap() else spring(0.9f, 700f), label = "row")
            val lifted = i == held
            Row(
                Modifier.zIndex(if (lifted) 1f else 0f).graphicsLayer {
                    translationY = if (lifted) way else shift
                    if (lifted) { scaleX = 1.02f; scaleY = 1.02f }
                }.height(ROW).then(if (lifted) Modifier.padding(horizontal = 8.dp).clip(paint.round(14)).drawBehind { drawRect(paint.sheet) } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).padding(start = if (lifted) 0.dp else 8.dp).press(paint.round(14)) { player.go(at) }.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(song.small, paint.round(9), Modifier.size(46.dp), Covers.SMALL)
                    Column(Modifier.padding(start = 12.dp)) {
                        Words(song.name, size = 16, weight = 600)
                        Words(song.by, size = 14, color = { paint.muted })
                    }
                }
                IconButton(Icons.close, "Take ${song.name} out", glyph = 18.dp, color = { paint.muted }) { player.takeOut(at) }
                Box(
                    Modifier.padding(end = 8.dp).size(44.dp).semantics {
                        contentDescription = "Move ${song.name}"
                        customActions = listOf(
                            CustomAccessibilityAction("Play it earlier") { player.move(at, at - 1); true },
                            CustomAccessibilityAction("Play it later") { player.move(at, at + 1); true },
                        )
                    }.pointerInput(player.at, next.size, i) {
                        detectVerticalDragGestures(
                            onDragStart = { held = i; way = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDragEnd = { player.move(at, player.at + 1 + goal()); held = -1 },
                            onDragCancel = { held = -1 },
                        ) { touch, by -> touch.consume(); way += by }
                    },
                    Alignment.Center,
                ) { Glyph(Icons.grip, side = 20.dp) { paint.muted } }
            }
        }
    }
}
