package kelpline

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.text.Normalizer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Something that is read from elsewhere. */
sealed interface Load<out T> {
    data object Wait : Load<Nothing>
    class Ready<T>(val it: T) : Load<T>
    class Failed(val why: String) : Load<Nothing>
}

/** Reads it once. Whoever comes back to the page finds it as it was. */
@Composable
fun <T> load(vararg keys: Any?, read: suspend () -> T): State<Load<T>> {
    val memory = LocalMemory.current
    val key = listOf(*keys)
    @Suppress("UNCHECKED_CAST")
    fun known() = memory[key] as? Load.Ready<T>
    return produceState(known() ?: Load.Wait, *keys) {
        value = known() ?: try {
            Load.Ready(read()).also { memory[key] = it }
        } catch (problem: Core.Problem) {
            Load.Failed(problem.message.orEmpty())
        }
    }
}

/** Whether Android allows something, and a way to ask for it. */
class May(val given: Boolean, val ask: () -> Unit)

/** What isn't needed on this phone is nothing, and always allowed. */
@Composable
fun rememberMay(permission: String?): May {
    val app = App.it
    fun now() = permission == null || app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    var given by remember(permission) { mutableStateOf(now()) }
    var asked by remember { mutableLongStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        given = yes
        if (yes) app.refresh()
        // Once it was refused twice, Android answers at once and shows nothing any more.
        if (!yes && SystemClock.elapsedRealtime() - asked < 400) {
            app.said = "Android doesn't ask again. Allow it here, under Permissions."
            app.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    LifecycleResumeEffect(permission) {
        given = now()
        onPauseOrDispose { }
    }
    return May(given) {
        asked = SystemClock.elapsedRealtime()
        permission?.let(ask::launch)
    }
}

/** What pages leave free for the bars at the top and at the bottom. */
@Composable
fun room(top: Dp = 8.dp): PaddingValues {
    val app = App.it
    val paint = app.paint
    val song = if (app.player.song != null) paint.player else ""
    // A phone on its side has a camera or buttons there.
    val sides = WindowInsets.navigationBars.union(WindowInsets.displayCutout).asPaddingValues()
    val way = LocalLayoutDirection.current
    return PaddingValues(
        start = sides.calculateStartPadding(way), end = sides.calculateEndPadding(way),
        top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + top + if (song == "top") 72.dp else 0.dp,
        bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 96.dp + if (song == "docked" && LocalConfiguration.current.screenHeightDp >= 480) 76.dp else 0.dp,
    )
}

@Composable
fun Page(place: Place) = when (place) {
    Place.Home -> Home()
    Place.Search -> Search()
    Place.Library -> Library()
    Place.Look -> LookPage()
    Place.Liked -> Songs("Liked songs", null) { Shelf.thing("liked", "from" to it) }
    Place.Account -> AccountPage()
    Place.Devices -> DevicesPage()
    Place.Sound -> SoundPage()
    Place.Paste -> PastePage()
    is Place.Options -> OptionsPage(place.part)
    Place.Downloads -> DownloadsPage()
    Place.Door -> DoorPage()
    Place.Free -> FreePage()
    is Place.Release -> ReleasePage(place.tile)
    Place.Files -> Files()
    is Place.Playlist -> Songs(place.tile.name, place.tile) { Shelf.thing("playlist", "uri" to place.tile.uri, "from" to it) }
    is Place.Album -> AlbumPage(place.tile)
    is Place.Artist -> ArtistPage(place.tile)
}

// Home.

@Composable
private fun Home() {
    val app = App.it
    val home = app.home
    LaunchedEffect(app.version) { app.load() }
    LazyColumn(Modifier.fillMaxSize().testTag("home"), contentPadding = room()) {
        item {
            Row(Modifier.padding(start = 18.dp, end = 10.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Logo(Modifier.size(30.dp))
                Words("Kelpline", Modifier.weight(1f).padding(start = 10.dp), 24, 800)
                Who { app.go(Place.Account) }
            }
        }
        val updates = app.updates
        if (updates.fresh != null) item { FreshCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        if (updates.new != null && updates.later != updates.new?.number) item { UpdateCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), later = true) }
        if (app.offline) offline(app.stock)
        shelf("Heard lately", home.heard.distinctBy { it.uri }.take(14))
        if (home.often.isNotEmpty()) {
            item { Title("Your most played songs this month") }
            item { Chart(home.often, "Your most played songs") }
        }
        tiles("Your artists", home.favourites)
        shelf("You may like", home.forYou)
        if (home.popular.isNotEmpty()) {
            item { Title("Popular where you are") }
            item { Chart(home.popular.take(24), "Popular where you are") }
        }
        tiles("New and popular albums", home.albums)
        tiles("Artists", home.artists)
        if (app.looking) item { Note("Looking for music that you may like…") }
        if (app.freeAccount) item { AccountCard(Modifier.padding(16.dp)) }
        app.accountProblem?.takeIf { !app.offline && app.account == null && (app.code.isNotEmpty() || app.checking) }?.let { problem -> item { Note(problem) } }
        app.homeProblem?.takeIf { !app.offline }?.let { problem ->
            item { Note(problem) }
            item { Box(Modifier.fillMaxWidth(), Alignment.Center) { TextButton("Try again") { app.load() } } }
        }
    }
}

/** What plays without internet, on top of the home page. */
private fun LazyListScope.offline(songs: List<Song>) {
    item("offline") {
        val app = App.it
        val paint = LocalPaint.current
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(Icons.save) { paint.accent }
                Words("You're offline", Modifier.padding(start = 12.dp), 17, 700)
            }
            Words(
                if (songs.isEmpty()) "Nothing is on this phone yet. With internet you can get songs under Downloads, and then they play anywhere." else "The music on this phone plays anyway.",
                size = 14, lines = 4, color = { paint.muted },
            )
            if (songs.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { PlayButtons(songs, "On this phone") }
            else TextButton("Downloads") { app.go(Place.Downloads) }
        }
    }
    if (songs.isEmpty()) return
    item { Title("On this phone") }
    item { Chart(songs.take(40), "On this phone") }
}

/** How large covers are in a row of them. */
private fun wide() = if (App.it.paint.big) 198.dp else 148.dp

private fun LazyListScope.shelf(title: String, songs: List<Song>) {
    if (songs.isEmpty()) return
    item(title) {
        Column {
            Title(title)
            LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(songs, { i, song -> "$i ${song.uri}" }) { i, song ->
                    TileView(Tile(song.uri, song.name, song.by, image = song.image), wide()) {
                        if (App.it.player.canPlay(song)) App.it.player.play(songs, i, title) else App.it.refuse(song)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.tiles(title: String, all: List<Tile>) {
    if (all.isEmpty()) return
    item(title) {
        Column {
            Title(title)
            LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(all, { it.uri }) { tile -> TileView(tile, if (tile.isArtist) wide() * 0.8f else wide()) { App.it.open(tile) } }
            }
        }
    }
}

/** Songs four high, to be swiped sideways. */
@Composable
private fun Chart(songs: List<Song>, name: String) = LazyHorizontalGrid(
    GridCells.Fixed(4), Modifier.fillMaxWidth().height(if (App.it.paint.slim) 212.dp else if (App.it.paint.roomy) 336.dp else 262.dp), contentPadding = PaddingValues(horizontal = 4.dp),
) {
    itemsIndexed(songs) { i, song ->
        SongRow(song, Modifier.width(330.dp)) { App.it.player.play(songs, i, name) }
    }
}

// Search.

private class Found(val songs: List<Song>, val artists: List<Tile>, val albums: List<Tile>, val playlists: List<Tile>)

@Composable
private fun Search() {
    var text by rememberSaveable { mutableStateOf("") }
    var all by rememberSaveable { mutableStateOf(false) }
    val app = App.it
    val memory = LocalMemory.current
    @Suppress("UNCHECKED_CAST")
    val found by produceState(memory["found"] as Load<Found>?, text, app.account) {
        val wanted = text.trim()
        // Coming back finds it as it was, unless somebody else is connected now.
        if (wanted to app.account == memory["text"]) return@produceState
        all = false
        memory["text"] = null
        memory["found"] = null
        if (wanted.isEmpty()) return@produceState run { value = null }
        delay(400)
        value = value.takeIf { it is Load.Ready } ?: Load.Wait
        value = try {
            val r = Core.thing("search", "text" to wanted)
            Load.Ready(Found(r.songs("songs"), r.tiles("artists"), r.tiles("albums"), r.tiles("playlists"))).also { memory["text"] = wanted to app.account; memory["found"] = it }
        } catch (problem: Core.Problem) {
            Load.Failed(problem.message.orEmpty())
        }
    }
    // The music on this phone is there at once, and without internet.
    val files by produceState(emptyList<Song>(), app.version) { value = app.files() }
    val own = remember(text, files) { fitting(files, text) }
    LaunchedEffect(text, found) {
        if (own.isEmpty() && (found as? Load.Ready)?.it?.songs.isNullOrEmpty()) return@LaunchedEffect
        // Only what somebody stays with was meant.
        delay(2000)
        app.searched(text)
    }
    LazyColumn(Modifier.fillMaxSize().testTag("search"), contentPadding = room()) {
        item { SearchField(text, "What do you want to hear?") { text = it } }
        if (own.isNotEmpty()) {
            item { Title("On this phone") }
            itemsIndexed(own.take(5)) { i, song -> SongRow(song) { app.player.play(own, i, "On this phone") } }
        }
        when (val now = found) {
            null -> if (text.isBlank()) {
                if (app.searched.isEmpty()) item { Note("Songs, artists and albums. Type a name.") }
                else {
                    item { Title("Searched lately") }
                    items(app.searched, { it }) { old -> Searched(old) { text = old } }
                    item { Box(Modifier.padding(start = 18.dp, top = 10.dp)) { TextButton("Forget them all") { app.forgetSearched() } } }
                }
            }
            Load.Wait -> item { Note("Searching…") }
            is Load.Failed -> item { Note(now.why) }
            is Load.Ready -> with(now.it) {
                if (own.isEmpty() && songs.isEmpty() && artists.isEmpty() && albums.isEmpty()) item { Note("Nothing was found for “$text”.") }
                tiles("Artists", artists)
                if (songs.isNotEmpty()) item { Title("Songs") }
                itemsIndexed(if (all) songs else songs.take(6)) { i, song -> SongRow(song) { app.player.play(songs, i, "Search") } }
                if (!all && songs.size > 6) item {
                    Box(Modifier.padding(start = 18.dp, top = 8.dp)) { TextButton("Show all ${songs.size}") { all = true } }
                }
                tiles("Albums", albums)
                tiles("Playlists", playlists)
            }
        }
    }
}

/** Songs that have all of these words in their name, artist or album, however they are written. */
fun fitting(songs: List<Song>, text: String): List<Song> {
    fun plain(words: String) = Normalizer.normalize(words, Normalizer.Form.NFD).filterNot { it.category == CharCategory.NON_SPACING_MARK }.lowercase()
    val words = plain(text).split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    return songs.filter { song -> plain("${song.name} ${song.by} ${song.album?.name.orEmpty()}").let { all -> words.all { it in all } } }
}

/** Something that was looked for before. */
@Composable
private fun Searched(text: String, pressed: () -> Unit) {
    val paint = LocalPaint.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).press(paint.round(14), pressed = pressed).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(Icons.clock, side = 20.dp) { paint.muted }
        Words(text, Modifier.weight(1f).padding(horizontal = 14.dp), 16)
        IconButton(Icons.close, "Forget $text", glyph = 16.dp, color = { paint.muted }) { App.it.forgetSearched(text) }
    }
}

/** What an empty field is for, for those who have the screen read to them. */
private fun Modifier.says(hint: String, text: String) = semantics { if (text.isEmpty()) contentDescription = hint }

@Composable
fun SearchField(text: String, hint: String, change: (String) -> Unit) {
    val paint = LocalPaint.current
    val focus = LocalFocusManager.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(52.dp).glass(paint, 18.dp, 0.09f).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(Icons.search) { paint.muted }
        Box(Modifier.weight(1f).padding(horizontal = 12.dp), Alignment.CenterStart) {
            if (text.isEmpty()) Words(hint, size = 17, color = { paint.muted })
            BasicTextField(
                text, change, Modifier.fillMaxWidth().says(hint, text).testTag("field"), singleLine = true,
                textStyle = TextStyle(color = paint.text, fontSize = 17.sp, fontFamily = Sofia, fontWeight = FontWeight.SemiBold),
                cursorBrush = SolidColor(paint.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            )
        }
        if (text.isNotEmpty()) IconButton(Icons.close, "Empty the search") { change("") }
    }
}

// Library.

@Composable
private fun Library() {
    val app = App.it
    var naming by rememberSaveable { mutableStateOf(false) }
    val place = rememberLazyListState()
    Gripped(place, app.playlists.size, if (naming) 5 else 4) { LazyColumn(Modifier.fillMaxSize().testTag("library"), place, contentPadding = room()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Title("Library", Modifier.weight(1f), 28)
                IconButton(Icons.enqueue, "Playlist from a list") { app.go(Place.Paste) }
                IconButton(Icons.add, "New playlist", Modifier.padding(end = 10.dp)) { naming = !naming }
            }
        }
        if (naming) item {
            NameField("Name of the playlist", "Create", ready = true) { name ->
                naming = false
                app.change { app.open(tileOf(Core.thing("create", "name" to name))) }
            }
        }
        item { Entry(Icons.heartFull, "Liked songs", if (app.account != null) "From your Spotify account" else "Kept on this phone") { app.go(Place.Liked) } }
        item { Entry(Icons.save, "Downloads", "Your files, songs from your PC and free music") { app.go(Place.Downloads) } }
        item { Entry(Icons.files, "On this phone", "All music files that are here") { app.go(Place.Files) } }
        items(app.playlists, { it.uri }) { tile ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).press(LocalPaint.current.round(14)) { app.open(tile) }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(tile.image, LocalPaint.current.round(10), Modifier.size(54.dp), Covers.SMALL)
                Column(Modifier.padding(start = 14.dp)) {
                    Words(tile.name, size = 17, weight = 600)
                    Words(tile.detail.ifEmpty { "Playlist" }, size = 14, color = { app.paint.muted })
                }
            }
        }
    } }
}

