package com.example.ui.screens

import android.content.Context
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.example.R
import com.example.data.BookDownloadManager
import com.example.data.BookDownloadStatus
import com.example.data.BookPdfLoadResult
import com.example.data.BookSourceType
import com.example.data.GoogleDriveLinkHelper
import com.example.data.PdfPageDocument
import com.example.data.ReadingProgressSyncController
import com.example.data.ResearchPdfDownloadResult
import com.example.data.ResearchPdfHelper
import com.example.data.BoundedPdfBitmapCache
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.model.Book
import com.example.data.model.OfflineDocumentType
import com.example.data.model.PdfPageContent
import com.example.ui.NursingViewModel
import com.example.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfReaderScreen(
  bookId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  pdfDocumentOpener: suspend (File) -> Result<PdfPageDocument> = { ResearchPdfHelper.openPdfDocument(it) },
  bookPdfFetcher: suspend (Context, Book) -> BookPdfLoadResult = { ctx, targetBook ->
    BookDownloadManager.fetchBookPdfForReading(ctx, targetBook)
  },
  bitmapCache: BoundedPdfBitmapCache? = null
) {
  val books by viewModel.books.collectAsState()
  val previousYearPapers by viewModel.previousYearPapers.collectAsState()
  val competitiveBooks by viewModel.competitiveBooks.collectAsState()
  val competitiveExamCategories by viewModel.competitiveExamCategories.collectAsState()
  val downloadedBooks by viewModel.downloadedBooks.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val context = LocalContext.current

  val matchedCompetitiveBook = remember(competitiveBooks, bookId) {
    competitiveBooks.find { it.id == bookId || it.offlineStorageKey == bookId }
  }
  val matchedOfflineRecord = remember(downloadedBooks, bookId) {
    downloadedBooks.find { it.bookId == bookId }
  }
  val isCompetitiveBookDoc = matchedCompetitiveBook != null ||
    matchedOfflineRecord?.documentType == OfflineDocumentType.COMPETITIVE_BOOK ||
    bookId.startsWith(OfflineDocumentType.COMPETITIVE_BOOK.keyPrefix)

  // Offline-first book lookup: supports books, previous_year_papers, competitive_books, and offline downloaded PDFs
  val book = books.find { it.id == bookId }
    ?: previousYearPapers.find { it.id == bookId }?.toReadableBook()
    ?: matchedCompetitiveBook?.toReaderBook(competitiveExamCategories)
    ?: matchedOfflineRecord?.toOfflineBook()
  val bookmarkTargetId = matchedCompetitiveBook?.id
    ?: matchedOfflineRecord?.takeIf { it.documentType == OfflineDocumentType.COMPETITIVE_BOOK }?.documentId
    ?: book?.id
    ?: bookId
  if (book == null) {
    Scaffold(
      topBar = {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          tonalElevation = 2.dp,
          modifier = Modifier.fillMaxWidth().statusBarsPadding()
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            IconButton(
              onClick = onBackClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_back_button")
            ) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Reader")
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = "PDF Reader",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }
      }
    ) { innerPadding ->
      Box(
        modifier = modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .padding(innerPadding)
          .verticalScroll(rememberScrollState())
          .padding(24.dp)
          .testTag("reader_pdf_unavailable"),
        contentAlignment = Alignment.Center
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Default.PictureAsPdf,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(44.dp)
          )
          Text(
            text = "PDF not available",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
          )
          Text(
            text = "This document could not be found or is still syncing.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
          )
          Button(
            onClick = onBackClick,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          ) {
            Text("Go Back")
          }
        }
      }
    }
    return
  }

  // Use native Android PdfRenderer whenever the book is downloaded offline, linked to Google Drive,
  // or has a genuine direct HTTPS PDF URL.
  val isOfflineCopyAvailable = remember(book.id, downloadedBooks) {
    BookDownloadManager.isBookDownloadedAndValid(context, book.id)
  }
  val useNativePdfRenderer = isOfflineCopyAvailable ||
    book.hasDirectPdfUrl ||
    book.sourceType == BookSourceType.GOOGLE_DRIVE

  if (useNativePdfRenderer) {
    val competitiveConfig = if (isCompetitiveBookDoc) {
      val resolvedOriginalId = matchedCompetitiveBook?.id
        ?: matchedOfflineRecord?.documentId
        ?: book.id.removePrefix(OfflineDocumentType.COMPETITIVE_BOOK.keyPrefix)
      val externalUrl = matchedCompetitiveBook?.resolvedExternalReadUrl
        ?: book.sourceUrl
        ?: book.resolvedPdfAccessUrl
      NativePdfReaderConfig(
        documentType = OfflineDocumentType.COMPETITIVE_BOOK,
        originalDocumentId = resolvedOriginalId,
        externalFallbackBtnTag = if (!externalUrl.isNullOrBlank()) "competitive_reader_open_external_fallback_btn" else null,
        isBookmarked = profile.bookmarkedBookIds.contains(bookmarkTargetId),
        onToggleBookmark = { viewModel.toggleBookBookmark(bookmarkTargetId) },
        onStartDownload = {
          val comp = matchedCompetitiveBook ?: matchedOfflineRecord?.toOfflineCompetitiveBook()
          if (comp != null) {
            viewModel.startCompetitiveBookDownload(context, comp)
          } else {
            viewModel.startBookDownload(context, book)
          }
        },
        onCancelDownload = { viewModel.cancelCompetitiveBookDownload(resolvedOriginalId) },
        onOpenExternally = if (!externalUrl.isNullOrBlank()) {
          { ResearchPdfHelper.openPdfExternally(context, externalUrl) }
        } else {
          null
        },
        onPageChanged = { page, total -> viewModel.setReaderPage(page, total, book.id) },
        onPersistReadingProgress = { page, total -> viewModel.persistReaderProgressToCloud(book.id, page, total) },
        getLastReadPage = { viewModel.getLastReadPage(book.id) }
      )
    } else {
      null
    }
    NativeBookPdfReaderContent(
      book = book,
      viewModel = viewModel,
      onBackClick = onBackClick,
      modifier = modifier,
      pdfDocumentOpener = pdfDocumentOpener,
      bookPdfFetcher = bookPdfFetcher,
      bitmapCache = bitmapCache,
      config = competitiveConfig
    )
    return
  }

  val samplePages = book.samplePages
  if (samplePages.isEmpty()) {
    Scaffold(
      topBar = {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          tonalElevation = 2.dp,
          modifier = Modifier.fillMaxWidth().statusBarsPadding()
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            IconButton(
              onClick = onBackClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_back_button")
            ) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Reader")
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = book.title,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }
      }
    ) { innerPadding ->
      Box(
        modifier = modifier
          .fillMaxSize()
          .padding(innerPadding)
          .verticalScroll(rememberScrollState())
          .padding(24.dp)
          .testTag("reader_pdf_unavailable"),
        contentAlignment = Alignment.Center
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Default.PictureAsPdf,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(48.dp)
          )
          Text(
            text = "PDF not available",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
          )
          Text(
            text = "This textbook does not have an attached PDF file yet.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
          )
          Button(
            onClick = onBackClick,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          ) {
            Text("Go Back")
          }
        }
      }
    }
    return
  }

  val totalPages = samplePages.size
  val currentPage by viewModel.readerPage.collectAsState()
  val zoomLevel by viewModel.readerZoom.collectAsState()
  val readerTheme by viewModel.readerTheme.collectAsState()
  val searchQuery by viewModel.readerSearchQuery.collectAsState()
  val isFullScreen by viewModel.isFullScreenReader.collectAsState()

  val isBookmarked = profile.bookmarkedBookIds.contains(bookmarkTargetId)
  var showSearchField by remember { mutableStateOf(false) }

  // Theme Colors
  val (backgroundColor, textColor, cardBg) = when (readerTheme) {
    1 -> Triple(Color(0xFFFBF0D9), Color(0xFF2C2416), Color(0xFFF5E4C3)) // Sepia
    2 -> Triple(Color(0xFF12181F), Color(0xFFE2E8F0), Color(0xFF1E2631)) // Night
    else -> Triple(Color(0xFFFFFFFF), Color(0xFF1E293B), Color(0xFFF8FAFC)) // White
  }

  val activePageContent = samplePages.getOrNull(currentPage - 1) ?: samplePages.first()

  // Calculate search matches in active page
  val matchesCount = remember(searchQuery, activePageContent) {
    if (searchQuery.isBlank()) 0
    else {
      var count = 0
      activePageContent.contentParagraphs.forEach { p ->
        count += (p.split(searchQuery, ignoreCase = true).size - 1).coerceAtLeast(0)
      }
      count
    }
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(backgroundColor)
  ) {
    // Top Reader Bar
    if (!isFullScreen) {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
              IconButton(
                onClick = onBackClick,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("reader_back_button")
              ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Reader")
              }
              Spacer(modifier = Modifier.width(4.dp))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = book.title,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                Text(
                  text = "Digital Edition • Page $currentPage of $totalPages",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
              // Search in document
              IconButton(
                onClick = { showSearchField = !showSearchField },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("reader_search_button")
              ) {
                Icon(Icons.Default.Search, contentDescription = "Search text")
              }

              // Bookmark
              IconButton(
                onClick = { viewModel.toggleBookBookmark(bookmarkTargetId) },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("reader_bookmark_button")
              ) {
                Icon(
                  imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                  contentDescription = "Bookmark",
                  tint = if (isBookmarked) AmberAlert else MaterialTheme.colorScheme.onSurface
                )
              }

              // Full Screen Toggle
              IconButton(
                onClick = { viewModel.toggleFullScreenReader() },
                modifier = Modifier.minimumInteractiveComponentSize()
              ) {
                Icon(Icons.Default.Fullscreen, contentDescription = "Full Screen")
              }
            }
          }

          // Search Field expansion
          AnimatedVisibility(visible = showSearchField) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.setReaderSearchQuery(it) },
                placeholder = { Text("Search terms in text...") },
                modifier = Modifier.weight(1f),
                singleLine = true
              )
              if (searchQuery.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = "$matchesCount match${if (matchesCount == 1) "" else "es"}",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = if (matchesCount > 0) TealPrimary else AmberAlert
                )
              }
            }
          }

          // Zoom & Theme Control Toolbar
          ReaderZoomAndThemeToolbar(
            zoomLevel = zoomLevel,
            readerTheme = readerTheme,
            onAdjustZoom = { viewModel.adjustReaderZoom(it) },
            onSelectTheme = { viewModel.setReaderTheme(it) }
          )
        }
      }
    }

    // Interactive Textbook Document Page Area
    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(16.dp)
    ) {
      SelectionContainer {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(cardBg)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding((18 * zoomLevel).dp)
        ) {
          // Chapter Header
          Text(
            text = activePageContent.chapterTitle,
            color = TealPrimary,
            fontSize = (16 * zoomLevel).sp,
            fontWeight = FontWeight.Bold
          )
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = activePageContent.sectionHeader,
            color = textColor,
            fontSize = (20 * zoomLevel).sp,
            fontWeight = FontWeight.Bold
          )

          Spacer(modifier = Modifier.height(14.dp))

          // Content Paragraphs
          activePageContent.contentParagraphs.forEach { paragraph ->
            Text(
              text = paragraph,
              color = textColor,
              fontSize = (15 * zoomLevel).sp,
              lineHeight = (24 * zoomLevel).sp,
              modifier = Modifier.padding(bottom = 12.dp)
            )
          }

          // Clinical Alert Box
          if (activePageContent.clinicalAlert != null) {
            Surface(
              color = AmberAlert.copy(alpha = 0.15f),
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
            ) {
              Row(modifier = Modifier.padding(12.dp)) {
                Icon(
                  imageVector = Icons.Default.Warning,
                  contentDescription = null,
                  tint = AmberAlert,
                  modifier = Modifier.size((20 * zoomLevel).dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                  text = activePageContent.clinicalAlert,
                  color = AmberAlert,
                  fontSize = (13 * zoomLevel).sp,
                  fontWeight = FontWeight.Bold,
                  lineHeight = (18 * zoomLevel).sp
                )
              }
            }
          }

          // Medical Data Table if present
          if (activePageContent.medicalTable.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
              text = "Clinical Reference Parameters:",
              fontSize = (14 * zoomLevel).sp,
              fontWeight = FontWeight.Bold,
              color = textColor
            )
            Spacer(modifier = Modifier.height(6.dp))

            Surface(
              shape = RoundedCornerShape(6.dp),
              color = backgroundColor,
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(modifier = Modifier.padding(10.dp)) {
                activePageContent.medicalTable.forEachIndexed { idx, pair ->
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                  ) {
                    Text(
                      text = pair.first,
                      fontSize = (12 * zoomLevel).sp,
                      fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.SemiBold,
                      color = textColor,
                      modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text(
                      text = pair.second,
                      fontSize = (12 * zoomLevel).sp,
                      fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Normal,
                      color = textColor,
                      textAlign = TextAlign.End
                    )
                  }
                  if (idx < activePageContent.medicalTable.size - 1) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                  }
                }
              }
            }
          }

          // Key Points checklist
          if (activePageContent.keyPoints.isNotEmpty()) {
            Spacer(modifier = Modifier.height(14.dp))
            Text(
              text = "Key Clinical Takeaways:",
              fontSize = (14 * zoomLevel).sp,
              fontWeight = FontWeight.Bold,
              color = textColor
            )
            Spacer(modifier = Modifier.height(4.dp))
            activePageContent.keyPoints.forEach { point ->
              Row(modifier = Modifier.padding(vertical = 2.dp)) {
                Text(
                  text = "• ",
                  color = TealPrimary,
                  fontSize = (14 * zoomLevel).sp,
                  fontWeight = FontWeight.Bold
                )
                Text(
                  text = point,
                  color = textColor,
                  fontSize = (13 * zoomLevel).sp,
                  lineHeight = (18 * zoomLevel).sp
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(24.dp))
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
          ) {
            Text(
              text = "— Page $currentPage of $totalPages —",
              fontSize = (11 * zoomLevel).sp,
              color = Color.Gray
            )
          }
        }
      }
    }

    // Bottom Navigation Bar with Page Flip Controls
    ReaderBottomPageNavigation(
      currentPage = currentPage,
      totalPages = totalPages,
      onPageChange = { newPage -> viewModel.setReaderPage(newPage, totalPages, book.id) }
    )
  }
}

