package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.*
import com.example.data.model.Book
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.BookDetailScreen
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PdfReaderScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONObject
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
class Phase3StabilitySecurityPerformanceRobolectricTest {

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

  private fun validPdfBytes(tag: String = "Phase3Pdf", paddingBytes: Int = 2048): ByteArray {
    val header = "%PDF-1.4\n% $tag\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n"
    val body = "2 0 obj << /Type /Pages /Kids [] /Count 0 >> endobj\n"
    val pad = "% " + "P".repeat(paddingBytes.coerceAtLeast(32)) + "\n"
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
    bytes: ByteArray = validPdfBytes(),
    includeContentLength: Boolean = true
  ): Response {
    val body = if (includeContentLength) {
      bytes.toResponseBody("application/pdf".toMediaType())
    } else {
      object : ResponseBody() {
        override fun contentType() = "application/pdf".toMediaType()
        override fun contentLength() = -1L
        override fun source(): BufferedSource = Buffer().write(bytes)
      }
    }
    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(200)
      .message("OK")
      .header("Content-Type", "application/pdf")
      .apply {
        if (includeContentLength) header("Content-Length", bytes.size.toString())
      }
      .body(body)
      .build()
  }

  private fun syntheticStreamedPdfResponse(
    request: okhttp3.Request,
    totalBytes: Long,
    declareContentLength: Boolean
  ): Response {
    val header = "%PDF-1.5\n% LargeStreamedPDF\n".toByteArray(Charsets.ISO_8859_1)
    val footer = "\ntrailer << /Root 1 0 R >>\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
    val bodySize = (totalBytes - header.size - footer.size).coerceAtLeast(64L)
    val effectiveTotal = header.size + bodySize + footer.size
    val fillerChunk = ByteArray(64 * 1024) { 'A'.code.toByte() }

    val responseBody = object : ResponseBody() {
      override fun contentType() = "application/pdf".toMediaType()
      override fun contentLength() = if (declareContentLength) effectiveTotal else -1L
      override fun source(): BufferedSource {
        var offset = 0L
        return object : Source {
          override fun read(sink: Buffer, byteCount: Long): Long {
            if (offset >= effectiveTotal) return -1L
            val toWrite = minOf(byteCount, effectiveTotal - offset, 64L * 1024L).toInt()
            var written = 0
            while (written < toWrite) {
              val pos = offset + written
              when {
                pos < header.size -> {
                  val avail = minOf(toWrite - written, header.size - pos.toInt())
                  sink.write(header, pos.toInt(), avail)
                  written += avail
                }
                pos < header.size + bodySize -> {
                  val avail = minOf(
                    toWrite - written,
                    (header.size + bodySize - pos).toInt().coerceAtMost(fillerChunk.size)
                  )
                  sink.write(fillerChunk, 0, avail)
                  written += avail
                }
                else -> {
                  val fPos = (pos - header.size - bodySize).toInt()
                  val avail = minOf(toWrite - written, footer.size - fPos)
                  sink.write(footer, fPos, avail)
                  written += avail
                }
              }
            }
            offset += written
            return written.toLong()
          }

          override fun timeout(): Timeout = Timeout.NONE
          override fun close() = Unit
        }.buffer()
      }
    }

    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(200)
      .message("OK")
      .header("Content-Type", "application/pdf")
      .apply {
        if (declareContentLength) header("Content-Length", effectiveTotal.toString())
      }
      .body(responseBody)
      .build()
  }

  private fun errorResponse(
    request: okhttp3.Request,
    code: Int,
    contentType: String = "text/html; charset=utf-8",
    bodyText: String = "",
    retryAfter: String? = null
  ): Response {
    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message("HTTP $code")
      .header("Content-Type", contentType)
      .apply { if (retryAfter != null) header("Retry-After", retryAfter) }
      .body(bodyText.toResponseBody(contentType.toMediaType()))
      .build()
  }

