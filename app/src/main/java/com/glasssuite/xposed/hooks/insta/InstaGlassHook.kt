package com.glasssuite.xposed.hooks.insta

import android.app.Activity
import android.graphics.Point
import android.graphics.Rect
import android.os.Bundle
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.HookSupport
import com.glasssuite.xposed.core.glass.ScrollBus
import com.glasssuite.xposed.core.glass.VideoBlur
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.ModulePrefs
import com.glasssuite.xposed.hooks.insta.reels.LithoVisibleArea
import io.github.libxposed.api.XposedModule

/**
 * Feature A — Liquid Glass for Instagram (`com.instagram.android`).
 *
 * Hooks ONLY standard Android framework classes (`Activity`, `View`, `ViewGroup`, `SurfaceView`).
 * Loaded strictly when `toggle_liquid_insta == true`.
 */
internal object InstaGlassHook {

    @Volatile
    private var moduleRef: XposedModule? = null

    @Volatile
    private var active = false

    @Volatile
    private var layoutHooked = false

    @Volatile
    private var visibleRectHooked = false

    fun install(module: XposedModule) {
        if (active) return
        moduleRef = module
        active = true
        InstaWindowWatcher.refreshEnabled()
        safe("Insta Activity hooks") { hookActivity(module) }
        safe("Insta scroll hook") { hookScroll(module) }
        safe("Insta SurfaceView hooks") { hookSurfaceViews(module) }
        GlassLog.i("InstaGlassHook installed")
    }

    fun ensureLayoutHooks() {
        val module = moduleRef ?: return
        if (!active || layoutHooked) return
        layoutHooked = true
        safe("Insta layout hooks") {
            val setLp = View::class.java.getDeclaredMethod("setLayoutParams", ViewGroup.LayoutParams::class.java)
            HookSupport.hookBefore(module, setLp, "ig_setLayoutParams") { chain ->
                val view = chain.thisObject as? View ?: return@hookBefore
                val lp = chain.args.firstOrNull() as? ViewGroup.LayoutParams
                LayoutGuard.beforeSetLayoutParams(view, lp)
            }

            val intType = Int::class.javaPrimitiveType!!
            val measureChild = ViewGroup::class.java.getDeclaredMethod(
                "measureChildWithMargins",
                View::class.java,
                intType,
                intType,
                intType,
                intType,
            )
            HookSupport.hookBefore(module, measureChild, "ig_measureChildWithMargins") { chain ->
                (chain.args.firstOrNull() as? View)?.let(LayoutGuard::beforeMeasureChild)
            }
            GlassLog.i("Insta layout hooks installed")
        }
    }

    fun ensureVisibleRectHook() {
        val module = moduleRef ?: return
        if (!active || visibleRectHooked) return
        visibleRectHooked = true
        safe("Insta getGlobalVisibleRect hook") {
            val getRect = View::class.java.getDeclaredMethod(
                "getGlobalVisibleRect",
                Rect::class.java,
                Point::class.java,
            )
            HookSupport.hookAfter(module, getRect, "ig_getGlobalVisibleRect") { chain, result ->
                val view = chain.thisObject as? View ?: return@hookAfter
                val rect = chain.args.getOrNull(0) as? Rect ?: return@hookAfter
                val offset = chain.args.getOrNull(1) as? Point
                LithoVisibleArea.afterGetGlobalVisibleRect(view, rect, offset, result == true)
            }
            GlassLog.i("Insta visible area hook installed")
        }
    }

    private fun hookActivity(module: XposedModule) {
        val onCreate = Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
        HookSupport.hookAfter(module, onCreate, "ig_activity_onCreate") { chain, _ ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            InstaWindowWatcher.watch(activity)
        }

        val onResume = Activity::class.java.getDeclaredMethod("onResume")
        HookSupport.hookAfter(module, onResume, "ig_activity_onResume") { chain, _ ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            ModulePrefs.reloadIfAvailable()
            InstaWindowWatcher.refreshEnabled()
            val decor = activity.window?.decorView ?: return@hookAfter
            InstaWindowWatcher.requestScan(decor)
        }
    }

    private fun hookScroll(module: XposedModule) {
        val intType = Int::class.javaPrimitiveType!!
        val onScroll = View::class.java.getDeclaredMethod("onScrollChanged", intType, intType, intType, intType)
        HookSupport.hookBefore(module, onScroll, "ig_view_onScrollChanged") { chain ->
            val view = chain.thisObject as? View ?: return@hookBefore
            val t = chain.args[1] as Int
            val oldt = chain.args[3] as Int
            ScrollBus.onScrollChanged(view, t, oldt)
        }
    }

    private fun hookSurfaceViews(module: XposedModule) {
        val onAttached = SurfaceView::class.java.getDeclaredMethod("onAttachedToWindow")
        HookSupport.hookAfter(module, onAttached, "ig_sv_attached") { chain, _ ->
            (chain.thisObject as? SurfaceView)?.let(VideoBlur.Registry::attached)
        }

        val onDetached = SurfaceView::class.java.getDeclaredMethod("onDetachedFromWindow")
        HookSupport.hookBefore(module, onDetached, "ig_sv_detached") { chain ->
            (chain.thisObject as? SurfaceView)?.let(VideoBlur.Registry::detached)
        }
    }
}
