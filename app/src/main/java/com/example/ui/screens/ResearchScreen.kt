package com.example.ui.screens

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.ui.NursingViewModel
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ResearchScreen(
  viewModel: NursingViewModel,
  onReadPaperPdf: (ResearchPaper) -> Unit = {},
  modifier: Modifier = Modifier
) {
  val papers by viewModel.researchPapers.collectAsState()
  val isLoadingPapers by viewModel.isLoadingResearchPapers.collectAsState()
  val papersError by viewModel.researchPapersError.collectAsState()
  val profile by viewModel.studentProfile.collectAsState()
  val scope = rememberCoroutineScope()

  val researchNavState by viewModel.researchNavigationState.collectAsState()
  val selectedType = researchNavState.selectedType
  val selectedYear = researchNavState.selectedYear
  val onlyBookmarked = researchNavState.onlyBookmarked
  val searchQuery = researchNavState.searchQuery

  val publishedLivePapers = remember(papers) {
    papers.filter { it.status == ResearchPaperStatus.PUBLISHED && !it.isSampleReference }
  }

  val activePaperDetail = remember(publishedLivePapers, researchNavState.activeDetailPaperId) {
    val activeId = researchNavState.activeDetailPaperId ?: return@remember null
    publishedLivePapers.firstOrNull { it.id == activeId }
  }

  val bookmarkedCount = remember(publishedLivePapers, profile.savedPaperIds) {
    publishedLivePapers.count { profile.savedPaperIds.contains(it.id) }
  }

  val availableYears = remember(publishedLivePapers) {
    publishedLivePapers.map { it.publicationYear }
      .distinct()
      .sortedDescending()
      .take(6)
  }

  fun matchesFilters(paper: ResearchPaper): Boolean {
    val matchesType = selectedType == null || paper.researchType == selectedType
    val matchesYear = selectedYear == null || paper.publicationYear == selectedYear
    val matchesBookmark = !onlyBookmarked || profile.savedPaperIds.contains(paper.id)
    val q = searchQuery.trim()
    val matchesSearch = q.isEmpty() ||
      paper.title.contains(q, ignoreCase = true) ||
      paper.authors.contains(q, ignoreCase = true) ||
      paper.subject.contains(q, ignoreCase = true) ||
      paper.journal.contains(q, ignoreCase = true) ||
      paper.doi.contains(q, ignoreCase = true) ||
      paper.keywords.any { it.contains(q, ignoreCase = true) } ||
      paper.abstractText.contains(q, ignoreCase = true)
    return matchesType && matchesYear && matchesBookmark && matchesSearch
  }

  val filteredLivePapers = remember(
    publishedLivePapers,
    selectedType,
    selectedYear,
    onlyBookmarked,
    profile.savedPaperIds,
    searchQuery
  ) {
    publishedLivePapers.filter { matchesFilters(it) }
  }

  // Paper Detail Modal Dialog (Read-Only: ONLY Read In-App and Bookmark / Remove Bookmark)
  activePaperDetail?.let { paper ->
    ResearchPaperDetailDialog(
      paper = paper,
      isSaved = profile.savedPaperIds.contains(paper.id),
      onToggleSave = { viewModel.togglePaperBookmark(paper.id) },
      onReadPdf = {
        Log.i("ResearchPdfNav", "ResearchPaperDetailDialog Read In-App tapped paperId=${paper.id}")
        // Keep activeDetailPaperId in ViewModel so returning via Back from ResearchPdfReader restores this dialog
        onReadPaperPdf(paper)
      },
      onDismiss = { viewModel.setActiveResearchDetailPaperId(null) }
    )
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
  ) {
    // Search Header (compact pinned top bar so results have ample height on small screens)
    Surface(
      modifier = Modifier.fillMaxWidth(),
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 1.dp
    ) {
      Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        OutlinedTextField(
          value = searchQuery,
          onValueChange = { viewModel.setResearchSearchQuery(it) },
          placeholder = { Text("Search title, author, DOI, or keyword...") },
          leadingIcon = { Icon(Icons.Default.Science, contentDescription = "Search") },
          trailingIcon = {
            if (searchQuery.isNotEmpty()) {
              IconButton(onClick = { viewModel.setResearchSearchQuery("") }) {
                Icon(Icons.Default.Clear, contentDescription = "Clear")
              }
            }
          },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("research_search_field"),
          shape = RoundedCornerShape(12.dp),
          singleLine = true
        )
      }
    }

    // Explicit Firestore Error Banner (No silent mock fallback)
    papersError?.let { errorMsg ->
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 8.dp)
          .testTag("research_error_banner")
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
                text = "Unable to sync published research papers",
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
              onClick = { scope.launch { viewModel.refreshResearchPapers() } },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("research_retry_btn")
            ) {
              Text("Retry", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
            }
          }
        }
      }
    }

    if (isLoadingPapers && publishedLivePapers.isEmpty()) {
      LinearProgressIndicator(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("research_loading_indicator"),
        color = MaterialTheme.colorScheme.primary
      )
    }

    // Results Header
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = "Published Research (${filteredLivePapers.size})",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
          .weight(1f)
          .testTag("research_published_section_header")
      )
      IconButton(
        onClick = { scope.launch { viewModel.refreshResearchPapers() } },
        modifier = Modifier.minimumInteractiveComponentSize()
      ) {
        Icon(
          imageVector = Icons.Default.Refresh,
          contentDescription = "Refresh research papers",
          tint = MaterialTheme.colorScheme.primary
        )
      }
    }

    val researchContentState = com.example.data.SectionContentVisibility.resolveState(
      publishedCount = publishedLivePapers.size,
      isLoading = isLoadingPapers,
      errorMessage = papersError
    )

    when (researchContentState) {
      is com.example.data.SectionContentState.Loading -> {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .testTag("research_loading_state"),
          contentAlignment = Alignment.Center
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            Text(
              text = "Syncing published research papers…",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
          }
        }
      }
      is com.example.data.SectionContentState.Error -> {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .testTag("research_error_state"),
          contentAlignment = Alignment.Center
        ) {
          Column(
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
              text = "Unable to load research papers",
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
      is com.example.data.SectionContentState.Empty -> {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .testTag("research_empty_state"),
          contentAlignment = Alignment.Center
        ) {
          Card(
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 520.dp)
              .testTag("research_coming_soon_banner"),
            shape = RoundedCornerShape(18.dp),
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
                imageVector = Icons.Default.Science,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary
              )
              Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.testTag("research_coming_soon_badge")
              ) {
                Text(
                  text = stringResource(id = R.string.section_coming_soon_badge),
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onTertiaryContainer,
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
              }
              Text(
                text = "No published research papers yet",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
              )
              Text(
                text = stringResource(id = R.string.research_coming_soon_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
              )
            }
          }
        }
      }
      is com.example.data.SectionContentState.HasContent -> {
      val researchListState = rememberLazyListState(
        initialFirstVisibleItemIndex = researchNavState.listScroll.firstVisibleItemIndex,
        initialFirstVisibleItemScrollOffset = researchNavState.listScroll.firstVisibleItemScrollOffset
      )
      LaunchedEffect(researchListState) {
        snapshotFlow {
          researchListState.firstVisibleItemIndex to researchListState.firstVisibleItemScrollOffset
        }.distinctUntilChanged().collect { (index, offset) ->
          viewModel.saveResearchListScroll(index, offset)
        }
      }
      DisposableEffect(researchListState) {
        onDispose {
          viewModel.saveResearchListScroll(
            researchListState.firstVisibleItemIndex,
            researchListState.firstVisibleItemScrollOffset
          )
        }
      }

      LazyColumn(
        state = researchListState,
        modifier = Modifier
          .fillMaxSize()
          .testTag("research_lazy_column"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        // Scrollable Bookmarked, Type & Year Filters
        item(key = "research_filter_chips") {
          val typeChipsListState = rememberLazyListState(
            initialFirstVisibleItemIndex = researchNavState.typeChipsScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = researchNavState.typeChipsScroll.firstVisibleItemScrollOffset
          )
          LaunchedEffect(typeChipsListState) {
            snapshotFlow {
              typeChipsListState.firstVisibleItemIndex to typeChipsListState.firstVisibleItemScrollOffset
            }.distinctUntilChanged().collect { (index, offset) ->
              viewModel.saveResearchTypeChipsScroll(index, offset)
            }
          }
          DisposableEffect(typeChipsListState) {
            onDispose {
              viewModel.saveResearchTypeChipsScroll(
                typeChipsListState.firstVisibleItemIndex,
                typeChipsListState.firstVisibleItemScrollOffset
              )
            }
          }

          val yearChipsListState = rememberLazyListState(
            initialFirstVisibleItemIndex = researchNavState.yearChipsScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = researchNavState.yearChipsScroll.firstVisibleItemScrollOffset
          )
          LaunchedEffect(yearChipsListState) {
            snapshotFlow {
              yearChipsListState.firstVisibleItemIndex to yearChipsListState.firstVisibleItemScrollOffset
            }.distinctUntilChanged().collect { (index, offset) ->
              viewModel.saveResearchYearChipsScroll(index, offset)
            }
          }
          DisposableEffect(yearChipsListState) {
            onDispose {
              viewModel.saveResearchYearChipsScroll(
                yearChipsListState.firstVisibleItemIndex,
                yearChipsListState.firstVisibleItemScrollOffset
              )
            }
          }

          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LazyRow(
              state = typeChipsListState,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("research_type_filter_row")
            ) {
              item {
                FilterChip(
                  selected = selectedType == null && !onlyBookmarked,
                  onClick = {
                    viewModel.clearResearchTypeAndBookmarkFilter()
                  },
                  label = { Text("All (${publishedLivePapers.size})") }
                )
              }
              item {
                FilterChip(
                  selected = onlyBookmarked,
                  onClick = { viewModel.setResearchOnlyBookmarked(!onlyBookmarked) },
                  leadingIcon = {
                    Icon(
                      imageVector = if (onlyBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                      contentDescription = null,
                      modifier = Modifier.size(16.dp)
                    )
                  },
                  label = { Text("${stringResource(id = R.string.research_filter_bookmarked)} ($bookmarkedCount)") },
                  modifier = Modifier.testTag("research_filter_bookmarked")
                )
              }
              items(ResearchType.values()) { type ->
                FilterChip(
                  selected = selectedType == type,
                  onClick = { viewModel.setResearchSelectedType(if (selectedType == type) null else type) },
                  label = { Text(type.label) }
                )
              }
            }

            LazyRow(
              state = yearChipsListState,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.testTag("research_year_filter_row")
            ) {
              item {
                Text(
                  text = "Year:",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
              item {
                FilterChip(
                  selected = selectedYear == null,
                  onClick = { viewModel.setResearchSelectedYear(null) },
                  label = { Text("All") }
                )
              }
              items(availableYears) { yr ->
                FilterChip(
                  selected = selectedYear == yr,
                  onClick = { viewModel.setResearchSelectedYear(if (selectedYear == yr) null else yr) },
                  label = { Text("$yr") }
                )
              }
            }
          }
        }

        if (filteredLivePapers.isEmpty()) {
          item(key = "live_empty_notice") {
            Surface(
              color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("research_live_empty_card")
            ) {
              Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                  text = when {
                    papersError != null -> "Live Research Feed Unavailable"
                    onlyBookmarked -> "No Bookmarked Research Papers Yet"
                    else -> "No Published Research Papers Match Active Filters"
                  },
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = when {
                    papersError != null -> "Live Firestore papers could not be loaded. Tap Retry above when your connection is restored."
                    onlyBookmarked -> "Tap Bookmark on any research paper to save it here for quick read-only access."
                    else -> "Clear your search or year/type filter to inspect published cloud studies."
                  },
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        } else {
          items(filteredLivePapers, key = { it.id }) { paper ->
            ResearchPaperListCard(
              paper = paper,
              isSaved = profile.savedPaperIds.contains(paper.id),
              onToggleSave = { viewModel.togglePaperBookmark(paper.id) },
              onReadPdf = {
                viewModel.setActiveResearchDetailPaperId(null)
                onReadPaperPdf(paper)
              },
              onClick = { viewModel.setActiveResearchDetailPaperId(paper.id) }
            )
          }
        }
      }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResearchPaperListCard(
  paper: ResearchPaper,
  isSaved: Boolean,
  onToggleSave: () -> Unit,
  onReadPdf: () -> Unit = {},
  onClick: () -> Unit
) {
  val readInAppLabel = stringResource(id = R.string.research_action_read_in_app)
  val bookmarkDesc = stringResource(
    id = if (isSaved) R.string.research_action_remove_bookmark else R.string.research_action_bookmark
  )

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(12.dp))
      .clickable(onClick = onClick)
      .testTag("research_card_${paper.id}"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(modifier = Modifier.padding(14.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier.weight(1f)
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

          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = paper.evidenceLevel,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
          }

          if (paper.isSampleReference) {
            Surface(
              color = MaterialTheme.colorScheme.tertiaryContainer,
              shape = RoundedCornerShape(4.dp),
              modifier = Modifier.testTag("research_sample_badge_${paper.id}")
            ) {
              Text(
                text = "Sample Reference",
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
              )
            }
          }
        }

        IconButton(
          onClick = onToggleSave,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("research_card_bookmark_${paper.id}")
        ) {
          Icon(
            imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
            contentDescription = bookmarkDesc,
            tint = if (isSaved) AmberAlert else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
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

      Spacer(modifier = Modifier.height(4.dp))

      Text(
        text = "${paper.authors} (${paper.publicationYear})",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )

      val metaLine = buildString {
        append("${paper.journal} • ${paper.subject}")
        if (paper.language.isNotBlank() && !paper.language.equals("English", ignoreCase = true)) {
          append(" • ${paper.language}")
        }
      }
      Text(
        text = metaLine,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Medium
      )

      Spacer(modifier = Modifier.height(8.dp))

      Text(
        text = paper.abstractText,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis
      )

      if (paper.keywords.isNotEmpty()) {
        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          paper.keywords.take(4).forEach { kw ->
            Surface(
              color = MaterialTheme.colorScheme.surfaceVariant,
              shape = RoundedCornerShape(6.dp)
            ) {
              Text(
                text = kw,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
              )
            }
          }
        }
      }

      if (paper.hasValidPdf) {
        Spacer(modifier = Modifier.height(10.dp))
        Button(
          onClick = onReadPdf,
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("research_card_read_pdf_${paper.id}"),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.MenuBook,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = readInAppLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      Spacer(modifier = Modifier.height(10.dp))

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(
          text = if (paper.doi.isNotBlank()) "DOI: ${paper.doi}" else "DOI: Not assigned",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp)
        )

        Text(
          text = if (paper.hasValidPdf) "Read In-App →" else "Read Full Abstract →",
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.primary
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResearchPaperDetailDialog(
  paper: ResearchPaper,
  isSaved: Boolean,
  onToggleSave: () -> Unit,
  onReadPdf: () -> Unit = {},
  onDismiss: () -> Unit
) {
  val readInAppLabel = stringResource(id = R.string.research_action_read_in_app)
  val bookmarkLabel = stringResource(
    id = if (isSaved) R.string.research_action_remove_bookmark else R.string.research_action_bookmark
  )

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp)
        .widthIn(max = 600.dp)
        .testTag("research_paper_detail_dialog"),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      Column(modifier = Modifier.padding(14.dp)) {
        LazyColumn(
          modifier = Modifier
            .weight(1f, fill = false)
            .testTag("research_detail_scroll_body"),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          item {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                  )
                }
                if (paper.isSampleReference) {
                  Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = "Sample Reference",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = MaterialTheme.colorScheme.onTertiaryContainer,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                  }
                }
              }
              IconButton(
                onClick = onDismiss,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("research_detail_top_close_btn")
              ) {
                Icon(
                  imageVector = Icons.Default.Close,
                  contentDescription = "Close",
                  tint = MaterialTheme.colorScheme.onSurface
                )
              }
            }
          }

          item {
            Text(
              text = paper.title,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = "${paper.authors} • ${paper.journal} (${paper.publicationYear})",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }

          // Strictly Read-Only Actions Card: ONLY Read In-App and Bookmark / Remove Bookmark
          item {
            if (paper.hasValidPdf) {
              Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("research_detail_pdf_actions_card")
              ) {
                Column(
                  modifier = Modifier.padding(12.dp),
                  verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Default.PictureAsPdf,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.primary,
                      modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = "Full-Text PDF Available",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                      )
                      Text(
                        text = stringResource(id = R.string.research_read_only_notice),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                      )
                    }
                  }

                  BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    if (maxWidth < 320.dp) {
                      Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                      ) {
                        Button(
                          onClick = onReadPdf,
                          modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("research_detail_read_pdf_btn"),
                          colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                          ),
                          shape = RoundedCornerShape(10.dp)
                        ) {
                          Icon(
                            imageVector = Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                          )
                          Spacer(modifier = Modifier.width(6.dp))
                          Text(readInAppLabel, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center)
                        }

                        OutlinedButton(
                          onClick = onToggleSave,
                          modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("research_detail_save_btn"),
                          shape = RoundedCornerShape(10.dp)
                        ) {
                          Icon(
                            imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = null,
                            tint = if (isSaved) AmberAlert else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                          )
                          Spacer(modifier = Modifier.width(6.dp))
                          Text(bookmarkLabel, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = TextAlign.Center)
                        }
                      }
                    } else {
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                      ) {
                        Button(
                          onClick = onReadPdf,
                          modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("research_detail_read_pdf_btn"),
                          colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                          ),
                          shape = RoundedCornerShape(10.dp)
                        ) {
                          Icon(
                            imageVector = Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                          )
                          Spacer(modifier = Modifier.width(6.dp))
                          Text(readInAppLabel, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center)
                        }

                        OutlinedButton(
                          onClick = onToggleSave,
                          modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("research_detail_save_btn"),
                          shape = RoundedCornerShape(10.dp)
                        ) {
                          Icon(
                            imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = null,
                            tint = if (isSaved) AmberAlert else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                          )
                          Spacer(modifier = Modifier.width(6.dp))
                          Text(bookmarkLabel, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = TextAlign.Center)
                        }
                      }
                    }
                  }
                }
              }
            } else {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                  color = MaterialTheme.colorScheme.surfaceVariant,
                  shape = RoundedCornerShape(12.dp),
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("research_detail_pdf_unavailable")
                ) {
                  Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Default.Info,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.onSurfaceVariant,
                      modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = "PDF not available",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                      )
                      Text(
                        text = "This record provides a structured clinical abstract, key findings, and bedside implications without a linked PDF file.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                      )
                    }
                  }
                }

                OutlinedButton(
                  onClick = onToggleSave,
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("research_detail_save_btn"),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(
                    imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    contentDescription = null,
                    tint = if (isSaved) AmberAlert else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(bookmarkLabel, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = TextAlign.Center)
                }
              }
            }
          }

          item {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = "Subject: ${paper.subject}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (paper.doi.isNotBlank()) {
              Text(
                text = "DOI: ${paper.doi}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            Text(
              text = "Evidence Classification: ${paper.evidenceLevel}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
              fontWeight = FontWeight.Bold
            )
            if (paper.keywords.isNotEmpty()) {
              Text(
                text = "Keywords: ${paper.keywords.joinToString(", ")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
              text = "Structured Abstract",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = paper.abstractText,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
              lineHeight = 22.sp
            )
          }

          if (paper.keyFindings.isNotEmpty()) {
            item {
              Spacer(modifier = Modifier.height(6.dp))
              Text(
                text = "Key Clinical Findings:",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              paper.keyFindings.forEach { finding ->
                Row(modifier = Modifier.padding(vertical = 2.dp)) {
                  Text("• ", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                  Text(
                    text = finding,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                }
              }
            }
          }

          item {
            Surface(
              color = MaterialTheme.colorScheme.primaryContainer,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Column(modifier = Modifier.padding(12.dp)) {
                Text(
                  text = "Clinical Bedside Implication:",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                  text = paper.clinicalImplication,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onPrimaryContainer
                )
              }
            }
          }
        }
      }
    }
  }
}
