package com.pixelkarma.camera

import android.os.SystemClock
import android.util.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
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
            Button(onClick = allowCamera, modifier = Modifier.rotate(rotation)) { Text("Allow camera access") }
        }
    }
}

@Composable
internal fun CameraScreen(
    camera: CameraSession,
    rotation: Float,
    tilt: Float,
    startVideo: () -> Unit,
    openCapture: (SavedCapture) -> Unit,
) {
    val recording = camera.state == CameraState.RECORDING
    val ready = camera.state == CameraState.READY
    val configurable = ready || camera.state == CameraState.ERROR
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val compact = with(LocalDensity.current) { windowHeight.toDp() < 480.dp }
    val message = camera.message
    val focus = camera.focusPoint
    LaunchedEffect(focus, camera.focusLocked, camera.exposure) {
        if (focus != null && !camera.focusLocked) {
            delay(4_000)
            camera.hideFocusIndicator()
        }
    }

    Box(Modifier.fillMaxSize().background(Background)) {
        AndroidView(factory = { camera.previewView() }, modifier = Modifier.fillMaxSize())
        ViewfinderGuides(camera, tilt)
        if (focus != null && camera.focusAvailable && ready) FocusControls(camera, rotation)
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
            SettingsControl(camera, rotation, Modifier.align(Alignment.TopStart).padding(top = 8.dp))
            if (recording) {
                RecordingTimer(camera.recordingStart, Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
            }
            val guidance = camera.panoramaGuidance
            if (guidance != null) {
                Text(guidance, Modifier.align(Alignment.TopCenter).padding(top = 64.dp)
                    .clip(CircleShape).background(Control).padding(horizontal = 12.dp, vertical = 8.dp))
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
                    FilledTonalButton(onClick = camera::retry, modifier = Modifier.rotate(rotation)) { Text("Retry") }
                }
            }
            val processingPhoto = camera.state == CameraState.TAKING_PHOTO &&
                (camera.mode.extension != null || camera.mode == CaptureMode.PANORAMA && !camera.panoramaActive)
            if (camera.state == CameraState.LOADING || camera.state == CameraState.STARTING_VIDEO || processingPhoto) {
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), strokeWidth = 3.dp)
            }

            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = if (compact) 4.dp else 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (message != null) {
                    Snackbar(action = { TextButton(onClick = camera::dismissMessage) { Text("Dismiss", Modifier.rotate(rotation)) } }) {
                        Text(message)
                    }
                }
                Box(Modifier.fillMaxWidth().height(if (compact) 52.dp else 142.dp)) {
                    if ((ready || recording) && camera.zoomAvailable && camera.zoomPresets().size > 1) {
                        Box(Modifier.align(Alignment.BottomCenter)) { ZoomControl(camera, compact, rotation) }
                    }
                    if (!recording && camera.state != CameraState.STARTING_VIDEO) {
                        LensControl(camera, configurable && !camera.panoramaActive, rotation, Modifier.align(Alignment.BottomStart))
                        ModeControl(camera, configurable && !camera.panoramaActive, rotation, Modifier.align(Alignment.BottomEnd))
                    }
                }
                Box(Modifier.fillMaxWidth().height(if (compact) 70.dp else 100.dp)) {
                    CaptureThumbnail(
                        camera.lastCapture, ready && !camera.panoramaActive, { camera.lastCapture?.let(openCapture) },
                        Modifier.align(Alignment.BottomStart),
                    )
                    Box(Modifier.align(Alignment.TopCenter)) {
                        Shutter(
                            mode = camera.mode,
                            enabled = ready || recording || camera.panoramaActive,
                            recording = recording,
                            cancelPanorama = camera.panoramaActive,
                            onTap = {
                                when {
                                    recording -> camera.stopVideo()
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
    }
}

@Composable
private fun LensControl(camera: CameraSession, enabled: Boolean, rotation: Float, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    if (camera.lenses.size < 2) return
    Box(modifier) {
        FilledTonalButton(
            onClick = { expanded = true }, enabled = enabled,
            modifier = Modifier.rotate(rotation).semantics { contentDescription = "Select camera" },
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) { Text(camera.displayLens, maxLines = 1) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            camera.lenses.forEach { lens ->
                val label = if (lens.front) "Front" else lens.name
                ControlMenuItem(label, rotation, camera.displayLens == lens.name) {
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
    var more by remember { mutableStateOf(false) }
    Box(modifier) {
        FilledTonalButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.rotate(rotation)
            .semantics { contentDescription = "Capture mode" }, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(camera.mode.label, maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false; more = false }) {
            val primary = listOf(CaptureMode.PHOTO, CaptureMode.VIDEO).filter { it in camera.supportedModes }
            val additional = camera.supportedModes - primary.toSet()
            (if (more) additional else primary).forEach { option ->
                ControlMenuItem(option.label, rotation, option == camera.mode) {
                    expanded = false
                    more = false
                    camera.selectMode(option)
                }
            }
            if (additional.isNotEmpty()) {
                ControlMenuItem(if (more) "Back" else "More", rotation) { more = !more }
            }
        }
    }
}

@Composable
private fun ControlMenuItem(label: String, rotation: Float, selected: Boolean = false, action: () -> Unit) {
    val sideways = rotation.toInt() % 180 != 0
    DropdownMenuItem(
        modifier = Modifier.heightIn(min = if (sideways) 112.dp else 48.dp),
        text = {
            Box(Modifier.fillMaxWidth(), contentAlignment = if (sideways) Alignment.Center else Alignment.CenterStart) {
                Text(label, Modifier.rotate(rotation), maxLines = 1,
                    color = if (selected) Accent else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            }
        },
        onClick = action,
    )
}

private enum class SettingsPage { MAIN, FLASH, TIMER, ASPECT, VIDEO }

@Composable
private fun SettingsControl(camera: CameraSession, rotation: Float, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(SettingsPage.MAIN) }
    val recording = camera.state == CameraState.RECORDING
    val ready = camera.state == CameraState.READY
    Box(modifier) {
        FilledTonalButton(
            onClick = { expanded = true }, enabled = ready || recording,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "Camera settings" },
            contentPadding = PaddingValues(0.dp),
        ) {
            Canvas(Modifier.size(19.dp)) {
                val stroke = 2.dp.toPx()
                for (at in listOf(0.23f, 0.5f, 0.77f)) {
                    drawLine(Color.White, Offset(stroke, size.height * at),
                        Offset(size.width - stroke, size.height * at), stroke, StrokeCap.Round)
                }
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false; page = SettingsPage.MAIN }) {
            if (page != SettingsPage.MAIN) ControlMenuItem("Back", rotation) { page = SettingsPage.MAIN }
            when (page) {
                SettingsPage.MAIN -> {
                    if (camera.mode.video || recording) {
                        if (camera.hasFlash) ControlMenuItem(if (camera.torch) "Torch on" else "Torch off", rotation) { camera.toggleTorch() }
                        if (ready && camera.mode == CaptureMode.VIDEO && camera.videoProfiles.isNotEmpty()) {
                            ControlMenuItem(camera.videoProfile?.label ?: "Video quality", rotation) { page = SettingsPage.VIDEO }
                        }
                    } else if (ready && !camera.panoramaActive) {
                        if (camera.hasFlash && camera.mode == CaptureMode.PHOTO) {
                            ControlMenuItem("Flash ${camera.flash.label.lowercase()}", rotation) { page = SettingsPage.FLASH }
                        }
                        if (camera.mode != CaptureMode.PANORAMA) {
                            ControlMenuItem(if (camera.timer == 0) "Timer off" else "Timer ${camera.timer}s", rotation) { page = SettingsPage.TIMER }
                            ControlMenuItem("Aspect ${camera.aspect.label}", rotation) { page = SettingsPage.ASPECT }
                        }
                    }
                    ControlMenuItem(if (camera.grid) "Grid on" else "Grid off", rotation) { camera.grid = !camera.grid }
                    ControlMenuItem(if (camera.level) "Level on" else "Level off", rotation) { camera.level = !camera.level }
                    if (ready && camera.focusAvailable && !camera.panoramaActive) {
                        ControlMenuItem("Focus center", rotation) { expanded = false; camera.focusCenter() }
                    }
                }
                SettingsPage.FLASH -> PhotoFlash.entries.forEach {
                    ControlMenuItem(it.label, rotation, camera.flash == it) { camera.setPhotoFlash(it); page = SettingsPage.MAIN }
                }
                SettingsPage.TIMER -> listOf(0, 3, 10).forEach {
                    ControlMenuItem(if (it == 0) "Off" else "${it}s", rotation, camera.timer == it) { camera.chooseTimer(it); page = SettingsPage.MAIN }
                }
                SettingsPage.ASPECT -> PhotoAspect.entries.forEach {
                    ControlMenuItem(it.label, rotation, camera.aspect == it) { camera.setPhotoAspect(it); page = SettingsPage.MAIN }
                }
                SettingsPage.VIDEO -> camera.videoProfiles.forEach {
                    ControlMenuItem(it.label, rotation, camera.videoProfile == it) {
                        camera.chooseVideoProfile(it)
                        page = SettingsPage.MAIN
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewfinderGuides(camera: CameraSession, tilt: Float) {
    val focus = camera.focusPoint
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
        if (camera.level) {
            val half = 34.dp.toPx()
            drawLine(Color.White.copy(alpha = 0.65f), center - Offset(half * 1.45f, 0f), center - Offset(half * 1.1f, 0f), 2.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.65f), center + Offset(half * 1.1f, 0f), center + Offset(half * 1.45f, 0f), 2.dp.toPx())
            rotate(-tilt, center) {
                drawLine(if (abs(tilt) <= 1f) Accent else Color.White, center - Offset(half, 0f),
                    center + Offset(half, 0f), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        if (focus != null && camera.focusAvailable) {
            val half = 25.dp.toPx()
            val point = Offset(focus.x * size.width, focus.y * size.height)
            drawRoundRect(Accent, point - Offset(half, half), DrawSize(half * 2, half * 2),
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
    if (!camera.focusLocked && (range == null || range.lower == range.upper)) return
    Row(
        Modifier.absoluteOffset(horizontal, vertical).clip(CircleShape).background(Control).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (range != null && range.lower != range.upper) {
            Slider(
                value = camera.exposure.toFloat(),
                onValueChange = { camera.adjustExposure(it.roundToInt()) },
                valueRange = range.lower.toFloat()..range.upper.toFloat(),
                modifier = Modifier.width(128.dp).semantics { contentDescription = "Exposure compensation" },
            )
        }
        if (camera.focusLocked) {
            TextButton(onClick = camera::unlockFocus, modifier = Modifier.rotate(rotation)) { Text("Unlock") }
        }
    }
}

@Composable
private fun Shutter(
    mode: CaptureMode,
    enabled: Boolean,
    recording: Boolean,
    cancelPanorama: Boolean,
    onTap: () -> Unit,
    onHold: () -> Unit,
    compact: Boolean,
) {
    val label = when {
        recording -> "Stop recording"
        cancelPanorama -> "Cancel panorama"
        mode.video -> "Start recording"
        else -> "Take photo"
    }
    val ring by animateColorAsState(
        if (recording || mode.video) RecordingRed else Color.White,
        label = "Shutter ring",
    )
    val center = if (recording) RecordingRed else Color.White
    Box(
        Modifier.size(if (compact) 64.dp else 80.dp)
            .clip(CircleShape)
            .background(Control)
            .border(3.dp, ring.copy(alpha = if (enabled) 1f else 0.45f), CircleShape)
            .semantics { contentDescription = label }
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
            Modifier.size(if (recording || cancelPanorama) 28.dp else if (compact) 48.dp else 60.dp)
                .background(
                    center.copy(alpha = if (enabled) 1f else 0.45f),
                    if (recording || cancelPanorama) RoundedCornerShape(6.dp) else CircleShape,
                ),
        )
    }
}

@Composable
private fun ZoomControl(camera: CameraSession, compact: Boolean, rotation: Float) {
    val presets = camera.zoomPresets()
    val slots = if (compact) presets else presets.asReversed()
    val zoom = camera.zoom
    val active = slots.indices.minBy { abs(slots[it] - zoom) }
    val magnification = camera.lens?.nativeMagnification ?: 1f
    val formatter = remember {
        NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    }
    fun display(ratio: Float): String = "${formatter.format(ratio * magnification)}×"
    fun step(direction: Int): Boolean {
        val next = if (direction > 0) presets.firstOrNull { it > camera.zoom + 0.015f }
            else presets.lastOrNull { it < camera.zoom - 0.015f }
        if (next == null) return false
        camera.updateZoom(next)
        return true
    }

    val swipe = Modifier.pointerInput(presets) {
        val threshold = 30.dp.toPx()
        var travel = 0f
        detectVerticalDragGestures(
            onDragStart = { travel = 0f },
            onVerticalDrag = { change, amount ->
                change.consume()
                travel += amount
                while (abs(travel) >= threshold) {
                    if (travel < 0) { step(1); travel += threshold }
                    else { step(-1); travel -= threshold }
                }
            },
        )
    }.semantics {
        contentDescription = "Zoom ${display(zoom)}"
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
                slots.forEachIndexed { index, ratio ->
                    ZoomPreset(display(ratio), index == active, rotation) { camera.updateZoom(ratio) }
                }
            }
        } else {
            Column {
                slots.forEachIndexed { index, ratio ->
                    ZoomPreset(display(ratio), index == active, rotation) { camera.updateZoom(ratio) }
                }
            }
        }
    }
}

@Composable
private fun ZoomPreset(label: String, selected: Boolean, rotation: Float, action: () -> Unit) {
    TextButton(
        onClick = action,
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
private fun CaptureThumbnail(capture: SavedCapture?, enabled: Boolean, open: () -> Unit, modifier: Modifier) {
    val resolver = LocalContext.current.contentResolver
    val thumbnail by produceState<android.graphics.Bitmap?>(null, capture) {
        value = if (capture == null) null else withContext(Dispatchers.IO) {
            runCatching { resolver.loadThumbnail(capture.uri, Size(120, 120), null) }.getOrNull()
        }
    }
    Box(
        modifier.size(52.dp).clip(RoundedCornerShape(15.dp)).background(Control)
            .combinedClickable(
                enabled = enabled && capture != null,
                role = Role.Button,
                onClick = open,
                onClickLabel = "Open last capture",
            ).semantics { contentDescription = if (capture == null) "No recent capture" else "Last capture" },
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
