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
    val fcmTransientFailedCount: Int = 0,
    val fcmDeliveryStatus: String? = null,
    val inboxPersistenceStatus: String? = null,
    val inboxWriteFailedCount: Int = 0,
    val inboxUpdateFailedCount: Int = 0,
    val uidSetsAligned: Boolean = true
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

sealed class PushCampaignDeleteResult {
  data class Deleted(
    val campaignId: String,
    val deletedInboxCount: Int,
    val batchesExecuted: Int = 0,
    val alreadyDeleted: Boolean = false,
    val message: String? = null
  ) : PushCampaignDeleteResult()

  data class InProgress(
    val campaignId: String,
    val deletedInboxCount: Int,
    val batchesExecuted: Int = 0,
    val message: String? = null
  ) : PushCampaignDeleteResult()

  data class Failed(
    val errorMessage: String,
    val retryable: Boolean = true,
    val httpStatusCode: Int? = null,
    val code: String? = null,
    val deletedInboxCount: Int? = null,
    val inDeletingState: Boolean = false
  ) : PushCampaignDeleteResult()
}

interface PushNotificationDispatcher {
  suspend fun dispatchCampaign(
    campaignId: String,
    firebaseIdToken: String?,
    isRetry: Boolean = false
  ): PushCampaignDispatchResult

  suspend fun deleteCampaign(
    campaignId: String,
    firebaseIdToken: String?
  ): PushCampaignDeleteResult = PushCampaignDeleteResult.Failed(
    errorMessage = "Campaign deletion is not supported by this dispatcher.",
    retryable = false
  )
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

