package com.example.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class InstalledAppVersion(
  val versionCode: Int,
  val versionName: String
)

/**
 * Abstraction for downloading APK bytes into an app-specific file with progress callbacks.
 * Production uses [GitHubReleasesApkDownloadTransport] (OkHttp with strict HTTPS redirect checks).
 */
interface ApkDownloadTransport {
  suspend fun downloadApk(
    url: String,
    destinationFile: File,
    onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
  ): Result<Long>
}

/**
 * Abstraction for checking connectivity so offline handling can be tested deterministically.
 */
fun interface NetworkAvailabilityChecker {
  fun isNetworkAvailable(context: Context): Boolean
}

/**
 * Abstraction for checking `canRequestPackageInstalls()` and launching the Android PackageInstaller
 * or Unknown Sources settings Intent (strictly user-confirmed; never silent installation).
 */
interface AppUpdateInstallerBridge {
  fun canRequestPackageInstalls(context: Context): Boolean
  fun launchUnknownSourcesSettings(context: Context): Boolean
  fun launchPackageInstaller(context: Context, apkFile: File): Result<Unit>
}

class AndroidNetworkAvailabilityChecker : NetworkAvailabilityChecker {
  override fun isNetworkAvailable(context: Context): Boolean {
    return try {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return true
      val activeNetwork = cm.activeNetwork ?: return false
      val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
      caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) {
      true
    }
  }
}

class AndroidAppUpdateInstallerBridge : AppUpdateInstallerBridge {

  override fun canRequestPackageInstalls(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      try {
        context.packageManager.canRequestPackageInstalls()
      } catch (_: Exception) {
        false
      }
    } else {
      true
    }
  }

  override fun launchUnknownSourcesSettings(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
    return try {
      val intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}")
      ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
      true
    } catch (_: Exception) {
      false
    }
  }

  override fun launchPackageInstaller(context: Context, apkFile: File): Result<Unit> {
    return try {
      val authority = "${context.packageName}.fileprovider"
      val contentUri = FileProvider.getUriForFile(context, authority, apkFile)
      val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(contentUri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
      Result.success(Unit)
    } catch (e: Exception) {
      Result.failure(e)
    }
  }
}

private const val DEFAULT_MAX_REDIRECT_HOPS = 5
private const val STREAM_BUFFER_SIZE_BYTES = 32 * 1024
private const val STORAGE_SAFETY_HEADROOM_BYTES = 10L * 1024L * 1024L
private const val MIN_UNKNOWN_SIZE_STORAGE_BYTES = 5L * 1024L * 1024L

private fun defaultApkOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
  .connectTimeout(20, TimeUnit.SECONDS)
  .readTimeout(60, TimeUnit.SECONDS)
  .followRedirects(false)
  .followSslRedirects(false)
  .build()

private fun isRejectedNonApkContentType(contentType: String?): Boolean {
  if (contentType.isNullOrBlank()) return false
  val mime = contentType.substringBefore(';').trim().lowercase(Locale.US)
  return mime == "text/html" ||
    mime == "application/xhtml+xml" ||
    mime == "application/json" ||
    mime == "text/plain"
}

private fun mapHttpDownloadError(statusCode: Int, sourceLabel: String): IOException {
  val message = when (statusCode) {
    401, 403 -> "$sourceLabel denied access to the APK file (HTTP $statusCode). Please contact your administrator."
    404, 410 -> "The update APK file could not be found on $sourceLabel (HTTP $statusCode). Please contact your administrator."
    429 -> "$sourceLabel is temporarily rate-limiting downloads (HTTP 429). Please wait a moment and retry."
    in 500..599 -> "$sourceLabel is temporarily unavailable (HTTP $statusCode). Please retry later."
    else -> "Download failed from $sourceLabel with server status HTTP $statusCode. Please retry."
  }
  return IOException(message)
}

