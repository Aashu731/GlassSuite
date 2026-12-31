package com.glasssuite.xposed.core.glass

import android.view.View

/**
 * Dispatches vertical scroll deltas captured from `View.onScrollChanged`
 * to active glass capsule bars for shrink-on-scroll reactions.
 */
internal object ScrollBus {

    fun interface Listener {
        fun onScroll(view: View, dy: Int)
    }

    private val listeners = ArrayList<Listener>(2)

    fun add(listener: Listener) {
        if (listener !in listeners) listeners += listener
    }

    fun remove(listener: Listener) {
        listeners -= listener
    }

    fun onScrollChanged(view: View, t: Int, oldt: Int) {
        if (listeners.isEmpty()) return
        val dy = t - oldt
        if (dy == 0) return
        for (i in listeners.indices.reversed()) {
            listeners[i].onScroll(view, dy)
        }
    }
}
