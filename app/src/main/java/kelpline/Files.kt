package kelpline

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Everything that plays without internet, and the ways to get more of it. */
@Composable
fun DownloadsPage() {
    val app = App.it
    val paint = LocalPaint.current
    val downloads = app.downloads
    var sure by remember { mutableStateOf<String?>(null) }
    val may = rememberMay(WRITE)
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) app.change {
            app.said = "Copying…"
            val there = downloads.copy(files)
            app.said = if (there == 1) "The song is on this phone" else "$there songs are on this phone"
        }
    }
    val memory = LocalMemory.current
    @Suppress("UNCHECKED_CAST")
    val songs by produceState(memory["songs"] as List<Song>?, app.version, may.given) { value = app.files(own = true).also { memory["songs"] = it } }
    val place = rememberLazyListState()
    Gripped(place, songs.orEmpty().size, if (downloads.coming.isEmpty()) 6 else 7) { LazyColumn(Modifier.fillMaxSize().testTag("downloads"), place, contentPadding = room()) {
        item { Back("Downloads") }
        item { Words("These songs are files on your phone, and play without internet.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), 15, lines = 3, color = { paint.muted }) }
        if (!may.given) return@LazyColumn item { AskToWrite(may) }
        item { Entry(Icons.files, "Add my own files", "From this phone, a card, a USB stick or a cloud") { choose.launch(arrayOf("audio/*", "application/ogg")) } }
        item { Entry(Icons.computer, "Copy from my PC", "Over your Wi-Fi, with any browser") { app.go(Place.Door) } }
        item { Entry(Icons.star, "Find free music", "Whole albums that their makers give away") { app.go(Place.Free) } }
        if (downloads.coming.isNotEmpty()) item { ComingCard() }
        val all = songs ?: return@LazyColumn
        if (all.isEmpty()) item { Note("Nothing is here yet.") }
        else item {
            Row(Modifier.padding(start = 18.dp, top = 14.dp, bottom = 8.dp), Arrangement.spacedBy(10.dp)) { PlayButtons(all, "Downloads") }
        }
        itemsIndexed(all, { _, song -> song.uri }) { i, song ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                SongRow(song, Modifier.weight(1f)) { app.player.play(all, i, "Downloads") }
                if (sure == song.uri) TextButton("Delete it", Modifier.padding(end = 10.dp)) { sure = null; downloads.delete(song) }
                else IconButton(Icons.bin, "Delete ${song.name} from this phone", Modifier.padding(end = 6.dp), side = 40.dp, glyph = 19.dp, color = { paint.muted }) { sure = song.uri }
            }
        }
        item { Note("Songs from Spotify can't be kept here. They are protected, and only Spotify's own app may save them for listening without internet. If you have a song as a file too, Kelpline plays that one while you're offline.") }
    } }
}

/** Before Android 10 other apps' files and the Music folder need a yes. */
private val WRITE = if (Build.VERSION.SDK_INT < 29) "android.permission.WRITE_EXTERNAL_STORAGE" else null

@Composable
private fun AskToWrite(may: May) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Note("Android asks whether Kelpline may write into your Music folder.")
    TextButton("Allow it", main = true) { may.ask() }
}

/** What is being downloaded just now. */
@Composable
private fun ComingCard() {
    val paint = LocalPaint.current
    val downloads = App.it.downloads
    val now = downloads.coming.firstOrNull() ?: return
    Column(Modifier.padding(16.dp, 8.dp).fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Words(now.song.name, Modifier.weight(1f), 16, 700)
            Words(if (now.part >= 0f) "${(now.part * 100).toInt()}%" else "", size = 14, color = { paint.muted })
        }
        Box(Modifier.fillMaxWidth().height(6.dp).drawBehind { line(paint, now.part.coerceAtLeast(0f), 5.dp.toPx(), 0f) })
        Row(verticalAlignment = Alignment.CenterVertically) {
            val more = downloads.coming.size - 1
            Words(if (more > 0) "$more more after this one. Keep Kelpline open." else "Keep Kelpline open until it is here.", Modifier.weight(1f), 14, lines = 2, color = { paint.muted })
            TextButton("Stop") { downloads.stop() }
        }
    }
}

