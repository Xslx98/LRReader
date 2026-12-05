package com.lanraragi.reader.ui

import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.server.ServerSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What decides MainActivity's first scene: the app lock first, then whether a server is set up. */
data class LaunchState(val locked: Boolean, val configured: Boolean)

/**
 * Decides MainActivity's first scene without blocking the main thread
 * (architecture plan 2026-12-04 F6). On a cold start the app-lock state and
 * the server profiles may still be loading; the old launch waited for them
 * on the main thread (bounded at 2 s each) and, when the profile wait timed
 * out, routed a configured user to onboarding.
 *
 * [begin] takes the state when it is known at once ([stateNow]); otherwise
 * the launch is pending and [awaitState] (off the main thread, bounded,
 * never failing open on the lock) decides it, after which [onReady] runs on
 * the scope's thread. Requests that arrive while pending are the caller's to
 * queue (MainIntentRouter) and replay from [onReady].
 */
internal class LaunchCoordinator(
    private val scope: CoroutineScope,
    private val stateNow: () -> LaunchState?,
    private val awaitState: suspend () -> LaunchState,
    private val onReady: (LaunchState) -> Unit,
) {

    /** The decided route, or null while it is not known. */
    var state: LaunchState? = null
        private set

    /** True from a deferred [begin] until [onReady] runs. */
    var isPending: Boolean = false
        private set

    /**
     * A fresh stage decides its route now if it can. A stage restored while
     * its launch was still pending ([restoredPending]) has no scene and no
     * automatic launch, so it always goes through [onReady].
     */
    fun begin(restoredPending: Boolean = false) {
        if (!restoredPending) state = stateNow()
        if (state == null) defer()
    }

    /**
     * The route for a request that needs it right now, or null when the
     * launch is (now) pending and the request must be queued.
     */
    fun stateOrDefer(): LaunchState? {
        if (isPending) return null
        state?.let { return it }
        stateNow()?.let {
            state = it
            return it
        }
        defer()
        return null
    }

    private fun defer() {
        if (isPending) return
        isPending = true
        scope.launch {
            val decided = awaitState()
            state = decided
            isPending = false
            onReady(decided)
        }
    }
}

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
