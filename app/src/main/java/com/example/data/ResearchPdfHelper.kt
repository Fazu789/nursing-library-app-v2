package com.example.data

import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.data.model.ResearchPaper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed interface ResearchPdfDownloadResult {
  data class Started(
    val downloadId: Long,
    val fileName: String,
    val destinationDescription: String
  ) : ResearchPdfDownloadResult

  data class OpenedExternally(val message: String) : ResearchPdfDownloadResult
  data class Unavailable(val reason: String) : ResearchPdfDownloadResult
  data class Failed(val errorMessage: String) : ResearchPdfDownloadResult
}

class NonDirectPdfResponseException(message: String) : IOException(message)

class PdfHttpException(val statusCode: Int, message: String) : IOException(message)

interface PdfPageDocument : AutoCloseable {
  val pageCount: Int
  fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap
  fun getPageAspectRatio(pageIndex: Int): Float = 0.707f
}

/**
 * Memory-bounded LRU cache for rendered PDF page bitmaps.
 * Strictly bounds both total memory in KB (default max 16 MB or 10% of app heap)
 * and total entry count (default max 6 pages) to stay responsive on large PDFs and low-end devices.
 */
class BoundedPdfBitmapCache(
  maxMemoryKb: Int = defaultBudgetKb(),
  private val maxEntries: Int = 6
) {
  private val lock = Any()
  private val insertionOrder = LinkedHashMap<String, Bitmap>(maxEntries, 0.75f, true)
  private var currentKb: Int = 0
  private val budgetKb: Int = maxMemoryKb.coerceAtLeast(1024)

  var hitCount: Int = 0
    private set
  var missCount: Int = 0
    private set

  fun get(key: String): Bitmap? = synchronized(lock) {
    val bmp = insertionOrder[key]
    if (bmp != null && !bmp.isRecycled) {
      hitCount += 1
      bmp
    } else {
      if (bmp != null) {
        insertionOrder.remove(key)
        recomputeKbLocked()
      }
      missCount += 1
      null
    }
  }

  /**
   * Returns any non-recycled cached bitmap for [pageIndex] regardless of zoom bucket,
   * allowing smooth scaled display while a higher-resolution zoom bucket renders asynchronously.
   */
  fun findAnyZoomForPage(pageIndex: Int): Bitmap? = synchronized(lock) {
    val prefix = "p${pageIndex}_z"
    var best: Bitmap? = null
    for ((k, bmp) in insertionOrder) {
      if (k.startsWith(prefix) && !bmp.isRecycled) {
        best = bmp
      }
    }
    best
  }

  fun put(key: String, bitmap: Bitmap) = synchronized(lock) {
    if (bitmap.isRecycled) return@synchronized
    val bmpKb = bitmapSizeKb(bitmap)
    if (bmpKb > budgetKb) {
      // Single bitmap exceeds cache budget; do not evict everything to cache an oversized bitmap
      return@synchronized
    }
    insertionOrder.remove(key)
    insertionOrder[key] = bitmap
    recomputeKbLocked()

    // Evict least-recently-used entries until both entry count and memory budget are satisfied
    val iter = insertionOrder.entries.iterator()
    while (iter.hasNext() && (insertionOrder.size > maxEntries || currentKb > budgetKb)) {
      val eldest = iter.next()
      if (eldest.key == key && insertionOrder.size == 1) break
      iter.remove()
      currentKb = (currentKb - bitmapSizeKb(eldest.value)).coerceAtLeast(0)
    }
    recomputeKbLocked()
  }

  fun sizeKb(): Int = synchronized(lock) { currentKb }

  fun entryCount(): Int = synchronized(lock) { insertionOrder.size }

  fun clear() = synchronized(lock) {
    insertionOrder.clear()
    currentKb = 0
  }

  private fun recomputeKbLocked() {
    var total = 0
    insertionOrder.values.forEach { total += bitmapSizeKb(it) }
    currentKb = total
  }

  private fun bitmapSizeKb(bitmap: Bitmap): Int {
    return (bitmap.allocationByteCount / 1024).coerceAtLeast(1)
  }

  companion object {
    fun defaultBudgetKb(): Int {
      val heapKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(16 * 1024)
      return minOf(16 * 1024, (heapKb / 10).coerceAtLeast(4 * 1024))
    }

    fun cacheKey(pageIndex: Int, zoomBucket: Float): String {
      return "p${pageIndex}_z${(zoomBucket * 100).toInt()}"
    }

    fun quantizeZoomBucket(zoomLevel: Float): Float {
      val clamped = zoomLevel.coerceIn(0.8f, 2.25f)
      return (kotlin.math.round(clamped * 4f) / 4f)
    }
  }
}

