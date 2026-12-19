package com.lanraragi.reader.reading

import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.PROFILE
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.arcid
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A member archive read on its own, opened from its tank: every page shown
 * also moves the tank's progress on the server, as the tank's 1-based page
 * counted across the members before it ([TankoubonProgressSync]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankoubonProgressSyncTest {

    @get:Rule
    internal val harness = ReaderServerHarness()

    @Test
    fun `a page of the second member is sent as the tank's page across the first`() {
        val tankId = ReaderServerHarness.tankId(31)
        val member = arcid(2)
        // Members of 3, 4 and 5 pages.
        ReadingContextStore.publish(
            ReadingContext.Tankoubon(
                PROFILE, harness.url, tankId, listOf(arcid(1), member, arcid(3)),
                pageOffsets = listOf(0, 3, 7, 12), anchorArcid = member,
            )
        )
        harness.answerProgressWith(200)

        TankoubonProgressSync(member).onPageShown(2)

        awaitUntil(message = "no tank progress PUT") { harness.progressPuts().isNotEmpty() }
        assertEquals(listOf("/api/tankoubons/$tankId/progress/6"), harness.progressPuts())
    }

    @Test
    fun `a member the page offsets do not reach sends nothing`() {
        val tankId = ReaderServerHarness.tankId(32)
        val member = arcid(2)
        // The offsets end after the first member: the second one's last page is unknown.
        ReadingContextStore.publish(
            ReadingContext.Tankoubon(
                PROFILE, harness.url, tankId, listOf(arcid(1), member, arcid(3)),
                pageOffsets = listOf(0, 3), anchorArcid = member,
            )
        )
        harness.answerProgressWith(200)

        TankoubonProgressSync(member).onPageShown(2)

        harness.awaitBackgroundIdle()
        assertEquals(emptyList<String>(), harness.progressPuts())
    }
}
