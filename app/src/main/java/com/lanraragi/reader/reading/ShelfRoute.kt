package com.lanraragi.reader.reading

import android.content.Context
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.client.api.LRRServerApi
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.dao.ShelfBook
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.util.suspendRunCatching

/** Only invoked for a specific user request on IO. No network probes while binding rows. */
internal object ShelfRoute {
    class Target(val item: Archive, val seed: TankSessionSeed?, val page: Int, val fraction: Float)
    class Missing : java.io.IOException()

    fun missing(id: String, error: LRRHttpException, healthy: Boolean): Boolean {
        if (!healthy || error.code !in listOf(400, 404, 410)) return false
        val message = error.serverError ?: return false
        val type = if (isTankoubonId(id)) "tankoubon" else "archive"
        return message.contains(id) && message.contains(type, true) &&
            (message.contains("not found", true) || message.contains("does not exist", true))
    }

    fun resume(page: Int, at: Long, progress: Int, time: Long): Int {
        val server = ReadingProgressReconciler.normalizeEpochSeconds(time)
        if (at > 0 && server <= at / 1000) return page
        return ReadingProgressReconciler.resolve(page, at / 1000, progress, server)
    }

    suspend fun open(context: Context, row: ShelfBook, replay: Boolean): Target {
        val source = ServerConnections.forProfile(row.profile)
        return try {
            if (isTankoubonId(row.book)) tank(context, row, replay) else {
                val dir = DownloadDirResolver.localDownloadDir(context, row.archive)
                val local = dir != null && DownloadDirResolver.isLocalCopyComplete(dir, row.archive.pagecount)
                val item = if (local) row.archive else {
                    LRRArchiveApi.getArchiveMetadata(source.client, source.baseUrl, row.book)
                        .toArchive(row.profile, source.baseUrl).also { require(it.arcid == row.book) }
                }
                val page = when {
                    replay -> 0
                    local && row.activity > 0 -> row.page
                    else -> resume(row.page, row.activity, item.progress, item.lastreadtime)
                }
                target(row, item, null, page, replay)
            }
        } catch (error: LRRHttpException) {
            if (missing(row.book, error, true) && suspendRunCatching {
                    LRRServerApi.getServerInfo(source.client, source.baseUrl)
                    source.baseUrl == ServerConnections.forProfile(row.profile).baseUrl
                }.getOrDefault(false)
            ) throw Missing()
            throw error
        }
    }

    private fun target(row: ShelfBook, item: Archive, seed: TankSessionSeed?, page: Int, replay: Boolean): Target {
        val offset = if (page == row.page && !replay) row.fraction ?: 0f else 0f
        return Target(item, seed, page.coerceIn(0, (item.pagecount - 1).coerceAtLeast(0)), offset)
    }

    internal suspend fun localTank(
        context: Context, row: ShelfBook, repo: com.lanraragi.reader.dao.DownloadDbRepository,
        resolver: DownloadDirResolver,
    ): TankSessionSeed? {
        val ids = repo.getTankGroupMemberIds(row.book, row.profile)
        if (ids.isEmpty()) return null
        val rows = repo.downloadRowsForMembers(ids).associateBy { it.arcid }
        val members = ids.map { id ->
            val member = rows[id]?.takeIf { it.downloadState == DownloadState.FINISH } ?: return null
            val item = member.toArchive().copy(serverProfileId = row.profile)
            val dir = resolver.localDownloadDir(context, item) ?: return null
            if (!resolver.isLocalCopyComplete(dir, item.pagecount)) return null
            TankMemberSeed(id, item.title, item.pagecount)
        }
        return TankSessionSeed(row.book, row.archive.title, row.profile, members)
    }

    private suspend fun tank(context: Context, row: ShelfBook, replay: Boolean): Target {
        val seed = localTank(context, row, ServiceRegistry.dataModule.downloadDbRepository, DownloadDirResolver)
            ?: TankSessionRouter.resumeLaunch(context, row.book, row.profile).seed
        val page = when {
            replay -> 0
            seed.serverProgress > 0 -> TankProgress.start0(context, row.profile, row.book, seed.server)
            else -> row.page
        }
        return target(row, row.archive.copy(pagecount = seed.members.sumOf { it.pagecount }), seed, page, replay)
    }
}
