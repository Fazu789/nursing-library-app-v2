package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.DriveAccessibilityResult
import com.example.data.GoogleDriveLinkHelper
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.PyqCatalog
import com.example.data.model.PreviousYearPaper
import com.example.data.model.PreviousYearPaperInput
import com.example.data.model.PreviousYearPaperStatus
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminPyqPapersSection
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.PreviousYearQuestionPapersScreen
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
class AdminPyqPapersRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val validDriveUrl = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz123456/view?usp=sharing"
  private val validDriveFileId = "1AbCdEfGhIjKlMnOpQrStUvWxYz123456"

  private fun verifiedDriveResult(url: String): DriveAccessibilityResult {
    val parsed = GoogleDriveLinkHelper.parseGoogleDriveLink(url)
    return DriveAccessibilityResult(
      status = PdfVerificationStatus.PDF_VERIFIED,
      message = "Verified: Public PDF file is accessible (1.4 MB).",
      driveFileId = parsed.driveFileId ?: validDriveFileId,
      normalizedShareUrl = parsed.normalizedShareUrl ?: url,
      directDownloadUrl = parsed.directDownloadUrl,
      contentLengthBytes = 1_450_000L
    )
  }

  private fun deniedDriveResult(url: String): DriveAccessibilityResult {
    val parsed = GoogleDriveLinkHelper.parseGoogleDriveLink(url)
    return DriveAccessibilityResult(
      status = PdfVerificationStatus.ACCESS_DENIED,
      message = "Google Drive file is private or requires sign-in.",
      driveFileId = parsed.driveFileId,
      normalizedShareUrl = parsed.normalizedShareUrl ?: url,
      directDownloadUrl = parsed.directDownloadUrl
    )
  }

  @Test
  fun `only verified active admins can create publish unpublish or delete previous year papers`() = runTest {
    val seededPaper = PreviousYearPaper(
      id = "pyq_existing_1",
      universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
      universityName = "University of Jammu",
      semester = 1,
      subjectId = "pyq_s1_anatomy_physiology",
      subjectName = "Anatomy and Physiology",
      examYear = 2023,
      title = "University of Jammu Sem 1 Anatomy & Physiology 2023",
      sourceUrl = validDriveUrl,
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(validDriveFileId),
      driveFileId = validDriveFileId,
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = PreviousYearPaperStatus.PUBLISHED
    )
    val deactivatedAdmin = TestFixtures.testAdmin.copy(
      id = "inactive_admin_1",
      email = "inactive.admin@nursinglibrary.edu",
      isActive = false
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers + deactivatedAdmin,
      initialPreviousYearPapers = listOf(seededPaper)
    )

    val validInput = PreviousYearPaperInput(
      universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
      semester = 1,
      subjectId = "pyq_s1_anatomy_physiology",
      examYear = 2024,
      title = "Unauthorized PYQ Upload Attempt",
      googleDriveLink = validDriveUrl,
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = PreviousYearPaperStatus.PUBLISHED
    )

    // 1. Unauthenticated user denied
    assertTrue(repo.savePreviousYearPaperSuspend(validInput).exceptionOrNull() is SecurityException)
    assertTrue(repo.setPreviousYearPaperStatusSuspend(seededPaper.id, PreviousYearPaperStatus.DRAFT).exceptionOrNull() is SecurityException)
    assertTrue(repo.deletePreviousYearPaperSuspend(seededPaper.id).exceptionOrNull() is SecurityException)

    // 2. Student denied
    val student = TestFixtures.defaultTestUsers.first { it.role == UserRole.STUDENT }
    assertTrue(repo.login(student.email, "studentPass123").isSuccess)
    assertTrue(repo.savePreviousYearPaperSuspend(validInput).exceptionOrNull() is SecurityException)
    assertTrue(repo.setPreviousYearPaperStatusSuspend(seededPaper.id, PreviousYearPaperStatus.DRAFT).exceptionOrNull() is SecurityException)
    assertTrue(repo.deletePreviousYearPaperSuspend(seededPaper.id).exceptionOrNull() is SecurityException)

    // 3. Teacher denied
    repo.logout()
    val teacher = TestFixtures.defaultTestUsers.first { it.role == UserRole.TEACHER }
    assertTrue(repo.login(teacher.email, "teacherPass123").isSuccess)
    assertTrue(repo.savePreviousYearPaperSuspend(validInput).exceptionOrNull() is SecurityException)
    assertTrue(repo.setPreviousYearPaperStatusSuspend(seededPaper.id, PreviousYearPaperStatus.DRAFT).exceptionOrNull() is SecurityException)
    assertTrue(repo.deletePreviousYearPaperSuspend(seededPaper.id).exceptionOrNull() is SecurityException)

    // 4. Deactivated admin denied via direct UI guard
    composeTestRule.setContent {
      MyApplicationTheme {
        AdminPyqPapersSection(
          papers = listOf(seededPaper),
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = false,
          onRefresh = {},
          onSavePaper = { Result.failure(SecurityException("Denied")) },
          onSetStatus = { _, _ -> Result.failure(SecurityException("Denied")) },
          onDeletePaper = { Result.failure(SecurityException("Denied")) },
          onFeedback = { _, _ -> }
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_access_denied").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_add_pyq_btn").assertDoesNotExist()
  }

  @Test
  fun `repository validates required fields year semester subject match url format and pdf verification`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPreviousYearPapers = emptyList()
    )
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    // Blank title rejected
    assertTrue(
      repo.savePreviousYearPaperSuspend(
        PreviousYearPaperInput(
          universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
          semester = 1,
          subjectId = "pyq_s1_anatomy_physiology",
          examYear = 2024,
          title = "   ",
          googleDriveLink = validDriveUrl,
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = PreviousYearPaperStatus.PUBLISHED
        )
      ).isFailure
    )

    // Invalid examination year rejected
    assertTrue(
      repo.savePreviousYearPaperSuspend(
        PreviousYearPaperInput(
          universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
          semester = 1,
          subjectId = "pyq_s1_anatomy_physiology",
          examYear = 1850,
          title = "Old Year Paper",
          googleDriveLink = validDriveUrl,
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = PreviousYearPaperStatus.PUBLISHED
        )
      ).isFailure
    )

    // Semester 8 rejected (only Semesters 1–7 allowed)
    assertTrue(
      repo.savePreviousYearPaperSuspend(
        PreviousYearPaperInput(
          universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
          semester = 8,
          subjectId = "pyq_s7_obg",
          examYear = 2024,
          title = "Invalid Semester 8 Paper",
          googleDriveLink = validDriveUrl,
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = PreviousYearPaperStatus.PUBLISHED
        )
      ).isFailure
    )

    // Mismatched subject for semester rejected (Semester 2 subject assigned to Semester 1)
    assertTrue(
      repo.savePreviousYearPaperSuspend(
        PreviousYearPaperInput(
          universityId = PyqCatalog.UNIVERSITY_KASHMIR_ID,
          semester = 1,
          subjectId = "pyq_s2_nursing_foundation",
          examYear = 2024,
          title = "Wrong Semester Subject Mapping",
          googleDriveLink = validDriveUrl,
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = PreviousYearPaperStatus.PUBLISHED
        )
      ).isFailure
    )

    // Invalid non-Google Drive URL rejected
    assertTrue(
      repo.savePreviousYearPaperSuspend(
        PreviousYearPaperInput(
          universityId = PyqCatalog.UNIVERSITY_IUST_ID,
          semester = 5,
          subjectId = "pyq_s5_nursing_education",
          examYear = 2024,
          title = "Non Drive Link Paper",
          googleDriveLink = "https://example.org/nursing_papers/123",
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = PreviousYearPaperStatus.PUBLISHED
        )
      ).isFailure
    )

    // Publishing without PDF_VERIFIED status rejected
    val unverifiedPublish = repo.savePreviousYearPaperSuspend(
      PreviousYearPaperInput(
        universityId = PyqCatalog.UNIVERSITY_IUST_ID,
        semester = 5,
        subjectId = "pyq_s5_nursing_education",
        examYear = 2024,
        title = "Unverified Publish Attempt",
        googleDriveLink = validDriveUrl,
        verificationStatus = PdfVerificationStatus.UNVERIFIED,
        status = PreviousYearPaperStatus.PUBLISHED
      )
    )
    assertTrue(unverifiedPublish.isFailure)

    // Marking VERIFIED without PDF_VERIFIED rejected
    assertTrue(
      repo.savePreviousYearPaperSuspend(
        PreviousYearPaperInput(
          universityId = PyqCatalog.UNIVERSITY_IUST_ID,
          semester = 5,
          subjectId = "pyq_s5_nursing_education",
          examYear = 2024,
          title = "Unverified Mark Verified Attempt",
          googleDriveLink = validDriveUrl,
          verificationStatus = PdfVerificationStatus.UNVERIFIED,
          status = PreviousYearPaperStatus.VERIFIED
        )
      ).isFailure
    )

    // Draft with unverified link can be saved as DRAFT, then cannot be published until verified
    val draftRes = repo.savePreviousYearPaperSuspend(
      PreviousYearPaperInput(
        universityId = PyqCatalog.UNIVERSITY_IUST_ID,
        semester = 5,
        subjectId = "pyq_s5_nursing_education",
        examYear = 2024,
        title = "IUST Nursing Education 2024 Draft",
        googleDriveLink = validDriveUrl,
        verificationStatus = PdfVerificationStatus.UNVERIFIED,
        status = PreviousYearPaperStatus.DRAFT
      )
    )
    assertTrue(draftRes.isSuccess)
    val draftPaper = draftRes.getOrThrow()
    assertEquals(PreviousYearPaperStatus.DRAFT, draftPaper.status)
    assertEquals(PdfVerificationStatus.LINK_FORMAT_VALID, draftPaper.verificationStatus)
    assertFalse(draftPaper.isPdfVerified)
    assertFalse(draftPaper.canBePublished)

    // Skipping VERIFIED (DRAFT -> PUBLISHED directly) is rejected even if PDF_VERIFIED is supplied
    assertTrue(repo.setPreviousYearPaperStatusSuspend(draftPaper.id, PreviousYearPaperStatus.PUBLISHED).isFailure)
    assertTrue(
      repo.savePreviousYearPaperSuspend(
        PreviousYearPaperInput(
          id = draftPaper.id,
          universityId = draftPaper.universityId,
          semester = draftPaper.semester,
          subjectId = draftPaper.subjectId,
          examYear = draftPaper.examYear,
          title = draftPaper.title,
          googleDriveLink = validDriveUrl,
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = PreviousYearPaperStatus.PUBLISHED
        )
      ).isFailure
    )

    // Step 2: Verify transitions DRAFT -> VERIFIED without publishing (remains admin-only)
    val verifiedRes = repo.savePreviousYearPaperSuspend(
      PreviousYearPaperInput(
        id = draftPaper.id,
        universityId = draftPaper.universityId,
        semester = draftPaper.semester,
        subjectId = draftPaper.subjectId,
        examYear = draftPaper.examYear,
        title = draftPaper.title,
        googleDriveLink = validDriveUrl,
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
        status = PreviousYearPaperStatus.VERIFIED
      )
    )
    assertTrue(verifiedRes.isSuccess)
    val verifiedPaper = verifiedRes.getOrThrow()
    assertEquals(PreviousYearPaperStatus.VERIFIED, verifiedPaper.status)
    assertTrue(verifiedPaper.isPdfVerified)
    assertTrue(verifiedPaper.canBePublished)
    assertFalse(verifiedPaper.isPublished)
    // VERIFIED paper must NOT appear to students
    val studentMergedWhileVerified = PyqCatalog.mergePublishedPapers(repo.previousYearPapers.value, repo.books.value)
    assertTrue(
      PyqCatalog.filterPapers(studentMergedWhileVerified, PyqCatalog.UNIVERSITY_IUST_ID, 5, "pyq_s5_nursing_education").isEmpty()
    )

    // Step 3: Publish transitions VERIFIED -> PUBLISHED and makes paper visible to students
    val publishedRes = repo.setPreviousYearPaperStatusSuspend(verifiedPaper.id, PreviousYearPaperStatus.PUBLISHED)
    assertTrue(publishedRes.isSuccess)
    assertEquals(PreviousYearPaperStatus.PUBLISHED, publishedRes.getOrThrow().status)
    val studentMergedAfterPublish = PyqCatalog.mergePublishedPapers(repo.previousYearPapers.value, repo.books.value)
    assertEquals(
      1,
      PyqCatalog.filterPapers(studentMergedAfterPublish, PyqCatalog.UNIVERSITY_IUST_ID, 5, "pyq_s5_nursing_education").size
    )
  }

  @Test
  fun `upload dialog dynamically filters subjects by semester 1 to 7 blocks inaccessible pdf links and disables publish until verified`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPreviousYearPapers = emptyList()
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(
          viewModel = viewModel,
          onBackClick = {},
          onVerifyPyqDriveLink = { url -> deniedDriveResult(url) }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Open PYQ Papers tab
    composeTestRule.onNodeWithTag("admin_tab_pyq").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Empty state shown initially (no fake/placeholder papers)
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_empty_state"))
    composeTestRule.onNodeWithTag("admin_pyq_empty_state").assertIsDisplayed()

    // Scroll back to top and open Upload dialog
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_add_pyq_btn"))
    composeTestRule.onNodeWithTag("admin_add_pyq_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_editor_dialog").assertIsDisplayed()

    // Verify 3 separate actions exist and Publish is initially disabled
    composeTestRule.onNodeWithTag("admin_pyq_save_draft_btn").performScrollTo().assertIsEnabled()
    composeTestRule.onNodeWithTag("admin_pyq_verify_btn").performScrollTo().assertIsEnabled()
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsNotEnabled()

    // Only Semesters 1..7 exist (no Semester 8)
    for (sem in 1..7) {
      composeTestRule.onNodeWithTag("admin_pyq_semester_$sem").assertExists()
    }
    composeTestRule.onNodeWithTag("admin_pyq_semester_8").assertDoesNotExist()

    // Select Semester 6 -> Subject field must auto-update to Semester 6 subjects ONLY
    composeTestRule.onNodeWithTag("admin_pyq_semester_6").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_subject_field").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_pyq_subject_opt_pyq_s6_mental_health_nursing").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_subject_opt_pyq_s6_child_health_nursing").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_subject_opt_pyq_s6_nursing_management_leadership").assertExists()
    // Subjects from other semesters must not appear
    composeTestRule.onNodeWithTag("admin_pyq_subject_opt_pyq_s1_anatomy_physiology").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_pyq_subject_opt_pyq_s7_obg").assertDoesNotExist()

    composeTestRule.onNodeWithTag("admin_pyq_subject_opt_pyq_s6_child_health_nursing").performClick()
    composeTestRule.waitForIdle()

    // Fill Year, Title, and an inaccessible Google Drive link
    composeTestRule.onNodeWithTag("admin_pyq_year_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("admin_pyq_year_input").performTextInput("2024")
    composeTestRule.onNodeWithTag("admin_pyq_title_input").performScrollTo().performTextInput("Child Health Nursing Annual 2024")
    composeTestRule.onNodeWithTag("admin_pyq_drive_link_input").performScrollTo().performTextInput(validDriveUrl)

    // Attempt Verify -> blocked because drive check returned ACCESS_DENIED, Publish remains disabled
    composeTestRule.onNodeWithTag("admin_pyq_verify_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_pyq_form_error").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsNotEnabled()
    assertTrue(repo.previousYearPapers.value.isEmpty())
  }

  @Test
  fun `verified admin executes Save as Draft then Verify then Publish workflow and unpublishes and deletes paper`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPreviousYearPapers = emptyList()
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    var openedPdfId: String? = null
    val showStudentView = androidx.compose.runtime.mutableStateOf(false)

    composeTestRule.setContent {
      MyApplicationTheme {
        if (showStudentView.value) {
          PreviousYearQuestionPapersScreen(
            initialUniversityId = null,
            viewModel = viewModel,
            onBackClick = {},
            onReadPdf = { openedPdfId = it }
          )
        } else {
          AdminScreen(
            viewModel = viewModel,
            onBackClick = {},
            onOpenPdf = { openedPdfId = it },
            onVerifyPyqDriveLink = { url -> verifiedDriveResult(url) }
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // 1. Navigate to Manage Previous Year Papers tab and open Upload dialog
    composeTestRule.onNodeWithTag("admin_tab_pyq").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_add_pyq_btn").performClick()
    composeTestRule.waitForIdle()

    // Choose University of Kashmir
    composeTestRule.onNodeWithTag("admin_pyq_university_field").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_university_opt_${PyqCatalog.UNIVERSITY_KASHMIR_ID}").performClick()
    composeTestRule.waitForIdle()

    // Choose Semester 3 -> Medical Surgical Nursing-I
    composeTestRule.onNodeWithTag("admin_pyq_semester_3").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_subject_field").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_subject_opt_pyq_s3_msn_1").performClick()
    composeTestRule.waitForIdle()

    // Enter Year, Title, Google Drive Link
    composeTestRule.onNodeWithTag("admin_pyq_year_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("admin_pyq_year_input").performTextInput("2024")
    composeTestRule.onNodeWithTag("admin_pyq_title_input").performScrollTo().performTextInput("KU Sem 3 Medical Surgical Nursing-I 2024")
    composeTestRule.onNodeWithTag("admin_pyq_drive_link_input").performScrollTo().performTextInput(validDriveUrl)

    // Action 1: Save as Draft -> saves as DRAFT without publishing (admin-only)
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsNotEnabled()
    composeTestRule.onNodeWithTag("admin_pyq_save_draft_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(1, repo.previousYearPapers.value.size)
    val draftPaper = repo.previousYearPapers.value.first()
    assertEquals(PreviousYearPaperStatus.DRAFT, draftPaper.status)
    assertFalse(draftPaper.isPublished)
    assertTrue(
      PyqCatalog.filterPapers(
        PyqCatalog.mergePublishedPapers(repo.previousYearPapers.value, repo.books.value),
        PyqCatalog.UNIVERSITY_KASHMIR_ID,
        3,
        "pyq_s3_msn_1"
      ).isEmpty()
    )

    // Draft card shows DRAFT badge, ADMIN ONLY badge, and Publish button is disabled on card
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_card_${draftPaper.id}"))
    composeTestRule.onNodeWithTag("admin_pyq_status_badge_${draftPaper.id}").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_visibility_badge_${draftPaper.id}").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_toggle_status_${draftPaper.id}").assertIsNotEnabled()

    // Open Edit on Draft paper -> Action 2: Verify (marks VERIFIED without publishing!)
    composeTestRule.onNodeWithTag("admin_pyq_edit_${draftPaper.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_editor_dialog").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsNotEnabled()
    composeTestRule.onNodeWithTag("admin_pyq_verify_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Paper is now VERIFIED (not PUBLISHED) and still hidden from students
    assertEquals(1, repo.previousYearPapers.value.size)
    val verifiedPaper = repo.previousYearPapers.value.first()
    assertEquals(draftPaper.id, verifiedPaper.id)
    assertEquals(PreviousYearPaperStatus.VERIFIED, verifiedPaper.status)
    assertTrue(verifiedPaper.isPdfVerified)
    assertFalse(verifiedPaper.isPublished)
    assertTrue(
      PyqCatalog.filterPapers(
        PyqCatalog.mergePublishedPapers(repo.previousYearPapers.value, repo.books.value),
        PyqCatalog.UNIVERSITY_KASHMIR_ID,
        3,
        "pyq_s3_msn_1"
      ).isEmpty()
    )

    // Dialog now shows verification feedback AND Publish button is enabled
    composeTestRule.onNodeWithTag("admin_pyq_verification_status").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsEnabled()

    // Action 3: Publish -> transitions VERIFIED -> PUBLISHED and makes visible to students
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(1, repo.previousYearPapers.value.size)
    val savedPaper = repo.previousYearPapers.value.first()
    assertEquals(draftPaper.id, savedPaper.id)
    assertEquals(PyqCatalog.UNIVERSITY_KASHMIR_ID, savedPaper.universityId)
    assertEquals(3, savedPaper.semester)
    assertEquals("pyq_s3_msn_1", savedPaper.subjectId)
    assertEquals(2024, savedPaper.examYear)
    assertEquals(PreviousYearPaperStatus.PUBLISHED, savedPaper.status)
    assertTrue(savedPaper.isPdfVerified)

    // Admin Open PDF button opens the paper in the shared PdfReader flow
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_card_${savedPaper.id}"))
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_open_pdf_${savedPaper.id}")
      .assertIsEnabled()
      .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    composeTestRule.waitForIdle()
    assertEquals(savedPaper.id, openedPdfId)

    // 2. Verify paper appears in Student PYQ screen under University of Kashmir -> Semester 3 -> Medical Surgical Nursing-I
    openedPdfId = null
    showStudentView.value = true
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pyq_university_list")
      .performScrollToNode(hasTestTag("pyq_university_card_${PyqCatalog.UNIVERSITY_KASHMIR_ID}"))
    composeTestRule.onNodeWithTag("pyq_university_card_${PyqCatalog.UNIVERSITY_KASHMIR_ID}").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pyq_semester_list")
      .performScrollToNode(hasTestTag("pyq_semester_card_3"))
    composeTestRule.onNodeWithTag("pyq_semester_card_3").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pyq_subject_list")
      .performScrollToNode(hasTestTag("pyq_subject_card_pyq_s3_msn_1"))
    composeTestRule.onNodeWithTag("pyq_subject_card_pyq_s3_msn_1").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pyq_paper_card_${savedPaper.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pyq_download_pdf_${savedPaper.id}").assertExists()
    composeTestRule.onNodeWithTag("pyq_read_pdf_${savedPaper.id}").performClick()
    composeTestRule.waitForIdle()
    assertEquals(savedPaper.id, openedPdfId)

    // 3. Switch back to Admin, Unpublish paper with confirmation -> disappears from student view
    showStudentView.value = false
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_tab_pyq").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_card_${savedPaper.id}"))
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_toggle_status_${savedPaper.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_confirm_unpublish_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_pyq_confirm_unpublish_btn").performClick()
    composeTestRule.waitForIdle()

    assertEquals(PreviousYearPaperStatus.DRAFT, repo.previousYearPapers.value.first().status)

    // Confirm unpublished DRAFT paper is hidden from student PYQ screen
    val mergedForStudents = PyqCatalog.mergePublishedPapers(repo.previousYearPapers.value, repo.books.value)
    assertTrue(
      PyqCatalog.filterPapers(mergedForStudents, PyqCatalog.UNIVERSITY_KASHMIR_ID, 3, "pyq_s3_msn_1").isEmpty()
    )

    // 4. Delete paper with confirmation -> removed cleanly
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_card_${savedPaper.id}"))
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_delete_${savedPaper.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_confirm_delete_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_pyq_confirm_delete_btn").performClick()
    composeTestRule.waitForIdle()

    assertTrue(repo.previousYearPapers.value.isEmpty())
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_empty_state"))
    composeTestRule.onNodeWithTag("admin_pyq_empty_state").assertIsDisplayed()
  }

  @Test
  fun `editing a verified paper invalidates verification until admin verifies again`() {
    val verifiedSeed = PreviousYearPaper(
      id = "pyq_verified_edit_1",
      universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
      universityName = "University of Jammu",
      semester = 2,
      subjectId = "pyq_s2_nursing_foundation",
      subjectName = "Nursing Foundation",
      examYear = 2024,
      title = "Jammu Sem 2 Nursing Foundation 2024",
      sourceUrl = validDriveUrl,
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(validDriveFileId),
      driveFileId = validDriveFileId,
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = PreviousYearPaperStatus.VERIFIED
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPreviousYearPapers = listOf(verifiedSeed)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(
          viewModel = viewModel,
          onBackClick = {},
          onVerifyPyqDriveLink = { url -> verifiedDriveResult(url) }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_pyq").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Verified filter shows the VERIFIED paper and its Publish card button is enabled
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_search_field"))
    composeTestRule.onNodeWithTag("admin_pyq_filter_verified").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_card_${verifiedSeed.id}"))
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_toggle_status_${verifiedSeed.id}").assertIsEnabled()

    // Open Edit on verified paper -> Publish is enabled initially
    composeTestRule.onNodeWithTag("admin_pyq_edit_${verifiedSeed.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_editor_dialog").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsEnabled()

    // Edit title -> Publish immediately becomes disabled until Verify is clicked again
    composeTestRule.onNodeWithTag("admin_pyq_title_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("admin_pyq_title_input").performTextInput("Jammu Sem 2 Nursing Foundation 2024 (Updated)")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsNotEnabled()

    // Click Verify -> re-verifies and saves updated VERIFIED paper without publishing
    composeTestRule.onNodeWithTag("admin_pyq_verify_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(PreviousYearPaperStatus.VERIFIED, repo.previousYearPapers.value.first().status)
    assertEquals("Jammu Sem 2 Nursing Foundation 2024 (Updated)", repo.previousYearPapers.value.first().title)
    composeTestRule.onNodeWithTag("admin_pyq_publish_btn").performScrollTo().assertIsEnabled()
  }

  @Test
  fun `admin pyq section renders clear loading error and empty states`() {
    var retryTapped = false

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminPyqPapersSection(
          papers = emptyList(),
          isLoading = true,
          errorMessage = "PERMISSION_DENIED: Firestore Security Rules do not permit access to previous_year_papers.",
          isVerifiedAdmin = true,
          onRefresh = { retryTapped = true },
          onSavePaper = { Result.failure(IllegalStateException("Blocked")) },
          onSetStatus = { _, _ -> Result.failure(IllegalStateException("Blocked")) },
          onDeletePaper = { Result.failure(IllegalStateException("Blocked")) },
          onFeedback = { _, _ -> }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_pyq_loading").assertExists()
    composeTestRule.onNodeWithTag("admin_pyq_error_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_pyq_retry_btn").performClick()
    composeTestRule.waitForIdle()
    assertTrue(retryTapped)

    composeTestRule.onNodeWithTag("admin_pyq_list")
      .performScrollToNode(hasTestTag("admin_pyq_empty_state"))
    composeTestRule.onNodeWithTag("admin_pyq_empty_state").assertIsDisplayed()
  }
}
