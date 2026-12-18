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
    private val onFrame: (PanoramaFrame, Int, PhotoFilter) -> Unit,
    private val onFinish: () -> Unit,
    private val onCancel: () -> Unit,
    private val onActiveChange: () -> Unit,
    private val failed: (String) -> Unit,
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor = manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val matrix = FloatArray(9)
    private var captured = 0
    private var lastCapturedHeading = 0f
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
        if (captured == 0 && !waiting) {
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
        endSweep()
        onCancel()
    }

    private fun endSweep() {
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
        captured = 0
        lastCapturedHeading = 0f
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
        if (captured == 0) {
            cancel()
            failed("Couldn’t capture the first panorama frame.")
        } else finishSweep()
    }

    fun add(jpeg: ByteArray, filter: PhotoFilter) {
        if (!active || !waiting) return
        onFrame(PanoramaFrame(jpeg, shotHeading), orientation, filter)
        lastCapturedHeading = shotHeading
        captured++
        waiting = false
        if (finishing || lastShotEndsSweep || captured >= PANORAMA_FRAME_COUNT) finishSweep()
    }

    private fun finishSweep() {
        val hasFrames = captured > 0
        endSweep()
        if (hasFrames) onFinish()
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
        if (captured == 0 && !waiting) {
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
        if (direction == 0 && abs(delta) >= 4f && captured > 0) direction = if (delta < 0) -1 else 1
        val elevation = pitch - startPitch
        val aligned = upright && abs(elevation) <= 4f
        val step = (delta - lastCapturedHeading) * direction
        val pathDirection = if (direction == 0) 1 else direction
        val sweep = delta * pathDirection
        val prompt = when {
            !upright -> "Hold the phone upright"
            !aligned -> if (elevation > 0) "Lower the arrow to the line" else "Raise the arrow to the line"
            captured == 0 -> "Hold still for the first frame"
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
            captured = captured,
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

internal class PanoramaStitcher(
    val orientation: Int,
    private val focalRatio: Float,
    private val filter: PhotoFilter,
) {
    private data class PositionedFrame(val bitmap: Bitmap, val x: Int, val y: Int)

    private val frames = ArrayDeque<PositionedFrame>()
    private var lastHeading = 0f
    private var firstJpeg: ByteArray? = null
    private var maximumEdge = 1800

    fun append(frame: PanoramaFrame) {
        if (frames.size == 6) reduceResolution()
        val (bitmap, focal) = projectFrame(frame.jpeg)
        try {
            if (frames.isEmpty()) {
                frames.add(PositionedFrame(bitmap, 0, 0))
                firstJpeg = frame.jpeg
            } else {
                val movesLeft = frame.heading < lastHeading
                val previous = if (movesLeft) frames.first() else frames.last()
                val radians = Math.toRadians(abs(frame.heading - lastHeading).toDouble()).toFloat()
                if (movesLeft) {
                    val (x, y) = alignFrames(bitmap, previous.bitmap, radians * focal)
                    frames.addFirst(PositionedFrame(bitmap, previous.x - x, previous.y - y))
                } else {
                    val (x, y) = alignFrames(previous.bitmap, bitmap, radians * focal)
                    frames.addLast(PositionedFrame(bitmap, previous.x + x, previous.y + y))
                }
                firstJpeg = null
            }
        } catch (error: Exception) {
            bitmap.recycle()
            throw error
        }
        lastHeading = frame.heading
    }

    private fun reduceResolution() {
        // Longer sweeps keep more frames in memory. Keep the higher resolution for short sweeps.
        val scale = 1224f / maximumEdge
        frames.indices.forEach { index ->
            val (bitmap, x, y) = frames[index]
            val smaller = bitmap.scale((bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt())
            frames[index] = PositionedFrame(smaller, (x * scale).roundToInt(), (y * scale).roundToInt())
            if (smaller !== bitmap) bitmap.recycle()
        }
        maximumEdge = 1224
    }

    private fun projectFrame(jpeg: ByteArray): Pair<Bitmap, Float> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > maximumEdge * 1.4f) {
                inSampleSize *= 2
            }
        }
        var bitmap = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options))
        try {
            val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                Matrix().apply { setRotate(orientation.toFloat()) }, true)
            if (upright !== bitmap) {
                bitmap.recycle()
                bitmap = upright
            }
            val scale = maximumEdge.toFloat() / maxOf(bitmap.width, bitmap.height)
            if (scale < 1f) {
                val scaled = bitmap.scale((bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt())
                if (scaled !== bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                }
            }
            val focal = bitmap.width * focalRatio
            return projectCylinder(bitmap, focal) to focal
        } finally {
            bitmap.recycle()
        }
    }

    fun preview(): Bitmap = render(preview = true).also(filter::apply)

    fun jpeg(quality: JpegQuality): ByteArray {
        firstJpeg?.let { return processPhotoJpeg(it, filter = filter, quality = quality) }
        val result = render(preview = false)
        try {
            filter.apply(result)
            return ByteArrayOutputStream().also {
                check(result.compress(Bitmap.CompressFormat.JPEG, quality.compression ?: 93, it))
            }.toByteArray()
        } finally {
            result.recycle()
        }
    }

    private fun render(preview: Boolean): Bitmap {
        val left = frames.first().x
        val top = frames.maxOf { it.y }
        val bottom = frames.minOf { it.y + it.bitmap.height }
        val last = frames.last()
        val width = last.x + last.bitmap.width - left
        val height = bottom - top
        require(height > 0) { "Panorama frames have no common visible area" }
        val scale = if (preview) minOf(1f, 640f / width, 180f / height) else 1f
        val sideways = !preview && orientation % 180 != 0
        val result = createBitmap(
            ((if (sideways) height else width) * scale).roundToInt().coerceAtLeast(1),
            ((if (sideways) width else height) * scale).roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        try {
            val canvas = Canvas(result)
            if (!preview) {
                // Save in sensor orientation so the capture store can set EXIF orientation.
                when (orientation) {
                    90 -> canvas.translate(0f, width.toFloat())
                    180 -> canvas.translate(width.toFloat(), height.toFloat())
                    270 -> canvas.translate(height.toFloat(), 0f)
                }
                canvas.rotate(-orientation.toFloat())
            }
            canvas.scale(scale, scale)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            frames.forEachIndexed { index, frame ->
                val x = (frame.x - left).toFloat()
                val y = (frame.y - top).toFloat()
                if (index == 0) {
                    canvas.drawBitmap(frame.bitmap, x, y, paint)
                } else {
                    val previous = frames[index - 1]
                    val overlap = previous.x + previous.bitmap.width - frame.x
                    val seam = x + overlap * 0.30f
                    val blend = maxOf(12f, overlap * 0.40f)
                    val right = x + frame.bitmap.width
                    val layer = canvas.saveLayer(x, 0f, right, height.toFloat(), null)
                    canvas.drawBitmap(frame.bitmap, x, y, paint)
                    val mask = Paint().apply {
                        shader = LinearGradient(seam, 0f, seam + blend, 0f, 0, -1, Shader.TileMode.CLAMP)
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                    }
                    canvas.drawRect(x, 0f, right, height.toFloat(), mask)
                    canvas.restoreToCount(layer)
                }
            }
            return result
        } catch (error: Exception) {
            result.recycle()
            throw error
        }
    }

    fun close() {
        frames.forEach { it.bitmap.recycle() }
        frames.clear()
        firstJpeg = null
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
