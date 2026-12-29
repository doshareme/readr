package labs.dx.core.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val defaults = Typography()
private val editorial = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Normal,
    letterSpacing = (-0.7).sp
)

val ReadrTypography = Typography(
    displaySmall = editorial.copy(fontSize = 44.sp, lineHeight = 48.sp),
    headlineLarge = editorial.copy(fontSize = 36.sp, lineHeight = 41.sp),
    headlineMedium = editorial.copy(fontSize = 30.sp, lineHeight = 35.sp),
    headlineSmall = editorial.copy(fontSize = 25.sp, lineHeight = 30.sp),
    titleLarge = defaults.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = defaults.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleSmall = defaults.titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    bodyLarge = defaults.bodyLarge.copy(letterSpacing = 0.sp),
    bodyMedium = defaults.bodyMedium.copy(letterSpacing = 0.sp),
    bodySmall = defaults.bodySmall.copy(letterSpacing = 0.sp),
    labelLarge = defaults.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    labelMedium = defaults.labelMedium.copy(letterSpacing = 0.1.sp)
)
