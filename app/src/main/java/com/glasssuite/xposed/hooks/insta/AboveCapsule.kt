package com.glasssuite.xposed.hooks.insta

import android.os.SystemClock
import android.view.View
import com.glasssuite.xposed.core.settings.GlassParams
import java.lang.ref.WeakReference

internal class AboveCapsule(private val bar: View) {

    private val found = HashMap<String, WeakReference<View>>()
    private val misses = HashMap<String, Long>()
    private var lastTab: String? = null
    private val loc = IntArray(2)

    fun update(tab: String?, capsuleTop: Float) {
        val gap = GlassParams.REELS_UI_GAP_DP * bar.resources.displayMetrics.density
        val now = SystemClock.uptimeMillis()
        if (tab != lastTab) {
            lastTab = tab
            misses.clear()
        }
        for (name in GlassParams.LIFT_ABOVE_CAPSULE) {
            var view = found[name]?.get()?.takeIf { it.isAttachedToWindow }
            if (view == null) {
                if (now - (misses[name] ?: 0L) < SEARCH_RETRY_MS) continue
                view = IgIds.find(bar.rootView, name)
                if (view == null) {
                    misses[name] = now
                    continue
                }
                found[name] = WeakReference(view)
            }
            val target = view.parent as? View ?: view
            if (!view.isShown) {
                if (target.translationY != 0f) target.translationY = 0f
                continue
            }
            view.getLocationInWindow(loc)
            val bottom = loc[1] - target.translationY + view.height
            val lift = (bottom - capsuleTop + gap).coerceAtLeast(0f)
            if (target.translationY != -lift) target.translationY = -lift
        }
    }

    fun reset() {
        found.values.forEach { ref -> ref.get()?.let { ((it.parent as? View) ?: it).translationY = 0f } }
        found.clear()
    }

    private companion object {
        const val SEARCH_RETRY_MS = 500L
    }
}
