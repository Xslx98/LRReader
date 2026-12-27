package com.lanraragi.reader.download

import java.io.File
import kotlinx.coroutines.ensureActive
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class InspectionTarget(val id: String, val owner: Long, val generation: String)

@Serializable
internal data class InspectionReport(
    val target: InspectionTarget, val deep: Boolean, val time: Long,
    val issues: Map<Int, Damage>, val repair: String = "", val updated: String? = null,
)

@Serializable
internal data class InspectionPlan(
    val targets: List<InspectionTarget>, val deep: Boolean, val position: Int = 0,
    val repair: Boolean = false,
) {
    val current get() = targets.getOrNull(position)
}

/** Private no-backup data. Only finished books advance the on-disk cursor.
 * If the process dies between renames, the last completed book may be rechecked safely. */
internal class InspectionJournal(private val root: File) {
    private val pending = root.resolve("pending.json")
    private fun reportFile(id: String) = root.resolve(Base64.getUrlEncoder().encodeToString(id.toByteArray()) + ".report")

    fun plan() = read<InspectionPlan>(pending)?.takeIf { it.current != null }
    fun report(target: InspectionTarget) = read<InspectionReport>(reportFile(target.id))?.takeIf { it.target == target }

    suspend fun runRemaining(check: suspend (InspectionPlan) -> InspectionReport) {
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val next = plan() ?: return
            val result = check(next)
            kotlin.coroutines.coroutineContext.ensureActive()
            finish(result, result.target.copy(generation = result.updated ?: result.target.generation))
        }
    }

    @Synchronized
    fun begin(targets: List<InspectionTarget>, deep: Boolean, repair: Boolean = false): Boolean {
        if (targets.isEmpty() || plan() != null) return false
        return try {
            write(pending, InspectionPlan(targets.distinctBy { it.id }, deep, repair = repair))
            true
        } catch (_: java.io.IOException) {
            false
        }
    }

    @Synchronized
    fun finish(report: InspectionReport, updated: InspectionTarget = report.target) {
        val plan = plan() ?: return
        if (plan.current != report.target || plan.deep != report.deep) return
        write(reportFile(report.target.id), report.copy(target = updated))
        if (plan.position + 1 == plan.targets.size) cancel()
        else write(pending, plan.copy(position = plan.position + 1))
    }

    @Synchronized
    fun cancel() {
        Files.deleteIfExists(pending.toPath())
    }

    @Synchronized
    fun forget(ids: Set<String>) {
        val plan = plan()
        if (plan != null) {
            val remaining = plan.targets.drop(plan.position).filterNot { it.id in ids }
            if (remaining.isEmpty()) cancel()
            else if (remaining.size < plan.targets.size - plan.position) {
                write(pending, plan.copy(targets = remaining, position = 0))
            }
        }
        for (id in ids) Files.deleteIfExists(reportFile(id).toPath())
    }

    private inline fun <reified T> read(file: File): T? = try {
        if (file.isFile) Json.decodeFromString<T>(file.readText()) else null
    } catch (_: IllegalArgumentException) {
        null // A truncated record is never used for automatic recovery or repair.
    } catch (_: java.io.IOException) {
        null
    }

    private inline fun <reified T> write(file: File, value: T) {
        root.mkdirs()
        val temp = root.resolve(file.name + ".tmp")
        FileOutputStream(temp).use {
            it.write(Json.encodeToString(value).toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
