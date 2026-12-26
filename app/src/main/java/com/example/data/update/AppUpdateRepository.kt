package com.example.data.update

import android.util.Log
import com.example.data.FirebaseConfig
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Abstraction for reading and publishing `/app_config/android_update`.
 * Production uses [FirestoreAppUpdateDataSource]; unit/Robolectric tests can inject fakes.
 */
interface AppUpdateRemoteDataSource {
  suspend fun fetchUpdateConfig(): Result<AppUpdateConfig?>
  suspend fun publishUpdateConfig(config: AppUpdateConfig, adminUid: String): Result<AppUpdateConfig>
}

/**
 * Cloud Firestore implementation for `/app_config/android_update` on project `nursing-library-79f9f`.
 * - Publicly readable (`get`) for students, teachers, admins, and guest/unauthenticated users.
 * - Writable strictly by verified active administrators (`isAdmin()` in `firestore.rules`).
 */
class FirestoreAppUpdateDataSource : AppUpdateRemoteDataSource {

  companion object {
    private const val TAG = "AppUpdateFirestore"
    const val COLLECTION_APP_CONFIG = "app_config"
    const val DOCUMENT_ANDROID_UPDATE = "android_update"
    private const val NETWORK_TIMEOUT_MS = 8_000L

    fun buildFirestorePayload(config: AppUpdateConfig, adminUid: String): Map<String, Any> {
      val map = linkedMapOf<String, Any>(
        "latestVersionCode" to config.latestVersionCode,
        "latestVersionName" to config.latestVersionName.trim(),
        "minimumSupportedVersionCode" to config.minimumSupportedVersionCode,
        "apkDownloadUrl" to config.apkDownloadUrl.trim(),
        "apkSha256" to AppUpdateValidator.normalizeSha256(config.apkSha256),
        "forceUpdate" to config.forceUpdate,
        "updateTitle" to config.updateTitle.trim(),
        "releaseNotes" to config.releaseNotes.trim(),
        "isUpdateEnabled" to config.isUpdateEnabled,
        "updatedBy" to adminUid,
        "updatedAt" to FieldValue.serverTimestamp()
      )
      config.expectedApkSizeBytes?.takeIf { it >= 0L }?.let { size ->
        map["expectedApkSizeBytes"] = size
      }
      return map
    }
  }

  override suspend fun fetchUpdateConfig(): Result<AppUpdateConfig?> = withContext(Dispatchers.IO) {
    val firestore = FirebaseConfig.firestore
      ?: return@withContext Result.failure(
        IllegalStateException("Cloud Firestore is currently unavailable. Please check your connection.")
      )

    try {
      val docRef = firestore
        .collection(COLLECTION_APP_CONFIG)
        .document(DOCUMENT_ANDROID_UPDATE)

      // Prefer fresh server data with timeout so updates are detected immediately; fall back to cache on transient failure.
      val snapshot = try {
        withTimeout(NETWORK_TIMEOUT_MS) {
          docRef.get(Source.SERVER).await()
        }
      } catch (e: TimeoutCancellationException) {
        Log.w(TAG, "Server update check timed out; attempting local Firestore cache.")
        try {
          docRef.get(Source.CACHE).await()
        } catch (_: Exception) {
          return@withContext Result.failure(
            IllegalStateException("Update check timed out. Please verify your internet connection.")
          )
        }
      } catch (e: CancellationException) {
        throw e
      } catch (serverErr: Exception) {
        Log.w(TAG, "Server update check failed (${serverErr.message}); checking local cache.")
        try {
          docRef.get(Source.CACHE).await()
        } catch (_: Exception) {
          return@withContext Result.failure(serverErr)
        }
      }

      if (!snapshot.exists()) {
        return@withContext Result.success(null)
      }
      Result.success(parseSnapshot(snapshot))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Unable to load /app_config/android_update: ${e.message}")
      Result.failure(e)
    }
  }

