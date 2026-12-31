package kelpline

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The home screen widget: cover, title, artist and three buttons, in a wide size and a small one. */
class Widget : AppWidgetProvider() {
    companion object {
        private const val TOGGLE = "kelpline.widget.TOGGLE"
        private const val NEXT = "kelpline.widget.NEXT"
        private const val PREVIOUS = "kelpline.widget.PREVIOUS"

        /** Every button has its own request code, or Android would give all presses the same intent. */
        private const val OPEN_CODE = 0
        private const val TOGGLE_CODE = 1
        private const val NEXT_CODE = 2
        private const val PREVIOUS_CODE = 3

        /** From this width in dp on, the wide layout is shown. */
        private const val WIDE_DP = 220
        private val WIDE_SIZE = SizeF(WIDE_DP.toFloat(), 40f)
        private val SMALL_SIZE = SizeF(100f, 40f)

        /** RemoteViews only carry small bitmaps, and a cover this size still looks sharp on a phone. */
        private const val COVER_SIDE = 256

        /** The song and picture that were loaded last, so that a redraw does not lose the cover. */
        private var shownUri: String? = null
        private var shownCover: Bitmap? = null

        /** Pushes the song, the playing state and the colours to every widget, and does nothing without one. */
        fun show(app: App) {
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, Widget::class.java))
            if (ids.isEmpty()) return
            // The text and buttons go first, so that they are never held back by a slow cover.
            push(app, manager, ids)
            val song = app.player.song ?: return
            val address = song.image ?: return
            if (shownUri == song.uri && shownCover != null) return
            app.scope.launch {
                // Covers.load already works off the main thread; the cutting of the bitmap is done here.
                val picture = Covers.load(address, Covers.MIDDLE)
                    ?.let { cover -> withContext(Dispatchers.IO) { rounded(cover.asAndroidBitmap()) } }
                // The song may have changed while the picture loaded, and then the late cover is dropped.
                if (picture == null || app.player.song?.uri != song.uri) return@launch
                shownUri = song.uri
                shownCover = picture
                pushAll(app)
            }
        }

        private fun pushAll(app: App) {
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, Widget::class.java))
            if (ids.isNotEmpty()) push(app, manager, ids)
        }

        private fun push(app: App, manager: AppWidgetManager, ids: IntArray) {
            val song = app.player.song
            val cover = if (song != null && song.uri == shownUri) shownCover else null
            ids.forEach { id -> manager.updateAppWidget(id, views(app, song, cover, manager.getAppWidgetOptions(id))) }
        }

        /** Android 12 and later pick the layout by the size of the widget, older ones by its width from the options. */
        private fun views(app: App, song: Song?, cover: Bitmap?, options: Bundle): RemoteViews {
            val wide = RemoteViews(app.packageName, R.layout.widget).also { fill(app, it, true, song, cover) }
            val small = RemoteViews(app.packageName, R.layout.widget_small).also { fill(app, it, false, song, cover) }
            if (Build.VERSION.SDK_INT >= 31) return RemoteViews(mapOf(WIDE_SIZE to wide, SMALL_SIZE to small))
            return if (options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) >= WIDE_DP) wide else small
        }

        /** Writes one size; the small size has no text and no previous or next button, so those are only set in the wide one. */
        private fun fill(app: App, views: RemoteViews, wide: Boolean, song: Song?, cover: Bitmap?) {
            val colours = app.paint.to
            fun colour(name: String) = colours[Colours.NAMES.indexOf(name)].toArgb()
            val accent = colour("accent")
            val gone = if (song == null) View.GONE else View.VISIBLE

            views.setInt(R.id.back, "setColorFilter", colour("ground"))
            if (cover != null) views.setImageViewBitmap(R.id.cover, cover) else views.setImageViewResource(R.id.cover, R.drawable.icon_one)
            views.setInt(R.id.cover, "setColorFilter", if (cover != null) 0 else accent)
            views.setContentDescription(R.id.cover, if (song == null) "Kelpline" else "Cover of ${song.name}")
            // The whole widget opens the app, except the buttons which have their own intents.
            views.setOnClickPendingIntent(android.R.id.background, openApp(app))

            val playing = app.player.playing
            views.setImageViewResource(R.id.toggle, if (playing) R.drawable.widget_pause else R.drawable.widget_play)
            views.setContentDescription(R.id.toggle, if (playing) "Pause" else "Play")
            views.setInt(R.id.toggle, "setColorFilter", accent)
            views.setViewVisibility(R.id.toggle, gone)
            views.setOnClickPendingIntent(R.id.toggle, broadcast(app, TOGGLE, TOGGLE_CODE))

            if (wide) {
                views.setTextViewText(R.id.title, song?.name ?: "Kelpline")
                views.setTextViewText(R.id.artist, song?.by ?: "Press to choose a song")
                views.setTextColor(R.id.title, colour("text"))
                views.setTextColor(R.id.artist, colour("muted"))
                views.setInt(R.id.previous, "setColorFilter", accent)
                views.setInt(R.id.next, "setColorFilter", accent)
                views.setViewVisibility(R.id.previous, gone)
                views.setViewVisibility(R.id.next, gone)
                views.setOnClickPendingIntent(R.id.previous, broadcast(app, PREVIOUS, PREVIOUS_CODE))
                views.setOnClickPendingIntent(R.id.next, broadcast(app, NEXT, NEXT_CODE))
            }
        }

        /** Crops the picture to a square of at most 256 pixels with rounded corners, drawn into the bitmap itself. */
        private fun rounded(shown: Bitmap): Bitmap {
            // A picture that lies with the graphics card can't be drawn into another one.
            val source = if (Build.VERSION.SDK_INT >= 26 && shown.config == Bitmap.Config.HARDWARE) shown.copy(Bitmap.Config.ARGB_8888, false) else shown
            val part = minOf(source.width, source.height)
            val from = Rect(
                (source.width - part) / 2, (source.height - part) / 2,
                (source.width + part) / 2, (source.height + part) / 2,
            )
            val side = minOf(COVER_SIDE, part)
            val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val radius = side / 8f
            val corners = Path().apply { addRoundRect(RectF(0f, 0f, side.toFloat(), side.toFloat()), radius, radius, Path.Direction.CW) }
            val canvas = Canvas(out)
            canvas.clipPath(corners)
            val flags = android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
            canvas.drawBitmap(source, from, Rect(0, 0, side, side), android.graphics.Paint(flags))
            return out
        }

        private fun openApp(app: App): PendingIntent = PendingIntent.getActivity(
            app, OPEN_CODE, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun broadcast(app: App, action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
            app, code, Intent(app, Buttons::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        show(context.applicationContext as App)
    }

    /** The size changes when the user resizes the widget, and the layout before Android 12 depends on it. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        push(context.applicationContext as App, manager, intArrayOf(appWidgetId))
    }

    /** What the buttons press. Android has to reach the widget itself, but no other app may reach these. */
    class Buttons : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                TOGGLE -> App.it.player.toggle()
                NEXT -> App.it.player.next()
                PREVIOUS -> App.it.player.previous()
            }
        }
    }
}
