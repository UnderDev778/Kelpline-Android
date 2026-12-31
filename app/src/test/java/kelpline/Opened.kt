package kelpline

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ActivityScenario
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Opens the app as on a phone, with songs that are on. */
@RunWith(RobolectricTestRunner::class)
abstract class Opened {
    companion object {
        @JvmStatic @BeforeClass fun phone() = Phone.begin()
    }

    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var window: ActivityScenario<MainActivity>
    protected val app get() = App.it

    @Before fun open() {
        compose.mainClock.autoAdvance = false
        window = ActivityScenario.launch(MainActivity::class.java)
        calm()
    }

    @After fun shut() {
        window.close()
        // Android would end the service with the app, which goes on here for the next test.
        val running = MusicService::class.java.getDeclaredField("running").apply { isAccessible = true }
        (running.get(null) as MusicService?)?.onDestroy()
    }

    /** Lets the app do what it is at, also what comes from other threads. */
    protected fun calm(steps: Int = 8) = repeat(steps) {
        // The clock only goes on when it is told to.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
        compose.mainClock.advanceTimeBy(80)
        Thread.sleep(12)
    }

    protected fun until(what: String, most: Int = 500, done: () -> Boolean) {
        repeat(most) { if (done()) return; calm(1) }
        throw AssertionError("It didn't happen: $what")
    }

    protected fun picture(name: String) {
        val to = System.getProperty("pictures") ?: return
        val file = File(to, "$name.png").apply { parentFile?.mkdirs() }
        // Without this it can be the picture from before.
        window.onActivity { it.window.decorView.invalidate() }
        calm(2)
        val whole = compose.onRoot().captureToImage().asAndroidBitmap()
        val small = Bitmap.createScaledBitmap(whole, whole.width / 3, whole.height / 3, true)
        file.outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected val pressed = SemanticsMatcher("can be pressed") { SemanticsActions.OnClick in it.config }

    protected fun nameOf(node: SemanticsNode): String {
        fun words(n: SemanticsNode): List<String> =
            n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.children.flatMap(::words)
        return words(node).joinToString(" ").take(60)
    }

    protected fun press(node: SemanticsNodeInteraction) = node.performSemanticsAction(SemanticsActions.OnClick)

    protected fun press(name: String) {
        press(compose.onNode(pressed and (hasContentDescription(name) or hasText(name)), useUnmergedTree = false))
        calm()
    }

    protected val songs = List(9) { i ->
        Song("content://media/external/audio/media/${i + 1}", listOf("Slow Tide", "A Very Long Name That Never Fits Beside The Buttons", "Lanterns")[i % 3] + " ${i + 1}",
            listOf(Name(listOf("Mara Lind", "The Night Ferry")[i % 2], null)), Name("Harbour", null), 200_000L + i * 1000)
    }

    /** A song that is on, without a sound. */
    protected fun music() {
        app.welcomeDone()
        calm()
        until("suggestions") { app.home.popular.isNotEmpty() || System.getProperty("site") == null }
        // With covers from the made-up service, if it is there.
        val covers = app.home.popular.map { it.image }.ifEmpty { listOf(null) }
        val kept = app.getSharedPreferences("kelpline", android.content.Context.MODE_PRIVATE)
        val queue = JSONArray(songs.mapIndexed { i, song -> covers[i % covers.size].let { song.copy(image = it, small = it) }.json() })
        kept.edit().putString("playing", JSONObject().put("queue", queue).put("at", 1).put("from", "Harbour").toString()).putLong("playing_ms", 83_000).commit()
        app.player.begin(kept)
        calm(20)
    }

    protected val places = listOf(Place.Home, Place.Search, Place.Library, Place.Look, Place.Liked, Place.Files, Place.Account, Place.Devices, Place.Sound, Place.Paste, Place.Downloads, Place.Door, Place.Free) +
        Part.entries.map { Place.Options(it) }

    protected fun show(place: Place) {
        app.menu = null
        app.endVisit()
        if (place in listOf(Place.Home, Place.Search, Place.Library, Place.Look)) app.goMain(place) else { app.goMain(Place.Look); app.go(place) }
        calm()
    }
}
