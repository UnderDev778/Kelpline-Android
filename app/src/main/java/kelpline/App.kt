package kelpline

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.system.Os
import android.telephony.TelephonyManager
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A page of the app. */
sealed interface Place {
    data object Home : Place
    data object Search : Place
    data object Library : Place
    data object Look : Place
    data object Liked : Place
    data object Files : Place
    data class Album(val tile: Tile) : Place
    data class Artist(val tile: Tile) : Place
    data class Playlist(val tile: Tile) : Place
    data object Account : Place
    data object Devices : Place
    data object Sound : Place
    data object Paste : Place
    /** One page of the settings. */
    data class Options(val part: Part) : Place
    data object Downloads : Place
    /** Songs from the PC. */
    data object Door : Place
    data object Free : Place
    data class Release(val tile: Tile) : Place
}

/** What one of Spotify's own pages is open for, inside Kelpline. */
sealed interface Visit {
    /** The entry that Spotify wants everybody to have for an app like this. */
    data object Make : Visit
    data class Agree(val address: String) : Visit
}

/** What a page has read. It stays for as long as one can go back to it, so that it is as it was. */
class Memory {
    private val all = HashMap<Any, Any?>()
    operator fun get(name: Any) = all[name]
    operator fun set(name: Any, what: Any?) { all[name] = what }
    @Suppress("UNCHECKED_CAST")
    fun <T> keep(name: Any, make: () -> T): T = all.getOrPut(name, make) as T
}

val LocalMemory = staticCompositionLocalOf { Memory() }

/** Whose account is connected. */
class Person(val name: String, val image: String?)

class HomeData(
    val heard: List<Song> = emptyList(),
    /** What the user plays most, which Spotify knows. */
    val often: List<Song> = emptyList(),
    val favourites: List<Tile> = emptyList(),
    val forYou: List<Song> = emptyList(),
    val popular: List<Song> = emptyList(),
    val albums: List<Tile> = emptyList(),
    val artists: List<Tile> = emptyList(),
)

private const val UNKNOWN = "Unknown artist"

/** A name without what is added to it in brackets or after a dash, and without signs. */
fun plain(name: String) = name.lowercase().substringBefore(" (").substringBefore(" - ").filter { it.isLetterOrDigit() }

/** Everything that lives as long as the app does. */
class App : Application() {
    companion object {
        lateinit var it: App
            private set
        const val DASHBOARD = "https://developer.spotify.com/dashboard"
        const val CREATE = "$DASHBOARD/create"
        val AUDIO = if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"
    }

    val scope = MainScope()
    lateinit var player: Player
        private set
    lateinit var paint: Paint
        private set
    lateinit var sound: Sound
        private set
    lateinit var updates: Updates
        private set
    val downloads = Downloads(scope)
    private lateinit var kept: SharedPreferences

    val places = mutableStateListOf<Place>(Place.Home)
    var home by mutableStateOf(HomeData())
        private set
    var homeProblem by mutableStateOf<String?>(null)
        private set
    var looking by mutableStateOf(false)
        private set
    var playlists by mutableStateOf<List<Tile>>(emptyList())
        private set
    /** Goes up with each change of the library, so that open pages read it again. */
    var version by mutableIntStateOf(0)
        private set
    /** Whether the song that is on is liked, and which playlists on this phone have it. */
    var loved by mutableStateOf(false)
        private set
    var holding by mutableStateOf<Set<String>>(emptySet())
        private set
    /** The song that is to be kept somewhere, while the places for it are shown. */
    var keeping by mutableStateOf<Keeping?>(null)
    /** Whether the phone has no internet just now. */
    var offline by mutableStateOf(false)
        private set
    /** Whether an account was connected the last time. */
    var signedIn by mutableStateOf(false)
        private set
    /** Whether the account is only missing because Spotify can't be reached. */
    val absent get() = signedIn && account == null && offline
    /** The music files on this phone, and the same by their names, for finding one quickly. */
    var stock by mutableStateOf<List<Song>>(emptyList())
        private set
    private var byName = emptyMap<String, List<Song>>()
    /** The song whose menu is open, and the playlist it was opened in. */
    var menu by mutableStateOf<Pair<Song, String?>?>(null)
    var said by mutableStateOf<String?>(null)
    /** What can be done about what is said, for as long as that is shown. */
    var deed by mutableStateOf<Deed?>(null)

