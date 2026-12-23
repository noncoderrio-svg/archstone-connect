package com.archstone.connect.ui.design

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.archstone.connect.ui.theme.AnekLatin
import com.archstone.connect.ui.theme.Playfair

/**
 * Text styles named after what they are for, matching the web's phone sizes (ui.tsx). The Material type scale in
 * ui/theme/Type.kt stays for Material components; screens prefer these names. Anek Latin everywhere; Playfair
 * Display only for big display headings (sign-in, receipts), as on the web.
 */
object CrmText {
    private val tabular = "tnum"

    /** Big serif heading (web font-display text-2xl). */
    val display = TextStyle(fontFamily = Playfair, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp)

    /** Greeting on the home banner (web banner h1, phone). */
    val hero = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 34.sp, letterSpacing = (-0.6).sp)

    /** Page title (web .page-title, 22px bold on phones, tight tracking). */
    val pageTitle = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.44).sp)

    /** Title in a top bar. */
    val barTitle = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp)

    /** Card title (web CardHeader h2, 15px semibold). */
    val cardTitle = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp)

    /** A list row's main line. */
    val rowTitle = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 21.sp)

    /** Body copy (web body 15px / 1.5). */
    val body = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)

    /** Secondary line under a title (web text-[13px] text-muted). */
    val hint = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)

    /** Field label (web text-[13px] font-medium). */
    val label = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp)

    /** Section heading between groups (web SectionHeader: 13px semibold, uppercase, wide tracking, muted). */
    val overline = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.65.sp)

    /** Chip and badge text (web .chip 13px medium, Badge 12px medium). */
    val chip = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp)
    val badge = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 15.sp)

    /** Button text (web text-sm font-medium; a little bigger on phones). */
    val button = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)

    /** Big numbers: the heroes of a tile or card. Tabular, so they never jump while counting. */
    val statValue = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.6).sp, fontFeatureSettings = tabular)
    val heroValue = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.ExtraBold, fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-0.8).sp, fontFeatureSettings = tabular)

    /** Small count numbers in pills and tabs (web .num 11px semibold). */
    val count = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 14.sp, fontFeatureSettings = tabular)

    /** Tiny print: timestamps, axis labels. */
    val caption = TextStyle(fontFamily = AnekLatin, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = tabular)
}
