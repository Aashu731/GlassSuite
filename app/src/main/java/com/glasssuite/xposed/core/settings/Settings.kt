package com.glasssuite.xposed.core.settings

import android.content.SharedPreferences
import com.glasssuite.xposed.core.PackageRouter
import kotlin.reflect.KMutableProperty0

/**
 * Per-app tuning profile so adjusting size, blur, tint, lens, or pill in Glass Studio
 * for **Instagram** vs **WhatsApp** saves and applies independently to each app.
 */
internal enum class AppProfile(val keyPrefix: String, val displayName: String) {
    INSTAGRAM("", "Instagram"),
    WHATSAPP("wa_", "WhatsApp"),
    X("x_", "X");

    fun scopedKey(baseKey: String): String =
        if (keyPrefix.isEmpty()) baseKey else "$keyPrefix$baseKey"

    companion object {
        fun forPackage(packageName: String): AppProfile = when (packageName) {
            in PackageRouter.WHATSAPP_PACKAGES -> WHATSAPP
            PackageRouter.PKG_X -> X
            else -> INSTAGRAM
        }
    }
}

/**
 * Unified settings catalog shared by the companion app and the `libxposed` API 102
 * remote preferences reader in hooked processes.
 */
internal object Settings {

    const val PREFS_NAME = "settings"

    const val KEY_LIQUID_INSTA = PackageRouter.KEY_LIQUID_INSTA
    const val KEY_LIQUID_WA = PackageRouter.KEY_LIQUID_WA
    const val KEY_WA_SYS_EMOJI = PackageRouter.KEY_WA_SYS_EMOJI
    const val KEY_LIQUID_X = PackageRouter.KEY_LIQUID_X

    fun readToggles(prefs: SharedPreferences?): PackageRouter.FeatureToggles {
        if (prefs == null) return PackageRouter.FeatureToggles()
        return PackageRouter.FeatureToggles(
            liquidInsta = runCatching { prefs.getBoolean(KEY_LIQUID_INSTA, true) }.getOrDefault(true),
            liquidWa = runCatching { prefs.getBoolean(KEY_LIQUID_WA, true) }.getOrDefault(true),
            waSysEmoji = runCatching { prefs.getBoolean(KEY_WA_SYS_EMOJI, true) }.getOrDefault(true),
            liquidX = runCatching { prefs.getBoolean(KEY_LIQUID_X, true) }.getOrDefault(true),
        )
    }

    enum class Section(val title: String, val subtitle: String) {
        CAPSULE("Capsule & Lens", "Size, blur, tint, refraction lens and rim"),
        PILL("Selection Pill", "Spring pill fill, concentric insets and motion"),
        TOUCH("Touch & Drag", "Press scale, finger glow and rubber-band stretch"),
        SCROLL("Scroll Behaviour", "Dynamic shrink-on-scroll and trigger threshold"),
        FEATURES("Behaviour & Reels", "Floating bar, RenderThread, pill drag and Reels lift"),
        TABLET("Tablet Side Rail", "Vertical glass capsule on wide tablet windows"),
    }

    sealed class Setting(
        val key: String,
        val title: String,
        val section: Section,
        val summary: String?,
        val needsRestart: Boolean,
    )

    class Bool(
        key: String,
        title: String,
        section: Section,
        summary: String? = null,
        needsRestart: Boolean = false,
        val field: KMutableProperty0<Boolean>,
    ) : Setting(key, title, section, summary, needsRestart) {
        val default = field.get()
    }

    class Number(
        key: String,
        title: String,
        section: Section,
        summary: String? = null,
        needsRestart: Boolean = false,
        val field: KMutableProperty0<Float>,
        val min: Float,
        val max: Float,
        val unit: String = "",
    ) : Setting(key, title, section, summary, needsRestart) {
        val default = field.get()
    }

    private val P = GlassParams

