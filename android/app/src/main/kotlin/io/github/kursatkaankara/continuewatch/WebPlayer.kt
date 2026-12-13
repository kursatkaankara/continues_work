package io.github.kursatkaankara.continuewatch

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.kursatkaankara.continuewatch.core.Coordinator
import io.github.kursatkaankara.continuewatch.core.PlayerPort
import io.github.kursatkaankara.continuewatch.core.ProtocolJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The YouTube IFrame player (shared/player.html) inside a WebView.
 * Navigation away from the embedded player is blocked (focus lock).
 */
@SuppressLint("SetJavaScriptEnabled")
class WebPlayer(context: Context, private val origin: String) : PlayerPort {
    val webView: WebView = WebView(context)
    var coordinator: Coordinator? = null

    /** Called when the WebView renderer died; the WebView must then be replaced. */
    var onRendererGone: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var pageReady = false
    private val pending = ArrayList<String>()

    init {
        webView.setBackgroundColor(Color.BLACK)
        webView.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            builtInZoomControls = false
            displayZoomControls = false
        }
        webView.addJavascriptInterface(Bridge(), "CWAndroid")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val allowed = isAllowed(request.url, request.isForMainFrame)
                if (!allowed) Log.d("ContinueWatch", "blocked navigation: ${request.url}")
                return !allowed
            }

            // Without this the whole app is killed when the renderer crashes or is reclaimed.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w("ContinueWatch", "WebView renderer gone (crash=${detail.didCrash()})")
                pageReady = false
                onRendererGone?.invoke()
                return true
            }
        }
        val html = context.assets.open("player.html").bufferedReader().use { it.readText() }
            .replace("/*CW_CONFIG*/", "window.CW_CONFIG={fs:0,platform:'android'};")
        // The base URL becomes the embedding origin/referrer YouTube requires.
        webView.loadDataWithBaseURL(origin, html, "text/html", "utf-8", null)
    }

    private fun isAllowed(uri: Uri, mainFrame: Boolean): Boolean {
        if (mainFrame) return uri.toString().startsWith(origin)
        val scheme = uri.scheme ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host ?: return false
        if (host == "youtube.com" || host.endsWith(".youtube.com") || host.endsWith("youtube-nocookie.com")) {
            val path = uri.path ?: return false
            return path == "/embed" || path.startsWith("/embed/")
        }
        return true
    }

    private fun js(code: String) {
        if (pageReady) webView.evaluateJavascript(code, null) else pending += code
    }

    private fun q(s: String) = JsonPrimitive(s).toString()

    override fun cue(videoId: String, start: Double, rate: Double) = js("cw.cue(${q(videoId)}, $start, $rate)")
    override fun load(videoId: String, start: Double, rate: Double) = js("cw.load(${q(videoId)}, $start, $rate)")
    override fun play() = js("cw.play()")
    override fun pause() = js("cw.pause()")
    override fun seek(seconds: Double) = js("cw.seek($seconds)")
    override fun stop() = js("cw.stop()")
    override fun setRate(rate: Double) = js("cw.rate($rate)")
    override fun resolvePlaylist(listId: String, requestId: Int) = js("cw.resolvePlaylist(${q(listId)}, $requestId)")

    fun destroy() {
        webView.removeJavascriptInterface("CWAndroid")
        webView.destroy()
    }

    private inner class Bridge {
        @JavascriptInterface
        fun post(message: String) {
            main.post { handle(message) }
        }
    }

    private fun handle(message: String) {
        val o: JsonObject = try {
            ProtocolJson.parseToJsonElement(message).jsonObject
        } catch (e: Exception) {
            return
        }
        val c = coordinator ?: return
        if (o["t"]?.jsonPrimitive?.content != "tick") Log.d("ContinueWatch", "js: $message")
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun num(k: String) = (o[k] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull ?: 0
        when (str("t")) {
            "ready" -> {
                pageReady = true
                pending.forEach { webView.evaluateJavascript(it, null) }
                pending.clear()
                c.onPlayerReady()
            }
            "state" -> c.onPlayerState(int("s"), str("id"), num("time"), num("dur"), num("rate").takeIf { it > 0 } ?: 1.0)
            "tick" -> c.onPlayerTick(int("s"), str("id"), num("time"), num("dur"), num("rate").takeIf { it > 0 } ?: 1.0)
            "meta" -> {
                val id = str("id")
                val title = str("title")
                if (id != null && title != null) c.onPlayerMeta(id, title)
            }
            "error" -> c.onPlayerError(int("code"), str("id"))
            "playlist" -> {
                val ids = (o["ids"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it.jsonPrimitive.content } ?: emptyList()
                c.onPlaylistResolved(int("req"), ids, str("err"))
            }
            "apiError" -> c.onPlayerApiError()
            "log" -> Log.d("ContinueWatch", "player: ${str("msg")}")
        }
    }
}
