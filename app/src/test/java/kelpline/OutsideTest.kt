package kelpline

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What reaches out of the app: new versions, the widget, and the other shapes of a screen. */
class OutsideTest : Opened() {
    private val site: String? get() = System.getProperty("site")

    @Test fun aNewVersionIsOfferedAndGivenToAndroid() {
        assumeTrue("needs the made-up GitHub", site != null)
        app.welcomeDone()
        val updates = app.updates
        updates.look()
        until("a new version") { updates.new != null }
        assertEquals("9.1.0", updates.new!!.number)
        show(Place.Home)
        calm(12)
        picture("update-home")
        updates.later()
        calm()
        assertEquals(updates.new!!.number, updates.later)
        show(Place.Options(Part.About))
        calm(12)
        picture("update-about")

        // Android first has to allow it, and that is where the user is led.
        updates.get()
        until("the download", 1500) { updates.step == Updates.Step.Idle }
        assertNull(updates.problem)
        var asked: Intent? = shadowOf(app).nextStartedActivity
        while (asked != null && asked.action != Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) asked = shadowOf(app).nextStartedActivity
        assertEquals("package:${app.packageName}", asked?.dataString)

        // Whoever comes back without allowing it is told what is missing.
        updates.seen()
        assertTrue(updates.problem!!.contains("switch that on"))
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        updates.get()
        until("Android has it, or knows why not", 1500) { updates.step != Updates.Step.Coming }
        // Android's check of the file can't run on a PC. Whatever goes wrong, the button comes back.
        until("the end", 1500) { updates.step == Updates.Step.Idle }
        assertTrue("${updates.problem}", updates.problem!!.startsWith("Android couldn't take the new version") || updates.problem!!.contains("damaged"))
    }

    @Test fun appsAreToldApartByTheirKeys() {
        @Suppress("DEPRECATION")
        fun keys(vararg all: String) = app.updates.keysOf(PackageInfo().apply { signatures = all.map { Signature(it.toByteArray()) }.toTypedArray() })
        assertEquals(keys("one"), keys("one"))
        assertTrue(keys("one").none { it in keys("two") })
        assertEquals(setOf(64), keys("one", "two").map { it.length }.toSet())
        assertTrue(app.updates.keysOf(PackageInfo()).isEmpty())
    }

    @Test fun whatAndroidSaysAboutAnUpdateIsSaidInWords() {
        fun said(status: Int): String? {
            app.updates.hear(Intent().putExtra(PackageInstaller.EXTRA_STATUS, status))
            return app.updates.problem
        }
        assertTrue(said(PackageInstaller.STATUS_FAILURE_CONFLICT)!!.contains("another key"))
        assertTrue(said(PackageInstaller.STATUS_FAILURE_STORAGE)!!.contains("no room"))
        assertNull(said(PackageInstaller.STATUS_FAILURE_ABORTED))
        val ask = Intent("kelpline.ask")
        // Nobody looks, so it waits until somebody does.
        app.seen = false
        app.updates.hear(Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(Intent.EXTRA_INTENT, ask))
        assertNull(shadowOf(app).nextStartedActivity)
        app.seen = true
        app.updates.seen()
        assertEquals("kelpline.ask", shadowOf(app).nextStartedActivity.action)
    }

    @Test fun aFileWithEverythingComesBackAndADamagedOneHarmsNothing() {
        fun bring(text: String): String? {
            val file = Uri.parse("content://check/${text.hashCode()}")
            shadowOf(app.contentResolver).registerInputStream(file, text.byteInputStream())
            var said: String? = null
            app.scope.launch { said = runCatching { Backup.bring(file) }.fold({ it }, { if (it is Core.Problem) "Problem: ${it.message}" else "$it" }) }
            until("the file is read") { said != null }
            return said
        }
        app.welcomeDone()
        val song = """{"uri":"spotify:track:7","name":"Seven","artists":[],"playable":true}"""
        val said = bring("""{"kelpline":1,"words_early":-200,"library":{"liked":[$song],"lists":[],"heard":[]}}""")
        assertEquals("Your settings are back, with one liked song and 0 playlists.", said)
        assertEquals(-200, app.wordsEarly)
        assertTrue(bring("""{"kelpline":1,"looks":[1]}""")!!.startsWith("Problem: A part"))
        assertTrue(bring("""{"kelpline":1,"sound":{"kept":[{}]}}""")!!.startsWith("Problem: A part"))
        for (wrong in listOf("", "{}", "[1]", "no")) assertTrue(bring(wrong)!!.startsWith("Problem: This isn't"))
    }

    @Test fun androidOnlyGetsCoversThatItCanOpen() {
        val file = songs[0].copy(image = "content://media/external/audio/albums/7")
        assertNull(itemOf(file).mediaMetadata.artworkUri)
        assertEquals(file.name, itemOf(file).mediaMetadata.title)
        assertEquals("https://i.scdn.co/image/x", itemOf(file.copy(image = "https://i.scdn.co/image/x")).mediaMetadata.artworkUri.toString())
    }

    @Test fun theWidgetShowsTheSongThatIsOn() {
        val manager = shadowOf(AppWidgetManager.getInstance(app))
        val id = manager.createWidget(Widget::class.java, R.layout.widget)
        Widget.show(app)
        // The made-up home screen gives it no size, so the small one may be shown. Both are there.
        fun words(name: Int): String? {
            val shown = Widget::class.java.getDeclaredField("Companion").get(null)
            val make = shown.javaClass.getDeclaredMethod("fill", App::class.java, RemoteViews::class.java, Boolean::class.java, Song::class.java, Bitmap::class.java).apply { isAccessible = true }
            val views = RemoteViews(app.packageName, R.layout.widget)
            make.invoke(shown, app, views, true, app.player.song, null)
            return views.apply(app, FrameLayout(app)).findViewById<TextView>(name)?.text?.toString()
        }
        assertTrue(manager.getViewFor(id) != null)
        assertEquals("Kelpline", words(R.id.title))
        music()
        until("the widget") { words(R.id.title) == app.player.song!!.name }
        assertEquals("The Night Ferry", words(R.id.artist))
        assertFalse(app.player.playing)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun aSmallPhone() = shapes("small")

    @Test @Config(qualifiers = "w891dp-h411dp-land-xxhdpi") fun aPhoneOnItsSide() = shapes("side")

    @Test @Config(qualifiers = "w800dp-h1280dp-xhdpi") fun aTablet() = shapes("tablet")

    private fun shapes(name: String) {
        music()
        show(Place.Home)
        calm(12)
        picture("$name-home")
        show(Place.Look)
        picture("$name-settings")
        press("Open the song")
        calm(12)
        picture("$name-now")
    }
}
