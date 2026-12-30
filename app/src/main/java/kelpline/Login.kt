package kelpline

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject

private const val REDIRECT = "http://127.0.0.1:8000/callback"

/** The client ID in the address of the user's own entry. Nothing else is one. */
fun madeAt(address: String): String? =
    Regex("""^https://developer\.spotify\.com/dashboard/([0-9a-f]{32})(?:[/?#].*)?$""").find(address)?.groupValues?.get(1)

private fun isList(address: String) = address.substringBefore('?').substringBefore('#').trimEnd('/') == App.DASHBOARD

/**
 * One of Spotify's own pages. Kelpline fills in what it can and notices by itself when it is
 * done, so nothing has to be copied. Passwords are typed into Spotify's page and are never
 * seen by Kelpline. It never presses what makes someone agree to something.
 */
@Composable
fun VisitPage(visit: Visit) {
    val app = App.it
    val paint = LocalPaint.current
    val context = LocalContext.current
    val outside = { app.visitOutside { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }
    val (name, about) = when (visit) {
        Visit.Make -> "Log in with Spotify" to "Log in, and Spotify shows a form that Kelpline fills in. Read Spotify's terms, tick them and press Save. This is only needed once, and Spotify wants Premium for it. If you did it on your PC already, go back to the list and open that entry."
        is Visit.Agree -> "One last press" to "Press Agree on Spotify's page, and your music is here."
    }
    BackHandler { app.endVisit() }
    Column(
        Modifier.fillMaxSize().drawBehind { drawRect(paint.ground) }.pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding().navigationBarsPadding().imePadding().testTag("visit"),
    ) {
        Row(Modifier.padding(start = 8.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Icons.close, "Not now") { app.endVisit() }
            Words(name, Modifier.weight(1f).padding(start = 6.dp), 19, 700, 2)
            TextButton("Use my browser") { outside() }
        }
        Words(about, Modifier.padding(horizontal = 18.dp, vertical = 10.dp), 14, lines = 8, color = { paint.muted })
        Site(visit, Modifier.weight(1f).fillMaxWidth())
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Site(visit: Visit, modifier: Modifier) {
    val app = App.it
    AndroidView(
        modifier = modifier.testTag("site"),
        factory = { context ->
            WebView(context).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = Guide(app)
            }
        },
        update = { site ->
            val guide = site.webViewClient as Guide
            if (guide.visit != visit) {
                guide.visit = visit
                site.loadUrl(if (visit is Visit.Agree) visit.address else App.CREATE)
            }
        },
        onRelease = { it.destroy() },
    )
}

/** Goes along on Spotify's pages, and keeps to them. */
private class Guide(private val app: App) : WebViewClient() {
    var visit: Visit? = null
    /** Whether the list of entries may stay open. After signing in it is in the way once. */
    private var led = true
    private val filler by lazy {
        val words = JSONObject().put("form", App.CREATE).put("name", "Kelpline").put("description", "Plays my music in Kelpline on my phone.")
            .put("redirect", REDIRECT).put("kinds", JSONArray(listOf("Web API", "Web Playback SDK")))
        "(${app.assets.open("fill_in.js").bufferedReader().readText().trimEnd().trimEnd(';')})($words);"
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val to = request.url
        if (!request.isForMainFrame) return false
        if (to.host == "accounts.google.com") {
            app.said = "Google doesn't let anybody sign in inside an app. Press “Use my browser”, or log in with your email address."
            return true
        }
        // The answer comes back to Kelpline, which listens on this phone for it.
        val answer = visit is Visit.Agree && to.scheme == "http" && to.host == "127.0.0.1"
        return to.scheme != "https" && !answer
    }

    override fun doUpdateVisitedHistory(view: WebView, address: String, again: Boolean) {
        if (Uri.parse(address).host == "accounts.spotify.com") led = false
        if (visit != Visit.Make) return
        madeAt(address)?.let { return app.made(it) }
        // Whoever goes back to the list from the form wants an entry that is there already.
        if (isList(address) && !led) {
            led = true
            view.post { view.loadUrl(App.CREATE) }
        }
    }

    override fun onPageFinished(view: WebView, address: String) {
        if (visit == Visit.Make && Uri.parse(address).host == "developer.spotify.com") view.evaluateJavascript(filler, null)
    }
}

/** The account, or all the ways to connect one. */
@Composable
fun AccountPage() {
    val app = App.it
    val paint = LocalPaint.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var code by rememberSaveable(app.code) { mutableStateOf(app.code) }
    val open = { address: String -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }
    val good = remember { Regex("[0-9a-fA-F]{32}") }
    LazyColumn(Modifier.fillMaxSize().testTag("account"), contentPadding = room(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Back(if (app.account != null) "Your account" else "Log in") }
        item { AccountCard(Modifier.padding(horizontal = 16.dp), ways = false) }
        app.accountProblem?.let { problem ->
            item { Words(problem, Modifier.padding(horizontal = 18.dp), 15, 600, 5, color = { paint.fault }) }
        }
        if (app.account != null) return@LazyColumn
        item { Entry(Icons.link, "More ways", if (app.moreWays) "Press to close" else "With your own browser, or with the code from your PC") { app.moreWays = !app.moreWays } }
        if (!app.moreWays) return@LazyColumn
        item {
            Step(1, "Open your entry on Spotify's page", "If you use Kelpline on your PC, you may have one already. If not, press “Create app”, choose any name, tick “Web API” and “Web Playback SDK”, and enter this address:") {
                Row(Modifier.fillMaxWidth().glass(paint, 14.dp, 0.09f).press(paint.round(14)) { clipboard.setText(AnnotatedString(REDIRECT)); app.said = "Copied" }.padding(14.dp)) {
                    Words(REDIRECT, Modifier.weight(1f), 14, 600); Words("Copy", size = 14, weight = 700, color = { paint.accent })
                }
                TextButton("Open Spotify's page", icon = Icons.out) { open(App.DASHBOARD) }
            }
        }
        item {
            Step(2, "Paste its Client ID", "It has 32 letters and numbers, and stands on the entry's page.") {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(48.dp).glass(paint, 18.dp, 0.09f).padding(horizontal = 16.dp), Alignment.CenterStart) {
                        if (code.isEmpty()) Words("Client ID", size = 15, color = { paint.muted })
                        BasicTextField(
                            code, { code = it.trim() }, Modifier.fillMaxWidth().testTag("code"), singleLine = true, cursorBrush = SolidColor(paint.accent),
                            textStyle = TextStyle(color = paint.text, fontSize = 15.sp, fontFamily = Sofia),
                        )
                    }
                    TextButton("Paste") { code = good.find(clipboard.getText()?.text.orEmpty())?.value ?: code.also { app.said = "There is no Client ID in the clipboard." } }
                }
            }
        }
        item {
            Step(3, "Sign in", "Spotify's page opens in your browser and leads back here. Kelpline never sees your password.") {
                if (app.connecting) TextButton("Waiting for Spotify… Stop") { app.giveUp() }
                else TextButton("Sign in in my browser", main = true) { if (good.matches(code)) app.connect(code, open) else app.said = "Paste the Client ID first." }
            }
        }
        if (app.code.isNotEmpty()) item {
            Step(4, "If Spotify doesn't know your entry any more", "It may have been deleted there. Kelpline can make a new one with you.") {
                TextButton("Make a new entry") { app.makeAgain() }
            }
        }
    }
}

