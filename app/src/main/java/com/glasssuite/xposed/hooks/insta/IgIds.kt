package com.glasssuite.xposed.hooks.insta

import android.view.View
import android.view.ViewGroup
import com.glasssuite.xposed.core.PackageRouter

/**
 * Dynamic resource name resolver for Instagram (`com.instagram.android`).
 * Never touches obfuscated classes — resolves stable resource entry names at runtime.
 */
internal object IgIds {

    const val PACKAGE = PackageRouter.PKG_INSTAGRAM

    val TAB_NAMES = listOf("feed_tab", "clips_tab", "direct_tab", "search_tab", "profile_tab")

    /** Tabs that launch a modal flow rather than switching tabs; taps go straight through. */
    val NO_PILL_TABS = setOf("creation_tab")

    private val ids = HashMap<String, Int>()

    fun id(view: View, name: String): Int =
        ids.getOrPut(name) {
            runCatching { view.resources.getIdentifier(name, "id", PACKAGE) }.getOrDefault(0)
        }

    fun find(root: View, name: String): View? =
        id(root, name).takeIf { it != 0 }?.let { root.findViewById(it) }

    fun nameOf(view: View): String = runCatching {
        view.resources.getResourceEntryName(view.id)
    }.getOrElse {
        view.javaClass.simpleName
    }

    fun isSelected(view: View): Boolean {
        if (view.isSelected || view.isActivated) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                if (child.isSelected || child.isActivated) return true
            }
        }
        return false
    }

    fun isAncestor(ancestor: View, view: View): Boolean {
        var p = view.parent
        while (p is View) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }
}
