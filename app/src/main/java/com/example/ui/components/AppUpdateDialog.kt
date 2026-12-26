package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.update.AppUpdateConfig
import com.example.data.update.AppUpdateUiState
import com.example.data.update.AppUpdateValidator

/**
 * Nursing Library themed In-App APK Update dialog supporting Light & Dark Mode,
 * optional vs mandatory policies, live download progress, SHA-256 & signature verification status,
 * Unknown Sources permission guidance, and retry recovery.
 */
@Composable
fun AppUpdateDialog(
  state: AppUpdateUiState,
  onUpdateNow: () -> Unit,
  onLater: () -> Unit,
  onCancelDownload: () -> Unit,
  onInstallVerifiedApk: () -> Unit,
  onRecheckUpdate: () -> Unit
) {
  val dialogInfo = extractDialogInfo(state) ?: return
  val (currentCode, currentName, config, isMandatory) = dialogInfo

  val isDownloadingOrVerifying = state is AppUpdateUiState.Downloading || state is AppUpdateUiState.Verifying
  val canDismiss = !isMandatory && !isDownloadingOrVerifying

  Dialog(
    onDismissRequest = {
      if (canDismiss) onLater()
    },
    properties = DialogProperties(
      dismissOnBackPress = canDismiss,
      dismissOnClickOutside = canDismiss,
      usePlatformDefaultWidth = false
    )
  ) {
    val colorScheme = MaterialTheme.colorScheme

    Card(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 20.dp, vertical = 16.dp)
        .widthIn(max = 500.dp)
        .testTag("app_update_dialog"),
      shape = RoundedCornerShape(24.dp),
      colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
      elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
      border = BorderStroke(1.dp, colorScheme.outlineVariant)
    ) {
      Column(
        modifier = Modifier.fillMaxWidth()
      ) {
        // Pinned Header Banner
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .background(
              Brush.linearGradient(
                colors = listOf(
                  colorScheme.primaryContainer,
                  colorScheme.secondaryContainer.copy(alpha = 0.72f)
                )
              )
            )
            .padding(horizontal = 18.dp, vertical = 14.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Box(
              modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(colorScheme.primary),
              contentAlignment = Alignment.Center
            ) {
              Icon(
                imageVector = if (state is AppUpdateUiState.ReadyToInstall) {
                  Icons.Default.CheckCircle
                } else {
                  Icons.Default.SystemUpdate
                },
                contentDescription = null,
                tint = colorScheme.onPrimary,
                modifier = Modifier.size(26.dp)
              )
            }

            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Surface(
                color = if (isMandatory) colorScheme.errorContainer else colorScheme.primary,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("app_update_policy_badge")
              ) {
                Text(
                  text = if (isMandatory) {
                    stringResource(id = R.string.app_update_badge_mandatory)
                  } else {
                    stringResource(id = R.string.app_update_badge_optional)
                  },
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = if (isMandatory) colorScheme.onErrorContainer else colorScheme.onPrimary,
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                )
              }

              Text(
                text = stringResource(id = R.string.app_update_dialog_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onPrimaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("app_update_dialog_title")
              )
            }
          }
        }

        // Scrollable Middle Content
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          if (config.updateTitle.isNotBlank() &&
            !config.updateTitle.equals("Nursing Library Update Available", ignoreCase = true)
          ) {
            Text(
              text = config.updateTitle,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              color = colorScheme.onSurface
            )
          }

          // Version Comparison Row
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            VersionPillCard(
              label = stringResource(id = R.string.app_update_current_version),
              value = "v$currentName ($currentCode)",
              isHighlighted = false,
              modifier = Modifier
                .weight(1f)
                .testTag("app_update_current_version")
            )
            VersionPillCard(
              label = stringResource(id = R.string.app_update_new_version),
              value = "v${config.latestVersionName} (${config.latestVersionCode})",
              isHighlighted = true,
              modifier = Modifier
                .weight(1f)
                .testTag("app_update_new_version")
            )
          }

          // Download Size (when known from Firestore or HTTP Content-Length)
          val knownSizeBytes = when (state) {
            is AppUpdateUiState.Downloading -> state.totalBytes.takeIf { it > 0L } ?: config.expectedApkSizeBytes
            is AppUpdateUiState.ReadyToInstall -> state.verifiedFileSizeBytes.takeIf { it > 0L } ?: config.expectedApkSizeBytes
            is AppUpdateUiState.PermissionRequired -> state.verifiedFileSizeBytes.takeIf { it > 0L } ?: config.expectedApkSizeBytes
            else -> config.expectedApkSizeBytes
          }
          if (knownSizeBytes != null && knownSizeBytes > 0L) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.testTag("app_update_download_size")
            ) {
              Icon(
                imageVector = Icons.Default.Download,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(16.dp)
              )
              Text(
                text = "${stringResource(id = R.string.app_update_download_size)}: ${AppUpdateValidator.formatBytes(knownSizeBytes)}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurfaceVariant
              )
            }
          }

          val detectedSource = AppUpdateValidator.detectDownloadSourceType(config.apkDownloadUrl)
          if (detectedSource != null) {
            val host = AppUpdateValidator.extractDownloadHost(config.apkDownloadUrl)
            val sourceDisplay = if (!host.isNullOrBlank()) "${detectedSource.label} ($host)" else detectedSource.label
            Text(
              text = "Source: $sourceDisplay",
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("app_update_download_source")
            )
          }

          // What's New Section
          if (config.releaseNotes.isNotBlank()) {
            Surface(
              color = colorScheme.surfaceVariant.copy(alpha = 0.5f),
              shape = RoundedCornerShape(14.dp),
              border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.6f)),
              modifier = Modifier.fillMaxWidth()
            ) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                Text(
                  text = stringResource(id = R.string.app_update_whats_new),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.Bold,
                  color = colorScheme.onSurface
                )
                Text(
                  text = config.releaseNotes,
                  style = MaterialTheme.typography.bodySmall,
                  color = colorScheme.onSurfaceVariant,
                  modifier = Modifier.testTag("app_update_release_notes")
                )
              }
            }
          }

          // Security Assurance Row
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.VerifiedUser,
              contentDescription = null,
              tint = colorScheme.secondary,
              modifier = Modifier.size(16.dp)
            )
            Text(
              text = stringResource(id = R.string.app_update_security_note),
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.onSurfaceVariant
            )
          }

          // Live Download / Verification / Complete / Permission / Error Status Area
          when (state) {
            is AppUpdateUiState.Downloading -> {
              Surface(
                color = colorScheme.primaryContainer.copy(alpha = 0.35f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("app_update_downloading_panel")
              ) {
                Column(
                  modifier = Modifier.padding(12.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                  ) {
                    Text(
                      text = stringResource(id = R.string.app_update_downloading_label),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                      color = colorScheme.onSurface
                    )
                    Text(
                      text = state.progressPercent?.let { "$it%" }
                        ?: AppUpdateValidator.formatBytes(state.downloadedBytes),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                      color = colorScheme.primary,
                      modifier = Modifier.testTag("app_update_progress_text")
                    )
                  }

                  val fraction = state.progressFraction
                  if (fraction != null) {
                    LinearProgressIndicator(
                      progress = { fraction },
                      modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .testTag("app_update_progress_bar"),
                      color = colorScheme.primary,
                      trackColor = colorScheme.surfaceVariant
                    )
                  } else {
                    LinearProgressIndicator(
                      modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .testTag("app_update_progress_bar"),
                      color = colorScheme.primary,
                      trackColor = colorScheme.surfaceVariant
                    )
                  }

                  if (state.totalBytes > 0L) {
                    Text(
                      text = "${AppUpdateValidator.formatBytes(state.downloadedBytes)} / ${AppUpdateValidator.formatBytes(state.totalBytes)}",
                      style = MaterialTheme.typography.labelSmall,
                      color = colorScheme.onSurfaceVariant
                    )
                  } else if (state.downloadedBytes > 0L) {
                    Text(
                      text = "Downloaded: ${AppUpdateValidator.formatBytes(state.downloadedBytes)}",
                      style = MaterialTheme.typography.labelSmall,
                      color = colorScheme.onSurfaceVariant
                    )
                  }
                }
              }
            }

            is AppUpdateUiState.Verifying -> {
              Surface(
                color = colorScheme.secondaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("app_update_verifying_panel")
              ) {
                Column(
                  modifier = Modifier.padding(12.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Default.Security,
                      contentDescription = null,
                      tint = colorScheme.secondary,
                      modifier = Modifier.size(18.dp)
                    )
                    Text(
                      text = stringResource(id = R.string.app_update_verifying_label),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                      color = colorScheme.onSurface
                    )
                  }
                  LinearProgressIndicator(
                    modifier = Modifier
                      .fillMaxWidth()
                      .height(6.dp)
                      .clip(RoundedCornerShape(3.dp)),
                    color = colorScheme.secondary
                  )
                }
              }
            }

            is AppUpdateUiState.ReadyToInstall -> {
              Surface(
                color = colorScheme.primaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("app_update_download_complete_panel")
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = stringResource(id = R.string.app_update_download_complete),
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.Bold,
                      color = colorScheme.onSurface
                    )
                    Text(
                      text = stringResource(id = R.string.app_update_ready_install_hint),
                      style = MaterialTheme.typography.bodySmall,
                      color = colorScheme.onSurfaceVariant
                    )
                  }
                }
              }
            }

            is AppUpdateUiState.PermissionRequired -> {
              Surface(
                color = colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("app_update_permission_panel")
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    tint = colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(22.dp)
                  )
                  Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onTertiaryContainer,
                    modifier = Modifier.weight(1f)
                  )
                }
              }
            }

            is AppUpdateUiState.Error -> {
              Surface(
                color = colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("app_update_error_panel")
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = colorScheme.onErrorContainer,
                    modifier = Modifier.size(22.dp)
                  )
                  Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onErrorContainer,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("app_update_error_message")
                  )
                }
              }
            }

            else -> Unit
          }
        }

        // Pinned Footer: Mandatory Notice + Action Buttons
        HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.6f))
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          if (isMandatory) {
            Text(
              text = stringResource(id = R.string.app_update_mandatory_notice),
              style = MaterialTheme.typography.labelSmall,
              color = colorScheme.error,
              fontWeight = FontWeight.Medium,
              modifier = Modifier.testTag("app_update_mandatory_notice")
            )
          }

          // Action Buttons
          when (state) {
            is AppUpdateUiState.Downloading -> {
              OutlinedButton(
                onClick = onCancelDownload,
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("app_update_cancel_download_btn"),
                shape = RoundedCornerShape(12.dp)
              ) {
                Text(stringResource(id = R.string.app_update_cancel_download))
              }
            }

            is AppUpdateUiState.Verifying -> {
              Text(
                text = stringResource(id = R.string.app_update_verifying_wait),
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally)
              )
            }

            is AppUpdateUiState.ReadyToInstall -> {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Button(
                  onClick = onInstallVerifiedApk,
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("app_update_install_btn"),
                  shape = RoundedCornerShape(12.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = colorScheme.primary)
                ) {
                  Icon(
                    imageVector = Icons.Default.InstallMobile,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text = stringResource(id = R.string.app_update_install_now),
                    fontWeight = FontWeight.Bold
                  )
                }
                if (!isMandatory) {
                  TextButton(
                    onClick = onLater,
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("app_update_later_btn")
                  ) {
                    Text(stringResource(id = R.string.app_update_later))
                  }
                }
              }
            }

            is AppUpdateUiState.PermissionRequired -> {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Button(
                  onClick = onInstallVerifiedApk,
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("app_update_open_settings_btn"),
                  shape = RoundedCornerShape(12.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text = stringResource(id = R.string.app_update_grant_install_permission),
                    fontWeight = FontWeight.Bold
                  )
                }
                if (!isMandatory) {
                  TextButton(
                    onClick = onLater,
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("app_update_later_btn")
                  ) {
                    Text(stringResource(id = R.string.app_update_later))
                  }
                }
              }
            }

            is AppUpdateUiState.Error -> {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                if (state.canRetryDownload) {
                  Button(
                    onClick = onUpdateNow,
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("app_update_retry_btn"),
                    shape = RoundedCornerShape(12.dp)
                  ) {
                    Text(
                      text = stringResource(id = R.string.app_update_retry),
                      fontWeight = FontWeight.Bold
                    )
                  }
                }
                if (isMandatory) {
                  OutlinedButton(
                    onClick = onRecheckUpdate,
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("app_update_recheck_btn"),
                    shape = RoundedCornerShape(12.dp)
                  ) {
                    Text(stringResource(id = R.string.app_update_check_again))
                  }
                } else {
                  TextButton(
                    onClick = onLater,
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("app_update_later_btn")
                  ) {
                    Text(stringResource(id = R.string.app_update_later))
                  }
                }
              }
            }

            is AppUpdateUiState.UpdateAvailable -> {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                if (!isMandatory) {
                  OutlinedButton(
                    onClick = onLater,
                    modifier = Modifier
                      .weight(1f)
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("app_update_later_btn"),
                    shape = RoundedCornerShape(12.dp)
                  ) {
                    Text(
                      text = stringResource(id = R.string.app_update_later),
                      fontWeight = FontWeight.SemiBold
                    )
                  }
                }
                Button(
                  onClick = onUpdateNow,
                  modifier = Modifier
                    .weight(if (isMandatory) 1f else 1.35f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("app_update_now_btn"),
                  shape = RoundedCornerShape(12.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = colorScheme.primary)
                ) {
                  Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = stringResource(id = R.string.app_update_now),
                    fontWeight = FontWeight.Bold
                  )
                }
              }
            }

            else -> Unit
          }
        }
      }
    }
  }
}

