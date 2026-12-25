package com.bungaacord.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

val BgDark = Color(0xFF1E1E2E)
val BgGradientEnd = Color(0xFF2D2D44)
val BgSidebar = Color(0xF21E1E2E)
val BgChat = Color(0xFF252539)
val BgVoice = Color(0xFF2D2D44)
val BgComposer = Color(0xFF1E1E2E)
val BgInput = Color(0x1AFFFFFF)
val BgHover = Color(0x4D4F545C)
val Accent = Color(0xFF7289DA)
val AccentHover = Color(0xFF5B6EAE)
val TextPrimary = Color(0xFFFFFFFF)
val TextMuted = Color(0xFFB9BBBE)
val TextSecondary = Color(0xFFDCDDDE)
val Danger = Color(0xFFED4245)
val Online = Color(0xFF43B581)
val Warning = Color(0xFFFAA61A)
val Border = Color(0x1AFFFFFF)
val BorderStrong = Color(0x33FFFFFF)

val AppBackgroundBrush = Brush.verticalGradient(listOf(BgDark, BgGradientEnd))

private val Colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    background = BgDark,
    onBackground = TextPrimary,
    surface = BgChat,
    onSurface = TextPrimary,
    surfaceVariant = BgVoice,
    error = Danger,
)

@Composable
fun BungaaCordTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Colors,
        content = content,
    )
}