private fun mapStreamException(error: Exception, sourceLabel: String): Exception {
  val msg = error.message.orEmpty()
  return when {
    error is SecurityException -> error
    error is SocketTimeoutException -> IOException(
      "Download timed out while connecting to $sourceLabel. Check your internet connection and tap Retry.",
      error
    )
    error is UnknownHostException || error is ConnectException -> IOException(
      "Unable to reach $sourceLabel. Check your internet connection or try again later.",
      error
    )
    error is SSLException -> SecurityException(
      "Secure HTTPS connection to $sourceLabel could not be verified. Download was blocked.",
      error
    )
    error is IOException && (
      msg.contains("ENOSPC", ignoreCase = true) ||
        msg.contains("No space left", ignoreCase = true) ||
        msg.contains("storage", ignoreCase = true)
      ) -> IOException(
      "Insufficient device storage to download this update. Free up space and tap Retry.",
      error
    )
    else -> error
  }
}

private suspend fun executeStreamingApkDownload(
  initialUrl: String,
  sourceLabel: String,
  okHttpClient: OkHttpClient,
  destinationFile: File,
  redirectValidator: (String) -> Boolean,
  blockedRedirectMessage: String,
  availableStorageProvider: (File) -> Long,
  onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
): Result<Long> = withContext(Dispatchers.IO) {
  var currentUrl = initialUrl.trim()
  val visitedUrls = mutableSetOf<String>()
  var hops = 0

  while (hops <= DEFAULT_MAX_REDIRECT_HOPS) {
    currentCoroutineContext().ensureActive()
    if (!visitedUrls.add(currentUrl)) {
      return@withContext Result.failure(
        IOException("Redirect loop detected while downloading update from $sourceLabel.")
      )
    }

    val request = Request.Builder()
      .url(currentUrl)
      .header("Accept", "application/vnd.android.package-archive, application/octet-stream, */*;q=0.1")
      .header("User-Agent", "NursingLibraryAndroid/${BuildConfig.VERSION_NAME}")
      .get()
      .build()

    try {
      okHttpClient.newCall(request).execute().use { response ->
        val code = response.code
        if (code in 301..308) {
          val location = response.header("Location")?.trim()
          val resolved = location?.let { AppUpdateValidator.resolveRedirectUrl(currentUrl, it) }
          if (resolved.isNullOrEmpty() || !redirectValidator(resolved)) {
            return@withContext Result.failure(SecurityException(blockedRedirectMessage))
          }
          currentUrl = resolved
          hops += 1
          return@use
        }

        if (!response.isSuccessful) {
          return@withContext Result.failure(mapHttpDownloadError(code, sourceLabel))
        }

        val contentType = response.header("Content-Type") ?: response.body?.contentType()?.toString()
        if (isRejectedNonApkContentType(contentType)) {
          return@withContext Result.failure(
            IOException("The download link on $sourceLabel returned a web page instead of an APK file. Please contact your administrator.")
          )
        }

        val body = response.body
          ?: return@withContext Result.failure(IOException("Empty APK response from $sourceLabel."))
        val contentLength = body.contentLength()
        if (contentLength > AppUpdateValidator.MAX_APK_SIZE_BYTES) {
          return@withContext Result.failure(
            SecurityException("Remote APK exceeds the maximum allowed size limit.")
          )
        }

        val parentDir = destinationFile.parentFile?.apply { mkdirs() }
        if (parentDir != null) {
          val usable = runCatching { availableStorageProvider(parentDir) }.getOrDefault(-1L)
          val required = if (contentLength > 0L) {
            contentLength + STORAGE_SAFETY_HEADROOM_BYTES
          } else {
            MIN_UNKNOWN_SIZE_STORAGE_BYTES
          }
          if (usable > 0L && usable < required) {
            return@withContext Result.failure(
              IOException("Insufficient device storage to download this update. Free up space and tap Retry.")
            )
          }
        }

        var downloaded = 0L
        var lastReported = 0L
        onProgress(0L, contentLength)

        body.byteStream().use { input ->
          FileOutputStream(destinationFile).use { output ->
            val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
            while (true) {
              currentCoroutineContext().ensureActive()
              val read = input.read(buffer)
              if (read == -1) break
              downloaded += read
              if (downloaded > AppUpdateValidator.MAX_APK_SIZE_BYTES) {
                throw SecurityException("Download exceeded the maximum allowed APK size limit.")
              }
              output.write(buffer, 0, read)
              if (downloaded - lastReported >= STREAM_BUFFER_SIZE_BYTES || downloaded == contentLength) {
                lastReported = downloaded
                onProgress(downloaded, contentLength)
              }
            }
            output.flush()
          }
        }

        if (contentLength > 0L && downloaded != contentLength) {
          runCatching { if (destinationFile.exists()) destinationFile.delete() }
          return@withContext Result.failure(
            IOException("APK download ended early (${AppUpdateValidator.formatBytes(downloaded)} of ${AppUpdateValidator.formatBytes(contentLength)}). Please tap Retry.")
          )
        }

        onProgress(downloaded, if (contentLength > 0L) contentLength else downloaded)
        return@withContext Result.success(downloaded)
      }
    } catch (e: CancellationException) {
      runCatching { if (destinationFile.exists()) destinationFile.delete() }
      throw e
    } catch (e: Exception) {
      runCatching { if (destinationFile.exists()) destinationFile.delete() }
      return@withContext Result.failure(mapStreamException(e, sourceLabel))
    }
  }

  Result.failure(IOException("Too many redirects while downloading update APK from $sourceLabel."))
}