@Composable
fun Entry(icon: Icon, name: String, detail: String, pressed: () -> Unit) {
    val paint = LocalPaint.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).press(paint.round(14), pressed = pressed).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(54.dp).clip(paint.round(10)).drawBehind {
                drawRect(Brush.linearGradient(listOf(paint.second.copy(alpha = 0.34f), paint.accent.copy(alpha = 0.14f))))
            },
            Alignment.Center,
        ) { Glyph(icon) { paint.accent } }
        Column(Modifier.padding(start = 14.dp)) {
            Words(name, size = 17, weight = 600)
            Words(detail, size = 14, color = { paint.muted })
        }
    }
}

/** A place for a name. Where somebody has just asked for it, it is `ready` to be typed into. */
@Composable
fun NameField(hint: String, button: String, ready: Boolean = false, done: (String) -> Unit) {
    val paint = LocalPaint.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(ready) { if (ready) focus.requestFocus() }
    var name by remember { mutableStateOf("") }
    val go = {
        if (name.isNotBlank()) {
            done(name.trim())
            name = ""
        }
    }
    Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(48.dp).glass(paint, 18.dp, 0.09f).padding(horizontal = 16.dp), Alignment.CenterStart) {
            if (name.isEmpty()) Words(hint, size = 16, color = { paint.muted })
            BasicTextField(
                name, { name = it }, Modifier.fillMaxWidth().focusRequester(focus).says(hint, name).testTag("name"), singleLine = true, cursorBrush = SolidColor(paint.accent),
                textStyle = TextStyle(color = paint.text, fontSize = 16.sp, fontFamily = Sofia),
                keyboardActions = KeyboardActions(onDone = { go() }),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        }
        TextButton(button, main = true) { go() }
    }
}

