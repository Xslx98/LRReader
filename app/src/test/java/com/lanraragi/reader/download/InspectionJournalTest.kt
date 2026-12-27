package com.lanraragi.reader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InspectionJournalTest {
    @get:Rule val root = TemporaryFolder()
    private val a = InspectionTarget("a", 1, "old")
    private val b = InspectionTarget("b", 2, "b")
    private val store get() = InspectionJournal(root.root)

    @Test
    fun failedRemovalKeepsLastCompleteCursorOnDisk() {
        val journal = store
        journal.begin(listOf(a, b, a.copy(id = "last")), true)
        journal.finish(InspectionReport(a, true, 1, emptyMap()))
        root.newFolder("pending.json.tmp")
        try {
            journal.forget(setOf(b.id))
            org.junit.Assert.fail()
        } catch (_: java.io.IOException) {
            assertEquals(b, journal.plan()?.current)
            assertEquals(b, store.plan()?.current)
        }
    }

    @Test
    fun modesSurviveReloadAndDamagedCursorDoesNotRestartWork() {
        for (deep in listOf(false, true)) for (repair in listOf(false, true)) {
            val journal = store
            journal.begin(listOf(a, b), deep, repair)
            assertEquals(deep, store.plan()?.deep)
            assertEquals(repair, store.plan()?.repair)
            journal.finish(InspectionReport(a, deep, 1, emptyMap()))
            assertEquals(b, journal.plan()?.current)
            root.root.resolve("cursor").writeText("?")
            assertNull(store.plan())
            journal.cancel()
            assertNull(journal.plan())
            assertEquals(false, root.root.resolve("cursor").exists())
        }
    }

    @Test
    fun checkingOneBookDoesNotRewriteTheThousandBookList() {
        val batch = List(1000) { a.copy(id = "archive-$it") }
        store.begin(batch, deep = false)
        val file = root.root.resolve("pending.json")
        val original = file.readBytes()
        store.finish(InspectionReport(batch.first(), false, 100, emptyMap()))
        org.junit.Assert.assertArrayEquals(original, file.readBytes())
        assertEquals(batch[1], store.plan()?.current)
        store.forget(setOf(batch[1].id))
        assertEquals(batch[2], store.plan()?.current)
        store.cancel()
        store.begin(listOf(b), true)
        assertEquals(b, store.plan()?.current)
    }

    @Test
    fun corruptedJournalAndDuplicateStartsPreserveOtherReports() {
        root.newFile("pending.json").writeText("{")
        assertNull(store.plan())
        store.begin(listOf(a), false)
        store.begin(listOf(b), true)
        assertEquals(a, store.plan()?.current)
        store.finish(InspectionReport(a, false, 20, emptyMap()))
        root.root.listFiles()!!.single { it.extension == "report" }.writeText("{")
        assertNull(store.report(a))
        store.begin(listOf(b), true)
        assertEquals(b, store.plan()?.current)
    }

    @Test
    fun deletingCurrentBookDiscardsItsPendingResultWithoutSkippingNextBook() {
        store.begin(listOf(a, b), false)
        store.forget(setOf(a.id))
        store.finish(InspectionReport(a, false, 10, emptyMap()))
        assertNull(store.report(a))
        assertEquals(b, store.plan()?.current)
        store.forget(setOf(b.id))
        assertNull(store.plan())
    }

    @Test
    fun pauseDuringSecondBookKeepsOnlyFirstAndResumesAtSecond() = kotlinx.coroutines.runBlocking {
        val journal = store
        journal.begin(listOf(a, b), true)
        val visited = mutableListOf<InspectionTarget>()
        try {
            journal.runRemaining { plan ->
                val target = requireNotNull(plan.current)
                visited.add(target)
                if (target == b) throw kotlinx.coroutines.CancellationException()
                InspectionReport(target, true, 123L, emptyMap())
            }
            org.junit.Assert.fail("Cancellation must escape")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(b, journal.plan()?.current)
        }
        store.runRemaining { plan ->
            val target = requireNotNull(plan.current)
            visited.add(target)
            InspectionReport(target, true, 456L, emptyMap())
        }
        assertEquals(listOf(a, b, b), visited)
        assertEquals(123L, store.report(a)?.time)
        assertNull(store.plan())
    }

    @Test
    fun afterProcessLossResumeStartsAtFirstUncommittedBookAndKeepsOtherResults() {
        store.begin(listOf(a, b, a), deep = true)
        assertEquals(2, store.plan()?.targets?.size)
        val report = InspectionReport(a, true, 42, mapOf(1 to Damage.EMPTY))
        store.finish(report)
        assertEquals(report, store.report(a))
        assertEquals(b, store.plan()?.current)
        assertNull(store.report(a.copy(owner = 2)))
        assertNull(store.report(a.copy(generation = "new")))
        store.cancel()
        assertNull(store.plan())
        assertEquals(report, store.report(a))
        store.begin(listOf(b), deep = false)
        store.finish(InspectionReport(b, false, 51, emptyMap()))
        assertNull(store.plan())
        assertEquals(report, store.report(a))
    }

    @Test
    fun staleResultCannotAdvanceAnotherRunOrReviveRemovedReport() {
        store.begin(listOf(a), false)
        store.cancel()
        store.begin(listOf(b), true)
        store.finish(InspectionReport(a, false, 10, emptyMap()))
        assertEquals(b, store.plan()?.current)
        assertNull(store.report(a))
        store.finish(InspectionReport(b, true, 20, emptyMap()))
        store.forget(setOf(b.id))
        assertNull(store.report(b))
    }
}
