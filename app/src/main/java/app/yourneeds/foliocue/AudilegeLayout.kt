package app.yourneeds.foliocue

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object AudilegeLayout {
    val pageInset = 20.dp
    val contentWidth = 640.dp
    val shelfWidth = 1040.dp
    val compactInset = 16.dp
    val gutter = 12.dp
    val coverShape = RoundedCornerShape(10.dp)
    val controlShape = RoundedCornerShape(14.dp)
    val cardShape = RoundedCornerShape(20.dp)

    val shapes = Shapes(small = coverShape, medium = controlShape, large = cardShape)
    val typography = Typography().let { base ->
        base.copy(
            titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.35).sp),
            titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            labelMedium = base.labelMedium.copy(letterSpacing = 0.1.sp),
        )
    }
}
