package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryPageView
import com.lanraragi.framework.lib.glgallery.GalleryProvider
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.GetText
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.diagnostics.DiagLog
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.resetReaderStatics
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.job
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.rules.ExternalResource
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A LANraragi server on [MockWebServer] and the process state a real reader
 * provider ([LRRGalleryProvider], [DirGalleryProvider], [TankGalleryProvider])
 * or reading helper needs to run against it: a real coroutine module, a
 * network module on a plain client, the server as profile [PROFILE] (the
 * active one), empty local progress stores and a pinned progress profile.
 * The test thread is the render thread until the rule ends.
 *
 * Requests are answered by the [route]s, newest first; a request no route
 * takes gets a 404. HEAD is always answered empty. Every request is listed in
 * [requests] as "METHOD path?query" on receipt: wait for the client-side
 * effect, or use [awaitRequest] only for a request that is itself the effect.
 *
 * ```
 * @get:Rule val harness = ReaderServerHarness()
 * ```
 */
internal class ReaderServerHarness : ExternalResource() {

    val context: Context = ApplicationProvider.getApplicationContext()
    val server = MockWebServer()

    /** The server's base URL, as stored on profile [PROFILE]. */
    lateinit var url: String
        private set

    /** Every request received, as "METHOD path?query". */
    val requests = CopyOnWriteArrayList<String>()

    /** What reached the app's coroutine exception handler: in production a non-fatal report, or a crash. */
    val uncaught = CopyOnWriteArrayList<Throwable>()

    private val routes = CopyOnWriteArrayList<(RecordedRequest) -> MockResponse?>()
    private val appState = AppStateResetRule()

    override fun apply(base: Statement, description: Description): Statement =
        appState.apply(super.apply(base, description), description)

