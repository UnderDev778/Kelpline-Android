package kelpline

import android.media.audiofx.DynamicsProcessing
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private fun bandsOf(all: JSONArray) = List(all.length()) { all.getInt(it) }

/**
 * The equaliser and the extra volume. Android lets an app change its own sound, or that of the
 * whole phone. Spotify's player doesn't tell which sound is its own, so for that it is the
 * whole phone's, but only while Kelpline plays.
 */
class Sound(private val scope: CoroutineScope, private val store: (JSONObject) -> Unit, from: JSONObject) {
    var on by mutableStateOf(from.optBoolean("equaliser"))
        private set
    /** In decibels, lowest pitch first. */
    var bands by mutableStateOf(from.optJSONArray("bands")?.let(::bandsOf)?.takeIf { it.size == PITCHES.size } ?: List(PITCHES.size) { 0 })
        private set
    /** In percent. 100 is as loud as the song is. */
    var volume by mutableStateOf(from.optInt("volume", 100).coerceIn(100, MOST))
        private set
    /** Sounds that the user has given a name. */
    var kept by mutableStateOf(from.optJSONArray("kept").things().map { it.getString("name") to bandsOf(it.getJSONArray("bands")) })
        private set
    /** What the sound that is set now is called, if it has a name. */
    val name get() = (kept + ready).firstOrNull { it.second == bands }?.first
    /** The ready-made sounds. */
    var ready by mutableStateOf<List<Pair<String, List<Int>>>>(emptyList())
        private set
    /** Whether the user listens to the song as it is, for comparing. */
    private var aside = false
    /** Why it can't be done on this phone. */
    var problem by mutableStateOf<String?>(null)
        private set

    val possible = Build.VERSION.SDK_INT >= 28
    private val wanted get() = on && bands.any { it != 0 } || volume > 100
    private var effect: Any? = null
    private var session = NONE
    private var playing = false
    private var rest: Job? = null
    /** Whether it was put on the sound path of the whole phone before anything played there. */
    var early = false
        private set

    fun turn(to: Boolean) { on = to; changed() }

    fun choose(curve: List<Int>) { bands = curve; on = true; changed() }

    fun band(i: Int, to: Int) { bands = bands.toMutableList().also { it[i] = to.coerceIn(-12, 12) }; on = true; changed() }

    /** The low bands together, and the high ones. Those next to them follow half of the way. */
    val bass get() = bands.take(3).average().roundToInt()
    val treble get() = bands.takeLast(3).average().roundToInt()

    fun bass(to: Int) = shift(to - bass, listOf(1f, 1f, 1f, 0.5f))

    fun treble(to: Int) = shift(to - treble, listOf(1f, 1f, 1f, 0.5f).reversed(), PITCHES.size - 4)

    private fun shift(by: Int, parts: List<Float>, from: Int = 0) {
        bands = bands.mapIndexed { i, value -> (value + by * (parts.getOrNull(i - from) ?: 0f)).roundToInt().coerceIn(-12, 12) }
        on = true
        changed()
    }

    fun keep(name: String) { kept = kept.filter { it.first != name } + (name to bands); changed() }

    fun forget(name: String) { kept = kept.filter { it.first != name }; changed() }

    /** Reads the ready-made sounds, which are the same as in the Windows app. */
    suspend fun begin() {
        val all = Core.call("curves") as JSONArray
        ready = List(all.length()) { i -> all.getJSONArray(i).let { it.getString(0) to bandsOf(it.getJSONArray(1)) } }
    }

    /** Lets the song be heard as it is for a moment. The effect stays in place, so nothing ticks. */
    fun compare(without: Boolean) {
        if (without == aside) return
        aside = without
        if (effect != null) apply()
    }

    fun louder(to: Int) { volume = to.coerceIn(100, MOST); changed() }

    /** All of it, to be kept. */
    fun whole(): JSONObject {
        val own = kept.map { (name, bands) -> JSONObject().put("name", name).put("bands", JSONArray(bands)) }
        return JSONObject().put("equaliser", on).put("bands", JSONArray(bands)).put("volume", volume).put("kept", JSONArray(own))
    }

