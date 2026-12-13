package io.github.kursatkaankara.continuewatch.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FrameAnalysisTest {
    private val w = 64
    private val h = 36

    private fun picture(bar: (x: Int, y: Int) -> Boolean): IntArray =
        IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (bar(x, y)) 0 else 40 + (x * 3 + y * 2) % 180
        }

    @Test
    fun blackFrameIsNotUsable() {
        assertFalse(FrameAnalysis.analyze(IntArray(w * h), w, h).usable)
        assertFalse(FrameAnalysis.analyze(IntArray(w * h) { 4 }, w, h).usable)
    }

    @Test
    fun flatGrayIsNotUsable() {
        assertFalse(FrameAnalysis.analyze(IntArray(w * h) { 120 }, w, h).usable)
    }

    @Test
    fun plainPictureIsKeptWhole() {
        assertEquals(FrameAnalysis.Result(0.0, 0.0, 1.0, 1.0, true), FrameAnalysis.analyze(picture { _, _ -> false }, w, h))
    }

    @Test
    fun letterboxBarsAreCropped() {
        val r = FrameAnalysis.analyze(picture { _, y -> y < 5 || y >= h - 5 }, w, h)
        assertTrue(r.usable)
        assertEquals(5.0 / h, r.top)
        assertEquals((h - 5.0) / h, r.bottom)
        assertEquals(0.0, r.left)
        assertEquals(1.0, r.right)
    }

    @Test
    fun pillarboxBarsAreCropped() {
        val r = FrameAnalysis.analyze(picture { x, _ -> x < 8 || x >= w - 8 }, w, h)
        assertTrue(r.usable)
        assertEquals(8.0 / w, r.left)
        assertEquals((w - 8.0) / w, r.right)
        assertEquals(0.0, r.top)
    }

    @Test
    fun darkBandOnOneSideIsPartOfThePicture() {
        val r = FrameAnalysis.analyze(picture { _, y -> y < 8 }, w, h)
        assertTrue(r.usable)
        assertEquals(0.0, r.top)
        assertEquals(1.0, r.bottom)
    }
}
