package cn.csu.studyflow.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun textStyle(
    fontSize: Int,
    lineHeight: Int,
    fontWeight: FontWeight = FontWeight.Normal,
) = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = fontWeight,
    fontSize = fontSize.sp,
    lineHeight = lineHeight.sp,
)

/** 使用系统默认中文字体；字号/行高单位均为 sp，兼顾中文阅读与系统字体缩放。 */
val StudyFlowTypography = Typography(
    displayLarge = textStyle(57, 64),
    displayMedium = textStyle(45, 52),
    displaySmall = textStyle(36, 44),
    headlineLarge = textStyle(32, 40),
    headlineMedium = textStyle(28, 36),
    headlineSmall = textStyle(22, 28),
    titleLarge = textStyle(18, 24, FontWeight.Medium),
    titleMedium = textStyle(16, 24, FontWeight.Medium),
    titleSmall = textStyle(14, 20, FontWeight.Medium),
    bodyLarge = textStyle(16, 26),
    bodyMedium = textStyle(14, 20),
    bodySmall = textStyle(12, 18),
    labelLarge = textStyle(14, 20, FontWeight.Medium),
    labelMedium = textStyle(12, 18, FontWeight.Medium),
    labelSmall = textStyle(12, 18, FontWeight.Medium),
)

/** small=控件 12，medium=卡片 16，extraLarge=Sheet 28。 */
val StudyFlowShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** 业务语义色：仅用于状态容器与提示边框，不替代 M3 的通用色彩角色。 */
@Immutable
data class SemanticColors(
    val successContainer: Color,
    val warningContainer: Color,
    val warningBorder: Color,
    val errorContainer: Color,
    val infoContainer: Color,
)

internal val LightSemanticColors = SemanticColors(
    successContainer = Color(0xFFD7EFD7),
    warningContainer = Color(0xFFFFF3CD),
    warningBorder = Color(0xFFE0B84C),
    errorContainer = Color(0xFFF7D8D8),
    infoContainer = Color(0xFFE3E0F5),
)

internal val DarkSemanticColors = SemanticColors(
    successContainer = Color(0xFF1D4A3D),
    warningContainer = Color(0xFF4A3B16),
    warningBorder = Color(0xFFC5A44D),
    errorContainer = Color(0xFF93000A),
    infoContainer = Color(0xFF393650),
)

val LocalSemanticColors = compositionLocalOf { LightSemanticColors }

val MaterialTheme.semanticColors: SemanticColors
    @Composable get() = LocalSemanticColors.current

@Immutable
data class Spacing(
    val default: Dp = 16.dp,
    val extraSmall: Dp = 4.dp,
    val small: Dp = 8.dp,
    val medium: Dp = 12.dp,
    val large: Dp = 16.dp,
    val extraLarge: Dp = 24.dp,
    val huge: Dp = 32.dp,
)

val LocalSpacing = compositionLocalOf { Spacing() }

val MaterialTheme.spacing: Spacing
    @Composable get() = LocalSpacing.current

/** true 表示用户主动减少动态效果，或系统已关闭动画。 */
@Immutable
data class MotionPreferences(
    val reduceMotion: Boolean = false,
)

val LocalMotion = compositionLocalOf { MotionPreferences() }

val MaterialTheme.motion: MotionPreferences
    @Composable get() = LocalMotion.current
