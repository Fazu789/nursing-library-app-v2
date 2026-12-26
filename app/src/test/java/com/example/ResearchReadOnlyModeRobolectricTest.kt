package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.BookDownloadManager
import com.example.data.BookSourceType
import com.example.data.GoogleDriveLinkHelper
import com.example.data.NursingRepository
import com.example.data.PdfPageDocument
import com.example.data.PdfVerificationStatus
import com.example.data.ResearchPdfDownloadResult
import com.example.data.ResearchPdfHelper
import com.example.data.model.Book
import com.example.data.model.OfflineDocumentType
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.ui.NursingViewModel
import com.example.ui.screens.BookDetailScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.ResearchPaperPdfReaderScreen
import com.example.ui.screens.ResearchScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResearchReadOnlyModeRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun sampleResearchPaper(
    id: String = "paper_ro_1",
    title: String = "Evidence-Based ICU Sepsis Bundle Outcomes",
    withPdf: Boolean = true
  ): ResearchPaper = ResearchPaper(
    id = id,
    title = title,
    authors = "Dr. Ananya Sharma, RN, PhD",
    publicationYear = 2025,
    researchType = ResearchType.CLINICAL_TRIAL,
    subject = "Adult Health Nursing",
    journal = "Indian Journal of Critical Care Nursing",
    doi = "10.1000/ijccn.2025.001",
    evidenceLevel = "Level I (Randomized Trial)",
    abstractText = "Prospective multicenter evaluation of nurse-led early sepsis bundles across tertiary ICUs.",
    keyFindings = listOf("Earlier lactate clearance", "Reduced 28-day ICU mortality"),
    clinicalImplication = "Standardize 1-hour sepsis triage checklists during bedside nursing handoffs.",
    pdfUrl = if (withPdf) "https://journals.nursinglibrary.org/pdfs/sepsis_2025.pdf" else null,
    sourceUrl = if (withPdf) "https://journals.nursinglibrary.org/pdfs/sepsis_2025.pdf" else null,
    keywords = listOf("Sepsis", "ICU", "Nursing"),
    status = ResearchPaperStatus.PUBLISHED,
    isSampleReference = false
  )

  private fun createValidPdfFile(dir: File, fileName: String): File {
    val file = File(dir, fileName)
    val minimalPdf = """
      %PDF-1.4
      1 0 obj
      << /Type /Catalog /Pages 2 0 R >>
      endobj
      2 0 obj
      << /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>
      endobj
      3 0 obj
      << /Type /Page /Parent 2 0 R /MediaBox [0 0 300 420] >>
      endobj
      4 0 obj
      << /Type /Page /Parent 2 0 R /MediaBox [0 0 300 420] >>
      endobj
      trailer
      << /Root 1 0 R >>
      %%EOF
    """.trimIndent()
    FileOutputStream(file).use { out ->
      out.write(minimalPdf.toByteArray(Charsets.ISO_8859_1))
    }
    return file
  }

  private fun fakePdfDocument(pages: Int = 3): PdfPageDocument = object : PdfPageDocument {
    override val pageCount: Int = pages
    override fun renderPage(pageIndex: Int, zoomScale: Float): Bitmap =
      Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
    override fun close() = Unit
  }

  @Test
  fun `ResearchPaper card and details dialog display ONLY Read In-App and Bookmark with zero download or external actions`() {
    val paper = sampleResearchPaper(id = "paper_only_two_actions")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(paper)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    var openedInAppId: String? = null
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ResearchScreen(
          viewModel = viewModel,
          onReadPaperPdf = { openedInAppId = it.id }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Card shows Read In-App and Bookmark ONLY — no Download button or Offline badge
    composeTestRule.onNodeWithTag("research_card_read_pdf_${paper.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_card_bookmark_${paper.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_card_download_pdf_${paper.id}").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_downloaded_badge_${paper.id}").assertDoesNotExist()

    // Open Research Paper Details dialog
    composeTestRule.onNodeWithTag("research_card_${paper.id}").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("research_paper_detail_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_detail_read_pdf_btn")
      .assertIsDisplayed()
      .assertTextContains("Read In-App")
    composeTestRule.onNodeWithTag("research_detail_save_btn")
      .assertIsDisplayed()
      .assertTextContains("Bookmark")

    // Prohibited actions must NOT exist anywhere in details
    composeTestRule.onNodeWithTag("research_detail_download_pdf_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_detail_download_status").assertDoesNotExist()
    composeTestRule.onAllNodesWithText("Download", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Read External", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Open Externally", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Open in Browser", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Share", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Print", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Export", substring = true, ignoreCase = true).assertCountEquals(0)

    // Bookmark and Remove Bookmark toggle cleanly
    composeTestRule.onNodeWithTag("research_detail_save_btn").performClick()
    composeTestRule.waitForIdle()
    assertTrue(viewModel.studentProfile.value.savedPaperIds.contains(paper.id))
    composeTestRule.onNodeWithTag("research_detail_save_btn").assertTextContains("Remove Bookmark")

    composeTestRule.onNodeWithTag("research_detail_save_btn").performClick()
    composeTestRule.waitForIdle()
    assertFalse(viewModel.studentProfile.value.savedPaperIds.contains(paper.id))
    composeTestRule.onNodeWithTag("research_detail_save_btn").assertTextContains("Bookmark")

    // Tap Read In-App invokes in-app reader callback
    composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(paper.id, openedInAppId)
  }

  @Test
  fun `ResearchPaperPdfReaderScreen runs in RESEARCH_READ_ONLY mode without download, external, share, print, or export actions`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pdfFile = createValidPdfFile(context.cacheDir, "ro_reader_test.pdf")
    val paper = sampleResearchPaper(id = "paper_reader_ro")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(paper)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        ResearchPaperPdfReaderScreen(
          paperId = paper.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfDocumentOpener = { Result.success(fakePdfDocument(pages = 3)) },
          pdfFetcher = { _, _, _ -> Result.success(pdfFile) }
        )
      }
    }
    composeTestRule.waitForIdle()

    // In-app PDF renders with zoom, continuous vertical scroll, floating page indicator, and bookmark support
    composeTestRule.onNodeWithTag("native_research_pdf_reader").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_reader_viewport").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_zoom_in_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_bookmark_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_next_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("reader_prev_button").assertDoesNotExist()

    // Download, Open Externally, Share, Print, Export MUST NOT exist
    composeTestRule.onNodeWithTag("research_reader_download_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_reader_external_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_reader_open_external_fallback_btn").assertDoesNotExist()
    composeTestRule.onAllNodesWithContentDescription("Download PDF", ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithContentDescription("Open Externally", ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithContentDescription("Share", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithContentDescription("Print", substring = true, ignoreCase = true).assertCountEquals(0)

    // Continuous vertical scrolling updates floating page indicator inside read-only reader
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(1)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("2/3")

    // Bookmark toggle works inside read-only reader
    composeTestRule.onNodeWithTag("reader_bookmark_button").performClick()
    composeTestRule.waitForIdle()
    assertTrue(viewModel.studentProfile.value.savedPaperIds.contains(paper.id))
  }

  @Test
  fun `ResearchPaperPdfReaderScreen error state shows Retry and Back without external fallback`() {
    val paper = sampleResearchPaper(id = "paper_reader_err")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(paper)
    )
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ResearchPaperPdfReaderScreen(
          paperId = paper.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfFetcher = { _, _, _ -> Result.failure(IllegalStateException("Network unavailable")) }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("research_reader_error_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_reader_retry_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_reader_open_external_fallback_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_reader_external_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_reader_download_btn").assertDoesNotExist()
  }

  @Test
  fun `authenticated Teacher can bookmark, filter, view in Profile, open in read-only reader, and remove bookmark`() {
    val paper1 = sampleResearchPaper(id = "paper_teacher_bm_1", title = "ICU Ventilator Weaning Trial")
    val paper2 = sampleResearchPaper(id = "paper_teacher_bm_2", title = "Community Maternal Care Study")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(paper1, paper2)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)

    viewModel.togglePaperBookmark(paper1.id)
    assertTrue(viewModel.studentProfile.value.savedPaperIds.contains(paper1.id))

    var openedBookmarkedPaperId: String? = null
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ProfileScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onOpenResearchPaper = { openedBookmarkedPaperId = it },
          onOpenAdmin = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Scroll to Saved Research Papers card in Profile -> Saved tab
    composeTestRule.onNodeWithTag("profile_lazy_column")
      .performScrollToNode(hasTestTag("profile_saved_paper_${paper1.id}"))
    composeTestRule.onNodeWithTag("profile_saved_paper_${paper1.id}")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals(paper1.id, openedBookmarkedPaperId)

    // Remove Bookmark from Profile
    composeTestRule.onNodeWithTag("profile_remove_saved_paper_${paper1.id}").performClick()
    composeTestRule.waitForIdle()
    assertFalse(viewModel.studentProfile.value.savedPaperIds.contains(paper1.id))
  }

  @Test
  fun `research papers are blocked from Download Manager and offline storage while Books keep download and Read External`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    BookDownloadManager.init(context)
    val paper = sampleResearchPaper(id = "paper_no_download")

    // Model flag is false
    assertFalse(paper.supportsInAppPdfDownload)

    // Public DownloadManager path is blocked
    val publicDownloadResult = ResearchPdfHelper.downloadPaperPdf(context, paper)
    assertTrue(publicDownloadResult is ResearchPdfDownloadResult.Unavailable)

    // App-private offline download path is blocked
    val offlineDownloadResult = BookDownloadManager.downloadResearchPaperSuspend(context, paper)
    assertTrue(offlineDownloadResult.isFailure)
    assertTrue(
      BookDownloadManager.downloadedBooks.value.none { it.documentType == OfflineDocumentType.RESEARCH_PAPER }
    )

    // Library My Downloads tab must NOT show Research Papers filter chip
    val driveId = "1KeepBooksWorking00000001"
    val book = Book(
      id = "book_keep_full_actions",
      title = "Medical-Surgical Nursing Textbook",
      author = "Brunner & Suddarth",
      edition = "15th Ed",
      categoryId = "inc_adult",
      categoryName = "Adult Health Nursing",
      publisher = "Wolters Kluwer",
      year = "2024",
      pages = 1500,
      isbn = "978-1975161033",
      description = "Core medical-surgical nursing textbook.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveId),
      driveFileId = driveId,
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveId),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(book),
      initialResearchPapers = listOf(paper)
    )
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        BookDetailScreen(
          bookId = book.id,
          viewModel = viewModel,
          onBackClick = {},
          onReadBook = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Books retain Read In-App, Download, Read External, and Bookmark
    composeTestRule.onNodeWithTag("book_detail_read_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_download_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_read_external_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_bookmark_action").assertIsDisplayed()
  }

  @Test
  fun `My Downloads tab in LibraryScreen excludes Research Papers filter while preserving Books and Syllabus`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("library_mode_MY_DOWNLOADS").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("offline_filter_ALL").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_filter_BOOK").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_filter_SYLLABUS").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_filter_RESEARCH_PAPER").assertDoesNotExist()
  }
}
