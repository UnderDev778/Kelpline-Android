package kelpline

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** A song that is to be kept somewhere, and the button that was pressed for it. */
class Keeping(val song: Song, val from: Rect? = null) {
    /** Where it was put since this is open. Spotify isn't asked what its playlists have. */
    var put by mutableStateOf<Set<String>>(emptySet())
}

/** The plus for the song that is on. It is a tick once the song is kept somewhere. */
@Composable
fun PlusButton(song: Song, side: Dp = 44.dp, glyph: Dp = 24.dp) {
    val app = App.it
    val paint = LocalPaint.current
    var at by remember { mutableStateOf(Rect.Zero) }
    val kept = app.loved || app.holding.isNotEmpty()
    IconButton(
        if (kept) Icons.kept else Icons.plus, if (kept) "Kept. Change where" else "Add it to Liked songs or a playlist",
        Modifier.onGloballyPositioned { at = it.boundsInRoot() }, side, glyph, color = { if (kept) paint.accent else paint.text },
    ) { app.keeping = Keeping(song, at) }
}

/** All the places a song can be kept in, in a small panel beside the button. */
@Composable
fun Keep() {
    val app = App.it
    val paint = LocalPaint.current
    // What it shows stays while it goes away.
    var last by remember { mutableStateOf<Keeping?>(null) }
    LaunchedEffect(app.keeping) { app.keeping?.let { last = it } }
    val close = { app.keeping = null }
    BackHandler(app.keeping != null) { close() }
    AnimatedVisibility(app.keeping != null, enter = fadeIn(tween(160)), exit = fadeOut(tween(160))) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(alpha = 0.34f)) }.pointerInput(Unit) { detectTapGestures { close() } })
    }
    var room by remember { mutableStateOf(Offset.Zero) }
    // It comes out of the button.
    var out by remember { mutableStateOf(TransformOrigin(0.9f, 1f)) }
    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().onGloballyPositioned { room = it.positionInRoot() }) {
        AnimatedVisibility(
            app.keeping != null, Modifier.layout { it, space ->
                val edge = 12.dp.roundToPx()
                val card = it.measure(Constraints(maxWidth = (space.maxWidth - 2 * edge).coerceAtLeast(0), maxHeight = (space.maxHeight - 2 * edge).coerceAtLeast(0)))
                layout(space.maxWidth, space.maxHeight) {
                    val from = last?.from?.takeIf { it != Rect.Zero }?.translate(-room)
                    val (w, h) = card.width to card.height
                    val least = edge.toFloat()
                    val x = (if (from != null) from.right - w else (space.maxWidth - w) / 2f).coerceIn(least, maxOf(least, space.maxWidth - w - least))
                    val above = from != null && from.top - h - 6.dp.toPx() >= least
                    val y = (if (from == null) space.maxHeight - h - least else if (above) from.top - h - 6.dp.toPx() else from.bottom + 6.dp.toPx())
                        .coerceIn(least, maxOf(least, space.maxHeight - h - least))
                    if (w > 0 && h > 0) out = TransformOrigin(if (from == null) 0.5f else ((from.center.x - x) / w).coerceIn(0f, 1f), if (from == null || above) 1f else 0f)
                    card.place(x.roundToInt(), y.roundToInt())
                }
            },
            enter = fadeIn(tween(120)) + scaleIn(tween(200), 0.8f, out), exit = fadeOut(tween(140)) + scaleOut(tween(140), 0.9f, out),
        ) { last?.let { Places(it) } }
    }
}