    internal fun sanitizeDiagnosticText(raw: String?): String {
      if (raw.isNullOrBlank()) return ""
      return raw
        .replace(Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----", RegexOption.IGNORE_CASE), "[REDACTED_PRIVATE_KEY]")
        .replace(Regex("Bearer\\s+[A-Za-z0-9._~+/=-]+", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
        .replace(Regex("\\beyJ[A-Za-z0-9_-]*\\.[A-Za-z0-9_-]*\\.[A-Za-z0-9_-]*"), "[REDACTED_JWT]")
        .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[REDACTED_EMAIL]")
        .replace(
          Regex(
            "\\b(access_token|id_token|refresh_token|private_key|fcm_token|token|secret|password|authorization)\\s*[:=]\\s*(\"[^\"]*\"|'[^']*'|[^\\s,;]+)",
            RegexOption.IGNORE_CASE
          )
        ) { match -> "${match.groupValues[1]}=[REDACTED]" }
        .replace(
          Regex(
            "\\b(uid|user_id|userId|createdByUid)\\s*[:=]\\s*(\"[^\"]*\"|'[^']*'|[^\\s,;]+)",
            RegexOption.IGNORE_CASE
          )
        ) { match -> "${match.groupValues[1]}=[REDACTED_UID]" }
        .replace(Regex("[\\r\\n]+"), " ")
        .trim()
        .take(240)
    }

    internal fun resolveDeleteEndpointUrl(dispatchEndpoint: String): String {
      val trimmed = dispatchEndpoint.trim().trimEnd('/')
      if (trimmed.isBlank()) return ""
      return when {
        trimmed.endsWith("/dispatch-campaign", ignoreCase = true) ->
          trimmed.dropLast("/dispatch-campaign".length) + "/delete-campaign"
        trimmed.endsWith("/delete-campaign", ignoreCase = true) -> trimmed
        else -> "$trimmed/delete-campaign"
      }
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

    val cleanCampaignId = campaignId.trim()
    if (!Regex("^[a-zA-Z0-9_-]{3,128}$").matches(cleanCampaignId)) {
      return PushCampaignDispatchResult.Failed(
        errorMessage = "Invalid campaignId \"$cleanCampaignId\" before push dispatch.",
        retryable = false
      )
    }

    return withContext(Dispatchers.IO) {
      try {
        val payload = JSONObject().apply {
          put("campaignId", cleanCampaignId)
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
              fcmTransientFailedCount = json.optInt("fcmTransientFailedCount", 0),
              fcmDeliveryStatus = json.optString("fcmDeliveryStatus").takeIf { it.isNotBlank() },
              inboxPersistenceStatus = json.optString("inboxPersistenceStatus").takeIf { it.isNotBlank() },
              inboxWriteFailedCount = json.optInt("inboxWriteFailedCount", 0),
              inboxUpdateFailedCount = json.optInt("inboxUpdateFailedCount", 0),
              uidSetsAligned = if (json.has("uidSetsAligned")) json.optBoolean("uidSetsAligned", true) else true
            )
          } else {
            val endpointHost = try {
              java.net.URI(endpoint).host?.takeIf { it.isNotBlank() } ?: endpoint
            } catch (_: Exception) {
              endpoint
            }
            val serverError = json?.optString("error")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverCode = json?.optString("code")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverStatus = json?.optString("status")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverCampaignId = json?.optString("campaignId")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverDocumentPath = json?.optString("documentPath")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverProjectId = json?.optString("projectId")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverDatabase = json?.optString("database")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverCollection = json?.optString("collection")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverOperation = json?.optString("operation")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverFirestoreErrorStatus = json?.optString("firestoreErrorStatus")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverUpstreamStatus = if (json != null && json.has("upstreamStatus") && !json.isNull("upstreamStatus")) json.optInt("upstreamStatus") else null
            val serverSaProjectMatch = if (json != null && json.has("serviceAccountMatchesProject") && !json.isNull("serviceAccountMatchesProject")) {
              json.optBoolean("serviceAccountMatchesProject")
            } else {
              null
            }
            val campaignIdMatches = serverCampaignId == null || serverCampaignId == cleanCampaignId
            val projectMismatch = serverProjectId != null && serverProjectId != FirebaseConfig.PROJECT_ID
            val databaseMismatch = serverDatabase != null && serverDatabase != "(default)"
            val isEndpointNotFound = response.code == 404 &&
              serverCode.equals("ENDPOINT_NOT_FOUND", ignoreCase = true)
            val isMissingCampaign = response.code == 404 && !isEndpointNotFound && (
              serverCode.equals("CAMPAIGN_NOT_FOUND", ignoreCase = true) ||
                serverCode.equals("FIRESTORE_RESOURCE_NOT_FOUND", ignoreCase = true) ||
                serverStatus.equals("NOT_FOUND", ignoreCase = true) ||
                serverError?.contains("campaign", ignoreCase = true) == true
              )
            val isFirestorePermissionDenied = response.code == 403 &&
              serverCode.equals("FIRESTORE_PERMISSION_DENIED", ignoreCase = true)
            val errMsg = when (response.code) {
              401 -> serverError
                ?.let { "Authorization expired or rejected (HTTP 401): $it" }
                ?: "Administrator authentication token was rejected by the push backend (HTTP 401). Please refresh your session or sign in again."
              403 -> if (isFirestorePermissionDenied) {
                val diagParts = buildList {
                  add("code=$serverCode")
                  add("host=$endpointHost")
                  add("androidProject=${FirebaseConfig.PROJECT_ID}")
                  serverProjectId?.let { add("workerProject=$it") }
                  if (projectMismatch) add("PROJECT_MISMATCH")
                  serverDatabase?.let { add("db=$it") }
                  if (databaseMismatch) add("DATABASE_MISMATCH")
                  add("campaignId=$cleanCampaignId")
                  serverFirestoreErrorStatus?.let { add("firestoreStatus=$it") }
                  if (serverSaProjectMatch == false) add("saProjectMatch=false")
                }.joinToString(", ")
                "Firestore denied Worker access loading campaign \"$cleanCampaignId\" (HTTP 403, $diagParts): ${serverError ?: "Permission denied."}"
              } else {
                serverError
                  ?.let { "Access denied by push backend (HTTP 403): $it" }
                  ?: "Push notification dispatch was forbidden (HTTP 403). Verify that this account is an active administrator."
              }
              404 -> if (isMissingCampaign) {
                val resolvedCollection = serverCollection ?: PushNotificationRepository.COLLECTION_CAMPAIGNS
                val diagParts = buildList {
                  serverCode?.let { add("code=$it") }
                  add("host=$endpointHost")
                  add("androidProject=${FirebaseConfig.PROJECT_ID}")
                  serverProjectId?.let { add("workerProject=$it") }
                  if (projectMismatch) add("PROJECT_MISMATCH")
                  serverDatabase?.let { add("db=$it") }
                  if (databaseMismatch) add("DATABASE_MISMATCH")
                  add("collection=$resolvedCollection")
                  add("campaignId=$cleanCampaignId")
                  serverCampaignId?.let { add("workerCampaignId=$it") }
                  add("idMatch=$campaignIdMatches")
                  serverOperation?.let { add("op=$it") }
                  serverUpstreamStatus?.let { add("upstreamHttp=$it") }
                  serverFirestoreErrorStatus?.let { add("firestoreStatus=$it") }
                  if (serverSaProjectMatch == false) add("saProjectMatch=false")
                }.joinToString(", ")
                "Push campaign \"$cleanCampaignId\" not found on backend (HTTP 404, $diagParts): ${serverError ?: "Notification campaign not found."}. Verify /${serverDocumentPath ?: "$resolvedCollection/$cleanCampaignId"} exists in Firebase project ${FirebaseConfig.PROJECT_ID} and matches the Worker's FIREBASE_PROJECT_ID."
              } else {
                val codeNote = serverCode?.let { "code=$it, " }.orEmpty()
                val opNote = serverOperation?.let { ", op=$it" }.orEmpty()
                "Push notification Worker endpoint not found (HTTP 404, ${codeNote}host=$endpointHost$opNote). Verify PUSH_NOTIFICATION_DISPATCH_ENDPOINT matches your deployed Cloudflare Worker URL."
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
              "Push dispatch failed for campaignId=$cleanCampaignId (retry=$isRetry, code=${serverCode ?: "NONE"}, host=$endpointHost, androidProject=${FirebaseConfig.PROJECT_ID}, workerProject=${serverProjectId ?: "unknown"}, workerCampaignId=${serverCampaignId ?: "none"}, idMatch=$campaignIdMatches, db=${serverDatabase ?: "unknown"}, collection=${serverCollection ?: "unknown"}, op=${serverOperation ?: "dispatch_campaign"}, saProjectMatch=${serverSaProjectMatch ?: "unknown"}, http=${response.code}): $errMsg"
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

  override suspend fun deleteCampaign(
    campaignId: String,
    firebaseIdToken: String?
  ): PushCampaignDeleteResult {
    val deleteEndpoint = resolveDeleteEndpointUrl(endpointUrlProvider())
    if (deleteEndpoint.isBlank() || !deleteEndpoint.startsWith("https://")) {
      return PushCampaignDeleteResult.Failed(
        errorMessage = "Push notification backend Worker URL is not configured.",
        retryable = false
      )
    }
    if (firebaseIdToken.isNullOrBlank()) {
      return PushCampaignDeleteResult.Failed(
        errorMessage = "Missing Administrator Firebase ID token for campaign deletion.",
        retryable = true
      )
    }
    val cleanCampaignId = campaignId.trim()
    if (!Regex("^[a-zA-Z0-9_-]{3,128}$").matches(cleanCampaignId)) {
      return PushCampaignDeleteResult.Failed(
        errorMessage = "Invalid campaignId \"$cleanCampaignId\" before delete.",
        retryable = false
      )
    }

    return withContext(Dispatchers.IO) {
      try {
        val payload = JSONObject().apply {
          put("campaignId", cleanCampaignId)
        }
        val request = Request.Builder()
          .url(deleteEndpoint)
          .addHeader("Authorization", "Bearer $firebaseIdToken")
          .addHeader("Content-Type", "application/json")
          .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
          .build()

        client.newCall(request).execute().use { response ->
          val rawBody = response.body?.string().orEmpty()
          val json = runCatching { JSONObject(rawBody) }.getOrNull()
          val deletedCount = if (json != null && json.has("deletedInboxCount")) {
            json.optInt("deletedInboxCount", 0)
          } else {
            0
          }
          val batchesExecuted = json?.optInt("batchesExecuted", 0) ?: 0

          if (response.isSuccessful && json != null) {
            val isCompleted = json.optBoolean("completed", false) || json.optBoolean("deleted", false)
            val hasMore = json.optBoolean("hasMore", !isCompleted)
            val message = json.optString("message").takeIf { it.isNotBlank() }
            if (isCompleted && !hasMore) {
              PushCampaignDeleteResult.Deleted(
                campaignId = cleanCampaignId,
                deletedInboxCount = deletedCount,
                batchesExecuted = batchesExecuted,
                alreadyDeleted = json.optBoolean("alreadyDeleted", false),
                message = message
              )
            } else {
              PushCampaignDeleteResult.InProgress(
                campaignId = cleanCampaignId,
                deletedInboxCount = deletedCount,
                batchesExecuted = batchesExecuted,
                message = message
              )
            }
          } else {
            val serverCode = json?.optString("code")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverStatus = json?.optString("status")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val serverError = json?.optString("error")?.takeIf { it.isNotBlank() }?.let { sanitizeDiagnosticText(it) }
            val retryable = if (json != null && json.has("retryable")) {
              json.optBoolean("retryable", response.code >= 500 || response.code == 401 || response.code == 429)
            } else {
              response.code == 401 || response.code == 408 || response.code == 429 || response.code >= 500
            }
            val inDeleting = serverStatus.equals("DELETING", ignoreCase = true)
            val msg = serverError ?: when (response.code) {
              401 -> "Authorization expired or rejected (HTTP 401). Please refresh your session or sign in again."
              403 -> "Access denied deleting campaign (HTTP 403). Active Administrator role required."
              409 -> "Campaign cannot be deleted right now (HTTP 409)."
              else -> "Failed deleting campaign (HTTP ${response.code})."
            }
            PushCampaignDeleteResult.Failed(
              errorMessage = msg,
              retryable = retryable,
              httpStatusCode = response.code,
              code = serverCode,
              deletedInboxCount = if (json != null && json.has("deletedInboxCount")) deletedCount else null,
              inDeletingState = inDeleting
            )
          }
        }
      } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
      } catch (e: Exception) {
        val msg = sanitizeDiagnosticText(e.message) .ifBlank { "Network error deleting campaign." }
        PushCampaignDeleteResult.Failed(
          errorMessage = msg,
          retryable = true
        )
      }
    }
  }
}
