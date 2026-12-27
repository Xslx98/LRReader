package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.ServiceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import com.lanraragi.reader.archive.ArchiveSearchSource
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.Tankoubon
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.util.suspendRunCatching

internal class GapSearch(
    private val read: suspend (ServerConnection, String) -> Tankoubon,
    private val resolve: suspend (Long) -> ServerConnection = { ServerConnections.forProfile(it) },
    private val recovered: suspend (ServerConnection, Tankoubon, String) -> Unit = { conn, tank, id ->
        val service = TankMembershipService.default
        if (tank.archives.isEmpty()) service.seedTankCoverBestEffort(conn, tank.id)
        else service.placeBestEffort(conn, tank.id, listOf(id))
        service.syncAfterAddBestEffort(conn, tank.id, tank.name, listOf(id))
        service.afterMembershipWritten(conn, listOf(tank.id))
    },
    private val append: suspend (ServerConnection, Tankoubon, String) -> Unit = { conn, tank, id ->
        TankMembershipService.default.apply(conn, id, listOf(tank), emptySet(), setOf(tank.id))
    },
) {
    private suspend fun verify(source: ServerConnection) {
        require(source.profileId > 0 && resolve(source.profileId).baseUrl == source.baseUrl)
    }

    suspend fun search(source: ServerConnection, tank: String, gap: TankGaps.Gap, members: List<Archive>): List<Pair<Archive, String>> {
        verify(source)
        val search = ArchiveSearchSource(includeTanks = { false }, hideCompleted = { false })
        val query = ArchiveSearchSource.Query(filter = gap.series)
        val hits = mutableListOf<Archive>()
        var offset = 0
        do {
            val page = search.load(source, query, offset)
            hits += page.items.take(MAX_ROWS - offset)
            offset = page.nextOffset ?: break
        } while (offset < MAX_ROWS)
        verify(source)
        val latest = read(source, tank)
        check(latest.id == tank)
        val existing = latest.archives.toSet()
        return TankGaps.rank(gap, members, hits).filterNot { it.first.arcid in existing }.take(MAX_RESULTS)
    }

    fun confirm(
        source: ServerConnection, tank: String, items: List<Archive>,
        scope: CoroutineScope = ServiceRegistry.coroutineModule.ioScope,
    ) = scope.async { add(source, tank, items) }

    /** Re-fetch before each append, allowing the normal placement policy to observe live ordering. */
    suspend fun add(source: ServerConnection, tank: String, items: List<Archive>): List<Archive> {
        val failures = mutableListOf<Archive>()
        for (item in items) {
            val confirmed = suspendRunCatching {
                require(item.serverProfileId == source.profileId)
                verify(source)
                val latest = read(source, tank)
                require(latest.id == tank)
                if (item.arcid !in latest.archives) {
                    verify(source)
                    suspendRunCatching { append(source, latest, item.arcid) }.getOrElse {
                        verify(source)
                        check(item.arcid in read(source, tank).archives)
                        recovered(source, latest, item.arcid)
                    }
                }
            }
            if (confirmed.isFailure) failures += item
        }
        return failures
    }

    private companion object {
        const val MAX_ROWS = 1000
        const val MAX_RESULTS = 30
    }
}