class AndroidPdfPageDocument(
  private val fd: ParcelFileDescriptor,
  private val renderer: PdfRenderer
) : PdfPageDocument {
  private val renderLock = Any()
  private val aspectRatioCache = java.util.concurrent.ConcurrentHashMap<Int, Float>()

  @Volatile
  private var isClosed = false

  override val pageCount: Int
    get() = synchronized(renderLock) {
      if (isClosed) 0 else renderer.pageCount
    }

  override fun getPageAspectRatio(pageIndex: Int): Float {
    aspectRatioCache[pageIndex]?.let { return it }
    return synchronized(renderLock) {
      if (isClosed) return@synchronized 0.707f
      aspectRatioCache[pageIndex]?.let { return@synchronized it }
      val count = renderer.pageCount
      if (pageIndex !in 0 until count) return@synchronized 0.707f
      try {
        renderer.openPage(pageIndex).use { page ->
          val ratio = if (page.width > 0 && page.height > 0) {
            (page.width.toFloat() / page.height.toFloat()).coerceIn(0.45f, 2.2f)
          } else {
            0.707f
          }
          aspectRatioCache[pageIndex] = ratio
          ratio
        }
      } catch (_: Exception) {
        0.707f
      }
    }
  }

  override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap {
    synchronized(renderLock) {
      check(!isClosed) { "PDF document is already closed." }
      val count = renderer.pageCount
      require(pageIndex in 0 until count) {
        "Requested page index $pageIndex out of bounds (0..${count - 1})."
      }
      renderer.openPage(pageIndex).use { page ->
        if (page.width > 0 && page.height > 0) {
          aspectRatioCache[pageIndex] = (page.width.toFloat() / page.height.toFloat()).coerceIn(0.45f, 2.2f)
        }
        // Bounded pixel dimensions keep each ARGB_8888 page safely within low-end device RAM budgets
        val scale = (1.65f * zoomLevel).coerceIn(1.0f, 2.5f)
        val rawW = (page.width * scale).toInt().coerceAtLeast(360)
        val rawH = (page.height * scale).toInt().coerceAtLeast(360)
        val maxW = 1600
        val maxH = 2200
        val downscale = minOf(1f, maxW.toFloat() / rawW, maxH.toFloat() / rawH)
        val width = (rawW * downscale).toInt().coerceIn(320, maxW)
        val height = (rawH * downscale).toInt().coerceIn(320, maxH)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
      }
    }
  }

  override fun close() {
    synchronized(renderLock) {
      if (isClosed) return
      isClosed = true
      aspectRatioCache.clear()
      try { renderer.close() } catch (_: Exception) {}
      try { fd.close() } catch (_: Exception) {}
    }
  }
}

object ResearchPdfHelper {
  private const val TAG = "ResearchPdfHelper"
  private const val PDF_MAGIC_PREFIX = "%PDF-"
  private const val HEADER_INSPECTION_BYTES = 1024
  private const val MAX_PDF_DOWNLOAD_BYTES = 50L * 1024L * 1024L // 50 MB safety cap
  private val PLACEHOLDER_VALUES = setOf("null", "none", "n/a", "na", "unavailable", "#")

  private val defaultHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  /**
   * Returns true only when [url] is a well-formed remote HTTPS/HTTP URL or an accessible
   * Android content:// or file:// PDF URI, rejecting blank or placeholder values.
   */
  fun isValidPdfUrl(url: String?): Boolean {
    val trimmed = url?.trim() ?: return false
    if (trimmed.isEmpty()) return false
    if (trimmed.lowercase(Locale.US) in PLACEHOLDER_VALUES) return false
    if (trimmed.any { it.isWhitespace() }) return false

    val parsed = try {
      Uri.parse(trimmed)
    } catch (_: Exception) {
      return false
    }

    val scheme = parsed.scheme?.lowercase(Locale.US) ?: return false
    return when (scheme) {
      "https", "http" -> {
        val host = parsed.host?.trim().orEmpty()
        host.isNotEmpty() && (host.contains('.') || host.equals("localhost", ignoreCase = true))
      }
      "content", "file" -> !parsed.schemeSpecificPart.isNullOrBlank()
      else -> false
    }
  }

