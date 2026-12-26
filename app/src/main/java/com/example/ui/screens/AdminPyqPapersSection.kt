package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.BookDownloadManager
import com.example.data.BookDownloadState
import com.example.data.BookDownloadStatus
import com.example.data.DriveAccessibilityResult
import com.example.data.GoogleDriveLinkHelper
import com.example.data.PdfVerificationStatus
import com.example.data.PyqCatalog
import com.example.data.model.PreviousYearPaper
import com.example.data.model.PreviousYearPaperInput
import com.example.data.model.PreviousYearPaperStatus
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class AdminPyqFilter {
  ALL,
  DRAFT,
  VERIFIED,
  PUBLISHED,
  JAMMU,
  KASHMIR,
  IUST
}

private data class PyqFormSnapshot(
  val universityId: String,
  val semester: Int,
  val subjectId: String,
  val examYear: Int,
  val title: String,
  val driveFileId: String
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminPyqPapersSection(
  papers: List<PreviousYearPaper>,
  isLoading: Boolean,
  errorMessage: String?,
  isVerifiedAdmin: Boolean,
  downloadStates: Map<String, BookDownloadState> = emptyMap(),
  onRefresh: () -> Unit,
  onSavePaper: suspend (PreviousYearPaperInput) -> Result<PreviousYearPaper>,
  onSetStatus: suspend (String, PreviousYearPaperStatus) -> Result<PreviousYearPaper>,
  onDeletePaper: suspend (String) -> Result<Unit>,
  onOpenPdf: (String) -> Unit = {},
  onDownloadPdf: (PreviousYearPaper) -> Unit = {},
  onCancelDownload: (String) -> Unit = {},
  onFeedback: (message: String, isError: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult = {
    GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(it)
  }
) {
  // Defense-in-depth access control guard: only verified active admins may view/use PYQ upload tools
  if (!isVerifiedAdmin) {
    Box(
      modifier = modifier
        .fillMaxSize()
        .padding(24.dp)
        .testTag("admin_pyq_access_denied"),
      contentAlignment = Alignment.Center
    ) {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.size(40.dp)
          )
          Text(
            text = "Verified Administrator Access Required",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer,
            textAlign = TextAlign.Center
          )
          Text(
            text = "Only verified active administrators can upload, publish, unpublish, or delete Previous Year Question Papers.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            textAlign = TextAlign.Center
          )
        }
      }
    }
    return
  }

  val scope = rememberCoroutineScope()

  var searchQuery by remember { mutableStateOf("") }
  var activeFilter by remember { mutableStateOf(AdminPyqFilter.ALL) }
  var showEditorDialog by remember { mutableStateOf(false) }
  var editingPaper by remember { mutableStateOf<PreviousYearPaper?>(null) }
  var pendingUnpublishPaper by remember { mutableStateOf<PreviousYearPaper?>(null) }
  var pendingDeletePaper by remember { mutableStateOf<PreviousYearPaper?>(null) }
  var busyPaperId by remember { mutableStateOf<String?>(null) }

  val publishedCount = remember(papers) { papers.count { it.isPublished } }
  val verifiedCount = remember(papers) { papers.count { it.isVerified } }
  val draftCount = remember(papers) { papers.count { it.isDraft } }

  val filteredPapers = remember(papers, searchQuery, activeFilter) {
    val q = searchQuery.trim()
    papers.filter { paper ->
      val matchesFilter = when (activeFilter) {
        AdminPyqFilter.ALL -> true
        AdminPyqFilter.DRAFT -> paper.isDraft
        AdminPyqFilter.VERIFIED -> paper.isVerified
        AdminPyqFilter.PUBLISHED -> paper.isPublished
        AdminPyqFilter.JAMMU -> paper.universityId == PyqCatalog.UNIVERSITY_JAMMU_ID
        AdminPyqFilter.KASHMIR -> paper.universityId == PyqCatalog.UNIVERSITY_KASHMIR_ID
        AdminPyqFilter.IUST -> paper.universityId == PyqCatalog.UNIVERSITY_IUST_ID
      }
      val matchesSearch = q.isEmpty() ||
        paper.title.contains(q, ignoreCase = true) ||
        paper.universityName.contains(q, ignoreCase = true) ||
        paper.subjectName.contains(q, ignoreCase = true) ||
        paper.examYear.toString().contains(q) ||
        "semester ${paper.semester}".contains(q, ignoreCase = true) ||
        (paper.driveFileId?.contains(q, ignoreCase = true) == true)
      matchesFilter && matchesSearch
    }
  }

  if (showEditorDialog) {
    AdminPyqPaperEditorDialog(
      existingPaper = editingPaper,
      onSavePaper = onSavePaper,
      onPaperVerified = { verifiedPaper ->
        editingPaper = verifiedPaper
        onFeedback("Verified \"${verifiedPaper.title}\" (Admin-only). Ready to Publish.", false)
      },
      onSaved = { saved, isEdit ->
        showEditorDialog = false
        editingPaper = null
        val verb = when (saved.status) {
          PreviousYearPaperStatus.PUBLISHED -> "Published"
          PreviousYearPaperStatus.VERIFIED -> "Verified"
          PreviousYearPaperStatus.DRAFT -> if (isEdit) "Updated" else "Saved"
        }
        onFeedback("$verb \"${saved.title}\" (${saved.status.label}).", false)
      },
      onDismiss = {
        showEditorDialog = false
        editingPaper = null
      },
      onVerifyDriveLink = onVerifyDriveLink
    )
  }

  pendingUnpublishPaper?.let { target ->
    AlertDialog(
      onDismissRequest = { if (busyPaperId == null) pendingUnpublishPaper = null },
      modifier = Modifier.testTag("admin_pyq_confirm_unpublish_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.VisibilityOff,
          contentDescription = null,
          tint = AmberAlert
        )
      },
      title = { Text("Unpublish Question Paper?") },
      text = {
        Text(
          "\"${target.title}\" will be moved to Draft and hidden immediately from students under ${target.universityName} • Semester ${target.semester}."
        )
      },
      confirmButton = {
        Button(
          enabled = busyPaperId == null,
          onClick = {
            val paperId = target.id
            busyPaperId = paperId
            scope.launch {
              val res = try {
                onSetStatus(paperId, PreviousYearPaperStatus.DRAFT)
              } finally {
                busyPaperId = null
                pendingUnpublishPaper = null
              }
              if (res.isSuccess) {
                onFeedback("Unpublished \"${target.title}\" to Draft.", false)
              } else {
                onFeedback(res.exceptionOrNull()?.message ?: "Failed to unpublish paper.", true)
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = AmberAlert),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_pyq_confirm_unpublish_btn")
        ) {
          Text("Unpublish")
        }
      },
      dismissButton = {
        TextButton(
          enabled = busyPaperId == null,
          onClick = { pendingUnpublishPaper = null },
          modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
          Text("Cancel")
        }
      }
    )
  }

  pendingDeletePaper?.let { target ->
    var deleteError by remember(target.id) { mutableStateOf<String?>(null) }
    val isDeleting = busyPaperId == target.id
    AlertDialog(
      onDismissRequest = {
        if (busyPaperId == null) {
          pendingDeletePaper = null
          deleteError = null
        }
      },
      modifier = Modifier.testTag("admin_pyq_confirm_delete_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.DeleteForever,
          contentDescription = null,
          tint = RoseAlert
        )
      },
      title = { Text("Delete Question Paper?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            "Permanently delete \"${target.title}\" (${target.universityName}, Semester ${target.semester}, ${target.examYear})? This removes the Firestore record (your file in Google Drive is unaffected)."
          )
          if (isDeleting) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.testTag("admin_pyq_delete_progress")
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
              modifier = Modifier.fillMaxWidth().testTag("admin_pyq_delete_error")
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
          enabled = busyPaperId == null,
          onClick = {
            val paperId = target.id
            busyPaperId = paperId
            deleteError = null
            scope.launch {
              val res = onDeletePaper(paperId)
              busyPaperId = null
              if (res.isSuccess) {
                pendingDeletePaper = null
                deleteError = null
                onFeedback("Deleted \"${target.title}\".", false)
              } else {
                val msg = res.exceptionOrNull()?.message ?: "Failed to delete paper. Please tap Retry."
                deleteError = msg
                onFeedback(msg, true)
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_pyq_confirm_delete_btn")
        ) {
          if (isDeleting) {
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
          enabled = busyPaperId == null,
          onClick = {
            pendingDeletePaper = null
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
      .testTag("admin_pyq_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // Header & Summary Card
    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = CardDefaults.outlinedCardBorder()
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Manage Previous Year Papers",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Firestore collection: previous_year_papers • Semesters 1–7",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            IconButton(
              onClick = onRefresh,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("admin_refresh_pyq_btn")
            ) {
              Icon(Icons.Default.Refresh, contentDescription = "Refresh Previous Year Papers")
            }
          }

          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            PyqStatChip(label = "Total: ${papers.size}", color = TealPrimary)
            PyqStatChip(label = "Draft: $draftCount", color = AmberAlert)
            PyqStatChip(label = "Verified: $verifiedCount", color = MaterialTheme.colorScheme.primary)
            PyqStatChip(label = "Published: $publishedCount", color = SageAccent)
          }

          Button(
            onClick = {
              editingPaper = null
              showEditorDialog = true
            },
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_add_pyq_btn"),
            shape = RoundedCornerShape(10.dp)
          ) {
            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Add Previous Year Paper", fontWeight = FontWeight.Bold)
          }
        }
      }
    }

    // Loading Bar
    if (isLoading) {
      item {
        LinearProgressIndicator(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_pyq_loading"),
          color = TealPrimary
        )
      }
    }

    // Error Banner (e.g., Firestore PERMISSION_DENIED or network issue)
    errorMessage?.let { err ->
      item {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_pyq_error_banner")
        ) {
          Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Icon(
              imageVector = Icons.Default.ErrorOutline,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onErrorContainer
            )
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Previous Year Papers Sync Error",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
              )
              Text(
                text = err,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer
              )
            }
            TextButton(
              onClick = onRefresh,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_pyq_retry_btn")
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

    // Search & Filter Bar
    item {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = searchQuery,
          onValueChange = { searchQuery = it },
          placeholder = { Text("Search by title, subject, university, or year...") },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search papers") },
          trailingIcon = {
            if (searchQuery.isNotEmpty()) {
              IconButton(onClick = { searchQuery = "" }) {
                Icon(Icons.Default.Clear, contentDescription = "Clear search")
              }
            }
          },
          singleLine = true,
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_pyq_search_field")
        )

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          listOf(
            AdminPyqFilter.ALL to "All (${papers.size})",
            AdminPyqFilter.DRAFT to "Draft ($draftCount)",
            AdminPyqFilter.VERIFIED to "Verified ($verifiedCount)",
            AdminPyqFilter.PUBLISHED to "Published ($publishedCount)",
            AdminPyqFilter.JAMMU to "University of Jammu",
            AdminPyqFilter.KASHMIR to "University of Kashmir",
            AdminPyqFilter.IUST to "IUST"
          ).forEach { (filter, label) ->
            FilterChip(
              selected = activeFilter == filter,
              onClick = { activeFilter = filter },
              label = { Text(label, maxLines = 1) },
              modifier = Modifier.testTag("admin_pyq_filter_${filter.name.lowercase()}")
            )
          }
        }
      }
    }

    // Empty State or Paper List
    if (filteredPapers.isEmpty()) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_pyq_empty_state"),
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = CardDefaults.outlinedCardBorder()
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Outlined.Description,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.outline,
              modifier = Modifier.size(44.dp)
            )
            Text(
              text = if (papers.isEmpty()) {
                "No previous year papers uploaded yet"
              } else {
                "No papers match your current filter"
              },
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
              textAlign = TextAlign.Center
            )
            Text(
              text = if (papers.isEmpty()) {
                "Use \"Add Previous Year Paper\" above to verify a Google Drive PDF link and publish it under University → Semester → Subject."
              } else {
                "Clear your search or switch filters to see all uploaded question papers."
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
          }
        }
      }
    } else {
      items(filteredPapers, key = { it.id }) { paper ->
        AdminPyqPaperCard(
          paper = paper,
          downloadState = downloadStates[paper.id],
          isBusy = busyPaperId == paper.id,
          onOpenPdf = { onOpenPdf(paper.id) },
          onDownloadPdf = { onDownloadPdf(paper) },
          onCancelDownload = { onCancelDownload(paper.id) },
          onEdit = {
            editingPaper = paper
            showEditorDialog = true
          },
          onToggleStatus = {
            if (paper.isPublished) {
              pendingUnpublishPaper = paper
            } else if (!paper.canBePublished) {
              onFeedback(
                "Verify paper details and Google Drive PDF link via Edit before publishing \"${paper.title}\".",
                true
              )
            } else {
              busyPaperId = paper.id
              scope.launch {
                val res = onSetStatus(paper.id, PreviousYearPaperStatus.PUBLISHED)
                busyPaperId = null
                if (res.isSuccess) {
                  onFeedback("Published \"${paper.title}\".", false)
                } else {
                  onFeedback(res.exceptionOrNull()?.message ?: "Failed to publish paper.", true)
                }
              }
            }
          },
          onDelete = { pendingDeletePaper = paper }
        )
      }
    }
  }
}

