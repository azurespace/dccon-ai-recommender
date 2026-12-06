package com.dccon.aihelper.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF2B59C3),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FF),
    onPrimaryContainer = Color(0xFF001849),
    secondary = Color(0xFF0F8B6D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC5F4E3),
    onSecondaryContainer = Color(0xFF002117),
    tertiary = Color(0xFF6B4EFF),
    background = Color(0xFFF8F9FD),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFEEF1F8),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB5C7FF),
    onPrimary = Color(0xFF002B75),
    primaryContainer = Color(0xFF123FA0),
    onPrimaryContainer = Color(0xFFDCE4FF),
    secondary = Color(0xFF7ADBBF),
    onSecondary = Color(0xFF00382A),
    secondaryContainer = Color(0xFF00513E),
    onSecondaryContainer = Color(0xFFC5F4E3),
    tertiary = Color(0xFFC8BEFF),
    background = Color(0xFF10131A),
    surface = Color(0xFF171B24),
    surfaceVariant = Color(0xFF222836),
)

@Composable
fun DCConAIHelperTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
