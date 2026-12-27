package com.lanraragi.reader.cover

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.CachePolicy
import coil3.request.Options
import coil3.toUri
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [CoverCropFetcher] (owner decision 2026-11-29): a long-strip server
 * thumbnail is replaced by a card-shaped crop of the original page, kept in
 * the disk cache under its source; anything else, or any failure, is the
 * thumbnail as before. A new [CoverCropFetcher.Factory] stands for a new
 * process (its remembered sources are per process), a new stamp for a cover
 * re-keyed by [TankCoverCacheStamp].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverCropFetcherTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val arcid = "a".repeat(40)
    private val first = "c".repeat(40)
    private val second = "d".repeat(40)
    private val tankId = "TANK_1700000001"
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    private lateinit var server: MockWebServer
    private lateinit var loader: ImageLoader
    private lateinit var factory: CoverCropFetcher.Factory
    private val pageGets = CopyOnWriteArrayList<String>()
    private val apiGets = CopyOnWriteArrayList<String>()

    /** The tank's members, in server order (its cover is the first one's page 0). */
    @Volatile
    private var members = listOf(first, second)

    /** What the wrapped network fetch serves as the server thumbnail. */
    private var thumbnail = png(100, 1000)

    /**
     * The original page. Robolectric's region decoder yields the region's
     * size but no pixels, so which rows are cut is pinned by CoverCropTest.
     */
    private val page = png(100, 1000)

    @Volatile
    private var pageStatus = 200

    /** How long the server holds a page's headers back. */
    @Volatile
    private var pageDelayMs = 0L

    @Volatile
    private var pageReply: MockResponse? = null

    @Volatile
    private var pageGate: CountDownLatch? = null

    /** Closes of the wrapped fetch's thumbnail source (a disk snapshot or a response body in the app). */
    private val thumbCloses = AtomicInteger()

    private class Slot : CoverCropStore.Storage, TankCoverChoiceStore.Storage {
        private var value: String? = null
        override fun read(): String? = value
        override fun write(value: String?) {
            this.value = value
        }
    }

    private val crops = CoverCropStore(Slot())
    private val choices = TankCoverChoiceStore(Slot())
    private lateinit var client: OkHttpClient

    private val network = object : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher = Fetcher {
            val counted = object : ForwardingSource(Buffer().write(thumbnail)) {
                override fun close() {
                    thumbCloses.incrementAndGet()
                    super.close()
                }
            }
            SourceFetchResult(ImageSource(counted.buffer(), options.fileSystem), "image/png", DataSource.NETWORK)
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val files = Regex(".*/api/archives/([0-9a-f]+)/files").matchEntire(path)
                return when {
                    files != null -> {
                        apiGets.add(path)
                        val id = files.groupValues[1]
                        MockResponse().setBody("""{"pages":["./$id/p0.png","./$id/p1.png"]}""")
                    }
                    "/api/tankoubons/" in path -> {
                        apiGets.add(path)
                        val list = members.joinToString(",") { "\"$it\"" }
                        MockResponse().setBody("""{"result":{"id":"$tankId","archives":[$list]},"total":2}""")
                    }
                    else -> {
                        pageGets.add(path)
                        pageGate?.await(5, TimeUnit.SECONDS)
                        pageReply?.let { return it }
                        if (pageStatus != 200) {
                            MockResponse().setResponseCode(pageStatus)
                        } else {
                            MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(page))
                                .setHeadersDelay(pageDelayMs, TimeUnit.MILLISECONDS)
                        }
                    }
                }
            }
        }
        server.start()
        client = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
        loader = ImageLoader.Builder(context)
            .diskCache { DiskCache.Builder().directory(tmp.newFolder().toOkioPath()).maxSizeBytes(8L shl 20).build() }
            .build()
        newProcess()
    }

    /** A fresh factory: nothing remembered in memory, the disk cache kept. */
    private fun newProcess(limit: Long = page.size.toLong()) {
        factory = CoverCropFetcher.Factory(
            network,
            CoverCropPages({ client }, { client }, crops, choices, maxPageBytes = limit),
            Dispatchers.Default,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        loader.shutdown()
    }

    private fun png(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GRAY)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun fetch(
        network: CachePolicy = CachePolicy.ENABLED,
        id: String = arcid,
        base: String = "",
    ): SourceFetchResult = fetchUrl(server.url("$base/api/archives/$id/thumbnail").toString(), "preview:large:$id:0", network)

    private fun fetchTank(stamp: Long, network: CachePolicy = CachePolicy.ENABLED, base: String = ""): SourceFetchResult =
        fetchUrl(
            server.url("$base/api/tankoubons/$tankId/thumbnail?ts=$stamp").toString(),
            "preview:large:$tankId:$stamp",
            network,
        )

    private fun fetchUrl(url: String, key: String, network: CachePolicy): SourceFetchResult = runBlocking {
        fetchNow(url, key, network)
    }

    private suspend fun fetchNow(url: String, key: String, network: CachePolicy = CachePolicy.ENABLED): SourceFetchResult {
        val options = Options(context, diskCacheKey = key, networkCachePolicy = network)
        return factory.create(url.toUri(), options, loader)!!.fetch() as SourceFetchResult
    }

    private fun tankCalls() = apiGets.count { "/api/tankoubons/" in it }

    private fun fileListCalls() = apiGets.count { it.endsWith("/files") }

    private fun bytesOf(result: SourceFetchResult): ByteArray =
        result.source.use { it.source().readByteArray() }

    private fun decode(bytes: ByteArray): Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    @Test
    fun aLongStripThumbnail_becomesACardCutFromThePage_cachedOnDisk() {
        crops.put(arcid, CoverCropStore.Crop(page0 = 1, topFraction = 0.5f, profileId = 1L))

        val first = fetch()
        val card = decode(bytesOf(first))

        assertEquals(100, card.width)
        assertEquals(150, card.height)
        assertEquals(listOf("/$arcid/p1.png"), pageGets.toList())
        assertEquals("the replaced thumbnail is closed", 1, thumbCloses.get())

        val again = fetch()

        assertEquals(DataSource.DISK, again.dataSource)
        assertEquals(150, decode(bytesOf(again)).height)
        assertEquals("the page is downloaded once", 1, pageGets.size)
    }

    @Test
    fun anOrdinaryThumbnail_isServedAsIs() {
        thumbnail = png(350, 500)

        val result = fetch()
        assertEquals("a thumbnail handed back stays open for Coil", 0, thumbCloses.get())
        assertArrayEquals(thumbnail, bytesOf(result))
        assertEquals(emptyList<String>(), pageGets.toList())
    }

    @Test
    fun aFailedPage_servesTheThumbnail_andTriesAgainNextTime() {
        pageStatus = 500

        assertArrayEquals(thumbnail, bytesOf(fetch()))
        assertArrayEquals(thumbnail, bytesOf(fetch()))
        assertEquals("no crop was kept, so the second load asks again", 2, pageGets.size)
    }

    @Test
    fun offline_servesTheThumbnailWithoutAskingForThePage() {
        assertArrayEquals(thumbnail, bytesOf(fetch(network = CachePolicy.DISABLED)))
        assertEquals(emptyList<String>(), pageGets.toList())
    }

    @Test
    fun anArchiveCrop_isServedOfflineFromDisk() {
        fetch()

        val offline = fetch(network = CachePolicy.DISABLED)

        assertEquals(DataSource.DISK, offline.dataSource)
        assertEquals(150, decode(bytesOf(offline)).height)
        assertEquals(1, pageGets.size)
    }

    @Test
    fun aNewPlaceOnThePage_orANewPage_isCutAgain_underTheSameStamp() {
        fetch()
        crops.put(arcid, CoverCropStore.Crop(page0 = 0, topFraction = 0.5f, profileId = 1L))
        fetch()
        crops.put(arcid, CoverCropStore.Crop(page0 = 1, topFraction = 0.5f, profileId = 1L))
        fetch()

        assertEquals(listOf("/$arcid/p0.png", "/$arcid/p0.png", "/$arcid/p1.png"), pageGets.toList())
    }

    @Test
    fun theSameArchiveOnTwoServers_isCutForEach() {
        fetch(base = "/s1")
        fetch(base = "/s2")

        assertEquals(2, pageGets.size)
    }

    @Test
    fun aTankCrop_outlivesTheProcessStamp_withoutThePageListOrThePage() {
        val firstRun = fetchTank(stamp = 100)
        assertEquals(150, decode(bytesOf(firstRun)).height)
        assertEquals(listOf("/$first/p0.png"), pageGets.toList())

        newProcess()
        val cold = fetchTank(stamp = 200)

        assertEquals(DataSource.DISK, cold.dataSource)
        assertEquals(150, decode(bytesOf(cold)).height)
        assertEquals("the page is cut once", 1, pageGets.size)
        assertEquals("the page list is read once", 1, fileListCalls())
        assertEquals("only the first member is asked again", 2, tankCalls())
    }

    @Test
    fun aTankBoundAgainInTheSameProcess_asksNothing() {
        fetchTank(stamp = 100)

        val again = fetchTank(stamp = 100)

        assertEquals(DataSource.DISK, again.dataSource)
        assertEquals(1, tankCalls())
        assertEquals(1, pageGets.size)
    }

    @Test
    fun aTankWhoseFirstMemberChanged_isCutFromTheNewOne() {
        fetchTank(stamp = 100)
        members = listOf(second, first)

        newProcess()
        fetchTank(stamp = 200)

        assertEquals(listOf("/$first/p0.png", "/$second/p0.png"), pageGets.toList())
    }

    @Test
    fun aTankWhoseCoverIsNoLongerALongStrip_isTheThumbnail_notTheOldCrop() {
        // A remembered place makes the old crop findable before any request: it still must not win.
        choices.put(tankId, TankCoverChoiceStore.Choice(second, page0 = 1, profileId = 1L))
        crops.put(tankId, CoverCropStore.Crop(page0 = 1, topFraction = 0f, profileId = 1L))
        fetchTank(stamp = 100)
        thumbnail = png(350, 500)

        newProcess()
        val cold = fetchTank(stamp = 200)

        assertArrayEquals(thumbnail, bytesOf(cold))
        assertEquals(1, pageGets.size)
    }

    @Test
    fun aTankCutFromItsFirstMembersFirstPage_sharesThatArchivesCrop() {
        fetch(id = first)

        val tank = fetchTank(stamp = 100)

        assertEquals(DataSource.DISK, tank.dataSource)
        assertEquals(1, pageGets.size)
        assertEquals(1, fileListCalls())
    }

    @Test
    fun aTankWithARememberedPlace_isServedOfflineFromDisk() {
        choices.put(tankId, TankCoverChoiceStore.Choice(second, page0 = 1, profileId = 1L))
        crops.put(tankId, CoverCropStore.Crop(page0 = 1, topFraction = 0.25f, profileId = 1L))
        fetchTank(stamp = 100)
        assertEquals(listOf("/$second/p1.png"), pageGets.toList())

        newProcess()
        val offline = fetchTank(stamp = 200, network = CachePolicy.DISABLED)

        assertEquals(DataSource.DISK, offline.dataSource)
        assertEquals(150, decode(bytesOf(offline)).height)
        assertEquals("a remembered place needs no tank call", 0, tankCalls())
    }

    @Test
    fun aQueuedDuplicateReusesTheCropAndOtherPagesWaitForTheSlot() = runBlocking {
        val gate = CountDownLatch(1)
        pageGate = gate
        fun start(id: String) = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            fetchNow(server.url("/api/archives/$id/thumbnail").toString(), "key:$id")
        }
        val original = start(arcid)
        awaitUntil(message = "missing original request") { pageGets.isNotEmpty() }
        val duplicate = start(arcid)
        val next = start(first)
        val abandoned = start(second)
        try {
            abandoned.cancelAndJoin()
            assertEquals(1, fileListCalls())
        } finally {
            gate.countDown()
        }
        bytesOf(original.await())
        val cached = duplicate.await()
        assertEquals(DataSource.DISK, cached.dataSource)
        bytesOf(cached)
        bytesOf(next.await())
        assertEquals(listOf("/$arcid/p0.png", "/$first/p0.png"), pageGets.toList())
    }

    @Test
    fun oversizedKnownAndChunkedPagesAndHtmlKeepTheOriginalThumbnail() {
        newProcess(page.size - 1L)
        assertArrayEquals(thumbnail, bytesOf(fetch()))
        pageReply = MockResponse().setChunkedBody(Buffer().write(page), 23)
        assertArrayEquals(thumbnail, bytesOf(fetch()))
        newProcess()
        pageReply = MockResponse().setHeader("Content-Type", "text/html").setBody(Buffer().write(page))
        assertArrayEquals(thumbnail, bytesOf(fetch()))
        pageReply = MockResponse().setHeader("Content-Type", "application/octet-stream").setChunkedBody(Buffer().write(page), 23)
        assertEquals(150, decode(bytesOf(fetch())).height)
        assertEquals(4, pageGets.size)
    }

    @Test
    fun cancellationWhileReadingAnOpenBodyClosesTheFallback() {
        val reading = CountDownLatch(1)
        client = client.newBuilder().eventListener(object : okhttp3.EventListener() {
            override fun responseBodyStart(call: okhttp3.Call) {
                if (call.request().url.encodedPath.endsWith("/p0.png")) reading.countDown()
            }
        }).build()
        pageReply = MockResponse().setBody(Buffer().write(page)).throttleBody(1, 2, TimeUnit.SECONDS)
        runBlocking {
            val url = server.url("/api/archives/$arcid/thumbnail").toString()
            val job = launch(Dispatchers.IO) { fetchNow(url, "preview:large:$arcid:0") }
            check(reading.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
        }
        assertEquals(1, thumbCloses.get())
    }

    @Test
    fun aCropCancelledWhileThePageLoads_closesTheThumbnail() {
        pageDelayMs = 2_000 // long enough to cancel in, short enough for the server to shut down
        runBlocking {
            val url = server.url("/api/archives/$arcid/thumbnail").toString()
            val job = launch(Dispatchers.IO) { fetchNow(url, "preview:large:$arcid:0") }
            awaitUntil(message = "the page was never asked for") { pageGets.isNotEmpty() }
            job.cancelAndJoin()
        }

        assertEquals(1, thumbCloses.get())
    }

    @Test
    fun theSameTankOnTwoServers_keepsACropForEach() {
        fetchTank(stamp = 100, base = "/s1")
        fetchTank(stamp = 100, base = "/s2")

        assertEquals("tank ids and stamps can repeat across servers", 2, pageGets.size)
    }
}
