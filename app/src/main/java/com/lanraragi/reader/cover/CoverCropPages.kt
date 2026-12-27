package com.lanraragi.reader.cover

import com.lanraragi.reader.archive.ArchivePageList
import com.lanraragi.reader.client.api.previewBytes
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.client.api.await
import com.lanraragi.reader.client.api.resolvePageUrl
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import java.io.IOException
import kotlinx.coroutines.sync.Semaphore
import okhttp3.OkHttpClient
import okhttp3.Request

/** Which cover a thumbnail URL is: an archive's or a tank's, on the server at [baseUrl]. */
data class CoverCropTarget(val baseUrl: String, val id: String, val isTank: Boolean) {

    companion object {

        /**
         * The cover behind `{base}/api/archives|tankoubons/{id}/thumbnail[?…]`, or null for any
         * other URL, including a single page's thumbnail (`?page=N`), which is not the cover.
         */
        fun of(url: String): CoverCropTarget? {
            val path = url.substringBefore('?').substringBefore('#')
            if (!path.endsWith("/thumbnail")) return null
            val query = url.substringAfter('?', "").substringBefore('#')
            if (query.split('&').any { it.startsWith("page=") }) return null
            val head = path.removeSuffix("/thumbnail")
            val id = head.substringAfterLast('/')
            val kind = head.substringBeforeLast('/')
            return when {
                id.isEmpty() -> null
                kind.endsWith("/api/archives") -> CoverCropTarget(kind.removeSuffix("/api/archives"), id, false)
                kind.endsWith("/api/tankoubons") -> CoverCropTarget(kind.removeSuffix("/api/tankoubons"), id, true)
                else -> null
            }
        }
    }
}

/**
 * The original page a long-strip cover is cut from ([page0] of [arcid] on
 * [baseUrl]) and where the cut starts. It is also the crop's identity: the
 * same source always gives the same crop, whichever cover asks for it, so
 * [cacheKey] keeps a crop across cover stamps. A tank's per-process stamp
 * (audit C38) then re-checks the thumbnail without cutting the page again,
 * and a tank cut from its first member's page 0 shares that archive's crop.
 * An LANraragi arcid is a hash of the archive file, so new content is a new
 * source.
 */
data class CropSource(val baseUrl: String, val arcid: String, val page0: Int, val topFraction: Float) {

    /** Disk-cache key of the crop of this source. */
    val cacheKey: String
        get() {
            // -0f and 0f are the same place; bits keep the key locale-free.
            val top = if (topFraction == 0f) 0 else topFraction.toBits()
            return "crop:v$FORMAT:${baseUrl.trimEnd('/')}|$arcid|$page0|$top"
        }

    private companion object {
        /** Bump when [CoverCropFetcher.crop] makes a different picture from the same page. */
        const val FORMAT = 1
    }
}

/**
 * Where a long-strip cover comes from. An archive's source is its
 * [CoverCropStore] entry (page 0 from the top without one). A tank's is its
 * remembered member page when both its crop and its [TankCoverChoiceStore]
 * choice are known, else its first member's page 0 — the page upstream makes
 * the cover from.
 */
class CoverCropPages(
    private val client: () -> OkHttpClient,
    private val pageClient: () -> OkHttpClient,
    private val crops: CoverCropStore = CoverCropStore.default,
    private val choices: TankCoverChoiceStore = TankCoverChoiceStore.default,
    private val maxPageBytes: Long = Runtime.getRuntime().maxMemory() / 32,
) {
    // Shared by all covers from one loader. Include the original page in
    // the budget, not just the region decoder's much smaller output.
    internal val cropSlot = Semaphore(1)

    /**
     * [target]'s source when it is known without the network: always for an
     * archive; for a tank only with both a crop and a choice.
     */
    fun resolveLocal(target: CoverCropTarget): CropSource? {
        val crop = crops.get(target.id)
        if (!target.isTank) return CropSource(target.baseUrl, target.id, crop?.page0 ?: 0, crop?.topFraction ?: 0f)
        crop ?: return null
        val choice = choices.get(target.id) ?: return null
        return CropSource(target.baseUrl, choice.arcid, choice.page0, crop.topFraction)
    }

    /** [target]'s source; a tank without a known one asks the server for its first member. Throws on a failed call. */
    suspend fun resolve(target: CoverCropTarget): CropSource =
        resolveLocal(target) ?: CropSource(target.baseUrl, firstMember(target), 0, 0f)

    /** Downloads [source]'s page; throws on a failed call. */
    suspend fun download(source: CropSource): ByteArray {
        val request = Request.Builder().url(resolvePageUrl(source.baseUrl, pagePath(source))).get().build()
        val call = pageClient().newCall(request)
        return call.await().use { response ->
            // An image, so not ensureSuccess (which wants a JSON body).
            if (!response.isSuccessful) throw IOException("page HTTP ${response.code}")
            call.previewBytes(response, maxPageBytes)
        }
    }

    private suspend fun pagePath(source: CropSource): String =
        ArchivePageList.load(connection(source.baseUrl), source.arcid).getOrNull(source.page0)
            ?: throw NoSuchElementException("archive ${source.arcid} has no page ${source.page0}")

    private suspend fun firstMember(target: CoverCropTarget): String {
        val conn = connection(target.baseUrl)
        return LRRTankoubonApi.getTankoubonFull(conn.client, conn.baseUrl, target.id, page = 0)
            .result.archives.firstOrNull()
            ?: throw NoSuchElementException("tank ${target.id} has no members")
    }

    /** The lookups here only use the URL and client; the cover URL names no profile. */
    private fun connection(baseUrl: String) = ServerConnection(UNKNOWN_PROFILE, baseUrl, client())

    private companion object {
        const val UNKNOWN_PROFILE = -1L
    }
}
