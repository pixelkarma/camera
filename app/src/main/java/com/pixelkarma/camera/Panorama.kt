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
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.tan
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class PanoramaFrame(val jpeg: ByteArray, val heading: Float)

internal data class PanoramaGuide(
    val progress: Float = 0f,
    val elevation: Float = 0f,
    val direction: Int = 1,
    val aligned: Boolean = true,
    val captured: Int = 0,
    val prompt: String = "Tap the shutter to start",
)

internal const val PANORAMA_MAX_SWEEP = 180
private const val PANORAMA_FRAME_SPACING = 15
internal const val PANORAMA_FRAME_COUNT = PANORAMA_MAX_SWEEP / PANORAMA_FRAME_SPACING + 1

internal class PanoramaHeading {
    private var previous: Float? = null
    var degrees = 0f
        private set

    fun update(heading: Float): Float {
        val change = previous?.let { panoramaAngleDifference(heading, it) } ?: 0f
        previous = heading
        degrees += change
        return change
    }

    fun center() { degrees = 0f }

    fun reset() {
        previous = null
        center()
    }
}

internal enum class PanoramaStep { WAIT, CAPTURE, FINISH }

internal fun panoramaStep(sweep: Float, sinceFrame: Float): PanoramaStep = when {
    sinceFrame !in 0f..25f -> PanoramaStep.WAIT
    sweep >= PANORAMA_MAX_SWEEP && sinceFrame < 8f -> PanoramaStep.FINISH
    sweep >= PANORAMA_MAX_SWEEP || sinceFrame >= PANORAMA_FRAME_SPACING -> PanoramaStep.CAPTURE
    else -> PanoramaStep.WAIT
}

