package com.example.data.notifications

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.data.FirebaseConfig
import com.example.data.awaitResult
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/**
 * Schedules and cancels durable background continuation for multi-batch push campaigns
 * when the Phase 2B Cloudflare Worker returns `hasMore: true` or HTTP 202 `PROCESSING`.
 *
 * NOTE: WorkManager provides best-effort OS-managed execution subject to Android Doze,
 * OEM background restrictions, network availability, and an active signed-in Administrator
 * Firebase Auth session. It does NOT guarantee immediate execution or admin-independent
 * background delivery.
 */
interface CampaignContinuationScheduler {
  fun scheduleContinuation(
    campaignId: String,
    initialDelayMs: Long = 0L,
    replaceExisting: Boolean = false
  )

  fun scheduleContinuation(
    campaignId: String,
    initialDelayMs: Long = 0L,
    replaceExisting: Boolean = false,
    allowFirstAttemptRecovery: Boolean
  ) {
    scheduleContinuation(campaignId, initialDelayMs, replaceExisting)
  }

  fun cancelContinuation(campaignId: String)
}

object NoOpCampaignContinuationScheduler : CampaignContinuationScheduler {
  override fun scheduleContinuation(
    campaignId: String,
    initialDelayMs: Long,
    replaceExisting: Boolean
  ) = Unit

  override fun scheduleContinuation(
    campaignId: String,
    initialDelayMs: Long,
    replaceExisting: Boolean,
    allowFirstAttemptRecovery: Boolean
  ) = Unit

  override fun cancelContinuation(campaignId: String) = Unit
}

class WorkManagerCampaignContinuationScheduler(
  private val contextProvider: () -> Context? = { FirebaseConfig.getApplicationContext() }
) : CampaignContinuationScheduler {

  companion object {
    private const val TAG = "CampaignContSched"
    const val WORK_TAG = "nursing_push_campaign_continuation"
    private val CAMPAIGN_ID_REGEX = Regex("^[a-zA-Z0-9_-]{3,128}$")

    fun uniqueWorkName(campaignId: String): String =
      "push_campaign_continuation_${campaignId.trim()}"

    fun campaignTag(campaignId: String): String =
      "campaign_${campaignId.trim()}"
  }

  override fun scheduleContinuation(
    campaignId: String,
    initialDelayMs: Long,
    replaceExisting: Boolean
  ) {
    scheduleContinuation(
      campaignId = campaignId,
      initialDelayMs = initialDelayMs,
      replaceExisting = replaceExisting,
      allowFirstAttemptRecovery = false
    )
  }

  override fun scheduleContinuation(
    campaignId: String,
    initialDelayMs: Long,
    replaceExisting: Boolean,
    allowFirstAttemptRecovery: Boolean
  ) {
    val cleanId = campaignId.trim()
    if (!CAMPAIGN_ID_REGEX.matches(cleanId)) {
      Log.w(TAG, "Skipped scheduling continuation for invalid campaignId.")
      return
    }
    val context = contextProvider()?.applicationContext ?: run {
      Log.w(TAG, "Deferred WorkManager continuation for $cleanId: applicationContext unavailable.")
      return
    }

    runCatching {
      val workManager = WorkManager.getInstance(context)
      val constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()
      val requestBuilder = OneTimeWorkRequestBuilder<CampaignContinuationWorker>()
        .setConstraints(constraints)
        .setInputData(
          workDataOf(
            CampaignContinuationWorker.KEY_CAMPAIGN_ID to cleanId,
            CampaignContinuationWorker.KEY_ALLOW_FIRST_ATTEMPT_RECOVERY to allowFirstAttemptRecovery
          )
        )
        .setBackoffCriteria(
          BackoffPolicy.EXPONENTIAL,
          CampaignContinuationWorker.WORK_BACKOFF_DELAY_MS,
          TimeUnit.MILLISECONDS
        )
        .addTag(WORK_TAG)
        .addTag(campaignTag(cleanId))

      if (initialDelayMs > 0L) {
        requestBuilder.setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
      }

      val policy = if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
      workManager.enqueueUniqueWork(uniqueWorkName(cleanId), policy, requestBuilder.build())
      Log.i(
        TAG,
        "Enqueued WorkManager continuation for $cleanId " +
          "(policy=${policy.name}, delayMs=$initialDelayMs, firstAttemptRecovery=$allowFirstAttemptRecovery)"
      )
    }.onFailure { err ->
      Log.w(TAG, "Unable to enqueue WorkManager continuation for $cleanId: ${err.message}")
    }
  }

  override fun cancelContinuation(campaignId: String) {
    val cleanId = campaignId.trim()
    if (cleanId.isEmpty()) return
    val context = contextProvider()?.applicationContext ?: return
    runCatching {
      WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(cleanId))
    }.onFailure { err ->
      Log.w(TAG, "Unable to cancel WorkManager continuation for $cleanId: ${err.message}")
    }
  }
}

