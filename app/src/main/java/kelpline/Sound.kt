package kelpline

import android.media.audiofx.DynamicsProcessing
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.log10
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/**
 * The equaliser and the extra volume. Android lets an app change its own sound, or that of the
 * whole phone. Spotify's player doesn't tell which sound is its own, so for that it is the
 * whole phone's, but only while Kelpline plays.
 */
class Sound(private val kept: (JSONObject) -> Unit, from: JSONObject) {
    var on by mutableStateOf(from.optBoolean("equaliser"))
        private set
    /** In decibels, lowest pitch first. */
    var bands by mutableStateOf(from.optJSONArray("bands")?.let { all -> List(all.length()) { all.getInt(it) } }?.takeIf { it.size == PITCHES.size } ?: List(PITCHES.size) { 0 })
        private set
    /** In percent. 100 is as loud as the song is. */
    var volume by mutableStateOf(from.optInt("volume", 100).coerceIn(100, MOST))
        private set
    /** Why it can't be done on this phone. */
    var problem by mutableStateOf<String?>(null)
        private set

    val possible = Build.VERSION.SDK_INT >= 28
    private val wanted get() = on && bands.any { it != 0 } || volume > 100
    private var effect: Any? = null
    private var session = NONE
    private var playing = false

    fun turn(to: Boolean) { on = to; changed() }

    fun choose(curve: List<Int>) { bands = curve; on = true; changed() }

    fun band(i: Int, to: Int) { bands = bands.toMutableList().also { it[i] = to.coerceIn(-12, 12) }; on = true; changed() }

    fun louder(to: Int) { volume = to.coerceIn(100, MOST); changed() }

    private fun changed() {
        kept(JSONObject().put("equaliser", on).put("bands", JSONArray(bands)).put("volume", volume))
        apply()
    }

    /**
     * Puts it on the sound path that is in use now. Android chooses that when it is made, and
     * the right one can only be known once something plays.
     */
    fun again() {
        release()
        apply()
    }

    /** Which sound is played, and whether it plays now. 0 is that of the whole phone. */
    fun follow(session: Int, playing: Boolean) {
        if (session == this.session && playing == this.playing) return
        if (session != this.session) release()
        this.session = session
        this.playing = playing
        apply()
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
        val up = if (on) bands.max().coerceAtLeast(0) else 0
        // Loud songs need some room for what is raised. The limiter catches the rest.
        val level = 20 * log10(volume / 100f) - up * ROOM
        val bands = DynamicsProcessing.Eq(true, true, PITCHES.size)
        PITCHES.forEachIndexed { i, pitch ->
            val end = if (i + 1 < PITCHES.size) sqrt(pitch.toFloat() * PITCHES[i + 1]) else 20_000f
            bands.setBand(i, DynamicsProcessing.EqBand(true, end, if (on) this.bands[i].toFloat() else 0f))
        }
        val catch = DynamicsProcessing.Limiter(true, true, 0, 1f, 70f, 12f, -1.5f, 0f)
        val old = effect as? DynamicsProcessing
        if (old != null && old.hasControl()) {
            old.setPreEqAllChannelsTo(bands)
            old.setLimiterAllChannelsTo(catch)
            old.setInputGainAllChannelsTo(level)
            return
        }
        release()
        val how = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, PITCHES.size, false, 0, false, 0, true,
        ).setPreferredFrameDuration(10f).setPreEqAllChannelsTo(bands).setLimiterAllChannelsTo(catch).setInputGainAllChannelsTo(level).build()
        effect = DynamicsProcessing(0, session, how).apply { enabled = true }
    }

    companion object {
        val PITCHES = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        const val MOST = 400
        private const val ROOM = 0.25f
        private const val NONE = -1
        /** The sound of the whole phone. */
        const val PHONE = 0
    }
}
