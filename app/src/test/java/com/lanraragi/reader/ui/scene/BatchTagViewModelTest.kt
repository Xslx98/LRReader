package com.lanraragi.reader.ui.scene

import com.lanraragi.reader.archive.BatchTags
import com.lanraragi.reader.archive.TagChange
import com.lanraragi.reader.archive.TagOutcome
import com.lanraragi.reader.archive.TagWriter
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.testArchive
import com.lanraragi.reader.ui.scene.BatchTagViewModel.Step
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BatchTagViewModelTest {
    private val server = ServerConnection(1, "https://test.invalid", OkHttpClient())
    private val data = mutableMapOf<String, String>()
    private val archives = listOf(testArchive("a"), testArchive("b"))
    private val written = mutableListOf<String>()
    private lateinit var model: BatchTagViewModel
    private var active = 1L
    private val change = TagChange("foo", "bar")
    private val writer = object : TagWriter {
        override suspend fun readRaw(client: OkHttpClient, baseUrl: String, id: String) = data[id]
        override suspend fun write(client: OkHttpClient, baseUrl: String, id: String, tags: String) {
            written.add(id)
            data[id] = tags
            model.cancel()
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        model = BatchTagViewModel({ BatchTags(writer) { server } }, { active }, {})
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun failedInitialFetchAndPartialRetryUseReadableDenominator() {
        model.start(1, archives, false)
        assertEquals(Step.REPORT, model.step.value)
        assertEquals(listOf(TagOutcome.FAILED, TagOutcome.FAILED), model.results.values.toList())
        data["b"] = "foo, bar"
        model.retry()
        assertEquals(Step.EDIT, model.step.value)
        assertEquals(1, model.snapshot.readable)
        model.preview(change)
        assertEquals("− foo", model.diff("b"))
        model.save()
        assertEquals(listOf("b"), written)
        assertEquals("bar", data["b"])
        assertEquals(TagOutcome.FAILED, model.results["a"])
    }

    @Test
    fun cancelledSaveKeepsSuccessAndRetriesOnlyUnstartedRows() {
        data["a"] = "foo"
        data["b"] = "foo"
        model.start(1, archives, false)
        model.preview(change)
        assertEquals("− foo   + bar", model.diff("a"))
        model.save()
        assertEquals(listOf(TagOutcome.CHANGED, TagOutcome.UNSTARTED), model.results.values.toList())
        model.retry()
        assertEquals(setOf("b"), model.snapshot.rows.keys)
        model.preview(change)
        model.save()
        assertEquals(listOf("a", "b"), written)
        assertEquals(TagOutcome.CHANGED, model.results["a"])
        assertEquals("− foo   + bar", model.diff("a"))
        assertEquals(Step.REPORT, model.step.value)
    }

    @Test
    fun retriesOnlyTheChosenFailureGroup() {
        data["a"] = "foo"
        model.start(1, archives, false)
        data["a"] = "other"
        model.preview(change)
        assertEquals(TagOutcome.CONFLICT, model.results["a"])
        assertEquals(TagOutcome.FAILED, model.results["b"])
        model.retry(TagOutcome.FAILED)
        assertEquals(setOf("b"), model.snapshot.rows.keys)
        assertEquals(TagOutcome.CONFLICT, model.results["a"])
        model.retry(TagOutcome.CONFLICT)
        assertEquals(setOf("a"), model.snapshot.rows.keys)
    }

    @Test
    fun switchedProfileCancelsPendingWrites() {
        data["a"] = "foo"
        model.start(1, archives, false)
        model.preview(change)
        active = 2
        model.save()
        assertEquals(Step.CLOSED, model.step.value)
        assertTrue(written.isEmpty())
    }
}
