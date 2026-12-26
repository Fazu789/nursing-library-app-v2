package com.example.data

import android.util.Log
import com.example.data.model.UserAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Sanitized new-user registration notification payload.
 * Strictly excludes passwords, authentication tokens, and sensitive credentials.
 */
data class RegistrationNotificationPayload(
  val uid: String,
  val fullName: String,
  val email: String,
  val roleLabel: String,
  val course: String,
  val semesterOrYear: Int,
  val institution: String,
  val registrationDateTime: String,
  val recipientEmail: String = NursingRepository.ADMIN_EMAIL_RECIPIENT
) {
  val notificationId: String
    get() = "reg_$uid"

  val formattedSemesterOrYear: String
    get() = if (semesterOrYear in 1..8) "Semester $semesterOrYear" else "Not specified"

  val displayInstitution: String
    get() = institution.ifBlank { "Not provided" }

  fun buildSummaryBody(): String {
    return buildString {
      appendLine("A new user has registered on the Nursing Library platform.")
      appendLine()
      appendLine("Full Name: $fullName")
      appendLine("Email Address: $email")
      appendLine("Role: $roleLabel")
      appendLine("Course: ${course.ifBlank { "Not specified" }}")
      appendLine("Semester / Year: $formattedSemesterOrYear")
      appendLine("Institution: $displayInstitution")
      appendLine("Registration Date and Time: $registrationDateTime")
      appendLine()
      append("Admin Notification Recipient: $recipientEmail")
    }
  }

  companion object {
    fun fromUserAccount(
      account: UserAccount,
      registrationDateTime: String = account.registrationDateTime,
      recipientEmail: String = NursingRepository.ADMIN_EMAIL_RECIPIENT
    ): RegistrationNotificationPayload {
      return RegistrationNotificationPayload(
        uid = account.id,
        fullName = account.fullName.trim(),
        email = account.email.trim(),
        roleLabel = account.role.label,
        course = account.course.trim(),
        semesterOrYear = account.semesterOrYear,
        institution = account.institution.trim(),
        registrationDateTime = registrationDateTime.ifBlank { account.registrationDateTime },
        recipientEmail = recipientEmail
      )
    }
  }
}

sealed class RegistrationNotificationResult {
  data class Delivered(
    val notificationId: String,
    val deduplicated: Boolean = false,
    val providerMessageId: String? = null
  ) : RegistrationNotificationResult()

  data class NotConfigured(
    val reason: String
  ) : RegistrationNotificationResult()

  data class Failed(
    val errorMessage: String,
    val retryable: Boolean = true
  ) : RegistrationNotificationResult()
}

interface RegistrationNotificationDispatcher {
  suspend fun notifyNewRegistration(
    payload: RegistrationNotificationPayload,
    firebaseIdToken: String?
  ): RegistrationNotificationResult
}

/**
 * Spark-plan-compatible HTTP dispatcher targeting the server-side Cloudflare Worker
 * (`/registration-email-worker`).
 *
 * Security guarantees:
 * - Embeds ZERO SMTP credentials, email provider API keys, or Firebase service account keys.
 * - Authenticates requests using the newly registered user's short-lived Firebase ID Token
 *   (`Authorization: Bearer <idToken>`).
 * - The server verifies the token cryptographically, reads the authoritative `/users/{uid}`
 *   profile from Firestore, deduplicates via `/admin_notifications/reg_{uid}`, and sends
 *   the Gmail notification to the configured administrator recipient (`ADMIN_EMAIL_RECIPIENT`).
 * - Catches all network/parsing errors cleanly so email issues NEVER block registration.
 */
class HttpRegistrationNotificationDispatcher(
  private val endpointUrlProvider: () -> String = { FirebaseConfig.REGISTRATION_NOTIFICATION_ENDPOINT },
  private val client: OkHttpClient = defaultHttpClient
) : RegistrationNotificationDispatcher {

  companion object {
    private const val TAG = "RegEmailDispatcher"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val defaultHttpClient: OkHttpClient by lazy {
      OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()
    }
  }

  override suspend fun notifyNewRegistration(
    payload: RegistrationNotificationPayload,
    firebaseIdToken: String?
  ): RegistrationNotificationResult {
    val endpoint = endpointUrlProvider().trim()
    if (endpoint.isBlank() || !endpoint.startsWith("https://")) {
      return RegistrationNotificationResult.NotConfigured(
        "Server-side registration email Worker endpoint is not configured yet."
      )
    }

    if (firebaseIdToken.isNullOrBlank()) {
      return RegistrationNotificationResult.Failed(
        errorMessage = "Missing Firebase ID token for server-side registration verification.",
        retryable = true
      )
    }

    return withContext(Dispatchers.IO) {
      try {
        // Send only UID in body; server reads authoritative profile directly from Firestore /users/{uid}
        val bodyJson = JSONObject().apply {
          put("uid", payload.uid)
        }.toString()

        val request = Request.Builder()
          .url(endpoint)
          .addHeader("Authorization", "Bearer $firebaseIdToken")
          .addHeader("Accept", "application/json")
          .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
          .build()

        client.newCall(request).execute().use { response ->
          val rawBody = response.body?.string().orEmpty()
          val parsed = runCatching { JSONObject(rawBody) }.getOrNull()
          val statusField = parsed?.optString("status", "").orEmpty()
          val notifId = parsed?.optString("notificationId", payload.notificationId)
            ?.ifBlank { payload.notificationId } ?: payload.notificationId

          when {
            response.isSuccessful && (
              statusField == "DELIVERED" ||
                statusField == "ALREADY_DELIVERED" ||
                statusField == "IN_PROGRESS" ||
                statusField == "SKIPPED_STALE"
              ) -> {
              val deduped = parsed?.optBoolean("deduplicated", statusField != "DELIVERED")
                ?: (statusField != "DELIVERED")
              val msgId = parsed?.optString("providerMessageId", "")?.ifBlank { null }
              RegistrationNotificationResult.Delivered(
                notificationId = notifId,
                deduplicated = deduped,
                providerMessageId = msgId
              )
            }

            response.code == 503 && statusField == "UNCONFIGURED" -> {
              RegistrationNotificationResult.NotConfigured(
                parsed?.optString("error", "Email backend secrets are not configured.")
                  ?.ifBlank { "Email backend secrets are not configured." }
                  ?: "Email backend secrets are not configured."
              )
            }

            response.code in 400..499 -> {
              val errMsg = parsed?.optString("error", "HTTP ${response.code}")
                ?.ifBlank { "HTTP ${response.code}" } ?: "HTTP ${response.code}"
              RegistrationNotificationResult.Failed(
                errorMessage = "Notification rejected (HTTP ${response.code}): $errMsg",
                retryable = (response.code == 401 || response.code == 408 || response.code == 429)
              )
            }

            else -> {
              val errMsg = parsed?.optString("error", "HTTP ${response.code}")
                ?.ifBlank { "HTTP ${response.code}" } ?: "HTTP ${response.code}"
              RegistrationNotificationResult.Failed(
                errorMessage = "Server email delivery failed (HTTP ${response.code}): $errMsg",
                retryable = true
              )
            }
          }
        }
      } catch (e: Exception) {
        Log.w(TAG, "Registration notification HTTP call failed safely for UID ${payload.uid}: ${e.message}")
        RegistrationNotificationResult.Failed(
          errorMessage = e.message ?: "Network error contacting registration notification service.",
          retryable = true
        )
      }
    }
  }
}
