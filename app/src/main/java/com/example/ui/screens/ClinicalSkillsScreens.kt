package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ClinicalSkillsCatalog
import com.example.data.ClinicalSpecialty
import com.example.data.VideoVerificationStatus
import com.example.data.model.ClinicalSkillVideo
import com.example.ui.NursingViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal fun specialtyIcon(specialty: ClinicalSpecialty): ImageVector = when (specialty) {
  ClinicalSpecialty.NURSING_FOUNDATION -> Icons.Rounded.MedicalServices
  ClinicalSpecialty.MEDICAL_SURGICAL -> Icons.Rounded.LocalHospital
  ClinicalSpecialty.COMMUNITY_HEALTH -> Icons.Rounded.HealthAndSafety
  ClinicalSpecialty.CHILD_HEALTH -> Icons.Rounded.ChildCare
  ClinicalSpecialty.MENTAL_HEALTH -> Icons.Rounded.Psychology
  ClinicalSpecialty.OBSTETRICS_GYNAECOLOGY -> Icons.Rounded.Favorite
}

@Composable
internal fun specialtyContainerColors(specialty: ClinicalSpecialty): Pair<Color, Color> {
  val scheme = MaterialTheme.colorScheme
  return when (specialty) {
    ClinicalSpecialty.NURSING_FOUNDATION -> scheme.primaryContainer to scheme.onPrimaryContainer
    ClinicalSpecialty.MEDICAL_SURGICAL -> scheme.secondaryContainer to scheme.onSecondaryContainer
    ClinicalSpecialty.COMMUNITY_HEALTH -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    ClinicalSpecialty.CHILD_HEALTH -> scheme.primaryContainer to scheme.onPrimaryContainer
    ClinicalSpecialty.MENTAL_HEALTH -> scheme.secondaryContainer to scheme.onSecondaryContainer
    ClinicalSpecialty.OBSTETRICS_GYNAECOLOGY -> scheme.tertiaryContainer to scheme.onTertiaryContainer
  }
}

