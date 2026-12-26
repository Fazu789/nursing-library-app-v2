package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.example.data.model.Book
import com.example.data.model.OfflineDocumentType
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Download lifecycle state for a single book PDF.
 */
enum class BookDownloadStatus {
  NOT_DOWNLOADED,
  DOWNLOADING,
  DOWNLOADED,
  FAILED,
  CANCELLED
}

/**
 * UI-observable progress and status snapshot for a book download.
 */
data class BookDownloadState(
  val bookId: String,
  val status: BookDownloadStatus = BookDownloadStatus.NOT_DOWNLOADED,
  val downloadedBytes: Long = 0L,
  val totalBytes: Long = -1L,
  val progress: Float = 0f,
  val errorMessage: String? = null,
  val localFilePath: String? = null,
  val hasExistingOfflineCopy: Boolean = false
) {
  /**
   * Percentage `0..100` when [totalBytes] is known (> 0), or `null` when total size is unknown.
   */
  val progressPercent: Int?
    get() = if (totalBytes > 0L) {
      ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
    } else {
      null
    }
}

/**
 * Persisted metadata for an offline downloaded book stored inside app-private filesDir.
 * Allows opening and managing downloaded books completely offline without Firebase.
 */
data class DownloadedBookRecord(
  val bookId: String,
  val title: String,
  val author: String,
  val categoryId: String,
  val categoryName: String,
  val semesters: List<Int>,
  val filePath: String,
  val fileSizeBytes: Long,
  val downloadedAtMillis: Long,
  val sourceUrl: String? = null,
  val driveFileId: String? = null,
  val sourceType: BookSourceType = BookSourceType.CATALOG,
  val language: String = "English",
  val documentType: OfflineDocumentType = OfflineDocumentType.BOOK,
  val documentId: String = bookId,
  val subtitleMeta: String? = null
) {
  fun toOfflineBook(): Book {
    val directUrl = when {
      sourceType == BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank() ->
        GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
      !sourceUrl.isNullOrBlank() -> sourceUrl
      else -> null
    }
    return Book(
      id = bookId,
      title = title,
      author = author,
      edition = subtitleMeta?.takeIf { it.isNotBlank() } ?: "Offline PDF",
      categoryId = categoryId,
      categoryName = categoryName,
      publisher = "Nursing Library Offline",
      year = "Offline",
      pages = 0,
      isbn = driveFileId?.take(12) ?: documentId,
      description = "Downloaded for offline reading inside Nursing Library.",
      semesters = if (documentType == OfflineDocumentType.BOOK) semesters.ifEmpty { listOf(1) } else semesters,
      isPdfReady = true,
      pdfUrl = directUrl,
      sourceType = sourceType,
      sourceUrl = sourceUrl,
      driveFileId = driveFileId,
      fileFormat = "PDF",
      language = language,
      fileSize = BookDownloadManager.formatFileSize(fileSizeBytes),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED
    )
  }

  fun toOfflineResearchPaper(): ResearchPaper {
    val directUrl = when {
      sourceType == BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank() ->
        GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
      !sourceUrl.isNullOrBlank() -> sourceUrl
      else -> null
    }
    return ResearchPaper(
      id = documentId,
      title = title,
      authors = author,
      publicationYear = 2025,
      subject = categoryName,
      journal = subtitleMeta?.takeIf { it.isNotBlank() } ?: "Offline Research Paper",
      abstractText = "Downloaded for offline reading inside Nursing Library.",
      pdfUrl = directUrl,
      status = ResearchPaperStatus.PUBLISHED,
      sourceType = sourceType,
      sourceUrl = sourceUrl,
      driveFileId = driveFileId,
      language = language,
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED
    )
  }

  fun toOfflineSyllabusEntry(): SyllabusEntry {
    val directUrl = when {
      sourceType == BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank() ->
        GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
      !sourceUrl.isNullOrBlank() -> sourceUrl
      else -> null
    }
    val inferredProgramme = when {
      categoryId.contains("msc", ignoreCase = true) -> SyllabusProgrammeType.MSC
      categoryId.contains("np", ignoreCase = true) -> SyllabusProgrammeType.NP
      else -> SyllabusProgrammeType.BSC
    }
    return SyllabusEntry(
      id = documentId,
      programme = inferredProgramme,
      semester = semesters.firstOrNull(),
      semesters = semesters,
      title = title,
      description = "Downloaded for offline reading inside Nursing Library.",
      pdfUrl = directUrl,
      status = SyllabusStatus.PUBLISHED,
      course = categoryName,
      university = subtitleMeta?.takeIf { it.isNotBlank() } ?: author,
      subject = categoryName,
      language = language,
      sourceType = sourceType,
      sourceUrl = sourceUrl,
      driveFileId = driveFileId,
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED
    )
  }

  fun toOfflineCompetitiveBook(): CompetitiveBook {
    val directUrl = when {
      sourceType == BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank() ->
        GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId)
      !sourceUrl.isNullOrBlank() -> sourceUrl
      else -> ""
    }
    return CompetitiveBook(
      id = documentId,
      title = title,
      author = author,
      edition = subtitleMeta?.takeIf { it.isNotBlank() } ?: "Offline PDF",
      publisher = "Nursing Library Offline",
      description = "Downloaded for offline reading inside Nursing Library.",
      coverImageUrl = null,
      driveUrl = directUrl,
      driveFileId = driveFileId,
      examCategoryIds = listOf(categoryId).filter { it.isNotBlank() },
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.PUBLISHED,
      isPublishedFlag = true,
      createdAtMillis = downloadedAtMillis,
      updatedAtMillis = downloadedAtMillis
    )
  }
}

sealed class OfflineFileCheck {
  data class Valid(val file: File) : OfflineFileCheck()
  object Missing : OfflineFileCheck()
  data class Corrupted(val reason: String) : OfflineFileCheck()
}

sealed class BookPdfLoadResult {
  data class Ready(val file: File, val isOfflineCopy: Boolean) : BookPdfLoadResult()
  data class Unavailable(val message: String, val isGoogleDriveRestriction: Boolean = false) : BookPdfLoadResult()
}

/**
 * App-private PDF Download Manager & Offline Library Index for Nursing Library.
 *
 * Phase 3 Hardening:
 * - Bounded-memory 64 KB streaming to app-private temp files (supports 50–200 MB PDFs safely).
 * - Duplicate/simultaneous download prevention per bookId.
 * - Low-storage pre-flight & ENOSPC detection with clean temp-file cleanup.
 * - Incomplete stream detection (`Content-Length` mismatch + `%PDF-` header + `%%EOF` trailer).
 * - Preserves any existing valid offline copy if a replacement download fails or is cancelled.
 * - Atomic commit journal (`{safeId}.pending.json`) + atomic `downloads_index.json` rename
 *   so interruptions between saving the PDF file and updating the index recover on next launch.
 * - Disk reconciliation + live `totalOfflineStorageBytes` tracking while preserving last-read pages.
 * - Bounded transient HTTP retries (429 / 5xx) honoring `Retry-After` headers.
 */
object BookDownloadManager {

  private const val TAG = "BookDownloadManager"
  private const val OFFLINE_DIR_NAME = "offline_books"
  private const val ONLINE_CACHE_DIR_NAME = "book_pdf_cache"
  private const val INDEX_FILE_NAME = "downloads_index.json"
  private const val INDEX_TMP_FILE_NAME = "downloads_index.json.tmp"
  private const val READER_PREFS_NAME = "nursing_offline_reader_prefs"
  private const val PENDING_JOURNAL_SUFFIX = ".pending.json"
  private const val PART_FILE_SUFFIX = ".part"
  private const val PART_META_SUFFIX = ".part.meta"
  private const val MAX_ONLINE_CACHE_BYTES = 100L * 1024L * 1024L // 100 MB cap
  private const val MAX_ONLINE_CACHE_FILES = 25
  private const val STREAM_BUFFER_BYTES = 64 * 1024 // 64 KB bounded streaming buffer
  private const val PROGRESS_EMIT_STEP_BYTES = 128L * 1024L // Emit UI progress every 128 KB
  private const val DEFAULT_MIN_FREE_HEADROOM_BYTES = 16L * 1024L * 1024L // 16 MB safety margin
  private const val DEFAULT_READ_TIMEOUT_SECONDS = 120L // Generous timeout for 100–500 MB+ streams

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val activeJobs = ConcurrentHashMap<String, Job>()
  private val activeDownloadLocks = ConcurrentHashMap.newKeySet<String>()
  private val activeReaderCacheLocks = ConcurrentHashMap.newKeySet<String>()
  private val indexLock = Any()

  @Volatile
  private var appContext: Context? = null

  @Volatile
  private var readerPrefs: SharedPreferences? = null

  @Volatile
  var httpClientOverride: OkHttpClient? = null

  @Volatile
  var availableSpaceProvider: (File) -> Long = { dir -> dir.usableSpace }

  @Volatile
  var minStorageHeadroomBytes: Long = DEFAULT_MIN_FREE_HEADROOM_BYTES

  @Volatile
  var retryDelayProvider: suspend (Long) -> Unit = { delay(it) }

