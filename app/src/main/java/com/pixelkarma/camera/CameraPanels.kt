package com.pixelkarma.camera

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsButton(camera: CameraSession, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(
        onClick = withCameraTick(onOpen),
        enabled = (camera.state == CameraState.READY && !camera.panoramaActive) ||
            camera.state == CameraState.RECORDING,
        colors = viewfinderButtonColors(camera),
        modifier = modifier.size(52.dp).semantics { contentDescription = "Camera settings" },
        contentPadding = PaddingValues(0.dp),
    ) {
        val color = MaterialTheme.colorScheme.onSecondaryContainer
        Canvas(Modifier.size(22.dp)) {
            val stroke = 2.dp.toPx()
            drawCircle(color, radius = 7.dp.toPx(), style = Stroke(stroke))
            drawCircle(color, radius = 2.5.dp.toPx(), style = Stroke(stroke))
            repeat(8) { tooth ->
                rotate(tooth * 45f) {
                    drawLine(color, Offset(center.x, 1.5.dp.toPx()),
                        Offset(center.x, 4.dp.toPx()), stroke, StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
internal fun CameraPanel(
    title: String,
    visible: Boolean,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(enabled = visible, onBack = onClose)
    val close by rememberUpdatedState(onClose)
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.fillMaxSize(),
        enter = slideInHorizontally { it },
        exit = slideOutHorizontally { it },
    ) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                .semantics { paneTitle = title }
                .pointerInput(Unit) {
                    var distance = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { distance = 0f },
                        onDragEnd = { if (distance >= 72.dp.toPx()) close() },
                    ) { _, amount -> distance += amount }
                }
                .safeDrawingPadding(),
        ) {
            TextButton(
                onClick = withCameraTick(onClose),
                modifier = Modifier.padding(horizontal = 8.dp).semantics { contentDescription = "Back from $title" },
            ) {
                Text("< $title", style = MaterialTheme.typography.titleMedium)
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun CameraSettingsContent(
    camera: CameraSession,
    keepAwake: Boolean,
    setKeepAwake: (Boolean) -> Unit,
    showStatusBar: Boolean,
    setShowStatusBar: (Boolean) -> Unit,
    galleryDestination: GalleryDestination,
    setGalleryDestination: (GalleryDestination) -> Unit,
) {
    val ready = camera.state == CameraState.READY
    SettingSwitch("Keep camera awake", keepAwake, setKeepAwake)
    SettingSwitch("Show status bar", showStatusBar, setShowStatusBar)
    SettingChoices("Photo output", PhotoOutput.entries, camera.photoOutput, PhotoOutput::label,
        camera::choosePhotoOutput, enabled = ready || camera.state == CameraState.RECORDING)
    if (camera.photoOutput.includesDng) {
        val outputDescription = if (!camera.rawAvailable) {
            "This lens or mode saves JPEG. Switch to a RAW-capable lens in Photo mode for DNG."
        } else if (camera.photoOutput == PhotoOutput.JPEG_AND_DNG) {
            "Saves two files, a finished JPEG and a RAW original."
        } else {
            "Saves one DNG containing the RAW original and finished JPEG."
        }
        Text(outputDescription, style = MaterialTheme.typography.bodySmall)
    }
    SettingChoices("JPEG quality", JpegQuality.entries, camera.jpegQuality, JpegQuality::label, camera::chooseJpegQuality)
    SettingSwitch("Grid", camera.grid) { camera.grid = it }
    SettingSwitch("Level", camera.level) { camera.level = it }
    SettingSwitch("Focus peaking", camera.focusPeaking) { camera.focusPeaking = it }
    SettingSwitch("Zebra stripes", camera.zebra) { camera.zebra = it }
    if (camera.zebra) {
        SettingChoices("Zebra level", listOf(90, 95, 100), camera.zebraThreshold,
            { "$it%" }, { camera.zebraThreshold = it })
    }
    GalleryDestinationSetting(galleryDestination, setGalleryDestination)
    if (camera.videoProfiles.isNotEmpty()) {
        Text("Video resolution and frame rate", style = MaterialTheme.typography.titleSmall)
        Column(Modifier.selectableGroup()) {
            camera.videoProfiles.forEach { profile ->
                val selected = camera.videoProfile == profile
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = selected, enabled = ready, role = Role.RadioButton,
                        onClick = withCameraTick { camera.chooseVideoProfile(profile) },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = selected, onClick = null, enabled = ready)
                    Text(profile.label)
                }
            }
        }
    } else Text("Video is unavailable on this lens.")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryDestinationSetting(current: GalleryDestination, select: (GalleryDestination) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val view = LocalView.current
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = {
            if (it) view.cameraTick()
            expanded = it
        },
    ) {
        OutlinedTextField(
            value = current.label,
            onValueChange = {},
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            readOnly = true,
            label = { Text("Open thumbnail in") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            GalleryDestination.entries.forEach { destination ->
                DropdownMenuItem(
                    text = { Text(destination.label) },
                    onClick = withCameraTick {
                        select(destination)
                        expanded = false
                    },
                    modifier = Modifier.semantics { selected = destination == current },
                )
            }
        }
    }
}

@Composable
private fun <T> SettingChoices(
    title: String,
    options: List<T>,
    current: T,
    label: (T) -> String,
    select: (T) -> Unit,
    enabled: Boolean = true,
) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                FilterChip(
                    selected = current == option,
                    enabled = enabled,
                    onClick = withCameraTick { select(option) },
                    label = { Text(label(option)) },
                )
            }
        }
    }
}

@Composable
private fun SettingSwitch(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Switch(checked = checked, onCheckedChange = { view.cameraTick(); change(it) },
            modifier = Modifier.semantics { contentDescription = title })
    }
}
