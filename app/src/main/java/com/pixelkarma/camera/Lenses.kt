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
    return buildList {
        if (main != null) {
            val standard = Lens("Main", main.key, main.value)
            add(standard)
            if (standard.minZoom < 0.95f) {
                add(standard.copy(name = "Ultrawide", initialZoom = standard.minZoom))
            } else {
                val others = rear.filter { it.key != main.key }.map {
                    Lens("Rear", it.key, it.value)
                }
                val hidden = (main.value.physicalCameraIds - devices.keys).mapNotNull { id ->
                    runCatching { manager.getCameraCharacteristics(id) }.getOrNull()?.let {
                        Lens(
                            "Rear", main.key, it, physicalId = id,
                            physicalCropSupported = main.value.availablePhysicalCameraRequestKeys
                                ?.contains(CaptureRequest.SCALER_CROP_REGION) == true,
                        )
                    }
                }
                val mainRatio = opticalScale(main.value)
                (others + hidden).mapNotNull { lens ->
                    val magnification = opticalScale(lens.characteristics)?.let { angle ->
                        mainRatio?.let { angle / it }
                    }
                    magnification?.takeIf { abs(it - 1f) >= 0.15f }?.let {
                        lens.copy(
                            name = if (it < 1f) "Ultrawide" else "Telephoto",
                            nativeMagnification = it,
                        )
                    }
                }.distinctBy { it.name }.forEach(::add)
            }
        }
        devices.entries.firstOrNull {
            it.value[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_FRONT
        }?.let { add(Lens("Front", it.key, it.value)) }
    }
}

private fun opticalScale(characteristics: CameraCharacteristics): Float? {
    val focal = characteristics[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]
        ?.minOrNull() ?: return null
    val width = characteristics[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]?.width ?: return null
    return if (width > 0f) focal / width else null
}
