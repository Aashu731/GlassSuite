package com.glasssuite.xposed.core.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.widget.Toast
import com.glasssuite.xposed.core.PackageRouter
import kotlin.concurrent.thread

/**
 * Version lookup, app launching, and root force-stop helpers for Instagram,
 * WhatsApp, and WhatsApp Business.
 */
internal object TargetApps {

    const val IG_FLOATING_BAR_SINCE = 452
    const val IG_FLOATING_BAR_OFFSET_DP = 32f

    data class AppStatus(
        val packageName: String,
        val label: String,
        val versionName: String?,
    ) {
        val installed: Boolean get() = versionName != null
    }

    fun detectAll(context: Context): List<AppStatus> = listOf(
        AppStatus(PackageRouter.PKG_INSTAGRAM, "Instagram", shortVersion(context, PackageRouter.PKG_INSTAGRAM, 3)),
        AppStatus(PackageRouter.PKG_WHATSAPP, "WhatsApp", shortVersion(context, PackageRouter.PKG_WHATSAPP, 4)),
        AppStatus(PackageRouter.PKG_WHATSAPP_BUSINESS, "WhatsApp Business", shortVersion(context, PackageRouter.PKG_WHATSAPP_BUSINESS, 4)),
        AppStatus(PackageRouter.PKG_X, "X", shortVersion(context, PackageRouter.PKG_X, 3)),
    )

    fun shortVersion(context: Context, pkg: String, parts: Int = 4): String? = try {
        context.packageManager.getPackageInfo(pkg, 0).versionName
            ?.split('.')
            ?.take(parts)
            ?.joinToString(".")
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: Throwable) {
        null
    }

    fun instagramBaseBottomOffsetDp(context: Context): Float {
        val major = runCatching {
            context.packageManager.getPackageInfo(PackageRouter.PKG_INSTAGRAM, 0)
                .versionName?.substringBefore('.')?.toIntOrNull()
        }.getOrNull() ?: return 0f
        return if (major >= IG_FLOATING_BAR_SINCE) IG_FLOATING_BAR_OFFSET_DP else 0f
    }

    fun launchApp(context: Context, pkg: String): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun restartInstagram(context: Context) {
        forceStopPackages(
            context = context,
            packages = listOf(PackageRouter.PKG_INSTAGRAM),
            label = "Instagram",
        )
    }

    fun restartWhatsApp(context: Context) {
        val installed = listOf(PackageRouter.PKG_WHATSAPP, PackageRouter.PKG_WHATSAPP_BUSINESS)
            .filter { shortVersion(context, it) != null }
            .ifEmpty { listOf(PackageRouter.PKG_WHATSAPP, PackageRouter.PKG_WHATSAPP_BUSINESS) }
        val label = when {
            installed.size == 2 -> "WhatsApp & WhatsApp Business"
            installed.firstOrNull() == PackageRouter.PKG_WHATSAPP_BUSINESS -> "WhatsApp Business"
            else -> "WhatsApp"
        }
        forceStopPackages(context, installed, label)
    }

    fun restartX(context: Context) {
        forceStopPackages(
            context = context,
            packages = listOf(PackageRouter.PKG_X),
            label = "X",
        )
    }

    private fun forceStopPackages(context: Context, packages: List<String>, label: String) {
        thread(name = "glasssuite-force-stop") {
            val cmd = packages.joinToString("; ") { "am force-stop $it" }
            val ok = runCatching {
                Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)).waitFor() == 0
            }.getOrDefault(false)
            Handler(context.mainLooper).post {
                Toast.makeText(
                    context,
                    if (ok) "$label restarted. Open it to apply changes."
                    else "Could not stop $label (check root access).",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
}
