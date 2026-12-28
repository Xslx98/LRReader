package com.lanraragi.reader.reading

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Read just the structural prefix. The caller owns the stream and handles transport errors. */
internal class PageHeader private constructor(private val index: Int, private val input: InputStream) {
    private val bytes = ByteArray(LIMIT)
    private var size = 0

    private fun fill(end: Int): Boolean {
        if (end !in 1..LIMIT) return false
        while (size < end) {
            val n = input.read(bytes, size, end - size)
            if (n <= 0) return false
            size += n
        }
        return true
    }

    private fun u(i: Int) = bytes[i].toInt() and 255
    private fun be(i: Int) = (u(i) shl 8) + u(i + 1)
    private fun le(i: Int) = u(i) + (u(i + 1) shl 8)
    private fun little(i: Int) = le(i) or (le(i + 2) shl 16)
    private fun big(i: Int) = (be(i) shl 16) or be(i + 2)
    private fun signature(i: Int, text: String) = text.indices.all { u(i + it) == text[it].code }

    private fun page(width: Int, height: Int, orientation: Int = 1): BodyPage? = when {
        width <= 0 || height <= 0 || orientation !in 1..8 -> null
        orientation >= 5 -> BodyPage(index, height, width)
        else -> BodyPage(index, width, height)
    }

    /** Return zero for an ambiguous or malformed orientation. Offsets are relative to this TIFF only. */
    private fun orientation(start: Int, end: Int): Int {
        if (end - start < 10) return 0
        val tiff = ByteBuffer.wrap(bytes, start, end - start).slice()
        if (be(start) == 0x4949) tiff.order(ByteOrder.LITTLE_ENDIAN)
        if (be(start) !in listOf(0x4949, 0x4d4d) || tiff.getShort(2).toInt() != 42) return 0
        val offset = tiff.getInt(4)
        if (offset !in 8..tiff.limit() - 2) return 0
        val count = tiff.getShort(offset).toInt() and 65535
        if (offset + 6 + count * 12 > tiff.limit()) return 0
        var value: Int? = null
        for (i in 0 until count) {
            val pos = offset + 2 + 12 * i
            if (tiff.getShort(pos).toInt() == 0x112) {
                val valid = value == null && tiff.getShort(pos + 2).toInt() == 3 && tiff.getInt(pos + 4) == 1
                value = if (valid) tiff.getShort(pos + 8).toInt() else 0
            }
        }
        return value ?: 1
    }

    private var rotation: Int? = null
    private var frame = 0

    private fun jpegSegment(pos: Int, length: Int): Boolean {
        when (u(pos + 1)) {
            0xc0, 0xc1, 0xc2 -> {
                if (frame != 0 || length < 11 || length != 8 + 3 * u(pos + 9)) return false
                frame = pos
            }
            0xe1 -> if (length >= 6 && signature(pos + 4, "Exif")) {
                if (rotation != null || length < 8 || be(pos + 8) != 0) return false
                rotation = orientation(pos + 10, pos + 2 + length)
            }
            0xd8, 0xd9, 0 -> return false
        }
        return true
    }

    private fun jpeg(): BodyPage? {
        var pos = 2
        while (fill(pos + 4) && u(pos) == 255) {
            while (u(pos + 1) == 255) {
                pos++
                if (!fill(pos + 4)) return null
            }
            val length = be(pos + 2)
            if (length < 2 || !fill(pos + 2 + length)) break
            if (u(pos + 1) == 0xda) {
                if (frame == 0 || length < 8 || length != 6 + 2 * u(pos + 4)) return null
                return page(be(frame + 7), be(frame + 5), rotation ?: 1)
            }
            if (!jpegSegment(pos, length)) return null
            pos += length + 2
        }
        return null
    }

    private fun validChunk(pos: Int, length: Int): Boolean {
        val crc = java.util.zip.CRC32()
        crc.update(bytes, pos + 4, length + 4)
        return crc.value.toInt() == big(pos + 8 + length)
    }

    private fun pngHeader(): Boolean {
        if (!fill(33) || big(0) != 0x89504e47.toInt() || big(4) != 0x0d0a1a0a) return false
        return big(8) == 13 && signature(12, "IHDR") && validChunk(8, 13)
    }

    private fun png(): BodyPage? {
        if (!pngHeader()) return null
        var pos = 33
        while (fill(pos + 8)) {
            val length = big(pos)
            if (length < 0) return null
            if (signature(pos + 4, "IDAT")) return page(big(16), big(20), rotation ?: 1)
            if (length > LIMIT || !fill(pos + length + 12) || !validChunk(pos, length)) break
            if (signature(pos + 4, "eXIf")) {
                if (rotation != null) return null
                rotation = orientation(pos + 8, pos + 8 + length)
            }
            pos += length + 12
        }
        return null
    }

    private fun webp(): BodyPage? {
        if (!fill(20) || !signature(0, "RIFF") || !signature(8, "WEBP")) return null
        val length = little(16)
        if (length < 5 || little(4).toLong() < 12L + length) return null
        return webpFrame(length)
    }

    private fun webpFrame(length: Int): BodyPage? {
        return when {
            signature(12, "VP8L") && fill(25) && u(20) == 47 && u(24) < 32 ->
                page((le(21) and 16383) + 1, ((little(21) ushr 14) and 16383) + 1)
            length < 10 || !fill(30) -> null
            signature(12, "VP8 ") && u(20) and 1 == 0 && be(23) == 0x9d01 && u(25) == 42 ->
                page(le(26) and 16383, le(28) and 16383)
            // EXIF may follow the pixels. Only trust simple, non-animated canvases here.
            signature(12, "VP8X") && length == 10 && little(20) and 0x34.inv() == 0 ->
                page(le(24) + (u(26) shl 16) + 1, le(27) + (u(29) shl 16) + 1)
            else -> null
        }
    }

    private fun bmp(): BodyPage? {
        if (!fill(54) || little(14) != 40) return null
        if (le(28) !in setOf(1, 4, 8, 16, 24, 32) || little(10) !in 54 until little(2)) return null
        return if (le(26) == 1) page(little(18), kotlin.math.abs(little(22))) else null
    }

    private fun parse(): BodyPage? {
        if (!fill(2)) return null
        return when (be(0)) {
            0xffd8 -> jpeg()
            0x8950 -> png()
            0x5249 -> webp()
            0x4749 -> if (fill(13) && (signature(0, "GIF89a") || signature(0, "GIF87a"))) page(le(6), le(8)) else null
            0x424d -> bmp()
            else -> null
        }
    }

    companion object {
        const val LIMIT = com.lanraragi.reader.client.api.LRRPageHeaderApi.LIMIT

        fun read(index: Int, input: InputStream): BodyPage? = PageHeader(index, input).parse()
    }
}