// Lists of songs.

private enum class Order(val word: String) { Own("In its own order"), Name("By name"), Artist("By artist"), Album("By album"), Longest("Longest first") }

/** A list that is read in parts, as some have thousands of songs. */
private class SongPages(var version: Int, val read: suspend (Int) -> JSONObject) {
    var songs by mutableStateOf<List<Song>>(emptyList())
    var total by mutableStateOf<Int?>(null)
    var problem by mutableStateOf<String?>(null)
    private var taken by mutableIntStateOf(0)
    private val turn = Mutex()
    /** How many come in one part, once that is known. */
    private var step = 0
    val whole get() = total.let { it != null && taken >= it }
    /** How many songs there are, also those that aren't here yet. */
    val all get() = if (whole) songs.size else maxOf(songs.size, (total ?: 0) - taken + songs.size)

    /** Reads on. Whoever pulls the list far down gets a few parts at once. */
    suspend fun more(parts: Int = 1) = turn.withLock {
        if (whole) return@withLock
        try {
            val starts = if (step == 0) listOf(taken) else List(parts) { taken + it * step }.filter { it == taken || it < (total ?: 0) }
            val pages = coroutineScope { starts.map { at -> async { read(at) } }.awaitAll() }
            for (page in pages) {
                val came = page.getInt("taken")
                taken += came
                total = if (came == 0) taken else page.getInt("total")
                songs = songs + page.songs("items")
                if (step == 0) step = came
                // The ones after a shorter one begin at the wrong place.
                if (came != step) break
            }
            problem = null
        } catch (e: Core.Problem) {
            problem = e.message
        }
    }

