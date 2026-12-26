package com.example

import android.content.Context
import android.util.Log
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
import com.example.data.PdfVerificationStatus
import com.example.data.PyqCatalog
import com.example.data.ResearchPaperInput
import com.example.data.SyllabusInput
import com.example.data.model.Book
import com.example.data.model.PreviousYearPaperInput
import com.example.data.model.PreviousYearPaperStatus
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.CampaignContinuationBackend
import com.example.data.notifications.CampaignContinuationScheduler
import com.example.data.notifications.CampaignContinuationWorker
import com.example.data.notifications.ContinuationAuthState
import com.example.data.notifications.ContinuationCampaignSnapshot
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationEventIds
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.data.notifications.PushNotificationRepository
import com.example.data.notifications.UserNotificationSettings
import com.example.data.notifications.WorkManagerCampaignContinuationScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4AFirstAttemptReliabilityRobolectricTest {

  private lateinit var appContext: Context
  private val adminUser = TestFixtures.testAdmin

  private val sem1Student = UserAccount(
    id = "stu_sem1_p4a",
    fullName = "Sem 1 Student",
    email = "sem1.p4a@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 1,
    institution = "Nursing College",
    isActive = true
  )

  private val sem2Student = UserAccount(
    id = "stu_sem2_p4a",
    fullName = "Sem 2 Student",
    email = "sem2.p4a@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 2,
    institution = "Nursing College",
    isActive = true
  )

  private val sem2Teacher = UserAccount(
    id = "tea_sem2_p4a",
    fullName = "Prof. Sem 2 Only",
    email = "teacher.sem2.p4a@nursing.org",
    role = UserRole.TEACHER,
    course = "M.Sc. Nursing",
    semesterOrYear = 1,
    institution = "Nursing College",
    isActive = true
  )

  private val sem1Teacher = UserAccount(
    id = "tea_sem1_p4a",
    fullName = "Prof. Sem 1",
    email = "teacher.sem1.p4a@nursing.org",
    role = UserRole.TEACHER,
    course = "M.Sc. Nursing",
    semesterOrYear = 1,
    institution = "Nursing College",
    isActive = true
  )

  private val testUsers = listOf(adminUser, sem1Student, sem2Student, sem1Teacher, sem2Teacher)

  private class RecordingScheduler(
    private val delegate: CampaignContinuationScheduler? = null
  ) : CampaignContinuationScheduler {
    data class ScheduleCall(
      val campaignId: String,
      val initialDelayMs: Long,
      val replaceExisting: Boolean,
      val allowFirstAttemptRecovery: Boolean
    )

    val scheduleCalls = CopyOnWriteArrayList<ScheduleCall>()
    val cancelCalls = CopyOnWriteArrayList<String>()

    override fun scheduleContinuation(
      campaignId: String,
      initialDelayMs: Long,
      replaceExisting: Boolean
    ) {
      scheduleContinuation(campaignId, initialDelayMs, replaceExisting, allowFirstAttemptRecovery = false)
    }

    override fun scheduleContinuation(
      campaignId: String,
      initialDelayMs: Long,
      replaceExisting: Boolean,
      allowFirstAttemptRecovery: Boolean
    ) {
      scheduleCalls += ScheduleCall(campaignId, initialDelayMs, replaceExisting, allowFirstAttemptRecovery)
      delegate?.scheduleContinuation(campaignId, initialDelayMs, replaceExisting, allowFirstAttemptRecovery)
    }

    override fun cancelContinuation(campaignId: String) {
      cancelCalls += campaignId
      delegate?.cancelContinuation(campaignId)
    }
  }

  private fun sampleBook(id: String, title: String, semesters: List<Int> = listOf(1)): Book = Book(
    id = id,
    title = title,
    author = "Nursing Faculty",
    edition = "1st Ed",
    categoryId = "cat_med",
    categoryName = "Medical-Surgical Nursing",
    semesters = semesters,
    description = "Phase 4A test textbook",
    publisher = "INC",
    year = "2026",
    pages = 250,
    isbn = "978-0-00-000400-0"
  )

  private fun samplePyqInput(
    id: String,
    title: String = "Sociology and Psychology 2025",
    semester: Int = 1,
    subjectId: String = "pyq_s1_sociology_psychology"
  ): PreviousYearPaperInput = PreviousYearPaperInput(
    id = id,
    universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
    semester = semester,
    subjectId = subjectId,
    examYear = 2025,
    title = title,
    googleDriveLink = "https://drive.google.com/file/d/1Phase4APyqDriveId123456/view?usp=sharing",
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    status = PreviousYearPaperStatus.PUBLISHED
  )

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

  // 1. First-attempt HTTP 503
  @Test
  fun `1 - first-attempt HTTP 503 applies bounded exponential backoff and recovers automatically`() = runTest {
    val scheduler = RecordingScheduler()
    val delays = mutableListOf<Long>()
    val retryFlags = mutableListOf<Boolean>()
    var attempts = 0

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      campaignContinuationScheduler = scheduler,
      pushContinuationDelayProvider = { ms -> delays += ms },
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          attempts++
          retryFlags += isRetry
          return if (attempts <= 2) {
            PushCampaignDispatchResult.Failed(
              errorMessage = "Worker returned HTTP 503 Service Unavailable",
              retryable = true,
              httpStatusCode = 503
            )
          } else {
            PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 2,
              inboxWrittenCount = 2,
              fcmAcceptedCount = 2,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              batchCount = 1
            )
          }
        }
      }
    )
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)

    assertTrue(repo.addBookSuspend(sampleBook("b_503", "HTTP 503 Recovery Book")).isSuccess)
    repo.awaitPendingAutoNotifications()

    val campaignId = NotificationEventIds.forBookPublication("b_503")
    val campaign = repo.pushNotifications.campaigns.value.first { it.id == campaignId }
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, campaign.status)
    assertEquals(3, attempts)
    assertEquals(listOf(false, true, true), retryFlags)
    assertEquals(listOf(1_000L, 2_000L), delays)
    assertTrue(repo.pushNotifications.autoNotificationFailures.value.isEmpty())
    assertTrue(scheduler.scheduleCalls.isEmpty())
    assertTrue(scheduler.cancelCalls.contains(campaignId))
  }

  // 2. First-attempt HTTP 502 (and 504)
  @Test
  fun `2 - first-attempt HTTP 502 retries with backoff and HTTP 504 exhaustion schedules WorkManager`() = runTest {
    val scheduler = RecordingScheduler()
    val delays = mutableListOf<Long>()
    val callsByCampaign = mutableMapOf<String, Int>()

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      campaignContinuationScheduler = scheduler,
      pushContinuationDelayProvider = { ms -> delays += ms },
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          val n = (callsByCampaign[campaignId] ?: 0) + 1
          callsByCampaign[campaignId] = n
          return when {
            campaignId.endsWith("b_502") && n == 1 -> PushCampaignDispatchResult.Failed(
              errorMessage = "Bad Gateway (HTTP 502)",
              retryable = true,
              httpStatusCode = 502
            )
            campaignId.endsWith("b_502") -> PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 2,
              inboxWrittenCount = 2,
              fcmAcceptedCount = 2,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              batchCount = 1
            )
            else -> PushCampaignDispatchResult.Failed(
              errorMessage = "Gateway Timeout (HTTP 504)",
              retryable = true,
              httpStatusCode = 504
            )
          }
        }
      }
    )
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)

    assertTrue(repo.addBookSuspend(sampleBook("b_502", "HTTP 502 Book")).isSuccess)
    assertTrue(repo.addBookSuspend(sampleBook("b_504", "HTTP 504 Book")).isSuccess)
    repo.awaitPendingAutoNotifications()

    val id502 = NotificationEventIds.forBookPublication("b_502")
    val id504 = NotificationEventIds.forBookPublication("b_504")

    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, repo.pushNotifications.campaigns.value.first { it.id == id502 }.status)
    assertEquals(2, callsByCampaign[id502])

    assertEquals(NotificationCampaignStatus.FAILED, repo.pushNotifications.campaigns.value.first { it.id == id504 }.status)
    assertEquals(3, callsByCampaign[id504]) // 1 initial + 2 bounded retries
    assertEquals(listOf(1_000L, 1_000L, 2_000L), delays)
    val wmCall = scheduler.scheduleCalls.firstOrNull { it.campaignId == id504 }
    assertNotNull(wmCall)
    assertTrue(wmCall!!.allowFirstAttemptRecovery)
    assertTrue(wmCall.replaceExisting)
  }

  // 3. First-attempt timeout
  @Test
  fun `3 - first-attempt network timeout reconciles server state before retrying and hands off to WorkManager on exhaustion`() = runTest {
    val scheduler = RecordingScheduler()
    val delays = mutableListOf<Long>()
    val reconcileCalls = AtomicInteger(0)
    val dispatchCalls = AtomicInteger(0)

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      campaignContinuationScheduler = scheduler,
      pushContinuationDelayProvider = { ms -> delays += ms },
      pushCampaignServerStateProvider = { campaignId ->
        reconcileCalls.incrementAndGet()
        NotificationCampaign(
          id = campaignId,
          eventKey = campaignId,
          title = "New PYQ Paper: Timeout Test",
          body = "Body",
          category = NotificationCategory.NEW_PYQ_PAPER,
          targetMode = NotificationTargetMode.SEMESTER_WISE,
          audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS,
          targetSemesters = listOf(1),
          isAutomatic = true,
          createdByUid = adminUser.id,
          createdByName = adminUser.fullName,
          status = NotificationCampaignStatus.QUEUED,
          createdAtMillis = 100_000L,
          updatedAtMillis = 100_000L
        )
      },
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          dispatchCalls.incrementAndGet()
          return PushCampaignDispatchResult.Failed(
            errorMessage = "SocketTimeoutException: timeout after 30s",
            retryable = true,
            httpStatusCode = null
          )
        }
      }
    )
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)

    assertTrue(repo.savePreviousYearPaperSuspend(samplePyqInput("pyq_timeout_p4a")).isSuccess)
    repo.awaitPendingAutoNotifications()

    val campaignId = NotificationEventIds.forPyqPublication("pyq_timeout_p4a")
    assertEquals(3, dispatchCalls.get())
    assertEquals(3, reconcileCalls.get()) // Reconciled before every retry & before handoff
    assertEquals(listOf(1_000L, 2_000L), delays)
    assertTrue(scheduler.scheduleCalls.any { it.campaignId == campaignId && it.allowFirstAttemptRecovery })
  }

  // 4. Permanent HTTP 401/403 (and 400 validation)
  @Test
  fun `4 - permanent HTTP 401 403 and 400 validation errors never retry transiently or schedule WorkManager`() = runTest {
    val scheduler = RecordingScheduler()
    val delays = mutableListOf<Long>()
    var refreshCount = 0
    val callsByCode = mutableMapOf<Int, Int>()

    // Case A: HTTP 401 refreshes token once, then permanently stops without backoff or WorkManager
    val repo401 = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          callsByCode[401] = (callsByCode[401] ?: 0) + 1
          return PushCampaignDispatchResult.Failed(
            errorMessage = "Invalid or revoked Firebase ID token.",
            retryable = true,
            httpStatusCode = 401
          )
        }
      },
      currentUserProvider = { adminUser },
      allUsersProvider = { testUsers },
      continuationScheduler = scheduler,
      idTokenProvider = { forceRefresh ->
        if (forceRefresh) {
          refreshCount++
          "refreshed-still-invalid-token"
        } else {
          "initial-invalid-token"
        }
      },
      continuationDelayProvider = { ms -> delays += ms }
    )
    val res401 = repo401.emitBookPublishedCampaignSuspend(sampleBook("b_401", "Auth 401 Book"))
    assertTrue(res401.isSuccess)
    assertEquals(NotificationCampaignStatus.FAILED, res401.getOrNull()?.status)
    assertEquals(1, refreshCount)
    assertEquals(2, callsByCode[401]) // initial + 1 forced-refresh check only
    assertTrue(delays.isEmpty())
    assertTrue(scheduler.scheduleCalls.isEmpty())
    assertTrue(scheduler.cancelCalls.contains(NotificationEventIds.forBookPublication("b_401")))

    // Case B: HTTP 403 & HTTP 400 stop on attempt 1 with 0 backoff and 0 WorkManager scheduling
    for (httpCode in listOf(403, 400)) {
      val codeScheduler = RecordingScheduler()
      val codeDelays = mutableListOf<Long>()
      val repoCode = PushNotificationRepository(
        useCloudBackend = false,
        dispatcher = object : PushNotificationDispatcher {
          override suspend fun dispatchCampaign(
            campaignId: String,
            firebaseIdToken: String?,
            isRetry: Boolean
          ): PushCampaignDispatchResult {
            callsByCode[httpCode] = (callsByCode[httpCode] ?: 0) + 1
            return PushCampaignDispatchResult.Failed(
              errorMessage = "Permanent error HTTP $httpCode",
              retryable = false,
              httpStatusCode = httpCode
            )
          }
        },
        currentUserProvider = { adminUser },
        allUsersProvider = { testUsers },
        continuationScheduler = codeScheduler,
        idTokenProvider = { "valid-token" },
        continuationDelayProvider = { ms -> codeDelays += ms }
      )
      val id = "b_http_$httpCode"
      val res = repoCode.emitBookPublishedCampaignSuspend(sampleBook(id, "HTTP $httpCode Book"))
      assertTrue(res.isSuccess)
      assertEquals(NotificationCampaignStatus.FAILED, res.getOrNull()?.status)
      assertEquals(1, callsByCode[httpCode])
      assertTrue(codeDelays.isEmpty())
      assertTrue(codeScheduler.scheduleCalls.isEmpty())
      assertTrue(codeScheduler.cancelCalls.contains(NotificationEventIds.forBookPublication(id)))
    }
  }

  // 5. Multiple rapid resource publications (FIFO serialization & isolated failure survival)
  @Test
  fun `5 - rapid multi-resource publications execute strictly in FIFO order without concurrency or dropping pending items`() = runBlocking {
    val activeDispatches = AtomicInteger(0)
    val maxConcurrentDispatches = AtomicInteger(0)
    val dispatchOrder = CopyOnWriteArrayList<String>()
    val firstDispatchGate = CompletableDeferred<Unit>()

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      pushContinuationDelayProvider = {},
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          val concurrent = activeDispatches.incrementAndGet()
          maxConcurrentDispatches.updateAndGet { prev -> maxOf(prev, concurrent) }
          try {
            dispatchOrder += campaignId
            if (dispatchOrder.size == 1) {
              firstDispatchGate.await()
            } else {
              delay(10)
            }
            // Simulate an isolated CancellationException on the 2nd item to verify queue survives
            if (campaignId == NotificationEventIds.forSyllabusPublication("syl_rapid_2")) {
              throw CancellationException("Simulated isolated item cancellation")
            }
            return PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 2,
              inboxWrittenCount = 2,
              fcmAcceptedCount = 2,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              batchCount = 1
            )
          } finally {
            activeDispatches.decrementAndGet()
          }
        }
      }
    )
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)

    // Rapidly publish 4 distinct resources BEFORE the first notification dispatch finishes
    assertTrue(repo.addBookSuspend(sampleBook("book_rapid_1", "Rapid Book 1")).isSuccess)
    assertTrue(
      repo.saveSyllabusEntrySuspend(
        SyllabusInput(
          id = "syl_rapid_2",
          programme = SyllabusProgrammeType.BSC,
          semester = 1,
          semesters = listOf(1),
          title = "Rapid Syllabus 2",
          status = SyllabusStatus.PUBLISHED
        )
      ).isSuccess
    )
    assertTrue(repo.savePreviousYearPaperSuspend(samplePyqInput("pyq_rapid_3", "Rapid PYQ 3")).isSuccess)
    assertTrue(
      repo.saveResearchPaperSuspend(
        ResearchPaperInput(
          id = "rp_rapid_4",
          title = "Rapid Research 4",
          authors = "Dr. Sen",
          publicationYear = 2026,
          journal = "Nursing Journal",
          abstractText = "Abstract",
          keywords = listOf("Nursing"),
          subject = "Nursing",
          status = ResearchPaperStatus.PUBLISHED,
          researchType = ResearchType.ORIGINAL_STUDY
        )
      ).isSuccess
    )

    // All 4 publications returned immediately without waiting on Worker dispatch!
    assertEquals(1, repo.books.value.count { it.id == "book_rapid_1" })
    assertEquals(1, repo.syllabusEntries.value.count { it.id == "syl_rapid_2" })
    assertEquals(1, repo.previousYearPapers.value.count { it.id == "pyq_rapid_3" })
    assertEquals(1, repo.researchPapers.value.count { it.id == "rp_rapid_4" })

    // Release FIFO queue and await completion
    firstDispatchGate.complete(Unit)
    repo.awaitPendingAutoNotifications()

    val expectedOrder = listOf(
      NotificationEventIds.forBookPublication("book_rapid_1"),
      NotificationEventIds.forSyllabusPublication("syl_rapid_2"),
      NotificationEventIds.forPyqPublication("pyq_rapid_3"),
      NotificationEventIds.forResearchPaperPublication("rp_rapid_4")
    )
    assertEquals(1, maxConcurrentDispatches.get())
    assertEquals(expectedOrder, dispatchOrder.toList())

    // Item 1, 3, 4 succeeded; item 2 recorded failure without dropping items 3 & 4
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, repo.pushNotifications.campaigns.value.first { it.id == expectedOrder[0] }.status)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, repo.pushNotifications.campaigns.value.first { it.id == expectedOrder[2] }.status)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, repo.pushNotifications.campaigns.value.first { it.id == expectedOrder[3] }.status)
    assertTrue(repo.pushNotifications.autoNotificationFailures.value.any { it.campaignId == expectedOrder[1] })
  }

  // 6. WorkManager scheduling after first-attempt failure & CampaignContinuationWorker resumption
  @Test
  fun `6 - WorkManager schedules after first-attempt failure and resumes QUEUED and transiently FAILED campaigns with bounded retries`() = runBlocking {
    val wmScheduler = WorkManagerCampaignContinuationScheduler(contextProvider = { appContext })
    val scheduler = RecordingScheduler(wmScheduler)

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      campaignContinuationScheduler = scheduler,
      pushContinuationDelayProvider = {},
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult = PushCampaignDispatchResult.Failed(
          errorMessage = "Temporary 503 outage",
          retryable = true,
          httpStatusCode = 503
        )
      }
    )
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    assertTrue(repo.addBookSuspend(sampleBook("b_wm_first", "First-Attempt WM Book")).isSuccess)
    repo.awaitPendingAutoNotifications()

    val campaignId = NotificationEventIds.forBookPublication("b_wm_first")
    assertTrue(scheduler.scheduleCalls.any { it.campaignId == campaignId && it.allowFirstAttemptRecovery })

    val wmInfos = WorkManager.getInstance(appContext)
      .getWorkInfosForUniqueWork(WorkManagerCampaignContinuationScheduler.uniqueWorkName(campaignId))
      .get()
    assertEquals(1, wmInfos.size)
    assertEquals(WorkInfo.State.ENQUEUED, wmInfos.first().state)
    assertEquals(NetworkType.CONNECTED, wmInfos.first().constraints.requiredNetworkType)

    // Subcase A: Worker resumes a transiently FAILED (hasMoreRecipients=false) first-attempt campaign
    var resetCalled = false
    var workerDispatches = 0
    CampaignContinuationWorker.delayOverride = {}
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "valid-admin-token")
        override suspend fun fetchCampaignFromServer(campaignId: String) =
          ContinuationCampaignSnapshot(
            id = campaignId,
            status = NotificationCampaignStatus.FAILED,
            hasMoreRecipients = false,
            updatedAtMillis = System.currentTimeMillis() - 10_000L,
            attemptCount = 1,
            batchCount = 1,
            deliveryOutcome = "FINALIZATION_FAILED"
          )
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot): Boolean {
          resetCalled = true
          return true
        }
      }
    }
    CampaignContinuationWorker.dispatcherFactoryOverride = {
      object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          workerDispatches++
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 2,
            inboxWrittenCount = 2,
            fcmAcceptedCount = 2,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            hasMore = false,
            completed = true,
            batchCount = 2
          )
        }
      }
    }

    val worker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(
        workDataOf(
          CampaignContinuationWorker.KEY_CAMPAIGN_ID to campaignId,
          CampaignContinuationWorker.KEY_ALLOW_FIRST_ATTEMPT_RECOVERY to true
        )
      )
      .build()
    val result = worker.doWork()
    assertTrue(result is ListenableWorker.Result.Success)
    assertTrue(resetCalled)
    assertEquals(1, workerDispatches)

    // Subcase B: Terminal NO_ELIGIBLE_RECIPIENTS does NOT retry infinitely even with allowFirstAttemptRecovery=true
    var terminalDispatches = 0
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "valid-admin-token")
        override suspend fun fetchCampaignFromServer(campaignId: String) =
          ContinuationCampaignSnapshot(
            id = campaignId,
            status = NotificationCampaignStatus.FAILED,
            hasMoreRecipients = false,
            updatedAtMillis = System.currentTimeMillis() - 10_000L,
            attemptCount = 1,
            batchCount = 1,
            deliveryOutcome = "NO_ELIGIBLE_RECIPIENTS"
          )
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot) = true
      }
    }
    CampaignContinuationWorker.dispatcherFactoryOverride = {
      object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(campaignId: String, firebaseIdToken: String?, isRetry: Boolean): PushCampaignDispatchResult {
          terminalDispatches++
          return PushCampaignDispatchResult.Failed("Should not run")
        }
      }
    }
    val terminalWorker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(
        workDataOf(
          CampaignContinuationWorker.KEY_CAMPAIGN_ID to "camp_terminal_no_users",
          CampaignContinuationWorker.KEY_ALLOW_FIRST_ATTEMPT_RECOVERY to true
        )
      )
      .build()
    assertTrue(terminalWorker.doWork() is ListenableWorker.Result.Success)
    assertEquals(0, terminalDispatches)

    // Subcase C: Exceeding MAX_WORK_RUN_ATTEMPTS returns permanent Failure (bounded retries)
    val cappedWorker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(
        workDataOf(
          CampaignContinuationWorker.KEY_CAMPAIGN_ID to campaignId,
          CampaignContinuationWorker.KEY_ALLOW_FIRST_ATTEMPT_RECOVERY to true
        )
      )
      .setRunAttemptCount(CampaignContinuationWorker.MAX_WORK_RUN_ATTEMPTS)
      .build()
    assertTrue(cappedWorker.doWork() is ListenableWorker.Result.Failure)
  }

  // 7. Active PROCESSING lock protection
  @Test
  fun `7 - active PROCESSING lock under 90s blocks immediate retry preserves PROCESSING and delays WorkManager past 90s`() = runBlocking {
    val nowMs = 200_000L
    val scheduler = RecordingScheduler()
    val delays = mutableListOf<Long>()
    val dispatchCalls = AtomicInteger(0)

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      nowMillisProvider = { nowMs },
      campaignContinuationScheduler = scheduler,
      pushContinuationDelayProvider = { ms -> delays += ms },
      pushCampaignServerStateProvider = { campaignId ->
        // Server acquired PROCESSING lock 20s ago (< 90s)
        NotificationCampaign(
          id = campaignId,
          eventKey = campaignId,
          title = "New Book: Active Lock Book",
          body = "Body",
          category = NotificationCategory.NEW_BOOK,
          targetMode = NotificationTargetMode.SEMESTER_WISE,
          audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS,
          targetSemesters = listOf(1),
          isAutomatic = true,
          createdByUid = adminUser.id,
          createdByName = adminUser.fullName,
          status = NotificationCampaignStatus.PROCESSING,
          attemptCount = 1,
          batchCount = 1,
          hasMoreRecipients = false,
          createdAtMillis = nowMs - 20_000L,
          updatedAtMillis = nowMs - 20_000L
        )
      },
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          dispatchCalls.incrementAndGet()
          return PushCampaignDispatchResult.Failed(
            errorMessage = "SocketTimeoutException while Worker still running",
            retryable = true,
            httpStatusCode = null
          )
        }
      }
    )
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)

    assertTrue(repo.addBookSuspend(sampleBook("b_active_lock", "Active Lock Book")).isSuccess)
    repo.awaitPendingAutoNotifications()

    val campaignId = NotificationEventIds.forBookPublication("b_active_lock")
    // Must NOT retry immediately when server shows active PROCESSING (< 90s)
    assertEquals(1, dispatchCalls.get())
    assertTrue(delays.isEmpty())
    val camp = repo.pushNotifications.campaigns.value.first { it.id == campaignId }
    assertEquals(NotificationCampaignStatus.PROCESSING, camp.status)

    // WorkManager scheduled safely past remaining 70s lock window (70s + 5s = 75s)
    val wmCall = scheduler.scheduleCalls.firstOrNull { it.campaignId == campaignId }
    assertNotNull(wmCall)
    assertEquals(75_000L, wmCall!!.initialDelayMs)
    assertTrue(wmCall.allowFirstAttemptRecovery)

    // Verify CampaignContinuationWorker also refuses concurrent dispatch while < 90s
    var workerCalls = 0
    CampaignContinuationWorker.nowMillisProviderOverride = { nowMs }
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "tok")
        override suspend fun fetchCampaignFromServer(campaignId: String) =
          ContinuationCampaignSnapshot(
            id = campaignId,
            status = NotificationCampaignStatus.PROCESSING,
            hasMoreRecipients = false,
            updatedAtMillis = nowMs - 20_000L,
            attemptCount = 1,
            batchCount = 1
          )
        override suspend fun resetRetryableCampaignToQueuedIfNeeded(campaign: ContinuationCampaignSnapshot) = true
      }
    }
    CampaignContinuationWorker.dispatcherFactoryOverride = {
      object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(campaignId: String, firebaseIdToken: String?, isRetry: Boolean): PushCampaignDispatchResult {
          workerCalls++
          return PushCampaignDispatchResult.Failed("Should not run")
        }
      }
    }
    val activeWorker = TestListenableWorkerBuilder<CampaignContinuationWorker>(appContext)
      .setInputData(
        workDataOf(
          CampaignContinuationWorker.KEY_CAMPAIGN_ID to campaignId,
          CampaignContinuationWorker.KEY_ALLOW_FIRST_ATTEMPT_RECOVERY to true
        )
      )
      .build()
    assertEquals(ListenableWorker.Result.retry(), activeWorker.doWork())
    assertEquals(0, workerCalls)
  }

  // 8. Stale PROCESSING recovery (hasMoreRecipients == false)
  @Test
  fun `8 - enrolled stale PROCESSING campaign with hasMoreRecipients false is detected and recovered cleanly`() = runBlocking {
    var currentNow = 300_000L
    val recoveredIds = CopyOnWriteArrayList<String>()

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          recoveredIds += campaignId
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 2,
            inboxWrittenCount = 2,
            fcmAcceptedCount = 2,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            hasMore = false,
            completed = true,
            batchCount = 2
          )
        }
      },
      currentUserProvider = { adminUser },
      allUsersProvider = { testUsers },
      nowMillisProvider = { currentNow },
      continuationDelayProvider = {}
    )

    val enrolledId = NotificationEventIds.forPyqPublication("pyq_stale_enrolled")
    val staleCampaign = NotificationCampaign(
      id = enrolledId,
      eventKey = enrolledId,
      title = "New PYQ Paper: Stale Enrolled PYQ",
      body = "PYQ body",
      category = NotificationCategory.NEW_PYQ_PAPER,
      targetMode = NotificationTargetMode.SEMESTER_WISE,
      audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS,
      targetSemesters = listOf(1),
      isAutomatic = true,
      createdByUid = adminUser.id,
      createdByName = adminUser.fullName,
      status = NotificationCampaignStatus.PROCESSING,
      hasMoreRecipients = false,
      attemptCount = 1,
      batchCount = 1,
      createdAtMillis = 200_000L,
      updatedAtMillis = 200_000L // 100s >= 90s stale
    )
    repo.enrollDurableAutoCampaign(enrolledId)
    repo.upsertLocalCampaignForTesting(staleCampaign)

    // While < 90s (250_000L -> 50s elapsed), NOT detected as stale
    currentNow = 250_000L
    assertTrue(repo.findAutoRecoverableEnrolledCampaignIds(listOf(staleCampaign), currentNow).isEmpty())

    // At >= 90s (300_000L -> 100s elapsed), detected even with hasMoreRecipients == false and recovered once!
    currentNow = 300_000L
    assertEquals(listOf(enrolledId), repo.findAutoRecoverableEnrolledCampaignIds(listOf(staleCampaign), currentNow))
    val recovered = repo.processRemoteSnapshotForEnrolledRecoverySuspend(listOf(staleCampaign))
    assertEquals(1, recovered.size)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, recovered.first().status)
    assertEquals(listOf(enrolledId), recoveredIds.toList())
    assertFalse(repo.isDurableAutoEnrolled(enrolledId))

    // Also verify CampaignContinuationWorker recovers stale PROCESSING with hasMoreRecipients == false
    var workerCalls = 0
    var resetCalled = false
    CampaignContinuationWorker.nowMillisProviderOverride = { currentNow }
    CampaignContinuationWorker.backendFactoryOverride = {
      object : CampaignContinuationBackend {
        override fun isEndpointConfigured() = true
        override suspend fun verifyActiveAdminAndGetToken(forceRefresh: Boolean) =
          ContinuationAuthState.Authorized(adminUser.id, "tok")
        override suspend fun fetchCampaignFromServer(campaignId: String) =
          ContinuationCampaignSnapshot(
            id = campaignId,
            status = NotificationCampaignStatus.PROCESSING,
            hasMoreRecipients = false,
            updatedAtMillis = currentNow - 95_000L,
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
          workerCalls++
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 2,
            inboxWrittenCount = 2,
            fcmAcceptedCount = 2,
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
      .setInputData(
        workDataOf(
          CampaignContinuationWorker.KEY_CAMPAIGN_ID to "camp_stale_no_more",
          CampaignContinuationWorker.KEY_ALLOW_FIRST_ATTEMPT_RECOVERY to true
        )
      )
      .build()
    assertTrue(staleWorker.doWork() is ListenableWorker.Result.Success)
    assertFalse(resetCalled)
    assertEquals(1, workerCalls)
  }

  // 9. Duplicate dispatch prevention
  @Test
  fun `9 - server reconciliation showing ACCEPTED_BY_FCM after uncertain timeout aborts retry without duplicate dispatch`() = runTest {
    val scheduler = RecordingScheduler()
    val dispatchCalls = AtomicInteger(0)

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      campaignContinuationScheduler = scheduler,
      pushContinuationDelayProvider = {},
      pushCampaignServerStateProvider = { campaignId ->
        // Worker actually completed and wrote ACCEPTED_BY_FCM before the HTTP response dropped
        NotificationCampaign(
          id = campaignId,
          eventKey = campaignId,
          title = "New Book: Already Accepted",
          body = "Body",
          category = NotificationCategory.NEW_BOOK,
          targetMode = NotificationTargetMode.SEMESTER_WISE,
          audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS,
          targetSemesters = listOf(1),
          isAutomatic = true,
          createdByUid = adminUser.id,
          createdByName = adminUser.fullName,
          status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
          targetUserCount = 2,
          inboxWrittenCount = 2,
          fcmAcceptedCount = 2,
          attemptCount = 1,
          batchCount = 1,
          createdAtMillis = 100_000L,
          updatedAtMillis = 101_000L
        )
      },
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          dispatchCalls.incrementAndGet()
          return PushCampaignDispatchResult.Failed(
            errorMessage = "SocketTimeoutException after server completed",
            retryable = true,
            httpStatusCode = null
          )
        }
      }
    )
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)

    assertTrue(repo.addBookSuspend(sampleBook("b_dedup_server", "Already Accepted")).isSuccess)
    repo.awaitPendingAutoNotifications()

    val campaignId = NotificationEventIds.forBookPublication("b_dedup_server")
    assertEquals(1, dispatchCalls.get()) // ZERO duplicate retry!
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, repo.pushNotifications.campaigns.value.first { it.id == campaignId }.status)
    assertTrue(scheduler.scheduleCalls.isEmpty())
    assertTrue(scheduler.cancelCalls.contains(campaignId))
    assertTrue(repo.pushNotifications.autoNotificationFailures.value.isEmpty())
  }

  // 10. Manual notification compatibility
  @Test
  fun `10 - manual notifications preserve exact single-attempt failure manual retry and normal success behavior`() = runTest {
    val scheduler = RecordingScheduler()
    val delays = mutableListOf<Long>()
    var manualCalls = 0

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          manualCalls++
          return if (manualCalls == 1) {
            PushCampaignDispatchResult.Failed("Transient 503 on manual send", retryable = true, httpStatusCode = 503)
          } else {
            PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 1,
              inboxWrittenCount = 1,
              fcmAcceptedCount = 1,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              batchCount = 1
            )
          }
        }
      },
      currentUserProvider = { adminUser },
      allUsersProvider = { testUsers },
      continuationScheduler = scheduler,
      continuationDelayProvider = { ms -> delays += ms }
    )

    val created = repo.createManualCampaignSuspend(
      title = "Manual Exam Schedule",
      body = "Semester 2 exam timetable released.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.SEMESTER_WISE,
      audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS,
      targetSemesters = listOf(2)
    )
    assertTrue(created.isSuccess)
    val first = created.getOrThrow()
    // Manual campaign is NOT silently enrolled in automatic first-attempt loop
    assertEquals(NotificationCampaignStatus.FAILED, first.status)
    assertFalse(first.isAutomatic)
    assertFalse(repo.isDurableAutoEnrolled(first.id))
    assertEquals(1, manualCalls)
    assertTrue(delays.isEmpty())
    assertTrue(scheduler.scheduleCalls.isEmpty())

    // Explicit manual retry succeeds cleanly
    val retried = repo.retryCampaignSuspend(first.id)
    assertTrue(retried.isSuccess)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, retried.getOrNull()?.status)
    assertEquals(2, manualCalls)
  }

  // 11. No historical campaign bulk recovery
  @Test
  fun `11 - remote snapshot with 85 historical stuck campaigns triggers zero historical dispatches while recovering only enrolled campaign`() = runBlocking {
    val nowMs = 500_000L
    val dispatchedIds = CopyOnWriteArrayList<String>()

    val repo = PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          dispatchedIds += campaignId
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 2,
            inboxWrittenCount = 2,
            fcmAcceptedCount = 2,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0,
            batchCount = 2
          )
        }
      },
      currentUserProvider = { adminUser },
      allUsersProvider = { testUsers },
      nowMillisProvider = { nowMs },
      continuationDelayProvider = {}
    )

    // Construct 85 historical stuck campaigns (mix of stale PROCESSING, QUEUED, FAILED, PARTIAL_FAILURE)
    val historical85 = (1..85).map { idx ->
      val status = when (idx % 4) {
        0 -> NotificationCampaignStatus.PROCESSING
        1 -> NotificationCampaignStatus.QUEUED
        2 -> NotificationCampaignStatus.FAILED
        else -> NotificationCampaignStatus.PARTIAL_FAILURE
      }
      NotificationCampaign(
        id = "pub_pyq_historical_$idx",
        eventKey = "pub_pyq_historical_$idx",
        title = "New PYQ Paper: Historical #$idx",
        body = "Historical body",
        category = NotificationCategory.NEW_PYQ_PAPER,
        targetMode = NotificationTargetMode.SEMESTER_WISE,
        audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS,
        targetSemesters = listOf(1),
        isAutomatic = true,
        createdByUid = adminUser.id,
        createdByName = adminUser.fullName,
        status = status,
        hasMoreRecipients = false,
        attemptCount = if (status == NotificationCampaignStatus.QUEUED) 0 else 1,
        createdAtMillis = nowMs - 600_000L,
        updatedAtMillis = nowMs - 300_000L // 5 min old (>= 90s stale)
      )
    }

    // Pure historical snapshot -> ZERO automatic recovery!
    val recoveredNone = repo.processRemoteSnapshotForEnrolledRecoverySuspend(historical85)
    assertTrue(recoveredNone.isEmpty())
    assertTrue(dispatchedIds.isEmpty())

    // Add 1 explicitly enrolled Phase 4A stale PROCESSING campaign alongside the 85 historical ones
    val enrolledId = NotificationEventIds.forPyqPublication("pyq_new_enrolled_only")
    val enrolledStale = NotificationCampaign(
      id = enrolledId,
      eventKey = enrolledId,
      title = "New PYQ Paper: Enrolled Only",
      body = "Enrolled body",
      category = NotificationCategory.NEW_PYQ_PAPER,
      targetMode = NotificationTargetMode.SEMESTER_WISE,
      audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS,
      targetSemesters = listOf(1),
      isAutomatic = true,
      createdByUid = adminUser.id,
      createdByName = adminUser.fullName,
      status = NotificationCampaignStatus.PROCESSING,
      hasMoreRecipients = false,
      attemptCount = 1,
      batchCount = 1,
      createdAtMillis = nowMs - 120_000L,
      updatedAtMillis = nowMs - 100_000L
    )
    repo.enrollDurableAutoCampaign(enrolledId)
    repo.upsertLocalCampaignForTesting(enrolledStale)

    val recoveredEnrolled = repo.processRemoteSnapshotForEnrolledRecoverySuspend(historical85 + enrolledStale)
    assertEquals(1, recoveredEnrolled.size)
    assertEquals(listOf(enrolledId), dispatchedIds.toList())
    assertTrue(dispatchedIds.none { it.startsWith("pub_pyq_historical_") })
  }

  // 12. Semester targeting remains unchanged
  @Test
  fun `12 - Semester 1 PYQ Sociology and Psychology targets only Semester 1 students and Sem 1 teachers never Semester 2`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      pushContinuationDelayProvider = {},
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult = PushCampaignDispatchResult.Processed(
          status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
          targetUserCount = 2,
          inboxWrittenCount = 2,
          fcmAcceptedCount = 2,
          fcmFailedCount = 0,
          invalidTokensCleanedCount = 0,
          batchCount = 1
        )
      }
    )

    // Teacher 1 subscribes to Sem 1; Teacher 2 subscribes to Sem 2 only
    assertTrue(repo.login(sem1Teacher.email, "password123").isSuccess)
    assertTrue(repo.pushNotifications.saveNotificationSettingsSuspend(UserNotificationSettings(subscribedSemesters = listOf(1))).isSuccess)
    assertTrue(repo.login(sem2Teacher.email, "password123").isSuccess)
    assertTrue(repo.pushNotifications.saveNotificationSettingsSuspend(UserNotificationSettings(subscribedSemesters = listOf(2))).isSuccess)

    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    val pyqRes = repo.savePreviousYearPaperSuspend(
      samplePyqInput(
        id = "pyq_sem1_soc_psych_2025",
        title = "Sociology and Psychology 2025",
        semester = 1,
        subjectId = "pyq_s1_sociology_psychology"
      )
    )
    assertTrue(pyqRes.isSuccess)
    repo.awaitPendingAutoNotifications()

    val campaignId = NotificationEventIds.forPyqPublication("pyq_sem1_soc_psych_2025")
    val campaign = repo.pushNotifications.campaigns.value.first { it.id == campaignId }
    assertEquals(listOf(1), campaign.targetSemesters)
    assertEquals(NotificationTargetMode.SEMESTER_WISE, campaign.targetMode)
    assertEquals(NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS, campaign.audienceType)

    // Sem 1 Student & Sem 1 Teacher receive notification
    assertTrue(repo.login(sem1Student.email, "password123").isSuccess)
    assertEquals(1, repo.pushNotifications.userNotifications.value.count { it.campaignId == campaignId })
    assertTrue(repo.login(sem1Teacher.email, "password123").isSuccess)
    assertEquals(1, repo.pushNotifications.userNotifications.value.count { it.campaignId == campaignId })

    // Sem 2 Student & Sem 2-only Teacher MUST NOT receive Semester 1 notification
    assertTrue(repo.login(sem2Student.email, "password123").isSuccess)
    assertEquals(0, repo.pushNotifications.userNotifications.value.count { it.campaignId == campaignId })
    assertTrue(repo.login(sem2Teacher.email, "password123").isSuccess)
    assertEquals(0, repo.pushNotifications.userNotifications.value.count { it.campaignId == campaignId })
  }
}
