package io.github.onlyports.placebo.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.onlyports.placebo.Look
import io.github.onlyports.placebo.R

/**
 * The look is the one of the panel: hairlines instead of cards and shadows, ink instead of color. The accent means only
 * "chosen" and "data", the main button is ink and there is one on a screen.
 */
@Immutable
class Colors(
    val isDark: Boolean,
    val page: Color,
    val press: Color,
    val shade: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val ink: Color,
    val inkPress: Color,
    val onInk: Color,
    val accent: Color,
    val good: Color,
    val warning: Color,
    val danger: Color,
    val dangerFill: Color,
    val line: Color,
    val control: Color,
)

private val light = Colors(
    isDark = false, page = Color(0xFFFFFFFF), press = Color(0xFFEDEDED), shade = Color(0x66000000),
    text = Color(0xFF0F0F0F), text2 = Color(0xFF525252), text3 = Color(0xFF6B6B6B),
    ink = Color(0xFF0F0F0F), inkPress = Color(0xFF595959), onInk = Color(0xFFFFFFFF), accent = Color(0xFFE5633F),
    good = Color(0xFF12894A), warning = Color(0xFF8A4B00), danger = Color(0xFFBD0C3F), dangerFill = Color(0xFFBD0C3F),
    line = Color(0xFFDEDEDE), control = Color(0xFF8A8A8A),
)

private val dark = Colors(
    isDark = true, page = Color(0xFF0A0A0A), press = Color(0xFF242424), shade = Color(0xB3000000),
    text = Color(0xFFF2F2F2), text2 = Color(0xFFB0B0B0), text3 = Color(0xFF929292),
    ink = Color(0xFFFFFFFF), inkPress = Color(0xFFB3B3B3), onInk = Color(0xFF0A0A0A), accent = Color(0xFFFF8669),
    good = Color(0xFF35C46F), warning = Color(0xFFF3B54F), danger = Color(0xFFFF6D91), dangerFill = Color(0xFFC5264F),
    line = Color(0xFF2B2B2B), control = Color(0xFF707070),
)

@OptIn(ExperimentalTextApi::class)
private fun family(file: Int) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map {
        Font(file, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

private val sans = family(R.font.geist)
private val mono = family(R.font.geist_mono)

object Type {
    val state = TextStyle(fontFamily = sans, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp)
    val title = TextStyle(fontFamily = sans, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)
    val strong = TextStyle(fontFamily = sans, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
    val body = TextStyle(fontFamily = sans, fontSize = 15.sp, lineHeight = 21.sp)
    val small = TextStyle(fontFamily = sans, fontSize = 13.sp, lineHeight = 18.sp)
    val mono = TextStyle(fontFamily = io.github.onlyports.placebo.ui.mono, fontSize = 13.sp, lineHeight = 18.sp)
}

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
    CompositionLocalProvider(LocalColors provides if (isDark(look)) dark else light, content = content)
}
