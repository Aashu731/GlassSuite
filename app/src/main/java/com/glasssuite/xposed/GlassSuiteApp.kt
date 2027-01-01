package com.glasssuite.xposed

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.PackageRouter
import com.glasssuite.xposed.core.settings.AppProfile
import com.glasssuite.xposed.core.settings.Settings
import com.glasssuite.xposed.core.settings.TargetApps
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Companion `Application` that binds `XposedServiceHelper` (`libxposed` service API 102)
 * and synchronizes preferences directly to LSPosed / Vector `RemotePreferences`.
 */
class GlassSuiteApp : Application(), XposedServiceHelper.OnServiceListener {

    fun interface ServiceListener {
        fun onServiceChanged(service: XposedService?)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        runCatching {
            XposedServiceHelper.registerListener(this)
        }.onFailure { t ->
            GlassLog.w("XposedServiceHelper registration failed", t)
        }
    }

    override fun onServiceBind(service: XposedService) {
        xposedService = service
        runCatching {
            syncLocalToRemote(this, service)
        }.onFailure { t ->
            GlassLog.w("initial local -> remote prefs sync failed", t)
        }
        listeners.forEach { it.onServiceChanged(service) }
        // Automatically prompt LSPosed / Vector to add any newly-supported installed target app
        // (such as X `com.twitter.android` after upgrading from v1.0.0 -> v1.1.0!) to module scope.
        Handler(Looper.getMainLooper()).postDelayed({
            autoRequestMissingEnabledScopes(this, service)
        }, 450L)
    }

    override fun onServiceDied(service: XposedService) {
        if (xposedService === service) {
            xposedService = null
        }
        listeners.forEach { it.onServiceChanged(xposedService) }
    }

