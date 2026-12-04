package com.lanraragi.reader

import android.app.Application
import com.lanraragi.reader.module.DeletedServerProfile
import com.lanraragi.reader.module.ProfilePurgeListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [ServiceRegistry.notifyProfileDeleted]: the purge steps of a profile delete (audit SEC-16). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServiceRegistryProfilePurgeTest {

    @Before
    fun setUp() {
        ServiceRegistry.initializeForTest(coroutine = null)
    }

    @After
    fun tearDown() {
        ServiceRegistry.initializeForTest(coroutine = null)
    }

    @Test
    fun `every step runs in order with the deleted profile, even after one throws`() {
        val ran = mutableListOf<String>()
        ServiceRegistry.registerProfilePurgeListener { ran += "outbox ${it.id} ${it.baseUrl}" }
        ServiceRegistry.registerProfilePurgeListener { throw IllegalStateException("broken store") }
        ServiceRegistry.registerProfilePurgeListener { ran += "widget ${it.id}" }

        ServiceRegistry.notifyProfileDeleted(DeletedServerProfile(7, "https://gone.example"))

        assertEquals(listOf("outbox 7 https://gone.example", "widget 7"), ran)
    }

    @Test
    fun `installing test modules drops the steps an earlier test registered`() {
        val ran = mutableListOf<Long>()
        ServiceRegistry.registerProfilePurgeListener(ProfilePurgeListener { ran += it.id })

        ServiceRegistry.initializeForTest(coroutine = null)
        ServiceRegistry.notifyProfileDeleted(DeletedServerProfile(7, "https://gone.example"))

        assertEquals(emptyList<Long>(), ran)
    }
}
