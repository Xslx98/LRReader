/*
 * Copyright 2026 The LRReader Authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.lanraragi.reader.download

import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.TankDownloadGroup
import com.lanraragi.reader.dao.TankGroupReconciler

/**
 * arcid → downloaded-tank lookup built from the group rows (membership
 * truth = MEMBER_IDS_JSON, same rule as [TankDownloadGrouping]: an arcid
 * claimed by several groups belongs to the first). [DownloadManager]
 * keeps the latest index so the download service can treat a tank as ONE
 * download unit (notification title / aggregate progress / single
 * completion) from its main-thread callbacks.
 */
object TankGroupIndex {

    data class Ref(
        val tankId: String, val name: String, val memberIds: List<String>, val cardKey: String,
        val profile: Long, val shared: Map<String, Long>,
    ) {
        fun member(row: DownloadInfo?): DownloadInfo? = row?.takeIf {
            it.serverProfileId == profile ||
                (it.state == DownloadState.FINISH && shared[it.arcid] == it.serverProfileId)
        }
    }

    internal suspend fun verifiedSharedOwners(
        groups: List<TankDownloadGroup>, db: com.lanraragi.reader.dao.DownloadDbRepository,
    ): Map<String, Long> {
        val claims = groups.flatMap { group ->
            TankGroupReconciler.decode(group.memberIdsJson).map { it to group.serverProfileId }
        }.groupBy({ it.first }, { it.second })
        val shared = mutableMapOf<String, Long>()
        for (row in db.downloadRowsForMembers(claims.keys)) {
            val owner = row.serverProfileId
            if (row.downloadState == DownloadState.FINISH && claims.getValue(row.arcid).any { it != owner } &&
                LocalArchiveVerifier.canShare(row.arcid, owner, row.toArchive().pagecount)
            ) shared[row.arcid] = owner
        }
        return shared
    }

    fun build(groups: List<TankDownloadGroup>, shared: Map<String, Long> = emptyMap()): Map<String, Ref> {
        if (groups.isEmpty()) return emptyMap()
        val out = HashMap<String, Ref>()
        for (group in groups) {
            val ids = TankGroupReconciler.decode(group.memberIdsJson)
            if (ids.isEmpty()) continue
            val ref = Ref(group.tankId, group.name, ids, group.cardKey, group.serverProfileId, shared)
            for (id in ids) out.putIfAbsent(id, ref)
        }
        return out
    }
}
