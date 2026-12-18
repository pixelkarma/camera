package com.pixelkarma.camera

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DngPreviewTest {
    @Test
    fun writesRenderedJpegWithoutMovingRawDataOrReplacingExistingSubIfds() {
        val originalJpeg = requireNotNull(javaClass.getResourceAsStream("/capture.jpg")).use { it.readBytes() }
        val rendered = ByteArrayOutputStream().also { writeJpegWithOrientation(originalJpeg, 90, it) }.toByteArray()

        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val dng = fixture(order)
            val path = Files.createTempFile("pkcamera-preview", ".dng")
            try {
                Files.write(path, dng)
                FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE).use { file ->
                    assertNull(DngPreview(file).read())
                    DngPreview(file).attach(file, rendered, 8, 4, 6)
                    assertArrayEquals(rendered, DngPreview(file).read())
                }

                val output = Files.readAllBytes(path)
                assertArrayEquals(dng.copyOfRange(8, dng.size), output.copyOfRange(8, dng.size))
                val data = ByteBuffer.wrap(output).order(order)
                val root = data.getInt(4)
                assertEquals(4, data.getShort(root).toInt())
                assertEquals(128, data.getInt(root + 2 + 8)) // RAW strip offset.
                val subIfds = data.getInt(root + 2 + 12 + 8)
                assertEquals(100, data.getInt(subIfds)) // Existing preview directory.
                val preview = data.getInt(subIfds + 4)
                val fields = (0 until data.getShort(preview)).associate { index ->
                    val field = preview + 2 + index * 12
                    (data.getShort(field).toInt() and 0xffff) to (field + 8)
                }
                assertEquals(8, data.getInt(fields.getValue(256)))
                assertEquals(4, data.getInt(fields.getValue(257)))
                assertEquals(6, data.getShort(fields.getValue(274)).toInt())
                assertEquals(rendered.size, data.getInt(fields.getValue(279)))
            } finally {
                Files.deleteIfExists(path)
            }
        }
    }

    private fun fixture(order: ByteOrder): ByteArray = ByteBuffer.allocate(136).order(order).apply {
        putShort(if (order == ByteOrder.LITTLE_ENDIAN) 0x4949 else 0x4d4d)
        putShort(42).putInt(8).putShort(4)
        putShort(273).putShort(4).putInt(1).putInt(128) // RAW strip offset.
        putShort(330).putShort(4).putInt(1).putInt(100) // Existing SubIFD.
        putShort(50706.toShort()).putShort(1).putInt(4).put(byteArrayOf(1, 4, 0, 0))
        putShort(50708.toShort()).putShort(2).putInt(3).put(byteArrayOf(80, 75, 0, 0))
        putInt(0)
        position(100)
        putShort(0).putInt(0)
        position(128)
        putLong(0x123456789abcdef0L)
    }.array()
}
