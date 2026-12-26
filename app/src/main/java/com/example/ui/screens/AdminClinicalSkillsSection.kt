package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ClinicalSkillsCatalog
import com.example.data.ClinicalSpecialty
import com.example.data.DriveVideoAccessibilityResult
import com.example.data.GoogleDriveVideoHelper
import com.example.data.VideoVerificationStatus
import com.example.data.model.ClinicalSkillStatus
import com.example.data.model.ClinicalSkillVideo
import com.example.data.model.ClinicalSkillVideoInput
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import kotlinx.coroutines.launch

/**
 * Admin-only Clinical Skills Video Library Management section.
 * Allows verified active administrators to add, edit, verify Google Drive video links,
 * save as Draft, publish/unpublish, filter, search, and delete clinical skills videos.
 */
@Composable
fun AdminClinicalSkillsSection(
  viewModel: NursingViewModel,
  onActionMessage: (String) -> Unit,
  onVerifyVideoLink: suspend (String) -> DriveVideoAccessibilityResult = { url ->
    viewModel.verifyGoogleDriveVideoLink(url)
  }
) {
  val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
  val isVerifiedAdmin = currentUser?.role == UserRole.ADMIN && currentUser?.isActive == true

  if (!isVerifiedAdmin) {
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.errorContainer,
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp)
        .testTag("admin_clinical_access_denied")
    ) {
      Row(
        modifier = Modifier.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Icon(
          imageVector = Icons.Rounded.Lock,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onErrorContainer
        )
        Text(
          text = "Administrator verification required. Students and teachers cannot manage clinical skills videos.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onErrorContainer
        )
      }
    }
    return
  }

  val videos by viewModel.clinicalSkillVideos.collectAsStateWithLifecycle()
  val isLoading by viewModel.isLoadingClinicalSkills.collectAsStateWithLifecycle()
  val errorMessage by viewModel.clinicalSkillsError.collectAsStateWithLifecycle()
  val coroutineScope = rememberCoroutineScope()

  var searchQuery by remember { mutableStateOf("") }
  var selectedSpecialtyId by remember { mutableStateOf<String?>(null) }
  var selectedStatus by remember { mutableStateOf<ClinicalSkillStatus?>(null) }

  var showEditorDialog by remember { mutableStateOf(false) }
  var editingVideo by remember { mutableStateOf<ClinicalSkillVideo?>(null) }
  var pendingDeleteVideo by remember { mutableStateOf<ClinicalSkillVideo?>(null) }
  var pendingStatusToggleVideo by remember { mutableStateOf<ClinicalSkillVideo?>(null) }
  var isSubmittingMutation by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    viewModel.refreshClinicalSkills()
  }

  val filteredVideos = remember(videos, searchQuery, selectedSpecialtyId, selectedStatus) {
    ClinicalSkillsCatalog.filterVideos(
      videos = videos,
      specialtyId = selectedSpecialtyId,
      status = selectedStatus,
      searchQuery = searchQuery
    )
  }

  val publishedCount = remember(videos) { videos.count { it.status == ClinicalSkillStatus.PUBLISHED } }
  val draftCount = remember(videos) { videos.count { it.status == ClinicalSkillStatus.DRAFT } }
  val verifiedAccessibleCount = remember(videos) {
    videos.count { it.verificationStatus == VideoVerificationStatus.ACCESSIBLE }
  }

  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .testTag("admin_clinical_skills_section"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // Header + Add / Refresh buttons
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Clinical Skills Videos",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
          )
          Text(
            text = "Manage Google Drive clinical procedure videos by specialty",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          IconButton(
            onClick = { coroutineScope.launch { viewModel.refreshClinicalSkills() } },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("admin_clinical_refresh_button")
          ) {
            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh clinical skills videos")
          }
          Button(
            onClick = {
              editingVideo = null
              showEditorDialog = true
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("admin_clinical_add_button")
          ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Add Video")
          }
        }
      }
    }

    // KPI Summary Row
    item {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { AdminClinicalStatChip("Total: ${videos.size}") }
        item { AdminClinicalStatChip("Published: $publishedCount") }
        item { AdminClinicalStatChip("Draft: $draftCount") }
        item { AdminClinicalStatChip("Verified Accessible: $verifiedAccessibleCount") }
      }
    }

    // Search Input
    item {
      OutlinedTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_clinical_search_input"),
        placeholder = { Text("Search by title, procedure, category, or specialty…") },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = {
          if (searchQuery.isNotEmpty()) {
            IconButton(onClick = { searchQuery = "" }) {
              Icon(Icons.Rounded.Close, contentDescription = "Clear search")
            }
          }
        },
        singleLine = true,
        shape = RoundedCornerShape(12.dp)
      )
    }

    // Specialty Filter Chips
    item {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
          FilterChip(
            selected = selectedSpecialtyId == null,
            onClick = { selectedSpecialtyId = null },
            label = { Text("All Specialties") },
            modifier = Modifier.testTag("admin_clinical_filter_specialty_all")
          )
        }
        items(ClinicalSpecialty.allSpecialties, key = { it.id }) { spec ->
          FilterChip(
            selected = selectedSpecialtyId == spec.id,
            onClick = { selectedSpecialtyId = if (selectedSpecialtyId == spec.id) null else spec.id },
            label = { Text(spec.shortName) },
            modifier = Modifier.testTag("admin_clinical_filter_specialty_${spec.id}")
          )
        }
      }
    }

    // Publication Status Filter Chips
    item {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
          selected = selectedStatus == null,
          onClick = { selectedStatus = null },
          label = { Text("All Status") },
          modifier = Modifier.testTag("admin_clinical_filter_status_all")
        )
        FilterChip(
          selected = selectedStatus == ClinicalSkillStatus.PUBLISHED,
          onClick = {
            selectedStatus = if (selectedStatus == ClinicalSkillStatus.PUBLISHED) null else ClinicalSkillStatus.PUBLISHED
          },
          label = { Text("Published") },
          modifier = Modifier.testTag("admin_clinical_filter_status_published")
        )
        FilterChip(
          selected = selectedStatus == ClinicalSkillStatus.DRAFT,
          onClick = {
            selectedStatus = if (selectedStatus == ClinicalSkillStatus.DRAFT) null else ClinicalSkillStatus.DRAFT
          },
          label = { Text("Draft") },
          modifier = Modifier.testTag("admin_clinical_filter_status_draft")
        )
      }
    }

    if (!errorMessage.isNullOrBlank()) {
      item {
        ClinicalSkillsErrorBanner(
          message = errorMessage.orEmpty(),
          onRetry = { coroutineScope.launch { viewModel.refreshClinicalSkills() } }
        )
      }
    }

    if (isLoading && videos.isEmpty()) {
      item {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
          contentAlignment = Alignment.Center
        ) {
          CircularProgressIndicator()
        }
      }
    } else if (filteredVideos.isEmpty()) {
      item {
        ClinicalEmptyStateCard(
          title = if (videos.isEmpty()) "No clinical skills videos added yet" else "No videos match current filters",
          subtitle = if (videos.isEmpty()) {
            "Tap 'Add Video' to link your first verified Google Drive clinical demonstration video."
          } else {
            "Clear your search or specialty/status filters to see all clinical videos."
          },
          testTagName = "admin_clinical_empty_state"
        )
      }
    } else {
      items(filteredVideos, key = { it.id }) { video ->
        AdminClinicalSkillItemCard(
          video = video,
          enabled = !isSubmittingMutation,
          onEdit = {
            editingVideo = video
            showEditorDialog = true
          },
          onToggleStatus = { pendingStatusToggleVideo = video },
          onDelete = { pendingDeleteVideo = video }
        )
      }
    }

    item { Spacer(modifier = Modifier.height(24.dp)) }
  }

  // Add / Edit Dialog
  if (showEditorDialog) {
    AdminClinicalSkillEditorDialog(
      initialVideo = editingVideo,
      existingVideos = videos,
      isSaving = isSubmittingMutation,
      onVerifyVideoLink = onVerifyVideoLink,
      onDismiss = {
        if (!isSubmittingMutation) {
          showEditorDialog = false
          editingVideo = null
        }
      },
      onSave = { input ->
        coroutineScope.launch {
          isSubmittingMutation = true
          val result = viewModel.saveClinicalSkillVideoSuspend(input)
          isSubmittingMutation = false
          if (result.isSuccess) {
            val saved = result.getOrThrow()
            showEditorDialog = false
            editingVideo = null
            onActionMessage(
              if (saved.isPublished) {
                "Published clinical skill video: ${saved.title}"
              } else {
                "Saved draft clinical skill video: ${saved.title}"
              }
            )
          } else {
            onActionMessage(result.exceptionOrNull()?.message ?: "Failed to save clinical skill video.")
          }
        }
      }
    )
  }

  // Publish / Unpublish Confirmation Dialog
  pendingStatusToggleVideo?.let { target ->
    val targetStatus = if (target.isPublished) ClinicalSkillStatus.DRAFT else ClinicalSkillStatus.PUBLISHED
    val actionWord = if (targetStatus == ClinicalSkillStatus.PUBLISHED) "Publish" else "Unpublish"
    AlertDialog(
      onDismissRequest = { if (!isSubmittingMutation) pendingStatusToggleVideo = null },
      title = { Text("$actionWord Clinical Video?") },
      text = {
        Text(
          if (targetStatus == ClinicalSkillStatus.PUBLISHED) {
            "Publishing \"${target.title}\" makes it visible to all active students and teachers in ${target.specialtyEnum?.displayName ?: target.specialty}."
          } else {
            "Unpublishing \"${target.title}\" moves it back to Draft and hides it from students and teachers."
          }
        )
      },
      confirmButton = {
        Button(
          enabled = !isSubmittingMutation,
          onClick = {
            coroutineScope.launch {
              isSubmittingMutation = true
              val res = viewModel.setClinicalSkillStatusSuspend(target.id, targetStatus)
              isSubmittingMutation = false
              pendingStatusToggleVideo = null
              if (res.isSuccess) {
                onActionMessage("${actionWord}ed \"${target.title}\".")
              } else {
                onActionMessage(res.exceptionOrNull()?.message ?: "Unable to update status.")
              }
            }
          },
          modifier = Modifier.testTag("admin_clinical_confirm_status_button")
        ) {
          Text(actionWord)
        }
      },
      dismissButton = {
        TextButton(
          enabled = !isSubmittingMutation,
          onClick = { pendingStatusToggleVideo = null }
        ) {
          Text("Cancel")
        }
      }
    )
  }

  // Delete Confirmation Dialog
  pendingDeleteVideo?.let { target ->
    var deleteError by remember(target.id) { mutableStateOf<String?>(null) }
    AlertDialog(
      onDismissRequest = {
        if (!isSubmittingMutation) {
          pendingDeleteVideo = null
          deleteError = null
        }
      },
      title = { Text("Delete Clinical Video?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text("Permanently delete \"${target.title}\" from the Clinical Skills Video Library? This removes the Firestore record (your file in Google Drive is unaffected).")
          if (isSubmittingMutation) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.testTag("admin_clinical_delete_progress")
            ) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
              Text(
                text = "Deleting from Cloud Firestore and verifying removal…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
          if (!deleteError.isNullOrBlank()) {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth().testTag("admin_clinical_delete_error")
            ) {
              Text(
                text = deleteError.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(10.dp)
              )
            }
          }
        }
      },
      confirmButton = {
        Button(
          enabled = !isSubmittingMutation,
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
          onClick = {
            coroutineScope.launch {
              isSubmittingMutation = true
              deleteError = null
              val res = viewModel.deleteClinicalSkillVideoSuspend(target.id)
              isSubmittingMutation = false
              if (res.isSuccess) {
                pendingDeleteVideo = null
                deleteError = null
                onActionMessage("Deleted clinical skill video: ${target.title}")
              } else {
                val msg = res.exceptionOrNull()?.message ?: "Unable to delete clinical skill video. Please tap Retry."
                deleteError = msg
                onActionMessage(msg)
              }
            }
          },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_clinical_confirm_delete_button")
        ) {
          if (isSubmittingMutation) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onError
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Deleting…")
          } else {
            Text(if (deleteError != null) "Retry Delete" else "Delete")
          }
        }
      },
      dismissButton = {
        TextButton(
          enabled = !isSubmittingMutation,
          onClick = {
            pendingDeleteVideo = null
            deleteError = null
          },
          modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
          Text("Cancel")
        }
      }
    )
  }
}

