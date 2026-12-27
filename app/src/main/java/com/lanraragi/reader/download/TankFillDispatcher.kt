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

import android.content.Context
import android.content.res.Resources
import com.lanraragi.reader.R
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.DownloadInfo

/**
 * "Fill the tank" — the ONE download path for a whole tankoubon, shared by
 * the tank detail overflow, the downloads card start control and the
 * drawer long-press (spec 2026-09-21 §4). Members ride the ordinary
 * [DownloadService] intents so worker / notification / resume behavior is
 * byte-identical to single downloads; the group row is (re)tagged so the
 * downloads list folds them into the tank card.
 *
 * Split ([plan]) mirrors [DownloadEntryGate]: FINISH rows are grouped only
 * (zero re-download), partial / failed rows restart, missing rows enqueue.
 */
object TankFillDispatcher {

    /** Outcome of [plan]: what to enqueue, what to restart, what is already on disk. */
    class Plan(
        val toAdd: List<Archive>,
        val toRestart: List<String>,
        val alreadyLocal: Int,
        val blocked: Int = 0,
    ) {
        val queued: Int get() = toAdd.size + toRestart.size
    }

    internal suspend fun planFor(
        members: List<Archive>, profile: Long, manager: DownloadManager, accepted: MutableSet<String>? = null,
    ): Plan {
        val verified = mutableMapOf<String, DownloadInfo>()
        for (archive in members) {
            val row = manager.getDownloadInfo(archive.arcid) ?: continue
            if (row.serverProfileId != profile && row.state == DownloadState.FINISH &&
                LocalArchiveVerifier.canShare(row.arcid, row.serverProfileId, archive.pagecount)
            ) verified[row.arcid] = row
        }
        val allowed = members.filter { archive ->
            val row = manager.getDownloadInfo(archive.arcid)
            row == null || row.serverProfileId == profile ||
                (verified[archive.arcid] === row && row.state == DownloadState.FINISH)
        }
        if (accepted != null) allowed.mapTo(accepted) { it.arcid }
        val split = plan(allowed, manager::getDownloadState)
        return Plan(split.toAdd, split.toRestart, split.alreadyLocal, members.size - allowed.size)
    }

    /** Pure split of [members] by their current download state ([DownloadRequests.plan]). */
    fun plan(members: List<Archive>, stateOf: (String) -> DownloadState): Plan {
        val split = DownloadRequests.plan(members, stateOf)
        return Plan(split.toAdd, split.toRestart, split.alreadyLocal.size)
    }

    /**
     * Main thread. Fire the service intents for [plan] and (re)tag the group
     * with the tank's FULL ordered membership so late rows fold in.
     */
    fun dispatch(
        context: Context,
        downloadManager: DownloadManager,
        plan: Plan,
        tankId: String,
        tankName: String,
        profileId: Long,
        memberIdsInOrder: List<String>,
    ) {
        if (plan.queued == 0 && plan.alreadyLocal == 0) return
        val restarts = plan.toRestart.filter { downloadManager.getDownloadInfo(it)?.serverProfileId == profileId }
        if (restarts.isNotEmpty()) {
            context.startService(DownloadRequests.restartIntent(context, restarts))
        }
        for (member in plan.toAdd) {
            context.startService(DownloadRequests.addIntent(context, member, label = null))
        }
        downloadManager.tagTankDownloadGroup(tankId, tankName, profileId, memberIdsInOrder)
    }

    /** [resolveMembers] outcome: ordered members plus ids no metadata could be fetched for. */
    class Resolved(val members: List<Archive>, val unresolved: List<String>)

    /**
     * Members for a fill from a downloads card: rows already on the device
     * ([present], any order) plus the group ids without a row, whose
     * metadata [fetchMissing] supplies (null = unreachable; reported in
     * [Resolved.unresolved] so the caller can tell the user). Tank order
     * from [memberIdsInOrder] is kept.
     */
    suspend fun resolveMembers(
        memberIdsInOrder: List<String>,
        present: List<Archive>,
        fetchMissing: suspend (String) -> Archive?,
    ): Resolved {
        val byId = present.associateBy { it.arcid }
        val members = ArrayList<Archive>(memberIdsInOrder.size)
        val unresolved = ArrayList<String>()
        for (id in memberIdsInOrder) {
            val archive = byId[id] ?: fetchMissing(id)
            if (archive != null) members.add(archive) else unresolved.add(id)
        }
        return Resolved(members, unresolved)
    }

    /** User feedback line, mirroring the batch-download wording. */
    fun feedback(resources: Resources, plan: Plan): String {
        val blocked = plan.blocked
        if (blocked == 0) return summary(resources, plan)
        val skipped = resources.getQuantityString(R.plurals.tank_fill_unreachable, blocked, blocked)
        return if (plan.queued == 0 && plan.alreadyLocal == 0) skipped else summary(resources, plan) + "\n" + skipped
    }

    private fun summary(resources: Resources, plan: Plan): String = when {
        plan.queued == 0 && plan.alreadyLocal > 0 ->
            resources.getQuantityString(R.plurals.batch_download_all_local, plan.alreadyLocal, plan.alreadyLocal)
        plan.alreadyLocal == 0 ->
            resources.getQuantityString(R.plurals.batch_download_queued, plan.queued, plan.queued)
        else ->
            resources.getString(R.string.batch_download_queued_some_local, plan.queued, plan.alreadyLocal)
    }
}
