package com.devil.phoenixproject.ui.theme

import androidx.compose.ui.graphics.Color

// Cool neutrals for content, blue for actions. Warm accents remain available for data.
internal val ActionBlueLight = Color(0xFF1B59CB)
private val ActionBlueDark = Color(0xFF86B4FF)
internal val SecondaryLight = Color(0xFF405475)
private val SecondaryDark = Color(0xFFBCCAE3)

// Milestones and badges
val FlameOrange = Color(0xFFFF6B00) // Core flame orange
val FlameYellow = Color(0xFFFFAB00) // Inner flame yellow
val FlameRed = Color(0xFFE64A19) // Outer flame red-orange

// Tertiary: "Cooling Ash" - Used for accents to balance the heat
internal val AshBlueLight = Color(0xFF006684) // Deep teal (light mode)
internal val AshBlueDark = Color(0xFF6ED2FF) // Electric cyan (dark mode)

// --- SLATE NEUTRALS (Tinted Blue-Grey) ---
// 2025 Trend: Tinted neutrals instead of pure grey
internal val Slate950 = Color(0xFF0E1117)
val Slate900 = Color(0xFF151C2C)
internal val Slate800 = Color(0xFF262D38)
internal val Slate700 = Color(0xFF394457)
internal val Slate400 = Color(0xFF8894A7)
internal val Slate200 = Color(0xFFDFE5EF)
val Slate50 = Color(0xFFF8FAFC) // Light mode background

// --- BRAND ACCENT ---
val ForgeGreen = Color(0xFF10B981) // Phoenix Forge Green — brand success/calibration tint

// --- SIGNAL COLORS (Status) ---

internal val SignalSuccess = Color(0xFF22C55E) // Green
internal val SignalError = Color(0xFFFF8790)
internal val SignalErrorLight = Color(0xFFB91C1C) // Red (light mode, >= 4.5:1 on white/slate)
internal val SignalWarning = Color(0xFFF59E0B) // Amber

// --- MATERIAL 3 DARK MODE TOKENS ---
internal val Primary80 = ActionBlueDark
internal val Primary20 = Color(0xFF062456)
internal val PrimaryContainerDark = Color(0xFF193761)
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
internal val PrimaryContainerLight = Color(0xFFE0ECFF)
internal val OnPrimaryContainerLight = Color(0xFF0E397C)
internal val SecondaryContainerLight = Color(0xFFE6EDF7)
internal val TertiaryContainerLight = Color(0xFFDFF4FC)
internal val ErrorContainerLight = Color(0xFFFEE2E2)
internal val OnErrorContainerLight = Color(0xFF7F1D1D)

// --- SURFACE CONTAINERS (Dark Mode) ---
// Using Slate scale for depth without opacity hacks
internal val SurfaceDimDark = Slate950
internal val SurfaceContainerDark = Color(0xFF1B202A)
internal val SurfaceContainerHighDark = Slate800
internal val SurfaceContainerHighestDark = Color(0xFF303846)
internal val OnSurfaceDark = Color(0xFFF4F6FC)
internal val OnSurfaceVariantDark = Color(0xFFB4BED0)

// --- SURFACE CONTAINERS (Light Mode) ---
internal val SurfaceDimLight = Color(0xFFCBD5E1)
internal val SurfaceBrightLight = Color.White
internal val SurfaceContainerLowestLight = Color(0xFFF1F4F9)
internal val SurfaceContainerLowLight = Color(0xFFF8FAFC)
internal val SurfaceContainerLight = Color(0xFFFFFFFF)
internal val SurfaceContainerHighLight = Color(0xFFE9EEF6)
internal val SurfaceContainerHighestLight = Color(0xFFE1E9F4)
