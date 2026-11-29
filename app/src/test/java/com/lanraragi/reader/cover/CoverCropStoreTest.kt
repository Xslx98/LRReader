package com.lanraragi.reader.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [CoverCropStore]: the per-cover crop entries and their profile purge. */
class CoverCropStoreTest {

    private class Slot(var value: String? = null) : CoverCropStore.Storage {
        override fun read(): String? = value
        override fun write(value: String?) {
            this.value = value
        }
    }

    private val slot = Slot()
    private val store = CoverCropStore(slot)

    @Test
    fun putGetRemove_roundTripsThroughTheSlot() {
        store.put("a", CoverCropStore.Crop(4, 0.3f, 7L))

        assertEquals(CoverCropStore.Crop(4, 0.3f, 7L), CoverCropStore(slot).get("a"))
        store.remove("a")
        assertNull(store.get("a"))
        assertNull("an empty map clears the slot", slot.value)
    }

    @Test
    fun removeProfile_dropsOnlyThatProfilesCrops() {
        store.put("a", CoverCropStore.Crop(0, 0f, 7L))
        store.put("b", CoverCropStore.Crop(1, 0.5f, 8L))

        store.removeProfile(7L)

        assertNull(store.get("a"))
        assertEquals(CoverCropStore.Crop(1, 0.5f, 8L), store.get("b"))
    }

    @Test
    fun anUnreadableSlot_readsAsNoCrops() {
        slot.value = "not json"

        assertNull(store.get("a"))
    }
}
