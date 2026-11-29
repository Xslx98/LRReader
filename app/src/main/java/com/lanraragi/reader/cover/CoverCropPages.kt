package com.lanraragi.reader.cover

import com.lanraragi.reader.archive.ArchivePageList
import com.lanraragi.reader.client.api.LRREmptyBodyException
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.client.api.await
import com.lanraragi.reader.client.api.resolvePageUrl
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import java.io.IOException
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
 * The original page a long-strip cover is cropped from, and where the crop
 * starts. An archive's comes from its [CoverCropStore] entry (page 0 from the
 * top without one). A tank's is its remembered member page when both its
 * crop and its [TankCoverChoiceStore] choice are known, else its first
 * member's page 0 — the page upstream makes the cover from.
 */
class CoverCropPages(
    private val client: () -> OkHttpClient,
    private val pageClient: () -> OkHttpClient,
    private val crops: CoverCropStore = CoverCropStore.default,
    private val choices: TankCoverChoiceStore = TankCoverChoiceStore.default,
) {

    /** A page's bytes and the [CoverCrop.rows] start for it. */
    class Page(val bytes: ByteArray, val topFraction: Float)

    /** Downloads the page behind [target]'s cover; throws on a failed call. */
    suspend fun load(target: CoverCropTarget): Page {
        val conn = ServerConnection(UNKNOWN_PROFILE, target.baseUrl, client())
        val crop = crops.get(target.id)
        val choice = if (target.isTank && crop != null) choices.get(target.id) else null
        val (arcid, page0, topFraction) = when {
            choice != null -> Triple(choice.arcid, choice.page0, crop?.topFraction ?: 0f)
            target.isTank -> Triple(firstMember(conn, target.id), 0, 0f)
            else -> Triple(target.id, crop?.page0 ?: 0, crop?.topFraction ?: 0f)
        }
        val pages = ArchivePageList.load(conn, arcid)
        val path = pages.getOrNull(page0) ?: throw NoSuchElementException("archive $arcid has no page $page0")
        return Page(download(resolvePageUrl(target.baseUrl, path)), topFraction)
    }

    private suspend fun download(url: String): ByteArray {
        val request = Request.Builder().url(url).get().build()
        return pageClient().newCall(request).await().use { response ->
            // An image, so not ensureSuccess (which wants a JSON body).
            if (!response.isSuccessful) throw IOException("page HTTP ${response.code}")
            (response.body ?: throw LRREmptyBodyException()).bytes()
        }
    }

    private suspend fun firstMember(conn: ServerConnection, tankId: String): String =
        LRRTankoubonApi.getTankoubonFull(conn.client, conn.baseUrl, tankId, page = 0).result.archives.firstOrNull()
            ?: throw NoSuchElementException("tank $tankId has no members")

    private companion object {
        /** The lookups below only use the URL and client; the cover URL names no profile. */
        const val UNKNOWN_PROFILE = -1L
    }
}
