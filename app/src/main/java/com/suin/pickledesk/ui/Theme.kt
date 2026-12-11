package com.suin.pickledesk.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object DeskColors {
    val Background = Color(0xFF0D1117)
    val Surface = Color(0xFF161B22)
    val SurfaceVariant = Color(0xFF21262D)
    val Border = Color(0xFF30363D)

    val Green = Color(0xFF3FB950)
    val Blue = Color(0xFF58A6FF)
    val Yellow = Color(0xFFD29922)
    val Red = Color(0xFFF85149)

    val TextPrimary = Color(0xFFE6EDF3)
    val TextSecondary = Color(0xFF8B949E)
}

private val DeskColorScheme = darkColorScheme(
    primary = DeskColors.Green,
    onPrimary = DeskColors.Background,

    secondary = DeskColors.Blue,
    onSecondary = DeskColors.Background,

    tertiary = DeskColors.Yellow,

    background = DeskColors.Background,
    onBackground = DeskColors.TextPrimary,

    surface = DeskColors.Surface,
    onSurface = DeskColors.TextPrimary,

    surfaceVariant = DeskColors.SurfaceVariant,
    onSurfaceVariant = DeskColors.TextSecondary,

    outline = DeskColors.Border,

    error = DeskColors.Red
)

private val DeskTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp
    ),

    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),

    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),

    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),

    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp
    ),

    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),

    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 15.sp
    )
)

@Composable
fun PickleDeskTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = DeskColorScheme,
        typography = DeskTypography,
        content = content
    )
}
