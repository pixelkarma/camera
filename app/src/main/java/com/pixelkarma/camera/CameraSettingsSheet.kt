package com.pixelkarma.camera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private enum class SettingsTab(val title: String) {
    PHOTO("Photo"), VIDEO("Video"), VIEWFINDER("Viewfinder")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsControl(camera: CameraSession, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(SettingsTab.PHOTO) }
    val recording = camera.state == CameraState.RECORDING
    val ready = camera.state == CameraState.READY
    Box(modifier) {
        FilledTonalButton(
            onClick = {
                tab = if (camera.mode.video || recording) SettingsTab.VIDEO else SettingsTab.PHOTO
                expanded = true
            },
            enabled = (ready && !camera.panoramaActive) || recording,
            colors = viewfinderButtonColors(camera),
            modifier = Modifier.size(52.dp).semantics { contentDescription = "Camera settings" },
            contentPadding = PaddingValues(0.dp),
        ) {
            val color = MaterialTheme.colorScheme.onSecondaryContainer
            Canvas(Modifier.size(19.dp)) {
                val stroke = 2.dp.toPx()
                for (at in listOf(0.23f, 0.5f, 0.77f)) {
                    drawLine(color, Offset(stroke, size.height * at),
                        Offset(size.width - stroke, size.height * at), stroke, StrokeCap.Round)
                }
            }
        }
    }
    if (expanded) {
        ModalBottomSheet(
            onDismissRequest = { expanded = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Camera settings", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { expanded = false }) { Text("Done") }
            }
            PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                SettingsTab.entries.forEach { option ->
                    Tab(selected = tab == option, onClick = { tab = option }, text = { Text(option.title) })
                }
            }
            val scroll = remember(tab) { androidx.compose.foundation.ScrollState(0) }
            Column(
                Modifier.fillMaxWidth().heightIn(min = 270.dp, max = 400.dp)
                    .verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    SettingsTab.PHOTO -> {
                        if (camera.hasFlash) {
                            SettingChoices("Flash", PhotoFlash.entries, camera.flash, ready, { it.label }, camera::setPhotoFlash)
                        }
                        SettingChoices("Timer", listOf(0, 3, 10), camera.timer, ready,
                            { if (it == 0) "Off" else "${it}s" }, camera::chooseTimer)
                        SettingChoices("Aspect ratio", PhotoAspect.entries, camera.aspect, ready,
                            { it.label }, camera::setPhotoAspect)
                    }
                    SettingsTab.VIDEO -> {
                        if (camera.hasFlash) {
                            SettingSwitch("Torch", camera.torch, ready || recording) { camera.toggleTorch() }
                        }
                        if (camera.videoProfiles.isNotEmpty()) {
                            Text("Resolution and frame rate", style = MaterialTheme.typography.titleSmall)
                            Column(Modifier.selectableGroup()) {
                                camera.videoProfiles.forEach { profile ->
                                    val selected = camera.videoProfile == profile
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                            selected = selected, enabled = ready, role = Role.RadioButton,
                                            onClick = { camera.chooseVideoProfile(profile) },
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
                    SettingsTab.VIEWFINDER -> {
                        SettingSwitch("Grid", camera.grid, true) { camera.grid = it }
                        SettingSwitch("Level", camera.level, true) { camera.level = it }
                        TextButton(
                            enabled = ready && camera.focusAvailable,
                            onClick = { expanded = false; camera.focusCenter() },
                        ) { Text("Focus center") }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> SettingChoices(
    title: String,
    options: List<T>,
    current: T,
    enabled: Boolean,
    label: (T) -> String,
    select: (T) -> Unit,
) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                FilterChip(
                    selected = current == option,
                    enabled = enabled,
                    onClick = { select(option) },
                    label = { Text(label(option)) },
                )
            }
        }
    }
}

@Composable
private fun SettingSwitch(title: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Switch(checked = checked, enabled = enabled, onCheckedChange = change,
            modifier = Modifier.semantics { contentDescription = title })
    }
}
