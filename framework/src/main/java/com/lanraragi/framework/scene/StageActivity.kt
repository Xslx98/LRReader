/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.framework.scene

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentTransaction
import com.lanraragi.framework.R
import com.lanraragi.framework.util.AssertUtils
import com.lanraragi.framework.util.IntIdGenerator
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

@Suppress("LargeClass") // scene stack, back routing and predictive back share one tag list; splitting is a redesign
abstract class StageActivity : AppCompatActivity() {

    private val sceneTagList = ArrayList<String>()

    /**
     * By tag, the scenes started whose fragment transaction has not run yet.
     * A scene counts from the moment it is started ([sceneByTag]).
     */
    private val pendingScenes = HashMap<String, SceneFragment>()
    private val delaySceneTagList = ArrayList<String>()
    private val idGenerator = AtomicInteger()

    private var stageId = IntIdGenerator.INVALID_ID

    // Enabled only while the app has a use for back (see handlesBack()):
    // otherwise the system takes it and shows its back-to-home preview.
    // Subclasses hook in through hasInterceptBack() / onInterceptBack().
    private val backCallback: OnBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            startPredictiveBack()
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (predictTop != null) {
                applyPredictiveBack(backEvent.progress, 0f)
            }
        }

        override fun handleOnBackCancelled() {
            cancelPredictiveBack()
        }

        override fun handleOnBackPressed() {
            if (predictTop != null) {
                commitPredictiveBack()
            } else {
                dispatchBack()
            }
        }
    }

    // Predictive back between scenes: the scene being dragged away, the one
    // revealed under it, and the settle animation after the gesture ends.
    private var predictTop: SceneFragment? = null
    private var predictBelow: Fragment? = null
    private var predictProgress = 0f
    private var predictAttachedBelow = false
    private var predictBelowViewPending = false
    private var predictAnimator: ValueAnimator? = null

    private val updateBackCallbackTask = Runnable { updateBackCallback() }

    /** Set by findTopScene(true) when it dropped a tag without a scene. */
    private var droppedStaleTag = false

    /** finishScene without the close animation (a predictive back already played one). */
    private var skipCloseAnimation = false

    private val sceneViewComparator = SceneViewComparator()

    private inner class SceneViewComparator : Comparator<View> {

        private fun getIndex(view: View): Int {
            val o = view.getTag(R.id.fragment_tag)
            return if (o is String) {
                delaySceneTagList.indexOf(o)
            } else {
                -1
            }
        }

        override fun compare(lhs: View, rhs: View): Int = getIndex(lhs) - getIndex(rhs)
    }

    abstract val containerViewId: Int

    /**
     * @return `true` for start scene
     */
    private fun startSceneFromIntent(intent: Intent): Boolean {
        val clazzStr = intent.getStringExtra(KEY_SCENE_NAME) ?: return false
        // Checked BEFORE Class.forName: the name may come from another app,
        // and loading an arbitrary class runs its static initialisers.
        if (!acceptSceneIntent(intent, clazzStr)) {
            Log.w(TAG, "Rejected start_scene intent")
            return false
        }

        val clazz = findSceneClass(clazzStr) ?: return false

        val args = intent.getBundleExtra(KEY_SCENE_ARGS)

        val announcer = onStartSceneFromIntent(clazz, args) ?: return false

        return try {
            startScene(announcer)
            true
        } catch (e: RuntimeException) {
            // An unstartable scene (e.g. not registered) must never crash
            // the app from an intent.
            Log.e(TAG, "Can't start scene from intent", e)
            false
        }
    }

    private fun findSceneClass(name: String): Class<*>? =
        try {
            Class.forName(name)
        } catch (e: ClassNotFoundException) {
            Log.e(TAG, "Can't find class $name", e)
            null
        }

    /**
     * Whether a `start_scene` intent naming `clazzName` may be
     * honoured at all. The intent may come from any app when this activity
     * is exported. Default: accept.
     */
    protected open fun acceptSceneIntent(intent: Intent, clazzName: String): Boolean = true

    /**
     * Start scene from `Intent`, it might be not safe,
     * Correct it here.
     *
     * @return `null` for do not start scene
     */
    protected open fun onStartSceneFromIntent(clazz: Class<*>, args: Bundle?): Announcer? =
        Announcer(clazz).setArgs(args)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        if (ACTION_START_SCENE != intent.action || !startSceneFromIntent(intent)) {
            onUnrecognizedIntent(intent)
        }
    }

    /**
     * Called when launch with action `android.intent.action.MAIN`
     */
    protected abstract fun getLaunchAnnouncer(): Announcer?

    /**
     * True while the subclass decides its launch scene later (it waits for
     * state that is not ready on the main thread) and starts it itself. A
     * MAIN launch with no announcer is then not an unrecognized intent.
     * Asked once, in `onCreate`, right after [getLaunchAnnouncer].
     */
    protected open fun isLaunchDeferred(): Boolean = false

    /**
     * Can't recognize intent in first time `onCreate` and `onNewIntent`,
     * null included.
     */
    protected open fun onUnrecognizedIntent(intent: Intent?) {
        // Optional hook for subclasses.
    }

    /**
     * Call `setContentView` here. Do **NOT** call `startScene` here
     */
    protected abstract fun onCreate2(savedInstanceState: Bundle?)

    // Lifecycle hooks for the host app's Activity-wide policies (window flags,
    // theme, app lock). [onCreate] is final, and these run at the points where
    // a base class between AppCompatActivity and StageActivity would run its own
    // code: right around AppCompatActivity's callback, before the stage's work.

    /** Before `AppCompatActivity.onCreate`: window flags and `setTheme` go here. */
    protected open fun onStageBeforeCreate(savedInstanceState: Bundle?) {
        // Optional hook for subclasses.
    }

    /** Right after `AppCompatActivity.onCreate`, before the stage sets itself up. */
    protected open fun onStageCreated(savedInstanceState: Bundle?) {
        // Optional hook for subclasses.
    }

    /** Right after `AppCompatActivity.onResume`, before the stage updates its back callback. */
    protected open fun onStageResumed() {
        // Optional hook for subclasses.
    }

    /** Right before `AppCompatActivity.onPause`, after the stage settled predictive back. */
    protected open fun onStagePausing() {
        // Optional hook for subclasses.
    }

    final override fun onCreate(savedInstanceState: Bundle?) {
        onStageBeforeCreate(savedInstanceState)
        super.onCreate(savedInstanceState)
        onStageCreated(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, backCallback)

        if (savedInstanceState != null) {
            stageId = savedInstanceState.getInt(KEY_STAGE_ID, IntIdGenerator.INVALID_ID)
            val list = savedInstanceState.getStringArrayList(KEY_SCENE_TAG_LIST)
            if (list != null) {
                sceneTagList.addAll(list)
                delaySceneTagList.addAll(list)
            }
            idGenerator.lazySet(savedInstanceState.getInt(KEY_NEXT_ID))
        }

        if (stageId == IntIdGenerator.INVALID_ID) {
            (applicationContext as SceneApplication).registerStageActivity(this)
        } else {
            (applicationContext as SceneApplication).registerStageActivity(this, stageId)
        }

        // Create layout
        onCreate2(savedInstanceState)

        val intent: Intent? = intent
        if (savedInstanceState == null && !startSceneFromLaunchIntent(intent)) {
            // Can't recognize intent
            onUnrecognizedIntent(intent)
        }
    }

    /**
     * @return `true` when the intent that created the stage started a scene,
     * or is a MAIN launch the subclass deferred ([isLaunchDeferred])
     */
    private fun startSceneFromLaunchIntent(intent: Intent?): Boolean {
        if (intent == null) {
            return false
        }
        val action = intent.action
        if (Intent.ACTION_MAIN == action) {
            val announcer = getLaunchAnnouncer() ?: return isLaunchDeferred()
            startScene(announcer)
            return true
        }
        return ACTION_START_SCENE == action && startSceneFromIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_STAGE_ID, stageId)
        outState.putStringArrayList(KEY_SCENE_TAG_LIST, sceneTagList)
        outState.putInt(KEY_NEXT_ID, idGenerator.getAndIncrement())
    }

    override fun onDestroy() {
        super.onDestroy()
        (applicationContext as SceneApplication).unregisterStageActivity(stageId)
    }

    open fun onSceneViewCreated(scene: SceneFragment, savedInstanceState: Bundle?) {
        // Optional hook for subclasses.
    }

    open fun onSceneViewDestroyed(scene: SceneFragment) {
        // Optional hook for subclasses.
    }

    @JvmName("onSceneDestroyed")
    internal fun onSceneDestroyed(scene: SceneFragment) {
        scene.tag?.let {
            delaySceneTagList.remove(it)
            pendingScenes.remove(it)
        }
    }

    @JvmName("onRegister")
    internal fun onRegister(id: Int) {
        stageId = id
    }

    protected open fun onTransactScene() {
        // Optional hook for subclasses.
    }

    val sceneCount: Int
        get() = sceneTagList.size

    fun getSceneLaunchMode(clazz: Class<*>): Int =
        launchModes[clazz] ?: error("Not register " + clazz.name)

    private fun newSceneInstance(clazz: Class<*>): SceneFragment = SceneFactory.create(clazz.name)

    /** Puts a scene that is about to be added on top of the stack. */
    private fun pushSceneTag(tag: String, scene: SceneFragment) {
        sceneTagList.add(tag)
        delaySceneTagList.add(tag)
        pendingScenes.keys.retainAll(sceneTagList.toSet())
        pendingScenes[tag] = scene
    }

    /**
     * The scene with [tag]: the attached fragment, or the scene started
     * under that tag whose transaction has not run yet. Asking the fragment
     * manager alone answers "no scene" for a main-looper turn after a start.
     */
    private fun sceneByTag(tag: String): Fragment? {
        val attached = supportFragmentManager.findFragmentByTag(tag)
        if (attached != null) {
            pendingScenes.remove(tag)
            return attached
        }
        return pendingScenes[tag]
    }

    /**
     * New arguments for a scene found again ([sceneByTag]). A scene the
     * fragment manager knows, attached or detached under another one, is
     * told through [SceneFragment.onNewArguments]. Only one whose own
     * transaction has not run yet has no lifecycle to tell: it starts with
     * them instead.
     */
    private fun deliverNewArguments(scene: SceneFragment, args: Bundle) {
        if (!pendingScenes.containsValue(scene)) {
            scene.onNewArguments(args)
        } else if (!supportFragmentManager.isStateSaved) {
            // The pending scene belongs to its transaction's manager already: setArguments throws after a save.
            scene.arguments = args
        } else {
            Log.w(TAG, "New arguments dropped: the scene is not attached yet and the state is saved")
        }
    }

    fun startScene(announcer: Announcer) {
        val clazz = announcer.clazz
        val args = announcer.args
        val tranHelper = announcer.tranHelper
        val launchMode = getSceneLaunchMode(clazz)

        // Check LAUNCH_MODE_SINGLE_TASK
        if (launchMode == SceneFragment.LAUNCH_MODE_SINGLE_TASK && returnToScene(clazz, args)) {
            return
        }

        // Get current fragment
        val currentScene = findCurrentScene()

        // Check LAUNCH_MODE_SINGLE_TASK
        if (currentScene != null && currentScene.javaClass == clazz &&
            launchMode == SceneFragment.LAUNCH_MODE_SINGLE_TOP
        ) {
            if (args != null) {
                deliverNewArguments(currentScene, args)
            }
            return
        }

        // Create new scene
        val newScene = newSceneInstance(clazz)
        newScene.arguments = args

        // Create new scene tag
        val newTag = idGenerator.getAndIncrement().toString()

        // Add new tag to list
        pushSceneTag(newTag, newScene)

        val transaction = supportFragmentManager.beginTransaction()
        // Animation
        if (currentScene != null) {
            if (tranHelper == null || !tranHelper.onTransition(
                    this, transaction, currentScene, newScene
                )
            ) {
                // Clear shared item
                currentScene.clearTransitions()
                newScene.clearTransitions()
                // Set default animation
                transaction.setCustomAnimations(R.anim.scene_open_enter, R.anim.scene_open_exit)
            }
            // Detach current scene
            if (!currentScene.isDetached) {
                transaction.detach(currentScene)
            } else {
                Log.e(TAG, "Current scene is detached")
            }
        }

        // Add new scene
        transaction.add(containerViewId, newScene, newTag)

        // Commit
        transaction.commitAllowingStateLoss()
        onTransactScene()
        postUpdateBackCallback()

        // Check request
        val requestFrom = announcer.requestFrom
        if (requestFrom != null) {
            newScene.addRequest(requestFrom.tag, announcer.requestCode)
        }
    }

    /**
     * LAUNCH_MODE_SINGLE_TASK: when the stack holds a [clazz] scene, removes
     * every scene above it and shows it again.
     *
     * @return `true` when such a scene was found
     */
    private fun returnToScene(clazz: Class<*>, args: Bundle?): Boolean {
        val fragmentManager = supportFragmentManager
        val n = sceneTagList.size
        for (i in 0 until n) {
            val tag = sceneTagList[i]
            val fragment = sceneByTag(tag)
            if (fragment == null) {
                Log.e(TAG, "Can't find fragment with tag: $tag")
            } else if (fragment.javaClass == clazz) { // Get it
                val transaction = fragmentManager.beginTransaction()

                // Use default animation
                transaction.setCustomAnimations(R.anim.scene_open_enter, R.anim.scene_open_exit)

                // Remove top fragments
                removeScenes(transaction, i + 1, n)

                // Remove tag from index i+1
                sceneTagList.subList(i + 1, sceneTagList.size).clear()

                // Attach fragment. A scene that had one above it is detached,
                // or will be once the transaction that covered it runs.
                if (fragment.isDetached || i < n - 1) {
                    transaction.attach(fragment)
                }

                // Commit
                transaction.commitAllowingStateLoss()
                onTransactScene()
                postUpdateBackCallback()

                // New arguments
                if (args != null && fragment is SceneFragment) {
                    deliverNewArguments(fragment, args)
                }

                return true
            }
        }
        return false
    }

    /** Adds the removal of the scenes tagged at `sceneTagList[from until to]` to [transaction]. */
    private fun removeScenes(transaction: FragmentTransaction, from: Int, to: Int) {
        for (j in from until to) {
            val topTag = sceneTagList[j]
            val topFragment = sceneByTag(topTag)
            if (null == topFragment) {
                Log.e(TAG, "Can't find fragment with tag: $topTag")
                continue
            }
            // Clear shared element
            topFragment.clearTransitions()
            // Remove it
            transaction.remove(topFragment)
        }
    }

    /** The scene of the last tag, or null when the stack is empty or that scene is gone. */
    private fun findCurrentScene(): SceneFragment? {
        if (sceneTagList.isEmpty()) {
            return null
        }
        // Get last tag
        val fragment = sceneByTag(sceneTagList.last()) ?: return null
        AssertUtils.assertTrue(SceneFragment::class.java.isInstance(fragment))
        return fragment as SceneFragment
    }

    fun startSceneFirstly(announcer: Announcer) {
        val clazz = announcer.clazz
        val args = announcer.args
        val fragmentManager = supportFragmentManager
        val launchMode = getSceneLaunchMode(clazz)
        val forceNewScene = launchMode == SceneFragment.LAUNCH_MODE_STANDARD
        var createNewScene = true
        var findScene = false
        var scene: SceneFragment? = null

        val transaction = fragmentManager.beginTransaction()

        // Set default animation
        transaction.setCustomAnimations(R.anim.scene_open_enter, R.anim.scene_open_exit)

        var findSceneTag: String? = null
        for (i in 0 until sceneTagList.size) {
            val tag = sceneTagList[i]
            val fragment = sceneByTag(tag)
            if (fragment == null) {
                Log.e(TAG, "Can't find fragment with tag: $tag")
                continue
            }

            // Clear shared element
            fragment.clearTransitions()

            // Check is target scene
            if (!forceNewScene && !findScene && isReusable(fragment, clazz, launchMode)) {
                scene = fragment as SceneFragment
                findScene = true
                createNewScene = false
                findSceneTag = tag
                if (fragment.isDetached) {
                    transaction.attach(fragment)
                }
            } else {
                // Remove it
                transaction.remove(fragment)
            }
        }

        // Handle tag list
        sceneTagList.clear()
        if (null != findSceneTag) {
            sceneTagList.add(findSceneTag)
        }

        if (createNewScene) {
            scene = newSceneInstance(clazz)
            scene.arguments = args

            // Create scene tag
            val tag = idGenerator.getAndIncrement().toString()

            // Add tag to list
            pushSceneTag(tag, scene)

            // Add scene
            transaction.add(containerViewId, scene, tag)
        }

        // Commit
        transaction.commitAllowingStateLoss()
        onTransactScene()
        postUpdateBackCallback()

        if (!createNewScene && args != null) {
            scene?.let { deliverNewArguments(it, args) }
        }
    }

    /** A [clazz] scene that startSceneFirstly may keep instead of creating one. */
    /**
     * Launch modes match the announced class EXACTLY: a subclass scene (the
     * gallery's tank mode) is never reused for its parent class.
     */
    private fun isReusable(fragment: Fragment, clazz: Class<*>, launchMode: Int): Boolean =
        fragment.javaClass == clazz && (launchMode == SceneFragment.LAUNCH_MODE_SINGLE_TASK || !fragment.isDetached)

    /** Clears shared-element and enter/exit transitions, so the default scene animations apply. */
    private fun Fragment.clearTransitions() {
        sharedElementEnterTransition = null
        sharedElementReturnTransition = null
        enterTransition = null
        exitTransition = null
    }

    @JvmName("sortSceneViews")
    internal fun sortSceneViews(views: MutableList<View>) {
        views.sortWith(sceneViewComparator)
    }

    fun finishScene(scene: SceneFragment) {
        finishScene(scene, null)
    }

    fun finishScene(scene: SceneFragment, transitionHelper: TransitionHelper?) {
        finishScene(scene.tag, transitionHelper)
    }

    private fun finishScene(tag: String?, transitionHelper: TransitionHelper?) {
        val fragmentManager = supportFragmentManager

        // Get scene (a null tag finds none)
        val scene = fragmentManager.findFragmentByTag(tag)
        if (scene == null || tag == null) {
            Log.e(TAG, "finishScene: Can't find scene by tag: $tag")
            return
        }

        // Get scene index
        val index = sceneTagList.indexOf(tag)
        if (index < 0) {
            Log.e(TAG, "finishScene: Can't find the tag in tag list: $tag")
            return
        }

        if (sceneTagList.size == 1) {
            // It is the last fragment, finish Activity now
            Log.i(TAG, "finishScene: It is the last scene, finish activity now")
            finish()
            return
        }

        var next: Fragment? = null
        if (index == sceneTagList.size - 1) {
            // It is first fragment, show the next one
            next = fragmentManager.findFragmentByTag(sceneTagList[index - 1])
        }

        val transaction = fragmentManager.beginTransaction()
        if (next != null) {
            if (transitionHelper == null || !transitionHelper.onTransition(
                    this, transaction, scene, next
                )
            ) {
                // Clear shared item
                scene.clearTransitions()
                next.clearTransitions()
                // Do not show animate if it is not the first fragment. A
                // predictive back has already animated both scenes.
                if (!skipCloseAnimation) {
                    transaction.setCustomAnimations(R.anim.scene_close_enter, R.anim.scene_close_exit)
                }
            }
            // Attach fragment
            transaction.attach(next)
        }
        transaction.remove(scene)
        transaction.commitAllowingStateLoss()
        onTransactScene()
        postUpdateBackCallback()

        // Remove tag
        sceneTagList.removeAt(index)

        // Return result
        if (scene is SceneFragment) {
            scene.returnResult(this)
        }
    }

    fun refreshTopScene() {
        val index = sceneTagList.size - 1
        if (index < 0) {
            return
        }
        val tag = sceneTagList[index]

        val fragmentManager = supportFragmentManager
        val fragment = fragmentManager.findFragmentByTag(tag)
        if (fragment == null) {
            // Tag list and FragmentManager can diverge after a post-save
            // commitAllowingStateLoss was dropped; detach(null) would NPE.
            Log.e(TAG, "refreshTopScene: Can't find fragment with tag: $tag")
            return
        }

        // Two transactions: a detach and an attach in the same one cancel out
        // and the view is never recreated (lint DetachAndAttachSameFragment).
        fragmentManager.beginTransaction().detach(fragment).commitAllowingStateLoss()
        fragmentManager.beginTransaction().attach(fragment).commitAllowingStateLoss()
        onTransactScene()
        postUpdateBackCallback()
    }

    /**
     * Back handling before the scene stack sees it (e.g. closing a drawer).
     *
     * @return `true` when consumed
     */
    protected open fun onInterceptBack(): Boolean = false

    /** Whether [onInterceptBack] would consume a back right now. */
    protected open fun hasInterceptBack(): Boolean = false

    /**
     * Whether the app has a use for back right now: something to intercept,
     * a scene to pop, or in-scene state on the root scene. When it has none,
     * back belongs to the system (back-to-home on the root task).
     */
    private fun handlesBack(): Boolean {
        if (hasInterceptBack()) {
            return true
        }
        if (sceneTagList.size > 1) {
            return true
        }
        val top = findTopScene(false)
        return top != null && top.hasInSceneBack()
    }

    /**
     * Re-reads [handlesBack] into the back callback. Called after
     * every scene transaction, every touch or key release (posted, so click
     * handlers have run) and from [SceneFragment.invalidateBack].
     */
    fun updateBackCallback() {
        backCallback.isEnabled = handlesBack()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val result = super.dispatchTouchEvent(ev)
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            postUpdateBackCallback()
        }
        return result
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val result = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) {
            postUpdateBackCallback()
        }
        return result
    }

    private fun postUpdateBackCallback() {
        val decor = window.decorView
        decor.removeCallbacks(updateBackCallbackTask)
        decor.post(updateBackCallbackTask)
    }

    override fun onResume() {
        super.onResume()
        onStageResumed()
        updateBackCallback()
    }

    /**
     * The top scene, or null. With `repair` (only from a back event,
     * never from inside a fragment callback), pending transactions run first
     * and a tag whose fragment is still gone — the tag list and the
     * FragmentManager diverged after a dropped post-save commit — is dropped,
     * so back reaches the scene below instead of doing nothing (STAB-05).
     */
    private fun findTopScene(repair: Boolean): SceneFragment? {
        val fragmentManager = supportFragmentManager
        val canRepair = repair && !fragmentManager.isStateSaved
        if (canRepair) {
            fragmentManager.executePendingTransactions()
        }
        for (i in sceneTagList.size - 1 downTo 0) {
            val tag = sceneTagList[i]
            val fragment = fragmentManager.findFragmentByTag(tag)
            if (fragment is SceneFragment) {
                return fragment
            }
            if (!canRepair) {
                return null
            }
            Log.e(TAG, "Dropping scene tag without a scene: $tag")
            sceneTagList.removeAt(i)
            delaySceneTagList.remove(tag)
            droppedStaleTag = true
        }
        return null
    }

    /**
     * One back event: [onInterceptBack], then the top scene's
     * `onBackPressed` — unless the root scene has nothing of its own to
     * do, which hands the back to the system.
     */
    private fun dispatchBack() {
        if (onInterceptBack()) {
            updateBackCallback()
            return
        }
        droppedStaleTag = false
        val scene = findTopScene(true)
        if (scene != null && droppedStaleTag) {
            // The scene this back was meant to leave was already gone, so the
            // screen showed nothing: bring back the one below and stop here.
            if (scene.isDetached) {
                supportFragmentManager.beginTransaction().attach(scene).commitAllowingStateLoss()
            }
            postUpdateBackCallback()
            return
        }
        if (scene == null || (sceneTagList.size == 1 && !scene.hasInSceneBack())) {
            // Nothing of ours to go back to (also the URL-error finish path
            // with an empty stack): the system's back, i.e. home.
            BackDispatch.passThrough(onBackPressedDispatcher, backCallback)
            updateBackCallback()
            return
        }
        scene.onBackPressed()
        updateBackCallback()
    }

    // ======== Predictive back between scenes ========

    /**
     * A back gesture started. When it would simply pop the top scene, attach
     * the scene below now so the gesture can reveal it; anything else (a
     * drawer, in-scene state, the root scene) gets no preview.
     */
    private fun startPredictiveBack() {
        endPredictAnimator()
        if (hasInterceptBack() || sceneTagList.size < 2) {
            return
        }
        val fragmentManager = supportFragmentManager
        if (fragmentManager.isStateSaved) {
            return
        }
        fragmentManager.executePendingTransactions()
        val top = findTopScene(false)
        if (top == null || top.hasInSceneBack() || top.view == null) {
            return
        }
        val belowTag = sceneTagList[sceneTagList.size - 2]
        val below = fragmentManager.findFragmentByTag(belowTag) ?: return
        predictTop = top
        predictBelow = below
        if (below.isDetached) {
            // Its view is created now but the stage's view hooks (the right
            // drawer belongs to the top scene meanwhile) wait for the commit.
            predictAttachedBelow = true
            fragmentManager.beginTransaction().attach(below).commitNow()
        }
        val topView = top.view
        // Attaching added the revealed view last, i.e. on top.
        topView?.bringToFront()
        applyPredictiveBack(0f, 0f)
    }

    /**
     * Places both scenes for gesture `progress` (0..1). `exit`
     * (0..1) runs after the gesture commits: the top scene fades out and
     * moves on to where the close animation would have left it.
     */
    private fun applyPredictiveBack(progress: Float, exit: Float) {
        predictProgress = progress
        val top = predictTop
        val below = predictBelow
        val topView = top?.view
        val belowView = below?.view
        if (topView != null) {
            val width = topView.width.toFloat()
            topView.translationX = width * (PREDICT_TOP_SHIFT * progress + PREDICT_TOP_EXIT_SHIFT * exit)
            topView.alpha = 1f - exit
        }
        if (belowView != null) {
            val width = belowView.width.toFloat()
            belowView.translationX = -width * PREDICT_BELOW_SHIFT * (1f - progress)
            belowView.alpha = PREDICT_BELOW_MIN_ALPHA + (1f - PREDICT_BELOW_MIN_ALPHA) * progress
        }
    }

    /** The gesture was released past the threshold: finish the slide, then pop. */
    private fun commitPredictiveBack() {
        val top = predictTop
        val from = predictProgress
        endPredictAnimator()
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = settleDuration(1f - from)
        animator.addUpdateListener { a ->
            val f = a.animatedValue as Float
            applyPredictiveBack(from + (1f - from) * f, f)
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                predictAnimator = null
                finishPredictiveBack(top)
            }
        })
        predictAnimator = animator
        animator.start()
    }

    /** Pops `top` without the close animation and hands the revealed scene its view hooks. */
    private fun finishPredictiveBack(top: SceneFragment?) {
        val below = predictBelow
        val belowViewPending = predictBelowViewPending
        resetPredictiveViews()
        predictTop = null
        predictBelow = null
        predictAttachedBelow = false
        predictBelowViewPending = false
        if (top == null || sceneTagList.isEmpty() ||
            top.tag != sceneTagList[sceneTagList.size - 1]
        ) {
            // The stack moved under the gesture; leave it as it is.
            updateBackCallback()
            return
        }
        skipCloseAnimation = true
        try {
            finishScene(top)
        } finally {
            skipCloseAnimation = false
        }
        val fragmentManager = supportFragmentManager
        if (!fragmentManager.isStateSaved) {
            fragmentManager.executePendingTransactions()
        }
        if (belowViewPending && below is SceneFragment && below.view != null) {
            onSceneViewCreated(below, null)
        }
    }

    /** The gesture was abandoned: slide back, then hide the revealed scene again. */
    private fun cancelPredictiveBack() {
        if (predictTop == null) {
            return
        }
        val from = predictProgress
        endPredictAnimator()
        val animator = ValueAnimator.ofFloat(from, 0f)
        animator.duration = settleDuration(from)
        animator.addUpdateListener { a -> applyPredictiveBack(a.animatedValue as Float, 0f) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                predictAnimator = null
                restoreAfterPredictiveBack()
            }
        })
        predictAnimator = animator
        animator.start()
    }

    private fun restoreAfterPredictiveBack() {
        val top = predictTop
        val below = predictBelow
        resetPredictiveViews()
        val fragmentManager = supportFragmentManager
        if (below != null && predictAttachedBelow && !below.isDetached) {
            if (!fragmentManager.isStateSaved) {
                // Still predictBelow here, so its view-destroyed hook is skipped too.
                fragmentManager.beginTransaction().detach(below).commitNow()
            }
        }
        predictTop = null
        predictBelow = null
        predictAttachedBelow = false
        predictBelowViewPending = false
        if (top != null) {
            onPredictiveBackCancelled(top)
        }
        updateBackCallback()
    }

    /** Runs a pending settle to its end at once (a new gesture, or the stage going away). */
    private fun endPredictAnimator() {
        predictAnimator?.end()
    }

    private fun resetPredictiveViews() {
        for (fragment in arrayOf<Fragment?>(predictTop, predictBelow)) {
            val view = fragment?.view
            if (view != null) {
                view.translationX = 0f
                view.alpha = 1f
            }
        }
    }

    /**
     * A predictive back was abandoned and `top` stays. The revealed
     * scene's own view setup (drawer lock, checked nav item) ran meanwhile;
     * subclasses re-apply the top scene's here.
     */
    protected open fun onPredictiveBackCancelled(top: SceneFragment) {
        // Optional hook for subclasses.
    }

    /** From SceneFragment.onViewCreated: the revealed scene's hook waits for the commit. */
    @JvmName("dispatchSceneViewCreated")
    internal fun dispatchSceneViewCreated(scene: SceneFragment, savedInstanceState: Bundle?) {
        if (scene === predictBelow) {
            predictBelowViewPending = true
            return
        }
        onSceneViewCreated(scene, savedInstanceState)
    }

    /** From SceneFragment.onDestroyView: skips a revealed view the stage was never told about. */
    @JvmName("dispatchSceneViewDestroyed")
    internal fun dispatchSceneViewDestroyed(scene: SceneFragment) {
        if (scene === predictBelow && predictBelowViewPending) {
            predictBelowViewPending = false
            return
        }
        onSceneViewDestroyed(scene)
    }

    override fun onPause() {
        // The gesture cannot outlive the screen: settle it now.
        endPredictAnimator()
        if (predictTop != null) {
            restoreAfterPredictiveBack()
        }
        onStagePausing()
        super.onPause()
    }

    fun findSceneByTag(tag: String?): SceneFragment? =
        supportFragmentManager.findFragmentByTag(tag) as SceneFragment?

    /**
     * The class of the scene on top of the stack. A scene counts from the
     * moment it is started, not from when its fragment transaction runs: a
     * caller asking "is a gate on top?" in between must not get "no scene".
     */
    val topSceneClass: Class<*>?
        get() {
            val tag = sceneTagList.lastOrNull() ?: return null
            return sceneByTag(tag)?.javaClass
        }

    override fun applyOverrideConfiguration(overrideConfiguration: Configuration?) {
        if (overrideConfiguration != null) {
            val uiMode = overrideConfiguration.uiMode
            overrideConfiguration.setTo(applicationContext.resources.configuration)
            overrideConfiguration.uiMode = uiMode
        }
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    companion object {

        private val TAG = StageActivity::class.java.simpleName

        const val ACTION_START_SCENE = "start_scene"

        const val KEY_SCENE_NAME = "stage_activity_scene_name"
        const val KEY_SCENE_ARGS = "stage_activity_scene_args"

        private const val KEY_STAGE_ID = "stage_activity_stage_id"
        private const val KEY_SCENE_TAG_LIST = "stage_activity_scene_tag_list"
        private const val KEY_NEXT_ID = "stage_activity_next_id"

        /** How far the top scene travels right, as a fraction of the width, while dragged. */
        private const val PREDICT_TOP_SHIFT = 0.2f

        /** Extra travel while it fades out after release; ends where scene_close_exit would. */
        private const val PREDICT_TOP_EXIT_SHIFT = 0.1f

        /** The revealed scene starts this far left, like scene_close_enter. */
        private const val PREDICT_BELOW_SHIFT = 0.1f
        private const val PREDICT_BELOW_MIN_ALPHA = 0.6f
        private const val PREDICT_SETTLE_MIN_MS = 100L
        private const val PREDICT_SETTLE_MAX_MS = 250L

        private val launchModes: MutableMap<Class<*>, Int> = HashMap()

        @JvmStatic
        fun registerLaunchMode(clazz: Class<*>, @SceneFragment.LaunchMode launchMode: Int) {
            check(
                launchMode == SceneFragment.LAUNCH_MODE_STANDARD ||
                    launchMode == SceneFragment.LAUNCH_MODE_SINGLE_TOP ||
                    launchMode == SceneFragment.LAUNCH_MODE_SINGLE_TASK
            ) { "Invalid launch mode: $launchMode" }
            launchModes[clazz] = launchMode
        }

        private fun settleDuration(remaining: Float): Long =
            PREDICT_SETTLE_MIN_MS +
                ((PREDICT_SETTLE_MAX_MS - PREDICT_SETTLE_MIN_MS).toFloat() * max(0f, min(1f, remaining))).toLong()
    }
}
