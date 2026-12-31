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
import kotlinx.coroutines.runBlocking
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

/** Looks at every page, and at what is under the pages. */
class ScreensTest : Opened() {
    @Test fun everyPageCanBeSeen() {
        picture("welcome")
        music()
        until("suggestions") { app.home.popular.isNotEmpty() || System.getProperty("site") == null }
        for (place in places) {
            show(place)
            calm(12)
            picture("page-${place.toString().replace(Regex("[^A-Za-z]"), "")}")
        }
    }

    @Test fun theSongCanBeSeenEverywhere() {
        music()
        show(Place.Home)
        for (where in listOf("floating", "top", "docked")) {
            app.wear { put("player", where) }
            calm(20)
            picture("bar-$where")
        }
        press("Open the song")
        calm(12)
        picture("now")
        press("Up next")
        calm(6)
        picture("now-next")
        press("Lyrics")
        calm(6)
        picture("now-lyrics")
        press("Lyrics")
        for (skin in listOf("turntable", "outrun", "paper", "terminal", "mixtape")) {
            runBlocking { app.showLooks(); until("looks") { app.looks.isNotEmpty() } }
            app.wearWhole(app.looks.first { it.first == skin }.second.look)
            calm(20)
            picture("now-$skin")
        }
        press("Close the song")
        calm(12)
        picture("home-mixtape")
    }

    @Test fun theOwnFilesAreFoundByAnyOfTheirWords() {
        val files = songs + songs[0].copy(uri = "content://x", name = "Señorita", artists = listOf(Name("Björk", null)))
        assertEquals(listOf("Señorita"), fitting(files, "bjork senor").map { it.name })
        assertEquals(3, fitting(files, "TIDE harbour").size)
        assertEquals(0, fitting(files, "  ").size)
    }

    @Test fun theQueueCanBeMovedAndGoesOn() {
        music()
        assertEquals("Slow Tide", app.player.queue[0].name.dropLast(2))
        val names = { app.player.queue.map { it.uri.substringAfterLast('/').toInt() } }
        app.player.move(3, 5)
        assertEquals(listOf(1, 2, 3, 5, 6, 4, 7, 8, 9), names())
        // What has played already stays where it is.
        app.player.move(4, 1)
        app.player.move(0, 4)
        assertEquals(listOf(1, 2, 3, 5, 6, 4, 7, 8, 9), names())
        app.player.takeOut(2)
        assertEquals(listOf(1, 2, 5, 6, 4, 7, 8, 9), names())
        val back = app.deed!!
        back.run()
        assertEquals(listOf(1, 2, 3, 5, 6, 4, 7, 8, 9), names())
        app.player.takeOut(8)
        val late = app.deed!!
        app.player.keep()
        val kept = app.getSharedPreferences("kelpline", Application.MODE_PRIVATE)
        val next = Player(app, app.scope)
        next.begin(kept)
        assertEquals(names(), next.queue.map { it.uri.substringAfterLast('/').toInt() })
        assertEquals(app.player.song, next.song)
        assertTrue("${next.position()}", next.position() in 83_000..99_000 && !next.playing)
        // Another list plays by now, so what was taken out of the old one stays out.
        app.player.play(songs.take(2), 0, "Other")
        late.run()
        assertEquals(2, app.player.queue.size)
    }

    @Test fun aSwipeOnTheBarGoesOn() {
        music()
        show(Place.Home)
        val before = app.player.at
        compose.onNode(hasContentDescription("Open the song")).performTouchInput { swipeLeft() }
        calm(12)
        assertTrue("${app.player.at}", app.player.at > before)
    }

    @Test fun loudnessIsReadFromTheTagsOfAFile() {
        fun level(vararg told: Pair<String?, String?>) = MusicService.levelOf(told.toList())
        assertEquals(1f, level("TITLE" to "x"), 0f)
        assertEquals(0.5f, level("REPLAYGAIN_TRACK_GAIN" to "-6.02 dB"), 0.001f)
        assertEquals(0.5f, level("R128_TRACK_GAIN" to "-2822"), 0.002f)
        // Songs are never made louder, as that could distort them.
        assertEquals(1f, level("replaygain_track_gain" to "+4.5 dB"), 0f)
        assertEquals(1f, level("replaygain_track_gain" to "nothing"), 0f)
    }

    @Test fun whatIsSetGoesIntoAFileAndBack() {
        app.welcomeDone()
        app.wear { put("skin", "neon") }
        until("the look") { app.colours?.look?.optString("skin") == "neon" }
        app.saveLook("Mine")
        app.sound.choose(List(10) { it - 5 })
        app.neverPlay("spotify:track:x", "Bad one")
        app.time(300)
        val all = JSONObject(app.taken().toString())
        app.wear { put("skin", "kelp") }
        app.forgetLook("Mine")
        app.sound.choose(List(10) { 0 })
        app.neverPlay("spotify:track:x", null)
        app.time(0)
        app.take(all)
        assertEquals("neon", app.look.getString("skin"))
        assertEquals(listOf("Mine"), app.savedLooks.map { it.first })
        assertEquals(List(10) { it - 5 }, app.sound.bands)
        assertEquals(mapOf("spotify:track:x" to "Bad one"), app.never)
        assertEquals(300, app.wordsEarly)
    }
}
