package com.lanraragi.reader.reading

import com.lanraragi.reader.client.api.LRRHttpException
import org.junit.Assert.*
import org.junit.Test

class ShelfRouteTest {
    @Test
    fun needsPositiveEvidenceFromAHealthyMatchingSource() {
        val id = "a".repeat(40)
        fun missing(code: Int, error: String?, healthy: Boolean = true) =
            ShelfRoute.missing(id, LRRHttpException(code, error), healthy)
        assertFalse(missing(404, null))
        assertFalse(missing(400, "invalid request"))
        assertFalse(missing(403, "Archive $id not found"))
        assertFalse(missing(404, "Archive $id not found", false))
        assertFalse(missing(404, "Archive another not found"))
        assertTrue(missing(404, "Archive $id not found"))
    }

    @Test
    fun preserveReverseRereadAndOnlyTrustNewerProgress() {
        assertEquals(2, ShelfRoute.resume(2, 300000L, 7, 100L))
        assertEquals(6, ShelfRoute.resume(2, 300000L, 7, 600L))
        assertEquals(1, ShelfRoute.resume(2, 300000L, 2, 600L))
        assertEquals(2, ShelfRoute.resume(2, 300000L, 0, 0L))
    }
}