  private fun sampleDriveBook(
    id: String = "book_phase3_1",
    title: String = "Medical-Surgical Nursing Compendium",
    driveFileId: String = "1Phase3CompendiumFileId0000001234",
    semesters: List<Int> = listOf(3, 4)
  ): Book {
    return Book(
      id = id,
      title = title,
      author = "Dr. A. Sharma",
      edition = "3rd Edition",
      categoryId = "cat_medsurg",
      categoryName = "Adult Health (Medical-Surgical) Nursing I and II",
      publisher = "INC Nursing Press",
      year = "2026",
      pages = 512,
      isbn = driveFileId.take(12),
      description = "Large clinical textbook hosted on Google Drive.",
      semesters = semesters,
      isPdfReady = true,
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
      sourceType = BookSourceType.GOOGLE_DRIVE,
      sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId),
      driveFileId = driveFileId,
      fileFormat = "PDF",
      language = "English",
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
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
    repo.books.value.map { it.id }.forEach { assertTrue(repo.deleteBook(it).isSuccess) }
    initialBooks.forEach { assertTrue(repo.addBook(it).isSuccess) }
    repo.logout()
    return repo
  }

  private class TrackingFakePdfDocument(override val pageCount: Int = 6) : PdfPageDocument {
    var closed = false
    val renderCalls = mutableListOf<Pair<Int, Float>>()

    override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap {
      renderCalls.add(pageIndex to zoomLevel)
      return Bitmap.createBitmap(160, 220, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
      }
    }

    override fun close() {
      closed = true
    }
  }

  // -------------------------------------------------------------------------
  // 1. Large PDF Streaming: Known Content-Length (%) vs Unknown Size (Bytes)
  // -------------------------------------------------------------------------
  @Test
  fun `streaming download emits percentage when total size is known and bytes downloaded when total size is unknown`() = runBlocking {
    val knownBook = sampleDriveBook(id = "book_stream_known")
    val unknownBook = sampleDriveBook(id = "book_stream_unknown", driveFileId = "1Phase3UnknownSizeFileId0000005678")
    val targetBytes = 4L * 1024L * 1024L // 4 MB streamed in 64 KB bounded chunks

    val knownPercentages = mutableListOf<Int>()
    val unknownBytesSeen = mutableListOf<Long>()

    val collectorKnown = launch(Dispatchers.Default) {
      BookDownloadManager.downloadStates.collect { map ->
        val st = map[knownBook.id]
        if (st?.status == BookDownloadStatus.DOWNLOADING && st.progressPercent != null) {
          knownPercentages.add(st.progressPercent!!)
        }
      }
    }
    val collectorUnknown = launch(Dispatchers.Default) {
      BookDownloadManager.downloadStates.collect { map ->
        val st = map[unknownBook.id]
        if (st?.status == BookDownloadStatus.DOWNLOADING) {
          assertNull("Unknown Content-Length must not fabricate percentage", st.progressPercent)
          if (st.downloadedBytes > 0L) unknownBytesSeen.add(st.downloadedBytes)
        }
      }
    }

    val knownClient = buildMockClient { req ->
      syntheticStreamedPdfResponse(req, totalBytes = targetBytes, declareContentLength = true)
    }
    val unknownClient = buildMockClient { req ->
      syntheticStreamedPdfResponse(req, totalBytes = targetBytes, declareContentLength = false)
    }

    val knownRes = BookDownloadManager.downloadBookSuspend(context, knownBook, knownClient).getOrThrow()
    val unknownRes = BookDownloadManager.downloadBookSuspend(context, unknownBook, unknownClient).getOrThrow()
    collectorKnown.cancel()
    collectorUnknown.cancel()

    assertTrue(File(knownRes.filePath).exists())
    assertEquals(targetBytes, knownRes.fileSizeBytes)
    assertEquals(100, BookDownloadManager.downloadStates.value[knownBook.id]?.progressPercent)
    assertTrue("Known-length download must validate %PDF- and %%EOF", GoogleDriveLinkHelper.hasCompleteValidPdfFile(File(knownRes.filePath)))

    assertTrue(File(unknownRes.filePath).exists())
    assertEquals(targetBytes, unknownRes.fileSizeBytes)
    assertEquals(100, BookDownloadManager.downloadStates.value[unknownBook.id]?.progressPercent)
    assertEquals(targetBytes * 2L, BookDownloadManager.totalOfflineStorageBytes.value)
  }

