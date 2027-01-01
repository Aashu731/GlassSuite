package com.glasssuite.xposed.hooks.x

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewStub
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.glasssuite.xposed.core.Debug
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.glass.BarTransform
import com.glasssuite.xposed.core.glass.CapsuleDrawable
import com.glasssuite.xposed.core.glass.DragLayer
import com.glasssuite.xposed.core.glass.ScrollBus
import com.glasssuite.xposed.core.glass.TabBackgrounds
import com.glasssuite.xposed.core.glass.Theme
import com.glasssuite.xposed.core.glass.VideoBlur
import com.glasssuite.xposed.core.glass.pill.PillFollower
import com.glasssuite.xposed.core.glass.pill.PillHost
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.GlassParams
import com.glasssuite.xposed.core.settings.Settings
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Floating AGSL liquid-glass capsule and concentric `RenderThread` spring pill for **X** (`com.twitter.android`).
 *
 * Key behaviours:
 * - Supports X's `TabLayout` (`id/tabs`) and `BottomNavigationView` / Horizon bottom navigation bars.
 * - Matches X's Light (`#FFFFFF`), Dim (`#15202B`), and Lights Out (`#000000`) themes dynamically.
 * - Keeps unread count / notification dot badges intact, suppresses top hairline dividers and
 *   `TabLayout` underline indicators, and lifts X's `+` Compose FAB cleanly above `capsuleTop`.
 */
