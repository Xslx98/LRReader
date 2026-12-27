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
    val issues: Map<Int, Damage>, val repair: String = "", val expected: Int = 0,
)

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

    private val cursor = root.resolve("cursor")
    // InspectionController owns the only journal for this process. UI and service use that same controller.
    private var cached: InspectionPlan? = null

    @Synchronized
    fun plan(): InspectionPlan? {
        cached?.let { return it }
        return load()?.also { cached = it }
    }

    private fun load(): InspectionPlan? {
        val data = read(pending) ?: return null
        val mode = data.firstOrNull()?.digitToIntOrNull()?.takeIf { it in 0..3 } ?: return null
        val targets = decode<List<InspectionTarget>>(data.substring(1)) ?: return null
        val position = if (cursor.exists()) read(cursor)?.toIntOrNull() ?: return null else 0
        val plan = InspectionPlan(targets, mode and 1 != 0, position, mode and 2 != 0)
        return plan.takeIf { it.current != null }
    }

    // Store the two flags on the first line. The immutable target array is written only on selection changes.
    private fun save(plan: InspectionPlan) {
        val mode = (if (plan.deep) 1 else 0) + (if (plan.repair) 2 else 0)
        write(pending, "$mode\n" + Json.encodeToString(plan.targets))
        cached = plan
    }

    fun report(target: InspectionTarget) =
        read(reportFile(target.id))?.let { decode<InspectionReport>(it) }?.takeIf { it.target == target }

    suspend fun runRemaining(check: suspend (InspectionPlan) -> InspectionReport) {
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val next = plan() ?: return
            val result = check(next)
            kotlin.coroutines.coroutineContext.ensureActive()
            finish(result)
        }
    }

    @Synchronized
    fun begin(targets: List<InspectionTarget>, deep: Boolean, repair: Boolean = false): Boolean {
        if (targets.isEmpty() || plan() != null) return false
        return try {
            cancel() // Clear orphaned or invalid records before starting a new plan.
            save(InspectionPlan(targets.distinctBy { it.id }, deep, repair = repair))
            true
        } catch (_: java.io.IOException) {
            false
        }
    }

    @Synchronized
    fun finish(report: InspectionReport) {
        val plan = plan() ?: return
        if (plan.current != report.target || plan.deep != report.deep) return
        write(reportFile(report.target.id), Json.encodeToString(report))
        if (plan.position + 1 == plan.targets.size) cancel()
        else {
            val next = plan.copy(position = plan.position + 1)
            write(cursor, next.position.toString())
            cached = next
        }
    }

    @Synchronized
    fun cancel() {
        Files.deleteIfExists(pending.toPath())
        cached = null
        Files.deleteIfExists(cursor.toPath())
    }

    @Synchronized
    fun forget(ids: Set<String>) {
        val plan = plan()
        if (plan != null) {
            val remaining = plan.targets.drop(plan.position).filterNot { it.id in ids }
            if (remaining.isEmpty()) cancel()
            else if (remaining.size < plan.targets.size - plan.position) {
                // Keep the committed prefix so the existing cursor is valid on both sides of the atomic rename.
                save(plan.copy(targets = plan.targets.take(plan.position) + remaining))
            }
        }
        for (id in ids) Files.deleteIfExists(reportFile(id).toPath())
    }

    private inline fun <reified T> decode(data: String): T? = try {
        Json.decodeFromString<T>(data)
    } catch (_: IllegalArgumentException) {
        null // A truncated record is never used for automatic recovery or repair.
    }

    private fun read(file: File) = try {
        if (file.isFile) file.readText() else null
    } catch (_: java.io.IOException) {
        null
    }

    private fun write(file: File, value: String) {
        root.mkdirs()
        val temp = root.resolve(file.name + ".tmp")
        FileOutputStream(temp).use {
            it.write(value.toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
