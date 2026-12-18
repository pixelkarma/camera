package com.pixelkarma.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PhotoAspect(val label: String, val ratio: Float) {
    WIDE("16:9", 16f / 9), STANDARD("4:3", 4f / 3), SQUARE("1:1", 1f), XPAN("XPan", 65f / 24)
}

internal enum class GalleryDestination(val label: String) {
    IN_APP("In-app gallery"),
    ANDROID_DEFAULT("Android default"),
    PKGALLERY("PkGallery"),
}

internal enum class PhotoOutput(val label: String, val includesDng: Boolean) {
    JPEG("JPEG", includesDng = false),
    JPEG_AND_DNG("JPEG + DNG", includesDng = true),
    DNG("Single DNG", includesDng = true),
}

internal enum class JpegQuality(val label: String, val compression: Int?) {
    HIGH("High", null), MEDIUM("Medium", 85), SMALL("Small", 70)
}

internal data class VideoProfile(val size: Size, val fps: Int, val range: Range<Int>?) {
    val label: String get() = "${size.height}p · $fps fps"
}

internal fun Lens.videoProfiles(): List<VideoProfile> {
    val map = characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP] ?: return emptyList()
    val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && "video/avc" in it.supportedTypes }
        .mapNotNull { runCatching { it.getCapabilitiesForType("video/avc").videoCapabilities }.getOrNull() }
    val ranges = characteristics[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()
    val sizes = map.getOutputSizes(MediaRecorder::class.java).orEmpty()
    val standard = sizes.filter { it in listOf(Size(1280, 720), Size(1920, 1080), Size(3840, 2160)) }
        .ifEmpty { sizes.filter { it.width <= 1920 && it.height <= 1080 }.sortedByDescending { it.width }.take(1) }
    return standard.sortedBy { it.height }.flatMap { size ->
        val minDuration = map.getOutputMinFrameDuration(MediaRecorder::class.java, size)
        listOf(30, 60).mapNotNull { fps ->
            val range = ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
            val sensorSupports = (fps == 30 || range != null) &&
                (minDuration == 0L || minDuration * fps <= 1_020_000_000L)
            if (sensorSupports && encoders.any {
                    runCatching { it.areSizeAndRateSupported(size.width, size.height, fps.toDouble()) }.getOrDefault(false)
                }) VideoProfile(size, fps, range) else null
        }
    }
}

internal fun Lens.slowMotionProfile(): VideoProfile? {
    if (physicalId != null || characteristics[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]
            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO) != true
    ) return null
    val map = characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP] ?: return null
    return map.highSpeedVideoSizes.orEmpty()
        .filter { it.width <= 1920 && it.height <= 1080 }
        .flatMap { size ->
            map.getHighSpeedVideoFpsRangesFor(size).orEmpty()
                .filter { it.lower == it.upper && it.upper >= 120 }
                .map { VideoProfile(size, it.upper, it) }
        }.sortedWith(compareBy<VideoProfile> { it.fps }.thenByDescending { it.size.width })
        .firstOrNull()
}

internal fun preferredStillSize(sizes: Array<out Size>, aspect: PhotoAspect): Size {
    fun area(size: Size) = size.width.toLong() * size.height
    val largest = requireNotNull(sizes.maxByOrNull(::area))
    val matching = sizes.filter { abs(it.width.toFloat() / it.height - aspect.ratio) < 0.005f }
        .maxByOrNull(::area) ?: return largest
    val croppedArea = minOf(largest.width.toFloat(), largest.height * aspect.ratio) *
        minOf(largest.height.toFloat(), largest.width / aspect.ratio)
    // Prefer the camera's JPEG at this ratio if it preserves nearly all the pixels of a software crop.
    return if (area(matching) >= croppedArea * 0.95f) matching else largest
}

@Suppress("DEPRECATION")
internal fun processPhotoJpeg(
    jpeg: ByteArray,
    aspect: PhotoAspect? = null,
    filter: PhotoFilter = PhotoFilter.ORIGINAL,
    quality: JpegQuality = JpegQuality.HIGH,
): ByteArray {
    if (aspect == null && filter == PhotoFilter.ORIGINAL && quality.compression == null) return jpeg
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    val sourceRatio = bounds.outWidth.toFloat() / bounds.outHeight
    val target = aspect?.let { if (sourceRatio >= 1f) it.ratio else 1f / it.ratio } ?: sourceRatio
    val crop = abs(sourceRatio - target) >= 0.005f
    if (!crop && filter == PhotoFilter.ORIGINAL && quality.compression == null) return jpeg
    val options = if (filter != PhotoFilter.ORIGINAL) BitmapFactory.Options().apply {
        inMutable = true
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    } else null
    val bitmap = if (crop) {
        val width = minOf(bounds.outWidth, (bounds.outHeight * target).roundToInt())
        val height = minOf(bounds.outHeight, (bounds.outWidth / target).roundToInt())
        val left = (bounds.outWidth - width) / 2
        val top = (bounds.outHeight - height) / 2
        val decoder = if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(jpeg, 0, jpeg.size)
            else BitmapRegionDecoder.newInstance(jpeg, 0, jpeg.size, false)
        try {
            requireNotNull(decoder.decodeRegion(Rect(left, top, left + width, top + height), options))
        } finally {
            decoder.recycle()
        }
    } else requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options))
    val graded = try {
        if (filter == PhotoFilter.ORIGINAL || bitmap.isMutable) bitmap
        else requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, true))
    } finally {
        if (filter != PhotoFilter.ORIGINAL && !bitmap.isMutable) bitmap.recycle()
    }
    try {
        filter.apply(graded)
        return ByteArrayOutputStream().also {
            check(graded.compress(Bitmap.CompressFormat.JPEG, quality.compression ?: 96, it))
        }.toByteArray()
    } finally {
        graded.recycle()
    }
}