internal class XTabBar private constructor(
    private val bar: ViewGroup,
    private val menuView: ViewGroup,
    private val tabs: List<View>,
    private val outerContainer: ViewGroup,
    private val verticalRail: Boolean,
    private val isComposeBar: Boolean,
) {
    private val density = bar.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val renderThread = GlassParams.RENDER_THREAD
    private val drawsCapsule = GlassParams.FLOATING_BAR || verticalRail

    private val initialBarHeight = bar.height.coerceAtLeast(1)
    private val initialOuterHeight = outerContainer.height.coerceAtLeast(initialBarHeight)
    private val initialBarLpHeight = bar.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
    private val initialOuterLpHeight = outerContainer.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
    private val initialBarMinHeight = bar.minimumHeight
    private val initialMenuLpHeight = menuView.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
    private val initialOuterBottomMargin =
        (outerContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
    private val initialOuterTopMargin =
        (outerContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
    private val originalBarPadding = intArrayOf(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bar.paddingBottom)
    private val originalBarBackground: Drawable? = bar.background
    private val initialBarBgColor: Int? = detectInitialOpaqueBarColor()

    private data class WrapperState(
        val background: Drawable?,
        val clipToOutline: Boolean,
        val outlineProvider: ViewOutlineProvider?,
        val clipChildren: Boolean,
        val clipToPadding: Boolean,
        val elevation: Float,
    )

    private data class CenteredViewState(
        val topMargin: Int,
        val bottomMargin: Int,
        val paddingTop: Int,
        val paddingBottom: Int,
        val frameGravity: Int?,
    )

    private val savedWrappers = HashMap<ViewGroup, WrapperState>()
    private val savedAncestorClips = HashMap<ViewGroup, Pair<Boolean, Boolean>>()
    private val savedContentMargins = HashMap<View, Int>()
    private val hiddenLabelViews = HashMap<View, Int>()
    private val centeredIconStates = HashMap<View, CenteredViewState>()
    private val hiddenDividers = ArrayList<View>()
    private var savedTabIndicatorDrawable: Drawable? = null
    private var clearedTabIndicator = false
    private val composeKnockoutShader = if (isComposeBar) RuntimeShader(COMPOSE_BG_KNOCKOUT_AGSL) else null
    private var lastAppliedKnockoutColor: Int = Int.MIN_VALUE
    private var lastComposeA11yPollMs = 0L

    private var themeColor = resolveActiveThemeColor()
    private val transform = BarTransform(bar, vertical = verticalRail, renderThread = renderThread)
    private val capsule = CapsuleDrawable(
        bar = bar,
        sources = ::backdropSources,
        themeColor = { themeColor },
        transform = transform,
        shape = ::capsuleInBar,
        anchorView = { outerContainer },
    )
    private val pill = PillHost(
        bar = bar,
        tabs = tabs,
        vertical = verticalRail,
        initialIndex = selectedIndex() ?: 0,
        renderThread = renderThread,
        capsule = ::capsuleInBar,
        contentWidthMeasurer = null,
    )
    private val follower = PillFollower(
        view = bar,
        motion = pill.motion,
        selected = ::selectedIndex,
        nameOf = { XIds.labelOf(tabs[it], it) },
    )
    private val videoBlur = if (drawsCapsule && !verticalRail) VideoBlur(bar, ::capsuleInWindow) else null
    private val tabBackgrounds = TabBackgrounds(tabs, clearChildIndicators = true)
    private val fabLifter = XFabLifter(bar, outerContainer)
    private var dragLayer: DragLayer? = null

    private var windowObserver: ViewTreeObserver? = null
    private var settingsVersion = Settings.version
    private var cancelledFrames = 0
    private val capsuleRect = RectF()
    private val matrix = Matrix()
    private val loc = IntArray(2)

    private var scrollAccum = 0
    private val scrollListener = ScrollBus.Listener { view, dy -> onContentScroll(view, dy) }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        var draw = true
        Trace.beginSection("GlassSuite:xFrame")
        safe("X bar frame") { draw = onPreDraw() }
        Trace.endSection()
        draw
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            safe("tearing down X bar") { uninstall("detached from window") }
        }
    }

    private fun detectInitialOpaqueBarColor(): Int? {
        var cur: Any? = menuView
        while (cur is View) {
            val cd = cur.background as? ColorDrawable
            if (cd != null && Color.alpha(cd.color) >= 240) {
                return cd.color or (0xFF shl 24)
            }
            if (cur === outerContainer) break
            cur = cur.parent
        }
        return null
    }

    private fun resolveActiveThemeColor(): Int {
        val live = Theme.backgroundColor(outerContainer)
        // Prefer X's exact captured bar surface color (#FFFFFF Light, #15202B Dim, #000000 Lights Out)
        // whenever its dark/light polarity agrees with the active window theme!
        if (initialBarBgColor != null && Theme.isDark(initialBarBgColor) == Theme.isDark(live)) {
            return initialBarBgColor
        }
        return live
    }

    private fun capsuleHeightPx(): Int = dp(GlassParams.CAPSULE_HEIGHT_DP).roundToInt().coerceAtLeast(1)

    private fun install() {
        installed[bar] = this
        prepareWrappersAndContent()
        if (isComposeBar) {
            layoutVirtualComposeSlots()
            applyComposeBackgroundKnockout()
        } else {
            suppressTabLayoutUnderline()
            hideTabLabelsAndCenterIcons()
        }
        enforceLayout()
        if (drawsCapsule) bar.background = capsule
        tabBackgrounds.hide()
        pill.attach()
        pill.view.color = pillColor()

        if (GlassParams.PILL_DRAG) {
            findDragHost()?.let { host ->
                dragLayer = DragLayer(
                    context = bar.context,
                    bar = bar,
                    tabs = tabs,
                    motion = pill.motion,
                    press = transform,
                    vertical = verticalRail,
                    capsule = ::capsuleInBar,
                ).also {
                    host.addView(
                        it,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
            }
        }

        if (drawsCapsule && !verticalRail && GlassParams.COMPACT_ON_SCROLL) {
            ScrollBus.add(scrollListener)
        }
        windowObserver = bar.viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
        bar.addOnAttachStateChangeListener(attachListener)
        GlassLog.i(
            "X liquid glass installed: mode=${if (verticalRail) "rail" else "bottom"}, " +
                "height=${capsuleHeightPx()}px, ${tabs.size} tabs, theme=#${Integer.toHexString(themeColor)}, " +
                "RenderThread=${pill.motion.usesRenderThread}",
        )
    }

    private fun layoutVirtualComposeSlots() {
        if (!isComposeBar || tabs.isEmpty() || bar.width <= 0) return
        val sidePad = dp(GlassParams.CAPSULE_MARGIN_H_DP + GlassParams.CAPSULE_PADDING_H_DP).roundToInt()
        val innerW = (bar.width - sidePad * 2).coerceAtLeast(tabs.size)
        val wantH = capsuleHeightPx()
        val count = tabs.size
        for (i in 0 until count) {
            val l = sidePad + (innerW * i) / count
            val r = sidePad + (innerW * (i + 1)) / count
            val slot = tabs[i]
            if (slot.left != l || slot.right != r || slot.top != 0 || slot.bottom != wantH) {
                slot.layout(l, 0, r, wantH)
            }
        }
    }

    private fun applyComposeBackgroundKnockout() {
        val shader = composeKnockoutShader ?: return
        if (themeColor == lastAppliedKnockoutColor) return
        lastAppliedKnockoutColor = themeColor
        val r = Color.red(themeColor) / 255f
        val g = Color.green(themeColor) / 255f
        val b = Color.blue(themeColor) / 255f
        val target = if (menuView !== bar) menuView else bar
        runCatching {
            shader.setFloatUniform("bgColor", r, g, b)
            target.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        }
    }

    private fun clearComposeBackgroundKnockout() {
        if (!isComposeBar) return
        val target = if (menuView !== bar) menuView else bar
        runCatching { target.setRenderEffect(null) }
        lastAppliedKnockoutColor = Int.MIN_VALUE
    }

    private fun pollComposeSelection() {
        if (!isComposeBar) return
        val now = SystemClock.uptimeMillis()
        if (now - lastComposeA11yPollMs < 220L) return
        lastComposeA11yPollMs = now
        val state = XIds.queryComposeTabsState(menuView) ?: return
        val sel = state.selectedIndex.coerceIn(0, tabs.lastIndex)
        for (i in tabs.indices) {
            tabs[i].isSelected = (i == sel)
        }
    }

    private fun suppressTabLayoutUnderline() {
        runCatching {
            val getInd = bar.javaClass.getMethod("getTabSelectedIndicator")
            val setInd = bar.javaClass.getMethod("setSelectedTabIndicator", Drawable::class.java)
            savedTabIndicatorDrawable = getInd.invoke(bar) as? Drawable
            setInd.invoke(bar, null as Drawable?)
            clearedTabIndicator = true
        }
    }

    private fun restoreTabLayoutUnderline() {
        if (!clearedTabIndicator) return
        clearedTabIndicator = false
        runCatching {
            val setInd = bar.javaClass.getMethod("setSelectedTabIndicator", Drawable::class.java)
            setInd.invoke(bar, savedTabIndicatorDrawable)
        }
        savedTabIndicatorDrawable = null
    }

    private fun findDragHost(): FrameLayout? {
        var cur: Any? = outerContainer.parent ?: bar.parent
        while (cur is View) {
            if (cur is FrameLayout && cur !is HorizontalScrollView && cur !is ScrollView) return cur
            cur = cur.parent
        }
        return null
    }

    private fun isBadgeView(v: View): Boolean {
        val entry = runCatching {
            if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else ""
        }.getOrDefault("")
        if (entry.contains("badge", ignoreCase = true) ||
            entry.contains("count", ignoreCase = true) ||
            entry.contains("dot", ignoreCase = true) ||
            entry.contains("unread", ignoreCase = true)
        ) {
            return true
        }
        if (v is TextView) {
            val txt = v.text?.toString()?.trim().orEmpty()
            if (txt.isNotEmpty() && XIds.isBadgeDigits(txt)) return true
        }
        return false
    }

    private fun hideTabLabelsAndCenterIcons() {
        if (verticalRail) return
        for (tab in tabs) {
            if (tab !is ViewGroup) continue
            stripPaddingAndCenterTab(tab)
            hideLabelsRecursive(tab)
            centerIconsRecursive(tab)
        }
    }

    private fun stripPaddingAndCenterTab(tab: ViewGroup) {
        if (tab !in centeredIconStates) {
            val lp = tab.layoutParams
            centeredIconStates[tab] = CenteredViewState(
                topMargin = (lp as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0,
                bottomMargin = (lp as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0,
                paddingTop = tab.paddingTop,
                paddingBottom = tab.paddingBottom,
                frameGravity = (lp as? FrameLayout.LayoutParams)?.gravity,
            )
        }
        if (tab.paddingTop != 0 || tab.paddingBottom != 0) {
            tab.setPadding(tab.paddingLeft, 0, tab.paddingRight, 0)
        }
        if (tab is LinearLayout && tab.gravity != Gravity.CENTER) {
            tab.gravity = Gravity.CENTER
        }
    }

    private fun hideLabelsRecursive(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) ?: continue
            if (isBadgeView(child)) continue

            val entry = runCatching {
                if (child.id != View.NO_ID) child.resources.getResourceEntryName(child.id) else ""
            }.getOrDefault("")

            if (entry.contains("label", ignoreCase = true) || child is TextView) {
                if (child !in hiddenLabelViews) hiddenLabelViews[child] = child.visibility
                if (child.visibility != View.GONE) child.visibility = View.GONE
                continue
            }
            if (child is ViewGroup) hideLabelsRecursive(child)
        }
    }

    private fun centerIconsRecursive(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) ?: continue
            if (child.visibility == View.GONE || isBadgeView(child)) continue

            val entry = runCatching {
                if (child.id != View.NO_ID) child.resources.getResourceEntryName(child.id) else ""
            }.getOrDefault("")

            val isIconTarget = child is ImageView ||
                entry.contains("icon", ignoreCase = true) ||
                entry.contains("image", ignoreCase = true)

            if (isIconTarget) {
                val lp = child.layoutParams
                if (child !in centeredIconStates) {
                    centeredIconStates[child] = CenteredViewState(
                        topMargin = (lp as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0,
                        bottomMargin = (lp as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0,
                        paddingTop = child.paddingTop,
                        paddingBottom = child.paddingBottom,
                        frameGravity = (lp as? FrameLayout.LayoutParams)?.gravity,
                    )
                }
                var lpChanged = false
                if (lp is ViewGroup.MarginLayoutParams && (lp.topMargin != 0 || lp.bottomMargin != 0)) {
                    lp.topMargin = 0
                    lp.bottomMargin = 0
                    lpChanged = true
                }
                if (lp is FrameLayout.LayoutParams && lp.gravity != Gravity.CENTER) {
                    lp.gravity = Gravity.CENTER
                    lpChanged = true
                }
                if (lpChanged) child.layoutParams = lp
                if (child.paddingTop != 0 || child.paddingBottom != 0) {
                    child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                }
            }
            if (child is ViewGroup) centerIconsRecursive(child)
        }
    }

    private fun prepareWrappersAndContent() {
        val wrappers = LinkedHashSet<ViewGroup>()
        if (menuView !== bar) wrappers += menuView
        var cur: Any? = bar
        while (cur is ViewGroup) {
            wrappers += cur
            if (cur === outerContainer) break
            cur = cur.parent
        }
        wrappers += outerContainer

        for (w in wrappers) {
            if (w !in savedWrappers) {
                savedWrappers[w] = WrapperState(
                    background = w.background,
                    clipToOutline = w.clipToOutline,
                    outlineProvider = w.outlineProvider,
                    clipChildren = w.clipChildren,
                    clipToPadding = w.clipToPadding,
                    elevation = w.elevation,
                )
            }
            w.clipToOutline = false
            w.outlineProvider = null
            w.clipChildren = false
            w.clipToPadding = false
            w.elevation = 0f
            if (w !== bar) w.background = null
        }

        val root = bar.rootView
        var anc = outerContainer.parent
        var depth = 0
        while (anc is ViewGroup && depth < 3) {
            val isDecor = anc === root || anc.javaClass.name.endsWith("DecorView")
            if (isDecor) break
            if (anc !in savedAncestorClips) {
                savedAncestorClips[anc] = anc.clipChildren to anc.clipToPadding
            }
            anc.clipChildren = false
            anc.clipToPadding = false
            anc = anc.parent
            depth++
        }

        val maxDividerH = (4f * density).roundToInt().coerceAtLeast(2)
        for (w in wrappers) {
            for (i in 0 until w.childCount) {
                val child = w.getChildAt(i) ?: continue
                if (child === bar || child === menuView || XIds.isAncestor(child, bar) || XIds.isAncestor(child, menuView)) continue
                if (child.visibility == View.VISIBLE && child.height in 1..maxDividerH && child !in hiddenDividers) {
                    child.visibility = View.INVISIBLE
                    hiddenDividers += child
                }
            }
        }
        for (divName in listOf("divider", "bottom_bar_divider", "tabs_divider", "nav_divider", "toolbar_divider")) {
            XIds.find(outerContainer, divName)
                ?.takeIf { it !== bar && it !== menuView && it.visibility == View.VISIBLE && it !in hiddenDividers }
                ?.let {
                    it.visibility = View.INVISIBLE
                    hiddenDividers += it
                }
        }

        if (bar is HorizontalScrollView) {
            bar.isFillViewport = true
            bar.isHorizontalScrollBarEnabled = false
        }

        if (verticalRail || !drawsCapsule) return

        val hostParent = outerContainer.parent as? ViewGroup ?: return
        val outerIdx = hostParent.indexOfChild(outerContainer)
        if (hostParent !is LinearLayout) {
            val limit = if (outerIdx >= 0) outerIdx else hostParent.childCount
            for (i in 0 until limit) {
                val sibling = hostParent.getChildAt(i) ?: continue
                if (sibling === outerContainer || sibling is ViewStub) continue
                val lp = sibling.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                if (lp.bottomMargin > 0 && lp.bottomMargin >= (initialOuterHeight * 0.45f).toInt()) {
                    savedContentMargins[sibling] = lp.bottomMargin
                    lp.bottomMargin = 0
                    sibling.layoutParams = lp
                }
            }
        }
    }

    private fun enforceLayout(): Boolean {
        if (verticalRail || !drawsCapsule) return false
        var changed = false

        if (isComposeBar) {
            layoutVirtualComposeSlots()
        } else {
            hideTabLabelsAndCenterIcons()
        }

        for ((sibling, _) in savedContentMargins) {
            val lp = sibling.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (lp.bottomMargin != 0) {
                lp.bottomMargin = 0
                sibling.layoutParams = lp
                changed = true
            }
        }

        val wantH = capsuleHeightPx()
        bar.layoutParams?.let { lp ->
            if (lp.height != wantH) {
                lp.height = wantH
                bar.layoutParams = lp
                changed = true
            }
        }
        if (bar.minimumHeight != wantH) {
            bar.minimumHeight = wantH
            changed = true
        }
        if (menuView !== bar) {
            menuView.layoutParams?.let { mlp ->
                var mlpChanged = false
                if (mlp.height != ViewGroup.LayoutParams.MATCH_PARENT && mlp.height != wantH) {
                    mlp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    mlpChanged = true
                }
                if (mlp is FrameLayout.LayoutParams && mlp.gravity != Gravity.CENTER) {
                    mlp.gravity = Gravity.CENTER
                    mlpChanged = true
                }
                if (mlpChanged) {
                    menuView.layoutParams = mlp
                    changed = true
                }
            }
        }

        val sidePad = dp(GlassParams.CAPSULE_MARGIN_H_DP + GlassParams.CAPSULE_PADDING_H_DP).roundToInt()
        if (!isComposeBar && (bar.paddingLeft != sidePad || bar.paddingRight != sidePad ||
                bar.paddingTop != 0 || bar.paddingBottom != 0)
        ) {
            bar.setPadding(sidePad, 0, sidePad, 0)
            changed = true
        }

        if (outerContainer !== bar) {
            outerContainer.layoutParams?.let { olp ->
                if (olp.height > 0 && olp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                    olp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    outerContainer.layoutParams = olp
                    changed = true
                }
            }
        }

        val hostParent = outerContainer.parent as? ViewGroup
        val extraBottom = dp(GlassParams.CAPSULE_MARGIN_BOTTOM_DP).roundToInt().coerceAtLeast(0)
        val baseLift = if (outerContainer.paddingBottom >= dp(10f).toInt() || initialOuterBottomMargin >= dp(10f).toInt()) {
            dp(4f).roundToInt()
        } else {
            dp(10f).roundToInt()
        }
        val wantBottomMargin = initialOuterBottomMargin + baseLift + extraBottom
        (outerContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            var outerChanged = false
            if (lp.bottomMargin != wantBottomMargin) {
                lp.bottomMargin = wantBottomMargin
                outerChanged = true
            }
            if (hostParent is LinearLayout && hostParent.orientation == LinearLayout.VERTICAL) {
                val pullUp = -(wantH + outerContainer.paddingBottom + wantBottomMargin)
                if (lp.topMargin != pullUp) {
                    lp.topMargin = pullUp
                    outerChanged = true
                }
            }
            if (outerChanged) {
                outerContainer.layoutParams = lp
                changed = true
            }
        }

        return changed
    }

    private fun uninstall(reason: String) {
        if (installed[bar] !== this) return
        installed.remove(bar)
        windowObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        bar.removeOnAttachStateChangeListener(attachListener)
        ScrollBus.remove(scrollListener)
        pill.detach()
        transform.reset()
        videoBlur?.release()
        fabLifter.reset()
        tabBackgrounds.restore()
        restoreTabLayoutUnderline()
        clearComposeBackgroundKnockout()

        for ((v, origVis) in hiddenLabelViews) {
            v.visibility = origVis
        }
        hiddenLabelViews.clear()

        for ((v, state) in centeredIconStates) {
            v.setPadding(v.paddingLeft, state.paddingTop, v.paddingRight, state.paddingBottom)
            val lp = v.layoutParams
            if (lp is ViewGroup.MarginLayoutParams) {
                lp.topMargin = state.topMargin
                lp.bottomMargin = state.bottomMargin
            }
            if (lp is FrameLayout.LayoutParams && state.frameGravity != null) {
                lp.gravity = state.frameGravity
            }
            if (lp != null) v.layoutParams = lp
        }
        centeredIconStates.clear()

        bar.minimumHeight = initialBarMinHeight
        bar.layoutParams?.let { lp ->
            lp.height = initialBarLpHeight
            bar.layoutParams = lp
        }
        if (menuView !== bar) {
            menuView.layoutParams?.let { mlp ->
                mlp.height = initialMenuLpHeight
                menuView.layoutParams = mlp
            }
        }
        bar.setPadding(originalBarPadding[0], originalBarPadding[1], originalBarPadding[2], originalBarPadding[3])

        for ((ancGroup, clips) in savedAncestorClips) {
            ancGroup.clipChildren = clips.first
            ancGroup.clipToPadding = clips.second
        }
        savedAncestorClips.clear()

        for ((w, state) in savedWrappers) {
            w.background = state.background
            w.clipToOutline = state.clipToOutline
            w.outlineProvider = state.outlineProvider
            w.clipChildren = state.clipChildren
            w.clipToPadding = state.clipToPadding
            w.elevation = state.elevation
        }
        savedWrappers.clear()
        if (bar.background === capsule) bar.background = originalBarBackground

        for ((sibling, origMargin) in savedContentMargins) {
            val lp = sibling.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (lp.bottomMargin != origMargin) {
                lp.bottomMargin = origMargin
                sibling.layoutParams = lp
            }
        }
        savedContentMargins.clear()

        (outerContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            if (outerContainer !== bar) lp.height = initialOuterLpHeight
            lp.bottomMargin = initialOuterBottomMargin
            lp.topMargin = initialOuterTopMargin
            outerContainer.layoutParams = lp
        }
        hiddenDividers.forEach { it.visibility = View.VISIBLE }
        hiddenDividers.clear()

        dragLayer?.let { drag ->
            Handler(Looper.getMainLooper()).post {
                safe("removing X drag layer") { (drag.parent as? ViewGroup)?.removeView(drag) }
            }
        }
        dragLayer = null
        GlassLog.i("X glass torn down: $reason")
        XGlassHook.requestScan(bar.rootView)
    }

    private fun onPreDraw(): Boolean {
        if (Debug.isOff) {
            uninstall("debug.glasssuite.off enabled")
            return false
        }
        if (!bar.isShown && bar.visibility == View.GONE) {
            fabLifter.reset()
            return true
        }

        val color = resolveActiveThemeColor()
        if (color != themeColor || settingsVersion != Settings.version) {
            themeColor = color
            settingsVersion = Settings.version
            capsule.invalidateSelf()
        }
        if (isComposeBar) {
            applyComposeBackgroundKnockout()
            pollComposeSelection()
        }
        pill.view.color = pillColor()
        if (drawsCapsule && bar.background !== capsule) bar.background = capsule
        for (w in savedWrappers.keys) {
            if (w.clipToOutline) w.clipToOutline = false
            if (w.clipChildren) w.clipChildren = false
            if (w.clipToPadding) w.clipToPadding = false
            if (w !== bar && w.background != null) w.background = null
        }
        for (anc in savedAncestorClips.keys) {
            if (anc.clipChildren) anc.clipChildren = false
            if (anc.clipToPadding) anc.clipToPadding = false
        }
        tabBackgrounds.hide()

        if (enforceLayout() && cancelledFrames < MAX_CANCELLED_FRAMES) {
            cancelledFrames++
            return false
        }
        cancelledFrames = 0

        if (capsuleInBar(capsuleRect)) {
            val negOffset = if (!verticalRail && GlassParams.CAPSULE_MARGIN_BOTTOM_DP < 0f) {
                -dp(GlassParams.CAPSULE_MARGIN_BOTTOM_DP)
            } else {
                0f
            }
            transform.setFrame(capsuleRect, negOffset)
        }
        pill.refresh()
        if (follower.update()) {
            transform.setCompact(false)
            scrollAccum = 0
        }

        if (!verticalRail && drawsCapsule) {
            safe("X FAB lift") {
                fabLifter.update(pill.motion.index, capsuleTopInWindow())
            }
        }
        if (drawsCapsule) {
            capsule.updateBackdrop()
            videoBlur?.update()
        }
        return true
    }

    private fun capsuleInBar(out: RectF): Boolean {
        if (bar.width <= 0 || bar.height <= 0) return false
        if (verticalRail) {
            val marginH = dp(GlassParams.RAIL_CAPSULE_MARGIN_H_DP)
            val padV = dp(GlassParams.RAIL_CAPSULE_PADDING_V_DP)
            val topTab = menuView.top + tabs.first().top
            val botTab = menuView.top + tabs.last().bottom
            out.set(
                marginH,
                (topTab - padV).coerceAtLeast(0f),
                bar.width - marginH,
                (botTab + padV).coerceAtMost(bar.height.toFloat()),
            )
            return out.width() > 0f && out.height() > 0f
        }
        val marginH = dp(GlassParams.CAPSULE_MARGIN_H_DP)
        out.set(marginH, 0f, bar.width - marginH, bar.height.toFloat())
        return out.width() > 0f && out.height() > 0f
    }

    private fun capsuleTopInWindow(): Float {
        bar.getLocationInWindow(loc)
        // Keep outerContainer's scroll-hide translationY (if X slides the bar down on scroll) so the FAB
        // glides naturally with the bar, while ignoring bar's internal spring compaction translationY.
        val rawBarTop = loc[1] - bar.translationY
        return rawBarTop + capsuleRect.top
    }

    private fun capsuleInWindow(out: RectF): Boolean {
        if (!capsuleInBar(out)) return false
        transform.matrix(matrix)
        matrix.mapRect(out)
        val parent = bar.parent as? View ?: return false
        parent.getLocationInWindow(loc)
        out.offset((loc[0] + bar.left).toFloat(), (loc[1] + bar.top).toFloat())
        return true
    }

    private val sources = ArrayList<View>(4)

    private fun backdropSources(): List<View> {
        sources.clear()
        if (verticalRail) return sources
        val hostParent = outerContainer.parent as? ViewGroup ?: return sources
        val outerIdx = hostParent.indexOfChild(outerContainer)
        val limit = if (outerIdx >= 0) outerIdx else hostParent.childCount
        for (i in 0 until limit) {
            val child = hostParent.getChildAt(i) ?: continue
            if (child !== outerContainer &&
                child.visibility == View.VISIBLE &&
                child.width > 0 &&
                child.height > 0 &&
                child !is DragLayer
            ) {
                sources += child
            }
        }
        return sources
    }

    private fun onContentScroll(view: View, dy: Int) {
        if (verticalRail || !bar.isShown || !isContentBehindBar(view)) return
        // If X itself is sliding outerContainer down on scroll, skip compacting simultaneously
        if (outerContainer.translationY > dp(6f)) return
        if ((dy > 0) != (scrollAccum > 0)) scrollAccum = 0
        scrollAccum += dy
        if (scrollAccum > GlassParams.COMPACT_TRIGGER_DP * density) {
            transform.setCompact(true)
        } else if (scrollAccum < -GlassParams.EXPAND_TRIGGER_DP * density) {
            transform.setCompact(false)
        }
    }

    private fun isContentBehindBar(view: View): Boolean {
        val hostParent = outerContainer.parent as? ViewGroup ?: return false
        var cur: Any? = view
        while (cur is View) {
            if (cur === outerContainer || cur === bar) return false
            if (cur.parent === hostParent) {
                val outerIdx = hostParent.indexOfChild(outerContainer)
                return outerIdx < 0 || hostParent.indexOfChild(cur) < outerIdx
            }
            cur = cur.parent
        }
        return false
    }

    private fun pillColor() = Theme.pillFill(themeColor, GlassParams.TINT_ALPHA, GlassParams.TINT_ALPHA_LIGHT)

    private fun selectedIndex(): Int? = tabs.indexOfFirst(XIds::isSelected).takeIf { it >= 0 }

    companion object {
        private const val MAX_CANCELLED_FRAMES = 3
        private val installed = WeakHashMap<View, XTabBar>()

        private const val COMPOSE_BG_KNOCKOUT_AGSL = """
            uniform shader content;
            uniform float3 bgColor;
            half4 main(float2 coord) {
                half4 c = content.eval(coord);
                if (c.a <= 0.004) return half4(0.0);
                float3 rgb = float3(c.rgb) / float(c.a);
                float dist = distance(rgb, bgColor);
                float topDividerMask = coord.y < 6.0 ? smoothstep(0.10, 0.24, dist) : smoothstep(0.05, 0.16, dist);
                half keep = half(topDividerMask) * c.a;
                return half4(half3(rgb) * keep, keep);
            }
        """

        fun isInstalled(bar: View): Boolean = installed.containsKey(bar)

        fun hasInstalledIn(root: View): Boolean =
            installed.keys.any { it.isAttachedToWindow && it.rootView === root }

        fun tryInstall(root: View): Boolean {
            val candidate = XIds.findNavBar(root) ?: return false
            val navBar = candidate.bar
            if (isInstalled(navBar) || !navBar.isShown || navBar.width <= 0 || navBar.height <= 0) {
                return false
            }

            val vertical = Debug.forceTablet || (navBar.height > navBar.width * 1.4f)
            if (vertical && !GlassParams.RAIL_GLASS) return false
            if (!vertical && navBar.width < navBar.height * 2) return false

            val tabs: List<View> = if (candidate.isComposeBar) {
                val count = candidate.composeTabCount.coerceIn(3, 7)
                List(count) { idx ->
                    View(navBar.context).apply {
                        isSelected = (idx == 0)
                    }
                }
            } else {
                candidate.tabs
            }
            if (tabs.size < 3) return false
            if (!candidate.isComposeBar && (tabs.first().height <= 0 || tabs.first().width <= 0)) return false

            val outerContainer = XIds.findOuterContainer(navBar)
            XTabBar(
                bar = navBar,
                menuView = candidate.menuView,
                tabs = tabs,
                outerContainer = outerContainer,
                verticalRail = vertical,
                isComposeBar = candidate.isComposeBar,
            ).install()
            return true
        }
    }
}
