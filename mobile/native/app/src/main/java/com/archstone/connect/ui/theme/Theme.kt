package com.archstone.connect.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.ThemeChoice

private fun scheme(c: CrmColors, dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c.brand, onPrimary = c.onBrand, primaryContainer = c.brandSoft, onPrimaryContainer = c.brandInk,
        secondary = c.accent, onSecondary = if (dark) c.bg else c.surface, secondaryContainer = c.brandSoft, onSecondaryContainer = c.brandInk,
        tertiary = c.ok, onTertiary = if (dark) c.bg else c.surface, tertiaryContainer = c.okSoft, onTertiaryContainer = c.okInk,
        error = c.danger, onError = if (dark) c.bg else c.surface, errorContainer = c.dangerSoft, onErrorContainer = c.dangerInk,
        background = c.bg, onBackground = c.ink, surface = c.surface, onSurface = c.ink,
        surfaceVariant = c.surface2, onSurfaceVariant = c.muted, outline = c.line, outlineVariant = c.line,
        surfaceContainerLowest = c.surface, surfaceContainerLow = c.surface, surfaceContainer = c.surface,
        surfaceContainerHigh = c.surface2, surfaceContainerHighest = c.surface2,
        inverseSurface = c.navFrom, inverseOnSurface = c.navInk, inversePrimary = c.navAccent,
        scrim = base.scrim,
    )
}

val CrmShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun isDark(choice: ThemeChoice): Boolean = when (choice) {
    ThemeChoice.System -> isSystemInDarkTheme()
    ThemeChoice.Light -> false
    ThemeChoice.Dark -> true
}

@Composable
fun ArchstoneTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) DarkCrm else LightCrm
    CompositionLocalProvider(LocalCrmColors provides colors) {
        MaterialTheme(colorScheme = scheme(colors, dark), typography = CrmTypography, shapes = CrmShapes, content = content)
    }
}

object Crm {
    val colors: CrmColors
        @Composable @ReadOnlyComposable get() = LocalCrmColors.current
}
