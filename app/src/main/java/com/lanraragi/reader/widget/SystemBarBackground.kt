package com.lanraragi.reader.widget

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.Window
import androidx.annotation.ColorInt
import androidx.core.view.WindowCompat
import com.lanraragi.framework.util.attrColor
import com.lanraragi.framework.util.isLightTheme

/**
 * Background for a `fitsSystemWindows` root outside MainActivity (scheme B of
 * EDGE_TO_EDGE.md): the system bars are transparent from API 35, so the root
 * paints what shows through them. Its top padding (the status bar) gets
 * [statusColor], the other padded edges (the navigation bar, at the bottom or
 * on a side) get [navigationColor], like MainActivity's DrawerLayout scrims.
 * The middle is left to the content.
 */
class SystemBarBackground(
    private val view: View,
    @ColorInt private val statusColor: Int,
    @ColorInt private val navigationColor: Int,
) : Drawable() {

    private val paint = Paint()

    override fun draw(canvas: Canvas) {
        val b = bounds
        // A side navigation bar (landscape) runs the full height, status bar
        // corner included; the status band spans what is left between.
        val left = b.left + view.paddingLeft
        val right = b.right - view.paddingRight
        fill(canvas, navigationColor, b.left, b.top, left, b.bottom)
        fill(canvas, navigationColor, right, b.top, b.right, b.bottom)
        fill(canvas, statusColor, left, b.top, right, b.top + view.paddingTop)
        fill(canvas, navigationColor, left, b.bottom - view.paddingBottom, right, b.bottom)
    }

    private fun fill(canvas: Canvas, color: Int, left: Int, top: Int, right: Int, bottom: Int) {
        if (right <= left || bottom <= top) return
        paint.color = color
        canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), paint)
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /**
         * Gives [root] the theme's status-bar colour (`colorPrimaryDark`) and
         * navigation-bar colour, and dark status and navigation icons on a light theme,
         * matching MainNavDrawer.applySystemBarColors.
         */
        fun install(window: Window, root: View) {
            val context = root.context
            root.background = SystemBarBackground(
                root,
                context.attrColor(androidx.appcompat.R.attr.colorPrimaryDark),
                context.attrColor(android.R.attr.navigationBarColor),
            )
            WindowCompat.getInsetsController(window, root).apply {
                isAppearanceLightStatusBars = context.isLightTheme()
                isAppearanceLightNavigationBars = context.isLightTheme()
            }
        }
    }
}
