package com.pixelkarma.camera

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun PhotoFilterGrid(camera: CameraSession) {
    val previews by produceState<Map<PhotoFilter, ImageBitmap>>(emptyMap(), camera, camera.state) {
        repeat(4) {
            val sample = camera.sampleViewfinder()
            if (sample != null) {
                val tiles = try {
                    withContext(Dispatchers.Default) { filterPreviews(sample.bitmap) }
                } finally {
                    sample.bitmap.recycle()
                }
                if (camera.isCurrentViewfinderFrame(sample)) value = tiles
                return@produceState
            }
            delay(125)
        }
    }
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Applies to photos", style = MaterialTheme.typography.labelMedium)
        PhotoFilter.entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { filter ->
                    val selected = camera.photoFilter == filter
                    val colors = MaterialTheme.colorScheme
                    val shape = RoundedCornerShape(10.dp)
                    Column(
                        Modifier.weight(1f).clip(shape)
                            .background(if (selected) colors.secondaryContainer else colors.surfaceContainer)
                            .border(
                                if (selected) 2.dp else 1.dp,
                                if (selected) colors.primary else colors.outlineVariant,
                                shape,
                            )
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = withCameraTick { camera.photoFilter = filter },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                            previews[filter]?.let { image ->
                                Image(image, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                        }
                        Text(filter.label, Modifier.padding(vertical = 7.dp), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

private fun filterPreviews(source: Bitmap): Map<PhotoFilter, ImageBitmap> {
    val edge = minOf(source.width, source.height, 240)
    val pixels = IntArray(edge * edge)
    source.getPixels(pixels, 0, edge, (source.width - edge) / 2, (source.height - edge) / 2, edge, edge)
    return PhotoFilter.entries.associateWith { filter ->
        val colors = pixels.copyOf()
        filter.apply(colors)
        Bitmap.createBitmap(colors, edge, edge, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}
