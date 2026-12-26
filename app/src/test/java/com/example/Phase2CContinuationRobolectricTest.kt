package com.example

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration as WorkConfiguration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.example.data.NursingRepository
import com.example.data.model.Book
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.CampaignContinuationBackend
import com.example.data.notifications.CampaignContinuationScheduler
import com.example.data.notifications.CampaignContinuationWorker
import com.example.data.notifications.ContinuationAuthState
import com.example.data.notifications.ContinuationCampaignSnapshot
import com.example.data.notifications.HttpPushNotificationDispatcher
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationEventIds
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.data.notifications.PushNotificationRepository
import com.example.data.notifications.WorkManagerCampaignContinuationScheduler
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Phase2CContinuationRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var appContext: Context
  private val adminUser = TestFixtures.testAdmin

  @Before
  fun setUp() {
    appContext = ApplicationProvider.getApplicationContext()
    val workConfig = WorkConfiguration.Builder()
      .setMinimumLoggingLevel(Log.DEBUG)
      .setExecutor(SynchronousExecutor())
      .build()
    WorkManagerTestInitHelper.initializeTestWorkManager(appContext, workConfig)
    CampaignContinuationWorker.resetTestHooks()
  }

  @After
  fun tearDown() {
    CampaignContinuationWorker.resetTestHooks()
  }

  private fun build75Recipients(): List<UserAccount> {
    return (1..75).map { idx ->
      UserAccount(
        id = "recipient_$idx",
        fullName = "Student $idx",
        email = "student$idx@nursing.org",
        role = if (idx % 10 == 0) UserRole.TEACHER else UserRole.STUDENT,
        course = "B.Sc. Nursing",
        semesterOrYear = ((idx - 1) % 8) + 1,
        institution = "Nursing Institute",
        isActive = true
      )
    }
  }

  private class RecordingScheduler(
    private val delegate: CampaignContinuationScheduler? = null
  ) : CampaignContinuationScheduler {
    data class ScheduleCall(val campaignId: String, val initialDelayMs: Long, val replaceExisting: Boolean)
    val scheduleCalls = CopyOnWriteArrayList<ScheduleCall>()
    val cancelCalls = CopyOnWriteArrayList<String>()

    override fun scheduleContinuation(campaignId: String, initialDelayMs: Long, replaceExisting: Boolean) {
      scheduleCalls += ScheduleCall(campaignId, initialDelayMs, replaceExisting)
      delegate?.scheduleContinuation(campaignId, initialDelayMs, replaceExisting)
    }

    override fun cancelContinuation(campaignId: String) {
      cancelCalls += campaignId
      delegate?.cancelContinuation(campaignId)
    }
  }

  @Test
  fun `single batch hasMore false completes in one request and cancels continuation`() = runTest {
    val scheduler = RecordingScheduler()
    val retryFlags = mutableListOf<Boolean>()
    var httpCode = 200
    var responseJson = """
      {
        "ok": true,
        "completed": true,
        "hasMore": false,
        "deduplicated": false,
        "campaignId": "single_batch_1",
        "status": "ACCEPTED_BY_FCM",
        "deliveryOutcome": "ACCEPTED_BY_FCM",
        "targetUserCount": 12,
        "inboxWrittenCount": 12,
        "fcmAcceptedCount": 12,
        "fcmFailedCount": 0,
        "invalidTokensCleanedCount": 0,
        "batchCount": 1,
        "message": "Accepted by FCM for 12 device token(s)."
      }
    """.trimIndent()

    val mockClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val req = chain.request()
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(httpCode)
          .message("OK")
          .body(responseJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
          .build()
      }
      .build()

    val httpDispatcher = HttpPushNotificationDispatcher(
      endpointUrlProvider = { "https://worker.example.com/dispatch-campaign" },
      client = mockClient
    )
    val spyDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        retryFlags += isRetry
        return httpDispatcher.dispatchCampaign(campaignId, firebaseIdToken, isRetry)
      }
    }

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = spyDispatcher,
      currentUserProvider = { adminUser },
      allUsersProvider = { build75Recipients().take(12) },
      continuationScheduler = scheduler,
      continuationDelayProvider = {}
    )

    val result = repo.createManualCampaignSuspend(
      title = "Single Batch Notice",
      body = "Sent cleanly in one batch.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )

    assertTrue(result.isSuccess)
    val campaign = result.getOrThrow()
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, campaign.status)
    assertFalse(campaign.hasMoreRecipients)
    assertEquals(1, campaign.batchCount)
    assertEquals("ACCEPTED_BY_FCM", campaign.deliveryOutcome)
    assertEquals(listOf(false), retryFlags)
    assertTrue(scheduler.scheduleCalls.isEmpty())
    assertEquals(listOf(campaign.id), scheduler.cancelCalls)
  }

  @Test
  fun `75 recipients across 5 Worker batches continue automatically with retry true and zero duplicates`() = runTest {
    val recipients = build75Recipients()
    val wmScheduler = WorkManagerCampaignContinuationScheduler(contextProvider = { appContext })
    val scheduler = RecordingScheduler(wmScheduler)
    val recordedRequests = mutableListOf<Pair<String, Boolean>>()
    val recordedDelays = mutableListOf<Long>()

    val responseQueue = ArrayDeque<String>().apply {
      // 4 budget-paused batches (15 recipients per batch) + final batch 5 (all 75 complete)
      addLast("""{"ok":true,"completed":false,"hasMore":true,"deduplicated":false,"status":"QUEUED","deliveryOutcome":"BATCH_CONTINUATION_REQUIRED","targetUserCount":15,"inboxWrittenCount":15,"fcmAcceptedCount":15,"fcmFailedCount":0,"invalidTokensCleanedCount":0,"batchCount":1,"nextCursor":{"pageToken":"p2","lastProcessedUid":"recipient_15"},"message":"Batch 1 paused within budget."}""")
      addLast("""{"ok":true,"completed":false,"hasMore":true,"deduplicated":false,"status":"QUEUED","deliveryOutcome":"BATCH_CONTINUATION_REQUIRED","targetUserCount":30,"inboxWrittenCount":30,"fcmAcceptedCount":30,"fcmFailedCount":0,"invalidTokensCleanedCount":0,"batchCount":2,"nextCursor":{"pageToken":"p3","lastProcessedUid":"recipient_30"},"message":"Batch 2 paused within budget."}""")
      addLast("""{"ok":true,"completed":false,"hasMore":true,"deduplicated":false,"status":"QUEUED","deliveryOutcome":"BATCH_CONTINUATION_REQUIRED","targetUserCount":45,"inboxWrittenCount":45,"fcmAcceptedCount":45,"fcmFailedCount":0,"invalidTokensCleanedCount":0,"batchCount":3,"nextCursor":{"pageToken":"p4","lastProcessedUid":"recipient_45"},"message":"Batch 3 paused within budget."}""")
      addLast("""{"ok":true,"completed":false,"hasMore":true,"deduplicated":false,"status":"QUEUED","deliveryOutcome":"BATCH_CONTINUATION_REQUIRED","targetUserCount":60,"inboxWrittenCount":60,"fcmAcceptedCount":60,"fcmFailedCount":0,"invalidTokensCleanedCount":0,"batchCount":4,"nextCursor":{"pageToken":"p5","lastProcessedUid":"recipient_60"},"message":"Batch 4 paused within budget."}""")
      addLast("""{"ok":true,"completed":true,"hasMore":false,"deduplicated":false,"status":"ACCEPTED_BY_FCM","deliveryOutcome":"ACCEPTED_BY_FCM","targetUserCount":75,"inboxWrittenCount":75,"fcmAcceptedCount":75,"fcmFailedCount":0,"invalidTokensCleanedCount":0,"batchCount":5,"nextCursor":null,"message":"Accepted by FCM for 75 device token(s)."}""")
    }

    val mockClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val req = chain.request()
        val rawJson = responseQueue.removeFirst()
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .body(rawJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
          .build()
      }
      .build()
    val httpDispatcher = HttpPushNotificationDispatcher(
      endpointUrlProvider = { "https://worker.example.com/dispatch-campaign" },
      client = mockClient
    )
    val recordingDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        recordedRequests += campaignId to isRetry
        return httpDispatcher.dispatchCampaign(campaignId, firebaseIdToken, isRetry)
      }
    }

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = recordingDispatcher,
      currentUserProvider = { adminUser },
      allUsersProvider = { recipients },
      continuationScheduler = scheduler,
      continuationDelayProvider = { ms -> recordedDelays += ms }
    )

    val book = Book(
      id = "book_75_recipients",
      title = "Community Health Nursing Vol 2",
      author = "Dr. Sharma",
      edition = "3rd Ed",
      categoryId = "cat_chn",
      categoryName = "Community Health",
      semesters = listOf(1, 2, 3, 4, 5, 6, 7, 8),
      description = "Large cohort release",
      publisher = "INC",
      year = "2026",
      pages = 480,
      isbn = "978-1-23-456789-0"
    )
    val outcome = repo.emitBookPublishedCampaignSuspend(book)
    assertTrue(outcome.isSuccess)
    val finalCampaign = outcome.getOrNull()
    assertNotNull(finalCampaign)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, finalCampaign!!.status)
    assertFalse(finalCampaign.hasMoreRecipients)
    assertEquals(5, finalCampaign.batchCount)
    assertEquals(75, finalCampaign.targetUserCount)
    assertEquals(75, finalCampaign.fcmAcceptedCount)
    assertEquals(1, repo.campaigns.value.size)

    // Batch 1 used retry=false; batches 2..5 used retry=true with identical campaignId
    assertEquals(5, recordedRequests.size)
    assertFalse(recordedRequests[0].second)
    assertTrue(recordedRequests.drop(1).all { it.first == finalCampaign.id && it.second })
    assertEquals(4, recordedDelays.size)

    // Backup WorkManager job was scheduled during continuation and cancelled on final completion
    assertEquals(1, scheduler.scheduleCalls.size)
    assertTrue(scheduler.cancelCalls.contains(finalCampaign.id))
    val wmInfos = WorkManager.getInstance(appContext)
      .getWorkInfosForUniqueWork(WorkManagerCampaignContinuationScheduler.uniqueWorkName(finalCampaign.id))
      .get()
    assertTrue(wmInfos.all { it.state == WorkInfo.State.CANCELLED || it.state == WorkInfo.State.SUCCEEDED })
  }

  @Test
  fun `HTTP 202 PROCESSING is never treated as completed and hands off to WorkManager when capped`() = runTest {
    val scheduler = RecordingScheduler()
    val backoffDelays = mutableListOf<Long>()
    var callCount = 0

    val mockClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        callCount++
        val req = chain.request()
        // Even if a buggy response omitted completed, HttpPushNotificationDispatcher MUST mark HTTP 202 incomplete.
        val json = """
          {
            "ok": true,
            "deduplicated": true,
            "hasMore": true,
            "status": "PROCESSING",
            "deliveryOutcome": "PROCESSING",
            "batchCount": 1,
            "message": "Campaign is currently being processed."
          }
        """.trimIndent()
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(202)
          .message("Accepted")
          .body(json.toResponseBody("application/json; charset=utf-8".toMediaType()))
          .build()
      }
      .build()

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = HttpPushNotificationDispatcher(
        endpointUrlProvider = { "https://worker.example.com/dispatch-campaign" },
        client = mockClient
      ),
      currentUserProvider = { adminUser },
      allUsersProvider = { build75Recipients().take(5) },
      continuationScheduler = scheduler,
      continuationDelayProvider = { ms -> backoffDelays += ms },
      maxHttp202Polls = 3
    )

    val result = repo.createManualCampaignSuspend(
      title = "Lock Contention Announcement",
      body = "Testing HTTP 202 behavior",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )

    assertTrue(result.isSuccess)
    val campaign = result.getOrThrow()
    // CRITICAL: NEVER ACCEPTED_BY_FCM on HTTP 202!
    assertEquals(NotificationCampaignStatus.PROCESSING, campaign.status)
    assertTrue(campaign.hasMoreRecipients)
    assertEquals(3, callCount)
    // Exponential backoffs between poll 1->2 and 2->3
    assertEquals(listOf(1000L, 2000L), backoffDelays)
    // Scheduled durable WorkManager handoff with replaceExisting=true after exhausting 202 polls
    assertTrue(scheduler.scheduleCalls.any { it.campaignId == campaign.id && it.replaceExisting })
    assertTrue(scheduler.cancelCalls.isEmpty())
  }

  @Test
  fun `mid-continuation network failure schedules constrained WorkManager job and CampaignContinuationWorker completes remaining batches`() = runBlocking {
    val wmScheduler = WorkManagerCampaignContinuationScheduler(contextProvider = { appContext })
    val scheduler = RecordingScheduler(wmScheduler)
    var callNum = 0

    val repoDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        callNum++
        return if (callNum == 1) {
          PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.QUEUED,
            targetUserCount = 30,
            inboxWrittenCount = 30,
            fcmAcceptedCount = 30,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            hasMore = true,
            completed = false,
            deliveryOutcome = "BATCH_CONTINUATION_REQUIRED",
            batchCount = 1
          )
        } else {
          PushCampaignDispatchResult.Failed(
            errorMessage = "SocketTimeoutException during batch 2",
            retryable = true,
            httpStatusCode = 504
          )
        }
      }
    }

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = repoDispatcher,
      currentUserProvider = { adminUser },
      allUsersProvider = { build75Recipients() },
      continuationScheduler = scheduler,
      continuationDelayProvider = {},
      maxMidContinuationNetworkRetries = 1
    )

    val result = repo.createManualCampaignSuspend(
      title = "Interrupted Multi-Batch",
      body = "Batch 2 drops offline",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(result.isSuccess)
    val interrupted = result.getOrThrow()
    assertEquals(NotificationCampaignStatus.FAILED, interrupted.status)
    assertTrue(interrupted.hasMoreRecipients)
    assertEquals(1, interrupted.batchCount)
    assertEquals(3, callNum) // Batch 1 + batch 2 + 1 mid-continuation retry

    // Verify WorkManager unique work scheduled with CONNECTED network constraint
    val uniqueName = WorkManagerCampaignContinuationScheduler.uniqueWorkName(interrupted.id)
    val workInfos = WorkManager.getInstance(appContext).getWorkInfosForUniqueWork(uniqueName).get()
    assertEquals(1, workInfos.size)
    val info = workInfos.first()
    assertEquals(WorkInfo.State.ENQUEUED, info.state)
    assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
    assertTrue(info.tags.contains(WorkManagerCampaignContinuationScheduler.WORK_TAG))

    // Now simulate process restart / network recovery via CampaignContinuationWorker
    var workerCalls = 0
    val workerCampaignState = ContinuationCampaignSnapshot(
      id = interrupted.id,
      status = NotificationCampaignStatus.QUEUED,
      hasMoreRecipients = true,
      updatedAtMillis = System.currentTimeMillis(),
      attemptCount = 1,
      batchCount = 1
    )
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "fresh-admin-token")
        override suspend fun fetchCampaignFromServer(campaignId: String) = workerCampaignState
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot) = true
      }
    }
    CampaignContinuationWorker.delayOverride = {}
    CampaignContinuationWorker.dispatcherFactoryOverride = {
      object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          workerCalls++
          assertEquals("fresh-admin-token", firebaseIdToken)
          assertTrue(isRetry)
          return if (workerCalls == 1) {
            PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.QUEUED,
              targetUserCount = 60,
              inboxWrittenCount = 60,
              fcmAcceptedCount = 60,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              hasMore = true,
              completed = false,
              deliveryOutcome = "BATCH_CONTINUATION_REQUIRED",
              batchCount = 2
            )
          } else {
            PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 75,
              inboxWrittenCount = 75,
              fcmAcceptedCount = 75,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              hasMore = false,
              completed = true,
              deliveryOutcome = "ACCEPTED_BY_FCM",
              batchCount = 3
            )
          }
        }
      }
    }

    val worker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(workDataOf(CampaignContinuationWorker.KEY_CAMPAIGN_ID to interrupted.id))
      .build()
    val workResult = worker.doWork()
    assertEquals(
      ListenableWorker.Result.success(
        workDataOf(
          CampaignContinuationWorker.KEY_FINAL_STATUS to NotificationCampaignStatus.ACCEPTED_BY_FCM.key,
          CampaignContinuationWorker.KEY_BATCHES_EXECUTED to 2
        )
      ),
      workResult
    )
    assertEquals(2, workerCalls)
  }

  @Test
  fun `navigating back and unmounting AdminScreen during multi-batch continuation completes all batches on notificationScope`() = runBlocking {
    val batch1Started = CompletableDeferred<String>()
    val releaseBatch1 = CompletableDeferred<Unit>()
    val executedBatches = AtomicInteger(0)

    val multiBatchDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        val batch = executedBatches.incrementAndGet()
        if (batch == 1) {
          batch1Started.complete(campaignId)
          releaseBatch1.await()
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.QUEUED,
            targetUserCount = 25,
            inboxWrittenCount = 25,
            fcmAcceptedCount = 25,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            hasMore = true,
            completed = false,
            deliveryOutcome = "BATCH_CONTINUATION_REQUIRED",
            batchCount = 1
          )
        }
        return if (batch == 2) {
          delay(20)
          PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.QUEUED,
            targetUserCount = 50,
            inboxWrittenCount = 50,
            fcmAcceptedCount = 50,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            hasMore = true,
            completed = false,
            deliveryOutcome = "BATCH_CONTINUATION_REQUIRED",
            batchCount = 2
          )
        } else {
          PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 75,
            inboxWrittenCount = 75,
            fcmAcceptedCount = 75,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            hasMore = false,
            completed = true,
            deliveryOutcome = "ACCEPTED_BY_FCM",
            batchCount = 3
          )
        }
      }
    }

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser) + build75Recipients(),
      pushNotificationDispatcher = multiBatchDispatcher,
      pushContinuationDelayProvider = {}
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    val showAdmin = mutableStateOf(true)
    composeTestRule.setContent {
      MyApplicationTheme {
        if (showAdmin.value) {
          AdminScreen(viewModel = viewModel, onBackClick = { showAdmin.value = false })
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_add_book").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_book_title_input")
      .performTextInput("Large Cohort Critical Care")
    composeTestRule.onNodeWithTag("admin_add_book_form_list")
      .performScrollToNode(hasTestTag("admin_drive_link_input"))
    composeTestRule.onNodeWithTag("admin_drive_link_input")
      .performTextInput("https://drive.google.com/file/d/1Phase2CMultiBatchFile99/view?usp=sharing")
    composeTestRule.onNodeWithTag("admin_add_book_form_list")
      .performScrollToNode(hasTestTag("admin_save_book_button"))
    composeTestRule.onNodeWithTag("admin_save_book_button").performClick()

    val campaignId = batch1Started.await()
    composeTestRule.onNodeWithTag("admin_back_button").performClick()
    composeTestRule.waitForIdle()
    assertFalse(showAdmin.value)

    // Unblock batch 1 after AdminScreen is disposed -> all 3 batches complete automatically!
    releaseBatch1.complete(Unit)
    repo.awaitPendingAutoNotifications()

    assertEquals(3, executedBatches.get())
    val campaign = repo.pushNotifications.campaigns.value.firstOrNull { it.id == campaignId }
    assertNotNull(campaign)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, campaign?.status)
    assertEquals(3, campaign?.batchCount)
    assertFalse(campaign?.hasMoreRecipients ?: true)
    assertEquals(1, repo.books.value.count { it.title == "Large Cohort Critical Care" })
  }

  @Test
  fun `CampaignContinuationWorker respects server reconciliation active lock deduplication and auth abort`() = runBlocking {
    val nowMs = 500_000L
    CampaignContinuationWorker.nowMillisProviderOverride = { nowMs }
    CampaignContinuationWorker.delayOverride = {}

    // 1. Server already ACCEPTED_BY_FCM (e.g. finished before reboot) -> 0 Worker dispatches
    var calls = 0
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "tok")
        override suspend fun fetchCampaignFromServer(campaignId: String) =
          ContinuationCampaignSnapshot(
            id = campaignId,
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            hasMoreRecipients = false,
            updatedAtMillis = nowMs - 10_000L,
            batchCount = 4
          )
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot) = true
      }
    }
    CampaignContinuationWorker.dispatcherFactoryOverride = {
      object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(campaignId: String, firebaseIdToken: String?, isRetry: Boolean): PushCampaignDispatchResult {
          calls++
          return PushCampaignDispatchResult.Failed("Should not run")
        }
      }
    }
    val doneWorker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(workDataOf(CampaignContinuationWorker.KEY_CAMPAIGN_ID to "camp_done"))
      .build()
    assertEquals(
      ListenableWorker.Result.success(
        workDataOf(
          CampaignContinuationWorker.KEY_FINAL_STATUS to NotificationCampaignStatus.ACCEPTED_BY_FCM.key,
          CampaignContinuationWorker.KEY_BATCHES_EXECUTED to 0
        )
      ),
      doneWorker.doWork()
    )
    assertEquals(0, calls)

    // 2. Active PROCESSING (< 90s) -> returns Result.retry() without calling Worker
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "tok")
        override suspend fun fetchCampaignFromServer(campaignId: String) =
          ContinuationCampaignSnapshot(
            id = campaignId,
            status = NotificationCampaignStatus.PROCESSING,
            hasMoreRecipients = true,
            updatedAtMillis = nowMs - 20_000L
          )
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot) = true
      }
    }
    val activeWorker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(workDataOf(CampaignContinuationWorker.KEY_CAMPAIGN_ID to "camp_active"))
      .build()
    assertEquals(ListenableWorker.Result.retry(), activeWorker.doWork())
    assertEquals(0, calls)

    // 3. Signed out / NotActiveAdmin -> Result.failure() immediately without calling Worker
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.NotActiveAdmin
        override suspend fun fetchCampaignFromServer(campaignId: String) = null
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot) = true
      }
    }
    val unauthWorker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(workDataOf(CampaignContinuationWorker.KEY_CAMPAIGN_ID to "camp_unauth"))
      .build()
    assertTrue(unauthWorker.doWork() is ListenableWorker.Result.Failure)
    assertEquals(0, calls)

    // 4. Stale PROCESSING (>= 90s) -> recovers cleanly without touching Firestore retry reset
    var resetCalled = false
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "tok")
        override suspend fun fetchCampaignFromServer(campaignId: String) =
          ContinuationCampaignSnapshot(
            id = campaignId,
            status = NotificationCampaignStatus.PROCESSING,
            hasMoreRecipients = true,
            updatedAtMillis = nowMs - 95_000L,
            attemptCount = 1,
            batchCount = 1
          )
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot): Boolean {
          resetCalled = true
          return true
        }
      }
    }
    CampaignContinuationWorker.dispatcherFactoryOverride = {
      object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(campaignId: String, firebaseIdToken: String?, isRetry: Boolean): PushCampaignDispatchResult {
          calls++
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 10,
            inboxWrittenCount = 10,
            fcmAcceptedCount = 10,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            hasMore = false,
            completed = true,
            batchCount = 2
          )
        }
      }
    }
    val staleWorker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(workDataOf(CampaignContinuationWorker.KEY_CAMPAIGN_ID to "camp_stale"))
      .build()
    val staleRes = staleWorker.doWork()
    assertTrue(staleRes is ListenableWorker.Result.Success)
    assertFalse(resetCalled)
    assertEquals(1, calls)
  }

  @Test
  fun `expired Firebase ID token triggers 401 refresh mid-continuation and HTTP 403 aborts without loop`() = runTest {
    val scheduler = RecordingScheduler()
    var currentToken = "expired-token-1"
    var refreshRequests = 0
    val tokensSeen = mutableListOf<String?>()

    // Case A: 401 on batch 2 -> forced token refresh succeeds and batch 2 + 3 complete
    var batchStep = 0
    val repoRefresh = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          tokensSeen += firebaseIdToken
          batchStep++
          return when {
            batchStep == 1 -> PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.QUEUED,
              targetUserCount = 20,
              inboxWrittenCount = 20,
              fcmAcceptedCount = 20,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              hasMore = true,
              completed = false,
              deliveryOutcome = "BATCH_CONTINUATION_REQUIRED",
              batchCount = 1
            )
            firebaseIdToken == "expired-token-1" -> PushCampaignDispatchResult.Failed(
              errorMessage = "Invalid Firebase ID token: Token has expired.",
              retryable = true,
              httpStatusCode = 401
            )
            else -> PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 40,
              inboxWrittenCount = 40,
              fcmAcceptedCount = 40,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              hasMore = false,
              completed = true,
              deliveryOutcome = "ACCEPTED_BY_FCM",
              batchCount = 2
            )
          }
        }
      },
      currentUserProvider = { adminUser },
      allUsersProvider = { build75Recipients().take(40) },
      continuationScheduler = scheduler,
      idTokenProvider = { forceRefresh ->
        if (forceRefresh) {
          refreshRequests++
          currentToken = "refreshed-token-2"
        }
        currentToken
      },
      continuationDelayProvider = {}
    )

    val refreshRes = repoRefresh.createManualCampaignSuspend(
      title = "Token Refresh Batch",
      body = "Refreshes expired token mid-campaign.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(refreshRes.isSuccess)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, refreshRes.getOrThrow().status)
    assertEquals(1, refreshRequests)
    assertEquals(listOf("expired-token-1", "expired-token-1", "refreshed-token-2"), tokensSeen)
    assertTrue(scheduler.cancelCalls.contains(refreshRes.getOrThrow().id))

    // Case B: HTTP 403 non-admin aborts immediately without retrying or leaving WorkManager scheduled
    var forbiddenCalls = 0
    val scheduler403 = RecordingScheduler()
    val repo403 = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          forbiddenCalls++
          return PushCampaignDispatchResult.Failed(
            errorMessage = "Only active verified Administrators can dispatch push notification campaigns.",
            retryable = false,
            httpStatusCode = 403
          )
        }
      },
      currentUserProvider = { adminUser },
      allUsersProvider = { build75Recipients().take(5) },
      continuationScheduler = scheduler403,
      idTokenProvider = { "non-admin-token" },
      continuationDelayProvider = {}
    )

    val forbiddenRes = repo403.createManualCampaignSuspend(
      title = "Forbidden Dispatch",
      body = "Should stop immediately on 403.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(forbiddenRes.isSuccess)
    assertEquals(NotificationCampaignStatus.FAILED, forbiddenRes.getOrThrow().status)
    assertEquals(1, forbiddenCalls)
    assertTrue(scheduler403.scheduleCalls.isEmpty())
    assertTrue(scheduler403.cancelCalls.contains(forbiddenRes.getOrThrow().id))
  }

  @Test
  fun `concurrent manual retry and automatic multi-batch emission serialize via mutex with zero duplicate campaigns`() = runBlocking {
    val activeBatches = AtomicInteger(0)
    val maxConcurrentBatches = AtomicInteger(0)
    val totalBatchCalls = AtomicInteger(0)

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          val concurrent = activeBatches.incrementAndGet()
          maxConcurrentBatches.updateAndGet { prev -> maxOf(prev, concurrent) }
          try {
            val call = totalBatchCalls.incrementAndGet()
            delay(20)
            return if (call == 1) {
              PushCampaignDispatchResult.Processed(
                status = NotificationCampaignStatus.QUEUED,
                targetUserCount = 20,
                inboxWrittenCount = 20,
                fcmAcceptedCount = 20,
                fcmFailedCount = 0,
                invalidTokensCleanedCount = 0,
                hasMore = true,
                completed = false,
                deliveryOutcome = "BATCH_CONTINUATION_REQUIRED",
                batchCount = 1
              )
            } else {
              PushCampaignDispatchResult.Processed(
                status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
                targetUserCount = 40,
                inboxWrittenCount = 40,
                fcmAcceptedCount = 40,
                fcmFailedCount = 0,
                invalidTokensCleanedCount = 0,
                hasMore = false,
                completed = true,
                deliveryOutcome = "ACCEPTED_BY_FCM",
                batchCount = 2
              )
            }
          } finally {
            activeBatches.decrementAndGet()
          }
        }
      },
      currentUserProvider = { adminUser },
      allUsersProvider = { build75Recipients().take(40) },
      continuationDelayProvider = {}
    )

    val book = Book(
      id = "book_concurrent_2c",
      title = "Concurrent Batch Safety",
      author = "Dr. Verma",
      edition = "1st Ed",
      categoryId = "cat_med",
      categoryName = "Medical-Surgical Nursing",
      semesters = listOf(1),
      description = "Concurrent continuation deduplication test",
      publisher = "INC",
      year = "2026",
      pages = 250,
      isbn = "978-0-00-000002-8"
    )
    val campId = NotificationEventIds.forBookPublication(book.id)

    val results = listOf(
      async { repo.emitBookPublishedCampaignSuspend(book) },
      async {
        delay(5)
        repo.retryCampaignSuspend(campId)
      }
    ).awaitAll()

    assertTrue(results.all { it.isSuccess })
    assertEquals(1, maxConcurrentBatches.get())
    assertEquals(2, totalBatchCalls.get())
    assertEquals(1, repo.campaigns.value.count { it.id == campId })
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, repo.campaigns.value.first().status)
  }
}
