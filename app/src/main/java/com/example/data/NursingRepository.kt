package com.example.data

import android.util.Log
import com.example.data.model.*
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class ResearchPaperInput(
  val id: String? = null,
  val title: String,
  val authors: String,
  val publicationYear: Int,
  val journal: String,
  val abstractText: String,
  val keywords: List<String>,
  val doi: String = "",
  val pdfUrl: String? = null,
  val subject: String,
  val status: ResearchPaperStatus = ResearchPaperStatus.DRAFT,
  val researchType: ResearchType = ResearchType.ORIGINAL_STUDY,
  val evidenceLevel: String = "Level II (Clinical Research)",
  val keyFindings: List<String> = emptyList(),
  val clinicalImplication: String = "",
  val sourceUrl: String? = null,
  val language: String = "English",
  val verificationStatus: PdfVerificationStatus = PdfVerificationStatus.UNVERIFIED
)

data class SyllabusInput(
  val id: String? = null,
  val programme: SyllabusProgrammeType,
  val semester: Int? = null,
  val academicYear: Int? = null,
  val specialty: String = "",
  val termLabel: String = "",
  val title: String,
  val description: String = "",
  val pdfUrl: String? = null,
  val status: SyllabusStatus = SyllabusStatus.DRAFT,
  val course: String = "",
  val university: String = "",
  val academicSession: String = "",
  val semesters: List<Int> = emptyList(),
  val subject: String = "",
  val provenance: SyllabusProvenance = SyllabusProvenance.UNSPECIFIED,
  val language: String = "English",
  val sourceUrl: String? = null,
  val verificationStatus: PdfVerificationStatus = PdfVerificationStatus.UNVERIFIED
)

class ProfileNotFoundException(
  val uid: String,
  val email: String,
  message: String = "Authenticated in Firebase as $email (UID: $uid), but no Cloud Firestore profile exists at /users/$uid. Please complete profile registration to create your record in Cloud Firestore."
) : Exception(message)

data class LibraryNotification(
  val id: String,
  val title: String,
  val message: String,
  val time: String,
  val type: String, // "NEW_BOOK", "EXAM_ALERT", "SYSTEM", "AUTH"
  val isRead: Boolean = false
)

/**
 * Minimal snapshot of a persisted FirebaseAuth user (never holds passwords or raw tokens).
 */
data class PersistedAuthUser(
  val uid: String,
  val email: String
)

/**
 * Outcome of verifying or refreshing the active FirebaseAuth ID token during startup restoration.
 */
sealed interface AuthTokenCheckResult {
  object Valid : AuthTokenCheckResult
  data class InvalidAccount(val reason: String) : AuthTokenCheckResult
  data class TransientNetworkError(val message: String) : AuthTokenCheckResult
}

/**
 * Outcome of fetching /users/{uid} during startup session restoration.
 */
sealed interface ProfileFetchResult {
  data class Found(val account: UserAccount, val fromCache: Boolean) : ProfileFetchResult
  object NotFound : ProfileFetchResult
  data class ParseError(val message: String) : ProfileFetchResult
  data class PermissionOrAuthError(val code: String, val message: String) : ProfileFetchResult
  data class TransientError(val code: String, val message: String) : ProfileFetchResult
}

/**
 * Abstraction over FirebaseAuth + Cloud Firestore startup restoration operations.
 * Production uses [NursingRepository.FirebaseStartupSessionBackend]; unit/Robolectric tests
 * can inject a deterministic fake to verify restart, force-stop, reboot, offline cache,
 * deactivated account, and Firebase failure scenarios.
 */
interface StartupSessionBackend {
  suspend fun resolveCurrentUser(waitForHydration: Boolean): PersistedAuthUser?
  suspend fun verifyAuthToken(forceRefresh: Boolean): AuthTokenCheckResult
  suspend fun fetchUserProfile(uid: String, preferCacheOnly: Boolean): ProfileFetchResult
  fun signOut()
}

/**
 * Typed exception for resource deletion failures with clear, user-facing messaging
 * and explicit retry eligibility.
 */
class ResourceDeletionException(
  message: String,
  val isRetryable: Boolean = true,
  cause: Throwable? = null
) : Exception(message, cause)

/**
 * Abstraction over Cloud Firestore document deletion, server-side existence verification,
 * and forced auth token refresh. Production uses real Firebase SDK calls; tests can inject
 * deterministic fakes to verify timeouts, transient retries, and post-timeout server checks.
 */
internal interface FirestoreResourceDeleteBackend {
  suspend fun deleteDocument(collection: String, docId: String)
  suspend fun documentExistsOnServer(collection: String, docId: String): Boolean
  suspend fun refreshAuthToken(): Boolean
}

/**
 * Injectable backend abstraction for Competitive Books Firestore writes (production uses live
 * FirebaseFirestore; Robolectric tests may override to simulate timeouts, token expiry, or retries).
 */
internal interface FirestoreCompetitiveBookWriteBackend {
  suspend fun setDocument(bookId: String, payload: Map<String, Any>)
  suspend fun updateDocument(bookId: String, payload: Map<String, Any>)
  suspend fun fetchServerBook(bookId: String): CompetitiveBook?
  suspend fun refreshAuthToken(): Boolean
}

class NursingRepository(
  useCloudBackend: Boolean? = null,
  private val initialUsers: List<UserAccount> = emptyList(),
  private val initialBooks: List<Book> = emptyList(),
  private val initialResearchPapers: List<ResearchPaper> = emptyList(),
  private val initialPendingResources: List<PendingResource> = emptyList(),
  private val initialUserFeedback: List<UserFeedback> = emptyList(),
  private val initialSyllabusEntries: List<SyllabusEntry> = emptyList(),
  private val initialPreviousYearPapers: List<PreviousYearPaper> = emptyList(),
  private val initialClinicalSkillVideos: List<ClinicalSkillVideo> = emptyList(),
  private val initialCompetitiveBooks: List<CompetitiveBook> = emptyList(),
  private val initialCompetitiveExamCategories: List<CompetitiveExamCategory> = emptyList(),
  private val registrationNotificationDispatcher: RegistrationNotificationDispatcher = HttpRegistrationNotificationDispatcher(),
  private val notificationCoroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val startupSessionBackendOverride: StartupSessionBackend? = null,
  private val pushNotificationDispatcher: com.example.data.notifications.PushNotificationDispatcher =
    com.example.data.notifications.HttpPushNotificationDispatcher(),
  private val nowMillisProvider: () -> Long = { System.currentTimeMillis() },
  private val campaignContinuationScheduler: com.example.data.notifications.CampaignContinuationScheduler? = null,
  private val pushContinuationDelayProvider: (suspend (Long) -> Unit)? = null,
  private val pushCampaignServerStateProvider: (suspend (String) -> com.example.data.notifications.NotificationCampaign?)? = null
) {

  private val explicitCloudBackend: Boolean? = useCloudBackend

  private val useCloudBackend: Boolean
    get() = explicitCloudBackend ?: (FirebaseConfig.ensureInitialized() && FirebaseConfig.firestore != null)

  val isCloudBackendEnabled: Boolean
    get() = useCloudBackend

  private val initialCloudMode: Boolean =
    explicitCloudBackend ?: (FirebaseConfig.hasAttemptedInitialization() || FirebaseConfig.firestore != null)

  companion object {
    private const val TAG = "NursingRepository"
    const val COLLECTION_PREVIOUS_YEAR_PAPERS = "previous_year_papers"
    const val COLLECTION_CLINICAL_SKILLS = "clinical_skills"
    const val COLLECTION_COMPETITIVE_BOOKS = "competitive_books"
    const val COLLECTION_COMPETITIVE_EXAM_CATEGORIES = "competitive_exam_categories"
    const val ADMIN_EMAIL_RECIPIENT = "indobond345@gmail.com"
    const val GENERIC_PASSWORD_RESET_MESSAGE =
      "If an account is registered with that email address, a password reset link has been sent. Please check your inbox and spam folder."
    const val ACCOUNT_DISABLED_MESSAGE =
      "This account has been deactivated by an administrator."
    private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
  }

  private data class QueuedAutoNotification(
    val campaignId: String,
    val category: com.example.data.notifications.NotificationCategory,
    val contentId: String?,
    val contentTitle: String,
    val emitBlock: suspend () -> Result<com.example.data.notifications.NotificationCampaign?>
  )

  private val cloudFirestore: com.google.firebase.firestore.FirebaseFirestore?
    get() = if (useCloudBackend) FirebaseConfig.firestore else null

  private val cloudAuth: com.google.firebase.auth.FirebaseAuth?
    get() = if (useCloudBackend) FirebaseConfig.auth else null

  private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val notificationScope = CoroutineScope(SupervisorJob() + notificationCoroutineDispatcher)

  /**
   * Thread-safe FIFO queue serializing automatic publication notification dispatches so rapid
   * resource publications never contend concurrently against the Free-tier Cloudflare Worker.
   *
   * Limitation: Because this queue resides in memory until each campaign document is persisted to
   * `/notification_campaigns/{campaignId}`, an OS process kill before Firestore persistence cannot
   * be replayed automatically. Once persisted, `PushNotificationRepository` enrolls each automatic
   * campaign in durable WorkManager first-attempt recovery (`CampaignContinuationWorker`).
   */
  private val autoNotificationQueueLock = Any()
  private val autoNotificationQueue = ArrayDeque<QueuedAutoNotification>()
  private val queuedOrActiveAutoCampaignIds = mutableSetOf<String>()
  private var autoNotificationDrainJob: Job? = null
  private val registrationNotificationStates = ConcurrentHashMap<String, String>()
  private val pendingRetryNotificationPayloads = ConcurrentHashMap<String, RegistrationNotificationPayload>()

  // Reliable deletion configuration & injectable test hook (production defaults preserved)
  internal var deleteResourceTimeoutMs: Long = 30_000L
  internal var deleteVerifyTimeoutMs: Long = 10_000L
  internal var deleteBackendOverride: FirestoreResourceDeleteBackend? = null
  internal var competitiveBookWriteTimeoutMs: Long = 30_000L
  internal var competitiveBookWriteVerifyTimeoutMs: Long = 10_000L
  internal var competitiveBookReadTimeoutMs: Long = 30_000L
  internal var competitiveBookVerifyMaxAttempts: Int = 2
  internal var competitiveBookVerifyRetryDelayMs: Long = 1_000L
  internal var competitiveBookWriteScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  internal val inFlightCompetitiveBookWriteIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
  internal var userAdminBackendOverride: com.example.data.admin.UserAdminBackendClient? = null
  private val defaultUserAdminBackend: com.example.data.admin.UserAdminBackendClient =
    com.example.data.admin.HttpUserAdminBackendClient()
  val isUserAdminBackendConfigured: Boolean
    get() = (userAdminBackendOverride ?: defaultUserAdminBackend).isConfigured
  internal var competitiveBookWriteBackendOverride: FirestoreCompetitiveBookWriteBackend? = null
  private val authSessionLock = Any()
  private val authSessionGeneration = AtomicLong(0L)
  @Volatile
  private var pendingLogoutJob: Job? = null
  @Volatile
  private var runtimeAuthStateListener: com.google.firebase.auth.FirebaseAuth.AuthStateListener? = null
  @Volatile
  private var runtimeAuthStateListenerAuth: com.google.firebase.auth.FirebaseAuth? = null
  internal var authUidProviderOverride: (() -> String?)? = null
  internal var signOutActionOverride: ((expectedUid: String?) -> Unit)? = null
  internal var logoutCleanupOverride: (suspend (previousUid: String?) -> Unit)? = null
  internal var logoutJoinTimeoutMs: Long = 2_000L
  private val confirmedDeleteCacheTtlMs: Long = 5 * 60 * 1000L
  private val confirmedDeleteRaceWindowMs: Long = 15_000L
  private val confirmedDeletedIdsByCollection =
    ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
  private val lastSyncedUserProfilePayloads =
    ConcurrentHashMap<String, Map<String, Any>>()
  private val userProfileSyncLock = Any()

  @androidx.annotation.VisibleForTesting
  internal var userProfileWriteBackendForTesting: ((uid: String, updates: Map<String, Any>) -> Unit)? = null

  private fun recordConfirmedDeletion(collection: String, docId: String) {
    val map = confirmedDeletedIdsByCollection.getOrPut(collection) { ConcurrentHashMap() }
    map[docId] = nowMillisProvider()
  }

  private fun clearConfirmedDeletion(collection: String, docId: String) {
    confirmedDeletedIdsByCollection[collection]?.remove(docId)
  }

  /**
   * Filters out document IDs that were just confirmed deleted on the server so stale offline
   * cache snapshots (or an already-in-flight server snapshot arriving moments after deletion)
   * never make a deleted resource briefly reappear.
   *
   * When an authoritative server snapshot confirms an ID is absent, its tombstone is cleared.
   * If a server snapshot after the brief race window contains the ID again (e.g., recreated),
   * server truth wins and the tombstone is cleared.
   */
  internal fun <T> filterConfirmedDeleted(
    collection: String,
    items: List<T>,
    isFromCache: Boolean,
    idSelector: (T) -> String
  ): List<T> {
    val tombstones = confirmedDeletedIdsByCollection[collection] ?: return items
    if (tombstones.isEmpty()) return items
    val now = nowMillisProvider()
    val presentIds = items.mapTo(mutableSetOf()) { idSelector(it) }
    val activeSuppressIds = mutableSetOf<String>()

    tombstones.entries.forEach { (id, deletedAt) ->
      val age = now - deletedAt
      if (age >= confirmedDeleteCacheTtlMs) {
        tombstones.remove(id, deletedAt)
      } else if (!isFromCache) {
        if (id !in presentIds) {
          tombstones.remove(id, deletedAt)
        } else if (age > confirmedDeleteRaceWindowMs) {
          tombstones.remove(id, deletedAt)
        } else {
          activeSuppressIds.add(id)
        }
      } else {
        activeSuppressIds.add(id)
      }
    }

    if (activeSuppressIds.isEmpty()) return items
    return items.filterNot { idSelector(it) in activeSuppressIds }
  }

  private fun cleanupLocalBookmarkForDeletedResource(
    resourceId: String,
    isResearchPaper: Boolean = false
  ) {
    val uid = _currentUserId.value ?: return
    var updatedAccount: UserAccount? = null
    _users.update { map ->
      val user = map[uid] ?: return@update map
      val changed = if (isResearchPaper) {
        user.savedPaperIds.contains(resourceId)
      } else {
        user.bookmarkedBookIds.contains(resourceId)
      }
      if (!changed) return@update map
      val updated = if (isResearchPaper) {
        user.copy(savedPaperIds = user.savedPaperIds - resourceId)
      } else {
        user.copy(bookmarkedBookIds = user.bookmarkedBookIds - resourceId)
      }
      updatedAccount = updated
      map + (uid to updated)
    }
    if (updatedAccount != null) {
      syncActiveUserState()
      updatedAccount?.let { syncUserProfileToFirestore(it) }
    }
  }

  private fun resolveDeleteBackend(): FirestoreResourceDeleteBackend? {
    deleteBackendOverride?.let { return it }
    val fs = cloudFirestore ?: return null
    val auth = cloudAuth
    return object : FirestoreResourceDeleteBackend {
      override suspend fun deleteDocument(collection: String, docId: String) {
        fs.collection(collection).document(docId).delete().awaitResult()
      }

      override suspend fun documentExistsOnServer(collection: String, docId: String): Boolean {
        val snap = fs.collection(collection).document(docId).get(Source.SERVER).awaitResult()
        return snap.exists()
      }

      override suspend fun refreshAuthToken(): Boolean {
        val user = auth?.currentUser ?: return false
        return try {
          withTimeout(deleteVerifyTimeoutMs) {
            user.getIdToken(true).awaitResult()
          }
          true
        } catch (e: Exception) {
          Log.w(TAG, "Auth token refresh attempt failed during delete retry: ${e.message}")
          false
        }
      }
    }
  }

  private fun isTransientFirestoreDeleteError(t: Throwable): Boolean {
    if (t is TimeoutCancellationException || t is FirebaseNetworkException) return true
    val fse = t as? FirebaseFirestoreException ?: return false
    return when (fse.code) {
      FirebaseFirestoreException.Code.UNAVAILABLE,
      FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
      FirebaseFirestoreException.Code.ABORTED,
      FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED,
      FirebaseFirestoreException.Code.INTERNAL,
      FirebaseFirestoreException.Code.UNKNOWN -> true
      else -> false
    }
  }

  private fun isAuthOrPermissionFirestoreError(t: Throwable): Boolean {
    val fse = t as? FirebaseFirestoreException ?: return false
    return fse.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
      fse.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
  }

  /**
   * Unified, server-confirmed permanent deletion for Firestore resource collections.
   *
   * Guarantees:
   * - Never reports success before Firestore confirms deletion.
   * - On timeout or transient network error, performs a bounded `Source.SERVER` existence check:
   *   if the document is already gone, confirms deletion and cleans up local state; if it still
   *   exists or cannot be verified, returns a clear retryable [ResourceDeletionException] and
   *   preserves the item in UI state.
   * - On `PERMISSION_DENIED`/`UNAUTHENTICATED`, refreshes the Firebase ID token once and retries.
   * - Never touches original Google Drive files (deletes Firestore metadata references only).
   * - Records confirmed-deleted IDs so stale offline cache snapshots cannot resurrect them, and
   *   triggers a non-blocking server refresh so Admin & student views stay authoritative.
   */
  private suspend fun deleteFirestoreResourceSuspend(
    collection: String,
    docId: String,
    resourceLabel: String,
    isResearchPaper: Boolean = false,
    requireAuthUidMatch: Boolean = true,
    verifyDeletionOnServer: Boolean = false,
    onConfirmedLocalState: () -> Unit,
    onBackgroundServerRefresh: (suspend () -> Result<Unit>)? = null
  ): Result<Unit> {
    val activeAdmin = _currentUser.value
      ?: return Result.failure(SecurityException("Only verified active administrators can delete ${resourceLabel}s."))
    if (activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      return Result.failure(SecurityException("Only verified active administrators can delete ${resourceLabel}s."))
    }
    val cleanId = docId.trim()
    if (cleanId.isEmpty()) {
      return Result.failure(IllegalArgumentException("${resourceLabel.replaceFirstChar { it.uppercase(Locale.US) }} ID is required."))
    }

    val usingRealCloud = deleteBackendOverride == null && useCloudBackend
    if (usingRealCloud && requireAuthUidMatch) {
      val authUid = resolveActiveAuthUid()
      if (authUid.isNullOrBlank() || authUid != activeAdmin.id) {
        return Result.failure(
          SecurityException("Admin authentication session expired. Please sign in again to delete this $resourceLabel.")
        )
      }
    }

    val backend = if (deleteBackendOverride != null || useCloudBackend) {
      resolveDeleteBackend()
        ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
    } else {
      null
    }

    if (backend == null) {
      onConfirmedLocalState()
      cleanupLocalBookmarkForDeletedResource(cleanId, isResearchPaper = isResearchPaper)
      return Result.success(Unit)
    }

    suspend fun completeConfirmedDelete(): Result<Unit> {
      recordConfirmedDeletion(collection, cleanId)
      onConfirmedLocalState()
      cleanupLocalBookmarkForDeletedResource(cleanId, isResearchPaper = isResearchPaper)
      if (onBackgroundServerRefresh != null && useCloudBackend && deleteBackendOverride == null) {
        coroutineScope.launch {
          runCatching { onBackgroundServerRefresh() }
            .onFailure { Log.w(TAG, "Post-delete refresh failed for /$collection: ${it.message}") }
        }
      }
      return Result.success(Unit)
    }

    var tokenRetried = false
    while (true) {
      try {
        withTimeout(deleteResourceTimeoutMs) {
          backend.deleteDocument(collection, cleanId)
        }
        if (verifyDeletionOnServer) {
          val stillExists = try {
            withTimeout(deleteVerifyTimeoutMs) {
              backend.documentExistsOnServer(collection, cleanId)
            }
          } catch (ce: CancellationException) {
            if (ce is TimeoutCancellationException) {
              val msg = "Delete sent for /$collection/$cleanId, but Source.SERVER verification timed out. Please refresh or tap Retry."
              Log.w(TAG, msg, ce)
              return Result.failure(ResourceDeletionException(msg, isRetryable = true, cause = ce))
            }
            throw ce
          } catch (verifyErr: Exception) {
            val msg = "Delete sent for /$collection/$cleanId, but Source.SERVER verification failed: ${verifyErr.message ?: "network error"}. Please refresh or tap Retry."
            Log.w(TAG, msg, verifyErr)
            return Result.failure(ResourceDeletionException(msg, isRetryable = true, cause = verifyErr))
          }
          if (stillExists) {
            val msg = "Server verification failed: /$collection/$cleanId still exists on Cloud Firestore after delete. Check your connection or Firestore Security Rules and tap Retry."
            Log.e(TAG, msg)
            return Result.failure(ResourceDeletionException(msg, isRetryable = true))
          }
          Log.i(TAG, "Source.SERVER verified permanent delete of /$collection/$cleanId")
        } else {
          Log.i(TAG, "Confirmed permanent delete of /$collection/$cleanId")
        }
        return completeConfirmedDelete()
      } catch (e: CancellationException) {
        if (e is TimeoutCancellationException) {
          Log.w(TAG, "Delete timed out for /$collection/$cleanId after ${deleteResourceTimeoutMs}ms; checking server state")
          return verifyAfterUncertainDelete(
            backend = backend,
            collection = collection,
            docId = cleanId,
            resourceLabel = resourceLabel,
            originalError = e,
            onConfirmed = { completeConfirmedDelete() }
          )
        }
        throw e
      } catch (e: Exception) {
        if (isAuthOrPermissionFirestoreError(e) && !tokenRetried) {
          tokenRetried = true
          if (backend.refreshAuthToken()) {
            Log.i(TAG, "Refreshed Firebase ID token after permission error; retrying delete of /$collection/$cleanId")
            continue
          }
        }
        if (isTransientFirestoreDeleteError(e)) {
          Log.w(TAG, "Transient delete error for /$collection/$cleanId (${e.message}); checking server state")
          return verifyAfterUncertainDelete(
            backend = backend,
            collection = collection,
            docId = cleanId,
            resourceLabel = resourceLabel,
            originalError = e,
            onConfirmed = { completeConfirmedDelete() }
          )
        }
        if (e is FirebaseFirestoreException) {
          val msg = if (isAuthOrPermissionFirestoreError(e)) {
            "Delete blocked by Firestore Security Rules on /$collection [${e.code.name}]. Verify your admin session and try again."
          } else {
            "Failed to delete $resourceLabel from Cloud Firestore [${e.code.name}]: ${e.message ?: "Unknown error"}. Please tap Retry."
          }
          Log.e(TAG, msg, e)
          return Result.failure(ResourceDeletionException(msg, isRetryable = !isAuthOrPermissionFirestoreError(e), cause = e))
        }
        val msg = "Failed to delete $resourceLabel: ${e.message ?: "Unexpected error"}. Please tap Retry."
        Log.e(TAG, msg, e)
        return Result.failure(ResourceDeletionException(msg, isRetryable = true, cause = e))
      }
    }
  }

  private suspend fun verifyAfterUncertainDelete(
    backend: FirestoreResourceDeleteBackend,
    collection: String,
    docId: String,
    resourceLabel: String,
    originalError: Throwable,
    onConfirmed: suspend () -> Result<Unit>
  ): Result<Unit> {
    return try {
      val stillExists = withTimeout(deleteVerifyTimeoutMs) {
        backend.documentExistsOnServer(collection, docId)
      }
      if (!stillExists) {
        Log.i(TAG, "Server check confirmed /$collection/$docId was deleted after uncertain response.")
        onConfirmed()
      } else {
        val msg = "Deletion timed out before the server confirmed removal. This $resourceLabel is still present — check your connection and tap Retry."
        Log.w(TAG, "Server check shows /$collection/$docId still exists after delete timeout/error.")
        Result.failure(ResourceDeletionException(msg, isRetryable = true, cause = originalError))
      }
    } catch (ce: CancellationException) {
      if (ce is TimeoutCancellationException) {
        val msg = "Could not confirm whether this $resourceLabel was deleted due to a network timeout. Please refresh or tap Retry."
        Result.failure(ResourceDeletionException(msg, isRetryable = true, cause = ce))
      } else {
        throw ce
      }
    } catch (verifyErr: Exception) {
      val msg = "Could not confirm whether this $resourceLabel was deleted (${verifyErr.message ?: "network error"}). Please refresh or tap Retry."
      Log.w(TAG, "Post-timeout verification failed for /$collection/$docId: ${verifyErr.message}")
      Result.failure(ResourceDeletionException(msg, isRetryable = true, cause = verifyErr))
    }
  }

  val pushNotifications: com.example.data.notifications.PushNotificationRepository by lazy {
    val cloudModeDynamic: () -> Boolean = {
      explicitCloudBackend ?: (
        (FirebaseConfig.ensureInitialized() && FirebaseConfig.firestore != null) ||
          FirebaseConfig.hasAttemptedInitialization()
        )
    }
    com.example.data.notifications.PushNotificationRepository(
      useCloudBackend = cloudModeDynamic(),
      dispatcher = pushNotificationDispatcher,
      currentUserProvider = { _currentUser.value },
      allUsersProvider = { _users.value.values.toList() },
      authUidProvider = { resolveActiveAuthUid() },
      nowMillisProvider = nowMillisProvider,
      continuationScheduler = campaignContinuationScheduler ?: if (explicitCloudBackend != false) {
        com.example.data.notifications.WorkManagerCampaignContinuationScheduler()
      } else {
        com.example.data.notifications.NoOpCampaignContinuationScheduler
      },
      continuationDelayProvider = pushContinuationDelayProvider ?: { ms -> kotlinx.coroutines.delay(ms) },
      campaignServerStateProvider = pushCampaignServerStateProvider,
      useCloudBackendProvider = cloudModeDynamic
    )
  }

  private val _books = MutableStateFlow(
    if (initialCloudMode) emptyList() else initialBooks
  )
  val books: StateFlow<List<Book>> = _books.asStateFlow()

  private val _isLoadingBooks = MutableStateFlow(initialCloudMode)
  val isLoadingBooks: StateFlow<Boolean> = _isLoadingBooks.asStateFlow()

  private val _booksError = MutableStateFlow<String?>(null)
  val booksError: StateFlow<String?> = _booksError.asStateFlow()

  @Volatile
  private var hasLoadedCloudBooks: Boolean = !initialCloudMode

  private val _categories = MutableStateFlow(
    SubjectCategoryCatalog.applyRealBookCounts(
      categories = SubjectCategoryCatalog.consolidateCategories(MockDataProvider.categories),
      books = _books.value
    )
  )
  val categories: StateFlow<List<NursingCategory>> = _categories.asStateFlow()

  private val _sampleResearchPapers = MutableStateFlow<List<ResearchPaper>>(emptyList())
  val sampleResearchPapers: StateFlow<List<ResearchPaper>> = _sampleResearchPapers.asStateFlow()

  private val _researchPapers = MutableStateFlow(
    if (initialCloudMode) emptyList() else initialResearchPapers.filterNot { it.isSampleReference }
  )
  val researchPapers: StateFlow<List<ResearchPaper>> = _researchPapers.asStateFlow()

  private val _isLoadingResearchPapers = MutableStateFlow(false)
  val isLoadingResearchPapers: StateFlow<Boolean> = _isLoadingResearchPapers.asStateFlow()

  private val _researchPapersError = MutableStateFlow<String?>(null)
  val researchPapersError: StateFlow<String?> = _researchPapersError.asStateFlow()

  @Volatile
  private var hasLoadedCloudResearchPapers: Boolean = !initialCloudMode

  private val _syllabusEntries = MutableStateFlow(
    if (initialCloudMode) emptyList() else initialSyllabusEntries
  )
  val syllabusEntries: StateFlow<List<SyllabusEntry>> = _syllabusEntries.asStateFlow()

  private val _isLoadingSyllabus = MutableStateFlow(false)
  val isLoadingSyllabus: StateFlow<Boolean> = _isLoadingSyllabus.asStateFlow()

  private val _syllabusError = MutableStateFlow<String?>(null)
  val syllabusError: StateFlow<String?> = _syllabusError.asStateFlow()

  @Volatile
  private var hasLoadedCloudSyllabus: Boolean = !initialCloudMode

  private val _previousYearPapers = MutableStateFlow(
    if (initialCloudMode) emptyList() else initialPreviousYearPapers
  )
  val previousYearPapers: StateFlow<List<PreviousYearPaper>> = _previousYearPapers.asStateFlow()

  private val _isLoadingPreviousYearPapers = MutableStateFlow(false)
  val isLoadingPreviousYearPapers: StateFlow<Boolean> = _isLoadingPreviousYearPapers.asStateFlow()

  private val _previousYearPapersError = MutableStateFlow<String?>(null)
  val previousYearPapersError: StateFlow<String?> = _previousYearPapersError.asStateFlow()

  @Volatile
  private var hasLoadedCloudPreviousYearPapers: Boolean = !initialCloudMode

  private val _clinicalSkillVideos = MutableStateFlow(
    if (initialCloudMode) emptyList() else initialClinicalSkillVideos
  )
  val clinicalSkillVideos: StateFlow<List<ClinicalSkillVideo>> = _clinicalSkillVideos.asStateFlow()

  private val _isLoadingClinicalSkills = MutableStateFlow(false)
  val isLoadingClinicalSkills: StateFlow<Boolean> = _isLoadingClinicalSkills.asStateFlow()

  private val _clinicalSkillsError = MutableStateFlow<String?>(null)
  val clinicalSkillsError: StateFlow<String?> = _clinicalSkillsError.asStateFlow()

  @Volatile
  private var hasLoadedCloudClinicalSkills: Boolean = !initialCloudMode

  private val _competitiveBooks = MutableStateFlow(
    if (initialCloudMode) emptyList() else initialCompetitiveBooks
  )
  val competitiveBooks: StateFlow<List<CompetitiveBook>> = _competitiveBooks.asStateFlow()

  private val _isLoadingCompetitiveBooks = MutableStateFlow(false)
  val isLoadingCompetitiveBooks: StateFlow<Boolean> = _isLoadingCompetitiveBooks.asStateFlow()

  private val _competitiveBooksError = MutableStateFlow<String?>(null)
  val competitiveBooksError: StateFlow<String?> = _competitiveBooksError.asStateFlow()

  @Volatile
  private var hasLoadedCloudCompetitiveBooks: Boolean = !initialCloudMode

  @Volatile
  private var hasServerCompetitiveBooksSnapshot: Boolean = false

  private val _competitiveExamCategories = MutableStateFlow(
    CompetitiveBooksCatalog.mergeCategories(
      if (initialCloudMode) emptyList() else initialCompetitiveExamCategories
    )
  )
  val competitiveExamCategories: StateFlow<List<CompetitiveExamCategory>> =
    _competitiveExamCategories.asStateFlow()

  private val _isLoadingCompetitiveExamCategories = MutableStateFlow(false)
  val isLoadingCompetitiveExamCategories: StateFlow<Boolean> =
    _isLoadingCompetitiveExamCategories.asStateFlow()

  private val _competitiveExamCategoriesError = MutableStateFlow<String?>(null)
  val competitiveExamCategoriesError: StateFlow<String?> =
    _competitiveExamCategoriesError.asStateFlow()

  @Volatile
  private var hasLoadedCloudCompetitiveExamCategories: Boolean = !initialCloudMode

  private val _studyMaterials = MutableStateFlow(MockDataProvider.studyMaterials)
  val studyMaterials: StateFlow<List<StudyMaterial>> = _studyMaterials.asStateFlow()

  private val _procedures = MutableStateFlow(MockDataProvider.clinicalProcedures)
  val procedures: StateFlow<List<ClinicalProcedure>> = _procedures.asStateFlow()

  private val _carePlans = MutableStateFlow(MockDataProvider.carePlans)
  val carePlans: StateFlow<List<NursingCarePlan>> = _carePlans.asStateFlow()

  private val _drugs = MutableStateFlow(MockDataProvider.drugs)
  val drugs: StateFlow<List<DrugInfo>> = _drugs.asStateFlow()

  private val _mcqs = MutableStateFlow(MockDataProvider.mcqQuestions)
  val mcqs: StateFlow<List<McqQuestion>> = _mcqs.asStateFlow()

  private val _pendingResources = MutableStateFlow(initialPendingResources)
  val pendingResources: StateFlow<List<PendingResource>> = _pendingResources.asStateFlow()

  private val _userFeedback = MutableStateFlow(
    if (initialCloudMode) emptyList() else initialUserFeedback
  )
  val userFeedback: StateFlow<List<UserFeedback>> = _userFeedback.asStateFlow()

  private val _isLoadingUserFeedback = MutableStateFlow(false)
  val isLoadingUserFeedback: StateFlow<Boolean> = _isLoadingUserFeedback.asStateFlow()

  private val _userFeedbackError = MutableStateFlow<String?>(null)
  val userFeedbackError: StateFlow<String?> = _userFeedbackError.asStateFlow()

  private val isSubmittingUserFeedback = AtomicBoolean(false)
  private val isRefreshingAdminData = AtomicBoolean(false)

  // ----------------------------------------------------
  // MULTI-USER ACCOUNTS & ROLE-BASED ACCESS CONTROL
  // ----------------------------------------------------

  private val _users = MutableStateFlow<Map<String, UserAccount>>(
    initialUsers.associateBy { it.id }
  )

  // In-memory store of pending registrations to preserve original Firebase UID and profile data
  // if Firestore server acknowledgment is delayed or needs retry.
  private val _pendingRegistrations = ConcurrentHashMap<String, UserAccount>()

  private val _allUsersList = MutableStateFlow<List<UserAccount>>(initialUsers)
  val allUsers: StateFlow<List<UserAccount>> = _allUsersList.asStateFlow()
  val userAccounts: StateFlow<List<UserAccount>> = _allUsersList.asStateFlow()

  // Active Authenticated User ID (Starts unauthenticated; never assumes mock user)
  private val _currentUserId = MutableStateFlow<String?>(null)
  val currentUserId: StateFlow<String?> = _currentUserId.asStateFlow()

  private val _currentUser = MutableStateFlow<UserAccount?>(null)
  val currentUser: StateFlow<UserAccount?> = _currentUser.asStateFlow()

  private val _adminNotificationLogs = MutableStateFlow<List<AdminNotificationLog>>(emptyList())
  val adminNotificationLogs: StateFlow<List<AdminNotificationLog>> = _adminNotificationLogs.asStateFlow()

  // Dynamically mapped student profile for current authenticated user
  private val _studentProfile = MutableStateFlow(
    StudentProfile(
      studentName = "Not Signed In",
      role = "Unauthenticated",
      institution = "Nursing Academic Consortium",
      studentId = "",
      bookmarkedBookIds = emptySet(),
      savedPaperIds = emptySet(),
      savedMaterialIds = emptySet()
    )
  )
  val studentProfile: StateFlow<StudentProfile> = _studentProfile.asStateFlow()

  private val _notifications = MutableStateFlow<List<LibraryNotification>>(emptyList())
  val notifications: StateFlow<List<LibraryNotification>> = _notifications.asStateFlow()

  private val _isLoadingAdminUsers = MutableStateFlow(false)
  val isLoadingAdminUsers: StateFlow<Boolean> = _isLoadingAdminUsers.asStateFlow()

  private val _adminUsersError = MutableStateFlow<String?>(null)
  val adminUsersError: StateFlow<String?> = _adminUsersError.asStateFlow()

  private val _isLoadingPendingQueue = MutableStateFlow(false)
  val isLoadingPendingQueue: StateFlow<Boolean> = _isLoadingPendingQueue.asStateFlow()

  private val _pendingQueueError = MutableStateFlow<String?>(null)
  val pendingQueueError: StateFlow<String?> = _pendingQueueError.asStateFlow()

  private val _sessionRevokedReason = MutableStateFlow<String?>(null)
  val sessionRevokedReason: StateFlow<String?> = _sessionRevokedReason.asStateFlow()

  fun clearSessionRevokedReason() {
    _sessionRevokedReason.value = null
  }

  private var pendingResourcesListenerRegistration: ListenerRegistration? = null
  private var usersListenerRegistration: ListenerRegistration? = null
  private var currentUserStatusListenerRegistration: ListenerRegistration? = null
  private var currentUserStatusListenerUid: String? = null
  private var booksListenerRegistration: ListenerRegistration? = null
  private var categoriesListenerRegistration: ListenerRegistration? = null
  private var researchPapersListenerRegistration: ListenerRegistration? = null
  private var researchPapersListenerAdminMode: Boolean? = null
  private var userFeedbackListenerRegistration: ListenerRegistration? = null
  private var userFeedbackListenerUid: String? = null
  private var userFeedbackListenerIsAdmin: Boolean? = null
  private var syllabusListenerRegistration: ListenerRegistration? = null
  private var syllabusListenerAdminMode: Boolean? = null
  private var previousYearPapersListenerRegistration: ListenerRegistration? = null
  private var previousYearPapersListenerAdminMode: Boolean? = null
  private var clinicalSkillsListenerRegistration: ListenerRegistration? = null
  private var clinicalSkillsListenerAdminMode: Boolean? = null
  private var competitiveBooksListenerRegistration: ListenerRegistration? = null
  private var competitiveBooksListenerAdminMode: Boolean? = null
  private var competitiveExamCategoriesListenerRegistration: ListenerRegistration? = null
  private var adminNotificationsListenerRegistration: ListenerRegistration? = null

  @Volatile
  private var isMaintenanceRestricted: Boolean = false

  private fun isActiveVerifiedAdmin(): Boolean {
    val user = _currentUser.value ?: return false
    return user.role == UserRole.ADMIN && user.isActive
  }

  /**
   * Coordinates Firestore resource listeners with Maintenance Mode:
   * - When restricted (non-admin during Maintenance ON): detaches blocked resource listeners
   *   so Firestore PERMISSION_DENIED errors never crash or leave dead non-null registrations,
   *   while preserving user session, `/users/{uid}` status listener, and local downloads.
   * - When unrestricted (Maintenance OFF or verified Admin): cleanly re-attaches resource
   *   listeners so normal library access resumes immediately without app restart or reinstall.
   */
  fun setMaintenanceRestricted(restricted: Boolean) {
    val previous = isMaintenanceRestricted
    isMaintenanceRestricted = restricted
    if (restricted) {
      pauseNonAdminResourceListenersForMaintenance()
    } else if (previous) {
      resumeResourceListenersAfterMaintenance()
    }
  }

  private fun pauseNonAdminResourceListenersForMaintenance() {
    try {
      booksListenerRegistration?.remove()
      booksListenerRegistration = null
    } catch (_: Exception) {}
    try {
      categoriesListenerRegistration?.remove()
      categoriesListenerRegistration = null
    } catch (_: Exception) {}
    detachResearchPapersListener()
    detachUserFeedbackListener()
    detachSyllabusListener()
    detachPreviousYearPapersListener()
    detachClinicalSkillsListener()
    detachCompetitiveBooksListener()
    detachCompetitiveExamCategoriesListener()

    _isLoadingBooks.value = false
    _booksError.value = null
    _isLoadingResearchPapers.value = false
    _researchPapersError.value = null
    _isLoadingSyllabus.value = false
    _syllabusError.value = null
    _isLoadingPreviousYearPapers.value = false
    _previousYearPapersError.value = null
    _isLoadingClinicalSkills.value = false
    _clinicalSkillsError.value = null
    _isLoadingCompetitiveBooks.value = false
    _competitiveBooksError.value = null
    _isLoadingCompetitiveExamCategories.value = false
    _competitiveExamCategoriesError.value = null
    _isLoadingUserFeedback.value = false
    _userFeedbackError.value = null
  }

  private fun resumeResourceListenersAfterMaintenance() {
    if (!useCloudBackend) return
    _booksError.value = null
    _researchPapersError.value = null
    _syllabusError.value = null
    _previousYearPapersError.value = null
    _clinicalSkillsError.value = null
    _competitiveBooksError.value = null
    _competitiveExamCategoriesError.value = null
    _userFeedbackError.value = null

    if (booksListenerRegistration == null || categoriesListenerRegistration == null) {
      initFirestoreListeners()
    }
    val activeUser = _currentUser.value
    if (activeUser != null && activeUser.isActive) {
      attachCurrentUserStatusListener(activeUser.id)
      if (activeUser.role == UserRole.ADMIN) {
        attachAdminListeners()
      } else {
        detachAdminListeners()
      }
      attachResearchPapersListener()
      attachUserFeedbackListener()
      attachSyllabusListener()
      attachPreviousYearPapersListener()
      attachClinicalSkillsListener()
      attachCompetitiveBooksListener()
      attachCompetitiveExamCategoriesListener()
      if (!hasLoadedCloudBooks) {
        coroutineScope.launch {
          try {
            refreshBooksSuspend()
          } catch (_: Exception) {}
        }
      }
    }
  }

  init {
    if (initialCloudMode) {
      // Never leak mock books, users, pending items, live research papers, syllabus, PYQs, clinical videos, or feedback when connected to live Firebase
      _books.value = emptyList()
      _pendingResources.value = emptyList()
      _users.value = emptyMap()
      _allUsersList.value = emptyList()
      _researchPapers.value = emptyList()
      _userFeedback.value = emptyList()
      _syllabusEntries.value = emptyList()
      _previousYearPapers.value = emptyList()
      _clinicalSkillVideos.value = emptyList()
      _competitiveBooks.value = emptyList()
      _competitiveExamCategories.value = CompetitiveBooksCatalog.defaultCategories
      syncCategoryBookCounts()
    }
    initFirestoreListeners()
  }

  private fun detachPublicListeners() {
    try {
      booksListenerRegistration?.remove()
      booksListenerRegistration = null
    } catch (_: Exception) {}
    try {
      categoriesListenerRegistration?.remove()
      categoriesListenerRegistration = null
    } catch (_: Exception) {}
    detachResearchPapersListener()
    detachUserFeedbackListener()
    detachSyllabusListener()
    detachPreviousYearPapersListener()
    detachClinicalSkillsListener()
    detachCompetitiveBooksListener()
    detachCompetitiveExamCategoriesListener()
    detachCurrentUserStatusListener()
  }

  private fun detachCurrentUserStatusListener() {
    try {
      currentUserStatusListenerRegistration?.remove()
      currentUserStatusListenerRegistration = null
      currentUserStatusListenerUid = null
    } catch (_: Exception) {}
  }

  /**
   * Monitors the authenticated user's /users/{uid} document in real time so that if an
   * administrator deactivates the account (including while the user restored a session offline
   * from Firestore cache), access is revoked immediately once server state arrives.
   */
  private fun attachCurrentUserStatusListener(uid: String) {
    val fs = cloudFirestore ?: return
    if (uid.isBlank()) return
    if (currentUserStatusListenerRegistration != null && currentUserStatusListenerUid == uid) {
      return
    }
    detachCurrentUserStatusListener()
    currentUserStatusListenerUid = uid
    try {
      currentUserStatusListenerRegistration = fs.collection("users").document(uid)
        .addSnapshotListener { snapshot, error ->
          if (error != null) {
            Log.w(TAG, "Current user status listener notice for /users/$uid: ${error.message}")
            val fse = error as? FirebaseFirestoreException
            val isAuthError = fse?.code == FirebaseFirestoreException.Code.UNAUTHENTICATED ||
              fse?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
            if (isAuthError && useCloudBackend && _currentUserId.value == uid) {
              if (resolveActiveAuthUid() == null) {
                handleRuntimeAuthUserChange(null)
              } else {
                // Re-verify live token & server profile so disabled/revoked accounts cannot stay active
                coroutineScope.launch {
                  verifyActiveUserStatusOnResume()
                }
              }
            }
            return@addSnapshotListener
          }
          if (snapshot == null) return@addSnapshotListener
          if (!snapshot.exists()) {
            // Only revoke if confirmed from server (not an uncached initial local snapshot)
            if (!snapshot.metadata.isFromCache && _currentUserId.value == uid) {
              Log.w(TAG, "Active user profile /users/$uid no longer exists on server. Revoking session.")
              revokeSessionForDeactivation("Your account profile is no longer available. Please sign in again.")
            }
            return@addSnapshotListener
          }
          val parsed = parseUserAccount(snapshot) ?: return@addSnapshotListener
          if (parsed.id != uid) {
            Log.w(TAG, "Active user status listener UID mismatch for /users/$uid. Revoking session.")
            revokeSessionForDeactivation("Security mismatch verifying account status. Please sign in again.")
            return@addSnapshotListener
          }
          if (!parsed.isActive) {
            Log.w(TAG, "Active user /users/$uid was deactivated by an administrator. Revoking session immediately.")
            revokeSessionForDeactivation(ACCOUNT_DISABLED_MESSAGE)
            return@addSnapshotListener
          }
          if (_currentUserId.value == uid) {
            if (!snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites()) {
              lastSyncedUserProfilePayloads[parsed.id] = buildProfileSyncPayload(parsed)
            }
            _users.update { it + (uid to parsed) }
            syncActiveUserState()
          }
        }
    } catch (e: Exception) {
      Log.w(TAG, "Failed attaching current user status listener for /users/$uid: ${e.message}")
    }
  }

  /**
   * Re-verifies the active authenticated user's Firebase Auth token and Firestore `/users/{uid}`
   * `isActive` status against the server (e.g. on `ON_RESUME` or after a listener auth error).
   *
   * Safety guarantees:
   * - Guarded by session generation and UID so stale checks never revoke a newer account session.
   * - Immediately revokes session and clears Remember Login if disabled, deleted, or UID mismatched.
   * - Preserves session without falsely logging out on transient offline/network failures.
   *
   * @return `true` if session remains allowed (verified active, offline transient, or not applicable),
   *   `false` if session was revoked due to disablement, deletion, or security mismatch.
   */
  suspend fun verifyActiveUserStatusOnResume(): Boolean {
    val activeUid = _currentUserId.value ?: return true
    val backend = resolveStartupBackend() ?: return true
    val checkGen = synchronized(authSessionLock) { authSessionGeneration.get() }

    fun isStillSameSession(): Boolean {
      return synchronized(authSessionLock) {
        authSessionGeneration.get() == checkGen && _currentUserId.value == activeUid
      }
    }

    val currentAuthUser = backend.resolveCurrentUser(waitForHydration = false)
    if (currentAuthUser == null || currentAuthUser.uid != activeUid) {
      if (isStillSameSession()) {
        handleRuntimeAuthUserChange(currentAuthUser?.uid)
        return false
      }
      return true
    }

    when (val tokenCheck = backend.verifyAuthToken(forceRefresh = false)) {
      is AuthTokenCheckResult.Valid -> Unit
      is AuthTokenCheckResult.InvalidAccount -> {
        if (isStillSameSession()) {
          Log.w(TAG, "Resume auth check revoked session for $activeUid: ${tokenCheck.reason}")
          revokeSessionForDeactivation(tokenCheck.reason)
          return false
        }
        return true
      }
      is AuthTokenCheckResult.TransientNetworkError -> {
        Log.w(TAG, "Resume auth check hit transient network error for $activeUid; keeping session guarded offline.")
        return true
      }
    }

    if (!isStillSameSession()) return true

    var profileResult = backend.fetchUserProfile(activeUid, preferCacheOnly = false)
    if (profileResult is ProfileFetchResult.PermissionOrAuthError) {
      when (val retryToken = backend.verifyAuthToken(forceRefresh = true)) {
        is AuthTokenCheckResult.Valid -> {
          if (!isStillSameSession()) return true
          profileResult = backend.fetchUserProfile(activeUid, preferCacheOnly = false)
        }
        is AuthTokenCheckResult.InvalidAccount -> {
          if (isStillSameSession()) {
            Log.w(TAG, "Resume forced token refresh revoked session for $activeUid: ${retryToken.reason}")
            revokeSessionForDeactivation(retryToken.reason)
            return false
          }
          return true
        }
        is AuthTokenCheckResult.TransientNetworkError -> return true
      }
    }

    if (!isStillSameSession()) return true

    return when (profileResult) {
      is ProfileFetchResult.Found -> {
        val account = profileResult.account
        when {
          account.id != activeUid -> {
            revokeSessionForDeactivation("Security mismatch verifying account status. Please sign in again.")
            false
          }
          !account.isActive -> {
            Log.w(TAG, "Resume server check detected disabled account /users/$activeUid. Revoking session.")
            revokeSessionForDeactivation(ACCOUNT_DISABLED_MESSAGE)
            false
          }
          else -> {
            _users.update { it + (activeUid to account) }
            syncActiveUserState()
            true
          }
        }
      }
      is ProfileFetchResult.NotFound -> {
        revokeSessionForDeactivation("Your account profile is no longer available. Please sign in again.")
        false
      }
      is ProfileFetchResult.PermissionOrAuthError -> {
        Log.w(TAG, "Resume server read denied for /users/$activeUid [${profileResult.code}]")
        revokeSessionForDeactivation("Your account access could not be verified. Please sign in again.")
        false
      }
      is ProfileFetchResult.ParseError,
      is ProfileFetchResult.TransientError -> true
    }
  }

  internal fun resolveActiveAuthUid(): String? {
    authUidProviderOverride?.let { return it() }
    return cloudAuth?.currentUser?.uid
  }

  private fun advanceAuthSessionGeneration(): Long {
    return synchronized(authSessionLock) {
      authSessionGeneration.incrementAndGet()
    }
  }

  private fun cancelPendingLogoutAsync(): Job? {
    return synchronized(authSessionLock) {
      authSessionGeneration.incrementAndGet()
      val prior = pendingLogoutJob
      pendingLogoutJob = null
      prior?.cancel()
      prior
    }
  }

  private suspend fun cancelPendingLogout(awaitCompletion: Boolean = false) {
    val prior = cancelPendingLogoutAsync() ?: return
    if (awaitCompletion) {
      runCatching {
        kotlinx.coroutines.withTimeoutOrNull(logoutJoinTimeoutMs) {
          prior.join()
        }
      }
    }
  }

  internal fun attachRuntimeAuthStateListener() {
    if (!useCloudBackend) return
    val auth = cloudAuth ?: return
    synchronized(authSessionLock) {
      if (runtimeAuthStateListener != null && runtimeAuthStateListenerAuth === auth) {
        return
      }
      detachRuntimeAuthStateListenerLocked()
      val listener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { firebaseAuth ->
        handleRuntimeAuthUserChange(firebaseAuth.currentUser?.uid)
      }
      runtimeAuthStateListener = listener
      runtimeAuthStateListenerAuth = auth
      try {
        auth.addAuthStateListener(listener)
      } catch (e: Exception) {
        runtimeAuthStateListener = null
        runtimeAuthStateListenerAuth = null
        Log.w(TAG, "Failed registering runtime AuthStateListener: ${e.message}")
      }
    }
  }

  private fun detachRuntimeAuthStateListenerLocked() {
    val listener = runtimeAuthStateListener
    val auth = runtimeAuthStateListenerAuth
    runtimeAuthStateListener = null
    runtimeAuthStateListenerAuth = null
    if (listener != null && auth != null) {
      try {
        auth.removeAuthStateListener(listener)
      } catch (_: Exception) {}
    }
  }

  internal fun detachRuntimeAuthStateListener() {
    synchronized(authSessionLock) {
      detachRuntimeAuthStateListenerLocked()
    }
  }

  internal fun clearRuntimeAuthStateListener() {
    detachRuntimeAuthStateListener()
  }

  internal fun handleRuntimeAuthUserChange(currentAuthUid: String?) {
    val activeUiUid = _currentUserId.value ?: return
    if (currentAuthUid.isNullOrBlank()) {
      Log.w(TAG, "Runtime AuthStateListener reported signed-out state while UI session $activeUiUid was active. Clearing local session.")
      clearSessionStateForExternalAuthChange("Your authentication session expired. Please sign in again.")
    } else if (currentAuthUid != activeUiUid) {
      Log.w(TAG, "Runtime AuthStateListener UID mismatch (auth=$currentAuthUid vs ui=$activeUiUid). Clearing local session.")
      clearSessionStateForExternalAuthChange("Your signed-in account changed. Please sign in again.")
    }
  }

  private fun performGuardedSignOut(logoutGen: Long, expectedUid: String?) {
    val shouldSignOut = synchronized(authSessionLock) {
      if (authSessionGeneration.get() != logoutGen) return@synchronized false
      if (_currentUserId.value != null) return@synchronized false
      val currentAuthUid = resolveActiveAuthUid()
      if (!expectedUid.isNullOrBlank() && !currentAuthUid.isNullOrBlank() && currentAuthUid != expectedUid) {
        return@synchronized false
      }
      true
    }
    if (!shouldSignOut) {
      Log.i(TAG, "Skipping stale signOut for gen=$logoutGen because a newer auth session is active.")
      return
    }
    try {
      startupSessionBackendOverride?.signOut()
      val override = signOutActionOverride
      if (override != null) {
        override(expectedUid)
      } else if (useCloudBackend) {
        FirebaseConfig.auth?.signOut()
      }
    } catch (e: Exception) {
      Log.w(TAG, "Firebase signOut notice: ${e.message}")
    } finally {
      synchronized(authSessionLock) {
        if (authSessionGeneration.get() == logoutGen) {
          pendingLogoutJob = null
        }
      }
    }
  }

  private fun clearLocalSessionState() {
    detachRuntimeAuthStateListener()
    detachAdminListeners()
    detachResearchPapersListener()
    detachUserFeedbackListener()
    detachSyllabusListener()
    detachPreviousYearPapersListener()
    detachClinicalSkillsListener()
    detachCompetitiveBooksListener()
    detachCompetitiveExamCategoriesListener()
    detachCurrentUserStatusListener()
    pushNotifications.detachAllListenersAndClear()
    AppPreferences.clearSession()
    _currentUserId.value = null
    _adminUsersError.value = null
    _pendingQueueError.value = null
    _researchPapersError.value = null
    _userFeedbackError.value = null
    _syllabusError.value = null
    _previousYearPapersError.value = null
    _clinicalSkillsError.value = null
    _competitiveBooksError.value = null
    _competitiveExamCategoriesError.value = null
    confirmedDeletedIdsByCollection.clear()
    lastSyncedUserProfilePayloads.clear()
    _isLoadingResearchPapers.value = false
    _isLoadingUserFeedback.value = false
    _isLoadingSyllabus.value = false
    _isLoadingPreviousYearPapers.value = false
    _isLoadingClinicalSkills.value = false
    _isLoadingCompetitiveBooks.value = false
    _isLoadingCompetitiveExamCategories.value = false
    if (useCloudBackend) {
      hasLoadedCloudResearchPapers = false
      hasLoadedCloudSyllabus = false
      hasLoadedCloudPreviousYearPapers = false
      hasLoadedCloudClinicalSkills = false
      hasLoadedCloudCompetitiveBooks = false
      hasServerCompetitiveBooksSnapshot = false
      hasLoadedCloudCompetitiveExamCategories = false
      // Clear cached private user records, admin review queue, live research papers, syllabus, PYQs, clinical videos, competitive books, and user feedback on logout
      _pendingResources.value = emptyList()
      _users.value = emptyMap()
      _researchPapers.value = emptyList()
      _userFeedback.value = emptyList()
      _syllabusEntries.value = emptyList()
      _previousYearPapers.value = emptyList()
      _clinicalSkillVideos.value = emptyList()
      _competitiveBooks.value = emptyList()
      _competitiveExamCategories.value = CompetitiveBooksCatalog.defaultCategories
      if (booksListenerRegistration == null) {
        initFirestoreListeners()
      }
    }
    syncActiveUserState()
  }

  private fun clearSessionStateForExternalAuthChange(reason: String) {
    synchronized(authSessionLock) {
      authSessionGeneration.incrementAndGet()
      pendingLogoutJob?.cancel()
      pendingLogoutJob = null
    }
    clearLocalSessionState()
    _sessionRevokedReason.value = reason
  }

  internal fun revokeSessionForDeactivation(reason: String) {
    logout()
    _sessionRevokedReason.value = reason
  }

  internal fun parseIsActiveValue(raw: Any?): Boolean {
    if (raw == null) return true
    return when (raw) {
      is Boolean -> raw
      is Number -> raw.toInt() != 0
      is String -> when (raw.trim().lowercase(Locale.US)) {
        "true", "1", "active", "enabled" -> true
        "false", "0", "inactive", "disabled", "deactivated" -> false
        else -> false
      }
      else -> false
    }
  }

  private fun parseIsActiveSafely(doc: DocumentSnapshot): Boolean =
    parseIsActiveValue(doc.get("isActive"))

  private fun detachResearchPapersListener() {
    try {
      researchPapersListenerRegistration?.remove()
      researchPapersListenerRegistration = null
      researchPapersListenerAdminMode = null
    } catch (_: Exception) {}
  }

  private fun detachSyllabusListener() {
    try {
      syllabusListenerRegistration?.remove()
      syllabusListenerRegistration = null
      syllabusListenerAdminMode = null
    } catch (_: Exception) {}
  }

  private fun detachPreviousYearPapersListener() {
    try {
      previousYearPapersListenerRegistration?.remove()
      previousYearPapersListenerRegistration = null
      previousYearPapersListenerAdminMode = null
    } catch (_: Exception) {}
  }

  private fun detachClinicalSkillsListener() {
    try {
      clinicalSkillsListenerRegistration?.remove()
      clinicalSkillsListenerRegistration = null
      clinicalSkillsListenerAdminMode = null
    } catch (_: Exception) {}
  }

  private fun detachCompetitiveBooksListener(resetServerSnapshot: Boolean = true) {
    try {
      competitiveBooksListenerRegistration?.remove()
      competitiveBooksListenerRegistration = null
      competitiveBooksListenerAdminMode = null
      if (resetServerSnapshot) {
        hasServerCompetitiveBooksSnapshot = false
      }
    } catch (_: Exception) {}
  }

  private fun detachCompetitiveExamCategoriesListener() {
    try {
      competitiveExamCategoriesListenerRegistration?.remove()
      competitiveExamCategoriesListenerRegistration = null
    } catch (_: Exception) {}
  }

  private fun detachUserFeedbackListener() {
    try {
      userFeedbackListenerRegistration?.remove()
      userFeedbackListenerRegistration = null
      userFeedbackListenerUid = null
      userFeedbackListenerIsAdmin = null
    } catch (_: Exception) {}
  }

  /**
   * Attaches role-scoped real-time listener for /user_feedback:
   * - Active ADMIN: full collection (all student & teacher requests/suggestions)
   * - Active STUDENT / TEACHER: strictly where submittedByUid == activeUser.id (matches Firestore Rules)
   */
  fun attachUserFeedbackListener() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value ?: return
    if (!activeUser.isActive) return
    val isAdminUser = activeUser.role == UserRole.ADMIN
    if (isMaintenanceRestricted && !isAdminUser) return
    if (
      userFeedbackListenerRegistration != null &&
      userFeedbackListenerUid == activeUser.id &&
      userFeedbackListenerIsAdmin == isAdminUser
    ) {
      return
    }
    detachUserFeedbackListener()
    userFeedbackListenerUid = activeUser.id
    userFeedbackListenerIsAdmin = isAdminUser

    try {
      val query = if (isAdminUser) {
        fs.collection("user_feedback")
      } else {
        fs.collection("user_feedback").whereEqualTo("submittedByUid", activeUser.id)
      }
      userFeedbackListenerRegistration = query.addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          val code = fse?.code?.name ?: "ERROR"
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            detachUserFeedbackListener()
            if (isMaintenanceRestricted) {
              Log.w(TAG, "Suppressed /user_feedback PERMISSION_DENIED during Maintenance Mode.")
              return@addSnapshotListener
            }
          }
          val msg = "Cloud Firestore /user_feedback listener failed [$code]: ${error.message}"
          Log.w(TAG, msg)
          _userFeedbackError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val items = snapshot.documents
            .mapNotNull { parseUserFeedback(it) }
            .filter { isAdminUser || it.submittedByUid == activeUser.id }
            .sortedByDescending { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
          _userFeedback.value = items
          _userFeedbackError.value = null
          Log.i(TAG, "Synced ${items.size} user_feedback records from Cloud Firestore (admin=$isAdminUser)")
        }
      }
    } catch (e: Exception) {
      val msg = "Failed attaching /user_feedback listener: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _userFeedbackError.value = msg
    }
  }

  suspend fun refreshUserFeedbackSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _userFeedbackError.value = null
      return Result.success(Unit)
    }

    val fs = cloudFirestore ?: run {
      val msg = "Cloud Firestore is unavailable."
      _userFeedbackError.value = msg
      return Result.failure(IllegalStateException(msg))
    }
    val activeUser = _currentUser.value ?: run {
      val msg = "Sign in required to load book requests and suggestions."
      _userFeedbackError.value = msg
      return Result.failure(SecurityException(msg))
    }
    if (!activeUser.isActive) {
      val msg = "Account is inactive."
      _userFeedbackError.value = msg
      return Result.failure(SecurityException(msg))
    }
    val isAdminUser = activeUser.role == UserRole.ADMIN

    _isLoadingUserFeedback.value = true
    return try {
      val query = if (isAdminUser) {
        fs.collection("user_feedback")
      } else {
        fs.collection("user_feedback").whereEqualTo("submittedByUid", activeUser.id)
      }
      val snapshot = withTimeout(15000L) {
        query.get(Source.SERVER).awaitResult()
      }
      val items = snapshot.documents
        .mapNotNull { parseUserFeedback(it) }
        .filter { isAdminUser || it.submittedByUid == activeUser.id }
        .sortedByDescending { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
      _userFeedback.value = items
      _userFeedbackError.value = null
      attachUserFeedbackListener()
      Result.success(Unit)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = "Cloud Firestore /user_feedback read failed [${fse.code.name}]: ${fse.message}"
      Log.e(TAG, msg, fse)
      _userFeedbackError.value = msg
      Result.failure(Exception(msg, fse))
    } catch (e: Exception) {
      val msg = "Failed to load /user_feedback from Cloud Firestore: ${e.message ?: "Network error"}"
      Log.e(TAG, msg, e)
      _userFeedbackError.value = msg
      Result.failure(Exception(msg, e))
    } finally {
      _isLoadingUserFeedback.value = false
    }
  }

  /**
   * Attaches role-scoped real-time listener for /research_papers:
   * - Active ADMIN: full collection (DRAFT + PUBLISHED)
   * - Active STUDENT / TEACHER: strictly status == PUBLISHED query (matches Firestore Rules)
   * - Never mixes bundled sample papers into live Firestore records or falls back on error.
   */
  fun attachResearchPapersListener() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value ?: return
    val isAdminUser = activeUser.role == UserRole.ADMIN && activeUser.isActive
    if (isMaintenanceRestricted && !isAdminUser) return
    if (researchPapersListenerRegistration != null && researchPapersListenerAdminMode == isAdminUser) {
      return
    }
    detachResearchPapersListener()
    researchPapersListenerAdminMode = isAdminUser
    if (!hasLoadedCloudResearchPapers) {
      _isLoadingResearchPapers.value = true
      _researchPapersError.value = null
    }

    try {
      val query = if (isAdminUser) {
        fs.collection("research_papers")
      } else {
        fs.collection("research_papers").whereEqualTo("status", ResearchPaperStatus.PUBLISHED.name)
      }
      researchPapersListenerRegistration = query.addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          val code = fse?.code?.name ?: "ERROR"
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            detachResearchPapersListener()
            if (isMaintenanceRestricted) {
              _isLoadingResearchPapers.value = false
              Log.w(TAG, "Suppressed /research_papers PERMISSION_DENIED during Maintenance Mode.")
              return@addSnapshotListener
            }
          }
          val msg = "Cloud Firestore /research_papers listener failed [$code]: ${error.message}"
          Log.w(TAG, msg)
          _isLoadingResearchPapers.value = false
          _researchPapersError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val isFromCache = snapshot.metadata.isFromCache
          val cloudPapers = filterConfirmedDeleted(
            collection = "research_papers",
            items = snapshot.documents
              .mapNotNull { parseResearchPaper(it) }
              .filter { isAdminUser || it.status == ResearchPaperStatus.PUBLISHED },
            isFromCache = isFromCache,
            idSelector = { it.id }
          ).sortedWith(
            compareByDescending<ResearchPaper> { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
              .thenByDescending { it.publicationYear }
              .thenBy { it.title }
          )
          hasLoadedCloudResearchPapers = true
          _researchPapers.value = cloudPapers
          _isLoadingResearchPapers.value = false
          _researchPapersError.value = null
          Log.i(TAG, "Synced ${cloudPapers.size} research papers from Cloud Firestore (admin=$isAdminUser, fromCache=$isFromCache)")
        }
      }
    } catch (e: Exception) {
      val msg = "Failed attaching /research_papers listener: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _isLoadingResearchPapers.value = false
      _researchPapersError.value = msg
    }
  }

  suspend fun refreshResearchPapersSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _researchPapersError.value = null
      return Result.success(Unit)
    }

    val fs = cloudFirestore ?: run {
      val msg = "Cloud Firestore is unavailable."
      _researchPapersError.value = msg
      return Result.failure(IllegalStateException(msg))
    }
    val activeUser = _currentUser.value ?: run {
      val msg = "Sign in required to load research papers."
      _researchPapersError.value = msg
      return Result.failure(SecurityException(msg))
    }
    val isAdminUser = activeUser.role == UserRole.ADMIN && activeUser.isActive

    _isLoadingResearchPapers.value = true
    return try {
      val query = if (isAdminUser) {
        fs.collection("research_papers")
      } else {
        fs.collection("research_papers").whereEqualTo("status", ResearchPaperStatus.PUBLISHED.name)
      }
      val snapshot = withTimeout(15000L) {
        query.get(Source.SERVER).awaitResult()
      }
      val cloudPapers = snapshot.documents
        .mapNotNull { parseResearchPaper(it) }
        .filter { isAdminUser || it.status == ResearchPaperStatus.PUBLISHED }
        .sortedWith(
          compareByDescending<ResearchPaper> { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
            .thenByDescending { it.publicationYear }
            .thenBy { it.title }
        )
      hasLoadedCloudResearchPapers = true
      _researchPapers.value = cloudPapers
      _researchPapersError.value = null
      attachResearchPapersListener()
      Result.success(Unit)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = "Cloud Firestore /research_papers read failed [${fse.code.name}]: ${fse.message}"
      Log.e(TAG, msg, fse)
      _researchPapersError.value = msg
      Result.failure(Exception(msg, fse))
    } catch (e: Exception) {
      val msg = "Failed to load /research_papers from Cloud Firestore: ${e.message ?: "Network error"}"
      Log.e(TAG, msg, e)
      _researchPapersError.value = msg
      Result.failure(Exception(msg, e))
    } finally {
      _isLoadingResearchPapers.value = false
    }
  }

  internal fun markCloudResearchPapersLoading() {
    _isLoadingResearchPapers.value = true
    _researchPapersError.value = null
  }

  internal fun markCloudResearchPapersError(message: String) {
    _isLoadingResearchPapers.value = false
    _researchPapersError.value = message
  }

  internal fun applyCloudResearchPapers(papers: List<ResearchPaper>) {
    hasLoadedCloudResearchPapers = true
    _researchPapers.value = papers
      .filterNot { it.isSampleReference }
      .distinctBy { it.id }
      .sortedWith(
        compareByDescending<ResearchPaper> { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
          .thenByDescending { it.publicationYear }
          .thenBy { it.title }
      )
    _isLoadingResearchPapers.value = false
    _researchPapersError.value = null
  }

  private fun sortSyllabusEntries(entries: List<SyllabusEntry>): List<SyllabusEntry> {
    return entries.sortedWith(
      compareBy<SyllabusEntry> { it.programme.ordinal }
        .thenBy { it.semester ?: Int.MAX_VALUE }
        .thenBy { it.academicYear ?: Int.MAX_VALUE }
        .thenBy { it.specialty.lowercase(Locale.US) }
        .thenBy { it.title.lowercase(Locale.US) }
    )
  }

  /**
   * Attaches role-scoped real-time listener for /syllabus:
   * - Active ADMIN: full collection (DRAFT + PUBLISHED)
   * - Active STUDENT / TEACHER: strictly status == PUBLISHED query (matches Firestore Rules)
   */
  fun attachSyllabusListener() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value ?: return
    val isAdminUser = activeUser.role == UserRole.ADMIN && activeUser.isActive
    if (isMaintenanceRestricted && !isAdminUser) return
    if (syllabusListenerRegistration != null && syllabusListenerAdminMode == isAdminUser) {
      return
    }
    detachSyllabusListener()
    syllabusListenerAdminMode = isAdminUser
    if (!hasLoadedCloudSyllabus) {
      _isLoadingSyllabus.value = true
      _syllabusError.value = null
    }

    try {
      val query = if (isAdminUser) {
        fs.collection("syllabus")
      } else {
        fs.collection("syllabus").whereEqualTo("status", SyllabusStatus.PUBLISHED.name)
      }
      syllabusListenerRegistration = query.addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          val code = fse?.code?.name ?: "ERROR"
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            detachSyllabusListener()
            if (isMaintenanceRestricted) {
              _isLoadingSyllabus.value = false
              Log.w(TAG, "Suppressed /syllabus PERMISSION_DENIED during Maintenance Mode.")
              return@addSnapshotListener
            }
          }
          val msg = "Cloud Firestore /syllabus listener failed [$code]: ${error.message}"
          Log.w(TAG, msg)
          _isLoadingSyllabus.value = false
          _syllabusError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val isFromCache = snapshot.metadata.isFromCache
          val cloudSyllabus = sortSyllabusEntries(
            filterConfirmedDeleted(
              collection = "syllabus",
              items = snapshot.documents
                .mapNotNull { parseSyllabusEntry(it) }
                .filter { isAdminUser || it.status == SyllabusStatus.PUBLISHED },
              isFromCache = isFromCache,
              idSelector = { it.id }
            )
          )
          hasLoadedCloudSyllabus = true
          _syllabusEntries.value = cloudSyllabus
          _isLoadingSyllabus.value = false
          _syllabusError.value = null
          Log.i(TAG, "Synced ${cloudSyllabus.size} syllabus entries from Cloud Firestore (admin=$isAdminUser, fromCache=$isFromCache)")
        }
      }
    } catch (e: Exception) {
      val msg = "Failed attaching /syllabus listener: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _isLoadingSyllabus.value = false
      _syllabusError.value = msg
    }
  }

  suspend fun refreshSyllabusSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _syllabusError.value = null
      return Result.success(Unit)
    }

    val fs = cloudFirestore ?: run {
      val msg = "Cloud Firestore is unavailable."
      _syllabusError.value = msg
      return Result.failure(IllegalStateException(msg))
    }
    val activeUser = _currentUser.value ?: run {
      val msg = "Sign in required to load syllabus entries."
      _syllabusError.value = msg
      return Result.failure(SecurityException(msg))
    }
    val isAdminUser = activeUser.role == UserRole.ADMIN && activeUser.isActive

    _isLoadingSyllabus.value = true
    return try {
      val query = if (isAdminUser) {
        fs.collection("syllabus")
      } else {
        fs.collection("syllabus").whereEqualTo("status", SyllabusStatus.PUBLISHED.name)
      }
      val snapshot = withTimeout(15000L) {
        query.get(Source.SERVER).awaitResult()
      }
      val cloudSyllabus = sortSyllabusEntries(
        snapshot.documents
          .mapNotNull { parseSyllabusEntry(it) }
          .filter { isAdminUser || it.status == SyllabusStatus.PUBLISHED }
      )
      hasLoadedCloudSyllabus = true
      _syllabusEntries.value = cloudSyllabus
      _syllabusError.value = null
      attachSyllabusListener()
      Result.success(Unit)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = "Cloud Firestore /syllabus read failed [${fse.code.name}]: ${fse.message}"
      Log.e(TAG, msg, fse)
      _syllabusError.value = msg
      Result.failure(Exception(msg, fse))
    } catch (e: Exception) {
      val msg = "Failed to load /syllabus from Cloud Firestore: ${e.message ?: "Network error"}"
      Log.e(TAG, msg, e)
      _syllabusError.value = msg
      Result.failure(Exception(msg, e))
    } finally {
      _isLoadingSyllabus.value = false
    }
  }

  internal fun markCloudSyllabusLoading() {
    _isLoadingSyllabus.value = true
    _syllabusError.value = null
  }

  internal fun markCloudSyllabusError(message: String) {
    _isLoadingSyllabus.value = false
    _syllabusError.value = message
  }

  internal fun applyCloudSyllabusEntries(entries: List<SyllabusEntry>) {
    hasLoadedCloudSyllabus = true
    _syllabusEntries.value = sortSyllabusEntries(entries.distinctBy { it.id })
    _isLoadingSyllabus.value = false
    _syllabusError.value = null
  }

  private fun sortPreviousYearPapers(entries: List<PreviousYearPaper>): List<PreviousYearPaper> {
    return entries.sortedWith(
      compareByDescending<PreviousYearPaper> { it.examYear }
        .thenBy { it.semester }
        .thenByDescending { it.updatedAtMillis }
        .thenBy { it.title.lowercase() }
    )
  }

  /**
   * Attaches role-scoped real-time listener for dedicated `/previous_year_papers` collection:
   * - Active ADMIN: full collection (DRAFT + VERIFIED + PUBLISHED)
   * - Active STUDENT / TEACHER: strictly status == PUBLISHED query
   */
  fun attachPreviousYearPapersListener() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value ?: return
    val authUid = cloudAuth?.currentUser?.uid
    if (useCloudBackend && authUid.isNullOrBlank()) return
    val isAdminUser = activeUser.role == UserRole.ADMIN &&
      activeUser.isActive &&
      (!useCloudBackend || authUid == activeUser.id)
    if (isMaintenanceRestricted && !isAdminUser) return
    if (previousYearPapersListenerRegistration != null && previousYearPapersListenerAdminMode == isAdminUser) {
      return
    }
    detachPreviousYearPapersListener()
    previousYearPapersListenerAdminMode = isAdminUser
    if (!hasLoadedCloudPreviousYearPapers) {
      _isLoadingPreviousYearPapers.value = true
      _previousYearPapersError.value = null
    }

    try {
      val query = if (isAdminUser) {
        fs.collection(COLLECTION_PREVIOUS_YEAR_PAPERS)
      } else {
        fs.collection(COLLECTION_PREVIOUS_YEAR_PAPERS)
          .whereEqualTo("status", PreviousYearPaperStatus.PUBLISHED.name)
      }
      previousYearPapersListenerRegistration = query.addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          val code = fse?.code?.name ?: "ERROR"
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            detachPreviousYearPapersListener()
            if (isMaintenanceRestricted) {
              _isLoadingPreviousYearPapers.value = false
              Log.w(TAG, "Suppressed /$COLLECTION_PREVIOUS_YEAR_PAPERS PERMISSION_DENIED during Maintenance Mode.")
              return@addSnapshotListener
            }
          }
          val msg = if (code == "PERMISSION_DENIED") {
            "Firestore Security Rules currently block reading /$COLLECTION_PREVIOUS_YEAR_PAPERS [PERMISSION_DENIED]."
          } else {
            "Cloud Firestore /$COLLECTION_PREVIOUS_YEAR_PAPERS listener failed [$code]: ${error.message}"
          }
          Log.w(TAG, msg)
          _isLoadingPreviousYearPapers.value = false
          _previousYearPapersError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val isFromCache = snapshot.metadata.isFromCache
          val cloudPapers = sortPreviousYearPapers(
            filterConfirmedDeleted(
              collection = COLLECTION_PREVIOUS_YEAR_PAPERS,
              items = snapshot.documents
                .mapNotNull { parsePreviousYearPaper(it) }
                .filter { isAdminUser || it.isPublished },
              isFromCache = isFromCache,
              idSelector = { it.id }
            )
          )
          hasLoadedCloudPreviousYearPapers = true
          _previousYearPapers.value = cloudPapers
          _isLoadingPreviousYearPapers.value = false
          _previousYearPapersError.value = null
          Log.i(TAG, "Synced ${cloudPapers.size} previous year papers from Cloud Firestore (admin=$isAdminUser, fromCache=$isFromCache)")
        }
      }
    } catch (e: Exception) {
      val msg = "Failed attaching /$COLLECTION_PREVIOUS_YEAR_PAPERS listener: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _isLoadingPreviousYearPapers.value = false
      _previousYearPapersError.value = msg
    }
  }

  suspend fun refreshPreviousYearPapersSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _previousYearPapersError.value = null
      return Result.success(Unit)
    }

    val fs = cloudFirestore ?: run {
      val msg = "Cloud Firestore is unavailable."
      _previousYearPapersError.value = msg
      return Result.failure(IllegalStateException(msg))
    }
    val activeUser = _currentUser.value ?: run {
      val msg = "Sign in required to load previous year question papers."
      _previousYearPapersError.value = msg
      return Result.failure(SecurityException(msg))
    }
    val isAdminUser = activeUser.role == UserRole.ADMIN && activeUser.isActive

    _isLoadingPreviousYearPapers.value = true
    return try {
      val query = if (isAdminUser) {
        fs.collection(COLLECTION_PREVIOUS_YEAR_PAPERS)
      } else {
        fs.collection(COLLECTION_PREVIOUS_YEAR_PAPERS)
          .whereEqualTo("status", PreviousYearPaperStatus.PUBLISHED.name)
      }
      val snapshot = withTimeout(15000L) {
        query.get(Source.SERVER).awaitResult()
      }
      val cloudPapers = sortPreviousYearPapers(
        snapshot.documents
          .mapNotNull { parsePreviousYearPaper(it) }
          .filter { isAdminUser || it.isPublished }
      )
      hasLoadedCloudPreviousYearPapers = true
      _previousYearPapers.value = cloudPapers
      _previousYearPapersError.value = null
      attachPreviousYearPapersListener()
      Result.success(Unit)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        "Firestore Security Rules currently block reading /$COLLECTION_PREVIOUS_YEAR_PAPERS [PERMISSION_DENIED]."
      } else {
        "Cloud Firestore /$COLLECTION_PREVIOUS_YEAR_PAPERS read failed [${fse.code.name}]: ${fse.message}"
      }
      Log.e(TAG, msg, fse)
      _previousYearPapersError.value = msg
      Result.failure(Exception(msg, fse))
    } catch (e: Exception) {
      val msg = "Failed to load /$COLLECTION_PREVIOUS_YEAR_PAPERS from Cloud Firestore: ${e.message ?: "Network error"}"
      Log.e(TAG, msg, e)
      _previousYearPapersError.value = msg
      Result.failure(Exception(msg, e))
    } finally {
      _isLoadingPreviousYearPapers.value = false
    }
  }

  /** Applies live Cloud Firestore previous_year_papers records (used by sync & unit tests). */
  fun applyCloudPreviousYearPapers(papers: List<PreviousYearPaper>) {
    hasLoadedCloudPreviousYearPapers = true
    _previousYearPapers.value = sortPreviousYearPapers(papers.distinctBy { it.id })
    _isLoadingPreviousYearPapers.value = false
    _previousYearPapersError.value = null
  }

  fun markCloudPreviousYearPapersLoading() {
    _isLoadingPreviousYearPapers.value = true
    _previousYearPapersError.value = null
  }

  fun markCloudPreviousYearPapersError(message: String) {
    _isLoadingPreviousYearPapers.value = false
    _previousYearPapersError.value = message
  }

  /**
   * Attaches role-scoped real-time listener for /clinical_skills:
   * - Active ADMIN users read both DRAFT and PUBLISHED clinical skills videos.
   * - Active STUDENT / TEACHER users read ONLY status == "PUBLISHED" videos.
   */
  fun attachClinicalSkillsListener() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value ?: return
    val authUid = cloudAuth?.currentUser?.uid
    if (useCloudBackend && authUid.isNullOrBlank()) return
    val isAdminUser = activeUser.role == UserRole.ADMIN &&
      activeUser.isActive &&
      (!useCloudBackend || authUid == activeUser.id)
    if (isMaintenanceRestricted && !isAdminUser) return
    if (clinicalSkillsListenerRegistration != null && clinicalSkillsListenerAdminMode == isAdminUser) {
      return
    }
    detachClinicalSkillsListener()
    clinicalSkillsListenerAdminMode = isAdminUser
    if (!hasLoadedCloudClinicalSkills) {
      _isLoadingClinicalSkills.value = true
      _clinicalSkillsError.value = null
    }

    try {
      val query = if (isAdminUser) {
        fs.collection(COLLECTION_CLINICAL_SKILLS)
      } else {
        fs.collection(COLLECTION_CLINICAL_SKILLS)
          .whereEqualTo("status", ClinicalSkillStatus.PUBLISHED.name)
      }
      clinicalSkillsListenerRegistration = query.addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          val code = fse?.code?.name ?: "ERROR"
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            detachClinicalSkillsListener()
            if (isMaintenanceRestricted) {
              _isLoadingClinicalSkills.value = false
              Log.w(TAG, "Suppressed /$COLLECTION_CLINICAL_SKILLS PERMISSION_DENIED during Maintenance Mode.")
              return@addSnapshotListener
            }
          }
          val msg = if (code == "PERMISSION_DENIED") {
            "Clinical Skills requires publishing the updated Firestore Security Rules for /$COLLECTION_CLINICAL_SKILLS in Firebase Console (project ${FirebaseConfig.PROJECT_ID})."
          } else {
            "Cloud Firestore /$COLLECTION_CLINICAL_SKILLS listener failed [$code]: ${error.message}"
          }
          if (code == "PERMISSION_DENIED") {
            Log.w(TAG, "$msg [PERMISSION_DENIED]")
          } else {
            Log.e(TAG, msg, error)
          }
          _isLoadingClinicalSkills.value = false
          _clinicalSkillsError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val isFromCache = snapshot.metadata.isFromCache
          val cloudVideos = sortClinicalSkillVideos(
            filterConfirmedDeleted(
              collection = COLLECTION_CLINICAL_SKILLS,
              items = snapshot.documents
                .mapNotNull { parseClinicalSkillVideo(it) }
                .filter { isAdminUser || it.isPublished },
              isFromCache = isFromCache,
              idSelector = { it.id }
            )
          )
          hasLoadedCloudClinicalSkills = true
          _clinicalSkillVideos.value = cloudVideos
          _isLoadingClinicalSkills.value = false
          _clinicalSkillsError.value = null
          Log.i(TAG, "Synced ${cloudVideos.size} clinical skill videos from Cloud Firestore (admin=$isAdminUser, fromCache=$isFromCache)")
        }
      }
    } catch (e: Exception) {
      val msg = "Failed attaching /$COLLECTION_CLINICAL_SKILLS listener: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _isLoadingClinicalSkills.value = false
      _clinicalSkillsError.value = msg
    }
  }

  suspend fun refreshClinicalSkillsSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _clinicalSkillsError.value = null
      return Result.success(Unit)
    }

    val fs = cloudFirestore ?: run {
      val msg = "Cloud Firestore is unavailable."
      _clinicalSkillsError.value = msg
      return Result.failure(IllegalStateException(msg))
    }
    val activeUser = _currentUser.value ?: run {
      val msg = "Sign in required to load clinical skills videos."
      _clinicalSkillsError.value = msg
      return Result.failure(SecurityException(msg))
    }
    val isAdminUser = activeUser.role == UserRole.ADMIN && activeUser.isActive

    _isLoadingClinicalSkills.value = true
    return try {
      val query = if (isAdminUser) {
        fs.collection(COLLECTION_CLINICAL_SKILLS)
      } else {
        fs.collection(COLLECTION_CLINICAL_SKILLS)
          .whereEqualTo("status", ClinicalSkillStatus.PUBLISHED.name)
      }
      val snapshot = withTimeout(15000L) {
        query.get(Source.SERVER).awaitResult()
      }
      val cloudVideos = sortClinicalSkillVideos(
        snapshot.documents
          .mapNotNull { parseClinicalSkillVideo(it) }
          .filter { isAdminUser || it.isPublished }
      )
      hasLoadedCloudClinicalSkills = true
      _clinicalSkillVideos.value = cloudVideos
      _clinicalSkillsError.value = null
      attachClinicalSkillsListener()
      Result.success(Unit)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        "Clinical Skills requires publishing the updated Firestore Security Rules for /$COLLECTION_CLINICAL_SKILLS in Firebase Console (project ${FirebaseConfig.PROJECT_ID})."
      } else {
        "Cloud Firestore /$COLLECTION_CLINICAL_SKILLS read failed [${fse.code.name}]: ${fse.message}"
      }
      if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        Log.w(TAG, "$msg [PERMISSION_DENIED]")
      } else {
        Log.e(TAG, msg, fse)
      }
      _clinicalSkillsError.value = msg
      Result.failure(Exception(msg, fse))
    } catch (e: Exception) {
      val msg = "Failed to load /$COLLECTION_CLINICAL_SKILLS from Cloud Firestore: ${e.message ?: "Network error"}"
      Log.e(TAG, msg, e)
      _clinicalSkillsError.value = msg
      Result.failure(Exception(msg, e))
    } finally {
      _isLoadingClinicalSkills.value = false
    }
  }

  /** Applies live Cloud Firestore clinical_skills records (used by sync & unit tests). */
  fun applyCloudClinicalSkillVideos(videos: List<ClinicalSkillVideo>) {
    hasLoadedCloudClinicalSkills = true
    _clinicalSkillVideos.value = sortClinicalSkillVideos(videos.distinctBy { it.id })
    _isLoadingClinicalSkills.value = false
    _clinicalSkillsError.value = null
  }

  fun markCloudClinicalSkillsLoading() {
    _isLoadingClinicalSkills.value = true
    _clinicalSkillsError.value = null
  }

  fun markCloudClinicalSkillsError(message: String) {
    _isLoadingClinicalSkills.value = false
    _clinicalSkillsError.value = message
  }

  private fun sortCompetitiveBooks(books: List<CompetitiveBook>): List<CompetitiveBook> {
    return books
      .distinctBy { it.id }
      .sortedWith(
        compareByDescending<CompetitiveBook> { it.updatedAtMillis }
          .thenByDescending { it.createdAtMillis }
          .thenBy { it.title.lowercase() }
      )
  }

  /**
   * Role-scoped real-time listener for `/competitive_books`:
   * - Active verified ADMIN reads both DRAFT and PUBLISHED competitive books.
   * - Active STUDENT / TEACHER reads ONLY `status == "PUBLISHED"` books.
   * Completely separated from the semester-based `/books` catalog.
   */
  fun attachCompetitiveBooksListener() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value ?: return
    val authUid = resolveActiveAuthUid()
    if (useCloudBackend && authUid.isNullOrBlank()) return
    val isAdminUser = activeUser.role == UserRole.ADMIN &&
      activeUser.isActive &&
      (!useCloudBackend || authUid == activeUser.id)
    if (isMaintenanceRestricted && !isAdminUser) return
    if (competitiveBooksListenerRegistration != null && competitiveBooksListenerAdminMode == isAdminUser) {
      return
    }
    val switchingMode = competitiveBooksListenerAdminMode != null && competitiveBooksListenerAdminMode != isAdminUser
    detachCompetitiveBooksListener(resetServerSnapshot = switchingMode)
    competitiveBooksListenerAdminMode = isAdminUser
    if (!hasLoadedCloudCompetitiveBooks) {
      _isLoadingCompetitiveBooks.value = true
      _competitiveBooksError.value = null
    }

    try {
      val query = if (isAdminUser) {
        fs.collection(COLLECTION_COMPETITIVE_BOOKS)
      } else {
        fs.collection(COLLECTION_COMPETITIVE_BOOKS)
          .whereEqualTo("status", CompetitiveBookStatus.PUBLISHED.name)
      }
      competitiveBooksListenerRegistration = query.addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          val code = fse?.code?.name ?: "ERROR"
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            detachCompetitiveBooksListener()
            if (isMaintenanceRestricted) {
              _isLoadingCompetitiveBooks.value = false
              Log.w(TAG, "Suppressed /$COLLECTION_COMPETITIVE_BOOKS PERMISSION_DENIED during Maintenance Mode.")
              return@addSnapshotListener
            }
          }
          val msg = if (code == "PERMISSION_DENIED") {
            if (isAdminUser) {
              "Access denied [PERMISSION_DENIED] reading /$COLLECTION_COMPETITIVE_BOOKS. Verify Firestore Security Rules for /$COLLECTION_COMPETITIVE_BOOKS are deployed in Firebase Console (project ${FirebaseConfig.PROJECT_ID})."
            } else {
              "Access denied [PERMISSION_DENIED] while loading Competitive Books. Please verify your account is active or try signing in again."
            }
          } else {
            "Cloud Firestore /$COLLECTION_COMPETITIVE_BOOKS listener failed [$code]: ${error.message}"
          }
          if (code == "PERMISSION_DENIED") {
            Log.w(TAG, "$msg [PERMISSION_DENIED]")
          } else {
            Log.e(TAG, msg, error)
          }
          _isLoadingCompetitiveBooks.value = false
          _competitiveBooksError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val isFromCache = snapshot.metadata.isFromCache
          if (isFromCache && hasServerCompetitiveBooksSnapshot) {
            Log.i(
              TAG,
              "Ignored stale cached /$COLLECTION_COMPETITIVE_BOOKS snapshot (raw=${snapshot.documents.size}, admin=$isAdminUser) because authoritative server state is already loaded."
            )
            return@addSnapshotListener
          }
          val parsedDocs = snapshot.documents.mapNotNull { doc ->
            val parsed = parseCompetitiveBook(doc)
            if (parsed == null) {
              Log.w(TAG, "Skipped unparseable /$COLLECTION_COMPETITIVE_BOOKS/${doc.id} (keys=${doc.data?.keys})")
            } else if (parsed.hasStatusConsistencyMismatch) {
              Log.w(
                TAG,
                "Status/isPublished mismatch on /$COLLECTION_COMPETITIVE_BOOKS/${parsed.id}: status=${parsed.status.name}, isPublished=${parsed.isPublishedFlag}"
              )
            } else if (!parsed.hasValidDocumentId) {
              Log.w(
                TAG,
                "Invalid document ID format on /$COLLECTION_COMPETITIVE_BOOKS/${parsed.id}; Firestore rules will reject edits/deletes."
              )
            }
            parsed
          }
          if (!isAdminUser) {
            parsedDocs.filter { it.status == CompetitiveBookStatus.PUBLISHED && !it.isPublished }.forEach { hidden ->
              Log.w(
                TAG,
                "Student listener hid /$COLLECTION_COMPETITIVE_BOOKS/${hidden.id} (title=\"${hidden.title}\") because status=PUBLISHED but isPublished=false."
              )
            }
          }
          if (isFromCache && parsedDocs.isEmpty() && !hasServerCompetitiveBooksSnapshot) {
            Log.i(TAG, "Deferring empty cached /$COLLECTION_COMPETITIVE_BOOKS snapshot until server responds (admin=$isAdminUser).")
            return@addSnapshotListener
          }
          val cloudBooks = sortCompetitiveBooks(
            filterConfirmedDeleted(
              collection = COLLECTION_COMPETITIVE_BOOKS,
              items = parsedDocs.filter { isAdminUser || it.isPublished },
              isFromCache = isFromCache,
              idSelector = { it.id }
            )
          )
          if (!isFromCache) {
            hasServerCompetitiveBooksSnapshot = true
          }
          hasLoadedCloudCompetitiveBooks = true
          _competitiveBooks.value = cloudBooks
          _isLoadingCompetitiveBooks.value = false
          _competitiveBooksError.value = null
          Log.i(
            TAG,
            "Synced ${cloudBooks.size} competitive books (raw=${snapshot.documents.size}, admin=$isAdminUser, fromCache=$isFromCache, uid=$authUid)"
          )
        }
      }
    } catch (e: Exception) {
      val msg = "Failed attaching /$COLLECTION_COMPETITIVE_BOOKS listener: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _isLoadingCompetitiveBooks.value = false
      _competitiveBooksError.value = msg
    }
  }

  /**
   * Real-time listener for dynamic competitive exam categories in `/competitive_exam_categories`.
   * Merges Firestore-managed categories over the 9 built-in nursing competitive exam defaults.
   */
  fun attachCompetitiveExamCategoriesListener() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value ?: return
    val authUid = cloudAuth?.currentUser?.uid
    if (useCloudBackend && authUid.isNullOrBlank()) return
    val isAdminUser = activeUser.role == UserRole.ADMIN &&
      activeUser.isActive &&
      (!useCloudBackend || authUid == activeUser.id)
    if (isMaintenanceRestricted && !isAdminUser) return
    if (competitiveExamCategoriesListenerRegistration != null) return

    if (!hasLoadedCloudCompetitiveExamCategories) {
      _isLoadingCompetitiveExamCategories.value = true
      _competitiveExamCategoriesError.value = null
    }

    try {
      competitiveExamCategoriesListenerRegistration = fs.collection(COLLECTION_COMPETITIVE_EXAM_CATEGORIES)
        .addSnapshotListener { snapshot, error ->
          if (error != null) {
            val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
            val code = fse?.code?.name ?: "ERROR"
            if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
              detachCompetitiveExamCategoriesListener()
              if (isMaintenanceRestricted) {
                _isLoadingCompetitiveExamCategories.value = false
                return@addSnapshotListener
              }
            }
            val msg = if (code == "PERMISSION_DENIED") {
              "Custom exam categories require deploying Firestore Security Rules for /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES."
            } else {
              "Cloud Firestore /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES listener failed [$code]: ${error.message}"
            }
            Log.w(TAG, msg)
            _isLoadingCompetitiveExamCategories.value = false
            _competitiveExamCategoriesError.value = msg
            return@addSnapshotListener
          }
          if (snapshot != null) {
            val isFromCache = snapshot.metadata.isFromCache
            val cloudCategories = filterConfirmedDeleted(
              collection = COLLECTION_COMPETITIVE_EXAM_CATEGORIES,
              items = snapshot.documents.mapNotNull { parseCompetitiveExamCategory(it) },
              isFromCache = isFromCache,
              idSelector = { it.id }
            )
            hasLoadedCloudCompetitiveExamCategories = true
            _competitiveExamCategories.value = CompetitiveBooksCatalog.mergeCategories(cloudCategories)
            _isLoadingCompetitiveExamCategories.value = false
            _competitiveExamCategoriesError.value = null
          }
        }
    } catch (e: Exception) {
      Log.w(TAG, "Failed attaching /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES listener: ${e.message}")
      _isLoadingCompetitiveExamCategories.value = false
      _competitiveExamCategoriesError.value = e.message
    }
  }

  suspend fun refreshCompetitiveBooksSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _competitiveBooksError.value = null
      return Result.success(Unit)
    }

    val fs = cloudFirestore ?: run {
      val msg = "Cloud Firestore is unavailable."
      _competitiveBooksError.value = msg
      return Result.failure(IllegalStateException(msg))
    }
    val activeUser = _currentUser.value ?: run {
      val msg = "Sign in required to load competitive books."
      _competitiveBooksError.value = msg
      return Result.failure(SecurityException(msg))
    }
    val authUid = resolveActiveAuthUid()
    if (useCloudBackend && authUid.isNullOrBlank()) {
      val msg = "Sign in required to load competitive books."
      _competitiveBooksError.value = msg
      return Result.failure(SecurityException(msg))
    }
    val isAdminUser = activeUser.role == UserRole.ADMIN &&
      activeUser.isActive &&
      (!useCloudBackend || authUid == activeUser.id)
    if (isMaintenanceRestricted && !isAdminUser) {
      return Result.success(Unit)
    }

    _isLoadingCompetitiveBooks.value = true
    return try {
      val query = if (isAdminUser) {
        fs.collection(COLLECTION_COMPETITIVE_BOOKS)
      } else {
        fs.collection(COLLECTION_COMPETITIVE_BOOKS)
          .whereEqualTo("status", CompetitiveBookStatus.PUBLISHED.name)
      }
      val snapshot = withTimeout(competitiveBookReadTimeoutMs) {
        query.get(Source.SERVER).awaitResult()
      }
      val parsedDocs = snapshot.documents.mapNotNull { doc ->
        val parsed = parseCompetitiveBook(doc)
        if (parsed == null) {
          Log.w(TAG, "Refresh skipped unparseable /$COLLECTION_COMPETITIVE_BOOKS/${doc.id} (keys=${doc.data?.keys})")
        } else if (parsed.hasStatusConsistencyMismatch) {
          Log.w(
            TAG,
            "Refresh detected status/isPublished mismatch on /$COLLECTION_COMPETITIVE_BOOKS/${parsed.id}: status=${parsed.status.name}, isPublished=${parsed.isPublishedFlag}"
          )
        }
        parsed
      }
      if (!isAdminUser) {
        parsedDocs.filter { it.status == CompetitiveBookStatus.PUBLISHED && !it.isPublished }.forEach { hidden ->
          Log.w(
            TAG,
            "Student refresh hid /$COLLECTION_COMPETITIVE_BOOKS/${hidden.id} (title=\"${hidden.title}\") because status=PUBLISHED but isPublished=false."
          )
        }
      }
      val cloudBooks = sortCompetitiveBooks(
        parsedDocs.filter { isAdminUser || it.isPublished }
      )
      hasServerCompetitiveBooksSnapshot = true
      hasLoadedCloudCompetitiveBooks = true
      _competitiveBooks.value = cloudBooks
      _competitiveBooksError.value = null
      Log.i(
        TAG,
        "Refreshed ${cloudBooks.size} competitive books from server (raw=${snapshot.documents.size}, admin=$isAdminUser, uid=$authUid)"
      )
      attachCompetitiveBooksListener()
      hasServerCompetitiveBooksSnapshot = true
      Result.success(Unit)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        if (isAdminUser) {
          "Access denied [PERMISSION_DENIED] reading /$COLLECTION_COMPETITIVE_BOOKS. Verify Firestore Security Rules for /$COLLECTION_COMPETITIVE_BOOKS are deployed in Firebase Console (project ${FirebaseConfig.PROJECT_ID})."
        } else {
          "Access denied [PERMISSION_DENIED] while loading Competitive Books. Please verify your account is active or try signing in again."
        }
      } else {
        "Cloud Firestore /$COLLECTION_COMPETITIVE_BOOKS read failed [${fse.code.name}]: ${fse.message}"
      }
      if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        Log.w(TAG, "$msg [PERMISSION_DENIED]")
      } else {
        Log.e(TAG, msg, fse)
      }
      _competitiveBooksError.value = msg
      Result.failure(Exception(msg, fse))
    } catch (ce: CancellationException) {
      if (ce is TimeoutCancellationException) {
        val msg = "Timed out reading /$COLLECTION_COMPETITIVE_BOOKS from Cloud Firestore after ${competitiveBookReadTimeoutMs / 1000}s. Check your connection and tap Refresh."
        Log.w(TAG, msg, ce)
        _competitiveBooksError.value = msg
        return Result.failure(Exception(msg, ce))
      }
      throw ce
    } catch (e: Exception) {
      val msg = "Failed to load /$COLLECTION_COMPETITIVE_BOOKS from Cloud Firestore: ${e.message ?: "Network error"}"
      Log.e(TAG, msg, e)
      _competitiveBooksError.value = msg
      Result.failure(Exception(msg, e))
    } finally {
      _isLoadingCompetitiveBooks.value = false
    }
  }

  suspend fun refreshCompetitiveExamCategoriesSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _competitiveExamCategoriesError.value = null
      return Result.success(Unit)
    }
    val fs = cloudFirestore ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
    if (_currentUser.value == null) return Result.failure(SecurityException("Sign in required."))

    _isLoadingCompetitiveExamCategories.value = true
    return try {
      val snapshot = withTimeout(competitiveBookReadTimeoutMs) {
        fs.collection(COLLECTION_COMPETITIVE_EXAM_CATEGORIES).get(Source.SERVER).awaitResult()
      }
      val cloudCategories = snapshot.documents.mapNotNull { parseCompetitiveExamCategory(it) }
      hasLoadedCloudCompetitiveExamCategories = true
      _competitiveExamCategories.value = CompetitiveBooksCatalog.mergeCategories(cloudCategories)
      _competitiveExamCategoriesError.value = null
      attachCompetitiveExamCategoriesListener()
      Result.success(Unit)
    } catch (ce: CancellationException) {
      if (ce is TimeoutCancellationException) {
        val msg = "Timed out reading /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES from Cloud Firestore after ${competitiveBookReadTimeoutMs / 1000}s. Check your connection and tap Refresh."
        Log.w(TAG, msg, ce)
        _competitiveExamCategoriesError.value = msg
        return Result.failure(Exception(msg, ce))
      }
      throw ce
    } catch (e: Exception) {
      val msg = "Failed loading /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES: ${e.message ?: "Network error"}"
      _competitiveExamCategoriesError.value = msg
      Result.failure(Exception(msg, e))
    } finally {
      _isLoadingCompetitiveExamCategories.value = false
    }
  }

  /** Applies live Cloud Firestore competitive_books records (used by sync & unit tests). */
  fun applyCloudCompetitiveBooks(books: List<CompetitiveBook>) {
    hasLoadedCloudCompetitiveBooks = true
    _competitiveBooks.value = sortCompetitiveBooks(books.distinctBy { it.id })
    _isLoadingCompetitiveBooks.value = false
    _competitiveBooksError.value = null
  }

  fun markCloudCompetitiveBooksLoading() {
    _isLoadingCompetitiveBooks.value = true
    _competitiveBooksError.value = null
  }

  fun markCloudCompetitiveBooksError(message: String) {
    _isLoadingCompetitiveBooks.value = false
    _competitiveBooksError.value = message
  }

  fun applyCloudCompetitiveExamCategories(categories: List<CompetitiveExamCategory>) {
    hasLoadedCloudCompetitiveExamCategories = true
    _competitiveExamCategories.value = CompetitiveBooksCatalog.mergeCategories(categories)
    _isLoadingCompetitiveExamCategories.value = false
    _competitiveExamCategoriesError.value = null
  }

  private fun syncCategoryBookCounts() {
    _categories.update { current ->
      SubjectCategoryCatalog.applyRealBookCounts(current, _books.value)
    }
  }

  /**
   * Marks cloud book counts as loading (used when attaching/retrying Firestore listeners or in tests).
   */
  internal fun markCloudBooksLoading() {
    _isLoadingBooks.value = true
    _booksError.value = null
  }

  /**
   * Marks cloud book counts as unavailable due to a Firebase error without displaying fake numbers.
   */
  internal fun markCloudBooksError(message: String = "Unable to load book counts from Cloud Firestore.") {
    _isLoadingBooks.value = false
    _booksError.value = message
  }

  /**
   * Applies a Cloud Firestore /books snapshot directly without merging any local dummy/sample books.
   * Always deduplicates books by their stable Firestore document ID and recomputes real category counts.
   */
  internal fun applyCloudBooks(cloudBooks: List<Book>) {
    if (!useCloudBackend) return
    hasLoadedCloudBooks = true
    _books.value = SubjectCategoryCatalog.deduplicateBooks(cloudBooks)
    _isLoadingBooks.value = false
    _booksError.value = null
    syncCategoryBookCounts()
  }

  /**
   * Consolidates a Cloud Firestore /categories snapshot in memory (combining legacy Applied Anatomy
   * and Applied Physiology into one visible Semester 1 subject without deleting Firestore records)
   * and binds real published book counts from /books.
   */
  internal fun applyCloudCategories(cloudCategories: List<NursingCategory>) {
    val consolidated = SubjectCategoryCatalog.consolidateCategories(cloudCategories)
    if (consolidated.isNotEmpty()) {
      _categories.value = SubjectCategoryCatalog.applyRealBookCounts(consolidated, _books.value)
    }
  }

  /**
   * Refreshes public /books catalog directly from Cloud Firestore SERVER (zero sample fallback).
   */
  suspend fun refreshBooksSuspend(): Result<Unit> {
    if (!useCloudBackend) {
      _isLoadingBooks.value = false
      _booksError.value = null
      syncCategoryBookCounts()
      return Result.success(Unit)
    }
    val fs = cloudFirestore
    if (fs == null) {
      _isLoadingBooks.value = false
      if (!hasLoadedCloudBooks) {
        _booksError.value = "Cloud Firestore is unavailable. Book counts cannot be loaded."
      }
      return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
    }
    if (!hasLoadedCloudBooks) {
      _isLoadingBooks.value = true
    }
    _booksError.value = null
    return try {
      val snapshot = withTimeout(15000L) {
        fs.collection("books").get(Source.SERVER).awaitResult()
      }
      val cloudBooks = snapshot.documents.mapNotNull { parseBook(it) }
      applyCloudBooks(cloudBooks)
      Log.i(TAG, "Refreshed ${cloudBooks.size} books from Cloud Firestore SERVER")
      if (booksListenerRegistration == null) {
        initFirestoreListeners()
      }
      Result.success(Unit)
    } catch (e: Exception) {
      Log.w(TAG, "Failed to refresh /books from Cloud Firestore SERVER: ${e.message}")
      _isLoadingBooks.value = false
      if (!hasLoadedCloudBooks) {
        _booksError.value = e.localizedMessage?.takeIf { it.isNotBlank() }
          ?: "Unable to load book counts from Cloud Firestore."
      }
      Result.failure(e)
    }
  }

  /**
   * Listen to public /books and /categories in Firestore in real time.
   * Mirrors Cloud Firestore /books exclusively — never merges or falls back to local sampleBooks.
   */
  private fun initFirestoreListeners() {
    if (isMaintenanceRestricted && !isActiveVerifiedAdmin()) {
      _isLoadingBooks.value = false
      return
    }
    val fs = cloudFirestore
    if (fs == null) {
      if (useCloudBackend && !hasLoadedCloudBooks) {
        _isLoadingBooks.value = false
        _booksError.value = "Unable to connect to Cloud Firestore. Book counts are unavailable."
      }
      return
    }
    try {
      booksListenerRegistration?.remove()
      booksListenerRegistration = null
    } catch (_: Exception) {}
    try {
      categoriesListenerRegistration?.remove()
      categoriesListenerRegistration = null
    } catch (_: Exception) {}
    if (!hasLoadedCloudBooks) {
      _isLoadingBooks.value = true
      _booksError.value = null
    }
    try {
      // Books collection real-time listener (Public read when not under maintenance; drives real category counts)
      booksListenerRegistration = fs.collection("books").addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            try { booksListenerRegistration?.remove() } catch (_: Exception) {}
            booksListenerRegistration = null
            _isLoadingBooks.value = false
            if (isMaintenanceRestricted) {
              Log.w(TAG, "Suppressed /books PERMISSION_DENIED during Maintenance Mode.")
              return@addSnapshotListener
            }
          }
          Log.w(TAG, "Firestore books listener notice: ${error.message}")
          _isLoadingBooks.value = false
          if (!hasLoadedCloudBooks) {
            _booksError.value = error.localizedMessage?.takeIf { it.isNotBlank() }
              ?: "Unable to load book counts from Cloud Firestore."
          }
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val isFromCache = snapshot.metadata.isFromCache
          val cloudBooks = filterConfirmedDeleted(
            collection = "books",
            items = snapshot.documents.mapNotNull { parseBook(it) },
            isFromCache = isFromCache,
            idSelector = { it.id }
          )
          applyCloudBooks(cloudBooks)
          Log.i(TAG, "Synced ${cloudBooks.size} books from Cloud Firestore (fromCache=$isFromCache)")
        }
      }

      // Categories collection real-time listener (Public read when not under maintenance)
      categoriesListenerRegistration = fs.collection("categories").addSnapshotListener { snapshot, error ->
        if (error != null) {
          val fse = error as? com.google.firebase.firestore.FirebaseFirestoreException
          if (fse?.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            try { categoriesListenerRegistration?.remove() } catch (_: Exception) {}
            categoriesListenerRegistration = null
          }
          Log.w(TAG, "Firestore categories listener notice: ${error.message}")
          return@addSnapshotListener
        }
        if (snapshot != null && !snapshot.isEmpty) {
          val cloudCats = snapshot.documents.mapNotNull { parseCategory(it) }
          if (cloudCats.isNotEmpty()) {
            applyCloudCategories(cloudCats)
            Log.i(TAG, "Loaded ${_categories.value.size} visible categories from ${cloudCats.size} Cloud Firestore records")
          }
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "Firestore listener setup notice: ${e.message}")
      _isLoadingBooks.value = false
      if (!hasLoadedCloudBooks) {
        _booksError.value = e.localizedMessage?.takeIf { it.isNotBlank() }
          ?: "Unable to load book counts from Cloud Firestore."
      }
    }
  }

  /**
   * Attaches real-time snapshot listeners for Admin-only collections (/users and /pending_resources).
   * Called ONLY upon verified Administrator authentication or session restore.
   */
  fun attachAdminListeners() {
    val fs = cloudFirestore ?: return
    val activeUser = _currentUser.value
    if (activeUser?.role != UserRole.ADMIN || !activeUser.isActive) return

    detachAdminListeners()

    try {
      // 1. Registered users collection listener (Admin-only)
      usersListenerRegistration = fs.collection("users").addSnapshotListener { snapshot, error ->
        if (error != null) {
          val code = (error as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name ?: "ERROR"
          val msg = "Cloud Firestore /users listener failed [$code]: ${error.message}"
          Log.e(TAG, msg, error)
          _adminUsersError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val cloudUsers = snapshot.documents.mapNotNull { parseUserAccount(it) }
          _users.value = cloudUsers.associateBy { it.id }
          syncActiveUserState()
          _adminUsersError.value = null
          Log.i(TAG, "Admin listener synced ${cloudUsers.size} registered users from Firestore")
        }
      }

      // 2. Pending resources listener for Educator submissions (Admin-only)
      pendingResourcesListenerRegistration = fs.collection("pending_resources").addSnapshotListener { snapshot, error ->
        if (error != null) {
          val code = (error as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name ?: "ERROR"
          val msg = "Cloud Firestore /pending_resources listener failed [$code]: ${error.message}"
          Log.e(TAG, msg, error)
          _pendingQueueError.value = msg
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val cloudPending = snapshot.documents.mapNotNull { parsePendingResource(it) }
          _pendingResources.value = cloudPending
          _pendingQueueError.value = null
          Log.i(TAG, "Admin listener synced ${cloudPending.size} pending resources from Firestore")
        }
      }

      // 3. Server-persisted registration email logs (Admin-only read, matches firestore.rules)
      adminNotificationsListenerRegistration = fs.collection("admin_notifications").addSnapshotListener { snapshot, error ->
        if (error != null) {
          val code = (error as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name ?: "ERROR"
          Log.w(TAG, "Cloud Firestore /admin_notifications listener warning [$code]: ${error.message}")
          return@addSnapshotListener
        }
        if (snapshot != null) {
          val cloudLogs = snapshot.documents
            .mapNotNull { parseAdminNotificationLog(it) }
            .sortedByDescending { it.timestampMillis }
          if (cloudLogs.isNotEmpty()) {
            _adminNotificationLogs.value = cloudLogs
          }
          Log.i(TAG, "Admin listener synced ${cloudLogs.size} registration notification logs from Firestore")
        }
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed attaching admin Firestore listeners: ${e.message}", e)
    }
  }

  fun detachAdminListeners() {
    try {
      pendingResourcesListenerRegistration?.remove()
      pendingResourcesListenerRegistration = null
    } catch (_: Exception) {}
    try {
      usersListenerRegistration?.remove()
      usersListenerRegistration = null
    } catch (_: Exception) {}
    try {
      adminNotificationsListenerRegistration?.remove()
      adminNotificationsListenerRegistration = null
    } catch (_: Exception) {}
  }

  private fun parseAdminNotificationLog(doc: DocumentSnapshot): AdminNotificationLog? {
    return try {
      val id = doc.getString("id")?.ifBlank { doc.id } ?: doc.id
      AdminNotificationLog(
        id = id,
        recipient = doc.getString("recipient") ?: ADMIN_EMAIL_RECIPIENT,
        subject = doc.getString("subject") ?: "New User Registration - Nursing Library",
        userName = doc.getString("userName") ?: "Registered User",
        userEmail = doc.getString("userEmail") ?: "",
        userRole = doc.getString("userRole") ?: UserRole.STUDENT.label,
        registrationDate = doc.getString("registrationDate") ?: "",
        timestampMillis = doc.getLong("timestampMillis") ?: 0L,
        deliveryStatus = doc.getString("deliveryStatus") ?: (doc.getString("status") ?: "UNKNOWN"),
        body = doc.getString("body") ?: "",
        uid = doc.getString("uid") ?: "",
        course = doc.getString("course") ?: "",
        semesterOrYear = (doc.getLong("semesterOrYear") ?: 1L).toInt(),
        institution = doc.getString("institution") ?: "",
        status = doc.getString("status") ?: "UNKNOWN",
        attemptCount = (doc.getLong("attemptCount") ?: 1L).toInt(),
        lastError = doc.getString("lastError")?.ifBlank { null },
        deduplicated = doc.getBoolean("deduplicated") ?: false
      )
    } catch (e: Exception) {
      Log.w(TAG, "Skipping malformed /admin_notifications/${doc.id}: ${e.message}")
      null
    }
  }

  /**
   * Refreshes all Admin data directly from Cloud Firestore (Source.SERVER).
   * - Queries /users collection (replaces local map cleanly with zero mock fallback)
   * - Queries /pending_resources collection (replaces queue cleanly with zero mock fallback)
   * - Surfaces exact Firestore permission/network errors via adminUsersError & pendingQueueError
   */
  suspend fun refreshAdminData(): Result<Unit> {
    val fs = cloudFirestore
      ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable"))

    val activeUser = _currentUser.value
    if (activeUser?.role != UserRole.ADMIN || !activeUser.isActive) {
      return Result.failure(SecurityException("Access denied: Active user is not a verified Administrator"))
    }

    if (!isRefreshingAdminData.compareAndSet(false, true)) {
      return Result.success(Unit)
    }

    try {
      var firstFailure: Throwable? = null

      // 1. Query /users from SERVER
      _isLoadingAdminUsers.value = true
      try {
        val usersSnapshot = fs.collection("users").get(Source.SERVER).awaitResult()
        val cloudUsers = usersSnapshot.documents.mapNotNull { parseUserAccount(it) }
        _users.value = if (cloudUsers.isNotEmpty()) {
          cloudUsers.associateBy { it.id }
        } else {
          mapOf(activeUser.id to activeUser)
        }
        syncActiveUserState()
        _adminUsersError.value = null
        Log.i(TAG, "Refreshed ${cloudUsers.size} users from Cloud Firestore SERVER")
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val msg = "Cloud Firestore /users read failed [${fse.code.name}]: ${fse.message}"
        Log.e(TAG, msg, fse)
        _adminUsersError.value = msg
        firstFailure = firstFailure ?: Exception(msg, fse)
      } catch (e: Exception) {
        val msg = "Failed to load /users from Firestore: ${e.message ?: "Unknown error"}"
        Log.e(TAG, msg, e)
        _adminUsersError.value = msg
        firstFailure = firstFailure ?: e
      } finally {
        _isLoadingAdminUsers.value = false
      }

    // 2. Query /pending_resources from SERVER
    _isLoadingPendingQueue.value = true
    try {
      val pendingSnapshot = fs.collection("pending_resources").get(Source.SERVER).awaitResult()
      val cloudPending = pendingSnapshot.documents.mapNotNull { parsePendingResource(it) }
      _pendingResources.value = cloudPending
      _pendingQueueError.value = null
      Log.i(TAG, "Refreshed ${cloudPending.size} pending resources from Cloud Firestore SERVER")
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = "Cloud Firestore /pending_resources read failed [${fse.code.name}]: ${fse.message}"
      Log.e(TAG, msg, fse)
      _pendingQueueError.value = msg
      firstFailure = firstFailure ?: Exception(msg, fse)
    } catch (e: Exception) {
      val msg = "Failed to load /pending_resources from Firestore: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _pendingQueueError.value = msg
      firstFailure = firstFailure ?: e
    } finally {
      _isLoadingPendingQueue.value = false
    }

    // 3. Query /research_papers from SERVER (all DRAFT + PUBLISHED for Admin)
    _isLoadingResearchPapers.value = true
    try {
      val papersSnap = withTimeout(15000L) {
        fs.collection("research_papers").get(Source.SERVER).awaitResult()
      }
      val cloudPapers = papersSnap.documents
        .mapNotNull { parseResearchPaper(it) }
        .sortedWith(
          compareByDescending<ResearchPaper> { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
            .thenByDescending { it.publicationYear }
            .thenBy { it.title }
        )
      _researchPapers.value = cloudPapers
      _researchPapersError.value = null
      Log.i(TAG, "Refreshed ${cloudPapers.size} research papers from Cloud Firestore SERVER")
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = "Cloud Firestore /research_papers read failed [${fse.code.name}]: ${fse.message}"
      Log.e(TAG, msg, fse)
      _researchPapersError.value = msg
      firstFailure = firstFailure ?: Exception(msg, fse)
    } catch (e: Exception) {
      val msg = "Failed to load /research_papers from Firestore: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _researchPapersError.value = msg
      firstFailure = firstFailure ?: e
    } finally {
      _isLoadingResearchPapers.value = false
    }

    // 4. Query /user_feedback from SERVER (all requests & suggestions for Admin)
    _isLoadingUserFeedback.value = true
    try {
      val fbSnap = withTimeout(15000L) {
        fs.collection("user_feedback").get(Source.SERVER).awaitResult()
      }
      val cloudFeedback = fbSnap.documents
        .mapNotNull { parseUserFeedback(it) }
        .sortedByDescending { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
      _userFeedback.value = cloudFeedback
      _userFeedbackError.value = null
      Log.i(TAG, "Refreshed ${cloudFeedback.size} user_feedback items from Cloud Firestore SERVER")
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = "Cloud Firestore /user_feedback read failed [${fse.code.name}]: ${fse.message}"
      Log.e(TAG, msg, fse)
      _userFeedbackError.value = msg
      firstFailure = firstFailure ?: Exception(msg, fse)
    } catch (e: Exception) {
      val msg = "Failed to load /user_feedback from Firestore: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _userFeedbackError.value = msg
      firstFailure = firstFailure ?: e
    } finally {
      _isLoadingUserFeedback.value = false
    }

    // 5. Query /syllabus from SERVER (all DRAFT + PUBLISHED for Admin)
    _isLoadingSyllabus.value = true
    try {
      val syllabusSnap = withTimeout(15000L) {
        fs.collection("syllabus").get(Source.SERVER).awaitResult()
      }
      val cloudSyllabus = sortSyllabusEntries(
        syllabusSnap.documents.mapNotNull { parseSyllabusEntry(it) }
      )
      _syllabusEntries.value = cloudSyllabus
      _syllabusError.value = null
      Log.i(TAG, "Refreshed ${cloudSyllabus.size} syllabus entries from Cloud Firestore SERVER")
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val msg = "Cloud Firestore /syllabus read failed [${fse.code.name}]: ${fse.message}"
      Log.e(TAG, msg, fse)
      _syllabusError.value = msg
      firstFailure = firstFailure ?: Exception(msg, fse)
    } catch (e: Exception) {
      val msg = "Failed to load /syllabus from Firestore: ${e.message ?: "Unknown error"}"
      Log.e(TAG, msg, e)
      _syllabusError.value = msg
      firstFailure = firstFailure ?: e
    } finally {
      _isLoadingSyllabus.value = false
    }

    // 6. Refresh /books catalog from SERVER (best-effort) so Admin Catalog matches live Firestore
    try {
      refreshBooksSuspend()
    } catch (_: Exception) {}

      attachAdminListeners()
      attachResearchPapersListener()
      attachUserFeedbackListener()
      attachSyllabusListener()
      attachPreviousYearPapersListener()
      attachClinicalSkillsListener()
      attachCompetitiveBooksListener()
      attachCompetitiveExamCategoriesListener()
      return if (firstFailure == null) Result.success(Unit) else Result.failure(firstFailure)
    } finally {
      isRefreshingAdminData.set(false)
    }
  }

  private fun syncActiveUserState() {
    val uid = _currentUserId.value
    val user = uid?.let { _users.value[it] }
    _currentUser.value = user
    _studentProfile.value = user?.let { mapToStudentProfile(it) } ?: StudentProfile(
      studentName = "Not Signed In",
      role = "Unauthenticated",
      institution = "Nursing Academic Consortium",
      studentId = "",
      bookmarkedBookIds = emptySet(),
      savedPaperIds = emptySet(),
      savedMaterialIds = emptySet()
    )
    _allUsersList.value = _users.value.values.toList()
    pushNotifications.onActiveUserChanged(user)
  }

  private fun mapToStudentProfile(user: UserAccount): StudentProfile {
    val avgScore = if (user.quizHistory.isNotEmpty()) {
      user.quizHistory.map { it.scorePercent }.average().toInt()
    } else 0

    return StudentProfile(
      studentName = user.fullName,
      role = "${user.course} • ${user.role.label}",
      institution = user.institution,
      studentId = user.id.uppercase().replace("USR_", "NL-"),
      currentSemester = user.semesterOrYear,
      studyStreakDays = user.studyStreakDays,
      hoursLogged = user.hoursLogged,
      booksReadCount = user.readingHistory.size,
      solvedMcqCount = user.solvedMcqCount,
      averageScorePercent = avgScore,
      bookmarkedBookIds = user.bookmarkedBookIds,
      savedPaperIds = user.savedPaperIds,
      savedMaterialIds = user.savedMaterialIds,
      readingHistory = user.readingHistory,
      quizHistory = user.quizHistory,
      photoUrl = user.photoUrl
    )
  }

  // ----------------------------------------------------
  // AUTHENTICATION & REGISTRATION API
  // ----------------------------------------------------

  /**
   * Synchronous login strictly for offline/unit-test repositories (`useCloudBackend = false`).
   */
  fun login(email: String, pass: String, remember: Boolean = true): Result<UserAccount> {
    if (useCloudBackend) {
      return Result.failure(SecurityException("Direct local login is disabled when Firebase Authentication is active."))
    }
    val cleanEmail = email.trim().lowercase()
    if (cleanEmail.isBlank()) return Result.failure(IllegalArgumentException("Email address is required"))
    if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) return Result.failure(IllegalArgumentException("Please enter a valid email address"))
    if (pass.isBlank()) return Result.failure(IllegalArgumentException("Password is required"))
    if (pass.length < 6) return Result.failure(IllegalArgumentException("Password must be at least 6 characters"))

    val matched = _users.value.values.find { it.email.equals(cleanEmail, ignoreCase = true) }
      ?: return Result.failure(IllegalArgumentException("No account found with this email. Please register first."))

    if (!matched.isActive) {
      return Result.failure(IllegalStateException("This account has been deactivated by an administrator."))
    }

    cancelPendingLogoutAsync()
    _currentUserId.value = matched.id
    _sessionRevokedReason.value = null
    syncActiveUserState()
    AppPreferences.setRememberMe(
      enabled = remember,
      uid = if (remember) matched.id else null,
      email = if (remember) matched.email else null
    )
    AppPreferences.saveLastSignInEmail(matched.email)

    if (matched.role == UserRole.ADMIN) {
      attachAdminListeners()
      coroutineScope.launch {
        try {
          refreshAdminData()
        } catch (_: Exception) {}
      }
    } else {
      detachAdminListeners()
    }

    addAuthNotification("Welcome back, ${matched.fullName}! (${matched.role.label})")

    return Result.success(matched)
  }

  /**
   * Session check result for app startup:
   * - Unauthenticated: No active remembered Firebase Auth session -> show Sign In / Register
   * - Authenticated: Firebase Auth user verified against Cloud Firestore (or verified cache offline) -> show Dashboard
   * - MissingProfile: Firebase Auth user verified, but /users/{uid} missing -> show Complete Profile
   * - Error: Verification failed (deactivated account, auth invalidation, or recoverable offline error)
   */
  sealed interface StartupSessionResult {
    object Unauthenticated : StartupSessionResult
    data class Authenticated(val account: UserAccount) : StartupSessionResult
    data class MissingProfile(val uid: String, val email: String) : StartupSessionResult
    data class Error(
      val message: String,
      val isRecoverableNetworkError: Boolean = false
    ) : StartupSessionResult
  }

  private fun resolveStartupBackend(): StartupSessionBackend? {
    startupSessionBackendOverride?.let { return it }
    if (explicitCloudBackend == false) return null
    FirebaseConfig.ensureInitialized()
    if (!useCloudBackend) return null
    val auth = cloudAuth ?: return null
    return FirebaseStartupSessionBackend(auth)
  }

  private inner class FirebaseStartupSessionBackend(
    private val auth: com.google.firebase.auth.FirebaseAuth
  ) : StartupSessionBackend {

    override suspend fun resolveCurrentUser(waitForHydration: Boolean): PersistedAuthUser? {
      auth.currentUser?.let { u ->
        return PersistedAuthUser(uid = u.uid, email = u.email ?: "")
      }
      if (!waitForHydration) return null

      // Wait for FirebaseAuth's AuthStateListener callback to deliver settled cold-start auth state
      // instead of assuming an unsafe 1.5s fixed timeout.
      // - Immediately resumes if a persisted FirebaseUser hydrates.
      // - Immediately resumes with null on first callback if no remembered UID is saved on disk.
      // - Uses a generous bounded ceiling when a remembered UID exists so slow post-reboot / OEM
      //   startup restores reliably without hanging the splash screen indefinitely.
      val hasRememberedUid = !AppPreferences.getRememberedUid().isNullOrBlank()
      val hydrationCeilingMs = if (hasRememberedUid) 6_000L else 4_000L
      val hydratedUser = kotlinx.coroutines.withTimeoutOrNull(hydrationCeilingMs) {
        kotlinx.coroutines.suspendCancellableCoroutine<com.google.firebase.auth.FirebaseUser?> { cont ->
          var completed = false
          var registeredListener: com.google.firebase.auth.FirebaseAuth.AuthStateListener? = null
          fun completeOnce(user: com.google.firebase.auth.FirebaseUser?) {
            if (completed) return
            completed = true
            registeredListener?.let { l ->
              try { auth.removeAuthStateListener(l) } catch (_: Exception) {}
            }
            if (cont.isActive) cont.resumeWith(Result.success(user))
          }

          val listener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { firebaseAuth ->
            val candidate = firebaseAuth.currentUser
            if (candidate != null) {
              completeOnce(candidate)
            } else if (!hasRememberedUid) {
              completeOnce(null)
            }
          }
          registeredListener = listener
          cont.invokeOnCancellation {
            completed = true
            try { auth.removeAuthStateListener(listener) } catch (_: Exception) {}
          }
          try {
            auth.addAuthStateListener(listener)
            // Close any tiny race window if currentUser hydrated before addAuthStateListener registered
            auth.currentUser?.let { completeOnce(it) }
          } catch (e: Exception) {
            Log.w(TAG, "AuthStateListener registration notice during cold start: ${e.message}")
            completeOnce(auth.currentUser)
          }
        }
      } ?: auth.currentUser

      return hydratedUser?.let { PersistedAuthUser(uid = it.uid, email = it.email ?: "") }
    }

    private suspend fun requestIdTokenCheck(
      currentUser: com.google.firebase.auth.FirebaseUser,
      forceRefresh: Boolean
    ): AuthTokenCheckResult {
      return try {
        withTimeout(8_000L) {
          currentUser.getIdToken(forceRefresh).awaitResult()
        }
        AuthTokenCheckResult.Valid
      } catch (e: FirebaseAuthInvalidUserException) {
        val reason = when (e.errorCode) {
          "ERROR_USER_DISABLED" -> "This account has been deactivated by an administrator."
          "ERROR_USER_NOT_FOUND" -> "This account is no longer registered. Please sign in again."
          else -> "Your login session has expired. Please sign in again."
        }
        Log.w(TAG, "FirebaseAuth token rejected [${e.errorCode}]: ${e.message}")
        AuthTokenCheckResult.InvalidAccount(reason)
      } catch (e: FirebaseAuthException) {
        when (e.errorCode) {
          "ERROR_USER_DISABLED" ->
            AuthTokenCheckResult.InvalidAccount("This account has been deactivated by an administrator.")
          "ERROR_USER_NOT_FOUND" ->
            AuthTokenCheckResult.InvalidAccount("This account is no longer registered. Please sign in again.")
          "ERROR_USER_TOKEN_EXPIRED", "ERROR_INVALID_USER_TOKEN" -> {
            if (!forceRefresh) {
              Log.w(TAG, "Cached FirebaseAuth ID token expired [${e.errorCode}]; attempting forced token refresh.")
              requestIdTokenCheck(currentUser, forceRefresh = true)
            } else {
              AuthTokenCheckResult.InvalidAccount("Your login session has expired. Please sign in again.")
            }
          }
          else -> {
            Log.w(TAG, "Transient FirebaseAuth token error [${e.errorCode}]: ${e.message}")
            AuthTokenCheckResult.TransientNetworkError(e.message ?: "Temporary authentication network issue.")
          }
        }
      } catch (e: FirebaseNetworkException) {
        Log.w(TAG, "Offline/network error while refreshing Firebase ID token: ${e.message}")
        AuthTokenCheckResult.TransientNetworkError("No internet connection while refreshing session.")
      } catch (_: TimeoutCancellationException) {
        Log.w(TAG, "Timed out refreshing Firebase ID token; will attempt offline cache fallback.")
        AuthTokenCheckResult.TransientNetworkError("Connection timed out while verifying session.")
      } catch (e: Exception) {
        Log.w(TAG, "Unexpected transient token check error: ${e.message}")
        AuthTokenCheckResult.TransientNetworkError(e.message ?: "Temporary network failure verifying session.")
      }
    }

    override suspend fun verifyAuthToken(forceRefresh: Boolean): AuthTokenCheckResult {
      val currentUser = auth.currentUser
        ?: return AuthTokenCheckResult.InvalidAccount("Your session has expired. Please sign in again.")
      return requestIdTokenCheck(currentUser, forceRefresh)
    }

    override suspend fun fetchUserProfile(uid: String, preferCacheOnly: Boolean): ProfileFetchResult {
      val fs = cloudFirestore
        ?: return ProfileFetchResult.TransientError("UNAVAILABLE", "Cloud Firestore database service is unavailable.")

      val source = if (preferCacheOnly) Source.CACHE else Source.SERVER
      return try {
        val doc = withTimeout(10_000L) {
          fs.collection("users").document(uid).get(source).awaitResult()
        }
        if (!doc.exists()) {
          if (preferCacheOnly) {
            ProfileFetchResult.TransientError(
              code = "OFFLINE_CACHE_MISS",
              message = "No locally cached profile available while offline."
            )
          } else {
            ProfileFetchResult.NotFound
          }
        } else {
          val parsed = parseUserAccount(doc)
          if (parsed == null) {
            ProfileFetchResult.ParseError("Could not parse Firestore user document at /users/$uid.")
          } else {
            ProfileFetchResult.Found(account = parsed, fromCache = preferCacheOnly || doc.metadata.isFromCache)
          }
        }
      } catch (fse: FirebaseFirestoreException) {
        when (fse.code) {
          FirebaseFirestoreException.Code.PERMISSION_DENIED,
          FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
            ProfileFetchResult.PermissionOrAuthError(
              code = fse.code.name,
              message = fse.message ?: "Permission denied reading user profile."
            )
          }
          FirebaseFirestoreException.Code.UNAVAILABLE,
          FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
          FirebaseFirestoreException.Code.ABORTED,
          FirebaseFirestoreException.Code.INTERNAL,
          FirebaseFirestoreException.Code.UNKNOWN -> {
            ProfileFetchResult.TransientError(
              code = fse.code.name,
              message = fse.message ?: "Network temporarily unavailable."
            )
          }
          else -> {
            ProfileFetchResult.TransientError(
              code = fse.code.name,
              message = fse.message ?: "Cloud Firestore verification failed."
            )
          }
        }
      } catch (_: TimeoutCancellationException) {
        ProfileFetchResult.TransientError(
          code = "TIMEOUT",
          message = "Timed out contacting Cloud Firestore."
        )
      } catch (e: Exception) {
        ProfileFetchResult.TransientError(
          code = "NETWORK_ERROR",
          message = e.message ?: "Network failure verifying session."
        )
      }
    }

    override fun signOut() {
      try { auth.signOut() } catch (_: Exception) {}
    }
  }

  /**
   * Verified startup session check:
   * 1. Reads durable Remember Login preference synchronously from AppPreferences.
   *    If disabled -> signs out any lingering Firebase session and returns Unauthenticated.
   * 2. Resolves FirebaseAuth.currentUser (briefly awaiting cold-start AuthState hydration if a remembered UID exists).
   * 3. Validates remembered UID consistency to prevent stale multi-user discrepancies.
   * 4. Verifies / refreshes the Firebase ID token:
   *    - Disabled/deleted/revoked accounts -> immediately signs out, clears session, returns Error.
   *    - Transient network errors -> preserves Firebase session and falls back to Firestore cache.
   * 5. Fetches /users/{uid} (with 10s timeout, single forced-token-refresh retry on PERMISSION_DENIED,
   *    and offline Source.CACHE fallback on transient network errors).
   * 6. Enforces account.id == uid and account.isActive == true on BOTH server and cache reads,
   *    blocking deactivated accounts and attaching a real-time /users/{uid} revocation listener.
   * 7. Never signs out or wipes Remember Login on transient offline errors.
   */
  suspend fun checkStartupSession(): StartupSessionResult {
    val backend = resolveStartupBackend()

    // Step 1: Respect user's explicit Remember Login preference
    if (!AppPreferences.isRememberMeEnabledNow()) {
      Log.i(TAG, "Startup check: Remember Login is disabled. Clearing any temporary auth session.")
      try { backend?.signOut() } catch (_: Exception) {}
      detachAdminListeners()
      detachResearchPapersListener()
      detachUserFeedbackListener()
      detachSyllabusListener()
      detachPreviousYearPapersListener()
      detachClinicalSkillsListener()
      detachCompetitiveBooksListener()
      detachCompetitiveExamCategoriesListener()
      detachCurrentUserStatusListener()
      _currentUserId.value = null
      _currentUser.value = null
      syncActiveUserState()
      return StartupSessionResult.Unauthenticated
    }

    if (backend == null) {
      val rememberedUid = AppPreferences.getRememberedUid()
      if (explicitCloudBackend != false &&
        FirebaseConfig.hasAttemptedInitialization() &&
        !rememberedUid.isNullOrBlank()
      ) {
        Log.w(TAG, "Startup check: Firebase backend unavailable despite remembered UID $rememberedUid; preserving saved session for retry.")
        return StartupSessionResult.Error(
          message = "Unable to connect to authentication service right now. Check your internet connection and tap Retry.",
          isRecoverableNetworkError = true
        )
      }
      return StartupSessionResult.Unauthenticated
    }

    // Step 2: Resolve persisted FirebaseAuth.currentUser (always allow cold-start AuthState hydration
    // when Remember Login is enabled, including legacy installs without a saved remembered UID).
    val rememberedUid = AppPreferences.getRememberedUid()
    val persistedUser = backend.resolveCurrentUser(waitForHydration = true)
      ?: return StartupSessionResult.Unauthenticated

    val uid = persistedUser.uid
    val email = persistedUser.email

    if (uid.isBlank()) {
      backend.signOut()
      AppPreferences.clearSession()
      return StartupSessionResult.Unauthenticated
    }

    // Step 3: Verify remembered UID matches active auth user UID to prevent account confusion
    if (!rememberedUid.isNullOrBlank() && rememberedUid != uid) {
      Log.w(TAG, "Remembered UID mismatch: remembered $rememberedUid vs auth $uid. Resetting session.")
      backend.signOut()
      AppPreferences.clearSession()
      return StartupSessionResult.Unauthenticated
    }

    // Step 4: Verify / refresh Firebase Auth ID token
    var preferCacheOnly = false
    when (val tokenCheck = backend.verifyAuthToken(forceRefresh = false)) {
      is AuthTokenCheckResult.Valid -> Unit
      is AuthTokenCheckResult.InvalidAccount -> {
        Log.w(TAG, "Startup session rejected by FirebaseAuth: ${tokenCheck.reason}")
        backend.signOut()
        clearLocalSessionState()
        return StartupSessionResult.Error(tokenCheck.reason, isRecoverableNetworkError = false)
      }
      is AuthTokenCheckResult.TransientNetworkError -> {
        Log.w(TAG, "Startup token refresh hit transient network error; falling back to local profile cache.")
        preferCacheOnly = true
      }
    }

    // Step 5: Fetch /users/{uid} from SERVER (with forced-token retry or CACHE fallback on offline)
    var profileResult = backend.fetchUserProfile(uid, preferCacheOnly = preferCacheOnly)

    if (!preferCacheOnly && profileResult is ProfileFetchResult.PermissionOrAuthError) {
      Log.w(TAG, "Startup SERVER read returned ${profileResult.code}; attempting forced token refresh retry.")
      when (val retryToken = backend.verifyAuthToken(forceRefresh = true)) {
        is AuthTokenCheckResult.Valid -> {
          profileResult = backend.fetchUserProfile(uid, preferCacheOnly = false)
        }
        is AuthTokenCheckResult.InvalidAccount -> {
          backend.signOut()
          clearLocalSessionState()
          return StartupSessionResult.Error(retryToken.reason, isRecoverableNetworkError = false)
        }
        is AuthTokenCheckResult.TransientNetworkError -> {
          profileResult = backend.fetchUserProfile(uid, preferCacheOnly = true)
        }
      }
    }

    if (!preferCacheOnly && profileResult is ProfileFetchResult.TransientError) {
      Log.w(
        TAG,
        "Startup Firestore SERVER read unavailable for /users/$uid [${profileResult.code}]; attempting local cache fallback."
      )
      val cacheResult = backend.fetchUserProfile(uid, preferCacheOnly = true)
      if (cacheResult is ProfileFetchResult.Found) {
        profileResult = cacheResult
      }
    }

    // Step 6: Validate profile and commit session
    return when (val finalResult = profileResult) {
      is ProfileFetchResult.NotFound -> {
        Log.w(TAG, "Startup session: Authenticated Firebase user $email ($uid) has no Firestore document at /users/$uid")
        StartupSessionResult.MissingProfile(uid = uid, email = email)
      }

      is ProfileFetchResult.ParseError -> {
        StartupSessionResult.Error(finalResult.message, isRecoverableNetworkError = false)
      }

      is ProfileFetchResult.PermissionOrAuthError -> {
        Log.e(TAG, "Startup Firestore verification denied for /users/$uid [${finalResult.code}]: ${finalResult.message}")
        StartupSessionResult.Error(
          message = "Cloud Firestore verification failed [${finalResult.code}]: ${finalResult.message}",
          isRecoverableNetworkError = finalResult.code.equals("UNAUTHENTICATED", ignoreCase = true)
        )
      }

      is ProfileFetchResult.TransientError -> {
        // CRITICAL: Never call signOut() or clearSession() on transient offline errors!
        // Preserving FirebaseAuth + AppPreferences ensures the session auto-restores once online.
        Log.w(TAG, "Startup session offline without cached profile for /users/$uid [${finalResult.code}]: ${finalResult.message}")
        StartupSessionResult.Error(
          message = "Unable to verify your saved session while offline (${finalResult.code}). Check your internet connection and tap Retry.",
          isRecoverableNetworkError = true
        )
      }

      is ProfileFetchResult.Found -> {
        val account = finalResult.account
        if (account.id != uid) {
          backend.signOut()
          AppPreferences.clearSession()
          _currentUserId.value = null
          _currentUser.value = null
          syncActiveUserState()
          StartupSessionResult.Error(
            message = "Security mismatch: Document ID (${account.id}) does not match authenticated UID ($uid).",
            isRecoverableNetworkError = false
          )
        } else if (!account.isActive) {
          backend.signOut()
          clearLocalSessionState()
          StartupSessionResult.Error(
            message = ACCOUNT_DISABLED_MESSAGE,
            isRecoverableNetworkError = false
          )
        } else {
          advanceAuthSessionGeneration()
          _sessionRevokedReason.value = null
          _users.value = mapOf(account.id to account)
          _pendingResources.value = emptyList()
          _currentUserId.value = account.id
          syncActiveUserState()
          AppPreferences.setRememberMe(true, account.id, account.email)
          if (useCloudBackend && booksListenerRegistration == null) {
            initFirestoreListeners()
          }
          attachRuntimeAuthStateListener()
          attachCurrentUserStatusListener(account.id)
          Log.i(
            TAG,
            "Startup session: Verified active profile for ${account.fullName} ($uid, fromCache=${finalResult.fromCache})"
          )

          if (account.role == UserRole.ADMIN) {
            coroutineScope.launch { refreshAdminData() }
          } else {
            detachAdminListeners()
            attachResearchPapersListener()
            attachUserFeedbackListener()
            attachSyllabusListener()
            attachPreviousYearPapersListener()
            attachClinicalSkillsListener()
            attachCompetitiveBooksListener()
            attachCompetitiveExamCategoriesListener()
            coroutineScope.launch { refreshBooksSuspend() }
          }

          StartupSessionResult.Authenticated(account)
        }
      }
    }
  }

  /**
   * Phase 1 & 2: Live Firebase Authentication with signInWithEmailAndPassword() and Cloud Firestore server read.
   * Requirement A: Eliminates silent in-memory fallback paths.
   * Requirement B: Uses authenticated Firebase user (UID and canonical email) as source of truth.
   * Requirement C: If profile does not exist on ordinary login, returns ProfileNotFoundException.
   * Requirement D: Strictly requires initialized FirebaseConfig services.
   * Requirement E & F: Strictly requires server verification before committing session or returning success.
   * Remember Me: Persists user preference securely in AppPreferences (zero password storage).
   */
  suspend fun loginSuspend(email: String, pass: String, remember: Boolean = true): Result<UserAccount> {
    val cleanEmail = email.trim().lowercase()
    if (cleanEmail.isBlank()) return Result.failure(IllegalArgumentException("Email address is required"))
    if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) return Result.failure(IllegalArgumentException("Please enter a valid educational email address"))
    if (pass.isBlank()) return Result.failure(IllegalArgumentException("Password is required"))
    if (pass.length < 6) return Result.failure(IllegalArgumentException("Password must be at least 6 characters long"))

    val auth = cloudAuth
      ?: return Result.failure(IllegalStateException("Firebase Authentication service is unavailable."))
    val fs = cloudFirestore
      ?: return Result.failure(IllegalStateException("Cloud Firestore database service is unavailable."))

    return try {
      cancelPendingLogout(awaitCompletion = true)
      val authResult = auth.signInWithEmailAndPassword(cleanEmail, pass).awaitResult()
      val authUser = auth.currentUser
        ?: return Result.failure(IllegalStateException("Firebase Authentication succeeded but currentUser is null."))
      val authUid = authUser.uid
      val authEmail = authUser.email ?: cleanEmail

      if (authUid.isBlank()) {
        auth.signOut()
        return Result.failure(IllegalStateException("Firebase Authentication returned an invalid empty UID."))
      }

      // Read profile from Firestore using Source.SERVER to strictly verify remote cloud existence
      val doc = try {
        fs.collection("users").document(authUid).get(Source.SERVER).awaitResult()
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        auth.signOut()
        val code = fse.code.name
        Log.e(TAG, "Cloud Firestore server read failed for /users/$authUid [$code]: ${fse.message}", fse)
        return Result.failure(Exception("Cloud Firestore server read failed for UID $authUid [$code]: ${fse.message}", fse))
      } catch (ex: Exception) {
        auth.signOut()
        Log.e(TAG, "Cloud Firestore server read error for /users/$authUid: ${ex.message}", ex)
        return Result.failure(Exception("Cloud Firestore server error for UID $authUid: ${ex.message}", ex))
      }

      if (!doc.exists()) {
        // Requirement C: On ordinary login, do not silently invent a profile or assign an arbitrary Student role.
        // Return a clear recoverable profile-missing error and provide a secure recovery path.
        Log.w(TAG, "Authenticated user $authEmail ($authUid) has no Firestore document at /users/$authUid")
        return Result.failure(
          ProfileNotFoundException(
            uid = authUid,
            email = authEmail,
            message = "Signed in as $authEmail (UID: $authUid), but no Cloud Firestore profile exists at /users/$authUid. Please complete profile registration to create your cloud account."
          )
        )
      }

      val account = parseUserAccount(doc) ?: run {
        auth.signOut()
        AppPreferences.clearSession()
        return Result.failure(IllegalStateException("Failed to parse Cloud Firestore user document at /users/$authUid."))
      }

      // Security check: Verify that doc.id matches authenticated UID
      if (account.id != authUid) {
        auth.signOut()
        AppPreferences.clearSession()
        return Result.failure(IllegalStateException("Security mismatch: Document ID (${account.id}) does not match authenticated UID ($authUid)."))
      }

      // Check if account has been deactivated
      if (!account.isActive) {
        auth.signOut()
        clearLocalSessionState()
        return Result.failure(IllegalStateException(ACCOUNT_DISABLED_MESSAGE))
      }

      // Securely & synchronously persist Remember Login preference BEFORE async catalog/admin fetches
      // so a sudden force-stop, task kill, or admin-refresh error never loses the user's preference.
      // Never stores passwords or auth tokens.
      AppPreferences.setRememberMe(
        enabled = remember,
        uid = if (remember) account.id else null,
        email = if (remember) account.email else null
      )
      AppPreferences.saveLastSignInEmail(account.email)

      // Only after server verification succeeds may the repository update state.
      // Never retain stale mock users or other users' private profiles in memory.
      advanceAuthSessionGeneration()
      _sessionRevokedReason.value = null
      _users.value = mapOf(account.id to account)
      _pendingResources.value = emptyList()
      _adminUsersError.value = null
      _pendingQueueError.value = null
      _currentUserId.value = account.id
      syncActiveUserState()
      attachRuntimeAuthStateListener()
      attachCurrentUserStatusListener(account.id)

      if (account.role == UserRole.ADMIN) {
        refreshAdminData()
      } else {
        detachAdminListeners()
        attachResearchPapersListener()
        attachUserFeedbackListener()
        attachSyllabusListener()
        attachPreviousYearPapersListener()
        attachClinicalSkillsListener()
        attachCompetitiveBooksListener()
        attachCompetitiveExamCategoriesListener()
        coroutineScope.launch { refreshBooksSuspend() }
      }

      addAuthNotification("Welcome back, ${account.fullName}! (${account.role.label})")
      Result.success(account)
    } catch (e: FirebaseAuthInvalidCredentialsException) {
      Result.failure(IllegalArgumentException("Invalid email address or password."))
    } catch (e: FirebaseAuthInvalidUserException) {
      when (e.errorCode) {
        "ERROR_USER_DISABLED" -> {
          AppPreferences.clearSession()
          Result.failure(IllegalStateException(ACCOUNT_DISABLED_MESSAGE))
        }
        "ERROR_USER_NOT_FOUND" -> {
          Result.failure(IllegalArgumentException("No account registered with email $cleanEmail in Firebase."))
        }
        else -> {
          AppPreferences.clearSession()
          Result.failure(IllegalStateException("Your account cannot sign in right now. Please contact an administrator."))
        }
      }
    } catch (e: FirebaseAuthException) {
      if (e.errorCode == "ERROR_USER_DISABLED") {
        AppPreferences.clearSession()
        Result.failure(IllegalStateException(ACCOUNT_DISABLED_MESSAGE))
      } else {
        Log.e(TAG, "Firebase auth login error [${e.errorCode}]: ${e.message}", e)
        Result.failure(e)
      }
    } catch (e: ProfileNotFoundException) {
      Result.failure(e)
    } catch (e: Exception) {
      Log.e(TAG, "Firebase login error: ${e.message}", e)
      Result.failure(e)
    }
  }

  /**
   * Secure recovery path for an authenticated Firebase user whose /users/{uid} document does not exist.
   * Requirement B: Uses FirebaseAuth.currentUser.uid and FirebaseAuth.currentUser.email as source of truth.
   * Requirement E & F: Awaits server write acknowledgement and performs server-source read verification before committing session.
   * Requirement G: Prevents ADMIN role assignment.
   */
  suspend fun completeMissingProfile(
    fullName: String,
    course: String,
    institution: String,
    semesterOrYear: Int,
    role: UserRole = UserRole.STUDENT,
    remember: Boolean = true
  ): Result<UserAccount> {
    if (fullName.isBlank()) return Result.failure(IllegalArgumentException("Full name is required"))

    val auth = cloudAuth
      ?: return Result.failure(IllegalStateException("Firebase Authentication is unavailable."))
    val fs = cloudFirestore
      ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))

    val currentUser = auth.currentUser
      ?: return Result.failure(IllegalStateException("No authenticated Firebase user session found. Please sign in first."))

    val authUid = currentUser.uid
    val authEmail = currentUser.email
      ?: return Result.failure(IllegalStateException("Authenticated Firebase account does not have an associated email address."))

    // Security Rule G: Public profile creation can NEVER be ADMIN
    val assignedRole = if (role == UserRole.ADMIN) UserRole.STUDENT else role

    val now = SimpleDateFormat("dd MMMM yyyy, hh:mm a", Locale.getDefault()).format(Date())
    val nowFormattedShort = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date())

    val newAccount = UserAccount(
      id = authUid,
      email = authEmail,
      fullName = fullName.trim(),
      role = assignedRole,
      course = course.ifBlank { if (assignedRole == UserRole.TEACHER) "Nursing Faculty & Instruction" else "B.Sc. Nursing (INC Curriculum)" },
      institution = institution.ifBlank { "College of Nursing" },
      semesterOrYear = semesterOrYear.coerceIn(1, 8),
      isEmailVerified = currentUser.isEmailVerified,
      joinedDate = nowFormattedShort,
      registrationDateTime = now,
      registeredAtMillis = System.currentTimeMillis(),
      bookmarkedBookIds = emptySet(),
      savedPaperIds = emptySet(),
      savedMaterialIds = emptySet(),
      readingHistory = emptyList(),
      quizHistory = emptyList(),
      solvedMcqCount = 0,
      studyStreakDays = 0,
      hoursLogged = 0.0,
      isActive = true
    )

    val userMap = buildUserMap(newAccount)

    return try {
      // Check if profile already existed on server to prevent overwriting disabled accounts
      // or sending duplicate notifications on recovery retries
      val existingServerDoc = runCatching {
        fs.collection("users").document(authUid).get(Source.SERVER).awaitResult()
      }.getOrNull()
      val profileAlreadyExisted = existingServerDoc?.exists() == true
      if (existingServerDoc != null && profileAlreadyExisted && !parseIsActiveSafely(existingServerDoc)) {
        clearLocalSessionState()
        runCatching { auth.signOut() }
        return Result.failure(IllegalStateException(ACCOUNT_DISABLED_MESSAGE))
      }

      // 1. Write to Cloud Firestore using authenticated session
      fs.collection("users").document(authUid).set(userMap).awaitResult()

      // 2. Server-source read verification (Source.SERVER)
      val serverDoc = fs.collection("users").document(authUid)
        .get(Source.SERVER).awaitResult()

      if (!serverDoc.exists()) {
        return Result.failure(
          IllegalStateException("Profile write completed, but server-source read confirmed document does not exist at /users/$authUid.")
        )
      }

      val verifiedAccount = parseUserAccount(serverDoc) ?: newAccount

      if (verifiedAccount.id != authUid || !verifiedAccount.email.equals(authEmail, ignoreCase = true)) {
        return Result.failure(
          IllegalStateException("Server-verified profile data does not match authenticated user ($authUid / $authEmail).")
        )
      }

      if (!verifiedAccount.isActive) {
        clearLocalSessionState()
        runCatching { auth.signOut() }
        return Result.failure(IllegalStateException(ACCOUNT_DISABLED_MESSAGE))
      }

      // 3. Commit session & durable Remember Login preference only after server confirmation
      AppPreferences.setRememberMe(
        enabled = remember,
        uid = if (remember) verifiedAccount.id else null,
        email = if (remember) verifiedAccount.email else null
      )
      AppPreferences.saveLastSignInEmail(verifiedAccount.email)
      advanceAuthSessionGeneration()
      _sessionRevokedReason.value = null
      _users.update { it + (authUid to verifiedAccount) }
      _currentUserId.value = authUid
      syncActiveUserState()
      attachRuntimeAuthStateListener()
      attachCurrentUserStatusListener(authUid)
      attachResearchPapersListener()
      attachUserFeedbackListener()
      attachSyllabusListener()
      attachPreviousYearPapersListener()
      attachClinicalSkillsListener()
      attachCompetitiveBooksListener()
      attachCompetitiveExamCategoriesListener()

      if (!profileAlreadyExisted) {
        val idToken = runCatching { currentUser.getIdToken(false).awaitResult().token }.getOrNull()
        triggerNewRegistrationNotification(verifiedAccount, now, idToken)
      }
      addAuthNotification("Welcome to Nursing Library, ${verifiedAccount.fullName}! (${verifiedAccount.role.label})")

      Result.success(verifiedAccount)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      val code = fse.code.name
      Log.e(TAG, "Cloud Firestore profile creation failed for UID $authUid [$code]: ${fse.message}", fse)
      Result.failure(Exception("Cloud Firestore profile write failed [$code]: ${fse.message}", fse))
    } catch (ex: Exception) {
      Log.e(TAG, "Profile completion error for UID $authUid: ${ex.message}", ex)
      Result.failure(ex)
    }
  }

  /**
   * Synchronous registration method (maintains 100% compatibility with unit and Robolectric tests).
   */
  fun registerUser(
    fullName: String,
    email: String,
    pass: String,
    confirmPass: String,
    course: String,
    institution: String,
    semesterOrYear: Int,
    requestedRole: UserRole = UserRole.STUDENT
  ): Result<UserAccount> {
    if (fullName.isBlank()) return Result.failure(IllegalArgumentException("Full name is required"))
    val cleanEmail = email.trim().lowercase()
    if (cleanEmail.isBlank()) return Result.failure(IllegalArgumentException("Email address is required"))
    if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) return Result.failure(IllegalArgumentException("Please enter a valid educational email address"))
    if (pass.length < 6) return Result.failure(IllegalArgumentException("Password must be at least 6 characters long"))
    if (pass != confirmPass) return Result.failure(IllegalArgumentException("Passwords do not match"))

    // Check if email already registered in local cache
    if (_users.value.values.any { it.email.equals(cleanEmail, ignoreCase = true) }) {
      return Result.failure(IllegalArgumentException("An account with email $cleanEmail already exists."))
    }

    // Security Rule: Public registration can NEVER register as Admin
    val assignedRole = if (requestedRole == UserRole.ADMIN) UserRole.STUDENT else requestedRole

    val newId = "usr_${System.currentTimeMillis()}"
    val now = SimpleDateFormat("dd MMMM yyyy, hh:mm a", Locale.getDefault()).format(Date())
    val nowFormattedShort = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date())

    val newAccount = UserAccount(
      id = newId,
      email = cleanEmail,
      fullName = fullName.trim(),
      role = assignedRole,
      course = course.ifBlank { if (assignedRole == UserRole.TEACHER) "Nursing Faculty & Instruction" else "B.Sc. Nursing (INC Curriculum)" },
      institution = institution.ifBlank { "College of Nursing" },
      semesterOrYear = semesterOrYear.coerceIn(1, 8),
      isEmailVerified = true,
      joinedDate = nowFormattedShort,
      registrationDateTime = now,
      registeredAtMillis = System.currentTimeMillis(),
      bookmarkedBookIds = emptySet(),
      savedPaperIds = emptySet(),
      savedMaterialIds = emptySet(),
      readingHistory = emptyList(),
      quizHistory = emptyList(),
      solvedMcqCount = 0,
      studyStreakDays = 0,
      hoursLogged = 0.0,
      isActive = true
    )

    _users.update { it + (newId to newAccount) }
    _currentUserId.value = newId
    AppPreferences.saveLastSignInEmail(newAccount.email)
    syncActiveUserState()

    triggerNewRegistrationNotification(newAccount, now, firebaseIdToken = null)
    addAuthNotification("Welcome to Nursing Library, ${newAccount.fullName}! (${newAccount.role.label})")

    return Result.success(newAccount)
  }

  /**
   * Phase 1 & Phase 2: Live Firebase Authentication and Cloud Firestore Registration.
   * Connects to createUserWithEmailAndPassword() and saves user profile to /users/{uid}.
   * Requirement 1: Does NOT report registration as successful until the Firestore user profile
   * write is acknowledged by the server.
   * Requirement 2: A timeout or failure does not silently convert an unconfirmed write into Result.success().
   * Requirement 3: If Firebase Authentication account creation succeeds but Firestore profile
   * creation is not acknowledged, preserves original Firebase UID in _pendingRegistrations and
   * implements safe credential-verified retry recovery.
   * Requirement 4: Never creates a second Firebase Auth account or random fallback user ID.
   */
  suspend fun registerUserSuspend(
    fullName: String,
    email: String,
    pass: String,
    confirmPass: String,
    course: String,
    institution: String,
    semesterOrYear: Int,
    requestedRole: UserRole = UserRole.STUDENT,
    remember: Boolean = true
  ): Result<UserAccount> {
    if (fullName.isBlank()) return Result.failure(IllegalArgumentException("Full name is required"))
    val cleanEmail = email.trim().lowercase()
    if (cleanEmail.isBlank()) return Result.failure(IllegalArgumentException("Email address is required"))
    if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) return Result.failure(IllegalArgumentException("Please enter a valid educational email address"))
    if (pass.length < 6) return Result.failure(IllegalArgumentException("Password must be at least 6 characters long"))
    if (pass != confirmPass) return Result.failure(IllegalArgumentException("Passwords do not match"))

    // Security Rule G: Public registration can NEVER register as Admin
    val assignedRole = if (requestedRole == UserRole.ADMIN) UserRole.STUDENT else requestedRole

    val auth = cloudAuth
      ?: return Result.failure(IllegalStateException("Firebase Authentication service is unavailable."))
    val fs = cloudFirestore
      ?: return Result.failure(IllegalStateException("Cloud Firestore database service is unavailable."))

    // Attempt Firebase Authentication creation or recover original UID if this is a registration retry
    val authUserResult: Result<com.google.firebase.auth.FirebaseUser> = try {
      val authResult = auth.createUserWithEmailAndPassword(cleanEmail, pass).awaitResult()
      val createdUser = authResult.user
      if (createdUser == null || createdUser.uid.isBlank()) {
        Result.failure(IllegalStateException("Firebase Authentication did not return a valid user."))
      } else {
        Result.success(createdUser)
      }
    } catch (e: FirebaseAuthUserCollisionException) {
      // Requirement C: On registration retry, verify credentials and recover existing UID
      try {
        val signInResult = auth.signInWithEmailAndPassword(cleanEmail, pass).awaitResult()
        val recoveredUser = signInResult.user
        if (recoveredUser == null || recoveredUser.uid.isBlank()) {
          Result.failure(IllegalArgumentException("An account with email $cleanEmail already exists in Firebase, but credentials could not be verified."))
        } else {
          Log.i(TAG, "Safely recovered existing Firebase UID ${recoveredUser.uid} for registration retry on $cleanEmail")
          Result.success(recoveredUser)
        }
      } catch (signInEx: Exception) {
        Result.failure(IllegalArgumentException("An account with email $cleanEmail already exists in Firebase. Please enter the correct password to sign in."))
      }
    } catch (e: FirebaseAuthWeakPasswordException) {
      Result.failure(IllegalArgumentException("The password is too weak. Please use at least 6 characters."))
    } catch (e: FirebaseAuthInvalidCredentialsException) {
      Result.failure(IllegalArgumentException("The email address is improperly formatted."))
    } catch (e: Exception) {
      Log.w(TAG, "Firebase Auth registration error: ${e.message}", e)
      Result.failure(IllegalArgumentException(e.message ?: "Authentication failed"))
    }

    if (authUserResult.isFailure) {
      return Result.failure(authUserResult.exceptionOrNull() ?: IllegalStateException("Authentication failed"))
    }

    val authUser = authUserResult.getOrThrow()
    val uid = authUser.uid
    // Requirement B: Use authenticated Firebase user email as canonical source of truth
    val canonicalEmail = authUser.email ?: cleanEmail

    val now = SimpleDateFormat("dd MMMM yyyy, hh:mm a", Locale.getDefault()).format(Date())
    val nowFormattedShort = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date())

    // Step A: Check if this user's profile was ALREADY created and confirmed on Firestore server
    try {
      val checkDoc = fs.collection("users").document(uid).get(Source.SERVER).awaitResult()
      if (checkDoc.exists()) {
        Log.i(TAG, "User profile /users/$uid already exists on Firestore server.")
        val confirmedAccount = parseUserAccount(checkDoc)
        if (confirmedAccount != null && confirmedAccount.id == uid) {
          if (!confirmedAccount.isActive) {
            auth.signOut()
            AppPreferences.clearSession()
            return Result.failure(IllegalStateException("This account has been deactivated by an administrator."))
          }
          AppPreferences.setRememberMe(
            enabled = remember,
            uid = if (remember) confirmedAccount.id else null,
            email = if (remember) confirmedAccount.email else null
          )
          AppPreferences.saveLastSignInEmail(confirmedAccount.email)
          advanceAuthSessionGeneration()
          _sessionRevokedReason.value = null
          _users.update { it + (uid to confirmedAccount) }
          _currentUserId.value = uid
          syncActiveUserState()
          attachRuntimeAuthStateListener()
          attachCurrentUserStatusListener(uid)
          if (confirmedAccount.role == UserRole.ADMIN) {
            refreshAdminData()
          } else {
            detachAdminListeners()
            attachResearchPapersListener()
            attachUserFeedbackListener()
            attachSyllabusListener()
            attachPreviousYearPapersListener()
            attachClinicalSkillsListener()
            attachCompetitiveBooksListener()
            attachCompetitiveExamCategoriesListener()
            coroutineScope.launch { refreshBooksSuspend() }
          }
          return Result.success(confirmedAccount)
        }
      }
    } catch (e: Exception) {
      Log.i(TAG, "Pre-check get() on /users/$uid: ${e.message} (will proceed to write)")
    }

    val newAccount = UserAccount(
      id = uid,
      email = canonicalEmail,
      fullName = fullName.trim(),
      role = assignedRole,
      course = course.ifBlank { if (assignedRole == UserRole.TEACHER) "Nursing Faculty & Instruction" else "B.Sc. Nursing (INC Curriculum)" },
      institution = institution.ifBlank { "College of Nursing" },
      semesterOrYear = semesterOrYear.coerceIn(1, 8),
      isEmailVerified = authUser.isEmailVerified,
      joinedDate = nowFormattedShort,
      registrationDateTime = now,
      registeredAtMillis = System.currentTimeMillis(),
      bookmarkedBookIds = emptySet(),
      savedPaperIds = emptySet(),
      savedMaterialIds = emptySet(),
      readingHistory = emptyList(),
      quizHistory = emptyList(),
      solvedMcqCount = 0,
      studyStreakDays = 0,
      hoursLogged = 0.0,
      isActive = true
    )

    val userMap = buildUserMap(newAccount)

    return try {
      // Step B: Write profile to Cloud Firestore and wait for server acknowledgment
      fs.collection("users").document(uid).set(userMap).awaitResult()

      // Step C: Subsequent server read verification (Source.SERVER)
      val verifiedDoc = fs.collection("users").document(uid).get(Source.SERVER).awaitResult()

      if (!verifiedDoc.exists()) {
        auth.signOut()
        return Result.failure(
          IllegalStateException("Profile write completed, but server-source read confirmed document does not exist at /users/$uid.")
        )
      }

      val verifiedAccount = parseUserAccount(verifiedDoc) ?: newAccount
      if (verifiedAccount.id != uid || !verifiedAccount.email.equals(canonicalEmail, ignoreCase = true)) {
        auth.signOut()
        return Result.failure(
          IllegalStateException("Server-verified document mismatch for /users/$uid.")
        )
      }

      // Step D: Only after server verification succeeds, persist Remember Login & commit session
      AppPreferences.setRememberMe(
        enabled = remember,
        uid = if (remember) verifiedAccount.id else null,
        email = if (remember) verifiedAccount.email else null
      )
      AppPreferences.saveLastSignInEmail(verifiedAccount.email)
      advanceAuthSessionGeneration()
      _sessionRevokedReason.value = null
      _users.update { it + (uid to verifiedAccount) }
      _currentUserId.value = uid
      syncActiveUserState()
      attachRuntimeAuthStateListener()
      attachCurrentUserStatusListener(uid)
      attachResearchPapersListener()
      attachUserFeedbackListener()
      attachSyllabusListener()
      attachPreviousYearPapersListener()
      attachClinicalSkillsListener()
      attachCompetitiveBooksListener()
      attachCompetitiveExamCategoriesListener()

      // Trigger server-side Gmail notification non-blockingly AFTER both Firebase Auth + Firestore save succeed.
      // Email delivery failure or unconfigured backend NEVER blocks or fails registration.
      val idToken = runCatching { authUser.getIdToken(false).awaitResult().token }.getOrNull()
      triggerNewRegistrationNotification(verifiedAccount, now, idToken)
      addAuthNotification("Welcome to Nursing Library, ${verifiedAccount.fullName}! (${verifiedAccount.role.label})")

      Result.success(verifiedAccount)
    } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
      auth.signOut()
      val code = fse.code.name
      Log.e(TAG, "Firestore profile creation failed for UID $uid [$code]: ${fse.message}", fse)
      Result.failure(Exception("Cloud Firestore profile write failed [$code]: ${fse.message}", fse))
    } catch (ex: Exception) {
      auth.signOut()
      Log.e(TAG, "Firestore registration error for UID $uid: ${ex.message}", ex)
      Result.failure(ex)
    }
  }

  /**
   * Triggers a deduplicated, non-blocking server-side Gmail notification for genuinely NEW
   * STUDENT or TEACHER registrations only. Never invoked on login or profile edits.
   */
  private fun triggerNewRegistrationNotification(
    newAccount: UserAccount,
    now: String,
    firebaseIdToken: String?
  ) {
    // Strictly restrict to public STUDENT and TEACHER accounts
    if (newAccount.role != UserRole.STUDENT && newAccount.role != UserRole.TEACHER) {
      return
    }
    if (newAccount.id.isBlank()) return

    val uid = newAccount.id
    // Client-side at-most-once guard (paired with server-side Firestore /admin_notifications/reg_{uid} lock)
    if (AppPreferences.isRegistrationNotificationDelivered(uid)) {
      Log.i(TAG, "Skipping duplicate registration email notification for already-delivered UID $uid")
      return
    }
    val prevState = registrationNotificationStates.putIfAbsent(uid, "IN_PROGRESS")
    if (prevState == "DELIVERED" || prevState == "IN_PROGRESS") {
      Log.i(TAG, "Skipping duplicate registration email notification for UID $uid (state=$prevState)")
      return
    }
    registrationNotificationStates[uid] = "IN_PROGRESS"

    val payload = RegistrationNotificationPayload.fromUserAccount(
      account = newAccount,
      registrationDateTime = now,
      recipientEmail = ADMIN_EMAIL_RECIPIENT
    )
    pendingRetryNotificationPayloads[uid] = payload

    upsertLocalAdminNotificationLog(
      payload = payload,
      status = "PENDING",
      deliveryStatus = "Pending Server Email Delivery",
      attemptCount = 1,
      lastError = null,
      deduplicated = false
    )

    notificationScope.launch {
      executeRegistrationNotificationDispatch(
        payload = payload,
        firebaseIdToken = firebaseIdToken,
        attemptCount = 1
      )
    }
  }

  /**
   * Safely retries a previously FAILED (or NOT_CONFIGURED) registration email notification for [uid].
   * Strictly refuses to send duplicate emails for UIDs already marked DELIVERED.
   */
  suspend fun retryRegistrationNotificationSuspend(
    uid: String,
    firebaseIdToken: String? = null
  ): RegistrationNotificationResult {
    if (uid.isBlank()) {
      return RegistrationNotificationResult.Failed("Invalid UID for notification retry.", retryable = false)
    }
    if (AppPreferences.isRegistrationNotificationDelivered(uid) || registrationNotificationStates[uid] == "DELIVERED") {
      return RegistrationNotificationResult.Delivered(notificationId = "reg_$uid", deduplicated = true)
    }
    val payload = pendingRetryNotificationPayloads[uid]
      ?: _users.value[uid]?.takeIf { it.role == UserRole.STUDENT || it.role == UserRole.TEACHER }
        ?.let { RegistrationNotificationPayload.fromUserAccount(it) }
      ?: return RegistrationNotificationResult.Failed("No pending registration notification found for UID $uid.", retryable = false)

    val currentAttempt = (_adminNotificationLogs.value.firstOrNull { it.id == payload.notificationId }?.attemptCount ?: 1) + 1
    if (registrationNotificationStates[uid] == "IN_PROGRESS") {
      return RegistrationNotificationResult.Delivered(notificationId = payload.notificationId, deduplicated = true)
    }
    registrationNotificationStates[uid] = "IN_PROGRESS"

    val tokenToUse = firebaseIdToken ?: runCatching {
      val authUser = cloudAuth?.currentUser
      if (authUser != null && authUser.uid == uid) {
        authUser.getIdToken(false).awaitResult().token
      } else {
        null
      }
    }.getOrNull()

    return executeRegistrationNotificationDispatch(
      payload = payload,
      firebaseIdToken = tokenToUse,
      attemptCount = currentAttempt
    )
  }

  private suspend fun executeRegistrationNotificationDispatch(
    payload: RegistrationNotificationPayload,
    firebaseIdToken: String?,
    attemptCount: Int
  ): RegistrationNotificationResult {
    val uid = payload.uid
    return try {
      val result = registrationNotificationDispatcher.notifyNewRegistration(payload, firebaseIdToken)
      when (result) {
        is RegistrationNotificationResult.Delivered -> {
          registrationNotificationStates[uid] = "DELIVERED"
          pendingRetryNotificationPayloads.remove(uid)
          AppPreferences.markRegistrationNotificationDelivered(uid)
          upsertLocalAdminNotificationLog(
            payload = payload,
            status = "DELIVERED",
            deliveryStatus = if (result.deduplicated) {
              "Already Delivered to $ADMIN_EMAIL_RECIPIENT"
            } else {
              "Delivered to $ADMIN_EMAIL_RECIPIENT"
            },
            attemptCount = attemptCount,
            lastError = null,
            deduplicated = result.deduplicated
          )
          Log.i(TAG, "Registration email notification delivered for UID $uid (deduplicated=${result.deduplicated})")
        }

        is RegistrationNotificationResult.NotConfigured -> {
          registrationNotificationStates[uid] = "NOT_CONFIGURED"
          AppPreferences.markRegistrationNotificationFailed(uid)
          upsertLocalAdminNotificationLog(
            payload = payload,
            status = "NOT_CONFIGURED",
            deliveryStatus = "Not Configured (Server Email Backend Pending)",
            attemptCount = attemptCount,
            lastError = result.reason,
            deduplicated = false
          )
          Log.w(TAG, "Registration email notification skipped for UID $uid: ${result.reason}")
        }

        is RegistrationNotificationResult.Failed -> {
          registrationNotificationStates[uid] = "FAILED"
          if (result.retryable) {
            AppPreferences.markRegistrationNotificationFailed(uid)
          }
          upsertLocalAdminNotificationLog(
            payload = payload,
            status = "FAILED",
            deliveryStatus = if (result.retryable) "Delivery Failed (Retry Queued)" else "Delivery Rejected",
            attemptCount = attemptCount,
            lastError = result.errorMessage,
            deduplicated = false
          )
          Log.w(TAG, "Registration email notification failed safely for UID $uid (attempt $attemptCount): ${result.errorMessage}")
        }
      }
      result
    } catch (e: Exception) {
      val msg = e.message ?: "Unexpected notification dispatch error"
      registrationNotificationStates[uid] = "FAILED"
      AppPreferences.markRegistrationNotificationFailed(uid)
      upsertLocalAdminNotificationLog(
        payload = payload,
        status = "FAILED",
        deliveryStatus = "Delivery Failed (Retry Queued)",
        attemptCount = attemptCount,
        lastError = msg,
        deduplicated = false
      )
      Log.w(TAG, "Registration email notification exception caught safely for UID $uid: $msg")
      RegistrationNotificationResult.Failed(errorMessage = msg, retryable = true)
    }
  }

  private fun upsertLocalAdminNotificationLog(
    payload: RegistrationNotificationPayload,
    status: String,
    deliveryStatus: String,
    attemptCount: Int,
    lastError: String?,
    deduplicated: Boolean
  ) {
    val updatedLog = AdminNotificationLog(
      id = payload.notificationId,
      recipient = payload.recipientEmail,
      subject = "New User Registration - Nursing Library",
      userName = payload.fullName,
      userEmail = payload.email,
      userRole = payload.roleLabel,
      registrationDate = payload.registrationDateTime,
      timestampMillis = System.currentTimeMillis(),
      deliveryStatus = deliveryStatus,
      body = payload.buildSummaryBody(),
      uid = payload.uid,
      course = payload.course,
      semesterOrYear = payload.semesterOrYear,
      institution = payload.displayInstitution,
      status = status,
      attemptCount = attemptCount,
      lastError = lastError,
      deduplicated = deduplicated
    )
    _adminNotificationLogs.update { existing ->
      listOf(updatedLog) + existing.filterNot { it.id == updatedLog.id }
    }
  }

  private fun addAuthNotification(message: String) {
    _notifications.update { list ->
      listOf(
        LibraryNotification(
          id = "auth_${System.currentTimeMillis()}",
          title = "Authentication Update",
          message = message,
          time = "Just now",
          type = "AUTH"
        )
      ) + list
    }
  }

  /**
   * Sends a Firebase Authentication password reset email without revealing whether the account exists.
   * Works for Student, Teacher/Educator, and Administrator Firebase accounts.
   * Never logs passwords or reset tokens.
   */
  suspend fun requestPasswordResetSuspend(email: String): Result<String> {
    val cleanEmail = email.trim().lowercase()
    if (cleanEmail.isBlank()) {
      return Result.failure(IllegalArgumentException("Please enter your email address."))
    }
    if (!EMAIL_REGEX.matches(cleanEmail)) {
      return Result.failure(IllegalArgumentException("Please enter a valid email address (e.g., scholar@nursing.edu)."))
    }

    val auth = if (useCloudBackend) FirebaseConfig.auth else null
    if (auth == null) {
      return if (useCloudBackend) {
        Result.failure(IllegalStateException("Firebase Authentication service is unavailable. Please try again later."))
      } else {
        // Local / unit test mode without live Firebase backend:
        // Never enumerate _users; always return the same generic confirmation.
        Result.success(GENERIC_PASSWORD_RESET_MESSAGE)
      }
    }

    return try {
      withTimeout(15000L) {
        auth.sendPasswordResetEmail(cleanEmail).awaitResult()
      }
      Log.i(TAG, "Password reset request processed via Firebase Authentication.")
      Result.success(GENERIC_PASSWORD_RESET_MESSAGE)
    } catch (_: FirebaseAuthInvalidUserException) {
      // Do not reveal whether the email address exists in Firebase Auth.
      Result.success(GENERIC_PASSWORD_RESET_MESSAGE)
    } catch (_: FirebaseAuthInvalidCredentialsException) {
      Result.failure(IllegalArgumentException("Please enter a valid email address."))
    } catch (_: FirebaseTooManyRequestsException) {
      Result.failure(
        IllegalStateException("Too many password reset requests. Please wait a few minutes and try again.")
      )
    } catch (_: FirebaseNetworkException) {
      Result.failure(
        IllegalStateException("Network error while sending password reset email. Please check your internet connection and try again.")
      )
    } catch (_: TimeoutCancellationException) {
      Result.failure(
        IllegalStateException("Request timed out while contacting Firebase Authentication. Please check your connection and try again.")
      )
    } catch (e: FirebaseAuthException) {
      val message = when (e.errorCode) {
        "ERROR_TOO_MANY_REQUESTS" ->
          "Too many password reset requests. Please wait a few minutes and try again."
        "ERROR_INVALID_EMAIL" ->
          "Please enter a valid email address."
        "ERROR_NETWORK_REQUEST_FAILED" ->
          "Network error while sending password reset email. Please check your internet connection and try again."
        else ->
          "Unable to send password reset email right now (${e.errorCode}). Please try again later."
      }
      Log.w(TAG, "Firebase password reset failed [${e.errorCode}]")
      Result.failure(IllegalStateException(message))
    } catch (e: Exception) {
      val msg = if (e.message?.contains("network", ignoreCase = true) == true ||
        e.message?.contains("connect", ignoreCase = true) == true
      ) {
        "Network error while sending password reset email. Please check your internet connection and try again."
      } else {
        "Unable to send password reset email right now. Please try again later."
      }
      Log.w(TAG, "Password reset error: ${e.javaClass.simpleName}")
      Result.failure(IllegalStateException(msg))
    }
  }

  fun requestPasswordReset(email: String): Result<String> {
    val cleanEmail = email.trim().lowercase()
    if (cleanEmail.isBlank() || !EMAIL_REGEX.matches(cleanEmail)) {
      return Result.failure(IllegalArgumentException("Please provide a valid email address."))
    }
    return Result.success(GENERIC_PASSWORD_RESET_MESSAGE)
  }

  fun logout() {
    val previousUid: String?
    val logoutGen: Long
    val priorJob: Job?
    synchronized(authSessionLock) {
      previousUid = _currentUserId.value ?: resolveActiveAuthUid()
      logoutGen = authSessionGeneration.incrementAndGet()
      priorJob = pendingLogoutJob
      pendingLogoutJob = null
    }
    priorJob?.cancel()
    clearLocalSessionState()

    val shouldAsyncCleanup = (logoutCleanupOverride != null || useCloudBackend) && !previousUid.isNullOrBlank()
    if (shouldAsyncCleanup) {
      // Remove this device's FCM token while still authenticated, then sign out ONLY if no newer session started
      val job = coroutineScope.launch {
        try {
          val cleanupOverride = logoutCleanupOverride
          if (cleanupOverride != null) {
            cleanupOverride(previousUid)
          } else {
            pushNotifications.prepareForLogout(previousUid, detachListeners = false)
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          Log.w(TAG, "Logout token cleanup notice: ${e.message}")
        } finally {
          performGuardedSignOut(logoutGen = logoutGen, expectedUid = previousUid)
        }
      }
      synchronized(authSessionLock) {
        if (authSessionGeneration.get() == logoutGen) {
          pendingLogoutJob = job
        } else {
          job.cancel()
        }
      }
    } else if (signOutActionOverride != null || startupSessionBackendOverride != null || useCloudBackend) {
      performGuardedSignOut(logoutGen = logoutGen, expectedUid = previousUid)
    }
  }

  fun switchAccount(userId: String) {
    if (useCloudBackend) return
    if (_users.value.containsKey(userId)) {
      _currentUserId.value = userId
      syncActiveUserState()
    }
  }

  /**
   * Updates authenticated user's profile information.
   * Modifies only authorized fields: fullName, institution, course, semesterOrYear.
   * Enforces role, email, and admin immutability.
   * Free Spark Plan compliant: zero Cloud Storage required.
   */
  suspend fun updateUserProfile(
    fullName: String,
    institution: String,
    course: String,
    semesterOrYear: Int
  ): Result<UserAccount> {
    val cleanName = fullName.trim()
    if (cleanName.isBlank()) return Result.failure(IllegalArgumentException("Full name cannot be blank"))
    val cleanSemester = semesterOrYear.coerceIn(1, 8)
    val cleanInstitution = institution.trim().ifBlank { "College of Nursing" }
    val cleanCourse = course.trim().ifBlank { "B.Sc. Nursing (INC Curriculum)" }

    val currentUid = _currentUserId.value
      ?: return Result.failure(IllegalStateException("No authenticated user active."))
    val currentAccount = _currentUser.value
      ?: return Result.failure(IllegalStateException("No active user profile found."))

    if (currentAccount.id != currentUid) {
      return Result.failure(SecurityException("User ID mismatch: cannot edit another user's profile."))
    }

    val updatedAccount = currentAccount.copy(
      fullName = cleanName,
      institution = cleanInstitution,
      course = cleanCourse,
      semesterOrYear = cleanSemester
    )

    if (useCloudBackend) {
      val auth = cloudAuth
      val authUser = auth?.currentUser
      val fs = cloudFirestore
      if (fs == null || authUser == null || authUser.uid != currentUid) {
        return Result.failure(
          IllegalStateException("Your sign-in session has expired. Please sign in again to update your profile.")
        )
      }

      try {
        val updates = hashMapOf<String, Any>(
          "fullName" to cleanName,
          "institution" to cleanInstitution,
          "course" to cleanCourse,
          "semesterOrYear" to cleanSemester
        )
        withTimeout(15000L) {
          fs.collection("users").document(currentUid).update(updates).awaitResult()
        }
        Log.i(TAG, "Profile updated in Firestore for $currentUid: name=$cleanName, sem=$cleanSemester")
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val code = fse.code.name
        Log.e(TAG, "Cloud Firestore profile update failed for UID $currentUid [$code]: ${fse.message}", fse)
        return Result.failure(Exception("Cloud Firestore update failed [$code]: ${fse.message}", fse))
      } catch (e: Exception) {
        Log.e(TAG, "Failed to update profile in Cloud Firestore for $currentUid: ${e.message}", e)
        return Result.failure(e)
      }
    }

    _users.update { it + (currentUid to updatedAccount) }
    _currentUser.value = updatedAccount
    syncActiveUserState()

    return Result.success(updatedAccount)
  }

  // Admin User Management

  /**
   * Secure Role Management (Spark Plan & Zero-Trust Firestore Rules compatible):
   * - Verifies caller is an active ADMIN.
   * - Restricts roles strictly to STUDENT, TEACHER, ADMIN.
   * - Prevents self-demotion and prevents demoting the last active Administrator.
   * - Awaits Firestore write + Source.SERVER verification before committing local state.
   */
  suspend fun updateUserRoleSuspend(userId: String, newRole: UserRole): Result<UserAccount> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to manage roles."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can manage user roles."))
    }
    if (newRole !in setOf(UserRole.STUDENT, UserRole.TEACHER, UserRole.ADMIN)) {
      return Result.failure(IllegalArgumentException("Invalid role: ${newRole.label}. Allowed roles are Student, Teacher/Educator, or Administrator."))
    }

    val targetUser = _users.value[userId]
      ?: return Result.failure(IllegalArgumentException("User profile $userId not found."))

    if (targetUser.role == newRole) {
      return Result.success(targetUser)
    }

    // Protect against accidental removal of the last administrator or self-demotion
    if (targetUser.role == UserRole.ADMIN && newRole != UserRole.ADMIN) {
      if (actor.id == userId) {
        return Result.failure(
          IllegalStateException("Administrators cannot demote their own active session. Another verified administrator must perform this change.")
        )
      }
      val localActiveAdmins = _users.value.values.count { it.role == UserRole.ADMIN && it.isActive }
      if (localActiveAdmins <= 1) {
        return Result.failure(
          IllegalStateException("Cannot demote the last active Administrator. Promote another administrator first.")
        )
      }
    }

    val fs = cloudFirestore
    if (fs != null) {
      try {
        if (targetUser.role == UserRole.ADMIN && newRole != UserRole.ADMIN) {
          val adminSnap = fs.collection("users")
            .whereEqualTo("role", UserRole.ADMIN.name)
            .whereEqualTo("isActive", true)
            .get(Source.SERVER)
            .awaitResult()
          val serverActiveAdmins = adminSnap.documents.mapNotNull { parseUserAccount(it) }
            .filter { it.role == UserRole.ADMIN && it.isActive }
          if (serverActiveAdmins.size <= 1 && serverActiveAdmins.any { it.id == userId }) {
            return Result.failure(
              IllegalStateException("Server check blocked demotion: cannot remove the last active Administrator.")
            )
          }
        }

        withTimeout(15000L) {
          fs.collection("users").document(userId).update("role", newRole.name).awaitResult()
        }

        val verifiedDoc = fs.collection("users").document(userId).get(Source.SERVER).awaitResult()
        val verifiedUser = parseUserAccount(verifiedDoc)
          ?: return Result.failure(IllegalStateException("Failed to verify updated user document on server."))

        if (verifiedUser.role != newRole) {
          return Result.failure(IllegalStateException("Server verification mismatch: role remained ${verifiedUser.role.label}."))
        }

        _users.update { it + (userId to verifiedUser) }
        syncActiveUserState()
        Log.i(TAG, "Updated user $userId role to ${newRole.name} in Cloud Firestore")
        return Result.success(verifiedUser)
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val msg = "Cloud Firestore permission error updating role [${fse.code.name}]: ${fse.message}"
        Log.e(TAG, msg, fse)
        return Result.failure(Exception(msg, fse))
      } catch (e: Exception) {
        Log.e(TAG, "Failed to update role in Firestore: ${e.message}", e)
        return Result.failure(e)
      }
    }

    // Local / unit-test mode (FirebaseConfig.firestore == null)
    val updated = targetUser.copy(role = newRole)
    _users.update { it + (userId to updated) }
    syncActiveUserState()
    return Result.success(updated)
  }

  /**
   * Toggle user active/disabled status safely using [setUserAccountEnabledSuspend].
   */
  suspend fun toggleUserActiveStatusSuspend(userId: String): Result<UserAccount> {
    val targetUser = _users.value[userId]
      ?: return Result.failure(IllegalArgumentException("User profile $userId not found."))
    return setUserAccountEnabledSuspend(userId, !targetUser.isActive)
  }

  /**
   * Securely enables or disables a user account.
   *
   * - Enforces verified active ADMIN caller.
   * - Prevents self-disablement and protects privileged ADMIN accounts from disablement.
   * - When the optional `user-admin-worker` backend is configured (or overridden in tests),
   *   disables/enables the Firebase Authentication account and revokes refresh tokens in
   *   addition to updating Firestore `/users/{uid}.isActive`.
   * - Otherwise falls back to Firestore `/users/{uid}.isActive` + `Source.SERVER` verification,
   *   enforced immediately via the real-time status listener and `firestore.rules`.
   */
  suspend fun setUserAccountEnabledSuspend(userId: String, enabled: Boolean): Result<UserAccount> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can change account status."))
    }

    val cleanUserId = userId.trim()
    val targetUser = _users.value[cleanUserId]
      ?: return Result.failure(IllegalArgumentException("User profile $cleanUserId not found."))

    if (actor.id == cleanUserId) {
      return Result.failure(
        IllegalStateException(
          if (enabled) "Administrators cannot modify their own active account status."
          else "Administrators cannot deactivate their own active account."
        )
      )
    }
    if (targetUser.role == UserRole.ADMIN) {
      return Result.failure(
        IllegalStateException(
          "Protected account: Privileged Administrator accounts cannot be enabled or disabled directly."
        )
      )
    }

    val backend = userAdminBackendOverride ?: defaultUserAdminBackend
    val fs = cloudFirestore

    if (backend.isConfigured) {
      val idToken = resolveAdminIdTokenForBackend(forceRefresh = true)
        ?: return Result.failure(
          SecurityException("Unable to verify administrator session token. Please sign in again.")
        )
      val backendResult = backend.setUserAccountEnabled(idToken, cleanUserId, enabled)
      if (backendResult.isFailure) {
        val err = backendResult.exceptionOrNull()
        return Result.failure(err ?: IllegalStateException("Failed to update account status on backend."))
      }
      val outcome = backendResult.getOrThrow()
      if (outcome.enabled != enabled) {
        return Result.failure(
          IllegalStateException(
            "Backend status verification mismatch: expected ${if (enabled) "Active" else "Disabled"} but received ${if (outcome.enabled) "Active" else "Disabled"}."
          )
        )
      }

      if (fs != null) {
        val verifiedUser = runCatching {
          val verifiedDoc = withTimeout(10_000L) {
            fs.collection("users").document(cleanUserId).get(Source.SERVER).awaitResult()
          }
          parseUserAccount(verifiedDoc)
        }.getOrNull() ?: targetUser.copy(isActive = enabled)
        _users.update { it + (cleanUserId to verifiedUser) }
        syncActiveUserState()
        return Result.success(verifiedUser)
      }

      val updated = targetUser.copy(isActive = enabled)
      _users.update { it + (cleanUserId to updated) }
      syncActiveUserState()
      return Result.success(updated)
    }

    if (fs != null) {
      try {
        withTimeout(15000L) {
          fs.collection("users").document(cleanUserId).update("isActive", enabled).awaitResult()
        }
        val verifiedDoc = withTimeout(10_000L) {
          fs.collection("users").document(cleanUserId).get(Source.SERVER).awaitResult()
        }
        val verifiedUser = parseUserAccount(verifiedDoc) ?: targetUser.copy(isActive = enabled)
        if (verifiedUser.isActive != enabled) {
          return Result.failure(
            IllegalStateException("Server verification mismatch: account status remained ${if (verifiedUser.isActive) "Active" else "Disabled"}.")
          )
        }
        _users.update { it + (cleanUserId to verifiedUser) }
        syncActiveUserState()
        Log.i(TAG, "User $cleanUserId active status verified in Firestore: $enabled")
        return Result.success(verifiedUser)
      } catch (ce: kotlinx.coroutines.TimeoutCancellationException) {
        return Result.failure(IllegalStateException("Request timed out while updating account status. Please try again.", ce))
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val msg = "Cloud Firestore error updating status [${fse.code.name}]: ${fse.message}"
        Log.e(TAG, msg, fse)
        return Result.failure(Exception(msg, fse))
      } catch (e: Exception) {
        return Result.failure(e)
      }
    }

    val updated = targetUser.copy(isActive = enabled)
    _users.update { it + (cleanUserId to updated) }
    syncActiveUserState()
    return Result.success(updated)
  }

  /**
   * Permanently deletes a non-admin user account via the trusted `user-admin-worker` backend.
   * Refuses client-only partial deletion if the backend endpoint is not configured.
   * Never modifies or deletes published books, research papers, PYQs, syllabus, or shared resources.
   */
  suspend fun deleteUserAccountPermanentlySuspend(
    userId: String
  ): Result<com.example.data.admin.UserDeletionOutcome> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to delete user accounts."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can permanently delete accounts."))
    }

    val cleanUserId = userId.trim()
    if (cleanUserId.isBlank()) {
      return Result.failure(IllegalArgumentException("Invalid user ID."))
    }
    if (actor.id == cleanUserId) {
      return Result.failure(IllegalStateException("Administrators cannot permanently delete their own active account."))
    }

    val targetUser = _users.value[cleanUserId]
      ?: return Result.failure(IllegalArgumentException("User profile $cleanUserId not found."))
    if (targetUser.role == UserRole.ADMIN) {
      return Result.failure(
        IllegalStateException("Protected account: Privileged Administrator accounts cannot be permanently deleted.")
      )
    }

    val backend = userAdminBackendOverride ?: defaultUserAdminBackend
    if (!backend.isConfigured) {
      return Result.failure(
        IllegalStateException(
          "Permanent account deletion requires deploying the secure user-admin Worker backend so the Firebase Authentication account and private user records are removed together without partial deletion."
        )
      )
    }

    val idToken = resolveAdminIdTokenForBackend(forceRefresh = true)
      ?: return Result.failure(
        SecurityException("Unable to verify administrator session token. Please sign in again.")
      )

    val result = backend.deleteUserAccountPermanently(idToken, cleanUserId)
    if (result.isFailure) {
      return result
    }

    val outcome = result.getOrThrow()
    if (!outcome.authDeleted || !outcome.profileDeleted) {
      return Result.failure(
        IllegalStateException(
          "Account deletion was incomplete (Auth deleted: ${outcome.authDeleted}, Profile deleted: ${outcome.profileDeleted}). Please retry or inspect the backend logs."
        )
      )
    }

    _users.update { it - cleanUserId }
    syncActiveUserState()
    Log.i(TAG, "Permanently deleted user account $cleanUserId via secure backend.")
    return Result.success(outcome)
  }

  private suspend fun resolveAdminIdTokenForBackend(forceRefresh: Boolean): String? {
    val auth = cloudAuth
    if (auth != null) {
      val currentAuthUser = auth.currentUser ?: return null
      return runCatching {
        withTimeout(10_000L) {
          currentAuthUser.getIdToken(forceRefresh).awaitResult().token
        }
      }.getOrNull()?.takeIf { it.isNotBlank() }
    }
    // Non-cloud local/unit-test mode with an injected test backend override
    return if (userAdminBackendOverride != null && !useCloudBackend) {
      "local-test-admin-token"
    } else {
      null
    }
  }

  fun updateUserRole(userId: String, newRole: UserRole): Boolean {
    val actor = _currentUser.value
    if (actor == null || actor.role != UserRole.ADMIN || !actor.isActive) return false
    val user = _users.value[userId] ?: return false
    if (newRole !in setOf(UserRole.STUDENT, UserRole.TEACHER, UserRole.ADMIN)) return false
    if (user.role == UserRole.ADMIN && newRole != UserRole.ADMIN) {
      if (actor.id == userId) return false
      val activeAdmins = _users.value.values.count { it.role == UserRole.ADMIN && it.isActive }
      if (activeAdmins <= 1) return false
    }

    val updated = user.copy(role = newRole)
    _users.update { it + (userId to updated) }
    syncActiveUserState()

    cloudFirestore?.let { fs ->
      coroutineScope.launch {
        try {
          fs.collection("users").document(userId).update("role", newRole.name).awaitResult()
        } catch (e: Exception) {
          Log.w(TAG, "Failed to update role in Firestore: ${e.message}")
        }
      }
    }
    return true
  }

  /**
   * Phase 3: Toggle user active/inactive status and sync to Firestore /users/{userId}.
   */
  fun toggleUserActiveStatus(userId: String): Boolean {
    val actor = _currentUser.value
    if (actor == null || actor.role != UserRole.ADMIN || !actor.isActive) return false
    val user = _users.value[userId] ?: return false
    val newStatus = !user.isActive
    if (actor.id == userId || user.role == UserRole.ADMIN) {
      return false
    }

    val updated = user.copy(isActive = newStatus)
    _users.update { it + (userId to updated) }
    syncActiveUserState()

    cloudFirestore?.let { fs ->
      coroutineScope.launch {
        try {
          fs.collection("users").document(userId).update("isActive", updated.isActive).awaitResult()
          Log.i(TAG, "User $userId active status synced to Firestore: ${updated.isActive}")
        } catch (e: Exception) {
          Log.w(TAG, "Failed to update active status in Firestore: ${e.message}")
        }
      }
    }
    return true
  }

  // ----------------------------------------------------
  // BOOK REQUESTS & SUGGESTIONS (/user_feedback)
  // ----------------------------------------------------

  fun generateUserFeedbackId(): String {
    val suffix = UUID.randomUUID().toString().replace("-", "").take(6)
    return "fb_${System.currentTimeMillis()}_$suffix"
  }

  /**
   * Submits a Missing Book request or Suggestion to /user_feedback/{feedbackId}.
   * - Restricted to authenticated, active STUDENT and TEACHER accounts.
   * - Strictly derives submittedByUid from FirebaseAuth currentUser (in cloud mode) or active user.
   * - Guards against duplicate concurrent submissions from repeated button taps.
   */
  suspend fun submitUserFeedbackSuspend(
    type: FeedbackType,
    title: String,
    author: String? = null,
    subject: String? = null,
    semester: Int? = null,
    category: String? = null,
    description: String = ""
  ): Result<UserFeedback> {
    if (!isSubmittingUserFeedback.compareAndSet(false, true)) {
      return Result.failure(IllegalStateException("Submission already in progress. Please wait."))
    }

    try {
      val actor = _currentUser.value
        ?: return Result.failure(SecurityException("Sign in as a Student or Teacher to submit requests."))
      if (!actor.isActive) {
        return Result.failure(SecurityException("Inactive accounts cannot submit requests."))
      }
      if (actor.role != UserRole.STUDENT && actor.role != UserRole.TEACHER) {
        return Result.failure(SecurityException("Only Students and Teachers can submit book requests or suggestions."))
      }

      val cleanTitle = title.trim()
      if (cleanTitle.isEmpty()) {
        val label = if (type == FeedbackType.MISSING_BOOK) "Book title" else "Suggestion title"
        return Result.failure(IllegalArgumentException("$label is required."))
      }
      if (cleanTitle.length > 250) {
        return Result.failure(IllegalArgumentException("Title must be 250 characters or fewer."))
      }

      val cleanDesc = description.trim()
      if (cleanDesc.length > 2000) {
        return Result.failure(IllegalArgumentException("Details must be 2000 characters or fewer."))
      }

      val cleanAuthor: String?
      val cleanSubject: String?
      val cleanSemester: Int?
      val cleanCategory: String?

      if (type == FeedbackType.MISSING_BOOK) {
        val subj = subject?.trim().orEmpty()
        if (subj.isEmpty()) {
          return Result.failure(IllegalArgumentException("INC Nursing subject is required for a missing book request."))
        }
        if (subj.length > 150) {
          return Result.failure(IllegalArgumentException("Subject must be 150 characters or fewer."))
        }
        val authText = author?.trim()?.takeIf { it.isNotEmpty() }
        if (authText != null && authText.length > 200) {
          return Result.failure(IllegalArgumentException("Author must be 200 characters or fewer."))
        }
        if (semester != null && semester !in 1..8) {
          return Result.failure(IllegalArgumentException("Semester must be between 1 and 8."))
        }
        cleanSubject = subj
        cleanAuthor = authText
        cleanSemester = semester
        cleanCategory = null
      } else {
        val cat = category?.trim().orEmpty()
        val validCategories = SuggestionCategory.values().map { it.label }
        if (cat !in validCategories) {
          return Result.failure(IllegalArgumentException("Please select a valid suggestion category."))
        }
        if (cleanDesc.isEmpty()) {
          return Result.failure(IllegalArgumentException("Please enter a description for your suggestion."))
        }
        cleanCategory = cat
        cleanSubject = null
        cleanAuthor = null
        cleanSemester = null
      }

      val fs = cloudFirestore
      val authUid = if (fs != null) {
        val firebaseUser = cloudAuth?.currentUser
          ?: return Result.failure(SecurityException("Firebase Authentication session required to submit feedback."))
        if (firebaseUser.uid != actor.id) {
          return Result.failure(SecurityException("Authenticated session mismatch."))
        }
        firebaseUser.uid
      } else {
        actor.id
      }

      val docId = generateUserFeedbackId()
      val submitterName = actor.fullName.trim().ifBlank { actor.email.ifBlank { "Nursing Scholar" } }.take(150)
      val submitterEmail = actor.email.trim().takeIf { it.isNotEmpty() }?.take(200)
      val nowMillis = System.currentTimeMillis()
      val localRecord = UserFeedback(
        id = docId,
        type = type,
        title = cleanTitle,
        author = cleanAuthor,
        subject = cleanSubject,
        semester = cleanSemester,
        category = cleanCategory,
        description = cleanDesc,
        submittedByUid = authUid,
        submittedByName = submitterName,
        submittedByEmail = submitterEmail,
        submittedByRole = actor.role,
        status = FeedbackStatus.PENDING,
        adminRemarks = null,
        createdAtMillis = nowMillis,
        updatedAtMillis = nowMillis
      )

      if (fs != null) {
        return try {
          val payload = hashMapOf<String, Any?>(
            "id" to docId,
            "type" to type.name,
            "title" to cleanTitle,
            "author" to cleanAuthor,
            "subject" to cleanSubject,
            "semester" to cleanSemester,
            "category" to cleanCategory,
            "description" to cleanDesc,
            "submittedByUid" to authUid,
            "submittedByName" to submitterName,
            "submittedByEmail" to submitterEmail,
            "submittedByRole" to actor.role.name,
            "status" to FeedbackStatus.PENDING.name,
            "adminRemarks" to null,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
          )
          val docRef = fs.collection("user_feedback").document(docId)
          withTimeout(15000L) {
            docRef.set(payload).awaitResult()
          }
          val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
          val verified = parseUserFeedback(verifiedSnap) ?: localRecord
          _userFeedback.update { list ->
            listOf(verified) + list.filterNot { it.id == docId }
          }
          _userFeedbackError.value = null
          Result.success(verified)
        } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
          val msg = "Cloud Firestore error submitting request [${fse.code.name}]: ${fse.message}"
          Log.e(TAG, msg, fse)
          Result.failure(Exception(msg, fse))
        } catch (e: Exception) {
          Log.e(TAG, "Failed submitting user_feedback $docId: ${e.message}", e)
          Result.failure(e)
        }
      }

      _userFeedback.update { list ->
        listOf(localRecord) + list.filterNot { it.id == docId }
      }
      _userFeedbackError.value = null
      return Result.success(localRecord)
    } finally {
      isSubmittingUserFeedback.set(false)
    }
  }

  /**
   * Allows a verified active Administrator to update the status and optional response remarks
   * on a /user_feedback record. Never auto-publishes books.
   */
  suspend fun updateUserFeedbackStatusSuspend(
    feedbackId: String,
    newStatus: FeedbackStatus,
    adminRemarks: String?
  ): Result<UserFeedback> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Administrator sign-in required."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can update request status."))
    }

    val existing = _userFeedback.value.find { it.id == feedbackId }
      ?: return Result.failure(IllegalArgumentException("Feedback record $feedbackId not found."))

    val cleanRemarks = adminRemarks?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanRemarks != null && cleanRemarks.length > 1000) {
      return Result.failure(IllegalArgumentException("Admin remarks must be 1000 characters or fewer."))
    }

    val fs = cloudFirestore
    if (fs != null) {
      return try {
        val docRef = fs.collection("user_feedback").document(feedbackId)
        withTimeout(15000L) {
          docRef.update(
            mapOf(
              "status" to newStatus.name,
              "adminRemarks" to cleanRemarks,
              "updatedAt" to FieldValue.serverTimestamp()
            )
          ).awaitResult()
        }
        val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
        val verified = parseUserFeedback(verifiedSnap)
          ?: existing.copy(
            status = newStatus,
            adminRemarks = cleanRemarks,
            updatedAtMillis = System.currentTimeMillis()
          )
        _userFeedback.update { list ->
          list.map { if (it.id == feedbackId) verified else it }
        }
        Result.success(verified)
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val msg = "Cloud Firestore error updating feedback [${fse.code.name}]: ${fse.message}"
        Log.e(TAG, msg, fse)
        Result.failure(Exception(msg, fse))
      } catch (e: Exception) {
        Log.e(TAG, "Failed updating user_feedback $feedbackId: ${e.message}", e)
        Result.failure(e)
      }
    }

    val updated = existing.copy(
      status = newStatus,
      adminRemarks = cleanRemarks,
      updatedAtMillis = System.currentTimeMillis()
    )
    _userFeedback.update { list ->
      list.map { if (it.id == feedbackId) updated else it }
    }
    return Result.success(updated)
  }

  fun parseUserFeedback(doc: DocumentSnapshot): UserFeedback? {
    return try {
      val title = doc.getString("title")?.takeIf { it.isNotBlank() } ?: return null
      val uid = doc.getString("submittedByUid")?.takeIf { it.isNotBlank() } ?: return null
      val typeStr = doc.getString("type") ?: FeedbackType.MISSING_BOOK.name
      val type = try {
        FeedbackType.valueOf(typeStr)
      } catch (_: Exception) {
        FeedbackType.MISSING_BOOK
      }
      val statusStr = doc.getString("status") ?: FeedbackStatus.PENDING.name
      val status = when (statusStr.uppercase(java.util.Locale.US)) {
        "UNDER_REVIEW", "REVIEWED" -> FeedbackStatus.REVIEWED
        "APPROVED" -> FeedbackStatus.APPROVED
        "REJECTED" -> FeedbackStatus.REJECTED
        "RESOLVED" -> FeedbackStatus.RESOLVED
        else -> FeedbackStatus.PENDING
      }
      val roleStr = doc.getString("submittedByRole") ?: UserRole.STUDENT.name
      val role = try {
        UserRole.valueOf(roleStr)
      } catch (_: Exception) {
        if (roleStr.contains("teacher", ignoreCase = true) || roleStr.contains("educator", ignoreCase = true)) {
          UserRole.TEACHER
        } else {
          UserRole.STUDENT
        }
      }
      val createdAtMillis = doc.getTimestamp("createdAt")?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
      val updatedAtMillis = doc.getTimestamp("updatedAt")?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")

      UserFeedback(
        id = doc.id,
        type = type,
        title = title,
        author = doc.getString("author")?.takeIf { it.isNotBlank() },
        subject = doc.getString("subject")?.takeIf { it.isNotBlank() },
        semester = doc.getLong("semester")?.toInt(),
        category = doc.getString("category")?.takeIf { it.isNotBlank() },
        description = doc.getString("description") ?: "",
        submittedByUid = uid,
        submittedByName = doc.getString("submittedByName") ?: "Nursing Scholar",
        submittedByEmail = doc.getString("submittedByEmail")?.takeIf { it.isNotBlank() },
        submittedByRole = role,
        status = status,
        adminRemarks = doc.getString("adminRemarks")?.takeIf { it.isNotBlank() },
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse user_feedback ${doc.id}: ${e.message}")
      null
    }
  }

  // ----------------------------------------------------
  // ISOLATED USER ACTIONS (PER-STUDENT DATA PRIVACY)
  // Phase 2: Synchronize bookmarks, reading history, and quiz history
  // Sensitive fields (role, email, isActive, registeredAtMillis) are strictly protected.
  // ----------------------------------------------------

  fun toggleBookBookmark(bookId: String) {
    val uid = _currentUserId.value ?: return
    var updatedAccount: UserAccount? = null
    _users.update { map ->
      val user = map[uid] ?: return@update map
      val newBookmarks = if (user.bookmarkedBookIds.contains(bookId)) {
        user.bookmarkedBookIds - bookId
      } else {
        user.bookmarkedBookIds + bookId
      }
      val updated = user.copy(bookmarkedBookIds = newBookmarks)
      updatedAccount = updated
      map + (uid to updated)
    }
    syncActiveUserState()
    updatedAccount?.let { syncUserProfileToFirestore(it) }
  }

  fun togglePaperBookmark(paperId: String) {
    val uid = _currentUserId.value ?: return
    var updatedAccount: UserAccount? = null
    _users.update { map ->
      val user = map[uid] ?: return@update map
      val newPapers = if (user.savedPaperIds.contains(paperId)) {
        user.savedPaperIds - paperId
      } else {
        user.savedPaperIds + paperId
      }
      val updated = user.copy(savedPaperIds = newPapers)
      updatedAccount = updated
      map + (uid to updated)
    }
    syncActiveUserState()
    updatedAccount?.let { syncUserProfileToFirestore(it) }
  }

  fun toggleMaterialBookmark(materialId: String) {
    val uid = _currentUserId.value ?: return
    var updatedAccount: UserAccount? = null
    _users.update { map ->
      val user = map[uid] ?: return@update map
      val newMaterials = if (user.savedMaterialIds.contains(materialId)) {
        user.savedMaterialIds - materialId
      } else {
        user.savedMaterialIds + materialId
      }
      val updated = user.copy(savedMaterialIds = newMaterials)
      updatedAccount = updated
      map + (uid to updated)
    }
    syncActiveUserState()
    updatedAccount?.let { syncUserProfileToFirestore(it) }
  }

  fun updateReadingProgress(bookId: String, page: Int, total: Int, syncToCloud: Boolean = true) {
    // Always persist last-read page locally for offline / Airplane-Mode Continue Reading
    BookDownloadManager.saveLastReadPage(bookId, page, total)

    val uid = _currentUserId.value ?: return
    val book = _books.value.find { it.id == bookId } ?: return
    val percent = ((page.toFloat() / total.coerceAtLeast(1).toFloat()) * 100).toInt().coerceIn(1, 100)

    var updatedAccount: UserAccount? = null
    _users.update { map ->
      val user = map[uid] ?: return@update map
      val existingList = user.readingHistory.filterNot { it.bookId == bookId }
      val updatedItem = ReadingHistoryItem(
        bookId = book.id,
        bookTitle = book.title,
        author = book.author,
        categoryName = book.categoryName,
        lastPageRead = page,
        totalPages = total,
        progressPercent = percent
      )
      val updated = user.copy(readingHistory = listOf(updatedItem) + existingList)
      updatedAccount = updated
      map + (uid to updated)
    }
    syncActiveUserState()
    if (syncToCloud) {
      updatedAccount?.let { syncUserProfileToFirestore(it) }
    }
  }

  fun recordQuizResult(subject: String, total: Int, correct: Int) {
    val uid = _currentUserId.value ?: return
    val percent = ((correct.toFloat() / total.coerceAtLeast(1).toFloat()) * 100).toInt()
    val dateStr = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date())

    val newHistory = QuizHistoryItem(
      id = "qh_${System.currentTimeMillis()}",
      subject = subject,
      totalQuestions = total,
      correctAnswers = correct,
      scorePercent = percent,
      dateFormatted = dateStr
    )

    var updatedAccount: UserAccount? = null
    _users.update { map ->
      val user = map[uid] ?: return@update map
      val totalSolved = user.solvedMcqCount + total
      val updated = user.copy(
        solvedMcqCount = totalSolved,
        quizHistory = listOf(newHistory) + user.quizHistory
      )
      updatedAccount = updated
      map + (uid to updated)
    }
    syncActiveUserState()
    updatedAccount?.let { syncUserProfileToFirestore(it) }
  }

  private fun buildProfileSyncPayload(user: UserAccount): Map<String, Any> {
    return mapOf<String, Any>(
      "bookmarkedBookIds" to user.bookmarkedBookIds.toList(),
      "savedPaperIds" to user.savedPaperIds.toList(),
      "savedMaterialIds" to user.savedMaterialIds.toList(),
      "readingHistory" to user.readingHistory.map { mapReadingHistoryItem(it) },
      "quizHistory" to user.quizHistory.map { mapQuizHistoryItem(it) },
      "solvedMcqCount" to user.solvedMcqCount,
      "studyStreakDays" to user.studyStreakDays,
      "hoursLogged" to user.hoursLogged
    )
  }

  /**
   * Phase 2: Synchronize non-sensitive profile state to Firestore.
   * Skips writing if the serialized payload is identical to the last synced snapshot.
   * Protects sensitive fields: role, email, isActive, registeredAtMillis are NOT modified.
   */
  internal fun syncUserProfileToFirestore(user: UserAccount) {
    val overrideWriter = userProfileWriteBackendForTesting
    val fs = if (overrideWriter == null) cloudFirestore ?: return else null
    val updates = buildProfileSyncPayload(user)
    val shouldWrite = synchronized(userProfileSyncLock) {
      val previous = lastSyncedUserProfilePayloads[user.id]
      if (previous == updates) {
        false
      } else {
        lastSyncedUserProfilePayloads[user.id] = updates
        true
      }
    }
    if (!shouldWrite) return
    if (overrideWriter != null) {
      try {
        overrideWriter(user.id, updates)
      } catch (e: Exception) {
        lastSyncedUserProfilePayloads.remove(user.id, updates)
        Log.w(TAG, "Profile Firestore sync test backend notice: ${e.message}")
      }
      return
    }
    coroutineScope.launch {
      try {
        fs!!.collection("users").document(user.id).update(updates)
          .addOnFailureListener {
            lastSyncedUserProfilePayloads.remove(user.id, updates)
            Log.w(TAG, "Profile Firestore sync failed: ${it.message}")
          }
      } catch (e: Exception) {
        lastSyncedUserProfilePayloads.remove(user.id, updates)
        Log.w(TAG, "Profile Firestore sync notice: ${e.message}")
      }
    }
  }

  fun isCurrentUserActiveAdmin(): Boolean {
    val user = _currentUser.value ?: return false
    return user.role == UserRole.ADMIN && user.isActive
  }

  internal suspend fun awaitPendingAutoNotifications() {
    while (true) {
      val activeJob = synchronized(autoNotificationQueueLock) { autoNotificationDrainJob }
      if (activeJob == null) {
        val hasMore = synchronized(autoNotificationQueueLock) { autoNotificationQueue.isNotEmpty() }
        if (!hasMore) break
        startAutoNotificationDrainIfNeeded()
      } else {
        activeJob.join()
      }
    }
  }

  private fun startAutoNotificationDrainIfNeeded() {
    synchronized(autoNotificationQueueLock) {
      if (autoNotificationDrainJob?.isActive == true || autoNotificationQueue.isEmpty()) return
      autoNotificationDrainJob = notificationScope.launch {
        drainAutoNotificationQueue()
      }
    }
  }

  private suspend fun drainAutoNotificationQueue() {
    while (true) {
      val nextItem = synchronized(autoNotificationQueueLock) {
        if (autoNotificationQueue.isEmpty()) {
          autoNotificationDrainJob = null
          null
        } else {
          autoNotificationQueue.removeFirst()
        }
      } ?: return

      try {
        // Isolate per-item execution in a supervisorScope child so a single item's failure or
        // isolated cancellation never terminates the FIFO drainer or drops queued campaigns.
        kotlinx.coroutines.supervisorScope {
          var itemCancelledMessage: String? = null
          val itemJob = launch {
            try {
              pushNotifications.dispatchAutoNotificationWithOutcome(
                campaignId = nextItem.campaignId,
                category = nextItem.category,
                contentId = nextItem.contentId,
                contentTitle = nextItem.contentTitle,
                emitBlock = nextItem.emitBlock
              )
            } catch (ce: CancellationException) {
              itemCancelledMessage = ce.message ?: "Automatic notification dispatch was cancelled."
              throw ce
            }
          }
          itemJob.join()
          if (itemJob.isCancelled && coroutineContext[Job]?.isActive == true) {
            Log.w(
              TAG,
              "Isolated cancellation during automatic ${nextItem.category.label} notification for \"${nextItem.contentTitle}\"; continuing FIFO queue."
            )
            pushNotifications.recordAutoNotificationFailure(
              campaignId = nextItem.campaignId,
              category = nextItem.category,
              contentId = nextItem.contentId,
              contentTitle = nextItem.contentTitle,
              errorMessage = itemCancelledMessage ?: "Automatic notification dispatch was cancelled.",
              hasPendingPayloadRetry = true
            )
          }
        }
      } catch (ce: CancellationException) {
        synchronized(autoNotificationQueueLock) {
          queuedOrActiveAutoCampaignIds.remove(nextItem.campaignId)
          autoNotificationDrainJob = null
        }
        throw ce
      } catch (t: Throwable) {
        Log.e(
          TAG,
          "Unexpected exception during automatic ${nextItem.category.label} notification for \"${nextItem.contentTitle}\": ${t.message}",
          t
        )
        pushNotifications.recordAutoNotificationFailure(
          campaignId = nextItem.campaignId,
          category = nextItem.category,
          contentId = nextItem.contentId,
          contentTitle = nextItem.contentTitle,
          errorMessage = t.message ?: "Unexpected automatic notification failure.",
          hasPendingPayloadRetry = true
        )
      } finally {
        synchronized(autoNotificationQueueLock) {
          queuedOrActiveAutoCampaignIds.remove(nextItem.campaignId)
        }
      }
    }
  }

  private fun enqueueAutoNotification(
    campaignId: String,
    category: com.example.data.notifications.NotificationCategory,
    contentId: String?,
    contentTitle: String,
    emitBlock: suspend () -> Result<com.example.data.notifications.NotificationCampaign?>
  ) {
    val cleanId = campaignId.trim()
    val shouldStartDrain = synchronized(autoNotificationQueueLock) {
      if (cleanId.isNotEmpty() && !queuedOrActiveAutoCampaignIds.add(cleanId)) {
        Log.i(TAG, "Deduplicated automatic notification enqueue for $cleanId (already queued or in flight).")
        return
      }
      autoNotificationQueue.addLast(
        QueuedAutoNotification(
          campaignId = cleanId.ifEmpty { campaignId },
          category = category,
          contentId = contentId,
          contentTitle = contentTitle,
          emitBlock = emitBlock
        )
      )
      autoNotificationDrainJob?.isActive != true
    }
    if (shouldStartDrain) {
      startAutoNotificationDrainIfNeeded()
    }
  }

  // Admin Catalog Actions (Verified active Administrator only)
  suspend fun addBookSuspend(book: Book): Result<Book> {
    if (!isCurrentUserActiveAdmin()) {
      Log.w(TAG, "Blocked unauthorized addBookSuspend attempt by non-admin user")
      return Result.failure(SecurityException("Only verified active administrators can add books to the catalog."))
    }

    val existingCollision = _books.value.find { it.id == book.id }
    val safeId = if (existingCollision != null || book.id.isBlank()) {
      "b_gdrive_${System.currentTimeMillis()}_${(100..999).random()}"
    } else {
      book.id
    }

    val now = System.currentTimeMillis()
    val preparedBook = book.copy(
      id = safeId,
      createdAtMillis = book.createdAtMillis ?: now,
      updatedAtMillis = now,
      createdBy = book.createdBy?.takeIf { it.isNotBlank() } ?: _currentUser.value?.id,
      isActive = true
    )

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          withTimeout(15000L) {
            fs.collection("books").document(preparedBook.id).set(buildBookMap(preparedBook)).awaitResult()
          }
          _books.update { listOf(preparedBook) + it.filterNot { existing -> existing.id == preparedBook.id } }
          syncCategoryBookCounts()

          // Trigger automatic idempotent publication notification asynchronously AFTER Firestore write completes
          enqueueAutoNotification(
            campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
            category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
            contentId = preparedBook.id,
            contentTitle = preparedBook.title
          ) {
            pushNotifications.emitBookPublishedCampaignSuspend(
              book = preparedBook,
              wasAlreadyPublished = false
            )
          }

          Result.success(preparedBook)
        } catch (tce: TimeoutCancellationException) {
          Log.e(TAG, "Timed out writing book ${preparedBook.id} to Firestore: ${tce.message}", tce)
          Result.failure(Exception("Cloud Firestore request timed out while saving book.", tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          val isPermissionDenied = (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
          Log.e(
            TAG,
            if (isPermissionDenied) {
              "Firestore PERMISSION_DENIED creating book ${preparedBook.id}."
            } else {
              "Failed to write book ${preparedBook.id} to Firestore: ${e.message}"
            },
            e
          )
          Result.failure(e)
        }
      }.await()
    }

    _books.update { listOf(preparedBook) + it.filterNot { existing -> existing.id == preparedBook.id } }
    syncCategoryBookCounts()

    // Decoupled onto long-lived notificationScope AFTER publication succeeds
    enqueueAutoNotification(
      campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
      category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
      contentId = preparedBook.id,
      contentTitle = preparedBook.title
    ) {
      pushNotifications.emitBookPublishedCampaignSuspend(
        book = preparedBook,
        wasAlreadyPublished = false
      )
    }

    return Result.success(preparedBook)
  }

  fun addBook(book: Book): Result<Book> {
    if (!isCurrentUserActiveAdmin()) {
      Log.w(TAG, "Blocked unauthorized addBook attempt by non-admin user")
      return Result.failure(SecurityException("Only verified active administrators can add books to the catalog."))
    }

    // Prevent ID collisions when adding a new book
    val existingCollision = _books.value.find { it.id == book.id }
    val safeId = if (existingCollision != null || book.id.isBlank()) {
      "b_gdrive_${System.currentTimeMillis()}_${(100..999).random()}"
    } else {
      book.id
    }

    val now = System.currentTimeMillis()
    val preparedBook = book.copy(
      id = safeId,
      createdAtMillis = book.createdAtMillis ?: now,
      updatedAtMillis = now,
      createdBy = book.createdBy?.takeIf { it.isNotBlank() } ?: _currentUser.value?.id,
      isActive = true
    )

    val previousBooks = _books.value

    _books.update { listOf(preparedBook) + it.filterNot { existing -> existing.id == preparedBook.id } }
    syncCategoryBookCounts()

    val fs = cloudFirestore
    if (fs != null) {
      coroutineScope.launch {
        try {
          withTimeout(15000L) {
            fs.collection("books").document(preparedBook.id).set(buildBookMap(preparedBook)).awaitResult()
          }
          // Trigger automatic idempotent publication notification only AFTER successful catalog publication
          enqueueAutoNotification(
            campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
            category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
            contentId = preparedBook.id,
            contentTitle = preparedBook.title
          ) {
            pushNotifications.emitBookPublishedCampaignSuspend(
              book = preparedBook,
              wasAlreadyPublished = false
            )
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          val isPermissionDenied = (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
          Log.e(
            TAG,
            if (isPermissionDenied) {
              "Firestore PERMISSION_DENIED creating book ${preparedBook.id}; rolling back local catalog state."
            } else {
              "Failed to write book ${preparedBook.id} to Firestore: ${e.message}"
            },
            e
          )
          if (isPermissionDenied) {
            _books.value = previousBooks
            syncCategoryBookCounts()
          }
        }
      }
    } else {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
        category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
        contentId = preparedBook.id,
        contentTitle = preparedBook.title
      ) {
        pushNotifications.emitBookPublishedCampaignSuspend(
          book = preparedBook,
          wasAlreadyPublished = false
        )
      }
    }
    return Result.success(preparedBook)
  }

  suspend fun updateBookSuspend(updatedBook: Book): Result<Book> {
    if (!isCurrentUserActiveAdmin()) {
      Log.w(TAG, "Blocked unauthorized updateBookSuspend attempt by non-admin user")
      return Result.failure(SecurityException("Only verified active administrators can edit books."))
    }

    val existing = _books.value.find { it.id == updatedBook.id }
    val now = System.currentTimeMillis()
    val preparedBook = updatedBook.copy(
      createdAtMillis = updatedBook.createdAtMillis ?: existing?.createdAtMillis ?: now,
      updatedAtMillis = now,
      createdBy = updatedBook.createdBy ?: existing?.createdBy ?: _currentUser.value?.id
    )

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val docRef = fs.collection("books").document(preparedBook.id)
          val wasAlreadyPublished = if (existing != null) {
            existing.isActive
          } else {
            val remoteSnap = withTimeout(10_000L) { docRef.get(Source.SERVER).awaitResult() }
            remoteSnap.exists() && remoteSnap.getBoolean("isActive") == true
          }
          withTimeout(15000L) {
            docRef.set(buildBookMap(preparedBook)).awaitResult()
          }
          _books.update { list ->
            if (list.any { it.id == preparedBook.id }) {
              list.map { if (it.id == preparedBook.id) preparedBook else it }
            } else {
              listOf(preparedBook) + list
            }
          }
          syncCategoryBookCounts()

          // Ordinary edits to an already-published book must not re-trigger notifications.
          // Only dispatch when activating/publishing a book that was not previously active.
          if (preparedBook.isActive && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
              category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
              contentId = preparedBook.id,
              contentTitle = preparedBook.title
            ) {
              pushNotifications.emitBookPublishedCampaignSuspend(
                book = preparedBook,
                wasAlreadyPublished = false
              )
            }
          }
          Result.success(preparedBook)
        } catch (tce: TimeoutCancellationException) {
          Log.e(TAG, "Timed out updating book ${preparedBook.id} in Firestore: ${tce.message}", tce)
          Result.failure(Exception("Cloud Firestore request timed out while updating book.", tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          val isPermissionDenied = (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
          Log.e(
            TAG,
            if (isPermissionDenied) {
              "Firestore PERMISSION_DENIED updating book ${preparedBook.id}."
            } else {
              "Failed to update book ${preparedBook.id} in Firestore: ${e.message}"
            },
            e
          )
          Result.failure(e)
        }
      }.await()
    }

    val wasAlreadyPublished = existing?.isActive == true
    _books.update { list ->
      if (list.any { it.id == preparedBook.id }) {
        list.map { if (it.id == preparedBook.id) preparedBook else it }
      } else {
        listOf(preparedBook) + list
      }
    }
    syncCategoryBookCounts()

    if (preparedBook.isActive && !wasAlreadyPublished) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
        category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
        contentId = preparedBook.id,
        contentTitle = preparedBook.title
      ) {
        pushNotifications.emitBookPublishedCampaignSuspend(
          book = preparedBook,
          wasAlreadyPublished = false
        )
      }
    }

    return Result.success(preparedBook)
  }

  fun updateBook(updatedBook: Book): Result<Book> {
    if (!isCurrentUserActiveAdmin()) {
      Log.w(TAG, "Blocked unauthorized updateBook attempt by non-admin user")
      return Result.failure(SecurityException("Only verified active administrators can edit books."))
    }

    val existing = _books.value.find { it.id == updatedBook.id }
    val now = System.currentTimeMillis()
    val preparedBook = updatedBook.copy(
      createdAtMillis = updatedBook.createdAtMillis ?: existing?.createdAtMillis ?: now,
      updatedAtMillis = now,
      createdBy = updatedBook.createdBy ?: existing?.createdBy ?: _currentUser.value?.id
    )

    _books.update { list ->
      list.map { if (it.id == preparedBook.id) preparedBook else it }
    }
    syncCategoryBookCounts()

    val fs = cloudFirestore
    if (fs != null) {
      coroutineScope.launch {
        try {
          val docRef = fs.collection("books").document(preparedBook.id)
          val wasAlreadyPublished = if (existing != null) {
            existing.isActive
          } else {
            val remoteSnap = withTimeout(10_000L) { docRef.get(Source.SERVER).awaitResult() }
            remoteSnap.exists() && remoteSnap.getBoolean("isActive") == true
          }
          withTimeout(15000L) {
            docRef.set(buildBookMap(preparedBook)).awaitResult()
          }
          if (preparedBook.isActive && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
              category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
              contentId = preparedBook.id,
              contentTitle = preparedBook.title
            ) {
              pushNotifications.emitBookPublishedCampaignSuspend(
                book = preparedBook,
                wasAlreadyPublished = false
              )
            }
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          val isPermissionDenied = (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
          Log.e(
            TAG,
            if (isPermissionDenied) {
              "Firestore PERMISSION_DENIED updating book ${preparedBook.id}; rolling back local edit."
            } else {
              "Failed to update book ${preparedBook.id} in Firestore: ${e.message}"
            },
            e
          )
          if (isPermissionDenied && existing != null) {
            _books.update { list ->
              list.map { if (it.id == existing.id) existing else it }
            }
            syncCategoryBookCounts()
          }
        }
      }
    } else if (preparedBook.isActive && existing?.isActive != true) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(preparedBook.id),
        category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
        contentId = preparedBook.id,
        contentTitle = preparedBook.title
      ) {
        pushNotifications.emitBookPublishedCampaignSuspend(
          book = preparedBook,
          wasAlreadyPublished = false
        )
      }
    }
    return Result.success(preparedBook)
  }

  /**
   * Permanently deletes a book from `/books/{bookId}` and waits for Cloud Firestore server
   * confirmation before updating UI state or returning success.
   */
  suspend fun deleteBookSuspend(bookId: String): Result<Unit> {
    return deleteFirestoreResourceSuspend(
      collection = "books",
      docId = bookId,
      resourceLabel = "book",
      onConfirmedLocalState = {
        _books.update { list -> list.filterNot { it.id == bookId.trim() } }
        syncCategoryBookCounts()
      },
      onBackgroundServerRefresh = { refreshBooksSuspend() }
    )
  }

  /**
   * Synchronous local-only delete kept for non-cloud unit tests.
   * In live Cloud Firestore mode, callers must use [deleteBookSuspend] so deletion success is
   * never reported before Firestore confirms removal.
   */
  fun deleteBook(bookId: String): Result<Unit> {
    if (!isCurrentUserActiveAdmin()) {
      Log.w(TAG, "Blocked unauthorized deleteBook attempt by non-admin user")
      return Result.failure(SecurityException("Only verified active administrators can delete books."))
    }
    if (bookId.isBlank()) {
      return Result.failure(IllegalArgumentException("Book ID is required."))
    }
    if (useCloudBackend) {
      Log.w(TAG, "Rejected fire-and-forget deleteBook($bookId) in cloud mode; use deleteBookSuspend.")
      return Result.failure(
        ResourceDeletionException(
          "Please retry using confirmed deletion so Firestore removal can be verified.",
          isRetryable = true
        )
      )
    }

    _books.update { it.filterNot { b -> b.id == bookId } }
    syncCategoryBookCounts()
    cleanupLocalBookmarkForDeletedResource(bookId)
    return Result.success(Unit)
  }

  /**
   * Internal helper to commit approved book and pending status update into in-memory state.
   * Deduplicates by Book.id so retries never produce duplicate catalog entries.
   */
  private fun commitApprovalToMemory(pending: PendingResource, newBook: Book, notes: String) {
    _books.update { current -> listOf(newBook) + current.filterNot { it.id == newBook.id } }
    syncCategoryBookCounts()
    _pendingResources.update { list ->
      list.map {
        if (it.id == pending.id) {
          it.copy(
            title = newBook.title,
            author = newBook.author,
            suggestedCategory = newBook.categoryName,
            assignedSemesters = newBook.semesters,
            status = ResourceApprovalStatus.APPROVED,
            reviewNotes = notes
          )
        } else {
          it
        }
      }
    }
    _notifications.update { current ->
      listOf(
        LibraryNotification(
          id = "n_${System.currentTimeMillis()}",
          title = "Resource Approved & Published",
          message = "\"${newBook.title}\" is now live in ${newBook.categoryName}.",
          time = "Just now",
          type = "NEW_BOOK"
        )
      ) + current
    }
  }

  private fun buildApprovedBookFromPending(
    pending: PendingResource,
    matchedCat: NursingCategory,
    targetSemesters: List<Int>,
    editedTitle: String? = null,
    editedAuthor: String? = null
  ): Book {
    val finalTitle = editedTitle?.trim()?.takeIf { it.isNotBlank() } ?: pending.title.trim()
    val finalAuthor = editedAuthor?.trim()?.takeIf { it.isNotBlank() }
      ?: pending.author.trim().ifBlank { "Educator Contributor" }

    val newBookId = "book_${pending.id}"

    return Book(
      id = newBookId,
      title = finalTitle,
      author = finalAuthor,
      edition = "Latest Digital Edition",
      categoryId = matchedCat.id,
      categoryName = matchedCat.name,
      publisher = if (pending.submittedByRole == UserRole.TEACHER) "Faculty Education Series" else "Nursing Library Hub",
      year = "2025",
      pages = 420,
      isbn = "INC-${(1000..9999).random()}",
      description = if (pending.extractedCaption.isNotBlank()) {
        pending.extractedCaption
      } else {
        "Verified nursing resource approved from ${pending.detectedFrom}."
      },
      bookType = BookType.TEXTBOOK,
      origin = BookOrigin.INDIAN,
      semesters = targetSemesters,
      isRecommended = true,
      isPdfReady = true,
      isFeatured = false,
      isRecentlyAdded = true,
      readCount = 0,
      badgeText = if (pending.submittedByRole == UserRole.TEACHER) "Faculty Peer-Reviewed" else "Verified Resource",
      primaryColorHex = matchedCat.colorHex,
      secondaryColorHex = 0xFF0A2540L,
      pdfUrl = null,
      sourceLabel = pending.detectedFrom,
      fileSize = pending.fileSize.takeIf { it.isNotBlank() },
      sourceType = BookSourceType.CATALOG,
      sourceUrl = null,
      fileFormat = "PDF",
      createdAtMillis = System.currentTimeMillis(),
      updatedAtMillis = System.currentTimeMillis(),
      createdBy = _currentUser.value?.id,
      isActive = true
    )
  }

  suspend fun approvePendingResourceSuspend(
    resourceId: String,
    categoryId: String? = null,
    semesters: List<Int>? = null,
    notes: String = "Approved & published to library catalog",
    editedTitle: String? = null,
    editedAuthor: String? = null
  ): Result<Book> {
    val pending = _pendingResources.value.find { it.id == resourceId }
      ?: return Result.failure(IllegalArgumentException("Pending resource $resourceId not found"))

    // Fast in-memory check to prevent redundant operations
    if (pending.status == ResourceApprovalStatus.APPROVED) {
      return Result.failure(IllegalStateException("Resource $resourceId has already been approved"))
    }
    if (pending.status == ResourceApprovalStatus.REJECTED) {
      return Result.failure(IllegalStateException("Resource $resourceId has already been rejected"))
    }

    if (editedTitle != null && editedTitle.trim().isBlank()) {
      return Result.failure(IllegalArgumentException("Book title cannot be blank."))
    }

    val matchedCat = SubjectCategoryCatalog.resolveCategory(
      categories = _categories.value,
      requestedCategoryId = categoryId,
      suggestedName = pending.suggestedCategory
    ) ?: _categories.value.firstOrNull() ?: MockDataProvider.categories.first()

    val targetSemesters = (semesters?.takeIf { it.isNotEmpty() } ?: pending.assignedSemesters)
      .filter { it in 1..8 }
      .distinct()
      .sorted()
    if (targetSemesters.isEmpty()) {
      return Result.failure(IllegalArgumentException("Please assign at least one valid semester (1–8) before approving."))
    }

    val newBook = buildApprovedBookFromPending(
      pending = pending,
      matchedCat = matchedCat,
      targetSemesters = targetSemesters,
      editedTitle = editedTitle,
      editedAuthor = editedAuthor
    )

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val pendingRef = fs.collection("pending_resources").document(resourceId)
          val bookRef = fs.collection("books").document(newBook.id)

          withTimeout(15000L) {
            fs.runTransaction { transaction ->
              val pendingSnapshot = transaction.get(pendingRef)
              if (!pendingSnapshot.exists()) {
                throw IllegalStateException("Pending resource $resourceId does not exist in Cloud Firestore.")
              }
              val currentStatus = pendingSnapshot.getString("status")
              if (currentStatus == ResourceApprovalStatus.APPROVED.name) {
                throw IllegalStateException("Resource $resourceId has already been approved")
              }
              if (currentStatus == ResourceApprovalStatus.REJECTED.name) {
                throw IllegalStateException("Resource $resourceId has already been rejected")
              }

              // Create or update deterministic /books/{bookId} atomically (prevents duplicates on retry)
              transaction.set(bookRef, buildBookMap(newBook))
              transaction.update(
                pendingRef,
                mapOf(
                  "status" to ResourceApprovalStatus.APPROVED.name,
                  "title" to newBook.title,
                  "author" to newBook.author,
                  "suggestedCategory" to matchedCat.name,
                  "assignedSemesters" to targetSemesters,
                  "reviewNotes" to notes,
                  "approvedAtMillis" to System.currentTimeMillis(),
                  "approvedByUid" to (_currentUserId.value ?: "")
                )
              )
            }.awaitResult()
          }

          commitApprovalToMemory(pending, newBook, notes)
          enqueueAutoNotification(
            campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(newBook.id),
            category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
            contentId = newBook.id,
            contentTitle = newBook.title
          ) {
            pushNotifications.emitBookPublishedCampaignSuspend(newBook, wasAlreadyPublished = false)
          }
          Result.success(newBook)
        } catch (tce: TimeoutCancellationException) {
          Log.e(TAG, "Timed out atomic approval transaction for $resourceId: ${tce.message}", tce)
          Result.failure(Exception("Cloud Firestore approval timed out. Please retry.", tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          Log.e(TAG, "Atomic approval transaction failed for $resourceId: ${e.message}", e)
          Result.failure(e)
        }
      }.await()
    }

    commitApprovalToMemory(pending, newBook, notes)
    // Approved resources trigger push notifications ONLY after admin approval & successful catalog publication
    enqueueAutoNotification(
      campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(newBook.id),
      category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
      contentId = newBook.id,
      contentTitle = newBook.title
    ) {
      pushNotifications.emitBookPublishedCampaignSuspend(newBook, wasAlreadyPublished = false)
    }
    return Result.success(newBook)
  }

  fun approvePendingResource(
    resourceId: String,
    categoryId: String? = null,
    semesters: List<Int>? = null,
    notes: String = "Approved & published to library catalog",
    editedTitle: String? = null,
    editedAuthor: String? = null
  ): Result<Book> {
    val pending = _pendingResources.value.find { it.id == resourceId }
      ?: return Result.failure(IllegalArgumentException("Pending resource $resourceId not found"))

    if (pending.status == ResourceApprovalStatus.APPROVED) {
      return Result.failure(IllegalStateException("Resource $resourceId has already been approved"))
    }
    if (pending.status == ResourceApprovalStatus.REJECTED) {
      return Result.failure(IllegalStateException("Resource $resourceId has already been rejected"))
    }
    if (editedTitle != null && editedTitle.trim().isBlank()) {
      return Result.failure(IllegalArgumentException("Book title cannot be blank."))
    }

    val matchedCat = SubjectCategoryCatalog.resolveCategory(
      categories = _categories.value,
      requestedCategoryId = categoryId,
      suggestedName = pending.suggestedCategory
    ) ?: _categories.value.firstOrNull() ?: MockDataProvider.categories.first()

    val targetSemesters = (semesters?.takeIf { it.isNotEmpty() } ?: pending.assignedSemesters)
      .filter { it in 1..8 }
      .distinct()
      .sorted()
      .ifEmpty { listOf(1) }

    val newBook = buildApprovedBookFromPending(
      pending = pending,
      matchedCat = matchedCat,
      targetSemesters = targetSemesters,
      editedTitle = editedTitle,
      editedAuthor = editedAuthor
    )

    val fs = cloudFirestore
    if (fs != null) {
      coroutineScope.launch {
        approvePendingResourceSuspend(resourceId, categoryId, semesters, notes, editedTitle, editedAuthor)
      }
      return Result.success(newBook)
    }

    commitApprovalToMemory(pending, newBook, notes)
    enqueueAutoNotification(
      campaignId = com.example.data.notifications.NotificationEventIds.forBookPublication(newBook.id),
      category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
      contentId = newBook.id,
      contentTitle = newBook.title
    ) {
      pushNotifications.emitBookPublishedCampaignSuspend(newBook, wasAlreadyPublished = false)
    }
    return Result.success(newBook)
  }

  suspend fun rejectPendingResourceSuspend(resourceId: String, reason: String): Result<Unit> {
    val pending = _pendingResources.value.find { it.id == resourceId }
      ?: return Result.failure(IllegalArgumentException("Pending resource $resourceId not found"))

    if (pending.status == ResourceApprovalStatus.APPROVED) {
      return Result.failure(IllegalStateException("Resource $resourceId has already been approved"))
    }

    val fs = cloudFirestore
    if (fs != null) {
      try {
        val pendingRef = fs.collection("pending_resources").document(resourceId)
        fs.runTransaction { transaction ->
          val snapshot = transaction.get(pendingRef)
          if (!snapshot.exists()) {
            throw IllegalStateException("Pending resource $resourceId does not exist in Cloud Firestore.")
          }
          val currentStatus = snapshot.getString("status")
          if (currentStatus == ResourceApprovalStatus.APPROVED.name) {
            throw IllegalStateException("Resource $resourceId has already been approved")
          }
          transaction.update(
            pendingRef,
            mapOf(
              "status" to ResourceApprovalStatus.REJECTED.name,
              "reviewNotes" to reason,
              "rejectedAtMillis" to System.currentTimeMillis(),
              "rejectedByUid" to (_currentUserId.value ?: "")
            )
          )
        }.awaitResult()
      } catch (e: Exception) {
        Log.e(TAG, "Failed to reject pending resource in Firestore: ${e.message}", e)
        return Result.failure(e)
      }
    }

    _pendingResources.update { list ->
      list.map { if (it.id == resourceId) it.copy(status = ResourceApprovalStatus.REJECTED, reviewNotes = reason) else it }
    }

    return Result.success(Unit)
  }

  fun rejectPendingResource(resourceId: String, reason: String): Result<Unit> {
    val pending = _pendingResources.value.find { it.id == resourceId }
      ?: return Result.failure(IllegalArgumentException("Pending resource $resourceId not found"))

    _pendingResources.update { list ->
      list.map { if (it.id == resourceId) it.copy(status = ResourceApprovalStatus.REJECTED, reviewNotes = reason) else it }
    }

    cloudFirestore?.let { fs ->
      coroutineScope.launch {
        try {
          val pendingRef = fs.collection("pending_resources").document(resourceId)
          fs.runTransaction { transaction ->
            val snapshot = transaction.get(pendingRef)
            if (snapshot.exists()) {
              transaction.update(
                pendingRef,
                mapOf(
                  "status" to ResourceApprovalStatus.REJECTED.name,
                  "reviewNotes" to reason,
                  "rejectedAtMillis" to System.currentTimeMillis()
                )
              )
            } else {
              transaction.set(
                pendingRef,
                buildPendingResourceMap(pending.copy(status = ResourceApprovalStatus.REJECTED, reviewNotes = reason))
              )
            }
          }.awaitResult()
        } catch (e: Exception) {
          Log.e(TAG, "Notice persisting rejection to Cloud Firestore: ${e.message}")
        }
      }
    }

    return Result.success(Unit)
  }

  fun markAllNotificationsRead() {
    _notifications.update { list ->
      list.map { it.copy(isRead = true) }
    }
  }

  // ----------------------------------------------------
  // CLOUD FIRESTORE DOCUMENT MAPPING HELPERS
  // ----------------------------------------------------

  fun parseBook(doc: DocumentSnapshot): Book? {
    return try {
      val title = doc.getString("title") ?: return null
      val isActive = doc.getBoolean("isActive") ?: true
      val isPublished = doc.getBoolean("isPublished") ?: true
      val rawStatus = doc.getString("status")?.trim()?.uppercase()
      val isUnpublishedStatus = rawStatus != null && rawStatus in setOf(
        "DRAFT", "UNPUBLISHED", "PENDING", "REJECTED", "ARCHIVED", "INACTIVE", "DELETED"
      )
      if (!isActive || !isPublished || isUnpublishedStatus) return null

      val rawPdfUrl = doc.getString("pdfUrl")?.trim()?.takeIf { it.isNotBlank() }
      val rawSourceUrl = doc.getString("sourceUrl")?.trim()?.takeIf { it.isNotBlank() }
      val rawDriveFileId = doc.getString("driveFileId")?.trim()?.takeIf { it.isNotBlank() }

      val parsedDriveFromUrl = (rawSourceUrl ?: rawPdfUrl)
        ?.let { GoogleDriveLinkHelper.parseGoogleDriveLink(it) }
        ?.takeIf { it.isValidFormat }
      val resolvedDriveFileId = rawDriveFileId ?: parsedDriveFromUrl?.driveFileId

      val rawSourceType = doc.getString("sourceType")
      val resolvedSourceType = when {
        !rawSourceType.isNullOrBlank() -> BookSourceType.fromString(rawSourceType)
        !resolvedDriveFileId.isNullOrBlank() -> BookSourceType.GOOGLE_DRIVE
        else -> BookSourceType.CATALOG
      }

      val resolvedVerificationStatus = PdfVerificationStatus.fromString(doc.getString("verificationStatus"))
      val createdAtMillis = (doc.get("createdAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
        ?: doc.getLong("createdAt")
      val updatedAtMillis = (doc.get("updatedAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")
        ?: doc.getLong("updatedAt")

      Book(
        id = doc.id,
        title = title,
        author = doc.getString("author") ?: "Nursing Faculty",
        edition = doc.getString("edition") ?: "Digital Edition",
        categoryId = doc.getString("categoryId") ?: "cat_foundations",
        categoryName = doc.getString("categoryName") ?: doc.getString("subject") ?: "Nursing Foundation",
        publisher = doc.getString("publisher") ?: "Nursing Library Hub",
        year = doc.getString("year") ?: "2025",
        pages = doc.getLong("pages")?.toInt() ?: 450,
        isbn = doc.getString("isbn") ?: "INC-${doc.id}",
        description = doc.getString("description") ?: "",
        bookType = when (doc.getString("bookType")?.trim()?.uppercase()) {
          "QUESTION_PAPER", "PREVIOUS_YEAR_QUESTION_PAPER", "PYQ", "EXAM_PAPER" -> BookType.QUESTION_PAPER
          "REFERENCE_BOOK" -> BookType.REFERENCE_BOOK
          else -> BookType.TEXTBOOK
        },
        origin = try { BookOrigin.valueOf(doc.getString("origin") ?: "INDIAN") } catch (_: Exception) { BookOrigin.INDIAN },
        semesters = (doc.get("semesters") as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }?.filter { it in 1..8 }?.ifEmpty { listOf(1) } ?: listOf(1),
        isRecommended = doc.getBoolean("isRecommended") ?: true,
        isPdfReady = doc.getBoolean("isPdfReady") ?: true,
        isFeatured = doc.getBoolean("isFeatured") ?: false,
        isRecentlyAdded = doc.getBoolean("isRecentlyAdded") ?: false,
        readCount = doc.getLong("readCount")?.toInt() ?: 0,
        badgeText = doc.getString("badgeText"),
        primaryColorHex = doc.getLong("primaryColorHex") ?: 0xFF00695CL,
        secondaryColorHex = doc.getLong("secondaryColorHex") ?: 0xFF004D40L,
        pdfUrl = rawPdfUrl,
        sourceLabel = doc.getString("sourceLabel"),
        fileSize = doc.getString("fileSize"),
        sourceType = resolvedSourceType,
        sourceUrl = rawSourceUrl ?: parsedDriveFromUrl?.normalizedShareUrl,
        driveFileId = resolvedDriveFileId,
        fileFormat = doc.getString("fileFormat") ?: "PDF",
        language = doc.getString("language") ?: "English",
        verificationStatus = resolvedVerificationStatus,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        createdBy = doc.getString("createdBy"),
        isActive = isActive,
        universityId = doc.getString("universityId"),
        universityName = doc.getString("universityName") ?: doc.getString("university"),
        pyqSubjectId = doc.getString("pyqSubjectId"),
        pyqSubjectName = doc.getString("pyqSubjectName") ?: doc.getString("pyqSubject")
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse book ${doc.id}: ${e.message}")
      null
    }
  }

  private fun parseCategory(doc: DocumentSnapshot): NursingCategory? {
    return try {
      val name = doc.getString("name") ?: return null
      NursingCategory(
        id = doc.id,
        name = name,
        code = doc.getString("code") ?: "NURS",
        iconName = doc.getString("iconName") ?: "LocalLibrary",
        description = doc.getString("description") ?: "",
        semesters = (doc.get("semesters") as? List<*>)?.mapNotNull { (it as? Number)?.toInt() } ?: listOf(1),
        bookCount = 0,
        colorHex = doc.getLong("colorHex") ?: 0xFF00695CL
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse category ${doc.id}: ${e.message}")
      null
    }
  }

  private fun parseUserAccount(doc: DocumentSnapshot): UserAccount? {
    return try {
      val email = doc.getString("email") ?: return null
      val roleStr = doc.getString("role") ?: "STUDENT"
      val role = try {
        UserRole.valueOf(roleStr)
      } catch (_: Exception) {
        if (roleStr.contains("teacher", ignoreCase = true) || roleStr.contains("educator", ignoreCase = true)) {
          UserRole.TEACHER
        } else if (roleStr.contains("admin", ignoreCase = true)) {
          UserRole.ADMIN
        } else {
          UserRole.STUDENT
        }
      }

      val readingHistoryRaw = doc.get("readingHistory") as? List<*>
      val readingHistory = readingHistoryRaw?.mapNotNull { item ->
        val map = item as? Map<*, *> ?: return@mapNotNull null
        ReadingHistoryItem(
          bookId = map["bookId"]?.toString() ?: "",
          bookTitle = map["bookTitle"]?.toString() ?: "",
          author = map["author"]?.toString() ?: "",
          categoryName = map["categoryName"]?.toString() ?: "",
          lastPageRead = (map["lastPageRead"] as? Number)?.toInt() ?: 1,
          totalPages = (map["totalPages"] as? Number)?.toInt() ?: 100,
          progressPercent = (map["progressPercent"] as? Number)?.toInt() ?: 0
        )
      } ?: emptyList()

      val quizHistoryRaw = doc.get("quizHistory") as? List<*>
      val quizHistory = quizHistoryRaw?.mapNotNull { item ->
        val map = item as? Map<*, *> ?: return@mapNotNull null
        QuizHistoryItem(
          id = map["id"]?.toString() ?: "",
          subject = map["subject"]?.toString() ?: "",
          totalQuestions = (map["totalQuestions"] as? Number)?.toInt() ?: 0,
          correctAnswers = (map["correctAnswers"] as? Number)?.toInt() ?: 0,
          scorePercent = (map["scorePercent"] as? Number)?.toInt() ?: 0,
          dateFormatted = map["dateFormatted"]?.toString() ?: ""
        )
      } ?: emptyList()

      UserAccount(
        id = doc.id,
        email = email,
        fullName = doc.getString("fullName") ?: "",
        role = role,
        course = doc.getString("course") ?: "B.Sc. Nursing (INC Curriculum)",
        institution = doc.getString("institution") ?: "College of Nursing",
        semesterOrYear = doc.getLong("semesterOrYear")?.toInt() ?: 1,
        isEmailVerified = doc.getBoolean("isEmailVerified") ?: false,
        joinedDate = doc.getString("joinedDate") ?: "",
        registrationDateTime = doc.getString("registrationDateTime") ?: "",
        registeredAtMillis = doc.getLong("registeredAtMillis") ?: System.currentTimeMillis(),
        bookmarkedBookIds = (doc.get("bookmarkedBookIds") as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet(),
        savedPaperIds = (doc.get("savedPaperIds") as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet(),
        savedMaterialIds = (doc.get("savedMaterialIds") as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet(),
        readingHistory = readingHistory,
        quizHistory = quizHistory,
        solvedMcqCount = doc.getLong("solvedMcqCount")?.toInt() ?: 0,
        studyStreakDays = doc.getLong("studyStreakDays")?.toInt() ?: 1,
        hoursLogged = (doc.getDouble("hoursLogged") ?: (doc.getLong("hoursLogged")?.toDouble())) ?: 0.0,
        isActive = parseIsActiveSafely(doc),
        photoUrl = doc.getString("photoUrl")
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse user ${doc.id}: ${e.message}")
      null
    }
  }

  fun buildUserMap(account: UserAccount): Map<String, Any> {
    val map = hashMapOf<String, Any>(
      "id" to account.id,
      "email" to account.email,
      "fullName" to account.fullName,
      "role" to account.role.name,
      "course" to account.course,
      "institution" to account.institution,
      "semesterOrYear" to account.semesterOrYear,
      "isEmailVerified" to account.isEmailVerified,
      "joinedDate" to account.joinedDate,
      "registrationDateTime" to account.registrationDateTime,
      "registeredAtMillis" to account.registeredAtMillis,
      "bookmarkedBookIds" to account.bookmarkedBookIds.toList(),
      "savedPaperIds" to account.savedPaperIds.toList(),
      "savedMaterialIds" to account.savedMaterialIds.toList(),
      "readingHistory" to account.readingHistory.map { mapReadingHistoryItem(it) },
      "quizHistory" to account.quizHistory.map { mapQuizHistoryItem(it) },
      "solvedMcqCount" to account.solvedMcqCount,
      "studyStreakDays" to account.studyStreakDays,
      "hoursLogged" to account.hoursLogged,
      "isActive" to account.isActive
    )
    account.photoUrl?.let { map["photoUrl"] = it }
    return map
  }

  fun buildBookMap(book: Book): Map<String, Any> {
    val now = System.currentTimeMillis()
    val map = hashMapOf<String, Any>(
      "id" to book.id,
      "title" to book.title,
      "author" to book.author,
      "edition" to book.edition,
      "categoryId" to book.categoryId,
      "categoryName" to book.categoryName,
      "subject" to book.categoryName,
      "publisher" to book.publisher,
      "year" to book.year,
      "pages" to book.pages,
      "isbn" to book.isbn,
      "description" to book.description,
      "bookType" to book.bookType.name,
      "origin" to book.origin.name,
      "semesters" to book.semesters,
      "isRecommended" to book.isRecommended,
      "isPdfReady" to book.isPdfReady,
      "isFeatured" to book.isFeatured,
      "isRecentlyAdded" to book.isRecentlyAdded,
      "readCount" to book.readCount,
      "primaryColorHex" to book.primaryColorHex,
      "secondaryColorHex" to book.secondaryColorHex,
      "sourceType" to book.sourceType.name,
      "fileFormat" to book.fileFormat.ifBlank { "PDF" },
      "language" to book.language.ifBlank { "English" },
      "verificationStatus" to book.verificationStatus.name,
      "createdAt" to (book.createdAtMillis ?: now),
      "updatedAt" to (book.updatedAtMillis ?: now),
      "isActive" to book.isActive
    ).apply {
      book.universityId?.takeIf { it.isNotBlank() }?.let { put("universityId", it) }
      book.universityName?.takeIf { it.isNotBlank() }?.let { put("universityName", it) }
      book.pyqSubjectId?.takeIf { it.isNotBlank() }?.let { put("pyqSubjectId", it) }
      book.pyqSubjectName?.takeIf { it.isNotBlank() }?.let { put("pyqSubjectName", it) }
    }
    book.badgeText?.takeIf { it.isNotBlank() }?.let { map["badgeText"] = it }
    book.pdfUrl?.takeIf { it.isNotBlank() }?.let { map["pdfUrl"] = it }
    book.sourceLabel?.takeIf { it.isNotBlank() }?.let { map["sourceLabel"] = it }
    book.fileSize?.takeIf { it.isNotBlank() }?.let { map["fileSize"] = it }
    book.sourceUrl?.takeIf { it.isNotBlank() }?.let { map["sourceUrl"] = it }
    book.driveFileId?.takeIf { it.isNotBlank() }?.let { map["driveFileId"] = it }
    book.createdBy?.takeIf { it.isNotBlank() }?.let { map["createdBy"] = it }
    return map
  }

  private fun mapReadingHistoryItem(item: ReadingHistoryItem): Map<String, Any> {
    return mapOf(
      "bookId" to item.bookId,
      "bookTitle" to item.bookTitle,
      "author" to item.author,
      "categoryName" to item.categoryName,
      "lastPageRead" to item.lastPageRead,
      "totalPages" to item.totalPages,
      "progressPercent" to item.progressPercent
    )
  }

  private fun mapQuizHistoryItem(item: QuizHistoryItem): Map<String, Any> {
    return mapOf(
      "id" to item.id,
      "subject" to item.subject,
      "totalQuestions" to item.totalQuestions,
      "correctAnswers" to item.correctAnswers,
      "scorePercent" to item.scorePercent,
      "dateFormatted" to item.dateFormatted
    )
  }

  fun parsePendingResource(doc: DocumentSnapshot): PendingResource? {
    return try {
      val title = doc.getString("title") ?: return null
      val statusStr = doc.getString("status") ?: "PENDING"
      val status = try {
        ResourceApprovalStatus.valueOf(statusStr)
      } catch (_: Exception) {
        ResourceApprovalStatus.PENDING
      }
      val roleStr = doc.getString("submittedByRole") ?: "COMMUNITY"
      val role = try {
        UserRole.valueOf(roleStr)
      } catch (_: Exception) {
        UserRole.COMMUNITY
      }
      val semestersRaw = doc.get("assignedSemesters") as? List<*>
      val semesters = semestersRaw?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()

      PendingResource(
        id = doc.id,
        title = title,
        author = doc.getString("author") ?: "Educator Contributor",
        suggestedCategory = doc.getString("suggestedCategory") ?: "Nursing Foundation I and II",
        assignedSemesters = semesters,
        detectedFrom = doc.getString("detectedFrom") ?: "Educator Submission",
        botDetectedDate = doc.getString("botDetectedDate") ?: "Recently",
        fileFormat = doc.getString("fileFormat") ?: "PDF (Electronic Edition)",
        fileSize = doc.getString("fileSize") ?: "Unknown Size",
        extractedCaption = doc.getString("extractedCaption") ?: "",
        status = status,
        reviewNotes = doc.getString("reviewNotes"),
        submittedByRole = role,
        submittedByName = doc.getString("submittedByName") ?: "Educator Contributor"
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse pending resource ${doc.id}: ${e.message}")
      null
    }
  }

  fun buildPendingResourceMap(item: PendingResource): Map<String, Any?> {
    val map = hashMapOf<String, Any?>(
      "id" to item.id,
      "title" to item.title,
      "author" to item.author,
      "suggestedCategory" to item.suggestedCategory,
      "assignedSemesters" to item.assignedSemesters,
      "detectedFrom" to item.detectedFrom,
      "botDetectedDate" to item.botDetectedDate,
      "fileFormat" to item.fileFormat,
      "fileSize" to item.fileSize,
      "extractedCaption" to item.extractedCaption,
      "status" to item.status.name,
      "submittedByRole" to item.submittedByRole.name,
      "submittedByName" to item.submittedByName
    )
    item.reviewNotes?.let { map["reviewNotes"] = it }
    return map
  }

  // ----------------------------------------------------
  // ADMIN RESEARCH PAPERS MANAGEMENT (/research_papers)
  // ----------------------------------------------------

  fun generateResearchPaperId(): String {
    val suffix = UUID.randomUUID().toString().replace("-", "").take(6)
    return "rp_${System.currentTimeMillis()}_$suffix"
  }

  /**
   * Creates or updates a research paper in Cloud Firestore (/research_papers/{paperId})
   * or in the local in-memory store during unit tests.
   * Enforces active ADMIN authorization, metadata validation, and HTTPS PDF URL validation.
   */
  suspend fun saveResearchPaperSuspend(input: ResearchPaperInput): Result<ResearchPaper> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to manage research papers."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can manage research papers."))
    }

    val cleanTitle = input.title.trim()
    if (cleanTitle.isEmpty()) return Result.failure(IllegalArgumentException("Paper title is required."))
    if (cleanTitle.length > 300) return Result.failure(IllegalArgumentException("Paper title must be 300 characters or fewer."))

    val cleanAuthors = input.authors.trim()
    if (cleanAuthors.isEmpty()) return Result.failure(IllegalArgumentException("Author(s) field is required."))
    if (cleanAuthors.length > 300) return Result.failure(IllegalArgumentException("Author(s) must be 300 characters or fewer."))

    if (input.publicationYear !in 1900..2100) {
      return Result.failure(IllegalArgumentException("Publication year must be between 1900 and 2100."))
    }

    val cleanJournal = input.journal.trim()
    if (cleanJournal.isEmpty()) return Result.failure(IllegalArgumentException("Journal name is required."))
    if (cleanJournal.length > 200) return Result.failure(IllegalArgumentException("Journal name must be 200 characters or fewer."))

    val cleanSubject = input.subject.trim()
    if (cleanSubject.isEmpty()) return Result.failure(IllegalArgumentException("Nursing subject/category is required."))
    if (cleanSubject.length > 150) return Result.failure(IllegalArgumentException("Subject must be 150 characters or fewer."))

    val cleanAbstract = input.abstractText.trim()
    if (cleanAbstract.isEmpty()) return Result.failure(IllegalArgumentException("Abstract is required."))
    if (cleanAbstract.length > 5000) return Result.failure(IllegalArgumentException("Abstract must be 5000 characters or fewer."))

    val cleanDoi = input.doi.trim()
    if (cleanDoi.length > 150) return Result.failure(IllegalArgumentException("DOI must be 150 characters or fewer."))

    val cleanKeywords = input.keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(20)
    if (cleanKeywords.isEmpty()) {
      return Result.failure(IllegalArgumentException("At least one keyword is required."))
    }

    val cleanFindings = input.keyFindings.map { it.trim() }.filter { it.isNotEmpty() }.take(20)
    val cleanImplication = input.clinicalImplication.trim()
    if (cleanImplication.length > 2000) {
      return Result.failure(IllegalArgumentException("Clinical implications must be 2000 characters or fewer."))
    }
    val cleanEvidence = input.evidenceLevel.trim().ifBlank { "Level II (Clinical Research)" }.take(150)

    val cleanLanguage = input.language.trim().ifBlank { "English" }.take(60)
    val rawPdfOrDriveLink = input.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
      ?: input.pdfUrl?.trim()?.takeIf { it.isNotEmpty() }

    val resolvedSourceType: BookSourceType
    val resolvedSourceUrl: String?
    val resolvedDriveFileId: String?
    val validatedPdfUrl: String?
    val resolvedVerificationStatus: PdfVerificationStatus

    if (!rawPdfOrDriveLink.isNullOrBlank()) {
      val looksLikeDrive = rawPdfOrDriveLink.contains("drive.google.com", ignoreCase = true) ||
        rawPdfOrDriveLink.contains("drive.usercontent.google.com", ignoreCase = true) ||
        rawPdfOrDriveLink.contains("docs.google.com", ignoreCase = true)
      val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(rawPdfOrDriveLink)
      if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
        resolvedSourceType = BookSourceType.GOOGLE_DRIVE
        resolvedSourceUrl = parsedDrive.normalizedShareUrl
        resolvedDriveFileId = parsedDrive.driveFileId
        validatedPdfUrl = parsedDrive.directDownloadUrl
        resolvedVerificationStatus = when (input.verificationStatus) {
          PdfVerificationStatus.UNVERIFIED,
          PdfVerificationStatus.INVALID_LINK -> PdfVerificationStatus.LINK_FORMAT_VALID
          else -> input.verificationStatus
        }
      } else if (looksLikeDrive) {
        return Result.failure(IllegalArgumentException(parsedDrive.message))
      } else {
        validatedPdfUrl = ResearchPdfHelper.validateCloudPdfUrl(rawPdfOrDriveLink).getOrElse { err ->
          return Result.failure(err)
        }
        resolvedSourceType = BookSourceType.CATALOG
        resolvedSourceUrl = validatedPdfUrl
        resolvedDriveFileId = null
        resolvedVerificationStatus = if (input.verificationStatus == PdfVerificationStatus.PDF_VERIFIED) {
          PdfVerificationStatus.PDF_VERIFIED
        } else {
          PdfVerificationStatus.UNVERIFIED
        }
      }
    } else {
      validatedPdfUrl = null
      resolvedSourceType = BookSourceType.CATALOG
      resolvedSourceUrl = null
      resolvedDriveFileId = null
      resolvedVerificationStatus = PdfVerificationStatus.UNVERIFIED
    }

    val requestedId = input.id?.trim()?.takeIf { it.isNotEmpty() }
    val existing = requestedId?.let { id -> _researchPapers.value.find { it.id == id } }
    val isUpdate = existing != null
    val docId = existing?.id ?: requestedId ?: generateResearchPaperId()

    if (!Regex("^[a-zA-Z0-9_-]{3,128}$").matches(docId)) {
      return Result.failure(IllegalArgumentException("Invalid research paper document ID format."))
    }

    val nowMillis = System.currentTimeMillis()
    val localPaper = ResearchPaper(
      id = docId,
      title = cleanTitle,
      authors = cleanAuthors,
      publicationYear = input.publicationYear,
      researchType = input.researchType,
      subject = cleanSubject,
      journal = cleanJournal,
      doi = cleanDoi,
      evidenceLevel = cleanEvidence,
      abstractText = cleanAbstract,
      keyFindings = cleanFindings,
      clinicalImplication = cleanImplication,
      pdfUrl = validatedPdfUrl,
      keywords = cleanKeywords,
      status = input.status,
      createdBy = existing?.createdBy?.ifBlank { actor.id } ?: actor.id,
      createdAtMillis = existing?.createdAtMillis ?: nowMillis,
      updatedAtMillis = nowMillis,
      isSampleReference = false,
      sourceType = resolvedSourceType,
      sourceUrl = resolvedSourceUrl,
      driveFileId = resolvedDriveFileId,
      language = cleanLanguage,
      verificationStatus = resolvedVerificationStatus
    )

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val docRef = fs.collection("research_papers").document(docId)
          withTimeout(15000L) {
            if (isUpdate) {
              val updates = hashMapOf<String, Any?>(
                "title" to cleanTitle,
                "authors" to cleanAuthors,
                "publicationYear" to input.publicationYear,
                "researchType" to input.researchType.name,
                "subject" to cleanSubject,
                "journal" to cleanJournal,
                "doi" to cleanDoi.ifEmpty { null },
                "evidenceLevel" to cleanEvidence,
                "abstractText" to cleanAbstract,
                "keywords" to cleanKeywords,
                "keyFindings" to cleanFindings,
                "clinicalImplication" to cleanImplication,
                "pdfUrl" to validatedPdfUrl,
                "sourceType" to resolvedSourceType.name,
                "sourceUrl" to resolvedSourceUrl,
                "driveFileId" to resolvedDriveFileId,
                "language" to cleanLanguage,
                "verificationStatus" to resolvedVerificationStatus.name,
                "isPublished" to (input.status == ResearchPaperStatus.PUBLISHED),
                "status" to input.status.name,
                "updatedAt" to FieldValue.serverTimestamp()
              )
              docRef.update(updates).awaitResult()
            } else {
              val payload = hashMapOf<String, Any?>(
                "id" to docId,
                "title" to cleanTitle,
                "authors" to cleanAuthors,
                "publicationYear" to input.publicationYear,
                "researchType" to input.researchType.name,
                "subject" to cleanSubject,
                "journal" to cleanJournal,
                "doi" to cleanDoi.ifEmpty { null },
                "evidenceLevel" to cleanEvidence,
                "abstractText" to cleanAbstract,
                "keywords" to cleanKeywords,
                "keyFindings" to cleanFindings,
                "clinicalImplication" to cleanImplication,
                "pdfUrl" to validatedPdfUrl,
                "sourceType" to resolvedSourceType.name,
                "sourceUrl" to resolvedSourceUrl,
                "driveFileId" to resolvedDriveFileId,
                "language" to cleanLanguage,
                "verificationStatus" to resolvedVerificationStatus.name,
                "isPublished" to (input.status == ResearchPaperStatus.PUBLISHED),
                "status" to input.status.name,
                "createdBy" to actor.id,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
              )
              docRef.set(payload).awaitResult()
            }
          }
          val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
          val verifiedPaper = parseResearchPaper(verifiedSnap) ?: localPaper
          _researchPapers.update { list ->
            listOf(verifiedPaper) + list.filterNot { it.id == docId }
          }
          _researchPapersError.value = null
          val wasAlreadyPublished = existing?.status == ResearchPaperStatus.PUBLISHED
          if (verifiedPaper.status == ResearchPaperStatus.PUBLISHED && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forResearchPaperPublication(verifiedPaper.id),
              category = com.example.data.notifications.NotificationCategory.NEW_RESEARCH_PAPER,
              contentId = verifiedPaper.id,
              contentTitle = verifiedPaper.title
            ) {
              pushNotifications.emitResearchPaperPublishedCampaignSuspend(verifiedPaper, wasAlreadyPublished)
            }
          }
          Result.success(verifiedPaper)
        } catch (tce: TimeoutCancellationException) {
          val msg = "Cloud Firestore request timed out while saving research paper $docId."
          Log.e(TAG, msg, tce)
          Result.failure(Exception(msg, tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
          val msg = "Cloud Firestore error saving research paper [${fse.code.name}]: ${fse.message}"
          Log.e(TAG, msg, fse)
          Result.failure(Exception(msg, fse))
        } catch (e: Exception) {
          Log.e(TAG, "Failed to save research paper $docId: ${e.message}", e)
          Result.failure(e)
        }
      }.await()
    }

    // Local unit-test in-memory store
    _researchPapers.update { list ->
      listOf(localPaper) + list.filterNot { it.id == docId }
    }
    _researchPapersError.value = null
    val wasAlreadyPublished = existing?.status == ResearchPaperStatus.PUBLISHED
    if (localPaper.status == ResearchPaperStatus.PUBLISHED && !wasAlreadyPublished) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forResearchPaperPublication(localPaper.id),
        category = com.example.data.notifications.NotificationCategory.NEW_RESEARCH_PAPER,
        contentId = localPaper.id,
        contentTitle = localPaper.title
      ) {
        pushNotifications.emitResearchPaperPublishedCampaignSuspend(localPaper, wasAlreadyPublished)
      }
    }
    return Result.success(localPaper)
  }

  /**
   * Publishes or unpublishes a research paper (PUBLISHED <-> DRAFT).
   */
  suspend fun setResearchPaperStatusSuspend(
    paperId: String,
    newStatus: ResearchPaperStatus
  ): Result<ResearchPaper> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to change publication status."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can publish or unpublish research papers."))
    }

    val existing = _researchPapers.value.find { it.id == paperId }
      ?: return Result.failure(IllegalArgumentException("Research paper $paperId not found."))

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val docRef = fs.collection("research_papers").document(paperId)
          withTimeout(15000L) {
            docRef.update(
              mapOf(
                "status" to newStatus.name,
                "isPublished" to (newStatus == ResearchPaperStatus.PUBLISHED),
                "updatedAt" to FieldValue.serverTimestamp()
              )
            ).awaitResult()
          }
          val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
          val verifiedPaper = parseResearchPaper(verifiedSnap)
            ?: existing.copy(status = newStatus, updatedAtMillis = System.currentTimeMillis())
          _researchPapers.update { list ->
            list.map { if (it.id == paperId) verifiedPaper else it }
          }
          val wasAlreadyPublished = existing.status == ResearchPaperStatus.PUBLISHED
          if (verifiedPaper.status == ResearchPaperStatus.PUBLISHED && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forResearchPaperPublication(verifiedPaper.id),
              category = com.example.data.notifications.NotificationCategory.NEW_RESEARCH_PAPER,
              contentId = verifiedPaper.id,
              contentTitle = verifiedPaper.title
            ) {
              pushNotifications.emitResearchPaperPublishedCampaignSuspend(verifiedPaper, wasAlreadyPublished)
            }
          }
          Result.success(verifiedPaper)
        } catch (tce: TimeoutCancellationException) {
          val msg = "Cloud Firestore request timed out updating research paper status."
          Log.e(TAG, msg, tce)
          Result.failure(Exception(msg, tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
          val msg = "Cloud Firestore error updating status [${fse.code.name}]: ${fse.message}"
          Log.e(TAG, msg, fse)
          Result.failure(Exception(msg, fse))
        } catch (e: Exception) {
          Log.e(TAG, "Failed to update paper $paperId status: ${e.message}", e)
          Result.failure(e)
        }
      }.await()
    }

    val updated = existing.copy(status = newStatus, updatedAtMillis = System.currentTimeMillis())
    _researchPapers.update { list ->
      list.map { if (it.id == paperId) updated else it }
    }
    val wasAlreadyPublished = existing.status == ResearchPaperStatus.PUBLISHED
    if (updated.status == ResearchPaperStatus.PUBLISHED && !wasAlreadyPublished) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forResearchPaperPublication(updated.id),
        category = com.example.data.notifications.NotificationCategory.NEW_RESEARCH_PAPER,
        contentId = updated.id,
        contentTitle = updated.title
      ) {
        pushNotifications.emitResearchPaperPublishedCampaignSuspend(updated, wasAlreadyPublished)
      }
    }
    return Result.success(updated)
  }

  /**
   * Permanently deletes a research paper from `/research_papers/{paperId}` (Admin-only after explicit UI confirmation).
   */
  suspend fun deleteResearchPaperSuspend(paperId: String): Result<Unit> {
    val cleanId = paperId.trim()
    return deleteFirestoreResourceSuspend(
      collection = "research_papers",
      docId = cleanId,
      resourceLabel = "research paper",
      isResearchPaper = true,
      onConfirmedLocalState = {
        _researchPapers.update { list -> list.filterNot { it.id == cleanId } }
      },
      onBackgroundServerRefresh = { refreshResearchPapersSuspend() }
    )
  }

  fun parseResearchPaper(doc: DocumentSnapshot): ResearchPaper? {
    return try {
      val title = doc.getString("title")?.takeIf { it.isNotBlank() } ?: return null
      val typeStr = doc.getString("researchType") ?: ResearchType.ORIGINAL_STUDY.name
      val researchType = try {
        ResearchType.valueOf(typeStr)
      } catch (_: Exception) {
        ResearchType.ORIGINAL_STUDY
      }
      val statusStr = doc.getString("status") ?: ResearchPaperStatus.DRAFT.name
      val status = try {
        ResearchPaperStatus.valueOf(statusStr)
      } catch (_: Exception) {
        ResearchPaperStatus.DRAFT
      }
      val keywords = (doc.get("keywords") as? List<*>)
        ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        ?: emptyList()
      val keyFindings = (doc.get("keyFindings") as? List<*>)
        ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        ?: emptyList()
      val createdAtMillis = doc.getTimestamp("createdAt")?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
      val updatedAtMillis = doc.getTimestamp("updatedAt")?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")

      val pdfUrl = doc.getString("pdfUrl")?.trim()?.takeIf { it.isNotBlank() }
      val rawSourceUrl = doc.getString("sourceUrl")?.trim()?.takeIf { it.isNotBlank() }
      val rawDriveId = doc.getString("driveFileId")?.trim()?.takeIf { it.isNotBlank() }
        ?: (rawSourceUrl ?: pdfUrl)?.let { GoogleDriveLinkHelper.parseGoogleDriveLink(it).driveFileId }
      val sourceType = doc.getString("sourceType")?.let { BookSourceType.fromString(it) }
        ?: if (!rawDriveId.isNullOrBlank()) BookSourceType.GOOGLE_DRIVE else BookSourceType.CATALOG
      val verificationStatus = doc.getString("verificationStatus")?.let { PdfVerificationStatus.fromString(it) }
        ?: if (!rawDriveId.isNullOrBlank()) PdfVerificationStatus.LINK_FORMAT_VALID else PdfVerificationStatus.UNVERIFIED

      ResearchPaper(
        id = doc.id,
        title = title,
        authors = doc.getString("authors") ?: "",
        publicationYear = doc.getLong("publicationYear")?.toInt() ?: 2025,
        researchType = researchType,
        subject = doc.getString("subject") ?: "Nursing Foundation I and II",
        journal = doc.getString("journal") ?: "",
        doi = doc.getString("doi") ?: "",
        evidenceLevel = doc.getString("evidenceLevel") ?: "Level II (Clinical Research)",
        abstractText = doc.getString("abstractText") ?: "",
        keyFindings = keyFindings,
        clinicalImplication = doc.getString("clinicalImplication") ?: "",
        pdfUrl = pdfUrl ?: rawDriveId?.let { GoogleDriveLinkHelper.buildDirectDownloadUrl(it) },
        keywords = keywords,
        status = status,
        createdBy = doc.getString("createdBy") ?: "",
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        isSampleReference = false,
        sourceType = sourceType,
        sourceUrl = rawSourceUrl ?: rawDriveId?.let { GoogleDriveLinkHelper.buildNormalizedShareUrl(it) },
        driveFileId = rawDriveId,
        language = doc.getString("language")?.trim()?.takeIf { it.isNotBlank() } ?: "English",
        verificationStatus = verificationStatus
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse research paper ${doc.id}: ${e.message}")
      null
    }
  }

  // ----------------------------------------------------
  // ADMIN SYLLABUS MANAGEMENT (/syllabus)
  // ----------------------------------------------------

  fun generateSyllabusId(): String {
    val suffix = UUID.randomUUID().toString().replace("-", "").take(6)
    return "syl_${System.currentTimeMillis()}_$suffix"
  }

  /**
   * Creates or updates a Syllabus entry in Cloud Firestore (/syllabus/{syllabusId})
   * or in the local in-memory store during unit tests.
   * Enforces active ADMIN authorization, programme-specific constraints,
   * and HTTPS PDF URL validation.
   */
  suspend fun saveSyllabusEntrySuspend(input: SyllabusInput): Result<SyllabusEntry> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to manage syllabus entries."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can manage syllabus entries."))
    }

    val cleanTitle = input.title.trim()
    if (cleanTitle.isEmpty()) return Result.failure(IllegalArgumentException("Syllabus title is required."))
    if (cleanTitle.length > 300) return Result.failure(IllegalArgumentException("Syllabus title must be 300 characters or fewer."))

    val cleanDescription = input.description.trim()
    if (cleanDescription.length > 2000) {
      return Result.failure(IllegalArgumentException("Description must be 2000 characters or fewer."))
    }

    val cleanTermLabel = input.termLabel.trim()
    if (cleanTermLabel.length > 80) {
      return Result.failure(IllegalArgumentException("Academic term/level label must be 80 characters or fewer."))
    }

    val cleanCourse = input.course.trim().ifBlank { input.programme.label }.take(150)
    val cleanUniversity = input.university.trim().take(200)
    val cleanAcademicSession = input.academicSession.trim().take(80)
    val cleanSubject = input.subject.trim().take(150)
    val cleanLanguage = input.language.trim().ifBlank { "English" }.take(60)
    val cleanProvenance = input.provenance

    val cleanSemester: Int?
    val cleanSemesters: List<Int>
    val cleanAcademicYear: Int?
    val cleanSpecialty: String

    when (input.programme) {
      SyllabusProgrammeType.BSC -> {
        val validSems = input.semesters.filter { it in 1..8 }.distinct().sorted()
          .ifEmpty { listOfNotNull(input.semester?.takeIf { it in 1..8 }) }
        if (validSems.isEmpty()) {
          return Result.failure(IllegalArgumentException("B.Sc. Nursing syllabus requires Semester 1 to 8."))
        }
        cleanSemester = validSems.first()
        cleanSemesters = validSems
        cleanAcademicYear = null
        cleanSpecialty = ""
      }
      SyllabusProgrammeType.MSC -> {
        val year = input.academicYear
        if (year == null || year !in 1..2) {
          return Result.failure(IllegalArgumentException("M.Sc. Nursing syllabus requires First Year (1) or Second Year (2)."))
        }
        val spec = input.specialty.trim()
        if (spec.length > 150) {
          return Result.failure(IllegalArgumentException("Specialization must be 150 characters or fewer."))
        }
        cleanSemester = null
        cleanSemesters = emptyList()
        cleanAcademicYear = year
        cleanSpecialty = spec
      }
      SyllabusProgrammeType.NP -> {
        val spec = input.specialty.trim()
        if (spec.isEmpty()) {
          return Result.failure(IllegalArgumentException("Specialty or programme name is required for Nursing Practitioner (NP)."))
        }
        if (spec.length > 150) {
          return Result.failure(IllegalArgumentException("Specialty name must be 150 characters or fewer."))
        }
        cleanSemester = null
        cleanSemesters = emptyList()
        cleanAcademicYear = null
        cleanSpecialty = spec
      }
    }

    val rawPdfOrDriveLink = input.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
      ?: input.pdfUrl?.trim()?.takeIf { it.isNotEmpty() }

    val resolvedSourceType: BookSourceType
    val resolvedSourceUrl: String?
    val resolvedDriveFileId: String?
    val validatedPdfUrl: String?
    val resolvedVerificationStatus: PdfVerificationStatus

    if (!rawPdfOrDriveLink.isNullOrBlank()) {
      val looksLikeDrive = rawPdfOrDriveLink.contains("drive.google.com", ignoreCase = true) ||
        rawPdfOrDriveLink.contains("drive.usercontent.google.com", ignoreCase = true) ||
        rawPdfOrDriveLink.contains("docs.google.com", ignoreCase = true)
      val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(rawPdfOrDriveLink)
      if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
        resolvedSourceType = BookSourceType.GOOGLE_DRIVE
        resolvedSourceUrl = parsedDrive.normalizedShareUrl
        resolvedDriveFileId = parsedDrive.driveFileId
        validatedPdfUrl = parsedDrive.directDownloadUrl
        resolvedVerificationStatus = when (input.verificationStatus) {
          PdfVerificationStatus.UNVERIFIED,
          PdfVerificationStatus.INVALID_LINK -> PdfVerificationStatus.LINK_FORMAT_VALID
          else -> input.verificationStatus
        }
      } else if (looksLikeDrive) {
        return Result.failure(IllegalArgumentException(parsedDrive.message))
      } else {
        validatedPdfUrl = ResearchPdfHelper.validateCloudPdfUrl(rawPdfOrDriveLink).getOrElse { err ->
          return Result.failure(err)
        }
        resolvedSourceType = BookSourceType.CATALOG
        resolvedSourceUrl = validatedPdfUrl
        resolvedDriveFileId = null
        resolvedVerificationStatus = if (input.verificationStatus == PdfVerificationStatus.PDF_VERIFIED) {
          PdfVerificationStatus.PDF_VERIFIED
        } else {
          PdfVerificationStatus.UNVERIFIED
        }
      }
    } else {
      validatedPdfUrl = null
      resolvedSourceType = BookSourceType.CATALOG
      resolvedSourceUrl = null
      resolvedDriveFileId = null
      resolvedVerificationStatus = PdfVerificationStatus.UNVERIFIED
    }

    val requestedId = input.id?.trim()?.takeIf { it.isNotEmpty() }
    val existing = requestedId?.let { id -> _syllabusEntries.value.find { it.id == id } }
    val isUpdate = existing != null
    val docId = existing?.id ?: requestedId ?: generateSyllabusId()

    if (!Regex("^[a-zA-Z0-9_-]{3,128}$").matches(docId)) {
      return Result.failure(IllegalArgumentException("Invalid syllabus document ID format."))
    }

    val nowMillis = System.currentTimeMillis()
    val localEntry = SyllabusEntry(
      id = docId,
      programme = input.programme,
      semester = cleanSemester,
      academicYear = cleanAcademicYear,
      specialty = cleanSpecialty,
      termLabel = cleanTermLabel,
      title = cleanTitle,
      description = cleanDescription,
      pdfUrl = validatedPdfUrl,
      status = input.status,
      createdBy = existing?.createdBy?.ifBlank { actor.id } ?: actor.id,
      createdAtMillis = existing?.createdAtMillis ?: nowMillis,
      updatedAtMillis = nowMillis,
      course = cleanCourse,
      university = cleanUniversity,
      academicSession = cleanAcademicSession,
      semesters = cleanSemesters,
      subject = cleanSubject,
      provenance = cleanProvenance,
      language = cleanLanguage,
      sourceType = resolvedSourceType,
      sourceUrl = resolvedSourceUrl,
      driveFileId = resolvedDriveFileId,
      verificationStatus = resolvedVerificationStatus
    )

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val docRef = fs.collection("syllabus").document(docId)
          withTimeout(15000L) {
            if (isUpdate) {
              val updates = hashMapOf<String, Any?>(
                "programme" to input.programme.name,
                "semester" to cleanSemester,
                "semesters" to cleanSemesters.ifEmpty { null },
                "academicYear" to cleanAcademicYear,
                "specialty" to cleanSpecialty.ifEmpty { null },
                "termLabel" to cleanTermLabel.ifEmpty { null },
                "title" to cleanTitle,
                "description" to cleanDescription.ifEmpty { null },
                "course" to cleanCourse,
                "university" to cleanUniversity.ifEmpty { null },
                "academicSession" to cleanAcademicSession.ifEmpty { null },
                "subject" to cleanSubject.ifEmpty { null },
                "provenance" to cleanProvenance.name,
                "language" to cleanLanguage,
                "pdfUrl" to validatedPdfUrl,
                "sourceType" to resolvedSourceType.name,
                "sourceUrl" to resolvedSourceUrl,
                "driveFileId" to resolvedDriveFileId,
                "verificationStatus" to resolvedVerificationStatus.name,
                "isPublished" to (input.status == SyllabusStatus.PUBLISHED),
                "status" to input.status.name,
                "updatedAt" to FieldValue.serverTimestamp()
              )
              docRef.update(updates).awaitResult()
            } else {
              val payload = hashMapOf<String, Any?>(
                "id" to docId,
                "programme" to input.programme.name,
                "semester" to cleanSemester,
                "semesters" to cleanSemesters.ifEmpty { null },
                "academicYear" to cleanAcademicYear,
                "specialty" to cleanSpecialty.ifEmpty { null },
                "termLabel" to cleanTermLabel.ifEmpty { null },
                "title" to cleanTitle,
                "description" to cleanDescription.ifEmpty { null },
                "course" to cleanCourse,
                "university" to cleanUniversity.ifEmpty { null },
                "academicSession" to cleanAcademicSession.ifEmpty { null },
                "subject" to cleanSubject.ifEmpty { null },
                "provenance" to cleanProvenance.name,
                "language" to cleanLanguage,
                "pdfUrl" to validatedPdfUrl,
                "sourceType" to resolvedSourceType.name,
                "sourceUrl" to resolvedSourceUrl,
                "driveFileId" to resolvedDriveFileId,
                "verificationStatus" to resolvedVerificationStatus.name,
                "isPublished" to (input.status == SyllabusStatus.PUBLISHED),
                "status" to input.status.name,
                "createdBy" to actor.id,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
              ).filterValues { it != null }
              docRef.set(payload).awaitResult()
            }
          }
          val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
          val verifiedEntry = parseSyllabusEntry(verifiedSnap) ?: localEntry
          _syllabusEntries.update { list ->
            sortSyllabusEntries(listOf(verifiedEntry) + list.filterNot { it.id == docId })
          }
          _syllabusError.value = null
          val wasAlreadyPublished = existing?.status == SyllabusStatus.PUBLISHED
          if (verifiedEntry.status == SyllabusStatus.PUBLISHED && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forSyllabusPublication(verifiedEntry.id),
              category = com.example.data.notifications.NotificationCategory.NEW_SYLLABUS,
              contentId = verifiedEntry.id,
              contentTitle = verifiedEntry.title
            ) {
              pushNotifications.emitSyllabusPublishedCampaignSuspend(verifiedEntry, wasAlreadyPublished)
            }
          }
          Result.success(verifiedEntry)
        } catch (tce: TimeoutCancellationException) {
          val msg = "Cloud Firestore request timed out saving syllabus entry $docId."
          Log.e(TAG, msg, tce)
          Result.failure(Exception(msg, tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
          val msg = "Cloud Firestore error saving syllabus [${fse.code.name}]: ${fse.message}"
          Log.e(TAG, msg, fse)
          Result.failure(Exception(msg, fse))
        } catch (e: Exception) {
          Log.e(TAG, "Failed to save syllabus entry $docId: ${e.message}", e)
          Result.failure(e)
        }
      }.await()
    }

    _syllabusEntries.update { list ->
      sortSyllabusEntries(listOf(localEntry) + list.filterNot { it.id == docId })
    }
    _syllabusError.value = null
    val wasAlreadyPublished = existing?.status == SyllabusStatus.PUBLISHED
    if (localEntry.status == SyllabusStatus.PUBLISHED && !wasAlreadyPublished) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forSyllabusPublication(localEntry.id),
        category = com.example.data.notifications.NotificationCategory.NEW_SYLLABUS,
        contentId = localEntry.id,
        contentTitle = localEntry.title
      ) {
        pushNotifications.emitSyllabusPublishedCampaignSuspend(localEntry, wasAlreadyPublished)
      }
    }
    return Result.success(localEntry)
  }

  /**
   * Publishes or unpublishes a syllabus entry (PUBLISHED <-> DRAFT).
   */
  suspend fun setSyllabusStatusSuspend(
    syllabusId: String,
    newStatus: SyllabusStatus
  ): Result<SyllabusEntry> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to update syllabus status."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can publish or unpublish syllabus entries."))
    }

    val existing = _syllabusEntries.value.find { it.id == syllabusId }
      ?: return Result.failure(IllegalArgumentException("Syllabus entry $syllabusId not found."))

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val docRef = fs.collection("syllabus").document(syllabusId)
          withTimeout(15000L) {
            docRef.update(
              mapOf(
                "status" to newStatus.name,
                "isPublished" to (newStatus == SyllabusStatus.PUBLISHED),
                "updatedAt" to FieldValue.serverTimestamp()
              )
            ).awaitResult()
          }
          val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
          val verifiedEntry = parseSyllabusEntry(verifiedSnap)
            ?: existing.copy(status = newStatus, updatedAtMillis = System.currentTimeMillis())
          _syllabusEntries.update { list ->
            sortSyllabusEntries(list.map { if (it.id == syllabusId) verifiedEntry else it })
          }
          val wasAlreadyPublished = existing.status == SyllabusStatus.PUBLISHED
          if (verifiedEntry.status == SyllabusStatus.PUBLISHED && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forSyllabusPublication(verifiedEntry.id),
              category = com.example.data.notifications.NotificationCategory.NEW_SYLLABUS,
              contentId = verifiedEntry.id,
              contentTitle = verifiedEntry.title
            ) {
              pushNotifications.emitSyllabusPublishedCampaignSuspend(verifiedEntry, wasAlreadyPublished)
            }
          }
          Result.success(verifiedEntry)
        } catch (tce: TimeoutCancellationException) {
          val msg = "Cloud Firestore request timed out updating syllabus status."
          Log.e(TAG, msg, tce)
          Result.failure(Exception(msg, tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
          val msg = "Cloud Firestore error updating syllabus status [${fse.code.name}]: ${fse.message}"
          Log.e(TAG, msg, fse)
          Result.failure(Exception(msg, fse))
        } catch (e: Exception) {
          Log.e(TAG, "Failed to update syllabus $syllabusId status: ${e.message}", e)
          Result.failure(e)
        }
      }.await()
    }

    val updated = existing.copy(status = newStatus, updatedAtMillis = System.currentTimeMillis())
    _syllabusEntries.update { list ->
      sortSyllabusEntries(list.map { if (it.id == syllabusId) updated else it })
    }
    val wasAlreadyPublished = existing.status == SyllabusStatus.PUBLISHED
    if (updated.status == SyllabusStatus.PUBLISHED && !wasAlreadyPublished) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forSyllabusPublication(updated.id),
        category = com.example.data.notifications.NotificationCategory.NEW_SYLLABUS,
        contentId = updated.id,
        contentTitle = updated.title
      ) {
        pushNotifications.emitSyllabusPublishedCampaignSuspend(updated, wasAlreadyPublished)
      }
    }
    return Result.success(updated)
  }

  /**
   * Permanently deletes a syllabus entry from `/syllabus/{syllabusId}` (Admin-only after explicit UI confirmation).
   */
  suspend fun deleteSyllabusEntrySuspend(syllabusId: String): Result<Unit> {
    val cleanId = syllabusId.trim()
    return deleteFirestoreResourceSuspend(
      collection = "syllabus",
      docId = cleanId,
      resourceLabel = "syllabus entry",
      onConfirmedLocalState = {
        _syllabusEntries.update { list -> list.filterNot { it.id == cleanId } }
      },
      onBackgroundServerRefresh = { refreshSyllabusSuspend() }
    )
  }

  fun parseSyllabusEntry(doc: DocumentSnapshot): SyllabusEntry? {
    return try {
      val title = doc.getString("title")?.takeIf { it.isNotBlank() } ?: return null
      val progStr = doc.getString("programme") ?: SyllabusProgrammeType.BSC.name
      val programme = SyllabusProgrammeType.values().firstOrNull { it.name == progStr }
        ?: SyllabusProgrammeType.BSC
      val statusStr = doc.getString("status") ?: SyllabusStatus.DRAFT.name
      val status = SyllabusStatus.values().firstOrNull { it.name == statusStr }
        ?: SyllabusStatus.DRAFT
      val semester = (doc.get("semester") as? Number)?.toInt()
      val semesters = (doc.get("semesters") as? List<*>)
        ?.mapNotNull { (it as? Number)?.toInt()?.takeIf { s -> s in 1..8 } }
        ?.distinct()
        ?.sorted()
        .orEmpty()
        .ifEmpty { listOfNotNull(semester?.takeIf { it in 1..8 }) }
      val academicYear = (doc.get("academicYear") as? Number)?.toInt()
      val createdAtMillis = doc.getTimestamp("createdAt")?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
      val updatedAtMillis = doc.getTimestamp("updatedAt")?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")
      val pdfUrl = doc.getString("pdfUrl")?.trim()?.takeIf { it.isNotEmpty() }
      val rawSourceUrl = doc.getString("sourceUrl")?.trim()?.takeIf { it.isNotEmpty() }
      val rawDriveId = doc.getString("driveFileId")?.trim()?.takeIf { it.isNotEmpty() }
        ?: (rawSourceUrl ?: pdfUrl)?.let { GoogleDriveLinkHelper.parseGoogleDriveLink(it).driveFileId }
      val sourceType = doc.getString("sourceType")?.let { BookSourceType.fromString(it) }
        ?: if (!rawDriveId.isNullOrBlank()) BookSourceType.GOOGLE_DRIVE else BookSourceType.CATALOG
      val verificationStatus = doc.getString("verificationStatus")?.let { PdfVerificationStatus.fromString(it) }
        ?: if (!rawDriveId.isNullOrBlank()) PdfVerificationStatus.LINK_FORMAT_VALID else PdfVerificationStatus.UNVERIFIED
      val provenance = SyllabusProvenance.fromString(doc.getString("provenance"))

      SyllabusEntry(
        id = doc.id,
        programme = programme,
        semester = semester ?: semesters.firstOrNull(),
        academicYear = academicYear,
        specialty = doc.getString("specialty")?.trim().orEmpty(),
        termLabel = doc.getString("termLabel")?.trim().orEmpty(),
        title = title,
        description = doc.getString("description")?.trim().orEmpty(),
        pdfUrl = pdfUrl ?: rawDriveId?.let { GoogleDriveLinkHelper.buildDirectDownloadUrl(it) },
        status = status,
        createdBy = doc.getString("createdBy").orEmpty(),
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        course = doc.getString("course")?.trim().orEmpty(),
        university = doc.getString("university")?.trim().orEmpty(),
        academicSession = doc.getString("academicSession")?.trim().orEmpty(),
        semesters = semesters,
        subject = doc.getString("subject")?.trim().orEmpty(),
        provenance = provenance,
        language = doc.getString("language")?.trim()?.takeIf { it.isNotBlank() } ?: "English",
        sourceType = sourceType,
        sourceUrl = rawSourceUrl ?: rawDriveId?.let { GoogleDriveLinkHelper.buildNormalizedShareUrl(it) },
        driveFileId = rawDriveId,
        verificationStatus = verificationStatus
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse syllabus entry ${doc.id}: ${e.message}")
      null
    }
  }

  // =========================================================================
  // ADMIN-ONLY PREVIOUS YEAR QUESTION PAPERS (/previous_year_papers)
  // =========================================================================

  /**
   * Creates or updates a Previous Year Question Paper record in the dedicated Firestore
   * `/previous_year_papers` collection (or local in-memory store during unit tests).
   *
   * Enforces:
   * - Active verified ADMIN authorization
   * - Valid University (University of Jammu, University of Kashmir, IUST)
   * - Valid Semester (1–7) and assigned semester-wise Subject from PyqCatalog
   * - Valid Examination Year (1990–2100) and non-blank Paper Title
   * - Valid Google Drive PDF Link format
   * - Verified PDF accessibility (`PDF_VERIFIED`) required before marking verified or publishing
   */
  suspend fun savePreviousYearPaperSuspend(input: PreviousYearPaperInput): Result<PreviousYearPaper> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to manage previous year question papers."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can upload or manage previous year question papers."))
    }

    val university = PyqCatalog.findUniversityById(input.universityId)
      ?: return Result.failure(IllegalArgumentException("Please select a valid university (University of Jammu, University of Kashmir, or IUST)."))

    if (input.semester !in PyqCatalog.semesters) {
      return Result.failure(IllegalArgumentException("Semester must be between 1 and 7."))
    }

    val subject = PyqCatalog.subjectsForSemester(input.semester)
      .firstOrNull { it.id == input.subjectId }
      ?: return Result.failure(IllegalArgumentException("Selected subject does not match Semester ${input.semester} PYQ subjects."))

    if (input.examYear !in 1990..2100) {
      return Result.failure(IllegalArgumentException("Please enter a valid 4-digit examination year (1990–2100)."))
    }

    val cleanTitle = input.title.trim()
    if (cleanTitle.isEmpty()) {
      return Result.failure(IllegalArgumentException("Paper title is required."))
    }
    if (cleanTitle.length > 300) {
      return Result.failure(IllegalArgumentException("Paper title must be 300 characters or fewer."))
    }

    val rawLink = input.googleDriveLink.trim()
    if (rawLink.isEmpty()) {
      return Result.failure(IllegalArgumentException("Google Drive PDF link is required."))
    }
    val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(rawLink)
    if (!parsedDrive.isValidFormat || parsedDrive.driveFileId.isNullOrBlank() || parsedDrive.directDownloadUrl.isNullOrBlank()) {
      return Result.failure(IllegalArgumentException(parsedDrive.message))
    }

    val resolvedVerificationStatus = when (input.verificationStatus) {
      PdfVerificationStatus.UNVERIFIED,
      PdfVerificationStatus.INVALID_LINK -> PdfVerificationStatus.LINK_FORMAT_VALID
      else -> input.verificationStatus
    }

    val requestedId = input.id?.trim()?.takeIf { it.isNotEmpty() }
    val existing = requestedId?.let { id -> _previousYearPapers.value.find { it.id == id } }

    if (input.status == PreviousYearPaperStatus.VERIFIED &&
      resolvedVerificationStatus != PdfVerificationStatus.PDF_VERIFIED
    ) {
      return Result.failure(
        IllegalArgumentException(
          "Please verify actual PDF accessibility of the Google Drive link before marking this paper as Verified."
        )
      )
    }

    if (input.status == PreviousYearPaperStatus.PUBLISHED) {
      if (resolvedVerificationStatus != PdfVerificationStatus.PDF_VERIFIED) {
        return Result.failure(
          IllegalArgumentException(
            "Only verified papers can be published. Please verify paper details and the Google Drive PDF link first."
          )
        )
      }
      if (existing != null && existing.status == PreviousYearPaperStatus.DRAFT) {
        return Result.failure(
          IllegalArgumentException(
            "Draft papers must be verified before publishing. Please click Verify first."
          )
        )
      }
    }

    val isUpdate = existing != null
    val docId = existing?.id ?: requestedId ?: "pyq_${university.id}_s${input.semester}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
    val now = System.currentTimeMillis()

    val normalizedEntry = PreviousYearPaper(
      id = docId,
      universityId = university.id,
      universityName = university.name,
      semester = input.semester,
      subjectId = subject.id,
      subjectName = subject.name,
      examYear = input.examYear,
      title = cleanTitle,
      sourceType = BookSourceType.GOOGLE_DRIVE,
      sourceUrl = parsedDrive.normalizedShareUrl ?: rawLink,
      pdfUrl = parsedDrive.directDownloadUrl,
      driveFileId = parsedDrive.driveFileId,
      verificationStatus = resolvedVerificationStatus,
      status = input.status,
      createdBy = existing?.createdBy?.ifBlank { actor.id } ?: actor.id,
      createdAtMillis = existing?.createdAtMillis?.takeIf { it > 0L } ?: now,
      updatedAtMillis = now
    )

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val docRef = fs.collection(COLLECTION_PREVIOUS_YEAR_PAPERS).document(docId)
          withTimeout(15000L) {
            if (isUpdate) {
              val updates = hashMapOf<String, Any?>(
                "universityId" to university.id,
                "universityName" to university.name,
                "semester" to input.semester,
                "subjectId" to subject.id,
                "subjectName" to subject.name,
                "examYear" to input.examYear,
                "title" to cleanTitle,
                "sourceType" to BookSourceType.GOOGLE_DRIVE.name,
                "sourceUrl" to normalizedEntry.sourceUrl,
                "pdfUrl" to normalizedEntry.pdfUrl,
                "driveFileId" to normalizedEntry.driveFileId,
                "verificationStatus" to resolvedVerificationStatus.name,
                "status" to input.status.name,
                "isPublished" to (input.status == PreviousYearPaperStatus.PUBLISHED),
                "updatedAt" to FieldValue.serverTimestamp()
              )
              docRef.update(updates).awaitResult()
            } else {
              val payload = hashMapOf<String, Any?>(
                "id" to docId,
                "universityId" to university.id,
                "universityName" to university.name,
                "semester" to input.semester,
                "subjectId" to subject.id,
                "subjectName" to subject.name,
                "examYear" to input.examYear,
                "title" to cleanTitle,
                "sourceType" to BookSourceType.GOOGLE_DRIVE.name,
                "sourceUrl" to normalizedEntry.sourceUrl,
                "pdfUrl" to normalizedEntry.pdfUrl,
                "driveFileId" to normalizedEntry.driveFileId,
                "verificationStatus" to resolvedVerificationStatus.name,
                "status" to input.status.name,
                "isPublished" to (input.status == PreviousYearPaperStatus.PUBLISHED),
                "createdBy" to actor.id,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
              )
              docRef.set(payload).awaitResult()
            }
          }
          val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
          val verifiedPaper = parsePreviousYearPaper(verifiedSnap) ?: normalizedEntry
          _previousYearPapers.update { list ->
            sortPreviousYearPapers(list.filterNot { it.id == verifiedPaper.id } + verifiedPaper)
          }
          _previousYearPapersError.value = null
          val wasAlreadyPublished = existing?.status == PreviousYearPaperStatus.PUBLISHED
          if (verifiedPaper.status == PreviousYearPaperStatus.PUBLISHED && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forPyqPublication(verifiedPaper.id),
              category = com.example.data.notifications.NotificationCategory.NEW_PYQ_PAPER,
              contentId = verifiedPaper.id,
              contentTitle = verifiedPaper.title
            ) {
              pushNotifications.emitPyqPublishedCampaignSuspend(verifiedPaper, wasAlreadyPublished)
            }
          }
          Result.success(verifiedPaper)
        } catch (tce: TimeoutCancellationException) {
          val msg = "Cloud Firestore request timed out saving previous year paper $docId."
          Log.e(TAG, msg, tce)
          _previousYearPapersError.value = msg
          Result.failure(Exception(msg, tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
          val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            "Publishing blocked by Firestore Security Rules: admin writes to /$COLLECTION_PREVIOUS_YEAR_PAPERS are denied [PERMISSION_DENIED]."
          } else {
            "Cloud Firestore error saving previous year paper [${fse.code.name}]: ${fse.message}"
          }
          Log.e(TAG, msg, fse)
          _previousYearPapersError.value = msg
          Result.failure(Exception(msg, fse))
        } catch (e: Exception) {
          Log.e(TAG, "Failed saving previous year paper $docId: ${e.message}", e)
          Result.failure(e)
        }
      }.await()
    }

    _previousYearPapers.update { list ->
      sortPreviousYearPapers(list.filterNot { it.id == normalizedEntry.id } + normalizedEntry)
    }
    _previousYearPapersError.value = null
    val wasAlreadyPublished = existing?.status == PreviousYearPaperStatus.PUBLISHED
    if (normalizedEntry.status == PreviousYearPaperStatus.PUBLISHED && !wasAlreadyPublished) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forPyqPublication(normalizedEntry.id),
        category = com.example.data.notifications.NotificationCategory.NEW_PYQ_PAPER,
        contentId = normalizedEntry.id,
        contentTitle = normalizedEntry.title
      ) {
        pushNotifications.emitPyqPublishedCampaignSuspend(normalizedEntry, wasAlreadyPublished)
      }
    }
    return Result.success(normalizedEntry)
  }

  /**
   * Transitions a Previous Year Question Paper across DRAFT -> VERIFIED -> PUBLISHED (Admin-only).
   */
  suspend fun setPreviousYearPaperStatusSuspend(
    paperId: String,
    newStatus: PreviousYearPaperStatus
  ): Result<PreviousYearPaper> {
    val actor = _currentUser.value
      ?: return Result.failure(SecurityException("Authentication required to update question paper status."))
    if (actor.role != UserRole.ADMIN || !actor.isActive) {
      return Result.failure(SecurityException("Access denied: Only verified active Administrators can publish or unpublish previous year question papers."))
    }

    val existing = _previousYearPapers.value.find { it.id == paperId }
      ?: return Result.failure(IllegalArgumentException("Previous year paper $paperId not found."))

    if (newStatus == PreviousYearPaperStatus.VERIFIED && !existing.isPdfVerified) {
      return Result.failure(
        IllegalArgumentException("Verify the Google Drive PDF link accessibility before marking this paper as Verified.")
      )
    }

    if (newStatus == PreviousYearPaperStatus.PUBLISHED) {
      if (existing.status == PreviousYearPaperStatus.DRAFT) {
        return Result.failure(
          IllegalArgumentException("Only verified papers can be published. Please verify this draft paper first.")
        )
      }
      if (!existing.isPdfVerified) {
        return Result.failure(
          IllegalArgumentException("Verify the Google Drive PDF link accessibility before publishing this paper.")
        )
      }
    }

    val fs = cloudFirestore
    if (fs != null) {
      return coroutineScope.async {
        try {
          val docRef = fs.collection(COLLECTION_PREVIOUS_YEAR_PAPERS).document(paperId)
          withTimeout(15000L) {
            docRef.update(
              mapOf(
                "status" to newStatus.name,
                "isPublished" to (newStatus == PreviousYearPaperStatus.PUBLISHED),
                "updatedAt" to FieldValue.serverTimestamp()
              )
            ).awaitResult()
          }
          val verifiedSnap = withTimeout(15000L) { docRef.get(Source.SERVER).awaitResult() }
          val verifiedPaper = parsePreviousYearPaper(verifiedSnap)
            ?: existing.copy(status = newStatus, updatedAtMillis = System.currentTimeMillis())
          _previousYearPapers.update { list ->
            sortPreviousYearPapers(list.map { if (it.id == paperId) verifiedPaper else it })
          }
          val wasAlreadyPublished = existing.status == PreviousYearPaperStatus.PUBLISHED
          if (verifiedPaper.status == PreviousYearPaperStatus.PUBLISHED && !wasAlreadyPublished) {
            enqueueAutoNotification(
              campaignId = com.example.data.notifications.NotificationEventIds.forPyqPublication(verifiedPaper.id),
              category = com.example.data.notifications.NotificationCategory.NEW_PYQ_PAPER,
              contentId = verifiedPaper.id,
              contentTitle = verifiedPaper.title
            ) {
              pushNotifications.emitPyqPublishedCampaignSuspend(verifiedPaper, wasAlreadyPublished)
            }
          }
          Result.success(verifiedPaper)
        } catch (tce: TimeoutCancellationException) {
          val msg = "Cloud Firestore request timed out updating previous year paper status."
          Log.e(TAG, msg, tce)
          Result.failure(Exception(msg, tce))
        } catch (ce: CancellationException) {
          throw ce
        } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
          val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            "Status update blocked by Firestore Security Rules on /$COLLECTION_PREVIOUS_YEAR_PAPERS [PERMISSION_DENIED]."
          } else {
            "Cloud Firestore error updating previous year paper status [${fse.code.name}]: ${fse.message}"
          }
          Log.e(TAG, msg, fse)
          Result.failure(Exception(msg, fse))
        } catch (e: Exception) {
          Log.e(TAG, "Failed updating previous year paper $paperId status: ${e.message}", e)
          Result.failure(e)
        }
      }.await()
    }

    val updated = existing.copy(status = newStatus, updatedAtMillis = System.currentTimeMillis())
    _previousYearPapers.update { list ->
      sortPreviousYearPapers(list.map { if (it.id == paperId) updated else it })
    }
    val wasAlreadyPublished = existing.status == PreviousYearPaperStatus.PUBLISHED
    if (updated.status == PreviousYearPaperStatus.PUBLISHED && !wasAlreadyPublished) {
      enqueueAutoNotification(
        campaignId = com.example.data.notifications.NotificationEventIds.forPyqPublication(updated.id),
        category = com.example.data.notifications.NotificationCategory.NEW_PYQ_PAPER,
        contentId = updated.id,
        contentTitle = updated.title
      ) {
        pushNotifications.emitPyqPublishedCampaignSuspend(updated, wasAlreadyPublished)
      }
    }
    return Result.success(updated)
  }

  /**
   * Permanently deletes a Previous Year Question Paper from `/previous_year_papers` (Admin-only).
   */
  suspend fun deletePreviousYearPaperSuspend(paperId: String): Result<Unit> {
    val cleanId = paperId.trim()
    return deleteFirestoreResourceSuspend(
      collection = COLLECTION_PREVIOUS_YEAR_PAPERS,
      docId = cleanId,
      resourceLabel = "previous year question paper",
      onConfirmedLocalState = {
        _previousYearPapers.update { list -> list.filterNot { it.id == cleanId } }
      },
      onBackgroundServerRefresh = { refreshPreviousYearPapersSuspend() }
    )
  }

  fun parsePreviousYearPaper(doc: DocumentSnapshot): PreviousYearPaper? {
    return try {
      val title = doc.getString("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val rawUniId = doc.getString("universityId")?.trim()
      val rawUniName = doc.getString("universityName")?.trim() ?: doc.getString("university")?.trim()
      val university = PyqCatalog.findUniversityById(rawUniId)
        ?: PyqCatalog.findUniversityById(rawUniName)
        ?: return null

      val semester = (doc.get("semester") as? Number)?.toInt()?.takeIf { it in PyqCatalog.semesters }
        ?: return null

      val rawSubjectId = doc.getString("subjectId")?.trim()
      val rawSubjectName = doc.getString("subjectName")?.trim() ?: doc.getString("subject")?.trim()
      val subject = PyqCatalog.subjectsForSemester(semester).firstOrNull { subj ->
        subj.id.equals(rawSubjectId, ignoreCase = true) ||
          subj.name.equals(rawSubjectName, ignoreCase = true)
      } ?: return null

      val examYear = (doc.get("examYear") as? Number)?.toInt()
        ?: doc.getString("examYear")?.trim()?.toIntOrNull()
        ?: doc.getString("year")?.trim()?.toIntOrNull()
        ?: return null

      val statusStr = doc.getString("status")?.trim()?.uppercase()
      val status = when {
        statusStr == PreviousYearPaperStatus.PUBLISHED.name -> PreviousYearPaperStatus.PUBLISHED
        statusStr == PreviousYearPaperStatus.VERIFIED.name -> PreviousYearPaperStatus.VERIFIED
        statusStr == PreviousYearPaperStatus.DRAFT.name -> PreviousYearPaperStatus.DRAFT
        doc.getBoolean("isPublished") == true -> PreviousYearPaperStatus.PUBLISHED
        else -> PreviousYearPaperStatus.DRAFT
      }

      val rawSourceUrl = doc.getString("sourceUrl")?.trim()?.takeIf { it.isNotEmpty() }
      val rawPdfUrl = doc.getString("pdfUrl")?.trim()?.takeIf { it.isNotEmpty() }
      val parsedDrive = listOfNotNull(rawSourceUrl, rawPdfUrl)
        .map { GoogleDriveLinkHelper.parseGoogleDriveLink(it) }
        .firstOrNull { it.isValidFormat && !it.driveFileId.isNullOrBlank() }

      val driveFileId = doc.getString("driveFileId")?.trim()?.takeIf { it.isNotEmpty() }
        ?: parsedDrive?.driveFileId
      val resolvedPdfUrl = driveFileId?.let { GoogleDriveLinkHelper.buildDirectDownloadUrl(it) }
        ?: rawPdfUrl?.takeIf { ResearchPdfHelper.isValidPdfUrl(it) }
      val sourceType = BookSourceType.fromString(doc.getString("sourceType")).let { parsedType ->
        if (!driveFileId.isNullOrBlank()) BookSourceType.GOOGLE_DRIVE else parsedType
      }
      val verificationStatus = PdfVerificationStatus.fromString(doc.getString("verificationStatus"))

      val createdAtMillis = (doc.get("createdAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
        ?: doc.getLong("createdAt")
        ?: 0L
      val updatedAtMillis = (doc.get("updatedAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")
        ?: doc.getLong("updatedAt")
        ?: createdAtMillis

      PreviousYearPaper(
        id = doc.id,
        universityId = university.id,
        universityName = university.name,
        semester = semester,
        subjectId = subject.id,
        subjectName = subject.name,
        examYear = examYear,
        title = title,
        sourceType = sourceType,
        sourceUrl = rawSourceUrl ?: driveFileId?.let { GoogleDriveLinkHelper.buildNormalizedShareUrl(it) }.orEmpty(),
        pdfUrl = resolvedPdfUrl,
        driveFileId = driveFileId,
        verificationStatus = verificationStatus,
        status = status,
        createdBy = doc.getString("createdBy").orEmpty(),
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse previous year paper ${doc.id}: ${e.message}")
      null
    }
  }

  // ==================== CLINICAL SKILLS VIDEO LIBRARY (FIRESTORE) ====================

  private fun sortClinicalSkillVideos(videos: List<ClinicalSkillVideo>): List<ClinicalSkillVideo> {
    return videos.sortedWith(
      compareBy<ClinicalSkillVideo> { ClinicalSpecialty.fromId(it.specialty)?.ordinal ?: Int.MAX_VALUE }
        .thenBy { it.procedureCategory.lowercase() }
        .thenByDescending { it.updatedAtMillis }
        .thenBy { it.title.lowercase() }
    )
  }

  /**
   * Creates or updates a Clinical Skills Video in /clinical_skills/{skillId}.
   * Strictly restricted to verified active ADMIN accounts.
   * Uses dedicated GoogleDriveVideoHelper (never reuses the PDF verifier).
   */
  suspend fun saveClinicalSkillVideoSuspend(input: ClinicalSkillVideoInput): Result<ClinicalSkillVideo> {
    val activeAdmin = _currentUser.value
    if (activeAdmin == null || activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      return Result.failure(SecurityException("Only verified active administrators can manage clinical skills videos."))
    }

    val cleanTitle = input.title.trim()
    if (cleanTitle.length < 3 || cleanTitle.length > 200) {
      return Result.failure(IllegalArgumentException("Video title must be between 3 and 200 characters."))
    }

    val specialty = ClinicalSpecialty.fromId(input.specialty)
      ?: return Result.failure(IllegalArgumentException("Please select one of the six valid clinical specialties."))

    val cleanCategory = input.procedureCategory.trim()
    if (cleanCategory.isEmpty() || cleanCategory.length > 120) {
      return Result.failure(IllegalArgumentException("Procedure category is required (max 120 characters)."))
    }

    val cleanProcedureName = input.procedureName.trim()
    if (cleanProcedureName.length < 2 || cleanProcedureName.length > 200) {
      return Result.failure(IllegalArgumentException("Procedure name must be between 2 and 200 characters."))
    }

    val cleanDescription = input.description.trim()
    if (cleanDescription.length < 10 || cleanDescription.length > 2000) {
      return Result.failure(IllegalArgumentException("Description must be between 10 and 2000 characters."))
    }

    val cleanObjectives = input.learningObjectives
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .take(20)
    if (cleanObjectives.any { it.length > 300 }) {
      return Result.failure(IllegalArgumentException("Each learning objective must be 300 characters or fewer."))
    }

    val cleanPrecautions = input.precautions.trim()
    if (cleanPrecautions.length > 1500) {
      return Result.failure(IllegalArgumentException("Precautions must be 1500 characters or fewer."))
    }

    val cleanSemesters = input.semesters
      .filter { it in ClinicalSkillsCatalog.semesters }
      .distinct()
      .sorted()
    if (cleanSemesters.isEmpty()) {
      return Result.failure(IllegalArgumentException("Select at least one valid semester (1–8)."))
    }

    val parsedDrive = GoogleDriveVideoHelper.parseGoogleDriveVideoLink(input.googleDriveLink)
    if (!parsedDrive.isValidFormat || parsedDrive.driveFileId.isNullOrBlank() || parsedDrive.normalizedShareUrl.isNullOrBlank()) {
      return Result.failure(IllegalArgumentException(parsedDrive.message))
    }

    // Syntax validation alone never claims ACCESSIBLE; downgrade CHECKING/INVALID_LINK cleanly
    val storedVerificationStatus = when (input.verificationStatus) {
      VideoVerificationStatus.INVALID_LINK,
      VideoVerificationStatus.CHECKING -> VideoVerificationStatus.LINK_FORMAT_VALID
      VideoVerificationStatus.UNVERIFIED -> VideoVerificationStatus.LINK_FORMAT_VALID
      else -> input.verificationStatus
    }

    val requestedId = input.id?.trim()?.takeIf { it.isNotEmpty() }
    val existing = requestedId?.let { id -> _clinicalSkillVideos.value.find { it.id == id } }
    val nowMillis = System.currentTimeMillis()
    val docId = existing?.id ?: requestedId ?: "csk_${nowMillis}_${(1000..9999).random()}"

    val savedVideo = ClinicalSkillVideo(
      id = docId,
      title = cleanTitle,
      specialty = specialty.id,
      procedureCategory = cleanCategory,
      procedureName = cleanProcedureName,
      description = cleanDescription,
      learningObjectives = cleanObjectives,
      precautions = cleanPrecautions,
      semesters = cleanSemesters,
      sourceType = GoogleDriveVideoHelper.SOURCE_TYPE_GOOGLE_DRIVE,
      sourceUrl = parsedDrive.normalizedShareUrl,
      driveFileId = parsedDrive.driveFileId,
      verificationStatus = storedVerificationStatus,
      status = input.status,
      createdBy = existing?.createdBy?.ifBlank { activeAdmin.id } ?: activeAdmin.id,
      createdAtMillis = existing?.createdAtMillis?.takeIf { it > 0L } ?: nowMillis,
      updatedAtMillis = nowMillis
    )

    if (useCloudBackend) {
      val fs = cloudFirestore ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
      return try {
        val docRef = fs.collection(COLLECTION_CLINICAL_SKILLS).document(docId)
        val payload = hashMapOf<String, Any>(
          "id" to savedVideo.id,
          "title" to savedVideo.title,
          "specialty" to savedVideo.specialty,
          "procedureCategory" to savedVideo.procedureCategory,
          "procedureName" to savedVideo.procedureName,
          "description" to savedVideo.description,
          "learningObjectives" to savedVideo.learningObjectives,
          "precautions" to savedVideo.precautions,
          "semesters" to savedVideo.semesters,
          "sourceType" to savedVideo.sourceType,
          "sourceUrl" to savedVideo.sourceUrl,
          "driveFileId" to savedVideo.driveFileId,
          "verificationStatus" to savedVideo.verificationStatus.name,
          "status" to savedVideo.status.name,
          "updatedAt" to FieldValue.serverTimestamp()
        )

        if (existing == null) {
          payload["createdBy"] = activeAdmin.id
          payload["createdAt"] = FieldValue.serverTimestamp()
          withTimeout(15000L) { docRef.set(payload).awaitResult() }
        } else {
          // Preserve immutable createdBy and createdAt enforced by firestore.rules
          withTimeout(15000L) { docRef.update(payload).awaitResult() }
        }

        val serverSnap = runCatching {
          withTimeout(10000L) { docRef.get(Source.SERVER).awaitResult() }
        }.getOrNull()
        val confirmed = serverSnap?.let { parseClinicalSkillVideo(it) } ?: savedVideo

        _clinicalSkillVideos.update { list ->
          sortClinicalSkillVideos(list.filterNot { it.id == confirmed.id } + confirmed)
        }
        _clinicalSkillsError.value = null
        Result.success(confirmed)
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
          "Saving blocked by Firestore Security Rules: admin writes to /$COLLECTION_CLINICAL_SKILLS are denied [PERMISSION_DENIED]."
        } else {
          "Cloud Firestore /$COLLECTION_CLINICAL_SKILLS write failed [${fse.code.name}]: ${fse.message}"
        }
        Log.e(TAG, msg, fse)
        _clinicalSkillsError.value = msg
        Result.failure(Exception(msg, fse))
      } catch (e: Exception) {
        Log.e(TAG, "Failed saving clinical skill video $docId: ${e.message}", e)
        Result.failure(e)
      }
    }

    _clinicalSkillVideos.update { list ->
      sortClinicalSkillVideos(list.filterNot { it.id == savedVideo.id } + savedVideo)
    }
    _clinicalSkillsError.value = null
    return Result.success(savedVideo)
  }

  /**
   * Publishes or unpublishes (sets to DRAFT) an existing Clinical Skills Video.
   * Strictly restricted to verified active ADMIN accounts.
   */
  suspend fun setClinicalSkillStatusSuspend(
    skillId: String,
    newStatus: ClinicalSkillStatus
  ): Result<ClinicalSkillVideo> {
    val activeAdmin = _currentUser.value
    if (activeAdmin == null || activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      return Result.failure(SecurityException("Only verified active administrators can publish or unpublish clinical skills videos."))
    }

    val existing = _clinicalSkillVideos.value.find { it.id == skillId }
      ?: return Result.failure(IllegalArgumentException("Clinical skill video not found."))

    val updated = existing.copy(
      status = newStatus,
      updatedAtMillis = System.currentTimeMillis()
    )

    if (useCloudBackend) {
      val fs = cloudFirestore ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
      return try {
        val docRef = fs.collection(COLLECTION_CLINICAL_SKILLS).document(skillId)
        val updates = hashMapOf<String, Any>(
          "status" to newStatus.name,
          "updatedAt" to FieldValue.serverTimestamp()
        )
        withTimeout(15000L) { docRef.update(updates).awaitResult() }

        val serverSnap = runCatching {
          withTimeout(10000L) { docRef.get(Source.SERVER).awaitResult() }
        }.getOrNull()
        val confirmed = serverSnap?.let { parseClinicalSkillVideo(it) } ?: updated

        _clinicalSkillVideos.update { list ->
          sortClinicalSkillVideos(list.filterNot { it.id == confirmed.id } + confirmed)
        }
        Result.success(confirmed)
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
          "Status update blocked by Firestore Security Rules on /$COLLECTION_CLINICAL_SKILLS [PERMISSION_DENIED]."
        } else {
          "Cloud Firestore /$COLLECTION_CLINICAL_SKILLS status update failed [${fse.code.name}]: ${fse.message}"
        }
        Log.e(TAG, msg, fse)
        Result.failure(Exception(msg, fse))
      } catch (e: Exception) {
        Log.e(TAG, "Failed updating clinical skill status $skillId: ${e.message}", e)
        Result.failure(e)
      }
    }

    _clinicalSkillVideos.update { list ->
      sortClinicalSkillVideos(list.filterNot { it.id == updated.id } + updated)
    }
    return Result.success(updated)
  }

  /**
   * Permanently deletes a Clinical Skills Video from `/clinical_skills/{skillId}`.
   * Strictly restricted to verified active ADMIN accounts.
   */
  suspend fun deleteClinicalSkillVideoSuspend(skillId: String): Result<Unit> {
    val cleanId = skillId.trim()
    return deleteFirestoreResourceSuspend(
      collection = COLLECTION_CLINICAL_SKILLS,
      docId = cleanId,
      resourceLabel = "clinical skill video",
      onConfirmedLocalState = {
        _clinicalSkillVideos.update { list -> list.filterNot { it.id == cleanId } }
      },
      onBackgroundServerRefresh = { refreshClinicalSkillsSuspend() }
    )
  }

  fun parseClinicalSkillVideo(doc: DocumentSnapshot): ClinicalSkillVideo? {
    return try {
      val title = doc.getString("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val specialty = ClinicalSpecialty.fromId(doc.getString("specialty")) ?: return null
      val procedureCategory = doc.getString("procedureCategory")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val procedureName = doc.getString("procedureName")?.trim()?.takeIf { it.isNotEmpty() } ?: title
      val description = doc.getString("description")?.trim().orEmpty()

      val rawObjectives = doc.get("learningObjectives") as? List<*>
      val learningObjectives = rawObjectives
        ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
        ?.take(20)
        ?: emptyList()

      val precautions = doc.getString("precautions")?.trim().orEmpty()

      val rawSemesters = doc.get("semesters") as? List<*>
      val semesters = rawSemesters
        ?.mapNotNull { (it as? Number)?.toInt()?.takeIf { sem -> sem in ClinicalSkillsCatalog.semesters } }
        ?.distinct()
        ?.sorted()
        ?.takeIf { it.isNotEmpty() }
        ?: return null

      val rawSourceUrl = doc.getString("sourceUrl")?.trim().orEmpty()
      val parsedDrive = GoogleDriveVideoHelper.parseGoogleDriveVideoLink(rawSourceUrl)
      val driveFileId = doc.getString("driveFileId")?.trim()?.takeIf { it.isNotEmpty() }
        ?: parsedDrive.driveFileId.orEmpty()
      val resolvedSourceUrl = rawSourceUrl.ifBlank {
        driveFileId.takeIf { it.isNotBlank() }?.let { GoogleDriveVideoHelper.buildNormalizedShareUrl(it) }.orEmpty()
      }

      val statusStr = doc.getString("status")?.trim()?.uppercase()
      val status = when (statusStr) {
        ClinicalSkillStatus.PUBLISHED.name -> ClinicalSkillStatus.PUBLISHED
        ClinicalSkillStatus.DRAFT.name -> ClinicalSkillStatus.DRAFT
        else -> ClinicalSkillStatus.DRAFT
      }

      val verificationStatus = VideoVerificationStatus.fromString(doc.getString("verificationStatus"))

      val createdAtMillis = (doc.get("createdAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
        ?: doc.getLong("createdAt")
        ?: 0L
      val updatedAtMillis = (doc.get("updatedAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")
        ?: doc.getLong("updatedAt")
        ?: createdAtMillis

      ClinicalSkillVideo(
        id = doc.id,
        title = title,
        specialty = specialty.id,
        procedureCategory = procedureCategory,
        procedureName = procedureName,
        description = description,
        learningObjectives = learningObjectives,
        precautions = precautions,
        semesters = semesters,
        sourceType = doc.getString("sourceType")?.trim()?.ifBlank { GoogleDriveVideoHelper.SOURCE_TYPE_GOOGLE_DRIVE }
          ?: GoogleDriveVideoHelper.SOURCE_TYPE_GOOGLE_DRIVE,
        sourceUrl = resolvedSourceUrl,
        driveFileId = driveFileId,
        verificationStatus = verificationStatus,
        status = status,
        createdBy = doc.getString("createdBy").orEmpty(),
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse clinical skill video ${doc.id}: ${e.message}")
      null
    }
  }

  // =========================================================================
  // COMPETITIVE BOOKS MODULE (/competitive_books & /competitive_exam_categories)
  // =========================================================================

  /**
   * Creates a new Competitive Exam Preparation Book in `/competitive_books/{bookId}`.
   * Strictly restricted to verified active ADMIN accounts.
   * Triggers automatic push notification campaign ONLY when created directly as PUBLISHED.
   */
  private fun resolveCompetitiveBookWriteBackend(): FirestoreCompetitiveBookWriteBackend? {
    competitiveBookWriteBackendOverride?.let { return it }
    val fs = cloudFirestore ?: return null
    val auth = cloudAuth
    return object : FirestoreCompetitiveBookWriteBackend {
      override suspend fun setDocument(bookId: String, payload: Map<String, Any>) {
        fs.collection(COLLECTION_COMPETITIVE_BOOKS).document(bookId).set(payload).awaitResult()
      }

      override suspend fun updateDocument(bookId: String, payload: Map<String, Any>) {
        fs.collection(COLLECTION_COMPETITIVE_BOOKS).document(bookId).update(payload).awaitResult()
      }

      override suspend fun fetchServerBook(bookId: String): CompetitiveBook? {
        val snap = fs.collection(COLLECTION_COMPETITIVE_BOOKS).document(bookId)
          .get(Source.SERVER)
          .awaitResult()
        if (!snap.exists()) {
          Log.w(TAG, "Source.SERVER readback missing: /$COLLECTION_COMPETITIVE_BOOKS/$bookId")
          return null
        }
        val parsed = parseCompetitiveBook(snap)
        Log.i(
          TAG,
          "Source.SERVER readback /$COLLECTION_COMPETITIVE_BOOKS/$bookId: " +
            "rawStatus=${snap.get("status")}, rawIsPublished=${snap.get("isPublished")}, " +
            "rawId=${snap.get("id")}, hasCreatedBy=${snap.contains("createdBy")}, " +
            "hasCreatedAt=${snap.contains("createdAt")}, keys=${snap.data?.keys}"
        )
        return parsed
      }

      override suspend fun refreshAuthToken(): Boolean {
        val user = auth?.currentUser ?: return false
        return try {
          withTimeout(competitiveBookWriteVerifyTimeoutMs) {
            user.getIdToken(true).awaitResult()
          }
          true
        } catch (e: Exception) {
          Log.w(TAG, "Auth token refresh attempt failed during competitive book write retry: ${e.message}")
          false
        }
      }
    }
  }

  /**
   * Executes a Competitive Book Firestore write with:
   * - Active FirebaseAuth UID match verification when using the real cloud backend.
   * - Single ID-token refresh retry on `PERMISSION_DENIED` / `UNAUTHENTICATED`.
   * - Bounded `Source.SERVER` confirmation check after timeout so a landed write never reports failure
   *   and an unconfirmed write returns a clear, retryable error instead of raw `TimeoutCancellationException`.
   */
  private sealed interface ServerBookReadOutcome {
    data class Found(val book: CompetitiveBook?) : ServerBookReadOutcome
    data class TimedOut(val cause: TimeoutCancellationException) : ServerBookReadOutcome
    data class Failed(val error: Exception) : ServerBookReadOutcome
  }

  private suspend fun verifyCompetitiveBookOnServerWithRetry(
    backend: FirestoreCompetitiveBookWriteBackend,
    bookId: String,
    actionLabel: String,
    matchesExpectedServerState: (CompetitiveBook) -> Boolean
  ): ServerBookReadOutcome {
    val maxAttempts = competitiveBookVerifyMaxAttempts.coerceAtLeast(1)
    var lastOutcome: ServerBookReadOutcome = ServerBookReadOutcome.Found(null)
    for (attempt in 1..maxAttempts) {
      val outcome = try {
        val fetched = withTimeout(competitiveBookWriteVerifyTimeoutMs) {
          backend.fetchServerBook(bookId)
        }
        ServerBookReadOutcome.Found(fetched)
      } catch (ce: CancellationException) {
        if (ce is TimeoutCancellationException) {
          Log.w(
            TAG,
            "Source.SERVER readback attempt $attempt/$maxAttempts timed out for /$COLLECTION_COMPETITIVE_BOOKS/$bookId ($actionLabel)"
          )
          ServerBookReadOutcome.TimedOut(ce)
        } else {
          throw ce
        }
      } catch (e: Exception) {
        Log.w(
          TAG,
          "Source.SERVER readback attempt $attempt/$maxAttempts failed for /$COLLECTION_COMPETITIVE_BOOKS/$bookId ($actionLabel): ${e.message}"
        )
        ServerBookReadOutcome.Failed(e)
      }
      lastOutcome = outcome
      if (outcome is ServerBookReadOutcome.Found && outcome.book != null && matchesExpectedServerState(outcome.book)) {
        return outcome
      }
      if (attempt < maxAttempts) {
        delay(competitiveBookVerifyRetryDelayMs)
      }
    }
    return lastOutcome
  }

  private suspend fun executeCompetitiveBookCloudWriteSuspend(
    activeAdmin: UserAccount,
    bookId: String,
    actionLabel: String,
    isCreate: Boolean,
    writeOperation: suspend (FirestoreCompetitiveBookWriteBackend) -> Unit,
    matchesExpectedServerState: (CompetitiveBook) -> Boolean,
    describeMismatch: (CompetitiveBook) -> String = { serverBook ->
      "expected status=${fallbackBook.status.name}/isPublished=${fallbackBook.isPublished}, " +
        "got status=${serverBook.status.name}/isPublished=${serverBook.isPublishedFlag}"
    },
    fallbackBook: CompetitiveBook
  ): Result<CompetitiveBook> {
    val usingRealCloud = competitiveBookWriteBackendOverride == null && explicitCloudBackend != false
    val authUid = resolveActiveAuthUid()
    if (usingRealCloud) {
      if (!useCloudBackend) {
        val msg = "Cloud Firestore is unavailable. Cannot $actionLabel /$COLLECTION_COMPETITIVE_BOOKS/$bookId without server confirmation."
        Log.e(TAG, msg)
        return Result.failure(IllegalStateException(msg))
      }
      if (authUid.isNullOrBlank() || authUid != activeAdmin.id) {
        val msg = "Admin authentication session expired. Please sign in again to $actionLabel /$COLLECTION_COMPETITIVE_BOOKS/$bookId."
        Log.w(TAG, "$msg (authUid=$authUid, adminId=${activeAdmin.id})")
        return Result.failure(SecurityException(msg))
      }
    }
    val backend = resolveCompetitiveBookWriteBackend()
      ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable. Cannot $actionLabel /$COLLECTION_COMPETITIVE_BOOKS/$bookId."))

    if (!inFlightCompetitiveBookWriteIds.add(bookId)) {
      val existingCheck = runCatching {
        withTimeout(competitiveBookWriteVerifyTimeoutMs) { backend.fetchServerBook(bookId) }
      }.getOrNull()
      if (existingCheck != null && matchesExpectedServerState(existingCheck)) {
        return Result.success(existingCheck)
      }
      val msg = "A previous operation for /$COLLECTION_COMPETITIVE_BOOKS/$bookId is still waiting for server confirmation. Please wait a moment and tap Refresh before retrying $actionLabel."
      Log.w(TAG, msg)
      return Result.failure(IllegalStateException(msg))
    }

    var tokenRetried = false
    var handedOffToBackground = false
    try {
      while (true) {
        Log.i(
          TAG,
          "Competitive book $actionLabel start: /$COLLECTION_COMPETITIVE_BOOKS/$bookId " +
            "(status=${fallbackBook.status.name}, isPublished=${fallbackBook.isPublished}, uid=${authUid ?: activeAdmin.id})"
        )
        // Run the Firestore write on a non-cancelling scope so a UI wait timeout never cancels or abandons a valid write.
        val writeDeferred = competitiveBookWriteScope.async {
          writeOperation(backend)
        }
        val completedResult = try {
          withTimeoutOrNull(competitiveBookWriteTimeoutMs) {
            try {
              writeDeferred.await()
              Result.success(Unit)
            } catch (ce: CancellationException) {
              throw ce
            } catch (e: Exception) {
              Result.failure(e)
            }
          }
        } catch (ce: CancellationException) {
          // Caller was cancelled; do not cancel the already-dispatched Firestore write.
          handedOffToBackground = true
          writeDeferred.invokeOnCompletion { inFlightCompetitiveBookWriteIds.remove(bookId) }
          throw ce
        }

        if (completedResult == null) {
          // UI wait window expired, but writeDeferred is STILL RUNNING in Firestore SDK. Do NOT cancel it.
          Log.w(
            TAG,
            "Competitive book $actionLabel exceeded ${competitiveBookWriteTimeoutMs}ms wait for /$COLLECTION_COMPETITIVE_BOOKS/$bookId; checking Source.SERVER without cancelling write."
          )
          val serverCheck = verifyCompetitiveBookOnServerWithRetry(
            backend = backend,
            bookId = bookId,
            actionLabel = actionLabel,
            matchesExpectedServerState = matchesExpectedServerState
          )
          if (serverCheck is ServerBookReadOutcome.Found &&
            serverCheck.book != null &&
            matchesExpectedServerState(serverCheck.book)
          ) {
            Log.i(TAG, "Source.SERVER confirmed competitive book $actionLabel for /$COLLECTION_COMPETITIVE_BOOKS/$bookId despite slow write callback.")
            return Result.success(serverCheck.book)
          }

          handedOffToBackground = true
          competitiveBookWriteScope.launch {
            try {
              writeDeferred.await()
              val lateCheck = verifyCompetitiveBookOnServerWithRetry(
                backend = backend,
                bookId = bookId,
                actionLabel = "$actionLabel (delayed)",
                matchesExpectedServerState = matchesExpectedServerState
              )
              if (lateCheck is ServerBookReadOutcome.Found && lateCheck.book != null) {
                hasServerCompetitiveBooksSnapshot = true
                clearConfirmedDeletion(COLLECTION_COMPETITIVE_BOOKS, lateCheck.book.id)
                _competitiveBooks.update { list ->
                  sortCompetitiveBooks(list.filterNot { it.id == lateCheck.book.id } + lateCheck.book)
                }
                Log.i(
                  TAG,
                  "Delayed $actionLabel write for /$COLLECTION_COMPETITIVE_BOOKS/$bookId finished and synced from Source.SERVER " +
                    "(status=${lateCheck.book.status.name}, isPublished=${lateCheck.book.isPublishedFlag})."
                )
              }
            } catch (err: Exception) {
              Log.w(TAG, "Delayed $actionLabel write for /$COLLECTION_COMPETITIVE_BOOKS/$bookId failed after UI timeout: ${err.message}")
            } finally {
              inFlightCompetitiveBookWriteIds.remove(bookId)
            }
          }

          val readbackNote = when (serverCheck) {
            is ServerBookReadOutcome.Found -> if (serverCheck.book == null) {
              "Server does not show the document yet."
            } else {
              "Server currently shows status=${serverCheck.book.status.name}, isPublished=${serverCheck.book.isPublishedFlag}."
            }
            is ServerBookReadOutcome.TimedOut -> "Source.SERVER verification also timed out."
            is ServerBookReadOutcome.Failed -> "Source.SERVER check failed: ${serverCheck.error.message}."
          }
          val msg = "Timed out while trying to $actionLabel /$COLLECTION_COMPETITIVE_BOOKS/$bookId after ${competitiveBookWriteTimeoutMs / 1000}s. The Firestore write is still running and was not cancelled. $readbackNote Tap Refresh before retrying."
          return Result.failure(Exception(msg))
        }

        val writeFailure = completedResult.exceptionOrNull()
        if (writeFailure != null) {
          if (writeFailure is FirebaseFirestoreException) {
            if (isCreate && writeFailure.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
              val existingOnServer = runCatching {
                withTimeout(competitiveBookWriteVerifyTimeoutMs) { backend.fetchServerBook(bookId) }
              }.getOrNull()
              if (existingOnServer != null &&
                existingOnServer.createdBy == activeAdmin.id &&
                matchesExpectedServerState(existingOnServer)
              ) {
                Log.i(
                  TAG,
                  "Create retry found already-committed matching doc /$COLLECTION_COMPETITIVE_BOOKS/$bookId; avoiding duplicate."
                )
                return Result.success(existingOnServer)
              }
            }
            if (isAuthOrPermissionFirestoreError(writeFailure) && !tokenRetried) {
              tokenRetried = true
              if (backend.refreshAuthToken()) {
                Log.i(TAG, "Refreshed Firebase ID token after ${writeFailure.code.name}; retrying competitive book $actionLabel for /$COLLECTION_COMPETITIVE_BOOKS/$bookId")
                continue
              }
            }
            val msg = if (writeFailure.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
              "Unable to $actionLabel competitive book (/$COLLECTION_COMPETITIVE_BOOKS/$bookId): blocked by Firestore Security Rules [PERMISSION_DENIED]. Verify latest rules are deployed and the document has all required fields with valid Timestamp createdAt and unchanged createdBy."
            } else {
              "Cloud Firestore /$COLLECTION_COMPETITIVE_BOOKS/$bookId $actionLabel failed [${writeFailure.code.name}]: ${writeFailure.message}"
            }
            Log.e(TAG, msg, writeFailure)
            return Result.failure(Exception(msg, writeFailure))
          }
          val msg = "Failed to $actionLabel /$COLLECTION_COMPETITIVE_BOOKS/$bookId: ${writeFailure.message ?: "Unknown error"}"
          Log.e(TAG, msg, writeFailure)
          return Result.failure(Exception(msg, writeFailure))
        }

        // Write completed cleanly — now verify actual persisted state on Source.SERVER with bounded retries.
        val verifyOutcome = verifyCompetitiveBookOnServerWithRetry(
          backend = backend,
          bookId = bookId,
          actionLabel = actionLabel,
          matchesExpectedServerState = matchesExpectedServerState
        )
        return when (verifyOutcome) {
          is ServerBookReadOutcome.TimedOut -> {
            val msg = "Write sent for /$COLLECTION_COMPETITIVE_BOOKS/$bookId ($actionLabel), but Source.SERVER confirmation timed out after ${competitiveBookWriteVerifyTimeoutMs / 1000}s. Status is NOT confirmed. Tap Refresh to verify before retrying."
            Log.w(TAG, msg, verifyOutcome.cause)
            Result.failure(Exception(msg, verifyOutcome.cause))
          }
          is ServerBookReadOutcome.Failed -> {
            val err = verifyOutcome.error
            val msg = if (err is FirebaseFirestoreException) {
              "Write sent for /$COLLECTION_COMPETITIVE_BOOKS/$bookId ($actionLabel), but server verification failed [${err.code.name}]: ${err.message}"
            } else {
              "Write sent for /$COLLECTION_COMPETITIVE_BOOKS/$bookId ($actionLabel), but server verification failed: ${err.message ?: "Unknown error"}"
            }
            Log.e(TAG, msg, err)
            Result.failure(Exception(msg, err))
          }
          is ServerBookReadOutcome.Found -> {
            val serverBook = verifyOutcome.book
            if (serverBook == null) {
              val msg = "Server verification failed: /$COLLECTION_COMPETITIVE_BOOKS/$bookId was not found after trying to $actionLabel. Please refresh and check Firestore Security Rules."
              Log.e(TAG, msg)
              Result.failure(IllegalStateException(msg))
            } else if (!matchesExpectedServerState(serverBook)) {
              val msg = "Server verification mismatch for /$COLLECTION_COMPETITIVE_BOOKS/$bookId after $actionLabel: ${describeMismatch(serverBook)}."
              Log.e(TAG, msg)
              Result.failure(IllegalStateException(msg))
            } else {
              Log.i(
                TAG,
                "Competitive book $actionLabel confirmed on server: /$COLLECTION_COMPETITIVE_BOOKS/${serverBook.id} " +
                  "(status=${serverBook.status.name}, isPublished=${serverBook.isPublished})"
              )
              Result.success(serverBook)
            }
          }
        }
      }
    } finally {
      if (!handedOffToBackground) {
        inFlightCompetitiveBookWriteIds.remove(bookId)
      }
    }
  }

  suspend fun createCompetitiveBookSuspend(
    input: CompetitiveBookInput,
    requestedId: String? = null
  ): Result<CompetitiveBook> {
    val activeAdmin = _currentUser.value
    if (activeAdmin == null || activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      Log.w(TAG, "Blocked unauthorized createCompetitiveBookSuspend attempt by non-admin user")
      return Result.failure(SecurityException("Only verified active administrators can create competitive books."))
    }

    CompetitiveBooksCatalog.validateBookInput(input, _competitiveExamCategories.value)
      .onFailure { return Result.failure(it) }

    val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(input.driveUrl.trim())
    val normalizedDriveUrl = if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
      GoogleDriveLinkHelper.buildNormalizedShareUrl(parsedDrive.driveFileId)
    } else {
      CompetitiveBooksCatalog.normalizeHttpsScheme(input.driveUrl.trim())
    }
    val resolvedCoverUrl = CompetitiveBooksCatalog.validateCoverImageUrl(input.coverImageUrl)
      .getOrNull()
      ?.let { CompetitiveBooksCatalog.normalizeHttpsScheme(it) }
    val storedVerification = when (input.verificationStatus) {
      PdfVerificationStatus.ACCESSIBILITY_PENDING,
      PdfVerificationStatus.INVALID_LINK -> PdfVerificationStatus.UNVERIFIED
      else -> input.verificationStatus
    }
    val nowMillis = nowMillisProvider()
    val trimmedTitle = input.title.trim()
    val trimmedAuthor = input.author.trim()
    val trimmedEdition = input.edition.trim()
    val cleanRequestedId = requestedId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanRequestedId == null) {
      val exactDuplicate = _competitiveBooks.value.firstOrNull { existing ->
        existing.title.trim().equals(trimmedTitle, ignoreCase = true) &&
          existing.author.trim().equals(trimmedAuthor, ignoreCase = true) &&
          existing.edition.trim().equals(trimmedEdition, ignoreCase = true) &&
          (
            (!parsedDrive.driveFileId.isNullOrBlank() && existing.resolvedDriveFileId == parsedDrive.driveFileId) ||
              existing.driveUrl.trim().equals(normalizedDriveUrl, ignoreCase = true)
            )
      }
      if (exactDuplicate != null) {
        val msg = "Duplicate book detected: \"${exactDuplicate.title}\" (${exactDuplicate.edition}) already exists (ID: ${exactDuplicate.id}). Edit the existing book instead of creating a duplicate."
        Log.w(TAG, msg)
        return Result.failure(IllegalArgumentException(msg))
      }
    }
    val docId = cleanRequestedId ?: "comp_book_${nowMillis}_${(1000..9999).random()}"
    if (!CompetitiveBooksCatalog.isValidDocumentId(docId)) {
      val msg = "Invalid competitive book document ID \"$docId\". Must be 3-128 letters, digits, hyphens, or underscores."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }

    val normalizedCategoryIds = input.examCategoryIds
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
    val isPublished = input.status == CompetitiveBookStatus.PUBLISHED

    val savedBook = CompetitiveBook(
      id = docId,
      title = trimmedTitle,
      author = trimmedAuthor,
      edition = trimmedEdition,
      publisher = input.publisher.trim(),
      description = input.description.trim(),
      coverImageUrl = resolvedCoverUrl,
      driveUrl = normalizedDriveUrl,
      driveFileId = parsedDrive.driveFileId,
      examCategoryIds = normalizedCategoryIds,
      verificationStatus = storedVerification,
      status = input.status,
      isPublishedFlag = isPublished,
      createdAtMillis = nowMillis,
      updatedAtMillis = nowMillis,
      createdBy = activeAdmin.id,
      updatedBy = activeAdmin.id
    )

    if (competitiveBookWriteBackendOverride != null || explicitCloudBackend != false) {
      val payload = buildCompetitiveBookPayload(savedBook, isCreate = true, adminUid = activeAdmin.id)
      val writeResult = executeCompetitiveBookCloudWriteSuspend(
        activeAdmin = activeAdmin,
        bookId = docId,
        actionLabel = if (isPublished) "publish" else "save",
        isCreate = true,
        writeOperation = { backend -> backend.setDocument(docId, payload) },
        matchesExpectedServerState = { serverBook ->
          serverBook.id == docId &&
            serverBook.status == savedBook.status &&
            serverBook.isPublishedFlag == savedBook.isPublished &&
            serverBook.isPublished == savedBook.isPublished &&
            serverBook.title == savedBook.title
        },
        fallbackBook = savedBook
      )
      return writeResult.onSuccess { confirmed ->
        hasServerCompetitiveBooksSnapshot = true
        clearConfirmedDeletion(COLLECTION_COMPETITIVE_BOOKS, confirmed.id)
        _competitiveBooks.update { list ->
          sortCompetitiveBooks(list.filterNot { it.id == confirmed.id } + confirmed)
        }
        if (confirmed.isPublished) {
          enqueueCompetitiveBookPublishedNotification(confirmed, wasAlreadyPublished = false)
        }
      }
    }

    clearConfirmedDeletion(COLLECTION_COMPETITIVE_BOOKS, savedBook.id)
    _competitiveBooks.update { list ->
      sortCompetitiveBooks(list.filterNot { it.id == savedBook.id } + savedBook)
    }
    _competitiveBooksError.value = null
    if (savedBook.isPublished) {
      enqueueCompetitiveBookPublishedNotification(savedBook, wasAlreadyPublished = false)
    }
    return Result.success(savedBook)
  }

  /**
   * Updates an existing Competitive Book in `/competitive_books/{bookId}`.
   * Preserves immutable `createdAt` / `createdBy`.
   * Triggers automatic push notification ONLY on a first transition from DRAFT -> PUBLISHED,
   * never on draft saves or ordinary metadata edits of already-published books.
   */
  suspend fun updateCompetitiveBookSuspend(
    bookId: String,
    input: CompetitiveBookInput
  ): Result<CompetitiveBook> {
    val activeAdmin = _currentUser.value
    if (activeAdmin == null || activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      Log.w(TAG, "Blocked unauthorized updateCompetitiveBookSuspend attempt by non-admin user")
      return Result.failure(SecurityException("Only verified active administrators can edit competitive books."))
    }
    val cleanBookId = bookId.trim()
    if (!CompetitiveBooksCatalog.isValidDocumentId(cleanBookId)) {
      val msg = "Cannot edit competitive book with invalid Firestore document ID \"$cleanBookId\". Firestore rules allow only letters, digits, hyphens, and underscores (3-128 chars)."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }
    val existing = _competitiveBooks.value.find { it.id == cleanBookId }
      ?: return Result.failure(IllegalArgumentException("Competitive book not found (ID: $cleanBookId). Refresh the list and try again."))

    CompetitiveBooksCatalog.validateBookInput(input, _competitiveExamCategories.value)
      .onFailure { return Result.failure(it) }

    val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(input.driveUrl.trim())
    val normalizedDriveUrl = if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
      GoogleDriveLinkHelper.buildNormalizedShareUrl(parsedDrive.driveFileId)
    } else {
      CompetitiveBooksCatalog.normalizeHttpsScheme(input.driveUrl.trim())
    }
    val resolvedCoverUrl = CompetitiveBooksCatalog.validateCoverImageUrl(input.coverImageUrl)
      .getOrNull()
      ?.let { CompetitiveBooksCatalog.normalizeHttpsScheme(it) }
    val storedVerification = when (input.verificationStatus) {
      PdfVerificationStatus.ACCESSIBILITY_PENDING,
      PdfVerificationStatus.INVALID_LINK -> PdfVerificationStatus.UNVERIFIED
      else -> input.verificationStatus
    }
    val nowMillis = nowMillisProvider()
    val normalizedCategoryIds = input.examCategoryIds
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
    val isPublished = input.status == CompetitiveBookStatus.PUBLISHED
    val wasAlreadyPublished = existing.isPublished

    val updatedBook = existing.copy(
      title = input.title.trim(),
      author = input.author.trim(),
      edition = input.edition.trim(),
      publisher = input.publisher.trim(),
      description = input.description.trim(),
      coverImageUrl = resolvedCoverUrl,
      driveUrl = normalizedDriveUrl,
      driveFileId = parsedDrive.driveFileId,
      examCategoryIds = normalizedCategoryIds,
      verificationStatus = storedVerification,
      status = input.status,
      isPublishedFlag = isPublished,
      updatedAtMillis = nowMillis,
      updatedBy = activeAdmin.id
    )

    if (competitiveBookWriteBackendOverride != null || explicitCloudBackend != false) {
      val payload = buildCompetitiveBookPayload(updatedBook, isCreate = false, adminUid = activeAdmin.id)
      val expectedMismatches: (CompetitiveBook) -> List<String> = { serverBook ->
        buildList {
          if (serverBook.id != cleanBookId) add("id(${serverBook.id}!=$cleanBookId)")
          if (serverBook.status != updatedBook.status) add("status(${serverBook.status.name}!=${updatedBook.status.name})")
          if (serverBook.isPublishedFlag != updatedBook.isPublished) add("isPublished(${serverBook.isPublishedFlag}!=${updatedBook.isPublished})")
          if (serverBook.title != updatedBook.title) add("title")
          if (serverBook.author != updatedBook.author) add("author")
          if (serverBook.edition != updatedBook.edition) add("edition")
          if (serverBook.publisher != updatedBook.publisher) add("publisher")
          if (serverBook.description != updatedBook.description) add("description")
          if (serverBook.coverImageUrl != updatedBook.coverImageUrl) add("coverImageUrl")
          if (serverBook.driveUrl != updatedBook.driveUrl) add("driveUrl")
          if (serverBook.driveFileId != updatedBook.driveFileId) add("driveFileId")
          if (serverBook.examCategoryIds.distinct() != updatedBook.examCategoryIds.distinct()) add("examCategoryIds")
          if (serverBook.verificationStatus != updatedBook.verificationStatus) add("verificationStatus")
          if (existing.createdBy.isNotBlank() && serverBook.createdBy.isNotBlank() && serverBook.createdBy != existing.createdBy) {
            add("createdBy")
          }
        }
      }
      val writeResult = executeCompetitiveBookCloudWriteSuspend(
        activeAdmin = activeAdmin,
        bookId = cleanBookId,
        actionLabel = if (!wasAlreadyPublished && isPublished) "publish" else "update",
        isCreate = false,
        writeOperation = { backend -> backend.updateDocument(cleanBookId, payload) },
        matchesExpectedServerState = { serverBook -> expectedMismatches(serverBook).isEmpty() },
        describeMismatch = { serverBook ->
          "mismatched fields [${expectedMismatches(serverBook).joinToString(", ")}]"
        },
        fallbackBook = updatedBook
      )
      return writeResult.onSuccess { confirmed ->
        hasServerCompetitiveBooksSnapshot = true
        clearConfirmedDeletion(COLLECTION_COMPETITIVE_BOOKS, confirmed.id)
        _competitiveBooks.update { list ->
          sortCompetitiveBooks(list.filterNot { it.id == confirmed.id } + confirmed)
        }
        if (!wasAlreadyPublished && confirmed.isPublished) {
          enqueueCompetitiveBookPublishedNotification(confirmed, wasAlreadyPublished = false)
        }
      }
    }

    clearConfirmedDeletion(COLLECTION_COMPETITIVE_BOOKS, updatedBook.id)
    _competitiveBooks.update { list ->
      sortCompetitiveBooks(list.filterNot { it.id == updatedBook.id } + updatedBook)
    }
    _competitiveBooksError.value = null
    if (!wasAlreadyPublished && updatedBook.isPublished) {
      enqueueCompetitiveBookPublishedNotification(updatedBook, wasAlreadyPublished = false)
    }
    return Result.success(updatedBook)
  }

  /**
   * Publishes or unpublishes an existing Competitive Book.
   * Triggers automatic notification ONLY on first publish (`DRAFT -> PUBLISHED`), with
   * deterministic campaign ID deduplication preventing duplicate campaigns if unpublished & republished.
   */
  private fun normalizeCompetitiveBookForStatusChange(
    existing: CompetitiveBook,
    newStatus: CompetitiveBookStatus,
    adminUid: String,
    nowMillis: Long
  ): Result<CompetitiveBook> {
    val actionLabel = if (newStatus == CompetitiveBookStatus.PUBLISHED) "publish" else "move to draft"
    val title = existing.title.trim()
    if (title.length < 3 || title.length > 250) {
      return Result.failure(
        IllegalArgumentException("Cannot $actionLabel this book because its title is missing or must be 3-250 characters. Tap Edit to fix it.")
      )
    }
    val author = existing.author.trim()
    if (author.length < 2 || author.length > 200) {
      return Result.failure(
        IllegalArgumentException("Cannot $actionLabel this book because its author is missing or must be 2-200 characters. Tap Edit to fix it.")
      )
    }
    val edition = existing.edition.trim()
    if (edition.isEmpty() || edition.length > 100) {
      return Result.failure(
        IllegalArgumentException("Cannot $actionLabel this book because its edition is missing (max 100 characters). Tap Edit to fix it.")
      )
    }
    val publisher = existing.publisher.trim().take(200)
    val description = existing.description.trim().take(3000)
    val normalizedCategoryIds = existing.examCategoryIds
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
      .take(12)
    if (normalizedCategoryIds.isEmpty()) {
      return Result.failure(
        IllegalArgumentException("Cannot $actionLabel this book because it has no exam category selected. Tap Edit to assign a category.")
      )
    }

    val rawCover = existing.coverImageUrl?.trim().orEmpty()
    val normalizedCover = if (rawCover.isEmpty()) {
      null
    } else {
      val httpsFixed = if (rawCover.startsWith("HTTPS://", ignoreCase = true)) {
        "https://" + rawCover.substring(8)
      } else {
        rawCover
      }
      if (!Regex("^https://[^\\s]+$").matches(httpsFixed) || httpsFixed.length > 2000) {
        return Result.failure(
          IllegalArgumentException("Cannot $actionLabel this book because its cover image URL is invalid. Tap Edit to update or clear it.")
        )
      }
      httpsFixed
    }

    val rawDriveUrl = existing.driveUrl.trim()
    val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(rawDriveUrl)
    val candidateDriveFileId = existing.driveFileId?.trim()?.takeIf { it.isNotEmpty() }
      ?: parsedDrive.driveFileId
    val normalizedDriveFileId = candidateDriveFileId
      ?.takeIf { Regex("^[A-Za-z0-9_-]{10,128}$").matches(it) }
    val normalizedDriveUrlRaw = if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
      GoogleDriveLinkHelper.buildNormalizedShareUrl(parsedDrive.driveFileId)
    } else if (rawDriveUrl.isNotEmpty()) {
      rawDriveUrl
    } else {
      normalizedDriveFileId?.let { GoogleDriveLinkHelper.buildNormalizedShareUrl(it) }.orEmpty()
    }
    val normalizedDriveUrl = if (normalizedDriveUrlRaw.startsWith("HTTPS://", ignoreCase = true)) {
      "https://" + normalizedDriveUrlRaw.substring(8)
    } else {
      normalizedDriveUrlRaw
    }
    if (!Regex("^https://[^\\s]+$").matches(normalizedDriveUrl) || normalizedDriveUrl.length > 2000) {
      return Result.failure(
        IllegalArgumentException("Cannot $actionLabel this book because its PDF link is missing or not a valid HTTPS URL. Tap Edit to fix it.")
      )
    }

    val normalizedVerification = when (existing.verificationStatus) {
      PdfVerificationStatus.ACCESSIBILITY_PENDING,
      PdfVerificationStatus.INVALID_LINK -> PdfVerificationStatus.UNVERIFIED
      else -> existing.verificationStatus
    }
    val isPublished = newStatus == CompetitiveBookStatus.PUBLISHED

    return Result.success(
      existing.copy(
        title = title,
        author = author,
        edition = edition,
        publisher = publisher,
        description = description,
        coverImageUrl = normalizedCover,
        driveUrl = normalizedDriveUrl,
        driveFileId = normalizedDriveFileId,
        examCategoryIds = normalizedCategoryIds,
        verificationStatus = normalizedVerification,
        status = newStatus,
        isPublishedFlag = isPublished,
        updatedAtMillis = nowMillis,
        updatedBy = adminUid
      )
    )
  }

  suspend fun setCompetitiveBookStatusSuspend(
    bookId: String,
    newStatus: CompetitiveBookStatus
  ): Result<CompetitiveBook> {
    val activeAdmin = _currentUser.value
    if (activeAdmin == null || activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      return Result.failure(SecurityException("Only verified active administrators can publish or unpublish competitive books."))
    }
    val cleanBookId = bookId.trim()
    if (!CompetitiveBooksCatalog.isValidDocumentId(cleanBookId)) {
      val msg = "Cannot update status for competitive book with invalid Firestore document ID \"$cleanBookId\". Firestore rules allow only letters, digits, hyphens, and underscores (3-128 chars)."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }
    val existing = _competitiveBooks.value.find { it.id == cleanBookId }
      ?: return Result.failure(IllegalArgumentException("Competitive book not found (ID: $cleanBookId). Refresh the list and try again."))

    val wasAlreadyPublished = existing.isPublished
    val isPublished = newStatus == CompetitiveBookStatus.PUBLISHED
    val updated = normalizeCompetitiveBookForStatusChange(
      existing = existing,
      newStatus = newStatus,
      adminUid = activeAdmin.id,
      nowMillis = nowMillisProvider()
    ).getOrElse { return Result.failure(it) }

    if (competitiveBookWriteBackendOverride != null || explicitCloudBackend != false) {
      // Firestore update rules validate the entire 17-field document schema.
      // Send the full 15 mutable fields while omitting immutable createdBy/createdAt so Firestore preserves them.
      val payload = buildCompetitiveBookPayload(updated, isCreate = false, adminUid = activeAdmin.id)
      val writeResult = executeCompetitiveBookCloudWriteSuspend(
        activeAdmin = activeAdmin,
        bookId = cleanBookId,
        actionLabel = if (isPublished) "publish" else "unpublish",
        isCreate = false,
        writeOperation = { backend -> backend.updateDocument(cleanBookId, payload) },
        matchesExpectedServerState = { serverBook ->
          serverBook.id == cleanBookId &&
            serverBook.status == newStatus &&
            serverBook.isPublishedFlag == isPublished &&
            serverBook.isPublished == isPublished
        },
        describeMismatch = { serverBook ->
          "expected id=$cleanBookId/status=${newStatus.name}/isPublished=$isPublished, " +
            "got id=${serverBook.id}/status=${serverBook.status.name}/isPublished=${serverBook.isPublishedFlag}"
        },
        fallbackBook = updated
      )
      return writeResult.onSuccess { confirmed ->
        hasServerCompetitiveBooksSnapshot = true
        clearConfirmedDeletion(COLLECTION_COMPETITIVE_BOOKS, confirmed.id)
        _competitiveBooks.update { list ->
          sortCompetitiveBooks(list.filterNot { it.id == confirmed.id } + confirmed)
        }
        if (!wasAlreadyPublished && confirmed.isPublished) {
          enqueueCompetitiveBookPublishedNotification(confirmed, wasAlreadyPublished = false)
        }
      }
    }

    clearConfirmedDeletion(COLLECTION_COMPETITIVE_BOOKS, updated.id)
    _competitiveBooks.update { list ->
      sortCompetitiveBooks(list.filterNot { it.id == updated.id } + updated)
    }
    if (!wasAlreadyPublished && updated.isPublished) {
      enqueueCompetitiveBookPublishedNotification(updated, wasAlreadyPublished = false)
    }
    return Result.success(updated)
  }

  /**
   * Permanently deletes a Competitive Book from `/competitive_books/{bookId}`.
   * Strictly restricted to verified active ADMIN accounts.
   * Original Google Drive files are never modified or deleted.
   */
  suspend fun deleteCompetitiveBookSuspend(bookId: String): Result<Unit> {
    val cleanId = bookId.trim()
    if (!CompetitiveBooksCatalog.isValidDocumentId(cleanId)) {
      val msg = "Cannot delete competitive book with invalid Firestore document ID \"$cleanId\". Remove it directly from Firebase Console (/$COLLECTION_COMPETITIVE_BOOKS)."
      Log.e(TAG, msg)
      return Result.failure(IllegalArgumentException(msg))
    }
    return deleteFirestoreResourceSuspend(
      collection = COLLECTION_COMPETITIVE_BOOKS,
      docId = cleanId,
      resourceLabel = "competitive book",
      verifyDeletionOnServer = true,
      onConfirmedLocalState = {
        _competitiveBooks.update { list -> list.filterNot { it.id == cleanId } }
      },
      onBackgroundServerRefresh = { refreshCompetitiveBooksSuspend() }
    )
  }

  /**
   * Creates or updates a Competitive Exam Category in `/competitive_exam_categories/{categoryId}`.
   * Enables admins to add or edit exam categories dynamically without requiring an APK update.
   */
  suspend fun saveCompetitiveExamCategorySuspend(
    name: String,
    shortLabel: String = "",
    description: String = "",
    sortOrder: Int = 50,
    isActive: Boolean = true,
    existingId: String? = null
  ): Result<CompetitiveExamCategory> {
    val activeAdmin = _currentUser.value
    if (activeAdmin == null || activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      return Result.failure(SecurityException("Only verified active administrators can manage competitive exam categories."))
    }
    val cleanName = name.trim()
    if (cleanName.length < 2 || cleanName.length > 100) {
      return Result.failure(IllegalArgumentException("Exam category name must be between 2 and 100 characters."))
    }
    val cleanShort = shortLabel.trim().ifBlank { cleanName.take(28) }.take(40)
    val cleanDesc = description.trim().take(300)
    val catId = existingId?.trim()?.takeIf { it.isNotEmpty() }
      ?: CompetitiveBooksCatalog.sanitizeCategoryId(cleanName)
    val existing = _competitiveExamCategories.value.find { it.id == catId }
    val nowMillis = nowMillisProvider()

    val savedCategory = CompetitiveExamCategory(
      id = catId,
      name = cleanName,
      shortLabel = cleanShort,
      description = cleanDesc,
      sortOrder = sortOrder.coerceIn(1, 999),
      isDefault = existing?.isDefault ?: CompetitiveBooksCatalog.defaultCategories.any { it.id == catId },
      isActive = isActive,
      createdBy = existing?.createdBy?.ifBlank { activeAdmin.id } ?: activeAdmin.id,
      createdAtMillis = existing?.createdAtMillis?.takeIf { it > 0L } ?: nowMillis,
      updatedAtMillis = nowMillis
    )

    if (useCloudBackend) {
      val fs = cloudFirestore ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable."))
      return try {
        val docRef = fs.collection(COLLECTION_COMPETITIVE_EXAM_CATEGORIES).document(catId)
        val payload = hashMapOf<String, Any>(
          "id" to savedCategory.id,
          "name" to savedCategory.name,
          "shortLabel" to savedCategory.shortLabel,
          "description" to savedCategory.description,
          "sortOrder" to savedCategory.sortOrder,
          "isDefault" to savedCategory.isDefault,
          "isActive" to savedCategory.isActive,
          "createdBy" to savedCategory.createdBy,
          "updatedBy" to activeAdmin.id,
          "updatedAt" to FieldValue.serverTimestamp()
        )
        if (existing == null || existing.createdAtMillis <= 0L) {
          payload["createdAt"] = FieldValue.serverTimestamp()
        }
        withTimeout(competitiveBookWriteTimeoutMs) { docRef.set(payload, com.google.firebase.firestore.SetOptions.merge()).awaitResult() }
        _competitiveExamCategories.update { current ->
          CompetitiveBooksCatalog.mergeCategories(current.filterNot { it.id == savedCategory.id } + savedCategory)
        }
        Result.success(savedCategory)
      } catch (ce: CancellationException) {
        if (ce is TimeoutCancellationException) {
          val msg = "Timed out saving /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES/$catId after ${competitiveBookWriteTimeoutMs / 1000}s. Tap Refresh to verify before retrying."
          Log.w(TAG, msg, ce)
          return Result.failure(Exception(msg, ce))
        }
        throw ce
      } catch (fse: com.google.firebase.firestore.FirebaseFirestoreException) {
        val msg = if (fse.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
          "Category save blocked by Firestore Security Rules on /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES [PERMISSION_DENIED]."
        } else {
          "Cloud Firestore /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES write failed [${fse.code.name}]: ${fse.message}"
        }
        Log.e(TAG, msg, fse)
        Result.failure(Exception(msg, fse))
      } catch (e: Exception) {
        val msg = "Failed saving /$COLLECTION_COMPETITIVE_EXAM_CATEGORIES/$catId: ${e.message ?: "Unknown error"}"
        Log.e(TAG, msg, e)
        Result.failure(Exception(msg, e))
      }
    }

    _competitiveExamCategories.update { current ->
      CompetitiveBooksCatalog.mergeCategories(current.filterNot { it.id == savedCategory.id } + savedCategory)
    }
    return Result.success(savedCategory)
  }

  suspend fun deleteCompetitiveExamCategorySuspend(categoryId: String): Result<Unit> {
    val activeAdmin = _currentUser.value
    if (activeAdmin == null || activeAdmin.role != UserRole.ADMIN || !activeAdmin.isActive) {
      return Result.failure(SecurityException("Only verified active administrators can delete competitive exam categories."))
    }
    val cleanId = categoryId.trim()
    if (CompetitiveBooksCatalog.defaultCategories.any { it.id == cleanId }) {
      return Result.failure(IllegalArgumentException("Default competitive exam categories cannot be deleted. You can disable them instead."))
    }
    return deleteFirestoreResourceSuspend(
      collection = COLLECTION_COMPETITIVE_EXAM_CATEGORIES,
      docId = cleanId,
      resourceLabel = "exam category",
      onConfirmedLocalState = {
        _competitiveExamCategories.update { current ->
          CompetitiveBooksCatalog.mergeCategories(current.filterNot { it.id == cleanId })
        }
      },
      onBackgroundServerRefresh = { refreshCompetitiveExamCategoriesSuspend() }
    )
  }

  private fun enqueueCompetitiveBookPublishedNotification(
    book: CompetitiveBook,
    wasAlreadyPublished: Boolean
  ) {
    if (!book.isPublished || wasAlreadyPublished) return
    val categoryNames = CompetitiveBooksCatalog.resolveCategoryNames(
      book.examCategoryIds,
      _competitiveExamCategories.value
    )
    enqueueAutoNotification(
      campaignId = com.example.data.notifications.NotificationEventIds.forCompetitiveBookPublication(book.id),
      category = com.example.data.notifications.NotificationCategory.NEW_BOOK,
      contentId = book.id,
      contentTitle = book.title
    ) {
      pushNotifications.emitCompetitiveBookPublishedCampaignSuspend(
        book = book,
        wasAlreadyPublished = false,
        categoryNames = categoryNames
      )
    }
  }

  private fun buildCompetitiveBookPayload(
    book: CompetitiveBook,
    isCreate: Boolean,
    adminUid: String
  ): HashMap<String, Any> {
    val payload = hashMapOf<String, Any>(
      "id" to book.id,
      "title" to book.title,
      "author" to book.author,
      "edition" to book.edition,
      "publisher" to book.publisher,
      "description" to book.description,
      "coverImageUrl" to (book.coverImageUrl ?: ""),
      "driveUrl" to book.driveUrl,
      "driveFileId" to (book.driveFileId ?: ""),
      "examCategoryIds" to book.examCategoryIds,
      "verificationStatus" to book.verificationStatus.name,
      "status" to book.status.name,
      "isPublished" to book.isPublished,
      "updatedBy" to adminUid,
      "updatedAt" to FieldValue.serverTimestamp()
    )
    if (isCreate) {
      payload["createdBy"] = adminUid
      payload["createdAt"] = FieldValue.serverTimestamp()
    }
    return payload
  }

  fun parseCompetitiveBook(doc: DocumentSnapshot): CompetitiveBook? {
    return try {
      val title = doc.getString("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val author = doc.getString("author")?.trim().orEmpty()
      val edition = doc.getString("edition")?.trim().orEmpty()
      val publisher = doc.getString("publisher")?.trim().orEmpty()
      val description = doc.getString("description")?.trim().orEmpty()
      val rawCover = doc.getString("coverImageUrl")?.trim()?.takeIf { it.isNotEmpty() }
      val rawDriveUrl = doc.getString("driveUrl")?.trim().orEmpty()
      val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(rawDriveUrl)
      val driveFileId = doc.getString("driveFileId")?.trim()?.takeIf { it.isNotEmpty() }
        ?: parsedDrive.driveFileId
      val resolvedDriveUrl = rawDriveUrl.ifBlank {
        driveFileId?.let { fileId -> GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId) }.orEmpty()
      }

      val rawCategories = doc.get("examCategoryIds") as? List<*>
      val examCategoryIds = rawCategories
        ?.mapNotNull { (it as? String)?.trim()?.takeIf { id -> id.isNotEmpty() } }
        ?.distinct()
        ?: emptyList()

      val status = CompetitiveBookStatus.fromString(doc.getString("status"))
      val isPublishedField = doc.getBoolean("isPublished")
      val isPublishedFlag = isPublishedField == true
      val verificationStatus = PdfVerificationStatus.fromString(doc.getString("verificationStatus"))

      val createdAtMillis = (doc.get("createdAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
        ?: doc.getLong("createdAt")
        ?: 0L
      val updatedAtMillis = (doc.get("updatedAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")
        ?: doc.getLong("updatedAt")
        ?: createdAtMillis

      CompetitiveBook(
        id = doc.id,
        title = title,
        author = author,
        edition = edition,
        publisher = publisher,
        description = description,
        coverImageUrl = rawCover,
        driveUrl = resolvedDriveUrl,
        driveFileId = driveFileId,
        examCategoryIds = examCategoryIds,
        verificationStatus = verificationStatus,
        status = status,
        isPublishedFlag = isPublishedFlag,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        createdBy = doc.getString("createdBy").orEmpty(),
        updatedBy = doc.getString("updatedBy").orEmpty()
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse competitive book ${doc.id}: ${e.message}")
      null
    }
  }

  fun parseCompetitiveExamCategory(doc: DocumentSnapshot): CompetitiveExamCategory? {
    return try {
      val name = doc.getString("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val shortLabel = doc.getString("shortLabel")?.trim()?.ifBlank { name } ?: name
      val description = doc.getString("description")?.trim().orEmpty()
      val sortOrder = (doc.getLong("sortOrder") ?: 100L).toInt()
      val isDefault = doc.getBoolean("isDefault") ?: false
      val isActive = doc.getBoolean("isActive") ?: true
      val createdAtMillis = (doc.get("createdAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("createdAtMillis")
        ?: 0L
      val updatedAtMillis = (doc.get("updatedAt") as? com.google.firebase.Timestamp)?.toDate()?.time
        ?: doc.getLong("updatedAtMillis")
        ?: createdAtMillis

      CompetitiveExamCategory(
        id = doc.id,
        name = name,
        shortLabel = shortLabel,
        description = description,
        sortOrder = sortOrder,
        isDefault = isDefault,
        isActive = isActive,
        createdBy = doc.getString("createdBy").orEmpty(),
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to parse competitive exam category ${doc.id}: ${e.message}")
      null
    }
  }
}
