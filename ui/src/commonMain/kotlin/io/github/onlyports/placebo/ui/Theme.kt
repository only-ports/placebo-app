package io.github.onlyports.placebo.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.onlyports.placebo.Look
import io.github.onlyports.placebo.ui.res.*
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.FontResource

/**
 * The look is the one of the panel: white blocks with hairlines on a tinted page, ink instead of color. The accent means only
 * "chosen" and "data", the main button is ink and there is one on a screen. Protocols have colors of their own, on small
 * marks only. What a machine reads stands in chips, words are for people.
 */
@Immutable
class Colors(
    val isDark: Boolean,
    val page: Color,
    val block: Color,
    val sunken: Color,
    val fill: Color,
    val press: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val ink: Color,
    val inkPress: Color,
    val onInk: Color,
    val accent: Color,
    val onAccent: Color,
    val chosen: Color,
    val good: Color,
    val warning: Color,
    val warningLine: Color,
    val warningSoft: Color,
    val danger: Color,
    val dangerLine: Color,
    val dangerSoft: Color,
    val dangerFill: Color,
    val line: Color,
    val lineSoft: Color,
    val control: Color,
    val placebo: Color,
    val vless: Color,
    val amneziawg: Color,
)

private val light = Colors(
    isDark = false, page = Color(0xFFF5F5F7), block = Color(0xFFFFFFFF), sunken = Color(0xFFF7F7F9), fill = Color(0xFFF1F1F4), press = Color(0xFFE9E9ED),
    text = Color(0xFF0F0F0F), text2 = Color(0xFF525252), text3 = Color(0xFF6B6B6B),
    ink = Color(0xFF0F0F0F), inkPress = Color(0xFF595959), onInk = Color(0xFFFFFFFF),
    accent = Color(0xFFE5633F), onAccent = Color(0xFFFFFFFF), chosen = Color(0xFFFEF4F1),
    good = Color(0xFF12894A), warning = Color(0xFF8A4B00), warningLine = Color(0xFFD9A13B), warningSoft = Color(0xFFFFF6E0),
    danger = Color(0xFFBD0C3F), dangerLine = Color(0xFFC71C4C), dangerSoft = Color(0xFFFDEDF1), dangerFill = Color(0xFFBD0C3F),
    line = Color(0xFFDFDFE4), lineSoft = Color(0xFFECECF0), control = Color(0xFF8A8A8A),
    placebo = Color(0xFFD4502B), vless = Color(0xFF2563EB), amneziawg = Color(0xFF0B7D62),
)

private val dark = Colors(
    isDark = true, page = Color(0xFF0A0A0B), block = Color(0xFF131315), sunken = Color(0xFF1A1A1D), fill = Color(0xFF202024), press = Color(0xFF2B2B30),
    text = Color(0xFFF2F2F2), text2 = Color(0xFFB0B0B0), text3 = Color(0xFF929292),
    ink = Color(0xFFFFFFFF), inkPress = Color(0xFFB3B3B3), onInk = Color(0xFF0A0A0A),
    accent = Color(0xFFFF8669), onAccent = Color(0xFF0A0A0A), chosen = Color(0xFF291712),
    good = Color(0xFF35C46F), warning = Color(0xFFF3B54F), warningLine = Color(0xFF86601D), warningSoft = Color(0xFF1D1606),
    danger = Color(0xFFFF6D91), dangerLine = Color(0xFFD93862), dangerSoft = Color(0xFF2A0F17), dangerFill = Color(0xFFC5264F),
    line = Color(0xFF2A2A2E), lineSoft = Color(0xFF212125), control = Color(0xFF707070),
    placebo = Color(0xFFFF8669), vless = Color(0xFF7EA6FF), amneziawg = Color(0xFF4FD1AC),
)

@Composable
private fun family(file: FontResource) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map { Font(file, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight))) },
)

@Immutable
class Letters(sans: FontFamily, mono: FontFamily) {
    val state = TextStyle(fontFamily = sans, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp)
    val title = TextStyle(fontFamily = sans, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)
    val heading = TextStyle(fontFamily = sans, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.15).sp)
    val strong = TextStyle(fontFamily = sans, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
    val body = TextStyle(fontFamily = sans, fontSize = 15.sp, lineHeight = 21.sp)
    val small = TextStyle(fontFamily = sans, fontSize = 13.sp, lineHeight = 18.sp)
    val tiny = TextStyle(fontFamily = sans, fontSize = 12.sp, lineHeight = 16.sp)
    val mono = TextStyle(fontFamily = mono, fontSize = 13.sp, lineHeight = 18.sp)
    val data = TextStyle(fontFamily = mono, fontSize = 12.sp, lineHeight = 16.sp)
}

private val LocalLetters = staticCompositionLocalOf<Letters> { error("a page is inside of Theme") }

val Type: Letters
    @Composable get() = LocalLetters.current

private val LocalColors = staticCompositionLocalOf { light }

val colors: Colors
    @Composable get() = LocalColors.current

@Composable
fun isDark(look: Look) = when (look) {
    Look.System -> isSystemInDarkTheme()
    Look.Light -> false
    Look.Dark -> true
}

@Composable
fun Theme(look: Look, content: @Composable () -> Unit) {
    val (sans, mono) = family(Res.font.geist) to family(Res.font.geist_mono)
    CompositionLocalProvider(LocalColors provides if (isDark(look)) dark else light, LocalLetters provides remember(sans, mono) { Letters(sans, mono) }, content = content)
}
