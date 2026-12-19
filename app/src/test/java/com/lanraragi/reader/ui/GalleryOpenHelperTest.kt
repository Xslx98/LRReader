package com.lanraragi.reader.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.content.IntentCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.ArchiveLocalState
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.download.DownloadDirs
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.module.INetworkModule
import com.lanraragi.reader.module.NetworkMonitor
import com.lanraragi.reader.settings.DownloadSettings
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.io.File

/**
 * Which reader [GalleryOpenHelper.buildReadIntent] opens for an archive: a
 * complete local copy is read from its directory, a partial one is streamed
 * with the directory attached (hybrid mode) while there is a network and read
 * as it is without one, and an archive with no local copy is streamed.
 *
 * The local copy here is found the way a pre-pointer download is (a folder
 * named after the title in the app's own download directory), so the test
 * needs no download row; what is decided from the directory is the same.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryOpenHelperTest {

    @get:Rule
    val appState = AppStateResetRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val network: Network = ShadowNetwork.newInstance(1)
    private val downloadDir = File(File(ctx.getExternalFilesDir(null), "download"), TITLE)
    private val db: AppDatabase get() = database
    private lateinit var monitor: NetworkMonitor
    private var restoreDownloadDirs: () -> Unit = {}

    @Before
    fun setUp() {
        Settings.initialize(ctx)
        DownloadSettings.putDownloadLocation(StorageFile(tmp.root))
        val downloads = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined)
        monitor = NetworkMonitor(ctx)
        // Start from "no network", whatever Robolectric's default network seeded.
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork?.let(monitor::handleLost)
        val network = stubNetworkModule()
        val data = stubDataModule()
        ServiceRegistry.initializeForTest(
            coroutine = CoroutineModule(nonFatalSink = {}),
            network = object : INetworkModule by network {
                override val networkMonitor: NetworkMonitor = monitor
            },
            data = object : IDataModule by data {
                override val downloadDbRepository: DownloadDbRepository = downloads
            },
        )
        restoreDownloadDirs = pointDownloadDirsAt(downloads)
    }

    @After
    fun tearDown() {
        restoreDownloadDirs()
        downloadDir.deleteRecursively()
        // Not closed: see [database].
        db.clearAllTables()
    }

    /**
     * [DownloadDirs] keeps, for the life of the process, the repository of
     * whichever caller first asked it for a directory: in a test run that is
     * some earlier test's, with its database closed. Nothing public reaches
     * it, so reflection points it at [repo]; the returned action puts the
     * earlier one back. When this class is the first to ask, the "earlier
     * one" is this class's own, which is why [database] is never closed.
     *
     * Temporary: the download batch of audit 2026-12-18 makes DownloadDirs
     * resolve the repository per call; this reflection goes when both are merged.
     */
    private fun pointDownloadDirsAt(repo: DownloadDbRepository): () -> Unit {
        val delegate = DownloadDirs::class.java.getDeclaredField("allocator\$delegate").apply { isAccessible = true }
        val allocator = checkNotNull((delegate.get(null) as Lazy<*>).value)
        val captured = allocator.javaClass.getDeclaredField("repo").apply { isAccessible = true }
        val before = captured.get(allocator)
        captured.set(allocator, repo)
        return { captured.set(allocator, before) }
    }

    private fun archive(pagecount: Int = 3) = Archive(
        arcid = ARCID, title = TITLE, tags = emptyMap(), pagecount = pagecount, progress = 0,
        extension = "zip", filename = "f.zip", thumbnailUrl = "", rating = 0f, isnew = false,
        lastreadtime = 0L, serverProfileId = 1L,
    )

    /** [pages] page files of the archive on disk. */
    private fun downloaded(pages: Int) {
        downloadDir.mkdirs()
        for (page in 1..pages) File(downloadDir, "%04d.jpg".format(page)).writeBytes(ByteArray(8))
    }

    private fun online() = monitor.handleAvailable(network)

    /** The archive is in the download list (queued), with nothing on disk yet. */
    @Suppress("DEPRECATION")
    private fun trackDownload() = runBlocking {
        db.archiveLocalStateDao().upsert(
            ArchiveLocalState(
                arcid = ARCID, serverProfileId = 1L, archiveJson = """{"arcid":"$ARCID","title":"$TITLE"}""",
                downloadState = DownloadState.WAIT, downloadTime = 1_000L,
            )
        )
    }

    private fun readIntent(archive: Archive = archive(), startPage: Int = -1, knownComplete: Boolean? = null): Intent =
        runBlocking { GalleryOpenHelper.buildReadIntent(ctx, archive, startPage, knownComplete) }

    private fun Intent.archive(): Archive? =
        IntentCompat.getParcelableExtra(this, GalleryActivity.KEY_ARCHIVE, Archive::class.java)

    @Test
    fun `a complete download is read from its directory`() {
        online()
        downloaded(pages = 3)

        val intent = readIntent()

        assertEquals(GalleryActivity.ACTION_DIR, intent.action)
        assertEquals(downloadDir.absolutePath, intent.getStringExtra(GalleryActivity.KEY_FILENAME))
        assertEquals(archive(), intent.archive())
        assertFalse(intent.hasExtra(GalleryActivity.KEY_DOWNLOAD_DIR))
    }

    @Test
    fun `a partial download is streamed with its directory attached while there is a network`() {
        online()
        downloaded(pages = 2)

        val intent = readIntent()

        assertEquals(GalleryActivity.ACTION_LRR, intent.action)
        assertEquals(downloadDir.absolutePath, intent.getStringExtra(GalleryActivity.KEY_DOWNLOAD_DIR))
        assertEquals(archive(), intent.archive())
        assertFalse(intent.hasExtra(GalleryActivity.KEY_FILENAME))
    }

    @Test
    fun `a partial download is read from its directory without a network`() {
        downloaded(pages = 2)

        val intent = readIntent()

        assertEquals(GalleryActivity.ACTION_DIR, intent.action)
        assertEquals(downloadDir.absolutePath, intent.getStringExtra(GalleryActivity.KEY_FILENAME))
    }

    @Test
    fun `an archive that is not downloaded is streamed, with or without a network`() {
        val offline = readIntent()
        online()
        val online = readIntent()

        for (intent in listOf(offline, online)) {
            assertEquals(GalleryActivity.ACTION_LRR, intent.action)
            assertEquals(archive(), intent.archive())
            assertFalse(intent.hasExtra(GalleryActivity.KEY_DOWNLOAD_DIR))
        }
    }

    @Test
    fun `a tracked download with no directory yet is streamed into a new one`() {
        online()
        trackDownload()

        val intent = readIntent()

        val allocated = File(tmp.root, TITLE)
        assertEquals(GalleryActivity.ACTION_LRR, intent.action)
        assertEquals(allocated.absolutePath, intent.getStringExtra(GalleryActivity.KEY_DOWNLOAD_DIR))
        assertTrue("the directory was created for the reader to fill", allocated.isDirectory)
    }

    @Test
    fun `the caller's word on completeness beats the page count`() {
        online()
        downloaded(pages = 2)

        // The downloads list knows the state; its archives carry no page count.
        val unfinished = readIntent(archive(pagecount = 0), knownComplete = false)
        val finished = readIntent(archive(pagecount = 3), knownComplete = true)

        assertEquals(GalleryActivity.ACTION_LRR, unfinished.action)
        assertEquals(downloadDir.absolutePath, unfinished.getStringExtra(GalleryActivity.KEY_DOWNLOAD_DIR))
        assertEquals(GalleryActivity.ACTION_DIR, finished.action)
    }

    @Test
    fun `an explicit start page is passed on, none leaves the page to the saved progress`() {
        online()

        assertEquals(5, readIntent(startPage = 5).getIntExtra(GalleryActivity.KEY_PAGE, -1))
        assertFalse(readIntent().hasExtra(GalleryActivity.KEY_PAGE))
    }

    private companion object {
        /**
         * One database for the class, for the life of the JVM and never
         * closed: DownloadDirs may keep this class's repository after the
         * last test (see [pointDownloadDirsAt]), and a later test class that
         * reaches DownloadDirs must find an open, empty database there, not a
         * closed one.
         */
        val database: AppDatabase by lazy {
            Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        }

        const val ARCID = "00000000000000000000000000000000000000c9"
        const val TITLE = "Open Helper Volume"
    }
}
