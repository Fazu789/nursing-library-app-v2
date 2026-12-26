package com.example.data.update

import androidx.annotation.Keep
import com.google.firebase.firestore.IgnoreExtraProperties
import java.net.URI
import java.util.Locale

/**
 * Firestore document schema for `/app_config/android_update`.
 * Controls in-app APK update detection, policy, and cryptographic verification metadata.
 */
@Keep
@IgnoreExtraProperties
data class AppUpdateConfig(
  val latestVersionCode: Int = 0,
  val latestVersionName: String = "",
  val minimumSupportedVersionCode: Int = 1,
  val apkDownloadUrl: String = "",
  val apkSha256: String = "",
  val forceUpdate: Boolean = false,
  val updateTitle: String = "Nursing Library Update Available",
  val releaseNotes: String = "",
  val isUpdateEnabled: Boolean = false,
  val expectedApkSizeBytes: Long? = null,
  val updatedBy: String? = null,
  val updatedAtMillis: Long? = null
)

/**
 * Result of validating an [AppUpdateConfig] before publishing or trusting it during update checks.
 */
data class AppUpdateValidationResult(
  val isValid: Boolean,
  val errors: List<String> = emptyList()
) {
  val primaryError: String?
    get() = errors.firstOrNull()
}

/**
 * Evaluated update policy decision comparing the installed APK against [AppUpdateConfig].
 */
sealed interface AppUpdateDecision {
  data class UpToDate(val installedVersionCode: Int, val installedVersionName: String) : AppUpdateDecision

  data class OptionalUpdate(
    val installedVersionCode: Int,
    val installedVersionName: String,
    val config: AppUpdateConfig
  ) : AppUpdateDecision

  data class MandatoryUpdate(
    val installedVersionCode: Int,
    val installedVersionName: String,
    val config: AppUpdateConfig,
    val triggeredByMinimumVersion: Boolean
  ) : AppUpdateDecision

  data class InvalidConfiguration(val reason: String) : AppUpdateDecision
}

/**
 * UI-observable lifecycle state for in-app APK update checking, downloading, verifying, and installing.
 */
sealed interface AppUpdateUiState {
  object Idle : AppUpdateUiState
  object Checking : AppUpdateUiState
  object UpToDate : AppUpdateUiState

  data class UpdateAvailable(
    val currentVersionCode: Int,
    val currentVersionName: String,
    val config: AppUpdateConfig,
    val isMandatory: Boolean,
    val triggeredByMinimumVersion: Boolean = false
  ) : AppUpdateUiState

  data class Downloading(
    val currentVersionCode: Int,
    val currentVersionName: String,
    val config: AppUpdateConfig,
    val isMandatory: Boolean,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L
  ) : AppUpdateUiState {
    val progressFraction: Float?
      get() = if (totalBytes > 0L) {
        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
      } else {
        null
      }

    val progressPercent: Int?
      get() = if (totalBytes > 0L) {
        ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
      } else {
        null
      }
  }

  data class Verifying(
    val currentVersionCode: Int,
    val currentVersionName: String,
    val config: AppUpdateConfig,
    val isMandatory: Boolean,
    val downloadedBytes: Long
  ) : AppUpdateUiState

  data class ReadyToInstall(
    val currentVersionCode: Int,
    val currentVersionName: String,
    val config: AppUpdateConfig,
    val isMandatory: Boolean,
    val verifiedApkPath: String,
    val verifiedFileSizeBytes: Long
  ) : AppUpdateUiState

  data class PermissionRequired(
    val currentVersionCode: Int,
    val currentVersionName: String,
    val config: AppUpdateConfig,
    val isMandatory: Boolean,
    val verifiedApkPath: String,
    val verifiedFileSizeBytes: Long,
    val message: String
  ) : AppUpdateUiState

  data class Error(
    val currentVersionCode: Int,
    val currentVersionName: String,
    val config: AppUpdateConfig,
    val isMandatory: Boolean,
    val message: String,
    val canRetryDownload: Boolean = true
  ) : AppUpdateUiState
}

/**
 * Supported APK distribution sources managed from the Admin Portal.
 */
enum class ApkDownloadSourceType(val label: String) {
  GITHUB_RELEASES("GitHub Releases"),
  EXTERNAL_HTTPS("External HTTPS")
}

/**
 * Strict validation and update policy evaluator for GitHub Releases and external HTTPS APK updates.
 */
object AppUpdateValidator {
  const val MAX_APK_SIZE_BYTES: Long = 300L * 1024L * 1024L // 300 MB safety ceiling

  private val GITHUB_RELEASE_APK_REGEX = Regex(
    "^https://github\\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/releases/download/[^\\s]+\\.apk$"
  )

  private val HOSTNAME_REGEX = Regex("^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$")
  private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

  private val SHA256_HEX_REGEX = Regex("^[a-fA-F0-9]{64}$")

