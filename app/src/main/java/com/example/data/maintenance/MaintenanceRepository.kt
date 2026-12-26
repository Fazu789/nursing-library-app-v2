package com.example.data.maintenance

import android.util.Log
import com.example.data.AppPreferences
import com.example.data.FirebaseConfig
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Result of a direct server fetch on `/app_config/maintenance`.
 * Explicitly separates confirmed ON/OFF, missing config (default OFF), and network errors.
 */
sealed interface MaintenanceFetchResult {
  data class Confirmed(
    val config: MaintenanceConfig,
    val fromServer: Boolean = true
  ) : MaintenanceFetchResult

  /** Server confirmed the `/app_config/maintenance` document does not exist -> defaults to OFF. */
  object ConfigMissingDefaultOff : MaintenanceFetchResult

  /** Network/timeout/Firestore transport error -> NEVER treated as confirmed OFF. */
  data class NetworkError(val message: String, val cause: Throwable? = null) : MaintenanceFetchResult
}

/**
 * Local persistence abstraction for the last confirmed Maintenance Mode state.
 * Preserves offline enforcement when Maintenance Mode was confirmed ON without touching
 * downloaded PDFs, bookmarks, or user profile data.
 */
interface MaintenanceCacheStore {
  fun load(): MaintenanceConfig?
  fun save(config: MaintenanceConfig)
  fun clear()
}

object AppPreferencesMaintenanceCacheStore : MaintenanceCacheStore {
  override fun load(): MaintenanceConfig? = AppPreferences.loadCachedMaintenanceConfig()

  override fun save(config: MaintenanceConfig) {
    AppPreferences.saveCachedMaintenanceConfig(
      isEnabled = config.isEnabled,
      title = config.resolvedTitle,
      message = config.resolvedMessage,
      expectedCompletionTime = config.expectedCompletionTime.trim()
    )
  }

  override fun clear() {
    AppPreferences.clearCachedMaintenanceConfig()
  }
}

/**
 * Abstraction for real-time Cloud Firestore observation, direct server checks, and verified-admin writes
 * on `/app_config/maintenance`. Tests can inject a lightweight fake implementation.
 */
interface MaintenanceRemoteDataSource {
  suspend fun fetchFromServer(): MaintenanceFetchResult

  fun observeMaintenanceConfig(
    onUpdate: (MaintenanceFetchResult) -> Unit
  ): (() -> Unit)? = null

  suspend fun saveMaintenanceConfig(
    config: MaintenanceConfig,
    adminUid: String
  ): Result<MaintenanceConfig>
}

/**
 * Cloud Firestore data source for `/app_config/maintenance` on `nursing-library-79f9f`.
 * - Publicly readable (`get`) by admins, students, teachers, and guests so maintenance lock
 *   and unlock propagate in real time without APK updates.
 * - Writable strictly by verified active Administrators (`isAdmin()` in `firestore.rules`).
 */
class FirestoreMaintenanceDataSource : MaintenanceRemoteDataSource {

