package com.example.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Extracted metadata and signing certificate SHA-256 fingerprints from an Android package or APK archive.
 */
data class ApkPackageMetadata(
  val packageName: String,
  val versionCode: Long,
  val signingCertSha256Digests: Set<String>
)

/**
 * Abstraction for reading installed-app and downloaded-APK signing/package metadata.
 * Production uses [AndroidPackageApkSignatureInspector]; unit/Robolectric tests can inject fakes.
 */
interface ApkSignatureInspector {
  fun inspectInstalledApp(context: Context): ApkPackageMetadata?
  fun inspectApkArchive(context: Context, apkFile: File): ApkPackageMetadata?
}

/**
 * Production Android [PackageManager] inspector verifying package name, version code,
 * and SHA-256 signing certificate fingerprints (supporting API 28+ SigningInfo & API 24–27 signatures).
 */
class AndroidPackageApkSignatureInspector : ApkSignatureInspector {

  @Suppress("DEPRECATION")
  override fun inspectInstalledApp(context: Context): ApkPackageMetadata? {
    return try {
      val pm = context.packageManager
      val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageInfo(
          context.packageName,
          PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        )
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
      } else {
        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
      }
      extractMetadata(pkgInfo)
    } catch (_: Exception) {
      null
    }
  }

  @Suppress("DEPRECATION")
  override fun inspectApkArchive(context: Context, apkFile: File): ApkPackageMetadata? {
    if (!apkFile.exists() || !apkFile.isFile) return null
    return try {
      val pm = context.packageManager
      val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageArchiveInfo(
          apkFile.absolutePath,
          PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        )
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
      } else {
        pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
      }
      if (pkgInfo == null) return null
      extractMetadata(pkgInfo)
    } catch (_: Exception) {
      null
    }
  }

  @Suppress("DEPRECATION")
  private fun extractMetadata(pkgInfo: PackageInfo): ApkPackageMetadata? {
    val pkgName = pkgInfo.packageName?.takeIf { it.isNotBlank() } ?: return null
    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      pkgInfo.longVersionCode
    } else {
      pkgInfo.versionCode.toLong()
    }
    val certDigests = mutableSetOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      val signingInfo = pkgInfo.signingInfo
      if (signingInfo != null) {
        val signatures = if (signingInfo.hasMultipleSigners()) {
          signingInfo.apkContentsSigners
        } else {
          signingInfo.signingCertificateHistory
        }
        signatures?.forEach { sig ->
          certDigests.add(sha256Hex(sig.toByteArray()))
        }
      }
    } else {
      pkgInfo.signatures?.forEach { sig ->
        certDigests.add(sha256Hex(sig.toByteArray()))
      }
    }
    return ApkPackageMetadata(
      packageName = pkgName,
      versionCode = versionCode,
      signingCertSha256Digests = certDigests
    )
  }

  private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(Locale.US, it) }
  }
}

enum class ApkVerificationFailureCode {
  FILE_MISSING_OR_EMPTY,
  FILE_TOO_LARGE,
  INVALID_APK_ARCHIVE,
  SHA256_MISMATCH,
  PACKAGE_NAME_MISMATCH,
  VERSION_DOWNGRADE,
  SIGNING_CERT_MISMATCH,
  INSTALLED_CERT_UNAVAILABLE
}

sealed interface ApkVerificationResult {
  data class Verified(
    val file: File,
    val sha256Hex: String,
    val fileSizeBytes: Long,
    val archiveVersionCode: Long
  ) : ApkVerificationResult

  data class Failed(
    val code: ApkVerificationFailureCode,
    val message: String
  ) : ApkVerificationResult
}

/**
 * Verifies every downloaded APK before Android PackageInstaller can ever be invoked:
 * 1. Non-empty file within size limits & valid ZIP/APK magic header (`PK\x03\x04`).
 * 2. Constant-time SHA-256 digest match against trusted Firestore `apkSha256`.
 * 3. Exact package name match (`archive.packageName == installed.packageName`).
 * 4. Anti-downgrade check (`archiveVersionCode >= expectedVersionCode` and `> installedVersionCode`).
 * 5. Signing certificate match against the currently installed app so user data & session survive cleanly.
 *
 * Any APK failing verification is immediately deleted from disk.
 */
