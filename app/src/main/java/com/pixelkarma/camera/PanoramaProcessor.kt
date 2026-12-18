package com.pixelkarma.camera

import android.graphics.Bitmap
import android.os.Handler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

internal class PanoramaProcessor(
    private val handler: Handler,
    private val savePhoto: (ByteArray, Int) -> SavedCapture,
    private val onSaved: (Result<SavedCapture>) -> Unit,
) {
    // Use one worker to keep captures in sweep order and keep the stitcher off the UI thread.
    private val worker = Executors.newSingleThreadExecutor()
    private var sweep: Sweep? = null

    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var saving by mutableStateOf(false)
        private set

    private class Sweep(val stitcher: PanoramaStitcher) {
        @Volatile var cancelled = false
        @Volatile var finished = false
        var failure: Throwable? = null
    }

    fun add(frame: PanoramaFrame, orientation: Int, focalRatio: Float, filter: PhotoFilter) {
        val job = sweep ?: Sweep(PanoramaStitcher(orientation, focalRatio, filter)).also { sweep = it }
        worker.execute {
            if (job.cancelled || job.failure != null) return@execute
            runCatching {
                job.stitcher.append(frame)
                if (job.cancelled || job.finished) null else job.stitcher.preview()
            }.onSuccess { bitmap ->
                if (bitmap == null) return@onSuccess
                handler.post {
                    if (sweep === job && !saving) preview = bitmap else bitmap.recycle()
                }
            }.onFailure { job.failure = it }
        }
    }

    fun finish(quality: JpegQuality) {
        val job = sweep ?: return
        job.finished = true
        preview = null
        saving = true
        worker.execute {
            val result = runCatching {
                job.failure?.let { throw it }
                savePhoto(job.stitcher.jpeg(quality), job.stitcher.orientation)
            }
            job.stitcher.close()
            handler.post {
                sweep = null
                saving = false
                onSaved(result)
            }
        }
    }

    fun cancel() {
        if (saving) return
        val job = sweep ?: return
        sweep = null
        preview = null
        job.cancelled = true
        worker.execute { job.stitcher.close() }
    }

    fun close() {
        cancel()
        worker.shutdown()
    }
}
