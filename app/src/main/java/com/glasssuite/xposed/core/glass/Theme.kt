package com.glasssuite.xposed.core.glass

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup

/**
 * Resolves the host app's active theme background color (light vs dark).
 * Walks ancestors while excluding `DecorView` so OEM skins (such as MIUI/HyperOS)
 * that attach a dark background to `DecorView` do not misclassify light-themed windows.
 */
internal object Theme {

    fun backgroundColor(view: View): Int {
        val root = view.rootView
        // 1. Check sibling content containers before the bar (often carry the real feed/chat background).
        val parent = view.parent as? ViewGroup
        if (parent != null) {
            for (i in 0 until parent.childCount) {
                val sibling = parent.getChildAt(i) ?: continue
                if (sibling === view) continue
                opaqueColorOf(sibling)?.let { return it }
            }
        }
        // 2. Walk up ancestors, explicitly skipping DecorView.
        var cur: Any? = view.parent
        while (cur is View) {
            val isDecor = cur === root || cur.javaClass.name.endsWith("DecorView")
            if (!isDecor) {
                opaqueColorOf(cur)?.let { return it }
            }
            cur = cur.parent
        }
        // 3. Fall back to window uiMode night configuration, or non-MIUI root background when matching uiMode.
        val night = isNight(view)
        if (root != null) {
            opaqueColorOf(root)?.takeIf { isDark(it) == night }?.let { return it }
        }
        return if (night) Color.BLACK else Color.WHITE
    }

    private fun opaqueColorOf(view: View): Int? =
        (view.background as? ColorDrawable)?.color?.takeIf { Color.alpha(it) == 255 }

    fun isNight(view: View): Boolean =
        view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun isDark(color: Int): Boolean = Color.luminance(color) <= 0.5f

    fun pillFill(themeColor: Int, darkAlpha: Float, lightAlpha: Float): Int {
        val light = !isDark(themeColor)
        val base = if (light) Color.BLACK else Color.WHITE
        val alpha = ((if (light) lightAlpha else darkAlpha) * 255).toInt().coerceIn(0, 255)
        return Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
    }
}
