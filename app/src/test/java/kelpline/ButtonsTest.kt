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

/** Presses everything that can be pressed, on every page. */
class ButtonsTest : Opened() {
    @Test fun everyButtonCanBePressed() {
        music()
        val log = StringBuilder()
        for (place in places) {
            show(place)
            val names = compose.onAllNodes(pressed).fetchSemanticsNodes().map(::nameOf)
            for ((i, name) in names.withIndex()) {
                show(place)
                val now = compose.onAllNodes(pressed).fetchSemanticsNodes()
                if (i >= now.size) continue
                try {
                    press(compose.onAllNodes(pressed)[i])
                    calm(4)
                    app.said?.let { log.append("$place | $name -> $it\n") }
                    app.said = null
                    if (app.player.song == null) music()
                } catch (e: Throwable) {
                    throw AssertionError("$place, “$name”", e)
                }
            }
        }
        println("SAID\n$log")
    }
}