  override suspend fun publishUpdateConfig(
    config: AppUpdateConfig,
    adminUid: String
  ): Result<AppUpdateConfig> = withContext(Dispatchers.IO) {
    val firestore = FirebaseConfig.firestore
      ?: return@withContext Result.failure(
        IllegalStateException("Cloud Firestore is not initialized. Unable to publish app update.")
      )

    val authUid = FirebaseConfig.auth?.currentUser?.uid
    if (authUid.isNullOrBlank() || authUid != adminUid) {
      return@withContext Result.failure(
        SecurityException("Active verified Administrator Firebase session is required to publish update settings.")
      )
    }

    val payload = buildFirestorePayload(config = config, adminUid = authUid)
    try {
      withTimeout(NETWORK_TIMEOUT_MS) {
        firestore
          .collection(COLLECTION_APP_CONFIG)
          .document(DOCUMENT_ANDROID_UPDATE)
          .set(payload)
          .await()
      }
      val persisted = config.copy(
        latestVersionName = config.latestVersionName.trim(),
        apkDownloadUrl = config.apkDownloadUrl.trim(),
        apkSha256 = AppUpdateValidator.normalizeSha256(config.apkSha256),
        updateTitle = config.updateTitle.trim(),
        releaseNotes = config.releaseNotes.trim(),
        updatedBy = authUid,
        updatedAtMillis = System.currentTimeMillis()
      )
      Result.success(persisted)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "Failed to publish /app_config/android_update: ${e.message}")
      Result.failure(e)
    }
  }

  private fun parseSnapshot(doc: DocumentSnapshot): AppUpdateConfig {
    val data = doc.data ?: emptyMap()
    val latestCode = (data["latestVersionCode"] as? Number)?.toInt() ?: 0
    val minCode = (data["minimumSupportedVersionCode"] as? Number)?.toInt() ?: 1
    val expectedSize = (data["expectedApkSizeBytes"] as? Number)?.toLong()?.takeIf { it >= 0L }
    val updatedAtMillis = when (val ts = data["updatedAt"]) {
      is Timestamp -> ts.toDate().time
      is Number -> ts.toLong()
      else -> null
    }
    return AppUpdateConfig(
      latestVersionCode = latestCode,
      latestVersionName = (data["latestVersionName"] as? String)?.trim().orEmpty(),
      minimumSupportedVersionCode = minCode,
      apkDownloadUrl = (data["apkDownloadUrl"] as? String)?.trim().orEmpty(),
      apkSha256 = AppUpdateValidator.normalizeSha256((data["apkSha256"] as? String).orEmpty()),
      forceUpdate = data["forceUpdate"] as? Boolean ?: false,
      updateTitle = (data["updateTitle"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        ?: "Nursing Library Update Available",
      releaseNotes = (data["releaseNotes"] as? String)?.trim().orEmpty(),
      isUpdateEnabled = data["isUpdateEnabled"] as? Boolean ?: false,
      expectedApkSizeBytes = expectedSize,
      updatedBy = (data["updatedBy"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
      updatedAtMillis = updatedAtMillis
    )
  }
}

/**
 * Repository coordinating validated reads and verified-admin writes to `/app_config/android_update`.
 */
class AppUpdateRepository(
  private val remoteDataSource: AppUpdateRemoteDataSource = FirestoreAppUpdateDataSource()
) {

  suspend fun fetchUpdateConfig(): Result<AppUpdateConfig?> {
    return remoteDataSource.fetchUpdateConfig()
  }

  suspend fun publishUpdateConfig(
    currentUser: UserAccount?,
    config: AppUpdateConfig
  ): Result<AppUpdateConfig> {
    if (currentUser == null || currentUser.role != UserRole.ADMIN || !currentUser.isActive) {
      return Result.failure(
        SecurityException("Only verified active administrators can publish app update metadata.")
      )
    }

    val normalized = config.copy(
      latestVersionName = config.latestVersionName.trim(),
      apkDownloadUrl = config.apkDownloadUrl.trim(),
      apkSha256 = AppUpdateValidator.normalizeSha256(config.apkSha256),
      updateTitle = config.updateTitle.trim(),
      releaseNotes = config.releaseNotes.trim()
    )

    val validation = AppUpdateValidator.validateConfig(normalized)
    if (!validation.isValid) {
      return Result.failure(
        IllegalArgumentException(validation.primaryError ?: "Invalid update configuration.")
      )
    }

    return remoteDataSource.publishUpdateConfig(normalized, currentUser.id)
  }
}
