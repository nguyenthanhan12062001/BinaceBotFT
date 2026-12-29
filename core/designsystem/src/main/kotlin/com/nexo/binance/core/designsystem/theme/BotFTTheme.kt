package com.nexo.binance.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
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
    val Surface = Color(0xFF151B26)
    val SurfaceElevated = Color(0xFF1B2332)
    val SurfaceTerminal = Color(0xFF0E131B)
    val Border = Color(0xFF232C3D)
    val BorderStrong = Color(0xFF323E54)

    // Profit/Loss strictly reserved for PnL & candle direction
    val Profit = Color(0xFF00D084)
    val ProfitSoft = Color(0xFF0D2E25)
    val Loss = Color(0xFFFF4D6A)
    val LossSoft = Color(0xFF331822)
    val Warning = Color(0xFFF5A623)
    val WarningSoft = Color(0xFF332714)
    // Primary action / selected state
    val Accent = Color(0xFF4DA3FF)
    val AccentSoft = Color(0xFF122742)
    // Aliased to restrained slate & action blue to eliminate rainbow noise
    val Purple = Color(0xFF9AA8BC)
    val Cyan = Color(0xFF4DA3FF)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF9AA8BC)
    val TextMuted = Color(0xFF6B7A90)
}

object BotDesignTokens {
    val GlassBorderTop = Color(0x28FFFFFF)
    val GlassBorderBottom = Color(0x0AFFFFFF)

    // AI Copilot subtle accent (Cyan -> Violet)
    val AiPrimary = Color(0xFF7C5CFF)
    val AiSecondary = Color(0xFF4DA3FF)
    val AiGlow = Color(0x227C5CFF)

    val CardGradientBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFF1A2232), Color(0xFF121824))
    )

    val GlassBorderBrush = Brush.verticalGradient(
        colors = listOf(GlassBorderTop, GlassBorderBottom)
    )

    val AiBorderBrush = Brush.linearGradient(
        colors = listOf(AiSecondary, AiPrimary)
    )

    val AiPillBackground = Color(0x1F7C5CFF)
}

val InterFontFamily = FontFamily(Font(R.font.inter, FontWeight.Normal))
val MonoFontFamily = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))

// 5-step type scale: 30 / 20 / 16 / 14 / 12sp with tabular numerals on numeric styles
val BotTypography = Typography(
    headlineLarge = TextStyle(fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, fontFeatureSettings = "tnum", color = BotColors.TextPrimary),
    headlineSmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, color = BotColors.TextPrimary),
    titleMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, color = BotColors.TextPrimary),
    titleSmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, color = BotColors.TextSecondary),
    bodyMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, color = BotColors.TextPrimary),
    bodySmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, color = BotColors.TextSecondary),
    labelMedium = TextStyle(fontFamily = MonoFontFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum", color = BotColors.TextPrimary),
    labelSmall = TextStyle(fontFamily = MonoFontFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum", color = BotColors.TextSecondary)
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
