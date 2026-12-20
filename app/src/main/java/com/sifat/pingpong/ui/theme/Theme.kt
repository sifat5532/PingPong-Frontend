package com.sifat.pingpong.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBE6FF),
    onPrimaryContainer = Color(0xFF0B2A6B),
    secondary = Color(0xFF0EA5E9),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD9ECFF),
    onSecondaryContainer = Color(0xFF0B2A6B),
    tertiary = Color(0xFFF59E0B),
    onTertiary = Color(0xFF2B1B00),
    background = Color(0xFFF5F8FF),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE6ECF8),
    onSurfaceVariant = Color(0xFF51607A),
    outline = Color(0xFF8D9BB5),
    outlineVariant = Color(0xFFD3DBEA),
    surfaceContainer = Color(0xFFEDF2FC),
    surfaceContainerHigh = Color(0xFFE4EBF8),
    surfaceContainerHighest = Color(0xFFDAE3F3),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4C82F7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF1B2F66),
    onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF00263A),
    secondaryContainer = Color(0xFF1C3358),
    onSecondaryContainer = Color(0xFFD6E3FF),
    tertiary = Color(0xFFFFB547),
    onTertiary = Color(0xFF2B1B00),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE6EDF7),
    surface = Color(0xFF111A2E),
    onSurface = Color(0xFFE6EDF7),
    surfaceVariant = Color(0xFF1B2740),
    onSurfaceVariant = Color(0xFF9FB0C9),
    outline = Color(0xFF5B6C8A),
    outlineVariant = Color(0xFF25324D),
    surfaceContainer = Color(0xFF141E35),
    surfaceContainerHigh = Color(0xFF1B2744),
    surfaceContainerHighest = Color(0xFF223153),
)

@Composable
private fun Color.themed(): Color =
    animateColorAsState(this, tween(durationMillis = 400), label = "themeColor").value

/** Every color glides to its new value when the theme is toggled. */
@Composable
private fun ColorScheme.animated(): ColorScheme = copy(
    primary = primary.themed(),
    onPrimary = onPrimary.themed(),
    primaryContainer = primaryContainer.themed(),
    onPrimaryContainer = onPrimaryContainer.themed(),
    secondary = secondary.themed(),
    onSecondary = onSecondary.themed(),
    secondaryContainer = secondaryContainer.themed(),
    onSecondaryContainer = onSecondaryContainer.themed(),
    tertiary = tertiary.themed(),
    onTertiary = onTertiary.themed(),
    background = background.themed(),
    onBackground = onBackground.themed(),
    surface = surface.themed(),
    onSurface = onSurface.themed(),
    surfaceVariant = surfaceVariant.themed(),
    onSurfaceVariant = onSurfaceVariant.themed(),
    outline = outline.themed(),
    outlineVariant = outlineVariant.themed(),
    surfaceContainer = surfaceContainer.themed(),
    surfaceContainerHigh = surfaceContainerHigh.themed(),
    surfaceContainerHighest = surfaceContainerHighest.themed(),
)

@Composable
fun PingPongTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    val scheme = (if (darkTheme) DarkColors else LightColors).animated()
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography, // from the existing Type.kt,
    ) {
        // FIX: without a Surface, every Text with no explicit color is BLACK (Compose's default
        // content color), which is unreadable in dark mode. This makes the default text color
        // follow the theme everywhere in the app.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            content = content
        )
    }
}