internal data class ContinuationCampaignSnapshot(
  val id: String,
  val status: NotificationCampaignStatus,
  val hasMoreRecipients: Boolean,
  val updatedAtMillis: Long,
  val attemptCount: Int = 0,
  val batchCount: Int = 0,
  val deliveryOutcome: String? = null
)

internal sealed class ContinuationAuthState {
  data class Authorized(val uid: String, val token: String) : ContinuationAuthState()
  data object SignedOutOrExpired : ContinuationAuthState()
  data object NotActiveAdmin : ContinuationAuthState()
  data class TransientError(val message: String) : ContinuationAuthState()
}

internal interface CampaignContinuationBackend {
  suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean): ContinuationAuthState
  suspend fun fetchCampaignFromServer(campaignId: String): ContinuationCampaignSnapshot?
  suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot): Boolean
  fun isEndpointConfigured(): Boolean
}

internal class FirebaseCampaignContinuationBackend(
  private val context: Context
) : CampaignContinuationBackend {

  override fun isEndpointConfigured(): Boolean = FirebaseConfig.isPushNotificationDispatchConfigured()

  override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean): ContinuationAuthState {
    if (!FirebaseConfig.initialize(context)) {
      return ContinuationAuthState.TransientError("Firebase initialization unavailable.")
    }
    val auth = FirebaseConfig.auth
      ?: return ContinuationAuthState.TransientError("FirebaseAuth instance unavailable.")
    val fs = FirebaseConfig.firestore
      ?: return ContinuationAuthState.TransientError("Cloud Firestore instance unavailable.")

    val user = auth.currentUser ?: return ContinuationAuthState.SignedOutOrExpired

    // Verify active ADMIN role against Cloud Firestore SERVER before issuing Worker dispatches.
    val userSnap = try {
      withTimeout(10_000L) {
        fs.collection("users").document(user.uid).get(Source.SERVER).awaitResult()
      }
    } catch (fse: FirebaseFirestoreException) {
      return when (fse.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED -> ContinuationAuthState.NotActiveAdmin
        FirebaseFirestoreException.Code.UNAUTHENTICATED -> ContinuationAuthState.SignedOutOrExpired
        else -> ContinuationAuthState.TransientError("Firestore user role check failed [${fse.code.name}].")
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      return ContinuationAuthState.TransientError(e.message ?: "Unable to verify Admin profile.")
    }

    if (!userSnap.exists()) {
      return ContinuationAuthState.NotActiveAdmin
    }
    val role = userSnap.getString("role")?.trim()?.uppercase()
    val isActive = userSnap.getBoolean("isActive") ?: false
    if (role != "ADMIN" || !isActive) {
      return ContinuationAuthState.NotActiveAdmin
    }

    val token = try {
      withTimeout(10_000L) {
        user.getIdToken(forceRefresh).awaitResult()?.token
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      val msg = e.message.orEmpty()
      return if (msg.contains("network", ignoreCase = true) || msg.contains("timeout", ignoreCase = true)) {
        ContinuationAuthState.TransientError("Network error refreshing Admin Firebase ID token.")
      } else {
        ContinuationAuthState.SignedOutOrExpired
      }
    }

    return if (token.isNullOrBlank()) {
      ContinuationAuthState.SignedOutOrExpired
    } else {
      ContinuationAuthState.Authorized(uid = user.uid, token = token)
    }
  }

  override suspend fun fetchCampaignFromServer(campaignId: String): ContinuationCampaignSnapshot? {
    val fs = FirebaseConfig.firestore ?: return null
    val doc = withTimeout(10_000L) {
      fs.collection(PushNotificationRepository.COLLECTION_CAMPAIGNS)
        .document(campaignId)
        .get(Source.SERVER)
        .awaitResult()
    }
    if (!doc.exists()) return null
    val rawUpdatedAt = doc.get("updatedAt")
    val updatedAtMillis = when (rawUpdatedAt) {
      is Timestamp -> rawUpdatedAt.toDate().time
      is Number -> rawUpdatedAt.toLong()
      else -> System.currentTimeMillis()
    }
    return ContinuationCampaignSnapshot(
      id = doc.id,
      status = NotificationCampaignStatus.fromKey(doc.getString("status")),
      hasMoreRecipients = doc.getBoolean("hasMoreRecipients") ?: false,
      updatedAtMillis = updatedAtMillis,
      attemptCount = (doc.getLong("attemptCount") ?: 0L).toInt(),
      batchCount = (doc.getLong("batchCount") ?: 0L).toInt(),
      deliveryOutcome = doc.getString("deliveryOutcome")
    )
  }

  override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot): Boolean {
    val fs = FirebaseConfig.firestore ?: return false
    val needsReset = campaign.status == NotificationCampaignStatus.FAILED ||
      campaign.status == NotificationCampaignStatus.PARTIAL_FAILURE ||
      campaign.status == NotificationCampaignStatus.BACKEND_NOT_CONFIGURED
    if (!needsReset) return true

    withTimeout(10_000L) {
      fs.collection(PushNotificationRepository.COLLECTION_CAMPAIGNS)
        .document(campaign.id)
        .update(
          mapOf(
            "status" to NotificationCampaignStatus.QUEUED.key,
            "updatedAt" to FieldValue.serverTimestamp()
          )
        )
        .awaitResult()
    }
    return true
  }
}