  // -------------------------------------------------------------------------
  // 2. Prevent Simultaneous Duplicate Downloads of the Same Book
  // -------------------------------------------------------------------------
  @Test
  fun `simultaneous downloads of the same book are prevented cleanly`() = runBlocking {
    val book = sampleDriveBook(id = "book_duplicate_guard")
    val startedLatch = CountDownLatch(1)
    val releaseLatch = CountDownLatch(1)
    val networkCalls = AtomicInteger(0)
    val payload = validPdfBytes("SingleStreamOnly", paddingBytes = 16 * 1024)

    val blockingClient = buildMockClient { req ->
      networkCalls.incrementAndGet()
      val body = object : ResponseBody() {
        override fun contentType() = "application/pdf".toMediaType()
        override fun contentLength() = payload.size.toLong()
        override fun source(): BufferedSource {
          val backing = Buffer().write(payload)
          return object : ForwardingSource(backing) {
            override fun read(sink: Buffer, byteCount: Long): Long {
              startedLatch.countDown()
              releaseLatch.await(3, TimeUnit.SECONDS)
              return super.read(sink, byteCount)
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

    val job1 = BookDownloadManager.startDownload(context, book, coroutineScope = this, client = blockingClient)
    assertTrue("First download must start", startedLatch.await(3, TimeUnit.SECONDS))
    assertTrue(BookDownloadManager.isDownloadInProgress(book.id))

    // Second startDownload for same book returns same active job without spawning a duplicate network request
    val job2 = BookDownloadManager.startDownload(context, book, coroutineScope = this, client = blockingClient)
    assertSame("Duplicate startDownload must return active Job", job1, job2)

    // Direct concurrent downloadBookSuspend must also reject duplicate cleanly
    val directDup = BookDownloadManager.downloadBookSuspend(context, book, blockingClient)
    assertTrue("Direct concurrent duplicate download must be rejected", directDup.isFailure)

    releaseLatch.countDown()
    job1.join()

    assertEquals("Exactly one network request should have executed", 1, networkCalls.get())
    assertEquals(BookDownloadStatus.DOWNLOADED, BookDownloadManager.downloadStates.value[book.id]?.status)
    assertFalse(BookDownloadManager.isDownloadInProgress(book.id))
  }

  // -------------------------------------------------------------------------
  // 3. Low Storage Handling (Pre-flight, Content-Length, and Mid-Stream ENOSPC)
  // -------------------------------------------------------------------------
  @Test
  fun `low storage fails cleanly before and during download without leaving temp files`() = runBlocking {
    val book = sampleDriveBook(id = "book_low_storage")
    val payload = validPdfBytes("LargeBook", paddingBytes = 64 * 1024)
    val client = buildMockClient { req -> okPdfResponse(req, payload) }

    // Case A: Pre-flight free space below headroom
    BookDownloadManager.minStorageHeadroomBytes = 5L * 1024L * 1024L
    BookDownloadManager.availableSpaceProvider = { 512L * 1024L } // only 512 KB free
    val preFlightRes = BookDownloadManager.downloadBookSuspend(context, book, client)
    assertTrue(preFlightRes.isFailure)
    assertTrue(
      BookDownloadManager.downloadStates.value[book.id]?.errorMessage.orEmpty().contains("storage", ignoreCase = true)
    )

    // Case B: Pre-flight passes, but Content-Length exceeds available space
    BookDownloadManager.minStorageHeadroomBytes = 1024L
    BookDownloadManager.availableSpaceProvider = { 10_000L } // enough for pre-flight, too small for 64 KB PDF
    val contentLenRes = BookDownloadManager.downloadBookSuspend(context, book, client)
    assertTrue(contentLenRes.isFailure)
    assertTrue(
      BookDownloadManager.downloadStates.value[book.id]?.errorMessage.orEmpty().contains("Not enough free storage", ignoreCase = true)
    )

    // Case C: Mid-stream ENOSPC IOException
    BookDownloadManager.availableSpaceProvider = { 500L * 1024L * 1024L }
    val enospcClient = buildMockClient { req ->
      val body = object : ResponseBody() {
        override fun contentType() = "application/pdf".toMediaType()
        override fun contentLength() = -1L
        override fun source(): BufferedSource {
          val prefix = "%PDF-1.4\n% partial content\n".toByteArray(Charsets.ISO_8859_1)
          var sentPrefix = false
          return object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
              if (!sentPrefix) {
                sentPrefix = true
                sink.write(prefix)
                return prefix.size.toLong()
              }
              throw IOException("write failed: ENOSPC (No space left on device)")
            }
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
          }.buffer()
        }
      }
      Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
    }
    val enospcRes = BookDownloadManager.downloadBookSuspend(context, book, enospcClient)
    assertTrue(enospcRes.isFailure)
    assertTrue(
      BookDownloadManager.downloadStates.value[book.id]?.errorMessage.orEmpty().contains("storage", ignoreCase = true)
    )

    // Verify ZERO leftover .tmp or .pdf files
    val files = BookDownloadManager.getOfflineBooksDir(context).listFiles().orEmpty()
    assertTrue("No .tmp files should remain", files.none { it.name.endsWith(".tmp") })
    assertTrue("No .pdf files should remain", files.none { it.name.endsWith(".pdf") })
  }

  // -------------------------------------------------------------------------
  // 4. Incomplete / Truncated PDF Rejection (Content-Length mismatch & missing %%EOF)
  // -------------------------------------------------------------------------
  @Test
  fun `incomplete responses with mismatched Content-Length or missing EOF marker are deleted and never published`() = runBlocking {
    val bookTruncated = sampleDriveBook(id = "book_truncated_len")
    val bookMissingEof = sampleDriveBook(id = "book_missing_eof", driveFileId = "1Phase3MissingEofFileId0000001234")

    // Case A: Claims Content-Length 50000, but stream ends after 200 bytes
    val partialBytes = validPdfBytes("Truncated", paddingBytes = 64)
    val truncatedClient = buildMockClient { req ->
      val body = object : ResponseBody() {
        override fun contentType() = "application/pdf".toMediaType()
        override fun contentLength() = 50_000L
        override fun source(): BufferedSource = Buffer().write(partialBytes)
      }
      Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
    }
    val truncRes = BookDownloadManager.downloadBookSuspend(context, bookTruncated, truncatedClient)
    assertTrue("Truncated Content-Length must fail", truncRes.isFailure)
    assertEquals(BookDownloadStatus.FAILED, BookDownloadManager.downloadStates.value[bookTruncated.id]?.status)

    // Case B: Starts with %PDF-1.4 but has no %%EOF trailer (cut off mid-download with unknown length)
    val noEofBytes = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n% truncated without trailer".toByteArray(Charsets.ISO_8859_1)
    val noEofClient = buildMockClient { req -> okPdfResponse(req, noEofBytes, includeContentLength = false) }
    val noEofRes = BookDownloadManager.downloadBookSuspend(context, bookMissingEof, noEofClient)
    assertTrue("PDF missing %%EOF must fail validation", noEofRes.isFailure)
    assertEquals(BookDownloadStatus.FAILED, BookDownloadManager.downloadStates.value[bookMissingEof.id]?.status)

    assertTrue("Offline index must remain empty", BookDownloadManager.downloadedBooks.value.isEmpty())
    val diskFiles = BookDownloadManager.getOfflineBooksDir(context).listFiles().orEmpty()
    assertTrue("All incomplete .tmp files must be removed", diskFiles.none { it.name.endsWith(".tmp") || it.name.endsWith(".pdf") })
  }

  // -------------------------------------------------------------------------
  // 5. Preserve Existing Usable Offline Copy When Replacement Attempt Fails
  // -------------------------------------------------------------------------
  @Test
  fun `existing usable offline copy is preserved on disk and readable in UI if replacement download fails`() {
    val book = sampleDriveBook(id = "book_preserve_existing")
    val originalBytes = validPdfBytes("ORIGINAL_GOOD_COPY", paddingBytes = 4096)

    // Step 1: Succeed initial download
    runBlocking {
      val goodClient = buildMockClient { req -> okPdfResponse(req, originalBytes) }
      assertTrue(BookDownloadManager.downloadBookSuspend(context, book, goodClient).isSuccess)
    }
    val offlineFile = BookDownloadManager.getOfflinePdfFile(context, book.id)
    assertTrue(offlineFile.exists())
    assertEquals(originalBytes.size.toLong(), offlineFile.length())

    // Step 2: Attempt replacement download that fails mid-stream
    runBlocking {
      val failingClient = buildMockClient { throw IOException("Connection reset by peer") }
      val replaceRes = BookDownloadManager.downloadBookSuspend(context, book, failingClient)
      assertTrue("Replacement attempt should fail", replaceRes.isFailure)
    }

    // Step 3: Verify original file and offline index entry are 100% preserved
    assertTrue("Original offline file must still exist", offlineFile.exists())
    assertEquals(originalBytes.size.toLong(), offlineFile.length())
    assertTrue(offlineFile.readText(Charsets.ISO_8859_1).contains("ORIGINAL_GOOD_COPY"))
    assertEquals(1, BookDownloadManager.downloadedBooks.value.size)

    val dlState = BookDownloadManager.downloadStates.value[book.id]
    assertEquals(BookDownloadStatus.FAILED, dlState?.status)
    assertTrue("State must flag preserved offline copy", dlState?.hasExistingOfflineCopy == true)
    assertTrue(dlState?.errorMessage.orEmpty().contains("preserved", ignoreCase = true))

    // Step 4: Verify BookDetailScreen still offers Read Offline + Retry Download
    val repo = createLocalRepo(listOf(book))
    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        BookDetailScreen(bookId = book.id, viewModel = viewModel, onBackClick = {}, onReadBook = {})
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("book_detail_read_button").assertTextContains("Read Offline", substring = true)
    composeTestRule.onNodeWithTag("book_detail_download_button").assertTextContains("Retry", substring = true)
  }

  // -------------------------------------------------------------------------
  // 6. Crash / Interruption Recovery Between Saving File & Updating Index
  // -------------------------------------------------------------------------
  @Test
  fun `reconcileOfflineStorage recovers interrupted journaled commit cleans stale temps and syncs storage total`() {
    val book = sampleDriveBook(id = "book_journal_recover", title = "Crash-Recovered OBG Textbook")
    val pdfBytes = validPdfBytes("JOURNAL_RECOVERED", paddingBytes = 8192)
    val offlineDir = BookDownloadManager.getOfflineBooksDir(context)
    offlineDir.mkdirs()

    // Simulate interruption right after target PDF was committed and pending journal written, BEFORE downloads_index.json updated
    val targetFile = File(offlineDir, "${book.id}.pdf")
    targetFile.writeBytes(pdfBytes)

    val journalFile = File(offlineDir, "${book.id}.pending.json")
    val journalJson = JSONObject().apply {
      put("bookId", book.id)
      put("title", book.title)
      put("author", book.author)
      put("categoryId", book.categoryId)
      put("categoryName", book.categoryName)
      put("semesters", org.json.JSONArray(book.semesters))
      put("filePath", targetFile.absolutePath)
      put("fileSizeBytes", pdfBytes.size.toLong())
      put("downloadedAtMillis", 1700000000000L)
      put("sourceUrl", book.sourceUrl)
      put("driveFileId", book.driveFileId)
      put("language", book.language)
    }
    journalFile.writeText(journalJson.toString())

    // Also plant an orphan .tmp file from an interrupted attempt
    val orphanTemp = File(offlineDir, "orphan_12345.tmp")
    orphanTemp.writeText("partial garbage")
    assertTrue(orphanTemp.exists())

    // Run startup reconciliation
    BookDownloadManager.reconcileOfflineStorage(context)

    assertFalse("Stale .tmp file must be cleaned up", orphanTemp.exists())
    assertFalse("Committed journal must be cleaned up after recovery", journalFile.exists())
    assertEquals(1, BookDownloadManager.downloadedBooks.value.size)
    assertEquals(book.id, BookDownloadManager.downloadedBooks.value.first().bookId)
    assertEquals(pdfBytes.size.toLong(), BookDownloadManager.totalOfflineStorageBytes.value)
    assertEquals(BookDownloadStatus.DOWNLOADED, BookDownloadManager.downloadStates.value[book.id]?.status)

    // Verify persistence across clean reload
    BookDownloadManager.reloadPersistedDownloads(context)
    assertEquals(1, BookDownloadManager.downloadedBooks.value.size)
    assertEquals(pdfBytes.size.toLong(), BookDownloadManager.totalOfflineStorageBytes.value)
  }

  // -------------------------------------------------------------------------
  // 7. Offline Storage Management UI: Per-Book Size, Total Storage, Delete Keeps Catalog & Last-Read Page
  // -------------------------------------------------------------------------
  @Test
  fun `My Downloads displays per-book sizes and total storage used and deleting updates total while keeping online catalog and last-read page`() {
    val book1 = sampleDriveBook(id = "book_storage_1", title = "Anatomy Atlas", driveFileId = "1StorageBookOneId00000000001")
    val book2 = sampleDriveBook(id = "book_storage_2", title = "Physiology Notes", driveFileId = "1StorageBookTwoId00000000002")
    val bytes1 = validPdfBytes("BOOK_ONE", paddingBytes = 60 * 1024)
    val bytes2 = validPdfBytes("BOOK_TWO", paddingBytes = 140 * 1024)

    runBlocking {
      val client = buildMockClient { req ->
        if (req.url.toString().contains(book1.driveFileId!!)) okPdfResponse(req, bytes1)
        else okPdfResponse(req, bytes2)
      }
      assertTrue(BookDownloadManager.downloadBookSuspend(context, book1, client).isSuccess)
      assertTrue(BookDownloadManager.downloadBookSuspend(context, book2, client).isSuccess)
      BookDownloadManager.saveLastReadPage(book1.id, page = 12, totalPages = 50)
    }

    val expectedCombined = bytes1.size.toLong() + bytes2.size.toLong()
    assertEquals(expectedCombined, BookDownloadManager.totalOfflineStorageBytes.value)

    val repo = createLocalRepo(listOf(book1, book2))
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

    // Check total offline storage banner & per-book sizes (scroll LazyColumn for each card)
    composeTestRule.onNodeWithTag("offline_total_storage_label")
      .assertExists()
      .assertTextContains(BookDownloadManager.formatFileSize(expectedCombined), substring = true)
    composeTestRule.onNodeWithTag("my_downloads_list")
      .performScrollToNode(hasTestTag("offline_book_card_${book2.id}"))
    composeTestRule.onNodeWithTag("offline_book_size_${book2.id}")
      .assertExists()
      .assertTextContains(BookDownloadManager.formatFileSize(bytes2.size.toLong()), substring = true)
    composeTestRule.onNodeWithTag("my_downloads_list")
      .performScrollToNode(hasTestTag("offline_book_card_${book1.id}"))
    composeTestRule.onNodeWithTag("offline_book_size_${book1.id}")
      .assertExists()
      .assertTextContains(BookDownloadManager.formatFileSize(bytes1.size.toLong()), substring = true)

    // Delete book1 offline copy from UI
    composeTestRule.onNodeWithTag("offline_delete_btn_${book1.id}").performClick()
    composeTestRule.waitForIdle()

    // Confirm storage total immediately drops to bytes2 only
    assertEquals(bytes2.size.toLong(), BookDownloadManager.totalOfflineStorageBytes.value)
    composeTestRule.onNodeWithTag("offline_total_storage_label")
      .assertTextContains(BookDownloadManager.formatFileSize(bytes2.size.toLong()), substring = true)
    composeTestRule.onNodeWithTag("offline_book_card_${book1.id}").assertDoesNotExist()

    // Book remains in online catalog and preserves last-read page!
    assertTrue("Book must remain in online catalog after deleting offline copy", viewModel.books.value.any { it.id == book1.id })
    assertEquals("Last-read page must be preserved after deleting offline copy", 12, viewModel.getLastReadPage(book1.id))
  }

  // -------------------------------------------------------------------------
  // 8. Google Drive Error Matrix, Retry-After Parsing & Bounded Transient Retries
  // -------------------------------------------------------------------------
  @Test
  fun `Google Drive error classification distinguishes all error states honors Retry-After and uses bounded retries`() = runBlocking {
    val shareUrl = "https://drive.google.com/file/d/1Phase3DriveErrorMatrix0000001/view?usp=sharing"

    // Format validation stays strictly LINK_FORMAT_VALID (never PDF_VERIFIED)
    val parsed = GoogleDriveLinkHelper.parseGoogleDriveLink(shareUrl)
    assertEquals(PdfVerificationStatus.LINK_FORMAT_VALID, parsed.status)

    // Retry-After parsing: delta-seconds, cap, HTTP-date
    assertEquals(3000L, GoogleDriveLinkHelper.parseRetryAfterMillis("3"))
    assertEquals(
      GoogleDriveLinkHelper.DEFAULT_MAX_RETRY_AFTER_MS,
      GoogleDriveLinkHelper.parseRetryAfterMillis("999")
    )
    assertNull(GoogleDriveLinkHelper.parseRetryAfterMillis("invalid-header"))

    // 403 Private / permission required -> ACCESS_DENIED, zero retries
    val c403Calls = AtomicInteger(0)
    val res403 = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      buildMockClient { req ->
        c403Calls.incrementAndGet()
        errorResponse(req, 403, bodyText = "<html>Forbidden</html>")
      },
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.ACCESS_DENIED, res403.status)
    assertEquals(1, c403Calls.get())

    // 404 Expired / deleted -> LINK_NOT_FOUND, zero retries
    val c404Calls = AtomicInteger(0)
    val res404 = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      buildMockClient { req ->
        c404Calls.incrementAndGet()
        errorResponse(req, 404, bodyText = "<html>Not Found</html>")
      },
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.LINK_NOT_FOUND, res404.status)
    assertEquals(1, c404Calls.get())

    // 429 Quota with Retry-After: 3 -> retries bounded (max 2 retries = 3 attempts), honors 3000ms delay, succeeds on attempt 3
    val recordedDelays = mutableListOf<Long>()
    val c429Calls = AtomicInteger(0)
    val res429Recover = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      buildMockClient { req ->
        val n = c429Calls.incrementAndGet()
        if (n < 3) {
          errorResponse(req, 429, bodyText = "<html>Too Many Requests</html>", retryAfter = "3")
        } else {
          okPdfResponse(req)
        }
      },
      maxRetries = 2,
      delayProvider = { ms -> recordedDelays.add(ms) }
    )
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, res429Recover.status)
    assertEquals(3, c429Calls.get())
    assertEquals(listOf(3000L, 3000L), recordedDelays)

