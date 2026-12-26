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
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.SubjectCategoryCatalog
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.data.model.ResearchPaperStatus
import com.example.ui.NursingViewModel
import com.example.ui.SubjectDetailUiState
import com.example.ui.components.BookDetailedCard
import com.example.ui.components.getCategoryIcon
import com.example.ui.theme.*

enum class SubjectSection(val label: String) {
  RECOMMENDED("Recommended"),
  REFERENCE("Reference"),
  INDIAN("Indian Books"),
  INTERNATIONAL("Int'l Books"),
  RESEARCH("Research"),
  MCQS("MCQs & Tests"),
  PYQS("Previous Papers"),
  CLINICAL("Practical Resources")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SubjectDetailScreen(
  categoryId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onOpenBook: (String) -> Unit,
  onReadBook: (String) -> Unit,
  onStartQuiz: (String) -> Unit,
  onOpenProcedure: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val categories by viewModel.categories.collectAsState()
  val books by viewModel.books.collectAsState()
  val isLoadingBooks by viewModel.isLoadingBooks.collectAsState()
  val booksError by viewModel.booksError.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val studyMaterials by viewModel.studyMaterials.collectAsState()
  val researchPapers by viewModel.researchPapers.collectAsState()
  val isLoadingResearchPapers by viewModel.isLoadingResearchPapers.collectAsState()
  val researchPapersError by viewModel.researchPapersError.collectAsState()
  val previousYearPapers by viewModel.previousYearPapers.collectAsState()
  val isLoadingPreviousYearPapers by viewModel.isLoadingPreviousYearPapers.collectAsState()
  val previousYearPapersError by viewModel.previousYearPapersError.collectAsState()
  val mcqs by viewModel.mcqs.collectAsState()
  val procedures by viewModel.procedures.collectAsState()

  val category = remember(categories, categoryId) {
    SubjectCategoryCatalog.resolveCategory(
      categories = categories,
      requestedCategoryId = categoryId,
      suggestedName = categoryId
    ) ?: categories.firstOrNull { it.code.equals(categoryId.trim(), ignoreCase = true) }
      ?: categories.firstOrNull()
  } ?: return

  val subjectDetailStates by viewModel.subjectDetailStates.collectAsState()
  val subjectState = subjectDetailStates[category.id] ?: SubjectDetailUiState()
  val selectedSection = subjectState.selectedSection

  // Filter books belonging to this category (supports legacy Applied Anatomy & Applied Physiology books, deduplicated by document ID)
  val categoryBooks = remember(books, category) {
    SubjectCategoryCatalog.filterBooksForCategory(books, category)
  }

  val recommendedBooks = remember(categoryBooks) {
    categoryBooks.filter { it.isRecommended }
  }

  val referenceBooks = remember(categoryBooks) {
    categoryBooks.filter { it.bookType == BookType.REFERENCE_BOOK }
  }

  val indianBooks = remember(categoryBooks) {
    categoryBooks.filter { it.origin == BookOrigin.INDIAN }
  }

  val internationalBooks = remember(categoryBooks) {
    categoryBooks.filter { it.origin == BookOrigin.INTERNATIONAL }
  }

  val subjectResearch = remember(researchPapers, category) {
    researchPapers
      .filter { it.status == ResearchPaperStatus.PUBLISHED && !it.isSampleReference }
      .distinctBy { it.id }
      .filter { SubjectCategoryCatalog.subjectTextMatchesCategory(it.subject, category) }
  }

  val subjectMcqs = remember(mcqs, category) {
    mcqs.filter { SubjectCategoryCatalog.subjectTextMatchesCategory(it.subject, category) }
  }

  val subjectPublishedPyqs = remember(previousYearPapers, books, category) {
    com.example.data.SectionContentVisibility.publishedPyqPapers(previousYearPapers, books)
      .filter { paper ->
        SubjectCategoryCatalog.bookMatchesCategoryId(paper, category.id, category.name) ||
          SubjectCategoryCatalog.subjectTextMatchesCategory(paper.categoryName, category) ||
          SubjectCategoryCatalog.subjectTextMatchesCategory(paper.title, category)
      }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = category.name,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = "${category.code} • INC B.Sc. Curriculum",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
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
              .testTag("subject_detail_back")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        }
      )
    }
  ) { innerPadding ->
    Column(
      modifier = modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(innerPadding)
    ) {
      // 1. Subject Header Overview Card
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
      ) {
        Column(modifier = Modifier.padding(14.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
          ) {
            Box(
              modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(category.colorHex).copy(alpha = 0.15f)),
              contentAlignment = Alignment.Center
            ) {
              Icon(
                imageVector = getCategoryIcon(category.iconName),
                contentDescription = null,
                tint = Color(category.colorHex),
                modifier = Modifier.size(24.dp)
              )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                text = category.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Text(
                  text = "Course Code: ${category.code}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.primary,
                  fontWeight = FontWeight.SemiBold,
                  modifier = Modifier.padding(top = 2.dp)
                )
                Surface(
                  color = MaterialTheme.colorScheme.primaryContainer,
                  shape = RoundedCornerShape(6.dp)
                ) {
                  Text(
                    text = "Sem ${category.semesters.joinToString(", ")}",
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                  )
                }
              }
            }
          }

          Spacer(modifier = Modifier.height(8.dp))

          Text(
            text = category.description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )

          // Integrated modules if any (e.g. BCLS, IMNCI, Safe Delivery App, First Aid)
          if (category.integratedModules.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
              color = AmberAlert.copy(alpha = 0.12f),
              shape = RoundedCornerShape(6.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Row(
                modifier = Modifier.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Icon(Icons.Default.Verified, contentDescription = null, tint = AmberAlert, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = "INC Integrated Modules: ${category.integratedModules.joinToString(" • ")}",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary
                )
              }
            }
          }
        }
      }

      // 2. Section Selector Tabs (Scrollable for all sections)
      ScrollableTabRow(
        selectedTabIndex = selectedSection.ordinal,
        edgePadding = 16.dp,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.primary
      ) {
        SubjectSection.values().forEach { section ->
          Tab(
            selected = selectedSection == section,
            onClick = { viewModel.setSubjectDetailSection(category.id, section) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("subject_section_tab_${section.name}"),
            text = {
              Text(
                text = section.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selectedSection == section) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false
              )
            }
          )
        }
      }

      // 3. Section Content
      key(category.id, selectedSection) {
        val savedScroll = subjectState.scrollFor(selectedSection)
        val subjectDetailListState = rememberLazyListState(
          initialFirstVisibleItemIndex = savedScroll.firstVisibleItemIndex,
          initialFirstVisibleItemScrollOffset = savedScroll.firstVisibleItemScrollOffset
        )
        LaunchedEffect(subjectDetailListState, category.id, selectedSection) {
          snapshotFlow {
            subjectDetailListState.firstVisibleItemIndex to subjectDetailListState.firstVisibleItemScrollOffset
          }.distinctUntilChanged().collect { (index, offset) ->
            viewModel.saveSubjectDetailScroll(category.id, selectedSection, index, offset)
          }
        }
        DisposableEffect(subjectDetailListState, category.id, selectedSection) {
          onDispose {
            viewModel.saveSubjectDetailScroll(
              category.id,
              selectedSection,
              subjectDetailListState.firstVisibleItemIndex,
              subjectDetailListState.firstVisibleItemScrollOffset
            )
          }
        }

        LazyColumn(
          state = subjectDetailListState,
          modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag("subject_detail_list"),
          contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
        when (selectedSection) {
          SubjectSection.RECOMMENDED -> {
            item {
              SectionTitle("Recommended INC Textbooks (${recommendedBooks.size})")
            }
            val recState = com.example.data.SectionContentVisibility.resolveState(
              publishedCount = recommendedBooks.size,
              isLoading = isLoadingBooks,
              errorMessage = booksError
            )
            when (recState) {
              is com.example.data.SectionContentState.Loading -> {
                item { SubjectSectionLoadingPlaceholder("Syncing recommended textbooks…") }
              }
              is com.example.data.SectionContentState.Error -> {
                item { SubjectSectionErrorPlaceholder("Unable to load recommended textbooks right now.") }
              }
              is com.example.data.SectionContentState.Empty -> {
                item { EmptySectionPlaceholder("No recommended textbooks flagged yet.", showComingSoonBadge = true) }
              }
              is com.example.data.SectionContentState.HasContent -> {
                items(recommendedBooks, key = { it.id }) { book ->
                  val dlStates by viewModel.bookDownloadStates.collectAsState()
                  val ctx = androidx.compose.ui.platform.LocalContext.current
                  BookDetailedCard(
                    book = book,
                    onReadBook = { onReadBook(book.id) },
                    onViewDetails = { onOpenBook(book.id) },
                    onBookmarkClick = { viewModel.toggleBookBookmark(book.id) },
                    isBookmarked = profile.bookmarkedBookIds.contains(book.id),
                    downloadState = dlStates[book.id],
                    onDownloadClick = { viewModel.startBookDownload(ctx, book) },
                    onCancelDownload = { viewModel.cancelBookDownload(book.id) },
                    onReadOffline = { onReadBook(book.id) }
                  )
                }
              }
            }
          }

          SubjectSection.REFERENCE -> {
            item {
              SectionTitle("Standard Reference Books (${referenceBooks.size})")
            }
            val refState = com.example.data.SectionContentVisibility.resolveState(
              publishedCount = referenceBooks.size,
              isLoading = isLoadingBooks,
              errorMessage = booksError
            )
            when (refState) {
              is com.example.data.SectionContentState.Loading -> {
                item { SubjectSectionLoadingPlaceholder("Syncing reference books…") }
              }
              is com.example.data.SectionContentState.Error -> {
                item { SubjectSectionErrorPlaceholder("Unable to load reference books right now.") }
              }
              is com.example.data.SectionContentState.Empty -> {
                item { EmptySectionPlaceholder("No reference books listed for this subject.", showComingSoonBadge = true) }
              }
              is com.example.data.SectionContentState.HasContent -> {
                items(referenceBooks, key = { it.id }) { book ->
                  val dlStates by viewModel.bookDownloadStates.collectAsState()
                  val ctx = androidx.compose.ui.platform.LocalContext.current
                  BookDetailedCard(
                    book = book,
                    onReadBook = { onReadBook(book.id) },
                    onViewDetails = { onOpenBook(book.id) },
                    onBookmarkClick = { viewModel.toggleBookBookmark(book.id) },
                    isBookmarked = profile.bookmarkedBookIds.contains(book.id),
                    downloadState = dlStates[book.id],
                    onDownloadClick = { viewModel.startBookDownload(ctx, book) },
                    onCancelDownload = { viewModel.cancelBookDownload(book.id) },
                    onReadOffline = { onReadBook(book.id) }
                  )
                }
              }
            }
          }

          SubjectSection.INDIAN -> {
            item {
              SectionTitle("Indian Nursing Books & Authors (${indianBooks.size})")
            }
            val indState = com.example.data.SectionContentVisibility.resolveState(
              publishedCount = indianBooks.size,
              isLoading = isLoadingBooks,
              errorMessage = booksError
            )
            when (indState) {
              is com.example.data.SectionContentState.Loading -> {
                item { SubjectSectionLoadingPlaceholder("Syncing Indian nursing textbooks…") }
              }
              is com.example.data.SectionContentState.Error -> {
                item { SubjectSectionErrorPlaceholder("Unable to load Indian edition books right now.") }
              }
              is com.example.data.SectionContentState.Empty -> {
                item { EmptySectionPlaceholder("No Indian edition books found.", showComingSoonBadge = true) }
              }
              is com.example.data.SectionContentState.HasContent -> {
                items(indianBooks, key = { it.id }) { book ->
                  val dlStates by viewModel.bookDownloadStates.collectAsState()
                  val ctx = androidx.compose.ui.platform.LocalContext.current
                  BookDetailedCard(
                    book = book,
                    onReadBook = { onReadBook(book.id) },
                    onViewDetails = { onOpenBook(book.id) },
                    onBookmarkClick = { viewModel.toggleBookBookmark(book.id) },
                    isBookmarked = profile.bookmarkedBookIds.contains(book.id),
                    downloadState = dlStates[book.id],
                    onDownloadClick = { viewModel.startBookDownload(ctx, book) },
                    onCancelDownload = { viewModel.cancelBookDownload(book.id) },
                    onReadOffline = { onReadBook(book.id) }
                  )
                }
              }
            }
          }

          SubjectSection.INTERNATIONAL -> {
            item {
              SectionTitle("International Nursing Books (${internationalBooks.size})")
            }
            val intlState = com.example.data.SectionContentVisibility.resolveState(
              publishedCount = internationalBooks.size,
              isLoading = isLoadingBooks,
              errorMessage = booksError
            )
            when (intlState) {
              is com.example.data.SectionContentState.Loading -> {
                item { SubjectSectionLoadingPlaceholder("Syncing International nursing textbooks…") }
              }
              is com.example.data.SectionContentState.Error -> {
                item { SubjectSectionErrorPlaceholder("Unable to load International editions right now.") }
              }
              is com.example.data.SectionContentState.Empty -> {
                item { EmptySectionPlaceholder("No International editions listed.", showComingSoonBadge = true) }
              }
              is com.example.data.SectionContentState.HasContent -> {
                items(internationalBooks, key = { it.id }) { book ->
                  val dlStates by viewModel.bookDownloadStates.collectAsState()
                  val ctx = androidx.compose.ui.platform.LocalContext.current
                  BookDetailedCard(
                    book = book,
                    onReadBook = { onReadBook(book.id) },
                    onViewDetails = { onOpenBook(book.id) },
                    onBookmarkClick = { viewModel.toggleBookBookmark(book.id) },
                    isBookmarked = profile.bookmarkedBookIds.contains(book.id),
                    downloadState = dlStates[book.id],
                    onDownloadClick = { viewModel.startBookDownload(ctx, book) },
                    onCancelDownload = { viewModel.cancelBookDownload(book.id) },
                    onReadOffline = { onReadBook(book.id) }
                  )
                }
              }
            }
          }

          SubjectSection.RESEARCH -> {
            item {
              SectionTitle("Evidence-Based Research Articles (${subjectResearch.size})")
            }
            val researchState = com.example.data.SectionContentVisibility.resolveState(
              publishedCount = subjectResearch.size,
              isLoading = isLoadingResearchPapers,
              errorMessage = researchPapersError
            )
            when (researchState) {
              is com.example.data.SectionContentState.Loading -> {
                item { SubjectSectionLoadingPlaceholder("Syncing research articles…") }
              }
              is com.example.data.SectionContentState.Error -> {
                item { SubjectSectionErrorPlaceholder("Unable to load research articles right now.") }
              }
              is com.example.data.SectionContentState.Empty -> {
                item { EmptySectionPlaceholder("No research articles indexed for this subject yet.", showComingSoonBadge = true) }
              }
              is com.example.data.SectionContentState.HasContent -> {
              items(subjectResearch) { paper ->
                Card(
                  shape = RoundedCornerShape(10.dp),
                  colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                  border = CardDefaults.outlinedCardBorder()
                ) {
                  Column(modifier = Modifier.padding(14.dp)) {
                    FlowRow(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                      verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                      Surface(
                        color = if (paper.hasValidPdf) {
                          MaterialTheme.colorScheme.primaryContainer
                        } else {
                          MaterialTheme.colorScheme.surfaceVariant
                        },
                        shape = RoundedCornerShape(4.dp)
                      ) {
                        Text(
                          text = if (paper.hasValidPdf) "PDF Available" else "PDF not available",
                          style = MaterialTheme.typography.labelSmall,
                          color = if (paper.hasValidPdf) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                          } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                          },
                          fontWeight = FontWeight.SemiBold,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                      text = paper.title,
                      style = MaterialTheme.typography.titleMedium,
                      fontWeight = FontWeight.Bold,
                      color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                      text = "${paper.authors} • ${paper.journal} (${paper.publicationYear})",
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                      text = paper.abstractText,
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.onSurface,
                      maxLines = 3,
                      overflow = TextOverflow.Ellipsis
                    )
                  }
                }
              }
              }
            }
          }

          SubjectSection.MCQS -> {
            if (subjectMcqs.isEmpty()) {
              item { EmptySectionPlaceholder("No practice MCQs published for this subject yet.") }
            } else {
              item {
                Card(
                  shape = RoundedCornerShape(12.dp),
                  colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                  Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                      text = "Interactive MCQ Test on ${category.name}",
                      style = MaterialTheme.typography.titleMedium,
                      fontWeight = FontWeight.Bold,
                      color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                      text = "Test your clinical competencies, INC objectives & drug guidelines.",
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                      onClick = { onStartQuiz(category.name) },
                      modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                      colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                    ) {
                      Icon(Icons.Default.Quiz, contentDescription = null, modifier = Modifier.size(18.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text("Start MCQ Practice Quiz")
                    }
                  }
                }
              }
              items(subjectMcqs) { q ->
                Card(
                  shape = RoundedCornerShape(10.dp),
                  colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                  border = CardDefaults.outlinedCardBorder()
                ) {
                  Column(modifier = Modifier.padding(14.dp)) {
                    Text(q.question, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Correct Answer: ${q.options[q.correctOptionIndex]}", style = MaterialTheme.typography.bodyMedium, color = SageAccent, fontWeight = FontWeight.SemiBold)
                    Text("Rationale: ${q.explanation}", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                  }
                }
              }
            }
          }

          SubjectSection.PYQS -> {
            item {
              SectionTitle("Previous-Year University Questions")
            }
            val legacyPyqs = studyMaterials.filter { it.type == com.example.data.model.StudyMaterialType.EXAM_PAPER }
            val totalPyqCount = subjectPublishedPyqs.size + legacyPyqs.size
            val pyqState = com.example.data.SectionContentVisibility.resolveState(
              publishedCount = totalPyqCount,
              isLoading = isLoadingBooks || isLoadingPreviousYearPapers,
              errorMessage = previousYearPapersError ?: booksError
            )
            when (pyqState) {
              is com.example.data.SectionContentState.Loading -> {
                item { SubjectSectionLoadingPlaceholder("Syncing previous year question papers…") }
              }
              is com.example.data.SectionContentState.Error -> {
                item { SubjectSectionErrorPlaceholder("Unable to load previous year question papers right now.") }
              }
              is com.example.data.SectionContentState.Empty -> {
                item { EmptySectionPlaceholder("No previous question papers available.", showComingSoonBadge = true) }
              }
              is com.example.data.SectionContentState.HasContent -> {
                items(subjectPublishedPyqs, key = { "pyq_${it.id}" }) { paper ->
                  Card(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clip(RoundedCornerShape(10.dp))
                      .clickable { onReadBook(paper.id) },
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = CardDefaults.outlinedCardBorder()
                  ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                      Text(paper.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                      Text(
                        "${paper.publisher} • ${paper.year}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TealPrimary
                      )
                      if (paper.description.isNotBlank()) {
                        Text(
                          paper.description,
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                          maxLines = 2,
                          overflow = TextOverflow.Ellipsis
                        )
                      }
                    }
                  }
                }
                items(legacyPyqs) { exam ->
                  Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = CardDefaults.outlinedCardBorder()
                  ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                      Text(exam.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                      Text("${exam.semester} • Model Answer Key Included", style = MaterialTheme.typography.labelSmall, color = TealPrimary)
                      Text(exam.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                  }
                }
              }
            }
          }

          SubjectSection.CLINICAL -> {
            item {
              SectionTitle("Practical & Clinical Skill Protocols")
            }
            if (procedures.isEmpty()) {
              item { EmptySectionPlaceholder("No clinical skill protocols published yet.") }
            } else {
              items(procedures) { proc ->
                Card(
                  modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onOpenProcedure(proc.id) },
                  colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                  border = CardDefaults.outlinedCardBorder()
                ) {
                  Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                      verticalAlignment = Alignment.CenterVertically
                    ) {
                      Text(
                        text = proc.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                      )
                      Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(proc.overview, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${proc.steps.size} Verified Clinical Steps with Rationales", style = MaterialTheme.typography.labelSmall, color = SageAccent, fontWeight = FontWeight.Bold)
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
private fun SectionTitle(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.titleMedium,
    fontWeight = FontWeight.Bold,
    color = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.padding(vertical = 4.dp)
  )
}

@Composable
private fun EmptySectionPlaceholder(
  message: String,
  showComingSoonBadge: Boolean = false
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(32.dp)
      .testTag("subject_section_empty_state"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    if (showComingSoonBadge) {
      Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.testTag("subject_section_coming_soon_badge")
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
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
  }
}

@Composable
private fun SubjectSectionLoadingPlaceholder(message: String) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(24.dp)
      .testTag("subject_section_loading_state"),
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically
  ) {
    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
    Spacer(modifier = Modifier.width(10.dp))
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun SubjectSectionErrorPlaceholder(message: String) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.errorContainer,
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 8.dp)
      .testTag("subject_section_error_state")
  ) {
    Row(
      modifier = Modifier.padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Icon(
        imageVector = Icons.Default.CloudOff,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onErrorContainer
      )
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onErrorContainer
      )
    }
  }
}
