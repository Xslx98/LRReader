package com.lanraragi.reader.ui

import android.app.Application
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.installProfiles
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.reading.TankSessionSeed
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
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
 * and says so instead of opening a reader on nothing (issue #16); a tank
 * resumes as the whole tank, and a server that merely fails to answer keeps
 * the shortcut for the next try.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ContinueReadingLauncherTest {

    @get:Rule
    val appState = AppStateResetRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var history: HistoryRepository
    private lateinit var profiles: ProfileRepository
    private lateinit var server: MockWebServer
    private lateinit var activity: AppCompatActivity
    private var profileId = 0L

    @Volatile
    private var tankStatus = 200

    @Before
    fun setUp() {
        Settings.initialize(context)
        ShadowToast.reset()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        history = HistoryRepository(db.archiveLocalStateDao(), db)
        profiles = ProfileRepository(db.miscDao())
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path.orEmpty().startsWith("/api/tankoubons/$TANK/full") ->
                    if (tankStatus == 200) MockResponse().setBody(TANK_JSON) else MockResponse().setResponseCode(tankStatus)
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val url = server.url("").toString().removeSuffix("/")
        profileId = runBlocking { profiles.insert(ServerProfile(name = "Home", url = url, isActive = true)) }
        ServiceRegistry.initializeForTest(
            CoroutineModule(),
            network = stubNetworkModule(OkHttpClient()),
            data = object : IDataModule by stubDataModule() {
                override val historyRepository get() = history
                override val profileRepository get() = profiles
            },
        )
        installProfiles(ServerProfile(profileId, "Home", url, true, true))
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).get()
    }

    @After
    fun tearDown() {
        ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        server.shutdown()
        db.close()
    }

    private fun read(arcid: String, profile: Long = profileId) = runBlocking {
        history.putHistoryInfo(
            Archive(
                arcid = arcid, title = "Book", tags = emptyMap(), pagecount = 10, progress = 3, extension = "zip",
                filename = "f.zip", thumbnailUrl = "", rating = 0f, isnew = false, lastreadtime = 100L,
                summary = null, serverProfileId = profile,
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

        val told = awaitToast()
        assertEquals(TANK to profileId, ContinueReadingShortcut.currentTarget(context))
        assertNull(startedReader())
        // Not the "no longer exists" notice: the target is still there.
        assertEquals(false, told == context.getString(R.string.continue_reading_unavailable))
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
