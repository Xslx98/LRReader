package com.lanraragi.reader.reading

import android.content.Context
import android.util.Log
import com.lanraragi.reader.BuildConfig
import com.lanraragi.reader.GetText
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.diagnostics.DiagLog
import com.lanraragi.reader.server.probeSourceHealthy
import com.lanraragi.reader.server.resolveSourceBaseUrl
import com.lanraragi.reader.util.suspendRunCatching
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Composite reader provider: one session spans EVERY member of a
 * tankoubon as a single continuous page space (spec
 * 2026-08-05-tank-seamless-reading). Global 0-indexed pages map through
 * [TankPageMap] to (member, local page) and are served by per-member
 * [TankMemberSource]s — locally-downloaded members from disk, the rest
 * streamed — resolved lazily via [TankMemberRouting].
 *
 * Progress is TANK-ONLY bookkeeping: the local save keys the tank id in
 * the shared reading_progress store and the server sync PUTs the tank's
 * global progress (per-member archive progress is deliberately never
 * written — members are hidden from grouped listings anyway).
 *
 * Size is published from metadata pagecounts immediately (fast open);
 * when a member's real file list disagrees, [TankPageMap.correct] remaps
 * in place and the GL layer is re-notified.
 */
class TankGalleryProvider(
    context: Context,
    private val seed: TankSessionSeed,
) : GalleryProvider2() {

    private val appContext = context.applicationContext

    private val pageMap = TankPageMap(seed.members.map { it.pagecount })

    /**
     * Live member slots, index-aligned with [pageMap]'s members. Slots are
     * only ever REMOVED (confirmed server-side deletion), never reordered.
     * Guarded by [slotsLock] together with the map mutation itself.
     */
    private val slots: MutableList<MemberSlot> =
        seed.members.mapTo(ArrayList(seed.members.size)) { MemberSlot(it) }
    private val slotsLock = Any()

    private class MemberSlot(val seed: TankMemberSeed) {
        @Volatile
        var source: TankMemberSource? = null
        val sourceMutex = Mutex()

        /** True once the source's real file list corrected the page map. */
        @Volatile
        var counted = false
    }

    @Volatile
    private var providerScope: CoroutineScope? = null

    private val serverUrlDeferred = CompletableDeferred<String?>()

    // In-flight page jobs (per-job tokens) and rebinds that arrived while a
    // job was running; see PageJobs (audit 2026-10-06 N6). Member sources
    // keep their own downloads' mutexes and calls.
    private val jobs = PageJobs()

    /** Global cap on concurrent prefetch downloads (mirrors LRRGalleryProvider). */
    private val prefetchSemaphore = Semaphore(PREFETCH_PARALLELISM)

    // Header-only size reads of member pages on disk, for two-page pairing.
    // Replaced on every remap: its "read once" memory and its records are
    // keyed by global indices, which then mean other pages.
    @Volatile
    private var aspectProbe = newAspectProbe()
    private val openPageOnDisk: (Int) -> InputStream? = { global0 ->
        pageMap.locate(global0)?.let { (member, local) -> slotAt(member)?.source?.openPageOnDisk(local) }
    }
    private val probeActive: () -> Boolean = { !isStopped }

    init {
        // Global 0-indexed start page: see [TankProgress] (unsynced local page, else the newer of
        // the seed's server snapshot and this device's last read page).
        val start0 = TankProgress.start0(appContext, seed.profileId, seed.tankId, seed.server)
        updateRestore { it.copy(startPage = start0) }
    }

    private val scrollFractions = ScrollFractionStore(diagName)

    override val diagName: String get() = "tank"

    override val progressTarget: ProgressTarget get() = ProgressTarget.Tank(appContext, seed.profileId, seed.tankId)

    override suspend fun progressServerUrl(): String? = serverUrlDeferred.await()

    private val chapterStore = ChapterStore.of(appContext)
    private val chapterProfileId = LocalReadingProgress.sourceProfile(seed.profileId)

    // Page turns are kept with each member archive, so a page shows the same
    // read alone or in any tank (plan-straighten-sideways-spreads-2026-12 §8).
    private val orientationStore = PageOrientationStore.of(appContext)

    override fun orientationHomeOf(index: Int): PageHome? =
        locateMember(index)?.let { (arcid, page0) -> PageHome(chapterProfileId, arcid, page0) }

    // Under the current map: after the start and after every remap.
    private fun restoreMemberOrientations() {
        for (arcid in memberArcids()) {
            restorePageOrientations(orientationStore, chapterProfileId, arcid) { globalPageOf(arcid, it) }
        }
    }

    private val tankChapters = TankChapters(
        snapshot = { tocs ->
            synchronized(slotsLock) { ChapterIndex.forTank(slots.map { it.seed }, pageMap, tocs) }
        },
        stored = {
            synchronized(slotsLock) { slots.map { it.seed.arcid } }
                .associateWith { chapterStore.read(chapterProfileId, it) }
        },
        fetch = {
            val url = serverUrlDeferred.await() ?: throw IOException("No server for tank ${seed.tankId}")
            val tocs = LRRTankoubonApi.getTankoubonFull(ServiceRegistry.networkModule.longReadClient, url, seed.tankId)
                .result.fullData.associate { it.arcid to it.toc }
            tocs.forEach { (arcid, toc) -> chapterStore.update(chapterProfileId, arcid, toc) }
            tocs
        },
        publish = ::publishChapters,
    )

    // ==================== Lifecycle ====================

    override fun requestChapters() {
        providerScope?.let(tankChapters::request)
    }

    override fun start() {
        super.start()
        keepPageOrientations(orientationStore)
        // A page saved while offline is pushed by TankProgressOutbox (it first
        // checks the server did not move on); the page this session shows is
        // reported by onPageRead as soon as it is on screen.

        if (seed.tankId.isEmpty() || seed.members.isEmpty()) {
            markFailed(GetText.getString(R.string.error_empty))
            notifyDataChanged()
            return
        }

        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + ServiceRegistry.coroutineModule.exceptionHandler
        )
        providerScope = scope
        tankChapters.refresh()

        // Resolve the tank's source-profile base URL once, app-scoped so a
        // quick stop() can't strand the progress syncer awaiting it.
        ServiceRegistry.coroutineModule.ioScope.launch {
            if (!serverUrlDeferred.isCompleted) {
                val url = try {
                    resolveSourceBaseUrl(
                        seed.profileId, ServiceRegistry.dataModule.profileLookupCache
                    )
                } catch (e: Exception) {
                    if (BuildConfig.DEBUG) {
                        Log.w(TAG, "source profile resolve failed for tank=${seed.tankId}: ${e.message}")
                    }
                    null
                }
                serverUrlDeferred.complete(url)
            }
        }

        // Metadata offsets make the size known RIGHT NOW — publish it so the
        // reader lays out instantly; the entry member's real file list warms
        // in the background and corrects the map if needed.
        markReady(pageMap.total)
        restoreMemberOrientations()
        notifyDataChanged()
        scope.launch {
            if (pageMap.total <= 0) {
                // Unknown metadata pagecounts: seeds built from download
                // rows carry a LOSSY archive_json whose pagecount is 0
                // (EntityMapper's DownloadInfo.toArchive contract). Count
                // every member's real page list up front — local dirs
                // resolve instantly, each correction remaps and re-notifies,
                // and the reader grows out of its empty state.
                // Walk a snapshot: counting can drop a deleted member, which
                // shifts every later slot down one — an index walk skipped
                // the member right after each dropped one.
                val snapshot = synchronized(slotsLock) { slots.toList() }
                for (slot in snapshot) {
                    if (isStopped) break
                    val index = indexOfSlot(slot)
                    if (index < 0) continue
                    suspendRunCatching { countedSourceFor(index) }
                }
            } else {
                val entry = restore.entryPage.coerceIn(0, pageMap.total - 1)
                pageMap.locate(entry)?.let { (member, _) ->
                    suspendRunCatching { countedSourceFor(member) }
                }
            }
            // After the count: a correction remaps and re-notifies, and that
            // onDataChanged would reset a fraction already pending.
            restoreScrollFraction()
        }
    }

    /**
     * Puts the start page back at the scroll fraction saved on it (vertical
     * mode; pager modes ignore it). The reader is built on the start page
     * already, so only the fraction is left to apply.
     */
    private suspend fun restoreScrollFraction() {
        val saved = scrollFractions.load(seed.tankId, seed.profileId)
        val fraction = saved.fractionOn(restore.baseline)
        if (restore.fractionTarget(fraction) == null) {
            DiagLog.i(DIAG_TAG, "tank no fraction: saved=$saved start=${restore.baseline}")
            return
        }
        val gv = awaitGalleryView() ?: return
        // Strictly after the start's (and any remap's) onDataChanged, which
        // would reset the fraction pending in the layout.
        awaitGlIdleBarrier()
        withContext(Dispatchers.Main) {
            // Checked again: the user may have moved to another page meanwhile.
            val target = restore.fractionTarget(fraction)
            if (isStopped || target == null || target >= size()) return@withContext
            DiagLog.i(DIAG_TAG, "tank jump page=$target fraction=$fraction")
            gv.setCurrentPageScrollFraction(target, fraction)
        }
    }

    override fun stop() {
        super.stop()
        jobs.clear()
        providerScope?.cancel()
        providerScope = null
        synchronized(slotsLock) { slots.forEach { it.source?.cancelAll() } }
        ServiceRegistry.coroutineModule.ioScope.launch {
            ReaderPageCache.cleanupOldCaches(appContext)
        }
    }

    /** Each member starts its own spreads: its cover stands alone and no pair spans two members. */
    override fun isPairBreak(index: Int): Boolean = pageMap.isMemberStart(index)

    // ==================== Progress (tank-only) ====================

    override fun writeLocalProgress(page: Int) {
        // Under the tank's source profile, where TankProgress.current1 reads it.
        saveReadingProgress(appContext, seed.tankId, page, chapterProfileId)
    }

    /** On the tank's history row (the TANK_ row [ReadingHistoryRecorder] writes). */
    override fun putScrollFraction(page: Int, fraction: Float) =
        scrollFractions.save(seed.tankId, seed.profileId, page, fraction)

    // ==================== Requests ====================

    override fun onRequest(index: Int) {
        if (isStopped) return
        if (pageMap.locate(index) == null) {
            notifyPageFailed(index, GetText.getString(R.string.error_out_of_range))
            return
        }
        // Already in flight: the tracker records the rebind so a cancelled
        // job re-requests the page instead of leaving it spinning.
        val token = jobs.begin(index) ?: return
        notifyPageWait(index)
        val scope = providerScope
        if (scope == null) {
            jobs.abandon(index, token)
            return
        }
        // A failure published under an older page map belongs to the page
        // that index meant then: the rebind after the remap must ask again.
        val generation = pageGeneration
        scope.launch {
            var cancelled = false
            try {
                serveGlobalPage(index)
            } catch (ignored: TankPageCancelledException) {
                cancelled = true
            } catch (ignored: MemberDeletedException) {
                // The remap's notifyDataChanged re-drives layout; whatever
                // page now occupies this slot is re-requested by the view.
                cancelled = true
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Failed to serve tank page $index: ${e.message}")
                notifyPageFailed(index, friendlyPageError(e))
            } finally {
                if (jobs.finish(index, token, cancelled || pageGeneration != generation, isStopped)) {
                    onRequest(index)
                }
            }
        }
    }

    override fun onForceRequest(index: Int) {
        jobs.forget(index)
        onRequest(index)
    }

    override fun onCancelRequest(index: Int) {
        val (member, local) = pageMap.locate(index) ?: return
        slotAt(member)?.source?.cancelPage(local)
    }

    /**
     * Resolve member + source, correct the map from the real file list on
     * first touch, then fetch + decode + publish. Runs on the provider IO
     * scope; every notify goes out at the GLOBAL index.
     */
    private suspend fun serveGlobalPage(global0: Int) {
        var located = pageMap.locate(global0)
            ?: run {
                notifyPageFailed(global0, GetText.getString(R.string.error_out_of_range))
                return
            }
        var source = countedSourceFor(located.first)
        // A remap from here on makes global0 another page: the decode is then dropped.
        val generation = pageGeneration
        // The correction may have shifted this global page onto a different
        // member (or out of range). Re-locate once against the fresh map.
        pageMap.locate(global0)?.let { fresh ->
            if (fresh != located) {
                located = fresh
                source = countedSourceFor(located.first)
            }
        } ?: run {
            notifyPageFailed(global0, GetText.getString(R.string.error_out_of_range))
            return
        }

        if (!publishGlobalPage(global0, source, located.second, generation)) {
            notifyPageFailed(global0, GetText.getString(R.string.error_decoding_failed))
        }
    }

    /**
     * Decodes member page [local0] of [source] and publishes it as [global0];
     * false when the source has no image for it.
     */
    private suspend fun publishGlobalPage(
        global0: Int,
        source: TankMemberSource,
        local0: Int,
        generation: Int,
        retried: Boolean = false,
    ): Boolean {
        val image = source.obtainImage(local0, { pct -> notifyPagePercent(global0, pct) }, sidewaysPredicate(global0), sampling)
        if (isStopped) {
            image?.recycle()
            return true
        }
        if (image == null) return false
        if (!notifyPageSucceed(global0, image, generation)) {
            val undersampled = !retried && isRefusedAsUnderSampled(global0, image, generation)
            image.recycle()
            // Found to be shown turned while it decoded: decode it again, once (plan-straighten §6).
            if (undersampled) return publishGlobalPage(global0, source, local0, generation, retried = true)
            // The map moved, or the page fit changed, while decoding: the
            // rebind that follows either asks again.
            throw TankPageCancelledException(IOException("remapped"))
        }
        prefetchAround(global0)
        return true
    }

    /**
     * Warm the neighbourhood of [global0] in BOTH directions across member
     * boundaries: resolving a neighbour's counted source is exactly the
     * boundary file-list prefetch (spec decision 5), and page-byte warms
     * ride the same walk. Downloads are bounded by [prefetchSemaphore];
     * every step is best-effort. Pages on disk get their header read for
     * two-page pairing, like the standalone reader's ([PageAspectProbe]).
     */
    private fun prefetchAround(global0: Int) {
        val scope = providerScope ?: return
        val forward = pagesAhead(PREFETCH_FORWARD)
        val probe = aspectProbe
        scope.launch {
            val targets =
                (global0 + 1..global0 + forward) + (global0 - PREFETCH_BACKWARD until global0)
            for (target in targets) {
                if (isStopped) break
                val (member, local) = pageMap.locate(target) ?: continue
                if (hasCache(target)) continue
                launch {
                    prefetchSemaphore.withPermit {
                        if (isStopped) return@withPermit
                        try {
                            countedSourceFor(member).prefetchPage(local)
                            probe.probe(target, openPageOnDisk)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            if (BuildConfig.DEBUG) {
                                Log.d(TAG, "prefetch failed for global=$target: ${e.message}")
                            }
                        }
                    }
                }
            }
            // After the downloads are launched, so header reads never delay them.
            probe.probeAround(global0, pageMap.total, openPageOnDisk, probeActive, forward)
        }
    }

    /** A probe whose header sizes count only while the map stays as it is now. */
    private fun newAspectProbe(): PageAspectProbe {
        val generation = pageGeneration
        return PageAspectProbe(::hasPageAspect) { index, width, height ->
            recordPageBounds(index, width, height, generation)
        }
    }

    /**
     * The member's source, resolved (routing) and COUNTED (real file list
     * loaded + page map corrected) exactly once. On a count correction the
     * GL layer is re-notified and stale cached entries are dropped.
     */
    private suspend fun countedSourceFor(memberIndex: Int): TankMemberSource {
        val slot = slotAt(memberIndex)
            ?: throw IOException("member $memberIndex vanished")
        slot.source?.let { existing ->
            if (slot.counted) return existing
        }
        slot.sourceMutex.withLock {
            val source = slot.source ?: run {
                val url = serverUrlDeferred.await()
                    ?: throw IOException("No server for tank ${seed.tankId}")
                TankMemberRouting.resolve(
                    appContext, slot.seed, seed.profileId, url,
                    pageClient = ServiceRegistry.networkModule.pageStreamClient,
                    listClient = ServiceRegistry.networkModule.longReadClient,
                ).also { slot.source = it }
            }
            if (!slot.counted) {
                val realCount = try {
                    source.ensurePageCount()
                } catch (e: LRRHttpException) {
                    if (isConfirmedDeleted(e)) {
                        dropMember(slot)
                        throw MemberDeletedException(slot.seed.arcid)
                    }
                    throw e
                }
                // Look the slot up and correct the map under ONE lock hold:
                // a concurrent dropMember between the two would shift
                // indices and correct the wrong member's page count.
                var oldTotal = 0
                var changed = false
                synchronized(slotsLock) {
                    val index = slots.indexOf(slot)
                    if (index >= 0) {
                        oldTotal = pageMap.total
                        changed = pageMap.correct(index, realCount)
                        // Under the lock: two remaps publish their counts in the order they changed the map.
                        if (changed) markReady(pageMap.total)
                    }
                    slot.counted = true
                }
                if (changed) onMapRemapped(oldTotal)
            }
            return source
        }
    }

    /**
     * A member fetch answering 400/404 is only "deleted" when the server
     * itself is demonstrably alive — a reverse proxy fronting a dead
     * backend answers 400/502 too (same disambiguation as the detail
     * page's [probeSourceHealthy] flow). Unconfirmed → treated as a plain
     * failure (inline error page + retry), never a silent skip.
     */
    private suspend fun isConfirmedDeleted(e: LRRHttpException): Boolean {
        if (e.code != HTTP_BAD_REQUEST && e.code != HTTP_NOT_FOUND) return false
        val url = serverUrlDeferred.await() ?: return false
        return probeSourceHealthy(ServiceRegistry.networkModule.okHttpClient, url)
    }

    /**
     * Remove a confirmed-deleted member: its pages leave the global space,
     * later members shift down, the GL layer relays out. Requests in
     * flight against old indices resolve against the fresh map (their
     * serve loop re-locates) or fall out of range harmlessly.
     */
    private fun dropMember(slot: MemberSlot) {
        val oldTotal: Int
        synchronized(slotsLock) {
            val index = slots.indexOf(slot)
            if (index < 0) return
            oldTotal = pageMap.total
            pageMap.removeMember(index)
            slots.removeAt(index)
            markReady(pageMap.total)
        }
        slot.source?.cancelAll()
        if (BuildConfig.DEBUG) {
            Log.w(TAG, "member ${slot.seed.arcid} confirmed deleted; remapped tank ${seed.tankId}")
        }
        onMapRemapped(oldTotal)
    }

    /** Quiet-skip marker: the requested page's member vanished; the remap re-drives layout. */
    private class MemberDeletedException(arcid: String) :
        IOException("tank member deleted: $arcid")

    /**
     * After any page-map remap: drop every cached image at or beyond the
     * FIRST index whose mapping may have shifted (conservatively: all of
     * them — remaps are rare, correctness beats cache warmth) and
     * re-notify the GL layer so layout picks up the new size (published
     * by the remap itself, under [slotsLock]).
     */
    private fun onMapRemapped(oldTotal: Int) {
        // Learnt page sizes are keyed by the old global indices too. Forget
        // them first: that also turns away decodes located under the old map
        // (notifyPageSucceed), so the cache emptied below stays empty of them.
        forgetPageAspects()
        aspectProbe = newAspectProbe()
        val ceiling = maxOf(oldTotal, pageMap.total)
        for (i in 0 until ceiling) {
            removeCache(i)
        }
        // The pages' turns, at their new indices, before the reader re-plans.
        restoreMemberOrientations()
        notifyDataChanged()
        tankChapters.refresh()
    }

    private fun slotAt(memberIndex: Int): MemberSlot? =
        synchronized(slotsLock) { slots.getOrNull(memberIndex) }

    private fun indexOfSlot(slot: MemberSlot): Int =
        synchronized(slotsLock) { slots.indexOf(slot) }

    private fun friendlyPageError(e: Exception): String = when (e) {
        is IOException -> GetText.getString(R.string.lrr_error_load_pages_failed)
        is PageDecodeException -> e.failure.message(appContext)
        else -> GetText.getString(R.string.error_decoding_failed)
    }

    // ==================== Member mapping queries ====================
    // Read-only views over the LIVE map for per-member consumers (stamps
    // routing, bookkeeping). Results reflect corrections/removals at call
    // time — callers must treat them as snapshots.

    /** (arcid, member-local page0) of a global page, or null out of range. */
    fun locateMember(global0: Int): Pair<String, Int>? {
        // One lock hold: a remap between the two lookups would pair a page
        // of the old map with a member of the new one.
        synchronized(slotsLock) {
            val (member, local) = pageMap.locate(global0) ?: return null
            val arcid = slots.getOrNull(member)?.seed?.arcid ?: return null
            return arcid to local
        }
    }

    /** Global 0-indexed page of ([arcid], local [page0]), or null when unmapped. */
    fun globalPageOf(arcid: String, page0: Int): Int? {
        synchronized(slotsLock) {
            val index = slots.indexOfFirst { it.seed.arcid == arcid }
            if (index < 0) return null
            if (page0 < 0 || page0 >= pageMap.pageCountOf(index)) return null
            return pageMap.globalOf(index, page0)
        }
    }

    /** Current member arcids in tank order. */
    fun memberArcids(): List<String> =
        synchronized(slotsLock) { slots.map { it.seed.arcid } }

    // ==================== Save/share ====================

    override fun getImageFilename(index: Int): String {
        val located = pageMap.locate(index)
        val tankPrefix = seed.tankId.takeLast(TANK_ID_SUFFIX_LEN)
        return if (located != null) {
            val arcid = slotAt(located.first)?.seed?.arcid.orEmpty()
            String.format(
                Locale.US, "tank-%s-%s-%04d",
                tankPrefix, arcid.take(ARCID_PREFIX_LEN), located.second + 1
            )
        } else {
            String.format(Locale.US, "tank-%s-%04d", tankPrefix, index + 1)
        }
    }

    override fun save(index: Int, file: StorageFile): Boolean {
        val (member, local) = pageMap.locate(index) ?: return false
        return slotAt(member)?.source?.savePage(local, file) ?: false
    }

    override fun save(index: Int, dir: StorageFile, filename: String): StorageFile? {
        val dst = dir.createFile(filename) ?: return null
        return if (save(index, dst)) dst else null
    }

    companion object {
        private const val TAG = "TankGalleryProvider"
        private const val TANK_ID_SUFFIX_LEN = 6
        private const val ARCID_PREFIX_LEN = 8

        /**
         * Forward warm distance (pages), doubled while spreads show. Matches
         * LRRGalleryProvider's PRELOAD_COUNT; near a member's tail it
         * necessarily reaches into the next member, which is what makes the
         * crossing seamless.
         */
        private const val PREFETCH_FORWARD = 5

        /** Backward warm distance so a back-swipe across a boundary is instant. */
        private const val PREFETCH_BACKWARD = 2

        private const val PREFETCH_PARALLELISM = 2

        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_NOT_FOUND = 404
    }
}
