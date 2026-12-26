package com.example.ui.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.example.R
import com.example.data.BookDownloadManager
import com.example.data.BookDownloadStatus
import com.example.data.CompetitiveBook
import com.example.data.CompetitiveBooksCatalog
import com.example.data.CompetitiveExamCategory
import com.example.data.OfflineFileCheck
import com.example.data.PdfVerificationStatus
import com.example.data.ResearchPdfHelper
import com.example.data.SectionContentState
import com.example.data.SectionContentVisibility
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.components.ExternalOpenActionButton
import com.example.ui.theme.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Renders a Competitive Book cover image via Coil when [CompetitiveBook.resolvedCoverImageUrl] is available,
 * and gracefully falls back to a distinct Material 3 gradient book cover when absent or while loading.
 */
@Composable
fun CompetitiveBookCoverView(
  book: CompetitiveBook,
  width: Dp,
  height: Dp,
  modifier: Modifier = Modifier,
  cornerRadius: Dp = 10.dp
) {
  val palette = remember(book.id) { CompetitiveBooksCatalog.coverPaletteForId(book.id) }
  val coverUrl = book.resolvedCoverImageUrl

  val fallbackCover: @Composable () -> Unit = {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(
          Brush.linearGradient(
            colors = listOf(Color(palette.first), Color(palette.second))
          )
        )
        .padding(8.dp),
      contentAlignment = Alignment.Center
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Icon(
          imageVector = Icons.Default.School,
          contentDescription = null,
          tint = Color.White.copy(alpha = 0.92f),
          modifier = Modifier.size(if (width >= 96.dp) 30.dp else 22.dp)
        )
        Text(
          text = book.title,
          style = if (width >= 96.dp) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.Bold,
          color = Color.White,
          textAlign = TextAlign.Center,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis
        )
      }
    }
  }

  Surface(
    modifier = modifier
      .width(width)
      .height(height)
      .clip(RoundedCornerShape(cornerRadius)),
    shape = RoundedCornerShape(cornerRadius),
    tonalElevation = 2.dp
  ) {
    if (!coverUrl.isNullOrBlank()) {
      SubcomposeAsyncImage(
        model = coverUrl,
        contentDescription = "${book.title} cover image",
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
        loading = { fallbackCover() },
        error = { fallbackCover() }
      )
    } else {
      fallbackCover()
    }
  }
}

