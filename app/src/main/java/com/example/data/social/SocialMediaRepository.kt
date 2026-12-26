package com.example.data.social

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
 * Abstraction for dynamic Cloud Firestore reads, live observation, and admin writes
 * on `/app_config/social_media`. Tests can inject a lightweight fake implementation.
 */
interface SocialMediaRemoteDataSource {
  suspend fun fetchSocialMediaConfig(): Result<SocialMediaConfig>
  fun observeSocialMediaConfig(
    onUpdate: (SocialMediaConfig) -> Unit,
    onError: (Throwable) -> Unit
  ): (() -> Unit)? = null

  suspend fun saveSocialMediaConfig(
    config: SocialMediaConfig,
    adminUid: String
  ): Result<SocialMediaConfig>
}

/**
 * Cloud Firestore implementation for `/app_config/social_media` on `nursing-library-79f9f`.
 * - Publicly readable (`get`) for students, teachers, admins, and guests.
 * - Writable strictly by verified active administrators (`isAdmin()` in `firestore.rules`).
 * - Supports live snapshot listening so link updates propagate immediately without APK updates.
 */
class FirestoreSocialMediaDataSource : SocialMediaRemoteDataSource {

  companion object {
    private const val TAG = "SocialMediaFirestore"
    const val COLLECTION_APP_CONFIG = "app_config"
    const val DOCUMENT_SOCIAL_MEDIA = "social_media"
    private const val NETWORK_TIMEOUT_MS = 8_000L

    fun buildFirestorePayload(config: SocialMediaConfig, adminUid: String): Map<String, Any> {
      val cleanInstagram = config.instagramUrl.trim()
      val cleanWhatsapp = config.whatsappUrl.trim()
      return linkedMapOf(
        "instagramUrl" to cleanInstagram,
        "instagramEnabled" to (config.instagramEnabled && cleanInstagram.isNotEmpty()),
        "whatsappUrl" to cleanWhatsapp,
        "whatsappEnabled" to (config.whatsappEnabled && cleanWhatsapp.isNotEmpty()),
        "updatedBy" to adminUid,
        "updatedAt" to FieldValue.serverTimestamp()
      )
    }

    internal fun parseSnapshot(doc: DocumentSnapshot): SocialMediaConfig {
      if (!doc.exists()) return SocialMediaConfig()
      val data = doc.data ?: return SocialMediaConfig()
      val updatedAtMillis = when (val ts = data["updatedAt"]) {
        is Timestamp -> ts.toDate().time
        is Number -> ts.toLong()
        else -> null
      }
      return SocialMediaConfig(
        instagramUrl = (data["instagramUrl"] as? String)?.trim().orEmpty(),
        instagramEnabled = data["instagramEnabled"] as? Boolean ?: false,
        whatsappUrl = (data["whatsappUrl"] as? String)?.trim().orEmpty(),
        whatsappEnabled = data["whatsappEnabled"] as? Boolean ?: false,
        updatedBy = (data["updatedBy"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
        updatedAtMillis = updatedAtMillis
      )
    }
  }

  override fun observeSocialMediaConfig(
    onUpdate: (SocialMediaConfig) -> Unit,
    onError: (Throwable) -> Unit
  ): (() -> Unit)? {
    val firestore = FirebaseConfig.firestore ?: return null
    try {
      val registration = firestore
        .collection(COLLECTION_APP_CONFIG)
        .document(DOCUMENT_SOCIAL_MEDIA)
        .addSnapshotListener { snapshot, error ->
          try {
            if (error != null) {
              Log.w(TAG, "Snapshot listener failed on /app_config/social_media: ${error.message}")
              onError(error)
            } else {
              val parsed = if (snapshot != null && snapshot.exists()) {
                parseSnapshot(snapshot)
              } else {
                SocialMediaConfig()
              }
              onUpdate(parsed)
            }
          } catch (cbErr: Exception) {
            Log.w(TAG, "Social media listener callback error: ${cbErr.message}")
            onError(cbErr)
          }
        }
      val remover: () -> Unit = {
        try {
          registration.remove()
        } catch (_: Exception) {}
      }
      return remover
    } catch (e: Exception) {
      Log.w(TAG, "Failed attaching /app_config/social_media listener: ${e.message}")
      return null
    }
  }

  override suspend fun fetchSocialMediaConfig(): Result<SocialMediaConfig> = withContext(Dispatchers.IO) {
    val firestore = FirebaseConfig.firestore
      ?: return@withContext Result.success(SocialMediaConfig())

    try {
      val docRef = firestore
        .collection(COLLECTION_APP_CONFIG)
        .document(DOCUMENT_SOCIAL_MEDIA)

      val snapshot = try {
        withTimeout(NETWORK_TIMEOUT_MS) {
          docRef.get(Source.SERVER).await()
        }
      } catch (e: TimeoutCancellationException) {
        Log.w(TAG, "Server fetch timed out for /app_config/social_media; checking cache.")
        try {
          docRef.get(Source.CACHE).await()
        } catch (_: Exception) {
          return@withContext Result.failure(
            IllegalStateException("Unable to load social media links right now. Please check your connection.")
          )
        }
      } catch (e: CancellationException) {
        throw e
      } catch (serverErr: Exception) {
        Log.w(TAG, "Server fetch failed for /app_config/social_media (${serverErr.message}); checking cache.")
        try {
          docRef.get(Source.CACHE).await()
        } catch (_: Exception) {
          return@withContext Result.failure(serverErr)
        }
      }

      if (!snapshot.exists()) {
        return@withContext Result.success(SocialMediaConfig())
      }
      Result.success(parseSnapshot(snapshot))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed fetching /app_config/social_media: ${e.message}")
      Result.failure(e)
    }
  }

  override suspend fun saveSocialMediaConfig(
    config: SocialMediaConfig,
    adminUid: String
  ): Result<SocialMediaConfig> = withContext(Dispatchers.IO) {
    val firestore = FirebaseConfig.firestore
      ?: return@withContext Result.failure(
        IllegalStateException("Cloud Firestore is not initialized. Unable to save social media links.")
      )

    val authUid = FirebaseConfig.auth?.currentUser?.uid
    if (authUid.isNullOrBlank() || authUid != adminUid) {
      return@withContext Result.failure(
        SecurityException("Active verified Administrator Firebase session is required to update social media links.")
      )
    }

    val payload = buildFirestorePayload(config = config, adminUid = authUid)
    try {
      withTimeout(NETWORK_TIMEOUT_MS) {
        firestore
          .collection(COLLECTION_APP_CONFIG)
          .document(DOCUMENT_SOCIAL_MEDIA)
          .set(payload)
          .await()
      }
      val persisted = config.copy(
        instagramUrl = config.instagramUrl.trim(),
        instagramEnabled = config.instagramEnabled && config.instagramUrl.trim().isNotEmpty(),
        whatsappUrl = config.whatsappUrl.trim(),
        whatsappEnabled = config.whatsappEnabled && config.whatsappUrl.trim().isNotEmpty(),
        updatedBy = authUid,
        updatedAtMillis = System.currentTimeMillis()
      )
      Result.success(persisted)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "Failed saving /app_config/social_media: ${e.message}")
      Result.failure(e)
    }
  }
}

/**
 * Repository enforcing verified-active-admin authorization and strict official HTTPS URL validation
 * on all `/app_config/social_media` mutations, while allowing public dynamic reads.
 */
class SocialMediaRepository(
  private val remoteDataSource: SocialMediaRemoteDataSource = FirestoreSocialMediaDataSource()
) {
  fun observeConfig(
    onUpdate: (SocialMediaConfig) -> Unit,
    onError: (Throwable) -> Unit
  ): (() -> Unit)? {
    return remoteDataSource.observeSocialMediaConfig(onUpdate = onUpdate, onError = onError)
  }

  suspend fun fetchConfig(): Result<SocialMediaConfig> {
    return remoteDataSource.fetchSocialMediaConfig()
  }

  suspend fun saveConfig(
    currentUser: UserAccount?,
    config: SocialMediaConfig
  ): Result<SocialMediaConfig> {
    if (currentUser == null || currentUser.role != UserRole.ADMIN || !currentUser.isActive) {
      return Result.failure(
        SecurityException("Only verified active administrators can manage social media links.")
      )
    }

    val normalized = config.copy(
      instagramUrl = config.instagramUrl.trim(),
      whatsappUrl = config.whatsappUrl.trim()
    )

    val validation = SocialMediaUrlValidator.validateConfig(normalized)
    if (!validation.isValid) {
      return Result.failure(
        IllegalArgumentException(validation.primaryError ?: "Invalid social media configuration.")
      )
    }

    return remoteDataSource.saveSocialMediaConfig(normalized, currentUser.id)
  }
}