  private val defaultHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(DEFAULT_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val _downloadStates = MutableStateFlow<Map<String, BookDownloadState>>(emptyMap())
  val downloadStates: StateFlow<Map<String, BookDownloadState>> = _downloadStates.asStateFlow()

  private val _downloadedBooks = MutableStateFlow<List<DownloadedBookRecord>>(emptyList())
  val downloadedBooks: StateFlow<List<DownloadedBookRecord>> = _downloadedBooks.asStateFlow()

  private val _totalOfflineStorageBytes = MutableStateFlow(0L)
  val totalOfflineStorageBytes: StateFlow<Long> = _totalOfflineStorageBytes.asStateFlow()

  fun init(context: Context) {
    val appCtx = context.applicationContext
    appContext = appCtx
    readerPrefs = appCtx.getSharedPreferences(READER_PREFS_NAME, Context.MODE_PRIVATE)
    reconcileOfflineStorage(appCtx)
  }

  private fun ensureInitialized(context: Context): Context {
    val appCtx = context.applicationContext
    if (appContext == null || readerPrefs == null) {
      init(appCtx)
    }
    return appCtx
  }

  fun getOfflineBooksDir(context: Context): File {
    val dir = File(context.applicationContext.filesDir, OFFLINE_DIR_NAME)
    if (!dir.exists()) dir.mkdirs()
    return dir
  }

  fun getOnlineCacheDir(context: Context): File {
    val dir = File(context.applicationContext.cacheDir, ONLINE_CACHE_DIR_NAME)
    if (!dir.exists()) dir.mkdirs()
    return dir
  }

  /**
   * Produces a globally isolated storage/progress key per `(documentType, documentId)`.
   * Books keep their unprefixed `documentId` for 100% backward compatibility with existing
   * offline files, `downloads_index.json`, and last-read page preferences.
   */
  fun storageKey(documentType: OfflineDocumentType, documentId: String): String {
    val cleanId = documentId.trim()
    return if (documentType == OfflineDocumentType.BOOK) {
      cleanId
    } else if (cleanId.startsWith(documentType.keyPrefix)) {
      cleanId
    } else {
      "${documentType.keyPrefix}$cleanId"
    }
  }

  fun getOfflinePdfFile(context: Context, bookId: String): File {
    return File(getOfflineBooksDir(context), "${sanitizeId(bookId)}.pdf")
  }

  fun getOfflinePdfFile(context: Context, documentType: OfflineDocumentType, documentId: String): File {
    return getOfflinePdfFile(context, storageKey(documentType, documentId))
  }

  internal fun getPendingJournalFile(context: Context, bookId: String): File {
    return File(getOfflineBooksDir(context), "${sanitizeId(bookId)}$PENDING_JOURNAL_SUFFIX")
  }

  internal fun getPartialFile(context: Context, bookId: String): File {
    return File(getOfflineBooksDir(context), "${sanitizeId(bookId)}$PART_FILE_SUFFIX")
  }

  internal fun getPartialMetaFile(context: Context, bookId: String): File {
    return File(getOfflineBooksDir(context), "${sanitizeId(bookId)}$PART_META_SUFFIX")
  }

  private fun getIndexFile(context: Context): File {
    return File(getOfflineBooksDir(context), INDEX_FILE_NAME)
  }

  /**
   * Reloads persisted offline records and reconciles them against disk (used on startup and tests).
   */
  fun reloadPersistedDownloads(context: Context) {
    reconcileOfflineStorage(context)
  }

  /**
   * Reconciles `downloads_index.json` against actual files on disk:
   * 1. Cleans up orphaned incomplete `*.tmp` and `*.bak` files (for non-active downloads).
   * 2. Recovers any interrupted commit journal (`*.pending.json`) whose `.pdf` file on disk
   *    already passed full PDF validation (`%PDF-` + `%%EOF`), publishing it cleanly to the index.
   * 3. Syncs actual file sizes from disk and flags missing/corrupted files cleanly.
   * 4. Recomputes [totalOfflineStorageBytes] while preserving all saved last-read pages.
   */
  fun reconcileOfflineStorage(context: Context) {
    val appCtx = context.applicationContext
    appContext = appCtx
    readerPrefs = appCtx.getSharedPreferences(READER_PREFS_NAME, Context.MODE_PRIVATE)
    val offlineDir = getOfflineBooksDir(appCtx)
    val cacheDir = getOnlineCacheDir(appCtx)

    // 1. Clean up stale incomplete temp/backup files when no download is currently active for them
    cleanupStaleTempFiles(offlineDir, skipActiveLocks = true)
    cleanupStaleTempFiles(cacheDir, skipActiveLocks = false)

    // 2. Recover interrupted file-saved-before-index-updated commits via *.pending.json journals
    val reconciled = synchronized(indexLock) {
      var records = readIndexLocked(appCtx).toMutableList()
      var indexDirty = false

      val journalFiles = offlineDir.listFiles { f -> f.isFile && f.name.endsWith(PENDING_JOURNAL_SUFFIX) }
        .orEmpty()
      for (journal in journalFiles) {
        val pendingRec = readSingleRecordFromFile(journal)
        if (pendingRec != null) {
          val pdfFile = File(pendingRec.filePath)
          if (GoogleDriveLinkHelper.hasCompleteValidPdfFile(pdfFile)) {
            val recovered = pendingRec.copy(fileSizeBytes = pdfFile.length())
            records.removeAll { it.bookId == recovered.bookId }
            records.add(0, recovered)
            indexDirty = true
            Log.i(TAG, "Recovered interrupted offline commit for bookId=${recovered.bookId}")
          } else {
            // Interrupted before PDF completed; clean up partial artifact if unindexed
            if (records.none { it.bookId == pendingRec.bookId } && pdfFile.exists()) {
              pdfFile.delete()
            }
          }
        }
        journal.delete()
      }

      // 3. Enforce read-only policy: remove any legacy RESEARCH_PAPER entries from offline Download Manager
      val legacyResearchRecords = records.filter { it.documentType == OfflineDocumentType.RESEARCH_PAPER }
      if (legacyResearchRecords.isNotEmpty()) {
        legacyResearchRecords.forEach { legacy ->
          try {
            val legacyFile = File(legacy.filePath)
            if (legacyFile.exists()) legacyFile.delete()
            val legacyJournal = getPendingJournalFile(appCtx, legacy.bookId)
            if (legacyJournal.exists()) legacyJournal.delete()
          } catch (_: Exception) {}
        }
        records.removeAll { it.documentType == OfflineDocumentType.RESEARCH_PAPER }
        indexDirty = true
      }

      // 4. Reconcile recorded sizes with actual disk sizes
      val updatedRecords = records.map { rec ->
        val file = File(rec.filePath)
        if (GoogleDriveLinkHelper.hasCompleteValidPdfFile(file)) {
          val actualSize = file.length()
          if (actualSize != rec.fileSizeBytes) {
            indexDirty = true
            rec.copy(fileSizeBytes = actualSize)
          } else {
            rec
          }
        } else {
          rec
        }
      }

      if (indexDirty) {
        writeIndexAtomicLocked(appCtx, updatedRecords)
      }
      updatedRecords
    }

    _downloadedBooks.value = reconciled

    // Preserve active in-progress states while rebuilding persisted states
    val existingStates = _downloadStates.value
    val rebuiltStates = mutableMapOf<String, BookDownloadState>()
    var totalValidBytes = 0L

    reconciled.forEach { rec ->
      val activeState = existingStates[rec.bookId]
      if (activeState?.status == BookDownloadStatus.DOWNLOADING && activeDownloadLocks.contains(rec.bookId)) {
        rebuiltStates[rec.bookId] = activeState
        val f = File(rec.filePath)
        if (GoogleDriveLinkHelper.hasCompleteValidPdfFile(f)) {
          totalValidBytes += f.length()
        }
        return@forEach
      }

      val file = File(rec.filePath)
      val valid = GoogleDriveLinkHelper.hasCompleteValidPdfFile(file)
      if (valid) {
        val len = file.length()
        totalValidBytes += len
        rebuiltStates[rec.bookId] = BookDownloadState(
          bookId = rec.bookId,
          status = BookDownloadStatus.DOWNLOADED,
          downloadedBytes = len,
          totalBytes = len,
          progress = 1f,
          localFilePath = file.absolutePath,
          hasExistingOfflineCopy = true
        )
      } else {
        rebuiltStates[rec.bookId] = BookDownloadState(
          bookId = rec.bookId,
          status = BookDownloadStatus.FAILED,
          errorMessage = if (!file.exists()) {
            "Offline PDF file is missing. Tap Re-download to restore it."
          } else {
            "Offline PDF file is corrupted or incomplete. Tap Re-download to restore it."
          },
          localFilePath = null,
          hasExistingOfflineCopy = false
        )
      }
    }

    // Keep any currently downloading states for brand-new books not yet indexed
    existingStates.forEach { (id, state) ->
      if (!rebuiltStates.containsKey(id) && state.status == BookDownloadStatus.DOWNLOADING && activeDownloadLocks.contains(id)) {
        rebuiltStates[id] = state
      }
    }

    _downloadStates.value = rebuiltStates
    _totalOfflineStorageBytes.value = totalValidBytes
  }

  /**
   * Checks whether a book has a verified, readable offline PDF file on disk.
   */
  fun checkOfflineFile(context: Context, bookId: String): OfflineFileCheck {
    val appCtx = ensureInitialized(context)
    val record = _downloadedBooks.value.find { it.bookId == bookId }
    val file = if (record != null) File(record.filePath) else getOfflinePdfFile(appCtx, bookId)
    if (!file.exists()) {
      return OfflineFileCheck.Missing
    }
    if (!GoogleDriveLinkHelper.hasCompleteValidPdfFile(file)) {
      return OfflineFileCheck.Corrupted("The offline PDF file is corrupted or incomplete.")
    }
    return OfflineFileCheck.Valid(file)
  }

  fun checkOfflineFile(
    context: Context,
    documentType: OfflineDocumentType,
    documentId: String
  ): OfflineFileCheck = checkOfflineFile(context, storageKey(documentType, documentId))

  fun isBookDownloadedAndValid(context: Context, bookId: String): Boolean {
    return checkOfflineFile(context, bookId) is OfflineFileCheck.Valid
  }

  fun isDocumentDownloadedAndValid(
    context: Context,
    documentType: OfflineDocumentType,
    documentId: String
  ): Boolean = isBookDownloadedAndValid(context, storageKey(documentType, documentId))

  fun isDownloadInProgress(bookId: String): Boolean {
    return activeJobs[bookId]?.isActive == true || activeDownloadLocks.contains(bookId)
  }

  fun isDownloadInProgress(documentType: OfflineDocumentType, documentId: String): Boolean =
    isDownloadInProgress(storageKey(documentType, documentId))

  /**
   * Starts an asynchronous, cancellable in-app PDF download for [book].
   * Prevents simultaneous duplicate downloads of the SAME [book.id] while allowing
   * independent downloads of different books concurrently.
   */
  fun startDownload(
    context: Context,
    book: Book,
    coroutineScope: CoroutineScope = scope,
    client: OkHttpClient? = null,
    documentType: OfflineDocumentType = OfflineDocumentType.BOOK,
    originalDocumentId: String = book.id,
    subtitleMeta: String? = null
  ): Job {
    val appCtx = ensureInitialized(context)
    val existingJob = activeJobs[book.id]
    if (existingJob != null && existingJob.isActive) {
      Log.d(TAG, "Ignoring duplicate startDownload request for active key=${book.id}")
      return existingJob
    }

    val job = coroutineScope.launch(Dispatchers.IO) {
      downloadBookSuspend(
        context = appCtx,
        book = book,
        client = client,
        documentType = documentType,
        originalDocumentId = originalDocumentId,
        subtitleMeta = subtitleMeta
      )
    }
    val previous = activeJobs.putIfAbsent(book.id, job)
    if (previous != null && previous.isActive) {
      job.cancel()
      return previous
    }
    activeJobs[book.id] = job
    job.invokeOnCompletion {
      activeJobs.remove(book.id, job)
    }
    return job
  }

  fun startResearchPaperDownload(
    context: Context,
    paper: com.example.data.model.ResearchPaper,
    coroutineScope: CoroutineScope = scope,
    client: OkHttpClient? = null
  ): Job {
    Log.i(TAG, "Blocked offline download for read-only research paper id=${paper.id}")
    return Job().apply { complete() }
  }

  fun startSyllabusDownload(
    context: Context,
    entry: com.example.data.model.SyllabusEntry,
    coroutineScope: CoroutineScope = scope,
    client: OkHttpClient? = null
  ): Job {
    val subtitle = listOfNotNull(
      entry.effectiveCourseLabel.takeIf { it.isNotBlank() },
      entry.university.takeIf { it.isNotBlank() },
      entry.periodLabel.takeIf { it.isNotBlank() }
    ).joinToString(" • ")
    return startDownload(
      context = context,
      book = entry.toReaderBook(),
      coroutineScope = coroutineScope,
      client = client,
      documentType = OfflineDocumentType.SYLLABUS,
      originalDocumentId = entry.id,
      subtitleMeta = subtitle
    )
  }

  fun startCompetitiveBookDownload(
    context: Context,
    book: CompetitiveBook,
    categories: List<CompetitiveExamCategory> = CompetitiveBooksCatalog.defaultCategories,
    coroutineScope: CoroutineScope = scope,
    client: OkHttpClient? = null
  ): Job {
    val subtitle = listOfNotNull(
      book.edition.trim().takeIf { it.isNotEmpty() },
      book.publisher.trim().takeIf { it.isNotEmpty() }
    ).joinToString(" • ")
    return startDownload(
      context = context,
      book = book.toReaderBook(categories),
      coroutineScope = coroutineScope,
      client = client,
      documentType = OfflineDocumentType.COMPETITIVE_BOOK,
      originalDocumentId = book.id,
      subtitleMeta = subtitle.ifBlank { null }
    )
  }

  /**
   * Cancels an active download for [bookId] cleanly.
   * Preserves any existing usable offline copy if this was a replacement attempt.
   */
  fun cancelDownload(bookId: String) {
    activeJobs.remove(bookId)?.cancel()
    appContext?.let { ctx ->
      if (!activeDownloadLocks.contains(bookId)) {
        deletePartialArtifacts(getPartialFile(ctx, bookId), getPartialMetaFile(ctx, bookId))
      }
    }
    val existingValidPath = appContext?.let { ctx ->
      (checkOfflineFile(ctx, bookId) as? OfflineFileCheck.Valid)?.file?.absolutePath
    }
    _downloadStates.update { map ->
      map + (
        bookId to BookDownloadState(
          bookId = bookId,
          status = BookDownloadStatus.CANCELLED,
          errorMessage = if (existingValidPath != null) {
            "Replacement download cancelled. Your existing offline copy is still available."
          } else {
            "Download cancelled."
          },
          localFilePath = existingValidPath,
          hasExistingOfflineCopy = existingValidPath != null
        )
      )
    }
  }

  /**
   * Deletes an offline downloaded book from disk and removes it from `My Downloads`.
   * Recomputes total offline storage immediately, keeps the book in the online catalog,
   * and preserves the user's last-read page preference.
   */
  fun deleteDownload(context: Context, bookId: String) {
    val appCtx = ensureInitialized(context)
    activeJobs.remove(bookId)?.cancel()

    val record = _downloadedBooks.value.find { it.bookId == bookId }
    val targetFile = if (record != null) File(record.filePath) else getOfflinePdfFile(appCtx, bookId)
    val journalFile = getPendingJournalFile(appCtx, bookId)
    val partFile = getPartialFile(appCtx, bookId)
    val partMetaFile = getPartialMetaFile(appCtx, bookId)
    try {
      if (targetFile.exists()) targetFile.delete()
      if (journalFile.exists()) journalFile.delete()
      deletePartialArtifacts(partFile, partMetaFile)
    } catch (e: Exception) {
      Log.w(TAG, "Failed deleting offline PDF file for $bookId: ${e.message}")
    }

    synchronized(indexLock) {
      val updated = readIndexLocked(appCtx).filterNot { it.bookId == bookId }
      writeIndexAtomicLocked(appCtx, updated)
      _downloadedBooks.value = updated
      recomputeTotalStorageLocked(updated)
    }

    _downloadStates.update { map ->
      map + (bookId to BookDownloadState(bookId = bookId, status = BookDownloadStatus.NOT_DOWNLOADED))
    }
  }

  fun cancelDownload(documentType: OfflineDocumentType, documentId: String) {
    cancelDownload(storageKey(documentType, documentId))
  }

  fun deleteDownload(context: Context, documentType: OfflineDocumentType, documentId: String) {
    deleteDownload(context, storageKey(documentType, documentId))
  }

  suspend fun downloadResearchPaperSuspend(
    context: Context,
    paper: com.example.data.model.ResearchPaper,
    client: OkHttpClient? = null,
    maxTransientRetries: Int = GoogleDriveLinkHelper.DEFAULT_MAX_TRANSIENT_RETRIES
  ): Result<DownloadedBookRecord> {
    Log.i(TAG, "Blocked suspend offline download for read-only research paper id=${paper.id}")
    return Result.failure(
      UnsupportedOperationException("Research papers are read-only in-app and cannot be downloaded for offline storage.")
    )
  }

  suspend fun downloadSyllabusSuspend(
    context: Context,
    entry: com.example.data.model.SyllabusEntry,
    client: OkHttpClient? = null,
    maxTransientRetries: Int = GoogleDriveLinkHelper.DEFAULT_MAX_TRANSIENT_RETRIES
  ): Result<DownloadedBookRecord> {
    val subtitle = listOfNotNull(
      entry.effectiveCourseLabel.takeIf { it.isNotBlank() },
      entry.university.takeIf { it.isNotBlank() },
      entry.periodLabel.takeIf { it.isNotBlank() }
    ).joinToString(" • ")
    return downloadBookSuspend(
      context = context,
      book = entry.toReaderBook(),
      client = client,
      maxTransientRetries = maxTransientRetries,
      documentType = OfflineDocumentType.SYLLABUS,
      originalDocumentId = entry.id,
      subtitleMeta = subtitle
    )
  }

  suspend fun downloadCompetitiveBookSuspend(
    context: Context,
    book: CompetitiveBook,
    categories: List<CompetitiveExamCategory> = CompetitiveBooksCatalog.defaultCategories,
    client: OkHttpClient? = null,
    maxTransientRetries: Int = GoogleDriveLinkHelper.DEFAULT_MAX_TRANSIENT_RETRIES
  ): Result<DownloadedBookRecord> {
    val subtitle = listOfNotNull(
      book.edition.trim().takeIf { it.isNotEmpty() },
      book.publisher.trim().takeIf { it.isNotEmpty() }
    ).joinToString(" • ")
    return downloadBookSuspend(
      context = context,
      book = book.toReaderBook(categories),
      client = client,
      maxTransientRetries = maxTransientRetries,
      documentType = OfflineDocumentType.COMPETITIVE_BOOK,
      originalDocumentId = book.id,
      subtitleMeta = subtitle.ifBlank { null }
    )
  }

  /**
   * Streams a supported PDF document (50–200 MB safe) into an app-private temporary file with
   * bounded memory (64 KB buffer), validates `%PDF-` + `%%EOF` and byte completeness,
   * and atomically commits both the file and `downloads_index.json` with crash recovery.
   */
  suspend fun downloadBookSuspend(
    context: Context,
    book: Book,
    client: OkHttpClient? = null,
    maxTransientRetries: Int = GoogleDriveLinkHelper.DEFAULT_MAX_TRANSIENT_RETRIES,
    documentType: OfflineDocumentType = OfflineDocumentType.BOOK,
    originalDocumentId: String = book.id,
    subtitleMeta: String? = null
  ): Result<DownloadedBookRecord> = withContext(Dispatchers.IO) {
    if (documentType == OfflineDocumentType.RESEARCH_PAPER) {
      return@withContext Result.failure(
        UnsupportedOperationException("Research papers are read-only in-app and cannot be downloaded for offline storage.")
      )
    }
    val appCtx = ensureInitialized(context)

    // Prevent simultaneous downloads of the same book even on direct suspend calls
    if (!activeDownloadLocks.add(book.id)) {
      return@withContext Result.failure(
        IllegalStateException("A download for \"${book.title}\" is already in progress.")
      )
    }

    val existingValidFile = (checkOfflineFile(appCtx, book.id) as? OfflineFileCheck.Valid)?.file
    val hasExistingCopy = existingValidFile != null

    val offlineDir = getOfflineBooksDir(appCtx)
    val safeId = sanitizeId(book.id)
    val targetFile = File(offlineDir, "$safeId.pdf")
    val journalFile = getPendingJournalFile(appCtx, book.id)
    val partFile = getPartialFile(appCtx, book.id)
    val partMetaFile = getPartialMetaFile(appCtx, book.id)
    var deletePartOnFinally = false

    try {
      val downloadUrl = book.resolvedPdfAccessUrl
      if (downloadUrl.isNullOrBlank()) {
        val msg = "No downloadable PDF link is configured for this book."
        markFailed(book.id, msg, existingValidFile)
        return@withContext Result.failure(IllegalStateException(msg))
      }

      // Pre-flight low-storage check before starting network stream
      val freeBeforeStart = availableSpaceProvider(offlineDir)
      if (freeBeforeStart < minStorageHeadroomBytes) {
        val msg = buildLowStorageMessage(requiredBytes = null, availableBytes = freeBeforeStart)
        markFailed(book.id, msg, existingValidFile)
        return@withContext Result.failure(LowStorageException(msg))
      }

      val activeClient = client ?: httpClientOverride ?: defaultHttpClient
      val boundedRetries = maxTransientRetries.coerceIn(0, 3)
      val isDriveSource = book.sourceType == BookSourceType.GOOGLE_DRIVE ||
        GoogleDriveLinkHelper.isAllowedDriveUrl(downloadUrl)
      var attempt = 0
      var rangeResetDone = false

      // Check for an existing valid partial download to resume cleanly via HTTP Range
      var existingMeta = readPartialMeta(partMetaFile)
      if (existingMeta != null && (existingMeta.url != downloadUrl || !hasUsableResumeValidator(existingMeta))) {
        deletePartialArtifacts(partFile, partMetaFile)
        existingMeta = null
      }
      if (partFile.exists() && !GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile)) {
        deletePartialArtifacts(partFile, partMetaFile)
        existingMeta = null
      }
      if (partFile.exists() && existingMeta != null && existingMeta.totalBytes > 0L && partFile.length() > existingMeta.totalBytes) {
        deletePartialArtifacts(partFile, partMetaFile)
        existingMeta = null
      }

      val initialResumeOffset = if (partFile.exists() && existingMeta != null) partFile.length() else 0L
      val initialTotalBytes = existingMeta?.totalBytes ?: -1L
      _downloadStates.update {
        it + (
          book.id to BookDownloadState(
            bookId = book.id,
            status = BookDownloadStatus.DOWNLOADING,
            downloadedBytes = initialResumeOffset,
            totalBytes = initialTotalBytes,
            progress = if (initialTotalBytes > 0L) {
              (initialResumeOffset.toFloat() / initialTotalBytes.toFloat()).coerceIn(0f, 0.99f)
            } else {
              0f
            },
            localFilePath = existingValidFile?.absolutePath,
            hasExistingOfflineCopy = hasExistingCopy
          )
        )
      }

      while (attempt <= boundedRetries) {
        currentCoroutineContext().ensureActive()

        val rawMeta = readPartialMeta(partMetaFile)?.takeIf { it.url == downloadUrl }
        val activeMeta = if (rawMeta != null && hasUsableResumeValidator(rawMeta)) {
          rawMeta
        } else {
          if (partFile.exists() || partMetaFile.exists()) {
            deletePartialArtifacts(partFile, partMetaFile)
          }
          null
        }
        val resumeOffset = if (partFile.exists() && activeMeta != null && GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile)) {
          partFile.length()
        } else {
          0L
        }
        val rangeHeader = if (resumeOffset > 0L) "bytes=$resumeOffset-" else null
        val ifRangeHeader = if (resumeOffset > 0L) {
          activeMeta?.etag?.takeIf { it.isNotBlank() } ?: activeMeta?.lastModified?.takeIf { it.isNotBlank() }
        } else {
          null
        }

        var retryWaitMs: Long? = null
        var restartFromZeroImmediately = false
        var lastErrorMsg: String? = null

        try {
          val execution = GoogleDriveLinkHelper.executeWithDriveConfirmationHandling(
            client = activeClient,
            initialUrl = downloadUrl,
            fallbackFileId = book.driveFileId,
            rangeHeader = rangeHeader,
            ifRangeHeader = ifRangeHeader,
            acceptEncodingIdentity = true,
            isGoogleDriveSource = isDriveSource,
            maxConfirmationHops = GoogleDriveLinkHelper.MAX_CONFIRMATION_HOPS
          )

          execution.response.use { response ->
            val code = response.code
            val contentType = response.header("Content-Type")
            val retryAfterHeader = response.header("Retry-After")
            val finalUrl = response.request.url.toString()
            val body = response.body

            // Server rejected our Range offset (e.g., remote file changed or shrunk) -> clean restart once
            if (code == 416 && resumeOffset > 0L && !rangeResetDone) {
              rangeResetDone = true
              deletePartialArtifacts(partFile, partMetaFile)
              restartFromZeroImmediately = true
              return@use
            }

            if (!response.isSuccessful || body == null) {
              val (errBytes, errLen) = GoogleDriveLinkHelper.readBoundedBytes(body?.byteStream(), 4096)
              val sample = if (errLen > 0) String(errBytes, 0, errLen, Charsets.UTF_8) else ""

              if (GoogleDriveLinkHelper.isTransientHttpCode(code) && attempt < boundedRetries) {
                retryWaitMs = GoogleDriveLinkHelper.computeBoundedRetryDelayMs(attempt, retryAfterHeader)
                lastErrorMsg = buildDownloadErrorMessage(book, code, contentType, finalUrl, sample)
              } else {
                val isPermanentFailure = code == 401 || code == 403 || code == 404 || code == 410 ||
                  (!GoogleDriveLinkHelper.isTransientHttpCode(code) && !execution.requiresConfirmation)
                if (isPermanentFailure) {
                  deletePartialArtifacts(partFile, partMetaFile)
                }
                val errMsg = if (!execution.confirmationBlockedReason.isNullOrBlank()) {
                  execution.confirmationBlockedReason
                } else {
                  buildDownloadErrorMessage(book, code, contentType, finalUrl, sample)
                }
                markFailed(book.id, errMsg, existingValidFile)
                return@withContext Result.failure(IllegalStateException(errMsg))
              }
            } else {
              val isResumed206 = code == 206 && resumeOffset > 0L
              var appendMode = false
              var startOffset = 0L
              val exactTotalBytes: Long

              if (isResumed206) {
                val validation = validateResumed206Response(
                  resumeOffset = resumeOffset,
                  activeMeta = activeMeta,
                  contentRangeHeader = response.header("Content-Range"),
                  responseContentLength = body.contentLength(),
                  responseEtag = response.header("ETag"),
                  responseLastModified = response.header("Last-Modified")
                )
                if (validation is ResumeValidationResult.Conflict) {
                  deletePartialArtifacts(partFile, partMetaFile)
                  if (!rangeResetDone) {
                    rangeResetDone = true
                    restartFromZeroImmediately = true
                    return@use
                  }
                  val msg = "Unable to safely resume download (${validation.reason}). Tap Retry."
                  markFailed(book.id, msg, existingValidFile)
                  return@withContext Result.failure(IOException(msg))
                }
                appendMode = true
                startOffset = resumeOffset
                exactTotalBytes = (validation as ResumeValidationResult.Valid).exactTotalBytes
              } else {
                // HTTP 200 OK (or fresh download): start cleanly from byte 0
                if (resumeOffset > 0L) {
                  deletePartialArtifacts(partFile, partMetaFile)
                }
                appendMode = false
                startOffset = 0L
                exactTotalBytes = body.contentLength()
              }

              val displayTotalBytes = if (exactTotalBytes > 0L) {
                exactTotalBytes
              } else {
                execution.confirmationSizeHintBytes ?: -1L
              }

              // Verify sufficient remaining storage once expected size is known (safe for 100–500 MB+ PDFs)
              val requiredRemainingBytes = if (exactTotalBytes > 0L) {
                (exactTotalBytes - startOffset).coerceAtLeast(0L)
              } else {
                -1L
              }
              if (requiredRemainingBytes > 0L) {
                val freeNow = availableSpaceProvider(offlineDir)
                val requiredWithBuffer = requiredRemainingBytes + (minStorageHeadroomBytes / 2L)
                if (freeNow < requiredWithBuffer) {
                  deletePartialArtifacts(partFile, partMetaFile)
                  val msg = buildLowStorageMessage(requiredBytes = requiredRemainingBytes, availableBytes = freeNow)
                  markFailed(book.id, msg, existingValidFile)
                  return@withContext Result.failure(LowStorageException(msg))
                }
              }

              val etagHeader = response.header("ETag")
              val lastModifiedHeader = response.header("Last-Modified")
              val headerProbe = ByteArray(2048)
              var headerProbeLen = 0
              var headerChecked = appendMode // Offset 0 on disk already passed %PDF- validation
              var metaPersisted = appendMode
              var downloaded = startOffset
              var lastEmitBytes = startOffset

              if (appendMode) {
                writePartialMeta(
                  partMetaFile,
                  PartialDownloadMeta(
                    url = downloadUrl,
                    totalBytes = exactTotalBytes,
                    etag = etagHeader ?: activeMeta?.etag,
                    lastModified = lastModifiedHeader ?: activeMeta?.lastModified
                  )
                )
              }

              body.byteStream().use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                  val buffer = ByteArray(STREAM_BUFFER_BYTES)
                  while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break

                    if (!headerChecked && headerProbeLen < headerProbe.size) {
                      val copyLen = minOf(read, headerProbe.size - headerProbeLen)
                      System.arraycopy(buffer, 0, headerProbe, headerProbeLen, copyLen)
                      headerProbeLen += copyLen
                    }

                    if (!headerChecked && headerProbeLen >= 16) {
                      headerChecked = true
                      if (!GoogleDriveLinkHelper.hasPdfMagicHeader(headerProbe, headerProbeLen)) {
                        val sample = String(headerProbe, 0, headerProbeLen, Charsets.UTF_8)
                        val errMsg = if (!execution.confirmationBlockedReason.isNullOrBlank()) {
                          execution.confirmationBlockedReason
                        } else {
                          buildDownloadErrorMessage(book, code, contentType, finalUrl, sample)
                        }
                        throw InvalidPdfResponseException(errMsg)
                      }
                      if (!metaPersisted) {
                        metaPersisted = true
                        writePartialMeta(
                          partMetaFile,
                          PartialDownloadMeta(
                            url = downloadUrl,
                            totalBytes = exactTotalBytes,
                            etag = etagHeader,
                            lastModified = lastModifiedHeader
                          )
                        )
                      }
                    }

                    output.write(buffer, 0, read)
                    downloaded += read

                    if (downloaded - lastEmitBytes >= PROGRESS_EMIT_STEP_BYTES || (displayTotalBytes > 0L && downloaded == displayTotalBytes)) {
                      lastEmitBytes = downloaded
                      val progress = if (displayTotalBytes > 0L) {
                        (downloaded.toFloat() / displayTotalBytes.toFloat()).coerceIn(0f, 0.99f)
                      } else {
                        0f
                      }
                      _downloadStates.update {
                        it + (
                          book.id to BookDownloadState(
                            bookId = book.id,
                            status = BookDownloadStatus.DOWNLOADING,
                            downloadedBytes = downloaded,
                            totalBytes = displayTotalBytes,
                            progress = progress,
                            localFilePath = existingValidFile?.absolutePath,
                            hasExistingOfflineCopy = hasExistingCopy
                          )
                        )
                      }
                    }
                  }
                  output.flush()
                }
              }

              // Handle small valid PDFs shorter than 16 bytes header check threshold
              if (!headerChecked) {
                if (headerProbeLen >= 5 && GoogleDriveLinkHelper.hasPdfMagicHeader(headerProbe, headerProbeLen)) {
                  headerChecked = true
                } else {
                  val sample = String(headerProbe, 0, headerProbeLen, Charsets.UTF_8)
                  val errMsg = if (!execution.confirmationBlockedReason.isNullOrBlank()) {
                    execution.confirmationBlockedReason
                  } else {
                    buildDownloadErrorMessage(book, code, contentType, finalUrl, sample)
                  }
                  deletePartialArtifacts(partFile, partMetaFile)
                  markFailed(book.id, errMsg, existingValidFile)
                  return@withContext Result.failure(IllegalStateException(errMsg))
                }
              }

              // Detect truncated / incomplete responses when exact Content-Length / Content-Range is known
              if (exactTotalBytes > 0L && downloaded != exactTotalBytes) {
                val updatedMeta = PartialDownloadMeta(
                  url = downloadUrl,
                  totalBytes = exactTotalBytes,
                  etag = etagHeader ?: activeMeta?.etag,
                  lastModified = lastModifiedHeader ?: activeMeta?.lastModified
                )
                if (downloaded < exactTotalBytes &&
                  hasUsableResumeValidator(updatedMeta) &&
                  GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile)
                ) {
                  // Keep .part + .part.meta only when safe validators exist so retry resumes seamlessly
                  writePartialMeta(partMetaFile, updatedMeta)
                  val msg = "Download was interrupted before finishing (${formatFileSize(downloaded)} of ${formatFileSize(exactTotalBytes)} received). Tap Retry to resume."
                  lastErrorMsg = msg
                  if (attempt < boundedRetries) {
                    retryWaitMs = GoogleDriveLinkHelper.computeBoundedRetryDelayMs(attempt)
                    return@use
                  }
                  markFailed(book.id, msg, existingValidFile)
                  return@withContext Result.failure(IOException(msg))
                } else {
                  deletePartialArtifacts(partFile, partMetaFile)
                  val msg = "Download was interrupted before finishing (${formatFileSize(downloaded)} of ${formatFileSize(exactTotalBytes)} received). Tap Retry."
                  markFailed(book.id, msg, existingValidFile)
                  return@withContext Result.failure(IOException(msg))
                }
              }

              // Full PDF integrity validation (%PDF- header + %%EOF trailer) before touching existing copy
              if (downloaded < 10L || !GoogleDriveLinkHelper.hasCompleteValidPdfFile(partFile)) {
                val sample = String(headerProbe, 0, headerProbeLen, Charsets.UTF_8)
                val errMsg = if (GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile)) {
                  "Downloaded PDF is incomplete or corrupted (missing PDF end marker). Tap Retry."
                } else {
                  buildDownloadErrorMessage(book, code, contentType, finalUrl, sample)
                }
                deletePartialArtifacts(partFile, partMetaFile)
                markFailed(book.id, errMsg, existingValidFile)
                return@withContext Result.failure(IllegalStateException(errMsg))
              }

