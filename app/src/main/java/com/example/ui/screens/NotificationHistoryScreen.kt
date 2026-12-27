package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationLinkOpenResult
import com.example.data.notifications.NotificationLinkOpener
import com.example.data.notifications.UserInboxNotification
import com.example.ui.NursingViewModel
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NotificationHistoryScreen(
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onOpenSettings: () -> Unit,
  modifier: Modifier = Modifier
) {
  val currentUser by viewModel.currentUser.collectAsState()
  val notifications by viewModel.pushNotifications.collectAsState()
  val isLoading by viewModel.isLoadingPushNotifications.collectAsState()
  val errorMessage by viewModel.pushNotificationsError.collectAsState()
  val unreadCount by viewModel.unreadPushNotificationCount.collectAsState()
  val deletingIds by viewModel.deletingPushNotificationIds.collectAsState()
  val isClearingAll by viewModel.isClearingAllPushNotifications.collectAsState()
  val pendingExternalNotifUrl by viewModel.pendingExternalNotificationUrl.collectAsState()
  val notificationLinkError by viewModel.notificationLinkErrorMessage.collectAsState()
  val colorScheme = MaterialTheme.colorScheme
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(pendingExternalNotifUrl) {
    val req = pendingExternalNotifUrl ?: return@LaunchedEffect
    val consumed = viewModel.takePendingExternalNotificationUrl(req.eventId) ?: return@LaunchedEffect
    when (val result = NotificationLinkOpener.launchValidatedUrl(context, consumed.url)) {
      is NotificationLinkOpenResult.InvalidUrl -> viewModel.reportNotificationLinkError(result.reason)
      is NotificationLinkOpenResult.UnavailableApp -> viewModel.reportNotificationLinkError(result.reason)
      else -> Unit
    }
  }

  LaunchedEffect(notificationLinkError) {
    val err = notificationLinkError ?: return@LaunchedEffect
    snackbarHostState.currentSnackbarData?.dismiss()
    snackbarHostState.showSnackbar(
      message = err,
      duration = SnackbarDuration.Long
    )
    viewModel.dismissNotificationLinkError()
  }

  var selectedCategory by remember { mutableStateOf<NotificationCategory?>(null) }
  var showOverflowMenu by remember { mutableStateOf(false) }
  var showClearAllDialog by remember { mutableStateOf(false) }

  val isActiveUser = currentUser != null && currentUser!!.isActive

  LaunchedEffect(currentUser?.id, isActiveUser) {
    if (isActiveUser) {
      viewModel.refreshPushNotifications()
    }
  }

  val filteredNotifications = remember(notifications, selectedCategory) {
    if (selectedCategory == null) notifications
    else notifications.filter { it.category == selectedCategory }
  }

  val onMarkAllReadAction: () -> Unit = {
    if (!isClearingAll && unreadCount > 0) {
      coroutineScope.launch {
        val result = viewModel.markAllPushNotificationsReadSuspend()
        result.fold(
          onSuccess = { count ->
            if (count > 0) {
              snackbarHostState.currentSnackbarData?.dismiss()
              snackbarHostState.showSnackbar(
                message = "Marked $count notification${if (count == 1) "" else "s"} as read",
                duration = SnackbarDuration.Short
              )
            }
          },
          onFailure = { err ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
              message = err.message ?: "Unable to mark notifications as read.",
              duration = SnackbarDuration.Long
            )
          }
        )
      }
    }
  }

  val onDeleteSingleAction: (UserInboxNotification) -> Unit = { item ->
    if (!isClearingAll && item.id !in deletingIds) {
      coroutineScope.launch {
        val result = viewModel.deletePushNotificationSuspend(item.id)
        result.fold(
          onSuccess = {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
              message = "Notification deleted from your inbox",
              duration = SnackbarDuration.Short
            )
          },
          onFailure = { err ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
              message = err.message ?: "Unable to delete notification right now.",
              duration = SnackbarDuration.Long
            )
          }
        )
      }
    }
  }

  val onConfirmClearAllAction: () -> Unit = {
    if (!isClearingAll) {
      showClearAllDialog = false
      coroutineScope.launch {
        val result = viewModel.clearAllPushNotificationsSuspend()
        result.fold(
          onSuccess = { clearResult ->
            snackbarHostState.currentSnackbarData?.dismiss()
            val feedback = when {
              clearResult.partialFailure ->
                "Cleared ${clearResult.clearedCount} of ${clearResult.totalVisibleTargeted} notifications. ${clearResult.errorMessage ?: "Please retry Clear All for remaining items."}"
              clearResult.clearedCount == 0 ->
                "Your notification inbox is already empty"
              else ->
                "Cleared ${clearResult.clearedCount} notification${if (clearResult.clearedCount == 1) "" else "s"} from your inbox"
            }
            snackbarHostState.showSnackbar(
              message = feedback,
              duration = if (clearResult.partialFailure) SnackbarDuration.Long else SnackbarDuration.Short
            )
          },
          onFailure = { err ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
              message = err.message ?: "Unable to clear notifications right now.",
              duration = SnackbarDuration.Long
            )
          }
        )
      }
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    snackbarHost = {
      SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier.testTag("notifications_snackbar_host")
      )
    },
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "Notifications",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = when {
                isClearingAll -> "Clearing inbox..."
                unreadCount > 0 -> "$unreadCount unread alert${if (unreadCount == 1) "" else "s"}"
                else -> "All caught up"
              },
              style = MaterialTheme.typography.labelSmall,
              color = if (unreadCount > 0) TealPrimary else colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
              .minimumInteractiveComponentSize()
              .testTag("notifications_back_btn")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          if (isActiveUser) {
            IconButton(
              onClick = onOpenSettings,
              modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("notifications_settings_btn")
            ) {
              Icon(Icons.Default.Tune, contentDescription = "Notification Settings")
            }

            Box {
              IconButton(
                onClick = { showOverflowMenu = true },
                modifier = Modifier
                  .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                  .minimumInteractiveComponentSize()
                  .testTag("notifications_overflow_menu_btn")
              ) {
                Icon(Icons.Default.MoreVert, contentDescription = "More notification options")
              }

              DropdownMenu(
                expanded = showOverflowMenu,
                onDismissRequest = { showOverflowMenu = false },
                modifier = Modifier.testTag("notifications_overflow_menu")
              ) {
                DropdownMenuItem(
                  text = { Text("Mark all as read") },
                  leadingIcon = {
                    Icon(Icons.Default.DoneAll, contentDescription = null)
                  },
                  enabled = unreadCount > 0 && !isClearingAll,
                  onClick = {
                    showOverflowMenu = false
                    onMarkAllReadAction()
                  },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("notifications_menu_mark_all_read")
                )
                DropdownMenuItem(
                  text = {
                    Text(
                      text = "Clear all notifications",
                      color = if (notifications.isNotEmpty() && !isClearingAll) {
                        colorScheme.error
                      } else {
                        colorScheme.onSurface.copy(alpha = 0.38f)
                      }
                    )
                  },
                  leadingIcon = {
                    Icon(
                      imageVector = Icons.Default.DeleteSweep,
                      contentDescription = null,
                      tint = if (notifications.isNotEmpty() && !isClearingAll) {
                        colorScheme.error
                      } else {
                        colorScheme.onSurface.copy(alpha = 0.38f)
                      }
                    )
                  },
                  enabled = notifications.isNotEmpty() && !isClearingAll,
                  onClick = {
                    showOverflowMenu = false
                    showClearAllDialog = true
                  },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("notifications_menu_clear_all")
                )
              }
            }
          }
        }
      )
    }
  ) { innerPadding ->
    if (!isActiveUser) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding)
          .padding(24.dp)
          .testTag("notifications_auth_required"),
        contentAlignment = Alignment.Center
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(40.dp)
          )
          Text(
            text = "Sign In Required",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
          )
          Text(
            text = "Notifications are private to signed-in Nursing Library students and teachers.",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
          )
        }
      }
      return@Scaffold
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .background(colorScheme.background)
        .padding(innerPadding)
        .testTag("notifications_history_list"),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      // Category Filter Strip
      item {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          item {
            FilterChip(
              selected = selectedCategory == null,
              onClick = { selectedCategory = null },
              label = { Text("All (${notifications.size})", style = MaterialTheme.typography.labelMedium) },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("notifications_filter_all")
            )
          }
          items(NotificationCategory.values()) { category ->
            val count = notifications.count { it.category == category }
            FilterChip(
              selected = selectedCategory == category,
              onClick = { selectedCategory = category },
              label = { Text("${category.shortLabel} ($count)", style = MaterialTheme.typography.labelMedium) },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("notifications_filter_${category.key}")
            )
          }
        }
      }

      // Responsive Inbox Quick Actions Row (wraps gracefully at 320dp & 200% font scale)
      if (notifications.isNotEmpty()) {
        item {
          FlowRow(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("notifications_action_bar"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            if (unreadCount > 0) {
              FilledTonalButton(
                onClick = onMarkAllReadAction,
                enabled = !isClearingAll,
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("notifications_mark_all_read_btn")
              ) {
                Icon(
                  imageVector = Icons.Default.DoneAll,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = "Mark all read",
                  fontWeight = FontWeight.SemiBold,
                  maxLines = 2
                )
              }
            }

            OutlinedButton(
              onClick = { showClearAllDialog = true },
              enabled = !isClearingAll,
              colors = ButtonDefaults.outlinedButtonColors(
                contentColor = colorScheme.error
              ),
              border = BorderStroke(
                width = 1.dp,
                color = if (isClearingAll) {
                  colorScheme.outlineVariant
                } else {
                  colorScheme.error.copy(alpha = 0.6f)
                }
              ),
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("notifications_clear_all_btn")
            ) {
              Icon(
                imageVector = Icons.Default.DeleteSweep,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = "Clear all",
                fontWeight = FontWeight.SemiBold,
                maxLines = 2
              )
            }
          }
        }
      }

      // Active Clear All Progress Indicator
      if (isClearingAll) {
        item {
          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("notifications_clearing_banner"),
            shape = RoundedCornerShape(12.dp),
            color = colorScheme.secondaryContainer
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.5.dp,
                color = colorScheme.onSecondaryContainer
              )
              Text(
                text = "Clearing your notification inbox...",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSecondaryContainer
              )
            }
          }
        }
      }

      // Offline / Error Banner
      errorMessage?.let { err ->
        item {
          Card(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("notifications_error_card"),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = colorScheme.errorContainer)
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Icon(Icons.Default.CloudOff, contentDescription = null, tint = colorScheme.onErrorContainer)
                Text(
                  text = "Offline or Sync Issue",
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
                onClick = { viewModel.refreshPushNotifications() },
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("notifications_retry_btn")
              ) {
                Text("Retry")
              }
            }
          }
        }
      }

      if (isLoading && filteredNotifications.isEmpty()) {
        item {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .padding(36.dp)
              .testTag("notifications_loading_state"),
            contentAlignment = Alignment.Center
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              CircularProgressIndicator(color = colorScheme.primary)
              Text(
                text = "Loading your notifications...",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
            }
          }
        }
      } else if (filteredNotifications.isEmpty()) {
        item {
          Card(
            modifier = Modifier
              .fillMaxWidth()
              .padding(vertical = 8.dp)
              .testTag("notifications_empty_state"),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
            border = CardDefaults.outlinedCardBorder()
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = Icons.Outlined.NotificationsOff,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp)
              )
              Text(
                text = if (selectedCategory == null) "No notifications yet" else "No ${selectedCategory!!.label.lowercase()} alerts",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center
              )
              Text(
                text = "When administrators publish new books, syllabus updates, research papers, question papers, or announcements for your semesters, they will appear here.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
              )
            }
          }
        }
      } else {
        items(filteredNotifications, key = { it.id }) { item ->
          NotificationInboxCard(
            notification = item,
            isDeleting = item.id in deletingIds,
            isActionDisabled = isClearingAll,
            onOpen = { viewModel.openNotificationDeepLink(item.toDeepLink()) },
            onMarkRead = { viewModel.markPushNotificationRead(item.id) },
            onDelete = { onDeleteSingleAction(item) }
          )
        }
      }
    }
  }

  if (showClearAllDialog) {
    AlertDialog(
      onDismissRequest = {
        if (!isClearingAll) {
          showClearAllDialog = false
        }
      },
      modifier = Modifier.testTag("notifications_clear_all_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.DeleteSweep,
          contentDescription = null,
          tint = colorScheme.error
        )
      },
      title = {
        Text(
          text = "Clear all notifications?",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold
        )
      },
      text = {
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Text(
            text = "This will clear all ${notifications.size} notification${if (notifications.size == 1) "" else "s"} from your personal inbox.",
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant
          )
          Text(
            text = "Other users, admin notification campaigns, and future alerts will not be affected.",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant
          )
        }
      },
      confirmButton = {
        Button(
          onClick = onConfirmClearAllAction,
          enabled = !isClearingAll,
          colors = ButtonDefaults.buttonColors(
            containerColor = colorScheme.error,
            contentColor = colorScheme.onError
          ),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("notifications_clear_all_confirm_btn")
        ) {
          Text("Clear All", fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(
          onClick = { showClearAllDialog = false },
          enabled = !isClearingAll,
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("notifications_clear_all_cancel_btn")
        ) {
          Text("Cancel")
        }
      }
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotificationInboxCard(
  notification: UserInboxNotification,
  isDeleting: Boolean,
  isActionDisabled: Boolean,
  onOpen: () -> Unit,
  onMarkRead: () -> Unit,
  onDelete: () -> Unit
) {
  val colorScheme = MaterialTheme.colorScheme
  val (categoryIcon, categoryTint) = notificationCategoryVisuals(notification.category)
  val formattedTime = remember(notification.createdAtMillis) {
    SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(notification.createdAtMillis))
  }
  val interactionsDisabled = isDeleting || isActionDisabled

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(enabled = !interactionsDisabled, onClick = onOpen)
      .testTag("notification_item_${notification.id}"),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(
      containerColor = if (notification.isRead) {
        colorScheme.surface
      } else {
        colorScheme.primaryContainer.copy(alpha = 0.28f)
      }
    ),
    border = BorderStroke(
      width = if (notification.isRead) 1.dp else 1.5.dp,
      color = if (notification.isRead) colorScheme.outlineVariant.copy(alpha = 0.7f) else TealPrimary.copy(alpha = 0.55f)
    )
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Box(
            modifier = Modifier
              .size(30.dp)
              .clip(CircleShape)
              .background(categoryTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
          ) {
            Icon(
              imageVector = categoryIcon,
              contentDescription = null,
              tint = categoryTint,
              modifier = Modifier.size(16.dp)
            )
          }
          Surface(
            color = categoryTint.copy(alpha = 0.14f),
            shape = RoundedCornerShape(6.dp)
          ) {
            Text(
              text = notification.category.label,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = categoryTint,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
          }
          if (!notification.isRead) {
            Box(
              modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(RoseAlert)
                .testTag("notification_unread_dot_${notification.id}")
            )
          }
        }
        Text(
          text = formattedTime,
          style = MaterialTheme.typography.labelSmall,
          color = colorScheme.onSurfaceVariant,
          modifier = Modifier.align(Alignment.CenterVertically)
        )
      }

      Text(
        text = notification.title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = colorScheme.onSurface
      )

      Text(
        text = notification.body,
        style = MaterialTheme.typography.bodySmall,
        color = colorScheme.onSurfaceVariant
      )

      val safeActionUrl = remember(notification.actionUrl) {
        NotificationLinkOpener.validateForOpen(notification.actionUrl).getOrNull()
      }
      val isDriveActionUrl = remember(safeActionUrl) {
        safeActionUrl != null && NotificationLinkOpener.isGoogleDriveLink(safeActionUrl)
      }

      if (safeActionUrl != null) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("notification_url_${notification.id}")
        ) {
          Icon(
            imageVector = Icons.Default.Link,
            contentDescription = null,
            tint = TealPrimary,
            modifier = Modifier.size(16.dp)
          )
          Text(
            text = safeActionUrl,
            style = MaterialTheme.typography.labelSmall,
            color = TealPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        val hasActionUrl = safeActionUrl != null
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier.align(Alignment.CenterVertically)
        ) {
          if (hasActionUrl) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.OpenInNew,
              contentDescription = null,
              tint = TealPrimary,
              modifier = Modifier
                .size(14.dp)
                .testTag("notification_link_icon_${notification.id}")
            )
          }
          Text(
            text = when {
              isDriveActionUrl -> "Tap to open PDF link"
              hasActionUrl -> "Tap to open link"
              notification.category == NotificationCategory.NEW_BOOK -> "Tap to open Book Details"
              notification.category == NotificationCategory.NEW_SYLLABUS -> "Tap to view Syllabus"
              notification.category == NotificationCategory.NEW_RESEARCH_PAPER -> "Tap to open Research Paper"
              notification.category == NotificationCategory.NEW_PYQ_PAPER -> "Tap to view Previous Year Paper"
              else -> "Tap to read Announcement"
            },
            style = MaterialTheme.typography.labelSmall,
            color = TealPrimary,
            fontWeight = FontWeight.SemiBold
          )
        }

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          if (!notification.isRead) {
            TextButton(
              onClick = onMarkRead,
              enabled = !interactionsDisabled,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("notification_mark_read_${notification.id}")
            ) {
              Text("Mark read", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
          } else {
            Text(
              text = "Read",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(end = 4.dp)
            )
          }

          IconButton(
            onClick = onDelete,
            enabled = !interactionsDisabled,
            modifier = Modifier
              .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
              .minimumInteractiveComponentSize()
              .testTag("notification_delete_${notification.id}")
          ) {
            if (isDeleting) {
              CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = colorScheme.error
              )
            } else {
              Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = "Delete notification: ${notification.title}",
                tint = if (interactionsDisabled) {
                  colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                } else {
                  colorScheme.error
                }
              )
            }
          }
        }
      }
    }
  }
}

private fun notificationCategoryVisuals(category: NotificationCategory): Pair<ImageVector, Color> {
  return when (category) {
    NotificationCategory.NEW_BOOK -> Icons.AutoMirrored.Filled.MenuBook to TealPrimary
    NotificationCategory.NEW_SYLLABUS -> Icons.Default.School to SageAccent
    NotificationCategory.NEW_RESEARCH_PAPER -> Icons.Default.Science to Color(0xFF1565C0)
    NotificationCategory.NEW_PYQ_PAPER -> Icons.Default.Description to AmberAlert
    NotificationCategory.ANNOUNCEMENT -> Icons.Default.Campaign to RoseAlert
  }
}
