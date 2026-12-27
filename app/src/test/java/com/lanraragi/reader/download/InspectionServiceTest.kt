package com.lanraragi.reader.download

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import java.io.File
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@org.robolectric.annotation.Implements(android.os.storage.StorageManager::class)
class InspectionVolume {
    @org.robolectric.annotation.Implementation
    fun getUuidForPath(path: File): java.util.UUID = java.util.UUID.nameUUIDFromBytes(path.path.toByteArray())

    @org.robolectric.annotation.Implementation
    fun getAllocatableBytes(uuid: java.util.UUID) = if (uuid.variant() == 2) Long.MAX_VALUE else 0L
}

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [InspectionVolume::class], sdk = [30], application = android.app.Application::class)
class InspectionServiceTest {
    @get:Rule val temp = TemporaryFolder()
    @Volatile private var reading = false
    private val hooks = object : DownloadReadingHooks by com.lanraragi.reader.NoOpDownloadReadingHooks {
        override val isForegroundReading get() = reading
    }
    private lateinit var fixture: DownloadEngineFixture
    private lateinit var context: Context
    private val server = MockWebServer()
    private val id = "a".repeat(40)
    private val row = downloadRow(id, DownloadState.FINISH).apply { pagecount = 2; serverProfileId = 1 }
    private val paths = arrayOf("/page?path=a.png", "/page?path=b.png")
    private lateinit var dir: File
    private val first get() = dir.resolve("0001.png")
    private val second get() = dir.resolve("0002.png")
    private val marker get() = DownloadDirMarker.of(row).copy(pageOrder = PageOrder.fingerprint(paths))
    private val checks get() = requireNotNull(ServiceRegistry.inspections)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fixture = DownloadEngineFixture(context, SteeredWorkerEnv(temp.root), hooks)
        row.downloadRootUri = temp.root.toURI().toString()
        fixture.seedRows(row)
        server.start()
        installActiveServer(server.url("/").toString().trimEnd('/'))
        ServiceRegistry.overrideForTest(app = stubAppModule(context), network = stubNetworkModule(OkHttpClient()))
        ServiceRegistry.installInspections(context)
        dir = runBlocking { requireNotNull(DownloadDirs.allocateGalleryDownloadDir(id, "Book", row.downloadRootUri)).file }
        assertTrue(DownloadDirMarker.write(StorageFile(dir), marker))
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        first.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @After
    fun close() {
        server.shutdown()
        fixture.close()
    }

    private fun list(reverse: Boolean = false) {
        val order = if (reverse) paths.reversed() else paths.toList()
        val entries = order.joinToString { "\"$it\"" }
        server.enqueue(MockResponse().setHeader("Cache-Control", "max-age=1800").setBody("""{"pages":[$entries]}"""))
    }

    private fun page() {
        server.enqueue(MockResponse().setBody(Buffer().write(first.readBytes())))
    }

