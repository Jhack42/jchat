package com.example.jchat.ui.theme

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

private val JChatLight = lightColorScheme(
    primary = Color(0xFF176B5B), onPrimary = Color.White,
    primaryContainer = Color(0xFFD1F2E8), onPrimaryContainer = Color(0xFF062F27),
    secondary = Color(0xFF586A64), onSecondary = Color.White,
    tertiary = Color(0xFF526789), onTertiary = Color.White,
    background = Color(0xFFF7F9F7), onBackground = Color(0xFF191D1B),
    surface = Color(0xFFFCFDFC), onSurface = Color(0xFF191D1B),
    surfaceVariant = Color(0xFFE8EFEB), onSurfaceVariant = Color(0xFF414B46),
    outline = Color(0xFF727D77), error = Color(0xFFBA1A1A),
    surfaceContainer = Color(0xFFEEF3F0), surfaceContainerLow = Color(0xFFF3F7F4),
)

private val JChatDark = darkColorScheme(
    primary = Color(0xFF8BD5C2), onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF135145), onPrimaryContainer = Color(0xFFB5EFDF),
    secondary = Color(0xFFB5CAC2), onSecondary = Color(0xFF20352F),
    tertiary = Color(0xFFB5C8EB), onTertiary = Color(0xFF24334E),
    background = Color(0xFF101513), onBackground = Color(0xFFE0E5E1),
    surface = Color(0xFF151B18), onSurface = Color(0xFFE0E5E1),
    surfaceVariant = Color(0xFF39433E), onSurfaceVariant = Color(0xFFC0CAC4),
    outline = Color(0xFF89938D), error = Color(0xFFFFB4AB),
    surfaceContainer = Color(0xFF1D2521), surfaceContainerLow = Color(0xFF19201D),
)

@Composable
fun JChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> JChatDark
        else -> JChatLight
    }
    MaterialTheme(colorScheme = colors, typography = Typography, content = content)
}
