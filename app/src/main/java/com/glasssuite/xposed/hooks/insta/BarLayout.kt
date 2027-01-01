package com.glasssuite.xposed.hooks.insta

import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.FrameLayout
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.settings.GlassParams
import com.glasssuite.xposed.hooks.insta.reels.ReelsLift
import kotlin.math.ceil
import kotlin.math.roundToInt

internal interface BarLayout {

    val name: String
    val stale: Boolean
    val skipLiveBackdrop: Boolean get() = false

    fun capsule(out: RectF): Boolean
    fun baseOffsetY(): Float
    fun enforce(): Boolean
    fun afterLayout(tab: String?, capsuleWindow: RectF) = Unit
    fun prepare(tab: String?) = Unit
    fun restore()

    companion object {
        const val NATIVE_GAP_DP = 16f

        fun barHeight(bar: View): Int = bar.layoutParams?.height?.takeIf { it > 0 } ?: bar.height
        fun tabHeight(tab: View): Int = tab.layoutParams?.height?.takeIf { it > 0 } ?: tab.height

        fun isNativeFloating(bar: View, tab: View): Boolean {
            val gap = barHeight(bar) - tabHeight(tab)
            return gap >= NATIVE_GAP_DP * bar.resources.displayMetrics.density
        }
    }
}

