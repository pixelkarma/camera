package com.pixelkarma.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusMeteringTest {
    @Test
    fun mapsTapThroughTheVideoStreamCropAndSensorOrigin() {
        assertEquals(
            MeteringArea(left = 900, top = 1025, width = 400, height = 225),
            previewMeteringArea(
                horizontal = 0.25f, vertical = 0.25f, front = false, sensorOrientation = 0,
                crop = MeteringArea(100, 200, 4000, 3000), streamAspect = 16f / 9,
            ),
        )
    }

    @Test
    fun rotatesAndUnmirrorsAPortraitTapOnTheFrontCamera() {
        val crop = MeteringArea(0, 0, 4000, 3000)
        val rear = previewMeteringArea(0.25f, 0.75f, false, 90, crop, 4f / 3)
        val front = previewMeteringArea(0.25f, 0.75f, true, 90, crop, 4f / 3)

        assertEquals(MeteringArea(2800, 2100, 400, 300), rear)
        assertEquals(MeteringArea(2800, 600, 400, 300), front)
    }

    @Test
    fun clampsMeteringAreaAtTheEdgeOfALegacyZoomCrop() {
        assertEquals(
            MeteringArea(left = 2800, top = 750, width = 200, height = 150),
            previewMeteringArea(
                horizontal = 1f, vertical = 0f, front = false, sensorOrientation = 0,
                crop = MeteringArea(1000, 750, 2000, 1500), streamAspect = 4f / 3,
            ),
        )
    }
}
