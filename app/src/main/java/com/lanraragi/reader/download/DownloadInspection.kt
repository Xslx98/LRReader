package com.lanraragi.reader.download

import android.graphics.ImageDecoder
import com.lanraragi.reader.util.ImageFormat
import com.lanraragi.reader.util.ImageMagic
import java.io.File
import java.io.IOException
import java.nio.file.Files

@kotlinx.serialization.Serializable
internal enum class Damage(val repairable: Boolean = false) {
    IDENTITY, STORAGE, AMBIGUOUS, UNSUPPORTED, BUDGET, BUSY,
    MISSING(true), EMPTY(true), INVALID(true), MARKED, DECODE(true)
}

/** One-based ordinals. Zero denotes a book-level refusal, never a repair target. */
internal object DownloadInspection {
    private const val MAX_PAGES = 100_000
    private const val MAX_PIXELS = 12_000_000L

    fun scan(
        dir: File, marker: DownloadDirMarker?, id: String, owner: Long, expected: Int,
        decode: ((File) -> Damage?)? = null, checkpoint: () -> Unit = {},
    ): Map<Int, Damage> {
        if (!matches(marker, id, owner, expected)) return mapOf(0 to Damage.IDENTITY)
        if (Files.isSymbolicLink(dir.toPath())) return mapOf(0 to Damage.STORAGE)
        val files = dir.listFiles() ?: return mapOf(0 to Damage.STORAGE)
        val indexed = files.filterNot { it.name.endsWith(".tmp") || DownloadPageRepair.isMarker(it) }
            .groupBy { it.name.substringBefore('.').toIntOrNull() }
        val issues = mutableMapOf<Int, Damage>()
        for (page in 1..expected) {
            checkpoint()
            val candidates = indexed[page].orEmpty()
            val problem = when (candidates.size) {
                0 -> Damage.MISSING
                1 -> inspect(candidates.single(), decode)
                else -> Damage.AMBIGUOUS
            }
            if (problem != null) issues[page] = problem
        }
        return issues
    }

    private fun matches(marker: DownloadDirMarker?, id: String, owner: Long, expected: Int): Boolean {
        if (owner <= 0 || expected !in 1..MAX_PAGES || marker?.version != DownloadDirMarker.VERSION) return false
        return marker.arcid == id && marker.serverProfileId == owner && marker.pagecount == expected
    }

    internal fun inspect(file: File, decode: ((File) -> Damage?)?): Damage? = try {
        when {
            Files.isSymbolicLink(file.toPath()) || !file.isFile || !file.canRead() -> Damage.STORAGE
            file.length() < ImageMagic.MIN_IMAGE_SIZE -> Damage.EMPTY
            DownloadPageRepair.isMarked(file) -> content(file, decode) ?: Damage.MARKED
            else -> content(file, decode)
        }
    } catch (_: IOException) {
        Damage.STORAGE
    } catch (_: SecurityException) {
        Damage.STORAGE
    } catch (_: OutOfMemoryError) {
        Damage.BUDGET
    }

    private fun content(file: File, decode: ((File) -> Damage?)?): Damage? {
        val header = ByteArray(ImageMagic.HEADER_BYTES)
        java.io.DataInputStream(file.inputStream()).use { it.readFully(header) }
        val format = ImageMagic.detect(header, header.size)
        return when {
            format == null -> Damage.INVALID
            format == ImageFormat.JXL -> Damage.UNSUPPORTED
            format == ImageFormat.AVIF && android.os.Build.VERSION.SDK_INT < 31 -> Damage.UNSUPPORTED
            else -> decode?.invoke(file)
        }
    }

    private class TooLarge : IOException()

    fun deep(file: File): Damage? = try {
        val max = minOf(MAX_PIXELS, Runtime.getRuntime().maxMemory() / 32)
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            if (info.size.width.toLong() * info.size.height > max) throw TooLarge()
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { false }
        }.recycle()
        null
    } catch (_: TooLarge) {
        Damage.BUDGET
    } catch (e: ImageDecoder.DecodeException) {
        if (e.error == ImageDecoder.DecodeException.SOURCE_EXCEPTION) Damage.STORAGE else Damage.DECODE
    } catch (_: IllegalArgumentException) {
        Damage.UNSUPPORTED
    }
}
