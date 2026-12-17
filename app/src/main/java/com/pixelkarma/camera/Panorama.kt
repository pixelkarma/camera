package com.pixelkarma.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

internal class Panorama(
    context: Context,
    private val handler: Handler,
    private val capture: () -> Unit,
    private val orientationAtStart: () -> Int,
    private val complete: (List<ByteArray>, Int, Boolean) -> Unit,
    private val failed: (String) -> Unit,
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor = manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val matrix = FloatArray(9)
    private val frames = ArrayList<ByteArray>(3)
    private var waiting = false
    private var origin: Float? = null
    private var heading: Float? = null
    private var direction = 0
    private val timeout = Runnable {
        cancel()
        failed("Panorama timed out. Sweep slowly with the phone upright.")
    }

    val available: Boolean get() = sensor != null
    var active by mutableStateOf(false)
        private set
    var guidance by mutableStateOf<String?>(null)
        private set
    var orientation = 0
        private set

    fun start() {
        if (!available || active) return
        active = true
        orientation = orientationAtStart()
        guidance = "Hold still for the first frame"
        if (!manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, handler)) {
            cancel()
            failed("Panorama motion tracking is unavailable.")
            return
        }
        handler.postDelayed(timeout, 30_000)
    }

    fun cancel() {
        if (!active) return
        manager.unregisterListener(this)
        handler.removeCallbacks(timeout)
        active = false
        waiting = false
        guidance = null
        origin = null
        heading = null
        direction = 0
        frames.clear()
    }

    fun add(jpeg: ByteArray) {
        if (!active) return
        frames += jpeg
        if (frames.size == 3) {
            val images = frames.toList()
            val reverse = direction < 0
            val degrees = orientation
            cancel()
            complete(images, degrees, reverse)
        } else {
            if (frames.size == 1) origin = heading
            waiting = false
            guidance = "Slowly sweep ${if (direction < 0) "left" else "right"} · ${frames.size}/3"
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active) return
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        // Project the rear camera's viewing direction onto the horizontal plane.
        if (matrix[2] * matrix[2] + matrix[5] * matrix[5] < 0.35f) return
        val next = (atan2(-matrix[2], -matrix[5]) * 180 / PI).toFloat()
        heading = next
        if (waiting) return
        val start = origin
        if (frames.isEmpty()) {
            waiting = true
            capture()
        } else if (start != null) {
            val delta = (next - start + 540f) % 360f - 180f
            if (frames.size == 1 && delta < -5) {
                direction = -1
                guidance = "Slowly sweep left · 1/3"
            } else if (frames.size == 1 && delta > 5) {
                direction = 1
                guidance = "Slowly sweep right · 1/3"
            }
            if (direction != 0 && delta * direction >= frames.size * 19f) {
                waiting = true
                capture()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

internal fun stitchPanorama(images: List<ByteArray>, orientation: Int, reverse: Boolean): ByteArray {
    require(images.size == 3)
    val bitmaps = ArrayList<Bitmap>(images.size)
    try {
        (if (reverse) images.asReversed() else images).forEach { jpeg ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            val options = BitmapFactory.Options().apply {
                while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize.coerceAtLeast(1) > 2600) {
                    inSampleSize = inSampleSize.coerceAtLeast(1) * 2
                }
            }
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options))
            val rotated = try {
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                    Matrix().apply { setRotate(orientation.toFloat()) }, true)
            } catch (error: Exception) {
                bitmap.recycle()
                throw error
            }
            if (rotated !== bitmap) bitmap.recycle()
            bitmaps += rotated
        }
        val positions = mutableListOf(0 to 0)
        for (i in 1 until bitmaps.size) {
            val (x, y) = alignFrames(bitmaps[i - 1], bitmaps[i])
            val (previousX, previousY) = positions.last()
            positions += previousX + x to previousY + y
        }
        val top = positions.maxOf { it.second }
        val bottom = positions.indices.minOf { positions[it].second + bitmaps[it].height }
        require(bottom > top)
        val result = createBitmap(positions.last().first + bitmaps.last().width, bottom - top,
            Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(result)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            bitmaps.forEachIndexed { index, frame ->
                val (x, y) = positions[index]
                if (index == 0) {
                    canvas.drawBitmap(frame, x.toFloat(), (y - top).toFloat(), paint)
                } else {
                    val blend = ((positions[index - 1].first + bitmaps[index - 1].width - x) / 4)
                        .coerceIn(12, frame.width / 2)
                    val layer = canvas.saveLayer(x.toFloat(), 0f, (x + frame.width).toFloat(), result.height.toFloat(), null)
                    canvas.drawBitmap(frame, x.toFloat(), (y - top).toFloat(), paint)
                    val mask = Paint().apply {
                        shader = LinearGradient(x.toFloat(), 0f, (x + blend).toFloat(), 0f, 0, -1, Shader.TileMode.CLAMP)
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                    }
                    canvas.drawRect(x.toFloat(), 0f, (x + frame.width).toFloat(), result.height.toFloat(), mask)
                    canvas.restoreToCount(layer)
                }
            }
            // Stitch upright frames, then encode in sensor orientation like a regular photo.
            val encoded = Bitmap.createBitmap(result, 0, 0, result.width, result.height,
                Matrix().apply { setRotate(-orientation.toFloat()) }, true)
            try {
                return ByteArrayOutputStream().also {
                    check(encoded.compress(Bitmap.CompressFormat.JPEG, 93, it))
                }.toByteArray()
            } finally {
                if (encoded !== result) encoded.recycle()
            }
        } finally {
            result.recycle()
        }
    } finally {
        bitmaps.forEach(Bitmap::recycle)
    }
}

private fun alignFrames(left: Bitmap, right: Bitmap): Pair<Int, Int> {
    val width = 112
    val height = (width * left.height.toFloat() / left.width).roundToInt()
    fun luma(bitmap: Bitmap): IntArray {
        val small = bitmap.scale(width, height)
        try {
            val values = IntArray(width * height)
            small.getPixels(values, 0, width, 0, 0, width, height)
            return IntArray(values.size) { index ->
                val rgb = values[index]
                ((rgb shr 16 and 255) * 77 + (rgb shr 8 and 255) * 150 + (rgb and 255) * 29) / 256
            }
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }
    val (x, y) = findPanoramaOffset(luma(left), luma(right), width, height)
    return (x * left.width.toFloat() / width).roundToInt() to
        (y * left.height.toFloat() / height).roundToInt()
}

internal fun findPanoramaOffset(a: IntArray, b: IntArray, width: Int, height: Int): Pair<Int, Int> {
    var best = Float.POSITIVE_INFINITY
    var bestX = 0
    var bestY = 0
    for (dx in width / 5..width * 7 / 10) {
        for (dy in -height / 9..height / 9) {
            var error = 0
            var energy = 0
            var count = 0
            for (y in height / 6 until height * 5 / 6 step 3) {
                for (x in dx + 2 until width - 2 step 3) {
                    val i = y * width + x
                    val j = (y - dy) * width + x - dx
                    val first = a[i + 1] - a[i - 1]
                    val second = b[j + 1] - b[j - 1]
                    error += abs(first - second)
                    energy += abs(first) + abs(second)
                    count++
                }
            }
            if (energy < count * 5) continue
            val score = error.toFloat() / energy
            if (score < best) {
                best = score
                bestX = dx
                bestY = dy
            }
        }
    }
    require(best < 0.70f) { "The frames do not overlap enough to stitch" }
    return bestX to bestY
}
