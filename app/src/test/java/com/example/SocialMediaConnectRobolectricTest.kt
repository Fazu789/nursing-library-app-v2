package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.NursingRepository
import com.example.data.model.UserRole
import com.example.data.social.SocialMediaConfig
import com.example.data.social.SocialMediaLinkHelper
import com.example.data.social.SocialMediaPlatform
import com.example.data.social.SocialMediaRemoteDataSource
import com.example.data.social.SocialMediaRepository
import com.example.data.social.SocialMediaUrlValidator
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.TeacherDashboardScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SocialMediaConnectRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  private class FakeSocialMediaRemoteDataSource(
    initialConfig: SocialMediaConfig = SocialMediaConfig()
  ) : SocialMediaRemoteDataSource {
    var currentConfig: SocialMediaConfig = initialConfig
    private var listener: ((SocialMediaConfig) -> Unit)? = null
    var saveCallCount: Int = 0

    override suspend fun fetchSocialMediaConfig(): Result<SocialMediaConfig> {
      return Result.success(currentConfig)
    }

    override fun observeSocialMediaConfig(
      onUpdate: (SocialMediaConfig) -> Unit,
      onError: (Throwable) -> Unit
    ): (() -> Unit) {
      listener = onUpdate
      onUpdate(currentConfig)
      return { listener = null }
    }

    override suspend fun saveSocialMediaConfig(
      config: SocialMediaConfig,
      adminUid: String
    ): Result<SocialMediaConfig> {
      saveCallCount++
      currentConfig = config.copy(
        updatedBy = adminUid,
        updatedAtMillis = System.currentTimeMillis()
      )
      listener?.invoke(currentConfig)
      return Result.success(currentConfig)
    }

    fun pushRemoteConfig(config: SocialMediaConfig) {
      currentConfig = config
      listener?.invoke(config)
    }
  }

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
  }

  @Test
  fun `SocialMediaUrlValidator enforces HTTPS and official domains and rejects fake or empty enabled links`() {
    // Default config contains ZERO fake or placeholder links
    val defaultCfg = SocialMediaConfig()
    assertTrue(defaultCfg.instagramUrl.isEmpty())
    assertTrue(defaultCfg.whatsappUrl.isEmpty())
    assertFalse(defaultCfg.hasAnyVisibleLink())

    // Valid official HTTPS links
    assertTrue(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.INSTAGRAM, "https://www.instagram.com/nursing_official", false).isValid)
    assertTrue(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.INSTAGRAM, "https://instagram.com/nursing_official?igsh=abc", false).isValid)
    assertTrue(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.WHATSAPP, "https://whatsapp.com/channel/0029VaTestChannel123", false).isValid)
    assertTrue(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.WHATSAPP, "https://www.whatsapp.com/channel/0029VaTestChannel123", false).isValid)

    // Invalid HTTP, lookalike domains, missing paths, spaces, or credentials must fail
    assertFalse(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.INSTAGRAM, "http://instagram.com/nursing_official", false).isValid)
    assertFalse(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.INSTAGRAM, "https://evil-instagram.com/nursing_official", false).isValid)
    assertFalse(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.INSTAGRAM, "https://instagram.com/", false).isValid)
    assertFalse(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.WHATSAPP, "https://whatsapp.com/send?phone=123", false).isValid)
    assertFalse(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.WHATSAPP, "https://chat.fakewhatsapp.com/channel/123", false).isValid)
    assertFalse(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.WHATSAPP, "https://whatsapp.com/channel/has space", false).isValid)
    assertFalse(SocialMediaUrlValidator.validateUrl(SocialMediaPlatform.WHATSAPP, "https://user@whatsapp.com/channel/123", false).isValid)

    // Enabling an empty link fails config validation
    val enabledEmpty = SocialMediaConfig(instagramUrl = "", instagramEnabled = true)
    assertFalse(SocialMediaUrlValidator.validateConfig(enabledEmpty).isValid)
  }

  @Test
  fun `Connect With Us hides when missing or disabled and updates dynamically on Student Teacher Dashboard and Settings`() {
    val fakeRemote = FakeSocialMediaRemoteDataSource(initialConfig = SocialMediaConfig())
    val socialRepo = SocialMediaRepository(fakeRemote)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    val viewModel = NursingViewModel(repository = repo, socialMediaRepository = socialRepo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        HomeScreen(
          viewModel = viewModel,
          onNavigateToTab = {},
          onOpenBook = {},
          onOpenCategory = {},
          onStartQuiz = {},
          onOpenProcedure = {},
          onOpenSearch = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // When all links are missing/disabled, Connect With Us must be completely hidden
    composeTestRule.onNodeWithTag("home_connect_with_us").assertDoesNotExist()

    // Dynamically push Instagram (enabled) + WhatsApp (disabled) without restarting
    fakeRemote.pushRemoteConfig(
      SocialMediaConfig(
        instagramUrl = "https://www.instagram.com/nursing_test_ig",
        instagramEnabled = true,
        whatsappUrl = "https://whatsapp.com/channel/0029VaDisabledChannel",
        whatsappEnabled = false
      )
    )
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("home_feed_list").performScrollToKey("home_connect_with_us_section")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("home_connect_with_us").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_social_instagram").assertIsDisplayed()
    // Disabled WhatsApp link must stay hidden
    composeTestRule.onNodeWithTag("home_social_whatsapp").assertDoesNotExist()
  }

  @Test
  fun `Settings and TeacherDashboard display active links in Dark theme and hide disabled links`() {
    val activeConfig = SocialMediaConfig(
      instagramUrl = "https://instagram.com/nursing_dark_test",
      instagramEnabled = false,
      whatsappUrl = "https://whatsapp.com/channel/0029VaActiveDark123",
      whatsappEnabled = true
    )
    val fakeRemote = FakeSocialMediaRemoteDataSource(initialConfig = activeConfig)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    val viewModel = NursingViewModel(
      repository = repo,
      socialMediaRepository = SocialMediaRepository(fakeRemote)
    )

    // 1. Settings (ProfileScreen) in Dark Mode
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        ProfileScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onOpenAdmin = {}
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_lazy_column").performScrollToKey("settings_connect_with_us_section")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("settings_connect_with_us").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_social_whatsapp").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_social_instagram").assertDoesNotExist()
  }

  @Test
  fun `TeacherDashboardScreen Curriculum Hub shows Connect With Us when enabled`() {
    val activeConfig = SocialMediaConfig(
      whatsappUrl = "https://whatsapp.com/channel/0029VaFacultyChannel123",
      whatsappEnabled = true
    )
    val fakeRemote = FakeSocialMediaRemoteDataSource(initialConfig = activeConfig)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    val viewModel = NursingViewModel(
      repository = repo,
      socialMediaRepository = SocialMediaRepository(fakeRemote)
    )

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        TeacherDashboardScreen(
          viewModel = viewModel,
          onBack = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("tab_teacher_curriculum").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("teacher_curriculum_list").performScrollToKey("teacher_connect_with_us_section")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("teacher_connect_with_us").assertIsDisplayed()
    composeTestRule.onNodeWithTag("teacher_social_whatsapp").assertIsDisplayed()
    composeTestRule.onNodeWithTag("teacher_social_instagram").assertDoesNotExist()
  }

  @Test
  fun `SocialMediaLinkHelper opens installed native app first and falls back to browser when app is absent`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val shadowApp = shadowOf(app)
    val shadowPm = shadowOf(app.packageManager)
    shadowApp.clearNextStartedActivities()

    val igUrl = "https://www.instagram.com/nursing_official_test"
    val waUrl = "https://whatsapp.com/channel/0029VaOfficialFallback123"

    // 1. Register native Instagram app resolver -> must launch with com.instagram.android package
    val nativeIntentFilter = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(igUrl)).setPackage("com.instagram.android")
    val igResolveInfo = ResolveInfo().apply {
      activityInfo = ActivityInfo().apply {
        packageName = "com.instagram.android"
        name = "com.instagram.android.activity.UrlHandlerActivity"
      }
    }
    shadowPm.addResolveInfoForIntent(nativeIntentFilter, igResolveInfo)

    assertTrue(SocialMediaLinkHelper.openSocialLink(context, SocialMediaPlatform.INSTAGRAM, igUrl))
    val launchedNative = shadowApp.nextStartedActivity
    assertNotNull("Expected native Instagram intent to launch", launchedNative)
    assertEquals(Intent.ACTION_VIEW, launchedNative.action)
    assertEquals("com.instagram.android", launchedNative.`package`)
    assertEquals(igUrl, launchedNative.dataString)

    // 2. WhatsApp native app NOT registered -> must fall back cleanly to browsable ACTION_VIEW with null package
    assertTrue(SocialMediaLinkHelper.openSocialLink(context, SocialMediaPlatform.WHATSAPP, waUrl))
    val launchedBrowser = shadowApp.nextStartedActivity
    assertNotNull("Expected browser fallback intent to launch", launchedBrowser)
    assertEquals(Intent.ACTION_VIEW, launchedBrowser.action)
    assertNull("Browser fallback should not force a native package", launchedBrowser.`package`)
    assertTrue(launchedBrowser.hasCategory(Intent.CATEGORY_BROWSABLE))
    assertEquals(waUrl, launchedBrowser.dataString)

    // 3. Invalid URL must be refused without launching any Activity
    assertFalse(SocialMediaLinkHelper.openSocialLink(context, SocialMediaPlatform.WHATSAPP, "http://evil.com/channel/123"))
    assertNull(shadowApp.nextStartedActivity)
  }

  @Test
  fun `Admin Social Links tab enforces admin auth validates URLs and supports add edit disable and remove`() = runBlocking {
    val fakeRemote = FakeSocialMediaRemoteDataSource(initialConfig = SocialMediaConfig())
    val socialRepo = SocialMediaRepository(fakeRemote)

    // Non-admin write must be blocked
    val studentAttempt = socialRepo.saveConfig(
      currentUser = TestFixtures.testStudent,
      config = SocialMediaConfig(
        instagramUrl = "https://instagram.com/nursing_test",
        instagramEnabled = true
      )
    )
    assertTrue("Student write must fail with SecurityException", studentAttempt.isFailure)
    assertTrue(studentAttempt.exceptionOrNull() is SecurityException)
    assertEquals(0, fakeRemote.saveCallCount)

    // Verified Admin manages links through AdminScreen UI
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
    val viewModel = NursingViewModel(repository = repo, socialMediaRepository = socialRepo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminScreen(
          viewModel = viewModel,
          onBackClick = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Open Social Links tab
    composeTestRule.onNodeWithTag("admin_tab_social_media").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_social_media_list").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_social_active_count").assertTextContains("0 of 2", substring = true)

    // Scroll Instagram card to the top of the LazyColumn so all inputs and action buttons are within viewport
    composeTestRule.onNodeWithTag("admin_social_media_list").performScrollToIndex(1)
    composeTestRule.waitForIdle()

    // Enter an invalid non-official link -> inline validation error shown, no write made
    composeTestRule.onNodeWithTag("admin_social_input_instagram").performTextInput("https://notinstagram.com/test")
    composeTestRule.onNodeWithTag("admin_social_save_instagram").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_social_error_instagram", useUnmergedTree = true).assertExists()
    assertEquals(0, fakeRemote.saveCallCount)

    // Enter a valid official Instagram link, enable switch, and save -> persists and becomes Active
    composeTestRule.onNodeWithTag("admin_social_input_instagram").performTextClearance()
    composeTestRule.onNodeWithTag("admin_social_input_instagram").performTextInput("https://www.instagram.com/nursing_library_test")
    composeTestRule.onNodeWithTag("admin_social_switch_instagram").performClick()
    composeTestRule.onNodeWithTag("admin_social_save_instagram").performClick()
    composeTestRule.waitForIdle()

    assertEquals("https://www.instagram.com/nursing_library_test", fakeRemote.currentConfig.instagramUrl)
    assertTrue(fakeRemote.currentConfig.instagramEnabled)
    composeTestRule.onNodeWithTag("admin_social_media_list").performScrollToIndex(0)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_social_active_count").assertTextContains("1 of 2", substring = true)

    // Disable Instagram link and save -> stays stored as Disabled and hidden from users
    composeTestRule.onNodeWithTag("admin_social_media_list").performScrollToIndex(1)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_social_switch_instagram").performClick()
    composeTestRule.onNodeWithTag("admin_social_save_instagram").performClick()
    composeTestRule.waitForIdle()

    assertFalse(fakeRemote.currentConfig.instagramEnabled)
    assertEquals("https://www.instagram.com/nursing_library_test", fakeRemote.currentConfig.instagramUrl)
    assertFalse(viewModel.socialMediaConfig.value.hasAnyVisibleLink())

    // Remove Instagram link -> clears URL & disables cleanly
    composeTestRule.onNodeWithTag("admin_social_remove_instagram").performClick()
    composeTestRule.waitForIdle()

    assertEquals("", fakeRemote.currentConfig.instagramUrl)
    assertFalse(fakeRemote.currentConfig.instagramEnabled)
    assertFalse(viewModel.socialMediaConfig.value.hasAnyVisibleLink())
  }
}
