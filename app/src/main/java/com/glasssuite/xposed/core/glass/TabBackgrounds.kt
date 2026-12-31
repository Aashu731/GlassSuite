package com.glasssuite.xposed.core.glass

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap

/**
 * Hides stock active-tab indicator backgrounds (including Material/WDS active
 * pill drawables on child containers) while the spring glass pill is mounted,
 * and restores them cleanly on teardown.
 */
internal class TabBackgrounds(
    private val tabs: List<View>,
    private val clearChildIndicators: Boolean = false,
) {
    private val saved = WeakHashMap<View, Drawable>()

    fun hide() {
        for (tab in tabs) {
            stripView(tab)
            if (clearChildIndicators && tab is ViewGroup) {
                hideIndicatorChildren(tab)
            }
        }
    }

    private fun stripView(v: View) {
        val bg = v.background ?: return
        if (!saved.containsKey(v)) {
            saved[v] = bg
        }
        v.background = null
    }

    private fun hideIndicatorChildren(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) ?: continue
            val entryName = runCatching {
                if (child.id != View.NO_ID) child.resources.getResourceEntryName(child.id) else ""
            }.getOrDefault("")
            if (entryName.contains("indicator", ignoreCase = true) ||
                entryName.contains("pill", ignoreCase = true) ||
                entryName.contains("active_background", ignoreCase = true)
            ) {
                stripView(child)
            }
            if (child is ViewGroup && !entryName.contains("badge", ignoreCase = true)) {
                hideIndicatorChildren(child)
            }
        }
    }

    fun restore() {
        for ((v, bg) in saved) {
            if (v.background == null) v.background = bg
        }
        saved.clear()
    }
}
