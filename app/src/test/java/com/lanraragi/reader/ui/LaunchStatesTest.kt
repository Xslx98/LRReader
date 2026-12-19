package com.lanraragi.reader.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.server.ProfileLookupCache
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.stubDataModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [LaunchStates]: a cold start whose server profiles load slowly. The old
 * launch gave up on the main thread after 2 s and sent a configured user to
 * onboarding (plan 2026-12-04 F6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LaunchStatesTest {

    private val rows = MutableStateFlow<List<ServerProfile>?>(null)

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        Settings.initialize(ctx)
        SecureCredentialStore.initialize(ctx)
        // No keystore in Robolectric: a plain store with no pattern, i.e. no app lock.
        SecureCredentialStore.initializeForTesting(ctx.getSharedPreferences("lrr_auth_launch_test", Context.MODE_PRIVATE))
        val cache = ProfileLookupCache(rows.filterNotNull(), CoroutineScope(Dispatchers.Unconfined))
        val current = stubDataModule()
        ServiceRegistry.initializeForTest(
            coroutine = null,
            data = object : IDataModule by current {
                override val profileLookupCache: ProfileLookupCache = cache
            },
        )
    }

    @After
    fun tearDown() {
        SecureCredentialStore.clear()
        ServiceRegistry.initializeForTest(coroutine = null, data = stubDataModule())
    }

    @Test
    fun `profiles not loaded yet leave the launch undecided`() {
        assertNull(LaunchStates.now())
    }

    @Test
    fun `profiles that load after 2_5 s route a configured user to the list, not onboarding`() = runTest {
        val state = async { LaunchStates.await(io = StandardTestDispatcher(testScheduler)) }

        advanceTimeBy(2_500)
        assertFalse("the launch gave up before the profiles loaded", state.isCompleted)
        rows.value = listOf(ServerProfile(1L, "Home", "http://192.168.0.2:3000", true, true))
        runCurrent()

        assertTrue("the launch kept waiting after the profiles loaded", state.isCompleted)
        assertEquals(LaunchState(locked = false, configured = true), state.await())
        assertEquals(state.await(), LaunchStates.now())
    }

    @Test
    fun `profiles that never load open the main list at the bound, not onboarding`() = runTest {
        val state = async { LaunchStates.await(io = StandardTestDispatcher(testScheduler)) }

        advanceTimeBy(LaunchStates.PROFILE_WAIT_MS - 1)
        assertFalse(state.isCompleted)
        advanceTimeBy(2)

        assertTrue(state.isCompleted)
        assertEquals(LaunchState(locked = false, configured = true), state.await())
    }

    @Test
    fun `an unlock before the profiles load continues once they do, exactly once`() {
        val scheduler = TestCoroutineScheduler()
        val seen = ArrayList<Boolean>()

        LaunchStates.whenConfiguredKnown(CoroutineScope(StandardTestDispatcher(scheduler))) { seen += it }
        scheduler.runCurrent()
        assertEquals("the gate stays until the profiles are known", emptyList<Boolean>(), seen)

        rows.value = emptyList()
        scheduler.advanceUntilIdle()
        assertEquals(listOf(false), seen)
    }

    @Test
    fun `profiles that never load continue to the main list after the bound`() {
        val scheduler = TestCoroutineScheduler()
        val seen = ArrayList<Boolean>()

        LaunchStates.whenConfiguredKnown(CoroutineScope(StandardTestDispatcher(scheduler))) { seen += it }
        scheduler.advanceTimeBy(LaunchStates.PROFILE_WAIT_MS - 1)
        assertEquals(emptyList<Boolean>(), seen)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(true), seen)
    }

    @Test
    fun `known profiles continue at once`() {
        rows.value = listOf(ServerProfile(1L, "Home", "http://192.168.0.2:3000", true, true))
        val seen = ArrayList<Boolean>()

        LaunchStates.whenConfiguredKnown(CoroutineScope(StandardTestDispatcher(TestCoroutineScheduler()))) { seen += it }

        assertEquals(listOf(true), seen)
    }

    @Test
    fun `an empty profile list is onboarding`() {
        rows.value = emptyList()

        assertEquals(LaunchState(locked = false, configured = false), LaunchStates.now())
    }
}
