package com.lanraragi.reader.download

import android.content.Context
import android.content.Intent
import android.util.Log
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.toArchive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A pending journal is paused unless a user-started service is actively processing it. */
internal class InspectionController(private val app: Context) {
    private val journal by lazy { InspectionJournal(app.noBackupFilesDir.resolve("inspection")) }
    private val db get() = ServiceRegistry.dataModule.downloadDbRepository
    private val io get() = ServiceRegistry.coroutineModule.ioDispatcher
    val progress = MutableStateFlow<InspectionPlan?>(null)
    @Volatile private var job: Job? = null

    @androidx.annotation.WorkerThread
    fun pending(): InspectionPlan? = journal.plan()

    @androidx.annotation.WorkerThread
    fun forget(ids: Collection<String>) {
        try {
            journal.forget(ids.toSet())
        } catch (e: java.io.IOException) {
            Log.e("Inspection", "Could not remove inspection records", e)
        }
    }

    suspend fun reports(rows: List<DownloadInfo>) = withContext(io) {
        targets(rows).mapNotNull { journal.report(it) }
    }

    private suspend fun targets(rows: List<DownloadInfo>): List<InspectionTarget> {
        val result = mutableListOf<InspectionTarget>()
        for (row in rows.distinctBy { it.arcid }) {
            val pointer = db.sizePointer(row.arcid)
            result.add(InspectionTarget(row.arcid, row.serverProfileId, pointer?.generation.toString()))
        }
        return result
    }

    suspend fun start(rows: List<DownloadInfo>, deep: Boolean): Boolean {
        if (rows.isEmpty()) return false
        val ready = withContext(io) { journal.begin(targets(rows), deep) }
        return ready && resume()
    }

    suspend fun repair(report: InspectionReport): Boolean {
        val ready = withContext(io) {
            val pointer = db.sizePointer(report.target.id) ?: return@withContext false
            if (pointer.generation.toString() != report.target.generation) return@withContext false
            if (journal.plan() != null || journal.report(report.target) != report) return@withContext false
            journal.begin(listOf(report.target), report.deep, repair = true)
        }
        kotlin.coroutines.coroutineContext.ensureActive()
        return ready && resume()
    }

    fun resume(): Boolean = try {
        app.startForegroundService(Intent(app, InspectionService::class.java)) != null
    } catch (e: RuntimeException) {
        Log.e("Inspection", "Foreground start refused", e)
        false
    }

    fun pause() { job?.cancel() }

    suspend fun cancel() {
        job?.cancel()
        job?.join()
        withContext(io) { journal.cancel() }
    }

    suspend fun run(notify: (InspectionPlan) -> Unit) {
        job = kotlin.coroutines.coroutineContext[Job]
        try {
            withContext(io) {
                journal.runRemaining { plan ->
                    progress.value = plan
                    notify(plan)
                    val target = requireNotNull(plan.current)
                    if (plan.repair) repairBook(target, plan.deep) else inspect(target, plan.deep)
                }
            }
        } finally {
            job = null
            progress.value = null
        }
    }

    private suspend fun repairBook(target: InspectionTarget, deep: Boolean): InspectionReport {
        val current = inspect(target, deep)
        val prior = journal.report(target) ?: return current.copy(repair = "identity")
        val result = try {
            InspectionRepair(prior).run(current.issues)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("Inspection", "Repair interrupted", e)
            "failed"
        }
        val checked = inspect(target, deep)
        if (result != "done") return checked.copy(repair = result)
        val updated = DownloadDirs.withStableOwnership {
            val pointer = db.sizePointer(target.id)
            if (pointer?.generation?.toString() != target.generation) return@withStableOwnership null
            db.invalidateSize(target.id)
            db.sizePointer(target.id)?.generation?.toString()
        }
        return checked.copy(repair = if (updated == null) "identity" else result, updated = updated)
    }

    private suspend fun inspect(target: InspectionTarget, deep: Boolean): InspectionReport {
        val problems = try {
            waitAndCheck(target, deep)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("Inspection", "Cannot inspect download", e)
            mapOf(0 to Damage.STORAGE)
        }
        return InspectionReport(target, deep, System.currentTimeMillis(), problems)
    }

    private suspend fun waitAndCheck(target: InspectionTarget, deep: Boolean): Map<Int, Damage> {
        while (true) {
            try {
                return checkBook(target, deep)
            } catch (_: ReaderBusy) {
                while (ServiceRegistry.dataModule.downloadReadingHooks.isForegroundReading) delay(500)
            }
        }
    }

    private suspend fun checkBook(target: InspectionTarget, deep: Boolean): Map<Int, Damage> {
        val id = target.id
        val row = db.downloadRowsForMembers(listOf(id)).singleOrNull()
        if (row?.serverProfileId != target.owner) return mapOf(0 to Damage.IDENTITY)
        if (row.downloadState != DownloadState.FINISH) return mapOf(0 to Damage.BUSY)
        val root = row.downloadRootUri
        val dir = DownloadDirs.findGalleryDownloadDir(id, root) ?: return mapOf(0 to Damage.STORAGE)
        val marker = DownloadDirMarker.read(dir)
        val expected = row.toArchive().pagecount.takeIf { it > 0 } ?: marker?.pagecount ?: 0
        val context = kotlin.coroutines.coroutineContext
        val stamp = dir.file.lastModified()
        val issues = DownloadSizeCache.measurement.withLock {
            DownloadInspection.scan(dir.file, marker, id, target.owner, expected, if (deep) DownloadInspection::deep else null) {
                context.ensureActive()
                if (deep && ServiceRegistry.dataModule.downloadReadingHooks.isForegroundReading) throw ReaderBusy()
            }
        }
        val current = db.sizePointer(id, target.owner, root, true)
        return if (target.generation != current?.generation?.toString() || dir.file.lastModified() != stamp) {
            mapOf(0 to Damage.BUSY)
        } else issues
    }

    private class ReaderBusy : IllegalStateException()
}
