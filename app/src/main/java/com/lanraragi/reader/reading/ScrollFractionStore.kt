package com.lanraragi.reader.reading

import android.util.Log
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.diagnostics.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * A reading session's intra-page scroll fraction (vertical mode, 0.0 ~ 1.0 of
 * the page's height), kept on the session's history row: the archive's, or
 * the tank's TANK_ row. One rule for every provider.
 *
 * 0 is never saved:
 * - On a cold open the first index report (INVALID -> start page) fires
 *   before the async restore applies the stored value, with a fraction of 0.
 * - GalleryActivity.onPause saves even when nothing was rendered yet (opened
 *   and backed out at once, or the restore failed), again with 0.
 * Either would overwrite a saved mid-page position with the top. The cost is
 * small: "at the top of page N" cannot be told apart from a cold open, so a
 * reader who exits exactly there comes back at the last non-zero position.
 *
 * @param diagName the provider's DiagLog name ("lrr", "dir", "tank")
 * @param read the stored fraction of a history row, null when none
 * @param write stores a fraction on a history row
 * @param scope where saves run: the app's IO scope, because a save may come
 *   during teardown, after the provider's own scope is cancelled
 */
class ScrollFractionStore(
    private val diagName: String,
    private val read: suspend (id: String, profileId: Long) -> Float? = { id, profileId ->
        ServiceRegistry.dataModule.historyRepository.getHistoryScrollFraction(id, profileId)
    },
    private val write: suspend (id: String, profileId: Long, fraction: Float) -> Unit = { id, profileId, fraction ->
        ServiceRegistry.dataModule.historyRepository.setHistoryScrollFraction(id, profileId, fraction)
    },
    private val scope: () -> CoroutineScope = { ServiceRegistry.coroutineModule.ioScope },
) {

    /** The saved fraction of [id] on [profileId], clamped; 0 when none or unreadable. */
    suspend fun load(id: String, profileId: Long): Float =
        try {
            read(id, profileId) ?: 0f
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[PROGRESS] Failed to load scroll fraction: ${e.message}")
            0f
        }.coerceIn(0f, 1f)

    /** Saves [fraction] (clamped) for [id] on [profileId], unless it is 0. */
    fun save(id: String, profileId: Long, fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped == 0f) {
            DiagLog.i(DIAG_TAG, "$diagName fraction 0 not saved")
            return
        }
        DiagLog.i(DIAG_TAG, "$diagName fraction save $clamped")
        scope().launch {
            try {
                write(id, profileId, clamped)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save scroll fraction: ${e.message}")
            }
        }
    }

    private companion object {
        const val TAG = "ScrollFractionStore"
    }
}
