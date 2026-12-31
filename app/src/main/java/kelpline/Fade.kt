package kelpline

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Takes the sound of a player down before it is cut, and up again after that. A cut in the
 * middle of a loud sound can be heard as a tick.
 */
class Fade(private val scope: CoroutineScope, private val put: (Float) -> Unit) {
    private var level = 1f
    private var going: Job? = null
    private var goal = 1f
    /** How long the change that is going on takes. */
    private var pace = 0L

    /** Goes silent, and returns once it is. */
    suspend fun out() = go(0f, OUT).join()

    /** Goes silent so slowly that nobody notices. */
    suspend fun sleep() = go(0f, SLEEP).join()

    /** Comes back, if it isn't there already. */
    fun back() {
        if (goal != 1f) go(1f, IN)
    }

    /** Is back at once, for when nothing plays that could tick. */
    fun reset() {
        going?.cancel()
        goal = 1f
        set(1f)
    }

    private fun set(to: Float) {
        level = to
        put(to)
    }

    private fun go(to: Float, long: Long): Job {
        // Somebody who presses something doesn't wait for the slow one of the sleep timer.
        going?.takeIf { it.isActive && goal == to && pace <= long }?.let { return it }
        going?.cancel()
        goal = to
        pace = long
        val from = level
        // From halfway it only takes half as long.
        val whole = (long * kotlin.math.abs(to - from)).toLong()
        return scope.launch {
            val start = SystemClock.elapsedRealtime()
            while (true) {
                val passed = SystemClock.elapsedRealtime() - start
                if (passed >= whole) break
                val part = passed / whole.toFloat()
                // Slow at both ends, so that the change itself can't be heard.
                set(from + (to - from) * part * part * (3 - 2 * part))
                delay(if (long > 1000) STEP * 5 else STEP)
            }
            set(to)
        }.also { going = it }
    }

    private companion object {
        /** In milliseconds. Shorter ones can still be heard, and longer ones feel slow. */
        const val OUT = 130L
        const val IN = 220L
        const val STEP = 12L
        const val SLEEP = 9_000L
    }
}
