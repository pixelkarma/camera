package com.pixelkarma.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPhotoBacklogTest {
    @Test
    fun holdsTapOrientationsWhileAnotherPhotoIsExposing() {
        val queue = RegularPhotoBacklog(capacity = 3)
        assertTrue(queue.offer(90, capturing = true))
        assertTrue(queue.offer(180, capturing = true))
        assertFalse(queue.offer(270, capturing = true))
        assertEquals(90, queue.next())
        assertEquals(180, queue.next())
        assertNull(queue.next())
    }

    @Test
    fun boundsTheCombinedCaptureAndSaveBacklog() {
        val queue = RegularPhotoBacklog(capacity = 3)
        queue.savingStarted()
        queue.savingStarted()
        assertFalse(queue.offer(90, capturing = true))
        assertTrue(queue.offer(90, capturing = false))
        assertFalse(queue.offer(180, capturing = false))
        queue.savingFinished()
        assertTrue(queue.offer(180, capturing = false))
        queue.clearWaiting()
        assertNull(queue.next())
        assertTrue(queue.canCapture())
        queue.savingStarted()
        queue.savingStarted()
        assertFalse(queue.canCapture())
    }
}
