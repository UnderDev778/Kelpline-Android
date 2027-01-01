package kelpline

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player as Engine
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

enum class Repeat { Off, All, One }

/** What plays and what comes next. Kelpline keeps the order, whoever makes the sound. */
class Player(private val context: Context, private val scope: CoroutineScope) {
    var song by mutableStateOf<Song?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    /** Whether it is about to play. */
    var starting by mutableStateOf(false)
        private set
    var length by mutableLongStateOf(0)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeat by mutableStateOf(Repeat.Off)
        private set
    /** The songs in the order they are played in, and which one is on. */
    var queue by mutableStateOf<List<Song>>(emptyList())
        private set
    var at by mutableIntStateOf(0)
        private set
    /** The name of the list that is played. */
    var from by mutableStateOf("")
        private set
    var problem by mutableStateOf<String?>(null)

    /** Another device that plays instead, with its name. */
    var away by mutableStateOf<Name?>(null)
        private set
    /** When the music stops by itself, in the time since the phone was started. 0 is never. */
    var stopsAt by mutableLongStateOf(0)
        private set
    var stopsAfterSong by mutableStateOf(false)
        private set

    val upNext get() = queue.drop(at + 1)
    val throughSpotify get() = song?.isFile == false

    private var plain = emptyList<Song>()
    private var added = 0
    /** Goes up with each list that is played. */
    private var lists = 0
    private var place = 0L
    private var told = 0L
    private var files: MediaController? = null
    val voice = Voice(context, scope, ::hear)
    /** Each player has a volume of its own. */
    private val webFade = Fade(scope, voice::volume)
    private val fileFade = Fade(scope, MusicService::volume)
    /** Whether the sound comes from Spotify's player. The song that is shown can be ahead of it. */
    private var web = false
    private val fade get() = if (web) webFade else fileFade
    private var begin: Job? = null
    /** Whether Spotify's player still has an older order of the songs. */
    private var outdated = false
    /** The song that Spotify's player was asked for, until it plays. */
    private var wanted: Song? = null

    /** The place in the song in milliseconds. */
    fun position(): Long {
        val passed = if (playing) SystemClock.elapsedRealtime() - told else 0
        return (place + passed).coerceIn(0, length.coerceAtLeast(0))
    }

    /** Goes up whenever the place in the song is set, for those that show it. */
    var marks by mutableIntStateOf(0)
        private set

    private fun mark(ms: Long) {
        place = ms
        told = SystemClock.elapsedRealtime()
        marks++
    }

    // Other devices.

    private var watching: Job? = null

    /** Goes on with the music on this device, which may be this phone again. */
    fun moveTo(id: String, name: String) = scope.launch {
        try {
            if (id == voice.device) {
                away = null
                watching?.cancel()
                Core.call("move", "device" to id)
            } else {
                Core.call("move", "device" to id)
                away = Name(name, id)
                files?.pause()
                watch()
            }
        } catch (e: Core.Problem) {
            problem = e.message
        }
    }

    /** Spotify doesn't tell what other devices do, so it is asked now and then. */
    private fun watch() {
        watching?.cancel()
        watching = scope.launch {
            delay(700)
            while (away != null) {
                val told = runCatching { Core.call("elsewhere") as? JSONObject }.getOrNull()
                if (told != null && told.getJSONObject("device").word("id") != voice.device) {
                    val state = told.getJSONObject("state")
                    val now = songOf(state.getJSONObject("song"))
                    away = Name(told.getJSONObject("device").optString("name"), told.getJSONObject("device").word("id"))
                    queue.indexOfFirst { same(it, now) }.takeIf { it >= 0 }?.let { at = it }
                    song = queue.getOrNull(at)?.takeIf { same(it, now) } ?: now
                    length = now.ms
                    playing = state.getBoolean("playing")
                    mark(state.getLong("position"))
                }
                delay(if (playing) 4000 else 9000)
            }
        }
    }

