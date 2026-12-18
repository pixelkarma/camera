package com.pixelkarma.camera

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PanoramaTest {
    @Test
    fun findsTheOverlapOfTwoFramesWithExposureAndVerticalShift() {
        val width = 112
        val height = 84
        val dx = 41
        val dy = 6
        val random = Random(42)
        val world = Array(height + dy) { IntArray(width + dx) { random.nextInt(20, 205) } }

        val first = IntArray(width * height) { index -> world[index / width][index % width] }
        val second = IntArray(width * height) { index -> world[index / width + dy][index % width + dx] + 18 }

        assertEquals(dx to dy, findPanoramaOffset(first, second, width, height))
        assertEquals(dx to dy, findPanoramaOffset(first, second, width, height, expectedShift = 44f))
    }

    @Test
    fun sweepDirectionStaysContinuousAcrossTheHeadingBoundary() {
        assertEquals(5f, panoramaAngleDifference(-177f, 178f), 0f)
        assertEquals(-5f, panoramaAngleDifference(178f, -177f), 0f)
    }

    @Test
    fun tracksASweepAcrossHalfATurnInEitherDirection() {
        val right = PanoramaHeading()
        listOf(155f, 175f, -165f, -115f, -65f, -25f, -20f).forEach { right.update(it) }
        assertEquals(185f, right.degrees, 0f)

        val left = PanoramaHeading()
        listOf(-155f, -175f, 165f, 115f, 65f, 25f, 20f).forEach { left.update(it) }
        assertEquals(-185f, left.degrees, 0f)
    }

    @Test
    fun stopsAtTheSweepLimitOrTakesOneLastUsefulFrame() {
        assertEquals(PanoramaStep.WAIT, panoramaStep(170f, 10f))
        assertEquals(PanoramaStep.CAPTURE, panoramaStep(175f, 15f))
        assertEquals(PanoramaStep.CAPTURE, panoramaStep(180f, 10f))
        assertEquals(PanoramaStep.FINISH, panoramaStep(181f, 5f))
        assertEquals(PanoramaStep.WAIT, panoramaStep(181f, 27f))
    }

    @Test
    fun rejectsBlankFrames() {
        val width = 112
        val height = 84
        val blank = IntArray(width * height) { 120 }

        assertThrows(IllegalArgumentException::class.java) {
            findPanoramaOffset(blank, blank, width, height)
        }
    }
}
