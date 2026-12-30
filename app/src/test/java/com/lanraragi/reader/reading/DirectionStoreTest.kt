package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.inMemoryAppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DirectionStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var store: DirectionStore
    private val home = ServerProfile(1, "Home", "https://home/")
    private val key = BookKey(1, false, "a")
    private val source = DirectionSourceKey(key, "origin-generation", 100)
    private val pages = listOf(BodyPage(25, 900, 4500), BodyPage(50, 900, 3150))

    @Before
    fun setUp() {
        db = inMemoryAppDatabase(context, inlineExecutors = false)
        store = DirectionStore(db)
        runBlocking {
            db.miscDao().insertServerProfile(home)
            db.miscDao().insertServerProfile(home.copy(id = 2, url = "https://work/"))
        }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun onlyMatchingSourceCanReadAndDelayedWritersCannotRepopulateClearedData() = runBlocking {
        val token = store.begin(source)
        assertTrue(store.publish(token, pages.take(1)))
        assertTrue(store.publish(token, pages.takeLast(1)))
        assertEquals(ComicType.STRIP, store.read(source)?.result?.type)
        assertNull(store.read(source.copy(key = key.copy(profile = 2))))
        assertNull(store.read(source.copy(key = key.copy(tank = true))))
        assertNull(store.read(source.copy(total = 101)))
        assertNull(store.read(source.copy(stamp = "other")))
        store.clear()
        assertNull(store.read(source))
        assertFalse(store.publish(token, pages))
    }

    @Test
    fun contentReplacementAndDeletionFenceOldJobs() = runBlocking {
        val token = store.begin(source)
        assertTrue(store.publish(token, pages))
        val next = source.copy(stamp = "new")
        val replacement = store.begin(next)
        assertFalse(store.publish(token, pages))
        assertTrue(store.publish(replacement, pages))
        assertFalse(store.publish(replacement, emptyList()))
        assertEquals(2, store.read(next)?.pages?.size)
        store.remove(key)
        assertFalse(store.publish(replacement, pages))
        val again = store.begin(next)
        db.miscDao().deleteServerProfile(home)
        assertFalse(store.publish(again, pages))
        assertNull(store.read(next))
    }

    @Test
    fun evidenceIsBoundedAndOlderScoringVersionsAreRecomputed() = runBlocking {
        val token = store.begin(source)
        val all = (0..99).map { BodyPage(it, 1000, 4500) }
        assertTrue(store.publish(token, all))
        assertEquals(12, store.read(source)?.pages?.size)
        val raw = db.openHelper.writableDatabase
        raw.execSQL("UPDATE DIRECTION_CACHE SET version=0, trusted=1")
        assertEquals(ComicType.STRIP, store.read(source)?.result?.type)
        raw.execSQL("UPDATE DIRECTION_CACHE SET samples=X'11'")
        assertNull(store.read(source))
        assertTrue(store.publish(token, pages))
        assertFalse(store.publish(token, pages))
        raw.execSQL(
            """WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<19999)
               INSERT INTO DIRECTION_CACHE SELECT 1,0,'temp'||x,'old',1,10,0,x,X'00' FROM n"""
        )
        val next = store.begin(source.copy(key = key.copy(book = "next")))
        assertTrue(store.publish(next, pages))
        assertTrue(db.miscDao().directionCount() in 19872..20000)
        assertEquals(ComicType.STRIP, store.read(source)?.result?.type)
    }

    @Test
    fun delayedBeginDoesNotEraseCurrentSourceOrInvalidateAnotherBook() = runBlocking {
        val other = store.begin(source.copy(key = key.copy(book = "b")))
        val old = store.begin(source)
        assertEquals(0, db.miscDao().directionCount())
        assertTrue(store.publish(old, pages))
        val changed = source.copy(stamp = "new")
        val replacement = store.begin(changed)
        assertTrue(store.publish(replacement, pages))
        val stale = store.begin(source)
        assertFalse(store.publish(stale, pages))
        assertEquals(ComicType.STRIP, store.read(changed)?.result?.type)
        store.remove(key)
        assertTrue(store.publish(other, pages))
    }

    @Test
    fun capturesOfSuccessiveRevisionsAlwaysAdvance() {
        var prior = source
        repeat(10000) {
            val next = source.copy(stamp = "revision-$it")
            assertTrue(next.captured > prior.captured)
            prior = next
        }
    }

    @Test
    fun renewedSourceWinsOverAnOlderDelayedChange() = runBlocking {
        val first = store.begin(source)
        val intermediate = source.copy(stamp = "intermediate")
        val renewed = store.begin(source.copy())
        val delayed = store.begin(intermediate)
        assertFalse(store.publish(delayed, pages))
        assertTrue(store.publish(renewed, pages.take(1)))
        assertTrue(store.publish(first, pages.takeLast(1)))
    }

    @Test
    fun refreshingAnOldLeaseDoesNotCancelUnrelatedNewWorkAfterRestore() = runBlocking {
        store.begin(source)
        db.miscDao().fenceDirectionJobs()
        val fresh = store.begin(source.copy(key = key.copy(book = "new")))
        store.begin(source)
        assertTrue(store.publish(fresh, pages))
    }

    @Test
    fun localLaunchUsesVerifiedBodiesAndOnlineNeverExtractsFiles() = runBlocking {
        val folder = org.junit.rules.TemporaryFolder()
        folder.create()
        val io = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
        try {
            val gif = "GIF89a".toByteArray() + byteArrayOf(100, 0, -12, 1, 0, 0, 0)
            repeat(9) { folder.newFile("000${it + 1}.gif").writeBytes(gif) }
            val directions = ReadingDirections(db, io, { home.url }, { true })
            val book = DirectionRequest(key, 1, home.url, com.lanraragi.reader.testArchive("a", pagecount = 9), folder.root.path)
            assertEquals(ComicType.STRIP, directions.evidence(book).geometry)
            val files = DirImageFiles.listSorted(com.lanraragi.reader.storage.StorageFile(folder.root))!!
            val local = DirectionInputs.local(key, home.url, 0, files, 9)
            store.remove(key)
            assertEquals(ComicType.STRIP, directions.redetect(book.copy(origin = "")).geometry)
            assertNotNull(store.read(local.source))
            val remote = book.copy(directory = null)
            assertNull(directions.evidence(remote).geometry)
            val names = Array(9) { "page$it" }
            com.lanraragi.reader.client.api.LrrFileListCache.put(home.url, "1:0:${key.book}", names)
            val online = DirectionInputs.remote(key, home.url, 0, names)
            // Include a body observation past the five-page introduction guard.
            assertTrue(store.publish(store.begin(online), listOf(BodyPage(2, 2, 8), BodyPage(6, 2, 8))))
            assertEquals(ComicType.STRIP, store.read(online)?.result?.type)
            assertEquals(ComicType.STRIP, directions.evidence(remote).geometry)
            assertNull(directions.evidence(remote.copy(origin = "https://changed")).geometry)
        } finally {
            io.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            folder.delete()
        }
    }

    @Test
    fun bookBindingRestoresTheOriginalChoiceAndRejectsUnrelatedState() = runBlocking {
        val books = com.lanraragi.reader.dao.BookPreferences(db.miscDao())
        val base = ReaderLayout(1, 0, 0, 0, false, false, false)
        val auto = ComicDirection(true, 1, 1, 2)
        val launch = DirectionLaunch(this, { 0L }) { DirectionEvidence() }
        val raw = com.lanraragi.reader.testArchive("a", tags = mapOf("misc" to listOf("webtoon")))
        val request = DirectionRequest(key, 99, "home", raw, null)
        val scope = this
        suspend fun reader(open: DirectionRequest, saved: android.os.Bundle?) =
            com.lanraragi.reader.ui.reader.ReaderBookSettings(key, books, context, scope).apply {
                load()
                bindDirection(open, launch, auto, saved)
            }
        val first = reader(request, null)
        assertEquals(2, first.resolve(base).direction)
        first.applyFields(mapOf("reading_direction" to 0, "comic_mute" to 1))
        assertTrue(first.directionSession!!.muted)
        first.applyFields(mapOf("reading_direction" to null, "comic_mute" to 0))
        assertFalse(first.directionSession!!.muted)
        assertEquals(2, first.resolve(base).direction)
        val saved = first.directionSession!!.save()
        val noTag = request.copy(archive = raw.copy(tags = emptyMap()))
        launch.invalidate()
        assertEquals(2, reader(noTag, saved).resolve(base).direction)
        assertEquals(1, reader(noTag.copy(token = 100), saved).resolve(base).direction)
        books.edit(key, mapOf("reading_direction" to 0))
        assertEquals(0, reader(request, saved).resolve(base).direction)
        val pinned = reader(request, null)
        assertEquals(0, pinned.resolve(base).direction)
        pinned.applyFields(mapOf("reading_direction" to null))
        books.edit(key, mapOf("reading_direction" to null))
        assertEquals(2, pinned.resolve(base).direction)
        assertEquals(2, reader(request, pinned.directionSession?.save()).resolve(base).direction)
    }

    @Test
    fun coldProfileCanRecoverItsOriginButMissingOwnersAndExpiredLookupsCannot() = kotlinx.coroutines.test.runTest {
        // Virtual time makes the 8 ms deadline independent of CI load.
        val inline = inMemoryAppDatabase(context)
        try {
            inline.miscDao().insertServerProfile(home)
            val directions = ReadingDirections(inline, this, { null }, { false })
            assertEquals(home.url, directions.request(key, null, null).origin)
            assertTrue(directions.request(key, null, null, lookup = ReadingDirections.Lookup.SKIP).origin.isEmpty())
            assertTrue(directions.request(key, null, null, deadline = 0).origin.isEmpty())
            assertEquals(home.url, directions.request(key, null, null, deadline = 0, lookup = ReadingDirections.Lookup.RESTORE).origin)
            val deleted = ReadingDirections(inline, this, { "" }, { false })
            assertTrue(deleted.request(key, null, null).origin.isEmpty())
        } finally {
            inline.close()
        }
    }


    @Test fun exactTagsAndVerifiedCategoriesStayIsolatedAcrossProfiles() = runBlocking {
        val index = DirectionRuleIndex(db)
        val category = com.lanraragi.reader.domain.Category("cat", "same", listOf("a"), null, false)
        index.edit(home.id, false, " Format:test_label ", 1, null)
        val duplicate = runCatching { index.edit(home.id, false, "format:test label", 2, null) }
        assertTrue(duplicate.isFailure)
        assertTrue(runCatching { index.edit(home.id, false, "artist:x", 2, null) }.isFailure)
        index.edit(home.id, true, "cat", 2, null)
        suspend fun pick(owner: Long = 1) = index.input(key.copy(profile = owner), null).run {
            rules.match(categories, "format:test label")?.first
        }
        assertEquals(ComicType.ORDINARY, pick())
        index.update(home.id, listOf(category)) { error("Static") }
        assertEquals(ComicType.STRIP, pick())
        assertNull(pick(2))
        val isolated = index.input(key.copy(profile = 2), null)
        assertEquals(DirectionSource.BUILT_IN, isolated.rules.match(isolated.categories, "format:long strip")?.second)
        index.update(home.id, emptyList()) { error("Deleted") }
        assertEquals(ComicType.ORDINARY, pick())
        val tag = index.list(home.id).first { !it.category }
        index.edit(home.id, false, tag.label, null, tag.edited)
        assertNull(pick())
        assertTrue(runCatching { index.edit(home.id, false, tag.label, 1, tag.edited) }.isFailure)
    }

    @Test fun dynamicGenerationSurvivesFailuresAndDoesNotSurviveCategoryReplacement() = runBlocking {
        val index = DirectionRuleIndex(db)
        val category = com.lanraragi.reader.domain.Category("cat", "same", emptyList(), "x", false)
        index.edit(1, true, "cat", 2, null)
        val removed = com.lanraragi.reader.domain.Category("deleted", "old", listOf("a"), null, false)
        index.edit(1, true, "deleted", 1, null)
        index.update(1, listOf(category, removed)) { setOf("a", "b") }
        assertEquals(setOf("cat", "deleted"), index.input(key, null).categories)
        assertTrue(runCatching { index.update(1, listOf(category)) { error("page 2 failed") } }.isFailure)
        assertEquals(setOf("cat"), index.input(key, null).categories)
        index.forget(1)
        index.update(1, listOf(category)) { index.forget(1); setOf("a") }
        assertNull(index.size(1, "cat"))
        val other = com.lanraragi.reader.domain.Category("other", "same", emptyList(), "x", false)
        index.update(1, listOf(other)) { error("No rule") }
        assertTrue(index.input(key, null).categories.isEmpty())
    }


    @Test fun memberVotesAreDistinctVerifiedCurrentAndAtLeastThreeQuarters() = runBlocking {
        val seed = TankSessionSeed("t", "", home.id, listOf("a", "a", "b", "c", "d").map { TankMemberSeed(it, "", 100) })
        val tank = BookKey(home.id, true, "t")
        val registry = ReadingDirections(db, this, { home.url }, { true })
        val open = DirectionRequest(tank, 50, home.url, null, null, seed)
        suspend fun vote(id: String, pages: List<BodyPage>) {
            val source = DirectionInputs.remote(key.copy(book = id), home.url, 0, Array(100) { "p$it" })
            assertTrue(store.publish(store.begin(source), pages))
        }
        vote("a", pages)
        assertNull(registry.evidence(open).geometry)
        vote("b", pages)
        assertEquals(ComicType.STRIP, registry.evidence(open).geometry)
        assertNull(registry.evidence(open.copy(origin = "changed")).geometry)
        val ordinary = (1..11).map { BodyPage(it * 8, 900, if (it % 3 == 0) 600 else 1200) }
        vote("c", ordinary)
        assertNull(registry.evidence(open).geometry)
        vote("d", pages)
        assertEquals(ComicType.STRIP, registry.evidence(open).geometry)
        val replacement = TankSessionSeed("t", "", home.id, listOf(TankMemberSeed("a", "", 99)))
        assertNull(registry.evidence(open.copy(tank = replacement)).geometry)
    }
    @Test fun sixthRegionCanDecideWithEarlierSessionEvidenceBeforeNextCheckpoint() = runBlocking {
        val registry = ReadingDirections(db, this, { home.url }, { true })
        val paths = Array(100) { "p$it" }
        val open = DirectionRequest(key, 1, home.url, null, null)
        val source = DirectionInputs.remote(key, home.url, 0, paths)
        val file = java.io.File.createTempFile("strip", ".gif")
        try {
            val tall = "GIF89a".toByteArray() + byteArrayOf(100, 0, -12, 1, 0, 0, 0)
            file.writeBytes(tall)
            val initial = registry.Natural(open)
            for (index in listOf(1, 3)) initial.page(paths, index, file)
            val next = registry.Natural(open.copy(token = 2))
            file.writeBytes("GIF89a".toByteArray() + byteArrayOf(100, 0, -106, 0, 0, 0, 0))
            for (index in listOf(6, 16)) next.page(paths, index, file)
            file.writeBytes(tall)
            for (index in listOf(26, 36, 46)) next.page(paths, index, file)
            assertNull(registry.store.read(source)?.result?.type)
            next.page(paths, 56, file)
            assertEquals(ComicType.STRIP, registry.store.read(source)?.result?.type)
        } finally {
            file.delete()
        }
    }

    @Test fun warmEvidenceIsRetiredOnPurgeAndBookRemoval() = runBlocking {
        val key = key.copy(book = "purge")
        val paths = Array(100) { "p$it" }
        val request = DirectionRequest(key, 1, home.url, null, null)
        val cache = com.lanraragi.reader.client.api.LrrFileListCache
        cache.put(home.url, cache.scope(key.book, key.profile, 0), paths)
        val source = DirectionInputs.remote(key, home.url, 0, paths)
        assertTrue(store.publish(store.begin(source), pages))
        store.read(source, paths)
        assertEquals(ComicType.STRIP, store.trusted(request))
        assertFalse(store.publish(store.begin(source), pages))
        assertEquals(ComicType.STRIP, store.trusted(request))
        store.invalidate()
        assertNull(store.trusted(request))
        store.read(source, paths)
        assertEquals(ComicType.STRIP, store.trusted(request))
        store.remove(key)
        assertNull(store.trusted(request))
    }

    @Test fun learnedStripSurvivesExpiredReopenOnlyForTheSamePageList() = runBlocking {
        val key = key.copy(book = "long-untagged")
        val registry = ReadingDirections(db, this, { home.url }, { true })
        val paths = Array(1954) { "p$it" }
        val open = DirectionRequest(key, 1, home.url, null, null, deadline = 0)
        val cache = com.lanraragi.reader.client.api.LrrFileListCache
        val scope = cache.scope(key.book, key.profile, 0)
        cache.put(home.url, scope, paths)
        val file = java.io.File.createTempFile("strip", ".gif")
        try {
            file.writeBytes("GIF89a".toByteArray() + byteArrayOf(100, 0, -12, 1, 0, 0, 0))
            val natural = registry.Natural(open)
            for (index in listOf(1, 3, 6, 977)) natural.page(paths, index, file)
            val mapping = ComicDirection(true, 0, 1, 2)
            suspend fun reopen(id: Long) = registry.launch.decide(open.copy(token = id), mapping, emptyMap()).source
            assertEquals(DirectionSource.GEOMETRY, reopen(2))
            val pinned = registry.launch.decide(open.copy(token = 5), mapping, mapOf("reading_direction" to 1))
            assertEquals(DirectionSource.PIN, pinned.source)
            assertNull(registry.store.trusted(open.copy(directory = "local")))
            cache.put(home.url, cache.scope(key.book, key.profile, 1), paths)
            assertNull(registry.store.trusted(open.copy(revision = 1)))
            assertEquals(4, registry.store.read(DirectionInputs.remote(key, home.url, 0, paths))?.pages?.size)
            cache.put(home.url, scope, paths.reversedArray())
            assertEquals(DirectionSource.FALLBACK, reopen(3))
            cache.put(home.url, scope, paths)
            registry.clear()
            assertEquals(DirectionSource.FALLBACK, reopen(4))
        } finally {
            file.delete()
        }
    }

    @Test fun naturalReadsAreBoundToOneOrderedListAndCannotReviveClearedEvidence() = runBlocking {
        val folder = org.junit.rules.TemporaryFolder()
        folder.create()
        try {
            val file = folder.newFile("page.gif")
            file.writeBytes("GIF89a".toByteArray() + byteArrayOf(100, 0, -12, 1, 0, 0, 0))
            val registry = ReadingDirections(db, this, { home.url }, { true })
            val open = DirectionRequest(key, 1, home.url, null, null)
            val paths = Array(100) { "p$it" }
            val natural = registry.Natural(open)
            val source = DirectionInputs.remote(key, home.url, 0, paths)
            for (i in listOf(0, 25, 25, 50)) natural.page(paths, i, file)
            assertEquals(ComicType.STRIP, registry.store.read(source)?.result?.type)
            val changed = ReadingDirections(db, this, { home.url }, { true }, { 1L })
            assertNull(changed.evidence(open).geometry)
            val reordered = paths.reversedArray()
            natural.page(reordered, 80, file)
            assertNull(registry.store.read(DirectionInputs.remote(key, home.url, 0, reordered)))
            assertEquals(ComicType.STRIP, registry.evidence(open).geometry)
            registry.clear()
            for (i in 51..59) natural.page(paths, i, file)
            assertNull(registry.store.read(source))
            assertNull(registry.store.read(DirectionInputs.remote(key, home.url, 1, paths)))
        } finally {
            folder.delete()
        }
    }


    @Test fun skippedDynamicRefreshKeepsMembershipWhileStaticMembershipChanges() = runBlocking {
        val index = DirectionRuleIndex(db)
        val dynamic = com.lanraragi.reader.domain.Category("d", "name", emptyList(), "x", false)
        val manual = com.lanraragi.reader.domain.Category("m", "name", listOf("a"), null, false)
        index.edit(1, true, "d", 2, null)
        index.edit(1, true, "m", 1, null)
        index.update(1, listOf(dynamic)) { setOf("a") }
        index.update(1, listOf(dynamic, manual)) { null }
        assertEquals(setOf("d", "m"), index.input(key, null).categories)
        assertTrue(ReadingDirections.nearEnd(79, 100))
        assertTrue(ReadingDirections.nearEnd(5, 11))
        assertFalse(ReadingDirections.nearEnd(78, 100))
        assertFalse(ReadingDirections.nearEnd(-1, 1))
        assertFalse(ReadingDirections.nearEnd(0, 0))
    }


    @Test fun pageSourcesCannotBorrowBytesAcrossProfilesOrdersOrAccounts() {
        val paths = arrayOf("a", "b")
        fun id(profile: Long, pages: Array<String>, version: Long = 0) =
            DirectionInputs.cacheId(profile, home.url, key.book, version, pages)
        assertEquals(id(1, paths), id(1, paths.copyOf()))
        org.junit.Assert.assertNotEquals(id(1, paths), id(2, paths))
        org.junit.Assert.assertNotEquals(id(1, paths), id(1, paths.reversedArray()))
        org.junit.Assert.assertNotEquals(id(1, paths), id(1, paths, 1))
        assertEquals(listOf(25, 75, 2), ComicSamples.targets(100, emptySet(), 3, setOf(50)))
        assertTrue(ComicSamples.targets(4, emptySet(), 3, setOf(1, 2)).isEmpty())
    }


    @Test fun warmedBytesCannotOutliveTheirCredentialGeneration() {
        val paths = arrayOf("a", "b")
        val before = WarmSource.remote(1, home.url, paths, 7L)
        val after = WarmSource.remote(1, home.url, paths, 8L)
        assertFalse(before.matches(after))
        assertFalse(before.current())
    }


    @Test fun verifiedMembershipSurvivesRecreationButNotAccountChanges() = runBlocking {
        val cache = context.getSharedPreferences("index-test", 0)
        cache.edit().clear().commit()
        var owner = "source"
        fun index() = DirectionRuleIndex(db, { owner }, { cache })
        val original = index()
        val category = com.lanraragi.reader.domain.Category("d", "catalog", emptyList(), "x", false)
        original.edit(1, true, "d", 2, null)
        original.update(1, listOf(category)) { setOf(key.book) }
        assertEquals(setOf("d"), index().input(key, null).categories)
        owner = "next"
        assertTrue(original.input(key, null).categories.isEmpty())
        assertTrue(index().input(key, null).categories.isEmpty())
        owner = "source"
        val late = owner
        owner = "third"
        original.update(1, listOf(category), late) { error("stale response") }
        assertTrue(original.input(key, null).categories.isEmpty())
        owner = "source"
        original.forget(1)
        assertTrue(index().input(key, null).categories.isEmpty())
        cache.edit().clear().commit()
        Unit
    }
}
