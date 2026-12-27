package kelpline

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/** Something that is read from elsewhere. */
sealed interface Load<out T> {
    data object Wait : Load<Nothing>
    class Ready<T>(val it: T) : Load<T>
    class Failed(val why: String) : Load<Nothing>
}

@Composable
private fun <T> load(vararg keys: Any?, read: suspend () -> T) = produceState<Load<T>>(Load.Wait, *keys) {
    value = try {
        Load.Ready(read())
    } catch (problem: Core.Problem) {
        Load.Failed(problem.message.orEmpty())
    }
}

/** What pages leave free for the bars at the top and at the bottom. */
@Composable
fun room(top: Dp = 8.dp) = PaddingValues(
    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + top,
    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 172.dp,
)

@Composable
fun Page(place: Place) = when (place) {
    Place.Home -> Home()
    Place.Search -> Search()
    Place.Library -> Library()
    Place.Look -> LookPage()
    Place.Liked -> Songs("Liked songs", null) { Core.thing("liked", "from" to it) }
    Place.Account -> AccountPage()
    Place.Devices -> DevicesPage()
    Place.Sound -> SoundPage()
    Place.Paste -> PastePage()
    Place.Files -> Files()
    is Place.Playlist -> Songs(place.tile.name, place.tile) { Core.thing("playlist", "uri" to place.tile.uri, "from" to it) }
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
        app.accountProblem?.takeIf { app.account == null && (app.code.isNotEmpty() || app.checking) }?.let { problem -> item { Note(problem) } }
        app.homeProblem?.let { problem ->
            item { Note(problem) }
            item { Box(Modifier.fillMaxWidth(), Alignment.Center) { TextButton("Try again") { app.load() } } }
        }
    }
}

private fun LazyListScope.shelf(title: String, songs: List<Song>) {
    if (songs.isEmpty()) return
    item(title) {
        Column {
            Title(title)
            LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(songs, { i, song -> "$i ${song.uri}" }) { i, song ->
                    TileView(Tile(song.uri, song.name, song.by, image = song.image), 148.dp) { App.it.player.play(songs, i, title) }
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
                items(all, { it.uri }) { tile -> TileView(tile, if (tile.isArtist) 118.dp else 148.dp) { App.it.open(tile) } }
            }
        }
    }
}

