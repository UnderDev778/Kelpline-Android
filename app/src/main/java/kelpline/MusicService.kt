package kelpline

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.content.IntentCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.pow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the music going while the app isn't in sight, and gives Android what it shows on the
 * lock screen. Files are played here, and Spotify's songs by its web player.
 */
@OptIn(UnstableApi::class)
class MusicService : MediaSessionService() {
    companion object {
        private var running: MusicService? = null

        /** Shows the web player's songs on the lock screen, or the files again. */
        fun show(web: Boolean) {
            val service = running ?: return
            val player = if (web) service.face else service.files
            if (service.session.player !== player) service.session.player = player
        }

        fun news() = running?.face?.news()

        /** How loud the files are, from 0 to 1. Checks are always silent. */
        fun volume(part: Float) {
            this.part = part
            loud()
        }

        private var part = 1f
        /** How much the song that plays is turned down to be as loud as the others. */
        private var level = 1f

        private fun loud() {
            running?.engine?.volume = if (App.it.checking) 0f else part * if (App.it.even) level else 1f
        }

        /** Whether they are as loud as each other was changed. */
        fun even() = loud()

        /**
         * Reads from a file's own tags how loud it is. Most programs that rip or sell music
         * write that. Songs are only turned down, as turning them up could distort them.
         */
        fun levelOf(told: List<Pair<String?, String?>>): Float {
            fun number(name: String) = told.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
                ?.let { Regex("""[-+]?\d+(\.\d+)?""").find(it)?.value?.toFloatOrNull() }
            // Opus files count from a level that is 5 decibels lower, in parts of 256.
            val gain = number("replaygain_track_gain") ?: number("r128_track_gain")?.let { it / 256 + 5 } ?: return 1f
            return 10f.pow(gain / 20).coerceIn(0.1f, 1f)
        }

        private fun toldBy(tracks: Tracks): List<Pair<String?, String?>> = tracks.groups.flatMap { group ->
            (0 until group.length).flatMap { i ->
                val all = group.getTrackFormat(i).metadata
                List(all?.length() ?: 0) { j ->
                    when (val one = all!![j]) {
                        is TextInformationFrame -> one.description to one.values.firstOrNull()
                        is VorbisComment -> one.key to one.value
                        is InternalFrame -> one.description to one.text
                        else -> null to null
                    }
                }
            }
        }

        /** Which sound of the phone the files make. */
        val filesSound get() = running?.engine?.audioSessionId
    }

    private lateinit var engine: ExoPlayer
    private lateinit var files: Player
    private lateinit var session: MediaSession
    private val face = Face()

