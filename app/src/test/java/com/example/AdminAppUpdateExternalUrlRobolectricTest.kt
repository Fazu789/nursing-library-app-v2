package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.update.ApkDownloadSourceType
import com.example.data.update.AppUpdateConfig
import com.example.data.update.AppUpdateRemoteDataSource
import com.example.data.update.AppUpdateRepository
import com.example.data.update.AppUpdateValidator
import com.example.ui.screens.AdminAppUpdateSection
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class AdminAppUpdateExternalUrlRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val validSha256 = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
  private val githubUrl =
    "https://github.com/nursing-library/android-app/releases/download/v1.3.0/nursing-library-v1.3.0.apk"
  private val externalUrl =
    "https://cdn.nursinglibrary.org/releases/nursing-library-v1.4.0.apk?download=1"

  private class FakeRemote(
    var saved: AppUpdateConfig? = null
  ) : AppUpdateRemoteDataSource {
    override suspend fun fetchUpdateConfig(): Result<AppUpdateConfig?> = Result.success(saved)

    override suspend fun publishUpdateConfig(
      config: AppUpdateConfig,
      adminUid: String
    ): Result<AppUpdateConfig> {
      val persisted = config.copy(updatedBy = adminUid, updatedAtMillis = System.currentTimeMillis())
      saved = persisted
      return Result.success(persisted)
    }
  }

  private fun baseConfig(url: String) = AppUpdateConfig(
    latestVersionCode = 5,
    latestVersionName = "1.4.0",
    minimumSupportedVersionCode = 2,
    apkDownloadUrl = url,
    apkSha256 = validSha256,
    forceUpdate = false,
    updateTitle = "Nursing Library v1.4.0",
    releaseNotes = "• Faster syllabus browser\n• Updated clinical notes",
    isUpdateEnabled = true,
    expectedApkSizeBytes = 25L * 1024L * 1024L
  )

  @Test
  fun `external HTTPS APK URL validator accepts valid hosts and rejects unsafe URLs`() {
    assertTrue(AppUpdateValidator.isValidExternalApkUrl(externalUrl))
    assertTrue(AppUpdateValidator.isValidExternalApkUrl("https://downloads.example.org/app/latest?alt=media"))
    assertTrue(AppUpdateValidator.isValidExternalApkUrl("https://releases.nursing.edu:443/v2/nursing.apk"))
    assertEquals(ApkDownloadSourceType.GITHUB_RELEASES, AppUpdateValidator.detectDownloadSourceType(githubUrl))
    assertEquals(ApkDownloadSourceType.EXTERNAL_HTTPS, AppUpdateValidator.detectDownloadSourceType(externalUrl))
    assertEquals("cdn.nursinglibrary.org", AppUpdateValidator.extractDownloadHost(externalUrl))

    val invalidUrls = listOf(
      "",
      "   ",
      "http://cdn.nursinglibrary.org/app.apk",
      "ftp://cdn.nursinglibrary.org/app.apk",
      "javascript:alert(1)",
      "file:///storage/emulated/0/Download/app.apk",
      "content://com.android.providers.downloads/document/1",
      "https://user:pass@cdn.nursinglibrary.org/app.apk",
      "https://localhost/app.apk",
      "https://sub.localhost/app.apk",
      "https://127.0.0.1/app.apk",
      "https://0.0.0.0/app.apk",
      "https://10.0.0.5/app.apk",
      "https://192.168.1.10/app.apk",
      "https://172.16.0.1/app.apk",
      "https://cdn.nursinglibrary.org",
      "https://cdn.nursinglibrary.org/",
      "https://cdn.nursinglibrary.org/releases/../app.apk",
      "https://cdn.nursinglibrary.org/app with spaces.apk",
      "https://cdn.nursinglibrary.org:8443/app.apk",
      "not-a-url"
    )

    invalidUrls.forEach { bad ->
      assertFalse("Expected rejection for: $bad", AppUpdateValidator.isValidExternalApkUrl(bad))
      assertFalse("Expected config rejection for: $bad", AppUpdateValidator.validateConfig(baseConfig(bad)).isValid)
    }

    assertNull(AppUpdateValidator.detectDownloadSourceType("http://cdn.nursinglibrary.org/app.apk"))
  }

  @Test
  fun `validateConfig rejects missing download source and accepts GitHub or external HTTPS`() {
    val missingResult = AppUpdateValidator.validateConfig(baseConfig(""))
    assertFalse(missingResult.isValid)
    assertTrue(missingResult.primaryError.orEmpty().contains("required", ignoreCase = true))

    assertTrue(AppUpdateValidator.validateConfig(baseConfig(githubUrl)).isValid)
    assertTrue(AppUpdateValidator.validateConfig(baseConfig(externalUrl)).isValid)
  }

  @Test
  fun `admin can publish external HTTPS APK update without GitHub URL and preview updates`() {
    var publishedConfig: AppUpdateConfig? = null
    var lastFeedback: String? = null

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminAppUpdateSection(
          publishedConfig = null,
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onPublishConfig = { cfg ->
            publishedConfig = cfg
            Result.success(cfg)
          },
          onFeedback = { msg, _ -> lastFeedback = msg }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_version_code_input"))
    composeTestRule.onNodeWithTag("admin_update_version_code_input").performTextInput("6")
    composeTestRule.onNodeWithTag("admin_update_version_name_input").performTextInput("1.5.0")

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_external"))
    composeTestRule.onNodeWithTag("admin_update_source_external").performClick()
    composeTestRule.onNodeWithTag("admin_update_source_external").assertIsSelected()

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_external_url_input"))
    composeTestRule.onNodeWithTag("admin_update_external_url_input").performTextInput(externalUrl)

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_preview"))
    composeTestRule.onNodeWithTag("admin_update_source_preview").assertIsDisplayed()
    composeTestRule.onNodeWithText("Download Source Preview • Ready (External HTTPS)").assertIsDisplayed()
    composeTestRule.onNodeWithText("Host: cdn.nursinglibrary.org").assertIsDisplayed()

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_sha256_input"))
    composeTestRule.onNodeWithTag("admin_update_sha256_input").performTextInput(validSha256)

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_notes_input"))
    composeTestRule.onNodeWithTag("admin_update_notes_input").performTextInput("• Added external mirror support")

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_publish_btn"))
    composeTestRule.onNodeWithTag("admin_update_publish_btn").performClick()
    composeTestRule.waitForIdle()

    assertNotNull(publishedConfig)
    assertEquals(externalUrl, publishedConfig?.apkDownloadUrl)
    assertEquals(6, publishedConfig?.latestVersionCode)
    assertEquals("1.5.0", publishedConfig?.latestVersionName)
    assertEquals("• Added external mirror support", publishedConfig?.releaseNotes)
    assertEquals(validSha256, publishedConfig?.apkSha256)
    assertTrue(lastFeedback.orEmpty().contains("1.5.0"))
  }

  @Test
  fun `admin form rejects invalid scheme and empty external download URL`() {
    var publishCalled = false

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminAppUpdateSection(
          publishedConfig = null,
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onPublishConfig = { cfg ->
            publishCalled = true
            Result.success(cfg)
          },
          onFeedback = { _, _ -> }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_version_code_input"))
    composeTestRule.onNodeWithTag("admin_update_version_code_input").performTextInput("7")
    composeTestRule.onNodeWithTag("admin_update_version_name_input").performTextInput("1.6.0")

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_external"))
    composeTestRule.onNodeWithTag("admin_update_source_external").performClick()

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_sha256_input"))
    composeTestRule.onNodeWithTag("admin_update_sha256_input").performTextInput(validSha256)

    // Attempt publish with empty external URL
    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_publish_btn"))
    composeTestRule.onNodeWithTag("admin_update_publish_btn").performClick()
    composeTestRule.waitForIdle()
    assertFalse(publishCalled)
    composeTestRule.onNodeWithTag("admin_update_validation_error").assertIsDisplayed()

    // Attempt publish with insecure HTTP URL
    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_external_url_input"))
    composeTestRule.onNodeWithTag("admin_update_external_url_input")
      .performTextInput("http://cdn.nursinglibrary.org/app.apk")

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_preview"))
    composeTestRule.onNodeWithText("Download Source Preview • Invalid URL").assertIsDisplayed()

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_publish_btn"))
    composeTestRule.onNodeWithTag("admin_update_publish_btn").performClick()
    composeTestRule.waitForIdle()
    assertFalse(publishCalled)
    composeTestRule.onNodeWithTag("admin_update_validation_error").assertIsDisplayed()
  }

  @Test
  fun `existing GitHub update record loads cleanly with GitHub source selected`() {
    val existingGithub = baseConfig(githubUrl)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminAppUpdateSection(
          publishedConfig = existingGithub,
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onPublishConfig = { Result.success(it) },
          onFeedback = { _, _ -> }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Source: GitHub Releases (github.com)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_github"))
    composeTestRule.onNodeWithTag("admin_update_source_github").assertIsSelected()
    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_preview"))
    composeTestRule.onNodeWithText("Download Source Preview • Ready (GitHub Releases)").assertIsDisplayed()
  }

  @Test
  fun `existing external HTTPS update record loads cleanly with External source selected`() {
    val existingExternal = baseConfig(externalUrl)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminAppUpdateSection(
          publishedConfig = existingExternal,
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onPublishConfig = { Result.success(it) },
          onFeedback = { _, _ -> }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Source: External HTTPS (cdn.nursinglibrary.org)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_external"))
    composeTestRule.onNodeWithTag("admin_update_source_external").assertIsSelected()

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_clear_external_url_btn"))
    composeTestRule.onNodeWithTag("admin_update_clear_external_url_btn").performClick()
    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_source_preview"))
    composeTestRule.onNodeWithText("Download Source Preview • No URL entered").assertIsDisplayed()
  }

  @Test
  fun `only active verified admin can publish external HTTPS update config`() = runTest {
    val remote = FakeRemote()
    val repo = AppUpdateRepository(remote)
    val externalConfig = baseConfig(externalUrl)

    val student = UserAccount(id = "s1", email = "s@nursing.edu", fullName = "Student", role = UserRole.STUDENT, course = "B.Sc Nursing", institution = "Nursing College", semesterOrYear = 1, isActive = true)
    val teacher = UserAccount(id = "t1", email = "t@nursing.edu", fullName = "Teacher", role = UserRole.TEACHER, course = "M.Sc Nursing", institution = "Nursing College", semesterOrYear = 0, isActive = true)
    val inactiveAdmin = UserAccount(id = "a0", email = "a0@nursing.edu", fullName = "Disabled Admin", role = UserRole.ADMIN, course = "Admin", institution = "Nursing Library", semesterOrYear = 0, isActive = false)
    val activeAdmin = UserAccount(id = "a1", email = "a1@nursing.edu", fullName = "Admin", role = UserRole.ADMIN, course = "Admin", institution = "Nursing Library", semesterOrYear = 0, isActive = true)

    assertTrue(repo.publishUpdateConfig(null, externalConfig).exceptionOrNull() is SecurityException)
    assertTrue(repo.publishUpdateConfig(student, externalConfig).exceptionOrNull() is SecurityException)
    assertTrue(repo.publishUpdateConfig(teacher, externalConfig).exceptionOrNull() is SecurityException)
    assertTrue(repo.publishUpdateConfig(inactiveAdmin, externalConfig).exceptionOrNull() is SecurityException)

    val ok = repo.publishUpdateConfig(activeAdmin, externalConfig)
    assertTrue(ok.isSuccess)
    assertEquals(externalUrl, remote.saved?.apkDownloadUrl)
    assertEquals("a1", remote.saved?.updatedBy)
  }
}
