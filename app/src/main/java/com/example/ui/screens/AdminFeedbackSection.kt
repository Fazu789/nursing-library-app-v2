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
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.FeedbackStatus
import com.example.data.model.FeedbackType
import com.example.data.model.UserAccount
import com.example.data.model.UserFeedback
import com.example.data.model.UserRole
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AdminFeedbackSection(
  feedbackList: List<UserFeedback>,
  isLoading: Boolean,
  errorMessage: String?,
  onRefresh: () -> Unit,
  onUpdateStatus: suspend (feedbackId: String, newStatus: FeedbackStatus, adminRemarks: String?) -> Result<UserFeedback>,
  onFeedback: (message: String, isError: Boolean) -> Unit,
  usersById: Map<String, UserAccount> = emptyMap(),
  isVerifiedAdmin: Boolean = true,
  modifier: Modifier = Modifier
) {
  val scope = rememberCoroutineScope()
  val colorScheme = MaterialTheme.colorScheme

  if (!isVerifiedAdmin) {
    Surface(
      modifier = modifier
        .fillMaxWidth()
        .padding(16.dp)
        .testTag("admin_feedback_unauthorized"),
      color = colorScheme.errorContainer,
      shape = RoundedCornerShape(14.dp)
    ) {
      Row(
        modifier = Modifier.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Icon(
          imageVector = Icons.Default.Lock,
          contentDescription = null,
          tint = colorScheme.onErrorContainer
        )
        Text(
          text = "Only verified active administrators can view and manage student and teacher suggestions.",
          style = MaterialTheme.typography.bodyMedium,
          color = colorScheme.onErrorContainer
        )
      }
    }
    return
  }

  var typeFilter by remember { mutableStateOf<FeedbackType?>(null) }
  var statusFilter by remember { mutableStateOf<FeedbackStatus?>(null) }
  var viewingFeedback by remember { mutableStateOf<UserFeedback?>(null) }
  var reviewingFeedback by remember { mutableStateOf<UserFeedback?>(null) }
  var resolvingFeedbackId by remember { mutableStateOf<String?>(null) }

  val filteredItems = remember(feedbackList, typeFilter, statusFilter) {
    feedbackList.filter { item ->
      val matchesType = typeFilter == null || item.type == typeFilter
      val matchesStatus = statusFilter == null || item.status == statusFilter
      matchesType && matchesStatus
    }.sortedByDescending { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
  }

  val bookRequestsCount = remember(feedbackList) {
    feedbackList.count { it.type == FeedbackType.MISSING_BOOK }
  }
  val generalSuggestionsCount = remember(feedbackList) {
    feedbackList.count { it.type == FeedbackType.SUGGESTION }
  }

  fun resolveEmail(fb: UserFeedback): String {
    return fb.submittedByEmail?.takeIf { it.isNotBlank() }
      ?: usersById[fb.submittedByUid]?.email?.takeIf { it.isNotBlank() }
      ?: "Email unavailable"
  }

  // Keep View dialog synced with live real-time updates
  viewingFeedback?.let { currentViewing ->
    val liveTarget = feedbackList.find { it.id == currentViewing.id } ?: currentViewing
    AdminFeedbackDetailDialog(
      feedback = liveTarget,
      submitterEmail = resolveEmail(liveTarget),
      isResolving = resolvingFeedbackId == liveTarget.id,
      onOpenReply = {
        viewingFeedback = null
        reviewingFeedback = liveTarget
      },
      onMarkResolved = {
        if (resolvingFeedbackId != null) return@AdminFeedbackDetailDialog
        resolvingFeedbackId = liveTarget.id
        scope.launch {
          val res = onUpdateStatus(liveTarget.id, FeedbackStatus.RESOLVED, liveTarget.adminRemarks)
          resolvingFeedbackId = null
          if (res.isSuccess) {
            val updated = res.getOrThrow()
            onFeedback("Marked \"${updated.title}\" as Resolved.", false)
            viewingFeedback = updated
          } else {
            onFeedback(res.exceptionOrNull()?.message ?: "Failed to mark suggestion as resolved.", true)
          }
        }
      },
      onDismiss = { viewingFeedback = null }
    )
  }

  // Reply & Status Review Dialog
  reviewingFeedback?.let { target ->
    AdminFeedbackReviewDialog(
      feedback = target,
      submitterEmail = resolveEmail(target),
      onSave = { newStatus, remarks ->
        val res = onUpdateStatus(target.id, newStatus, remarks)
        if (res.isSuccess) {
          val updated = res.getOrThrow()
          val replySuffix = if (!updated.adminRemarks.isNullOrBlank()) " with reply" else ""
          onFeedback("Updated \"${updated.title}\" to ${updated.status.label}$replySuffix.", false)
          reviewingFeedback = null
        }
        res
      },
      onDismiss = { reviewingFeedback = null }
    )
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("admin_feedback_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Student & Teacher Suggestions (${feedbackList.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface,
            modifier = Modifier.testTag("admin_suggestions_section_title")
          )
          Text(
            text = "Manage Book Requests and General Suggestions with real-time replies and resolution tracking.",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant
          )
        }
        IconButton(
          onClick = onRefresh,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("admin_feedback_refresh_btn")
        ) {
          Icon(Icons.Default.Refresh, contentDescription = "Refresh Student and Teacher Suggestions")
        }
      }
    }

    // Category selector: All | A. Book Requests | B. General Suggestions
    item {
      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        item {
          FilterChip(
            selected = typeFilter == null,
            onClick = { typeFilter = null },
            label = { Text("All (${feedbackList.size})", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_filter_all")
          )
        }
        item {
          FilterChip(
            selected = typeFilter == FeedbackType.MISSING_BOOK,
            onClick = { typeFilter = FeedbackType.MISSING_BOOK },
            leadingIcon = {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.MenuBook,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
            },
            label = { Text("Book Requests ($bookRequestsCount)", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_filter_missing_book")
          )
        }
        item {
          FilterChip(
            selected = typeFilter == FeedbackType.SUGGESTION,
            onClick = { typeFilter = FeedbackType.SUGGESTION },
            leadingIcon = {
              Icon(
                imageVector = Icons.Default.Lightbulb,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
            },
            label = { Text("General Suggestions ($generalSuggestionsCount)", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_filter_suggestion")
          )
        }
      }
    }

    // Status filter chips: All | Pending | Reviewed | Approved | Rejected | Resolved
    item {
      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        item {
          FilterChip(
            selected = statusFilter == null,
            onClick = { statusFilter = null },
            label = { Text("All Statuses", style = MaterialTheme.typography.labelSmall) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_status_all")
          )
        }
        items(FeedbackStatus.values()) { status ->
          val count = feedbackList.count {
            (typeFilter == null || it.type == typeFilter) && it.status == status
          }
          FilterChip(
            selected = statusFilter == status,
            onClick = { statusFilter = status },
            label = { Text("${status.label} ($count)", style = MaterialTheme.typography.labelSmall) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_status_${status.name}")
          )
        }
      }
    }

    errorMessage?.let { err ->
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_feedback_error_card"),
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = colorScheme.errorContainer)
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = "Unable to sync suggestions from Firestore",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onErrorContainer
            )
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onErrorContainer
            )
            OutlinedButton(
              onClick = onRefresh,
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
              Text("Retry")
            }
          }
        }
      }
    }

    if (isLoading && filteredItems.isEmpty()) {
      item {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp)
            .testTag("admin_feedback_loading_state"),
          contentAlignment = Alignment.Center
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = colorScheme.primary)
            Spacer(modifier = Modifier.height(10.dp))
            Text(
              text = "Loading student & teacher suggestions...",
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onSurfaceVariant
            )
          }
        }
      }
    } else if (filteredItems.isEmpty()) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag("admin_feedback_empty_state"),
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
          border = CardDefaults.outlinedCardBorder()
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Icon(
              imageVector = Icons.Outlined.Inbox,
              contentDescription = null,
              tint = colorScheme.onSurfaceVariant,
              modifier = Modifier.size(36.dp)
            )
            val emptyTitle = when (typeFilter) {
              FeedbackType.MISSING_BOOK -> "No matching book requests"
              FeedbackType.SUGGESTION -> "No matching general suggestions"
              null -> "No student or teacher suggestions yet"
            }
            Text(
              text = emptyTitle,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface
            )
            Text(
              text = "Book requests and app improvement suggestions submitted by students and teachers will appear here automatically.",
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
          }
        }
      }
    } else {
      items(filteredItems, key = { it.id }) { fb ->
        AdminFeedbackCard(
          feedback = fb,
          submitterEmail = resolveEmail(fb),
          isResolving = resolvingFeedbackId == fb.id,
          onViewClick = { viewingFeedback = fb },
          onReplyClick = { reviewingFeedback = fb },
          onMarkResolvedClick = {
            if (resolvingFeedbackId != null) return@AdminFeedbackCard
            resolvingFeedbackId = fb.id
            scope.launch {
              val res = onUpdateStatus(fb.id, FeedbackStatus.RESOLVED, fb.adminRemarks)
              resolvingFeedbackId = null
              if (res.isSuccess) {
                val updated = res.getOrThrow()
                onFeedback("Marked \"${updated.title}\" as Resolved.", false)
              } else {
                onFeedback(res.exceptionOrNull()?.message ?: "Failed to mark suggestion as resolved.", true)
              }
            }
          }
        )
      }
    }
  }
}

