/*
 * Copyright 2026 The LRReader Authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.lanraragi.reader.reading

import android.content.Context
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.server.ServerConnections
import kotlinx.coroutines.CancellationException

/**
 * History member-row redirect (spec 2026-09-21 §5): an archive row whose
 * archive currently belongs to a tankoubon on its source server opens the
 * WHOLE-TANK session positioned on that member instead of a standalone
 * detail page. Anything that prevents a confident answer — no tank, an
 * unreachable server, a malformed reply, a failed resume build — yields
 * null so the caller falls back to the ordinary detail navigation (never a
 * dead click).
 */
object HistoryTankRedirect {

    /**
     * Whole-tank session anchored on [arcid] in the first tank that holds it,
     * or null → open the detail page.
     */
    suspend fun resumeLaunchOrNull(context: Context, arcid: String, profileId: Long): TankLaunch? {
        return try {
            val conn = ServerConnections.forProfile(profileId)
            val tankId = LRRTankoubonApi.getArchiveTankoubons(conn.client, conn.baseUrl, arcid).firstOrNull()
                ?: return null
            TankSessionRouter.resumeLaunch(context, tankId, profileId, anchorArcid = arcid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
