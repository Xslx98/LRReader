package com.lanraragi.reader.dao

import android.content.Context
import org.robolectric.shadows.ShadowLog
import com.lanraragi.reader.inMemoryAppDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext

/**
 * Locks the dispatcher contract of [DownloadDbRepository.observeDownloads]:
 * the per-row `archive_json` decode (`toDownloadInfoView`) must run on the
 * injected decode dispatcher, NOT on the collector's dispatcher. Collectors
 * live on the main thread (`viewModelScope` in [DownloadsViewModel]), and an
 * O(N) kotlinx-serialization parse of the whole download list on main is a
 * jank source on every structural emission.
 *
 * The decode has no hook, so the test reads where it ran off its one trace:
 * a row whose `archive_json` does not parse is logged (debug builds) with the
 * parse failure, and that failure's stack holds the frames of whoever ran the
 * decode. Room's own query runs on the injected dispatcher wherever the
 * decode sits, so "the dispatcher was used" proves nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DownloadDbRepositoryDecodeDispatcherTest {

    /**
     * Runs its work inline, so everything it runs has [dispatch] on its
     * stack. isDispatchNeeded defaults to true: whatever flowOn(this) puts
     * upstream goes through [dispatch].
     */
    private class RecordingDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }

    private lateinit var db: AppDatabase
    private lateinit var dao: ArchiveLocalStateDao
    private val decodeDispatcher = RecordingDispatcher()
    private lateinit var repo: DownloadDbRepository

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = inMemoryAppDatabase(ctx)
        dao = db.archiveLocalStateDao()
        repo = DownloadDbRepository(dao, db.downloadDao(), db, decodeDispatcher)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeDownloads_decodesRowsOnInjectedDispatcher() = runTest {
        dao.insertNew(
            ArchiveLocalState(
                arcid = "arc-flowon",
                serverProfileId = 1L,
                archiveJson = "not json",
                downloadState = DownloadState.FINISH,
                downloadTime = 1000L,
            )
        )

        val list = repo.observeDownloads().first()

        assertEquals(listOf("arc-flowon"), list.map { it.arcid })
        val decodes = ShadowLog.getLogsForTag("EntityMapper").mapNotNull { it.throwable }
        assertEquals("one row was decoded, and its parse failure logged", 1, decodes.size)
        assertTrue(
            "archive_json was decoded outside the injected dispatcher:\n" + decodes[0].stackTraceToString(),
            decodes[0].stackTrace.any { it.className == RecordingDispatcher::class.java.name },
        )
    }
}
