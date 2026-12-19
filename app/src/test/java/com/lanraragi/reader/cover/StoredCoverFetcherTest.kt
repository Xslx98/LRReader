package com.lanraragi.reader.cover

import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [StoredCoverFetcher]: a downloaded archive's cover comes from its store
 * (so it shows offline), a miss is fetched the regular way and copied into
 * the store, and a store that cannot be used leaves a plain cover load.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class StoredCoverFetcherTest {

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val fromServer = byteArrayOf(1, 2, 3, 4, 5)
    private val urlFetches = CopyOnWriteArrayList<String>()

    /** Stands for the loader's regular fetch of a cover URL (disk cache, then network). */
    private val regularFetch = object : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher = Fetcher {
            urlFetches += data.toString()
            SourceFetchResult(ImageSource(Buffer().write(fromServer), options.fileSystem), "image/png", DataSource.NETWORK)
        }
    }
    private val loader = ImageLoader.Builder(context).components { add(regularFetch) }.build()

    private class Store(
        var stored: ByteArray? = null,
        val enabled: Boolean = true,
        val saveWorks: Boolean = true,
    ) : CoverStore {
        var opens = 0
        var saves = 0
        var removes = 0
        override fun isEnabled(): Boolean = enabled
        override fun open(): InputStream? {
            opens++
            return stored?.let(::ByteArrayInputStream)
        }
        override fun save(input: InputStream): Boolean {
            saves++
            if (!saveWorks) return false
            stored = input.readBytes()
            return true
        }
        override fun remove() {
            removes++
            stored = null
        }
    }

    private fun fetch(store: Store): SourceFetchResult = runBlocking {
        StoredCoverFetcher.Factory().create(StoredCover(URL, store), Options(context), loader).fetch() as SourceFetchResult
    }

    private fun SourceFetchResult.bytes(): ByteArray = source.source().use { it.readByteArray() }

    @Test
    fun `stored bytes are served without fetching the URL`() {
        val store = Store(stored = byteArrayOf(9, 8, 7))

        val result = fetch(store)

        assertArrayEquals(byteArrayOf(9, 8, 7), result.bytes())
        assertEquals(DataSource.DISK, result.dataSource)
        assertEquals(emptyList<String>(), urlFetches)
        assertEquals(0, store.saves)
    }

    @Test
    fun `a miss is fetched from the URL and copied into the store`() {
        val store = Store()

        val result = fetch(store)

        assertArrayEquals(fromServer, result.bytes())
        assertEquals("image/png", result.mimeType)
        assertEquals(DataSource.NETWORK, result.dataSource)
        assertEquals(listOf(URL), urlFetches)
        assertArrayEquals("the next load is served offline", fromServer, store.stored)
        assertEquals(0, store.removes)
    }

    @Test
    fun `a failed save leaves nothing behind and the cover still loads`() {
        val store = Store(saveWorks = false)

        val result = fetch(store)

        assertArrayEquals(fromServer, result.bytes())
        assertEquals(1, store.saves)
        assertEquals("a partly written file must not be served next time", 1, store.removes)
    }

    @Test
    fun `a store that cannot be used leaves a plain fetch`() {
        val store = Store(stored = byteArrayOf(9, 8, 7), enabled = false)

        val result = fetch(store)

        assertArrayEquals(fromServer, result.bytes())
        assertEquals(listOf(URL), urlFetches)
        assertEquals(0, store.opens)
        assertEquals(0, store.saves)
    }

    private companion object {
        const val URL = "http://192.168.0.2:3000/api/archives/abc/thumbnail"
    }
}