    companion object {
        @Volatile
        private var instance: GlassSuiteApp? = null

        @Volatile
        var xposedService: XposedService? = null
            private set

        @Volatile
        private var autoPromptedMissingScopes = false

        private val listeners = CopyOnWriteArraySet<ServiceListener>()

        fun addServiceListener(listener: ServiceListener) {
            listeners.add(listener)
            listener.onServiceChanged(xposedService)
        }

        fun removeServiceListener(listener: ServiceListener) {
            listeners.remove(listener)
        }

        fun notifyScopeChanged() {
            val svc = xposedService
            listeners.forEach { it.onServiceChanged(svc) }
        }

        fun activeScopeSet(service: XposedService? = xposedService): Set<String> =
            runCatching { service?.scope?.toSet().orEmpty() }.getOrDefault(emptySet())

        fun ensureInScope(
            context: Context,
            packages: List<String>,
            restartOnApprove: Boolean = true,
            onReady: (() -> Unit)? = null,
        ) {
            val svc = xposedService
            if (svc == null) {
                onReady?.invoke()
                return
            }
            val current = activeScopeSet(svc)
            val installedMissing = packages.filter { pkg ->
                pkg !in current && TargetApps.shortVersion(context, pkg) != null
            }
            if (installedMissing.isEmpty()) {
                onReady?.invoke()
                return
            }
            requestScopesInternal(context.applicationContext, svc, installedMissing, restartOnApprove, onReady)
        }

        private fun autoRequestMissingEnabledScopes(context: Context, service: XposedService) {
            if (autoPromptedMissingScopes) return
            val prefs = remotePrefsOrNull(service) ?: localPrefs(context)
            val toggles = Settings.readToggles(prefs)
            val current = activeScopeSet(service)
            val wanted = ArrayList<String>(4)
            if (toggles.liquidInsta) wanted += PackageRouter.PKG_INSTAGRAM
            if (toggles.liquidWa || toggles.waSysEmoji) {
                wanted += PackageRouter.PKG_WHATSAPP
                wanted += PackageRouter.PKG_WHATSAPP_BUSINESS
            }
            if (toggles.liquidX) wanted += PackageRouter.PKG_X

            val missingInstalled = wanted.filter { pkg ->
                pkg !in current && TargetApps.shortVersion(context, pkg) != null
            }
            if (missingInstalled.isEmpty()) return
            autoPromptedMissingScopes = true
            requestScopesInternal(context.applicationContext, service, missingInstalled, restartOnApprove = true, onReady = null)
        }

        private fun requestScopesInternal(
            appContext: Context,
            service: XposedService,
            missing: List<String>,
            restartOnApprove: Boolean,
            onReady: (() -> Unit)?,
        ) {
            runCatching {
                service.requestScope(
                    missing,
                    object : XposedService.OnScopeEventListener {
                        override fun onScopeRequestApproved(approved: List<String>) {
                            Handler(Looper.getMainLooper()).post {
                                notifyScopeChanged()
                                if (approved.isNotEmpty()) {
                                    Toast.makeText(
                                        appContext,
                                        "Added ${approved.joinToString()} to LSPosed scope.",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    if (restartOnApprove) {
                                        if (PackageRouter.PKG_X in approved) TargetApps.restartX(appContext)
                                        if (PackageRouter.PKG_INSTAGRAM in approved) TargetApps.restartInstagram(appContext)
                                        if (approved.any { it in PackageRouter.WHATSAPP_PACKAGES }) {
                                            TargetApps.restartWhatsApp(appContext)
                                        }
                                    }
                                }
                                onReady?.invoke()
                            }
                        }

                        override fun onScopeRequestFailed(message: String) {
                            Handler(Looper.getMainLooper()).post {
                                Toast.makeText(
                                    appContext,
                                    "Please enable ${missing.joinToString()} in LSPosed / Vector scope ($message).",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    },
                )
            }.onFailure {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        appContext,
                        "Enable ${missing.joinToString()} in LSPosed / Vector module scope, then restart the app.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }

        fun localPrefs(context: Context): SharedPreferences =
            context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)

        fun remotePrefsOrNull(service: XposedService? = xposedService): SharedPreferences? =
            runCatching { service?.getRemotePreferences(Settings.PREFS_NAME) }.getOrNull()

        private fun syncLocalToRemote(context: Context, service: XposedService) {
            val local = localPrefs(context)
            val remote = service.getRemotePreferences(Settings.PREFS_NAME)
            val remoteAll = remote.all
            val localAll = local.all

            if (remoteAll.isEmpty() && localAll.isNotEmpty()) {
                val editor = remote.edit()
                for ((k, v) in localAll) {
                    if (k.startsWith("ui_")) continue
                    when (v) {
                        is Boolean -> editor.putBoolean(k, v)
                        is Float -> editor.putFloat(k, v)
                        is Int -> editor.putInt(k, v)
                        is Long -> editor.putLong(k, v)
                        is String -> editor.putString(k, v)
                    }
                }
                editor.apply()
            } else if (remoteAll.isNotEmpty()) {
                val editor = local.edit()
                for ((k, v) in remoteAll) {
                    when (v) {
                        is Boolean -> editor.putBoolean(k, v)
                        is Float -> editor.putFloat(k, v)
                        is Int -> editor.putInt(k, v)
                        is Long -> editor.putLong(k, v)
                        is String -> editor.putString(k, v)
                    }
                }
                editor.apply()
            }
        }
    }
}

/**
 * Dual-write preference store supporting independent per-app tuning profiles
 * ([AppProfile.INSTAGRAM] vs [AppProfile.WHATSAPP]) synced over `RemotePreferences`.
 */
internal class SettingsStore(context: Context) {

    private val local: SharedPreferences = GlassSuiteApp.localPrefs(context)

    private fun activePrefs(): SharedPreferences =
        GlassSuiteApp.remotePrefsOrNull() ?: local

    fun applyToEngine(profile: AppProfile) {
        Settings.apply(activePrefs(), profile)
    }

    fun getBoolean(key: String, default: Boolean): Boolean =
        runCatching { activePrefs().getBoolean(key, default) }.getOrDefault(default)

    fun getSettingBool(profile: AppProfile, setting: Settings.Bool): Boolean =
        runCatching { Settings.readBool(activePrefs(), profile, setting) }.getOrDefault(setting.default)

    fun getSettingFloat(profile: AppProfile, setting: Settings.Number): Float =
        runCatching { Settings.readFloat(activePrefs(), profile, setting) }.getOrDefault(setting.default)

    fun putBoolean(key: String, value: Boolean) {
        local.edit().putBoolean(key, value).apply()
        runCatching { GlassSuiteApp.remotePrefsOrNull()?.edit()?.putBoolean(key, value)?.apply() }
    }

    fun putSettingBool(profile: AppProfile, setting: Settings.Bool, value: Boolean) {
        putBoolean(profile.scopedKey(setting.key), value)
    }

    fun putSettingFloat(profile: AppProfile, setting: Settings.Number, value: Float) {
        val scoped = profile.scopedKey(setting.key)
        local.edit().putFloat(scoped, value).apply()
        runCatching { GlassSuiteApp.remotePrefsOrNull()?.edit()?.putFloat(scoped, value)?.apply() }
    }

    fun resetSetting(profile: AppProfile, setting: Settings.Setting) {
        val scoped = profile.scopedKey(setting.key)
        local.edit().remove(scoped).apply()
        runCatching { GlassSuiteApp.remotePrefsOrNull()?.edit()?.remove(scoped)?.apply() }
    }

    fun resetGlassSettings(profile: AppProfile) {
        val localEd = local.edit()
        val remoteEd = runCatching { GlassSuiteApp.remotePrefsOrNull()?.edit() }.getOrNull()
        for (s in Settings.all) {
            val scoped = profile.scopedKey(s.key)
            localEd.remove(scoped)
            remoteEd?.remove(scoped)
        }
        localEd.apply()
        runCatching { remoteEd?.apply() }
        applyToEngine(profile)
    }

    val uiPrefs: SharedPreferences get() = local
}
