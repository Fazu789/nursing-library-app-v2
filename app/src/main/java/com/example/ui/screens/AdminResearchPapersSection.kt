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
import com.example.data.ResearchPaperInput
import com.example.data.model.NursingCategory
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

private enum class AdminResearchFilter {
  ALL,
  PUBLISHED,
  DRAFT,
  HAS_PDF,
  NO_PDF
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminResearchPapersSection(
  researchPapers: List<ResearchPaper>,
  sampleResearchPapers: List<ResearchPaper>,
  categories: List<NursingCategory>,
  isLoading: Boolean,
  errorMessage: String?,
  onRefresh: () -> Unit,
  onSavePaper: suspend (ResearchPaperInput) -> Result<ResearchPaper>,
  onSetStatus: suspend (String, ResearchPaperStatus) -> Result<ResearchPaper>,
  onDeletePaper: suspend (String) -> Result<Unit>,
  onFeedback: (message: String, isError: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult = {
    GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(it)
  }
) {
  val scope = rememberCoroutineScope()

  var searchQuery by remember { mutableStateOf("") }
  var activeFilter by remember { mutableStateOf(AdminResearchFilter.ALL) }

  var showEditorDialog by remember { mutableStateOf(false) }
  var editingPaper by remember { mutableStateOf<ResearchPaper?>(null) }

  var pendingUnpublishPaper by remember { mutableStateOf<ResearchPaper?>(null) }
  var pendingDeletePaper by remember { mutableStateOf<ResearchPaper?>(null) }
  var busyPaperId by remember { mutableStateOf<String?>(null) }

  val publishedCount = remember(researchPapers) {
    researchPapers.count { it.status == ResearchPaperStatus.PUBLISHED }
  }
  val draftCount = remember(researchPapers) {
    researchPapers.count { it.status == ResearchPaperStatus.DRAFT }
  }
  val withPdfCount = remember(researchPapers) {
    researchPapers.count { it.hasValidPdf }
  }
  val withoutPdfCount = remember(researchPapers) {
    researchPapers.count { !it.hasValidPdf }
  }

  val filteredPapers = remember(researchPapers, searchQuery, activeFilter) {
    val q = searchQuery.trim()
    researchPapers.filter { paper ->
      val matchesFilter = when (activeFilter) {
        AdminResearchFilter.ALL -> true
        AdminResearchFilter.PUBLISHED -> paper.status == ResearchPaperStatus.PUBLISHED
        AdminResearchFilter.DRAFT -> paper.status == ResearchPaperStatus.DRAFT
        AdminResearchFilter.HAS_PDF -> paper.hasValidPdf
        AdminResearchFilter.NO_PDF -> !paper.hasValidPdf
      }
      val matchesSearch = q.isEmpty() ||
        paper.title.contains(q, ignoreCase = true) ||
        paper.authors.contains(q, ignoreCase = true) ||
        paper.doi.contains(q, ignoreCase = true) ||
        paper.journal.contains(q, ignoreCase = true) ||
        paper.subject.contains(q, ignoreCase = true) ||
        paper.keywords.any { it.contains(q, ignoreCase = true) }
      matchesFilter && matchesSearch
    }
  }

  // Add / Edit Research Paper Dialog
  if (showEditorDialog) {
    AdminResearchPaperDialog(
      existingPaper = editingPaper,
      categories = categories,
      onSavePaper = onSavePaper,
      onSaved = { saved, isEdit ->
        showEditorDialog = false
        editingPaper = null
        val actionLabel = if (isEdit) "Updated" else "Saved"
        onFeedback("$actionLabel \"${saved.title}\" (${saved.status.name}).", false)
      },
      onDismiss = {
        showEditorDialog = false
        editingPaper = null
      },
      onVerifyDriveLink = onVerifyDriveLink
    )
  }

  // Confirmation dialog before Unpublishing (PUBLISHED -> DRAFT)
  pendingUnpublishPaper?.let { target ->
    AlertDialog(
      onDismissRequest = { if (busyPaperId == null) pendingUnpublishPaper = null },
      modifier = Modifier.testTag("admin_confirm_unpublish_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.VisibilityOff,
          contentDescription = null,
          tint = AmberAlert
        )
      },
      title = { Text("Unpublish Research Paper?") },
      text = {
        Text(
          "\"${target.title}\" will be moved back to DRAFT and hidden immediately from Students and Educators."
        )
      },
      confirmButton = {
        Button(
          enabled = busyPaperId == null,
          onClick = {
            val paperId = target.id
            busyPaperId = paperId
            scope.launch {
              val res = onSetStatus(paperId, ResearchPaperStatus.DRAFT)
              busyPaperId = null
              pendingUnpublishPaper = null
              if (res.isSuccess) {
                onFeedback("Unpublished \"${target.title}\" to DRAFT.", false)
              } else {
                onFeedback(res.exceptionOrNull()?.message ?: "Failed to unpublish paper.", true)
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = AmberAlert),
          modifier = Modifier.testTag("admin_confirm_unpublish_btn")
        ) {
          Text("Unpublish")
        }
      },
      dismissButton = {
        TextButton(
          enabled = busyPaperId == null,
          onClick = { pendingUnpublishPaper = null }
        ) {
          Text("Cancel")
        }
      }
    )
  }

  // Confirmation dialog before Removing a research paper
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
      modifier = Modifier.testTag("admin_confirm_delete_paper_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.DeleteForever,
          contentDescription = null,
          tint = RoseAlert
        )
      },
      title = { Text("Remove Research Paper?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            "Permanently delete \"${target.title}\" from Cloud Firestore (/research_papers/${target.id})? Your file in Google Drive is unaffected."
          )
          if (isDeleting) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.testTag("admin_research_delete_progress")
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
              modifier = Modifier.fillMaxWidth().testTag("admin_research_delete_error")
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
                onFeedback("Removed research paper \"${target.title}\".", false)
              } else {
                val msg = res.exceptionOrNull()?.message ?: "Failed to remove research paper. Please tap Retry."
                deleteError = msg
                onFeedback(msg, true)
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_confirm_delete_paper_btn")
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
      .testTag("admin_research_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    // Header & Add CTA Card
    item(key = "research_header_card") {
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
                text = "Research Papers Management",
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
                .testTag("admin_research_refresh_btn")
            ) {
              Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Refresh Research Papers",
                tint = MaterialTheme.colorScheme.primary
              )
            }
          }

          Button(
            onClick = {
              editingPaper = null
              showEditorDialog = true
            },
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_add_research_paper_btn"),
            shape = RoundedCornerShape(10.dp)
          ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Add Research Paper", fontWeight = FontWeight.Bold)
          }
        }
      }
    }

    // Search by title, author, or DOI
    item(key = "research_search_bar") {
      OutlinedTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        placeholder = { Text("Search papers by title, author, or DOI...") },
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
          .testTag("admin_research_search_field"),
        shape = RoundedCornerShape(10.dp),
        singleLine = true
      )
    }

    // Filter Chips
    item(key = "research_filter_chips") {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        FilterChip(
          selected = activeFilter == AdminResearchFilter.ALL,
          onClick = { activeFilter = AdminResearchFilter.ALL },
          label = { Text("All (${researchPapers.size})", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_research_filter_all")
        )
        FilterChip(
          selected = activeFilter == AdminResearchFilter.PUBLISHED,
          onClick = { activeFilter = AdminResearchFilter.PUBLISHED },
          label = { Text("Published ($publishedCount)", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_research_filter_published")
        )
        FilterChip(
          selected = activeFilter == AdminResearchFilter.DRAFT,
          onClick = { activeFilter = AdminResearchFilter.DRAFT },
          label = { Text("Drafts ($draftCount)", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_research_filter_draft")
        )
        FilterChip(
          selected = activeFilter == AdminResearchFilter.HAS_PDF,
          onClick = { activeFilter = AdminResearchFilter.HAS_PDF },
          label = { Text("Has PDF ($withPdfCount)", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_research_filter_has_pdf")
        )
        FilterChip(
          selected = activeFilter == AdminResearchFilter.NO_PDF,
          onClick = { activeFilter = AdminResearchFilter.NO_PDF },
          label = { Text("No PDF ($withoutPdfCount)", style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_research_filter_no_pdf")
        )
      }
    }

    // Firestore Error Banner
    errorMessage?.let { err ->
      item(key = "research_error_banner") {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_research_error_banner"),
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
                text = "Firestore Research Papers Error",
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
                .testTag("admin_research_retry_btn")
            ) {
              Text("Retry Loading Research Papers")
            }
          }
        }
      }
    }

    if (isLoading && researchPapers.isEmpty()) {
      item(key = "research_loading") {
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
              text = "Loading research papers from Cloud Firestore...",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    } else if (filteredPapers.isEmpty()) {
      item(key = "research_empty_state") {
        Card(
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
              imageVector = Icons.Default.Science,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.outline,
              modifier = Modifier.size(36.dp)
            )
            Text(
              text = if (researchPapers.isEmpty()) {
                "No Cloud Research Papers Yet"
              } else {
                "No Research Papers Match Filter"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = if (researchPapers.isEmpty()) {
                "Use \"Add Research Paper\" above to publish new nursing research studies with optional PDF links."
              } else {
                "Adjust your search term or status filter to inspect other papers."
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    } else {
      items(filteredPapers, key = { it.id }) { paper ->
        val isPaperBusy = busyPaperId == paper.id
        AdminResearchPaperCard(
          paper = paper,
          isBusy = isPaperBusy,
          onEdit = {
            editingPaper = paper
            showEditorDialog = true
          },
          onTogglePublish = {
            if (paper.isPublished) {
              pendingUnpublishPaper = paper
            } else {
              busyPaperId = paper.id
              scope.launch {
                val res = onSetStatus(paper.id, ResearchPaperStatus.PUBLISHED)
                busyPaperId = null
                if (res.isSuccess) {
                  onFeedback("Published \"${paper.title}\" to Students and Educators.", false)
                } else {
                  onFeedback(res.exceptionOrNull()?.message ?: "Failed to publish paper.", true)
                }
              }
            }
          },
          onRemove = { pendingDeletePaper = paper }
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminResearchPaperCard(
  paper: ResearchPaper,
  isBusy: Boolean,
  onEdit: () -> Unit,
  onTogglePublish: () -> Unit,
  onRemove: () -> Unit
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("admin_research_card_${paper.id}"),
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      // Status + PDF Badges
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
      ) {
        FlowRow(
          modifier = Modifier
            .weight(1f)
            .padding(end = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          val isPublished = paper.isPublished
          Surface(
            color = if (isPublished) SageAccent.copy(alpha = 0.14f) else AmberAlert.copy(alpha = 0.16f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = paper.status.name,
              color = if (isPublished) SageAccent else AmberAlert,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
          }

          Surface(
            color = if (paper.isGoogleDriveDocument) {
              TealPrimary.copy(alpha = 0.14f)
            } else if (paper.hasValidPdf) {
              MaterialTheme.colorScheme.primaryContainer
            } else {
              MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = when {
                paper.isGoogleDriveDocument -> "Google Drive PDF"
                paper.hasValidPdf -> "PDF Available"
                else -> "PDF not available"
              },
              color = if (paper.isGoogleDriveDocument) {
                TealPrimary
              } else if (paper.hasValidPdf) {
                MaterialTheme.colorScheme.onPrimaryContainer
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
          }

          if (paper.isGoogleDriveDocument) {
            val vColor = when (paper.verificationStatus) {
              PdfVerificationStatus.PDF_VERIFIED -> SageAccent
              PdfVerificationStatus.ACCESS_DENIED,
              PdfVerificationStatus.LINK_NOT_FOUND,
              PdfVerificationStatus.DOWNLOAD_RESTRICTED,
              PdfVerificationStatus.INVALID_LINK,
              PdfVerificationStatus.UNSUPPORTED_RESPONSE -> RoseAlert
              else -> AmberAlert
            }
            Surface(
              color = vColor.copy(alpha = 0.14f),
              shape = RoundedCornerShape(4.dp)
            ) {
              Text(
                text = paper.verificationStatus.label,
                color = vColor,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
              )
            }
          }
        }

        Text(
          text = "${paper.publicationYear}",
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }

      Text(
        text = paper.title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
      )

      Text(
        text = "${paper.authors} • ${paper.journal}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )

      Text(
        text = buildString {
          append(paper.subject)
          if (paper.language.isNotBlank()) {
            append(" • ${paper.language}")
          }
          if (paper.doi.isNotBlank()) {
            append(" • DOI: ${paper.doi}")
          }
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold
      )

      if (!paper.driveFileId.isNullOrBlank()) {
        Text(
          text = "Drive ID: ${paper.driveFileId}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.outline,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }

      if (paper.keywords.isNotEmpty()) {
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
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
              )
            }
          }
        }
      }

      Text(
        text = paper.abstractText,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )

      HorizontalDivider(
        modifier = Modifier.padding(top = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
      )

      // Action buttons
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
                  .testTag("admin_edit_paper_${paper.id}"),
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
                  .testTag("admin_delete_paper_${paper.id}"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                shape = RoundedCornerShape(8.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.Delete,
                  contentDescription = "Remove ${paper.title}",
                  tint = RoseAlert,
                  modifier = Modifier.size(18.dp)
                )
              }
            }

            Button(
              enabled = !isBusy,
              onClick = onTogglePublish,
              colors = ButtonDefaults.buttonColors(
                containerColor = if (paper.isPublished) AmberAlert else SageAccent
              ),
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_toggle_publish_paper_${paper.id}"),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(
                imageVector = if (paper.isPublished) Icons.Default.VisibilityOff else Icons.Default.Publish,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = if (paper.isPublished) "Unpublish" else "Publish",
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
                .testTag("admin_edit_paper_${paper.id}"),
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
                containerColor = if (paper.isPublished) AmberAlert else SageAccent
              ),
              modifier = Modifier
                .weight(1.25f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_toggle_publish_paper_${paper.id}"),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(
                imageVector = if (paper.isPublished) Icons.Default.VisibilityOff else Icons.Default.Publish,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (paper.isPublished) "Unpublish" else "Publish",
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
                .testTag("admin_delete_paper_${paper.id}"),
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Remove ${paper.title}",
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
