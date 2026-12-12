package io.github.kursatkaankara.continuewatch

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.kursatkaankara.continuewatch.core.Coordinator
import io.github.kursatkaankara.continuewatch.core.MqttTransport
import io.github.kursatkaankara.continuewatch.core.OEmbedTitleFetcher
import io.github.kursatkaankara.continuewatch.core.YouTubeLinks
import io.github.kursatkaankara.continuewatch.ui.AppRoot
import io.github.kursatkaankara.continuewatch.ui.ContinueWatchTheme

class MainActivity : ComponentActivity() {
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
        val app = application as ContinueWatchApp
        webPlayer = WebPlayer(this, ORIGIN)
        coordinator = Coordinator(
            scope = lifecycleScope,
            store = app.store,
            player = webPlayer,
            titleFetcher = OEmbedTitleFetcher(app.http),
            transportFactory = { MqttTransport(it, app.http) },
            platform = "android",
            defaultDeviceName = defaultDeviceName(),
        )
        webPlayer.coordinator = coordinator
        webPlayer.onRendererGone = { if (!isFinishing && !isDestroyed) recreate() }
        coordinator.start()
        handleShare(intent)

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
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onStart() {
        super.onStart()
        webPlayer.webView.onResume()
        coordinator.onForeground()
    }

    override fun onStop() {
        Log.d("ContinueWatch", "activity stopped")
        coordinator.onBackground()
        webPlayer.webView.onPause()
        super.onStop()
    }

    override fun onDestroy() {
        Log.d("ContinueWatch", "activity destroyed (finishing=$isFinishing)")
        webPlayer.destroy()
        super.onDestroy()
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        coordinator.submitLink(text)
        // Consume the intent so a later recreation does not submit it again.
        setIntent(Intent(this, MainActivity::class.java))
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

    private fun defaultDeviceName(): String {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)
        } else {
            null
        }
        return name?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android"
    }

    companion object {
        /** Embedding origin sent to YouTube: "https://" + application id. */
        const val ORIGIN = "https://io.github.kursatkaankara.continuewatch"
    }
}
