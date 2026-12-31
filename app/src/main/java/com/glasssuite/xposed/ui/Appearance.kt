package com.glasssuite.xposed.ui

import android.content.SharedPreferences

internal enum class ColorMode(val title: String) {
    SYSTEM("Follow system"),
    LIGHT("Light"),
    DARK("Dark"),
    AMOLED("AMOLED black"),
}

internal enum class PaletteStyle(val title: String) {
    TonalSpot("Tonal spot"),
    Neutral("Neutral"),
    Vibrant("Vibrant"),
    Expressive("Expressive"),
    Rainbow("Rainbow"),
    FruitSalad("Fruit salad"),
    Monochrome("Monochrome"),
    Fidelity("Fidelity"),
    Content("Content"),
}

internal data class Appearance(
    val colorMode: ColorMode = ColorMode.SYSTEM,
    val monet: Boolean = true,
    val keyColor: Int = 0,
    val palette: PaletteStyle = PaletteStyle.TonalSpot,
    val spec2025: Boolean = false,
) {
    fun save(prefs: SharedPreferences) {
        prefs.edit()
            .putString(K_MODE, colorMode.name)
            .putBoolean(K_MONET, monet)
            .putInt(K_KEY, keyColor)
            .putString(K_PALETTE, palette.name)
            .putBoolean(K_SPEC, spec2025)
            .apply()
    }

    companion object {
        private const val K_MODE = "ui_color_mode"
        private const val K_MONET = "ui_monet"
        private const val K_KEY = "ui_key_color"
        private const val K_PALETTE = "ui_palette"
        private const val K_SPEC = "ui_spec_2025"

        /** Teal-blue glass accent when dynamic Monet colors are off and no seed is chosen. */
        const val DEFAULT_KEY_COLOR = 0xFF00897B.toInt()

        val SWATCHES = listOf(
            0xFF00897B, 0xFF25D366, 0xFFE1306C, 0xFF1E88E5,
            0xFF3949AB, 0xFF8E24AA, 0xFFF4511E, 0xFFFDD835,
            0xFF43A047, 0xFF00ACC1, 0xFF6D4C41, 0xFF546E7A,
        ).map { it.toInt() }

        fun load(prefs: SharedPreferences): Appearance {
            fun <T : Enum<T>> readEnum(key: String, values: Array<T>, default: T): T =
                values.firstOrNull { it.name == prefs.getString(key, null) } ?: default
            return Appearance(
                colorMode = readEnum(K_MODE, ColorMode.entries.toTypedArray(), ColorMode.SYSTEM),
                monet = prefs.getBoolean(K_MONET, true),
                keyColor = prefs.getInt(K_KEY, 0),
                palette = readEnum(K_PALETTE, PaletteStyle.entries.toTypedArray(), PaletteStyle.TonalSpot),
                spec2025 = prefs.getBoolean(K_SPEC, false),
            )
        }
    }
}