@Composable
private fun PyqStatChip(
  label: String,
  color: androidx.compose.ui.graphics.Color
) {
  Surface(
    color = color.copy(alpha = 0.14f),
    shape = RoundedCornerShape(8.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontWeight = FontWeight.Bold,
      color = color,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminPyqPaperCard(
  paper: PreviousYearPaper,
  downloadState: BookDownloadState?,
  isBusy: Boolean,
  onOpenPdf: () -> Unit,
  onDownloadPdf: () -> Unit,
  onCancelDownload: () -> Unit,
  onEdit: () -> Unit,
  onToggleStatus: () -> Unit,
  onDelete: () -> Unit
) {
  val isDownloaded = downloadState?.status == BookDownloadStatus.DOWNLOADED
  val isDownloading = downloadState?.status == BookDownloadStatus.DOWNLOADING
  val isFailed = downloadState?.status == BookDownloadStatus.FAILED

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("admin_pyq_card_${paper.id}"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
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
        val statusColor = when (paper.status) {
          PreviousYearPaperStatus.PUBLISHED -> SageAccent
          PreviousYearPaperStatus.VERIFIED -> TealPrimary
          PreviousYearPaperStatus.DRAFT -> AmberAlert
        }
        Surface(
          color = statusColor.copy(alpha = 0.16f),
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.testTag("admin_pyq_status_badge_${paper.id}")
        ) {
          Text(
            text = paper.status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = statusColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }

        if (!paper.isPublished) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.testTag("admin_pyq_visibility_badge_${paper.id}")
          ) {
            Text(
              text = "ADMIN ONLY",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
          }
        }

        Surface(
          color = if (paper.isPdfVerified) TealPrimary.copy(alpha = 0.14f) else RoseAlert.copy(alpha = 0.14f),
          shape = RoundedCornerShape(6.dp)
        ) {
          Text(
            text = if (paper.isPdfVerified) "PDF VERIFIED" else paper.verificationStatus.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (paper.isPdfVerified) TealPrimary else RoseAlert,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }

        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          shape = RoundedCornerShape(6.dp)
        ) {
          Text(
            text = "Semester ${paper.semester} • ${paper.examYear}",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }
      }

      Text(
        text = paper.title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
      )

      Text(
        text = "${paper.universityName} • ${paper.subjectName}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )

      if (!paper.driveFileId.isNullOrBlank()) {
        Text(
          text = "Google Drive ID: ${paper.driveFileId}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }

      if (isDownloading && downloadState != null) {
        val pct = downloadState.progressPercent
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          if (pct != null) {
            LinearProgressIndicator(
              progress = { downloadState.progress.coerceIn(0f, 1f) },
              modifier = Modifier.fillMaxWidth(),
              color = TealPrimary
            )
            Text(
              text = "Downloading $pct% (${BookDownloadManager.formatFileSize(downloadState.downloadedBytes)})",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = TealPrimary)
          }
        }
      }

      if (isFailed && !downloadState?.errorMessage.isNullOrBlank()) {
        Text(
          text = downloadState?.errorMessage ?: "Download failed.",
          style = MaterialTheme.typography.labelSmall,
          color = RoseAlert
        )
      }

      // Row 1: Open PDF & Download for Offline Reading
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Button(
          onClick = onOpenPdf,
          enabled = paper.hasValidPdf && !isBusy,
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_pyq_open_pdf_${paper.id}"),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(
            imageVector = if (isDownloaded) Icons.Default.OfflinePin else Icons.AutoMirrored.Filled.MenuBook,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = if (isDownloaded) "Read Offline" else "Open PDF",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }

        OutlinedButton(
          onClick = {
            when {
              isDownloading -> onCancelDownload()
              isDownloaded -> onOpenPdf()
              else -> onDownloadPdf()
            }
          },
          enabled = paper.hasValidPdf && !isBusy,
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_pyq_download_pdf_${paper.id}"),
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
              isDownloaded -> "Offline Ready"
              else -> "Download"
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      // Row 2: Edit, Publish/Unpublish, Delete
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        OutlinedButton(
          onClick = onEdit,
          enabled = !isBusy,
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_pyq_edit_${paper.id}"),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Edit", maxLines = 1)
        }

        OutlinedButton(
          onClick = onToggleStatus,
          enabled = !isBusy && (paper.isPublished || paper.canBePublished),
          modifier = Modifier
            .weight(1.2f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_pyq_toggle_status_${paper.id}"),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(
            imageVector = if (paper.isPublished) Icons.Default.VisibilityOff else Icons.Default.Publish,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(
            text = if (paper.isPublished) "Unpublish" else "Publish",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }

        IconButton(
          onClick = onDelete,
          enabled = !isBusy,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("admin_pyq_delete_${paper.id}")
        ) {
          Icon(
            imageVector = Icons.Default.Delete,
            contentDescription = "Delete ${paper.title}",
            tint = RoseAlert
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AdminPyqPaperEditorDialog(
  existingPaper: PreviousYearPaper?,
  onSavePaper: suspend (PreviousYearPaperInput) -> Result<PreviousYearPaper>,
  onPaperVerified: (PreviousYearPaper) -> Unit,
  onSaved: (PreviousYearPaper, Boolean) -> Unit,
  onDismiss: () -> Unit,
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult
) {
  val scope = rememberCoroutineScope()
  var persistedPaper by remember(existingPaper?.id) { mutableStateOf(existingPaper) }
  var didPersistInSession by remember(existingPaper?.id) { mutableStateOf(false) }
  val isEdit = persistedPaper != null

  var selectedUniversityId by remember(existingPaper?.id) {
    mutableStateOf(
      existingPaper?.universityId?.takeIf { PyqCatalog.findUniversityById(it) != null }
        ?: PyqCatalog.universities.first().id
    )
  }
  var universityMenuExpanded by remember { mutableStateOf(false) }

  var selectedSemester by remember(existingPaper?.id) {
    mutableStateOf(
      existingPaper?.semester?.takeIf { it in 1..7 } ?: 1
    )
  }

  val subjectsForSelectedSemester = remember(selectedSemester) {
    PyqCatalog.subjectsForSemester(selectedSemester)
  }

  var selectedSubjectId by remember(existingPaper?.id) {
    val initialSem = existingPaper?.semester?.takeIf { it in 1..7 } ?: 1
    val initialSubjects = PyqCatalog.subjectsForSemester(initialSem)
    val initialSubjId = existingPaper?.subjectId?.takeIf { id -> initialSubjects.any { it.id == id } }
      ?: initialSubjects.first().id
    mutableStateOf(initialSubjId)
  }
  var subjectMenuExpanded by remember { mutableStateOf(false) }

  var examYearText by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.examYear?.toString() ?: "2024")
  }
  var title by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.title ?: "")
  }
  var driveLink by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.sourceUrl ?: existingPaper?.pdfUrl ?: "")
  }

  val initialParsedDrive = remember(existingPaper?.id) {
    existingPaper?.sourceUrl?.let { GoogleDriveLinkHelper.parseGoogleDriveLink(it) }
  }
  val initialDriveFileId = existingPaper?.driveFileId ?: initialParsedDrive?.driveFileId

  var verifiedSnapshot by remember(existingPaper?.id) {
    val initialVerified = existingPaper != null &&
      (existingPaper.status == PreviousYearPaperStatus.VERIFIED ||
        existingPaper.status == PreviousYearPaperStatus.PUBLISHED) &&
      existingPaper.isPdfVerified &&
      !initialDriveFileId.isNullOrBlank()
    mutableStateOf(
      if (initialVerified) {
        PyqFormSnapshot(
          universityId = existingPaper!!.universityId,
          semester = existingPaper.semester,
          subjectId = existingPaper.subjectId,
          examYear = existingPaper.examYear,
          title = existingPaper.title.trim(),
          driveFileId = initialDriveFileId!!
        )
      } else {
        null
      }
    )
  }
  var verificationStatus by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.verificationStatus ?: PdfVerificationStatus.UNVERIFIED)
  }
  var verificationMessage by remember(existingPaper?.id) {
    mutableStateOf<String?>(
      if (existingPaper != null &&
        (existingPaper.status == PreviousYearPaperStatus.VERIFIED ||
          existingPaper.status == PreviousYearPaperStatus.PUBLISHED) &&
        existingPaper.isPdfVerified
      ) {
        if (existingPaper.status == PreviousYearPaperStatus.VERIFIED) {
          "Paper details and Google Drive PDF link are verified (admin-only). Ready to Publish."
        } else {
          "Published paper with verified Google Drive PDF link."
        }
      } else {
        null
      }
    )
  }
  var isVerifying by remember { mutableStateOf(false) }
  var isSavingDraft by remember { mutableStateOf(false) }
  var isPublishing by remember { mutableStateOf(false) }
  var formError by remember { mutableStateOf<String?>(null) }

  val isBusy = isVerifying || isSavingDraft || isPublishing
  val selectedUniversity = PyqCatalog.findUniversityById(selectedUniversityId) ?: PyqCatalog.universities.first()
  val selectedSubject = subjectsForSelectedSemester.firstOrNull { it.id == selectedSubjectId }
    ?: subjectsForSelectedSemester.first()

  val currentDriveFileId = remember(driveLink) {
    GoogleDriveLinkHelper.parseGoogleDriveLink(driveLink.trim()).driveFileId
  }
  val currentSnapshot = remember(
    selectedUniversityId,
    selectedSemester,
    selectedSubjectId,
    examYearText,
    title,
    currentDriveFileId
  ) {
    val year = examYearText.trim().toIntOrNull()
    val fileId = currentDriveFileId
    if (year != null && !fileId.isNullOrBlank()) {
      PyqFormSnapshot(
        universityId = selectedUniversityId,
        semester = selectedSemester,
        subjectId = selectedSubjectId,
        examYear = year,
        title = title.trim(),
        driveFileId = fileId
      )
    } else {
      null
    }
  }

  val isCurrentFormVerified = persistedPaper != null &&
    (persistedPaper!!.status == PreviousYearPaperStatus.VERIFIED ||
      persistedPaper!!.status == PreviousYearPaperStatus.PUBLISHED) &&
    verificationStatus == PdfVerificationStatus.PDF_VERIFIED &&
    verifiedSnapshot != null &&
    currentSnapshot != null &&
    verifiedSnapshot == currentSnapshot

  val currentDisplayStatus = when {
    persistedPaper?.status == PreviousYearPaperStatus.PUBLISHED && isCurrentFormVerified -> PreviousYearPaperStatus.PUBLISHED
    isCurrentFormVerified -> PreviousYearPaperStatus.VERIFIED
    persistedPaper != null -> persistedPaper!!.status
    else -> PreviousYearPaperStatus.DRAFT
  }

  fun validateBaseFields(): Pair<Int, String>? {
    if (PyqCatalog.findUniversityById(selectedUniversityId) == null) {
      formError = "Please select one of the 3 supported universities."
      return null
    }
    if (selectedSemester !in 1..7) {
      formError = "Please select a valid semester (Semester 1–7)."
      return null
    }
    if (PyqCatalog.subjectsForSemester(selectedSemester).none { it.id == selectedSubjectId }) {
      formError = "Please select a valid PYQ subject for Semester $selectedSemester."
      return null
    }
    val parsedYear = examYearText.trim().toIntOrNull()
    if (parsedYear == null || parsedYear !in 1990..2100) {
      formError = "Please enter a valid 4-digit examination year (1990–2100)."
      return null
    }
    val trimmedTitle = title.trim()
    if (trimmedTitle.isEmpty()) {
      formError = "Paper title is required."
      return null
    }
    if (trimmedTitle.length > 300) {
      formError = "Paper title must be 300 characters or fewer."
      return null
    }
    val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(driveLink.trim())
    if (!parsedDrive.isValidFormat || parsedDrive.driveFileId.isNullOrBlank()) {
      formError = parsedDrive.message.ifBlank { "Please enter a valid Google Drive PDF link." }
      return null
    }
    formError = null
    return parsedYear to parsedDrive.driveFileId
  }

  AlertDialog(
    onDismissRequest = { if (!isBusy) onDismiss() },
    modifier = Modifier.testTag("admin_pyq_editor_dialog"),
    title = {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = if (isEdit) "Edit Previous Year Paper" else "Upload Previous Year Paper",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          val badgeColor = when (currentDisplayStatus) {
            PreviousYearPaperStatus.PUBLISHED -> SageAccent
            PreviousYearPaperStatus.VERIFIED -> TealPrimary
            PreviousYearPaperStatus.DRAFT -> AmberAlert
          }
          Surface(
            color = badgeColor.copy(alpha = 0.16f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.testTag("admin_pyq_dialog_status_badge")
          ) {
            Text(
              text = currentDisplayStatus.label.uppercase(),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = badgeColor,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
          }
          if (currentDisplayStatus != PreviousYearPaperStatus.PUBLISHED) {
            Text(
              text = "Admin-only",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Text(
          text = stringResource(R.string.pyq_workflow_hint),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // 1. University Dropdown (3 supported universities only)
        ExposedDropdownMenuBox(
          expanded = universityMenuExpanded,
          onExpandedChange = { universityMenuExpanded = !universityMenuExpanded }
        ) {
          OutlinedTextField(
            value = selectedUniversity.name,
            onValueChange = {},
            readOnly = true,
            label = { Text("1. University *") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = universityMenuExpanded) },
            modifier = Modifier
              .menuAnchor()
              .fillMaxWidth()
              .testTag("admin_pyq_university_field"),
            shape = RoundedCornerShape(10.dp)
          )
          ExposedDropdownMenu(
            expanded = universityMenuExpanded,
            onDismissRequest = { universityMenuExpanded = false }
          ) {
            PyqCatalog.universities.forEach { uni ->
              DropdownMenuItem(
                text = { Text(uni.name) },
                onClick = {
                  selectedUniversityId = uni.id
                  universityMenuExpanded = false
                  formError = null
                },
                modifier = Modifier.testTag("admin_pyq_university_opt_${uni.id}")
              )
            }
          }
        }

        // 2. Semester Selector (Semesters 1–7 ONLY)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "2. Semester (1–7) *",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            PyqCatalog.semesters.forEach { sem ->
              FilterChip(
                selected = selectedSemester == sem,
                onClick = {
                  if (selectedSemester != sem) {
                    selectedSemester = sem
                    val semSubjects = PyqCatalog.subjectsForSemester(sem)
                    selectedSubjectId = semSubjects.first().id
                    subjectMenuExpanded = false
                    formError = null
                  }
                },
                label = { Text("Sem $sem") },
                modifier = Modifier.testTag("admin_pyq_semester_$sem")
              )
            }
          }
        }

        // 3. Subject Dropdown (automatically filtered by selected semester's exact PYQ list)
        ExposedDropdownMenuBox(
          expanded = subjectMenuExpanded,
          onExpandedChange = { subjectMenuExpanded = !subjectMenuExpanded }
        ) {
          OutlinedTextField(
            value = selectedSubject.name,
            onValueChange = {},
            readOnly = true,
            label = { Text("3. Subject (Semester $selectedSemester) *") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = subjectMenuExpanded) },
            modifier = Modifier
              .menuAnchor()
              .fillMaxWidth()
              .testTag("admin_pyq_subject_field"),
            shape = RoundedCornerShape(10.dp)
          )
          ExposedDropdownMenu(
            expanded = subjectMenuExpanded,
            onDismissRequest = { subjectMenuExpanded = false }
          ) {
            subjectsForSelectedSemester.forEach { subject ->
              DropdownMenuItem(
                text = { Text(subject.name) },
                onClick = {
                  selectedSubjectId = subject.id
                  subjectMenuExpanded = false
                  formError = null
                },
                modifier = Modifier.testTag("admin_pyq_subject_opt_${subject.id}")
              )
            }
          }
        }

        // 4. Examination Year
        OutlinedTextField(
          value = examYearText,
          onValueChange = { raw ->
            examYearText = raw.filter { it.isDigit() }.take(4)
            formError = null
          },
          label = { Text("4. Examination Year *") },
          placeholder = { Text("e.g., 2024") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_pyq_year_input")
        )

        // 5. Paper Title
        OutlinedTextField(
          value = title,
          onValueChange = {
            title = it
            formError = null
          },
          label = { Text("5. Paper Title *") },
          placeholder = { Text("e.g., B.Sc Nursing Sem $selectedSemester ${selectedSubject.name} (${examYearText.ifBlank { "2024" }})") },
          singleLine = false,
          maxLines = 2,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_pyq_title_input")
        )

        // 6. Google Drive PDF Link
        OutlinedTextField(
          value = driveLink,
          onValueChange = { updated ->
            driveLink = updated
            formError = null
            val parsed = GoogleDriveLinkHelper.parseGoogleDriveLink(updated.trim())
            if (parsed.driveFileId == null || parsed.driveFileId != verifiedSnapshot?.driveFileId) {
              verificationStatus = PdfVerificationStatus.UNVERIFIED
              verificationMessage = null
            }
          },
          label = { Text("6. Google Drive PDF Link *") },
          placeholder = { Text("https://drive.google.com/file/d/<FILE_ID>/view") },
          singleLine = false,
          maxLines = 3,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_pyq_drive_link_input")
        )

        // Verification Status Feedback
        verificationMessage?.let { msg ->
          val isVerifiedNow = isCurrentFormVerified
          Surface(
            color = if (isVerifiedNow) SageAccent.copy(alpha = 0.14f) else RoseAlert.copy(alpha = 0.14f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
              1.dp,
              if (isVerifiedNow) SageAccent.copy(alpha = 0.45f) else RoseAlert.copy(alpha = 0.45f)
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_pyq_verification_status")
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = if (isVerifiedNow) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (isVerifiedNow) SageAccent else RoseAlert,
                modifier = Modifier.size(18.dp)
              )
              Text(
                text = msg,
                style = MaterialTheme.typography.labelSmall,
                color = if (isVerifiedNow) SageAccent else RoseAlert,
                fontWeight = FontWeight.SemiBold
              )
            }
          }
        }

        if (!isCurrentFormVerified) {
          Text(
            text = stringResource(R.string.pyq_publish_requires_verify),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("admin_pyq_publish_requirement_hint")
          )
        }

        // Form / Save Error Banner
        formError?.let { err ->
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_pyq_form_error")
          ) {
            Text(
              text = err,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(10.dp)
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

        // 3 Separate Workflow Actions: 1. Save as Draft, 2. Verify, 3. Publish
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          OutlinedButton(
            enabled = !isBusy,
            onClick = {
              val validated = validateBaseFields() ?: return@OutlinedButton
              val (parsedYear, _) = validated
              isSavingDraft = true
              scope.launch {
                val res = try {
                  onSavePaper(
                    PreviousYearPaperInput(
                      id = persistedPaper?.id,
                      universityId = selectedUniversityId,
                      semester = selectedSemester,
                      subjectId = selectedSubjectId,
                      examYear = parsedYear,
                      title = title.trim(),
                      googleDriveLink = driveLink.trim(),
                      verificationStatus = PdfVerificationStatus.UNVERIFIED,
                      status = PreviousYearPaperStatus.DRAFT
                    )
                  )
                } finally {
                  isSavingDraft = false
                }
                if (res.isSuccess) {
                  val saved = res.getOrThrow()
                  persistedPaper = saved
                  didPersistInSession = true
                  onSaved(saved, existingPaper != null)
                } else {
                  formError = res.exceptionOrNull()?.message ?: "Failed to save draft paper."
                }
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_pyq_save_draft_btn"),
            shape = RoundedCornerShape(10.dp)
          ) {
            if (isSavingDraft) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              Spacer(modifier = Modifier.width(8.dp))
            } else {
              Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
            }
            Text(stringResource(R.string.pyq_action_save_as_draft), fontWeight = FontWeight.SemiBold)
          }

          FilledTonalButton(
            enabled = !isBusy,
            onClick = {
              if (isBusy) return@FilledTonalButton
              val validated = validateBaseFields() ?: return@FilledTonalButton
              val (parsedYear, fileId) = validated
              isVerifying = true
              formError = null
              val urlToVerify = driveLink.trim()
              scope.launch {
                try {
                  val check = GoogleDriveLinkHelper.runSafeDriveVerification(urlToVerify) {
                    onVerifyDriveLink(it)
                  }
                  verificationStatus = check.status
                  if (check.status != PdfVerificationStatus.PDF_VERIFIED) {
                    verifiedSnapshot = null
                    verificationMessage = check.message
                    formError = "Verification failed: ${check.message}"
                    return@launch
                  }

                  val verifiedDriveFileId = check.driveFileId ?: fileId
                  val saveRes = onSavePaper(
                    PreviousYearPaperInput(
                      id = persistedPaper?.id,
                      universityId = selectedUniversityId,
                      semester = selectedSemester,
                      subjectId = selectedSubjectId,
                      examYear = parsedYear,
                      title = title.trim(),
                      googleDriveLink = urlToVerify,
                      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
                      status = PreviousYearPaperStatus.VERIFIED
                    )
                  )
                  if (saveRes.isSuccess) {
                    val saved = saveRes.getOrThrow()
                    persistedPaper = saved
                    didPersistInSession = true
                    verifiedSnapshot = PyqFormSnapshot(
                      universityId = selectedUniversityId,
                      semester = selectedSemester,
                      subjectId = selectedSubjectId,
                      examYear = parsedYear,
                      title = title.trim(),
                      driveFileId = verifiedDriveFileId
                    )
                    verificationStatus = PdfVerificationStatus.PDF_VERIFIED
                    verificationMessage = "${check.message} Marked VERIFIED (admin-only). Ready to Publish."
                    formError = null
                    onPaperVerified(saved)
                  } else {
                    verifiedSnapshot = null
                    formError = saveRes.exceptionOrNull()?.message ?: "Failed to mark paper as verified."
                  }
                } catch (ce: CancellationException) {
                  throw ce
                } catch (e: Exception) {
                  verifiedSnapshot = null
                  verificationStatus = PdfVerificationStatus.ACCESSIBILITY_PENDING
                  val msg = "Verification failed: ${e.localizedMessage ?: "Unexpected error. Please retry."}"
                  verificationMessage = msg
                  formError = msg
                } finally {
                  isVerifying = false
                }
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_pyq_verify_btn"),
            shape = RoundedCornerShape(10.dp)
          ) {
            if (isVerifying) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              Spacer(modifier = Modifier.width(8.dp))
              Text(stringResource(R.string.pyq_action_verifying), fontWeight = FontWeight.SemiBold)
            } else {
              Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text(stringResource(R.string.pyq_action_verify), fontWeight = FontWeight.SemiBold)
            }
          }

          Button(
            enabled = !isBusy && isCurrentFormVerified,
            onClick = {
              if (!isCurrentFormVerified) {
                formError = "Only verified papers can be published. Please click Verify first."
                return@Button
              }
              val validated = validateBaseFields() ?: return@Button
              val (parsedYear, _) = validated
              isPublishing = true
              formError = null
              scope.launch {
                val res = try {
                  onSavePaper(
                    PreviousYearPaperInput(
                      id = persistedPaper?.id,
                      universityId = selectedUniversityId,
                      semester = selectedSemester,
                      subjectId = selectedSubjectId,
                      examYear = parsedYear,
                      title = title.trim(),
                      googleDriveLink = driveLink.trim(),
                      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
                      status = PreviousYearPaperStatus.PUBLISHED
                    )
                  )
                } finally {
                  isPublishing = false
                }
                if (res.isSuccess) {
                  val saved = res.getOrThrow()
                  persistedPaper = saved
                  didPersistInSession = true
                  onSaved(saved, existingPaper != null)
                } else {
                  formError = res.exceptionOrNull()?.message ?: "Failed to publish question paper."
                }
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_pyq_publish_btn"),
            shape = RoundedCornerShape(10.dp)
          ) {
            if (isPublishing) {
              CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary
              )
              Spacer(modifier = Modifier.width(8.dp))
            } else {
              Icon(Icons.Default.Publish, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
            }
            Text(stringResource(R.string.pyq_action_publish), fontWeight = FontWeight.Bold)
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        enabled = !isBusy,
        onClick = onDismiss,
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag("admin_pyq_cancel_btn")
      ) {
        Text(if (didPersistInSession) "Close" else "Cancel")
      }
    }
  )
}
