package com.lanraragi.reader.reading

import com.lanraragi.reader.reading.ReaderServerHarness.Companion.PROFILE
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.arcid
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * History member-row redirect (spec 2026-09-21 §5): a row whose archive
 * belongs to a tankoubon on its server resumes the whole tank on that
 * member; no tank, an unreachable server or a tank that cannot be rebuilt
 * fall back to the ordinary detail page (null).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class HistoryTankRedirectTest {

    @get:Rule
    internal val harness = ReaderServerHarness()

    private val member = arcid(2)
    private val members = listOf(arcid(1) to 3, member to 4)

    private fun redirect(): TankLaunch? =
        runBlocking { HistoryTankRedirect.resumeLaunchOrNull(harness.context, member, PROFILE) }

    private fun tanksOfMember(vararg tankIds: String) {
        val ids = tankIds.joinToString(",") { "\"$it\"" }
        harness.route("GET", "/api/archives/$member/tankoubons", """{"tankoubons":[$ids],"success":1}""")
    }

    @Test
    fun `a member's row resumes the first tank that holds it, on that member`() {
        val tankId = ReaderServerHarness.tankId(51)
        // Only the first tank can be rebuilt: taking the other one falls back to the detail page.
        tanksOfMember(tankId, ReaderServerHarness.tankId(52))
        harness.serveTank(tankId, members)

        val launch = redirect()

        assertEquals(tankId, launch?.seed?.tankId)
        assertEquals(members.map { it.first }, launch?.seed?.members?.map { it.arcid })
        assertEquals("the member's first page: the tank was never read", 3, launch?.startGlobalPage)
    }

    @Test
    fun `an archive in no tank opens its detail page`() {
        tanksOfMember()

        assertNull(redirect())
    }

    @Test
    fun `a server that cannot say which tanks hold the archive opens the detail page`() {
        harness.route("GET", "/api/archives/$member/tankoubons", "<html>502 Bad Gateway</html>", code = 502)

        assertNull(redirect())
    }

    @Test
    fun `an answer that is not the tank list opens the detail page`() {
        harness.route("GET", "/api/archives/$member/tankoubons", "<html>Welcome</html>")

        assertNull(redirect())
    }

    @Test
    fun `a tank that cannot be rebuilt opens the detail page`() {
        // The tank's own route answers 404 (deleted between the two requests).
        tanksOfMember(ReaderServerHarness.tankId(53))

        assertNull(redirect())
    }
}