/**
 * Controls which toolbar and fallback actions are exposed inside the shared in-app PDF reader.
 * - [STANDARD]: Full reader mode used by Books, Syllabus, and Previous Year Papers (includes download & optional external open).
 * - [RESEARCH_READ_ONLY]: Strictly read-only in-app reading mode for Research Papers (no download, external open, share, print, or export actions).
 */
enum class PdfReaderMode {
  STANDARD,
  RESEARCH_READ_ONLY
}

/**
 * Configuration allowing Books, Research Papers, and Syllabus PDFs to share the exact same
 * native Android PdfRenderer engine ([NativeBookPdfReaderContent]) with isolated storage keys,
 * isolated reading progress, mode-specific restrictions, and document-specific toolbar/error tags.
 */
internal data class NativePdfReaderConfig(
  val readerMode: PdfReaderMode = PdfReaderMode.STANDARD,
  val documentType: OfflineDocumentType = OfflineDocumentType.BOOK,
  val originalDocumentId: String,
  val modeLabelPrefix: String = "PDF Reader",
  val subtitleFallback: String? = null,
  val loadingMessage: String = "Loading PDF inside Nursing Library...",
  val errorTitle: String = "Unable to Open PDF",
  val rootTag: String = "native_book_pdf_reader",
  val loadingTag: String = "book_pdf_reader_loading",
  val errorCardTag: String = "book_pdf_reader_error_card",
  val retryBtnTag: String = "book_pdf_reader_retry_btn",
  val downloadBtnTag: String = "book_reader_download_btn",
  val viewportTag: String = "book_pdf_page_canvas",
  val pageSurfaceTag: String = "book_pdf_page_surface",
  val externalBtnTag: String? = null,
  val externalFallbackBtnTag: String? = null,
  val statusBannerTag: String = "reader_status_banner",
  val isBookmarked: Boolean? = null,
  val onToggleBookmark: (() -> Unit)? = null,
  val onStartDownload: () -> Unit = {},
  val onCancelDownload: () -> Unit = {},
  val onOpenExternally: (() -> Result<Unit>)? = null,
  val onPageChanged: (page: Int, total: Int) -> Unit,
  val onPersistReadingProgress: ((page: Int, total: Int) -> Unit)? = null,
  val getLastReadPage: () -> Int
)

