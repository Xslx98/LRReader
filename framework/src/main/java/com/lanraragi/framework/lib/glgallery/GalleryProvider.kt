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

package com.lanraragi.framework.lib.glgallery

import android.util.LruCache
import androidx.annotation.AnyThread
import androidx.annotation.IntDef
import androidx.annotation.UiThread
import androidx.core.util.Pools
import com.lanraragi.framework.lib.glview.glrenderer.GLCanvas
import com.lanraragi.framework.lib.glview.image.ImageTexture
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.lib.image.ReaderSampling
import com.lanraragi.framework.util.MemoryTrim
import com.lanraragi.framework.util.MemoryTrimmable
import com.lanraragi.framework.util.OSUtils
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * @param cacheMaxBytes budget of the decoded-page memory cache. The app-side
 * subclass passes the device budget; tests pass a small one to exercise the
 * over-budget path.
 */
abstract class GalleryProvider protected constructor(
    cacheMaxBytes: Int,
) : MemoryTrimmable {

    /** Takes no task back once stopped, so a stopped provider pools no listener (see [stop]). */
    private val notifyTaskPool = object : Pools.SynchronizedPool<NotifyTask>(NOTIFY_TASK_POOL_SIZE) {
        override fun release(instance: NotifyTask): Boolean = !stopped && super.release(instance)
    }

    @Volatile
    private var listener: Listener? = null

    @Volatile
    private var glRoot: GLRoot? = null

    private val imageCache: ImageCache = ImageCache(cacheMaxBytes)

    private var started = false

    // Written on the UI thread in stop(), read on decoder threads in
    // notifyPageSucceed — must be volatile.
    @Volatile
    private var stopped = false

    // Page aspects learnt so far (see pageAspect). Copy-on-grow: written under
    // the lock from decoder and IO threads, read without it.
    @Volatile
    private var aspects = FloatArray(0)
    private val aspectsLock = Any()

    // Pages a decode found animated (see isAnimatedPage); kept like aspects.
    @Volatile
    private var animated = BooleanArray(0)

    // Page sizes in their files (packSize), kept like aspects; 0 = unknown.
    // A size from a decode is final (decodedSizes): a later header read,
    // which ignores EXIF orientation, never overwrites it.
    @Volatile
    private var sizes = LongArray(0)

    @Volatile
    private var decodedSizes = BooleanArray(0)

    // What the reader asked for each page (see pageRotation, isUnsplitPage):
    // bits 0..2 the turn it set (0 = none, else 1 + quarter turns), bit 3
    // shown whole. Kept like aspects; never cleared by a data change, only
    // by a remap (forgetPageAspects) and by clearPageOrientations.
    @Volatile
    private var orientations = ByteArray(0)

    // One page-sizes notification at a time (notifyPageSizesChanged).
    private val sizesNotifyPending = AtomicBoolean(false)

    /**
     * Whether split reading turns a two-page spread stored sideways upright
     * (plan-straighten-sideways-spreads-2026-12). Set by the app before
     * [start] and from its settings; a change drops every decoded page, as
     * [onPageFitChanged] does, and the caller reloads the pages.
     */
    @Volatile
    var straightenSideways = false
        private set

    /** Told when the reader turns a page or shows it whole ([rotatePage], [togglePageSplit]); any thread. */
    @Volatile
    var orientationListener: OrientationListener? = null

    /**
     * Bumped by [forgetPageAspects]: a page size or decode taken under an
     * older value belongs to what an index meant before a remap.
     */
    @Volatile
    protected var pageGeneration = 0
        private set

    @UiThread
    open fun start() {
        OSUtils.checkMainLoop()

        check(!started) { "Can't start it twice" }
        started = true
        MemoryTrim.register(this)
    }

    /**
     * Also lets go of the GLRoot (the reader's GLRootView, and through it the
     * Activity) and of the pooled notify tasks, which hold the listener: an
     * app-scoped job such as the reading-progress sync can keep a stopped
     * provider alive for a while (Neon audit 2026-12-10 A2). Notifications
     * after stop() are dropped, as with no GLRoot attached.
     */
    @UiThread
    open fun stop() {
        OSUtils.checkMainLoop()
        stopped = true
        glRoot = null
        // Empty the pool; release() refuses tasks from now on.
        while (notifyTaskPool.acquire() != null) Unit
        MemoryTrim.unregister(this)
        // Serialize with the final stopped check and insert of a late decode.
        synchronized(aspectsLock) { imageCache.clearPages() }
        ImageTexture.trimFreeTiles()
    }

    /**
     * Audit 2026-10-04 C12: give decoded pages back under memory pressure. TRIM
     * keeps at most a quarter of the device budget, aiming to free half the
     * resident bytes while retaining a spread when it fits.
     * CLEAR drops all of them. Pages on screen hold their own reference.
     * Pooled free GL tiles are pure reuse cache and go on either action
     * (audit 2026-10-13 PERF-02).
     */
    @UiThread
    override fun onTrimMemory(action: MemoryTrim.Action) {
        ImageTexture.trimFreeTiles()
        when (action) {
            MemoryTrim.Action.CLEAR -> imageCache.clearPages()
            MemoryTrim.Action.TRIM -> imageCache.trimForPressure()
            MemoryTrim.Action.NONE -> Unit
        }
    }

    /**
     * The reader's page fit changed (the new one is already what
     * [Image.pageFitSource] returns), or whether wide pages are split
     * ([Image.splitWideSource]): drop every decoded page, all sampled for
     * the old fit. Under the lock [notifyPageSucceed] checks the fit in, so a
     * decode finishing now is either evicted here or refused there.
     */
    @UiThread
    fun onPageFitChanged() {
        OSUtils.checkMainLoop()
        synchronized(aspectsLock) {
            imageCache.clearPages()
        }
    }

    @Volatile
    var sampling: ReaderSampling? = null
        private set

    @UiThread
    fun configureSampling(value: ReaderSampling) {
        OSUtils.checkMainLoop()
        synchronized(aspectsLock) {
            if (sampling == value) return
            sampling = value
            imageCache.clearPages()
        }
    }

    /** See [straightenSideways]. */
    @UiThread
    fun setStraightenSideways(on: Boolean) {
        OSUtils.checkMainLoop()
        if (straightenSideways == on) return
        synchronized(aspectsLock) {
            straightenSideways = on
            imageCache.clearPages()
        }
    }

    fun setGLRoot(glRoot: GLRoot?) {
        this.glRoot = glRoot
    }

    /**
     * Schedule [callback] to fire on the GL render thread strictly AFTER any
     * NotifyTask currently queued via [notifyDataChanged] et al has
     * been dispatched. Subclasses can use this to install a barrier that
     * fires once the render thread has consumed every pending data-change
     * notification — useful for sequencing a follow-up render-thread call
     * (e.g. setCurrentPageScrollFraction) so it cannot land in the same
     * frame as the onDataChanged that would reset the layout state.
     *
     * If GLRoot has not yet been wired up (provider not attached to an
     * Activity GL surface), or was let go in [stop], the callback runs
     * synchronously on the caller's thread to avoid silently dropping it.
     */
    @AnyThread
    protected fun postBarrierAfterPendingNotifications(callback: Runnable) {
        val glRoot = this.glRoot
        if (glRoot == null) {
            callback.run()
            return
        }
        glRoot.addOnGLIdleListener { _, _ ->
            callback.run()
            false
        }
    }

    /**
     * @return [STATE_WAIT] for wait,
     * [STATE_ERROR] for error, [getError] to get error message,
     * 0 for empty
     */
    abstract fun size(): Int

    fun request(index: Int) {
        val imageWrapper = imageCache.getForDelivery(index)
        if (imageWrapper != null && !isUnderSampled(index, imageWrapper.image)) {
            notify(NotifyTask.TYPE_SUCCEED, index, 0.0f, imageWrapper, null)
        } else {
            // A page sampled before it was found to be shown turned is too
            // small for its turned halves: decode it again.
            if (imageWrapper != null) {
                removeCache(index)
                imageCache.finishDelivery()
            }
            onRequest(index)
        }
    }

    fun forceRequest(index: Int) {
        onForceRequest(index)
    }

    fun removeCache(index: Int) {
        imageCache.removePage(index)
    }

    /**
     * @return true when a decoded image for `index` currently sits in
     * the memory cache. Lets providers skip redundant preload decodes — the
     * LruCache stays the single source of truth (the `get` also bumps
     * the entry's recency, which is desirable for pages near the reader).
     */
    fun hasCache(index: Int): Boolean = imageCache.get(index) != null

    protected abstract fun onRequest(index: Int)

    protected abstract fun onForceRequest(index: Int)

    fun cancelRequest(index: Int) {
        onCancelRequest(index)
    }

    protected abstract fun onCancelRequest(index: Int)

    abstract fun getError(): String?

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun notifyDataChanged() {
        notify(NotifyTask.TYPE_DATA_CHANGED, -1, 0.0f, null, null)
    }

    fun notifyDataChanged(index: Int) {
        notify(NotifyTask.TYPE_DATA_CHANGED, index, 0.0f, null, null)
    }

    fun notifyPageWait(index: Int) {
        notify(NotifyTask.TYPE_WAIT, index, 0.0f, null, null)
    }

    fun notifyPagePercent(index: Int, percent: Float) {
        notify(NotifyTask.TYPE_PERCENT, index, percent, null, null)
    }

    /**
     * Width / height of page [index] for the spread planner, or
     * [SpreadPlanner.UNKNOWN_ASPECT] until the page has been decoded or its
     * file header read ([recordPageBounds]). Lock-free, for the render thread.
     */
    fun pageAspect(index: Int): Float {
        val a = aspects
        return if (index >= 0 && index < a.size) a[index] else SpreadPlanner.UNKNOWN_ASPECT
    }

    /**
     * True once a decode found page [index] animated: the reader never splits
     * such a page. Lock-free, for the render thread.
     */
    fun isAnimatedPage(index: Int): Boolean {
        val a = animated
        return index >= 0 && index < a.size && a[index]
    }

    /** Whether [pageAspect] knows page [index]. */
    fun hasPageAspect(index: Int): Boolean = pageAspect(index) > SpreadPlanner.UNKNOWN_ASPECT

    /**
     * True when two-page pairing restarts at page [index], so that page
     * starts a spread (a tank member's first page). Lock-free and
     * allocation-free: the render thread asks while planning.
     */
    open fun isPairBreak(index: Int): Boolean = false

    /**
     * Learn page [index]'s size from a header-only bounds read of its file,
     * so pairing knows a wide page before it is decoded. A decode records the
     * size again, which wins if the header disagreed, and a later header
     * read never overwrites it. Ignored when the file was located under an
     * older [generation].
     */
    @AnyThread
    protected fun recordPageBounds(index: Int, width: Int, height: Int, generation: Int = pageGeneration) {
        recordPageSize(index, width, height, generation, fromDecode = false)
    }

    private fun recordPageSize(index: Int, width: Int, height: Int, generation: Int, fromDecode: Boolean) {
        // A new size can turn this page or the pages it matches.
        if (recordPageSizeLocked(index, width, height, generation, fromDecode) && straightenSideways) {
            notifyPageSizesChanged()
        }
    }

    /** True when the size changed; the caller notifies once out of the lock. */
    private fun recordPageSizeLocked(index: Int, width: Int, height: Int, generation: Int, fromDecode: Boolean): Boolean {
        if (index < 0 || width <= 0 || height <= 0) return false
        val changed: Boolean
        synchronized(aspectsLock) {
            if (generation != pageGeneration) return false
            val decoded = decodedSizes
            if (!fromDecode && index < decoded.size && decoded[index]) return false
            var a = aspects
            if (index >= a.size) {
                a = a.copyOf(grownSize(index, a.size))
            }
            a[index] = width.toFloat() / height
            // Re-publish through the volatile field so the render thread sees
            // the element written into an array it may already hold.
            aspects = a
            var s = sizes
            if (index >= s.size) {
                s = s.copyOf(grownSize(index, s.size))
            }
            val packed = packSize(width, height)
            changed = s[index] != packed
            s[index] = packed
            sizes = s
            if (fromDecode) {
                var d = decoded
                if (index >= d.size) {
                    d = d.copyOf(grownSize(index, d.size))
                }
                d[index] = true
                decodedSizes = d
            }
        }
        return changed
    }

    // Under aspectsLock.
    private fun recordAnimated(index: Int) {
        var a = animated
        if (index >= a.size) {
            a = a.copyOf(grownSize(index, a.size))
        }
        a[index] = true
        animated = a
    }

    /**
     * Drop every learnt aspect and size, and what the reader asked for each
     * page: page indices now mean other pages (a tank remap). The app sets
     * the orientations again for the new map ([setPageOrientation]).
     */
    @AnyThread
    protected fun forgetPageAspects() {
        synchronized(aspectsLock) {
            aspects = FloatArray(0)
            animated = BooleanArray(0)
            sizes = LongArray(0)
            decodedSizes = BooleanArray(0)
            orientations = ByteArray(0)
            pageGeneration++
        }
    }

    // ---- Sideways spreads and the reader's page orientations ----

    /**
     * The size of page [index] in its file, packed (see [packSize]), or 0
     * while not known. Lock-free.
     */
    private fun sourceSize(index: Int): Long {
        val s = sizes
        return if (index >= 0 && index < s.size) s[index] else 0L
    }

    /**
     * Whether page [index] is a two-page spread stored sideways: portrait,
     * its size turned matches wide pages of its book (3% on each side), and
     * more wide pages match it than portrait pages share its size, itself
     * included (plan §3). The book is the run of pages between two
     * [isPairBreak]s, so a tank's members never match each other. Never an
     * animated page. Lock-free and allocation-free, for the render thread.
     */
    fun isSidewaysSpread(index: Int): Boolean {
        val packed = sourceSize(index)
        if (packed == 0L) return false
        return isSidewaysSize(index, unpackWidth(packed), unpackHeight(packed))
    }

    // isSidewaysSpread for page [index] if it were [width] x [height]: a
    // decode asks with the size its header just gave.
    private fun isSidewaysSize(index: Int, width: Int, height: Int): Boolean {
        if (!Image.isSplitWide(height, width) || isAnimatedPage(index)) return false
        val s = sizes
        // From the page itself, even past the sizes known: a break between
        // them and the page still bounds its book.
        var start = index
        while (start > 0 && !isPairBreak(start)) start--
        var end = index + 1
        while (end < s.size && !isPairBreak(end)) end++
        var wide = 0
        // The page itself is the first portrait page of its size.
        var portrait = 1
        for (i in start until minOf(end, s.size)) {
            val packed = s[i]
            if (i == index || packed == 0L) continue
            val w = unpackWidth(packed)
            val h = unpackHeight(packed)
            if (Image.isSplitWide(w, h)) {
                if (near(w, height) && near(h, width)) wide++
            } else if (near(w, width) && near(h, height)) {
                portrait++
            }
        }
        return wide > portrait
    }

    /**
     * The turn the reader set for page [index] ([PageRotation] degrees), or
     * [ROTATION_UNSET] when it set none. Lock-free.
     */
    fun userRotation(index: Int): Int {
        val o = orientations
        if (index < 0 || index >= o.size) return ROTATION_UNSET
        val code = o[index].toInt() and ORIENTATION_TURN_MASK
        return if (code == 0) ROTATION_UNSET else (code - 1) * PageRotation.ROTATION_90
    }

    /** The turn page [index] gets without one set by the reader: 270 (counter-clockwise) for a sideways spread. */
    fun autoRotation(index: Int): Int =
        if (straightenSideways && isSidewaysSpread(index)) PageRotation.ROTATION_270 else PageRotation.ROTATION_0

    /**
     * The turn page [index] is shown at while split is in effect: the
     * reader's, else [autoRotation]; always 0 while [straightenSideways] is
     * off. Lock-free and allocation-free, for the render thread.
     */
    fun pageRotation(index: Int): Int {
        if (!straightenSideways) return PageRotation.ROTATION_0
        val user = userRotation(index)
        return if (user != ROTATION_UNSET) user else autoRotation(index)
    }

    /** True when the reader asked to see wide page [index] whole. Lock-free. */
    fun isUnsplitPage(index: Int): Boolean {
        val o = orientations
        return index >= 0 && index < o.size && (o[index].toInt() and ORIENTATION_UNSPLIT) != 0
    }

    /**
     * Turns page [index] by [delta] degrees (±90) from how it is shown, and
     * shows it split again (owner ruling D4). A turn back to [autoRotation]
     * forgets the reader's turn, so the page follows recognition again.
     */
    @AnyThread
    fun rotatePage(index: Int, delta: Int) {
        if (index < 0) return
        // Read and write in one hold: a restore on another thread is not lost.
        val user = synchronized(aspectsLock) {
            val turned = PageRotation.normalize(pageRotation(index) + delta)
            val user = if (turned == autoRotation(index)) ROTATION_UNSET else turned
            writeOrientation(index, user, unsplit = false)
            user
        }
        if (straightenSideways) notifyPageSizesChanged()
        orientationListener?.onPageOrientationChanged(index, user, false)
    }

    /** Shows wide page [index] whole, or split again; keeps its turn. */
    @AnyThread
    fun togglePageSplit(index: Int) {
        if (index < 0) return
        var unsplit = false
        val user = synchronized(aspectsLock) {
            unsplit = !isUnsplitPage(index)
            val user = userRotation(index)
            writeOrientation(index, user, unsplit)
            user
        }
        orientationListener?.onPageOrientationChanged(index, user, unsplit)
    }

    /**
     * Sets what the reader asked for page [index]: its turn ([ROTATION_UNSET]
     * for none) and whether it is shown whole. For the app restoring saved
     * orientations; tells no [orientationListener].
     */
    @AnyThread
    fun setPageOrientation(index: Int, rotation: Int, unsplit: Boolean) {
        if (index < 0) return
        synchronized(aspectsLock) { writeOrientation(index, rotation, unsplit) }
        // A turn can call for a finer decode; the slots catch up at rest.
        if (straightenSideways) notifyPageSizesChanged()
    }

    // Under aspectsLock.
    private fun writeOrientation(index: Int, rotation: Int, unsplit: Boolean) {
        val turn = if (rotation == ROTATION_UNSET) 0 else 1 + PageRotation.normalize(rotation) / PageRotation.ROTATION_90
        val code = (turn or if (unsplit) ORIENTATION_UNSPLIT else 0).toByte()
        var o = orientations
        if (index >= o.size) {
            if (code.toInt() == 0) return
            o = o.copyOf(grownSize(index, o.size))
        }
        o[index] = code
        orientations = o
    }

    /**
     * Whether a reader decode of page [index], [width] x [height] in its
     * file, is sampled turned: the page will be shown at a quarter turn.
     * Pass it to [Image.decode] as the sideways predicate, through
     * [sidewaysPredicate].
     */
    @AnyThread
    fun turnsForDecode(index: Int, width: Int, height: Int): Boolean {
        if (!straightenSideways) return false
        val user = userRotation(index)
        if (user != ROTATION_UNSET) return PageRotation.isQuarter(user)
        return isSidewaysSize(index, width, height)
    }

    /** [turnsForDecode] for page [index], as [Image.decode]'s sideways predicate. */
    @AnyThread
    fun sidewaysPredicate(index: Int): (Int, Int) -> Boolean = { width, height -> turnsForDecode(index, width, height) }

    // A page sampled unturned that is now shown turned and split needs a
    // finer decode. A page sampled turned is always fine (plan §6): a turn
    // back or the switch off never decodes again.
    private fun isUnderSampled(index: Int, image: Image?): Boolean {
        // Without a header size the predicate was never asked: refusing would never end.
        if (image == null || image.readerRotated || !image.sourceFromHeader) return false
        if (image.readerFit == null || !image.readerSplitWide) return false
        val w = image.sourceWidth
        val h = image.sourceHeight
        return Image.isSplitWide(h, w) && turnsForDecode(index, w, h)
    }

    /**
     * After [notifyPageSucceed] refused [image]: true when it was refused as
     * sampled unturned for a page now shown turned and split. The caller then
     * decodes the page again, once, with [sidewaysPredicate]. False once the
     * pages were remapped since [generation] (the decode was for another page;
     * the rebind asks again).
     */
    @AnyThread
    fun isRefusedAsUnderSampled(index: Int, image: Image, generation: Int = pageGeneration): Boolean =
        generation == pageGeneration && isUnderSampled(index, image)

    /**
     * Tells the render thread, once per batch, that page sizes or turns
     * changed (see [Listener.onPageSizesChanged]): the pages on screen may
     * now be turned differently. Dropped with no GLRoot or once stopped.
     */
    private fun notifyPageSizesChanged() {
        // Only the split pager reacts. Sizes are still recorded for a later switch.
        if (!(sampling?.splitWide ?: Image.splitWideSource())) return
        val listener = this.listener ?: return
        val glRoot = this.glRoot ?: return
        if (stopped || !sizesNotifyPending.compareAndSet(false, true)) return
        glRoot.addOnGLIdleListener { _, _ ->
            sizesNotifyPending.set(false)
            listener.onPageSizesChanged()
            false
        }
    }

    /**
     * Publish page [index]'s decoded [image]. Returns false, and leaves
     * [image] to the caller, when the page was located under an older
     * [generation] ([index] now means another page), when it was sampled
     * for a reader fit or split setting that is no longer the reader's
     * ([Image.readerFit], [Image.readerSplitWide]), or when it was sampled
     * unturned for a page now shown turned and split ([isRefusedAsUnderSampled]
     * tells this case apart, so the caller can decode it again): the
     * caller treats it as a cancelled job, so a page bound meanwhile is asked
     * for again. The checks and the cache entry share one lock hold with
     * [forgetPageAspects] and [onPageFitChanged], so a remap or a fit change
     * that then empties the cache cannot miss an entry from before it.
     */
    fun notifyPageSucceed(index: Int, image: Image, generation: Int = pageGeneration): Boolean {
        val sizeChanged: Boolean
        val imageWrapper = synchronized(aspectsLock) {
            if (generation != pageGeneration) return false
            val fit = image.readerFit
            val activeFit = sampling?.fit ?: Image.pageFitSource()
            val activeSplit = sampling?.splitWide ?: Image.splitWideSource()
            if (fit != null && (fit != activeFit || image.readerSplitWide != activeSplit)) {
                return false
            }
            sizeChanged = recordPageSizeLocked(
                index, image.sourceWidth, image.sourceHeight, generation, fromDecode = true,
            )
            // Before the under-sampled check: an animated page is never
            // turned, so it must not be refused as sampled unturned.
            if (image.animated) recordAnimated(index)
            if (isUnderSampled(index, image)) {
                // Sampled before the page was found to be shown turned.
                return@synchronized null
            }
            val wrapper = ImageWrapper(image)
            if (stopped) {
                // A decode completing after stop() must not repopulate the
                // already-evicted cache — nothing would evict the entry again and
                // the page would be retained until the provider graph is GC'd.
                // Recycle it instead (release at zero references recycles the
                // underlying Image, animated or not).
                wrapper.release()
                return true
            }
            imageCache.add(index, wrapper)
            wrapper
        }
        if (imageWrapper == null) {
            // A refused decode has no delivery to carry the size change.
            if (sizeChanged && straightenSideways) notifyPageSizesChanged()
            return false
        }
        notify(NotifyTask.TYPE_SUCCEED, index, 0.0f, imageWrapper, null, sizeChanged && straightenSideways)
        return true
    }

    fun notifyPageSucceed(index: Int, image: ImageWrapper) {
        imageCache.beginDelivery()
        notify(NotifyTask.TYPE_SUCCEED, index, 0.0f, image, null)
    }

    fun notifyPageFailed(index: Int, error: String?) {
        notify(NotifyTask.TYPE_FAILED, index, 0.0f, null, error)
    }

    private fun notify(
        @NotifyTask.Type type: Int,
        index: Int,
        percent: Float,
        image: ImageWrapper?,
        error: String?,
        sizeChanged: Boolean = false,
    ) {
        val listener = this.listener
        val glRoot = this.glRoot
        if (listener == null || glRoot == null || stopped) {
            // The provider is being torn down (listener/GLRoot already cleared)
            // yet an in-flight decode still completed. A successful animated
            // page is never retained by imageCache (see ImageCache.add), so if
            // we drop the notification here nothing will ever recycle its
            // native image. Release it to free the underlying Image. The same
            // holds for a page bigger than the cache budget. Cached pages are
            // owned by the cache and must NOT be released.
            if (image != null) {
                if (image.isUncached) image.release()
                imageCache.finishDelivery()
            }
            return
        }

        val task = notifyTaskPool.acquire() ?: NotifyTask(listener, notifyTaskPool, imageCache)
        task.setData(type, index, percent, image, error)
        // A separate size task can take the uploader's last idle slot before a
        // pending frame. Recheck split slots in the same callback as the image.
        if (sizeChanged && (sampling?.splitWide ?: Image.splitWideSource()) &&
            sizesNotifyPending.compareAndSet(false, true)
        ) {
            task.pendingSizes = sizesNotifyPending
        }
        glRoot.addOnGLIdleListener(task)
    }

    private class NotifyTask(
        private val listener: Listener,
        private val pool: Pools.Pool<NotifyTask>,
        private val cache: ImageCache,
    ) : GLRoot.OnGLIdleListener {

        @IntDef(TYPE_DATA_CHANGED, TYPE_WAIT, TYPE_PERCENT, TYPE_SUCCEED, TYPE_FAILED)
        @Retention(AnnotationRetention.SOURCE)
        annotation class Type

        @Type
        private var type = 0
        private var index = 0
        private var percent = 0f
        private var image: ImageWrapper? = null
        private var error: String? = null
        var pendingSizes: AtomicBoolean? = null

        fun setData(@Type type: Int, index: Int, percent: Float, image: ImageWrapper?, error: String?) {
            this.type = type
            this.index = index
            this.percent = percent
            this.image = image
            this.error = error
        }

        override fun onGLIdle(canvas: GLCanvas?, renderRequested: Boolean): Boolean {
            try {
                deliver()
            } finally {
                if (image != null) cache.finishDelivery()
                image = null
                error = null
                pool.release(this)
            }
            return false
        }

        private fun deliver() {
            pendingSizes?.let {
                pendingSizes = null
                it.set(false)
                listener.onPageSizesChanged()
            }
            when (type) {
                TYPE_DATA_CHANGED -> if (index < 0) {
                    listener.onDataChanged()
                } else {
                    listener.onDataChanged(index)
                }
                TYPE_WAIT -> listener.onPageWait(index)
                TYPE_PERCENT -> listener.onPagePercent(index, percent)
                // notifyPageSucceed always passes an image.
                TYPE_SUCCEED -> image?.let { listener.onPageSucceed(index, it) }
                TYPE_FAILED -> listener.onPageFailed(index, error)
            }
        }

        companion object {
            const val TYPE_DATA_CHANGED = 0
            const val TYPE_WAIT = 1
            const val TYPE_PERCENT = 2
            const val TYPE_SUCCEED = 3
            const val TYPE_FAILED = 4
        }
    }

    // Budget: MemoryTrim.readerCacheBytes (RAM/12, 64..256 MB, 96 MB on
    // low-RAM devices). A FIT page decodes near screen size (Image
    // readerSampleSize), about 10-15 MB as ARGB_8888.
    private class ImageCache(maxBytes: Int) : LruCache<Int, ImageWrapper>(maxBytes) {
        // All mutations share this monitor, including replacement callbacks.
        private var entries = 0
        private var pending = 0

        @Synchronized
        fun beginDelivery() {
            pending++
        }

        @Synchronized
        fun getForDelivery(index: Int): ImageWrapper? = get(index)?.also { pending++ }

        // Delay only the soft limit until queued GL callbacks have had a
        // chance to take a view reference. A scroll window can bind more
        // than three spreads at once. The hard ceiling and trim always win.
        @Synchronized
        fun finishDelivery() {
            pending--
            if (pending == 0) trimExcess(PAGER_PAGES, SOFT_CACHE_BYTES)
        }

        @Synchronized
        fun trimForPressure() {
            val target = size() / 2
            trimToSize(maxSize() / 4)
            trimExcess(2, target)
        }

        private fun trimExcess(keep: Int, target: Int) {
            // Evict one oldest entry at a time without copying the LRU map.
            while (entries > keep && size() > target) trimToSize(size() - 1)
        }

        @Synchronized
        fun clearPages() = evictAll()

        @Synchronized
        fun removePage(index: Int) {
            remove(index)
        }

        @Synchronized
        fun add(key: Int, value: ImageWrapper) {
            pending++
            if (value.animated) {
                return
            }
            if (sizeOf(key, value) > maxSize()) {
                // Audit 2026-10-06 N3: LruCache.trimToSize would evict an entry
                // bigger than the whole budget the moment it is put, releasing
                // it to zero references (recycled) before the GL thread can
                // obtain it — the adapter then re-requested the page forever.
                // Hand it over uncached instead, like an animated page.
                value.markCacheBypassed()
                return
            }
            if (value.obtain()) {
                entries++
                put(key, value)
            }
        }

        // Includes the ARGB upload copy of high bit depth sources.
        override fun sizeOf(key: Int, value: ImageWrapper): Int = value.byteCount

        override fun entryRemoved(evicted: Boolean, key: Int, oldValue: ImageWrapper?, newValue: ImageWrapper?) {
            entries--
            oldValue?.release()
        }
    }

    /** Told what the reader asked for a page; see [orientationListener]. */
    fun interface OrientationListener {
        /** [rotation] is [ROTATION_UNSET] when the page follows recognition again. */
        fun onPageOrientationChanged(index: Int, rotation: Int, unsplit: Boolean)
    }

    interface Listener {

        fun onDataChanged()

        /**
         * Page sizes or the reader's turns changed: pages on screen may now
         * be turned or split differently. Coalesced; on the render thread.
         */
        fun onPageSizesChanged() {}

        fun onPageWait(index: Int)

        fun onPagePercent(index: Int, percent: Float)

        fun onPageSucceed(index: Int, image: ImageWrapper)

        fun onPageFailed(index: Int, error: String?)

        fun onDataChanged(index: Int)
    }

    companion object {
        const val STATE_WAIT = -1
        const val STATE_ERROR = -2

        /** [userRotation]: the reader set no turn for the page. */
        const val ROTATION_UNSET = -1

        private const val MIN_ASPECTS = 64
        private const val PAGER_PAGES = 3 * 2
        private const val SOFT_CACHE_BYTES = 16 * 1024 * 1024
        private const val NOTIFY_TASK_POOL_SIZE = 5

        private const val ORIENTATION_TURN_MASK = 0x7
        private const val ORIENTATION_UNSPLIT = 0x8

        // Sizes match within 3% on each side (owner ruling D2).
        private const val SIZE_TOLERANCE_PERCENT = 3

        private fun grownSize(index: Int, size: Int): Int = maxOf(index + 1, size * 2, MIN_ASPECTS)

        private fun packSize(width: Int, height: Int): Long =
            (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)

        private fun unpackWidth(packed: Long): Int = (packed ushr 32).toInt()

        private fun unpackHeight(packed: Long): Int = packed.toInt()

        private fun near(value: Int, target: Int): Boolean =
            abs(value - target) * 100L <= SIZE_TOLERANCE_PERCENT.toLong() * target
    }
}
