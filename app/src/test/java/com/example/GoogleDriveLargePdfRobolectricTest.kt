package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.BookDownloadManager
import com.example.data.model.Book
import com.example.data.BookDownloadStatus
import com.example.data.BookPdfLoadResult
import com.example.data.BookSourceType
import com.example.data.CompetitiveBookInput
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveBooksCatalog
import com.example.data.DriveResponseClassification
import com.example.data.GoogleDriveLinkHelper
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleDriveLargePdfRobolectricTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    BookDownloadManager.resetForTesting(context)
    BookDownloadManager.availableSpaceProvider = { 2L * 1024L * 1024L * 1024L } // 2 GB free
    BookDownloadManager.retryDelayProvider = {}
  }

  @After
  fun tearDown() {
    BookDownloadManager.resetForTesting(context)
  }

  private fun mockClient(handler: (Request) -> Response): OkHttpClient {
    return OkHttpClient.Builder()
      .addInterceptor(Interceptor { chain -> handler(chain.request()) })
      .build()
  }

  private fun htmlResponse(
    req: Request,
    code: Int = 200,
    html: String,
    setCookies: List<String> = emptyList()
  ): Response {
    val builder = Response.Builder()
      .request(req)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code == 200) "OK" else "Error")
      .header("Content-Type", "text/html; charset=utf-8")
      .body(html.toResponseBody("text/html; charset=utf-8".toMediaType()))
    setCookies.forEach { builder.addHeader("Set-Cookie", it) }
    return builder.build()
  }

  private fun buildValidPdfBytes(paddingBytes: Int = 4096): ByteArray {
    val header = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".toByteArray(Charsets.ISO_8859_1)
    val footer = "\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
    val body = ByteArray(header.size + paddingBytes + footer.size)
    System.arraycopy(header, 0, body, 0, header.size)
    for (i in 0 until paddingBytes) {
      body[header.size + i] = ('A'.code + (i % 26)).toByte()
    }
    System.arraycopy(footer, 0, body, header.size + paddingBytes, footer.size)
    return body
  }

  private fun driveBook(
    id: String,
    fileId: String = "1LargePdfDriveFileId001",
    title: String = "Large Nursing Textbook"
  ) = Book(
    id = id,
    title = title,
    author = "Dr. Ananya Rao",
    categoryId = "cat_med_surg",
    categoryName = "Medical-Surgical Nursing",
    semesters = listOf(4),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId),
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId),
    driveFileId = fileId,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    edition = "1st Edition",
    publisher = "Nursing Press",
    year = "2025",
    pages = 920,
    isbn = "978-0-0000-0000-1",
    description = "Large medical-surgical nursing PDF test fixture."
  )

  private fun modernConfirmationHtml(
    fileId: String,
    sizeLabel: String,
    actionUrl: String = "https://drive.usercontent.google.com/download",
    uuid: String = "uuid-abc-123",
    atToken: String = "at-xyz-789"
  ): String = """
    <!DOCTYPE html>
    <html>
      <head><title>Google Drive - Virus scan warning</title></head>
      <body>
        <p class="uc-warning-caption">Google Drive can't scan this file for viruses.</p>
        <p class="uc-warning-subcaption"><a href="#">nursing_textbook.pdf</a> ($sizeLabel) is too large for Google to scan for viruses.</p>
        <form id="download-form" action="$actionUrl" method="get">
          <input type="submit" id="uc-download-link" value="Download anyway"/>
          <input type="hidden" name="id" value="$fileId">
          <input type="hidden" name="export" value="download">
          <input type="hidden" name="confirm" value="t">
          <input type="hidden" name="uuid" value="$uuid">
          <input type="hidden" name="at" value="$atToken">
        </form>
      </body>
    </html>
  """.trimIndent()

  private fun guardedLargePdfResponseBody(
    reportedLengthBytes: Long,
    maxAllowedReadBytes: Long = 8192L
  ): Pair<ResponseBody, AtomicLong> {
    val bytesReadTotal = AtomicLong(0L)
    val prefix = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".toByteArray(Charsets.ISO_8859_1)
    val source = object : okio.Source {
      private var emitted = 0L
      override fun read(sink: Buffer, byteCount: Long): Long {
        if (emitted >= reportedLengthBytes) return -1L
        val nextTotal = bytesReadTotal.addAndGet(minOf(byteCount, 4096L))
        if (nextTotal > maxAllowedReadBytes) {
          throw AssertionError("Verification read too many bytes into memory: $nextTotal > $maxAllowedReadBytes")
        }
        val chunkLen = minOf(byteCount, 4096L, reportedLengthBytes - emitted).toInt()
        val chunk = ByteArray(chunkLen)
        if (emitted < prefix.size) {
          val copyLen = minOf(chunkLen, (prefix.size - emitted).toInt())
          System.arraycopy(prefix, emitted.toInt(), chunk, 0, copyLen)
        } else {
          chunk.fill('0'.code.toByte())
        }
        sink.write(chunk)
        emitted += chunkLen
        return chunkLen.toLong()
      }

      override fun timeout() = okio.Timeout.NONE
      override fun close() {}
    }

    val body = object : ResponseBody() {
      override fun contentType() = "application/pdf".toMediaType()
      override fun contentLength() = reportedLengthBytes
      override fun source(): BufferedSource = source.buffer()
    }
    return body to bytesReadTotal
  }

  @Test
  fun `verification handles 100MB 200MB and 500MB range probes with exact Long size and bounded reads`(): Unit = runBlocking {
    val sizes = listOf(
      100L * 1024L * 1024L,
      200L * 1024L * 1024L,
      500L * 1024L * 1024L
    )

    for (expectedSize in sizes) {
      val fileId = "1RangeProbeSize_${expectedSize}"
      val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)
      val capturedRange = AtomicReference<String?>(null)
      val capturedEncoding = AtomicReference<String?>(null)

      val client = mockClient { req ->
        capturedRange.set(req.header("Range"))
        capturedEncoding.set(req.header("Accept-Encoding"))
        val (guardedBody, _) = guardedLargePdfResponseBody(reportedLengthBytes = 2048L)
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(206)
          .message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("Content-Range", "bytes 0-2047/$expectedSize")
          .body(guardedBody)
          .build()
      }

      val result = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, client, maxRetries = 0)
      assertEquals("bytes=0-2047", capturedRange.get())
      assertEquals("identity", capturedEncoding.get())
      assertEquals(PdfVerificationStatus.PDF_VERIFIED, result.status)
      assertEquals(DriveResponseClassification.PUBLIC_PDF, result.classification)
      assertEquals(expectedSize, result.contentLengthBytes)
      assertEquals("application/pdf", result.mimeType)
      assertFalse(result.requiresConfirmation)
    }
  }

  @Test
  fun `verification cancels early when server ignores Range and returns 200 OK for 500MB PDF`(): Unit = runBlocking {
    val fiveHundredMb = 500L * 1024L * 1024L
    val fileId = "1IgnoreRange500MbPdf01"
    val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)
    val bytesCounter = AtomicReference<AtomicLong>()

    val client = mockClient { req ->
      val (guardedBody, readCount) = guardedLargePdfResponseBody(
        reportedLengthBytes = fiveHundredMb,
        maxAllowedReadBytes = 16 * 1024L
      )
      bytesCounter.set(readCount)
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Type", "application/pdf")
        .header("Content-Length", fiveHundredMb.toString())
        .body(guardedBody)
        .build()
    }

    val result = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, client, maxRetries = 0)
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, result.status)
    assertEquals(DriveResponseClassification.PUBLIC_PDF, result.classification)
    assertEquals(fiveHundredMb, result.contentLengthBytes)
    assertTrue("Expected bounded header read, got ${bytesCounter.get().get()}", bytesCounter.get().get() <= 16 * 1024L)
  }

  @Test
  fun `modern confirmation form resolves 100MB 200MB and 500MB PDFs with cookie forwarding`(): Unit = runBlocking {
    val cases = listOf(
      "100M" to 100L * 1024L * 1024L,
      "200M" to 200L * 1024L * 1024L,
      "500M" to 500L * 1024L * 1024L
    )

    for ((sizeLabel, sizeBytes) in cases) {
      val fileId = "1ModernConfirm_${sizeLabel}_001"
      val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)
      val requests = mutableListOf<Request>()

      val client = mockClient { req ->
        requests.add(req)
        val url = req.url.toString()
        if (url.contains("drive.usercontent.google.com/download") && req.url.queryParameter("confirm") == "t") {
          assertEquals("uuid-abc-123", req.url.queryParameter("uuid"))
          assertEquals("at-xyz-789", req.url.queryParameter("at"))
          assertEquals(fileId, req.url.queryParameter("id"))
          assertTrue(req.header("Cookie")?.contains("NID=cookie_val_123") == true)
          val (guardedBody, _) = guardedLargePdfResponseBody(reportedLengthBytes = 2048L)
          Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(206)
            .message("Partial Content")
            .header("Content-Type", "application/pdf")
            .header("Content-Range", "bytes 0-2047/$sizeBytes")
            .body(guardedBody)
            .build()
        } else {
          htmlResponse(
            req,
            code = 200,
            html = modernConfirmationHtml(fileId, sizeLabel),
            setCookies = listOf("NID=cookie_val_123; Path=/; HttpOnly")
          )
        }
      }

      val res = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, client, maxRetries = 0)
      assertEquals(2, requests.size)
      assertEquals(PdfVerificationStatus.PDF_VERIFIED, res.status)
      assertEquals(DriveResponseClassification.PUBLIC_PDF, res.classification)
      assertEquals(sizeBytes, res.contentLengthBytes)
      assertTrue(res.requiresConfirmation)
      assertNotNull(res.confirmationUrl)
    }
  }

  @Test
  fun `legacy confirmation anchor and download_warning cookie resolve to verified PDF`(): Unit = runBlocking {
    val fileId = "1LegacyConfirmPdf0001"
    val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)
    val calls = AtomicInteger(0)

    val anchorClient = mockClient { req ->
      if (calls.incrementAndGet() == 1) {
        htmlResponse(
          req,
          code = 200,
          html = """
            <!DOCTYPE html>
            <html><body>
              <p>Google Drive can't scan this file for viruses. (245M)</p>
              <a id="uc-download-link" href="/uc?export=download&amp;confirm=AbCd&amp;id=$fileId">Download anyway</a>
            </body></html>
          """.trimIndent(),
          setCookies = listOf("download_warning_1234=AbCd; Path=/")
        )
      } else {
        assertEquals("AbCd", req.url.queryParameter("confirm"))
        assertTrue(req.header("Cookie")?.contains("download_warning_1234=AbCd") == true)
        val (guardedBody, _) = guardedLargePdfResponseBody(2048L)
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(206)
          .message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("Content-Range", "bytes 0-2047/${245L * 1024L * 1024L}")
          .body(guardedBody)
          .build()
      }
    }
    val anchorRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, anchorClient, maxRetries = 0)
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, anchorRes.status)
    assertEquals(245L * 1024L * 1024L, anchorRes.contentLengthBytes)
    assertTrue(anchorRes.requiresConfirmation)

    // Pure cookie-based fallback when HTML has no link/form token
    val cookieCalls = AtomicInteger(0)
    val cookieClient = mockClient { req ->
      if (cookieCalls.incrementAndGet() == 1) {
        htmlResponse(
          req,
          code = 200,
          html = "<!DOCTYPE html><html><body>Google Drive can't scan this file for viruses.</body></html>",
          setCookies = listOf("download_warning_999=Tok99; Path=/")
        )
      } else {
        assertEquals("Tok99", req.url.queryParameter("confirm"))
        val (guardedBody, _) = guardedLargePdfResponseBody(2048L)
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(206)
          .message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("Content-Range", "bytes 0-2047/${180L * 1024L * 1024L}")
          .body(guardedBody)
          .build()
      }
    }
    val cookieRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, cookieClient, maxRetries = 0)
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, cookieRes.status)
    assertEquals(180L * 1024L * 1024L, cookieRes.contentLengthBytes)
  }

  @Test
  fun `unresolved confirmation page and untrusted host redirect never return DOWNLOAD_RESTRICTED`(): Unit = runBlocking {
    val fileId = "1UnresolvedConfirm001"
    val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)
    val evilContacted = AtomicBoolean(false)

    // A. Repeated confirmation HTML loop stops at maxConfirmationHops
    val loopCalls = AtomicInteger(0)
    val loopClient = mockClient { req ->
      val idx = loopCalls.incrementAndGet()
      htmlResponse(
        req,
        code = 200,
        html = modernConfirmationHtml(fileId, "310M", uuid = "uuid-loop-$idx")
      )
    }
    val loopRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, loopClient, maxRetries = 0)
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, loopRes.status)
    assertEquals(DriveResponseClassification.CONFIRMATION_REQUIRED, loopRes.classification)
    assertTrue(loopRes.requiresConfirmation)
    assertTrue(loopCalls.get() in 2..3)

    // B. Untrusted form action host is rejected safely
    val evilClient = mockClient { req ->
      if (req.url.host.contains("evil.example.com")) {
        evilContacted.set(true)
      }
      htmlResponse(
        req,
        code = 200,
        html = modernConfirmationHtml(fileId, "310M", actionUrl = "https://evil.example.com/download")
      )
    }
    val evilRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(shareUrl, evilClient, maxRetries = 0)
    assertFalse("Untrusted host must never be contacted", evilContacted.get())
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, evilRes.status)
    assertEquals(DriveResponseClassification.CONFIRMATION_REQUIRED, evilRes.classification)
  }

  @Test
  fun `error classification distinguishes owner-disabled 403 404 429 timeout and non-PDF`(): Unit = runBlocking {
    val fileId = "1ClassifyMatrixPdf001"
    val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)

    val ownerDisabled = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { req ->
        htmlResponse(req, 200, "<html><body>The owner has disabled download for this file.</body></html>")
      },
      maxRetries = 0
    )
    assertEquals(PdfVerificationStatus.DOWNLOAD_RESTRICTED, ownerDisabled.status)
    assertEquals(DriveResponseClassification.DOWNLOAD_DISABLED_BY_OWNER, ownerDisabled.classification)

    val denied403 = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { req -> htmlResponse(req, 403, "<html>Forbidden</html>") },
      maxRetries = 0
    )
    assertEquals(PdfVerificationStatus.ACCESS_DENIED, denied403.status)
    assertEquals(DriveResponseClassification.PERMISSION_DENIED, denied403.classification)

    val missing404 = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { req -> htmlResponse(req, 404, "<html>Not Found</html>") },
      maxRetries = 0
    )
    assertEquals(PdfVerificationStatus.LINK_NOT_FOUND, missing404.status)
    assertEquals(DriveResponseClassification.FILE_NOT_FOUND, missing404.classification)

    val rate429 = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { req -> htmlResponse(req, 429, "<html>Too Many Requests</html>") },
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.QUOTA_EXCEEDED, rate429.status)
    assertEquals(DriveResponseClassification.RATE_LIMITED, rate429.classification)

    val timedOut = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { throw SocketTimeoutException("read timed out") },
      maxRetries = 0,
      delayProvider = {}
    )
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, timedOut.status)
    assertEquals(DriveResponseClassification.NETWORK_TIMEOUT, timedOut.classification)

    val nonPdf = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { req ->
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Type", "application/json")
          .body("{\"error\":\"not_pdf\"}".toResponseBody("application/json".toMediaType()))
          .build()
      },
      maxRetries = 0
    )
    assertEquals(PdfVerificationStatus.UNSUPPORTED_RESPONSE, nonPdf.status)
    assertEquals(DriveResponseClassification.INVALID_OR_NON_PDF, nonPdf.classification)
  }

  @Test
  fun `BookDownloadManager and online reader follow confirmation page and save real PDF bytes`(): Unit = runBlocking {
    val fileId = "1DownloadConfirmPdf01"
    val pdfBytes = buildValidPdfBytes(paddingBytes = 8192)
    val book = driveBook(id = "book_confirm_dl", fileId = fileId)
    val requests = AtomicInteger(0)

    val client = mockClient { req ->
      requests.incrementAndGet()
      if (req.url.host == "drive.usercontent.google.com" && req.url.queryParameter("confirm") == "t") {
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Type", "application/pdf")
          .header("Content-Length", pdfBytes.size.toString())
          .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        htmlResponse(req, 200, modernConfirmationHtml(fileId, "250M"))
      }
    }

    val dlResult = BookDownloadManager.downloadBookSuspend(context, book, client = client, maxTransientRetries = 0)
    assertTrue("Expected download success, got: ${dlResult.exceptionOrNull()}", dlResult.isSuccess)
    assertEquals(2, requests.get())
    val savedFile = BookDownloadManager.getOfflinePdfFile(context, book.id)
    assertTrue(savedFile.exists())
    assertEquals(pdfBytes.size.toLong(), savedFile.length())
    assertTrue(GoogleDriveLinkHelper.hasCompleteValidPdfFile(savedFile))

    // Online reader path (without offline copy) also follows confirmation page cleanly
    val readerBook = driveBook(id = "book_confirm_read", fileId = fileId)
    val readResult = BookDownloadManager.fetchBookPdfForReading(
      context = context,
      book = readerBook,
      client = client,
      maxTransientRetries = 0,
      allowOfflineCopy = false
    )
    assertTrue("Expected reader Ready, got $readResult", readResult is BookPdfLoadResult.Ready)
    val cachedFile = (readResult as BookPdfLoadResult.Ready).file
    assertEquals(pdfBytes.size.toLong(), cachedFile.length())
    assertTrue(GoogleDriveLinkHelper.hasCompleteValidPdfFile(cachedFile))
  }

  @Test
  fun `resumable download resumes via HTTP Range 206 handles 200 and 416 and cleans up on cancel`(): Unit = runBlocking {
    val pdfBytes = buildValidPdfBytes(paddingBytes = 10_000)
    val splitOffset = 4096
    val book = driveBook(id = "book_resume_206", fileId = "1ResumeBookPdfFile001")
    val partFile = BookDownloadManager.getPartialFile(context, book.id)
    val partMeta = BookDownloadManager.getPartialMetaFile(context, book.id)

    // 1. First attempt drops mid-stream after splitOffset bytes -> leaves .part + .part.meta
    val truncatedClient = mockClient { req ->
      val partialBytes = pdfBytes.copyOfRange(0, splitOffset)
      val body = object : ResponseBody() {
        override fun contentType() = "application/pdf".toMediaType()
        override fun contentLength() = pdfBytes.size.toLong()
        override fun source(): BufferedSource {
          val raw = Buffer().write(partialBytes)
          return raw
        }
      }
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Type", "application/pdf")
        .header("ETag", "\"etag-v1\"")
        .body(body)
        .build()
    }
    val failRes = BookDownloadManager.downloadBookSuspend(context, book, client = truncatedClient, maxTransientRetries = 0)
    assertTrue(failRes.isFailure)
    assertTrue("Partial file should be retained for resume", partFile.exists())
    assertTrue("Partial metadata should be retained for resume", partMeta.exists())
    assertEquals(splitOffset.toLong(), partFile.length())

    // 2. Retry sends Range: bytes=4096- and If-Range: "etag-v1", server replies 206 -> completes PDF
    val sawRange = AtomicReference<String?>(null)
    val sawIfRange = AtomicReference<String?>(null)
    val resumeClient = mockClient { req ->
      sawRange.set(req.header("Range"))
      sawIfRange.set(req.header("If-Range"))
      val remaining = pdfBytes.copyOfRange(splitOffset, pdfBytes.size)
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(206)
        .message("Partial Content")
        .header("Content-Type", "application/pdf")
        .header("Content-Range", "bytes $splitOffset-${pdfBytes.size - 1}/${pdfBytes.size}")
        .header("Content-Length", remaining.size.toString())
        .body(remaining.toResponseBody("application/pdf".toMediaType()))
        .build()
    }
    val resumeRes = BookDownloadManager.downloadBookSuspend(context, book, client = resumeClient, maxTransientRetries = 0)
    assertTrue("Expected resumed download success, got ${resumeRes.exceptionOrNull()}", resumeRes.isSuccess)
    assertEquals("bytes=$splitOffset-", sawRange.get())
    assertEquals("\"etag-v1\"", sawIfRange.get())
    assertFalse(partFile.exists())
    assertFalse(partMeta.exists())
    assertTrue(BookDownloadManager.getOfflinePdfFile(context, book.id).readBytes().contentEquals(pdfBytes))

    // 3. HTTP 416 resets stale .part and downloads cleanly from byte 0
    val book416 = driveBook(id = "book_resume_416", fileId = "1ResumeBookPdfFile416")
    val part416 = BookDownloadManager.getPartialFile(context, book416.id)
    val meta416 = BookDownloadManager.getPartialMetaFile(context, book416.id)
    part416.writeBytes(pdfBytes.copyOfRange(0, 1024))
    meta416.writeText("""{"url":"${book416.resolvedPdfAccessUrl}","totalBytes":${pdfBytes.size},"etag":"\"old\"","lastModified":""}""")
    val attempts416 = AtomicInteger(0)
    val client416 = mockClient { req ->
      if (attempts416.incrementAndGet() == 1 && req.header("Range") != null) {
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(416)
          .message("Range Not Satisfiable")
          .body(ByteArray(0).toResponseBody(null))
          .build()
      } else {
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Type", "application/pdf")
          .header("Content-Length", pdfBytes.size.toString())
          .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }
    val res416 = BookDownloadManager.downloadBookSuspend(context, book416, client = client416, maxTransientRetries = 0)
    assertTrue(res416.isSuccess)
    assertEquals(2, attempts416.get())
    assertFalse(part416.exists())
    assertFalse(meta416.exists())

    // 4. HTTP 200 fallback when Range is ignored restarts cleanly from byte 0
    val book200 = driveBook(id = "book_resume_200", fileId = "1ResumeBookPdfFile200")
    val part200 = BookDownloadManager.getPartialFile(context, book200.id)
    val meta200 = BookDownloadManager.getPartialMetaFile(context, book200.id)
    part200.writeBytes(pdfBytes.copyOfRange(0, 1024))
    meta200.writeText("""{"url":"${book200.resolvedPdfAccessUrl}","totalBytes":${pdfBytes.size},"etag":"","lastModified":""}""")
    val client200 = mockClient { req ->
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Type", "application/pdf")
        .header("Content-Length", pdfBytes.size.toString())
        .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
        .build()
    }
    val res200 = BookDownloadManager.downloadBookSuspend(context, book200, client = client200, maxTransientRetries = 0)
    assertTrue(res200.isSuccess)
    assertTrue(BookDownloadManager.getOfflinePdfFile(context, book200.id).readBytes().contentEquals(pdfBytes))

    // 5. Explicit CancellationException deletes .part + .part.meta
    val bookCancel = driveBook(id = "book_cancel_clean", fileId = "1CancelBookPdfFile01")
    val partCancel = BookDownloadManager.getPartialFile(context, bookCancel.id)
    val metaCancel = BookDownloadManager.getPartialMetaFile(context, bookCancel.id)
    partCancel.writeBytes(pdfBytes.copyOfRange(0, 1024))
    metaCancel.writeText("""{"url":"${bookCancel.resolvedPdfAccessUrl}","totalBytes":${pdfBytes.size},"etag":"","lastModified":""}""")
    val cancelClient = mockClient { throw CancellationException("User cancelled") }
    var cancelled = false
    try {
      BookDownloadManager.downloadBookSuspend(context, bookCancel, client = cancelClient, maxTransientRetries = 0)
    } catch (_: CancellationException) {
      cancelled = true
    }
    assertTrue(cancelled)
    assertEquals(BookDownloadStatus.CANCELLED, BookDownloadManager.downloadStates.value[bookCancel.id]?.status)
    assertFalse(partCancel.exists())
    assertFalse(metaCancel.exists())
  }

  @Test
  fun `admin Draft Verify Publish workflow accepts confirmed 500MB PDF and never marks unresolved PDF_VERIFIED`(): Unit = runBlocking {
    val admin = UserAccount(
      id = "admin_large_pdf",
      email = "admin@nursing.edu",
      fullName = "Admin Nursing",
      role = UserRole.ADMIN,
      course = "M.Sc. Nursing",
      institution = "Nursing Library",
      semesterOrYear = 1,
      isActive = true
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(admin)
    )
    assertTrue(repo.login(admin.email, "password123").isSuccess)

    val fileId = "1Admin500MbBookPdf01"
    val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)
    val fiveHundredMb = 500L * 1024L * 1024L

    // Step 1: Unresolved confirmation page -> saved as Draft with UNVERIFIED (never PDF_VERIFIED / DOWNLOAD_RESTRICTED)
    val unresolvedRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { req -> htmlResponse(req, 200, "<html><body>Google Drive can't scan this file for viruses.</body></html>") },
      maxRetries = 0
    )
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, unresolvedRes.status)
    assertEquals(DriveResponseClassification.CONFIRMATION_REQUIRED, unresolvedRes.classification)

    val draftRes = repo.createCompetitiveBookSuspend(
      CompetitiveBookInput(
        title = "Complete Medical-Surgical Atlas",
        author = "Dr. Vikram Patel",
        edition = "1st Edition",
        examCategoryIds = listOf(CompetitiveBooksCatalog.defaultCategories.first().id),
        driveUrl = shareUrl,
        status = CompetitiveBookStatus.DRAFT,
        verificationStatus = unresolvedRes.status
      )
    )
    assertTrue(draftRes.isSuccess)
    val draftBook = draftRes.getOrThrow()
    assertEquals(PdfVerificationStatus.UNVERIFIED, draftBook.verificationStatus)
    assertEquals(CompetitiveBookStatus.DRAFT, draftBook.status)

    // Step 2: Live verification follows modern confirmation form -> PDF_VERIFIED (500 MB)
    val verifiedRes = GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(
      shareUrl,
      mockClient { req ->
        if (req.url.host == "drive.usercontent.google.com" && req.url.queryParameter("confirm") == "t") {
          val (guardedBody, _) = guardedLargePdfResponseBody(2048L)
          Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(206)
            .message("Partial Content")
            .header("Content-Type", "application/pdf")
            .header("Content-Range", "bytes 0-2047/$fiveHundredMb")
            .body(guardedBody)
            .build()
        } else {
          htmlResponse(req, 200, modernConfirmationHtml(fileId, "500M"))
        }
      },
      maxRetries = 0
    )
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, verifiedRes.status)
    assertEquals(fiveHundredMb, verifiedRes.contentLengthBytes)

    // Step 3: Update draft with verified status and publish cleanly
    val updatedRes = repo.updateCompetitiveBookSuspend(
      draftBook.id,
      CompetitiveBookInput(
        title = draftBook.title,
        author = draftBook.author,
        edition = draftBook.edition,
        examCategoryIds = draftBook.examCategoryIds,
        driveUrl = shareUrl,
        status = CompetitiveBookStatus.DRAFT,
        verificationStatus = verifiedRes.status
      )
    )
    assertTrue(updatedRes.isSuccess)
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, updatedRes.getOrThrow().verificationStatus)

    val publishRes = repo.setCompetitiveBookStatusSuspend(draftBook.id, CompetitiveBookStatus.PUBLISHED)
    assertTrue(publishRes.isSuccess)
    val publishedBook = publishRes.getOrThrow()
    assertEquals(CompetitiveBookStatus.PUBLISHED, publishedBook.status)
    assertTrue(publishedBook.isPublished)
    assertEquals(PdfVerificationStatus.PDF_VERIFIED, publishedBook.verificationStatus)
  }

  private fun postConfirmationHtml(
    fileId: String,
    sizeLabel: String,
    actionUrl: String = "https://drive.usercontent.google.com/download",
    uuid: String = "uuid-post-999",
    atToken: String = "at-post-888"
  ): String = """
    <!DOCTYPE html>
    <html>
      <head><title>Google Drive - Virus scan warning</title></head>
      <body>
        <p>Google Drive can't scan this file for viruses.</p>
        <p>atlas.pdf ($sizeLabel) is too large for Google to scan for viruses.</p>
        <form id="download-form" action="$actionUrl" method="POST">
          <input type="hidden" name="id" value="$fileId">
          <input type="hidden" name="export" value="download">
          <input type="hidden" name="confirm" value="t">
          <input type="hidden" name="uuid" value="$uuid">
          <input type="hidden" name="at" value="$atToken">
          <input type="submit" value="Download anyway">
        </form>
      </body>
    </html>
  """.trimIndent()

  private fun failingMidStreamResponse(
    req: Request,
    fullBytes: ByteArray,
    emitBeforeError: Int,
    etag: String = "\"etag-reader-v1\""
  ): Response {
    val failingSource = object : okio.Source {
      private var sent = 0
      override fun read(sink: Buffer, byteCount: Long): Long {
        if (sent >= emitBeforeError) {
          throw IOException("Simulated connection reset mid-PDF")
        }
        val toWrite = minOf(byteCount.toInt(), emitBeforeError - sent)
        sink.write(fullBytes, sent, toWrite)
        sent += toWrite
        return toWrite.toLong()
      }
      override fun timeout() = okio.Timeout.NONE
      override fun close() {}
    }
    val body = object : ResponseBody() {
      override fun contentType() = "application/pdf".toMediaType()
      override fun contentLength() = fullBytes.size.toLong()
      override fun source(): BufferedSource = failingSource.buffer()
    }
    return Response.Builder()
      .request(req)
      .protocol(Protocol.HTTP_1_1)
      .code(200)
      .message("OK")
      .header("Content-Type", "application/pdf")
      .header("ETag", etag)
      .body(body)
      .build()
  }

  @Test
  fun downloadBookSuspend_sendsAcceptEncodingIdentityHeader() = runBlocking {
    val pdfBytes = buildValidPdfBytes(4096)
    val observedEncoding = AtomicReference<String?>(null)
    val client = mockClient { req ->
      observedEncoding.set(req.header("Accept-Encoding"))
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Type", "application/pdf")
        .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
        .build()
    }

    val book = driveBook(id = "book_identity_hdr")
    val result = BookDownloadManager.downloadBookSuspend(context, book, client = client, maxTransientRetries = 0)
    assertTrue(result.isSuccess)
    assertEquals("identity", observedEncoding.get())
    assertTrue(java.io.File(result.getOrThrow().filePath).readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun fetchBookPdfForReading_resumesWithRangeIfRangeAndIdentityEncodingOn206() = runBlocking {
    val pdfBytes = buildValidPdfBytes(8192)
    val splitOffset = 2048
    val attemptCount = AtomicInteger(0)
    val firstEncoding = AtomicReference<String?>(null)
    val secondEncoding = AtomicReference<String?>(null)
    val secondRange = AtomicReference<String?>(null)
    val secondIfRange = AtomicReference<String?>(null)
    val expectedEtag = "\"etag-stream-206\""

    val client = mockClient { req ->
      val callNum = attemptCount.incrementAndGet()
      if (callNum == 1) {
        firstEncoding.set(req.header("Accept-Encoding"))
        failingMidStreamResponse(req, pdfBytes, emitBeforeError = splitOffset, etag = expectedEtag)
      } else {
        secondEncoding.set(req.header("Accept-Encoding"))
        secondRange.set(req.header("Range"))
        secondIfRange.set(req.header("If-Range"))
        val slice = pdfBytes.copyOfRange(splitOffset, pdfBytes.size)
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(206)
          .message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("ETag", expectedEtag)
          .header("Content-Range", "bytes $splitOffset-${pdfBytes.size - 1}/${pdfBytes.size}")
          .body(slice.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }

    val book = driveBook(id = "book_reader_resume_206")
    val result = BookDownloadManager.fetchBookPdfForReading(
      context = context,
      book = book,
      client = client,
      maxTransientRetries = 1
    )
    assertTrue("Expected Ready result, got $result", result is BookPdfLoadResult.Ready)
    val file = (result as BookPdfLoadResult.Ready).file
    assertEquals(2, attemptCount.get())
    assertEquals("identity", firstEncoding.get())
    assertEquals("identity", secondEncoding.get())
    assertEquals("bytes=$splitOffset-", secondRange.get())
    assertEquals(expectedEtag, secondIfRange.get())
    assertTrue("Resumed PDF bytes must match original exactly", file.readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun fetchBookPdfForReading_handles200FallbackWithoutDuplicatingBytes() = runBlocking {
    val pdfBytes = buildValidPdfBytes(6144)
    val splitOffset = 1536
    val attemptCount = AtomicInteger(0)
    val sawRangeOnSecond = AtomicReference<String?>(null)

    val client = mockClient { req ->
      if (attemptCount.incrementAndGet() == 1) {
        failingMidStreamResponse(req, pdfBytes, emitBeforeError = splitOffset)
      } else {
        sawRangeOnSecond.set(req.header("Range"))
        // Server ignores Range and sends full 200 OK
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Type", "application/pdf")
          .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }

    val book = driveBook(id = "book_reader_fallback_200")
    val result = BookDownloadManager.fetchBookPdfForReading(context, book, client = client, maxTransientRetries = 1)
    assertTrue("Expected Ready result, got $result", result is BookPdfLoadResult.Ready)
    val file = (result as BookPdfLoadResult.Ready).file
    assertEquals("bytes=$splitOffset-", sawRangeOnSecond.get())
    assertEquals(pdfBytes.size.toLong(), file.length())
    assertTrue(file.readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun fetchBookPdfForReading_recoversFrom416ByRestartingFromByteZero() = runBlocking {
    val pdfBytes = buildValidPdfBytes(6144)
    val splitOffset = 2048
    val attemptCount = AtomicInteger(0)
    val thirdRange = AtomicReference<String?>(null)

    val client = mockClient { req ->
      when (attemptCount.incrementAndGet()) {
        1 -> failingMidStreamResponse(req, pdfBytes, emitBeforeError = splitOffset)
        2 -> Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(416)
          .message("Range Not Satisfiable")
          .header("Content-Range", "bytes */${pdfBytes.size}")
          .body("".toResponseBody("text/plain".toMediaType()))
          .build()
        else -> {
          thirdRange.set(req.header("Range"))
          Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/pdf")
            .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
            .build()
        }
      }
    }

    val book = driveBook(id = "book_reader_416")
    val result = BookDownloadManager.fetchBookPdfForReading(context, book, client = client, maxTransientRetries = 1)
    assertTrue("Expected Ready result, got $result", result is BookPdfLoadResult.Ready)
    val file = (result as BookPdfLoadResult.Ready).file
    assertEquals(3, attemptCount.get())
    assertEquals(null, thirdRange.get())
    assertTrue(file.readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun fetchBookPdfForReading_recoversFromMismatched206ContentRange() = runBlocking {
    val pdfBytes = buildValidPdfBytes(6144)
    val splitOffset = 2048
    val attemptCount = AtomicInteger(0)
    val thirdRange = AtomicReference<String?>(null)

    val client = mockClient { req ->
      when (attemptCount.incrementAndGet()) {
        1 -> failingMidStreamResponse(req, pdfBytes, emitBeforeError = splitOffset)
        2 -> Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(206)
          .message("Partial Content")
          .header("Content-Type", "application/pdf")
          // Deliberately wrong start byte (512 instead of 2048)
          .header("Content-Range", "bytes 512-${pdfBytes.size - 1}/${pdfBytes.size}")
          .body(pdfBytes.copyOfRange(512, pdfBytes.size).toResponseBody("application/pdf".toMediaType()))
          .build()
        else -> {
          thirdRange.set(req.header("Range"))
          Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/pdf")
            .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
            .build()
        }
      }
    }

    val book = driveBook(id = "book_reader_bad_206")
    val result = BookDownloadManager.fetchBookPdfForReading(context, book, client = client, maxTransientRetries = 1)
    assertTrue("Expected Ready result, got $result", result is BookPdfLoadResult.Ready)
    assertEquals(3, attemptCount.get())
    assertEquals(null, thirdRange.get())
    assertTrue((result as BookPdfLoadResult.Ready).file.readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun fetchBookPdfForReading_cancellationRethrowsAndDeletesPartialArtifacts() = runBlocking {
    val pdfBytes = buildValidPdfBytes(8192)
    val client = mockClient { req ->
      val cancellingSource = object : okio.Source {
        private var sent = 0
        override fun read(sink: Buffer, byteCount: Long): Long {
          if (sent >= 1024) {
            throw CancellationException("User closed reader")
          }
          val toWrite = minOf(byteCount.toInt(), 1024 - sent)
          sink.write(pdfBytes, sent, toWrite)
          sent += toWrite
          return toWrite.toLong()
        }
        override fun timeout() = okio.Timeout.NONE
        override fun close() {}
      }
      val body = object : ResponseBody() {
        override fun contentType() = "application/pdf".toMediaType()
        override fun contentLength() = pdfBytes.size.toLong()
        override fun source(): BufferedSource = cancellingSource.buffer()
      }
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Type", "application/pdf")
        .body(body)
        .build()
    }

    val book = driveBook(id = "book_reader_cancel")
    var caughtCancel = false
    try {
      BookDownloadManager.fetchBookPdfForReading(context, book, client = client, maxTransientRetries = 1)
    } catch (_: CancellationException) {
      caughtCancel = true
    }
    assertTrue("CancellationException must be rethrown", caughtCancel)
    val leftovers = BookDownloadManager.getOnlineCacheDir(context).listFiles()?.filter {
      it.name.startsWith("book_reader_cancel")
    }.orEmpty()
    assertTrue("Expected no leftover partial/tmp files after cancellation, found: $leftovers", leftovers.isEmpty())
  }

  @Test
  fun confirmationPostForm_executesPostWithFormBodyCookiesRangeAndIdentity() = runBlocking {
    val fileId = "1PostConfirmDriveFile01"
    val pdfBytes = buildValidPdfBytes(4096)
    val postMethodObserved = AtomicReference<String?>(null)
    val postFieldsObserved = mutableMapOf<String, String>()
    val postCookieObserved = AtomicReference<String?>(null)
    val postRangeObserved = AtomicReference<String?>(null)
    val postEncodingObserved = AtomicReference<String?>(null)

    val action = GoogleDriveLinkHelper.extractGoogleDriveConfirmationAction(
      html = postConfirmationHtml(fileId, "250M"),
      finalUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId),
      fallbackFileId = fileId
    )
    assertNotNull(action)
    assertEquals("POST", action!!.method)
    assertEquals("https://drive.usercontent.google.com/download", action.url)
    assertEquals("t", action.formFields["confirm"])
    assertEquals("uuid-post-999", action.formFields["uuid"])
    assertEquals("at-post-888", action.formFields["at"])

    val client = mockClient { req ->
      if (req.url.host == "drive.google.com") {
        htmlResponse(
          req = req,
          code = 200,
          html = postConfirmationHtml(fileId, "250M"),
          setCookies = listOf("NID=cookie_from_confirm; Path=/; HttpOnly")
        )
      } else {
        postMethodObserved.set(req.method)
        postCookieObserved.set(req.header("Cookie"))
        postRangeObserved.set(req.header("Range"))
        postEncodingObserved.set(req.header("Accept-Encoding"))
        val formBody = req.body as? FormBody
        if (formBody != null) {
          for (i in 0 until formBody.size) {
            postFieldsObserved[formBody.name(i)] = formBody.value(i)
          }
        }
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Type", "application/pdf")
          .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }

    val exec = GoogleDriveLinkHelper.executeWithDriveConfirmationHandling(
      client = client,
      initialUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId),
      fallbackFileId = fileId,
      rangeHeader = "bytes=0-2047",
      acceptEncodingIdentity = true,
      isGoogleDriveSource = true
    )
    exec.response.use { res ->
      assertEquals(200, res.code)
      assertTrue(exec.requiresConfirmation)
      assertTrue(res.body!!.bytes().contentEquals(pdfBytes))
    }

    assertEquals("POST", postMethodObserved.get())
    assertEquals("NID=cookie_from_confirm", postCookieObserved.get())
    assertEquals("bytes=0-2047", postRangeObserved.get())
    assertEquals("identity", postEncodingObserved.get())
    assertEquals(fileId, postFieldsObserved["id"])
    assertEquals("download", postFieldsObserved["export"])
    assertEquals("t", postFieldsObserved["confirm"])
    assertEquals("uuid-post-999", postFieldsObserved["uuid"])
    assertEquals("at-post-888", postFieldsObserved["at"])
  }

  @Test
  fun confirmationPostForm_blocksUntrustedHostAndStopsLoops() = runBlocking {
    val fileId = "1PostUntrustedHost001"
    val untrustedHtml = postConfirmationHtml(
      fileId = fileId,
      sizeLabel = "150M",
      actionUrl = "https://evil.example.com/steal"
    )
    assertEquals(
      null,
      GoogleDriveLinkHelper.extractGoogleDriveConfirmationAction(
        html = untrustedHtml,
        finalUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId),
        fallbackFileId = fileId
      )
    )

    val loopCalls = AtomicInteger(0)
    val loopClient = mockClient { req ->
      loopCalls.incrementAndGet()
      htmlResponse(req, 200, postConfirmationHtml(fileId, "150M"))
    }
    val exec = GoogleDriveLinkHelper.executeWithDriveConfirmationHandling(
      client = loopClient,
      initialUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId),
      fallbackFileId = fileId,
      isGoogleDriveSource = true,
      maxConfirmationHops = 3
    )
    exec.response.use {
      assertTrue(exec.requiresConfirmation)
    }
    // 1 initial GET + 1 POST form submission -> identical loopKey detected on 2nd response and stops
    assertEquals(2, loopCalls.get())
  }

  @Test
  fun confirmationFlow_preservesRedirectChainSetCookieIntoConfirmationHop() = runBlocking {
    val fileId = "1RedirectCookieHop001"
    val observedCookie = AtomicReference<String?>(null)
    val pdfBytes = buildValidPdfBytes(4096)

    val client = mockClient { req ->
      if (req.url.host == "drive.google.com") {
        val redirectPrior = Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(302)
          .message("Found")
          .addHeader("Set-Cookie", "redirect_tok=hop302; Path=/")
          .header("Location", "https://drive.google.com/uc?export=download&id=$fileId")
          .build()
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .priorResponse(redirectPrior)
          .header("Content-Type", "text/html; charset=utf-8")
          .addHeader("Set-Cookie", "page_tok=html200; Path=/")
          .body(modernConfirmationHtml(fileId, "120M").toResponseBody("text/html; charset=utf-8".toMediaType()))
          .build()
      } else {
        observedCookie.set(req.header("Cookie"))
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Type", "application/pdf")
          .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }

    val exec = GoogleDriveLinkHelper.executeWithDriveConfirmationHandling(
      client = client,
      initialUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId),
      fallbackFileId = fileId,
      acceptEncodingIdentity = true
    )
    exec.response.use { res ->
      assertEquals(200, res.code)
      assertTrue(exec.requiresConfirmation)
    }
    val cookieHeader = observedCookie.get().orEmpty()
    assertTrue("Expected redirect cookie in header: $cookieHeader", cookieHeader.contains("redirect_tok=hop302"))
    assertTrue("Expected html cookie in header: $cookieHeader", cookieHeader.contains("page_tok=html200"))
  }

  @Test
  fun runSafeDriveVerification_handlesExceptionsAndRethrowsCancellation() = runBlocking {
    val fileId = "1SafeVerifyHelper0001"
    val shareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)

    val failedResult = GoogleDriveLinkHelper.runSafeDriveVerification(shareUrl) {
      throw IllegalStateException("Boom network failure")
    }
    assertEquals(PdfVerificationStatus.ACCESSIBILITY_PENDING, failedResult.status)
    assertEquals(DriveResponseClassification.NETWORK_ERROR, failedResult.classification)
    assertTrue(failedResult.message.contains("Boom network failure"))
    assertEquals(fileId, failedResult.driveFileId)

    var cancelled = false
    try {
      GoogleDriveLinkHelper.runSafeDriveVerification(shareUrl) {
        throw CancellationException("Caller cancelled")
      }
    } catch (_: CancellationException) {
      cancelled = true
    }
    assertTrue("CancellationException must propagate through runSafeDriveVerification", cancelled)
  }

  @Test
  fun fetchBookPdfForReading_concurrentCallsDoNotClobberEachOther() = runBlocking {
    val pdfBytes = buildValidPdfBytes(8192)
    val bothStarted = CountDownLatch(2)
    val client = mockClient { req ->
      bothStarted.countDown()
      bothStarted.await(2, TimeUnit.SECONDS)
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Type", "application/pdf")
        .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
        .build()
    }

    val book = driveBook(id = "book_reader_concurrent")
    val results = listOf(
      async(Dispatchers.IO) {
        BookDownloadManager.fetchBookPdfForReading(context, book, client = client, maxTransientRetries = 0)
      },
      async(Dispatchers.IO) {
        BookDownloadManager.fetchBookPdfForReading(context, book, client = client, maxTransientRetries = 0)
      }
    ).awaitAll()

    results.forEach { res ->
      assertTrue("Expected Ready result for concurrent read, got $res", res is BookPdfLoadResult.Ready)
      assertTrue((res as BookPdfLoadResult.Ready).file.readBytes().contentEquals(pdfBytes))
    }
    val strayTmp = BookDownloadManager.getOnlineCacheDir(context).listFiles()?.filter {
      it.name.startsWith("book_reader_concurrent") && (it.name.endsWith(".tmp") || it.name.endsWith(".part") || it.name.endsWith(".part.meta"))
    }.orEmpty()
    assertTrue("Expected no stray tmp/part files after concurrent reads, found: $strayTmp", strayTmp.isEmpty())
  }

  private fun seedPartialDownload(
    book: Book,
    prefixBytes: ByteArray,
    totalBytes: Long,
    etag: String = "",
    lastModified: String = "",
    onlineCache: Boolean = false
  ): Pair<java.io.File, java.io.File> {
    return if (onlineCache) {
      val cacheDir = BookDownloadManager.getOnlineCacheDir(context)
      val safeId = book.id.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "book" }.take(80)
      val urlHash = book.resolvedPdfAccessUrl!!.hashCode().toUInt().toString(16)
      val partFile = java.io.File(cacheDir, "${safeId}_$urlHash.part")
      val metaFile = java.io.File(cacheDir, "${safeId}_$urlHash.part.meta")
      partFile.writeBytes(prefixBytes)
      val escapedEtag = etag.replace("\"", "\\\"")
      metaFile.writeText("""{"url":"${book.resolvedPdfAccessUrl}","totalBytes":$totalBytes,"etag":"$escapedEtag","lastModified":"$lastModified"}""")
      partFile to metaFile
    } else {
      val partFile = BookDownloadManager.getPartialFile(context, book.id)
      val metaFile = BookDownloadManager.getPartialMetaFile(context, book.id)
      partFile.writeBytes(prefixBytes)
      val escapedEtag = etag.replace("\"", "\\\"")
      metaFile.writeText("""{"url":"${book.resolvedPdfAccessUrl}","totalBytes":$totalBytes,"etag":"$escapedEtag","lastModified":"$lastModified"}""")
      partFile to metaFile
    }
  }

  @Test
  fun priority1b_sameEtagAndTotalSize_resumesValidly() = runBlocking {
    val pdfBytes = buildValidPdfBytes(8192)
    val splitOffset = 2048
    val etag = "\"etag-same-v1\""
    val lastMod = "Mon, 01 Dec 2025 10:00:00 GMT"
    val book = driveBook(id = "book_p1b_same_etag")
    seedPartialDownload(book, pdfBytes.copyOfRange(0, splitOffset), pdfBytes.size.toLong(), etag = etag, lastModified = lastMod)

    val sawRange = AtomicReference<String?>(null)
    val sawIfRange = AtomicReference<String?>(null)
    val calls = AtomicInteger(0)
    val client = mockClient { req ->
      calls.incrementAndGet()
      sawRange.set(req.header("Range"))
      sawIfRange.set(req.header("If-Range"))
      val remaining = pdfBytes.copyOfRange(splitOffset, pdfBytes.size)
      Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(206)
        .message("Partial Content")
        .header("Content-Type", "application/pdf")
        .header("ETag", etag)
        .header("Last-Modified", lastMod)
        .header("Content-Range", "bytes $splitOffset-${pdfBytes.size - 1}/${pdfBytes.size}")
        .header("Content-Length", remaining.size.toString())
        .body(remaining.toResponseBody("application/pdf".toMediaType()))
        .build()
    }

    val res = BookDownloadManager.downloadBookSuspend(context, book, client = client, maxTransientRetries = 0)
    assertTrue("Expected valid resume success, got ${res.exceptionOrNull()}", res.isSuccess)
    assertEquals(1, calls.get())
    assertEquals("bytes=$splitOffset-", sawRange.get())
    assertEquals(etag, sawIfRange.get())
    assertTrue(java.io.File(res.getOrThrow().filePath).readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun priority1b_changedEtag_rejectsResumeAndRestartsFromZero() = runBlocking {
    val oldPdf = buildValidPdfBytes(6144)
    val newPdf = buildValidPdfBytes(6144).also { bytes ->
      // Alter body bytes so accidental mixing of old prefix + new tail fails equality check
      for (i in 100 until bytes.size - 20) bytes[i] = 'Z'.code.toByte()
    }
    val splitOffset = 2048

    // Test downloadBookSuspend
    val dlBook = driveBook(id = "book_p1b_etag_dl")
    seedPartialDownload(dlBook, oldPdf.copyOfRange(0, splitOffset), oldPdf.size.toLong(), etag = "\"old-etag\"")
    val dlCalls = AtomicInteger(0)
    val dlSecondRange = AtomicReference<String?>(null)
    val dlClient = mockClient { req ->
      if (dlCalls.incrementAndGet() == 1) {
        val tail = newPdf.copyOfRange(splitOffset, newPdf.size)
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"new-etag\"")
          .header("Content-Range", "bytes $splitOffset-${newPdf.size - 1}/${newPdf.size}")
          .header("Content-Length", tail.size.toString())
          .body(tail.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        dlSecondRange.set(req.header("Range"))
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"new-etag\"")
          .body(newPdf.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }
    val dlRes = BookDownloadManager.downloadBookSuspend(context, dlBook, client = dlClient, maxTransientRetries = 0)
    assertTrue("downloadBookSuspend must restart and succeed on changed ETag", dlRes.isSuccess)
    assertEquals(2, dlCalls.get())
    assertEquals(null, dlSecondRange.get())
    assertTrue("Result must match new PDF cleanly without old prefix bytes", java.io.File(dlRes.getOrThrow().filePath).readBytes().contentEquals(newPdf))

    // Test fetchBookPdfForReading
    val readerBook = driveBook(id = "book_p1b_etag_reader")
    seedPartialDownload(readerBook, oldPdf.copyOfRange(0, splitOffset), oldPdf.size.toLong(), etag = "\"old-etag\"", onlineCache = true)
    val readerCalls = AtomicInteger(0)
    val readerClient = mockClient { req ->
      if (readerCalls.incrementAndGet() == 1) {
        val tail = newPdf.copyOfRange(splitOffset, newPdf.size)
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"new-etag\"")
          .header("Content-Range", "bytes $splitOffset-${newPdf.size - 1}/${newPdf.size}")
          .header("Content-Length", tail.size.toString())
          .body(tail.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"new-etag\"")
          .body(newPdf.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }
    val readerRes = BookDownloadManager.fetchBookPdfForReading(context, readerBook, client = readerClient, maxTransientRetries = 0)
    assertTrue("fetchBookPdfForReading must restart and succeed on changed ETag", readerRes is BookPdfLoadResult.Ready)
    assertEquals(2, readerCalls.get())
    assertTrue((readerRes as BookPdfLoadResult.Ready).file.readBytes().contentEquals(newPdf))
  }

  @Test
  fun priority1b_changedLastModified_rejectsResumeAndRestartsFromZero() = runBlocking {
    val oldPdf = buildValidPdfBytes(6144)
    val newPdf = buildValidPdfBytes(6144).also { bytes ->
      for (i in 100 until bytes.size - 20) bytes[i] = 'Y'.code.toByte()
    }
    val splitOffset = 2048
    val book = driveBook(id = "book_p1b_lastmod")
    seedPartialDownload(book, oldPdf.copyOfRange(0, splitOffset), oldPdf.size.toLong(), lastModified = "Mon, 01 Dec 2025 10:00:00 GMT")

    val calls = AtomicInteger(0)
    val secondRange = AtomicReference<String?>(null)
    val client = mockClient { req ->
      if (calls.incrementAndGet() == 1) {
        val tail = newPdf.copyOfRange(splitOffset, newPdf.size)
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("Last-Modified", "Tue, 02 Dec 2025 12:00:00 GMT")
          .header("Content-Range", "bytes $splitOffset-${newPdf.size - 1}/${newPdf.size}")
          .header("Content-Length", tail.size.toString())
          .body(tail.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        secondRange.set(req.header("Range"))
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
          .header("Content-Type", "application/pdf")
          .header("Last-Modified", "Tue, 02 Dec 2025 12:00:00 GMT")
          .body(newPdf.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }

    val res = BookDownloadManager.downloadBookSuspend(context, book, client = client, maxTransientRetries = 0)
    assertTrue(res.isSuccess)
    assertEquals(2, calls.get())
    assertEquals(null, secondRange.get())
    assertTrue(java.io.File(res.getOrThrow().filePath).readBytes().contentEquals(newPdf))
  }

  @Test
  fun priority1b_changedContentRangeTotalAndMismatchedLength_rejectResume() = runBlocking {
    val oldPdf = buildValidPdfBytes(6144)
    val newPdf = buildValidPdfBytes(7168)
    val splitOffset = 2048

    // Changed total size in Content-Range
    val bookTotal = driveBook(id = "book_p1b_total_changed")
    seedPartialDownload(bookTotal, oldPdf.copyOfRange(0, splitOffset), oldPdf.size.toLong(), etag = "\"etag-total\"")
    val totalCalls = AtomicInteger(0)
    val totalClient = mockClient { req ->
      if (totalCalls.incrementAndGet() == 1) {
        val tail = newPdf.copyOfRange(splitOffset, newPdf.size)
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"etag-total\"")
          .header("Content-Range", "bytes $splitOffset-${newPdf.size - 1}/${newPdf.size}")
          .header("Content-Length", tail.size.toString())
          .body(tail.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"etag-total\"")
          .body(newPdf.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }
    val totalRes = BookDownloadManager.downloadBookSuspend(context, bookTotal, client = totalClient, maxTransientRetries = 0)
    assertTrue(totalRes.isSuccess)
    assertEquals(2, totalCalls.get())
    assertTrue(java.io.File(totalRes.getOrThrow().filePath).readBytes().contentEquals(newPdf))

    // Mismatched Content-Length vs Content-Range byte range length
    val bookLen = driveBook(id = "book_p1b_len_mismatch")
    seedPartialDownload(bookLen, oldPdf.copyOfRange(0, splitOffset), oldPdf.size.toLong(), etag = "\"etag-len\"", onlineCache = true)
    val lenCalls = AtomicInteger(0)
    val lenClient = mockClient { req ->
      if (lenCalls.incrementAndGet() == 1) {
        val badTail = oldPdf.copyOfRange(splitOffset, oldPdf.size - 100)
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"etag-len\"")
          .header("Content-Range", "bytes $splitOffset-${oldPdf.size - 1}/${oldPdf.size}")
          // Content-Length intentionally disagrees with Content-Range length
          .header("Content-Length", badTail.size.toString())
          .body(badTail.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"etag-len\"")
          .body(oldPdf.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }
    val lenRes = BookDownloadManager.fetchBookPdfForReading(context, bookLen, client = lenClient, maxTransientRetries = 0)
    assertTrue(lenRes is BookPdfLoadResult.Ready)
    assertEquals(2, lenCalls.get())
    assertTrue((lenRes as BookPdfLoadResult.Ready).file.readBytes().contentEquals(oldPdf))
  }

  @Test
  fun priority1b_incorrectStartOffset_rejectsAndRestartsInDownloadBookSuspend() = runBlocking {
    val pdfBytes = buildValidPdfBytes(6144)
    val splitOffset = 2048
    val book = driveBook(id = "book_p1b_bad_offset_dl")
    seedPartialDownload(book, pdfBytes.copyOfRange(0, splitOffset), pdfBytes.size.toLong(), etag = "\"etag-off\"")

    val calls = AtomicInteger(0)
    val secondRange = AtomicReference<String?>(null)
    val client = mockClient { req ->
      if (calls.incrementAndGet() == 1) {
        val wrongSlice = pdfBytes.copyOfRange(1024, pdfBytes.size)
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"etag-off\"")
          .header("Content-Range", "bytes 1024-${pdfBytes.size - 1}/${pdfBytes.size}")
          .header("Content-Length", wrongSlice.size.toString())
          .body(wrongSlice.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        secondRange.set(req.header("Range"))
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
          .header("Content-Type", "application/pdf")
          .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }

    val res = BookDownloadManager.downloadBookSuspend(context, book, client = client, maxTransientRetries = 0)
    assertTrue(res.isSuccess)
    assertEquals(2, calls.get())
    assertEquals(null, secondRange.get())
    assertTrue(java.io.File(res.getOrThrow().filePath).readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun priority1b_missingValidators_neverResumesAndStartsFreshFromZero() = runBlocking {
    val pdfBytes = buildValidPdfBytes(6144)
    val splitOffset = 2048

    // downloadBookSuspend
    val dlBook = driveBook(id = "book_p1b_noval_dl")
    val (dlPart, dlMeta) = seedPartialDownload(dlBook, pdfBytes.copyOfRange(0, splitOffset), pdfBytes.size.toLong(), etag = "", lastModified = "")
    val sawDlRange = AtomicReference<String?>(null)
    val dlClient = mockClient { req ->
      sawDlRange.set(req.header("Range"))
      Response.Builder()
        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .header("Content-Type", "application/pdf")
        .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
        .build()
    }
    val dlRes = BookDownloadManager.downloadBookSuspend(context, dlBook, client = dlClient, maxTransientRetries = 0)
    assertTrue(dlRes.isSuccess)
    assertEquals("Must NOT send Range when saved partial lacks ETag & Last-Modified", null, sawDlRange.get())
    assertFalse(dlPart.exists())
    assertFalse(dlMeta.exists())
    assertTrue(java.io.File(dlRes.getOrThrow().filePath).readBytes().contentEquals(pdfBytes))

    // fetchBookPdfForReading
    val rBook = driveBook(id = "book_p1b_noval_reader")
    val (rPart, rMeta) = seedPartialDownload(rBook, pdfBytes.copyOfRange(0, splitOffset), pdfBytes.size.toLong(), etag = "", lastModified = "", onlineCache = true)
    val sawReaderRange = AtomicReference<String?>(null)
    val rClient = mockClient { req ->
      sawReaderRange.set(req.header("Range"))
      Response.Builder()
        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .header("Content-Type", "application/pdf")
        .body(pdfBytes.toResponseBody("application/pdf".toMediaType()))
        .build()
    }
    val rRes = BookDownloadManager.fetchBookPdfForReading(context, rBook, client = rClient, maxTransientRetries = 0)
    assertTrue(rRes is BookPdfLoadResult.Ready)
    assertEquals("Must NOT send Range when online cache partial lacks validators", null, sawReaderRange.get())
    assertFalse(rPart.exists())
    assertFalse(rMeta.exists())
    assertTrue((rRes as BookPdfLoadResult.Ready).file.readBytes().contentEquals(pdfBytes))
  }

  @Test
  fun priority1b_interruptedCachePromotion_preservesExistingValidCache() {
    val cacheDir = BookDownloadManager.getOnlineCacheDir(context)
    val existingPdfBytes = buildValidPdfBytes(4096)
    val newPdfBytes = buildValidPdfBytes(5120).also { bytes ->
      for (i in 100 until bytes.size - 20) bytes[i] = 'N'.code.toByte()
    }
    val existingDest = java.io.File(cacheDir, "existing_valid.pdf").apply { writeBytes(existingPdfBytes) }
    val newSource = java.io.File(cacheDir, "new_complete.part").apply { writeBytes(newPdfBytes) }

    // Simulate atomic move unavailable AND interrupted copy throwing IOException mid-write
    val interruptedRes = BookDownloadManager.promoteValidatedPdfAtomically(
      source = newSource,
      destination = existingDest,
      atomicMoveFn = { _, _ -> false },
      copyFn = { _, dst ->
        dst.writeBytes(newPdfBytes.copyOfRange(0, 128)) // truncated write
        throw IOException("Simulated disk full mid-copy")
      }
    )
    assertTrue("Interrupted promotion must return failure", interruptedRes.isFailure)
    assertTrue("Existing valid cache file must remain intact", existingDest.exists())
    assertTrue("Existing valid cache bytes must remain unchanged", existingDest.readBytes().contentEquals(existingPdfBytes))
    val leftoverStages = cacheDir.listFiles()?.filter { it.name.contains(".stage.tmp") || it.name.endsWith(".bak") }.orEmpty()
    assertTrue("Expected no leftover stage/bak files, found: $leftoverStages", leftoverStages.isEmpty())

    // Simulate copy completing truncated without throwing -> post-copy validation catches it and preserves destination
    val truncatedRes = BookDownloadManager.promoteValidatedPdfAtomically(
      source = newSource,
      destination = existingDest,
      atomicMoveFn = { _, _ -> false },
      copyFn = { _, dst -> dst.writeBytes(newPdfBytes.copyOfRange(0, 256)) }
    )
    assertTrue("Truncated staged copy must return failure", truncatedRes.isFailure)
    assertTrue("Existing valid cache bytes must remain unchanged after truncated stage", existingDest.readBytes().contentEquals(existingPdfBytes))

    // Valid staged copy with non-atomic swap succeeds cleanly
    val okRes = BookDownloadManager.promoteValidatedPdfAtomically(
      source = newSource,
      destination = existingDest,
      atomicMoveFn = { _, _ -> false }
    )
    assertTrue("Expected valid fallback promotion to succeed", okRes.isSuccess)
    assertTrue(existingDest.readBytes().contentEquals(newPdfBytes))
    assertFalse(newSource.exists())
  }

  @Test
  fun priority1b_conflicting206NeverCausesInfiniteRestartLoop() = runBlocking {
    val pdfBytes = buildValidPdfBytes(6144)
    val splitOffset = 2048
    val book = driveBook(id = "book_p1b_no_loop")
    seedPartialDownload(book, pdfBytes.copyOfRange(0, splitOffset), pdfBytes.size.toLong(), etag = "\"v1\"")

    val calls = AtomicInteger(0)
    val client = mockClient { req ->
      val callNum = calls.incrementAndGet()
      if (callNum == 1) {
        // First response: conflicting ETag on 206 -> triggers single reset from byte 0
        val tail = pdfBytes.copyOfRange(splitOffset, pdfBytes.size)
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"v2\"")
          .header("Content-Range", "bytes $splitOffset-${pdfBytes.size - 1}/${pdfBytes.size}")
          .header("Content-Length", tail.size.toString())
          .body(tail.toResponseBody("application/pdf".toMediaType()))
          .build()
      } else {
        // Subsequent fresh request returns truncated/invalid PDF with no loop
        Response.Builder()
          .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
          .header("Content-Type", "application/pdf")
          .header("ETag", "\"v2\"")
          .body("%PDF-1.7\ntruncated".toResponseBody("application/pdf".toMediaType()))
          .build()
      }
    }

    val res = BookDownloadManager.downloadBookSuspend(context, book, client = client, maxTransientRetries = 2)
    assertTrue("Expected failure on repeated bad response", res.isFailure)
    assertEquals("Must restart from zero at most once (2 total HTTP requests)", 2, calls.get())
    assertFalse(BookDownloadManager.getPartialFile(context, book.id).exists())
    assertFalse(BookDownloadManager.getPartialMetaFile(context, book.id).exists())
  }
}
