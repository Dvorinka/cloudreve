package org.cloudreve.android.ui.theme

import android.app.Activity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import org.cloudreve.android.R

// The web explorer's darker content well and lighter navigation surfaces,
// with separate surface levels for Android menus, controls, and sheets.
private val LightColors = lightColorScheme(
    primary = Color(0xFF0869C7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E6FF),
    onPrimaryContainer = Color(0xFF002054),
    secondary = Color(0xFF0284C7),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5E6FA),
    onSecondaryContainer = Color(0xFF0C2D52),
    tertiary = Color(0xFF02C0FA),
    onTertiary = Color(0xFF003547),
    tertiaryContainer = Color(0xFFCFF2FE),
    onTertiaryContainer = Color(0xFF073647),
    background = Color(0xFFF1F5FA),
    onBackground = Color(0xFF151922),
    surface = Color(0xFFF1F5FA),
    onSurface = Color(0xFF151922),
    surfaceVariant = Color(0xFFE4EAF2),
    onSurfaceVariant = Color(0xFF5A6475),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEEF2F7),
    surfaceContainerHighest = Color(0xFFE4EAF2),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    inverseSurface = Color(0xFF232D39),
    inverseOnSurface = Color(0xFFEEF1F6),
    inversePrimary = Color(0xFF98D1FF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF98D1FF),
    onPrimary = Color(0xFF0A1A33),
    primaryContainer = Color(0xFF13366B),
    onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF062A3A),
    secondaryContainer = Color(0xFF1B3452),
    onSecondaryContainer = Color(0xFFD6E6FF),
    tertiary = Color(0xFF22D3EE),
    onTertiary = Color(0xFF062A33),
    tertiaryContainer = Color(0xFF0E4554),
    onTertiaryContainer = Color(0xFFB8F2FF),
    background = Color(0xFF12161D),
    onBackground = Color(0xFFEEF1F6),
    surface = Color(0xFF12161D),
    onSurface = Color(0xFFEEF1F6),
    surfaceVariant = Color(0xFF303A47),
    onSurfaceVariant = Color(0xFFB1BECE),
    surfaceContainerLowest = Color(0xFF10141A),
    surfaceContainerLow = Color(0xFF171D25),
    surfaceContainer = Color(0xFF1B222C),
    surfaceContainerHigh = Color(0xFF232D39),
    surfaceContainerHighest = Color(0xFF303A47),
    outline = Color(0xFF353B48),
    outlineVariant = Color(0xFF303946),
    error = Color(0xFFF87171),
    onError = Color(0xFF3B0A0A),
    errorContainer = Color(0xFF5C1A1A),
    onErrorContainer = Color(0xFFFEE2E2),
    inverseSurface = Color(0xFFEEF1F6),
    inverseOnSurface = Color(0xFF151922),
    inversePrimary = Color(0xFF0869C7),
)

object CloudrevePalette {
    val SuccessLight = Color(0xFF16A34A)
    val SuccessDark = Color(0xFF34D399)
    val WarningLight = Color(0xFFD97706)
    val WarningDark = Color(0xFFFBBF24)
    val LanLight = Color(0xFF0284C7)
    val LanDark = Color(0xFF38BDF8)

    @Composable
    fun success(): Color = if (isSystemInDarkTheme()) SuccessDark else SuccessLight

    @Composable
    fun warning(): Color = if (isSystemInDarkTheme()) WarningDark else WarningLight

    @Composable
    fun lan(): Color = if (isSystemInDarkTheme()) LanDark else LanLight
}

private val CloudreveTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 28.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 19.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
    ),
)

/**
 * Shared bordered card container matching the desktop/web calm slate aesthetic.
 */
@Composable
fun CloudreveCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val border = BorderStroke(1.dp, borderColor)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = containerColor,
            border = border,
            modifier = modifier,
            content = content,
        )
    } else {
        Surface(
            shape = shape,
            color = containerColor,
            border = border,
            modifier = modifier,
            content = content,
        )
    }
}

@Composable
fun CloudreveMark(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.cloudreve_mark), contentDescription = null, modifier = modifier)
}

@Composable
fun CloudreveTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) DarkColors else LightColors
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            (view.context as? Activity)?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = CloudreveTypography,
        content = content,
    )
}
