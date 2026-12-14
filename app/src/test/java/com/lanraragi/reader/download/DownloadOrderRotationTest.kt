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
            mapOf("c" to 300L, "a" to 299L, "b" to 298L),
            DownloadOrderRotation.rotatedTimes(tied, 3, 1),
        )
    }

    // A tied row just past the slice would keep its time and pass the row
    // dragged down onto it; one just before it would tie the row dragged up.
    @Test
    fun tiedNeighboursOutsideTheSlice_arePulledApartToo() {
        val tied = listOf("a" to 300L, "b" to 300L, "c" to 300L, "d" to 100L)
        assertEquals(
            "dragged down: c below the slice is lowered under a",
            mapOf("b" to 300L, "a" to 299L, "c" to 298L),
            DownloadOrderRotation.rotatedTimes(tied, 0, 1),
        )
        assertEquals(
            "dragged up: a above the slice keeps its time, the rest go under it",
            mapOf("c" to 299L, "b" to 298L),
            DownloadOrderRotation.rotatedTimes(tied, 2, 1),
        )
    }
}
