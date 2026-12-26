package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Primary Medical Teal Palette
val TealPrimary = Color(0xFF168F83) // Deep Teal from brand logo
val TealPrimaryContainer = Color(0xFFE0F2F1)
val TealOnPrimaryContainer = Color(0xFF00382E)
val TealDark = Color(0xFF0D665D)

// Secondary Deep Navy Palette
val NavySecondary = Color(0xFF17324D) // Navy Blue from brand logo
val NavySecondaryContainer = Color(0xFFE8EEF5)
val NavyOnSecondaryContainer = Color(0xFF041220)

// Brand Logo Colors
val BrandTeal = Color(0xFF168F83)
val BrandNavy = Color(0xFF17324D)

// Accent and Feedback
val SageAccent = Color(0xFF2E7D32)
val SkyAccent = Color(0xFF0284C7)
val AmberAlert = Color(0xFFD97706)
val RoseAlert = Color(0xFFDC2626)

// Neutral Backgrounds and Surfaces
val CleanBackground = Color(0xFFF8FAFC)
val CardSurface = Color(0xFFFFFFFF)
val SurfaceVariantLight = Color(0xFFF1F5F9)
val LightTextPrimary = Color(0xFF0F172A)
val LightTextSecondary = Color(0xFF475569)
val TextTertiary = Color(0xFF94A3B8)
val BorderSubtle = Color(0xFFE2E8F0)

// Dark Palette
val TealDarkPrimary = Color(0xFF80CBC4)
val TealDarkContainer = Color(0xFF004D40)
val DarkBackground = Color(0xFF0B1318)
val DarkSurface = Color(0xFF131F27)
val DarkSurfaceVariant = Color(0xFF1E2D37)
val DarkTextPrimary = Color(0xFFF1F5F9)
val DarkTextSecondary = Color(0xFF94A3B8)

// Responsive theme colors for Composables (prevents dark-on-dark or white-on-white text issues in Light and Dark modes)
val TextPrimary: Color
  @Composable
  get() = MaterialTheme.colorScheme.onSurface

val TextSecondary: Color
  @Composable
  get() = MaterialTheme.colorScheme.onSurfaceVariant

val NavyDarkText: Color
  @Composable
  get() = MaterialTheme.colorScheme.onSurface

val SlateMutedText: Color
  @Composable
  get() = MaterialTheme.colorScheme.onSurfaceVariant
