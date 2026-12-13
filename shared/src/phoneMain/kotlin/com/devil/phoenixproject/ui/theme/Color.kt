package com.devil.phoenixproject.ui.theme

import androidx.compose.ui.graphics.Color

// Cool neutrals for content, blue for actions. Warm accents remain available for data.
internal val ActionBlueLight = Color(0xFF1851D6)
private val ActionBlueDark = Color(0xFF90BBFF)
internal val SecondaryLight = Color(0xFF405475)
private val SecondaryDark = Color(0xFFBCCAE3)

// Milestones and badges
val FlameOrange = Color(0xFFFF6B00) // Core flame orange
val FlameYellow = Color(0xFFFFAB00) // Inner flame yellow
val FlameRed = Color(0xFFE64A19) // Outer flame red-orange

// The cool accent picks out completed segments on the dial.
internal val AshBlueLight = Color(0xFF00745D)
internal val AshBlueDark = Color(0xFF6CE4C9)

// --- SLATE NEUTRALS (Tinted Blue-Grey) ---
// 2025 Trend: Tinted neutrals instead of pure grey
internal val Slate950 = Color(0xFF090F1A)
val Slate900 = Color(0xFF111D35)
internal val Slate800 = Color(0xFF222F43)
internal val Slate700 = Color(0xFF475672)
internal val Slate400 = Color(0xFF7686A3)
internal val Slate200 = Color(0xFFD6E0EF)
val Slate50 = Color(0xFFF8FAFC) // Light mode background

// --- BRAND ACCENT ---
val ForgeGreen = Color(0xFF10B981) // Phoenix Forge Green — brand success/calibration tint

// --- SIGNAL COLORS (Status) ---

internal val SignalSuccess = Color(0xFF59E4BD) // Green
internal val SignalError = Color(0xFFFF8790)
internal val SignalErrorLight = Color(0xFFB91C1C) // Red (light mode, >= 4.5:1 on white/slate)
internal val SignalWarning = Color(0xFFF59E0B) // Amber

// --- MATERIAL 3 DARK MODE TOKENS ---
internal val Primary80 = ActionBlueDark
internal val Primary20 = Color(0xFF062456)
internal val PrimaryContainerDark = Color(0xFF1B366A)
internal val OnPrimaryContainerDark = Color(0xFFDEEBFF)

internal val Secondary80 = SecondaryDark
internal val Secondary20 = Color(0xFF17263D)
internal val SecondaryContainerDark = Color(0xFF2A374E)
internal val OnSecondaryContainerDark = Color(0xFFDCE7FA)

internal val Tertiary80 = AshBlueDark
internal val Tertiary20 = Color(0xFF003546)

internal val ErrorContainerDark = Color(0xFF7F1D1D)
internal val OnErrorContainerDark = Color(0xFFFECACA)

// --- MATERIAL 3 LIGHT MODE TOKENS ---
internal val PrimaryContainerLight = Color(0xFFE1EBFF)
internal val OnPrimaryContainerLight = Color(0xFF0E397C)
internal val SecondaryContainerLight = Color(0xFFE6EDF7)
internal val TertiaryContainerLight = Color(0xFFD7F8ED)
internal val ErrorContainerLight = Color(0xFFFEE2E2)
internal val OnErrorContainerLight = Color(0xFF7F1D1D)

// --- SURFACE CONTAINERS (Dark Mode) ---
// Using Slate scale for depth without opacity hacks
internal val SurfaceDimDark = Slate950
internal val SurfaceContainerDark = Color(0xFF141E2F)
internal val SurfaceContainerHighDark = Slate800
internal val SurfaceContainerHighestDark = Color(0xFF29374D)
internal val OnSurfaceDark = Color(0xFFF4F7FF)
internal val OnSurfaceVariantDark = Color(0xFFB3C3DC)

// --- SURFACE CONTAINERS (Light Mode) ---
internal val SurfaceDimLight = Color(0xFFCBD5E1)
internal val SurfaceBrightLight = Color.White
internal val SurfaceContainerLowestLight = Color(0xFFF2F5FB)
internal val SurfaceContainerLowLight = Color(0xFFF8FAFF)
internal val SurfaceContainerLight = Color(0xFFFFFFFF)
internal val SurfaceContainerHighLight = Color(0xFFEAF0FC)
internal val SurfaceContainerHighestLight = Color(0xFFE0E9F7)
