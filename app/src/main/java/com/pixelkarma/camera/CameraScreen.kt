package com.pixelkarma.camera

import android.os.SystemClock
import android.util.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as DrawSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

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
internal fun PermissionScreen(allowCamera: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Background).safeDrawingPadding(),
        contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("PkCamera", style = MaterialTheme.typography.headlineMedium)
            Text("Allow camera access to take photos and videos.", textAlign = TextAlign.Center)
            Button(onClick = allowCamera) { Text("Allow camera access") }
        }
    }
}

@Composable
internal fun CameraScreen(camera: CameraSession, startVideo: () -> Unit, openCapture: (SavedCapture) -> Unit) {
    val recording = camera.state == CameraState.RECORDING
    val ready = camera.state == CameraState.READY
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val compact = with(LocalDensity.current) { windowHeight.toDp() < 480.dp }
    var lensMenu by remember { mutableStateOf(false) }
    val message = camera.message

    Box(Modifier.fillMaxSize().background(Background)) {
        AndroidView(factory = { camera.previewView() }, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
            if (recording) {
                RecordingTimer(camera.recordingStart, Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
            }

            if (camera.state == CameraState.ERROR) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Camera unavailable")
                    FilledTonalButton(onClick = camera::retry) { Text("Retry") }
                }
            }

            if (camera.state == CameraState.LOADING || camera.state == CameraState.STARTING_VIDEO) {
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), strokeWidth = 3.dp)
            }

            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = if (compact) 4.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (message != null) {
                    Snackbar(action = { TextButton(onClick = camera::dismissMessage) { Text("Dismiss") } }) {
                        Text(message)
                    }
                }
                if ((ready || recording) && camera.zoomPresets().size > 1) {
                    ZoomControl(camera, compact)
                }
                if (!recording && camera.state != CameraState.STARTING_VIDEO) {
                    ModeControl(camera.mode, ready || camera.state == CameraState.ERROR, camera::selectMode)
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CaptureThumbnail(
                        camera.lastCapture, ready, { camera.lastCapture?.let(openCapture) },
                        Modifier.align(Alignment.CenterStart),
                    )
                    Shutter(
                        mode = camera.mode,
                        enabled = ready || recording,
                        recording = recording,
                        onTap = {
                            when {
                                recording -> camera.stopVideo()
                                camera.mode == CaptureMode.VIDEO -> startVideo()
                                else -> camera.takePhoto()
                            }
                        },
                        onHold = startVideo,
                        compact = compact,
                    )
                    Box(Modifier.align(Alignment.CenterEnd)) {
                        if (camera.lenses.size > 1 && !recording) {
                            FilledTonalButton(
                                onClick = { lensMenu = true },
                                enabled = ready || camera.state == CameraState.ERROR,
                                modifier = Modifier.semantics { contentDescription = "Select camera" },
                            ) {
                                Text(camera.displayLens, maxLines = 1)
                            }
                            DropdownMenu(expanded = lensMenu, onDismissRequest = { lensMenu = false }) {
                                camera.lenses.forEach { lens ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(lens.name, fontWeight = if (lens.name == camera.displayLens)
                                                FontWeight.Bold else FontWeight.Normal)
                                        },
                                        onClick = { lensMenu = false; camera.selectLens(lens) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeControl(mode: CaptureMode, enabled: Boolean, select: (CaptureMode) -> Unit) {
    Row(
        Modifier.clip(CircleShape).background(Control).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CaptureMode.entries.forEach { option ->
            TextButton(enabled = enabled, onClick = { select(option) }) {
                Text(
                    option.label,
                    color = if (option == mode) Accent else Color.White,
                    fontWeight = if (option == mode) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun Shutter(
    mode: CaptureMode,
    enabled: Boolean,
    recording: Boolean,
    onTap: () -> Unit,
    onHold: () -> Unit,
    compact: Boolean,
) {
    val label = when {
        recording -> "Stop recording"
        mode == CaptureMode.VIDEO -> "Start recording"
        else -> "Take photo"
    }
    val color by animateColorAsState(if (recording || mode == CaptureMode.VIDEO) RecordingRed else Accent)
    Box(
        Modifier.size(if (compact) 64.dp else 80.dp)
            .clip(CircleShape)
            .background(Control)
            .border(3.dp, color.copy(alpha = if (enabled) 1f else 0.45f), CircleShape)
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
            Modifier.size(if (recording) 28.dp else if (compact) 48.dp else 60.dp)
                .background(
                    color.copy(alpha = if (enabled) 1f else 0.45f),
                    if (recording) RoundedCornerShape(6.dp) else CircleShape,
                ),
        )
    }
}

@Composable
private fun ZoomControl(camera: CameraSession, compact: Boolean) {
    val presets = camera.zoomPresets()
    val zoom = camera.zoom
    val active = presets.indexOfFirst { abs(it - zoom) < 0.015f }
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

    if (compact) {
        Row(
            swipe.clip(CircleShape).background(Control).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            presets.forEachIndexed { index, ratio ->
                ZoomPreset(display(ratio), active == index) { camera.updateZoom(ratio) }
            }
            if (active == -1) ZoomPreset(display(zoom), true, null)
        }
    } else {
        val above = presets.firstOrNull { it > zoom + 0.015f }
        val below = presets.lastOrNull { it < zoom - 0.015f }
        Column(
            swipe.clip(RoundedCornerShape(30.dp)).background(Control).padding(vertical = 2.dp, horizontal = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ZoomPreset(above?.let(::display), false, above?.let { { camera.updateZoom(it) } })
            ZoomPreset(display(zoom), true, null)
            ZoomPreset(below?.let(::display), false, below?.let { { camera.updateZoom(it) } })
        }
    }
}

@Composable
private fun ZoomPreset(label: String?, selected: Boolean, action: (() -> Unit)?) {
    val slot = Modifier.size(48.dp, 40.dp)
    if (label == null) {
        Box(slot)
    } else if (action != null) {
        TextButton(onClick = action, modifier = slot, contentPadding = PaddingValues(0.dp)) {
            Text(label, color = Color.White, maxLines = 1, softWrap = false)
        }
    } else {
        Box(slot.clip(CircleShape).background(if (selected) Accent else Control),
            contentAlignment = Alignment.Center) {
            Text(label, color = OnAccent, fontWeight = FontWeight.Bold, maxLines = 1)
        }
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
