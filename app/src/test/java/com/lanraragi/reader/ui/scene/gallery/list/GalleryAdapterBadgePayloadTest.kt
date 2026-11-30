package com.lanraragi.reader.ui.scene.gallery.list

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Payload-dispatch contract for the gallery adapter's partial rebind.
 *
 * BulkChanged download events refresh only the "downloaded" membership badge,
 * and a return to the list refreshes only the "p/NP" reading-progress label.
 * Dispatching them as a plain notifyItemRangeChanged rebound every holder —
 * including the 20-deep item view cache — and re-ran thumb.load(), cancelling
 * and restarting in-flight thumbnail requests for a one-view refresh.
 * With these payloads the adapter must take the partial-bind path; any
 * unknown payload in the mix must fall back to a full bind (RecyclerView
 * merges payload lists across pending updates).
 */
class GalleryAdapterBadgePayloadTest {

    @Test
    fun `empty payloads means full bind`() {
        assertFalse(GalleryAdapterNew.isPartialRebind(emptyList()))
    }

    @Test
    fun `badge payload alone takes the partial path`() {
        assertTrue(GalleryAdapterNew.isPartialRebind(listOf(GalleryAdapterNew.PAYLOAD_DOWNLOAD_BADGE)))
    }

    @Test
    fun `merged badge and progress payloads still take the partial path`() {
        assertTrue(
            GalleryAdapterNew.isPartialRebind(
                listOf(
                    GalleryAdapterNew.PAYLOAD_DOWNLOAD_BADGE,
                    GalleryAdapterNew.PAYLOAD_READ_PROGRESS,
                    GalleryAdapterNew.PAYLOAD_DOWNLOAD_BADGE,
                ),
            ),
        )
    }

    @Test
    fun `unknown payload in the mix forces a full bind`() {
        assertFalse(
            GalleryAdapterNew.isPartialRebind(
                listOf(GalleryAdapterNew.PAYLOAD_READ_PROGRESS, Any()),
            ),
        )
    }
}
