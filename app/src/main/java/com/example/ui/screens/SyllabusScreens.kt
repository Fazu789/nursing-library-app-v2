package com.example.ui.screens

import android.content.Context
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.BookDownloadManager
import com.example.data.BookDownloadState
import com.example.data.BookDownloadStatus
import com.example.data.BookPdfLoadResult
import com.example.data.BoundedPdfBitmapCache
import com.example.data.PdfPageDocument
import com.example.data.ResearchPdfHelper
import com.example.data.model.Book
import com.example.data.model.OfflineDocumentType
import com.example.data.model.SyllabusConstants
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusProvenance
import com.example.ui.NursingViewModel
import com.example.ui.components.ExternalOpenActionButton
import com.example.ui.components.MscNursingSyllabusComingSoonBanner
import com.example.ui.components.NursingPractitionerSyllabusComingSoonBanner
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyllabusMainScreen(
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onSelectProgramme: (SyllabusProgrammeType) -> Unit,
  modifier: Modifier = Modifier
) {
  val syllabusEntries by viewModel.syllabusEntries.collectAsState()
  val isLoading by viewModel.isLoadingSyllabus.collectAsState()
  val errorMessage by viewModel.syllabusError.collectAsState()
  val scope = rememberCoroutineScope()

  val publishedEntries = remember(syllabusEntries) {
    syllabusEntries.filter { it.isPublished }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "Syllabus",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = "Nursing Programmes & Curricula",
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
              .testTag("syllabus_back_btn")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          IconButton(
            onClick = { scope.launch { viewModel.refreshSyllabus() } },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("syllabus_refresh_btn")
          ) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh Syllabus")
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
      val syllabusNavState by viewModel.syllabusNavigationState.collectAsState()
      val mainListState = rememberLazyListState(
        initialFirstVisibleItemIndex = syllabusNavState.mainListScroll.firstVisibleItemIndex,
        initialFirstVisibleItemScrollOffset = syllabusNavState.mainListScroll.firstVisibleItemScrollOffset
      )
      LaunchedEffect(mainListState) {
        snapshotFlow {
          mainListState.firstVisibleItemIndex to mainListState.firstVisibleItemScrollOffset
        }.distinctUntilChanged().collect { (index, offset) ->
          viewModel.saveSyllabusMainScroll(index, offset)
        }
      }
      DisposableEffect(mainListState) {
        onDispose {
          viewModel.saveSyllabusMainScroll(
            mainListState.firstVisibleItemIndex,
            mainListState.firstVisibleItemScrollOffset
          )
        }
      }

      LazyColumn(
        state = mainListState,
        modifier = Modifier
          .fillMaxSize()
          .widthIn(max = 760.dp)
          .testTag("syllabus_main_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        if (errorMessage != null) {
          item(key = "syllabus_main_error") {
            SyllabusErrorCard(
              message = errorMessage ?: "Unable to load syllabus.",
              onRetry = { scope.launch { viewModel.refreshSyllabus() } },
              cardTag = "syllabus_main_error_banner",
              retryTag = "syllabus_main_retry_btn"
            )
          }
        }

        if (isLoading && publishedEntries.isEmpty()) {
          item(key = "syllabus_main_loading") {
            LinearProgressIndicator(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
              color = MaterialTheme.colorScheme.primary
            )
          }
        }

        item(key = "syllabus_intro_banner") {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              Icon(
                imageVector = Icons.Outlined.School,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Select Nursing Programme",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = "Browse published programme syllabi organized by semesters, academic years, and specialties.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        }

        // Exact 3 required programme categories
        item(key = "syllabus_programme_cards") {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            SyllabusProgrammeType.values().forEach { programme ->
              val count = publishedEntries.count { it.programme == programme }
              SyllabusProgrammeCategoryCard(
                programme = programme,
                publishedCount = count,
                isLoading = isLoading,
                errorMessage = errorMessage,
                onClick = { onSelectProgramme(programme) }
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SyllabusProgrammeCategoryCard(
  programme: SyllabusProgrammeType,
  publishedCount: Int,
  isLoading: Boolean = false,
  errorMessage: String? = null,
  onClick: () -> Unit
) {
  val icon: ImageVector = when (programme) {
    SyllabusProgrammeType.BSC -> Icons.Outlined.School
    SyllabusProgrammeType.MSC -> Icons.Outlined.WorkspacePremium
    SyllabusProgrammeType.NP -> Icons.Outlined.MedicalServices
  }
  val accentColor: Color = when (programme) {
    SyllabusProgrammeType.BSC -> MaterialTheme.colorScheme.primary
    SyllabusProgrammeType.MSC -> MaterialTheme.colorScheme.secondary
    SyllabusProgrammeType.NP -> MaterialTheme.colorScheme.tertiary
  }
  val cardState = com.example.data.SectionContentVisibility.resolveState(
    publishedCount = publishedCount,
    isLoading = isLoading,
    errorMessage = errorMessage
  )

  Card(
    onClick = onClick,
    modifier = Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 84.dp)
      .testTag("syllabus_card_${programme.name}"),
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      Box(
        modifier = Modifier
          .size(52.dp)
          .clip(RoundedCornerShape(14.dp))
          .background(accentColor.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = accentColor,
          modifier = Modifier.size(28.dp)
        )
      }

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(
          text = programme.label,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface
        )
        Text(
          text = programme.subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        when {
          cardState is com.example.data.SectionContentState.Loading -> {
            Surface(
              color = MaterialTheme.colorScheme.surfaceVariant,
              shape = RoundedCornerShape(6.dp)
            ) {
              Text(
                text = stringResource(id = R.string.section_syncing_label),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
              )
            }
          }
          cardState is com.example.data.SectionContentState.Error -> {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(6.dp)
            ) {
              Text(
                text = stringResource(id = R.string.section_unavailable_label),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
              )
            }
          }
          programme == SyllabusProgrammeType.NP && cardState is com.example.data.SectionContentState.Empty -> {
            Surface(
              color = MaterialTheme.colorScheme.tertiaryContainer,
              shape = RoundedCornerShape(6.dp),
              modifier = Modifier.testTag("syllabus_card_np_coming_soon_badge")
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Icon(
                  imageVector = Icons.Outlined.Schedule,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onTertiaryContainer,
                  modifier = Modifier.size(12.dp)
                )
                Text(
                  text = stringResource(id = R.string.syllabus_coming_soon_badge),
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.SemiBold,
                  color = MaterialTheme.colorScheme.onTertiaryContainer
                )
              }
            }
          }
          else -> {
            Surface(
              color = if (publishedCount > 0) {
                MaterialTheme.colorScheme.primaryContainer
              } else {
                MaterialTheme.colorScheme.surfaceVariant
              },
              shape = RoundedCornerShape(6.dp)
            ) {
              Text(
                text = if (publishedCount == 1) "1 published syllabus" else "$publishedCount published syllabi",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (publishedCount > 0) {
                  MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
              )
            }
          }
        }
      }

      Icon(
        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
        contentDescription = "Open ${programme.label}",
        tint = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyllabusProgrammeScreen(
  programme: SyllabusProgrammeType,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onReadSyllabusPdf: (SyllabusEntry) -> Unit,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val allEntries by viewModel.syllabusEntries.collectAsState()
  val isLoading by viewModel.isLoadingSyllabus.collectAsState()
  val errorMessage by viewModel.syllabusError.collectAsState()
  val downloadStates by viewModel.bookDownloadStates.collectAsState()

  val publishedForProgramme = remember(allEntries, programme) {
    allEntries.filter { it.programme == programme && it.isPublished }
  }

  val syllabusNavState by viewModel.syllabusNavigationState.collectAsState()
  val selectedSpecialty = syllabusNavState.selectedSpecialtyFor(programme)
  var actionMessage by remember { mutableStateOf<String?>(null) }

  val mscSpecialties = remember(publishedForProgramme) {
    val dynamic = publishedForProgramme.map { it.specialty.trim() }.filter { it.isNotEmpty() }
    (SyllabusConstants.MSC_RECOGNIZED_SPECIALTIES + dynamic).distinct()
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = programme.label,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = programme.subtitle,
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
              .testTag("syllabus_programme_back_btn")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Syllabus")
          }
        },
        actions = {
          IconButton(
            onClick = { scope.launch { viewModel.refreshSyllabus() } },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("syllabus_programme_refresh_btn")
          ) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh Syllabus")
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
        AnimatedVisibility(visible = actionMessage != null) {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 6.dp)
              .testTag("syllabus_download_banner"),
            shape = RoundedCornerShape(10.dp)
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(
                text = actionMessage ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f)
              )
              IconButton(
                onClick = { actionMessage = null },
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

        key(programme, selectedSpecialty) {
          val savedProgrammeScroll = syllabusNavState.programmeScrollFor(programme, selectedSpecialty)
          val programmeListState = rememberLazyListState(
            initialFirstVisibleItemIndex = savedProgrammeScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = savedProgrammeScroll.firstVisibleItemScrollOffset
          )
          LaunchedEffect(programmeListState, programme, selectedSpecialty) {
            snapshotFlow {
              programmeListState.firstVisibleItemIndex to programmeListState.firstVisibleItemScrollOffset
            }.distinctUntilChanged().collect { (index, offset) ->
              viewModel.saveSyllabusProgrammeScroll(programme, selectedSpecialty, index, offset)
            }
          }
          DisposableEffect(programmeListState, programme, selectedSpecialty) {
            onDispose {
              viewModel.saveSyllabusProgrammeScroll(
                programme,
                selectedSpecialty,
                programmeListState.firstVisibleItemIndex,
                programmeListState.firstVisibleItemScrollOffset
              )
            }
          }

          LazyColumn(
            state = programmeListState,
            modifier = Modifier
              .fillMaxSize()
              .testTag("syllabus_programme_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
          if (errorMessage != null) {
            item(key = "syllabus_error") {
              SyllabusErrorCard(
                message = errorMessage ?: "Failed to load syllabus entries.",
                onRetry = { scope.launch { viewModel.refreshSyllabus() } },
                cardTag = "syllabus_error_banner",
                retryTag = "syllabus_retry_btn"
              )
            }
          }

          if (isLoading && publishedForProgramme.isEmpty()) {
            item(key = "syllabus_loading") {
              LinearProgressIndicator(
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("syllabus_loading_indicator"),
                color = MaterialTheme.colorScheme.primary
              )
            }
          }

          when (programme) {
            SyllabusProgrammeType.BSC -> {
              items((1..8).toList(), key = { sem -> "bsc_sem_$sem" }) { semester ->
                val semesterEntries = publishedForProgramme.filter { it.effectiveSemesters.contains(semester) }
                BscSemesterCard(
                  semester = semester,
                  entries = semesterEntries,
                  isLoading = isLoading,
                  errorMessage = errorMessage,
                  downloadStates = downloadStates,
                  onReadPdf = onReadSyllabusPdf,
                  onOpenExternal = { entry ->
                    ResearchPdfHelper.openPdfExternally(context, entry.sourceUrl ?: entry.pdfUrl).onFailure { err ->
                      actionMessage = err.message ?: "Unable to open external PDF viewer."
                    }
                  },
                  onDownloadPdf = { entry ->
                    viewModel.startSyllabusDownload(context, entry)
                    actionMessage = "Downloading \"${entry.title}\" for offline reading..."
                  },
                  onCancelDownload = { entry ->
                    viewModel.cancelSyllabusDownload(entry.id)
                  }
                )
              }
            }

            SyllabusProgrammeType.MSC -> {
              val showMscComingSoon = com.example.data.SectionContentVisibility.shouldShowComingSoon(
                publishedCount = publishedForProgramme.size,
                isLoading = isLoading,
                errorMessage = errorMessage
              )
              if (showMscComingSoon) {
                item(key = "msc_coming_soon_banner") {
                  MscNursingSyllabusComingSoonBanner(
                    onClick = null,
                    showExploreAction = false,
                    bannerTestTag = "syllabus_msc_coming_soon_banner"
                  )
                }
              }

              item(key = "msc_specialization_chips") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Text(
                    text = "Filter by Nursing Specialization",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                  val mscChipsScrollState = rememberScrollState(
                    initial = syllabusNavState.mscSpecialtyChipsScrollOffset
                  )
                  LaunchedEffect(mscChipsScrollState) {
                    snapshotFlow { mscChipsScrollState.value }
                      .distinctUntilChanged()
                      .collect { offset ->
                        viewModel.saveSyllabusMscSpecialtyChipsScroll(offset)
                      }
                  }
                  DisposableEffect(mscChipsScrollState) {
                    onDispose {
                      viewModel.saveSyllabusMscSpecialtyChipsScroll(mscChipsScrollState.value)
                    }
                  }
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .horizontalScroll(mscChipsScrollState),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    FilterChip(
                      selected = selectedSpecialty == null,
                      onClick = { viewModel.setSyllabusSelectedSpecialty(programme, null) },
                      label = { Text("All Specializations") },
                      modifier = Modifier.testTag("syllabus_msc_spec_ALL")
                    )
                    mscSpecialties.forEachIndexed { idx, spec ->
                      FilterChip(
                        selected = selectedSpecialty.equals(spec, ignoreCase = true),
                        onClick = {
                          viewModel.setSyllabusSelectedSpecialty(
                            programme,
                            if (selectedSpecialty.equals(spec, ignoreCase = true)) null else spec
                          )
                        },
                        label = { Text(spec) },
                        modifier = Modifier.testTag("syllabus_msc_spec_$idx")
                      )
                    }
                  }
                }
              }

              val filteredMsc = publishedForProgramme.filter { entry ->
                selectedSpecialty == null || entry.specialty.equals(selectedSpecialty, ignoreCase = true)
              }

              items(listOf(1 to "First Year", 2 to "Second Year"), key = { (yr, _) -> "msc_year_$yr" }) { (year, yearLabel) ->
                val yearEntries = filteredMsc.filter { it.academicYear == year }
                MscAcademicYearSection(
                  academicYear = year,
                  yearLabel = yearLabel,
                  entries = yearEntries,
                  selectedSpecialty = selectedSpecialty,
                  isLoading = isLoading,
                  errorMessage = errorMessage,
                  downloadStates = downloadStates,
                  onReadPdf = onReadSyllabusPdf,
                  onOpenExternal = { entry ->
                    ResearchPdfHelper.openPdfExternally(context, entry.sourceUrl ?: entry.pdfUrl).onFailure { err ->
                      actionMessage = err.message ?: "Unable to open external PDF viewer."
                    }
                  },
                  onDownloadPdf = { entry ->
                    viewModel.startSyllabusDownload(context, entry)
                    actionMessage = "Downloading \"${entry.title}\" for offline reading..."
                  },
                  onCancelDownload = { entry ->
                    viewModel.cancelSyllabusDownload(entry.id)
                  }
                )
              }
            }

            SyllabusProgrammeType.NP -> {
              val npState = com.example.data.SectionContentVisibility.resolveState(
                publishedCount = publishedForProgramme.size,
                isLoading = isLoading,
                errorMessage = errorMessage
              )
              when (npState) {
                is com.example.data.SectionContentState.Loading -> {
                  item(key = "np_loading_state") {
                    Surface(
                      shape = RoundedCornerShape(16.dp),
                      color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                      modifier = Modifier
                        .fillMaxWidth()
                        .testTag("syllabus_np_loading_state")
                    ) {
                      Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                      ) {
                        CircularProgressIndicator(
                          modifier = Modifier.size(22.dp),
                          strokeWidth = 2.5.dp,
                          color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                          text = "Syncing Nursing Practitioner syllabus…",
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                      }
                    }
                  }
                }
                is com.example.data.SectionContentState.Error -> {
                  // Top syllabus_error_banner already renders the error & Retry CTA; never show Coming Soon on error.
                }
                is com.example.data.SectionContentState.Empty -> {
                  item(key = "np_coming_soon") {
                    NursingPractitionerComingSoonBanner()
                  }
                  item(key = "np_unavailable_actions") {
                    NursingPractitionerUnavailableActionsCard()
                  }
                }
                is com.example.data.SectionContentState.HasContent -> {
                  val npSpecialties = publishedForProgramme
                    .map { it.specialty.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sorted()

                  if (npSpecialties.size > 1) {
                    item(key = "np_specialty_chips") {
                      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                          text = "Filter by NP Specialty",
                          style = MaterialTheme.typography.labelMedium,
                          fontWeight = FontWeight.Bold,
                          color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                          modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                          horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                          FilterChip(
                            selected = selectedSpecialty == null,
                            onClick = { viewModel.setSyllabusSelectedSpecialty(programme, null) },
                            label = { Text("All Specialties") },
                            modifier = Modifier.testTag("syllabus_np_spec_ALL")
                          )
                          npSpecialties.forEachIndexed { idx, spec ->
                            FilterChip(
                              selected = selectedSpecialty.equals(spec, ignoreCase = true),
                              onClick = {
                                viewModel.setSyllabusSelectedSpecialty(
                                  programme,
                                  if (selectedSpecialty.equals(spec, ignoreCase = true)) null else spec
                                )
                              },
                              label = { Text(spec) },
                              modifier = Modifier.testTag("syllabus_np_spec_$idx")
                            )
                          }
                        }
                      }
                    }
                  }

                  val filteredNp = publishedForProgramme.filter { entry ->
                    selectedSpecialty == null || entry.specialty.equals(selectedSpecialty, ignoreCase = true)
                  }

                  if (filteredNp.isEmpty()) {
                    item(key = "np_specialty_empty") {
                      Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier
                          .fillMaxWidth()
                          .testTag("syllabus_np_specialty_empty")
                      ) {
                        Text(
                          text = "No Nursing Practitioner syllabus published for ${selectedSpecialty.orEmpty()} yet.",
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                          modifier = Modifier.padding(16.dp)
                        )
                      }
                    }
                  } else {
                    items(filteredNp, key = { it.id }) { entry ->
                      SyllabusEntryCard(
                        entry = entry,
                        downloadState = downloadStates[entry.offlineStorageKey],
                        onReadPdf = { onReadSyllabusPdf(entry) },
                        onOpenExternal = {
                          ResearchPdfHelper.openPdfExternally(context, entry.sourceUrl ?: entry.pdfUrl).onFailure { err ->
                            actionMessage = err.message ?: "Unable to open external PDF viewer."
                          }
                        },
                        onDownloadPdf = {
                          viewModel.startSyllabusDownload(context, entry)
                          actionMessage = "Downloading \"${entry.title}\" for offline reading..."
                        },
                        onCancelDownload = {
                          viewModel.cancelSyllabusDownload(entry.id)
                        }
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
private fun NursingPractitionerComingSoonBanner(
  modifier: Modifier = Modifier
) {
  NursingPractitionerSyllabusComingSoonBanner(
    onClick = null,
    modifier = modifier,
    showExploreAction = false,
    showDetailedNotice = true,
    bannerTestTag = "syllabus_np_coming_soon_banner",
    imageTestTag = "syllabus_np_coming_soon_image",
    badgeTestTag = "syllabus_np_coming_soon_badge"
  )
}

@Composable
private fun NursingPractitionerUnavailableActionsCard(
  modifier: Modifier = Modifier
) {
  Card(
    modifier = modifier
      .fillMaxWidth()
      .testTag("syllabus_np_unavailable_actions_card"),
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Text(
        text = stringResource(id = R.string.syllabus_np_unavailable_notice),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        OutlinedButton(
          onClick = {},
          enabled = false,
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("syllabus_np_open_disabled")
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = stringResource(id = R.string.syllabus_np_action_open_disabled),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
        OutlinedButton(
          onClick = {},
          enabled = false,
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("syllabus_np_download_disabled")
        ) {
          Icon(
            imageVector = Icons.Default.Download,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = stringResource(id = R.string.syllabus_np_action_download_disabled),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BscSemesterCard(
  semester: Int,
  entries: List<SyllabusEntry>,
  isLoading: Boolean = false,
  errorMessage: String? = null,
  downloadStates: Map<String, BookDownloadState> = emptyMap(),
  onReadPdf: (SyllabusEntry) -> Unit,
  onOpenExternal: (SyllabusEntry) -> Unit,
  onDownloadPdf: (SyllabusEntry) -> Unit,
  onCancelDownload: (SyllabusEntry) -> Unit = {}
) {
  val semesterState = com.example.data.SectionContentVisibility.resolveState(
    publishedCount = entries.size,
    isLoading = isLoading,
    errorMessage = errorMessage
  )
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("syllabus_semester_$semester"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Box(
            modifier = Modifier
              .size(34.dp)
              .clip(CircleShape)
              .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
          ) {
            Text(
              text = "$semester",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onPrimaryContainer
            )
          }
          Text(
            text = "Semester $semester",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
        }
        val badgeBg = when (semesterState) {
          is com.example.data.SectionContentState.HasContent -> SageAccent.copy(alpha = 0.14f)
          is com.example.data.SectionContentState.Empty -> MaterialTheme.colorScheme.tertiaryContainer
          is com.example.data.SectionContentState.Error -> MaterialTheme.colorScheme.errorContainer
          is com.example.data.SectionContentState.Loading -> MaterialTheme.colorScheme.surfaceVariant
        }
        val badgeFg = when (semesterState) {
          is com.example.data.SectionContentState.HasContent -> SageAccent
          is com.example.data.SectionContentState.Empty -> MaterialTheme.colorScheme.onTertiaryContainer
          is com.example.data.SectionContentState.Error -> MaterialTheme.colorScheme.onErrorContainer
          is com.example.data.SectionContentState.Loading -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val badgeText = when (semesterState) {
          is com.example.data.SectionContentState.HasContent -> "${entries.size} published"
          is com.example.data.SectionContentState.Empty -> stringResource(id = R.string.section_coming_soon_badge)
          is com.example.data.SectionContentState.Error -> stringResource(id = R.string.section_unavailable_label)
          is com.example.data.SectionContentState.Loading -> stringResource(id = R.string.section_syncing_label)
        }
        Surface(
          color = badgeBg,
          shape = RoundedCornerShape(6.dp),
          modifier = if (semesterState is com.example.data.SectionContentState.Empty) {
            Modifier.testTag("syllabus_bsc_sem_${semester}_coming_soon")
          } else {
            Modifier
          }
        ) {
          Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = badgeFg,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }
      }

      when (semesterState) {
        is com.example.data.SectionContentState.Loading -> {
          Text(
            text = "Syncing Semester $semester syllabus…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        is com.example.data.SectionContentState.Error -> {
          Text(
            text = "Unable to verify Semester $semester syllabus right now.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
          )
        }
        is com.example.data.SectionContentState.Empty -> {
          Text(
            text = "No syllabus published for Semester $semester yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        is com.example.data.SectionContentState.HasContent -> {
          entries.forEach { entry ->
            SyllabusEntryCard(
              entry = entry,
              downloadState = downloadStates[entry.offlineStorageKey],
              onReadPdf = { onReadPdf(entry) },
              onOpenExternal = { onOpenExternal(entry) },
              onDownloadPdf = { onDownloadPdf(entry) },
              onCancelDownload = { onCancelDownload(entry) }
            )
          }
        }
      }
    }
  }
}

@Composable
private fun MscAcademicYearSection(
  academicYear: Int,
  yearLabel: String,
  entries: List<SyllabusEntry>,
  selectedSpecialty: String?,
  isLoading: Boolean = false,
  errorMessage: String? = null,
  downloadStates: Map<String, BookDownloadState> = emptyMap(),
  onReadPdf: (SyllabusEntry) -> Unit,
  onOpenExternal: (SyllabusEntry) -> Unit,
  onDownloadPdf: (SyllabusEntry) -> Unit,
  onCancelDownload: (SyllabusEntry) -> Unit = {}
) {
  val yearState = com.example.data.SectionContentVisibility.resolveState(
    publishedCount = entries.size,
    isLoading = isLoading,
    errorMessage = errorMessage
  )
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("syllabus_year_$academicYear"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = yearLabel,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f)
        )
        val badgeBg = when (yearState) {
          is com.example.data.SectionContentState.HasContent -> MaterialTheme.colorScheme.secondaryContainer
          is com.example.data.SectionContentState.Empty -> MaterialTheme.colorScheme.tertiaryContainer
          is com.example.data.SectionContentState.Error -> MaterialTheme.colorScheme.errorContainer
          is com.example.data.SectionContentState.Loading -> MaterialTheme.colorScheme.surfaceVariant
        }
        val badgeFg = when (yearState) {
          is com.example.data.SectionContentState.HasContent -> MaterialTheme.colorScheme.onSecondaryContainer
          is com.example.data.SectionContentState.Empty -> MaterialTheme.colorScheme.onTertiaryContainer
          is com.example.data.SectionContentState.Error -> MaterialTheme.colorScheme.onErrorContainer
          is com.example.data.SectionContentState.Loading -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val badgeText = when (yearState) {
          is com.example.data.SectionContentState.HasContent -> "${entries.size} published"
          is com.example.data.SectionContentState.Empty -> stringResource(id = R.string.section_coming_soon_badge)
          is com.example.data.SectionContentState.Error -> stringResource(id = R.string.section_unavailable_label)
          is com.example.data.SectionContentState.Loading -> stringResource(id = R.string.section_syncing_label)
        }
        Surface(
          color = badgeBg,
          shape = RoundedCornerShape(6.dp),
          modifier = if (yearState is com.example.data.SectionContentState.Empty) {
            Modifier.testTag("syllabus_msc_year_${academicYear}_coming_soon")
          } else {
            Modifier
          }
        ) {
          Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = badgeFg,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }
      }

      when (yearState) {
        is com.example.data.SectionContentState.Loading -> {
          Text(
            text = "Syncing $yearLabel syllabus…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        is com.example.data.SectionContentState.Error -> {
          Text(
            text = "Unable to verify $yearLabel syllabus right now.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
          )
        }
        is com.example.data.SectionContentState.Empty -> {
          val specSuffix = selectedSpecialty?.let { " ($it)" } ?: ""
          Text(
            text = "No $yearLabel syllabus published$specSuffix yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        is com.example.data.SectionContentState.HasContent -> {
          entries.forEach { entry ->
            SyllabusEntryCard(
              entry = entry,
              downloadState = downloadStates[entry.offlineStorageKey],
              onReadPdf = { onReadPdf(entry) },
              onOpenExternal = { onOpenExternal(entry) },
              onDownloadPdf = { onDownloadPdf(entry) },
              onCancelDownload = { onCancelDownload(entry) }
            )
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyllabusEntryCard(
  entry: SyllabusEntry,
  downloadState: BookDownloadState? = null,
  onReadPdf: () -> Unit,
  onOpenExternal: () -> Unit,
  onDownloadPdf: () -> Unit,
  onCancelDownload: () -> Unit = {}
) {
  val isDownloaded = downloadState?.status == BookDownloadStatus.DOWNLOADED
  val isDownloading = downloadState?.status == BookDownloadStatus.DOWNLOADING
  val isFailed = downloadState?.status == BookDownloadStatus.FAILED

  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("syllabus_entry_card_${entry.id}"),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Surface(
          color = MaterialTheme.colorScheme.primaryContainer,
          shape = RoundedCornerShape(6.dp)
        ) {
          Text(
            text = entry.effectiveCourseLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
          )
        }

        if (entry.effectiveSemesters.size > 1) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp)
          ) {
            Text(
              text = "Sem ${entry.effectiveSemesters.joinToString(", ")}",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
            )
          }
        }

        if (entry.specialty.isNotBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(6.dp)
          ) {
            Text(
              text = entry.specialty,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
            )
          }
        }

        if (entry.subject.isNotBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp)
          ) {
            Text(
              text = entry.subject,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
            )
          }
        }

        if (entry.programme == SyllabusProgrammeType.NP && entry.termLabel.isNotBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            shape = RoundedCornerShape(6.dp)
          ) {
            Text(
              text = entry.termLabel,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onTertiaryContainer,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
            )
          }
        }

        // Only show provenance when explicitly supplied by an Administrator (never auto-official)
        if (entry.provenance != SyllabusProvenance.UNSPECIFIED) {
          Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.testTag("syllabus_provenance_badge_${entry.id}")
          ) {
            Text(
              text = entry.provenance.shortLabel,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onTertiaryContainer,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
            )
          }
        }

        if (isDownloaded) {
          Surface(
            color = SageAccent.copy(alpha = 0.16f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.testTag("syllabus_downloaded_badge_${entry.id}")
          ) {
            Text(
              text = "Offline Ready",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = SageAccent,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
            )
          }
        }

        if (!entry.hasValidPdf && !isDownloaded) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.testTag("syllabus_pdf_unavailable_${entry.id}")
          ) {
            Text(
              text = "PDF not available",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
          }
        }
      }

      Text(
        text = entry.title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
      )

      val institutionLine = listOfNotNull(
        entry.university.takeIf { it.isNotBlank() },
        entry.academicSession.takeIf { it.isNotBlank() }?.let { "Session $it" },
        entry.language.takeIf { it.isNotBlank() && !it.equals("English", ignoreCase = true) }
      ).joinToString(" • ")
      if (institutionLine.isNotBlank()) {
        Text(
          text = institutionLine,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.Medium
        )
      }

      if (entry.description.isNotBlank()) {
        Text(
          text = entry.description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }

      if (isDownloading && downloadState != null) {
        val pct = downloadState.progressPercent
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("syllabus_download_progress_${entry.id}"),
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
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
          modifier = Modifier
            .fillMaxWidth()
            .testTag("syllabus_download_error_${entry.id}")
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
            TextButton(
              onClick = onDownloadPdf,
              modifier = Modifier.testTag("syllabus_retry_download_${entry.id}")
            ) {
              Text("Retry", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
            }
          }
        }
      }

      if (entry.hasValidPdf || isDownloaded) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          val readLabel = if (isDownloaded) "Read Offline" else "Read PDF"
          val downloadLabel = when {
            isDownloading -> "Cancel"
            isDownloaded -> "Downloaded"
            else -> "Download PDF"
          }
          val downloadClickAction: () -> Unit = when {
            isDownloading -> onCancelDownload
            isDownloaded -> onReadPdf
            else -> onDownloadPdf
          }

          val syllabusFontScale = LocalDensity.current.fontScale
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackButtons = maxWidth < 340.dp || syllabusFontScale >= 1.4f
            if (stackButtons) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Button(
                  onClick = {
                    Log.i("SyllabusPdfNav", "Read PDF clicked syllabusId=${entry.id} pdfUrl=${entry.pdfUrl}")
                    onReadPdf()
                  },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("syllabus_read_pdf_${entry.id}"),
                  colors = if (isDownloaded) ButtonDefaults.buttonColors(containerColor = SageAccent) else ButtonDefaults.buttonColors(),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(
                    imageVector = if (isDownloaded) Icons.Default.OfflinePin else Icons.Default.PictureAsPdf,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    readLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }

                OutlinedButton(
                  onClick = downloadClickAction,
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("syllabus_download_pdf_${entry.id}"),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(
                    imageVector = when {
                      isDownloading -> Icons.Default.Close
                      isDownloaded -> Icons.Default.CheckCircle
                      else -> Icons.Default.Download
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    downloadLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Button(
                  onClick = {
                    Log.i("SyllabusPdfNav", "Read PDF clicked syllabusId=${entry.id} pdfUrl=${entry.pdfUrl}")
                    onReadPdf()
                  },
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("syllabus_read_pdf_${entry.id}"),
                  colors = if (isDownloaded) ButtonDefaults.buttonColors(containerColor = SageAccent) else ButtonDefaults.buttonColors(),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(
                    imageVector = if (isDownloaded) Icons.Default.OfflinePin else Icons.Default.PictureAsPdf,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    readLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }

                OutlinedButton(
                  onClick = downloadClickAction,
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("syllabus_download_pdf_${entry.id}"),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(
                    imageVector = when {
                      isDownloading -> Icons.Default.Close
                      isDownloaded -> Icons.Default.CheckCircle
                      else -> Icons.Default.Download
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    downloadLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }
              }
            }
          }

          if (entry.hasValidPdf) {
            ExternalOpenActionButton(
              label = "Open Externally",
              onClick = {
                Log.i("SyllabusPdfNav", "Open Externally tapped syllabusId=${entry.id}")
                onOpenExternal()
              },
              modifier = Modifier.testTag("syllabus_open_external_${entry.id}")
            )
          }
        }
      }
    }
  }
}

@Composable
private fun SyllabusErrorCard(
  message: String,
  onRetry: () -> Unit,
  cardTag: String,
  retryTag: String
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag(cardTag),
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f))
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Icon(
          imageVector = Icons.Default.CloudOff,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onErrorContainer
        )
        Text(
          text = "Unable to Load Syllabus",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onErrorContainer
        )
      }
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onErrorContainer
      )
      OutlinedButton(
        onClick = onRetry,
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag(retryTag)
      ) {
        Text("Retry")
      }
    }
  }
}

/**
 * In-app PdfRenderer reader for published nursing syllabus PDFs, delegating directly
 * to the shared [NativeBookPdfReaderContent] engine (offline-first, Google Drive public
 * PDF & direct HTTPS support, pinch-to-zoom, bounded LRU bitmap cache, full-screen mode,
 * isolated last-read page persistence, and in-reader offline download).
 */
@Composable
fun SyllabusPdfReaderScreen(
  syllabusId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  pdfDocumentOpener: suspend (File) -> Result<PdfPageDocument> = { ResearchPdfHelper.openPdfDocument(it) },
  pdfFetcher: (suspend (Context, String, String?) -> Result<File>)? = null,
  bitmapCache: BoundedPdfBitmapCache? = null
) {
  val syllabusEntries by viewModel.syllabusEntries.collectAsState()
  val downloadedBooks by viewModel.downloadedBooks.collectAsState()
  val context = LocalContext.current

  // Offline-first lookup: works in Airplane Mode even when Firestore syllabus list is empty
  val offlineRecord = downloadedBooks.find {
    it.documentType == OfflineDocumentType.SYLLABUS && it.documentId == syllabusId
  }
  val entry = syllabusEntries.find { it.id == syllabusId }
    ?: offlineRecord?.toOfflineSyllabusEntry()

  val isOfflineCopyAvailable = remember(syllabusId, downloadedBooks) {
    BookDownloadManager.isDocumentDownloadedAndValid(context, OfflineDocumentType.SYLLABUS, syllabusId)
  }

  val currentUser by viewModel.currentUser.collectAsState()
  val isVerifiedAdmin = currentUser?.role == com.example.data.model.UserRole.ADMIN && currentUser?.isActive == true
  val isUnpublishedForUser = entry != null && !entry.isPublished && !isOfflineCopyAvailable && !isVerifiedAdmin
  val isNpComingSoon = entry?.programme == SyllabusProgrammeType.NP && (isUnpublishedForUser || (!entry.hasValidPdf && !isOfflineCopyAvailable))
  if (entry == null || isUnpublishedForUser || (!entry.hasValidPdf && !isOfflineCopyAvailable)) {
    Log.w("SyllabusPdfReader", "Unavailable PDF for syllabusId=$syllabusId found=${entry != null} unpublished=$isUnpublishedForUser npComingSoon=$isNpComingSoon pdfUrl='${entry?.pdfUrl}'")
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
              text = if (isNpComingSoon) {
                stringResource(id = R.string.syllabus_np_coming_soon_title)
              } else {
                entry?.title ?: "Syllabus PDF"
              },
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
          .padding(24.dp),
        contentAlignment = Alignment.Center
      ) {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surfaceVariant,
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 460.dp)
            .testTag("syllabus_reader_pdf_unavailable")
        ) {
          Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Icon(
              imageVector = if (isNpComingSoon) Icons.Outlined.Schedule else Icons.Default.PictureAsPdf,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(44.dp)
            )
            Text(
              text = if (isNpComingSoon) {
                stringResource(id = R.string.syllabus_coming_soon_badge)
              } else {
                "PDF not available"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = if (isNpComingSoon) {
                stringResource(id = R.string.syllabus_np_reader_unavailable_body)
              } else {
                "No PDF document link is attached to this syllabus entry."
              },
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
            Button(
              onClick = onBackClick,
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
              Text("Return to Syllabus")
            }
          }
        }
      }
    }
    return
  }

  val readerBook = remember(entry) { entry.toReaderBook() }
  val externalUrl = entry.sourceUrl ?: entry.pdfUrl

  val unifiedFetcher: suspend (Context, Book) -> BookPdfLoadResult = remember(entry, pdfFetcher) {
    { ctx, _ ->
      if (pdfFetcher != null) {
        val result = pdfFetcher(ctx, entry.id, entry.resolvedPdfAccessUrl ?: entry.pdfUrl)
        result.fold(
          onSuccess = { file -> BookPdfLoadResult.Ready(file = file, isOfflineCopy = isOfflineCopyAvailable) },
          onFailure = { err ->
            BookPdfLoadResult.Unavailable(
              err.message ?: "Unable to load syllabus PDF. Check your connection or tap Retry."
            )
          }
        )
      } else {
        BookDownloadManager.fetchSyllabusPdfForReading(ctx, entry)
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
      documentType = OfflineDocumentType.SYLLABUS,
      originalDocumentId = entry.id,
      modeLabelPrefix = "${entry.programme.shortLabel} Syllabus",
      subtitleFallback = "${entry.programme.label} • ${entry.periodLabel}",
      loadingMessage = "Loading syllabus PDF...",
      errorTitle = "Unable to Open Syllabus PDF In-App",
      rootTag = "native_syllabus_pdf_reader",
      loadingTag = "syllabus_reader_loading",
      errorCardTag = "syllabus_reader_error_card",
      retryBtnTag = "syllabus_reader_retry_btn",
      downloadBtnTag = "syllabus_reader_download_btn",
      viewportTag = "syllabus_reader_viewport",
      pageSurfaceTag = "syllabus_reader_page_surface",
      externalBtnTag = "syllabus_reader_external_btn",
      externalFallbackBtnTag = "syllabus_reader_open_external_fallback_btn",
      statusBannerTag = "syllabus_reader_status_banner",
      isBookmarked = null,
      onToggleBookmark = null,
      onStartDownload = { viewModel.startSyllabusDownload(context, entry) },
      onCancelDownload = { viewModel.cancelSyllabusDownload(entry.id) },
      onOpenExternally = { ResearchPdfHelper.openPdfExternally(context, externalUrl) },
      onPageChanged = { page, total -> viewModel.setSyllabusReaderPage(page, total, entry.id) },
      getLastReadPage = { viewModel.getLastReadPage(OfflineDocumentType.SYLLABUS, entry.id) }
    )
  )
}
