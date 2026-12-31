package com.glasssuite.xposed.hooks.whatsapp

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * Dynamic package-aware resource resolution and tab content geometry for official
 * WhatsApp (`com.whatsapp`) and WhatsApp Business (`com.whatsapp.w4b`).
 */
internal object WaIds {

    private val idCache = ConcurrentHashMap<String, Int>()

    fun resolveId(view: View, name: String): Int {
        val pkg = view.context.packageName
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

    fun findAncestor(start: View, name: String): ViewGroup? {
        val targetId = resolveId(start, name).takeIf { it != 0 } ?: return null
        var p = start.parent
        while (p is View) {
            if (p.id == targetId && p is ViewGroup) return p
            p = p.parent
        }
        return null
    }

    fun nameOf(view: View): String = runCatching {
        if (view.id != View.NO_ID) view.resources.getResourceEntryName(view.id) else view.javaClass.simpleName
    }.getOrElse {
        view.javaClass.simpleName
    }

    fun labelOf(tab: View, fallbackIndex: Int): String {
        findLabelText(tab)?.takeIf { it.isNotBlank() }?.let { return it }
        tab.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { return it.substringBefore(',') }
        return nameOf(tab).ifBlank { "tab_$fallbackIndex" }
    }

    private fun findLabelText(view: View): String? {
        if (view is TextView && view.visibility == View.VISIBLE) {
            val txt = view.text?.toString()?.trim()
            if (!txt.isNullOrEmpty() && !isBadgeDigits(txt)) return txt
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                findLabelText(child)?.let { return it }
            }
        }
        return null
    }

    private fun isBadgeDigits(text: String): Boolean =
        text.all { it.isDigit() || it == '+' || it == '.' || it == ',' }

    fun isSelected(tab: View): Boolean {
        if (tab.isSelected || tab.isActivated || (tab is android.widget.Checkable && tab.isChecked)) return true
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

    /**
     * Measures the true centered horizontal width of a WhatsApp tab's icon (`~24dp`)
     * and non-badge text label (`Chats`, `Updates`, `Communities`, `Calls`, `You`),
     * completely ignoring unread badge overlays so badge pills never skew pill sizing.
     */
    fun measureTabContentWidth(tab: View): Float {
        val density = tab.resources.displayMetrics.density
        val minIconPx = 24f * density
        if (tab !is ViewGroup || tab.width <= 0) return minIconPx

        var maxLabelWidth = 0f
        var iconWidth = minIconPx

        fun visit(v: View) {
            if (v.visibility != View.VISIBLE) return
            val entry = runCatching {
                if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else ""
            }.getOrDefault("")
            if (entry.contains("badge", ignoreCase = true)) return

            if (v is TextView) {
                val raw = v.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty() && !isBadgeDigits(raw)) {
                    val paintW = ceil(v.paint.measureText(raw))
                    if (paintW > maxLabelWidth) maxLabelWidth = paintW
                }
            } else if (v is ImageView && v.width > 0 && v.width <= (36f * density)) {
                if (v.width.toFloat() > iconWidth) iconWidth = v.width.toFloat()
            }

            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    v.getChildAt(i)?.let(::visit)
                }
            }
        }

        visit(tab)
        return maxOf(iconWidth, maxLabelWidth)
    }

    /**
     * Measures the vertical union `[top .. bottom]` (in [anchor] coordinates) of visible
     * icons and text labels across [tabs] so the glass capsule centers vertically around
     * the actual icon+label stack with symmetrical top and bottom breathing room.
     */
    fun measureVerticalContentRange(anchor: View, tabs: List<View>, outRange: FloatArray): Boolean {
        val density = anchor.resources.displayMetrics.density
        var minTop = Float.POSITIVE_INFINITY
        var maxBottom = Float.NEGATIVE_INFINITY

        fun offsetRelativeY(v: View): Float {
            var oy = 0f
            var cur: View? = v
            while (cur != null && cur !== anchor) {
                oy += cur.top
                cur = cur.parent as? View
            }
            return if (cur === anchor) oy else Float.NaN
        }

        fun visit(v: View) {
            if (v.visibility != View.VISIBLE || v.height <= 0) return
            val entry = runCatching {
                if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else ""
            }.getOrDefault("")
            // Measure primary icons and labels (badge clearance is accounted for in capsule height)
            val isBadge = entry.contains("badge", ignoreCase = true)
            if (!isBadge && (v is ImageView || v is TextView)) {
                val valid = if (v is TextView) {
                    val raw = v.text?.toString()?.trim().orEmpty()
                    raw.isNotEmpty() && !isBadgeDigits(raw)
                } else {
                    v.height <= (40f * density)
                }
                if (valid) {
                    val topY = offsetRelativeY(v)
                    if (!topY.isNaN()) {
                        if (topY < minTop) minTop = topY
                        if (topY + v.height > maxBottom) maxBottom = topY + v.height
                    }
                }
            }
            if (v is ViewGroup && !isBadge) {
                for (i in 0 until v.childCount) {
                    v.getChildAt(i)?.let(::visit)
                }
            }
        }

        tabs.forEach(::visit)
        if (maxBottom <= minTop || !minTop.isFinite() || !maxBottom.isFinite()) return false
        outRange[0] = minTop
        outRange[1] = maxBottom
        return true
    }
}