    /** Brings it up to date with the library, which has this version now. */
    suspend fun bring(now: Int) {
        if (total == null) more() else if (version != now) again()
        if (problem == null) version = now
    }

    /** Reads it again after a change, and only shows that once it is as long as before. */
    private suspend fun again() = turn.withLock {
        // Very long lists begin anew, as asking for all of it at once is too much.
        val until = if (taken > 400) 1 else taken
        val new = mutableListOf<Song>()
        var at = 0
        try {
            do {
                val page = read(at)
                val step = page.getInt("taken")
                new += page.songs("items")
                at += step
                total = if (step == 0) at else page.getInt("total")
            } while (step > 0 && at < until && at < (total ?: 0))
            songs = new
            taken = at
            problem = null
        } catch (e: Core.Problem) {
            problem = e.message
        }
    }
}

@Composable
private fun Songs(name: String, tile: Tile?, empty: String? = null, read: suspend (Int) -> JSONObject) {
    val app = App.it
    val memory = LocalMemory.current
    val list = remember(memory, name, app.account) { memory.keep("songs" to app.account) { SongPages(app.version, read) } }
    val scope = rememberCoroutineScope()
    var sure by remember { mutableStateOf(false) }
    val place = rememberLazyListState()
    var order by rememberSaveable { mutableStateOf(Order.Own) }
    var finding by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(list, app.version) { list.bring(app.version) }
    // More is read before the end is in sight, and all of it for sorting and finding.
    val near by remember(list) { derivedStateOf { (place.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > list.songs.size - 25 } }
    LaunchedEffect(list, near, list.songs.size) {
        if (!near || list.songs.isEmpty() || list.problem != null) return@LaunchedEffect
        val last = place.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        list.more(if (last > list.songs.size + 40) 4 else 1)
    }
    LaunchedEffect(list, order, finding, list.whole) { if (order != Order.Own || finding) while (!list.whole && list.problem == null) list.more() }
    val shown = remember(list.songs, order, text, finding) {
        val found = if (finding && text.isNotBlank()) list.songs.filter { song -> "${song.name} ${song.by} ${song.album?.name}".contains(text.trim(), ignoreCase = true) } else list.songs
        when (order) {
            Order.Own -> found
            Order.Name -> found.sortedBy { it.name.lowercase() }
            Order.Artist -> found.sortedBy { it.by.lowercase() }
            Order.Album -> found.sortedBy { it.album?.name.orEmpty().lowercase() }
            Order.Longest -> found.sortedByDescending { it.ms }
        }
    }
    val own = tile?.uri?.startsWith("open:") == true
    val mine = own || tile != null && app.account != null
    // Those that aren't here yet have their place already, so that one can go there.
    val blank = if (order == Order.Own && !(finding && text.isNotBlank()) && list.problem == null) list.all - list.songs.size else 0
    Gripped(place, shown.size + blank, if (finding) 2 else 1) { LazyColumn(Modifier.fillMaxSize().testTag("songs"), place, contentPadding = room()) {
        item("head") {
            Head(name, list.total?.let(::countOf).orEmpty(), tile?.image ?: list.songs.firstOrNull()?.image, false) {
                PlayButtons(shown, name)
                IconButton(Icons.search, "Find a song in here", on = finding) { finding = !finding; text = "" }
                IconButton(Icons.down, "Sort", on = order != Order.Own) {
                    order = Order.entries[(order.ordinal + 1) % Order.entries.size]
                    app.said = order.word
                }
                if (own && !sure) IconButton(Icons.bin, "Delete this playlist") { sure = true }
                if (own && sure) TextButton("Delete it") { app.change("“$name” is gone") { Core.call("drop", "uri" to tile.uri); app.back() } }
            }
        }
        if (finding) item("find") { Finder(text) { text = it } }
        // It stands where the rest of the songs would be.
        fun trouble() = list.problem?.let { problem ->
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Note(problem)
                    TextButton("Try again") {
                        scope.launch {
                            val before = list.songs.size
                            list.problem = null
                            list.bring(app.version)
                            if (list.problem == null && list.songs.size == before) list.more()
                        }
                    }
                }
            }
        }
        if (list.songs.isEmpty()) trouble()
        if (list.total == 0) item { Note(empty ?: if (tile == null) "Press the plus on a song, and it will be here." else "Hold a song anywhere to add it to this playlist.") }
        itemsIndexed(shown) { i, song -> SongRow(song, list = tile?.uri?.takeIf { mine }) { app.player.play(shown, i, name) } }
        items(blank) { Blank() }
        if (list.songs.isNotEmpty()) trouble()
    } }
}

