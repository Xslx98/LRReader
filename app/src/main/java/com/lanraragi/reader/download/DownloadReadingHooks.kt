package com.lanraragi.reader.download

import com.lanraragi.reader.client.api.data.LRRTocEntry

/**
 * What the download engine asks of the reader, without importing it (rule
 * D16): the reader's state is keyed and stored by `reading`, and downloads
 * only say what happened to an archive. The production implementation is
 * `reading.ReadingDownloadHooks`, installed by `module.DataModule`.
 *
 * Profile ids here are a download's source profile as stored on its row
 * (0 for a legacy row of the active profile); the reader resolves them.
 */
interface DownloadReadingHooks {

    /** A reader is on screen: downloads leave it most of the server (audit PERF-13). */
    val isForegroundReading: Boolean

    /** Keep [toc] as the archive's chapters, so the download still has them offline. */
    fun storeChapters(sourceProfileId: Long, arcid: String, toc: List<LRRTocEntry>)

    /** The downloads in [rows], given as `(sourceProfileId, arcid)`, were removed: drop their chapters. */
    fun forgetChapters(rows: Collection<Pair<Long, String>>)

    /** Step 1 of a progress reset: drop the locally saved page of [arcid]. */
    fun clearLocalProgress(arcid: String, sourceProfileId: Long)

    /**
     * The server step of a progress reset: run [put] (the page-1 PUT)
     * through the reader's progress outbox, so a page left pending from
     * before the reset cannot undo it.
     */
    suspend fun sendProgressReset(baseUrl: String, arcid: String, put: suspend () -> Unit)
}
