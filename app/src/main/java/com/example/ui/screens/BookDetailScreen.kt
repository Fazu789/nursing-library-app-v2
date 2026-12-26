package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.BookDownloadManager
import com.example.data.BookDownloadStatus
import com.example.data.BookSourceType
import com.example.data.PdfVerificationStatus
import com.example.data.ResearchPdfHelper
import com.example.ui.NursingViewModel
import com.example.ui.components.ExternalOpenActionButton
import com.example.ui.theme.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
  bookId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onReadBook: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val books by viewModel.books.collectAsState()
  val downloadedBooks by viewModel.downloadedBooks.collectAsState()
  val downloadStates by viewModel.bookDownloadStates.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val bookDetailNavState by viewModel.bookDetailNavigationState.collectAsState()
  val book = books.find { it.id == bookId }
    ?: downloadedBooks.find { it.bookId == bookId }?.toOfflineBook()
  if (book == null) {
    Scaffold(
      topBar = {
        TopAppBar(
          title = {
            Text(
              text = "Book Details",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          },
          navigationIcon = {
            IconButton(
              onClick = onBackClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("book_detail_back_button")
            ) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          }
        )
      }
    ) { innerPadding ->
      Box(
        modifier = modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .padding(innerPadding)
          .padding(24.dp),
        contentAlignment = Alignment.Center
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Text(
            text = "Book details unavailable",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
          )
          Text(
            text = "This book may have been removed or is still syncing.",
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

  val isBookmarked = profile.bookmarkedBookIds.contains(book.id)
  val downloadState = downloadStates[book.id]
  val dlStatus = downloadState?.status ?: BookDownloadStatus.NOT_DOWNLOADED
  val isDownloaded = dlStatus == BookDownloadStatus.DOWNLOADED
  val isDownloading = dlStatus == BookDownloadStatus.DOWNLOADING
  val isDownloadFailed = dlStatus == BookDownloadStatus.FAILED
  val hasUsableOfflineCopy = isDownloaded || (downloadState?.hasExistingOfflineCopy == true)
  val lastReadPage = remember(book.id, dlStatus) { viewModel.getLastReadPage(book.id) }
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()

  val snackbarHostState = remember { SnackbarHostState() }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbarHostState) },
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = "Book Details",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("book_detail_back_button")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          IconButton(
            onClick = { viewModel.toggleBookBookmark(book.id) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("book_detail_bookmark_action")
          ) {
            Icon(
              imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
              contentDescription = "Bookmark",
              tint = if (isBookmarked) AmberAlert else MaterialTheme.colorScheme.onSurface
            )
          }
        }
      )
    }
  ) { innerPadding ->
    val normalizedBookId = book.id.trim()
    val savedBookScroll = bookDetailNavState.scrollFor(normalizedBookId)
    val detailListState = key(normalizedBookId) {
      rememberLazyListState(
        initialFirstVisibleItemIndex = savedBookScroll.firstVisibleItemIndex,
        initialFirstVisibleItemScrollOffset = savedBookScroll.firstVisibleItemScrollOffset
      )
    }
    LaunchedEffect(detailListState, normalizedBookId) {
      snapshotFlow {
        detailListState.firstVisibleItemIndex to detailListState.firstVisibleItemScrollOffset
      }
        .distinctUntilChanged()
        .collect { (index, offset) ->
          viewModel.saveBookDetailScroll(normalizedBookId, index, offset)
        }
    }
    DisposableEffect(detailListState, normalizedBookId) {
      onDispose {
        viewModel.saveBookDetailScroll(
          normalizedBookId,
          detailListState.firstVisibleItemIndex,
          detailListState.firstVisibleItemScrollOffset
        )
      }
    }

    LazyColumn(
      state = detailListState,
      modifier = modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(innerPadding)
        .testTag("book_detail_list"),
      contentPadding = PaddingValues(16.dp)
    ) {
      // Book Hero Header Card
      item {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
          Column(modifier = Modifier.padding(18.dp)) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
              val stackHero = maxWidth < 250.dp || LocalDensity.current.fontScale >= 1.5f

              @Composable
              fun BookCoverBox() {
                Box(
                  modifier = Modifier
                    .width(110.dp)
                    .height(155.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                      Brush.verticalGradient(
                        colors = listOf(Color(book.primaryColorHex), Color(book.secondaryColorHex))
                      )
                    )
                    .padding(8.dp),
                  contentAlignment = Alignment.Center
                ) {
                  Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                  ) {
                    Surface(
                      color = Color.Black.copy(alpha = 0.35f),
                      shape = RoundedCornerShape(4.dp)
                    ) {
                      Text(
                        text = book.edition,
                        color = Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                      )
                    }
                    Text(
                      text = book.title,
                      color = Color.White,
                      fontSize = 11.sp,
                      fontWeight = FontWeight.Bold,
                      maxLines = 3,
                      overflow = TextOverflow.Ellipsis
                    )
                    Text(
                      text = "PDF VERIFIED",
                      color = Color.White.copy(alpha = 0.85f),
                      fontSize = 8.sp,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis
                    )
                  }
                }
              }

              @Composable
              fun BookMetadataColumn(colModifier: Modifier) {
                Column(
                  modifier = colModifier,
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = book.categoryName,
                      color = MaterialTheme.colorScheme.onPrimaryContainer,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }

                  Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                  )

                  Text(
                    text = "By ${book.author}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )

                  Text(
                    text = "Publisher: ${book.publisher}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                  )

                  Text(
                    text = "Edition: ${book.edition} (${book.year})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                  )

                  Text(
                    text = "Pages: ${book.pages} • ISBN: ${book.isbn}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                  )

                  if (!book.fileSize.isNullOrBlank()) {
                    Text(
                      text = "File Size: ${book.fileSize}",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.outline
                    )
                  }

                  if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
                    Text(
                      text = "Source: Google Drive (${book.fileFormat}) • ${book.language}",
                      style = MaterialTheme.typography.labelSmall,
                      color = TealPrimary,
                      fontWeight = FontWeight.SemiBold
                    )
                    if (book.verificationStatus != PdfVerificationStatus.UNVERIFIED) {
                      Text(
                        text = "Link Status: ${book.verificationStatus.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (book.verificationStatus == PdfVerificationStatus.PDF_VERIFIED) SageAccent else MaterialTheme.colorScheme.onSurfaceVariant
                      )
                    }
                  }
                }
              }

              if (stackHero) {
                Column(
                  modifier = Modifier.fillMaxWidth(),
                  verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                  Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                  ) {
                    BookCoverBox()
                  }
                  BookMetadataColumn(Modifier.fillMaxWidth())
                }
              } else {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                  BookCoverBox()
                  BookMetadataColumn(Modifier.weight(1f))
                }
              }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Action Buttons: open in-app PDF reader and manage offline download
            run {
              val readLabel = when {
                hasUsableOfflineCopy && lastReadPage > 1 -> "Read Offline (Pg $lastReadPage)"
                hasUsableOfflineCopy -> "Read Offline"
                lastReadPage > 1 -> "Continue Reading (Pg $lastReadPage)"
                else -> "Read Book (PDF)"
              }
              val canDownload = book.supportsInAppPdfDownload

              BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackButtons = maxWidth < 330.dp || LocalDensity.current.fontScale >= 1.4f
                if (stackButtons) {
                  Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    Button(
                      onClick = { onReadBook(book.id) },
                      modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("book_detail_read_button"),
                      shape = RoundedCornerShape(10.dp),
                      colors = ButtonDefaults.buttonColors(containerColor = if (hasUsableOfflineCopy) SageAccent else TealPrimary)
                    ) {
                      Icon(if (hasUsableOfflineCopy) Icons.Default.OfflinePin else Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                      Spacer(modifier = Modifier.width(8.dp))
                      Text(readLabel, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    }

                    if (canDownload) {
                      OutlinedButton(
                        onClick = {
                          when {
                            isDownloading -> viewModel.cancelBookDownload(book.id)
                            isDownloaded -> viewModel.deleteBookDownload(context, book.id)
                            else -> viewModel.startBookDownload(context, book)
                          }
                        },
                        modifier = Modifier
                          .fillMaxWidth()
                          .defaultMinSize(minHeight = 48.dp)
                          .testTag("book_detail_download_button"),
                        shape = RoundedCornerShape(10.dp)
                      ) {
                        Icon(
                          imageVector = when {
                            isDownloading -> Icons.Default.Close
                            isDownloaded -> Icons.Default.DeleteOutline
                            isDownloadFailed -> Icons.Default.Refresh
                            else -> Icons.Default.Download
                          },
                          contentDescription = null,
                          modifier = Modifier.size(18.dp),
                          tint = if (isDownloaded) RoseAlert else MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                          text = when {
                            isDownloading -> "Cancel Download"
                            isDownloaded -> "Delete Offline Copy"
                            isDownloadFailed -> "Retry Download"
                            else -> "Download Book"
                          },
                          textAlign = TextAlign.Center
                        )
                      }
                    }
                  }
                } else {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                  ) {
                    Button(
                      onClick = { onReadBook(book.id) },
                      modifier = Modifier
                        .weight(1.3f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("book_detail_read_button"),
                      shape = RoundedCornerShape(10.dp),
                      colors = ButtonDefaults.buttonColors(containerColor = if (hasUsableOfflineCopy) SageAccent else TealPrimary)
                    ) {
                      Icon(if (hasUsableOfflineCopy) Icons.Default.OfflinePin else Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text(
                        text = readLabel,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis
                      )
                    }

                    if (canDownload) {
                      OutlinedButton(
                        onClick = {
                          when {
                            isDownloading -> viewModel.cancelBookDownload(book.id)
                            isDownloaded -> viewModel.deleteBookDownload(context, book.id)
                            else -> viewModel.startBookDownload(context, book)
                          }
                        },
                        modifier = Modifier
                          .weight(1f)
                          .defaultMinSize(minHeight = 48.dp)
                          .testTag("book_detail_download_button"),
                        shape = RoundedCornerShape(10.dp)
                      ) {
                        Icon(
                          imageVector = when {
                            isDownloading -> Icons.Default.Close
                            isDownloaded -> Icons.Default.DeleteOutline
                            isDownloadFailed -> Icons.Default.Refresh
                            else -> Icons.Default.Download
                          },
                          contentDescription = null,
                          modifier = Modifier.size(18.dp),
                          tint = if (isDownloaded) RoseAlert else MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                          text = when {
                            isDownloading -> "Cancel"
                            isDownloaded -> "Delete Copy"
                            isDownloadFailed -> "Retry"
                            else -> "Download"
                          },
                          maxLines = 2,
                          textAlign = TextAlign.Center,
                          overflow = TextOverflow.Ellipsis
                        )
                      }
                    }
                  }
                }
              }
            }

            val externalReadUrl = book.resolvedExternalReadUrl
            if (externalReadUrl != null) {
              Spacer(modifier = Modifier.height(4.dp))
              val readExternalErrorFallback = stringResource(id = R.string.book_detail_read_external_error)
              ExternalOpenActionButton(
                label = stringResource(id = R.string.book_detail_read_external),
                onClick = {
                  ResearchPdfHelper.openPdfExternally(context, externalReadUrl).onFailure { err ->
                    coroutineScope.launch {
                      snackbarHostState.showSnackbar(err.message ?: readExternalErrorFallback)
                    }
                  }
                },
                modifier = Modifier.testTag("book_detail_read_external_button")
              )
            }

            if (isDownloading && downloadState != null) {
                Spacer(modifier = Modifier.height(10.dp))
                val pct = downloadState.progressPercent
                if (pct != null && downloadState.totalBytes > 0L) {
                  LinearProgressIndicator(
                    progress = { downloadState.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = TealPrimary
                  )
                  Spacer(modifier = Modifier.height(4.dp))
                  Text(
                    text = "Downloading PDF: $pct% (${BookDownloadManager.formatFileSize(downloadState.downloadedBytes)} / ${BookDownloadManager.formatFileSize(downloadState.totalBytes)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("book_detail_download_progress_label")
                  )
                } else {
                  LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = TealPrimary)
                  Spacer(modifier = Modifier.height(4.dp))
                  Text(
                    text = "Downloading PDF (${BookDownloadManager.formatFileSize(downloadState.downloadedBytes)} downloaded)...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("book_detail_download_progress_label")
                  )
                }
              } else if (isDownloaded) {
                Spacer(modifier = Modifier.height(8.dp))
                val downloadedSizeBytes = downloadedBooks.find { it.bookId == book.id }?.fileSizeBytes
                  ?: downloadState?.totalBytes
                  ?: 0L
                Surface(
                  color = SageAccent.copy(alpha = 0.12f),
                  shape = RoundedCornerShape(6.dp),
                  modifier = Modifier.fillMaxWidth()
                ) {
                  Text(
                    text = "Saved in private app storage (${BookDownloadManager.formatFileSize(downloadedSizeBytes)}). Available offline in My Downloads without an internet connection.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp)
                  )
                }
              } else if (isDownloadFailed && !downloadState?.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                  color = MaterialTheme.colorScheme.errorContainer,
                  shape = RoundedCornerShape(6.dp),
                  modifier = Modifier.fillMaxWidth()
                ) {
                  Text(
                    text = downloadState?.errorMessage.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                      .padding(8.dp)
                      .testTag("book_detail_download_error_label")
                  )
                }
              }
          }
        }
      }

      // Book Description Section
      item {
        Spacer(modifier = Modifier.height(16.dp))
        Text(
          text = "Overview & Clinical Scope",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(8.dp))
        Card(
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
          Text(
            text = book.description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(14.dp)
          )
        }
      }

      // Table of Contents Section
      if (book.tableOfContents.isNotEmpty()) {
        item {
          Spacer(modifier = Modifier.height(16.dp))
          Text(
            text = "Table of Contents",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
          )
          Spacer(modifier = Modifier.height(8.dp))
          Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
          ) {
            Column(modifier = Modifier.padding(14.dp)) {
              book.tableOfContents.forEachIndexed { index, chapter ->
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                  verticalAlignment = Alignment.Top
                ) {
                  Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = "${index + 1}",
                      color = MaterialTheme.colorScheme.onPrimaryContainer,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                  Spacer(modifier = Modifier.width(10.dp))
                  Text(
                    text = chapter,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                  )
                }
                if (index < book.tableOfContents.size - 1) {
                  HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
              }
            }
          }
        }
      }

      // Quick CTA
      item {
        Spacer(modifier = Modifier.height(20.dp))
        Button(
          onClick = { onReadBook(book.id) },
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
          shape = RoundedCornerShape(10.dp),
          colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
        ) {
          Text("Open Interactive Reader", fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}
