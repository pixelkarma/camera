package com.pixelkarma.camera

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.scale
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Applies a person mask and background blur entirely on the phone, before the JPEG is saved. */
internal class SoftwarePortrait(private val assets: AssetManager) : AutoCloseable {
    // Accessed from the serial capture I/O executor.
    private var interpreter: Interpreter? = null

    fun render(jpeg: ByteArray, orientation: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0)
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = 1
            while ((bounds.outWidth / inSampleSize).toLong() * (bounds.outHeight / inSampleSize) > 16_000_000L) {
                inSampleSize *= 2
            }
        }
        val image = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options))
        try {
            val scale = minOf(1f, WORK_SIZE.toFloat() / maxOf(image.width, image.height))
            val small = image.scale((image.width * scale).roundToInt().coerceAtLeast(1),
                (image.height * scale).roundToInt().coerceAtLeast(1))
            try {
                val mask = segment(small, orientation)
                if (!mask.hasSubject) return null
                val width = small.width
                val height = small.height
                val pixels = IntArray(width * height)
                small.getPixels(pixels, 0, width, 0, 0, width, height)
                val opacity = mask.backgroundOpacity(width, height, orientation)
                val blended = blurPortraitBackground(pixels, opacity, width, height, maxOf(3, maxOf(width, height) / 26))
                val overlay = Bitmap.createBitmap(blended, width, height, Bitmap.Config.ARGB_8888)
                try {
                    // The overlay follows the raw sensor pixels. The existing save path writes the EXIF rotation.
                    Canvas(image).drawBitmap(overlay, null, Rect(0, 0, image.width, image.height),
                        Paint(Paint.FILTER_BITMAP_FLAG))
                } finally {
                    overlay.recycle()
                }
            } finally {
                if (small !== image) small.recycle()
            }
            return ByteArrayOutputStream().also { check(image.compress(Bitmap.CompressFormat.JPEG, 96, it)) }.toByteArray()
        } finally {
            image.recycle()
        }
    }

    private fun segment(image: Bitmap, orientation: Int): PortraitMask {
        val model = interpreter ?: openModel().also { interpreter = it }
        val upright = if (orientation == 0) image else Bitmap.createBitmap(
            image, 0, 0, image.width, image.height, Matrix().apply { setRotate(orientation.toFloat()) }, true,
        )
        try {
            val inputImage = upright.scale(MODEL_SIZE, MODEL_SIZE)
            try {
                val pixels = IntArray(MODEL_SIZE * MODEL_SIZE)
                inputImage.getPixels(pixels, 0, MODEL_SIZE, 0, 0, MODEL_SIZE, MODEL_SIZE)
                val input = ByteBuffer.allocateDirect(pixels.size * 3 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
                pixels.forEach { rgb ->
                    input.putFloat((rgb ushr 16 and 255) / 255f)
                    input.putFloat((rgb ushr 8 and 255) / 255f)
                    input.putFloat((rgb and 255) / 255f)
                }
                input.rewind()
                val output = ByteBuffer.allocateDirect(pixels.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
                model.run(input, output)
                output.rewind()
                val probabilities = FloatArray(pixels.size)
                output.asFloatBuffer().get(probabilities)
                check(probabilities.all { it.isFinite() && it in 0f..1f })
                return PortraitMask(MODEL_SIZE, MODEL_SIZE, probabilities)
            } finally {
                if (inputImage !== upright) inputImage.recycle()
            }
        } finally {
            if (upright !== image) upright.recycle()
        }
    }

    private fun openModel(): Interpreter {
        val bytes = assets.open("portrait/person-segmenter.tflite").use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes)
        buffer.rewind()
        val model = Interpreter(buffer, Interpreter.Options().setNumThreads(2).setUseXNNPACK(true))
        try {
            val input = model.getInputTensor(0)
            val output = model.getOutputTensor(0)
            check(input.dataType() == DataType.FLOAT32 && input.shape().contentEquals(intArrayOf(1, MODEL_SIZE, MODEL_SIZE, 3)))
            check(output.dataType() == DataType.FLOAT32 && output.shape().contentEquals(intArrayOf(1, MODEL_SIZE, MODEL_SIZE, 1)))
            return model
        } catch (error: Exception) {
            model.close()
            throw error
        }
    }

    override fun close() {
        interpreter?.close()
        interpreter = null
    }

    private companion object {
        const val MODEL_SIZE = 256
        const val WORK_SIZE = 512
    }
}
