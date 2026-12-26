package com.example

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppPreferences
import com.example.data.NursingRepository
import com.example.data.update.ApkDownloadTransport
import com.example.data.update.ApkPackageMetadata
import com.example.data.update.ApkSignatureInspector
import com.example.data.update.AppUpdateConfig
import com.example.data.update.AppUpdateInstallerBridge
import com.example.data.update.AppUpdateManager
import com.example.data.update.AppUpdateRemoteDataSource
import com.example.data.update.AppUpdateRepository
import com.example.data.update.AppUpdateUiState
import com.example.data.update.AppUpdateValidator
import com.example.data.update.AppUpdateVerifier
import com.example.data.update.InstalledAppVersion
import com.example.data.update.NetworkAvailabilityChecker
import com.example.ui.NursingViewModel
import com.example.ui.components.AppUpdateDialog
import com.example.ui.screens.AdminScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  private val sampleApkPayload: ByteArray = byteArrayOf(
    0x50, 0x4B, 0x03, 0x04, // ZIP/APK magic header
    0x14, 0x00, 0x00, 0x00, 0x08, 0x00
  ) + "NursingLibrarySignedReleaseApkV3".toByteArray()

  private val sampleApkSha256: String = AppUpdateVerifier.computeBytesSha256Hex(sampleApkPayload)

  private val trustedGithubUrl =
    "https://github.com/nursing-library/android-app/releases/download/v1.2.0/nursing-library-v1.2.0.apk"

  private val installedCertDigest = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
  private val foreignCertDigest = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    AppPreferences.resetAllForTesting(context)
  }

  private fun sampleConfig(
    latestCode: Int = 3,
    latestName: String = "1.2.0",
    minSupportedCode: Int = 1,
    forceUpdate: Boolean = false,
    isEnabled: Boolean = true,
    sha256: String = sampleApkSha256,
    url: String = trustedGithubUrl
  ) = AppUpdateConfig(
    latestVersionCode = latestCode,
    latestVersionName = latestName,
    minimumSupportedVersionCode = minSupportedCode,
    apkDownloadUrl = url,
    apkSha256 = sha256,
    forceUpdate = forceUpdate,
    updateTitle = "Nursing Library v$latestName",
    releaseNotes = "• Free in-app APK updater\n• Improved PDF offline reader",
    isUpdateEnabled = isEnabled,
    expectedApkSizeBytes = sampleApkPayload.size.toLong()
  )

  private class FakeRemoteDataSource(
    var currentConfig: AppUpdateConfig? = null,
    var fetchFailure: Throwable? = null
  ) : AppUpdateRemoteDataSource {
    var fetchCount = 0
    override suspend fun fetchUpdateConfig(): Result<AppUpdateConfig?> {
      fetchCount += 1
      fetchFailure?.let { return Result.failure(it) }
      return Result.success(currentConfig)
    }

    override suspend fun publishUpdateConfig(
      config: AppUpdateConfig,
      adminUid: String
    ): Result<AppUpdateConfig> {
      val saved = config.copy(updatedBy = adminUid, updatedAtMillis = System.currentTimeMillis())
      currentConfig = saved
      return Result.success(saved)
    }
  }

  private class FakeSignatureInspector(
    private val installedPkg: String,
    private val installedCode: Long,
    private val installedCerts: Set<String>,
    var archivePkg: String = installedPkg,
    var archiveCode: Long = 3L,
    var archiveCerts: Set<String> = installedCerts
  ) : ApkSignatureInspector {
    override fun inspectInstalledApp(context: Context): ApkPackageMetadata {
      return ApkPackageMetadata(installedPkg, installedCode, installedCerts)
    }

    override fun inspectApkArchive(context: Context, apkFile: File): ApkPackageMetadata {
      return ApkPackageMetadata(archivePkg, archiveCode, archiveCerts)
    }
  }

  private class FakeInstallerBridge(
    var canInstall: Boolean = true
  ) : AppUpdateInstallerBridge {
    val launchedInstallerFiles = mutableListOf<File>()
    var openedSettingsCount = 0

    override fun canRequestPackageInstalls(context: Context): Boolean = canInstall

    override fun launchUnknownSourcesSettings(context: Context): Boolean {
      openedSettingsCount += 1
      return true
    }

    override fun launchPackageInstaller(context: Context, apkFile: File): Result<Unit> {
      launchedInstallerFiles.add(apkFile)
      return Result.success(Unit)
    }
  }

  private class FakeDownloadTransport(
    var payloadProvider: () -> Result<ByteArray>
  ) : ApkDownloadTransport {
    val attempts = AtomicInteger(0)

    override suspend fun downloadApk(
      url: String,
      destinationFile: File,
      onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<Long> {
      attempts.incrementAndGet()
      val outcome = payloadProvider()
      if (outcome.isFailure) {
        destinationFile.parentFile?.mkdirs()
        destinationFile.writeBytes(byteArrayOf(0x50, 0x4B)) // partial corrupt write
        return Result.failure(outcome.exceptionOrNull()!!)
      }
      val bytes = outcome.getOrThrow()
      destinationFile.parentFile?.mkdirs()
      destinationFile.writeBytes(bytes)
      onProgress(bytes.size.toLong() / 2L, bytes.size.toLong())
      onProgress(bytes.size.toLong(), bytes.size.toLong())
      return Result.success(bytes.size.toLong())
    }
  }

  @Test
  fun `1 installed version is current shows no update dialog`() = runTest {
    val remote = FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 2, latestName = "1.1"))
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(remote),
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      networkChecker = NetworkAvailabilityChecker { true },
      ioDispatcher = Dispatchers.Unconfined
    )

    val resultState = manager.checkForUpdate(context)
    assertTrue("Expected UpToDate when installed version matches latest", resultState is AppUpdateUiState.UpToDate)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AppUpdateDialog(
          state = resultState,
          onUpdateNow = {},
          onLater = {},
          onCancelDownload = {},
          onInstallVerifiedApk = {},
          onRecheckUpdate = {}
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("app_update_dialog").assertCountEquals(0)
  }

  @Test
  fun `2 new optional version displays Update Now and Later in light and dark modes and Later suppresses re-prompt in same session`() = runTest {
    val remote = FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 3, minSupportedCode = 1, forceUpdate = false))
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(remote),
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      networkChecker = NetworkAvailabilityChecker { true },
      ioDispatcher = Dispatchers.Unconfined
    )

    val state = manager.checkForUpdate(context)
    assertTrue(state is AppUpdateUiState.UpdateAvailable)
    assertFalse((state as AppUpdateUiState.UpdateAvailable).isMandatory)

    val darkTheme = mutableStateOf(false)
    val uiState = mutableStateOf<AppUpdateUiState>(state)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = darkTheme.value) {
        AppUpdateDialog(
          state = uiState.value,
          onUpdateNow = {},
          onLater = {
            manager.dismissOptionalUpdate()
            uiState.value = manager.uiState.value
          },
          onCancelDownload = {},
          onInstallVerifiedApk = {},
          onRecheckUpdate = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Light Mode verification
    composeTestRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithText("Nursing Library Update Available").assertIsDisplayed()
    composeTestRule.onNodeWithTag("app_update_current_version").assertIsDisplayed()
    composeTestRule.onNodeWithTag("app_update_new_version").assertIsDisplayed()
    composeTestRule.onNodeWithTag("app_update_now_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("app_update_later_btn").assertIsDisplayed()

    // Dark Mode verification
    composeTestRule.runOnUiThread { darkTheme.value = true }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("app_update_now_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("app_update_later_btn").assertIsDisplayed()

    // Dismiss with Later -> closes dialog and does not re-prompt in same session
    composeTestRule.onNodeWithTag("app_update_later_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("app_update_dialog").assertCountEquals(0)

    val recheckSameSession = manager.checkForUpdate(context, forceCheck = false)
    assertTrue(recheckSameSession is AppUpdateUiState.UpToDate)
  }

  @Test
  fun `3 mandatory update via forceUpdate or minimumSupportedVersionCode hides Later and prevents dismissal`() = runTest {
    // Case A: forceUpdate = false, but installedVersionCode (1) < minimumSupportedVersionCode (2) -> Mandatory!
    val remoteMin = FakeRemoteDataSource(
      currentConfig = sampleConfig(latestCode = 3, minSupportedCode = 2, forceUpdate = false)
    )
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(remoteMin),
      installedVersionProvider = { InstalledAppVersion(versionCode = 1, versionName = "1.0") },
      networkChecker = NetworkAvailabilityChecker { true },
      ioDispatcher = Dispatchers.Unconfined
    )

    val state = manager.checkForUpdate(context)
    assertTrue(state is AppUpdateUiState.UpdateAvailable)
    val available = state as AppUpdateUiState.UpdateAvailable
    assertTrue("Version below minimumSupportedVersionCode must be mandatory", available.isMandatory)
    assertTrue(available.triggeredByMinimumVersion)

    // Attempting to dismiss mandatory update must be ignored
    manager.dismissOptionalUpdate()
    assertTrue(manager.uiState.value is AppUpdateUiState.UpdateAvailable)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AppUpdateDialog(
          state = available,
          onUpdateNow = {},
          onLater = {},
          onCancelDownload = {},
          onInstallVerifiedApk = {},
          onRecheckUpdate = {}
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("app_update_now_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("app_update_mandatory_notice").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("app_update_later_btn").assertCountEquals(0)
  }

  @Test
  fun `4 firebase unavailable handles error gracefully without crashing or blocking`() = runTest {
    val remote = FakeRemoteDataSource(fetchFailure = RuntimeException("Firestore backend temporarily unavailable"))
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(remote),
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      networkChecker = NetworkAvailabilityChecker { true },
      ioDispatcher = Dispatchers.Unconfined
    )

    val state = manager.checkForUpdate(context)
    assertTrue("Graceful Idle state expected when Firebase fails", state is AppUpdateUiState.Idle)
  }

  @Test
  fun `5 internet disconnected does not crash on check or download and exposes retry`() = runTest {
    var isOnline = false
    val remote = FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 3))
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(remote),
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      networkChecker = NetworkAvailabilityChecker { isOnline },
      ioDispatcher = Dispatchers.Unconfined
    )

    // Offline at launch -> safely Idle without calling Firestore
    val offlineLaunch = manager.checkForUpdate(context)
    assertTrue(offlineLaunch is AppUpdateUiState.Idle)
    assertEquals(0, remote.fetchCount)

    // Online to detect update, then offline before clicking Update Now -> clean Error with Retry
    isOnline = true
    val detected = manager.checkForUpdate(context)
    assertTrue(detected is AppUpdateUiState.UpdateAvailable)

    isOnline = false
    manager.startDownloadAndVerify(context)
    val errState = manager.uiState.value
    assertTrue(errState is AppUpdateUiState.Error)
    assertTrue((errState as AppUpdateUiState.Error).canRetryDownload)
    assertTrue(errState.message.contains("internet", ignoreCase = true))
  }

  @Test
  fun `6 interrupted APK download cleans partial file and retry completes verification and installer launch`() = runTest {
    var shouldFail = true
    val transport = FakeDownloadTransport {
      if (shouldFail) Result.failure(IOException("Connection reset by peer"))
      else Result.success(sampleApkPayload)
    }
    val inspector = FakeSignatureInspector(
      installedPkg = context.packageName,
      installedCode = 2L,
      installedCerts = setOf(installedCertDigest),
      archiveCode = 3L
    )
    val installer = FakeInstallerBridge(canInstall = true)
    val remote = FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 3))

    val manager = AppUpdateManager(
      repository = AppUpdateRepository(remote),
      verifier = AppUpdateVerifier(inspector),
      downloadTransport = transport,
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installer,
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      ioDispatcher = Dispatchers.Unconfined
    )

    manager.checkForUpdate(context)
    manager.startDownloadAndVerify(context)?.join()

    // First attempt failed -> Error state with retry, zero installer launch
    assertTrue(manager.uiState.value is AppUpdateUiState.Error)
    assertTrue((manager.uiState.value as AppUpdateUiState.Error).canRetryDownload)
    assertEquals(0, installer.launchedInstallerFiles.size)

    // Retry succeeds -> verified ReadyToInstall ("Download Complete") and Android installer launched
    shouldFail = false
    manager.startDownloadAndVerify(context)?.join()

    val ready = manager.uiState.value
    assertTrue("Expected ReadyToInstall after retry, got $ready", ready is AppUpdateUiState.ReadyToInstall)
    assertEquals(1, installer.launchedInstallerFiles.size)
    assertTrue(installer.launchedInstallerFiles.first().exists())
  }

  @Test
  fun `7 SHA-256 mismatch deletes file and blocks installation`() = runTest {
    val tamperedBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "TAMPERED_PAYLOAD".toByteArray()
    val transport = FakeDownloadTransport { Result.success(tamperedBytes) }
    val inspector = FakeSignatureInspector(
      installedPkg = context.packageName,
      installedCode = 2L,
      installedCerts = setOf(installedCertDigest),
      archiveCode = 3L
    )
    val installer = FakeInstallerBridge(canInstall = true)
    val remote = FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 3, sha256 = sampleApkSha256))

    val manager = AppUpdateManager(
      repository = AppUpdateRepository(remote),
      verifier = AppUpdateVerifier(inspector),
      downloadTransport = transport,
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installer,
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      ioDispatcher = Dispatchers.Unconfined
    )

    manager.checkForUpdate(context)
    manager.startDownloadAndVerify(context)?.join()

    val state = manager.uiState.value
    assertTrue("Expected Error on SHA-256 mismatch", state is AppUpdateUiState.Error)
    assertTrue((state as AppUpdateUiState.Error).message.contains("SHA-256", ignoreCase = true))
    assertEquals("Installer MUST NOT be launched on checksum mismatch", 0, installer.launchedInstallerFiles.size)

    val updatesDir = File(context.cacheDir, AppUpdateManager.UPDATES_CACHE_SUBDIR)
    val leftoverApks = updatesDir.listFiles()?.filter { it.name.endsWith(".apk") }.orEmpty()
    assertTrue("Rejected APK must be deleted immediately", leftoverApks.isEmpty())
  }

  @Test
  fun `8 wrong package name or mismatched signing certificate blocks installation`() = runTest {
    // Case A: Wrong package name
    val transport = FakeDownloadTransport { Result.success(sampleApkPayload) }
    val wrongPkgInspector = FakeSignatureInspector(
      installedPkg = context.packageName,
      installedCode = 2L,
      installedCerts = setOf(installedCertDigest),
      archivePkg = "com.untrusted.impostor.app",
      archiveCode = 3L,
      archiveCerts = setOf(installedCertDigest)
    )
    val installerA = FakeInstallerBridge(canInstall = true)
    val managerA = AppUpdateManager(
      repository = AppUpdateRepository(FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 3))),
      verifier = AppUpdateVerifier(wrongPkgInspector),
      downloadTransport = transport,
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installerA,
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      ioDispatcher = Dispatchers.Unconfined
    )

    managerA.checkForUpdate(context)
    managerA.startDownloadAndVerify(context)?.join()
    assertTrue(managerA.uiState.value is AppUpdateUiState.Error)
    assertTrue((managerA.uiState.value as AppUpdateUiState.Error).message.contains("package name", ignoreCase = true))
    assertEquals(0, installerA.launchedInstallerFiles.size)

    // Case B: Matching package name, but foreign signing certificate
    val wrongCertInspector = FakeSignatureInspector(
      installedPkg = context.packageName,
      installedCode = 2L,
      installedCerts = setOf(installedCertDigest),
      archivePkg = context.packageName,
      archiveCode = 3L,
      archiveCerts = setOf(foreignCertDigest)
    )
    val installerB = FakeInstallerBridge(canInstall = true)
    val managerB = AppUpdateManager(
      repository = AppUpdateRepository(FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 3))),
      verifier = AppUpdateVerifier(wrongCertInspector),
      downloadTransport = transport,
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installerB,
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      ioDispatcher = Dispatchers.Unconfined
    )

    managerB.checkForUpdate(context)
    managerB.startDownloadAndVerify(context)?.join()
    assertTrue(managerB.uiState.value is AppUpdateUiState.Error)
    assertTrue((managerB.uiState.value as AppUpdateUiState.Error).message.contains("signing certificate", ignoreCase = true))
    assertEquals(0, installerB.launchedInstallerFiles.size)
  }

  @Test
  fun `9 existing login session and local preferences survive compatible update restart`() {
    AppPreferences.init(context)
    AppPreferences.setThemeMode(com.example.data.AppThemeMode.DARK)
    AppPreferences.setRememberMe(enabled = true, uid = "student_uid_42", email = "student42@nursing.edu")

    // Simulate process restart after installing a compatible same-package, same-signature APK update
    AppPreferences.simulateProcessRestartForTesting(context)

    assertEquals(com.example.data.AppThemeMode.DARK, AppPreferences.themeMode.value)
    assertTrue(AppPreferences.isRememberMeEnabledNow())
    assertEquals("student_uid_42", AppPreferences.getRememberedUid())
    assertEquals("student42@nursing.edu", AppPreferences.getRememberedEmail())
  }

  @Test
  fun `10 student teacher and guest detect updates while only verified admin can publish update metadata`() = runTest {
    val remote = FakeRemoteDataSource(currentConfig = sampleConfig(latestCode = 3))
    val updateRepo = AppUpdateRepository(remote)
    val nursingRepo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)

    // Guest / Unauthenticated: can detect update, CANNOT publish
    val guestManager = AppUpdateManager(
      repository = updateRepo,
      installedVersionProvider = { InstalledAppVersion(versionCode = 2, versionName = "1.1") },
      networkChecker = NetworkAvailabilityChecker { true },
      ioDispatcher = Dispatchers.Unconfined
    )
    assertTrue(guestManager.checkForUpdate(context) is AppUpdateUiState.UpdateAvailable)
    assertTrue(updateRepo.publishUpdateConfig(null, sampleConfig(latestCode = 4)).exceptionOrNull() is SecurityException)

    // Student: can detect update, CANNOT publish
    assertTrue(nursingRepo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    assertTrue(
      updateRepo.publishUpdateConfig(nursingRepo.currentUser.value, sampleConfig(latestCode = 4))
        .exceptionOrNull() is SecurityException
    )

    // Teacher: can detect update, CANNOT publish
    nursingRepo.logout()
    assertTrue(nursingRepo.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    assertTrue(
      updateRepo.publishUpdateConfig(nursingRepo.currentUser.value, sampleConfig(latestCode = 4))
        .exceptionOrNull() is SecurityException
    )

    // Verified Admin: CAN publish valid config via Admin Dashboard
    nursingRepo.logout()
    assertTrue(nursingRepo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
    val viewModel = NursingViewModel(
      repository = nursingRepo,
      appUpdateRepository = updateRepo,
      appUpdateManager = guestManager
    )

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_app_update").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_version_code_input"))
    composeTestRule.onNodeWithTag("admin_update_version_code_input").performTextClearance()
    composeTestRule.onNodeWithTag("admin_update_version_code_input").performTextInput("4")

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_version_name_input"))
    composeTestRule.onNodeWithTag("admin_update_version_name_input").performTextClearance()
    composeTestRule.onNodeWithTag("admin_update_version_name_input").performTextInput("1.3.0")

    composeTestRule.onNodeWithTag("admin_app_update_list")
      .performScrollToNode(hasTestTag("admin_update_publish_btn"))
    composeTestRule.onNodeWithTag("admin_update_publish_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      remote.currentConfig?.latestVersionCode == 4
    }

    assertNotNull(remote.currentConfig)
    assertEquals(4, remote.currentConfig?.latestVersionCode)
    assertEquals("1.3.0", remote.currentConfig?.latestVersionName)
  }

  @Test
  fun `11 trusted GitHub Releases URL and redirect host allowlist reject untrusted links`() {
    assertTrue(AppUpdateValidator.isValidGitHubReleaseApkUrl(trustedGithubUrl))
    assertFalse(AppUpdateValidator.isValidGitHubReleaseApkUrl("http://github.com/owner/repo/releases/download/v1/app.apk"))
    assertFalse(AppUpdateValidator.isValidGitHubReleaseApkUrl("https://evil.example.com/releases/download/v1/app.apk"))
    assertFalse(AppUpdateValidator.isValidGitHubReleaseApkUrl("https://github.com/owner/repo/releases/download/v1/notapk.zip"))

    assertTrue(AppUpdateValidator.isTrustedDownloadRedirectUrl("https://objects.githubusercontent.com/github-production-release-asset/file.apk"))
    assertTrue(AppUpdateValidator.isTrustedDownloadRedirectUrl("https://release-assets.githubusercontent.com/file.apk"))
    assertFalse(AppUpdateValidator.isTrustedDownloadRedirectUrl("http://objects.githubusercontent.com/file.apk"))
    assertFalse(AppUpdateValidator.isTrustedDownloadRedirectUrl("https://attacker.com/file.apk"))
  }
}
