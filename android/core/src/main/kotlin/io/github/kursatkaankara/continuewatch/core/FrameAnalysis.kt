package io.github.kursatkaankara.continuewatch.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Looks at a small grayscale copy of a captured player frame: finds letterbox /
 * pillarbox bars to crop and tells whether the picture shows anything (a failed
 * capture is uniformly black).
 */
object FrameAnalysis {
    /** Crop box as fractions of the frame, and whether the frame is worth keeping. */
    data class Result(val left: Double, val top: Double, val right: Double, val bottom: Double, val usable: Boolean)

    private const val DARK = 20
    private const val MIN_STDDEV = 6.0
    private const val MIN_MEAN = 10.0

    /** [lum]: row-major luminance (0..255) of a [width] x [height] thumbnail of the frame. */
    fun analyze(lum: IntArray, width: Int, height: Int): Result {
        require(width > 0 && height > 0 && lum.size >= width * height)
        fun rowMean(y: Int): Double = (0 until width).sumOf { lum[y * width + it] }.toDouble() / width
        fun colMean(x: Int, y0: Int, y1: Int): Double = (y0 until y1).sumOf { lum[it * width + x] }.toDouble() / (y1 - y0)

        var top = 0
        while (top < height && rowMean(top) < DARK) top++
        var bottom = height
        while (bottom > top && rowMean(bottom - 1) < DARK) bottom--
        if (bottom - top < height / 4) return Result(0.0, 0.0, 1.0, 1.0, false)
        // Bars come in pairs; a dark band on one side only is part of the picture.
        if (abs(top - (height - bottom)) > max(1, height / 18)) {
            top = 0
            bottom = height
        }

        var left = 0
        while (left < width && colMean(left, top, bottom) < DARK) left++
        var right = width
        while (right > left && colMean(right - 1, top, bottom) < DARK) right--
        if (right - left < width / 4) return Result(0.0, 0.0, 1.0, 1.0, false)
        if (abs(left - (width - right)) > max(1, width / 18)) {
            left = 0
            right = width
        }

        var sum = 0.0
        var sq = 0.0
        for (y in top until bottom) for (x in left until right) {
            val v = lum[y * width + x].toDouble()
            sum += v
            sq += v * v
        }
        val n = ((bottom - top) * (right - left)).toDouble()
        val mean = sum / n
        val stddev = sqrt((sq / n - mean * mean).coerceAtLeast(0.0))
        return Result(
            left.toDouble() / width,
            top.toDouble() / height,
            right.toDouble() / width,
            bottom.toDouble() / height,
            stddev >= MIN_STDDEV && mean >= MIN_MEAN,
        )
    }
}
