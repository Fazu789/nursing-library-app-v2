package com.example.data.notifications

import android.util.Log
import com.example.BuildConfig
import com.example.data.CompetitiveBook
import com.example.data.FirebaseConfig
import com.example.data.awaitResult
import com.example.data.model.Book
import com.example.data.model.PreviousYearPaper
import com.example.data.model.PreviousYearPaperStatus
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates Push Notification campaigns, user notification inbox history,
 * per-user notification settings, FCM device token sync, and automatic publication alerts.
 *
 * Collections:
 * - `/notification_campaigns/{campaignId}`
 * - `/users/{uid}/notifications/{notificationId}`
 * - `/users/{uid}/fcm_tokens/{tokenId}`
 * - `/users/{uid}/notification_settings/preferences`
 */
class PushNotificationRepository(
  private val useCloudBackend: Boolean = true,
  private val dispatcher: PushNotificationDispatcher = HttpPushNotificationDispatcher(),
  private val currentUserProvider: () -> UserAccount?,
  private val allUsersProvider: () -> List<UserAccount> = { emptyList() },
  private val authUidProvider: () -> String? = { FirebaseConfig.auth?.currentUser?.uid },
  private val nowMillisProvider: () -> Long = { System.currentTimeMillis() },
  private val continuationScheduler: CampaignContinuationScheduler = if (useCloudBackend) {
    WorkManagerCampaignContinuationScheduler()
  } else {
    NoOpCampaignContinuationScheduler
  },
  private val idTokenProvider: (suspend (Boolean) -> String?)? = null,
  private val continuationDelayProvider: suspend (Long) -> Unit = { ms -> delay(ms) },
  private val maxContinuationBatches: Int = DEFAULT_MAX_CONTINUATION_BATCHES,
  private val maxHttp202Polls: Int = DEFAULT_MAX_HTTP_202_POLLS,
  private val maxMidContinuationNetworkRetries: Int = DEFAULT_MAX_MID_CONTINUATION_NETWORK_RETRIES,
  private val maxFirstAttemptTransientRetries: Int = DEFAULT_MAX_FIRST_ATTEMPT_TRANSIENT_RETRIES,
  private val campaignServerStateProvider: (suspend (String) -> NotificationCampaign?)? = null,
  private val useCloudBackendProvider: (() -> Boolean)? = null
) {
  private val isCloudModeActive: Boolean
    get() = useCloudBackendProvider?.invoke() ?: useCloudBackend
  data class CampaignFirestoreDiagnostic(
    val code: String,
    val logMessage: String,
    val userFacingMessage: String
  )

  private data class LocalDispatchDiagnostic(
    val campaignId: String,
    val status: NotificationCampaignStatus,
    val lastError: String,
    val observedServerAttemptCount: Int,
    val observedServerUpdatedAtMillis: Long,
    val recordedAtMillis: Long,
    val hasMoreRecipients: Boolean = false,
    val batchCount: Int = 0,
    val deliveryOutcome: String? = null
  )

  private data class PendingAutoNotificationRequest(
    val campaignId: String,
    val category: NotificationCategory,
    val contentId: String?,
    val contentTitle: String,
    val emitBlock: suspend () -> Result<NotificationCampaign?>
  )

  companion object {
    private const val TAG = "PushNotifRepo"
    const val COLLECTION_CAMPAIGNS = "notification_campaigns"
    const val SUBCOLLECTION_NOTIFICATIONS = "notifications"
    const val SUBCOLLECTION_FCM_TOKENS = "fcm_tokens"
    const val SUBCOLLECTION_SETTINGS = "notification_settings"
    const val DOC_SETTINGS_PREFERENCES = "preferences"
    const val PROCESSING_STALE_MS = 90_000L
    internal const val STRANDED_QUEUED_THRESHOLD_MS = 15_000L
    const val DEFAULT_MAX_CONTINUATION_BATCHES = 25
    const val DEFAULT_MAX_HTTP_202_POLLS = 4
    const val DEFAULT_MAX_MID_CONTINUATION_NETWORK_RETRIES = 1
    const val DEFAULT_MAX_FIRST_ATTEMPT_TRANSIENT_RETRIES = 2
    const val FIRST_ATTEMPT_RETRY_BASE_DELAY_MS = 1_000L
    const val FIRST_ATTEMPT_RETRY_MAX_DELAY_MS = 8_000L
    const val INTER_BATCH_DELAY_MS = 200L
    const val WORKMANAGER_BACKUP_DELAY_MS = 15_000L
    const val WORKMANAGER_HANDOFF_DELAY_MS = 5_000L
    const val CLEAR_ALL_BATCH_SIZE = 400
    const val USER_INBOX_LISTENER_LIMIT = 200L
    private val CAMPAIGN_ID_REGEX = Regex("^[a-zA-Z0-9_-]{3,128}$")
    private val PERMANENT_NON_RETRYABLE_HTTP_CODES = setOf(400, 401, 403, 404, 405, 409, 422)
    private val TRANSIENT_RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)

    internal fun classifyUserInboxMutationError(
      throwable: Throwable,
      operation: String = "delete"
    ): String {
      if (throwable is TimeoutCancellationException) {
        return "[TIMEOUT] Network request timed out while trying to $operation notifications. Your inbox was not modified; check your connection and try again."
      }
      val fse = throwable as? FirebaseFirestoreException
      if (fse != null) {
        return when (fse.code) {
          FirebaseFirestoreException.Code.PERMISSION_DENIED ->
            "[PERMISSION_DENIED] Unable to $operation notifications. Deploy the updated Firestore security rules for /users/{uid}/notifications (isHidden/hiddenAt) to ${FirebaseConfig.PROJECT_ID}."
          FirebaseFirestoreException.Code.UNAUTHENTICATED ->
            "[UNAUTHENTICATED] Your sign-in session expired. Please sign in again and retry."
          FirebaseFirestoreException.Code.UNAVAILABLE,
          FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
            "[${fse.code.name}] You appear to be offline or the network is slow. Check your internet connection and try again."
          FirebaseFirestoreException.Code.ABORTED,
          FirebaseFirestoreException.Code.FAILED_PRECONDITION ->
            "[${fse.code.name}] Your notification inbox changed concurrently. Please refresh and try again."
          FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED ->
            "[RESOURCE_EXHAUSTED] Cloud Firestore quota temporarily exceeded. Wait a moment and retry."
          else ->
            "[${fse.code.name}] Unable to $operation notifications right now. Please try again."
        }
      }
      return throwable.message?.takeIf { it.isNotBlank() }
        ?: "Unable to $operation notifications right now. Please try again."
    }

    internal fun isTransientFirstAttemptFailure(result: PushCampaignDispatchResult.Failed): Boolean {
      if (!result.retryable) return false
      val code = result.httpStatusCode ?: return true
      if (code in PERMANENT_NON_RETRYABLE_HTTP_CODES) return false
      return code in TRANSIENT_RETRYABLE_HTTP_CODES || code >= 500
    }

    /**
     * Classifies Firestore errors on `/notification_campaigns` into privacy-safe development
     * log diagnostics (zero user emails, UIDs, or tokens) and actionable Admin UI guidance.
     */
    internal fun classifyCampaignFirestoreError(
      code: FirebaseFirestoreException.Code?,
      collectionPath: String = "/$COLLECTION_CAMPAIGNS",
      hasAuthUser: Boolean,
      authMatchesProfile: Boolean,
      isActiveAdmin: Boolean,
      operation: String = "read"
    ): CampaignFirestoreDiagnostic {
      val codeName = code?.name ?: "UNKNOWN"
      val logMessage =
        "Firestore $operation failed on $collectionPath [code=$codeName, hasAuth=$hasAuthUser, authMatchesProfile=$authMatchesProfile, isActiveAdmin=$isActiveAdmin]"

      val userFacingMessage = when (code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED -> when {
          !hasAuthUser || !authMatchesProfile ->
            "[$codeName] Firebase Authentication session is missing or out of sync. Sign out and sign back in as an active Administrator, then retry."
          !isActiveAdmin ->
            "[$codeName] Access denied: Only verified active Administrators can access notification campaigns."
          else ->
            "[$codeName] Firestore rejected access to $collectionPath. Deploy the latest firestore.rules to Firebase project ${FirebaseConfig.PROJECT_ID} and verify your /users/{uid} profile has role='ADMIN' and isActive=true."
        }
        FirebaseFirestoreException.Code.UNAUTHENTICATED ->
          "[$codeName] Your Firebase Authentication session has expired. Sign in again as an active Administrator and retry."
        FirebaseFirestoreException.Code.FAILED_PRECONDITION ->
          "[$codeName] Firestore query precondition failed on $collectionPath (required index or project state unavailable). Check Firebase Console Firestore indexes/status and retry."
        FirebaseFirestoreException.Code.UNAVAILABLE,
        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
          "[$codeName] Unable to reach Cloud Firestore right now. Check your internet connection and tap Retry."
        FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED ->
          "[$codeName] Cloud Firestore quota temporarily exceeded. Wait a moment and tap Retry."
        else ->
          "[$codeName] Unable to $operation notification campaigns from Cloud Firestore ($collectionPath). Check Logcat ($TAG) and tap Retry."
      }

      return CampaignFirestoreDiagnostic(
        code = codeName,
        logMessage = logMessage,
        userFacingMessage = userFacingMessage
      )
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val cloudFirestore: FirebaseFirestore?
    get() = if (isCloudModeActive) FirebaseConfig.firestore else null

  // Per-user inbox state
  private val _userNotifications = MutableStateFlow<List<UserInboxNotification>>(emptyList())
  val userNotifications: StateFlow<List<UserInboxNotification>> = _userNotifications.asStateFlow()

  private val _isLoadingNotifications = MutableStateFlow(false)
  val isLoadingNotifications: StateFlow<Boolean> = _isLoadingNotifications.asStateFlow()

  private val _notificationsError = MutableStateFlow<String?>(null)
  val notificationsError: StateFlow<String?> = _notificationsError.asStateFlow()

  private val _deletingNotificationIds = MutableStateFlow<Set<String>>(emptySet())
  val deletingNotificationIds: StateFlow<Set<String>> = _deletingNotificationIds.asStateFlow()

  private val _isClearingAllNotifications = MutableStateFlow(false)
  val isClearingAllNotifications: StateFlow<Boolean> = _isClearingAllNotifications.asStateFlow()

  private val inboxMutationMutex = Mutex()

  /**
   * Internal abstraction for Cloud Firestore `/notification_campaigns` operations so
   * Robolectric tests can deterministically exercise timeouts, token refresh retries,
   * and idempotent recovery without modifying production Firebase rules or data.
   */
  internal interface FirestoreCampaignBackend {
    suspend fun getServerCampaign(campaignId: String): NotificationCampaign?
    suspend fun listServerCampaigns(limit: Long): List<NotificationCampaign>
    suspend fun setCampaign(campaignId: String, payload: Map<String, Any?>)
    suspend fun updateCampaignStatus(campaignId: String, updates: Map<String, Any>)
    suspend fun refreshAuthToken(): Boolean
  }

  internal var campaignReadTimeoutMs: Long = 10_000L
  internal var campaignWriteTimeoutMs: Long = 15_000L
  internal var dispatchIdTokenTimeoutMs: Long = 10_000L
  internal var campaignBackendOverride: FirestoreCampaignBackend? = null

  /**
   * Optional test-only hook receiving structured, PII-safe campaign diagnostic log events.
   */
  internal var campaignDiagnosticLoggerForTesting: ((level: String, event: String, message: String) -> Unit)? = null

  internal data class CampaignSnapshotEntry(
    val campaign: NotificationCampaign?,
    val hasPendingWrites: Boolean
  )

  internal data class CampaignSnapshotApplyResult(
    val confirmedCampaigns: List<NotificationCampaign>,
    val totalDocs: Int,
    val pendingWriteCount: Int,
    val isFromCache: Boolean
  )

  private val confirmedServerCampaignsById = linkedMapOf<String, NotificationCampaign>()

  internal fun sanitizeCampaignDiagnosticMessage(raw: String?): String {
    if (raw.isNullOrBlank()) return "none"
    return raw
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
      .ifBlank { "none" }
  }

  private fun logCampaignDiagnostic(
    level: String,
    event: String,
    fields: Map<String, Any?>,
    throwable: Throwable? = null
  ) {
    val serializedFields = fields.entries.joinToString(separator = " ") { (key, value) ->
      val safeValue = when (value) {
        null -> "null"
        is Boolean, is Number -> value.toString()
        else -> sanitizeCampaignDiagnosticMessage(value.toString())
      }
      "$key=$safeValue"
    }
    val formatted = "[PushNotifRepo] event=$event $serializedFields"
    when (level) {
      "E" -> if (throwable != null) Log.e(TAG, formatted, throwable) else Log.e(TAG, formatted)
      "W" -> if (throwable != null) Log.w(TAG, formatted, throwable) else Log.w(TAG, formatted)
      else -> Log.i(TAG, formatted)
    }
    campaignDiagnosticLoggerForTesting?.invoke(level, event, formatted)
  }

  private fun isAuthOrPermissionError(fse: FirebaseFirestoreException): Boolean {
    return fse.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
      fse.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
  }

  private fun resolveCampaignBackend(): FirestoreCampaignBackend? {
    campaignBackendOverride?.let { return it }
    val fs = cloudFirestore ?: return null
    return object : FirestoreCampaignBackend {
      override suspend fun getServerCampaign(campaignId: String): NotificationCampaign? {
        val snap = fs.collection(COLLECTION_CAMPAIGNS).document(campaignId)
          .get(Source.SERVER)
          .awaitResult()
        return if (snap.exists()) parseCampaign(snap) else null
      }

      override suspend fun listServerCampaigns(limit: Long): List<NotificationCampaign> {
        val snap = fs.collection(COLLECTION_CAMPAIGNS)
          .orderBy("createdAt", Query.Direction.DESCENDING)
          .limit(limit)
          .get(Source.SERVER)
          .awaitResult()
        return snap.documents.mapNotNull { parseCampaign(it) }
      }

      override suspend fun setCampaign(campaignId: String, payload: Map<String, Any?>) {
        fs.collection(COLLECTION_CAMPAIGNS).document(campaignId)
          .set(payload)
          .awaitResult()
      }

      override suspend fun updateCampaignStatus(campaignId: String, updates: Map<String, Any>) {
        fs.collection(COLLECTION_CAMPAIGNS).document(campaignId)
          .update(updates)
          .awaitResult()
      }

      override suspend fun refreshAuthToken(): Boolean {
        return try {
          !fetchDispatchIdToken("token_refresh", forceRefresh = true).isNullOrBlank()
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          Log.w(TAG, "Auth token refresh attempt failed during campaign operation: ${e.message}")
          false
        }
      }
    }
  }

  /**
   * Optional test-only hook invoked before committing local-mode inbox mutations so Robolectric
   * tests can deterministically verify offline, PERMISSION_DENIED, timeout, and partial-batch failure handling.
   */
  internal var localInboxMutationInterceptorForTesting: ((operation: String, batchIndex: Int, notificationIds: List<String>) -> Throwable?)? = null

  // Per-user notification preferences
  private val _notificationSettings = MutableStateFlow(UserNotificationSettings())
  val notificationSettings: StateFlow<UserNotificationSettings> = _notificationSettings.asStateFlow()

  private val _isLoadingSettings = MutableStateFlow(false)
  val isLoadingSettings: StateFlow<Boolean> = _isLoadingSettings.asStateFlow()

  private val _settingsError = MutableStateFlow<String?>(null)
  val settingsError: StateFlow<String?> = _settingsError.asStateFlow()

  // Admin campaign history
  private val _campaigns = MutableStateFlow<List<NotificationCampaign>>(emptyList())
  val campaigns: StateFlow<List<NotificationCampaign>> = _campaigns.asStateFlow()

  private val _isLoadingCampaigns = MutableStateFlow(false)
  val isLoadingCampaigns: StateFlow<Boolean> = _isLoadingCampaigns.asStateFlow()

  private val _campaignsError = MutableStateFlow<String?>(null)
  val campaignsError: StateFlow<String?> = _campaignsError.asStateFlow()

  // Per-campaign concurrency control and local diagnostic overlay (prevents snapshot overwrites)
  private val campaignMutexLock = Any()
  private val campaignMutexes = mutableMapOf<String, Mutex>()
  private val inFlightCampaignIds = ConcurrentHashMap.newKeySet<String>()
  private val localDispatchDiagnostics = ConcurrentHashMap<String, LocalDispatchDiagnostic>()
  private val pendingAutoNotificationRequests = ConcurrentHashMap<String, PendingAutoNotificationRequest>()
  // Explicit opt-in registry for newly created automatic campaigns enrolled in Phase 4A durable
  // dispatch & stale PROCESSING recovery. Historical Firestore campaigns are NEVER added here.
  private val durableAutoEnrolledCampaignIds = ConcurrentHashMap.newKeySet<String>()
  private val autoRecoveryAttemptedCampaignIds = ConcurrentHashMap.newKeySet<String>()
  private val recoveryRunLock = Mutex()
  private val enrolledAutoRecoveryLock = Mutex()
  @Volatile
  private var hasTriggeredInitialQueuedRecovery: Boolean = false

  // Latest automatic publication notification outcome for Admin feedback banners
  private val _lastAutoNotificationEvent = MutableStateFlow<AutoNotificationDispatchEvent?>(null)
  val lastAutoNotificationEvent: StateFlow<AutoNotificationDispatchEvent?> = _lastAutoNotificationEvent.asStateFlow()

  // Unresolved automatic notification errors surfaced persistently inside Admin Notifications
  private val _autoNotificationFailures = MutableStateFlow<List<AutoNotificationFailure>>(emptyList())
  val autoNotificationFailures: StateFlow<List<AutoNotificationFailure>> = _autoNotificationFailures.asStateFlow()

  private val _isRecoveringStrandedCampaigns = MutableStateFlow(false)
  val isRecoveringStrandedCampaigns: StateFlow<Boolean> = _isRecoveringStrandedCampaigns.asStateFlow()

  internal fun enrollDurableAutoCampaign(campaignId: String) {
    val cleanId = campaignId.trim()
    if (cleanId.isNotEmpty()) {
      durableAutoEnrolledCampaignIds.add(cleanId)
      autoRecoveryAttemptedCampaignIds.remove(cleanId)
    }
  }

  internal fun isDurableAutoEnrolled(campaignId: String): Boolean =
    durableAutoEnrolledCampaignIds.contains(campaignId.trim())

  private fun unenrollDurableAutoCampaign(campaignId: String) {
    val cleanId = campaignId.trim()
    if (cleanId.isNotEmpty()) {
      durableAutoEnrolledCampaignIds.remove(cleanId)
      autoRecoveryAttemptedCampaignIds.remove(cleanId)
    }
  }

  private suspend fun <T> withCampaignMutex(campaignId: String, block: suspend () -> T): T {
    val mutex = synchronized(campaignMutexLock) {
      campaignMutexes.getOrPut(campaignId) { Mutex() }
    }
    return mutex.withLock {
      inFlightCampaignIds.add(campaignId)
      try {
        block()
      } finally {
        inFlightCampaignIds.remove(campaignId)
      }
    }
  }

  private fun mergeWithLocalDiagnostics(remote: NotificationCampaign): NotificationCampaign {
    if (remote.status == NotificationCampaignStatus.ACCEPTED_BY_FCM ||
      remote.status == NotificationCampaignStatus.DELETING
    ) {
      localDispatchDiagnostics.remove(remote.id)
      clearAutoNotificationFailure(remote.id)
      unenrollDurableAutoCampaign(remote.id)
      continuationScheduler.cancelContinuation(remote.id)
      if (remote.status == NotificationCampaignStatus.DELETING) {
        pendingAutoNotificationRequests.remove(remote.id)
      }
      return remote
    }
    val diag = localDispatchDiagnostics[remote.id] ?: return remote
    return when {
      remote.status == NotificationCampaignStatus.PROCESSING -> {
        // Never downgrade server PROCESSING to FAILED (active <90s must remain non-retryable).
        remote.copy(
          lastError = remote.lastError?.takeIf { it.isNotBlank() } ?: diag.lastError,
          hasMoreRecipients = remote.hasMoreRecipients || diag.hasMoreRecipients,
          batchCount = maxOf(remote.batchCount, diag.batchCount),
          deliveryOutcome = remote.deliveryOutcome ?: diag.deliveryOutcome
        )
      }
      remote.status == NotificationCampaignStatus.QUEUED &&
        remote.attemptCount <= diag.observedServerAttemptCount -> {
        remote.copy(
          status = diag.status,
          attemptCount = maxOf(remote.attemptCount, diag.observedServerAttemptCount + 1),
          lastError = diag.lastError,
          updatedAtMillis = maxOf(remote.updatedAtMillis, diag.recordedAtMillis),
          hasMoreRecipients = remote.hasMoreRecipients || diag.hasMoreRecipients,
          batchCount = maxOf(remote.batchCount, diag.batchCount),
          deliveryOutcome = diag.deliveryOutcome ?: remote.deliveryOutcome
        )
      }
      else -> {
        localDispatchDiagnostics.remove(remote.id)
        remote
      }
    }
  }

  internal fun applyRemoteCampaignSnapshots(parsed: List<NotificationCampaign>): List<NotificationCampaign> {
    val merged = parsed
      .map { mergeWithLocalDiagnostics(it) }
      .sortedByDescending { it.createdAtMillis }
    _campaigns.value = merged
    syncFailuresFromCampaigns(merged)
    return merged
  }

  /**
   * Filters uncommitted pending local writes out of campaign listener updates and prevents
   * partial or empty cache snapshots from deleting already server-confirmed campaign history.
   */
  internal fun applyCampaignListenerSnapshot(
    entries: List<CampaignSnapshotEntry>,
    isFromCache: Boolean
  ): CampaignSnapshotApplyResult {
    var pendingWriteCount = 0
    val confirmedFromSnapshot = mutableListOf<NotificationCampaign>()
    entries.forEach { entry ->
      if (entry.hasPendingWrites) {
        pendingWriteCount++
      } else {
        entry.campaign?.let { confirmedFromSnapshot.add(it) }
      }
    }

    val effectiveConfirmed = synchronized(confirmedServerCampaignsById) {
      if (isFromCache) {
        confirmedFromSnapshot.forEach { campaign ->
          val existing = confirmedServerCampaignsById[campaign.id]
          if (existing == null || campaign.updatedAtMillis >= existing.updatedAtMillis) {
            confirmedServerCampaignsById[campaign.id] = campaign
          }
        }
      } else {
        confirmedServerCampaignsById.clear()
        confirmedFromSnapshot.forEach { campaign ->
          confirmedServerCampaignsById[campaign.id] = campaign
        }
      }
      confirmedServerCampaignsById.values.toList()
    }

    applyRemoteCampaignSnapshots(effectiveConfirmed)
    logCampaignDiagnostic(
      level = if (pendingWriteCount > 0 || isFromCache) "W" else "I",
      event = "campaign_listener_snapshot",
      fields = linkedMapOf(
        "projectId" to FirebaseConfig.PROJECT_ID,
        "collection" to "/$COLLECTION_CAMPAIGNS",
        "totalDocs" to entries.size,
        "confirmedCount" to confirmedFromSnapshot.size,
        "pendingWriteCount" to pendingWriteCount,
        "retainedCount" to effectiveConfirmed.size,
        "isFromCache" to isFromCache
      )
    )
    return CampaignSnapshotApplyResult(
      confirmedCampaigns = effectiveConfirmed,
      totalDocs = entries.size,
      pendingWriteCount = pendingWriteCount,
      isFromCache = isFromCache
    )
  }

  private fun upsertCampaignInState(campaign: NotificationCampaign) {
    if (!isCloudModeActive) {
      localCampaignsById[campaign.id] = campaign
    }
    _campaigns.update { list ->
      val updated = listOf(campaign) + list.filterNot { it.id == campaign.id }
      updated.sortedByDescending { it.createdAtMillis }
    }
  }

  private fun syncFailuresFromCampaigns(campaigns: List<NotificationCampaign>) {
    val campaignsById = campaigns.associateBy { it.id }
    _autoNotificationFailures.update { current ->
      val filtered = current.filter { failure ->
        val matched = campaignsById[failure.campaignId]
        matched == null || matched.status != NotificationCampaignStatus.ACCEPTED_BY_FCM
      }.map { failure ->
        val matched = campaignsById[failure.campaignId]
        if (matched != null) {
          failure.copy(
            status = matched.status,
            errorMessage = matched.lastError?.takeIf { it.isNotBlank() } ?: failure.errorMessage,
            hasPendingPayloadRetry = false
          )
        } else {
          failure
        }
      }
      filtered
    }
  }

  fun clearLastAutoNotificationEvent() {
    _lastAutoNotificationEvent.value = null
  }

  fun dismissAutoNotificationFailure(campaignId: String) {
    _autoNotificationFailures.update { list -> list.filterNot { it.campaignId == campaignId } }
  }

  private fun clearAutoNotificationFailure(campaignId: String) {
    pendingAutoNotificationRequests.remove(campaignId)
    _autoNotificationFailures.update { list -> list.filterNot { it.campaignId == campaignId } }
  }

  internal fun recordAutoNotificationFailure(
    campaignId: String,
    category: NotificationCategory,
    contentId: String?,
    contentTitle: String,
    status: NotificationCampaignStatus? = null,
    errorMessage: String,
    hasPendingPayloadRetry: Boolean = false
  ) {
    val cleanId = campaignId.trim()
    val cleanMsg = errorMessage.trim().ifBlank { "Automatic push notification dispatch failed." }
    val failure = AutoNotificationFailure(
      campaignId = cleanId,
      category = category,
      contentId = contentId,
      contentTitle = contentTitle,
      status = status,
      errorMessage = cleanMsg,
      occurredAtMillis = nowMillisProvider(),
      hasPendingPayloadRetry = hasPendingPayloadRetry
    )
    _autoNotificationFailures.update { current ->
      listOf(failure) + current.filterNot { it.campaignId == cleanId }
    }
  }

  internal suspend fun dispatchAutoNotificationWithOutcome(
    campaignId: String,
    category: NotificationCategory,
    contentId: String?,
    contentTitle: String,
    emitBlock: suspend () -> Result<NotificationCampaign?>
  ): Result<NotificationCampaign?> {
    enrollDurableAutoCampaign(campaignId)
    pendingAutoNotificationRequests[campaignId] = PendingAutoNotificationRequest(
      campaignId = campaignId,
      category = category,
      contentId = contentId,
      contentTitle = contentTitle,
      emitBlock = emitBlock
    )

    val outcome = try {
      emitBlock()
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      Log.e(
        TAG,
        "Unexpected exception during automatic ${category.label} notification for \"$contentTitle\": ${t.message}",
        t
      )
      Result.failure(t)
    }

    recordAutoNotificationOutcome(
      category = category,
      contentTitle = contentTitle,
      result = outcome
    )

    outcome.fold(
      onSuccess = { campaign ->
        when (campaign?.status) {
          NotificationCampaignStatus.ACCEPTED_BY_FCM -> {
            clearAutoNotificationFailure(campaign.id)
          }
          NotificationCampaignStatus.FAILED,
          NotificationCampaignStatus.PARTIAL_FAILURE,
          NotificationCampaignStatus.BACKEND_NOT_CONFIGURED -> {
            pendingAutoNotificationRequests.remove(campaign.id)
            recordAutoNotificationFailure(
              campaignId = campaign.id,
              category = category,
              contentId = contentId,
              contentTitle = contentTitle,
              status = campaign.status,
              errorMessage = campaign.lastError?.takeIf { it.isNotBlank() }
                ?: "Campaign ended in ${campaign.status.label} state.",
              hasPendingPayloadRetry = false
            )
          }
          NotificationCampaignStatus.PROCESSING -> {
            pendingAutoNotificationRequests.remove(campaign.id)
            if (!campaign.lastError.isNullOrBlank()) {
              recordAutoNotificationFailure(
                campaignId = campaign.id,
                category = category,
                contentId = contentId,
                contentTitle = contentTitle,
                status = campaign.status,
                errorMessage = campaign.lastError,
                hasPendingPayloadRetry = false
              )
            }
          }
          NotificationCampaignStatus.QUEUED -> {
            pendingAutoNotificationRequests.remove(campaign.id)
            if (campaign.hasMoreRecipients && !campaign.lastError.isNullOrBlank()) {
              recordAutoNotificationFailure(
                campaignId = campaign.id,
                category = category,
                contentId = contentId,
                contentTitle = contentTitle,
                status = campaign.status,
                errorMessage = campaign.lastError,
                hasPendingPayloadRetry = false
              )
            }
          }
          NotificationCampaignStatus.DELETING -> {
            cancelPendingCampaignAutomation(campaign.id)
          }
          null -> {
            val cachedStatus = _campaigns.value.firstOrNull { it.id == campaignId }?.status
            if (cachedStatus == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
              clearAutoNotificationFailure(campaignId)
            }
          }
        }
      },
      onFailure = { err ->
        val errMsg = err.message?.takeIf { it.isNotBlank() } ?: "Unknown push notification error."
        recordAutoNotificationFailure(
          campaignId = campaignId,
          category = category,
          contentId = contentId,
          contentTitle = contentTitle,
          status = null,
          errorMessage = errMsg,
          hasPendingPayloadRetry = true
        )
      }
    )

    return outcome
  }

  fun recordAutoNotificationOutcome(
    category: NotificationCategory,
    contentTitle: String,
    result: Result<NotificationCampaign?>
  ) {
    result.fold(
      onSuccess = { campaign ->
        if (campaign == null) return
        val event = when (campaign.status) {
          NotificationCampaignStatus.ACCEPTED_BY_FCM -> {
            Log.i(
              TAG,
              "Automatic ${category.key} campaign ${campaign.id} accepted by FCM " +
                "(eligible=${campaign.targetUserCount}, fcmAccepted=${campaign.fcmAcceptedCount}, fcmFailed=${campaign.fcmFailedCount})"
            )
            AutoNotificationDispatchEvent(
              id = nowMillisProvider(),
              campaignId = campaign.id,
              category = category,
              contentTitle = contentTitle,
              status = campaign.status,
              message = "Push alert for \"$contentTitle\" accepted by FCM " +
                "(${campaign.fcmAcceptedCount} token(s) across ${campaign.targetUserCount} eligible recipient(s)).",
              isError = false
            )
          }
          NotificationCampaignStatus.PARTIAL_FAILURE -> {
            val detail = campaign.lastError?.takeIf { it.isNotBlank() } ?: "Check Notifications tab to retry."
            Log.w(TAG, "Automatic ${category.key} campaign ${campaign.id} partial failure: $detail")
            AutoNotificationDispatchEvent(
              id = nowMillisProvider(),
              campaignId = campaign.id,
              category = category,
              contentTitle = contentTitle,
              status = campaign.status,
              message = "Published \"$contentTitle\", but push alert had partial failure " +
                "(${campaign.fcmAcceptedCount} accepted, ${campaign.fcmFailedCount} failed): $detail",
              isError = true
            )
          }
          NotificationCampaignStatus.FAILED -> {
            val detail = campaign.lastError?.takeIf { it.isNotBlank() } ?: "Check Notifications tab to retry."
            Log.e(TAG, "Automatic ${category.key} campaign ${campaign.id} dispatch failed: $detail")
            AutoNotificationDispatchEvent(
              id = nowMillisProvider(),
              campaignId = campaign.id,
              category = category,
              contentTitle = contentTitle,
              status = campaign.status,
              message = "Published \"$contentTitle\", but automatic push notification failed: $detail",
              isError = true
            )
          }
          NotificationCampaignStatus.BACKEND_NOT_CONFIGURED -> {
            val detail = campaign.lastError?.takeIf { it.isNotBlank() } ?: "Push Worker endpoint not configured."
            Log.w(TAG, "Automatic ${category.key} campaign ${campaign.id} awaiting backend dispatch: $detail")
            AutoNotificationDispatchEvent(
              id = nowMillisProvider(),
              campaignId = campaign.id,
              category = category,
              contentTitle = contentTitle,
              status = campaign.status,
              message = "Published \"$contentTitle\", but push Worker is not configured: $detail",
              isError = true
            )
          }
          NotificationCampaignStatus.PROCESSING -> {
            val detail = campaign.lastError?.takeIf { it.isNotBlank() }
            if (detail != null) {
              Log.w(TAG, "Automatic ${category.key} campaign ${campaign.id} still PROCESSING after client error: $detail")
              AutoNotificationDispatchEvent(
                id = nowMillisProvider(),
                campaignId = campaign.id,
                category = category,
                contentTitle = contentTitle,
                status = campaign.status,
                message = "Published \"$contentTitle\". Push alert is still Processing on server ($detail).",
                isError = true
              )
            } else {
              Log.i(TAG, "Automatic ${category.key} campaign ${campaign.id} is ${campaign.status.key}.")
              AutoNotificationDispatchEvent(
                id = nowMillisProvider(),
                campaignId = campaign.id,
                category = category,
                contentTitle = contentTitle,
                status = campaign.status,
                message = "Push alert for \"$contentTitle\" is ${campaign.status.label}.",
                isError = false
              )
            }
          }
          NotificationCampaignStatus.QUEUED -> {
            val detail = campaign.lastError?.takeIf { it.isNotBlank() }
            if (campaign.hasMoreRecipients && detail != null) {
              Log.w(TAG, "Automatic ${category.key} campaign ${campaign.id} queued for continuation: $detail")
              AutoNotificationDispatchEvent(
                id = nowMillisProvider(),
                campaignId = campaign.id,
                category = category,
                contentTitle = contentTitle,
                status = campaign.status,
                message = "Push alert for \"$contentTitle\" paused after batch ${campaign.batchCount}: $detail",
                isError = false
              )
            } else {
              Log.i(TAG, "Automatic ${category.key} campaign ${campaign.id} is ${campaign.status.key}.")
              AutoNotificationDispatchEvent(
                id = nowMillisProvider(),
                campaignId = campaign.id,
                category = category,
                contentTitle = contentTitle,
                status = campaign.status,
                message = "Push alert for \"$contentTitle\" is ${campaign.status.label}.",
                isError = false
              )
            }
          }
          NotificationCampaignStatus.DELETING -> {
            Log.i(TAG, "Automatic ${category.key} campaign ${campaign.id} is being deleted.")
            AutoNotificationDispatchEvent(
              id = nowMillisProvider(),
              campaignId = campaign.id,
              category = category,
              contentTitle = contentTitle,
              status = campaign.status,
              message = "Push alert for \"$contentTitle\" is being deleted.",
              isError = false
            )
          }
        }
        _lastAutoNotificationEvent.value = event
      },
      onFailure = { err ->
        val errMsg = err.message?.takeIf { it.isNotBlank() } ?: "Unknown push notification error."
        Log.e(TAG, "Automatic ${category.key} notification failed for \"$contentTitle\": $errMsg", err)
        _lastAutoNotificationEvent.value = AutoNotificationDispatchEvent(
          id = nowMillisProvider(),
          campaignId = "",
          category = category,
          contentTitle = contentTitle,
          status = null,
          message = "Published \"$contentTitle\", but automatic push notification failed: $errMsg",
          isError = true
        )
      }
    )
  }

  // Local in-memory stores for deterministic Robolectric unit testing
  private val localInboxByUid = mutableMapOf<String, MutableMap<String, UserInboxNotification>>()
  private val localSettingsByUid = mutableMapOf<String, UserNotificationSettings>()
  private val localCampaignsById = linkedMapOf<String, NotificationCampaign>()

  // Active Firestore listeners
  private var inboxListener: ListenerRegistration? = null
  private var settingsListener: ListenerRegistration? = null
  private var campaignsListener: ListenerRegistration? = null
  private var activeListenerUid: String? = null
  private var activeListenerIsAdmin: Boolean = false

  /**
   * Synchronizes listeners and FCM token registration with the currently signed-in user.
   * Clears all private state immediately if signed out, guest, or deactivated.
   * Avoids tearing down and re-attaching active listeners on unrelated profile syncs.
   */
  fun onActiveUserChanged(user: UserAccount?) {
    if (user == null || !user.isActive) {
      detachAllListenersAndClear()
      return
    }

    val isNewUser = activeListenerUid != user.id
    val isActiveAdmin = user.role == UserRole.ADMIN && user.isActive

    if (activeListenerUid != null && isNewUser) {
      val prevUid = activeListenerUid
      detachAllListenersAndClear()
      if (isCloudModeActive && prevUid != null) {
        scope.launch {
          FcmTokenManager.unbindDeviceTokenForUser(prevUid)
        }
      }
    }

    activeListenerUid = user.id

    if (isCloudModeActive) {
      if (isNewUser || inboxListener == null) {
        attachUserInboxListener(user.id)
      }
      if (isNewUser || settingsListener == null) {
        attachUserSettingsListener(user.id)
      }
      if (isActiveAdmin) {
        if (isNewUser || !activeListenerIsAdmin || campaignsListener == null) {
          attachCampaignsListener()
        }
      } else {
        detachCampaignsListener()
        _campaigns.value = emptyList()
        _campaignsError.value = null
      }
      activeListenerIsAdmin = isActiveAdmin

      // Register / refresh this device's FCM token when a new user signs in
      if (isNewUser) {
        scope.launch {
          FcmTokenManager.syncCurrentDeviceTokenForUser(user.id)
        }
      }
    } else {
      activeListenerIsAdmin = isActiveAdmin
      if (isActiveAdmin) {
        _campaigns.value = localCampaignsById.values.sortedByDescending { it.createdAtMillis }
        _campaignsError.value = null
      } else {
        _campaigns.value = emptyList()
        _campaignsError.value = null
      }
      syncLocalUserView(user.id)
    }
  }

  /**
   * Called BEFORE FirebaseAuth.signOut() during logout so the device token can be
   * cleanly removed from `/users/{uid}/fcm_tokens/{tokenId}` while still authenticated.
   */
  suspend fun prepareForLogout(previousUid: String?, detachListeners: Boolean = true) {
    if (isCloudModeActive && !previousUid.isNullOrBlank()) {
      FcmTokenManager.unbindDeviceTokenForUser(previousUid)
    }
    if (detachListeners) {
      detachAllListenersAndClear()
    }
  }

  fun detachAllListenersAndClear() {
    inboxListener?.remove()
    inboxListener = null
    settingsListener?.remove()
    settingsListener = null
    detachCampaignsListener()
    activeListenerUid = null
    activeListenerIsAdmin = false
    localDispatchDiagnostics.clear()
    synchronized(confirmedServerCampaignsById) {
      confirmedServerCampaignsById.clear()
    }
    pendingAutoNotificationRequests.clear()
    durableAutoEnrolledCampaignIds.clear()
    autoRecoveryAttemptedCampaignIds.clear()
    hasTriggeredInitialQueuedRecovery = false
    _userNotifications.value = emptyList()
    _notificationSettings.value = UserNotificationSettings()
    _campaigns.value = emptyList()
    _autoNotificationFailures.value = emptyList()
    _lastAutoNotificationEvent.value = null
    _isRecoveringStrandedCampaigns.value = false
    _notificationsError.value = null
    _settingsError.value = null
    _campaignsError.value = null
    _isLoadingNotifications.value = false
    _isLoadingSettings.value = false
    _isLoadingCampaigns.value = false
    _deletingNotificationIds.value = emptySet()
    _isClearingAllNotifications.value = false
  }

  private fun detachCampaignsListener() {
    campaignsListener?.remove()
    campaignsListener = null
    hasTriggeredInitialQueuedRecovery = false
  }

  private fun syncLocalUserView(uid: String) {
    val inbox = localInboxByUid[uid]
      ?.values
      ?.filter { !it.isHidden }
      ?.sortedByDescending { it.createdAtMillis }
      ?: emptyList()
    _userNotifications.value = inbox
    _notificationSettings.value = localSettingsByUid[uid] ?: UserNotificationSettings()
  }

  private fun attachUserInboxListener(uid: String) {
    inboxListener?.remove()
    inboxListener = null
    val fs = cloudFirestore ?: return
    val authUid = authUidProvider()
    if (authUid.isNullOrBlank() || authUid != uid) {
      Log.w(TAG, "Deferred /users/{uid}/$SUBCOLLECTION_NOTIFICATIONS listener: FirebaseAuth session missing or mismatched (hasAuth=${!authUid.isNullOrBlank()}).")
      return
    }
    _isLoadingNotifications.value = true
    _notificationsError.value = null

    inboxListener = fs.collection("users")
      .document(uid)
      .collection(SUBCOLLECTION_NOTIFICATIONS)
      .orderBy("createdAt", Query.Direction.DESCENDING)
      .limit(USER_INBOX_LISTENER_LIMIT)
      .addSnapshotListener { snapshot, error ->
        _isLoadingNotifications.value = false
        if (error != null) {
          val code = (error as? FirebaseFirestoreException)?.code?.name ?: "UNKNOWN"
          Log.w(TAG, "User notifications listener failed on /users/{uid}/$SUBCOLLECTION_NOTIFICATIONS [code=$code]: ${error.message}")
          _notificationsError.value = if (code == FirebaseFirestoreException.Code.PERMISSION_DENIED.name) {
            "[$code] Unable to sync notifications. Ensure Firestore notification rules are deployed for ${FirebaseConfig.PROJECT_ID}."
          } else {
            "[$code] Unable to sync notifications right now. Check your connection and retry."
          }
          return@addSnapshotListener
        }
        _notificationsError.value = null
        val isFromCache = snapshot?.metadata?.isFromCache ?: false
        val parsed = snapshot?.documents
          ?.mapNotNull { parseUserInboxNotification(it, isFromCache = isFromCache) }
          ?.filter { !it.isHidden }
          ?: emptyList()
        _userNotifications.value = parsed.sortedByDescending { it.createdAtMillis }
      }
  }

  private fun attachUserSettingsListener(uid: String) {
    settingsListener?.remove()
    settingsListener = null
    val fs = cloudFirestore ?: return
    val authUid = authUidProvider()
    if (authUid.isNullOrBlank() || authUid != uid) {
      Log.w(TAG, "Deferred /users/{uid}/$SUBCOLLECTION_SETTINGS/$DOC_SETTINGS_PREFERENCES listener: FirebaseAuth session missing or mismatched (hasAuth=${!authUid.isNullOrBlank()}).")
      return
    }
    _isLoadingSettings.value = true
    _settingsError.value = null

    settingsListener = fs.collection("users")
      .document(uid)
      .collection(SUBCOLLECTION_SETTINGS)
      .document(DOC_SETTINGS_PREFERENCES)
      .addSnapshotListener { doc, error ->
        _isLoadingSettings.value = false
        if (error != null) {
          val code = (error as? FirebaseFirestoreException)?.code?.name ?: "UNKNOWN"
          Log.w(TAG, "Notification settings listener failed on /users/{uid}/$SUBCOLLECTION_SETTINGS/$DOC_SETTINGS_PREFERENCES [code=$code]: ${error.message}")
          _settingsError.value = "[$code] Unable to load notification preferences."
          return@addSnapshotListener
        }
        _settingsError.value = null
        _notificationSettings.value = if (doc != null && doc.exists()) {
          parseUserSettings(doc)
        } else {
          UserNotificationSettings()
        }
      }
  }

  /**
   * Attaches a real-time Firestore listener on `/notification_campaigns` strictly for verified
   * active Administrators with a matching Firebase Authentication session.
   */
  fun attachCampaignsListener() {
    val user = currentUserProvider()
    val isActiveAdmin = user != null && user.role == UserRole.ADMIN && user.isActive
    if (!isActiveAdmin) {
      detachCampaignsListener()
      _campaigns.value = emptyList()
      _isLoadingCampaigns.value = false
      if (user != null) {
        val diag = classifyCampaignFirestoreError(
          code = FirebaseFirestoreException.Code.PERMISSION_DENIED,
          hasAuthUser = !authUidProvider().isNullOrBlank(),
          authMatchesProfile = authUidProvider() == user.id,
          isActiveAdmin = false,
          operation = "listen"
        )
        Log.w(TAG, diag.logMessage)
        _campaignsError.value = diag.userFacingMessage
      }
      return
    }

    if (!isCloudModeActive) {
      _isLoadingCampaigns.value = false
      _campaignsError.value = null
      return
    }

    val authUid = authUidProvider()
    val hasAuthUser = !authUid.isNullOrBlank()
    val authMatchesProfile = hasAuthUser && authUid == user.id
    if (!hasAuthUser || !authMatchesProfile) {
      detachCampaignsListener()
      _isLoadingCampaigns.value = false
      val diag = classifyCampaignFirestoreError(
        code = FirebaseFirestoreException.Code.UNAUTHENTICATED,
        hasAuthUser = hasAuthUser,
        authMatchesProfile = authMatchesProfile,
        isActiveAdmin = true,
        operation = "listen"
      )
      Log.w(TAG, diag.logMessage)
      _campaignsError.value = diag.userFacingMessage
      return
    }

    campaignsListener?.remove()
    campaignsListener = null
    val fs = cloudFirestore
    if (fs == null) {
      _isLoadingCampaigns.value = false
      _campaignsError.value = "Cloud Firestore is not initialized for project ${FirebaseConfig.PROJECT_ID}."
      Log.e(TAG, "Cannot attach /$COLLECTION_CAMPAIGNS listener: Cloud Firestore instance is null.")
      return
    }

    _isLoadingCampaigns.value = true
    _campaignsError.value = null

    campaignsListener = fs.collection(COLLECTION_CAMPAIGNS)
      .orderBy("createdAt", Query.Direction.DESCENDING)
      .limit(100)
      .addSnapshotListener { snapshot, error ->
        _isLoadingCampaigns.value = false
        if (error != null) {
          val currentAuthUid = authUidProvider()
          val diag = classifyCampaignFirestoreError(
            code = error.code,
            hasAuthUser = !currentAuthUid.isNullOrBlank(),
            authMatchesProfile = currentAuthUid == user.id,
            isActiveAdmin = user.role == UserRole.ADMIN && user.isActive,
            operation = "listen"
          )
          Log.e(TAG, "${diag.logMessage} | cause=${error.message}", error)
          _campaignsError.value = diag.userFacingMessage
          return@addSnapshotListener
        }
        _campaignsError.value = null
        val entries = snapshot?.documents?.map { doc ->
          CampaignSnapshotEntry(
            campaign = parseCampaign(doc),
            hasPendingWrites = doc.metadata.hasPendingWrites()
          )
        } ?: emptyList()
        val isFromCache = snapshot?.metadata?.isFromCache ?: false
        val applied = applyCampaignListenerSnapshot(entries = entries, isFromCache = isFromCache)

        if (!isFromCache && FirebaseConfig.isPushNotificationDispatchConfigured()) {
          val recoverableEnrolledIds = findAutoRecoverableEnrolledCampaignIds(
            applied.confirmedCampaigns,
            nowMillisProvider()
          )
          if (recoverableEnrolledIds.isNotEmpty()) {
            hasTriggeredInitialQueuedRecovery = true
            scope.launch {
              recoverEnrolledCampaignsSuspend(recoverableEnrolledIds)
            }
          }
        }
      }
  }

  /**
   * Detects stale `PROCESSING` (`>= 90s`, including `hasMoreRecipients == false`), interrupted
   * continuations, or aged `QUEUED` campaigns ONLY among campaigns explicitly enrolled in the
   * Phase 4A durable automatic dispatch flow. Historical campaigns loaded from Firestore are NEVER
   * swept or retried automatically.
   */
  internal fun findAutoRecoverableEnrolledCampaignIds(
    campaigns: List<NotificationCampaign>,
    nowMillis: Long = nowMillisProvider()
  ): List<String> {
    if (durableAutoEnrolledCampaignIds.isEmpty()) return emptyList()
    return campaigns.mapNotNull { campaign ->
      if (campaign.id !in durableAutoEnrolledCampaignIds) return@mapNotNull null
      if (campaign.id in inFlightCampaignIds) return@mapNotNull null
      if (campaign.id in autoRecoveryAttemptedCampaignIds) return@mapNotNull null
      if (campaign.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) return@mapNotNull null
      if (campaign.status == NotificationCampaignStatus.DELETING) return@mapNotNull null

      val elapsedMs = (nowMillis - campaign.updatedAtMillis).coerceAtLeast(0L)
      val isStaleProcessing = campaign.status == NotificationCampaignStatus.PROCESSING &&
        elapsedMs >= PROCESSING_STALE_MS
      val isInterruptedContinuation = campaign.hasMoreRecipients &&
        campaign.status != NotificationCampaignStatus.PROCESSING
      val isStrandedAutoQueued = campaign.isAutomatic &&
        campaign.status == NotificationCampaignStatus.QUEUED &&
        elapsedMs >= STRANDED_QUEUED_THRESHOLD_MS

      if (isStaleProcessing || isInterruptedContinuation || isStrandedAutoQueued) {
        campaign.id
      } else {
        null
      }
    }
  }

  /**
   * Targeted sequential recovery for explicitly enrolled Phase 4A campaigns only.
   * Never performs a broad Firestore sweep over historical campaigns.
   */
  internal suspend fun recoverEnrolledCampaignsSuspend(
    campaignIds: List<String>
  ): List<NotificationCampaign> {
    if (campaignIds.isEmpty()) return emptyList()
    if (!enrolledAutoRecoveryLock.tryLock()) return emptyList()
    return try {
      val recovered = mutableListOf<NotificationCampaign>()
      for (id in campaignIds.distinct()) {
        if (id !in durableAutoEnrolledCampaignIds) continue
        if (id in inFlightCampaignIds) continue
        if (!autoRecoveryAttemptedCampaignIds.add(id)) continue

        val result = retryCampaignSuspend(id)
        result.getOrNull()?.let { updated ->
          recovered += updated
          if (updated.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
            unenrollDurableAutoCampaign(id)
          }
        }
      }
      recovered
    } finally {
      enrolledAutoRecoveryLock.unlock()
    }
  }

  /**
   * Evaluates a remote campaign snapshot using the exact same enrolled-only stale PROCESSING
   * detection rule as [attachCampaignsListener] without touching historical campaigns.
   */
  internal suspend fun processRemoteSnapshotForEnrolledRecoverySuspend(
    parsed: List<NotificationCampaign>
  ): List<NotificationCampaign> {
    applyRemoteCampaignSnapshots(parsed)
    val targetIds = findAutoRecoverableEnrolledCampaignIds(parsed, nowMillisProvider())
    return recoverEnrolledCampaignsSuspend(targetIds)
  }

  /**
   * Explicitly refreshes `/notification_campaigns` from Cloud Firestore SERVER (with optional
   * Firebase Auth ID token refresh on retry) and re-attaches the real-time listener.
   * Strictly restricted to verified active Administrators.
   */
  suspend fun refreshCampaignsSuspend(forceTokenRefresh: Boolean = false): Result<List<NotificationCampaign>> {
    val user = currentUserProvider()
    val isActiveAdmin = user != null && user.role == UserRole.ADMIN && user.isActive
    if (!isActiveAdmin) {
      detachCampaignsListener()
      _campaigns.value = emptyList()
      _isLoadingCampaigns.value = false
      val diag = classifyCampaignFirestoreError(
        code = FirebaseFirestoreException.Code.PERMISSION_DENIED,
        hasAuthUser = !authUidProvider().isNullOrBlank(),
        authMatchesProfile = user != null && authUidProvider() == user.id,
        isActiveAdmin = false,
        operation = "refresh"
      )
      Log.w(TAG, diag.logMessage)
      _campaignsError.value = diag.userFacingMessage
      return Result.failure(SecurityException(diag.userFacingMessage))
    }

    if (!isCloudModeActive) {
      _isLoadingCampaigns.value = false
      _campaignsError.value = null
      return Result.success(_campaigns.value)
    }

    val authUid = authUidProvider()
    val hasAuthUser = !authUid.isNullOrBlank()
    val authMatchesProfile = hasAuthUser && authUid == user.id
    if (!hasAuthUser || !authMatchesProfile) {
      detachCampaignsListener()
      _isLoadingCampaigns.value = false
      val diag = classifyCampaignFirestoreError(
        code = FirebaseFirestoreException.Code.UNAUTHENTICATED,
        hasAuthUser = hasAuthUser,
        authMatchesProfile = authMatchesProfile,
        isActiveAdmin = true,
        operation = "refresh"
      )
      Log.w(TAG, diag.logMessage)
      _campaignsError.value = diag.userFacingMessage
      return Result.failure(SecurityException(diag.userFacingMessage))
    }

    val fs = cloudFirestore
    if (fs == null) {
      val msg = "Cloud Firestore is not initialized for project ${FirebaseConfig.PROJECT_ID}."
      _isLoadingCampaigns.value = false
      _campaignsError.value = msg
      Log.e(TAG, "Cannot refresh /$COLLECTION_CAMPAIGNS: Cloud Firestore instance is null.")
      return Result.failure(IllegalStateException(msg))
    }

    _isLoadingCampaigns.value = true
    _campaignsError.value = null

    if (forceTokenRefresh) {
      try {
        withTimeout(8_000L) {
          FirebaseConfig.auth?.currentUser?.getIdToken(true)?.awaitResult()
        }
      } catch (e: Exception) {
        Log.w(TAG, "Auth token refresh before /$COLLECTION_CAMPAIGNS query failed: ${e.message}")
      }
    }

    return try {
      val snapshot = withTimeout(15_000L) {
        fs.collection(COLLECTION_CAMPAIGNS)
          .orderBy("createdAt", Query.Direction.DESCENDING)
          .limit(100)
          .get(Source.SERVER)
          .awaitResult()
      }
      val entries = snapshot.documents.map { doc ->
        CampaignSnapshotEntry(
          campaign = parseCampaign(doc),
          hasPendingWrites = doc.metadata.hasPendingWrites()
        )
      }
      val applied = applyCampaignListenerSnapshot(entries = entries, isFromCache = false)
      val merged = _campaigns.value
      _campaignsError.value = null
      _isLoadingCampaigns.value = false
      Log.i(TAG, "Refreshed ${applied.confirmedCampaigns.size} server-confirmed notification campaigns from /$COLLECTION_CAMPAIGNS SERVER")
      attachCampaignsListener()
      Result.success(merged)
    } catch (fse: FirebaseFirestoreException) {
      val currentAuthUid = authUidProvider()
      val diag = classifyCampaignFirestoreError(
        code = fse.code,
        hasAuthUser = !currentAuthUid.isNullOrBlank(),
        authMatchesProfile = currentAuthUid == user.id,
        isActiveAdmin = user.role == UserRole.ADMIN && user.isActive,
        operation = "refresh"
      )
      Log.e(TAG, "${diag.logMessage} | cause=${fse.message}", fse)
      _campaignsError.value = diag.userFacingMessage
      _isLoadingCampaigns.value = false
      Result.failure(Exception(diag.userFacingMessage, fse))
    } catch (e: Exception) {
      val msg = "Failed to load /$COLLECTION_CAMPAIGNS from Cloud Firestore: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _campaignsError.value = msg
      _isLoadingCampaigns.value = false
      Result.failure(Exception(msg, e))
    }
  }

  fun refreshUserNotifications() {
    val user = currentUserProvider()
    if (user == null || !user.isActive) {
      detachAllListenersAndClear()
      return
    }
    if (isCloudModeActive) {
      attachUserInboxListener(user.id)
      attachUserSettingsListener(user.id)
    } else {
      syncLocalUserView(user.id)
    }
  }

  // ---------------------------------------------------------------------------
  // USER INBOX ACTIONS (Owner Only)
  // ---------------------------------------------------------------------------

  suspend fun markNotificationReadSuspend(notificationId: String): Result<Unit> {
    val user = currentUserProvider()
      ?: return Result.failure(SecurityException("Sign in required to update notifications."))
    if (!user.isActive) {
      return Result.failure(SecurityException("Account is inactive."))
    }
    val cleanId = notificationId.trim()
    if (cleanId.isEmpty()) return Result.failure(IllegalArgumentException("Invalid notification ID."))

    val now = System.currentTimeMillis()
    val fs = cloudFirestore
    if (fs != null) {
      return try {
        withTimeout(10_000L) {
          fs.collection("users")
            .document(user.id)
            .collection(SUBCOLLECTION_NOTIFICATIONS)
            .document(cleanId)
            .update(
              mapOf(
                "isRead" to true,
                "readAt" to FieldValue.serverTimestamp()
              )
            )
            .awaitResult()
        }
        _userNotifications.update { list ->
          list.map { if (it.id == cleanId) it.copy(isRead = true, readAtMillis = now) else it }
        }
        Result.success(Unit)
      } catch (e: Exception) {
        Log.w(TAG, "Failed marking notification $cleanId as read: ${e.message}")
        Result.failure(e)
      }
    }

    val userMap = localInboxByUid[user.id]
    val existing = userMap?.get(cleanId)
    if (existing != null) {
      userMap[cleanId] = existing.copy(isRead = true, readAtMillis = now)
      syncLocalUserView(user.id)
    }
    return Result.success(Unit)
  }

  suspend fun markAllNotificationsReadSuspend(): Result<Int> {
    val user = currentUserProvider()
      ?: return Result.failure(SecurityException("Sign in required to update notifications."))
    if (!user.isActive) {
      return Result.failure(SecurityException("Account is inactive."))
    }

    val unread = _userNotifications.value.filter { !it.isHidden && !it.isRead }
    if (unread.isEmpty()) return Result.success(0)

    val now = nowMillisProvider()
    val fs = cloudFirestore
    if (fs != null) {
      val authUid = authUidProvider()
      if (authUid.isNullOrBlank() || authUid != user.id) {
        return Result.failure(SecurityException("Firebase Authentication session is missing or out of sync."))
      }
      return try {
        val col = fs.collection("users").document(user.id).collection(SUBCOLLECTION_NOTIFICATIONS)
        var markedCount = 0
        for (chunk in unread.chunked(CLEAR_ALL_BATCH_SIZE)) {
          val batch = fs.batch()
          chunk.forEach { item ->
            batch.update(
              col.document(item.id),
              mapOf(
                "isRead" to true,
                "readAt" to FieldValue.serverTimestamp()
              )
            )
          }
          withTimeout(15_000L) {
            batch.commit().awaitResult()
          }
          val chunkIds = chunk.map { it.id }.toSet()
          _userNotifications.update { list ->
            list.map { if (it.id in chunkIds && !it.isRead) it.copy(isRead = true, readAtMillis = now) else it }
          }
          markedCount += chunk.size
        }
        Result.success(markedCount)
      } catch (e: CancellationException) {
        if (e is TimeoutCancellationException) {
          val msg = classifyUserInboxMutationError(e, "mark read")
          Log.w(TAG, "Timed out marking all notifications read: $msg")
          Result.failure(Exception(msg, e))
        } else {
          throw e
        }
      } catch (e: Exception) {
        val msg = classifyUserInboxMutationError(e, "mark read")
        Log.w(TAG, "Failed marking all notifications read: ${e.message}")
        Result.failure(Exception(msg, e))
      }
    }

    val userMap = localInboxByUid[user.id]
    if (userMap != null) {
      unread.forEach { item ->
        val existing = userMap[item.id] ?: item
        if (!existing.isHidden) {
          userMap[item.id] = existing.copy(isRead = true, readAtMillis = now)
        }
      }
      syncLocalUserView(user.id)
    }
    return Result.success(unread.size)
  }

  /**
   * Soft-deletes (hides) a single notification ONLY in the signed-in user's own inbox
   * (`/users/{uid}/notifications/{notificationId}`).
   *
   * Never physically deletes the Firestore document so server-side Cloudflare Worker V3
   * delivery deduplication (`pushDispatchStatus`, `sentTokenIds`, `campaignId`) remains intact.
   * Does NOT remove the item from UI state until persistence succeeds.
   */
  suspend fun hideNotificationSuspend(notificationId: String): Result<Unit> {
    val user = currentUserProvider()
      ?: return Result.failure(SecurityException("Sign in required to delete notifications."))
    if (!user.isActive) {
      return Result.failure(SecurityException("Account is inactive."))
    }
    val cleanId = notificationId.trim()
    if (cleanId.isEmpty()) {
      return Result.failure(IllegalArgumentException("Invalid notification ID."))
    }
    if (isCloudModeActive) {
      val authUid = authUidProvider()
      if (authUid.isNullOrBlank() || authUid != user.id) {
        return Result.failure(SecurityException("[UNAUTHENTICATED] Sign in session mismatch. Please sign in again."))
      }
    }

    val acquired = inboxMutationMutex.withLock {
      if (_isClearingAllNotifications.value) {
        return Result.failure(IllegalStateException("Clearing all notifications is already in progress."))
      }
      if (cleanId in _deletingNotificationIds.value) {
        return Result.failure(IllegalStateException("This notification is already being deleted."))
      }
      _deletingNotificationIds.update { it + cleanId }
      true
    }
    if (!acquired) {
      return Result.failure(IllegalStateException("Unable to acquire notification delete lock."))
    }

    return try {
      val now = nowMillisProvider()
      val fs = cloudFirestore
      if (fs != null) {
        val currentItem = _userNotifications.value.firstOrNull { it.id == cleanId }
        val payload = buildSoftDeletePayload(alreadyRead = currentItem?.isRead == true)
        try {
          withTimeout(15_000L) {
            fs.collection("users")
              .document(user.id)
              .collection(SUBCOLLECTION_NOTIFICATIONS)
              .document(cleanId)
              .update(payload)
              .awaitResult()
          }
          // Update local view ONLY after Cloud Firestore confirms persistence.
          _userNotifications.update { list -> list.filterNot { it.id == cleanId } }
          Result.success(Unit)
        } catch (e: CancellationException) {
          if (e is TimeoutCancellationException) {
            val msg = classifyUserInboxMutationError(e, "delete")
            Log.w(TAG, "Timed out hiding notification $cleanId: $msg")
            Result.failure(Exception(msg, e))
          } else {
            throw e
          }
        } catch (fse: FirebaseFirestoreException) {
          if (fse.code == FirebaseFirestoreException.Code.NOT_FOUND) {
            // Document no longer exists on server; remove stale local entry cleanly.
            _userNotifications.update { list -> list.filterNot { it.id == cleanId } }
            Result.success(Unit)
          } else {
            val msg = classifyUserInboxMutationError(fse, "delete")
            Log.w(TAG, "Failed hiding notification $cleanId [code=${fse.code.name}]: ${fse.message}")
            Result.failure(Exception(msg, fse))
          }
        } catch (e: Exception) {
          val msg = classifyUserInboxMutationError(e, "delete")
          Log.w(TAG, "Failed hiding notification $cleanId: ${e.message}")
          Result.failure(Exception(msg, e))
        }
      } else {
        localInboxMutationInterceptorForTesting?.invoke("delete", 0, listOf(cleanId))?.let { injectedErr ->
          val msg = classifyUserInboxMutationError(injectedErr, "delete")
          return Result.failure(Exception(msg, injectedErr))
        }
        val userMap = localInboxByUid[user.id]
        val existing = userMap?.get(cleanId)
          ?: return Result.failure(NoSuchElementException("Notification not found in your inbox."))
        if (!existing.isHidden) {
          userMap[cleanId] = existing.copy(
            isHidden = true,
            hiddenAtMillis = now,
            isRead = true,
            readAtMillis = existing.readAtMillis ?: now
          )
        }
        syncLocalUserView(user.id)
        Result.success(Unit)
      }
    } finally {
      inboxMutationMutex.withLock {
        _deletingNotificationIds.update { it - cleanId }
      }
    }
  }

  /**
   * Soft-deletes (hides) all visible notifications ONLY in the signed-in user's own inbox
   * (`/users/{uid}/notifications`) using bounded Firestore `WriteBatch` commits (<= 400 docs/batch).
   *
   * Never physically deletes documents, never touches `/notification_campaigns`, `/admin_notifications`,
   * or any other user's inbox, and reports partial failures honestly without false success.
   */
  suspend fun clearAllNotificationsSuspend(
    batchSize: Int = CLEAR_ALL_BATCH_SIZE
  ): Result<ClearAllNotificationsResult> {
    val user = currentUserProvider()
      ?: return Result.failure(SecurityException("Sign in required to clear notifications."))
    if (!user.isActive) {
      return Result.failure(SecurityException("Account is inactive."))
    }
    if (isCloudModeActive) {
      val authUid = authUidProvider()
      if (authUid.isNullOrBlank() || authUid != user.id) {
        return Result.failure(SecurityException("[UNAUTHENTICATED] Sign in session mismatch. Please sign in again."))
      }
    }

    val safeBatchSize = batchSize.coerceIn(1, 450)

    inboxMutationMutex.withLock {
      if (_isClearingAllNotifications.value) {
        return Result.failure(IllegalStateException("Clear All is already in progress."))
      }
      _isClearingAllNotifications.value = true
    }

    return try {
      val now = nowMillisProvider()
      val fs = cloudFirestore
      if (fs != null) {
        val col = fs.collection("users").document(user.id).collection(SUBCOLLECTION_NOTIFICATIONS)
        var lastDoc: DocumentSnapshot? = null
        var totalVisibleTargeted = 0
        var clearedCount = 0
        var batchesCommitted = 0

        while (true) {
          currentCoroutineContext().ensureActive()
          val pageSnapshot = try {
            var query = col.orderBy(FieldPath.documentId()).limit(safeBatchSize.toLong())
            if (lastDoc != null) {
              query = query.startAfter(lastDoc)
            }
            withTimeout(15_000L) {
              query.get(Source.SERVER).awaitResult()
            }
          } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
              val msg = classifyUserInboxMutationError(e, "clear")
              Log.w(TAG, "Timed out paging user inbox for Clear All: $msg")
              return if (clearedCount > 0) {
                Result.success(
                  ClearAllNotificationsResult(
                    totalVisibleTargeted = totalVisibleTargeted,
                    clearedCount = clearedCount,
                    failedCount = (_userNotifications.value.size).coerceAtLeast(1),
                    batchesCommitted = batchesCommitted,
                    partialFailure = true,
                    errorMessage = msg
                  )
                )
              } else {
                Result.failure(Exception(msg, e))
              }
            } else {
              throw e
            }
          } catch (e: Exception) {
            val msg = classifyUserInboxMutationError(e, "clear")
            Log.w(TAG, "Failed paging user inbox for Clear All: ${e.message}")
            return if (clearedCount > 0) {
              Result.success(
                ClearAllNotificationsResult(
                  totalVisibleTargeted = totalVisibleTargeted,
                  clearedCount = clearedCount,
                  failedCount = (_userNotifications.value.size).coerceAtLeast(1),
                  batchesCommitted = batchesCommitted,
                  partialFailure = true,
                  errorMessage = msg
                )
              )
            } else {
              Result.failure(Exception(msg, e))
            }
          }

          if (pageSnapshot.isEmpty) break
          lastDoc = pageSnapshot.documents.last()

          val visibleDocs = pageSnapshot.documents.filter { it.getBoolean("isHidden") != true }
          totalVisibleTargeted += visibleDocs.size

          if (visibleDocs.isNotEmpty()) {
            val batch = fs.batch()
            visibleDocs.forEach { doc ->
              val alreadyRead = doc.getBoolean("isRead") == true
              batch.update(doc.reference, buildSoftDeletePayload(alreadyRead = alreadyRead))
            }
            try {
              withTimeout(20_000L) {
                batch.commit().awaitResult()
              }
              val hiddenIds = visibleDocs.map { it.id }.toSet()
              _userNotifications.update { list -> list.filterNot { it.id in hiddenIds } }
              clearedCount += visibleDocs.size
              batchesCommitted += 1
            } catch (e: CancellationException) {
              if (e is TimeoutCancellationException) {
                val msg = classifyUserInboxMutationError(e, "clear")
                Log.w(TAG, "Timed out committing Clear All batch #$batchesCommitted: $msg")
                return if (clearedCount > 0) {
                  Result.success(
                    ClearAllNotificationsResult(
                      totalVisibleTargeted = totalVisibleTargeted,
                      clearedCount = clearedCount,
                      failedCount = (totalVisibleTargeted - clearedCount).coerceAtLeast(visibleDocs.size),
                      batchesCommitted = batchesCommitted,
                      partialFailure = true,
                      errorMessage = msg
                    )
                  )
                } else {
                  Result.failure(Exception(msg, e))
                }
              } else {
                throw e
              }
            } catch (e: Exception) {
              val msg = classifyUserInboxMutationError(e, "clear")
              Log.w(TAG, "Failed committing Clear All batch #$batchesCommitted: ${e.message}")
              return if (clearedCount > 0) {
                Result.success(
                  ClearAllNotificationsResult(
                    totalVisibleTargeted = totalVisibleTargeted,
                    clearedCount = clearedCount,
                    failedCount = (totalVisibleTargeted - clearedCount).coerceAtLeast(visibleDocs.size),
                    batchesCommitted = batchesCommitted,
                    partialFailure = true,
                    errorMessage = msg
                  )
                )
              } else {
                Result.failure(Exception(msg, e))
              }
            }
          }

          if (pageSnapshot.size() < safeBatchSize) break
        }

        Result.success(
          ClearAllNotificationsResult(
            totalVisibleTargeted = totalVisibleTargeted,
            clearedCount = clearedCount,
            failedCount = 0,
            batchesCommitted = batchesCommitted,
            partialFailure = false,
            errorMessage = null
          )
        )
      } else {
        val userMap = localInboxByUid[user.id]
        val visibleItems = userMap?.values?.filter { !it.isHidden } ?: emptyList()
        if (visibleItems.isEmpty()) {
          return Result.success(
            ClearAllNotificationsResult(
              totalVisibleTargeted = 0,
              clearedCount = 0,
              failedCount = 0,
              batchesCommitted = 0,
              partialFailure = false,
              errorMessage = null
            )
          )
        }

        val totalVisible = visibleItems.size
        var clearedCount = 0
        var batchesCommitted = 0
        val chunks = visibleItems.chunked(safeBatchSize)

        for ((batchIndex, chunk) in chunks.withIndex()) {
          currentCoroutineContext().ensureActive()
          val chunkIds = chunk.map { it.id }
          localInboxMutationInterceptorForTesting?.invoke("clear_all", batchIndex, chunkIds)?.let { injectedErr ->
            val msg = classifyUserInboxMutationError(injectedErr, "clear")
            syncLocalUserView(user.id)
            return if (clearedCount > 0) {
              Result.success(
                ClearAllNotificationsResult(
                  totalVisibleTargeted = totalVisible,
                  clearedCount = clearedCount,
                  failedCount = (totalVisible - clearedCount).coerceAtLeast(chunk.size),
                  batchesCommitted = batchesCommitted,
                  partialFailure = true,
                  errorMessage = msg
                )
              )
            } else {
              Result.failure(Exception(msg, injectedErr))
            }
          }

          chunk.forEach { item ->
            val latest = userMap?.get(item.id) ?: item
            userMap?.set(
              item.id,
              latest.copy(
                isHidden = true,
                hiddenAtMillis = now,
                isRead = true,
                readAtMillis = latest.readAtMillis ?: now
              )
            )
          }
          clearedCount += chunk.size
          batchesCommitted += 1
        }

        syncLocalUserView(user.id)
        Result.success(
          ClearAllNotificationsResult(
            totalVisibleTargeted = totalVisible,
            clearedCount = clearedCount,
            failedCount = 0,
            batchesCommitted = batchesCommitted,
            partialFailure = false,
            errorMessage = null
          )
        )
      }
    } finally {
      inboxMutationMutex.withLock {
        _isClearingAllNotifications.value = false
      }
    }
  }

  private fun buildSoftDeletePayload(alreadyRead: Boolean): Map<String, Any> {
    return if (alreadyRead) {
      mapOf(
        "isHidden" to true,
        "hiddenAt" to FieldValue.serverTimestamp()
      )
    } else {
      mapOf(
        "isHidden" to true,
        "hiddenAt" to FieldValue.serverTimestamp(),
        "isRead" to true,
        "readAt" to FieldValue.serverTimestamp()
      )
    }
  }

  internal fun inspectLocalInboxRecord(uid: String, notificationId: String): UserInboxNotification? {
    return localInboxByUid[uid]?.get(notificationId)
  }

  internal fun inspectLocalInboxAllRecords(uid: String): List<UserInboxNotification> {
    return localInboxByUid[uid]?.values?.toList() ?: emptyList()
  }

  internal fun seedLocalInboxNotificationsForTesting(
    uid: String,
    items: List<UserInboxNotification>
  ) {
    val inboxMap = localInboxByUid.getOrPut(uid) { linkedMapOf() }
    items.forEach { item ->
      inboxMap[item.id] = item
    }
    if (activeListenerUid == uid) {
      syncLocalUserView(uid)
    }
  }

  // ---------------------------------------------------------------------------
  // NOTIFICATION SETTINGS (Owner Only)
  // ---------------------------------------------------------------------------

  suspend fun saveNotificationSettingsSuspend(settings: UserNotificationSettings): Result<UserNotificationSettings> {
    val user = currentUserProvider()
      ?: return Result.failure(SecurityException("Sign in required to update notification settings."))
    if (!user.isActive) {
      return Result.failure(SecurityException("Account is inactive."))
    }

    val normalized = settings.copy(
      subscribedSemesters = settings.subscribedSemesters.filter { it in 1..8 }.distinct().sorted(),
      updatedAtMillis = System.currentTimeMillis()
    )

    val fs = cloudFirestore
    if (fs != null) {
      return try {
        val payload = mapOf(
          "masterEnabled" to normalized.masterEnabled,
          "booksEnabled" to normalized.booksEnabled,
          "syllabusEnabled" to normalized.syllabusEnabled,
          "researchPapersEnabled" to normalized.researchPapersEnabled,
          "previousYearPapersEnabled" to normalized.previousYearPapersEnabled,
          "announcementsEnabled" to normalized.announcementsEnabled,
          "subscribedSemesters" to normalized.subscribedSemesters,
          "updatedAt" to FieldValue.serverTimestamp()
        )
        withTimeout(12_000L) {
          fs.collection("users")
            .document(user.id)
            .collection(SUBCOLLECTION_SETTINGS)
            .document(DOC_SETTINGS_PREFERENCES)
            .set(payload)
            .awaitResult()
        }
        _notificationSettings.value = normalized
        _settingsError.value = null
        Result.success(normalized)
      } catch (e: Exception) {
        Log.w(TAG, "Failed saving notification settings: ${e.message}")
        _settingsError.value = e.message ?: "Failed to save notification settings."
        Result.failure(e)
      }
    }

    localSettingsByUid[user.id] = normalized
    _notificationSettings.value = normalized
    _settingsError.value = null
    return Result.success(normalized)
  }

  // ---------------------------------------------------------------------------
  // AUTOMATIC PUBLICATION CAMPAIGNS (Verified Active Admin Only, Idempotent)
  // ---------------------------------------------------------------------------

  private fun buildAutomaticTitle(prefix: String, resourceTitle: String): String {
    val cleanResource = resourceTitle.trim()
    if (cleanResource.isEmpty()) return prefix.take(140)
    val full = "$prefix: $cleanResource"
    return if (full.length <= 140) full else full.take(137) + "..."
  }

  suspend fun emitBookPublishedCampaignSuspend(
    book: Book,
    wasAlreadyPublished: Boolean = false
  ): Result<NotificationCampaign?> {
    if (!book.isActive || wasAlreadyPublished) return Result.success(null)
    val semesters = book.semesters.filter { it in 1..8 }.distinct().sorted()
    val targetMode = if (semesters.isNotEmpty()) NotificationTargetMode.SEMESTER_WISE else NotificationTargetMode.ALL_USERS
    val audienceType = if (semesters.isNotEmpty()) {
      NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS
    } else {
      NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS
    }
    val semText = if (semesters.isNotEmpty()) " (Sem ${semesters.joinToString(", ")})" else ""
    val authorText = book.author.trim().ifBlank { "Nursing Faculty" }
    return createIdempotentCampaignSuspend(
      campaignId = NotificationEventIds.forBookPublication(book.id),
      title = buildAutomaticTitle("New Book", book.title),
      body = "${book.title} by $authorText$semText is now available in Nursing Library.",
      category = NotificationCategory.NEW_BOOK,
      targetMode = targetMode,
      audienceType = audienceType,
      targetSemesters = semesters,
      contentId = book.id,
      contentTitle = book.title,
      universityId = book.universityId,
      isAutomatic = true
    )
  }

  suspend fun emitSyllabusPublishedCampaignSuspend(
    entry: SyllabusEntry,
    wasAlreadyPublished: Boolean
  ): Result<NotificationCampaign?> {
    if (entry.status != SyllabusStatus.PUBLISHED || wasAlreadyPublished) {
      return Result.success(null)
    }
    val semesters = entry.effectiveSemesters
    val targetMode = if (semesters.isNotEmpty()) NotificationTargetMode.SEMESTER_WISE else NotificationTargetMode.ALL_USERS
    val audienceType = if (semesters.isNotEmpty()) {
      NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS
    } else {
      NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS
    }
    val specialtySuffix = entry.specialty.trim().takeIf { it.isNotEmpty() }?.let { " • $it" } ?: ""
    return createIdempotentCampaignSuspend(
      campaignId = NotificationEventIds.forSyllabusPublication(entry.id),
      title = buildAutomaticTitle("New ${entry.programme.shortLabel} Syllabus", entry.title),
      body = "${entry.title} (${entry.periodLabel}$specialtySuffix) syllabus has been published.",
      category = NotificationCategory.NEW_SYLLABUS,
      targetMode = targetMode,
      audienceType = audienceType,
      targetSemesters = semesters,
      contentId = entry.id,
      contentTitle = entry.title,
      universityId = null,
      isAutomatic = true
    )
  }

  suspend fun emitResearchPaperPublishedCampaignSuspend(
    paper: ResearchPaper,
    wasAlreadyPublished: Boolean
  ): Result<NotificationCampaign?> {
    if (paper.status != ResearchPaperStatus.PUBLISHED || wasAlreadyPublished) {
      return Result.success(null)
    }
    return createIdempotentCampaignSuspend(
      campaignId = NotificationEventIds.forResearchPaperPublication(paper.id),
      title = buildAutomaticTitle("New Research Paper", paper.title),
      body = "${paper.title} (${paper.subject}) is now published in Research.",
      category = NotificationCategory.NEW_RESEARCH_PAPER,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList(),
      contentId = paper.id,
      contentTitle = paper.title,
      universityId = null,
      isAutomatic = true
    )
  }

  suspend fun emitPyqPublishedCampaignSuspend(
    paper: PreviousYearPaper,
    wasAlreadyPublished: Boolean
  ): Result<NotificationCampaign?> {
    if (paper.status != PreviousYearPaperStatus.PUBLISHED || wasAlreadyPublished) {
      return Result.success(null)
    }
    val semesters = listOfNotNull(paper.semester.takeIf { it in 1..8 })
    val targetMode = if (semesters.isNotEmpty()) NotificationTargetMode.SEMESTER_WISE else NotificationTargetMode.ALL_USERS
    val audienceType = if (semesters.isNotEmpty()) {
      NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS
    } else {
      NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS
    }
    return createIdempotentCampaignSuspend(
      campaignId = NotificationEventIds.forPyqPublication(paper.id),
      title = buildAutomaticTitle("New PYQ Paper", paper.title),
      body = "${paper.title} (${paper.universityName}, Sem ${paper.semester} • ${paper.examYear}) is now available.",
      category = NotificationCategory.NEW_PYQ_PAPER,
      targetMode = targetMode,
      audienceType = audienceType,
      targetSemesters = semesters,
      contentId = paper.id,
      contentTitle = paper.title,
      universityId = paper.universityId,
      isAutomatic = true
    )
  }

  suspend fun emitCompetitiveBookPublishedCampaignSuspend(
    book: CompetitiveBook,
    wasAlreadyPublished: Boolean,
    categoryNames: List<String> = emptyList()
  ): Result<NotificationCampaign?> {
    if (!book.isPublished || wasAlreadyPublished) {
      return Result.success(null)
    }
    val authorText = book.author.trim().ifBlank { "Nursing Prep Faculty" }
    val categorySuffix = categoryNames
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .take(2)
      .takeIf { it.isNotEmpty() }
      ?.joinToString(", ")
      ?.let { " ($it)" }
      ?: ""
    return createIdempotentCampaignSuspend(
      campaignId = NotificationEventIds.forCompetitiveBookPublication(book.id),
      title = buildAutomaticTitle("New Competitive Book", book.title),
      body = "${book.title} by $authorText$categorySuffix is now available in Competitive Books.",
      category = NotificationCategory.NEW_BOOK,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList(),
      contentId = book.id,
      contentTitle = book.title,
      universityId = null,
      isAutomatic = true
    )
  }

  // ---------------------------------------------------------------------------
  // MANUAL ADMIN CAMPAIGNS & SAFE RETRIES (Verified Active Admin Only)
  // ---------------------------------------------------------------------------

  suspend fun createManualCampaignSuspend(
    title: String,
    body: String,
    category: NotificationCategory = NotificationCategory.ANNOUNCEMENT,
    targetMode: NotificationTargetMode,
    audienceType: NotificationAudienceType,
    targetSemesters: List<Int>,
    actionUrl: String? = null
  ): Result<NotificationCampaign> {
    val cleanTitle = title.trim()
    val cleanBody = body.trim()
    if (cleanTitle.isBlank()) return Result.failure(IllegalArgumentException("Notification title is required."))
    if (cleanTitle.length > 140) return Result.failure(IllegalArgumentException("Notification title must be 140 characters or fewer."))
    if (cleanBody.isBlank()) return Result.failure(IllegalArgumentException("Notification message is required."))
    if (cleanBody.length > 1000) return Result.failure(IllegalArgumentException("Notification message must be 1000 characters or fewer."))

    val validatedActionUrl = NotificationLinkValidator.validateOptionalHttpsUrl(actionUrl, "Link URL")
      .getOrElse { return Result.failure(it) }

    val cleanSemesters = targetSemesters.filter { it in 1..8 }.distinct().sorted()
    val effectiveAudience = when {
      targetMode == NotificationTargetMode.SEMESTER_WISE && !audienceType.requiresSemesters ->
        NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS
      targetMode == NotificationTargetMode.ALL_USERS && audienceType.requiresSemesters ->
        NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS
      else -> audienceType
    }

    if (effectiveAudience.requiresSemesters && cleanSemesters.isEmpty()) {
      return Result.failure(IllegalArgumentException("Select at least one semester (Semester 1 to Semester 8)."))
    }

    val campaignId = NotificationEventIds.forManualAnnouncement(
      timestampMillis = System.currentTimeMillis(),
      suffix = (1000..9999).random()
    )

    val result = createIdempotentCampaignSuspend(
      campaignId = campaignId,
      title = cleanTitle,
      body = cleanBody,
      category = category,
      targetMode = targetMode,
      audienceType = effectiveAudience,
      targetSemesters = if (effectiveAudience.requiresSemesters) cleanSemesters else emptyList(),
      contentId = null,
      contentTitle = cleanTitle,
      universityId = null,
      isAutomatic = false,
      actionUrl = validatedActionUrl
    )
    return result.mapCatching { it ?: throw IllegalStateException("Duplicate campaign ID collision.") }
  }

  private suspend fun createIdempotentCampaignSuspend(
    campaignId: String,
    title: String,
    body: String,
    category: NotificationCategory,
    targetMode: NotificationTargetMode,
    audienceType: NotificationAudienceType,
    targetSemesters: List<Int>,
    contentId: String?,
    contentTitle: String?,
    universityId: String?,
    isAutomatic: Boolean,
    actionUrl: String? = null
  ): Result<NotificationCampaign?> {
    val actor = currentUserProvider()
      ?: return Result.failure(SecurityException("Authentication required to create notification campaigns."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active administrators can create notification campaigns."))
    }

    val cleanCampaignId = campaignId.trim()
    if (!CAMPAIGN_ID_REGEX.matches(cleanCampaignId)) {
      val msg = "Invalid notification campaign ID \"$cleanCampaignId\": must match ^[a-zA-Z0-9_-]{3,128}$ without silent truncation."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }

    val cleanContentId = contentId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanContentId != null && cleanContentId.length > 128) {
      val msg = "Invalid contentId length (${cleanContentId.length}); Firestore rules allow at most 128 characters."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }

    val cleanUniversityId = universityId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanUniversityId != null && cleanUniversityId.length > 128) {
      val msg = "Invalid universityId length (${cleanUniversityId.length}); Firestore rules allow at most 128 characters."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }

    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty() || cleanTitle.length > 140) {
      val msg = "Notification title must be 1 to 140 characters (got ${cleanTitle.length})."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }

    val rawBody = body.trim()
    if (rawBody.isEmpty()) {
      val msg = "Notification message body cannot be blank."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }
    val cleanBody = if (rawBody.length > 1000) rawBody.take(997) + "..." else rawBody

    val cleanSemesters = targetSemesters.filter { it in 1..8 }.distinct().sorted()
    if (audienceType.requiresSemesters && cleanSemesters.isEmpty()) {
      val msg = "Semester-targeted notification campaign $cleanCampaignId requires at least one semester (1..8)."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }

    val cleanContentTitle = contentTitle?.trim()?.takeIf { it.isNotEmpty() }?.let {
      if (it.length > 200) it.take(197) + "..." else it
    }
    val cleanActionUrl = NotificationLinkValidator.validateOptionalHttpsUrl(actionUrl, "Link URL")
      .getOrElse { return Result.failure(it) }
    val cleanCreatedByName = actor.fullName.trim().ifBlank { "Administrator" }.take(120)

    val now = nowMillisProvider()
    val initialStatus = if (!isCloudModeActive || FirebaseConfig.isPushNotificationDispatchConfigured()) {
      NotificationCampaignStatus.QUEUED
    } else {
      NotificationCampaignStatus.BACKEND_NOT_CONFIGURED
    }
    val initialLastError = if (initialStatus == NotificationCampaignStatus.BACKEND_NOT_CONFIGURED) {
      "Push notification Worker endpoint not configured yet. Configure PUSH_NOTIFICATION_DISPATCH_ENDPOINT and tap Retry."
        .take(500)
    } else {
      null
    }

    val campaign = NotificationCampaign(
      id = cleanCampaignId,
      eventKey = cleanCampaignId,
      title = cleanTitle,
      body = cleanBody,
      category = category,
      targetMode = targetMode,
      audienceType = audienceType,
      targetSemesters = cleanSemesters,
      contentId = cleanContentId,
      contentTitle = cleanContentTitle,
      universityId = cleanUniversityId,
      actionUrl = cleanActionUrl,
      isAutomatic = isAutomatic,
      createdByUid = actor.id,
      createdByName = cleanCreatedByName,
      status = initialStatus,
      attemptCount = 0,
      lastError = initialLastError,
      createdAtMillis = now,
      updatedAtMillis = now
    )

    return withCampaignMutex(cleanCampaignId) {
      val backend = resolveCampaignBackend()
      logCampaignDiagnostic(
        level = if (isCloudModeActive && backend == null) "E" else "I",
        event = "campaign_create_backend_check",
        fields = linkedMapOf(
          "projectId" to FirebaseConfig.PROJECT_ID,
          "collection" to "/$COLLECTION_CAMPAIGNS",
          "campaignId" to cleanCampaignId,
          "isCloudModeActive" to isCloudModeActive,
          "hasFirestoreBackend" to (backend != null),
          "isAutomatic" to isAutomatic,
          "status" to campaign.status.key,
          "semesterCount" to campaign.targetSemesters.size
        )
      )
      if (backend != null) {
        val authUid = authUidProvider()
        if (authUid.isNullOrBlank() || authUid != actor.id) {
          val diag = classifyCampaignFirestoreError(
            code = FirebaseFirestoreException.Code.UNAUTHENTICATED,
            hasAuthUser = !authUid.isNullOrBlank(),
            authMatchesProfile = authUid == actor.id,
            isActiveAdmin = true,
            operation = "create"
          )
          Log.w(TAG, diag.logMessage)
          return@withCampaignMutex Result.failure(SecurityException(diag.userFacingMessage))
        }

        // Fast local deduplication ONLY when already confirmed ACCEPTED_BY_FCM
        val cached = _campaigns.value.firstOrNull { it.id == cleanCampaignId }
        if (cached?.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
          Log.i(TAG, "Deduplicated campaign $cleanCampaignId (already ACCEPTED_BY_FCM in local cache).")
          return@withCampaignMutex Result.success(null)
        }

        var tokenRetried = false
        var stage = "check"
        while (true) {
          try {
            stage = "check"
            val existingCampaign = withTimeout(campaignReadTimeoutMs) {
              backend.getServerCampaign(cleanCampaignId)
            }
            if (existingCampaign != null) {
              upsertCampaignInState(mergeWithLocalDiagnostics(existingCampaign))
              when (existingCampaign.status) {
                NotificationCampaignStatus.ACCEPTED_BY_FCM -> {
                  Log.i(TAG, "Deduplicated campaign $cleanCampaignId (already ACCEPTED_BY_FCM in Firestore).")
                  localDispatchDiagnostics.remove(cleanCampaignId)
                  clearAutoNotificationFailure(cleanCampaignId)
                  return@withCampaignMutex Result.success(null)
                }
                NotificationCampaignStatus.PROCESSING -> {
                  val elapsedMs = (nowMillisProvider() - existingCampaign.updatedAtMillis).coerceAtLeast(0L)
                  if (elapsedMs < PROCESSING_STALE_MS) {
                    Log.i(
                      TAG,
                      "Deduplicated campaign $cleanCampaignId (currently PROCESSING on server, ${elapsedMs / 1000}s < 90s)."
                    )
                    return@withCampaignMutex Result.success(null)
                  }
                  Log.w(TAG, "Campaign $cleanCampaignId is stale PROCESSING (${elapsedMs / 1000}s >= 90s); dispatching recovery retry.")
                  stage = "retry"
                  val retried = retryExistingCloudCampaignSuspend(backend, existingCampaign)
                  return@withCampaignMutex Result.success(retried)
                }
                NotificationCampaignStatus.QUEUED,
                NotificationCampaignStatus.FAILED,
                NotificationCampaignStatus.PARTIAL_FAILURE,
                NotificationCampaignStatus.BACKEND_NOT_CONFIGURED -> {
                  Log.i(
                    TAG,
                    "Existing campaign $cleanCampaignId has status ${existingCampaign.status.key}; retrying dispatch safely."
                  )
                  stage = "retry"
                  val retried = retryExistingCloudCampaignSuspend(backend, existingCampaign)
                  return@withCampaignMutex Result.success(retried)
                }
                NotificationCampaignStatus.DELETING -> {
                  cancelPendingCampaignAutomation(cleanCampaignId)
                  Log.i(TAG, "Skipping dispatch for campaign $cleanCampaignId (currently DELETING).")
                  return@withCampaignMutex Result.failure(
                    IllegalStateException("Campaign is currently being deleted and cannot be dispatched.")
                  )
                }
              }
            }

            stage = "create"
            var confirmedCampaign = campaign
            try {
              logCampaignDiagnostic(
                level = "I",
                event = "campaign_set_start",
                fields = linkedMapOf(
                  "projectId" to FirebaseConfig.PROJECT_ID,
                  "collection" to "/$COLLECTION_CAMPAIGNS",
                  "campaignId" to cleanCampaignId,
                  "status" to campaign.status.key,
                  "isAutomatic" to campaign.isAutomatic,
                  "hasActionUrl" to !campaign.actionUrl.isNullOrBlank()
                )
              )
              withTimeout(campaignWriteTimeoutMs) {
                backend.setCampaign(cleanCampaignId, buildCampaignCreateMap(campaign))
              }
              logCampaignDiagnostic(
                level = "I",
                event = "campaign_set_success",
                fields = linkedMapOf(
                  "projectId" to FirebaseConfig.PROJECT_ID,
                  "collection" to "/$COLLECTION_CAMPAIGNS",
                  "campaignId" to cleanCampaignId
                )
              )
              stage = "verify"
              val verifiedOnServer = withTimeout(campaignReadTimeoutMs) {
                backend.getServerCampaign(cleanCampaignId)
              }
              val matchesId = verifiedOnServer != null && verifiedOnServer.id == cleanCampaignId
              logCampaignDiagnostic(
                level = if (matchesId) "I" else "E",
                event = "campaign_verify_result",
                fields = linkedMapOf(
                  "projectId" to FirebaseConfig.PROJECT_ID,
                  "collection" to "/$COLLECTION_CAMPAIGNS",
                  "campaignId" to cleanCampaignId,
                  "found" to (verifiedOnServer != null),
                  "returnedId" to (verifiedOnServer?.id ?: "null"),
                  "status" to (verifiedOnServer?.status?.key ?: "null"),
                  "matchesId" to matchesId
                )
              )
              if (!matchesId) {
                val msg = "Campaign write returned but /$COLLECTION_CAMPAIGNS/$cleanCampaignId was not confirmed on Source.SERVER (project=${FirebaseConfig.PROJECT_ID}, returnedId=${verifiedOnServer?.id ?: "null"}). Aborting push dispatch to prevent HTTP 404."
                Log.e(TAG, msg)
                return@withCampaignMutex Result.failure(IllegalStateException(msg))
              }
              confirmedCampaign = verifiedOnServer!!
            } catch (ce: TimeoutCancellationException) {
              Log.w(TAG, "Timed out creating/verifying campaign $cleanCampaignId after ${stage}; checking server state.")
              val landed = runCatching {
                withTimeout(campaignReadTimeoutMs) {
                  backend.getServerCampaign(cleanCampaignId)
                }
              }.getOrNull()
              val landedMatchesId = landed != null && landed.id == cleanCampaignId
              logCampaignDiagnostic(
                level = if (landedMatchesId) "W" else "E",
                event = "campaign_create_timeout",
                fields = linkedMapOf(
                  "projectId" to FirebaseConfig.PROJECT_ID,
                  "collection" to "/$COLLECTION_CAMPAIGNS",
                  "campaignId" to cleanCampaignId,
                  "stage" to stage,
                  "landedFound" to (landed != null),
                  "landedId" to (landed?.id ?: "null"),
                  "landedStatus" to (landed?.status?.key ?: "null")
                ),
                throwable = ce
              )
              if (landedMatchesId) {
                Log.i(TAG, "Server check confirmed campaign $cleanCampaignId exists on /$COLLECTION_CAMPAIGNS despite timeout.")
                confirmedCampaign = landed!!
              } else {
                val msg = "[TIMEOUT] Timed out saving notification campaign to Cloud Firestore before the server confirmed creation. Check your connection and tap Retry."
                Log.e(TAG, msg, ce)
                return@withCampaignMutex Result.failure(Exception(msg, ce))
              }
            }

            if (confirmedCampaign.isAutomatic) {
              enrollDurableAutoCampaign(cleanCampaignId)
            }
            synchronized(confirmedServerCampaignsById) {
              confirmedServerCampaignsById[confirmedCampaign.id] = confirmedCampaign
            }
            upsertCampaignInState(confirmedCampaign)
            Log.i(
              TAG,
              "Confirmed campaign saved on Source.SERVER before dispatch " +
                "(project=${FirebaseConfig.PROJECT_ID}, collection=/$COLLECTION_CAMPAIGNS, campaignId=${confirmedCampaign.id}, status=${confirmedCampaign.status.key})."
            )

            // Dispatch via trusted free-tier backend Worker (never embeds FCM credentials in Android)
            val dispatched = dispatchToBackendAndUpdateLocal(confirmedCampaign, isRetry = false)
            return@withCampaignMutex Result.success(dispatched)
          } catch (ce: TimeoutCancellationException) {
            val action = when (stage) {
              "check" -> "checking existing notification campaign status"
              "retry" -> "updating notification campaign status for retry"
              else -> "saving notification campaign"
            }
            val msg = "[TIMEOUT] Timed out while $action in Cloud Firestore. Check your internet connection and tap Retry."
            logCampaignDiagnostic(
              level = "E",
              event = "campaign_create_timeout",
              fields = linkedMapOf(
                "projectId" to FirebaseConfig.PROJECT_ID,
                "collection" to "/$COLLECTION_CAMPAIGNS",
                "campaignId" to cleanCampaignId,
                "stage" to stage,
                "landedFound" to false,
                "landedId" to "null",
                "landedStatus" to "null"
              ),
              throwable = ce
            )
            return@withCampaignMutex Result.failure(Exception(msg, ce))
          } catch (ce: CancellationException) {
            throw ce
          } catch (fse: FirebaseFirestoreException) {
            logCampaignDiagnostic(
              level = "E",
              event = "campaign_create_firestore_error",
              fields = linkedMapOf(
                "projectId" to FirebaseConfig.PROJECT_ID,
                "collection" to "/$COLLECTION_CAMPAIGNS",
                "campaignId" to cleanCampaignId,
                "stage" to stage,
                "exceptionClass" to fse::class.java.simpleName,
                "errorCode" to fse.code.name,
                "message" to fse.message
              ),
              throwable = fse
            )
            if (isAuthOrPermissionError(fse) && !tokenRetried) {
              tokenRetried = true
              if (backend.refreshAuthToken()) {
                Log.i(TAG, "Refreshed Firebase ID token after ${fse.code.name}; retrying campaign $stage for $cleanCampaignId")
                continue
              }
            }
            val currentAuthUid = authUidProvider()
            val diag = classifyCampaignFirestoreError(
              code = fse.code,
              hasAuthUser = !currentAuthUid.isNullOrBlank(),
              authMatchesProfile = currentAuthUid == actor.id,
              isActiveAdmin = true,
              operation = if (stage == "retry") "retry" else "create"
            )
            Log.e(TAG, "${diag.logMessage} | campaignId=$cleanCampaignId | cause=${sanitizeCampaignDiagnosticMessage(fse.message)}", fse)
            return@withCampaignMutex Result.failure(Exception(diag.userFacingMessage, fse))
          } catch (e: Exception) {
            logCampaignDiagnostic(
              level = "E",
              event = "campaign_create_exception",
              fields = linkedMapOf(
                "projectId" to FirebaseConfig.PROJECT_ID,
                "collection" to "/$COLLECTION_CAMPAIGNS",
                "campaignId" to cleanCampaignId,
                "stage" to stage,
                "exceptionClass" to e::class.java.simpleName,
                "message" to e.message
              ),
              throwable = e
            )
            return@withCampaignMutex Result.failure(e)
          }
        }
      }

      if (isCloudModeActive) {
        val msg = "Cloud Firestore is unavailable for project ${FirebaseConfig.PROJECT_ID}; campaign \"$cleanCampaignId\" was NOT saved in /$COLLECTION_CAMPAIGNS and push dispatch was aborted."
        Log.e(TAG, msg)
        return@withCampaignMutex Result.failure(IllegalStateException(msg))
      }

      // Local test mode: inspect existing campaign state cleanly
      val existingLocal = _campaigns.value.firstOrNull { it.id == cleanCampaignId }
      if (existingLocal != null) {
        when (existingLocal.status) {
          NotificationCampaignStatus.ACCEPTED_BY_FCM -> {
            Log.i(TAG, "Deduplicated local campaign $cleanCampaignId (already ACCEPTED_BY_FCM).")
            localDispatchDiagnostics.remove(cleanCampaignId)
            clearAutoNotificationFailure(cleanCampaignId)
            return@withCampaignMutex Result.success(null)
          }
          NotificationCampaignStatus.PROCESSING -> {
            val elapsedMs = (nowMillisProvider() - existingLocal.updatedAtMillis).coerceAtLeast(0L)
            if (elapsedMs < PROCESSING_STALE_MS) {
              Log.i(TAG, "Deduplicated local campaign $cleanCampaignId (currently PROCESSING, ${elapsedMs / 1000}s < 90s).")
              return@withCampaignMutex Result.success(null)
            }
            Log.w(TAG, "Local campaign $cleanCampaignId is stale PROCESSING (${elapsedMs / 1000}s >= 90s); recovering.")
          }
          NotificationCampaignStatus.QUEUED,
          NotificationCampaignStatus.FAILED,
          NotificationCampaignStatus.PARTIAL_FAILURE,
          NotificationCampaignStatus.BACKEND_NOT_CONFIGURED -> {
            Log.i(TAG, "Retrying existing local campaign $cleanCampaignId (${existingLocal.status.key}).")
          }
          NotificationCampaignStatus.DELETING -> {
            cancelPendingCampaignAutomation(cleanCampaignId)
            Log.i(TAG, "Skipping local dispatch for campaign $cleanCampaignId (currently DELETING).")
            return@withCampaignMutex Result.failure(
              IllegalStateException("Campaign is currently being deleted and cannot be dispatched.")
            )
          }
        }
        val retriedLocal = executeLocalCampaignDispatch(existingLocal, isRetry = true)
        upsertCampaignInState(retriedLocal)
        return@withCampaignMutex Result.success(retriedLocal)
      }

      if (campaign.isAutomatic) {
        enrollDurableAutoCampaign(cleanCampaignId)
      }
      val processedLocal = executeLocalCampaignDispatch(campaign, isRetry = false)
      upsertCampaignInState(processedLocal)
      Result.success(processedLocal)
    }
  }

  private suspend fun retryExistingCloudCampaignSuspend(
    backend: FirestoreCampaignBackend,
    remoteExisting: NotificationCampaign
  ): NotificationCampaign {
    if (remoteExisting.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
      localDispatchDiagnostics.remove(remoteExisting.id)
      clearAutoNotificationFailure(remoteExisting.id)
      upsertCampaignInState(remoteExisting)
      return remoteExisting
    }

    // Firestore rules (isValidNotificationCampaignRetryUpdate) only permit client status reset to QUEUED
    // when remote status is FAILED, PARTIAL_FAILURE, or BACKEND_NOT_CONFIGURED.
    // If remote status is already QUEUED (or stale PROCESSING >= 90s), dispatch directly to the Worker
    // without violating firestore.rules.
    val needsFirestoreStatusReset = remoteExisting.status == NotificationCampaignStatus.FAILED ||
      remoteExisting.status == NotificationCampaignStatus.PARTIAL_FAILURE ||
      remoteExisting.status == NotificationCampaignStatus.BACKEND_NOT_CONFIGURED

    val readyCampaign = if (needsFirestoreStatusReset) {
      val updates = mapOf(
        "status" to NotificationCampaignStatus.QUEUED.key,
        "updatedAt" to FieldValue.serverTimestamp()
      )
      var tokenRetried = false
      while (true) {
        try {
          withTimeout(campaignWriteTimeoutMs) {
            backend.updateCampaignStatus(remoteExisting.id, updates)
          }
          break
        } catch (fse: FirebaseFirestoreException) {
          if (isAuthOrPermissionError(fse) && !tokenRetried) {
            tokenRetried = true
            if (backend.refreshAuthToken()) {
              Log.i(TAG, "Refreshed Firebase ID token after ${fse.code.name}; retrying campaign status reset for ${remoteExisting.id}")
              continue
            }
          }
          throw fse
        }
      }
      localDispatchDiagnostics.remove(remoteExisting.id)
      remoteExisting.copy(
        status = NotificationCampaignStatus.QUEUED,
        updatedAtMillis = nowMillisProvider()
      )
    } else {
      remoteExisting
    }

    val endpointHost = runCatching {
      java.net.URI(FirebaseConfig.PUSH_NOTIFICATION_DISPATCH_ENDPOINT).host
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unconfigured"
    logCampaignDiagnostic(
      level = "I",
      event = "campaign_retry_dispatch_start",
      fields = linkedMapOf(
        "projectId" to FirebaseConfig.PROJECT_ID,
        "collection" to "/$COLLECTION_CAMPAIGNS",
        "campaignId" to remoteExisting.id,
        "sentCampaignId" to readyCampaign.id,
        "status" to readyCampaign.status.key,
        "attemptCount" to readyCampaign.attemptCount,
        "needsStatusReset" to needsFirestoreStatusReset,
        "endpointHost" to endpointHost
      )
    )
    return dispatchToBackendAndUpdateLocal(readyCampaign, isRetry = true)
  }

  /**
   * Cancels all client-side retry, continuation, and auto-recovery state for [campaignId].
   */
  internal fun cancelPendingCampaignAutomation(campaignId: String) {
    val cleanId = campaignId.trim()
    if (cleanId.isEmpty()) return
    continuationScheduler.cancelContinuation(cleanId)
    unenrollDurableAutoCampaign(cleanId)
    pendingAutoNotificationRequests.remove(cleanId)
    localDispatchDiagnostics.remove(cleanId)
    clearAutoNotificationFailure(cleanId)
  }

  /**
   * Deletes a notification campaign as a verified active Administrator.
   *
   * Safety rules:
   * - Strictly rejects ALL `PROCESSING` campaigns (active and stale >= 90s).
   * - Cancels pending WorkManager continuations and auto-recovery before invoking the Worker.
   * - Always delegates deletion in cloud mode to the Worker `POST /delete-campaign` endpoint,
   *   which enforces server-side admin verification and runs an exact-`campaignId` collectionGroup
   *   inbox query before deleting any campaign document (never trusting campaign counters).
   * - Resumes across multiple bounded batch invocations and reports cumulative progress.
   */
  suspend fun deleteCampaignSuspend(
    campaignId: String,
    maxBatches: Int = 25,
    onProgress: ((deletedInboxCount: Int) -> Unit)? = null
  ): Result<PushCampaignDeleteResult.Deleted> {
    val actor = currentUserProvider()
    if (actor == null || actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Only verified active administrators can delete notification campaigns."))
    }

    val cleanCampaignId = campaignId.trim()
    if (!Regex("^[a-zA-Z0-9_-]{3,128}$").matches(cleanCampaignId)) {
      return Result.failure(IllegalArgumentException("Invalid campaign ID."))
    }

    return withCampaignMutex(cleanCampaignId) {
      val localCampaign = _campaigns.value.firstOrNull { it.id == cleanCampaignId }
      if (localCampaign?.status == NotificationCampaignStatus.PROCESSING) {
        return@withCampaignMutex Result.failure(
          IllegalStateException("Campaign is currently PROCESSING and cannot be deleted. Wait for completion or recover stale processing first.")
        )
      }

      // Always cancel local retries and auto-recovery before attempting deletion.
      cancelPendingCampaignAutomation(cleanCampaignId)

      if (!isCloudModeActive) {
        var removedInbox = 0
        synchronized(localInboxByUid) {
          localInboxByUid.forEach { (_, inbox) ->
            if (inbox.remove(cleanCampaignId) != null) {
              removedInbox += 1
            } else {
              val matchingKeys = inbox.filterValues { it.campaignId == cleanCampaignId }.keys.toList()
              matchingKeys.forEach { key ->
                if (inbox.remove(key) != null) removedInbox += 1
              }
            }
          }
        }
        onProgress?.invoke(removedInbox)
        _userNotifications.update { list -> list.filterNot { it.campaignId == cleanCampaignId } }
        _campaigns.update { list -> list.filterNot { it.id == cleanCampaignId } }
        return@withCampaignMutex Result.success(
          PushCampaignDeleteResult.Deleted(
            campaignId = cleanCampaignId,
            deletedInboxCount = removedInbox,
            batchesExecuted = if (removedInbox > 0) 1 else 0,
            message = if (removedInbox > 0) {
              "Deleted campaign and $removedInbox recipient inbox notification(s)."
            } else {
              "Deleted campaign from history."
            }
          )
        )
      }

      val authUid = authUidProvider()
      if (authUid.isNullOrBlank() || authUid != actor.id) {
        return@withCampaignMutex Result.failure(
          SecurityException("Administrator authentication session does not match active profile.")
        )
      }

      var tokenRetried = false
      var latestDeletedCount = localCampaign?.deleteDeletedCount ?: 0
      var totalBatches = 0

      // Mark locally as DELETING while server batches run so Retry/Auto-recovery stay locked out
      _campaigns.update { list ->
        list.map { item ->
          if (item.id == cleanCampaignId) {
            item.copy(status = NotificationCampaignStatus.DELETING, deleteLastError = null)
          } else {
            item
          }
        }
      }

      for (step in 0 until maxBatches.coerceAtLeast(1)) {
        val idToken = fetchDispatchIdToken(cleanCampaignId, forceRefresh = tokenRetried)
        if (idToken.isNullOrBlank()) {
          val msg = "Missing Administrator Firebase ID token for campaign deletion."
          _campaigns.update { list ->
            list.map { if (it.id == cleanCampaignId) it.copy(deleteLastError = msg) else it }
          }
          return@withCampaignMutex Result.failure(IllegalStateException(msg))
        }

        when (val result = dispatcher.deleteCampaign(cleanCampaignId, idToken)) {
          is PushCampaignDeleteResult.Deleted -> {
            latestDeletedCount = maxOf(latestDeletedCount, result.deletedInboxCount)
            onProgress?.invoke(latestDeletedCount)
            cancelPendingCampaignAutomation(cleanCampaignId)
            _campaigns.update { list -> list.filterNot { it.id == cleanCampaignId } }
            return@withCampaignMutex Result.success(
              result.copy(
                deletedInboxCount = latestDeletedCount,
                batchesExecuted = maxOf(totalBatches + result.batchesExecuted, result.batchesExecuted)
              )
            )
          }

          is PushCampaignDeleteResult.InProgress -> {
            latestDeletedCount = maxOf(latestDeletedCount, result.deletedInboxCount)
            totalBatches += result.batchesExecuted
            onProgress?.invoke(latestDeletedCount)
            _campaigns.update { list ->
              list.map { item ->
                if (item.id == cleanCampaignId) {
                  item.copy(
                    status = NotificationCampaignStatus.DELETING,
                    deleteDeletedCount = latestDeletedCount,
                    deleteLastError = null
                  )
                } else {
                  item
                }
              }
            }
            if (step == maxBatches.coerceAtLeast(1) - 1) {
              val msg = "Delete paused after $latestDeletedCount inbox item(s). Tap Resume Delete to finish."
              _campaigns.update { list ->
                list.map { if (it.id == cleanCampaignId) it.copy(deleteLastError = msg) else it }
              }
              return@withCampaignMutex Result.failure(IllegalStateException(msg))
            }
          }

          is PushCampaignDeleteResult.Failed -> {
            if (result.httpStatusCode == 401 && !tokenRetried) {
              tokenRetried = true
              continue
            }
            val updatedCount = result.deletedInboxCount?.let { maxOf(latestDeletedCount, it) } ?: latestDeletedCount
            latestDeletedCount = updatedCount
            if (result.deletedInboxCount != null) {
              onProgress?.invoke(latestDeletedCount)
            }
            // Restore previous local status only if server rejected BEFORE entering DELETING (e.g. 409 PROCESSING)
            val revertStatus = if (result.inDeletingState || result.deletedInboxCount != null) {
              NotificationCampaignStatus.DELETING
            } else {
              localCampaign?.status ?: NotificationCampaignStatus.DELETING
            }
            _campaigns.update { list ->
              list.map { item ->
                if (item.id == cleanCampaignId) {
                  item.copy(
                    status = revertStatus,
                    deleteDeletedCount = latestDeletedCount,
                    deleteLastError = result.errorMessage
                  )
                } else {
                  item
                }
              }
            }
            return@withCampaignMutex Result.failure(IllegalStateException(result.errorMessage))
          }
        }
      }

      Result.failure(IllegalStateException("Delete paused after $latestDeletedCount inbox item(s). Tap Resume Delete to finish."))
    }
  }

  suspend fun retryCampaignSuspend(campaignId: String): Result<NotificationCampaign> {
    val actor = currentUserProvider()
      ?: return Result.failure(SecurityException("Authentication required to retry notification campaigns."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active administrators can retry notification campaigns."))
    }

    val cleanCampaignId = campaignId.trim()
    if (!Regex("^[A-Za-z0-9_-]{3,128}$").matches(cleanCampaignId)) {
      return Result.failure(IllegalArgumentException("Invalid campaign ID \"$cleanCampaignId\"."))
    }

    return withCampaignMutex(cleanCampaignId) {
      if (_campaigns.value.firstOrNull { it.id == cleanCampaignId }?.status == NotificationCampaignStatus.DELETING) {
        return@withCampaignMutex Result.failure(
          IllegalStateException("Campaign is being deleted and cannot be retried.")
        )
      }
      val backend = resolveCampaignBackend()
      logCampaignDiagnostic(
        level = if (isCloudModeActive && backend == null) "E" else "I",
        event = "campaign_retry_start",
        fields = linkedMapOf(
          "projectId" to FirebaseConfig.PROJECT_ID,
          "collection" to "/$COLLECTION_CAMPAIGNS",
          "campaignId" to cleanCampaignId,
          "isCloudModeActive" to isCloudModeActive,
          "hasFirestoreBackend" to (backend != null)
        )
      )
      if (backend != null) {
        val authUid = authUidProvider()
        if (authUid.isNullOrBlank() || authUid != actor.id) {
          val diag = classifyCampaignFirestoreError(
            code = FirebaseFirestoreException.Code.UNAUTHENTICATED,
            hasAuthUser = !authUid.isNullOrBlank(),
            authMatchesProfile = authUid == actor.id,
            isActiveAdmin = true,
            operation = "retry"
          )
          Log.w(TAG, diag.logMessage)
          return@withCampaignMutex Result.failure(SecurityException(diag.userFacingMessage))
        }

        var tokenRetried = false
        var stage = "check"
        while (true) {
          try {
            stage = "check"
            val remoteExisting = withTimeout(campaignReadTimeoutMs) {
              backend.getServerCampaign(cleanCampaignId)
            }
            val matchesId = remoteExisting != null && remoteExisting.id == cleanCampaignId
            logCampaignDiagnostic(
              level = if (matchesId) "I" else "E",
              event = "campaign_retry_server_check",
              fields = linkedMapOf(
                "projectId" to FirebaseConfig.PROJECT_ID,
                "collection" to "/$COLLECTION_CAMPAIGNS",
                "campaignId" to cleanCampaignId,
                "found" to (remoteExisting != null),
                "returnedId" to (remoteExisting?.id ?: "null"),
                "status" to (remoteExisting?.status?.key ?: "null"),
                "attemptCount" to (remoteExisting?.attemptCount ?: -1),
                "matchesId" to matchesId
              )
            )
            if (remoteExisting == null) {
              return@withCampaignMutex Result.failure(
                IllegalArgumentException("Campaign $cleanCampaignId not found in Cloud Firestore.")
              )
            }
            if (!matchesId) {
              return@withCampaignMutex Result.failure(
                IllegalStateException(
                  "Campaign ID mismatch on Source.SERVER lookup (requested=$cleanCampaignId, returned=${remoteExisting.id}, project=${FirebaseConfig.PROJECT_ID}). Dispatch aborted."
                )
              )
            }

            upsertCampaignInState(mergeWithLocalDiagnostics(remoteExisting))

            if (remoteExisting.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
              Log.i(TAG, "Retry skipped for campaign $cleanCampaignId: already ACCEPTED_BY_FCM on server.")
              localDispatchDiagnostics.remove(cleanCampaignId)
              clearAutoNotificationFailure(cleanCampaignId)
              return@withCampaignMutex Result.success(remoteExisting)
            }
            if (remoteExisting.status == NotificationCampaignStatus.PROCESSING) {
              val elapsedMs = (nowMillisProvider() - remoteExisting.updatedAtMillis).coerceAtLeast(0L)
              if (elapsedMs < PROCESSING_STALE_MS) {
                return@withCampaignMutex Result.failure(
                  IllegalStateException(
                    "Campaign is currently Processing on the server (${elapsedMs / 1000}s elapsed < 90s). Please wait before retrying."
                  )
                )
              }
              Log.w(
                TAG,
                "Campaign $cleanCampaignId is stale PROCESSING (${elapsedMs / 1000}s >= 90s); allowing safe Worker recovery dispatch."
              )
            }

            stage = "dispatch"
            val dispatched = retryExistingCloudCampaignSuspend(backend, remoteExisting)
            syncFailureStateAfterManualRetry(dispatched)
            return@withCampaignMutex Result.success(dispatched)
          } catch (ce: TimeoutCancellationException) {
            val msg = "[TIMEOUT] Timed out retrying notification campaign in Cloud Firestore. Check your internet connection and tap Retry."
            logCampaignDiagnostic(
              level = "E",
              event = "campaign_retry_timeout",
              fields = linkedMapOf(
                "projectId" to FirebaseConfig.PROJECT_ID,
                "collection" to "/$COLLECTION_CAMPAIGNS",
                "campaignId" to cleanCampaignId,
                "stage" to stage
              ),
              throwable = ce
            )
            return@withCampaignMutex Result.failure(Exception(msg, ce))
          } catch (ce: CancellationException) {
            throw ce
          } catch (fse: FirebaseFirestoreException) {
            logCampaignDiagnostic(
              level = "E",
              event = "campaign_retry_firestore_error",
              fields = linkedMapOf(
                "projectId" to FirebaseConfig.PROJECT_ID,
                "collection" to "/$COLLECTION_CAMPAIGNS",
                "campaignId" to cleanCampaignId,
                "stage" to stage,
                "exceptionClass" to fse::class.java.simpleName,
                "errorCode" to fse.code.name,
                "message" to fse.message
              ),
              throwable = fse
            )
            if (isAuthOrPermissionError(fse) && !tokenRetried) {
              tokenRetried = true
              if (backend.refreshAuthToken()) {
                Log.i(TAG, "Refreshed Firebase ID token after ${fse.code.name}; retrying campaign $cleanCampaignId")
                continue
              }
            }
            val currentAuthUid = authUidProvider()
            val diag = classifyCampaignFirestoreError(
              code = fse.code,
              hasAuthUser = !currentAuthUid.isNullOrBlank(),
              authMatchesProfile = currentAuthUid == actor.id,
              isActiveAdmin = true,
              operation = "retry"
            )
            Log.e(TAG, "${diag.logMessage} | campaignId=$cleanCampaignId | cause=${sanitizeCampaignDiagnosticMessage(fse.message)}", fse)
            return@withCampaignMutex Result.failure(Exception(diag.userFacingMessage, fse))
          } catch (e: Exception) {
            Log.e(TAG, "Failed retrying campaign $cleanCampaignId: ${sanitizeCampaignDiagnosticMessage(e.message)}", e)
            return@withCampaignMutex Result.failure(e)
          }
        }
      }

      if (isCloudModeActive) {
        val msg = "Cloud Firestore is unavailable for project ${FirebaseConfig.PROJECT_ID}; cannot verify or retry campaign \"$cleanCampaignId\" in /$COLLECTION_CAMPAIGNS. Dispatch aborted."
        Log.e(TAG, msg)
        return@withCampaignMutex Result.failure(IllegalStateException(msg))
      }

      val existing = _campaigns.value.find { it.id == campaignId }
        ?: return@withCampaignMutex Result.failure(IllegalArgumentException("Campaign $campaignId not found."))
      if (existing.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
        localDispatchDiagnostics.remove(campaignId)
        clearAutoNotificationFailure(campaignId)
        return@withCampaignMutex Result.success(existing)
      }
      if (existing.status == NotificationCampaignStatus.PROCESSING) {
        val elapsedMs = (nowMillisProvider() - existing.updatedAtMillis).coerceAtLeast(0L)
        if (elapsedMs < PROCESSING_STALE_MS) {
          return@withCampaignMutex Result.failure(
            IllegalStateException(
              "Campaign is currently Processing on the server (${elapsedMs / 1000}s elapsed < 90s). Please wait before retrying."
            )
          )
        }
        Log.w(TAG, "Local campaign $campaignId is stale PROCESSING (${elapsedMs / 1000}s >= 90s); recovering safely.")
      } else if (!existing.status.isRetryable) {
        return@withCampaignMutex Result.failure(
          IllegalStateException("Campaign is already in ${existing.status.label} state and does not need retry.")
        )
      }

      val retried = executeLocalCampaignDispatch(existing, isRetry = true)
      upsertCampaignInState(retried)
      syncFailureStateAfterManualRetry(retried)
      Result.success(retried)
    }
  }

  private fun syncFailureStateAfterManualRetry(campaign: NotificationCampaign) {
    when (campaign.status) {
      NotificationCampaignStatus.ACCEPTED_BY_FCM -> {
        clearAutoNotificationFailure(campaign.id)
      }
      NotificationCampaignStatus.FAILED,
      NotificationCampaignStatus.PARTIAL_FAILURE,
      NotificationCampaignStatus.BACKEND_NOT_CONFIGURED -> {
        if (campaign.isAutomatic) {
          recordAutoNotificationFailure(
            campaignId = campaign.id,
            category = campaign.category,
            contentId = campaign.contentId,
            contentTitle = campaign.contentTitle ?: campaign.title,
            status = campaign.status,
            errorMessage = campaign.lastError?.takeIf { it.isNotBlank() }
              ?: "Campaign ended in ${campaign.status.label} state.",
            hasPendingPayloadRetry = false
          )
        }
      }
      NotificationCampaignStatus.PROCESSING -> {
        if (campaign.isAutomatic && !campaign.lastError.isNullOrBlank()) {
          recordAutoNotificationFailure(
            campaignId = campaign.id,
            category = campaign.category,
            contentId = campaign.contentId,
            contentTitle = campaign.contentTitle ?: campaign.title,
            status = campaign.status,
            errorMessage = campaign.lastError,
            hasPendingPayloadRetry = false
          )
        }
      }
      NotificationCampaignStatus.QUEUED -> Unit
      NotificationCampaignStatus.DELETING -> cancelPendingCampaignAutomation(campaign.id)
    }
  }

  suspend fun retryAutoNotificationIssueSuspend(campaignId: String): Result<NotificationCampaign?> {
    val actor = currentUserProvider()
      ?: return Result.failure(SecurityException("Authentication required to retry automatic notifications."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active administrators can retry automatic notifications."))
    }

    val existing = _campaigns.value.firstOrNull { it.id == campaignId }
    if (existing != null) {
      return retryCampaignSuspend(campaignId).map { it }
    }

    val pendingReq = pendingAutoNotificationRequests[campaignId]
      ?: return Result.failure(IllegalArgumentException("No pending notification payload found for $campaignId."))

    return dispatchAutoNotificationWithOutcome(
      campaignId = pendingReq.campaignId,
      category = pendingReq.category,
      contentId = pendingReq.contentId,
      contentTitle = pendingReq.contentTitle,
      emitBlock = pendingReq.emitBlock
    )
  }

  /**
   * Safely retries stranded QUEUED campaigns (and optionally failed automatic campaigns or stale >=90s
   * PROCESSING campaigns) without bypassing firestore.rules or duplicating active/completed sends.
   */
  suspend fun recoverStrandedQueuedCampaignsSuspend(
    includeFailedAutomatic: Boolean = false,
    minQueuedAgeMillis: Long = STRANDED_QUEUED_THRESHOLD_MS
  ): Result<List<NotificationCampaign>> {
    val actor = currentUserProvider()
      ?: return Result.failure(SecurityException("Authentication required to recover notification campaigns."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active administrators can recover notification campaigns."))
    }

    if (isCloudModeActive && !FirebaseConfig.isPushNotificationDispatchConfigured()) {
      return Result.failure(
        IllegalStateException("Push notification Worker endpoint is not configured yet.")
      )
    }

    if (!recoveryRunLock.tryLock()) {
      return Result.success(emptyList())
    }
    _isRecoveringStrandedCampaigns.value = true
    return try {
      val now = nowMillisProvider()
      val backend = resolveCampaignBackend()
      val sourceCampaigns: List<NotificationCampaign> = if (backend != null) {
        val authUid = authUidProvider()
        if (authUid.isNullOrBlank() || authUid != actor.id) {
          val diag = classifyCampaignFirestoreError(
            code = FirebaseFirestoreException.Code.UNAUTHENTICATED,
            hasAuthUser = !authUid.isNullOrBlank(),
            authMatchesProfile = authUid == actor.id,
            isActiveAdmin = true,
            operation = "recover"
          )
          return Result.failure(SecurityException(diag.userFacingMessage))
        }
        var tokenRetried = false
        var parsed: List<NotificationCampaign>
        while (true) {
          try {
            parsed = withTimeout(campaignWriteTimeoutMs) {
              backend.listServerCampaigns(100)
            }
            break
          } catch (fse: FirebaseFirestoreException) {
            if (isAuthOrPermissionError(fse) && !tokenRetried) {
              tokenRetried = true
              if (backend.refreshAuthToken()) {
                Log.i(TAG, "Refreshed Firebase ID token after ${fse.code.name}; retrying stranded campaign recovery query")
                continue
              }
            }
            throw fse
          }
        }
        applyRemoteCampaignSnapshots(parsed)
        parsed
      } else {
        _campaigns.value
      }

      val candidates = sourceCampaigns.filter { raw ->
        if (raw.id in inFlightCampaignIds) return@filter false
        when (raw.status) {
          NotificationCampaignStatus.ACCEPTED_BY_FCM -> false
          NotificationCampaignStatus.PROCESSING -> {
            val elapsedMs = (now - raw.updatedAtMillis).coerceAtLeast(0L)
            elapsedMs >= PROCESSING_STALE_MS
          }
          NotificationCampaignStatus.QUEUED -> {
            val hasLocalFailure = localDispatchDiagnostics.containsKey(raw.id)
            val ageMs = (now - raw.updatedAtMillis).coerceAtLeast(0L)
            hasLocalFailure || ageMs >= minQueuedAgeMillis
          }
          NotificationCampaignStatus.FAILED,
          NotificationCampaignStatus.PARTIAL_FAILURE,
          NotificationCampaignStatus.BACKEND_NOT_CONFIGURED -> {
            raw.hasMoreRecipients || (includeFailedAutomatic && raw.isAutomatic)
          }
          NotificationCampaignStatus.DELETING -> false
        }
      }

      val recovered = mutableListOf<NotificationCampaign>()
      for (candidate in candidates) {
        val res = retryCampaignSuspend(candidate.id)
        if (res.isSuccess) {
          recovered += res.getOrThrow()
        }
      }

      if (includeFailedAutomatic) {
        val pendingIds = pendingAutoNotificationRequests.keys.toList()
          .filter { id -> sourceCampaigns.none { it.id == id } }
        for (pendingId in pendingIds) {
          val res = retryAutoNotificationIssueSuspend(pendingId)
          val camp = res.getOrNull()
          if (camp != null) {
            recovered += camp
          }
        }
      }

      Result.success(recovered)
    } catch (ce: TimeoutCancellationException) {
      val msg = "[TIMEOUT] Timed out loading notification campaigns from Cloud Firestore during recovery. Check your internet connection and tap Retry."
      Log.e(TAG, msg, ce)
      Result.failure(Exception(msg, ce))
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      Log.e(TAG, "Failed recovering stranded QUEUED campaigns: ${e.message}", e)
      Result.failure(e)
    } finally {
      _isRecoveringStrandedCampaigns.value = false
      recoveryRunLock.unlock()
    }
  }

  internal fun upsertLocalCampaignForTesting(campaign: NotificationCampaign) {
    if (isCloudModeActive) return
    upsertCampaignInState(campaign)
  }

  private fun verifyActiveAdminSessionForDispatch(): String? {
    val actor = currentUserProvider()
      ?: return "Administrator signed out; push campaign dispatch stopped safely."
    if (!actor.isActive || actor.role != UserRole.ADMIN) {
      return "Active verified Administrator authorization required to dispatch push notifications."
    }
    if (isCloudModeActive) {
      val authUid = authUidProvider()
      if (authUid.isNullOrBlank() || authUid != actor.id) {
        return "Firebase Authentication session missing or expired; sign in again as Admin to continue."
      }
    }
    return null
  }

  private suspend fun fetchDispatchIdToken(campaignId: String, forceRefresh: Boolean): String? {
    val customProvider = idTokenProvider
    if (customProvider != null) {
      return try {
        withTimeout(dispatchIdTokenTimeoutMs) {
          customProvider(forceRefresh)?.takeIf { it.isNotBlank() }
        }
      } catch (ce: TimeoutCancellationException) {
        Log.w(TAG, "Timed out fetching custom ID token for campaign $campaignId after ${dispatchIdTokenTimeoutMs}ms")
        null
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        Log.w(TAG, "Custom ID token provider failed for campaign $campaignId: ${e.message}")
        null
      }
    }
    if (!isCloudModeActive) {
      return "local-test-token"
    }
    return try {
      withTimeout(dispatchIdTokenTimeoutMs) {
        FirebaseConfig.auth?.currentUser?.getIdToken(forceRefresh)?.awaitResult()?.token
          ?.takeIf { it.isNotBlank() }
      }
    } catch (ce: TimeoutCancellationException) {
      Log.w(TAG, "Timed out fetching Firebase ID token for campaign $campaignId after ${dispatchIdTokenTimeoutMs}ms")
      null
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      Log.w(TAG, "Failed fetching Firebase ID token for campaign $campaignId: ${e.message}")
      null
    }
  }

  private fun isAuthRequiredOnDispatch(): Boolean = isCloudModeActive || idTokenProvider != null

  private suspend fun fetchAuthoritativeCampaignState(campaignId: String): NotificationCampaign? {
    val customProvider = campaignServerStateProvider
    if (customProvider != null) {
      return try {
        customProvider(campaignId)
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Exception) {
        null
      }
    }
    return cloudFirestore?.let { fs ->
      try {
        withTimeoutOrNull(4_000L) {
          fs.collection(COLLECTION_CAMPAIGNS).document(campaignId).get(Source.SERVER).awaitResult()
        }?.let { parseCampaign(it) }
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Exception) {
        null
      }
    }
  }

  private suspend fun dispatchToBackendAndUpdateLocal(
    campaign: NotificationCampaign,
    isRetry: Boolean
  ): NotificationCampaign {
    var currentCampaign = campaign
    var nextIsRetry = isRetry
    var completedBatches = 0
    var http202Polls = 0
    var transientMidBatchErrors = 0
    var midContinuationNetworkRetries = 0
    var firstAttemptTransientRetries = 0
    var hasScheduledBackup = false
    var currentToken: String? = null
    val isEnrolledAutoFirstAttempt = currentCampaign.isAutomatic &&
      currentCampaign.id in durableAutoEnrolledCampaignIds

    while (true) {
      currentCoroutineContext().ensureActive()

      val sessionError = verifyActiveAdminSessionForDispatch()
      if (sessionError != null) {
        Log.w(TAG, "Halting dispatch/continuation for ${currentCampaign.id}: $sessionError")
        continuationScheduler.cancelContinuation(currentCampaign.id)
        val now = nowMillisProvider()
        localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
          campaignId = currentCampaign.id,
          status = NotificationCampaignStatus.FAILED,
          lastError = sessionError,
          observedServerAttemptCount = currentCampaign.attemptCount,
          observedServerUpdatedAtMillis = currentCampaign.updatedAtMillis,
          recordedAtMillis = now,
          hasMoreRecipients = currentCampaign.hasMoreRecipients,
          batchCount = currentCampaign.batchCount,
          deliveryOutcome = currentCampaign.deliveryOutcome
        )
        val halted = currentCampaign.copy(
          status = NotificationCampaignStatus.FAILED,
          lastError = sessionError,
          updatedAtMillis = now
        )
        upsertCampaignInState(halted)
        return halted
      }

      if (completedBatches >= maxContinuationBatches) {
        val now = nowMillisProvider()
        val msg = if (currentCampaign.hasMoreRecipients) {
          "Paused after $maxContinuationBatches batches; scheduled WorkManager continuation for remaining recipients."
        } else {
          "Reached maximum batch continuation limit ($maxContinuationBatches)."
        }
        Log.w(TAG, "Campaign ${currentCampaign.id}: $msg")
        if (currentCampaign.hasMoreRecipients) {
          continuationScheduler.scheduleContinuation(
            campaignId = currentCampaign.id,
            initialDelayMs = WORKMANAGER_HANDOFF_DELAY_MS,
            replaceExisting = true
          )
        }
        val cappedStatus = if (currentCampaign.fcmFailedCount > 0) {
          NotificationCampaignStatus.PARTIAL_FAILURE
        } else if (currentCampaign.hasMoreRecipients) {
          NotificationCampaignStatus.QUEUED
        } else {
          currentCampaign.status
        }
        localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
          campaignId = currentCampaign.id,
          status = cappedStatus,
          lastError = msg,
          observedServerAttemptCount = currentCampaign.attemptCount,
          observedServerUpdatedAtMillis = currentCampaign.updatedAtMillis,
          recordedAtMillis = now,
          hasMoreRecipients = currentCampaign.hasMoreRecipients,
          batchCount = currentCampaign.batchCount,
          deliveryOutcome = currentCampaign.deliveryOutcome
        )
        val capped = currentCampaign.copy(
          status = cappedStatus,
          lastError = msg,
          updatedAtMillis = now
        )
        upsertCampaignInState(capped)
        return capped
      }

      if (currentToken == null) {
        currentToken = fetchDispatchIdToken(currentCampaign.id, forceRefresh = false)
          ?: fetchDispatchIdToken(currentCampaign.id, forceRefresh = true)
      }
      if (isAuthRequiredOnDispatch() && currentToken.isNullOrBlank()) {
        val now = nowMillisProvider()
        val msg = "Missing or expired Administrator Firebase ID token; sign in again and tap Retry."
        Log.w(TAG, "Halting dispatch for ${currentCampaign.id}: $msg")
        continuationScheduler.cancelContinuation(currentCampaign.id)
        localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
          campaignId = currentCampaign.id,
          status = NotificationCampaignStatus.FAILED,
          lastError = msg,
          observedServerAttemptCount = currentCampaign.attemptCount,
          observedServerUpdatedAtMillis = currentCampaign.updatedAtMillis,
          recordedAtMillis = now,
          hasMoreRecipients = currentCampaign.hasMoreRecipients,
          batchCount = currentCampaign.batchCount,
          deliveryOutcome = currentCampaign.deliveryOutcome
        )
        val authFailed = currentCampaign.copy(
          status = NotificationCampaignStatus.FAILED,
          lastError = msg,
          updatedAtMillis = now
        )
        upsertCampaignInState(authFailed)
        return authFailed
      }

      Log.i(
        TAG,
        "Invoking push Worker for campaignId=${currentCampaign.id} " +
          "(status=${currentCampaign.status.key}, attempts=${currentCampaign.attemptCount}, isRetry=$nextIsRetry, " +
          "semesters=${currentCampaign.targetSemesters}, endpoint=${FirebaseConfig.PUSH_NOTIFICATION_DISPATCH_ENDPOINT})"
      )
      var result = dispatcher.dispatchCampaign(currentCampaign.id, currentToken, nextIsRetry)

      // If the cached Firebase Auth ID token was rejected with HTTP 401, force-refresh once and retry.
      if (result is PushCampaignDispatchResult.Failed && result.httpStatusCode == 401) {
        val refreshedToken = fetchDispatchIdToken(currentCampaign.id, forceRefresh = true)
        if (!refreshedToken.isNullOrBlank() && refreshedToken != currentToken) {
          currentToken = refreshedToken
          result = dispatcher.dispatchCampaign(currentCampaign.id, refreshedToken, nextIsRetry)
        }
      }

      val now = nowMillisProvider()
      when (val finalResult = result) {
        is PushCampaignDispatchResult.NotConfigured -> {
          Log.w(TAG, "Worker endpoint not configured for campaign ${currentCampaign.id}: ${finalResult.reason}")
          continuationScheduler.cancelContinuation(currentCampaign.id)
          localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
            campaignId = currentCampaign.id,
            status = NotificationCampaignStatus.BACKEND_NOT_CONFIGURED,
            lastError = finalResult.reason,
            observedServerAttemptCount = currentCampaign.attemptCount,
            observedServerUpdatedAtMillis = currentCampaign.updatedAtMillis,
            recordedAtMillis = now
          )
          val updated = currentCampaign.copy(
            status = NotificationCampaignStatus.BACKEND_NOT_CONFIGURED,
            lastError = finalResult.reason,
            updatedAtMillis = now
          )
          upsertCampaignInState(updated)
          return updated
        }

        is PushCampaignDispatchResult.Processed -> {
          val resolvedBatchCount = maxOf(
            currentCampaign.batchCount + if (finalResult.isActiveProcessingDeduplicated) 0 else 1,
            finalResult.batchCount
          )
          val mergedCountsCampaign = currentCampaign.copy(
            status = finalResult.status,
            targetUserCount = maxOf(currentCampaign.targetUserCount, finalResult.targetUserCount),
            inboxWrittenCount = maxOf(currentCampaign.inboxWrittenCount, finalResult.inboxWrittenCount),
            fcmAcceptedCount = maxOf(currentCampaign.fcmAcceptedCount, finalResult.fcmAcceptedCount),
            fcmFailedCount = maxOf(currentCampaign.fcmFailedCount, finalResult.fcmFailedCount),
            invalidTokensCleanedCount = maxOf(currentCampaign.invalidTokensCleanedCount, finalResult.invalidTokensCleanedCount),
            attemptCount = maxOf(
              currentCampaign.attemptCount + if (finalResult.isActiveProcessingDeduplicated) 0 else 1,
              resolvedBatchCount
            ),
            updatedAtMillis = now,
            processedAtMillis = if (finalResult.completed) now else currentCampaign.processedAtMillis,
            deliveryOutcome = finalResult.deliveryOutcome ?: currentCampaign.deliveryOutcome,
            hasMoreRecipients = finalResult.hasMore,
            batchCount = resolvedBatchCount
          )

          // 1. HTTP 202 / PROCESSING is NEVER completion. Poll with bounded backoff, then hand off.
          if (finalResult.isActiveProcessingDeduplicated) {
            http202Polls++
            val processingNote = finalResult.message?.takeIf { it.isNotBlank() }
              ?: "Campaign is currently Processing on server (HTTP 202)."
            val processingState = mergedCountsCampaign.copy(
              status = NotificationCampaignStatus.PROCESSING,
              lastError = processingNote,
              hasMoreRecipients = finalResult.hasMore || currentCampaign.hasMoreRecipients
            )
            upsertCampaignInState(processingState)
            currentCampaign = processingState
            nextIsRetry = true

            if (!hasScheduledBackup) {
              continuationScheduler.scheduleContinuation(
                campaignId = currentCampaign.id,
                initialDelayMs = WORKMANAGER_BACKUP_DELAY_MS,
                replaceExisting = false
              )
              hasScheduledBackup = true
            }

            if (http202Polls < maxHttp202Polls) {
              val backoffMs = 1_000L shl (http202Polls - 1).coerceAtMost(3)
              continuationDelayProvider(backoffMs)
              continue
            }

            Log.i(
              TAG,
              "Campaign ${currentCampaign.id} still PROCESSING after $http202Polls HTTP 202 polls; handing off to WorkManager."
            )
            continuationScheduler.scheduleContinuation(
              campaignId = currentCampaign.id,
              initialDelayMs = WORKMANAGER_HANDOFF_DELAY_MS,
              replaceExisting = true
            )
            val handoffNote = "Campaign is still Processing on server (HTTP 202); scheduled background continuation check."
            localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
              campaignId = currentCampaign.id,
              status = NotificationCampaignStatus.PROCESSING,
              lastError = handoffNote,
              observedServerAttemptCount = processingState.attemptCount,
              observedServerUpdatedAtMillis = now,
              recordedAtMillis = now,
              hasMoreRecipients = processingState.hasMoreRecipients,
              batchCount = processingState.batchCount,
              deliveryOutcome = processingState.deliveryOutcome
            )
            val handedOff = processingState.copy(lastError = handoffNote)
            upsertCampaignInState(handedOff)
            return handedOff
          }

          http202Polls = 0

          // 2. Worker explicitly signaled more batches remain (`hasMore == true`).
          if (finalResult.isBatchContinuationRequired) {
            completedBatches++
            nextIsRetry = true
            val pausedState = mergedCountsCampaign.copy(
              lastError = if (finalResult.isCleanBatchPause) null else finalResult.message,
              deliveryOutcome = finalResult.deliveryOutcome ?: "BATCH_CONTINUATION_REQUIRED",
              hasMoreRecipients = true
            )
            currentCampaign = pausedState
            upsertCampaignInState(pausedState)

            if (!hasScheduledBackup) {
              continuationScheduler.scheduleContinuation(
                campaignId = currentCampaign.id,
                initialDelayMs = WORKMANAGER_BACKUP_DELAY_MS,
                replaceExisting = false
              )
              hasScheduledBackup = true
            }

            if (finalResult.isCleanBatchPause) {
              transientMidBatchErrors = 0
              Log.i(
                TAG,
                "Campaign ${currentCampaign.id} batch #$resolvedBatchCount paused within Worker budget " +
                  "(accepted=${pausedState.fcmAcceptedCount}, inbox=${pausedState.inboxWrittenCount}); continuing next batch."
              )
              continuationDelayProvider(INTER_BATCH_DELAY_MS)
              continue
            } else {
              transientMidBatchErrors++
              if (transientMidBatchErrors < 2) {
                continuationDelayProvider(500L * transientMidBatchErrors)
                continue
              }
              Log.w(
                TAG,
                "Campaign ${currentCampaign.id} encountered repeated mid-batch errors while hasMore=true; handing off to WorkManager."
              )
              continuationScheduler.scheduleContinuation(
                campaignId = currentCampaign.id,
                initialDelayMs = WORKMANAGER_HANDOFF_DELAY_MS,
                replaceExisting = true
              )
              val handoffErr = finalResult.message?.takeIf { it.isNotBlank() }
                ?: "Batch interrupted; scheduled WorkManager continuation."
              localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
                campaignId = currentCampaign.id,
                status = pausedState.status,
                lastError = handoffErr,
                observedServerAttemptCount = pausedState.attemptCount,
                observedServerUpdatedAtMillis = now,
                recordedAtMillis = now,
                hasMoreRecipients = true,
                batchCount = pausedState.batchCount,
                deliveryOutcome = pausedState.deliveryOutcome
              )
              val handedOff = pausedState.copy(lastError = handoffErr)
              upsertCampaignInState(handedOff)
              return handedOff
            }
          }

          // 3. Final batch completed (`hasMore == false` and not PROCESSING).
          continuationScheduler.cancelContinuation(currentCampaign.id)
          val updated = mergedCountsCampaign.copy(
            lastError = if (finalResult.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) null else finalResult.message,
            processedAtMillis = now,
            hasMoreRecipients = false,
            deliveryOutcome = finalResult.deliveryOutcome ?: finalResult.status.key
          )
          if (finalResult.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
            localDispatchDiagnostics.remove(currentCampaign.id)
            clearAutoNotificationFailure(currentCampaign.id)
            unenrollDurableAutoCampaign(currentCampaign.id)
            Log.i(
              TAG,
              "Worker completed campaign ${currentCampaign.id} -> ACCEPTED_BY_FCM " +
                "(batches=${updated.batchCount}, target=${finalResult.targetUserCount}, inbox=${finalResult.inboxWrittenCount}, " +
                "inboxStatus=${finalResult.inboxPersistenceStatus ?: "LEGACY"}, fcmStatus=${finalResult.fcmDeliveryStatus ?: "ACCEPTED_BY_FCM"}, " +
                "accepted=${finalResult.fcmAcceptedCount}, uidSetsAligned=${finalResult.uidSetsAligned})"
            )
          } else {
            val nonAcceptedNote = finalResult.message?.takeIf { it.isNotBlank() }
              ?: if (finalResult.status == NotificationCampaignStatus.QUEUED) {
                "Worker returned QUEUED with hasMore=false; verify Worker revision and tap Retry."
              } else {
                "Campaign ended in ${finalResult.status.label} state."
              }
            localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
              campaignId = currentCampaign.id,
              status = finalResult.status,
              lastError = nonAcceptedNote,
              observedServerAttemptCount = currentCampaign.attemptCount,
              observedServerUpdatedAtMillis = currentCampaign.updatedAtMillis,
              recordedAtMillis = now,
              hasMoreRecipients = false,
              batchCount = updated.batchCount,
              deliveryOutcome = updated.deliveryOutcome
            )
            Log.w(
              TAG,
              "Worker finished campaign ${currentCampaign.id} -> ${finalResult.status.key} " +
                "(inboxStatus=${finalResult.inboxPersistenceStatus ?: "LEGACY"}, fcmStatus=${finalResult.fcmDeliveryStatus ?: "UNKNOWN"}, " +
                "inboxWriteFailed=${finalResult.inboxWriteFailedCount}, inboxUpdateFailed=${finalResult.inboxUpdateFailedCount}): $nonAcceptedNote"
            )
            val updatedWithNote = updated.copy(lastError = nonAcceptedNote)
            upsertCampaignInState(updatedWithNote)
            if (isCloudModeActive && currentUserProvider()?.isActive == true) {
              refreshUserNotifications()
            }
            return updatedWithNote
          }
          upsertCampaignInState(updated)
          if (isCloudModeActive && currentUserProvider()?.isActive == true) {
            refreshUserNotifications()
          }
          return updated
        }

        is PushCampaignDispatchResult.Failed -> {
          val isAuthOrForbiddenFailure = finalResult.httpStatusCode == 401 || finalResult.httpStatusCode == 403
          val isPermanentClientFailure = isAuthOrForbiddenFailure ||
            finalResult.httpStatusCode in PERMANENT_NON_RETRYABLE_HTTP_CODES ||
            !finalResult.retryable
          val isTransientFailure = !isPermanentClientFailure && isTransientFirstAttemptFailure(finalResult)

          if (isPermanentClientFailure) {
            continuationScheduler.cancelContinuation(currentCampaign.id)
          }

          // Reconcile authoritative Firestore status BEFORE retrying uncertain failures so we never
          // duplicate an already-ACCEPTED_BY_FCM send or race against an active < 90s PROCESSING lock.
          val reconciledServer = fetchAuthoritativeCampaignState(currentCampaign.id)

          if (reconciledServer?.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
            continuationScheduler.cancelContinuation(currentCampaign.id)
            localDispatchDiagnostics.remove(currentCampaign.id)
            clearAutoNotificationFailure(currentCampaign.id)
            unenrollDurableAutoCampaign(currentCampaign.id)
            upsertCampaignInState(reconciledServer)
            return reconciledServer
          }

          val isTerminalServerOutcome = reconciledServer?.deliveryOutcome in setOf(
            "NO_ELIGIBLE_RECIPIENTS",
            "NO_ACTIVE_TOKENS"
          )
          val isActiveProcessingOnServer = reconciledServer?.status == NotificationCampaignStatus.PROCESSING &&
            (now - reconciledServer.updatedAtMillis).coerceAtLeast(0L) < PROCESSING_STALE_MS
          val isStaleProcessingOnServer = reconciledServer?.status == NotificationCampaignStatus.PROCESSING &&
            (now - reconciledServer.updatedAtMillis).coerceAtLeast(0L) >= PROCESSING_STALE_MS

          if (isTerminalServerOutcome) {
            continuationScheduler.cancelContinuation(currentCampaign.id)
          }

          if (isTransientFailure && !isActiveProcessingOnServer && !isTerminalServerOutcome) {
            val isMidContinuation = completedBatches > 0 ||
              currentCampaign.hasMoreRecipients ||
              reconciledServer?.hasMoreRecipients == true
            if (isMidContinuation && midContinuationNetworkRetries < maxMidContinuationNetworkRetries) {
              midContinuationNetworkRetries++
              nextIsRetry = true
              val backoffMs = 500L shl (midContinuationNetworkRetries - 1).coerceAtMost(3)
              Log.w(
                TAG,
                "Transient continuation failure for ${currentCampaign.id} [http=${finalResult.httpStatusCode}]; retrying after ${backoffMs}ms."
              )
              continuationDelayProvider(backoffMs)
              continue
            }
            if (!isMidContinuation &&
              !isRetry &&
              isEnrolledAutoFirstAttempt &&
              firstAttemptTransientRetries < maxFirstAttemptTransientRetries
            ) {
              firstAttemptTransientRetries++
              nextIsRetry = true
              val backoffMs = (FIRST_ATTEMPT_RETRY_BASE_DELAY_MS shl (firstAttemptTransientRetries - 1))
                .coerceAtMost(FIRST_ATTEMPT_RETRY_MAX_DELAY_MS)
              Log.w(
                TAG,
                "Transient first-attempt automatic failure for ${currentCampaign.id} " +
                  "[http=${finalResult.httpStatusCode}, attempt=$firstAttemptTransientRetries/$maxFirstAttemptTransientRetries, " +
                  "staleProcessing=$isStaleProcessingOnServer]; retrying after ${backoffMs}ms."
              )
              continuationDelayProvider(backoffMs)
              continue
            }
          }

          Log.e(
            TAG,
            "Worker dispatch failed for campaign ${currentCampaign.id} [http=${finalResult.httpStatusCode}]: ${finalResult.errorMessage}"
          )

          val allowFirstAttemptWorkManager = isEnrolledAutoFirstAttempt &&
            completedBatches == 0 &&
            !currentCampaign.hasMoreRecipients &&
            reconciledServer?.hasMoreRecipients != true

          val shouldScheduleDurableContinuation = !isPermanentClientFailure &&
            !isTerminalServerOutcome &&
            finalResult.retryable &&
            (completedBatches > 0 ||
              currentCampaign.hasMoreRecipients ||
              reconciledServer?.hasMoreRecipients == true ||
              (isEnrolledAutoFirstAttempt && isTransientFailure))

          if (shouldScheduleDurableContinuation) {
            val handoffDelayMs = if (isActiveProcessingOnServer) {
              val elapsedMs = (now - (reconciledServer?.updatedAtMillis ?: now)).coerceAtLeast(0L)
              (PROCESSING_STALE_MS - elapsedMs + WORKMANAGER_HANDOFF_DELAY_MS)
                .coerceIn(WORKMANAGER_HANDOFF_DELAY_MS, PROCESSING_STALE_MS + WORKMANAGER_HANDOFF_DELAY_MS)
            } else {
              WORKMANAGER_HANDOFF_DELAY_MS
            }
            continuationScheduler.scheduleContinuation(
              campaignId = currentCampaign.id,
              initialDelayMs = handoffDelayMs,
              replaceExisting = true,
              allowFirstAttemptRecovery = allowFirstAttemptWorkManager
            )
          }

          val reconciled = when (reconciledServer?.status) {
            NotificationCampaignStatus.PROCESSING -> {
              val note = if (shouldScheduleDurableContinuation) {
                "Worker HTTP request failed/timed out while still Processing (${finalResult.errorMessage}); scheduled WorkManager recheck after 90s lock."
              } else {
                "Worker HTTP request failed/timed out while still Processing (${finalResult.errorMessage})."
              }
              localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
                campaignId = currentCampaign.id,
                status = NotificationCampaignStatus.PROCESSING,
                lastError = note,
                observedServerAttemptCount = reconciledServer.attemptCount,
                observedServerUpdatedAtMillis = reconciledServer.updatedAtMillis,
                recordedAtMillis = now,
                hasMoreRecipients = reconciledServer.hasMoreRecipients,
                batchCount = reconciledServer.batchCount,
                deliveryOutcome = reconciledServer.deliveryOutcome
              )
              reconciledServer.copy(
                lastError = reconciledServer.lastError?.takeIf { it.isNotBlank() } ?: note
              )
            }
            NotificationCampaignStatus.FAILED,
            NotificationCampaignStatus.PARTIAL_FAILURE -> {
              val preserveHasMore = reconciledServer.hasMoreRecipients || currentCampaign.hasMoreRecipients
              localDispatchDiagnostics.remove(currentCampaign.id)
              reconciledServer.copy(
                hasMoreRecipients = preserveHasMore,
                lastError = if (shouldScheduleDurableContinuation) {
                  "${reconciledServer.lastError ?: finalResult.errorMessage} Scheduled WorkManager continuation."
                } else {
                  reconciledServer.lastError ?: finalResult.errorMessage
                }
              )
            }
            else -> {
              val baseServer = reconciledServer ?: currentCampaign
              val preserveHasMore = baseServer.hasMoreRecipients || currentCampaign.hasMoreRecipients
              val baseErr = if (finalResult.httpStatusCode == 404) {
                logCampaignDiagnostic(
                  level = "E",
                  event = "campaign_retry_reconcile",
                  fields = linkedMapOf(
                    "projectId" to FirebaseConfig.PROJECT_ID,
                    "collection" to "/$COLLECTION_CAMPAIGNS",
                    "campaignId" to currentCampaign.id,
                    "httpStatusCode" to 404,
                    "reconciledFound" to (reconciledServer != null),
                    "reconciledId" to (reconciledServer?.id ?: "null"),
                    "reconciledStatus" to (reconciledServer?.status?.key ?: "null")
                  )
                )
                if (reconciledServer == null) {
                  "${finalResult.errorMessage} (Firestore Source.SERVER check confirmed /$COLLECTION_CAMPAIGNS/${currentCampaign.id} is missing in project ${FirebaseConfig.PROJECT_ID}.)"
                } else {
                  "${finalResult.errorMessage} (Android Source.SERVER still sees /$COLLECTION_CAMPAIGNS/${reconciledServer.id} status=${reconciledServer.status.key} in project ${FirebaseConfig.PROJECT_ID}; backend lookup mismatch.)"
                }
              } else {
                finalResult.errorMessage
              }
              val errMsg = if (shouldScheduleDurableContinuation) {
                "$baseErr (Scheduled WorkManager continuation for remaining recipients.)"
              } else {
                baseErr
              }
              localDispatchDiagnostics[currentCampaign.id] = LocalDispatchDiagnostic(
                campaignId = currentCampaign.id,
                status = NotificationCampaignStatus.FAILED,
                lastError = errMsg,
                observedServerAttemptCount = baseServer.attemptCount,
                observedServerUpdatedAtMillis = baseServer.updatedAtMillis,
                recordedAtMillis = now,
                hasMoreRecipients = preserveHasMore,
                batchCount = maxOf(baseServer.batchCount, currentCampaign.batchCount),
                deliveryOutcome = baseServer.deliveryOutcome ?: currentCampaign.deliveryOutcome
              )
              baseServer.copy(
                status = NotificationCampaignStatus.FAILED,
                attemptCount = baseServer.attemptCount + 1,
                lastError = errMsg,
                updatedAtMillis = now,
                hasMoreRecipients = preserveHasMore,
                batchCount = maxOf(baseServer.batchCount, currentCampaign.batchCount)
              )
            }
          }
          upsertCampaignInState(reconciled)
          return reconciled
        }
      }
    }
  }

  /**
   * Local Robolectric execution engine mirroring the exact server-side Worker targeting,
   * preference enforcement, deterministic inbox deduplication, bounded multi-batch continuation,
   * HTTP 202 non-completion handling, 401 refresh, and honest FCM acceptance reporting.
   */
  private suspend fun executeLocalCampaignDispatch(
    campaign: NotificationCampaign,
    isRetry: Boolean
  ): NotificationCampaign {
    val eligibleUsers = allUsersProvider().filter { user ->
      val settings = localSettingsByUid[user.id] ?: UserNotificationSettings()
      NotificationTargetingEngine.isUserEligible(user, campaign, settings)
    }

    var newlyWrittenCount = 0
    val initialNow = nowMillisProvider()
    eligibleUsers.forEach { user ->
      val inboxMap = localInboxByUid.getOrPut(user.id) { linkedMapOf() }
      // Deterministic key = campaign.id prevents duplicate notifications on retries!
      if (!inboxMap.containsKey(campaign.id)) {
        inboxMap[campaign.id] = UserInboxNotification(
          id = campaign.id,
          campaignId = campaign.id,
          title = campaign.title,
          body = campaign.body,
          category = campaign.category,
          contentId = campaign.contentId,
          contentTitle = campaign.contentTitle,
          universityId = campaign.universityId,
          targetSemesters = campaign.targetSemesters,
          actionUrl = NotificationLinkValidator.sanitizeInput(campaign.actionUrl).takeIf { it.isNotEmpty() },
          isRead = false,
          readAtMillis = null,
          createdAtMillis = initialNow
        )
        newlyWrittenCount++
      }
    }

    activeListenerUid?.let { syncLocalUserView(it) }

    val baseCampaign = campaign.copy(
      targetUserCount = maxOf(campaign.targetUserCount, eligibleUsers.size),
      inboxWrittenCount = maxOf(campaign.inboxWrittenCount, newlyWrittenCount)
    )
    return dispatchToBackendAndUpdateLocal(baseCampaign, isRetry = isRetry)
  }

  private fun buildCampaignCreateMap(campaign: NotificationCampaign): Map<String, Any?> {
    val payload = mutableMapOf<String, Any?>(
      "id" to campaign.id,
      "eventKey" to campaign.eventKey,
      "title" to campaign.title,
      "body" to campaign.body,
      "category" to campaign.category.key,
      "targetMode" to campaign.targetMode.key,
      "audienceType" to campaign.audienceType.key,
      "targetSemesters" to campaign.targetSemesters,
      "contentId" to campaign.contentId,
      "contentTitle" to campaign.contentTitle,
      "universityId" to campaign.universityId,
      "isAutomatic" to campaign.isAutomatic,
      "createdByUid" to campaign.createdByUid,
      "createdByName" to campaign.createdByName,
      "status" to campaign.status.key,
      "targetUserCount" to 0,
      "inboxWrittenCount" to 0,
      "fcmAcceptedCount" to 0,
      "fcmFailedCount" to 0,
      "invalidTokensCleanedCount" to 0,
      "attemptCount" to 0,
      "lastError" to campaign.lastError,
      "createdAt" to FieldValue.serverTimestamp(),
      "updatedAt" to FieldValue.serverTimestamp()
    )
    // Only include optional link key when non-blank so text-only and automatic
    // campaigns remain 100% schema-identical to previously deployed Firestore rules.
    NotificationLinkValidator.sanitizeInput(campaign.actionUrl).takeIf { it.isNotEmpty() }?.let { payload["actionUrl"] = it }
    return payload
  }

  private fun parseTimestampMillis(raw: Any?): Long? = when (raw) {
    is Timestamp -> raw.toDate().time
    is Number -> raw.toLong()
    else -> null
  }

  private fun parseIntList(raw: Any?): List<Int> {
    return (raw as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }
      ?.filter { it in 1..8 }?.distinct()?.sorted() ?: emptyList()
  }

  internal data class ParsedActionUrlDiagnostic(
    val sanitizedUrl: String?,
    val hasField: Boolean,
    val fieldType: String,
    val rawLength: Int,
    val sanitizedLength: Int,
    val isValidHttps: Boolean
  )

  internal fun inspectAndSanitizeActionUrlField(
    hasField: Boolean,
    rawValue: Any?
  ): ParsedActionUrlDiagnostic {
    val fieldType = when {
      !hasField -> "absent"
      rawValue == null -> "null"
      rawValue is String -> "string"
      else -> rawValue::class.java.simpleName.ifBlank { "other" }
    }
    val rawString = rawValue as? String
    val sanitized = NotificationLinkValidator.sanitizeInput(rawString).takeIf { it.isNotEmpty() }
    val isValidHttps = sanitized != null && NotificationLinkOpener.validateForOpen(sanitized).getOrNull() != null
    return ParsedActionUrlDiagnostic(
      sanitizedUrl = sanitized,
      hasField = hasField,
      fieldType = fieldType,
      rawLength = rawString?.length ?: 0,
      sanitizedLength = sanitized?.length ?: 0,
      isValidHttps = isValidHttps
    )
  }

  private fun parseUserInboxNotification(
    doc: DocumentSnapshot,
    isFromCache: Boolean = false
  ): UserInboxNotification? {
    val title = (doc.get("title") as? String)?.takeIf { it.isNotBlank() } ?: return null
    val body = (doc.get("body") as? String) ?: ""
    val actionDiag = inspectAndSanitizeActionUrlField(
      hasField = doc.contains("actionUrl"),
      rawValue = doc.get("actionUrl")
    )
    val campaignId = (doc.get("campaignId") as? String) ?: doc.id
    if (BuildConfig.DEBUG) {
      Log.d(
        TAG,
        "Inbox actionUrl diag: campaignId=$campaignId hasField=${actionDiag.hasField} type=${actionDiag.fieldType} rawLen=${actionDiag.rawLength} cleanLen=${actionDiag.sanitizedLength} validHttps=${actionDiag.isValidHttps} fromCache=$isFromCache"
      )
    }
    return UserInboxNotification(
      id = doc.id,
      campaignId = campaignId,
      title = title,
      body = body,
      category = NotificationCategory.fromKey(doc.get("category") as? String),
      contentId = doc.get("contentId") as? String,
      contentTitle = doc.get("contentTitle") as? String,
      universityId = doc.get("universityId") as? String,
      targetSemesters = parseIntList(doc.get("targetSemesters")),
      actionUrl = actionDiag.sanitizedUrl,
      isRead = doc.getBoolean("isRead") ?: false,
      readAtMillis = parseTimestampMillis(doc.get("readAt")),
      isHidden = doc.getBoolean("isHidden") ?: false,
      hiddenAtMillis = parseTimestampMillis(doc.get("hiddenAt")),
      createdAtMillis = parseTimestampMillis(doc.get("createdAt")) ?: System.currentTimeMillis()
    )
  }

  private fun parseUserSettings(doc: DocumentSnapshot): UserNotificationSettings {
    return UserNotificationSettings(
      masterEnabled = doc.getBoolean("masterEnabled") ?: true,
      booksEnabled = doc.getBoolean("booksEnabled") ?: true,
      syllabusEnabled = doc.getBoolean("syllabusEnabled") ?: true,
      researchPapersEnabled = doc.getBoolean("researchPapersEnabled") ?: true,
      previousYearPapersEnabled = doc.getBoolean("previousYearPapersEnabled") ?: true,
      announcementsEnabled = doc.getBoolean("announcementsEnabled") ?: true,
      subscribedSemesters = parseIntList(doc.get("subscribedSemesters")),
      updatedAtMillis = parseTimestampMillis(doc.get("updatedAt")) ?: System.currentTimeMillis()
    )
  }

  private fun parseCampaign(doc: DocumentSnapshot): NotificationCampaign? {
    val title = doc.getString("title")?.takeIf { it.isNotBlank() } ?: return null
    return NotificationCampaign(
      id = doc.id,
      eventKey = doc.getString("eventKey") ?: doc.id,
      title = title,
      body = doc.getString("body") ?: "",
      category = NotificationCategory.fromKey(doc.getString("category")),
      targetMode = NotificationTargetMode.fromKey(doc.getString("targetMode")),
      audienceType = NotificationAudienceType.fromKey(doc.getString("audienceType")),
      targetSemesters = parseIntList(doc.get("targetSemesters")),
      contentId = doc.getString("contentId"),
      contentTitle = doc.getString("contentTitle"),
      universityId = doc.getString("universityId"),
      actionUrl = inspectAndSanitizeActionUrlField(
        hasField = doc.contains("actionUrl"),
        rawValue = doc.get("actionUrl")
      ).sanitizedUrl,
      isAutomatic = doc.getBoolean("isAutomatic") ?: false,
      createdByUid = doc.getString("createdByUid") ?: "",
      createdByName = doc.getString("createdByName") ?: "Administrator",
      status = NotificationCampaignStatus.fromKey(doc.getString("status")),
      targetUserCount = (doc.getLong("targetUserCount") ?: 0L).toInt(),
      inboxWrittenCount = (doc.getLong("inboxWrittenCount") ?: 0L).toInt(),
      fcmAcceptedCount = (doc.getLong("fcmAcceptedCount") ?: 0L).toInt(),
      fcmFailedCount = (doc.getLong("fcmFailedCount") ?: 0L).toInt(),
      invalidTokensCleanedCount = (doc.getLong("invalidTokensCleanedCount") ?: 0L).toInt(),
      attemptCount = (doc.getLong("attemptCount") ?: 0L).toInt(),
      lastError = doc.getString("lastError"),
      createdAtMillis = parseTimestampMillis(doc.get("createdAt")) ?: System.currentTimeMillis(),
      updatedAtMillis = parseTimestampMillis(doc.get("updatedAt")) ?: System.currentTimeMillis(),
      processedAtMillis = parseTimestampMillis(doc.get("processedAt")),
      deliveryOutcome = doc.getString("deliveryOutcome"),
      hasMoreRecipients = doc.getBoolean("hasMoreRecipients") ?: false,
      batchCount = (doc.getLong("batchCount") ?: 0L).toInt(),
      deleteDeletedCount = (doc.getLong("deleteDeletedCount") ?: 0L).toInt(),
      deleteLastError = doc.getString("deleteLastError")
    )
  }
}
