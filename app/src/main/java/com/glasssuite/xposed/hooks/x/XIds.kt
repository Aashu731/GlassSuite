package com.glasssuite.xposed.hooks.x

import android.view.View
import android.view.ViewGroup
import android.widget.Checkable
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import com.glasssuite.xposed.core.PackageRouter
import com.glasssuite.xposed.core.glass.DragLayer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dynamic runtime resource resolution and resilient bottom-bar discovery for **X** (`com.twitter.android`).
 *
 * Supports both X's `TabLayout` (`id/tabs` -> `SlidingTabIndicator`) and `BottomNavigationView` /
 * Horizon bottom bar layouts without relying on obfuscated internal class names.
 */
internal object XIds {

    const val PACKAGE = PackageRouter.PKG_X

    private val NAV_BAR_IDS = listOf(
        "tabs",
        "bottom_navigation",
        "bottom_nav",
        "navigation_bar_view",
        "bottom_bar",
        "main_bottom_bar",
        "tab_bar",
        "navigation_rail",
    )

    private val OUTER_WRAPPER_IDS = listOf(
        "bottom_bar",
        "bottom_nav_container",
        "tabs_container",
        "bottom_container",
        "footer_bar",
    )

    private val idCache = ConcurrentHashMap<String, Int>()

    fun resolveId(view: View, name: String): Int {
        val pkg = view.context.packageName.ifEmpty { PACKAGE }
        val key = "$pkg:$name"
        return idCache.getOrPut(key) {
            runCatching {
                val res = view.resources
                val appId = res.getIdentifier(name, "id", pkg)
                if (appId != 0) appId else res.getIdentifier(name, "id", null)
            }.getOrDefault(0)
        }
    }

    fun find(root: View, name: String): View? =
        resolveId(root, name).takeIf { it != 0 }?.let { root.findViewById(it) }

    fun findFirstAncestor(start: View, names: List<String>): ViewGroup? {
        val targetIds = names.mapNotNull { n -> resolveId(start, n).takeIf { it != 0 } }.toSet()
        if (targetIds.isEmpty()) return null
        var p = start.parent
        while (p is View) {
            if (p !== start && p.id in targetIds && p is ViewGroup) return p
            p = p.parent
        }
        return null
    }

    fun findOuterContainer(navBar: ViewGroup): ViewGroup =
        findFirstAncestor(navBar, OUTER_WRAPPER_IDS) ?: navBar

    fun nameOf(view: View): String = runCatching {
        if (view.id != View.NO_ID) view.resources.getResourceEntryName(view.id) else view.javaClass.simpleName
    }.getOrElse {
        view.javaClass.simpleName
    }

    fun labelOf(tab: View, fallbackIndex: Int): String {
        tab.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let {
            return it.substringBefore(',').trim()
        }
        findLabelText(tab)?.takeIf { it.isNotBlank() }?.let { return it }
        return nameOf(tab).ifBlank { "x_tab_$fallbackIndex" }
    }

