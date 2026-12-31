package com.glasssuite.xposed.hooks.whatsapp

import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Trace
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewStub
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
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
 * Icon-only liquid-glass capsule and concentric `RenderThread` spring pill for
 * WhatsApp (`com.whatsapp`) and WhatsApp Business (`com.whatsapp.w4b`).
 *
 * Key design invariants:
 * - Hides tab text labels beneath the icons (`Chats`, `Updates`, `Communities`, `Calls`, `You`)
 *   while keeping unread badges (`46`) intact and centering each tab icon vertically.
 * - Uses equal-width tab slots and concentric pill insets (`R_pill = R_dock - inset`)
 *   identical to Instagram so the pill's rounded ends match the dock's curvature on every tab.
 * - Directly applies `CAPSULE_HEIGHT_DP` (live-resizable via Glass Studio's WhatsApp profile).
 */
internal class WaTabBar private constructor(
    private val bar: ViewGroup,
    private val menuView: ViewGroup,
    private val tabs: List<View>,
    private val roundedWrapper: ViewGroup?,
    private val outerContainer: ViewGroup,
    private val verticalRail: Boolean,
) {
    private val density = bar.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val renderThread = GlassParams.RENDER_THREAD
    private val drawsCapsule = GlassParams.FLOATING_BAR || verticalRail

    private val initialBarHeight = bar.height.coerceAtLeast(1)
    private val initialBarLpHeight = bar.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
    private val initialBarMinHeight = bar.minimumHeight
    private val initialMenuLpHeight = menuView.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
    private val initialOuterBottomMargin =
        (outerContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
    private val initialOuterTopMargin =
        (outerContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
    private val originalBarPadding = intArrayOf(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bar.paddingBottom)
    private val originalBarBackground: Drawable? = bar.background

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

    private var themeColor = Theme.backgroundColor(outerContainer)
    private val transform = BarTransform(bar, vertical = verticalRail, renderThread = renderThread)
    private val capsule = CapsuleDrawable(
        bar = bar,
        sources = ::backdropSources,
        themeColor = { themeColor },
        transform = transform,
        shape = ::capsuleInBar,
        anchorView = { outerContainer },
    )
    // Equal-width tabs hosted directly on `bar` so PillView shares `bar` coordinates and never clips at edges!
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
        nameOf = { WaIds.labelOf(tabs[it], it) },
    )
    private val videoBlur = if (drawsCapsule && !verticalRail) VideoBlur(bar, ::capsuleInWindow) else null
    private val tabBackgrounds = TabBackgrounds(tabs, clearChildIndicators = true)
    private val fabLifter = WaFabLifter(bar)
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
        Trace.beginSection("GlassSuite:waFrame")
        safe("WhatsApp bar frame") { draw = onPreDraw() }
        Trace.endSection()
        draw
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            safe("tearing down WhatsApp bar") { uninstall("detached from window") }
        }
    }

    private fun capsuleHeightPx(): Int = dp(GlassParams.CAPSULE_HEIGHT_DP).roundToInt().coerceAtLeast(1)

    private fun install() {
        installed[bar] = this
        prepareWrappersAndContent()
        hideTabLabelsAndCenterIcons()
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
            "WhatsApp icon-only glass installed (${bar.context.packageName}): " +
                "mode=${if (verticalRail) "rail" else "bottom"}, height=${capsuleHeightPx()}px, " +
                "${tabs.size} tabs, theme=#${Integer.toHexString(themeColor)}, RenderThread=${pill.motion.usesRenderThread}",
        )
    }

    private fun findDragHost(): FrameLayout? {
        var cur: Any? = bar.parent
        while (cur is View) {
            if (cur is FrameLayout) return cur
            cur = cur.parent
        }
        return null
    }

    /**
     * Hides bottom tab text labels (`Chats`, `Updates`, `Communities`, `Calls`, `You`) while
     * preserving unread count badges (`46`), and centers each tab's icon container vertically.
     */
    private fun hideTabLabelsAndCenterIcons() {
        if (verticalRail) return
        for (tab in tabs) {
            if (tab !is ViewGroup) continue
            stripPaddingAndCenterTab(tab)
            hideLabelsRecursive(tab)
            centerIconsRecursive(tab)
        }
    }

    private fun isBadgeView(v: View): Boolean {
        val entry = runCatching {
            if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else ""
        }.getOrDefault("")
        if (entry.contains("badge", ignoreCase = true)) return true
        if (v is TextView) {
            val txt = v.text?.toString()?.trim().orEmpty()
            if (txt.isNotEmpty() && txt.all { it.isDigit() || it == '+' || it == '.' || it == ',' }) {
                return true
            }
        }
        return false
    }

    private fun hideLabelsRecursive(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) ?: continue
            if (isBadgeView(child)) continue

            val entry = runCatching {
                if (child.id != View.NO_ID) child.resources.getResourceEntryName(child.id) else ""
            }.getOrDefault("")

            val isLabelGroup = entry.contains("label", ignoreCase = true)
            val isLabelText = child is TextView
            if (isLabelGroup || isLabelText) {
                if (child !in hiddenLabelViews) {
                    hiddenLabelViews[child] = child.visibility
                }
                if (child.visibility != View.GONE) {
                    child.visibility = View.GONE
                }
                continue
            }

            if (child is ViewGroup) {
                hideLabelsRecursive(child)
            }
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

    private fun centerIconsRecursive(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) ?: continue
            if (child.visibility == View.GONE || isBadgeView(child)) continue

            val entry = runCatching {
                if (child.id != View.NO_ID) child.resources.getResourceEntryName(child.id) else ""
            }.getOrDefault("")

            val isIconTarget = child is ImageView ||
                entry.contains("icon", ignoreCase = true) ||
                entry.contains("content", ignoreCase = true)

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

            if (child is ViewGroup) {
                centerIconsRecursive(child)
            }
        }
    }

    private fun prepareWrappersAndContent() {
        // Walk EVERY ViewGroup from menuView/bar all the way up through outerContainer so no unnamed
        // intermediate wrapper can retain clipChildren or clipToOutline and slice the minimized bar!
        val wrappers = LinkedHashSet<ViewGroup>()
        if (menuView !== bar) wrappers += menuView
        var cur: Any? = bar
        while (cur is ViewGroup) {
            wrappers += cur
            if (cur === outerContainer) break
            cur = cur.parent
        }
        roundedWrapper?.let { wrappers += it }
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

        // Unclip up to 3 ancestor containers above `outerContainer` (stopping before DecorView)
        // so the minimized or pressed glass capsule bottom edge is NEVER clipped flat on scroll!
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

        for (dividerName in listOf("bottom_nav_divider", "bottom_nav_shadow", "nav_divider", "divider")) {
            WaIds.find(outerContainer, dividerName)
                ?.takeIf { it !== bar && it !== menuView && it.visibility == View.VISIBLE }
                ?.let {
                    it.visibility = View.INVISIBLE
                    hiddenDividers += it
                }
        }

        if (verticalRail || !drawsCapsule) return

        val hostParent = outerContainer.parent as? ViewGroup ?: return
        val outerIdx = hostParent.indexOfChild(outerContainer)
        if (hostParent !is LinearLayout) {
            for (i in 0 until outerIdx) {
                val sibling = hostParent.getChildAt(i) ?: continue
                if (sibling is ViewStub) continue
                val lp = sibling.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                if (lp.bottomMargin > 0 && lp.bottomMargin >= (initialBarHeight * 0.5f).toInt()) {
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

        // Keep labels hidden and icons centered even if WhatsApp refreshes tab views on unread count changes.
        hideTabLabelsAndCenterIcons()

        for ((sibling, _) in savedContentMargins) {
            val lp = sibling.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (lp.bottomMargin != 0) {
                lp.bottomMargin = 0
                sibling.layoutParams = lp
                changed = true
            }
        }

        // 1. Apply exact CAPSULE_HEIGHT_DP directly to `bar` and `menuView` so Glass Studio's Height slider
        //    resizes WhatsApp's dock 1:1 immediately!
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

        // 2. Align `menuView` edges exactly with `capsule.left` and `capsule.right` (no extra shoulder offset!)
        //    so `PillGeometry` insets the selection pill by `PILL_INSET_H_DP` & `PILL_INSET_V_DP` concentrically
        //    (`R_pill = R_dock - inset`, matching Instagram's concentric curvature 1:1).
        val sidePad = dp(GlassParams.CAPSULE_MARGIN_H_DP + GlassParams.CAPSULE_PADDING_H_DP).roundToInt()
        if (bar.paddingLeft != sidePad || bar.paddingRight != sidePad ||
            bar.paddingTop != 0 || bar.paddingBottom != 0
        ) {
            bar.setPadding(sidePad, 0, sidePad, 0)
            changed = true
        }

        // 3. Clean floating bottom clearance above gesture bar.
        val hostParent = outerContainer.parent as? ViewGroup
        val extraBottom = dp(GlassParams.CAPSULE_MARGIN_BOTTOM_DP).roundToInt().coerceAtLeast(0)
        val baseLift = if (outerContainer.paddingBottom >= dp(10f).toInt() || initialOuterBottomMargin >= dp(10f).toInt()) {
            dp(2f).roundToInt()
        } else {
            dp(8f).roundToInt()
        }
        val wantBottomMargin = initialOuterBottomMargin + baseLift + extraBottom
        (outerContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            var outerChanged = false
            if (lp.bottomMargin != wantBottomMargin) {
                lp.bottomMargin = wantBottomMargin
                outerChanged = true
            }
            if (hostParent is LinearLayout && hostParent.orientation == LinearLayout.VERTICAL) {
                val pullUp = -(wantH + wantBottomMargin)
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
            lp.bottomMargin = initialOuterBottomMargin
            lp.topMargin = initialOuterTopMargin
            outerContainer.layoutParams = lp
        }
        hiddenDividers.forEach { it.visibility = View.VISIBLE }
        hiddenDividers.clear()

        dragLayer?.let { drag ->
            Handler(Looper.getMainLooper()).post {
                safe("removing WhatsApp drag layer") { (drag.parent as? ViewGroup)?.removeView(drag) }
            }
        }
        dragLayer = null
        GlassLog.i("WhatsApp glass torn down: $reason")
        WaGlassHook.requestScan(bar.rootView)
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

        val color = Theme.backgroundColor(outerContainer)
        if (color != themeColor || settingsVersion != Settings.version) {
            themeColor = color
            settingsVersion = Settings.version
            capsule.invalidateSelf()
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
            safe("WhatsApp FAB lift") {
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
                return hostParent.indexOfChild(cur) < hostParent.indexOfChild(outerContainer)
            }
            cur = cur.parent
        }
        return false
    }

    private fun pillColor() = Theme.pillFill(themeColor, GlassParams.TINT_ALPHA, GlassParams.TINT_ALPHA_LIGHT)

    private fun selectedIndex(): Int? = tabs.indexOfFirst(WaIds::isSelected).takeIf { it >= 0 }

    companion object {
        private const val MAX_CANCELLED_FRAMES = 3
        private val installed = WeakHashMap<View, WaTabBar>()

        fun isInstalled(bar: View): Boolean = installed.containsKey(bar)

        fun tryInstall(root: View): Boolean {
            val navBar = (WaIds.find(root, "bottom_nav")
                ?: WaIds.find(root, "navigation_bar_view")
                ?: WaIds.find(root, "navigation_rail")) as? ViewGroup ?: return false

            if (isInstalled(navBar) || !navBar.isShown || navBar.width <= 0 || navBar.height <= 0) {
                return false
            }

            val vertical = Debug.forceTablet || (navBar.height > navBar.width * 1.4f)
            if (vertical && !GlassParams.RAIL_GLASS) return false
            if (!vertical && navBar.width < navBar.height * 2) return false

            val (menuView, tabs) = extractMenuAndTabs(navBar)
            if (tabs.size < 2) {
                GlassLog.wOnce(
                    "wa_no_tabs:${navBar.context.packageName}",
                    "WhatsApp bottom_nav found in ${navBar.context.packageName}, but fewer than 2 tab views detected; leaving stock UI untouched",
                )
                return false
            }
            if (tabs.first().height <= 0 || tabs.first().width <= 0) return false

            val roundedWrapper = WaIds.findAncestor(navBar, "nav_phoenix_rounded_background_container")
            val outerContainer = WaIds.findAncestor(navBar, "bottom_nav_container")
                ?: roundedWrapper
                ?: navBar

            WaTabBar(
                bar = navBar,
                menuView = menuView,
                tabs = tabs,
                roundedWrapper = roundedWrapper,
                outerContainer = outerContainer,
                verticalRail = vertical,
            ).install()
            return true
        }

        private fun extractMenuAndTabs(bar: ViewGroup): Pair<ViewGroup, List<View>> {
            val visibleDirect = (0 until bar.childCount)
                .mapNotNull { bar.getChildAt(it) }
                .filter { it.visibility == View.VISIBLE && it !is DragLayer }

            if (visibleDirect.size >= 2) {
                return bar to visibleDirect
            }

            val singleGroup = visibleDirect.singleOrNull() as? ViewGroup
            if (singleGroup != null) {
                val innerTabs = (0 until singleGroup.childCount)
                    .mapNotNull { singleGroup.getChildAt(it) }
                    .filter { it.visibility == View.VISIBLE }
                if (innerTabs.size >= 2) {
                    return singleGroup to innerTabs
                }
            }
            return bar to emptyList()
        }
    }
}
