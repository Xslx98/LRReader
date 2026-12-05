package com.lanraragi.reader.util

import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Page image formats recognised by their magic bytes ([ImageMagic.detect]).
 * A recognised format is a valid page file; whether this device can decode
 * it is the reader's call (reading.decodableOn).
 */
enum class ImageFormat(val displayName: String) {
    JPEG("JPEG"),
    PNG("PNG"),
    GIF("GIF"),
    WEBP("WebP"),
    BMP("BMP"),
    HEIF("HEIF"),
    AVIF("AVIF"),
    JXL("JPEG XL"),
}

/**
 * The one image-format check of the app: the download pipeline validates a
 * page stream and a resumed file with it, the reader picks the decode
 * failure message from it, and the page caches reject non-images with it.
 */
object ImageMagic {

    private const val TAG = "ImageMagic"

    /**
     * Bytes [detect] needs from the start of a page (a file, or a peeked
     * HTTP response); enough for every format below.
     */
    const val HEADER_BYTES = 16

    /**
     * Smallest file accepted as a page. Deliberately tiny: blank separator
     * pages stored as 1-bit PNGs or small GIFs are a few dozen to a few
     * hundred bytes, and a 1 KB floor made such archives impossible to
     * download or read. Real corruption is caught by the magic-byte check
     * and the Content-Length match at write time, and files only appear
     * under their final name via an atomic rename.
     */
    const val MIN_IMAGE_SIZE = 16L

    /**
     * Extensions of local page files, shared by the reader's directory
     * listing and download-dir routing (DownloadDirs, DownloadDirResolver).
     * Keep it a subset of what the download worker writes and of what the
     * platform decoder reads on some supported API level. `.jxl` is
     * intentionally absent: the platform ships no JPEG XL decoder at any API
     * level (minSdk 28), so listing it would surface undecodable pages
     * instead of a clean fallback.
     */
    @JvmField
    val SUPPORTED_IMAGE_EXTENSIONS = arrayOf(
        ".jpg", // Joint Photographic Experts Group
        ".jpeg",
        ".png", // Portable Network Graphics
        ".gif", // Graphics Interchange Format
        ".webp",
        ".bmp", // Bitmap — decoded on every API level
        ".avif", // AV1 Image File Format — system decoder on API 31+
        ".heif", // High Efficiency Image Format — API 28+ (= minSdk)
        ".heic", // HEVC-coded HEIF — API 28+ (= minSdk)
    )

    /**
     * Major brands of ISO-BMFF image containers the platform decoder can
     * read: AVIF (API 31+) plus HEIF/HEIC (API 28+ = minSdk). All share the
     * "ftyp" box at bytes 4-7 with a 4-char brand at bytes 8-11. Kept in sync
     * with [SUPPORTED_IMAGE_EXTENSIONS] (.avif/.heif/.heic).
     */
    private val ISO_BMFF_IMAGE_BRANDS = setOf(
        "avif", "avis", // AV1 Image File Format (still / sequence), see AVIF_BRANDS
        "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", // HEVC-coded
        "mif1", "msf1", // generic HEIF (image / sequence)
    )

    /** The AV1 brands of [ISO_BMFF_IMAGE_BRANDS]; decodable on API 31+ only. */
    private val AVIF_BRANDS = setOf("avif", "avis")

    /**
     * The format named by the first [read] bytes of [header], or null when
     * they name no known image (or fewer than 4 bytes were read). An
     * unknown header is logged.
     */
    fun detect(header: ByteArray, read: Int): ImageFormat? {
        if (read < 4) return null
        return formatOf(header, read).also { if (it == null) logUnknown(header) }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun formatOf(header: ByteArray, read: Int): ImageFormat? {
        fun at(i: Int, v: Int) = header[i] == v.toByte()
        fun ascii(i: Int, s: String) = s.indices.all { header[i + it] == s[it].code.toByte() }
        return when {
            // JPEG: FF D8 FF
            at(0, 0xFF) && at(1, 0xD8) && at(2, 0xFF) -> ImageFormat.JPEG
            // PNG: 89 50 4E 47
            at(0, 0x89) && at(1, 0x50) && at(2, 0x4E) && at(3, 0x47) -> ImageFormat.PNG
            // GIF: 47 49 46 38
            at(0, 0x47) && at(1, 0x49) && at(2, 0x46) && at(3, 0x38) -> ImageFormat.GIF
            // WebP: RIFF....WEBP
            read >= 12 && ascii(0, "RIFF") && ascii(8, "WEBP") -> ImageFormat.WEBP
            // BMP: 42 4D
            at(0, 0x42) && at(1, 0x4D) -> ImageFormat.BMP
            // ISO-BMFF (AVIF / HEIF / HEIC): "ftyp" at bytes 4-7, 4-char major
            // brand at bytes 8-11. Accept any brand the platform decoder can read.
            read >= 12 && ascii(4, "ftyp") -> when (String(header, 8, 4, Charsets.US_ASCII)) {
                in AVIF_BRANDS -> ImageFormat.AVIF
                in ISO_BMFF_IMAGE_BRANDS -> ImageFormat.HEIF
                else -> null
            }
            // JXL naked codestream: FF 0A
            at(0, 0xFF) && at(1, 0x0A) -> ImageFormat.JXL
            // JXL ISOBMFF container: 00 00 00 0C 4A 58 4C 20 0D 0A 87 0A
            read >= 12 && at(0, 0x00) && at(1, 0x00) && at(2, 0x00) && at(3, 0x0C) &&
                ascii(4, "JXL ") && at(8, 0x0D) && at(9, 0x0A) && at(10, 0x87) && at(11, 0x0A) ->
                ImageFormat.JXL
            else -> null
        }
    }

    /** Whether [header] starts with a known image format. */
    fun isImage(header: ByteArray, read: Int): Boolean = detect(header, read) != null

    /**
     * The format named by [file]'s magic bytes, or null when the file is
     * missing, shorter than 4 bytes, unreadable or not a known image.
     */
    fun detect(file: File): ImageFormat? {
        if (!file.exists() || file.length() < 4) return null
        return try {
            FileInputStream(file).use { input ->
                val header = ByteArray(HEADER_BYTES)
                val read = input.read(header)
                detect(header, read)
            }
        } catch (e: IOException) {
            Log.d(TAG, "Could not read an image header", e)
            null
        }
    }

    /** Whether [file] starts with a known image format. */
    fun isImage(file: File): Boolean = detect(file) != null

    private fun logUnknown(header: ByteArray) {
        Log.w(TAG, "Unknown image format: %02X %02X %02X %02X".format(header[0], header[1], header[2], header[3]))
    }
}
