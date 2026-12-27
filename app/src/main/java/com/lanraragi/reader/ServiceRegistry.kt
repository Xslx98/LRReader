package com.lanraragi.reader

import android.content.Context
import android.util.Log
import com.lanraragi.reader.client.api.OfflineProbe
import com.lanraragi.reader.module.AppModule
import com.lanraragi.reader.module.Cacheable
import com.lanraragi.reader.module.ClientModule
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.DataModule
import com.lanraragi.reader.module.DeletedServerProfile
import com.lanraragi.reader.module.IAppModule
import com.lanraragi.reader.module.IClientModule
import com.lanraragi.reader.module.ICoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.module.INetworkModule
import com.lanraragi.reader.module.NetworkModule
import com.lanraragi.reader.module.ProfilePurgeListener
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Central service registry that replaces the Service Locator pattern
 * previously embedded in LRReaderApplication. All singletons are organized
 * into domain-specific modules and exposed as interface references so
 * that consumers depend on contracts rather than concrete classes.
 *
 * Must be initialized after Settings.initialize() in LRReaderApplication.onCreate().
 */
object ServiceRegistry {

    internal fun installInspections(context: Context) {
        inspections = com.lanraragi.reader.download.InspectionController(context.applicationContext)
    }

    private var _networkModule: INetworkModule? = null
    internal var inspections: com.lanraragi.reader.download.InspectionController? = null
        private set

    internal var previews: com.lanraragi.reader.cover.PreviewLibrary? = null
        private set

    private var _clientModule: IClientModule? = null
    private var _dataModule: IDataModule? = null
    private var _appModule: IAppModule? = null
    private var _coroutineModule: ICoroutineModule? = null

    private val cacheables = mutableListOf<Cacheable>()

    /** Copy-on-write: a delete iterates it on a background thread. */
    private val profilePurgeListeners = CopyOnWriteArrayList<ProfilePurgeListener>()

    init {
        installOfflineProbe()
    }

    /**
     * Points [OfflineProbe] at the installed network module, on the registry's
     * first use: it asks whichever module is installed (a test double
     * included), and one not installed yet throws, which the probe counts as
     * online. Tests that replace the probe put this one back.
     */
    internal fun installOfflineProbe() {
        OfflineProbe.install { !networkModule.networkMonitor.isAvailable }
    }

    val networkModule: INetworkModule
        get() = _networkModule
            ?: error("ServiceRegistry.networkModule accessed before initialize()")
    val clientModule: IClientModule
        get() = _clientModule
            ?: error("ServiceRegistry.clientModule accessed before initialize()")
    val dataModule: IDataModule
        get() = _dataModule
            ?: error("ServiceRegistry.dataModule accessed before initialize()")
    val appModule: IAppModule
        get() = _appModule
            ?: error("ServiceRegistry.appModule accessed before initialize()")
    val coroutineModule: ICoroutineModule
        get() = _coroutineModule
            ?: error("ServiceRegistry.coroutineModule accessed before initialize()")

    /**
     * Initialize all modules with their production implementations. Must be called
     * from LRReaderApplication.onCreate() after Settings and LegacyDb have been initialized.
     */
    fun initialize(context: Context) {
        cacheables.clear()
        _appModule = AppModule(context)
        _coroutineModule = CoroutineModule(debugRethrow = CoroutineModule::rethrowOnMainInDebug)
        val network = NetworkModule(context)
        _networkModule = network
        registerCacheable(network)
        // ClientModule.init registers its tag cache as a Cacheable
        installInspections(context)
        previews = com.lanraragi.reader.cover.PreviewLibrary(context.applicationContext)
        _clientModule = ClientModule(context, network)
        val data = DataModule(context)
        _dataModule = data
        registerCacheable(data)
        profilePurgeListeners.clear()
        ProfilePurgeRegistrations.registerAll(context)
    }

    /**
     * Install test doubles on a clean registry: a module passed as `null` is
     * not installed, so reading it throws (the coroutine module defaults to a
     * real one; pass `coroutine = null` for none), and the registered caches and purge
     * steps are dropped. Robolectric reuses a sandbox (and this object) across
     * test classes with the same config; before 2026-12 a module left out was
     * whatever an earlier class had installed, which made failures depend on
     * class order. A test whose code under test reads a module, even from a
     * background job, installs it (stubNetworkModule / stubDataModule in the
     * test sources). To change one module on top of this, use [overrideForTest].
     */
    @androidx.annotation.VisibleForTesting
    fun initializeForTest(
        coroutine: ICoroutineModule? = CoroutineModule(),
        network: INetworkModule? = null,
        client: IClientModule? = null,
        data: IDataModule? = null,
        app: IAppModule? = null,
    ) {
        cacheables.clear()
        profilePurgeListeners.clear()
        _coroutineModule = coroutine
        _networkModule = network
        inspections = null
        previews = null
        _clientModule = client
        _dataModule = data
        _appModule = app
    }

    /**
     * Replace some modules and keep the rest, registered caches and purge
     * steps included: for a test helper that changes one module on top of
     * the test's own [initializeForTest] (TestModules.installProfiles).
     */
    @androidx.annotation.VisibleForTesting
    fun overrideForTest(
        coroutine: ICoroutineModule? = null,
        network: INetworkModule? = null,
        client: IClientModule? = null,
        data: IDataModule? = null,
        app: IAppModule? = null,
    ) {
        if (coroutine != null) _coroutineModule = coroutine
        if (network != null) _networkModule = network
        if (client != null) _clientModule = client
        if (data != null) _dataModule = data
        if (app != null) _appModule = app
    }

    /**
     * Register a [Cacheable] whose [Cacheable.clearCache] will be called
     * by [clearAllCaches]. Modules call this during their initialization
     * to register caches they own, following the open/closed principle.
     */
    fun registerCacheable(cacheable: Cacheable) {
        cacheables.add(cacheable)
    }

    /**
     * Clear all in-memory and disk caches. Call when switching server profiles
     * so that content from the previous server does not appear in the new one.
     *
     * Iterates all [Cacheable] instances registered via [registerCacheable].
     */
    fun clearAllCaches() {
        for (cacheable in cacheables) {
            cacheable.clearCache()
        }
    }

    /**
     * Register state a profile delete must clear (see [ProfilePurgeListener]).
     * The production list is [ProfilePurgeRegistrations]; add new stores there.
     */
    fun registerProfilePurgeListener(listener: ProfilePurgeListener) {
        profilePurgeListeners.add(listener)
    }

    /**
     * Runs every [ProfilePurgeListener] in registration order. One that throws
     * is logged and the rest still run, so one broken store cannot leave the
     * others holding a deleted server's data. Call off the main thread.
     */
    fun notifyProfileDeleted(profile: DeletedServerProfile) {
        for (listener in profilePurgeListeners) {
            try {
                listener.onProfileDeleted(profile)
            } catch (e: Exception) {
                Log.e(TAG, "Profile purge step failed", e)
            }
        }
    }

    private const val TAG = "ServiceRegistry"
}