/**
 * Dedicated Student & Teacher Competitive Books catalog screen.
 * Completely separated from the INC B.Sc. Nursing semester `/books` catalog.
 *
 * Features:
 * - Published-only visibility (drafts never shown)
 * - Real-time search across title, author, edition, publisher, description, and exam categories
 * - Dynamic exam category filters (9 defaults + Firestore-managed custom categories)
 * - Bookmarks filter toggle & per-book bookmark toggle
 * - Dynamic Firebase-driven Coming Soon state (ONLY shown when zero published books exist)
 * - Preserves search query, selected filters, and scroll position across detail / reader back navigation
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CompetitiveBooksScreen(
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onOpenBookDetail: (String) -> Unit,
  onReadBook: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val allCompetitiveBooks by viewModel.competitiveBooks.collectAsState()
  val isLoading by viewModel.isLoadingCompetitiveBooks.collectAsState()
  val loadError by viewModel.competitiveBooksError.collectAsState()
  val allExamCategories by viewModel.competitiveExamCategories.collectAsState()
  val navState by viewModel.competitiveBooksNavigationState.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val downloadedBooks by viewModel.downloadedBooks.collectAsState()
  val downloadStates by viewModel.bookDownloadStates.collectAsState()
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()

  LaunchedEffect(Unit) {
    viewModel.refreshCompetitiveBooks()
    viewModel.refreshCompetitiveExamCategories()
  }

  val activeCategories = remember(allExamCategories) {
    CompetitiveBooksCatalog.activeCategories(allExamCategories)
  }

  val allPublishedBooks = remember(allCompetitiveBooks) {
    SectionContentVisibility.publishedCompetitiveBooks(allCompetitiveBooks)
  }

  val categoryScopedPublishedBooks = remember(allCompetitiveBooks, navState.selectedCategoryId) {
    SectionContentVisibility.publishedCompetitiveBooks(
      books = allCompetitiveBooks,
      categoryId = navState.selectedCategoryId
    )
  }

  val sectionState = SectionContentVisibility.resolveState(
    publishedCount = categoryScopedPublishedBooks.size,
    isLoading = isLoading,
    errorMessage = loadError
  )

  val filteredBooks = remember(
    categoryScopedPublishedBooks,
    navState.searchQuery,
    navState.onlyBookmarked,
    profile.bookmarkedBookIds,
    allExamCategories
  ) {
    val q = navState.searchQuery.trim()
    categoryScopedPublishedBooks.filter { book ->
      val matchesBookmark = !navState.onlyBookmarked || profile.bookmarkedBookIds.contains(book.id)
      if (!matchesBookmark) return@filter false
      if (q.isEmpty()) return@filter true
      val catNames = CompetitiveBooksCatalog.resolveCategoryNames(book.examCategoryIds, allExamCategories)
      book.title.contains(q, ignoreCase = true) ||
        book.author.contains(q, ignoreCase = true) ||
        book.edition.contains(q, ignoreCase = true) ||
        book.publisher.contains(q, ignoreCase = true) ||
        book.description.contains(q, ignoreCase = true) ||
        catNames.any { it.contains(q, ignoreCase = true) }
    }
  }

  val categoryRowState = rememberLazyListState(
    initialFirstVisibleItemIndex = navState.categoryChipsScroll.firstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = navState.categoryChipsScroll.firstVisibleItemScrollOffset
  )
  LaunchedEffect(categoryRowState) {
    snapshotFlow {
      categoryRowState.firstVisibleItemIndex to categoryRowState.firstVisibleItemScrollOffset
    }.distinctUntilChanged().collect { (index, offset) ->
      viewModel.saveCompetitiveBooksCategoryChipsScroll(index, offset)
    }
  }

  val listState = rememberLazyListState(
    initialFirstVisibleItemIndex = navState.listScroll.firstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = navState.listScroll.firstVisibleItemScrollOffset
  )
  LaunchedEffect(listState) {
    snapshotFlow {
      listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
    }.distinctUntilChanged().collect { (index, offset) ->
      viewModel.saveCompetitiveBooksListScroll(index, offset)
    }
  }
  DisposableEffect(listState) {
    onDispose {
      viewModel.saveCompetitiveBooksListScroll(
        listState.firstVisibleItemIndex,
        listState.firstVisibleItemScrollOffset
      )
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = stringResource(id = R.string.competitive_books_title),
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = when {
                allPublishedBooks.isNotEmpty() -> "${allPublishedBooks.size} Published Exam Prep ${if (allPublishedBooks.size == 1) "Book" else "Books"}"
                isLoading -> stringResource(id = R.string.section_syncing_label)
                loadError != null -> stringResource(id = R.string.section_unavailable_label)
                else -> stringResource(id = R.string.competitive_books_subtitle)
              },
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("competitive_books_back_btn")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(id = R.string.cd_navigate_back)
            )
          }
        },
        actions = {
          IconButton(
            onClick = {
              coroutineScope.launch {
                viewModel.refreshCompetitiveBooks()
                viewModel.refreshCompetitiveExamCategories()
              }
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("competitive_books_refresh_btn")
          ) {
            Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = "Refresh Competitive Books"
            )
          }
        }
      )
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .background(MaterialTheme.colorScheme.background)
    ) {
      // Search bar
      OutlinedTextField(
        value = navState.searchQuery,
        onValueChange = { viewModel.setCompetitiveBooksSearchQuery(it) },
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 8.dp)
          .testTag("competitive_books_search_field"),
        placeholder = {
          Text(
            text = stringResource(id = R.string.competitive_books_search_placeholder),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
          if (navState.searchQuery.isNotEmpty()) {
            IconButton(
              onClick = { viewModel.setCompetitiveBooksSearchQuery("") },
              modifier = Modifier.testTag("competitive_books_clear_search_btn")
            ) {
              Icon(Icons.Default.Close, contentDescription = "Clear search")
            }
          }
        },
        singleLine = true,
        shape = RoundedCornerShape(14.dp)
      )

      // Exam Category & Bookmark Filter Chips
      LazyRow(
        state = categoryRowState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("competitive_books_category_row")
      ) {
        item(key = "cat_all") {
          FilterChip(
            selected = navState.selectedCategoryId == null,
            onClick = { viewModel.setCompetitiveBooksSelectedCategory(null) },
            label = {
              Text(
                text = "All Exams (${allPublishedBooks.size})",
                maxLines = 1,
                softWrap = false
              )
            },
            modifier = Modifier.testTag("competitive_cat_chip_ALL")
          )
        }
        item(key = "filter_bookmarked") {
          val bookmarkedCount = remember(allPublishedBooks, profile.bookmarkedBookIds) {
            allPublishedBooks.count { profile.bookmarkedBookIds.contains(it.id) }
          }
          FilterChip(
            selected = navState.onlyBookmarked,
            onClick = { viewModel.setCompetitiveBooksOnlyBookmarked(!navState.onlyBookmarked) },
            leadingIcon = {
              Icon(
                imageVector = if (navState.onlyBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
            },
            label = {
              Text(
                text = "Bookmarked ($bookmarkedCount)",
                maxLines = 1,
                softWrap = false
              )
            },
            modifier = Modifier.testTag("competitive_filter_bookmarked")
          )
        }
        items(activeCategories, key = { it.id }) { category ->
          val count = remember(allPublishedBooks, category.id) {
            allPublishedBooks.count { it.examCategoryIds.contains(category.id) }
          }
          FilterChip(
            selected = navState.selectedCategoryId == category.id,
            onClick = {
              val next = if (navState.selectedCategoryId == category.id) null else category.id
              viewModel.setCompetitiveBooksSelectedCategory(next)
            },
            label = {
              Text(
                text = if (count > 0) "${category.shortLabel} ($count)" else category.shortLabel,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
              )
            },
            modifier = Modifier.testTag("competitive_cat_chip_${category.id}")
          )
        }
      }

      Spacer(modifier = Modifier.height(4.dp))

      when (sectionState) {
        is SectionContentState.Loading -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .verticalScroll(rememberScrollState())
              .padding(24.dp)
              .testTag("competitive_books_loading_state"),
            contentAlignment = Alignment.Center
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
              Text(
                text = stringResource(id = R.string.competitive_books_loading_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
              )
            }
          }
        }

        is SectionContentState.Error -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .verticalScroll(rememberScrollState())
              .padding(24.dp)
              .testTag("competitive_books_error_state"),
            contentAlignment = Alignment.Center
          ) {
            Card(
              modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
              shape = RoundedCornerShape(16.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
              Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.CloudOff,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.size(36.dp)
                )
                Text(
                  text = stringResource(id = R.string.competitive_books_error_title),
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  textAlign = TextAlign.Center
                )
                Text(
                  text = sectionState.message,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  textAlign = TextAlign.Center
                )
                Button(
                  onClick = {
                    coroutineScope.launch {
                      viewModel.refreshCompetitiveBooks()
                      viewModel.refreshCompetitiveExamCategories()
                    }
                  },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("competitive_books_retry_btn")
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Retry")
                }
              }
            }
          }
        }

        is SectionContentState.Empty -> {
          val selectedCategoryObj = remember(navState.selectedCategoryId, allExamCategories) {
            navState.selectedCategoryId?.let { id -> allExamCategories.find { it.id == id } }
          }
          Box(
            modifier = Modifier
              .fillMaxSize()
              .verticalScroll(rememberScrollState())
              .padding(24.dp)
              .testTag("competitive_books_coming_soon_banner"),
            contentAlignment = Alignment.Center
          ) {
            Card(
              modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
              shape = RoundedCornerShape(20.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
              Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                Surface(
                  color = AmberAlert.copy(alpha = 0.16f),
                  shape = RoundedCornerShape(20.dp)
                ) {
                  Text(
                    text = stringResource(id = R.string.section_coming_soon_badge),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = AmberAlert,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                  )
                }
                Box(
                  modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                  contentAlignment = Alignment.Center
                ) {
                  Icon(
                    imageVector = Icons.Default.School,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(30.dp)
                  )
                }
                Text(
                  text = selectedCategoryObj?.let { "${it.name} — Coming Soon" }
                    ?: stringResource(id = R.string.competitive_books_coming_soon_title),
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  textAlign = TextAlign.Center,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = if (selectedCategoryObj != null) {
                    stringResource(id = R.string.competitive_books_category_coming_soon_subtitle)
                  } else {
                    stringResource(id = R.string.competitive_books_coming_soon_subtitle)
                  },
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  textAlign = TextAlign.Center
                )
                if (selectedCategoryObj != null && allPublishedBooks.isNotEmpty()) {
                  OutlinedButton(
                    onClick = { viewModel.setCompetitiveBooksSelectedCategory(null) },
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("competitive_books_show_all_btn")
                  ) {
                    Text("View All Competitive Books (${allPublishedBooks.size})")
                  }
                }
              }
            }
          }
        }

        is SectionContentState.HasContent -> {
          if (filteredBooks.isEmpty()) {
            Box(
              modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
                .testTag("competitive_books_search_empty"),
              contentAlignment = Alignment.Center
            ) {
              Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.SearchOff,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.outline,
                  modifier = Modifier.size(48.dp)
                )
                Text(
                  text = if (navState.onlyBookmarked) {
                    "No bookmarked competitive books match your filters"
                  } else {
                    "No competitive books match \"${navState.searchQuery.trim()}\""
                  },
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  textAlign = TextAlign.Center
                )
                OutlinedButton(
                  onClick = { viewModel.resetCompetitiveBooksFilters() },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("competitive_books_reset_filters_btn")
                ) {
                  Text("Clear Filters")
                }
              }
            }
          } else {
            LazyColumn(
              state = listState,
              modifier = Modifier
                .fillMaxSize()
                .testTag("competitive_books_list"),
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              items(filteredBooks, key = { it.id }) { book ->
                val isBookmarked = profile.bookmarkedBookIds.contains(book.id)
                val downloadState = downloadStates[book.offlineStorageKey]
                val isOfflineReady = remember(book.offlineStorageKey, downloadedBooks, downloadState) {
                  BookDownloadManager.isBookDownloadedAndValid(context, book.offlineStorageKey)
                }
                val categoryNames = remember(book.examCategoryIds, allExamCategories) {
                  CompetitiveBooksCatalog.resolveCategoryNames(book.examCategoryIds, allExamCategories)
                }

                CompetitiveBookListCard(
                  book = book,
                  categoryNames = categoryNames,
                  isBookmarked = isBookmarked,
                  isOfflineReady = isOfflineReady,
                  isDownloading = downloadState?.status == BookDownloadStatus.DOWNLOADING,
                  onClick = { onOpenBookDetail(book.id) },
                  onReadClick = { onReadBook(book.offlineStorageKey) },
                  onBookmarkToggle = { viewModel.toggleBookBookmark(book.id) }
                )
              }
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompetitiveBookListCard(
  book: CompetitiveBook,
  categoryNames: List<String>,
  isBookmarked: Boolean,
  isOfflineReady: Boolean,
  isDownloading: Boolean,
  onClick: () -> Unit,
  onReadClick: () -> Unit,
  onBookmarkToggle: () -> Unit
) {
  val cardFontScale = LocalDensity.current.fontScale
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .clickable { onClick() }
      .testTag("competitive_book_card_${book.id}"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
  ) {
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp)
    ) {
      val useCompactCover = maxWidth < 320.dp || cardFontScale >= 1.6f
      val coverWidth = if (useCompactCover) 60.dp else 76.dp
      val coverHeight = if (useCompactCover) 86.dp else 108.dp

      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.Top
        ) {
          CompetitiveBookCoverView(
            book = book,
            width = coverWidth,
            height = coverHeight
          )

          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              verticalAlignment = Alignment.Top
            ) {
              Text(
                text = book.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                  .weight(1f)
                  .padding(top = 4.dp)
              )
              IconButton(
                onClick = onBookmarkToggle,
                modifier = Modifier
                  .size(48.dp)
                  .testTag("competitive_book_bookmark_${book.id}")
              ) {
                Icon(
                  imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                  contentDescription = if (isBookmarked) "Remove Bookmark" else "Bookmark Book",
                  tint = if (isBookmarked) AmberAlert else MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }

            Text(
              text = "By ${book.author}",
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.Medium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )

            val metaLine = listOfNotNull(
              book.edition.trim().takeIf { it.isNotEmpty() },
              book.publisher.trim().takeIf { it.isNotEmpty() }
            ).joinToString(" • ")
            if (metaLine.isNotEmpty()) {
              Text(
                text = metaLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
              )
            }

            if (categoryNames.isNotEmpty()) {
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                categoryNames.take(3).forEach { catName ->
                  Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(6.dp)
                  ) {
                    Text(
                      text = catName,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.SemiBold,
                      color = MaterialTheme.colorScheme.onPrimaryContainer,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                }
                if (categoryNames.size > 3) {
                  Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp)
                  ) {
                    Text(
                      text = "+${categoryNames.size - 3}",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                }
              }
            }
          }
        }

        if (book.description.isNotBlank()) {
          Text(
            text = book.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
        }

        // Full-width bottom status + quick read bar avoids horizontal crowding next to the cover
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          val (pdfBadgeText, pdfBadgeBg, pdfBadgeFg) = when {
            isOfflineReady -> Triple("Offline Ready", SageAccent.copy(alpha = 0.14f), SageAccent)
            isDownloading -> Triple("Downloading…", AmberAlert.copy(alpha = 0.16f), AmberAlert)
            book.isPdfVerified -> Triple("PDF Verified", TealPrimary.copy(alpha = 0.12f), TealPrimary)
            book.hasValidPdf -> Triple("PDF Available", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
            else -> Triple("PDF Pending", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
          }
          Surface(
            color = pdfBadgeBg,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.align(Alignment.CenterVertically)
          ) {
            Text(
              text = pdfBadgeText,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = pdfBadgeFg,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
          }

          if (book.hasValidPdf || isOfflineReady) {
            TextButton(
              onClick = onReadClick,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("competitive_card_quick_read_${book.id}")
            ) {
              Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (isOfflineReady) "Read Offline" else "Read",
                fontWeight = FontWeight.Bold
              )
            }
          }
        }
      }
    }
  }
}

/**
 * Detailed view for a single Competitive Exam Preparation Book.
 * Provides full parity with regular BookDetailScreen:
 * - Read In App (reuses shared PdfReaderScreen with continuous scroll, zoom, go-to-page, last-read position)
 * - Download / Offline Reading / Cancel / Delete (reuses BookDownloadManager with isolated COMPETITIVE_BOOK key)
 * - Read External (reuses ExternalOpenActionButton & safe ACTION_VIEW intent with graceful error handling)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CompetitiveBookDetailScreen(
  bookId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onReadBook: (String) -> Unit,
  modifier: Modifier = Modifier,
  externalOpener: (Context, String) -> Result<Unit> = { ctx, url ->
    ResearchPdfHelper.openPdfExternally(ctx, url)
  }
) {
  val competitiveBooks by viewModel.competitiveBooks.collectAsState()
  val examCategories by viewModel.competitiveExamCategories.collectAsState()
  val currentUser by viewModel.currentUser.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val downloadStates by viewModel.bookDownloadStates.collectAsState()
  val downloadedBooks by viewModel.downloadedBooks.collectAsState()
  val navState by viewModel.competitiveBooksNavigationState.collectAsState()
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }

  val isVerifiedAdmin = currentUser?.role == UserRole.ADMIN && currentUser?.isActive == true
  val book = remember(competitiveBooks, downloadedBooks, bookId, isVerifiedAdmin) {
    val cloudMatch = competitiveBooks.find { it.id == bookId }
    when {
      cloudMatch != null && (cloudMatch.isPublished || isVerifiedAdmin) -> cloudMatch
      cloudMatch != null && !cloudMatch.isPublished -> null
      else -> downloadedBooks.find {
        it.documentType == com.example.data.model.OfflineDocumentType.COMPETITIVE_BOOK &&
          (it.documentId == bookId || it.bookId == bookId)
      }?.toOfflineCompetitiveBook()
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    snackbarHost = { SnackbarHost(snackbarHostState) },
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = book?.title ?: stringResource(id = R.string.competitive_books_title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Bold
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("competitive_detail_back_btn")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(id = R.string.cd_navigate_back)
            )
          }
        },
        actions = {
          if (book != null) {
            val isBookmarked = profile.bookmarkedBookIds.contains(book.id)
            IconButton(
              onClick = { viewModel.toggleBookBookmark(book.id) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("competitive_detail_bookmark_btn")
            ) {
              Icon(
                imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                contentDescription = if (isBookmarked) "Remove Bookmark" else "Bookmark Book",
                tint = if (isBookmarked) AmberAlert else MaterialTheme.colorScheme.onSurface
              )
            }
          }
        }
      )
    }
  ) { innerPadding ->
    if (book == null) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(innerPadding)
          .padding(24.dp)
          .testTag("competitive_detail_unavailable"),
        contentAlignment = Alignment.Center
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Outlined.MenuBook,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(48.dp)
          )
          Text(
            text = "Competitive book unavailable",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
          )
          Text(
            text = "This competitive exam book is either unpublished or no longer available.",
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
      return@Scaffold
    }

    val storageKey = book.offlineStorageKey
    val downloadState = downloadStates[storageKey]
    val offlineCheck = remember(storageKey, downloadedBooks, downloadState) {
      BookDownloadManager.checkOfflineFile(context, storageKey)
    }
    val isOfflineValid = offlineCheck is OfflineFileCheck.Valid
    val isDownloading = downloadState?.status == BookDownloadStatus.DOWNLOADING
    val lastReadPage = remember(storageKey) { BookDownloadManager.getLastReadPage(storageKey) }
    val savedTotalPages = remember(storageKey) { BookDownloadManager.getSavedTotalPages(storageKey) }
    val categoryNames = remember(book.examCategoryIds, examCategories) {
      CompetitiveBooksCatalog.resolveCategoryNames(book.examCategoryIds, examCategories)
    }
    val externalReadUrl = book.resolvedExternalReadUrl
    val readExternalErrorFallback = stringResource(id = R.string.competitive_books_read_external_error)

    val savedScroll = navState.detailScrollFor(book.id)
    val detailListState = rememberLazyListState(
      initialFirstVisibleItemIndex = savedScroll.firstVisibleItemIndex,
      initialFirstVisibleItemScrollOffset = savedScroll.firstVisibleItemScrollOffset
    )
    LaunchedEffect(detailListState, book.id) {
      snapshotFlow {
        detailListState.firstVisibleItemIndex to detailListState.firstVisibleItemScrollOffset
      }.distinctUntilChanged().collect { (index, offset) ->
        viewModel.saveCompetitiveBookDetailScroll(book.id, index, offset)
      }
    }

    LazyColumn(
      state = detailListState,
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .background(MaterialTheme.colorScheme.background)
        .testTag("competitive_detail_scroll"),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      // Hero Metadata Card
      item {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(18.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
          ) {
            val heroFontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
              val stackHero = maxWidth < 250.dp || heroFontScale >= 1.5f
              val metadataContent: @Composable (Modifier) -> Unit = { colModifier ->
                Column(
                  modifier = colModifier,
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Surface(
                    color = AmberAlert.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp)
                  ) {
                    Text(
                      text = if (book.isPublished) "Competitive Exam Prep" else "Admin Draft Preview",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = AmberAlert,
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                  }

                  Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                  )

                  Text(
                    text = "By ${book.author}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium
                  )

                  if (book.edition.isNotBlank()) {
                    Text(
                      text = "Edition: ${book.edition}",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                  }

                  if (book.publisher.isNotBlank()) {
                    Text(
                      text = "Publisher: ${book.publisher}",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                    CompetitiveBookCoverView(
                      book = book,
                      width = 104.dp,
                      height = 148.dp,
                      cornerRadius = 12.dp
                    )
                  }
                  metadataContent(Modifier.fillMaxWidth())
                }
              } else {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(14.dp),
                  verticalAlignment = Alignment.Top
                ) {
                  CompetitiveBookCoverView(
                    book = book,
                    width = 104.dp,
                    height = 148.dp,
                    cornerRadius = 12.dp
                  )
                  metadataContent(Modifier.weight(1f))
                }
              }
            }

            if (categoryNames.isNotEmpty()) {
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                categoryNames.forEach { catName ->
                  Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp)
                  ) {
                    Text(
                      text = catName,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.SemiBold,
                      color = MaterialTheme.colorScheme.onPrimaryContainer,
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                  }
                }
              }
            }

            // Status / PDF availability badges
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              if (isOfflineValid) {
                val fileSize = (offlineCheck as? OfflineFileCheck.Valid)?.file?.length() ?: 0L
                Surface(
                  color = SageAccent.copy(alpha = 0.14f),
                  shape = RoundedCornerShape(8.dp),
                  modifier = Modifier.testTag("competitive_detail_offline_badge")
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                  ) {
                    Icon(Icons.Default.OfflinePin, contentDescription = null, tint = SageAccent, modifier = Modifier.size(14.dp))
                    Text(
                      text = "Downloaded (${BookDownloadManager.formatFileSize(fileSize)})",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = SageAccent
                    )
                  }
                }
              }
              if (book.verificationStatus == PdfVerificationStatus.PDF_VERIFIED) {
                Surface(
                  color = TealPrimary.copy(alpha = 0.12f),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                  ) {
                    Icon(Icons.Default.Verified, contentDescription = null, tint = TealPrimary, modifier = Modifier.size(14.dp))
                    Text(
                      text = "Verified PDF",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = TealPrimary
                    )
                  }
                }
              }
              if (lastReadPage > 1 || savedTotalPages > 0) {
                Surface(
                  color = MaterialTheme.colorScheme.secondaryContainer,
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Text(
                    text = if (savedTotalPages > 0) "Resume: Page $lastReadPage of $savedTotalPages" else "Last read: Page $lastReadPage",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                  )
                }
              }
            }
          }
        }
      }

      // Reading Actions Card (A. Read In App, B. Download, C. Read External)
      item {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Text(
              text = "Reading Options",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold
            )

            // A. Read In App
            Button(
              onClick = { onReadBook(storageKey) },
              enabled = book.hasValidPdf || isOfflineValid,
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 50.dp)
                .testTag("competitive_read_in_app_btn"),
              shape = RoundedCornerShape(12.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = if (isOfflineValid) SageAccent else TealPrimary
              )
            ) {
              Icon(
                imageVector = if (isOfflineValid) Icons.Default.OfflinePin else Icons.AutoMirrored.Filled.MenuBook,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = when {
                  isOfflineValid && lastReadPage > 1 -> "Continue Reading Offline (Page $lastReadPage)"
                  isOfflineValid -> "Read Offline In App"
                  lastReadPage > 1 -> "Continue In App (Page $lastReadPage)"
                  else -> stringResource(id = R.string.competitive_books_read_in_app)
                },
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
              )
            }

            // B. Download / Progress / Delete Offline Copy
            if (isDownloading) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("competitive_download_progress_box"),
                verticalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                val pct = downloadState?.progressPercent
                if (pct != null && (downloadState?.totalBytes ?: -1L) > 0L) {
                  LinearProgressIndicator(
                    progress = { (downloadState?.progress ?: 0f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
                  )
                  Text(
                    text = "Downloading PDF… $pct% (${BookDownloadManager.formatFileSize(downloadState?.downloadedBytes ?: 0L)} / ${BookDownloadManager.formatFileSize(downloadState?.totalBytes ?: 0L)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                } else {
                  LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
                  )
                  Text(
                    text = "Downloading PDF…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                OutlinedButton(
                  onClick = { viewModel.cancelCompetitiveBookDownload(book.id) },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("competitive_cancel_download_btn"),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Cancel Download", textAlign = TextAlign.Center)
                }
              }
            } else if (isOfflineValid) {
              OutlinedButton(
                onClick = {
                  viewModel.deleteCompetitiveBookDownload(context, book.id)
                  coroutineScope.launch {
                    snackbarHostState.showSnackbar("Removed offline copy of \"${book.title}\".")
                  }
                },
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("competitive_delete_download_btn"),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
              ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Remove Offline Download", textAlign = TextAlign.Center)
              }
            } else {
              OutlinedButton(
                onClick = { viewModel.startCompetitiveBookDownload(context, book) },
                enabled = book.supportsInAppPdfDownload,
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("competitive_download_btn"),
                shape = RoundedCornerShape(10.dp)
              ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = if (downloadState?.status == BookDownloadStatus.FAILED) "Retry Download" else stringResource(id = R.string.competitive_books_download),
                  fontWeight = FontWeight.SemiBold,
                  textAlign = TextAlign.Center
                )
              }
            }

            if (downloadState?.status == BookDownloadStatus.FAILED && !downloadState.errorMessage.isNullOrBlank()) {
              Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("competitive_download_error_banner")
              ) {
                Text(
                  text = downloadState.errorMessage,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.padding(10.dp)
                )
              }
            }

            // C. Read External
            ExternalOpenActionButton(
              label = stringResource(id = R.string.competitive_books_read_external),
              enabled = externalReadUrl != null,
              onClick = {
                val targetUrl = externalReadUrl
                if (targetUrl.isNullOrBlank()) {
                  coroutineScope.launch {
                    snackbarHostState.showSnackbar(readExternalErrorFallback)
                  }
                } else {
                  externalOpener(context, targetUrl).onFailure { err ->
                    coroutineScope.launch {
                      snackbarHostState.showSnackbar(err.message ?: readExternalErrorFallback)
                    }
                  }
                }
              },
              modifier = Modifier.testTag("competitive_read_external_btn")
            )
          }
        }
      }

      // Description Card
      if (book.description.isNotBlank()) {
        item {
          Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
          ) {
            Column(
              modifier = Modifier.padding(16.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Text(
                text = "About This Book",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = book.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }
    }
  }
}
