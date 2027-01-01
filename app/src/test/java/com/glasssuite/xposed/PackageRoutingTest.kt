package com.glasssuite.xposed

import com.glasssuite.xposed.core.PackageRouter
import com.glasssuite.xposed.core.PackageRouter.FeatureToggles
import com.glasssuite.xposed.core.PackageRouter.HookTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageRoutingTest {

    @Test
    fun instagramToggleIndependentlyGatesInstaGlassHook() {
        val enabled = PackageRouter.resolveTargets(
            packageName = PackageRouter.PKG_INSTAGRAM,
            processName = PackageRouter.PKG_INSTAGRAM,
            isFirstPackage = true,
            toggles = FeatureToggles(liquidInsta = true, liquidWa = false, waSysEmoji = false),
        )
        assertEquals(setOf(HookTarget.INSTA_GLASS), enabled)

        val disabled = PackageRouter.resolveTargets(
            packageName = PackageRouter.PKG_INSTAGRAM,
            processName = PackageRouter.PKG_INSTAGRAM,
            isFirstPackage = true,
            toggles = FeatureToggles(liquidInsta = false, liquidWa = true, waSysEmoji = true, liquidX = true),
        )
        assertTrue(disabled.isEmpty())
    }

    @Test
    fun xToggleIndependentlyGatesXGlassHook() {
        val enabled = PackageRouter.resolveTargets(
            packageName = PackageRouter.PKG_X,
            processName = PackageRouter.PKG_X,
            isFirstPackage = true,
            toggles = FeatureToggles(liquidInsta = false, liquidWa = false, waSysEmoji = false, liquidX = true),
        )
        assertEquals(setOf(HookTarget.X_GLASS), enabled)

        val disabled = PackageRouter.resolveTargets(
            packageName = PackageRouter.PKG_X,
            processName = PackageRouter.PKG_X,
            isFirstPackage = true,
            toggles = FeatureToggles(liquidInsta = true, liquidWa = true, waSysEmoji = true, liquidX = false),
        )
        assertTrue(disabled.isEmpty())
    }

    @Test
    fun whatsAppAndW4bTogglesWorkIndependentlyAndTogether() {
        for (pkg in listOf(PackageRouter.PKG_WHATSAPP, PackageRouter.PKG_WHATSAPP_BUSINESS)) {
            // Only Liquid Glass enabled
            assertEquals(
                setOf(HookTarget.WA_GLASS),
                PackageRouter.resolveTargets(
                    packageName = pkg,
                    processName = pkg,
                    isFirstPackage = true,
                    toggles = FeatureToggles(liquidInsta = false, liquidWa = true, waSysEmoji = false),
                ),
            )

            // Only Native System Emojis enabled
            assertEquals(
                setOf(HookTarget.WA_EMOJI),
                PackageRouter.resolveTargets(
                    packageName = pkg,
                    processName = pkg,
                    isFirstPackage = true,
                    toggles = FeatureToggles(liquidInsta = false, liquidWa = false, waSysEmoji = true),
                ),
            )

            // Both WhatsApp features enabled together
            assertEquals(
                setOf(HookTarget.WA_GLASS, HookTarget.WA_EMOJI),
                PackageRouter.resolveTargets(
                    packageName = pkg,
                    processName = pkg,
                    isFirstPackage = true,
                    toggles = FeatureToggles(liquidInsta = false, liquidWa = true, waSysEmoji = true),
                ),
            )

            // Both WhatsApp features disabled (even while Instagram is enabled)
            assertTrue(
                PackageRouter.resolveTargets(
                    packageName = pkg,
                    processName = pkg,
                    isFirstPackage = true,
                    toggles = FeatureToggles(liquidInsta = true, liquidWa = false, waSysEmoji = false),
                ).isEmpty(),
            )
        }
    }

    @Test
    fun skipsBackgroundProcessesSecondaryPackagesAndUnknownApps() {
        val allOn = FeatureToggles(liquidInsta = true, liquidWa = true, waSysEmoji = true)

        // Background helper processes (:mqtt, :push)
        assertTrue(
            PackageRouter.resolveTargets(
                packageName = PackageRouter.PKG_INSTAGRAM,
                processName = "${PackageRouter.PKG_INSTAGRAM}:mqtt",
                isFirstPackage = true,
                toggles = allOn,
            ).isEmpty(),
        )
        assertTrue(
            PackageRouter.resolveTargets(
                packageName = PackageRouter.PKG_WHATSAPP,
                processName = "${PackageRouter.PKG_WHATSAPP}:push",
                isFirstPackage = true,
                toggles = allOn,
            ).isEmpty(),
        )

        // Non-primary package load
        assertTrue(
            PackageRouter.resolveTargets(
                packageName = PackageRouter.PKG_WHATSAPP_BUSINESS,
                processName = PackageRouter.PKG_WHATSAPP_BUSINESS,
                isFirstPackage = false,
                toggles = allOn,
            ).isEmpty(),
        )

        // Unrelated package
        assertTrue(
            PackageRouter.resolveTargets(
                packageName = "com.android.settings",
                processName = "com.android.settings",
                isFirstPackage = true,
                toggles = allOn,
            ).isEmpty(),
        )
    }

    @Test
    fun dispatchIsolatesInstallerExceptionsBetweenIndependentHooks() {
        var waGlassRan = false
        var waEmojiRan = false
        val failures = mutableListOf<HookTarget>()

        val activated = PackageRouter.dispatch(
            packageName = PackageRouter.PKG_WHATSAPP,
            processName = PackageRouter.PKG_WHATSAPP,
            isFirstPackage = true,
            toggles = FeatureToggles(liquidInsta = false, liquidWa = true, waSysEmoji = true),
            onInstaGlass = { throw AssertionError("InstaGlass must not run in WhatsApp") },
            onWaGlass = {
                waGlassRan = true
                throw IllegalStateException("simulated glass init error")
            },
            onWaEmoji = {
                waEmojiRan = true
            },
            onFailure = { target, _ -> failures += target },
        )

        assertTrue(waGlassRan)
        assertTrue(waEmojiRan)
        assertEquals(listOf(HookTarget.WA_GLASS), failures)
        assertEquals(setOf(HookTarget.WA_EMOJI), activated)
    }
}
