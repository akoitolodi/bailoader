package com.mdm.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val MdmBlue = Color(0xFF2A78D6)
val MdmCyan = Color(0xFF38BDF8)
val MdmEmerald = Color(0xFF22C55E)
val MdmAmber = Color(0xFFF59E0B)
val MdmRed = Color(0xFFEF4444)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF4C9AFF),
    onPrimary = Color(0xFF001C3B),
    primaryContainer = Color(0xFF163A6B),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF002433),
    secondaryContainer = Color(0xFF0E394C),
    onSecondaryContainer = Color(0xFFC2ECFF),
    tertiary = MdmEmerald,
    background = Color(0xFF0B111A),
    onBackground = Color(0xFFE6EDF7),
    surface = Color(0xFF121A26),
    onSurface = Color(0xFFE6EDF7),
    surfaceVariant = Color(0xFF1A2536),
    onSurfaceVariant = Color(0xFF9FB0C7),
    outline = Color(0xFF2B3B52),
    error = MdmRed
)

private val LightColorScheme = lightColorScheme(
    primary = MdmBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF001C3B),
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF082F49),
    tertiary = Color(0xFF16A34A),
    background = Color(0xFFF5F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE9EFF8),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626)
)

@Composable
fun MdmTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        content = content
    )
}
