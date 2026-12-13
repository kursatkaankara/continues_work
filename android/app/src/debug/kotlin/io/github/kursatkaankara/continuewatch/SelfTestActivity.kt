package io.github.kursatkaankara.continuewatch

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import io.github.kursatkaankara.continuewatch.widget.FrameGrabber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Debug builds only (CI): plays a local video in a WebView and runs the widget's frame
 * capture on it, which YouTube's bot check makes impossible on CI machines.
 * Results: files/selftest.jpg (processed), files/selftest-raw.jpg and a log line.
 */
class SelfTestActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        setContentView(web)
        web.loadUrl("file:///android_asset/selftest.html")
        lifecycleScope.launch {
            delay(8_000)
            FrameGrabber.copy(window, web) { bitmap ->
                if (bitmap == null) {
                    Log.i(TAG, "frame selftest: pixel copy failed")
                    return@copy
                }
                lifecycleScope.launch(Dispatchers.Default) {
                    File(filesDir, "selftest-raw.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    val out = FrameGrabber.encode(bitmap)
                    out.jpeg?.let { File(filesDir, "selftest.jpg").writeBytes(it) }
                    Log.i(TAG, "frame selftest: copy ${out.width}x${out.height}, jpeg ${out.jpeg?.size ?: -1} bytes, analysis ${out.analysis}")
                }
            }
        }
    }

    private companion object {
        const val TAG = "ContinueWatch"
    }
}
