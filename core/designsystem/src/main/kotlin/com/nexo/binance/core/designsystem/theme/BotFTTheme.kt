package com.nexo.binance.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.R

object BotColors {
    val Background = Color(0xFF0B0E14)
    val Surface = Color(0xFF131822)
    val SurfaceElevated = Color(0xFF181E2B)
    val SurfaceTerminal = Color(0xFF0E131B)
    val Border = Color(0xFF232B3A)
    val BorderStrong = Color(0xFF2F3A4E)

    val Profit = Color(0xFF00D084)
    val ProfitSoft = Color(0xFF0D2E25)
    val Loss = Color(0xFFFF4D6A)
    val LossSoft = Color(0xFF331822)
    val Warning = Color(0xFFF5A623)
    val WarningSoft = Color(0xFF332714)
    val Accent = Color(0xFF4DA3FF)
    val AccentSoft = Color(0xFF122742)
    val Purple = Color(0xFFA77BFF)
    val Cyan = Color(0xFF22D3EE)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

val InterFontFamily = FontFamily(Font(R.font.inter, FontWeight.Normal))
val MonoFontFamily = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))

val BotTypography = Typography(
    headlineLarge = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp, color = BotColors.TextPrimary),
    headlineSmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp, color = BotColors.TextPrimary),
    titleMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp, color = BotColors.TextPrimary),
    titleSmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, color = BotColors.TextSecondary),
    bodyMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp, color = BotColors.TextPrimary),
    bodySmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 15.sp, color = BotColors.TextSecondary),
    labelMedium = TextStyle(fontFamily = MonoFontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, color = BotColors.TextPrimary),
    labelSmall = TextStyle(fontFamily = MonoFontFamily, fontWeight = FontWeight.Normal, fontSize = 10.sp, lineHeight = 13.sp, color = BotColors.TextSecondary)
)

val BotShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp)
)

private val BotDarkScheme = darkColorScheme(
    primary = BotColors.Accent,
    onPrimary = BotColors.Background,
    secondary = BotColors.Profit,
    onSecondary = BotColors.Background,
    tertiary = BotColors.Warning,
    background = BotColors.Background,
    onBackground = BotColors.TextPrimary,
    surface = BotColors.Surface,
    onSurface = BotColors.TextPrimary,
    surfaceVariant = BotColors.SurfaceElevated,
    onSurfaceVariant = BotColors.TextSecondary,
    error = BotColors.Loss,
    onError = Color.White,
    outline = BotColors.Border,
    outlineVariant = BotColors.BorderStrong
)

data class BotExtraColors(
    val profit: Color = BotColors.Profit,
    val profitSoft: Color = BotColors.ProfitSoft,
    val loss: Color = BotColors.Loss,
    val lossSoft: Color = BotColors.LossSoft,
    val warning: Color = BotColors.Warning,
    val warningSoft: Color = BotColors.WarningSoft,
    val accent: Color = BotColors.Accent,
    val accentSoft: Color = BotColors.AccentSoft,
    val purple: Color = BotColors.Purple,
    val cyan: Color = BotColors.Cyan,
    val border: Color = BotColors.Border,
    val terminal: Color = BotColors.SurfaceTerminal
)

val LocalBotColors = staticCompositionLocalOf { BotExtraColors() }

@Composable
fun BotFTTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalBotColors provides BotExtraColors()) {
        MaterialTheme(
            colorScheme = BotDarkScheme,
            typography = BotTypography,
            shapes = BotShapes,
            content = content
        )
    }
}
