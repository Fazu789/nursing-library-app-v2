package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.BookDownloadManager
import com.example.data.BookDownloadState
import com.example.data.BookDownloadStatus
import com.example.data.PyqCatalog
import com.example.data.PyqSubject
import com.example.data.PyqUniversity
import com.example.data.model.Book
import com.example.ui.NursingViewModel
import com.example.ui.components.PreviousYearPapersComingSoonBanner
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PreviousYearQuestionPapersScreen(
  initialUniversityId: String? = null,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onReadPdf: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val books by viewModel.books.collectAsState()
  val isLoadingBooks by viewModel.isLoadingBooks.collectAsState()
  val booksError by viewModel.booksError.collectAsState()
  val previousYearPapers by viewModel.previousYearPapers.collectAsState()
  val isLoadingPreviousYearPapers by viewModel.isLoadingPreviousYearPapers.collectAsState()
  val previousYearPapersError by viewModel.previousYearPapersError.collectAsState()
  val downloadStates by viewModel.bookDownloadStates.collectAsState()
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()

  val mergedPyqBooks = remember(previousYearPapers, books) {
    PyqCatalog.mergePublishedPapers(previousYearPapers, books)
  }
  val publishedPyqBooks = remember(previousYearPapers, books) {
    com.example.data.SectionContentVisibility.publishedPyqPapers(previousYearPapers, books)
  }
  val isLoadingPyq = isLoadingBooks || isLoadingPreviousYearPapers
  val pyqSyncError = previousYearPapersError ?: booksError

  remember(viewModel, initialUniversityId) {
    viewModel.applyPyqInitialUniversityIfUnset(initialUniversityId)
    true
  }

  val pyqNavState by viewModel.pyqNavigationState.collectAsState()
  val selectedUniversity = remember(pyqNavState.selectedUniversityId) {
    PyqCatalog.findUniversityById(pyqNavState.selectedUniversityId)
  }
  val selectedSemester = if (selectedUniversity != null) pyqNavState.selectedSemester else null
  val selectedSubject = remember(selectedSemester, pyqNavState.selectedSubjectId) {
    val sem = selectedSemester
    val subId = pyqNavState.selectedSubjectId
    if (sem != null && !subId.isNullOrBlank()) {
      PyqCatalog.subjectsForSemester(sem).firstOrNull { it.id == subId }
    } else {
      null
    }
  }
  val searchQuery = pyqNavState.searchQuery

  val handleStepBack: () -> Unit = {
    if (!viewModel.stepBackPyq()) {
      onBackClick()
    }
  }

  // Intercept system back button at nested PYQ hierarchy levels
  BackHandler(enabled = selectedUniversity != null || selectedSemester != null || selectedSubject != null) {
    handleStepBack()
  }

  val topBarTitle = when {
    selectedSubject != null -> selectedSubject!!.name
    selectedSemester != null -> "Semester ${selectedSemester!!}"
    selectedUniversity != null -> selectedUniversity!!.shortName
    else -> "Previous Year Question Papers"
  }

  val topBarSubtitle = when {
    selectedSubject != null -> "${selectedUniversity?.shortName.orEmpty()} • Semester ${selectedSemester ?: 1}"
    selectedSemester != null -> "${selectedUniversity?.name.orEmpty()} • Select Subject"
    selectedUniversity != null -> "Select Semester (1–7)"
    else -> "Select University"
  }

  val subjectPapers = remember(mergedPyqBooks, selectedUniversity, selectedSemester, selectedSubject) {
    val uni = selectedUniversity
    val sem = selectedSemester
    val subj = selectedSubject
    if (uni != null && sem != null && subj != null) {
      PyqCatalog.filterPapers(mergedPyqBooks, uni.id, sem, subj.id)
    } else {
      emptyList()
    }
  }

  val filteredPapers = remember(subjectPapers, searchQuery) {
    val q = searchQuery.trim()
    if (q.isEmpty()) {
      subjectPapers
    } else {
      subjectPapers.filter { paper ->
        paper.title.contains(q, ignoreCase = true) ||
          paper.year.contains(q, ignoreCase = true) ||
          paper.edition.contains(q, ignoreCase = true) ||
          paper.description.contains(q, ignoreCase = true)
      }
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = topBarTitle,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = topBarSubtitle,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = handleStepBack,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("pyq_back_btn")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          IconButton(
            onClick = {
              viewModel.refreshBooks()
              coroutineScope.launch { viewModel.refreshPreviousYearPapers() }
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("pyq_refresh_btn")
          ) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh Question Papers")
          }
        }
      )
    }
  ) { innerPadding ->
    Box(
      modifier = modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(innerPadding),
      contentAlignment = Alignment.TopCenter
    ) {
      Column(
        modifier = Modifier
          .fillMaxSize()
          .widthIn(max = 760.dp)
      ) {
        // Breadcrumb Navigation Bar
        PyqBreadcrumbBar(
          selectedUniversity = selectedUniversity,
          selectedSemester = selectedSemester,
          selectedSubject = selectedSubject,
          onSelectRoot = {
            viewModel.selectPyqUniversity(null)
          },
          onSelectUniversityStep = {
            viewModel.selectPyqSemester(null)
          },
          onSelectSemesterStep = {
            viewModel.selectPyqSubject(null)
          }
        )

        // Cloud Firestore Error Banner
        pyqSyncError?.let { errorMsg ->
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 8.dp)
              .testTag("pyq_error_banner")
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.CloudOff,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.padding(top = 2.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text(
                    text = "Unable to sync question papers",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                  )
                  Text(
                    text = errorMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                  )
                }
              }
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
              ) {
                TextButton(
                  onClick = {
                    viewModel.refreshBooks()
                    coroutineScope.launch { viewModel.refreshPreviousYearPapers() }
                  },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("pyq_retry_btn")
                ) {
                  Text(
                    "Retry",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                  )
                }
              }
            }
          }
        }

        if (isLoadingPyq) {
          LinearProgressIndicator(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("pyq_loading_indicator"),
            color = MaterialTheme.colorScheme.primary
          )
        }

        when {
          // STEP 1: University Selection (3 Universities)
          selectedUniversity == null -> {
            val universityListState = rememberLazyListState(
              initialFirstVisibleItemIndex = pyqNavState.universityListScroll.firstVisibleItemIndex,
              initialFirstVisibleItemScrollOffset = pyqNavState.universityListScroll.firstVisibleItemScrollOffset
            )
            LaunchedEffect(universityListState) {
              snapshotFlow {
                universityListState.firstVisibleItemIndex to universityListState.firstVisibleItemScrollOffset
              }.distinctUntilChanged().collect { (index, offset) ->
                viewModel.savePyqUniversityScroll(index, offset)
              }
            }
            DisposableEffect(universityListState) {
              onDispose {
                viewModel.savePyqUniversityScroll(
                  universityListState.firstVisibleItemIndex,
                  universityListState.firstVisibleItemScrollOffset
                )
              }
            }

            PyqUniversitySelectionList(
              books = mergedPyqBooks,
              publishedPyqCount = publishedPyqBooks.size,
              isLoading = isLoadingPyq,
              errorMessage = pyqSyncError,
              listState = universityListState,
              onSelectUniversity = { uni ->
                viewModel.selectPyqUniversity(uni.id)
              }
            )
          }

          // STEP 2: Semester Selection (Semesters 1–7 ONLY)
          selectedSemester == null -> {
            val activeUniversity = selectedUniversity
            key(activeUniversity.id) {
              val savedSemScroll = pyqNavState.semesterScrollFor(activeUniversity.id)
              val semesterListState = rememberLazyListState(
                initialFirstVisibleItemIndex = savedSemScroll.firstVisibleItemIndex,
                initialFirstVisibleItemScrollOffset = savedSemScroll.firstVisibleItemScrollOffset
              )
              LaunchedEffect(semesterListState, activeUniversity.id) {
                snapshotFlow {
                  semesterListState.firstVisibleItemIndex to semesterListState.firstVisibleItemScrollOffset
                }.distinctUntilChanged().collect { (index, offset) ->
                  viewModel.savePyqSemesterScroll(activeUniversity.id, index, offset)
                }
              }
              DisposableEffect(semesterListState, activeUniversity.id) {
                onDispose {
                  viewModel.savePyqSemesterScroll(
                    activeUniversity.id,
                    semesterListState.firstVisibleItemIndex,
                    semesterListState.firstVisibleItemScrollOffset
                  )
                }
              }

              PyqSemesterSelectionList(
                university = activeUniversity,
                books = mergedPyqBooks,
                isLoading = isLoadingPyq,
                errorMessage = pyqSyncError,
                listState = semesterListState,
                onSelectSemester = { sem ->
                  viewModel.selectPyqSemester(sem)
                }
              )
            }
          }

          // STEP 3: Subject Selection (Assigned PYQ subjects for the semester ONLY)
          selectedSubject == null -> {
            val activeUniversity = selectedUniversity
            val activeSemester = selectedSemester
            key(activeUniversity.id, activeSemester) {
              val savedSubjectScroll = pyqNavState.subjectScrollFor(activeUniversity.id, activeSemester)
              val subjectListState = rememberLazyListState(
                initialFirstVisibleItemIndex = savedSubjectScroll.firstVisibleItemIndex,
                initialFirstVisibleItemScrollOffset = savedSubjectScroll.firstVisibleItemScrollOffset
              )
              LaunchedEffect(subjectListState, activeUniversity.id, activeSemester) {
                snapshotFlow {
                  subjectListState.firstVisibleItemIndex to subjectListState.firstVisibleItemScrollOffset
                }.distinctUntilChanged().collect { (index, offset) ->
                  viewModel.savePyqSubjectScroll(activeUniversity.id, activeSemester, index, offset)
                }
              }
              DisposableEffect(subjectListState, activeUniversity.id, activeSemester) {
                onDispose {
                  viewModel.savePyqSubjectScroll(
                    activeUniversity.id,
                    activeSemester,
                    subjectListState.firstVisibleItemIndex,
                    subjectListState.firstVisibleItemScrollOffset
                  )
                }
              }

              PyqSubjectSelectionList(
                university = activeUniversity,
                semester = activeSemester,
                books = mergedPyqBooks,
                isLoading = isLoadingPyq,
                errorMessage = pyqSyncError,
                listState = subjectListState,
                onSelectSubject = { subj ->
                  viewModel.selectPyqSubject(subj.id)
                }
              )
            }
          }

          // STEP 4: PDF Papers List (Genuine published Firebase PDFs only)
          else -> {
            val activeUniversity = selectedUniversity
            val activeSemester = selectedSemester
            val activeSubject = selectedSubject

            Column(modifier = Modifier.fillMaxSize()) {
              OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.setPyqSearchQuery(it) },
                placeholder = { Text("Search ${activeSubject.name} papers...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                trailingIcon = {
                  if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { viewModel.setPyqSearchQuery("") }) {
                      Icon(Icons.Default.Clear, contentDescription = "Clear search")
                    }
                  }
                },
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 16.dp, vertical = 10.dp)
                  .testTag("pyq_search_field"),
                shape = RoundedCornerShape(12.dp),
                singleLine = true
              )

              Text(
                text = "Published PDF Papers (${filteredPapers.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                  .padding(horizontal = 16.dp, vertical = 4.dp)
                  .testTag("pyq_papers_header")
              )

              val subjectContentState = com.example.data.SectionContentVisibility.resolveState(
                publishedCount = subjectPapers.size,
                isLoading = isLoadingPyq,
                errorMessage = pyqSyncError
              )

              when {
                subjectContentState is com.example.data.SectionContentState.Loading -> {
                  Box(
                    modifier = Modifier
                      .fillMaxSize()
                      .verticalScroll(rememberScrollState())
                      .padding(24.dp)
                      .testTag("pyq_papers_loading_state"),
                    contentAlignment = Alignment.Center
                  ) {
                    Column(
                      horizontalAlignment = Alignment.CenterHorizontally,
                      verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                      CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                      Text(
                        text = "Syncing ${activeSubject.name} question papers…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                      )
                    }
                  }
                }
                subjectContentState is com.example.data.SectionContentState.Error -> {
                  Box(
                    modifier = Modifier
                      .fillMaxSize()
                      .verticalScroll(rememberScrollState())
                      .padding(24.dp)
                      .testTag("pyq_papers_error_state"),
                    contentAlignment = Alignment.Center
                  ) {
                    Card(
                      modifier = Modifier.fillMaxWidth(),
                      shape = RoundedCornerShape(16.dp),
                      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                      border = CardDefaults.outlinedCardBorder()
                    ) {
                      Column(
                        modifier = Modifier
                          .fillMaxWidth()
                          .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                      ) {
                        Icon(
                          imageVector = Icons.Default.CloudOff,
                          contentDescription = null,
                          modifier = Modifier.size(44.dp),
                          tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                          text = "Unable to load question papers",
                          style = MaterialTheme.typography.titleMedium,
                          fontWeight = FontWeight.SemiBold,
                          color = MaterialTheme.colorScheme.onSurface,
                          textAlign = TextAlign.Center
                        )
                        Text(
                          text = "Could not reach Cloud Firestore. Tap Retry above when your connection is restored.",
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                          textAlign = TextAlign.Center
                        )
                      }
                    }
                  }
                }
                filteredPapers.isEmpty() -> {
                  Box(
                    modifier = Modifier
                      .fillMaxSize()
                      .padding(24.dp)
                      .testTag("pyq_empty_state"),
                    contentAlignment = Alignment.Center
                  ) {
                    Card(
                      modifier = Modifier.fillMaxWidth(),
                      shape = RoundedCornerShape(16.dp),
                      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                      border = CardDefaults.outlinedCardBorder()
                    ) {
                      Column(
                        modifier = Modifier
                          .fillMaxWidth()
                          .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                      ) {
                        Icon(
                          imageVector = Icons.Outlined.Description,
                          contentDescription = null,
                          modifier = Modifier.size(48.dp),
                          tint = MaterialTheme.colorScheme.outline
                        )
                        if (subjectPapers.isEmpty()) {
                          Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.testTag("pyq_subject_coming_soon_badge")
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
                          text = if (subjectPapers.isEmpty()) {
                            "No question papers published yet"
                          } else {
                            "No question papers match your search"
                          },
                          style = MaterialTheme.typography.titleMedium,
                          fontWeight = FontWeight.SemiBold,
                          color = MaterialTheme.colorScheme.onSurface,
                          textAlign = TextAlign.Center
                        )
                        Text(
                          text = if (subjectPapers.isEmpty()) {
                            "Genuine published Firebase PDF papers for ${activeSubject.name} (Semester $activeSemester • ${activeUniversity.shortName}) will appear here once available."
                          } else {
                            "Try clearing your search query to view available ${activeSubject.name} question papers."
                          },
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                          textAlign = TextAlign.Center
                        )
                      }
                    }
                  }
                }
                else -> {
                key(activeUniversity.id, activeSemester, activeSubject.id) {
                  val savedPapersScroll = pyqNavState.papersScrollFor(
                    activeUniversity.id,
                    activeSemester,
                    activeSubject.id
                  )
                  val papersListState = rememberLazyListState(
                    initialFirstVisibleItemIndex = savedPapersScroll.firstVisibleItemIndex,
                    initialFirstVisibleItemScrollOffset = savedPapersScroll.firstVisibleItemScrollOffset
                  )
                  LaunchedEffect(papersListState, activeUniversity.id, activeSemester, activeSubject.id) {
                    snapshotFlow {
                      papersListState.firstVisibleItemIndex to papersListState.firstVisibleItemScrollOffset
                    }.distinctUntilChanged().collect { (index, offset) ->
                      viewModel.savePyqPapersScroll(
                        activeUniversity.id,
                        activeSemester,
                        activeSubject.id,
                        index,
                        offset
                      )
                    }
                  }
                  DisposableEffect(papersListState, activeUniversity.id, activeSemester, activeSubject.id) {
                    onDispose {
                      viewModel.savePyqPapersScroll(
                        activeUniversity.id,
                        activeSemester,
                        activeSubject.id,
                        papersListState.firstVisibleItemIndex,
                        papersListState.firstVisibleItemScrollOffset
                      )
                    }
                  }

                  LazyColumn(
                    state = papersListState,
                    modifier = Modifier
                      .fillMaxSize()
                      .testTag("pyq_papers_list"),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                  ) {
                    items(filteredPapers, key = { it.id }) { paper ->
                      QuestionPaperPdfCard(
                        paper = paper,
                        universityName = activeUniversity.name,
                        subjectName = activeSubject.name,
                        downloadState = downloadStates[paper.id],
                        onReadPdf = { onReadPdf(paper.id) },
                        onDownloadPdf = { viewModel.startBookDownload(context, paper) },
                        onCancelDownload = { viewModel.cancelBookDownload(paper.id) }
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

@Composable
private fun PyqBreadcrumbBar(
  selectedUniversity: PyqUniversity?,
  selectedSemester: Int?,
  selectedSubject: PyqSubject?,
  onSelectRoot: () -> Unit,
  onSelectUniversityStep: () -> Unit,
  onSelectSemesterStep: () -> Unit
) {
  Surface(
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 1.dp,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("pyq_breadcrumb_bar")
  ) {
    LazyRow(
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      item {
        AssistChip(
          onClick = onSelectRoot,
          label = { Text("Universities", maxLines = 1) },
          modifier = Modifier.testTag("pyq_breadcrumb_universities"),
          colors = if (selectedUniversity == null) {
            AssistChipDefaults.assistChipColors(
              containerColor = MaterialTheme.colorScheme.primaryContainer,
              labelColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
          } else {
            AssistChipDefaults.assistChipColors()
          }
        )
      }
      if (selectedUniversity != null) {
        item {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
          )
        }
        item {
          AssistChip(
            onClick = onSelectUniversityStep,
            label = { Text(selectedUniversity.shortName, maxLines = 1) },
            modifier = Modifier.testTag("pyq_breadcrumb_university"),
            colors = if (selectedSemester == null) {
              AssistChipDefaults.assistChipColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                labelColor = MaterialTheme.colorScheme.onPrimaryContainer
              )
            } else {
              AssistChipDefaults.assistChipColors()
            }
          )
        }
      }
      if (selectedSemester != null) {
        item {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
          )
        }
        item {
          AssistChip(
            onClick = onSelectSemesterStep,
            label = { Text("Semester $selectedSemester", maxLines = 1) },
            modifier = Modifier.testTag("pyq_breadcrumb_semester"),
            colors = if (selectedSubject == null) {
              AssistChipDefaults.assistChipColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                labelColor = MaterialTheme.colorScheme.onPrimaryContainer
              )
            } else {
              AssistChipDefaults.assistChipColors()
            }
          )
        }
      }
      if (selectedSubject != null) {
        item {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
          )
        }
        item {
          AssistChip(
            onClick = {},
            label = { Text(selectedSubject.name, maxLines = 1) },
            modifier = Modifier.testTag("pyq_breadcrumb_subject"),
            colors = AssistChipDefaults.assistChipColors(
              containerColor = MaterialTheme.colorScheme.primaryContainer,
              labelColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
          )
        }
      }
    }
  }
}

@Composable
private fun PyqUniversitySelectionList(
  books: List<Book>,
  publishedPyqCount: Int,
  isLoading: Boolean,
  errorMessage: String?,
  listState: LazyListState,
  onSelectUniversity: (PyqUniversity) -> Unit
) {
  val showOverallComingSoon = com.example.data.SectionContentVisibility.shouldShowComingSoon(
    publishedCount = publishedPyqCount,
    isLoading = isLoading,
    errorMessage = errorMessage
  )
  LazyColumn(
    state = listState,
    modifier = Modifier
      .fillMaxSize()
      .testTag("pyq_university_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    if (showOverallComingSoon) {
      item {
        PreviousYearPapersComingSoonBanner(
          onClick = null,
          showExploreAction = false,
          bannerTestTag = "pyq_screen_coming_soon_banner"
        )
      }
    }

    item {
      Column(
        modifier = Modifier.padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(
          text = "Select University",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface
        )
        Text(
          text = "Choose your university to browse Semester 1–7 previous year question papers.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }

    items(PyqCatalog.universities, key = { it.id }) { university ->
      val paperCount = remember(books, university.id) {
        PyqCatalog.countPapersForUniversity(books, university.id)
      }
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 64.dp)
          .clip(RoundedCornerShape(14.dp))
          .clickable { onSelectUniversity(university) }
          .testTag("pyq_university_card_${university.id}"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = CardDefaults.outlinedCardBorder()
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
          Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(44.dp)
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Outlined.School,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
              )
            }
          }
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
          ) {
            Text(
              text = university.name,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = "${university.location} • Semesters 1–7",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
              text = when {
                paperCount == 1 -> "1 published PDF paper"
                paperCount > 1 -> "$paperCount published PDF papers"
                isLoading -> "Syncing…"
                !errorMessage.isNullOrBlank() -> "Unavailable"
                else -> "0 published PDF papers"
              },
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = if (paperCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Open ${university.name}",
            tint = MaterialTheme.colorScheme.primary
          )
        }
      }
    }
  }
}

@Composable
private fun PyqSemesterSelectionList(
  university: PyqUniversity,
  books: List<Book>,
  isLoading: Boolean,
  errorMessage: String?,
  listState: LazyListState,
  onSelectSemester: (Int) -> Unit
) {
  val universityPaperCount = remember(books, university.id) {
    PyqCatalog.countPapersForUniversity(books, university.id)
  }
  val showUniversityComingSoon = com.example.data.SectionContentVisibility.shouldShowComingSoon(
    publishedCount = universityPaperCount,
    isLoading = isLoading,
    errorMessage = errorMessage
  )

  LazyColumn(
    state = listState,
    modifier = Modifier
      .fillMaxSize()
      .testTag("pyq_semester_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    if (showUniversityComingSoon) {
      item(key = "pyq_uni_coming_soon_${university.id}") {
        PreviousYearPapersComingSoonBanner(
          onClick = null,
          showExploreAction = false,
          bannerTestTag = "pyq_university_coming_soon_banner_${university.id}"
        )
      }
    }

    item {
      Column(
        modifier = Modifier.padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(
          text = "${university.name} • Semesters",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface
        )
        Text(
          text = "Select a semester (Semester 1–7) to view its assigned PYQ subjects.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }

    items(PyqCatalog.semesters, key = { it }) { semester ->
      val semSubjects = remember(semester) { PyqCatalog.subjectsForSemester(semester) }
      val paperCount = remember(books, university.id, semester) {
        PyqCatalog.countPapersForUniversitySemester(books, university.id, semester)
      }
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 64.dp)
          .clip(RoundedCornerShape(14.dp))
          .clickable { onSelectSemester(semester) }
          .testTag("pyq_semester_card_$semester"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = CardDefaults.outlinedCardBorder()
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.size(44.dp)
          ) {
            Box(contentAlignment = Alignment.Center) {
              Text(
                text = "S$semester",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
              )
            }
          }
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
          ) {
            Text(
              text = "Semester $semester",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = semSubjects.joinToString(" • ") { it.name },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = when {
                paperCount > 0 -> "${semSubjects.size} Subjects • ${if (paperCount == 1) "1 PDF" else "$paperCount PDFs"}"
                isLoading -> "${semSubjects.size} Subjects • Syncing…"
                !errorMessage.isNullOrBlank() -> "${semSubjects.size} Subjects • Unavailable"
                else -> "${semSubjects.size} Subjects • 0 PDFs"
              },
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = if (paperCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Open Semester $semester",
            tint = MaterialTheme.colorScheme.primary
          )
        }
      }
    }
  }
}

@Composable
private fun PyqSubjectSelectionList(
  university: PyqUniversity,
  semester: Int,
  books: List<Book>,
  isLoading: Boolean,
  errorMessage: String?,
  listState: LazyListState,
  onSelectSubject: (PyqSubject) -> Unit
) {
  val semesterSubjects = remember(semester) { PyqCatalog.subjectsForSemester(semester) }
  val semesterPaperCount = remember(books, university.id, semester) {
    PyqCatalog.countPapersForUniversitySemester(books, university.id, semester)
  }
  val showSemesterComingSoon = com.example.data.SectionContentVisibility.shouldShowComingSoon(
    publishedCount = semesterPaperCount,
    isLoading = isLoading,
    errorMessage = errorMessage
  )

  LazyColumn(
    state = listState,
    modifier = Modifier
      .fillMaxSize()
      .testTag("pyq_subject_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    if (showSemesterComingSoon) {
      item(key = "pyq_sem_coming_soon_${university.id}_$semester") {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("pyq_semester_coming_soon_banner_${university.id}_$semester")
        ) {
          Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Icon(
              imageVector = Icons.Outlined.Description,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = "Coming Soon • Semester $semester",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onTertiaryContainer
              )
              Text(
                text = "Published ${university.shortName} Semester $semester question papers will appear here automatically once added.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }
    }

    item {
      Column(
        modifier = Modifier.padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(
          text = "Semester $semester Subjects (${semesterSubjects.size})",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.testTag("pyq_subject_header")
        )
        Text(
          text = "${university.name} • Select a subject to view published PDF question papers.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }

    items(semesterSubjects, key = { it.id }) { subject ->
      val paperCount = remember(books, university.id, semester, subject.id) {
        PyqCatalog.countPapers(books, university.id, semester, subject.id)
      }
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 64.dp)
          .clip(RoundedCornerShape(14.dp))
          .clickable { onSelectSubject(subject) }
          .testTag("pyq_subject_card_${subject.id}"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = CardDefaults.outlinedCardBorder()
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(44.dp)
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
              )
            }
          }
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
          ) {
            Text(
              text = subject.name,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = when {
                paperCount == 1 -> "1 published PDF paper"
                paperCount > 1 -> "$paperCount published PDF papers"
                isLoading -> "Syncing…"
                !errorMessage.isNullOrBlank() -> "Unavailable"
                else -> "0 published PDF papers"
              },
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = if (paperCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Open ${subject.name}",
            tint = MaterialTheme.colorScheme.primary
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionPaperPdfCard(
  paper: Book,
  universityName: String,
  subjectName: String,
  downloadState: BookDownloadState?,
  onReadPdf: () -> Unit,
  onDownloadPdf: () -> Unit,
  onCancelDownload: () -> Unit
) {
  val isDownloaded = downloadState?.status == BookDownloadStatus.DOWNLOADED
  val isDownloading = downloadState?.status == BookDownloadStatus.DOWNLOADING
  val isFailed = downloadState?.status == BookDownloadStatus.FAILED

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("pyq_paper_card_${paper.id}"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Surface(
          color = MaterialTheme.colorScheme.primaryContainer,
          shape = RoundedCornerShape(6.dp)
        ) {
          Text(
            text = "PDF Available",
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }
        if (paper.year.isNotBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(6.dp)
          ) {
            Text(
              text = paper.year,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
          }
        }
        if (isDownloaded) {
          Surface(
            color = SageAccent.copy(alpha = 0.16f),
            shape = RoundedCornerShape(6.dp)
          ) {
            Text(
              text = "Offline Ready",
              color = SageAccent,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
          }
        }
      }

      Text(
        text = paper.title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
      )

      val subtitle = listOfNotNull(
        universityName.takeIf { it.isNotBlank() },
        subjectName.takeIf { it.isNotBlank() },
        paper.fileSize?.takeIf { it.isNotBlank() }
      ).joinToString(" • ")

      if (subtitle.isNotBlank()) {
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
      }

      if (paper.description.isNotBlank()) {
        Text(
          text = paper.description,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
      }

      if (isDownloading && downloadState != null) {
        val pct = downloadState.progressPercent
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
          if (pct != null) {
            LinearProgressIndicator(
              progress = { downloadState.progress.coerceIn(0f, 1f) },
              modifier = Modifier.fillMaxWidth(),
              color = TealPrimary
            )
            Text(
              text = "Downloading $pct% (${BookDownloadManager.formatFileSize(downloadState.downloadedBytes)} / ${BookDownloadManager.formatFileSize(downloadState.totalBytes)})",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          } else {
            LinearProgressIndicator(
              modifier = Modifier.fillMaxWidth(),
              color = TealPrimary
            )
            Text(
              text = "Downloading (${BookDownloadManager.formatFileSize(downloadState.downloadedBytes)})...",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }

      if (isFailed && !downloadState?.errorMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier.fillMaxWidth()
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Text(
              text = downloadState?.errorMessage ?: "Download failed.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDownloadPdf) {
              Text(
                "Retry",
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
              )
            }
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Button(
          onClick = onReadPdf,
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("pyq_read_pdf_${paper.id}"),
          colors = if (isDownloaded) ButtonDefaults.buttonColors(containerColor = SageAccent) else ButtonDefaults.buttonColors(),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(
            imageVector = if (isDownloaded) Icons.Default.OfflinePin else Icons.AutoMirrored.Filled.MenuBook,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = if (isDownloaded) "Read Offline" else "Read PDF",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }

        OutlinedButton(
          onClick = {
            when {
              isDownloading -> onCancelDownload()
              isDownloaded -> onReadPdf()
              else -> onDownloadPdf()
            }
          },
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("pyq_download_pdf_${paper.id}"),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(
            imageVector = when {
              isDownloading -> Icons.Default.Close
              isDownloaded -> Icons.Default.CheckCircle
              else -> Icons.Default.Download
            },
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = when {
              isDownloading -> "Cancel"
              isDownloaded -> "Downloaded"
              else -> "Download PDF"
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
    }
  }
}
