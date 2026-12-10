package com.careerpilot.app

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
internal data class CpExtendedColors(
    val cardSurface: Color,
    val cardBorder: Color,
    val subtleSurface: Color,
    val heroStart: Color,
    val heroEnd: Color,
    val heroAccent: Color,
    val heroOnSurface: Color,
    val heroMuted: Color,
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val aiAccent: Color,
    val aiAccentContainer: Color,
    val onAiAccentContainer: Color,
)

private val LightCpColors = CpExtendedColors(
    cardSurface = Color(0xFFFFFFFF),
    cardBorder = Color(0xFFE5EAF2),
    subtleSurface = Color(0xFFF1F5F9),
    heroStart = Color(0xFF0F172A),
    heroEnd = Color(0xFF1E293B),
    heroAccent = Color(0xFF3B82F6),
    heroOnSurface = Color(0xFFF8FAFC),
    heroMuted = Color(0xFF94A3B8),
    success = Color(0xFF059669),
    successContainer = Color(0xFFECFDF5),
    onSuccessContainer = Color(0xFF065F46),
    warning = Color(0xFFD97706),
    warningContainer = Color(0xFFFFFBEB),
    onWarningContainer = Color(0xFF92400E),
    aiAccent = Color(0xFF4F46E5),
    aiAccentContainer = Color(0xFFEEF2FF),
    onAiAccentContainer = Color(0xFF3730A3),
)

private val DarkCpColors = CpExtendedColors(
    cardSurface = Color(0xFF131A2A),
    cardBorder = Color(0xFF1E293B),
    subtleSurface = Color(0xFF1B2438),
    heroStart = Color(0xFF0F172A),
    heroEnd = Color(0xFF17223B),
    heroAccent = Color(0xFF60A5FA),
    heroOnSurface = Color(0xFFF8FAFC),
    heroMuted = Color(0xFF94A3B8),
    success = Color(0xFF34D399),
    successContainer = Color(0xFF064E3B),
    onSuccessContainer = Color(0xFFA7F3D0),
    warning = Color(0xFFFBBF24),
    warningContainer = Color(0xFF451A03),
    onWarningContainer = Color(0xFFFDE68A),
    aiAccent = Color(0xFF818CF8),
    aiAccentContainer = Color(0xFF1E1B4B),
    onAiAccentContainer = Color(0xFFC7D2FE),
)

internal val LocalCpColors = staticCompositionLocalOf { LightCpColors }

internal object CpTheme {
    val colors: CpExtendedColors
        @Composable get() = LocalCpColors.current
}

private val CareerPilotLightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E40AF),
    secondary = Color(0xFF4F46E5),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEEF2FF),
    onSecondaryContainer = Color(0xFF3730A3),
    tertiary = Color(0xFF059669),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFECFDF5),
    onTertiaryContainer = Color(0xFF065F46),
    background = Color(0xFFF6F8FC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE5EAF2),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEF2F2),
    onErrorContainer = Color(0xFF991B1B),
)

private val CareerPilotDarkColors = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF0B1120),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF818CF8),
    onSecondary = Color(0xFF0B1120),
    secondaryContainer = Color(0xFF1E1B4B),
    onSecondaryContainer = Color(0xFFC7D2FE),
    tertiary = Color(0xFF34D399),
    onTertiary = Color(0xFF052E16),
    tertiaryContainer = Color(0xFF064E3B),
    onTertiaryContainer = Color(0xFFA7F3D0),
    background = Color(0xFF0B0F19),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF131A2A),
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF1B2438),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF1E293B),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF450A0A),
    onErrorContainer = Color(0xFFFECACA),
)

private val CareerPilotTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontSize = 23.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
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
        letterSpacing = 0.2.sp,
    ),
)

private val CareerPilotShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

@Composable
internal fun CareerPilotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) CareerPilotDarkColors else CareerPilotLightColors
    val extended = if (darkTheme) DarkCpColors else LightCpColors
    CompositionLocalProvider(LocalCpColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CareerPilotTypography,
            shapes = CareerPilotShapes,
            content = content,
        )
    }
}

@Composable
internal fun SurfaceCard(
    modifier: Modifier = Modifier,
    containerColor: Color = CpTheme.colors.cardSurface,
    borderColor: Color = CpTheme.colors.cardBorder,
    cornerRadius: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(content = content)
    }
}

@Composable
internal fun HeroBannerCard(
    modifier: Modifier = Modifier,
    @DrawableRes backgroundDrawableRes: Int? = R.drawable.cp_hero_bg,
    content: @Composable BoxScope.() -> Unit,
) {
    val cp = CpTheme.colors
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(cp.heroStart, cp.heroEnd),
                    start = Offset.Zero,
                    end = Offset(900f, 650f),
                ),
            ),
    ) {
        if (backgroundDrawableRes != null) {
            Image(
                painter = painterResource(backgroundDrawableRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.30f,
                modifier = Modifier.matchParentSize(),
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                cp.heroStart.copy(alpha = 0.88f),
                                cp.heroEnd.copy(alpha = 0.50f),
                            ),
                        ),
                    ),
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            cp.heroAccent.copy(alpha = 0.22f),
                            Color.Transparent,
                        ),
                        center = Offset(820f, 80f),
                        radius = 640f,
                    ),
                ),
        )
        Surface(
            color = Color.Transparent,
            contentColor = cp.heroOnSurface,
            shape = shape,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        ) {
            Box(modifier = Modifier.padding(18.dp), content = content)
        }
    }
}

@Composable
internal fun BrandLogoMark(
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
) {
    val radius = size * 0.28f
    Image(
        painter = painterResource(R.drawable.cp_brand_mark),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(radius)),
    )
}

@DrawableRes
internal fun roleCoverDrawableRes(roleIdOrName: String): Int {
    val normalized = roleIdOrName.lowercase()
    return if ("eval" in normalized || "评测" in normalized) {
        R.drawable.cp_role_llmeval
    } else {
        R.drawable.cp_role_aipm
    }
}
