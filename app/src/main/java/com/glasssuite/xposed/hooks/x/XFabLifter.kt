package com.glasssuite.xposed.hooks.x

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lifts X's floating Compose / Spaces / New Message action buttons (`composer_write`, `fab`, etc.)
 * cleanly above `capsuleTop` so the `+` button never collides with the floating glass dock.
 */
internal class XFabLifter(
    private val bar: View,
    private val outerContainer: View,
) {

    private val fabNames = listOf(
        "composer_write",
        "fab",
        "compose_fab",
        "floating_action_button",
        "dm_compose_fab",
        "spaces_fab",
        "main_fab",
        "secondary_fab",
    )

    private val cached = HashMap<String, WeakReference<View>>()
    private var geometricFallbackFab: WeakReference<View>? = null
    private val lastMissAt = HashMap<String, Long>()
    private var lastGeoScanAt = 0L
    private val appliedLift = WeakHashMap<View, Float>()
    private val loc = IntArray(2)
    private var lastTabIndex = -1

    fun update(activeTabIndex: Int, capsuleTop: Float) {
        if (capsuleTop <= 0f) return
        val now = SystemClock.uptimeMillis()
        if (activeTabIndex != lastTabIndex) {
            lastTabIndex = activeTabIndex
            lastMissAt.clear()
            lastGeoScanAt = 0L
        }

        val root = bar.rootView ?: return
        val candidates = ArrayList<View>(4)

        for (name in fabNames) {
            var view = cached[name]?.get()?.takeIf { it.isAttachedToWindow }
            if (view == null) {
                if (now - (lastMissAt[name] ?: 0L) < SEARCH_RETRY_MS) continue
                view = XIds.find(root, name)
                if (view == null) {
                    lastMissAt[name] = now
                    continue
                }
                cached[name] = WeakReference(view)
            }
            if (isEligibleFab(view)) {
                candidates += view
            } else if (appliedLift.containsKey(view)) {
                resetSingle(view)
            }
        }

        if (candidates.isEmpty()) {
            var geo = geometricFallbackFab?.get()?.takeIf { it.isAttachedToWindow && isEligibleFab(it) }
            if (geo == null && now - lastGeoScanAt >= SEARCH_RETRY_MS) {
                lastGeoScanAt = now
                geo = scanBottomRightFab(root, capsuleTop)
                geometricFallbackFab = geo?.let(::WeakReference)
            }
            if (geo != null) candidates += geo
        }

        if (candidates.isEmpty()) return

        val outerTargets = candidates.filter { v ->
            candidates.none { other -> other !== v && XIds.isAncestor(other, v) }
        }

        var maxUntransformedBottom = Float.NEGATIVE_INFINITY
        for (v in outerTargets) {
            val prevOurs = appliedLift[v] ?: 0f
            // If X itself translated the FAB downward > 6dp to hide it on scroll, don't fight X's hide animation.
            if (v.translationY > 6f * bar.resources.displayMetrics.density && prevOurs == 0f) {
                continue
            }
            v.getLocationInWindow(loc)
            val currentTy = v.translationY
            val baseTy = if (abs(currentTy - (-prevOurs)) < 2f) 0f else currentTy
            val bottom = loc[1] - currentTy + baseTy + v.height
            if (bottom > maxUntransformedBottom) {
                maxUntransformedBottom = bottom
            }
        }

        if (!maxUntransformedBottom.isFinite()) return

        val gapPx = FAB_CAPSULE_GAP_DP * bar.resources.displayMetrics.density
        val uniformLift = (maxUntransformedBottom - capsuleTop + gapPx).coerceAtLeast(0f)

        for (v in outerTargets) {
            val prevOurs = appliedLift[v] ?: 0f
            val wantTy = -uniformLift
            if (abs(v.translationY - (-prevOurs)) < 2f || prevOurs == 0f) {
                if (v.translationY != wantTy) {
                    v.translationY = wantTy
                }
                appliedLift[v] = uniformLift
            }
        }
    }

    private fun isEligibleFab(v: View): Boolean {
        if (!v.isShown || v.height <= 0 || v.width <= 0 || v.alpha <= 0.04f) return false
        if (v === bar || v === outerContainer || XIds.isAncestor(outerContainer, v) || XIds.isAncestor(bar, v)) {
            return false
        }
        return true
    }

    private fun scanBottomRightFab(root: View, capsuleTop: Float): View? {
        if (root !is ViewGroup || root.width <= 0 || root.height <= 0) return null
        val density = root.resources.displayMetrics.density
        val minSize = (42f * density).roundToInt()
        val maxW = (176f * density).roundToInt()
        val maxH = (84f * density).roundToInt()
        val minRight = (root.width * 0.70f).roundToInt()
        val minTop = (capsuleTop - 116f * density).roundToInt()

        fun hasClickableDirectChild(vg: ViewGroup): Boolean {
            for (i in 0 until vg.childCount) {
                val c = vg.getChildAt(i) ?: continue
                if (c.isShown && c.isClickable) return true
            }
            return false
        }

        fun walk(vg: ViewGroup, depth: Int): View? {
            if (depth > 18 || !vg.isShown || vg === outerContainer || vg === bar) return null
            // Never reach inside a timeline RecyclerView / ListView and lift a tweet button!
            if (XIds.isScrollingList(vg)) return null

            for (i in vg.childCount - 1 downTo 0) {
                val child = vg.getChildAt(i) ?: continue
                if (!child.isShown || child === outerContainer || child === bar) continue
                if (XIds.isAncestor(outerContainer, child) || XIds.isAncestor(bar, child)) continue
                if (XIds.isScrollingList(child)) continue

                val cls = child.javaClass.name
                val isSquareOrPill = child.width in minSize..maxW && child.height in minSize..maxH
                if (isSquareOrPill) {
                    val looksLikeFab = child is ImageButton ||
                        cls.contains("FloatingActionButton", ignoreCase = true) ||
                        child.isClickable ||
                        child.accessibilityNodeProvider != null ||
                        (child is ViewGroup && hasClickableDirectChild(child))
                    if (looksLikeFab) {
                        child.getLocationInWindow(loc)
                        val rawTop = (loc[1] - child.translationY).roundToInt()
                        val rawBottom = rawTop + child.height
                        val rawRight = (loc[0] - child.translationX + child.width).roundToInt()
                        if (rawRight >= minRight && rawTop >= minTop && rawBottom >= (capsuleTop - 20f * density).roundToInt()) {
                            return child
                        }
                    }
                }
                if (child is ViewGroup) {
                    walk(child, depth + 1)?.let { return it }
                }
            }
            return null
        }

        return walk(root, 0)
    }

    private fun resetSingle(v: View) {
        val prev = appliedLift.remove(v) ?: return
        if (abs(v.translationY - (-prev)) < 2f) {
            v.translationY = 0f
        }
    }

    fun reset() {
        for ((v, prev) in appliedLift) {
            if (abs(v.translationY - (-prev)) < 2f) {
                v.translationY = 0f
            }
        }
        appliedLift.clear()
        cached.clear()
        geometricFallbackFab = null
        lastMissAt.clear()
    }

    private companion object {
        const val FAB_CAPSULE_GAP_DP = 12f
        const val SEARCH_RETRY_MS = 450L
    }
}
