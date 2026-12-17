package com.pixelkarma.camera

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CaptureMetadataTest {
    @Test
    fun jpegRetainsOnlyOrientationAndPreservesTheEncodedImage() {
        val original = requireNotNull(javaClass.getResourceAsStream("/capture.jpg")).use { it.readBytes() }
        val jpeg = ByteBuffer.wrap(original)
        assertEquals(0xffd8.toShort(), jpeg.short)
        assertEquals(0xffe0.toShort(), jpeg.short)
        val encodedImage = original.copyOfRange(4 + jpeg.short.toInt(), original.size)
        val privateText = "phone=Pixel; lens=rear; location=private"
        val payload = privateText.toByteArray()
        val segment = ByteBuffer.allocate(payload.size + 4)
            .putShort(0xffe1.toShort()).putShort((payload.size + 2).toShort()).put(payload).array()
        val tagged = original.copyOfRange(0, 2) + segment + original.copyOfRange(2, original.size) + payload

        for ((rotation, exifValue) in mapOf(0 to 1, 90 to 6, 180 to 3, 270 to 8)) {
            val bytes = ByteArrayOutputStream().also { writeJpegWithOrientation(tagged, rotation, it) }.toByteArray()
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains(privateText))
            val tiff = ByteBuffer.wrap(bytes, 12, 26).slice()
            assertEquals(0x4d4d, tiff.short.toInt())
            assertEquals(42, tiff.short.toInt())
            tiff.position(tiff.int)
            assertEquals(1, tiff.short.toInt())
            assertEquals(0x0112, tiff.short.toInt())
            assertEquals(3, tiff.short.toInt())
            assertEquals(1, tiff.int)
            assertEquals(exifValue, tiff.short.toInt())
            assertEquals(0, tiff.short.toInt())
            assertEquals(0, tiff.int)
            assertArrayEquals(encodedImage, bytes.copyOfRange(38, bytes.size))
        }
    }

    @Test
    fun mp4RemovesOptionalTagsAndDatesWithoutMovingSamplesOrChangingTrackRotation() {
        val metadata = "com.android.version; device=Pixel; lens=rear".toByteArray()
        val dateFields = ByteArray(8) { 17 }
        val trackMatrix = ByteBuffer.allocate(36)
            .putInt(0).putInt(1 shl 16).putInt(0)
            .putInt(-(1 shl 16)).putInt(0).putInt(0)
            .putInt(0).putInt(0).putInt(1 shl 30).array()
        val samples = ByteArray(16) { (it + 20).toByte() }
        val trackHeader = ByteArray(4) + dateFields + ByteArray(28) + trackMatrix + ByteArray(8)
        val fileHeader = box("ftyp", "mp42".toByteArray())
        val original = fileHeader + box("moov", box("meta", metadata) + box("trak", box("tkhd", trackHeader))) +
            box("mdat", samples)
        val expected = fileHeader + box("moov", box("free", ByteArray(metadata.size)) +
            box("trak", box("tkhd", ByteArray(40) + trackMatrix + ByteArray(8)))) + box("mdat", samples)

        val path = Files.createTempFile("pkcamera-metadata", ".mp4")
        try {
            Files.write(path, original)
            FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE).use {
                stripMp4Metadata(it, it)
            }
            assertArrayEquals(expected, Files.readAllBytes(path))
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun box(type: String, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size).putInt(8 + payload.size).put(type.toByteArray()).put(payload).array()
}
