package com.lanraragi.reader.dao

import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.testArchive
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ShelfStoreTest {
    private lateinit var db: AppDatabase
    private lateinit var shelf: ShelfStore
    private val a = ServerProfile(1, "A", "https://a.test")
    private val b = ServerProfile(2, "B", "https://b.test")
    private fun book(id: String, owner: Long = 1) = testArchive(id, "Story $id", pagecount = 10, serverProfileId = owner)

    @Before
    fun setup() = runTest {
        db = inMemoryAppDatabase(ApplicationProvider.getApplicationContext())
        db.miscDao().insertServerProfile(a)
        db.miscDao().insertServerProfile(b)
        shelf = ShelfStore(db)
    }

    @After
    fun close() = db.close()

    @Test
    fun lastPageStillInProgressUntilItsEndIsReached() = runTest {
        val item = book("a")
        shelf.move(item, 9, shelf.tick(), 0.25f)
        assertEquals(9, shelf.read(1).visible.single().page)
        shelf.move(item, 9, shelf.tick())
        assertTrue(shelf.read(1).visible.isEmpty())
    }

    @Test
    fun dismissalAndClearWinOverDelayedMovementButNotNewMovement() = runTest {
        val item = book("TANK_1234567890")
        val old = shelf.tick()
        shelf.move(item, 4, old)
        shelf.move(item.copy(serverProfileId = 2), 7, shelf.tick())
        assertEquals(4, shelf.read(1).visible.single().page)
        shelf.dismiss(1, setOf(item.arcid))
        shelf.move(item, 5, old)
        assertTrue(shelf.read(1).visible.isEmpty())
        assertEquals(4, shelf.read(1).books.getValue(item.arcid).page)
        val reread = shelf.tick()
        shelf.move(item, 2, reread)
        assertEquals(2, shelf.read(1).visible.single().page)
        shelf.clear(1)
        shelf.move(item, 3, reread)
        assertTrue(shelf.read(1).visible.isEmpty())
        assertEquals(7, shelf.read(2).visible.single().page)
        shelf.move(item, 9, shelf.tick())
        assertTrue(shelf.read(1).visible.isEmpty())
        shelf.move(item, 0, shelf.tick())
        assertEquals(0, shelf.read(1).visible.single().page)
        db.miscDao().deleteServerProfile(a)
        shelf.move(item, 5, shelf.tick())
        assertTrue(db.shelfDao().books(1).isEmpty())
    }

    @Test
    fun seedOnlyOnceAndPreserveProgressThroughPruning() = runTest {
        val item = book("a").copy(progress = 5)
        for (row in listOf(item, book("unread"), book("complete").copy(progress = 10), book("foreign", 2))) {
            db.archiveLocalStateDao().upsertHistory(row.arcid, row.serverProfileId, row.toArchiveJson(), 300L, 0)
        }
        shelf.seed(1) { id -> if (id == "a") 4 else null }
        db.archiveLocalStateDao().clearHistorySubsystemBeyondForProfile(1, 0)
        assertEquals(4, shelf.read(1).visible.single().page)
        shelf.clear(1)
        db.archiveLocalStateDao().upsertHistory("a", 1, item.toArchiveJson(), 400L, 0)
        shelf.seed(1) { 4 }
        assertTrue(shelf.read(1).visible.isEmpty())
    }

    @Test
    fun explicitHistoryRemovalDismissesOnlyTheMatchingShelfEntry() = runTest {
        val repo = HistoryRepository(db.archiveLocalStateDao(), db)
        val item = book("a")
        shelf.add(1, ShelfStore.LATER, listOf(item))
        shelf.move(item, 2, shelf.tick())
        shelf.move(book("a", 2), 3, shelf.tick())
        repo.deleteHistory("a", 1)
        assertTrue(shelf.read(1).visible.isEmpty())
        assertEquals(listOf("a"), shelf.read(1).order(ShelfStore.LATER))
        assertEquals(3, shelf.read(2).visible.single().page)
        shelf.move(item, 1, shelf.tick())
        repo.clearHistoryFor(1)
        assertTrue(shelf.read(1).visible.isEmpty())
        assertEquals(listOf("a"), shelf.read(1).order(ShelfStore.LATER))
        assertEquals(3, shelf.read(2).visible.single().page)
    }

    @Test
    fun thousandItemsStayStableAcrossMovesCopiesReorderingAndReopen() = runTest {
        val items = (0 until 1000).map { book(it.toString()) }
        val later = ShelfStore.LATER
        val trip = shelf.create(1, "Trip")
        shelf.add(1, later, items)
        shelf.add(1, later, items.reversed())
        fun ids(from: Int, to: Int) = (from until to).map(Int::toString)
        assertEquals(ids(0, 1000), shelf.read(1).order(later))
        shelf.transfer(1, later, trip, ids(500, 1000).toSet(), move = false)
        shelf.transfer(1, later, trip, ids(0, 600).toSet(), move = true)
        val copied = ids(500, 1000) + ids(0, 500)
        val reopened = ShelfStore(db)
        assertEquals(ids(600, 1000), reopened.read(1).order(later))
        assertEquals(copied, reopened.read(1).order(trip))
        reopened.reorder(1, trip, copied.reversed())
        assertEquals(copied.reversed(), reopened.read(1).order(trip))
        assertTrue(reopened.read(2).order(later).isEmpty())
        assertTrue(reopened.read(1).visible.isEmpty())
        reopened.rename(1, trip, "Weekend")
        reopened.removeQueue(1, trip)
        assertTrue(reopened.read(1).order(trip).isEmpty())
        assertFalse(reopened.add(1, trip, items.take(1)))
        assertFalse(reopened.add(2, later, items.take(1)))
        assertFalse(reopened.removeQueue(1, later))
        reopened.clearQueue(1, later)
        assertTrue(reopened.read(1).order(later).isEmpty())
    }

}
