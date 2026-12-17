package com.archstone.connect.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.archstone.connect.R

/*
 * 3.0 look: Plus Jakarta Sans, the Archstone HRMS app's face (OFL, mobile/native/licenses), one variable font bundled
 * so it works offline. The old names stay so every screen picks it up: [AnekLatin] is the body face, [Playfair] the
 * display face (Jakarta ExtraBold, as in HRMS).
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun jw(w: Int) = Font(R.font.jakarta, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

val Jakarta = FontFamily(jw(400), jw(500), jw(600), jw(700), jw(800))
val AnekLatin = Jakarta
val Playfair = FontFamily(jw(800))

private fun s(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, family: FontFamily = AnekLatin, tracking: Double = 0.0) =
    TextStyle(fontFamily = family, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = tracking.sp)

val CrmTypography = Typography(
    displayLarge = s(44, 52, FontWeight.ExtraBold, Playfair),
    displayMedium = s(36, 44, FontWeight.ExtraBold, Playfair),
    displaySmall = s(30, 38, FontWeight.ExtraBold, Playfair),
    headlineLarge = s(28, 36, FontWeight.ExtraBold, Playfair),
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
