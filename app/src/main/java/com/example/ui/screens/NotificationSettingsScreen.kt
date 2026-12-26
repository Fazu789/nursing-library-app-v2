package com.example.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.UserRole
import com.example.data.notifications.NotificationChannelManager
import com.example.data.notifications.UserNotificationSettings
import com.example.ui.NursingViewModel
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NotificationSettingsScreen(
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val currentUser by viewModel.currentUser.collectAsState()
  val settings by viewModel.notificationSettings.collectAsState()
  val errorMessage by viewModel.notificationSettingsError.collectAsState()
  val colorScheme = MaterialTheme.colorScheme
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var hasOsPermission by remember {
    mutableStateOf(NotificationChannelManager.hasNotificationPermission(context))
  }
  var statusBanner by remember { mutableStateOf<String?>(null) }
  var isSaving by remember { mutableStateOf(false) }

  val permissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    hasOsPermission = granted
    statusBanner = if (granted) {
      "Device push notifications enabled."
    } else {
      "Notification permission denied. You can enable it anytime in Android App Settings."
    }
  }

  fun updatePreferences(updated: UserNotificationSettings) {
    isSaving = true
    statusBanner = null
    scope.launch {
      val res = viewModel.saveNotificationSettingsSuspend(updated)
      isSaving = false
      statusBanner = if (res.isSuccess) {
        "Notification preferences saved."
      } else {
        res.exceptionOrNull()?.message ?: "Failed to save notification preferences."
      }
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "Notification Settings",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "Choose which Nursing Library alerts you receive",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("notif_settings_back_btn")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        }
      )
    }
  ) { innerPadding ->
    if (currentUser == null || !currentUser!!.isActive) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding)
          .padding(24.dp),
        contentAlignment = Alignment.Center
      ) {
        Text(
          text = "Sign in to manage notification preferences.",
          style = MaterialTheme.typography.bodyMedium,
          color = colorScheme.onSurfaceVariant
        )
      }
      return@Scaffold
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .background(colorScheme.background)
        .padding(innerPadding)
        .testTag("notif_settings_list"),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      if (NotificationChannelManager.requiresRuntimePermission() && !hasOsPermission) {
        item {
          Card(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("notif_os_permission_card"),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = AmberAlert.copy(alpha = 0.14f)),
            border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.4f))
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Text(
                text = "Android Push Permission Off",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface
              )
              Text(
                text = "Allow Nursing Library to display push notifications on Android 13+ so you receive new books, syllabus, and exam paper alerts.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
              Button(
                onClick = {
                  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                  }
                },
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("notif_request_permission_btn"),
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
              ) {
                Text("Allow Notifications", fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      }

      statusBanner?.let { msg ->
        item {
          Surface(
            color = SageAccent.copy(alpha = 0.14f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("notif_settings_status_banner")
          ) {
            Text(
              text = msg,
              style = MaterialTheme.typography.labelMedium,
              color = SageAccent,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(12.dp)
            )
          }
        }
      }

      errorMessage?.let { err ->
        item {
          Surface(
            color = RoseAlert.copy(alpha = 0.14f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = err,
              style = MaterialTheme.typography.labelMedium,
              color = RoseAlert,
              modifier = Modifier.padding(12.dp)
            )
          }
        }
      }

      // Master Toggle
      item {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(14.dp),
          colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
          border = CardDefaults.outlinedCardBorder()
        ) {
          PreferenceToggleRow(
            icon = Icons.Default.NotificationsActive,
            title = "All Push Notifications",
            subtitle = "Master switch enforced server-side for every notification category",
            checked = settings.masterEnabled,
            enabled = !isSaving,
            testTag = "notif_pref_master_switch",
            onCheckedChange = { checked ->
              updatePreferences(settings.copy(masterEnabled = checked))
            }
          )
        }
      }

      // Category Toggles
      item {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(14.dp),
          colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
          border = CardDefaults.outlinedCardBorder()
        ) {
          Column(modifier = Modifier.padding(vertical = 4.dp)) {
            PreferenceToggleRow(
              icon = Icons.AutoMirrored.Filled.MenuBook,
              title = "Books",
              subtitle = "New INC nursing textbooks and approved library additions",
              checked = settings.booksEnabled,
              enabled = !isSaving && settings.masterEnabled,
              testTag = "notif_pref_books_switch",
              onCheckedChange = { updatePreferences(settings.copy(booksEnabled = it)) }
            )
            HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.4f))
            PreferenceToggleRow(
              icon = Icons.Default.School,
              title = "Syllabus",
              subtitle = "Published B.Sc., M.Sc., and Nursing Practitioner syllabus updates",
              checked = settings.syllabusEnabled,
              enabled = !isSaving && settings.masterEnabled,
              testTag = "notif_pref_syllabus_switch",
              onCheckedChange = { updatePreferences(settings.copy(syllabusEnabled = it)) }
            )
            HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.4f))
            PreferenceToggleRow(
              icon = Icons.Default.Science,
              title = "Research Papers",
              subtitle = "Newly published peer-reviewed nursing research articles",
              checked = settings.researchPapersEnabled,
              enabled = !isSaving && settings.masterEnabled,
              testTag = "notif_pref_research_switch",
              onCheckedChange = { updatePreferences(settings.copy(researchPapersEnabled = it)) }
            )
            HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.4f))
            PreferenceToggleRow(
              icon = Icons.Default.Description,
              title = "Previous Year Papers",
              subtitle = "University semester-wise previous year question papers",
              checked = settings.previousYearPapersEnabled,
              enabled = !isSaving && settings.masterEnabled,
              testTag = "notif_pref_pyq_switch",
              onCheckedChange = { updatePreferences(settings.copy(previousYearPapersEnabled = it)) }
            )
            HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.4f))
            PreferenceToggleRow(
              icon = Icons.Default.Campaign,
              title = "Admin Announcements",
              subtitle = "Important institutional notices and exam alerts",
              checked = settings.announcementsEnabled,
              enabled = !isSaving && settings.masterEnabled,
              testTag = "notif_pref_announcements_switch",
              onCheckedChange = { updatePreferences(settings.copy(announcementsEnabled = it)) }
            )
          }
        }
      }

      // Teacher Subscribed Semesters
      if (currentUser?.role == UserRole.TEACHER) {
        item {
          Card(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("notif_teacher_semester_prefs_card"),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
            border = CardDefaults.outlinedCardBorder()
          ) {
            Column(
              modifier = Modifier.padding(16.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Text(
                text = "Faculty Subscribed Semesters",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = "Select specific B.Sc. Nursing semesters you teach to filter semester-wise alerts, or leave unselected to receive all faculty-targeted semester updates.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                (1..8).forEach { sem ->
                  val selected = sem in settings.subscribedSemesters
                  FilterChip(
                    selected = selected,
                    enabled = !isSaving && settings.masterEnabled,
                    onClick = {
                      val next = if (selected) {
                        settings.subscribedSemesters - sem
                      } else {
                        (settings.subscribedSemesters + sem).distinct().sorted()
                      }
                      updatePreferences(settings.copy(subscribedSemesters = next))
                    },
                    label = { Text("Sem $sem") },
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("notif_pref_semester_$sem")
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

@Composable
private fun PreferenceToggleRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  checked: Boolean,
  enabled: Boolean,
  testTag: String,
  onCheckedChange: (Boolean) -> Unit
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = if (enabled && checked) TealPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.size(22.dp)
    )
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      enabled = enabled,
      modifier = Modifier.testTag(testTag)
    )
  }
}
