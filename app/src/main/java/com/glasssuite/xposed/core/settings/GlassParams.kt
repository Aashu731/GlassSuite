package com.glasssuite.xposed.core.settings

/**
 * Shared tunable parameters used across Instagram Liquid Glass, WhatsApp Liquid Glass,
 * and the companion app's live Glass Studio preview.
 */
internal object GlassParams {

    // --- Core Glass Behaviour ---------------------------------------------------

    @JvmField var FLOATING_BAR = true
    @JvmField var PILL_DRAG = true
    @JvmField var RENDER_THREAD = true
    @JvmField var TAB_SWITCH_DELAY_MS = 250L

    // --- Instagram Reels --------------------------------------------------------

    @JvmField var REELS_LIFT_UI = true
    @JvmField var REELS_FILL_VIDEO = true
    @JvmField var REELS_FILL_MAX_SCALE = 1.48f
    @JvmField var REELS_UI_GAP_DP = 4f

    val LIFT_ABOVE_CAPSULE = listOf("direct_quick_snap_consumption_preview")

    // --- Touch Response ---------------------------------------------------------

    @JvmField var PRESS_SCALE = 0.02f
    @JvmField var PRESS_GLOW_ALPHA = 0.25f
    @JvmField var PRESS_GLOW_RADIUS_DP = 64f
    @JvmField var PRESS_MAX_SHIFT_DP = 5f
    @JvmField var PRESS_MAX_SHIFT_ACROSS_DP = 1f
    @JvmField var PRESS_STRETCH = 0.015f
    @JvmField var PRESS_STRETCH_ACROSS = 0.002f
    @JvmField var PRESS_THINNING = 0.15f

    // --- Shrink on Scroll -------------------------------------------------------

    @JvmField var COMPACT_ON_SCROLL = true
    @JvmField var COMPACT_SCALE = 0.86f
    @JvmField var COMPACT_DROP_DP = 0f
    @JvmField var COMPACT_TRIGGER_DP = 24f
    @JvmField var EXPAND_TRIGGER_DP = 12f

    val NO_COMPACT_TABS = setOf("clips_tab")

    // --- Capsule & AGSL Lens ----------------------------------------------------

    @JvmField var CAPSULE_HEIGHT_DP = 54f
    @JvmField var CAPSULE_MARGIN_H_DP = 21f
    @JvmField var CAPSULE_MARGIN_BOTTOM_DP = 0f
    @JvmField var CAPSULE_PADDING_H_DP = 0f
    @JvmField var CAPSULE_EDGE_ALPHA = 0.12f
    @JvmField var CAPSULE_RESOLUTION_SCALE = 0.33f
    @JvmField var CAPSULE_BLUR_DP = 8f
    @JvmField var CAPSULE_SATURATION = 1.5f
    @JvmField var CAPSULE_LENS_HEIGHT_DP = 18f
    @JvmField var CAPSULE_LENS_AMOUNT_DP = 16f
    @JvmField var CHROMATIC_ABERRATION = true
    @JvmField var CAPSULE_TINT_ALPHA = 0.4f
    @JvmField var CAPSULE_TINT_ALPHA_LIGHT = 0.65f
    @JvmField var VIDEO_BLUR_RADIUS_DP = 8f

    // --- Rim Highlight ----------------------------------------------------------

    @JvmField var RIM_WIDTH_DP = 0.5f
    @JvmField var RIM_ALPHA = 0.5f
    @JvmField var RIM_ANGLE_DEG = 45f
    @JvmField var RIM_FALLOFF = 1f

    // --- Selection Pill ---------------------------------------------------------

    @JvmField var PILL_INSET_H_DP = 4f
    @JvmField var PILL_INSET_V_DP = 4f
    @JvmField var PILL_LIFT_DP = 6f
    @JvmField var PILL_SQUASH = 0.3f
    @JvmField var TINT_ALPHA = 0.16f
    @JvmField var TINT_ALPHA_LIGHT = 0.10f

    // --- Tablet Side Rail -------------------------------------------------------

    @JvmField var RAIL_GLASS = true
    @JvmField var RAIL_CAPSULE_MARGIN_H_DP = 6f
    @JvmField var RAIL_CAPSULE_PADDING_V_DP = 8f
    @JvmField var RAIL_PILL_INSET_H_DP = 10f
}
