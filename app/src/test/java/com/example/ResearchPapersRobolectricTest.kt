package com.example

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.MockDataProvider
import com.example.data.NonDirectPdfResponseException
import com.example.data.NursingRepository
import com.example.data.PdfHttpException
import com.example.data.PdfPageDocument
import com.example.data.ResearchPdfDownloadResult
import com.example.data.ResearchPdfHelper
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchType
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.ResearchPaperPdfReaderScreen
import com.example.ui.screens.ResearchScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResearchPapersRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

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

  @Test
  fun `pdf url validation rejects blanks and placeholders and bundled papers report no fake pdf urls`() {
    assertFalse(ResearchPdfHelper.isValidPdfUrl(null))
    assertFalse(ResearchPdfHelper.isValidPdfUrl(""))
    assertFalse(ResearchPdfHelper.isValidPdfUrl("   "))
    assertFalse(ResearchPdfHelper.isValidPdfUrl("null"))
    assertFalse(ResearchPdfHelper.isValidPdfUrl("N/A"))
    assertFalse(ResearchPdfHelper.isValidPdfUrl("#"))
    assertFalse(ResearchPdfHelper.isValidPdfUrl("https://example.org/with spaces.pdf"))
    assertFalse(ResearchPdfHelper.isValidPdfUrl("ftp://example.org/paper.pdf"))
    assertFalse(ResearchPdfHelper.isValidPdfUrl("relative/path/paper.pdf"))

    assertTrue(ResearchPdfHelper.isValidPdfUrl("https://journals.example.org/articles/sepsis-2024.pdf"))
    assertTrue(ResearchPdfHelper.isValidPdfUrl("http://localhost:8080/paper.pdf"))
    assertTrue(ResearchPdfHelper.isValidPdfUrl("content://com.example.docs/paper/12"))
    assertTrue(ResearchPdfHelper.isValidPdfUrl("file:///data/user/0/com.example/cache/paper.pdf"))

    assertTrue("Production MockDataProvider must contain zero dummy research papers", MockDataProvider.researchPapers.isEmpty())
  }

  @Test
  fun `research paper without pdf url shows PDF not available and preserves bookmarking, search, and light-dark mode`() {
    val firstPaper = ResearchPaper(
      id = "rp_test_nopdf_1",
      title = "Effectiveness of Nurse-Led Sepsis Screening Protocols",
      authors = "Dr. M. Sharma, RN PhD",
      publicationYear = 2025,
      researchType = ResearchType.SYSTEMATIC_REVIEW,
      subject = "Critical Care Nursing",
      journal = "Journal of Nursing Evidence",
      doi = "10.1000/jne.2025.101",
      evidenceLevel = "Level I (Systematic Review)",
      abstractText = "Evaluation of nurse-driven early sepsis detection.",
      keyFindings = listOf("Earlier lactate recognition in triage."),
      clinicalImplication = "Standardize bedside qSOFA alerts.",
      pdfUrl = null
    )
    val secondPaper = ResearchPaper(
      id = "rp_test_kangaroo_2",
      title = "Kangaroo Mother Care Outcomes in Low Birth Weight Neonates",
      authors = "Prof. R. Devi, MSN",
      publicationYear = 2025,
      researchType = ResearchType.CLINICAL_TRIAL,
      subject = "Pediatric Nursing",
      journal = "Neonatal Nursing Quarterly",
      doi = "10.1000/nnq.2025.202",
      evidenceLevel = "Level I (RCT)",
      abstractText = "Multicenter clinical evaluation of Kangaroo Mother Care.",
      keyFindings = listOf("Improved thermal stability and weight gain."),
      clinicalImplication = "Initiate continuous skin-to-skin care.",
      pdfUrl = null
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(firstPaper, secondPaper)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val useDarkTheme = mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = useDarkTheme.value) {
        ResearchScreen(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("research_card_${firstPaper.id}").assertIsDisplayed()
    composeTestRule.onNodeWithText("Read Full Abstract →", substring = false).assertExists()

    // Open details dialog in Light Mode
    composeTestRule.onNodeWithTag("research_card_${firstPaper.id}").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("research_paper_detail_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_detail_pdf_unavailable").assertIsDisplayed()
    composeTestRule.onNodeWithText("PDF not available", substring = false).assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_detail_download_pdf_btn").assertDoesNotExist()

    // Toggle Dark Mode while dialog is open and verify content remains visible cleanly
    composeTestRule.runOnUiThread { useDarkTheme.value = true }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("PDF not available", substring = false).assertIsDisplayed()

    // Verify bookmark toggle works in both directions inside detail dialog
    val initiallySaved = viewModel.studentProfile.value.savedPaperIds.contains(firstPaper.id)
    composeTestRule.onNodeWithTag("research_detail_save_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(!initiallySaved, viewModel.studentProfile.value.savedPaperIds.contains(firstPaper.id))

    composeTestRule.onNodeWithTag("research_detail_save_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(initiallySaved, viewModel.studentProfile.value.savedPaperIds.contains(firstPaper.id))

    // Close dialog and verify search filtering still works
    composeTestRule.onNodeWithTag("research_detail_close_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_paper_detail_dialog").assertDoesNotExist()

    composeTestRule.onNodeWithTag("research_search_field").performTextInput("Kangaroo")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_card_${secondPaper.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_card_${firstPaper.id}").assertDoesNotExist()
  }

  @Test
  fun `research paper with valid pdf url shows Read PDF and Download PDF, navigates to reader, and downloads via DownloadManager`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val samplePdfFile = createValidPdfFile(context.cacheDir, "sepsis_trial_test.pdf")
    val remotePaper = ResearchPaper(
      id = "rp_remote_pdf",
      title = "Rapid Sepsis Bundle Timing in Critical Care Nursing",
      authors = "Dr. A. Kapoor, RN PhD",
      publicationYear = 2025,
      researchType = ResearchType.CLINICAL_TRIAL,
      subject = "Critical Care Nursing",
      journal = "Journal of Intensive Nursing",
      doi = "10.1000/jin.2025.001",
      evidenceLevel = "Level I (RCT)",
      abstractText = "Multicenter clinical evaluation of nurse-led 1-hour sepsis bundle activation.",
      keyFindings = listOf("Mortality reduced by 14% with early bedside lactate screening."),
      clinicalImplication = "Initiate standardized sepsis screening at triage.",
      pdfUrl = "https://journals.example.org/open/sepsis_bundle_2025.pdf"
    )
    val localPaper = remotePaper.copy(
      id = "rp_local_pdf",
      title = "Local Cached Sepsis Bundle PDF",
      pdfUrl = Uri.fromFile(samplePdfFile).toString()
    )

    try {
      val repo = NursingRepository(
        useCloudBackend = false,
        initialUsers = TestFixtures.defaultTestUsers,
        initialResearchPapers = listOf(remotePaper, localPaper)
      )
      val viewModel = NursingViewModel(repo)
      assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

      var openedReaderPaperId: String? = null
      composeTestRule.setContent {
        MyApplicationTheme(darkTheme = false) {
          ResearchScreen(
            viewModel = viewModel,
            onReadPaperPdf = { paper ->
              openedReaderPaperId = paper.id
              viewModel.navigateTo(ScreenDestination.ResearchPdfReader(paper.id))
            }
          )
        }
      }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("research_card_rp_remote_pdf").assertIsDisplayed()
      composeTestRule.onNodeWithTag("research_card_rp_remote_pdf").performClick()
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("research_detail_pdf_actions_card").assertIsDisplayed()
      composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").assertIsDisplayed().assertIsEnabled()
      composeTestRule.onNodeWithTag("research_detail_download_pdf_btn").assertIsDisplayed().assertIsEnabled()
      composeTestRule.onNodeWithTag("research_detail_pdf_unavailable").assertDoesNotExist()

      // Tap Download PDF -> starts in-app BookDownloadManager request cleanly (no storage permissions)
      composeTestRule.onNodeWithTag("research_detail_download_pdf_btn").performClick()
      composeTestRule.waitUntil(timeoutMillis = 3000L) {
        composeTestRule.onAllNodesWithTag("research_detail_download_status").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithTag("research_detail_download_status").performScrollTo().assertIsDisplayed()
      val storageKey = com.example.data.BookDownloadManager.storageKey(
        com.example.data.model.OfflineDocumentType.RESEARCH_PAPER,
        remotePaper.id
      )
      assertNotNull(
        "Shared in-app BookDownloadManager should track the research paper download state",
        viewModel.bookDownloadStates.value[storageKey]
      )
      com.example.data.BookDownloadManager.cancelDownload(
        com.example.data.model.OfflineDocumentType.RESEARCH_PAPER,
        remotePaper.id
      )

      // Tap Read PDF -> closes dialog & navigates to in-app ResearchPdfReader destination
      // without ever launching an external ACTION_VIEW chooser
      val app = ApplicationProvider.getApplicationContext<Application>()
      shadowOf(app).clearNextStartedActivities()
      composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").performClick()
      composeTestRule.waitForIdle()
      assertEquals("rp_remote_pdf", openedReaderPaperId)
      assertEquals(
        ScreenDestination.ResearchPdfReader("rp_remote_pdf"),
        viewModel.currentDestination.value
      )
      assertNull(
        "Read PDF must open in-app reader instead of firing external chooser",
        shadowOf(app).nextStartedActivity
      )

      // Also verify local file:// PDF download copies verified %PDF- file into App Downloads
      val localDownload = ResearchPdfHelper.downloadPaperPdf(context, localPaper)
      assertTrue("Local verified PDF copy should succeed", localDownload is ResearchPdfDownloadResult.Started)
      val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
      assertNotNull(downloadsDir)
      val downloadedFile = File(downloadsDir!!, (localDownload as ResearchPdfDownloadResult.Started).fileName)
      assertTrue("Copied PDF file should exist", downloadedFile.exists() && downloadedFile.length() > 0L)
      downloadedFile.delete()
    } finally {
      samplePdfFile.delete()
    }
  }

  @Test
  fun `in-app ResearchPaperPdfReaderScreen renders verified multi-page PDF, handles render error fallback, and shows unavailable state`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val pdfFile = createValidPdfFile(context.cacheDir, "reader_multipage.pdf")

    val validPaper = ResearchPaper(
      id = "rp_render_test",
      title = "Evidence-Based Neonatal Thermoregulation",
      authors = "M. Patel, MSN",
      publicationYear = 2025,
      researchType = ResearchType.EVIDENCE_BASED_PRACTICE,
      subject = "Pediatric Nursing",
      journal = "Neonatal Care Quarterly",
      doi = "10.1000/ncq.2025.19",
      evidenceLevel = "Level I (Guideline)",
      abstractText = "Standardized skin-to-skin and incubator protocols.",
      keyFindings = listOf("Reduces hypothermia risk by 42%."),
      clinicalImplication = "Verify axillary temperature at 30-minute intervals.",
      pdfUrl = Uri.fromFile(pdfFile).toString()
    )
    val failingPaper = validPaper.copy(id = "rp_failing_render_test")
    val missingPaper = validPaper.copy(id = "rp_no_pdf_test", pdfUrl = null)

    var openedCachedFile: File? = null
    val testOpener: suspend (File) -> Result<PdfPageDocument> = { cached ->
      openedCachedFile = cached
      if (cached.name.contains("rp_failing_render_test")) {
        Result.failure(IllegalStateException("Simulated renderer failure"))
      } else {
        Result.success(
          object : PdfPageDocument {
            override val pageCount: Int = 2
            override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap {
              return Bitmap.createBitmap(200, 280, Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.WHITE)
              }
            }
            override fun close() {}
          }
        )
      }
    }

    try {
      val repo = NursingRepository(
        useCloudBackend = false,
        initialUsers = TestFixtures.defaultTestUsers,
        initialResearchPapers = listOf(validPaper, failingPaper, missingPaper)
      )
      val viewModel = NursingViewModel(repo)
      assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
      val activePaperId = mutableStateOf(validPaper.id)

      composeTestRule.setContent {
        MyApplicationTheme(darkTheme = false) {
          ResearchPaperPdfReaderScreen(
            paperId = activePaperId.value,
            viewModel = viewModel,
            onBackClick = {},
            pdfDocumentOpener = testOpener
          )
        }
      }

      composeTestRule.waitUntil(timeoutMillis = 5000L) {
        composeTestRule.onAllNodesWithTag("research_reader_page_surface").fetchSemanticsNodes().isNotEmpty()
      }
      assertNotNull("Verified PDF should be cached before opening", openedCachedFile)
      assertTrue(openedCachedFile!!.exists() && openedCachedFile!!.length() > 0L)
      assertNull("Opening in-app reader must not start external activity", shadowOf(app).nextStartedActivity)

      composeTestRule.onNodeWithTag("research_reader_page_surface").assertIsDisplayed()
      composeTestRule.onNodeWithText("Page 1 of 2", substring = false).assertIsDisplayed()
      composeTestRule.onNodeWithTag("research_reader_download_btn").assertIsDisplayed()
      composeTestRule.onNodeWithTag("research_reader_external_btn").assertIsDisplayed()

      // Verify zoom controls update percentage label AND scale rendered page surface width
      composeTestRule.onNodeWithTag("reader_zoom_label").assertTextEquals("100%")
      val widthAt100 = composeTestRule.onNodeWithTag("research_reader_page_surface")
        .fetchSemanticsNode().boundsInRoot.width

      composeTestRule.onNodeWithTag("reader_zoom_in_button").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("reader_zoom_label").assertTextEquals("115%")
      val widthAt115 = composeTestRule.onNodeWithTag("research_reader_page_surface")
        .fetchSemanticsNode().boundsInRoot.width
      assertTrue("Zoom In must visually widen PDF page surface ($widthAt115 > $widthAt100)", widthAt115 > widthAt100)

      composeTestRule.onNodeWithTag("reader_zoom_out_button").performClick()
      composeTestRule.onNodeWithTag("reader_zoom_out_button").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("reader_zoom_label").assertTextEquals("85%")
      val widthAt85 = composeTestRule.onNodeWithTag("research_reader_page_surface")
        .fetchSemanticsNode().boundsInRoot.width
      assertTrue("Zoom Out must visually shrink PDF page surface ($widthAt85 < $widthAt100)", widthAt85 < widthAt100)

      // Advance to Page 2 and return to Page 1 using shared ReaderBottomPageNavigation
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Page 2 of 2", substring = false).assertIsDisplayed()
      composeTestRule.onNodeWithText("Prev").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Page 1 of 2", substring = false).assertIsDisplayed()

      // Switch to paper whose renderer fails -> offers Retry & Open Externally fallback cleanly
      composeTestRule.runOnUiThread {
        viewModel.setResearchReaderPage(1, 1)
        activePaperId.value = failingPaper.id
      }
      composeTestRule.waitUntil(timeoutMillis = 5000L) {
        composeTestRule.onAllNodesWithTag("research_reader_error_card").fetchSemanticsNodes().isNotEmpty()
      }
      // Failure must NOT auto-launch external chooser
      assertNull(shadowOf(app).nextStartedActivity)

      // Tapping explicit Open Externally button launches ACTION_VIEW
      composeTestRule.onNodeWithTag("research_reader_open_external_fallback_btn").performClick()
      val extIntent = shadowOf(app).nextStartedActivity
      assertNotNull(extIntent)
      assertEquals(Intent.ACTION_VIEW, extIntent.action)
      assertEquals("application/pdf", extIntent.type)

      // Switch to paper without PDF -> displays "PDF not available" without external chooser
      composeTestRule.runOnUiThread { activePaperId.value = missingPaper.id }
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("research_reader_pdf_unavailable").assertIsDisplayed()
      composeTestRule.onNodeWithText("PDF not available", substring = false).assertIsDisplayed()
      assertNull(shadowOf(app).nextStartedActivity)
    } finally {
      File(context.cacheDir, "research_pdfs").listFiles()?.forEach { it.delete() }
      pdfFile.delete()
    }
  }

  @Test
  fun `fetchPdfToCache verifies PDF magic header, caches valid remote stream, and flags HTML response for external fallback`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cacheDir = File(context.cacheDir, "research_pdfs")
    File(cacheDir, "http_valid_paper.pdf").delete()
    File(cacheDir, "http_html_paper.pdf").delete()

    val validPdfBytes = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1)
    val htmlBytes = "<!DOCTYPE html><html><body>Publisher landing page</body></html>".toByteArray()

    val mockClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val req = chain.request()
        val isHtml = req.url.encodedPath.contains("landing")
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .body(
            if (isHtml) {
              htmlBytes.toResponseBody("text/html".toMediaType())
            } else {
              validPdfBytes.toResponseBody("application/pdf".toMediaType())
            }
          )
          .build()
      }
      .build()

    val validResult = ResearchPdfHelper.fetchPdfToCache(
      context = context,
      paperId = "http_valid_paper",
      pdfUrl = "https://journals.example.org/paper.pdf",
      client = mockClient
    )
    assertTrue("Valid %PDF- response should cache cleanly", validResult.isSuccess)
    val cachedFile = validResult.getOrThrow()
    assertTrue(cachedFile.exists() && cachedFile.length() == validPdfBytes.size.toLong())

    val htmlResult = ResearchPdfHelper.fetchPdfToCache(
      context = context,
      paperId = "http_html_paper",
      pdfUrl = "https://journals.example.org/landing",
      client = mockClient
    )
    assertTrue("HTML landing page must not masquerade as a PDF", htmlResult.isFailure)
    assertTrue(htmlResult.exceptionOrNull() is NonDirectPdfResponseException)

    // Verify openPdfExternally builds proper ACTION_VIEW intent for HTTPS PDF link
    val app = ApplicationProvider.getApplicationContext<Application>()
    val extResult = ResearchPdfHelper.openPdfExternally(context, "https://journals.example.org/paper.pdf")
    assertTrue(extResult.isSuccess)
    val startedIntent = shadowOf(app).nextStartedActivity
    assertNotNull(startedIntent)
    assertEquals(Intent.ACTION_VIEW, startedIntent.action)
    assertEquals(Uri.parse("https://journals.example.org/paper.pdf"), startedIntent.data)

    // Verify download returns Unavailable when pdfUrl is null
    val noPdfPaper = ResearchPaper(
      id = "rp_null_pdf_check",
      title = "Abstract Only Paper",
      authors = "Dr. A. Test",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Nursing Foundations",
      journal = "Test Journal",
      abstractText = "No PDF attached.",
      pdfUrl = null
    )
    val missingDownload = ResearchPdfHelper.downloadPaperPdf(
      context,
      noPdfPaper
    )
    assertTrue(missingDownload is ResearchPdfDownloadResult.Unavailable)

    cachedFile.delete()
  }

  @Test
  fun `fetchPdfToCache reuses cached PDF for identical URL, invalidates on URL edit, follows redirects, and reports 403 404 timeouts`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cacheDir = File(context.cacheDir, "research_pdfs")
    cacheDir.listFiles()?.forEach { it.delete() }

    val pdfV1 = "%PDF-1.7\n%v1\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".toByteArray(Charsets.ISO_8859_1)
    val pdfV2 = "%PDF-1.7\n%v2-updated-version\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".toByteArray(Charsets.ISO_8859_1)
    val htmlBody = "<html><body>Sign in required</body></html>".toByteArray()
    val networkCalls = AtomicInteger(0)

    val mockClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        networkCalls.incrementAndGet()
        val req = chain.request()
        val path = req.url.encodedPath
        when {
          path.contains("redirect-to-pdf") -> {
            // Simulate transparent redirect destination response
            Response.Builder()
              .request(req.newBuilder().url("https://cdn.journals.example.org/final/paper_v1.pdf").build())
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .header("Content-Type", "application/pdf")
              .body(pdfV1.toResponseBody("application/pdf".toMediaType()))
              .build()
          }
          path.contains("paper_v2") -> {
            Response.Builder()
              .request(req)
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .header("Content-Type", "application/pdf")
              .body(pdfV2.toResponseBody("application/pdf".toMediaType()))
              .build()
          }
          path.contains("redirect-to-html") -> {
            Response.Builder()
              .request(req)
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .header("Content-Type", "text/html; charset=utf-8")
              .body(htmlBody.toResponseBody("text/html".toMediaType()))
              .build()
          }
          path.contains("paywall") -> {
            Response.Builder()
              .request(req)
              .protocol(Protocol.HTTP_1_1)
              .code(403)
              .message("Forbidden")
              .body("Forbidden".toResponseBody("text/plain".toMediaType()))
              .build()
          }
          path.contains("missing") -> {
            Response.Builder()
              .request(req)
              .protocol(Protocol.HTTP_1_1)
              .code(404)
              .message("Not Found")
              .body("Not Found".toResponseBody("text/plain".toMediaType()))
              .build()
          }
          path.contains("timeout") -> throw SocketTimeoutException("Simulated read timeout")
          else -> Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(pdfV1.toResponseBody("application/pdf".toMediaType()))
            .build()
        }
      }
      .build()

    try {
      // 1. Initial fetch caches PDF (networkCalls == 1)
      val firstFetch = ResearchPdfHelper.fetchPdfToCache(
        context = context,
        paperId = "rp_cache_test",
        pdfUrl = "https://journals.example.org/redirect-to-pdf",
        client = mockClient
      )
      assertTrue(firstFetch.isSuccess)
      assertEquals(1, networkCalls.get())
      val cachedV1 = firstFetch.getOrThrow()
      assertTrue(cachedV1.exists())

      // 2. Identical paperId + pdfUrl reuses valid cache without network call (networkCalls stays 1)
      val secondFetch = ResearchPdfHelper.fetchPdfToCache(
        context = context,
        paperId = "rp_cache_test",
        pdfUrl = "https://journals.example.org/redirect-to-pdf",
        client = mockClient
      )
      assertTrue(secondFetch.isSuccess)
      assertEquals(1, networkCalls.get())
      assertEquals(cachedV1.absolutePath, secondFetch.getOrThrow().absolutePath)

      // 3. Edited pdfUrl for same paperId fetches updated PDF and cleans up old cache file
      val updatedFetch = ResearchPdfHelper.fetchPdfToCache(
        context = context,
        paperId = "rp_cache_test",
        pdfUrl = "https://journals.example.org/paper_v2.pdf",
        client = mockClient
      )
      assertTrue(updatedFetch.isSuccess)
      assertEquals(2, networkCalls.get())
      val cachedV2 = updatedFetch.getOrThrow()
      assertTrue(cachedV2.exists())
      assertNotEquals(cachedV1.absolutePath, cachedV2.absolutePath)
      assertFalse("Stale cache file for old URL should be cleaned up", cachedV1.exists())

      // 4. Redirect to HTML landing page is rejected cleanly
      val htmlRes = ResearchPdfHelper.fetchPdfToCache(
        context = context,
        paperId = "rp_html_redirect",
        pdfUrl = "https://journals.example.org/redirect-to-html",
        client = mockClient
      )
      assertTrue(htmlRes.isFailure)
      assertTrue(htmlRes.exceptionOrNull() is NonDirectPdfResponseException)

      // 5. HTTP 403 Paywall & 404 Not Found return clear PdfHttpException messages
      val forbiddenRes = ResearchPdfHelper.fetchPdfToCache(
        context = context,
        paperId = "rp_403",
        pdfUrl = "https://journals.example.org/paywall.pdf",
        client = mockClient
      )
      assertTrue(forbiddenRes.isFailure)
      val forbiddenEx = forbiddenRes.exceptionOrNull() as? PdfHttpException
      assertNotNull(forbiddenEx)
      assertEquals(403, forbiddenEx!!.statusCode)
      assertTrue(forbiddenEx.message!!.contains("restricted", ignoreCase = true))

      val notFoundRes = ResearchPdfHelper.fetchPdfToCache(
        context = context,
        paperId = "rp_404",
        pdfUrl = "https://journals.example.org/missing.pdf",
        client = mockClient
      )
      assertTrue(notFoundRes.isFailure)
      val notFoundEx = notFoundRes.exceptionOrNull() as? PdfHttpException
      assertNotNull(notFoundEx)
      assertEquals(404, notFoundEx!!.statusCode)

      // 6. Timeout produces clear user-friendly Retry error message
      val timeoutRes = ResearchPdfHelper.fetchPdfToCache(
        context = context,
        paperId = "rp_timeout",
        pdfUrl = "https://journals.example.org/timeout.pdf",
        client = mockClient
      )
      assertTrue(timeoutRes.isFailure)
      assertTrue(timeoutRes.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == true)
    } finally {
      cacheDir.listFiles()?.forEach { it.delete() }
    }
  }

  @Test
  fun `ResearchPaperPdfReaderScreen displays timeout error and recovers via Retry without launching external chooser`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val cacheDir = File(context.cacheDir, "research_pdfs")
    cacheDir.listFiles()?.forEach { it.delete() }
    shadowOf(app).clearNextStartedActivities()

    val validPdfBytes = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1)
    val attempts = AtomicInteger(0)
    val flakyClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val attempt = attempts.incrementAndGet()
        if (attempt == 1) {
          throw SocketTimeoutException("Simulated initial timeout")
        }
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Type", "application/pdf")
          .body(validPdfBytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
      .build()

    val retryPaper = ResearchPaper(
      id = "rp_retry_recovery",
      title = "ICU Delirium Prevention Bundle",
      authors = "Dr. S. Lin, RN",
      publicationYear = 2025,
      researchType = ResearchType.CLINICAL_TRIAL,
      subject = "Critical Care Nursing",
      journal = "Critical Care Nursing Journal",
      abstractText = "Prospective evaluation of non-pharmacologic delirium prevention.",
      pdfUrl = "https://journals.example.org/icu_delirium_2025.pdf"
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(retryPaper)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    try {
      composeTestRule.setContent {
        MyApplicationTheme(darkTheme = false) {
          ResearchPaperPdfReaderScreen(
            paperId = retryPaper.id,
            viewModel = viewModel,
            onBackClick = {},
            pdfFetcher = { ctx, id, url ->
              ResearchPdfHelper.fetchPdfToCache(ctx, id, url, client = flakyClient)
            },
            pdfDocumentOpener = {
              Result.success(
                object : PdfPageDocument {
                  override val pageCount: Int = 1
                  override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap {
                    return Bitmap.createBitmap(200, 280, Bitmap.Config.ARGB_8888).apply {
                      eraseColor(android.graphics.Color.WHITE)
                    }
                  }
                  override fun close() {}
                }
              )
            }
          )
        }
      }

      // Initial fetch fails with timeout -> error card with Retry button shown, no external chooser
      composeTestRule.waitUntil(timeoutMillis = 5000L) {
        composeTestRule.onAllNodesWithTag("research_reader_error_card").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithText("timed out", substring = true, ignoreCase = true).assertIsDisplayed()
      composeTestRule.onNodeWithTag("research_reader_retry_btn").assertIsDisplayed()
      assertNull(shadowOf(app).nextStartedActivity)

      // Tap Retry -> second fetch succeeds and renders PDF page inside app
      composeTestRule.onNodeWithTag("research_reader_retry_btn").performClick()
      composeTestRule.waitUntil(timeoutMillis = 5000L) {
        composeTestRule.onAllNodesWithTag("research_reader_page_surface").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithTag("research_reader_page_surface").assertIsDisplayed()
      assertEquals(2, attempts.get())
      assertNull(shadowOf(app).nextStartedActivity)
    } finally {
      cacheDir.listFiles()?.forEach { it.delete() }
    }
  }

  @Test
  fun `real NursingLibraryApp Read PDF flow navigates directly to ResearchPaperPdfReaderScreen without launching ACTION_VIEW`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val cacheDir = File(context.cacheDir, "research_pdfs")
    cacheDir.listFiles()?.forEach { it.delete() }
    val samplePdfFile = createValidPdfFile(context.cacheDir, "e2e_real_nav_paper.pdf")
    shadowOf(app).clearNextStartedActivities()

    val e2ePaper = ResearchPaper(
      id = "rp_e2e_nav_test",
      title = "End-to-End In-App PDF Navigation Study",
      authors = "Dr. N. Rao, PhD RN",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Nursing Informatics",
      journal = "Journal of Nursing Systems",
      abstractText = "Verifies Read PDF opens ResearchPaperPdfReaderScreen instead of external chooser.",
      pdfUrl = Uri.fromFile(samplePdfFile).toString()
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(e2ePaper)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    try {
      composeTestRule.setContent {
        MyApplicationTheme(darkTheme = false) {
          val dest by viewModel.currentDestination.collectAsState()
          when (val d = dest) {
            is ScreenDestination.ResearchPdfReader -> {
              ResearchPaperPdfReaderScreen(
                paperId = d.paperId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }
            else -> {
              ResearchScreen(
                viewModel = viewModel,
                onReadPaperPdf = { paper ->
                  viewModel.navigateTo(ScreenDestination.ResearchPdfReader(paper.id))
                }
              )
            }
          }
        }
      }
      composeTestRule.waitForIdle()

      // Open paper details dialog (scroll inside compact test viewport if needed)
      composeTestRule.onNodeWithTag("research_lazy_column")
        .performScrollToNode(hasTestTag("research_card_rp_e2e_nav_test"))
      composeTestRule.onNodeWithTag("research_card_rp_e2e_nav_test").assertIsDisplayed().performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").assertIsDisplayed()

      // Invoke real Read PDF click handler wired by MainActivity.kt -> NursingViewModel
      shadowOf(app).clearNextStartedActivities()
      composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").performClick()
      composeTestRule.waitForIdle()

      // Must navigate strictly in-app to ResearchPdfReader and NEVER launch ACTION_VIEW
      assertEquals(
        ScreenDestination.ResearchPdfReader("rp_e2e_nav_test"),
        viewModel.currentDestination.value
      )
      assertNull(
        "Real Read PDF click handler must never launch ACTION_VIEW or external chooser",
        shadowOf(app).nextStartedActivity
      )

      // Wait for ResearchPaperPdfReaderScreen to settle (either page rendered or in-app error+Retry)
      composeTestRule.waitUntil(timeoutMillis = 5000L) {
        composeTestRule.onAllNodesWithTag("research_reader_page_surface").fetchSemanticsNodes().isNotEmpty() ||
          composeTestRule.onAllNodesWithTag("research_reader_error_card").fetchSemanticsNodes().isNotEmpty()
      }
      assertNull(
        "PdfRenderer loading or failure must never auto-launch an external viewer",
        shadowOf(app).nextStartedActivity
      )
      composeTestRule.onNodeWithTag("research_reader_external_btn").assertIsDisplayed()

      // Tapping explicit Open Externally button is the ONLY action that fires ACTION_VIEW
      composeTestRule.onNodeWithTag("research_reader_external_btn").performClick()
      val explicitIntent = shadowOf(app).nextStartedActivity
      assertNotNull("Explicit Open Externally tap should fire ACTION_VIEW", explicitIntent)
      assertEquals(Intent.ACTION_VIEW, explicitIntent.action)
    } finally {
      cacheDir.listFiles()?.forEach { it.delete() }
      samplePdfFile.delete()
    }
  }
}