    private fun findLabelText(view: View): String? {
        if (view is TextView && view.visibility == View.VISIBLE) {
            val txt = view.text?.toString()?.trim()
            if (!txt.isNullOrEmpty() && !isBadgeDigits(txt)) return txt
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                view.getChildAt(i)?.let { child ->
                    findLabelText(child)?.let { return it }
                }
            }
        }
        return null
    }

    fun isBadgeDigits(text: String): Boolean =
        text.all { it.isDigit() || it == '+' || it == '.' || it == ',' }

    fun isSelected(tab: View): Boolean {
        if (tab.isSelected || tab.isActivated || (tab is Checkable && tab.isChecked)) return true
        if (tab is ViewGroup) {
            for (i in 0 until tab.childCount) {
                val child = tab.getChildAt(i) ?: continue
                if (isSelected(child)) return true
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

    data class NavCandidate(
        val bar: ViewGroup,
        val menuView: ViewGroup,
        val tabs: List<View>,
    )

    /**
     * Locates X's main bottom navigation bar by resource ID first, with a strict bottom-anchored
     * geometric tab-strip fallback (excluding any composer/input toolbars containing `EditText`).
     */
    fun findNavBar(root: View): NavCandidate? {
        for (idName in NAV_BAR_IDS) {
            val found = find(root, idName) as? ViewGroup ?: continue
            asValidNavCandidate(root, found)?.let { return it }
            // In case `bottom_bar` wraps a divider + inner `TabLayout`, inspect its direct ViewGroup children
            for (i in 0 until found.childCount) {
                val child = found.getChildAt(i) as? ViewGroup ?: continue
                asValidNavCandidate(root, child)?.let { return it }
            }
        }
        return scanGeometricBottomBar(root)
    }

    private fun asValidNavCandidate(root: View, vg: ViewGroup): NavCandidate? {
        if (!vg.isShown || vg.width <= 0 || vg.height <= 0) return null
        if (containsEditText(vg) || isScrollingListClass(vg)) return null
        val density = vg.resources.displayMetrics.density
        val rootH = root.height
        if (rootH > 0) {
            val loc = IntArray(2)
            vg.getLocationInWindow(loc)
            val centerY = loc[1] + vg.height * 0.5f
            // Reject top header tabs ("For you | Following" at the top of X's Home screen!)
            val isVerticalRail = vg.height > vg.width * 1.4f
            if (!isVerticalRail && centerY < rootH * 0.65f) return null
            if (!isVerticalRail && vg.height > (108f * density).roundToInt()) return null
        }
        val (menu, tabs) = extractMenuAndTabs(vg)
        if (tabs.size !in 3..7) return null
        return NavCandidate(vg, menu, tabs)
    }

    fun extractMenuAndTabs(bar: ViewGroup): Pair<ViewGroup, List<View>> {
        val visibleDirect = (0 until bar.childCount)
            .mapNotNull { bar.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE && it !is DragLayer && !isThinDivider(bar, it) }

        if (visibleDirect.size in 3..7 && areHorizontalOrVerticalSiblings(bar, visibleDirect)) {
            return bar to visibleDirect
        }

        val singleGroup = visibleDirect.singleOrNull() as? ViewGroup
        if (singleGroup != null && !isScrollingListClass(singleGroup)) {
            val innerTabs = (0 until singleGroup.childCount)
                .mapNotNull { singleGroup.getChildAt(it) }
                .filter { it.visibility == View.VISIBLE && !isThinDivider(singleGroup, it) }
            if (innerTabs.size in 3..7 && areHorizontalOrVerticalSiblings(singleGroup, innerTabs)) {
                return singleGroup to innerTabs
            }
        }
        return bar to emptyList()
    }

    private fun isThinDivider(parent: ViewGroup, child: View): Boolean {
        val density = parent.resources.displayMetrics.density
        val maxDividerPx = (3f * density).roundToInt().coerceAtLeast(2)
        return child.height in 0..maxDividerPx && child.width >= (parent.width * 0.7f).toInt()
    }

    private fun areHorizontalOrVerticalSiblings(container: ViewGroup, items: List<View>): Boolean {
        if (items.size < 3) return false
        val vertical = container.height > container.width * 1.4f
        if (vertical) {
            for (i in 0 until items.lastIndex) {
                if (items[i + 1].top <= items[i].top) return false
            }
            return true
        }
        val avgW = items.map { it.width }.average().toFloat()
        if (avgW <= 0f) return false
        for (i in 0 until items.size) {
            val w = items[i].width.toFloat()
            if (abs(w - avgW) > avgW * 0.42f) return false
            if (i < items.lastIndex && items[i + 1].left <= items[i].left) return false
        }
        return true
    }

    private fun scanGeometricBottomBar(root: View): NavCandidate? {
        if (root !is ViewGroup || root.width <= 0 || root.height <= 0) return null
        val density = root.resources.displayMetrics.density
        val minW = (root.width * 0.88f).roundToInt()
        val minH = (38f * density).roundToInt()
        val maxH = (92f * density).roundToInt()
        val minBottomY = root.height - (84f * density).roundToInt()
        val loc = IntArray(2)

        fun walk(vg: ViewGroup, depth: Int): NavCandidate? {
            if (depth > 10 || !vg.isShown || isScrollingListClass(vg)) return null
            if (vg.width >= minW && vg.height in minH..maxH && !containsEditText(vg)) {
                vg.getLocationInWindow(loc)
                val bottomY = loc[1] + vg.height
                if (bottomY >= minBottomY && loc[1] > (root.height * 0.72f)) {
                    val (menu, tabs) = extractMenuAndTabs(vg)
                    if (tabs.size in 4..7 && tabs.any { hasIconOrDesc(it) || isSelected(it) }) {
                        return NavCandidate(vg, menu, tabs)
                    }
                }
            }
            for (i in 0 until vg.childCount) {
                val child = vg.getChildAt(i) as? ViewGroup ?: continue
                walk(child, depth + 1)?.let { return it }
            }
            return null
        }

        return walk(root, 0)
    }

    private fun hasIconOrDesc(v: View): Boolean {
        if (!v.contentDescription.isNullOrBlank() || v is ImageView) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (hasIconOrDesc(c)) return true
            }
        }
        return false
    }

    private fun containsEditText(v: View): Boolean {
        if (v is EditText) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (containsEditText(c)) return true
            }
        }
        return false
    }

    private fun isScrollingListClass(v: View): Boolean {
        val name = v.javaClass.name
        return name.contains("RecyclerView") ||
            name.contains("ViewPager") ||
            name.contains("ListView")
    }
}