@Composable
fun AccountCard(modifier: Modifier = Modifier, ways: Boolean = true) {
    val app = App.it
    val paint = LocalPaint.current
    Column(modifier.fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        val person = app.account
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(if (person != null) Icons.check else Icons.link) { paint.accent }
            Words(person?.let { "Connected as ${it.name}" } ?: if (app.connecting) "Connecting…" else "Your Spotify account", Modifier.padding(start = 12.dp), 17, 700)
        }
        Words(
            when {
                person != null && app.freeAccount -> "This account is Free. On phones, Spotify only lets Premium accounts play in other apps, so your playlists are here but can't be played. Kelpline for Windows plays them with a Free account as well, and your own files play here anyway."
                person != null -> "Your playlists, liked songs and everything you play come from your account. The music plays in Kelpline itself."
                else -> "Log in once, and your playlists and liked songs are here and play in Kelpline itself. On phones, Spotify only allows this with Premium. Kelpline for Windows works with Free accounts too."
            },
            size = 14, lines = 7, color = { if (app.freeAccount) paint.text else paint.muted },
        )
        if (person != null) TextButton("Log out", icon = Icons.leave) { app.leave() }
        else if (app.connecting) TextButton("Stop") { app.giveUp() }
        else TextButton("Log in with Spotify", Modifier.fillMaxWidth(), main = true) { app.logIn() }
        if (person == null && ways) Words(
            "More ways", Modifier.align(Alignment.CenterHorizontally).press(paint.round(10)) { app.welcomeDone(); app.moreWays = true; app.go(Place.Account) }.padding(horizontal = 14.dp, vertical = 12.dp),
            14, 600, color = { paint.muted },
        )
    }
}

@Composable
private fun Step(number: Int, name: String, detail: String, content: @Composable () -> Unit) {
    val paint = LocalPaint.current
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().glass(paint).padding(18.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(CircleShape).drawBehind { drawRect(paint.accent) }, Alignment.Center) { Words("$number", size = 15, weight = 800, color = { paint.onAccent }) }
            Words(name, Modifier.padding(start = 12.dp), 17, 700, 2)
        }
        Words(detail, size = 14, lines = 6, color = { paint.muted })
        content()
    }
}
