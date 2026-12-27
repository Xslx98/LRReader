package com.lanraragi.reader.download

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.TankGroupReconciler
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.dao.toArchiveJson
import com.lanraragi.reader.domain.Archive
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [TankFillDispatcher.dispatch] (audit 2026-12-18 L-G10): what "download the
 * whole tank" sends to the download service, and the group it records.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankFillDispatchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var fixture: DownloadEngineFixture

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fixture = DownloadEngineFixture(context, SteeredWorkerEnv(tmp.root))
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    /** What the service was sent, oldest first: the action and the archive ids it carries. */
    private fun sentToTheService(): List<Pair<String?, List<String>>> {
        val app = shadowOf(context as Application)
        return generateSequence { app.nextStartedService }.map { intent ->
            assertEquals(DownloadService::class.java.name, intent.component?.className)
            val ids = intent.getStringArrayListExtra(DownloadService.KEY_ARCID_LIST)
                ?: listOfNotNull(intent.getParcelableExtra<Archive>(DownloadService.KEY_ARCHIVE)?.arcid)
            assertNull("members go to the default label", intent.getStringExtra(DownloadService.KEY_LABEL))
            intent.action to ids.toList()
        }.toList()
    }

    @Test
    fun queueNeverClaimsBlockedMembersOrSchedulesAnOverlapTwice() = runBlocking {
        val blocked = downloadRow("busy", DownloadState.DOWNLOAD).apply { serverProfileId = 2 }
        val done = downloadRow("local", DownloadState.FINISH).apply { serverProfileId = 7 }
        fixture.seedRows(blocked, done)
        val item = blocked.toArchive().copy(serverProfileId = 7)
        val tankId = "TANK_1234567890"
        fun entry(archive: Archive) = com.lanraragi.reader.dao.ShelfBook(
            7, archive.arcid, archive.toArchiveJson(), -1, null, 0,
        )
        val books = listOf(entry(item), entry(done.toArchive()), entry(item.copy(arcid = tankId)))
        val queue = QueueDownload(kotlinx.coroutines.Dispatchers.IO, fixture.manager, { 7L }) { listOf(item) }
        val result = queue.enqueue(context, 7, books)
        assertEquals(context.getString(com.lanraragi.reader.R.string.queue_result, 0, 1, 1, 0), result)
        assertNull(fixture.dbRepo.getTankGroup(tankId, 7))
        assertEquals(0, sentToTheService().size)
    }

    @Test
    fun dispatch_restartsTheUnfinishedRows_addsTheMissingOnes_andRecordsTheWholeTank() {
        fixture.seedRows(downloadRow("m1", DownloadState.FINISH), downloadRow("m2", DownloadState.FAILED).apply { serverProfileId = 7L })
        val members = listOf("m1", "m2", "m3", "m4").map { downloadRow(it).toArchive() }
        val plan = TankFillDispatcher.plan(members, fixture.manager::getDownloadState)

        TankFillDispatcher.dispatch(context, fixture.manager, plan, "TANK_9", "Series", 7L, members.map { it.arcid })

        assertEquals(
            listOf(
                DownloadService.ACTION_START_RANGE to listOf("m2"),
                DownloadService.ACTION_START to listOf("m3"),
                DownloadService.ACTION_START to listOf("m4"),
            ),
            sentToTheService(),
        )
        // The finished member is in the group too, so the card shows the whole tank.
        val group = runBlocking { fixture.dbRepo.getTankGroup("TANK_9", 7L) }!!
        assertEquals("Series", group.name)
        assertEquals(7L, group.serverProfileId)
        assertEquals(listOf("m1", "m2", "m3", "m4"), TankGroupReconciler.decode(group.memberIdsJson))
    }

    @Test
    fun dispatch_withEverythingOnDisk_sendsNothing_butStillRecordsTheGroup() {
        fixture.seedRows(downloadRow("m1", DownloadState.FINISH))
        val members = listOf(downloadRow("m1").toArchive())
        val plan = TankFillDispatcher.plan(members, fixture.manager::getDownloadState)

        TankFillDispatcher.dispatch(context, fixture.manager, plan, "TANK_9", "Series", 7L, listOf("m1"))

        assertEquals(emptyList<Pair<String?, List<String>>>(), sentToTheService())
        assertEquals(listOf("m1"), TankGroupReconciler.decode(runBlocking { fixture.dbRepo.getTankGroup("TANK_9", 7L) }!!.memberIdsJson))
    }
}
