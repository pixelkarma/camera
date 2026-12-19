package com.pixelkarma.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Range
import kotlin.math.abs

internal data class Lens(
    val name: String,
    val deviceId: String,
    val characteristics: CameraCharacteristics,
    val initialZoom: Float = 1f,
    val nativeMagnification: Float = 1f,
    val physicalId: String? = null,
    val physicalCropSupported: Boolean = false,
    val physicalNames: Map<String, String> = emptyMap(),
) {
    val front = characteristics[CameraCharacteristics.LENS_FACING] ==
        CameraCharacteristics.LENS_FACING_FRONT
    val sensorOrientation = characteristics[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0
    val zoomRatios: Range<Float>? = if (Build.VERSION.SDK_INT >= 30 && physicalId == null) {
        characteristics[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]
    } else {
        null
    }
    val minZoom = zoomRatios?.lower ?: 1f
    val maxZoom = if (physicalId != null && !physicalCropSupported) 1f else zoomRatios?.upper
        ?: characteristics[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]
        ?: 1f
}

internal data class ZoomChoice(val lens: Lens, val zoom: Float) {
    val magnification: Float get() = zoom * lens.nativeMagnification
}

internal fun rearZoomChoices(lenses: List<Lens>): List<ZoomChoice> {
    val rear = lenses.filterNot { it.front }
    val normal = rear.firstOrNull() ?: return emptyList()
    val wide = rear.drop(1).map { ZoomChoice(it, it.initialZoom) }
        .filter { it.magnification < 0.95f }.minByOrNull { it.magnification }
    val center = ZoomChoice(normal, (1f / normal.nativeMagnification).coerceIn(normal.minZoom, normal.maxZoom))
    val longer = if (normal.maxZoom * normal.nativeMagnification >= 2f) normal else {
        rear.filter { it.nativeMagnification >= 1.15f }.minByOrNull { abs(it.nativeMagnification - 2f) } ?: normal
    }
    val longZoom = (2f / longer.nativeMagnification).coerceIn(longer.minZoom, longer.maxZoom)
    val high = ZoomChoice(longer, longZoom)
    return listOfNotNull(wide, center, high.takeIf { it.magnification > center.magnification })
}

internal fun findLenses(manager: CameraManager): List<Lens> {
    val devices = manager.cameraIdList.associateWith(manager::getCameraCharacteristics)
        .filterValues {
            it[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE
            ) == true
        }
    val rear = devices.entries.filter {
        it.value[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
    }
    val main = rear.firstOrNull { it.value.physicalCameraIds.isNotEmpty() } ?: rear.firstOrNull()
    val lenses = buildList {
        if (main != null) {
            val mainScale = opticalScale(main.value)
            val physical = main.value.physicalCameraIds.associateWith { id ->
                devices[id] ?: runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
            }
            fun magnification(properties: CameraCharacteristics): Float? =
                opticalScale(properties)?.let { scale -> mainScale?.let { scale / it } }

            val physicalNames = distinctLensNames(physical.mapValues { (id, properties) ->
                rearLensName(properties?.let(::magnification), id)
            })
            val standard = Lens("Normal", main.key, main.value, physicalNames = physicalNames)
            add(standard)
            if (standard.minZoom < 0.95f) {
                add(standard.copy(name = rearLensName(standard.minZoom, main.key), initialZoom = standard.minZoom))
            } else {
                val others = rear.filter { it.key != main.key }.map {
                    Lens(cameraDeviceName(it.key), it.key, it.value)
                }
                val hidden = physical.filterKeys { it !in devices }.mapNotNull { (id, properties) ->
                    properties?.let {
                        Lens(
                            cameraDeviceName(id), main.key, it, physicalId = id,
                            physicalCropSupported = main.value.availablePhysicalCameraRequestKeys
                                ?.contains(CaptureRequest.SCALER_CROP_REGION) == true,
                        )
                    }
                }
                (others + hidden).mapNotNull { lens ->
                    val ratio = magnification(lens.characteristics)
                    if (ratio != null && abs(ratio - 1f) >= 0.15f) {
                        lens.copy(
                            name = rearLensName(ratio, lens.physicalId ?: lens.deviceId),
                            nativeMagnification = ratio,
                        )
                    } else null
                }.forEach(::add)
            }
        }
        devices.entries.firstOrNull {
            it.value[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_FRONT
        }?.let { add(Lens("Face", it.key, it.value)) }
    }
    val names = distinctLensNames(lenses.associate { it.menuId to it.name })
    return lenses.map { lens ->
        lens.copy(name = names.getValue(lens.menuId))
    }
}

private val Lens.menuId: String get() = physicalId ?: if (initialZoom < 0.95f) "$deviceId:$initialZoom" else deviceId

internal fun cameraDeviceName(id: String): String = if (id.all(Char::isDigit)) "Camera $id" else id

internal fun rearLensName(ratio: Float?, id: String): String = when {
    ratio == null || !ratio.isFinite() || ratio <= 0f -> cameraDeviceName(id)
    ratio <= 0.70f -> "Ultra-Wide"
    ratio < 0.95f -> "Wide"
    ratio < 1.15f -> "Normal"
    else -> "Telephoto"
}

internal fun distinctLensNames(names: Map<String, String>): Map<String, String> {
    val counts = names.values.groupingBy { it }.eachCount()
    return names.mapValues { (id, name) -> if (counts.getValue(name) > 1) "$name ($id)" else name }
}

private fun opticalScale(characteristics: CameraCharacteristics): Float? {
    val focal = characteristics[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]
        ?.minOrNull() ?: return null
    val width = characteristics[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]?.width ?: return null
    return if (width > 0f) focal / width else null
}
