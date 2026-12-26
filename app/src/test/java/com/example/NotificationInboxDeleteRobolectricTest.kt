package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.data.NursingRepository
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.data.notifications.PushNotificationRepository
import com.example.data.notifications.UserInboxNotification
import com.example.ui.NursingViewModel
import com.example.ui.screens.NotificationHistoryScreen
import com.example.ui.theme.MyApplicationTheme
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class NotificationInboxDeleteRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val adminUser = TestFixtures.testAdmin

  private val studentA = UserAccount(
    id = "stu_del_a",
    fullName = "Ananya Sharma",
    email = "ananya.del@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 4,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val studentB = UserAccount(
    id = "stu_del_b",
    fullName = "Vikram Patel",
    email = "vikram.del@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 4,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val teacherUser = UserAccount(
    id = "tea_del_1",
    fullName = "Prof. Sunita Menon",
    email = "sunita.del@nursing.org",
    role = UserRole.TEACHER,
    course = "M.Sc. Nursing",
    semesterOrYear = 1,
    institution = "AIIMS Nursing College",
    isActive = true
  )

  private val inactiveStudent = UserAccount(
    id = "stu_del_inactive",
    fullName = "Inactive Student",
    email = "inactive.del@nursing.org",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    semesterOrYear = 2,
    institution = "AIIMS Nursing College",
    isActive = false
  )

  private val allTestUsers = listOf(adminUser, studentA, studentB, teacherUser, inactiveStudent)

  private fun SemanticsNodeInteraction.rectInDp(): Rect {
    val dpRect = getBoundsInRoot()
    return Rect(
      left = dpRect.left.value,
      top = dpRect.top.value,
      right = dpRect.right.value,
      bottom = dpRect.bottom.value
    )
  }

  private fun assertNoOverlap(labelA: String, a: Rect, labelB: String, b: Rect, toleranceDp: Float = 0.5f) {
    val horizontalOverlap = (a.right - b.left) > toleranceDp && (b.right - a.left) > toleranceDp
    val verticalOverlap = (a.bottom - b.top) > toleranceDp && (b.bottom - a.top) > toleranceDp
    assertFalse(
      "Unexpected UI overlap between $labelA ($a) and $labelB ($b)",
      horizontalOverlap && verticalOverlap
    )
  }

  private fun seedThreeNotifications(repo: NursingRepository, uid: String): List<UserInboxNotification> {
    val now = 1_750_000_000_000L
    val items = listOf(
      UserInboxNotification(
        id = "notif_book_1",
        campaignId = "camp_book_1",
        title = "New Textbook: Medical-Surgical Nursing",
        body = "Comprehensive adult health reference added for Semester 4 students.",
        category = NotificationCategory.NEW_BOOK,
        contentId = "book_med_surg_1",
        contentTitle = "Medical-Surgical Nursing",
        isRead = false,
        createdAtMillis = now + 3_000L
      ),
      UserInboxNotification(
        id = "notif_pyq_2",
        campaignId = "camp_pyq_2",
        title = "Previous Year Question Paper Uploaded",
        body = "2025 Pharmacology university exam question paper is now available.",
        category = NotificationCategory.NEW_PYQ_PAPER,
        contentId = "pyq_2025_pharm",
        contentTitle = "Pharmacology 2025 PYQ",
        isRead = false,
        createdAtMillis = now + 2_000L
      ),
      UserInboxNotification(
        id = "notif_ann_3",
        campaignId = "camp_ann_3",
        title = "Clinical Posting Orientation Schedule",
        body = "Report to the nursing skills laboratory at 8:30 AM tomorrow.",
        category = NotificationCategory.ANNOUNCEMENT,
        isRead = true,
        readAtMillis = now + 1_500L,
        createdAtMillis = now + 1_000L
      )
    )
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(uid, items)
    return items
  }

  @Test
  fun `delete single notification hides target item updates unread count and preserves deduplication record`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(studentA.email, "password123").isSuccess)
    seedThreeNotifications(repo, studentA.id)

    assertEquals(3, viewModel.pushNotifications.value.size)
    assertEquals(2, viewModel.unreadPushNotificationCount.value)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        NotificationHistoryScreen(
          viewModel = viewModel,
          onBackClick = {},
          onOpenSettings = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notification_item_notif_book_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notification_delete_notif_book_1").assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      viewModel.pushNotifications.value.none { it.id == "notif_book_1" }
    }
    composeTestRule.waitForIdle()

    // Only the deleted item is hidden; the other 2 remain visible and unread count updates from 2 -> 1
    assertEquals(2, viewModel.pushNotifications.value.size)
    assertEquals(1, viewModel.unreadPushNotificationCount.value)
    composeTestRule.onNodeWithTag("notification_item_notif_book_1").assertDoesNotExist()
    composeTestRule.onNodeWithTag("notification_item_notif_pyq_2").assertIsDisplayed()

    // Honest confirmation snackbar shown after persistence completes
    composeTestRule.onNodeWithText("Notification deleted from your inbox").assertIsDisplayed()

    // Soft-delete preserves backing document (never physically deleted) for FCM deduplication
    val stored = repo.pushNotifications.inspectLocalInboxRecord(studentA.id, "notif_book_1")
    assertNotNull("Soft-deleted notification record must remain in backing store", stored)
    assertTrue(stored!!.isHidden)
    assertNotNull(stored.hiddenAtMillis)
    assertEquals("camp_book_1", stored.campaignId)
  }

  @Test
  fun `clear all confirmation dialog cancels safely and clears entire inbox on confirmation`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(studentA.email, "password123").isSuccess)
    seedThreeNotifications(repo, studentA.id)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        NotificationHistoryScreen(
          viewModel = viewModel,
          onBackClick = {},
          onOpenSettings = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // 1. Open confirmation dialog from inline Clear All button and cancel -> nothing cleared
    composeTestRule.onNodeWithTag("notifications_clear_all_btn").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notifications_clear_all_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notifications_clear_all_cancel_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notifications_clear_all_dialog").assertDoesNotExist()
    assertEquals(3, viewModel.pushNotifications.value.size)
    assertEquals(2, viewModel.unreadPushNotificationCount.value)

    // 2. Open confirmation dialog via toolbar overflow menu and confirm -> inbox cleared cleanly
    composeTestRule.onNodeWithTag("notifications_overflow_menu_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notifications_menu_clear_all").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notifications_clear_all_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notifications_clear_all_confirm_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      viewModel.pushNotifications.value.isEmpty()
    }
    composeTestRule.waitForIdle()

    assertEquals(0, viewModel.unreadPushNotificationCount.value)
    composeTestRule.onNodeWithTag("notifications_empty_state").assertIsDisplayed()
    composeTestRule.onNodeWithText("Cleared 3 notifications from your inbox").assertIsDisplayed()

    // All 3 backing records remain intact with isHidden = true
    val allRecords = repo.pushNotifications.inspectLocalInboxAllRecords(studentA.id)
    assertEquals(3, allRecords.size)
    assertTrue(allRecords.all { it.isHidden && it.hiddenAtMillis != null })
  }

  @Test
  fun `user ownership isolation protects other users and admin clearing own inbox never affects campaigns or students`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)

    // Admin dispatches a real campaign to all students & teachers
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    val campRes = repo.pushNotifications.createManualCampaignSuspend(
      title = "University Practical Exam Circular",
      body = "OSCE schedule published for all nursing semesters.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(campRes.isSuccess)
    val campId = campRes.getOrThrow().id
    assertEquals(1, repo.pushNotifications.campaigns.value.size)

    // Seed a personal notification in Admin's own inbox and a private notification only in Student B's inbox
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(
      adminUser.id,
      listOf(
        UserInboxNotification(
          id = "admin_personal_1",
          campaignId = "admin_personal_1",
          title = "Admin Personal Alert",
          body = "Personal inbox item for admin account only.",
          category = NotificationCategory.ANNOUNCEMENT,
          isRead = false
        )
      )
    )
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(
      studentB.id,
      listOf(
        UserInboxNotification(
          id = "student_b_private_only",
          campaignId = "student_b_private_only",
          title = "Private Student B Alert",
          body = "Belongs strictly to Student B.",
          category = NotificationCategory.NEW_BOOK,
          isRead = false
        )
      )
    )

    // Student A attempts to delete Student B's private notification -> blocked & Student B untouched
    assertTrue(repo.login(studentA.email, "password123").isSuccess)
    val crossUserAttempt = repo.pushNotifications.hideNotificationSuspend("student_b_private_only")
    assertTrue("Cross-user delete must fail", crossUserAttempt.isFailure)
    val studentBPrivateRecord = repo.pushNotifications.inspectLocalInboxRecord(studentB.id, "student_b_private_only")
    assertNotNull(studentBPrivateRecord)
    assertFalse(studentBPrivateRecord!!.isHidden)

    // Student A clears Student A's own inbox -> Student B and Teacher keep all their notifications
    val studentAClear = repo.pushNotifications.clearAllNotificationsSuspend()
    assertTrue(studentAClear.isSuccess)
    assertTrue(repo.pushNotifications.userNotifications.value.isEmpty())

    assertTrue(repo.login(studentB.email, "password123").isSuccess)
    assertEquals(2, repo.pushNotifications.userNotifications.value.size)
    assertTrue(repo.pushNotifications.userNotifications.value.any { it.id == campId })
    assertTrue(repo.pushNotifications.userNotifications.value.any { it.id == "student_b_private_only" })

    assertTrue(repo.login(teacherUser.email, "password123").isSuccess)
    assertEquals(1, repo.pushNotifications.userNotifications.value.size)
    assertEquals(campId, repo.pushNotifications.userNotifications.value.first().id)

    // Admin clears Admin's own inbox -> Admin's inbox is cleared, BUT campaigns & Student B & Teacher remain intact
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    val adminClear = repo.pushNotifications.clearAllNotificationsSuspend()
    assertTrue(adminClear.isSuccess)
    assertEquals(1, adminClear.getOrThrow().clearedCount)
    assertTrue(repo.pushNotifications.userNotifications.value.isEmpty())
    assertEquals("Admin campaigns must NEVER be deleted by inbox Clear All", 1, repo.pushNotifications.campaigns.value.size)

    assertTrue(repo.login(studentB.email, "password123").isSuccess)
    assertEquals(2, repo.pushNotifications.userNotifications.value.size)

    // Guest (logged out) is strictly blocked
    repo.logout()
    assertTrue(repo.pushNotifications.hideNotificationSuspend(campId).isFailure)
    assertTrue(repo.pushNotifications.clearAllNotificationsSuspend().isFailure)

    // Deactivated account is strictly blocked
    val inactiveRepo = PushNotificationRepository(
      useCloudBackend = false,
      currentUserProvider = { inactiveStudent }
    )
    assertTrue(inactiveRepo.hideNotificationSuspend(campId).isFailure)
    assertTrue(inactiveRepo.clearAllNotificationsSuspend().isFailure)
  }

  @Test
  fun `hiding notification excludes it from unread badge and prevents duplicate delivery or resurrection on campaign retry`() = runTest {
    var attempts = 0
    val flakyDispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(
        campaignId: String,
        firebaseIdToken: String?,
        isRetry: Boolean
      ): PushCampaignDispatchResult {
        attempts++
        return if (attempts == 1) {
          PushCampaignDispatchResult.Failed("Transient worker timeout", retryable = true)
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
      initialUsers = allTestUsers,
      pushNotificationDispatcher = flakyDispatcher
    )
    val viewModel = NursingViewModel(repo)

    // Admin creates a campaign whose first push attempt fails transiently
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    val created = repo.pushNotifications.createManualCampaignSuspend(
      title = "NORCET Revision Notes Released",
      body = "High-yield psychiatric nursing revision notes are live.",
      category = NotificationCategory.NEW_BOOK,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    )
    assertTrue(created.isSuccess)
    val campId = created.getOrThrow().id
    assertEquals(NotificationCampaignStatus.FAILED, created.getOrThrow().status)

    // Student A receives inbox notification and soft-deletes it
    assertTrue(repo.login(studentA.email, "password123").isSuccess)
    assertEquals(1, viewModel.pushNotifications.value.size)
    assertEquals(1, viewModel.unreadPushNotificationCount.value)

    val hideRes = repo.pushNotifications.hideNotificationSuspend(campId)
    assertTrue(hideRes.isSuccess)
    assertTrue(viewModel.pushNotifications.value.isEmpty())
    assertEquals(0, viewModel.unreadPushNotificationCount.value)

    // Admin retries the campaign -> must NOT resurrect Student A's hidden notification or create duplicate
    assertTrue(repo.login(adminUser.email, "adminPass123").isSuccess)
    val retryRes = repo.pushNotifications.retryCampaignSuspend(campId)
    assertTrue(retryRes.isSuccess)
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, retryRes.getOrThrow().status)

    // Student A signs back in -> still hidden, still 0 unread, single preserved backing record
    assertTrue(repo.login(studentA.email, "password123").isSuccess)
    assertTrue("Retrying a campaign must never resurrect a user's hidden notification", viewModel.pushNotifications.value.isEmpty())
    assertEquals(0, viewModel.unreadPushNotificationCount.value)
    val storedA = repo.pushNotifications.inspectLocalInboxAllRecords(studentA.id)
    assertEquals(1, storedA.size)
    assertTrue(storedA.first().isHidden)

    // Student B (who did not delete it) still sees the notification normally
    assertTrue(repo.login(studentB.email, "password123").isSuccess)
    assertEquals(1, viewModel.pushNotifications.value.size)
    assertEquals(1, viewModel.unreadPushNotificationCount.value)
  }

  @Test
  fun `large inbox clear all uses bounded batches and handles partial failures honestly`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(studentA.email, "password123").isSuccess)

    // Seed 850 notifications (> 2 full Firestore WriteBatch chunks of 400)
    val largeInbox = (1..850).map { idx ->
      UserInboxNotification(
        id = "bulk_notif_$idx",
        campaignId = "bulk_camp_$idx",
        title = "Notification #$idx",
        body = "Academic alert body #$idx",
        category = NotificationCategory.ANNOUNCEMENT,
        isRead = idx % 2 == 0,
        createdAtMillis = 1_750_000_000_000L + idx
      )
    }
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(studentA.id, largeInbox)
    assertEquals(850, repo.pushNotifications.userNotifications.value.size)

    // Inject network failure on batch index 1 (second chunk of 400) to verify honest partial failure reporting
    val committedBatchSizes = mutableListOf<Int>()
    repo.pushNotifications.localInboxMutationInterceptorForTesting = { op, batchIdx, ids ->
      assertEquals("clear_all", op)
      assertTrue("Batch size must stay <= 400", ids.size <= 400)
      if (batchIdx == 1) {
        FirebaseFirestoreException("Simulated offline disconnect", FirebaseFirestoreException.Code.UNAVAILABLE)
      } else {
        committedBatchSizes += ids.size
        null
      }
    }

    val partialRes = repo.pushNotifications.clearAllNotificationsSuspend(batchSize = 400)
    assertTrue(partialRes.isSuccess)
    val partial = partialRes.getOrThrow()
    assertTrue("Mid-batch disconnect must report partialFailure=true", partial.partialFailure)
    assertEquals(1, partial.batchesCommitted)
    assertEquals(400, partial.clearedCount)
    assertEquals(450, partial.failedCount)
    assertTrue(partial.errorMessage.orEmpty().contains("UNAVAILABLE"))
    assertEquals("Remaining 450 items must stay visible until cleared", 450, repo.pushNotifications.userNotifications.value.size)

    // Network recovers -> retry Clear All clears remaining 450 items across 2 bounded batches (400 + 50)
    committedBatchSizes.clear()
    repo.pushNotifications.localInboxMutationInterceptorForTesting = { _, _, ids ->
      committedBatchSizes += ids.size
      null
    }

    val finalRes = repo.pushNotifications.clearAllNotificationsSuspend(batchSize = 400)
    assertTrue(finalRes.isSuccess)
    val completed = finalRes.getOrThrow()
    assertTrue(completed.isCompleteSuccess)
    assertEquals(2, completed.batchesCommitted)
    assertEquals(450, completed.clearedCount)
    assertEquals(0, completed.failedCount)
    assertEquals(listOf(400, 50), committedBatchSizes)
    assertTrue(repo.pushNotifications.userNotifications.value.isEmpty())

    // All 850 backing records are preserved as soft-deleted
    val backingRecords = repo.pushNotifications.inspectLocalInboxAllRecords(studentA.id)
    assertEquals(850, backingRecords.size)
    assertTrue(backingRecords.all { it.isHidden })
  }

  @Test
  fun `permission denied offline and auth mismatch errors never falsely remove notifications`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(studentA.email, "password123").isSuccess)
    seedThreeNotifications(repo, studentA.id)

    // 1. Single delete PERMISSION_DENIED -> item stays visible, actionable rules message returned
    repo.pushNotifications.localInboxMutationInterceptorForTesting = { _, _, _ ->
      FirebaseFirestoreException("Missing or insufficient permissions", FirebaseFirestoreException.Code.PERMISSION_DENIED)
    }
    val permFail = repo.pushNotifications.hideNotificationSuspend("notif_book_1")
    assertTrue(permFail.isFailure)
    val permMsg = permFail.exceptionOrNull()?.message.orEmpty()
    assertTrue(permMsg.contains("[PERMISSION_DENIED]"))
    assertTrue(permMsg.contains("isHidden"))
    assertEquals("Failed delete must NOT falsely remove notification from inbox", 3, repo.pushNotifications.userNotifications.value.size)

    // 2. Clear All fails on first batch with UNAVAILABLE -> returns failure, all 3 items stay visible
    repo.pushNotifications.localInboxMutationInterceptorForTesting = { _, _, _ ->
      FirebaseFirestoreException("Backend unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
    }
    val offlineClear = repo.pushNotifications.clearAllNotificationsSuspend()
    assertTrue(offlineClear.isFailure)
    assertTrue(offlineClear.exceptionOrNull()?.message.orEmpty().contains("UNAVAILABLE"))
    assertEquals(3, repo.pushNotifications.userNotifications.value.size)

    // 3. Cloud-mode auth UID mismatch -> rejected before touching Firestore
    val mismatchedCloudRepo = PushNotificationRepository(
      useCloudBackend = true,
      currentUserProvider = { studentA },
      authUidProvider = { studentB.id }
    )
    val mismatchDelete = mismatchedCloudRepo.hideNotificationSuspend("notif_book_1")
    assertTrue(mismatchDelete.isFailure)
    assertTrue(mismatchDelete.exceptionOrNull()?.message.orEmpty().contains("UNAUTHENTICATED"))

    val mismatchClear = mismatchedCloudRepo.clearAllNotificationsSuspend()
    assertTrue(mismatchClear.isFailure)
    assertTrue(mismatchClear.exceptionOrNull()?.message.orEmpty().contains("UNAUTHENTICATED"))
  }

  @Test
  fun `notification history delete and clear all UI has zero overlap in light and dark mode at 320dp and 200 percent font scale`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(studentA.email, "password123").isSuccess)
    seedThreeNotifications(repo, studentA.id)

    val darkThemeState = mutableStateOf(false)
    val screenWidthDp = 320f

    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f)
      ) {
        MyApplicationTheme(darkTheme = darkThemeState.value) {
          Box(
            modifier = Modifier
              .width(screenWidthDp.dp)
              .fillMaxHeight()
          ) {
            NotificationHistoryScreen(
              viewModel = viewModel,
              onBackClick = {},
              onOpenSettings = {}
            )
          }
        }
      }
    }

    for (isDark in listOf(false, true)) {
      composeTestRule.runOnUiThread { darkThemeState.value = isDark }
      composeTestRule.waitForIdle()

      // Top bar controls do not overlap and stay within 320dp
      val backRect = composeTestRule.onNodeWithTag("notifications_back_btn").assertIsDisplayed().rectInDp()
      val settingsRect = composeTestRule.onNodeWithTag("notifications_settings_btn").assertIsDisplayed().rectInDp()
      val overflowRect = composeTestRule.onNodeWithTag("notifications_overflow_menu_btn").assertIsDisplayed().rectInDp()

      assertTrue("Back button touch target >= 48dp", backRect.width >= 47.5f && backRect.height >= 47.5f)
      assertTrue("Settings button touch target >= 48dp", settingsRect.width >= 47.5f && settingsRect.height >= 47.5f)
      assertTrue("Overflow button touch target >= 48dp", overflowRect.width >= 47.5f && overflowRect.height >= 47.5f)
      assertTrue("Overflow button fits within 320dp width ($overflowRect)", overflowRect.right <= screenWidthDp + 1f)
      assertNoOverlap("Back", backRect, "Settings", settingsRect)
      assertNoOverlap("Settings", settingsRect, "Overflow", overflowRect)

      // Action bar buttons wrap cleanly without overlap and keep >= 48dp height
      val markAllRect = composeTestRule.onNodeWithTag("notifications_mark_all_read_btn").assertIsDisplayed().rectInDp()
      val clearAllRect = composeTestRule.onNodeWithTag("notifications_clear_all_btn").assertIsDisplayed().rectInDp()
      assertTrue("Mark all read height >= 48dp", markAllRect.height >= 47.5f)
      assertTrue("Clear all height >= 48dp", clearAllRect.height >= 47.5f)
      assertTrue("Mark all fits within 320dp", markAllRect.right <= screenWidthDp + 1f)
      assertTrue("Clear all fits within 320dp", clearAllRect.right <= screenWidthDp + 1f)
      assertNoOverlap("MarkAllRead", markAllRect, "ClearAll", clearAllRect)

      // First notification card controls do not overlap and meet >= 48dp touch targets
      composeTestRule.onNodeWithTag("notifications_history_list")
        .performScrollToNode(hasTestTag("notification_item_notif_book_1"))
      composeTestRule.waitForIdle()

      val cardMarkReadRect = composeTestRule.onNodeWithTag("notification_mark_read_notif_book_1")
        .assertIsDisplayed().rectInDp()
      val cardDeleteRect = composeTestRule.onNodeWithTag("notification_delete_notif_book_1")
        .assertIsDisplayed().rectInDp()
      assertTrue("Card delete button touch target >= 48dp", cardDeleteRect.width >= 47.5f && cardDeleteRect.height >= 47.5f)
      assertTrue("Card delete button fits within 320dp", cardDeleteRect.right <= screenWidthDp + 1f)
      assertNoOverlap("CardMarkRead", cardMarkReadRect, "CardDelete", cardDeleteRect)
    }

    // Open Clear All Confirmation Dialog at 320dp & 200% font scale in Dark Mode -> zero overlap
    composeTestRule.onNodeWithTag("notifications_history_list")
      .performScrollToNode(hasTestTag("notifications_action_bar"))
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notifications_clear_all_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notifications_clear_all_dialog").assertIsDisplayed()
    val cancelRect = composeTestRule.onNodeWithTag("notifications_clear_all_cancel_btn").assertIsDisplayed().rectInDp()
    val confirmRect = composeTestRule.onNodeWithTag("notifications_clear_all_confirm_btn").assertIsDisplayed().rectInDp()
    assertTrue("Cancel dialog button >= 48dp height", cancelRect.height >= 47.5f)
    assertTrue("Confirm dialog button >= 48dp height", confirmRect.height >= 47.5f)
    assertNoOverlap("DialogCancel", cancelRect, "DialogConfirm", confirmRect)
  }
}
