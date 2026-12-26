package com.example.data.admin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Result of a server-side Firebase Auth + Firestore user account status update.
 */
data class UserStatusUpdateOutcome(
  val targetUid: String,
  val enabled: Boolean,
  val authDisabled: Boolean,
  val tokensRevoked: Boolean
)

/**
 * Result of a permanent server-side user account deletion.
 */
data class UserDeletionOutcome(
  val targetUid: String,
  val authDeleted: Boolean,
  val profileDeleted: Boolean,
  val deletedSubcollectionDocs: Int,
  val sharedResourcesUntouched: Boolean = true
)

/**
 * Abstraction for the trusted free-tier backend Worker (`user-admin-worker/`)
 * that performs privileged Firebase Auth operations without embedding service
 * account secrets in the Android client.
 */
interface UserAdminBackendClient {
  val isConfigured: Boolean

  suspend fun setUserAccountEnabled(
    idToken: String,
    targetUid: String,
    enabled: Boolean
  ): Result<UserStatusUpdateOutcome>

  suspend fun deleteUserAccountPermanently(
    idToken: String,
    targetUid: String
  ): Result<UserDeletionOutcome>
}

/**
 * Holds the optional deployed URL of `user-admin-worker/`.
 * Kept separate from FirebaseConfig.kt to avoid modifying core Firebase configuration.
 */
object UserAdminBackendConfig {
  /**
   * Set to the deployed HTTPS base URL of `user-admin-worker` (e.g.
   * `https://nursing-library-user-admin.<account>.workers.dev`).
   * Leave blank until the Worker is deployed; never embed credentials here.
   */
  const val DEFAULT_USER_ADMIN_WORKER_URL: String = ""
}

class HttpUserAdminBackendClient(
  private val baseUrl: String = UserAdminBackendConfig.DEFAULT_USER_ADMIN_WORKER_URL,
  private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(25, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .build()
) : UserAdminBackendClient {

  private val normalizedBaseUrl: String
    get() = baseUrl.trim().trimEnd('/')

  override val isConfigured: Boolean
    get() {
      val candidate = normalizedBaseUrl
      if (candidate.isEmpty() || candidate.any { it.isWhitespace() }) return false
      val parsed = candidate.toHttpUrlOrNull() ?: return false
      return parsed.isHttps &&
        parsed.host.isNotBlank() &&
        parsed.username.isEmpty() &&
        parsed.password.isEmpty()
    }

  override suspend fun setUserAccountEnabled(
    idToken: String,
    targetUid: String,
    enabled: Boolean
  ): Result<UserStatusUpdateOutcome> = withContext(Dispatchers.IO) {
    if (!isConfigured) {
      return@withContext Result.failure(
        IllegalStateException("User admin backend endpoint is not configured.")
      )
    }
    if (idToken.isBlank()) {
      return@withContext Result.failure(
        SecurityException("Valid administrator session token is required.")
      )
    }
    val payload = JSONObject()
      .put("targetUid", targetUid.trim())
      .put("enabled", enabled)
      .toString()

    val request = Request.Builder()
      .url("$normalizedBaseUrl/admin/users/set-status")
      .header("Authorization", "Bearer $idToken")
      .header("Content-Type", "application/json")
      .post(payload.toRequestBody(JSON_MEDIA_TYPE))
      .build()

    runCatching {
      client.newCall(request).execute().use { response ->
        val bodyStr = response.body?.string().orEmpty()
        val json = runCatching { JSONObject(bodyStr) }.getOrNull()
        if (!response.isSuccessful || json == null || (json.has("success") && !json.optBoolean("success", false))) {
          val msg = json?.optString("error").orEmpty()
            .ifBlank { "Backend status update failed (HTTP ${response.code})." }
          throw IllegalStateException(msg)
        }
        UserStatusUpdateOutcome(
          targetUid = json.optString("targetUid").orEmpty().ifBlank { targetUid },
          enabled = json.optBoolean("enabled", enabled),
          authDisabled = json.optBoolean("authDisabled", !enabled),
          tokensRevoked = json.optBoolean("tokensRevoked", !enabled)
        )
      }
    }
  }

  override suspend fun deleteUserAccountPermanently(
    idToken: String,
    targetUid: String
  ): Result<UserDeletionOutcome> = withContext(Dispatchers.IO) {
    if (!isConfigured) {
      return@withContext Result.failure(
        IllegalStateException(
          "Permanent account deletion requires deploying the secure user-admin Worker backend so the Firebase Authentication account and private user records are removed together without partial deletion."
        )
      )
    }
    if (idToken.isBlank()) {
      return@withContext Result.failure(
        SecurityException("Valid administrator session token is required.")
      )
    }
    val payload = JSONObject()
      .put("targetUid", targetUid.trim())
      .put("confirmPermanentDelete", true)
      .toString()

    val request = Request.Builder()
      .url("$normalizedBaseUrl/admin/users/delete")
      .header("Authorization", "Bearer $idToken")
      .header("Content-Type", "application/json")
      .post(payload.toRequestBody(JSON_MEDIA_TYPE))
      .build()

    runCatching {
      client.newCall(request).execute().use { response ->
        val bodyStr = response.body?.string().orEmpty()
        val json = runCatching { JSONObject(bodyStr) }.getOrNull()
        if (
          !response.isSuccessful ||
          json == null ||
          json.optBoolean("success", false) != true ||
          json.optBoolean("incomplete", false)
        ) {
          val retryable = json?.optBoolean("retryable", false) == true
          val fallbackMsg = if (retryable) {
            "Account deletion is incomplete and can be safely retried (HTTP ${response.code})."
          } else {
            "Permanent deletion failed (HTTP ${response.code})."
          }
          val msg = json?.optString("error").orEmpty().ifBlank { fallbackMsg }
          throw IllegalStateException(msg)
        }
        UserDeletionOutcome(
          targetUid = json.optString("targetUid", targetUid),
          authDeleted = json.optBoolean("authDeleted", false),
          profileDeleted = json.optBoolean("profileDeleted", false),
          deletedSubcollectionDocs = json.optInt("deletedSubcollectionDocs", 0),
          sharedResourcesUntouched = json.optBoolean("sharedResourcesUntouched", true)
        )
      }
    }
  }

  companion object {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  }
}
