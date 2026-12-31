package com.glasssuite.xposed.hooks.insta.reels

import android.graphics.Point
import android.graphics.Rect
import android.view.View
import com.glasssuite.xposed.hooks.insta.InstaGlassHook
import java.util.WeakHashMap

internal object LithoVisibleArea {

    private val extra = WeakHashMap<View, Int>()
    private val loc = IntArray(2)

    fun set(lithoView: View, px: Int) {
        if (px > 0) InstaGlassHook.ensureVisibleRectHook()
        if (px > 0) extra[lithoView] = px else extra.remove(lithoView)
    }

    fun clear() = extra.clear()

    fun afterGetGlobalVisibleRect(view: View, rect: Rect, offset: Point?, visible: Boolean) {
        if (!visible || extra.isEmpty()) return
        val px = extra[view] ?: return
        val top = offset?.y ?: run {
            view.getLocationInWindow(loc)
            loc[1]
        }
        val bottom = top + view.height
        if (rect.bottom < bottom) rect.bottom = minOf(rect.bottom + px, bottom)
    }
}