    override fun onCreate() {
        super.onCreate()
        val sound = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        engine = ExoPlayer.Builder(this).setAudioAttributes(sound, true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_LOCAL).build()
        engine.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                level = levelOf(toldBy(tracks))
                loud()
            }
        })
        loud()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        files = Files(engine)
        session = MediaSession.Builder(this, files).setSessionActivity(open).setCallback(Requests()).build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.icon_one) })
        running = this
        show(App.it.player.throughSpotify)
    }

    /** What Android and other apps ask of the music. */
    private class Requests : MediaSession.Callback {
        private var presses = 0
        private var wait: Job? = null

        /** One press of a headset's button plays or stops, two go on, and three go back. */
        override fun onMediaButtonEvent(session: MediaSession, who: MediaSession.ControllerInfo, intent: Intent): Boolean {
            // The buttons of Kelpline's own notification come this way as well, and mean what they say.
            if (intent.data != null) return false
            val key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
            val plays = App.it.player.playing
            // Cars have a button for each. The player behind the session may not have the song yet.
            if (key.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY || key.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                if (key.action == KeyEvent.ACTION_DOWN && plays == (key.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE)) App.it.player.toggle()
                return true
            }
            if (key.keyCode != KeyEvent.KEYCODE_HEADSETHOOK && key.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return false
            if (key.action != KeyEvent.ACTION_DOWN || key.repeatCount > 0) return true
            presses++
            wait?.cancel()
            wait = App.it.scope.launch {
                if (presses < 3) delay(BETWEEN)
                val all = presses
                presses = 0
                when (all) {
                    1 -> App.it.player.toggle()
                    2 -> App.it.player.next()
                    else -> App.it.player.previous()
                }
            }
            return true
        }

        /** Addresses don't travel with the songs, so they are put back from their names. */
        override fun onAddMediaItems(
            session: MediaSession, who: MediaSession.ControllerInfo, items: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            // Other apps can reach this service as well, and only get to play what Kelpline would.
            items.filter { it.mediaId.startsWith("content:") || it.mediaId.startsWith("https://archive.org/download/") }
                .map { it.buildUpon().setUri(Uri.parse(it.mediaId)).build() }.toMutableList()
        )
    }

    /** The player of files. Android's buttons for other songs press Kelpline's own, which fade. */
    private class Files(engine: ExoPlayer) : ForwardingPlayer(engine) {
        override fun seekToNext() = App.it.player.next()
        override fun seekToNextMediaItem() = App.it.player.next()
        override fun seekToPrevious() = App.it.player.previous()
        override fun seekToPreviousMediaItem() = App.it.player.previous()
    }

    override fun onGetSession(who: MediaSession.ControllerInfo) = session

    /** Swiping the app away ends it, unless music plays. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!App.it.player.playing) stopSelf()
    }

    override fun onDestroy() {
        running = null
        session.release()
        engine.release()
        super.onDestroy()
    }

    /** What Android sees of the web player. Its buttons press Kelpline's own. */
    private class Face : SimpleBasePlayer(Looper.getMainLooper()) {
        private val player get() = App.it.player

        fun news() = invalidateState()

        private fun item(song: Song, key: Int) = MediaItemData.Builder("$key ${song.uri}").setMediaItem(itemOf(song))
            .setMediaMetadata(itemOf(song).mediaMetadata).setDurationUs(if (song.ms > 0) song.ms * 1000 else C.TIME_UNSET)
            .setIsSeekable(true).build()

        override fun getState(): State {
            val can = Player.Commands.Builder().addAll(
                COMMAND_PLAY_PAUSE, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, COMMAND_GET_CURRENT_MEDIA_ITEM,
                COMMAND_GET_METADATA, COMMAND_GET_TIMELINE,
            ).build()
            val now = player.song ?: return State.Builder().setAvailableCommands(can).build()
            // The song before and the one after are enough for Android's buttons.
            val before = player.queue.getOrNull(player.at - 1)
            val after = player.queue.getOrNull(player.at + 1)
            val list = listOfNotNull(before?.let { item(it, 0) }, item(now.copy(ms = player.length), 1), after?.let { item(it, 2) })
            return State.Builder().setAvailableCommands(can).setPlaylist(list).setCurrentMediaItemIndex(if (before != null) 1 else 0)
                .setPlaybackState(STATE_READY).setPlayWhenReady(player.playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setContentPositionMs(player.position()).build()
        }

        override fun handleSetPlayWhenReady(play: Boolean): ListenableFuture<*> {
            if (play != player.playing) player.toggle()
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(index: Int, ms: Long, command: Int): ListenableFuture<*> {
            when (command) {
                COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> player.next()
                COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> player.previous()
                else -> player.seek(if (ms == C.TIME_UNSET) 0 else ms)
            }
            return Futures.immediateVoidFuture()
        }
    }
}

/** How long the next press of a headset's button may take, in milliseconds. */
private const val BETWEEN = 320L

/**
 * A song as Android's own player and lock screen know it. They get the cover from inside of a
 * file by themselves. The address of an album on this phone is none of their business: for one
 * without a cover the status bar of Android 11 ends with an error, again and again.
 */
fun itemOf(song: Song): MediaItem = MediaItem.Builder().setMediaId(song.uri).setMediaMetadata(
    MediaMetadata.Builder().setTitle(song.name).setArtist(song.by).setAlbumTitle(song.album?.name)
        .setArtworkUri(song.image?.takeIf { it.startsWith("http") }?.let(Uri::parse)).setIsPlayable(true).setIsBrowsable(false).build()
).build()
