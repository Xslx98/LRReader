package com.lanraragi.reader.reading

import android.util.Log
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.SavedScroll
import com.lanraragi.reader.diagnostics.DiagLog
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A reading session's intra-page scroll fraction (vertical mode, 0.0 ~ 1.0 of
 * the page's height), kept on the session's history row: the archive's, or
 * the tank's TANK_ row, with the page it was measured on: a fraction is
 * restored only on that page ([SavedScroll.fractionOn]). One rule for every
 * provider.
 *
 * 0 is never saved:
 * - On a cold open the first index report (INVALID -> start page) fires
 *   before the async restore applies the stored value, with a fraction of 0.
 * - GalleryActivity.onPause saves even when nothing was rendered yet (opened
 *   and backed out at once, or the restore failed), again with 0.
 * Either would overwrite a saved mid-page position with the top. The cost is
 * small: a reader who exits exactly at the top of page N keeps the last
 * non-zero position, which is restored only when it was on page N too.
 *
 * @param diagName the provider's DiagLog name ("lrr", "dir", "tank")
 * @param read the stored position of a history row, null when no row
 * @param write stores a page and its fraction on a history row
 * @param scope where saves run: the app's IO scope, because a save may come
 *   during teardown, after the provider's own scope is cancelled
 * @param writeContext starts this session's writes one at a time, in the
 *   order they were asked for: a page turn's save (render thread) and the
 *   exit's (main thread) can come milliseconds apart, and the older must not
 *   land last. Each write then holds [writeLock] (fair, so first come first
 *   served) until it is done: the Room write suspends onto Room's own
 *   executor, which frees this dispatcher for the next write to start.
 */
class ScrollFractionStore(
    private val diagName: String,
    private val read: suspend (id: String, profileId: Long) -> SavedScroll? = { id, profileId ->
        ServiceRegistry.dataModule.historyRepository.getHistoryScroll(id, profileId)
    },
    private val write: suspend (id: String, profileId: Long, page: Int, fraction: Float) -> Unit =
        { id, profileId, page, fraction ->
            ServiceRegistry.dataModule.historyRepository.setHistoryScroll(id, profileId, page, fraction)
        },
    private val scope: () -> CoroutineScope = { ServiceRegistry.coroutineModule.ioScope },
    private val writeContext: CoroutineContext = Dispatchers.IO.limitedParallelism(1),
) {

    private val writeLock = Mutex()

    /** The saved position of [id] on [profileId], fraction clamped; [NOTHING] when none or unreadable. */
    suspend fun load(id: String, profileId: Long): SavedScroll {
        val saved = try {
            read(id, profileId) ?: NOTHING
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[PROGRESS] Failed to load scroll fraction: ${e.message}")
            NOTHING
        }
        return saved.copy(fraction = saved.fraction?.coerceIn(0f, 1f))
    }

    /** Saves [fraction] (clamped) of [page] for [id] on [profileId], unless it is 0 or [page] is none. */
    fun save(id: String, profileId: Long, page: Int, fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped == 0f || page < 0) {
            DiagLog.i(DIAG_TAG, "$diagName fraction not saved: page=$page fraction=$clamped")
            return
        }
        DiagLog.i(DIAG_TAG, "$diagName fraction save page=$page $clamped")
        scope().launch(writeContext) {
            try {
                writeLock.withLock { write(id, profileId, page, clamped) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save scroll fraction: ${e.message}")
            }
        }
    }

    companion object {
        /** No saved position: restores the page top. */
        val NOTHING = SavedScroll(page = null, fraction = null)
        private const val TAG = "ScrollFractionStore"
    }
}
