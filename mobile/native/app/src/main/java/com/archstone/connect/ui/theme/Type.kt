package com.archstone.connect.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.archstone.connect.R

/** The web's sans (Anek Latin 400-700), bundled so it works offline. */
val AnekLatin = FontFamily(
    Font(R.font.anek_latin_regular, FontWeight.Normal),
    Font(R.font.anek_latin_medium, FontWeight.Medium),
    Font(R.font.anek_latin_semibold, FontWeight.SemiBold),
    Font(R.font.anek_latin_bold, FontWeight.Bold),
)

/** The web's display face, for big headings only. */
val Playfair = FontFamily(Font(R.font.playfair_display, FontWeight.SemiBold))

private fun s(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, family: FontFamily = AnekLatin, tracking: Double = 0.0) =
    TextStyle(fontFamily = family, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = tracking.sp)

val CrmTypography = Typography(
    displayLarge = s(44, 52, FontWeight.SemiBold, Playfair),
    displayMedium = s(36, 44, FontWeight.SemiBold, Playfair),
    displaySmall = s(30, 38, FontWeight.SemiBold, Playfair),
    headlineLarge = s(28, 36, FontWeight.SemiBold, Playfair),
    headlineMedium = s(24, 32, FontWeight.SemiBold),
    headlineSmall = s(21, 28, FontWeight.SemiBold),
    titleLarge = s(20, 26, FontWeight.SemiBold),
    titleMedium = s(17, 24, FontWeight.SemiBold),
    titleSmall = s(15, 21, FontWeight.SemiBold),
    bodyLarge = s(16, 24),
    bodyMedium = s(15, 22),
    bodySmall = s(13, 18),
    labelLarge = s(15, 20, FontWeight.SemiBold),
    labelMedium = s(13, 18, FontWeight.Medium),
    labelSmall = s(12, 16, FontWeight.Medium, tracking = 0.2),
)
