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

    // Legacy rows from one batch share a millisecond: the drag still holds.
    @Test
    fun slotsSharingATime_arePulledApartSoTheNewOrderHolds() {
        val tied = listOf("x" to 500L, "a" to 300L, "b" to 300L, "c" to 300L, "d" to 100L)
        assertEquals(
            mapOf("b" to 300L, "a" to 299L),
            DownloadOrderRotation.rotatedTimes(tied, 1, 2),
        )
        assertEquals(
            mapOf("c" to 300L, "a" to 299L, "b" to 298L),
            DownloadOrderRotation.rotatedTimes(tied, 3, 1),
        )
    }
}
