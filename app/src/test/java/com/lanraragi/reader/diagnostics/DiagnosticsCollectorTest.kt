package com.lanraragi.reader.diagnostics

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.containedTestScope
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.DownloadFailureReason
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadLabel
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile

/**
 * Audit 2026-12-18 D-G3: the Android half of "Share diagnostics". The zip's
 * format and redaction are [DiagnosticsBundleTest]'s; this covers what the
 * collector gathers, where it writes, and that the FileProvider can hand out
 * exactly that file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DiagnosticsCollectorTest {

    @get:Rule
    val appState = AppStateResetRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var scope: CoroutineScope? = null
    private var db: AppDatabase? = null

    @Before
    fun setUp() {
        Settings.initialize(context)
        Settings.getPreferences().edit().clear().commit()
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule(), data = stubDataModule())
    }

    @After
    fun tearDown() {
        scope?.cancel()
        ShadowLooper.idleMainLooper()
        db?.close()
        File(context.cacheDir, "diagnostics").deleteRecursively()
    }

    private fun entries(zip: File): Map<String, String> = ZipFile(zip).use { z ->
        z.entries().toList().associate { e -> e.name to z.getInputStream(e).readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun theBundle_holdsTheCollectedFacts_withoutTheServerAddressOrPrivateSettings() {
        installActiveServer("http://lrr.example.com:3000")
        Settings.getPreferences().edit().putInt("theme", 2).putString("proxy_ip", "203.0.113.9").commit()
        val downloads = DiagnosticsInfo.DownloadSummary(
            byState = mapOf(DownloadState.FINISH to 4),
            failures = mapOf(DownloadFailureReason.NETWORK to 2),
            labels = 3,
        )

        val zip = DiagnosticsCollector.build(context, downloads)

        val files = entries(zip)
        val info = files.getValue("info.txt")
        assertTrue(info, "Package=${context.packageName}\n" in info)
        assertTrue(info, "ActiveServer=scheme=http, lan=false\n" in info)
        assertTrue(info, "FINISH=4\n" in info)
        assertTrue(info, "Labels=3\n" in info)
        assertTrue(info, "Failed.NETWORK=2\n" in info)
        assertEquals("theme=2\n", files.getValue("settings.txt"))
        assertFalse("the server host is in the bundle", files.values.any { "lrr.example.com" in it })
    }

    @Test
    fun aSecondBundle_replacesTheFirst_soOnlyOneCopyStaysOnDisk() {
        val dir = File(context.cacheDir, "diagnostics")
        val stale = File(dir, "lrreader-diagnostics-20200101-000000.zip").apply {
            parentFile!!.mkdirs()
            writeText("old")
        }

        val zip = DiagnosticsCollector.build(context, downloads = null)

        assertFalse(stale.exists())
        assertEquals(listOf(zip), dir.listFiles()!!.toList())
        assertTrue(entries(zip).getValue("info.txt"), "unavailable\n" in entries(zip).getValue("info.txt"))
    }

    /** What the settings screen calls: the same zip, built on the process IO scope and awaited. */
    @Test
    fun buildInBackground_returnsTheFinishedZip_withEverySection() {
        Settings.getPreferences().edit().putInt("theme", 2).commit()

        val zip = runBlocking { DiagnosticsCollector.buildInBackground(context, downloads = null) }!!

        assertEquals(File(context.cacheDir, "diagnostics"), zip.parentFile)
        val files = entries(zip)
        assertEquals(setOf("info.txt", "settings.txt", "events.txt", "logcat.txt"), files.keys)
        assertEquals("theme=2\n", files.getValue("settings.txt"))
        assertTrue(files.getValue("info.txt"), "Package=${context.packageName}\n" in files.getValue("info.txt"))
    }

    /**
     * The zip is shared through the FileProvider, which hands out only the
     * folders `res/xml/filepaths.xml` lists: the folder [DiagnosticsCollector]
     * writes to has to be one of its cache paths, and the provider must stay
     * private with per-share grants. (`FileProvider.getUriForFile` itself
     * compares paths with '/' and cannot run on a Windows host JVM.)
     */
    @Test
    fun theZip_isWrittenWhereThePrivateFileProviderMayShareFrom() {
        val zip = DiagnosticsCollector.build(context, downloads = null)

        val provider = context.packageManager.resolveContentProvider(
            "${context.packageName}.fileprovider", PackageManager.GET_META_DATA,
        )!!
        val cachePaths = HashSet<String>()
        val xml = provider.loadXmlMetaData(context.packageManager, "android.support.FILE_PROVIDER_PATHS")!!
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            if (xml.eventType == XmlPullParser.START_TAG && xml.name == "cache-path") {
                cachePaths += xml.getAttributeValue(null, "path")
            }
        }
        assertTrue("$cachePaths", zip.parentFile!!.relativeTo(context.cacheDir).path in cachePaths)
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
    }

    /**
     * What the share hands to the other app: the zip as a content Uri of this
     * app's provider, with the read grant that lets the receiver open it (the
     * provider is private). The grant travels as the flag plus the clip.
     *
     * FileProvider matches a file to its roots by '/' paths, so this cannot
     * pass on a Windows host JVM: skipped there, run by CI on Linux.
     */
    @Test
    fun theShare_sendsTheZipAsAContentUri_withAReadGrant() {
        assumeTrue("FileProvider needs '/' as the path separator", File.separatorChar == '/')
        val zip = DiagnosticsCollector.build(context, downloads = null)

        val chooser = DiagnosticsCollector.shareIntent(context, zip, "Share diagnostics")

        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals("Share diagnostics", chooser.getCharSequenceExtra(Intent.EXTRA_TITLE))
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("application/zip", send.type)
        val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java)
        assertEquals(Uri.parse("content://${context.packageName}.fileprovider/diagnostics/${zip.name}"), uri)
        assertTrue("no read grant", send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("the grant covers the clip's Uri", uri, send.clipData?.getItemAt(0)?.uri)
    }

    @Test
    fun theDownloadSummary_countsTheQueueByStateAndFailureReason() {
        val manager = managerWith(
            "a" to DownloadState.FINISH, "b" to DownloadState.FINISH, "c" to DownloadState.FAILED,
            "d" to DownloadState.FAILED, "e" to DownloadState.FAILED, "f" to DownloadState.NONE,
        )
        val byArcid = manager.allDownloadInfoList.associateBy { it.arcid }
        byArcid.getValue("c").failureReason = DownloadFailureReason.NETWORK
        byArcid.getValue("d").failureReason = DownloadFailureReason.NETWORK
        byArcid.getValue("e").failureReason = DownloadFailureReason.NO_SPACE

        assertEquals(
            DiagnosticsInfo.DownloadSummary(
                byState = mapOf(DownloadState.FINISH to 2, DownloadState.FAILED to 3, DownloadState.NONE to 1),
                failures = mapOf(DownloadFailureReason.NETWORK to 2, DownloadFailureReason.NO_SPACE to 1),
                labels = 1,
            ),
            DiagnosticsCollector.downloadSummary(),
        )
    }

    /** The settings screen calls it before anything else; a missing queue must not stop the share. */
    @Test
    fun theDownloadSummary_isNull_whenTheQueueCannotBeRead() {
        assertNull(DiagnosticsCollector.downloadSummary())
    }

    private fun managerWith(vararg rows: Pair<String, DownloadState>): DownloadManager {
        val room = inMemoryAppDatabase(context)
            .also { db = it }
        val repository = DownloadDbRepository(room.archiveLocalStateDao(), room.downloadDao(), room, Dispatchers.Unconfined)
        lateinit var manager: DownloadManager
        ServiceRegistry.overrideForTest(
            data = object : IDataModule by stubDataModule() {
                override val downloadManager: DownloadManager get() = manager
                override val downloadDbRepository: DownloadDbRepository get() = repository
            },
        )
        installActiveServer("http://localhost:3000")
        runBlocking {
            room.downloadDao().insertLabel(DownloadLabel().apply { label = "Later"; time = 1 })
            repository.putDownloadInfoBatch(
                rows.mapIndexed { i, (id, s) ->
                    DownloadInfo().apply { arcid = id; title = id; state = s; time = i.toLong() }
                }
            )
        }
        manager = DownloadManager(context, containedTestScope().also { scope = it })
        runBlocking { manager.awaitInitAsync() }
        ShadowLooper.idleMainLooper()
        return manager
    }
}
