package com.pixelkarma.camera

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as DrawSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private val Background = Color(0xFF101013)
private val Control = Color(0xE622222B)
private val Accent = Color(0xFFBFC5FF)
private val OnAccent = Color(0xFF242A5F)
private val RecordingRed = Color(0xFFFF646C)
private val SlowMotionYellow = Color(0xFFFFC400)
private val TimeLapsePurple = Color(0xFFC044FF)

private enum class ViewfinderPanel { SETTINGS, FILTERS }

@Composable
internal fun PkCameraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, onPrimary = OnAccent,
            surface = Background, onSurface = Color.White,
            secondaryContainer = Control, onSecondaryContainer = Color.White,
        ),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), content = content)
    }
}

@Composable
internal fun PermissionScreen(rotation: Float, allowCamera: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Background).safeDrawingPadding(),
        contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("PkCamera", style = MaterialTheme.typography.headlineMedium)
            Text("Allow camera access to take photos and videos.", textAlign = TextAlign.Center)
            Button(onClick = withCameraTick(allowCamera), modifier = Modifier.rotate(rotation)) { Text("Allow camera access") }
        }
    }
}

@Composable
internal fun CameraScreen(
    camera: CameraSession,
    rotation: Float,
    tilt: Float,
    levelMovementAt: Long,
    startVideo: () -> Unit,
    keepAwake: Boolean,
    setKeepAwake: (Boolean) -> Unit,
    showStatusBar: Boolean,
    setShowStatusBar: (Boolean) -> Unit,
    galleryDestination: GalleryDestination,
    setGalleryDestination: (GalleryDestination) -> Unit,
    openInAndroidViewer: (SavedCapture) -> Boolean,
) {
    val recording = camera.state == CameraState.RECORDING
    val ready = camera.state == CameraState.READY
    val takingPhoto = camera.state == CameraState.TAKING_PHOTO
    val showPhotoControls = takingPhoto && camera.mode != CaptureMode.PANORAMA
    val savingPanorama = camera.mode == CaptureMode.PANORAMA && camera.panoramaSaving
    val configurable = ready || camera.state == CameraState.ERROR
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val compact = with(LocalDensity.current) { windowHeight.toDp() < 480.dp }
    val message = camera.message
    val view = LocalView.current
    val shutterLight = remember { Animatable(0f) }
    LaunchedEffect(camera.shutterPulse) {
        if (camera.shutterPulse != 0) {
            shutterLight.snapTo(0.17f)
            shutterLight.animateTo(0f, tween(durationMillis = 170))
        }
    }
    var showCaptures by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<ViewfinderPanel?>(null) }
    if (showCaptures) {
        DisposableEffect(camera) {
            camera.setReviewingCaptures(true)
            onDispose { camera.setReviewingCaptures(false) }
        }
        SessionGallery(camera, showStatusBar, onClose = { showCaptures = false })
    }
    val focus = camera.focusPoint
    LaunchedEffect(focus, camera.focusLocked, camera.exposure, takingPhoto) {
        if (focus != null && !camera.focusLocked && !takingPhoto) {
            delay(4_000)
            camera.hideFocusIndicator()
        }
    }

    Box(Modifier.fillMaxSize().background(Background)) {
        CameraViewfinder(camera, showEffects = !showCaptures, updateLetterbox = !showCaptures && panel == null)
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = shutterLight.value }.background(Color.White))
        ViewfinderGuides(camera, tilt, levelMovementAt)
        if (panel == null && focus != null && camera.focusAvailable && (ready || showPhotoControls)) {
            FocusControls(camera, rotation)
        }
        Box(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)
                .then(if (panel == null) Modifier else Modifier.clearAndSetSemantics {}),
        ) {
            Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                ViewfinderTopControls(camera) { panel = ViewfinderPanel.FILTERS }
                if (recording) RecordingTimer(camera.recordingStart)
            }
            if (camera.countdown > 0) {
                Text(camera.countdown.toString(), Modifier.align(Alignment.Center).rotate(rotation),
                    color = Color.White, style = MaterialTheme.typography.displayLarge)
            }

            if (camera.state == CameraState.ERROR) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Camera unavailable")
                    FilledTonalButton(onClick = withCameraTick(camera::retry), modifier = Modifier.rotate(rotation)) { Text("Retry") }
                }
            }
            val processingPhoto = takingPhoto && camera.mode.extension != null
            if (camera.mode == CaptureMode.PANORAMA && (camera.panoramaActive || ready)) {
                if (savingPanorama) {
                    Text(
                        "Saving panorama…",
                        Modifier.align(Alignment.Center).clip(CircleShape).background(Control)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                } else {
                    PanoramaSweepGuide(
                        guide = camera.panoramaGuide ?: PanoramaGuide(),
                        preview = camera.panoramaPreview,
                        active = camera.panoramaActive,
                        finishing = camera.panoramaFinishing,
                        compact = compact,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
            if (camera.state == CameraState.LOADING || camera.state == CameraState.STARTING_VIDEO || processingPhoto) {
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), strokeWidth = 3.dp)
            }

            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = if (compact) 4.dp else 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (message != null) {
                    Snackbar(action = { TextButton(onClick = withCameraTick(camera::dismissMessage)) { Text("Dismiss", Modifier.rotate(rotation)) } }) {
                        Text(message)
                    }
                }
                Box(Modifier.fillMaxWidth().height(if (compact) 52.dp else 142.dp)) {
                    if ((ready || recording || showPhotoControls) && camera.zoomAvailable && camera.zoomPresets().size > 1) {
                        Box(Modifier.align(Alignment.BottomCenter)) { ZoomControl(camera, compact, rotation) }
                    }
                    if (!recording && camera.state != CameraState.STARTING_VIDEO) {
                        LensControl(camera, configurable && !camera.panoramaActive, rotation, Modifier.align(Alignment.BottomStart))
                        ModeControl(camera, configurable && !camera.panoramaActive, rotation, Modifier.align(Alignment.BottomEnd))
                    }
                }
                Box(Modifier.fillMaxWidth().height(if (compact) 70.dp else 100.dp)) {
                    CaptureThumbnail(
                        capture = camera.lastCapture,
                        enabled = configurable && !camera.panoramaActive,
                        open = { capture ->
                            if (galleryDestination == GalleryDestination.IN_APP || !openInAndroidViewer(capture)) {
                                showCaptures = true
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomStart),
                    )
                    SettingsButton(camera, { panel = ViewfinderPanel.SETTINGS }, Modifier.align(Alignment.BottomEnd))
                    Box(Modifier.align(Alignment.TopCenter)) {
                        Shutter(
                            mode = camera.mode,
                            enabled = (ready && !savingPanorama) || recording || camera.canQueuePhoto ||
                                (camera.panoramaActive && !camera.panoramaFinishing),
                            keepAppearance = showPhotoControls,
                            recording = recording,
                            finishPanorama = camera.panoramaActive,
                            timerSeconds = camera.timer,
                            rotation = rotation,
                            onTap = {
                                if (recording || camera.mode.video || camera.panoramaActive || camera.timer > 0) {
                                    view.cameraTick()
                                }
                                when {
                                    recording -> camera.stopVideo()
                                    camera.countdown > 0 -> camera.cancelCountdown()
                                    camera.mode.video -> startVideo()
                                    else -> camera.takePhoto()
                                }
                            },
                            onHold = startVideo,
                            compact = compact,
                        )
                    }
                }
            }
        }
        CameraPanel("Settings", panel == ViewfinderPanel.SETTINGS, onClose = { panel = null }) {
            CameraSettingsContent(
                camera, keepAwake, setKeepAwake, showStatusBar, setShowStatusBar, galleryDestination, setGalleryDestination,
            )
        }
        CameraPanel("Filters", panel == ViewfinderPanel.FILTERS, onClose = { panel = null }) {
            PhotoFilterGrid(camera, visible = panel == ViewfinderPanel.FILTERS) { filter ->
                camera.photoFilter = filter
                panel = null
            }
        }
    }
}

