package com.lanraragi.reader.backup

import android.content.Context
import com.lanraragi.reader.dao.ShelfStore
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.ArchiveLocalState
import com.lanraragi.reader.dao.DailyReadingAggregate
import com.lanraragi.reader.dao.DownloadLabel
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.QuickSearch
import com.lanraragi.reader.dao.SearchHistoryEntry
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.dao.TankDownloadGroup
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.server.ServerSession
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Audit C05 / ruling R18: a backup written on one device merges into another
 * device's data through the real DAOs, the file format and the prefs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BackupRoundTripTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var source: AppDatabase
    private lateinit var target: AppDatabase

    private fun prefs(name: String) = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).also {
        it.edit().clear().commit()
    }

    private val srcSettings by lazy { prefs("src_settings") }
    private val srcProgress by lazy { prefs("src_progress") }
    private val dstSettings by lazy { prefs("dst_settings") }
    private val dstProgress by lazy { prefs("dst_progress") }

    @Before
    fun setUp() {
        source = inMemoryAppDatabase(ctx, inlineExecutors = false)
        target = inMemoryAppDatabase(ctx, inlineExecutors = false)
    }

    @After
    fun tearDown() {
        source.close()
        target.close()
    }

    private fun seedSource(): Long = runBlocking {
        val home = source.miscDao().insertServerProfile(
            ServerProfile(name = "Home", url = "http://10.0.0.2:3000", isActive = true)
        )
        val dao = source.archiveLocalStateDao()
        dao.insertNew(
            ArchiveLocalState(
                arcid = "read", serverProfileId = home, archiveJson = """{"t":"r"}""", historyTime = 100,
                historyScrollFraction = 0.4f, historyScrollPage = 6,
            )
        )
        dao.insertNew(ArchiveLocalState(arcid = "fav", serverProfileId = home, archiveJson = "{}", favoriteTime = 50))
        for (arcid in listOf("ondisk", "gone")) {
            dao.insertNew(
                ArchiveLocalState(
                    arcid = arcid, serverProfileId = home, archiveJson = "{}",
                    downloadState = DownloadState.FINISH, downloadRootUri = "file:///old",
                )
            )
        }
        source.browsingDao().upsertSearchHistory(
            SearchHistoryEntry().apply { query = "q"; serverProfileId = home; lastUsed = 9 }
        )
        source.statsDao().insertDailyAggregateIfAbsent(
            DailyReadingAggregate().apply { epochDay = 1; serverProfileId = home; pagesRead = 30; completed = 1 }
        )
        srcSettings.edit().putInt("theme", 2).putString("image_path", "/x").commit()
        srcProgress.edit()
            .putInt("$home:read", 7).putLong("$home:read_ts", 200L)
            // A pre-C37 entry (bare arcid) belongs to the backup's active server.
            .putInt("old", 3).putLong("old_ts", 100L)
            .commit()
        home
    }

    private fun backupBytes(): ByteArray {
        val backup = runBlocking { BackupExporter(source, srcSettings, srcProgress).collect() }
        return ByteArrayOutputStream().also { BackupCodec.write(backup, it) }.toByteArray()
    }

    private fun importer() = BackupImporter(
        target, dstSettings, dstProgress,
        relinker = DownloadRelinker { root -> if (root == "file:///new") listOf("Title" to "ondisk") else emptyList() },
        currentRootUri = { "file:///new" },
    )

    @Test fun freshAutoDefaultYieldsToImportedLegacyDirection() = runBlocking {
        val defaults = com.lanraragi.reader.settings.DirectionDefaults(dstSettings)
        defaults.initialize(true, true, 1)
        dstSettings.edit().putString("reading_direction", "0").apply()
        target.miscDao().pendingDirections("legacy")
        DirectionBackup.finish(target, dstSettings)
        assertFalse(dstSettings.getBoolean("direction_enabled", true))
        assertEquals(0, dstSettings.getInt("direction_ordinary", -1))
        defaults.choose(true)
        target.miscDao().pendingDirections("legacy")
        DirectionBackup.finish(target, dstSettings)
        assertTrue(dstSettings.getBoolean("direction_enabled", false))
    }

    @Test
    fun v3RemapsRulesWithoutTrustingCategoryMembershipAndNeverUnmutes() {
        val home = seedSource()
        val from = com.lanraragi.reader.dao.BookKey(home, false, "same")
        srcSettings.edit().putBoolean("direction_enabled", true).putBoolean("direction_muted", false)
            .putInt("direction_strip", 2).putBoolean("direction_retired", true).commit()
        dstSettings.edit().putBoolean("direction_muted", true).commit()
        runBlocking {
            val dao = source.miscDao()
            val src = com.lanraragi.reader.dao.BookPreferences(dao)
            src.edit(from, mapOf("comic_type" to 2, "comic_mute" to 0), 30)
            dao.putDirectionRules(listOf(
                com.lanraragi.reader.dao.DirectionRule(home, true, "42", 2, 100, true),
                com.lanraragi.reader.dao.DirectionRule(home, false, "genre:webtoon", null, 120, false),
            ))
            val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
            assertEquals(3, backup.version)
            target.miscDao().insertServerProfile(ServerProfile(name = "Other", url = "https://other.test"))
            importer().restore(backup)
            val local = target.miscDao().getAllServerProfiles().single { it.name == "Home" }.id
            val key = from.copy(profile = local)
            val dst = com.lanraragi.reader.dao.BookPreferences(target.miscDao())
            dst.edit(key, mapOf("comic_mute" to 1), 20)
            importer().restore(backup)
            assertEquals(mapOf("comic_type" to 2, "comic_mute" to 1), dst.read(key))
            val rules = target.miscDao().allDirectionRules()
            assertEquals(2, rules.size)
            assertTrue(rules.all { it.profile == local && !it.verified })
            assertEquals(null, rules.single { !it.category }.kind)
            assertTrue(dstSettings.getBoolean("direction_enabled", false))
            assertTrue(dstSettings.getBoolean("direction_muted", false))
            assertTrue(dstSettings.getBoolean("direction_retired", false))
            assertEquals(2, dstSettings.getInt("direction_strip", -1))
            assertEquals(null, target.miscDao().directionState().pending)
        }
    }

    @Test
    fun directionRecoveryReplaysAfterRoomCommitAndLegacyImportsDefaultOff() {
        val id = seedSource()
        srcSettings.edit().putBoolean("direction_enabled", true).putBoolean("direction_muted", true).commit()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        runBlocking {
            DirectionBackup.stage(target, backup, mapOf(id to id))
            assertTrue(dstSettings.all.isEmpty())
            assertEquals(2, DirectionBackup.finish(target, dstSettings))
            assertTrue(dstSettings.getBoolean("direction_enabled", false))
            assertTrue(dstSettings.getBoolean("direction_muted", false))
            assertEquals(0, DirectionBackup.finish(target, dstSettings))
            for (version in 1..2) {
                val old = backup.copy(version = version, settings = emptyList())
                importer().restore(old)
                assertTrue(dstSettings.getBoolean("direction_enabled", false))
                dstSettings.edit().remove("direction_enabled").commit()
                importer().restore(old)
                assertFalse(dstSettings.getBoolean("direction_enabled", true))
                dstSettings.edit().putBoolean("direction_enabled", true).commit()
            }
        }
    }

    @Test
    fun invalidDirectionBackupCannotPartiallyRestore() {
        val home = seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes())).copy(version = 3)
        val rule = BackupDirectionRule(home, false, "genre:webtoon", 2, 5)
        val field = BackupBookField(home, false, "same", "comic_type", 1, 100)
        val mapping = BackupSetting("direction_strip", "int", "0")
        val invalid = listOf(
            backup.copy(directionRules = listOf(rule, rule)),
            backup.copy(directionRules = listOf(rule.copy(profile = 999))),
            backup.copy(directionRules = listOf(rule.copy(label = "artist:webtoon"))),
            backup.copy(directionRules = listOf(rule.copy(edited = Long.MAX_VALUE))),
            backup.copy(directionRules = listOf(rule.copy(edited = Long.MAX_VALUE - 1))),
            backup.copy(bookFields = listOf(field.copy(edited = Long.MAX_VALUE - 1))),
            backup.copy(bookFields = listOf(field, field)),
            backup.copy(bookFields = listOf(field.copy(value = 4))),
            backup.copy(settings = listOf(mapping, mapping)),
            backup.copy(settings = listOf(mapping.copy(value = "3"))),
            backup.copy(settings = listOf(mapping.copy(type = "string"))),
            backup.copy(settings = listOf(mapping.copy(value = "0".repeat(100_000) + "2"))),
        )
        for (bad in invalid) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { runBlocking { importer().restore(bad) } }
            assertTrue(runBlocking { target.miscDao().getAllServerProfiles().isEmpty() })
            assertTrue(dstSettings.all.isEmpty())
        }
    }

    @Test
    fun independentLayoutEditsAndResetsSurviveRemapAndRepeatRestore() {
        val home = seedSource()
        val key = com.lanraragi.reader.dao.BookKey(home, false, "same")
        val src = com.lanraragi.reader.dao.BookPreferences(source.miscDao())
        val dst = com.lanraragi.reader.dao.BookPreferences(target.miscDao())
        val field = "reading_direction"
        val scale = "page_scaling"
        runBlocking {
            target.miscDao().insertServerProfile(ServerProfile(name = "Other", url = "https://other.test"))
            assertTrue(src.edit(key, mapOf(field to 0, scale to 2), 10))
            assertTrue(src.edit(key.copy(tank = true), mapOf(field to 1), 10))
            assertEquals(mapOf(field to 0, scale to 2), src.read(key))
        }
        val initial = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        runBlocking {
            importer().restore(initial)
            val profile = target.miscDao().getAllServerProfiles().single { it.name == "Home" }
            val local = key.copy(profile = profile.id)
            assertTrue(dst.read(key).isEmpty())
            assertEquals(mapOf(field to 1), dst.read(local.copy(tank = true)))
            assertEquals(src.read(key), dst.read(local))
            assertTrue(dst.edit(local, mapOf(scale to 0, field to 2), 11))
            assertTrue(src.edit(key, mapOf(field to null), 10))
            val reset = BackupExporter(source, srcSettings, srcProgress).collect()
            repeat(2) {
                importer().restore(reset)
                importer().restore(initial)
                importer().restore(initial.copy(version = 1))
                assertEquals(mapOf(scale to 0), dst.read(local))
            }
            assertTrue(dst.edit(local, mapOf(field to 1), 10))
            importer().restore(reset)
            assertEquals(mapOf(field to 1, scale to 0), dst.read(local))
            target.miscDao().deleteServerProfile(profile)
            assertTrue(dst.read(local).isEmpty())
            assertFalse(dst.edit(local, mapOf(field to 1), 13))
            assertTrue(target.miscDao().allBookFields().isEmpty())
        }
    }

    @Test
    fun shelfRemapsProfilesAndMergesEditsWithoutRevivingDeletedItems() {
        val home = seedSource()
        runBlocking {
            target.miscDao().insertServerProfile(ServerProfile(name = "Other", url = "https://other.test"))
            val src = ShelfStore(source)
            val dst = ShelfStore(target)
            val books = listOf("a", "b", "c").map {
                com.lanraragi.reader.testArchive(it.repeat(40), it, serverProfileId = home, pagecount = 10)
            }
            val trip = src.create(home, "Trip")
            val later = ShelfStore.LATER
            src.add(home, later, books)
            src.add(home, trip, books)
            src.move(books.first(), 5, src.tick(), 0.4f)
            val initial = BackupCodec.read(ByteArrayInputStream(backupBytes()))
            importer().restore(initial)
            val mapped = target.miscDao().findProfileByUrl("http://10.0.0.2:3000")!!.id
            assertTrue(mapped != home)
            val local = dst.read(mapped)
            assertEquals(mapped, local.visible.single().archive.serverProfileId)
            assertEquals(0.4f, local.visible.single().fraction)
            assertEquals(books.map { it.arcid }, local.order(later))
            assertTrue(dst.read(home).books.isEmpty())
            dst.reorder(mapped, later, local.order(later).reversed())
            dst.remove(mapped, later, setOf(books[1].arcid))
            val extra = books.first().copy(arcid = "d".repeat(40))
            src.add(home, later, listOf(extra))
            src.removeQueue(home, trip)
            src.clear(home)
            val newer = BackupCodec.read(ByteArrayInputStream(backupBytes()))
            repeat(2) {
                importer().restore(newer)
                importer().restore(initial)
                importer().restore(initial.copy(version = 1))
                val merged = dst.read(mapped)
                assertTrue(merged.visible.isEmpty())
                assertFalse(merged.available(trip))
                assertEquals(listOf(books.first().arcid, books.last().arcid, extra.arcid), merged.order(later))
            }
            dst.add(mapped, later, listOf(books[1].copy(serverProfileId = mapped)))
            importer().restore(newer)
            assertEquals(books[1].arcid, dst.read(mapped).order(later).last())
        }
    }

    @Test
    fun queueNameCollisionAndDeletionTiesAreStableAcrossImports() {
        val home = seedSource()
        runBlocking {
            val src = ShelfStore(source)
            val dst = ShelfStore(target)
            val book = com.lanraragi.reader.testArchive("b".repeat(40), "Book", serverProfileId = home, pagecount = 10)
            val trip = src.create(home, "Weekend")
            src.add(home, trip, listOf(book))
            src.move(book, 4, src.tick())
            val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
            val local = target.miscDao().insertServerProfile(ServerProfile(name = "A", url = "http://10.0.0.2:3000"))
            val other = dst.create(local, "Weekend")
            repeat(2) { importer().restore(backup) }
            val before = dst.read(local)
            assertEquals("Weekend (2)", before.queues[trip]?.name)
            assertEquals("Weekend", before.queues[other]?.name)
            val saved = backup.shelves.getValue(home)
            val row = saved.queues.getValue(trip)
            val deletion = BackupQueue(row.name, row.edited, row.ordered, emptyList(), emptyMap(), row.added)
            val partial = BackupShelf(hides = mapOf(book.arcid to saved.books.single().activity), queues = mapOf(trip to deletion))
            importer().restore(backup.copy(shelves = mapOf(home to partial)))
            importer().restore(backup)
            val after = dst.read(local)
            assertTrue(after.visible.isEmpty())
            assertTrue(after.order(trip).isEmpty())
            assertEquals("Weekend", after.queues[other]?.name)
        }
    }

    @Test
    fun restoreReusesRetiredNamesAndAdvancesTheClock() {
        val home = seedSource()
        runBlocking {
            val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
            val local = target.miscDao().insertServerProfile(ServerProfile(name = "A", url = "http://10.0.0.2:3000"))
            val dst = ShelfStore(target)
            val old = dst.create(local, "Weekend")
            val replacement = "00000000-0000-0000-0000-000000000000"
            val future = dst.tick() + 86400000
            fun queue(name: String?) = BackupQueue(name, future, future, emptyList(), emptyMap(), emptyMap())
            val book = com.lanraragi.reader.testArchive("b".repeat(40), "Book", serverProfileId = home, pagecount = 10)
            val change = BackupShelf(
                books = listOf(BackupShelfBook(book, 2, null, future)),
                queues = mapOf(old to queue(null), replacement to queue(" Weekend ")),
            )
            repeat(2) { importer().restore(backup.copy(shelves = mapOf(home to change))) }
            assertEquals("Weekend", dst.read(local).queues[replacement]?.name)
            dst.clear(local)
            assertTrue(dst.read(local).visible.isEmpty())
            dst.move(book.copy(serverProfileId = local), 3, dst.tick())
            assertEquals(3, dst.read(local).visible.single().page)
        }
    }

    @Test
    fun deletedQueueCannotSmuggleOrphanedMembers() {
        val home = seedSource()
        runBlocking {
            val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
            val bad = BackupQueue(null, 50, 50, listOf("x"), mapOf("x" to 2L), emptyMap())
            val invalid = BackupShelf(queues = mapOf(java.util.UUID.randomUUID().toString() to bad))
            try {
                importer().restore(backup.copy(shelves = mapOf(home to invalid)))
                org.junit.Assert.fail()
            } catch (_: IllegalArgumentException) {
                assertTrue(target.miscDao().getAllServerProfiles().isEmpty())
            }
        }
    }

    @Test
    fun malformedQueueRollsBackNewProfile() {
        val home = seedSource()
        runBlocking {
            val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
            val bad = BackupQueue("", 0, 0, listOf("bad"), emptyMap(), emptyMap())
            try {
                importer().restore(backup.copy(shelves = mapOf(home to BackupShelf(queues = mapOf("later" to bad)))))
                org.junit.Assert.fail()
            } catch (_: IllegalArgumentException) {
                assertTrue(target.miscDao().getAllServerProfiles().isEmpty())
            }
        }
    }

    @Test
    fun invalidBookValuesRejectTheWholeRestoreBeforeProfileCreation() {
        val home = seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        runBlocking {
            val invalid = BackupBookField(home, false, "same", "reading_direction", 999, 100)
            try {
                importer().restore(backup.copy(bookFields = listOf(invalid)))
                org.junit.Assert.fail()
            } catch (_: IllegalArgumentException) {
                assertTrue(target.miscDao().getAllServerProfiles().isEmpty())
            }
        }
    }

    @Test
    fun firstRestoreKeepsTwoGroupsSharingOneVerifiedDownload() = assertSharedRestore(false)

    @Test
    fun firstRestoreRemapsVerifiedSharedCopyWithItsProfile() = assertSharedRestore(true)

    @Test
    fun firstRestoreRemapsStandaloneDownload() = assertSharedRestore(true, false)

    private fun assertSharedRestore(remap: Boolean, grouped: Boolean = true) {
        if (remap) runBlocking {
            target.miscDao().insertServerProfile(ServerProfile(name = "Extra", url = "https://extra.test"))
        }
        val home = seedSource()
        val root = java.io.File(ctx.cacheDir, "shared-restore-$remap-$grouped")
        val dir = root.resolve("Title").apply { mkdirs() }
        dir.resolve(".lrr.json").writeText("""{"arcid":"ondisk","serverProfileId":$home,"pagecount":1}""")
        dir.resolve("0001.jpg").writeBytes(byteArrayOf(-1, -40, -1, -32) + ByteArray(2048))
        runBlocking {
            val other = source.miscDao().insertServerProfile(ServerProfile(name = "Other", url = "https://other.test"))
            if (grouped) for (owner in listOf(home, other)) {
                source.tankDownloadGroupDao().upsert(TankDownloadGroup("TANK_same", owner, "Book", """["ondisk"]""", 1))
            }
        }
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        runBlocking {
            BackupImporter(target, dstSettings, dstProgress, DownloadRelinker.onDisk(),
                { android.net.Uri.fromFile(root).toString() }).restore(backup)
            assertEquals(if (grouped) 2 else 0, target.tankDownloadGroupDao().getAll().size)
            val local = target.miscDao().getAllServerProfiles().single { it.name == "Home" }.id
            assertEquals(remap, local != home)
            val located = BackupMerge.Relink(android.net.Uri.fromFile(root).toString(), "Title")
            assertEquals(true, DownloadRelinker.onDisk().verified(located, "ondisk", local))
        }
    }

    @Test
    fun backupCannotClaimAnUnverifiedLocalDownloadFromAnotherProfile() {
        val home = seedSource()
        runBlocking {
            source.tankDownloadGroupDao().upsert(TankDownloadGroup("TANK_other", home, "Other", """["gone"]""", 1))
            val local = target.miscDao().insertServerProfile(ServerProfile(name = "Local", url = "https://local.test"))
            target.archiveLocalStateDao().insertNew(
                ArchiveLocalState("gone", serverProfileId = local, archiveJson = "{}", downloadState = DownloadState.FINISH,
                    downloadRootUri = "file:///new")
            )
        }
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        runBlocking {
            importer().restore(backup)
            assertEquals(0, target.tankDownloadGroupDao().getAll().size)
            target.downloadDao().insertDirname(com.lanraragi.reader.dao.DownloadDirname("gone", "Wrong"))
            BackupImporter(target, dstSettings, dstProgress, DownloadRelinker { listOf("Wrong" to "gone") },
                { "file:///new" }).restore(backup)
            assertEquals(0, target.tankDownloadGroupDao().getAll().size)
        }
    }

    @Test
    fun sameTankIdSurvivesProfileRemapRepeatedImportAndLegacyInput() {
        val home = seedSource()
        runBlocking {
            val other = source.miscDao().insertServerProfile(ServerProfile(name = "Other", url = "https://other.test"))
            target.miscDao().insertServerProfile(ServerProfile(name = "Unrelated", url = "https://unrelated.test"))
            val groups = source.tankDownloadGroupDao()
            groups.upsert(TankDownloadGroup("TANK_same", home, "Home", """["ondisk"]""", 10))
            groups.upsert(TankDownloadGroup("TANK_same", other, "Other", """["two"]""", 11))
            source.archiveLocalStateDao().insertNew(
                ArchiveLocalState(
                    arcid = "two", serverProfileId = other, archiveJson = "{}",
                    downloadState = DownloadState.FINISH, downloadRootUri = "file:///old",
                )
            )
        }
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        assertEquals(2, backup.version)
        val legacy = ByteArrayOutputStream().also {
            BackupCodec.write(backup.copy(version = 1, tankGroups = backup.tankGroups.filter { it.profileId == home }), it)
        }
        val importer = BackupImporter(
            target, dstSettings, dstProgress,
            relinker = DownloadRelinker { listOf("One" to "ondisk", "Two" to "two") },
            currentRootUri = { "file:///new" },
        )
        runBlocking {
            importer.restore(BackupCodec.read(ByteArrayInputStream(legacy.toByteArray())))
            assertEquals("Home", target.tankDownloadGroupDao().getAll().single().name)
            repeat(2) { importer.restore(backup) }
            val names = target.miscDao().getAllServerProfiles().associate { it.id to it.name }
            val groups = target.tankDownloadGroupDao().getAll()
            assertEquals(2, groups.size)
            assertEquals(setOf("Home", "Other"), groups.map { names[it.serverProfileId] }.toSet())
            for (group in groups) assertEquals(names[group.serverProfileId], group.name)
        }
    }

    @Test
    fun a_backup_restores_into_an_empty_device() {
        seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        val result = runBlocking { importer().restore(backup) }

        assertEquals(1, result.profilesAdded)
        assertEquals(1, result.downloadsRelinked)
        assertEquals(1, result.downloadsSkipped)
        runBlocking {
            val profile = target.miscDao().getAllServerProfiles().single()
            assertEquals("http://10.0.0.2:3000", profile.url)
            assertEquals(false, profile.isActive)
            val dao = target.archiveLocalStateDao()
            assertEquals(100L, dao.loadByArcidAndProfile("read", profile.id)?.historyTime)
            assertEquals(50L, dao.loadByArcidAndProfile("fav", profile.id)?.favoriteTime)
            val relinked = dao.loadByArcidAndProfile("ondisk", profile.id)!!
            assertEquals(DownloadState.FINISH, relinked.downloadState)
            assertEquals("file:///new", relinked.downloadRootUri)
            assertEquals("Title", target.downloadDao().loadDirname("ondisk")?.dirname)
            assertNull("a download without files is not restored", dao.loadByArcidAndProfile("gone", profile.id))
            assertEquals(9L, target.browsingDao().getAllSearchHistory().single().lastUsed)
            assertEquals(30L, target.statsDao().getAllDailyAggregates().single().pagesRead)
        }
        assertEquals(2, dstSettings.getInt("theme", 0))
        assertTrue("the download location never travels", !dstSettings.contains("image_path"))
        val restored = runBlocking { target.miscDao().getAllServerProfiles().single().id }
        assertEquals(7, dstProgress.getInt("$restored:read", 0))
        assertEquals(3, dstProgress.getInt("$restored:old", 0))
    }

    @Test
    fun the_scroll_position_travels_with_its_page() {
        seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        runBlocking { importer().restore(backup) }
        val restored = runBlocking {
            val profile = target.miscDao().getAllServerProfiles().single()
            target.archiveLocalStateDao().loadByArcidAndProfile("read", profile.id)!!
        }
        assertEquals(0.4f, restored.historyScrollFraction)
        assertEquals(6, restored.historyScrollPage)
    }

    @Test
    fun a_backup_from_before_v33_restores_its_fraction_with_no_page() {
        seedSource()
        val text = backupBytes().decodeToString()
        val old = text.replace(",\"historyScrollPage\":6", "")
        assertTrue("the page was in the file", old != text)
        val backup = BackupCodec.read(ByteArrayInputStream(old.encodeToByteArray()))
        runBlocking { importer().restore(backup) }
        val restored = runBlocking {
            val profile = target.miscDao().getAllServerProfiles().single()
            target.archiveLocalStateDao().loadByArcidAndProfile("read", profile.id)!!
        }
        assertEquals(0.4f, restored.historyScrollFraction)
        assertNull(restored.historyScrollPage)
    }

    /**
     * Audit 2026-12-18 T-23: download labels, tank groups and quick searches
     * are three of the collections a backup holds, and no test seeded one.
     */
    @Test
    fun labels_tank_groups_and_quick_searches_come_back_once() {
        val home = seedSource()
        runBlocking {
            source.downloadDao().insertLabel(DownloadLabel().apply { label = "Later"; time = 11 })
            source.archiveLocalStateDao().insertNew(
                ArchiveLocalState(
                    arcid = "vol1", serverProfileId = home, archiveJson = "{}",
                    downloadState = DownloadState.FINISH, downloadRootUri = "file:///old", downloadTankId = "TANK_kept",
                )
            )
            val groups = source.tankDownloadGroupDao()
            groups.upsert(TankDownloadGroup("TANK_kept", home, "Series", """["vol1","vol2"]""", 21))
            // None of its members is a download on the target device.
            groups.upsert(TankDownloadGroup("TANK_empty", home, "Unread", """["x"]""", 22))
            source.browsingDao().insertQuickSearch(
                QuickSearch().apply {
                    name = "Long ones"; mode = 1; category = 2; keyword = "artist:a"; categoryId = "SET_1"
                    categoryName = "Shelf"; advanceSearch = 3; minRating = 4; pageFrom = 50; pageTo = 300; time = 31
                }
            )
        }
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        val importer = BackupImporter(
            target, dstSettings, dstProgress,
            relinker = DownloadRelinker { listOf("Volume 1" to "vol1") },
            currentRootUri = { "file:///new" },
        )

        runBlocking { importer.restore(backup) }
        // A second restore of the same file must not double any of them.
        runBlocking { importer.restore(backup) }

        runBlocking {
            val restored = target.miscDao().getAllServerProfiles().single().id
            assertEquals(listOf("Later" to 11L), target.downloadDao().getAllDownloadLabels().map { it.label to it.time })
            assertEquals(
                listOf(TankDownloadGroup("TANK_kept", restored, "Series", """["vol1","vol2"]""", 21)),
                target.tankDownloadGroupDao().getAll(),
            )
            val search = target.browsingDao().getAllQuickSearch().single()
            assertEquals(
                BackupQuickSearch("Long ones", 1, 2, "artist:a", "SET_1", "Shelf", 3, 4, 50, 300, 31),
                BackupQuickSearch(
                    search.name, search.mode, search.category, search.keyword, search.categoryId, search.categoryName,
                    search.advanceSearch, search.minRating, search.pageFrom, search.pageTo, search.time,
                ),
            )
        }
    }

    /** Audit 2026-11-30 F-06: a backup file does not carry cleartext consent to a WAN address. */
    @Test
    fun cleartext_consent_is_restored_only_for_lan_addresses() {
        runBlocking {
            val misc = source.miscDao()
            misc.insertServerProfile(ServerProfile(name = "Lan", url = "http://10.0.0.2:3000", allowCleartext = true))
            misc.insertServerProfile(ServerProfile(name = "Wan", url = "http://lrr.example.com:3000", allowCleartext = true))
        }
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))

        runBlocking { importer().restore(backup) }

        val restored = runBlocking { target.miscDao().getAllServerProfiles() }.associate { it.name to it.allowCleartext }
        assertEquals(mapOf("Lan" to true, "Wan" to false), restored)
    }

    /**
     * A restored profile is marked "no key yet" in the restore's own
     * transaction: a process death right after the commit must not leave a
     * profile without that entry (the boot check would then ask for a key).
     */
    @Test
    fun restored_profiles_are_marked_keyless_inside_the_transaction() {
        seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        val marks = mutableListOf<Pair<Long, Boolean>>()
        val importer = BackupImporter(
            target, dstSettings, dstProgress,
            relinker = DownloadRelinker { emptyList() },
            currentRootUri = { null },
            markKeyless = { id -> marks += id to target.inTransaction() },
        )

        runBlocking { importer.restore(backup) }

        val restored = runBlocking { target.miscDao().getAllServerProfiles().single().id }
        assertEquals(listOf(restored to true), marks)
    }

    @Test
    fun restoring_merges_with_local_data_and_is_idempotent() {
        seedSource()
        val local = runBlocking {
            val id = target.miscDao().insertServerProfile(
                ServerProfile(name = "Mine", url = "http://10.0.0.2:3000/", isActive = true)
            )
            target.archiveLocalStateDao().insertNew(
                ArchiveLocalState(arcid = "read", serverProfileId = id, archiveJson = """{"t":"local"}""", historyTime = 300)
            )
            target.statsDao().insertDailyAggregateIfAbsent(
                DailyReadingAggregate().apply { epochDay = 1; serverProfileId = id; pagesRead = 40; completed = 0 }
            )
            id
        }
        dstProgress.edit().putInt("$local:read", 9).putLong("$local:read_ts", 500L).commit()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))

        runBlocking { importer().restore(backup) }
        runBlocking { importer().restore(backup) }

        runBlocking {
            val profiles = target.miscDao().getAllServerProfiles()
            assertEquals("the same server is matched, not added", 1, profiles.size)
            assertEquals("Mine", profiles.single().name)
            assertTrue(profiles.single().isActive)
            val read = target.archiveLocalStateDao().loadByArcidAndProfile("read", local)!!
            assertEquals("the newer local history stays", 300L, read.historyTime)
            assertEquals("""{"t":"local"}""", read.archiveJson)
            val day = target.statsDao().getAllDailyAggregates().single()
            assertEquals("larger count, never summed", 40L, day.pagesRead)
            assertEquals(1, day.completed)
            assertEquals(1, target.browsingDao().getAllSearchHistory().size)
        }
        assertEquals("the newer local progress stays", 9, dstProgress.getInt("$local:read", 0))
    }

    @Test
    fun a_restored_profile_reads_as_keyless_not_as_a_lost_key() {
        SecureCredentialStore.initializeForTesting(prefs("auth_secure"))
        try {
            seedSource()
            val mine = runBlocking {
                target.miscDao().insertServerProfile(ServerProfile(name = "Mine", url = "https://mine.example"))
            }
            ServerSession.setApiKeyForProfile(mine, "secret")
            val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))

            runBlocking { importer().restore(backup) }

            val profiles = runBlocking { target.miscDao().getAllServerProfiles() }
            val restored = profiles.single { it.id != mine }.id
            // The boot check of LRReaderApplication, run on the next launch.
            ServerSession.markReauthIfProfilesUnprotected(profiles.map { it.id })
            assertFalse("a restore must not ask for reauthentication", ServerSession.isNeedsReauthentication())
            assertNull("no key is sent for the restored server", ServerSession.getApiKeyForProfile(restored))
            assertEquals("a local key is untouched", "secret", ServerSession.getApiKeyForProfile(mine))
        } finally {
            SecureCredentialStore.clear()
        }
    }

    @Test
    fun a_download_kept_under_another_local_profile_is_left_alone() {
        seedSource()
        val other = runBlocking {
            val id = target.miscDao().insertServerProfile(ServerProfile(name = "Other", url = "https://other.example"))
            target.archiveLocalStateDao().insertNew(
                ArchiveLocalState(
                    arcid = "ondisk", serverProfileId = id, archiveJson = "{}",
                    downloadState = DownloadState.FINISH, downloadRootUri = "file:///mine",
                )
            )
            id
        }
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))

        val result = runBlocking { importer().restore(backup) }

        assertEquals(0, result.downloadsRelinked)
        runBlocking {
            val downloads = target.archiveLocalStateDao().getAllDownloads()
            assertEquals("one download row per arcid", 1, downloads.size)
            assertEquals(other, downloads.single().serverProfileId)
            assertEquals("file:///mine", downloads.single().downloadRootUri)
        }
    }

    /**
     * Audit 2026-10-06f REL-01: rows written before multi-server support keep
     * profile id 0 (= the active server). No backup profile has that id, so the
     * restore used to drop them without a count.
     */
    @Test
    fun legacy_rows_go_to_the_backups_active_server() {
        seedSource()
        runBlocking {
            source.archiveLocalStateDao().insertNew(
                ArchiveLocalState(arcid = "legacy", serverProfileId = 0L, archiveJson = "{}", historyTime = 70, favoriteTime = 60)
            )
            source.browsingDao().upsertSearchHistory(
                SearchHistoryEntry().apply { query = "old"; serverProfileId = 0L; lastUsed = 5 }
            )
            source.statsDao().insertDailyAggregateIfAbsent(
                DailyReadingAggregate().apply { epochDay = 2; serverProfileId = 0L; pagesRead = 12; completed = 0 }
            )
        }
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))

        runBlocking { importer().restore(backup) }

        runBlocking {
            val restored = target.miscDao().getAllServerProfiles().single().id
            val legacy = target.archiveLocalStateDao().loadByArcidAndProfile("legacy", restored)
            assertEquals(70L, legacy?.historyTime)
            assertEquals(60L, legacy?.favoriteTime)
            val old = target.browsingDao().getAllSearchHistory().single { it.query == "old" }
            assertEquals(5L, old.lastUsed)
            assertEquals(restored, old.serverProfileId)
            val day = target.statsDao().getAllDailyAggregates().single { it.epochDay == 2L }
            assertEquals(12L, day.pagesRead)
            assertEquals(restored, day.serverProfileId)
        }
    }

    @Test(expected = BackupFormatException::class)
    fun another_json_file_is_refused() {
        BackupCodec.read(ByteArrayInputStream("""{"format":"something-else"}""".toByteArray()))
    }

    /**
     * Audit 2026-12-18 D-G2: the restore screen catches only IOException, so a
     * file that is not JSON, or a backup cut short by a failed copy, has to
     * come out of the codec as the "not a backup" IOException and nothing else.
     */
    @Test
    fun a_file_that_is_not_json_or_was_cut_short_is_refused_as_not_a_backup() {
        seedSource()
        val whole = backupBytes()
        val files = mapOf(
            "empty" to ByteArray(0),
            "zip" to byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00),
            "text" to "not a backup".toByteArray(),
            "truncated" to whole.copyOf(whole.size / 2),
            "wrong value type" to """{"format":"lrreader-backup","archives":7}""".toByteArray(),
        )
        for ((name, bytes) in files) {
            try {
                BackupCodec.read(ByteArrayInputStream(bytes))
                org.junit.Assert.fail("$name was accepted")
            } catch (e: BackupFormatException) {
                assertEquals(name, "Not a backup file", e.message)
            }
        }
    }

    @Test
    fun a_file_over_the_cap_is_refused_without_reading_it_whole() {
        // A wrongly picked video or archive must not be pulled into memory (SCAL-03).
        var served = 0L
        val big = object : java.io.InputStream() {
            override fun read(): Int = if (served++ < BIG_FILE_BYTES) ' '.code else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served >= BIG_FILE_BYTES) return -1
                val n = minOf(len.toLong(), BIG_FILE_BYTES - served).toInt()
                b.fill(' '.code.toByte(), off, off + n)
                served += n
                return n
            }
        }
        try {
            BackupCodec.read(big, maxBytes = 1024)
            org.junit.Assert.fail("an oversized file must be refused")
        } catch (e: BackupFormatException) {
            assertTrue("read $served bytes", served < BIG_FILE_BYTES / 4)
        }
    }

    @Test(expected = BackupFormatException::class)
    fun a_backup_from_a_newer_app_is_refused() {
        BackupCodec.read(ByteArrayInputStream("""{"format":"lrreader-backup","version":99}""".toByteArray()))
    }

    private companion object {
        const val BIG_FILE_BYTES = 8L * 1024 * 1024
    }

    /**
     * Audit 2026-12-18 review: the database part is one transaction, so a
     * failure inside it leaves the device as it was ("nothing was changed").
     */
    @Test
    fun a_restore_that_fails_inside_the_transaction_changes_nothing() {
        seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        val failing = BackupImporter(
            target, dstSettings, dstProgress, DownloadRelinker { emptyList() }, { null },
            // The last step inside the transaction.
            markKeyless = { throw IllegalStateException("key store broken (test)") },
        )

        val failure = runCatching { runBlocking { failing.restore(backup) } }.exceptionOrNull()

        assertEquals(IllegalStateException::class.java, failure?.javaClass)
        runBlocking {
            assertEquals(emptyList<ServerProfile>(), target.miscDao().getAllServerProfiles())
            assertEquals(emptyList<ArchiveLocalState>(), target.archiveLocalStateDao().getAllRows())
        }
        assertTrue(dstSettings.all.isEmpty() && dstProgress.all.isEmpty())
    }

    /**
     * The two preference files are written after the commit. A failure there
     * must say that the rows are on the device, with their counts, so the
     * caller can finish like a restore instead of reporting "nothing changed".
     */
    @Test
    fun a_restore_that_fails_after_the_commit_says_what_is_already_on_the_device() {
        seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        val unreadable = object : SharedPreferences by dstProgress {
            override fun getAll(): MutableMap<String, *> = throw IllegalStateException("progress file broken (test)")
        }
        val failing = BackupImporter(target, dstSettings, unreadable, DownloadRelinker { emptyList() }, { null })

        val failure = runCatching { runBlocking { failing.restore(backup) } }.exceptionOrNull()

        val committed = failure as BackupImporter.CommittedRestoreException
        assertEquals("progress file broken (test)", committed.cause?.message)
        assertEquals(1, committed.result.profilesAdded)
        assertEquals(2, committed.result.archivesRestored)
        runBlocking { assertEquals(1, target.miscDao().getAllServerProfiles().size) }
    }

    /** An Error after the commit (out of memory copying a large progress file) is no different. */
    @Test
    fun a_restore_that_dies_with_an_error_after_the_commit_still_says_it_is_committed() {
        seedSource()
        val backup = BackupCodec.read(ByteArrayInputStream(backupBytes()))
        val tooLarge = object : SharedPreferences by dstProgress {
            override fun getAll(): MutableMap<String, *> = throw OutOfMemoryError("progress file too large (test)")
        }
        val failing = BackupImporter(target, dstSettings, tooLarge, DownloadRelinker { emptyList() }, { null })

        val failure = runCatching { runBlocking { failing.restore(backup) } }.exceptionOrNull()

        val committed = failure as BackupImporter.CommittedRestoreException
        assertEquals("progress file too large (test)", committed.cause?.message)
        assertEquals(2, committed.result.archivesRestored)
    }
}
