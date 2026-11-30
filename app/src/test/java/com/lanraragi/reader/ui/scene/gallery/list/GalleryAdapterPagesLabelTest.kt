package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.reading.GalleryProvider2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The list row's "p/NP" label shows the page the reader opens on, not the
 * list's raw server snapshot, which lags behind every page read since the
 * list loaded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryAdapterPagesLabelTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun archive(arcid: String, progress: Int, lastRead: Long, pagecount: Int = 40) = Archive(
        arcid = arcid, title = "t", tags = emptyMap(), pagecount = pagecount, progress = progress,
        extension = "zip", filename = "f.zip", thumbnailUrl = "", rating = 0f, isnew = false,
        lastreadtime = lastRead, serverProfileId = 0L,
    )

    @Test
    fun aPageReadAfterTheListLoadedIsShown() {
        // The list loaded with the server at page 5, read long ago.
        val row = archive("a".repeat(40), progress = 5, lastRead = 1_000L)
        // The reader then saved page 12 (0-indexed 11) just now.
        GalleryProvider2.saveReadingProgress(ctx, row.arcid, 11)
        assertEquals("12/40P", GalleryAdapterNew.pagesLabel(ctx, row, showPages = true))
    }

    @Test
    fun withoutALocalReadTheSnapshotIsShown() {
        assertEquals("5/40P", GalleryAdapterNew.pagesLabel(ctx, archive("b".repeat(40), 5, 1_000L), showPages = true))
        assertEquals("1/40P", GalleryAdapterNew.pagesLabel(ctx, archive("c".repeat(40), 0, 0L), showPages = true))
    }

    @Test
    fun hiddenWhenOffUnknownOrATank() {
        assertNull(GalleryAdapterNew.pagesLabel(ctx, archive("d".repeat(40), 5, 1_000L), showPages = false))
        assertNull(GalleryAdapterNew.pagesLabel(ctx, archive("e".repeat(40), 5, 1_000L, pagecount = 0), true))
        assertNull(GalleryAdapterNew.pagesLabel(ctx, archive("TANK_1700000000", 5, 1_000L), showPages = true))
    }
}
