package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.DriveAccessibilityResult
import com.example.data.GoogleDriveLinkHelper
import com.example.data.PdfVerificationStatus
import com.example.data.SyllabusInput
import com.example.data.model.NursingCategory
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusProvenance
import com.example.data.model.SyllabusStatus
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

private enum class AdminSyllabusFilter {
  ALL,
  BSC,
  MSC,
  NP,
  PUBLISHED,
  DRAFT
}

@Composable
fun AdminSyllabusSection(
  syllabusEntries: List<SyllabusEntry>,
  isLoading: Boolean,
  errorMessage: String?,
  onRefresh: () -> Unit,
  onSaveEntry: suspend (SyllabusInput) -> Result<SyllabusEntry>,
  onSetStatus: suspend (String, SyllabusStatus) -> Result<SyllabusEntry>,
  onDeleteEntry: suspend (String) -> Result<Unit>,
  onFeedback: (message: String, isError: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  categories: List<NursingCategory> = emptyList(),
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult = {
    GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(it)
  }
) {
  val scope = rememberCoroutineScope()

  var searchQuery by remember { mutableStateOf("") }
  var activeFilter by remember { mutableStateOf(AdminSyllabusFilter.ALL) }

  var showEditorDialog by remember { mutableStateOf(false) }
  var editingEntry by remember { mutableStateOf<SyllabusEntry?>(null) }

  var pendingUnpublishEntry by remember { mutableStateOf<SyllabusEntry?>(null) }
  var pendingDeleteEntry by remember { mutableStateOf<SyllabusEntry?>(null) }
  var busyEntryId by remember { mutableStateOf<String?>(null) }

  val publishedCount = remember(syllabusEntries) {
    syllabusEntries.count { it.status == SyllabusStatus.PUBLISHED }
  }
  val draftCount = remember(syllabusEntries) {
    syllabusEntries.count { it.status == SyllabusStatus.DRAFT }
  }
  val withPdfCount = remember(syllabusEntries) {
    syllabusEntries.count { it.hasValidPdf }
  }

  val filteredEntries = remember(syllabusEntries, searchQuery, activeFilter) {
    val q = searchQuery.trim()
    syllabusEntries.filter { entry ->
      val matchesFilter = when (activeFilter) {
        AdminSyllabusFilter.ALL -> true
        AdminSyllabusFilter.BSC -> entry.programme == SyllabusProgrammeType.BSC
        AdminSyllabusFilter.MSC -> entry.programme == SyllabusProgrammeType.MSC
        AdminSyllabusFilter.NP -> entry.programme == SyllabusProgrammeType.NP
        AdminSyllabusFilter.PUBLISHED -> entry.status == SyllabusStatus.PUBLISHED
        AdminSyllabusFilter.DRAFT -> entry.status == SyllabusStatus.DRAFT
      }
      val matchesSearch = q.isEmpty() ||
        entry.title.contains(q, ignoreCase = true) ||
        entry.programme.label.contains(q, ignoreCase = true) ||
        entry.course.contains(q, ignoreCase = true) ||
        entry.university.contains(q, ignoreCase = true) ||
        entry.subject.contains(q, ignoreCase = true) ||
        entry.specialty.contains(q, ignoreCase = true) ||
        entry.periodLabel.contains(q, ignoreCase = true) ||
        entry.description.contains(q, ignoreCase = true) ||
        (entry.driveFileId?.contains(q, ignoreCase = true) == true)
      matchesFilter && matchesSearch
    }
  }

  if (showEditorDialog) {
    AdminSyllabusDialog(
      existingEntry = editingEntry,
      onSaveEntry = onSaveEntry,
      onSaved = { saved, isEdit ->
        showEditorDialog = false
        editingEntry = null
        val actionLabel = if (isEdit) "Updated" else "Saved"
        onFeedback("$actionLabel \"${saved.title}\" (${saved.status.name}).", false)
      },
      onDismiss = {
        showEditorDialog = false
        editingEntry = null
      },
      categories = categories,
      onVerifyDriveLink = onVerifyDriveLink
    )
  }

  pendingUnpublishEntry?.let { target ->
    AlertDialog(
      onDismissRequest = { if (busyEntryId == null) pendingUnpublishEntry = null },
      modifier = Modifier.testTag("admin_confirm_unpublish_syllabus_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.VisibilityOff,
          contentDescription = null,
          tint = AmberAlert
        )
      },
      title = { Text("Unpublish Syllabus Entry?") },
      text = {
        Text(
          "\"${target.title}\" will be moved back to DRAFT and hidden immediately from Students and Educators."
        )
      },
      confirmButton = {
        Button(
          enabled = busyEntryId == null,
          onClick = {
            val syllabusId = target.id
            busyEntryId = syllabusId
            scope.launch {
              val res = onSetStatus(syllabusId, SyllabusStatus.DRAFT)
              busyEntryId = null
              pendingUnpublishEntry = null
              if (res.isSuccess) {
                onFeedback("Unpublished \"${target.title}\" to DRAFT.", false)
              } else {
                onFeedback(res.exceptionOrNull()?.message ?: "Failed to unpublish syllabus.", true)
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = AmberAlert),
          modifier = Modifier.testTag("admin_confirm_unpublish_syllabus_btn")
        ) {
          Text("Unpublish")
        }
      },
      dismissButton = {
        TextButton(
          enabled = busyEntryId == null,
          onClick = { pendingUnpublishEntry = null }
        ) {
          Text("Cancel")
        }
      }
    )
  }

  pendingDeleteEntry?.let { target ->
    var deleteError by remember(target.id) { mutableStateOf<String?>(null) }
    val isDeleting = busyEntryId == target.id
    AlertDialog(
      onDismissRequest = {
        if (busyEntryId == null) {
          pendingDeleteEntry = null
          deleteError = null
        }
      },
      modifier = Modifier.testTag("admin_confirm_delete_syllabus_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.DeleteForever,
          contentDescription = null,
          tint = RoseAlert
        )
      },
      title = { Text("Remove Syllabus Entry?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            "Permanently delete \"${target.title}\" from Cloud Firestore (/syllabus/${target.id})? Your file in Google Drive is unaffected."
          )
          if (isDeleting) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.testTag("admin_syllabus_delete_progress")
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
              modifier = Modifier.fillMaxWidth().testTag("admin_syllabus_delete_error")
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
          enabled = busyEntryId == null,
          onClick = {
            val syllabusId = target.id
            busyEntryId = syllabusId
            deleteError = null
            scope.launch {
              val res = onDeleteEntry(syllabusId)
              busyEntryId = null
              if (res.isSuccess) {
                pendingDeleteEntry = null
                deleteError = null
                onFeedback("Removed syllabus entry \"${target.title}\".", false)
              } else {
                val msg = res.exceptionOrNull()?.message ?: "Failed to remove syllabus. Please tap Retry."
                deleteError = msg
                onFeedback(msg, true)
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_confirm_delete_syllabus_btn")
        ) {
          if (isDeleting) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onError
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Removing…")
          } else {
            Text(if (deleteError != null) "Retry Remove" else "Remove")
          }
        }
      },
      dismissButton = {
        TextButton(
          enabled = busyEntryId == null,
          onClick = {
            pendingDeleteEntry = null
            deleteError = null
          },
          modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
          Text("Cancel")
        }
      }
    )
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("admin_syllabus_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    item(key = "syllabus_header_card") {
      Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = CardDefaults.outlinedCardBorder()
      ) {
        Column(
          modifier = Modifier.padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Syllabus Management",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Published: $publishedCount • Drafts: $draftCount • PDF Links: $withPdfCount",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            IconButton(
              onClick = onRefresh,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("admin_syllabus_refresh_btn")
            ) {
              Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Refresh Syllabus",
                tint = MaterialTheme.colorScheme.primary
              )
            }
          }

          Button(
            onClick = {
              editingEntry = null
              showEditorDialog = true
            },
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_add_syllabus_btn"),
            shape = RoundedCornerShape(10.dp)
          ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Add Syllabus", fontWeight = FontWeight.Bold)
          }
        }
      }
    }

    item(key = "syllabus_search_bar") {
      OutlinedTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        placeholder = { Text("Search syllabus by title, programme, semester, or specialty...") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
          if (searchQuery.isNotEmpty()) {
            IconButton(onClick = { searchQuery = "" }) {
              Icon(Icons.Default.Clear, contentDescription = "Clear search")
            }
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_syllabus_search_field"),
        shape = RoundedCornerShape(10.dp),
        singleLine = true
      )
    }

    item(key = "syllabus_filter_chips") {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        FilterChip(
          selected = activeFilter == AdminSyllabusFilter.ALL,
          onClick = { activeFilter = AdminSyllabusFilter.ALL },
          label = { Text("All (${syllabusEntries.size})", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_syllabus_filter_all")
        )
        FilterChip(
          selected = activeFilter == AdminSyllabusFilter.BSC,
          onClick = { activeFilter = AdminSyllabusFilter.BSC },
          label = { Text("B.Sc.", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_syllabus_filter_bsc")
        )
        FilterChip(
          selected = activeFilter == AdminSyllabusFilter.MSC,
          onClick = { activeFilter = AdminSyllabusFilter.MSC },
          label = { Text("M.Sc.", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_syllabus_filter_msc")
        )
        FilterChip(
          selected = activeFilter == AdminSyllabusFilter.NP,
          onClick = { activeFilter = AdminSyllabusFilter.NP },
          label = { Text("NP", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_syllabus_filter_np")
        )
        FilterChip(
          selected = activeFilter == AdminSyllabusFilter.PUBLISHED,
          onClick = { activeFilter = AdminSyllabusFilter.PUBLISHED },
          label = { Text("Published ($publishedCount)", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_syllabus_filter_published")
        )
        FilterChip(
          selected = activeFilter == AdminSyllabusFilter.DRAFT,
          onClick = { activeFilter = AdminSyllabusFilter.DRAFT },
          label = { Text("Drafts ($draftCount)", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_syllabus_filter_draft")
        )
      }
    }

    errorMessage?.let { err ->
      item(key = "syllabus_error_banner") {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_syllabus_error_banner"),
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f))
        ) {
          Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                text = "Firestore Syllabus Error",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
              )
            }
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer
            )
            OutlinedButton(
              onClick = onRefresh,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_syllabus_retry_btn")
            ) {
              Text("Retry Loading Syllabus")
            }
          }
        }
      }
    }

    if (isLoading && syllabusEntries.isEmpty()) {
      item(key = "syllabus_loading") {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .padding(28.dp),
          contentAlignment = Alignment.Center
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(10.dp))
            Text(
              text = "Loading syllabus records from Cloud Firestore...",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    } else if (filteredEntries.isEmpty()) {
      item(key = "syllabus_empty_state") {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_syllabus_empty_state"),
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = CardDefaults.outlinedCardBorder()
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.School,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.outline,
              modifier = Modifier.size(36.dp)
            )
            Text(
              text = if (syllabusEntries.isEmpty()) {
                "No Cloud Syllabus Records Yet"
              } else {
                "No Syllabus Entries Match Filter"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = if (syllabusEntries.isEmpty()) {
                "Use \"Add Syllabus\" above to configure B.Sc. Nursing semesters, M.Sc. Nursing specializations, or Nursing Practitioner tracks with optional PDF links."
              } else {
                "Adjust your search term or filter to inspect other syllabus entries."
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    } else {
      items(filteredEntries, key = { it.id }) { entry ->
        AdminSyllabusCard(
          entry = entry,
          isBusy = busyEntryId == entry.id,
          onEdit = {
            editingEntry = entry
            showEditorDialog = true
          },
          onTogglePublish = {
            if (entry.isPublished) {
              pendingUnpublishEntry = entry
            } else {
              busyEntryId = entry.id
              scope.launch {
                val res = onSetStatus(entry.id, SyllabusStatus.PUBLISHED)
                busyEntryId = null
                if (res.isSuccess) {
                  onFeedback("Published \"${entry.title}\" to Students and Educators.", false)
                } else {
                  onFeedback(res.exceptionOrNull()?.message ?: "Failed to publish syllabus.", true)
                }
              }
            }
          },
          onRemove = { pendingDeleteEntry = entry }
        )
      }
      item(key = "admin_syllabus_footer_spacer") {
        Spacer(
          modifier = Modifier
            .fillMaxWidth()
            .height(16.dp)
            .testTag("admin_syllabus_footer_spacer")
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminSyllabusCard(
  entry: SyllabusEntry,
  isBusy: Boolean,
  onEdit: () -> Unit,
  onTogglePublish: () -> Unit,
  onRemove: () -> Unit
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("admin_syllabus_card_${entry.id}"),
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        val isPublished = entry.isPublished
        Surface(
          color = if (isPublished) SageAccent.copy(alpha = 0.14f) else AmberAlert.copy(alpha = 0.16f),
          shape = RoundedCornerShape(4.dp)
        ) {
          Text(
            text = entry.status.name,
            color = if (isPublished) SageAccent else AmberAlert,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
          )
        }

        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          shape = RoundedCornerShape(4.dp)
        ) {
          Text(
            text = "${entry.programme.shortLabel} • ${entry.periodLabel}",
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
          )
        }

        if (entry.isGoogleDriveDocument) {
          val vColor = when (entry.verificationStatus) {
            PdfVerificationStatus.PDF_VERIFIED -> SageAccent
            PdfVerificationStatus.ACCESS_DENIED,
            PdfVerificationStatus.LINK_NOT_FOUND,
            PdfVerificationStatus.DOWNLOAD_RESTRICTED,
            PdfVerificationStatus.INVALID_LINK,
            PdfVerificationStatus.UNSUPPORTED_RESPONSE -> RoseAlert
            else -> TealPrimary
          }
          Surface(
            color = vColor.copy(alpha = 0.14f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = "Drive PDF • ${entry.verificationStatus.label}",
              color = vColor,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
          }
        } else {
          Surface(
            color = if (entry.hasValidPdf) {
              MaterialTheme.colorScheme.primaryContainer
            } else {
              MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = if (entry.hasValidPdf) "PDF Available" else "PDF not available",
              color = if (entry.hasValidPdf) {
                MaterialTheme.colorScheme.onPrimaryContainer
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
          }
        }

        if (entry.provenance != SyllabusProvenance.UNSPECIFIED) {
          val provColor = when (entry.provenance) {
            SyllabusProvenance.OFFICIAL_INC -> SageAccent
            SyllabusProvenance.UNIVERSITY_SPECIFIC -> TealPrimary
            SyllabusProvenance.UNOFFICIAL_OUTLINE -> AmberAlert
            SyllabusProvenance.UNSPECIFIED -> MaterialTheme.colorScheme.onSurfaceVariant
          }
          Surface(
            color = provColor.copy(alpha = 0.14f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = entry.provenance.shortLabel,
              color = provColor,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
          }
        }
      }

      Text(
        text = entry.title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
      )

      val metaLine = listOfNotNull(
        entry.university.takeIf { it.isNotBlank() },
        entry.academicSession.takeIf { it.isNotBlank() },
        entry.subject.takeIf { it.isNotBlank() },
        entry.specialty.takeIf { it.isNotBlank() }?.let { "Specialty: $it" },
        entry.driveFileId?.takeIf { it.isNotBlank() }?.let { "Drive ID: $it" }
      ).joinToString(" • ")

      if (metaLine.isNotBlank()) {
        Text(
          text = metaLine,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
      }

      if (entry.description.isNotBlank()) {
        Text(
          text = entry.description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
      }

      HorizontalDivider(
        modifier = Modifier.padding(top = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
      )

      BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackActions = maxWidth < 340.dp
        if (stackActions) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              OutlinedButton(
                enabled = !isBusy,
                onClick = onEdit,
                modifier = Modifier
                  .weight(1f)
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_edit_syllabus_${entry.id}"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                shape = RoundedCornerShape(8.dp)
              ) {
                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                  "Edit",
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 2,
                  textAlign = TextAlign.Center,
                  overflow = TextOverflow.Ellipsis
                )
              }

              OutlinedButton(
                enabled = !isBusy,
                onClick = onRemove,
                border = BorderStroke(1.dp, RoseAlert.copy(alpha = 0.6f)),
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_delete_syllabus_${entry.id}"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                shape = RoundedCornerShape(8.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.Delete,
                  contentDescription = "Remove ${entry.title}",
                  tint = RoseAlert,
                  modifier = Modifier.size(18.dp)
                )
              }
            }

            Button(
              enabled = !isBusy,
              onClick = onTogglePublish,
              colors = ButtonDefaults.buttonColors(
                containerColor = if (entry.isPublished) AmberAlert else SageAccent
              ),
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_toggle_publish_syllabus_${entry.id}"),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(
                imageVector = if (entry.isPublished) Icons.Default.VisibilityOff else Icons.Default.Publish,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = if (entry.isPublished) "Unpublish" else "Publish",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            OutlinedButton(
              enabled = !isBusy,
              onClick = onEdit,
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_edit_syllabus_${entry.id}"),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                "Edit",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis
              )
            }

            Button(
              enabled = !isBusy,
              onClick = onTogglePublish,
              colors = ButtonDefaults.buttonColors(
                containerColor = if (entry.isPublished) AmberAlert else SageAccent
              ),
              modifier = Modifier
                .weight(1.25f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_toggle_publish_syllabus_${entry.id}"),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(
                imageVector = if (entry.isPublished) Icons.Default.VisibilityOff else Icons.Default.Publish,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (entry.isPublished) "Unpublish" else "Publish",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis
              )
            }

            OutlinedButton(
              enabled = !isBusy,
              onClick = onRemove,
              border = BorderStroke(1.dp, RoseAlert.copy(alpha = 0.6f)),
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_delete_syllabus_${entry.id}"),
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Remove ${entry.title}",
                tint = RoseAlert,
                modifier = Modifier.size(18.dp)
              )
            }
          }
        }
      }
    }
  }
}
