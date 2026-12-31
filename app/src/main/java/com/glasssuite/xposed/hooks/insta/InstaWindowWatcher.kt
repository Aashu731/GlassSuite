package com.glasssuite.xposed.hooks.insta

import android.app.Activity
import android.os.Trace
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.glasssuite.xposed.core.Debug
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.GlassParams
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * Monitors Instagram Activity windows and mounts [InstaTabBar] or [RailGlass]
 * before the first visible frame so there is never a flash of stock UI.
 */
internal object InstaWindowWatcher {

    @Volatile
    var enabled = true
        private set

    private val watchers = WeakHashMap<View, Watcher>()
    private const val WIDE_WINDOW_DP = 600

    fun watch(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (watchers.containsKey(decor)) return
        watchers[decor] = Watcher(decor)
    }

    fun refreshEnabled() {
        enabled = !Debug.isOff
    }

    fun requestScan(root: View) {
        watchers[root]?.let {
            it.dirty = true
            root.invalidate()
        }
    }

    private class Watcher(private val decor: View) {
        var dirty = true

        private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }

        private val preDraw = ViewTreeObserver.OnPreDrawListener {
            var draw = true
            if (dirty && enabled) {
                dirty = false
                safe("Insta bar scan") { draw = !scan() }
            }
            draw
        }

        init {
            val vto = decor.viewTreeObserver
            vto.addOnGlobalLayoutListener(layoutListener)
            vto.addOnPreDrawListener(preDraw)
            decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit

                override fun onViewDetachedFromWindow(v: View) {
                    safe("stopping Insta watch") {
                        watchers.remove(decor)
                        v.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
                        v.viewTreeObserver.removeOnPreDrawListener(preDraw)
                    }
                    v.removeOnAttachStateChangeListener(this)
                }
            })
        }

        private var bar: WeakReference<ViewGroup>? = null

        fun scan(): Boolean {
            Trace.beginSection("GlassSuite:igScan")
            try {
                if (GlassParams.RAIL_GLASS && decor.resources.configuration.screenWidthDp >= WIDE_WINDOW_DP) {
                    (IgIds.find(decor, "ls_nav_bar") as? ViewGroup)?.let(RailGlass::attach)
                }
                val known = bar?.get()?.takeIf { it.isAttachedToWindow }
                if (known != null && InstaTabBar.isInstalled(known)) return false
                val found = known ?: (IgIds.find(decor, "tab_bar") as? ViewGroup)?.also { bar = WeakReference(it) }
                return found != null && InstaTabBar.install(found)
            } finally {
                Trace.endSection()
            }
        }
    }
}
