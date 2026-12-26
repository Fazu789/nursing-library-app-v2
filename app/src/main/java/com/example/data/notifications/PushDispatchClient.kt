package com.example.data.notifications

import android.util.Log
import com.example.data.FirebaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class PushCampaignDispatchResult {
  data class Processed(
    val status: NotificationCampaignStatus,
    val targetUserCount: Int,
    val inboxWrittenCount: Int,
    val fcmAcceptedCount: Int,
    val fcmFailedCount: Int,
    val invalidTokensCleanedCount: Int,
    val message: String? = null,
    val hasMore: Boolean = false,
    val completed: Boolean = !hasMore && status != NotificationCampaignStatus.PROCESSING,
    val deduplicated: Boolean = false,
    val deliveryOutcome: String? = null,
    val batchCount: Int = 0,
    val ok: Boolean = true,
    val httpStatusCode: Int = 200,
    val nextPageToken: String? = null,
    val nextLastProcessedUid: String? = null,
    val fcmPermanentFailedCount: Int = 0,
    val fcmTransientFailedCount: Int = 0
  ) : PushCampaignDispatchResult() {
    val isBatchContinuationRequired: Boolean
      get() = hasMore && status != NotificationCampaignStatus.PROCESSING && status != NotificationCampaignStatus.ACCEPTED_BY_FCM

    val isCleanBatchPause: Boolean
      get() = isBatchContinuationRequired &&
        (deliveryOutcome == "BATCH_CONTINUATION_REQUIRED" || (ok && status != NotificationCampaignStatus.FAILED))

    val isActiveProcessingDeduplicated: Boolean
      get() = httpStatusCode == 202 || status == NotificationCampaignStatus.PROCESSING
  }

  data class NotConfigured(val reason: String) : PushCampaignDispatchResult()

  data class Failed(
    val errorMessage: String,
    val retryable: Boolean = true,
    val httpStatusCode: Int? = null
  ) : PushCampaignDispatchResult()
}

interface PushNotificationDispatcher {
  suspend fun dispatchCampaign(
    campaignId: String,
    firebaseIdToken: String?,
    isRetry: Boolean = false
  ): PushCampaignDispatchResult
}

/**
 * Free-tier trusted backend dispatcher targeting `/push-notification-worker` (Cloudflare Workers Free Tier).
 *
 * Security guarantees:
 * - Zero FCM server keys or Firebase service account credentials inside the Android app.
 * - Authenticates via the verified Administrator's short-lived Firebase Auth ID Token.
 * - Never fabricates delivery status; strictly reflects what the backend actually reported.
 */
