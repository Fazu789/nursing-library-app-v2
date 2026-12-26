package com.example

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppPreferences
import com.example.data.AppThemeMode
import com.example.ui.NursingViewModel
import com.example.ui.screens.ProfileScreen
import com.example.ui.theme.CleanBackground
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.CardSurface
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeModeRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    AppPreferences.resetAllForTesting(context)
  }

  @Test
  fun `new user defaults to System Default theme`() {
    assertEquals(AppThemeMode.SYSTEM, AppPreferences.themeMode.value)
  }

  @Test
  fun `existing user saved Light and Dark preferences are preserved on startup`() {
    val prefs = context.getSharedPreferences("nursing_library_prefs", Context.MODE_PRIVATE)

    // Existing user who previously selected LIGHT
    prefs.edit().putString("app_theme_mode", "LIGHT").commit()
    AppPreferences.simulateProcessRestartForTesting(context)
    assertEquals(AppThemeMode.LIGHT, AppPreferences.themeMode.value)

    // Existing user who previously selected DARK
    prefs.edit().putString("app_theme_mode", "DARK").commit()
    AppPreferences.simulateProcessRestartForTesting(context)
    assertEquals(AppThemeMode.DARK, AppPreferences.themeMode.value)

    // Unrecognized legacy or corrupt preference safely falls back to SYSTEM
    prefs.edit().putString("app_theme_mode", "UNKNOWN_LEGACY").commit()
    AppPreferences.simulateProcessRestartForTesting(context)
    assertEquals(AppThemeMode.SYSTEM, AppPreferences.themeMode.value)
  }

  @Test
  fun `resolveDarkTheme maps all three modes accurately for system light and system dark`() {
    assertFalse(AppThemeMode.SYSTEM.resolveDarkTheme(isSystemInDarkTheme = false))
    assertTrue(AppThemeMode.SYSTEM.resolveDarkTheme(isSystemInDarkTheme = true))

    assertFalse(AppThemeMode.LIGHT.resolveDarkTheme(isSystemInDarkTheme = false))
    assertFalse(AppThemeMode.LIGHT.resolveDarkTheme(isSystemInDarkTheme = true))

    assertTrue(AppThemeMode.DARK.resolveDarkTheme(isSystemInDarkTheme = false))
    assertTrue(AppThemeMode.DARK.resolveDarkTheme(isSystemInDarkTheme = true))
  }

  @Test
  fun `selected theme persists across app restarts for System Default, Light, and Dark`() {
    AppPreferences.setThemeMode(AppThemeMode.DARK)
    AppPreferences.simulateProcessRestartForTesting(context)
    assertEquals(AppThemeMode.DARK, AppPreferences.themeMode.value)

    AppPreferences.setThemeMode(AppThemeMode.LIGHT)
    AppPreferences.simulateProcessRestartForTesting(context)
    assertEquals(AppThemeMode.LIGHT, AppPreferences.themeMode.value)

    AppPreferences.setThemeMode(AppThemeMode.SYSTEM)
    AppPreferences.simulateProcessRestartForTesting(context)
    assertEquals(AppThemeMode.SYSTEM, AppPreferences.themeMode.value)
  }

  @Test
  fun `System Default automatically reacts when Android system theme switches between light and dark`() {
    val systemDarkState = mutableStateOf(false)
    val themeModeState = mutableStateOf(AppThemeMode.SYSTEM)
    var observedScreenBg: Color = Color.Unspecified
    var observedDialogSurface: Color = Color.Unspecified
    var observedNavBarSurface: Color = Color.Unspecified

    composeTestRule.setContent {
      val baseConfig = LocalConfiguration.current
      val overrideConfig = Configuration(baseConfig).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
          if (systemDarkState.value) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
      }
      CompositionLocalProvider(LocalConfiguration provides overrideConfig) {
        MyApplicationTheme(themeMode = themeModeState.value) {
          observedScreenBg = MaterialTheme.colorScheme.background
          Column {
            NavigationBar(
              containerColor = MaterialTheme.colorScheme.surface,
              modifier = Modifier.testTag("theme_test_nav_bar")
            ) {
              observedNavBarSurface = MaterialTheme.colorScheme.surface
              NavigationBarItem(
                selected = true,
                onClick = {},
                icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                label = { Text("Home") }
              )
            }
            AlertDialog(
              onDismissRequest = {},
              title = {
                observedDialogSurface = MaterialTheme.colorScheme.surface
                Text("Theme Check Dialog")
              },
              text = { Text("Verifying consistent theme colors") },
              confirmButton = {
                TextButton(onClick = {}) { Text("OK") }
              }
            )
          }
        }
      }
    }

    // 1. System Default + System Light -> Light theme everywhere
    composeTestRule.waitForIdle()
    assertEquals(CleanBackground, observedScreenBg)
    assertEquals(CardSurface, observedNavBarSurface)
    assertEquals(CardSurface, observedDialogSurface)

    // 2. System switches to Dark -> System Default updates automatically to Dark theme everywhere
    systemDarkState.value = true
    composeTestRule.waitForIdle()
    assertEquals(DarkBackground, observedScreenBg)
    assertEquals(DarkSurface, observedNavBarSurface)
    assertEquals(DarkSurface, observedDialogSurface)

    // 3. Explicit Light overrides System Dark
    themeModeState.value = AppThemeMode.LIGHT
    composeTestRule.waitForIdle()
    assertEquals(CleanBackground, observedScreenBg)
    assertEquals(CardSurface, observedNavBarSurface)
    assertEquals(CardSurface, observedDialogSurface)

    // 4. Explicit Dark overrides System Light
    systemDarkState.value = false
    themeModeState.value = AppThemeMode.DARK
    composeTestRule.waitForIdle()
    assertEquals(DarkBackground, observedScreenBg)
    assertEquals(DarkSurface, observedNavBarSurface)
    assertEquals(DarkSurface, observedDialogSurface)

    // 5. Returning to System Default while System is Light switches back to Light
    themeModeState.value = AppThemeMode.SYSTEM
    composeTestRule.waitForIdle()
    assertEquals(CleanBackground, observedScreenBg)
    assertEquals(CardSurface, observedNavBarSurface)
    assertEquals(CardSurface, observedDialogSurface)
  }

  @Test
  fun `ProfileScreen renders all three theme chips and switches and persists selections`() {
    val viewModel = NursingViewModel()
    val systemDarkState = mutableStateOf(false)
    var observedBackground: Color = Color.Unspecified

    composeTestRule.setContent {
      val mode by viewModel.themeMode.collectAsState()
      val baseConfig = LocalConfiguration.current
      val overrideConfig = Configuration(baseConfig).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
          if (systemDarkState.value) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
      }
      CompositionLocalProvider(LocalConfiguration provides overrideConfig) {
        MyApplicationTheme(themeMode = mode) {
          observedBackground = MaterialTheme.colorScheme.background
          ProfileScreen(
            viewModel = viewModel,
            onOpenBook = {},
            onOpenAdmin = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()

    // Default for new user is System Default
    composeTestRule.onNodeWithTag("profile_lazy_column")
      .performScrollToNode(hasTestTag("theme_system_default_chip"))
    composeTestRule.onNodeWithTag("theme_system_default_chip")
      .assertIsDisplayed()
      .assertIsSelected()
    composeTestRule.onNodeWithTag("profile_lazy_column")
      .performScrollToNode(hasTestTag("theme_dark_mode_chip"))
    composeTestRule.onNodeWithTag("theme_light_mode_chip")
      .assertIsDisplayed()
      .assertIsNotSelected()
    composeTestRule.onNodeWithTag("theme_dark_mode_chip")
      .assertIsDisplayed()
      .assertIsNotSelected()
    composeTestRule.onNodeWithTag("theme_system_status_hint").assertIsDisplayed()
    composeTestRule.onNodeWithText("Following device theme (Light)").assertIsDisplayed()
    assertEquals(CleanBackground, observedBackground)

    // System changes to Dark -> status hint and theme update automatically
    systemDarkState.value = true
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Following device theme (Dark)").assertIsDisplayed()
    assertEquals(DarkBackground, observedBackground)

    // User taps Light -> overrides system Dark and persists
    composeTestRule.onNodeWithTag("theme_light_mode_chip").performClick()
    composeTestRule.waitForIdle()
    assertEquals(AppThemeMode.LIGHT, AppPreferences.themeMode.value)
    composeTestRule.onNodeWithTag("theme_light_mode_chip").assertIsSelected()
    composeTestRule.onNodeWithTag("theme_system_default_chip").assertIsNotSelected()
    assertEquals(CleanBackground, observedBackground)

    // User taps Dark -> forces Dark and persists
    composeTestRule.onNodeWithTag("theme_dark_mode_chip").performClick()
    composeTestRule.waitForIdle()
    assertEquals(AppThemeMode.DARK, AppPreferences.themeMode.value)
    composeTestRule.onNodeWithTag("theme_dark_mode_chip").assertIsSelected()
    assertEquals(DarkBackground, observedBackground)

    // User taps System Default again -> follows system Dark and persists across restart
    composeTestRule.onNodeWithTag("theme_system_default_chip").performClick()
    composeTestRule.waitForIdle()
    assertEquals(AppThemeMode.SYSTEM, AppPreferences.themeMode.value)
    composeTestRule.onNodeWithTag("theme_system_default_chip").assertIsSelected()
    assertEquals(DarkBackground, observedBackground)

    AppPreferences.simulateProcessRestartForTesting(context)
    assertEquals(AppThemeMode.SYSTEM, AppPreferences.themeMode.value)
  }
}