/**
 * Shared native Android PdfRenderer reader for Books, Research Papers, and Syllabus PDFs
 * (Google Drive public PDFs, direct HTTPS PDFs, and offline downloaded copies).
 * Supports pinch-to-zoom, quantized zoom debounce, bounded LRU bitmap caching, full-screen
 * reading, isolated local last-read page persistence (works offline), in-reader offline download,
 * and strict non-HTML / %PDF- validation.
 */
@Composable
internal fun NativeBookPdfReaderContent(
  book: Book,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  pdfDocumentOpener: suspend (File) -> Result<PdfPageDocument> = { ResearchPdfHelper.openPdfDocument(it) },
  bookPdfFetcher: suspend (Context, Book) -> BookPdfLoadResult = { ctx, targetBook ->
    BookDownloadManager.fetchBookPdfForReading(ctx, targetBook)
  },
  bitmapCache: BoundedPdfBitmapCache? = null,
  config: NativePdfReaderConfig? = null
) {
  val context = LocalContext.current
  val profile by viewModel.studentProfile.collectAsState()
  val downloadStates by viewModel.bookDownloadStates.collectAsState()
  val currentPage by viewModel.readerPage.collectAsState()
  val zoomLevel by viewModel.readerZoom.collectAsState()
  val readerTheme by viewModel.readerTheme.collectAsState()
  val isFullScreen by viewModel.isFullScreenReader.collectAsState()

  val effectiveConfig = config ?: NativePdfReaderConfig(
    documentType = OfflineDocumentType.BOOK,
    originalDocumentId = book.id,
    externalFallbackBtnTag = if (ResearchPdfHelper.isValidPdfUrl(book.sourceUrl ?: book.resolvedPdfAccessUrl)) {
      "book_reader_open_external_fallback_btn"
    } else {
      null
    },
    isBookmarked = profile.bookmarkedBookIds.contains(book.id),
    onToggleBookmark = { viewModel.toggleBookBookmark(book.id) },
    onStartDownload = { viewModel.startBookDownload(context, book) },
    onCancelDownload = { viewModel.cancelBookDownload(book.id) },
    onOpenExternally = if (ResearchPdfHelper.isValidPdfUrl(book.sourceUrl ?: book.resolvedPdfAccessUrl)) {
      { ResearchPdfHelper.openPdfExternally(context, book.sourceUrl ?: book.resolvedPdfAccessUrl) }
    } else {
      null
    },
    onPageChanged = { page, total -> viewModel.setReaderPage(page, total, book.id) },
    onPersistReadingProgress = { page, total -> viewModel.persistReaderProgressToCloud(book.id, page, total) },
    getLastReadPage = { viewModel.getLastReadPage(book.id) }
  )

  val storageKey = remember(effectiveConfig.documentType, effectiveConfig.originalDocumentId) {
    BookDownloadManager.storageKey(effectiveConfig.documentType, effectiveConfig.originalDocumentId)
  }
  val pageBitmapCache = remember(storageKey, bitmapCache) { bitmapCache ?: BoundedPdfBitmapCache() }
  val readerScope = rememberCoroutineScope()

  val isReadOnlyMode = effectiveConfig.readerMode == PdfReaderMode.RESEARCH_READ_ONLY
  val downloadState = if (isReadOnlyMode) null else downloadStates[storageKey]
  val isDownloaded = !isReadOnlyMode && downloadState?.status == BookDownloadStatus.DOWNLOADED
  val isDownloading = !isReadOnlyMode && downloadState?.status == BookDownloadStatus.DOWNLOADING

  var reloadTrigger by remember { mutableStateOf(0) }
  var isLoadingPdf by remember { mutableStateOf(true) }
  var isReadingOfflineCopy by remember { mutableStateOf(false) }
  var pdfError by remember { mutableStateOf<String?>(null) }
  var pdfDocument by remember { mutableStateOf<PdfPageDocument?>(null) }
  var totalPages by remember { mutableStateOf(0) }
  var statusBanner by remember { mutableStateOf<String?>(null) }
  var settledZoomBucket by remember { mutableStateOf(BoundedPdfBitmapCache.quantizeZoomBucket(zoomLevel)) }

  val listState = remember(storageKey, reloadTrigger) { LazyListState() }
  var restoredInitialPage by remember(storageKey, reloadTrigger) { mutableStateOf(1) }
  var restoredScrollFraction by remember(storageKey, reloadTrigger) { mutableStateOf(0f) }
  var hasRestoredPosition by remember(storageKey, reloadTrigger) { mutableStateOf(false) }
  val lifecycleOwner = LocalLifecycleOwner.current
  val syncController = remember(storageKey) { ReadingProgressSyncController() }
  var lastObservedPage by remember(storageKey) { mutableStateOf<Int?>(null) }
  var observedPageForSync by remember(storageKey) { mutableStateOf<Int?>(null) }

  val activeVisiblePage by remember(listState, totalPages, hasRestoredPosition, restoredInitialPage) {
    derivedStateOf {
      if (totalPages <= 0) {
        1
      } else if (!hasRestoredPosition) {
        restoredInitialPage.coerceIn(1, totalPages)
      } else {
        computeDominantVisiblePage(listState, totalPages)
      }
    }
  }

  // Debounce rapid pinch-to-zoom frames so PdfRenderer only re-renders on settled quantized buckets
  LaunchedEffect(zoomLevel) {
    val bucket = BoundedPdfBitmapCache.quantizeZoomBucket(zoomLevel)
    if (bucket != settledZoomBucket) {
      delay(110L)
      settledZoomBucket = bucket
    }
  }

  // Fetch offline file or verified cached online PDF and open with native PdfRenderer
  LaunchedEffect(storageKey, book.resolvedPdfAccessUrl, reloadTrigger) {
    isLoadingPdf = true
    hasRestoredPosition = false
    pdfError = null
    pageBitmapCache.clear()

    try { pdfDocument?.close() } catch (_: Exception) {}
    pdfDocument = null
    totalPages = 0

    when (val loadResult = bookPdfFetcher(context, book)) {
      is BookPdfLoadResult.Unavailable -> {
        pdfError = loadResult.message
        isLoadingPdf = false
        return@LaunchedEffect
      }
      is BookPdfLoadResult.Ready -> {
        isReadingOfflineCopy = loadResult.isOfflineCopy
        val openResult = pdfDocumentOpener(loadResult.file)
        if (openResult.isFailure) {
          val err = openResult.exceptionOrNull()
          if (err is CancellationException) throw err
          // Only delete temporary online cache files on open error; never delete permanent offline index silently
          if (!loadResult.isOfflineCopy) {
            try { loadResult.file.delete() } catch (_: Exception) {}
          }
          pdfError = if (book.sourceType == BookSourceType.GOOGLE_DRIVE && !loadResult.isOfflineCopy) {
            GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE
          } else {
            err?.message ?: "Unable to render this PDF inside Nursing Library."
          }
          isLoadingPdf = false
          return@LaunchedEffect
        }

        val doc = openResult.getOrThrow()
        if (doc.pageCount <= 0) {
          try { doc.close() } catch (_: Exception) {}
          pdfError = "The PDF document contains no readable pages."
          isLoadingPdf = false
          return@LaunchedEffect
        }

        val savedPage = effectiveConfig.getLastReadPage().coerceIn(1, doc.pageCount)
        val initialPage = if (currentPage > 1) currentPage.coerceIn(1, doc.pageCount) else savedPage
        restoredInitialPage = initialPage
        restoredScrollFraction = if (initialPage == savedPage) {
          BookDownloadManager.getLastReadScrollFraction(storageKey)
        } else {
          0f
        }
        pdfDocument = doc
        totalPages = doc.pageCount
        lastObservedPage = initialPage
        observedPageForSync = initialPage
        syncController.onInitialPageLoaded(initialPage)
        effectiveConfig.onPageChanged(initialPage, doc.pageCount)
        isLoadingPdf = false
      }
    }
  }

  // Restore exact saved page + fractional vertical scroll position once pages compose
  LaunchedEffect(pdfDocument, totalPages, storageKey, reloadTrigger) {
    if (pdfDocument == null || totalPages <= 0 || hasRestoredPosition) return@LaunchedEffect
    val targetIndex = (restoredInitialPage - 1).coerceIn(0, totalPages - 1)
    listState.scrollToItem(targetIndex, 0)
    if (restoredScrollFraction > 0.01f) {
      withFrameNanos { }
      val laidOutSize = listState.layoutInfo.visibleItemsInfo
        .firstOrNull { it.index == targetIndex }
        ?.size
      if (laidOutSize != null && laidOutSize > 0) {
        val targetOffsetPx = (laidOutSize * restoredScrollFraction).roundToInt().coerceAtLeast(0)
        listState.scrollToItem(targetIndex, targetOffsetPx)
      }
    }
    hasRestoredPosition = true
  }

  // Track visible page continuously and persist exact reading position locally as scrolling settles.
  // Cloud Firestore writes are deferred to the ReadingProgressSyncController (10s stay, 60s min interval).
  LaunchedEffect(pdfDocument, totalPages, hasRestoredPosition, storageKey) {
    if (pdfDocument == null || totalPages <= 0 || !hasRestoredPosition) return@LaunchedEffect
    snapshotFlow {
      Triple(
        computeDominantVisiblePage(listState, totalPages),
        computeCurrentPageScrollFraction(listState),
        listState.isScrollInProgress
      )
    }.collect { (page, scrollFraction, scrolling) ->
      if (page != lastObservedPage) {
        lastObservedPage = page
        observedPageForSync = page
        effectiveConfig.onPageChanged(page, totalPages)
        syncController.onPageObserved(page, System.currentTimeMillis())
      }
      if (!scrolling) {
        BookDownloadManager.saveLastReadPosition(storageKey, page, scrollFraction, totalPages)
      }
    }
  }

  // Schedule throttled Firestore progress write when the user stays on a new page for 10s (at most 1/60s).
  val latestOnPersistReadingProgress by rememberUpdatedState(effectiveConfig.onPersistReadingProgress)
  LaunchedEffect(observedPageForSync, hasRestoredPosition, storageKey, totalPages) {
    if (!hasRestoredPosition || totalPages <= 0) return@LaunchedEffect
    while (true) {
      val waitMs = syncController.delayUntilNextEligibleWriteMs(System.currentTimeMillis()) ?: break
      if (waitMs > 0L) {
        delay(waitMs)
      }
      val pageToSync = syncController.tryCommitScheduled(System.currentTimeMillis())
      if (pageToSync != null) {
        latestOnPersistReadingProgress?.invoke(pageToSync, totalPages)
        break
      }
    }
  }

  // Flush any unsaved changed reading page when the app moves to the background.
  DisposableEffect(lifecycleOwner, storageKey, totalPages) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP && totalPages > 0 && hasRestoredPosition) {
        val currentPageToFlush = lastObservedPage ?: computeDominantVisiblePage(listState, totalPages)
        val pageToSync = syncController.flushOnExitOrBackground(currentPageToFlush, System.currentTimeMillis())
        if (pageToSync != null) {
          latestOnPersistReadingProgress?.invoke(pageToSync, totalPages)
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  // Persist final reading position and strictly release all PDF renderer descriptors & cached bitmaps on close
  DisposableEffect(storageKey, book.resolvedPdfAccessUrl, pageBitmapCache) {
    onDispose {
      if (totalPages > 0 && hasRestoredPosition) {
        val lastPage = computeDominantVisiblePage(listState, totalPages)
        val lastFraction = computeCurrentPageScrollFraction(listState)
        BookDownloadManager.saveLastReadPosition(storageKey, lastPage, lastFraction, totalPages)
        effectiveConfig.onPageChanged(lastPage, totalPages)
        val pageToSync = syncController.flushOnExitOrBackground(lastPage, System.currentTimeMillis())
        if (pageToSync != null) {
          latestOnPersistReadingProgress?.invoke(pageToSync, totalPages)
        }
      }
      pageBitmapCache.clear()
      try { pdfDocument?.close() } catch (_: Exception) {}
      pdfDocument = null
    }
  }

  val backgroundColor = when (readerTheme) {
    1 -> Color(0xFFFBF0D9)
    2 -> Color(0xFF12181F)
    else -> MaterialTheme.colorScheme.surfaceContainerLow
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(backgroundColor)
      .testTag(effectiveConfig.rootTag)
  ) {
    if (!isFullScreen) {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            IconButton(
              onClick = onBackClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_back_button")
            ) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }

            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
              Text(
                text = book.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              val modeLabel = if (!isReadOnlyMode && (isReadingOfflineCopy || isDownloaded)) "Offline PDF" else effectiveConfig.modeLabelPrefix
              val subtitleText = when {
                totalPages > 0 -> "$modeLabel • Page $activeVisiblePage of $totalPages"
                !effectiveConfig.subtitleFallback.isNullOrBlank() -> effectiveConfig.subtitleFallback
                else -> modeLabel
              }
              Text(
                text = subtitleText,
                style = MaterialTheme.typography.labelSmall,
                color = if (!isReadOnlyMode && (isReadingOfflineCopy || isDownloaded)) SageAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }

            // In-reader Download PDF / Offline status button (hidden in RESEARCH_READ_ONLY mode)
            if (!isReadOnlyMode && (book.supportsInAppPdfDownload || isDownloaded)) {
              IconButton(
                onClick = {
                  when {
                    isDownloading -> effectiveConfig.onCancelDownload()
                    !isDownloaded -> effectiveConfig.onStartDownload()
                  }
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag(effectiveConfig.downloadBtnTag)
              ) {
                when {
                  isDownloading -> CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = TealPrimary
                  )
                  isDownloaded -> Icon(
                    imageVector = Icons.Default.OfflinePin,
                    contentDescription = "Downloaded for Offline Reading",
                    tint = SageAccent
                  )
                  else -> Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = "Download PDF",
                    tint = MaterialTheme.colorScheme.primary
                  )
                }
              }
            }

            // Optional explicit Open Externally toolbar action (never auto-launched; hidden in RESEARCH_READ_ONLY mode)
            if (!isReadOnlyMode && effectiveConfig.externalBtnTag != null && effectiveConfig.onOpenExternally != null) {
              IconButton(
                onClick = {
                  effectiveConfig.onOpenExternally.invoke().onFailure { err ->
                    statusBanner = err.message ?: "Unable to open external PDF viewer."
                  }
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag(effectiveConfig.externalBtnTag)
              ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open Externally")
              }
            }

            if (effectiveConfig.isBookmarked != null && effectiveConfig.onToggleBookmark != null) {
              IconButton(
                onClick = effectiveConfig.onToggleBookmark,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("reader_bookmark_button")
              ) {
                Icon(
                  imageVector = if (effectiveConfig.isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                  contentDescription = if (effectiveConfig.isBookmarked) "Remove Bookmark" else "Bookmark",
                  tint = if (effectiveConfig.isBookmarked) AmberAlert else MaterialTheme.colorScheme.onSurface
                )
              }
            }

            IconButton(
              onClick = { viewModel.toggleFullScreenReader() },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_fullscreen_button")
            ) {
              Icon(Icons.Default.Fullscreen, contentDescription = "Full Screen")
            }
          }

          if (isDownloading) {
            val activeState = downloadState!!
            val pct = activeState.progressPercent
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                if (pct != null) {
                  LinearProgressIndicator(
                    progress = { activeState.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = TealPrimary
                  )
                  Text(
                    text = "Downloading $pct% (${BookDownloadManager.formatFileSize(activeState.downloadedBytes)} / ${BookDownloadManager.formatFileSize(activeState.totalBytes)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                } else {
                  LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = TealPrimary
                  )
                  Text(
                    text = "Downloading PDF (${BookDownloadManager.formatFileSize(activeState.downloadedBytes)} downloaded)...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
              }
            }
          }

          if (downloadState?.status == BookDownloadStatus.FAILED && !downloadState.errorMessage.isNullOrBlank()) {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Text(
                  text = downloadState.errorMessage,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.weight(1f)
                )
                TextButton(onClick = effectiveConfig.onStartDownload) {
                  Text("Retry", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                }
              }
            }
          }

          ReaderZoomAndThemeToolbar(
            zoomLevel = zoomLevel,
            readerTheme = readerTheme,
            onAdjustZoom = { viewModel.adjustReaderZoom(it) },
            onResetZoom = { viewModel.resetReaderZoom() },
            onSelectTheme = { viewModel.setReaderTheme(it) }
          )

          AnimatedVisibility(visible = statusBanner != null) {
            Surface(
              color = MaterialTheme.colorScheme.primaryContainer,
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag(effectiveConfig.statusBannerTag),
              shape = RoundedCornerShape(8.dp)
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Text(
                  text = statusBanner ?: "",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onPrimaryContainer,
                  modifier = Modifier.weight(1f)
                )
                IconButton(
                  onClick = { statusBanner = null },
                  modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                  Icon(
                    Icons.Default.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                  )
                }
              }
            }
          }
        }
      }
    }

    // Main Continuous Vertical Scrolling PDF Area
    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
    ) {
      when {
        isLoadingPdf || (pdfError == null && pdfDocument == null) -> {
          Column(
            modifier = Modifier
              .fillMaxSize()
              .padding(24.dp)
              .testTag(effectiveConfig.loadingTag),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
          ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(12.dp))
            Text(
              text = if (isReadingOfflineCopy) "Opening offline PDF..." else effectiveConfig.loadingMessage,
              style = MaterialTheme.typography.bodyMedium,
              color = if (readerTheme == 2) Color.White else MaterialTheme.colorScheme.onSurface
            )
          }
        }

        pdfError != null -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .verticalScroll(rememberScrollState())
              .padding(24.dp),
            contentAlignment = Alignment.Center
          ) {
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .testTag(effectiveConfig.errorCardTag),
              shape = RoundedCornerShape(16.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
              Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.ErrorOutline,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.error,
                  modifier = Modifier.size(44.dp)
                )
                Text(
                  text = effectiveConfig.errorTitle,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface,
                  textAlign = TextAlign.Center
                )
                Text(
                  text = pdfError ?: GoogleDriveLinkHelper.GOOGLE_DRIVE_UNAVAILABLE_MESSAGE,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  textAlign = TextAlign.Center
                )
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                  val stackErrorButtons = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.5f
                  if (stackErrorButtons) {
                    Column(
                      modifier = Modifier.fillMaxWidth(),
                      verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                      Button(
                        onClick = { reloadTrigger += 1 },
                        modifier = Modifier
                          .fillMaxWidth()
                          .defaultMinSize(minHeight = 48.dp)
                          .testTag(effectiveConfig.retryBtnTag),
                        colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                      ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Retry", fontWeight = FontWeight.Bold)
                      }
                      OutlinedButton(
                        onClick = onBackClick,
                        modifier = Modifier
                          .fillMaxWidth()
                          .defaultMinSize(minHeight = 48.dp)
                      ) {
                        Text("Back")
                      }
                    }
                  } else {
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                      OutlinedButton(
                        onClick = onBackClick,
                        modifier = Modifier
                          .weight(1f)
                          .defaultMinSize(minHeight = 48.dp)
                      ) {
                        Text("Back")
                      }
                      Button(
                        onClick = { reloadTrigger += 1 },
                        modifier = Modifier
                          .weight(1f)
                          .defaultMinSize(minHeight = 48.dp)
                          .testTag(effectiveConfig.retryBtnTag),
                        colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                      ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Retry", fontWeight = FontWeight.Bold)
                      }
                    }
                  }
                }
                if (!isReadOnlyMode && effectiveConfig.externalFallbackBtnTag != null && effectiveConfig.onOpenExternally != null) {
                  OutlinedButton(
                    onClick = {
                      effectiveConfig.onOpenExternally.invoke().onFailure { err ->
                        statusBanner = err.message ?: "No external PDF viewer available."
                      }
                    },
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag(effectiveConfig.externalFallbackBtnTag)
                  ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Externally", maxLines = 2, textAlign = TextAlign.Center)
                  }
                }
              }
            }
          }
        }

        pdfDocument != null && totalPages > 0 -> {
          ContinuousPdfViewport(
            storageKey = storageKey,
            pdfDocument = pdfDocument!!,
            totalPages = totalPages,
            listState = listState,
            activeVisiblePage = activeVisiblePage,
            zoomLevel = zoomLevel,
            settledZoomBucket = settledZoomBucket,
            pageBitmapCache = pageBitmapCache,
            viewportTag = effectiveConfig.viewportTag,
            pageSurfaceTag = effectiveConfig.pageSurfaceTag,
            onZoomChanged = { updatedZoom -> viewModel.setReaderZoomAbsolute(updatedZoom) },
            onJumpToPage = { targetPage ->
              val clampedTarget = targetPage.coerceIn(1, totalPages)
              readerScope.launch {
                listState.scrollToItem(clampedTarget - 1, 0)
                BookDownloadManager.saveLastReadPosition(storageKey, clampedTarget, 0f, totalPages)
                lastObservedPage = clampedTarget
                observedPageForSync = clampedTarget
                syncController.onPageObserved(clampedTarget, System.currentTimeMillis())
                effectiveConfig.onPageChanged(clampedTarget, totalPages)
              }
            }
          )
        }
      }

      // Floating exit-fullscreen control when full-screen reading is active
      if (isFullScreen) {
        Surface(
          onClick = { viewModel.toggleFullScreenReader() },
          shape = CircleShape,
          color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
          tonalElevation = 4.dp,
          modifier = Modifier
            .align(Alignment.TopEnd)
            .statusBarsPadding()
            .padding(12.dp)
            .minimumInteractiveComponentSize()
            .testTag("reader_exit_fullscreen_button")
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Icon(Icons.Default.FullscreenExit, contentDescription = "Exit Full Screen", modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Exit Full Screen", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderZoomAndThemeToolbar(
  zoomLevel: Float,
  readerTheme: Int,
  onAdjustZoom: (Float) -> Unit,
  onSelectTheme: (Int) -> Unit,
  onResetZoom: () -> Unit = {}
) {
  val resetZoomCd = stringResource(R.string.pdf_reader_reset_zoom_cd)
  FlowRow(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 4.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalArrangement = Arrangement.spacedBy(2.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(
        onClick = { onAdjustZoom(-0.15f) },
        enabled = zoomLevel > 0.801f,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("reader_zoom_out_button")
      ) {
        Icon(Icons.Default.ZoomOut, contentDescription = "Zoom Out", modifier = Modifier.size(18.dp))
      }
      Box(
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .clip(RoundedCornerShape(8.dp))
          .semantics { contentDescription = resetZoomCd }
          .clickable { onResetZoom() }
          .testTag("reader_zoom_label")
          .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
      ) {
        Text(
          text = "${(zoomLevel * 100).roundToInt()}%",
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          softWrap = false
        )
      }
      IconButton(
        onClick = { onAdjustZoom(0.15f) },
        enabled = zoomLevel < 2.999f,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("reader_zoom_in_button")
      ) {
        Icon(Icons.Default.ZoomIn, contentDescription = "Zoom In", modifier = Modifier.size(18.dp))
      }
    }

    Row(
      horizontalArrangement = Arrangement.spacedBy(2.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      val themeOptions = listOf(
        Triple(0, Color.White, "Light reader theme"),
        Triple(1, Color(0xFFFBF0D9), "Sepia reader theme"),
        Triple(2, Color(0xFF1E2631), "Dark reader theme")
      )
      themeOptions.forEach { (idx, dotColor, label) ->
        Box(
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .semantics { contentDescription = label }
            .clickable { onSelectTheme(idx) }
            .testTag("reader_theme_dot_$idx"),
          contentAlignment = Alignment.Center
        ) {
          Box(
            modifier = Modifier
              .size(24.dp)
              .clip(CircleShape)
              .background(dotColor)
              .border(
                width = if (readerTheme == idx) 2.dp else 1.dp,
                color = if (readerTheme == idx) TealPrimary else Color.Gray,
                shape = CircleShape
              )
          )
        }
      }
    }
  }
}

@Composable
internal fun ReaderBottomPageNavigation(
  currentPage: Int,
  totalPages: Int,
  onPageChange: (Int) -> Unit
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .navigationBarsPadding(),
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 3.dp
  ) {
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
      val stackNavControls = maxWidth < 360.dp || LocalDensity.current.fontScale >= 1.5f
      if (stackNavControls) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
          ) {
            Text(
              text = "Page $currentPage of $totalPages",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("reader_page_label")
            )
            if (totalPages > 1) {
              Slider(
                value = currentPage.toFloat(),
                onValueChange = { onPageChange(it.toInt()) },
                valueRange = 1f..totalPages.toFloat(),
                steps = (totalPages - 2).coerceAtLeast(0),
                modifier = Modifier.fillMaxWidth()
              )
            }
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Button(
              onClick = { if (currentPage > 1) onPageChange(currentPage - 1) },
              enabled = currentPage > 1,
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("reader_prev_button"),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
              )
            ) {
              Icon(Icons.Default.ChevronLeft, contentDescription = "Previous Page")
              Spacer(modifier = Modifier.width(2.dp))
              Text("Prev", maxLines = 1)
            }
            Button(
              onClick = { if (currentPage < totalPages) onPageChange(currentPage + 1) },
              enabled = currentPage < totalPages,
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("reader_next_button"),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
              )
            ) {
              Text("Next", maxLines = 1)
              Spacer(modifier = Modifier.width(2.dp))
              Icon(Icons.Default.ChevronRight, contentDescription = "Next Page")
            }
          }
        }
      } else {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Button(
            onClick = {
              if (currentPage > 1) onPageChange(currentPage - 1)
            },
            enabled = currentPage > 1,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("reader_prev_button"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            colors = ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary
            )
          ) {
            Icon(Icons.Default.ChevronLeft, contentDescription = "Previous Page")
            Spacer(modifier = Modifier.width(2.dp))
            Text("Prev", maxLines = 1)
          }

          Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally
          ) {
            Text(
              text = "Page $currentPage of $totalPages",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("reader_page_label")
            )
            if (totalPages > 1) {
              Slider(
                value = currentPage.toFloat(),
                onValueChange = { onPageChange(it.toInt()) },
                valueRange = 1f..totalPages.toFloat(),
                steps = (totalPages - 2).coerceAtLeast(0),
                modifier = Modifier.fillMaxWidth()
              )
            }
          }

          Button(
            onClick = {
              if (currentPage < totalPages) onPageChange(currentPage + 1)
            },
            enabled = currentPage < totalPages,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("reader_next_button"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            colors = ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary
            )
          ) {
            Text("Next", maxLines = 1)
            Spacer(modifier = Modifier.width(2.dp))
            Icon(Icons.Default.ChevronRight, contentDescription = "Next Page")
          }
        }
      }
    }
  }
}

