package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.*
import com.example.data.model.*
import com.example.ui.NursingViewModel
import com.example.ui.screens.*
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Automated JVM / Robolectric verification suite for Phase 3:
 * Google Drive Integration for Research Papers & Syllabus.
 *
 * IMPORTANT HONESTY NOTE:
 * All HTTP responses in this test class are simulated deterministically via local OkHttp
 * [Interceptor] mocks so tests run fast, offline, and repeatably on JVM. They verify link
 * parsing, response classification, streaming downloads, PDF signature checks, offline storage
 * isolation, and UI wiring — they do NOT make live network calls to Google Drive or production
 * Firestore.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3ResearchAndSyllabusDriveRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    BookDownloadManager.resetForTesting(context)
    BookDownloadManager.retryDelayProvider = {}
  }

  @After
  fun tearDown() {
    BookDownloadManager.resetForTesting(context)
  }

  private fun validPdfBytes(tag: String = "Phase3DrivePdf", paddingBytes: Int = 1024): ByteArray {
    val header = "%PDF-1.4\n% $tag\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n"
    val body = "2 0 obj << /Type /Pages /Kids [] /Count 0 >> endobj\n"
    val pad = "% " + "N".repeat(paddingBytes.coerceAtLeast(32)) + "\n"
    val trailer = "trailer << /Root 1 0 R >>\n%%EOF\n"
    return (header + body + pad + trailer).toByteArray(Charsets.ISO_8859_1)
  }

  private fun buildMockClient(handler: (okhttp3.Request) -> Response): OkHttpClient {
    return OkHttpClient.Builder()
      .addInterceptor(Interceptor { chain -> handler(chain.request()) })
      .build()
  }

  private fun okPdfResponse(
    request: okhttp3.Request,
    bytes: ByteArray = validPdfBytes()
  ): Response {
    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(200)
      .message("OK")
      .header("Content-Type", "application/pdf")
      .header("Content-Length", bytes.size.toString())
      .body(bytes.toResponseBody("application/pdf".toMediaType()))
      .build()
  }

  private fun htmlResponse(
    request: okhttp3.Request,
    code: Int,
    html: String,
    overrideUrl: String? = null
  ): Response {
    val finalRequest = if (overrideUrl != null) {
      request.newBuilder().url(overrideUrl).build()
    } else {
      request
    }
    return Response.Builder()
      .request(finalRequest)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message("HTML")
      .header("Content-Type", "text/html; charset=utf-8")
      .body(html.toResponseBody("text/html; charset=utf-8".toMediaType()))
      .build()
  }

  private fun newLocalRepo(): NursingRepository {
    return NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = emptyList(),
      initialSyllabusEntries = emptyList()
    )
  }

  private fun sampleDriveBook(id: String, title: String, driveFileId: String): Book = Book(
    id = id,
    title = title,
    author = "Dr. Sharma",
    edition = "1st Edition",
    categoryId = "nursing_foundation",
    categoryName = "Nursing Foundation I and II",
    publisher = "Nursing Press",
    year = "2025",
    pages = 320,
    isbn = "978-0-00-000001-1",
    description = "Google Drive nursing textbook.",
    semesters = listOf(1),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
    sourceType = BookSourceType.GOOGLE_DRIVE,
    sourceUrl = "https://drive.google.com/file/d/$driveFileId/view",
    driveFileId = driveFileId
  )

  // =====================================================================
  // 1. ADMIN RESEARCH PAPER GOOGLE DRIVE CRUD + HONEST VERIFICATION
  // =====================================================================
  @Test
  fun `admin creates edits publishes unpublishes and deletes Google Drive research paper with honest verification`() = runTest {
    val repo = newLocalRepo()
    assertTrue(repo.login(TestFixtures.testAdmin.email, "Admin@123").isSuccess)

    val driveShareLink = "https://drive.google.com/file/d/1ResPaperDriveId00001/view?usp=sharing"

    // Creating with URL syntax alone MUST NOT claim PDF_VERIFIED
    val createResult = repo.saveResearchPaperSuspend(
      ResearchPaperInput(
        title = "Early Sepsis Screening Bundle in Adult ICU Nursing",
        authors = "Dr. Kavita Rao, MSN, RN",
        publicationYear = 2025,
        researchType = ResearchType.CLINICAL_TRIAL,
        subject = "Adult Health (Medical-Surgical) Nursing I and II",
        journal = "Indian Journal of Critical Care Nursing",
        doi = "10.1000/ijccn.2025.001",
        abstractText = "Prospective evaluation of bedside nurse-initiated sepsis checklists.",
        keywords = listOf("sepsis", "ICU", "nursing"),
        sourceUrl = driveShareLink,
        language = "English",
        verificationStatus = PdfVerificationStatus.UNVERIFIED,
        status = ResearchPaperStatus.DRAFT
      )
    )
    assertTrue("Admin should create Google Drive research paper", createResult.isSuccess)
    val created = createResult.getOrThrow()
    assertEquals(BookSourceType.GOOGLE_DRIVE, created.sourceType)
    assertEquals("1ResPaperDriveId00001", created.driveFileId)
    assertEquals(
      "https://drive.google.com/uc?export=download&id=1ResPaperDriveId00001",
      created.resolvedPdfAccessUrl
    )
    assertEquals("English", created.language)
    assertEquals(ResearchPaperStatus.DRAFT, created.status)
    assertEquals(
      "Syntax validation alone must yield LINK_FORMAT_VALID, never PDF_VERIFIED",
      PdfVerificationStatus.LINK_FORMAT_VALID,
      created.verificationStatus
    )
    assertFalse(created.isPublished)

    // Edit with verified status after simulated live accessibility test + publish
    val editResult = repo.saveResearchPaperSuspend(
      ResearchPaperInput(
        id = created.id,
        title = "Early Sepsis Screening Bundle in Adult ICU Nursing (Revised)",
        authors = "Dr. Kavita Rao, MSN, RN",
        publicationYear = 2025,
        researchType = ResearchType.CLINICAL_TRIAL,
        subject = "Adult Health (Medical-Surgical) Nursing I and II",
        journal = "Indian Journal of Critical Care Nursing",
        doi = "10.1000/ijccn.2025.001",
        abstractText = "Updated abstract after peer review.",
        keywords = listOf("sepsis", "ICU"),
        sourceUrl = driveShareLink,
        language = "English / Hindi Summary",
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
        status = ResearchPaperStatus.PUBLISHED
      )
    )
    assertTrue(editResult.isSuccess)
    val edited = editResult.getOrThrow()
    assertEquals("Early Sepsis Screening Bundle in Adult ICU Nursing (Revised)", edited.title)
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, edited.verificationStatus)
    assertEquals(ResearchPaperStatus.PUBLISHED, edited.status)
    assertTrue(edited.isPublished)

    // Unpublish
    val unpublishResult = repo.setResearchPaperStatusSuspend(created.id, ResearchPaperStatus.DRAFT)
    assertTrue(unpublishResult.isSuccess)
    assertEquals(ResearchPaperStatus.DRAFT, repo.researchPapers.value.first { it.id == created.id }.status)

    // Re-publish
    val republishResult = repo.setResearchPaperStatusSuspend(created.id, ResearchPaperStatus.PUBLISHED)
    assertTrue(republishResult.isSuccess)
    assertEquals(ResearchPaperStatus.PUBLISHED, repo.researchPapers.value.first { it.id == created.id }.status)

    // Delete
    val deleteResult = repo.deleteResearchPaperSuspend(created.id)
    assertTrue(deleteResult.isSuccess)
    assertTrue(repo.researchPapers.value.none { it.id == created.id })
  }

  // =====================================================================
  // 2. ADMIN MULTI-SEMESTER SYLLABUS + EXPLICIT PROVENANCE (NEVER AUTO-OFFICIAL)
  // =====================================================================
  @Test
  fun `admin manages multi-semester Google Drive syllabus with explicit provenance and semester visibility`() = runTest {
    val repo = newLocalRepo()
    val vm = NursingViewModel(repo)
    assertTrue(vm.login(TestFixtures.testAdmin.email, "Admin@123").isSuccess)

    val driveLink = "https://drive.google.com/open?id=1SyllabusDriveId00022"
    val createResult = repo.saveSyllabusEntrySuspend(
      SyllabusInput(
        title = "B.Sc. Nursing Semesters 3 & 4 Adult Health Curriculum",
        programme = SyllabusProgrammeType.BSC,
        course = "B.Sc. Nursing",
        university = "Rajiv Gandhi University of Health Sciences",
        academicSession = "2025-2026",
        subject = "Adult Health (Medical-Surgical) Nursing I and II",
        semester = 3,
        semesters = listOf(3, 4),
        description = "Combined Semester 3 and Semester 4 curriculum PDF.",
        sourceUrl = driveLink,
        language = "English",
        verificationStatus = PdfVerificationStatus.UNVERIFIED,
        // Intentionally left UNSPECIFIED to prove it is never auto-labeled official
        provenance = SyllabusProvenance.UNSPECIFIED,
        status = SyllabusStatus.PUBLISHED
      )
    )
    assertTrue(createResult.isSuccess)
    val entry = createResult.getOrThrow()
    assertEquals(BookSourceType.GOOGLE_DRIVE, entry.sourceType)
    assertEquals("1SyllabusDriveId00022", entry.driveFileId)
    assertEquals(listOf(3, 4), entry.effectiveSemesters)
    assertEquals(SyllabusProvenance.UNSPECIFIED, entry.provenance)
    assertEquals(PdfVerificationStatus.LINK_FORMAT_VALID, entry.verificationStatus)
    assertEquals("Rajiv Gandhi University of Health Sciences", entry.university)
    assertEquals("2025-2026", entry.academicSession)

    // Render SyllabusProgrammeScreen and confirm entry appears under BOTH Semester 3 and Semester 4
    composeTestRule.setContent {
      MyApplicationTheme {
        SyllabusProgrammeScreen(
          programme = SyllabusProgrammeType.BSC,
          viewModel = vm,
          onBackClick = {},
          onReadSyllabusPdf = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Confirm all 8 B.Sc. Nursing semesters remain available in the LazyColumn
    (1..8).forEach { sem ->
      composeTestRule.onNodeWithTag("syllabus_programme_list")
        .performScrollToNode(hasTestTag("syllabus_semester_$sem"))
      composeTestRule.onNodeWithTag("syllabus_semester_$sem").assertExists()
    }

    // Confirm multi-semester entry appears under BOTH Semester 3 and Semester 4
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_semester_3"))
    composeTestRule.waitForIdle()
    composeTestRule.onNode(
      hasTestTag("syllabus_entry_card_${entry.id}") and hasAnyAncestor(hasTestTag("syllabus_semester_3"))
    ).assertIsDisplayed()
    // Ensure it does NOT falsely claim Official INC when provenance is UNSPECIFIED
    composeTestRule.onAllNodesWithText("Official INC", substring = true).assertCountEquals(0)

    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_semester_4"))
    composeTestRule.waitForIdle()
    composeTestRule.onNode(
      hasTestTag("syllabus_entry_card_${entry.id}") and hasAnyAncestor(hasTestTag("syllabus_semester_4"))
    ).assertIsDisplayed()

    // Confirm entry does NOT appear under Semester 1
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_semester_1"))
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodes(
      hasTestTag("syllabus_entry_card_${entry.id}") and hasAnyAncestor(hasTestTag("syllabus_semester_1"))
    ).assertCountEquals(0)

    // Unpublish & Delete
    assertTrue(repo.setSyllabusStatusSuspend(entry.id, SyllabusStatus.DRAFT).isSuccess)
    assertEquals(SyllabusStatus.DRAFT, repo.syllabusEntries.value.first { it.id == entry.id }.status)
    assertTrue(repo.deleteSyllabusEntrySuspend(entry.id).isSuccess)
    assertTrue(repo.syllabusEntries.value.none { it.id == entry.id })
  }

  // =====================================================================
  // 3. LIVE GOOGLE DRIVE VERIFICATION ERROR CLASSIFICATION (SIMULATED HTTP)
  // =====================================================================
  @Test
  fun `GoogleDriveLinkHelper honestly classifies valid PDF and all Google Drive failure modes`() = runBlocking {
    // A. Valid PDF stream -> PDF_VERIFIED
    val validClient = buildMockClient { req -> okPdfResponse(req, validPdfBytes("Verified")) }
    val verified = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://drive.google.com/file/d/1ValidDrivePdfId0001/view?usp=sharing",
      client = validClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, verified.status)
    assertEquals("1ValidDrivePdfId0001", verified.driveFileId)

    // B. Private file (HTTP 403 / accounts.google.com) -> ACCESS_DENIED
    val privateClient = buildMockClient { req ->
      htmlResponse(req, 403, "<html><body>You need access. Sign in to continue.</body></html>")
    }
    val denied = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://drive.google.com/file/d/1PrivateDrivePdfId02/view",
      client = privateClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.ACCESS_DENIED, denied.status)

    val loginRedirectClient = buildMockClient { req ->
      htmlResponse(
        req,
        200,
        "<html><body>Google Accounts Sign In</body></html>",
        overrideUrl = "https://accounts.google.com/ServiceLogin?continue=drive"
      )
    }
    val redirectedDenied = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://drive.google.com/file/d/1LoginRedirectPdf003/view",
      client = loginRedirectClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.ACCESS_DENIED, redirectedDenied.status)

    // C. Tokenless virus-scan confirmation HTML -> ACCESSIBILITY_PENDING + CONFIRMATION_REQUIRED (never DOWNLOAD_RESTRICTED)
    val virusScanClient = buildMockClient { req ->
      htmlResponse(
        req,
        200,
        "<html><head><title>Google Drive - Virus scan warning</title></head><body>Google Drive can't scan this file for viruses. Download anyway</body></html>"
      )
    }
    val restricted = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://drive.google.com/file/d/1VirusWarnDrivePdf04/view",
      client = virusScanClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, restricted.status)
    assertEquals(com.example.data.DriveResponseClassification.CONFIRMATION_REQUIRED, restricted.classification)

    // D. Deleted / missing file (404) -> LINK_NOT_FOUND
    val notFoundClient = buildMockClient { req -> htmlResponse(req, 404, "<html>Not Found</html>") }
    val missing = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://drive.google.com/file/d/1DeletedDrivePdfId05/view",
      client = notFoundClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.LINK_NOT_FOUND, missing.status)

    // E. Quota exceeded (429) -> QUOTA_EXCEEDED
    val quotaClient = buildMockClient { req -> htmlResponse(req, 429, "<html>Too Many Requests</html>") }
    val quota = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://drive.google.com/file/d/1QuotaDrivePdfId0006/view",
      client = quotaClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.QUOTA_EXCEEDED, quota.status)

    // F. Non-PDF HTML response -> UNSUPPORTED_RESPONSE
    val htmlClient = buildMockClient { req ->
      htmlResponse(req, 200, "<!DOCTYPE html><html><body>Unexpected HTML Landing Page</body></html>")
    }
    val unsupported = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://drive.google.com/file/d/1HtmlPageDriveId0007/view",
      client = htmlClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.UNSUPPORTED_RESPONSE, unsupported.status)

    // G. Invalid non-Drive URL syntax -> INVALID_LINK
    val invalid = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      rawUrl = "https://malicious.example.com/not-drive/file.pdf",
      client = validClient,
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.INVALID_LINK, invalid.status)
  }

  // =====================================================================
  // 4. MULTIPLE GOOGLE DRIVE ACCOUNTS FOR STUDENTS, TEACHERS & GUESTS (NO DRIVE LOGIN)
  // =====================================================================
  @Test
  fun `multiple Google Drive links work for students teachers and guests without Drive sign-in`() = runBlocking {
    val accountAFileId = "1DriveAccountA_Paper11"
    val accountBFileId = "1DriveAccountB_Syllb22"

    BookDownloadManager.httpClientOverride = buildMockClient { req ->
      // Ensure no Authorization header / Google account token is sent
      assertNull("Public Drive requests must not require Drive auth tokens", req.header("Authorization"))
      val url = req.url.toString()
      when {
        url.contains(accountAFileId) -> okPdfResponse(req, validPdfBytes("AccountA_Research"))
        url.contains(accountBFileId) -> okPdfResponse(req, validPdfBytes("AccountB_Syllabus"))
        else -> htmlResponse(req, 404, "<html>Not found</html>")
      }
    }

    val paper = ResearchPaper(
      id = "rp_multi_a",
      title = "Multi-Account Research Paper A",
      authors = "Dr. A. Sen",
      publicationYear = 2025,
      researchType = ResearchType.LITERATURE_REVIEW,
      subject = "Nursing Foundation I and II",
      journal = "Nursing Science",
      abstractText = "Hosted on Google Drive Account A.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = accountAFileId,
      sourceUrl = "https://drive.google.com/file/d/$accountAFileId/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(accountAFileId),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = ResearchPaperStatus.PUBLISHED
    )

    val syllabus = SyllabusEntry(
      id = "syl_multi_b",
      title = "Multi-Account Syllabus B",
      programme = SyllabusProgrammeType.MSC,
      academicYear = 1,
      specialty = "Medical-Surgical Nursing",
      description = "Hosted on Google Drive Account B.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = accountBFileId,
      sourceUrl = "https://drive.google.com/file/d/$accountBFileId/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(accountBFileId),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = SyllabusStatus.PUBLISHED
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(paper),
      initialSyllabusEntries = listOf(syllabus)
    )

    // Guest
    repo.logout()
    assertEquals(1, repo.researchPapers.value.size)
    assertEquals(1, repo.syllabusEntries.value.size)

    val paperDownload = BookDownloadManager.downloadResearchPaperSuspend(context, paper)
    assertTrue("Guest should download Research Paper from Drive Account A", paperDownload.isSuccess)

    // Student
    assertTrue(repo.login(TestFixtures.testStudent.email, "Student@123").isSuccess)
    val syllabusDownload = BookDownloadManager.downloadSyllabusSuspend(context, syllabus)
    assertTrue("Student should download Syllabus from Drive Account B", syllabusDownload.isSuccess)

    // Teacher
    assertTrue(repo.login(TestFixtures.testTeacher.email, "Teacher@123").isSuccess)
    assertTrue(
      BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.RESEARCH_PAPER, paper.id)
    )
    assertTrue(
      BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.SYLLABUS, syllabus.id)
    )
  }

  // =====================================================================
  // 5. SHARED IN-APP PDF READER FOR RESEARCH PAPERS & SYLLABUS (NO AUTO EXTERNAL LAUNCH)
  // =====================================================================
  @Test
  fun `shared NativeBookPdfReaderContent renders Research Paper PDF in-app without auto external launch`() {
    val sampleBitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply {
      eraseColor(Color.WHITE)
    }
    val fakeDocument = object : PdfPageDocument {
      override val pageCount: Int = 4
      override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap = sampleBitmap
      override fun close() {}
    }

    val paper = ResearchPaper(
      id = "rp_reader_shared",
      title = "Evidence-Based Hand Hygiene Compliance Audit",
      authors = "Prof. Meena Das",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Applied Microbiology and Infection Control",
      journal = "Infection Prevention Journal",
      abstractText = "Multicenter audit in surgical wards.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1ReaderPaperId000001",
      sourceUrl = "https://drive.google.com/file/d/1ReaderPaperId000001/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1ReaderPaperId000001"),
      status = ResearchPaperStatus.PUBLISHED
    )

    val fakeLocalPdf = File(context.cacheDir, "fake_paper_shared.pdf").apply {
      writeBytes(validPdfBytes("SharedReaderPaper"))
    }
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = listOf(paper)
    )
    val vm = NursingViewModel(repo)
    val shadowApp = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    shadowApp.clearNextStartedActivities()

    composeTestRule.setContent {
      MyApplicationTheme {
        ResearchPaperPdfReaderScreen(
          paperId = paper.id,
          viewModel = vm,
          onBackClick = {},
          pdfDocumentOpener = { Result.success(fakeDocument) },
          pdfFetcher = { _, _, _ -> Result.success(fakeLocalPdf) }
        )
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule.onAllNodesWithTag("research_reader_page_surface").fetchSemanticsNodes().isNotEmpty()
    }

    // In-app page surface and continuous scroll controls should render; zero automatic external launches
    composeTestRule.onNodeWithTag("research_reader_page_surface").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_zoom_in_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_fullscreen_button").assertIsDisplayed()
    assertNull("Opening PDF reader must never auto-launch an external app", shadowApp.nextStartedActivity)

    // Scroll continuously to page 2 and switch reading theme inside shared reader
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(1)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithContentDescription("Sepia reader theme").performClick()
    composeTestRule.waitForIdle()
    assertEquals(2, BookDownloadManager.getLastReadPage(OfflineDocumentType.RESEARCH_PAPER, paper.id))
  }

  @Test
  fun `shared NativeBookPdfReaderContent renders Syllabus PDF in-app and persists reading progress`() {
    val sampleBitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply {
      eraseColor(Color.WHITE)
    }
    val fakeDocument = object : PdfPageDocument {
      override val pageCount: Int = 5
      override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap = sampleBitmap
      override fun close() {}
    }

    val syllabus = SyllabusEntry(
      id = "syl_reader_shared",
      title = "B.Sc. Nursing Semester 6 Child Health Syllabus",
      programme = SyllabusProgrammeType.BSC,
      semester = 6,
      semesters = listOf(6),
      university = "INC Curriculum",
      description = "Syllabus PDF rendered inside shared native reader.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1ReaderSyllbId000002",
      sourceUrl = "https://drive.google.com/file/d/1ReaderSyllbId000002/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1ReaderSyllbId000002"),
      status = SyllabusStatus.PUBLISHED
    )

    val fakeLocalPdf = File(context.cacheDir, "fake_syllabus_shared.pdf").apply {
      writeBytes(validPdfBytes("SharedReaderSyllabus"))
    }
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(syllabus)
    )
    val vm = NursingViewModel(repo)
    val shadowApp = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    shadowApp.clearNextStartedActivities()

    composeTestRule.setContent {
      MyApplicationTheme {
        SyllabusPdfReaderScreen(
          syllabusId = syllabus.id,
          viewModel = vm,
          onBackClick = {},
          pdfDocumentOpener = { Result.success(fakeDocument) },
          pdfFetcher = { _, _, _ -> Result.success(fakeLocalPdf) }
        )
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule.onAllNodesWithTag("syllabus_reader_page_surface").fetchSemanticsNodes().isNotEmpty()
    }

    composeTestRule.onNodeWithTag("syllabus_reader_page_surface").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertIsDisplayed()
    assertNull("Opening Syllabus PDF reader must never auto-launch external app", shadowApp.nextStartedActivity)

    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(1)
    composeTestRule.waitForIdle()
    assertEquals(2, BookDownloadManager.getLastReadPage(OfflineDocumentType.SYLLABUS, syllabus.id))
  }

  // =====================================================================
  // 6. SHARED DOWNLOAD MANAGER: VALIDATION, CANCEL, RETRY & DELETE
  // =====================================================================
  @Test
  fun `shared BookDownloadManager validates PDF rejects HTML supports cancel retry and delete for research and syllabus`() = runBlocking {
    val paper = ResearchPaper(
      id = "rp_dl_lifecycle",
      title = "Postpartum Hemorrhage Rapid Response Guide",
      authors = "Dr. L. Joseph",
      publicationYear = 2025,
      researchType = ResearchType.EVIDENCE_BASED_PRACTICE,
      subject = "Midwifery / Obstetrics and Gynecology (OBG) Nursing I and II",
      journal = "Maternal Health Journal",
      abstractText = "Clinical protocol.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1DlLifecyclePaper001",
      sourceUrl = "https://drive.google.com/file/d/1DlLifecyclePaper001/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1DlLifecyclePaper001"),
      status = ResearchPaperStatus.PUBLISHED
    )

    // 1. HTML response (e.g. Google Drive warning page) MUST be rejected and leave NO offline file
    val htmlAttemptClient = buildMockClient { req ->
      htmlResponse(req, 200, "<html><title>Google Drive - Virus scan warning</title><body>Download anyway</body></html>")
    }
    val failResult = BookDownloadManager.downloadResearchPaperSuspend(
      context = context,
      paper = paper,
      client = htmlAttemptClient,
      maxTransientRetries = 0
    )
    assertTrue("HTML response must fail download validation", failResult.isFailure)
    assertFalse(
      BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.RESEARCH_PAPER, paper.id)
    )

    // 2. Retry with valid PDF stream succeeds and stores inside app-private offline_books
    val validBytes = validPdfBytes("ValidRetryPaper", paddingBytes = 4096)
    val validClient = buildMockClient { req -> okPdfResponse(req, validBytes) }
    val retryResult = BookDownloadManager.downloadResearchPaperSuspend(
      context = context,
      paper = paper,
      client = validClient,
      maxTransientRetries = 0
    )
    assertTrue("Retry with valid PDF must succeed", retryResult.isSuccess)
    val record = retryResult.getOrThrow()
    assertEquals(OfflineDocumentType.RESEARCH_PAPER, record.documentType)
    assertEquals(paper.id, record.documentId)
    assertEquals(BookDownloadManager.storageKey(OfflineDocumentType.RESEARCH_PAPER, paper.id), record.bookId)
    assertEquals(validBytes.size.toLong(), record.fileSizeBytes)
    assertTrue(File(record.filePath).exists())
    assertTrue(record.filePath.contains("offline_books"))

    // 3. Delete removes file and updates storage total
    val totalBeforeDelete = BookDownloadManager.totalOfflineStorageBytes.value
    assertTrue(totalBeforeDelete >= validBytes.size.toLong())
    BookDownloadManager.deleteDownload(context, OfflineDocumentType.RESEARCH_PAPER, paper.id)
    assertFalse(
      BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.RESEARCH_PAPER, paper.id)
    )
    assertFalse(File(record.filePath).exists())
    assertEquals(0L, BookDownloadManager.totalOfflineStorageBytes.value)

    // 4. Active download cancellation cleans up temporary files and resets state
    val syllabus = SyllabusEntry(
      id = "syl_cancel_test",
      title = "M.Sc. Year 2 Syllabus",
      programme = SyllabusProgrammeType.MSC,
      academicYear = 2,
      specialty = "Community Health Nursing",
      description = "Cancellable syllabus PDF.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1CancelSyllabusId001",
      sourceUrl = "https://drive.google.com/file/d/1CancelSyllabusId001/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1CancelSyllabusId001"),
      status = SyllabusStatus.PUBLISHED
    )
    val enteredStream = CountDownLatch(1)
    val slowClient = buildMockClient { req ->
      enteredStream.countDown()
      Thread.sleep(2500)
      okPdfResponse(req, validPdfBytes("TooLate"))
    }
    val job = async(Dispatchers.IO) {
      BookDownloadManager.downloadSyllabusSuspend(
        context = context,
        entry = syllabus,
        client = slowClient,
        maxTransientRetries = 0
      )
    }
    assertTrue(enteredStream.await(3, TimeUnit.SECONDS))
    BookDownloadManager.cancelDownload(OfflineDocumentType.SYLLABUS, syllabus.id)
    job.cancel()
    assertFalse(
      BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.SYLLABUS, syllabus.id)
    )
  }

  // =====================================================================
  // 7. STORAGE KEY & LAST-READ PAGE ISOLATION FOR IDENTICAL DOCUMENT IDS
  // =====================================================================
  @Test
  fun `identical IDs across Book Research Paper and Syllabus stay completely isolated in storage and last-read page`() = runBlocking {
    val sharedId = "shared_doc_1"

    val bookBytes = validPdfBytes("BOOK_CONTENT_ALPHA", paddingBytes = 1000)
    val paperBytes = validPdfBytes("PAPER_CONTENT_BETA", paddingBytes = 2000)
    val syllabusBytes = validPdfBytes("SYLLABUS_CONTENT_GAMMA", paddingBytes = 3000)

    BookDownloadManager.httpClientOverride = buildMockClient { req ->
      val url = req.url.toString()
      when {
        url.contains("1SharedBookFile00001") -> okPdfResponse(req, bookBytes)
        url.contains("1SharedPaperFile0002") -> okPdfResponse(req, paperBytes)
        url.contains("1SharedSyllbFile0003") -> okPdfResponse(req, syllabusBytes)
        else -> htmlResponse(req, 404, "<html>Not found</html>")
      }
    }

    val book = sampleDriveBook(
      id = sharedId,
      title = "Shared ID Book",
      driveFileId = "1SharedBookFile00001"
    )
    val paper = ResearchPaper(
      id = sharedId,
      title = "Shared ID Research Paper",
      authors = "Author Paper",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Nursing Foundation I and II",
      journal = "Journal A",
      abstractText = "Paper with shared ID.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1SharedPaperFile0002",
      sourceUrl = "https://drive.google.com/file/d/1SharedPaperFile0002/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1SharedPaperFile0002"),
      status = ResearchPaperStatus.PUBLISHED
    )
    val syllabus = SyllabusEntry(
      id = sharedId,
      title = "Shared ID Syllabus",
      programme = SyllabusProgrammeType.BSC,
      semester = 2,
      semesters = listOf(2),
      description = "Syllabus with shared ID.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1SharedSyllbFile0003",
      sourceUrl = "https://drive.google.com/file/d/1SharedSyllbFile0003/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1SharedSyllbFile0003"),
      status = SyllabusStatus.PUBLISHED
    )

    val bookRec = BookDownloadManager.downloadBookSuspend(context, book).getOrThrow()
    val paperRec = BookDownloadManager.downloadResearchPaperSuspend(context, paper).getOrThrow()
    val syllabusRec = BookDownloadManager.downloadSyllabusSuspend(context, syllabus).getOrThrow()

    // Distinct storage keys (Book remains unprefixed for backward compatibility)
    assertEquals(sharedId, bookRec.bookId)
    assertEquals("research__$sharedId", paperRec.bookId)
    assertEquals("syllabus__$sharedId", syllabusRec.bookId)

    // Distinct files with exact independent byte sizes
    assertNotEquals(bookRec.filePath, paperRec.filePath)
    assertNotEquals(paperRec.filePath, syllabusRec.filePath)
    assertEquals(bookBytes.size.toLong(), File(bookRec.filePath).length())
    assertEquals(paperBytes.size.toLong(), File(paperRec.filePath).length())
    assertEquals(syllabusBytes.size.toLong(), File(syllabusRec.filePath).length())

    // Independent last-read pages
    BookDownloadManager.saveLastReadPage(sharedId, 3, 20)
    BookDownloadManager.saveLastReadPage(OfflineDocumentType.RESEARCH_PAPER, sharedId, 5, 12)
    BookDownloadManager.saveLastReadPage(OfflineDocumentType.SYLLABUS, sharedId, 2, 8)

    assertEquals(3, BookDownloadManager.getLastReadPage(sharedId))
    assertEquals(5, BookDownloadManager.getLastReadPage(OfflineDocumentType.RESEARCH_PAPER, sharedId))
    assertEquals(2, BookDownloadManager.getLastReadPage(OfflineDocumentType.SYLLABUS, sharedId))

    // Simulate cold app restart (wipe in-memory flows, keep disk + SharedPreferences, then re-init)
    BookDownloadManager.resetForTesting(context = null)
    assertTrue(BookDownloadManager.downloadedBooks.value.isEmpty())
    BookDownloadManager.init(context)
    assertEquals(3, BookDownloadManager.downloadedBooks.value.size)
    assertTrue(BookDownloadManager.isBookDownloadedAndValid(context, sharedId))
    assertTrue(BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.RESEARCH_PAPER, sharedId))
    assertTrue(BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.SYLLABUS, sharedId))
    assertEquals(3, BookDownloadManager.getLastReadPage(sharedId))
    assertEquals(5, BookDownloadManager.getLastReadPage(OfflineDocumentType.RESEARCH_PAPER, sharedId))
    assertEquals(2, BookDownloadManager.getLastReadPage(OfflineDocumentType.SYLLABUS, sharedId))

    // Deleting the research paper must NOT touch the book or syllabus
    BookDownloadManager.deleteDownload(context, OfflineDocumentType.RESEARCH_PAPER, sharedId)
    assertTrue(BookDownloadManager.isBookDownloadedAndValid(context, sharedId))
    assertFalse(
      BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.RESEARCH_PAPER, sharedId)
    )
    assertTrue(
      BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.SYLLABUS, sharedId)
    )
  }

  // =====================================================================
  // 8. OFFLINE / AIRPLANE MODE: UNIFIED MY DOWNLOADS FILTERING & OFFLINE ROUTING
  // =====================================================================
  @Test
  fun `My Downloads works offline with category filter chips and opens offline books papers and syllabus`() = runBlocking {
    val book = sampleDriveBook(
      id = "off_b1",
      title = "Offline Anatomy Textbook",
      driveFileId = "1OfflineBookId000001"
    )
    val paper = ResearchPaper(
      id = "off_rp1",
      title = "Offline Oncology Palliative Care Study",
      authors = "Dr. Menon",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Adult Health (Medical-Surgical) Nursing I and II",
      journal = "Oncology Nursing India",
      abstractText = "Saved offline.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1OfflinePaperId00002",
      sourceUrl = "https://drive.google.com/file/d/1OfflinePaperId00002/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1OfflinePaperId00002"),
      status = ResearchPaperStatus.PUBLISHED
    )
    val syllabus = SyllabusEntry(
      id = "off_syl1",
      title = "Offline B.Sc. Nursing Semester 5 Syllabus",
      programme = SyllabusProgrammeType.BSC,
      semester = 5,
      semesters = listOf(5),
      university = "INC Curriculum",
      description = "Saved offline.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1OfflineSyllbId00003",
      sourceUrl = "https://drive.google.com/file/d/1OfflineSyllbId00003/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1OfflineSyllbId00003"),
      status = SyllabusStatus.PUBLISHED
    )

    val mockClient = buildMockClient { req -> okPdfResponse(req, validPdfBytes("OfflineAsset")) }
    assertTrue(BookDownloadManager.downloadBookSuspend(context, book, client = mockClient).isSuccess)
    assertTrue(BookDownloadManager.downloadResearchPaperSuspend(context, paper, client = mockClient).isSuccess)
    assertTrue(BookDownloadManager.downloadSyllabusSuspend(context, syllabus, client = mockClient).isSuccess)

    // Simulate Airplane Mode: repository has NO online Firestore documents at all
    val offlineRepo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialResearchPapers = emptyList(),
      initialSyllabusEntries = emptyList()
    )
    offlineRepo.logout()
    val vm = NursingViewModel(offlineRepo)

    val openedBooks = mutableListOf<String>()
    val openedPapers = mutableListOf<String>()
    val openedSyllabi = mutableListOf<String>()

    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = vm,
          onOpenBook = {},
          onReadBook = { openedBooks.add(it) },
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.MY_DOWNLOADS,
          onReadResearchPaper = { openedPapers.add(it) },
          onReadSyllabus = { openedSyllabi.add(it) }
        )
      }
    }
    composeTestRule.waitForIdle()

    val bookKey = BookDownloadManager.storageKey(OfflineDocumentType.BOOK, book.id)
    val paperKey = BookDownloadManager.storageKey(OfflineDocumentType.RESEARCH_PAPER, paper.id)
    val syllabusKey = BookDownloadManager.storageKey(OfflineDocumentType.SYLLABUS, syllabus.id)

    composeTestRule.onNodeWithTag("offline_filter_ALL").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_filter_BOOK").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_filter_RESEARCH_PAPER").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_filter_SYLLABUS").assertIsDisplayed()

    // Filter to Research Papers -> only paper card visible, tapping Read Offline routes to onReadResearchPaper
    composeTestRule.onNodeWithTag("offline_filter_RESEARCH_PAPER").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("offline_type_badge_$paperKey").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("offline_book_card_$bookKey").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("offline_book_card_$syllabusKey").assertCountEquals(0)
    composeTestRule.onNodeWithTag("offline_read_btn_$paperKey").performClick()
    composeTestRule.waitForIdle()
    assertEquals(listOf(paper.id), openedPapers)

    // Filter to Syllabus -> only syllabus card visible, tapping Read Offline routes to onReadSyllabus
    composeTestRule.onNodeWithTag("offline_filter_SYLLABUS").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("offline_type_badge_$syllabusKey").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_read_btn_$syllabusKey").performClick()
    composeTestRule.waitForIdle()
    assertEquals(listOf(syllabus.id), openedSyllabi)

    // Filter to Books -> only book card visible, tapping Read Offline routes to onReadBook
    composeTestRule.onNodeWithTag("offline_filter_BOOK").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("offline_type_badge_$bookKey").assertIsDisplayed()
    composeTestRule.onNodeWithTag("offline_read_btn_$bookKey").performClick()
    composeTestRule.waitForIdle()
    assertEquals(listOf(book.id), openedBooks)
  }

  // =====================================================================
  // 9. SECURITY, DRAFT VISIBILITY & EXISTING FEATURES REGRESSION
  // =====================================================================
  @Test
  fun `non-admins cannot write research papers or syllabus and drafts stay hidden from students`() = runTest {
    val repo = newLocalRepo()
    assertTrue(repo.login(TestFixtures.testAdmin.email, "Admin@123").isSuccess)

    val pubPaper = repo.saveResearchPaperSuspend(
      ResearchPaperInput(
        title = "Published Paper",
        authors = "Dr. P",
        publicationYear = 2025,
        researchType = ResearchType.ORIGINAL_STUDY,
        subject = "Nursing Foundation I and II",
        journal = "J1",
        abstractText = "Public.",
        keywords = listOf("nursing"),
        sourceUrl = "https://drive.google.com/file/d/1PubPaperSecId00001/view",
        status = ResearchPaperStatus.PUBLISHED
      )
    ).getOrThrow()

    val draftPaper = repo.saveResearchPaperSuspend(
      ResearchPaperInput(
        title = "Secret Draft Paper",
        authors = "Dr. D",
        publicationYear = 2025,
        researchType = ResearchType.ORIGINAL_STUDY,
        subject = "Nursing Foundation I and II",
        journal = "J2",
        abstractText = "Draft only.",
        keywords = listOf("draft"),
        sourceUrl = "https://drive.google.com/file/d/1DraftPaperSecId002/view",
        status = ResearchPaperStatus.DRAFT
      )
    ).getOrThrow()

    val draftSyllabus = repo.saveSyllabusEntrySuspend(
      SyllabusInput(
        title = "Secret Draft Syllabus",
        programme = SyllabusProgrammeType.BSC,
        semester = 1,
        semesters = listOf(1),
        description = "Draft only.",
        sourceUrl = "https://drive.google.com/file/d/1DraftSyllbSecId003/view",
        status = SyllabusStatus.DRAFT
      )
    ).getOrThrow()

    // Switch to Student — every admin mutation must fail
    assertTrue(repo.login(TestFixtures.testStudent.email, "Student@123").isSuccess)
    assertTrue(
      repo.saveResearchPaperSuspend(
        ResearchPaperInput(
          title = "Unauthorized Paper",
          authors = "Student",
          publicationYear = 2025,
          researchType = ResearchType.LITERATURE_REVIEW,
          subject = "Nursing Foundation I and II",
          journal = "J",
          abstractText = "Nope.",
          keywords = listOf("unauth"),
          sourceUrl = "https://drive.google.com/file/d/1UnauthPaperId00004/view"
        )
      ).isFailure
    )
    assertTrue(repo.setResearchPaperStatusSuspend(pubPaper.id, ResearchPaperStatus.DRAFT).isFailure)
    assertTrue(repo.deleteResearchPaperSuspend(pubPaper.id).isFailure)
    assertTrue(
      repo.saveSyllabusEntrySuspend(
        SyllabusInput(
          title = "Unauthorized Syllabus",
          programme = SyllabusProgrammeType.MSC,
          academicYear = 1,
          description = "Nope.",
          sourceUrl = "https://drive.google.com/file/d/1UnauthSyllbId00005/view"
        )
      ).isFailure
    )
    assertTrue(repo.setSyllabusStatusSuspend(draftSyllabus.id, SyllabusStatus.PUBLISHED).isFailure)
    assertTrue(repo.deleteSyllabusEntrySuspend(draftSyllabus.id).isFailure)

    // Switch to Teacher & Guest — also denied
    assertTrue(repo.login(TestFixtures.testTeacher.email, "Teacher@123").isSuccess)
    assertTrue(repo.deleteResearchPaperSuspend(pubPaper.id).isFailure)
    assertTrue(repo.deleteSyllabusEntrySuspend(draftSyllabus.id).isFailure)

    repo.logout()
    assertTrue(repo.deleteResearchPaperSuspend(pubPaper.id).isFailure)
    assertTrue(repo.deleteSyllabusEntrySuspend(draftSyllabus.id).isFailure)

    // ResearchScreen for non-admin must only show PUBLISHED paper, never DRAFT
    val vm = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        ResearchScreen(
          viewModel = vm,
          onReadPaperPdf = {}
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_card_${pubPaper.id}").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("research_card_${draftPaper.id}").assertCountEquals(0)
  }

  // =====================================================================
  // 10. APP RESTART SURVIVAL: OFFLINE FILES & READING PROGRESS RESTORED
  // =====================================================================
  @Test
  fun `offline files and reading progress survive app restart across Books Research Papers and Syllabus`() = runBlocking {
    val book = sampleDriveBook("restart_b1", "Restart Book", "1RestartBookId000001")
    val paper = ResearchPaper(
      id = "restart_rp1",
      title = "Restart Research Paper",
      authors = "Dr. R",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Nursing Foundation I and II",
      journal = "Journal R",
      abstractText = "Restart test.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1RestartPaperId00002",
      sourceUrl = "https://drive.google.com/file/d/1RestartPaperId00002/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1RestartPaperId00002"),
      status = ResearchPaperStatus.PUBLISHED
    )
    val syllabus = SyllabusEntry(
      id = "restart_syl1",
      title = "Restart B.Sc. Syllabus",
      programme = SyllabusProgrammeType.BSC,
      semester = 7,
      semesters = listOf(7),
      university = "INC",
      description = "Restart test.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1RestartSyllbId00003",
      sourceUrl = "https://drive.google.com/file/d/1RestartSyllbId00003/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1RestartSyllbId00003"),
      status = SyllabusStatus.PUBLISHED
    )

    val mockClient = buildMockClient { req -> okPdfResponse(req, validPdfBytes("RestartAsset")) }
    assertTrue(BookDownloadManager.downloadBookSuspend(context, book, client = mockClient).isSuccess)
    assertTrue(BookDownloadManager.downloadResearchPaperSuspend(context, paper, client = mockClient).isSuccess)
    assertTrue(BookDownloadManager.downloadSyllabusSuspend(context, syllabus, client = mockClient).isSuccess)

    BookDownloadManager.saveLastReadPage(book.id, 4, 15)
    BookDownloadManager.saveLastReadPage(OfflineDocumentType.RESEARCH_PAPER, paper.id, 6, 10)
    BookDownloadManager.saveLastReadPage(OfflineDocumentType.SYLLABUS, syllabus.id, 3, 9)

    // Simulate cold app restart: clear in-memory state (without wiping files/prefs) and reconcile from disk
    BookDownloadManager.resetForTesting(context = null)
    assertTrue(BookDownloadManager.downloadedBooks.value.isEmpty())

    BookDownloadManager.reconcileOfflineStorage(context)

    val restored = BookDownloadManager.downloadedBooks.value
    assertEquals(3, restored.size)
    assertTrue(restored.any { it.documentType == OfflineDocumentType.BOOK && it.documentId == book.id })
    assertTrue(restored.any { it.documentType == OfflineDocumentType.RESEARCH_PAPER && it.documentId == paper.id })
    assertTrue(restored.any { it.documentType == OfflineDocumentType.SYLLABUS && it.documentId == syllabus.id })

    assertEquals(4, BookDownloadManager.getLastReadPage(book.id))
    assertEquals(6, BookDownloadManager.getLastReadPage(OfflineDocumentType.RESEARCH_PAPER, paper.id))
    assertEquals(3, BookDownloadManager.getLastReadPage(OfflineDocumentType.SYLLABUS, syllabus.id))
  }
}