class AppUpdateVerifier(
  private val signatureInspector: ApkSignatureInspector = AndroidPackageApkSignatureInspector()
) {

  fun verifyDownloadedApk(
    context: Context,
    apkFile: File,
    expectedSha256: String,
    expectedMinVersionCode: Int,
    installedVersionCode: Int
  ): ApkVerificationResult {
    fun reject(code: ApkVerificationFailureCode, message: String): ApkVerificationResult.Failed {
      runCatching { if (apkFile.exists()) apkFile.delete() }
      return ApkVerificationResult.Failed(code = code, message = message)
    }

    if (!apkFile.exists() || !apkFile.isFile) {
      return reject(
        ApkVerificationFailureCode.FILE_MISSING_OR_EMPTY,
        "Downloaded update file is missing. Please retry the download."
      )
    }

    val fileSize = apkFile.length()
    if (fileSize <= 4L) {
      return reject(
        ApkVerificationFailureCode.FILE_MISSING_OR_EMPTY,
        "Downloaded update file is empty or incomplete. Please retry."
      )
    }
    if (fileSize > AppUpdateValidator.MAX_APK_SIZE_BYTES) {
      return reject(
        ApkVerificationFailureCode.FILE_TOO_LARGE,
        "Downloaded update file exceeds the allowed size limit and was rejected."
      )
    }

    // 1. Validate ZIP/APK magic bytes ("PK\x03\x04")
    if (!hasZipMagicHeader(apkFile)) {
      return reject(
        ApkVerificationFailureCode.INVALID_APK_ARCHIVE,
        "The downloaded file is not a valid Android APK package. Please retry or contact your administrator."
      )
    }

    // 2. Validate SHA-256 against trusted Firestore checksum (constant-time byte comparison)
    val normalizedExpected = AppUpdateValidator.normalizeSha256(expectedSha256)
    if (!AppUpdateValidator.isValidSha256(normalizedExpected)) {
      return reject(
        ApkVerificationFailureCode.SHA256_MISMATCH,
        "Update checksum metadata is invalid. Installation has been blocked for your safety."
      )
    }

    val actualBytes = try {
      computeFileSha256Bytes(apkFile)
    } catch (_: Exception) {
      return reject(
        ApkVerificationFailureCode.INVALID_APK_ARCHIVE,
        "Unable to read downloaded APK for checksum verification. Please retry."
      )
    }
    val expectedBytes = hexToBytes(normalizedExpected)
    if (!MessageDigest.isEqual(actualBytes, expectedBytes)) {
      return reject(
        ApkVerificationFailureCode.SHA256_MISMATCH,
        "Security check failed: downloaded APK checksum (SHA-256) does not match the official release. Installation was blocked."
      )
    }
    val actualHex = actualBytes.joinToString("") { "%02x".format(Locale.US, it) }

    // 3. Inspect installed app & downloaded APK metadata/signing certificates
    val installedMeta = signatureInspector.inspectInstalledApp(context)
      ?: return reject(
        ApkVerificationFailureCode.INSTALLED_CERT_UNAVAILABLE,
        "Unable to verify the installed app signature. Installation was blocked."
      )
    if (installedMeta.signingCertSha256Digests.isEmpty()) {
      return reject(
        ApkVerificationFailureCode.INSTALLED_CERT_UNAVAILABLE,
        "Installed app signing certificate could not be read. Installation was blocked."
      )
    }

    val archiveMeta = signatureInspector.inspectApkArchive(context, apkFile)
      ?: return reject(
        ApkVerificationFailureCode.INVALID_APK_ARCHIVE,
        "The downloaded APK could not be parsed or appears corrupted. Installation was blocked."
      )

    // 4. Exact Application ID / Package Name match
    if (archiveMeta.packageName != installedMeta.packageName) {
      return reject(
        ApkVerificationFailureCode.PACKAGE_NAME_MISMATCH,
        "Security check failed: APK package name does not match Nursing Library. Installation was blocked."
      )
    }

    // 5. Anti-downgrade version code verification
    if (archiveMeta.versionCode < expectedMinVersionCode.toLong() ||
      archiveMeta.versionCode <= installedVersionCode.toLong()
    ) {
      return reject(
        ApkVerificationFailureCode.VERSION_DOWNGRADE,
        "Security check failed: downloaded APK version (${archiveMeta.versionCode}) is not newer than the installed version ($installedVersionCode). Installation was blocked."
      )
    }

    // 6. Signing certificate match (compatible key lineage required to preserve user data)
    val matchingCerts = archiveMeta.signingCertSha256Digests.intersect(installedMeta.signingCertSha256Digests)
    if (archiveMeta.signingCertSha256Digests.isEmpty() || matchingCerts.isEmpty()) {
      return reject(
        ApkVerificationFailureCode.SIGNING_CERT_MISMATCH,
        "Security check failed: APK signing certificate does not match the installed Nursing Library app. Installation was blocked."
      )
    }

    return ApkVerificationResult.Verified(
      file = apkFile,
      sha256Hex = actualHex,
      fileSizeBytes = fileSize,
      archiveVersionCode = archiveMeta.versionCode
    )
  }

  private fun hasZipMagicHeader(file: File): Boolean {
    return try {
      FileInputStream(file).use { input ->
        val header = ByteArray(4)
        val read = input.read(header)
        read == 4 &&
          header[0] == 0x50.toByte() && // 'P'
          header[1] == 0x4B.toByte() && // 'K'
          header[2] == 0x03.toByte() &&
          header[3] == 0x04.toByte()
      }
    } catch (_: Exception) {
      false
    }
  }

  companion object {
    fun computeFileSha256Bytes(file: File): ByteArray {
      val digest = MessageDigest.getInstance("SHA-256")
      val buffer = ByteArray(16 * 1024)
      FileInputStream(file).use { input ->
        while (true) {
          val read = input.read(buffer)
          if (read <= 0) break
          digest.update(buffer, 0, read)
        }
      }
      return digest.digest()
    }

    fun computeFileSha256Hex(file: File): String {
      return computeFileSha256Bytes(file).joinToString("") { "%02x".format(Locale.US, it) }
    }

    fun computeBytesSha256Hex(data: ByteArray): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(data)
      return digest.joinToString("") { "%02x".format(Locale.US, it) }
    }

    private fun hexToBytes(hex: String): ByteArray {
      val len = hex.length
      val out = ByteArray(len / 2)
      var i = 0
      while (i < len) {
        out[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
        i += 2
      }
      return out
    }
  }
}
