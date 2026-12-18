package com.pixelkarma.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal class DngPreview(private val input: FileChannel) {
    private data class Directory(val fields: Map<Int, ByteArray>, val next: Long)

    private val header = input.readAt(0, 8)
    private val order = when (header.getShort(0).toInt()) {
        0x4949 -> ByteOrder.LITTLE_ENDIAN
        0x4d4d -> ByteOrder.BIG_ENDIAN
        else -> error("Invalid TIFF byte order")
    }
    private val root = readDirectory(header.order(order).getInt(4).unsigned())

    init {
        require(header.getShort(2).toInt() == 42 && 50706 in root.fields) { "Unsupported DNG container" }
    }

    fun attach(output: FileChannel, jpeg: ByteArray, width: Int, height: Int, orientation: Int) {
        require(width > 0 && height > 0 && jpeg.size in 4..MaxPreviewSize)
        val previous = subIfds()
        var end = input.size()

        fun append(bytes: ByteArray): Long {
            val offset = end + end % 2
            end = offset + bytes.size
            require(end <= 0xffffffffL) { "DNG exceeds the TIFF offset limit" }
            output.writeAt(offset, ByteBuffer.wrap(bytes))
            return offset
        }

        fun field(tag: Int, type: Int, count: Int, data: ByteArray): ByteArray {
            val field = buffer(12).putShort(tag.toShort()).putShort(type.toShort()).putInt(count)
            if (data.size <= 4) field.put(data) else field.putInt(append(data).toInt())
            return field.array()
        }

        fun long(tag: Int, value: Long) = field(tag, 4, 1, buffer(4).putInt(value.toInt()).array())
        fun short(tag: Int, value: Int) = field(tag, 3, 1, buffer(2).putShort(value.toShort()).array())

        fun writeDirectory(fields: Collection<ByteArray>, next: Long): Long {
            val data = buffer(2 + fields.size * 12 + 4).putShort(fields.size.toShort())
            fields.sortedBy { tag(it) }.forEach { data.put(it) }
            return append(data.putInt(next.toInt()).array())
        }

        val jpegOffset = append(jpeg)
        val bits = buffer(6).putShort(8).putShort(8).putShort(8).array()
        val name = PreviewName.encodeToByteArray() + byteArrayOf(0)
        val preview = writeDirectory(listOf(
            long(254, 1), long(256, width.toLong()), long(257, height.toLong()), field(258, 3, 3, bits),
            short(259, 7), short(262, 6), long(273, jpegOffset), short(274, orientation), short(277, 3),
            long(278, height.toLong()), long(279, jpeg.size.toLong()), short(284, 1), field(50966, 2, name.size, name),
        ), 0)
        val subIfdOffsets = buffer((previous.size + 1) * 4)
        previous.forEach { subIfdOffsets.putInt(it.toInt()) }
        subIfdOffsets.putInt(preview.toInt())
        val fields = root.fields + (330 to field(330, 4, previous.size + 1, subIfdOffsets.array()))
        val updatedRoot = writeDirectory(fields.values, root.next)

        // Redirect the header after the new directory is complete, leaving all RAW offsets intact.
        val rootPointer = buffer(4).apply {
            putInt(updatedRoot.toInt())
            flip()
        }
        output.writeAt(4, rootPointer)
        output.force(false)
    }

    fun read(): ByteArray? {
        for (offset in subIfds()) {
            val tags = readDirectory(offset).fields
            val name = tags[50966]?.let {
                val field = ByteBuffer.wrap(it).order(order)
                if (field.getShort(2).toInt() == 2) fieldData(it, field.getInt(4).unsigned(), 256).decodeToString().trimEnd('\u0000')
                else null
            }
            if (name != PreviewName) continue
            val compression = tags[259]?.let { ByteBuffer.wrap(it).order(order).getShort(8).toInt() }
            val start = tags[273]?.let { ByteBuffer.wrap(it).order(order).getInt(8).unsigned() }
            val count = tags[279]?.let { ByteBuffer.wrap(it).order(order).getInt(8).unsigned() }
            if (compression == 7 && start != null && start >= 8 && count != null &&
                count in 4..MaxPreviewSize.toLong() && count <= input.size() - start
            ) {
                return input.readAt(start, count.toInt()).array()
            }
        }
        return null
    }

    private fun readDirectory(offset: Long): Directory {
        require(offset >= 8) { "Invalid DNG directory offset" }
        val count = input.readAt(offset, 2).order(order).short.toInt() and 0xffff
        require(count <= 4096) { "DNG directory is too large" }
        val data = input.readAt(offset + 2, count * 12 + 4).order(order)
        val fields = buildMap {
            repeat(count) {
                val field = ByteArray(12).also { data.get(it) }
                put(tag(field), field)
            }
        }
        return Directory(fields, data.int.unsigned())
    }

    private fun subIfds(): List<Long> {
        val entry = root.fields[330] ?: return emptyList()
        val field = ByteBuffer.wrap(entry).order(order)
        require(field.getShort(2).toInt() in listOf(4, 13)) { "Invalid DNG SubIFDs" }
        val count = field.getInt(4).unsigned()
        val offsets = ByteBuffer.wrap(fieldData(entry, count * 4, 4096)).order(order)
        return List(count.toInt()) { offsets.int.unsigned() }
    }

    private fun fieldData(entry: ByteArray, size: Long, limit: Int): ByteArray {
        require(size <= limit) { "DNG field is too large" }
        if (size <= 4) return entry.copyOfRange(8, 8 + size.toInt())
        val offset = ByteBuffer.wrap(entry).order(order).getInt(8).unsigned()
        return input.readAt(offset, size.toInt()).array()
    }

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(order)
    private fun tag(field: ByteArray) = ByteBuffer.wrap(field).order(order).short.toInt() and 0xffff
    private fun Int.unsigned(): Long = toLong() and 0xffffffffL

    private companion object {
        // PkGallery also uses this name to find the original rendered image when editing a DNG.
        const val PreviewName = "PkGallery source"
        const val MaxPreviewSize = 96 * 1024 * 1024
    }
}
