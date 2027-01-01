package com.glasssuite.xposed.core

import java.util.EnumSet

/**
 * Pure-JVM package and feature-toggle routing logic for GlassSuite.
 * Kept free of Android runtime state so every combination is unit-testable.
 */
object PackageRouter {

    const val PKG_INSTAGRAM = "com.instagram.android"
    const val PKG_WHATSAPP = "com.whatsapp"
    const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val PKG_X = "com.twitter.android"

    const val KEY_LIQUID_INSTA = "toggle_liquid_insta"
    const val KEY_LIQUID_WA = "toggle_liquid_wa"
    const val KEY_WA_SYS_EMOJI = "toggle_wa_sys_emoji"
    const val KEY_LIQUID_X = "toggle_liquid_x"

    val WHATSAPP_PACKAGES: Set<String> = setOf(PKG_WHATSAPP, PKG_WHATSAPP_BUSINESS)
    val ALL_TARGET_PACKAGES: Set<String> = setOf(
        PKG_INSTAGRAM,
        PKG_WHATSAPP,
        PKG_WHATSAPP_BUSINESS,
        PKG_X,
    )

    data class FeatureToggles(
        val liquidInsta: Boolean = true,
        val liquidWa: Boolean = true,
        val waSysEmoji: Boolean = true,
        val liquidX: Boolean = true,
    )

    enum class HookTarget {
        INSTA_GLASS,
        WA_GLASS,
        WA_EMOJI,
        X_GLASS,
    }

    /**
     * Determines which feature hooks should be loaded for the given package/process.
     * Background helper processes (e.g. `:mqtt`, `:push`) and secondary loaded
     * packages (`isFirstPackage == false`) are always skipped.
     */
    fun resolveTargets(
        packageName: String,
        processName: String,
        isFirstPackage: Boolean,
        toggles: FeatureToggles,
    ): Set<HookTarget> {
        if (!isFirstPackage || processName != packageName) return emptySet()

        val targets = EnumSet.noneOf(HookTarget::class.java)
        when (packageName) {
            PKG_INSTAGRAM -> {
                if (toggles.liquidInsta) targets.add(HookTarget.INSTA_GLASS)
            }
            PKG_WHATSAPP, PKG_WHATSAPP_BUSINESS -> {
                if (toggles.liquidWa) targets.add(HookTarget.WA_GLASS)
                if (toggles.waSysEmoji) targets.add(HookTarget.WA_EMOJI)
            }
            PKG_X -> {
                if (toggles.liquidX) targets.add(HookTarget.X_GLASS)
            }
        }
        return targets
    }

    /**
     * Resolves and dispatches enabled hooks, isolating each installer inside [runCatching]
     * so a fault in one hook never prevents another independent hook from loading.
     */
    fun dispatch(
        packageName: String,
        processName: String,
        isFirstPackage: Boolean,
        toggles: FeatureToggles,
        onInstaGlass: () -> Unit,
        onWaGlass: () -> Unit,
        onWaEmoji: () -> Unit,
        onXGlass: () -> Unit = {},
        onFailure: (HookTarget, Throwable) -> Unit = { _, _ -> },
    ): Set<HookTarget> {
        val targets = resolveTargets(packageName, processName, isFirstPackage, toggles)
        val activated = EnumSet.noneOf(HookTarget::class.java)
        for (target in targets) {
            val result = runCatching {
                when (target) {
                    HookTarget.INSTA_GLASS -> onInstaGlass()
                    HookTarget.WA_GLASS -> onWaGlass()
                    HookTarget.WA_EMOJI -> onWaEmoji()
                    HookTarget.X_GLASS -> onXGlass()
                }
            }
            if (result.isSuccess) {
                activated.add(target)
            } else {
                result.exceptionOrNull()?.let { onFailure(target, it) }
            }
        }
        return activated
    }
}
