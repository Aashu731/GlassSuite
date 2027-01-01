package com.glasssuite.xposed.hooks.x

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.Checkable
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.TextView
import com.glasssuite.xposed.core.PackageRouter
import com.glasssuite.xposed.core.glass.DragLayer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dynamic runtime resource resolution and R8/AAPT2-proof bottom-bar discovery for **X** (`com.twitter.android`).
 *
 * Play Store X builds collapse resource names (`0_resource_name_obfuscated`) and R8-obfuscate
 * AndroidX, Material (`TabLayout`), and Jetpack Compose (`ComposeView`) class names.
 * Discovery therefore works 100% via un-obfuscatable `android.*` framework types, geometry,
 * and `AccessibilityNodeProvider` semantics.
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
        if (targetId == 0 || depth > 22) return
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

    /**
     * Finds the outermost dedicated bottom-bar wrapper around [navBar], even when AAPT2
     * `--collapse-resource-names` obfuscated every `R.id` in the APK!
     *
     * Climbs up through full-width, short (`<= 152dp`) footer wrappers (which hold X's opaque
     * `#FFFFFF` / `#15202B` / `#000000` background, top `1px` divider, and gesture-bar inset)
     * and stops right below X's full-screen `CoordinatorLayout` / content host.
     */
    fun findOuterContainer(navBar: ViewGroup): ViewGroup {
        findFirstAncestor(navBar, OUTER_WRAPPER_IDS)?.let { return it }

        val root = navBar.rootView
        val density = navBar.resources.displayMetrics.density
        val maxWrapperH = (152f * density).roundToInt()
        val minWrapperW = ((root?.width?.takeIf { it > 0 } ?: navBar.width) * 0.80f).roundToInt()

        var outer: ViewGroup = navBar
        var p = navBar.parent
        var hops = 0
        while (p is ViewGroup && hops < 5) {
            val isRootBoundary = p === root ||
                p.id == android.R.id.content ||
                p.javaClass.name.endsWith("DecorView")
            if (isRootBoundary) break
            if (p.height !in 1..maxWrapperH || p.width < minWrapperW || isScrollingList(p)) break
            // Stop if `p` also wraps tall timeline content
            val hasTallSibling = (0 until p.childCount).any { idx ->
                val c = p.getChildAt(idx)
                c != null && c !== outer && !isAncestor(c, navBar) && c.height > maxWrapperH
            }
            if (hasTallSibling) break
            outer = p
            p = p.parent
            hops++
        }
        return outer
    }

    /**
     * When depth-first scan matches `SlidingTabIndicator` (a `LinearLayout` inside `TabLayout`,
     * which extends `android.widget.HorizontalScrollView`), promotes `bar` to the `HorizontalScrollView`
     * so `bar` is the actual `TabLayout` rather than its inner indicator strip.
     */
    private fun promoteMatchedBar(matched: ViewGroup): ViewGroup {
        val parent = matched.parent as? ViewGroup ?: return matched
        if (parent is HorizontalScrollView) return parent
        val density = matched.resources.displayMetrics.density
        val maxBarH = (96f * density).roundToInt()
        val visibleSiblings = (0 until parent.childCount)
            .mapNotNull { parent.getChildAt(it) }
            .count { it.visibility == View.VISIBLE && it.height > (4f * density).roundToInt() }
        if (visibleSiblings == 1 &&
            parent.width >= (matched.width * 0.92f).toInt() &&
            parent.height in matched.height..maxBarH &&
            parent.id != android.R.id.content
        ) {
            if (parent.parent is HorizontalScrollView) return parent.parent as ViewGroup
            return parent
        }
        return matched
    }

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
     * 1. Resource ID matches (when resource names aren't collapsed).
     * 2. R8/AAPT2-proof geometric bottom ViewGroup tab strip (depth <= 22).
     * 3. R8/AAPT2-proof bottom Jetpack Compose navigation bar via `AccessibilityNodeProvider`.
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
        if (depth > 4 || !vg.isShown) return null
        asValidNavCandidate(root, vg)?.let { return it }
        for (i in 0 until vg.childCount) {
            val child = vg.getChildAt(i) as? ViewGroup ?: continue
            drillForNavCandidate(root, child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun asValidNavCandidate(root: View, vg: ViewGroup): NavCandidate? {
        if (!vg.isShown || vg.width <= 0 || vg.height <= 0) return null
        if (containsEditText(vg) || isScrollingList(vg)) return null
        val density = vg.resources.displayMetrics.density
        val rootH = root.height
        if (rootH > 0) {
            val loc = IntArray(2)
            vg.getLocationInWindow(loc)
            val centerY = loc[1] + vg.height * 0.5f
            val isVerticalRail = vg.height > vg.width * 1.4f
            if (!isVerticalRail && centerY < rootH * 0.66f) return null
            if (!isVerticalRail && vg.height > (148f * density).roundToInt()) return null
        }
        val (menu, tabs) = extractMenuAndTabs(vg, 0)
        if (tabs.size !in 3..7) return null
        val promotedBar = promoteMatchedBar(vg)
        return NavCandidate(promotedBar, menu, tabs)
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

        if (depth < 4) {
            for (child in visibleDirect) {
                val childVg = child as? ViewGroup ?: continue
                if (isScrollingList(childVg)) continue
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
        val maxDividerPx = (4f * density).roundToInt().coerceAtLeast(2)
        return child.height in 0..maxDividerPx && child.width >= (parent.width * 0.60f).toInt()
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
        val totalSpan = items.last().right - items.first().left
        if (container.width > 0 && totalSpan < container.width * 0.72f) return false
        for (i in items.indices) {
            val w = items[i].width.toFloat()
            if (abs(w - avgW) > avgW * 0.55f) return false
            if (i < items.lastIndex && items[i + 1].left < items[i].left + (items[i].width / 3)) return false
        }
        return true
    }

    private fun scanGeometricBottomBar(root: View): NavCandidate? {
        if (root !is ViewGroup || root.width <= 0 || root.height <= 0) return null
        val density = root.resources.displayMetrics.density
        val minW = (root.width * 0.80f).roundToInt()
        val minH = (32f * density).roundToInt()
        val maxH = (148f * density).roundToInt()
        val minBottomY = root.height - (128f * density).roundToInt()
        val loc = IntArray(2)

        fun walk(vg: ViewGroup, depth: Int): NavCandidate? {
            if (depth > 22 || !vg.isShown || isScrollingList(vg)) return null
            // Check deeper children first so we find the inner tab strip, then promote up to its bar host!
            for (i in 0 until vg.childCount) {
                val child = vg.getChildAt(i) as? ViewGroup ?: continue
                walk(child, depth + 1)?.let { return it }
            }
            if (vg.width >= minW && vg.height in minH..maxH && !containsEditText(vg)) {
                vg.getLocationInWindow(loc)
                val bottomY = loc[1] + vg.height
                if (bottomY >= minBottomY && loc[1] >= (root.height * 0.68f)) {
                    val (menu, tabs) = extractMenuAndTabs(vg, 0)
                    if (tabs.size in 3..7) {
                        val promotedBar = promoteMatchedBar(vg)
                        return NavCandidate(promotedBar, menu, tabs)
                    }
                }
            }
            return null
        }

        return walk(root, 0)
    }

    /**
     * R8-proof Jetpack Compose bottom navigation bar scanner.
     *
     * Does NOT check `"androidx.compose.ui.platform.ComposeView"` by string (which R8 renames in X!).
     * Instead inspects any bottom-anchored strip `ViewGroup` exposing an [AccessibilityNodeProvider]
     * whose semantics tree contains 3..7 horizontally ordered navigation items and no editable text field.
     */
    private fun scanComposeBottomBar(root: View): NavCandidate? {
        if (root !is ViewGroup || root.width <= 0 || root.height <= 0) return null
        val density = root.resources.displayMetrics.density
        val minW = (root.width * 0.82f).roundToInt()
        val minH = (36f * density).roundToInt()
        val maxH = (148f * density).roundToInt()
        val minBottomY = root.height - (124f * density).roundToInt()
        val loc = IntArray(2)

        fun walk(vg: ViewGroup, depth: Int): NavCandidate? {
            if (depth > 22 || !vg.isShown || isScrollingList(vg)) return null
            if (vg.width >= minW && vg.height in minH..maxH && !containsEditText(vg)) {
                vg.getLocationInWindow(loc)
                val bottomY = loc[1] + vg.height
                if (bottomY >= minBottomY && loc[1] >= (root.height * 0.70f)) {
                    val providerChild = findAccessibilityProviderView(vg, 0)
                    if (providerChild != null) {
                        val probe = probeComposeNavTabs(providerChild)
                        if (probe != null && probe in 3..7) {
                            val hostBar = if (providerChild !== vg && providerChild.parent === vg) vg else (providerChild as? ViewGroup ?: vg)
                            val menuTarget = (providerChild as? ViewGroup) ?: hostBar
                            return NavCandidate(
                                bar = hostBar,
                                menuView = menuTarget,
                                tabs = emptyList(),
                                isComposeBar = true,
                                composeTabCount = probe,
                            )
                        }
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

    private fun findAccessibilityProviderView(v: View, depth: Int): View? {
        if (depth > 3 || !v.isShown) return null
        if (v.accessibilityNodeProvider != null) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                findAccessibilityProviderView(c, depth + 1)?.let { return it }
            }
        }
        return null
    }

    data class ComposeTabsState(
        val count: Int,
        val selectedIndex: Int,
    )

    /**
     * Queries a bottom Compose view's `AccessibilityNodeProvider` (pure `android.view.accessibility.*`
     * framework API, immune to R8!) to verify it is a horizontal tab bar and read tab count + selection.
     */
    fun queryComposeTabsState(composeChild: View): ComposeTabsState? = runCatching {
        val provider = composeChild.accessibilityNodeProvider ?: return null
        val rootNode = provider.createAccessibilityNodeInfo(AccessibilityNodeProvider.HOST_VIEW_ID)
            ?: composeChild.createAccessibilityNodeInfo()
            ?: return null

        val items = ArrayList<Pair<Rect, Boolean>>(6)
        var hasEditable = false

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 8 || hasEditable) return
            if (node.isEditable) {
                hasEditable = true
                return
            }
            val clickableOrSelectable = node.isClickable || node.isSelected || node.isCheckable
            if (clickableOrSelectable && depth >= 1) {
                val b = Rect()
                node.getBoundsInScreen(b)
                if (b.width() > 0 && b.height() > 0 && b.width() < composeChild.width * 0.50f) {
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
        val vg = composeChild as? ViewGroup
        val density = composeChild.resources.displayMetrics.density
        val hDp = composeChild.height / density
        return if ((vg == null || vg.childCount == 0) && hDp in 44f..118f) 5 else null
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

    fun isScrollingList(v: View): Boolean {
        if (v !is HorizontalScrollView && (v.canScrollVertically(1) || v.canScrollVertically(-1))) {
            return true
        }
        val name = v.javaClass.name
        return name.contains("RecyclerView") ||
            name.contains("ViewPager") ||
            name.contains("ListView")
    }
}
