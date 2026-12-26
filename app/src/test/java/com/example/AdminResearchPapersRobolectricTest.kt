package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.MockDataProvider
import com.example.data.NursingRepository
import com.example.data.ResearchPaperInput
import com.example.data.ResearchPdfHelper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.ResearchScreen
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
class AdminResearchPapersRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `validateCloudPdfUrl accepts blank or valid HTTPS links and rejects insecure or malformed links`() {
    val blankResult = ResearchPdfHelper.validateCloudPdfUrl("   ")
    assertTrue(blankResult.isSuccess)
    assertNull(blankResult.getOrNull())

    val validHttps = ResearchPdfHelper.validateCloudPdfUrl("https://journals.example.org/nursing/sepsis-2025.pdf")
    assertTrue(validHttps.isSuccess)
    assertEquals("https://journals.example.org/nursing/sepsis-2025.pdf", validHttps.getOrNull())

    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("http://journals.example.org/paper.pdf").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("https://journals.example.org/with spaces.pdf").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("null").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("N/A").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("content://com.example/doc/1").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("file:///sdcard/paper.pdf").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("data:application/pdf;base64,JVBERi0=").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("https://invalidhost/paper.pdf").isFailure)
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl("https://example.org/${"a".repeat(2000)}.pdf").isFailure)
  }

  @Test
  fun `non-admin users cannot create edit publish unpublish or delete research papers`() = runTest {
    val existingPaper = TestFixtures.sampleManagedResearchPapers.first { it.status == ResearchPaperStatus.PUBLISHED }
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = TestFixtures.sampleManagedResearchPapers
    )

    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }
    val teacher = repo.allUsers.value.first { it.role == UserRole.TEACHER }

    val sampleInput = ResearchPaperInput(
      title = "Unauthorized Paper Attempt",
      authors = "S. Learner",
      publicationYear = 2025,
      journal = "Test Journal",
      abstractText = "Should never be saved by non-admin.",
      keywords = listOf("sepsis"),
      subject = "Medical-Surgical Nursing",
      status = ResearchPaperStatus.PUBLISHED
    )

    // Unauthenticated denied
    val guestSave = repo.saveResearchPaperSuspend(sampleInput)
    assertTrue(guestSave.isFailure)
    assertTrue(guestSave.exceptionOrNull() is SecurityException)

    // Student denied
    assertTrue(repo.login(student.email, "studentPass123").isSuccess)
    assertTrue(repo.saveResearchPaperSuspend(sampleInput).exceptionOrNull() is SecurityException)
    assertTrue(repo.setResearchPaperStatusSuspend(existingPaper.id, ResearchPaperStatus.DRAFT).exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteResearchPaperSuspend(existingPaper.id).exceptionOrNull() is SecurityException)

    // Teacher denied
    repo.logout()
    assertTrue(repo.login(teacher.email, "teacherPass123").isSuccess)
    assertTrue(repo.saveResearchPaperSuspend(sampleInput).exceptionOrNull() is SecurityException)
    assertTrue(repo.setResearchPaperStatusSuspend(existingPaper.id, ResearchPaperStatus.DRAFT).exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteResearchPaperSuspend(existingPaper.id).exceptionOrNull() is SecurityException)
  }

  @Test
  fun `admin creates edits publishes unpublishes with confirmation and deletes research papers via UI`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = TestFixtures.sampleManagedResearchPapers
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    val useDarkTheme = mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = useDarkTheme.value) {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    // Navigate to Research tab
    composeTestRule.onNodeWithTag("admin_tab_research").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_add_research_paper_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_sample_reference_header").assertDoesNotExist()

    // 1. Open Add Research Paper dialog and create a DRAFT paper without PDF
    composeTestRule.onNodeWithTag("admin_add_research_paper_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_research_paper_dialog").assertIsDisplayed()

    composeTestRule.onNodeWithTag("admin_paper_title_input")
      .performScrollTo()
      .performTextInput("Nurse-Led Glycemic Protocol in Cardiac ICU")
    composeTestRule.onNodeWithTag("admin_paper_authors_input")
      .performScrollTo()
      .performTextInput("Dr. P. Sharma, RN PhD")
    composeTestRule.onNodeWithTag("admin_paper_journal_input")
      .performScrollTo()
      .performTextInput("Journal of Cardiac Nursing")
    composeTestRule.onNodeWithTag("admin_paper_abstract_input")
      .performScrollTo()
      .performTextInput("Prospective evaluation of structured nurse titration protocols for post-CABG patients.")
    composeTestRule.onNodeWithTag("admin_paper_keywords_input")
      .performScrollTo()
      .performTextInput("glycemic control, cardiac ICU, titration")
    composeTestRule.onNodeWithTag("admin_paper_findings_input")
      .performScrollTo()
      .performTextInput("Hypoglycemia episodes dropped by 38%.")
    composeTestRule.onNodeWithTag("admin_paper_implications_input")
      .performScrollTo()
      .performTextInput("Adopt hourly bedside glucose flowcharts during first 24h.")
    composeTestRule.onNodeWithTag("admin_paper_doi_input")
      .performScrollTo()
      .performTextInput("10.1097/jcn.2025.771")

    // Invalid http:// URL should surface inline validation error and block save
    composeTestRule.onNodeWithTag("admin_paper_pdf_url_input")
      .performScrollTo()
      .performTextInput("http://insecure.example.org/glycemic.pdf")
    composeTestRule.onNodeWithTag("admin_save_research_paper_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_paper_dialog_error").assertIsDisplayed()

    // Clear PDF URL so it's saved cleanly without PDF ("PDF not available")
    composeTestRule.onNodeWithTag("admin_paper_pdf_url_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("admin_save_research_paper_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_research_paper_dialog").assertDoesNotExist()

    val createdPaper = viewModel.researchPapers.value.find {
      it.title == "Nurse-Led Glycemic Protocol in Cardiac ICU"
    }
    assertNotNull("Newly saved research paper must appear in ViewModel state", createdPaper)
    assertEquals(ResearchPaperStatus.DRAFT, createdPaper!!.status)
    assertNull(createdPaper.pdfUrl)
    assertEquals("10.1097/jcn.2025.771", createdPaper.doi)
    assertEquals(listOf("Hypoglycemia episodes dropped by 38%."), createdPaper.keyFindings)
    assertEquals("Adopt hourly bedside glucose flowcharts during first 24h.", createdPaper.clinicalImplication)

    // 2. Search by DOI in Admin Research tab
    composeTestRule.onNodeWithTag("admin_research_list")
      .performScrollToNode(hasTestTag("admin_research_search_field"))
    composeTestRule.onNodeWithTag("admin_research_search_field").performTextInput("10.1097/jcn.2025.771")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_research_list")
      .performScrollToNode(hasTestTag("admin_research_card_${createdPaper.id}"))
    composeTestRule.onNodeWithTag("admin_research_card_${createdPaper.id}").assertIsDisplayed()
    composeTestRule.onNodeWithText("PDF not available").assertExists()
    composeTestRule.onNodeWithText("DRAFT").assertExists()

    fun scrollToCardAction(actionTag: String) {
      composeTestRule.onNodeWithTag("admin_research_list")
        .performScrollToNode(hasTestTag("admin_research_card_${createdPaper.id}"))
      composeTestRule.waitForIdle()
      repeat(5) {
        val visible = runCatching {
          composeTestRule.onNodeWithTag(actionTag).assertIsDisplayed()
          true
        }.getOrDefault(false)
        if (!visible) {
          composeTestRule.onNodeWithTag("admin_research_list")
            .performTouchInput { swipeUp(startY = bottom * 0.85f, endY = bottom * 0.35f) }
          composeTestRule.waitForIdle()
        }
      }
      composeTestRule.onNodeWithTag(actionTag).assertIsDisplayed()
    }

    // 3. Edit paper to add valid HTTPS PDF URL & check Dark Mode legibility
    scrollToCardAction("admin_edit_paper_${createdPaper.id}")
    composeTestRule.onNodeWithTag("admin_edit_paper_${createdPaper.id}")
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_research_paper_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_paper_pdf_url_input")
      .performScrollTo()
      .performTextInput("https://journals.example.org/cardiac/glycemic_2025.pdf")
    composeTestRule.onNodeWithTag("admin_save_research_paper_btn").performClick()
    composeTestRule.waitForIdle()

    val updatedPaper = viewModel.researchPapers.value.find { it.id == createdPaper.id }!!
    assertEquals("https://journals.example.org/cardiac/glycemic_2025.pdf", updatedPaper.pdfUrl)
    assertTrue(updatedPaper.hasValidPdf)

    // Toggle Dark Mode and verify Publish -> Unpublish confirmation -> Remove confirmation
    composeTestRule.runOnUiThread { useDarkTheme.value = true }
    composeTestRule.waitForIdle()

    // Publish (DRAFT -> PUBLISHED)
    scrollToCardAction("admin_toggle_publish_paper_${createdPaper.id}")
    composeTestRule.onNodeWithTag("admin_toggle_publish_paper_${createdPaper.id}")
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals(
      ResearchPaperStatus.PUBLISHED,
      viewModel.researchPapers.value.find { it.id == createdPaper.id }?.status
    )

    // Unpublish requires explicit confirmation
    scrollToCardAction("admin_toggle_publish_paper_${createdPaper.id}")
    composeTestRule.onNodeWithTag("admin_toggle_publish_paper_${createdPaper.id}")
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_confirm_unpublish_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_confirm_unpublish_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(
      ResearchPaperStatus.DRAFT,
      viewModel.researchPapers.value.find { it.id == createdPaper.id }?.status
    )

    // Delete requires explicit confirmation
    scrollToCardAction("admin_delete_paper_${createdPaper.id}")
    composeTestRule.onNodeWithTag("admin_delete_paper_${createdPaper.id}")
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_confirm_delete_paper_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_confirm_delete_paper_btn").performClick()
    composeTestRule.waitForIdle()
    assertNull(viewModel.researchPapers.value.find { it.id == createdPaper.id })
  }

  @Test
  fun `student research screen hides DRAFT papers, separates sample references, and renders Read PDF for published HTTPS PDFs`() = runTest {
    val publishedWithPdf = com.example.data.model.ResearchPaper(
      id = "pub_pdf_paper_1",
      title = "Evidence-Based Oxygen Titration in COPD Ward Nursing",
      authors = "N. Verma, RN MSN",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Adult Health (Medical-Surgical) Nursing I and II",
      journal = "Pulmonary Nursing Journal",
      doi = "10.1000/pnj.2025.12",
      evidenceLevel = "Level I (RCT)",
      abstractText = "Target SpO2 88-92% nurse-driven oxygen titration protocol.",
      keyFindings = listOf("Reduced hypercapnic acidosis admissions by 29%."),
      clinicalImplication = "Titrate nasal cannula flow to target SpO2 order.",
      pdfUrl = "https://journals.example.org/pulm/oxygen_titration_2025.pdf",
      keywords = listOf("COPD", "oxygen titration", "nursing"),
      status = ResearchPaperStatus.PUBLISHED,
      createdBy = "usr_admin_sarah",
      isSampleReference = false
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(publishedWithPdf) + TestFixtures.sampleManagedResearchPapers
    )
    val viewModel = NursingViewModel(repo)

    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ResearchScreen(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    // Published live papers must appear; Draft paper must stay hidden from students
    composeTestRule.onNodeWithTag("research_published_section_header").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_lazy_column")
      .performScrollToNode(hasTestTag("research_card_pub_pdf_paper_1"))
    composeTestRule.onNodeWithTag("research_card_pub_pdf_paper_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_card_test_rp_draft").assertDoesNotExist()

    // Open published live paper WITH HTTPS PDF -> Read PDF & Download PDF exist
    composeTestRule.onNodeWithTag("research_card_pub_pdf_paper_1").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").assertIsDisplayed().assertIsEnabled()
    composeTestRule.onNodeWithTag("research_detail_download_pdf_btn").assertIsDisplayed().assertIsEnabled()
    composeTestRule.onNodeWithTag("research_detail_close_btn").performClick()
    composeTestRule.waitForIdle()

    // Bundled sample reference entries are permanently removed
    composeTestRule.onNodeWithTag("research_sample_section_header").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_card_rp1").assertDoesNotExist()
  }

  @Test
  fun `cloud mode exposes explicit Firestore failure without silent mock fallback or bundled sample references`() = runTest {
    val repo = NursingRepository(useCloudBackend = true)
    val viewModel = NursingViewModel(repo)

    // Cloud mode must never inject dummy or bundled sample papers
    assertTrue("Live researchPapers must be empty before Firestore sync", viewModel.researchPapers.value.isEmpty())
    assertTrue("Bundled sampleResearchPapers must be empty in production", viewModel.sampleResearchPapers.value.isEmpty())

    // Refresh without initialized Firebase must fail explicitly and populate researchPapersError
    val res = viewModel.refreshResearchPapers()
    assertTrue("Refresh without Firestore must fail explicitly", res.isFailure)
    assertNotNull("researchPapersError must capture explicit error", viewModel.researchPapersError.value)
    assertTrue("Live feed must remain empty on Firestore error", viewModel.researchPapers.value.isEmpty())

    composeTestRule.setContent {
      MyApplicationTheme {
        ResearchScreen(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("research_error_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_retry_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_error_state").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_coming_soon_banner").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_sample_section_header").assertDoesNotExist()
  }

  @Test
  fun `admin research paper dialog shows PDF URL only, omits upload controls, and saves Google Drive download links`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = TestFixtures.sampleManagedResearchPapers
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    val driveDownloadUrl = "https://drive.google.com/uc?export=download&id=1AbCdeFgHiJkLmNoPqRsTuVwXyZ"
    assertTrue(ResearchPdfHelper.validateCloudPdfUrl(driveDownloadUrl).isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_research").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_add_research_paper_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_research_paper_dialog").assertIsDisplayed()

    // Confirm Upload PDF options, pickers, and upload warnings are completely removed
    composeTestRule.onNodeWithTag("admin_paper_pdf_method_upload").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_paper_pdf_method_url").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_paper_select_pdf_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_paper_pdf_upload_panel").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_paper_upload_unconfigured_banner").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_paper_selected_pdf_card").assertDoesNotExist()
    composeTestRule.onAllNodesWithText("Upload PDF", substring = true, ignoreCase = true)
      .assertCountEquals(0)

    // PDF URL field remains available and saves Google Drive converted download links cleanly
    composeTestRule.onNodeWithTag("admin_paper_title_input")
      .performScrollTo()
      .performTextInput("Early Sepsis Recognition in Step-Down Units")
    composeTestRule.onNodeWithTag("admin_paper_authors_input")
      .performScrollTo()
      .performTextInput("Dr. R. Mehta, RN")
    composeTestRule.onNodeWithTag("admin_paper_journal_input")
      .performScrollTo()
      .performTextInput("Indian Journal of Critical Care Nursing")
    composeTestRule.onNodeWithTag("admin_paper_abstract_input")
      .performScrollTo()
      .performTextInput("Prospective validation of nurse-initiated sepsis alerts.")
    composeTestRule.onNodeWithTag("admin_paper_keywords_input")
      .performScrollTo()
      .performTextInput("sepsis, triage, nursing")
    composeTestRule.onNodeWithTag("admin_paper_pdf_url_input")
      .performScrollTo()
      .assertIsDisplayed()
      .performTextInput(driveDownloadUrl)
    composeTestRule.onNodeWithTag("admin_paper_status_PUBLISHED").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("admin_save_research_paper_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_research_paper_dialog").assertDoesNotExist()

    val savedPaper = viewModel.researchPapers.value.find {
      it.title == "Early Sepsis Recognition in Step-Down Units"
    }
    assertNotNull(savedPaper)
    assertEquals(driveDownloadUrl, savedPaper!!.pdfUrl)
    assertEquals(ResearchPaperStatus.PUBLISHED, savedPaper.status)
    assertTrue(savedPaper.hasValidPdf)
  }
}
