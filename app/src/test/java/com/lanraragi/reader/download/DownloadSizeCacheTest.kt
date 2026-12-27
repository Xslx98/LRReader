package com.lanraragi.reader.download

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DownloadSizeCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private val target = DownloadStorageUsage.Target("book", "file:///one", true, 7)

    private suspend fun database(block: suspend (DownloadDbRepository) -> Unit) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, "size.db").build()
        try {
            block(DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db))
        } finally {
            db.close()
        }
    }

    private fun row(state: DownloadState) = DownloadInfo().apply {
        arcid = target.arcid
        title = "Book"
        serverProfileId = target.owner
        downloadRootUri = target.rootUri
        this.state = state
    }

    @Test
    fun interruptedRepairInvalidatesBytesWithoutLosingResumeIdentity() = runBlocking {
        val dir = temp.newFolder("pages")
        database { repo ->
            repo.putDownloadInfo(row(DownloadState.FINISH))
            repo.putDownloadDirname("book", dir.name)
            val cache = DownloadSizeCache(repo, { temp.root })
            assertEquals(0L, cache.read(target))
            val generation = requireNotNull(repo.sizePointer("book")).generation
            val first = File(dir, "0001.jpg")
            suspend fun prepare() = repo.prepareRepair("book", generation)
            assertEquals(true, VerifiedReplacement.replace(first, { it.writeText("page") }, { true }, { prepare() }))
            try {
                VerifiedReplacement.replace(File(dir, "0002.jpg"), { throw java.io.IOException() }, { true }, { prepare() })
                org.junit.Assert.fail()
            } catch (_: java.io.IOException) {
                assertEquals("page", first.readText())
                assertEquals(null, repo.sizePointer("book")?.bytes)
                assertEquals(generation, repo.sizePointer("book")?.generation)
                assertEquals(4L, cache.read(target))
                assertEquals(false, repo.prepareRepair("book", generation + 1))
                assertEquals(4L, repo.sizePointer("book")?.bytes)
            }
        }
    }

    @Test
    fun deletingATankAndKeepingFilesStillInvalidatesMeasurements() = runBlocking {
        val dir = temp.newFolder("pages")
        database { repo ->
            repo.putDownloadInfo(row(DownloadState.FINISH))
            repo.putDownloadDirname("book", dir.name)
            repo.putTankGroup("TANK_1", 7, "One", listOf("book"))
            assertEquals(0L, DownloadSizeCache(repo, { temp.root }).read(target))
            repo.removeDownloadsAndDissolveTankGroups(listOf("book"), listOf("TANK_1@7"))
            assertEquals(null, repo.sizePointer("book")?.bytes)
        }
    }

    @Test
    fun coldRestartUsesPersistedZeroAndRefreshReplacesIt() = runBlocking {
        val dir = temp.newFolder("pages")
        database { repo ->
            repo.putDownloadInfo(row(DownloadState.FINISH))
            repo.putDownloadDirname("book", dir.name)
            assertEquals(0L, DownloadSizeCache(repo, { temp.root }).read(target))
        }
        database { repo ->
            var walks = 0
            val cache = DownloadSizeCache(repo, { temp.root }) {
                walks++
                DownloadStorageUsage.directorySize(it)
            }
            assertEquals(0L, cache.read(target))
            assertEquals(0, walks)
            assertEquals(null, cache.read(target.copy(owner = 8)))
            File(dir, "page").writeBytes(ByteArray(1024))
            assertEquals(1024L, cache.read(target, refresh = true))
            assertEquals(1024L, cache.read(target))
            assertEquals(1, walks)
            repo.putDownloadInfo(row(DownloadState.WAIT))
            repeat(2) { assertEquals(1024L, cache.read(target.copy(finished = false))) }
            assertEquals(null, cache.read(target.copy(owner = 8, finished = false)))
            assertEquals(3, walks)
            assertEquals(null, repo.sizePointer("book")?.bytes)
        }
    }

    @Test
    fun relinkDeletionAndWrongSourceCannotPublishAStaleWalk() = runBlocking {
        val dir = temp.newFolder("pages")
        database { repo ->
            repo.putDownloadInfo(row(DownloadState.FINISH))
            repo.putDownloadDirname("book", dir.name)
            val cache = DownloadSizeCache(repo, { temp.root })
            assertEquals(null, cache.read(target.copy(owner = 8)))
            assertEquals(null, cache.read(target.copy(rootUri = "file:///other")))
            val stale = DownloadSizeCache(repo, { temp.root }) {
                repo.putDownloadDirname("book", dir.name)
                17L
            }
            assertEquals(null, stale.read(target))
            assertEquals(null, repo.sizePointer("book")?.bytes)
            assertEquals(0L, cache.read(target))
            repo.removeDownloadInfoByArcid("book")
            assertEquals(null, cache.read(target))
        }
    }
}
