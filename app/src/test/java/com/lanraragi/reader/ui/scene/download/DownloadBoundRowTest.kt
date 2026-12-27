package com.lanraragi.reader.ui.scene.download

import com.lanraragi.reader.dao.DownloadInfo
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DownloadBoundRowTest {
    private val rows = List(550) { index -> DownloadInfo().apply { arcid = "row-$index" } }

    @Test
    fun lastPageCanShrinkOrDisappearBeforeClick() {
        val bound = rows[510].arcid
        assertSame(rows[510], rows.boundRow(500 + 10, bound))
        assertNull(rows.take(501).boundRow(500 + 10, bound))
        assertNull(rows.take(499).boundRow(10, bound))
        assertNull(rows.boundRow(-1, bound))
    }

    @Test
    fun repeatedTapsCannotTargetAnotherLabelOrRecycledRow() {
        val bound = rows.first().arcid
        val other = rows.drop(1)
        repeat(10) {
            assertSame(rows.first(), rows.boundRow(0, bound))
            assertNull(other.boundRow(0, bound))
            assertNull(rows.boundRow(0, null))
        }
    }
}