@Composable
private fun Finder(text: String, change: (String) -> Unit) {
    val paint = LocalPaint.current
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(46.dp).glass(paint, 18.dp, 0.09f).padding(horizontal = 16.dp), Alignment.CenterStart) {
        if (text.isEmpty()) Words("Find in this list", size = 16, color = { paint.muted })
        BasicTextField(
            text, change, Modifier.fillMaxWidth(), singleLine = true, cursorBrush = SolidColor(paint.accent),
            textStyle = TextStyle(color = paint.text, fontSize = 16.sp, fontFamily = Sofia),
        )
    }
}

private fun countOf(songs: Int) = if (songs == 1) "1 song" else "$songs songs"

@Composable
private fun Files() {
    val app = App.it
    val may = rememberMay(App.AUDIO)
    if (may.given) return Songs("On this phone", null, "There is no music on this phone yet. Under Downloads are ways to get some.") {
        val all = app.files()
        JSONObject().put("items", JSONArray(all.map { it.json() })).put("total", all.size).put("taken", all.size)
    }
    Column(Modifier.fillMaxSize().padding(room()), Arrangement.Center, Alignment.CenterHorizontally) {
        Note("Android asks whether Kelpline may look for music on this phone. It reads nothing else, and nothing leaves the phone.")
        TextButton("Find my music", main = true) { may.ask() }
    }
}

