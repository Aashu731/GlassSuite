package com.glasssuite.xposed.hooks.x

import android.app.Activity
import android.os.Bundle
import android.os.Trace
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import com.glasssuite.xposed.core.Debug
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.HookSupport
import com.glasssuite.xposed.core.glass.ScrollBus
import com.glasssuite.xposed.core.glass.VideoBlur
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.ModulePrefs
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

/**
 * Feature D — Liquid Glass Bottom Navigation Dock for **X** (`com.twitter.android`).
 *
 * Hooks ONLY standard Android framework classes (`Activity`, `View`, `SurfaceView`).
 * Loaded strictly when `toggle_liquid_x == true`.
 */
internal object XGlassHook {

    @Volatile
    private var active = false

    private val watchers = WeakHashMap<View, WindowWatcher>()

    fun install(module: XposedModule) {
        if (active) return
        active = true
        safe("X Activity hooks") { hookActivity(module) }
        safe("X scroll hook") { hookScroll(module) }
        safe("X SurfaceView hooks") { hookSurfaceViews(module) }
        GlassLog.i("XGlassHook installed for ${XIds.PACKAGE}")
    }

    fun requestScan(root: View?) {
        val decor = root ?: return
        watchers[decor]?.triggerRescan()
    }

    private fun hookActivity(module: XposedModule) {
        val onCreate = Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
        HookSupport.hookAfter(module, onCreate, "x_activity_onCreate") { chain, _ ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            watch(activity)
        }

        val onResume = Activity::class.java.getDeclaredMethod("onResume")
        HookSupport.hookAfter(module, onResume, "x_activity_onResume") { chain, _ ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            ModulePrefs.reloadIfAvailable()
            watch(activity)
            requestScan(activity.window?.decorView)
        }

        val onFocus = Activity::class.java.getDeclaredMethod("onWindowFocusChanged", Boolean::class.javaPrimitiveType!!)
        HookSupport.hookAfter(module, onFocus, "x_activity_onWindowFocusChanged") { chain, _ ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            val hasFocus = chain.args.firstOrNull() as? Boolean ?: false
            if (hasFocus) {
                watch(activity)
                requestScan(activity.window?.decorView)
            }
        }
    }

    private fun hookScroll(module: XposedModule) {
        val intType = Int::class.javaPrimitiveType!!
        val onScroll = View::class.java.getDeclaredMethod("onScrollChanged", intType, intType, intType, intType)
        HookSupport.hookBefore(module, onScroll, "x_view_onScrollChanged") { chain ->
            val view = chain.thisObject as? View ?: return@hookBefore
            val t = chain.args[1] as Int
            val oldt = chain.args[3] as Int
            ScrollBus.onScrollChanged(view, t, oldt)
        }
    }

    private fun hookSurfaceViews(module: XposedModule) {
        val onAttached = SurfaceView::class.java.getDeclaredMethod("onAttachedToWindow")
        HookSupport.hookAfter(module, onAttached, "x_sv_attached") { chain, _ ->
            (chain.thisObject as? SurfaceView)?.let(VideoBlur.Registry::attached)
        }

        val onDetached = SurfaceView::class.java.getDeclaredMethod("onDetachedFromWindow")
        HookSupport.hookBefore(module, onDetached, "x_sv_detached") { chain ->
            (chain.thisObject as? SurfaceView)?.let(VideoBlur.Registry::detached)
        }
    }

    private fun watch(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        val existing = watchers[decor]
        if (existing != null) {
            existing.scheduleRetriesIfNeeded()
            return
        }
        watchers[decor] = WindowWatcher(activity.javaClass.simpleName, decor)
    }

    private class WindowWatcher(
        private val activityName: String,
        private val decor: View,
    ) {
        var dirty = true
        private var checks = 0
        private var retryIndex = 0
        private var retryScheduled = false

        private val retryDelaysMs = longArrayOf(120L, 320L, 700L, 1400L, 2600L, 4500L)

        private val retryRunnable = object : Runnable {
            override fun run() {
                retryScheduled = false
                if (!decor.isAttachedToWindow || Debug.isOff || XTabBar.hasInstalledIn(decor)) return
                dirty = true
                decor.invalidate()
                safe("X deferred scan") { scan() }
                if (!XTabBar.hasInstalledIn(decor) && retryIndex < retryDelaysMs.size) {
                    val delay = retryDelaysMs[retryIndex++]
                    retryScheduled = true
                    decor.postDelayed(this, delay)
                }
            }
        }

        private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }

        private val preDraw = ViewTreeObserver.OnPreDrawListener {
            var draw = true
            if (dirty && !Debug.isOff) {
                dirty = false
                safe("X bar scan") { draw = !scan() }
            }
            draw
        }

        init {
            val vto = decor.viewTreeObserver
            vto.addOnGlobalLayoutListener(layoutListener)
            vto.addOnPreDrawListener(preDraw)
            scheduleRetriesIfNeeded()
            decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    scheduleRetriesIfNeeded()
                }

                override fun onViewDetachedFromWindow(v: View) {
                    safe("stopping X watch") {
                        watchers.remove(decor)
                        v.removeCallbacks(retryRunnable)
                        v.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
                        v.viewTreeObserver.removeOnPreDrawListener(preDraw)
                    }
                    v.removeOnAttachStateChangeListener(this)
                }
            })
        }

        fun triggerRescan() {
            dirty = true
            decor.invalidate()
            scheduleRetriesIfNeeded()
        }

        fun scheduleRetriesIfNeeded() {
            if (XTabBar.hasInstalledIn(decor)) return
            retryIndex = 0
            if (!retryScheduled) {
                retryScheduled = true
                decor.postDelayed(retryRunnable, retryDelaysMs[retryIndex++])
            }
        }

        private fun scan(): Boolean {
            Trace.beginSection("GlassSuite:xScan")
            try {
                if (XTabBar.hasInstalledIn(decor)) return false
                val installed = XTabBar.tryInstall(decor)
                if (!installed && activityName.contains("Main", ignoreCase = true)) {
                    checks++
                    if (checks == 18 && XIds.findNavBar(decor) == null) {
                        GlassLog.wOnce(
                            "x_main_missing_bottom_bar",
                            "Expected bottom navigation bar not found in $activityName (${XIds.PACKAGE}); leaving stock X UI untouched",
                        )
                    }
                }
                return installed
            } finally {
                Trace.endSection()
            }
        }
    }
}
