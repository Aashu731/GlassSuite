package com.glasssuite.xposed.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.dynamiccolor.DynamicColor
import com.materialkolor.dynamiccolor.MaterialDynamicColors
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.DynamicScheme
import com.materialkolor.scheme.SchemeContent
import com.materialkolor.scheme.SchemeExpressive
import com.materialkolor.scheme.SchemeFidelity
import com.materialkolor.scheme.SchemeFruitSalad
import com.materialkolor.scheme.SchemeMonochrome
import com.materialkolor.scheme.SchemeNeutral
import com.materialkolor.scheme.SchemeRainbow
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.scheme.SchemeVibrant

internal val LocalDarkTheme = staticCompositionLocalOf { true }

@Composable
internal fun GlassSuiteTheme(appearance: Appearance, content: @Composable () -> Unit) {
    val dark = when (appearance.colorMode) {
        ColorMode.SYSTEM -> isSystemInDarkTheme()
        ColorMode.LIGHT -> false
        ColorMode.DARK, ColorMode.AMOLED -> true
    }
    val amoled = appearance.colorMode == ColorMode.AMOLED
    CompositionLocalProvider(LocalDarkTheme provides dark) {
        MaterialExpressiveTheme(
            colorScheme = buildMaterialScheme(appearance, dark, amoled),
            motionScheme = MotionScheme.expressive(),
            typography = BalancedTypography,
            content = content,
        )
    }
}

@Composable
private fun buildMaterialScheme(appearance: Appearance, dark: Boolean, amoled: Boolean): ColorScheme {
    val context = LocalContext.current
    val base = when {
        appearance.keyColor == 0 && appearance.monet ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        else -> remember(appearance, dark) {
            runCatching {
                schemeFromSeed(
                    seed = if (appearance.keyColor != 0) appearance.keyColor else Appearance.DEFAULT_KEY_COLOR,
                    style = appearance.palette,
                    dark = dark,
                    spec2025 = appearance.spec2025,
                )
            }.getOrElse {
                if (dark) darkColorScheme() else lightColorScheme()
            }
        }
    }
    return if (!amoled) base else base.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0A0A0A),
        surfaceContainer = Color(0xFF121212),
        surfaceContainerHigh = Color(0xFF191919),
        surfaceContainerHighest = Color(0xFF222222),
    )
}

private val BalancedTypography = Typography().run {
    fun TextStyle.scaled(f: Float) = copy(fontSize = fontSize * f, lineHeight = lineHeight * f)
    Typography(
        displayLarge = displayLarge.scaled(0.78f),
        displayMedium = displayMedium.scaled(0.78f),
        displaySmall = displaySmall.scaled(0.80f),
        headlineLarge = headlineLarge.scaled(0.84f),
        headlineMedium = headlineMedium.scaled(0.86f),
        headlineSmall = headlineSmall.scaled(0.88f),
        titleLarge = titleLarge.scaled(0.90f),
        titleMedium = titleMedium.scaled(0.94f),
        titleSmall = titleSmall.scaled(0.95f),
        bodyLarge = bodyLarge.scaled(0.94f),
        bodyMedium = bodyMedium.scaled(0.95f),
        bodySmall = bodySmall,
        labelLarge = labelLarge.scaled(0.95f),
        labelMedium = labelMedium,
        labelSmall = labelSmall,
    )
}

private fun schemeFromSeed(seed: Int, style: PaletteStyle, dark: Boolean, spec2025: Boolean): ColorScheme {
    val hct = Hct.fromInt(seed)
    val spec = if (spec2025) ColorSpec.SpecVersion.SPEC_2025 else ColorSpec.SpecVersion.SPEC_2021
    val s: DynamicScheme = when (style) {
        PaletteStyle.TonalSpot -> SchemeTonalSpot(hct, dark, 0.0, spec)
        PaletteStyle.Neutral -> SchemeNeutral(hct, dark, 0.0, spec)
        PaletteStyle.Vibrant -> SchemeVibrant(hct, dark, 0.0, spec)
        PaletteStyle.Expressive -> SchemeExpressive(hct, dark, 0.0, spec)
        PaletteStyle.Rainbow -> SchemeRainbow(hct, dark, 0.0)
        PaletteStyle.FruitSalad -> SchemeFruitSalad(hct, dark, 0.0)
        PaletteStyle.Monochrome -> SchemeMonochrome(hct, dark, 0.0)
        PaletteStyle.Fidelity -> SchemeFidelity(hct, dark, 0.0)
        PaletteStyle.Content -> SchemeContent(hct, dark, 0.0)
    }
    val m = MaterialDynamicColors()
    fun c(d: DynamicColor) = Color(d.getArgb(s))
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(m.primary()), onPrimary = c(m.onPrimary()),
        primaryContainer = c(m.primaryContainer()), onPrimaryContainer = c(m.onPrimaryContainer()),
        inversePrimary = c(m.inversePrimary()),
        secondary = c(m.secondary()), onSecondary = c(m.onSecondary()),
        secondaryContainer = c(m.secondaryContainer()), onSecondaryContainer = c(m.onSecondaryContainer()),
        tertiary = c(m.tertiary()), onTertiary = c(m.onTertiary()),
        tertiaryContainer = c(m.tertiaryContainer()), onTertiaryContainer = c(m.onTertiaryContainer()),
        background = c(m.background()), onBackground = c(m.onBackground()),
        surface = c(m.surface()), onSurface = c(m.onSurface()),
        surfaceVariant = c(m.surfaceVariant()), onSurfaceVariant = c(m.onSurfaceVariant()),
        surfaceTint = c(m.surfaceTint()),
        inverseSurface = c(m.inverseSurface()), inverseOnSurface = c(m.inverseOnSurface()),
        error = c(m.error()), onError = c(m.onError()),
        errorContainer = c(m.errorContainer()), onErrorContainer = c(m.onErrorContainer()),
        outline = c(m.outline()), outlineVariant = c(m.outlineVariant()),
        scrim = c(m.scrim()),
        surfaceBright = c(m.surfaceBright()), surfaceDim = c(m.surfaceDim()),
        surfaceContainerLowest = c(m.surfaceContainerLowest()),
        surfaceContainerLow = c(m.surfaceContainerLow()),
        surfaceContainer = c(m.surfaceContainer()),
        surfaceContainerHigh = c(m.surfaceContainerHigh()),
        surfaceContainerHighest = c(m.surfaceContainerHighest()),
    )
}
