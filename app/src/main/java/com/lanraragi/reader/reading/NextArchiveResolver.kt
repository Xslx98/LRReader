package com.lanraragi.reader.reading

import com.lanraragi.reader.archive.LastReadSearch
import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.client.api.LRRSearchApi
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.client.api.data.LRRArchive
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.domain.Archive
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.OkHttpClient

/**
 * One fetched window of an online search: the RAW page (Tankoubon entries kept
 * in — indexes must line up with what the browse list showed), where it
 * starts in the result set, and the server's total count.
 */
private class Window(val start: Int, val entries: List<LRRArchive>, val recordsFiltered: Int) {
    val end: Int get() = start + entries.size

    fun indexOf(arcid: String): Int = entries.indexOfFirst { it.arcid == arcid }

    /** This window and [next] as one run of rows when [next] starts where this one ends; else this window. */
    fun joinedWith(next: Window): Window =
        if (end == next.start) Window(start, entries + next.entries, next.recordsFiltered) else this

    /** Index of the first reading target (non-tank entry) at or after [from], or -1. */
    fun firstTargetFrom(from: Int): Int =
        (from.coerceAtLeast(0) until entries.size).firstOrNull { !isTankoubonId(entries[it].arcid) } ?: -1
}

/** Where in [window] the candidates for "next" begin. */
private class Candidates(val window: Window, val from: Int)

/** The next reading target: its absolute [index] and the arcid of the row before it, when seen. */
private class Target(val entry: LRRArchive, val index: Int, val precedingArcid: String?)

/**
 * Resolves "the next archive after the current one" from the published
 * [ReadingContext]. Online contexts re-fetch a window of the original search
 * at the remembered index and re-locate the anchor by arcid (drift-tolerant,
 * works on every LANraragi version — no /api/search/ids dependency). The
 * re-fetch asks for the same rows the list showed (tank folding, hiding of
 * completed archives), or the remembered index would point elsewhere. Local
 * contexts walk their in-memory snapshot.
 */
class NextArchiveResolver(private val client: OkHttpClient) {

    sealed interface NextResult {
        /** [advanced] is the context re-anchored on [archive]; publish it via [ReadingContextStore.advance] on jump. */
        data class Next(val archive: Archive, val advanced: ReadingContext) : NextResult
        data object EndOfList : NextResult
        data object NoContext : NextResult
        data class Error(val cause: Exception) : NextResult
    }

