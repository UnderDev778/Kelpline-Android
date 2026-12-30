package kelpline

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The part written in Rust, which the Windows app has as well. */
object Core {
    init {
        System.loadLibrary("kelp_phone")
    }

    @JvmStatic private external fun ask(what: String, with: String): String
    @JvmStatic external fun download(address: String): ByteArray?
    /** Finds the colours of this cover, which `colours` then uses. */
    @JvmStatic external fun cover(bytes: ByteArray)

    /** Where the sign-in is stored whenever it changes. */
    var safe: Safe? = null

    /** What went wrong, in words for people. */
    class Problem(message: String) : Exception(message)

    fun now(what: String, vararg with: Pair<String, Any?>): Any? {
        val reply = JSONObject(ask(what, JSONObject(with.toMap()).toString()))
        reply.optJSONObject("keep")?.let { safe?.close(it) }
        if (reply.has("problem")) throw Problem(reply.getString("problem"))
        return reply.opt("ok").takeIf { it != JSONObject.NULL }
    }

    suspend fun call(what: String, vararg with: Pair<String, Any?>): Any? = try {
        withContext(Dispatchers.IO) { now(what, *with) }
    } catch (problem: Problem) {
        // Whoever was called off meanwhile isn't told what went wrong, as something newer goes on.
        currentCoroutineContext().ensureActive()
        throw problem
    }

    suspend fun thing(what: String, vararg with: Pair<String, Any?>) = call(what, *with) as JSONObject
}

fun JSONArray?.things(): List<JSONObject> =
    this?.let { all -> List(all.length()) { all.getJSONObject(it) } }.orEmpty()

fun JSONObject.word(name: String): String? = if (isNull(name)) null else optString(name).ifEmpty { null }

/** An artist or album, with an address if it has a page. */
data class Name(val name: String, val uri: String?)

data class Song(
    val uri: String,
    val name: String,
    val artists: List<Name>,
    val album: Name? = null,
    val ms: Long = 0,
    val explicit: Boolean = false,
    val image: String? = null,
    val small: String? = image,
    val playable: Boolean = true,
) {
    val by get() = artists.joinToString(", ") { it.name }
    /** Whether Kelpline plays it itself: what is on this phone, and free music from the archive. */
    val isFile get() = isKept || uri.startsWith("https://archive.org/download/")
    val isKept get() = uri.startsWith("content:")

    fun json(): JSONObject = JSONObject()
        .put("uri", uri).put("name", name)
        .put("artists", JSONArray(artists.map { it.json() }))
        .put("album", album?.json()).put("duration_ms", ms).put("explicit", explicit)
        .put("image", image).put("small", small).put("playable", playable)
}

private fun Name.json() = JSONObject().put("name", name).put("uri", uri ?: JSONObject.NULL)

private fun nameOf(o: JSONObject) = Name(o.optString("name"), o.word("uri"))

fun songOf(o: JSONObject) = Song(
    uri = o.optString("uri"),
    name = o.optString("name"),
    artists = o.optJSONArray("artists").things().map(::nameOf),
    album = o.optJSONObject("album")?.let(::nameOf),
    ms = o.optLong("duration_ms"),
    explicit = o.optBoolean("explicit"),
    image = o.word("image"),
    small = o.word("small") ?: o.word("image"),
    playable = o.optBoolean("playable", true),
)

fun JSONObject.songs(name: String) = optJSONArray(name).things().map(::songOf)

/** An album, artist or playlist. */
data class Tile(
    val uri: String,
    val name: String,
    val detail: String = "",
    val year: String = "",
    val image: String? = null,
) {
    val isArtist get() = uri.contains(":artist:")
    val isAlbum get() = uri.contains(":album:")

    fun json(): JSONObject = JSONObject().put("uri", uri).put("name", name)
        .put("detail", detail).put("year", year).put("image", image)
}

fun tileOf(o: JSONObject) =
    // The library is the same as in the Windows app, down to this word.
    Tile(o.optString("uri"), o.optString("name"), o.optString("detail").replace("On this PC", "On this phone"), o.optString("year"), o.word("image"))

fun JSONObject.tiles(name: String) = optJSONArray(name).things().map(::tileOf)

/** Part of a line with the time it is sung. */
class Word(val text: String, val from: Long, val to: Long)

class Verse(val at: Long, val text: String, val words: List<Word>)

sealed interface Lyrics {
    data object Looking : Lyrics
    class Timed(val lines: List<Verse>) : Lyrics
    class Plain(val lines: List<String>) : Lyrics
    class Silent(val why: String) : Lyrics
}

suspend fun lyricsOf(song: Song): Lyrics = try {
    val found = Core.thing(
        "lyrics", "artist" to song.by, "title" to song.name,
        "album" to song.album?.name.orEmpty(), "ms" to song.ms,
    )
    val lines = found.optJSONArray("lines")
    when (found.getString("kind")) {
        "timed" -> Lyrics.Timed(lines.things().map { line ->
            val words = line.getJSONArray("words")
            Verse(line.getLong("at"), line.getString("text"), List(words.length()) {
                val word = words.getJSONArray(it)
                Word(word.getString(0), word.getLong(1), word.getLong(2))
            })
        })
        "plain" -> Lyrics.Plain(List(lines!!.length()) { lines.getString(it) })
        "instrumental" -> Lyrics.Silent("Nobody sings in this one.")
        else -> Lyrics.Silent("Nobody has written down the words of this song yet.")
    }
} catch (problem: Core.Problem) {
    Lyrics.Silent(problem.message.orEmpty())
}
