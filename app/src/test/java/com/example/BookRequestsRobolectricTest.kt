package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.NursingRepository
import com.example.data.model.FeedbackStatus
import com.example.data.model.FeedbackType
import com.example.data.model.SuggestionCategory
import com.example.data.model.UserFeedback
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.BookRequestsScreen
import com.example.ui.screens.ProfileScreen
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
class BookRequestsRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `student submits missing book request and suggestion with validation and tracks own requests only`() {
    val otherStudentFeedback = UserFeedback(
      id = "uf_other_student_1",
      type = FeedbackType.MISSING_BOOK,
      title = "Other Student Secret Book Request",
      subject = "Applied Anatomy",
      submittedByUid = "usr_student_priyanka",
      submittedByName = "Priyanka Sharma",
      submittedByRole = UserRole.STUDENT,
      status = FeedbackStatus.PENDING,
      createdAtMillis = 1794000000000L,
      updatedAtMillis = 1794000000000L
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialUserFeedback = listOf(otherStudentFeedback)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        BookRequestsScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    // Missing Book: empty title triggers inline error banner
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("feedback_error_banner").assertIsDisplayed()

    // Submit Missing Book request (title + optional author + subject + semester 4 + details)
    composeTestRule.onNodeWithTag("feedback_title_input").performScrollTo()
      .performTextReplacement("Parul Datta Pediatric Nursing 5th Ed")
    composeTestRule.onNodeWithTag("feedback_author_input").performScrollTo()
      .performTextReplacement("Parul Datta")
    composeTestRule.onNodeWithTag("feedback_semester_chip_4").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("feedback_description_input").performScrollTo()
      .performTextReplacement("Needed for Semester 4 Pediatrics clinical posting.")
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("feedback_success_banner").assertIsDisplayed()
    val savedBookReq = viewModel.userFeedback.value.first { it.title == "Parul Datta Pediatric Nursing 5th Ed" }
    assertEquals(FeedbackType.MISSING_BOOK, savedBookReq.type)
    assertEquals("Parul Datta", savedBookReq.author)
    assertEquals(4, savedBookReq.semester)
    assertEquals(FeedbackStatus.PENDING, savedBookReq.status)
    assertEquals("usr_student_faizan", savedBookReq.submittedByUid)
    assertEquals(UserRole.STUDENT, savedBookReq.submittedByRole)

    // Switch to Suggestion type and verify description is required
    composeTestRule.onNodeWithTag("feedback_type_suggestion").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("feedback_title_input").performScrollTo()
      .performTextReplacement("Add OSCE Skills Timer")
    composeTestRule.onNodeWithTag("feedback_category_APP_IMPROVEMENT").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("feedback_error_banner").assertIsDisplayed()

    composeTestRule.onNodeWithTag("feedback_description_input").performScrollTo()
      .performTextReplacement("A 5-minute countdown timer inside Clinical Procedures would help OSCE prep.")
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("feedback_success_banner").assertIsDisplayed()

    // Switch to My Requests: student sees own 2 requests, NEVER Priyanka's request
    composeTestRule.onNodeWithTag("feedback_tab_my_requests").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasText("Add OSCE Skills Timer"))
    composeTestRule.onNodeWithText("Add OSCE Skills Timer").assertIsDisplayed()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasText("Parul Datta Pediatric Nursing 5th Ed"))
    composeTestRule.onNodeWithText("Parul Datta Pediatric Nursing 5th Ed").assertIsDisplayed()
    composeTestRule.onAllNodesWithText("Other Student Secret Book Request").assertCountEquals(0)
  }

  @Test
  fun `admin filters requests, updates status and remarks without auto-publishing book, and student sees response`() {
    val studentFeedback = UserFeedback(
      id = "uf_test_missing_1",
      type = FeedbackType.MISSING_BOOK,
      title = "Lippincott Manual of Nursing Practice",
      author = "Sandra M. Nettina",
      subject = "Adult Health (Medical-Surgical) Nursing I and II",
      semester = 3,
      description = "Important medical-surgical reference textbook.",
      submittedByUid = "usr_student_faizan",
      submittedByName = "Faizan Magray",
      submittedByRole = UserRole.STUDENT,
      status = FeedbackStatus.PENDING,
      createdAtMillis = 1794000000000L,
      updatedAtMillis = 1794000000000L
    )
    val teacherSuggestion = UserFeedback(
      id = "uf_test_suggestion_1",
      type = FeedbackType.SUGGESTION,
      title = "Add INC Semester Bookmark Grouping",
      category = SuggestionCategory.CONTENT_IMPROVEMENT.label,
      description = "Group bookmarks by INC nursing semester.",
      submittedByUid = "usr_teacher_rajesh",
      submittedByName = "Prof. Rajesh Kumar",
      submittedByRole = UserRole.TEACHER,
      status = FeedbackStatus.PENDING,
      createdAtMillis = 1794000100000L,
      updatedAtMillis = 1794000100000L
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialUserFeedback = listOf(studentFeedback, teacherSuggestion)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
    val initialBooksCount = viewModel.books.value.size

    val showStudentView = androidx.compose.runtime.mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        if (!showStudentView.value) {
          AdminScreen(viewModel = viewModel, onBackClick = {})
        } else {
          BookRequestsScreen(viewModel = viewModel, onBackClick = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    // Open Admin Requests tab
    composeTestRule.onNodeWithTag("admin_tab_feedback").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_uf_test_missing_1"))
    composeTestRule.onNodeWithTag("admin_feedback_card_uf_test_missing_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_uf_test_suggestion_1"))
    composeTestRule.onNodeWithTag("admin_feedback_card_uf_test_suggestion_1").assertIsDisplayed()

    // Filter by Missing Books only
    composeTestRule.onNodeWithTag("admin_feedback_list").performScrollToIndex(0)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_filter_missing_book").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_uf_test_missing_1"))
    composeTestRule.onNodeWithTag("admin_feedback_card_uf_test_missing_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_feedback_card_uf_test_suggestion_1").assertDoesNotExist()

    // Open review dialog, set RESOLVED + adminRemarks, save
    composeTestRule.onNodeWithTag("admin_feedback_list")
      .performScrollToNode(hasTestTag("admin_feedback_card_uf_test_missing_1"))
    composeTestRule.onNodeWithTag("admin_feedback_list").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_respond_uf_test_missing_1")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_feedback_review_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_feedback_set_status_RESOLVED").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("admin_feedback_remarks_input")
      .performScrollTo()
      .performTextReplacement("Verified edition scheduled for catalog ingestion next week.")
    composeTestRule.onNodeWithTag("admin_feedback_save_btn").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    // Book catalog count must NOT automatically increase
    assertEquals("Resolving a book request must NOT auto-publish a book", initialBooksCount, viewModel.books.value.size)

    // Switch back to Student within same sandbox and open My Requests -> sees RESOLVED + admin remarks
    composeTestRule.runOnUiThread {
      repo.switchAccount("usr_student_faizan")
      showStudentView.value = true
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("feedback_tab_my_requests").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasTestTag("feedback_card_uf_test_missing_1"))
    composeTestRule.onNodeWithTag("feedback_status_badge_uf_test_missing_1").assertIsDisplayed()
    composeTestRule.onNode(
      hasAnyAncestor(hasTestTag("feedback_status_badge_uf_test_missing_1")) and
        hasText("RESOLVED", ignoreCase = true)
    ).assertIsDisplayed()
    composeTestRule.onNodeWithTag("my_feedback_list")
      .performScrollToNode(hasTestTag("feedback_admin_remarks_uf_test_missing_1"))
    composeTestRule.onNodeWithTag("feedback_admin_remarks_uf_test_missing_1")
      .assertIsDisplayed()
    composeTestRule.onNodeWithText("Verified edition scheduled for catalog ingestion next week.", substring = true)
      .assertIsDisplayed()
  }

  @Test
  fun `profile screen exposes book requests card for student and teacher and omits obsolete teacher submission copy`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    var openedRequests = 0
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ProfileScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onOpenAdmin = {},
          onOpenBookRequests = { openedRequests++ }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("profile_lazy_column")
      .performScrollToNode(hasTestTag("profile_book_requests_card"))
    composeTestRule.onNodeWithTag("profile_book_requests_card").assertIsDisplayed().performClick()
    assertEquals(1, openedRequests)
    composeTestRule.onAllNodesWithText("Submit Resource", substring = true, ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `cloud mode isolates user feedback, blocks non-admin status updates, and enforces validation`() = runTest {
    val cloudRepo = NursingRepository(useCloudBackend = true)
    assertTrue("Cloud repo must start with empty books", cloudRepo.books.value.isEmpty())
    assertTrue("Cloud repo must start with empty userFeedback", cloudRepo.userFeedback.value.isEmpty())

    // Unauthenticated submit fails
    val unauthSubmit = cloudRepo.submitUserFeedbackSuspend(
      type = FeedbackType.MISSING_BOOK,
      title = "Unauthorized Book",
      subject = "Applied Anatomy"
    )
    assertTrue(unauthSubmit.isFailure)
    assertTrue(unauthSubmit.exceptionOrNull() is SecurityException)

    // Non-admin cannot update feedback status
    val localRepo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialUserFeedback = listOf(
        UserFeedback(
          id = "uf_perm_1",
          type = FeedbackType.SUGGESTION,
          title = "Dark Mode Contrast Check",
          category = SuggestionCategory.APP_IMPROVEMENT.label,
          description = "Check contrast ratios.",
          submittedByUid = "usr_student_faizan",
          submittedByName = "Faizan Magray",
          submittedByRole = UserRole.STUDENT,
          status = FeedbackStatus.PENDING
        )
      )
    )
    assertTrue(localRepo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    val studentUpdateAttempt = localRepo.updateUserFeedbackStatusSuspend(
      feedbackId = "uf_perm_1",
      newStatus = FeedbackStatus.RESOLVED,
      adminRemarks = "Self-approved"
    )
    assertTrue(studentUpdateAttempt.isFailure)
    assertTrue(studentUpdateAttempt.exceptionOrNull() is SecurityException)

    // Teacher submit fails if invalid semester out of 1..8
    assertTrue(localRepo.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    val badSem = localRepo.submitUserFeedbackSuspend(
      type = FeedbackType.MISSING_BOOK,
      title = "Invalid Semester Book",
      subject = "Applied Anatomy",
      semester = 9
    )
    assertTrue(badSem.isFailure)
    assertTrue(badSem.exceptionOrNull() is IllegalArgumentException)
  }
}
