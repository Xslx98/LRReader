package com.lanraragi.reader.ui.reader

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View

/**
 * Who gets the reader's keys and mouse wheel: the end-of-book panel first,
 * page turning after it (#110). While the panel shows, a page key closes it
 * instead of turning the page behind it, and the rest of a wheel burst that
 * closed it turns no page either. [continuation] is null until the reader's
 * layout holds the panel.
 */
internal class ReaderInputRouter(
    private val input: GalleryInputHandler,
    private val continuation: () -> ReaderContinuationController?,
) {

    /** A key down. False leaves the key to the Activity. */
    fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (continuation()?.onKeyDown(keyCode, event, input.isReaderKey(keyCode)) == true) {
            return true
        }
        return input.handleKeyDown(keyCode, event)
    }

    /** A generic motion event on the page view: the mouse wheel. */
    fun onGenericMotion(view: View?, event: MotionEvent): Boolean =
        continuation()?.swallowsWheel(event) == true || input.handleGenericMotion(view, event)
}