    // 503 Persistent temporary error -> bounded 3 attempts then TEMPORARY_ERROR
    val c503Calls = AtomicInteger(0)
    val res503 = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      buildMockClient { req ->
        c503Calls.incrementAndGet()
        errorResponse(req, 503, bodyText = "<html>Service Unavailable</html>")
      },
      maxRetries = 2,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.TEMPORARY_ERROR, res503.status)
    assertEquals(3, c503Calls.get())

    // Tokenless virus scan warning HTML -> ACCESSIBILITY_PENDING + CONFIRMATION_REQUIRED (never DOWNLOAD_RESTRICTED, zero retries)
    val cVirusCalls = AtomicInteger(0)
    val resVirus = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      buildMockClient { req ->
        cVirusCalls.incrementAndGet()
        errorResponse(req, 200, bodyText = "<!DOCTYPE html><html><body>Google Drive can't scan this file for viruses. confirm=t</body></html>")
      },
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, resVirus.status)
    assertEquals(com.example.data.DriveResponseClassification.CONFIRMATION_REQUIRED, resVirus.classification)
    assertEquals(1, cVirusCalls.get())

    // Unexpected JSON payload -> UNSUPPORTED_RESPONSE
    val resJson = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      buildMockClient { req ->
        errorResponse(req, 200, contentType = "application/json", bodyText = "{\"error\":\"not_pdf\"}")
      },
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.UNSUPPORTED_RESPONSE, resJson.status)

    // Unclear binary error -> general fallback message
    val (_, fallbackMsg) = GoogleDriveLinkHelper.classifyNonPdfDriveResponse(
      httpCode = 200,
      contentType = "application/octet-stream",
      finalUrl = shareUrl,
      bodySample = "UNEXPECTED_BINARY_BLOB"
    )
    assertEquals(GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE, fallbackMsg)
  }

  // -------------------------------------------------------------------------
  // 9. Reader Performance: Bounded Bitmap Cache, On-Demand Render, Resource Release
  // -------------------------------------------------------------------------
  @Test
  fun `BoundedPdfBitmapCache enforces LRU limits and PdfReaderScreen caches pages and releases resources on close`() {
    // Unit verify LRU cap
    val smallCache = BoundedPdfBitmapCache(maxMemoryKb = 8192, maxEntries = 2)
    val b0 = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    val b1 = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    val b2 = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    smallCache.put("p0_z100", b0)
    smallCache.put("p1_z100", b1)
    assertNotNull(smallCache.get("p0_z100")) // hits page 0 so page 1 is LRU
    smallCache.put("p2_z100", b2) // evicts page 1
    assertEquals(2, smallCache.entryCount())
    assertNull("LRU entry should have been evicted", smallCache.get("p1_z100"))
    assertNotNull(smallCache.get("p0_z100"))
    assertNotNull(smallCache.get("p2_z100"))
    smallCache.clear()
    assertEquals(0, smallCache.entryCount())

    // Compose integration verify: on-demand render, cache hit on revisit, full disposal on close
    val book = sampleDriveBook(id = "book_reader_perf")
    val repo = createLocalRepo(listOf(book))
    val viewModel = NursingViewModel(repo)
    val fakePdf = TrackingFakePdfDocument(pageCount = 6)
    val readerCache = BoundedPdfBitmapCache(maxMemoryKb = 16384, maxEntries = 4)
    BookDownloadManager.httpClientOverride = buildMockClient { req -> okPdfResponse(req) }

    var showReader by mutableStateOf(true)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        if (showReader) {
          PdfReaderScreen(
            bookId = book.id,
            viewModel = viewModel,
            onBackClick = { showReader = false },
            pdfDocumentOpener = { Result.success(fakePdf) },
            bitmapCache = readerCache
          )
        }
      }
    }

    composeTestRule.waitUntil(5000) {
      composeTestRule.onAllNodesWithTag("book_pdf_page_canvas").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    // Only visible initial page(s) rendered on demand — off-screen pages (e.g. index 4, 5) must NOT render eagerly
    assertTrue("Page 0 must render on demand", fakePdf.renderCalls.any { it.first == 0 })
    assertFalse("Far off-screen page 5 must not render eagerly", fakePdf.renderCalls.any { it.first == 5 })

    // Scroll continuously to page 4 (index 3) -> renders page 3 and recycles page 0 off-screen
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(3)
    composeTestRule.waitForIdle()
    composeTestRule.waitUntil(3000) { fakePdf.renderCalls.any { it.first == 3 } }
    val page0RenderCountBeforeReturn = fakePdf.renderCalls.count { it.first == 0 }

    // Scroll back to page 1 (index 0) -> served from BoundedPdfBitmapCache (zero new renderPage calls for page 0)
    composeTestRule.onNodeWithTag("pdf_continuous_scroll_list").performScrollToIndex(0)
    composeTestRule.waitForIdle()
    assertEquals(
      "Revisiting cached page 0 should not re-invoke PdfRenderer",
      page0RenderCountBeforeReturn,
      fakePdf.renderCalls.count { it.first == 0 }
    )
    assertTrue("Cache should record at least one hit", readerCache.hitCount >= 1)

    // Close reader -> must release PdfPageDocument and clear bitmap cache
    composeTestRule.runOnUiThread { showReader = false }
    composeTestRule.waitForIdle()
    assertTrue("PdfPageDocument.close() must be called when reader closes", fakePdf.closed)
    assertEquals("Bitmap cache must be cleared when reader closes", 0, readerCache.entryCount())
  }
}
