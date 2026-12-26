package com.example.data.notifications

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import com.example.data.FirebaseConfig
import com.example.data.awaitResult
import com.google.firebase.firestore.FieldValue
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest

/**
 * Manages FCM device token registration, refresh, multi-device persistence,
 * and safe token unbinding during logout and account switching.
 *
 * Firestore path: `/users/{uid}/fcm_tokens/{tokenId}`
 * where `tokenId = sha256(token).take(32)` so each device has a deterministic document ID.
 */
object FcmTokenManager {
  private const val TAG = "FcmTokenManager"
  private const val PREFS_NAME = "nursing_fcm_token_prefs"
  private const val KEY_LAST_TOKEN = "last_fcm_token"
  private const val KEY_LAST_BOUND_UID = "last_bound_uid"

  @Volatile
  private var prefs: SharedPreferences? = null

  @Volatile
  private var appContextRef: Context? = null

  fun init(context: Context) {
    val appCtx = context.applicationContext
    appContextRef = appCtx
    prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  }

  fun computeTokenId(token: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(token.trim().toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }.take(32)
  }

  fun getCachedToken(): String? = prefs?.getString(KEY_LAST_TOKEN, null)?.takeIf { it.isNotBlank() }

  fun getLastBoundUid(): String? = prefs?.getString(KEY_LAST_BOUND_UID, null)?.takeIf { it.isNotBlank() }

  private fun saveLocalBinding(token: String, uid: String?) {
    prefs?.edit()?.apply {
      putString(KEY_LAST_TOKEN, token)
      if (uid.isNullOrBlank()) {
        remove(KEY_LAST_BOUND_UID)
      } else {
        putString(KEY_LAST_BOUND_UID, uid)
      }
      apply()
    }
  }

  /**
   * Fetches the current FCM token from FirebaseMessaging and registers it for the active authenticated [uid].
   * Never registers tokens for guest or unauthenticated sessions.
   */
  suspend fun syncCurrentDeviceTokenForUser(uid: String, explicitToken: String? = null): Result<String> {
    val cleanUid = uid.trim()
    if (cleanUid.isEmpty()) {
      return Result.failure(IllegalArgumentException("Authenticated UID is required to register FCM token."))
    }

    val fs = FirebaseConfig.firestore
      ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
    val authUid = FirebaseConfig.auth?.currentUser?.uid
    if (authUid.isNullOrBlank() || authUid != cleanUid) {
      return Result.failure(SecurityException("Cannot register FCM token when Firebase Auth UID does not match active user."))
    }

    val token = explicitToken?.trim()?.takeIf { it.length >= 20 } ?: try {
      withTimeout(10_000L) {
        FirebaseMessaging.getInstance().token.awaitResult().trim()
      }
    } catch (e: Exception) {
      Log.w(TAG, "Unable to fetch FCM token: ${e.message}")
      return Result.failure(e)
    }

    if (token.length < 20) {
      return Result.failure(IllegalStateException("Received invalid FCM token."))
    }

    // If this device was previously bound to another UID, attempt best-effort cleanup first
    val previousUid = getLastBoundUid()
    val previousToken = getCachedToken()
    if (!previousToken.isNullOrBlank() && previousToken != token && previousUid == cleanUid) {
      deleteTokenFromFirestore(cleanUid, previousToken)
    }

    val tokenId = computeTokenId(token)
    val deviceModel = listOfNotNull(
      Build.MANUFACTURER?.trim()?.takeIf { it.isNotEmpty() },
      Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }
    ).joinToString(" ").take(120).ifBlank { "Android Device" }

    val payload = mapOf(
      "tokenId" to tokenId,
      "token" to token,
      "platform" to "ANDROID",
      "deviceModel" to deviceModel,
      "appVersionName" to BuildConfig.VERSION_NAME.take(40),
      "isActive" to true,
      "createdAt" to FieldValue.serverTimestamp(),
      "updatedAt" to FieldValue.serverTimestamp()
    )

    return try {
      withTimeout(12_000L) {
        fs.collection("users")
          .document(cleanUid)
          .collection("fcm_tokens")
          .document(tokenId)
          .set(payload)
          .awaitResult()
      }
      saveLocalBinding(token, cleanUid)
      Log.i(TAG, "Registered FCM device token ($tokenId) for uid=$cleanUid")
      Result.success(tokenId)
    } catch (e: Exception) {
      Log.w(TAG, "Failed to persist FCM token for uid=$cleanUid: ${e.message}")
      Result.failure(e)
    }
  }

  /**
   * Unbinds the current device token from [uid] during logout or account switching so the
   * signed-out user's notifications NEVER leak to the next account or guest session.
   */
  suspend fun unbindDeviceTokenForUser(uid: String?): Boolean {
    val cleanUid = uid?.trim()?.takeIf { it.isNotEmpty() } ?: getLastBoundUid() ?: return false
    val token = getCachedToken() ?: try {
      withTimeout(5_000L) {
        FirebaseMessaging.getInstance().token.awaitResult().trim()
      }
    } catch (_: Exception) {
      null
    }

    var deleted = false
    if (!token.isNullOrBlank()) {
      deleted = deleteTokenFromFirestore(cleanUid, token)
    }
    prefs?.edit()?.remove(KEY_LAST_BOUND_UID)?.apply()
    NotificationChannelManager.cancelAllNotifications(appContextRef)
    return deleted
  }

  private suspend fun deleteTokenFromFirestore(uid: String, token: String): Boolean {
    val fs = FirebaseConfig.firestore ?: return false
    val authUid = FirebaseConfig.auth?.currentUser?.uid
    if (authUid != uid) return false
    val tokenId = computeTokenId(token)
    return try {
      withTimeout(8_000L) {
        fs.collection("users")
          .document(uid)
          .collection("fcm_tokens")
          .document(tokenId)
          .delete()
          .awaitResult()
      }
      Log.i(TAG, "Removed FCM token ($tokenId) for uid=$uid")
      true
    } catch (e: Exception) {
      Log.w(TAG, "Failed removing FCM token ($tokenId) for uid=$uid: ${e.message}")
      false
    }
  }
}
