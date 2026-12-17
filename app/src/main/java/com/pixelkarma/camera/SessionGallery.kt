package com.pixelkarma.camera

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Size
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun SessionGallery(camera: CameraSession, onClose: () -> Unit) {
    val captures = camera.sessionCaptures
    val pager = rememberPagerState(initialPage = (captures.size - 1).coerceAtLeast(0)) { captures.size }
    val current = captures.getOrNull(pager.settledPage)
    val scope = rememberCoroutineScope()
    var slideshow by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<SavedCapture?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var deleteFailed by remember { mutableStateOf(false) }

    LaunchedEffect(slideshow, captures.size) {
        while (slideshow && captures.size > 1) {
            delay(3_000)
            if (!pager.isScrollInProgress) {
                val next = (pager.settledPage + 1) % captures.size
                if (next == 0) pager.scrollToPage(0) else pager.animateScrollToPage(next)
            }
        }
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onClose) { Text("Done") }
                Text(if (current == null) "This session" else "${pager.settledPage + 1} / ${captures.size}",
                    style = MaterialTheme.typography.titleSmall, color = Color.White)
                TextButton(
                    enabled = current != null && !deleting && !pager.isScrollInProgress,
                    onClick = {
                        slideshow = false
                        deleteTarget = current
                    },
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
                    CapturePage(captures[page], page == pager.settledPage && !pager.isScrollInProgress,
                        onVideoPlay = { slideshow = false })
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
                        onClick = {
                            slideshow = false
                            scope.launch { pager.animateScrollToPage(pager.settledPage - 1) }
                        },
                    ) { Text("Previous") }
                    TextButton(onClick = { slideshow = !slideshow }) {
                        Text(if (slideshow) "Pause slideshow" else "Play slideshow")
                    }
                    TextButton(
                        enabled = pager.settledPage < captures.lastIndex && !pager.isScrollInProgress,
                        onClick = {
                            slideshow = false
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
            text = { Text("This removes it from this session and from your phone’s gallery.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    deleting = true
                    camera.deleteCapture(target) { success ->
                        deleting = false
                        deleteFailed = !success
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }
    if (deleteFailed) {
        AlertDialog(
            onDismissRequest = { deleteFailed = false },
            title = { Text("Couldn’t delete the capture") },
            confirmButton = { TextButton(onClick = { deleteFailed = false }) { Text("OK") } },
        )
    }
}

@Composable
private fun CapturePage(capture: SavedCapture, current: Boolean, onVideoPlay: () -> Unit) {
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
                    val scale = minOf(1f, width.toFloat() / info.size.width, height.toFloat() / info.size.height)
                    decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1))
                }
                CapturePreview.Loaded(bitmap)
            }.getOrElse { CapturePreview.Unavailable }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (val image = preview) {
            is CapturePreview.Loaded -> Image(image.bitmap.asImageBitmap(), if (video) "Captured video" else "Captured photo",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            CapturePreview.Loading -> Unit
            CapturePreview.Unavailable -> if (!video) {
                Text("This photo is unavailable.", color = Color.White, textAlign = TextAlign.Center)
            }
        }
        if (video) {
            FilledTonalButton(onClick = { playbackFailed = false; onVideoPlay(); play = true }) {
                Text(if (playbackFailed) "Retry video" else "Play video")
            }
        }
    }
}

private sealed interface CapturePreview {
    data object Loading : CapturePreview
    data object Unavailable : CapturePreview
    data class Loaded(val bitmap: Bitmap) : CapturePreview
}