/** Takes songs from the PC while it is in sight. */
@Composable
fun DoorPage() {
    val app = App.it
    val paint = LocalPaint.current
    val window = LocalActivity.current?.window
    val downloads = app.downloads
    val may = rememberMay(WRITE)
    // The PC only finds the phone while its screen is on, and the page is only open while it is in sight.
    LifecycleStartEffect(may.given) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (may.given) downloads.open()
        onStopOrDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            downloads.shut()
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("door"), contentPadding = room()) {
        item { Back("Copy from my PC") }
        if (!may.given) return@LazyColumn item { AskToWrite(may) }
        item {
            Column(Modifier.padding(16.dp, 8.dp).fillMaxWidth().glass(paint).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                val open = downloads.address
                val trouble = downloads.trouble
                when {
                    trouble != null -> {
                        Words(trouble, size = 16, weight = 600, lines = 5)
                        TextButton("Try again", main = true) { downloads.open() }
                    }
                    open == null -> Words("One moment…", size = 16)
                    else -> {
                        Words("Type this into a browser on your PC", size = 15, color = { paint.muted })
                        Words(open.removePrefix("http://"), size = 25, weight = 800, lines = 2, color = { paint.accent })
                        Words("Then drop your songs or whole folders on the page. The PC and the phone have to be in the same Wi-Fi. Use one that you trust, as the songs aren't encrypted on their way.", size = 14, lines = 6, color = { paint.muted })
                    }
                }
            }
        }
        downloads.arriving?.let { (name, part) ->
            item {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Words(name, size = 15, weight = 600)
                    Box(Modifier.fillMaxWidth().height(6.dp).drawBehind { line(paint, part, 5.dp.toPx(), 0f) })
                }
            }
        }
        val come = downloads.arrived
        if (come.isNotEmpty()) item { Title(if (come.size == 1) "One song is here" else "${come.size} songs are here") }
        items(come.asReversed().take(60)) { name -> Words(name, Modifier.padding(horizontal = 24.dp, vertical = 5.dp), 15, color = { paint.muted }) }
        item { Note("This only works while this page is open. With a cable it works too: choose “File transfer” on the phone and copy your songs into its Music folder.") }
    }
}

/** Releases that were found, as many as the user has asked for. */
private class Releases {
    var all by mutableStateOf<List<Tile>>(emptyList())
        private set
    /** Whether there are more. */
    var more by mutableStateOf(false)
        private set
    var looking by mutableStateOf(true)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    private var text: String? = null
    private var pages = 0

    /** Looks for something else, unless that is here already. */
    suspend fun find(wanted: String) {
        if (wanted == text) return
        text = null
        if (wanted.isNotEmpty()) delay(500)
        all = emptyList()
        pages = 0
        read(wanted)
        if (problem == null) text = wanted
    }

    suspend fun read(wanted: String) {
        looking = true
        problem = null
        try {
            val r = Core.thing("free", "text" to wanted, "from" to pages * PAGE)
            pages++
            all = (all + r.optJSONArray("releases").things().map(::releaseOf)).distinctBy { it.uri }
            // Some that can't be downloaded are left out, so the number of pages counts.
            more = pages * PAGE < r.optInt("total")
        } catch (e: Core.Problem) {
            problem = e.message
        } finally {
            looking = false
        }
    }
}

private fun releaseOf(o: JSONObject) = Tile(
    o.getString("id"), o.optString("name"), o.optString("artist"),
    listOf(o.word("year"), o.word("licence")).mapNotNull { it }.joinToString(" · "), o.word("image"),
)

