package com.pixelkarma.camera

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Window
import android.view.WindowManager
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.abs

private const val GALLERY_DESTINATION = "gallery_destination"
private const val KEEP_AWAKE = "keep_awake"
private const val SHOW_STATUS_BAR = "show_status_bar"

internal fun Window.setCameraStatusBarVisible(visible: Boolean) {
    val controller = WindowCompat.getInsetsController(this, decorView)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controller.isAppearanceLightStatusBars = false
    val statusBar = WindowInsetsCompat.Type.statusBars()
    if (visible) controller.show(statusBar) else controller.hide(statusBar)
}

class CameraActivity : ComponentActivity() {
    private lateinit var camera: CameraSession
    private val settings by lazy { getSharedPreferences("camera", MODE_PRIVATE) }
    private var galleryDestination by mutableStateOf(GalleryDestination.IN_APP)
    private var keepAwake by mutableStateOf(true)
    private var showStatusBar by mutableStateOf(false)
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
        keepAwake = settings.getBoolean(KEEP_AWAKE, true)
        updateKeepAwakeFlag()
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        showStatusBar = settings.getBoolean(SHOW_STATUS_BAR, false)
        window.setCameraStatusBarVisible(showStatusBar)
        camera = CameraSession(this, settings) { deviceOrientation }
        val savedDestination = settings.getString(GALLERY_DESTINATION, null)
        galleryDestination = GalleryDestination.entries.firstOrNull { it.name == savedDestination }
            ?: GalleryDestination.IN_APP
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
                        keepAwake = keepAwake,
                        setKeepAwake = ::saveKeepAwake,
                        showStatusBar = showStatusBar,
                        setShowStatusBar = ::saveShowStatusBar,
                        galleryDestination = galleryDestination,
                        setGalleryDestination = ::saveGalleryDestination,
                        openInAndroidViewer = ::openInAndroidViewer,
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.setCameraStatusBarVisible(showStatusBar)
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

    private fun saveGalleryDestination(destination: GalleryDestination) {
        galleryDestination = destination
        settings.edit { putString(GALLERY_DESTINATION, destination.name) }
    }

    private fun saveKeepAwake(enabled: Boolean) {
        keepAwake = enabled
        updateKeepAwakeFlag()
        settings.edit { putBoolean(KEEP_AWAKE, enabled) }
    }

    private fun updateKeepAwakeFlag() {
        if (keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun saveShowStatusBar(visible: Boolean) {
        showStatusBar = visible
        window.setCameraStatusBarVisible(visible)
        settings.edit { putBoolean(SHOW_STATUS_BAR, visible) }
    }

    private fun openInAndroidViewer(capture: SavedCapture): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(capture.uri, capture.mimeType)
            capture.rawOriginal?.let { clipData = ClipData.newRawUri("RAW original", it) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (galleryDestination == GalleryDestination.PKGALLERY) setPackage("com.pixelkarma.pkgallery")
        }
        val opened = try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!opened) {
            val viewer = if (galleryDestination == GalleryDestination.PKGALLERY) "PkGallery" else "the Android viewer"
            Toast.makeText(this, "Couldn’t open $viewer. Opening the in-app gallery.", Toast.LENGTH_SHORT).show()
        }
        return opened
    }

    private fun startPendingRecording() {
        if (!recordAfterPermission || !resumed || camera.state != CameraState.READY) return
        recordAfterPermission = false
        camera.startVideo(withAudio = hasPermission(Manifest.permission.RECORD_AUDIO))
    }

    private fun hasPermission(permission: String): Boolean =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

}
