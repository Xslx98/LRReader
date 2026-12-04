package com.lanraragi.reader

import android.app.Application
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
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

    @get:Rule
    val appState = AppStateResetRule()

    @Test
    fun `a module the next setup leaves out is gone, not inherited`() {
        ServiceRegistry.initializeForTest(coroutine = null, network = stubNetworkModule())

        ServiceRegistry.initializeForTest(coroutine = null, data = stubDataModule())

        assertThrows(IllegalStateException::class.java) { ServiceRegistry.networkModule }
    }

    @Test
    fun `the reset rule runs a test with no module installed`() {
        ServiceRegistry.initializeForTest(network = stubNetworkModule())
        var ran = false
        val body = object : Statement() {
            override fun evaluate() {
                assertThrows(IllegalStateException::class.java) { ServiceRegistry.networkModule }
                assertThrows(IllegalStateException::class.java) { ServiceRegistry.coroutineModule }
                ran = true
            }
        }

        AppStateResetRule().apply(body, Description.EMPTY).evaluate()

        assertTrue(ran)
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
