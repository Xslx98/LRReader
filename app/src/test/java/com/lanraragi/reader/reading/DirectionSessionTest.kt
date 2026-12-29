package com.lanraragi.reader.reading

import android.os.Bundle
import com.lanraragi.reader.dao.BookKey
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DirectionSessionTest {
    private val key = BookKey(3, false, "id")
    private val strip = DirectionDecision(2, DirectionSource.GEOMETRY, ComicType.STRIP)
    private val normal = DirectionDecision(1, DirectionSource.FALLBACK)
    private val config = ComicDirection(true, 0, 1, 2)

    @Test
    fun restoreIsBoundToAnIndependentLaunchOwnerAndKind() {
        val state = DirectionSession(key, 45, "origin")
        state.freeze(strip)
        state.freeze(normal)
        assertEquals(strip, state.current)
        state.choose(0)
        state.shown = true
        state.muted = true
        val saved = state.save()
        val restored = DirectionSession(key, 45, "origin", saved)
        assertEquals(strip, restored.current)
        assertEquals(0, restored.direction)
        assertTrue(restored.shown && restored.muted)
        for (other in listOf(
            DirectionSession(key.copy(tank = true), 45, "origin", saved),
            DirectionSession(key.copy(profile = 2), 45, "origin", saved),
            DirectionSession(key, 45, "other", saved),
            DirectionSession(key, 46, "origin", saved),
            DirectionSession(key, 0, "origin", saved),
        )) {
            assertNull(other.current)
            assertNull(other.direction)
            assertFalse(other.shown || other.muted)
        }
        restored.choose(null)
        assertEquals(2, restored.direction)
    }

    @Test
    fun pinnedManualDisabledAndEqualMappingsDoNotTouchEvidence() = runTest {
        val launch = DirectionSession(key, 2, "host", Bundle())
        suspend fun open(mapping: ComicDirection, fields: Map<String, Int>) =
            launch.resolve(mapping, fields, 100, backgroundScope) { throw AssertionError("unexpected lookup") }
        assertEquals(DirectionSource.PIN, open(config, mapOf("reading_direction" to 0)).source)
        assertEquals(2, open(config, mapOf("comic_type" to 2)).direction)
        assertEquals(1, open(config, mapOf("comic_type" to 3)).direction)
        assertEquals(0, open(config.copy(enabled = false), emptyMap()).direction)
        assertEquals(1, open(config.copy(strip = 1), emptyMap()).direction)
    }

    @Test
    fun optionalIoCannotHoldTheLaunchPastItsRemainingBudget() = runTest {
        val session = DirectionSession(key, 8, "origin")
        val result = session.resolve(config, emptyMap(), 17, backgroundScope) {
            withContext(NonCancellable) { delay(999) }
            DirectionEvidence(ComicType.STRIP)
        }
        assertEquals(17L, testScheduler.currentTime)
        assertEquals(normal, result)
        val expired = session.resolve(config, emptyMap(), 0, backgroundScope) { throw AssertionError() }
        assertEquals(normal, expired)
        val hit = session.resolve(config, emptyMap(), 8, backgroundScope) { DirectionEvidence(ComicType.STRIP) }
        assertEquals(strip, hit)
    }

    @Test
    fun missingLaunchMarkerIsFilledOnceAndOnlyPreBindUnlockGetsAFreshDeadline() {
        val intent = android.content.Intent()
        ReadingDirections.ensureMarker(intent, 30)
        val token = intent.getLongExtra(ReadingDirections.TOKEN, 0)
        assertNotEquals(0L, token)
        assertEquals(130L, intent.getLongExtra(ReadingDirections.DEADLINE, 0))
        ReadingDirections.ensureMarker(intent, 200)
        assertEquals(130L, intent.getLongExtra(ReadingDirections.DEADLINE, 0))
        intent.removeExtra(ReadingDirections.DEADLINE)
        ReadingDirections.ensureMarker(intent, 500)
        assertEquals(600L, intent.getLongExtra(ReadingDirections.DEADLINE, 0))
        assertEquals(token, intent.getLongExtra(ReadingDirections.TOKEN, 0))
    }

    @Test
    fun onlyDetailPredictionsStartTheirOwnBudgetAtSampling() {
        val archive = com.lanraragi.reader.testArchive("a")
        assertEquals(0L, ReaderPageCache.WarmBook(archive).deadline)
        assertEquals(82L, ReaderPageCache.WarmBook(archive, 1, 82).deadline)
    }


    @Test fun anonymousSelectionSurvivesOnlyItsOwnLaunch() {
        val intent = android.content.Intent()
        val state = ReadingDirections.transientState(intent, 2)
        assertEquals(2, ReadingDirections.transientValue(intent, Bundle(state)))
        val original = android.content.Intent()
        assertNull(ReadingDirections.transientValue(original, state))
        val restored = Bundle().apply { putLong(ReadingDirections.TOKEN, intent.getLongExtra(ReadingDirections.TOKEN, 0)) }
        ReadingDirections.restoreToken(original, restored)
        assertEquals(2, ReadingDirections.transientValue(original, state))
        original.putExtra(ReadingDirections.TOKEN, 33L)
        ReadingDirections.restoreToken(original, restored)
        assertEquals(33L, original.getLongExtra(ReadingDirections.TOKEN, 0))
        assertNull(ReadingDirections.transientValue(intent, state.apply { putInt("transient", -1) }))
    }


    @Test fun equalMappedDirectionsKeepTheAcceptedType() {
        val prefs = org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("equal", 0)
        val session = DirectionSession(key, 11, "home")
        session.freeze(normal)
        val mapping = config.copy(ordinary = 2, fallback = 1)
        session.choose(session.offer(mapping, ComicType.ORDINARY, emptyMap(), prefs, true))
        assertEquals(ComicType.ORDINARY, DirectionSession(key, 11, "home", session.save()).display()?.type)
    }

    @Test fun suggestionsAreExplicitOnceAndNeverReplaceTheFrozenDecision() {
        val owner = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = owner.getSharedPreferences("offers", 0)
        val session = DirectionSession(key, 234, "url")
        session.freeze(normal)
        assertNull(session.offer(config, ComicType.STRIP, emptyMap(), prefs, false))
        for (blocked in listOf(mapOf("comic_type" to 3), mapOf("reading_direction" to 1), mapOf("comic_mute" to 1))) {
            assertNull(session.offer(config, ComicType.STRIP, blocked, prefs, true))
        }
        assertNull(session.offer(config, ComicType.ORDINARY, emptyMap(), prefs, true))
        assertEquals(2, session.offer(config, ComicType.STRIP, emptyMap(), prefs, true))
        assertEquals(1, session.direction)
        session.choose(2)
        assertEquals(strip, session.display())
        assertEquals(strip, DirectionSession(key, 234, "url", session.save()).display())
        assertEquals(2, session.direction)
        session.choose(null)
        assertEquals(normal, session.display())
        assertEquals(1, session.direction)
        val reopened = DirectionSession(key, 456, "url").apply { freeze(normal) }
        assertNull(reopened.offer(config, ComicType.STRIP, emptyMap(), prefs, true))
        val other = DirectionSession(key.copy(profile = 4), 567, "url").apply { freeze(normal) }
        prefs.edit().putBoolean("direction_muted", true).apply()
        assertNull(other.offer(config, ComicType.STRIP, emptyMap(), prefs, true))
        prefs.edit().putBoolean("direction_muted", false).apply()
        assertEquals(2, other.offer(config, ComicType.STRIP, emptyMap(), prefs, true))
        com.lanraragi.reader.settings.DirectionDefaults.purge(prefs, key.profile)
        assertFalse(prefs.all.toString().contains("direction_seen/3/"))
        assertTrue(prefs.all.toString().contains("direction_seen/4/"))
    }
}