@Composable
private fun VersionPillCard(
  label: String,
  value: String,
  isHighlighted: Boolean,
  modifier: Modifier = Modifier
) {
  val colorScheme = MaterialTheme.colorScheme
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(12.dp),
    color = if (isHighlighted) {
      colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
      colorScheme.surfaceVariant.copy(alpha = 0.55f)
    },
    border = BorderStroke(
      width = 1.dp,
      color = if (isHighlighted) colorScheme.primary.copy(alpha = 0.4f) else colorScheme.outlineVariant
    )
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
      Text(
        text = value,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = if (isHighlighted) colorScheme.primary else colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

private data class UpdateDialogInfo(
  val currentCode: Int,
  val currentName: String,
  val config: AppUpdateConfig,
  val isMandatory: Boolean
)

private fun extractDialogInfo(state: AppUpdateUiState): UpdateDialogInfo? {
  return when (state) {
    is AppUpdateUiState.UpdateAvailable -> UpdateDialogInfo(
      state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory
    )
    is AppUpdateUiState.Downloading -> UpdateDialogInfo(
      state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory
    )
    is AppUpdateUiState.Verifying -> UpdateDialogInfo(
      state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory
    )
    is AppUpdateUiState.ReadyToInstall -> UpdateDialogInfo(
      state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory
    )
    is AppUpdateUiState.PermissionRequired -> UpdateDialogInfo(
      state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory
    )
    is AppUpdateUiState.Error -> UpdateDialogInfo(
      state.currentVersionCode, state.currentVersionName, state.config, state.isMandatory
    )
    else -> null
  }
}