  /**
   * Validates an optional PDF URL entered in the Admin Portal before saving to Cloud Firestore.
   * - Blank/null returns Result.success(null) because PDF URL is optional.
   * - Rejects placeholders, whitespace, local device URIs (content://, file://), and insecure schemes.
   * - Enforces HTTPS with a valid public domain host.
   */
  fun validateCloudPdfUrl(url: String?): Result<String?> {
    val trimmed = url?.trim().orEmpty()
    if (trimmed.isEmpty()) {
      return Result.success(null)
    }
    if (trimmed.lowercase(Locale.US) in PLACEHOLDER_VALUES) {
      return Result.failure(IllegalArgumentException("Enter a valid HTTPS PDF URL or leave the PDF URL field blank."))
    }
    if (trimmed.any { it.isWhitespace() }) {
      return Result.failure(IllegalArgumentException("PDF URL cannot contain spaces or line breaks."))
    }
    if (trimmed.length > 2000) {
      return Result.failure(IllegalArgumentException("PDF URL must be 2000 characters or fewer."))
    }

    val parsed = try {
      Uri.parse(trimmed)
    } catch (_: Exception) {
      return Result.failure(IllegalArgumentException("Malformed PDF URL format."))
    }

    val scheme = parsed.scheme?.lowercase(Locale.US).orEmpty()
    if (scheme != "https") {
      return Result.failure(
        IllegalArgumentException("Please use a secure https:// PDF link (e.g., https://journal.org/paper.pdf), or leave blank.")
      )
    }

    val host = parsed.host?.trim().orEmpty()
    if (host.isEmpty() || !host.contains('.') || host.startsWith('.') || host.endsWith('.')) {
      return Result.failure(
        IllegalArgumentException("PDF URL must include a valid domain host (e.g., https://journals.org/paper.pdf).")
      )
    }

    return Result.success(trimmed)
  }

  fun isLikelyDirectPdfUrl(url: String?): Boolean {
    val trimmed = url?.trim()?.lowercase(Locale.US) ?: return false
    val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
    return withoutQuery.endsWith(".pdf")
  }

  fun buildSafePdfFileName(title: String, paperId: String): String {
    val sanitizedTitle = title
      .lowercase(Locale.US)
      .replace(Regex("[^a-z0-9]+"), "_")
      .trim('_')
      .take(40)
      .ifBlank { "research_paper" }
    val sanitizedId = paperId
      .lowercase(Locale.US)
      .replace(Regex("[^a-z0-9_-]"), "_")
      .ifBlank { "doc" }
    return "${sanitizedTitle}_${sanitizedId}.pdf"
  }

  fun isGoogleDriveDownloadUrl(url: String?): Boolean {
    val trimmed = url?.trim()?.lowercase(Locale.US) ?: return false
    return trimmed.startsWith("https://drive.google.com/uc") ||
      trimmed.startsWith("https://drive.usercontent.google.com/")
  }

  /**
   * Research papers are strictly read-only in-app and must not be saved to public Downloads
   * or launched in external downloaders.
   */
  fun downloadPaperPdf(context: Context, paper: ResearchPaper): ResearchPdfDownloadResult {
    Log.i(TAG, "Blocked public download request for read-only research paper id=${paper.id}")
    return ResearchPdfDownloadResult.Unavailable(
      "Research papers are available for read-only in-app viewing and cannot be downloaded."
    )
  }

  /**
   * Downloads a syllabus PDF on a real Android device using the same verified DownloadManager workflow.
   */
  fun downloadSyllabusPdf(
    context: Context,
    entry: com.example.data.model.SyllabusEntry
  ): ResearchPdfDownloadResult {
    return downloadPdf(
      context = context,
      documentId = entry.id,
      title = entry.title,
      subtitle = "Nursing Library • ${entry.programme.label}",
      pdfUrl = entry.pdfUrl
    )
  }