@Composable
private fun ViewfinderTopControls(camera: CameraSession, openFilters: () -> Unit) {
    val ready = camera.state == CameraState.READY && !camera.panoramaActive
    val recording = camera.state == CameraState.RECORDING
    val timer = camera.timer
    val toggleFlash = withCameraTick(camera::toggleFlash)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ViewfinderTextButton(
            "Flash", camera.flash && camera.hasFlash, camera.canToggleFlash,
            Modifier.toggleable(
                value = camera.flash && camera.hasFlash,
                enabled = camera.canToggleFlash,
                role = Role.Switch,
                onValueChange = { toggleFlash() },
            ),
        )
        ViewfinderTextButton(
            if (timer == 0) "Timer" else "${timer}s", timer != 0, ready,
            Modifier.semantics {
                contentDescription = "Timer"
                stateDescription = if (timer == 0) "Off" else "$timer seconds"
            }.clickable(enabled = ready, role = Role.Button, onClick = withCameraTick {
                val next = when (timer) {
                    0 -> 3
                    3 -> 10
                    else -> 0
                }
                camera.chooseTimer(next)
            }),
        )
        if (!camera.mode.video && camera.mode != CaptureMode.PANORAMA && !recording) {
            val aspect = camera.aspect
            ViewfinderTextButton(
                aspect.label, true, ready,
                Modifier.semantics {
                    contentDescription = "Aspect ratio"
                    stateDescription = if (aspect == PhotoAspect.XPAN) "XPan, 65 to 24" else aspect.label
                }.clickable(enabled = ready, role = Role.Button, onClick = withCameraTick {
                    val ratios = PhotoAspect.entries
                    camera.setPhotoAspect(ratios[(aspect.ordinal + 1) % ratios.size])
                }),
            )
        }
        Spacer(Modifier.weight(1f))
        val filterEnabled = ready || recording
        ViewfinderTextButton(
            "Filter", camera.photoFilter != PhotoFilter.ORIGINAL, filterEnabled,
            Modifier.clickable(enabled = filterEnabled, role = Role.Button,
                onClick = withCameraTick(openFilters)),
        )
    }
}

