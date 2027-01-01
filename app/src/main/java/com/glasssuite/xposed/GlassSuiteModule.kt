package com.glasssuite.xposed

import com.glasssuite.xposed.core.Debug
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.PackageRouter
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.ModulePrefs
import com.glasssuite.xposed.hooks.insta.InstaGlassHook
import com.glasssuite.xposed.hooks.whatsapp.WaEmojiHook
import com.glasssuite.xposed.hooks.whatsapp.WaGlassHook
import com.glasssuite.xposed.hooks.x.XGlassHook
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * Primary `libxposed` API 102 module entry point (`META-INF/xposed/java_init.list`).
 *
 * Reads remote preferences and routes hooks strictly per target package and independent
 * boolean toggle (`toggle_liquid_insta`, `toggle_liquid_wa`, `toggle_wa_sys_emoji`).
 */
class GlassSuiteModule : XposedModule() {

    @Volatile
    private var currentProcessName: String = ""

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        safe("onModuleLoaded") {
            currentProcessName = param.processName
            GlassLog.bindXposedSink { priority, tag, msg, tr ->
                if (tr != null) log(priority, tag, msg, tr) else log(priority, tag, msg)
            }
            GlassLog.i("GlassSuite loaded in process=${param.processName} ($frameworkName $frameworkVersion, API $apiVersion)")
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        safe("onPackageReady(${param.packageName})") {
            if (Debug.isOff) {
                GlassLog.i("disabled via debug.glasssuite.off; skipping all hooks")
                return
            }
            val process = currentProcessName.ifEmpty { param.packageName }
            if (!param.isFirstPackage || process != param.packageName) return

            if (param.packageName !in PackageRouter.ALL_TARGET_PACKAGES) return

            val toggles = ModulePrefs.init(this, param.packageName)
            val activated = PackageRouter.dispatch(
                packageName = param.packageName,
                processName = process,
                isFirstPackage = param.isFirstPackage,
                toggles = toggles,
                onInstaGlass = { InstaGlassHook.install(this) },
                onWaGlass = { WaGlassHook.install(this, param.packageName) },
                onWaEmoji = { WaEmojiHook.install(this) },
                onXGlass = { XGlassHook.install(this) },
                onFailure = { target, err ->
                    GlassLog.w("failed to activate $target in ${param.packageName}", err)
                },
            )
            GlassLog.i("activated hooks in ${param.packageName}: $activated (toggles=$toggles)")
        }
    }

    override fun onHotReloading(param: XposedModuleInterface.HotReloadingParam): Boolean = false
}
