package com.pixelkarma.camera

import android.graphics.Bitmap
import android.graphics.Rect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ViewfinderAssistOverlay(camera: CameraSession) {
    val peaking = camera.focusPeaking
    val zebraPercent = if (camera.zebra) camera.zebraThreshold else null
    val previewVisible = camera.state == CameraState.READY || camera.state == CameraState.RECORDING ||
        camera.state == CameraState.TAKING_PHOTO
    if ((!peaking && zebraPercent == null) || !previewVisible) return

    var overlay by remember(camera, peaking, zebraPercent) { mutableStateOf<ViewfinderAssistFrame?>(null) }
    LaunchedEffect(camera, peaking, zebraPercent) {
        while (isActive) {
            if (camera.state != CameraState.TAKING_PHOTO) {
                overlay = camera.sampleViewfinder()?.let { frame ->
                    try {
                        withContext(Dispatchers.Default) { frame.highlight(peaking, zebraPercent) }
                    } finally {
                        frame.bitmap.recycle()
                    }
                }?.takeIf(camera::isCurrentViewfinderFrame)
            }
            delay(125)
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
    fun highlight(peaking: Boolean, zebraPercent: Int?): ViewfinderAssistFrame {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        paintViewfinderHighlights(pixels, width, height, peaking, zebraPercent)
        return copy(bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888))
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
    val zebraThreshold = zebraPercent?.let { (it * 255 + 99) / 100 } ?: 256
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

private fun isSharpEdge(center: Int, left: Int, right: Int, up: Int, down: Int): Boolean {
    // Require a strong gradient and a sharp change in slope, which rejects smooth transitions.
    val gradient = abs(left - right) + abs(up - down)
    val curvature = abs(4 * center - left - right - up - down)
    return gradient >= 42 && curvature >= 28
}
