package com.pasza.ytdlp.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val BrandBlue = Color(0xFF4F8CFF)
private val BrandBlueDark = Color(0xFF9CC0FF)
private val Green = Color(0xFF3DDC97)
private val Amber = Color(0xFFFFC857)
private val Red = Color(0xFFFF6B6B)

private val DarkScheme = darkColorScheme(
    primary = BrandBlueDark,
    onPrimary = Color(0xFF002B66),
    primaryContainer = Color(0xFF12408A),
    onPrimaryContainer = Color(0xFFD9E5FF),
    secondary = Color(0xFF9CC0FF),
    tertiary = Green,
    error = Red,
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE6ECF8),
    surface = Color(0xFF101A2C),
    onSurface = Color(0xFFE6ECF8),
    surfaceVariant = Color(0xFF1B2942),
    onSurfaceVariant = Color(0xFFB9C6DE),
    outline = Color(0xFF3A4B69),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF1B5CC4),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E3FF),
    onPrimaryContainer = Color(0xFF001A41),
    secondary = Color(0xFF4F6EA8),
    tertiary = Color(0xFF0C7A55),
    error = Color(0xFFB3261E),
    background = Color(0xFFF7F9FE),
    surface = Color.White,
    surfaceVariant = Color(0xFFE3E9F5),
    onSurfaceVariant = Color(0xFF44506A),
    outline = Color(0xFF76839C),
)

@Composable
fun YtDlpTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && darkTheme -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
        darkTheme -> DarkScheme
        else -> LightScheme
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(),
        content = content,
    )
}

val PausedAmber = Amber
