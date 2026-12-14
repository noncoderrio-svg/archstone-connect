package com.archstone.connect.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Brand tokens from web/src/styles.css (@theme, default "Archstone" orange), light and dark.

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

val LightCrm = CrmColors(
    bg = Color(0xFFF5F4F2), surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF8F7F5), ink = Color(0xFF1B1F27),
    body = Color(0xFF3B4049), muted = Color(0xFF6B7079), line = Color(0xFFE6E3DF),
    brand = Color(0xFFB9531B), brandStrong = Color(0xFFA8481A), brandSoft = Color(0xFFFCEBDF), brandInk = Color(0xFF9A4215), brand2 = Color(0xFFE86920),
    accent = Color(0xFF2F6B8A), accentSoft = Color(0xFFE3EFF5), accentInk = Color(0xFF1F4F68),
    ok = Color(0xFF0F9D76), okSoft = Color(0xFFE1F5EE), okInk = Color(0xFF0B6B51),
    warn = Color(0xFFB7791F), warnSoft = Color(0xFFFDF3DC), warnInk = Color(0xFF7A4D0B),
    danger = Color(0xFFDC2626), dangerSoft = Color(0xFFFDEAEA), dangerInk = Color(0xFF991B1B),
    wa = Color(0xFF128C4B), waSoft = Color(0xFFDCF3E5), waInk = Color(0xFF0B6B3A),
    violet = Color(0xFF7C5CD6), violetSoft = Color(0xFFEFEAFD), violetInk = Color(0xFF5236A8),
    gold = Color(0xFFD4931F), goldSoft = Color(0xFFFDF1DC), goldInk = Color(0xFF87560C),
    navFrom = Color(0xFF15181E), navTo = Color(0xFF1F232B), navInk = Color(0xFFCBD5E1), navMuted = Color(0xFF94A3B8), navAccent = Color(0xFFF5A25D),
    onBrand = Color(0xFFFFFFFF),
    bannerFrom = Color(0xFFA8481A), bannerTo = Color(0xFF7A3412),
    dangerSolid = Color(0xFFDC2626),
)

val DarkCrm = CrmColors(
    bg = Color(0xFF111317), surface = Color(0xFF1A1D23), surface2 = Color(0xFF22262E), ink = Color(0xFFF1F5F9),
    body = Color(0xFFCBD5E1), muted = Color(0xFF94A3B8), line = Color(0xFF30343D),
    brand = Color(0xFFE86920), brandStrong = Color(0xFFF08A4B), brandSoft = Color(0xFF3A2316), brandInk = Color(0xFFF5A877), brand2 = Color(0xFFF5A25D),
    accent = Color(0xFF6FB0D0), accentSoft = Color(0xFF16303D), accentInk = Color(0xFFA9D3E7),
    ok = Color(0xFF34D399), okSoft = Color(0xFF0F2E25), okInk = Color(0xFFA7F3D0),
    warn = Color(0xFFFBBF24), warnSoft = Color(0xFF3A2A0B), warnInk = Color(0xFFFDE68A),
    danger = Color(0xFFF87171), dangerSoft = Color(0xFF3B1414), dangerInk = Color(0xFFFECACA),
    wa = Color(0xFF128C4B), waSoft = Color(0xFF17452F), waInk = Color(0xFF86EFAC),
    violet = Color(0xFFA78BFA), violetSoft = Color(0xFF251C45), violetInk = Color(0xFFDDD6FE),
    gold = Color(0xFFFBBF24), goldSoft = Color(0xFF3A2A0B), goldInk = Color(0xFFFDE68A),
    navFrom = Color(0xFF0C0E11), navTo = Color(0xFF15181E), navInk = Color(0xFFCBD5E1), navMuted = Color(0xFF94A3B8), navAccent = Color(0xFFF5A25D),
    // In dark mode the brand colour carries dark text (web styles.css).
    onBrand = Color(0xFF111317),
    bannerFrom = Color(0xFF9A4215), bannerTo = Color(0xFF3A1A09),
    dangerSolid = Color(0xFFDC2626),
)

val LocalCrmColors = staticCompositionLocalOf { LightCrm }
