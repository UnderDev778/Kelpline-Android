package kelpline

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.RenderProcessGoneDetail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Spotify's own web player, on a page that nobody sees. With Premium and a connected account
 * it plays inside Kelpline, and Spotify's app isn't needed.
 */
class Voice(private val context: Context, private val scope: CoroutineScope, private val tell: (Said) -> Unit) {
    sealed interface Said {
        class State(val song: Song, val playing: Boolean, val ms: Long, val length: Long, val over: Boolean) : Said
        /** The music goes on elsewhere, or nowhere. */
        data object Away : Said
        class Problem(val why: String) : Said
        /** The account isn't Premium, which Spotify wants for playing in other apps. */
        data object Free : Said
    }

    private val main = Handler(Looper.getMainLooper())
    private var page: WebView? = null
    private var ready = CompletableDeferred<String?>()
    /** One start after the other, so that the last one that was asked for is the last to arrive. */
    private val turn = Mutex()
    /** Spotify's ID for this phone while its player is connected. */
    var device: String? = null
        private set

    /** Loads the player if it isn't there yet, and waits until Spotify knows it. */
    suspend fun begin(): String? {
        if (page == null) load()
        val there = device ?: withTimeoutOrNull(20_000) { ready.await() }
        // A page that couldn't load doesn't come right by itself, so the next press loads it anew.
        if (there == null) end()
        return there
    }

    suspend fun play(songs: List<Song>, ms: Long = 0) {
        val device = begin() ?: throw Core.Problem("Spotify's player doesn't answer. Check your internet connection.")
        // Browsers only let a page play after a press, which was in Kelpline here.
        run("player.activateElement()")
        turn.withLock { Core.call("start", "device" to device, "uris" to songs.map { it.uri }, "from" to ms) }
        if (StandIn.player != null) run("player.put(${JSONArray(songs.map { it.json() })}, $ms)")
    }

    fun pause() = run("player.pause()")
    fun resume() = run("player.resume()")
    fun seek(ms: Long) = run("player.seek($ms)")
    fun volume(part: Float) = run("player.setVolume($part)")

    fun end() {
        page?.destroy()
        page = null
        device = null
        ready.complete(null)
        ready = CompletableDeferred()
    }

    private fun run(script: String) {
        page?.evaluateJavascript(script, null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun load() {
        page = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            // It also has to go on while Kelpline isn't in sight.
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            addJavascriptInterface(Ear(), "kelpline")
            webChromeClient = object : WebChromeClient() {
                // The music is protected, and playing that is the only thing allowed here.
                override fun onPermissionRequest(request: PermissionRequest) {
                    val music = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                    if (music in request.resources && isSpotify(request.origin.host)) request.grant(arrayOf(music)) else request.deny()
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !isSpotify(request.url.host)
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    end()
                    tell(Said.Away)
                    return true
                }
            }
            val player = StandIn.player?.let { "<script>$it</script>" } ?: "<script src=\"https://sdk.scdn.co/spotify-player.js\" onerror=\"say('offline')\"></script>"
            loadDataWithBaseURL(HOME, PAGE + player, "text/html", "utf-8", null)
        }
    }

    private fun isSpotify(host: String?) =
        host == "kelpline.invalid" || listOf("spotify.com", "scdn.co", "spotifycdn.com").any { host == it || host?.endsWith(".$it") == true }

    /** What the page says. It comes on a thread of its own. */
    private inner class Ear {
        @JavascriptInterface
        fun say(kind: String, what: String) {
            main.post { hear(kind, what) }
        }
    }

    private fun hear(kind: String, what: String) {
        when (kind) {
            "token" -> scope.launch {
                runCatching { Core.call("token") as String }
                    .onSuccess { run("give(${JSONObject.quote(it)})") }
                    .onFailure {
                        tell(Said.Problem(it.message.orEmpty()))
                        ready.complete(null)
                    }
            }
            "ready" -> {
                device = what
                ready.complete(what)
            }
            "gone" -> {
                device = null
                ready = CompletableDeferred()
            }
            "state" -> if (what == "null") tell(Said.Away) else tell(stateOf(JSONObject(what)))
            // Whoever waits for it hears that it doesn't answer.
            "offline" -> ready.complete(null)
            "account" -> tell(Said.Free)
            "blocked" -> tell(Said.Problem("Android held the music back. Press play once more."))
            else -> {
                android.util.Log.w("Kelpline", "player: $kind $what")
                tell(Said.Problem("Spotify's player had a problem: $what"))
            }
        }
    }

    private fun stateOf(o: JSONObject): Said {
        val window = o.getJSONObject("track_window")
        val now = window.optJSONObject("current_track") ?: return Said.Away
        val album = now.optJSONObject("album")
        val images = album?.optJSONArray("images").things().sortedBy { it.optInt("width") }
        val song = Song(
            // Spotify may play another copy of the song that was asked for.
            uri = now.optJSONObject("linked_from")?.word("uri") ?: now.getString("uri"),
            name = now.getString("name"),
            artists = now.optJSONArray("artists").things().map { Name(it.optString("name"), it.word("uri")) },
            album = album?.let { Name(it.optString("name"), it.word("uri")) },
            ms = now.optLong("duration_ms"), image = images.lastOrNull()?.word("url"), small = images.firstOrNull()?.word("url"),
        )
        val before = window.optJSONArray("previous_tracks").things().lastOrNull()?.word("uri")
        val paused = o.optBoolean("paused")
        val ms = o.optLong("position")
        // At the end of all songs it goes back to the start of the last one.
        val over = paused && ms == 0L && before == now.optString("uri")
        return Said.State(song, !paused, ms, o.optLong("duration"), over)
    }

    private companion object {
        /** A name that can't be on the internet. Players for protected music need a secure one. */
        const val HOME = "https://kelpline.invalid/"
        val PAGE = """
            <!doctype html><meta charset=utf-8><title>Kelpline</title>
            <script>
            let waiting, player;
            const say = (kind, what) => kelpline.say(kind, String(what ?? ''));
            const give = token => { waiting?.(token); waiting = null; };
            onerror = message => say('page', message);
            window.onSpotifyWebPlaybackSDKReady = () => {
              player = new Spotify.Player({
                name: 'Kelpline', volume: 1, enableMediaSession: false,
                getOAuthToken: go => { waiting = go; say('token'); },
              });
              player.addListener('ready', e => say('ready', e.device_id));
              player.addListener('not_ready', () => say('gone'));
              player.addListener('player_state_changed', s => say('state', JSON.stringify(s)));
              player.addListener('autoplay_failed', () => say('blocked'));
              player.addListener('initialization_error', e => say('start', e.message));
              player.addListener('authentication_error', e => say('sign-in', e.message));
              player.addListener('account_error', e => say('account', e.message));
              player.addListener('playback_error', e => say('song', e.message));
              player.connect();
            };
            </script>
        """.trimIndent()
    }
}
