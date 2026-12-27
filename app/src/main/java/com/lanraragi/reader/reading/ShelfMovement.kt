package com.lanraragi.reader.reading

import android.os.Handler

/** Coalesce render-thread updates without allocating a task per frame. */
internal class ShelfMovement(
    private val handler: Handler,
    private val clock: Clock,
    private val save: (Int, Float?, Long) -> Unit,
) : Runnable {
    fun interface Clock { fun now(): Long }

    private var pending = -1
    private var offset = 0f
    private var finished = false
    private var time = 0L

    @Synchronized
    fun record(index: Int, fraction: Float, atEnd: Boolean = false) {
        if (pending < 0) handler.postDelayed(this, 250L)
        pending = index
        finished = atEnd
        offset = fraction
        time = clock.now()
    }

    @Synchronized
    fun flush() {
        if (pending < 0) return
        handler.removeCallbacks(this)
        save(pending, if (finished) null else offset, time)
        pending = -1
    }

    override fun run() = flush()
}