/**
 * Main Clinical Skills Video Library hub showing the six clinical nursing specialties,
 * real published video counts, and global quick search across published procedures.
 * Never shows dummy videos or unpublished drafts to students/teachers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClinicalSkillsHomeScreen(
  viewModel: NursingViewModel,
  onSelectSpecialty: (ClinicalSpecialty) -> Unit,
  onOpenSkillDetail: (String) -> Unit
) {
  val allVideos by viewModel.clinicalSkillVideos.collectAsStateWithLifecycle()
  val isLoading by viewModel.isLoadingClinicalSkills.collectAsStateWithLifecycle()
  val errorMessage by viewModel.clinicalSkillsError.collectAsStateWithLifecycle()
  val coroutineScope = rememberCoroutineScope()

  val clinicalNavState by viewModel.clinicalSkillsNavigationState.collectAsStateWithLifecycle()

  // Strictly show PUBLISHED videos in the Student & Teacher library view
  val publishedVideos = remember(allVideos) {
    allVideos.filter { it.isPublished }
  }

  val searchQuery = clinicalNavState.homeSearchQuery
  val searchResults = remember(publishedVideos, searchQuery) {
    if (searchQuery.isBlank()) {
      emptyList()
    } else {
      ClinicalSkillsCatalog.filterVideos(
        videos = publishedVideos,
        searchQuery = searchQuery
      )
    }
  }

  val homeListState = rememberLazyListState(
    initialFirstVisibleItemIndex = clinicalNavState.homeListScroll.firstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = clinicalNavState.homeListScroll.firstVisibleItemScrollOffset
  )
  LaunchedEffect(homeListState) {
    snapshotFlow {
      homeListState.firstVisibleItemIndex to homeListState.firstVisibleItemScrollOffset
    }
      .distinctUntilChanged()
      .collect { (index, offset) ->
        viewModel.saveClinicalSkillsHomeScroll(index, offset)
      }
  }
  DisposableEffect(homeListState) {
    onDispose {
      viewModel.saveClinicalSkillsHomeScroll(
        homeListState.firstVisibleItemIndex,
        homeListState.firstVisibleItemScrollOffset
      )
    }
  }

  // Real-time Firestore listener on /clinical_skills is maintained by NursingRepository;
  // avoid redundant server fetches on every tab re-entry while keeping explicit Refresh/Retry actions.

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("clinical_skills_home_screen"),
    contentAlignment = Alignment.TopCenter
  ) {
    LazyColumn(
      state = homeListState,
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = 840.dp)
        .testTag("clinical_skills_home_list"),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      // Hero Banner Card
      item {
        Surface(
          shape = RoundedCornerShape(20.dp),
          color = MaterialTheme.colorScheme.primaryContainer,
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
              ) {
                Surface(
                  shape = CircleShape,
                  color = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(40.dp)
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Icon(
                      imageVector = Icons.Rounded.OndemandVideo,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.onPrimary,
                      modifier = Modifier.size(22.dp)
                    )
                  }
                }
                Column {
                  Text(
                    text = "Clinical Skills Video Library",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                  )
                  Text(
                    text = "Specialty-wise bedside procedure demonstrations",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f)
                  )
                }
              }

              IconButton(
                onClick = { coroutineScope.launch { viewModel.refreshClinicalSkills() } },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("clinical_skills_refresh_button")
              ) {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = "Refresh clinical skills videos",
                  tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
              }
            }

            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier.padding(top = 4.dp)
            ) {
              ClinicalMetricPill(
                icon = Icons.Rounded.Category,
                text = "6 Specialties"
              )
              ClinicalMetricPill(
                icon = Icons.Rounded.PlayCircle,
                text = "${publishedVideos.size} Published ${if (publishedVideos.size == 1) "Video" else "Videos"}"
              )
            }
          }
        }
      }

      // Quick Search Bar across all published videos
      item {
        OutlinedTextField(
          value = searchQuery,
          onValueChange = { viewModel.setClinicalSkillsHomeSearchQuery(it) },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("clinical_skills_home_search_input"),
          placeholder = { Text("Search procedures, specialties, or skills…") },
          leadingIcon = {
            Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
          },
          trailingIcon = {
            if (searchQuery.isNotEmpty()) {
              IconButton(onClick = { viewModel.setClinicalSkillsHomeSearchQuery("") }) {
                Icon(imageVector = Icons.Rounded.Close, contentDescription = "Clear search")
              }
            }
          },
          singleLine = true,
          shape = RoundedCornerShape(14.dp)
        )
      }

      // Error banner if Firestore read failed
      if (!errorMessage.isNullOrBlank()) {
        item {
          ClinicalSkillsErrorBanner(
            message = errorMessage ?: "Unable to load clinical skills videos.",
            onRetry = { coroutineScope.launch { viewModel.refreshClinicalSkills() } }
          )
        }
      }

      // Loading indicator
      if (isLoading && publishedVideos.isEmpty()) {
        item {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
          ) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Text(
              text = "Syncing clinical skills videos…",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }

      if (searchQuery.isNotBlank()) {
        item {
          Text(
            text = "Search Results (${searchResults.size})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 4.dp)
          )
        }

        if (searchResults.isEmpty()) {
          item {
            ClinicalEmptyStateCard(
              title = "No matching procedures found",
              subtitle = "No published clinical skills videos match \"$searchQuery\". Try another keyword or browse one of the six specialties below.",
              testTagName = "clinical_skills_home_search_empty"
            )
          }
        } else {
          items(searchResults, key = { it.id }) { video ->
            ClinicalSkillVideoCard(
              video = video,
              showSpecialtyBadge = true,
              onClick = { onOpenSkillDetail(video.id) }
            )
          }
        }
      } else {
        item {
          Text(
            text = "Browse by Nursing Specialty",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 4.dp)
          )
        }

        items(ClinicalSpecialty.allSpecialties, key = { it.id }) { specialty ->
          val publishedCount = ClinicalSkillsCatalog.publishedCountForSpecialty(publishedVideos, specialty)
          val categoryCount = ClinicalSkillsCatalog.categoriesForSpecialty(specialty, publishedVideos).size
          ClinicalSpecialtyCard(
            specialty = specialty,
            publishedVideoCount = publishedCount,
            categoryCount = categoryCount,
            isLoading = isLoading,
            errorMessage = errorMessage,
            onClick = { onSelectSpecialty(specialty) }
          )
        }

        val overallClinicalState = com.example.data.SectionContentVisibility.resolveState(
          publishedCount = publishedVideos.size,
          isLoading = isLoading,
          errorMessage = errorMessage
        )
        if (overallClinicalState is com.example.data.SectionContentState.Empty) {
          item {
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .testTag("clinical_skills_library_empty_notice")
            ) {
              Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Surface(
                  color = MaterialTheme.colorScheme.tertiaryContainer,
                  shape = RoundedCornerShape(6.dp),
                  modifier = Modifier.testTag("clinical_skills_coming_soon_banner")
                ) {
                  Text(
                    text = "Coming Soon",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                  )
                }
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                  )
                  Text(
                    text = "No clinical skills videos have been published yet. Select any specialty above to explore its procedure categories; videos published by administrators will appear automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }
          }
        }
      }

      item { Spacer(modifier = Modifier.height(16.dp)) }
    }
  }
}

@Composable
private fun ClinicalMetricPill(icon: ImageVector, text: String) {
  Surface(
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(16.dp)
      )
      Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
      )
    }
  }
}

@Composable
private fun ClinicalSpecialtyCard(
  specialty: ClinicalSpecialty,
  publishedVideoCount: Int,
  categoryCount: Int,
  isLoading: Boolean = false,
  errorMessage: String? = null,
  onClick: () -> Unit
) {
  val (badgeBg, badgeFg) = specialtyContainerColors(specialty)
  val cardState = com.example.data.SectionContentVisibility.resolveState(
    publishedCount = publishedVideoCount,
    isLoading = isLoading,
    errorMessage = errorMessage
  )
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onClick)
      .testTag("clinical_specialty_card_${specialty.id}"),
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = badgeBg,
        modifier = Modifier.size(52.dp)
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = specialtyIcon(specialty),
            contentDescription = specialty.displayName,
            tint = badgeFg,
            modifier = Modifier.size(26.dp)
          )
        }
      }

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(
          text = specialty.displayName,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = specialty.subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.padding(top = 4.dp)
        ) {
          val countText = when (cardState) {
            is com.example.data.SectionContentState.HasContent -> "$publishedVideoCount ${if (publishedVideoCount == 1) "Video" else "Videos"}"
            is com.example.data.SectionContentState.Loading -> "Syncing…"
            is com.example.data.SectionContentState.Error -> "Unavailable"
            is com.example.data.SectionContentState.Empty -> "0 Videos"
          }
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = when (cardState) {
              is com.example.data.SectionContentState.HasContent -> MaterialTheme.colorScheme.primaryContainer
              is com.example.data.SectionContentState.Error -> MaterialTheme.colorScheme.errorContainer
              else -> MaterialTheme.colorScheme.surfaceVariant
            }
          ) {
            Text(
              text = countText,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = when (cardState) {
                is com.example.data.SectionContentState.HasContent -> MaterialTheme.colorScheme.onPrimaryContainer
                is com.example.data.SectionContentState.Error -> MaterialTheme.colorScheme.onErrorContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
              },
              modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag("clinical_specialty_count_${specialty.id}")
            )
          }
          if (cardState is com.example.data.SectionContentState.Empty) {
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = MaterialTheme.colorScheme.tertiaryContainer,
              modifier = Modifier.testTag("clinical_specialty_coming_soon_${specialty.id}")
            ) {
              Text(
                text = "Coming Soon",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
              )
            }
          } else {
            Text(
              text = "• $categoryCount procedure categories",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }

      Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = "Open ${specialty.displayName}",
        tint = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

/**
 * Specialty-specific screen displaying searchable, procedure-wise clinical skills videos
 * with Semester (1–8) and Procedure Category filters.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClinicalSpecialtyVideosScreen(
  specialtyId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onOpenSkillDetail: (String) -> Unit
) {
  val specialty = remember(specialtyId) { ClinicalSpecialty.fromId(specialtyId) }
  val allVideos by viewModel.clinicalSkillVideos.collectAsStateWithLifecycle()
  val isLoading by viewModel.isLoadingClinicalSkills.collectAsStateWithLifecycle()
  val errorMessage by viewModel.clinicalSkillsError.collectAsStateWithLifecycle()
  val coroutineScope = rememberCoroutineScope()

  val clinicalNavState by viewModel.clinicalSkillsNavigationState.collectAsStateWithLifecycle()
  val stateKey = specialty?.id ?: specialtyId.trim()
  val specialtyUiState = clinicalNavState.specialtyStateFor(stateKey)

  val searchQuery = specialtyUiState.searchQuery
  val selectedSemester = specialtyUiState.selectedSemester
  val selectedCategory = specialtyUiState.selectedCategory

  val specialtyPublishedVideos = remember(allVideos, specialty) {
    if (specialty == null) {
      emptyList()
    } else {
      allVideos.filter { it.isPublished && it.specialty == specialty.id }
    }
  }

  val categories = remember(specialty, specialtyPublishedVideos) {
    specialty?.let { ClinicalSkillsCatalog.categoriesForSpecialty(it, specialtyPublishedVideos) } ?: emptyList()
  }

  val filteredVideos = remember(specialtyPublishedVideos, searchQuery, selectedSemester, selectedCategory) {
    ClinicalSkillsCatalog.filterVideos(
      videos = specialtyPublishedVideos,
      specialtyId = specialty?.id,
      semester = selectedSemester,
      procedureCategory = selectedCategory,
      searchQuery = searchQuery
    )
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = specialty?.displayName ?: "Clinical Specialty",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = "${specialtyPublishedVideos.size} published ${if (specialtyPublishedVideos.size == 1) "video" else "videos"}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("clinical_specialty_back_button")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back to Clinical Skills Specialties"
            )
          }
        },
        actions = {
          IconButton(
            onClick = { coroutineScope.launch { viewModel.refreshClinicalSkills() } },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("clinical_specialty_refresh_button")
          ) {
            Icon(
              imageVector = Icons.Rounded.Refresh,
              contentDescription = "Refresh videos"
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.surface
        )
      )
    }
  ) { innerPadding ->
    if (specialty == null) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding)
          .padding(24.dp),
        contentAlignment = Alignment.Center
      ) {
        ClinicalEmptyStateCard(
          title = "Specialty not found",
          subtitle = "Please return to Clinical Skills and select one of the six nursing specialties.",
          testTagName = "clinical_specialty_invalid"
        )
      }
      return@Scaffold
    }

    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .background(MaterialTheme.colorScheme.background)
        .testTag("clinical_specialty_screen_${specialty.id}"),
      contentAlignment = Alignment.TopCenter
    ) {
      key(stateKey) {
        val listState = rememberLazyListState(
          initialFirstVisibleItemIndex = specialtyUiState.listScroll.firstVisibleItemIndex,
          initialFirstVisibleItemScrollOffset = specialtyUiState.listScroll.firstVisibleItemScrollOffset
        )
        LaunchedEffect(listState, stateKey) {
          snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
          }
            .distinctUntilChanged()
            .collect { (index, offset) ->
              viewModel.saveClinicalSpecialtyListScroll(stateKey, index, offset)
            }
        }
        DisposableEffect(listState, stateKey) {
          onDispose {
            viewModel.saveClinicalSpecialtyListScroll(
              stateKey,
              listState.firstVisibleItemIndex,
              listState.firstVisibleItemScrollOffset
            )
          }
        }

        val semesterChipsState = rememberLazyListState(
          initialFirstVisibleItemIndex = specialtyUiState.semesterChipsScroll.firstVisibleItemIndex,
          initialFirstVisibleItemScrollOffset = specialtyUiState.semesterChipsScroll.firstVisibleItemScrollOffset
        )
        LaunchedEffect(semesterChipsState, stateKey) {
          snapshotFlow {
            semesterChipsState.firstVisibleItemIndex to semesterChipsState.firstVisibleItemScrollOffset
          }
            .distinctUntilChanged()
            .collect { (index, offset) ->
              viewModel.saveClinicalSpecialtySemesterChipsScroll(stateKey, index, offset)
            }
        }
        DisposableEffect(semesterChipsState, stateKey) {
          onDispose {
            viewModel.saveClinicalSpecialtySemesterChipsScroll(
              stateKey,
              semesterChipsState.firstVisibleItemIndex,
              semesterChipsState.firstVisibleItemScrollOffset
            )
          }
        }

        val categoryChipsState = rememberLazyListState(
          initialFirstVisibleItemIndex = specialtyUiState.categoryChipsScroll.firstVisibleItemIndex,
          initialFirstVisibleItemScrollOffset = specialtyUiState.categoryChipsScroll.firstVisibleItemScrollOffset
        )
        LaunchedEffect(categoryChipsState, stateKey) {
          snapshotFlow {
            categoryChipsState.firstVisibleItemIndex to categoryChipsState.firstVisibleItemScrollOffset
          }
            .distinctUntilChanged()
            .collect { (index, offset) ->
              viewModel.saveClinicalSpecialtyCategoryChipsScroll(stateKey, index, offset)
            }
        }
        DisposableEffect(categoryChipsState, stateKey) {
          onDispose {
            viewModel.saveClinicalSpecialtyCategoryChipsScroll(
              stateKey,
              categoryChipsState.firstVisibleItemIndex,
              categoryChipsState.firstVisibleItemScrollOffset
            )
          }
        }

      LazyColumn(
        state = listState,
        modifier = Modifier
          .fillMaxSize()
          .widthIn(max = 840.dp)
          .testTag("clinical_specialty_videos_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        // Specialty Summary Header
        item {
          val (badgeBg, badgeFg) = specialtyContainerColors(specialty)
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = badgeBg.copy(alpha = 0.65f),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              Icon(
                imageVector = specialtyIcon(specialty),
                contentDescription = null,
                tint = badgeFg,
                modifier = Modifier.size(28.dp)
              )
              Text(
                text = specialty.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = badgeFg
              )
            }
          }
        }

        // Search Box
        item {
          OutlinedTextField(
            value = searchQuery,
            onValueChange = { viewModel.setClinicalSpecialtySearchQuery(stateKey, it) },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("clinical_specialty_search_input"),
            placeholder = { Text("Search ${specialty.shortName} procedures…") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
              if (searchQuery.isNotEmpty()) {
                IconButton(onClick = { viewModel.setClinicalSpecialtySearchQuery(stateKey, "") }) {
                  Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                }
              }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp)
          )
        }

        // Semester Filter Row (1–8)
        item {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "Filter by Semester",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(
              state = semesterChipsState,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.testTag("clinical_semester_filter_row")
            ) {
              item {
                FilterChip(
                  selected = selectedSemester == null,
                  onClick = { viewModel.setClinicalSpecialtySemester(stateKey, null) },
                  label = { Text("All Semesters") },
                  modifier = Modifier.testTag("clinical_semester_chip_all")
                )
              }
              items(ClinicalSkillsCatalog.semesters) { sem ->
                FilterChip(
                  selected = selectedSemester == sem,
                  onClick = {
                    val next = if (selectedSemester == sem) null else sem
                    viewModel.setClinicalSpecialtySemester(stateKey, next)
                  },
                  label = { Text("Sem $sem") },
                  modifier = Modifier.testTag("clinical_semester_chip_$sem")
                )
              }
            }
          }
        }

        // Procedure Category Filter Row
        item {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "Procedure Category",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(
              state = categoryChipsState,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.testTag("clinical_category_filter_row")
            ) {
              item {
                FilterChip(
                  selected = selectedCategory == null,
                  onClick = { viewModel.setClinicalSpecialtyCategory(stateKey, null) },
                  label = { Text("All Categories") },
                  modifier = Modifier.testTag("clinical_category_chip_all")
                )
              }
              items(categories) { category ->
                FilterChip(
                  selected = selectedCategory.equals(category, ignoreCase = true),
                  onClick = {
                    val next = if (selectedCategory.equals(category, ignoreCase = true)) null else category
                    viewModel.setClinicalSpecialtyCategory(stateKey, next)
                  },
                  label = { Text(category) },
                  modifier = Modifier.testTag("clinical_category_chip_${category.lowercase().replace(Regex("[^a-z0-9]+"), "_")}")
                )
              }
            }
          }
        }

        if (!errorMessage.isNullOrBlank()) {
          item {
            ClinicalSkillsErrorBanner(
              message = errorMessage ?: "Unable to load videos.",
              onRetry = { coroutineScope.launch { viewModel.refreshClinicalSkills() } }
            )
          }
        }

        val subsectionPublishedVideos = ClinicalSkillsCatalog.filterVideos(
          videos = specialtyPublishedVideos,
          specialtyId = specialty.id,
          semester = selectedSemester,
          procedureCategory = selectedCategory,
          searchQuery = ""
        )
        val subsectionState = com.example.data.SectionContentVisibility.resolveState(
          publishedCount = subsectionPublishedVideos.size,
          isLoading = isLoading,
          errorMessage = errorMessage
        )

        when {
          subsectionState is com.example.data.SectionContentState.Loading -> {
            item {
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(vertical = 32.dp)
                  .testTag("clinical_specialty_loading_state"),
                contentAlignment = Alignment.Center
              ) {
                CircularProgressIndicator()
              }
            }
          }
          subsectionState is com.example.data.SectionContentState.Error -> {
            // ClinicalSkillsErrorBanner above already displays the error + Retry CTA;
            // never display Coming Soon or an empty placeholder on Firestore error.
          }
          subsectionState is com.example.data.SectionContentState.Empty -> {
            item {
              val hasStructuralFilters = selectedSemester != null || selectedCategory != null
              val scopeLabel = buildString {
                append(specialty.shortName)
                if (!selectedCategory.isNullOrBlank()) append(" • $selectedCategory")
                if (selectedSemester != null) append(" • Sem $selectedSemester")
              }
              ClinicalEmptyStateCard(
                title = if (hasStructuralFilters) {
                  "No published videos in $scopeLabel yet"
                } else {
                  "No published videos in ${specialty.shortName} yet"
                },
                subtitle = if (hasStructuralFilters) {
                  "Administrators have not published clinical skills videos for $scopeLabel yet. Check back soon or reset filters."
                } else {
                  "Administrators have not published any clinical skills videos for ${specialty.displayName} yet. Check back soon."
                },
                actionLabel = if (hasStructuralFilters || searchQuery.isNotBlank()) "Reset Filters" else null,
                onAction = if (hasStructuralFilters || searchQuery.isNotBlank()) {
                  {
                    viewModel.resetClinicalSpecialtyFilters(stateKey)
                  }
                } else null,
                showComingSoonBadge = true,
                comingSoonBadgeTag = "clinical_specialty_coming_soon_banner",
                testTagName = "clinical_specialty_empty_state"
              )
            }
          }
          filteredVideos.isEmpty() -> {
            item {
              ClinicalEmptyStateCard(
                title = "No videos match your filters",
                subtitle = "Try clearing the search query, semester, or procedure category filter.",
                actionLabel = "Reset Filters",
                onAction = { viewModel.resetClinicalSpecialtyFilters(stateKey) },
                showComingSoonBadge = false,
                testTagName = "clinical_specialty_empty_state"
              )
            }
          }
          else -> {
            items(filteredVideos, key = { it.id }) { video ->
              ClinicalSkillVideoCard(
                video = video,
                showSpecialtyBadge = false,
                onClick = { onOpenSkillDetail(video.id) }
              )
            }
          }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
      }
      }
    }
  }
}

@Composable
internal fun ClinicalSkillVideoCard(
  video: ClinicalSkillVideo,
  showSpecialtyBadge: Boolean,
  onClick: () -> Unit
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onClick)
      .testTag("clinical_skill_card_${video.id}"),
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.primaryContainer,
          modifier = Modifier.size(48.dp)
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.PlayArrow,
              contentDescription = "Open procedure video",
              tint = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.size(28.dp)
            )
          }
        }

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
          Text(
            text = video.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = video.procedureName,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      if (video.description.isNotBlank()) {
        Text(
          text = video.description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.secondaryContainer
        ) {
          Text(
            text = video.procedureCategory,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }

        if (showSpecialtyBadge) {
          video.specialtyEnum?.let { spec ->
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
              Text(
                text = spec.shortName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
              )
            }
          }
        }

        if (video.semesters.isNotEmpty()) {
          val semLabel = if (video.semesters.size == 1) {
            "Sem ${video.semesters.first()}"
          } else {
            "Sem ${video.semesters.joinToString(", ")}"
          }
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
          ) {
            Text(
              text = semLabel,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
          }
        }
      }

      if (video.verificationStatus == VideoVerificationStatus.PRIVATE_OR_RESTRICTED ||
        video.verificationStatus == VideoVerificationStatus.NOT_FOUND ||
        video.verificationStatus == VideoVerificationStatus.QUOTA_OR_RATE_LIMITED ||
        video.verificationStatus == VideoVerificationStatus.UNAVAILABLE
      ) {
        Text(
          text = "Status: ${video.verificationStatus.label}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.error
        )
      }
    }
  }
}

@Composable
internal fun ClinicalSkillsErrorBanner(
  message: String,
  onRetry: () -> Unit
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.errorContainer,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("clinical_skills_error_banner")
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
          imageVector = Icons.Rounded.ErrorOutline,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onErrorContainer
        )
        Text(
          text = message,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onErrorContainer,
          modifier = Modifier.weight(1f)
        )
      }
      OutlinedButton(
        onClick = onRetry,
        modifier = Modifier.minimumInteractiveComponentSize()
      ) {
        Icon(imageVector = Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text("Retry")
      }
    }
  }
}

@Composable
internal fun ClinicalEmptyStateCard(
  title: String,
  subtitle: String,
  actionLabel: String? = null,
  onAction: (() -> Unit)? = null,
  showComingSoonBadge: Boolean = false,
  comingSoonBadgeTag: String = "clinical_coming_soon_badge",
  testTagName: String = "clinical_empty_state_card"
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier
      .fillMaxWidth()
      .testTag(testTagName)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Icon(
        imageVector = Icons.Rounded.VideoLibrary,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(40.dp)
      )
      if (showComingSoonBadge) {
        Surface(
          color = MaterialTheme.colorScheme.tertiaryContainer,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier.testTag(comingSoonBadgeTag)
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
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
      )
      if (!actionLabel.isNullOrBlank() && onAction != null) {
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedButton(
          onClick = onAction,
          modifier = Modifier.minimumInteractiveComponentSize()
        ) {
          Text(actionLabel)
        }
      }
    }
  }
}
