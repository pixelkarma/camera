package com.pixelkarma.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderAssistTest {
    @Test
    fun peakingMarksSharpEdgesAndSkipsSmoothChanges() {
        val width = 8
        val height = 6
        val sharp = IntArray(width * height) { gray(if (it % width < 4) 30 else 180) }
        val smooth = IntArray(width * height) { gray(30 + it % width * 25) }

        paintViewfinderHighlights(sharp, width, height, peaking = true, zebraPercent = null)
        paintViewfinderHighlights(smooth, width, height, peaking = true, zebraPercent = null)

        for (y in 1 until height - 1) {
            assertEquals(PEAKING_COLOR, sharp[y * width + 3])
            assertEquals(PEAKING_COLOR, sharp[y * width + 4])
            assertEquals(0, sharp[y * width + 2])
        }
        assertTrue(smooth.all { it == 0 })
    }

    @Test
    fun zebrasMarkOnlyPixelsAtOrAboveTheSelectedThreshold() {
        val pixels = IntArray(16) { gray(if (it % 8 == 0) 242 else 243) }
        paintViewfinderHighlights(pixels, width = 8, height = 2, peaking = false, zebraPercent = 95)

        assertEquals(0, pixels[0])
        assertEquals(ZEBRA_DARK, pixels[1])
        assertEquals(ZEBRA_LIGHT, pixels[5])

        val clipping = intArrayOf(gray(254), gray(255))
        paintViewfinderHighlights(clipping, width = 2, height = 1, peaking = false, zebraPercent = 100)
        assertEquals(0, clipping[0])
        assertEquals(ZEBRA_DARK, clipping[1])
    }

    @Test
    fun peakingRemainsVisibleWhenBothAssistsMarkAnEdge() {
        val pixels = IntArray(8 * 6) { gray(if (it % 8 < 4) 160 else 255) }
        paintViewfinderHighlights(pixels, width = 8, height = 6, peaking = true, zebraPercent = 95)

        assertEquals(PEAKING_COLOR, pixels[2 * 8 + 4])
        assertEquals(ZEBRA_DARK, pixels[2 * 8 + 6])
    }

    private fun gray(value: Int): Int = 0xFF000000.toInt() or (value shl 16) or (value shl 8) or value
}
