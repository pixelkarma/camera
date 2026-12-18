package com.pixelkarma.camera

import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class RgbOffset(val red: Int = 0, val green: Int = 0, val blue: Int = 0) {
    fun toJson(): JSONArray = JSONArray().put(red).put(green).put(blue)
}

internal enum class PhotoFilter(
    val label: String,
    val saturation: Int = 256,
    val contrast: Float = 1f,
    val lift: Int = 0,
    val tint: RgbOffset = RgbOffset(),
    val shadows: RgbOffset = RgbOffset(),
    val highlights: RgbOffset = RgbOffset(),
    val channelMix: Int = 0,
) {
    ORIGINAL("Original"),
    VIVID("Vivid", saturation = 340, contrast = 1.14f),
    WES("Wes", 215, 0.88f, 4, tint = RgbOffset(13, 5, -9),
        shadows = RgbOffset(-6, 16, 7), highlights = RgbOffset(7, 4, -18)),
    WARM("Goldie", 262, 1.02f, tint = RgbOffset(22, 11, -18),
        shadows = RgbOffset(14, 1, -7), highlights = RgbOffset(8, 3, -14)),
    COOL("Blue Hour", 204, 1.11f, 1, tint = RgbOffset(-13, -2, 23),
        shadows = RgbOffset(-8, 2, 27), highlights = RgbOffset(-15, -5, 3)),
    PLOT_TWIST("Plot Twist", 277, 1.12f, 3, tint = RgbOffset(9, 2, -7),
        shadows = RgbOffset(-24, 28, 28), highlights = RgbOffset(17, 4, -23)),
    FADE("Rosewater", 174, 0.86f, 6, tint = RgbOffset(18, -7, 8),
        shadows = RgbOffset(18, 7, 18), highlights = RgbOffset(12, -3, 0)),
    FERN("Fern", 189, 1.08f, -3, tint = RgbOffset(-5, 12, -20),
        shadows = RgbOffset(-5, 10, -2), highlights = RgbOffset(7, 4, -16)),
    BLEACH("Bleach", 158, 1.29f, 4, tint = RgbOffset(-8, -1, 4),
        shadows = RgbOffset(-4, 0, 3), highlights = RgbOffset(8, 5, 0)),
    RED_SHIFT("Red Shift", 178, 1.13f, tint = RgbOffset(57, -11, -53),
        shadows = RgbOffset(31, -4, -14), highlights = RgbOffset(22, 8, -39)),
    UFO("UFO", 305, 1.09f, tint = RgbOffset(4, 2, 13),
        shadows = RgbOffset(6, 12, 24), highlights = RgbOffset(4, 0, -9), channelMix = 218),
    HOTWIRE("Hotwire", 0, 1.0f, tint = RgbOffset(92, -74, 34),
        shadows = RgbOffset(13, 7, 79), highlights = RgbOffset(19, -9, -110)),
    MONO_SOFT("Mono Soft", saturation = 0, contrast = 0.88f),
    MONO("Mono", saturation = 0, contrast = 1.18f),
    MONO_HARD("Mono Hard", saturation = 0, contrast = 1.48f),
    ;

    private val redLut = toneCurve(contrast, lift, tint.red, shadows.red, highlights.red)
    private val greenLut = toneCurve(contrast, lift, tint.green, shadows.green, highlights.green)
    private val blueLut = toneCurve(contrast, lift, tint.blue, shadows.blue, highlights.blue)

    fun apply(pixels: IntArray, count: Int = pixels.size) {
        if (this == ORIGINAL) return
        for (i in 0 until count) {
            val color = pixels[i]
            var r = color ushr 16 and 255
            var g = color ushr 8 and 255
            var b = color and 255
            if (channelMix != 0) {
                val originalRed = r
                r = mixChannel(r, g)
                g = mixChannel(g, b)
                b = mixChannel(b, originalRed)
            }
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

    private fun mixChannel(from: Int, to: Int): Int = from + (((to - from) * channelMix + 128) shr 8)

    fun editRecipe(): JSONObject = JSONObject()
        .put("name", name)
        .put("saturation", saturation)
        .put("contrast", contrast.toDouble())
        .put("lift", lift)
        .put("tint", tint.toJson())
        .put("shadows", shadows.toJson())
        .put("highlights", highlights.toJson())
        .put("channelMix", channelMix)
}

private fun toneCurve(contrast: Float, lift: Int, tint: Int, shadows: Int, highlights: Int): IntArray = IntArray(256) { value ->
    val midtone = 1f - abs(value - 127.5f) / 127.5f
    val shadowWeight = (1f - value / 127.5f).coerceAtLeast(0f)
    val highlightWeight = (value / 127.5f - 1f).coerceAtLeast(0f)
    val tone = (value - 127.5f) * contrast + 127.5f + lift
    (tone + tint * midtone + shadows * shadowWeight + highlights * highlightWeight).roundToInt().coerceIn(0, 255)
}
