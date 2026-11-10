package app.lumen.assistant.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp

object LumenMotion {
    /** Calm, slightly bouncy: used for every layout/position change. */
    fun <T> gentle() = spring<T>(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)

    val offsetSpring = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow, visibilityThreshold = IntOffset(1, 1))
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
}

object LumenPalette {
    val Listening = listOf(Color(0xFF7C8CFF), Color(0xFF4FD1C5), Color(0xFFA78BFA))
    val Thinking = listOf(Color(0xFFA78BFA), Color(0xFF60A5FA), Color(0xFFF472B6))
    val Speaking = listOf(Color(0xFF4FD1C5), Color(0xFF7C8CFF), Color(0xFFFBBF77))
    val Idle = listOf(Color(0xFF8B93B8), Color(0xFF6C7593), Color(0xFF9AA3C7))
}

private val LumenType = Typography().let { base ->
    base.copy(
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Normal, lineHeight = 32.sp),
        titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 29.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
        bodyLarge = base.bodyLarge.copy(lineHeight = 24.sp),
    )
}

@Composable
fun LumenTheme(forceDark: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = forceDark || isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context),
        typography = LumenType,
        content = content,
    )
}
