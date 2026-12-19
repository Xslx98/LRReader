package com.lanraragi.reader.ui

import android.content.Context
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.installProfiles
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.settings.UpdateSettings
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubClientModule
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * What the real [MainActivity] needs to run its onCreate under Robolectric:
 * settings, stub modules, and no way to the network. No server is set up, so
 * the launch scene is the server setup screen (which needs nothing else).
 * Use with `@Config(application = SceneApplication::class)` and
 * `AppStateResetRule`.
 */
fun prepareMainActivityHost(context: Context) {
    Settings.initialize(context)
    // MainActivity's start-up checks (app update, advisories) must not reach the network from a test.
    UpdateSettings.putAutoCheckUpdates(false)
    val offline = OkHttpClient.Builder()
        .addInterceptor { chain -> throw IOException("no network in this test: ${chain.request().url.host}") }
        .build()
    ServiceRegistry.initializeForTest(
        coroutine = CoroutineModule(),
        network = stubNetworkModule(offline),
        data = stubDataModule(),
        client = stubClientModule(),
        app = stubAppModule(context),
    )
    installProfiles()
}
