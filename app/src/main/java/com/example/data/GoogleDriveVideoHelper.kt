package com.example.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * Explicit Google Drive video link and accessibility verification states.
 * Completely separate from [PdfVerificationStatus] and NEVER uses the PDF verifier.
 * URL syntax validation alone NEVER marks a video as [ACCESSIBLE].
 */
enum class VideoVerificationStatus(val label: String) {
  UNVERIFIED("Not Checked"),
  INVALID_LINK("Invalid Google Drive Link"),
  LINK_FORMAT_VALID("Link Syntax Valid (Not Yet Checked)"),
  CHECKING("Checking Accessibility…"),
  ACCESSIBLE("Accessible on Google Drive"),
  PRIVATE_OR_RESTRICTED("Private or Permission Required"),
  NOT_FOUND("Video Not Found or Deleted"),
  QUOTA_OR_RATE_LIMITED("Google Drive Quota / Rate Limit Reached"),
  UNAVAILABLE("Video Unavailable or Playback Restricted"),
  TEMPORARY_ERROR("Temporary Network / Drive Error");

  companion object {
    val validFirestoreNames: Set<String> = values().map { it.name }.toSet()

    fun fromString(raw: String?): VideoVerificationStatus {
      if (raw.isNullOrBlank()) return UNVERIFIED
      return values().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: UNVERIFIED
    }
  }
}

/**
 * Result of syntax-only parsing of a Google Drive video URL.
 */
data class DriveVideoLinkParseResult(
  val isValidFormat: Boolean,
  val driveFileId: String?,
  val normalizedShareUrl: String?,
  val previewEmbedUrl: String?,
  val status: VideoVerificationStatus,
  val message: String
)

/**
 * Result of a live HTTP accessibility probe against a Google Drive video preview endpoint.
 * Never bypasses Google Drive authentication, permissions, playback restrictions, or quotas.
 */
data class DriveVideoAccessibilityResult(
  val status: VideoVerificationStatus,
  val message: String,
  val driveFileId: String?,
  val normalizedShareUrl: String?,
  val previewEmbedUrl: String?,
  val httpCode: Int? = null
)

/**
 * Dedicated Google Drive video link parser, preview URL builder, and honest accessibility checker
 * for the Clinical Skills Video Library.
 *
 * Explicitly does NOT reuse the PDF verifier ([GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility]).
 */
object GoogleDriveVideoHelper {

  const val SOURCE_TYPE_GOOGLE_DRIVE = "GOOGLE_DRIVE"

  const val VIDEO_UNAVAILABLE_FALLBACK_MESSAGE =
    "Unable to play this video inside Nursing Library. The Google Drive file may be private, deleted, still processing, or restricted by Google Drive. Try opening it in Google Drive."

  private val FILE_ID_PATTERN = Regex("^[A-Za-z0-9_-]{10,128}$")
  private val FILE_D_PATH_PATTERN = Regex("^/file/d/([A-Za-z0-9_-]{10,128})(?:/.*)?$")
  private val ALLOWED_HOSTS = setOf(
    "drive.google.com",
    "drive.usercontent.google.com",
    "docs.google.com"
  )
  private val DISALLOWED_DOC_PATH_PREFIXES = listOf(
    "/document/",
    "/spreadsheets/",
    "/presentation/",
    "/forms/"
  )

  private val defaultClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(12, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  /** Canonical Google Drive share URL stored in Firestore and used for "Open in Google Drive" fallback. */
  fun buildNormalizedShareUrl(driveFileId: String): String =
    "https://drive.google.com/file/d/$driveFileId/view?usp=sharing"

  /** Official Google Drive embeddable video preview URL for in-app viewing. */
  fun buildPreviewEmbedUrl(driveFileId: String): String =
    "https://drive.google.com/file/d/$driveFileId/preview"

  /**
   * Validates Google Drive video URL syntax and extracts `driveFileId`.
   * NEVER claims the video is accessible from syntax alone.
   */
  fun parseGoogleDriveVideoLink(rawUrl: String?): DriveVideoLinkParseResult {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isBlank()) {
      return DriveVideoLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        previewEmbedUrl = null,
        status = VideoVerificationStatus.INVALID_LINK,
        message = "Google Drive video share link is required."
      )
    }