    class Deed(val words: String, val name: String, val run: () -> Unit)
    var welcomed by mutableStateOf(false)
        private set
    /** What the user changed in the ready-made look. */
    var look by mutableStateOf(JSONObject())
        private set
    /** The colours that the window goes to. */
    var colours by mutableStateOf<Colours?>(null)
        private set
    var account by mutableStateOf<Person?>(null)
        private set
    /** Whether Spotify said that the account isn't Premium. */
    var freeAccount by mutableStateOf(false)
    /** The code of the user's own Spotify app. It is no secret. */
    var code by mutableStateOf("")
        private set
    /** Whether a sign-in waits for the browser, or the last one is being restored. */
    var connecting by mutableStateOf(false)
        private set
    var accountProblem by mutableStateOf<String?>(null)
        private set
    /** Spotify's page that is open over everything else. */
    var visit by mutableStateOf<Visit?>(null)
        private set
    /** The ready-made looks, once they were shown. */
    var looks by mutableStateOf<List<Pair<String, Colours>>>(emptyList())
        private set
    /** Looks that the user keeps, by name. */
    var savedLooks by mutableStateOf<List<Pair<String, JSONObject>>>(emptyList())
        private set
    /** Songs and artists that are never played, by address with their names. */
    var never by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var skipExplicit by mutableStateOf(false)
        private set
    var wordsEarly by mutableIntStateOf(0)
        private set
    /** Whether files that say how loud they are play as loud as each other. */
    var even by mutableStateOf(true)
        private set

    /** Goes up whenever something to hear with is plugged in or taken away. */
    private var outputs by mutableIntStateOf(0)

    /** Whether the user looks at Kelpline just now. */
    var seen = false

