package com.pixelkarma.camera

import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
internal fun CameraViewfinder(camera: CameraSession, showEffects: Boolean, updateLetterbox: Boolean) {
    val state = camera.state
    val live = showEffects && (state == CameraState.READY || state == CameraState.RECORDING ||
        state == CameraState.TAKING_PHOTO)
    val effects = ViewfinderEffects(
        peaking = live && camera.focusPeaking,
        zebraPercent = if (live && camera.zebra) camera.zebraThreshold else null,
        filter = if (live && state != CameraState.RECORDING && !camera.mode.video) camera.photoFilter else PhotoFilter.ORIGINAL,
    )
    var useSoftware by remember { mutableStateOf(Build.VERSION.SDK_INT < 33) }
    val renderer = if (Build.VERSION.SDK_INT >= 33) remember { GpuViewfinder() } else null
    ViewfinderLetterbox(camera, effects.filter, updateLetterbox)
    AndroidView(
        factory = { camera.previewView() },
        modifier = Modifier.fillMaxSize(),
        update = { view ->
            if (Build.VERSION.SDK_INT >= 33 && renderer != null && !useSoftware) {
                runCatching { renderer.update(view, effects) }.onFailure { error ->
                    Log.w("PkCamera", "Could not apply GPU viewfinder effects", error)
                    view.setRenderEffect(null)
                    useSoftware = true
                }
            }
        },
    )
    if (useSoftware && effects.enabled) SampledViewfinderOverlay(camera, effects)
}

