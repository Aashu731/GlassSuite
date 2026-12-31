package com.glasssuite.xposed.core.glass.pill

import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import com.glasssuite.xposed.core.settings.Settings
import kotlin.math.roundToInt

/**
 * Mounts [PillView] inside a navigation bar's `ViewOverlay` and refreshes
 * [PillGeometry] only when layout bounds, settings, or adaptive label widths change.
 */
internal class PillHost(
    private val bar: ViewGroup,
    private val tabs: List<View>,
    private val vertical: Boolean,
    initialIndex: Int,
    renderThread: Boolean,
    private val capsule: (RectF) -> Boolean,
    /** Optional per-tab content width measurer (used for WhatsApp's adaptive labeled tabs). */
    private val contentWidthMeasurer: ((View) -> Float)? = null,
) {
    val view = PillView(bar.context)
    val motion = PillMotion(view, initialIndex, renderThread)
    private val capsuleRect = RectF()

    private var signature = IntArray(0)
    private var scratch = IntArray(0)
    private var contentScratch = FloatArray(0)

    fun attach() {
        bar.overlay.add(view)
        unclipOverlayParent()
        refresh()
    }

    private fun unclipOverlayParent() {
        (view.parent as? ViewGroup)?.let { overlayGroup ->
            if (overlayGroup.clipChildren) overlayGroup.clipChildren = false
            if (overlayGroup.clipToPadding) overlayGroup.clipToPadding = false
        }
    }

    fun detach() {
        motion.stop()
        bar.overlay.remove(view)
    }

    fun refresh() {
        if (tabs.isEmpty() || bar.width == 0) return
        unclipOverlayParent()
        if (!vertical && !capsule(capsuleRect)) return

        val measurer = contentWidthMeasurer
        if (measurer != null && contentScratch.size != tabs.size) {
            contentScratch = FloatArray(tabs.size)
        }

        val size = 8 + tabs.size * 5
        if (scratch.size != size) scratch = IntArray(size)
        val s = scratch
        s[0] = bar.width
        s[1] = bar.height
        s[2] = capsuleRect.left.toRawBits()
        s[3] = capsuleRect.top.toRawBits()
        s[4] = capsuleRect.right.toRawBits()
        s[5] = capsuleRect.bottom.toRawBits()
        s[6] = Settings.version
        s[7] = if (vertical) 1 else 0
        tabs.forEachIndexed { i, t ->
            val measured = measurer?.invoke(t) ?: 0f
            if (measurer != null) contentScratch[i] = measured
            var ox = 0
            var oy = 0
            var cur: View? = t
            while (cur != null && cur !== bar) {
                ox += cur.left
                oy += cur.top
                cur = cur.parent as? View
            }
            s[8 + i * 5] = ox
            s[9 + i * 5] = oy
            s[10 + i * 5] = t.width
            s[11 + i * 5] = t.height
            s[12 + i * 5] = measured.roundToInt()
        }
        if (s.contentEquals(signature) && motion.geometry != null) return
        scratch = signature
        signature = s
        motion.updateGeometry(
            PillGeometry.of(
                bar = bar,
                tabs = tabs,
                vertical = vertical,
                capsule = capsuleRect,
                measuredContentWidths = if (measurer != null) contentScratch else null,
            ),
        )
    }
}
