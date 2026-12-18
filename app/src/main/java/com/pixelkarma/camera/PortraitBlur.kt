package com.pixelkarma.camera

import kotlin.math.floor
import kotlin.math.roundToInt

internal class PortraitMask(
    private val width: Int,
    private val height: Int,
    private val probabilities: FloatArray,
) {
    val hasSubject: Boolean
        get() {
            val strongForeground = probabilities.count { it >= 0.8f }
            val clearBackground = probabilities.count { it <= 0.2f }
            return strongForeground >= probabilities.size / 60 && clearBackground >= probabilities.size / 60
        }

    /** Builds alpha for a blurred overlay while keeping the person from the original image. */
    fun backgroundOpacity(width: Int, height: Int, orientation: Int): IntArray {
        val opacity = IntArray(width * height)
        for (row in 0 until height) {
            for (column in 0 until width) {
                val x = (column + 0.5f) / width
                val y = (row + 0.5f) / height
                val confidence = when (orientation) {
                    90 -> sample(1f - y, x)
                    180 -> sample(1f - x, 1f - y)
                    270 -> sample(y, 1f - x)
                    else -> sample(x, y)
                }
                val subject = ((confidence - 0.25f) / 0.55f).coerceIn(0f, 1f)
                val smooth = subject * subject * (3f - 2f * subject)
                opacity[row * width + column] = ((1f - smooth) * 255).roundToInt()
            }
        }
        return opacity
    }

    private fun sample(u: Float, v: Float): Float {
        val x = (u * width - 0.5f).coerceIn(0f, width - 1f)
        val y = (v * height - 0.5f).coerceIn(0f, height - 1f)
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val x1 = minOf(x0 + 1, width - 1)
        val y1 = minOf(y0 + 1, height - 1)
        val dx = x - x0
        val dy = y - y0
        val a = probabilities[y0 * width + x0] * (1f - dx) + probabilities[y0 * width + x1] * dx
        val b = probabilities[y1 * width + x0] * (1f - dx) + probabilities[y1 * width + x1] * dx
        return a * (1f - dy) + b * dy
    }
}

internal fun blurPortraitBackground(
    pixels: IntArray, opacity: IntArray, width: Int, height: Int, radius: Int,
): IntArray {
    // Use background-only samples for the blur, keeping subject colors out of the halo.
    val weights = boxBlur(opacity, width, height, radius)
    val overlay = IntArray(pixels.size) { opacity[it] shl 24 }
    for (shift in listOf(16, 8, 0)) {
        val samples = IntArray(pixels.size) { (pixels[it] ushr shift and 255) * opacity[it] }
        val colors = boxBlur(samples, width, height, radius)
        for (index in pixels.indices) {
            val amount = if (weights[index] == 0) pixels[index] ushr shift and 255
                else (colors[index] / weights[index]).coerceIn(0, 255)
            overlay[index] = overlay[index] or (amount shl shift)
        }
    }
    return overlay
}

internal fun boxBlur(input: IntArray, width: Int, height: Int, radius: Int): IntArray {
    val horizontal = IntArray(input.size)
    val result = IntArray(input.size)
    for (y in 0 until height) blurLine(input, horizontal, y * width, 1, width, radius)
    for (x in 0 until width) blurLine(horizontal, result, x, width, height, radius)
    return result
}

private fun blurLine(input: IntArray, output: IntArray, start: Int, step: Int, length: Int, radius: Int) {
    fun at(index: Int) = input[start + index.coerceIn(0, length - 1) * step]
    var sum = 0
    for (index in -radius..radius) sum += at(index)
    val count = radius * 2 + 1
    for (index in 0 until length) {
        output[start + index * step] = (sum + count / 2) / count
        sum += at(index + radius + 1) - at(index - radius)
    }
}
