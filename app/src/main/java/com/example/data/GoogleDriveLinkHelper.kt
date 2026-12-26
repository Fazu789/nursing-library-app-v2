package com.example.data

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * Storage / distribution source for a Nursing Library book.
 */
enum class BookSourceType(val label: String) {
  CATALOG("Catalog"),
  GOOGLE_DRIVE("Google Drive");

  companion object {
    fun fromString(raw: String?): BookSourceType {
      if (raw.isNullOrBlank()) return CATALOG
      return values().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: CATALOG
    }
  }
}

/**
 * Explicit PDF link and live file-accessibility verification states.
 * URL format validation NEVER sets [PDF_VERIFIED] on its own.
 */
enum class PdfVerificationStatus(val label: String) {
  UNVERIFIED("Not Verified"),
  LINK_FORMAT_VALID("Link format valid"),
  ACCESSIBILITY_PENDING("File accessibility pending"),
  PDF_VERIFIED("PDF verified"),
  ACCESS_DENIED("Access denied"),
  LINK_NOT_FOUND("Link expired or unavailable"),
  QUOTA_EXCEEDED("Quota or rate limit reached"),
  TEMPORARY_ERROR("Temporary Google Drive error"),
  UNSUPPORTED_RESPONSE("Unsupported response"),
  DOWNLOAD_RESTRICTED("Download restricted"),
  INVALID_LINK("Invalid Google Drive link");

  companion object {
    fun fromString(raw: String?): PdfVerificationStatus {
      if (raw.isNullOrBlank()) return UNVERIFIED
      return values().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: UNVERIFIED
    }
  }
}

/**
 * Result of parsing and syntax-validating a Google Drive sharing link.
 */
data class DriveLinkParseResult(
  val isValidFormat: Boolean,
  val driveFileId: String?,
  val normalizedShareUrl: String?,
  val directDownloadUrl: String?,
  val status: PdfVerificationStatus,
  val message: String
)

/**
 * Fine-grained in-memory classification for Google Drive HTTP responses.
 * Kept separate from [PdfVerificationStatus] so Firestore security rules'
 * allowed status list remains strictly unchanged.
 */
enum class DriveResponseClassification(val label: String) {
  PUBLIC_PDF("Public PDF"),
  CONFIRMATION_REQUIRED("Google Drive confirmation required"),
  PERMISSION_DENIED("Permission denied"),
  FILE_NOT_FOUND("File not found"),
  RATE_LIMITED("Rate limited"),
  NETWORK_TIMEOUT("Network timeout"),
  TEMPORARY_SERVER_ERROR("Temporary server error"),
  DOWNLOAD_DISABLED_BY_OWNER("Download disabled by owner"),
  INVALID_OR_NON_PDF("Invalid or non-PDF response"),
  INVALID_URL("Invalid URL"),
  NETWORK_ERROR("Network error")
}

/**
 * Result of classifying a non-PDF Google Drive HTTP response.
 */
data class DriveClassificationResult(
  val status: PdfVerificationStatus,
  val classification: DriveResponseClassification,
  val message: String,
  val requiresConfirmation: Boolean = false
)

/**
 * Result of live HTTP accessibility testing against a Google Drive PDF link.
 */
data class DriveAccessibilityResult(
  val status: PdfVerificationStatus,
  val message: String,
  val driveFileId: String?,
  val normalizedShareUrl: String?,
  val directDownloadUrl: String?,
  val contentLengthBytes: Long = -1L,
  val httpCode: Int? = null,
  val attemptsMade: Int = 1,
  val retryAfterMs: Long? = null,
  val classification: DriveResponseClassification = DriveResponseClassification.INVALID_OR_NON_PDF,
  val mimeType: String? = null,
  val confirmationUrl: String? = null,
  val requiresConfirmation: Boolean = false
)

/**
 * Parsed Google Drive large-file virus-scan confirmation action supporting both GET URLs
 * and POST `<form>` submissions while preserving extracted form fields.
 */
data class DriveConfirmationAction(
  val url: String,
  val method: String = "GET",
  val formFields: Map<String, String> = emptyMap()
) {
  fun loopKey(): String {
    val sortedFields = formFields.entries
      .sortedBy { it.key }
      .joinToString("&") { (k, v) -> "$k=$v" }
    return "${method.uppercase(Locale.US)}|$url|$sortedFields"
  }
}

/**
 * Parses, validates, and honestly tests Google Drive public PDF links while safely handling
 * Google Drive's large-file virus-scan confirmation pages (100 MB–500 MB+) without bypassing
 * authentication, owner-disabled downloads, permissions, or quota limits.
 */
object GoogleDriveLinkHelper {

  const val GOOGLE_DRIVE_UNAVAILABLE_MESSAGE =
    "Unable to open this PDF inside Nursing Library. The Google Drive file may require permission or may have download restrictions."

  const val DEFAULT_MAX_TRANSIENT_RETRIES = 2
  const val DEFAULT_MAX_RETRY_AFTER_MS = 10_000L
  const val MAX_CONFIRMATION_HOPS = 2
  const val MAX_CONFIRMATION_HTML_BYTES = 64 * 1024 // 64 KB bounded buffer for Drive HTML confirmation pages
  const val VERIFY_RANGE_HEADER = "bytes=0-2047"
  private const val VERIFY_HEADER_READ_BYTES = 4096
  private const val EARLY_CANCEL_THRESHOLD_BYTES = 8192L

  private val FILE_ID_PATTERN = Regex("^[A-Za-z0-9_-]{10,128}$")
  private val FILE_D_PATH_PATTERN = Regex("^/file/d/([A-Za-z0-9_-]{10,128})(?:/.*)?$")
  private val FORM_TAG_REGEX = Regex(
    """<form\b([^>]*)>(.*?)</form>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
  )
  private val INPUT_TAG_REGEX = Regex("""<input\b([^>]*)/?>""", RegexOption.IGNORE_CASE)
  private val ANCHOR_TAG_REGEX = Regex(
    """<a\b([^>]*)>(.*?)</a>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
  )
  private val HTML_ATTR_REGEX = Regex(
    """([a-zA-Z_:][a-zA-Z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))"""
  )
  private val HTML_SIZE_HINT_REGEX = Regex(
    """\(\s*(\d+(?:\.\d+)?)\s*([KMGTP])B?\s*\)""",
    RegexOption.IGNORE_CASE
  )
  private val ALLOWED_HOSTS = setOf(
    "drive.google.com",
    "drive.usercontent.google.com",
    "docs.google.com"
  )

