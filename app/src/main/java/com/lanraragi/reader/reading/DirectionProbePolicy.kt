package com.lanraragi.reader.reading

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager

/** Revision changes on endpoint or credential edits. Never use an API key as a map key. */
internal data class ProbeServer(val profile: Long, val credentials: Long)

internal data class ProbeAccess(
    val foreground: Boolean,
    val powerSave: Boolean,
    val busy: Boolean,
    val unmetered: Boolean,
    val connected: Boolean = true,
) {
    fun permits(mode: Int): Boolean {
        val ready = foreground && !powerSave && !busy && connected
        return ready && (mode == 1 || (mode == 0 && unmetered))
    }

    companion object {
        /** Obtain a fresh snapshot off the UI thread. Unknown capabilities fail closed. */
        fun current(context: Context, foreground: Boolean, busy: Boolean): ProbeAccess {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val caps = manager?.activeNetwork?.let(manager::getNetworkCapabilities)
            return ProbeAccess(
                foreground,
                context.getSystemService(PowerManager::class.java)?.isPowerSaveMode != false,
                busy,
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true,
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            )
        }
    }
}

internal class DirectionProbePolicy(private val clock: () -> Long) {
    private class Health {
        var timeouts = 0
        var ignored = 0
        var until = 0L
    }

    private val health = mutableMapOf<ProbeServer, Health>()

    @Synchronized
    fun allowed(server: ProbeServer): Boolean {
        val state = health[server] ?: return true
        if (clock() < state.until) return false
        if (state.until > 0) health.remove(server)
        return true
    }

    @Synchronized
    fun record(server: ProbeServer, code: Int) {
        if (!allowed(server) && code != 401 && code != 403) return
        val state = health.getOrPut(server) { Health() }
        if (code == 401 || code == 403) state.until = Long.MAX_VALUE
        if (state.until > clock()) return
        state.timeouts = if (code == 408) state.timeouts + 1 else 0
        state.ignored = if (code == 200) state.ignored + 1 else 0
        val busy = code == 429 || code == 503
        if (busy || state.timeouts >= 3 || state.ignored >= 2) state.until = clock() + 600_000
    }

    @Synchronized
    fun purge(profile: Long) {
        health.keys.removeAll { it.profile == profile }
    }
}