    /** Presses a button of the other device. True if there is one. */
    private fun steer(command: String, ms: Long = 0): Boolean {
        val device = away?.uri ?: return false
        scope.launch {
            runCatching { Core.call("steer", "device" to device, "command" to command, "ms" to ms) }.onFailure { problem = it.message }
            watch()
        }
        return true
    }

    // Stopping later.

    private var timer: Job? = null
    /** Whether the music is fading out because the time is over. */
    private var dozing = false

    /** Somebody pressed something meanwhile, so they are awake. */
    private fun wake() {
        if (!dozing) return
        dozing = false
        timer?.cancel()
    }

    /** What was chosen for that: minutes, -1 for after this song, and 0 for never. */
    val stopping get() = if (stopsAfterSong) -1 else if (stopsAt > 0) minutes else 0
    private var minutes by mutableIntStateOf(0)

    /** Stops after so many minutes, after this song with -1, and never with 0. */
    fun stopLater(minutes: Int) {
        timer?.cancel()
        this.minutes = minutes
        stopsAfterSong = minutes < 0
        passOnRepeat()
        stopsAt = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0
        if (minutes > 0) timer = scope.launch {
            delay(minutes * 60_000L)
            stopsAt = 0
            if (!playing) return@launch
            // Whoever fell asleep shouldn't be woken by the silence.
            val now = fade
            try {
                dozing = true
                if (away == null) now.sleep()
                dozing = false
                if (playing) toggle()
                delay(500)
            } finally {
                dozing = false
                now.reset()
            }
        }
    }

    // What the user does.

    fun play(list: List<Song>, index: Int, name: String) {
        val chosen = list.getOrNull(index)?.takeIf(::canPlay)
        val songs = list.filter { canPlay(it) && (it === chosen || App.it.wanted(it)) }
        val first = chosen ?: songs.firstOrNull() ?: return list.getOrNull(index)?.let(App.it::refuse) ?: Unit
        plain = songs
        from = name
        added = 0
        lists++
        queue = if (shuffle) listOf(first) + (songs - first).shuffled() else songs
        at = queue.indexOf(first)
        start()
    }

    fun toggle() {
        wake()
        val now = song ?: return
        if (steer(if (playing) "pause" else "play")) {
            mark(position())
            playing = !playing
            return
        }
        when {
            !loaded && !playing -> start(position())
            now.isFile -> files?.run { if (isPlaying) pause() else {
                if (playbackState == Engine.STATE_IDLE) prepare()
                // After the last song it begins again.
                if (playbackState == Engine.STATE_ENDED) seekTo(0)
                play()
            } } ?: start(position())
            playing -> voice.pause()
            voice.device != null && wanted == null -> voice.resume()
            else -> start(position())
        }
    }

    fun next() {
        if (steer("next")) return
        when {
            at + 1 < queue.size -> go(at + 1)
            repeat == Repeat.All && queue.isNotEmpty() -> go(0)
        }
    }

    fun previous() {
        if (steer("previous")) return
        if (position() > 4000 || at == 0) seek(0) else go(at - 1)
    }

    fun seek(ms: Long) {
        wake()
        mark(ms)
        if (steer("seek", ms)) return
        val file = song?.isFile == true
        seeking?.cancel()
        seeking = scope.launch {
            softly { if (file) files?.seekTo(ms) else voice.seek(ms) }
            MusicService.news()
        }
    }

    private var seeking: Job? = null

    // Going on where it was, also after Android or the user has ended Kelpline.

    private lateinit var kept: SharedPreferences
    /** Whether a player has the song that is shown. Right after the start none has it yet. */
    private var loaded = false

    /** Shows what was on the last time, and from then on keeps what is on. */
    fun begin(kept: SharedPreferences) {
        this.kept = kept
        runCatching { bring(JSONObject(kept.getString("playing", null) ?: "{}")) }
        scope.launch {
            snapshotFlow { listOf(queue, at, playing, shuffle, repeat, from) }.drop(1).collectLatest {
                // Many songs that are skipped at once are only written down once.
                delay(700)
                keep()
                while (playing) {
                    delay(10_000)
                    kept.edit().putLong("playing_ms", position()).apply()
                }
            }
        }
    }

