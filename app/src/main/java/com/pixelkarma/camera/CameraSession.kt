package com.pixelkarma.camera

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

internal enum class CaptureMode(val label: String) { PHOTO("Photo"), VIDEO("Video") }
internal enum class CameraState { LOADING, READY, TAKING_PHOTO, STARTING_VIDEO, RECORDING, ERROR }

internal class CameraSession(
    private val activity: Activity,
    initialCapture: SavedCapture?,
    private val onCaptureSaved: (SavedCapture) -> Unit,
) : TextureView.SurfaceTextureListener {
    private val manager = activity.getSystemService(CameraManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val store = CaptureStore(activity.contentResolver)
    private var texture: TextureView? = null
    private var active = false
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var preview: Surface? = null
    private var previewSize: Size? = null
    private var reader: ImageReader? = null
    private var repeating: CaptureRequest.Builder? = null
    private var recorder: MediaRecorder? = null
    private var pendingVideo: SavedCapture? = null
    private var generation = 0
    private var orientation = 0
    private val orientationListener = object : OrientationEventListener(activity) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees != ORIENTATION_UNKNOWN) orientation = ((degrees + 45) / 90 * 90) % 360
        }
    }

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
    var lastCapture by mutableStateOf(initialCapture)
        private set
    var recordingStart by mutableLongStateOf(0L)
        private set

    val displayLens: String
        get() = lens?.let { current ->
            lenses.firstOrNull {
                it.deviceId == current.deviceId && it.physicalId == current.physicalId &&
                    if (zoom < 0.95f) it.initialZoom < 0.95f else it.initialZoom >= 0.95f
            }?.name ?: current.name
        } ?: "Camera"

    // The preview handles pinch only. ZoomControl provides accessible zoom actions.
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
        setOnTouchListener { _, event ->
            pinch.onTouchEvent(event)
            true
        }
        if (isAvailable) reopen()
    }

    fun resume() {
        if (active) return
        active = true
        orientationListener.enable()
        reopen()
    }

    fun pause() {
        active = false
        orientationListener.disable()
        closeDevice()
    }

    fun destroy() {
        pause()
        io.shutdown()
    }

    fun retry() {
        message = null
        reopen()
    }

    fun dismissMessage() { message = null }

    fun selectLens(next: Lens) {
        if (state != CameraState.READY && state != CameraState.ERROR) return
        val current = lens
        lens = next
        if (state == CameraState.READY && next.deviceId == current?.deviceId &&
            next.physicalId == current.physicalId
        ) {
            updateZoom(next.initialZoom)
        } else {
            zoom = next.initialZoom
            reopen()
        }
    }

    fun selectMode(next: CaptureMode) {
        if ((state != CameraState.READY && state != CameraState.ERROR) || mode == next) return
        mode = next
        if (camera == null) reopen() else configurePreview()
    }

    fun zoomPresets(): List<Float> {
        val current = lens ?: return emptyList()
        val presets = listOf(current.minZoom, 1f / current.nativeMagnification,
            2f / current.nativeMagnification)
            .filter { it in current.minZoom..current.maxZoom }
            .distinct().sorted()
        return if (presets.size == 1 && current.maxZoom > current.minZoom) presets + current.maxZoom
            else presets
    }

    fun updateZoom(requested: Float) {
        val current = lens ?: return
        if (state != CameraState.READY && state != CameraState.RECORDING) return
        zoom = requested.coerceIn(current.minZoom, current.maxZoom)
        val builder = repeating ?: return
        runCatching {
            applyZoom(builder)
            session?.setRepeatingRequest(builder.build(), null, handler)
        }.onFailure { Log.w(TAG, "Could not update zoom", it) }
    }

    fun takePhoto() {
        if (state != CameraState.READY || mode != CaptureMode.PHOTO) return
        val device = camera ?: return
        val captureSession = session ?: return
        val output = reader ?: return
        val current = lens ?: return
        state = CameraState.TAKING_PHOTO
        try {
            val request = captureBuilder(device, current, CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(output.surface)
                applyControls(this, video = false)
                set(CaptureRequest.JPEG_ORIENTATION, captureOrientation())
            }.build()
            captureSession.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure,
                ) {
                    if (!failure.wasImageCaptured()) photoFailed(session)
                }

                override fun onCaptureSequenceAborted(session: CameraCaptureSession, sequenceId: Int) =
                    photoFailed(session)

                override fun onCaptureBufferLost(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    target: Surface,
                    frameNumber: Long,
                ) = photoFailed(session)
            }, handler)
        } catch (error: Exception) {
            state = CameraState.READY
            report("Couldn’t take the photo.", error)
        }
    }

    private fun photoFailed(captureSession: CameraCaptureSession) {
        if (captureSession != session || state != CameraState.TAKING_PHOTO) return
        state = CameraState.READY
        report("Couldn’t take the photo.")
    }

    fun startVideo(withAudio: Boolean) {
        if (state != CameraState.READY) return
        val device = camera ?: return
        val current = lens ?: return
        val videoSize = current.characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            ?.getOutputSizes(MediaRecorder::class.java)?.let { sizes -> chooseVideoSize(sizes) }
        if (videoSize == null) {
            report("Video is unavailable on this lens.")
            return
        }
        state = CameraState.STARTING_VIDEO
        closeStreams()
        try {
            val capture = store.create(video = true)
            pendingVideo = capture
            val output = requireNotNull(activity.contentResolver.openFileDescriptor(capture.uri, "w"))
            output.use { descriptor ->
                val mediaRecorder = newRecorder()
                recorder = mediaRecorder
                mediaRecorder.setOnErrorListener { source, _, _ ->
                    if (source == recorder) {
                        finishRecording(save = false, restorePreview = true)
                        report("Recording ended before the video could be saved.")
                    }
                }
                mediaRecorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
                if (withAudio) mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                mediaRecorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                mediaRecorder.setVideoSize(videoSize.width, videoSize.height)
                mediaRecorder.setVideoFrameRate(30)
                mediaRecorder.setVideoEncodingBitRate(8_000_000)
                if (withAudio) {
                    mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    mediaRecorder.setAudioSamplingRate(48_000)
                    mediaRecorder.setAudioEncodingBitRate(128_000)
                }
                mediaRecorder.setOrientationHint(captureOrientation())
                mediaRecorder.setOutputFile(descriptor.fileDescriptor)
                mediaRecorder.prepare()
            }
            val mediaRecorder = requireNotNull(recorder)
            configure(
                device, current, videoSize, listOf(mediaRecorder.surface), CameraDevice.TEMPLATE_RECORD,
                "Couldn’t start recording.",
                onFailure = { finishRecording(save = false, restorePreview = true) },
            ) {
                mediaRecorder.start()
                recordingStart = SystemClock.elapsedRealtime()
                state = CameraState.RECORDING
            }
        } catch (error: Exception) {
            finishRecording(save = false, restorePreview = true)
            report("Couldn’t start recording.", error)
        }
    }

    fun stopVideo() {
        if (state != CameraState.RECORDING) return
        finishRecording(save = true, restorePreview = true)
    }

    private fun finishRecording(save: Boolean, restorePreview: Boolean) {
        val mediaRecorder = recorder ?: run {
            disposePendingVideo(publish = false)
            if (restorePreview) configurePreview()
            return
        }
        val shouldStop = save && state == CameraState.RECORDING
        state = CameraState.LOADING
        // Stop the encoder while valid camera frames can still reach it.
        val saved = shouldStop && runCatching(mediaRecorder::stop)
            .onFailure { report("The video was too short or couldn’t be saved.", it) }
            .isSuccess
        closeStreams()
        recorder = null
        runCatching(mediaRecorder::release)
        disposePendingVideo(publish = saved)
        if (restorePreview) configurePreview()
    }

    private fun disposePendingVideo(publish: Boolean) {
        val capture = pendingVideo ?: return
        pendingVideo = null
        try {
            if (publish) {
                store.publish(capture)
                didSave(capture)
            } else {
                store.discard(capture)
            }
        } catch (error: Exception) {
            runCatching { store.discard(capture) }
            report("Couldn’t save the video.", error)
        }
    }

    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(activity) else MediaRecorder()

    @SuppressLint("MissingPermission")
    private fun reopen() {
        if (!active || texture?.isAvailable != true) return
        closeDevice()
        state = CameraState.LOADING
        try {
            if (lenses.isEmpty()) lenses = findLenses(manager)
            val current = lens ?: lenses.firstOrNull()
            if (current == null) {
                fail("No usable camera found.")
                return
            }
            lens = current
            val token = generation
            manager.openCamera(current.deviceId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (token != generation || !active) {
                        device.close()
                        return
                    }
                    camera = device
                    configurePreview()
                }

                override fun onDisconnected(device: CameraDevice) = lostCamera(device)
                override fun onError(device: CameraDevice, error: Int) = lostCamera(device)

                private fun lostCamera(device: CameraDevice) {
                    if (device == camera || token == generation) {
                        closeDevice()
                        fail("The camera is unavailable.")
                    }
                    device.close()
                }
            }, handler)
        } catch (error: Exception) {
            fail("Couldn’t open the camera.", error)
        }
    }

    private fun configurePreview() {
        closeStreams()
        val device = camera ?: return
        val current = lens ?: return
        state = CameraState.LOADING
        try {
            val map = requireNotNull(current.characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP])
            val extraOutputs: List<Surface>
            val targetSize: Size
            if (mode == CaptureMode.PHOTO) {
                val jpeg = requireNotNull(map.getOutputSizes(ImageFormat.JPEG).maxByOrNull(Size::area))
                val output = ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.JPEG, 2)
                reader = output
                output.setOnImageAvailableListener(::onImage, handler)
                extraOutputs = listOf(output.surface)
                targetSize = jpeg
            } else {
                extraOutputs = emptyList()
                targetSize = map.getOutputSizes(MediaRecorder::class.java)?.let(::chooseVideoSize)
                    ?: Size(1280, 720)
            }
            configure(device, current, targetSize, extraOutputs, CameraDevice.TEMPLATE_PREVIEW,
                "This lens couldn’t start in the selected mode.",
                onFailure = { closeStreams(); state = CameraState.ERROR },
            ) {
                state = CameraState.READY
            }
        } catch (error: Exception) {
            closeStreams()
            fail("Couldn’t prepare the camera preview.", error)
        }
    }

    private fun configure(
        device: CameraDevice,
        current: Lens,
        targetSize: Size,
        extraOutputs: List<Surface>,
        template: Int,
        errorMessage: String,
        onFailure: () -> Unit,
        onReady: () -> Unit,
    ) {
        val sizes = current.characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            ?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        val size = choosePreviewSize(sizes, targetSize)
        val surfaceTexture = requireNotNull(texture?.surfaceTexture)
        surfaceTexture.setDefaultBufferSize(size.width, size.height)
        val surface = Surface(surfaceTexture)
        preview = surface
        previewSize = size
        updateTransform()
        val outputs = listOf(surface) + extraOutputs
        val video = template == CameraDevice.TEMPLATE_RECORD
        val token = generation
        val configuration = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs.map { output ->
                OutputConfiguration(output).apply { current.physicalId?.let(::setPhysicalCameraId) }
            },
            activity.mainExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (token != generation || !active) {
                        configured.close()
                        return
                    }
                    session = configured
                    try {
                        val builder = captureBuilder(device, current, template).apply {
                            addTarget(surface)
                            if (video) extraOutputs.forEach(::addTarget)
                            applyControls(this, video)
                        }
                        repeating = builder
                        configured.setRepeatingRequest(builder.build(), null, handler)
                        onReady()
                    } catch (error: Exception) {
                        onFailure()
                        report(errorMessage, error)
                    }
                }

                override fun onConfigureFailed(configured: CameraCaptureSession) {
                    configured.close()
                    if (token == generation) {
                        onFailure()
                        report(errorMessage)
                    }
                }
            },
        )
        device.createCaptureSession(configuration)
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
        if (current.characteristics[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
                ?.contains(focus) == true
        ) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, focus)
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
        val jpeg = output.acquireNextImage()?.use { image ->
            val buffer = image.planes.first().buffer
            ByteArray(buffer.remaining()).also(buffer::get)
        } ?: return
        if (state == CameraState.TAKING_PHOTO) state = CameraState.READY
        io.execute {
            runCatching { store.savePhoto(jpeg) }
                .onSuccess { capture -> handler.post { didSave(capture) } }
                .onFailure { error -> handler.post { report("Couldn’t save the photo.", error) } }
        }
    }

    private fun didSave(capture: SavedCapture) {
        lastCapture = capture
        onCaptureSaved(capture)
    }

    private fun captureOrientation(): Int {
        val current = lens ?: return 0
        val offset = if (current.front) -orientation else orientation
        return (current.sensorOrientation + offset + 360) % 360
    }

    fun updateTransform() {
        val view = texture ?: return
        val size = previewSize ?: return
        val current = lens ?: return
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        if (width == 0f || height == 0f) return
        val rotation = when (view.display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        // TextureView incorporates the sensor orientation. Account for display rotation and fit
        // the rotated stream's aspect ratio inside the view.
        val sensorSwapped = current.sensorOrientation % 180 != 0
        val streamWidth = if (sensorSwapped) size.height else size.width
        val streamHeight = if (sensorSwapped) size.width else size.height
        val displaySwapped = rotation % 180 != 0
        val scale = if (displaySwapped) min(height / streamWidth, width / streamHeight)
            else min(width / streamWidth, height / streamHeight)
        view.setTransform(Matrix().apply {
            setScale(streamWidth * scale / width, streamHeight * scale / height, width / 2, height / 2)
            postRotate(-rotation.toFloat(), width / 2, height / 2)
        })
    }

    private fun closeDevice() {
        finishRecording(save = true, restorePreview = false)
        closeStreams()
        camera?.close()
        camera = null
        state = CameraState.LOADING
    }

    private fun closeStreams() {
        generation++
        session?.close()
        session = null
        repeating = null
        reader?.close()
        reader = null
        preview?.release()
        preview = null
        previewSize = null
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
        return true
    }

    private companion object { const val TAG = "PkCamera" }
}

private fun Size.area(): Long = width.toLong() * height

private fun chooseVideoSize(sizes: Array<Size>): Size? =
    sizes.firstOrNull { it == Size(1280, 720) }
        ?: sizes.filter { it.width <= 1920 && it.height <= 1080 }.maxByOrNull(Size::area)
        ?: sizes.minByOrNull(Size::area)

private fun choosePreviewSize(sizes: Array<out Size>, target: Size): Size {
    val choices = sizes.filter { it.width <= 1920 && it.height <= 1080 }.ifEmpty { sizes.toList() }
    val aspect = target.width.toFloat() / target.height
    return requireNotNull(choices.minWithOrNull(
        compareBy<Size> { abs(it.width.toFloat() / it.height - aspect) }
            .thenByDescending { it.area() }
    ))
}
