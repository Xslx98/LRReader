package com.lanraragi.reader.ui.reader

import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryPageView
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.framework.lib.glview.glrenderer.GLCanvas
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.glview.view.GLView
import com.lanraragi.reader.ReaderStaticsRule
import java.lang.reflect.Proxy

/**
 * A real [GalleryView] for tests of what the reader's input does to the page:
 * the test thread plays the render thread and frames are drawn to nothing, so
 * a posted page turn is applied by [position] and its direction can be read.
 */
internal class ReaderTestGallery(val layoutMode: Int) {

    private class Pages : GalleryView.Adapter() {
        override fun onBind(view: GalleryPageView, index: Int) = Unit
        override fun onUnbind(view: GalleryPageView, index: Int) = Unit
        override fun getError(): String? = null
        override fun size(): Int = SIZE
    }

    val view: GalleryView
    private val canvas = stub<GLCanvas>()

    init {
        check(ReaderStaticsRule.active) { "the test class needs @get:Rule val readerStatics = ReaderStaticsRule()" }
        view = GalleryView.Builder(ApplicationProvider.getApplicationContext(), Pages())
            .setLayoutMode(layoutMode)
            .setStartPage(START)
            .build()
        view.onAttachToRoot(stub<GLRoot>())
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(WIDTH, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(HEIGHT, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, WIDTH, HEIGHT)
        check(position() == START.toFloat()) { "the reader did not open on page $START" }
    }

    /** Where the reader is after the next frame: the page, plus how far into it in the long strip. */
    fun position(): Float {
        view.render(canvas)
        val position = view.currentScrollPosition
        return position.page + position.fraction
    }

    /** What [input] did in reading order: [FORWARD], [BACK] or [STAYED]. */
    fun moveOf(input: () -> Unit): String {
        val before = position()
        input()
        val after = position()
        return when {
            after > before -> FORWARD
            after < before -> BACK
            else -> STAYED
        }
    }

    companion object {
        const val FORWARD = "forward"
        const val BACK = "back"
        const val STAYED = "stayed"

        private const val SIZE = 40
        private const val START = 20
        private const val WIDTH = 1080
        private const val HEIGHT = 2400

        /** Answers every call with nothing: zero, false or null. */
        private inline fun <reified T : Any> stub(): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Float::class.javaPrimitiveType -> 0f
                    else -> null
                }
            } as T
    }
}