    private fun bring(all: JSONObject) {
        val songs = all.songs("queue")
        val here = all.optInt("at")
        shuffle = all.optBoolean("shuffle")
        repeat = Repeat.entries.getOrElse(all.optInt("repeat")) { Repeat.Off }
        val now = songs.getOrNull(here) ?: return
        queue = songs
        plain = songs
        at = here
        from = all.optString("from")
        song = now
        length = now.ms
        mark(kept.getLong("playing_ms", 0).coerceIn(0, now.ms.coerceAtLeast(0)))
    }

    fun keep() {
        val first = (at - BEFORE).coerceAtLeast(0)
        val songs = queue.subList(first.coerceAtMost(queue.size), (at + AFTER).coerceAtMost(queue.size))
        val all = JSONObject().put("queue", JSONArray(songs.map { it.json() })).put("at", at - first).put("from", from).put("shuffle", shuffle).put("repeat", repeat.ordinal)
        kept.edit().putString("playing", all.toString()).putLong("playing_ms", position()).apply()
    }

    /** Does what cuts the sound that plays while it is silent. */
    suspend fun softly(cut: suspend () -> Unit) {
        val now = fade
        if (!playing || away != null) return cut()
        now.out()
        try {
            cut()
            // Spotify's player takes a moment until it does what it is told.
            delay(if (web) 120 else 30)
        } finally {
            now.back()
        }
    }

    /** Plays a song that comes later in the queue. */
    fun go(index: Int) {
        if (index !in queue.indices) return
        at = index
        added = 0
        start()
    }

    fun playNext(song: Song) = insert(song, at + 1)

    fun enqueue(song: Song) = insert(song, at + 1 + added)

    private fun insert(song: Song, index: Int) {
        if (queue.isEmpty()) return play(listOf(song), 0, "")
        queue = queue.toMutableList().apply { add(index.coerceAtMost(size), song) }
        added++
        passOnRest()
    }

    fun takeOut(index: Int) {
        val gone = queue.getOrNull(index)?.takeIf { index > at } ?: return
        val (list, before) = lists to added
        queue = queue.toMutableList().apply { removeAt(index) }
        if (index <= at + added) added--
        passOnRest()
        App.it.say("${gone.name} is out of the queue", "Undo") {
            // Another list plays by now, and it doesn't belong there.
            if (list != lists) return@say
            if (index <= at + before) added++
            queue = queue.toMutableList().apply { add(index.coerceIn(minOf(at + 1, size), size), gone) }
            passOnRest()
        }
    }

    /** Lets a song that comes later play earlier or later than that. */
    fun move(from: Int, to: Int) {
        if (from == to || minOf(from, to) <= at || maxOf(from, to) >= queue.size) return
        queue = queue.toMutableList().apply { add(to, removeAt(from)) }
        passOnRest()
    }

    /** Takes out what isn't wanted any more, and goes on if it is playing. */
    fun passOver() {
        val now = queue.getOrNull(at) ?: return
        plain = plain.filter { it === now || App.it.wanted(it) }
        queue = queue.take(at + 1) + queue.drop(at + 1).filter(App.it::wanted)
        added = 0
        passOnRest()
        if (App.it.wanted(now)) return
        if (at + 1 < queue.size || repeat == Repeat.All && queue.size > 1) next() else if (playing) toggle()
    }

    fun changeShuffle() {
        shuffle = !shuffle
        val now = queue.getOrNull(at) ?: return
        val rest = if (shuffle) queue.drop(at + 1).shuffled() else plain.drop(plain.indexOf(now) + 1)
        queue = queue.take(at + 1) + rest
        added = 0
        passOnRest()
    }

    fun changeRepeat() {
        repeat = Repeat.entries[(repeat.ordinal + 1) % 3]
        passOnRepeat()
        outdated = outdated || repeat == Repeat.One
    }