@Composable
private fun AdminClinicalStatChip(label: String) {
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.surfaceVariant
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      fontWeight = FontWeight.SemiBold,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
    )
  }
}

@Composable
private fun AdminClinicalSkillItemCard(
  video: ClinicalSkillVideo,
  enabled: Boolean,
  onEdit: () -> Unit,
  onToggleStatus: () -> Unit,
  onDelete: () -> Unit
) {
  Card(
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("admin_clinical_card_${video.id}")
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
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
          Text(
            text = video.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
          )
          Text(
            text = "${video.specialtyEnum?.displayName ?: video.specialty} • ${video.procedureCategory}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
          )
          Text(
            text = "Procedure: ${video.procedureName} • Sem ${video.semesters.joinToString(", ")}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = if (video.isPublished) {
            MaterialTheme.colorScheme.primaryContainer
          } else {
            MaterialTheme.colorScheme.tertiaryContainer
          }
        ) {
          Text(
            text = video.status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (video.isPublished) {
              MaterialTheme.colorScheme.onPrimaryContainer
            } else {
              MaterialTheme.colorScheme.onTertiaryContainer
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }
      }

      Text(
        text = "Drive Check: ${video.verificationStatus.label}",
        style = MaterialTheme.typography.labelSmall,
        color = when (video.verificationStatus) {
          VideoVerificationStatus.ACCESSIBLE -> MaterialTheme.colorScheme.primary
          VideoVerificationStatus.PRIVATE_OR_RESTRICTED,
          VideoVerificationStatus.NOT_FOUND,
          VideoVerificationStatus.QUOTA_OR_RATE_LIMITED,
          VideoVerificationStatus.UNAVAILABLE,
          VideoVerificationStatus.INVALID_LINK -> MaterialTheme.colorScheme.error
          else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        OutlinedButton(
          onClick = onEdit,
          enabled = enabled,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("admin_clinical_edit_${video.id}")
        ) {
          Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Edit", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
          onClick = onToggleStatus,
          enabled = enabled,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("admin_clinical_toggle_status_${video.id}")
        ) {
          Text(
            text = if (video.isPublished) "Unpublish" else "Publish",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
        IconButton(
          onClick = onDelete,
          enabled = enabled,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("admin_clinical_delete_${video.id}")
        ) {
          Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = "Delete ${video.title}",
            tint = MaterialTheme.colorScheme.error
          )
        }
      }
    }
  }
}

@Composable
private fun AdminClinicalSkillEditorDialog(
  initialVideo: ClinicalSkillVideo?,
  existingVideos: List<ClinicalSkillVideo>,
  isSaving: Boolean,
  onVerifyVideoLink: suspend (String) -> DriveVideoAccessibilityResult,
  onDismiss: () -> Unit,
  onSave: (ClinicalSkillVideoInput) -> Unit
) {
  val coroutineScope = rememberCoroutineScope()

  var selectedSpecialty by remember(initialVideo) {
    mutableStateOf(initialVideo?.specialtyEnum ?: ClinicalSpecialty.NURSING_FOUNDATION)
  }
  val presetCategories = remember(selectedSpecialty, existingVideos) {
    ClinicalSkillsCatalog.categoriesForSpecialty(selectedSpecialty, existingVideos)
  }
  var procedureCategory by remember(initialVideo) {
    mutableStateOf(
      initialVideo?.procedureCategory?.ifBlank { null }
        ?: selectedSpecialty.procedureCategories.first()
    )
  }
  var title by remember(initialVideo) { mutableStateOf(initialVideo?.title.orEmpty()) }
  var procedureName by remember(initialVideo) { mutableStateOf(initialVideo?.procedureName.orEmpty()) }
  var description by remember(initialVideo) { mutableStateOf(initialVideo?.description.orEmpty()) }
  var objectivesText by remember(initialVideo) {
    mutableStateOf(initialVideo?.learningObjectives?.joinToString("\n").orEmpty())
  }
  var precautions by remember(initialVideo) { mutableStateOf(initialVideo?.precautions.orEmpty()) }
  var selectedSemesters by remember(initialVideo) {
    mutableStateOf(initialVideo?.semesters?.toSet()?.takeIf { it.isNotEmpty() } ?: setOf(1))
  }
  var googleDriveLink by remember(initialVideo) { mutableStateOf(initialVideo?.sourceUrl.orEmpty()) }
  var verificationStatus by remember(initialVideo) {
    mutableStateOf(initialVideo?.verificationStatus ?: VideoVerificationStatus.UNVERIFIED)
  }
  var verificationMessage by remember(initialVideo) {
    mutableStateOf<String?>(null)
  }
  var isCheckingLink by remember { mutableStateOf(false) }
  var validationError by remember { mutableStateOf<String?>(null) }

  val liveParse = remember(googleDriveLink) {
    GoogleDriveVideoHelper.parseGoogleDriveVideoLink(googleDriveLink)
  }

  fun submit(targetStatus: ClinicalSkillStatus) {
    validationError = null
    if (title.trim().length < 3) {
      validationError = "Please enter a video title (at least 3 characters)."
      return
    }
    if (procedureCategory.trim().isEmpty()) {
      validationError = "Please enter or select a procedure category."
      return
    }
    if (procedureName.trim().length < 2) {
      validationError = "Please enter a procedure name."
      return
    }
    if (description.trim().length < 10) {
      validationError = "Please enter a clear procedure description (at least 10 characters)."
      return
    }
    if (selectedSemesters.isEmpty()) {
      validationError = "Select at least one semester (1–8)."
      return
    }
    if (!liveParse.isValidFormat) {
      validationError = liveParse.message
      return
    }

    val objectivesList = objectivesText
      .lines()
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .take(20)

    onSave(
      ClinicalSkillVideoInput(
        id = initialVideo?.id,
        title = title.trim(),
        specialty = selectedSpecialty.id,
        procedureCategory = procedureCategory.trim(),
        procedureName = procedureName.trim(),
        description = description.trim(),
        learningObjectives = objectivesList,
        precautions = precautions.trim(),
        semesters = selectedSemesters.sorted(),
        googleDriveLink = googleDriveLink.trim(),
        verificationStatus = if (verificationStatus == VideoVerificationStatus.UNVERIFIED) {
          VideoVerificationStatus.LINK_FORMAT_VALID
        } else {
          verificationStatus
        },
        status = targetStatus
      )
    )
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = MaterialTheme.colorScheme.surface,
      modifier = Modifier
        .fillMaxWidth(0.95f)
        .widthIn(max = 640.dp)
        .fillMaxHeight(0.92f)
        .testTag("admin_clinical_editor_dialog")
    ) {
      Column(modifier = Modifier.fillMaxSize()) {
        // Dialog Header
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = if (initialVideo == null) "Add Clinical Skills Video" else "Edit Clinical Skills Video",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
          )
          IconButton(
            onClick = onDismiss,
            enabled = !isSaving,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(Icons.Rounded.Close, contentDescription = "Close editor")
          }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Form Body
        Column(
          modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          if (!validationError.isNullOrBlank()) {
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = MaterialTheme.colorScheme.errorContainer,
              modifier = Modifier.fillMaxWidth()
            ) {
              Text(
                text = validationError.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(12.dp)
              )
            }
          }

          // 1. Specialty Selector
          Text(
            text = "Clinical Specialty *",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
          )
          LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ClinicalSpecialty.allSpecialties, key = { it.id }) { spec ->
              FilterChip(
                selected = selectedSpecialty == spec,
                onClick = {
                  selectedSpecialty = spec
                  if (procedureCategory.isBlank() ||
                    ClinicalSpecialty.allSpecialties.any { it.procedureCategories.contains(procedureCategory) }
                  ) {
                    procedureCategory = spec.procedureCategories.first()
                  }
                },
                label = { Text(spec.shortName) },
                modifier = Modifier.testTag("admin_clinical_editor_specialty_${spec.id}")
              )
            }
          }

          // 2. Procedure Category (preset chips + editable field)
          Text(
            text = "Procedure Category *",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
          )
          LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(presetCategories) { cat ->
              FilterChip(
                selected = procedureCategory.equals(cat, ignoreCase = true),
                onClick = { procedureCategory = cat },
                label = { Text(cat) }
              )
            }
          }
          OutlinedTextField(
            value = procedureCategory,
            onValueChange = { procedureCategory = it },
            label = { Text("Procedure Category Name") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_clinical_category_input")
          )

          // 3. Title & Procedure Name
          OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("Video Title *") },
            placeholder = { Text("e.g., Intravenous Cannulation Step-by-Step") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_clinical_title_input")
          )

          OutlinedTextField(
            value = procedureName,
            onValueChange = { procedureName = it },
            label = { Text("Procedure Name *") },
            placeholder = { Text("e.g., Peripheral IV Cannulation") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_clinical_procedure_input")
          )

          // 4. Description
          OutlinedTextField(
            value = description,
            onValueChange = { description = it },
            label = { Text("Description *") },
            minLines = 3,
            maxLines = 5,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_clinical_description_input")
          )

          // 5. Learning Objectives
          OutlinedTextField(
            value = objectivesText,
            onValueChange = { objectivesText = it },
            label = { Text("Learning Objectives (one per line)") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_clinical_objectives_input")
          )

          // 6. Optional Precautions
          OutlinedTextField(
            value = precautions,
            onValueChange = { precautions = it },
            label = { Text("Clinical Precautions & Safety (optional)") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_clinical_precautions_input")
          )

          // 7. Semesters (1..8)
          Text(
            text = "Target Semesters (1–8) *",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
          )
          LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ClinicalSkillsCatalog.semesters) { sem ->
              val isSelected = selectedSemesters.contains(sem)
              FilterChip(
                selected = isSelected,
                onClick = {
                  selectedSemesters = if (isSelected && selectedSemesters.size > 1) {
                    selectedSemesters - sem
                  } else {
                    selectedSemesters + sem
                  }
                },
                label = { Text("Sem $sem") },
                modifier = Modifier.testTag("admin_clinical_editor_sem_$sem")
              )
            }
          }

          // 8. Google Drive Video Link + Explicit Syntax vs Live Accessibility Check
          Text(
            text = "Google Drive Video Share Link *",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
          )
          OutlinedTextField(
            value = googleDriveLink,
            onValueChange = {
              googleDriveLink = it
              // Reset live accessibility status whenever link text changes
              verificationStatus = VideoVerificationStatus.UNVERIFIED
              verificationMessage = null
            },
            label = { Text("https://drive.google.com/file/d/FILE_ID/view?usp=sharing") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_clinical_drive_link_input")
          )

          // Separate Syntax Status vs Live Accessibility Status
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (liveParse.isValidFormat) {
              MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
            } else if (googleDriveLink.isNotBlank()) {
              MaterialTheme.colorScheme.errorContainer
            } else {
              MaterialTheme.colorScheme.surfaceVariant
            },
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Text(
                text = "Link Syntax Check: ${if (liveParse.isValidFormat) "Valid Google Drive File ID (${liveParse.driveFileId})" else liveParse.message}",
                style = MaterialTheme.typography.labelSmall,
                color = if (!liveParse.isValidFormat && googleDriveLink.isNotBlank()) {
                  MaterialTheme.colorScheme.onErrorContainer
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                }
              )
              Text(
                text = "Live Accessibility Check: ${verificationStatus.label}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = when (verificationStatus) {
                  VideoVerificationStatus.ACCESSIBLE -> MaterialTheme.colorScheme.primary
                  VideoVerificationStatus.PRIVATE_OR_RESTRICTED,
                  VideoVerificationStatus.NOT_FOUND,
                  VideoVerificationStatus.QUOTA_OR_RATE_LIMITED,
                  VideoVerificationStatus.UNAVAILABLE,
                  VideoVerificationStatus.INVALID_LINK -> MaterialTheme.colorScheme.error
                  else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.testTag("admin_clinical_verification_status_label")
              )
              if (!verificationMessage.isNullOrBlank()) {
                Text(
                  text = verificationMessage.orEmpty(),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }

          OutlinedButton(
            onClick = {
              coroutineScope.launch {
                isCheckingLink = true
                verificationStatus = VideoVerificationStatus.CHECKING
                verificationMessage = "Checking Google Drive video preview accessibility…"
                val res = onVerifyVideoLink(googleDriveLink)
                verificationStatus = res.status
                verificationMessage = res.message
                isCheckingLink = false
              }
            },
            enabled = liveParse.isValidFormat && !isCheckingLink && !isSaving,
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("admin_clinical_check_link_button")
          ) {
            if (isCheckingLink) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              Spacer(modifier = Modifier.width(8.dp))
              Text("Checking Google Drive Video…")
            } else {
              Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("Check Video Accessibility")
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Dialog Footer Actions (Save Draft / Publish)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          OutlinedButton(
            onClick = { submit(ClinicalSkillStatus.DRAFT) },
            enabled = !isSaving && !isCheckingLink,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("admin_clinical_save_draft_button")
          ) {
            Text("Save Draft")
          }
          Button(
            onClick = { submit(ClinicalSkillStatus.PUBLISHED) },
            enabled = !isSaving && !isCheckingLink,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("admin_clinical_publish_button")
          ) {
            if (isSaving) {
              CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary
              )
              Spacer(modifier = Modifier.width(6.dp))
            }
            Text("Publish")
          }
        }
      }
    }
  }
}