  private val ALLOWED_REDIRECT_HOSTS = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com"
  )

  fun normalizeSha256(raw: String): String = raw.trim().lowercase(Locale.US)

  fun isValidSha256(raw: String): Boolean = SHA256_HEX_REGEX.matches(raw.trim())

  /**
   * Validates that [rawUrl] is an HTTPS GitHub Releases direct APK download link without
   * traversal segments, credentials, or unexpected hosts.
   */
  fun isValidGitHubReleaseApkUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.length !in 36..2000) return false
    if (!GITHUB_RELEASE_APK_REGEX.matches(trimmed)) return false
    if (trimmed.contains("..")) return false
    return try {
      val uri = URI(trimmed)
      val host = uri.host?.lowercase(Locale.US) ?: return false
      val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
      scheme == "https" &&
        host == "github.com" &&
        uri.userInfo == null &&
        uri.port == -1 &&
        (uri.path?.endsWith(".apk", ignoreCase = true) == true)
    } catch (_: Exception) {
      false
    }
  }

  /**
   * Validates an external HTTPS APK download link (e.g., CDN, cloud storage, or direct mirror).
   * Strictly rejects cleartext/non-HTTPS schemes, embedded credentials, non-443 ports,
   * whitespace, path traversal, bare root domains, localhost, and private/loopback IP literals.
   */
  fun isValidExternalApkUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.length !in 12..2000) return false
    if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
    if (trimmed.contains("..")) return false
    return try {
      val uri = URI(trimmed)
      val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
      val host = uri.host?.lowercase(Locale.US) ?: return false
      val rawPath = uri.rawPath ?: return false
      if (scheme != "https") return false
      if (uri.userInfo != null) return false
      if (uri.port != -1 && uri.port != 443) return false
      if (!host.contains('.') || host.contains("..")) return false
      if (!HOSTNAME_REGEX.matches(host)) return false
      if (isDisallowedHost(host)) return false
      rawPath.startsWith("/") && rawPath.length > 1
    } catch (_: Exception) {
      false
    }
  }

  private fun isDisallowedHost(host: String): Boolean {
    if (host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0" || host == "::1") {
      return true
    }
    val ipv4Match = IPV4_REGEX.matchEntire(host) ?: return false
    val octets = ipv4Match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
    if (octets.size != 4 || octets.any { it !in 0..255 }) return true
    val (a, b) = octets
    return a == 0 ||
      a == 10 ||
      a == 127 ||
      (a == 169 && b == 254) ||
      (a == 172 && b in 16..31) ||
      (a == 192 && b == 168)
  }

  /**
   * Returns true if [rawUrl] is either a valid GitHub Releases APK URL or a valid external HTTPS URL.
   */
  fun isValidApkDownloadUrl(rawUrl: String): Boolean {
    return isValidGitHubReleaseApkUrl(rawUrl) || isValidExternalApkUrl(rawUrl)
  }

  /**
   * Detects the download source type from a saved or entered APK URL.
   * Returns null if [rawUrl] is empty or invalid.
   */
  fun detectDownloadSourceType(rawUrl: String): ApkDownloadSourceType? {
    return when {
      isValidGitHubReleaseApkUrl(rawUrl) -> ApkDownloadSourceType.GITHUB_RELEASES
      isValidExternalApkUrl(rawUrl) -> ApkDownloadSourceType.EXTERNAL_HTTPS
      else -> null
    }
  }

  /**
   * Safely extracts the lowercase hostname for previewing an APK download source.
   */
  fun extractDownloadHost(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    return try {
      URI(trimmed).host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
      null
    }
  }

  /**
   * Validates each redirect hop during GitHub Releases APK download so an open redirect or protocol
   * downgrade can never route GitHub downloads to untrusted hosts or cleartext HTTP.
   */
  fun isTrustedDownloadRedirectUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.length > 4096) return false
    return try {
      val uri = URI(trimmed)
      val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
      val host = uri.host?.lowercase(Locale.US) ?: return false
      scheme == "https" &&
        uri.userInfo == null &&
        (uri.port == -1 || uri.port == 443) &&
        host in ALLOWED_REDIRECT_HOSTS
    } catch (_: Exception) {
      false
    }
  }

  /**
   * Safely resolves a redirect `Location` header (absolute or relative) against [baseUrl].
   */
  fun resolveRedirectUrl(baseUrl: String, locationHeader: String): String? {
    val location = locationHeader.trim()
    if (location.isEmpty() || location.length > 4096) return null
    if (location.any { it.isWhitespace() || it.isISOControl() }) return null
    return try {
      val resolved = URI(baseUrl.trim()).resolve(location).toString()
      resolved.takeIf { it.length <= 4096 }
    } catch (_: Exception) {
      null
    }
  }

  /**
   * Validates a redirect hop for external HTTPS APK downloads.
   * Allows public HTTPS CDN/object-storage redirects on standard port 443 while rejecting
   * cleartext HTTP downgrades, embedded credentials, non-443 ports, path traversal, localhost,
   * and private/loopback/link-local IP literals.
   */
  fun isSafeExternalRedirectUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.length !in 12..4096) return false
    if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
    if (trimmed.contains("..")) return false
    return try {
      val uri = URI(trimmed)
      val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
      val host = uri.host?.lowercase(Locale.US) ?: return false
      val rawPath = uri.rawPath ?: return false
      if (scheme != "https") return false
      if (uri.userInfo != null) return false
      if (uri.port != -1 && uri.port != 443) return false
      if (!host.contains('.') || host.contains("..")) return false
      if (!HOSTNAME_REGEX.matches(host)) return false
      if (isDisallowedHost(host)) return false
      rawPath.startsWith("/") && rawPath.length > 1
    } catch (_: Exception) {
      false
    }
  }

  fun validateConfig(config: AppUpdateConfig): AppUpdateValidationResult {
    val errors = mutableListOf<String>()

    if (config.latestVersionCode < 1 || config.latestVersionCode > 999_999_999) {
      errors.add("Latest version code must be a positive integer.")
    }
    if (config.minimumSupportedVersionCode < 1) {
      errors.add("Minimum supported version code must be at least 1.")
    }
    if (config.latestVersionCode >= 1 && config.minimumSupportedVersionCode > config.latestVersionCode) {
      errors.add("Minimum supported version code cannot exceed latest version code.")
    }
    val versionName = config.latestVersionName.trim()
    if (versionName.isEmpty() || versionName.length > 50) {
      errors.add("Latest version name is required (1–50 characters).")
    }
    val downloadUrl = config.apkDownloadUrl.trim()
    if (downloadUrl.isEmpty()) {
      errors.add("APK download URL is required. Provide a GitHub Releases APK URL or an external HTTPS download link.")
    } else if (!isValidApkDownloadUrl(downloadUrl)) {
      errors.add("APK download URL must be a valid HTTPS GitHub Releases .apk link or a valid external HTTPS download URL (no HTTP, localhost, credentials, or malformed paths).")
    }
    if (!isValidSha256(config.apkSha256)) {
      errors.add("APK SHA-256 checksum must be exactly 64 hexadecimal characters.")
    }
    val title = config.updateTitle.trim()
    if (title.isEmpty() || title.length > 120) {
      errors.add("Update title is required (1–120 characters).")
    }
    if (config.releaseNotes.length > 4000) {
      errors.add("Release notes must be 4,000 characters or fewer.")
    }
    val expectedSize = config.expectedApkSizeBytes
    if (expectedSize != null && (expectedSize < 0L || expectedSize > MAX_APK_SIZE_BYTES)) {
      errors.add("Expected APK size must be between 0 and 300 MB.")
    }

    return AppUpdateValidationResult(
      isValid = errors.isEmpty(),
      errors = errors
    )
  }

  /**
   * Evaluates whether the installed app should stay up-to-date, show an optional update,
   * or enforce a mandatory update.
   *
   * Policy:
   * 1. If updates are disabled (`isUpdateEnabled == false`), always return [AppUpdateDecision.UpToDate].
   * 2. If `installedVersionCode >= latestVersionCode`, always return [AppUpdateDecision.UpToDate].
   * 3. Validate URL/SHA-256/version bounds before prompting users; malformed metadata returns
   *    [AppUpdateDecision.InvalidConfiguration] so end users are never crashed or locked out.
   * 4. If `installedVersionCode < minimumSupportedVersionCode`, return [AppUpdateDecision.MandatoryUpdate]
   *    with `triggeredByMinimumVersion = true`.
   * 5. Otherwise, if `forceUpdate == true`, return [AppUpdateDecision.MandatoryUpdate]
   *    with `triggeredByMinimumVersion = false`.
   * 6. Otherwise, return [AppUpdateDecision.OptionalUpdate].
   */
  fun evaluateUpdatePolicy(
    installedVersionCode: Int,
    installedVersionName: String,
    config: AppUpdateConfig
  ): AppUpdateDecision {
    if (!config.isUpdateEnabled) {
      return AppUpdateDecision.UpToDate(installedVersionCode, installedVersionName)
    }
    if (installedVersionCode >= config.latestVersionCode) {
      return AppUpdateDecision.UpToDate(installedVersionCode, installedVersionName)
    }
    val validation = validateConfig(config)
    if (!validation.isValid) {
      return AppUpdateDecision.InvalidConfiguration(
        validation.primaryError ?: "Invalid update metadata."
      )
    }
    val belowMinimum = installedVersionCode < config.minimumSupportedVersionCode
    return if (belowMinimum || config.forceUpdate) {
      AppUpdateDecision.MandatoryUpdate(
        installedVersionCode = installedVersionCode,
        installedVersionName = installedVersionName,
        config = config,
        triggeredByMinimumVersion = belowMinimum
      )
    } else {
      AppUpdateDecision.OptionalUpdate(
        installedVersionCode = installedVersionCode,
        installedVersionName = installedVersionName,
        config = config
      )
    }
  }

  fun formatBytes(bytes: Long): String {
    if (bytes < 0L) return ""
    val kb = 1024.0
    val mb = kb * 1024.0
    return when {
      bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
      bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
      else -> "$bytes B"
    }
  }
}