internal class NativeFloatingLayout(
    private val bar: ViewGroup,
    private val tabs: List<View>,
    wrapper: FrameLayout,
) : BarLayout {

    override val name = "Instagram floating bar"

    private val density = bar.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val originalPadding = intArrayOf(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bar.paddingBottom)
    private val originalTabTop = tabs.first().top
    private val shadow = IgIds.find(wrapper, "tab_bar_shadow")?.takeIf { it.parent === wrapper }

    private val content: Map<View, Int> = (0 until wrapper.indexOfChild(bar)).mapNotNull { wrapper.getChildAt(it) }
        .filter {
            it !is ViewStub && it.layoutParams.let { lp ->
                lp is ViewGroup.MarginLayoutParams && lp.height == ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
        .associateWith { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin }

    private val reels = ReelsLift(bar)
    private val above = AboveCapsule(bar)
    private var guarding = false

    override var stale = false
        private set

    override val skipLiveBackdrop: Boolean
        get() = reels.multiVideoGridActive

    override fun capsule(out: RectF): Boolean {
        val tab = tabs.first()
        if (tab.height <= 0 || bar.width <= 0) return false
        val height = dp(GlassParams.CAPSULE_HEIGHT_DP)
        val top = (tab.top + tab.height / 2f - height / 2f).coerceAtLeast(0f)
        val margin = dp(GlassParams.CAPSULE_MARGIN_H_DP)
        out.set(margin, top, bar.width - margin, minOf(top + height, bar.height.toFloat()))
        return out.width() > 0f && out.height() > 0f
    }

    override fun baseOffsetY() = -dp(GlassParams.CAPSULE_MARGIN_BOTTOM_DP)

    override fun enforce(): Boolean {
        if (!stale && !BarLayout.isNativeFloating(bar, tabs.first())) {
            GlassLog.i("Instagram switched back to classic bar")
            stale = true
        }
        var changed = false
        val side = dp(GlassParams.CAPSULE_MARGIN_H_DP + GlassParams.CAPSULE_PADDING_H_DP).roundToInt()
        val overhang = ceil((dp(GlassParams.CAPSULE_HEIGHT_DP) - BarLayout.tabHeight(tabs.first())) / 2f).toInt()
        val top = originalPadding[1] + (overhang - originalTabTop).coerceAtLeast(0)
        if (bar.paddingLeft != side || bar.paddingRight != side || bar.paddingTop != top) {
            bar.setPadding(side, top, side, originalPadding[3])
            changed = true
        }
        if (shadow != null && shadow.visibility == View.VISIBLE) {
            shadow.visibility = View.INVISIBLE
            changed = true
        }
        if (guarding && !GlassParams.REELS_LIFT_UI) {
            restoreContent()
            changed = true
        } else if (guarding) {
            for (view in content.keys) {
                val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                if (lp.bottomMargin == 0) continue
                lp.bottomMargin = 0
                view.layoutParams = lp
                changed = true
            }
        }
        return changed
    }

    override fun prepare(tab: String?) {
        if (guarding || tab != "clips_tab" || !GlassParams.REELS_LIFT_UI) return
        guarding = true
        content.keys.forEach { LayoutGuard.register(it, LayoutGuard.Rule({ 0 })) }
    }

    override fun afterLayout(tab: String?, capsuleWindow: RectF) {
        if (GlassParams.REELS_LIFT_UI && tab == "clips_tab") reels.update(capsuleWindow) else reels.reset()
        above.update(tab, capsuleWindow.top)
    }

    private fun restoreContent() {
        guarding = false
        for ((view, margin) in content) {
            LayoutGuard.unregister(view)
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (lp.bottomMargin != margin) {
                lp.bottomMargin = margin
                view.layoutParams = lp
            }
        }
    }

    override fun restore() {
        bar.setPadding(originalPadding[0], originalPadding[1], originalPadding[2], originalPadding[3])
        shadow?.visibility = View.VISIBLE
        restoreContent()
        reels.reset()
        above.reset()
    }
}

internal class ClassicLayout(
    private val bar: ViewGroup,
    private val tabs: List<View>,
    private val wrapper: FrameLayout,
) : BarLayout {

    override val name = "classic bar"

    private val density = bar.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val shadow = IgIds.find(wrapper, "tab_bar_shadow")?.takeIf { it.parent === wrapper }
    private val coordinator = findAncestor("layout_container_center_right_coordinator_layout")

    private val barSpace = BarLayout.barHeight(bar)
    private val tabHeight = BarLayout.tabHeight(tabs.first())
    private var navInset = (coordinator?.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0

    private val spaced = (0 until wrapper.indexOfChild(bar)).mapNotNull { wrapper.getChildAt(it) }.filter { child ->
        val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
        child !== shadow && child !is ViewStub && lp != null && lp.bottomMargin == barSpace
    }

    private val reels = ReelsLift(bar)
    private val above = AboveCapsule(bar)

    override var stale = false
        private set

    override val skipLiveBackdrop: Boolean
        get() = reels.multiVideoGridActive

    private var registered = false

    private fun capsuleHeight() = dp(GlassParams.CAPSULE_HEIGHT_DP).roundToInt()
    private fun bottomGap() = dp(GlassParams.CAPSULE_MARGIN_BOTTOM_DP).roundToInt().coerceAtLeast(0)

    override fun capsule(out: RectF): Boolean {
        if (bar.width <= 0 || bar.height <= 0) return false
        val margin = dp(GlassParams.CAPSULE_MARGIN_H_DP)
        out.set(margin, 0f, bar.width - margin, bar.height.toFloat())
        return out.width() > 0f
    }

    override fun baseOffsetY() = 0f

    override fun enforce(): Boolean {
        if (!registered) register()
        var changed = false
        fun fix(view: View?, want: Int) {
            val lp = view?.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            if (lp.bottomMargin == want) return
            lp.bottomMargin = want
            view.layoutParams = lp
            changed = true
        }
        (coordinator?.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin
            ?.takeIf { it > 0 && it != navInset }?.let { navInset = it }
        fix(coordinator, 0)
        fix(bar, navInset + bottomGap())
        spaced.forEach { fix(it, 0) }
        bar.layoutParams?.let { lp ->
            if (lp.height != capsuleHeight()) {
                lp.height = capsuleHeight()
                bar.layoutParams = lp
                changed = true
            }
        }
        if (shadow != null && shadow.visibility == View.VISIBLE) {
            shadow.visibility = View.INVISIBLE
            changed = true
        }
        val side = dp(GlassParams.CAPSULE_MARGIN_H_DP + GlassParams.CAPSULE_PADDING_H_DP).roundToInt()
        val vertical = ((capsuleHeight() - tabHeight) / 2).coerceAtLeast(0)
        if (bar.paddingLeft != side || bar.paddingRight != side ||
            bar.paddingTop != vertical || bar.paddingBottom != vertical
        ) {
            bar.setPadding(side, vertical, side, vertical)
            changed = true
        }
        return changed
    }

    private fun register() {
        registered = true
        coordinator?.let {
            LayoutGuard.register(it, LayoutGuard.Rule({ 0 }, onIncomingMargin = { incoming ->
                if (incoming > 0) navInset = incoming
            }))
        }
        LayoutGuard.register(
            bar,
            LayoutGuard.Rule(
                bottomMargin = { navInset + bottomGap() },
                height = ::capsuleHeight,
                onIncomingHeight = { incoming ->
                    if (incoming - tabHeight >= BarLayout.NATIVE_GAP_DP * density && !stale) {
                        GlassLog.i("Instagram switched to its floating bar")
                        stale = true
                    }
                },
            ),
        )
        spaced.forEach { LayoutGuard.register(it, LayoutGuard.Rule({ 0 })) }
    }

    override fun afterLayout(tab: String?, capsuleWindow: RectF) {
        if (GlassParams.REELS_LIFT_UI && tab == "clips_tab") reels.update(capsuleWindow) else reels.reset()
        above.update(tab, capsuleWindow.top)
    }

    override fun restore() {
        registered = false
        coordinator?.let(LayoutGuard::unregister)
        LayoutGuard.unregister(bar)
        spaced.forEach(LayoutGuard::unregister)
        fun restoreMargin(view: View?, want: Int) {
            val lp = view?.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            if (lp.bottomMargin == want) return
            lp.bottomMargin = want
            view.layoutParams = lp
        }
        restoreMargin(coordinator, navInset)
        restoreMargin(bar, 0)
        spaced.forEach { restoreMargin(it, barSpace) }
        bar.layoutParams?.let { lp ->
            if (barSpace > 0 && lp.height != barSpace) {
                lp.height = barSpace
                bar.layoutParams = lp
            }
        }
        bar.setPadding(0, 0, 0, 0)
        shadow?.visibility = View.VISIBLE
        reels.reset()
        above.reset()
    }

    private fun findAncestor(name: String): View? {
        val id = IgIds.id(bar, name).takeIf { it != 0 } ?: return null
        var parent = bar.parent
        while (parent is View) {
            if (parent.id == id) return parent
            parent = parent.parent
        }
        return null
    }
}

internal class PlainLayout(private val tabs: List<View>) : BarLayout {
    override val name = "no capsule"
    override val stale = false

    override fun capsule(out: RectF): Boolean {
        val first = tabs.first()
        val last = tabs.last()
        if (first.height <= 0) return false
        out.set(first.left.toFloat(), first.top.toFloat(), last.right.toFloat(), first.bottom.toFloat())
        return true
    }

    override fun baseOffsetY() = 0f
    override fun enforce() = false
    override fun restore() = Unit
}
