package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationEventIds
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminNotificationManagementSection
import com.example.ui.screens.AdminScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Phase2AAutoNotificationLifecycleRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val adminUser = TestFixtures.testAdmin

  private val sem1Student = UserAccount(
    id = "stu_sem1_phase2a",
    fullName = "Sem 1 Learner",
    email = "sem1.phase2a@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 1,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val sem3Student = UserAccount(
    id = "stu_sem3_phase2a",
    fullName = "Sem 3 Learner",
    email = "sem3.phase2a@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 3,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val activeTeacher = UserAccount(
    id = "tea_phase2a",
    fullName = "Prof. Phase2A",
    email = "teacher.phase2a@nursing.org",
    role = UserRole.TEACHER,
    course = "M.Sc. Nursing",
    semesterOrYear = 1,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val testUsers = listOf(adminUser, sem1Student, sem3Student, activeTeacher)

  @Test
  fun `publish book then immediately switch tabs completes content once and finishes auto notification on notificationScope`() = runBlocking {
    val dispatchStarted = CompletableDeferred<String>()
    val releaseDispatch = CompletableDeferred<Unit>()
    val dispatchCount = AtomicInteger(0)

    val gatedDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        dispatchCount.incrementAndGet()
        if (!dispatchStarted.isCompleted) {
          dispatchStarted.complete(campaignId)
        }
        releaseDispatch.await()
        return PushCampaignDispatchResult.Processed(
          status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
          targetUserCount = 1,
          inboxWrittenCount = 1,
          fcmAcceptedCount = 1,
          fcmFailedCount = 0,
          invalidTokensCleanedCount = 0
        )
      }
    }

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      pushNotificationDispatcher = gatedDispatcher
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    // Open Add Book tab (Tab 1) and enter required book fields
    composeTestRule.onNodeWithTag("admin_tab_add_book").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_book_title_input")
      .performTextInput("Critical Care Pathophysiology")
    composeTestRule.onNodeWithTag("admin_add_book_form_list")
      .performScrollToNode(hasTestTag("admin_drive_link_input"))
    composeTestRule.onNodeWithTag("admin_drive_link_input")
      .performTextInput("https://drive.google.com/file/d/1Phase2ABookDriveFile1234/view?usp=sharing")
    composeTestRule.onNodeWithTag("admin_add_book_form_list")
      .performScrollToNode(hasTestTag("admin_save_book_button"))
    composeTestRule.onNodeWithTag("admin_save_book_button").performClick()

    // Wait for notificationScope dispatch to start, then IMMEDIATELY switch away to Notifications tab
    val campaignId = dispatchStarted.await()
    composeTestRule.onNodeWithTag("admin_tab_notifications").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Unblock Worker dispatch AFTER tab switch
    releaseDispatch.complete(Unit)
    repo.awaitPendingAutoNotifications()
    composeTestRule.waitForIdle()

    // Content written exactly once and notification finished cleanly
    val savedBooks = repo.books.value.filter { it.title == "Critical Care Pathophysiology" }
    assertEquals(1, savedBooks.size)
    assertEquals(1, dispatchCount.get())

    val campaign = repo.pushNotifications.campaigns.value.firstOrNull { it.id == campaignId }
    assertNotNull(campaign)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, campaign?.status)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, repo.pushNotifications.lastAutoNotificationEvent.value?.status)
    assertFalse(repo.pushNotifications.lastAutoNotificationEvent.value?.isError ?: true)
    assertTrue(repo.pushNotifications.autoNotificationFailures.value.isEmpty())
  }

  @Test
  fun `publish then immediately navigate back unmounts AdminScreen without losing content or auto notification`() = runBlocking {
    val dispatchStarted = CompletableDeferred<String>()
    val releaseDispatch = CompletableDeferred<Unit>()

    val gatedDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        if (!dispatchStarted.isCompleted) {
          dispatchStarted.complete(campaignId)
        }
        releaseDispatch.await()
        return PushCampaignDispatchResult.Processed(
          status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
          targetUserCount = 2,
          inboxWrittenCount = 2,
          fcmAcceptedCount = 2,
          fcmFailedCount = 0,
          invalidTokensCleanedCount = 0
        )
      }
    }

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      pushNotificationDispatcher = gatedDispatcher
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    val showAdmin = mutableStateOf(true)
    composeTestRule.setContent {
      MyApplicationTheme {
        if (showAdmin.value) {
          AdminScreen(
            viewModel = viewModel,
            onBackClick = { showAdmin.value = false }
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_add_book").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_book_title_input")
      .performTextInput("Emergency Trauma Manual")
    composeTestRule.onNodeWithTag("admin_add_book_form_list")
      .performScrollToNode(hasTestTag("admin_drive_link_input"))
    composeTestRule.onNodeWithTag("admin_drive_link_input")
      .performTextInput("https://drive.google.com/file/d/1NavigateBackDriveFile567/view?usp=sharing")
    composeTestRule.onNodeWithTag("admin_add_book_form_list")
      .performScrollToNode(hasTestTag("admin_save_book_button"))
    composeTestRule.onNodeWithTag("admin_save_book_button").performClick()

    // Navigate back and unmount AdminScreen (cancels Compose UI rememberCoroutineScope) while Worker is in flight
    val campaignId = dispatchStarted.await()
    composeTestRule.onNodeWithTag("admin_back_button").performClick()
    composeTestRule.waitForIdle()
    assertFalse(showAdmin.value)

    // Complete Worker dispatch after AdminScreen was disposed
    releaseDispatch.complete(Unit)
    repo.awaitPendingAutoNotifications()

    val savedBooks = repo.books.value.filter { it.title == "Emergency Trauma Manual" }
    assertEquals(1, savedBooks.size)

    val campaign = repo.pushNotifications.campaigns.value.firstOrNull { it.id == campaignId }
    assertNotNull(campaign)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, campaign?.status)
    assertTrue(repo.login(sem1Student.email, "password123").isSuccess)
    assertTrue(repo.pushNotifications.userNotifications.value.any { it.campaignId == campaignId })
  }

  @Test
  fun `worker timeout failure preserves local FAILED diagnostics against QUEUED snapshot overwrite and surfaces retry in Admin UI`() = runTest {
    var attempt = 0
    val timeoutThenSuccessDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        attempt += 1
        return if (attempt <= 3) {
          PushCampaignDispatchResult.Failed(
            errorMessage = "SocketTimeoutException: Worker timed out after 30s",
            retryable = true
          )
        } else {
          PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 3,
            inboxWrittenCount = 3,
            fcmAcceptedCount = 3,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0
          )
        }
      }
    }

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      pushNotificationDispatcher = timeoutThenSuccessDispatcher,
      pushContinuationDelayProvider = {}
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    // Publish research paper -> Worker times out on attempt 1
    val paperRes = repo.saveResearchPaperSuspend(
      ResearchPaperInput(
        id = "rp_timeout_case",
        title = "Ventilator Weaning Clinical Study",
        authors = "Dr. Meera Iyer",
        publicationYear = 2026,
        journal = "Indian Nursing Review",
        abstractText = "Prospective ICU study.",
        keywords = listOf("ICU", "Ventilator"),
        subject = "Medical-Surgical Nursing",
        status = ResearchPaperStatus.PUBLISHED,
        researchType = ResearchType.ORIGINAL_STUDY
      )
    )
    assertTrue(paperRes.isSuccess)
    repo.awaitPendingAutoNotifications()

    val campaignId = NotificationEventIds.forResearchPaperPublication("rp_timeout_case")
    val afterFirstFail = repo.pushNotifications.campaigns.value.first { it.id == campaignId }
    assertEquals(NotificationCampaignStatus.FAILED, afterFirstFail.status)
    assertTrue(afterFirstFail.lastError.orEmpty().contains("timed out"))
    assertEquals(1, repo.pushNotifications.autoNotificationFailures.value.size)

    // Snapshot listener emits stale server QUEUED copy -> MUST NOT overwrite local FAILED diagnostic!
    val queuedServerSnapshot = afterFirstFail.copy(
      status = NotificationCampaignStatus.QUEUED,
      attemptCount = 0,
      lastError = null
    )
    repo.pushNotifications.applyRemoteCampaignSnapshots(listOf(queuedServerSnapshot))

    val mergedAfterSnapshot = repo.pushNotifications.campaigns.value.first { it.id == campaignId }
    assertEquals(NotificationCampaignStatus.FAILED, mergedAfterSnapshot.status)
    assertTrue(mergedAfterSnapshot.lastError.orEmpty().contains("timed out"))
    assertEquals(1, repo.pushNotifications.autoNotificationFailures.value.size)

    // Render AdminScreen Notifications tab -> verify failure card + Retry action recover cleanly
    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_tab_notifications").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_notif_auto_issues_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_notif_auto_issue_$campaignId").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_notif_auto_retry_$campaignId").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      viewModel.notificationCampaigns.value.firstOrNull { it.id == campaignId }?.status ==
        NotificationCampaignStatus.ACCEPTED_BY_FCM
    }
    composeTestRule.waitForIdle()

    assertTrue(viewModel.autoNotificationFailures.value.isEmpty())
    assertEquals(1, repo.researchPapers.value.count { it.id == "rp_timeout_case" })
  }

  @Test
  fun `network exception during dispatch preserves published syllabus surfaces failure and retries without duplicate content`() = runTest {
    var shouldThrow = true
    val networkFailingDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        if (shouldThrow) {
          throw IOException("Network is unreachable")
        }
        return PushCampaignDispatchResult.Processed(
          status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
          targetUserCount = 2,
          inboxWrittenCount = 2,
          fcmAcceptedCount = 2,
          fcmFailedCount = 0,
          invalidTokensCleanedCount = 0
        )
      }
    }

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      pushNotificationDispatcher = networkFailingDispatcher
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    val sylRes = repo.saveSyllabusEntrySuspend(
      SyllabusInput(
        id = "syl_offline_case",
        programme = SyllabusProgrammeType.BSC,
        semester = 3,
        semesters = listOf(3),
        title = "Sem 3 Medical-Surgical Nursing Syllabus",
        status = SyllabusStatus.PUBLISHED
      )
    )
    assertTrue(sylRes.isSuccess)
    repo.awaitPendingAutoNotifications()

    // Syllabus was published independently despite network exception during dispatch
    assertEquals(1, repo.syllabusEntries.value.count { it.id == "syl_offline_case" })

    val campaignId = NotificationEventIds.forSyllabusPublication("syl_offline_case")
    assertTrue(repo.pushNotifications.autoNotificationFailures.value.any { it.campaignId == campaignId })
    assertTrue(
      repo.pushNotifications.autoNotificationFailures.value.first { it.campaignId == campaignId }
        .errorMessage.contains("Network is unreachable")
    )

    // Restore network and retry through ViewModel -> succeeds once with zero duplicate syllabus or notifications
    shouldThrow = false
    val retryOutcome = viewModel.retryAutoNotificationIssueSuspend(campaignId)
    assertTrue(retryOutcome.isSuccess)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, retryOutcome.getOrNull()?.status)
    assertEquals(1, repo.syllabusEntries.value.count { it.id == "syl_offline_case" })
    assertTrue(viewModel.autoNotificationFailures.value.isEmpty())

    assertTrue(repo.login(sem3Student.email, "password123").isSuccess)
    assertEquals(1, repo.pushNotifications.userNotifications.value.count { it.campaignId == campaignId })
  }

  @Test
  fun `stranded QUEUED campaign recovers safely via batch recovery without duplicate campaigns or inbox notifications`() = runTest {
    var currentNow = 200_000L
    val dispatchCount = AtomicInteger(0)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      nowMillisProvider = { currentNow },
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          dispatchCount.incrementAndGet()
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 2,
            inboxWrittenCount = 2,
            fcmAcceptedCount = 2,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0
          )
        }
      }
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    val strandedId = NotificationEventIds.forPyqPublication("pyq_stranded_2025")
    repo.pushNotifications.upsertLocalCampaignForTesting(
      NotificationCampaign(
        id = strandedId,
        eventKey = strandedId,
        title = "New PYQ Paper: Sem 3 Anatomy 2025",
        body = "PYQ available now.",
        category = NotificationCategory.NEW_PYQ_PAPER,
        targetMode = NotificationTargetMode.SEMESTER_WISE,
        audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS,
        targetSemesters = listOf(3),
        contentId = "pyq_stranded_2025",
        contentTitle = "Sem 3 Anatomy 2025",
        universityId = PyqCatalog.universities.first().id,
        isAutomatic = true,
        createdByUid = adminUser.id,
        createdByName = adminUser.fullName,
        status = NotificationCampaignStatus.QUEUED,
        createdAtMillis = 150_000L,
        updatedAtMillis = 150_000L // aged 50s >= 15s threshold
      )
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = viewModel.notificationCampaigns.value,
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.failure(IllegalStateException("unused")) },
          onRetryCampaign = { id -> viewModel.retryNotificationCampaignSuspend(id) },
          onFeedback = { _, _ -> },
          autoNotificationFailures = viewModel.autoNotificationFailures.value,
          isRecoveringStranded = viewModel.isRecoveringStrandedCampaigns.value,
          onRetryAutoNotificationIssue = { id -> viewModel.retryAutoNotificationIssueSuspend(id) },
          onRecoverStrandedCampaigns = { viewModel.recoverStrandedQueuedCampaignsSuspend(includeFailedAutomatic = true) },
          nowMillisProvider = { currentNow }
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_auto_issues_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_notif_recover_stranded_btn").assertIsDisplayed()

    // Execute safe stranded recovery twice -> dispatches once total
    val firstRecover = viewModel.recoverStrandedQueuedCampaignsSuspend(includeFailedAutomatic = true)
    assertTrue(firstRecover.isSuccess)
    assertEquals(1, firstRecover.getOrThrow().size)
    assertEquals(1, dispatchCount.get())

    val secondRecover = viewModel.recoverStrandedQueuedCampaignsSuspend(includeFailedAutomatic = true)
    assertTrue(secondRecover.isSuccess)
    assertTrue(secondRecover.getOrThrow().isEmpty())
    assertEquals(1, dispatchCount.get())

    // Student received exactly 1 inbox entry
    assertTrue(repo.login(sem3Student.email, "password123").isSuccess)
    assertEquals(1, repo.pushNotifications.userNotifications.value.count { it.campaignId == strandedId })
  }

  @Test
  fun `active PROCESSING under 90s refuses retry while stale PROCESSING over 90s recovers and concurrent dispatches deduplicate`() = runBlocking {
    var currentNow = 100_000L
    val dispatchCalls = AtomicInteger(0)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      nowMillisProvider = { currentNow },
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          dispatchCalls.incrementAndGet()
          delay(25)
          return PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 3,
            inboxWrittenCount = 3,
            fcmAcceptedCount = 3,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0
          )
        }
      }
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    val processingId = "pub_book_active_lock"
    val processingCampaign = NotificationCampaign(
      id = processingId,
      eventKey = processingId,
      title = "New Book: Fundamentals of Nursing",
      body = "Updated edition",
      category = NotificationCategory.NEW_BOOK,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      contentId = "active_lock",
      contentTitle = "Fundamentals of Nursing",
      isAutomatic = true,
      createdByUid = adminUser.id,
      createdByName = adminUser.fullName,
      status = NotificationCampaignStatus.PROCESSING,
      attemptCount = 1,
      createdAtMillis = 100_000L,
      updatedAtMillis = 100_000L
    )
    repo.pushNotifications.upsertLocalCampaignForTesting(processingCampaign)

    // Even if snapshot sync carries server PROCESSING, never downgrade it to FAILED
    repo.pushNotifications.applyRemoteCampaignSnapshots(listOf(processingCampaign))

    // At t = 189_999L (89.999s < 90s): active PROCESSING MUST NOT be retried
    currentNow = 189_999L
    val activeRetry = repo.pushNotifications.retryCampaignSuspend(processingId)
    assertTrue(activeRetry.isFailure)
    val activeRecover = repo.pushNotifications.recoverStrandedQueuedCampaignsSuspend(includeFailedAutomatic = true)
    assertTrue(activeRecover.isSuccess)
    assertTrue(activeRecover.getOrThrow().isEmpty())
    assertEquals(0, dispatchCalls.get())

    // Verify Admin UI hides retry button while < 90s
    val clockTick = mutableStateOf(189_999L)
    composeTestRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = listOf(processingCampaign),
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.failure(IllegalStateException("unused")) },
          onRetryCampaign = { id -> repo.pushNotifications.retryCampaignSuspend(id) },
          onFeedback = { _, _ -> },
          nowMillisProvider = { clockTick.value }
        )
      }
    }
    composeTestRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_campaign_$processingId"))
    composeTestRule.onNodeWithTag("admin_notif_retry_$processingId").assertDoesNotExist()
    composeTestRule.onNodeWithText("Processing on server (< 90s active lock)", substring = true).assertIsDisplayed()

    // Advance clock to t = 190_000L (90.000s >= 90s): stale recovery button appears & succeeds
    currentNow = 190_000L
    composeTestRule.runOnUiThread { clockTick.value = 190_000L }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_retry_$processingId"))
    composeTestRule.onNodeWithTag("admin_notif_retry_$processingId").assertIsDisplayed()

    val staleRetry = repo.pushNotifications.retryCampaignSuspend(processingId)
    assertTrue(staleRetry.isSuccess)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, staleRetry.getOrNull()?.status)
    assertEquals(1, dispatchCalls.get())

    // Concurrent calls for the same book campaign serialize via Mutex and send only once total
    val concurrentBook = Book(
      id = "book_concurrent_mutex",
      title = "Concurrent Safety Textbook",
      author = "Dr. Rao",
      edition = "1st Ed",
      categoryId = "cat_med",
      categoryName = "Medical-Surgical Nursing",
      semesters = listOf(1),
      description = "Concurrent mutex check",
      publisher = "Nursing Hub",
      year = "2026",
      pages = 300,
      isbn = "978-0-00-000001-1"
    )
    val callsBeforeConcurrent = dispatchCalls.get()
    val results = listOf(
      async { repo.pushNotifications.emitBookPublishedCampaignSuspend(concurrentBook) },
      async { repo.pushNotifications.emitBookPublishedCampaignSuspend(concurrentBook) }
    ).awaitAll()
    assertTrue(results.all { it.isSuccess })
    assertEquals(callsBeforeConcurrent + 1, dispatchCalls.get())

    val concurrentCampId = NotificationEventIds.forBookPublication("book_concurrent_mutex")
    assertEquals(1, repo.pushNotifications.campaigns.value.count { it.id == concurrentCampId })
    assertTrue(repo.login(sem1Student.email, "password123").isSuccess)
    assertEquals(1, repo.pushNotifications.userNotifications.value.count { it.campaignId == concurrentCampId })
  }

  @Test
  fun `manual announcement campaigns continue to fail honestly and succeed on manual retry unchanged`() = runTest {
    var manualAttempt = 0
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = testUsers,
      pushNotificationDispatcher = object : PushNotificationDispatcher {
        override suspend fun dispatchCampaign(
          campaignId: String,
          firebaseIdToken: String?,
          isRetry: Boolean
        ): PushCampaignDispatchResult {
          manualAttempt += 1
          return if (manualAttempt == 1) {
            PushCampaignDispatchResult.Failed("Temporary 503 from FCM", retryable = true)
          } else {
            PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 1,
              inboxWrittenCount = 1,
              fcmAcceptedCount = 1,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0
            )
          }
        }
      }
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    val created = viewModel.createManualNotificationCampaignSuspend(
      title = "Clinical Posting Update",
      body = "Semester 3 students report at 8 AM.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.SEMESTER_WISE,
      audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS,
      targetSemesters = listOf(3)
    )
    assertTrue(created.isSuccess)
    val camp = created.getOrThrow()
    assertEquals(NotificationCampaignStatus.FAILED, camp.status)
    assertFalse(camp.isAutomatic)
    assertTrue(viewModel.autoNotificationFailures.value.isEmpty())

    val retried = viewModel.retryNotificationCampaignSuspend(camp.id)
    assertTrue(retried.isSuccess)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, retried.getOrNull()?.status)
    assertTrue(repo.login(sem3Student.email, "password123").isSuccess)
    assertEquals(1, repo.pushNotifications.userNotifications.value.count { it.campaignId == camp.id })
  }
}
