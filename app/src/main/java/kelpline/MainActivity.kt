package kelpline

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(saved: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(saved)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent {
            CompositionLocalProvider(LocalPaint provides App.it.paint) { Root() }
        }
    }

    override fun onResume() {
        super.onResume()
        App.it.seen = true
        App.it.updates.seen()
    }

    override fun onPause() {
        super.onPause()
        App.it.seen = false
    }

    override fun onStop() {
        super.onStop()
        App.it.player.keep()
    }
}

@Composable
fun Logo(modifier: Modifier) = Image(painterResource(R.drawable.logo), null, modifier)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Root() {
    val app = App.it
    val paint = LocalPaint.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val curtain = remember { Curtain() }
    val behind = rememberGraphicsLayer()
    LaunchedEffect(paint.to.light) {
        val window = (view.context as ComponentActivity).window
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = paint.to.light
            isAppearanceLightNavigationBars = paint.to.light
        }
    }
    LaunchedEffect(app.colours) { app.colours?.let { if (it != paint.to) paint.go(it) } }
    // The light drifts while music plays. It is slow, so few pictures a second are enough, and
    // more are only drawn for what can be seen turning or coming closer.
    val owner = LocalLifecycleOwner.current
    val playing = app.player.playing
    val lively = paint.moves && (playing || paint.alwaysMoves)
    val every = if (paint.backdrop != "light" || paint.stand == "record" || paint.stand == "tape") 33L else 66L
    LaunchedEffect(lively, playing, every) {
        if (lively) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(every)
                paint.time = (paint.time + every / 1000f) % 48_000f
                if (playing) paint.turned = (paint.turned + every / 1000f) % 48_000f
            }
        }
    }
    FollowTilt(paint)
    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        if (!app.welcomed) {
            Welcome()
        } else {
            // Behind the open page of the song nothing is seen, so nothing is drawn.
            val covered by remember { derivedStateOf { curtain.part.value >= 1f && app.player.song != null } }
            Box(Modifier.fillMaxSize().drawWithContent { if (!covered) drawContent() }.seenThrough(behind).lights(paint)) { Pages() }
            var tall by remember { mutableStateOf(1f) }
            val open: () -> Unit = { scope.launch { curtain.open() } }
            val here = if (app.player.song != null) paint.player else ""
            // Glass floats over the pages. What isn't glass lies at the edge of the screen.
            val floats = paint.surface == "glass"
            if (here == "top") Box(
                Modifier.align(Alignment.TopCenter).drawWithContent { if (!covered) drawContent() }
                    .then(if (floats) Modifier.statusBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp).frosted(behind, paint, 28.dp) else Modifier.ledge(paint, top = true).statusBarsPadding()),
            ) { Mini(open = open) }
            // On a phone that lies on its side there is no room for two bars above each other.
            val low = LocalConfiguration.current.screenHeightDp < 480
            Column(
                Modifier.align(Alignment.BottomCenter).drawWithContent { if (!covered) drawContent() }
                    .then(if (floats) Modifier.navigationBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp) else Modifier.ledge(paint, top = false).navigationBarsPadding()),
                Arrangement.spacedBy(if (floats) 8.dp else 0.dp),
            ) {
                val song: @Composable (Modifier) -> Unit = { Mini((if (floats) it.frosted(behind, paint, 28.dp) else it).pulls(curtain, tall), open) }
                if (here == "docked" && !low) song(Modifier)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (here == "docked" && low) song(Modifier.weight(1f))
                    Tabs(behind, Modifier.weight(1f), attached = !floats)
                    if (here == "floating") Bubble((if (floats) Modifier.frosted(behind, paint, 32.dp) else Modifier).pulls(curtain, tall), open)
                }
            }
            Box(Modifier.fillMaxSize().onSizeChanged { tall = it.height.toFloat() }) { NowPage(curtain) }
        }
        app.player.problem?.let { app.tell(it); app.player.problem = null }
        Menu(curtain)
        app.visit?.let { VisitPage(it) }
        Said()
    }
}

@Composable
private fun Pages() {
    val app = App.it
    val states = rememberSaveableStateHolder()
    BackHandler(app.places.size > 1) { app.back() }
    AnimatedContent(
        app.places.last(), Modifier.fillMaxSize().imePadding(), label = "page",
        transitionSpec = { (fadeIn(tween(220, 60)) + scaleIn(tween(260, 40), 0.985f)) togetherWith fadeOut(tween(110)) },
    ) { place -> states.SaveableStateProvider(place.toString()) { CompositionLocalProvider(LocalMemory provides remember { app.memory(place) }) { Page(place) } } }
}

