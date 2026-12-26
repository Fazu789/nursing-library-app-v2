package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.NursingRepository
import com.example.data.ResearchPaperInput
import com.example.data.SyllabusInput
import com.example.data.model.Book
import com.example.data.model.PendingResource
import com.example.data.model.PreviousYearPaperInput
import com.example.data.model.PreviousYearPaperStatus
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationDeepLink
import com.example.data.notifications.NotificationEventIds
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.data.notifications.PushNotificationRepository
import com.example.data.notifications.UserNotificationSettings
import com.example.ui.MainTab
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.AdminNotificationManagementSection
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.NotificationHistoryScreen
import com.example.ui.screens.NotificationSettingsScreen
import com.example.ui.screens.TeacherDashboardScreen
import com.example.ui.theme.MyApplicationTheme
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.test.runTest
import com.example.data.FirebaseConfig
import com.example.data.PdfVerificationStatus
import com.example.data.PyqCatalog
import com.example.data.notifications.HttpPushNotificationDispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class PushNotificationSystemRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val sem1Student = UserAccount(
    id = "stu_sem1",
    fullName = "Aisha Sem 1",
    email = "aisha.sem1@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 1,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val sem3Student = UserAccount(
    id = "stu_sem3",
    fullName = "Rohan Sem 3",
    email = "rohan.sem3@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 3,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val sem6Student = UserAccount(
    id = "stu_sem6",
    fullName = "Meera Sem 6",
    email = "meera.sem6@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 6,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val teacherSub3 = UserAccount(
    id = "tea_sub3",
    fullName = "Prof. Kavita",
    email = "kavita.teacher@nursing.org",
    role = UserRole.TEACHER,
    course = "M.Sc. Nursing",
    semesterOrYear = 1,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val teacherSub8 = UserAccount(
    id = "tea_sub8",
    fullName = "Prof. Arvind",
    email = "arvind.teacher@nursing.org",
    role = UserRole.TEACHER,
    course = "M.Sc. Nursing",
    semesterOrYear = 1,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val adminUser = TestFixtures.testAdmin

  private val multiUserList = listOf(
    adminUser,
    sem1Student,
    sem3Student,
    sem6Student,
    teacherSub3,
    teacherSub8
  )

  @Test
  fun `automatic publication triggers only on publish never on drafts or edits and enforces semester targeting`() = runTest {
    val pendingEducator = PendingResource(
      id = "edu_res_99",
      title = "Educator Pediatric Nursing Notes",
      author = "Clinical Educator",
      suggestedCategory = "Child Health Nursing",
      assignedSemesters = listOf(5),
      botDetectedDate = "2026-11-28",
      fileSize = "4.2 MB",
      extractedCaption = "Pediatric clinical procedures",
      submittedByRole = UserRole.TEACHER,
      submittedByName = "Clinical Educator"
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = multiUserList,
      initialPendingResources = listOf(pendingEducator)
    )

    // Configure teacher subscribed semesters via their own authenticated sessions:
    // Kavita -> Sem 3; Arvind -> Sem 8
    assertTrue(repo.login(teacherSub3.email, "password123").isSuccess)
    assertTrue(
      repo.pushNotifications.saveNotificationSettingsSuspend(
        UserNotificationSettings(subscribedSemesters = listOf(3))
      ).isSuccess
    )
    assertTrue(repo.login(teacherSub8.email, "password123").isSuccess)
    assertTrue(
      repo.pushNotifications.saveNotificationSettingsSuspend(
        UserNotificationSettings(subscribedSemesters = listOf(8))
      ).isSuccess
    )

    // Switch to Admin for publishing tests
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)

    // Pending educator resource must NOT have created a campaign before approval
    assertEquals(0, repo.pushNotifications.campaigns.value.size)

    // 1. Draft Research Paper -> MUST NOT trigger any notification campaign
    val draftPaperInput = ResearchPaperInput(
      id = "rp_draft_1",
      title = "Draft ICU Sepsis Study",
      authors = "Dr. S. Nair",
      publicationYear = 2026,
      journal = "Indian Journal of Nursing",
      abstractText = "Draft abstract",
      keywords = listOf("ICU", "Sepsis"),
      subject = "Critical Care Nursing",
      status = ResearchPaperStatus.DRAFT,
      researchType = ResearchType.ORIGINAL_STUDY
    )
    val savedDraftPaper = repo.saveResearchPaperSuspend(draftPaperInput)
    assertTrue(savedDraftPaper.isSuccess)
    repo.awaitPendingAutoNotifications()
    assertEquals(0, repo.pushNotifications.campaigns.value.size)

    // 2. Publish Research Paper -> MUST trigger exactly 1 notification campaign
    assertTrue(repo.setResearchPaperStatusSuspend("rp_draft_1", ResearchPaperStatus.PUBLISHED).isSuccess)
    repo.awaitPendingAutoNotifications()
    assertEquals(1, repo.pushNotifications.campaigns.value.size)
    val rpCampaign = repo.pushNotifications.campaigns.value.first()
    assertEquals(NotificationEventIds.forResearchPaperPublication("rp_draft_1"), rpCampaign.id)
    assertEquals(NotificationCategory.NEW_RESEARCH_PAPER, rpCampaign.category)

    // 3. Editing already-published Research Paper MUST NOT create a duplicate campaign
    assertTrue(
      repo.saveResearchPaperSuspend(
        draftPaperInput.copy(title = "Edited ICU Sepsis Study", status = ResearchPaperStatus.PUBLISHED)
      ).isSuccess
    )
    repo.awaitPendingAutoNotifications()
    assertEquals(1, repo.pushNotifications.campaigns.value.size)

    // 4. Draft Syllabus -> NO notification; Publish B.Sc. Sem 3 Syllabus -> targeted to Sem 3 + teacherSub3 only
    val sem3SyllabusInput = SyllabusInput(
      id = "syl_bsc_sem3_pharm",
      programme = SyllabusProgrammeType.BSC,
      semester = 3,
      semesters = listOf(3),
      title = "B.Sc. Nursing Semester 3 Pharmacology Syllabus",
      status = SyllabusStatus.DRAFT
    )
    assertTrue(repo.saveSyllabusEntrySuspend(sem3SyllabusInput).isSuccess)
    repo.awaitPendingAutoNotifications()
    assertEquals(1, repo.pushNotifications.campaigns.value.size)

    assertTrue(repo.setSyllabusStatusSuspend("syl_bsc_sem3_pharm", SyllabusStatus.PUBLISHED).isSuccess)
    repo.awaitPendingAutoNotifications()
    assertEquals(2, repo.pushNotifications.campaigns.value.size)
    val sylCampaign = repo.pushNotifications.campaigns.value.first {
      it.id == NotificationEventIds.forSyllabusPublication("syl_bsc_sem3_pharm")
    }
    assertEquals(listOf(3), sylCampaign.targetSemesters)

    // Verify Sem 3 Student received it, Sem 1 Student did NOT
    assertTrue(repo.login(sem3Student.email, "password123").isSuccess)
    assertTrue(repo.pushNotifications.userNotifications.value.any { it.campaignId == sylCampaign.id })

    assertTrue(repo.login(sem1Student.email, "password123").isSuccess)
    assertFalse(repo.pushNotifications.userNotifications.value.any { it.campaignId == sylCampaign.id })

    // Verify Teacher subscribed to Sem 3 received it, Teacher subscribed to Sem 8 did NOT
    assertTrue(repo.login(teacherSub3.email, "password123").isSuccess)
    assertTrue(repo.pushNotifications.userNotifications.value.any { it.campaignId == sylCampaign.id })

    assertTrue(repo.login(teacherSub8.email, "password123").isSuccess)
    assertFalse(repo.pushNotifications.userNotifications.value.any { it.campaignId == sylCampaign.id })

    // 5. Publish Book + PYQ Paper + Approve Pending Educator Resource
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    val book = Book(
      id = "book_sem6_obg",
      title = "Midwifery & Obstetrical Nursing",
      author = "D. C. Dutta",
      edition = "9th Edition",
      categoryId = "cat_obg",
      categoryName = "Midwifery & OBG Nursing",
      semesters = listOf(6),
      description = "Sem 6 OBG reference",
      publisher = "Jaypee Brothers",
      year = "2025",
      pages = 680,
      isbn = "978-93-5270-001-1"
    )
    repo.addBook(book)
    repo.awaitPendingAutoNotifications()
    assertTrue(
      repo.pushNotifications.campaigns.value.any {
        it.id == NotificationEventIds.forBookPublication("book_sem6_obg")
      }
    )

    val pyqInput = PreviousYearPaperInput(
      id = "pyq_sem6_2025",
      universityId = PyqCatalog.universities.first().id,
      semester = 6,
      subjectId = PyqCatalog.subjectsForSemester(6).first().id,
      examYear = 2025,
      title = "Sem 6 OBG 2025 Previous Year Paper",
      googleDriveLink = "https://drive.google.com/file/d/1SamplePyqDriveFileId12345/view?usp=sharing",
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = PreviousYearPaperStatus.PUBLISHED
    )
    val savedPyq = repo.savePreviousYearPaperSuspend(pyqInput)
    assertTrue(savedPyq.isSuccess)
    repo.awaitPendingAutoNotifications()
    assertTrue(
      repo.pushNotifications.campaigns.value.any {
        it.id == NotificationEventIds.forPyqPublication("pyq_sem6_2025")
      }
    )

    // Educator pending resource triggers ONLY upon Admin approval
    val beforeApproveCount = repo.pushNotifications.campaigns.value.size
    assertTrue(repo.approvePendingResourceSuspend("edu_res_99").isSuccess)
    repo.awaitPendingAutoNotifications()
    assertEquals(beforeApproveCount + 1, repo.pushNotifications.campaigns.value.size)
  }

  @Test
  fun `per user notification preferences block opted out categories and master switch blocks all`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = multiUserList
    )

    // Sem 3 student disables Books only; Sem 1 student disables Master switch
    assertTrue(repo.login(sem3Student.email, "password123").isSuccess)
    assertTrue(
      repo.pushNotifications.saveNotificationSettingsSuspend(
        UserNotificationSettings(masterEnabled = true, booksEnabled = false, announcementsEnabled = true)
      ).isSuccess
    )
    assertTrue(repo.login(sem1Student.email, "password123").isSuccess)
    assertTrue(
      repo.pushNotifications.saveNotificationSettingsSuspend(
        UserNotificationSettings(masterEnabled = false)
      ).isSuccess
    )

    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    val bookCampaignRes = repo.pushNotifications.createManualCampaignSuspend(
      title = "New Textbook Alert",
      body = "Check out the new Nursing Foundation book.",
      category = NotificationCategory.NEW_BOOK,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(bookCampaignRes.isSuccess)
    val bookCampId = bookCampaignRes.getOrThrow().id

    val announcementRes = repo.pushNotifications.createManualCampaignSuspend(
      title = "Exam Schedule Notice",
      body = "Final exam timetable has been posted.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(announcementRes.isSuccess)
    val annCampId = announcementRes.getOrThrow().id

    // Sem 3 student: no book notification, YES announcement notification
    assertTrue(repo.login(sem3Student.email, "password123").isSuccess)
    val sem3Ids = repo.pushNotifications.userNotifications.value.map { it.campaignId }
    assertFalse(bookCampId in sem3Ids)
    assertTrue(annCampId in sem3Ids)

    // Sem 1 student (master disabled): 0 notifications
    assertTrue(repo.login(sem1Student.email, "password123").isSuccess)
    assertTrue(repo.pushNotifications.userNotifications.value.isEmpty())

    // Sem 6 student (defaults enabled): BOTH notifications
    assertTrue(repo.login(sem6Student.email, "password123").isSuccess)
    val sem6Ids = repo.pushNotifications.userNotifications.value.map { it.campaignId }
    assertTrue(bookCampId in sem6Ids)
    assertTrue(annCampId in sem6Ids)
  }

  @Test
  fun `admin notification management UI supports composer preview honest backend status and safe retry`() {
    var dispatchAttempts = 0
    val controlledDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        dispatchAttempts += 1
        return if (dispatchAttempts == 1) {
          PushCampaignDispatchResult.Failed(
            errorMessage = "Simulated transient FCM timeout",
            retryable = true
          )
        } else {
          PushCampaignDispatchResult.Processed(
            status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
            targetUserCount = 2,
            inboxWrittenCount = 2,
            fcmAcceptedCount = 2,
            fcmFailedCount = 0,
            invalidTokensCleanedCount = 0
          )
        }
      }
    }

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = multiUserList,
      pushNotificationDispatcher = controlledDispatcher
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    // Open Tab 9: Notifications
    composeTestRule.onNodeWithTag("admin_tab_notifications").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_section_title").assertIsDisplayed()

    // Fill title and body first (top of composer card)
    composeTestRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_composer_card"))
    composeTestRule.onNodeWithTag("admin_notif_title_input")
      .performTextReplacement("Clinical Posting Update")
    composeTestRule.onNodeWithTag("admin_notif_body_input")
      .performTextReplacement("Semester 3 ICU clinical orientation starts Monday at 8:00 AM.")

    // Scroll composer into full view, switch to Semester-Wise, and pick Sem 3
    composeTestRule.onNodeWithTag("admin_notif_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_mode_semester").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_sem_3").performClick()
    composeTestRule.waitForIdle()

    // Preview notification before sending
    composeTestRule.onNodeWithTag("admin_notif_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_preview_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_preview_dialog").assertIsDisplayed()
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("admin_notif_preview_dialog")) and
        hasText("Clinical Posting Update")
    ).assertIsDisplayed()

    // Send from Preview dialog (first attempt fails honestly -> status FAILED, retry button visible)
    composeTestRule.onNodeWithTag("admin_notif_confirm_send_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      viewModel.notificationCampaigns.value.isNotEmpty()
    }
    composeTestRule.waitForIdle()

    val campaign = viewModel.notificationCampaigns.value.firstOrNull()
    assertNotNull(campaign)
    campaign!!
    assertEquals(NotificationCampaignStatus.FAILED, campaign.status)
    assertEquals(listOf(3), campaign.targetSemesters)

    // Scroll to campaign card and verify honest FAILED badge + Retry button
    composeTestRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_campaign_${campaign.id}"))
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("admin_notif_status_${campaign.id}")) and hasText("FAILED"),
      useUnmergedTree = true
    ).assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_notif_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_notif_retry_${campaign.id}").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      viewModel.notificationCampaigns.value.firstOrNull { it.id == campaign.id }?.status ==
        NotificationCampaignStatus.ACCEPTED_BY_FCM
    }
    composeTestRule.waitForIdle()

    val retried = viewModel.notificationCampaigns.value.first { it.id == campaign.id }
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, retried.status)
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("admin_notif_status_${campaign.id}")) and hasText("ACCEPTED BY FCM"),
      useUnmergedTree = true
    ).assertIsDisplayed()
  }

  @Test
  fun `student notification history teacher badge settings and deep link routing with auth deferral and logout safety`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = multiUserList
    )
    val viewModel = NursingViewModel(repo)

    // Admin sends a manual announcement to all students & teachers
    assertTrue(viewModel.login(adminUser.email, "adminPass123").isSuccess)
    val sendRes = repo.pushNotifications.createManualCampaignSuspend(
      title = "Library Maintenance Notice",
      body = "PDF indexing runs tonight from 11 PM to 11:15 PM.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(sendRes.isSuccess)
    val campId = sendRes.getOrThrow().id

    // Teacher logs in -> Teacher Dashboard shows unread badge "1"
    assertTrue(viewModel.login(teacherSub3.email, "password123").isSuccess)
    assertEquals(1, viewModel.unreadPushNotificationCount.value)

    val screenState = mutableStateOf("teacher")
    val darkThemeState = mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = darkThemeState.value) {
        when (screenState.value) {
          "teacher" -> TeacherDashboardScreen(
            viewModel = viewModel,
            onBack = {},
            onOpenNotifications = { screenState.value = "history" }
          )
          "history" -> NotificationHistoryScreen(
            viewModel = viewModel,
            onBackClick = { screenState.value = "teacher" },
            onOpenSettings = { screenState.value = "settings" }
          )
          "settings" -> NotificationSettingsScreen(
            viewModel = viewModel,
            onBackClick = { screenState.value = "history" }
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // Teacher top bar notification bell & badge visible
    composeTestRule.onNodeWithTag("teacher_notification_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("teacher_notification_badge").assertIsDisplayed()
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("teacher_notification_badge")) and hasText("1"),
      useUnmergedTree = true
    ).assertIsDisplayed()

    // Tap bell -> Notification History screen opens and shows item
    composeTestRule.onNodeWithTag("teacher_notification_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notifications_history_list").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notification_item_$campId").assertIsDisplayed()

    // Mark all read -> unread count drops to 0
    composeTestRule.onNodeWithTag("notifications_mark_all_read_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(0, viewModel.unreadPushNotificationCount.value)

    // Open Notification Settings in Dark Mode and toggle Books off + subscribe Sem 5
    composeTestRule.runOnUiThread { darkThemeState.value = true }
    composeTestRule.onNodeWithTag("notifications_settings_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notif_pref_master_switch").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notif_pref_books_switch").performClick()
    composeTestRule.onNodeWithTag("notif_settings_list")
      .performScrollToNode(hasTestTag("notif_teacher_semester_prefs_card"))
    composeTestRule.onNodeWithTag("notif_pref_semester_5").performClick()
    composeTestRule.waitForIdle()
    assertFalse(viewModel.notificationSettings.value.booksEnabled)
    assertTrue(5 in viewModel.notificationSettings.value.subscribedSemesters)

    // Logout clears active user's notifications & unread count cleanly (Guest safety)
    viewModel.logout()
    assertNull(viewModel.currentUser.value)
    assertTrue(viewModel.pushNotifications.value.isEmpty())
    assertEquals(0, viewModel.unreadPushNotificationCount.value)

    // Deep-link while logged out -> deferred until authenticated
    val deletedBookDeepLink = NotificationDeepLink(
      category = NotificationCategory.NEW_BOOK,
      contentId = "book_nonexistent_999",
      contentTitle = "Removed Book"
    )
    viewModel.queueNotificationDeepLink(deletedBookDeepLink)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertNull(viewModel.deepLinkUnavailableMessage.value)

    // Sign in as Student -> deferred deep link executes and safely handles deleted book
    assertTrue(viewModel.login(sem3Student.email, "password123").isSuccess)
    viewModel.consumePendingNotificationDeepLinkIfAuthenticated()
    assertNotNull(viewModel.deepLinkUnavailableMessage.value)
    assertEquals(MainTab.LIBRARY, viewModel.currentTab.value)
    viewModel.dismissDeepLinkUnavailableMessage()

    // Announcement deep link opens announcement dialog cleanly
    viewModel.openNotificationDeepLink(
      NotificationDeepLink(
        category = NotificationCategory.ANNOUNCEMENT,
        contentTitle = "Clinical Exam Update",
        messageBody = "Bring clinical logbooks tomorrow.",
        notificationId = campId
      )
    )
    assertEquals("Clinical Exam Update", viewModel.activeAnnouncementDialog.value?.contentTitle)
  }

  @Test
  fun `firestore campaign error classifier distinguishes error codes without exposing private user data`() {
    val permRules = PushNotificationRepository.classifyCampaignFirestoreError(
      code = FirebaseFirestoreException.Code.PERMISSION_DENIED,
      hasAuthUser = true,
      authMatchesProfile = true,
      isActiveAdmin = true
    )
    assertEquals("PERMISSION_DENIED", permRules.code)
    assertTrue(permRules.userFacingMessage.contains("[PERMISSION_DENIED]"))
    assertTrue(permRules.userFacingMessage.contains("firestore.rules"))
    assertTrue(permRules.userFacingMessage.contains("nursing-library-79f9f"))
    assertTrue(permRules.logMessage.contains("collectionPath") || permRules.logMessage.contains("/notification_campaigns"))
    assertFalse(permRules.logMessage.contains("@"))

    val permNonAdmin = PushNotificationRepository.classifyCampaignFirestoreError(
      code = FirebaseFirestoreException.Code.PERMISSION_DENIED,
      hasAuthUser = true,
      authMatchesProfile = true,
      isActiveAdmin = false
    )
    assertTrue(permNonAdmin.userFacingMessage.contains("Only verified active Administrators"))

    val unauth = PushNotificationRepository.classifyCampaignFirestoreError(
      code = FirebaseFirestoreException.Code.UNAUTHENTICATED,
      hasAuthUser = false,
      authMatchesProfile = false,
      isActiveAdmin = true
    )
    assertEquals("UNAUTHENTICATED", unauth.code)
    assertTrue(unauth.userFacingMessage.contains("[UNAUTHENTICATED]"))

    val indexErr = PushNotificationRepository.classifyCampaignFirestoreError(
      code = FirebaseFirestoreException.Code.FAILED_PRECONDITION,
      hasAuthUser = true,
      authMatchesProfile = true,
      isActiveAdmin = true
    )
    assertEquals("FAILED_PRECONDITION", indexErr.code)
    assertTrue(indexErr.userFacingMessage.contains("[FAILED_PRECONDITION]"))

    val networkErr = PushNotificationRepository.classifyCampaignFirestoreError(
      code = FirebaseFirestoreException.Code.UNAVAILABLE,
      hasAuthUser = true,
      authMatchesProfile = true,
      isActiveAdmin = true
    )
    assertEquals("UNAVAILABLE", networkErr.code)
    assertTrue(networkErr.userFacingMessage.contains("[UNAVAILABLE]"))
  }

  @Test
  fun `campaign refresh strictly gates on verified active admin and matching Firebase Auth UID`() = runTest {
    var activeUser: UserAccount? = sem3Student
    var activeAuthUid: String? = sem3Student.id

    val pushRepo = PushNotificationRepository(
      useCloudBackend = true,
      currentUserProvider = { activeUser },
      authUidProvider = { activeAuthUid }
    )

    // 1. Non-admin (Student) -> blocked with PERMISSION_DENIED before querying Firestore
    val studentRes = pushRepo.refreshCampaignsSuspend()
    assertTrue(studentRes.isFailure)
    assertTrue(pushRepo.campaignsError.value.orEmpty().contains("[PERMISSION_DENIED]"))

    // 2. Deactivated Admin -> blocked with PERMISSION_DENIED
    activeUser = adminUser.copy(isActive = false)
    activeAuthUid = adminUser.id
    val inactiveAdminRes = pushRepo.refreshCampaignsSuspend()
    assertTrue(inactiveAdminRes.isFailure)
    assertTrue(pushRepo.campaignsError.value.orEmpty().contains("[PERMISSION_DENIED]"))

    // 3. Active Admin with missing FirebaseAuth session -> blocked with UNAUTHENTICATED
    activeUser = adminUser.copy(isActive = true)
    activeAuthUid = null
    val noAuthRes = pushRepo.refreshCampaignsSuspend()
    assertTrue(noAuthRes.isFailure)
    assertTrue(pushRepo.campaignsError.value.orEmpty().contains("[UNAUTHENTICATED]"))

    // 4. Active Admin with mismatched FirebaseAuth UID -> blocked with UNAUTHENTICATED
    activeAuthUid = "different_uid"
    val mismatchRes = pushRepo.refreshCampaignsSuspend()
    assertTrue(mismatchRes.isFailure)
    assertTrue(pushRepo.campaignsError.value.orEmpty().contains("[UNAUTHENTICATED]"))
  }

  @Test
  fun `admin notification section displays diagnostic error card without misleading empty state and invokes retry`() {
    var retryCount = 0
    val diagnosticError =
      "[PERMISSION_DENIED] Firestore rejected access to /notification_campaigns. Deploy the latest firestore.rules to Firebase project nursing-library-79f9f."

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = emptyList(),
          isLoading = false,
          errorMessage = diagnosticError,
          isVerifiedAdmin = true,
          onRefresh = { retryCount++ },
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.failure(IllegalStateException("unused")) },
          onRetryCampaign = { Result.failure(IllegalStateException("unused")) },
          onFeedback = { _, _ -> }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_error_card"))
    composeTestRule.onNodeWithTag("admin_notif_error_card").assertIsDisplayed()
    composeTestRule.onNodeWithText("Firestore Campaign Access Error").assertIsDisplayed()
    composeTestRule.onNodeWithText(diagnosticError, substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_notif_empty_state").assertDoesNotExist()

    composeTestRule.onNodeWithTag("admin_notif_retry_btn").performClick()
    assertEquals(1, retryCount)
  }

  @Test
  fun `push dispatch endpoint is configured and HttpPushNotificationDispatcher handles success partial failure and backend errors`() = runTest {
    val expectedEndpoint = "https://holy-dust-67cdnursing-library-push.indobond345.workers.dev/dispatch-campaign"
    assertEquals(expectedEndpoint, FirebaseConfig.PUSH_NOTIFICATION_DISPATCH_ENDPOINT)
    assertTrue(FirebaseConfig.isPushNotificationDispatchConfigured())

    var capturedUrl = ""
    var capturedAuthHeader = ""
    var capturedBody = ""
    var mockStatusCode = 200
    var mockResponseJson = ""

    val mockClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val req = chain.request()
        capturedUrl = req.url.toString()
        capturedAuthHeader = req.header("Authorization").orEmpty()
        val buf = Buffer()
        req.body?.writeTo(buf)
        capturedBody = buf.readUtf8()
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(mockStatusCode)
          .message("Mock")
          .body(mockResponseJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
          .build()
      }
      .build()

    val dispatcher = HttpPushNotificationDispatcher(client = mockClient)

    // 1. Missing Firebase ID token fails fast without issuing an unauthenticated call
    val missingToken = dispatcher.dispatchCampaign("camp_0", null, isRetry = false)
    assertTrue(missingToken is PushCampaignDispatchResult.Failed)
    assertEquals("", capturedUrl)

    // 2. Successful dispatch (ACCEPTED_BY_FCM)
    mockStatusCode = 200
    mockResponseJson = """
      {
        "ok": true,
        "campaignId": "camp_1",
        "status": "ACCEPTED_BY_FCM",
        "targetUserCount": 14,
        "inboxWrittenCount": 14,
        "fcmAcceptedCount": 12,
        "fcmFailedCount": 0,
        "invalidTokensCleanedCount": 0,
        "message": "Accepted by FCM for 12 device token(s) across 14 eligible recipient(s)."
      }
    """.trimIndent()
    val accepted = dispatcher.dispatchCampaign("camp_1", "admin-id-token-123", isRetry = false)
    assertEquals(expectedEndpoint, capturedUrl)
    assertEquals("Bearer admin-id-token-123", capturedAuthHeader)
    assertTrue(capturedBody.contains("\"campaignId\":\"camp_1\""))
    assertTrue(capturedBody.contains("\"retry\":false"))
    assertTrue(accepted is PushCampaignDispatchResult.Processed)
    val acceptedRes = accepted as PushCampaignDispatchResult.Processed
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, acceptedRes.status)
    assertEquals(14, acceptedRes.targetUserCount)
    assertEquals(14, acceptedRes.inboxWrittenCount)
    assertEquals(12, acceptedRes.fcmAcceptedCount)
    assertEquals(0, acceptedRes.fcmFailedCount)

    // 3. Partial failure dispatch (PARTIAL_FAILURE)
    mockStatusCode = 200
    mockResponseJson = """
      {
        "ok": true,
        "campaignId": "camp_2",
        "status": "PARTIAL_FAILURE",
        "targetUserCount": 10,
        "inboxWrittenCount": 10,
        "fcmAcceptedCount": 8,
        "fcmFailedCount": 2,
        "invalidTokensCleanedCount": 1,
        "message": "FCM accepted 8 token(s), failed 2 token(s), cleaned 1 invalid token(s)."
      }
    """.trimIndent()
    val partial = dispatcher.dispatchCampaign("camp_2", "admin-id-token-123", isRetry = true)
    assertTrue(capturedBody.contains("\"retry\":true"))
    assertTrue(partial is PushCampaignDispatchResult.Processed)
    val partialRes = partial as PushCampaignDispatchResult.Processed
    assertEquals(NotificationCampaignStatus.PARTIAL_FAILURE, partialRes.status)
    assertEquals(8, partialRes.fcmAcceptedCount)
    assertEquals(2, partialRes.fcmFailedCount)
    assertEquals(1, partialRes.invalidTokensCleanedCount)

    // 4. HTTP 200 FAILED response with error field
    mockStatusCode = 200
    mockResponseJson = """
      {
        "ok": false,
        "campaignId": "camp_3",
        "status": "FAILED",
        "error": "Failed listing /users (HTTP 500)."
      }
    """.trimIndent()
    val failed200 = dispatcher.dispatchCampaign("camp_3", "admin-id-token-123", isRetry = false)
    assertTrue(failed200 is PushCampaignDispatchResult.Processed)
    val failed200Res = failed200 as PushCampaignDispatchResult.Processed
    assertEquals(NotificationCampaignStatus.FAILED, failed200Res.status)
    assertEquals("Failed listing /users (HTTP 500).", failed200Res.message)

    // 5. HTTP 403 non-admin rejection & HTTP 401 unauthorized token
    mockStatusCode = 403
    mockResponseJson = """{"ok":false,"status":"FORBIDDEN","error":"Only active verified Administrators can dispatch push notification campaigns."}"""
    val forbidden = dispatcher.dispatchCampaign("camp_4", "student-id-token", isRetry = false)
    assertTrue(forbidden is PushCampaignDispatchResult.Failed)
    val forbiddenRes = forbidden as PushCampaignDispatchResult.Failed
    assertEquals(403, forbiddenRes.httpStatusCode)
    assertFalse(forbiddenRes.retryable)

    mockStatusCode = 401
    mockResponseJson = """{"ok":false,"status":"UNAUTHORIZED","error":"Invalid Firebase ID token: Token has expired."}"""
    val unauthorized = dispatcher.dispatchCampaign("camp_5", "expired-token", isRetry = false)
    assertTrue(unauthorized is PushCampaignDispatchResult.Failed)
    val unauthRes = unauthorized as PushCampaignDispatchResult.Failed
    assertEquals(401, unauthRes.httpStatusCode)
    assertTrue(unauthRes.retryable)

    // 6. HTTP 503 backend error
    mockStatusCode = 503
    mockResponseJson = """{"ok":false,"status":"FIRESTORE_ERROR","error":"Failed loading campaign (HTTP 503)."}"""
    val serverErr = dispatcher.dispatchCampaign("camp_6", "admin-id-token-123", isRetry = false)
    assertTrue(serverErr is PushCampaignDispatchResult.Failed)
    val serverErrRes = serverErr as PushCampaignDispatchResult.Failed
    assertEquals(503, serverErrRes.httpStatusCode)
    assertTrue(serverErrRes.retryable)

    // 7. HTTP 404 missing campaign in Worker V3 includes campaignId, host, and workerProject
    mockStatusCode = 404
    mockResponseJson = """{"ok":false,"status":"NOT_FOUND","code":"CAMPAIGN_NOT_FOUND","campaignId":"camp_missing_404","projectId":"nursing-library-79f9f","collection":"notification_campaigns","error":"Notification campaign not found."}"""
    val missingCampaign = dispatcher.dispatchCampaign("camp_missing_404", "admin-id-token-123", isRetry = false)
    assertTrue(missingCampaign is PushCampaignDispatchResult.Failed)
    val missingRes = missingCampaign as PushCampaignDispatchResult.Failed
    assertEquals(404, missingRes.httpStatusCode)
    assertFalse(missingRes.retryable)
    assertTrue(missingRes.errorMessage.contains("camp_missing_404"))
    assertTrue(missingRes.errorMessage.contains("workerProject=nursing-library-79f9f"))
    assertTrue(missingRes.errorMessage.contains("/notification_campaigns/camp_missing_404"))
    assertTrue(missingRes.errorMessage.contains("holy-dust-67cdnursing-library-push.indobond345.workers.dev"))

    // 8. HTTP 404 wrong endpoint URL (non-campaign 404 response) reports Worker endpoint not found
    mockStatusCode = 404
    mockResponseJson = """Not Found"""
    val missingEndpoint = dispatcher.dispatchCampaign("camp_endpoint_404", "admin-id-token-123", isRetry = false)
    assertTrue(missingEndpoint is PushCampaignDispatchResult.Failed)
    val endpointRes = missingEndpoint as PushCampaignDispatchResult.Failed
    assertEquals(404, endpointRes.httpStatusCode)
    assertFalse(endpointRes.retryable)
    assertTrue(endpointRes.errorMessage.contains("Worker endpoint not found"))
    assertTrue(endpointRes.errorMessage.contains("PUSH_NOTIFICATION_DISPATCH_ENDPOINT"))

    // 9. Non-JSON HTTP 200 response includes endpoint host & content type instead of raw "HTTP 200"
    mockStatusCode = 200
    mockResponseJson = "<html>Cloudflare Error</html>"
    val nonJson200 = dispatcher.dispatchCampaign("camp_html_200", "admin-id-token-123", isRetry = false)
    assertTrue(nonJson200 is PushCampaignDispatchResult.Failed)
    val nonJsonRes = nonJson200 as PushCampaignDispatchResult.Failed
    assertTrue(nonJsonRes.errorMessage.contains("non-JSON HTTP 200"))
    assertTrue(nonJsonRes.errorMessage.contains("holy-dust-67cdnursing-library-push.indobond345.workers.dev"))

    // 10. Permanent vs transient failure breakdown parsed cleanly when present
    mockStatusCode = 200
    mockResponseJson = """
      {
        "ok": true,
        "completed": true,
        "hasMore": false,
        "status": "PARTIAL_FAILURE",
        "targetUserCount": 84,
        "inboxWrittenCount": 84,
        "fcmAcceptedCount": 115,
        "fcmFailedCount": 2,
        "fcmPermanentFailedCount": 2,
        "fcmTransientFailedCount": 0,
        "invalidTokensCleanedCount": 2
      }
    """.trimIndent()
    val breakdown = dispatcher.dispatchCampaign("camp_breakdown", "admin-id-token-123", isRetry = false)
    assertTrue(breakdown is PushCampaignDispatchResult.Processed)
    val breakdownRes = breakdown as PushCampaignDispatchResult.Processed
    assertEquals(2, breakdownRes.fcmPermanentFailedCount)
    assertEquals(0, breakdownRes.fcmTransientFailedCount)
    assertEquals(2, breakdownRes.invalidTokensCleanedCount)

    // 11. DNS failure includes exact configured host
    val dnsClient = OkHttpClient.Builder()
      .addInterceptor {
        throw java.net.UnknownHostException("Unable to resolve host")
      }
      .build()
    val dnsDispatcher = HttpPushNotificationDispatcher(
      endpointUrlProvider = { FirebaseConfig.PUSH_NOTIFICATION_DISPATCH_ENDPOINT },
      client = dnsClient
    )
    val dnsRes = dnsDispatcher.dispatchCampaign("camp_dns", "admin-id-token-123", isRetry = false)
    assertTrue(dnsRes is PushCampaignDispatchResult.Failed)
    assertTrue((dnsRes as PushCampaignDispatchResult.Failed).errorMessage.contains("holy-dust-67cdnursing-library-push.indobond345.workers.dev"))
  }
}