    /**
     * Headphones were pulled out, so nothing should come out of the phone's own speaker. For
     * files Android's player does the same.
     */
    fun unplugged() {
        if (!throughSpotify || away != null) return
        hushed = starting || wanted != null
        voice.pause()
    }

    /** Whether the song that is about to begin shouldn't be heard after all. */
    private var hushed = false

    /** Stops for good, as after leaving the account. */
    fun leave() {
        voice.end()
        webFade.reset()
        if (throughSpotify) {
            queue = emptyList()
            song = null
            playing = false
            loaded = false
        }
    }

    // Songs without an address on Spotify, such as from the open catalogue.

    /** What was looked up already. Nothing means that Spotify doesn't have it. */
    private val found = HashMap<String, Song?>()

    private fun isKnown(song: Song) = song.isFile || song.playable && song.uri.startsWith("spotify:track:")

    /** With an account, a song that isn't known yet can be looked up. */
    fun canPlay(song: Song) = App.it.here(song) != null ||
        !App.it.offline && (isKnown(song) || App.it.account != null && (song.uri !in found || found[song.uri] != null))

    /** The file to play instead of this song: without internet, without an account that can play it, and for what was downloaded. */
    private fun fromHere(song: Song): Song? {
        val spotify = App.it.account != null && !App.it.freeAccount && !App.it.offline && !song.isFile && song.playable
        val file = if (song.isKept || spotify) null else App.it.here(song)
        // The names and the cover that the user knows it by stay.
        return file?.copy(name = song.name, artists = song.artists, album = song.album, image = song.image ?: file.image, small = song.small ?: file.small)
    }

    /** The song as Spotify has it, or nothing if it doesn't. */
    suspend fun lookUp(song: Song): Song? {
        if (isKnown(song)) return song
        if (App.it.account == null) return null
        if (song.uri in found) return found[song.uri]
        val answer = Core.thing("choose", "artist" to song.by, "title" to song.name)
        if (answer.has("wait")) throw Core.Problem("That was a lot at once for Spotify. Try again in ${answer.getLong("wait")} seconds.")
        val there = answer.optJSONObject("song")?.let(::songOf)
        val names = song.artists.map { it.name.lowercase() }
        val right = there?.takeIf { answer.optBoolean("sure") || it.artists.any { artist -> names.any { name -> artist.name.lowercase() in name } } }
        // The cover that the user knows it by stays.
        return right?.copy(image = song.image ?: right.image, small = song.small ?: right.small).also { found[song.uri] = it }
    }

    private fun put(old: Song, new: Song) {
        queue = queue.map { if (it === old) new else it }
        plain = plain.map { if (it === old) new else it }
    }

    /** Looks up what comes next, so that it is ready in time. */
    private suspend fun prepare() {
        for (song in queue.drop(at + 1).take(AHEAD).filterNot(::isKnown)) {
            val there = runCatching { lookUp(song) }.getOrElse { return }
            if (there != null) put(song, there) else queue = queue.filterNot { it === song }
        }
    }

    // Making it play.