    private fun finish(): InspectionReport {
        val handle = Robolectric.buildService(InspectionService::class.java).create()
        val service = handle.get()
        try {
            assertNull(service.onBind(null))
            service.onStartCommand(Intent(), 0, 1)
            service.onStartCommand(Intent(), 0, 2)
            val until = System.nanoTime() + 10_000_000_000L
            while (!shadowOf(service).isStoppedBySelf && System.nanoTime() < until) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(10)
            }
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertNull(checks.pending())
            assertNull(checks.progress.value)
            return runBlocking { checks.reports(listOf(row)).single() }
        } finally {
            handle.destroy()
        }
    }

    private fun diagnosis(): String {
        val logs = org.robolectric.shadows.ShadowLog.getLogsForTag("Inspection")
        return "Requests: ${server.requestCount}, first page: ${first.length()}, " +
            "usable: ${LRRDownloadWorker.Env.Production.usableBytes(dir)}, errors: ${logs.map { it.throwable?.stackTraceToString()?.take(500) }}"
    }

    private fun checkMissing(): InspectionReport {
        runBlocking {
            assertFalse(checks.start(emptyList(), false))
            assertTrue(checks.start(listOf(row, row), false))
            assertFalse(checks.start(listOf(row), false))
        }
        val report = finish()
        assertEquals(mapOf(2 to Damage.MISSING), report.issues)
        return report
    }

    @Test
    fun repairFetchesOnlyMissingPageAndVerifiesBothLists() {
        val before = checkMissing()
        list()
        page()
        list()
        runBlocking { assertTrue(checks.repair(before)) }
        val report = finish()
        assertEquals(diagnosis(), "done", report.repair)
        assertTrue(report.issues.isEmpty())
        assertEquals(2, report.expected)
        assertArrayEquals(first.readBytes(), second.readBytes())
        assertEquals(3, server.requestCount)
        assertTrue(server.takeRequest().path!!.endsWith("/files"))
        assertEquals(paths[1], server.takeRequest().path)
        assertTrue(server.takeRequest().path!!.endsWith("/files"))
        checks.forget(listOf(id))
        runBlocking { assertTrue(checks.reports(listOf(row)).isEmpty()) }
    }

    @Test
    fun changedOrderOrMissingEvidenceNeverCreatesAPage() {
        val before = checkMissing()
        list()
        page()
        list(reverse = true)
        runBlocking { assertTrue(checks.repair(before)) }
        val failed = finish()
        assertEquals(diagnosis(), "failed", failed.repair)
        assertFalse(second.exists())
        list(reverse = true)
        runBlocking { assertTrue(checks.repair(failed)) }
        val refused = finish()
        assertEquals("identity", refused.repair)
        assertTrue(DownloadDirMarker.write(StorageFile(dir), marker.copy(pageOrder = null)))
        runBlocking { assertTrue(checks.repair(refused)) }
        assertEquals("identity", finish().repair)
        assertFalse(second.exists())
        assertEquals(4, server.requestCount)
    }

    @Test
    fun transientFailuresRetryButForbiddenAndInvalidPagesPreserveOriginal() {
        val original = byteArrayOf(1, 2, 3)
        second.writeBytes(original)
        runBlocking { assertTrue(checks.start(listOf(row), true)) }
        val bad = finish()
        assertEquals(Damage.EMPTY, bad.issues[2])
        server.enqueue(MockResponse().setResponseCode(403))
        runBlocking { assertTrue(checks.repair(bad)) }
        val refused = finish()
        assertEquals("failed", refused.repair)
        assertArrayEquals(original, second.readBytes())
        list()
        server.enqueue(MockResponse().setResponseCode(404))
        runBlocking { assertTrue(checks.repair(refused)) }
        val gone = finish()
        assertEquals("failed", gone.repair)
        assertArrayEquals(original, second.readBytes())
        list()
        server.enqueue(MockResponse().setBody("invalid"))
        list()
        runBlocking { assertTrue(checks.repair(gone)) }
        val invalid = finish()
        assertEquals("failed", invalid.repair)
        assertArrayEquals(original, second.readBytes())
        server.enqueue(MockResponse().setResponseCode(503))
        list()
        server.enqueue(MockResponse().setResponseCode(503))
        page()
        list()
        runBlocking { assertTrue(checks.repair(invalid)) }
        assertEquals("done", finish().repair)
        assertArrayEquals(first.readBytes(), second.readBytes())
    }

    @Test
    fun requeuedDownloadRejectsOldReportAndExcludesWriters() {
        val before = checkMissing()
        row.state = DownloadState.WAIT
        runBlocking {
            fixture.dbRepo.putDownloadInfo(row)
            assertFalse(checks.repair(before))
            assertTrue(checks.start(listOf(row), false))
        }
        assertEquals(Damage.BUSY, finish().issues[0])
        assertEquals(0, server.requestCount)
    }

    @Test
    fun timeoutAndCancelKeepPriorReportUntilExplicitResume() {
        val prior = checkMissing()
        reading = true
        runBlocking { assertTrue(checks.start(listOf(row), true)) }
        val handle = Robolectric.buildService(InspectionService::class.java).create()
        val service = handle.get()
        service.onStartCommand(Intent(), 0, 1)
        checks.pause()
        service.onTimeout(1, 1)
        handle.destroy()
        ShadowLooper.idleMainLooper()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNotNull(checks.pending())
        runBlocking {
            val cancel = launch { checks.cancel() }
            kotlinx.coroutines.withTimeout(5000) {
                while (!cancel.isCompleted) {
                    ShadowLooper.idleMainLooper()
                    delay(5)
                }
            }
            assertFalse(checks.repair(prior.copy(time = 1)))
            assertNull(checks.pending())
            assertEquals(prior, checks.reports(listOf(row)).single())
            assertTrue(checks.start(listOf(row), true))
        }
        reading = false
        assertTrue(checks.resume())
        assertTrue(finish().deep)
    }
}
