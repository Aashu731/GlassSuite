package com.glasssuite.xposed.hooks.insta

import android.view.View
import android.view.ViewGroup
import com.glasssuite.xposed.core.GlassLog
import java.util.WeakHashMap

internal object LayoutGuard {

    class Rule(
        val bottomMargin: () -> Int,
        val height: (() -> Int)? = null,
        val onIncomingMargin: (Int) -> Unit = {},
        val onIncomingHeight: (Int) -> Unit = {},
    )

    private val rules = WeakHashMap<View, Rule>()

    fun register(view: View, rule: Rule) {
        InstaGlassHook.ensureLayoutHooks()
        rules[view] = rule
    }

    fun unregister(view: View) {
        rules.remove(view)
    }

    fun beforeSetLayoutParams(view: View, lp: ViewGroup.LayoutParams?) {
        if (rules.isEmpty() || lp == null) return
        val rule = rules[view] ?: return
        fix(view, rule, lp, "intercepted")
    }

    fun beforeMeasureChild(child: View) {
        if (rules.isEmpty()) return
        val rule = rules[child] ?: return
        val lp = child.layoutParams ?: return
        fix(child, rule, lp, "fixed on measure")
    }

    private fun fix(view: View, rule: Rule, lp: ViewGroup.LayoutParams, how: String) {
        rule.height?.invoke()?.let { want ->
            if (want > 0 && lp.height != want) {
                rule.onIncomingHeight(lp.height)
                GlassLog.trace("$how: ${IgIds.nameOf(view)} height ${lp.height} -> $want")
                lp.height = want
            }
        }
        val margins = lp as? ViewGroup.MarginLayoutParams ?: return
        val want = rule.bottomMargin()
        if (margins.bottomMargin != want) {
            rule.onIncomingMargin(margins.bottomMargin)
            GlassLog.trace("$how: ${IgIds.nameOf(view)} mar.bottom ${margins.bottomMargin} -> $want")
            margins.bottomMargin = want
        }
    }
}
