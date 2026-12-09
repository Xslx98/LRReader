package com.lanraragi.reader.cover

import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * [CoverCropTarget] and [CoverCropPages] (owner decision 2026-11-29): which
 * original page a long-strip cover is cut from, and from where.
 */
class CoverCropPagesTest {

    private val arcid = "a".repeat(40)
    private val member = "b".repeat(40)
    private val first = "c".repeat(40)
    private val tankId = "TANK_1700000001"

    private lateinit var server: MockWebServer
    private lateinit var pages: CoverCropPages
    private val gets = CopyOnWriteArrayList<String>()

    private class Slot : CoverCropStore.Storage, TankCoverChoiceStore.Storage {
        private var value: String? = null
        override fun read(): String? = value
        override fun write(value: String?) {
            this.value = value
        }
    }

    private val crops = CoverCropStore(Slot())
    private val choices = TankCoverChoiceStore(Slot())

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                gets.add(path)
                val files = Regex("/api/archives/([0-9a-f]+)/files").matchEntire(path)
                return when {
                    files != null -> {
                        val id = files.groupValues[1]
                        val list = (0 until 5).joinToString(",") { "\"./api/archives/$id/page?path=p$it.png\"" }
                        MockResponse().setBody("""{"pages":[$list]}""")
                    }
                    path.startsWith("/api/tankoubons/$tankId/full") -> MockResponse().setBody(
                        """{"result":{"id":"$tankId","name":"t","archives":["$first","$member"],"full_data":[]},""" +
                            """"total":2,"filtered":2}""",
                    )
                    path.contains("/page?path=") ->
                        MockResponse().setHeader("Content-Type", "image/png").setBody("bytes of $path")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val client = OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(1, TimeUnit.SECONDS).build()
        pages = CoverCropPages({ client }, { client }, crops, choices)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun base() = server.url("").toString().removeSuffix("/")

    private fun pageGets() = gets.filter { "/page?path=" in it }

    /** The page bytes and source behind [target], as the fetcher asks for them. */
    private suspend fun load(target: CoverCropTarget): Pair<CropSource, ByteArray> {
        val source = pages.resolve(target)
        return source to pages.download(source)
    }

    @Test
    fun coverUrls_nameTheirArchiveOrTank_underAnyBasePath() {
        assertEquals(
            CoverCropTarget("http://h:3000/lrr", arcid, isTank = false),
            CoverCropTarget.of("http://h:3000/lrr/api/archives/$arcid/thumbnail?ts=5"),
        )
        assertEquals(
            CoverCropTarget("http://h:3000", tankId, isTank = true),
            CoverCropTarget.of("http://h:3000/api/tankoubons/$tankId/thumbnail"),
        )
        assertNull(CoverCropTarget.of("http://h:3000/api/archives/$arcid/files"))
        assertNull(CoverCropTarget.of("http://h:3000/api/archives/$arcid/page?path=thumbnail"))
        assertNull(CoverCropTarget.of("http://h:3000/api/archives/$arcid/thumbnail?page=4"))
        assertNull(CoverCropTarget.of("http://h:3000/api/archives/$arcid/thumbnail?no_fallback=true&page=4"))
    }

    @Test
    fun anArchiveWithoutACrop_isCutFromPage0FromTheTop() = runTest {
        val (source, bytes) = load(CoverCropTarget(base(), arcid, isTank = false))

        assertEquals(listOf("/api/archives/$arcid/page?path=p0.png"), pageGets())
        assertEquals("bytes of /api/archives/$arcid/page?path=p0.png", String(bytes))
        assertEquals(0f, source.topFraction, 0f)
    }

    @Test
    fun anArchiveWithACrop_isCutFromItsPageAndPlace() = runTest {
        crops.put(arcid, CoverCropStore.Crop(page0 = 3, topFraction = 0.6f, profileId = 1L))

        val (source, _) = load(CoverCropTarget(base(), arcid, isTank = false))

        assertEquals(listOf("/api/archives/$arcid/page?path=p3.png"), pageGets())
        assertEquals(0.6f, source.topFraction, 0f)
    }

    @Test
    fun aTankWithACropAndAChoice_isCutFromTheChosenMemberPage() = runTest {
        choices.put(tankId, TankCoverChoiceStore.Choice(member, page0 = 2, profileId = 1L))
        crops.put(tankId, CoverCropStore.Crop(page0 = 2, topFraction = 0.3f, profileId = 1L))

        val (source, _) = load(CoverCropTarget(base(), tankId, isTank = true))

        assertEquals(listOf("/api/archives/$member/page?path=p2.png"), pageGets())
        assertEquals(0.3f, source.topFraction, 0f)
    }

    @Test
    fun aTankWithAChoiceButNoCrop_isCutFromItsFirstMembersFirstPageTop() = runTest {
        // A choice alone was made elsewhere (no crop written with it): the server cover is unknown.
        choices.put(tankId, TankCoverChoiceStore.Choice(member, page0 = 2, profileId = 1L))

        val (source, _) = load(CoverCropTarget(base(), tankId, isTank = true))

        assertEquals(listOf("/api/archives/$first/page?path=p0.png"), pageGets())
        assertEquals(0f, source.topFraction, 0f)
    }

    @Test
    fun aTankWithACropWhoseChoiceWasDropped_ignoresTheStalePlace() = runTest {
        crops.put(tankId, CoverCropStore.Crop(page0 = 2, topFraction = 0.3f, profileId = 1L))

        val (source, _) = load(CoverCropTarget(base(), tankId, isTank = true))

        assertEquals(listOf("/api/archives/$first/page?path=p0.png"), pageGets())
        assertEquals(0f, source.topFraction, 0f)
    }

    @Test
    fun aTankWithoutARememberedPlace_isNotKnownLocally_andAsksNothing() {
        crops.put(tankId, CoverCropStore.Crop(page0 = 2, topFraction = 0.3f, profileId = 1L))

        assertNull(pages.resolveLocal(CoverCropTarget(base(), tankId, isTank = true)))
        assertEquals(emptyList<String>(), gets.toList())
    }

    @Test
    fun theCropKey_namesTheServerArchivePageAndPlace() {
        val source = CropSource("http://h:3000", arcid, 2, 0.25f)

        assertEquals(source.cacheKey, source.copy(baseUrl = "http://h:3000/").cacheKey)
        assertEquals(source.copy(topFraction = 0f).cacheKey, source.copy(topFraction = -0f).cacheKey)
        assertNotEquals(source.cacheKey, source.copy(baseUrl = "http://h:3001").cacheKey)
        assertNotEquals(source.cacheKey, source.copy(arcid = member).cacheKey)
        assertNotEquals(source.cacheKey, source.copy(page0 = 3).cacheKey)
        assertNotEquals(source.cacheKey, source.copy(topFraction = 0.5f).cacheKey)
    }
}
