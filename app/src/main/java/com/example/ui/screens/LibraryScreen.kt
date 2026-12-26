package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.example.data.BookDownloadManager
import com.example.data.OfflineFileCheck
import com.example.data.SubjectCategoryCatalog
import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.data.model.NursingCategory
import com.example.data.model.OfflineDocumentType
import com.example.ui.BookSortOption
import com.example.ui.NursingViewModel
import com.example.ui.components.BookDetailedCard
import com.example.ui.components.CategoryCard
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary

enum class LibraryBrowseMode(val label: String) {
  SUBJECTS("INC Subjects"),
  SEMESTERS("Browse by Semester"),
  ALL_BOOKS("All Books"),
  MY_DOWNLOADS("My Downloads")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
  viewModel: NursingViewModel,
  onOpenBook: (String) -> Unit,
  onReadBook: (String) -> Unit,
  onOpenSubject: (String) -> Unit,
  selectedCategoryInitial: String? = null,
  initialBrowseMode: LibraryBrowseMode? = null,
  onReadResearchPaper: (String) -> Unit = {},
  onReadSyllabus: (String) -> Unit = {},
  modifier: Modifier = Modifier
) {
  val books by viewModel.books.collectAsState()
  val isLoadingBooks by viewModel.isLoadingBooks.collectAsState()
  val booksError by viewModel.booksError.collectAsState()
  val researchPapers by viewModel.researchPapers.collectAsState()
  val syllabusEntries by viewModel.syllabusEntries.collectAsState()
  val competitiveBooks by viewModel.competitiveBooks.collectAsState()
  val categories by viewModel.categories.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val downloadStates by viewModel.bookDownloadStates.collectAsState()
  val downloadedBooks by viewModel.downloadedBooks.collectAsState()
  val totalOfflineStorageBytes by viewModel.totalOfflineStorageBytes.collectAsState()
  val context = LocalContext.current

  remember(viewModel, selectedCategoryInitial, initialBrowseMode) {
    if (selectedCategoryInitial != null || initialBrowseMode != null) {
      val resolvedInitialCategory = selectedCategoryInitial?.let { initial ->
        SubjectCategoryCatalog.resolveCategory(
          categories = viewModel.categories.value,
          requestedCategoryId = initial,
          suggestedName = initial
        )?.id ?: initial
      }
      viewModel.applyLibraryInitialSelectionIfProvided(
        initialBrowseMode = initialBrowseMode,
        initialCategoryId = resolvedInitialCategory
      )
    }
    true
  }

  val libraryNavState by viewModel.libraryNavigationState.collectAsState()
  val browseMode = libraryNavState.browseMode
  val selectedSemester = libraryNavState.selectedSemester
  val selectedCategoryId = libraryNavState.selectedCategoryId
  val searchQuery = libraryNavState.searchQuery

  // Advanced Filters State
  val filterBookType = libraryNavState.filterBookType
  val filterOrigin = libraryNavState.filterOrigin
  val sortOption = libraryNavState.sortOption
  val offlineTypeFilter = libraryNavState.offlineTypeFilter
  var showFilterModal by remember { mutableStateOf(false) }

  val deduplicatedBooks = remember(books) {
    SubjectCategoryCatalog.filterPublishedBooks(books)
  }

  // Filter books (supports legacy Anatomy/Physiology books inside combined category, deduplicated by document ID)
  val filteredBooks = remember(
    deduplicatedBooks,
    categories,
    selectedCategoryId,
    searchQuery,
    filterBookType,
    filterOrigin,
    sortOption,
    browseMode,
    selectedSemester
  ) {
    val selectedCategoryObj = if (selectedCategoryId == "ALL") {
      null
    } else {
      SubjectCategoryCatalog.resolveCategory(
        categories = categories,
        requestedCategoryId = selectedCategoryId,
        suggestedName = selectedCategoryId
      )
    }

    var result = deduplicatedBooks.filter { book ->
      val matchesCat = if (browseMode == LibraryBrowseMode.ALL_BOOKS) {
        SubjectCategoryCatalog.bookMatchesCategoryId(
          book = book,
          targetCategoryId = selectedCategoryObj?.id ?: selectedCategoryId,
          targetCategoryName = selectedCategoryObj?.name
        )
      } else true
      val matchesSemester = if (browseMode == LibraryBrowseMode.SEMESTERS) {
        SubjectCategoryCatalog.bookMatchesSemester(book, selectedSemester)
      } else true

      val matchesQuery = SubjectCategoryCatalog.bookMatchesSearchQuery(book, searchQuery)

      val matchesType = filterBookType == null || book.bookType == filterBookType
      val matchesOrigin = filterOrigin == null || book.origin == filterOrigin

      matchesCat && matchesSemester && matchesQuery && matchesType && matchesOrigin
    }

    // Apply Sorting
    result = when (sortOption) {
      BookSortOption.RECENTLY_ADDED -> result.sortedByDescending { it.year }
      BookSortOption.ALPHABETICAL -> result.sortedBy { it.title.lowercase() }
      BookSortOption.MOST_POPULAR -> result.sortedByDescending { it.readCount }
    }

    result
  }

  // Filter Modal Dialog
  if (showFilterModal) {
    Dialog(onDismissRequest = { showFilterModal = false }) {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().padding(8.dp)
      ) {
        Column(
          modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Filter & Sort Books", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = { showFilterModal = false }) {
              Icon(Icons.Default.Close, contentDescription = "Close")
            }
          }

          // Sort by
          Text("Sort Order:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            BookSortOption.values().forEach { option ->
              FilterChip(
                selected = sortOption == option,
                onClick = { viewModel.setLibrarySortOption(option) },
                label = { Text(option.label) }
              )
            }
          }

          // Book Type
          Text("Book Type:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            FilterChip(
              selected = filterBookType == null,
              onClick = { viewModel.setLibraryFilterBookType(null) },
              label = { Text("All Types") }
            )
            BookType.values().forEach { bType ->
              FilterChip(
                selected = filterBookType == bType,
                onClick = { viewModel.setLibraryFilterBookType(if (filterBookType == bType) null else bType) },
                label = { Text(bType.label) }
              )
            }
          }

          // Origin (Indian vs International)
          Text("Curriculum Edition:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            FilterChip(
              selected = filterOrigin == null,
              onClick = { viewModel.setLibraryFilterOrigin(null) },
              label = { Text("All Editions") }
            )
            BookOrigin.values().forEach { orig ->
              FilterChip(
                selected = filterOrigin == orig,
                onClick = { viewModel.setLibraryFilterOrigin(if (filterOrigin == orig) null else orig) },
                label = { Text(orig.label) }
              )
            }
          }

          Spacer(modifier = Modifier.height(6.dp))
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackDialogActions = maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.5f
            if (stackDialogActions) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Button(
                  onClick = { showFilterModal = false },
                  modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                  Text("Apply", maxLines = 2, textAlign = TextAlign.Center)
                }
                OutlinedButton(
                  onClick = { viewModel.resetLibraryFilters() },
                  modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                  Text("Reset Filters", maxLines = 2, textAlign = TextAlign.Center)
                }
              }
            } else {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                  onClick = { viewModel.resetLibraryFilters() },
                  modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                  Text("Reset Filters", maxLines = 2, textAlign = TextAlign.Center)
                }
                Button(
                  onClick = { showFilterModal = false },
                  modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                  Text("Apply", maxLines = 2, textAlign = TextAlign.Center)
                }
              }
            }
          }
        }
      }
    }
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
  ) {
    // Top Bar: Search and Filter Button
    Surface(
      modifier = Modifier.fillMaxWidth(),
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 1.dp
    ) {
      Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          OutlinedTextField(
            value = searchQuery,
            onValueChange = { viewModel.setLibrarySearchQuery(it) },
            placeholder = { Text("Search INC textbooks, authors, publishers...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TealPrimary) },
            trailingIcon = {
              if (searchQuery.isNotEmpty()) {
                IconButton(onClick = { viewModel.setLibrarySearchQuery("") }) {
                  Icon(Icons.Default.Clear, contentDescription = "Clear")
                }
              }
            },
            modifier = Modifier
              .weight(1f)
              .testTag("library_search_input"),
            shape = RoundedCornerShape(12.dp),
            singleLine = true
          )

          IconButton(
            onClick = { showFilterModal = true },
            modifier = Modifier
              .size(48.dp)
              .clip(RoundedCornerShape(10.dp))
              .background(MaterialTheme.colorScheme.primaryContainer)
              .testTag("library_filter_button")
          ) {
            Icon(Icons.Default.Tune, contentDescription = "Filters", tint = MaterialTheme.colorScheme.onPrimaryContainer)
          }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Browse Mode Switcher Tabs (ScrollableTabRow prevents overlap across 4 modes)
        ScrollableTabRow(
          selectedTabIndex = browseMode.ordinal,
          edgePadding = 4.dp,
          containerColor = MaterialTheme.colorScheme.surface,
          contentColor = TealPrimary
        ) {
          LibraryBrowseMode.values().forEach { mode ->
            val labelText = when (mode) {
              LibraryBrowseMode.SUBJECTS -> "${categories.size} INC Subjects"
              LibraryBrowseMode.MY_DOWNLOADS -> if (downloadedBooks.isNotEmpty()) {
                "${mode.label} (${downloadedBooks.size})"
              } else {
                mode.label
              }
              else -> mode.label
            }
            Tab(
              selected = browseMode == mode,
              onClick = { viewModel.setLibraryBrowseMode(mode) },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("library_mode_${mode.name}"),
              text = {
                Text(
                  text = labelText,
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = if (browseMode == mode) FontWeight.Bold else FontWeight.Medium,
                  maxLines = 1,
                  softWrap = false,
                  overflow = TextOverflow.Ellipsis
                )
              }
            )
          }
        }
      }
    }

    when (browseMode) {
      // 1. Browse by INC Subjects
      LibraryBrowseMode.SUBJECTS -> {
        Column(modifier = Modifier.fillMaxSize()) {
          FlowRow(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Text(
              text = "INC Revised B.Sc Nursing Subjects (${categories.size})",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold
            )
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(4.dp)) {
              Text(
                text = "Tap a subject to open",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
              )
            }
          }

          if (isLoadingBooks) {
            LinearProgressIndicator(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("library_counts_loading"),
              color = TealPrimary
            )
          } else if (booksError != null) {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("library_counts_error_banner")
            ) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Text(
                  text = booksError ?: "Unable to load live book counts.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.fillMaxWidth()
                )
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.End
                ) {
                  TextButton(
                    onClick = { viewModel.refreshBooks() },
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("library_counts_retry_btn")
                  ) {
                    Text("Retry", fontWeight = FontWeight.Bold)
                  }
                }
              }
            }
          }

          val filteredCategories = remember(categories, searchQuery) {
            categories.filter {
              SubjectCategoryCatalog.categoryMatchesSearchQuery(it, searchQuery)
            }
          }

          val subjectsListState = rememberLazyListState(
            initialFirstVisibleItemIndex = libraryNavState.subjectsListScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = libraryNavState.subjectsListScroll.firstVisibleItemScrollOffset
          )
          LaunchedEffect(subjectsListState) {
            snapshotFlow {
              subjectsListState.firstVisibleItemIndex to subjectsListState.firstVisibleItemScrollOffset
            }.distinctUntilChanged().collect { (index, offset) ->
              viewModel.saveLibrarySubjectsScroll(index, offset)
            }
          }
          DisposableEffect(subjectsListState) {
            onDispose {
              viewModel.saveLibrarySubjectsScroll(
                subjectsListState.firstVisibleItemIndex,
                subjectsListState.firstVisibleItemScrollOffset
              )
            }
          }

          LazyColumn(
            state = subjectsListState,
            modifier = Modifier
              .fillMaxSize()
              .testTag("subjects_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            items(filteredCategories, key = { it.id }) { cat ->
              CategoryCard(
                category = cat,
                onClick = { onOpenSubject(cat.id) },
                isCountLoading = isLoadingBooks,
                isCountUnavailable = booksError != null
              )
            }
          }
        }
      }

      // 2. Browse by Semester (Semesters I to VIII)
      LibraryBrowseMode.SEMESTERS -> {
        Column(modifier = Modifier.fillMaxSize()) {
          val semesterChipsListState = rememberLazyListState(
            initialFirstVisibleItemIndex = libraryNavState.semesterChipsScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = libraryNavState.semesterChipsScroll.firstVisibleItemScrollOffset
          )
          LaunchedEffect(semesterChipsListState) {
            snapshotFlow {
              semesterChipsListState.firstVisibleItemIndex to semesterChipsListState.firstVisibleItemScrollOffset
            }.distinctUntilChanged().collect { (index, offset) ->
              viewModel.saveLibrarySemesterChipsScroll(index, offset)
            }
          }
          DisposableEffect(semesterChipsListState) {
            onDispose {
              viewModel.saveLibrarySemesterChipsScroll(
                semesterChipsListState.firstVisibleItemIndex,
                semesterChipsListState.firstVisibleItemScrollOffset
              )
            }
          }

          // Horizontal Semester Selector Chips
          LazyRow(
            state = semesterChipsListState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("semester_chips_row")
          ) {
            for (sem in 1..8) {
              item {
                FilterChip(
                  selected = selectedSemester == sem,
                  onClick = { viewModel.setLibrarySelectedSemester(sem) },
                  label = {
                    Text(
                      text = if (sem == 8) "Sem VIII (Internship)" else "Semester ${romanNumeral(sem)}",
                      fontWeight = if (selectedSemester == sem) FontWeight.Bold else FontWeight.Normal
                    )
                  },
                  modifier = Modifier.testTag("sem_chip_$sem")
                )
              }
            }
          }

          // Header for selected semester
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
              Text(
                text = "Semester ${romanNumeral(selectedSemester)} Curriculum Courses",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = TealPrimary
              )
              Text(
                text = getSemesterCurriculumSummary(selectedSemester),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }

          // Subjects belonging to this semester (also respects active Library search query)
          val semesterCategories = remember(categories, selectedSemester, searchQuery) {
            categories.filter {
              it.semesters.contains(selectedSemester) &&
                SubjectCategoryCatalog.categoryMatchesSearchQuery(it, searchQuery)
            }
          }

          key(selectedSemester) {
            val savedSemesterScroll = libraryNavState.semesterScrollFor(selectedSemester)
            val semesterBooksListState = rememberLazyListState(
              initialFirstVisibleItemIndex = savedSemesterScroll.firstVisibleItemIndex,
              initialFirstVisibleItemScrollOffset = savedSemesterScroll.firstVisibleItemScrollOffset
            )
            LaunchedEffect(semesterBooksListState, selectedSemester) {
              snapshotFlow {
                semesterBooksListState.firstVisibleItemIndex to semesterBooksListState.firstVisibleItemScrollOffset
              }.distinctUntilChanged().collect { (index, offset) ->
                viewModel.saveLibrarySemesterBooksScroll(selectedSemester, index, offset)
              }
            }
            DisposableEffect(semesterBooksListState, selectedSemester) {
              onDispose {
                viewModel.saveLibrarySemesterBooksScroll(
                  selectedSemester,
                  semesterBooksListState.firstVisibleItemIndex,
                  semesterBooksListState.firstVisibleItemScrollOffset
                )
              }
            }

            LazyColumn(
              state = semesterBooksListState,
              modifier = Modifier
                .fillMaxSize()
                .testTag("semester_books_list"),
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              item {
                Text(
                  text = "Prescribed INC Subjects (${semesterCategories.size})",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
              }

              items(semesterCategories, key = { it.id }) { cat ->
                CategoryCard(
                  category = cat,
                  onClick = { onOpenSubject(cat.id) },
                  isCountLoading = isLoadingBooks,
                  isCountUnavailable = booksError != null
                )
              }

              val semesterBooksState = com.example.data.SectionContentVisibility.resolveState(
                publishedCount = filteredBooks.size,
                isLoading = isLoadingBooks,
                errorMessage = booksError
              )

              when (semesterBooksState) {
                is com.example.data.SectionContentState.Loading -> {
                  item {
                    Surface(
                      shape = RoundedCornerShape(12.dp),
                      color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("library_semester_loading_state")
                    ) {
                      Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                      ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                          text = "Syncing Semester ${romanNumeral(selectedSemester)} textbooks…",
                          style = MaterialTheme.typography.bodySmall,
                          color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                      }
                    }
                  }
                }
                is com.example.data.SectionContentState.Error -> {
                  // Top books_sync_error_banner already informs the user; never show Coming Soon on error.
                }
                is com.example.data.SectionContentState.Empty -> {
                  if (searchQuery.isBlank() && filterBookType == null && filterOrigin == null) {
                    item {
                      Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier
                          .fillMaxWidth()
                          .padding(top = 8.dp)
                          .testTag("library_semester_${selectedSemester}_coming_soon")
                      ) {
                        Column(
                          modifier = Modifier.padding(14.dp),
                          verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                          Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp)
                          ) {
                            Text(
                              text = "Coming Soon",
                              style = MaterialTheme.typography.labelSmall,
                              fontWeight = FontWeight.Bold,
                              color = MaterialTheme.colorScheme.onTertiaryContainer,
                              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                          }
                          Text(
                            text = "No Semester ${romanNumeral(selectedSemester)} textbooks published yet. Approved books for Semester $selectedSemester will appear here automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                          )
                        }
                      }
                    }
                  }
                }
                is com.example.data.SectionContentState.HasContent -> {
                  item {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                      text = "Semester ${romanNumeral(selectedSemester)} Textbooks & Guides (${filteredBooks.size})",
                      style = MaterialTheme.typography.titleMedium,
                      fontWeight = FontWeight.Bold
                    )
                  }

                  items(filteredBooks, key = { it.id }) { book ->
                    BookDetailedCard(
                      book = book,
                      onReadBook = { onReadBook(book.id) },
                      onViewDetails = { onOpenBook(book.id) },
                      onBookmarkClick = { viewModel.toggleBookBookmark(book.id) },
                      isBookmarked = profile.bookmarkedBookIds.contains(book.id),
                      downloadState = downloadStates[book.id],
                      onDownloadClick = { viewModel.startBookDownload(context, book) },
                      onCancelDownload = { viewModel.cancelBookDownload(book.id) },
                      onReadOffline = { onReadBook(book.id) }
                    )
                  }
                }
              }
            }
          }
        }
      }

      // 3. All Books Directory
      LibraryBrowseMode.ALL_BOOKS -> {
        Column(modifier = Modifier.fillMaxSize()) {
          val categoryChipsListState = rememberLazyListState(
            initialFirstVisibleItemIndex = libraryNavState.categoryChipsScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = libraryNavState.categoryChipsScroll.firstVisibleItemScrollOffset
          )
          LaunchedEffect(categoryChipsListState) {
            snapshotFlow {
              categoryChipsListState.firstVisibleItemIndex to categoryChipsListState.firstVisibleItemScrollOffset
            }.distinctUntilChanged().collect { (index, offset) ->
              viewModel.saveLibraryCategoryChipsScroll(index, offset)
            }
          }
          DisposableEffect(categoryChipsListState) {
            onDispose {
              viewModel.saveLibraryCategoryChipsScroll(
                categoryChipsListState.firstVisibleItemIndex,
                categoryChipsListState.firstVisibleItemScrollOffset
              )
            }
          }

          // Categories horizontal filter
          LazyRow(
            state = categoryChipsListState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("library_category_chips_row")
          ) {
            item {
              FilterChip(
                selected = selectedCategoryId == "ALL",
                onClick = { viewModel.setLibrarySelectedCategory("ALL") },
                label = { Text("All Subjects (${deduplicatedBooks.size})") }
              )
            }
            items(categories, key = { it.id }) { cat ->
              FilterChip(
                selected = selectedCategoryId == cat.id,
                onClick = { viewModel.setLibrarySelectedCategory(cat.id) },
                label = { Text(cat.name) },
                modifier = Modifier.testTag("library_category_chip_${cat.id}")
              )
            }
          }

          FlowRow(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Text(
              text = "Digital Nursing Books (${filteredBooks.size})",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = sortOption.label,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
              fontWeight = FontWeight.Bold
            )
          }

          val allBooksState = com.example.data.SectionContentVisibility.resolveState(
            publishedCount = filteredBooks.size,
            isLoading = isLoadingBooks,
            errorMessage = booksError
          )

          when (allBooksState) {
            is com.example.data.SectionContentState.Loading -> {
              Box(
                modifier = Modifier
                  .fillMaxSize()
                  .padding(32.dp)
                  .testTag("library_all_books_loading_state"),
                contentAlignment = Alignment.Center
              ) {
                Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                  CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                  Text(
                    text = "Syncing digital nursing books…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }
            is com.example.data.SectionContentState.Error -> {
              Box(
                modifier = Modifier
                  .fillMaxSize()
                  .padding(32.dp)
                  .testTag("library_all_books_error_state"),
                contentAlignment = Alignment.Center
              ) {
                Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.CloudOff,
                    contentDescription = null,
                    modifier = Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.error
                  )
                  Text(
                    text = "Unable to load books",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                  )
                  Text(
                    text = "Could not reach Cloud Firestore. Tap Retry above when your connection is restored.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }
            is com.example.data.SectionContentState.Empty -> {
              val hasSearchOrAdvancedFilters = searchQuery.isNotBlank() || filterBookType != null || filterOrigin != null
              Box(
                modifier = Modifier
                  .fillMaxSize()
                  .padding(32.dp)
                  .testTag(if (hasSearchOrAdvancedFilters) "library_all_books_search_empty" else "library_all_books_coming_soon"),
                contentAlignment = Alignment.Center
              ) {
                Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.MenuBook,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.outline
                  )
                  if (!hasSearchOrAdvancedFilters) {
                    Surface(
                      color = MaterialTheme.colorScheme.tertiaryContainer,
                      shape = RoundedCornerShape(8.dp)
                    ) {
                      Text(
                        text = "Coming Soon",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                      )
                    }
                  }
                  Text(
                    text = if (hasSearchOrAdvancedFilters) "No books found matching criteria" else "No published books in this section yet",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                  )
                  Text(
                    text = if (hasSearchOrAdvancedFilters) {
                      "Try resetting active filters or changing search keywords."
                    } else {
                      "Approved textbooks for this section will appear here automatically once published."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }
            is com.example.data.SectionContentState.HasContent -> {
            key(selectedCategoryId) {
              val savedCategoryScroll = libraryNavState.allBooksScrollFor(selectedCategoryId)
              val allBooksListState = rememberLazyListState(
                initialFirstVisibleItemIndex = savedCategoryScroll.firstVisibleItemIndex,
                initialFirstVisibleItemScrollOffset = savedCategoryScroll.firstVisibleItemScrollOffset
              )
              LaunchedEffect(allBooksListState, selectedCategoryId) {
                snapshotFlow {
                  allBooksListState.firstVisibleItemIndex to allBooksListState.firstVisibleItemScrollOffset
                }.distinctUntilChanged().collect { (index, offset) ->
                  viewModel.saveLibraryAllBooksScroll(selectedCategoryId, index, offset)
                }
              }
              DisposableEffect(allBooksListState, selectedCategoryId) {
                onDispose {
                  viewModel.saveLibraryAllBooksScroll(
                    selectedCategoryId,
                    allBooksListState.firstVisibleItemIndex,
                    allBooksListState.firstVisibleItemScrollOffset
                  )
                }
              }

              LazyColumn(
                state = allBooksListState,
                modifier = Modifier
                  .fillMaxSize()
                  .testTag("all_books_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
              ) {
                items(filteredBooks, key = { it.id }) { book ->
                  BookDetailedCard(
                    book = book,
                    onReadBook = { onReadBook(book.id) },
                    onViewDetails = { onOpenBook(book.id) },
                    onBookmarkClick = { viewModel.toggleBookBookmark(book.id) },
                    isBookmarked = profile.bookmarkedBookIds.contains(book.id),
                    downloadState = downloadStates[book.id],
                    onDownloadClick = { viewModel.startBookDownload(context, book) },
                    onCancelDownload = { viewModel.cancelBookDownload(book.id) },
                    onReadOffline = { onReadBook(book.id) }
                  )
                }
              }
            }
            }
          }
        }
      }

      // 4. Offline Library — My Downloads (Books, Research Papers & Syllabus — works 100% offline)
      LibraryBrowseMode.MY_DOWNLOADS -> {
        LaunchedEffect(browseMode) {
          viewModel.reconcileOfflineDownloads(context)
        }

        val visibleDownloads = remember(downloadedBooks) {
          downloadedBooks.filter { it.documentType != OfflineDocumentType.RESEARCH_PAPER }
        }

        val bookDownloadCount = remember(visibleDownloads) {
          visibleDownloads.count { it.documentType == OfflineDocumentType.BOOK }
        }
        val syllabusDownloadCount = remember(visibleDownloads) {
          visibleDownloads.count { it.documentType == OfflineDocumentType.SYLLABUS }
        }
        val competitiveDownloadCount = remember(visibleDownloads) {
          visibleDownloads.count { it.documentType == OfflineDocumentType.COMPETITIVE_BOOK }
        }

        val filteredDownloads = remember(visibleDownloads, searchQuery, offlineTypeFilter) {
          visibleDownloads.filter { rec ->
            val matchesType = offlineTypeFilter == null || rec.documentType == offlineTypeFilter
            val trimmedQuery = searchQuery.trim()
            val matchesSearch = trimmedQuery.isEmpty() ||
              rec.title.contains(trimmedQuery, ignoreCase = true) ||
              rec.author.contains(trimmedQuery, ignoreCase = true) ||
              rec.categoryName.contains(trimmedQuery, ignoreCase = true) ||
              (rec.subtitleMeta?.contains(trimmedQuery, ignoreCase = true) == true) ||
              (SubjectCategoryCatalog.isAnatomyOrPhysiologyName(rec.categoryName) &&
                (SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME.contains(trimmedQuery, ignoreCase = true) ||
                  SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_CODE.contains(trimmedQuery, ignoreCase = true)))
            matchesType && matchesSearch
          }
        }

        Column(
          modifier = Modifier
            .fillMaxSize()
            .testTag("my_downloads_container")
        ) {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Icon(
                imageVector = Icons.Default.OfflinePin,
                contentDescription = null,
                tint = TealPrimary
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "My Downloads (${filteredDownloads.size})",
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = "Offline Storage Used: ${BookDownloadManager.formatFileSize(totalOfflineStorageBytes)} • Stored privately inside Nursing Library",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.testTag("offline_total_storage_label")
                )
              }
            }
          }

          // Document type filter chips: All Downloads | Books | Syllabus (Research Papers are read-only)
          LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("offline_type_filter_row")
          ) {
            item {
              FilterChip(
                selected = offlineTypeFilter == null,
                onClick = { viewModel.setLibraryOfflineTypeFilter(null) },
                label = { Text("All Downloads (${visibleDownloads.size})") },
                modifier = Modifier.testTag("offline_filter_ALL")
              )
            }
            item {
              FilterChip(
                selected = offlineTypeFilter == OfflineDocumentType.BOOK,
                onClick = {
                  viewModel.setLibraryOfflineTypeFilter(
                    if (offlineTypeFilter == OfflineDocumentType.BOOK) null else OfflineDocumentType.BOOK
                  )
                },
                label = { Text("Books ($bookDownloadCount)") },
                modifier = Modifier.testTag("offline_filter_BOOK")
              )
            }
            item {
              FilterChip(
                selected = offlineTypeFilter == OfflineDocumentType.SYLLABUS,
                onClick = {
                  viewModel.setLibraryOfflineTypeFilter(
                    if (offlineTypeFilter == OfflineDocumentType.SYLLABUS) null else OfflineDocumentType.SYLLABUS
                  )
                },
                label = { Text("Syllabus ($syllabusDownloadCount)") },
                modifier = Modifier.testTag("offline_filter_SYLLABUS")
              )
            }
            item {
              FilterChip(
                selected = offlineTypeFilter == OfflineDocumentType.COMPETITIVE_BOOK,
                onClick = {
                  viewModel.setLibraryOfflineTypeFilter(
                    if (offlineTypeFilter == OfflineDocumentType.COMPETITIVE_BOOK) null else OfflineDocumentType.COMPETITIVE_BOOK
                  )
                },
                label = { Text("Competitive ($competitiveDownloadCount)") },
                modifier = Modifier.testTag("offline_filter_COMPETITIVE_BOOK")
              )
            }
          }

          if (filteredDownloads.isEmpty()) {
            Box(
              modifier = Modifier
                .fillMaxSize()
                .padding(32.dp)
                .testTag("my_downloads_empty_state"),
              contentAlignment = Alignment.Center
            ) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                  imageVector = Icons.Default.DownloadForOffline,
                  contentDescription = null,
                  modifier = Modifier.size(52.dp),
                  tint = MaterialTheme.colorScheme.outline
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                  text = when (offlineTypeFilter) {
                    OfflineDocumentType.BOOK -> "No offline books downloaded yet"
                    OfflineDocumentType.SYLLABUS -> "No offline syllabus PDFs downloaded yet"
                    OfflineDocumentType.COMPETITIVE_BOOK -> "No offline competitive books downloaded yet"
                    else -> "No offline books downloaded yet"
                  },
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                  text = "Tap Download on any supported PDF book or syllabus to read it anytime offline.",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  textAlign = TextAlign.Center
                )
              }
            }
          } else {
            val myDownloadsListState = rememberLazyListState(
              initialFirstVisibleItemIndex = libraryNavState.myDownloadsListScroll.firstVisibleItemIndex,
              initialFirstVisibleItemScrollOffset = libraryNavState.myDownloadsListScroll.firstVisibleItemScrollOffset
            )
            LaunchedEffect(myDownloadsListState) {
              snapshotFlow {
                myDownloadsListState.firstVisibleItemIndex to myDownloadsListState.firstVisibleItemScrollOffset
              }.distinctUntilChanged().collect { (index, offset) ->
                viewModel.saveLibraryMyDownloadsScroll(index, offset)
              }
            }
            DisposableEffect(myDownloadsListState) {
              onDispose {
                viewModel.saveLibraryMyDownloadsScroll(
                  myDownloadsListState.firstVisibleItemIndex,
                  myDownloadsListState.firstVisibleItemScrollOffset
                )
              }
            }

            LazyColumn(
              state = myDownloadsListState,
              modifier = Modifier
                .fillMaxSize()
                .testTag("my_downloads_list"),
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              items(filteredDownloads, key = { it.bookId }) { record ->
                val fileCheck = BookDownloadManager.checkOfflineFile(context, record.bookId)
                val isFileValid = fileCheck is OfflineFileCheck.Valid
                val lastReadPage = BookDownloadManager.getLastReadPage(record.bookId)
                val savedTotalPages = BookDownloadManager.getSavedTotalPages(record.bookId)

                val typeBadgeContainer = when (record.documentType) {
                  OfflineDocumentType.BOOK -> MaterialTheme.colorScheme.primaryContainer
                  OfflineDocumentType.RESEARCH_PAPER -> MaterialTheme.colorScheme.secondaryContainer
                  OfflineDocumentType.SYLLABUS -> MaterialTheme.colorScheme.tertiaryContainer
                  OfflineDocumentType.COMPETITIVE_BOOK -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                }
                val typeBadgeContent = when (record.documentType) {
                  OfflineDocumentType.BOOK -> MaterialTheme.colorScheme.onPrimaryContainer
                  OfflineDocumentType.RESEARCH_PAPER -> MaterialTheme.colorScheme.onSecondaryContainer
                  OfflineDocumentType.SYLLABUS -> MaterialTheme.colorScheme.onTertiaryContainer
                  OfflineDocumentType.COMPETITIVE_BOOK -> MaterialTheme.colorScheme.primary
                }

                Card(
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("offline_book_card_${record.bookId}"),
                  shape = RoundedCornerShape(12.dp),
                  colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                  border = CardDefaults.outlinedCardBorder()
                ) {
                  Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalAlignment = Alignment.Top
                    ) {
                      Column(modifier = Modifier.weight(1f)) {
                        Text(
                          text = record.title,
                          style = MaterialTheme.typography.titleMedium,
                          fontWeight = FontWeight.Bold,
                          color = MaterialTheme.colorScheme.onSurface,
                          maxLines = 2,
                          overflow = TextOverflow.Ellipsis
                        )
                        val subtitleLine = when (record.documentType) {
                          OfflineDocumentType.BOOK -> "By ${record.author}"
                          OfflineDocumentType.RESEARCH_PAPER -> record.subtitleMeta?.takeIf { it.isNotBlank() } ?: record.author
                          OfflineDocumentType.SYLLABUS -> record.subtitleMeta?.takeIf { it.isNotBlank() } ?: record.author
                          OfflineDocumentType.COMPETITIVE_BOOK -> buildString {
                            append("By ${record.author}")
                            record.subtitleMeta?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                          }
                        }
                        Text(
                          text = subtitleLine,
                          style = MaterialTheme.typography.bodySmall,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis
                        )
                      }
                      Surface(
                        color = if (isFileValid) SageAccent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(6.dp)
                      ) {
                        val onDiskBytes = (fileCheck as? OfflineFileCheck.Valid)?.file?.length() ?: record.fileSizeBytes
                        Text(
                          text = if (isFileValid) BookDownloadManager.formatFileSize(onDiskBytes) else "File Error",
                          style = MaterialTheme.typography.labelSmall,
                          fontWeight = FontWeight.Bold,
                          color = if (isFileValid) SageAccent else MaterialTheme.colorScheme.onErrorContainer,
                          modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("offline_book_size_${record.bookId}")
                        )
                      }
                    }

                    FlowRow(
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                      verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                      Surface(
                        color = typeBadgeContainer,
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.testTag("offline_type_badge_${record.bookId}")
                      ) {
                        Text(
                          text = record.documentType.label,
                          style = MaterialTheme.typography.labelSmall,
                          color = typeBadgeContent,
                          fontWeight = FontWeight.Bold,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                      Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(4.dp)
                      ) {
                        Text(
                          text = record.categoryName,
                          style = MaterialTheme.typography.labelSmall,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                          fontWeight = FontWeight.SemiBold,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                      if (record.semesters.isNotEmpty()) {
                        Surface(
                          color = MaterialTheme.colorScheme.surfaceVariant,
                          shape = RoundedCornerShape(4.dp)
                        ) {
                          Text(
                            text = "Sem ${record.semesters.joinToString(", ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                          )
                        }
                      }
                      if (lastReadPage > 1 || savedTotalPages > 0) {
                        Surface(
                          color = TealPrimary.copy(alpha = 0.12f),
                          shape = RoundedCornerShape(4.dp)
                        ) {
                          val progressLabel = if (savedTotalPages > 0) {
                            "Page $lastReadPage of $savedTotalPages"
                          } else {
                            "Last read: Page $lastReadPage"
                          }
                          Text(
                            text = progressLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = TealPrimary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                          )
                        }
                      }
                    }

                    if (!isFileValid) {
                      Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                          .fillMaxWidth()
                          .testTag("offline_error_banner_${record.bookId}")
                      ) {
                        Text(
                          text = when (fileCheck) {
                            OfflineFileCheck.Missing -> "Offline PDF file is missing from device storage. Tap Re-download to restore it."
                            is OfflineFileCheck.Corrupted -> "${fileCheck.reason} Tap Re-download to restore it."
                            is OfflineFileCheck.Valid -> ""
                          },
                          style = MaterialTheme.typography.labelSmall,
                          color = MaterialTheme.colorScheme.onErrorContainer,
                          modifier = Modifier.padding(10.dp)
                        )
                      }
                    }

                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                      if (isFileValid) {
                        Button(
                          onClick = {
                            when (record.documentType) {
                              OfflineDocumentType.BOOK -> onReadBook(record.documentId)
                              OfflineDocumentType.RESEARCH_PAPER -> onReadResearchPaper(record.documentId)
                              OfflineDocumentType.SYLLABUS -> onReadSyllabus(record.documentId)
                              OfflineDocumentType.COMPETITIVE_BOOK -> onReadBook(record.bookId)
                            }
                          },
                          modifier = Modifier
                            .weight(1.3f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("offline_read_btn_${record.bookId}"),
                          shape = RoundedCornerShape(8.dp),
                          colors = ButtonDefaults.buttonColors(containerColor = SageAccent)
                        ) {
                          Icon(Icons.Default.OfflinePin, contentDescription = null, modifier = Modifier.size(16.dp))
                          Spacer(modifier = Modifier.width(6.dp))
                          Text(
                            text = if (lastReadPage > 1) "Continue Offline" else "Read Offline",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                          )
                        }
                      } else {
                        val canRedownload = when (record.documentType) {
                          OfflineDocumentType.BOOK -> {
                            val b = books.find { it.id == record.documentId } ?: record.toOfflineBook()
                            b.supportsInAppPdfDownload
                          }
                          OfflineDocumentType.RESEARCH_PAPER -> {
                            val p = researchPapers.find { it.id == record.documentId } ?: record.toOfflineResearchPaper()
                            p.supportsInAppPdfDownload
                          }
                          OfflineDocumentType.SYLLABUS -> {
                            val s = syllabusEntries.find { it.id == record.documentId } ?: record.toOfflineSyllabusEntry()
                            s.supportsInAppPdfDownload
                          }
                          OfflineDocumentType.COMPETITIVE_BOOK -> {
                            val c = competitiveBooks.find { it.id == record.documentId } ?: record.toOfflineCompetitiveBook()
                            c.supportsInAppPdfDownload
                          }
                        }
                        if (canRedownload) {
                          Button(
                            onClick = {
                              when (record.documentType) {
                                OfflineDocumentType.BOOK -> {
                                  val b = books.find { it.id == record.documentId } ?: record.toOfflineBook()
                                  viewModel.startBookDownload(context, b)
                                }
                                OfflineDocumentType.RESEARCH_PAPER -> {
                                  val p = researchPapers.find { it.id == record.documentId } ?: record.toOfflineResearchPaper()
                                  viewModel.startResearchPaperDownload(context, p)
                                }
                                OfflineDocumentType.SYLLABUS -> {
                                  val s = syllabusEntries.find { it.id == record.documentId } ?: record.toOfflineSyllabusEntry()
                                  viewModel.startSyllabusDownload(context, s)
                                }
                                OfflineDocumentType.COMPETITIVE_BOOK -> {
                                  val c = competitiveBooks.find { it.id == record.documentId } ?: record.toOfflineCompetitiveBook()
                                  viewModel.startCompetitiveBookDownload(context, c)
                                }
                              }
                            },
                            modifier = Modifier
                              .weight(1.3f)
                              .defaultMinSize(minHeight = 48.dp)
                              .testTag("offline_redownload_btn_${record.bookId}"),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                          ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Re-download", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                          }
                        }
                      }

                      OutlinedButton(
                        onClick = { viewModel.deleteBookDownload(context, record.bookId) },
                        modifier = Modifier
                          .weight(1f)
                          .defaultMinSize(minHeight = 48.dp)
                          .testTag("offline_delete_btn_${record.bookId}"),
                        shape = RoundedCornerShape(8.dp)
                      ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = RoseAlert, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                          text = "Delete Download",
                          color = RoseAlert,
                          style = MaterialTheme.typography.labelMedium,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

fun romanNumeral(num: Int): String {
  return when (num) {
    1 -> "I"
    2 -> "II"
    3 -> "III"
    4 -> "IV"
    5 -> "V"
    6 -> "VI"
    7 -> "VII"
    8 -> "VIII"
    else -> "$num"
  }
}

fun getSemesterCurriculumSummary(sem: Int): String {
  return when (sem) {
    1 -> "Communicative English, Applied Anatomy and Applied Physiology, Applied Sociology, Applied Psychology, Nursing Foundation I"
    2 -> "Nutrition & Biochemistry, Nursing Foundation II, Health/Nursing Informatics"
    3 -> "Applied Microbiology & Infection Control, Pharmacology I, Pathology I, Adult Health Nursing I"
    4 -> "Pharmacology II, Pathology II & Genetics, Adult Health Nursing II, Professionalism, Ethics & Bioethics"
    5 -> "Child Health Nursing I, Mental Health Nursing I, Community Health Nursing I, Educational Technology, Forensic Nursing"
    6 -> "Child Health Nursing II, Mental Health Nursing II, Nursing Management & Leadership, Midwifery / OBG Nursing I"
    7 -> "Community Health Nursing II, Nursing Research & Statistics, Midwifery / OBG Nursing II"
    8 -> "Internship / Intensive Practicum / Residency Posting (Critical Care, Emergency, Community, OBG, Pediatrics)"
    else -> ""
  }
}
