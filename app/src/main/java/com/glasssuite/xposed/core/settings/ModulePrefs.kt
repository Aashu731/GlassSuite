package com.glasssuite.xposed.core.settings

import android.content.SharedPreferences
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.PackageRouter
import io.github.libxposed.api.XposedModule

/**
 * Reads and live-syncs per-app settings inside hooked processes via `libxposed` API 102
 * `XposedModule.getRemotePreferences("settings")`.
 */
internal object ModulePrefs {

    @Volatile
    private var remotePrefs: SharedPreferences? = null

    @Volatile
    private var activeProfile: AppProfile = AppProfile.INSTAGRAM

    // Held strongly because SharedPreferences stores listeners in a WeakHashMap.
    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
        runCatching {
            Settings.apply(prefs, activeProfile)
            GlassLog.trace("remote preferences updated live for $activeProfile")
        }
    }

    fun init(module: XposedModule, packageName: String): PackageRouter.FeatureToggles {
        activeProfile = AppProfile.forPackage(packageName)
        val prefs = runCatching {
            module.getRemotePreferences(Settings.PREFS_NAME)
        }.onFailure { t ->
            GlassLog.w("getRemotePreferences unavailable; falling back to defaults", t)
        }.getOrNull()

        remotePrefs = prefs
        if (prefs != null) {
            runCatching {
                Settings.apply(prefs, activeProfile)
                prefs.registerOnSharedPreferenceChangeListener(changeListener)
                GlassLog.i("remote preferences synced for $packageName [$activeProfile] (${prefs.all.size} entries)")
            }.onFailure { t ->
                GlassLog.w("failed to apply remote preferences", t)
            }
        }
        return Settings.readToggles(prefs)
    }

    fun reloadIfAvailable() {
        val prefs = remotePrefs ?: return
        runCatching { Settings.apply(prefs, activeProfile) }
    }
}