              // Commit sequence with crash-recovery journal and existing-copy backup preservation
              val finalSize = partFile.length()
              val record = DownloadedBookRecord(
                bookId = book.id,
                title = book.title,
                author = book.author,
                categoryId = book.categoryId,
                categoryName = book.categoryName,
                semesters = book.semesters,
                filePath = targetFile.absolutePath,
                fileSizeBytes = finalSize,
                downloadedAtMillis = System.currentTimeMillis(),
                sourceUrl = book.sourceUrl ?: book.pdfUrl,
                driveFileId = book.driveFileId,
                sourceType = book.sourceType,
                language = book.language,
                documentType = documentType,
                documentId = originalDocumentId,
                subtitleMeta = subtitleMeta
              )
              writeSingleRecordAtomic(journalFile, record)

              val promoRes = promoteValidatedPdfAtomically(
                source = partFile,
                destination = targetFile
              )
              if (promoRes.isFailure) {
                deletePartialArtifacts(partFile, partMetaFile)
                journalFile.delete()
                throw promoRes.exceptionOrNull() ?: IOException("Failed to promote verified PDF into offline storage.")
              }
              partMetaFile.delete()

              synchronized(indexLock) {
                val existing = readIndexLocked(appCtx).filterNot { it.bookId == book.id }
                val updated = listOf(record) + existing
                writeIndexAtomicLocked(appCtx, updated)
                _downloadedBooks.value = updated
                recomputeTotalStorageLocked(updated)
              }
              journalFile.delete()

