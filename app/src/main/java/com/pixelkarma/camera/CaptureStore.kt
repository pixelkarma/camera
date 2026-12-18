package com.pixelkarma.camera

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

internal const val DngMimeType = "image/x-adobe-dng"

internal data class SavedCapture(val uri: Uri, val mimeType: String, val rawOriginal: Uri? = null)

internal class CaptureStore(private val resolver: ContentResolver) {
    fun create(video: Boolean): SavedCapture {
        val mimeType = if (video) "video/mp4" else "image/jpeg"
        val extension = if (video) "mp4" else "jpg"
        return create("PK_${System.currentTimeMillis()}.$extension", mimeType, video)
    }

    private fun create(name: String, mimeType: String, video: Boolean = false): SavedCapture {
        val collection = if (video) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val directory = if (video) "Movies" else "Pictures"
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$directory/PkCamera")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        return SavedCapture(uri, mimeType)
    }

    private fun publish(capture: SavedCapture) {
        val updated = resolver.update(capture.uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null)
        check(updated == 1)
    }

    fun discard(capture: SavedCapture) {
        capture.rawOriginal?.let { resolver.delete(it, null, null) }
        resolver.delete(capture.uri, null, null)
    }

    fun savePhoto(jpeg: ByteArray, orientation: Int): SavedCapture = saveJpeg(create(video = false), jpeg, orientation)

    fun savePairedJpeg(name: String, jpeg: ByteArray, orientation: Int): SavedCapture =
        saveJpeg(create("$name.jpg", "image/jpeg"), jpeg, orientation)

    fun saveDng(name: String, preview: ByteArray?, orientation: Int, write: (OutputStream) -> Unit): SavedCapture =
        finish(create("$name.dng", DngMimeType)) { capture ->
            requireNotNull(resolver.openOutputStream(capture.uri)).use(write)
            if (preview != null) embedJpeg(capture.uri, preview, orientation)
        }

    private fun embedJpeg(uri: Uri, jpeg: ByteArray, orientation: Int) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val tagged = ByteArrayOutputStream(jpeg.size + 36).also {
            writeJpegWithOrientation(jpeg, orientation, it)
        }.toByteArray()
        val read = requireNotNull(resolver.openFileDescriptor(uri, "r"))
        ParcelFileDescriptor.AutoCloseInputStream(read).use { input ->
            val write = requireNotNull(resolver.openFileDescriptor(uri, "rw"))
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { output ->
                DngPreview(input.channel).attach(output.channel, tagged, bounds.outWidth, bounds.outHeight,
                    exifOrientation(orientation))
            }
        }
    }

    private fun saveJpeg(capture: SavedCapture, jpeg: ByteArray, orientation: Int): SavedCapture = finish(capture) {
        requireNotNull(resolver.openOutputStream(capture.uri)).use {
            writeJpegWithOrientation(jpeg, orientation, it)
        }
    }

    fun saveVideo(capture: SavedCapture): SavedCapture = finish(capture) {
        val readDescriptor = requireNotNull(resolver.openFileDescriptor(capture.uri, "r"))
        ParcelFileDescriptor.AutoCloseInputStream(readDescriptor).use { input ->
            val writeDescriptor = requireNotNull(resolver.openFileDescriptor(capture.uri, "rw"))
            ParcelFileDescriptor.AutoCloseOutputStream(writeDescriptor).use { output ->
                stripMp4Metadata(input.channel, output.channel)
            }
        }
    }

    private fun finish(capture: SavedCapture, write: (SavedCapture) -> Unit): SavedCapture {
        try {
            write(capture)
            publish(capture)
            return capture
        } catch (error: Exception) {
            runCatching { discard(capture) }
            throw error
        }
    }
}

internal fun captureImageSource(resolver: ContentResolver, capture: SavedCapture): ImageDecoder.Source {
    if (capture.mimeType == DngMimeType) {
        val preview = runCatching {
            val descriptor = requireNotNull(resolver.openFileDescriptor(capture.uri, "r"))
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { DngPreview(it.channel).read() }
        }.getOrNull()
        if (preview != null) return ImageDecoder.createSource(ByteBuffer.wrap(preview))
    }
    return ImageDecoder.createSource(resolver, capture.uri)
}
