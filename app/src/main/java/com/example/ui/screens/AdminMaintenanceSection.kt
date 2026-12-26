package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.maintenance.MaintenanceConfig
import com.example.data.maintenance.MaintenanceState
import com.example.data.maintenance.MaintenanceStatusSource
import com.example.data.maintenance.MaintenanceValidator
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

/**
 * Verified-Admin-only Maintenance Mode control panel inside Admin Dashboard.
 * Reads and updates `/app_config/maintenance` in real time without requiring an APK update.
 */
@Composable
fun AdminMaintenanceSection(
  maintenanceState: MaintenanceState,
  isVerifiedAdmin: Boolean,
  onRefresh: () -> Unit,
  onSaveConfig: suspend (MaintenanceConfig) -> Result<MaintenanceConfig>,
  onFeedback: (message: String, isError: Boolean) -> Unit,
  modifier: Modifier = Modifier
) {
  val colorScheme = MaterialTheme.colorScheme
  val scope = rememberCoroutineScope()

  if (!isVerifiedAdmin) {
    Surface(
      modifier = modifier
        .fillMaxWidth()
        .padding(16.dp)
        .testTag("admin_maintenance_unauthorized"),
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
          text = stringResource(R.string.admin_maintenance_unauthorized),
          style = MaterialTheme.typography.bodyMedium,
          color = colorScheme.onErrorContainer
        )
      }
    }
    return
  }

  val liveConfig = maintenanceState.config
  var isEnabledInput by remember(liveConfig.isEnabled, liveConfig.updatedAtMillis) {
    mutableStateOf(liveConfig.isEnabled)
  }
  var titleInput by remember(liveConfig.title, liveConfig.updatedAtMillis) {
    mutableStateOf(liveConfig.resolvedTitle)
  }
  var messageInput by remember(liveConfig.message, liveConfig.updatedAtMillis) {
    mutableStateOf(liveConfig.resolvedMessage)
  }
  var expectedTimeInput by remember(liveConfig.expectedCompletionTime, liveConfig.updatedAtMillis) {
    mutableStateOf(liveConfig.expectedCompletionTime)
  }
  var localError by remember { mutableStateOf<String?>(null) }
  var isSaving by remember { mutableStateOf(false) }
  var showConfirmEnableDialog by remember { mutableStateOf(false) }

  fun submitConfig(targetEnabled: Boolean) {
    val candidate = MaintenanceConfig(
      isEnabled = targetEnabled,
      title = titleInput.trim().ifEmpty { MaintenanceConfig.DEFAULT_TITLE },
      message = messageInput.trim().ifEmpty { MaintenanceConfig.DEFAULT_MESSAGE },
      expectedCompletionTime = expectedTimeInput.trim()
    )
    val validation = MaintenanceValidator.validate(candidate)
    if (!validation.isValid) {
      localError = validation.primaryError
      return
    }
    localError = null
    scope.launch {
      isSaving = true
      val res = onSaveConfig(candidate)
      isSaving = false
      res.onSuccess { saved ->
        isEnabledInput = saved.isEnabled
        onFeedback(
          if (saved.isEnabled) {
            "Maintenance Mode is now ON. Students, teachers, and guests are blocked in real time."
          } else {
            "Maintenance Mode is now OFF. App access has been restored for all users."
          },
          false
        )
      }.onFailure { err ->
        onFeedback(err.message ?: "Failed to update Maintenance Mode settings.", true)
      }
    }
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("admin_maintenance_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // 1. Live Status & Quick ON/OFF Toggle Card
    item(key = "maint_status_card") {
      val liveOn = liveConfig.isEnabled
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_maintenance_status_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        border = BorderStroke(
          width = if (liveOn) 1.5.dp else 1.dp,
          color = if (liveOn) AmberAlert else colorScheme.outlineVariant
        )
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.admin_maintenance_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface
              )
              Text(
                text = stringResource(R.string.admin_maintenance_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
            }
            IconButton(
              onClick = onRefresh,
              enabled = !maintenanceState.isChecking && !isSaving,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("admin_maintenance_refresh_btn")
            ) {
              if (maintenanceState.isChecking) {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  strokeWidth = 2.dp,
                  color = TealPrimary
                )
              } else {
                Icon(
                  imageVector = Icons.Default.Refresh,
                  contentDescription = "Refresh Maintenance Status",
                  tint = colorScheme.primary
                )
              }
            }
          }

          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (liveOn) AmberAlert.copy(alpha = 0.16f) else SageAccent.copy(alpha = 0.14f)
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = if (liveOn) Icons.Default.Engineering else Icons.Default.CheckCircle,
                contentDescription = null,
                tint = if (liveOn) AmberAlert else SageAccent,
                modifier = Modifier.size(20.dp)
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = if (liveOn) {
                    stringResource(R.string.admin_maintenance_status_on)
                  } else {
                    stringResource(R.string.admin_maintenance_status_off)
                  },
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.Bold,
                  color = if (liveOn) AmberAlert else SageAccent,
                  modifier = Modifier.testTag("admin_maintenance_status_badge")
                )
                val sourceHint = when (maintenanceState.statusSource) {
                  MaintenanceStatusSource.SERVER_CONFIRMED -> "Confirmed live from Firestore server"
                  MaintenanceStatusSource.CONFIG_MISSING_DEFAULT_OFF -> "No Firestore config yet — defaults safely to OFF"
                  MaintenanceStatusSource.LOCAL_CACHE -> "Loaded from local cache"
                  MaintenanceStatusSource.NETWORK_ERROR -> "Network error: ${maintenanceState.lastErrorMessage ?: "Unable to sync"}"
                }
                Text(
                  text = sourceHint,
                  style = MaterialTheme.typography.labelSmall,
                  color = colorScheme.onSurfaceVariant,
                  modifier = Modifier.testTag("admin_maintenance_source_label")
                )
              }
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.admin_maintenance_toggle_label),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface
              )
              Text(
                text = "Blocks students, teachers, and guests across UI & Firestore rules. Admins remain unaffected.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
              checked = isEnabledInput,
              onCheckedChange = { wantEnable ->
                if (wantEnable && !liveOn) {
                  showConfirmEnableDialog = true
                } else {
                  isEnabledInput = wantEnable
                  submitConfig(targetEnabled = wantEnable)
                }
              },
              enabled = !isSaving,
              modifier = Modifier
                .semantics { contentDescription = "Toggle Maintenance Mode" }
                .testTag("admin_maintenance_toggle_switch")
            )
          }
        }
      }
    }

    // 2. Editable Maintenance Message & Expected Completion Time Card
    item(key = "maint_editor_card") {
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_maintenance_editor_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        border = BorderStroke(1.dp, colorScheme.outlineVariant)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Text(
            text = "Maintenance Notice Details",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
          )

          OutlinedTextField(
            value = titleInput,
            onValueChange = {
              titleInput = it
              localError = null
            },
            label = { Text("Headline Title") },
            singleLine = true,
            enabled = !isSaving,
            supportingText = { Text("${titleInput.trim().length}/${MaintenanceConfig.MAX_TITLE_LENGTH}") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_maintenance_title_input")
          )

          OutlinedTextField(
            value = messageInput,
            onValueChange = {
              messageInput = it
              localError = null
            },
            label = { Text("Maintenance Message") },
            minLines = 3,
            maxLines = 6,
            enabled = !isSaving,
            supportingText = { Text("${messageInput.trim().length}/${MaintenanceConfig.MAX_MESSAGE_LENGTH}") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_maintenance_message_input")
          )

          OutlinedTextField(
            value = expectedTimeInput,
            onValueChange = {
              expectedTimeInput = it
              localError = null
            },
            label = { Text("Expected Completion Time (Optional)") },
            placeholder = { Text("e.g., Today at 6:00 PM IST") },
            singleLine = true,
            enabled = !isSaving,
            trailingIcon = {
              if (expectedTimeInput.isNotEmpty()) {
                IconButton(
                  onClick = { expectedTimeInput = "" },
                  modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                  Icon(Icons.Default.Clear, contentDescription = "Clear expected time")
                }
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_maintenance_expected_time_input")
          )

          localError?.let { err ->
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.error,
              modifier = Modifier.testTag("admin_maintenance_validation_error")
            )
          }

          Button(
            onClick = { submitConfig(targetEnabled = isEnabledInput) },
            enabled = !isSaving,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_maintenance_save_button")
          ) {
            if (isSaving) {
              CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = colorScheme.onPrimary
              )
              Spacer(modifier = Modifier.width(8.dp))
            } else {
              Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
              text = stringResource(R.string.admin_maintenance_save_action),
              fontWeight = FontWeight.Bold
            )
          }
        }
      }
    }

    // 3. Live User Notice Preview Card
    item(key = "maint_preview_card") {
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_maintenance_preview_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        border = BorderStroke(1.dp, colorScheme.outlineVariant)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.Visibility,
              contentDescription = null,
              tint = colorScheme.primary,
              modifier = Modifier.size(18.dp)
            )
            Text(
              text = "User Screen Preview",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface
            )
          }
          Text(
            text = titleInput.trim().ifEmpty { MaintenanceConfig.DEFAULT_TITLE },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
          )
          Text(
            text = messageInput.trim().ifEmpty { MaintenanceConfig.DEFAULT_MESSAGE },
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant
          )
          if (expectedTimeInput.trim().isNotEmpty()) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Icon(
                imageVector = Icons.Default.Schedule,
                contentDescription = null,
                tint = TealPrimary,
                modifier = Modifier.size(16.dp)
              )
              Text(
                text = "Expected Completion: ${expectedTimeInput.trim()}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = TealPrimary
              )
            }
          }
        }
      }
    }
  }

  if (showConfirmEnableDialog) {
    AlertDialog(
      onDismissRequest = { showConfirmEnableDialog = false },
      modifier = Modifier.testTag("admin_maintenance_confirm_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.Warning,
          contentDescription = null,
          tint = RoseAlert
        )
      },
      title = {
        Text(
          text = "Enable Maintenance Mode?",
          fontWeight = FontWeight.Bold
        )
      },
      text = {
        Text(
          text = "All students, teachers, and guests will immediately see the Under Maintenance screen and be blocked from books, PDF readers, downloads, search, and Firestore data. Verified Administrators will retain full access."
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showConfirmEnableDialog = false
            isEnabledInput = true
            submitConfig(targetEnabled = true)
          },
          colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_maintenance_confirm_enable_btn")
        ) {
          Text("Turn ON Maintenance", fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(
          onClick = { showConfirmEnableDialog = false },
          modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
          Text("Cancel")
        }
      }
    )
  }
}