/**
 * WorkManager [CoroutineWorker] that durably resumes interrupted multi-batch push campaigns
 * across navigation unmounts, process kills, temporary network loss, and device reboots
 * whenever an active verified Administrator session is present.
 */
class CampaignContinuationWorker(
  appContext: Context,
  workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

  companion object {
    private const val TAG = "CampaignContWorker"
    const val KEY_CAMPAIGN_ID = "campaign_id"
    const val KEY_ALLOW_FIRST_ATTEMPT_RECOVERY = "allow_first_attempt_recovery"
    const val KEY_ERROR = "error"
    const val KEY_FINAL_STATUS = "final_status"
    const val KEY_BATCHES_EXECUTED = "batches_executed"

    const val WORK_BACKOFF_DELAY_MS = 15_000L
    const val MAX_WORK_RUN_ATTEMPTS = 6
    const val MAX_WORKER_BATCHES_PER_RUN = 25
    const val MAX_HTTP_202_POLLS_PER_RUN = 4
    const val INTER_BATCH_DELAY_MS = 250L
    private val CAMPAIGN_ID_REGEX = Regex("^[a-zA-Z0-9_-]{3,128}$")
    private val TERMINAL_NON_RETRYABLE_OUTCOMES = setOf(
      "NO_ELIGIBLE_RECIPIENTS",
      "NO_ACTIVE_TOKENS"
    )
    private val PERMANENT_NON_RETRYABLE_HTTP_CODES = setOf(400, 401, 403, 404, 405, 409, 422)

    @VisibleForTesting
    internal var backendFactoryOverride: ((Context) -> CampaignContinuationBackend)? = null

    @VisibleForTesting
    internal var dispatcherFactoryOverride: (() -> PushNotificationDispatcher)? = null

    @VisibleForTesting
    internal var delayOverride: (suspend (Long) -> Unit)? = null

    @VisibleForTesting
    internal var nowMillisProviderOverride: (() -> Long)? = null

    @VisibleForTesting
    internal fun resetTestHooks() {
      backendFactoryOverride = null
      dispatcherFactoryOverride = null
      delayOverride = null
      nowMillisProviderOverride = null
    }
  }

  override suspend fun doWork(): Result {
    val campaignId = inputData.getString(KEY_CAMPAIGN_ID)?.trim().orEmpty()
    if (!CAMPAIGN_ID_REGEX.matches(campaignId)) {
      return Result.failure(workDataOf(KEY_ERROR to "Missing or invalid campaignId."))
    }

    if (runAttemptCount >= MAX_WORK_RUN_ATTEMPTS) {
      Log.w(TAG, "Campaign $campaignId reached max WorkManager continuation attempts ($MAX_WORK_RUN_ATTEMPTS).")
      return Result.failure(
        workDataOf(KEY_ERROR to "Exceeded maximum background continuation retry attempts.")
      )
    }

    val backend = backendFactoryOverride?.invoke(applicationContext)
      ?: FirebaseCampaignContinuationBackend(applicationContext)
    if (!backend.isEndpointConfigured()) {
      return Result.failure(
        workDataOf(KEY_ERROR to "Push notification Worker endpoint is not configured.")
      )
    }

    val dispatcher = dispatcherFactoryOverride?.invoke() ?: HttpPushNotificationDispatcher()
    val delayFn: suspend (Long) -> Unit = delayOverride ?: { ms -> delay(ms) }
    val nowProvider: () -> Long = nowMillisProviderOverride ?: { System.currentTimeMillis() }

    val initialAuth = backend.verifyActiveAdminAndGetToken(forceRefresh = false)
    var currentToken = when (initialAuth) {
      is ContinuationAuthState.Authorized -> initialAuth.token
      is ContinuationAuthState.SignedOutOrExpired -> {
        Log.w(TAG, "Stopping continuation for $campaignId: Admin Firebase Auth session unavailable/expired.")
        return Result.failure(
          workDataOf(KEY_ERROR to "Administrator session signed out or expired; sign in to resume.")
        )
      }
      is ContinuationAuthState.NotActiveAdmin -> {
        Log.w(TAG, "Aborting continuation for $campaignId: active verified Admin authorization missing.")
        return Result.failure(
          workDataOf(KEY_ERROR to "Active verified Administrator authorization required.")
        )
      }
      is ContinuationAuthState.TransientError -> {
        Log.w(TAG, "Deferring continuation for $campaignId due to transient auth verification error: ${initialAuth.message}")
        return Result.retry()
      }
    }

    val remoteCampaign = try {
      backend.fetchCampaignFromServer(campaignId)
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      Log.w(TAG, "Transient Firestore read error fetching $campaignId: ${e.message}")
      return Result.retry()
    }

    if (remoteCampaign == null) {
      Log.w(TAG, "Stopping continuation: campaign $campaignId no longer exists on server.")
      return Result.failure(workDataOf(KEY_ERROR to "Campaign $campaignId not found on server."))
    }

    if (remoteCampaign.status == NotificationCampaignStatus.DELETING) {
      Log.i(TAG, "Stopping continuation: campaign $campaignId is DELETING.")
      return Result.failure(
        workDataOf(
          KEY_FINAL_STATUS to NotificationCampaignStatus.DELETING.key,
          KEY_ERROR to "Campaign $campaignId is being deleted."
        )
      )
    }

    if (remoteCampaign.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
      return Result.success(
        workDataOf(
          KEY_FINAL_STATUS to NotificationCampaignStatus.ACCEPTED_BY_FCM.key,
          KEY_BATCHES_EXECUTED to 0
        )
      )
    }

    val allowFirstAttemptRecovery = inputData.getBoolean(KEY_ALLOW_FIRST_ATTEMPT_RECOVERY, false)

    if (!remoteCampaign.hasMoreRecipients &&
      (remoteCampaign.status == NotificationCampaignStatus.FAILED ||
        remoteCampaign.status == NotificationCampaignStatus.PARTIAL_FAILURE)
    ) {
      val isTerminalOutcome = remoteCampaign.deliveryOutcome in TERMINAL_NON_RETRYABLE_OUTCOMES
      if (!allowFirstAttemptRecovery || isTerminalOutcome) {
        // Already completed on server with no pending continuation cursor or terminal non-retryable outcome.
        return Result.success(
          workDataOf(
            KEY_FINAL_STATUS to remoteCampaign.status.key,
            KEY_BATCHES_EXECUTED to 0
          )
        )
      }
      Log.i(
        TAG,
        "Resuming newly failed automatic first-attempt campaign $campaignId " +
          "(status=${remoteCampaign.status.key}, outcome=${remoteCampaign.deliveryOutcome})."
      )
    }

    if (remoteCampaign.status == NotificationCampaignStatus.PROCESSING) {
      val elapsedMs = (nowProvider() - remoteCampaign.updatedAtMillis).coerceAtLeast(0L)
      if (elapsedMs < PushNotificationRepository.PROCESSING_STALE_MS) {
        Log.i(TAG, "Campaign $campaignId is actively PROCESSING on server (${elapsedMs / 1000}s < 90s); backing off via WorkManager retry.")
        return Result.retry()
      }
      Log.w(TAG, "Campaign $campaignId is stale PROCESSING (${elapsedMs / 1000}s >= 90s); resuming via Worker recovery.")
    } else {
      val resetOk = try {
        backend.resetRetryableCampaignToQueuedIfNeeded(remoteCampaign)
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        Log.w(TAG, "Unable to reset campaign $campaignId to QUEUED before continuation: ${e.message}")
        return Result.retry()
      }
      if (!resetOk) {
        return Result.retry()
      }
    }

    var batchesExecuted = 0
    var consecutive202Polls = 0
    var consecutiveMidBatchFailures = 0

    for (step in 0 until MAX_WORKER_BATCHES_PER_RUN) {
      if (isStopped) {
        return Result.retry()
      }

      if (step > 0) {
        when (val stepAuth = backend.verifyActiveAdminAndGetToken(forceRefresh = false)) {
          is ContinuationAuthState.Authorized -> currentToken = stepAuth.token
          is ContinuationAuthState.SignedOutOrExpired -> {
            return Result.failure(
              workDataOf(KEY_ERROR to "Administrator session signed out or expired mid-continuation.")
            )
          }
          is ContinuationAuthState.NotActiveAdmin -> {
            return Result.failure(
              workDataOf(KEY_ERROR to "Active verified Administrator authorization revoked mid-continuation.")
            )
          }
          is ContinuationAuthState.TransientError -> return Result.retry()
        }
      }

      val useRetryFlag = remoteCampaign.attemptCount > 0 || remoteCampaign.batchCount > 0 || step > 0
      var dispatchResult = dispatcher.dispatchCampaign(
        campaignId = campaignId,
        firebaseIdToken = currentToken,
        isRetry = useRetryFlag
      )

      if (dispatchResult is PushCampaignDispatchResult.Failed && dispatchResult.httpStatusCode == 401) {
        when (val refreshed = backend.verifyActiveAdminAndGetToken(forceRefresh = true)) {
          is ContinuationAuthState.Authorized -> {
            if (refreshed.token != currentToken) {
              currentToken = refreshed.token
              dispatchResult = dispatcher.dispatchCampaign(
                campaignId = campaignId,
                firebaseIdToken = currentToken,
                isRetry = useRetryFlag
              )
            }
          }
          is ContinuationAuthState.SignedOutOrExpired -> {
            return Result.failure(
              workDataOf(KEY_ERROR to "Firebase Admin ID token expired and could not be refreshed.")
            )
          }
          is ContinuationAuthState.NotActiveAdmin -> {
            return Result.failure(
              workDataOf(KEY_ERROR to "Active verified Administrator authorization denied.")
            )
          }
          is ContinuationAuthState.TransientError -> return Result.retry()
        }
      }

      when (dispatchResult) {
        is PushCampaignDispatchResult.NotConfigured -> {
          return Result.failure(workDataOf(KEY_ERROR to dispatchResult.reason))
        }
        is PushCampaignDispatchResult.Failed -> {
          val code = dispatchResult.httpStatusCode
          if (code in PERMANENT_NON_RETRYABLE_HTTP_CODES || !dispatchResult.retryable) {
            return Result.failure(workDataOf(KEY_ERROR to dispatchResult.errorMessage))
          }
          return Result.retry()
        }
        is PushCampaignDispatchResult.Processed -> {
          batchesExecuted++
          if (dispatchResult.isActiveProcessingDeduplicated) {
            consecutive202Polls++
            if (consecutive202Polls >= MAX_HTTP_202_POLLS_PER_RUN) {
              Log.i(TAG, "Campaign $campaignId still PROCESSING after $consecutive202Polls polls; deferring via WorkManager retry.")
              return Result.retry()
            }
            val waitMs = 1_000L shl (consecutive202Polls - 1).coerceAtMost(3)
            delayFn(waitMs)
            continue
          }

          consecutive202Polls = 0

          if (dispatchResult.hasMore) {
            if (dispatchResult.isCleanBatchPause) {
              consecutiveMidBatchFailures = 0
              delayFn(INTER_BATCH_DELAY_MS)
              continue
            } else {
              consecutiveMidBatchFailures++
              if (consecutiveMidBatchFailures >= 2) {
                return Result.retry()
              }
              delayFn(1_000L * consecutiveMidBatchFailures)
              continue
            }
          }

          // Completed final batch (hasMore == false and not PROCESSING)
          return Result.success(
            workDataOf(
              KEY_FINAL_STATUS to dispatchResult.status.key,
              KEY_BATCHES_EXECUTED to batchesExecuted
            )
          )
        }
      }
    }

    // More than MAX_WORKER_BATCHES_PER_RUN batches remained; ask WorkManager to resume with bounded attempt budget.
    return Result.retry()
  }
}
