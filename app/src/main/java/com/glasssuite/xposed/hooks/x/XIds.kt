package com.glasssuite.xposed.hooks.x

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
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
 * Supports:
 * 1. View-based X bottom bars (`TabLayout` / `id/tabs` — even when a top `"For you | Following"` bar
 *    shares `id/tabs` earlier in the window!, `BottomNavigationView`, or nested Horizon wrappers up to 18 levels deep).
 * 2. Jetpack Compose X bottom bars (`androidx.compose.ui.platform.ComposeView` -> `AndroidComposeView`
 *    anchored at the bottom of `MainActivity` with 3..7 horizontal navigation items).
 */
internal object XIds {

    const val PACKAGE = PackageRouter.PKG_X

    private val NAV_BAR_IDS = listOf(
        "bottom_navigation",
        "bottom_nav",
        "navigation_bar_view",
        "bottom_bar",
        "main_bottom_bar",
        "tabs",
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

    private fun findAllById(root: View, targetId: Int, out: MutableList<View>, depth: Int = 0) {
        if (targetId == 0 || depth > 20) return
        if (root.id == targetId) out += root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                root.getChildAt(i)?.let { findAllById(it, targetId, out, depth + 1) }
            }
        }
    }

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
        val isComposeBar: Boolean = false,
        val composeTabCount: Int = 0,
    )

    /**
     * Locates X's main bottom navigation bar:
     * 1. All matching candidate resource IDs (including secondary `@id/tabs` at the bottom of the window).
     * 2. Bottom-anchored geometric ViewGroup tab strip (depth <= 18).
     * 3. Bottom-anchored Jetpack Compose navigation bar (`ComposeView` -> `AndroidComposeView`).
     */
    fun findNavBar(root: View): NavCandidate? {
        val matches = ArrayList<View>(4)
        for (idName in NAV_BAR_IDS) {
            val id = resolveId(root, idName)
            if (id == 0) continue
            matches.clear()
            findAllById(root, id, matches)
            for (found in matches) {
                val vg = found as? ViewGroup ?: continue
                drillForNavCandidate(root, vg, 0)?.let { return it }
            }
        }
        scanGeometricBottomBar(root)?.let { return it }
        return scanComposeBottomBar(root)
    }

    private fun drillForNavCandidate(root: View, vg: ViewGroup, depth: Int): NavCandidate? {
        if (depth > 3 || !vg.isShown) return null
        asValidNavCandidate(root, vg)?.let { return it }
        for (i in 0 until vg.childCount) {
            val child = vg.getChildAt(i) as? ViewGroup ?: continue
            drillForNavCandidate(root, child, depth + 1)?.let { return it }
        }
        return null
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
            val isVerticalRail = vg.height > vg.width * 1.4f
            // Reject top header tabs ("For you | Following" at the top of X's Home timeline!)
            if (!isVerticalRail && centerY < rootH * 0.68f) return null
            if (!isVerticalRail && vg.height > (128f * density).roundToInt()) return null
        }
        val (menu, tabs) = extractMenuAndTabs(vg, 0)
        if (tabs.size !in 3..7) return null
        return NavCandidate(vg, menu, tabs)
    }

    fun extractMenuAndTabs(bar: ViewGroup, depth: Int = 0): Pair<ViewGroup, List<View>> {
        val visibleDirect = (0 until bar.childCount)
            .mapNotNull { bar.getChildAt(it) }
            .filter {
                it.visibility == View.VISIBLE &&
                    it.width > 0 &&
                    it.height > 0 &&
                    it !is DragLayer &&
                    !isThinDivider(bar, it)
            }

        if (visibleDirect.size in 3..7 && areHorizontalOrVerticalSiblings(bar, visibleDirect)) {
            return bar to visibleDirect
        }

        if (depth < 3) {
            for (child in visibleDirect) {
                val childVg = child as? ViewGroup ?: continue
                if (isScrollingListClass(childVg)) continue
                val (menu, innerTabs) = extractMenuAndTabs(childVg, depth + 1)
                if (innerTabs.size in 3..7) {
                    return menu to innerTabs
                }
            }
        }
        return bar to emptyList()
    }

    private fun isThinDivider(parent: ViewGroup, child: View): Boolean {
        val density = parent.resources.displayMetrics.density
        val maxDividerPx = (3.5f * density).roundToInt().coerceAtLeast(2)
        return child.height in 0..maxDividerPx && child.width >= (parent.width * 0.65f).toInt()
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
            if (abs(w - avgW) > avgW * 0.48f) return false
            if (i < items.lastIndex && items[i + 1].left <= items[i].left) return false
        }
        return true
    }

    private fun scanGeometricBottomBar(root: View): NavCandidate? {
        if (root !is ViewGroup || root.width <= 0 || root.height <= 0) return null
        val density = root.resources.displayMetrics.density
        val minW = (root.width * 0.85f).roundToInt()
        val minH = (36f * density).roundToInt()
        val maxH = (128f * density).roundToInt()
        val minBottomY = root.height - (104f * density).roundToInt()
        val loc = IntArray(2)

        fun walk(vg: ViewGroup, depth: Int): NavCandidate? {
            if (depth > 18 || !vg.isShown || isScrollingListClass(vg)) return null
            // Check deeper children first so we bind the tightest inner tab bar rather than an outer root frame
            for (i in 0 until vg.childCount) {
                val child = vg.getChildAt(i) as? ViewGroup ?: continue
                walk(child, depth + 1)?.let { return it }
            }
            if (vg.width >= minW && vg.height in minH..maxH && !containsEditText(vg)) {
                vg.getLocationInWindow(loc)
                val bottomY = loc[1] + vg.height
                if (bottomY >= minBottomY && loc[1] > (root.height * 0.70f)) {
                    val (menu, tabs) = extractMenuAndTabs(vg, 0)
                    if (tabs.size in 4..7 && tabs.any { hasIconOrDesc(it) || isSelected(it) }) {
                        return NavCandidate(vg, menu, tabs)
                    }
                }
            }
            return null
        }

        return walk(root, 0)
    }

    /**
     * Detects a bottom-anchored Jetpack Compose navigation bar (`ComposeView` -> `AndroidComposeView`)
     * used in newer X Horizon builds where the 5 bottom tabs are Compose semantics nodes rather than child Views.
     */
    private fun scanComposeBottomBar(root: View): NavCandidate? {
        if (root !is ViewGroup || root.width <= 0 || root.height <= 0) return null
        val density = root.resources.displayMetrics.density
        val minW = (root.width * 0.88f).roundToInt()
        val minH = (42f * density).roundToInt()
        val maxH = (128f * density).roundToInt()
        val minBottomY = root.height - (96f * density).roundToInt()
        val loc = IntArray(2)

        fun walk(vg: ViewGroup, depth: Int): NavCandidate? {
            if (depth > 18 || !vg.isShown) return null
            val cls = vg.javaClass.name
            if (cls == "androidx.compose.ui.platform.ComposeView" &&
                vg.width >= minW &&
                vg.height in minH..maxH
            ) {
                vg.getLocationInWindow(loc)
                val bottomY = loc[1] + vg.height
                if (bottomY >= minBottomY && loc[1] >= (root.height * 0.76f)) {
                    val androidCompose = (0 until vg.childCount)
                        .mapNotNull { vg.getChildAt(it) as? ViewGroup }
                        .firstOrNull { it.javaClass.name.contains("AndroidComposeView") }
                        ?: vg
                    val probe = probeComposeNavTabs(androidCompose)
                    if (probe != null && probe in 3..7) {
                        return NavCandidate(
                            bar = vg,
                            menuView = androidCompose,
                            tabs = emptyList(),
                            isComposeBar = true,
                            composeTabCount = probe,
                        )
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

    data class ComposeTabsState(
        val count: Int,
        val selectedIndex: Int,
    )

    /**
     * Queries a bottom `AndroidComposeView`'s `AccessibilityNodeProvider` to verify it is a
     * horizontal tab bar (no editable text input!) and read its tab count + selected index.
     */
    fun queryComposeTabsState(composeChild: View): ComposeTabsState? = runCatching {
        val provider = composeChild.accessibilityNodeProvider
        val rootNode = provider?.createAccessibilityNodeInfo(AccessibilityNodeProvider.HOST_VIEW_ID)
            ?: composeChild.createAccessibilityNodeInfo()
            ?: return null

        val items = ArrayList<Pair<Rect, Boolean>>(6)
        var hasEditable = false

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 7 || hasEditable) return
            if (node.isEditable) {
                hasEditable = true
                return
            }
            val clickableOrSelectable = node.isClickable || node.isSelected || node.isCheckable
            if (clickableOrSelectable && depth >= 1) {
                val b = Rect()
                node.getBoundsInScreen(b)
                if (b.width() > 0 && b.height() > 0 && b.width() < composeChild.width * 0.45f) {
                    items += b to node.isSelected
                    return
                }
            }
            val count = node.childCount
            for (i in 0 until count) {
                visit(node.getChild(i), depth + 1)
            }
        }

        visit(rootNode, 0)
        if (hasEditable) return null
        if (items.size in 3..7) {
            items.sortBy { it.first.centerX() }
            val sel = items.indexOfFirst { it.second }.takeIf { it >= 0 } ?: 0
            return ComposeTabsState(items.size, sel)
        }
        null
    }.getOrNull()

    private fun probeComposeNavTabs(composeChild: View): Int? {
        queryComposeTabsState(composeChild)?.let { return it.count }
        // Fallback if Compose semantics tree hasn't populated before first accessibility query,
        // only when the strip matches X's exact 5-tab bottom bar proportions (50..112dp tall, full width).
        val density = composeChild.resources.displayMetrics.density
        val hDp = composeChild.height / density
        return if (hDp in 48f..112f) 5 else null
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
