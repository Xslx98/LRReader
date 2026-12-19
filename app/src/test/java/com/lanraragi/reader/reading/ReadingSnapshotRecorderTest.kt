package com.lanraragi.reader.reading

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.stubDataModule
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The end of a reading session lands in the archive's history snapshot
 * ([ReadingSnapshotRecorder]): the continue-reading widget and the reading
 * statistics read the page from there, and for offline reading nothing else
 * ever moves it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ReadingSnapshotRecorderTest {

    @get:Rule
    val appState = AppStateResetRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private lateinit var db: AppDatabase
    private lateinit var history: HistoryRepository

    @Before
    fun setUp() {
        Settings.initialize(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        history = HistoryRepository(db.archiveLocalStateDao(), db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun install(data: IDataModule) {
        ServiceRegistry.initializeForTest(coroutine = CoroutineModule(nonFatalSink = { uncaught += it }), data = data)
    }

    private fun sessionEndingOn(page0: Int) =
        ReadingSessionEnd(ARCID, PROFILE, startPage = 0, endPage = page0, pageCount = 100)

    private fun awaitRecorderIdle() {
        val scope = ServiceRegistry.coroutineModule.ioScope
        awaitUntil(message = "the recorder's write never ended") { scope.coroutineContext.job.children.none() }
    }

    @Test
    fun `the page a session ended on becomes the snapshot's 1-based progress`() {
        val stub = stubDataModule()
        install(object : IDataModule by stub {
            override val historyRepository: HistoryRepository = history
        })
        runBlocking { history.putHistoryInfo(archive(progress = 10)) }

        ReadingSnapshotRecorder.onSessionEnd(sessionEndingOn(page0 = 41))

        awaitRecorderIdle()
        val snapshot = runBlocking { history.getArchiveSnapshot(ARCID, PROFILE) }
        assertEquals(42, snapshot?.progress)
    }

    @Test
    fun `a snapshot that cannot be written does not leave an uncaught exception`() {
        // The stub's history repository throws on access.
        install(stubDataModule())

        ReadingSnapshotRecorder.onSessionEnd(sessionEndingOn(page0 = 41))

        awaitRecorderIdle()
        assertEquals(emptyList<Throwable>(), uncaught)
    }

    private fun archive(progress: Int) = Archive(
        arcid = ARCID, title = "T", tags = emptyMap(), pagecount = 100, progress = progress,
        extension = "zip", filename = "f.zip", thumbnailUrl = "", rating = 0f, isnew = false,
        lastreadtime = 0L, serverProfileId = PROFILE,
    )

    private companion object {
        const val ARCID = "00000000000000000000000000000000000000e8"
        const val PROFILE = 1L
    }
}
