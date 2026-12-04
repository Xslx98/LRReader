package com.lanraragi.reader.util

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Throws [tooLarge] once more than [maxBytes] bytes were read (or skipped)
 * from [input], so an oversized body or file is refused without being read
 * whole. Used for API JSON bodies, backup files and download-list CSVs.
 */
class CappedInputStream(
    input: InputStream,
    private val maxBytes: Long,
    private val tooLarge: (maxBytes: Long) -> IOException,
) : FilterInputStream(input) {
    private var count = 0L

    override fun read(): Int = super.read().also { if (it >= 0) add(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, len).also { if (it > 0) add(it.toLong()) }

    override fun skip(n: Long): Long = super.skip(n).also { if (it > 0) add(it) }

    private fun add(n: Long) {
        count += n
        if (count > maxBytes) throw tooLarge(maxBytes)
    }
}
