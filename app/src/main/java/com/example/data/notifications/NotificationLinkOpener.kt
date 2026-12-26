package com.example.data.notifications

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

sealed interface NotificationLinkOpenResult {
  data class Opened(val url: String) : NotificationLinkOpenResult
  data object NoUrl : NotificationLinkOpenResult
  data class DuplicateIgnored(val url: String) : NotificationLinkOpenResult
  data class InvalidUrl(val reason: String) : NotificationLinkOpenResult
  data class UnavailableApp(val url: String, val reason: String) : NotificationLinkOpenResult
}

/**
 * Validated single-shot request emitted by [com.example.ui.NursingViewModel]
 * when a student taps a notification that carries a safe HTTPS action URL.
 */
data class NotificationExternalUrlRequest(
  val eventId: Long,
  val url: String,
  val notificationKey: String? = null
)

/**
 * Student-side validation, duplicate-tap suppression, and safe ACTION_VIEW launcher
 * for optional HTTPS action URLs attached to push notifications.
 *
 * Security rules:
 * - Strictly requires HTTPS (rejects http://, javascript:, file:, content:, intent:, data:, etc.).
 * - Rejects whitespace, control characters, embedded credentials, and malformed/bare hosts.
 * - Supports standard HTTPS websites, Google Drive PDF links, and other HTTPS resource URLs.
 * - Never crashes if no browser/PDF/Drive handler is available.
 * - Suppresses duplicate rapid taps on the same notification URL within [DUPLICATE_TAP_WINDOW_MS].
 */
object NotificationLinkOpener {
  private const val TAG = "NotificationLinkOpener"
  const val DUPLICATE_TAP_WINDOW_MS = 2_000L

  const val MSG_INVALID_URL =
    "This notification link is invalid or unsupported and cannot be opened safely."
  const val MSG_UNAVAILABLE_APP =
    "No web browser or compatible app is available on this device to open this link."

  private val dedupeLock = Any()
  private val recentTapTimestamps = LinkedHashMap<String, Long>()
  private const val MAX_TRACKED_TAPS = 64

  /**
   * Validates [rawUrl] for safe external opening.
   * Returns `Result.success(null)` when absent/blank,
   * `Result.success(normalizedHttpsUrl)` when safe to open,
   * or `Result.failure(...)` with a user-safe message when invalid or unsafe.
   */
  fun validateForOpen(rawUrl: String?): Result<String?> {
    return NotificationLinkValidator.validateOptionalHttpsUrl(rawUrl, "Link URL")
      .recoverCatching { throw IllegalArgumentException(MSG_INVALID_URL) }
  }

  /**
   * Returns true if [url] looks like a Google Drive or Google Docs resource link.
   * Used only for helpful student-facing UI hint wording; does not alter opening behaviour.
   */
  fun isGoogleDriveLink(url: String?): Boolean {
    val valid = validateForOpen(url).getOrNull() ?: return false
    val host = valid.toHttpUrlOrNull()?.host?.lowercase(Locale.US) ?: return false
    return host == "drive.google.com" || host == "docs.google.com"
  }

  /**
   * Checks and records a notification tap to suppress accidental double/duplicate events.
   * Returns `true` when the tap should proceed and `false` when suppressed as a duplicate.
   */
  fun shouldAllowOpen(
    url: String,
    notificationKey: String? = null,
    nowMillis: Long = System.currentTimeMillis()
  ): Boolean {
    val cleanUrl = url.trim()
    val cleanKey = notificationKey?.trim().orEmpty()
    val dedupeKey = if (cleanKey.isNotEmpty()) "$cleanKey|$cleanUrl" else cleanUrl

    synchronized(dedupeLock) {
      // Prune expired entries first
      val iterator = recentTapTimestamps.entries.iterator()
      while (iterator.hasNext()) {
        val entry = iterator.next()
        if (nowMillis - entry.value >= DUPLICATE_TAP_WINDOW_MS || nowMillis < entry.value) {
          iterator.remove()
        }
      }

      val lastTap = recentTapTimestamps[dedupeKey]
      if (lastTap != null && (nowMillis - lastTap) in 0L until DUPLICATE_TAP_WINDOW_MS) {
        return false
      }

      if (recentTapTimestamps.size >= MAX_TRACKED_TAPS) {
        val oldest = recentTapTimestamps.entries.iterator()
        if (oldest.hasNext()) {
          oldest.next()
          oldest.remove()
        }
      }
      recentTapTimestamps[dedupeKey] = nowMillis
      return true
    }
  }

  /**
   * Launches an already-validated HTTPS URL via Android's browsable ACTION_VIEW intent.
   * Call [openNotificationUrl] when starting directly from raw input with duplicate suppression.
   */
  fun launchValidatedUrl(
    context: Context,
    validatedUrl: String
  ): NotificationLinkOpenResult {
    val revalidated = validateForOpen(validatedUrl).getOrElse {
      Log.w(TAG, "Refused to open invalid notification URL: $validatedUrl")
      return NotificationLinkOpenResult.InvalidUrl(MSG_INVALID_URL)
    } ?: return NotificationLinkOpenResult.NoUrl

    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(revalidated)).apply {
      addCategory(Intent.CATEGORY_BROWSABLE)
      if (context !is Activity) {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    }

    return try {
      val pm = context.packageManager
      if (pm != null && intent.resolveActivity(pm) == null) {
        Log.w(TAG, "No app available to open notification URL: $revalidated")
        NotificationLinkOpenResult.UnavailableApp(revalidated, MSG_UNAVAILABLE_APP)
      } else {
        context.startActivity(intent)
        NotificationLinkOpenResult.Opened(revalidated)
      }
    } catch (_: ActivityNotFoundException) {
      Log.w(TAG, "ActivityNotFoundException opening notification URL: $revalidated")
      NotificationLinkOpenResult.UnavailableApp(revalidated, MSG_UNAVAILABLE_APP)
    } catch (e: SecurityException) {
      Log.w(TAG, "SecurityException opening notification URL: ${e.message}")
      NotificationLinkOpenResult.UnavailableApp(revalidated, MSG_UNAVAILABLE_APP)
    } catch (e: Exception) {
      Log.w(TAG, "Failed to open notification URL ($revalidated): ${e.message}")
      NotificationLinkOpenResult.UnavailableApp(
        revalidated,
        "Unable to open this link right now. Please try again."
      )
    }
  }

  /**
   * Full convenience helper: validates, deduplicates, and opens [rawUrl].
   */
  fun openNotificationUrl(
    context: Context,
    rawUrl: String?,
    notificationKey: String? = null,
    nowMillis: Long = System.currentTimeMillis()
  ): NotificationLinkOpenResult {
    val validated = validateForOpen(rawUrl).getOrElse {
      return NotificationLinkOpenResult.InvalidUrl(MSG_INVALID_URL)
    } ?: return NotificationLinkOpenResult.NoUrl

    if (!shouldAllowOpen(validated, notificationKey, nowMillis)) {
      return NotificationLinkOpenResult.DuplicateIgnored(validated)
    }
    return launchValidatedUrl(context, validated)
  }

  internal fun resetDeduplicatorForTesting() {
    synchronized(dedupeLock) {
      recentTapTimestamps.clear()
    }
  }
}
