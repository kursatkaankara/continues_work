package io.github.kursatkaankara.continuewatch

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.kursatkaankara.continuewatch.core.Coordinator
import io.github.kursatkaankara.continuewatch.core.MqttTransport
import io.github.kursatkaankara.continuewatch.core.OEmbedTitleFetcher
import io.github.kursatkaankara.continuewatch.core.YouTubeLinks
import io.github.kursatkaankara.continuewatch.core.estimatePosition
import io.github.kursatkaankara.continuewatch.ui.AppRoot
import io.github.kursatkaankara.continuewatch.ui.ContinueWatchTheme
import io.github.kursatkaankara.continuewatch.widget.BackgroundSync
import io.github.kursatkaankara.continuewatch.widget.FrameGrabber
import io.github.kursatkaankara.continuewatch.widget.FrameStore
import io.github.kursatkaankara.continuewatch.widget.WidgetRenderer
import io.github.kursatkaankara.continuewatch.widget.WidgetSync
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var app: ContinueWatchApp
    private lateinit var coordinator: Coordinator
    private lateinit var webPlayer: WebPlayer
    private var scanResult: ((Boolean) -> Unit)? = null

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents
        val ok = text != null && coordinator.joinPairing(text)
        scanResult?.invoke(ok)
        scanResult = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as ContinueWatchApp
        // A widget refresh running in the background must not share the connection.
        BackgroundSync.stop()
        webPlayer = WebPlayer(this, ORIGIN)
        coordinator = Coordinator(
            scope = lifecycleScope,
            store = app.store,
            player = webPlayer,
            titleFetcher = OEmbedTitleFetcher(app.http),
            transportFactory = { MqttTransport(it, app.http) },
            platform = "android",
            defaultDeviceName = defaultDeviceName(this),
        )
        webPlayer.coordinator = coordinator
        webPlayer.onRendererGone = { if (!isFinishing && !isDestroyed) recreate() }
        // Scene stills the Mac shares, for the widget.
        coordinator.onFrame = { f ->
            app.ioScope.launch { if (app.frames.saveRemote(f) && !AppVisibility.foreground) WidgetRenderer.requestUpdate(app) }
        }
        coordinator.start()
        handleIntent(intent)
        captureWhilePlaying()

        setContent {
            ContinueWatchTheme {
                AppRoot(
                    coordinator = coordinator,
                    webView = webPlayer.webView,
                    versionName = BuildConfig.VERSION_NAME,
                    onScanQr = { callback ->
                        scanResult = callback
                        scanLauncher.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt("Mac uygulamasındaki eşleştirme QR kodunu okut")
                                .setBeepEnabled(false)
                                .setOrientationLocked(false)
                        )
                    },
                    onOpenExternally = { videoId ->
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(YouTubeLinks.watchUrl(videoId))))
                    },
                    onKeepScreenOn = { on ->
                        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    },
                    onImmersive = { immersive -> applyImmersiveMode(immersive) },
                    onPinWidget = { WidgetSync.requestPin(this) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AppVisibility.foreground = true
        BackgroundSync.stop()
        webPlayer.webView.onResume()
        coordinator.onForeground()
    }

    override fun onPause() {
        // Last still of the scene while it is still on screen, for the widget.
        if (coordinator.state.value.localPlaying) captureFrame()
        super.onPause()
    }

    override fun onStop() {
        Log.d("ContinueWatch", "activity stopped")
        coordinator.onBackground()
        webPlayer.webView.onPause()
        AppVisibility.foreground = false
        WidgetRenderer.requestUpdate(app)
        super.onStop()
    }

    override fun onDestroy() {
        Log.d("ContinueWatch", "activity destroyed (finishing=$isFinishing)")
        webPlayer.destroy()
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                coordinator.submitLink(text)
            }
            // Widget tap: continue watching here as soon as the latest position is known.
            WidgetRenderer.ACTION_RESUME -> coordinator.requestResume()
            else -> return
        }
        // Consume the intent so a later recreation does not handle it again.
        setIntent(Intent(this, MainActivity::class.java))
    }

    /** While this phone plays, keep a recent still of the scene for the widget. */
    private fun captureWhilePlaying() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                coordinator.state
                    .map { if (it.localPlaying) it.currentVideoId else null }
                    .distinctUntilChanged()
                    .collectLatest { video ->
                        if (video == null) return@collectLatest
                        // Let YouTube's start-up overlays (title, controls) fade first.
                        delay(FIRST_CAPTURE_MS)
                        while (true) {
                            captureFrame()
                            delay(CAPTURE_INTERVAL_MS)
                        }
                    }
            }
        }
    }

    private fun captureFrame() {
        val st = coordinator.state.value
        val s = st.session ?: return
        val pb = st.playback ?: return
        val videoId = st.currentVideoId ?: return
        if (!st.localPlaying || pb.device != st.deviceId) return
        val now = System.currentTimeMillis()
        val meta = FrameStore.Meta(s.id, videoId, pb.index, estimatePosition(pb, now), now, st.deviceName)
        FrameGrabber.copy(window, webPlayer.webView) { bitmap ->
            if (bitmap == null) {
                Log.d("ContinueWatch", "frame copy failed")
                return@copy
            }
            app.ioScope.launch {
                val out = FrameGrabber.encode(bitmap)
                Log.d("ContinueWatch", "frame ${out.width}x${out.height} usable=${out.analysis?.usable} jpeg=${out.jpeg?.size}")
                val jpeg = out.jpeg ?: return@launch
                if (app.frames.save(meta, jpeg) && !AppVisibility.foreground) WidgetRenderer.requestUpdate(app)
            }
        }
    }

    private fun applyImmersiveMode(immersive: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    companion object {
        private const val FIRST_CAPTURE_MS = 4_000L
        private const val CAPTURE_INTERVAL_MS = 15_000L

        /** Embedding origin sent to YouTube: "https://" + application id. */
        const val ORIGIN = "https://io.github.kursatkaankara.continuewatch"
    }
}
