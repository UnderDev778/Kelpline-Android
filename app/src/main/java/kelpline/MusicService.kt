package kelpline

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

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
            running?.engine?.volume = if (App.it.checking) 0f else part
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
        if (App.it.checking) engine.volume = 0f
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        files = Files(engine)
        session = MediaSession.Builder(this, files).setSessionActivity(open).setCallback(Addresses).build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.icon_one) })
        running = this
        show(App.it.player.throughSpotify)
    }

    /** Addresses don't travel with the songs, so they are put back from their names. */
    private object Addresses : MediaSession.Callback {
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

fun itemOf(song: Song): MediaItem = MediaItem.Builder().setMediaId(song.uri).setMediaMetadata(
    MediaMetadata.Builder().setTitle(song.name).setArtist(song.by).setAlbumTitle(song.album?.name)
        .setArtworkUri(song.image?.let(Uri::parse)).setIsPlayable(true).setIsBrowsable(false).build()
).build()
