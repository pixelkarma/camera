package com.pixelkarma.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoFilterTest {
    @Test
    fun originalLeavesPixelsUntouched() {
        val pixels = intArrayOf(0x80102030.toInt(), 0xFFFFFFFF.toInt(), 0x00123456)
        val before = pixels.copyOf()

        PhotoFilter.ORIGINAL.apply(pixels)

        assertArrayEquals(before, pixels)
    }

    @Test
    fun monoRemovesColorAndPreservesAlpha() {
        val pixels = intArrayOf(0x7F903010)

        PhotoFilter.MONO.apply(pixels)

        val result = pixels.single()
        assertEquals(0x7F, result ushr 24)
        assertEquals(result ushr 16 and 255, result ushr 8 and 255)
        assertEquals(result ushr 8 and 255, result and 255)
    }

    @Test
    fun warmAndCoolTintNeutralMidtonesInOppositeDirections() {
        val neutral = 0xFF808080.toInt()
        val warm = intArrayOf(neutral)
        val cool = intArrayOf(neutral)

        PhotoFilter.WARM.apply(warm)
        PhotoFilter.COOL.apply(cool)

        assertTrue((warm.single() ushr 16 and 255) > (warm.single() and 255))
        assertTrue((cool.single() ushr 16 and 255) < (cool.single() and 255))
    }

    @Test
    fun partialStripLeavesUnusedPixelsUntouched() {
        val pixels = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt())

        PhotoFilter.MONO.apply(pixels, count = 2)

        assertTrue(pixels[0] != 0xFFFF0000.toInt())
        assertTrue(pixels[1] != 0xFF00FF00.toInt())
        assertEquals(0xFF0000FF.toInt(), pixels[2])
    }
}
