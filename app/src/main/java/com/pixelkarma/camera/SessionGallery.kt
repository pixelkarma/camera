package com.pixelkarma.camera

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Size
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val GalleryPhotoMaxEdge = 3072
private const val GalleryPhotoMaxZoom = 4f

@Composable
internal fun SessionGallery(camera: CameraSession, showStatusBar: Boolean, onClose: () -> Unit) {
    val captures = camera.sessionCaptures
    val pager = rememberPagerState(initialPage = (captures.size - 1).coerceAtLeast(0)) { captures.size }
    val current = captures.getOrNull(pager.settledPage)
    val scope = rememberCoroutineScope()
    var deleteTarget by remember { mutableStateOf<SavedCapture?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var deleteFailed by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val galleryWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(galleryWindow, showStatusBar) { galleryWindow?.setCameraStatusBarVisible(showStatusBar) }
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = withCameraTick(onClose)) { Text("Done") }
                Text(if (current == null) "This session" else "${pager.settledPage + 1} / ${captures.size}",
                    style = MaterialTheme.typography.titleSmall, color = Color.White)
                TextButton(
                    enabled = current != null && !deleting && !pager.isScrollInProgress,
                    onClick = withCameraTick { deleteTarget = current },
                ) { Text("Delete", color = if (current != null && !deleting) MaterialTheme.colorScheme.error else Color.Gray) }
            }
            if (captures.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("No captures this session", color = Color.White)
                }
            } else {
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    key = { captures[it].uri },
                ) { page ->
                    CapturePage(captures[page], page == pager.settledPage && !pager.isScrollInProgress)
                }
            }
            if (captures.size > 1) {
                Row(
                    Modifier.fillMaxWidth().padding(6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = pager.settledPage > 0 && !pager.isScrollInProgress,
                        onClick = withCameraTick {
                            scope.launch { pager.animateScrollToPage(pager.settledPage - 1) }
                        },
                    ) { Text("Previous") }
                    TextButton(
                        enabled = pager.settledPage < captures.lastIndex && !pager.isScrollInProgress,
                        onClick = withCameraTick {
                            scope.launch { pager.animateScrollToPage(pager.settledPage + 1) }
                        },
                    ) { Text("Next") }
                }
            }
        }
    }
    val target = deleteTarget
    if (target != null) {
        val type = if (target.mimeType.startsWith("video/")) "video" else "photo"
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete $type?") },
            text = {
                Text(if (target.rawOriginal != null) "This deletes the JPEG and its DNG original."
                    else "This removes it from this session and from your phone’s gallery.")
            },
            confirmButton = {
                TextButton(onClick = withCameraTick {
                    deleteTarget = null
                    deleting = true
                    camera.deleteCapture(target) { success ->
                        deleting = false
                        deleteFailed = !success
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = withCameraTick { deleteTarget = null }) { Text("Cancel") } },
        )
    }
    if (deleteFailed) {
        AlertDialog(
            onDismissRequest = { deleteFailed = false },
            title = { Text("Couldn’t delete the capture") },
            confirmButton = { TextButton(onClick = withCameraTick { deleteFailed = false }) { Text("OK") } },
        )
    }
}

@Composable
private fun CapturePage(capture: SavedCapture, current: Boolean) {
    val video = capture.mimeType.startsWith("video/")
    var play by remember(capture, current) { mutableStateOf(false) }
    var playbackFailed by remember(capture) { mutableStateOf(false) }
    if (video && play && current) {
        AndroidView(
            factory = { context ->
                VideoView(context).apply {
                    setMediaController(MediaController(context))
                    setOnPreparedListener { start() }
                    setOnErrorListener { _, _, _ ->
                        playbackFailed = true
                        play = false
                        true
                    }
                    setVideoURI(capture.uri)
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = VideoView::stopPlayback,
        )
        return
    }

    val resolver = LocalContext.current.contentResolver
    val bounds = LocalWindowInfo.current.containerSize
    val preview by produceState<CapturePreview>(CapturePreview.Loading, capture, bounds) {
        value = CapturePreview.Loading
        value = withContext(Dispatchers.IO) {
            runCatching {
                val width = bounds.width.coerceIn(1, 1920)
                val height = bounds.height.coerceIn(1, 1920)
                val bitmap = if (video) resolver.loadThumbnail(capture.uri, Size(width, height), null)
                else ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, capture.uri)) { decoder, info, _ ->
                    val photoWidth = (width * 2).coerceAtMost(GalleryPhotoMaxEdge)
                    val photoHeight = (height * 2).coerceAtMost(GalleryPhotoMaxEdge)
                    val scale = minOf(1f, photoWidth.toFloat() / info.size.width, photoHeight.toFloat() / info.size.height)
                    decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1))
                }
                CapturePreview.Loaded(bitmap)
            }.getOrElse { CapturePreview.Unavailable }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (val image = preview) {
            is CapturePreview.Loaded -> if (video) {
                Image(image.bitmap.asImageBitmap(), "Captured video", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else {
                ZoomablePhoto(image.bitmap)
            }
            CapturePreview.Loading -> Unit
            CapturePreview.Unavailable -> if (!video) {
                Text("This photo is unavailable.", color = Color.White, textAlign = TextAlign.Center)
            }
        }
        if (video) {
            FilledTonalButton(onClick = withCameraTick { playbackFailed = false; play = true }) {
                Text(if (playbackFailed) "Retry video" else "Play video")
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(bitmap: Bitmap) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(bitmap, viewport) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap, viewport) { mutableStateOf(Offset.Zero) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val transform = rememberTransformableState { zoomChange, panChange, _ ->
        val nextZoom = (zoom * zoomChange).coerceIn(1f, GalleryPhotoMaxZoom)
        val fit = minOf(viewport.width.toFloat() / bitmap.width, viewport.height.toFloat() / bitmap.height)
        val maxX = ((bitmap.width * fit * nextZoom - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((bitmap.height * fit * nextZoom - viewport.height) / 2f).coerceAtLeast(0f)
        val nextOffset = offset * (nextZoom / zoom) + panChange
        offset = Offset(nextOffset.x.coerceIn(-maxX, maxX), nextOffset.y.coerceIn(-maxY, maxY))
        zoom = nextZoom
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { viewport = it }
            .transformable(transform, canPan = { zoom > 1f }, lockRotationOnZoomPan = true),
    ) {
        Image(
            image,
            contentDescription = "Captured photo",
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = offset.x
                translationY = offset.y
            },
            contentScale = ContentScale.Fit,
        )
    }
}

private sealed interface CapturePreview {
    data object Loading : CapturePreview
    data object Unavailable : CapturePreview
    data class Loaded(val bitmap: Bitmap) : CapturePreview
}
