package com.glasssuite.xposed.hooks.whatsapp

import android.os.SystemClock
import android.view.View
import java.lang.ref.WeakReference

/**
 * Uniformly lifts WhatsApp's floating action buttons (`fab`, `fabText`, and
 * `extended_mini_fab` / Ask Meta AI) above `capsuleTop` by a shared vertical delta
 * so they never collide with the floating glass capsule or with one another.
 */
internal class WaFabLifter(private val bar: View) {

    private val fabNames = listOf(
        "fab",
        "fabText",
        "extended_mini_fab",
        "mini_fab",
        "second_fab",
    )

    private val cached = HashMap<String, WeakReference<View>>()
    private val lastMissAt = HashMap<String, Long>()
    private val touched = HashSet<WeakReference<View>>()
    private val loc = IntArray(2)
    private var lastTabIndex = -1

    fun update(activeTabIndex: Int, capsuleTop: Float) {
        if (capsuleTop <= 0f) return
        val now = SystemClock.uptimeMillis()
        if (activeTabIndex != lastTabIndex) {
            lastTabIndex = activeTabIndex
            lastMissAt.clear()
        }

        val root = bar.rootView ?: return
        val candidates = ArrayList<View>(fabNames.size)

        for (name in fabNames) {
            var view = cached[name]?.get()?.takeIf { it.isAttachedToWindow }
            if (view == null) {
                if (now - (lastMissAt[name] ?: 0L) < SEARCH_RETRY_MS) continue
                view = WaIds.find(root, name)
                if (view == null) {
                    lastMissAt[name] = now
                    continue
                }
                cached[name] = WeakReference(view)
            }
            if (!view.isShown || view.height <= 0 || view.alpha <= 0.01f) {
                if (view.translationY != 0f) view.translationY = 0f
                continue
            }
            candidates += view
        }

        if (candidates.isEmpty()) return

        // Deduplicate nested views (e.g. `fabText` inside an extended `fab` container) so nothing lifts twice.
        val outerTargets = candidates.filter { v ->
            candidates.none { other -> other !== v && WaIds.isAncestor(other, v) }
        }

        var maxUntransformedBottom = Float.NEGATIVE_INFINITY
        for (v in outerTargets) {
            v.getLocationInWindow(loc)
            val bottom = loc[1] - v.translationY + v.height
            if (bottom > maxUntransformedBottom) {
                maxUntransformedBottom = bottom
            }
        }

        val gapPx = FAB_CAPSULE_GAP_DP * bar.resources.displayMetrics.density
        val uniformLift = (maxUntransformedBottom - capsuleTop + gapPx).coerceAtLeast(0f)

        for (v in outerTargets) {
            if (v.translationY != -uniformLift) {
                v.translationY = -uniformLift
                touched += WeakReference(v)
            }
        }
    }

    fun reset() {
        for (ref in touched) {
            ref.get()?.let { if (it.translationY != 0f) it.translationY = 0f }
        }
        for (ref in cached.values) {
            ref.get()?.let { if (it.translationY != 0f) it.translationY = 0f }
        }
        touched.clear()
        cached.clear()
        lastMissAt.clear()
    }

    private companion object {
        const val FAB_CAPSULE_GAP_DP = 12f
        const val SEARCH_RETRY_MS = 400L
    }
}
