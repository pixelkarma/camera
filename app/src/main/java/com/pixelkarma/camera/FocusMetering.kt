package com.pixelkarma.camera

import kotlin.math.roundToInt

internal enum class TapFocusStatus { IDLE, EXPOSURE, SEARCHING, FOCUSED, UNCONFIRMED }

internal data class MeteringArea(val left: Int, val top: Int, val width: Int, val height: Int)

/** Maps a point on the visible preview stream into the sensor's metering coordinate system. */
internal fun previewMeteringArea(
    horizontal: Float,
    vertical: Float,
    front: Boolean,
    sensorOrientation: Int,
    crop: MeteringArea,
    streamAspect: Float,
): MeteringArea {
    val x = if (front) 1f - horizontal else horizontal
    val (sensorX, sensorY) = when (sensorOrientation) {
        90 -> vertical to (1f - x)
        180 -> (1f - x) to (1f - vertical)
        270 -> (1f - vertical) to x
        else -> x to vertical
    }
    // Camera2 crops a differently shaped stream again, centered inside the requested crop.
    val visibleWidth = minOf(crop.width.toFloat(), crop.height * streamAspect)
    val visibleHeight = minOf(crop.height.toFloat(), crop.width / streamAspect)
    val visibleLeft = (crop.width - visibleWidth) / 2
    val visibleTop = (crop.height - visibleHeight) / 2
    val width = (visibleWidth / 10).roundToInt().coerceIn(1, crop.width)
    val height = (visibleHeight / 10).roundToInt().coerceIn(1, crop.height)
    val left = (visibleLeft + sensorX * visibleWidth - width / 2f).roundToInt()
        .coerceIn(0, crop.width - width)
    val top = (visibleTop + sensorY * visibleHeight - height / 2f).roundToInt()
        .coerceIn(0, crop.height - height)
    return MeteringArea(crop.left + left, crop.top + top, width, height)
}
