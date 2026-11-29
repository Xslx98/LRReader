package com.lanraragi.reader.cover

import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.event.ArchiveCoverChangedEvent
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore

/**
 * Sets a cover on the server and moves the local state that depends on it.
 * Every local step runs only after the server accepted the write, so a failed
 * write (the call throws) leaves the old cover, its stamp and its choice alone.
 * What the long-strip crop reads ([CoverCropStore], the tank's
 * [TankCoverChoiceStore] choice) is written before the stamp moves, so the
 * re-keyed cover is never cropped from the old page.
 */
object CoverWriter {

    /**
     * Makes the 1-indexed [page1] of [arcid] its cover, remembers the crop
     * from [topFraction] of that page, re-keys the image and tells covered
     * screens.
     */
    suspend fun setArchiveCover(
        conn: ServerConnection,
        arcid: String,
        page1: Int,
        topFraction: Float = 0f,
        crops: CoverCropStore = CoverCropStore.default,
    ) {
        LRRArchiveApi.updateThumbnail(conn.client, conn.baseUrl, arcid, page1 = page1)
        crops.put(arcid, CoverCropStore.Crop(page1 - 1, topFraction, conn.profileId))
        ArchiveCoverStamps.bump(arcid)
        AppEventBus.postArchiveCoverChangedEvent(ArchiveCoverChangedEvent(arcid))
    }

    /**
     * Makes the 1-indexed [globalPage1] of [tankId] its cover and re-keys the
     * image. [chosenMember] answers the (arcid, 0-indexed page) behind that
     * page, or null when unknown; it is remembered in [choices] so the app's
     * own reorders can put the cover back, with the crop from [topFraction]
     * of that page. An unknown member keeps the old choice and drops the crop.
     */
    suspend fun setTankCover(
        conn: ServerConnection,
        tankId: String,
        globalPage1: Int,
        topFraction: Float = 0f,
        choices: TankCoverChoiceStore = TankCoverChoiceStore.default,
        crops: CoverCropStore = CoverCropStore.default,
        chosenMember: () -> Pair<String, Int>?,
    ) {
        LRRTankoubonApi.updateTankThumbnail(conn.client, conn.baseUrl, tankId, globalPage1 = globalPage1)
        val chosen = chosenMember()
        if (chosen == null) {
            crops.remove(tankId)
        } else {
            val (arcid, page0) = chosen
            choices.put(tankId, TankCoverChoiceStore.Choice(arcid, page0, conn.profileId))
            crops.put(tankId, CoverCropStore.Crop(page0, topFraction, conn.profileId))
        }
        TankCoverCacheStamp.bump(tankId)
    }
}
