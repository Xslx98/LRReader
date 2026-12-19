package com.lanraragi.reader.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.framework.scene.StageActivity
import androidx.appcompat.app.AppCompatActivity
import com.lanraragi.reader.R
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.ui.scene.SecurityScene
import com.lanraragi.reader.ui.scene.ServerConfigScene
import com.lanraragi.reader.ui.scene.SolidScene
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListScene
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut

/**
 * Where MainActivity's incoming intents and intent-started scenes go: links,
 * shared text and the continue-reading deep link, routed through the app-lock
 * and server-config gates, and deferred while a gate scene is on top.
 */
class MainIntentRouter(private val activity: AppCompatActivity, private val stage: Stage) {

    /** The scene stack the router starts scenes on, and its launch route (MainActivity). */
    interface Stage {
        val sceneCount: Int
        val topSceneClass: Class<*>?
        fun startScene(announcer: Announcer)

        /** The launch route, or null while it is decided and requests must wait ([replayAfterLaunch]). */
        fun launchStateOrDefer(): LaunchState?
    }

    // ── Deferred deep links while a gate scene shows (audit #57) ──

    /** Scene-start request deferred while a SolidScene gate was showing. */
    private var pendingGateAnnouncer: Announcer? = null

    /** Recognized intent deferred while a SolidScene gate was showing. */
    private var pendingGateIntent: Intent? = null

    /**
     * The first scene of the stack goes behind the app-lock and server-config
     * gates; [state] is the launch route ([MainActivity.launchStateOrDefer]).
     */
    private fun processAnnouncer(announcer: Announcer, state: LaunchState?): Announcer {
        if (stage.sceneCount == 0 && state != null) {
            val gate = when {
                state.locked -> SecurityScene::class.java
                !state.configured -> ServerConfigScene::class.java
                else -> return announcer
            }
            val newArgs = Bundle()
            newArgs.putString(SolidScene.KEY_TARGET_SCENE, announcer.clazz.name)
            newArgs.putBundle(SolidScene.KEY_TARGET_ARGS, announcer.args)
            return Announcer(gate).setArgs(newArgs)
        }
        return announcer
    }

    /** The route for a request at the bottom of the stack; null queues the request until the launch is decided. */
    private fun launchRouteOrQueue(): LaunchState? =
        if (stage.sceneCount == 0) stage.launchStateOrDefer() else null

    private fun isWaitingForLaunch(): Boolean = stage.sceneCount == 0 && stage.launchStateOrDefer() == null

    /**
     * The launch was decided after waiting (MainActivity's deferred launch):
     * replay what arrived meanwhile in place of the plain launch scene.
     * Returns false when nothing was queued.
     */
    fun replayAfterLaunch(): Boolean {
        val announcer = pendingGateAnnouncer
        val intent = pendingGateIntent
        pendingGateAnnouncer = null
        pendingGateIntent = null
        return when {
            announcer != null -> {
                stage.startScene(processAnnouncer(announcer, launchRouteOrQueue()))
                true
            }
            intent != null -> {
                onUnrecognizedIntent(intent)
                true
            }
            else -> false
        }
    }

    private fun handleIntent(intent: Intent?): Boolean {
        if (intent == null) {
            return false
        }

        return when (intent.action) {
            ContinueReadingShortcut.ACTION_CONTINUE_READING -> {
                val arcid = intent.getStringExtra(ContinueReadingShortcut.KEY_ARCID)
                val profileId = intent.getLongExtra(ContinueReadingShortcut.KEY_PROFILE_ID, -1L)
                if (!arcid.isNullOrEmpty() && profileId > 0) {
                    ContinueReadingLauncher.open(activity, arcid, profileId)
                }
                // Deliberately fall through as "unhandled": the default scene
                // stack builds underneath and the reader lands on top, so BACK
                // from the reader returns to the main list.
                false
            }
            // No LANraragi URL maps to a scene (the E-Hentai URL parser is gone).
            Intent.ACTION_VIEW -> false
            // Shared images used to launch the EhViewer image search; LANraragi
            // has no image-search API, so only shared text becomes a keyword search.
            Intent.ACTION_SEND -> if ("text/plain" == intent.type) {
                val builder = ListUrlBuilder()
                builder.keyword = intent.getStringExtra(Intent.EXTRA_TEXT)
                stage.startScene(processAnnouncer(GalleryListScene.getStartAnnouncer(builder), launchRouteOrQueue()))
                true
            } else {
                false
            }
            else -> false
        }
    }

