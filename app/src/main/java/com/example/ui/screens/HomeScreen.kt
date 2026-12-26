package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.SectionContentState
import com.example.data.SectionContentVisibility
import com.example.data.model.Book
import com.example.data.model.NursingCategory
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.ui.MainTab
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.components.BookCoverCard
import com.example.ui.components.CategoryCard
import com.example.ui.components.ConnectWithUsSection
import com.example.ui.components.DosageCalculatorDialog
import com.example.ui.components.PreviousYearPapersComingSoonBanner
import com.example.ui.theme.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
  viewModel: NursingViewModel,
  onNavigateToTab: (MainTab) -> Unit,
  onOpenBook: (String) -> Unit,
  onOpenCategory: (String) -> Unit,
  onStartQuiz: (String) -> Unit,
  onOpenProcedure: (String) -> Unit,
  onOpenSearch: () -> Unit,
  onOpenBookRequests: () -> Unit = {},
  onOpenSyllabus: () -> Unit = {},
  onOpenQuestionPapers: (String?) -> Unit = {},
  onOpenCompetitiveBooks: () -> Unit = {},
  onOpenCompetitiveBookDetail: (String) -> Unit = {},
  modifier: Modifier = Modifier
) {
  val books by viewModel.books.collectAsState()
  val isLoadingBooks by viewModel.isLoadingBooks.collectAsState()
  val booksError by viewModel.booksError.collectAsState()
  val competitiveBooks by viewModel.competitiveBooks.collectAsState()
  val isLoadingCompetitiveBooks by viewModel.isLoadingCompetitiveBooks.collectAsState()
  val competitiveBooksError by viewModel.competitiveBooksError.collectAsState()
  val competitiveExamCategories by viewModel.competitiveExamCategories.collectAsState()
  val categories by viewModel.categories.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val currentUser by viewModel.currentUser.collectAsState()
  val researchPapers by viewModel.researchPapers.collectAsState()
  val isLoadingResearchPapers by viewModel.isLoadingResearchPapers.collectAsState()
  val researchPapersError by viewModel.researchPapersError.collectAsState()
  val previousYearPapers by viewModel.previousYearPapers.collectAsState()
  val isLoadingPreviousYearPapers by viewModel.isLoadingPreviousYearPapers.collectAsState()
  val previousYearPapersError by viewModel.previousYearPapersError.collectAsState()
  val procedures by viewModel.procedures.collectAsState()
  val socialMediaConfig by viewModel.socialMediaConfig.collectAsState()
  val coroutineScope = rememberCoroutineScope()

  val publishedBooks = remember(books) {
    SectionContentVisibility.publishedBooks(books)
  }
  val publishedLivePapers = remember(researchPapers) {
    SectionContentVisibility.publishedResearchPapers(researchPapers)
  }
  val spotlightPapers = remember(publishedLivePapers) {
    publishedLivePapers.take(2)
  }
  val mergedPyqBooks = remember(previousYearPapers, books) {
    com.example.data.PyqCatalog.mergePublishedPapers(previousYearPapers, books)
  }
  val publishedPyqBooks = remember(previousYearPapers, books) {
    SectionContentVisibility.publishedPyqPapers(previousYearPapers, books)
  }
  val isLoadingPyq = isLoadingBooks || isLoadingPreviousYearPapers
  val pyqError = previousYearPapersError ?: booksError
  val pyqSectionState = SectionContentVisibility.resolveState(
    publishedCount = publishedPyqBooks.size,
    isLoading = isLoadingPyq,
    errorMessage = pyqError
  )
  val featuredBooks = remember(publishedBooks) {
    publishedBooks.filter { it.isFeatured }.ifEmpty { publishedBooks.take(6) }
  }
  val booksSectionState = SectionContentVisibility.resolveState(
    publishedCount = featuredBooks.size,
    isLoading = isLoadingBooks,
    errorMessage = booksError
  )
  val researchSectionState = SectionContentVisibility.resolveState(
    publishedCount = spotlightPapers.size,
    isLoading = isLoadingResearchPapers,
    errorMessage = researchPapersError
  )
  val publishedCompetitiveBooks = remember(competitiveBooks) {
    SectionContentVisibility.publishedCompetitiveBooks(competitiveBooks)
  }
  val competitiveBooksSectionState = SectionContentVisibility.resolveState(
    publishedCount = publishedCompetitiveBooks.size,
    isLoading = isLoadingCompetitiveBooks,
    errorMessage = competitiveBooksError
  )

  LaunchedEffect(currentUser?.id) {
    if (currentUser != null && viewModel.isCloudBackendEnabled) {
      viewModel.refreshCompetitiveBooks()
      viewModel.refreshCompetitiveExamCategories()
    }
  }

  var showDosageCalc by remember { mutableStateOf(false) }

  if (showDosageCalc) {
    DosageCalculatorDialog(onDismiss = { showDosageCalc = false })
  }

  val homeNavState by viewModel.homeNavigationState.collectAsState()
  val homeFeedListState = rememberLazyListState(
    initialFirstVisibleItemIndex = homeNavState.feedScroll.firstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = homeNavState.feedScroll.firstVisibleItemScrollOffset
  )
  LaunchedEffect(homeFeedListState) {
    snapshotFlow {
      homeFeedListState.firstVisibleItemIndex to homeFeedListState.firstVisibleItemScrollOffset
    }
      .distinctUntilChanged()
      .collect { (index, offset) ->
        viewModel.saveHomeFeedScroll(index, offset)
      }
  }
  DisposableEffect(homeFeedListState) {
    onDispose {
      viewModel.saveHomeFeedScroll(
        homeFeedListState.firstVisibleItemIndex,
        homeFeedListState.firstVisibleItemScrollOffset
      )
    }
  }

  LazyColumn(
    state = homeFeedListState,
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("home_feed_list"),
    contentPadding = PaddingValues(bottom = 96.dp)
  ) {
    // 1. Welcome Hero Banner
    item {
      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        shape = RoundedCornerShape(18.dp),
        color = Color.Transparent
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
              Brush.linearGradient(
                colors = listOf(TealDark, TealPrimary, NavySecondary)
              )
            )
            .padding(18.dp)
        ) {
          val homeFontScale = LocalDensity.current.fontScale
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackHeroStreak = maxWidth < 320.dp || homeFontScale >= 1.5f
            val useTwoByTwoMetrics = maxWidth < 360.dp || homeFontScale >= 1.4f

            Column {
              val streakPill: @Composable () -> Unit = {
                Surface(
                  color = Color.White.copy(alpha = 0.2f),
                  shape = RoundedCornerShape(20.dp)
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Default.LocalFireDepartment,
                      contentDescription = "Streak",
                      tint = AmberAlert,
                      modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = "${profile.studyStreakDays}d Streak",
                      color = Color.White,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      maxLines = 1,
                      softWrap = false
                    )
                  }
                }
              }

              if (stackHeroStreak) {
                Column(
                  modifier = Modifier.fillMaxWidth(),
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Text(
                    text = "Welcome back, ${profile.studentName}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text(
                    text = "${profile.role} • ${profile.institution}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                  streakPill()
                }
              } else {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                      text = "Welcome back, ${profile.studentName}",
                      style = MaterialTheme.typography.titleMedium,
                      fontWeight = FontWeight.Bold,
                      color = Color.White,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis
                    )
                    Text(
                      text = "${profile.role} • ${profile.institution}",
                      style = MaterialTheme.typography.labelSmall,
                      color = Color.White.copy(alpha = 0.85f),
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis
                    )
                  }

                  streakPill()
                }
              }

              Spacer(modifier = Modifier.height(14.dp))

              // Prominent Search Bar Trigger
              Surface(
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(12.dp))
                  .clickable { onOpenSearch() }
                  .testTag("home_search_bar_trigger"),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp)
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Search",
                    tint = MaterialTheme.colorScheme.primary
                  )
                  Spacer(modifier = Modifier.width(10.dp))
                  Text(
                    text = "Search books, research, syllabus, procedures...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                  )
                }
              }

              Spacer(modifier = Modifier.height(14.dp))

              // Academic Snapshot Chips (Live Firebase & User State)
              if (useTwoByTwoMetrics) {
                Column(
                  modifier = Modifier.fillMaxWidth(),
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    SnapshotMetric("${books.size}", "Books", Icons.Default.MenuBook, Modifier.weight(1f))
                    SnapshotMetric("${publishedLivePapers.size}", "Research", Icons.Default.Science, Modifier.weight(1f))
                  }
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    SnapshotMetric("${profile.booksReadCount}", "Read", Icons.Default.AutoStories, Modifier.weight(1f))
                    SnapshotMetric("${profile.bookmarkedBookIds.size}", "Saved", Icons.Default.Bookmark, Modifier.weight(1f))
                  }
                }
              } else {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  SnapshotMetric("${books.size}", "Books", Icons.Default.MenuBook, Modifier.weight(1f))
                  SnapshotMetric("${publishedLivePapers.size}", "Research", Icons.Default.Science, Modifier.weight(1f))
                  SnapshotMetric("${profile.booksReadCount}", "Read", Icons.Default.AutoStories, Modifier.weight(1f))
                  SnapshotMetric("${profile.bookmarkedBookIds.size}", "Saved", Icons.Default.Bookmark, Modifier.weight(1f))
                }
              }
            }
          }
        }
      }
    }

    // 2. Explore Categories (Responsive 2-Column Grid; falls back to 1-Column on narrow + extreme font scale)
    item {
      SectionHeader(
        title = "Explore Categories",
        actionText = null,
        onActionClick = {}
      )

      val exploreFontScale = LocalDensity.current.fontScale
      BoxWithConstraints(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp)
      ) {
        val singleColumn = maxWidth < 320.dp && exploreFontScale >= 1.6f
        if (singleColumn) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            ExploreCategoryCard(
              title = "Nursing Books",
              subtitle = "Textbooks & INC Curricula",
              icon = Icons.Outlined.MenuBook,
              onClick = { onNavigateToTab(MainTab.LIBRARY) },
              modifier = Modifier.fillMaxWidth()
            )
            ExploreCategoryCard(
              title = "Research Papers",
              subtitle = "Journals & Evidence",
              icon = Icons.Outlined.Science,
              onClick = { onNavigateToTab(MainTab.RESEARCH) },
              modifier = Modifier.fillMaxWidth().testTag("home_explore_research")
            )
            ExploreCategoryCard(
              title = "Syllabus",
              subtitle = "B.Sc., M.Sc. & NP",
              icon = Icons.Outlined.School,
              onClick = { onOpenSyllabus() },
              modifier = Modifier.fillMaxWidth().testTag("home_explore_syllabus")
            )
            ExploreCategoryCard(
              title = "Clinical Skills",
              subtitle = "Specialty Video Library",
              icon = Icons.Outlined.Healing,
              onClick = {
                viewModel.setClinicalStudySegment(0)
                onNavigateToTab(MainTab.CLINICAL_STUDY)
              },
              modifier = Modifier.fillMaxWidth().testTag("home_explore_clinical")
            )
            ExploreCategoryCard(
              title = "Drug Guide",
              subtitle = "Dosage & Formularies",
              icon = Icons.Outlined.Medication,
              onClick = { showDosageCalc = true },
              modifier = Modifier.fillMaxWidth()
            )
            ExploreCategoryCard(
              title = "Question Papers",
              subtitle = "JU • KU • IUST Exam PDFs",
              icon = Icons.Outlined.Description,
              onClick = { onOpenQuestionPapers(null) },
              modifier = Modifier.fillMaxWidth().testTag("home_explore_pyq")
            )
            ExploreCategoryCard(
              title = "Competitive Books",
              subtitle = "NORCET • NCLEX • ESIC • CHO",
              icon = Icons.Outlined.WorkspacePremium,
              onClick = { onOpenCompetitiveBooks() },
              modifier = Modifier.fillMaxWidth().testTag("home_explore_competitive_books")
            )
          }
        } else {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            // Row 1: Nursing Books & Research Papers
            Row(
              modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              ExploreCategoryCard(
                title = "Nursing Books",
                subtitle = "Textbooks & INC Curricula",
                icon = Icons.Outlined.MenuBook,
                onClick = { onNavigateToTab(MainTab.LIBRARY) },
                modifier = Modifier.weight(1f).fillMaxHeight()
              )
              ExploreCategoryCard(
                title = "Research Papers",
                subtitle = "Journals & Evidence",
                icon = Icons.Outlined.Science,
                onClick = { onNavigateToTab(MainTab.RESEARCH) },
                modifier = Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .testTag("home_explore_research")
              )
            }

            // Row 2: Syllabus & Clinical Skills
            Row(
              modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              ExploreCategoryCard(
                title = "Syllabus",
                subtitle = "B.Sc., M.Sc. & NP",
                icon = Icons.Outlined.School,
                onClick = { onOpenSyllabus() },
                modifier = Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .testTag("home_explore_syllabus")
              )
              ExploreCategoryCard(
                title = "Clinical Skills",
                subtitle = "Specialty Video Library",
                icon = Icons.Outlined.Healing,
                onClick = {
                  viewModel.setClinicalStudySegment(0)
                  onNavigateToTab(MainTab.CLINICAL_STUDY)
                },
                modifier = Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .testTag("home_explore_clinical")
              )
            }

            // Row 3: Drug Guide & Previous Year Question Papers
            Row(
              modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              ExploreCategoryCard(
                title = "Drug Guide",
                subtitle = "Dosage & Formularies",
                icon = Icons.Outlined.Medication,
                onClick = { showDosageCalc = true },
                modifier = Modifier.weight(1f).fillMaxHeight()
              )
              ExploreCategoryCard(
                title = "Question Papers",
                subtitle = "JU • KU • IUST Exam PDFs",
                icon = Icons.Outlined.Description,
                onClick = { onOpenQuestionPapers(null) },
                modifier = Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .testTag("home_explore_pyq")
              )
            }

            // Row 4: Competitive Books (Dedicated Nursing Exam Preparation Library)
            Row(
              modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              ExploreCategoryCard(
                title = "Competitive Books",
                subtitle = "NORCET • NCLEX • ESIC • CHO",
                icon = Icons.Outlined.WorkspacePremium,
                onClick = { onOpenCompetitiveBooks() },
                modifier = Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .testTag("home_explore_competitive_books")
              )
              Spacer(modifier = Modifier.weight(1f))
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(8.dp))
    }

    // 3. Quick Action Shortcut Pills
    item {
      LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(bottom = 12.dp)
      ) {
        item {
          QuickPill("All Books", Icons.Default.Book, TealPrimary) {
            onNavigateToTab(MainTab.LIBRARY)
          }
        }
        item {
          QuickPill("Competitive Books", Icons.Default.School, AmberAlert) {
            onOpenCompetitiveBooks()
          }
        }
        item {
          QuickPill("Research Papers", Icons.Default.Science, Color(0xFF4F46E5)) {
            onNavigateToTab(MainTab.RESEARCH)
          }
        }
        item {
          QuickPill("Clinical Procedures", Icons.Default.Healing, SageAccent) {
            viewModel.setClinicalStudySegment(0)
            onNavigateToTab(MainTab.CLINICAL_STUDY)
          }
        }
        item {
          QuickPill("Dosage Calculator", Icons.Default.Calculate, AmberAlert) {
            showDosageCalc = true
          }
        }
        item {
          QuickPill("Syllabus", Icons.Default.School, Color(0xFF0284C7)) {
            onOpenSyllabus()
          }
        }
        if (currentUser?.role == com.example.data.model.UserRole.STUDENT ||
          currentUser?.role == com.example.data.model.UserRole.TEACHER
        ) {
          item {
            QuickPill("Request Book", Icons.Default.Feedback, TealPrimary) {
              onOpenBookRequests()
            }
          }
        }
      }
    }

    // 3A. Competitive Books Section (Dedicated Exam Preparation Books — dynamic Firebase visibility)
    item {
      Box(modifier = Modifier.testTag("home_competitive_books_section_header")) {
        SectionHeader(
          title = "Competitive Books",
          actionText = if (publishedCompetitiveBooks.isNotEmpty()) {
            "See All (${publishedCompetitiveBooks.size})"
          } else {
            "Explore"
          },
          onActionClick = { onOpenCompetitiveBooks() }
        )
      }

      when (competitiveBooksSectionState) {
        is SectionContentState.Loading -> {
          HomeSectionLoadingCard(
            message = "Syncing competitive exam books…",
            testTagName = "home_competitive_books_loading_card"
          )
        }
        is SectionContentState.Error -> {
          HomeSectionErrorCard(
            title = "Unable to load Competitive Books",
            message = competitiveBooksSectionState.message,
            onRetry = {
              coroutineScope.launch {
                viewModel.refreshCompetitiveBooks()
                viewModel.refreshCompetitiveExamCategories()
              }
            },
            testTagName = "home_competitive_books_error_card"
          )
        }
        is SectionContentState.Empty -> {
          Card(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 4.dp)
              .padding(bottom = 12.dp)
              .clip(RoundedCornerShape(14.dp))
              .clickable { onOpenCompetitiveBooks() }
              .testTag("home_competitive_books_coming_soon_card"),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              Box(
                modifier = Modifier
                  .size(44.dp)
                  .clip(RoundedCornerShape(10.dp))
                  .background(AmberAlert.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
              ) {
                Icon(
                  imageVector = Icons.Default.School,
                  contentDescription = null,
                  tint = AmberAlert,
                  modifier = Modifier.size(24.dp)
                )
              }
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Text(
                    text = "Competitive Exam Prep",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                  Surface(
                    color = AmberAlert.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(10.dp)
                  ) {
                    Text(
                      text = "Coming Soon",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = AmberAlert,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                }
                Text(
                  text = "AIIMS NORCET, NCLEX-RN, ESIC, DSSSB, RRB, CHO & state exam books will appear here once published.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              }
              Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = "Open Competitive Books",
                tint = MaterialTheme.colorScheme.primary
              )
            }
          }
        }
        is SectionContentState.HasContent -> {
          LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
              .padding(bottom = 14.dp)
              .testTag("home_competitive_books_row")
          ) {
            items(publishedCompetitiveBooks.take(6), key = { it.id }) { compBook ->
              val primaryCat = remember(compBook.examCategoryIds, competitiveExamCategories) {
                com.example.data.CompetitiveBooksCatalog
                  .resolveCategoryNames(compBook.examCategoryIds, competitiveExamCategories)
                  .firstOrNull()
                  ?: "Exam Prep"
              }
              Card(
                modifier = Modifier
                  .width(236.dp)
                  .clip(RoundedCornerShape(14.dp))
                  .clickable { onOpenCompetitiveBookDetail(compBook.id) }
                  .testTag("home_competitive_book_card_${compBook.id}"),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
              ) {
                Row(
                  modifier = Modifier.padding(10.dp),
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  CompetitiveBookCoverView(
                    book = compBook,
                    width = 58.dp,
                    height = 82.dp,
                    cornerRadius = 8.dp
                  )
                  Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                  ) {
                    Surface(
                      color = MaterialTheme.colorScheme.primaryContainer,
                      shape = RoundedCornerShape(4.dp)
                    ) {
                      Text(
                        text = primaryCat,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                      )
                    }
                    Text(
                      text = compBook.title,
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.Bold,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                      color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                      text = compBook.author,
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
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

    // 3B. Previous Year Question Papers (Home -> Previous Year Papers -> University -> Semester -> Subject -> PDF Papers)
    item {
      Box(modifier = Modifier.testTag("home_pyq_section_header")) {
        SectionHeader(
          title = "Previous Year Question Papers",
          actionText = "Browse All",
          onActionClick = { onOpenQuestionPapers(null) }
        )
      }

      if (pyqSectionState is SectionContentState.Empty) {
        PreviousYearPapersComingSoonBanner(
          onClick = { onOpenQuestionPapers(null) },
          bannerTestTag = "home_pyq_coming_soon_banner",
          modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
        )
      }

      LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
          .padding(bottom = 10.dp)
          .testTag("home_pyq_university_row")
      ) {
        items(com.example.data.PyqCatalog.universities, key = { it.id }) { university ->
          val count = remember(mergedPyqBooks, university.id) {
            com.example.data.PyqCatalog.countPapersForUniversity(mergedPyqBooks, university.id)
          }
          val uniSubtitle = when {
            count > 0 -> "Semesters 1–7 • ${if (count == 1) "1 PDF" else "$count PDFs"}"
            isLoadingPyq -> "Semesters 1–7 • Syncing…"
            pyqError != null -> "Semesters 1–7 • Unavailable"
            else -> "Semesters 1–7 • 0 PDFs"
          }
          Surface(
            modifier = Modifier
              .widthIn(min = 172.dp, max = 236.dp)
              .defaultMinSize(minHeight = 48.dp)
              .clip(RoundedCornerShape(12.dp))
              .clickable { onOpenQuestionPapers(university.id) }
              .testTag("home_pyq_university_${university.id}"),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            border = CardDefaults.outlinedCardBorder()
          ) {
            Column(
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
              verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
              Text(
                text = university.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
              )
              Text(
                text = uniSubtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (count > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }

      when (pyqSectionState) {
        is SectionContentState.Loading -> {
          HomeSectionLoadingCard(
            message = "Syncing previous year question papers…",
            testTagName = "home_pyq_loading_card"
          )
        }
        is SectionContentState.Error -> {
          HomeSectionErrorCard(
            title = "Unable to load question papers",
            message = pyqSectionState.message,
            onRetry = {
              viewModel.refreshBooks()
              coroutineScope.launch { viewModel.refreshPreviousYearPapers() }
            },
            testTagName = "home_pyq_error_card"
          )
        }
        is SectionContentState.Empty -> {
          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 4.dp)
              .padding(bottom = 12.dp)
              .testTag("home_empty_pyq_card"),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Icon(
                Icons.Outlined.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
              )
              Text(
                text = "No previous year question papers published yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
        is SectionContentState.HasContent -> {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          publishedPyqBooks.take(3).forEach { paper ->
            val uni = com.example.data.PyqCatalog.resolveUniversityForBook(paper)
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onOpenQuestionPapers(uni?.id) }
                .testTag("home_pyq_card_${paper.id}"),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.PictureAsPdf,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = paper.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                  Text(
                    text = "${uni?.shortName ?: "University"} • Semester ${paper.semesters.filter { it in 1..7 }.joinToString(", ")} • ${paper.year}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                Icon(
                  imageVector = Icons.Default.ChevronRight,
                  contentDescription = "Open question papers",
                  tint = MaterialTheme.colorScheme.primary
                )
              }
            }
          }
        }
        }
      }
    }

    // 4. Featured Books Section
    item {
      SectionHeader(
        title = "Featured Nursing Books",
        actionText = "See All (${publishedBooks.size})",
        onActionClick = { onNavigateToTab(MainTab.LIBRARY) }
      )

      when (booksSectionState) {
        is SectionContentState.Loading -> {
          HomeSectionLoadingCard(
            message = "Syncing nursing textbook catalog…",
            testTagName = "home_books_loading_card"
          )
        }
        is SectionContentState.Error -> {
          HomeSectionErrorCard(
            title = "Unable to load textbooks",
            message = booksSectionState.message,
            onRetry = { viewModel.refreshBooks() },
            testTagName = "home_books_error_card"
          )
        }
        is SectionContentState.Empty -> {
          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 4.dp)
              .padding(bottom = 14.dp)
              .testTag("home_empty_books_card"),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Icon(
                Icons.AutoMirrored.Filled.MenuBook,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
              )
              Text(
                text = "No approved textbooks published in catalog yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
        is SectionContentState.HasContent -> {
          LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(bottom = 18.dp)
          ) {
            items(featuredBooks) { book ->
              BookCoverCard(
                book = book,
                onBookClick = { onOpenBook(book.id) },
                onBookmarkClick = { viewModel.toggleBookBookmark(book.id) },
                isBookmarked = profile.bookmarkedBookIds.contains(book.id)
              )
            }
          }
        }
      }
    }

    // 5. Popular INC Nursing Subjects (Dynamic Categories Grid/Cards)
    item {
      SectionHeader(
        title = "INC B.Sc Nursing Subjects",
        actionText = "All ${categories.size} Subjects",
        onActionClick = { onNavigateToTab(MainTab.LIBRARY) }
      )

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        // Show top 6 categories on home, with quick drill-down
        categories.take(6).forEach { category ->
          CategoryCard(
            category = category,
            onClick = { onOpenCategory(category.id) },
            isCountLoading = isLoadingBooks,
            isCountUnavailable = booksError != null
          )
        }
      }

      TextButton(
        onClick = { onNavigateToTab(MainTab.LIBRARY) },
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 6.dp)
      ) {
        Text("View All ${categories.size} INC Curriculum Subjects & Semesters")
        Spacer(modifier = Modifier.width(4.dp))
        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
      }
    }

    // 6. Clinical Resources Section (Procedures & Care Plans)
    item {
      SectionHeader(
        title = "Clinical Nursing Resources",
        actionText = "Explore Clinical",
        onActionClick = {
          viewModel.setClinicalStudySegment(0)
          onNavigateToTab(MainTab.CLINICAL_STUDY)
        }
      )

      if (procedures.isEmpty()) {
        Surface(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .padding(bottom = 14.dp)
            .testTag("home_empty_clinical_card"),
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ) {
          Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Icon(
              Icons.Default.Healing,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
              text = "No clinical skill protocols published yet.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      } else {
        LazyRow(
          contentPadding = PaddingValues(horizontal = 16.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.padding(bottom = 16.dp)
        ) {
          items(procedures) { proc ->
            Card(
              modifier = Modifier
                .width(260.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { onOpenProcedure(proc.id) }
                .testTag("home_procedure_${proc.id}"),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                Surface(
                  color = SageAccent.copy(alpha = 0.12f),
                  shape = RoundedCornerShape(4.dp)
                ) {
                  Text(
                    text = proc.category,
                    color = SageAccent,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                  )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                  text = proc.title,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.SemiBold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                  text = "${proc.steps.size} Verified Clinical Steps with Rationales",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        }
      }
    }

    // 7. Research Library Spotlight
    item {
      SectionHeader(
        title = "Evidence-Based Research",
        actionText = "All Papers",
        onActionClick = { onNavigateToTab(MainTab.RESEARCH) }
      )

      when (researchSectionState) {
        is SectionContentState.Loading -> {
          HomeSectionLoadingCard(
            message = "Syncing evidence-based research papers…",
            testTagName = "home_research_loading_card"
          )
        }
        is SectionContentState.Error -> {
          HomeSectionErrorCard(
            title = "Unable to load research papers",
            message = researchSectionState.message,
            onRetry = { coroutineScope.launch { viewModel.refreshResearchPapers() } },
            testTagName = "home_research_error_card"
          )
        }
        is SectionContentState.Empty -> {
          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 4.dp)
              .testTag("home_empty_research_card"),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Icon(
                Icons.Default.Science,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
              )
              Text(
                text = "No published research papers available yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
        is SectionContentState.HasContent -> {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          spotlightPapers.forEach { paper ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onNavigateToTab(MainTab.RESEARCH) },
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = paper.researchType.label,
                      color = MaterialTheme.colorScheme.onSecondaryContainer,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                  Text(
                    text = "${paper.publicationYear}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                  text = paper.title,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.SemiBold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                  text = "${paper.authors} • ${paper.journal}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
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

    // 8. Recently Viewed Resources
    if (profile.readingHistory.isNotEmpty()) {
      item {
        Spacer(modifier = Modifier.height(16.dp))
        SectionHeader(
          title = "Recently Viewed Books",
          actionText = null,
          onActionClick = {}
        )

        LazyRow(
          contentPadding = PaddingValues(horizontal = 16.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          items(profile.readingHistory) { item ->
            Surface(
              modifier = Modifier
                .width(220.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onOpenBook(item.bookId) },
              color = MaterialTheme.colorScheme.surface,
              tonalElevation = 1.dp,
              shape = RoundedCornerShape(10.dp)
            ) {
              Column(modifier = Modifier.padding(12.dp)) {
                Text(
                  text = item.bookTitle,
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                Text(
                  text = "Page ${item.lastPageRead} of ${item.totalPages}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                  progress = { item.progressPercent / 100f },
                  modifier = Modifier.fillMaxWidth().height(4.dp),
                  color = MaterialTheme.colorScheme.primary,
                  trackColor = MaterialTheme.colorScheme.primaryContainer,
                )
              }
            }
          }
        }
      }
    }

    // 9. Connect With Us (Dynamically fetched from /app_config/social_media; hidden when no active links)
    if (socialMediaConfig.hasAnyVisibleLink()) {
      item(key = "home_connect_with_us_section") {
        Spacer(modifier = Modifier.height(16.dp))
        ConnectWithUsSection(
          config = socialMediaConfig,
          sectionTagPrefix = "home",
          modifier = Modifier.padding(horizontal = 16.dp)
        )
      }
    }
  }
}

@Composable
fun SnapshotMetric(
  value: String,
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  modifier: Modifier = Modifier
) {
  Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(icon, contentDescription = null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(16.dp))
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.Bold,
      color = Color.White,
      maxLines = 1
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = Color.White.copy(alpha = 0.8f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
  }
}

@Composable
fun QuickPill(
  title: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  color: Color,
  onClick: () -> Unit
) {
  Surface(
    modifier = Modifier
      .clip(RoundedCornerShape(20.dp))
      .clickable { onClick() },
    color = MaterialTheme.colorScheme.surface,
    shape = RoundedCornerShape(20.dp),
    tonalElevation = 1.dp,
    border = CardDefaults.outlinedCardBorder()
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Box(
        modifier = Modifier
          .size(24.dp)
          .clip(CircleShape)
          .background(color.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
      }
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
      )
    }
  }
}

@Composable
fun SectionHeader(
  title: String,
  actionText: String?,
  onActionClick: () -> Unit
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Text(
      text = title,
      style = MaterialTheme.typography.titleLarge,
      fontWeight = FontWeight.Bold,
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f).padding(end = 8.dp)
    )
    if (actionText != null) {
      Text(
        text = actionText,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        modifier = Modifier
          .clip(RoundedCornerShape(8.dp))
          .clickable { onActionClick() }
          .padding(horizontal = 8.dp, vertical = 10.dp)
      )
    }
  }
}

@Composable
fun ExploreCategoryCard(
  title: String,
  subtitle: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  Card(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .clickable { onClick() }
      .testTag("explore_cat_${title.lowercase().replace(" ", "_")}"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp)
    ) {
      Box(
        modifier = Modifier
          .size(42.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = icon,
          contentDescription = title,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(24.dp)
        )
      }
      Spacer(modifier = Modifier.height(10.dp))
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

@Composable
private fun HomeSectionLoadingCard(
  message: String,
  testTagName: String
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 4.dp)
      .padding(bottom = 12.dp)
      .testTag(testTagName),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
  ) {
    Row(
      modifier = Modifier.padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      CircularProgressIndicator(
        modifier = Modifier.size(18.dp),
        strokeWidth = 2.dp,
        color = MaterialTheme.colorScheme.primary
      )
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

@Composable
private fun HomeSectionErrorCard(
  title: String,
  message: String,
  onRetry: () -> Unit,
  testTagName: String
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 4.dp)
      .padding(bottom = 12.dp)
      .testTag(testTagName),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.errorContainer
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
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
        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
          Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
          Text(
            text = message,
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
          onClick = onRetry,
          modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
          Text(
            text = "Retry",
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer
          )
        }
      }
    }
  }
}


