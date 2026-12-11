package com.lanraragi.reader.download

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadOrderRotationTest {

    private val rows = listOf("a" to 400L, "b" to 300L, "c" to 200L, "d" to 100L)

    @Test
    fun movingDown_givesEachRowTheTimeOfItsNewSlot() {
        assertEquals(
            mapOf("b" to 400L, "c" to 300L, "a" to 200L),
            DownloadOrderRotation.rotatedTimes(rows, 0, 2),
        )
    }

    @Test
    fun movingUp_givesEachRowTheTimeOfItsNewSlot() {
        assertEquals(
            mapOf("d" to 300L, "b" to 200L, "c" to 100L),
            DownloadOrderRotation.rotatedTimes(rows, 3, 1),
        )
    }

    @Test
    fun noOpOrOutOfRangeMove_changesNothing() {
        assertEquals(emptyMap<String, Long>(), DownloadOrderRotation.rotatedTimes(rows, 1, 1))
        assertEquals(emptyMap<String, Long>(), DownloadOrderRotation.rotatedTimes(rows, 0, 4))
        assertEquals(emptyMap<String, Long>(), DownloadOrderRotation.rotatedTimes(rows, -1, 2))
    }
}
