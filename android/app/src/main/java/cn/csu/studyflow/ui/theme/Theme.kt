package cn.csu.studyflow.ui.theme

import android.animation.ValueAnimator
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF246B5B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD5EAE2),
    onPrimaryContainer = Color(0xFF0B2F26),
    inversePrimary = Color(0xFF91D5C1),
    secondary = Color(0xFF52645D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5E5DD),
    onSecondaryContainer = Color(0xFF17211D),
    tertiary = Color(0xFF496474),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCDE3EF),
    onTertiaryContainer = Color(0xFF102631),
    background = Color(0xFFF6F8F7),
    onBackground = Color(0xFF17211D),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF17211D),
    surfaceVariant = Color(0xFFEAF0ED),
    onSurfaceVariant = Color(0xFF55635D),
    surfaceTint = Color(0xFF246B5B),
    inverseSurface = Color(0xFF2B322F),
    inverseOnSurface = Color(0xFFEAF0ED),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFFDCE3DF),
    outlineVariant = Color(0xFFEDF1EF),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF8FAF9),
    surfaceDim = Color(0xFFD6DBD8),
    surfaceContainer = Color(0xFFEDF2EF),
    surfaceContainerHigh = Color(0xFFE7ECE9),
    surfaceContainerHighest = Color(0xFFE1E7E3),
    surfaceContainerLow = Color(0xFFF2F5F3),
    surfaceContainerLowest = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF91D5C1),
    onPrimary = Color(0xFF00382C),
    primaryContainer = Color(0xFF1D4A3D),
    onPrimaryContainer = Color(0xFFD5EAE2),
    inversePrimary = Color(0xFF246B5B),
    secondary = Color(0xFFB1CCC1),
    onSecondary = Color(0xFF1D352C),
    secondaryContainer = Color(0xFF344B41),
    onSecondaryContainer = Color(0xFFD5E5DD),
    tertiary = Color(0xFFA8CBE0),
    onTertiary = Color(0xFF0D3446),
    tertiaryContainer = Color(0xFF294B5E),
    onTertiaryContainer = Color(0xFFC6E7FA),
    background = Color(0xFF101512),
    onBackground = Color(0xFFDEE6E1),
    surface = Color(0xFF181E1B),
    onSurface = Color(0xFFDEE6E1),
    surfaceVariant = Color(0xFF252D29),
    onSurfaceVariant = Color(0xFFAFBDB5),
    surfaceTint = Color(0xFF91D5C1),
    inverseSurface = Color(0xFFDEE6E1),
    inverseOnSurface = Color(0xFF17211D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF3B4741),
    outlineVariant = Color(0xFF29322D),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF383F3B),
    surfaceDim = Color(0xFF101512),
    surfaceContainer = Color(0xFF1C231F),
    surfaceContainerHigh = Color(0xFF262D29),
    surfaceContainerHighest = Color(0xFF313834),
    surfaceContainerLow = Color(0xFF181E1B),
    surfaceContainerLowest = Color(0xFF0B100D),
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Composable
fun StudyFlowTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val effectiveReduceMotion = reduceMotion || !ValueAnimator.areAnimatorsEnabled()

    CompositionLocalProvider(
        LocalSpacing provides Spacing(),
        LocalMotion provides MotionPreferences(reduceMotion = effectiveReduceMotion),
        LocalSemanticColors provides if (darkTheme) DarkSemanticColors else LightSemanticColors,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = StudyFlowTypography,
            shapes = StudyFlowShapes,
            content = content,
        )
    }
}
