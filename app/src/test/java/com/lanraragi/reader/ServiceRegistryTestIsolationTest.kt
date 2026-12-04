package com.lanraragi.reader

import android.app.Application
import org.junit.After
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [ServiceRegistry.initializeForTest] starts from a clean registry, so a test
 * never runs on a module an earlier test class installed in the same
 * Robolectric sandbox; [ServiceRegistry.overrideForTest] layers on purpose.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServiceRegistryTestIsolationTest {

    @After
    fun tearDown() {
        ServiceRegistry.initializeForTest(coroutine = null)
    }

    @Test
    fun `a module the next setup leaves out is gone, not inherited`() {
        ServiceRegistry.initializeForTest(coroutine = null, network = stubNetworkModule())

        ServiceRegistry.initializeForTest(coroutine = null, data = stubDataModule())

        assertThrows(IllegalStateException::class.java) { ServiceRegistry.networkModule }
    }

    @Test
    fun `an override keeps the modules it does not replace`() {
        val network = stubNetworkModule()
        ServiceRegistry.initializeForTest(coroutine = null, network = network)
        val data = stubDataModule()

        ServiceRegistry.overrideForTest(data = data)

        assertSame(network, ServiceRegistry.networkModule)
        assertSame(data, ServiceRegistry.dataModule)
    }
}