private fun formatSuggestionTimestamp(millis: Long?): String {
  return millis?.let {
    SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(it))
  } ?: "Recorded"
}

private fun suggestionCategoryDisplay(feedback: UserFeedback): String {
  return if (feedback.type == FeedbackType.MISSING_BOOK) {
    feedback.subject?.takeIf { it.isNotBlank() }?.let { "Book Request • $it" } ?: "Book Request"
  } else {
    feedback.category?.takeIf { it.isNotBlank() }?.let { "General Suggestion • $it" } ?: "General Suggestion"
  }
}

private fun submitterRoleDisplay(role: UserRole): String {
  return when (role) {
    UserRole.TEACHER -> "Teacher"
    UserRole.STUDENT -> "Student"
    else -> role.label
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminFeedbackCard(
  feedback: UserFeedback,
  submitterEmail: String,
  isResolving: Boolean,
  onViewClick: () -> Unit,
  onReplyClick: () -> Unit,
  onMarkResolvedClick: () -> Unit
) {
  val colorScheme = MaterialTheme.colorScheme
  val (statusBg, statusFg) = feedbackStatusColors(feedback.status)
  val formattedDate = remember(feedback.createdAtMillis) {
    formatSuggestionTimestamp(feedback.createdAtMillis)
  }
  val roleLabel = remember(feedback.submittedByRole) {
    submitterRoleDisplay(feedback.submittedByRole)
  }

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("admin_feedback_card_${feedback.id}"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.7f))
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      // Top Badges: Category, Role, Current Status
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Surface(
          color = colorScheme.secondaryContainer,
          shape = RoundedCornerShape(6.dp)
        ) {
          Text(
            text = feedback.type.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }
        Surface(
          color = Color(feedback.submittedByRole.badgeColorHex).copy(alpha = 0.14f),
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.testTag("admin_feedback_role_badge_${feedback.id}")
        ) {
          Text(
            text = roleLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Color(feedback.submittedByRole.badgeColorHex),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }
        Surface(
          color = statusBg,
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.testTag("admin_feedback_status_badge_${feedback.id}")
        ) {
          Text(
            text = feedback.status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = statusFg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }
      }

      // Title
      Text(
        text = feedback.title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = colorScheme.onSurface
      )

      // Book details (Author, Subject, Semester) OR General Suggestion Category
      val detailLine = if (feedback.type == FeedbackType.MISSING_BOOK) {
        buildList {
          feedback.author?.takeIf { it.isNotBlank() }?.let { add("Author: $it") }
          feedback.subject?.takeIf { it.isNotBlank() }?.let { add("Subject: $it") }
          feedback.semester?.let { add("Semester $it") }
        }.joinToString(" • ")
      } else {
        "Category: ${feedback.category?.takeIf { it.isNotBlank() } ?: "General"}"
      }
      if (detailLine.isNotBlank()) {
        Text(
          text = detailLine,
          style = MaterialTheme.typography.bodySmall,
          color = colorScheme.primary,
          fontWeight = FontWeight.Medium
        )
      }

      // Complete Suggestion Message / Additional Details
      if (feedback.description.isNotBlank()) {
        Text(
          text = feedback.description,
          style = MaterialTheme.typography.bodySmall,
          color = colorScheme.onSurfaceVariant
        )
      }

      // Submitter Identity & Timestamp: Name, Registered Email, Role, Date/Time
      Surface(
        color = colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
          Text(
            text = "${feedback.submittedByName} ($roleLabel)",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface
          )
          Text(
            text = submitterEmail,
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("admin_feedback_email_${feedback.id}")
          )
          Text(
            text = "Submitted: $formattedDate",
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant
          )
        }
      }

      // Existing Admin Reply preview
      if (!feedback.adminRemarks.isNullOrBlank()) {
        Surface(
          color = colorScheme.primaryContainer.copy(alpha = 0.45f),
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_feedback_reply_preview_${feedback.id}")
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = "Official Admin Reply",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onPrimaryContainer
            )
            Text(
              text = feedback.adminRemarks,
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onPrimaryContainer
            )
          }
        }
      }

      // Admin Actions: View | Reply | Mark as Resolved
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        OutlinedButton(
          onClick = onViewClick,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_feedback_view_${feedback.id}")
        ) {
          Icon(
            imageVector = Icons.Outlined.Visibility,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text("View", fontWeight = FontWeight.SemiBold)
        }

        Button(
          onClick = onReplyClick,
          colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_feedback_respond_${feedback.id}")
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.Reply,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = if (feedback.adminRemarks.isNullOrBlank()) "Reply" else "Edit Reply",
            fontWeight = FontWeight.Bold
          )
        }

        if (feedback.status != FeedbackStatus.RESOLVED) {
          FilledTonalButton(
            onClick = onMarkResolvedClick,
            enabled = !isResolving,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_resolve_${feedback.id}")
          ) {
            if (isResolving) {
              CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text("Resolving...", fontWeight = FontWeight.SemiBold)
            } else {
              Icon(
                imageVector = Icons.Default.TaskAlt,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text("Mark as Resolved", fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AdminFeedbackDetailDialog(
  feedback: UserFeedback,
  submitterEmail: String,
  isResolving: Boolean,
  onOpenReply: () -> Unit,
  onMarkResolved: () -> Unit,
  onDismiss: () -> Unit
) {
  val colorScheme = MaterialTheme.colorScheme
  val (statusBg, statusFg) = feedbackStatusColors(feedback.status)
  val roleLabel = submitterRoleDisplay(feedback.submittedByRole)
  val submittedDate = formatSuggestionTimestamp(feedback.createdAtMillis)
  val updatedDate = formatSuggestionTimestamp(feedback.updatedAtMillis)

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.94f)
        .widthIn(max = 540.dp)
        .heightIn(max = 660.dp)
        .testTag("admin_feedback_detail_dialog"),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = colorScheme.surface)
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        // Pinned Header
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "${feedback.type.label} Details",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface
            )
            Text(
              text = suggestionCategoryDisplay(feedback),
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.primary
            )
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(Icons.Default.Close, contentDescription = "Close Details")
          }
        }

        HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.5f))

        // Scrollable Complete Details Body
        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Surface(color = statusBg, shape = RoundedCornerShape(6.dp)) {
              Text(
                text = "Status: ${feedback.status.label.uppercase()}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = statusFg,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
              )
            }
            Surface(
              color = Color(feedback.submittedByRole.badgeColorHex).copy(alpha = 0.14f),
              shape = RoundedCornerShape(6.dp)
            ) {
              Text(
                text = "Role: $roleLabel",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = Color(feedback.submittedByRole.badgeColorHex),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
              )
            }
          }

          DetailInfoRow(label = "Submitted By", value = feedback.submittedByName)
          DetailInfoRow(label = "Registered Email", value = submitterEmail)
          DetailInfoRow(label = "Category", value = suggestionCategoryDisplay(feedback))
          DetailInfoRow(
            label = if (feedback.type == FeedbackType.MISSING_BOOK) "Book Title" else "Suggestion Title",
            value = feedback.title
          )
          if (feedback.type == FeedbackType.MISSING_BOOK) {
            feedback.author?.takeIf { it.isNotBlank() }?.let {
              DetailInfoRow(label = "Author", value = it)
            }
            feedback.subject?.takeIf { it.isNotBlank() }?.let {
              DetailInfoRow(label = "INC Nursing Subject", value = it)
            }
            feedback.semester?.let {
              DetailInfoRow(label = "Semester", value = "Semester $it")
            }
          }
          DetailInfoRow(label = "Submitted On", value = submittedDate)
          if (feedback.updatedAtMillis != null && feedback.updatedAtMillis != feedback.createdAtMillis) {
            DetailInfoRow(label = "Last Updated", value = updatedDate)
          }

          Surface(
            color = colorScheme.surfaceVariant.copy(alpha = 0.5f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Text(
                text = if (feedback.type == FeedbackType.MISSING_BOOK) "Additional Details" else "Complete Suggestion Message",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface
              )
              Text(
                text = feedback.description.ifBlank { "No additional details provided." },
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant
              )
            }
          }

          if (!feedback.adminRemarks.isNullOrBlank()) {
            Surface(
              color = colorScheme.primaryContainer.copy(alpha = 0.55f),
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Text(
                  text = "Official Administrator Reply",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = colorScheme.onPrimaryContainer
                )
                Text(
                  text = feedback.adminRemarks,
                  style = MaterialTheme.typography.bodyMedium,
                  color = colorScheme.onPrimaryContainer
                )
              }
            }
          }
        }

        HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.5f))

        // Pinned Action Footer
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(
            onClick = onOpenReply,
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_detail_reply_btn")
          ) {
            Text("Reply / Status", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }

          if (feedback.status != FeedbackStatus.RESOLVED) {
            FilledTonalButton(
              onClick = onMarkResolved,
              enabled = !isResolving,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_feedback_detail_resolve_btn")
            ) {
              Text(
                text = if (isResolving) "Resolving..." else "Mark Resolved",
                fontWeight = FontWeight.Bold,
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

@Composable
private fun DetailInfoRow(
  label: String,
  value: String
) {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontWeight = FontWeight.SemiBold,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodyMedium,
      fontWeight = FontWeight.Medium,
      color = MaterialTheme.colorScheme.onSurface
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminFeedbackReviewDialog(
  feedback: UserFeedback,
  submitterEmail: String,
  onSave: suspend (FeedbackStatus, String?) -> Result<UserFeedback>,
  onDismiss: () -> Unit
) {
  val scope = rememberCoroutineScope()
  val colorScheme = MaterialTheme.colorScheme
  var selectedStatus by remember(feedback.id) { mutableStateOf(feedback.status) }
  var remarksInput by remember(feedback.id) { mutableStateOf(feedback.adminRemarks ?: "") }
  var isSaving by remember { mutableStateOf(false) }
  var dialogError by remember { mutableStateOf<String?>(null) }

  val roleLabel = submitterRoleDisplay(feedback.submittedByRole)
  val submittedDate = formatSuggestionTimestamp(feedback.createdAtMillis)

  Dialog(
    onDismissRequest = { if (!isSaving) onDismiss() },
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.94f)
        .widthIn(max = 520.dp)
        .heightIn(max = 660.dp)
        .testTag("admin_feedback_review_dialog"),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = colorScheme.surface)
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "Review & Reply • ${feedback.type.label}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface,
            modifier = Modifier.weight(1f)
          )
          IconButton(
            enabled = !isSaving,
            onClick = onDismiss,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(Icons.Default.Close, contentDescription = "Close")
          }
        }

        HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.5f))

        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Text(
            text = feedback.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
          )
          Text(
            text = "${feedback.submittedByName} ($roleLabel) • $submitterEmail\nSubmitted: $submittedDate",
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant
          )

          if (feedback.description.isNotBlank()) {
            Surface(
              color = colorScheme.surfaceVariant.copy(alpha = 0.45f),
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Text(
                text = feedback.description,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurface,
                modifier = Modifier.padding(10.dp)
              )
            }
          }

          Text(
            text = "Update Status",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
          )

          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            FeedbackStatus.values().forEach { status ->
              val isSelected = selectedStatus == status
              FilterChip(
                selected = isSelected,
                enabled = !isSaving,
                onClick = { selectedStatus = status },
                label = { Text(status.label, fontWeight = FontWeight.Bold) },
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_feedback_set_status_${status.name}"),
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = if (status == FeedbackStatus.RESOLVED) SageAccent else TealPrimary,
                  selectedLabelColor = Color.White
                )
              )
            }
          }

          OutlinedTextField(
            value = remarksInput,
            onValueChange = {
              remarksInput = it
              dialogError = null
            },
            label = { Text("Official Admin Reply (Visible to $roleLabel)") },
            placeholder = { Text("Write a clear reply for the student or teacher (up to 1,000 characters).") },
            supportingText = {
              Text("${remarksInput.trim().length} / 1000")
            },
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 96.dp)
              .testTag("admin_feedback_remarks_input"),
            minLines = 3,
            maxLines = 5,
            enabled = !isSaving,
            shape = RoundedCornerShape(10.dp)
          )

          if (feedback.type == FeedbackType.MISSING_BOOK) {
            Text(
              text = "Note: Updating a book request status or sending a reply does not automatically publish a book to the catalog.",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant
            )
          }

          dialogError?.let { err ->
            Text(
              text = err,
              style = MaterialTheme.typography.labelSmall,
              color = RoseAlert,
              fontWeight = FontWeight.SemiBold
            )
          }
        }

        HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.5f))

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          OutlinedButton(
            enabled = !isSaving,
            onClick = onDismiss,
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(8.dp)
          ) {
            Text(
              "Cancel",
              maxLines = 2,
              textAlign = TextAlign.Center,
              overflow = TextOverflow.Ellipsis
            )
          }

          Button(
            enabled = !isSaving,
            onClick = {
              isSaving = true
              dialogError = null
              scope.launch {
                val res = onSave(selectedStatus, remarksInput)
                isSaving = false
                if (res.isFailure) {
                  dialogError = res.exceptionOrNull()?.message ?: "Failed to update suggestion status."
                }
              }
            },
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_feedback_save_btn"),
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
            shape = RoundedCornerShape(8.dp)
          ) {
            if (isSaving) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
              Spacer(modifier = Modifier.width(6.dp))
              Text("Saving...", maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
              Text(
                "Save Reply",
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        }
      }
    }
  }
}