    private fun start(ms: Long = 0) {
        wake()
        var now = queue.getOrNull(at) ?: return
        // All of them are looked at, so that files that follow each other have no gap between them.
        if (fromHere(now) != null) {
            queue = queue.map { fromHere(it) ?: it }
            now = queue[at]
        }
        if (App.it.offline && !now.isKept) return miss(now)
        // What plays until now goes silent while the next one is got ready.
        seeking?.cancel()
        val quiet = fade.takeIf { playing && away == null }?.let { old -> scope.launch { old.out() } }
        song = now
        length = now.ms
        mark(ms)
        // Choosing a song here brings the music back to this phone.
        away = null
        watching?.cancel()
        begin?.cancel()
        // What the players still say about the song before is of no use any more.
        starting = true
        loaded = true
        hushed = false
        wanted = now.takeIf { !it.isFile }
        begin = scope.launch {
            starting = true
            try {
                // Right after the start of the app the account is still on its way.
                if (!now.isFile) withTimeoutOrNull(20_000) { snapshotFlow { App.it.connecting && App.it.account == null }.first { !it } }
                val there = lookUp(now)
                quiet?.join()
                if (there == null) {
                    wanted = null
                    loaded = false
                    files?.pause()
                    fade.back()
                    val missing = now
                    problem = if (App.it.account == null) CONNECT else "Spotify doesn't have “${missing.name}”."
                    if (App.it.account != null && at + 1 < queue.size) {
                        queue = queue.filterNot { it === missing }
                        scope.launch { start() }
                    }
                    return@launch
                }
                if (there !== now) {
                    put(now, there)
                    now = there
                    song = there
                    length = there.ms
                }
                val engine = files ?: connect()
                MusicService.show(web = !now.isFile)
                // The equaliser goes to the player that is next, and is there before its sound.
                App.it.sound.use(if (now.isFile) MusicService.filesSound ?: Sound.PHONE else Sound.PHONE)
                web = !now.isFile
                if (now.isFile) {
                    wanted = null
                    voice.pause()
                    engine?.playFiles(ms)
                    delay(60)
                    fileFade.back()
                } else {
                    engine?.pause()
                    playing = false
                    if (App.it.account == null) throw Core.Problem(CONNECT)
                    if (App.it.freeAccount) throw Core.Problem(PREMIUM)
                    wanted = now
                    val ready = queue.drop(at).takeWhile { !it.isFile && isKnown(it) }.take(MOST)
                    // What isn't ready is given to Spotify once it is its turn.
                    outdated = ready.size < queue.size - at && ready.size < MOST
                    voice.play(ready, ms)
                    prepare()
                }
            } catch (e: Core.Problem) {
                wanted = null
                loaded = false
                problem = e.message
                // What played until now isn't the song that is shown any more.
                if (!now.isFile) files?.pause()
                webFade.reset()
                fileFade.reset()
            } finally {
                // A newer one is starting by itself.
                if (begin === currentCoroutineContext()[Job]) starting = false
            }
        }
    }

    /** Without internet only what is on this phone can play, so it goes on with the next one that is. */
    private fun miss(song: Song) {
        val next = (at + 1..queue.lastIndex).firstOrNull { App.it.here(queue[it]) != null }
        if (next != null) {
            at = next
            return start()
        }
        begin?.cancel()
        files?.pause()
        voice.pause()
        this.song = song
        length = song.ms
        mark(0)
        playing = false
        starting = false
        loaded = false
        App.it.refuse(song)
    }

    /** The files that follow each other from here, so that there is no gap between them. */
    private fun run() = queue.drop(at).takeWhile { it.isFile }

    private fun MediaController.playFiles(ms: Long) {
        setMediaItems(run().map(::itemOf), 0, ms)
        passOnRepeat()
        prepare()
        play()
    }

    private fun passOnRest() {
        outdated = true
        MusicService.news()
        val engine = files?.takeIf { song?.isFile == true } ?: return
        val here = engine.currentMediaItemIndex
        engine.removeMediaItems(here + 1, engine.mediaItemCount)
        engine.addMediaItems(run().drop(1).map(::itemOf))
    }

    private fun passOnRepeat() {
        files?.takeIf { song?.isFile == true }?.repeatMode = if (repeat == Repeat.One && !stopsAfterSong) Engine.REPEAT_MODE_ONE else Engine.REPEAT_MODE_OFF
    }

    private suspend fun connect(): MediaController? = try {
        val token = SessionToken(context, ComponentName(context, MusicService::class.java))
        MediaController.Builder(context, token).buildAsync().await().also { engine ->
            engine.addListener(object : Engine.Listener {
                override fun onEvents(player: Engine, events: Engine.Events) = hearFiles(player, events)
                override fun onPlayerError(error: PlaybackException) {
                    problem = "This file can't be played."
                    if (at + 1 < queue.size) next()
                }
            })
            files = engine
        }
    } catch (_: Exception) {
        problem = "Android's media service doesn't answer."
        null
    }

    // What the players say.

