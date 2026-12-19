package com.lanraragi.reader.download

import android.content.Context
import androidx.room.Room
import com.lanraragi.reader.NoOpDownloadReadingHooks
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.containedTestScope
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The app side of [LRRDownloadWorker] under a test's control, and the
 * [factory] that puts real workers on it, for tests that run the real
 * scheduling. Until [serve] is called every worker stays at its first step
 * (resolving its server): a started download is then DOWNLOAD and stays so,
 * and nothing reaches the network.
 */
internal class SteeredWorkerEnv(private val downloadRoot: File) : LRRDownloadWorker.Env {

    private val server = CompletableDeferred<String>()
    private val client = OkHttpClient()

    /** What the workers see of the network. */
    val network = MutableStateFlow(true)

    /** How long one outage may pause a run; [Long.MAX_VALUE] = it never gives up. */
    @Volatile
    var waitBudgetMillis = Long.MAX_VALUE

    /** Arcids in the order the scheduler built their workers. */
    val built = CopyOnWriteArrayList<String>()

    val factory: DownloadWorkerFactory = { context, info ->
        built += info.arcid
        LRRDownloadWorker(context, info, this)
    }

    /** Lets the workers run against the server at [baseUrl]. */
    fun serve(baseUrl: String) {
        server.complete(baseUrl)
    }

    fun dirOf(arcid: String) = File(downloadRoot, arcid)

    override suspend fun serverUrl(info: DownloadInfo): String = server.await()
    override suspend fun downloadDir(info: DownloadInfo): File = dirOf(info.arcid).apply { mkdirs() }
    override fun isNetworkAvailable(): Boolean = network.value
    override val networkAvailability get() = network
    override fun networkWaitBudget() = NetworkWaitBudget(waitBudgetMillis)
    override val networkResumeBackoffMillis = 0L
    override suspend fun knownPagecount(info: DownloadInfo): Int? = null
    override suspend fun existingDownloadDir(info: DownloadInfo): File? = dirOf(info.arcid).takeIf { it.isDirectory }
    override val listClient: OkHttpClient get() = client
    override val pageClient: OkHttpClient get() = client
    override fun usableBytes(dir: File) = Long.MAX_VALUE
    override suspend fun storeChapters(info: DownloadInfo, serverUrl: String) = Unit
    override fun isForegroundReading() = false
}

/**
 * A LANraragi stand-in that serves every archive as [pageCount] small JPEG
 * pages. While [offline] is set every request dies on the wire, as it does
 * when the device loses its network.
 */
internal class FakeArchiveServer(private val pageCount: Int = 3) {

    private val server = MockWebServer()

    @Volatile
    var offline = false

    /** 1-based pages served while online, in arrival order. */
    val servedPages = CopyOnWriteArrayList<Int>()

    /** Page-list requests that got an answer. */
    val servedLists = CopyOnWriteArrayList<String>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (request.method == "HEAD") return MockResponse()
                if (offline) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
                if (path.endsWith("/files")) {
                    servedLists += path
                    val pages = (1..pageCount).joinToString(",") { "\"./page?path=$it.jpg\"" }
                    return MockResponse().setBody("""{"pages":[$pages]}""")
                }
                val page = Regex("path=(\\d+)\\.jpg").find(path)?.groupValues?.get(1)?.toInt()
                    ?: return MockResponse().setResponseCode(404)
                servedPages += page
                return MockResponse().setBody(Buffer().write(JPEG_PAGE))
            }
        }
        server.start()
    }

    val baseUrl: String get() = server.url("/").toString()

    fun shutdown() = server.shutdown()

    private companion object {
        val JPEG_PAGE = ByteArray(2048).also {
            it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte()
        }
    }
}

/**
 * A real [DownloadManager] on an in-memory Room database, installed as the
 * process's download manager, with its workers on [env]. The database and
 * the manager's scope run inline, so a row write has reached Room when the
 * call returns.
 */
internal class DownloadEngineFixture(
    private val context: Context,
    val env: SteeredWorkerEnv,
    readingHooks: DownloadReadingHooks = NoOpDownloadReadingHooks,
) {
    val scope: CoroutineScope
    val db: AppDatabase
    val dbRepo: DownloadDbRepository

    lateinit var manager: DownloadManager
        private set

    init {
        Settings.initialize(context)
        // Own the network module too: with a usable client the manager's
        // background rating sync would run into this fixture's data module.
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule())
        scope = containedTestScope()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dbRepo = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined)
        val history = HistoryRepository(db.archiveLocalStateDao(), db)
        ServiceRegistry.overrideForTest(
            data = object : IDataModule by stubDataModule() {
                override val downloadDbRepository get() = dbRepo
                override val downloadManager get() = manager
                override val downloadReadingHooks = readingHooks
                override val historyRepository get() = history
            }
        )
        ShadowLooper.idleMainLooper()
        DownloadResumeBanner.clear()
        restart()
    }

    /** A new manager over the same database: what the next process start does. */
    fun restart() {
        manager = DownloadManager(context, scope, workerFactory = env.factory)
        runBlocking { manager.awaitInitAsync() }
        ShadowLooper.idleMainLooper()
    }

    /**
     * The one way tests put existing downloads in place: [rows] as an earlier
     * session left them in Room, loaded by a fresh manager. Their state must
     * be one that survives a restart (NONE, FINISH, FAILED).
     */
    fun seedRows(vararg rows: DownloadInfo) {
        runBlocking {
            manager.repo.awaitDbWrites()
            dbRepo.putDownloadInfoBatch(rows.toList())
        }
        restart()
    }

    /** Starts [arcids] the way the screens do; with [env] not serving, each stays DOWNLOAD or WAIT. */
    fun start(vararg arcids: String) {
        for (arcid in arcids) manager.startDownload(downloadRow(arcid).toArchive(), null)
    }

    fun close() {
        scope.cancel()
        ShadowLooper.idleMainLooper()
        db.close()
        DownloadResumeBanner.clear()
        // Leave no module behind for the next class in this sandbox.
        ServiceRegistry.initializeForTest(coroutine = null)
    }
}

/**
 * For tests of the repository on its own: adds [info]'s download through the
 * repository's add path (the one a CSV import takes; the row is queued for
 * Room) and returns the live row.
 */
internal fun DownloadRepository.add(info: DownloadInfo): DownloadInfo =
    addSingleDownload(info.toArchive(), info.label, info.state)!!.first

/** A download row for [DownloadEngineFixture.seedRows]. */
internal fun downloadRow(
    arcid: String,
    state: DownloadState = DownloadState.NONE,
    time: Long = 0L,
    label: String? = null,
    title: String = arcid,
): DownloadInfo = DownloadInfo().apply {
    this.arcid = arcid
    this.title = title
    this.state = state
    this.time = time
    this.label = label
}