  private val defaultClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(25, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  /**
   * Builds the standard public Google Drive direct-download URL for a given file ID.
   * Does not inject any bypass tokens or confirmation overrides.
   */
  fun buildDirectDownloadUrl(driveFileId: String): String =
    "https://drive.google.com/uc?export=download&id=$driveFileId"

  /**
   * Builds the canonical Google Drive share URL for display/storage.
   */
  fun buildNormalizedShareUrl(driveFileId: String): String =
    "https://drive.google.com/file/d/$driveFileId/view?usp=sharing"

  /**
   * Validates Google Drive URL format and extracts `driveFileId`.
   * NEVER marks a link as [PdfVerificationStatus.PDF_VERIFIED] from syntax alone.
   */
  fun parseGoogleDriveLink(rawUrl: String?): DriveLinkParseResult {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isBlank()) {
      return DriveLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        directDownloadUrl = null,
        status = PdfVerificationStatus.INVALID_LINK,
        message = "Google Drive public share link is required."
      )
    }

    if (trimmed.any { it.isWhitespace() }) {
      return DriveLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        directDownloadUrl = null,
        status = PdfVerificationStatus.INVALID_LINK,
        message = "Google Drive link must not contain spaces."
      )
    }

    val uri = try {
      Uri.parse(trimmed)
    } catch (_: Exception) {
      return DriveLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        directDownloadUrl = null,
        status = PdfVerificationStatus.INVALID_LINK,
        message = "Malformed URL. Paste a valid https://drive.google.com/... PDF sharing link."
      )
    }

    val scheme = uri.scheme?.lowercase(Locale.US)
    val host = uri.host?.lowercase(Locale.US)
    if (scheme != "https" || host == null || host !in ALLOWED_HOSTS) {
      return DriveLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        directDownloadUrl = null,
        status = PdfVerificationStatus.INVALID_LINK,
        message = "Only HTTPS Google Drive links (drive.google.com) are supported."
      )
    }

    val fileId = extractDriveFileId(uri, host)
    if (fileId == null || !FILE_ID_PATTERN.matches(fileId)) {
      return DriveLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        directDownloadUrl = null,
        status = PdfVerificationStatus.INVALID_LINK,
        message = "Could not extract a valid Google Drive File ID. Use a link like https://drive.google.com/file/d/FILE_ID/view?usp=sharing."
      )
    }

    return DriveLinkParseResult(
      isValidFormat = true,
      driveFileId = fileId,
      normalizedShareUrl = buildNormalizedShareUrl(fileId),
      directDownloadUrl = buildDirectDownloadUrl(fileId),
      status = PdfVerificationStatus.LINK_FORMAT_VALID,
      message = "Link format valid (File ID extracted). Run live accessibility test to verify PDF."
    )
  }

  private fun extractDriveFileId(uri: Uri, host: String): String? {
    val path = uri.path.orEmpty()

    val fileDMatch = FILE_D_PATH_PATTERN.matchEntire(path)
    if (fileDMatch != null) {
      return fileDMatch.groupValues[1]
    }

    if (host == "drive.google.com" && (path == "/open" || path == "/uc")) {
      return uri.getQueryParameter("id")?.trim()
    }
    if (host == "drive.usercontent.google.com" && (path == "/download" || path == "/u/0/uc")) {
      return uri.getQueryParameter("id")?.trim()
    }

    return null
  }

  /**
   * Reads at most [maxBytes] from [inputStream] into a bounded buffer to prevent OOM
   * on unexpectedly huge error/HTML responses.
   */
  fun readBoundedBytes(inputStream: InputStream?, maxBytes: Int = 4096): Pair<ByteArray, Int> {
    if (inputStream == null || maxBytes <= 0) return ByteArray(0) to 0
    val buf = ByteArray(maxBytes)
    var total = 0
    while (total < maxBytes) {
      val read = inputStream.read(buf, total, maxBytes - total)
      if (read <= 0) break
      total += read
    }
    return buf to total
  }

  /**
   * Checks whether the leading bytes contain the `%PDF-` signature and are not an HTML document.
   */
  fun hasPdfMagicHeader(bytes: ByteArray, length: Int = bytes.size): Boolean {
    val len = length.coerceAtMost(bytes.size)
    if (len < 5) return false
    if (isLikelyHtmlBytes(bytes, len)) return false
    val scanLimit = len.coerceAtMost(1024)
    val header = String(bytes, 0, scanLimit, Charsets.ISO_8859_1)
    return header.contains("%PDF-")
  }

  /**
   * Checks whether an existing local file starts with a valid `%PDF-` signature and is non-empty.
   */
  fun hasValidPdfFileSignature(file: File): Boolean {
    if (!file.exists() || !file.isFile || file.length() < 5L) return false
    return try {
      val buf = ByteArray(1024)
      val read = file.inputStream().use { it.read(buf) }
      read >= 5 && hasPdfMagicHeader(buf, read)
    } catch (_: Exception) {
      false
    }
  }

  /**
   * Checks whether the trailing bytes of a completed PDF file contain `%%EOF`.
   * Uses `RandomAccessFile` to inspect only the tail (bounded memory, safe for 200+ MB PDFs).
   */
  fun hasPdfEndOfFileMarker(file: File, tailWindowBytes: Int = 4096): Boolean {
    if (!file.exists() || !file.isFile || file.length() < 10L) return false
    return try {
      RandomAccessFile(file, "r").use { raf ->
        val fileLen = raf.length()
        val window = minOf(fileLen, tailWindowBytes.toLong()).toInt()
        raf.seek(fileLen - window)
        val tail = ByteArray(window)
        raf.readFully(tail)
        String(tail, Charsets.ISO_8859_1).contains("%%EOF")
      }
    } catch (_: Exception) {
      false
    }
  }

  /**
   * Full integrity validation for a completed local PDF file: verifies leading `%PDF-` header
   * and trailing `%%EOF` marker in bounded memory (safe for 50–200 MB PDFs).
   */
  fun hasCompleteValidPdfFile(file: File): Boolean {
    return hasValidPdfFileSignature(file) && hasPdfEndOfFileMarker(file)
  }

  /**
   * Detects HTML responses (such as Google Drive login, permission, or virus-scan pages)
   * so they are never saved as `.pdf` or passed to `PdfRenderer`.
   */
  fun isLikelyHtmlBytes(bytes: ByteArray, length: Int = bytes.size): Boolean {
    val len = length.coerceAtMost(bytes.size).coerceAtMost(512)
    if (len <= 0) return false
    val prefix = String(bytes, 0, len, Charsets.UTF_8).trimStart().lowercase(Locale.US)
    return prefix.startsWith("<!doctype html") ||
      prefix.startsWith("<html") ||
      prefix.startsWith("<head") ||
      prefix.startsWith("<body") ||
      prefix.startsWith("<script") ||
      prefix.contains("<title>google drive")
  }

  /**
   * Parses HTTP `Retry-After` header (delta-seconds or IMF-fixdate) into bounded milliseconds.
   * Returns `null` when the header is missing or unparseable.
   */
  fun parseRetryAfterMillis(
    headerValue: String?,
    nowMillis: Long = System.currentTimeMillis(),
    maxDelayMs: Long = DEFAULT_MAX_RETRY_AFTER_MS
  ): Long? {
    val trimmed = headerValue?.trim().orEmpty()
    if (trimmed.isBlank()) return null

    // Delta-seconds format (e.g., "2", "10")
    trimmed.toLongOrNull()?.let { seconds ->
      return (seconds.coerceAtLeast(0L) * 1000L).coerceAtMost(maxDelayMs)
    }

    // HTTP-date format (RFC 7231 IMF-fixdate)
    return try {
      val formatter = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("GMT")
      }
      val target = formatter.parse(trimmed)?.time ?: return null
      (target - nowMillis).coerceIn(0L, maxDelayMs)
    } catch (_: Exception) {
      null
    }
  }

  fun isTransientHttpCode(code: Int): Boolean {
    return code == 429 || code in 500..599
  }

  fun isTransientNetworkException(error: Throwable): Boolean {
    if (error is CancellationException || error is SSLException) return false
    return error is SocketTimeoutException ||
      error is ConnectException ||
      error is UnknownHostException ||
      (error is IOException && !isLowStorageException(error))
  }

  fun isLowStorageException(error: Throwable): Boolean {
    val msg = generateSequence(error) { it.cause }
      .mapNotNull { it.message?.lowercase(Locale.US) }
      .joinToString(" ")
    return msg.contains("enospc") ||
      msg.contains("no space left") ||
      msg.contains("not enough space") ||
      msg.contains("disk full") ||
      msg.contains("insufficient storage")
  }

  /**
   * Computes bounded retry delay, honoring `Retry-After` when present and falling back to
   * bounded exponential backoff (`600ms`, `1500ms`).
   */
  fun computeBoundedRetryDelayMs(
    attemptIndex: Int,
    retryAfterHeader: String? = null,
    maxDelayMs: Long = DEFAULT_MAX_RETRY_AFTER_MS
  ): Long {
    val parsed = parseRetryAfterMillis(retryAfterHeader, maxDelayMs = maxDelayMs)
    if (parsed != null) return parsed
    val backoff = when (attemptIndex) {
      0 -> 600L
      1 -> 1500L
      else -> 3000L
    }
    return backoff.coerceAtMost(maxDelayMs)
  }

  /**
   * Returns `true` only when [url] uses HTTPS and points to an allowlisted Google Drive host.
   */
  fun isAllowedDriveUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val parsed = url.trim().toHttpUrlOrNull() ?: return false
    return parsed.scheme.equals("https", ignoreCase = true) &&
      parsed.host.lowercase(Locale.US) in ALLOWED_HOSTS
  }

  /**
   * Returns `true` if the HTTP `Content-Type` header indicates an HTML response.
   */
  fun isHtmlContentType(contentType: String?): Boolean {
    val lower = contentType.orEmpty().lowercase(Locale.US)
    return lower.contains("text/html") || lower.contains("application/xhtml+xml")
  }

  /**
   * Detects explicit owner-disabled download messages (distinct from large-file virus-scan confirmation).
   */
  fun isOwnerDownloadDisabledMessage(lowerBody: String): Boolean {
    return lowerBody.contains("download disabled") ||
      lowerBody.contains("downloads are disabled") ||
      lowerBody.contains("downloading is disabled") ||
      lowerBody.contains("owner has disabled download") ||
      lowerBody.contains("owner disabled download") ||
      lowerBody.contains("viewer cannot download") ||
      lowerBody.contains("cannot be downloaded")
  }

  /**
   * Detects Google Drive's large-file virus-scan confirmation HTML page (both modern
   * `drive.usercontent.google.com/download` `<form id="download-form">` and legacy `confirm=` links).
   * Returns `false` for permission-denied, quota-exceeded, and owner-disabled download pages.
   */
  fun isGoogleDriveConfirmationPage(html: String, finalUrl: String? = null): Boolean {
    if (html.isBlank()) return false
    val lowerBody = html.lowercase(Locale.US)
    val lowerUrl = finalUrl.orEmpty().lowercase(Locale.US)

    if (lowerUrl.contains("accounts.google.com") ||
      lowerBody.contains("accounts.google.com") ||
      lowerBody.contains("you need access") ||
      lowerBody.contains("request access") ||
      lowerBody.contains("sign in to continue") ||
      lowerBody.contains("access denied")
    ) {
      return false
    }

    if (lowerBody.contains("quota exceeded") ||
      lowerBody.contains("too many users have viewed") ||
      lowerBody.contains("download quota is exceeded") ||
      lowerBody.contains("rate limit")
    ) {
      return false
    }

    if (isOwnerDownloadDisabledMessage(lowerBody)) {
      return false
    }

    val looksLikeHtml = lowerBody.contains("<html") ||
      lowerBody.contains("<!doctype html") ||
      lowerBody.contains("<form") ||
      lowerBody.contains("<a ") ||
      lowerBody.contains("<title")

    if (!looksLikeHtml) return false

    return lowerBody.contains("virus scan") ||
      lowerBody.contains("can't scan this file") ||
      lowerBody.contains("cannot scan this file") ||
      lowerBody.contains("too large for google to scan") ||
      lowerBody.contains("download anyway") ||
      lowerBody.contains("id=\"download-form\"") ||
      lowerBody.contains("id='download-form'") ||
      lowerBody.contains("uc-download-link") ||
      (lowerBody.contains("drive.usercontent.google.com/download") && lowerBody.contains("<form")) ||
      (lowerBody.contains("confirm=") && (lowerBody.contains("export=download") || lowerBody.contains("uc?")))
  }

  /**
   * Extracts a safe, allowlisted HTTPS confirmation download action (GET URL or POST form)
   * from Google Drive's large-file virus-scan confirmation HTML or `download_warning_*` cookies.
   * Rejects any URL that is not HTTPS on [ALLOWED_HOSTS].
   */
  fun extractGoogleDriveConfirmationAction(
    html: String,
    finalUrl: String,
    fallbackFileId: String? = null,
    cookies: Map<String, String> = emptyMap()
  ): DriveConfirmationAction? {
    val baseHttpUrl = finalUrl.toHttpUrlOrNull()

    // Pattern A: Modern Google Drive `<form id="download-form" action="https://drive.usercontent.google.com/download">`
    val formMatches = FORM_TAG_REGEX.findAll(html).toList()
    val prioritizedForms = formMatches.sortedByDescending { match ->
      val attrs = parseHtmlAttributes(match.groupValues[1])
      val id = attrs["id"].orEmpty().lowercase(Locale.US)
      val action = attrs["action"].orEmpty().lowercase(Locale.US)
      when {
        id == "download-form" -> 3
        action.contains("drive.usercontent.google.com/download") -> 2
        action.contains("/uc") || action.contains("/download") -> 1
        else -> 0
      }
    }

    for (formMatch in prioritizedForms) {
      val formAttrs = parseHtmlAttributes(formMatch.groupValues[1])
      val formBody = formMatch.groupValues[2]
      val formId = formAttrs["id"].orEmpty().lowercase(Locale.US)
      val rawAction = formAttrs["action"]?.let { unescapeHtmlAttribute(it) }?.trim().orEmpty()
      val formMethod = if (formAttrs["method"]?.trim()?.equals("post", ignoreCase = true) == true) {
        "POST"
      } else {
        "GET"
      }

      val resolvedAction: HttpUrl? = when {
        rawAction.isNotEmpty() -> {
          baseHttpUrl?.resolve(rawAction) ?: rawAction.toHttpUrlOrNull()
        }
        formId == "download-form" -> baseHttpUrl
        else -> null
      }

      if (resolvedAction == null) continue
      if (!isAllowedDriveUrl(resolvedAction.toString())) continue

      val existingQueryNames = resolvedAction.queryParameterNames.toMutableSet()
      val parsedFields = LinkedHashMap<String, String>()
      var hasConfirmOrDownloadSignal = formId == "download-form" ||
        resolvedAction.queryParameter("confirm") != null ||
        resolvedAction.encodedPath.contains("/download")

      for (inputMatch in INPUT_TAG_REGEX.findAll(formBody)) {
        val attrs = parseHtmlAttributes(inputMatch.groupValues[1])
        val type = attrs["type"]?.lowercase(Locale.US).orEmpty()
        if (type == "submit" || type == "button" || type == "reset" || type == "image") continue
        val name = attrs["name"]?.let { unescapeHtmlAttribute(it) }?.trim().orEmpty()
        if (name.isEmpty()) continue
        val value = attrs["value"]?.let { unescapeHtmlAttribute(it) }.orEmpty()

        if (name.equals("confirm", ignoreCase = true) ||
          name.equals("uuid", ignoreCase = true) ||
          name.equals("at", ignoreCase = true)
        ) {
          hasConfirmOrDownloadSignal = true
        }
        parsedFields[name] = value
      }

      if (formMethod == "POST") {
        val postFields = LinkedHashMap<String, String>(parsedFields)
        if (!existingQueryNames.contains("id") && !postFields.containsKey("id") && !fallbackFileId.isNullOrBlank()) {
          postFields["id"] = fallbackFileId
        }
        if (!existingQueryNames.contains("export") && !postFields.containsKey("export") &&
          (resolvedAction.encodedPath.contains("/uc") || resolvedAction.encodedPath.contains("/download"))
        ) {
          postFields["export"] = "download"
        }
        val postUrl = resolvedAction.toString()
        if (hasConfirmOrDownloadSignal && isAllowedDriveUrl(postUrl)) {
          return DriveConfirmationAction(
            url = postUrl,
            method = "POST",
            formFields = postFields
          )
        }
      } else {
        val urlBuilder = resolvedAction.newBuilder()
        for ((name, value) in parsedFields) {
          if (name in existingQueryNames) {
            urlBuilder.removeAllQueryParameters(name)
          }
          urlBuilder.addQueryParameter(name, value)
          existingQueryNames.add(name)
        }

        if (!existingQueryNames.contains("id") && !fallbackFileId.isNullOrBlank()) {
          urlBuilder.addQueryParameter("id", fallbackFileId)
        }
        if (!existingQueryNames.contains("export") &&
          (resolvedAction.encodedPath.contains("/uc") || resolvedAction.encodedPath.contains("/download"))
        ) {
          urlBuilder.addQueryParameter("export", "download")
        }

        val built = urlBuilder.build().toString()
        if (hasConfirmOrDownloadSignal && isAllowedDriveUrl(built)) {
          return DriveConfirmationAction(
            url = built,
            method = "GET"
          )
        }
      }
    }

    // Pattern B: Legacy `<a id="uc-download-link" href="/uc?export=download&confirm=XXXX&id=...">`
    val anchorMatches = ANCHOR_TAG_REGEX.findAll(html).toList()
    val prioritizedAnchors = anchorMatches.sortedByDescending { match ->
      val attrs = parseHtmlAttributes(match.groupValues[1])
      val id = attrs["id"].orEmpty().lowercase(Locale.US)
      val href = attrs["href"].orEmpty().lowercase(Locale.US)
      when {
        id == "uc-download-link" -> 3
        href.contains("confirm=") -> 2
        href.contains("drive.usercontent.google.com/download") -> 1
        else -> 0
      }
    }
    for (anchorMatch in prioritizedAnchors) {
      val attrs = parseHtmlAttributes(anchorMatch.groupValues[1])
      val id = attrs["id"].orEmpty().lowercase(Locale.US)
      val rawHref = attrs["href"]?.let { unescapeHtmlAttribute(it) }?.trim().orEmpty()
      if (rawHref.isEmpty()) continue
      val resolved = baseHttpUrl?.resolve(rawHref) ?: rawHref.toHttpUrlOrNull() ?: continue
      val candidate = resolved.toString()
      val looksLikeConfirmLink = id == "uc-download-link" ||
        resolved.queryParameter("confirm") != null ||
        candidate.contains("confirm=", ignoreCase = true)
      if (looksLikeConfirmLink && isAllowedDriveUrl(candidate)) {
        return DriveConfirmationAction(url = candidate, method = "GET")
      }
    }

    // Pattern C: Legacy `download_warning_*` cookie paired with known file ID
    val warningToken = cookies.entries
      .firstOrNull { (k, v) -> k.startsWith("download_warning", ignoreCase = true) && v.isNotBlank() }
      ?.value
    val resolvedFileId = fallbackFileId?.takeIf { it.isNotBlank() }
      ?: baseHttpUrl?.queryParameter("id")?.takeIf { FILE_ID_PATTERN.matches(it) }
    if (!warningToken.isNullOrBlank() && !resolvedFileId.isNullOrBlank()) {
      val cookieUrl = "https://drive.google.com/uc".toHttpUrlOrNull()
        ?.newBuilder()
        ?.addQueryParameter("export", "download")
        ?.addQueryParameter("id", resolvedFileId)
        ?.addQueryParameter("confirm", warningToken)
        ?.build()
        ?.toString()
      if (cookieUrl != null && isAllowedDriveUrl(cookieUrl)) {
        return DriveConfirmationAction(url = cookieUrl, method = "GET")
      }
    }

    return null
  }

  /**
   * Extracts a safe, allowlisted HTTPS confirmation download URL from Google Drive's large-file
   * virus-scan confirmation HTML or `download_warning_*` cookies.
   * For POST forms, form fields are appended as query parameters for backwards compatibility;
   * HTTP callers should prefer [extractGoogleDriveConfirmationAction] to preserve POST semantics.
   */
  fun extractGoogleDriveConfirmationUrl(
    html: String,
    finalUrl: String,
    fallbackFileId: String? = null,
    cookies: Map<String, String> = emptyMap()
  ): String? {
    val action = extractGoogleDriveConfirmationAction(html, finalUrl, fallbackFileId, cookies)
      ?: return null
    if (action.method != "POST" || action.formFields.isEmpty()) {
      return action.url
    }
    val base = action.url.toHttpUrlOrNull() ?: return action.url
    val builder = base.newBuilder()
    val existing = base.queryParameterNames.toMutableSet()
    for ((name, value) in action.formFields) {
      if (name in existing) builder.removeAllQueryParameters(name)
      builder.addQueryParameter(name, value)
      existing.add(name)
    }
    return builder.build().toString().takeIf { isAllowedDriveUrl(it) }
  }

  /**
   * Attempts to extract a fallback human-readable file size hint from Google Drive's
   * virus-scan confirmation page (for example, `textbook.pdf (245M)` or `(1.2 GB)`).
   */
  fun parseFileSizeFromConfirmationHtml(html: String): Long? {
    val match = HTML_SIZE_HINT_REGEX.find(html) ?: return null
    val value = match.groupValues[1].toDoubleOrNull() ?: return null
    if (value <= 0.0) return null
    val unit = match.groupValues[2].uppercase(Locale.US)
    val multiplier = when (unit) {
      "K" -> 1024.0
      "M" -> 1024.0 * 1024.0
      "G" -> 1024.0 * 1024.0 * 1024.0
      "T" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
      "P" -> 1024.0 * 1024.0 * 1024.0 * 1024.0 * 1024.0
      else -> return null
    }
    val bytes = (value * multiplier).toLong()
    return bytes.takeIf { it > 0L }
  }

  /**
   * Collects `Set-Cookie` name/value pairs across the OkHttp response and any redirect prior responses.
   */
  fun extractCookiesFromResponseChain(
    response: Response,
    existing: Map<String, String> = emptyMap()
  ): Map<String, String> {
    val merged = LinkedHashMap<String, String>(existing)
    val chain = generateSequence(response) { it.priorResponse }.toList().asReversed()
    for (hop in chain) {
      for (header in hop.headers("Set-Cookie")) {
        val pair = header.substringBefore(';').trim()
        val eqIdx = pair.indexOf('=')
        if (eqIdx <= 0) continue
        val name = pair.substring(0, eqIdx).trim()
        val value = pair.substring(eqIdx + 1).trim()
        if (name.isEmpty()) continue
        if (value.isEmpty()) {
          merged.remove(name)
        } else {
          merged[name] = value
        }
      }
    }
    return merged
  }

  fun formatCookieHeader(cookies: Map<String, String>): String? {
    if (cookies.isEmpty()) return null
    return cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }
  }

  private fun parseHtmlAttributes(attrText: String): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for (m in HTML_ATTR_REGEX.findAll(attrText)) {
      val name = m.groupValues[1].lowercase(Locale.US)
      val value = when {
        m.groups[2] != null -> m.groupValues[2]
        m.groups[3] != null -> m.groupValues[3]
        else -> m.groupValues[4]
      }
      result[name] = value
    }
    return result
  }

  private fun unescapeHtmlAttribute(raw: String): String {
    return raw
      .replace("&amp;", "&")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&quot;", "\"")
      .replace("&#39;", "'")
      .replace("&#x27;", "'")
  }

  /**
   * Result wrapper returned by [executeWithDriveConfirmationHandling] containing the final
   * response (with any buffered HTML preserved), whether a virus-scan confirmation hop occurred,
   * and any optional size hint parsed from the confirmation page.
   */
  data class DriveConfirmationExecution(
    val response: Response,
    val call: Call,
    val requiresConfirmation: Boolean,
    val confirmationUrl: String? = null,
    val confirmationSizeHintBytes: Long? = null,
    val confirmationBlockedReason: String? = null
  )

  /**
   * Executes an HTTP GET against a PDF URL and safely follows Google Drive's large-file
   * virus-scan confirmation page (`drive.usercontent.google.com/download` form, legacy `confirm=`
   * links, and `download_warning_*` cookies) while enforcing HTTPS + [ALLOWED_HOSTS].
   *
   * Never buffers PDF streams in memory — only reads up to [MAX_CONFIRMATION_HTML_BYTES] when
   * the server actually responds with HTML instead of PDF bytes.
   */
  fun executeWithDriveConfirmationHandling(
    client: OkHttpClient,
    initialUrl: String,
    fallbackFileId: String? = null,
    rangeHeader: String? = null,
    ifRangeHeader: String? = null,
    acceptEncodingIdentity: Boolean = false,
    isGoogleDriveSource: Boolean = true,
    maxConfirmationHops: Int = MAX_CONFIRMATION_HOPS,
    onCallCreated: ((Call) -> Unit)? = null
  ): DriveConfirmationExecution {
    var currentAction = DriveConfirmationAction(url = initialUrl, method = "GET")
    var cookies = emptyMap<String, String>()
    val visitedActions = LinkedHashSet<String>()
    var hop = 0
    var requiresConfirmation = false
    var lastConfirmationUrl: String? = null
    var sizeHintBytes: Long? = null

    while (true) {
      visitedActions.add(currentAction.loopKey())
      val reqBuilder = Request.Builder()
        .url(currentAction.url)
        .header("Accept", "application/pdf, */*")
        .header("User-Agent", "NursingLibraryAndroid/3.0")

      if (currentAction.method == "POST" && isAllowedDriveUrl(currentAction.url)) {
        val formBuilder = FormBody.Builder()
        for ((name, value) in currentAction.formFields) {
          formBuilder.add(name, value)
        }
        reqBuilder.post(formBuilder.build())
      } else {
        reqBuilder.get()
      }

      if (!rangeHeader.isNullOrBlank()) {
        reqBuilder.header("Range", rangeHeader)
      }
      if (!ifRangeHeader.isNullOrBlank()) {
        reqBuilder.header("If-Range", ifRangeHeader)
      }
      if (acceptEncodingIdentity) {
        reqBuilder.header("Accept-Encoding", "identity")
      }
      if (cookies.isNotEmpty() && isAllowedDriveUrl(currentAction.url)) {
        formatCookieHeader(cookies)?.let { reqBuilder.header("Cookie", it) }
      }

      val call = client.newCall(reqBuilder.build())
      onCallCreated?.invoke(call)
      val response = call.execute()
      cookies = extractCookiesFromResponseChain(response, cookies)

      val code = response.code
      val contentType = response.header("Content-Type")
      val finalUrl = response.request.url.toString()

      val shouldInspectForConfirmation = isGoogleDriveSource &&
        (code == 200 || code == 206) &&
        response.body != null &&
        (isHtmlContentType(contentType) || looksLikeHtmlPrefix(response, contentType))

      if (!shouldInspectForConfirmation) {
        return DriveConfirmationExecution(
          response = response,
          call = call,
          requiresConfirmation = requiresConfirmation,
          confirmationUrl = lastConfirmationUrl,
          confirmationSizeHintBytes = sizeHintBytes
        )
      }

      val rawBytes = readBoundedBytes(response.body?.byteStream(), MAX_CONFIRMATION_HTML_BYTES)
      val html = if (rawBytes.second > 0) String(rawBytes.first, 0, rawBytes.second, Charsets.UTF_8) else ""
      val isConfirmation = isGoogleDriveConfirmationPage(html, finalUrl)

      if (!isConfirmation) {
        val bufferedBody = rawBytes.first.copyOf(rawBytes.second)
          .toResponseBody((contentType ?: "text/html; charset=utf-8").toMediaTypeOrNull())
        val rebuilt = response.newBuilder().body(bufferedBody).build()
        return DriveConfirmationExecution(
          response = rebuilt,
          call = call,
          requiresConfirmation = requiresConfirmation,
          confirmationUrl = lastConfirmationUrl,
          confirmationSizeHintBytes = sizeHintBytes
        )
      }

      requiresConfirmation = true
      if (sizeHintBytes == null) {
        sizeHintBytes = parseFileSizeFromConfirmationHtml(html)
      }

      if (hop >= maxConfirmationHops || !isAllowedDriveUrl(finalUrl)) {
        val bufferedBody = rawBytes.first.copyOf(rawBytes.second)
          .toResponseBody((contentType ?: "text/html; charset=utf-8").toMediaTypeOrNull())
        val rebuilt = response.newBuilder().body(bufferedBody).build()
        return DriveConfirmationExecution(
          response = rebuilt,
          call = call,
          requiresConfirmation = true,
          confirmationUrl = lastConfirmationUrl,
          confirmationSizeHintBytes = sizeHintBytes,
          confirmationBlockedReason = if (!isAllowedDriveUrl(finalUrl)) {
            "Google Drive redirected to an untrusted host during large-file confirmation."
          } else {
            null
          }
        )
      }

      val extractedAction = extractGoogleDriveConfirmationAction(
        html = html,
        finalUrl = finalUrl,
        fallbackFileId = fallbackFileId,
        cookies = cookies
      )

      if (extractedAction == null ||
        !isAllowedDriveUrl(extractedAction.url) ||
        extractedAction.loopKey() in visitedActions
      ) {
        val bufferedBody = rawBytes.first.copyOf(rawBytes.second)
          .toResponseBody((contentType ?: "text/html; charset=utf-8").toMediaTypeOrNull())
        val rebuilt = response.newBuilder().body(bufferedBody).build()
        return DriveConfirmationExecution(
          response = rebuilt,
          call = call,
          requiresConfirmation = true,
          confirmationUrl = extractedAction?.url ?: lastConfirmationUrl,
          confirmationSizeHintBytes = sizeHintBytes,
          confirmationBlockedReason = if (extractedAction != null && !isAllowedDriveUrl(extractedAction.url)) {
            "Blocked unsafe Google Drive confirmation redirect to an untrusted domain."
          } else {
            null
          }
        )
      }

      // Close confirmation HTML response cleanly before following the confirmation hop
      response.close()
      lastConfirmationUrl = extractedAction.url
      currentAction = extractedAction
      hop += 1
    }
  }

  private fun looksLikeHtmlPrefix(response: Response, contentType: String?): Boolean {
    val lowerType = contentType.orEmpty().lowercase(Locale.US)
    if (lowerType.contains("application/pdf")) return false
    return try {
      val peek = response.peekBody(512L).bytes()
      isLikelyHtmlBytes(peek, peek.size)
    } catch (_: Exception) {
      false
    }
  }

  /**
   * Detailed classification of a non-PDF HTTP response from Google Drive into both
   * a Firestore-compatible [PdfVerificationStatus] and a fine-grained [DriveResponseClassification].
   */
  fun classifyNonPdfDriveResponseDetailed(
    httpCode: Int,
    contentType: String?,
    finalUrl: String?,
    bodySample: String
  ): DriveClassificationResult {
    val lowerBody = bodySample.lowercase(Locale.US)
    val lowerUrl = finalUrl.orEmpty().lowercase(Locale.US)
    val lowerType = contentType.orEmpty().lowercase(Locale.US)

    if (httpCode == 401 || httpCode == 403) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.ACCESS_DENIED,
        classification = DriveResponseClassification.PERMISSION_DENIED,
        message = "Access denied (HTTP $httpCode). This Google Drive file is private or requires permission. Share it as \"Anyone with the link can view\"."
      )
    }

    if (httpCode == 429) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.QUOTA_EXCEEDED,
        classification = DriveResponseClassification.RATE_LIMITED,
        message = "Google Drive quota or rate limit reached (HTTP 429). Wait briefly and try again later."
      )
    }

    if (httpCode in 500..599) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.TEMPORARY_ERROR,
        classification = DriveResponseClassification.TEMPORARY_SERVER_ERROR,
        message = "Temporary Google Drive server error (HTTP $httpCode). Please wait a moment and retry."
      )
    }

    if (httpCode == 404 || httpCode == 410) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.LINK_NOT_FOUND,
        classification = DriveResponseClassification.FILE_NOT_FOUND,
        message = "Google Drive link expired or file not found (HTTP $httpCode). Confirm the file still exists and has not been moved to Trash."
      )
    }

    if (lowerUrl.contains("accounts.google.com") ||
      lowerBody.contains("accounts.google.com") ||
      lowerBody.contains("you need access") ||
      lowerBody.contains("request access") ||
      lowerBody.contains("sign in to continue") ||
      lowerBody.contains("access denied")
    ) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.ACCESS_DENIED,
        classification = DriveResponseClassification.PERMISSION_DENIED,
        message = "This Google Drive file is private or requires permission. Make sure sharing is set to \"Anyone with the link\"."
      )
    }

    if (lowerBody.contains("quota exceeded") ||
      lowerBody.contains("too many users have viewed") ||
      lowerBody.contains("rate limit") ||
      lowerBody.contains("download quota is exceeded")
    ) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.QUOTA_EXCEEDED,
        classification = DriveResponseClassification.RATE_LIMITED,
        message = "Google Drive download quota or rate limit was reached for this file. Please try again later."
      )
    }

    if (isOwnerDownloadDisabledMessage(lowerBody)) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.DOWNLOAD_RESTRICTED,
        classification = DriveResponseClassification.DOWNLOAD_DISABLED_BY_OWNER,
        message = "The Google Drive file owner has disabled downloads for viewers. Enable viewer downloads in Google Drive sharing settings and re-verify."
      )
    }

    if (isGoogleDriveConfirmationPage(bodySample, finalUrl)) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
        classification = DriveResponseClassification.CONFIRMATION_REQUIRED,
        message = "Google Drive requires a large-file virus-scan confirmation for this PDF, and no valid confirmation token could be completed automatically. Retry verification or confirm the file is publicly shared.",
        requiresConfirmation = true
      )
    }

    if (lowerType.contains("text/html") ||
      lowerBody.trimStart().startsWith("<!doctype html") ||
      lowerBody.trimStart().startsWith("<html")
    ) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.UNSUPPORTED_RESPONSE,
        classification = DriveResponseClassification.INVALID_OR_NON_PDF,
        message = "Google Drive returned an unexpected HTML page instead of a direct PDF file. Check sharing and download permissions."
      )
    }

    if (lowerType.contains("application/json") ||
      lowerType.contains("text/plain") ||
      lowerType.contains("image/")
    ) {
      return DriveClassificationResult(
        status = PdfVerificationStatus.UNSUPPORTED_RESPONSE,
        classification = DriveResponseClassification.INVALID_OR_NON_PDF,
        message = "Unexpected non-PDF response ($contentType). Ensure the Google Drive link points to a valid PDF file."
      )
    }

    return DriveClassificationResult(
      status = PdfVerificationStatus.UNSUPPORTED_RESPONSE,
      classification = DriveResponseClassification.INVALID_OR_NON_PDF,
      message = GOOGLE_DRIVE_UNAVAILABLE_MESSAGE
    )
  }

  /**
   * Classifies a non-PDF HTTP response from Google Drive into an honest verification status
   * and clear user-facing explanation.
   */
  fun classifyNonPdfDriveResponse(
    httpCode: Int,
    contentType: String?,
    finalUrl: String?,
    bodySample: String
  ): Pair<PdfVerificationStatus, String> {
    val detailed = classifyNonPdfDriveResponseDetailed(httpCode, contentType, finalUrl, bodySample)
    return detailed.status to detailed.message
  }

  /**
   * Performs a live accessibility check against the Google Drive direct-download URL
   * using lightweight `Range: bytes=0-2047` requests (never downloads the full PDF into memory).
   * Safely follows Google Drive's large-file virus-scan confirmation flow (100 MB–500 MB+)
   * with cookie forwarding and host allowlisting.
   */
  suspend fun verifyGoogleDrivePdfAccessibility(
    rawUrl: String,
    client: OkHttpClient = defaultClient,
    maxRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
    delayProvider: suspend (Long) -> Unit = { delay(it) }
  ): DriveAccessibilityResult = withContext(Dispatchers.IO) {
    val parsed = parseGoogleDriveLink(rawUrl)
    if (!parsed.isValidFormat || parsed.driveFileId == null || parsed.directDownloadUrl == null) {
      return@withContext DriveAccessibilityResult(
        status = PdfVerificationStatus.INVALID_LINK,
        message = parsed.message,
        driveFileId = null,
        normalizedShareUrl = null,
        directDownloadUrl = null,
        classification = DriveResponseClassification.INVALID_URL
      )
    }

    val boundedRetries = maxRetries.coerceIn(0, 3)
    var attempt = 0
    var lastResult: DriveAccessibilityResult? = null

    while (attempt <= boundedRetries) {
      try {
        val execution = executeWithDriveConfirmationHandling(
          client = client,
          initialUrl = parsed.directDownloadUrl,
          fallbackFileId = parsed.driveFileId,
          rangeHeader = VERIFY_RANGE_HEADER,
          acceptEncodingIdentity = true,
          isGoogleDriveSource = true,
          maxConfirmationHops = MAX_CONFIRMATION_HOPS
        )

        execution.response.use { res ->
          val code = res.code
          val contentType = res.header("Content-Type")
          val retryAfterHeader = res.header("Retry-After")
          val finalUrl = res.request.url.toString()
          val rawContentLength = res.body?.contentLength() ?: -1L

          // Read at most 64 KB if HTML, otherwise at most 4 KB for PDF signature check
          val readLimit = if (isHtmlContentType(contentType)) MAX_CONFIRMATION_HTML_BYTES else VERIFY_HEADER_READ_BYTES
          val (bodyBytes, bytesRead) = readBoundedBytes(res.body?.byteStream(), readLimit)

          val isOk = code == 200 || code == 206
          if (isOk && hasPdfMagicHeader(bodyBytes, bytesRead)) {
            // Abort early if server ignored Range and returned HTTP 200 for a large/unknown-size PDF
            if (code == 200 && (rawContentLength < 0L || rawContentLength > EARLY_CANCEL_THRESHOLD_BYTES)) {
              execution.call.cancel()
            }
            val headerLength = parseTotalLengthFromHeaders(
              contentRange = res.header("Content-Range"),
              contentLength = rawContentLength
            )
            val resolvedLength = if (headerLength > 0L) {
              headerLength
            } else {
              execution.confirmationSizeHintBytes ?: -1L
            }
            val confirmedMsg = if (execution.requiresConfirmation) {
              "PDF verified via Google Drive large-file confirmation. Ready for in-app reading and streaming download."
            } else {
              "PDF verified. Direct PDF stream is accessible for in-app reading and download."
            }
            return@withContext DriveAccessibilityResult(
              status = PdfVerificationStatus.PDF_VERIFIED,
              message = confirmedMsg,
              driveFileId = parsed.driveFileId,
              normalizedShareUrl = parsed.normalizedShareUrl,
              directDownloadUrl = parsed.directDownloadUrl,
              contentLengthBytes = resolvedLength,
              httpCode = code,
              attemptsMade = attempt + 1,
              classification = DriveResponseClassification.PUBLIC_PDF,
              mimeType = contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() } ?: "application/pdf",
              confirmationUrl = execution.confirmationUrl,
              requiresConfirmation = execution.requiresConfirmation
            )
          }

          val sampleText = if (bytesRead > 0) String(bodyBytes, 0, bytesRead, Charsets.UTF_8) else ""
          val detailed = if (!execution.confirmationBlockedReason.isNullOrBlank()) {
            DriveClassificationResult(
              status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
              classification = DriveResponseClassification.CONFIRMATION_REQUIRED,
              message = execution.confirmationBlockedReason,
              requiresConfirmation = true
            )
          } else {
            classifyNonPdfDriveResponseDetailed(
              httpCode = code,
              contentType = contentType,
              finalUrl = finalUrl,
              bodySample = sampleText
            )
          }

          val retryAfterMs = parseRetryAfterMillis(retryAfterHeader)
          val result = DriveAccessibilityResult(
            status = detailed.status,
            message = detailed.message,
            driveFileId = parsed.driveFileId,
            normalizedShareUrl = parsed.normalizedShareUrl,
            directDownloadUrl = parsed.directDownloadUrl,
            contentLengthBytes = execution.confirmationSizeHintBytes ?: -1L,
            httpCode = code,
            attemptsMade = attempt + 1,
            retryAfterMs = retryAfterMs,
            classification = detailed.classification,
            mimeType = contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() },
            confirmationUrl = execution.confirmationUrl,
            requiresConfirmation = detailed.requiresConfirmation || execution.requiresConfirmation
          )

          if (isTransientHttpCode(code) && attempt < boundedRetries) {
            val waitMs = computeBoundedRetryDelayMs(attempt, retryAfterHeader)
            lastResult = result
            attempt += 1
            delayProvider(waitMs)
            continue
          }

          return@withContext result
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (te: SocketTimeoutException) {
        lastResult = DriveAccessibilityResult(
          status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
          message = "Verification timed out while contacting Google Drive (${te.localizedMessage ?: "network timeout"}). Check your connection and retry.",
          driveFileId = parsed.driveFileId,
          normalizedShareUrl = parsed.normalizedShareUrl,
          directDownloadUrl = parsed.directDownloadUrl,
          attemptsMade = attempt + 1,
          classification = DriveResponseClassification.NETWORK_TIMEOUT
        )
        if (attempt < boundedRetries) {
          val waitMs = computeBoundedRetryDelayMs(attempt)
          attempt += 1
          delayProvider(waitMs)
          continue
        }
        return@withContext lastResult!!
      } catch (e: Exception) {
        val transient = isTransientNetworkException(e)
        lastResult = DriveAccessibilityResult(
          status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
          message = "File accessibility pending: temporary network error (${e.localizedMessage ?: "connection error"}). Retry when online.",
          driveFileId = parsed.driveFileId,
          normalizedShareUrl = parsed.normalizedShareUrl,
          directDownloadUrl = parsed.directDownloadUrl,
          attemptsMade = attempt + 1,
          classification = DriveResponseClassification.NETWORK_ERROR
        )
        if (transient && attempt < boundedRetries) {
          val waitMs = computeBoundedRetryDelayMs(attempt)
          attempt += 1
          delayProvider(waitMs)
          continue
        }
        return@withContext lastResult!!
      }
    }

    lastResult ?: DriveAccessibilityResult(
      status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
      message = GOOGLE_DRIVE_UNAVAILABLE_MESSAGE,
      driveFileId = parsed.driveFileId,
      normalizedShareUrl = parsed.normalizedShareUrl,
      directDownloadUrl = parsed.directDownloadUrl,
      attemptsMade = attempt,
      classification = DriveResponseClassification.NETWORK_ERROR
    )
  }

  /**
   * Parses total resource length from HTTP `Content-Range` (for `206 Partial Content`)
   * or falls back to `Content-Length`.
   */
  fun parseTotalLengthFromHeaders(contentRange: String?, contentLength: Long): Long {
    if (!contentRange.isNullOrBlank()) {
      val slashIdx = contentRange.lastIndexOf('/')
      if (slashIdx != -1 && slashIdx < contentRange.length - 1) {
        val total = contentRange.substring(slashIdx + 1).trim().toLongOrNull()
        if (total != null && total > 0L) return total
      }
    }
    return contentLength
  }

  /**
   * Parsed HTTP `Content-Range: bytes START-END/TOTAL` metadata.
   */
  data class ContentRangeInfo(
    val start: Long,
    val end: Long,
    val total: Long
  ) {
    val rangeLength: Long
      get() = if (end >= start) (end - start) + 1L else -1L
  }

  /**
   * Parses `start`, `end`, and `total` (`-1L` when `*`) from HTTP `Content-Range: bytes START-END/TOTAL`.
   * Returns `null` when missing, malformed, inverted (`end < start`), or out of bounds (`end >= total`).
   */
  fun parseContentRangeDetails(contentRange: String?): ContentRangeInfo? {
    if (contentRange.isNullOrBlank()) return null
    val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
      .find(contentRange.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: -1L
    if (end < start) return null
    if (total > 0L && end >= total) return null
    return ContentRangeInfo(start = start, end = end, total = total)
  }

  /**
   * Parses `(startByte, totalBytes)` from an HTTP `Content-Range: bytes START-END/TOTAL` header.
   * Returns `null` when the header is missing or malformed.
   */
  fun parseContentRangeStartAndTotal(contentRange: String?): Pair<Long, Long>? {
    return parseContentRangeDetails(contentRange)?.let { it.start to it.total }
  }

  /**
   * Executes a Google Drive verification callback safely, always rethrowing [CancellationException]
   * and converting unexpected exceptions into an honest [PdfVerificationStatus.ACCESSIBILITY_PENDING]
   * result so Admin UI verification indicators never remain stuck.
   */
  suspend fun runSafeDriveVerification(
    rawUrl: String,
    verifyBlock: suspend (String) -> DriveAccessibilityResult
  ): DriveAccessibilityResult {
    return try {
      verifyBlock(rawUrl)
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      val parsed = parseGoogleDriveLink(rawUrl)
      DriveAccessibilityResult(
        status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
        message = "Verification failed: ${e.localizedMessage ?: "Unexpected network error. Please retry."}",
        driveFileId = parsed.driveFileId,
        normalizedShareUrl = parsed.normalizedShareUrl,
        directDownloadUrl = parsed.directDownloadUrl,
        classification = DriveResponseClassification.NETWORK_ERROR
      )
    }
  }
}
