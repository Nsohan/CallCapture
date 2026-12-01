package com.nhs.callcapture.ui

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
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

private val DarkColors = darkColorScheme(
    primary = Color(0xFF48F5EF),
    onPrimary = Color(0xFF002022),
    primaryContainer = Color(0xFF003CCB),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFF0874FF),
    onSecondary = Color.White,
    tertiary = Color(0xFFFF4B4B),
    background = Color(0xFF090D16),
    surface = Color(0xFF101624),
    surfaceVariant = Color(0xFF1A2236),
    onBackground = Color(0xFFEAF0FA),
    onSurface = Color(0xFFEAF0FA),
    onSurfaceVariant = Color(0xFF9AA8C7)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0052CC),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E6FF),
    onPrimaryContainer = Color(0xFF00194F),
    secondary = Color(0xFF007B83),
    onSecondary = Color.White,
    tertiary = Color(0xFFD92626),
    background = Color(0xFFF7F9FC),
    surface = Color.White,
    surfaceVariant = Color(0xFFEBF0F8),
    onBackground = Color(0xFF0D1424),
    onSurface = Color(0xFF0D1424),
    onSurfaceVariant = Color(0xFF4F5D78)
)

@Composable
fun CallCaptureTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colors,
        content = content
    )
}