    fun onUnrecognizedIntent(intent: Intent?) {
        if (isWaitingForLaunch()) {
            // Queued until the launch is decided (replayAfterLaunch). A
            // start_scene intent was queued as its announcer already, and a
            // MAIN intent is the launch itself.
            val action = intent?.action
            if (action != null && action != Intent.ACTION_MAIN && action != StageActivity.ACTION_START_SCENE) {
                pendingGateIntent = intent
                pendingGateAnnouncer = null
            }
            return
        }
        if (isGateSceneShowing()) {
            // Defer while the security/config gate is showing; replayed by
            // maybeReplayPendingGateRequest once the gate clears (#57). A
            // start_scene intent is here because onStartSceneFromIntent just
            // queued its announcer (or it was refused): it must not replace it.
            if (intent != null && intent.action != null && intent.action != StageActivity.ACTION_START_SCENE) {
                pendingGateIntent = intent
                pendingGateAnnouncer = null
            }
            return
        }

        if (!handleIntent(intent)) {
            var handleUrl = false
            if (intent != null && Intent.ACTION_VIEW == intent.action) {
                handleUrl = true
                Toast.makeText(activity, R.string.error_cannot_parse_the_url, Toast.LENGTH_SHORT).show()
            }

            if (stage.sceneCount == 0) {
                if (handleUrl) {
                    activity.finish()
                } else {
                    val args = Bundle()
                    args.putString(
                        GalleryListScene.KEY_ACTION,
                        GalleryListScene.launchPageAction(AppearanceSettings.getLaunchPage())
                    )
                    stage.startScene(
                        processAnnouncer(Announcer(GalleryListScene::class.java).setArgs(args), launchRouteOrQueue())
                    )
                }
            }
        }
    }

    fun onStartSceneFromIntent(clazz: Class<*>, args: Bundle?): Announcer? {
        // App-lock guard: while a SolidScene gate (SecurityScene lock prompt /
        // ServerConfigScene) is showing, starting the requested scene would
        // remove or bury the gate WITHOUT an unlock — most target scenes are
        // LAUNCH_MODE_SINGLE_TASK, so StageActivity.startScene pops everything
        // above an existing instance, lock prompt included. That let a
        // notification tap bypass the pattern lock straight from the shade.
        // Defer instead of dropping: the request replays once the gate clears
        // (successful unlock / completed config).
        if (isGateSceneShowing() || isWaitingForLaunch()) {
            pendingGateAnnouncer = Announcer(clazz).setArgs(args)
            pendingGateIntent = null
            return null
        }
        return processAnnouncer(Announcer(clazz).setArgs(args), launchRouteOrQueue())
    }

    private fun isGateSceneShowing(): Boolean {
        val top = stage.topSceneClass
        return top != null && SolidScene::class.java.isAssignableFrom(top)
    }

    /**
     * Replay a request that arrived while the security/config gate was
     * showing. Called (posted) after every scene transaction: once the gate
     * is no longer on top — the only ways off the stack are a successful
     * unlock or a completed server config — the buffered request runs
     * through the normal (re-gated) dispatch paths.
     */
    fun maybeReplayPendingGateRequest() {
        if (isGateSceneShowing()) return
        val announcer = pendingGateAnnouncer
        val intent = pendingGateIntent
        pendingGateAnnouncer = null
        pendingGateIntent = null
        when {
            announcer != null -> stage.startScene(processAnnouncer(announcer, launchRouteOrQueue()))
            intent != null -> handleIntent(intent)
        }
    }
}
