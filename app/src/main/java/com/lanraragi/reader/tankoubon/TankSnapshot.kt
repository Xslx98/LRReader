package com.lanraragi.reader.tankoubon

import android.util.Log
import com.lanraragi.reader.client.api.LRRTankoubonApi
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient

/**
 * A tank's id, name and member ids read BEFORE a membership removal:
 * static-category promotion's rule 3 (spec 2026-09-22 §6) needs the
 * members as they were. Members are the `archives` ids the server also
 * returned `full_data` for, in `archives` order.
 */
class TankSnapshot(val tankId: String, val tankName: String, val memberIds: Set<String>) {

    companion object {
        private const val TAG = "TankSnapshot"

        /** Reads the tank through `/full`, or null when the fetch fails. */
        suspend fun fetch(client: OkHttpClient, baseUrl: String, tankId: String): TankSnapshot? = try {
            of(LRRTankoubonApi.getTankoubonFull(client, baseUrl, tankId).result)
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
            Log.w(TAG, "tank snapshot failed")
            null
        }

        fun of(full: LRRTankoubonApi.TankoubonFull): TankSnapshot {
            val known = full.fullData.mapTo(HashSet()) { it.arcid }
            return TankSnapshot(full.id, full.name, full.archives.filterTo(LinkedHashSet()) { it in known })
        }
    }
}
