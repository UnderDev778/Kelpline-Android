package kelpline

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Short enough to show how long a list is, and long enough to take hold of. */
private val SHORTEST = 54.dp
/** How far from the edge a finger can take hold of the handle, and how far above and below it. */
private val REACH = 30.dp
private val AROUND = 12.dp

/** Where a list is, counted in its rows. Most of them are never drawn, so nobody knows how tall all of it is. */
private class Extent(private val list: LazyListState) {
    private val info get() = list.layoutInfo
    /** The height of a row. What is on top of a list is another one, so it only counts if nothing else is in sight. */
    private val row get() = info.visibleItemsInfo.let { all -> all.filter { it.index > 0 }.ifEmpty { all } }.map { it.size }.average().toFloat().coerceAtLeast(1f)
    /** How many rows fit on the page. */
    val seen get() = (info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding) / row
    /** The row that the page can begin with at most. */
    private val most get() = (info.totalItemsCount - seen).coerceAtLeast(0.01f)
    val isLong get() = info.visibleItemsInfo.isNotEmpty() && most > seen
    private val at get() = list.firstVisibleItemIndex + list.firstVisibleItemScrollOffset / (info.visibleItemsInfo.firstOrNull()?.size ?: 1).coerceAtLeast(1).toFloat()
    /** From 0 at the top to 1 at the end. */
    val part get() = (at / most).coerceIn(0f, 1f)
    val middle get() = at + seen / 2

    fun go(to: Float) {
        val place = to.coerceIn(0f, 1f) * most
        list.requestScrollToItem(place.toInt(), (place % 1 * row).roundToInt())
    }
}

/**
 * A list with a handle beside it, which can be pulled to any place in it, as in the Windows
 * app. It says which of the `rows` is there. `before` is how many things stand above them.
 * Lists of less than two pages have none.
 */
@Composable
fun Gripped(list: LazyListState, rows: Int, before: Int = 1, content: @Composable () -> Unit) {
    val paint = LocalPaint.current
    val haptic = LocalHapticFeedback.current
    val extent = remember(list) { Extent(list) }
    val isLong by remember(extent) { derivedStateOf { extent.isLong } }
    var held by remember { mutableStateOf(false) }
    // While it is held it is where the finger is, and the list follows as well as it can.
    var pulled by remember { mutableFloatStateOf(0f) }
    val room = room()
    val (top, bottom) = with(LocalDensity.current) { room.calculateTopPadding().toPx() to room.calculateBottomPadding().toPx() }
    val edge = room.calculateEndPadding(LocalLayoutDirection.current)
    val side = with(LocalDensity.current) { edge.toPx() }
    val shortest = with(LocalDensity.current) { SHORTEST.toPx() }
    val lit by animateFloatAsState(if (held) 1f else 0f, label = "grip")
    val awake by animateFloatAsState(if (held || list.isScrollInProgress) 1f else 0.5f, tween(if (held) 80 else 400), label = "grip light")
    fun part() = if (held) pulled else extent.part
    fun handle(line: Float) = (line * extent.seen / (rows + before).coerceAtLeast(1)).coerceIn(shortest, maxOf(shortest, line / 2))
    val ends by rememberUpdatedState(top to bottom)
    val right by rememberUpdatedState(side)
    val long by rememberUpdatedState(rows + before)
    Box(
        Modifier.fillMaxSize().pointerInput(list) {
            awaitEachGesture {
                // It is asked before the list is, which would take every finger for itself.
                val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val line = size.height - ends.first - ends.second
                val tall = (line * extent.seen / long.coerceAtLeast(1)).coerceIn(shortest, maxOf(shortest, line / 2))
                val at = ends.first + extent.part * (line - tall)
                val near = AROUND.toPx()
                if (!extent.isLong || first.position.x < size.width - right - REACH.toPx() || first.position.y !in at - near..at + tall + near) return@awaitEachGesture
                first.consume()
                pulled = extent.part
                held = true
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                try {
                    while (true) {
                        val now = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == first.id } ?: break
                        now.consume()
                        if (!now.pressed) break
                        pulled = ((now.position.y - (first.position.y - at) - ends.first) / (line - tall).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        extent.go(pulled)
                    }
                } finally {
                    held = false
                }
            }
        }.drawWithContent {
            drawContent()
            if (!isLong) return@drawWithContent
            val line = size.height - top - bottom
            val tall = handle(line)
            val wide = (4f + 5f * lit).dp.toPx()
            val color = lerp(paint.wash(0.5f), paint.accent, lit)
            drawRoundRect(color.copy(alpha = color.alpha * awake), Offset(size.width - side - wide - 4.dp.toPx(), top + part() * (line - tall)), Size(wide, tall), CornerRadius(wide / 2))
        },
    ) {
        content()
        if (!isLong) return@Box
        // For those who listen to what is on the screen instead of looking at it.
        Box(Modifier.align(Alignment.CenterEnd).width(1.dp).fillMaxHeight().padding(vertical = 120.dp).testTag("grip").semantics {
            contentDescription = "Place in the list"
            progressBarRangeInfo = ProgressBarRangeInfo(part(), 0f..1f)
            setProgress { extent.go(it); true }
        })
        if (held) {
            val row by remember(extent, rows, before) { derivedStateOf { (extent.middle - before).toInt().coerceIn(0, (rows - 1).coerceAtLeast(0)) + 1 } }
            Box(
                Modifier.align(Alignment.TopEnd).offset {
                    val line = list.layoutInfo.viewportSize.height - top - bottom
                    val tall = handle(line)
                    IntOffset(-(side + 30.dp.toPx()).roundToInt(), (top + pulled * (line - tall) + tall / 2 - 18.dp.toPx()).roundToInt())
                }.height(36.dp).clip(CircleShape).drawBehind { drawRect(paint.accent) }.padding(horizontal = 15.dp),
                Alignment.Center,
            ) { Words("$row of $rows", size = 15, weight = 700, color = { paint.onAccent }) }
        }
    }
}
