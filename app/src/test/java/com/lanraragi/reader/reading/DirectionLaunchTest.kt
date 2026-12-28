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
}
