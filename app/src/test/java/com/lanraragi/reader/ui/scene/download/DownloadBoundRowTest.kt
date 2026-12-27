package com.lanraragi.reader.ui.scene.download

import com.lanraragi.reader.dao.DownloadInfo
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28], application = android.app.Application::class)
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

    @Test
    fun clickRejectsStalePositionsBeforeSelectionOrOpening() {
        val activity = org.robolectric.Robolectric.buildActivity(androidx.fragment.app.FragmentActivity::class.java).setup().get()
        val callback = object : DownloadGalleryOpenHelper.Callback {
            override val activity2 = activity
            override val ehContext = activity
            override val viewModel: DownloadsViewModel get() = error("unused")
            override var mList = rows.take(501)
            override val mRecyclerView = com.lanraragi.reader.widget.list.EasyRecyclerView(activity)
            override val mAdapter = null
            override val viewLifecycleOwner = activity
            var offset = 500
            var selected = 0
            var opened = 0
            override val selection: DownloadSelectionHelper? get() { selected++; return null }
            override fun positionInList(position: Int) = position + offset
            override fun listIndexInPage(position: Int) = position - offset
            override fun launchGallery(intent: android.content.Intent) = error("wrong route")
            override fun openTankCard(info: DownloadInfo) { opened++ }
        }
        val helper = DownloadGalleryOpenHelper(callback)
        repeat(2) { org.junit.Assert.assertFalse(helper.onItemClick(10, "row-510")) }
        callback.offset = 0
        callback.mList = rows.take(499)
        org.junit.Assert.assertFalse(helper.onItemClick(10, "row-510"))
        org.junit.Assert.assertEquals(0, callback.selected)
        callback.mList[10].arcid = "TANK_1688000000"
        org.junit.Assert.assertTrue(helper.onItemClick(10, "TANK_1688000000"))
        org.junit.Assert.assertEquals(1, callback.opened)
    }
}