  fun downloadPdf(
    context: Context,
    documentId: String,
    title: String,
    subtitle: String,
    pdfUrl: String?
  ): ResearchPdfDownloadResult {
    val rawUrl = pdfUrl?.trim()
    if (!isValidPdfUrl(rawUrl) || rawUrl == null) {
      Log.w(TAG, "Download aborted for doc=$documentId: invalid or missing pdfUrl='$rawUrl'")
      return ResearchPdfDownloadResult.Unavailable("PDF not available for this document.")
    }

    val uri = Uri.parse(rawUrl)
    val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
    val safeFileName = buildSafePdfFileName(title, documentId)

    if (scheme == "http" || scheme == "https") {
      val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
      if (downloadManager != null) {
        try {
          val request = DownloadManager.Request(uri).apply {
            setTitle(title.take(80))
            setDescription(subtitle.take(120))
            setMimeType("application/pdf")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
              setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeFileName)
            } else {
              setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, safeFileName)
            }
          }
          val downloadId = downloadManager.enqueue(request)
          val destinationLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "Downloads/$safeFileName"
          } else {
            "App Downloads/$safeFileName"
          }
          Log.i(TAG, "DownloadManager queued doc=$documentId downloadId=$downloadId dest=$destinationLabel")
          return ResearchPdfDownloadResult.Started(
            downloadId = downloadId,
            fileName = safeFileName,
            destinationDescription = destinationLabel
          )
        } catch (e: Exception) {
          Log.w(TAG, "DownloadManager failed for doc=$documentId: ${e.message}", e)
          // Fall back to external browser/downloader intent if DownloadManager rejects the request
        }
      }

      return openPdfExternally(context, rawUrl).fold(
        onSuccess = {
          ResearchPdfDownloadResult.OpenedExternally(
            "Opened PDF link in your device browser or downloader."
          )
        },
        onFailure = { error ->
          Log.e(TAG, "External download fallback failed for doc=$documentId: ${error.message}", error)
          ResearchPdfDownloadResult.Failed(
            error.message ?: "Unable to start PDF download on this device."
          )
        }
      )
    }

    // Local content:// or file:// URI: copy to app Downloads directory after verifying %PDF- header
    return try {
      val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: File(context.cacheDir, "research_downloads").apply { mkdirs() }
      if (!downloadsDir.exists()) downloadsDir.mkdirs()
      val outFile = File(downloadsDir, safeFileName)
      context.contentResolver.openInputStream(uri)?.use { input ->
        copyVerifiedPdfStream(input, outFile)
      } ?: return ResearchPdfDownloadResult.Failed("Unable to open local PDF stream.")

      ResearchPdfDownloadResult.Started(
        downloadId = -1L,
        fileName = safeFileName,
        destinationDescription = outFile.name
      )
    } catch (e: Exception) {
      ResearchPdfDownloadResult.Failed(
        e.localizedMessage ?: "Failed to save local PDF copy."
      )
    }
  }

  /**
   * Opens a validated PDF URL or URI using an external PDF viewer or system browser.
   * Should ONLY be invoked when the user explicitly requests "Open Externally".
   */
  fun openPdfExternally(context: Context, url: String?): Result<Unit> {
    val trimmed = url?.trim()
    if (!isValidPdfUrl(trimmed) || trimmed == null) {
      Log.w(TAG, "openPdfExternally rejected invalid url='$url'")
      return Result.failure(IllegalArgumentException("PDF not available"))
    }

    Log.i(TAG, "User-triggered openPdfExternally url=$trimmed")
    val uri = Uri.parse(trimmed)
    val scheme = uri.scheme?.lowercase(Locale.US)
    val intent = Intent(Intent.ACTION_VIEW).apply {
      if (scheme == "content" || scheme == "file") {
        setDataAndType(uri, "application/pdf")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      } else {
        data = uri
      }
      if (context !is Activity) {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    }

    return try {
      context.startActivity(intent)
      Result.success(Unit)
    } catch (_: ActivityNotFoundException) {
      Log.w(TAG, "No external PDF viewer/browser available for url=$trimmed")
      Result.failure(
        IllegalStateException("No PDF reader or web browser is installed to open this document.")
      )
    } catch (e: Exception) {
      Log.e(TAG, "openPdfExternally failed for url=$trimmed: ${e.message}", e)
      Result.failure(
        IllegalStateException(e.localizedMessage ?: "Unable to open PDF externally.", e)
      )
    }
  }

  internal fun cacheFileFor(cacheDir: File, paperId: String, pdfUrl: String): File {
    val safeId = paperId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "paper" }
    val urlHash = sha256Short(pdfUrl.trim())
    return File(cacheDir, "${safeId}_${urlHash}.pdf")
  }

  private fun sha256Short(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    return digest.take(6).joinToString("") { "%02x".format(it) }
  }

  /**
   * Fetches and caches a verified PDF file for in-app rendering via Android's PdfRenderer.
   * Keyed by both [paperId] and [pdfUrl] hash so identical URLs reuse cache while edited URLs refresh cleanly.
   */
  suspend fun fetchPdfToCache(
    context: Context,
    paperId: String,
    pdfUrl: String?,
    client: OkHttpClient = defaultHttpClient
  ): Result<File> = withContext(Dispatchers.IO) {
    val trimmed = pdfUrl?.trim()
    if (!isValidPdfUrl(trimmed) || trimmed == null) {
      Log.w(TAG, "fetchPdfToCache validation rejected paper=$paperId url='$pdfUrl'")
      return@withContext Result.failure(IllegalArgumentException("PDF not available"))
    }

    val cacheDir = File(context.cacheDir, "research_pdfs").apply {
      if (!exists()) mkdirs()
    }
    val safeId = paperId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "paper" }
    val targetFile = cacheFileFor(cacheDir, paperId, trimmed)

    if (targetFile.exists() && targetFile.length() > 0L && hasValidPdfSignature(targetFile)) {
      Log.i(TAG, "fetchPdfToCache cache hit paper=$paperId file=${targetFile.name} bytes=${targetFile.length()}")
      return@withContext Result.success(targetFile)
    }

    val tempFile = File(cacheDir, "${targetFile.name}.${System.nanoTime()}.tmp")
    val uri = Uri.parse(trimmed)
    val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
    Log.i(TAG, "fetchPdfToCache fetching paper=$paperId scheme=$scheme url=$trimmed")

    return@withContext try {
      when (scheme) {
        "http", "https" -> {
          val request = Request.Builder()
            .url(trimmed)
            .header("Accept", "application/pdf,application/octet-stream;q=0.9,*/*;q=0.8")
            .header("User-Agent", "NursingLibrary-Android/1.0")
            .build()
          client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
              Log.w(TAG, "fetchPdfToCache HTTP error paper=$paperId code=${response.code} url=${response.request.url}")
              val message = when (response.code) {
                401, 403 ->
                  "Access to this PDF is restricted by the publisher (HTTP ${response.code}). If you have institutional access, use \"Open Externally\"."
                404, 410 ->
                  "The linked PDF file could not be found on the publisher server (HTTP ${response.code})."
                else ->
                  "Server returned HTTP ${response.code} while loading PDF. Tap Retry to try again."
              }
              throw PdfHttpException(response.code, message)
            }

            val contentType = response.header("Content-Type")?.lowercase(Locale.US).orEmpty()
            if (contentType.contains("text/html") || contentType.contains("application/xhtml+xml")) {
              Log.w(TAG, "fetchPdfToCache rejected HTML Content-Type='$contentType' paper=$paperId finalUrl=${response.request.url}")
              throw NonDirectPdfResponseException(
                "The paper URL points to a web page instead of a direct PDF file. Use \"Open Externally\" to view it in your browser."
              )
            }

            val body = response.body ?: throw IOException("Empty response received from PDF server.")
            body.byteStream().use { stream ->
              copyVerifiedPdfStream(stream, tempFile)
            }
          }
        }
        "file", "content" -> {
          context.contentResolver.openInputStream(uri)?.use { stream ->
            copyVerifiedPdfStream(stream, tempFile)
          } ?: throw IOException("Unable to open local PDF file.")
        }
        else -> throw IllegalArgumentException("Unsupported PDF URI scheme: $scheme")
      }

      // Clean up any older cached PDFs for this paperId with a different URL hash
      cacheDir.listFiles()?.forEach { existing ->
        if (existing != targetFile && existing != tempFile &&
          (existing.name == "$safeId.pdf" || (existing.name.startsWith("${safeId}_") && existing.name.endsWith(".pdf")))
        ) {
          existing.delete()
        }
      }

      if (targetFile.exists()) targetFile.delete()
      if (!tempFile.renameTo(targetFile)) {
        tempFile.copyTo(targetFile, overwrite = true)
        tempFile.delete()
      }
      Log.i(TAG, "fetchPdfToCache cached paper=$paperId file=${targetFile.name} bytes=${targetFile.length()}")
      Result.success(targetFile)
    } catch (ce: CancellationException) {
      tempFile.delete()
      throw ce
    } catch (e: SocketTimeoutException) {
      tempFile.delete()
      Log.w(TAG, "fetchPdfToCache timeout paper=$paperId: ${e.message}")
      Result.failure(
        IOException("Connection timed out while downloading the PDF. Check your internet connection and tap Retry.", e)
      )
    } catch (e: UnknownHostException) {
      tempFile.delete()
      Log.w(TAG, "fetchPdfToCache unknown host paper=$paperId: ${e.message}")
      Result.failure(
        IOException("Unable to reach the PDF server. Check your internet connection and tap Retry.", e)
      )
    } catch (e: Exception) {
      tempFile.delete()
      Log.e(TAG, "fetchPdfToCache failed paper=$paperId: ${e.message}", e)
      Result.failure(e)
    }
  }

  suspend fun openPdfDocument(file: File): Result<PdfPageDocument> = withContext(Dispatchers.IO) {
    runCatching {
      val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
      try {
        val renderer = PdfRenderer(fd)
        Log.i(TAG, "PdfRenderer opened file=${file.name} pages=${renderer.pageCount}")
        AndroidPdfPageDocument(fd, renderer)
      } catch (t: Throwable) {
        Log.e(TAG, "PdfRenderer failed opening file=${file.name}: ${t.message}", t)
        try { fd.close() } catch (_: Exception) {}
        throw t
      }
    }
  }

  private fun isVerifiedPdfHeader(headerBytes: ByteArray, length: Int): Boolean {
    if (length < PDF_MAGIC_PREFIX.length) return false
    val rawHeader = String(headerBytes, 0, length, Charsets.ISO_8859_1)
    val trimmedHeader = rawHeader.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    if (trimmedHeader.startsWith(PDF_MAGIC_PREFIX)) return true

    val lowerTrimmed = trimmedHeader.lowercase(Locale.US)
    if (lowerTrimmed.startsWith("<!doctype") ||
      lowerTrimmed.startsWith("<html") ||
      lowerTrimmed.startsWith("<head") ||
      lowerTrimmed.startsWith("<body") ||
      lowerTrimmed.startsWith("<?xml")
    ) {
      return false
    }
    return rawHeader.indexOf(PDF_MAGIC_PREFIX) in 0 until HEADER_INSPECTION_BYTES
  }

  private fun copyVerifiedPdfStream(
    input: java.io.InputStream,
    destination: File
  ) {
    val headerBuf = ByteArray(HEADER_INSPECTION_BYTES)
    var headerCount = 0
    while (headerCount < headerBuf.size) {
      val read = input.read(headerBuf, headerCount, headerBuf.size - headerCount)
      if (read <= 0) break
      headerCount += read
    }

    if (headerCount == 0) {
      throw IOException("Downloaded PDF stream was empty.")
    }

    if (!isVerifiedPdfHeader(headerBuf, headerCount)) {
      throw NonDirectPdfResponseException(
        "The paper URL points to a web page or unsupported file instead of a direct PDF document. Use \"Open Externally\" to view it in your browser."
      )
    }

    var totalBytes = headerCount.toLong()
    val buffer = ByteArray(8192)
    FileOutputStream(destination).use { out ->
      out.write(headerBuf, 0, headerCount)
      while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        totalBytes += read
        if (totalBytes > MAX_PDF_DOWNLOAD_BYTES) {
          throw IOException("PDF exceeds the 50 MB maximum size limit.")
        }
        out.write(buffer, 0, read)
      }
    }
  }

  private fun hasValidPdfSignature(file: File): Boolean {
    return try {
      file.inputStream().use { stream ->
        val headerBuf = ByteArray(HEADER_INSPECTION_BYTES)
        var headerCount = 0
        while (headerCount < headerBuf.size) {
          val read = stream.read(headerBuf, headerCount, headerBuf.size - headerCount)
          if (read <= 0) break
          headerCount += read
        }
        isVerifiedPdfHeader(headerBuf, headerCount)
      }
    } catch (_: Exception) {
      false
    }
  }
}
