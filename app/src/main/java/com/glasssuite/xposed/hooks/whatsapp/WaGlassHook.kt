package com.glasssuite.xposed.hooks.whatsapp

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
 * Feature B — Liquid Glass for WhatsApp (`com.whatsapp`) & WhatsApp Business (`com.whatsapp.w4b`).
 *
 * Hooks ONLY standard Android framework classes (`Activity`, `View`, `SurfaceView`).
 * Loaded strictly when `toggle_liquid_wa == true`.
 */
internal object WaGlassHook {

    @Volatile
    private var active = false

    private val watchers = WeakHashMap<View, WindowWatcher>()

    fun install(module: XposedModule, packageName: String) {
        if (active) return
        active = true
        safe("WhatsApp Activity hooks") { hookActivity(module) }
        safe("WhatsApp scroll hook") { hookScroll(module) }
        safe("WhatsApp SurfaceView hooks") { hookSurfaceViews(module) }
        GlassLog.i("WaGlassHook installed for $packageName")
    }

    fun requestScan(root: View?) {
        val decor = root ?: return
        watchers[decor]?.let {
            it.dirty = true
            decor.invalidate()
        }
    }

    private fun hookActivity(module: XposedModule) {
        val onCreate = Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
        HookSupport.hookAfter(module, onCreate, "wa_activity_onCreate") { chain, _ ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            watch(activity)
        }

        val onResume = Activity::class.java.getDeclaredMethod("onResume")
        HookSupport.hookAfter(module, onResume, "wa_activity_onResume") { chain, _ ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            ModulePrefs.reloadIfAvailable()
            watch(activity)
            requestScan(activity.window?.decorView)
        }
    }

    private fun hookScroll(module: XposedModule) {
        val intType = Int::class.javaPrimitiveType!!
        val onScroll = View::class.java.getDeclaredMethod("onScrollChanged", intType, intType, intType, intType)
        HookSupport.hookBefore(module, onScroll, "wa_view_onScrollChanged") { chain ->
            val view = chain.thisObject as? View ?: return@hookBefore
            val t = chain.args[1] as Int
            val oldt = chain.args[3] as Int
            ScrollBus.onScrollChanged(view, t, oldt)
        }
    }

    private fun hookSurfaceViews(module: XposedModule) {
        val onAttached = SurfaceView::class.java.getDeclaredMethod("onAttachedToWindow")
        HookSupport.hookAfter(module, onAttached, "wa_sv_attached") { chain, _ ->
            (chain.thisObject as? SurfaceView)?.let(VideoBlur.Registry::attached)
        }

        val onDetached = SurfaceView::class.java.getDeclaredMethod("onDetachedFromWindow")
        HookSupport.hookBefore(module, onDetached, "wa_sv_detached") { chain ->
            (chain.thisObject as? SurfaceView)?.let(VideoBlur.Registry::detached)
        }
    }

    private fun watch(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (watchers.containsKey(decor)) return
        watchers[decor] = WindowWatcher(activity.javaClass.simpleName, decor)
    }

    private class WindowWatcher(
        private val activityName: String,
        private val decor: View,
    ) {
        var dirty = true
        private var checks = 0

        private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }

        private val preDraw = ViewTreeObserver.OnPreDrawListener {
            var draw = true
            if (dirty && !Debug.isOff) {
                dirty = false
                safe("WhatsApp bar scan") { draw = !scan() }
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
                    safe("stopping WhatsApp watch") {
                        watchers.remove(decor)
                        v.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
                        v.viewTreeObserver.removeOnPreDrawListener(preDraw)
                    }
                    v.removeOnAttachStateChangeListener(this)
                }
            })
        }

        private fun scan(): Boolean {
            Trace.beginSection("GlassSuite:waScan")
            try {
                val installed = WaTabBar.tryInstall(decor)
                if (!installed && activityName.contains("HomeActivity", ignoreCase = true)) {
                    checks++
                    if (checks == 8 && WaIds.find(decor, "bottom_nav") == null) {
                        GlassLog.wOnce(
                            "wa_home_missing_bottom_nav:${decor.context.packageName}",
                            "Expected bottom_nav not found in $activityName (${decor.context.packageName}); leaving stock WhatsApp UI untouched",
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
