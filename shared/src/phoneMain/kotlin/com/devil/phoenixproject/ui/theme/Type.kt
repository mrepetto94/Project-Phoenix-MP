package com.devil.phoenixproject.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Typography using system font - Material 3 Expressive (Larger, Bolder)
val Typography = Typography(
    // Display styles (large headers) - Expressive: Larger and bolder
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 64.sp, // Expressive: Increased from 57sp
        lineHeight = 72.sp, // Expressive: Increased from 64sp
        letterSpacing = (-2.2).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 50.sp, // Expressive: Increased from 45sp
        lineHeight = 58.sp, // Expressive: Increased from 52sp
        letterSpacing = (-1.5).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 40.sp,
        lineHeight = 48.sp,
    ),

    // Headline styles (screen titles) - Expressive: Larger and bolder
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold, // Expressive: Changed from SemiBold to Bold
        fontSize = 34.sp,
        lineHeight = 41.sp,
        letterSpacing = (-1.1).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold, // Expressive: Changed from SemiBold to Bold
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.86).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold, // Expressive: Changed from SemiBold to Bold
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.65).sp,
    ),

    // Title styles (card headers, section titles) - Expressive: Larger
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold, // Expressive: Changed from SemiBold to Bold
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.42).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.32).sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.2).sp,
    ),

    // Body styles (content text) - Headings always outweigh body copy
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        letterSpacing = 0.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
    ),

    // Label styles (buttons, tabs, form labels)
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.06.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.03.sp,
    ),
)

/**
 * Large workout counter style — used for timed exercise and rep-count displays.
 * Defined as a top-level token so all HUD countdown widgets stay in sync.
 * Derives from Typography.displayLarge so scale changes propagate automatically.
 * Note: PlatformTextStyle (includeFontPadding) is android-only and cannot be
 * used in commonMain; apply it at the call site in androidMain if needed.
 */
val workoutCounterStyle = Typography.displayLarge.copy(fontSize = 120.sp, fontWeight = FontWeight.Black, lineHeight = 128.sp)

/**
 * All-caps section header label styles.
 * Combines the base label style with 1sp letter-spacing for the wide-track
 * all-caps look used in SetReadyScreen and RoutineOverviewScreen section headers.
 * Use these instead of inline `.copy(letterSpacing = 1.sp)` so the treatment
 * stays in sync across screens.
 */
val labelAllCaps = Typography.labelLarge.copy(letterSpacing = 1.sp)
val labelSmallAllCaps = Typography.labelSmall.copy(letterSpacing = 1.sp)
