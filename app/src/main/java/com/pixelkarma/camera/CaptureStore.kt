package com.pixelkarma.camera

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore

internal data class SavedCapture(val uri: Uri, val mimeType: String)

internal class CaptureStore(private val resolver: ContentResolver) {
    fun create(video: Boolean): SavedCapture {
        val mimeType = if (video) "video/mp4" else "image/jpeg"
        val extension = if (video) "mp4" else "jpg"
        val collection = if (video) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val directory = if (video) "Movies" else "Pictures"
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "PK_${System.currentTimeMillis()}.$extension")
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
        resolver.delete(capture.uri, null, null)
    }

    fun savePhoto(jpeg: ByteArray, orientation: Int): SavedCapture = finish(create(video = false)) { capture ->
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
