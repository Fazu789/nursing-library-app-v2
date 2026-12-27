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
  private const val KEY_LAST_APP_VERSION = "last_app_version"

  internal interface TokenFirestoreBackend {
    suspend fun setToken(uid: String, tokenId: String, payload: Map<String, Any>)
    suspend fun deleteToken(uid: String, tokenId: String)
  }

  @Volatile
  private var prefs: SharedPreferences? = null

  @Volatile
  private var appContextRef: Context? = null

  @androidx.annotation.VisibleForTesting
  internal var tokenBackendOverride: TokenFirestoreBackend? = null

  @androidx.annotation.VisibleForTesting
  internal var appVersionProvider: () -> String = { BuildConfig.VERSION_NAME.take(40) }

  @androidx.annotation.VisibleForTesting
  internal var authUidProviderOverride: (() -> String?)? = null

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

  fun getLastAppVersion(): String? = prefs?.getString(KEY_LAST_APP_VERSION, null)?.takeIf { it.isNotBlank() }

  internal fun clearCachedBinding() {
    prefs?.edit()?.apply {
      remove(KEY_LAST_TOKEN)
      remove(KEY_LAST_BOUND_UID)
      remove(KEY_LAST_APP_VERSION)
      apply()
    }
  }

  private fun saveLocalBinding(token: String, uid: String?, appVersion: String) {
    prefs?.edit()?.apply {
      putString(KEY_LAST_TOKEN, token)
      if (uid.isNullOrBlank()) {
        remove(KEY_LAST_BOUND_UID)
        remove(KEY_LAST_APP_VERSION)
      } else {
        putString(KEY_LAST_BOUND_UID, uid)
        putString(KEY_LAST_APP_VERSION, appVersion)
      }
      apply()
    }
  }

  /**
   * Fetches the current FCM token from FirebaseMessaging and registers it for the active authenticated [uid].
   * Skips writing to Firestore if uid, token, and appVersionName already match the cached binding.
   * Never registers tokens for guest or unauthenticated sessions.
   */
  suspend fun syncCurrentDeviceTokenForUser(uid: String, explicitToken: String? = null): Result<String> {
    val cleanUid = uid.trim()
    if (cleanUid.isEmpty()) {
      return Result.failure(IllegalArgumentException("Authenticated UID is required to register FCM token."))
    }

    val overrideBackend = tokenBackendOverride
    val fs = if (overrideBackend == null) {
      FirebaseConfig.firestore
        ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
    } else {
      null
    }
    val authUid = authUidProviderOverride?.invoke() ?: FirebaseConfig.auth?.currentUser?.uid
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

    val currentAppVersion = appVersionProvider().trim().take(40)
    val previousUid = getLastBoundUid()
    val previousToken = getCachedToken()
    val previousAppVersion = getLastAppVersion()
    val tokenId = computeTokenId(token)

    // Skip Firestore set() when uid, token, and app version are unchanged.
    if (previousUid == cleanUid && previousToken == token && previousAppVersion == currentAppVersion) {
      Log.i(TAG, "Skipped FCM token Firestore write (uid, token, and appVersion unchanged).")
      return Result.success(tokenId)
    }

    // If the same UID rotated to a new token on this device, remove the superseded token first.
    if (!previousToken.isNullOrBlank() && previousToken != token && previousUid == cleanUid) {
      deleteTokenFromFirestore(cleanUid, previousToken)
    }

    val deviceModel = listOfNotNull(
      Build.MANUFACTURER?.trim()?.takeIf { it.isNotEmpty() },
      Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }
    ).joinToString(" ").take(120).ifBlank { "Android Device" }

    val payload = mapOf<String, Any>(
      "tokenId" to tokenId,
      "token" to token,
      "platform" to "ANDROID",
      "deviceModel" to deviceModel,
      "appVersionName" to currentAppVersion,
      "isActive" to true,
      "createdAt" to FieldValue.serverTimestamp(),
      "updatedAt" to FieldValue.serverTimestamp()
    )

    return try {
      withTimeout(12_000L) {
        if (overrideBackend != null) {
          overrideBackend.setToken(cleanUid, tokenId, payload)
        } else {
          fs!!.collection("users")
            .document(cleanUid)
            .collection("fcm_tokens")
            .document(tokenId)
            .set(payload)
            .awaitResult()
        }
      }
      saveLocalBinding(token, cleanUid, currentAppVersion)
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
   * Always clears the local token binding cache so the next sign-in registers cleanly.
   */
  suspend fun unbindDeviceTokenForUser(uid: String?): Boolean {
    val cleanUid = uid?.trim()?.takeIf { it.isNotEmpty() } ?: getLastBoundUid()
    val token = getCachedToken() ?: try {
      withTimeout(5_000L) {
        FirebaseMessaging.getInstance().token.awaitResult().trim()
      }
    } catch (_: Exception) {
      null
    }

    var deleted = false
    if (!cleanUid.isNullOrBlank() && !token.isNullOrBlank()) {
      deleted = deleteTokenFromFirestore(cleanUid, token)
    }
    clearCachedBinding()
    NotificationChannelManager.cancelAllNotifications(appContextRef)
    return deleted
  }

  private suspend fun deleteTokenFromFirestore(uid: String, token: String): Boolean {
    val overrideBackend = tokenBackendOverride
    val fs = if (overrideBackend == null) FirebaseConfig.firestore ?: return false else null
    val authUid = authUidProviderOverride?.invoke() ?: FirebaseConfig.auth?.currentUser?.uid
    if (authUid != uid) return false
    val tokenId = computeTokenId(token)
    return try {
      withTimeout(8_000L) {
        if (overrideBackend != null) {
          overrideBackend.deleteToken(uid, tokenId)
        } else {
          fs!!.collection("users")
            .document(uid)
            .collection("fcm_tokens")
            .document(tokenId)
            .delete()
            .awaitResult()
        }
      }
      if (getCachedToken() == token && getLastBoundUid() == uid) {
        clearCachedBinding()
      }
      Log.i(TAG, "Removed FCM token ($tokenId) for uid=$uid")
      true
    } catch (e: Exception) {
      Log.w(TAG, "Failed removing FCM token ($tokenId) for uid=$uid: ${e.message}")
      false
    }
  }
}