              _downloadStates.update {
                it + (
                  book.id to BookDownloadState(
                    bookId = book.id,
                    status = BookDownloadStatus.DOWNLOADED,
                    downloadedBytes = finalSize,
                    totalBytes = finalSize,
                    progress = 1f,
                    localFilePath = targetFile.absolutePath,
                    hasExistingOfflineCopy = true
                  )
                )
              }

              return@withContext Result.success(record)
            }
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (lse: LowStorageException) {
          throw lse
        } catch (ipe: InvalidPdfResponseException) {
          throw ipe
        } catch (e: Exception) {
          if (GoogleDriveLinkHelper.isLowStorageException(e)) {
            throw LowStorageException(buildLowStorageMessage(requiredBytes = null, availableBytes = null))
          }
          val msg = if (e is java.net.SocketTimeoutException) {
            "Download timed out while streaming PDF (${e.localizedMessage ?: "network timeout"}). Tap Retry to resume."
          } else {
            "Download failed: ${e.localizedMessage ?: "Network interrupted. Tap Retry to resume."}"
          }
          lastErrorMsg = msg
          val hasResumablePart = partFile.exists() &&
            partFile.length() > 0L &&
            GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile)
          val shouldRetryException = (e is java.net.SocketTimeoutException || hasResumablePart) &&
            GoogleDriveLinkHelper.isTransientNetworkException(e)
          if (shouldRetryException && attempt < boundedRetries) {
            retryWaitMs = GoogleDriveLinkHelper.computeBoundedRetryDelayMs(attempt)
          } else {
            markFailed(book.id, msg, existingValidFile)
            return@withContext Result.failure(e)
          }
        }

        if (restartFromZeroImmediately) {
          continue
        }
        if (retryWaitMs != null && attempt < boundedRetries) {
          attempt += 1
          retryDelayProvider(retryWaitMs!!)
        } else {
          val finalMsg = lastErrorMsg ?: "Download failed after retries. Please tap Retry."
          markFailed(book.id, finalMsg, existingValidFile)
          return@withContext Result.failure(IllegalStateException(finalMsg))
        }
      }
      val fallbackMsg = "Download failed after retries. Please tap Retry."
      markFailed(book.id, fallbackMsg, existingValidFile)
      Result.failure<DownloadedBookRecord>(IllegalStateException(fallbackMsg))
    } catch (ce: CancellationException) {
      deletePartOnFinally = true
      deletePartialArtifacts(partFile, partMetaFile)
      _downloadStates.update {
        it + (
          book.id to BookDownloadState(
            bookId = book.id,
            status = BookDownloadStatus.CANCELLED,
            errorMessage = if (hasExistingCopy) {
              "Replacement download cancelled. Your existing offline copy is still available."
            } else {
              "Download cancelled."
            },
            localFilePath = existingValidFile?.absolutePath,
            hasExistingOfflineCopy = hasExistingCopy
          )
        )
      }
      throw ce
    } catch (e: LowStorageException) {
      deletePartOnFinally = true
      deletePartialArtifacts(partFile, partMetaFile)
      markFailed(book.id, e.message ?: buildLowStorageMessage(null, null), existingValidFile)
      Result.failure<DownloadedBookRecord>(e)
    } catch (e: InvalidPdfResponseException) {
      deletePartOnFinally = true
      deletePartialArtifacts(partFile, partMetaFile)
      markFailed(book.id, e.message ?: GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE, existingValidFile)
      Result.failure<DownloadedBookRecord>(e)
    } catch (e: Exception) {
      if (GoogleDriveLinkHelper.isLowStorageException(e)) {
        deletePartOnFinally = true
        deletePartialArtifacts(partFile, partMetaFile)
      }
      val msg = when {
        GoogleDriveLinkHelper.isLowStorageException(e) -> buildLowStorageMessage(requiredBytes = null, availableBytes = null)
        e is java.net.SocketTimeoutException -> "Download timed out while streaming PDF (${e.localizedMessage ?: "network timeout"}). Tap Retry to resume."
        else -> "Download failed: ${e.localizedMessage ?: "Network interrupted. Tap Retry."}"
      }
      markFailed(book.id, msg, existingValidFile)
      Result.failure<DownloadedBookRecord>(e)
    } finally {
      if (deletePartOnFinally) {
        deletePartialArtifacts(partFile, partMetaFile)
      }
      activeDownloadLocks.remove(book.id)
    }
  }

  /**
   * Resolves a verified local PDF file for the in-app [PdfReaderScreen].
   *
   * Resolution order:
   * 1. Permanent offline download (`filesDir/offline_books`) — works 100% offline / Airplane Mode.
   * 2. Temporary online cache (`cacheDir/book_pdf_cache`) — strictly separate from offline downloads.
   * 3. Live HTTPS fetch into temporary online cache with bounded transient retries, `Retry-After`
   *    respect, low-storage protection, and strict `%PDF-` + `%%EOF` verification.
   */
  suspend fun fetchBookPdfForReading(
    context: Context,
    book: Book,
    client: OkHttpClient? = null,
    maxTransientRetries: Int = GoogleDriveLinkHelper.DEFAULT_MAX_TRANSIENT_RETRIES,
    allowOfflineCopy: Boolean = true
  ): BookPdfLoadResult = withContext(Dispatchers.IO) {
    val appCtx = ensureInitialized(context)

    // 1. Prefer verified permanent offline download when allowed (Books & Syllabus)
    if (allowOfflineCopy) {
      when (val offlineCheck = checkOfflineFile(appCtx, book.id)) {
        is OfflineFileCheck.Valid -> {
          return@withContext BookPdfLoadResult.Ready(offlineCheck.file, isOfflineCopy = true)
        }
        is OfflineFileCheck.Corrupted -> {
          if (book.resolvedPdfAccessUrl.isNullOrBlank()) {
            return@withContext BookPdfLoadResult.Unavailable(
              message = "${offlineCheck.reason} Delete and re-download the book when online.",
              isGoogleDriveRestriction = false
            )
          }
        }
        OfflineFileCheck.Missing -> Unit
      }
    }

    val accessUrl = book.resolvedPdfAccessUrl
    if (accessUrl.isNullOrBlank()) {
      return@withContext BookPdfLoadResult.Unavailable(
        message = if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
          GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE
        } else {
          "No valid PDF link is available for this document."
        },
        isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE
      )
    }

    // Support verified local file:// or content:// URIs for bundled/local test PDFs
    if (accessUrl.startsWith("file://", ignoreCase = true) || accessUrl.startsWith("content://", ignoreCase = true)) {
      val localResult = ResearchPdfHelper.fetchPdfToCache(appCtx, sanitizeId(book.id), accessUrl)
      return@withContext localResult.fold(
        onSuccess = { BookPdfLoadResult.Ready(it, isOfflineCopy = false) },
        onFailure = { err ->
          BookPdfLoadResult.Unavailable(
            message = err.message ?: "Unable to read local PDF document.",
            isGoogleDriveRestriction = false
          )
        }
      )
    }

    // 2. Check temporary online reading cache (distinct from permanent offline_books)
    val cacheDir = getOnlineCacheDir(appCtx)
    val safeId = sanitizeId(book.id)
    val urlHash = accessUrl.hashCode().toUInt().toString(16)
    val cacheFile = File(cacheDir, "${safeId}_$urlHash.pdf")
    if (GoogleDriveLinkHelper.hasCompleteValidPdfFile(cacheFile)) {
      cacheFile.setLastModified(System.currentTimeMillis())
      return@withContext BookPdfLoadResult.Ready(cacheFile, isOfflineCopy = false)
    }

    // Pre-flight storage check for temporary cache
    val freeCacheSpace = availableSpaceProvider(cacheDir)
    if (freeCacheSpace < minStorageHeadroomBytes) {
      return@withContext BookPdfLoadResult.Unavailable(
        message = buildLowStorageMessage(requiredBytes = null, availableBytes = freeCacheSpace),
        isGoogleDriveRestriction = false
      )
    }

    // 3. Fetch online into temporary cache file with Drive confirmation handling, safe Range resume, retries & strict PDF checks
    val activeClient = client ?: httpClientOverride ?: defaultHttpClient
    val boundedRetries = maxTransientRetries.coerceIn(0, 3)
    val isDriveSource = book.sourceType == BookSourceType.GOOGLE_DRIVE ||
      GoogleDriveLinkHelper.isAllowedDriveUrl(accessUrl)
    val partFile = File(cacheDir, "${safeId}_$urlHash$PART_FILE_SUFFIX")
    val partMetaFile = File(cacheDir, "${safeId}_$urlHash$PART_META_SUFFIX")
    val cacheLockKey = "${safeId}_$urlHash"
    val acquiredResumableLock = activeReaderCacheLocks.add(cacheLockKey)
    var attempt = 0
    var rangeResetDone = false
    var tempFile: File? = null

    try {
      if (acquiredResumableLock) {
        var existingMeta = readPartialMeta(partMetaFile)?.takeIf {
          it.url == accessUrl && hasUsableResumeValidator(it)
        }
        if (partFile.exists() && (existingMeta == null || !GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile))) {
          deletePartialArtifacts(partFile, partMetaFile)
          existingMeta = null
        }
        if (partFile.exists() && existingMeta != null && existingMeta.totalBytes > 0L && partFile.length() > existingMeta.totalBytes) {
          deletePartialArtifacts(partFile, partMetaFile)
          existingMeta = null
        }
        if (existingMeta == null && partMetaFile.exists()) {
          deletePartialArtifacts(partFile, partMetaFile)
        }
      }

      while (attempt <= boundedRetries) {
        currentCoroutineContext().ensureActive()
        val activeWorkFile = if (acquiredResumableLock) {
          partFile
        } else {
          File(cacheDir, "${safeId}_${System.nanoTime()}.tmp").also { tempFile = it }
        }

        val activeMeta = if (acquiredResumableLock) {
          val rawMeta = readPartialMeta(partMetaFile)?.takeIf { it.url == accessUrl }
          if (rawMeta != null && hasUsableResumeValidator(rawMeta)) {
            rawMeta
          } else {
            if (partFile.exists() || partMetaFile.exists()) {
              deletePartialArtifacts(partFile, partMetaFile)
            }
            null
          }
        } else {
          null
        }
        val resumeOffset = if (acquiredResumableLock &&
          partFile.exists() &&
          activeMeta != null &&
          GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile)
        ) {
          partFile.length()
        } else {
          0L
        }
        val rangeHeader = if (resumeOffset > 0L) "bytes=$resumeOffset-" else null
        val ifRangeHeader = if (resumeOffset > 0L) {
          activeMeta?.etag?.takeIf { it.isNotBlank() } ?: activeMeta?.lastModified?.takeIf { it.isNotBlank() }
        } else {
          null
        }

        var retryWaitMs: Long? = null
        var restartFromZeroImmediately = false

        try {
          val execution = GoogleDriveLinkHelper.executeWithDriveConfirmationHandling(
            client = activeClient,
            initialUrl = accessUrl,
            fallbackFileId = book.driveFileId,
            rangeHeader = rangeHeader,
            ifRangeHeader = ifRangeHeader,
            acceptEncodingIdentity = true,
            isGoogleDriveSource = isDriveSource,
            maxConfirmationHops = GoogleDriveLinkHelper.MAX_CONFIRMATION_HOPS
          )

          execution.response.use { response ->
            val code = response.code
            val contentType = response.header("Content-Type")
            val retryAfterHeader = response.header("Retry-After")
            val finalUrl = response.request.url.toString()
            val body = response.body

            // Server rejected our Range offset (e.g., remote file changed or shrunk) -> clean restart once
            if (code == 416 && acquiredResumableLock && resumeOffset > 0L && !rangeResetDone) {
              rangeResetDone = true
              deletePartialArtifacts(partFile, partMetaFile)
              restartFromZeroImmediately = true
              return@use
            }

            if (!response.isSuccessful || body == null) {
              val (errBytes, errLen) = GoogleDriveLinkHelper.readBoundedBytes(body?.byteStream(), 4096)
              val sample = if (errLen > 0) String(errBytes, 0, errLen, Charsets.UTF_8) else ""
              if (!acquiredResumableLock) {
                tempFile?.delete()
              }

              if (GoogleDriveLinkHelper.isTransientHttpCode(code) && attempt < boundedRetries) {
                retryWaitMs = GoogleDriveLinkHelper.computeBoundedRetryDelayMs(attempt, retryAfterHeader)
              } else {
                val isPermanentFailure = code == 401 || code == 403 || code == 404 || code == 410 ||
                  (!GoogleDriveLinkHelper.isTransientHttpCode(code) && !execution.requiresConfirmation)
                if (acquiredResumableLock && isPermanentFailure) {
                  deletePartialArtifacts(partFile, partMetaFile)
                }
                return@withContext BookPdfLoadResult.Unavailable(
                  message = if (!execution.confirmationBlockedReason.isNullOrBlank()) {
                    execution.confirmationBlockedReason
                  } else {
                    buildReaderErrorMessage(book, code, contentType, finalUrl, sample)
                  },
                  isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE
                )
              }
            } else {
              val isResumed206 = acquiredResumableLock && code == 206 && resumeOffset > 0L
              val appendMode: Boolean
              val startOffset: Long
              val exactTotalBytes: Long

              if (isResumed206) {
                val validation = validateResumed206Response(
                  resumeOffset = resumeOffset,
                  activeMeta = activeMeta,
                  contentRangeHeader = response.header("Content-Range"),
                  responseContentLength = body.contentLength(),
                  responseEtag = response.header("ETag"),
                  responseLastModified = response.header("Last-Modified")
                )
                if (validation is ResumeValidationResult.Conflict) {
                  deletePartialArtifacts(partFile, partMetaFile)
                  if (!rangeResetDone) {
                    rangeResetDone = true
                    restartFromZeroImmediately = true
                    return@use
                  }
                  return@withContext BookPdfLoadResult.Unavailable(
                    message = "Unable to safely resume PDF (${validation.reason}). Tap Retry.",
                    isGoogleDriveRestriction = false
                  )
                }
                appendMode = true
                startOffset = resumeOffset
                exactTotalBytes = (validation as ResumeValidationResult.Valid).exactTotalBytes
              } else {
                if (acquiredResumableLock && resumeOffset > 0L) {
                  deletePartialArtifacts(partFile, partMetaFile)
                }
                appendMode = false
                startOffset = 0L
                exactTotalBytes = body.contentLength()
              }

              val requiredRemainingBytes = if (exactTotalBytes > 0L) {
                (exactTotalBytes - startOffset).coerceAtLeast(0L)
              } else {
                -1L
              }
              if (requiredRemainingBytes > 0L) {
                val freeNow = availableSpaceProvider(cacheDir)
                if (freeNow < requiredRemainingBytes + (minStorageHeadroomBytes / 2L)) {
                  if (acquiredResumableLock) {
                    deletePartialArtifacts(partFile, partMetaFile)
                  } else {
                    tempFile?.delete()
                  }
                  return@withContext BookPdfLoadResult.Unavailable(
                    message = buildLowStorageMessage(requiredRemainingBytes, freeNow),
                    isGoogleDriveRestriction = false
                  )
                }
              }

              val etagHeader = response.header("ETag")
              val lastModifiedHeader = response.header("Last-Modified")
              val headerProbe = ByteArray(2048)
              var headerProbeLen = 0
              var headerChecked = appendMode
              var metaPersisted = appendMode
              var downloaded = startOffset

              if (acquiredResumableLock && appendMode) {
                writePartialMeta(
                  partMetaFile,
                  PartialDownloadMeta(
                    url = accessUrl,
                    totalBytes = exactTotalBytes,
                    etag = etagHeader ?: activeMeta?.etag,
                    lastModified = lastModifiedHeader ?: activeMeta?.lastModified
                  )
                )
              }

              body.byteStream().use { input ->
                FileOutputStream(activeWorkFile, appendMode).use { output ->
                  val buffer = ByteArray(STREAM_BUFFER_BYTES)
                  while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (!headerChecked && headerProbeLen < headerProbe.size) {
                      val copyLen = minOf(read, headerProbe.size - headerProbeLen)
                      System.arraycopy(buffer, 0, headerProbe, headerProbeLen, copyLen)
                      headerProbeLen += copyLen
                    }
                    if (!headerChecked && headerProbeLen >= 16) {
                      headerChecked = true
                      if (!GoogleDriveLinkHelper.hasPdfMagicHeader(headerProbe, headerProbeLen)) {
                        val sample = String(headerProbe, 0, headerProbeLen, Charsets.UTF_8)
                        val msg = if (!execution.confirmationBlockedReason.isNullOrBlank()) {
                          execution.confirmationBlockedReason
                        } else {
                          buildReaderErrorMessage(book, code, contentType, finalUrl, sample)
                        }
                        throw InvalidPdfResponseException(msg)
                      }
                      if (acquiredResumableLock && !metaPersisted) {
                        metaPersisted = true
                        writePartialMeta(
                          partMetaFile,
                          PartialDownloadMeta(
                            url = accessUrl,
                            totalBytes = exactTotalBytes,
                            etag = etagHeader,
                            lastModified = lastModifiedHeader
                          )
                        )
                      }
                    }
                    output.write(buffer, 0, read)
                    downloaded += read
                  }
                  output.flush()
                }
              }

              if (!headerChecked) {
                if (headerProbeLen >= 5 && GoogleDriveLinkHelper.hasPdfMagicHeader(headerProbe, headerProbeLen)) {
                  headerChecked = true
                } else {
                  val sample = String(headerProbe, 0, headerProbeLen, Charsets.UTF_8)
                  val msg = if (!execution.confirmationBlockedReason.isNullOrBlank()) {
                    execution.confirmationBlockedReason
                  } else {
                    buildReaderErrorMessage(book, code, contentType, finalUrl, sample)
                  }
                  if (acquiredResumableLock) {
                    deletePartialArtifacts(partFile, partMetaFile)
                  } else {
                    tempFile?.delete()
                  }
                  return@withContext BookPdfLoadResult.Unavailable(
                    message = msg,
                    isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE
                  )
                }
              }

              if (exactTotalBytes > 0L && downloaded != exactTotalBytes) {
                val updatedMeta = PartialDownloadMeta(
                  url = accessUrl,
                  totalBytes = exactTotalBytes,
                  etag = etagHeader ?: activeMeta?.etag,
                  lastModified = lastModifiedHeader ?: activeMeta?.lastModified
                )
                val isIncompletePdf = downloaded < exactTotalBytes &&
                  GoogleDriveLinkHelper.hasValidPdfFileSignature(activeWorkFile)
                if (acquiredResumableLock && isIncompletePdf && hasUsableResumeValidator(updatedMeta)) {
                  writePartialMeta(partMetaFile, updatedMeta)
                  if (attempt < boundedRetries) {
                    retryWaitMs = GoogleDriveLinkHelper.computeBoundedRetryDelayMs(attempt)
                    return@use
                  }
                  return@withContext BookPdfLoadResult.Unavailable(
                    message = "PDF stream was interrupted before completion (${formatFileSize(downloaded)} of ${formatFileSize(exactTotalBytes)} received). Check your connection and tap Retry to resume.",
                    isGoogleDriveRestriction = false
                  )
                }
                if (acquiredResumableLock) {
                  deletePartialArtifacts(partFile, partMetaFile)
                } else {
                  tempFile?.delete()
                }
                return@withContext BookPdfLoadResult.Unavailable(
                  message = if (isIncompletePdf) {
                    "PDF stream was interrupted before completion. Check your connection and tap Retry."
                  } else {
                    "PDF stream was incomplete or mismatched expected size. Tap Retry."
                  },
                  isGoogleDriveRestriction = false
                )
              }

              if (!GoogleDriveLinkHelper.hasCompleteValidPdfFile(activeWorkFile)) {
                val sample = String(headerProbe, 0, headerProbeLen, Charsets.UTF_8)
                val isIncompletePdf = GoogleDriveLinkHelper.hasValidPdfFileSignature(activeWorkFile)
                if (acquiredResumableLock) {
                  deletePartialArtifacts(partFile, partMetaFile)
                } else {
                  tempFile?.delete()
                }
                return@withContext BookPdfLoadResult.Unavailable(
                  message = if (isIncompletePdf) {
                    "PDF stream was interrupted before completion. Check your connection and tap Retry."
                  } else if (!execution.confirmationBlockedReason.isNullOrBlank()) {
                    execution.confirmationBlockedReason
                  } else {
                    buildReaderErrorMessage(book, code, contentType, finalUrl, sample)
                  },
                  isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE && !isIncompletePdf
                )
              }

              val promoRes = promoteValidatedPdfAtomically(
                source = activeWorkFile,
                destination = cacheFile
              )
              if (promoRes.isFailure) {
                if (acquiredResumableLock) {
                  deletePartialArtifacts(partFile, partMetaFile)
                } else {
                  tempFile?.delete()
                }
                return@withContext BookPdfLoadResult.Unavailable(
                  message = promoRes.exceptionOrNull()?.message
                    ?: "Unable to safely cache PDF. Check available storage and tap Retry.",
                  isGoogleDriveRestriction = false
                )
              }
              if (acquiredResumableLock) {
                partMetaFile.delete()
              } else {
                tempFile = null
              }
              evictOnlineCacheIfNeeded(cacheDir, keepFile = cacheFile)
              return@withContext BookPdfLoadResult.Ready(cacheFile, isOfflineCopy = false)
            }
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: InvalidPdfResponseException) {
          throw e
        } catch (e: Exception) {
          if (GoogleDriveLinkHelper.isLowStorageException(e)) {
            if (acquiredResumableLock) {
              deletePartialArtifacts(partFile, partMetaFile)
            } else {
              tempFile?.delete()
            }
            return@withContext BookPdfLoadResult.Unavailable(
              message = buildLowStorageMessage(null, null),
              isGoogleDriveRestriction = false
            )
          }
          val isTransient = GoogleDriveLinkHelper.isTransientNetworkException(e)
          val hasValidPartial = acquiredResumableLock &&
            GoogleDriveLinkHelper.hasValidPdfFileSignature(partFile) &&
            partMetaFile.exists()
          if (!acquiredResumableLock) {
            tempFile?.delete()
          } else if (!isTransient && !hasValidPartial) {
            deletePartialArtifacts(partFile, partMetaFile)
          }
          if (isTransient && attempt < boundedRetries) {
            retryWaitMs = GoogleDriveLinkHelper.computeBoundedRetryDelayMs(attempt)
          } else {
            return@withContext BookPdfLoadResult.Unavailable(
              message = when {
                hasValidPartial -> "PDF stream was interrupted before completion. Check your connection and tap Retry to resume."
                book.sourceType == BookSourceType.GOOGLE_DRIVE -> GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE
                else -> "Unable to load PDF: ${e.localizedMessage ?: "Check your internet connection and tap Retry."}"
              },
              isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE && !hasValidPartial
            )
          }
        }

        if (restartFromZeroImmediately) {
          continue
        }

        if (retryWaitMs != null && attempt < boundedRetries) {
          attempt += 1
          retryDelayProvider(retryWaitMs!!)
        } else {
          break
        }
      }
      BookPdfLoadResult.Unavailable(
        message = if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
          GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE
        } else {
          "Unable to load PDF after retries. Tap Retry to try again."
        },
        isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE
      )
    } catch (ce: CancellationException) {
      if (acquiredResumableLock) {
        deletePartialArtifacts(partFile, partMetaFile)
      } else {
        tempFile?.delete()
      }
      throw ce
    } catch (e: InvalidPdfResponseException) {
      if (acquiredResumableLock) {
        deletePartialArtifacts(partFile, partMetaFile)
      } else {
        tempFile?.delete()
      }
      BookPdfLoadResult.Unavailable(
        message = e.message ?: GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE,
        isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE
      )
    } catch (e: Exception) {
      if (acquiredResumableLock) {
        deletePartialArtifacts(partFile, partMetaFile)
      } else {
        tempFile?.delete()
      }
      BookPdfLoadResult.Unavailable(
        message = when {
          GoogleDriveLinkHelper.isLowStorageException(e) -> buildLowStorageMessage(null, null)
          book.sourceType == BookSourceType.GOOGLE_DRIVE -> GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE
          else -> "Unable to load PDF: ${e.localizedMessage ?: "Check your internet connection and tap Retry."}"
        },
        isGoogleDriveRestriction = book.sourceType == BookSourceType.GOOGLE_DRIVE && !GoogleDriveLinkHelper.isLowStorageException(e)
      )
    } finally {
      tempFile?.let { if (it.exists()) it.delete() }
      if (acquiredResumableLock) {
        activeReaderCacheLocks.remove(cacheLockKey)
      }
    }
  }

  suspend fun fetchResearchPaperPdfForReading(
    context: Context,
    paper: com.example.data.model.ResearchPaper,
    client: OkHttpClient? = null,
    maxTransientRetries: Int = GoogleDriveLinkHelper.DEFAULT_MAX_TRANSIENT_RETRIES
  ): BookPdfLoadResult = fetchBookPdfForReading(
    context = context,
    book = paper.toReaderBook(),
    client = client,
    maxTransientRetries = maxTransientRetries,
    allowOfflineCopy = false
  )

  suspend fun fetchSyllabusPdfForReading(
    context: Context,
    entry: com.example.data.model.SyllabusEntry,
    client: OkHttpClient? = null,
    maxTransientRetries: Int = GoogleDriveLinkHelper.DEFAULT_MAX_TRANSIENT_RETRIES
  ): BookPdfLoadResult = fetchBookPdfForReading(context, entry.toReaderBook(), client, maxTransientRetries)

  /**
   * Saves the last-read page locally so Continue Reading & page restoration work offline
   * across app restarts without requiring Firebase.
   */
  fun saveLastReadPage(bookId: String, page: Int, totalPages: Int) {
    val prefs = readerPrefs ?: return
    val safeId = sanitizeId(bookId)
    val clampedPage = page.coerceAtLeast(1)
    prefs.edit()
      .putInt("last_read_page_$safeId", clampedPage)
      .putInt("total_pages_$safeId", totalPages.coerceAtLeast(1))
      .putLong("last_read_at_$safeId", System.currentTimeMillis())
      .apply()
  }

  fun saveLastReadPage(
    documentType: OfflineDocumentType,
    documentId: String,
    page: Int,
    totalPages: Int
  ) = saveLastReadPage(storageKey(documentType, documentId), page, totalPages)

  /**
   * Saves both the active page number and fractional vertical scroll offset (0f..1f)
   * within that page so continuous vertical scroll restores the exact reading position.
   */
  fun saveLastReadPosition(
    storageId: String,
    page: Int,
    scrollOffsetFraction: Float,
    totalPages: Int
  ) {
    val prefs = readerPrefs ?: return
    val safeId = sanitizeId(storageId)
    val clampedPage = page.coerceAtLeast(1)
    val clampedFraction = scrollOffsetFraction.coerceIn(0f, 0.99f)
    prefs.edit()
      .putInt("last_read_page_$safeId", clampedPage)
      .putFloat("last_read_scroll_fraction_$safeId", clampedFraction)
      .putInt("total_pages_$safeId", totalPages.coerceAtLeast(1))
      .putLong("last_read_at_$safeId", System.currentTimeMillis())
      .apply()
  }

  fun saveLastReadPosition(
    documentType: OfflineDocumentType,
    documentId: String,
    page: Int,
    scrollOffsetFraction: Float,
    totalPages: Int
  ) = saveLastReadPosition(storageKey(documentType, documentId), page, scrollOffsetFraction, totalPages)

  fun getLastReadScrollFraction(storageId: String): Float {
    val prefs = readerPrefs ?: return 0f
    return prefs.getFloat("last_read_scroll_fraction_${sanitizeId(storageId)}", 0f).coerceIn(0f, 0.99f)
  }

  fun getLastReadScrollFraction(documentType: OfflineDocumentType, documentId: String): Float =
    getLastReadScrollFraction(storageKey(documentType, documentId))

  fun getLastReadPage(bookId: String): Int {
    val prefs = readerPrefs ?: return 1
    return prefs.getInt("last_read_page_${sanitizeId(bookId)}", 1).coerceAtLeast(1)
  }

  fun getLastReadPage(documentType: OfflineDocumentType, documentId: String): Int =
    getLastReadPage(storageKey(documentType, documentId))

  fun getSavedTotalPages(bookId: String): Int {
    val prefs = readerPrefs ?: return 0
    return prefs.getInt("total_pages_${sanitizeId(bookId)}", 0).coerceAtLeast(0)
  }

  fun getSavedTotalPages(documentType: OfflineDocumentType, documentId: String): Int =
    getSavedTotalPages(storageKey(documentType, documentId))

  fun formatFileSize(bytes: Long): String {
    if (bytes < 0L) return "Unknown size"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
      gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
      mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
      kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
      else -> "$bytes B"
    }
  }

  /**
   * Clears in-memory & disk test state cleanly between unit/Robolectric tests.
   */
  @androidx.annotation.VisibleForTesting
  fun resetForTesting(context: Context? = null) {
    activeJobs.values.forEach { it.cancel() }
    activeJobs.clear()
    activeDownloadLocks.clear()
    activeReaderCacheLocks.clear()
    httpClientOverride = null
    availableSpaceProvider = { dir -> dir.usableSpace }
    minStorageHeadroomBytes = DEFAULT_MIN_FREE_HEADROOM_BYTES
    retryDelayProvider = { delay(it) }
    _downloadStates.value = emptyMap()
    _downloadedBooks.value = emptyList()
    _totalOfflineStorageBytes.value = 0L
    context?.let { ctx ->
      val appCtx = ctx.applicationContext
      try {
        getOfflineBooksDir(appCtx).deleteRecursively()
        getOnlineCacheDir(appCtx).deleteRecursively()
        appCtx.getSharedPreferences(READER_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
      } catch (_: Exception) {}
      init(appCtx)
    }
  }

  private fun markFailed(bookId: String, message: String, existingValidFile: File? = null) {
    val hasExisting = existingValidFile != null && GoogleDriveLinkHelper.hasCompleteValidPdfFile(existingValidFile)
    val finalMsg = if (hasExisting) {
      "$message Existing offline copy was preserved."
    } else {
      message
    }
    _downloadStates.update {
      it + (
        bookId to BookDownloadState(
          bookId = bookId,
          status = BookDownloadStatus.FAILED,
          errorMessage = finalMsg,
          localFilePath = if (hasExisting) existingValidFile?.absolutePath else null,
          hasExistingOfflineCopy = hasExisting
        )
      )
    }
  }

  private fun buildLowStorageMessage(requiredBytes: Long?, availableBytes: Long?): String {
    return when {
      requiredBytes != null && availableBytes != null ->
        "Not enough free storage space (need ${formatFileSize(requiredBytes)}, available ${formatFileSize(availableBytes)}). Delete unused downloads and tap Retry."
      else ->
        "Not enough free storage space on this device to save this PDF. Free up space or delete unused downloads, then tap Retry."
    }
  }

  private fun buildDownloadErrorMessage(
    book: Book,
    httpCode: Int,
    contentType: String?,
    finalUrl: String?,
    sample: String
  ): String {
    if (book.sourceType == BookSourceType.GOOGLE_DRIVE || GoogleDriveLinkHelper.isAllowedDriveUrl(finalUrl)) {
      val detailed = GoogleDriveLinkHelper.classifyNonPdfDriveResponseDetailed(
        httpCode = httpCode,
        contentType = contentType,
        finalUrl = finalUrl,
        bodySample = sample
      )
      return when {
        detailed.classification == DriveResponseClassification.CONFIRMATION_REQUIRED -> detailed.message
        detailed.message == GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE -> detailed.message
        else -> "${detailed.status.label}: ${detailed.message}"
      }
    }
    if (GoogleDriveLinkHelper.isLikelyHtmlBytes(sample.toByteArray(Charsets.UTF_8))) {
      return "Unsupported response: server returned an HTML page instead of a valid PDF file."
    }
    return "Unable to download PDF (HTTP $httpCode). The source did not return a valid PDF file."
  }

  private fun buildReaderErrorMessage(
    book: Book,
    httpCode: Int,
    contentType: String?,
    finalUrl: String?,
    sample: String
  ): String {
    if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
      val detailed = GoogleDriveLinkHelper.classifyNonPdfDriveResponseDetailed(
        httpCode = httpCode,
        contentType = contentType,
        finalUrl = finalUrl,
        bodySample = sample
      )
      return when {
        detailed.classification == DriveResponseClassification.CONFIRMATION_REQUIRED -> detailed.message
        detailed.status == PdfVerificationStatus.LINK_NOT_FOUND ||
          detailed.status == PdfVerificationStatus.QUOTA_EXCEEDED ||
          detailed.status == PdfVerificationStatus.TEMPORARY_ERROR -> detailed.message
        else -> GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE
      }
    }
    val detailed = GoogleDriveLinkHelper.classifyNonPdfDriveResponseDetailed(
      httpCode = httpCode,
      contentType = contentType,
      finalUrl = finalUrl,
      bodySample = sample
    )
    return detailed.message
  }

  private fun cleanupStaleTempFiles(dir: File, skipActiveLocks: Boolean) {
    val activeSafeIds = if (skipActiveLocks) {
      activeDownloadLocks.map { sanitizeId(it) }.toSet()
    } else {
      emptySet()
    }
    val activeSafePrefixes = activeSafeIds.map { "${it}_" }.toSet()
    dir.listFiles { f -> f.isFile && (f.name.endsWith(".tmp") || f.name.endsWith(".bak")) }
      ?.forEach { file ->
        if (file.name == INDEX_TMP_FILE_NAME) {
          file.delete()
          return@forEach
        }
        val isActive = activeSafePrefixes.any { prefix -> file.name.startsWith(prefix) }
        if (!isActive) {
          file.delete()
        }
      }
    // Remove orphaned .part.meta files whose matching .part file no longer exists
    dir.listFiles { f -> f.isFile && f.name.endsWith(PART_META_SUFFIX) }
      ?.forEach { metaFile ->
        val baseId = metaFile.name.removeSuffix(PART_META_SUFFIX)
        val matchingPart = File(dir, "$baseId$PART_FILE_SUFFIX")
        if (!matchingPart.exists() && baseId !in activeSafeIds) {
          metaFile.delete()
        }
      }
  }

  private fun readPartialMeta(metaFile: File): PartialDownloadMeta? {
    if (!metaFile.exists() || !metaFile.isFile) return null
    return try {
      val obj = JSONObject(metaFile.readText(Charsets.UTF_8))
      val url = obj.optString("url").takeIf { it.isNotBlank() } ?: return null
      PartialDownloadMeta(
        url = url,
        totalBytes = obj.optLong("totalBytes", -1L),
        etag = obj.optString("etag").takeIf { it.isNotBlank() },
        lastModified = obj.optString("lastModified").takeIf { it.isNotBlank() }
      )
    } catch (_: Exception) {
      null
    }
  }

  private fun writePartialMeta(metaFile: File, meta: PartialDownloadMeta) {
    try {
      val obj = JSONObject().apply {
        put("url", meta.url)
        put("totalBytes", meta.totalBytes)
        put("etag", meta.etag ?: "")
        put("lastModified", meta.lastModified ?: "")
      }
      metaFile.writeText(obj.toString(), Charsets.UTF_8)
    } catch (e: Exception) {
      Log.w(TAG, "Failed writing partial download metadata: ${e.message}")
    }
  }

  private fun deletePartialArtifacts(partFile: File, metaFile: File) {
    try {
      if (partFile.exists()) partFile.delete()
      if (metaFile.exists()) metaFile.delete()
    } catch (_: Exception) {}
  }

  private fun hasUsableResumeValidator(meta: PartialDownloadMeta?): Boolean {
    if (meta == null) return false
    return !meta.etag.isNullOrBlank() || !meta.lastModified.isNullOrBlank()
  }

  private sealed class ResumeValidationResult {
    data class Valid(val exactTotalBytes: Long) : ResumeValidationResult()
    data class Conflict(val reason: String) : ResumeValidationResult()
  }

  private fun validateResumed206Response(
    resumeOffset: Long,
    activeMeta: PartialDownloadMeta?,
    contentRangeHeader: String?,
    responseContentLength: Long,
    responseEtag: String?,
    responseLastModified: String?
  ): ResumeValidationResult {
    if (!hasUsableResumeValidator(activeMeta)) {
      return ResumeValidationResult.Conflict("Missing resume validator (ETag/Last-Modified) for partial file.")
    }
    val savedMeta = activeMeta!!
    val parsedRange = GoogleDriveLinkHelper.parseContentRangeDetails(contentRangeHeader)
      ?: return ResumeValidationResult.Conflict("Missing or malformed Content-Range header on HTTP 206 response.")

    if (parsedRange.start != resumeOffset) {
      return ResumeValidationResult.Conflict("Content-Range start (${parsedRange.start}) did not match partial offset ($resumeOffset).")
    }
    val savedTotal = savedMeta.totalBytes
    if (savedTotal > 0L && parsedRange.total > 0L && parsedRange.total != savedTotal) {
      return ResumeValidationResult.Conflict("Content-Range total (${parsedRange.total}) changed from saved total ($savedTotal).")
    }
    val expectedRangeLen = parsedRange.rangeLength
    if (expectedRangeLen <= 0L) {
      return ResumeValidationResult.Conflict("Invalid Content-Range byte length ($expectedRangeLen).")
    }
    if (responseContentLength > 0L && responseContentLength != expectedRangeLen) {
      return ResumeValidationResult.Conflict("Content-Length ($responseContentLength) did not match Content-Range length ($expectedRangeLen).")
    }
    if (parsedRange.total > 0L && resumeOffset + expectedRangeLen > parsedRange.total) {
      return ResumeValidationResult.Conflict("Content-Range exceeds total file length (${parsedRange.total}).")
    }

    val savedEtag = savedMeta.etag?.trim()?.takeIf { it.isNotEmpty() }
    val incomingEtag = responseEtag?.trim()?.takeIf { it.isNotEmpty() }
    if (savedEtag != null && incomingEtag != null && incomingEtag != savedEtag) {
      return ResumeValidationResult.Conflict("ETag changed during resume (saved=$savedEtag, received=$incomingEtag).")
    }

    val savedLastModified = savedMeta.lastModified?.trim()?.takeIf { it.isNotEmpty() }
    val incomingLastModified = responseLastModified?.trim()?.takeIf { it.isNotEmpty() }
    if (savedLastModified != null && incomingLastModified != null && incomingLastModified != savedLastModified) {
      return ResumeValidationResult.Conflict("Last-Modified changed during resume (saved=$savedLastModified, received=$incomingLastModified).")
    }

    val exactTotalBytes = when {
      parsedRange.total > 0L -> parsedRange.total
      responseContentLength > 0L -> resumeOffset + responseContentLength
      else -> savedTotal
    }
    return ResumeValidationResult.Valid(exactTotalBytes)
  }

  private fun copyFileWithSync(source: File, destination: File) {
    FileInputStream(source).use { input ->
      FileOutputStream(destination, false).use { output ->
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        while (true) {
          val read = input.read(buffer)
          if (read == -1) break
          output.write(buffer, 0, read)
        }
        output.flush()
        try { output.fd.sync() } catch (_: Exception) {}
      }
    }
  }

  private fun tryAtomicReplace(source: File, destination: File): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      try {
        Files.move(
          source.toPath(),
          destination.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE
        )
        return true
      } catch (_: AtomicMoveNotSupportedException) {
        // Fall through to staged copy / backup swap
      } catch (_: UnsupportedOperationException) {
        // Fall through
      } catch (_: LinkageError) {
        // Fall through
      } catch (_: Exception) {
        // Fall through to staged copy / backup swap
      }
    }
    return !destination.exists() && source.renameTo(destination)
  }

  /**
   * Safely promotes a validated temporary/partial PDF into [destination] without ever
   * exposing a truncated or corrupted file at [destination].
   *
   * 1. Verifies [source] passes [validateFn] before touching [destination].
   * 2. Attempts an atomic replace (`ATOMIC_MOVE` on API 26+, or `renameTo` when destination is absent).
   * 3. Falls back to copying into a same-directory staging file, flushing/syncing, validating
   *    length + PDF integrity, and swapping via atomic move or backup-and-rollback rename.
   */
  @androidx.annotation.VisibleForTesting
  internal fun promoteValidatedPdfAtomically(
    source: File,
    destination: File,
    atomicMoveFn: (File, File) -> Boolean = { src, dst -> tryAtomicReplace(src, dst) },
    copyFn: (File, File) -> Unit = { src, dst -> copyFileWithSync(src, dst) },
    validateFn: (File) -> Boolean = { GoogleDriveLinkHelper.hasCompleteValidPdfFile(it) }
  ): Result<Unit> {
    if (!source.exists() || !source.isFile || !validateFn(source)) {
      return Result.failure(IOException("Source PDF failed validation before promotion."))
    }
    val expectedSize = source.length()
    val destDir = destination.parentFile ?: return Result.failure(IOException("Destination directory unavailable."))
    if (!destDir.exists()) destDir.mkdirs()

    if (atomicMoveFn(source, destination)) {
      return if (destination.exists() && destination.length() == expectedSize && validateFn(destination)) {
        Result.success(Unit)
      } else {
        Result.failure(IOException("Promoted PDF failed post-move validation."))
      }
    }

    val stagedFile = File(destDir, "${destination.name}.${System.nanoTime()}.stage.tmp")
    val backupFile = File(destDir, "${destination.name}.${System.nanoTime()}.bak")
    var backedUp = false

    return try {
      copyFn(source, stagedFile)
      if (!stagedFile.exists() || stagedFile.length() != expectedSize || !validateFn(stagedFile)) {
        stagedFile.delete()
        return Result.failure(IOException("Staged PDF failed integrity validation; existing cache preserved."))
      }

      if (atomicMoveFn(stagedFile, destination)) {
        if (destination.exists() && destination.length() == expectedSize && validateFn(destination)) {
          source.delete()
          Result.success(Unit)
        } else {
          Result.failure(IOException("Promoted staged PDF failed validation."))
        }
      } else {
        val hadPrevious = destination.exists()
        if (hadPrevious) {
          backedUp = destination.renameTo(backupFile)
          if (!backedUp) {
            return Result.failure(IOException("Unable to back up existing PDF before replacement; existing cache preserved."))
          }
        }
        val renamed = stagedFile.renameTo(destination)
        if (!renamed || !destination.exists() || destination.length() != expectedSize || !validateFn(destination)) {
          if (destination.exists()) destination.delete()
          if (backedUp && backupFile.exists()) {
            backupFile.renameTo(destination)
          }
          return Result.failure(IOException("Failed to swap staged PDF into destination; previous cache restored."))
        }
        if (backupFile.exists()) backupFile.delete()
        source.delete()
        Result.success(Unit)
      }
    } catch (e: Exception) {
      if (backedUp && backupFile.exists() && !destination.exists()) {
        backupFile.renameTo(destination)
      }
      Result.failure(e)
    } finally {
      if (stagedFile.exists()) stagedFile.delete()
      if (backupFile.exists() && destination.exists()) backupFile.delete()
    }
  }

  private data class PartialDownloadMeta(
    val url: String,
    val totalBytes: Long,
    val etag: String?,
    val lastModified: String?
  )

  private fun recomputeTotalStorageLocked(records: List<DownloadedBookRecord>) {
    var total = 0L
    records.forEach { rec ->
      val file = File(rec.filePath)
      if (GoogleDriveLinkHelper.hasCompleteValidPdfFile(file)) {
        total += file.length()
      }
    }
    _totalOfflineStorageBytes.value = total
  }

  private fun evictOnlineCacheIfNeeded(cacheDir: File, keepFile: File) {
    val pdfFiles = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".pdf") }
      ?.sortedBy { it.lastModified() }
      ?: return
    var totalSize = pdfFiles.sumOf { it.length() }
    var count = pdfFiles.size
    for (file in pdfFiles) {
      if (file.absolutePath == keepFile.absolutePath) continue
      if (totalSize <= MAX_ONLINE_CACHE_BYTES && count <= MAX_ONLINE_CACHE_FILES) break
      val len = file.length()
      if (file.delete()) {
        totalSize -= len
        count -= 1
      }
    }
  }

  private fun sanitizeId(id: String): String {
    val cleaned = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
    return cleaned.ifBlank { "book" }.take(80)
  }

  private fun recordToJson(rec: DownloadedBookRecord): JSONObject {
    val semArr = JSONArray()
    rec.semesters.forEach { semArr.put(it) }
    return JSONObject().apply {
      put("bookId", rec.bookId)
      put("title", rec.title)
      put("author", rec.author)
      put("categoryId", rec.categoryId)
      put("categoryName", rec.categoryName)
      put("semesters", semArr)
      put("filePath", rec.filePath)
      put("fileSizeBytes", rec.fileSizeBytes)
      put("downloadedAtMillis", rec.downloadedAtMillis)
      put("sourceUrl", rec.sourceUrl ?: "")
      put("driveFileId", rec.driveFileId ?: "")
      put("sourceType", rec.sourceType.name)
      put("language", rec.language)
      put("documentType", rec.documentType.name)
      put("documentId", rec.documentId)
      put("subtitleMeta", rec.subtitleMeta ?: "")
    }
  }

  private fun recordFromJson(obj: JSONObject): DownloadedBookRecord? {
    val bookId = obj.optString("bookId").takeIf { it.isNotBlank() } ?: return null
    val filePath = obj.optString("filePath").takeIf { it.isNotBlank() } ?: return null
    val docType = OfflineDocumentType.fromString(obj.optString("documentType"))
    val documentId = obj.optString("documentId").takeIf { it.isNotBlank() } ?: when {
      docType != OfflineDocumentType.BOOK && bookId.startsWith(docType.keyPrefix) ->
        bookId.removePrefix(docType.keyPrefix)
      else -> bookId
    }
    val semArr = obj.optJSONArray("semesters")
    val semesters = buildList {
      if (semArr != null) {
        for (j in 0 until semArr.length()) {
          val v = semArr.optInt(j, -1)
          if (v in 1..8) add(v)
        }
      }
    }
    return DownloadedBookRecord(
      bookId = bookId,
      title = obj.optString("title", "Nursing Document"),
      author = obj.optString("author", "Nursing Faculty"),
      categoryId = obj.optString("categoryId", "cat_foundations"),
      categoryName = obj.optString("categoryName", "Nursing"),
      semesters = if (docType == OfflineDocumentType.BOOK) semesters.ifEmpty { listOf(1) } else semesters,
      filePath = filePath,
      fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
      downloadedAtMillis = obj.optLong("downloadedAtMillis", 0L),
      sourceUrl = obj.optString("sourceUrl").takeIf { it.isNotBlank() },
      driveFileId = obj.optString("driveFileId").takeIf { it.isNotBlank() },
      sourceType = BookSourceType.fromString(obj.optString("sourceType")),
      language = obj.optString("language", "English"),
      documentType = docType,
      documentId = documentId,
      subtitleMeta = obj.optString("subtitleMeta").takeIf { it.isNotBlank() }
    )
  }

  private fun writeSingleRecordAtomic(targetFile: File, record: DownloadedBookRecord) {
    val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
    try {
      tmp.writeText(recordToJson(record).toString(), Charsets.UTF_8)
      if (targetFile.exists()) targetFile.delete()
      if (!tmp.renameTo(targetFile)) {
        tmp.copyTo(targetFile, overwrite = true)
        tmp.delete()
      }
    } catch (e: Exception) {
      tmp.delete()
      Log.w(TAG, "Failed writing pending commit journal: ${e.message}")
    }
  }

  private fun readSingleRecordFromFile(file: File): DownloadedBookRecord? {
    return try {
      val raw = file.readText(Charsets.UTF_8)
      if (raw.isBlank()) null else recordFromJson(JSONObject(raw))
    } catch (_: Exception) {
      null
    }
  }

  private fun readIndexLocked(context: Context): List<DownloadedBookRecord> {
    val indexFile = getIndexFile(context)
    if (!indexFile.exists()) return emptyList()
    return try {
      val raw = indexFile.readText(Charsets.UTF_8)
      if (raw.isBlank()) return emptyList()
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          recordFromJson(obj)?.let { add(it) }
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "Failed reading offline downloads index: ${e.message}")
      emptyList()
    }
  }

  private fun writeIndexAtomicLocked(context: Context, records: List<DownloadedBookRecord>) {
    val indexFile = getIndexFile(context)
    val tmpFile = File(getOfflineBooksDir(context), INDEX_TMP_FILE_NAME)
    try {
      val arr = JSONArray()
      records.forEach { arr.put(recordToJson(it)) }
      FileOutputStream(tmpFile).use { fos ->
        fos.write(arr.toString().toByteArray(Charsets.UTF_8))
        fos.flush()
        try { fos.fd.sync() } catch (_: Exception) {}
      }
      if (indexFile.exists()) indexFile.delete()
      if (!tmpFile.renameTo(indexFile)) {
        tmpFile.copyTo(indexFile, overwrite = true)
        tmpFile.delete()
      }
    } catch (e: Exception) {
      tmpFile.delete()
      Log.w(TAG, "Failed writing offline downloads index: ${e.message}")
    }
  }

  private class InvalidPdfResponseException(message: String) : Exception(message)
  class LowStorageException(message: String) : IOException(message)
}
