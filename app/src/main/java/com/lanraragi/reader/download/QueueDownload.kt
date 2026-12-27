package com.lanraragi.reader.download

import android.content.Context
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.dao.ShelfBook
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** A queue is a snapshot. Dispatch each physical archive once, retaining complete tank memberships. */
internal class QueueDownload(
    private val io: CoroutineDispatcher,
    private val manager: DownloadManager = ServiceRegistry.dataModule.downloadManager,
    private val active: () -> Long = ServerSession::getActiveProfileId,
    private val tankMembers: (suspend (ShelfBook) -> List<Archive>)? = null,
) {
    private val blocked = hashSetOf<String>()
    private val seen = hashSetOf<String>()
    private var queued = 0
    private var reused = 0
    private var unavailable = 0
    private var failed = 0

    suspend fun enqueue(context: Context, owner: Long, books: List<ShelfBook>): String {
        for (book in books) {
            if (active() != owner) break
            suspendRunCatching { dispatch(context, owner, book) }.onFailure {
                if (it is LRRHttpException && it.code in 400..499) unavailable++ else failed++
            }
        }
        return context.getString(R.string.queue_result, queued, reused, unavailable, failed)
    }

    private suspend fun dispatch(context: Context, owner: Long, book: ShelfBook) {
        require(owner > 0 && book.profile == owner)
        val tank = isTankoubonId(book.book)
        val members = if (tank) tankMembers?.invoke(book) ?: fetch(book) else listOf(book.archive)
        val reusedEarlier = members.count { it.arcid in seen }
        val unique = members.filterNot { it.arcid in seen || it.arcid in blocked }.distinctBy { it.arcid }
        val accepted = hashSetOf<String>()
        val plan = TankFillDispatcher.planFor(unique, owner, manager, accepted)
        if (active() != owner) return
        if (tank) {
            val group = TankFillDispatcher.Plan(plan.toAdd, plan.toRestart, plan.alreadyLocal + reusedEarlier)
            TankFillDispatcher.dispatch(context, manager, group, book.book, book.archive.title, owner, members.map { it.arcid })
        } else if (plan.queued > 0) {
            DownloadRequests.enqueueBatch(context, manager, unique)
        }
        seen.addAll(accepted)
        unique.mapNotNullTo(blocked) { it.arcid.takeUnless(accepted::contains) }
        queued += plan.queued
        reused += plan.alreadyLocal
        unavailable += plan.blocked
    }

    private suspend fun fetch(row: ShelfBook): List<Archive> = withContext(io) {
        val source = ServerConnections.forProfile(row.profile)
        val full = LRRTankoubonApi.getTankoubonFull(source.client, source.baseUrl, row.book).result
        val metadata = full.fullData.associateBy { it.arcid }
        require(full.archives.isNotEmpty())
        full.archives.map { metadata.getValue(it).toArchive(row.profile, source.baseUrl) }
    }
}