    /** Compose only passes on what has changed while a window is open. The widget and headsets need it without one as well. */
    private fun passOnChanges() {
        val main = Handler(Looper.getMainLooper())
        val asked = AtomicBoolean()
        Snapshot.registerGlobalWriteObserver {
            if (asked.compareAndSet(false, true)) main.post {
                asked.set(false)
                Snapshot.sendApplyNotifications()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        it = this
        passOnChanges()
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(context: Context, news: Intent) = player.unplugged()
        }, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        // Checks have made-up services on the PC, whose address is in this file.
        if (checking) File(getExternalFilesDir(null), "site").takeIf { it.exists() }?.readLines()?.let { (site, account) ->
            Os.setenv("KELPLINE_CHECK_OPEN", site, true)
            Os.setenv("KELPLINE_CHECK_LYRICS", "$site/lyrics", true)
            if (account != "none") Os.setenv("KELPLINE_CHECK_API", "$site/v1/", true)
            StandIn.free = account == "free"
        }
        kept = getSharedPreferences("kelpline", MODE_PRIVATE)
        look = JSONObject(kept.getString("look", null) ?: "{\"skin\":\"kelp\"}")
        welcomed = kept.getBoolean("welcomed", false)
        signedIn = kept.getBoolean("signed_in", false)
        wordsEarly = kept.getInt("words_early", 0)
        skipExplicit = kept.getBoolean("skip_explicit", false)
        even = kept.getBoolean("even", true)
        searched = JSONArray(kept.getString("searched", null) ?: "[]").let { all -> List(all.length()) { all.getString(it) } }
        never = JSONObject(kept.getString("never", null) ?: "{}").let { all -> all.keys().asSequence().associateWith(all::getString) }
        val safe = Safe(this)
        Core.safe = safe
        Core.now("begin", "folder" to filesDir.path, "kept" to safe.open())
        Covers.begin(this)
        Shelf.begin(this)
        watchInternet(this) { has -> scope.launch { internet(has) } }
        paint = Paint(Colours(Core.now("colours", "look" to look) as JSONObject))
        player = Player(this, scope)
        sound = Sound(scope, { kept.edit().putString("sound", it.toString()).apply() }, JSONObject(kept.getString("sound", null) ?: "{}"))
        savedLooks = JSONArray(kept.getString("saved_looks", null) ?: "[]").things().map { it.getString("name") to it.getJSONObject("look") }
        updates = Updates(this, kept)
        player.begin(kept)
        follow()
        restore()
        scope.launch { sound.begin() }
        scope.launch(Dispatchers.IO) {
            Covers.tidy()
            Shelf.tidy()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            Covers.forget()
            Runtime.getRuntime().gc()
        }
    }

    /** The colours, the heart and the home page go with the song. */
    private fun follow() {
        var colourful: String? = null
        scope.launch {
            snapshotFlow { player.song?.image to look }.collectLatest { (image, look) ->
                if (image != colourful) {
                    val bytes = image?.let { Covers.bytes(it) }
                    withContext(Dispatchers.Default) { Core.cover(bytes ?: ByteArray(0)) }
                    colourful = image
                }
                colours = Colours(Core.thing("colours", "look" to look))
            }
        }
        scope.launch {
            // It is there before the first sound, as putting it on later could be heard.
            snapshotFlow { player.away == null && (player.playing || player.starting) }.collectLatest { sound.follow(it) }
        }
        scope.launch {
            snapshotFlow { (player.throughSpotify && player.playing && player.away == null) to outputs }.collectLatest { (playing, _) ->
                if (!playing) return@collectLatest
                delay(900)
                if (sound.early) player.softly { sound.again() }
            }
        }
        getSystemService(AudioManager::class.java).registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = moved()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = moved()
            private fun moved() {
                sound.moved()
                outputs++
            }
        }, null)
        scope.launch {
            snapshotFlow { player.song to version }.collectLatest { (song, _) ->
                loved = song != null && runCatching { Core.call("is_liked", "uri" to song.uri) as Boolean }.getOrDefault(false)
                holding = song?.let { holding(it) }.orEmpty()
            }
        }
        scope.launch { snapshotFlow { Triple(player.song, player.playing, colours) }.collectLatest { Widget.show(this@App) } }
        scope.launch {
            snapshotFlow { player.song?.takeIf { player.playing } }
                .collectLatest { song -> if (song != null) player.noteHeard(song) }
        }
    }

    /** The phone has internet again, or none any more. */
    internal fun internet(has: Boolean) {
        if (offline == !has) return
        offline = !has
        // What is open is read again, as far as it can be.
        if (has && signedIn && account == null && signing?.isActive != true) restore() else refresh()
    }

    // The account.

    private var restoring: Job? = null

    /** Signs in again with what was kept, or goes on without an account. */
    private fun restore() {
        restoring?.cancel()
        restoring = scope.launch { goOn() }
    }

    private suspend fun goOn() {
        connecting = true
        code = Core.thing("account").word("app").orEmpty()
        var wait = 4_000L
        var first = true
        while (account == null) {
            try {
                (Core.call("restore") as? JSONObject)?.let { welcome(it) }
                break
            } catch (problem: Core.Problem) {
                // Without internet it goes on without the account, and tries again in a while.
                if (signing?.isActive != true) {
                    accountProblem = problem.message
                    connecting = false
                }
                if (first) {
                    refresh()
                    load()
                }
                first = false
                if ("ended" in problem.message.orEmpty()) signedIn(false)
                if (code.isEmpty() && !checking || "ended" in problem.message.orEmpty()) return
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(60_000)
        }
        // Somebody is signing in by hand just now, which goes on by itself.
        if (signing?.isActive == true) return
        connecting = false
        refresh()
        load()
    }

    private fun signedIn(now: Boolean) {
        signedIn = now
        kept.edit().putBoolean("signed_in", now).apply()
        if (!now) scope.launch(Dispatchers.IO) { Shelf.forget() }
    }

    private fun welcome(person: JSONObject) {
        signedIn(true)
        account = Person(person.optString("name"), person.word("image"))
        accountProblem = null
        freeAccount = false
        // The first song then starts faster.
        scope.launch { player.voice.begin() }
    }

    /**
     * The one button for everybody. Spotify wants an entry of the user's own first, which is
     * made once, and then only that they agree.
     */
    fun logIn() {
        welcomeDone()
        accountProblem = null
        entry = null
        if (code.isEmpty()) visit = Visit.Make else agree(code)
    }

    /** The entry that was just made. */
    private var entry: String? = null

    private fun agree(id: String) = connect(id) { visit = Visit.Agree(it) }

    /** Spotify has made the user's entry. If the rest is put off, it needn't be made again. */
    fun made(id: String) {
        // Its page says so more than once.
        if (visit != Visit.Make || entry == id) return
        entry = id
        code = id
        scope.launch { runCatching { Core.call("remember", "id" to id) } }
        agree(id)
    }

    /** Makes a new entry, for when the old one is gone. */
    fun makeAgain() {
        accountProblem = null
        entry = null
        visit = Visit.Make
    }

    /** Closes Spotify's page before it is done. */
    fun endVisit() {
        if (visit is Visit.Agree) giveUp()
        visit = null
    }

    /** Goes on with it in the user's own browser. */
    fun visitOutside(open: (String) -> Unit) {
        when (val now = visit) {
            is Visit.Agree -> open(now.address)
            Visit.Make -> {
                open(CREATE)
                moreWays = true
                go(Place.Account)
            }
            null -> {}
        }
        visit = null
    }

    /** Whether the page of the account shows the ways besides the one button. */
    var moreWays by mutableStateOf(false)
    private var signing: Job? = null

    /** Gives Spotify's page for signing in to `open`, and waits until that is done. */
    fun connect(id: String, open: (String) -> Unit) {
        // One that still waits is of no use any more, and says nothing.
        signing?.cancel()
        signing = scope.launch { signIn(id, open) }
    }

    private suspend fun signIn(id: String, open: (String) -> Unit) {
        accountProblem = null
        connecting = true
        try {
            open(Core.call("connect", "id" to id.trim()) as String)
            welcome(Core.thing("connected"))
            code = id.trim()
            home = HomeData()
            refresh()
            load()
            goMain(Place.Home)
        } catch (problem: Core.Problem) {
            accountProblem = problem.message
            // Whoever closed the page knows that it isn't done.
            if (visit != null) said = problem.message
        }
        visit = null
        connecting = false
    }

    fun giveUp() = scope.launch { Core.call("cancel") }

    fun leave() = change("Your account is disconnected") {
        player.leave()
        Core.call("leave")
        // Spotify's pages in here forget who signed in, too.
        CookieManager.getInstance().removeAllCookies(null)
        account = null
        signedIn(false)
        home = HomeData()
        load()
    }

    // The home page.

    private var finding: Job? = null
    /** Whose page is being read, and which state of the library. */
    private var findingFor: Pair<Person?, Int>? = null
    private var findAgain = false
    /** Tries once more after a while if something was missing, and how often it did. */
    private var later: Job? = null
    private var tries = 0

    /**
     * Reads what the home page shows. If it is being read already, that is enough, unless
     * something changed since it began: then it is read once more after that. What is read
     * for somebody else, or for nobody, is of no use any more and doesn't hold it up.
     */
    fun load() {
        val now = account to version
        if (findingFor != now) tries = 0
        val before = findingFor?.takeIf { finding?.isActive == true }
        if (before != null && before.first === now.first) {
            findAgain = findAgain || before != now
            return
        }
        finding?.cancel()
        finding = scope.launch {
            var whole: Boolean
            do {
                findAgain = false
                findingFor = account to version
                whole = read()
            } while (findAgain)
            later?.cancel()
            // Right after signing in Spotify can be asked for too much at once.
            if (!whole && tries < 5) later = scope.launch {
                delay(8_000L shl tries++)
                load()
            }
        }
    }

    /** Whether all of it could be read. */
    private suspend fun read(): Boolean {
        looking = false
        homeProblem = null
        val own = try {
            Shelf.thing("home")
        } catch (problem: Core.Problem) {
            homeProblem = problem.message
            null
        }
        try {
            val kept = Core.thing("kept")
            show(own, kept.getJSONObject("picks"))
            if (kept.getBoolean("renew")) {
                looking = home.popular.isEmpty()
                show(own, Core.thing("picks", "country" to country()))
            }
        } catch (problem: Core.Problem) {
            homeProblem = homeProblem ?: problem.message
        }
        looking = false
        return own != null && !own.optBoolean("missing") && homeProblem == null
    }

    /** What couldn't be read this time stays as it was. */
    private fun show(own: JSONObject?, picks: JSONObject) {
        val often = own?.songs("often")?.ifEmpty { null } ?: home.often
        val artists = own?.tiles("artists")?.ifEmpty { null } ?: home.favourites
        home = HomeData(own?.songs("heard") ?: home.heard, often, artists, picks.songs("for_you"), picks.songs("popular"), picks.tiles("albums"), picks.tiles("artists"))
    }

    private fun country(): String {
        val phone = getSystemService(TelephonyManager::class.java)
        return phone?.networkCountryIso.orEmpty().ifEmpty { Locale.getDefault().country }.uppercase()
    }

    // The library.

    fun refresh() {
        scope.launch {
            playlists = runCatching { (Shelf.call("playlists") as JSONArray).things().map(::tileOf) }.getOrDefault(playlists)
        }
        scope.launch { know(files()) }
        version++
    }

    /** Changes something, and says so if it didn't work. */
    fun change(done: String? = null, what: suspend () -> Unit) {
        scope.launch {
            try {
                what()
                done?.let { said = it }
                refresh()
            } catch (problem: Core.Problem) {
                said = problem.message
            }
        }
    }

    fun like(song: Song, liked: Boolean) = change(if (liked) "Added to Liked songs" else "Taken out of Liked songs") {
        val there = onSpotify(song)
        Core.call("like", "uri" to there.uri, "liked" to liked, "song" to there.json())
    }

    /**
     * Whether the library that is open can keep this song. With an account that is Spotify's,
     * which doesn't know the files on this phone. Playlists of this phone take them anyway.
     */
    fun canLike(song: Song) = account == null || !song.isFile

    /** The song as Spotify knows it, which a connected account needs. */
    suspend fun onSpotify(song: Song): Song =
        if (absent) throw Core.Problem("You're offline, so your Spotify library can't be changed just now.")
        else if (account == null) song else player.lookUp(song) ?: throw Core.Problem("Spotify doesn't have this song.")

    /** The playlists on this phone that have this song. Spotify's own would have to be read whole for that. */
    suspend fun holding(song: Song): Set<String> = runCatching {
        (Core.call("holding", "uri" to song.uri) as JSONArray).let { all -> List(all.length()) { all.getString(it) }.toSet() }
    }.getOrDefault(emptySet())

    internal fun know(files: List<Song>) {
        byName = files.groupBy { plain(it.name) }
        stock = files
    }

    /**
     * The same song as a file on this phone, if there is one. Names are written in many ways, so
     * the artist has to fit as well, and the length, as live ones and remixes have the same name.
     */
    fun here(song: Song): Song? {
        if (song.isKept) return song
        // Whoever asks is asked again once there are others.
        if (stock.isEmpty()) return null
        val far = { file: Song -> if (song.ms > 0 && file.ms > 0) abs(song.ms - file.ms) else null }
        return byName[plain(song.name)]?.firstOrNull { file ->
            val by = plain(file.by)
            if (by == plain(UNKNOWN)) far(file)?.let { it < 2_000 } == true
            else (far(file) ?: 0) < 8_000 && song.artists.any { artist -> plain(artist.name).let { it.isNotEmpty() && (it in by || by in it) } }
        }
    }

    /** The music on this phone, by name, or only what Kelpline has put there. */
    suspend fun files(own: Boolean = false): List<Song> = withContext(Dispatchers.IO) {
        val all = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
        )
        val songs = mutableListOf<Song>()
        val which = "${MediaStore.Audio.Media.IS_MUSIC} != 0" + if (own || checking) " AND ${MediaStore.Audio.Media.DATA} LIKE '%/Music/${downloads.folder}/%'" else ""
        val found = try {
            contentResolver.query(all, columns, which, null, MediaStore.Audio.Media.TITLE)
        } catch (_: SecurityException) {
            // Android hasn't allowed it yet.
            null
        }
        found?.use { row ->
            while (row.moveToNext()) {
                val cover = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, row.getLong(4)).toString()
                val artist = row.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: UNKNOWN
                songs += Song(
                    uri = ContentUris.withAppendedId(all, row.getLong(0)).toString(), name = row.getString(1).orEmpty(),
                    artists = listOf(Name(artist, null)), album = row.getString(3)?.let { Name(it, null) },
                    ms = row.getLong(5), image = cover,
                )
            }
        }
        songs
    }

    /** Whether this is the copy for checks. It plays without a sound, and only its own files. */
    val checking get() = packageName.endsWith(".check")


    // Going places.

    private val memories = HashMap<Place, Memory>()

    fun memory(place: Place) = memories.getOrPut(place) { Memory() }

    private fun forget() {
        memories.keys.retainAll { it in places || it == Place.Home || it == Place.Search || it == Place.Library }
    }

    fun go(place: Place) {
        if (places.last() != place) places += place
    }

    /** One of the pages below: what was open before is forgotten. */
    fun goMain(place: Place) {
        places.clear()
        if (place != Place.Home) places += Place.Home
        places += place
        forget()
    }

    fun open(tile: Tile) = go(
        when {
            tile.isArtist -> Place.Artist(tile)
            tile.isAlbum -> Place.Album(tile)
            else -> Place.Playlist(tile)
        }
    )

    fun back() {
        if (places.size > 1) places.removeAt(places.lastIndex)
        forget()
    }

    // Preferences.

    fun wear(change: JSONObject.() -> Unit) {
        look = JSONObject(look.toString()).apply(change)
        kept.edit().putString("look", look.toString()).apply()
    }

    private fun keepLooks(all: List<Pair<String, JSONObject>>) {
        savedLooks = all
        kept.edit().putString("saved_looks", JSONArray(all.map { (name, look) -> JSONObject().put("name", name).put("look", look) }).toString()).apply()
    }

    fun showLooks() {
        if (looks.isEmpty()) scope.launch {
            looks = (Core.call("looks") as JSONArray).things().map { it.getString("skin") to Colours(it.getJSONObject("colours")) }
        }
    }

    fun saveLook(name: String) = keepLooks(savedLooks.filter { it.first != name } + (name to paint.to.look))

    fun forgetLook(name: String) = keepLooks(savedLooks.filter { it.first != name })

    fun wearWhole(look: JSONObject) = wear {
        keys().asSequence().toList().forEach(::remove)
        look.keys().forEach { put(it, look.get(it)) }
    }

    fun neverPlay(uri: String, name: String?) {
        never = if (name != null) never + (uri to name) else never - uri
        kept.edit().putString("never", JSONObject(never).toString()).apply()
        if (name != null) player.passOver()
    }

    fun skipExplicit(to: Boolean) {
        skipExplicit = to
        kept.edit().putBoolean("skip_explicit", to).apply()
        if (to) player.passOver()
    }

    /** Whether this song may be played by itself. Choosing it always works. */
    fun wanted(song: Song) = song.uri !in never && song.artists.none { it.uri in never } && !(skipExplicit && song.explicit)

    fun time(ms: Int) {
        wordsEarly = ms.coerceIn(-3000, 3000)
        kept.edit().putInt("words_early", wordsEarly).apply()
    }

    /** What was looked for lately, the last one first. */
    var searched by mutableStateOf<List<String>>(emptyList())
        private set

    fun searched(text: String) {
        val now = text.trim()
        if (now.length < 2) return
        // While somebody types, each step is the beginning of the next one.
        keepSearched(listOf(now) + searched.filterNot { now.startsWith(it, ignoreCase = true) || it.equals(now, ignoreCase = true) })
    }

    fun forgetSearched(text: String? = null) = keepSearched(if (text == null) emptyList() else searched - text)

    private fun keepSearched(all: List<String>) {
        searched = all.take(8)
        kept.edit().putString("searched", JSONArray(searched).toString()).apply()
    }

    fun even(to: Boolean) {
        even = to
        kept.edit().putBoolean("even", to).apply()
        MusicService.even()
    }

    /** Says something with a button beside it. */
    fun say(words: String, name: String, run: () -> Unit) {
        deed = Deed(words, name, run)
        said = words
    }

    /** Says what is wrong. Where an account is all that is missing, that is one press away. */
    fun tell(problem: String) = if (problem == CONNECT) say(problem, "Log in") { logIn() } else said = problem

    /** Says why this song can't be played now, and what can. */
    fun refuse(song: Song) = when {
        offline && stock.isEmpty() -> said = "You're offline, and “${song.name}” isn't on this phone."
        offline -> say("You're offline, and “${song.name}” isn't on this phone.", "Play what is") { player.play(stock, 0, "On this phone") }
        account == null -> tell(CONNECT)
        else -> said = "Spotify doesn't have this song."
    }

    /** What the user has set, for a file that they keep. */
    fun taken(): JSONObject = JSONObject().put("kelpline", 1).put("look", (colours ?: paint.to).look)
        .put("looks", JSONArray(savedLooks.map { (name, look) -> JSONObject().put("name", name).put("look", look) }))
        .put("sound", sound.whole()).put("never", JSONObject(never)).put("skip_explicit", skipExplicit).put("words_early", wordsEarly).put("even", even)

    /** Takes it from such a file. What isn't in it stays as it is. */
    fun take(all: JSONObject) {
        all.optJSONObject("look")?.let(::wearWhole)
        val looks = all.optJSONArray("looks").things().map { it.getString("name") to it.getJSONObject("look") }
        if (looks.isNotEmpty()) keepLooks(savedLooks.filter { (name, _) -> looks.none { it.first == name } } + looks)
        all.optJSONObject("sound")?.let(sound::take)
        all.optJSONObject("never")?.let { more -> never = never + more.keys().asSequence().associateWith(more::getString) }
        kept.edit().putString("never", JSONObject(never).toString()).apply()
        if (all.has("skip_explicit")) skipExplicit(all.optBoolean("skip_explicit"))
        if (all.has("words_early")) time(all.optInt("words_early"))
        if (all.has("even")) even(all.optBoolean("even"))
    }

    fun welcomeDone() {
        welcomed = true
        kept.edit().putBoolean("welcomed", true).apply()
    }
}
