package com.lanraragi.reader.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.PixelCopy
import android.view.View
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModel
import com.lanraragi.framework.util.MemoryTrim
import com.lanraragi.framework.util.MemoryTrimmable

/**
 * Carries a picture of the screen across the activity recreate of a theme
 * switch, so the new theme can be revealed from the tapped dot
 * ([ThemeRevealOverlay]) instead of the whole screen flashing over.
 *
 * MainActivity's ViewModel: Activity.recreate keeps it, so the recreated
 * activity finds the picture its predecessor took, and no other activity
 * can. [start] copies the window with [PixelCopy] (covers are HARDWARE
 * bitmaps, which a software canvas cannot draw, the same reason as
 * TankMergeAnimator), then applies the theme; the new MainActivity takes the
 * picture back with [take]. One slot, main thread only; a picture nobody
 * takes is dropped after [MAX_AGE_MS], on memory pressure or when the
 * activity is gone for good. Any failure just means a plain recreate.
 */
@MainThread
class ThemeSwitchTransition : ViewModel(), MemoryTrimmable {

    class Snapshot(
        val bitmap: Bitmap,
        /** Reveal centre, in window coordinates. */
        val centerX: Float,
        val centerY: Float,
        val takenAt: Long,
    )

    private val handler = Handler(Looper.getMainLooper())
    private var pending: Snapshot? = null
    private var inFlight = false
    private val dropExpired = Runnable { drop() }

    /**
     * Copies [activity]'s window, remembers it with [dot]'s centre, then runs
     * [apply] (store the theme, recreate). [apply] runs exactly once, also when
     * no copy is made: animations off, no laid-out window, out of memory or a
     * failed copy. A second tap while a copy is in flight is ignored; the
     * recreate is a frame away.
     */
    fun start(
        activity: Activity,
        dot: View,
        animatorsEnabled: Boolean = ValueAnimator.areAnimatorsEnabled(),
        apply: () -> Unit,
    ) {
        if (inFlight) return
        drop()
        val decor = activity.window.decorView
        if (!animatorsEnabled || decor.width <= 0 || decor.height <= 0) {
            apply()
            return
        }
        val bitmap = try {
            createBitmap(decor.width, decor.height)
        } catch (_: OutOfMemoryError) {
            apply()
            return
        }
        val location = IntArray(2)
        dot.getLocationInWindow(location)
        val centerX = location[0] + dot.width / 2f
        val centerY = location[1] + dot.height / 2f
        inFlight = true
        // The window's last buffer is still the frame before the tap; copy
        // once the frame showing the new pick is on screen.
        afterNextFrame(decor) { copy(activity, bitmap, centerX, centerY, apply) }
    }

    private fun copy(activity: Activity, bitmap: Bitmap, centerX: Float, centerY: Float, apply: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) {
            withoutPicture(bitmap, apply)
            return
        }
        val onCopied = PixelCopy.OnPixelCopyFinishedListener { result ->
            if (result == PixelCopy.SUCCESS && !activity.isFinishing && !activity.isDestroyed) {
                inFlight = false
                store(Snapshot(bitmap, centerX, centerY, SystemClock.uptimeMillis()))
                apply()
            } else {
                withoutPicture(bitmap, apply)
            }
        }
        try {
            PixelCopy.request(activity.window, bitmap, onCopied, handler)
        } catch (_: IllegalArgumentException) {
            // No surface to copy from (window not hardware accelerated or gone).
            withoutPicture(bitmap, apply)
        }
    }

    private fun withoutPicture(bitmap: Bitmap, apply: () -> Unit) {
        inFlight = false
        bitmap.recycle()
        apply()
    }

    /**
     * Runs [action] once on the main thread when the next frame of [view]'s
     * window is committed, or after [FRAME_TIMEOUT_MS] if no frame comes.
     */
    private fun afterNextFrame(view: View, action: () -> Unit) {
        var done = false
        lateinit var timeout: Runnable
        val once = {
            if (!done) {
                done = true
                handler.removeCallbacks(timeout)
                action()
            }
        }
        timeout = Runnable { once() }
        handler.postDelayed(timeout, FRAME_TIMEOUT_MS)
        view.invalidate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            view.viewTreeObserver.registerFrameCommitCallback { handler.post { once() } }
        } else {
            // No commit callback on API 28: the frame after next has the new pick.
            val choreographer = Choreographer.getInstance()
            choreographer.postFrameCallback { choreographer.postFrameCallback { once() } }
        }
    }

    /**
     * The picture, at most once, if it is not older than [MAX_AGE_MS];
     * otherwise null. The slot is empty afterwards either way.
     */
    fun take(now: Long = SystemClock.uptimeMillis()): Snapshot? {
        val snapshot = pending ?: return null
        pending = null
        handler.removeCallbacks(dropExpired)
        MemoryTrim.unregister(this)
        if (now - snapshot.takenAt > MAX_AGE_MS) {
            snapshot.bitmap.recycle()
            return null
        }
        return snapshot
    }

    @VisibleForTesting
    internal fun store(snapshot: Snapshot) {
        drop()
        pending = snapshot
        MemoryTrim.register(this)
        handler.postDelayed(dropExpired, MAX_AGE_MS)
    }

    @VisibleForTesting
    internal val hasPending: Boolean get() = pending != null

    override fun onTrimMemory(action: MemoryTrim.Action) = drop()

    /** The activity is gone for good (not recreated): nobody will take it. */
    override fun onCleared() = drop()

    private fun drop() {
        handler.removeCallbacks(dropExpired)
        MemoryTrim.unregister(this)
        pending?.bitmap?.recycle()
        pending = null
    }

    companion object {
        /** Long enough for a recreate on a slow device; a later picture is stale. */
        const val MAX_AGE_MS = 1500L

        /** A window that draws no frame for this long gets the theme without a picture. */
        private const val FRAME_TIMEOUT_MS = 250L
    }
}
