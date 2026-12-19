package com.lanraragi.reader.ui

import android.app.Application
import android.content.Intent
import android.database.sqlite.SQLiteException
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.reading.TankSessionSeed
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut
import com.lanraragi.reader.testArchive
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Audit 2026-12-18 T-27 / S-G5: the continue-reading shortcut's deep link.
 * A target whose server profile or history row is gone removes the shortcut
 * and says so instead of opening a reader on nothing (issue #16); an archive
 * opens its reader, a tank resumes as the whole tank, and a server that merely
 * fails to answer keeps the shortcut for the next try.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ContinueReadingLauncherTest {

    @get:Rule
    val appState = AppStateResetRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: ContinueReadingFixture
    private val history get() = fixture.history
    private val profiles get() = fixture.profiles
    private lateinit var activity: AppCompatActivity
    private var profileId = 0L

    @Volatile
    private var tankStatus = 200

    @Before
    fun setUp() {
        Settings.initialize(context)
        ShadowToast.reset()
        fixture = ContinueReadingFixture(context)
        fixture.answer = { path ->
            when {
                !path.startsWith("/api/tankoubons/$TANK/full") -> null
                tankStatus == 200 -> MockResponse().setBody(TANK_JSON)
                else -> MockResponse().setResponseCode(tankStatus)
            }
        }
        profileId = fixture.addProfile("Home")
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).get()
    }

    @After
    fun tearDown() {
        ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        fixture.close()
    }

    private fun read(arcid: String, profile: Long = profileId) = runBlocking {
        history.putHistoryInfo(
            testArchive(
                arcid = arcid,
                title = "Book",
                pagecount = 10,
                progress = 3,
                filename = "f.zip",
                lastreadtime = 100L,
                serverProfileId = profile,
            ),
        )
        ContinueReadingShortcut.publish(context, history, arcid, profile)
        assertEquals(arcid to profile, ContinueReadingShortcut.currentTarget(context))
    }

    private fun awaitToast(): String {
        awaitUntil(message = "the launcher never told the user anything") { ShadowToast.getLatestToast() != null }
        return ShadowToast.getTextOfLatestToast()
    }

    private fun startedReader(): Intent? = shadowOf(activity).nextStartedActivity

    @Test
    fun aTargetWhoseHistoryRowIsGone_removesTheShortcut_andOpensNothing() {
        read(ARCID)
        runBlocking { history.deleteHistory(ARCID, profileId) }

        ContinueReadingLauncher.open(activity, ARCID, profileId)

        assertEquals(context.getString(R.string.continue_reading_unavailable), awaitToast())
        assertNull(ContinueReadingShortcut.currentTarget(context))
        assertNull(startedReader())
    }

    @Test
    fun aTargetWhoseServerProfileWasDeleted_removesTheShortcut_evenThoughItsHistoryRowSurvives() {
        read(ARCID)
        runBlocking { profiles.delete(profiles.findById(profileId)!!) }

        ContinueReadingLauncher.open(activity, ARCID, profileId)

        assertEquals(context.getString(R.string.continue_reading_unavailable), awaitToast())
        assertNull(ContinueReadingShortcut.currentTarget(context))
        assertNull(startedReader())
    }

    /**
     * The history cannot be read at all (the database failed): that says
     * nothing about the target, so the shortcut stays for the next try and
     * the link ends with a notice on the main list, not as a crash and not
     * as "no longer exists".
     */
    @Test
    fun aHistoryThatCannotBeRead_keepsTheShortcut_andOpensNothing() {
        read(ARCID)
        fixture.historyFailure = SQLiteException("disk I/O error")

        ContinueReadingLauncher.open(activity, ARCID, profileId)

        val notice = awaitToast()
        assertNotEquals(context.getString(R.string.continue_reading_unavailable), notice)
        assertNull(startedReader())
        assertEquals(ARCID to profileId, ContinueReadingShortcut.currentTarget(context))
    }

    @Test
    fun anArchive_opensItsReader_onTheLinksArchive() {
        read(ARCID)

        ContinueReadingLauncher.open(activity, ARCID, profileId)

        awaitUntil(message = "the reader was never started") { shadowOf(activity).peekNextStartedActivity() != null }
        val intent = startedReader()!!
        assertEquals(GalleryActivity::class.java.name, intent.component!!.className)
        // Not downloaded: read from its server.
        assertEquals(GalleryActivity.ACTION_LRR, intent.action)
        val opened = IntentCompat.getParcelableExtra(intent, GalleryActivity.KEY_ARCHIVE, Archive::class.java)!!
        assertEquals(ARCID, opened.arcid)
        assertEquals(profileId, opened.serverProfileId)
        assertEquals("the page count the reader lays out with", 10, opened.pagecount)
        assertEquals("the page read to", 3, opened.progress)
        assertEquals(ARCID to profileId, ContinueReadingShortcut.currentTarget(context))
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun aTank_resumesAsTheWholeTank() {
        read(TANK)

        ContinueReadingLauncher.open(activity, TANK, profileId)

        awaitUntil(message = "the reader was never started") { shadowOf(activity).peekNextStartedActivity() != null }
        val intent = startedReader()!!
        assertEquals(GalleryActivity::class.java.name, intent.component!!.className)
        assertEquals(GalleryActivity.ACTION_TANK, intent.action)
        val seed = IntentCompat.getParcelableExtra(intent, GalleryActivity.KEY_TANK_SEED, TankSessionSeed::class.java)!!
        assertEquals(TANK, seed.tankId)
        assertEquals(profileId, seed.profileId)
        assertEquals(listOf(MEMBER_A to 10, MEMBER_B to 20), seed.members.map { it.arcid to it.pagecount })
        assertEquals(TANK to profileId, ContinueReadingShortcut.currentTarget(context))
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun aTankWhoseServerFailsToAnswer_keepsTheShortcut_andSaysWhy() {
        read(TANK)
        tankStatus = 500

        ContinueReadingLauncher.open(activity, TANK, profileId)

        // The server's failure, not the "no longer exists" notice: the target is still there.
        assertEquals(context.getString(R.string.lrr_server_error_code, 500), awaitToast())
        assertEquals(TANK to profileId, ContinueReadingShortcut.currentTarget(context))
        assertNull(startedReader())
    }

    private companion object {
        val ARCID = "a".repeat(40)
        val MEMBER_A = "b".repeat(40)
        val MEMBER_B = "c".repeat(40)
        const val TANK = "TANK_1700000000"

        fun member(id: String, pages: Int) =
            """{"arcid":"$id","title":"t","tags":"","lastreadtime":0,"progress":0,"pagecount":$pages,""" +
                """"isnew":"false","extension":"zip","filename":"$id.zip","summary":""}"""

        val TANK_JSON = """{"result":{"id":"$TANK","name":"My Tank","summary":"","tags":null,"progress":0,""" +
            """"archives":["$MEMBER_A","$MEMBER_B"],"full_data":[${member(MEMBER_A, 10)},${member(MEMBER_B, 20)}]},""" +
            """"total":1,"filtered":1}"""
    }
}
