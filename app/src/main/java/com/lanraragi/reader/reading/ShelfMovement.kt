package com.lanraragi.reader.reading

import android.os.Handler

/** Coalesce render-thread updates without allocating a task per frame. */
internal class ShelfMovement(
    private val handler: Handler,
    private val clock: () -> Long,
    private val save: (Int, Float, Long) -> Unit,
) : Runnable {
    private var pending = -1
    private var offset = 0f
    private var time = 0L

    @Synchronized
    fun record(index: Int, fraction: Float) {
        if (pending < 0) handler.postDelayed(this, 250L)
        pending = index
        offset = fraction
        time = clock()
    }

    @Synchronized
    fun flush() {
        if (pending < 0) return
        handler.removeCallbacks(this)
        save(pending, offset, time)
        pending = -1
    }

    override fun run() = flush()
}
