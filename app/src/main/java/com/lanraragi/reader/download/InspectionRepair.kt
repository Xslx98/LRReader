package com.lanraragi.reader.download

import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.storage.StorageFile
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Repair is serialized by the inspection service. The user chose this report, never newly discovered pages. */
internal class InspectionRepair(private val report: InspectionReport) {
    private val db get() = ServiceRegistry.dataModule.downloadDbRepository
    private val target = report.target

    suspend fun run(current: Map<Int, Damage>): String {
        val id = target.id
        val row = db.downloadRowsForMembers(listOf(id)).singleOrNull() ?: return "identity"
        val root = row.downloadRootUri
        val dir = DownloadDirs.findGalleryDownloadDir(id, root) ?: return "identity"
        val marker = DownloadDirMarker.read(dir) ?: return "identity"
        if (marker.pageOrder == null || !matches(dir, root, marker)) return "identity"
        return replacePages(current, dir, root, marker)
    }

    private suspend fun replacePages(
        current: Map<Int, Damage>, dir: StorageFile, root: String?, marker: DownloadDirMarker,
    ): String {
        val id = target.id
        val connection = ServerConnections.forProfile(target.owner)
        val pages = freshList(connection.baseUrl)
        if (!sameOrder(marker, pages)) return "identity"
        val wanted = report.issues.filter { (page, damage) -> damage.repairable && current[page] == damage }
        if (wanted.isEmpty()) return "identity"
        for ((page, damage) in wanted) {
            val path = pages[page - 1]
            val file = DownloadPageNaming.pageFile(dir.file, page - 1, path)
            if (!permitted(file, damage)) return "identity"
            val saved = VerifiedReplacement.replace(
                file, { staged ->
                    fetch(connection.baseUrl, path, staged)
                    if (!sameOrder(marker, freshList(connection.baseUrl))) throw IOException("Source order changed")
                },
                { DownloadInspection.inspect(it, DownloadInspection::deep) == null },
                { matches(dir, root, marker) && db.prepareRepair(id, target.generation.toLong()) },
            )
            if (!saved) return "failed"
            com.lanraragi.reader.cover.PageThumbnailCache.clearCache()
        }
        return "done"
    }

    private fun permitted(file: File, reason: Damage): Boolean {
        if (reason == Damage.MISSING) return !file.exists()
        return file.exists() && DownloadInspection.inspect(file, DownloadInspection::deep) == reason
    }

    private fun sameOrder(marker: DownloadDirMarker, pages: Array<String>) =
        marker.pagecount == pages.size && marker.pageOrder == PageOrder.fingerprint(pages)

    private suspend fun matches(dir: StorageFile, root: String?, marker: DownloadDirMarker): Boolean {
        if (marker.arcid != target.id || marker.serverProfileId != target.owner || target.owner <= 0) return false
        val pointer = db.sizePointer(target.id, target.owner, root, true) ?: return false
        val current = DownloadDirs.findGalleryDownloadDir(target.id, root)
        return current?.file == dir.file && pointer.generation.toString() == target.generation &&
            DownloadDirMarker.read(dir) == marker
    }

    /** A repair has one page in flight and yields to existing scheduled downloads. */
    private suspend fun awaitSlot(): com.lanraragi.reader.server.ServerConnection {
        while (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                !ServiceRegistry.dataModule.downloadManager.isIdle
            } || ServiceRegistry.dataModule.downloadReadingHooks.isForegroundReading
        ) delay(500)
        return ServerConnections.forProfile(target.owner)
    }

    private suspend fun freshList(url: String): Array<String> {
        var attempt = 0
        while (true) {
            val source = awaitSlot()
            check(source.baseUrl == url) { "Source changed" }
            try {
                return LRRArchiveApi.getFileList(source.client, url, target.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val decision = PageRetryPolicy.decideList(e, ++attempt)
                if (decision !is PageRetryPolicy.Decision.Retry) throw e
                delay(decision.delayMillis)
            }
        }
    }

    private suspend fun fetch(url: String, path: String, staged: File) {
        var attempt = 0
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            try {
                fetchOnce(url, path, staged)
                return
            } catch (e: IOException) {
                val decision = PageRetryPolicy.decide(e, ++attempt)
                if (decision !is PageRetryPolicy.Decision.Retry) throw e
                delay(decision.delayMillis)
            }
        }
    }

    private suspend fun fetchOnce(url: String, path: String, staged: File) {
        kotlin.coroutines.coroutineContext.ensureActive()
        if (awaitSlot().baseUrl != url) throw IOException("Source changed")
        suspendCancellableCoroutine<Unit> { continuation ->
            val row = DownloadInfo().apply { arcid = target.id; serverProfileId = target.owner }
            val worker = LRRDownloadWorker(ServiceRegistry.appModule.getContext(), row)
            continuation.invokeOnCancellation { worker.cancel() }
            try {
                worker.stageRepair(url, path, staged)
                continuation.resume(Unit)
            } catch (e: Exception) {
                continuation.resumeWithException(e)
            } finally {
                worker.cancel()
            }
        }
    }
}
