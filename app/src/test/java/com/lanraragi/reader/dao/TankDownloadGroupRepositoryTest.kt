package com.lanraragi.reader.dao

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.inMemoryAppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tank download grouping data layer (Track 2): group CRUD, member
 * tagging through the downloads observer, ordered offline snapshots,
 * and dissolution semantics (untag, never delete).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankDownloadGroupRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: DownloadDbRepository

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = inMemoryAppDatabase(ctx)
        repo = DownloadDbRepository(
            db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun downloadInfo(arcid: String, title: String) = DownloadInfo().also {
        it.arcid = arcid
        it.title = title
        it.state = DownloadState.FINISH
        it.time = arcid.hashCode().toLong()
        it.serverProfileId = 1L
    }

    @Test
    fun shelfOpensAnOrderedWholeTankFromRoomOnIoOnlyWhenEveryFileIsUsable() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val a = downloadInfo(ARC_A, "A")
        repo.putDownloadInfo(a)
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1, "Books", listOf(ARC_B, ARC_A))
        val book = ShelfBook(1, TANK, a.toArchive().copy(arcid = TANK).toArchiveJson(), 0, null, 1)
        var complete = true
        val resolver = object : com.lanraragi.reader.reading.DownloadDirResolver {
            override suspend fun localDownloadDir(context: Context, archive: com.lanraragi.reader.domain.Archive) =
                context.filesDir
            override suspend fun pendingDownloadDir(archive: com.lanraragi.reader.domain.Archive) = null
            override fun isLocalCopyComplete(dir: java.io.File, expectedPages: Int) = complete
        }
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val route = com.lanraragi.reader.reading.ShelfRoute
            val seed = route.localTank(context, book, repo, resolver)
            assertEquals(listOf(ARC_B, ARC_A), seed?.members?.map { it.arcid })
            complete = false
            assertNull(route.localTank(context, book, repo, resolver))
        }
    }

    @Test
    fun refreshPreservesCreationAndDoesNotAdoptAnUnscopedGroup() = runTest {
        val groups = db.tankDownloadGroupDao()
        groups.upsert(TankDownloadGroup(TANK, 1, "Old", "[]", 123))
        groups.upsert(TankDownloadGroup(TANK, 0, "Legacy", "[]", 122))
        repo.putTankGroup(TANK, 1, "New", listOf(ARC_A))
        assertEquals(123L, groups.getById(TANK, 1)?.createdTime)
        repo.dissolveTankGroup(TANK, 0)
        assertEquals("Legacy", groups.getById(TANK, 0)?.name)
    }

    @Test
    fun putTankGroup_tagsMembers_andObserverCarriesTankId() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))

        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))

        val downloads = repo.observeDownloads().first()
        assertEquals(setOf(TANK), downloads.map { it.tankId }.toSet())

        val groups = repo.observeTankGroups().first()
        assertEquals(1, groups.size)
        assertEquals("MyTank", groups.single().name)
    }

    @Test
    fun getTankMemberArchives_returnsStoredTankOrder() = runTest {
        // Insert in reverse so DOWNLOAD_TIME ordering disagrees with tank order.
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))

        val members = repo.getTankMemberArchives(TANK, 1L)
        assertEquals(listOf(ARC_A, ARC_B), members.map { it.arcid })
        assertEquals(listOf("A", "B"), members.map { it.title })
    }

    @Test
    fun dissolveTankGroup_untagsMembers_keepsDownloadRows() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))

        repo.dissolveTankGroup(TANK, 1L)

        val downloads = repo.observeDownloads().first()
        assertEquals(1, downloads.size)
        assertNull("member must reappear standalone", downloads.single().tankId)
        assertNull(repo.getTankGroup(TANK, 1L))
        assertTrue(repo.getTankMemberArchives(TANK, 1L).isEmpty())
    }

    @Test
    fun removeTankGroupMember_untagsRow_andShrinksTheGroupList() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))

        repo.removeTankGroupMember(TANK, ARC_A, 1L)

        val byArcid = repo.observeDownloads().first().associateBy { it.arcid }
        assertNull(byArcid.getValue(ARC_A).tankId)
        assertEquals(TANK, byArcid.getValue(ARC_B).tankId)
        // Membership truth is the group list — the removed member drops out.
        assertEquals(listOf(ARC_B), repo.getTankGroupMemberIds(TANK, 1L))
        assertEquals(listOf(ARC_B), repo.getTankMemberArchives(TANK, 1L).map { it.arcid })
    }

    @Test
    fun removeTankGroupMember_lastMember_dropsTheGroup() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))

        repo.removeTankGroupMember(TANK, ARC_A, 1L)

        assertNull(repo.getTankGroup(TANK, 1L))
    }

    @Test
    fun getTankMemberArchives_findsMembersEnqueuedAfterTheGroupRow() = runTest {
        // Group persisted BEFORE the member row exists (the enqueue race the
        // group-list membership design eliminates).
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))

        assertEquals(listOf(ARC_A), repo.getTankMemberArchives(TANK, 1L).map { it.arcid })
    }

    /**
     * Audit 2026-10-06 N10: SQLite before Android 12 binds at most 999
     * variables, so one `ARCID IN (...)` over a whole large tank failed there.
     */
    @Test
    fun getTankMemberArchives_handlesMoreMembersThanTheBindLimit() = runTest {
        // Robolectric's SQLite allows far more variables; enforce the old cap.
        val realDao = db.archiveLocalStateDao()
        val bindLimitedDao = object : ArchiveLocalStateDao by realDao {
            override suspend fun getDownloadsByArcids(arcids: List<String>): List<ArchiveLocalState> {
                if (arcids.size > LEGACY_SQLITE_MAX_VARIABLES) {
                    throw android.database.sqlite.SQLiteException("too many SQL variables (test)")
                }
                return realDao.getDownloadsByArcids(arcids)
            }
        }
        val limitedRepo = DownloadDbRepository(bindLimitedDao, db.downloadDao(), db, Dispatchers.Unconfined)
        val ids = (0 until 1_200).map { "arc-%04d".format(it) }
        limitedRepo.putDownloadInfoBatch(ids.map { downloadInfo(it, "T$it") })
        val order = ids.reversed()
        limitedRepo.putTankGroup(TANK, 1L, "BigTank", order)

        assertEquals(order, limitedRepo.getTankMemberArchives(TANK, 1L).map { it.arcid })
    }

    @Test
    fun normalDownloadUpsert_neverClobbersTankTag() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))

        // A later state-transition upsert (worker progress etc.) must keep the tag.
        repo.putDownloadInfo(downloadInfo(ARC_A, "A").also { it.state = DownloadState.NONE })

        assertEquals(TANK, repo.observeDownloads().first().single().tankId)
    }

    // ── reconcileTankGroup (spec 2026-09-21 §1) ─────────────────

    @Test
    fun reconcileTankGroup_addedMember_rewritesRowAndTagsIt() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))

        val result = repo.reconcileTankGroup(TANK, "MyTank", listOf(ARC_A, ARC_B), activeProfileId = 1L)

        assertEquals(listOf(ARC_B), result!!.added)
        assertEquals(listOf(ARC_A, ARC_B), repo.getTankGroupMemberIds(TANK, 1L))
        val tags = repo.observeDownloads().first().associate { it.arcid to it.tankId }
        assertEquals(TANK, tags[ARC_A])
        assertEquals(TANK, tags[ARC_B])
    }

    @Test
    fun reconcileTankGroup_removedMember_untagsRow_keepsDownload() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))

        val result = repo.reconcileTankGroup(TANK, "MyTank", listOf(ARC_A), activeProfileId = 1L)

        assertEquals(listOf(ARC_B), result!!.removed)
        assertEquals(listOf(ARC_A), repo.getTankGroupMemberIds(TANK, 1L))
        val rows = repo.observeDownloads().first()
        assertEquals(2, rows.size)
        assertNull(rows.single { it.arcid == ARC_B }.tankId)
        assertEquals(TANK, rows.single { it.arcid == ARC_A }.tankId)
    }

    @Test
    fun reconcileTankGroup_reorderAndRename_keepCreatedTime() = runTest {
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))
        val created = repo.getTankGroup(TANK, 1L)!!.createdTime

        repo.reconcileTankGroup(TANK, "Renamed", listOf(ARC_B, ARC_A), activeProfileId = 1L)

        val group = repo.getTankGroup(TANK, 1L)!!
        assertEquals("Renamed", group.name)
        assertEquals(created, group.createdTime)
        assertEquals(listOf(ARC_B, ARC_A), repo.getTankGroupMemberIds(TANK, 1L))
    }

    @Test
    fun reconcileTankGroup_unchanged_returnsNull() = runTest {
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))
        assertNull(repo.reconcileTankGroup(TANK, "MyTank", listOf(ARC_A, ARC_B), activeProfileId = 1L))
    }

    @Test
    fun reconcileTankGroup_unknownGroup_orOtherProfile_isNoOp() = runTest {
        assertNull(repo.reconcileTankGroup(TANK, "MyTank", listOf(ARC_A), activeProfileId = 1L))

        repo.putTankGroup(TANK, 2L, "MyTank", listOf(ARC_A))
        assertNull(repo.reconcileTankGroup(TANK, "Other", listOf(ARC_B), activeProfileId = 1L))
        assertEquals(listOf(ARC_A), repo.getTankGroupMemberIds(TANK, 2L))
    }

    // ── findTankGroupClaiming (spec 2026-09-21 §6) ──────────────

    @Test
    fun findTankGroupClaiming_matchesGroupRowMembership() = runTest {
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))

        assertEquals("MyTank", repo.findTankGroupClaiming(ARC_A)!!.name)
        assertNull(repo.findTankGroupClaiming(ARC_B))
    }

    /**
     * #104: the download row is one per arcid and shared by a mirror on
     * another profile, so a tank downloaded through profile 2 must still
     * claim its member when profile 1's detail page asks.
     */
    @Test
    fun findTankGroupClaiming_findsAGroupOwnedByAnotherProfile() = runTest {
        repo.putTankGroup(TANK, 2L, "OtherServerTank", listOf(ARC_A))

        assertEquals("OtherServerTank", repo.findTankGroupClaiming(ARC_A)!!.name)
    }

    // ── pagecount persistence (tank card aggregate needs member totals) ──

    @Test
    fun putDownloadInfo_persistsPagecount_andKeepsItWhenALaterWriteHasNone() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A").also { it.pagecount = 42 })
        assertEquals(42, repo.observeDownloads().first().single().pagecount)

        repo.putDownloadInfo(downloadInfo(ARC_A, "A").also { it.state = DownloadState.FINISH })
        assertEquals(42, repo.observeDownloads().first().single().pagecount)

        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))
        assertEquals(42, repo.getTankMemberArchives(TANK, 1L).single().pagecount)
    }

    // ── REL-24: group writes are one transaction ─────────────────
    // A SQLite trigger injects the failure at a chosen statement; without
    // the transaction the statements before it would stay applied.

    private fun failOn(trigger: String) {
        db.openHelper.writableDatabase.execSQL(trigger)
    }

    private suspend fun assertFailsWithInjected(block: suspend () -> Unit) {
        val error = try {
            block()
            null
        } catch (e: android.database.SQLException) {
            e
        }
        assertTrue("the injected failure must surface", error?.message.orEmpty().contains("injected"))
    }

    @Test
    fun putTankGroup_failingMemberTag_leavesNoGroupRowAndNoTags() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        failOn(
            "CREATE TRIGGER fail_tag BEFORE UPDATE OF DOWNLOAD_TANK_ID ON ARCHIVE_LOCAL_STATE " +
                "WHEN NEW.ARCID = '$ARC_B' BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )

        assertFailsWithInjected { repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B)) }

        assertNull(repo.getTankGroup(TANK, 1L))
        assertEquals(listOf(null, null), repo.observeDownloads().first().map { it.tankId })
    }

    @Test
    fun removeDownloadsAndDissolveTankGroups_dropsMemberRowsAndGroupRow() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))

        repo.removeDownloadsAndDissolveTankGroups(listOf(ARC_A, ARC_B), listOf("$TANK@1"))

        assertTrue(repo.observeDownloads().first().isEmpty())
        assertNull(repo.getTankGroup(TANK, 1L))
    }

    @Test
    fun removeDownloadsAndDissolveTankGroups_failingDissolve_keepsTheMemberRows() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))
        // The group delete fails after the prune, which must roll back (the prune also clears the tags).
        failOn(
            "CREATE TRIGGER fail_dissolve BEFORE DELETE ON TANK_DOWNLOAD_GROUP " +
                "BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )

        assertFailsWithInjected { repo.removeDownloadsAndDissolveTankGroups(listOf(ARC_A, ARC_B), listOf("$TANK@1")) }

        val downloads = repo.observeDownloads().first()
        assertEquals("a group row never outlives its members' rows", setOf(ARC_A, ARC_B), downloads.map { it.arcid }.toSet())
        assertEquals(setOf(TANK), downloads.map { it.tankId }.toSet())
        assertNotNull("the group delete rolled back", repo.getTankGroup(TANK, 1L))
    }

    @Test
    fun dissolveTankGroup_failingUntag_keepsTheGroupRow() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A))
        failOn(
            "CREATE TRIGGER fail_untag BEFORE UPDATE OF DOWNLOAD_TANK_ID ON ARCHIVE_LOCAL_STATE " +
                "BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )

        assertFailsWithInjected { repo.dissolveTankGroup(TANK, 1L) }

        assertNotNull("a group row never loses its tags without going itself", repo.getTankGroup(TANK, 1L))
        assertEquals(TANK, repo.observeDownloads().first().single().tankId)
    }

    /**
     * Two groups created in the same millisecond: the boot rebuild and the
     * download list's group order (which folds a shared member into one card)
     * both take the larger tank id as the newer, whatever order rows come in.
     */
    @Test
    fun sameMillisecondGroups_haveOneNewest() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        val dao = db.tankDownloadGroupDao()
        // The older id first, so row order alone would pick it.
        dao.upsert(TankDownloadGroup(TANK, 1L, "Old", "[\"$ARC_A\"]", createdTime = 5L))
        dao.upsert(TankDownloadGroup(TANK_2, 1L, "New", "[\"$ARC_A\"]", createdTime = 5L))

        repo.rebuildTankTags()

        assertEquals(TANK_2, repo.observeDownloads().first().single().tankId)
        assertEquals(listOf(TANK_2, TANK), dao.observeAll().first().map { it.tankId })
    }

    /** An arcid in two tanks is tagged with the newest group; syncing the older one does not take it. */
    @Test
    fun sharedMember_staysWithTheNewestGroup() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1L, "Old", listOf(ARC_A))
        repo.putTankGroup(TANK_2, 1L, "New", listOf(ARC_A, ARC_B))

        repo.reconcileTankGroup(TANK, "Old renamed", listOf(ARC_A), activeProfileId = 1L)
        assertEquals(TANK_2, repo.observeDownloads().first().single { it.arcid == ARC_A }.tankId)

        repo.rebuildTankTags()
        assertEquals("the boot rebuild agrees", TANK_2, repo.observeDownloads().first().single { it.arcid == ARC_A }.tankId)
    }

    /** The tag is derived from the group rows: the boot rebuild repairs stale tags and tags late members. */
    @Test
    fun rebuildTankTags_followsTheGroupRows() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B"))
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B, ARC_C))
        // C's download row is created after the group row; B carries a stale tag.
        repo.putDownloadInfo(downloadInfo(ARC_C, "C"))
        db.archiveLocalStateDao().setDownloadTankId(ARC_B, "TANK_1688009999")

        repo.rebuildTankTags()

        val tags = repo.observeDownloads().first().associate { it.arcid to it.tankId }
        assertEquals(mapOf(ARC_A to TANK, ARC_B to TANK, ARC_C to TANK), tags)
    }

    @Test
    fun rebuildTankTags_untagsRowsOfAGroupThatIsGone() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        db.archiveLocalStateDao().setDownloadTankId(ARC_A, TANK)

        repo.rebuildTankTags()

        assertEquals(null, repo.observeDownloads().first().single().tankId)
    }

    private companion object {
        val ARC_A = "a".repeat(40)
        val ARC_B = "b".repeat(40)
        val ARC_C = "c".repeat(40)
        const val TANK = "TANK_1688000000"
        const val TANK_2 = "TANK_1688000001"
        const val LEGACY_SQLITE_MAX_VARIABLES = 999
    }

    @Test
    fun selectingEveryClaimIncludesTheOwningGroup() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "Shared"))
        repo.putTankGroup(TANK, 1, "Owned", listOf(ARC_A))
        repo.putTankGroup(TANK, 2, "Other", listOf(ARC_A))
        assertEquals(setOf(ARC_A), repo.deletableMembers(setOf(ARC_A), setOf("$TANK@1", "$TANK@2")))
        assertEquals(emptySet<String>(), repo.deletableMembers(setOf(ARC_A), setOf("$TANK@1")))
    }

    @Test
    fun explicitlySelectedStandaloneSurvivesTheForeignClaimFilter() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "Solo"))
        repo.putTankGroup(TANK, 2, "Other", listOf(ARC_A))
        val deleted = repo.removeDownloadsAndDissolveTankGroups(listOf(ARC_A), setOf("$TANK@2"), setOf(ARC_A))
        assertEquals(setOf(ARC_A), deleted)
    }

    @Test
    fun foreignCardCannotRemoveAnIndependentlyOwnedDownload() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "Own"))
        repo.putTankGroup(TANK, 2L, "Foreign", listOf(ARC_A))
        val deleted = repo.removeDownloadsAndDissolveTankGroups(listOf(ARC_A), listOf("$TANK@2"))
        assertTrue(deleted.isEmpty())
        assertEquals(1L, repo.observeDownloads().first().single().serverProfileId)
    }

    @Test
    fun deletingOneCardDoesNotRemoveFilesClaimedByAnotherProfile() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "Shared"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "Second only").apply { serverProfileId = 2L })
        repo.putTankGroup(TANK, 1L, "First", listOf(ARC_A))
        repo.putTankGroup(TANK, 2L, "Second", listOf(ARC_B, ARC_A))
        repo.removeDownloadsAndDissolveTankGroups(listOf(ARC_A, ARC_B), listOf("$TANK@2"))
        assertEquals(listOf(ARC_A), repo.observeDownloads().first().map { it.arcid })
        assertEquals(listOf(ARC_A), repo.getTankMemberArchives(TANK, 1L).map { it.arcid })
        assertNull(repo.getTankGroup(TANK, 2L))
    }

    @Test
    fun sameTankIdOnTwoProfilesPreservesBothOfflineSnapshots() = runTest {
        repo.putDownloadInfo(downloadInfo(ARC_A, "A"))
        repo.putDownloadInfo(downloadInfo(ARC_B, "B").apply { serverProfileId = 2L })
        repo.putTankGroup(TANK, 1L, "First", listOf(ARC_A))
        repo.putTankGroup(TANK, 2L, "Second", listOf(ARC_B))

        val groups = repo.observeTankGroups().first()
        assertEquals(mapOf(1L to "First", 2L to "Second"), groups.associate { it.serverProfileId to it.name })
        val cards = com.lanraragi.reader.download.TankDownloadGrouping.group(repo.observeDownloads().first(), groups)
        assertEquals(2, cards.tankMembers.size)
        assertEquals(setOf("First", "Second"), cards.display.map { it.title }.toSet())
    }

    @Test
    fun putTankGroup_fromASecondProfile_keepsTheOwningProfile() = runTest {
        repo.putTankGroup(TANK, 1L, "MyTank", listOf(ARC_A, ARC_B))
        // Another profile pointing at the same server downloads the same tank.
        repo.putTankGroup(TANK, 2L, "MyTank renamed", listOf(ARC_A, ARC_B))

        val group = repo.getTankGroup(TANK, 1L)!!
        assertEquals(1L, group.serverProfileId)
        assertEquals("MyTank", group.name)
        val second = repo.getTankGroup(TANK, 2L)!!
        assertEquals("MyTank renamed", second.name)
        assertEquals(2L, second.serverProfileId)
        repo.dissolveTankGroup(TANK, 2L)
        assertEquals(group, repo.findTankGroupClaiming(ARC_A))
        assertNull(repo.getTankGroup(TANK, 2L))
    }
}