/**
 * Read-only in-app PDF Reader for Research Papers delegating to the shared [NativeBookPdfReaderContent]
 * engine in [PdfReaderMode.RESEARCH_READ_ONLY].
 * Supports scrolling, pinch-to-zoom, zoom buttons, page navigation, reader themes, full-screen,
 * bookmarking, and loading/error states using app-private temporary cache only.
 * Exposes NO download, external-open, browser, share, print, or export actions.
 */
@Composable
fun ResearchPaperPdfReaderScreen(
  paperId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  pdfDocumentOpener: suspend (File) -> Result<PdfPageDocument> = { ResearchPdfHelper.openPdfDocument(it) },
  pdfFetcher: (suspend (Context, String, String?) -> Result<File>)? = null,
  bitmapCache: BoundedPdfBitmapCache? = null
) {
  val papers by viewModel.researchPapers.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val paper = papers.find { it.id == paperId }

  if (paper == null || !paper.hasValidPdf) {
    Log.w("ResearchPdfReader", "Unavailable PDF for paperId=$paperId found=${paper != null} pdfUrl='${paper?.pdfUrl}'")
    Scaffold(
      topBar = {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          tonalElevation = 2.dp,
          modifier = Modifier.fillMaxWidth().statusBarsPadding()
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            IconButton(
              onClick = onBackClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_back_button")
            ) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Reader")
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = paper?.title ?: "Research Paper",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }
      }
    ) { innerPadding ->
      Box(
        modifier = modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .padding(innerPadding)
          .verticalScroll(rememberScrollState())
          .padding(24.dp),
        contentAlignment = Alignment.Center
      ) {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surfaceVariant,
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 460.dp)
            .testTag("research_reader_pdf_unavailable")
        ) {
          Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Icon(
              imageVector = Icons.Default.PictureAsPdf,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(44.dp)
            )
            Text(
              text = "PDF not available",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = "No full-text PDF document is attached to this research paper.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
            Button(
              onClick = onBackClick,
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
              Text("Return to Research Papers")
            }
          }
        }
      }
    }
    return
  }

  val readerBook = remember(paper) { paper.toReaderBook() }
  val isSaved = profile.savedPaperIds.contains(paper.id)
  val readOnlyLabel = stringResource(id = R.string.research_reader_mode_label)

  val unifiedFetcher: suspend (Context, Book) -> BookPdfLoadResult = remember(paper, pdfFetcher) {
    { ctx, _ ->
      if (pdfFetcher != null) {
        val result = pdfFetcher(ctx, paper.id, paper.resolvedPdfAccessUrl ?: paper.pdfUrl)
        result.fold(
          onSuccess = { file -> BookPdfLoadResult.Ready(file = file, isOfflineCopy = false) },
          onFailure = { err ->
            BookPdfLoadResult.Unavailable(
              err.message ?: "Unable to load PDF document. Check your connection or tap Retry."
            )
          }
        )
      } else {
        BookDownloadManager.fetchResearchPaperPdfForReading(ctx, paper)
      }
    }
  }

  NativeBookPdfReaderContent(
    book = readerBook,
    viewModel = viewModel,
    onBackClick = onBackClick,
    modifier = modifier,
    pdfDocumentOpener = pdfDocumentOpener,
    bookPdfFetcher = unifiedFetcher,
    bitmapCache = bitmapCache,
    config = NativePdfReaderConfig(
      readerMode = PdfReaderMode.RESEARCH_READ_ONLY,
      documentType = OfflineDocumentType.RESEARCH_PAPER,
      originalDocumentId = paper.id,
      modeLabelPrefix = readOnlyLabel,
      subtitleFallback = "$readOnlyLabel • ${paper.journal}",
      loadingMessage = "Loading research paper PDF...",
      errorTitle = "Unable to Open PDF In-App",
      rootTag = "native_research_pdf_reader",
      loadingTag = "research_reader_loading",
      errorCardTag = "research_reader_error_card",
      retryBtnTag = "research_reader_retry_btn",
      downloadBtnTag = "research_reader_download_btn",
      viewportTag = "research_reader_viewport",
      pageSurfaceTag = "research_reader_page_surface",
      externalBtnTag = null,
      externalFallbackBtnTag = null,
      statusBannerTag = "research_reader_status_banner",
      isBookmarked = isSaved,
      onToggleBookmark = { viewModel.togglePaperBookmark(paper.id) },
      onStartDownload = {},
      onCancelDownload = {},
      onOpenExternally = null,
      onPageChanged = { page, total -> viewModel.setResearchReaderPage(page, total, paper.id) },
      getLastReadPage = { viewModel.getLastReadPage(OfflineDocumentType.RESEARCH_PAPER, paper.id) }
    )
  )
}