/**
 * Hardened OkHttp downloader for GitHub Releases APK assets:
 * - Enforces trusted GitHub Releases initial URL (`https://github.com/<owner>/<repo>/releases/download/<tag>/<asset>.apk`).
 * - Disables automatic redirects and validates every redirect hop manually (max 5 hops) against
 *   trusted HTTPS GitHub asset hosts (`github.com`, `objects.githubusercontent.com`,
 *   `release-assets.githubusercontent.com`, `github-releases.githubusercontent.com`).
 * - Streams directly to app-specific storage with cancellation, storage, and size cap enforcement.
 */
class GitHubReleasesApkDownloadTransport(
  private val okHttpClient: OkHttpClient = defaultApkOkHttpClient(),
  private val availableStorageProvider: (File) -> Long = { it.usableSpace }
) : ApkDownloadTransport {

  override suspend fun downloadApk(
    url: String,
    destinationFile: File,
    onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
  ): Result<Long> {
    if (!AppUpdateValidator.isValidGitHubReleaseApkUrl(url)) {
      return Result.failure(
        SecurityException("Untrusted APK URL rejected. Only HTTPS GitHub Releases APK links are allowed.")
      )
    }

    return executeStreamingApkDownload(
      initialUrl = url,
      sourceLabel = "GitHub Releases",
      okHttpClient = okHttpClient,
      destinationFile = destinationFile,
      redirectValidator = AppUpdateValidator::isTrustedDownloadRedirectUrl,
      blockedRedirectMessage = "Download redirected to an untrusted host and was blocked.",
      availableStorageProvider = availableStorageProvider,
      onProgress = onProgress
    )
  }
}

/**
 * Hardened OkHttp downloader for Admin-published external HTTPS APK hosting links:
 * - Rejects HTTP, localhost, private/loopback IP literals, embedded credentials, and non-443 ports.
 * - Manually follows safe public HTTPS redirects (max 5 hops, including relative redirects) with loop detection.
 * - Rejects HTML/JSON web pages, enforces size/storage limits, and streams directly to disk.
 */