/** Music that may be downloaded, from the netlabels in the Internet Archive. */
@Composable
fun FreePage() {
    val app = App.it
    val paint = LocalPaint.current
    var text by rememberSaveable { mutableStateOf("") }
    val memory = LocalMemory.current
    val found = remember(memory) { memory.keep("releases") { Releases() } }
    val scope = rememberCoroutineScope()
    val wanted = text.trim()
    LaunchedEffect(wanted) { found.find(wanted) }
    LazyColumn(Modifier.fillMaxSize().testTag("free"), contentPadding = room()) {
        item { Back("Free music") }
        item { SearchField(text, "An artist, a title or a style") { text = it } }
        if (wanted.isEmpty() && found.all.isNotEmpty()) item { Title("Heard often this week") }
        items(found.all, { it.uri }) { tile ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).press(paint.round(14)) { app.go(Place.Release(tile)) }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(tile.image, paint.round(10), Modifier.size(58.dp), Covers.SMALL)
                Column(Modifier.padding(start = 14.dp)) {
                    Words(tile.name, size = 16, weight = 600)
                    Words(listOf(tile.detail, tile.year).filter { it.isNotEmpty() }.joinToString(" · "), size = 14, color = { paint.muted })
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val problem = found.problem
                when {
                    found.looking -> Note("Looking in the archive…")
                    problem != null -> {
                        Note(problem)
                        TextButton("Try again") { scope.launch { if (found.all.isEmpty()) found.find(wanted) else found.read(wanted) } }
                    }
                    found.all.isEmpty() -> Note("Nothing was found for “$wanted”. These are independent labels, so famous names are rarely here. Try a style, such as ambient, jazz or techno.")
                    found.more -> TextButton("Show more") { scope.launch { found.read(wanted) } }
                }
            }
        }
        item { Note("From the netlabels in the Internet Archive. Their makers publish this music for free, under Creative Commons licences or in the public domain.") }
    }
}

/** The same as in the part written in Rust. */
private const val PAGE = 30

private class ReleaseData(val songs: List<Song>, val page: String)

@Composable
fun ReleasePage(tile: Tile) {
    val app = App.it
    val paint = LocalPaint.current
    val context = LocalContext.current
    val downloads = app.downloads
    val may = rememberMay(WRITE)
    val fetch = { songs: List<Song> -> if (may.given) downloads.get(songs) else may.ask() }
    val release by load(tile.uri) { Core.thing("free_songs", "id" to tile.uri).run { ReleaseData(songs("songs"), getString("page")) } }
    LazyColumn(Modifier.fillMaxSize().testTag("release"), contentPadding = room()) {
        val now = release
        val songs = (now as? Load.Ready)?.it?.songs.orEmpty()
        item {
            Head(tile.name, listOf(tile.detail, tile.year).filter { it.isNotEmpty() }.joinToString("\n"), tile.image, false) {
                TextButton("Play", main = true, icon = Icons.play) { app.player.play(songs, 0, tile.name) }
                val left = songs.filter { it.uri !in downloads.got }
                TextButton(if (songs.isNotEmpty() && left.isEmpty()) "All here" else "Download all", icon = if (songs.isNotEmpty() && left.isEmpty()) Icons.check else Icons.save) { fetch(left) }
            }
        }
        if (downloads.coming.isNotEmpty()) item { ComingCard() }
        when (now) {
            Load.Wait -> item { Note("Reading its songs…") }
            is Load.Failed -> item { Note(now.why) }
            is Load.Ready -> {
                itemsIndexed(songs) { i, song ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SongRow(song, Modifier.weight(1f), number = i + 1) { app.player.play(songs, i, tile.name) }
                        val here = song.uri in downloads.got
                        IconButton(
                            if (here) Icons.check else Icons.save, if (here) "${song.name} is on this phone" else "Download ${song.name}", Modifier.padding(end = 6.dp),
                            side = 40.dp, glyph = 20.dp, color = { if (here) paint.accent else paint.muted },
                        ) { if (!here) fetch(listOf(song)) }
                    }
                }
                item {
                    Column(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                        Words("The licence says what else you may do with it. Listening and keeping it is always fine.", Modifier.padding(horizontal = 32.dp), 14, lines = 3, align = TextAlign.Center, color = { paint.muted })
                        TextButton("Its page in the archive", icon = Icons.out) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(now.it.page))) }
                    }
                }
            }
        }
    }
}
