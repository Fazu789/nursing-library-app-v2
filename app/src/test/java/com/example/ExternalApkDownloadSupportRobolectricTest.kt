package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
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
import com.example.data.update.ExternalHttpsApkDownloadTransport
import com.example.data.update.GitHubReleasesApkDownloadTransport
import com.example.data.update.InstalledAppVersion
import com.example.data.update.MultiSourceApkDownloadTransport
import com.example.data.update.NetworkAvailabilityChecker
import com.example.ui.components.AppUpdateDialog
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExternalApkDownloadSupportRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  private val sampleApkPayload: ByteArray = byteArrayOf(
    0x50, 0x4B, 0x03, 0x04, // ZIP/APK magic header
    0x14, 0x00, 0x00, 0x00, 0x08, 0x00
  ) + "NursingLibraryExternalHttpsApkV4".toByteArray()

  private val sampleApkSha256: String = AppUpdateVerifier.computeBytesSha256Hex(sampleApkPayload)
  private val githubUrl =
    "https://github.com/nursing-library/android-app/releases/download/v2.0.0/nursing-library-v2.0.0.apk"
  private val externalUrl =
    "https://cdn.nursinglibrary.org/releases/nursing-library-v2.0.0.apk?download=1"
  private val certDigest = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
  }

  private fun clientWith(handler: (Request) -> Response): OkHttpClient =
    OkHttpClient.Builder()
      .followRedirects(false)
      .followSslRedirects(false)
      .addInterceptor(Interceptor { chain -> handler(chain.request()) })
      .build()

  private fun response(
    request: Request,
    code: Int = 200,
    bodyBytes: ByteArray = sampleApkPayload,
    contentType: String = "application/vnd.android.package-archive",
    location: String? = null,
    declaredContentLength: Long? = null
  ): Response {
    val body = if (declaredContentLength != null) {
      object : okhttp3.ResponseBody() {
        override fun contentType() = contentType.toMediaType()
        override fun contentLength(): Long = declaredContentLength
        override fun source(): BufferedSource = Buffer().write(bodyBytes)
      }
    } else {
      bodyBytes.toResponseBody(contentType.toMediaType())
    }
    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code in 200..299) "OK" else "Status $code")
      .header("Content-Type", contentType)
      .apply { if (location != null) header("Location", location) }
      .body(body)
      .build()
  }

  private fun sampleConfig(
    url: String = externalUrl,
    sha256: String = sampleApkSha256,
    expectedSize: Long? = sampleApkPayload.size.toLong(),
    latestCode: Int = 10,
    latestName: String = "2.0.0"
  ) = AppUpdateConfig(
    latestVersionCode = latestCode,
    latestVersionName = latestName,
    minimumSupportedVersionCode = 1,
    apkDownloadUrl = url,
    apkSha256 = sha256,
    forceUpdate = false,
    updateTitle = "Nursing Library v$latestName",
    releaseNotes = "• External HTTPS update support",
    isUpdateEnabled = true,
    expectedApkSizeBytes = expectedSize
  )

  private class FakeRemote(var config: AppUpdateConfig?) : AppUpdateRemoteDataSource {
    override suspend fun fetchUpdateConfig(): Result<AppUpdateConfig?> = Result.success(config)
    override suspend fun publishUpdateConfig(config: AppUpdateConfig, adminUid: String): Result<AppUpdateConfig> =
      Result.success(config)
  }

  private class FakeInspector(
    private val pkg: String,
    private val archiveCode: Long = 10L,
    private val certs: Set<String>
  ) : ApkSignatureInspector {
    override fun inspectInstalledApp(context: Context) = ApkPackageMetadata(pkg, 5L, certs)
    override fun inspectApkArchive(context: Context, apkFile: File) = ApkPackageMetadata(pkg, archiveCode, certs)
  }

  private class FakeInstaller(var canInstall: Boolean = true) : AppUpdateInstallerBridge {
    val launched = mutableListOf<File>()
    var settingsCalls = 0
    override fun canRequestPackageInstalls(context: Context) = canInstall
    override fun launchUnknownSourcesSettings(context: Context): Boolean {
      settingsCalls++
      return true
    }
    override fun launchPackageInstaller(context: Context, apkFile: File): Result<Unit> {
      launched.add(apkFile)
      return Result.success(Unit)
    }
  }

  @Test
  fun `multi-source transport routes GitHub and external URLs accurately and rejects invalid URLs`() = runTest {
    var githubCalls = 0
    var externalCalls = 0
    val router = MultiSourceApkDownloadTransport(
      gitHubTransport = object : ApkDownloadTransport {
        override suspend fun downloadApk(url: String, destinationFile: File, onProgress: (Long, Long) -> Unit): Result<Long> {
          githubCalls++
          return Result.success(10L)
        }
      },
      externalHttpsTransport = object : ApkDownloadTransport {
        override suspend fun downloadApk(url: String, destinationFile: File, onProgress: (Long, Long) -> Unit): Result<Long> {
          externalCalls++
          return Result.success(20L)
        }
      }
    )

    val tmp = File(context.cacheDir, "route_test.apk")
    assertTrue(router.downloadApk(githubUrl, tmp) { _, _ -> }.isSuccess)
    assertTrue(router.downloadApk(externalUrl, tmp) { _, _ -> }.isSuccess)
    assertTrue(router.downloadApk("http://insecure.example.com/app.apk", tmp) { _, _ -> }.isFailure)
    assertTrue(router.downloadApk("https://127.0.0.1/app.apk", tmp) { _, _ -> }.isFailure)
    assertEquals(1, githubCalls)
    assertEquals(1, externalCalls)
  }

  @Test
  fun `external HTTPS APK download follows absolute and relative HTTPS redirects and verifies installation`() = runTest {
    val visited = mutableListOf<String>()
    val okClient = clientWith { req ->
      visited.add(req.url.toString())
      when (req.url.toString()) {
        externalUrl -> response(req, code = 302, bodyBytes = ByteArray(0), location = "/mirror/v2")
        "https://cdn.nursinglibrary.org/mirror/v2" ->
          response(req, code = 307, bodyBytes = ByteArray(0), location = "https://storage.examplecdn.net/apks/nursing-v2.apk")
        "https://storage.examplecdn.net/apks/nursing-v2.apk" ->
          response(req, code = 200, bodyBytes = sampleApkPayload)
        else -> response(req, code = 404, bodyBytes = ByteArray(0))
      }
    }

    val transport = MultiSourceApkDownloadTransport(
      externalHttpsTransport = ExternalHttpsApkDownloadTransport(okClient)
    )
    val installer = FakeInstaller(canInstall = true)
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(FakeRemote(sampleConfig(url = externalUrl))),
      verifier = AppUpdateVerifier(FakeInspector(context.packageName, archiveCode = 10L, certs = setOf(certDigest))),
      downloadTransport = transport,
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installer,
      installedVersionProvider = { InstalledAppVersion(5, "1.5.0") },
      ioDispatcher = Dispatchers.Unconfined
    )

    manager.checkForUpdate(context)
    manager.startDownloadAndVerify(context)?.join()

    assertEquals(3, visited.size)
    assertTrue("Expected ReadyToInstall, got ${manager.uiState.value}", manager.uiState.value is AppUpdateUiState.ReadyToInstall)
    assertEquals(1, installer.launched.size)
    assertEquals(sampleApkSha256, AppUpdateVerifier.computeFileSha256Hex(installer.launched.first()))
  }

  @Test
  fun `GitHub transport preserves strict redirect allowlist and blocks non-GitHub redirect`() = runTest {
    val allowedClient = clientWith { req ->
      if (req.url.host == "github.com") {
        response(req, code = 302, bodyBytes = ByteArray(0), location = "https://objects.githubusercontent.com/release/app.apk")
      } else {
        response(req, code = 200, bodyBytes = sampleApkPayload)
      }
    }
    val dest = File(context.cacheDir, "gh_ok.apk")
    val okResult = GitHubReleasesApkDownloadTransport(allowedClient).downloadApk(githubUrl, dest) { _, _ -> }
    assertTrue(okResult.isSuccess)
    dest.delete()

    val evilClient = clientWith { req ->
      response(req, code = 302, bodyBytes = ByteArray(0), location = "https://cdn.unrelated-host.example/app.apk")
    }
    val blockedResult = GitHubReleasesApkDownloadTransport(evilClient).downloadApk(githubUrl, dest) { _, _ -> }
    assertTrue(blockedResult.isFailure)
    assertTrue(blockedResult.exceptionOrNull() is SecurityException)
    assertFalse(dest.exists())
  }

  @Test
  fun `external HTTPS redirects block HTTP downgrade private IP loops and excessive hops`() = runTest {
    val dest = File(context.cacheDir, "redir_block.apk")

    // HTTP downgrade
    val httpDowngrade = ExternalHttpsApkDownloadTransport(
      clientWith { req -> response(req, code = 302, bodyBytes = ByteArray(0), location = "http://cdn.nursinglibrary.org/app.apk") }
    ).downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(httpDowngrade.exceptionOrNull() is SecurityException)

    // Private IP redirect
    val privateIp = ExternalHttpsApkDownloadTransport(
      clientWith { req -> response(req, code = 302, bodyBytes = ByteArray(0), location = "https://192.168.1.50/app.apk") }
    ).downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(privateIp.exceptionOrNull() is SecurityException)

    // Redirect loop
    val loop = ExternalHttpsApkDownloadTransport(
      clientWith { req -> response(req, code = 302, bodyBytes = ByteArray(0), location = externalUrl) }
    ).downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(loop.isFailure)
    assertTrue(loop.exceptionOrNull()?.message?.contains("loop", ignoreCase = true) == true)

    // Too many hops
    val hopCounter = AtomicInteger(0)
    val tooManyHops = ExternalHttpsApkDownloadTransport(
      clientWith { req ->
        val next = hopCounter.incrementAndGet()
        response(req, code = 302, bodyBytes = ByteArray(0), location = "https://cdn.nursinglibrary.org/hop/$next")
      }
    ).downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(tooManyHops.isFailure)
    assertTrue(tooManyHops.exceptionOrNull()?.message?.contains("Too many redirects", ignoreCase = true) == true)
  }

  @Test
  fun `large APK streaming writes multi-chunk file with progressive callbacks`() = runTest {
    val totalSize = 2 * 1024 * 1024 // 2 MB
    val largePayload = ByteArray(totalSize) { idx -> (idx % 127).toByte() }
    largePayload[0] = 0x50
    largePayload[1] = 0x4B
    largePayload[2] = 0x03
    largePayload[3] = 0x04

    val progressEvents = mutableListOf<Pair<Long, Long>>()
    val client = clientWith { req -> response(req, code = 200, bodyBytes = largePayload) }
    val dest = File(context.cacheDir, "large_stream.apk")

    val result = ExternalHttpsApkDownloadTransport(client).downloadApk(externalUrl, dest) { d, t ->
      progressEvents.add(d to t)
    }

    assertTrue(result.isSuccess)
    assertEquals(totalSize.toLong(), result.getOrThrow())
    assertEquals(totalSize.toLong(), dest.length())
    assertTrue("Expected multiple streaming progress updates", progressEvents.size >= 10)
    assertEquals(totalSize.toLong(), progressEvents.last().first)
    assertEquals(totalSize.toLong(), progressEvents.last().second)
    dest.delete()
  }

  @Test
  fun `SHA-256 mismatch on external HTTPS APK deletes file and blocks installer`() = runTest {
    val tampered = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "TAMPERED_EXTERNAL".toByteArray()
    val installer = FakeInstaller(canInstall = true)
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(FakeRemote(sampleConfig(url = externalUrl, sha256 = sampleApkSha256))),
      verifier = AppUpdateVerifier(FakeInspector(context.packageName, archiveCode = 10L, certs = setOf(certDigest))),
      downloadTransport = MultiSourceApkDownloadTransport(
        externalHttpsTransport = ExternalHttpsApkDownloadTransport(clientWith { req -> response(req, 200, tampered) })
      ),
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installer,
      installedVersionProvider = { InstalledAppVersion(5, "1.5.0") },
      ioDispatcher = Dispatchers.Unconfined
    )

    manager.checkForUpdate(context)
    manager.startDownloadAndVerify(context)?.join()

    val state = manager.uiState.value
    assertTrue(state is AppUpdateUiState.Error)
    assertTrue((state as AppUpdateUiState.Error).message.contains("SHA-256", ignoreCase = true))
    assertEquals(0, installer.launched.size)
  }

  @Test
  fun `incomplete Content-Length download fails cleanly and retry succeeds`() = runTest {
    var failFirst = true
    val client = clientWith { req ->
      if (failFirst) {
        response(
          req,
          code = 200,
          bodyBytes = sampleApkPayload.copyOf(10),
          declaredContentLength = sampleApkPayload.size.toLong()
        )
      } else {
        response(req, code = 200, bodyBytes = sampleApkPayload)
      }
    }
    val installer = FakeInstaller(canInstall = true)
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(FakeRemote(sampleConfig(url = externalUrl))),
      verifier = AppUpdateVerifier(FakeInspector(context.packageName, archiveCode = 10L, certs = setOf(certDigest))),
      downloadTransport = MultiSourceApkDownloadTransport(
        externalHttpsTransport = ExternalHttpsApkDownloadTransport(client)
      ),
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installer,
      installedVersionProvider = { InstalledAppVersion(5, "1.5.0") },
      ioDispatcher = Dispatchers.Unconfined
    )

    manager.checkForUpdate(context)
    manager.startDownloadAndVerify(context)?.join()
    val err = manager.uiState.value as AppUpdateUiState.Error
    assertTrue(err.canRetryDownload)
    assertTrue(err.message.contains("ended early", ignoreCase = true))
    assertEquals(0, installer.launched.size)

    failFirst = false
    manager.startDownloadAndVerify(context)?.join()
    assertTrue(manager.uiState.value is AppUpdateUiState.ReadyToInstall)
    assertEquals(1, installer.launched.size)
  }

  @Test
  fun `HTTP errors HTML responses timeouts host errors SSL errors and low storage return clear messages`() = runTest {
    val dest = File(context.cacheDir, "err_test.apk")

    val http404 = ExternalHttpsApkDownloadTransport(clientWith { req -> response(req, 404, ByteArray(0)) })
      .downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(http404.exceptionOrNull()?.message?.contains("404") == true)

    val http403 = ExternalHttpsApkDownloadTransport(clientWith { req -> response(req, 403, ByteArray(0)) })
      .downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(http403.exceptionOrNull()?.message?.contains("403") == true)

    val http503 = ExternalHttpsApkDownloadTransport(clientWith { req -> response(req, 503, ByteArray(0)) })
      .downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(http503.exceptionOrNull()?.message?.contains("503") == true)

    val htmlRes = ExternalHttpsApkDownloadTransport(
      clientWith { req -> response(req, 200, "<html>Error</html>".toByteArray(), contentType = "text/html; charset=utf-8") }
    ).downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(htmlRes.exceptionOrNull()?.message?.contains("web page", ignoreCase = true) == true)

    val timeoutRes = ExternalHttpsApkDownloadTransport(clientWith { throw SocketTimeoutException("read timed out") })
      .downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(timeoutRes.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == true)

    val hostRes = ExternalHttpsApkDownloadTransport(clientWith { throw UnknownHostException("no dns") })
      .downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(hostRes.exceptionOrNull()?.message?.contains("Unable to reach", ignoreCase = true) == true)

    val sslRes = ExternalHttpsApkDownloadTransport(clientWith { throw SSLHandshakeException("bad cert") })
      .downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(sslRes.exceptionOrNull() is SecurityException)

    // Insufficient storage before streaming
    val lowStorage = ExternalHttpsApkDownloadTransport(
      okHttpClient = clientWith { req -> response(req, 200, sampleApkPayload) },
      availableStorageProvider = { 1024L }
    ).downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(lowStorage.exceptionOrNull()?.message?.contains("Insufficient device storage", ignoreCase = true) == true)

    // Mid-stream IO error cleans partial file
    val midStreamClient = clientWith { req ->
      val body = object : okhttp3.ResponseBody() {
        override fun contentType() = "application/vnd.android.package-archive".toMediaType()
        override fun contentLength(): Long = 100L
        override fun source(): BufferedSource {
          val raw = Buffer().write(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
          return object : ForwardingSource(raw) {
            override fun read(sink: Buffer, byteCount: Long): Long {
              throw IOException("Network dropped mid-stream")
            }
          }.buffer()
        }
      }
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body)
        .build()
    }
    val midStreamRes = ExternalHttpsApkDownloadTransport(midStreamClient).downloadApk(externalUrl, dest) { _, _ -> }
    assertTrue(midStreamRes.isFailure)
    assertFalse(dest.exists())
  }

  @Test
  fun `unknown sources permission required flow completes install on resume after grant`() = runTest {
    val installer = FakeInstaller(canInstall = false)
    val manager = AppUpdateManager(
      repository = AppUpdateRepository(FakeRemote(sampleConfig(url = externalUrl))),
      verifier = AppUpdateVerifier(FakeInspector(context.packageName, archiveCode = 10L, certs = setOf(certDigest))),
      downloadTransport = MultiSourceApkDownloadTransport(
        externalHttpsTransport = ExternalHttpsApkDownloadTransport(clientWith { req -> response(req, 200, sampleApkPayload) })
      ),
      networkChecker = NetworkAvailabilityChecker { true },
      installerBridge = installer,
      installedVersionProvider = { InstalledAppVersion(5, "1.5.0") },
      ioDispatcher = Dispatchers.Unconfined
    )

    manager.checkForUpdate(context)
    manager.startDownloadAndVerify(context)?.join()
    assertTrue(manager.uiState.value is AppUpdateUiState.PermissionRequired)
    assertEquals(1, installer.settingsCalls)
    assertEquals(0, installer.launched.size)

    installer.canInstall = true
    manager.onResumeAfterPermissionSettings(context)
    assertTrue(manager.uiState.value is AppUpdateUiState.ReadyToInstall)
    assertEquals(1, installer.launched.size)
  }

  @Test
  fun `AppUpdateDialog shows download source host and downloaded bytes when total size is unknown`() {
    val downloadingState = AppUpdateUiState.Downloading(
      currentVersionCode = 5,
      currentVersionName = "1.5.0",
      config = sampleConfig(url = externalUrl, expectedSize = null),
      isMandatory = false,
      downloadedBytes = 1536L * 1024L,
      totalBytes = -1L
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        AppUpdateDialog(
          state = downloadingState,
          onUpdateNow = {},
          onLater = {},
          onCancelDownload = {},
          onInstallVerifiedApk = {},
          onRecheckUpdate = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("app_update_download_source").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Source: External HTTPS (cdn.nursinglibrary.org)").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Downloaded: 1.5 MB").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `resolveRedirectUrl and isSafeExternalRedirectUrl handle edge cases safely`() {
    assertEquals(
      "https://cdn.nursinglibrary.org/files/v2.apk",
      AppUpdateValidator.resolveRedirectUrl(externalUrl, "/files/v2.apk")
    )
    assertTrue(AppUpdateValidator.isSafeExternalRedirectUrl("https://cdn.example.org/releases/app.apk"))
    assertFalse(AppUpdateValidator.isSafeExternalRedirectUrl("http://cdn.example.org/releases/app.apk"))
    assertFalse(AppUpdateValidator.isSafeExternalRedirectUrl("https://user:pass@cdn.example.org/app.apk"))
    assertFalse(AppUpdateValidator.isSafeExternalRedirectUrl("https://localhost/app.apk"))
    assertFalse(AppUpdateValidator.isSafeExternalRedirectUrl("https://10.0.0.1/app.apk"))
    assertFalse(AppUpdateValidator.isSafeExternalRedirectUrl("https://cdn.example.org:8443/app.apk"))
    assertFalse(AppUpdateValidator.isSafeExternalRedirectUrl("https://cdn.example.org/a/../b.apk"))
  }
}
