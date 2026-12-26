package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.NursingRepository
import com.example.data.model.FeedbackStatus
import com.example.data.model.FeedbackType
import com.example.data.model.SuggestionCategory
import com.example.data.model.UserFeedback
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminFeedbackSection
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.BookRequestsScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudentTeacherSuggestionsRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `end to end student book request flow with admin view reply approve resolve and student read`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialUserFeedback = emptyList()
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val showAdminScreen = mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        if (showAdminScreen.value) {
          AdminScreen(viewModel = viewModel, onBackClick = {})
        } else {
          BookRequestsScreen(viewModel = viewModel, onBackClick = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    // 1. Student submits a Book Request
    composeTestRule.onNodeWithTag("feedback_title_input").performScrollTo()
      .performTextReplacement("Brunner & Suddarth Medical-Surgical Nursing 15th Ed")
    composeTestRule.onNodeWithTag("feedback_author_input").performScrollTo()
      .performTextReplacement("Janice L. Hinkle")
    composeTestRule.onNodeWithTag("feedback_semester_chip_3").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("feedback_description_input").performScrollTo()
      .performTextReplacement("Essential reference for Semester 3 Med-Surg clinical rotation.")
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("feedback_success_banner").assertIsDisplayed()
    val submitted = viewModel.userFeedback.value.firstOrNull {
      it.title == "Brunner & Suddarth Medical-Surgical Nursing 15th Ed"
    }
    assertNotNull("Submitted book request must be stored", submitted)
    submitted!!
    assertEquals(FeedbackType.MISSING_BOOK, submitted.type)
    assertEquals("Janice L. Hinkle", submitted.author)
    assertEquals(3, submitted.semester)
    assertEquals(TestFixtures.testStudent.email, submitted.submittedByEmail)
    assertEquals(UserRole.STUDENT, submitted.submittedByRole)
    assertEquals(FeedbackStatus.PENDING, submitted.status)

    // 2. Verified Admin opens Admin Dashboard -> Student & Teacher Suggestions -> Book Requests
    composeTestRule.runOnUiThread {
      assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
      showAdminScreen.value = true
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_feedback").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_suggestions_section_title").assertIsDisplayed()
    composeTestRule.onNodeWithText("Student & Teacher Suggestions (1)").assertIsDisplayed()

    composeTestRule.onNodeWithTag("admin_feedback_filter_missing_book").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_${submitted.id}"))
    composeTestRule.onNodeWithTag("admin_feedback_card_${submitted.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_feedback_email_${submitted.id}")
      .assertTextEquals(TestFixtures.testStudent.email)
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("admin_feedback_role_badge_${submitted.id}")) and
        hasText("Student")
    ).assertIsDisplayed()
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("admin_feedback_status_badge_${submitted.id}")) and
        hasText("PENDING")
    ).assertIsDisplayed()

    // 3. Admin clicks View to inspect full details, then opens Reply from Detail Dialog
    composeTestRule.onNodeWithTag("admin_feedback_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_view_${submitted.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_detail_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithText("Essential reference for Semester 3 Med-Surg clinical rotation.")
      .assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_feedback_detail_reply_btn").performClick()
    composeTestRule.waitForIdle()

    // 4. Admin approves and saves an official reply
    composeTestRule.onNodeWithTag("admin_feedback_review_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_feedback_set_status_APPROVED").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("admin_feedback_remarks_input").performScrollTo()
      .performTextReplacement("Approved! Adding Brunner & Suddarth 15th Ed to Semester 3 catalog.")
    composeTestRule.onNodeWithTag("admin_feedback_save_btn").performClick()
    composeTestRule.waitForIdle()

    val afterApproval = viewModel.userFeedback.value.first { it.id == submitted.id }
    assertEquals(FeedbackStatus.APPROVED, afterApproval.status)
    assertEquals(
      "Approved! Adding Brunner & Suddarth 15th Ed to Semester 3 catalog.",
      afterApproval.adminRemarks
    )

    // 5. Admin clicks Mark as Resolved directly on card (preserves official reply)
    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_${submitted.id}"))
    composeTestRule.onNodeWithTag("admin_feedback_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_resolve_${submitted.id}").performClick()
    composeTestRule.waitForIdle()

    val afterResolve = viewModel.userFeedback.value.first { it.id == submitted.id }
    assertEquals(FeedbackStatus.RESOLVED, afterResolve.status)
    assertEquals(
      "Approved! Adding Brunner & Suddarth 15th Ed to Semester 3 catalog.",
      afterResolve.adminRemarks
    )
    composeTestRule.onNodeWithTag("admin_feedback_resolve_${submitted.id}").assertDoesNotExist()

    // 6. Student opens existing Suggestions screen -> My Requests -> sees Reply + Resolved status
    composeTestRule.runOnUiThread {
      repo.switchAccount(TestFixtures.testStudent.id)
      showAdminScreen.value = false
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("feedback_tab_my_requests").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasTestTag("feedback_card_${submitted.id}"))
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("feedback_status_badge_${submitted.id}")) and
        hasText("RESOLVED")
    ).assertIsDisplayed()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasTestTag("feedback_admin_remarks_${submitted.id}"))
    composeTestRule.onNodeWithTag("feedback_admin_remarks_${submitted.id}").assertIsDisplayed()
    composeTestRule.onNodeWithText(
      "Approved! Adding Brunner & Suddarth 15th Ed to Semester 3 catalog.",
      substring = true
    ).assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_resolved_indicator_${submitted.id}").assertIsDisplayed()
  }

  @Test
  fun `end to end teacher general suggestion flow in dark mode with status filters and user isolation`() {
    val existingStudentRequest = UserFeedback(
      id = "uf_student_isolated_1",
      type = FeedbackType.MISSING_BOOK,
      title = "Student Private Book Request",
      author = "BT Basavanthappa",
      subject = "Nursing Research & Statistics",
      semester = 7,
      description = "Student only request.",
      submittedByUid = TestFixtures.testStudent.id,
      submittedByName = TestFixtures.testStudent.fullName,
      submittedByEmail = null, // Verify fallback to usersById email for legacy records
      submittedByRole = UserRole.STUDENT,
      status = FeedbackStatus.PENDING,
      createdAtMillis = 1794000000000L,
      updatedAtMillis = 1794000000000L
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialUserFeedback = listOf(existingStudentRequest)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)

    val showAdminScreen = mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        if (showAdminScreen.value) {
          AdminScreen(viewModel = viewModel, onBackClick = {})
        } else {
          BookRequestsScreen(viewModel = viewModel, onBackClick = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    // 1. Teacher submits a General Suggestion (Feature Request category)
    composeTestRule.onNodeWithTag("feedback_type_suggestion").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("feedback_title_input").performScrollTo()
      .performTextReplacement("Clinical Logbook PDF Export")
    composeTestRule.onNodeWithTag("feedback_category_FEATURE_REQUEST").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("feedback_description_input").performScrollTo()
      .performTextReplacement("Allow nursing faculty to export semester reading checklists as PDF.")
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("feedback_success_banner").assertIsDisplayed()
    val teacherSug = viewModel.userFeedback.value.first { it.title == "Clinical Logbook PDF Export" }
    assertEquals(FeedbackType.SUGGESTION, teacherSug.type)
    assertEquals(SuggestionCategory.FEATURE_REQUEST.label, teacherSug.category)
    assertEquals(TestFixtures.testTeacher.email, teacherSug.submittedByEmail)
    assertEquals(UserRole.TEACHER, teacherSug.submittedByRole)

    // 2. Verify cross-user isolation: Teacher sees ONLY their own suggestion, never Student's request
    composeTestRule.onNodeWithTag("feedback_tab_my_requests").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasTestTag("feedback_card_${teacherSug.id}"))
    composeTestRule.onNodeWithText("Clinical Logbook PDF Export").assertIsDisplayed()
    composeTestRule.onAllNodesWithText("Student Private Book Request").assertCountEquals(0)

    // 3. Admin switches to General Suggestions category, verifies Teacher info + legacy Student email fallback
    composeTestRule.runOnUiThread {
      assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
      showAdminScreen.value = true
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_feedback").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Verify legacy student record resolves email from usersById fallback
    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_uf_student_isolated_1"))
    composeTestRule.onNodeWithTag("admin_feedback_email_uf_student_isolated_1")
      .assertTextEquals(TestFixtures.testStudent.email)

    // Filter to General Suggestions only
    composeTestRule.onNodeWithTag("admin_feedback_list").performScrollToIndex(0)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_filter_suggestion").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_card_uf_student_isolated_1").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_${teacherSug.id}"))
    composeTestRule.onNodeWithTag("admin_feedback_email_${teacherSug.id}")
      .assertTextEquals(TestFixtures.testTeacher.email)
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("admin_feedback_role_badge_${teacherSug.id}")) and
        hasText("Teacher")
    ).assertIsDisplayed()

    // Admin sets status to REVIEWED with reply
    composeTestRule.onNodeWithTag("admin_feedback_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_respond_${teacherSug.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_set_status_REVIEWED").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("admin_feedback_remarks_input").performScrollTo()
      .performTextReplacement("Reviewed with faculty coordinators — scheduled for Phase 2.")
    composeTestRule.onNodeWithTag("admin_feedback_save_btn").performClick()
    composeTestRule.waitForIdle()

    // Filter by Reviewed status confirms item matches
    composeTestRule.onNodeWithTag("admin_feedback_list").performScrollToIndex(0)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_status_REVIEWED").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_card_${teacherSug.id}").assertIsDisplayed()

    // Admin marks as Resolved from detail dialog
    composeTestRule.onNodeWithTag("admin_feedback_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_view_${teacherSug.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_detail_resolve_btn").performClick()
    composeTestRule.waitForIdle()

    // 4. Teacher verifies reply + Resolved status in their Suggestions screen
    composeTestRule.runOnUiThread {
      repo.switchAccount(TestFixtures.testTeacher.id)
      showAdminScreen.value = false
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("feedback_tab_my_requests").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasTestTag("feedback_card_${teacherSug.id}"))
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("feedback_status_badge_${teacherSug.id}")) and
        hasText("RESOLVED")
    ).assertIsDisplayed()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasTestTag("feedback_admin_remarks_${teacherSug.id}"))
    composeTestRule.onNodeWithText(
      "Reviewed with faculty coordinators — scheduled for Phase 2.",
      substring = true
    ).assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_resolved_indicator_${teacherSug.id}").assertIsDisplayed()
  }

  @Test
  fun `admin suggestions section enforces verified admin guard and renders loading empty and error states`() = runTest {
    val isVerified = mutableStateOf(false)
    val isLoading = mutableStateOf(false)
    val errorMsg = mutableStateOf<String?>(null)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminFeedbackSection(
          feedbackList = emptyList(),
          isLoading = isLoading.value,
          errorMessage = errorMsg.value,
          onRefresh = {},
          onUpdateStatus = { _, _, _ -> Result.failure(SecurityException("Denied")) },
          onFeedback = { _, _ -> },
          isVerifiedAdmin = isVerified.value
        )
      }
    }
    composeTestRule.waitForIdle()

    // Unauthorized non-admin blocked
    composeTestRule.onNodeWithTag("admin_feedback_unauthorized").assertIsDisplayed()

    // Loading state
    composeTestRule.runOnUiThread {
      isVerified.value = true
      isLoading.value = true
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_loading_state").assertIsDisplayed()

    // Empty + Error state
    composeTestRule.runOnUiThread {
      isLoading.value = false
      errorMsg.value = "Network temporarily unavailable"
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_error_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_feedback_empty_state").assertIsDisplayed()

    // Verify Teacher also cannot update suggestion status in repository
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialUserFeedback = listOf(
        UserFeedback(
          id = "uf_teacher_block_1",
          type = FeedbackType.SUGGESTION,
          title = "Teacher Cannot Self-Approve",
          category = SuggestionCategory.FEEDBACK.label,
          description = "Verify repository guard blocks teacher status updates.",
          submittedByUid = TestFixtures.testTeacher.id,
          submittedByName = TestFixtures.testTeacher.fullName,
          submittedByEmail = TestFixtures.testTeacher.email,
          submittedByRole = UserRole.TEACHER,
          status = FeedbackStatus.PENDING
        )
      )
    )
    assertTrue(repo.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    val teacherUpdate = repo.updateUserFeedbackStatusSuspend(
      feedbackId = "uf_teacher_block_1",
      newStatus = FeedbackStatus.APPROVED,
      adminRemarks = "Unauthorized"
    )
    assertTrue(teacherUpdate.isFailure)
    assertTrue(teacherUpdate.exceptionOrNull() is SecurityException)
  }
}