    suspend fun resolve(currentArcid: String): NextResult {
        val ctx = ReadingContextStore.currentFor(currentArcid) ?: return NextResult.NoContext
        return when (ctx) {
            is ReadingContext.OnlineSearch -> resolveOnline(ctx)
            is ReadingContext.LocalList -> resolveLocal(ctx)
            is ReadingContext.Tankoubon -> resolveTank(ctx)
        }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private suspend fun resolveOnline(ctx: ReadingContext.OnlineSearch): NextResult {
        return try {
            val candidates = candidatesAfterAnchor(ctx) ?: return NextResult.EndOfList
            val window = candidates.window

            // "Next" = the first NON-TANK entry among the candidates. Tanks ride
            // the raw window for index arithmetic but are never a reading target.
            val at = window.firstTargetFrom(candidates.from)
            val target = if (at >= 0) {
                Target(window.entries[at], window.start + at, window.entries.getOrNull(at - 1)?.arcid)
            } else {
                // No non-tank successor rode this window: walk forward.
                scanForward(ctx, window) ?: return NextResult.EndOfList
            }

            // The anchor took for vanished is still listed, further down than
            // both windows reached: look again from where it is.
            if (target.entry.arcid == ctx.anchorArcid) return resolveOnline(ctx.copy(anchorIndex = target.index))

            val archive = target.entry.toArchive(ctx.sourceProfileId, ctx.sourceBaseUrl)
            NextResult.Next(
                archive,
                ctx.copy(
                    anchorArcid = archive.arcid,
                    anchorIndex = target.index,
                    precedingArcid = target.precedingArcid,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NextResult.Error(e)
        }
    }

    /**
     * Finds the rows that follow the anchor, or null when the list ends there.
     *
     * Window 1 is fetched at the remembered absolute index: with no drift the
     * anchor is its first entry and the successor rides the same response. An
     * anchor that moved backwards is looked for one window back.
     *
     * An anchor that is in neither window has left the result set. That is
     * the usual case in a list that hides completed archives: reading the
     * anchor to its end takes it out, and its successor moves into its slot.
     */
    private suspend fun candidatesAfterAnchor(ctx: ReadingContext.OnlineSearch): Candidates? {
        val atIndex = searchWindow(ctx, ctx.anchorIndex)
        val pos = atIndex.indexOf(ctx.anchorArcid)
        if (pos >= 0) return Candidates(atIndex, pos + 1)

        val back = if (ctx.anchorIndex > 0) {
            searchWindow(ctx, (ctx.anchorIndex - atIndex.entries.size.coerceAtLeast(1)).coerceAtLeast(0))
        } else {
            null
        }
        val backPos = back?.indexOf(ctx.anchorArcid) ?: -1
        if (back != null && backPos >= 0) return Candidates(back, backPos + 1)

        return back?.let { slotOfVanishedAnchor(ctx, atIndex, it) }
            // By the remembered index alone: the window at it starts with the
            // slot. A window without a reading target ends the list.
            ?: Candidates(atIndex, 0).takeIf { atIndex.firstTargetFrom(0) >= 0 }
    }

    /**
     * The slot a vanished anchor left, told by the row that was before it: the
     * remembered index alone can be one too high. The reader asks for "next"
     * on the last page, while the progress that completes the archive is on
     * its way to the server; when the answer comes first, the archive is
     * still counted in the index of its successor and drops out afterwards.
     *
     * Null when the row before is not known: the remembered index decides.
     */
    private fun slotOfVanishedAnchor(ctx: ReadingContext.OnlineSearch, atIndex: Window, back: Window): Candidates? {
        // Only a list that hides completed archives loses its anchor this way.
        val preceding = ctx.precedingArcid?.takeIf { ctx.hideCompleted } ?: return null
        val aroundIndex = back.joinedWith(atIndex)
        val inAtIndex = atIndex.indexOf(preceding)
        val inAroundIndex = aroundIndex.indexOf(preceding)
        return when {
            // Found from the index on (rows were added before it). Its own case
            // only for windows that do not meet, where the joined run lacks these rows.
            inAtIndex >= 0 -> Candidates(atIndex, inAtIndex + 1)
            inAroundIndex >= 0 -> Candidates(aroundIndex, inAroundIndex + 1)
            // The row before left the hidden list too: the slot moved up by one.
            else -> Candidates(aroundIndex, ctx.anchorIndex - 1 - aroundIndex.start)
        }
    }

    /** Walk forward from the end of [after], window by window, for the first non-tank entry (≤[MAX_FORWARD_WINDOWS] windows). */
    private suspend fun scanForward(ctx: ReadingContext.OnlineSearch, after: Window): Target? {
        var previous = after
        repeat(MAX_FORWARD_WINDOWS) {
            if (previous.end >= after.recordsFiltered) return null
            val w = searchWindow(ctx, previous.end)
            if (w.entries.isEmpty()) return null
            val rel = w.firstTargetFrom(0)
            if (rel >= 0) {
                val before = if (rel > 0) w.entries[rel - 1].arcid else previous.entries.lastOrNull()?.arcid
                return Target(w.entries[rel], w.start + rel, before)
            }
            previous = w
        }
        return null
    }

    private suspend fun searchWindow(ctx: ReadingContext.OnlineSearch, start: Int): Window {
        val result = LastReadSearch.search(ctx.sourceBaseUrl, ctx.filter, ctx.sortby) { filter ->
            LRRSearchApi.searchArchives(
                client = client,
                baseUrl = ctx.sourceBaseUrl,
                filter = filter,
                category = ctx.category,
                start = start,
                sortby = ctx.sortby,
                order = ctx.order,
                newonly = ctx.newonly,
                untaggedonly = ctx.untaggedonly,
                groupbyTanks = ctx.groupbyTanks,
                hideCompleted = ctx.hideCompleted,
            )
        }
        return Window(start, result.data, result.recordsFiltered) // RAW: tanks stay in for indexing
    }

    private fun resolveLocal(ctx: ReadingContext.LocalList): NextResult {
        val idx = ctx.forwardArchives.indexOfFirst { it.arcid == ctx.anchorArcid }
        if (idx < 0) return NextResult.NoContext
        val next = ctx.forwardArchives.getOrNull(idx + 1) ?: return NextResult.EndOfList
        return NextResult.Next(
            next,
            ctx.copy(anchorArcid = next.arcid, forwardArchives = ctx.forwardArchives.drop(idx + 1)),
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun resolveTank(ctx: ReadingContext.Tankoubon): NextResult {
        // Server-first: the published snapshot can go stale (a member removed
        // after its post-mutation reload failed, or the tank edited from the
        // web UI) and a stale snapshot offers a REMOVED member as "next"
        // (2026-07-05 on-device smoke). Offline falls back to the snapshot.
        val effective = refreshTankMembership(ctx) ?: ctx
        val idx = effective.orderedMemberIds.indexOf(ctx.anchorArcid)
        if (idx < 0) return NextResult.NoContext
        val nextId = effective.orderedMemberIds.getOrNull(idx + 1) ?: return NextResult.EndOfList
        return try {
            val lrr = LRRArchiveApi.getArchiveMetadata(client, ctx.sourceBaseUrl, nextId)
            // multi-profile red line: explicit source context on the mapper
            val archive = lrr.toArchive(ctx.sourceProfileId, ctx.sourceBaseUrl)
            NextResult.Next(archive, effective.copy(anchorArcid = archive.arcid))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NextResult.Error(e)
        }
    }

    /**
     * Re-reads the tank's membership (order + pagecounts) from its source
     * server so the advanced context also carries fresh page offsets for the
     * global progress sync. Null when the server can't confirm (offline,
     * 404, desynced response) — the caller keeps the snapshot.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun refreshTankMembership(
        ctx: ReadingContext.Tankoubon,
    ): ReadingContext.Tankoubon? = try {
        val full = LRRTankoubonApi.getTankoubonFull(client, ctx.sourceBaseUrl, ctx.tankId).result
        val byId = full.fullData.associateBy { it.arcid }
        val ids = full.archives.filter { byId.containsKey(it) }
        if (ids.isEmpty()) {
            null
        } else {
            ctx.copy(
                orderedMemberIds = ids,
                pageOffsets = TankPageMath.pageOffsets(ids.map { byId.getValue(it).pagecount }),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        /** Upper bound on follow-up window fetches when scanning past a run of tanks. */
        const val MAX_FORWARD_WINDOWS = 3
    }
}
