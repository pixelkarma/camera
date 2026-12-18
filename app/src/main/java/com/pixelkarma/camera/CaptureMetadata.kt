package com.pixelkarma.camera

import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal fun exifOrientation(degrees: Int): Int = when (degrees) {
    0 -> 1
    90 -> 6
    180 -> 3
    270 -> 8
    else -> error("Unsupported capture orientation: $degrees")
}

internal fun writeJpegWithOrientation(jpeg: ByteArray, degrees: Int, destination: OutputStream) {
    val orientation = exifOrientation(degrees)
    require(jpeg.size >= 4 && jpeg.unsigned(0) == 0xff && jpeg.unsigned(1) == 0xd8)

    val output = DataOutputStream(destination)
    output.writeShort(0xffd8)
    output.writeShort(0xffe1)
    output.writeShort(34) // Segment length, including the length field.
    output.writeBytes("Exif")
    output.writeShort(0)
    output.writeShort(0x4d4d) // Big-endian TIFF.
    output.writeShort(42)
    output.writeInt(8) // Offset to IFD0.
    output.writeShort(1)
    output.writeShort(0x0112) // Orientation.
    output.writeShort(3) // TIFF SHORT.
    output.writeInt(1)
    output.writeShort(orientation)
    output.writeShort(0)
    output.writeInt(0) // No secondary IFD or thumbnail.

    var offset = 2
    var inScan = false
    var sawScan = false
    while (offset < jpeg.size) {
        if (inScan) {
            val next = jpeg.nextJpegMarker(offset)
            output.write(jpeg, offset, next - offset)
            offset = next
            inScan = false
        }
        val start = offset
        require(jpeg.unsigned(offset++) == 0xff)
        while (jpeg.unsigned(offset) == 0xff) offset++
        when (val marker = jpeg.unsigned(offset++)) {
            0xd9 -> {
                require(sawScan)
                output.writeShort(0xffd9)
                return
            }
            0x01 -> output.write(jpeg, start, offset - start)
            else -> {
                require(marker !in 0xd0..0xd8 && marker != 0)
                val length = jpeg.unsigned(offset) * 256 + jpeg.unsigned(offset + 1)
                require(length >= 2 && length <= jpeg.size - offset)
                offset += length
                if (marker !in 0xe0..0xef && marker != 0xfe) {
                    output.write(jpeg, start, offset - start)
                }
                if (marker == 0xda) {
                    inScan = true
                    sawScan = true
                }
            }
        }
    }
    error("JPEG is missing its end marker")
}

private fun ByteArray.unsigned(offset: Int): Int = this[offset].toInt() and 0xff

private fun ByteArray.nextJpegMarker(offset: Int): Int {
    var index = offset
    while (index < lastIndex) {
        if (unsigned(index) != 0xff) {
            index++
            continue
        }
        val start = index++
        while (index <= lastIndex && unsigned(index) == 0xff) index++
        if (index <= lastIndex && unsigned(index) !in 0xd0..0xd7 && unsigned(index) != 0) return start
        index++
    }
    error("JPEG scan is missing its end marker")
}

/** Removes optional tags in place while preserving the track matrix and absolute sample offsets. */
internal fun stripMp4Metadata(input: FileChannel, output: FileChannel) {
    val metadata = setOf("udta", "meta", "uuid", "ilst", "XMP_")
    val containers = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "moof", "traf")
    val datedHeaders = setOf("mvhd", "tkhd", "mdhd")
    val zeros = ByteArray(8192)
    var sawMovie = false
    fun zero(from: Long, until: Long) {
        var offset = from
        while (offset < until) {
            val size = minOf(until - offset, zeros.size.toLong()).toInt()
            output.writeAt(offset, ByteBuffer.wrap(zeros, 0, size))
            offset += size
        }
    }

    fun visit(from: Long, until: Long) {
        var start = from
        while (start < until) {
            require(until - start >= 8) { "Incomplete MP4 box" }
            val header = input.readAt(start, 8)
            val shortSize = header.int.toLong() and 0xffff_ffffL
            val type = String(ByteArray(4).also(header::get), Charsets.ISO_8859_1)
            val headerSize = if (shortSize == 1L) 16 else 8
            require(until - start >= headerSize)
            val size = when (shortSize) {
                0L -> until - start
                1L -> input.readAt(start + 8, 8).long
                else -> shortSize
            }
            require(size in headerSize.toLong()..(until - start)) { "Invalid MP4 box size" }
            val payload = start + headerSize
            val end = start + size
            when (type) {
                in metadata -> {
                    output.writeAt(start + 4, ByteBuffer.wrap("free".toByteArray(Charsets.US_ASCII)))
                    zero(payload, end)
                }
                in containers -> {
                    if (type == "moov") sawMovie = true
                    visit(payload, end)
                }
                in datedHeaders -> {
                    require(end > payload)
                    val dateBytes = when (input.readAt(payload, 1).get().toInt()) {
                        0 -> 8
                        1 -> 16
                        else -> error("Unsupported MP4 header version")
                    }
                    require(end - payload >= 4 + dateBytes)
                    zero(payload + 4, payload + 4 + dateBytes)
                }
            }
            start = end
        }
    }

    visit(0, input.size())
    require(sawMovie) { "MP4 movie header is missing" }
}

internal fun FileChannel.readAt(offset: Long, size: Int): ByteBuffer {
    val buffer = ByteBuffer.allocate(size)
    while (buffer.hasRemaining()) {
        check(read(buffer, offset + buffer.position()) > 0) { "Could not read capture data" }
    }
    buffer.flip()
    return buffer
}

internal fun FileChannel.writeAt(offset: Long, buffer: ByteBuffer) {
    val start = buffer.position()
    while (buffer.hasRemaining()) {
        check(write(buffer, offset + buffer.position() - start) > 0) { "Could not write capture data" }
    }
}