@Composable
private fun ViewfinderLetterbox(camera: CameraSession, filter: PhotoFilter, updating: Boolean) {
    var backdrop by remember(camera) { mutableStateOf<ViewfinderAssistFrame?>(null) }
    LaunchedEffect(camera, filter, updating) {
        if (!updating) return@LaunchedEffect
        while (isActive) {
            if (camera.state == CameraState.READY || camera.state == CameraState.RECORDING) {
                backdrop = camera.sampleViewfinder(maximumEdge = 48, letterboxOnly = true)?.let { frame ->
                    try {
                        withContext(Dispatchers.Default) { frame.blurLetterbox(filter) }
                    } finally {
                        frame.bitmap.recycle()
                    }
                }?.takeIf(camera::isCurrentViewfinderFrame)
            }
            delay(180)
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val frame = backdrop ?: return@Canvas
        if (!camera.isCurrentViewfinderFrame(frame) ||
            frame.viewSize.width != size.width.roundToInt() || frame.viewSize.height != size.height.roundToInt()
        ) return@Canvas
        val bitmap = frame.bitmap
        val scale = max(size.width / bitmap.width, size.height / bitmap.height)
        val width = (bitmap.width * scale).roundToInt()
        val height = (bitmap.height * scale).roundToInt()
        val clip = frame.clip
        clipRect(clip.left.toFloat(), clip.top.toFloat(), clip.right.toFloat(), clip.bottom.toFloat(), ClipOp.Difference) {
            drawImage(
                image = bitmap.asImageBitmap(),
                dstOffset = IntOffset((size.width.roundToInt() - width) / 2, (size.height.roundToInt() - height) / 2),
                dstSize = IntSize(width, height),
                alpha = 0.45f,
            )
        }
    }
}

private fun ViewfinderAssistFrame.blurLetterbox(filter: PhotoFilter): ViewfinderAssistFrame {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    filter.apply(pixels)
    val blurred = IntArray(pixels.size) { 0xFF000000.toInt() }
    for (shift in listOf(16, 8, 0)) {
        val channel = IntArray(pixels.size) { pixels[it] ushr shift and 255 }
        val smoothed = boxBlur(channel, width, height, radius = 6)
        for (index in blurred.indices) blurred[index] = blurred[index] or (smoothed[index] shl shift)
    }
    return copy(bitmap = Bitmap.createBitmap(blurred, width, height, Bitmap.Config.ARGB_8888))
}

internal data class ViewfinderEffects(val peaking: Boolean, val zebraPercent: Int?, val filter: PhotoFilter) {
    val hasGuides: Boolean get() = peaking || zebraPercent != null
    val enabled: Boolean get() = hasGuides || filter != PhotoFilter.ORIGINAL
}

@Composable
private fun SampledViewfinderOverlay(camera: CameraSession, effects: ViewfinderEffects) {
    var overlay by remember(camera, effects) { mutableStateOf<ViewfinderAssistFrame?>(null) }
    LaunchedEffect(camera, effects) {
        while (isActive) {
            if (camera.state != CameraState.TAKING_PHOTO) {
                overlay = camera.sampleViewfinder(maximumEdge = 360)?.let { frame ->
                    try {
                        withContext(Dispatchers.Default) { frame.render(effects) }
                    } finally {
                        frame.bitmap.recycle()
                    }
                }?.takeIf(camera::isCurrentViewfinderFrame)
            }
            delay(42)
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val frame = overlay ?: return@Canvas
        if (!camera.isCurrentViewfinderFrame(frame) ||
            frame.viewSize.width != size.width.roundToInt() || frame.viewSize.height != size.height.roundToInt()
        ) return@Canvas
        val clip = frame.clip
        val placement = frame.placement
        clipRect(clip.left.toFloat(), clip.top.toFloat(), clip.right.toFloat(), clip.bottom.toFloat()) {
            drawImage(
                image = frame.bitmap.asImageBitmap(),
                dstOffset = IntOffset(placement.left, placement.top),
                dstSize = IntSize(placement.width(), placement.height()),
            )
        }
    }
}

internal data class ViewfinderAssistFrame(
    val bitmap: Bitmap,
    val placement: Rect,
    val clip: Rect,
    val viewSize: Size,
    val generation: Int,
) {
    fun render(effects: ViewfinderEffects): ViewfinderAssistFrame {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        if (effects.filter == PhotoFilter.ORIGINAL) {
            paintViewfinderHighlights(pixels, width, height, effects.peaking, effects.zebraPercent)
            return copy(bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888))
        }
        val marks = if (effects.hasGuides) pixels.copyOf().also {
            paintViewfinderHighlights(it, width, height, effects.peaking, effects.zebraPercent)
        } else null
        effects.filter.apply(pixels)
        val result = createBitmap(width, height)
        result.setPixels(pixels, 0, width, 0, 0, width, height)
        if (marks != null) {
            val guides = Bitmap.createBitmap(marks, width, height, Bitmap.Config.ARGB_8888)
            try {
                BitmapCanvas(result).drawBitmap(guides, 0f, 0f, null)
            } finally {
                guides.recycle()
            }
        }
        return copy(bitmap = result)
    }
}

internal const val PEAKING_COLOR = 0xF0FF366C.toInt()
internal const val ZEBRA_LIGHT = 0xA0FFFFFF.toInt()
internal const val ZEBRA_DARK = 0xA0101010.toInt()

internal fun paintViewfinderHighlights(
    pixels: IntArray,
    width: Int,
    height: Int,
    peaking: Boolean,
    zebraPercent: Int?,
) {
    val luma = IntArray(pixels.size) { index ->
        val pixel = pixels[index]
        val red = pixel shr 16 and 255
        val green = pixel shr 8 and 255
        val blue = pixel and 255
        (54 * red + 183 * green + 19 * blue) shr 8
    }
    val zebraThreshold = zebraLumaThreshold(zebraPercent)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val index = y * width + x
            val value = luma[index]
            val sharp = peaking && x in 1 until width - 1 && y in 1 until height - 1 &&
                isSharpEdge(value, luma[index - 1], luma[index + 1], luma[index - width], luma[index + width])
            pixels[index] = when {
                sharp -> PEAKING_COLOR
                value < zebraThreshold -> 0
                (x + y) / 4 % 2 == 0 -> ZEBRA_DARK
                else -> ZEBRA_LIGHT
            }
        }
    }
}

internal fun zebraLumaThreshold(percent: Int?): Int = percent?.let { (it * 255 + 99) / 100 } ?: 256

private fun isSharpEdge(center: Int, left: Int, right: Int, up: Int, down: Int): Boolean {
    // Require a strong gradient and a sharp change in slope, which rejects smooth transitions.
    val gradient = abs(left - right) + abs(up - down)
    val curvature = abs(4 * center - left - right - up - down)
    return gradient >= 42 && curvature >= 28
}