class ExternalHttpsApkDownloadTransport(
  private val okHttpClient: OkHttpClient = defaultApkOkHttpClient(),
  private val availableStorageProvider: (File) -> Long = { it.usableSpace }
) : ApkDownloadTransport {

  override suspend fun downloadApk(
    url: String,
    destinationFile: File,
    onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
  ): Result<Long> {
    if (!AppUpdateValidator.isValidExternalApkUrl(url)) {
      return Result.failure(
        SecurityException("Invalid or unsafe external APK download URL. Only public HTTPS links are allowed.")
      )
    }

    val hostLabel = AppUpdateValidator.extractDownloadHost(url) ?: "the external host"
    return executeStreamingApkDownload(
      initialUrl = url,
      sourceLabel = hostLabel,
      okHttpClient = okHttpClient,
      destinationFile = destinationFile,
      redirectValidator = AppUpdateValidator::isSafeExternalRedirectUrl,
      blockedRedirectMessage = "Download redirected to an unsafe or non-HTTPS address and was blocked.",
      availableStorageProvider = availableStorageProvider,
      onProgress = onProgress
    )
  }
}

/**
 * Routes APK downloads automatically between [GitHubReleasesApkDownloadTransport] (strict GitHub host
 * allowlist) and [ExternalHttpsApkDownloadTransport] (safe public HTTPS redirect validation).
 */
class MultiSourceApkDownloadTransport(
  private val gitHubTransport: ApkDownloadTransport = GitHubReleasesApkDownloadTransport(),
  private val externalHttpsTransport: ApkDownloadTransport = ExternalHttpsApkDownloadTransport()
) : ApkDownloadTransport {

  override suspend fun downloadApk(
    url: String,
    destinationFile: File,
    onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
  ): Result<Long> {
    return when (AppUpdateValidator.detectDownloadSourceType(url)) {
      ApkDownloadSourceType.GITHUB_RELEASES ->
        gitHubTransport.downloadApk(url, destinationFile, onProgress)
      ApkDownloadSourceType.EXTERNAL_HTTPS ->
        externalHttpsTransport.downloadApk(url, destinationFile, onProgress)
      null -> Result.failure(
        SecurityException("Invalid APK download URL. Only HTTPS GitHub Releases and safe external HTTPS links are allowed.")
      )
    }
  }
}

/**
 * Coordinates automatic in-app APK update detection, secure GitHub Releases or external HTTPS download,
 * cryptographic + package + signing verification, and Android PackageInstaller handoff.
 */