@Composable
private fun Places(now: Keeping) {
    val app = App.it
    val paint = LocalPaint.current
    val song = now.song
    var naming by remember(now) { mutableStateOf(false) }
    val liked by produceState<Boolean?>(null, now, app.version) { value = runCatching { Core.call("is_liked", "uri" to song.uri) as Boolean }.getOrDefault(false) }
    val holding by produceState(emptySet<String>(), now, app.version) { value = app.holding(song) }
    // Only playlists on this phone take its files.
    val whole = app.canLike(song)
    val lists = app.playlists.filter { it.uri.startsWith("open:playlist:") || whole && it.uri.startsWith("spotify:playlist:") }
    val shape = 22.dp
    Column(
        Modifier.widthIn(max = 320.dp).fillMaxWidth().clip(paint.round(22)).drawBehind { drawRect(paint.sheet); edge(paint, CornerRadius(shape.toPx() * paint.corners)) }
            .pointerInput(Unit) { detectTapGestures { } }.padding(vertical = 8.dp).testTag("keep"),
    ) {
        Words("Add to", Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp), 17, 700)
        Words(song.name, Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp), 14, color = { paint.muted })
        Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) {
            if (whole) Spot("Liked songs", null, liked == true, Icons.heartFull) { if (liked != null) app.like(song, liked != true) }
            app.here(song)?.let { Spot("On this phone", "Plays without internet", true, Icons.save, pressed = null) }
                ?: if (song.isFile) Spot("On this phone", if (app.downloads.coming.any { it.song.uri == song.uri }) "On its way" else "To play it without internet", false, Icons.save) { app.downloads.get(listOf(song)) } else Unit
            for (tile in lists) {
                val own = tile.uri.startsWith("open:")
                val on = tile.uri in holding || tile.uri in now.put
                Spot(tile.name, tile.detail.ifEmpty { null }, on, Icons.queue, tile.image) {
                    app.change(if (on) "Taken out of ${tile.name}" else "Added to ${tile.name}") {
                        val there = if (own) song else app.onSpotify(song)
                        if (on) Core.call("remove", "uri" to tile.uri, "song" to there.uri) else Core.call("add", "uri" to tile.uri, "song" to there.json())
                        now.put = if (on) now.put - tile.uri else now.put + tile.uri
                    }
                }
            }
        }
        if (naming) NameField("New playlist", "Create", ready = true) { name ->
            naming = false
            app.change("Added to $name") {
                val new = tileOf(Core.thing("create", "name" to name, "song" to song.json()))
                Core.call("add", "uri" to new.uri, "song" to (if (whole) app.onSpotify(song) else song).json())
                now.put += new.uri
            }
        } else Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp).press(paint.round(14)) { naming = true }.padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(40.dp), Alignment.Center) { Glyph(Icons.add) { paint.accent } }
            Words("New playlist", Modifier.padding(start = 12.dp), 16, 600, color = { paint.accent })
        }
    }
}

/** One place for a song, and whether it is there. */
@Composable
private fun Spot(name: String, detail: String?, on: Boolean, icon: Icon, image: String? = null, pressed: (() -> Unit)? = {}) {
    val paint = LocalPaint.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).then(if (pressed != null) Modifier.press(paint.round(14), pressed = pressed) else Modifier)
            .semantics { toggleableState = ToggleableState(on); role = Role.Checkbox }.padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (image != null) Cover(image, paint.round(8), Modifier.size(40.dp), Covers.SMALL)
        else Box(
            Modifier.size(40.dp).clip(paint.round(8)).drawBehind { drawRect(Brush.linearGradient(listOf(paint.second.copy(alpha = 0.34f), paint.accent.copy(alpha = 0.14f)))) },
            Alignment.Center,
        ) { Glyph(icon, side = 20.dp) { paint.accent } }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Words(name, size = 16, weight = 600)
            if (detail != null) Words(detail, size = 13, color = { paint.muted })
        }
        Box(Modifier.size(24.dp).drawBehind { if (on) drawCircle(paint.accent) else drawCircle(paint.muted, size.minDimension / 2 - 1.dp.toPx(), style = Stroke(1.5.dp.toPx())) }, Alignment.Center) {
            if (on) Glyph(Icons.check, side = 17.dp) { paint.onAccent } else Spacer(Modifier.width(1.dp))
        }
    }
}
