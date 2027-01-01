package app.messageapp

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val light = lightColorScheme(
    primary = Color(0xFF1F5C57), onPrimary = Color.White,
    primaryContainer = Color(0xFFCFE6E1), onPrimaryContainer = Color(0xFF0B2F2C),
    secondary = Color(0xFF8A5A1E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF6E3C5), onSecondaryContainer = Color(0xFF3A2405),
    background = Color(0xFFFBF8F3), onBackground = Color(0xFF1C2022),
    surface = Color(0xFFFBF8F3), onSurface = Color(0xFF1C2022),
    surfaceVariant = Color(0xFFECE7DE), onSurfaceVariant = Color(0xFF50565A),
    surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFCFE6E1),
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
    surfaceContainerLow = Color(0xFF242A2C), surfaceContainer = Color(0xFF242A2C), surfaceContainerHigh = Color(0xFF242A2C), surfaceContainerHighest = Color(0xFF1F4B47),
    outline = Color(0xFF8B9195), outlineVariant = Color(0xFF3C4347),
)

@OptIn(ExperimentalTextApi::class)
private fun nunito(weight: Int) = Font(R.font.nunito, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

/** One file holds every weight. Its licence is in assets. */
private val nunito = FontFamily(nunito(500), nunito(700), nunito(800), nunito(900))

private val letters = Typography().run {
    fun TextStyle.to(weight: Int, size: Int, line: Int) =
        copy(fontFamily = nunito, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp, letterSpacing = 0.sp)
    copy(
        headlineMedium = headlineMedium.to(900, 24, 28),
        headlineSmall = headlineSmall.to(900, 21, 26),
        titleLarge = titleLarge.to(800, 18, 23),
        titleMedium = titleMedium.to(800, 16, 21),
        titleSmall = titleSmall.to(800, 14, 19),
        bodyLarge = bodyLarge.to(700, 15, 20),
        bodyMedium = bodyMedium.to(500, 14, 19),
        bodySmall = bodySmall.to(500, 13, 17),
        labelLarge = labelLarge.to(800, 14, 20),
        labelMedium = labelMedium.to(700, 13, 17),
        labelSmall = labelSmall.to(700, 12, 16),
    )
}

private val corners = Shapes(
    extraSmall = RoundedCornerShape(18.dp), small = RoundedCornerShape(26.dp),
    medium = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(if (isSystemInDarkTheme()) dark else light, corners, letters, content)