    private fun hearFiles(engine: Engine, events: Engine.Events) {
        if (song?.isFile != true) return
        val id = engine.currentMediaItem?.mediaId
        if (events.contains(Engine.EVENT_MEDIA_ITEM_TRANSITION) && id != null && id != song?.uri) {
            if (stopsAfterSong) after()
            // The phone's own buttons go through the songs as well.
            val step = listOf(at + 1, at - 1).firstOrNull { queue.getOrNull(it)?.uri == id } ?: queue.indexOfFirst { it.uri == id }
            if (step >= 0) goTo(step)
        }
        playing = engine.isPlaying
        if (playing && events.contains(Engine.EVENT_IS_PLAYING_CHANGED) && seeking?.isActive != true) fileFade.back()
        if (engine.duration > 0) length = engine.duration
        mark(engine.currentPosition)
        if (engine.playbackState == Engine.STATE_ENDED) after()
    }

    /** The player went on by itself. */
    private fun goTo(step: Int) {
        at = step
        if (added > 0) added--
        song = queue[step]
        length = queue[step].ms
    }

    /** A song has come to its end. */
    private fun after() {
        if (stopsAfterSong) {
            stopsAfterSong = false
            passOnRepeat()
            playing = false
            if (throughSpotify) voice.pause() else files?.pause()
            return
        }
        when {
            repeat == Repeat.One -> start()
            at + 1 < queue.size -> go(at + 1)
            repeat == Repeat.All && queue.isNotEmpty() -> go(0)
            else -> playing = false
        }
    }

    private fun hear(said: Voice.Said) {
        when (said) {
            is Voice.Said.Problem -> { problem = said.why; starting = false; webFade.reset() }
            Voice.Said.Free -> { App.it.freeAccount = true; problem = PREMIUM; starting = false }
            Voice.Said.Away -> if (throughSpotify && away == null) playing = false
            is Voice.Said.State -> hear(said)
        }
        MusicService.news()
    }

    private fun hear(state: Voice.Said.State) {
        val asked = wanted
        if (asked != null && !same(asked, state.song)) return
        wanted = null
        if (hushed && state.playing) voice.pause()
        hushed = false
        if (state.over) return if (playing) after() else Unit
        // It is quiet here while another device plays.
        if (away != null && !state.playing) return
        away = null
        val now = song
        if (now?.isFile == true) return if (state.playing && !starting) voice.pause() else Unit
        if (now == null || !same(now, state.song)) {
            // It went on to another song, which is right unless the order was changed since.
            val follows = queue.getOrNull(at + 1)
            when {
                stopsAfterSong || repeat == Repeat.One || outdated && queue.isNotEmpty() -> return after()
                follows != null && same(follows, state.song) -> goTo(at + 1)
                else -> {
                    // Another device chose this song.
                    queue = listOf(state.song)
                    plain = queue
                    at = 0
                    from = ""
                    song = state.song
                }
            }
        }
        length = state.length
        playing = state.playing
        if (playing && seeking?.isActive != true) webFade.back()
        mark(state.ms)
    }

    private fun same(a: Song, b: Song): Boolean {
        return a.uri == b.uri || plain(a.name) == plain(b.name) && plain(a.name).isNotEmpty()
    }

    /** Notes songs that were really listened to, for the suggestions. */
    suspend fun noteHeard(song: Song) {
        delay(20_000)
        runCatching { Core.call("heard", "song" to song.json()) }
    }

    private companion object {
        /** How many songs are looked up ahead of their turn. */
        const val AHEAD = 4
        /** How many songs Spotify takes at once. */
        const val MOST = 100
        /** How many songs before and after this one are kept for the next time. */
        const val BEFORE = 50
        const val AFTER = 300
    }
}

const val CONNECT = "Connect a Spotify account with Premium to play this song."
const val PREMIUM = "On phones, Spotify only lets Premium accounts play in other apps."

private suspend fun <T> ListenableFuture<T>.await(): T = suspendCoroutine { go ->
    addListener({ runCatching { get() }.fold(go::resume, go::resumeWithException) }, Runnable::run)
}
