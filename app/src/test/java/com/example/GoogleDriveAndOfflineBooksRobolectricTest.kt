package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.*
import com.example.data.model.Book
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.BookDetailScreen
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PdfReaderScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleDriveAndOfflineBooksRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    BookDownloadManager.resetForTesting(context)
  }

  @After
  fun tearDown() {
    BookDownloadManager.resetForTesting(context)
  }

  private fun minimalValidPdfBytes(tag: String = "NursingLibrary", paddingBytes: Int = 256): ByteArray {
    val header = "%PDF-1.4\n% $tag\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n"
    val body = "2 0 obj << /Type /Pages /Kids [] /Count 0 >> endobj\n"
    val pad = "% " + "A".repeat(paddingBytes.coerceAtLeast(16)) + "\n"
    val trailer = "trailer << /Root 1 0 R >>\n%%EOF\n"
    return (header + body + pad + trailer).toByteArray(Charsets.ISO_8859_1)
  }

  private fun buildMockClient(handler: (okhttp3.Request) -> Response): OkHttpClient {
    return OkHttpClient.Builder()
      .addInterceptor(Interceptor { chain -> handler(chain.request()) })
      .build()
  }

  private fun okPdfResponse(request: okhttp3.Request, bytes: ByteArray = minimalValidPdfBytes()): Response {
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
    code: Int = 200,
    html: String
  ): Response {
    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code == 200) "OK" else "Error")
      .header("Content-Type", "text/html; charset=utf-8")
      .body(html.toResponseBody("text/html; charset=utf-8".toMediaType()))
      .build()
  }

  private class FakePdfDocument(override val pageCount: Int = 5) : PdfPageDocument {
    var closed = false
    val renderedPages = mutableListOf<Int>()

    override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap {
      renderedPages.add(pageIndex)
      return Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
      }
    }

    override fun close() {
      closed = true
    }
  }

  private fun sampleDriveBook(
    id: String = "book_drive_pharma_1",
    title: String = "Pharmacology for B.Sc. Nursing",
    author: String = "Dr. A. Sharma",
    driveFileId: String = "1AbCdEfGhIjKlMnOpQrStUvWxYz012345",
    categoryId: String = "cat_pharmacology",
    categoryName: String = "Pharmacology I & II",
    semesters: List<Int> = listOf(3, 4),
    language: String = "English"
  ): Book {
    val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId)
    val directUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
    return Book(
      id = id,
      title = title,
      author = author,
      edition = "2nd Edition",
      categoryId = categoryId,
      categoryName = categoryName,
      publisher = "INC Nursing Press",
      year = "2026",
      pages = 340,
      isbn = driveFileId.take(12),
      description = "Comprehensive B.Sc. Nursing pharmacology reference hosted on Google Drive.",
      semesters = semesters,
      isPdfReady = true,
      pdfUrl = directUrl,
      sourceType = BookSourceType.GOOGLE_DRIVE,
      sourceUrl = shareUrl,
      driveFileId = driveFileId,
      fileFormat = "PDF",
      language = language,
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      createdAtMillis = 1700000000000L,
      updatedAtMillis = 1700000000000L,
      createdBy = TestFixtures.testAdmin.id,
      isActive = true
    )
  }

  private fun createLocalRepo(initialBooks: List<Book> = emptyList()): NursingRepository {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    repo.books.value.map { it.id }.forEach { id ->
      assertTrue(repo.deleteBook(id).isSuccess)
    }
    initialBooks.forEach { book ->
      assertTrue(repo.addBook(book).isSuccess)
    }
    repo.logout()
    return repo
  }

  // -------------------------------------------------------------------------
  // 1. Google Drive Link Parsing & Honest Syntax vs Live Verification States
  // -------------------------------------------------------------------------
  @Test
  fun `parseGoogleDriveLink extracts fileId from standard formats and never claims PDF_VERIFIED from syntax alone`() {
    val expectedId = "1XyZ9876543210AbCdEfGhIjKlMnOpQrS"
    val urls = listOf(
      "https://drive.google.com/file/d/$expectedId/view?usp=sharing",
      "https://drive.google.com/file/d/$expectedId/preview",
      "https://drive.google.com/open?id=$expectedId",
      "https://drive.google.com/uc?id=$expectedId&export=download",
      "https://drive.usercontent.google.com/download?id=$expectedId&export=download"
    )

    urls.forEach { url ->
      val parsed = GoogleDriveLinkHelper.parseGoogleDriveLink(url)
      assertTrue("Expected valid format for $url", parsed.isValidFormat)
      assertEquals(expectedId, parsed.driveFileId)
      assertEquals(PdfVerificationStatus.LINK_FORMAT_VALID, parsed.status)
      assertNotEquals(
        "URL format validation MUST NEVER mark PDF_VERIFIED",
        PdfVerificationStatus.PDF_VERIFIED,
        parsed.status
      )
      assertEquals(
        "https://drive.google.com/uc?export=download&id=$expectedId",
        parsed.directDownloadUrl
      )
    }
  }

  @Test
  fun `invalid Google Drive links are rejected cleanly`() {
    val invalidUrls = listOf(
      "",
      "   ",
      "http://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQr/view", // non-HTTPS
      "https://example.com/book.pdf", // non-Drive host
      "https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQr", // folder not file
      "https://drive.google.com/file/d/short/view", // too short file ID
      "https://drive.google.com/file/d/1AbCdEfGhIj KlMnOpQr/view" // whitespace
    )

    invalidUrls.forEach { badUrl ->
      val parsed = GoogleDriveLinkHelper.parseGoogleDriveLink(badUrl)
      assertFalse("Expected invalid for '$badUrl'", parsed.isValidFormat)
      assertNull(parsed.driveFileId)
      assertEquals(PdfVerificationStatus.INVALID_LINK, parsed.status)
    }
  }

  // -------------------------------------------------------------------------
  // 2. Live HTTP Accessibility Classification (PDF / Access Denied / Restricted / HTML / Network)
  // -------------------------------------------------------------------------
  @Test
  fun `verifyGoogleDrivePdfAccessibility accurately classifies valid PDF, 403, login HTML, 429, virus scan HTML, and network failure`() = runBlocking {
    val shareUrl = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz012345/view?usp=sharing"

    // Valid %PDF-
    val pdfClient = buildMockClient { req -> okPdfResponse(req) }
    val okResult = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, pdfClient)
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, okResult.status)

    // HTTP 403 Access Denied
    val forbiddenClient = buildMockClient { req ->
      htmlResponse(req, code = 403, html = "<html><body>Forbidden</body></html>")
    }
    val denied403 = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, forbiddenClient)
    assertEquals(PdfVerificationStatus.ACCESS_DENIED, denied403.status)

    // Login redirect HTML (HTTP 200)
    val loginHtmlClient = buildMockClient { req ->
      htmlResponse(req, code = 200, html = "<!DOCTYPE html><html><title>Google Drive - Sign in to continue</title><body>You need access. Request access via accounts.google.com</body></html>")
    }
    val deniedHtml = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, loginHtmlClient)
    assertEquals(PdfVerificationStatus.ACCESS_DENIED, deniedHtml.status)

    // HTTP 429 Quota exceeded
    val quotaClient = buildMockClient { req ->
      htmlResponse(req, code = 429, html = "<html><body>Too Many Requests</body></html>")
    }
    val quotaRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      quotaClient,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.QUOTA_EXCEEDED, quotaRes.status)

    // Google Drive virus scan HTML warning page without confirmation token -> CONFIRMATION_REQUIRED (never DOWNLOAD_RESTRICTED)
    val virusClient = buildMockClient { req ->
      htmlResponse(req, code = 200, html = "<!DOCTYPE html><html><body>Google Drive can't scan this file for viruses. Download anyway? confirm=t</body></html>")
    }
    val virusRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, virusClient)
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, virusRes.status)
    assertEquals(com.example.data.DriveResponseClassification.CONFIRMATION_REQUIRED, virusRes.classification)

    // Network exception -> ACCESSIBILITY_PENDING
    val offlineClient = buildMockClient { throw IOException("No internet") }
    val pendingRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      offlineClient,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, pendingRes.status)
  }

  // -------------------------------------------------------------------------
  // 3. Admin Adds Google Drive Book via Admin Dashboard UI + Serialization Check
  // -------------------------------------------------------------------------
  @Test
  fun `admin adds Google Drive PDF book via AdminScreen Manage Books UI and stores valid metadata`() {
    val repo = createLocalRepo()
    val viewModel = NursingViewModel(repo)
    composeTestRule.waitForIdle()
    assertTrue(viewModel.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    // Verify Manage Books tab is present and tap Add Book tab
    composeTestRule.onNodeWithTag("admin_tab_catalog").assertExists()
    composeTestRule.onNodeWithTag("admin_tab_add_book").performClick()
    composeTestRule.waitForIdle()

    // Enter Title, Author, invalid link first -> Save should stay disabled
    composeTestRule.onNodeWithTag("admin_book_title_input").performTextInput("Medical Surgical Nursing Vol 1")
    composeTestRule.onNodeWithTag("admin_book_author_input").performTextInput("Dr. Meera Iyer")
    composeTestRule.onNodeWithTag("admin_add_book_form_list").performScrollToNode(hasTestTag("admin_drive_link_input"))
    composeTestRule.onNodeWithTag("admin_drive_link_input").performTextInput("https://not-google-drive.com/bad.pdf")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_drive_validation_status").assertExists()
    composeTestRule.onNodeWithTag("admin_add_book_form_list").performScrollToNode(hasTestTag("admin_save_book_button"))
    composeTestRule.onNodeWithTag("admin_save_book_button").assertIsNotEnabled()

    // Replace with valid Google Drive public share link
    val fileId = "1MedSurgNursingVol1PublicFileId99"
    val validShareLink = "https://drive.google.com/file/d/$fileId/view?usp=sharing"
    composeTestRule.onNodeWithTag("admin_add_book_form_list").performScrollToNode(hasTestTag("admin_drive_link_input"))
    composeTestRule.onNodeWithTag("admin_drive_link_input").performTextReplacement(validShareLink)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_drive_file_id_label").assertTextContains(fileId, substring = true)

    // Select Semester 3 as well
    composeTestRule.onNodeWithTag("admin_add_book_form_list").performScrollToNode(hasTestTag("admin_add_sem_chip_3"))
    composeTestRule.onNodeWithTag("admin_add_sem_chip_3").performClick()

    // Submit form
    composeTestRule.onNodeWithTag("admin_add_book_form_list").performScrollToNode(hasTestTag("admin_save_book_button"))
    composeTestRule.onNodeWithTag("admin_save_book_button").assertIsEnabled().performClick()
    composeTestRule.waitForIdle()

    val added = repo.books.value.find { it.title == "Medical Surgical Nursing Vol 1" }
    assertNotNull("Google Drive book should be published to catalog", added)
    assertEquals(BookSourceType.GOOGLE_DRIVE, added!!.sourceType)
    assertEquals(fileId, added.driveFileId)
    assertEquals("PDF", added.fileFormat)
    assertEquals(TestFixtures.testAdmin.id, added.createdBy)
    assertTrue(added.semesters.contains(3))
    assertEquals(PdfVerificationStatus.LINK_FORMAT_VALID, added.verificationStatus)

    // Confirm Firestore map serialization preserves all Google Drive fields
    val serialized = repo.buildBookMap(added)
    assertEquals("GOOGLE_DRIVE", serialized["sourceType"])
    assertEquals(fileId, serialized["driveFileId"])
    assertEquals("PDF", serialized["fileFormat"])
    assertEquals(added.categoryName, serialized["subject"])
    assertEquals(true, serialized["isActive"])
    assertEquals(PdfVerificationStatus.LINK_FORMAT_VALID.name, serialized["verificationStatus"])
    assertEquals(TestFixtures.testAdmin.id, serialized["createdBy"])
  }

  // -------------------------------------------------------------------------
  // 4. Security: Non-Admin Users (Student, Teacher, Guest) Cannot Add / Edit / Delete Books
  // -------------------------------------------------------------------------
  @Test
  fun `student teacher and guest are blocked from adding editing or deleting books`() = runBlocking {
    val existingBook = sampleDriveBook()
    val repo = createLocalRepo(listOf(existingBook))

    val unauthorizedBook = sampleDriveBook(id = "book_unauth", title = "Unauthorized Injection")

    // Guest (logged out)
    assertTrue(repo.addBook(unauthorizedBook).isFailure)
    assertTrue(repo.updateBook(existingBook.copy(title = "Hacked")).isFailure)
    assertTrue(repo.deleteBook(existingBook.id).isFailure)

    // Student
    assertTrue(repo.login("faizan@nursing.edu", "studentPass").isSuccess)
    assertTrue(repo.addBook(unauthorizedBook).isFailure)
    assertTrue(repo.updateBook(existingBook.copy(title = "Hacked")).isFailure)
    assertTrue(repo.deleteBook(existingBook.id).isFailure)
    repo.logout()

    // Teacher
    assertTrue(repo.login("rajesh.kumar@nursing.edu", "teacherPass").isSuccess)
    assertTrue(repo.addBook(unauthorizedBook).isFailure)
    assertTrue(repo.updateBook(existingBook.copy(title = "Hacked")).isFailure)
    assertTrue(repo.deleteBook(existingBook.id).isFailure)

    // Catalog must remain untouched
    assertEquals(1, repo.books.value.size)
    assertEquals(existingBook.title, repo.books.value.first().title)
  }

  // -------------------------------------------------------------------------
  // 5. Student, Teacher, and Guest Access to Public Google Drive Books
  // -------------------------------------------------------------------------
  @Test
  fun `student sees Google Drive book in LibraryScreen All Books and Semester filter`() {
    val driveBook = sampleDriveBook(semesters = listOf(5))
    val repo = createLocalRepo(listOf(driveBook))
    runBlocking { assertTrue(repo.login("faizan@nursing.edu", "studentPass").isSuccess) }
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.ALL_BOOKS
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("book_detailed_card_${driveBook.id}").assertExists()
    composeTestRule.onNodeWithTag("btn_read_book_${driveBook.id}").assertExists()
    composeTestRule.onNodeWithTag("btn_download_book_${driveBook.id}").assertExists()

    // Switch to Browse by Semester -> Semester 5
    composeTestRule.onNodeWithTag("library_mode_SEMESTERS").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("semester_chips_row").performScrollToNode(hasTestTag("sem_chip_5"))
    composeTestRule.onNodeWithTag("sem_chip_5").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("semester_books_list").performScrollToNode(hasTestTag("book_detailed_card_${driveBook.id}"))
    composeTestRule.onNodeWithTag("book_detailed_card_${driveBook.id}").assertExists()
  }

  @Test
  fun `teacher and student can open public Google Drive book in BookDetailScreen without admin access`() {
    val driveBook = sampleDriveBook()
    val repo = createLocalRepo(listOf(driveBook))
    runBlocking { assertTrue(repo.login("rajesh.kumar@nursing.edu", "teacherPass").isSuccess) }
    val viewModel = NursingViewModel(repo)

    assertFalse("Teacher must not be treated as Admin", repo.isCurrentUserActiveAdmin())

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        BookDetailScreen(
          bookId = driveBook.id,
          viewModel = viewModel,
          onBackClick = {},
          onReadBook = { _ -> }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("book_detail_read_button").assertExists()
    composeTestRule.onNodeWithTag("book_detail_download_button").assertExists()

    // Switch to Student account
    repo.logout()
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    composeTestRule.waitForIdle()
    assertEquals(UserRole.STUDENT, repo.currentUser.value?.role)
    assertFalse("Student must not be Admin", repo.isCurrentUserActiveAdmin())
    composeTestRule.onNodeWithTag("book_detail_read_button").assertExists()
    composeTestRule.onNodeWithTag("book_detail_download_button").assertExists()
  }

  // -------------------------------------------------------------------------
  // 6. In-App PDF Reader: Native Rendering, Zoom, Page Nav, Fullscreen & Online Cache Separation
  // -------------------------------------------------------------------------
  @Test
  fun `in-app PDF reader loads compatible Drive PDF into temporary cache separate from offline downloads and supports navigation zoom fullscreen`() {
    val driveBook = sampleDriveBook()
    val repo = createLocalRepo(listOf(driveBook))
    val viewModel = NursingViewModel(repo)
    val fakePdf = FakePdfDocument(pageCount = 5)
    BookDownloadManager.httpClientOverride = buildMockClient { req -> okPdfResponse(req) }

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        PdfReaderScreen(
          bookId = driveBook.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfDocumentOpener = { Result.success(fakePdf) }
        )
      }
    }

    composeTestRule.waitUntil(5000) {
      composeTestRule.onAllNodesWithTag("book_pdf_page_canvas").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    // Confirm temporary online cache was used — NOT permanent offline_books!
    val cacheDir = BookDownloadManager.getOnlineCacheDir(context)
    val offlineDir = BookDownloadManager.getOfflineBooksDir(context)
    assertTrue("Temporary online cache should contain cached PDF", cacheDir.listFiles()?.any { it.name.endsWith(".pdf") } == true)
    assertFalse("Online reading MUST NOT write to permanent offline_books", offlineDir.listFiles()?.any { it.name.endsWith(".pdf") } == true)

    // Continuous vertical scrolling, floating page indicator & local last-read persistence
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("1/5", substring = true)
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(2)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("3/5", substring = true)
    assertEquals(3, BookDownloadManager.getLastReadPage(driveBook.id))

    // Zoom control
    composeTestRule.onNodeWithTag("reader_zoom_in_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_zoom_label").assertTextContains("115%", substring = true)

    // Full-screen toggle
    composeTestRule.onNodeWithTag("reader_fullscreen_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_exit_fullscreen_button").assertExists().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_fullscreen_button").assertExists()
  }

  // -------------------------------------------------------------------------
  // 7. Download Manager Lifecycle: Success, Cancel, Failure + Retry, Concurrent Multi-Account Isolation
  // -------------------------------------------------------------------------
  @Test
  fun `downloadBookSuspend streams valid PDF to app-private offline_books and updates state`() = runBlocking {
    val book = sampleDriveBook()
    val payload = minimalValidPdfBytes("StreamedPharma", paddingBytes = 24 * 1024)
    val client = buildMockClient { req -> okPdfResponse(req, payload) }

    val res = BookDownloadManager.downloadBookSuspend(context, book, client)
    assertTrue("Download must succeed", res.isSuccess)

    val record = res.getOrThrow()
    val file = File(record.filePath)
    assertTrue("File must exist on disk", file.exists())
    assertTrue("File must reside inside app-private filesDir/offline_books", file.absolutePath.contains("offline_books"))
    assertEquals(payload.size.toLong(), file.length())
    assertTrue(GoogleDriveLinkHelper.hasValidPdfFileSignature(file))

    val state = BookDownloadManager.downloadStates.value[book.id]
    assertEquals(BookDownloadStatus.DOWNLOADED, state?.status)
    assertEquals(1f, state?.progress ?: 0f, 0.001f)
    assertEquals(1, BookDownloadManager.downloadedBooks.value.size)
  }

  @Test
  fun `cancelling an in-progress download transitions cleanly to CANCELLED and leaves no partial pdf`() = runBlocking {
    val book = sampleDriveBook(id = "book_cancel_test")
    val startedLatch = CountDownLatch(1)
    val slowBytes = minimalValidPdfBytes("SlowBook", paddingBytes = 64 * 1024)

    val slowClient = buildMockClient { req ->
      val body = object : ResponseBody() {
        override fun contentType() = "application/pdf".toMediaType()
        override fun contentLength() = slowBytes.size.toLong()
        override fun source(): BufferedSource {
          val backing = Buffer().write(slowBytes)
          return object : ForwardingSource(backing) {
            override fun read(sink: Buffer, byteCount: Long): Long {
              startedLatch.countDown()
              Thread.sleep(60)
              return super.read(sink, minOf(byteCount, 1024L))
            }
          }.buffer()
        }
      }
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body)
        .build()
    }

    val job = BookDownloadManager.startDownload(context, book, coroutineScope = this, client = slowClient)
    assertTrue("Download should begin streaming", startedLatch.await(3, TimeUnit.SECONDS))
    BookDownloadManager.cancelDownload(book.id)
    job.join()

    assertEquals(BookDownloadStatus.CANCELLED, BookDownloadManager.downloadStates.value[book.id]?.status)
    assertFalse("Cancelled download must not leave final .pdf", BookDownloadManager.getOfflinePdfFile(context, book.id).exists())
    assertTrue("Cancelled download must not appear in My Downloads", BookDownloadManager.downloadedBooks.value.none { it.bookId == book.id })
  }

  @Test
  fun `download failure marks FAILED and retry succeeds cleanly`() = runBlocking {
    val book = sampleDriveBook(id = "book_retry_test")
    val attempts = AtomicInteger(0)

    val flakyClient = buildMockClient { req ->
      if (attempts.incrementAndGet() == 1) {
        throw IOException("Simulated network drop")
      }
      okPdfResponse(req, minimalValidPdfBytes("RetrySuccess"))
    }

    val first = BookDownloadManager.downloadBookSuspend(context, book, flakyClient)
    assertTrue(first.isFailure)
    assertEquals(BookDownloadStatus.FAILED, BookDownloadManager.downloadStates.value[book.id]?.status)
    assertNotNull(BookDownloadManager.downloadStates.value[book.id]?.errorMessage)

    val retry = BookDownloadManager.downloadBookSuspend(context, book, flakyClient)
    assertTrue(retry.isSuccess)
    assertEquals(BookDownloadStatus.DOWNLOADED, BookDownloadManager.downloadStates.value[book.id]?.status)
    assertEquals(2, attempts.get())
  }

  @Test
  fun `multiple Google Drive accounts download concurrently without overwriting each other`() = runBlocking {
    val bookA = sampleDriveBook(id = "book_acct_a", title = "Anatomy Account A", driveFileId = "1AccountAFileId000000000001")
    val bookB = sampleDriveBook(id = "book_acct_b", title = "Midwifery Account B", driveFileId = "1AccountBFileId000000000002")
    val bookC = sampleDriveBook(id = "book_acct_c", title = "Pediatrics Account C", driveFileId = "1AccountCFileId000000000003")

    val bytesA = minimalValidPdfBytes("PAYLOAD_ACCOUNT_A", paddingBytes = 4096)
    val bytesB = minimalValidPdfBytes("PAYLOAD_ACCOUNT_B", paddingBytes = 6144)
    val bytesC = minimalValidPdfBytes("PAYLOAD_ACCOUNT_C", paddingBytes = 8192)

    val multiAccountClient = buildMockClient { req ->
      val url = req.url.toString()
      when {
        url.contains(bookA.driveFileId!!) -> okPdfResponse(req, bytesA)
        url.contains(bookB.driveFileId!!) -> okPdfResponse(req, bytesB)
        url.contains(bookC.driveFileId!!) -> okPdfResponse(req, bytesC)
        else -> htmlResponse(req, code = 404, html = "<html>Not Found</html>")
      }
    }

    val dA = async(Dispatchers.IO) { BookDownloadManager.downloadBookSuspend(context, bookA, multiAccountClient) }
    val dB = async(Dispatchers.IO) { BookDownloadManager.downloadBookSuspend(context, bookB, multiAccountClient) }
    val dC = async(Dispatchers.IO) { BookDownloadManager.downloadBookSuspend(context, bookC, multiAccountClient) }

    val rA = dA.await().getOrThrow()
    val rB = dB.await().getOrThrow()
    val rC = dC.await().getOrThrow()

    assertEquals(bytesA.size.toLong(), File(rA.filePath).length())
    assertEquals(bytesB.size.toLong(), File(rB.filePath).length())
    assertEquals(bytesC.size.toLong(), File(rC.filePath).length())
    assertTrue(File(rA.filePath).readText(Charsets.ISO_8859_1).contains("PAYLOAD_ACCOUNT_A"))
    assertTrue(File(rB.filePath).readText(Charsets.ISO_8859_1).contains("PAYLOAD_ACCOUNT_B"))
    assertTrue(File(rC.filePath).readText(Charsets.ISO_8859_1).contains("PAYLOAD_ACCOUNT_C"))
    assertEquals(3, BookDownloadManager.downloadedBooks.value.size)
  }

  // -------------------------------------------------------------------------
  // 8. Offline / Airplane Mode Reading, Restart Persistence & Last-Read Page Restoration
  // -------------------------------------------------------------------------
  @Test
  fun `downloaded book persists across restart and opens in Airplane Mode from My Downloads and PdfReaderScreen with saved page`() {
    val book = sampleDriveBook(id = "book_airplane_offline", title = "Community Health Nursing Offline", semesters = listOf(6))
    val payload = minimalValidPdfBytes("OfflineAirMode", paddingBytes = 4096)

    // 1. Download while online & save last-read page 4
    runBlocking {
      val client = buildMockClient { req -> okPdfResponse(req, payload) }
      assertTrue(BookDownloadManager.downloadBookSuspend(context, book, client).isSuccess)
      BookDownloadManager.saveLastReadPage(book.id, page = 4, totalPages = 5)
    }

    // 2. Simulate full app restart + Airplane Mode (empty Firestore catalog + network throws IOException)
    BookDownloadManager.reloadPersistedDownloads(context)
    val networkCallCount = AtomicInteger(0)
    BookDownloadManager.httpClientOverride = buildMockClient {
      networkCallCount.incrementAndGet()
      throw IOException("Airplane Mode: Network Disabled")
    }

    val offlineRepo = createLocalRepo(initialBooks = emptyList())
    val viewModel = NursingViewModel(offlineRepo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    assertTrue("Simulating offline startup with empty Firestore catalog", viewModel.books.value.isEmpty())

    // 3. Verify My Downloads shows the offline book with metadata and Continue Offline button
    var clickedOfflineBookId: String? = null
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = { clickedOfflineBookId = it },
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.MY_DOWNLOADS
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("my_downloads_container").assertExists()
    composeTestRule.onNodeWithTag("offline_book_card_${book.id}").assertExists()
    composeTestRule.onNodeWithTag("offline_read_btn_${book.id}").assertExists().performClick()
    assertEquals(book.id, clickedOfflineBookId)

    // 4. Verify navigation restores saved local page 4 and PdfReaderScreen opens offline with ZERO network calls
    viewModel.navigateTo(ScreenDestination.PdfReader(book.id))
    assertEquals(4, viewModel.readerPage.value)

    val loadResult = runBlocking { BookDownloadManager.fetchBookPdfForReading(context, book) }
    assertTrue("Offline PDF must load cleanly without network", loadResult is BookPdfLoadResult.Ready)
    assertTrue((loadResult as BookPdfLoadResult.Ready).isOfflineCopy)
    assertEquals("Zero network calls allowed when opening offline copy", 0, networkCallCount.get())
  }

  @Test
  fun `PdfReaderScreen opens offline downloaded book in Dark Mode when Firestore catalog is empty`() {
    val book = sampleDriveBook(id = "book_offline_dark_reader")
    runBlocking {
      val client = buildMockClient { req -> okPdfResponse(req) }
      assertTrue(BookDownloadManager.downloadBookSuspend(context, book, client).isSuccess)
      BookDownloadManager.saveLastReadPage(book.id, page = 3, totalPages = 5)
    }

    BookDownloadManager.reloadPersistedDownloads(context)
    BookDownloadManager.httpClientOverride = buildMockClient { throw IOException("Offline") }

    val offlineRepo = createLocalRepo(initialBooks = emptyList())
    val viewModel = NursingViewModel(offlineRepo)
    viewModel.navigateTo(ScreenDestination.PdfReader(book.id))

    val fakePdf = FakePdfDocument(pageCount = 5)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        PdfReaderScreen(
          bookId = book.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfDocumentOpener = { Result.success(fakePdf) }
        )
      }
    }

    composeTestRule.waitUntil(5000) {
      composeTestRule.onAllNodesWithTag("book_pdf_page_canvas").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("3/5", substring = true)
  }

  // -------------------------------------------------------------------------
  // 9. Delete Offline Download & Corrupted / Missing File Detection
  // -------------------------------------------------------------------------
  @Test
  fun `deleteBookDownload removes file from disk and removes entry from My Downloads`() = runBlocking {
    val book = sampleDriveBook(id = "book_delete_offline")
    val client = buildMockClient { req -> okPdfResponse(req) }
    val rec = BookDownloadManager.downloadBookSuspend(context, book, client).getOrThrow()
    val file = File(rec.filePath)
    assertTrue(file.exists())

    BookDownloadManager.deleteDownload(context, book.id)
    assertFalse("PDF file must be deleted from disk", file.exists())
    assertTrue("Book must be removed from My Downloads list", BookDownloadManager.downloadedBooks.value.none { it.bookId == book.id })
    assertEquals(BookDownloadStatus.NOT_DOWNLOADED, BookDownloadManager.downloadStates.value[book.id]?.status)
  }

  @Test
  fun `corrupted or missing offline PDF is detected and shows Re-download recovery in My Downloads`() {
    val book = sampleDriveBook(id = "book_corrupt_offline", title = "Obstetric Nursing")
    runBlocking {
      val client = buildMockClient { req -> okPdfResponse(req) }
      val rec = BookDownloadManager.downloadBookSuspend(context, book, client).getOrThrow()
      // Corrupt the local PDF file with HTML/garbage bytes
      File(rec.filePath).writeText("<html>Corrupted bytes</html>")
    }

    val check = BookDownloadManager.checkOfflineFile(context, book.id)
    assertTrue("Corrupted file must be flagged as Corrupted", check is OfflineFileCheck.Corrupted)

    val repo = createLocalRepo(listOf(book))
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.MY_DOWNLOADS
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("offline_error_banner_${book.id}").assertExists()
    composeTestRule.onNodeWithTag("offline_redownload_btn_${book.id}").assertExists()
  }

  // -------------------------------------------------------------------------
  // 10. Restricted Google Drive Files & HTML Rejection (Never Save HTML as .pdf)
  // -------------------------------------------------------------------------
  @Test
  fun `restricted Google Drive HTML response is never saved as pdf and shows exact unavailable message with Retry in PdfReaderScreen`() {
    val book = sampleDriveBook(id = "book_drive_restricted")
    val htmlLogin = "<!DOCTYPE html><html><title>Google Drive</title><body>Sign in to continue to Google Drive</body></html>"
    BookDownloadManager.httpClientOverride = buildMockClient { req ->
      htmlResponse(req, code = 200, html = htmlLogin)
    }

    // Attempt download -> must fail and leave ZERO .pdf files in offline_books
    val dlRes = runBlocking { BookDownloadManager.downloadBookSuspend(context, book) }
    assertTrue("HTML response must fail download", dlRes.isFailure)
    assertFalse(
      "HTML MUST NEVER be saved with .pdf extension in offline_books",
      BookDownloadManager.getOfflineBooksDir(context).listFiles()?.any { it.name.endsWith(".pdf") } == true
    )

    // Attempt online open in PdfReaderScreen -> must never call PdfRenderer and show exact message + Retry
    val repo = createLocalRepo(listOf(book))
    val viewModel = NursingViewModel(repo)
    val rendererInvocations = AtomicInteger(0)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        PdfReaderScreen(
          bookId = book.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfDocumentOpener = {
            rendererInvocations.incrementAndGet()
            Result.success(FakePdfDocument())
          }
        )
      }
    }

    composeTestRule.waitUntil(5000) {
      composeTestRule.onAllNodesWithTag("book_pdf_reader_error_card").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    assertEquals("PdfRenderer MUST NEVER be invoked on HTML response", 0, rendererInvocations.get())
    assertFalse(
      "HTML MUST NEVER be saved with .pdf extension in online cache",
      BookDownloadManager.getOnlineCacheDir(context).listFiles()?.any { it.name.endsWith(".pdf") } == true
    )
    composeTestRule.onNodeWithText(GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE).assertExists()
    composeTestRule.onNodeWithTag("book_pdf_reader_retry_btn").assertExists()
  }

  // -------------------------------------------------------------------------
  // 11. Backward Compatibility: Existing Catalog Books Remain Protected & Unmodified
  // -------------------------------------------------------------------------
  @Test
  fun `adding Google Drive books preserves existing catalog books and never overwrites them`() = runBlocking {
    val existingBook = Book(
      id = "book_catalog_9001",
      title = "Pediatric Nursing Reference",
      author = "Faculty Editorial Board",
      edition = "PDF",
      categoryId = "inc_child",
      categoryName = "Child Health Nursing I and II (Paediatrics)",
      publisher = "Nursing Library Editions",
      year = "2026",
      pages = 0,
      isbn = "CAT-9001",
      description = "Existing catalog book without direct PDF",
      semesters = listOf(5),
      isPdfReady = false,
      pdfUrl = null,
      sourceLabel = "Catalog Record",
      sourceType = BookSourceType.CATALOG
    )
    val repo = createLocalRepo(listOf(existingBook))
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    // Attempt to add a Google Drive book with the same ID as existing book must preserve the existing record intact (assigns a new distinct ID)
    val conflictingDriveBook = sampleDriveBook(id = "book_catalog_9001", title = "Non-Overwriting Drive Book")
    val addedConflictResult = repo.addBook(conflictingDriveBook)
    assertTrue(addedConflictResult.isSuccess)
    assertNotEquals(
      "Must assign a separate ID and never overwrite existing book ID",
      "book_catalog_9001",
      addedConflictResult.getOrThrow().id
    )

    // Adding a normal Google Drive book coexists peacefully
    val driveBook = sampleDriveBook(id = "book_drive_coexist")
    assertTrue(repo.addBook(driveBook).isSuccess)

    val existingAfter = repo.books.value.find { it.id == "book_catalog_9001" }
    assertNotNull(existingAfter)
    assertEquals("Pediatric Nursing Reference", existingAfter!!.title)
    assertFalse(existingAfter.supportsInAppPdfDownload)

    val driveAfter = repo.books.value.find { it.id == "book_drive_coexist" }
    assertNotNull(driveAfter)
    assertTrue(driveAfter!!.isGoogleDriveBook)
    assertTrue(driveAfter.supportsInAppPdfDownload)
  }
}
