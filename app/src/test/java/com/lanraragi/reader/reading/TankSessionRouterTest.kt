package com.lanraragi.reader.reading

import com.lanraragi.reader.reading.ReaderServerHarness.Companion.PROFILE
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.arcid
import com.lanraragi.reader.server.ServerCapabilityCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * Which whole-tank session [TankSessionRouter] opens, and on which page:
 * from a member's detail page reached through the tank ([TankSessionRouter.tankLaunchFor]),
 * and rebuilt from the server for a history or continue-reading resume
 * ([TankSessionRouter.resumeLaunch]). A start page of -1 leaves the page to
 * the provider, which restores the tank's saved progress.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankSessionRouterTest {

    @get:Rule
    internal val harness = ReaderServerHarness()

    private val first = arcid(1)
    private val second = arcid(2)
    private val third = arcid(3)

    /** Three members of 3, 4 and 5 pages: global pages 0..2, 3..6 and 7..11. */
    private val members = listOf(first to 3, second to 4, third to 5)

    /** The tank detail screen showed [tankId] at [serverProgress] and the user opened [member] from it. */
    private fun openedFromTankDetail(tankId: String, member: String, serverProgress: Int = 0) {
        TankSeedStore.publish(
            TankSessionSeed(
                tankId, "Saga", PROFILE,
                members.map { TankMemberSeed(it.first, "Volume", it.second) },
                serverProgress, serverProgressAt = 1_000L,
            )
        )
        ReadingContextStore.publish(
            ReadingContext.Tankoubon(
                PROFILE, harness.url, tankId, members.map { it.first },
                TankPageMath.pageOffsets(members.map { it.second }), anchorArcid = member,
            )
        )
    }

    private fun resume(tankId: String, anchor: String? = null): TankLaunch =
        runBlocking { TankSessionRouter.resumeLaunch(harness.context, tankId, PROFILE, anchor) }

    // ---- From a member's detail page ----

    @Test
    fun `a thumbnail of a member opens the tank on that page of the member`() {
        val tankId = ReaderServerHarness.tankId(11)
        openedFromTankDetail(tankId, second)

        val launch = TankSessionRouter.tankLaunchFor(harness.context, second, memberPage0 = 2)

        assertEquals(5, launch?.startGlobalPage)
        assertEquals(tankId, launch?.seed?.tankId)
    }

    @Test
    fun `READ on the member the tank's progress is in leaves the page to the saved progress`() {
        val tankId = ReaderServerHarness.tankId(12)
        // Global page 5 (1-based) is the second member's second page.
        openedFromTankDetail(tankId, second, serverProgress = 5)

        assertEquals(-1, TankSessionRouter.tankLaunchFor(harness.context, second)?.startGlobalPage)
    }

    @Test
    fun `READ on another member opens the tank on that member's first page`() {
        val tankId = ReaderServerHarness.tankId(13)
        openedFromTankDetail(tankId, third, serverProgress = 5)

        assertEquals(7, TankSessionRouter.tankLaunchFor(harness.context, third)?.startGlobalPage)
    }

    @Test
    fun `an archive that was not opened from its tank reads on its own`() {
        val tankId = ReaderServerHarness.tankId(14)
        openedFromTankDetail(tankId, second)

        assertNull("another archive than the one opened", TankSessionRouter.tankLaunchFor(harness.context, first))

        ReadingContextStore.publish(
            ReadingContext.Tankoubon(
                PROFILE, harness.url, ReaderServerHarness.tankId(15), listOf(first),
                TankPageMath.pageOffsets(listOf(3)), anchorArcid = first,
            )
        )
        assertNull("a tank whose members were never shown", TankSessionRouter.tankLaunchFor(harness.context, first))
    }

    // ---- Rebuilt from the server ----

    @Test
    fun `a resume takes the tank's members and progress from the server and publishes the seed`() {
        val tankId = ReaderServerHarness.tankId(21)
        harness.serveTank(tankId, members, progress = 5)

        val launch = resume(tankId)

        val seed = launch.seed
        assertEquals(members, seed.members.map { it.arcid to it.pagecount })
        assertEquals(listOf("Title $first", "Title $second", "Title $third"), seed.members.map { it.title })
        assertEquals(Triple(tankId, "Tank $tankId", PROFILE), Triple(seed.tankId, seed.tankName, seed.profileId))
        assertEquals(5, seed.serverProgress)
        assertEquals("the saved progress decides", -1, launch.startGlobalPage)
        assertSame("member detail pages route through this seed", seed, TankSeedStore.seedFor(tankId))
    }

    @Test
    fun `a resume through a member the progress is not in opens on that member's first page`() {
        val tankId = ReaderServerHarness.tankId(22)
        harness.serveTank(tankId, members, progress = 5)

        assertEquals(7, resume(tankId, anchor = third).startGlobalPage)
        assertEquals("the progress is in this one", -1, resume(tankId, anchor = second).startGlobalPage)
    }

    @Test
    fun `the progress of a server that does not track progress is not used`() {
        val tankId = ReaderServerHarness.tankId(23)
        harness.serveTank(tankId, members, progress = 5)
        ServerCapabilityCache.setTracksProgress(harness.url, false)

        val launch = resume(tankId, anchor = second)

        assertEquals(0, launch.seed.serverProgress)
        assertEquals("nothing says the reader is in this member", 3, launch.startGlobalPage)
    }

    @Test
    fun `a tank without members cannot be resumed`() {
        val tankId = ReaderServerHarness.tankId(24)
        harness.serveTank(tankId, emptyList())

        assertThrows(IOException::class.java) { resume(tankId) }
    }
}
