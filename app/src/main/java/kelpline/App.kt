package kelpline

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.system.Os
import android.telephony.TelephonyManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import java.io.File
import java.util.Locale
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
}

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

/** Everything that lives as long as the app does. */
class App : Application() {
    companion object {
        lateinit var it: App
            private set
        val AUDIO = if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"
    }

    val scope = MainScope()
    lateinit var player: Player
        private set
    lateinit var paint: Paint
        private set
    lateinit var sound: Sound
        private set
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
    var loved by mutableStateOf(false)
        private set
    /** The song whose menu is open, and the playlist it was opened in. */
    var menu by mutableStateOf<Pair<Song, String?>?>(null)
    var said by mutableStateOf<String?>(null)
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

    override fun onCreate() {
        super.onCreate()
        it = this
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
        wordsEarly = kept.getInt("words_early", 0)
        skipExplicit = kept.getBoolean("skip_explicit", false)
        never = JSONObject(kept.getString("never", null) ?: "{}").let { all -> all.keys().asSequence().associateWith(all::getString) }
        val safe = Safe(this)
        Core.safe = safe
        Core.now("begin", "folder" to filesDir.path, "kept" to safe.open())
        Covers.begin(this)
        paint = Paint(Colours(Core.now("colours", "look" to look) as JSONObject))
        player = Player(this, scope)
        sound = Sound({ kept.edit().putString("sound", it.toString()).apply() }, JSONObject(kept.getString("sound", null) ?: "{}"))
        savedLooks = JSONArray(kept.getString("saved_looks", null) ?: "[]").things().map { it.getString("name") to it.getJSONObject("look") }
        follow()
        restore()
        scope.launch(Dispatchers.IO) { Covers.tidy() }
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
            snapshotFlow { Triple(player.throughSpotify, player.playing, player.away != null) }.collectLatest { (web, playing, away) ->
                sound.follow(if (web) Sound.PHONE else MusicService.filesSound ?: Sound.PHONE, playing && !away)
                if (web && playing) {
                    delay(900)
                    sound.again()
                }
            }
        }
        scope.launch {
            snapshotFlow { player.song to version }.collectLatest { (song, _) ->
                loved = song != null && runCatching { Core.call("is_liked", "uri" to song.uri) as Boolean }.getOrDefault(false)
            }
        }
        scope.launch {
            snapshotFlow { player.song?.takeIf { player.playing } }
                .collectLatest { song -> if (song != null) player.noteHeard(song) }
        }
    }

    // The account.

    /** Signs in again with what was kept, or goes on without an account. */
    private fun restore() = scope.launch {
        connecting = true
        code = Core.thing("account").word("app").orEmpty()
        var wait = 4_000L
        while (account == null) {
            try {
                (Core.call("restore") as? JSONObject)?.let { welcome(it) }
                break
            } catch (problem: Core.Problem) {
                // Without internet it goes on without the account, and tries again in a while.
                accountProblem = problem.message
                connecting = false
                load()
                refresh()
                if (code.isEmpty() && !checking || "ended" in problem.message.orEmpty()) return@launch
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(60_000)
        }
        connecting = false
        load()
        refresh()
    }

    private fun welcome(person: JSONObject) {
        account = Person(person.optString("name"), person.word("image"))
        accountProblem = null
        freeAccount = false
        // The first song then starts faster.
        scope.launch { player.voice.begin() }
    }

    /** Gives Spotify's page for signing in to `open`, and waits until that is done. */
    fun connect(id: String, open: (String) -> Unit) = scope.launch {
        accountProblem = null
        connecting = true
        try {
            open(Core.call("connect", "id" to id.trim()) as String)
            welcome(Core.thing("connected"))
            code = id.trim()
            home = HomeData()
            load()
            refresh()
            goMain(Place.Home)
        } catch (problem: Core.Problem) {
            accountProblem = problem.message
        }
        connecting = false
    }

    fun giveUp() = scope.launch { Core.call("cancel") }

    fun leave() = change("Your account is disconnected") {
        player.leave()
        Core.call("leave")
        account = null
        home = HomeData()
        load()
    }

    // The home page.

    private var finding: Job? = null

    fun load() {
        if (finding?.isActive == true) return
        finding = scope.launch {
            homeProblem = null
            try {
                val own = Core.thing("home")
                val kept = Core.thing("kept")
                show(own, kept.getJSONObject("picks"))
                if (kept.getBoolean("renew")) {
                    looking = home.popular.isEmpty()
                    show(own, Core.thing("picks", "country" to country()))
                }
            } catch (problem: Core.Problem) {
                homeProblem = problem.message
            }
            looking = false
        }
    }

    private fun show(own: JSONObject, picks: JSONObject) {
        home = HomeData(own.songs("heard"), own.songs("often"), own.tiles("artists"), picks.songs("for_you"), picks.songs("popular"), picks.tiles("albums"), picks.tiles("artists"))
    }

    private fun country(): String {
        val phone = getSystemService(TelephonyManager::class.java)
        return phone?.networkCountryIso.orEmpty().ifEmpty { Locale.getDefault().country }.uppercase()
    }

    // The library.

    fun refresh() {
        scope.launch {
            playlists = runCatching { (Core.call("playlists") as JSONArray).things().map(::tileOf) }.getOrDefault(playlists)
        }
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

    /** The song as Spotify knows it, which a connected account needs. */
    suspend fun onSpotify(song: Song): Song =
        if (account == null) song else player.lookUp(song) ?: throw Core.Problem("Spotify doesn't have this song.")

    /** The music on this phone, by name. */
    suspend fun files(): List<Song> = withContext(Dispatchers.IO) {
        val all = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
        )
        val songs = mutableListOf<Song>()
        val which = "${MediaStore.Audio.Media.IS_MUSIC} != 0" + if (checking) " AND ${MediaStore.Audio.Media.DATA} LIKE '%/Kelpline check/%'" else ""
        contentResolver.query(all, columns, which, null, MediaStore.Audio.Media.TITLE)?.use { row ->
            while (row.moveToNext()) {
                val cover = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, row.getLong(4)).toString()
                val artist = row.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: "Unknown artist"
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

    val mayReadFiles get() = checkSelfPermission(AUDIO) == PackageManager.PERMISSION_GRANTED

    // Going places.

    fun go(place: Place) {
        if (places.last() != place) places += place
    }

    /** One of the pages below: what was open before is forgotten. */
    fun goMain(place: Place) {
        places.clear()
        if (place != Place.Home) places += Place.Home
        places += place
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

    fun welcomeDone() {
        welcomed = true
        kept.edit().putBoolean("welcomed", true).apply()
    }
}
