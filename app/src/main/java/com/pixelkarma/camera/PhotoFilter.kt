package com.pixelkarma.camera

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PhotoFilter(
    val label: String,
    val saturation: Int = 256,
    val contrast: Float = 1f,
    val lift: Int = 0,
    val redShift: Int = 0,
    val greenShift: Int = 0,
    val blueShift: Int = 0,
) {
    ORIGINAL("Original"),
    WARM("Warm", contrast = 1.04f, redShift = 11, greenShift = 3, blueShift = -11),
    COOL("Cool", saturation = 230, contrast = 1.02f, redShift = -10, greenShift = 2, blueShift = 12),
    VIVID("Vivid", saturation = 340, contrast = 1.14f),
    FADE("Fade", saturation = 184, contrast = 0.85f, lift = 7, redShift = 7, blueShift = -6),
    MONO("Mono", saturation = 0, contrast = 1.18f),
    ;

    private val redLut = toneCurve(contrast, lift, redShift)
    private val greenLut = toneCurve(contrast, lift, greenShift)
    private val blueLut = toneCurve(contrast, lift, blueShift)

    fun apply(pixels: IntArray, count: Int = pixels.size) {
        if (this == ORIGINAL) return
        for (i in 0 until count) {
            val color = pixels[i]
            val r = color ushr 16 and 255
            val g = color ushr 8 and 255
            val b = color and 255
            val luma = (54 * r + 183 * g + 19 * b) shr 8
            val red = redLut[saturate(r, luma)]
            val green = greenLut[saturate(g, luma)]
            val blue = blueLut[saturate(b, luma)]
            pixels[i] = (color and 0xFF000000.toInt()) or (red shl 16) or (green shl 8) or blue
        }
    }

    fun apply(bitmap: Bitmap) {
        if (this == ORIGINAL) return
        // Process small strips in place so grading a full-size JPEG does not require a second frame buffer.
        val rowsPerStrip = 32
        val width = bitmap.width
        val pixels = IntArray(width * minOf(rowsPerStrip, bitmap.height))
        for (top in 0 until bitmap.height step rowsPerStrip) {
            val rows = minOf(rowsPerStrip, bitmap.height - top)
            bitmap.getPixels(pixels, 0, width, 0, top, width, rows)
            apply(pixels, width * rows)
            bitmap.setPixels(pixels, 0, width, 0, top, width, rows)
        }
    }

    private fun saturate(channel: Int, luma: Int): Int =
        (luma + (((channel - luma) * saturation + 128) shr 8)).coerceIn(0, 255)
}

private fun toneCurve(contrast: Float, lift: Int, shift: Int): IntArray = IntArray(256) { value ->
    // Taper the tint at the extremes to preserve neutral blacks and whites.
    val midtone = 1f - abs(value - 127.5f) / 127.5f
    ((value - 127.5f) * contrast + 127.5f + lift + shift * midtone).roundToInt().coerceIn(0, 255)
}
