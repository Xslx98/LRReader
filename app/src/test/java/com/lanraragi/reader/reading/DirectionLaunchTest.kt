package com.lanraragi.reader.reading

import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.testArchive
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DirectionLaunchTest {
    private val key = BookKey(9, false, "a")
    private val config = ComicDirection(true, 0, 1, 2)
    private val archive = testArchive("a", tags = mapOf("artist" to listOf("webtoon"), "format" to listOf("long strip")))

    @Test
    fun samplingPredictionAndAttachShareEvidenceButAnEditAlwaysWins() = runTest {
        var hits = 0
        val launch = DirectionLaunch(backgroundScope, { testScheduler.currentTime }) {
            hits++
            delay(4)
            DirectionEvidence(ComicType.STRIP)
        }
        val request = DirectionRequest(key, 77, "host", archive, null)
        val warm = async { launch.decide(request, config, emptyMap()) }
        val attach = async { launch.decide(request, config, emptyMap()) }
        assertEquals(warm.await(), attach.await())
        assertEquals(2, attach.await().direction)
        assertEquals(1, hits)
        val pin = launch.decide(request, config, mapOf("reading_direction" to 1))
        assertEquals(DirectionSource.PIN, pin.source)
        assertEquals(1, pin.direction)
        assertEquals(1, hits)
        launch.decide(request.copy(origin = "other"), config, emptyMap())
        launch.decide(request.copy(token = 78), config, emptyMap())
        assertEquals(3, hits)
    }

    @Test
    fun coldDirectStartsProvisionalAndLateGeometryCannotReplaceItsDecision() = runTest {
        val launch = DirectionLaunch(backgroundScope, { testScheduler.currentTime }) {
            delay(300)
            DirectionEvidence(ComicType.STRIP)
        }
        val request = DirectionRequest(key, 1, "host", archive.copy(tags = emptyMap()), null)
        val decision = launch.decide(request, config, emptyMap())
        assertEquals(DirectionSource.FALLBACK, decision.source)
        assertTrue(testScheduler.currentTime <= 10)
        advanceTimeBy(500)
        assertEquals(decision, launch.decide(request, config, emptyMap()))
        assertEquals(DirectionSource.BUILT_IN, launch.decide(request.copy(token = 2, archive = archive), config, emptyMap()).source)
        val onlyArtist = archive.copy(tags = mapOf("artist" to listOf("webtoon")))
        assertEquals(DirectionSource.FALLBACK, launch.decide(request.copy(token = 3, archive = onlyArtist), config, emptyMap()).source)
    }

    @Test
    fun pinsAndEquivalentDirectionsNeverRunDetector() = runTest {
        val launch = DirectionLaunch(backgroundScope, { testScheduler.currentTime }) { throw AssertionError() }
        val request = DirectionRequest(key, 77, "host", archive, null)
        assertEquals(1, launch.decide(request, config.copy(strip = 1), emptyMap()).direction)
        assertEquals(0, launch.decide(request, config, mapOf("reading_direction" to 0)).direction)
        assertEquals(1, launch.decide(request, config, mapOf("comic_type" to 3)).direction)
    }

    @Test
    fun remoteStampTracksOriginOrderAndRevisionWithoutRetainingPaths() {
        val list = arrayOf("inside/00", "inside/01", "inside/02")
        val first = DirectionInputs.remote(key, "https://home", 8, list)
        assertEquals(first, DirectionInputs.remote(key, "https://home/", 8, list.copyOf()))
        assertNotEquals(first, DirectionInputs.remote(key, "https://home", 8, list.reversedArray()))
        assertNotEquals(first, DirectionInputs.remote(key, "https://other", 8, list))
        assertNotEquals(first, DirectionInputs.remote(key, "https://home", 9, list))
        assertFalse(first.stamp.contains("inside"))
    }

    @Test
    fun localNumericGapsAndRepairedContentsUseDifferentGenerations() {
        val folder = org.junit.rules.TemporaryFolder()
        folder.create()
        try {
            val a = folder.newFile("0001.png")
            val b = folder.newFile("0003.png")
            val files = arrayOf(a, b).map { com.lanraragi.reader.storage.StorageFile(it) }.toTypedArray()
            val first = DirectionInputs.local(key, "host", 3, files, 9)
            assertNull(first.file(1))
            assertEquals("0003.png", first.file(2)?.name)
            assertEquals(9, first.source.total)
            b.writeText("repaired")
            assertNotEquals(first.source, DirectionInputs.local(key, "host", 3, files, 9).source)
        } finally {
            folder.delete()
        }
    }


    @Test
    fun queuedWorkerCannotOutliveAbsoluteDeadlineOrReviseTheFrozenDecision() = runTest {
        val blocked = TestCoroutineScheduler()
        val worker = CoroutineScope(StandardTestDispatcher(blocked))
        val launch = DirectionLaunch(worker, { testScheduler.currentTime }) { DirectionEvidence(ComicType.STRIP) }
        val request = DirectionRequest(key, 9, "host", null, null, deadline = 3)
        try {
            val choice = launch.decide(request, config, emptyMap())
            assertEquals(3L, testScheduler.currentTime)
            assertEquals(DirectionSource.FALLBACK, choice.source)
            blocked.advanceUntilIdle()
            assertEquals(choice, launch.decide(request, config, emptyMap()))
        } finally {
            worker.cancel()
        }
    }
}