class HttpPushNotificationDispatcher(
  private val endpointUrlProvider: () -> String = { FirebaseConfig.PUSH_NOTIFICATION_DISPATCH_ENDPOINT },
  private val client: OkHttpClient = defaultClient
) : PushNotificationDispatcher {

  companion object {
    private const val TAG = "PushDispatchClient"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val defaultClient: OkHttpClient by lazy {
      OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()
    }
  }

  override suspend fun dispatchCampaign(
    campaignId: String,
    firebaseIdToken: String?,
    isRetry: Boolean
  ): PushCampaignDispatchResult {
    val endpoint = endpointUrlProvider().trim()
    if (endpoint.isBlank() || !endpoint.startsWith("https://")) {
      return PushCampaignDispatchResult.NotConfigured(
        "Push notification backend Worker URL is not configured yet. Campaign saved in Firestore and ready for dispatch once deployed."
      )
    }

    if (firebaseIdToken.isNullOrBlank()) {
      return PushCampaignDispatchResult.Failed(
        errorMessage = "Missing Administrator Firebase ID token for backend push authorization.",
        retryable = true
      )
    }

    return withContext(Dispatchers.IO) {
      try {
        val payload = JSONObject().apply {
          put("campaignId", campaignId)
          put("retry", isRetry)
        }
        val request = Request.Builder()
          .url(endpoint)
          .addHeader("Authorization", "Bearer $firebaseIdToken")
          .addHeader("Content-Type", "application/json")
          .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
          .build()

        client.newCall(request).execute().use { response ->
          val rawBody = response.body?.string().orEmpty()
          val json = runCatching { JSONObject(rawBody) }.getOrNull()

          if (response.isSuccessful && json != null) {
            val status = NotificationCampaignStatus.fromKey(json.optString("status"))
            val hasMore = json.optBoolean("hasMore", false)
            val isHttp202 = response.code == 202
            val deduplicated = json.optBoolean("deduplicated", isHttp202)
            val rawCompleted = if (json.has("completed")) {
              json.optBoolean("completed", !hasMore)
            } else {
              !hasMore
            }
            // HTTP 202 / PROCESSING / hasMore == true can NEVER be treated as campaign completion.
            val effectiveCompleted = if (isHttp202 || status == NotificationCampaignStatus.PROCESSING || hasMore) {
              false
            } else {
              rawCompleted
            }
            val nextCursorObj = json.optJSONObject("nextCursor")
            val nextPageToken = nextCursorObj?.optString("pageToken")?.takeIf { it.isNotBlank() }
            val nextLastProcessedUid = nextCursorObj?.optString("lastProcessedUid")?.takeIf { it.isNotBlank() }
            val deliveryOutcome = json.optString("deliveryOutcome").takeIf { it.isNotBlank() }
            val batchCount = json.optInt("batchCount", 0)
            val ok = json.optBoolean("ok", true)

            PushCampaignDispatchResult.Processed(
              status = status,
              targetUserCount = json.optInt("targetUserCount", 0),
              inboxWrittenCount = json.optInt("inboxWrittenCount", 0),
              fcmAcceptedCount = json.optInt("fcmAcceptedCount", 0),
              fcmFailedCount = json.optInt("fcmFailedCount", 0),
              invalidTokensCleanedCount = json.optInt("invalidTokensCleanedCount", 0),
              message = json.optString("message").takeIf { it.isNotBlank() }
                ?: json.optString("error").takeIf { it.isNotBlank() },
              hasMore = hasMore,
              completed = effectiveCompleted,
              deduplicated = deduplicated,
              deliveryOutcome = deliveryOutcome,
              batchCount = batchCount,
              ok = ok,
              httpStatusCode = response.code,
              nextPageToken = nextPageToken,
              nextLastProcessedUid = nextLastProcessedUid,
              fcmPermanentFailedCount = json.optInt("fcmPermanentFailedCount", 0),
              fcmTransientFailedCount = json.optInt("fcmTransientFailedCount", 0)
            )
          } else {
            val endpointHost = try {
              java.net.URI(endpoint).host?.takeIf { it.isNotBlank() } ?: endpoint
            } catch (_: Exception) {
              endpoint
            }
            val serverError = json?.optString("error")?.takeIf { it.isNotBlank() }
            val serverCode = json?.optString("code")?.takeIf { it.isNotBlank() }
            val serverStatus = json?.optString("status")?.takeIf { it.isNotBlank() }
            val serverProjectId = json?.optString("projectId")?.takeIf { it.isNotBlank() }
            val isMissingCampaign = response.code == 404 && (
              serverCode.equals("CAMPAIGN_NOT_FOUND", ignoreCase = true) ||
                serverStatus.equals("NOT_FOUND", ignoreCase = true) ||
                serverError?.contains("campaign", ignoreCase = true) == true
              )
            val errMsg = when (response.code) {
              401 -> serverError
                ?.let { "Authorization expired or rejected (HTTP 401): $it" }
                ?: "Administrator authentication token was rejected by the push backend (HTTP 401). Please refresh your session or sign in again."
              403 -> serverError
                ?.let { "Access denied by push backend (HTTP 403): $it" }
                ?: "Push notification dispatch was forbidden (HTTP 403). Verify that this account is an active administrator."
              404 -> if (isMissingCampaign) {
                val projectNote = serverProjectId?.let { ", workerProject=$it" }.orEmpty()
                "Push campaign \"$campaignId\" not found on backend (HTTP 404, host=$endpointHost$projectNote): ${serverError ?: "Notification campaign not found."}. Verify /notification_campaigns/$campaignId exists in Firebase project ${FirebaseConfig.PROJECT_ID} and matches the Worker's FIREBASE_PROJECT_ID."
              } else {
                "Push notification Worker endpoint not found (HTTP 404, host=$endpointHost). Verify PUSH_NOTIFICATION_DISPATCH_ENDPOINT matches your deployed Cloudflare Worker URL."
              }
              409 -> serverError
                ?.let { "Push campaign conflict (HTTP 409): $it" }
                ?: "Push campaign is already being processed or conflicts with server state (HTTP 409)."
              503 -> serverError
                ?.let { "Push service temporarily unavailable (HTTP 503): $it" }
                ?: "Push notification backend is temporarily unavailable (HTTP 503). Please retry shortly."
              else -> if (response.isSuccessful && json == null) {
                val contentType = response.header("Content-Type")?.takeIf { it.isNotBlank() } ?: "unknown"
                "Push notification Worker endpoint returned non-JSON HTTP ${response.code} (host=$endpointHost, contentType=$contentType). Verify PUSH_NOTIFICATION_DISPATCH_ENDPOINT points to your deployed Cloudflare Worker."
              } else {
                serverError ?: "Push backend returned HTTP ${response.code} (host=$endpointHost)."
              }
            }
            val retryable = when (response.code) {
              401, 408, 429, 503 -> true
              403, 404, 409 -> false
              else -> response.code >= 500
            }
            Log.w(
              TAG,
              "Push dispatch failed for campaignId=$campaignId (retry=$isRetry, host=$endpointHost, workerProject=${serverProjectId ?: "unknown"}, http=${response.code}): $errMsg"
            )
            PushCampaignDispatchResult.Failed(
              errorMessage = errMsg,
              retryable = retryable,
              httpStatusCode = response.code
            )
          }
        }
      } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
      } catch (e: java.net.SocketTimeoutException) {
        val host = runCatching { java.net.URI(endpoint).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: endpoint
        val msg = "Timed out waiting for push notification backend response (host=$host). Tap Retry to check or continue delivery."
        Log.w(TAG, "Push dispatch timeout for $campaignId (host=$host): ${e.message}")
        PushCampaignDispatchResult.Failed(errorMessage = msg, retryable = true)
      } catch (e: java.net.UnknownHostException) {
        val host = runCatching { java.net.URI(endpoint).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: endpoint
        val msg = "Cannot resolve push notification backend host ($host). Verify PUSH_NOTIFICATION_DISPATCH_ENDPOINT and your internet connection, then tap Retry."
        Log.w(TAG, "Push dispatch DNS failure for $campaignId (host=$host): ${e.message}")
        PushCampaignDispatchResult.Failed(errorMessage = msg, retryable = true)
      } catch (e: java.net.ConnectException) {
        val host = runCatching { java.net.URI(endpoint).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: endpoint
        val msg = "Failed to connect to push notification backend ($host). Check your network and tap Retry."
        Log.w(TAG, "Push dispatch connect failure for $campaignId (host=$host): ${e.message}")
        PushCampaignDispatchResult.Failed(errorMessage = msg, retryable = true)
      } catch (e: Exception) {
        val msg = e.message ?: "Network error contacting push notification backend."
        Log.w(TAG, "Push dispatch exception for $campaignId: $msg")
        PushCampaignDispatchResult.Failed(errorMessage = msg, retryable = true)
      }
    }
  }
}
