package top.jorinedu.alarmclock.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 品牌色：淡蓝（Light Blue），不使用绿色作为品牌主色。 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF3F86C9),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9EAFC),
    onPrimaryContainer = Color(0xFF14385A),
    secondary = Color(0xFF6FA8DC),
    onSecondary = Color(0xFF0D2A45),
    secondaryContainer = Color(0xFFE3F0FD),
    onSecondaryContainer = Color(0xFF1A3E5F),
    tertiary = Color(0xFF5B9BD5),
    onTertiary = Color.White,
    background = Color(0xFFF5F9FF),
    onBackground = Color(0xFF172B3D),
    surface = Color(0xFFF5F9FF),
    onSurface = Color(0xFF172B3D),
    surfaceVariant = Color(0xFFE8F1FB),
    onSurfaceVariant = Color(0xFF4A6076),
    outline = Color(0xFFB7CBE0),
    error = Color(0xFFC0392B),
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9CC9F5),
    onPrimary = Color(0xFF0B2238),
    primaryContainer = Color(0xFF1B3A57),
    onPrimaryContainer = Color(0xFFD6E9FC),
    secondary = Color(0xFF8FB7DC),
    onSecondary = Color(0xFF0D253B),
    secondaryContainer = Color(0xFF1D3246),
    onSecondaryContainer = Color(0xFFD3E6F8),
    tertiary = Color(0xFFA7C8E8),
    onTertiary = Color(0xFF10283F),
    background = Color(0xFF0D1620),
    onBackground = Color(0xFFEAF3FC),
    surface = Color(0xFF0D1620),
    onSurface = Color(0xFFEAF3FC),
    surfaceVariant = Color(0xFF1A2836),
    onSurfaceVariant = Color(0xFFAFC5D9),
    outline = Color(0xFF4A6076),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0907),
)

@Composable
fun AlarmClockTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