    override fun before() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") return MockResponse()
                requests += "${request.method} ${request.path}"
                return routes.firstNotNullOfOrNull { it(request) } ?: MockResponse().setResponseCode(HTTP_NOT_FOUND)
            }
        }
        server.start()
        url = server.url("").toString().removeSuffix("/")
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        ServiceRegistry.initializeForTest(
            coroutine = CoroutineModule(nonFatalSink = { uncaught += it }),
            network = stubNetworkModule(client),
            data = stubDataModule(),
        )
        installActiveServer(url, id = PROFILE)
        GetText.initialize(context)
        GalleryUtils.setRenderThread()
        LocalReadingProgress.resetForTest()
        LocalReadingProgress.profileId = { PROFILE }
        clearReadingState()
        ArchiveProgressOutbox.installForTesting(context.getSharedPreferences(OUTBOX_PREFS, Context.MODE_PRIVATE))
    }

    override fun after() {
        server.shutdown()
        ArchiveProgressOutbox.installForTesting(null)
        LocalReadingProgress.resetForTest()
        clearReadingState()
        resetReaderStatics()
    }

    private fun clearReadingState() {
        for (name in listOf(LocalReadingProgress.PREFS, TANK_PROGRESS_PREFS, OUTBOX_PREFS)) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        ReadingContextStore.clear()
        // TankSeedStore has no clear: a seed no tank id matches stands for "none".
        TankSeedStore.publish(TankSessionSeed("", "", 0L, emptyList()))
        ReaderPageCache.clearCache()
        DiagLog.ring.clear()
    }

    /** Answers requests of [method] whose path (without query) matches [path] with [answer]. */
    fun route(method: String, path: Regex, answer: (RecordedRequest) -> MockResponse) {
        routes.add(0) { request ->
            val requestPath = request.requestUrl?.encodedPath.orEmpty()
            if (request.method == method && path.matches(requestPath)) answer(request) else null
        }
    }

    /** Answers requests of [method] for exactly [path] (without query) with [body]. */
    fun route(method: String, path: String, body: String = "{}", code: Int = HTTP_OK) =
        route(method, Regex(Regex.escape(path))) { MockResponse().setResponseCode(code).setBody(body) }

    /**
     * Serves archive [arcid]: a file list of [pages] pages, metadata with
     * [progress] (1-indexed) read at [lastReadTime] (epoch seconds), and the
     * "new" flag clear. The metadata answer waits for [metadataGate], for a
     * test that needs something to happen in the reader first.
     */
    fun serveArchive(
        arcid: String,
        pages: Int,
        progress: Int = 0,
        lastReadTime: Long = 0L,
        metadataGate: CountDownLatch? = null,
    ) {
        val paths = (1..pages).joinToString(",") { "\"api/archives/$arcid/page?path=$it.png\"" }
        route("GET", "/api/archives/$arcid/files", """{"pages":[$paths]}""")
        route("GET", Regex(Regex.escape("/api/archives/$arcid/metadata"))) {
            metadataGate?.await(GATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            MockResponse().setBody(archiveJson(arcid, pages, progress, lastReadTime))
        }
        route("DELETE", "/api/archives/$arcid/isnew")
    }

    /** Serves tank [tankId] with [members] (arcid to page count) in that order, at [progress] (1-indexed, global). */
    fun serveTank(tankId: String, members: List<Pair<String, Int>>, progress: Int = 0) {
        val ids = members.joinToString(",") { "\"${it.first}\"" }
        val data = members.joinToString(",") { (arcid, pages) -> archiveJson(arcid, pages, 0, 0L) }
        route(
            "GET", "/api/tankoubons/$tankId/full",
            """{"result":{"id":"$tankId","name":"Tank $tankId","summary":"","tags":"","progress":$progress,""" +
                """"archives":[$ids],"full_data":[$data]},"total":${members.size},"filtered":${members.size}}""",
        )
    }

    /** Answers every progress PUT (archive and tank) with [code]. */
    fun answerProgressWith(code: Int) =
        route("PUT", Regex("/api/(archives|tankoubons)/[^/]+/progress/\\d+")) { MockResponse().setResponseCode(code) }

    /**
     * Holds every progress PUT until the returned latch is counted down, then
     * answers it with 200: for what must be true while a PUT is in flight.
     */
    fun holdProgressPuts(): CountDownLatch {
        val release = CountDownLatch(1)
        route("PUT", Regex("/api/(archives|tankoubons)/[^/]+/progress/\\d+")) {
            release.await(GATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            MockResponse()
        }
        return release
    }

    /** Waits until the app's background scope has no job left: everything a test set off has ended. */
    fun awaitBackgroundIdle() {
        val scope = ServiceRegistry.coroutineModule.ioScope
        awaitUntil(message = "a background job never ended") { scope.coroutineContext.job.children.none() }
    }

    /** The paths of the progress PUTs received so far, in order. */
    fun progressPuts(): List<String> =
        requests.filter { it.startsWith("PUT ") && "/progress/" in it }.map { it.removePrefix("PUT ") }

    /** Waits until a request starting with [prefix] ("METHOD path") was received and returns it. */
    fun awaitRequest(prefix: String): String {
        awaitUntil(message = "no request '$prefix' within 10 s; got $requests") { requests.any { it.startsWith(prefix) } }
        return requests.first { it.startsWith(prefix) }
    }

    /**
     * Starts [provider] the way the reader does: a listener, a GL root (here
     * one that runs idle work at once) and, right after the start, the
     * GalleryView. Without a view a start-position jump waits five seconds
     * for one.
     */
    fun <P : GalleryProvider2> start(provider: P): P {
        provider.setListener(NoOpGalleryListener())
        provider.setGLRoot(immediateGlRoot())
        provider.start()
        provider.galleryView = GalleryView.Builder(context, OnePageAdapter).build()
        return provider
    }

    private fun archiveJson(arcid: String, pages: Int, progress: Int, lastReadTime: Long) =
        """{"arcid":"$arcid","title":"Title $arcid","tags":"","isnew":"false","extension":"zip",""" +
            """"filename":"f","pagecount":$pages,"progress":$progress,"lastreadtime":$lastReadTime}"""

    private object OnePageAdapter : GalleryView.Adapter() {
        override fun onBind(view: GalleryPageView, index: Int) = Unit
        override fun onUnbind(view: GalleryPageView, index: Int) = Unit
        override fun getError(): String? = null
        override fun size(): Int = 1
    }

    companion object {
        /** The id of the server's profile, the active one. */
        const val PROFILE = 1L

        private const val TANK_PROGRESS_PREFS = "tank_progress_pending"
        private const val OUTBOX_PREFS = "reader_harness_outbox"
        private const val HTTP_OK = 200
        private const val HTTP_NOT_FOUND = 404
        private const val GATE_TIMEOUT_SECONDS = 10L

        /** A valid archive id (40 hex digits) ending in [n]. */
        fun arcid(n: Int): String = n.toString(16).padStart(40, '0')

        /** A valid tank id ending in [n]. */
        fun tankId(n: Int): String = "TANK_" + n.toString().padStart(10, '0')
    }
}

/** A provider listener that ignores every callback; a test overrides the ones it records. */
internal open class NoOpGalleryListener : GalleryProvider.Listener {
    override fun onDataChanged() = Unit
    override fun onPageWait(index: Int) = Unit
    override fun onPagePercent(index: Int, percent: Float) = Unit
    override fun onPageSucceed(index: Int, image: ImageWrapper) = Unit
    override fun onPageFailed(index: Int, error: String?) = Unit
    override fun onDataChanged(index: Int) = Unit
}

/** A [GLRoot] whose idle listeners run at once on the calling thread. */
internal fun immediateGlRoot(): GLRoot =
    Proxy.newProxyInstance(GLRoot::class.java.classLoader, arrayOf(GLRoot::class.java)) { _, method, args ->
        if (method.name == "addOnGLIdleListener") {
            (args!![0] as GLRoot.OnGLIdleListener).onGLIdle(null, false)
        }
        null
    } as GLRoot
