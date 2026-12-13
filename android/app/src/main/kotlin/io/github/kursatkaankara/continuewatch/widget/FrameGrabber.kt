package io.github.kursatkaankara.continuewatch.widget

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import io.github.kursatkaankara.continuewatch.core.FrameAnalysis
import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/** Copies the player's pixels from the window and turns them into a small JPEG. */
object FrameGrabber {
    const val MAX_WIDTH = 640
    private const val SAMPLE_W = 64
    private const val SAMPLE_H = 36

    class Output(val jpeg: ByteArray?, val analysis: FrameAnalysis.Result?, val width: Int, val height: Int)

    /**
     * Copies [view]'s area of [window] (video surfaces included, unlike View.draw).
     * [onCopied] runs on the main thread with the bitmap, or null on failure.
     */
    fun copy(window: Window, view: View, onCopied: (Bitmap?) -> Unit) {
        if (!view.isAttachedToWindow || view.width < 16 || view.height < 16) {
            onCopied(null)
            return
        }
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
        val scale = min(1f, 960f / view.width)
        val bitmap = Bitmap.createBitmap((view.width * scale).roundToInt().coerceAtLeast(1), (view.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, rect, bitmap, { result ->
                onCopied(if (result == PixelCopy.SUCCESS) bitmap else null)
            }, Handler(Looper.getMainLooper()))
        } catch (e: IllegalArgumentException) {
            onCopied(null) // window not ready / no surface
        }
    }

    /** Crops black bars, rejects empty pictures, scales and encodes (call off the main thread). */
    fun encode(src: Bitmap): Output {
        val small = Bitmap.createScaledBitmap(src, SAMPLE_W, SAMPLE_H, true)
        val px = IntArray(SAMPLE_W * SAMPLE_H)
        small.getPixels(px, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
        val lum = IntArray(px.size) { i ->
            val c = px[i]
            ((c shr 16 and 0xff) * 299 + (c shr 8 and 0xff) * 587 + (c and 0xff) * 114) / 1000
        }
        val a = FrameAnalysis.analyze(lum, SAMPLE_W, SAMPLE_H)
        if (!a.usable) return Output(null, a, src.width, src.height)
        val l = (a.left * src.width).roundToInt()
        val t = (a.top * src.height).roundToInt()
        val r = (a.right * src.width).roundToInt().coerceAtMost(src.width)
        val b = (a.bottom * src.height).roundToInt().coerceAtMost(src.height)
        val cropped = Bitmap.createBitmap(src, l, t, (r - l).coerceAtLeast(1), (b - t).coerceAtLeast(1))
        val outW = min(MAX_WIDTH, cropped.width)
        val outH = (cropped.height.toDouble() * outW / cropped.width).roundToInt().coerceAtLeast(1)
        val scaled = if (outW == cropped.width) cropped else Bitmap.createScaledBitmap(cropped, outW, outH, true)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return Output(out.toByteArray(), a, src.width, src.height)
    }
}