  companion object {
    private const val TAG = "MaintenanceFirestore"
    const val COLLECTION_APP_CONFIG = "app_config"
    const val DOCUMENT_MAINTENANCE = "maintenance"
    private const val NETWORK_TIMEOUT_MS = 8_000L

    fun buildFirestorePayload(config: MaintenanceConfig, adminUid: String): Map<String, Any> {
      return linkedMapOf(
        "isEnabled" to config.isEnabled,
        "title" to config.resolvedTitle,
        "message" to config.resolvedMessage,
        "expectedCompletionTime" to config.expectedCompletionTime.trim(),
        "updatedBy" to adminUid,
        "updatedAt" to FieldValue.serverTimestamp()
      )
    }

    internal fun parseSnapshot(doc: DocumentSnapshot): MaintenanceConfig {
      if (!doc.exists()) return MaintenanceConfig(isEnabled = false)
      val data = doc.data ?: return MaintenanceConfig(isEnabled = false)
      val updatedAtMillis = when (val ts = data["updatedAt"]) {
        is Timestamp -> ts.toDate().time
        is Number -> ts.toLong()
        else -> null
      }
      return MaintenanceConfig(
        isEnabled = data["isEnabled"] as? Boolean ?: false,
        title = (data["title"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
          ?: MaintenanceConfig.DEFAULT_TITLE,
        message = (data["message"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
          ?: MaintenanceConfig.DEFAULT_MESSAGE,
        expectedCompletionTime = (data["expectedCompletionTime"] as? String)?.trim().orEmpty(),
        updatedBy = (data["updatedBy"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
        updatedAtMillis = updatedAtMillis
      )
    }
  }

  override fun observeMaintenanceConfig(
    onUpdate: (MaintenanceFetchResult) -> Unit
  ): (() -> Unit)? {
    val firestore = FirebaseConfig.firestore ?: return null
    try {
      val registration = firestore
        .collection(COLLECTION_APP_CONFIG)
        .document(DOCUMENT_MAINTENANCE)
        .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
          try {
            when {
              error != null -> {
                Log.w(TAG, "Maintenance listener error on /app_config/maintenance: ${error.message}")
                onUpdate(
                  MaintenanceFetchResult.NetworkError(
                    message = error.message ?: "Unable to sync maintenance status from server.",
                    cause = error
                  )
                )
              }
              snapshot == null -> Unit
              !snapshot.exists() -> {
                if (snapshot.metadata.isFromCache) {
                  // Do not treat an offline cache miss as confirmed missing config on server
                  onUpdate(
                    MaintenanceFetchResult.NetworkError(
                      message = "Waiting for server confirmation of maintenance status."
                    )
                  )
                } else {
                  onUpdate(MaintenanceFetchResult.ConfigMissingDefaultOff)
                }
              }
              else -> {
                onUpdate(
                  MaintenanceFetchResult.Confirmed(
                    config = parseSnapshot(snapshot),
                    fromServer = !snapshot.metadata.isFromCache
                  )
                )
              }
            }
          } catch (cbErr: Exception) {
            Log.w(TAG, "Maintenance listener callback error: ${cbErr.message}")
            onUpdate(
              MaintenanceFetchResult.NetworkError(
                message = cbErr.message ?: "Unable to process maintenance status update.",
                cause = cbErr
              )
            )
          }
        }
      val remover: () -> Unit = {
        try {
          registration.remove()
        } catch (e: Exception) {
          Log.w(TAG, "Ignoring error removing maintenance listener: ${e.message}")
        }
      }
      return remover
    } catch (e: Exception) {
      Log.w(TAG, "Failed attaching /app_config/maintenance listener: ${e.message}")
      return null
    }
  }

  override suspend fun fetchFromServer(): MaintenanceFetchResult = withContext(Dispatchers.IO) {
    val firestore = FirebaseConfig.firestore
      ?: return@withContext MaintenanceFetchResult.NetworkError(
        message = "Cloud Firestore is currently unavailable. Check your internet connection."
      )

    try {
      val snapshot = withTimeout(NETWORK_TIMEOUT_MS) {
        firestore
          .collection(COLLECTION_APP_CONFIG)
          .document(DOCUMENT_MAINTENANCE)
          .get(Source.SERVER)
          .await()
      }
      if (!snapshot.exists()) {
        MaintenanceFetchResult.ConfigMissingDefaultOff
      } else {
        MaintenanceFetchResult.Confirmed(
          config = parseSnapshot(snapshot),
          fromServer = true
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: TimeoutCancellationException) {
      Log.w(TAG, "Timed out checking /app_config/maintenance from server.")
      MaintenanceFetchResult.NetworkError(
        message = "Connection timed out while checking maintenance status. Please try again.",
        cause = e
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed checking /app_config/maintenance from server: ${e.message}")
      MaintenanceFetchResult.NetworkError(
        message = e.message ?: "Unable to reach server. Please check your internet connection.",
        cause = e
      )
    }
  }

  override suspend fun saveMaintenanceConfig(
    config: MaintenanceConfig,
    adminUid: String
  ): Result<MaintenanceConfig> = withContext(Dispatchers.IO) {
    val firestore = FirebaseConfig.firestore
      ?: return@withContext Result.failure(
        IllegalStateException("Cloud Firestore is not initialized. Unable to save Maintenance Mode settings.")
      )

    val authUid = FirebaseConfig.auth?.currentUser?.uid
    if (authUid.isNullOrBlank() || authUid != adminUid) {
      return@withContext Result.failure(
        SecurityException("Active verified Administrator Firebase session is required to update Maintenance Mode.")
      )
    }

    val payload = buildFirestorePayload(config = config, adminUid = authUid)
    try {
      withTimeout(NETWORK_TIMEOUT_MS) {
        firestore
          .collection(COLLECTION_APP_CONFIG)
          .document(DOCUMENT_MAINTENANCE)
          .set(payload)
          .await()
      }
      val persisted = config.copy(
        title = config.resolvedTitle,
        message = config.resolvedMessage,
        expectedCompletionTime = config.expectedCompletionTime.trim(),
        updatedBy = authUid,
        updatedAtMillis = System.currentTimeMillis()
      )
      Result.success(persisted)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "Failed saving /app_config/maintenance: ${e.message}")
      Result.failure(e)
    }
  }
}

/**
 * Coordinates real-time Firestore Maintenance Mode syncing, strict offline lock preservation,
 * missing-config default-OFF semantics, network-error separation, and verified-admin writes.
 */
class MaintenanceRepository(
  private val remoteDataSource: MaintenanceRemoteDataSource = FirestoreMaintenanceDataSource(),
  private val cacheStore: MaintenanceCacheStore = AppPreferencesMaintenanceCacheStore
) {

  fun loadInitialState(): MaintenanceState {
    val cached = cacheStore.load()
    return if (cached != null) {
      MaintenanceState(
        config = cached,
        statusSource = MaintenanceStatusSource.LOCAL_CACHE,
        isChecking = false,
        lastErrorMessage = null,
        lastCheckedAtMillis = cached.updatedAtMillis,
        hasConfirmedServerState = false
      )
    } else {
      MaintenanceState(
        config = MaintenanceConfig(isEnabled = false),
        statusSource = MaintenanceStatusSource.LOCAL_CACHE,
        isChecking = false,
        lastErrorMessage = null,
        lastCheckedAtMillis = null,
        hasConfirmedServerState = false
      )
    }
  }

  /**
   * Resolves the next [MaintenanceState] safely:
   * - Confirmed server ON -> enables lock and saves to local cache.
   * - Confirmed server OFF or missing config on server -> lifts lock and updates local cache.
   * - Cached OFF snapshot while previously confirmed ON -> DOES NOT lift lock until server confirms OFF.
   * - Network error -> preserves existing lock state (if ON, stays ON; never mistaken for confirmed OFF).
   */
  fun applyFetchResult(
    current: MaintenanceState,
    result: MaintenanceFetchResult,
    nowMillis: Long = System.currentTimeMillis()
  ): MaintenanceState {
    return when (result) {
      is MaintenanceFetchResult.ConfigMissingDefaultOff -> {
        val defaultOff = MaintenanceConfig(isEnabled = false)
        cacheStore.save(defaultOff)
        MaintenanceState(
          config = defaultOff,
          statusSource = MaintenanceStatusSource.CONFIG_MISSING_DEFAULT_OFF,
          isChecking = false,
          lastErrorMessage = null,
          lastCheckedAtMillis = nowMillis,
          hasConfirmedServerState = true
        )
      }

      is MaintenanceFetchResult.Confirmed -> {
        val incoming = result.config
        if (!result.fromServer && !incoming.isEnabled && current.config.isEnabled) {
          // Security: never allow a stale local cache snapshot to turn OFF an active maintenance lock
          current.copy(
            statusSource = MaintenanceStatusSource.NETWORK_ERROR,
            isChecking = false,
            lastErrorMessage = "Reconnect to the internet and tap Retry to confirm maintenance has ended."
          )
        } else {
          if (result.fromServer || incoming.isEnabled) {
            cacheStore.save(incoming)
          }
          MaintenanceState(
            config = incoming,
            statusSource = if (result.fromServer) {
              MaintenanceStatusSource.SERVER_CONFIRMED
            } else {
              MaintenanceStatusSource.LOCAL_CACHE
            },
            isChecking = false,
            lastErrorMessage = null,
            lastCheckedAtMillis = nowMillis,
            hasConfirmedServerState = result.fromServer || current.hasConfirmedServerState
          )
        }
      }

      is MaintenanceFetchResult.NetworkError -> {
        // Security: distinguish network error from confirmed OFF and NEVER lift an active maintenance lock offline
        current.copy(
          statusSource = MaintenanceStatusSource.NETWORK_ERROR,
          isChecking = false,
          lastErrorMessage = result.message,
          lastCheckedAtMillis = nowMillis
        )
      }
    }
  }

  fun observeConfig(
    onResult: (MaintenanceFetchResult) -> Unit
  ): (() -> Unit)? {
    return remoteDataSource.observeMaintenanceConfig(onUpdate = onResult)
  }

  suspend fun fetchFromServer(): MaintenanceFetchResult {
    return remoteDataSource.fetchFromServer()
  }

  suspend fun saveConfig(
    currentUser: UserAccount?,
    config: MaintenanceConfig
  ): Result<MaintenanceConfig> {
    if (currentUser == null || currentUser.role != UserRole.ADMIN || !currentUser.isActive) {
      return Result.failure(
        SecurityException("Only verified active administrators can manage Maintenance Mode.")
      )
    }

    val normalized = config.copy(
      title = config.title.trim(),
      message = config.message.trim(),
      expectedCompletionTime = config.expectedCompletionTime.trim()
    )

    val validation = MaintenanceValidator.validate(normalized)
    if (!validation.isValid) {
      return Result.failure(
        IllegalArgumentException(validation.primaryError ?: "Invalid maintenance mode configuration.")
      )
    }

    return remoteDataSource.saveMaintenanceConfig(normalized, currentUser.id)
      .onSuccess { persisted ->
        cacheStore.save(persisted)
      }
  }
}