    if (trimmed.any { it.isWhitespace() }) {
      return DriveVideoLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        previewEmbedUrl = null,
        status = VideoVerificationStatus.INVALID_LINK,
        message = "Google Drive link must not contain spaces."
      )
    }

    val uri = try {
      Uri.parse(trimmed)
    } catch (_: Exception) {
      return DriveVideoLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        previewEmbedUrl = null,
        status = VideoVerificationStatus.INVALID_LINK,
        message = "Malformed URL. Paste a valid https://drive.google.com/file/d/... video link."
      )
    }

    val scheme = uri.scheme?.lowercase(Locale.US)
    val host = uri.host?.lowercase(Locale.US)
    if (scheme != "https" || host == null || host !in ALLOWED_HOSTS) {
      return DriveVideoLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        previewEmbedUrl = null,
        status = VideoVerificationStatus.INVALID_LINK,
        message = "Only HTTPS Google Drive links (drive.google.com) are supported for clinical videos."
      )
    }

    val path = uri.path.orEmpty()
    if (DISALLOWED_DOC_PATH_PREFIXES.any { path.startsWith(it, ignoreCase = true) }) {
      return DriveVideoLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        previewEmbedUrl = null,
        status = VideoVerificationStatus.INVALID_LINK,
        message = "Google Docs, Sheets, Slides, and Forms links are not video files. Paste a Google Drive video file link."
      )
    }

    val fileId = extractDriveFileId(uri, host, path)
    if (fileId == null || !FILE_ID_PATTERN.matches(fileId)) {
      return DriveVideoLinkParseResult(
        isValidFormat = false,
        driveFileId = null,
        normalizedShareUrl = null,
        previewEmbedUrl = null,
        status = VideoVerificationStatus.INVALID_LINK,
        message = "Could not extract a valid Google Drive File ID. Use a link like https://drive.google.com/file/d/FILE_ID/view?usp=sharing."
      )
    }

    return DriveVideoLinkParseResult(
      isValidFormat = true,
      driveFileId = fileId,
      normalizedShareUrl = buildNormalizedShareUrl(fileId),
      previewEmbedUrl = buildPreviewEmbedUrl(fileId),
      status = VideoVerificationStatus.LINK_FORMAT_VALID,
      message = "Link syntax is valid (File ID extracted). Run 'Check Video Accessibility' to verify sharing access."
    )
  }

  private fun extractDriveFileId(uri: Uri, host: String, path: String): String? {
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
   * Pure classifier for Google Drive video preview HTTP responses.
   * Honestly classifies private, deleted, quota-limited, restricted, or accessible videos
   * without attempting to bypass Google Drive permissions or restrictions.
   */
  fun classifyDriveVideoPreviewResponse(
    httpCode: Int,
    finalUrl: String?,
    contentType: String?,
    bodySnippet: String?
  ): Pair<VideoVerificationStatus, String> {
    val lowerUrl = finalUrl.orEmpty().lowercase(Locale.US)
    val lowerBody = bodySnippet.orEmpty().lowercase(Locale.US)
    val lowerType = contentType.orEmpty().lowercase(Locale.US)

    // 1. Auth / permission wall (Google sign-in redirect or Access Denied page)
    if (httpCode == 401 || httpCode == 403 ||
      lowerUrl.contains("accounts.google.com") ||
      lowerUrl.contains("servicelogin") ||
      lowerBody.contains("you need access") ||
      lowerBody.contains("request access") ||
      lowerBody.contains("ask for access") ||
      lowerBody.contains("sign in to continue") ||
      lowerBody.contains("servicelogin") ||
      lowerBody.contains("access denied")
    ) {
      return VideoVerificationStatus.PRIVATE_OR_RESTRICTED to
        "This Google Drive video is private or requires permission. In Google Drive, set sharing to 'Anyone with the link' with Viewer access."
    }

    // 2. Deleted or missing file
    if (httpCode == 404 || httpCode == 410 ||
      lowerBody.contains("file you have requested does not exist") ||
      lowerBody.contains("file is in the owner's trash") ||
      lowerBody.contains("page not found") ||
      lowerBody.contains("404. that’s an error") ||
      lowerBody.contains("404. that's an error")
    ) {
      return VideoVerificationStatus.NOT_FOUND to
        "This video was not found on Google Drive. It may have been deleted, moved to trash, or the link may be incorrect."
    }

    // 3. Google Drive playback quota or rate limiting
    if (httpCode == 429 ||
      lowerBody.contains("quota exceeded") ||
      lowerBody.contains("number of allowed playbacks has been exceeded") ||
      lowerBody.contains("too many users have viewed") ||
      lowerBody.contains("exceeded the number of playbacks")
    ) {
      return VideoVerificationStatus.QUOTA_OR_RATE_LIMITED to
        "Google Drive playback quota or rate limit was reached for this video. Please try again later or open it directly in Google Drive."
    }

    // 4. Video processing / playback unavailable notices from Drive
    if (lowerBody.contains("unable to play this video") ||
      lowerBody.contains("we're processing this video") ||
      lowerBody.contains("still processing this video") ||
      lowerBody.contains("cannot be played") ||
      lowerBody.contains("no preview available") ||
      lowerBody.contains("whoops! there was a problem playing this video")
    ) {
      return VideoVerificationStatus.UNAVAILABLE to
        "Google Drive reports that this video cannot be previewed right now (it may still be processing or playback is restricted). Try opening it in Google Drive."
    }

    // 5. Temporary server error
    if (httpCode in 500..599) {
      return VideoVerificationStatus.TEMPORARY_ERROR to
        "Google Drive returned a temporary server error (HTTP $httpCode). Please try checking again shortly."
    }

    // 6. Direct video MIME response (if ever returned directly)
    if (httpCode in 200..299 && lowerType.startsWith("video/")) {
      return VideoVerificationStatus.ACCESSIBLE to
        "Video stream responded publicly (HTTP $httpCode). Ready for playback testing."
    }

    // 7. Public Drive preview page responded HTTP 200 without auth wall or error indicators
    val isDrivePreviewHost = lowerUrl.isBlank() ||
      lowerUrl.contains("drive.google.com") ||
      lowerUrl.contains("docs.google.com")
    val hasDriveViewerSignal = lowerBody.contains("drive-viewer") ||
      lowerBody.contains("docs-gm") ||
      lowerBody.contains("videoplayer") ||
      lowerBody.contains("og:type") ||
      lowerBody.contains("og:title") ||
      lowerBody.contains("google drive") ||
      lowerBody.contains("viewerng")

    if (httpCode in 200..299 && isDrivePreviewHost && (hasDriveViewerSignal || lowerBody.isNotBlank())) {
      return VideoVerificationStatus.ACCESSIBLE to
        "Google Drive preview responded publicly (HTTP $httpCode, no login wall detected). Live playback still depends on device video codec and Google Drive availability."
    }

    return VideoVerificationStatus.UNAVAILABLE to
      "Unexpected response from Google Drive (HTTP $httpCode). Please verify sharing settings or open the link in Google Drive."
  }

  /**
   * Performs a live HTTPS accessibility check against the Google Drive `/preview` endpoint.
   * Never uses the PDF verifier, never bypasses permissions, and never marks invalid links accessible.
   */
  suspend fun verifyGoogleDriveVideoAccessibility(
    rawUrl: String?,
    client: OkHttpClient = defaultClient
  ): DriveVideoAccessibilityResult = withContext(Dispatchers.IO) {
    val parsed = parseGoogleDriveVideoLink(rawUrl)
    if (!parsed.isValidFormat || parsed.driveFileId == null || parsed.previewEmbedUrl == null) {
      return@withContext DriveVideoAccessibilityResult(
        status = VideoVerificationStatus.INVALID_LINK,
        message = parsed.message,
        driveFileId = null,
        normalizedShareUrl = null,
        previewEmbedUrl = null,
        httpCode = null
      )
    }

    val request = Request.Builder()
      .url(parsed.previewEmbedUrl)
      .get()
      .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
      .header("Accept", "text/html,application/xhtml+xml,video/*;q=0.9,*/*;q=0.8")
      .build()

    try {
      client.newCall(request).execute().use { response ->
        val code = response.code
        val finalUrl = response.request.url.toString()
        val contentType = response.header("Content-Type")
        val (bytes, len) = GoogleDriveLinkHelper.readBoundedBytes(response.body?.byteStream(), 32 * 1024)
        val snippet = if (len > 0) String(bytes, 0, len, Charsets.UTF_8) else ""

        val (status, message) = classifyDriveVideoPreviewResponse(
          httpCode = code,
          finalUrl = finalUrl,
          contentType = contentType,
          bodySnippet = snippet
        )
        DriveVideoAccessibilityResult(
          status = status,
          message = message,
          driveFileId = parsed.driveFileId,
          normalizedShareUrl = parsed.normalizedShareUrl,
          previewEmbedUrl = parsed.previewEmbedUrl,
          httpCode = code
        )
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: UnknownHostException) {
      DriveVideoAccessibilityResult(
        status = VideoVerificationStatus.TEMPORARY_ERROR,
        message = "No internet connection or unable to reach Google Drive. Check your network and try again.",
        driveFileId = parsed.driveFileId,
        normalizedShareUrl = parsed.normalizedShareUrl,
        previewEmbedUrl = parsed.previewEmbedUrl
      )
    } catch (e: SocketTimeoutException) {
      DriveVideoAccessibilityResult(
        status = VideoVerificationStatus.TEMPORARY_ERROR,
        message = "Connection to Google Drive timed out while checking video accessibility. Please try again.",
        driveFileId = parsed.driveFileId,
        normalizedShareUrl = parsed.normalizedShareUrl,
        previewEmbedUrl = parsed.previewEmbedUrl
      )
    } catch (e: ConnectException) {
      DriveVideoAccessibilityResult(
        status = VideoVerificationStatus.TEMPORARY_ERROR,
        message = "Could not connect to Google Drive. Please check your internet connection.",
        driveFileId = parsed.driveFileId,
        normalizedShareUrl = parsed.normalizedShareUrl,
        previewEmbedUrl = parsed.previewEmbedUrl
      )
    } catch (e: SSLException) {
      DriveVideoAccessibilityResult(
        status = VideoVerificationStatus.TEMPORARY_ERROR,
        message = "Secure HTTPS handshake with Google Drive failed. Verify device date/time and network.",
        driveFileId = parsed.driveFileId,
        normalizedShareUrl = parsed.normalizedShareUrl,
        previewEmbedUrl = parsed.previewEmbedUrl
      )
    } catch (e: IOException) {
      DriveVideoAccessibilityResult(
        status = VideoVerificationStatus.TEMPORARY_ERROR,
        message = "Network error while checking Google Drive video: ${e.message ?: "Unknown I/O error"}",
        driveFileId = parsed.driveFileId,
        normalizedShareUrl = parsed.normalizedShareUrl,
        previewEmbedUrl = parsed.previewEmbedUrl
      )
    }
  }

  /**
   * Opens a validated HTTPS Google Drive video link externally using Android's standard ACTION_VIEW intent
   * (opens Google Drive app if installed, or the user's browser).
   */
  fun openInGoogleDrive(context: Context, rawUrl: String?): Result<Unit> {
    val parsed = parseGoogleDriveVideoLink(rawUrl)
    val safeUrl = parsed.normalizedShareUrl
      ?: return Result.failure(IllegalArgumentException(parsed.message))
    return try {
      val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
      Result.success(Unit)
    } catch (e: Exception) {
      Result.failure(
        IllegalStateException(
          "No compatible Google Drive or browser app was found on this device to open the video link.",
          e
        )
      )
    }
  }
}