/** Songs four high, to be swiped sideways. */
@Composable
private fun Chart(songs: List<Song>, name: String) = LazyHorizontalGrid(
    GridCells.Fixed(4), Modifier.fillMaxWidth().height(262.dp), contentPadding = PaddingValues(horizontal = 4.dp),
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
    val found by produceState<Load<Found>?>(null, text) {
        all = false
        val wanted = text.trim()
        if (wanted.isEmpty()) return@produceState run { value = null }
        delay(400)
        value = value.takeIf { it is Load.Ready } ?: Load.Wait
        value = try {
            val r = Core.thing("search", "text" to wanted)
            Load.Ready(Found(r.songs("songs"), r.tiles("artists"), r.tiles("albums"), r.tiles("playlists")))
        } catch (problem: Core.Problem) {
            Load.Failed(problem.message.orEmpty())
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("search"), contentPadding = room()) {
        item { SearchField(text) { text = it } }
        when (val now = found) {
            null -> item { Note("Songs, artists and albums. Type a name.") }
            Load.Wait -> item { Note("Searching…") }
            is Load.Failed -> item { Note(now.why) }
            is Load.Ready -> with(now.it) {
                if (songs.isEmpty() && artists.isEmpty() && albums.isEmpty()) item { Note("Nothing was found for “$text”.") }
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

@Composable
private fun SearchField(text: String, change: (String) -> Unit) {
    val paint = LocalPaint.current
    val focus = LocalFocusManager.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(52.dp).glass(paint, 18.dp, 0.09f).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(Icons.search) { paint.muted }
        Box(Modifier.weight(1f).padding(horizontal = 12.dp), Alignment.CenterStart) {
            if (text.isEmpty()) Words("What do you want to hear?", size = 17, color = { paint.muted })
            BasicTextField(
                text, change, Modifier.fillMaxWidth().testTag("field"), singleLine = true,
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
    LazyColumn(Modifier.fillMaxSize().testTag("library"), contentPadding = room()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Title("Library", Modifier.weight(1f), 28)
                IconButton(Icons.enqueue, "Playlist from a list") { app.go(Place.Paste) }
                IconButton(Icons.add, "New playlist", Modifier.padding(end = 10.dp)) { naming = !naming }
            }
        }
        if (naming) item {
            NameField("Name of the playlist", "Create") { name ->
                naming = false
                app.change { app.open(tileOf(Core.thing("create", "name" to name))) }
            }
        }
        item { Entry(Icons.heartFull, "Liked songs", if (app.account != null) "From your Spotify account" else "Kept on this phone") { app.go(Place.Liked) } }
        item { Entry(Icons.files, "On this phone", "Your own music files") { app.go(Place.Files) } }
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
    }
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

@Composable
fun NameField(hint: String, button: String, done: (String) -> Unit) {
    val paint = LocalPaint.current
    var name by remember { mutableStateOf("") }
    val ready = {
        if (name.isNotBlank()) {
            done(name.trim())
            name = ""
        }
    }
    Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(48.dp).glass(paint, 18.dp, 0.09f).padding(horizontal = 16.dp), Alignment.CenterStart) {
            if (name.isEmpty()) Words(hint, size = 16, color = { paint.muted })
            BasicTextField(
                name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, cursorBrush = SolidColor(paint.accent),
                textStyle = TextStyle(color = paint.text, fontSize = 16.sp, fontFamily = Sofia),
                keyboardActions = KeyboardActions(onDone = { ready() }),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        }
        TextButton(button, main = true) { ready() }
    }
}

// Lists of songs.

private enum class Order(val word: String) { Own("In its own order"), Name("By name"), Artist("By artist"), Album("By album"), Longest("Longest first") }

/** A list that is read in parts, as some have thousands of songs. */
private class SongPages(val read: suspend (Int) -> JSONObject) {
    var songs by mutableStateOf<List<Song>>(emptyList())
    var total by mutableStateOf<Int?>(null)
    var problem by mutableStateOf<String?>(null)
    private var taken = 0
    private var busy = false
    val whole get() = total.let { it != null && taken >= it }

    suspend fun more() {
        if (busy || whole) return
        busy = true
        try {
            val page = read(taken)
            val new = page.songs("items")
            taken += page.getInt("taken")
            total = if (page.getInt("taken") == 0) taken else page.getInt("total")
            songs = songs + new
            problem = null
        } catch (e: Core.Problem) {
            problem = e.message
        } finally {
            busy = false
        }
    }
}

@Composable
private fun Songs(name: String, tile: Tile?, read: suspend (Int) -> JSONObject) {
    val app = App.it
    val list = remember(name, app.version, app.account) { SongPages(read) }
    val place = rememberLazyListState()
    var order by rememberSaveable { mutableStateOf(Order.Own) }
    var finding by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(list) { list.more() }
    // More is read before the end is in sight, and all of it for sorting and finding.
    val near by remember(list) { derivedStateOf { (place.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > list.songs.size - 25 } }
    LaunchedEffect(list, near, list.songs.size) { if (near && list.songs.isNotEmpty() && list.problem == null) list.more() }
    LaunchedEffect(list, order, finding) { if (order != Order.Own || finding) while (!list.whole && list.problem == null) list.more() }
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
    LazyColumn(Modifier.fillMaxSize().testTag("songs"), place, contentPadding = room()) {
        item("head") {
            Head(name, list.total?.let(::countOf).orEmpty(), tile?.image ?: list.songs.firstOrNull()?.image, false) {
                PlayButtons(shown, name)
                IconButton(Icons.search, "Find a song in here", on = finding) { finding = !finding; text = "" }
                IconButton(Icons.down, "Sort", on = order != Order.Own) {
                    order = Order.entries[(order.ordinal + 1) % Order.entries.size]
                    app.said = order.word
                }
                if (own) IconButton(Icons.minus, "Delete this playlist") {
                    app.change("\"$name\" is gone") { Core.call("drop", "uri" to tile!!.uri); app.back() }
                }
            }
        }
        if (finding) item("find") { Finder(text) { text = it } }
        list.problem?.let { problem -> item { Note(problem) } }
        if (list.total == 0) item { Note(if (tile == null) "Press the heart on a song, and it will be here." else "Hold a song anywhere to add it to this playlist.") }
        itemsIndexed(shown) { i, song -> SongRow(song, list = tile?.uri?.takeIf { mine }) { app.player.play(shown, i, name) } }
    }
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
    var may by remember { mutableStateOf(app.mayReadFiles) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { may = it }
    if (may) return Songs("On this phone", null) {
        val all = app.files()
        JSONObject().put("items", JSONArray(all.map { it.json() })).put("total", all.size).put("taken", all.size)
    }
    Column(Modifier.fillMaxSize().padding(room()), Arrangement.Center, Alignment.CenterHorizontally) {
        Note("Android asks whether Kelpline may look for music on this phone. It reads nothing else, and nothing leaves the phone.")
        TextButton("Find my music", main = true) { ask.launch(App.AUDIO) }
    }
}

@Composable
private fun Head(name: String, detail: String, image: String?, round: Boolean, buttons: @Composable () -> Unit) {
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
        Row(Modifier.padding(start = 18.dp, end = 10.dp, top = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { buttons() }
    }
}

@Composable
private fun PlayButtons(songs: List<Song>, name: String) {
    val player = App.it.player
    TextButton("Play", main = true, icon = Icons.play) { player.play(songs, 0, name) }
    TextButton("Shuffle", icon = Icons.shuffle) {
        if (!player.shuffle) player.changeShuffle()
        if (songs.isNotEmpty()) player.play(songs, songs.indices.random(), name)
    }
}

private class AlbumData(val card: Tile, val songs: List<Song>)

@Composable
private fun AlbumPage(tile: Tile) {
    val app = App.it
    val album by load(tile.uri) { Core.thing("album", "uri" to tile.uri).run { AlbumData(tileOf(getJSONObject("card")), getJSONObject("songs").songs("items")) } }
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
        Core.thing("artist", "uri" to tile.uri).run { ArtistData(tileOf(getJSONObject("card")), songs("songs"), tiles("albums"), tiles("singles")) }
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

@Composable
fun AccountCard(modifier: Modifier = Modifier) {
    val app = App.it
    val paint = LocalPaint.current
    Column(modifier.fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        val person = app.account
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(if (person != null) Icons.check else Icons.link) { paint.accent }
            Words(person?.let { "Connected as ${it.name}" } ?: if (app.connecting) "Connecting…" else "Spotify Premium", Modifier.padding(start = 12.dp), 17, 700)
        }
        Words(
            when {
                person != null && app.freeAccount -> "This account is Free. On phones, Spotify only lets Premium accounts play in other apps, so your playlists are here but can't be played. Kelpline for Windows plays them with a Free account as well, and your own files play here anyway."
                person != null -> "Your playlists, liked songs and everything you play come from your account. The music plays in Kelpline itself."
                else -> "Connect your account, and Kelpline has your playlists and liked songs and plays the music itself. On phones, Spotify only allows this with Premium. Kelpline for Windows works with Free accounts too."
            },
            size = 14, lines = 7, color = { if (app.freeAccount) paint.text else paint.muted },
        )
        if (person == null) TextButton("Connect", main = true) { app.welcomeDone(); app.go(Place.Account) }
        else TextButton("Log out", icon = Icons.leave) { app.leave() }
    }
}

/** Connecting an account, one step after the other. */
@Composable
private fun AccountPage() {
    val app = App.it
    val paint = LocalPaint.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var code by rememberSaveable { mutableStateOf(app.code) }
    val open = { address: String -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }
    val good = Regex("[0-9a-fA-F]{32}")
    LazyColumn(Modifier.fillMaxSize().testTag("account"), contentPadding = room(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(Icons.back, "Back", Modifier.padding(start = 8.dp)) { app.back() }
                Title(if (app.account != null) "Your account" else "Connect Spotify", size = 26)
            }
        }
        if (app.account != null) return@LazyColumn item { AccountCard(Modifier.padding(horizontal = 16.dp)) }
        item {
            Words("This needs Spotify Premium. Spotify wants every app like this to have a code of its own. If you use Kelpline on your PC, you have one already: it is the client ID of your app on Spotify's page.", Modifier.padding(horizontal = 18.dp), 15, lines = 8, color = { paint.muted })
        }
        item {
            Step(1, "Open your app on Spotify's page", "Sign in there, open the app and copy its Client ID. If you have none, press “Create app”, choose any name, tick “Web API” and “Web Playback SDK”, and enter this address:") {
                Row(Modifier.fillMaxWidth().glass(paint, 14.dp, 0.09f).press(paint.round(14)) { clipboard.setText(AnnotatedString(REDIRECT)); app.said = "Copied" }.padding(14.dp)) {
                    Words(REDIRECT, Modifier.weight(1f), 14, 600); Words("Copy", size = 14, weight = 700, color = { paint.accent })
                }
                TextButton("Open Spotify's page", icon = Icons.out) { open("https://developer.spotify.com/dashboard") }
            }
        }
        item {
            Step(2, "Paste the Client ID", "It has 32 letters and numbers.") {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(48.dp).glass(paint, 18.dp, 0.09f).padding(horizontal = 16.dp), Alignment.CenterStart) {
                        if (code.isEmpty()) Words("Client ID", size = 15, color = { paint.muted })
                        BasicTextField(
                            code, { code = it.trim() }, Modifier.fillMaxWidth().testTag("code"), singleLine = true, cursorBrush = SolidColor(paint.accent),
                            textStyle = TextStyle(color = paint.text, fontSize = 15.sp, fontFamily = Sofia),
                        )
                    }
                    TextButton("Paste") { code = good.find(clipboard.getText()?.text.orEmpty())?.value ?: code.also { app.said = "There is no Client ID in the clipboard." } }
                }
            }
        }
        item {
            Step(3, "Sign in", "Spotify's page opens in your browser and leads back here. Kelpline never sees your password.") {
                if (app.connecting) TextButton("Waiting for Spotify… Stop") { app.giveUp() }
                else TextButton("Sign in to Spotify", main = true) { if (good.matches(code)) app.connect(code, open) else app.said = "Paste the Client ID first." }
            }
        }
        app.accountProblem?.let { problem -> item { Words(problem, Modifier.padding(horizontal = 18.dp), 15, 600, 5, color = { paint.fault }) } }
    }
}

private const val REDIRECT = "http://127.0.0.1:8000/callback"

@Composable
private fun Step(number: Int, name: String, detail: String, content: @Composable () -> Unit) {
    val paint = LocalPaint.current
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(CircleShape).drawBehind { drawRect(paint.accent) }, Alignment.Center) { Words("$number", size = 15, weight = 800, color = { paint.onAccent }) }
            Words(name, Modifier.padding(start = 12.dp), 17, 700, 2)
        }
        Words(detail, size = 14, lines = 6, color = { paint.muted })
        content()
    }
}

/** Everything that Spotify can play on now. */
@Composable
private fun DevicesPage() {
    val app = App.it
    var again by remember { mutableStateOf(0) }
    val devices by load(again) { (Core.call("devices") as JSONArray).things() }
    LazyColumn(Modifier.fillMaxSize().testTag("devices"), contentPadding = room()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(Icons.back, "Back", Modifier.padding(start = 8.dp)) { app.back() }
                Title("Play on", Modifier.weight(1f), 26)
                IconButton(Icons.repeat, "Look again", Modifier.padding(end = 10.dp)) { again++ }
            }
        }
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
    var may by remember { mutableStateOf(app.mayReadFiles) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { may = it }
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
                    Glyph(if (may) Icons.check else Icons.files) { paint.accent }
                    Words(if (may) "Your files are ready" else "Music on this phone", Modifier.padding(start = 12.dp), 17, 700)
                }
                Words("Kelpline plays your own music files as well. That needs no account and no Premium.", size = 14, lines = 3, color = { paint.muted })
                if (!may) TextButton("Find my music") { ask.launch(App.AUDIO) }
            }
        }
        item { TextButton("Start listening", Modifier.fillMaxWidth(), main = true) { app.welcomeDone() } }
        item { Note("You can change both later in the settings.") }
    }
}
