package com.lanraragi.reader.ui

import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.server.ServerSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The production [LaunchCoordinator] state sources. */
internal object LaunchStates {

    /**
     * How long the launch waits for the server profiles. Past it the main
     * list opens: onboarding is only for a profile list that loaded empty.
     */
    const val PROFILE_WAIT_MS = 8_000L

    /** The launch state when both parts are known without waiting. */
    fun now(): LaunchState? {
        val lock = AppLockCredentials.lockStateWithoutWaiting() ?: return null
        val configured = ServerSession.isConfiguredIfKnown()
        return when {
            // The lock screen comes first; the server check runs after the unlock.
            lock.isLocked -> LaunchState(locked = true, configured = configured ?: true)
            configured == null -> null
            else -> LaunchState(locked = false, configured = configured)
        }
    }

    /**
     * Runs [block] with whether a server is set up: at once when the profile
     * list is known, else in [scope] once it loads (bounded; the main list,
     * not onboarding, when it does not).
     */
    fun whenConfiguredKnown(scope: CoroutineScope, block: (configured: Boolean) -> Unit) {
        val configured = ServerSession.isConfiguredIfKnown()
        if (configured != null) {
            block(configured)
            return
        }
        scope.launch {
            withTimeoutOrNull(PROFILE_WAIT_MS) { ServerSession.awaitProfilesLoaded() }
            block(ServerSession.isConfiguredIfKnown() ?: true)
        }
    }

    /** Waits off the main thread: the lock state (bounded, fails closed) and the profiles (bounded). */
    suspend fun await(io: CoroutineDispatcher = Dispatchers.IO): LaunchState = withContext(io) {
        val locked = AppLockCredentials.lockState().isLocked
        withTimeoutOrNull(PROFILE_WAIT_MS) { ServerSession.awaitProfilesLoaded() }
        LaunchState(locked = locked, configured = ServerSession.isConfiguredIfKnown() ?: true)
    }
}