    /** Takes over what was kept elsewhere. */
    fun take(all: JSONObject) {
        all.optJSONArray("bands")?.let(::bandsOf)?.takeIf { it.size == PITCHES.size }?.let { own -> bands = own.map { it.coerceIn(-12, 12) } }
        on = all.optBoolean("equaliser", on)
        volume = all.optInt("volume", volume).coerceIn(100, MOST)
        val own = all.optJSONArray("kept").things().map { it.getString("name") to bandsOf(it.getJSONArray("bands")) }.filter { it.second.size == PITCHES.size }
        kept = kept.filter { (name, _) -> own.none { it.first == name } } + own
        changed()
    }

    private fun changed() {
        store(whole())
        apply()
    }

    /**
     * Puts it on the sound path that is in use now. Android chooses that when it is made, and
     * the right one can only be known once something plays. It can be heard, so it is only
     * done when it has to be, and while the music is silent.
     */
    fun again() {
        release()
        apply()
        early = false
    }

    /** The phone plays through something else now, such as headphones. */
    fun moved() {
        if (effect != null && session == PHONE) early = true
    }

    /** Which sound is played next. 0 is that of the whole phone. */
    fun use(session: Int) {
        if (session == this.session) return
        release()
        this.session = session
        apply()
    }

    /**
     * Whether it plays now. It stays in place for a moment after that, as between two songs:
     * taking it off and putting it on again would be heard as a tick.
     */
    fun follow(playing: Boolean) {
        rest?.cancel()
        if (playing == this.playing) return
        if (playing) {
            this.playing = true
            return apply()
        }
        rest = scope.launch {
            delay(REST)
            this@Sound.playing = false
            apply()
        }
    }

    private fun release() {
        if (possible) (effect as? DynamicsProcessing)?.release()
        effect = null
    }

    private fun apply() {
        if (!possible || session == NONE) return
        if (!wanted || !playing) return release()
        problem = try {
            shape()
            null
        } catch (e: RuntimeException) {
            android.util.Log.w("Kelpline", "sound: ${e.message}")
            release()
            "This phone doesn't let Kelpline change the sound."
        }
    }

    @RequiresApi(28)
    private fun shape() {
        val on = this.on && !aside
        val up = if (on) bands.max().coerceAtLeast(0) else 0
        // Loud songs need some room for what is raised. The limiter catches the rest.
        val level = if (aside) 0f else 20 * log10(volume / 100f) - up * ROOM
        // Android changes everything within a band by the same amount. With ten of them there
        // would be steps in the sound, so the line between the ten has many small ones.
        val fine = DynamicsProcessing.Eq(true, true, FINE)
        for (i in 0 until FINE) {
            val middle = (i + 0.5f) / FINE * PITCHES.size - 0.5f
            val end = if (i + 1 < FINE) PITCHES[0] * 2f.pow((i + 1f) / FINE * PITCHES.size - 0.5f) else 20_000f
            fine.setBand(i, DynamicsProcessing.EqBand(true, end, if (on) smooth(bands, middle) else 0f))
        }
        val catch = DynamicsProcessing.Limiter(true, true, 0, 1f, 70f, 12f, -1.5f, 0f)
        val old = effect as? DynamicsProcessing
        if (old != null && old.hasControl()) {
            old.setPreEqAllChannelsTo(fine)
            old.setLimiterAllChannelsTo(catch)
            old.setInputGainAllChannelsTo(level)
            return
        }
        release()
        fun make(frame: Float) = DynamicsProcessing(
            0, session,
            DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, FINE, false, 0, false, 0, true)
                .setPreferredFrameDuration(frame).setPreEqAllChannelsTo(fine).setLimiterAllChannelsTo(catch).setInputGainAllChannelsTo(level).build(),
        )
        // Should a phone not want to look at that much at once, the usual amount will do.
        effect = (try { make(FRAME) } catch (_: RuntimeException) { make(10f) }).apply { enabled = true }
        early = session == PHONE
    }

    companion object {
        val PITCHES = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        const val MOST = 400
        /** Three for each octave. */
        private const val FINE = 30
        /**
         * How much music Android looks at in one go, in milliseconds. The lowest notes swing
         * only 31 times a second, so in the usual 10 they can't be told apart from the others.
         */
        private const val FRAME = 40f
        private const val ROOM = 0.25f
        private const val NONE = -1
        /** How long it stays after the music, in milliseconds. */
        private const val REST = 6_000L
        /** The sound of the whole phone. */
        const val PHONE = 0
    }
}
