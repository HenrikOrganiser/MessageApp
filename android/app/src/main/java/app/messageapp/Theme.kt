package app.messageapp

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val light = lightColorScheme(
    primary = Color(0xFF1F5C57), onPrimary = Color.White,
    primaryContainer = Color(0xFFCFE6E1), onPrimaryContainer = Color(0xFF0B2F2C),
    secondary = Color(0xFF8A5A1E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF6E3C5), onSecondaryContainer = Color(0xFF3A2405),
    background = Color(0xFFFBF8F3), onBackground = Color(0xFF1C2022),
    surface = Color(0xFFFBF8F3), onSurface = Color(0xFF1C2022),
    surfaceVariant = Color(0xFFECE7DE), onSurfaceVariant = Color(0xFF50565A),
    surfaceContainer = Color(0xFFF3EEE5), surfaceContainerHigh = Color(0xFFEDE7DC), surfaceContainerHighest = Color(0xFFE6E0D4),
    outline = Color(0xFF7A8084), outlineVariant = Color(0xFFD5CFC4),
)

private val dark = darkColorScheme(
    primary = Color(0xFF8CCFC6), onPrimary = Color(0xFF05332F),
    primaryContainer = Color(0xFF1F4B47), onPrimaryContainer = Color(0xFFD2EEE9),
    secondary = Color(0xFFEBBE82), onSecondary = Color(0xFF432B06),
    secondaryContainer = Color(0xFF4A3516), onSecondaryContainer = Color(0xFFF8E2C2),
    background = Color(0xFF14181A), onBackground = Color(0xFFE6E3DD),
    surface = Color(0xFF14181A), onSurface = Color(0xFFE6E3DD),
    surfaceVariant = Color(0xFF2A3033), onSurfaceVariant = Color(0xFFB9BEC1),
    surfaceContainer = Color(0xFF1C2123), surfaceContainerHigh = Color(0xFF242A2C), surfaceContainerHighest = Color(0xFF2D3336),
    outline = Color(0xFF8B9195), outlineVariant = Color(0xFF3C4347),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