@Composable
fun Head(name: String, detail: String, image: String?, round: Boolean, buttons: @Composable () -> Unit) {
    val paint = LocalPaint.current
    val app = App.it
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        IconButton(Icons.back, "Back", Modifier.padding(start = 8.dp)) { app.back() }
        Row(Modifier.padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(image, if (round) CircleShape else paint.round(18), Modifier.size(124.dp))
            Column(Modifier.padding(start = 18.dp)) {
                Words(name, size = 26, weight = 800, lines = 3)
                if (detail.isNotEmpty()) Words(detail, Modifier.padding(top = 4.dp), 15, lines = 2, color = { paint.muted })
            }
        }
        // On a narrow phone they go on below.
        FlowRow(Modifier.padding(start = 18.dp, end = 10.dp, top = 8.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { buttons() }
    }
}

@Composable
fun PlayButtons(songs: List<Song>, name: String) {
    val player = App.it.player
    TextButton("Play", main = true, icon = Icons.play) { player.play(songs, 0, name) }
    TextButton("Shuffle", icon = Icons.shuffle) {
        if (!player.shuffle) player.changeShuffle()
        if (songs.isNotEmpty()) player.play(songs, songs.indices.random(), name)
    }
}

private class AlbumData(val card: Tile, val songs: List<Song>)

/** Spotify gives the songs of a long album in parts. */
private suspend fun allOf(album: String, first: JSONObject): List<Song> {
    val all = first.songs("items").toMutableList()
    var taken = first.optInt("taken", all.size)
    while (taken < first.optInt("total", all.size)) {
        val more = Shelf.thing("album_more", "uri" to album, "from" to taken)
        if (more.optInt("taken") == 0) break
        all += more.songs("items")
        taken += more.getInt("taken")
    }
    return all
}

@Composable
private fun AlbumPage(tile: Tile) {
    val app = App.it
    val album by load(tile.uri) { Shelf.thing("album", "uri" to tile.uri).run { AlbumData(tileOf(getJSONObject("card")), allOf(tile.uri, getJSONObject("songs"))) } }
    val kept by produceState(false, app.version) { value = runCatching { Core.call("keeps", "uri" to tile.uri) as Boolean }.getOrDefault(false) }
    LazyColumn(Modifier.fillMaxSize().testTag("album"), contentPadding = room()) {
        val now = album
        val songs = (now as? Load.Ready)?.it?.songs.orEmpty()
        val card = (now as? Load.Ready)?.it?.card ?: tile
        item {
            Head(card.name, listOf(card.detail, card.year).filter { it.isNotEmpty() }.joinToString(" · "), tile.image ?: card.image, false) {
                PlayButtons(songs, card.name)
                IconButton(if (kept) Icons.check else Icons.add, if (kept) "Take it out of the library" else "Keep it in the library", on = kept) {
                    app.change { if (kept) Core.call("drop", "uri" to tile.uri) else Core.call("keep", "card" to card.copy(image = card.image ?: tile.image).json()) }
                }
            }
        }
        if (now is Load.Failed) item { Note(now.why) }
        itemsIndexed(songs) { i, song -> SongRow(song, number = i + 1) { app.player.play(songs, i, card.name) } }
    }
}

private class ArtistData(val card: Tile, val songs: List<Song>, val albums: List<Tile>, val singles: List<Tile>)

@Composable
private fun ArtistPage(tile: Tile) {
    val app = App.it
    val artist by load(tile.uri) {
        Shelf.thing("artist", "uri" to tile.uri).run { ArtistData(tileOf(getJSONObject("card")), songs("songs"), tiles("albums"), tiles("singles")) }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("artist"), contentPadding = room()) {
        val now = artist
        val songs = (now as? Load.Ready)?.it?.songs.orEmpty()
        item {
            Head(tile.name, "Artist", tile.image ?: songs.firstOrNull()?.image, true) { PlayButtons(songs, tile.name) }
        }
        when (now) {
            Load.Wait -> {}
            is Load.Failed -> item { Note(now.why) }
            is Load.Ready -> {
                if (songs.isNotEmpty()) item { Title("Popular") }
                itemsIndexed(songs.take(10)) { i, song -> SongRow(song) { app.player.play(songs, i, tile.name) } }
                tiles("Albums", now.it.albums)
                tiles("Singles", now.it.singles)
            }
        }
    }
}

/** The picture of whoever is connected. */
@Composable
private fun Who(pressed: () -> Unit) {
    val app = App.it
    val paint = LocalPaint.current
    val person = app.account
    Box(Modifier.size(44.dp).press(CircleShape, person?.name ?: "Connect Spotify", pressed = pressed), Alignment.Center) {
        when {
            person?.image != null -> Cover(person.image, CircleShape, Modifier.size(34.dp), Covers.SMALL)
            person != null -> Box(Modifier.size(34.dp).clip(CircleShape).drawBehind { drawRect(paint.accent.copy(alpha = 0.25f)) }, Alignment.Center) {
                Words(person.name.take(1).uppercase(), size = 16, weight = 700, color = { paint.accent })
            }
            else -> Glyph(Icons.person, side = 24.dp) { paint.text }
        }
    }
}

/** Everything that Spotify can play on now. */
@Composable
private fun DevicesPage() {
    val app = App.it
    // They come and go, so what was found before is never shown again.
    var again by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val devices by load(again) { (Core.call("devices") as JSONArray).things() }
    LazyColumn(Modifier.fillMaxSize().testTag("devices"), contentPadding = room()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(Icons.back, "Back", Modifier.padding(start = 8.dp)) { app.back() }
                Title("Play on", Modifier.weight(1f), 26)
                IconButton(Icons.repeat, "Look again", Modifier.padding(end = 10.dp)) { again = SystemClock.elapsedRealtime() }
            }
        }
        if (app.account == null) return@LazyColumn item { AccountCard(Modifier.padding(16.dp)) }
        when (val now = devices) {
            Load.Wait -> item { Note("Looking for devices…") }
            is Load.Failed -> item { Note(now.why) }
            is Load.Ready -> {
                items(now.it) { device ->
                    val id = device.optString("id")
                    val here = id == app.player.voice.device
                    val on = if (app.player.away == null) here else id == app.player.away?.uri
                    val kind = device.optString("kind").lowercase()
                    val icon = when {
                        "phone" in kind -> Icons.phone
                        "television" in kind -> Icons.television
                        "speaker" in kind -> Icons.loudspeaker
                        else -> Icons.computer
                    }
                    val name = if (here) "This phone" else device.optString("name")
                    Entry(icon, name, if (on) "The music is here" else if (here) "Kelpline" else device.optString("kind")) { app.player.moveTo(id, name) }
                }
                item { Note("Open Spotify on another device, and it will be here.") }
            }
        }
    }
}

@Composable
fun Welcome() {
    val app = App.it
    val paint = LocalPaint.current
    val may = rememberMay(App.AUDIO)
    LazyColumn(Modifier.fillMaxSize().lights(paint).testTag("welcome"), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column(Modifier.padding(top = 96.dp, bottom = 18.dp, start = 4.dp)) {
                Logo(Modifier.size(76.dp))
                Words("Kelpline", Modifier.padding(top = 18.dp), 40, 800)
                Words("Your music in the colours of the song.", size = 18, lines = 2, color = { paint.muted })
            }
        }
        item { AccountCard() }
        item {
            Column(Modifier.fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(if (may.given) Icons.check else Icons.files) { paint.accent }
                    Words(if (may.given) "Your files are ready" else "Music on this phone", Modifier.padding(start = 12.dp), 17, 700)
                }
                Words("Kelpline plays your own music files as well. That needs no account and no Premium.", size = 14, lines = 3, color = { paint.muted })
                if (!may.given) TextButton("Find my music") { may.ask() }
            }
        }
        item { TextButton("Start listening", Modifier.fillMaxWidth(), main = true) { app.welcomeDone() } }
        item { Note("You can change both later in the settings.") }
    }
}
