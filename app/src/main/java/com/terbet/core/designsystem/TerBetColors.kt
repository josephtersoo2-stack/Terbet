package com.terbet.core.designsystem

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Obsidian Dark Palette (Default)
val ObsidianBackground = Color(0xFF0B0F14)
val ObsidianSurface = Color(0xFF131A22)
val ObsidianSurfaceVariant = Color(0xFF1A232E)
val ObsidianBorder = Color(0xFF24303F)
val ObsidianEmerald = Color(0xFF10B981)
val ObsidianEmeraldDim = Color(0xFF065F46)
val ObsidianEmeraldGlow = Color(0x2610B981)
val ObsidianTextPrimary = Color(0xFFF8FAFC)
val ObsidianTextSecondary = Color(0xFF94A3B8)
val ObsidianWarning = Color(0xFFF59E0B)
val ObsidianWarningBg = Color(0x26F59E0B)
val ObsidianDanger = Color(0xFFEF4444)
val ObsidianDangerBg = Color(0x26EF4444)

// Daylight Light Palette
val DaylightBackground = Color(0xFFF6F8F7)
val DaylightSurface = Color(0xFFFFFFFF)
val DaylightSurfaceVariant = Color(0xFFF1F5F9)
val DaylightBorder = Color(0xFFE2E8F0)
val DaylightEmerald = Color(0xFF047857)
val DaylightEmeraldPill = Color(0xFFECFDF5)
val DaylightTextPrimary = Color(0xFF0F172A)
val DaylightTextSecondary = Color(0xFF64748B)
val DaylightWarning = Color(0xFFB45309)
val DaylightWarningBg = Color(0xFFFEF3C7)
val DaylightDanger = Color(0xFFDC2626)
val DaylightDangerBg = Color(0xFFFEE2E2)

// OLED Blackout Palette (Always Dark regardless of theme)
val OledPureBlack = Color(0xFF000000)
val OledMutedSlate = Color(0xFF475569)
val OledMutedEmerald = Color(0xFF065F46)
val OledEmergencyRed = Color(0xFF991B1B)

@Immutable
data class TerBetExtendedColors(
    val borderSubtle: Color,
    val surfaceInput: Color,
    val profitEmerald: Color,
    val profitPillBg: Color,
    val warningAmber: Color,
    val warningPillBg: Color,
    val dangerCrimson: Color,
    val dangerPillBg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val navBarBg: Color,
    val isDark: Boolean
)

val DarkExtendedColors = TerBetExtendedColors(
    borderSubtle = ObsidianBorder,
    surfaceInput = ObsidianSurfaceVariant,
    profitEmerald = ObsidianEmerald,
    profitPillBg = ObsidianEmeraldGlow,
    warningAmber = ObsidianWarning,
    warningPillBg = ObsidianWarningBg,
    dangerCrimson = ObsidianDanger,
    dangerPillBg = ObsidianDangerBg,
    textPrimary = ObsidianTextPrimary,
    textSecondary = ObsidianTextSecondary,
    navBarBg = Color(0xFF0D131A),
    isDark = true
)

val LightExtendedColors = TerBetExtendedColors(
    borderSubtle = DaylightBorder,
    surfaceInput = DaylightSurfaceVariant,
    profitEmerald = DaylightEmerald,
    profitPillBg = DaylightEmeraldPill,
    warningAmber = DaylightWarning,
    warningPillBg = DaylightWarningBg,
    dangerCrimson = DaylightDanger,
    dangerPillBg = DaylightDangerBg,
    textPrimary = DaylightTextPrimary,
    textSecondary = DaylightTextSecondary,
    navBarBg = Color(0xFFFFFFFF),
    isDark = false
)

val LocalTerBetColors = staticCompositionLocalOf { DarkExtendedColors }

val TerBetDarkColorScheme = darkColorScheme(
    primary = ObsidianEmerald,
    onPrimary = Color(0xFF04261B),
    primaryContainer = ObsidianEmeraldDim,
    onPrimaryContainer = ObsidianTextPrimary,
    secondary = Color(0xFF38BDF8),
    onSecondary = ObsidianBackground,
    background = ObsidianBackground,
    onBackground = ObsidianTextPrimary,
    surface = ObsidianSurface,
    onSurface = ObsidianTextPrimary,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = ObsidianTextSecondary,
    outline = ObsidianBorder,
    error = ObsidianDanger,
    onError = Color.White
)

val TerBetLightColorScheme = lightColorScheme(
    primary = DaylightEmerald,
    onPrimary = Color.White,
    primaryContainer = DaylightEmeraldPill,
    onPrimaryContainer = DaylightEmerald,
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    background = DaylightBackground,
    onBackground = DaylightTextPrimary,
    surface = DaylightSurface,
    onSurface = DaylightTextPrimary,
    surfaceVariant = DaylightSurfaceVariant,
    onSurfaceVariant = DaylightTextSecondary,
    outline = DaylightBorder,
    error = DaylightDanger,
    onError = Color.White
)
