package com.lanraragi.reader.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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