/** What can be done with a song. It comes up from the bottom. */
@Composable
private fun Menu(curtain: Curtain) {
    val app = App.it
    val paint = LocalPaint.current
    val scope = rememberCoroutineScope()
    // What it shows stays while it goes away.
    var last by remember { mutableStateOf<Pair<Song, String?>?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf(false) }
    LaunchedEffect(app.menu) { app.menu?.let { last = it; choosing = false; timing = false } }
    val close = { app.menu = null }
    BackHandler(app.menu != null) { if (choosing || timing) { choosing = false; timing = false } else close() }
    AnimatedVisibility(app.menu != null, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(alpha = 0.5f)) }.pointerInput(Unit) { detectTapGestures { close() } })
    }
    Box(Modifier.fillMaxSize().imePadding(), Alignment.BottomCenter) {
        AnimatedVisibility(app.menu != null, enter = slideInVertically(tween(260)) { it }, exit = slideOutVertically(tween(200)) { it }) {
            val (song, list) = last ?: return@AnimatedVisibility
            Column(
                Modifier.padding(horizontal = 10.dp).navigationBarsPadding().padding(bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp * paint.corners))
                    .drawBehind { drawRect(paint.sheet); edge(paint, CornerRadius(26.dp.toPx() * paint.corners)) }.pointerInput(Unit) { detectTapGestures { } }.heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()).padding(vertical = 12.dp).testTag("menu"),
            ) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(song.small, paint.round(9), Modifier.size(48.dp), Covers.SMALL)
                    Column(Modifier.padding(start = 12.dp)) {
                        Words(song.name, size = 17, weight = 700)
                        Words(song.by, size = 14, color = { paint.muted })
                    }
                }
                if (timing) {
                    listOf(15 to "In 15 minutes", 30 to "In 30 minutes", 45 to "In 45 minutes", 60 to "In an hour", -1 to "After this song", 0 to "Don't stop").forEach { (minutes, name) ->
                        Choice(if (minutes == 0) Icons.close else Icons.pause, name) {
                            app.player.stopLater(minutes)
                            app.said = if (minutes == 0) "The music goes on" else "The music stops ${name.replaceFirstChar { it.lowercase() }}"
                            close()
                        }
                    }
                } else if (choosing) {
                    // Only playlists on this phone take its files.
                    val here = !app.canLike(song)
                    val own = app.playlists.filter { it.uri.startsWith("open:playlist:") || !here && it.uri.startsWith("spotify:playlist:") }
                    own.forEach { tile ->
                        Choice(Icons.queue, tile.name) { app.change("Added to ${tile.name}") { Core.call("add", "uri" to tile.uri, "song" to (if (tile.uri.startsWith("open:")) song else app.onSpotify(song)).json()) }; close() }
                    }
                    NameField("New playlist", "Create") { name ->
                        app.change("Added to $name") {
                            val new = tileOf(Core.thing("create", "name" to name, "song" to song.json()))
                            Core.call("add", "uri" to new.uri, "song" to (if (here) song else app.onSpotify(song)).json())
                        }
                        close()
                    }
                } else {
                    Choice(Icons.next, "Play next") { app.player.playNext(song); app.said = "Plays next"; close() }
                    Choice(Icons.enqueue, "Add to the queue") { app.player.enqueue(song); app.said = "Added to the queue"; close() }
                    if (app.canLike(song)) Choice(Icons.heart, "Add to Liked songs") { app.like(song, true); close() }
                    Choice(Icons.add, "Add to a playlist") { choosing = true }
                    if (song == app.player.song) Choice(Icons.pause, "Stop the music later") { timing = true }
                    Choice(Icons.block, "Never play this song") { app.neverPlay(song.uri, song.name); app.said = "Never again. You can change it in the settings."; close() }
                    song.artists.firstOrNull()?.let { artist ->
                        artist.uri?.let { uri -> Choice(Icons.block, "Never play ${artist.name}") { app.neverPlay(uri, artist.name); app.said = "Never again. You can change it in the settings."; close() } }
                    }
                    if (list != null) Choice(Icons.minus, "Take it out of this playlist") {
                        app.change("Taken out") { Core.call("remove", "uri" to list, "song" to song.uri) }
                        close()
                    }
                    val go = { tile: Tile -> close(); scope.launch { curtain.close() }; app.open(tile) }
                    song.album?.takeIf { it.uri != null }?.let { album ->
                        Choice(Icons.disc, "Go to the album") { go(Tile(album.uri!!, album.name, song.by, image = song.image)) }
                    }
                    song.artists.filter { it.uri != null }.forEach { artist ->
                        Choice(Icons.person, artist.name) { go(Tile(artist.uri!!, artist.name)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Choice(icon: Icon, name: String, pressed: () -> Unit) {
    val paint = LocalPaint.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).press(paint.round(14), pressed = pressed).padding(horizontal = 14.dp, vertical = 13.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Glyph(icon) { paint.accent }
        Words(name, size = 17)
    }
}

/** A short word about what was just done. */
@Composable
private fun Said() {
    val app = App.it
    val paint = LocalPaint.current
    var last by remember { mutableStateOf("") }
    app.said?.let { last = it }
    LaunchedEffect(app.said) { if (app.said != null) { delay(if (app.deed?.words == app.said) 6000 else 3200); app.said = null } }
    Box(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp), Alignment.TopCenter) {
        AnimatedVisibility(app.said != null, enter = fadeIn() + slideInVertically { -it }, exit = fadeOut() + slideOutVertically { -it }) {
            Row(Modifier.clip(paint.round(18)).drawBehind { drawRect(paint.sheet) }.glass(paint, 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(last, Modifier.weight(1f, fill = false).padding(horizontal = 18.dp, vertical = 12.dp), 15, 600, lines = 4)
                app.deed?.takeIf { it.words == last }?.let { deed ->
                    Words(deed.name, Modifier.press(paint.round(18)) { app.deed = null; app.said = null; deed.run() }.padding(horizontal = 18.dp, vertical = 12.dp), 15, 700, color = { paint.accent })
                }
            }
        }
    }
}
