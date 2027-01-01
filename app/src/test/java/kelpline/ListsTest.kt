package kelpline

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Long lists, the places for a song, and what happens without internet. */
class ListsTest : Opened() {
    private fun listOf300(): Tile {
        val tile = tileOf(Core.now("create", "name" to "Long one") as org.json.JSONObject)
        val many = List(300) { songs[0].copy(uri = "content://media/external/audio/media/${1000 + it}", name = "Number ${it + 1}") }
        many.forEach { Core.now("add", "uri" to tile.uri, "song" to it.json()) }
        app.refresh()
        return tile
    }

    private fun sees(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun aLongListHasAHandleThatGoesAnywhere() {
        music()
        show(Place.Playlist(listOf300()))
        until("the list") { sees("Number 1") }
        calm(8)
        picture("grip")
        val grip = compose.onNodeWithTag("grip", useUnmergedTree = true)
        grip.performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        calm(8)
        assertTrue("the last song", sees("Number 300"))
        grip.performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        calm(8)
        assertTrue("the first song", sees("Number 1"))

        // The same with a finger on it.
        val root = compose.onRoot()
        val (wide, tall) = root.fetchSemanticsNode().size.let { it.width.toFloat() to it.height.toFloat() }
        root.performTouchInput { down(Offset(wide - 12, tall * 0.07f)) }
        calm(2)
        root.performTouchInput { moveTo(Offset(wide - 40, tall * 0.4f)) }
        calm(6)
        picture("grip-held")
        assertTrue("it says where that is", sees("of 300"))
        val part = grip.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertTrue("$part", part.current in 0.2f..0.8f)
        root.performTouchInput { up() }
        calm(8)
        assertFalse(sees("of 300"))
        assertFalse("Number 1 is far above", compose.onAllNodesWithText("Number 1").fetchSemanticsNodes().isNotEmpty())
        // Beside the handle the list is moved as always.
        root.performTouchInput { down(Offset(wide / 2, tall * 0.6f)); moveTo(Offset(wide / 2, tall * 0.5f)); moveTo(Offset(wide / 2, tall * 0.3f)); up() }
        calm(6)
        assertEquals(1, app.player.at)
    }

    @Test fun aShortListHasNone() {
        music()
        show(Place.Liked)
        calm(6)
        assertTrue(compose.onAllNodesWithText("Liked songs").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasTestTag("grip"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun thePlusShowsEveryPlaceForASong() {
        music()
        val tile = tileOf(Core.now("create", "name" to "For the road") as org.json.JSONObject)
        app.refresh()
        until("the playlist") { app.playlists.any { it.uri == tile.uri } }
        show(Place.Home)
        press("Add it to Liked songs or a playlist")
        calm(8)
        assertNotNull(app.keeping)
        picture("plus")
        press("Liked songs")
        until("it is liked") { app.loved }
        press("For the road")
        until("it is in there") { tile.uri in app.holding }
        calm(4)
        picture("plus-on")
        press("For the road")
        until("it is out again") { app.holding.isEmpty() }
        // A new one is made right here.
        press("New playlist")
        calm(4)
        assertTrue(sees("Create"))
        // It can be typed into at once.
        compose.onNode(hasTestTag("name") and isFocused()).performTextInput("Late night")
        press("Create")
        until("the new one has it") { app.playlists.any { it.name == "Late night" && it.uri in app.holding } }
        app.keeping = null
        calm(8)
        // It says that the song is kept, also on its page.
        press("Open the song")
        calm(12)
        picture("plus-now")
        press(compose.onAllNodes(pressed and hasContentDescription("Kept. Change where")).onLast())
        calm(8)
        picture("plus-now-open")
        press("Liked songs")
        until("it isn't liked any more") { !app.loved }
        app.keeping = null
    }

    @Test fun theSameSongIsFoundOnThePhone() {
        val file = Song("content://media/external/audio/media/77", "Slow Tide (Remastered)", listOf(Name("Mara Lind", null)), ms = 201_000)
        val unknown = Song("content://media/external/audio/media/78", "Lanterns", listOf(Name("Unknown artist", null)), ms = 180_000)
        app.know(listOf(file, unknown))
        fun there(name: String, by: String, ms: Long) = app.here(Song("spotify:track:1", name, listOf(Name(by, "spotify:artist:1")), ms = ms))?.uri
        assertEquals(file.uri, there("Slow Tide", "Mara Lind", 200_000))
        assertEquals(file.uri, there("Slow Tide - Single Version", "MARA LIND", 205_000))
        assertNull("somebody else's", there("Slow Tide", "The Night Ferry", 200_000))
        assertNull("the long one", there("Slow Tide", "Mara Lind", 340_000))
        assertEquals(unknown.uri, there("Lanterns", "Anybody", 180_500))
        assertNull("a guess", there("Lanterns", "Anybody", 190_000))
        app.know(emptyList())
        assertNull(there("Slow Tide", "Mara Lind", 200_000))
    }

    @Test fun withoutInternetThePhonesOwnSongsPlay() {
        music()
        val far = List(6) { Song("spotify:track:$it", "Far $it", listOf(Name("Mara Lind", "spotify:artist:1")), ms = 200_000) }
        val own = listOf(1, 4).map { Song("content://media/external/audio/media/${50 + it}", "Far $it", listOf(Name("Mara Lind", null)), ms = 201_000) }
        app.internet(false)
        // It looks for files again by itself, and this made-up phone has none.
        calm(12)
        app.know(own)
        assertTrue(app.offline)
        show(Place.Home)
        calm(10)
        assertTrue(sees("You're offline"))
        picture("offline-home")
        // Only what is here can be chosen, and the rest is passed over.
        assertEquals(listOf(false, true, false, false, true, false), far.map(app.player::canPlay))
        app.player.play(far, 0, "A list")
        assertEquals(own.map { it.uri }, app.player.queue.map { it.uri })
        assertEquals("Far 1", app.player.queue[0].name)
        // One that is missing in between is left out.
        app.player.enqueue(far[5])
        app.player.next()
        assertEquals(own[1].uri, app.player.song!!.uri)
        app.player.enqueue(far[5])
        // Nothing is left that could play, and it says so with a way out.
        app.player.next()
        assertTrue("${app.said}", app.said!!.contains("“Far 5” isn't on this phone"))
        assertEquals("Play what is", app.deed!!.name)
        assertFalse(app.player.playing)
        app.deed!!.run()
        assertEquals(own.map { it.uri }, app.player.queue.map { it.uri })
        assertEquals("On this phone", app.player.from)
        // With internet again they come from Spotify, as far as an account is there.
        app.internet(true)
        assertFalse(app.offline)
        assertTrue(app.player.canPlay(far[0]))
    }
}