class AppUpdateManager(
  private val repository: AppUpdateRepository = AppUpdateRepository(),
  private val verifier: AppUpdateVerifier = AppUpdateVerifier(),
  private val downloadTransport: ApkDownloadTransport = MultiSourceApkDownloadTransport(),
  private val networkChecker: NetworkAvailabilityChecker = AndroidNetworkAvailabilityChecker(),
  private val installerBridge: AppUpdateInstallerBridge = AndroidAppUpdateInstallerBridge(),
  private val installedVersionProvider: (Context) -> InstalledAppVersion = ::resolveInstalledAppVersion,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val availableStorageProvider: (File) -> Long = { it.usableSpace }
) {

  companion object {
    private const val TAG = "AppUpdateManager"
    const val UPDATES_CACHE_SUBDIR = "app_updates"

    @Suppress("DEPRECATION")
    fun resolveInstalledAppVersion(context: Context): InstalledAppVersion {
      return try {
        val pm = context.packageManager
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
          pm.getPackageInfo(context.packageName, 0)
        }
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          pkgInfo.longVersionCode.toInt()
        } else {
          pkgInfo.versionCode
        }
        val name = pkgInfo.versionName?.takeIf { it.isNotBlank() } ?: BuildConfig.VERSION_NAME
        InstalledAppVersion(versionCode = code, versionName = name)
      } catch (_: Exception) {
        InstalledAppVersion(
          versionCode = BuildConfig.VERSION_CODE,
          versionName = BuildConfig.VERSION_NAME
        )
      }
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

  private val _uiState = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
  val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

  @Volatile
  private var hasCompletedSessionCheck: Boolean = false

  @Volatile
  private var dismissedOptionalVersionCode: Int? = null

  private var activeDownloadJob: Job? = null

  /**
   * Checks `/app_config/android_update` in Cloud Firestore asynchronously.
   * Safe to call on app launch for students, teachers, admins, and guest users.
   * Never crashes or blocks the app when offline or when Firebase is unavailable.
   */
  suspend fun checkForUpdate(
    context: Context,
    forceCheck: Boolean = false
  ): AppUpdateUiState {
    val current = _uiState.value
    if (!forceCheck) {
      if (hasCompletedSessionCheck) return current
      if (current is AppUpdateUiState.Downloading ||
        current is AppUpdateUiState.Verifying ||
        current is AppUpdateUiState.ReadyToInstall ||
        current is AppUpdateUiState.PermissionRequired
      ) {
        return current
      }
    }

    val installed = installedVersionProvider(context.applicationContext)

    if (!networkChecker.isNetworkAvailable(context.applicationContext)) {
      Log.i(TAG, "Skipping automatic update check while device is offline.")
      if (current !is AppUpdateUiState.UpdateAvailable &&
        current !is AppUpdateUiState.Error
      ) {
        _uiState.value = AppUpdateUiState.Idle
      }
      return _uiState.value
    }

    if (current !is AppUpdateUiState.UpdateAvailable && current !is AppUpdateUiState.Error) {
      _uiState.value = AppUpdateUiState.Checking
    }

    val result = repository.fetchUpdateConfig()
    if (result.isFailure) {
      Log.w(TAG, "Update check failed gracefully: ${result.exceptionOrNull()?.message}")
      // Never block or crash end users when Firebase is unavailable
      if (current is AppUpdateUiState.Error && current.isMandatory) {
        _uiState.value = current.copy(
          message = "Still unable to reach update server. Check your internet connection and retry."
        )
      } else if (current !is AppUpdateUiState.UpdateAvailable) {
        _uiState.value = AppUpdateUiState.Idle
      }
      return _uiState.value
    }

    hasCompletedSessionCheck = true
    val config = result.getOrNull()
    if (config == null) {
      _uiState.value = AppUpdateUiState.UpToDate
      return _uiState.value
    }

    when (val decision = AppUpdateValidator.evaluateUpdatePolicy(installed.versionCode, installed.versionName, config)) {
      is AppUpdateDecision.UpToDate -> {
        _uiState.value = AppUpdateUiState.UpToDate
      }
      is AppUpdateDecision.InvalidConfiguration -> {
        Log.w(TAG, "Ignoring invalid update config: ${decision.reason}")
        _uiState.value = AppUpdateUiState.UpToDate
      }
      is AppUpdateDecision.OptionalUpdate -> {
        if (!forceCheck && dismissedOptionalVersionCode == decision.config.latestVersionCode) {
          _uiState.value = AppUpdateUiState.UpToDate
        } else {
          _uiState.value = AppUpdateUiState.UpdateAvailable(
            currentVersionCode = decision.installedVersionCode,
            currentVersionName = decision.installedVersionName,
            config = decision.config,
            isMandatory = false,
            triggeredByMinimumVersion = false
          )
        }
      }
      is AppUpdateDecision.MandatoryUpdate -> {
        _uiState.value = AppUpdateUiState.UpdateAvailable(
          currentVersionCode = decision.installedVersionCode,
          currentVersionName = decision.installedVersionName,
          config = decision.config,
          isMandatory = true,
          triggeredByMinimumVersion = decision.triggeredByMinimumVersion
        )
      }
    }

    return _uiState.value
  }

  /**
   * Dismisses an optional update prompt for the remainder of the current app session.
   * Has zero effect on mandatory updates.
   */
  fun dismissOptionalUpdate() {
    val state = _uiState.value
    val (versionCode, isMandatory) = when (state) {
      is AppUpdateUiState.UpdateAvailable -> state.config.latestVersionCode to state.isMandatory
      is AppUpdateUiState.Error -> state.config.latestVersionCode to state.isMandatory
      is AppUpdateUiState.ReadyToInstall -> state.config.latestVersionCode to state.isMandatory
      is AppUpdateUiState.PermissionRequired -> state.config.latestVersionCode to state.isMandatory
      else -> return
    }
    if (isMandatory) return
    dismissedOptionalVersionCode = versionCode
    _uiState.value = AppUpdateUiState.UpToDate
  }

  /**
   * Downloads the configured GitHub Releases APK into app-private `cacheDir/app_updates`,
   * tracks live progress, verifies SHA-256 + package name + signing certificate, and transitions
   * to [AppUpdateUiState.ReadyToInstall] or [AppUpdateUiState.PermissionRequired].
   */
  fun startDownloadAndVerify(context: Context): Job? {
    val appContext = context.applicationContext
    val current = _uiState.value
    val (curCode, curName, config, isMandatory) = when (current) {
      is AppUpdateUiState.UpdateAvailable -> Quad(current.currentVersionCode, current.currentVersionName, current.config, current.isMandatory)
      is AppUpdateUiState.Error -> Quad(current.currentVersionCode, current.currentVersionName, current.config, current.isMandatory)
      is AppUpdateUiState.ReadyToInstall -> {
        launchInstall(appContext)
        return null
      }
      is AppUpdateUiState.PermissionRequired -> {
        launchInstall(appContext)
        return null
      }
      else -> return null
    }

    val validation = AppUpdateValidator.validateConfig(config)
    if (!validation.isValid) {
      _uiState.value = AppUpdateUiState.Error(
        currentVersionCode = curCode,
        currentVersionName = curName,
        config = config,
        isMandatory = isMandatory,
        message = validation.primaryError ?: "Update configuration is invalid.",
        canRetryDownload = false
      )
      return null
    }

    if (!networkChecker.isNetworkAvailable(appContext)) {
      _uiState.value = AppUpdateUiState.Error(
        currentVersionCode = curCode,
        currentVersionName = curName,
        config = config,
        isMandatory = isMandatory,
        message = "No internet connection detected. Please reconnect and tap Retry.",
        canRetryDownload = true
      )
      return null
    }

    activeDownloadJob?.cancel()
    val job = scope.launch {
      val updatesDir = File(appContext.cacheDir, UPDATES_CACHE_SUBDIR).apply { mkdirs() }
      cleanupStaleUpdateFiles(updatesDir)

      val partFile = File(updatesDir, "nursing_library_update_v${config.latestVersionCode}.apk.part")
      val finalFile = File(updatesDir, "nursing_library_update_v${config.latestVersionCode}.apk")

      // Path confinement check
      val canonicalBase = updatesDir.canonicalPath + File.separator
      if (!partFile.canonicalPath.startsWith(canonicalBase) ||
        !finalFile.canonicalPath.startsWith(canonicalBase)
      ) {
        _uiState.value = AppUpdateUiState.Error(
          currentVersionCode = curCode,
          currentVersionName = curName,
          config = config,
          isMandatory = isMandatory,
          message = "Unable to prepare secure app-private update folder.",
          canRetryDownload = true
        )
        return@launch
      }

      val expectedSize = config.expectedApkSizeBytes
      if (expectedSize != null && expectedSize > 0L) {
        val usable = runCatching { availableStorageProvider(updatesDir) }.getOrDefault(-1L)
        if (usable > 0L && usable < expectedSize + STORAGE_SAFETY_HEADROOM_BYTES) {
          _uiState.value = AppUpdateUiState.Error(
            currentVersionCode = curCode,
            currentVersionName = curName,
            config = config,
            isMandatory = isMandatory,
            message = "Insufficient device storage to download this update. Free up space and tap Retry.",
            canRetryDownload = true
          )
          return@launch
        }
      }

      _uiState.value = AppUpdateUiState.Downloading(
        currentVersionCode = curCode,
        currentVersionName = curName,
        config = config,
        isMandatory = isMandatory,
        downloadedBytes = 0L,
        totalBytes = config.expectedApkSizeBytes ?: -1L
      )

      val downloadResult = downloadTransport.downloadApk(
        url = config.apkDownloadUrl,
        destinationFile = partFile,
        onProgress = { downloaded, total ->
          val resolvedTotal = if (total > 0L) total else (config.expectedApkSizeBytes ?: -1L)
          _uiState.value = AppUpdateUiState.Downloading(
            currentVersionCode = curCode,
            currentVersionName = curName,
            config = config,
            isMandatory = isMandatory,
            downloadedBytes = downloaded,
            totalBytes = resolvedTotal
          )
        }
      )

      if (downloadResult.isFailure) {
        runCatching { if (partFile.exists()) partFile.delete() }
        val err = downloadResult.exceptionOrNull()
        val msg = when {
          err is SecurityException -> err.message ?: "Blocked untrusted download source."
          !networkChecker.isNetworkAvailable(appContext) ->
            "Internet connection was lost during download. Reconnect and tap Retry."
          else -> err?.message?.takeIf { it.isNotBlank() }
            ?: "APK download was interrupted. Please tap Retry to try again."
        }
        _uiState.value = AppUpdateUiState.Error(
          currentVersionCode = curCode,
          currentVersionName = curName,
          config = config,
          isMandatory = isMandatory,
          message = msg,
          canRetryDownload = true
        )
        return@launch
      }

      // Move completed temp file to final verified staging location
      if (finalFile.exists()) finalFile.delete()
      if (!partFile.renameTo(finalFile)) {
        runCatching {
          partFile.copyTo(finalFile, overwrite = true)
          partFile.delete()
        }.onFailure {
          runCatching { partFile.delete() }
          runCatching { finalFile.delete() }
          _uiState.value = AppUpdateUiState.Error(
            currentVersionCode = curCode,
            currentVersionName = curName,
            config = config,
            isMandatory = isMandatory,
            message = "Failed to finalize downloaded APK in app storage. Please retry.",
            canRetryDownload = true
          )
          return@launch
        }
      }

      val downloadedBytes = downloadResult.getOrDefault(finalFile.length())
      _uiState.value = AppUpdateUiState.Verifying(
        currentVersionCode = curCode,
        currentVersionName = curName,
        config = config,
        isMandatory = isMandatory,
        downloadedBytes = downloadedBytes
      )

      when (val verification = verifier.verifyDownloadedApk(
        context = appContext,
        apkFile = finalFile,
        expectedSha256 = config.apkSha256,
        expectedMinVersionCode = config.latestVersionCode,
        installedVersionCode = curCode
      )) {
        is ApkVerificationResult.Failed -> {
          _uiState.value = AppUpdateUiState.Error(
            currentVersionCode = curCode,
            currentVersionName = curName,
            config = config,
            isMandatory = isMandatory,
            message = verification.message,
            canRetryDownload = true
          )
        }
        is ApkVerificationResult.Verified -> {
          _uiState.value = AppUpdateUiState.ReadyToInstall(
            currentVersionCode = curCode,
            currentVersionName = curName,
            config = config,
            isMandatory = isMandatory,
            verifiedApkPath = verification.file.absolutePath,
            verifiedFileSizeBytes = verification.fileSizeBytes
          )
          // Automatically proceed to system package installer confirmation (or unknown-sources permission prompt)
          launchInstall(appContext)
        }
      }
    }
    activeDownloadJob = job
    return job
  }

  /**
   * Cancels an in-progress APK download and cleans up any partial files.
   */
  fun cancelDownload(context: Context) {
    activeDownloadJob?.cancel()
    activeDownloadJob = null
    val updatesDir = File(context.applicationContext.cacheDir, UPDATES_CACHE_SUBDIR)
    cleanupStaleUpdateFiles(updatesDir)

    val current = _uiState.value
    if (current is AppUpdateUiState.Downloading) {
      _uiState.value = AppUpdateUiState.UpdateAvailable(
        currentVersionCode = current.currentVersionCode,
        currentVersionName = current.currentVersionName,
        config = current.config,
        isMandatory = current.isMandatory
      )
    }
  }

  /**
   * Launches Android's system package installer confirmation for the already-verified APK.
   * Requests `ACTION_MANAGE_UNKNOWN_APP_SOURCES` permission ONLY when required on API 26+.
   */
  fun launchInstall(context: Context): Result<Unit> {
    val appContext = context.applicationContext
    val (curCode, curName, config, isMandatory, apkPath, sizeBytes) = when (val state = _uiState.value) {
      is AppUpdateUiState.ReadyToInstall -> Sextuple(
        state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory,
        state.verifiedApkPath, state.verifiedFileSizeBytes
      )
      is AppUpdateUiState.PermissionRequired -> Sextuple(
        state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory,
        state.verifiedApkPath, state.verifiedFileSizeBytes
      )
      else -> return Result.failure(IllegalStateException("No verified APK ready for installation."))
    }

    val apkFile = File(apkPath)
    if (!apkFile.exists()) {
      _uiState.value = AppUpdateUiState.Error(
        currentVersionCode = curCode,
        currentVersionName = curName,
        config = config,
        isMandatory = isMandatory,
        message = "The verified APK file is no longer cached. Please download again.",
        canRetryDownload = true
      )
      return Result.failure(IOException("Verified APK file missing."))
    }

    if (!installerBridge.canRequestPackageInstalls(appContext)) {
      _uiState.value = AppUpdateUiState.PermissionRequired(
        currentVersionCode = curCode,
        currentVersionName = curName,
        config = config,
        isMandatory = isMandatory,
        verifiedApkPath = apkPath,
        verifiedFileSizeBytes = sizeBytes,
        message = "Allow Nursing Library to install updates in Android Settings, then return here to finish installing."
      )
      installerBridge.launchUnknownSourcesSettings(appContext)
      return Result.success(Unit)
    }

    val installResult = installerBridge.launchPackageInstaller(appContext, apkFile)
    if (installResult.isFailure) {
      _uiState.value = AppUpdateUiState.Error(
        currentVersionCode = curCode,
        currentVersionName = curName,
        config = config,
        isMandatory = isMandatory,
        message = installResult.exceptionOrNull()?.message
          ?: "Unable to open Android package installer. Please retry.",
        canRetryDownload = true
      )
      return installResult
    }

    _uiState.value = AppUpdateUiState.ReadyToInstall(
      currentVersionCode = curCode,
      currentVersionName = curName,
      config = config,
      isMandatory = isMandatory,
      verifiedApkPath = apkPath,
      verifiedFileSizeBytes = sizeBytes
    )
    return Result.success(Unit)
  }

  /**
   * Called when MainActivity resumes after the user visited Unknown App Sources settings.
   */
  fun onResumeAfterPermissionSettings(context: Context) {
    val state = _uiState.value
    if (state is AppUpdateUiState.PermissionRequired &&
      installerBridge.canRequestPackageInstalls(context.applicationContext)
    ) {
      launchInstall(context.applicationContext)
    }
  }

  private fun cleanupStaleUpdateFiles(updatesDir: File) {
    runCatching {
      updatesDir.listFiles()?.forEach { file ->
        if (file.isFile && (file.name.endsWith(".part") || file.name.endsWith(".apk"))) {
          file.delete()
        }
      }
    }
  }

  private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
  private data class Sextuple<A, B, C, D, E, F>(
    val a: A,
    val b: B,
    val c: C,
    val d: D,
    val e: E,
    val f: F
  )
}
