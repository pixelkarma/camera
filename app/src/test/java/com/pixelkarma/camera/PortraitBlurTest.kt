package com.pixelkarma.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortraitBlurTest {
    @Test
    fun leavesPhotosAloneWhenTheMaskCannotSeparateAPersonFromBackground() {
        assertFalse(PortraitMask(10, 10, FloatArray(100)).hasSubject)
        assertFalse(PortraitMask(10, 10, FloatArray(100) { 1f }).hasSubject)
        assertTrue(PortraitMask(10, 10, FloatArray(100) { if (it < 20) 1f else 0f }).hasSubject)
    }

    @Test
    fun mapsAnUprightMaskBackToTheSensorForPortraitPhotos() {
        val subjectAtTopLeft = PortraitMask(2, 2, floatArrayOf(1f, 0f, 0f, 0f))

        assertArrayEquals(intArrayOf(0, 255, 255, 255), subjectAtTopLeft.backgroundOpacity(2, 2, 0))
        assertArrayEquals(intArrayOf(255, 255, 0, 255), subjectAtTopLeft.backgroundOpacity(2, 2, 90))
        assertArrayEquals(intArrayOf(255, 255, 255, 0), subjectAtTopLeft.backgroundOpacity(2, 2, 180))
        assertArrayEquals(intArrayOf(255, 0, 255, 255), subjectAtTopLeft.backgroundOpacity(2, 2, 270))
    }

    @Test
    fun keepsSubjectColorsOutOfTheBlurredBackground() {
        val redSubject = 0xffff0000.toInt()
        val blue = 0xff0000ff.toInt()
        val pixels = intArrayOf(redSubject, blue, blue)
        val opacity = intArrayOf(0, 255, 255)

        val overlay = blurPortraitBackground(pixels, opacity, 3, 1, 1)

        assertArrayEquals(intArrayOf(0x000000ff, blue, blue), overlay)
    }
}
