package com.lanraragi.reader.reading

import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ShelfMovementTest {
    @Test
    fun flushOnlyRealMotionOnceAndRetainItsEventTime() {
        val saves = mutableListOf<Triple<Int, Float?, Long>>()
        var time = 10L
        val looper = Looper.getMainLooper()
        val movement = ShelfMovement(Handler(looper), { time }) { page, fraction, at ->
            saves.add(Triple(page, fraction, at))
        }
        movement.flush()
        assertEquals(0, saves.size)
        movement.record(3, 0.1f)
        movement.record(3, 0.7f)
        time++
        movement.flush()
        movement.flush()
        shadowOf(looper).idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf(Triple(3, 0.7f, 10L)), saves)
        movement.record(1, 0f)
        shadowOf(looper).idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(Triple(1, 0f, 11L), saves.last())
        movement.record(8, 0.8f, atEnd = true)
        movement.flush()
        assertEquals(Triple(8, null, 11L), saves.last())
    }
}
