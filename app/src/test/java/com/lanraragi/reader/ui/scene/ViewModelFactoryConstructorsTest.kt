package com.lanraragi.reader.ui.scene

import androidx.lifecycle.SavedStateHandle
import com.lanraragi.reader.ui.scene.download.DownloadLabelsViewModel
import com.lanraragi.reader.ui.scene.download.DownloadsViewModel
import com.lanraragi.reader.ui.scene.gallery.detail.GalleryDetailViewModel
import com.lanraragi.reader.ui.scene.gallery.detail.PageThumbnailsViewModel
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListViewModel
import com.lanraragi.reader.ui.scene.gallery.list.QuickSearchViewModel
import com.lanraragi.reader.ui.scene.history.HistoryViewModel
import com.lanraragi.reader.ui.scene.stats.LibraryStatsViewModel
import com.lanraragi.reader.ui.scene.stats.ReadingStatsViewModel
import com.lanraragi.reader.ui.scene.tankdetail.TankDetailViewModel
import com.lanraragi.reader.ui.scene.tankdetail.TankMembersViewModel
import com.lanraragi.reader.ui.scene.tankdetail.TankPageThumbnailsViewModel
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The scenes create their ViewModels with the default factory, which looks
 * the constructor up by reflection: a dependency without a default, or a
 * `SavedStateHandle` ViewModel without `@JvmOverloads`, compiles and then
 * crashes when the screen opens (or silently stops saving its state).
 */
class ViewModelFactoryConstructorsTest {

    private val savingState = listOf(
        DownloadsViewModel::class.java,
        GalleryListViewModel::class.java,
        HistoryViewModel::class.java,
        LibraryStatsViewModel::class.java,
    )

    private val plain = listOf(
        DownloadLabelsViewModel::class.java,
        GalleryDetailViewModel::class.java,
        LRRCategoriesViewModel::class.java,
        PageThumbnailsViewModel::class.java,
        QuickSearchViewModel::class.java,
        ReadingStatsViewModel::class.java,
        SecurityViewModel::class.java,
        ServerConfigViewModel::class.java,
        ServerListViewModel::class.java,
        TankDetailViewModel::class.java,
        TankMembersViewModel::class.java,
        TankPageThumbnailsViewModel::class.java,
    )

    @Test
    fun `the default factory can create every screen's ViewModel`() {
        val missing = savingState.filter { it.constructors.none { c -> c.parameterTypes.contentEquals(arrayOf(SavedStateHandle::class.java)) } } +
            plain.filter { it.constructors.none { c -> c.parameterCount == 0 } }

        assertEquals(emptyList<Class<*>>(), missing)
    }
}
