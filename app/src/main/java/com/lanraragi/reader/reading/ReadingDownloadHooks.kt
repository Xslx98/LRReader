package com.lanraragi.reader.reading

import android.content.Context
import com.lanraragi.reader.client.api.data.LRRTocEntry
import com.lanraragi.reader.download.DownloadReadingHooks

/** The reader's side of [DownloadReadingHooks], installed by `module.DataModule`. */
class ReadingDownloadHooks(context: Context) : DownloadReadingHooks {

    private val context = context.applicationContext

    override val isForegroundReading: Boolean get() = ForegroundReading.isActive

    override fun storeChapters(sourceProfileId: Long, arcid: String, toc: List<LRRTocEntry>) {
        ChapterStore.of(context).update(LocalReadingProgress.sourceProfile(sourceProfileId), arcid, toc)
    }

    override fun forgetChapters(rows: Collection<Pair<Long, String>>) {
        ChapterStore.of(context).remove(
            rows.map { (sourceProfileId, arcid) -> LocalReadingProgress.sourceProfile(sourceProfileId) to arcid }
        )
    }

    /**
     * The local save is keyed per profile, so clear the one of the download's
     * source [sourceProfileId] (audit 2026-10-06 C37). The active profile's
     * entry goes too: builds before the 2026-10-06b fix saved a download of
     * another server under the active profile, and the reader falls back to
     * that entry while the source key is empty ([LocalReadingProgress.load]),
     * so leaving it would bring the old page back.
     */
    override fun clearLocalProgress(arcid: String, sourceProfileId: Long) {
        val source = LocalReadingProgress.sourceProfile(sourceProfileId)
        GalleryProvider2.clearReadingProgress(context, arcid, source)
        val active = LocalReadingProgress.profileId()
        if (active != source) GalleryProvider2.clearReadingProgress(context, arcid, active)
    }

    /**
     * Sent through [ArchiveProgressOutbox] (audit 2026-10-06 C20): a success
     * drops a page left pending from before the reset, which the next flush
     * would otherwise push and so undo the reset; a failure queues the reset
     * itself (page 1) for the next flush.
     */
    override suspend fun sendProgressReset(baseUrl: String, arcid: String, put: suspend () -> Unit) {
        ArchiveProgressOutbox.tracked(baseUrl, arcid, 0, put)
    }
}