internal class Panorama(
    context: Context,
    private val handler: Handler,
    private val capture: () -> Unit,
    private val orientationAtStart: () -> Int,
    private val complete: (List<PanoramaFrame>, Int, Boolean) -> Unit,
    private val onActiveChange: () -> Unit,
    private val failed: (String) -> Unit,
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor = manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val matrix = FloatArray(9)
    private val frames = ArrayList<PanoramaFrame>(PANORAMA_FRAME_COUNT)
    private var waiting = false
    private var direction = 0
    private val headingTracker = PanoramaHeading()
    private var startPitch = 0f
    private var shotHeading = 0f
    private var lastShotEndsSweep = false
    private var lastTimestamp = 0L
    private var sweepStarted = 0L
    private var speed = 0f
    private val timeout = Runnable {
        if (frames.isEmpty() && !waiting) {
            cancel()
            failed("Panorama timed out. Sweep slowly and keep the arrow on the line.")
        } else {
            finish()
        }
    }

    val available: Boolean get() = sensor != null
    var active by mutableStateOf(false)
        private set
    var finishing by mutableStateOf(false)
        private set
    var guide by mutableStateOf<PanoramaGuide?>(null)
        private set
    var orientation = 0
        private set

    fun start() {
        if (!available || active) return
        active = true
        guide = PanoramaGuide(prompt = "Hold the phone upright and still")
        if (!manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, handler)) {
            cancel()
            failed("Panorama motion tracking is unavailable.")
            return
        }
        onActiveChange()
        handler.postDelayed(timeout, 90_000)
    }

    fun cancel() {
        if (!active) return
        manager.unregisterListener(this)
        handler.removeCallbacks(timeout)
        active = false
        waiting = false
        finishing = false
        lastShotEndsSweep = false
        guide = null
        direction = 0
        headingTracker.reset()
        lastTimestamp = 0L
        sweepStarted = 0L
        speed = 0f
        frames.clear()
        onActiveChange()
    }

    fun finish() {
        if (!active || finishing) return
        if (waiting) {
            finishing = true
            guide = guide?.copy(prompt = "Finishing panorama")
        } else finishSweep()
    }

    fun frameFailed() {
        if (!active) return
        if (frames.isEmpty()) {
            cancel()
            failed("Couldn’t capture the first panorama frame.")
        } else finishSweep()
    }

    fun add(jpeg: ByteArray) {
        if (!active || !waiting) return
        frames += PanoramaFrame(jpeg, shotHeading)
        waiting = false
        if (finishing || lastShotEndsSweep || frames.size >= PANORAMA_FRAME_COUNT) finishSweep()
    }

    private fun finishSweep() {
        val images = frames.toList()
        val reverse = direction < 0
        val degrees = orientation
        cancel()
        if (images.isNotEmpty()) complete(images, degrees, reverse)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || finishing) return
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        val time = event.timestamp
        val heading = Math.toDegrees(atan2(-matrix[2], -matrix[5]).toDouble()).toFloat()
        val pitch = Math.toDegrees(asin((-matrix[8]).coerceIn(-1f, 1f)).toDouble()).toFloat()
        val roll = Math.toDegrees(atan2(matrix[6], matrix[7]).toDouble()).toFloat()
        val change = headingTracker.update(heading)
        if (lastTimestamp != 0L) {
            val seconds = (time - lastTimestamp) / 1_000_000_000f
            if (seconds > 0f) {
                val instant = abs(change) / seconds
                speed = speed * 0.75f + instant * 0.25f
            }
        }
        lastTimestamp = time

        val upright = abs(pitch) < 38f && abs(roll) < 12f
        if (frames.isEmpty() && !waiting) {
            val still = upright && speed <= 8f
            if (!still) sweepStarted = 0L else if (sweepStarted == 0L) sweepStarted = time
            guide = PanoramaGuide(aligned = upright, prompt = if (still) "Hold still for the first frame"
                else "Hold the phone upright and still")
            if (still && time - sweepStarted >= 250_000_000L) {
                headingTracker.center()
                startPitch = pitch
                orientation = orientationAtStart()
                captureAt(0f)
            }
            return
        }

        val delta = headingTracker.degrees
        if (direction == 0 && abs(delta) >= 4f && frames.isNotEmpty()) direction = if (delta < 0) -1 else 1
        val elevation = pitch - startPitch
        val aligned = upright && abs(elevation) <= 4f
        val previousHeading = frames.lastOrNull()?.heading ?: 0f
        val step = (delta - previousHeading) * direction
        val pathDirection = if (direction == 0) 1 else direction
        val sweep = delta * pathDirection
        val prompt = when {
            !upright -> "Hold the phone upright"
            !aligned -> if (elevation > 0) "Lower the arrow to the line" else "Raise the arrow to the line"
            frames.isEmpty() -> "Hold still for the first frame"
            direction == 0 -> "Sweep slowly left or right"
            step > 25f -> "Move back toward the last marker"
            speed > 28f -> "Slow down"
            waiting -> "Keep the arrow on the line"
            else -> if (direction < 0) "Sweep slowly left" else "Sweep slowly right"
        }
        guide = PanoramaGuide(
            progress = (sweep / PANORAMA_MAX_SWEEP).coerceIn(0f, 1f),
            elevation = (-elevation / 12f).coerceIn(-1f, 1f),
            direction = pathDirection,
            aligned = aligned,
            captured = frames.size,
            prompt = prompt,
        )
        if (!waiting && aligned && direction != 0) {
            when (panoramaStep(sweep, step)) {
                PanoramaStep.CAPTURE -> if (speed <= 28f) {
                    lastShotEndsSweep = sweep >= PANORAMA_MAX_SWEEP
                    captureAt(delta)
                }
                PanoramaStep.FINISH -> finishSweep()
                PanoramaStep.WAIT -> Unit
            }
        }
    }

    private fun captureAt(heading: Float) {
        shotHeading = heading
        waiting = true
        capture()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

internal fun panoramaAngleDifference(angle: Float, reference: Float): Float =
    (angle - reference + 540f) % 360f - 180f

internal fun stitchPanorama(
    frames: List<PanoramaFrame>,
    orientation: Int,
    reverse: Boolean,
    focalToFrameWidth: Float,
): ByteArray {
    require(frames.size in 1..PANORAMA_FRAME_COUNT)
    if (frames.size == 1) return frames.single().jpeg
    // Keep memory bounded as a longer sweep retains more projected frames.
    val maximumEdge = (1800f * sqrt(minOf(1f, 6f / frames.size))).roundToInt()
    val ordered = if (reverse) frames.asReversed() else frames
    val bitmaps = ArrayList<Bitmap>(ordered.size)
    var projectedFocal = 0f
    try {
        ordered.forEach { (jpeg, _) ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > maximumEdge * 1.4f) {
                    inSampleSize *= 2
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
            val scale = minOf(1f, maximumEdge.toFloat() / maxOf(rotated.width, rotated.height))
            val bounded = try {
                if (scale < 1f) rotated.scale((rotated.width * scale).roundToInt(), (rotated.height * scale).roundToInt())
                else rotated
            } catch (error: Exception) {
                rotated.recycle()
                throw error
            }
            if (bounded !== rotated) rotated.recycle()
            try {
                projectedFocal = bounded.width * focalToFrameWidth
                bitmaps += projectCylinder(bounded, projectedFocal)
            } finally {
                bounded.recycle()
            }
        }
        val positions = mutableListOf(0 to 0)
        for (i in 1 until bitmaps.size) {
            val degrees = abs(ordered[i].heading - ordered[i - 1].heading)
            val expectedShift = Math.toRadians(degrees.toDouble()).toFloat() * projectedFocal
            val (x, y) = alignFrames(bitmaps[i - 1], bitmaps[i], expectedShift)
            val (previousX, previousY) = positions.last()
            positions += previousX + x to previousY + y
        }
        val top = positions.maxOf { it.second }
        val bottom = positions.indices.minOf { positions[it].second + bitmaps[it].height }
        require(bottom > top)
        val width = positions.last().first + bitmaps.last().width
        val height = bottom - top
        val rotated = orientation % 180 != 0
        val result = createBitmap(if (rotated) height else width, if (rotated) width else height,
            Bitmap.Config.ARGB_8888)
        try {
            // Draw directly into sensor orientation to avoid holding two full panoramas in memory.
            val canvas = Canvas(result)
            when (orientation) {
                90 -> canvas.translate(0f, width.toFloat())
                180 -> canvas.translate(width.toFloat(), height.toFloat())
                270 -> canvas.translate(height.toFloat(), 0f)
            }
            canvas.rotate(-orientation.toFloat())
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            bitmaps.forEachIndexed { index, frame ->
                val (x, y) = positions[index]
                if (index == 0) {
                    canvas.drawBitmap(frame, x.toFloat(), (y - top).toFloat(), paint)
                } else {
                    val overlap = positions[index - 1].first + bitmaps[index - 1].width - x
                    val seam = overlap * 0.30f
                    val blend = maxOf(12f, overlap * 0.40f)
                    val layer = canvas.saveLayer(x.toFloat(), 0f, (x + frame.width).toFloat(), height.toFloat(), null)
                    canvas.drawBitmap(frame, x.toFloat(), (y - top).toFloat(), paint)
                    val mask = Paint().apply {
                        shader = LinearGradient(x + seam, 0f, x + seam + blend, 0f, 0, -1, Shader.TileMode.CLAMP)
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                    }
                    canvas.drawRect(x.toFloat(), 0f, (x + frame.width).toFloat(), height.toFloat(), mask)
                    canvas.restoreToCount(layer)
                }
            }
            return ByteArrayOutputStream().also {
                check(result.compress(Bitmap.CompressFormat.JPEG, 93, it))
            }.toByteArray()
        } finally {
            result.recycle()
        }
    } finally {
        bitmaps.forEach(Bitmap::recycle)
    }
}

private fun projectCylinder(input: Bitmap, focal: Float): Bitmap {
    val cx = (input.width - 1) / 2f
    val cy = (input.height - 1) / 2f
    val edge = atan(cx / focal)
    val width = (2f * focal * edge).toInt().coerceAtLeast(2)
    val height = (2f * cy * cos(edge)).toInt().coerceAtLeast(2)
    val source = IntArray(input.width * input.height)
    input.getPixels(source, 0, input.width, 0, 0, input.width, input.height)
    val pixels = IntArray(width * height)
    for (x in 0 until width) {
        val theta = (x - (width - 1) / 2f) / focal
        val sourceX = (cx + focal * tan(theta)).roundToInt().coerceIn(0, input.width - 1)
        val inverseCosine = 1f / cos(theta)
        for (y in 0 until height) {
            val sourceY = (cy + (y - (height - 1) / 2f) * inverseCosine).roundToInt().coerceIn(0, input.height - 1)
            pixels[y * width + x] = source[sourceY * input.width + sourceX]
        }
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

private fun alignFrames(left: Bitmap, right: Bitmap, expectedShift: Float): Pair<Int, Int> {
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
    val (x, y) = findPanoramaOffset(luma(left), luma(right), width, height, expectedShift * width / left.width)
    return (x * left.width.toFloat() / width).roundToInt() to
        (y * left.height.toFloat() / height).roundToInt()
}

internal fun findPanoramaOffset(
    a: IntArray,
    b: IntArray,
    width: Int,
    height: Int,
    expectedShift: Float? = null,
): Pair<Int, Int> {
    var best = Float.POSITIVE_INFINITY
    var bestX = 0
    var bestY = 0
    val estimate = expectedShift?.coerceIn(width * 0.17f, width * 0.71f)
    val first = estimate?.let { maxOf(width / 8, (it - width * 0.16f).roundToInt()) } ?: width / 5
    val last = estimate?.let { minOf(width * 3 / 4, (it + width * 0.16f).roundToInt()) } ?: width * 7 / 10
    for (dx in first..last) {
        for (dy in -height / 9..height / 9) {
            var error = 0
            var energy = 0
            var count = 0
            for (y in height / 6 until height * 5 / 6 step 3) {
                for (x in dx + 2 until width - 2 step 3) {
                    val i = y * width + x
                    val j = (y - dy) * width + x - dx
                    val gx = a[i + 1] - a[i - 1]
                    val gy = a[i + width] - a[i - width]
                    val otherX = b[j + 1] - b[j - 1]
                    val otherY = b[j + width] - b[j - width]
                    error += abs(gx - otherX) + abs(gy - otherY)
                    energy += abs(gx) + abs(gy) + abs(otherX) + abs(otherY)
                    count++
                }
            }
            if (energy < count * 5) continue
            val score = error.toFloat() / energy + (estimate?.let { abs(dx - it) / width * 0.3f } ?: 0f)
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
