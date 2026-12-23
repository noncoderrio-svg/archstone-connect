package com.archstone.connect.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Colour tokens, light and dark (names follow web/src/styles.css).

@Immutable
data class CrmColors(
    val bg: Color, val surface: Color, val surface2: Color, val ink: Color, val body: Color, val muted: Color, val line: Color,
    val brand: Color, val brandStrong: Color, val brandSoft: Color, val brandInk: Color, val brand2: Color,
    val accent: Color, val accentSoft: Color, val accentInk: Color,
    val ok: Color, val okSoft: Color, val okInk: Color,
    val warn: Color, val warnSoft: Color, val warnInk: Color,
    val danger: Color, val dangerSoft: Color, val dangerInk: Color,
    /** wa is a fill colour only; waInk is for WhatsApp text and icons on waSoft. */
    val wa: Color, val waSoft: Color, val waInk: Color,
    val violet: Color, val violetSoft: Color, val violetInk: Color,
    val gold: Color, val goldSoft: Color, val goldInk: Color,
    val navFrom: Color, val navTo: Color, val navInk: Color, val navMuted: Color, val navAccent: Color,
    val onBrand: Color,
    /** The greeting banner and hero stat (web --banner-from / --banner-to). */
    val bannerFrom: Color, val bannerTo: Color,
    /** Solid red for destructive buttons (web --danger-solid). */
    val dangerSolid: Color,
) {
    /** Chart series colours, in the web's order (--chart-1..4). */
    val chart: List<Color> get() = listOf(brand, ok, accent, violet)
}

// 3.0 look: the Archstone HRMS palette (orbit-hr native Kit.kt) — charcoal ground, deep orange brand, coral accent.
// Brand fills carry white text in both modes (4.5:1+); bright coral (brand2) is for icons, dots and the fire tag.

val LightCrm = CrmColors(
    bg = Color(0xFFF3F2EE), surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF7F6F3), ink = Color(0xFF14181F),
    body = Color(0xFF3B4049), muted = Color(0xFF5F6673), line = Color(0xFFE6E3DD),
    brand = Color(0xFFB4561F), brandStrong = Color(0xFF8A3F14), brandSoft = Color(0xFFFBE6D9), brandInk = Color(0xFF8A3F14), brand2 = Color(0xFFF26B4E),
    accent = Color(0xFF2F6B8A), accentSoft = Color(0xFFE3EFF5), accentInk = Color(0xFF1F4F68),
    ok = Color(0xFF0F9D76), okSoft = Color(0xFFE1F5EE), okInk = Color(0xFF0B6B51),
    warn = Color(0xFFB7791F), warnSoft = Color(0xFFFDF3DC), warnInk = Color(0xFF7A4D0B),
    danger = Color(0xFFDC2626), dangerSoft = Color(0xFFFDEAEA), dangerInk = Color(0xFF991B1B),
    wa = Color(0xFF0E8043), waSoft = Color(0xFFDCF3E5), waInk = Color(0xFF0B6B3A),
    violet = Color(0xFF7C5CD6), violetSoft = Color(0xFFEFEAFD), violetInk = Color(0xFF5236A8),
    gold = Color(0xFFD4931F), goldSoft = Color(0xFFFDF1DC), goldInk = Color(0xFF87560C),
    navFrom = Color(0xFF16181D), navTo = Color(0xFF1B1E24), navInk = Color(0xFFECEEF1), navMuted = Color(0xFFA3A9B4), navAccent = Color(0xFFF26B4E),
    onBrand = Color(0xFFFFFFFF),
    bannerFrom = Color(0xFFC4511B), bannerTo = Color(0xFFB63D2E),
    dangerSolid = Color(0xFFDC2626),
)

val DarkCrm = CrmColors(
    bg = Color(0xFF0E1013), surface = Color(0xFF171A1F), surface2 = Color(0xFF22262D), ink = Color(0xFFECEEF1),
    body = Color(0xFFCDD1D8), muted = Color(0xFFA3A9B4), line = Color(0xFF2B2F37),
    brand = Color(0xFFC9501F), brandStrong = Color(0xFFF0643C), brandSoft = Color(0xFF3A1E14), brandInk = Color(0xFFFFB59A), brand2 = Color(0xFFF0643C),
    accent = Color(0xFF6FB0D0), accentSoft = Color(0xFF16303D), accentInk = Color(0xFFA9D3E7),
    ok = Color(0xFF3CC48A), okSoft = Color(0xFF0F2E25), okInk = Color(0xFFA7F3D0),
    warn = Color(0xFFF2B43C), warnSoft = Color(0xFF3A2A0B), warnInk = Color(0xFFFDE68A),
    danger = Color(0xFFF87171), dangerSoft = Color(0xFF3B1414), dangerInk = Color(0xFFFECACA),
    wa = Color(0xFF0E8043), waSoft = Color(0xFF17452F), waInk = Color(0xFF86EFAC),
    violet = Color(0xFFA78BFA), violetSoft = Color(0xFF251C45), violetInk = Color(0xFFDDD6FE),
    gold = Color(0xFFF2B43C), goldSoft = Color(0xFF3A2A0B), goldInk = Color(0xFFFDE68A),
    navFrom = Color(0xFF0E1013), navTo = Color(0xFF171A1F), navInk = Color(0xFFECEEF1), navMuted = Color(0xFFA3A9B4), navAccent = Color(0xFFF0643C),
    onBrand = Color(0xFFFFFFFF),
    bannerFrom = Color(0xFFC4511B), bannerTo = Color(0xFFB63D2E),
    dangerSolid = Color(0xFFDC2626),
)

val LocalCrmColors = staticCompositionLocalOf { LightCrm }
