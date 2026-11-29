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
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
 * the disk cache; anything else, or any failure, is the thumbnail as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverCropFetcherTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val arcid = "a".repeat(40)
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    private lateinit var server: MockWebServer
    private lateinit var loader: ImageLoader
    private lateinit var factory: CoverCropFetcher.Factory
    private val pageGets = CopyOnWriteArrayList<String>()

    /** What the wrapped network fetch serves as the server thumbnail. */
    private var thumbnail = png(100, 1000)

    /**
     * The original page. Robolectric's region decoder yields the region's
     * size but no pixels, so which rows are cut is pinned by CoverCropTest.
     */
    private val page = png(100, 1000)

    @Volatile
    private var pageStatus = 200

    private class Slot : CoverCropStore.Storage, TankCoverChoiceStore.Storage {
        private var value: String? = null
        override fun read(): String? = value
        override fun write(value: String?) {
            this.value = value
        }
    }

    private val crops = CoverCropStore(Slot())

    private val network = object : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher = Fetcher {
            SourceFetchResult(ImageSource(Buffer().write(thumbnail), options.fileSystem), "image/png", DataSource.NETWORK)
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/files") -> MockResponse().setBody("""{"pages":["./p0.png","./p1.png"]}""")
                    else -> {
                        pageGets.add(path)
                        if (pageStatus != 200) {
                            MockResponse().setResponseCode(pageStatus)
                        } else {
                            MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(page))
                        }
                    }
                }
            }
        }
        server.start()
        val client = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
        loader = ImageLoader.Builder(context)
            .diskCache { DiskCache.Builder().directory(tmp.newFolder().toOkioPath()).maxSizeBytes(8L shl 20).build() }
            .build()
        factory = CoverCropFetcher.Factory(
            network,
            CoverCropPages({ client }, { client }, crops, TankCoverChoiceStore(Slot())),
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

    private fun fetch(network: CachePolicy = CachePolicy.ENABLED): SourceFetchResult = runBlocking {
        val url = server.url("/api/archives/$arcid/thumbnail").toString()
        val options = Options(context, diskCacheKey = "preview:large:$arcid:0", networkCachePolicy = network)
        factory.create(url.toUri(), options, loader)!!.fetch() as SourceFetchResult
    }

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
        assertEquals(listOf("/p1.png"), pageGets.toList())

        val again = fetch()

        assertEquals(DataSource.DISK, again.dataSource)
        assertEquals(150, decode(bytesOf(again)).height)
        assertEquals("the page is downloaded once", 1, pageGets.size)
    }

    @Test
    fun anOrdinaryThumbnail_isServedAsIs() {
        thumbnail = png(350, 500)

        assertArrayEquals(thumbnail, bytesOf(fetch()))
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
}
