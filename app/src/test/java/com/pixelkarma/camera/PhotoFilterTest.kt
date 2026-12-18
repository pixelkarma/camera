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
        for (filter in listOf(PhotoFilter.MONO_SOFT, PhotoFilter.MONO, PhotoFilter.MONO_HARD)) {
            val pixels = intArrayOf(0x7F903010)

            filter.apply(pixels)

            val result = pixels.single()
            assertEquals(0x7F, result ushr 24)
            assertEquals(result ushr 16 and 255, result ushr 8 and 255)
            assertEquals(result ushr 8 and 255, result and 255)
        }
    }

    @Test
    fun monoVariantsBracketRegularContrast() {
        val tones = intArrayOf(0xFF404040.toInt(), 0xFF808080.toInt(), 0xFFBFBFBF.toInt())
        val (soft, regular, hard) = listOf(PhotoFilter.MONO_SOFT, PhotoFilter.MONO, PhotoFilter.MONO_HARD)
            .map { filter -> tones.copyOf().also { filter.apply(it) }.map { it and 255 } }

        assertTrue(soft[0] > regular[0] && regular[0] > hard[0])
        assertEquals(listOf(128, 128, 128), listOf(soft[1], regular[1], hard[1]))
        assertTrue(soft[2] < regular[2] && regular[2] < hard[2])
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
    fun plotTwistCoolsShadowsAndWarmsHighlights() {
        val pixels = intArrayOf(0xFF303030.toInt(), 0xFFD0D0D0.toInt())

        PhotoFilter.PLOT_TWIST.apply(pixels)

        assertTrue((pixels[0] ushr 16 and 255) < (pixels[0] and 255))
        assertTrue((pixels[1] ushr 16 and 255) > (pixels[1] and 255))
    }

    @Test
    fun ufoRemapsAllThreePrimaryColors() {
        val pixels = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt())

        PhotoFilter.UFO.apply(pixels)

        val dominantChannels = pixels.map { pixel ->
            listOf(16, 8, 0).maxBy { pixel ushr it and 255 }
        }
        assertEquals(listOf(0, 16, 8), dominantChannels)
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
