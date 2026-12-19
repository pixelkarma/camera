package com.pixelkarma.camera

import android.annotation.SuppressLint
import android.app.Activity
import android.content.SharedPreferences
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.util.SizeF
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraExtensionSession
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.DngCreator
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.ExtensionSessionConfiguration
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.Image
import android.media.MediaRecorder
import android.media.MediaActionSound
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors
import java.util.concurrent.ForkJoinPool
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class CaptureMode(val label: String, val video: Boolean = false) {
    PHOTO("Photo"), VIDEO("Video", true), PORTRAIT("Portrait"), PANORAMA("Panorama"),
    TIME_LAPSE("Time-lapse", true), SLOW_MO("Slow-mo", true), NIGHT("Night");

    val extension: Int?
        get() {
            if (Build.VERSION.SDK_INT < 31) return null
            return when (this) {
                PORTRAIT -> CameraExtensionCharacteristics.EXTENSION_BOKEH
                NIGHT -> CameraExtensionCharacteristics.EXTENSION_NIGHT
                else -> null
            }
        }
}
internal enum class CameraState { LOADING, READY, TAKING_PHOTO, STARTING_VIDEO, RECORDING, ERROR }

internal class CameraSession(
    private val activity: Activity,
    private val settings: SharedPreferences,
    private val deviceOrientation: () -> Int,
) : TextureView.SurfaceTextureListener {
    private val manager = activity.getSystemService(CameraManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val photoIo = Executors.newFixedThreadPool(2)
    private val regularPhotos = RegularPhotoBacklog()
    private val cameraWorker = Executors.newSingleThreadExecutor()
    private val softwarePortrait = SoftwarePortrait(activity.assets)
    private val shutterSound = lazy { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    private val store = CaptureStore(activity.contentResolver)
    private var texture: TextureView? = null
    private var active = false
    private var destroyed = false
    private var reviewing = false
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var preview: Surface? = null
    private var previewSize: Size? = null
    private var reader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var repeating: CaptureRequest.Builder? = null
    private var recorder: MediaRecorder? = null
    private var pendingVideo: SavedCapture? = null
    @Volatile private var generation = 0
    private data class StillCapture(
        val orientation: Int, val aspect: PhotoAspect, val filter: PhotoFilter, val quality: JpegQuality,
    )
    private class RawCapture(val characteristics: CameraCharacteristics, val zoom: Float, val singleFile: Boolean) {
        var jpeg: ByteArray? = null
        var jpegTimestamp = 0L
        var image: Image? = null
        var result: TotalCaptureResult? = null
        var rawLost = false
    }
    private var stillCapture: StillCapture? = null
    private var rawCapture: RawCapture? = null
    private var photoTimeout: Runnable? = null
    private var extensionSession: CameraExtensionSession? = null
    private var highSpeed: CameraConstrainedHighSpeedCaptureSession? = null
    private var countdownTask: Runnable? = null
    private var meteringRegion: MeteringRectangle? = null
    private var flashDecision: Runnable? = null

    var flash by mutableStateOf(false)
        private set
    var timer by mutableIntStateOf(0)
        private set
    var countdown by mutableIntStateOf(0)
        private set
    var aspect by mutableStateOf(PhotoAspect.WIDE)
        private set
    var grid by mutableStateOf(false)
    var level by mutableStateOf(false)
    var focusPeaking by mutableStateOf(false)
    var zebra by mutableStateOf(false)
    var zebraThreshold by mutableIntStateOf(95)
    var photoFilter by mutableStateOf(PhotoFilter.ORIGINAL)
    var photoOutput by mutableStateOf(
        PhotoOutput.entries.firstOrNull { it.name == settings.getString("photo_output", null) } ?: PhotoOutput.JPEG,
    )
        private set
    var jpegQuality by mutableStateOf(
        JpegQuality.entries.firstOrNull { it.name == settings.getString("jpeg_quality", null) } ?: JpegQuality.HIGH,
    )
        private set
    private var rawRejected by mutableStateOf(emptySet<String>())
    private class FocusAttempt(var startFrame: Long? = null)

    private var focusAttempt: FocusAttempt? = null
    private var focusTimeout: Runnable? = null
    private var waitForFocus: (() -> Unit)? = null
    private var activePhysicalId by mutableStateOf<String?>(null)
    private var correctionMode: Int? = null
    var tapFocusStatus by mutableStateOf(TapFocusStatus.IDLE)
        private set

    var focusPoint by mutableStateOf<PointF?>(null)
        private set
    var focusLocked by mutableStateOf(false)
        private set
    var exposure by mutableIntStateOf(0)
        private set
    var videoProfiles by mutableStateOf(emptyList<VideoProfile>())
        private set
    var videoProfile by mutableStateOf<VideoProfile?>(null)
        private set
    private var slowMotion: VideoProfile? = null
    var supportedModes by mutableStateOf(listOf(CaptureMode.PHOTO, CaptureMode.VIDEO, CaptureMode.PORTRAIT, CaptureMode.TIME_LAPSE))
        private set
    private val nativePortraitRejected = mutableSetOf<String>()
    private var nativeExtensions by mutableStateOf(emptySet<CaptureMode>())
    private val nativeExtension: Int? get() = mode.extension?.takeIf { mode in nativeExtensions }
    var shutterPulse by mutableIntStateOf(0)
        private set

    private val panoramaProcessor = PanoramaProcessor(handler, store::savePhoto) { result ->
        result.onSuccess(::didSave).onFailure { error ->
            report("Couldn’t save the panorama. Try a slower sweep with more detail in the scene.", error)
        }
    }
    private val panorama = Panorama(activity, handler, { capturePhoto() }, ::captureOrientation,
        onFrame = ::processPanoramaFrame,
        onFinish = { panoramaProcessor.finish(jpegQuality) },
        onCancel = panoramaProcessor::cancel,
        onActiveChange = ::refreshRepeating,
        failed = ::reportPanoramaFailure,
    )
    val panoramaGuide: PanoramaGuide? get() = panorama.guide
    val panoramaPreview get() = panoramaProcessor.preview
    val panoramaActive: Boolean get() = panorama.active
    val panoramaFinishing: Boolean get() = panorama.finishing
    val panoramaSaving: Boolean get() = panoramaProcessor.saving
    val canQueuePhoto: Boolean get() = mode == CaptureMode.PHOTO && rawReader == null &&
        timer == 0 && state == CameraState.TAKING_PHOTO
    val rawAvailable: Boolean get() = mode == CaptureMode.PHOTO && lens?.rawSize() != null
    val focusAvailable: Boolean get() = nativeExtension == null && !panorama.active && highSpeed == null
    val zoomAvailable: Boolean get() = nativeExtension == null && mode != CaptureMode.PANORAMA && highSpeed == null
    val previewAspect: Float get() = when {
        state == CameraState.RECORDING || state == CameraState.STARTING_VIDEO || mode.video ->
            (if (mode == CaptureMode.SLOW_MO) slowMotion else videoProfile)?.size
                ?.let { it.width.toFloat() / it.height } ?: (16f / 9)
        mode == CaptureMode.PANORAMA -> PhotoAspect.STANDARD.ratio
        else -> aspect.ratio
    }

    private fun reportPanoramaFailure(text: String) {
        report(text)
    }

    private fun processPanoramaFrame(frame: PanoramaFrame, orientation: Int, filter: PhotoFilter) {
        val current = lens ?: return
        val focal = current.characteristics[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()
        val sensor = current.characteristics[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
        val frameWidth = sensor?.let { if (orientation % 180 == 0) it.width else it.height }
        val focalRatio = if (focal != null && frameWidth != null && frameWidth > 0f) {
            (focal * current.initialZoom / frameWidth).coerceIn(0.45f, 2.5f)
        } else 0.95f
        panoramaProcessor.add(frame, orientation, focalRatio, filter)
    }

    val hasFlash: Boolean get() = lens?.characteristics?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val canToggleFlash: Boolean get() = hasFlash && nativeExtension == null && mode != CaptureMode.PANORAMA &&
        (state == CameraState.READY || state == CameraState.RECORDING)
    val exposureRange get() = lens?.characteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
    val acceptsAudio get() = mode == CaptureMode.PHOTO || mode == CaptureMode.VIDEO

    var lenses by mutableStateOf(emptyList<Lens>())
        private set
    var lens by mutableStateOf<Lens?>(null)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    var mode by mutableStateOf(CaptureMode.PHOTO)
        private set
    var state by mutableStateOf(CameraState.LOADING)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var sessionCaptures by mutableStateOf(emptyList<SavedCapture>())
        private set
    val lastCapture: SavedCapture? get() = sessionCaptures.lastOrNull()
    var recordingStart by mutableLongStateOf(0L)
        private set

    val selectedLens: Lens?
        get() = lens?.let { current ->
            lenses.firstOrNull {
                it.deviceId == current.deviceId && it.physicalId == current.physicalId &&
                    if (zoom < 0.95f) it.initialZoom < 0.95f else it.initialZoom >= 0.95f
            } ?: current
        }

    val displayLens: String
        get() {
            val selected = selectedLens ?: return "Camera"
            val physical = activePhysicalId
            return if (!selected.front && selected.physicalId == null && physical != null) {
                selected.physicalNames[physical] ?: cameraDeviceName(physical)
            } else selected.name
        }

    // Focus also has a center action in the viewfinder controls.
    @SuppressLint("ClickableViewAccessibility")
    fun previewView(): TextureView = TextureView(activity).apply {
        texture = this
        surfaceTextureListener = this@CameraSession
        val pinch = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                updateZoom(zoom * detector.scaleFactor)
                return true
            }
        })
        pinch.isQuickScaleEnabled = false
        val taps = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent) = true
            override fun onSingleTapUp(event: MotionEvent): Boolean {
                focusAt(event.x, event.y, lock = false)
                return true
            }
            override fun onLongPress(event: MotionEvent) {
                focusAt(event.x, event.y, lock = !focusLocked)
            }
        })
        taps.setOnDoubleTapListener(null)
        var multiplePointers = false
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) multiplePointers = false
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !multiplePointers) {
                multiplePointers = true
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                taps.onTouchEvent(cancel)
                cancel.recycle()
            }
            pinch.onTouchEvent(event)
            if (!multiplePointers) taps.onTouchEvent(event)
            true
        }
        if (isAvailable) reopen()
    }

    fun resume() {
        if (active) return
        active = true
        runCatching { shutterSound.value }.onFailure { Log.w(TAG, "Could not preload shutter sound", it) }
        reopen()
    }

    fun pause() {
        active = false
        closeDevice()
    }

    fun setReviewingCaptures(open: Boolean) {
        if (reviewing == open) return
        reviewing = open
        if (open) closeDevice() else reopen()
    }

    fun deleteCapture(capture: SavedCapture, completed: (Boolean) -> Unit) {
        if (capture !in sessionCaptures) {
            completed(true)
            return
        }
        io.execute {
            val result = runCatching { store.discard(capture) }
            handler.post {
                result.onSuccess { sessionCaptures = sessionCaptures - capture }
                    .onFailure { Log.w(TAG, "Could not delete saved capture", it) }
                completed(result.isSuccess)
            }
        }
    }

    fun destroy() {
        destroyed = true
        pause()
        panoramaProcessor.close()
        if (shutterSound.isInitialized()) shutterSound.value.release()
        if (texture?.isAvailable != true) shutDownWorkers()
    }

    private fun shutDownWorkers() {
        if (cameraWorker.isShutdown) return
        cameraWorker.execute {
            io.execute { softwarePortrait.close() }
            io.shutdown()
            photoIo.shutdown()
        }
        cameraWorker.shutdown()
    }

    fun retry() {
        message = null
        reopen()
    }

    fun dismissMessage() { message = null }

    fun selectLens(next: Lens, requestedZoom: Float = next.initialZoom) {
        if (state != CameraState.READY && state != CameraState.ERROR) return
        cancelCountdown()
        panorama.cancel()
        val current = lens
        val previousMode = mode
        val previousProfile = videoProfile
        lens = next
        resetFocus()
        if (next != current) {
            refreshCapabilities(next)
        }
        if (mode !in supportedModes) mode = CaptureMode.PHOTO
        val sameCamera = state == CameraState.READY && next.deviceId == current?.deviceId &&
            next.physicalId == current.physicalId
        zoom = requestedZoom.coerceIn(next.minZoom, next.maxZoom)
        if (sameCamera) {
            val needsRaw = rawAvailable && photoOutput.includesDng
            if (mode == previousMode && nativeExtension == null && extensionSession == null &&
                (!mode.video || previousProfile == videoProfile) && ((rawReader != null) == needsRaw)
            ) {
                zoom = zoom.coerceAtLeast(minimumZoom(next))
                refreshRepeating()
            } else {
                configurePreview()
            }
        } else {
            reopen()
        }
    }

    fun selectMode(next: CaptureMode) {
        if ((state != CameraState.READY && state != CameraState.ERROR) || mode == next) return
        if (next !in supportedModes) return
        cancelCountdown()
        panorama.cancel()
        resetFocus()
        mode = next
        if (next == CaptureMode.PANORAMA) zoom = lens?.initialZoom ?: 1f
        if (camera == null) reopen() else configurePreview()
    }

    fun zoomPresets(): List<ZoomChoice> {
        val current = lens ?: return emptyList()
        if (!current.front && state != CameraState.RECORDING && state != CameraState.STARTING_VIDEO) {
            val choices = rearZoomChoices(lenses)
            if (choices.size > 1) return choices
        }
        val minimum = minimumZoom(current)
        val nativePresets = listOf(1f / current.nativeMagnification, 2f / current.nativeMagnification)
        val presets = (if (current.front) nativePresets else listOf(minimum) + nativePresets)
            .filter { it in minimum..current.maxZoom }
            .distinct().sorted()
        val factors = if (presets.size == 1 && current.maxZoom > minimum) presets + current.maxZoom else presets
        return factors.map { ZoomChoice(current, it) }
    }

    fun selectZoomPreset(choice: ZoomChoice) {
        if (choice.lens == lens) updateZoom(choice.zoom)
        else selectLens(choice.lens, choice.zoom)
    }

    fun updateZoom(requested: Float) {
        val current = lens ?: return
        if ((state != CameraState.READY && state != CameraState.RECORDING) ||
            !zoomAvailable
        ) return
        zoom = requested.coerceIn(minimumZoom(current), current.maxZoom)
        refreshRepeating()
    }

    // Logical RAW streams stay on the default physical camera, so ultrawide zoom is unavailable there.
    private fun minimumZoom(current: Lens): Float =
        if (rawReader != null) minOf(1f, current.maxZoom).coerceAtLeast(current.minZoom) else current.minZoom

    private fun Lens.rawSize(): Size? {
        if (physicalId != null || initialZoom < 0.95f || deviceId in rawRejected ||
            characteristics[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]
                ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) != true
        ) return null
        return characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            ?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull(Size::area)
    }

    fun choosePhotoOutput(output: PhotoOutput) {
        if ((state != CameraState.READY && state != CameraState.RECORDING) || output == photoOutput) return
        val needsRawStream = output.includesDng != photoOutput.includesDng
        photoOutput = output
        settings.edit { putString("photo_output", output.name) }
        if (state == CameraState.READY && rawAvailable && needsRawStream) {
            cancelCountdown()
            resetFocus()
            configurePreview()
        }
    }

    fun chooseJpegQuality(quality: JpegQuality) {
        jpegQuality = quality
        settings.edit { putString("jpeg_quality", quality.name) }
    }

    fun toggleFlash() {
        if (!canToggleFlash) return
        flash = !flash
        refreshRepeating()
    }

    fun chooseTimer(seconds: Int) {
        if (seconds !in listOf(0, 3, 10) || seconds == timer) return
        cancelCountdown()
        regularPhotos.clearWaiting()
        timer = seconds
    }

    fun setPhotoAspect(next: PhotoAspect) {
        if (state != CameraState.READY || panorama.active || aspect == next) return
        aspect = next
        if (!mode.video && mode != CaptureMode.PANORAMA) {
            resetFocus()
            configurePreview()
        }
    }

    fun chooseVideoProfile(next: VideoProfile) {
        if (state != CameraState.READY || next !in videoProfiles) return
        videoProfile = next
        if (mode.video) configurePreview()
    }

    fun adjustExposure(value: Int) {
        if (state != CameraState.READY) return
        val range = exposureRange ?: return
        exposure = range.clamp(value)
        refreshRepeating()
    }

    fun hideFocusIndicator() {
        if (focusLocked || state != CameraState.READY) return
        resumeContinuousFocus()
    }

    fun unlockFocus() {
        if (state != CameraState.READY) return
        exposure = 0
        resumeContinuousFocus()
    }

    fun cancelCountdown() {
        countdownTask?.let(handler::removeCallbacks)
        countdownTask = null
        countdown = 0
    }

    private fun refreshCapabilities(current: Lens) {
        val previous = videoProfile
        videoProfiles = current.videoProfiles()
        videoProfile = videoProfiles.firstOrNull { it.size == previous?.size && it.fps == previous.fps }
            ?: videoProfiles.firstOrNull { it.size.height == 720 && it.fps == 30 }
            ?: videoProfiles.firstOrNull()
        slowMotion = current.slowMotionProfile()
        nativeExtensions = if (Build.VERSION.SDK_INT >= 31 && current.physicalId == null && current.initialZoom == 1f) {
            runCatching {
                val info = manager.getCameraExtensionCharacteristics(current.deviceId)
                listOf(CaptureMode.PORTRAIT, CaptureMode.NIGHT).filter { candidate ->
                    val extension = requireNotNull(candidate.extension)
                    (candidate != CaptureMode.PORTRAIT || current.deviceId !in nativePortraitRejected) &&
                        extension in info.supportedExtensions &&
                        info.getExtensionSupportedSizes(extension, ImageFormat.JPEG).isNotEmpty() &&
                        info.getExtensionSupportedSizes(extension, SurfaceTexture::class.java).isNotEmpty()
                }.toSet()
            }.getOrDefault(emptySet())
        } else emptySet()
        supportedModes = buildList {
            add(CaptureMode.PHOTO)
            add(CaptureMode.PORTRAIT)
            if (videoProfiles.isNotEmpty()) {
                add(CaptureMode.VIDEO)
                add(CaptureMode.TIME_LAPSE)
            }
            if (slowMotion != null) add(CaptureMode.SLOW_MO)
            if (!current.front && panorama.available) add(CaptureMode.PANORAMA)
            addAll(nativeExtensions - CaptureMode.PORTRAIT)
        }
    }

    private fun resetFocus() {
        clearFocusAttempt()
        waitForFocus = null
        meteringRegion = null
        focusPoint = null
        focusLocked = false
        tapFocusStatus = TapFocusStatus.IDLE
        exposure = 0
    }

    private fun focusAt(x: Float, y: Float, lock: Boolean) {
        val current = lens ?: return
        val view = texture ?: return
        val builder = repeating ?: return
        val target = session ?: return
        if (state != CameraState.READY || !focusAvailable) return
        val size = previewSize ?: return
        val frame = previewFrame(view, current) ?: return
        if (abs(x - view.width / 2f) > frame.width / 2 || abs(y - view.height / 2f) > frame.height / 2) return
        val placement = previewPlacement(view, size, current) ?: return
        val horizontal = ((x - (view.width - placement.width) / 2) / placement.width).coerceIn(0f, 1f)
        val vertical = ((y - (view.height - placement.height) / 2) / placement.height).coerceIn(0f, 1f)
        val sensor = meteringSensor(current) ?: return
        val crop = if (current.zoomRatios == null && zoom > 1f) {
            val width = (sensor.width() / zoom).roundToInt().coerceAtLeast(1)
            val height = (sensor.height() / zoom).roundToInt().coerceAtLeast(1)
            MeteringArea(sensor.centerX() - width / 2, sensor.centerY() - height / 2, width, height)
        } else MeteringArea(sensor.left, sensor.top, sensor.width(), sensor.height())
        val area = previewMeteringArea(
            horizontal, vertical, current.front, current.sensorOrientation, crop, size.width.toFloat() / size.height,
        )
        view.cameraTick()
        val autofocus = supportsTapFocus(current)
        clearFocusAttempt()
        meteringRegion = MeteringRectangle(area.left, area.top, area.width, area.height, MeteringRectangle.METERING_WEIGHT_MAX)
        focusLocked = lock
        focusPoint = PointF(x / view.width, y / view.height)
        tapFocusStatus = if (autofocus) TapFocusStatus.SEARCHING else TapFocusStatus.EXPOSURE
        if (autofocus) {
            val attempt = FocusAttempt()
            focusAttempt = attempt
            val timeout = Runnable { finishFocusAttempt(attempt, focused = false) }
            focusTimeout = timeout
            try {
                applyControls(builder, video = mode.video)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                target.capture(builder.build(), null, handler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                target.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureStarted(
                        session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long,
                    ) {
                        if (focusAttempt === attempt) attempt.startFrame = frameNumber
                    }

                    override fun onCaptureCompleted(
                        session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
                    ) = checkFocusResult(result)

                    override fun onCaptureFailed(
                        session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure,
                    ) = finishFocusAttempt(attempt, focused = false)
                }, handler)
                handler.postDelayed(timeout, 1_250)
            } catch (error: Exception) {
                Log.w(TAG, "Could not trigger autofocus", error)
                finishFocusAttempt(attempt, focused = false)
            } finally {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
        }
        refreshRepeating()
    }

    private fun meteringSensor(current: Lens): Rect? {
        val properties = current.characteristics
        if (correctionMode == CaptureResult.DISTORTION_CORRECTION_MODE_OFF) {
            properties[CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE]?.let { return it }
        }
        return properties[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]
    }

    private fun supportsTapFocus(current: Lens): Boolean {
        val properties = current.characteristics
        if ((properties[CameraCharacteristics.CONTROL_MAX_REGIONS_AF] ?: 0) == 0 || !hasAutoFocus(current) ||
            properties[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE] == 0f
        ) return false
        // A logical camera can expose AF even when it has switched to a fixed-focus physical lens.
        val physicalId = activePhysicalId ?: return true
        val physical = runCatching { manager.getCameraCharacteristics(physicalId) }.getOrNull()
        return physical?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) != 0f
    }

    private val previewResults = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
        ) {
            if (session != this@CameraSession.session) return
            correctionMode = result[CaptureResult.DISTORTION_CORRECTION_MODE]
            val requestedZoom = if (Build.VERSION.SDK_INT >= 30) request[CaptureRequest.CONTROL_ZOOM_RATIO] else null
            if (requestedZoom == null || abs(requestedZoom - zoom) < 0.01f) {
                activePhysicalId = result[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]
            }
            checkFocusResult(result)
        }
    }

    private fun checkFocusResult(result: TotalCaptureResult) {
        val attempt = focusAttempt ?: return
        val start = attempt.startFrame ?: return
        if (result.frameNumber < start) return
        when (result[CaptureResult.CONTROL_AF_STATE]) {
            CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> finishFocusAttempt(attempt, focused = true)
            CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> finishFocusAttempt(attempt, focused = false)
        }
    }

    private fun finishFocusAttempt(attempt: FocusAttempt, focused: Boolean) {
        if (focusAttempt !== attempt) return
        clearFocusAttempt()
        tapFocusStatus = if (focused) TapFocusStatus.FOCUSED else TapFocusStatus.UNCONFIRMED
        val capture = waitForFocus
        waitForFocus = null
        capture?.invoke()
    }

    private fun clearFocusAttempt() {
        focusTimeout?.let(handler::removeCallbacks)
        focusTimeout = null
        focusAttempt = null
    }

    private fun resumeContinuousFocus() {
        val builder = repeating
        val target = session
        if (builder != null && target != null && tapFocusStatus != TapFocusStatus.EXPOSURE &&
            tapFocusStatus != TapFocusStatus.IDLE
        ) {
            try {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                target.capture(builder.build(), null, handler)
            } catch (error: Exception) {
                Log.w(TAG, "Could not cancel autofocus", error)
            } finally {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
        }
        clearFocusAttempt()
        meteringRegion = null
        focusPoint = null
        focusLocked = false
        tapFocusStatus = TapFocusStatus.IDLE
        refreshRepeating()
    }

    private fun refreshRepeating() {
        val builder = repeating ?: return
        val target = session ?: return
        runCatching {
            applyControls(builder, video = state == CameraState.RECORDING || mode.video)
            val request = builder.build()
            val fast = highSpeed
            if (fast != null) {
                fast.setRepeatingBurst(fast.createHighSpeedRequestList(request), null, handler)
            } else {
                target.setRepeatingRequest(request, previewResults, handler)
            }
        }.onFailure { Log.w(TAG, "Could not update camera controls", it) }
    }

    fun takePhoto() {
        if (mode == CaptureMode.PANORAMA) {
            if (panorama.active) {
                panorama.finish()
                return
            }
            if (panoramaSaving) return
        }
        if (mode == CaptureMode.PHOTO && rawReader == null && timer == 0 &&
            (state == CameraState.READY || canQueuePhoto)
        ) {
            if (regularPhotos.offer(captureOrientation(), capturing = state == CameraState.TAKING_PHOTO)) {
                takeNextQueuedPhoto()
            } else report("Finishing recent photos. Try again in a moment.")
            return
        }
        if (state != CameraState.READY || mode.video) return
        if (countdown > 0) {
            cancelCountdown()
            return
        }
        afterTimer {
            if (mode == CaptureMode.PANORAMA) panorama.start() else capturePhoto()
        }
    }

    private fun afterTimer(capture: () -> Unit) {
        if (timer == 0) {
            capture()
            return
        }
        countdown = timer
        val tick = object : Runnable {
            override fun run() {
                countdown--
                if (countdown == 0) {
                    countdownTask = null
                    capture()
                } else handler.postDelayed(this, 1_000)
            }
        }
        countdownTask = tick
        handler.postDelayed(tick, 1_000)
    }

    private fun takeNextQueuedPhoto() {
        if (mode != CaptureMode.PHOTO || timer != 0 || state != CameraState.READY) return
        regularPhotos.next()?.let(::capturePhoto)
    }

    private fun capturePhoto(orientation: Int = captureOrientation()) {
        if (state != CameraState.READY || mode.video) return
        if (mode == CaptureMode.PHOTO && !regularPhotos.canCapture()) {
            report("Finishing recent photos. Try again in a moment.")
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && extensionSession != null) {
            captureExtensionPhoto()
            return
        }
        val device = camera ?: return
        val captureSession = session ?: return
        val output = reader ?: return
        val current = lens ?: return
        beginPhoto(if (mode == CaptureMode.PANORAMA) panorama.orientation else orientation)
        if (rawReader != null) rawCapture = RawCapture(current.characteristics, zoom, photoOutput == PhotoOutput.DNG)
        val capture = {
            if (hasFlash && flash && mode != CaptureMode.PANORAMA &&
                current.characteristics[CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES]?.contains(flashAeMode()) == true
            ) {
                prepareFlash(captureSession) { submitPhoto(device, current, captureSession, output) }
            } else submitPhoto(device, current, captureSession, output)
        }
        if (focusAttempt != null) waitForFocus = capture else capture()
    }

    private fun flashAeMode(): Int = if (flash) CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
        else CaptureRequest.CONTROL_AE_MODE_ON

    private fun beginPhoto(orientation: Int) {
        stillCapture = StillCapture(orientation, aspect, photoFilter, jpegQuality)
        state = CameraState.TAKING_PHOTO
        val token = generation
        val timeout = Runnable {
            if (generation == token && state == CameraState.TAKING_PHOTO) {
                if (finishRawPhoto(allowJpegOnly = true)) return@Runnable
                if (mode == CaptureMode.PANORAMA) panorama.frameFailed()
                configurePreview()
                report("The camera didn’t finish taking the photo.")
            }
        }
        photoTimeout = timeout
        handler.postDelayed(timeout, if (nativeExtension != null) 20_000 else 8_000)
    }

    private fun clearPhoto() {
        stillCapture = null
        rawCapture?.image?.close()
        rawCapture = null
        photoTimeout?.let(handler::removeCallbacks)
        photoTimeout = null
    }

    private fun hasAutoFocus(current: Lens): Boolean =
        current.characteristics[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
            ?.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) == true

    private fun prepareFlash(target: CameraCaptureSession, capture: () -> Unit) {
        val builder = repeating
        if (builder == null || focusLocked) {
            capture()
            return
        }
        val token = generation
        val finish = Runnable {
            if (token == generation && flashDecision != null) {
                flashDecision?.let(handler::removeCallbacks)
                flashDecision = null
                refreshRepeating()
                capture()
            }
        }
        flashDecision = finish
        var sawPrecapture = false
        var completed = 0
        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
            ) {
                val ae = result[CaptureResult.CONTROL_AE_STATE]
                if (ae == CaptureResult.CONTROL_AE_STATE_PRECAPTURE) sawPrecapture = true
                completed++
                if (ae != CaptureResult.CONTROL_AE_STATE_PRECAPTURE &&
                    (sawPrecapture || completed > 4 && ae == CaptureResult.CONTROL_AE_STATE_CONVERGED)
                ) finish.run()
            }
        }
        try {
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
            val request = builder.build()
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
            target.capture(request, callback, handler)
            target.setRepeatingRequest(builder.build(), callback, handler)
            handler.postDelayed(finish, 900)
        } catch (error: Exception) {
            Log.w(TAG, "Could not meter the flash", error)
            finish.run()
        }
    }

    @RequiresApi(31)
    private fun configureExtension(device: CameraDevice) {
        val current = lens ?: return
        val kind = requireNotNull(nativeExtension)
        val info = manager.getCameraExtensionCharacteristics(current.deviceId)
        val jpeg = requireNotNull(info.getExtensionSupportedSizes(kind, ImageFormat.JPEG).maxByOrNull(Size::area))
        val size = choosePreviewSize(info.getExtensionSupportedSizes(kind, SurfaceTexture::class.java).toTypedArray(), jpeg)
        val output = ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.JPEG, 2)
        reader = output
        output.setOnImageAvailableListener(::onImage, handler)
        val surface = createPreviewSurface(size)
        val token = generation
        val executor = activity.mainExecutor
        fun openFailed(error: Exception? = null) {
            if (!fallBackToSoftwarePortrait(error)) {
                closeStreams()
                fail("This camera mode couldn’t start on the selected lens.", error)
            }
        }
        val callback = object : CameraExtensionSession.StateCallback() {
            override fun onConfigured(configured: CameraExtensionSession) {
                if (token != generation || !active) {
                    closeOnWorker(configured::close)
                    return
                }
                extensionSession = configured
                cameraOperation(token, ::openFailed) {
                    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(surface)
                    }.build()
                    configured.setRepeatingRequest(request, executor, object : CameraExtensionSession.ExtensionCaptureCallback() {})
                    handler.post { if (token == generation) state = CameraState.READY }
                }
            }
            override fun onConfigureFailed(configured: CameraExtensionSession) {
                closeOnWorker(configured::close)
                if (token == generation) openFailed()
            }
        }
        val configuration = ExtensionSessionConfiguration(
            kind, listOf(OutputConfiguration(surface), OutputConfiguration(output.surface)), executor, callback,
        )
        cameraOperation(token, ::openFailed) { device.createExtensionSession(configuration) }
    }

    @RequiresApi(31)
    private fun captureExtensionPhoto() {
        val target = extensionSession ?: return
        val device = camera ?: return
        val output = reader ?: return
        val current = lens ?: return
        val extension = nativeExtension ?: return
        val token = generation
        beginPhoto(captureOrientation())
        fun failed(error: Exception? = null) {
            if (token != generation || state != CameraState.TAKING_PHOTO) return
            clearPhoto()
            if (fallBackToSoftwarePortrait(error)) {
                report("Portrait switched to software. Tap the shutter again.")
            } else {
                state = CameraState.READY
                report("Couldn’t take the photo.", error)
            }
        }
        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            builder.addTarget(output.surface)
            if (Build.VERSION.SDK_INT >= 33 && CaptureRequest.JPEG_ORIENTATION in
                manager.getCameraExtensionCharacteristics(current.deviceId).getAvailableCaptureRequestKeys(extension)
            ) builder.set(CaptureRequest.JPEG_ORIENTATION, 0)
            target.capture(builder.build(), activity.mainExecutor, object : CameraExtensionSession.ExtensionCaptureCallback() {
                override fun onCaptureStarted(session: CameraExtensionSession, request: CaptureRequest, timestamp: Long) {
                    if (token == generation) playShutterFeedback()
                }
                override fun onCaptureFailed(session: CameraExtensionSession, request: CaptureRequest) = failed()
                override fun onCaptureSequenceAborted(session: CameraExtensionSession, sequenceId: Int) = failed()
            })
        } catch (error: Exception) {
            failed(error)
        }
    }

    private fun submitPhoto(device: CameraDevice, current: Lens, captureSession: CameraCaptureSession, output: ImageReader) {
        val attempt = photoTimeout ?: return
        val rawSurface = rawReader?.surface
        try {
            val request = captureBuilder(device, current, CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(output.surface)
                rawSurface?.let(::addTarget)
                applyControls(this, video = false)
                // Encode in sensor orientation so we can write the display rotation ourselves.
                set(CaptureRequest.JPEG_ORIENTATION, 0)
                if (hasFlash && flash &&
                    current.characteristics[CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES]
                        ?.contains(CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH) != true &&
                    mode != CaptureMode.PANORAMA
                ) set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
            }.build()
            captureSession.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(
                    session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long,
                ) {
                    if (session == this@CameraSession.session && photoTimeout === attempt &&
                        (mode != CaptureMode.PANORAMA || panoramaGuide?.captured == 0)
                    ) playShutterFeedback()
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure,
                ) {
                    if (!failure.wasImageCaptured()) photoFailed(session, attempt)
                    else rawBufferLost(session, attempt)
                }

                override fun onCaptureCompleted(
                    session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
                ) {
                    if (session != this@CameraSession.session || photoTimeout !== attempt) return
                    rawCapture?.let {
                        it.result = result
                        finishRawPhoto()
                    }
                }

                override fun onCaptureSequenceAborted(session: CameraCaptureSession, sequenceId: Int) =
                    photoFailed(session, attempt)

                override fun onCaptureBufferLost(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    target: Surface,
                    frameNumber: Long,
                ) {
                    if (target == rawSurface) rawBufferLost(session, attempt) else photoFailed(session, attempt)
                }
            }, handler)
        } catch (error: Exception) {
            clearPhoto()
            state = CameraState.READY
            if (mode == CaptureMode.PANORAMA) panorama.frameFailed()
            else {
                report("Couldn’t take the photo.", error)
                takeNextQueuedPhoto()
            }
        }
    }

    private fun rawBufferLost(captureSession: CameraCaptureSession, attempt: Runnable) {
        if (captureSession != session || photoTimeout !== attempt) return
        rawCapture?.let {
            if (it.singleFile) {
                photoFailed(captureSession, attempt)
                return
            }
            it.rawLost = true
            finishRawPhoto()
        }
    }

    private fun playShutterFeedback() {
        if (destroyed || state != CameraState.TAKING_PHOTO) return
        shutterPulse++
        texture?.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS,
        )
        runCatching { shutterSound.value.play(MediaActionSound.SHUTTER_CLICK) }
            .onFailure { Log.w(TAG, "Could not play shutter sound", it) }
    }

    private fun photoFailed(captureSession: CameraCaptureSession, attempt: Runnable) {
        if (captureSession != session || photoTimeout !== attempt || state != CameraState.TAKING_PHOTO) return
        clearPhoto()
        state = CameraState.READY
        if (mode == CaptureMode.PANORAMA) panorama.frameFailed()
        else {
            report("Couldn’t take the photo.")
            takeNextQueuedPhoto()
        }
    }

    fun startVideo(withAudio: Boolean) {
        if (state != CameraState.READY || (!mode.video && mode != CaptureMode.PHOTO)) return
        if (countdown > 0) {
            cancelCountdown()
            return
        }
        afterTimer { recordVideo(withAudio) }
    }

    private fun recordVideo(withAudio: Boolean) {
        if (state != CameraState.READY) return
        val profile = if (mode == CaptureMode.SLOW_MO) slowMotion else videoProfile
        val speed = mode == CaptureMode.SLOW_MO
        val lapse = mode == CaptureMode.TIME_LAPSE
        val audio = withAudio && acceptsAudio
        val device = camera ?: return
        val current = lens ?: return
        if (profile == null) {
            report("Video is unavailable on this lens.")
            return
        }
        val videoSize = profile.size
        state = CameraState.STARTING_VIDEO
        closeStreams()
        val token = generation
        val orientation = captureOrientation()
        fun prepareFailed(error: Exception) {
            finishRecording(save = false, restorePreview = true)
            report("Couldn’t start recording.", error)
        }
        try {
            val capture = store.create(video = true)
            pendingVideo = capture
            val mediaRecorder = newRecorder()
            recorder = mediaRecorder
            mediaRecorder.setOnErrorListener { source, _, _ ->
                if (source == recorder) {
                    finishRecording(save = false, restorePreview = true)
                    report("Recording ended before the video could be saved.")
                }
            }
            cameraOperation(token, ::prepareFailed) {
                val output = requireNotNull(activity.contentResolver.openFileDescriptor(capture.uri, "w"))
                output.use { descriptor ->
                    mediaRecorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
                    if (audio) mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                    mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    mediaRecorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                    mediaRecorder.setVideoSize(videoSize.width, videoSize.height)
                    val playbackFps = if (speed || lapse) 30 else profile.fps
                    if (speed) mediaRecorder.setCaptureRate(profile.fps.toDouble())
                    if (lapse) mediaRecorder.setCaptureRate(2.0)
                    mediaRecorder.setVideoFrameRate(playbackFps)
                    mediaRecorder.setVideoEncodingBitRate(
                        (videoSize.area() * playbackFps / 5).toInt().coerceIn(4_000_000, 45_000_000),
                    )
                    if (audio) {
                        mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        mediaRecorder.setAudioSamplingRate(48_000)
                        mediaRecorder.setAudioEncodingBitRate(128_000)
                    }
                    mediaRecorder.setOrientationHint(orientation)
                    mediaRecorder.setOutputFile(descriptor.fileDescriptor)
                    mediaRecorder.prepare()
                }
                val recorderSurface = mediaRecorder.surface
                handler.post configured@{
                    if (token != generation) return@configured
                    try {
                        configure(
                            device, current, videoSize, listOf(recorderSurface), CameraDevice.TEMPLATE_RECORD,
                            "Couldn’t start recording.", profile = profile, constrained = speed,
                            onFailure = { finishRecording(save = false, restorePreview = true) },
                        ) {
                            cameraOperation(token, ::prepareFailed) {
                                mediaRecorder.start()
                                val started = SystemClock.elapsedRealtime()
                                handler.post recordingStarted@{
                                    if (token != generation) return@recordingStarted
                                    recordingStart = started
                                    state = CameraState.RECORDING
                                }
                            }
                        }
                    } catch (error: Exception) {
                        prepareFailed(error)
                    }
                }
            }
        } catch (error: Exception) {
            prepareFailed(error)
        }
    }

    fun stopVideo() {
        if (state != CameraState.RECORDING) return
        finishRecording(save = true, restorePreview = true)
    }

    private fun finishRecording(save: Boolean, restorePreview: Boolean) {
        val mediaRecorder = recorder
        val capture = pendingVideo
        recorder = null
        pendingVideo = null
        if (mediaRecorder == null) {
            if (capture != null) disposeVideo(capture, publish = false)
            if (restorePreview) configurePreview()
            return
        }
        val shouldStop = save && state == CameraState.RECORDING
        state = CameraState.LOADING
        val close = detachStreams()
        val token = generation
        closeOnWorker {
            // Stop the encoder before closing its camera session so valid frames can still reach it.
            val saved = shouldStop && runCatching(mediaRecorder::stop)
                .onFailure { error -> handler.post { report("The video was too short or couldn’t be saved.", error) } }
                .isSuccess
            close?.invoke()
            runCatching(mediaRecorder::release).onFailure { Log.w(TAG, "Could not release recorder", it) }
            if (capture != null) disposeVideo(capture, publish = saved)
            if (restorePreview) handler.post {
                if (token == generation && active && !reviewing) configurePreview()
            }
        }
    }

    private fun disposeVideo(capture: SavedCapture, publish: Boolean) {
        io.execute {
            val result = runCatching {
                if (publish) store.saveVideo(capture) else {
                    store.discard(capture)
                    null
                }
            }
            handler.post {
                result.onSuccess { saved -> if (saved != null) didSave(saved) }
                    .onFailure { report("Couldn’t save the video.", it) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(activity) else MediaRecorder()

    @SuppressLint("MissingPermission")
    private fun reopen() {
        if (!active || reviewing || texture?.isAvailable != true) return
        closeDevice()
        state = CameraState.LOADING
        try {
            if (lenses.isEmpty()) lenses = findLenses(manager)
            val current = lens ?: lenses.firstOrNull()
            if (current == null) {
                fail("No usable camera found.")
                return
            }
            if (lens == null || videoProfiles.isEmpty()) refreshCapabilities(current)
            lens = current
            if (mode !in supportedModes) mode = CaptureMode.PHOTO
            val token = generation
            val callback = object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (token != generation || !active) {
                        closeOnWorker(device::close)
                        return
                    }
                    camera = device
                    configurePreview()
                }

                override fun onDisconnected(device: CameraDevice) = lostCamera(device)
                override fun onError(device: CameraDevice, error: Int) = lostCamera(device)

                private fun lostCamera(device: CameraDevice) {
                    val isCurrentCamera = device == camera
                    if (isCurrentCamera || token == generation) {
                        closeDevice()
                        fail("The camera is unavailable.")
                    }
                    if (!isCurrentCamera) closeOnWorker(device::close)
                }
            }
            cameraOperation(token, { fail("Couldn’t open the camera.", it) }) {
                manager.openCamera(current.deviceId, callback, handler)
            }
        } catch (error: Exception) {
            fail("Couldn’t open the camera.", error)
        }
    }

    private fun configurePreview() {
        closeStreams()
        val device = camera ?: return
        val current = lens ?: return
        state = CameraState.LOADING
        val rawSize = if (mode == CaptureMode.PHOTO && photoOutput.includesDng) current.rawSize() else null
        fun fallBackToJpeg(): Boolean {
            if (rawSize == null) return false
            rawRejected = rawRejected + current.deviceId
            configurePreview()
            return true
        }
        try {
            val map = requireNotNull(current.characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP])
            if (Build.VERSION.SDK_INT >= 31 && nativeExtension != null) {
                configureExtension(device)
                return
            }
            val extraOutputs: List<Surface>
            val targetSize: Size
            if (!mode.video) {
                val sizes = map.getOutputSizes(ImageFormat.JPEG).orEmpty()
                val jpeg = when (mode) {
                    CaptureMode.PANORAMA -> sizes.filter { it.width <= 4096 }.maxByOrNull(Size::area)
                        ?: requireNotNull(sizes.minByOrNull(Size::area))
                    CaptureMode.PHOTO -> preferredStillSize(sizes, aspect)
                    else -> requireNotNull(sizes.maxByOrNull(Size::area))
                }
                val output = ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.JPEG, 2)
                reader = output
                output.setOnImageAvailableListener(::onImage, handler)
                extraOutputs = if (rawSize == null) listOf(output.surface) else {
                    val raw = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
                    rawReader = raw
                    raw.setOnImageAvailableListener(::onRawImage, handler)
                    zoom = zoom.coerceAtLeast(minimumZoom(current))
                    listOf(output.surface, raw.surface)
                }
                targetSize = jpeg
            } else {
                extraOutputs = emptyList()
                targetSize = (if (mode == CaptureMode.SLOW_MO) slowMotion else videoProfile)?.size
                    ?: Size(1280, 720)
            }
            configure(device, current, targetSize, extraOutputs, CameraDevice.TEMPLATE_PREVIEW,
                if (rawSize == null) "This lens couldn’t start in the selected mode."
                else "RAW is unavailable on this lens. Saving JPEG instead.",
                onFailure = {
                    if (!fallBackToJpeg()) {
                        closeStreams()
                        state = CameraState.ERROR
                    }
                },
            ) {
                state = CameraState.READY
            }
        } catch (error: Exception) {
            if (fallBackToJpeg()) {
                report("RAW is unavailable on this lens. Saving JPEG instead.", error)
            } else if (!fallBackToSoftwarePortrait(error)) {
                closeStreams()
                fail("Couldn’t prepare the camera preview.", error)
            }
        }
    }

    private fun fallBackToSoftwarePortrait(error: Exception?): Boolean {
        if (mode != CaptureMode.PORTRAIT || nativeExtension == null) return false
        if (error != null) Log.w(TAG, "Native Portrait was unavailable", error)
        lens?.deviceId?.let { nativePortraitRejected.add(it) }
        nativeExtensions = nativeExtensions - CaptureMode.PORTRAIT
        configurePreview()
        return true
    }

    private fun configure(
        device: CameraDevice,
        current: Lens,
        targetSize: Size,
        extraOutputs: List<Surface>,
        template: Int,
        errorMessage: String,
        profile: VideoProfile? = null,
        constrained: Boolean = false,
        onFailure: () -> Unit,
        onReady: () -> Unit,
    ) {
        val sizes = current.characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            ?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        val size = if (constrained) targetSize else choosePreviewSize(sizes, targetSize)
        val surface = createPreviewSurface(size)
        val outputs = listOf(surface) + extraOutputs
        val video = template == CameraDevice.TEMPLATE_RECORD
        val token = generation
        val configuration = SessionConfiguration(
            if (constrained) SessionConfiguration.SESSION_HIGH_SPEED else SessionConfiguration.SESSION_REGULAR,
            outputs.map { output ->
                OutputConfiguration(output).apply { current.physicalId?.let(::setPhysicalCameraId) }
            },
            activity.mainExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (token != generation || !active) {
                        closeOnWorker(configured::close)
                        return
                    }
                    session = configured
                    try {
                        val builder = captureBuilder(device, current, template).apply {
                            addTarget(surface)
                            if (video) extraOutputs.forEach(::addTarget)
                            applyControls(this, video = video || mode.video)
                            profile?.range?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                        }
                        repeating = builder
                        val fast = if (constrained) configured as CameraConstrainedHighSpeedCaptureSession else null
                        highSpeed = fast
                        val request = builder.build()
                        cameraOperation(token, { error ->
                            onFailure()
                            report(errorMessage, error)
                        }) {
                            if (fast != null) {
                                fast.setRepeatingBurst(fast.createHighSpeedRequestList(request), null, handler)
                            } else {
                                configured.setRepeatingRequest(request, previewResults, handler)
                            }
                            handler.post { if (token == generation && active) onReady() }
                        }
                    } catch (error: Exception) {
                        onFailure()
                        report(errorMessage, error)
                    }
                }

                override fun onConfigureFailed(configured: CameraCaptureSession) {
                    closeOnWorker(configured::close)
                    if (token == generation) {
                        onFailure()
                        report(errorMessage)
                    }
                }
            },
        )
        cameraOperation(token, { error ->
            onFailure()
            report(errorMessage, error)
        }) { device.createCaptureSession(configuration) }
    }

    private fun captureBuilder(device: CameraDevice, lens: Lens, template: Int): CaptureRequest.Builder {
        val physicalId = lens.physicalId
        return if (physicalId != null && lens.physicalCropSupported) {
            device.createCaptureRequest(template, setOf(physicalId))
        } else {
            device.createCaptureRequest(template)
        }
    }

    private fun applyControls(builder: CaptureRequest.Builder, video: Boolean) {
        val current = lens ?: return
        val focus = if (video) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        val focusRegion = meteringRegion?.takeIf {
            tapFocusStatus != TapFocusStatus.IDLE && tapFocusStatus != TapFocusStatus.EXPOSURE
        }
        if (focusRegion != null && hasAutoFocus(current)) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
        } else if (current.characteristics[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
                ?.contains(focus) == true
        ) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, focus)
        }
        val region = meteringRegion
        if ((current.characteristics[CameraCharacteristics.CONTROL_MAX_REGIONS_AF] ?: 0) > 0) {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, focusRegion?.let { arrayOf(it) })
        }
        if ((current.characteristics[CameraCharacteristics.CONTROL_MAX_REGIONS_AE] ?: 0) > 0) {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, region?.let { arrayOf(it) })
        }
        if (current.characteristics[CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE] == true) {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, focusLocked || panorama.active)
        }
        if (current.characteristics[CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE] == true) {
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, panorama.active)
        }
        if (exposureRange?.let { it.lower != it.upper } == true) {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposure)
        }
        if (hasFlash) {
            val wanted = if (video || mode == CaptureMode.PANORAMA) CaptureRequest.CONTROL_AE_MODE_ON else flashAeMode()
            val available = current.characteristics[CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES]
            if (available?.contains(wanted) == true) builder.set(CaptureRequest.CONTROL_AE_MODE, wanted)
            else if (available?.contains(CaptureRequest.CONTROL_AE_MODE_ON) == true) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }
            builder.set(CaptureRequest.FLASH_MODE, if (video && flash) CaptureRequest.FLASH_MODE_TORCH
                else CaptureRequest.FLASH_MODE_OFF)
        }
        applyZoom(builder)
    }

    private fun applyZoom(builder: CaptureRequest.Builder) {
        val current = lens ?: return
        if (Build.VERSION.SDK_INT >= 30 && current.zoomRatios != null) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            return
        }
        val bounds = current.characteristics[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return
        val halfWidth = (bounds.width() / zoom / 2).toInt()
        val halfHeight = (bounds.height() / zoom / 2).toInt()
        val crop = Rect(
            bounds.centerX() - halfWidth, bounds.centerY() - halfHeight,
            bounds.centerX() + halfWidth, bounds.centerY() + halfHeight,
        )
        val physicalId = current.physicalId
        if (physicalId == null) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, crop)
        } else if (current.physicalCropSupported) {
            builder.setPhysicalCameraKey(CaptureRequest.SCALER_CROP_REGION, crop, physicalId)
        }
    }

    private fun onImage(output: ImageReader) {
        if (output != reader) return
        val pending = rawCapture
        val jpeg = output.acquireNextImage()?.use { image ->
            pending?.jpegTimestamp = image.timestamp
            val buffer = image.planes.first().buffer
            ByteArray(buffer.remaining()).also(buffer::get)
        } ?: return
        val (orientation, selectedAspect, selectedFilter, quality) = stillCapture ?: return
        pending?.let {
            it.jpeg = jpeg
            finishRawPhoto()
            return
        }
        clearPhoto()
        if (state == CameraState.TAKING_PHOTO) state = CameraState.READY
        if (mode == CaptureMode.PANORAMA) {
            panorama.add(jpeg, selectedFilter)
            return
        }
        if (mode == CaptureMode.PHOTO) {
            regularPhotos.savingStarted()
            photoIo.execute {
                val result = runCatching {
                    store.savePhoto(processPhotoJpeg(jpeg, selectedAspect, selectedFilter, quality), orientation)
                }
                handler.post {
                    regularPhotos.savingFinished()
                    result.onSuccess(::didSave).onFailure { report("Couldn’t save the photo.", it) }
                }
            }
            takeNextQueuedPhoto()
            return
        }
        val blurPortrait = mode == CaptureMode.PORTRAIT && extensionSession == null
        io.execute {
            runCatching {
                val framed = if (blurPortrait) processPhotoJpeg(jpeg, selectedAspect)
                    else processPhotoJpeg(jpeg, selectedAspect, selectedFilter, quality)
                val portrait = if (blurPortrait) runCatching { softwarePortrait.render(framed, orientation) } else null
                val finished = if (blurPortrait) {
                    processPhotoJpeg(portrait?.getOrNull() ?: framed, filter = selectedFilter, quality = quality)
                } else framed
                val saved = store.savePhoto(finished, orientation)
                handler.post {
                    didSave(saved)
                    if (portrait != null && portrait.getOrNull() == null) {
                        val error = portrait.exceptionOrNull()
                        val text = if (error == null) "No clear person detected. Saved a regular photo."
                            else "Portrait blur was unavailable. Saved a regular photo."
                        report(text, error)
                    }
                }
            }.onFailure { error -> handler.post { report("Couldn’t save the photo.", error) } }
        }
    }

    private fun onRawImage(output: ImageReader) {
        if (output != rawReader) return
        val image = output.acquireNextImage() ?: return
        val pending = rawCapture
        if (pending == null || pending.rawLost) {
            image.close()
            return
        }
        pending.image?.close()
        pending.image = image
        finishRawPhoto()
    }

    private fun finishRawPhoto(allowJpegOnly: Boolean = false): Boolean {
        val pending = rawCapture ?: return false
        val jpeg = pending.jpeg ?: return false
        val photo = stillCapture ?: return false
        val metadata = pending.result
        val timestamp = metadata?.get(CaptureResult.SENSOR_TIMESTAMP)
        val raw = pending.image?.takeIf { it.timestamp == timestamp && pending.jpegTimestamp == timestamp }
        if (raw == null && (pending.singleFile || (!allowJpegOnly && !pending.rawLost))) return false
        if (raw != null) pending.image = null
        clearPhoto()
        val token = generation
        val name = "PK_${System.currentTimeMillis()}_RAW"
        io.execute {
            var rawError: Throwable? = null
            val result = runCatching {
                val rendered = processPhotoJpeg(jpeg, photo.aspect, photo.filter, photo.quality)
                val jpegFile = if (pending.singleFile) null else store.savePairedJpeg(name, rendered, photo.orientation)
                if (raw == null || metadata == null) return@runCatching checkNotNull(jpegFile)
                val original = runCatching {
                    val preview = rendered.takeIf { pending.singleFile }
                    store.saveDng(name, preview, photo.orientation) { stream ->
                        val recipe = JSONObject()
                            .put("format", "PkCamera edit")
                            .put("version", 2)
                            .put("filter", photo.filter.editRecipe())
                            .put("centerCropRatio", photo.aspect.ratio.toDouble())
                            .put("zoom", pending.zoom.toDouble())
                        DngCreator(pending.characteristics, metadata).use { dng ->
                            dng.setOrientation(exifOrientation(photo.orientation))
                            dng.setDescription(recipe.toString())
                            dng.writeImage(stream, raw)
                        }
                    }
                }
                if (jpegFile == null) original.getOrThrow()
                else jpegFile.copy(rawOriginal = original.onFailure { rawError = it }.getOrNull()?.uri)
            }
            raw?.close()
            handler.post {
                if (token == generation && state == CameraState.TAKING_PHOTO) state = CameraState.READY
                result.onSuccess { saved ->
                    didSave(saved)
                    if (!pending.singleFile && saved.rawOriginal == null) {
                        report("Saved JPEG. Couldn’t save the DNG original.", rawError)
                    }
                }.onFailure { report("Couldn’t save the photo.", it) }
            }
        }
        return true
    }

    private fun didSave(capture: SavedCapture) {
        sessionCaptures = sessionCaptures + capture
    }

    private fun captureOrientation(): Int {
        val current = lens ?: return 0
        val orientation = deviceOrientation()
        val offset = if (current.front) -orientation else orientation
        return (current.sensorOrientation + offset + 360) % 360
    }

    private fun createPreviewSurface(size: Size): Surface {
        val surfaceTexture = requireNotNull(texture?.surfaceTexture)
        surfaceTexture.setDefaultBufferSize(size.width, size.height)
        val surface = Surface(surfaceTexture)
        preview = surface
        previewSize = size
        updateTransform()
        return surface
    }

    private fun previewFrame(view: TextureView, current: Lens): SizeF? {
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        if (width == 0f || height == 0f) return null
        val ratio = if (current.sensorOrientation % 180 != 0) 1f / previewAspect else previewAspect
        return SizeF(min(width, height * ratio), min(height, width / ratio))
    }

    private fun previewPlacement(view: TextureView, size: Size, current: Lens): SizeF? {
        val frame = previewFrame(view, current) ?: return null
        val rotated = current.sensorOrientation % 180 != 0
        val streamWidth = if (rotated) size.height else size.width
        val streamHeight = if (rotated) size.width else size.height
        val scale = max(frame.width / streamWidth, frame.height / streamHeight)
        return SizeF(streamWidth * scale, streamHeight * scale)
    }

    fun sampleViewfinder(maximumEdge: Int = 480, letterboxOnly: Boolean = false): ViewfinderAssistFrame? {
        if (!active || reviewing || (state != CameraState.READY && state != CameraState.RECORDING)) return null
        val view = texture?.takeIf { it.isAvailable } ?: return null
        val size = previewSize ?: return null
        val current = lens ?: return null
        val clip = view.clipBounds ?: return null
        if (letterboxOnly && clip.width() >= view.width && clip.height() >= view.height) return null
        val placement = previewPlacement(view, size, current) ?: return null
        val scale = min(1f, maximumEdge / max(placement.width, placement.height))
        val bitmap = try {
            view.getBitmap(
                (placement.width * scale).roundToInt().coerceAtLeast(1),
                (placement.height * scale).roundToInt().coerceAtLeast(1),
            )
        } catch (_: IllegalStateException) {
            null
        } ?: return null
        // A TextureView snapshot has the buffer orientation, but excludes the view's placement and clip.
        val destination = Rect(
            ((view.width - placement.width) / 2).roundToInt(),
            ((view.height - placement.height) / 2).roundToInt(),
            ((view.width + placement.width) / 2).roundToInt(),
            ((view.height + placement.height) / 2).roundToInt(),
        )
        return ViewfinderAssistFrame(bitmap, destination, clip, Size(view.width, view.height), generation)
    }

    fun isCurrentViewfinderFrame(frame: ViewfinderAssistFrame): Boolean =
        active && !reviewing && frame.generation == generation

    private fun updateTransform() {
        val view = texture ?: return
        val size = previewSize ?: return
        val current = lens ?: return
        val frame = previewFrame(view, current) ?: return
        val placement = previewPlacement(view, size, current) ?: return
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        view.clipBounds = Rect(((width - frame.width) / 2).roundToInt(), ((height - frame.height) / 2).roundToInt(),
            ((width + frame.width) / 2).roundToInt(), ((height + frame.height) / 2).roundToInt())
        view.setTransform(Matrix().apply {
            setScale(placement.width / width, placement.height / height, width / 2, height / 2)
        })
    }

    private fun closeDevice() {
        panorama.cancel()
        cancelCountdown()
        finishRawPhoto(allowJpegOnly = true)
        finishRecording(save = true, restorePreview = false)
        closeStreams()
        camera?.let { closeOnWorker(it::close) }
        camera = null
        state = CameraState.LOADING
    }

    private fun closeStreams() {
        detachStreams()?.let(::closeOnWorker)
    }

    private fun detachStreams(): (() -> Unit)? {
        generation++
        regularPhotos.clearWaiting()
        clearFocusAttempt()
        waitForFocus = null
        activePhysicalId = null
        correctionMode = null
        if (tapFocusStatus == TapFocusStatus.SEARCHING) tapFocusStatus = TapFocusStatus.UNCONFIRMED
        flashDecision?.let(handler::removeCallbacks)
        flashDecision = null
        val oldSession = session
        val oldExtension = extensionSession
        val oldReader = reader
        val oldRawReader = rawReader
        val oldPreview = preview
        session = null
        highSpeed = null
        extensionSession = null
        repeating = null
        reader = null
        rawReader = null
        clearPhoto()
        preview = null
        previewSize = null
        if (oldSession == null && oldExtension == null && oldReader == null && oldRawReader == null && oldPreview == null) return null
        return {
            try {
                oldSession?.close()
                if (Build.VERSION.SDK_INT >= 31) oldExtension?.close()
            } catch (error: Exception) {
                Log.w(TAG, "Could not close camera session", error)
            } finally {
                oldReader?.close()
                // A DNG write may still hold an acquired image from this reader.
                oldRawReader?.let { raw -> io.execute(raw::close) }
                oldPreview?.release()
            }
        }
    }

    private fun cameraOperation(token: Int, onError: (Exception) -> Unit, operation: () -> Unit) {
        if (cameraWorker.isShutdown) return
        cameraWorker.execute {
            if (token != generation) return@execute
            try {
                operation()
            } catch (error: Exception) {
                handler.post { if (token == generation) onError(error) }
            }
        }
    }

    private fun closeOnWorker(close: () -> Unit) {
        // A late onOpened callback can still deliver a device after activity teardown.
        val worker = if (cameraWorker.isShutdown) ForkJoinPool.commonPool() else cameraWorker
        worker.execute {
            runCatching(close).onFailure { Log.w(TAG, "Could not release camera resource", it) }
        }
    }

    private fun fail(text: String, error: Throwable? = null) {
        state = CameraState.ERROR
        report(text, error)
    }

    private fun report(text: String, error: Throwable? = null) {
        if (error != null) Log.w(TAG, text, error)
        message = text
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = reopen()
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = updateTransform()
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        closeDevice()
        texture = null
        if (cameraWorker.isShutdown) return true
        closeOnWorker(surface::release)
        if (destroyed) shutDownWorkers()
        return false
    }

    private companion object { const val TAG = "PkCamera" }
}

private fun Size.area(): Long = width.toLong() * height

private fun choosePreviewSize(sizes: Array<out Size>, target: Size): Size {
    val choices = sizes.filter { it.width <= 1920 && it.height <= 1080 }.ifEmpty { sizes.toList() }
    val aspect = target.width.toFloat() / target.height
    return requireNotNull(choices.minWithOrNull(
        compareBy<Size> { abs(it.width.toFloat() / it.height - aspect) }
            .thenByDescending { it.area() }
    ))
}
