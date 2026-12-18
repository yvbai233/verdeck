package io.verdeck.app.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val MineralLightColorScheme = lightColorScheme(
    primary = Color(0xFF1D5BF0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF0A2A78),
    secondary = Color(0xFF4F5D70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE3EAF4),
    onSecondaryContainer = Color(0xFF182433),
    tertiary = Color(0xFF0E855B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD2F5E7),
    onTertiaryContainer = Color(0xFF054730),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF5F7FA),
    onBackground = Color(0xFF141B23),
    surface = Color(0xFFF5F7FA),
    onSurface = Color(0xFF141B23),
    surfaceVariant = Color(0xFFE6ECF4),
    onSurfaceVariant = Color(0xFF596574),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEDF1F7),
    surfaceContainer = Color(0xFFE6ECF4),
    surfaceContainerHigh = Color(0xFFDDE5EF),
    surfaceContainerHighest = Color(0xFFD3DCE8),
    outline = Color(0xFFB5C0CE),
    outlineVariant = Color(0xFFD7E0EA),
)

private val MineralDarkColorScheme = darkColorScheme(
    primary = Color(0xFF689BFF),
    onPrimary = Color(0xFF082259),
    primaryContainer = Color(0xFF163B8A),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFFB6C4D6),
    onSecondary = Color(0xFF202D3E),
    secondaryContainer = Color(0xFF2A384A),
    onSecondaryContainer = Color(0xFFE0E9F5),
    tertiary = Color(0xFF32C992),
    onTertiary = Color(0xFF043825),
    tertiaryContainer = Color(0xFF0C5B40),
    onTertiaryContainer = Color(0xFFCFF7E8),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF10151C),
    onBackground = Color(0xFFEDF2F7),
    surface = Color(0xFF10151C),
    onSurface = Color(0xFFEDF2F7),
    surfaceVariant = Color(0xFF1D2733),
    onSurfaceVariant = Color(0xFF8E9BA8),
    surfaceContainerLowest = Color(0xFF0B0F14),
    surfaceContainerLow = Color(0xFF171F29),
    surfaceContainer = Color(0xFF1D2733),
    surfaceContainerHigh = Color(0xFF263342),
    surfaceContainerHighest = Color(0xFF303F50),
    outline = Color(0xFF465466),
    outlineVariant = Color(0xFF2A3544),
)

@Composable
fun VerDeckTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> MineralDarkColorScheme
        else -> MineralLightColorScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = VerDeckTypography,
        content = content,
    )
}