    val all: List<Setting> = listOf(
        // ---- Capsule & Lens ----
        Number("capsule_height", "Capsule height", Section.CAPSULE,
            field = P::CAPSULE_HEIGHT_DP, min = 40f, max = 72f, unit = "dp"),
        Number("capsule_margin", "Side margin", Section.CAPSULE,
            field = P::CAPSULE_MARGIN_H_DP, min = 0f, max = 48f, unit = "dp"),
        Number("capsule_margin_bottom", "Bottom margin", Section.CAPSULE,
            "Extra vertical offset above the navigation area.",
            field = P::CAPSULE_MARGIN_BOTTOM_DP, min = -TargetApps.IG_FLOATING_BAR_OFFSET_DP, max = 48f, unit = "dp"),
        Number("capsule_blur", "Backdrop blur", Section.CAPSULE,
            "Applies to both photos and videos behind the dock.",
            field = P::CAPSULE_BLUR_DP, min = 0f, max = 24f, unit = "dp"),
        Number("capsule_saturation", "Color saturation", Section.CAPSULE,
            field = P::CAPSULE_SATURATION, min = 0f, max = 2.5f, unit = "×"),
        Number("capsule_lens_height", "Lens refraction width", Section.CAPSULE,
            "Width of the light-bending edge band.", field = P::CAPSULE_LENS_HEIGHT_DP, min = 0f, max = 48f, unit = "dp"),
        Number("capsule_lens_amount", "Lens refraction strength", Section.CAPSULE,
            field = P::CAPSULE_LENS_AMOUNT_DP, min = 0f, max = 48f, unit = "dp"),
        Bool("chromatic_aberration", "Chromatic aberration", Section.CAPSULE,
            "Subtle prism dispersion along the curved glass corners.", field = P::CHROMATIC_ABERRATION),
        Number("capsule_tint", "Tint (dark theme)", Section.CAPSULE,
            field = P::CAPSULE_TINT_ALPHA, min = 0f, max = 1f, unit = "%"),
        Number("capsule_tint_light", "Tint (light theme)", Section.CAPSULE,
            field = P::CAPSULE_TINT_ALPHA_LIGHT, min = 0f, max = 1f, unit = "%"),
        Number("capsule_edge", "Outer hairline", Section.CAPSULE,
            field = P::CAPSULE_EDGE_ALPHA, min = 0f, max = 0.5f, unit = "%"),
        Number("rim_alpha", "Specular rim highlight", Section.CAPSULE,
            field = P::RIM_ALPHA, min = 0f, max = 1f, unit = "%"),
        Number("video_blur", "Video blur multiplier", Section.CAPSULE,
            "8 dp = 1:1 with Backdrop blur; 0 dp = always clear over videos.",
            field = P::VIDEO_BLUR_RADIUS_DP, min = 0f, max = 24f, unit = "dp"),

        // ---- Selection Pill ----
        Number("pill_tint", "Fill opacity (dark theme)", Section.PILL,
            field = P::TINT_ALPHA, min = 0f, max = 0.5f, unit = "%"),
        Number("pill_tint_light", "Fill opacity (light theme)", Section.PILL,
            field = P::TINT_ALPHA_LIGHT, min = 0f, max = 0.5f, unit = "%"),
        Number("pill_inset_h", "Horizontal inset", Section.PILL,
            field = P::PILL_INSET_H_DP, min = 0f, max = 16f, unit = "dp"),
        Number("pill_inset_v", "Vertical inset", Section.PILL,
            field = P::PILL_INSET_V_DP, min = 0f, max = 16f, unit = "dp"),
        Number("pill_lift", "Travel expansion", Section.PILL,
            field = P::PILL_LIFT_DP, min = 0f, max = 16f, unit = "dp"),
        Number("pill_squash", "Velocity squash", Section.PILL,
            "Flattens the pill slightly during fast transitions.",
            field = P::PILL_SQUASH, min = 0f, max = 1f, unit = "%"),

        // ---- Touch & Drag ----
        Number("press_scale", "Grow on press", Section.TOUCH,
            field = P::PRESS_SCALE, min = 0f, max = 0.08f, unit = "%"),
        Number("press_glow", "Finger glow intensity", Section.TOUCH,
            field = P::PRESS_GLOW_ALPHA, min = 0f, max = 1f, unit = "%"),
        Number("press_glow_radius", "Finger glow radius", Section.TOUCH,
            field = P::PRESS_GLOW_RADIUS_DP, min = 16f, max = 160f, unit = "dp"),
        Number("press_stretch", "Horizontal rubber-band stretch", Section.TOUCH,
            field = P::PRESS_STRETCH, min = 0f, max = 0.05f, unit = "%"),
        Number("press_stretch_across", "Vertical stretch", Section.TOUCH,
            field = P::PRESS_STRETCH_ACROSS, min = 0f, max = 0.02f, unit = "%"),
        Number("press_shift_across", "Vertical finger follow", Section.TOUCH,
            field = P::PRESS_MAX_SHIFT_ACROSS_DP, min = 0f, max = 5f, unit = "dp"),

        // ---- Scroll Behaviour ----
        Bool("compact_on_scroll", "Shrink on scroll", Section.SCROLL,
            "Compacts the glass capsule when scrolling down and expands when scrolling up.",
            needsRestart = true, field = P::COMPACT_ON_SCROLL),
        Number("compact_scale", "Compacted scale", Section.SCROLL,
            field = P::COMPACT_SCALE, min = 0.6f, max = 1f, unit = "%"),
        Number("compact_trigger", "Scroll distance to shrink", Section.SCROLL,
            field = P::COMPACT_TRIGGER_DP, min = 4f, max = 96f, unit = "dp"),

        // ---- Behaviour & Reels ----
        Bool("floating_bar", "Floating glass capsule", Section.FEATURES,
            "Content scrolls underneath the translucent glass capsule.", needsRestart = true, field = P::FLOATING_BAR),
        Bool("pill_drag", "Draggable selection pill", Section.FEATURES,
            "Slide your finger across the bar to scrub between tabs.", needsRestart = true, field = P::PILL_DRAG),
        Bool("render_thread", "Animate on RenderThread", Section.FEATURES,
            "Keeps spring animations fluid at full refresh rate even while host apps load tabs.",
            needsRestart = true, field = P::RENDER_THREAD),
        Bool("reels_lift_ui", "Instagram Reels: lift overlay UI", Section.FEATURES,
            "Raises Reels captions and action buttons cleanly above the glass capsule.",
            field = P::REELS_LIFT_UI),
        Bool("reels_fill_video", "Instagram Reels: full-bleed video", Section.FEATURES,
            field = P::REELS_FILL_VIDEO),

        // ---- Tablet Side Rail ----
        Bool("rail_glass", "Glass side rail on tablets", Section.TABLET,
            "Applies vertical liquid glass to wide-screen navigation rails.", needsRestart = true, field = P::RAIL_GLASS),
        Number("rail_margin", "Rail horizontal margin", Section.TABLET,
            field = P::RAIL_CAPSULE_MARGIN_H_DP, min = 0f, max = 24f, unit = "dp"),
        Number("rail_pill_inset", "Rail pill inset", Section.TABLET,
            field = P::RAIL_PILL_INSET_H_DP, min = 0f, max = 24f, unit = "dp"),
    )

    @Volatile
    var version = 0
        private set

    fun touch() {
        version++
    }

    fun resetFields() {
        for (s in all) {
            when (s) {
                is Bool -> s.field.set(s.default)
                is Number -> s.field.set(s.default)
            }
        }
        version++
    }

    fun readBool(prefs: SharedPreferences, profile: AppProfile, setting: Bool): Boolean {
        val scoped = profile.scopedKey(setting.key)
        return when {
            prefs.contains(scoped) -> prefs.getBoolean(scoped, setting.default)
            else -> prefs.getBoolean(setting.key, setting.default)
        }
    }

    fun readFloat(prefs: SharedPreferences, profile: AppProfile, setting: Number): Float {
        val scoped = profile.scopedKey(setting.key)
        return when {
            prefs.contains(scoped) -> prefs.getFloat(scoped, setting.default)
            else -> prefs.getFloat(setting.key, setting.default)
        }
    }

    fun apply(prefs: SharedPreferences, profile: AppProfile = AppProfile.INSTAGRAM) {
        for (s in all) {
            runCatching {
                when (s) {
                    is Bool -> s.field.set(readBool(prefs, profile, s))
                    is Number -> s.field.set(readFloat(prefs, profile, s))
                }
            }
        }
        version++
    }
}
