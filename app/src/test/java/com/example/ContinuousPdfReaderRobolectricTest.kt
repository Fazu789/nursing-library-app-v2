package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.BookDownloadManager
import com.example.data.BookSourceType
import com.example.data.BoundedPdfBitmapCache
import com.example.data.GoogleDriveLinkHelper
import com.example.data.NursingRepository
import com.example.data.PdfPageDocument
import com.example.data.PdfVerificationStatus
import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.PdfReaderScreen
import com.example.ui.screens.SyllabusPdfReaderScreen
import com.example.ui.theme.MyApplicationTheme
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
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
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContinuousPdfReaderRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  private class CountingPdfDocument(
    override val pageCount: Int,
    private val pageAspectRatio: Float = 0.707f
  ) : PdfPageDocument {
    val renderedPages: MutableList<Pair<Int, Float>> = Collections.synchronizedList(mutableListOf())
    @Volatile
    var closed: Boolean = false

    override fun getPageAspectRatio(pageIndex: Int): Float = pageAspectRatio

    override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap {
      renderedPages.add(pageIndex to zoomLevel)
      return Bitmap.createBitmap(120, 170, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
      }
    }

    override fun close() {
      closed = true
    }
  }

  private fun minimalValidPdfBytes(tag: String): ByteArray {
    return "%PDF-1.4\n% $tag\n1 0 obj << /Type /Catalog >> endobj\n%%EOF\n".toByteArray(Charsets.US_ASCII)
  }

  private fun mockPdfClient(payload: ByteArray = minimalValidPdfBytes("ContinuousPdf")): OkHttpClient {
    return OkHttpClient.Builder()
      .addInterceptor { chain ->
        val req: Request = chain.request()
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .addHeader("Content-Type", "application/pdf")
          .body(payload.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
      .build()
  }

  private fun sampleDriveBook(id: String = "book_continuous_1", title: String = "Medical-Surgical Nursing Vol. 1"): Book {
    val fileId = "1ContinuousPdfTest0001"
    return Book(
      id = id,
      title = title,
      author = "Brunner & Suddarth",
      edition = "15th Edition",
      categoryId = "med_surg",
      categoryName = "Adult Health (Medical-Surgical) Nursing I and II",
      publisher = "Wolters Kluwer",
      year = "2024",
      pages = 40,
      isbn = "978-0000000040",
      description = "Comprehensive clinical nursing textbook.",
      bookType = BookType.TEXTBOOK,
      origin = BookOrigin.INDIAN,
      semesters = listOf(3, 4),
      isRecommended = true,
      isPdfReady = true,
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId),
      sourceType = BookSourceType.GOOGLE_DRIVE,
      sourceUrl = "https://drive.google.com/file/d/$fileId/view?usp=sharing",
      driveFileId = fileId,
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED
    )
  }

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    BookDownloadManager.resetForTesting(context)
    BookDownloadManager.init(context)
    BookDownloadManager.httpClientOverride = mockPdfClient()
  }

  @After
  fun tearDown() {
    BookDownloadManager.httpClientOverride = null
    BookDownloadManager.resetForTesting(context)
  }

  @Test
  fun `continuous vertical scroll replaces Prev Next buttons displays floating page indicator and supports Go to Page`() {
    val book = sampleDriveBook(id = "book_continuous_40")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(book)
    )
    val viewModel = NursingViewModel(repo)
    val fakePdf = CountingPdfDocument(pageCount = 40)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        PdfReaderScreen(
          bookId = book.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfDocumentOpener = { Result.success(fakePdf) }
        )
      }
    }

    composeTestRule.waitUntil(5000) {
      composeTestRule.onAllNodesWithTag("pdf_continuous_scroll_list").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    // Old page-by-page navigation buttons must be gone; floating page indicator must show 1/40
    composeTestRule.onNodeWithTag("reader_prev_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("reader_next_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertIsDisplayed().assertTextContains("1/40")

    // Scroll continuously to page 5 (index 4) -> floating indicator updates to 5/40 and page 5 surface exists
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(4)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("5/40")
    composeTestRule.onNodeWithTag("book_pdf_page_surface_5").assertExists()

    // Tapping floating page indicator opens Go-to-Page dialog and jumps cleanly to page 22
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_go_to_page_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reader_go_to_page_input").performTextClearance()
    composeTestRule.onNodeWithTag("reader_go_to_page_input").performTextInput("22")
    composeTestRule.onNodeWithTag("reader_go_to_page_confirm_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("22/40")
    assertEquals(22, BookDownloadManager.getLastReadPage(book.id))
  }

  @Test
  fun `double tap zoom pinch to zoom zoom reset and panning work smoothly in continuous reader`() {
    val book = sampleDriveBook(id = "book_zoom_pan")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(book)
    )
    val viewModel = NursingViewModel(repo)
    val fakePdf = CountingPdfDocument(pageCount = 10)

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
      composeTestRule.onAllNodesWithTag("book_pdf_page_surface").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    val widthAt100 = composeTestRule.onNodeWithTag("book_pdf_page_surface").getUnclippedBoundsInRoot().let {
      it.right.value - it.left.value
    }
    composeTestRule.onNodeWithTag("reader_zoom_label").assertTextContains("100%")

    // Double-tap zooms in smoothly (1.0x -> 2.2x) and expands page width
    composeTestRule.onNodeWithTag("book_pdf_page_canvas").performTouchInput {
      doubleClick(center)
    }
    composeTestRule.waitForIdle()
    assertTrue("Double-tap should zoom in above 1.8x (actual=${viewModel.readerZoom.value})", viewModel.readerZoom.value >= 1.8f)

    val widthAfterDoubleTap = composeTestRule.onNodeWithTag("book_pdf_page_surface").getUnclippedBoundsInRoot().let {
      it.right.value - it.left.value
    }
    assertTrue("Zoomed page width ($widthAfterDoubleTap) must exceed 100% width ($widthAt100)", widthAfterDoubleTap > widthAt100)

    // Pan horizontally while zoomed in without crashing or breaking viewport
    composeTestRule.onNodeWithTag("book_pdf_page_canvas").performTouchInput {
      swipeLeft(startX = right - 20f, endX = left + 20f)
    }
    composeTestRule.waitForIdle()

    // Double-tap again toggles back to fit-to-width (1.0x)
    composeTestRule.onNodeWithTag("book_pdf_page_canvas").performTouchInput {
      doubleClick(center)
    }
    composeTestRule.waitForIdle()
    assertEquals(1.0f, viewModel.readerZoom.value, 0.05f)

    // Pinch-to-zoom expands scale cleanly
    composeTestRule.onNodeWithTag("book_pdf_page_canvas").performTouchInput {
      pinch(
        start0 = Offset(centerX - 40f, centerY),
        end0 = Offset(centerX - 110f, centerY),
        start1 = Offset(centerX + 40f, centerY),
        end1 = Offset(centerX + 110f, centerY)
      )
    }
    composeTestRule.waitForIdle()
    assertTrue("Pinch-out gesture should increase zoom above 1.0x (actual=${viewModel.readerZoom.value})", viewModel.readerZoom.value > 1.1f)

    // Tapping zoom % label resets cleanly to 100%
    composeTestRule.onNodeWithTag("reader_zoom_label").performClick()
    composeTestRule.waitForIdle()
    assertEquals(1.0f, viewModel.readerZoom.value, 0.01f)
  }

  @Test
  fun `last reading position page and scroll offset are saved on close and restored on reopen`() {
    val book = sampleDriveBook(id = "book_restore_pos")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(book)
    )
    val viewModel = NursingViewModel(repo)

    // Pre-save exact page 7 and 35% vertical offset within page 7
    BookDownloadManager.saveLastReadPosition(book.id, page = 7, scrollOffsetFraction = 0.35f, totalPages = 30)
    assertEquals(7, BookDownloadManager.getLastReadPage(book.id))
    assertEquals(0.35f, BookDownloadManager.getLastReadScrollFraction(book.id), 0.01f)

    viewModel.navigateTo(ScreenDestination.PdfReader(book.id))
    var showReader by mutableStateOf(true)
    val fakePdf = CountingPdfDocument(pageCount = 30)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        if (showReader) {
          PdfReaderScreen(
            bookId = book.id,
            viewModel = viewModel,
            onBackClick = { showReader = false },
            pdfDocumentOpener = { Result.success(fakePdf) }
          )
        }
      }
    }

    composeTestRule.waitUntil(5000) {
      composeTestRule.onAllNodesWithTag("reader_floating_page_indicator").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    // Restores to page 7 automatically
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("7/30")

    // Scroll to page 14 and close reader -> persists page 14
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(13)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("14/30")

    composeTestRule.runOnUiThread { showReader = false }
    composeTestRule.waitForIdle()
    assertEquals(14, BookDownloadManager.getLastReadPage(book.id))
  }

  @Test
  fun `large 120 page PDF renders pages lazily within BoundedPdfBitmapCache limits and preserves external open`() {
    val syllabus = SyllabusEntry(
      id = "syl_large_120",
      title = "INC B.Sc Nursing Master Curriculum (120 Pages)",
      programme = SyllabusProgrammeType.BSC,
      semester = 4,
      semesters = listOf(4),
      university = "Indian Nursing Council",
      description = "Large curriculum PDF for memory safety verification.",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = "1LargeSyllabus120Pages",
      sourceUrl = "https://drive.google.com/file/d/1LargeSyllabus120Pages/view",
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1LargeSyllabus120Pages"),
      status = SyllabusStatus.PUBLISHED
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(syllabus)
    )
    val viewModel = NursingViewModel(repo)
    val largePdf = CountingPdfDocument(pageCount = 120)
    val boundedCache = BoundedPdfBitmapCache(maxMemoryKb = 8192, maxEntries = 4)
    val fakeFile = File(context.cacheDir, "large_120.pdf").apply { writeBytes(minimalValidPdfBytes("Large120")) }
    val shadowApp = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    shadowApp.clearNextStartedActivities()

    var showReader by mutableStateOf(true)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        if (showReader) {
          SyllabusPdfReaderScreen(
            syllabusId = syllabus.id,
            viewModel = viewModel,
            onBackClick = { showReader = false },
            pdfDocumentOpener = { Result.success(largePdf) },
            pdfFetcher = { _, _, _ -> Result.success(fakeFile) },
            bitmapCache = boundedCache
          )
        }
      }
    }

    composeTestRule.waitUntil(5000) {
      composeTestRule.onAllNodesWithTag("pdf_continuous_scroll_list").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    // Only a tiny window of pages rendered — never all 120 pages
    assertTrue("Should render very few initial pages (rendered=${largePdf.renderedPages.size})", largePdf.renderedPages.size <= 4)
    assertTrue("Bitmap cache entries must stay within bound <= 4", boundedCache.entryCount() <= 4)

    // Scroll deep into the 120-page PDF (page 85)
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(84)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reader_floating_page_indicator").assertTextContains("85/120")
    assertTrue("Bitmap cache must remain strictly bounded <= 4 after deep scroll", boundedCache.entryCount() <= 4)

    // Explicit Open Externally continues working on Syllabus reader
    composeTestRule.onNodeWithTag("syllabus_reader_external_btn").performClick()
    composeTestRule.waitForIdle()
    assertNotNull("Explicit Open Externally must launch ACTION_VIEW Intent", shadowApp.nextStartedActivity)

    // Closing reader releases renderer and clears bitmap cache completely
    composeTestRule.runOnUiThread { showReader = false }
    composeTestRule.waitForIdle()
    assertTrue("Large PDF document must be closed on dispose", largePdf.closed)
    assertEquals("Bitmap cache must be empty after closing reader", 0, boundedCache.entryCount())
  }
}
