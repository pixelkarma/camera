package com.pixelkarma.camera

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.OrientationEventListener
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.net.toUri

class CameraActivity : ComponentActivity() {
    private lateinit var camera: CameraSession
    private val settings by lazy { getSharedPreferences("camera", MODE_PRIVATE) }
    private var permitted by mutableStateOf(false)
    private var resumed = false
    private var recordAfterPermission = false
    private var deviceOrientation by mutableIntStateOf(0)
    private var levelTilt by mutableFloatStateOf(0f)
    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees != ORIENTATION_UNKNOWN) {
                    val nearest = (degrees + 45) / 90 * 90
                    deviceOrientation = nearest % 360
                    levelTilt = (degrees - nearest).toFloat()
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
        val lastCapture = settings.getString("last_uri", null)?.let { uri ->
            settings.getString("last_type", null)?.let { type ->
                SavedCapture(uri.toUri(), type)
            }
        }
        camera = CameraSession(this, lastCapture, { deviceOrientation }) { capture ->
            settings.edit {
                putString("last_uri", capture.uri.toString())
                putString("last_type", capture.mimeType)
            }
        }
        permitted = hasPermission(Manifest.permission.CAMERA)
        setContent {
            LaunchedEffect(camera.state) { startPendingRecording() }
            PkCameraTheme {
                if (permitted) {
                    CameraScreen(camera, -deviceOrientation.toFloat(), if (camera.level) levelTilt else 0f, ::requestVideo, ::openCapture)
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

    private fun openCapture(capture: SavedCapture) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(capture.uri, capture.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Open your gallery to view captures.", Toast.LENGTH_SHORT).show()
        }
    }
}
