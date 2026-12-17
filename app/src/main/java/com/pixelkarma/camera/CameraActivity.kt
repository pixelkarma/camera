package com.pixelkarma.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.OrientationEventListener
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlin.math.abs

class CameraActivity : ComponentActivity() {
    private lateinit var camera: CameraSession
    private val settings by lazy { getSharedPreferences("camera", MODE_PRIVATE) }
    private var permitted by mutableStateOf(false)
    private var resumed = false
    private var recordAfterPermission = false
    private var deviceOrientation by mutableIntStateOf(0)
    private var levelTilt by mutableFloatStateOf(0f)
    private var levelMovementAt by mutableLongStateOf(0L)
    private var stableAngle: Int? = null
    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees != ORIENTATION_UNKNOWN) {
                    val nearest = (degrees + 45) / 90 * 90
                    deviceOrientation = nearest % 360
                    levelTilt = (degrees - nearest).toFloat()
                    val previous = stableAngle
                    if (previous == null) {
                        stableAngle = degrees
                    } else if (abs((degrees - previous + 540) % 360 - 180) >= 2) {
                        stableAngle = degrees
                        levelMovementAt = SystemClock.elapsedRealtime()
                    }
                }
            }
        }
    }

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permitted = granted
            settings.edit { putBoolean("asked_for_camera", true) }
            if (granted && resumed) camera.resume()
        }

    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            recordAfterPermission = true
            startPendingRecording()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        camera = CameraSession(this) { deviceOrientation }
        permitted = hasPermission(Manifest.permission.CAMERA)
        setContent {
            LaunchedEffect(camera.state) { startPendingRecording() }
            PkCameraTheme {
                if (permitted) {
                    CameraScreen(
                        camera = camera,
                        rotation = -deviceOrientation.toFloat(),
                        tilt = if (camera.level) levelTilt else 0f,
                        levelMovementAt = if (camera.level) levelMovementAt else 0L,
                        startVideo = ::requestVideo,
                    )
                } else {
                    PermissionScreen(-deviceOrientation.toFloat(), ::requestCamera)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        orientationListener.enable()
        permitted = hasPermission(Manifest.permission.CAMERA)
        if (permitted) camera.resume()
        startPendingRecording()
    }

    override fun onPause() {
        resumed = false
        orientationListener.disable()
        stableAngle = null
        levelMovementAt = 0L
        camera.pause()
        super.onPause()
    }

    override fun onDestroy() {
        camera.destroy()
        super.onDestroy()
    }

    private fun requestCamera() {
        if (settings.getBoolean("asked_for_camera", false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        ) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun requestVideo() {
        if (!camera.acceptsAudio) {
            camera.startVideo(withAudio = false)
        } else if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            camera.startVideo(withAudio = true)
        } else if (settings.getBoolean("asked_for_audio", false)) {
            camera.startVideo(withAudio = false)
        } else {
            settings.edit { putBoolean("asked_for_audio", true) }
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startPendingRecording() {
        if (!recordAfterPermission || !resumed || camera.state != CameraState.READY) return
        recordAfterPermission = false
        camera.startVideo(withAudio = hasPermission(Manifest.permission.RECORD_AUDIO))
    }

    private fun hasPermission(permission: String): Boolean =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

}
