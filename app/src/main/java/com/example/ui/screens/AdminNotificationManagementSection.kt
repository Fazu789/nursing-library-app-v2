package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import android.util.Log
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.BuildConfig
import com.example.data.FirebaseConfig
import com.example.data.notifications.AutoNotificationDispatchEvent
import com.example.data.notifications.AutoNotificationFailure
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationLinkValidator
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDeleteResult
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminNotificationManagementSection(
  campaigns: List<NotificationCampaign>,
  isLoading: Boolean,
  errorMessage: String?,
  isVerifiedAdmin: Boolean,
  onRefresh: () -> Unit,
  onSendManualCampaign: suspend (
    title: String,
    body: String,
    category: NotificationCategory,
    targetMode: NotificationTargetMode,
    audienceType: NotificationAudienceType,
    targetSemesters: List<Int>
  ) -> Result<NotificationCampaign>,
  onRetryCampaign: suspend (campaignId: String) -> Result<NotificationCampaign>,
  onFeedback: (message: String, isError: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  autoNotificationFailures: List<AutoNotificationFailure> = emptyList(),
  lastAutoNotificationEvent: AutoNotificationDispatchEvent? = null,
  isRecoveringStranded: Boolean = false,
  onRetryAutoNotificationIssue: (suspend (campaignId: String) -> Result<NotificationCampaign?>)? = null,
  onRecoverStrandedCampaigns: (suspend () -> Result<List<NotificationCampaign>>)? = null,
  onDismissAutoFailure: ((campaignId: String) -> Unit)? = null,
  nowMillisProvider: () -> Long = { System.currentTimeMillis() },
  onSendManualCampaignWithUrl: (suspend (
    title: String,
    body: String,
    category: NotificationCategory,
    targetMode: NotificationTargetMode,
    audienceType: NotificationAudienceType,
    targetSemesters: List<Int>,
    actionUrl: String?
  ) -> Result<NotificationCampaign>)? = null,
  onDeleteCampaign: (suspend (
    campaignId: String,
    onProgress: (deletedInboxCount: Int) -> Unit
  ) -> Result<PushCampaignDeleteResult.Deleted>)? = null
) {
  val colorScheme = MaterialTheme.colorScheme
  val scope = rememberCoroutineScope()

  if (!isVerifiedAdmin) {
    Surface(
      modifier = modifier
        .fillMaxWidth()
        .padding(16.dp)
        .testTag("admin_notif_unauthorized"),
      color = colorScheme.errorContainer,
      shape = RoundedCornerShape(14.dp)
    ) {
      Row(
        modifier = Modifier.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = colorScheme.onErrorContainer)
        Text(
          text = "Only verified active administrators can manage push notification campaigns.",
          style = MaterialTheme.typography.bodyMedium,
          color = colorScheme.onErrorContainer
        )
      }
    }
    return
  }

  var title by remember { mutableStateOf("") }
  var body by remember { mutableStateOf("") }
  var actionUrl by remember { mutableStateOf("") }
  val urlValidation = remember(actionUrl) {
    NotificationLinkValidator.validateOptionalHttpsUrl(actionUrl, "Link URL")
  }
  val normalizedActionUrl = urlValidation.getOrNull()
  val urlError = urlValidation.exceptionOrNull()?.message
  LaunchedEffect(actionUrl, urlError) {
    if (BuildConfig.DEBUG && urlError != null) {
      Log.d(
        "NotifUrlValidation",
        "Rejected URL input: ${NotificationLinkValidator.describeInputCodePoints(actionUrl)} error=$urlError"
      )
    }
  }
  var pendingPreviewUrl by remember { mutableStateOf<String?>(null) }
  var category by remember { mutableStateOf(NotificationCategory.ANNOUNCEMENT) }
  var targetMode by remember { mutableStateOf(NotificationTargetMode.ALL_USERS) }
  var audienceType by remember { mutableStateOf(NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS) }
  var selectedSemesters by remember { mutableStateOf<Set<Int>>(emptySet()) }
  var showPreviewDialog by remember { mutableStateOf(false) }
  var formError by remember { mutableStateOf<String?>(null) }
  var isSending by remember { mutableStateOf(false) }
  var retryingCampaignId by remember { mutableStateOf<String?>(null) }
  var pendingDeleteCampaign by remember { mutableStateOf<NotificationCampaign?>(null) }
  var deletingCampaignId by remember { mutableStateOf<String?>(null) }
  var deletingProgressCount by remember { mutableStateOf(0) }

  val nowMillis = nowMillisProvider()
  val campaignsById = remember(campaigns) { campaigns.associateBy { it.id } }
  val mergedAutoIssues = remember(autoNotificationFailures, campaigns, lastAutoNotificationEvent, nowMillis) {
    val byId = linkedMapOf<String, AutoNotificationFailure>()
    autoNotificationFailures.forEach { failure ->
      byId[failure.campaignId] = failure
    }
    campaigns.forEach { campaign ->
      if (!campaign.isAutomatic) return@forEach
      val needsAttention = campaign.status == NotificationCampaignStatus.FAILED ||
        campaign.status == NotificationCampaignStatus.PARTIAL_FAILURE ||
        campaign.status == NotificationCampaignStatus.BACKEND_NOT_CONFIGURED ||
        campaign.status == NotificationCampaignStatus.QUEUED ||
        campaign.isStaleProcessing(nowMillis = nowMillis)
      if (needsAttention && !byId.containsKey(campaign.id)) {
        val detail = campaign.lastError?.takeIf { it.isNotBlank() } ?: when {
          campaign.status == NotificationCampaignStatus.QUEUED ->
            "Queued — awaiting Worker dispatch; safe to retry."
          campaign.isStaleProcessing(nowMillis = nowMillis) ->
            "Stale Processing (>= 90s) — Worker may have timed out; safe to recover."
          else -> "Automatic notification ended in ${campaign.status.label} state."
        }
        byId[campaign.id] = AutoNotificationFailure(
          campaignId = campaign.id,
          category = campaign.category,
          contentId = campaign.contentId,
          contentTitle = campaign.contentTitle ?: campaign.title,
          status = campaign.status,
          errorMessage = detail,
          occurredAtMillis = campaign.updatedAtMillis,
          hasPendingPayloadRetry = false
        )
      }
    }
    if (lastAutoNotificationEvent != null &&
      lastAutoNotificationEvent.isError &&
      lastAutoNotificationEvent.campaignId.isNotBlank() &&
      !byId.containsKey(lastAutoNotificationEvent.campaignId)
    ) {
      byId[lastAutoNotificationEvent.campaignId] = AutoNotificationFailure(
        campaignId = lastAutoNotificationEvent.campaignId,
        category = lastAutoNotificationEvent.category,
        contentId = null,
        contentTitle = lastAutoNotificationEvent.contentTitle,
        status = lastAutoNotificationEvent.status,
        errorMessage = lastAutoNotificationEvent.message,
        occurredAtMillis = lastAutoNotificationEvent.id,
        hasPendingPayloadRetry = false
      )
    }
    byId.values.toList()
  }
  val hasRecoverableTargets = remember(mergedAutoIssues, campaigns, nowMillis) {
    mergedAutoIssues.any { issue ->
      val matched = campaignsById[issue.campaignId]
      matched == null ||
        matched.status.isRetryable ||
        matched.isStaleProcessing(nowMillis = nowMillis)
    } || campaigns.any { it.status == NotificationCampaignStatus.QUEUED || it.isStaleProcessing(nowMillis) }
  }

  val availableAudiences = remember(targetMode) {
    if (targetMode == NotificationTargetMode.ALL_USERS) {
      listOf(
        NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
        NotificationAudienceType.STUDENTS_ONLY,
        NotificationAudienceType.TEACHERS_ONLY
      )
    } else {
      listOf(
        NotificationAudienceType.SELECTED_SEMESTER_STUDENTS,
        NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS
      )
    }
  }

  // Keep audience aligned when switching Target Mode
  LaunchedEffect(targetMode) {
    if (audienceType !in availableAudiences) {
      audienceType = availableAudiences.first()
    }
  }

  if (showPreviewDialog) {
    val previewActionUrl = pendingPreviewUrl
    NotificationPreviewDialog(
      title = title.trim(),
      body = body.trim(),
      actionUrl = previewActionUrl,
      category = category,
      audienceType = audienceType,
      targetSemesters = selectedSemesters.sorted(),
      isSending = isSending,
      onConfirmSend = {
        if (isSending) return@NotificationPreviewDialog
        isSending = true
        scope.launch {
          val res = try {
            val targetSemList = if (targetMode == NotificationTargetMode.SEMESTER_WISE) {
              selectedSemesters.sorted()
            } else {
              emptyList()
            }
            if (onSendManualCampaignWithUrl != null) {
              onSendManualCampaignWithUrl(
                title.trim(),
                body.trim(),
                category,
                targetMode,
                audienceType,
                targetSemList,
                previewActionUrl
              )
            } else if (previewActionUrl == null) {
              onSendManualCampaign(
                title.trim(),
                body.trim(),
                category,
                targetMode,
                audienceType,
                targetSemList
              )
            } else {
              Result.failure(
                IllegalStateException("Link notification sender is not configured on this screen.")
              )
            }
          } finally {
            isSending = false
          }
          if (res.isSuccess) {
            val saved = res.getOrThrow()
            showPreviewDialog = false
            pendingPreviewUrl = null
            title = ""
            body = ""
            actionUrl = ""
            selectedSemesters = emptySet()
            formError = null
            val feedbackText = if (saved.status != NotificationCampaignStatus.ACCEPTED_BY_FCM &&
              !saved.lastError.isNullOrBlank()
            ) {
              "Campaign \"${saved.title}\" recorded (${saved.status.label}): ${saved.lastError}"
            } else {
              "Campaign \"${saved.title}\" recorded (${saved.status.label})."
            }
            val isErr = saved.status == NotificationCampaignStatus.FAILED ||
              saved.status == NotificationCampaignStatus.BACKEND_NOT_CONFIGURED ||
              (saved.status == NotificationCampaignStatus.QUEUED && !saved.lastError.isNullOrBlank())
            onFeedback(feedbackText, isErr)
          } else {
            val err = res.exceptionOrNull()?.message ?: "Failed to create notification campaign."
            formError = err
            showPreviewDialog = false
            pendingPreviewUrl = null
            onFeedback(err, true)
          }
        }
      },
      onDismiss = {
        if (!isSending) {
          showPreviewDialog = false
          pendingPreviewUrl = null
        }
      }
    )
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("admin_notif_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Notification Management",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface,
            modifier = Modifier.testTag("admin_notif_section_title")
          )
          Text(
            text = "Send targeted announcements and monitor automatic publication alerts.",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant
          )
        }
        IconButton(
          onClick = onRefresh,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("admin_notif_refresh_btn")
        ) {
          Icon(Icons.Default.Refresh, contentDescription = "Refresh Notification Campaigns")
        }
      }
    }

    if (!FirebaseConfig.isPushNotificationDispatchConfigured()) {
      item {
        Surface(
          color = AmberAlert.copy(alpha = 0.14f),
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.35f)),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_notif_backend_notice")
        ) {
          Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
          ) {
            Icon(Icons.Default.Info, contentDescription = null, tint = AmberAlert, modifier = Modifier.size(18.dp))
            Text(
              text = "Trusted push Worker endpoint is not yet configured. Campaigns are safely saved in Firestore and marked 'Awaiting Backend Dispatch' until you deploy /push-notification-worker and configure PUSH_NOTIFICATION_DISPATCH_ENDPOINT.",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurface
            )
          }
        }
      }
    }

    if (mergedAutoIssues.isNotEmpty() || hasRecoverableTargets) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_notif_auto_issues_card"),
          shape = RoundedCornerShape(14.dp),
          colors = CardDefaults.cardColors(containerColor = RoseAlert.copy(alpha = 0.08f)),
          border = BorderStroke(1.dp, RoseAlert.copy(alpha = 0.35f))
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
              Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = RoseAlert,
                modifier = Modifier.size(20.dp)
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Automatic Notification Issues (${mergedAutoIssues.size})",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = RoseAlert
                )
                Text(
                  text = "Content is already published. Retry failed or stranded queued alerts safely without creating duplicates.",
                  style = MaterialTheme.typography.labelSmall,
                  color = colorScheme.onSurfaceVariant
                )
              }
            }

            mergedAutoIssues.forEach { issue ->
              val matched = campaignsById[issue.campaignId]
              val isActiveProcessing = matched != null &&
                matched.status == NotificationCampaignStatus.PROCESSING &&
                !matched.isStaleProcessing(nowMillis = nowMillis)
              val canRetryIssue = !isActiveProcessing && (
                matched == null ||
                  matched.status.isRetryable ||
                  matched.isStaleProcessing(nowMillis = nowMillis)
                )
              val isItemRetrying = retryingCampaignId == issue.campaignId

              Surface(
                color = colorScheme.surface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("admin_notif_auto_issue_${issue.campaignId}")
              ) {
                Column(
                  modifier = Modifier.padding(10.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Top
                  ) {
                    FlowRow(
                      modifier = Modifier
                        .weight(1f)
                        .padding(top = 6.dp),
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                      verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                      Surface(
                        color = colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(6.dp)
                      ) {
                        Text(
                          text = issue.category.shortLabel,
                          style = MaterialTheme.typography.labelSmall,
                          fontWeight = FontWeight.Bold,
                          color = colorScheme.onSecondaryContainer,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                      Surface(
                        color = AmberAlert.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(6.dp)
                      ) {
                        Text(
                          text = issue.status?.label ?: "Pending Dispatch",
                          style = MaterialTheme.typography.labelSmall,
                          fontWeight = FontWeight.Bold,
                          color = if (issue.status == NotificationCampaignStatus.QUEUED) AmberAlert else RoseAlert,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                    }
                    if (onDismissAutoFailure != null && issue.status != NotificationCampaignStatus.QUEUED) {
                      IconButton(
                        onClick = { onDismissAutoFailure(issue.campaignId) },
                        modifier = Modifier
                          .minimumInteractiveComponentSize()
                          .testTag("admin_notif_auto_dismiss_${issue.campaignId}")
                      ) {
                        Icon(
                          imageVector = Icons.Default.Close,
                          contentDescription = "Dismiss notification issue",
                          modifier = Modifier.size(16.dp)
                        )
                      }
                    }
                  }

                  Text(
                    text = issue.contentTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface
                  )
                  Text(
                    text = issue.errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = RoseAlert
                  )

                  if (isActiveProcessing) {
                    Text(
                      text = "Processing on server — retry disabled for 90s to avoid duplicates.",
                      style = MaterialTheme.typography.labelSmall,
                      color = AmberAlert,
                      fontWeight = FontWeight.SemiBold
                    )
                  } else if (canRetryIssue) {
                    OutlinedButton(
                      enabled = retryingCampaignId == null && !isRecoveringStranded,
                      onClick = {
                        retryingCampaignId = issue.campaignId
                        scope.launch {
                          val outcome = try {
                            if (onRetryAutoNotificationIssue != null) {
                              onRetryAutoNotificationIssue(issue.campaignId)
                            } else {
                              onRetryCampaign(issue.campaignId).map { it }
                            }
                          } finally {
                            retryingCampaignId = null
                          }
                          outcome.fold(
                            onSuccess = { updated ->
                              val statusLabel = updated?.status?.label ?: "Dispatched"
                              val isErr = updated?.status == NotificationCampaignStatus.FAILED ||
                                updated?.status == NotificationCampaignStatus.BACKEND_NOT_CONFIGURED
                              onFeedback(
                                "Automatic notification for \"${issue.contentTitle}\": $statusLabel.",
                                isErr
                              )
                            },
                            onFailure = { err ->
                              onFeedback(err.message ?: "Retry failed.", true)
                            }
                          )
                        }
                      },
                      modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("admin_notif_auto_retry_${issue.campaignId}"),
                      shape = RoundedCornerShape(8.dp)
                    ) {
                      if (isItemRetrying) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Retrying...")
                      } else {
                        Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Retry Notification", fontWeight = FontWeight.Bold)
                      }
                    }
                  }
                }
              }
            }

            if (onRecoverStrandedCampaigns != null && hasRecoverableTargets) {
              Button(
                enabled = !isRecoveringStranded && retryingCampaignId == null,
                onClick = {
                  scope.launch {
                    val res = onRecoverStrandedCampaigns()
                    res.fold(
                      onSuccess = { recovered ->
                        onFeedback(
                          if (recovered.isEmpty()) {
                            "No eligible queued or failed campaigns needed recovery."
                          } else {
                            "Processed recovery for ${recovered.size} notification campaign(s)."
                          },
                          false
                        )
                      },
                      onFailure = { err ->
                        onFeedback(err.message ?: "Failed recovering queued campaigns.", true)
                      }
                    )
                  }
                },
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_notif_recover_stranded_btn"),
                shape = RoundedCornerShape(10.dp)
              ) {
                if (isRecoveringStranded) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text("Recovering Pending Alerts...", fontWeight = FontWeight.Bold)
                } else {
                  Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(8.dp))
                  Text("Retry Pending / Failed", fontWeight = FontWeight.Bold)
                }
              }
            }
          }
        }
      }
    }

    // Manual Announcement Composer Card
    item {
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_notif_composer_card"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        border = CardDefaults.outlinedCardBorder()
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Text(
            text = "Send Manual Notification",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = TealPrimary
          )

          OutlinedTextField(
            value = title,
            onValueChange = {
              title = it.take(140)
              formError = null
            },
            label = { Text("Notification Title *") },
            placeholder = { Text("e.g. B.Sc. Semester 4 Exam Schedule Released") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_notif_title_input"),
            shape = RoundedCornerShape(10.dp)
          )

          OutlinedTextField(
            value = body,
            onValueChange = {
              body = it.take(1000)
              formError = null
            },
            label = { Text("Message *") },
            placeholder = { Text("Write a clear, concise notification message for students and teachers...") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_notif_body_input"),
            shape = RoundedCornerShape(10.dp)
          )

          // Optional HTTPS Link Field
          OutlinedTextField(
            value = actionUrl,
            onValueChange = { raw ->
              // Do not mutate composing text mid-keystroke; invisible format chars and edge whitespace
              // are handled reactively for validation and normalized cleanly on Preview/Submit.
              actionUrl = raw.take(NotificationLinkValidator.MAX_URL_LENGTH + 128)
              formError = null
            },
            label = { Text("Optional Link URL (HTTPS)") },
            placeholder = { Text("https://example.com/notice") },
            singleLine = true,
            isError = urlError != null,
            keyboardOptions = KeyboardOptions(
              capitalization = KeyboardCapitalization.None,
              autoCorrectEnabled = false,
              keyboardType = KeyboardType.Uri,
              imeAction = ImeAction.Done
            ),
            leadingIcon = {
              Icon(Icons.Default.Link, contentDescription = null)
            },
            trailingIcon = if (actionUrl.isNotEmpty()) {
              {
                IconButton(
                  onClick = {
                    actionUrl = ""
                    pendingPreviewUrl = null
                    formError = null
                  },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("admin_notif_clear_url_btn")
                ) {
                  Icon(Icons.Default.Close, contentDescription = "Clear link URL")
                }
              }
            } else {
              null
            },
            supportingText = {
              Text(
                text = urlError ?: "Optional web address users can open (must start with https://).",
                color = if (urlError != null) RoseAlert else colorScheme.onSurfaceVariant,
                modifier = if (urlError != null) Modifier.testTag("admin_notif_url_error") else Modifier
              )
            },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_notif_url_input"),
            shape = RoundedCornerShape(10.dp)
          )

          Text(
            text = "Targeting Mode",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            FilterChip(
              selected = targetMode == NotificationTargetMode.ALL_USERS,
              onClick = { targetMode = NotificationTargetMode.ALL_USERS },
              label = { Text("All Users") },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_notif_mode_all")
            )
            FilterChip(
              selected = targetMode == NotificationTargetMode.SEMESTER_WISE,
              onClick = { targetMode = NotificationTargetMode.SEMESTER_WISE },
              label = { Text("Semester-Wise (1–8)") },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_notif_mode_semester")
            )
          }

          Text(
            text = "Target Audience",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            availableAudiences.forEach { option ->
              FilterChip(
                selected = audienceType == option,
                onClick = { audienceType = option },
                label = { Text(option.label, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_notif_audience_${option.key}")
              )
            }
          }

          if (targetMode == NotificationTargetMode.SEMESTER_WISE) {
            Text(
              text = "Select Semesters (Semester 1 to Semester 8)",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              (1..8).forEach { sem ->
                val isSelected = sem in selectedSemesters
                FilterChip(
                  selected = isSelected,
                  onClick = {
                    selectedSemesters = if (isSelected) selectedSemesters - sem else selectedSemesters + sem
                    formError = null
                  },
                  label = { Text("Sem $sem") },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_notif_sem_$sem")
                )
              }
            }
          }

          formError?.let { err ->
            Text(
              text = err,
              style = MaterialTheme.typography.labelSmall,
              color = RoseAlert,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.testTag("admin_notif_form_error")
            )
          }

          Button(
            onClick = {
              when {
                title.trim().isBlank() -> formError = "Notification title is required."
                body.trim().isBlank() -> formError = "Notification message is required."
                urlValidation.isFailure -> {
                  formError = urlError ?: "Enter a valid https:// link URL."
                }
                targetMode == NotificationTargetMode.SEMESTER_WISE && selectedSemesters.isEmpty() ->
                  formError = "Select at least one semester (1–8) for semester-wise targeting."
                else -> {
                  val cleanUrl = normalizedActionUrl
                  actionUrl = cleanUrl.orEmpty()
                  pendingPreviewUrl = cleanUrl
                  formError = null
                  showPreviewDialog = true
                }
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_notif_preview_btn"),
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
            shape = RoundedCornerShape(10.dp)
          ) {
            Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Preview Notification", fontWeight = FontWeight.Bold)
          }
        }
      }
    }

    // Campaign History Header
    item {
      Text(
        text = "Campaign History (${campaigns.size})",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = colorScheme.onSurface
      )
    }

    errorMessage?.let { err ->
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_notif_error_card"),
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = colorScheme.errorContainer)
        ) {
          Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = "Firestore error",
                tint = colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp)
              )
              Text(
                text = "Firestore Campaign Access Error",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onErrorContainer
              )
            }
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onErrorContainer
            )
            OutlinedButton(
              onClick = onRefresh,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_notif_retry_btn")
            ) {
              Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Retry")
            }
          }
        }
      }
    }

    if (isLoading && campaigns.isEmpty()) {
      item {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .padding(28.dp)
            .testTag("admin_notif_loading_state"),
          contentAlignment = Alignment.Center
        ) {
          CircularProgressIndicator(color = TealPrimary)
        }
      }
    } else if (campaigns.isEmpty() && errorMessage == null) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_notif_empty_state"),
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
            Icon(Icons.Outlined.Campaign, contentDescription = null, tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
            Text(
              text = "No notification campaigns yet",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "Publishing books, syllabus, research papers, or PYQs—or sending a manual announcement above—will appear here with real dispatch status.",
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
          }
        }
      }
    } else {
      items(campaigns, key = { it.id }) { campaign ->
        AdminCampaignCard(
          campaign = campaign,
          isStaleProcessing = campaign.isStaleProcessing(nowMillis = nowMillis),
          isRetrying = retryingCampaignId == campaign.id || isRecoveringStranded,
          isDeleting = deletingCampaignId == campaign.id,
          deletingProgressCount = if (deletingCampaignId == campaign.id) deletingProgressCount else campaign.deleteDeletedCount,
          onRetryClick = {
            if (retryingCampaignId != null || deletingCampaignId != null || isRecoveringStranded) return@AdminCampaignCard
            retryingCampaignId = campaign.id
            scope.launch {
              val res = try {
                onRetryCampaign(campaign.id)
              } finally {
                retryingCampaignId = null
              }
              if (res.isSuccess) {
                val updated = res.getOrThrow()
                val feedbackText = if (updated.status != NotificationCampaignStatus.ACCEPTED_BY_FCM &&
                  !updated.lastError.isNullOrBlank()
                ) {
                  "Retry completed for \"${updated.title}\" (${updated.status.label}): ${updated.lastError}"
                } else {
                  "Retry completed for \"${updated.title}\" (${updated.status.label})."
                }
                val isErr = updated.status == NotificationCampaignStatus.FAILED ||
                  updated.status == NotificationCampaignStatus.BACKEND_NOT_CONFIGURED ||
                  (updated.status == NotificationCampaignStatus.QUEUED && !updated.lastError.isNullOrBlank())
                onFeedback(feedbackText, isErr)
              } else {
                onFeedback(res.exceptionOrNull()?.message ?: "Retry failed.", true)
              }
            }
          },
          onDeleteClick = if (onDeleteCampaign != null) {
            {
              if (deletingCampaignId == null && retryingCampaignId == null && !isRecoveringStranded &&
                campaign.status != NotificationCampaignStatus.PROCESSING
              ) {
                pendingDeleteCampaign = campaign
              }
            }
          } else {
            null
          }
        )
      }
    }
  }

  pendingDeleteCampaign?.let { targetCampaign ->
    val isResuming = targetCampaign.status == NotificationCampaignStatus.DELETING
    AlertDialog(
      onDismissRequest = {
        if (deletingCampaignId == null) pendingDeleteCampaign = null
      },
      modifier = Modifier.testTag("admin_notif_delete_dialog"),
      title = {
        Text(
          text = if (isResuming) "Resume Campaign Delete?" else "Delete Campaign?",
          fontWeight = FontWeight.Bold
        )
      },
      text = {
        Text(
          text = buildString {
            append("\"${targetCampaign.title}\" will be checked against recipient inboxes on the server (ignoring cached counters). ")
            append("Any matching student inbox notifications will be removed first, then the campaign record will be deleted permanently. ")
            append("Pending retries and auto-recovery will be cancelled.")
            if (isResuming && targetCampaign.deleteDeletedCount > 0) {
              append("\n\nAlready removed: ${targetCampaign.deleteDeletedCount} inbox notification(s).")
            }
          },
          style = MaterialTheme.typography.bodyMedium
        )
      },
      confirmButton = {
        Button(
          onClick = {
            val deleteHandler = onDeleteCampaign ?: return@Button
            val targetId = targetCampaign.id
            val targetTitle = targetCampaign.title
            pendingDeleteCampaign = null
            deletingCampaignId = targetId
            deletingProgressCount = targetCampaign.deleteDeletedCount
            scope.launch {
              val res = try {
                deleteHandler(targetId) { count ->
                  deletingProgressCount = count
                }
              } finally {
                deletingCampaignId = null
              }
              if (res.isSuccess) {
                val info = res.getOrThrow()
                val msg = if (info.deletedInboxCount > 0) {
                  "Deleted \"$targetTitle\" and ${info.deletedInboxCount} recipient inbox notification(s)."
                } else {
                  "Deleted \"$targetTitle\" from history."
                }
                onFeedback(msg, false)
              } else {
                onFeedback(res.exceptionOrNull()?.message ?: "Failed to delete campaign.", true)
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_notif_confirm_delete_btn")
        ) {
          Text(if (isResuming) "Resume Delete" else "Delete Permanently", fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(
          onClick = { pendingDeleteCampaign = null },
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_notif_cancel_delete_btn")
        ) {
          Text("Cancel")
        }
      }
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminCampaignCard(
  campaign: NotificationCampaign,
  isStaleProcessing: Boolean,
  isRetrying: Boolean,
  isDeleting: Boolean = false,
  deletingProgressCount: Int = 0,
  onRetryClick: () -> Unit,
  onDeleteClick: (() -> Unit)? = null
) {
  val colorScheme = MaterialTheme.colorScheme
  val (statusBg, statusFg) = campaignStatusColors(campaign.status)
  val formattedDate = remember(campaign.createdAtMillis) {
    SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(campaign.createdAtMillis))
  }
  val isActiveProcessing = campaign.status == NotificationCampaignStatus.PROCESSING && !isStaleProcessing
  val canRetryNow = campaign.status.isRetryable || isStaleProcessing

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("admin_notif_campaign_${campaign.id}"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.7f))
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Surface(color = colorScheme.secondaryContainer, shape = RoundedCornerShape(6.dp)) {
          Text(
            text = campaign.category.shortLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }
        Surface(color = colorScheme.surfaceVariant, shape = RoundedCornerShape(6.dp)) {
          Text(
            text = if (campaign.isAutomatic) "Auto-Published" else "Manual",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }
        Surface(
          color = statusBg,
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.testTag("admin_notif_status_${campaign.id}")
        ) {
          Text(
            text = campaign.status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = statusFg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
          )
        }
      }

      Text(
        text = campaign.title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = colorScheme.onSurface
      )
      Text(
        text = campaign.body,
        style = MaterialTheme.typography.bodySmall,
        color = colorScheme.onSurfaceVariant
      )

      campaign.actionUrl?.takeIf { it.isNotBlank() }?.let { link ->
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_notif_campaign_url_${campaign.id}")
        ) {
          Icon(
            imageVector = Icons.Default.Link,
            contentDescription = null,
            tint = TealPrimary,
            modifier = Modifier.size(16.dp)
          )
          Text(
            text = link,
            style = MaterialTheme.typography.labelSmall,
            color = TealPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      Text(
        text = "Audience: ${campaign.audienceSummary}",
        style = MaterialTheme.typography.labelSmall,
        color = TealPrimary,
        fontWeight = FontWeight.SemiBold
      )
      Text(
        text = buildString {
          append("Created: $formattedDate • Attempts: ${campaign.attemptCount}")
          if (campaign.batchCount > 0) {
            append(" • Batches: ${campaign.batchCount}")
          }
        },
        style = MaterialTheme.typography.labelSmall,
        color = colorScheme.onSurfaceVariant
      )

      // Honest Backend Dispatch Telemetry (Never fakes "Delivered")
      Surface(
        color = colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = "Targets: ${campaign.targetUserCount} • Inbox Saved: ${campaign.inboxWrittenCount}",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold
          )
          Text(
            text = "FCM Accepted: ${campaign.fcmAcceptedCount} • FCM Failed: ${campaign.fcmFailedCount} • Invalid Tokens Cleaned: ${campaign.invalidTokensCleanedCount}",
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant
          )
          if (campaign.fcmAcceptedCount > campaign.targetUserCount && campaign.targetUserCount > 0) {
            Text(
              text = "Multiple registered devices/tokens per user can make FCM Accepted exceed Targets.",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant
            )
          }
          if (campaign.fcmFailedCount > 0 && campaign.invalidTokensCleanedCount == campaign.fcmFailedCount) {
            Text(
              text = "All failed sends were invalid/unregistered tokens that were cleaned; retrying safely avoids duplicate inbox alerts.",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant
            )
          }
          if (campaign.status == NotificationCampaignStatus.ACCEPTED_BY_FCM) {
            Text(
              text = "Note: FCM accepted the push request; physical delivery depends on device connectivity.",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant
            )
          }
        }
      }

      if (campaign.isContinuationPending) {
        Text(
          text = "Multi-batch continuation pending (Batch ${campaign.batchCount}) — remaining recipients continue automatically while connected.",
          style = MaterialTheme.typography.labelSmall,
          color = Color(0xFF1565C0),
          fontWeight = FontWeight.SemiBold
        )
      } else if (campaign.status == NotificationCampaignStatus.QUEUED) {
        Text(
          text = "Queued — awaiting Worker dispatch; safe to retry without duplicate notifications.",
          style = MaterialTheme.typography.labelSmall,
          color = AmberAlert,
          fontWeight = FontWeight.SemiBold
        )
      } else if (isActiveProcessing) {
        Text(
          text = "Processing on server (< 90s active lock) — retry disabled to prevent duplicates.",
          style = MaterialTheme.typography.labelSmall,
          color = Color(0xFF1565C0),
          fontWeight = FontWeight.SemiBold
        )
      } else if (isStaleProcessing) {
        Text(
          text = "Stale Processing (>= 90s) — Worker may have timed out; safe to recover.",
          style = MaterialTheme.typography.labelSmall,
          color = AmberAlert,
          fontWeight = FontWeight.SemiBold
        )
      }

      campaign.lastError?.takeIf { it.isNotBlank() }?.let { err ->
        Text(
          text = "Status Detail: $err",
          style = MaterialTheme.typography.labelSmall,
          color = if (campaign.status == NotificationCampaignStatus.FAILED) RoseAlert else AmberAlert
        )
      }

      if (campaign.status == NotificationCampaignStatus.DELETING) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          if (isDeleting) {
            LinearProgressIndicator(
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_notif_delete_progress_${campaign.id}"),
              color = RoseAlert
            )
          }
          Text(
            text = if (isDeleting) {
              "Deleting… $deletingProgressCount inbox notification(s) removed"
            } else {
              "Delete paused ($deletingProgressCount inbox notification(s) removed) — tap Resume Delete to finish."
            },
            style = MaterialTheme.typography.labelSmall,
            color = RoseAlert,
            fontWeight = FontWeight.SemiBold
          )
          campaign.deleteLastError?.takeIf { it.isNotBlank() }?.let { err ->
            Text(
              text = "Delete Detail: $err",
              style = MaterialTheme.typography.labelSmall,
              color = RoseAlert
            )
          }
        }
      } else if (campaign.status == NotificationCampaignStatus.PROCESSING) {
        Text(
          text = "Delete disabled while PROCESSING (wait or recover stale processing first).",
          style = MaterialTheme.typography.labelSmall,
          color = colorScheme.onSurfaceVariant
        )
      }

      val isProcessingAny = campaign.status == NotificationCampaignStatus.PROCESSING
      val isDeletingState = campaign.status == NotificationCampaignStatus.DELETING
      if (canRetryNow || onDeleteClick != null) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          if (canRetryNow && !isDeletingState) {
            OutlinedButton(
              onClick = onRetryClick,
              enabled = !isRetrying && !isDeleting,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_notif_retry_${campaign.id}"),
              shape = RoundedCornerShape(8.dp)
            ) {
              if (isRetrying) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Retrying...")
              } else {
                Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = if (isStaleProcessing) "Recover Stale Processing" else "Retry Campaign Safely",
                  fontWeight = FontWeight.Bold
                )
              }
            }
          }
          if (onDeleteClick != null) {
            OutlinedButton(
              onClick = onDeleteClick,
              enabled = !isProcessingAny && !isRetrying && !isDeleting,
              colors = ButtonDefaults.outlinedButtonColors(contentColor = RoseAlert),
              border = BorderStroke(
                1.dp,
                if (!isProcessingAny && !isRetrying && !isDeleting) RoseAlert.copy(alpha = 0.7f) else colorScheme.outlineVariant
              ),
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_notif_delete_${campaign.id}"),
              shape = RoundedCornerShape(8.dp)
            ) {
              if (isDeleting) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = RoseAlert)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Deleting...")
              } else {
                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = if (isDeletingState) "Resume Delete" else "Delete",
                  fontWeight = FontWeight.Bold
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun NotificationPreviewDialog(
  title: String,
  body: String,
  actionUrl: String? = null,
  category: NotificationCategory,
  audienceType: NotificationAudienceType,
  targetSemesters: List<Int>,
  isSending: Boolean,
  onConfirmSend: () -> Unit,
  onDismiss: () -> Unit
) {
  val colorScheme = MaterialTheme.colorScheme
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.92f)
        .widthIn(max = 500.dp)
        .testTag("admin_notif_preview_dialog"),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = colorScheme.surface)
    ) {
      Column(
        modifier = Modifier
          .verticalScroll(rememberScrollState())
          .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Text(
          text = "Notification Preview",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold
        )

        // Realistic Android push card preview
        Surface(
          color = colorScheme.surfaceVariant.copy(alpha = 0.7f),
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, colorScheme.outlineVariant)
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Text(
              text = "Nursing Library • ${category.label} • Now",
              style = MaterialTheme.typography.labelSmall,
              color = TealPrimary,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = title,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface
            )
            Text(
              text = body,
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onSurfaceVariant
            )
            if (!actionUrl.isNullOrBlank()) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("admin_notif_preview_url")
              ) {
                Icon(
                  imageVector = Icons.Default.Link,
                  contentDescription = null,
                  tint = TealPrimary,
                  modifier = Modifier.size(16.dp)
                )
                Text(
                  text = actionUrl,
                  style = MaterialTheme.typography.labelSmall,
                  color = TealPrimary,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }
          }
        }

        val semSummary = if (targetSemesters.isNotEmpty()) {
          "Semesters: ${targetSemesters.joinToString(", ") { "Sem $it" }}"
        } else {
          "Semesters: All Semesters"
        }
        Text(
          text = "Audience: ${audienceType.label}\n$semSummary\nUser notification preferences will be strictly enforced on the server.",
          style = MaterialTheme.typography.bodySmall,
          color = colorScheme.onSurfaceVariant
        )

        val previewFontScale = LocalDensity.current.fontScale
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
          if (maxWidth < 300.dp || previewFontScale >= 1.5f) {
            Column(
              modifier = Modifier.fillMaxWidth(),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Button(
                onClick = onConfirmSend,
                enabled = !isSending,
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_notif_confirm_send_btn")
              ) {
                if (isSending) {
                  CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Sending...", textAlign = TextAlign.Center)
                } else {
                  Text("Confirm & Send", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
              }
              OutlinedButton(
                onClick = onDismiss,
                enabled = !isSending,
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
              ) {
                Text("Edit", textAlign = TextAlign.Center)
              }
            }
          } else {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              OutlinedButton(
                onClick = onDismiss,
                enabled = !isSending,
                modifier = Modifier
                  .weight(1f)
                  .defaultMinSize(minHeight = 48.dp)
              ) {
                Text("Edit", textAlign = TextAlign.Center)
              }
              Button(
                onClick = onConfirmSend,
                enabled = !isSending,
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                modifier = Modifier
                  .weight(1f)
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_notif_confirm_send_btn")
              ) {
                if (isSending) {
                  CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Sending...", textAlign = TextAlign.Center)
                } else {
                  Text("Confirm & Send", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
              }
            }
          }
        }
      }
    }
  }
}

private fun campaignStatusColors(status: NotificationCampaignStatus): Pair<Color, Color> {
  return when (status) {
    NotificationCampaignStatus.QUEUED -> AmberAlert.copy(alpha = 0.16f) to AmberAlert
    NotificationCampaignStatus.PROCESSING -> Color(0xFF1565C0).copy(alpha = 0.16f) to Color(0xFF1565C0)
    NotificationCampaignStatus.ACCEPTED_BY_FCM -> SageAccent.copy(alpha = 0.16f) to SageAccent
    NotificationCampaignStatus.PARTIAL_FAILURE -> AmberAlert.copy(alpha = 0.2f) to AmberAlert
    NotificationCampaignStatus.FAILED -> RoseAlert.copy(alpha = 0.16f) to RoseAlert
    NotificationCampaignStatus.BACKEND_NOT_CONFIGURED -> Color(0xFF6A1B9A).copy(alpha = 0.14f) to Color(0xFF6A1B9A)
    NotificationCampaignStatus.DELETING -> RoseAlert.copy(alpha = 0.22f) to RoseAlert
  }
}
