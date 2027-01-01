package com.glasssuite.xposed.hooks.insta

import android.graphics.Matrix
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.Trace
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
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

/**
 * Instagram's bottom tab bar (`tab_bar`) transformed into a floating AGSL liquid-glass
 * capsule with a `RenderThread` spring selection pill.
 */
internal class InstaTabBar private constructor(
    private val bar: ViewGroup,
    private val wrapper: FrameLayout,
    private val named: List<Pair<String, View>>,
) {
    private val tabs = named.map { it.second }
    private val renderThread = GlassParams.RENDER_THREAD

    private val layout: BarLayout = when {
        !GlassParams.FLOATING_BAR -> PlainLayout(tabs)
        BarLayout.isNativeFloating(bar, tabs.first()) -> NativeFloatingLayout(bar, tabs, wrapper)
        else -> ClassicLayout(bar, tabs, wrapper)
    }
    private val drawsCapsule = layout !is PlainLayout

    private var themeColor = Theme.backgroundColor(bar)
    private val transform = BarTransform(bar, vertical = false, renderThread = renderThread)
    private val capsule = CapsuleDrawable(bar, ::backdropSources, { themeColor }, transform, layout::capsule)
    private val pill = PillHost(bar, tabs, vertical = false, selectedIndex() ?: 0, renderThread, layout::capsule)
    private val follower = PillFollower(bar, pill.motion, ::selectedIndex) { named[it].first }
    private val videoBlur = if (drawsCapsule) VideoBlur(bar, ::capsuleInWindow) else null
    private val tabBackgrounds = TabBackgrounds(tabs)
    private var dragLayer: DragLayer? = null

    private val originalBackground = bar.background
    private var windowObserver: ViewTreeObserver? = null
    private var cancelledFrames = 0
    private var settingsVersion = Settings.version
    private val capsuleRect = RectF()
    private val untransformedCapsuleWindow = RectF()
    private val matrix = Matrix()
    private val loc = IntArray(2)

    private var scrollAccum = 0
    private val scrollListener = ScrollBus.Listener { view, dy -> onContentScroll(view, dy) }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        var draw = true
        Trace.beginSection("GlassSuite:igFrame")
        safe("Insta bar frame") { draw = onPreDraw() }
        Trace.endSection()
        draw
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            safe("tearing down Insta bar") { uninstall("bar detached from window") }
        }
    }

    private fun install() {
        installed[bar] = this
        layout.enforce()
        if (drawsCapsule) bar.background = capsule
        tabBackgrounds.hide()
        pill.attach()
        pill.view.color = pillColor()
        if (GlassParams.PILL_DRAG) {
            dragLayer = DragLayer(
                context = bar.context,
                bar = bar,
                tabs = tabs,
                motion = pill.motion,
                press = transform,
                capsule = layout::capsule,
                isNoPillTab = { IgIds.nameOf(it) in IgIds.NO_PILL_TABS },
            ).also {
                wrapper.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        }
        if (drawsCapsule && GlassParams.COMPACT_ON_SCROLL) ScrollBus.add(scrollListener)
        windowObserver = bar.viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
        bar.addOnAttachStateChangeListener(attachListener)
        GlassLog.i(
            "Insta bar installed: ${layout.name}, ${bar.width}x${bar.height}, ${tabs.size} tabs, " +
                "theme=#${Integer.toHexString(themeColor)} (night=${Theme.isNight(bar)}), RenderThread=${pill.motion.usesRenderThread}",
        )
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
        tabBackgrounds.restore()
        layout.restore()
        if (bar.background === capsule) bar.background = originalBackground
        dragLayer?.let { drag ->
            Handler(Looper.getMainLooper()).post {
                safe("removing Insta drag layer") { (drag.parent as? ViewGroup)?.removeView(drag) }
            }
        }
        dragLayer = null
        GlassLog.i("Insta bar torn down: $reason")
        InstaWindowWatcher.requestScan(bar.rootView)
    }

    private fun onPreDraw(): Boolean {
        when {
            !InstaWindowWatcher.enabled -> {
                uninstall("module disabled")
                return false
            }
            layout.stale -> {
                uninstall("Instagram switched bar mode")
                return false
            }
            !fits(bar, installed = true) -> {
                uninstall("bar no longer horizontal")
                return false
            }
        }

        val color = Theme.backgroundColor(bar)
        if (color != themeColor || settingsVersion != Settings.version) {
            themeColor = color
            settingsVersion = Settings.version
            capsule.invalidateSelf()
        }
        pill.view.color = pillColor()
        if (drawsCapsule && bar.background !== capsule) bar.background = capsule
        tabBackgrounds.hide()

        layout.prepare(named.getOrNull(pill.motion.index)?.first)
        if (layout.enforce() && cancelledFrames < MAX_CANCELLED_FRAMES) {
            cancelledFrames++
            return false
        }
        cancelledFrames = 0

        if (layout.capsule(capsuleRect)) transform.setFrame(capsuleRect, layout.baseOffsetY())
        pill.refresh()
        if (follower.update()) {
            transform.setCompact(false)
            scrollAccum = 0
        }
        safe("Insta per-frame afterLayout") {
            if (untransformedCapsuleInWindow(untransformedCapsuleWindow)) {
                layout.afterLayout(currentTab(), untransformedCapsuleWindow)
            }
        }
        if (drawsCapsule) {
            if (layout.skipLiveBackdrop) {
                videoBlur?.suspend()
            } else {
                capsule.updateBackdrop()
                videoBlur?.update()
            }
        }
        return true
    }

    private fun pillColor() = Theme.pillFill(themeColor, GlassParams.TINT_ALPHA, GlassParams.TINT_ALPHA_LIGHT)

    private val sources = ArrayList<View>(4)

    private fun backdropSources(): List<View> {
        sources.clear()
        // When a 4-simultaneous-video 2x2 ad grid page is active on Reels, skip GPU replay of all 4
        // hardware video TextureViews into the backdrop RenderNode so scrolling stays locked at 120 FPS.
        if (layout.skipLiveBackdrop) return sources
        val index = wrapper.indexOfChild(bar)
        for (i in 0 until index) {
            val child = wrapper.getChildAt(i) ?: continue
            if (child.visibility == View.VISIBLE && child.width > 0 && child !is DragLayer) sources += child
        }
        return sources
    }

    private fun untransformedCapsuleInWindow(out: RectF): Boolean {
        if (!layout.capsule(out)) return false
        val parent = bar.parent as? View ?: return false
        parent.getLocationInWindow(loc)
        out.offset((loc[0] + bar.left).toFloat(), (loc[1] + bar.top).toFloat())
        return true
    }

    private fun capsuleInWindow(out: RectF): Boolean {
        if (!layout.capsule(out)) return false
        transform.matrix(matrix)
        matrix.mapRect(out)
        val parent = bar.parent as? View ?: return false
        parent.getLocationInWindow(loc)
        out.offset((loc[0] + bar.left).toFloat(), (loc[1] + bar.top).toFloat())
        return true
    }

    private fun onContentScroll(view: View, dy: Int) {
        if (!bar.isShown || currentTab() in GlassParams.NO_COMPACT_TABS || !isBehindBar(view)) return
        if ((dy > 0) != (scrollAccum > 0)) scrollAccum = 0
        scrollAccum += dy
        val density = bar.resources.displayMetrics.density
        if (scrollAccum > GlassParams.COMPACT_TRIGGER_DP * density) {
            transform.setCompact(true)
        } else if (scrollAccum < -GlassParams.EXPAND_TRIGGER_DP * density) {
            transform.setCompact(false)
        }
    }

    private fun isBehindBar(view: View): Boolean {
        var v: Any? = view
        while (v is View) {
            if (v === bar) return false
            if (v.parent === wrapper) return wrapper.indexOfChild(v) < wrapper.indexOfChild(bar)
            v = v.parent
        }
        return false
    }

    private fun currentTab(): String? = selectedIndex()?.let { named[it].first }

    private fun selectedIndex(): Int? = tabs.indexOfFirst(IgIds::isSelected).takeIf { it >= 0 }

    companion object {
        private const val MAX_CANCELLED_FRAMES = 3
        private const val WIDE_WINDOW_DP = 600
        private val installed = WeakHashMap<View, InstaTabBar>()

        fun isInstalled(bar: View) = installed.containsKey(bar)

        fun fits(bar: View, installed: Boolean): Boolean {
            if (Debug.forceTablet) return false
            if (!bar.isShown) {
                val wide = bar.resources.configuration.screenWidthDp >= WIDE_WINDOW_DP
                return installed && !wide
            }
            val w = bar.width
            val h = bar.height
            return w > 0 && h > 0 && w >= h * 2
        }

        fun install(bar: ViewGroup): Boolean {
            if (isInstalled(bar) || !fits(bar, installed = false)) return false
            val wrapper = bar.parent as? FrameLayout
            if (wrapper == null) {
                GlassLog.wOnce("ig_wrapper_type", "tab_bar is not inside a FrameLayout (${bar.parent?.javaClass?.name}); stepping aside")
                return false
            }
            val named = IgIds.TAB_NAMES.mapNotNull { name ->
                IgIds.find(bar, name)?.takeIf { it.parent === bar }?.let { name to it }
            }
            if (named.isEmpty()) {
                GlassLog.wOnce("ig_no_tabs", "tab_bar has no recognizable Instagram tabs; stepping aside")
                return false
            }
            if (named.first().second.height == 0) return false
            InstaTabBar(bar, wrapper, named).install()
            return true
        }
    }
}