@Composable
private fun ViewfinderTextButton(label: String, active: Boolean, enabled: Boolean, modifier: Modifier) {
    val opacity = if (enabled) 1f else 0.5f
    Box(modifier.widthIn(min = 64.dp).heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
        Text(
            label,
            Modifier.clip(CircleShape)
                .background(if (active) Color.White.copy(alpha = opacity) else Color.Black.copy(alpha = 0.5f))
                .padding(horizontal = 15.dp, vertical = 4.dp),
            color = if (active) Color.Black else Color.White.copy(alpha = opacity),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun viewfinderButtonColors(camera: CameraSession) =
    if (camera.state == CameraState.TAKING_PHOTO && camera.mode != CaptureMode.PANORAMA) {
        ButtonDefaults.filledTonalButtonColors(
            disabledContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            disabledContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    } else ButtonDefaults.filledTonalButtonColors()

@Composable
private fun LensControl(camera: CameraSession, enabled: Boolean, rotation: Float, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val selected = camera.selectedLens ?: return
    val label = camera.displayLens
    Box(modifier) {
        FilledTonalButton(
            onClick = withCameraTick { expanded = true }, enabled = enabled && camera.lenses.size > 1,
            colors = viewfinderButtonColors(camera),
            modifier = Modifier.rotate(rotation).semantics {
                contentDescription = "Select camera"
                stateDescription = label
            },
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) { Text(label, maxLines = 1) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            camera.lenses.forEach { lens ->
                ControlMenuItem(lens.name, selected = selected == lens) {
                    expanded = false
                    camera.selectLens(lens)
                }
            }
        }
    }
}

@Composable
private fun ModeControl(camera: CameraSession, enabled: Boolean, rotation: Float, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        FilledTonalButton(onClick = withCameraTick { expanded = true }, enabled = enabled, modifier = Modifier.rotate(rotation)
            .semantics { contentDescription = "Capture mode" }, contentPadding = PaddingValues(horizontal = 12.dp),
            colors = viewfinderButtonColors(camera)) {
            Text(camera.mode.label, maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            CaptureMode.entries.forEach { option ->
                ControlMenuItem(option.label, selected = option == camera.mode, enabled = option in camera.supportedModes) {
                    expanded = false
                    camera.selectMode(option)
                }
            }
        }
    }
}

@Composable
private fun ControlMenuItem(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    DropdownMenuItem(
        enabled = enabled,
        modifier = Modifier.semantics { this.selected = selected },
        text = {
            Text(
                text = label,
                maxLines = 1,
                color = if (selected) Accent else Color.Unspecified,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        },
        onClick = withCameraTick(action),
    )
}

@Composable
private fun PanoramaSweepGuide(
    guide: PanoramaGuide,
    preview: Bitmap?,
    active: Boolean,
    finishing: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = if (guide.aligned) Accent else Color(0xFFFFC66D)
    Column(
        modifier.fillMaxWidth(0.86f).clip(RoundedCornerShape(18.dp))
            .background(Control.copy(alpha = 0.80f)).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(guide.prompt, color = Color.White, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium)
        if (active) {
            Box(
                Modifier.fillMaxWidth().padding(top = 8.dp).height(if (compact) 38.dp else 62.dp)
                    .clip(RoundedCornerShape(8.dp)).background(Background),
            ) {
                if (preview != null) {
                    Image(
                        bitmap = remember(preview) { preview.asImageBitmap() },
                        contentDescription = "Panorama preview",
                        modifier = Modifier.fillMaxSize(),
                        alignment = if (guide.direction < 0) Alignment.CenterEnd else Alignment.CenterStart,
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        }
        Canvas(Modifier.fillMaxWidth().height(66.dp)) {
            val edge = 16.dp.toPx()
            val lineY = center.y
            val track = size.width - edge * 2
            if (track <= 0f) return@Canvas
            val start = if (guide.direction > 0) edge else size.width - edge
            val end = size.width - start
            val x = start + guide.progress * (end - start)
            val y = lineY + guide.elevation * 21.dp.toPx()
            drawLine(Color.White.copy(alpha = 0.55f), Offset(edge, lineY), Offset(size.width - edge, lineY),
                2.dp.toPx(), StrokeCap.Round)
            drawLine(Accent, Offset(start, lineY), Offset(x, lineY), 3.dp.toPx(), StrokeCap.Round)
            repeat(PANORAMA_FRAME_COUNT) { index ->
                val markerX = start + (end - start) * index / (PANORAMA_FRAME_COUNT - 1)
                drawCircle(if (index < guide.captured) Accent else Color.White.copy(alpha = 0.65f),
                    radius = 3.dp.toPx(), center = Offset(markerX, lineY))
            }
            if (!guide.aligned) drawLine(color.copy(alpha = 0.60f), Offset(x, lineY), Offset(x, y), 1.dp.toPx())
            val tip = 11.dp.toPx() * guide.direction
            val halfHeight = 7.dp.toPx()
            drawPath(Path().apply {
                moveTo(x + tip, y)
                lineTo(x - tip, y - halfHeight)
                lineTo(x - tip * 0.6f, y)
                lineTo(x - tip, y + halfHeight)
                close()
            }, color)
        }
        if (guide.captured > 0) {
            val degrees = (guide.progress * PANORAMA_MAX_SWEEP).roundToInt()
            val status = if (finishing) "Saving $degrees°" else "$degrees° / $PANORAMA_MAX_SWEEP° · Tap shutter to save"
            Text(status,
                style = MaterialTheme.typography.labelMedium, color = Color.White)
        }
    }
}

@Composable
private fun ViewfinderGuides(camera: CameraSession, tilt: Float, levelMovementAt: Long) {
    val focus = camera.focusPoint
    var showLevel by remember { mutableStateOf(false) }
    LaunchedEffect(camera.level, levelMovementAt) {
        val remaining = 950L - (SystemClock.elapsedRealtime() - levelMovementAt)
        showLevel = camera.level && levelMovementAt != 0L && remaining > 0L
        if (showLevel) {
            delay(remaining)
            showLevel = false
        }
    }
    val levelAlpha by animateFloatAsState(
        if (showLevel) 1f else 0f,
        animationSpec = tween(if (showLevel) 110 else 320),
        label = "Level visibility",
    )
    if (!camera.grid && !camera.level && focus == null) return
    Canvas(Modifier.fillMaxSize()) {
        val aspect = 1f / camera.previewAspect
        val width = min(size.width, size.height * aspect)
        val height = min(size.height, size.width / aspect)
        val frame = Rect(center.x - width / 2, center.y - height / 2, center.x + width / 2, center.y + height / 2)
        if (camera.grid) {
            val color = Color.White.copy(alpha = 0.45f)
            for (third in listOf(1f / 3f, 2f / 3f)) {
                val x = frame.left + width * third
                val y = frame.top + height * third
                drawLine(color, Offset(x, frame.top), Offset(x, frame.bottom), 1.dp.toPx())
                drawLine(color, Offset(frame.left, y), Offset(frame.right, y), 1.dp.toPx())
            }
        }
        val opacity = levelAlpha
        if (camera.level && opacity > 0f) {
            val half = 34.dp.toPx()
            val reference = Color.White.copy(alpha = 0.65f * opacity)
            drawLine(reference, center - Offset(half * 1.45f, 0f), center - Offset(half * 1.1f, 0f), 2.dp.toPx())
            drawLine(reference, center + Offset(half * 1.1f, 0f), center + Offset(half * 1.45f, 0f), 2.dp.toPx())
            rotate(-tilt, center) {
                val indicator = (if (abs(tilt) <= 1f) Accent else Color.White).copy(alpha = opacity)
                drawLine(indicator, center - Offset(half, 0f), center + Offset(half, 0f), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        if (focus != null && camera.focusAvailable) {
            val half = 25.dp.toPx()
            val point = Offset(focus.x * size.width, focus.y * size.height)
            val focusColor = when (camera.tapFocusStatus) {
                TapFocusStatus.FOCUSED -> Color(0xFFA2F4A6)
                TapFocusStatus.UNCONFIRMED -> Color(0xFFFFC66D)
                TapFocusStatus.EXPOSURE -> Color.White
                else -> Accent
            }
            drawRoundRect(focusColor, point - Offset(half, half), DrawSize(half * 2, half * 2),
                CornerRadius(4.dp.toPx()), style = Stroke(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun FocusControls(camera: CameraSession, rotation: Float) {
    val focus = camera.focusPoint ?: return
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val horizontal = with(density) { (size.width * focus.x).toDp() - 86.dp }
        .coerceIn(12.dp, with(density) { size.width.toDp() }.minus(184.dp).coerceAtLeast(12.dp))
    val vertical = with(density) { (size.height * focus.y).toDp() + 27.dp }
        .coerceIn(68.dp, with(density) { size.height.toDp() }.minus(290.dp).coerceAtLeast(68.dp))
    val range = camera.exposureRange
    val view = LocalView.current
    val status = when (camera.tapFocusStatus) {
        TapFocusStatus.EXPOSURE -> "Exposure only"
        TapFocusStatus.SEARCHING -> "Focusing"
        TapFocusStatus.FOCUSED -> "Focused"
        TapFocusStatus.UNCONFIRMED -> "Focus not confirmed"
        TapFocusStatus.IDLE -> return
    }
    Column(
        Modifier.absoluteOffset(horizontal, vertical).clip(RoundedCornerShape(14.dp)).background(Control)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(status, style = MaterialTheme.typography.labelSmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (range != null && range.lower != range.upper) {
                Slider(
                    value = camera.exposure.toFloat(),
                    onValueChange = { value ->
                        val step = value.roundToInt()
                        if (camera.state == CameraState.READY && step != camera.exposure) {
                            view.cameraTick()
                            camera.adjustExposure(step)
                        }
                    },
                    valueRange = range.lower.toFloat()..range.upper.toFloat(),
                    modifier = Modifier.width(128.dp).semantics { contentDescription = "Exposure compensation" },
                )
            }
            if (camera.focusLocked) {
                TextButton(onClick = withCameraTick(camera::unlockFocus), modifier = Modifier.rotate(rotation)) { Text("Unlock") }
            }
        }
    }
}

@Composable
private fun Shutter(
    mode: CaptureMode,
    enabled: Boolean,
    keepAppearance: Boolean,
    recording: Boolean,
    finishPanorama: Boolean,
    timerSeconds: Int,
    rotation: Float,
    onTap: () -> Unit,
    onHold: () -> Unit,
    compact: Boolean,
) {
    val label = when {
        recording -> "Stop recording"
        finishPanorama -> "Finish panorama"
        mode.video -> "Start recording"
        else -> "Take photo"
    }
    val showTimer = timerSeconds > 0 && !recording && !finishPanorama
    val description = if (showTimer) "$label, $timerSeconds-second timer" else label
    val ring by animateColorAsState(
        when (mode) {
            CaptureMode.SLOW_MO -> SlowMotionYellow
            CaptureMode.TIME_LAPSE -> TimeLapsePurple
            else -> if (recording || mode.video) RecordingRed else Color.White
        },
        label = "Shutter ring",
    )
    val center = if (recording) RecordingRed else Color.White
    val opacity = if (enabled || keepAppearance) 1f else 0.45f
    Box(
        Modifier.size(if (compact) 64.dp else 80.dp)
            .clip(CircleShape)
            .background(Control)
            .border(3.dp, ring.copy(alpha = opacity), CircleShape)
            .semantics { contentDescription = description }
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = label,
                onClick = onTap,
                onLongClickLabel = "Start recording",
                onLongClick = onHold.takeIf { !recording && mode == CaptureMode.PHOTO },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(if (recording || finishPanorama) 28.dp else if (compact) 48.dp else 60.dp)
                .background(
                    center.copy(alpha = opacity),
                    if (recording || finishPanorama) RoundedCornerShape(6.dp) else CircleShape,
                ),
        )
        if (showTimer) {
            Text("${timerSeconds}s", color = Color(0xFF414147), fontWeight = FontWeight.SemiBold,
                modifier = Modifier.rotate(rotation).clearAndSetSemantics {})
        }
    }
}

@Composable
private fun ZoomControl(camera: CameraSession, compact: Boolean, rotation: Float) {
    val presets = camera.zoomPresets()
    val view = LocalView.current
    val slots = if (compact) presets else presets.asReversed()
    val zoom = camera.zoom
    val lens = camera.lens
    val mode = camera.mode
    val magnification = zoom * (lens?.nativeMagnification ?: 1f)
    var dragZoom by remember(camera, lens, mode, zoom) { mutableStateOf<ZoomChoice?>(null) }
    val selectedZoom = dragZoom?.magnification ?: magnification
    val active = slots.indices.minBy { abs(slots[it].magnification - selectedZoom) }
    val formatter = remember {
        NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    }
    fun display(ratio: Float): String = "${formatter.format(ratio)}×"
    fun selectZoom(choice: ZoomChoice) {
        dragZoom = null
        camera.selectZoomPreset(choice)
    }
    fun nextPreset(current: Float, direction: Int): ZoomChoice? {
        if (camera.state != CameraState.READY && camera.state != CameraState.RECORDING) return null
        return if (direction > 0) presets.firstOrNull { it.magnification > current + 0.015f }
            else presets.lastOrNull { it.magnification < current - 0.015f }
    }
    fun step(direction: Int): Boolean {
        val next = nextPreset(magnification, direction) ?: return false
        view.cameraTick()
        selectZoom(next)
        return true
    }
    val swipe = Modifier.pointerInput(camera, presets, compact, lens, mode, zoom) {
        val threshold = 30.dp.toPx()
        var travel = 0f
        val onDragEnd: () -> Unit = {
            val target = dragZoom
            dragZoom = null
            if (target != null && camera.zoom == zoom && camera.lens == lens && camera.mode == mode) {
                camera.selectZoomPreset(target)
            }
        }
        val onDrag: (PointerInputChange, Float) -> Unit = { change, amount ->
            change.consume()
            travel += if (compact) amount else -amount
            while (abs(travel) >= threshold) {
                val direction = if (travel > 0) 1 else -1
                nextPreset(dragZoom?.magnification ?: magnification, direction)?.let { next ->
                    view.cameraTick()
                    dragZoom = next
                }
                travel -= direction * threshold
            }
        }
        if (compact) {
            detectHorizontalDragGestures(
                onDragStart = { travel = 0f }, onDragEnd = onDragEnd,
                onDragCancel = { dragZoom = null }, onHorizontalDrag = onDrag,
            )
        } else {
            detectVerticalDragGestures(
                onDragStart = { travel = 0f }, onDragEnd = onDragEnd,
                onDragCancel = { dragZoom = null }, onVerticalDrag = onDrag,
            )
        }
    }.semantics {
        contentDescription = "Zoom ${display(selectedZoom)}"
        customActions = listOf(
            CustomAccessibilityAction("Zoom in") { step(1) },
            CustomAccessibilityAction("Zoom out") { step(-1) },
        )
    }

    val slotWidth = 48.dp
    val slotHeight = 44.dp
    val indicatorOffset by animateDpAsState(
        targetValue = if (compact) slotWidth * active else slotHeight * active,
        label = "Zoom selection",
    )
    val pill = swipe.clip(RoundedCornerShape(30.dp)).background(Control.copy(alpha = 0.30f))
    Box(pill.padding(3.dp)) {
        Box(
            Modifier.offset {
                val pixels = indicatorOffset.roundToPx()
                if (compact) IntOffset(pixels, 0) else IntOffset(0, pixels)
            }.size(slotWidth, slotHeight).clip(CircleShape).background(Accent),
        )
        if (compact) {
            Row {
                slots.forEachIndexed { index, choice ->
                    ZoomPreset(display(choice.magnification), index == active, rotation) { selectZoom(choice) }
                }
            }
        } else {
            Column {
                slots.forEachIndexed { index, choice ->
                    ZoomPreset(display(choice.magnification), index == active, rotation) { selectZoom(choice) }
                }
            }
        }
    }
}

@Composable
private fun ZoomPreset(label: String, selected: Boolean, rotation: Float, action: () -> Unit) {
    TextButton(
        onClick = withCameraTick(action),
        modifier = Modifier.size(48.dp, 44.dp).semantics { this.selected = selected },
        contentPadding = PaddingValues(0.dp),
    ) {
        Text(
            label, Modifier.rotate(rotation),
            color = if (selected) OnAccent else Color.White,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun RecordingTimer(start: Long, modifier: Modifier = Modifier) {
    var elapsed by remember(start) { mutableLongStateOf(0L) }
    LaunchedEffect(start) {
        while (true) {
            elapsed = (SystemClock.elapsedRealtime() - start) / 1_000
            delay(200)
        }
    }
    Row(
        modifier.clip(CircleShape).background(RecordingRed).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        val duration = if (elapsed >= 3_600) {
            String.format(Locale.getDefault(), "%d:%02d:%02d", elapsed / 3_600, elapsed / 60 % 60, elapsed % 60)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", elapsed / 60, elapsed % 60)
        }
        Text(duration, color = Background,
            modifier = Modifier.semantics { contentDescription = "Recording, $duration" },
            fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CaptureThumbnail(
    capture: SavedCapture?,
    enabled: Boolean,
    open: (SavedCapture) -> Unit,
    modifier: Modifier,
) {
    val resolver = LocalContext.current.contentResolver
    val thumbnail by produceState<android.graphics.Bitmap?>(null, capture) {
        value = if (capture == null) null else withContext(Dispatchers.IO) {
            runCatching {
                if (capture.mimeType == DngMimeType) {
                    ImageDecoder.decodeBitmap(captureImageSource(resolver, capture)) { decoder, info, _ ->
                        val scale = min(1f, 120f / maxOf(info.size.width, info.size.height))
                        decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1))
                    }
                } else {
                    resolver.loadThumbnail(capture.uri, Size(120, 120), null)
                }
            }.getOrNull()
        }
    }
    Box(
        modifier.size(52.dp).clip(RoundedCornerShape(15.dp)).background(Control)
            .combinedClickable(
                enabled = enabled && capture != null,
                role = Role.Button,
                onClick = withCameraTick { capture?.let(open) },
                onClickLabel = "Open latest capture",
            ).semantics { contentDescription = if (capture == null) "No captures this session" else "Latest capture" },
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = thumbnail
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            GalleryIcon()
        }
    }
}

@Composable
private fun GalleryIcon() {
    Canvas(Modifier.size(24.dp)) {
        val stroke = 1.5.dp.toPx()
        drawRoundRect(Accent, Offset(stroke, stroke), DrawSize(size.width - 2 * stroke, size.height - 2 * stroke),
            cornerRadius = CornerRadius(3.dp.toPx()), style = Stroke(stroke))
        drawCircle(Accent, size.width * 0.075f, Offset(size.width * 0.35f, size.height * 0.33f))
        drawPath(Path().apply {
            moveTo(size.width * 0.15f, size.height * 0.78f)
            lineTo(size.width * 0.44f, size.height * 0.52f)
            lineTo(size.width * 0.57f, size.height * 0.66f)
            lineTo(size.width * 0.78f, size.height * 0.43f)
            lineTo(size.width * 0.88f, size.height * 0.53f)
        }, Accent, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}
