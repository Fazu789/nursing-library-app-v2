package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.data.update.ApkDownloadSourceType
import com.example.data.update.AppUpdateConfig
import com.example.data.update.AppUpdateValidator
import kotlinx.coroutines.launch

/**
 * Verified-Admin-only App Update Management section inside the Admin Dashboard.
 * Manages `/app_config/android_update` in Cloud Firestore for GitHub Releases and external HTTPS
 * APK distribution. Does NOT compile or sign APKs on device; admins host the signed APK first,
 * then publish version metadata, download URL, and the verified SHA-256 checksum here.
 */
@Composable
fun AdminAppUpdateSection(
  publishedConfig: AppUpdateConfig?,
  isLoading: Boolean,
  errorMessage: String?,
  isVerifiedAdmin: Boolean,
  onRefresh: () -> Unit,
  onPublishConfig: suspend (AppUpdateConfig) -> Result<AppUpdateConfig>,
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
        .testTag("admin_app_update_unauthorized"),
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
          text = "Only verified active administrators can manage app update releases.",
          style = MaterialTheme.typography.bodyMedium,
          color = colorScheme.onErrorContainer
        )
      }
    }
    return
  }

  var latestVersionCodeInput by remember { mutableStateOf("") }
  var latestVersionNameInput by remember { mutableStateOf("") }
  var minSupportedVersionCodeInput by remember { mutableStateOf("1") }
  var selectedSourceType by remember { mutableStateOf(ApkDownloadSourceType.GITHUB_RELEASES) }
  var apkDownloadUrlInput by remember { mutableStateOf("") }
  var externalApkUrlInput by remember { mutableStateOf("") }
  var apkSha256Input by remember { mutableStateOf("") }
  var expectedSizeMbInput by remember { mutableStateOf("") }
  var updateTitleInput by remember { mutableStateOf("New Update Available") }
  var releaseNotesInput by remember { mutableStateOf("") }
  var isUpdateEnabledInput by remember { mutableStateOf(true) }
  var forceUpdateInput by remember { mutableStateOf(false) }

  var isPublishing by remember { mutableStateOf(false) }
  var localValidationError by remember { mutableStateOf<String?>(null) }

  // Populate form from live Firestore config when loaded, preserving backward compatibility
  LaunchedEffect(publishedConfig) {
    if (publishedConfig != null) {
      latestVersionCodeInput = publishedConfig.latestVersionCode.toString()
      latestVersionNameInput = publishedConfig.latestVersionName
      minSupportedVersionCodeInput = publishedConfig.minimumSupportedVersionCode.toString()
      val savedUrl = publishedConfig.apkDownloadUrl.trim()
      if (savedUrl.isNotEmpty() && !AppUpdateValidator.isValidGitHubReleaseApkUrl(savedUrl)) {
        selectedSourceType = ApkDownloadSourceType.EXTERNAL_HTTPS
        externalApkUrlInput = savedUrl
        apkDownloadUrlInput = ""
      } else {
        selectedSourceType = ApkDownloadSourceType.GITHUB_RELEASES
        apkDownloadUrlInput = savedUrl
        externalApkUrlInput = ""
      }
      apkSha256Input = publishedConfig.apkSha256
      expectedSizeMbInput = publishedConfig.expectedApkSizeBytes
        ?.takeIf { it > 0L }
        ?.let { String.format(java.util.Locale.US, "%.1f", it / (1024.0 * 1024.0)) }
        .orEmpty()
      updateTitleInput = publishedConfig.updateTitle.ifBlank { "New Update Available" }
      releaseNotesInput = publishedConfig.releaseNotes
      isUpdateEnabledInput = publishedConfig.isUpdateEnabled
      forceUpdateInput = publishedConfig.forceUpdate
    }
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("admin_app_update_list"),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // 1. Current Published Status Card
    item(key = "app_update_status_card") {
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_app_update_status_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        border = BorderStroke(1.dp, colorScheme.outlineVariant)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = Icons.Default.SystemUpdate,
                contentDescription = null,
                tint = colorScheme.primary
              )
              Column {
                Text(
                  text = "Published Android Update",
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = colorScheme.onSurface
                )
                Text(
                  text = "Firestore: /app_config/android_update",
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = FontFamily.Monospace,
                  color = colorScheme.onSurfaceVariant
                )
              }
            }
            IconButton(
              onClick = onRefresh,
              modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("admin_app_update_refresh_btn")
            ) {
              Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Refresh Published Update Metadata"
              )
            }
          }

          HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.6f))

          Text(
            text = "Installed Admin APK: v${BuildConfig.VERSION_NAME} (Code ${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.labelMedium,
            color = colorScheme.onSurfaceVariant
          )

          when {
            isLoading -> {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                  text = "Loading current update metadata from Firestore...",
                  style = MaterialTheme.typography.bodySmall,
                  color = colorScheme.onSurfaceVariant
                )
              }
            }

            errorMessage != null -> {
              Surface(
                color = colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
              ) {
                Text(
                  text = errorMessage,
                  style = MaterialTheme.typography.bodySmall,
                  color = colorScheme.onErrorContainer,
                  modifier = Modifier.padding(10.dp)
                )
              }
            }

            publishedConfig == null -> {
              Surface(
                color = colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("admin_app_update_empty_state")
              ) {
                Text(
                  text = "No update configuration has been published yet. Complete the form below using GitHub Releases or an external HTTPS APK link to publish your first release.",
                  style = MaterialTheme.typography.bodySmall,
                  color = colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(12.dp)
                )
              }
            }

            else -> {
              val publishedSource = AppUpdateValidator.detectDownloadSourceType(publishedConfig.apkDownloadUrl)
              val publishedHost = AppUpdateValidator.extractDownloadHost(publishedConfig.apkDownloadUrl)
              Surface(
                color = colorScheme.primaryContainer.copy(alpha = 0.4f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("admin_app_update_published_summary")
              ) {
                Column(
                  modifier = Modifier.padding(12.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Text(
                    text = "Latest Published: v${publishedConfig.latestVersionName} (Code ${publishedConfig.latestVersionCode})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface
                  )
                  Text(
                    text = "Min Supported Code: ${publishedConfig.minimumSupportedVersionCode} • " +
                      "Detection: ${if (publishedConfig.isUpdateEnabled) "Enabled" else "Disabled"} • " +
                      "Mode: ${if (publishedConfig.forceUpdate) "Mandatory" else "Optional"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                  )
                  Text(
                    text = "Source: ${publishedSource?.label ?: "Unrecognized"}" +
                      (publishedHost?.let { " ($it)" }.orEmpty()),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface
                  )
                  Text(
                    text = "SHA-256: ${publishedConfig.apkSha256.take(16)}…${publishedConfig.apkSha256.takeLast(12)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = colorScheme.primary
                  )
                }
              }
            }
          }
        }
      }
    }

    // 2. Workflow Reminder Banner
    item(key = "app_update_info_banner") {
      Surface(
        color = colorScheme.secondaryContainer.copy(alpha = 0.45f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
      ) {
        Row(
          modifier = Modifier.padding(12.dp),
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Default.Info,
            contentDescription = null,
            tint = colorScheme.secondary,
            modifier = Modifier.size(20.dp)
          )
          Text(
            text = "Build and sign the release APK with the same Nursing Library keystore, host it on GitHub Releases or a trusted external HTTPS link, compute its SHA-256 checksum, then publish the verified release metadata below.",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant
          )
        }
      }
    }

    // 3. Publish / Edit Update Configuration Form
    item(key = "app_update_form_card") {
      Card(
        modifier = Modifier.fillMaxWidth(),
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
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.Security,
              contentDescription = null,
              tint = colorScheme.primary
            )
            Text(
              text = "Publish Release Metadata",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            OutlinedTextField(
              value = latestVersionCodeInput,
              onValueChange = {
                latestVersionCodeInput = it.filter { ch -> ch.isDigit() }
                localValidationError = null
              },
              label = { Text("Latest Version Code *") },
              placeholder = { Text("e.g. 3") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
              singleLine = true,
              modifier = Modifier
                .weight(1f)
                .testTag("admin_update_version_code_input")
            )
            OutlinedTextField(
              value = latestVersionNameInput,
              onValueChange = {
                latestVersionNameInput = it
                localValidationError = null
              },
              label = { Text("Version Name *") },
              placeholder = { Text("e.g. 1.2.0") },
              singleLine = true,
              modifier = Modifier
                .weight(1f)
                .testTag("admin_update_version_name_input")
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            OutlinedTextField(
              value = minSupportedVersionCodeInput,
              onValueChange = {
                minSupportedVersionCodeInput = it.filter { ch -> ch.isDigit() }
                localValidationError = null
              },
              label = { Text("Min Supported Code *") },
              placeholder = { Text("e.g. 1") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
              singleLine = true,
              modifier = Modifier
                .weight(1f)
                .testTag("admin_update_min_version_input")
            )
            OutlinedTextField(
              value = expectedSizeMbInput,
              onValueChange = {
                expectedSizeMbInput = it.filter { ch -> ch.isDigit() || ch == '.' }
                localValidationError = null
              },
              label = { Text("APK Size (MB)") },
              placeholder = { Text("Optional") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              singleLine = true,
              modifier = Modifier
                .weight(1f)
                .testTag("admin_update_size_mb_input")
            )
          }
        }
      }
    }

    // 4. Download Source, Preview & SHA-256 Verification Card
    item(key = "app_update_artifact_card") {
      val activeUrl = when (selectedSourceType) {
        ApkDownloadSourceType.GITHUB_RELEASES -> apkDownloadUrlInput.trim()
        ApkDownloadSourceType.EXTERNAL_HTTPS -> externalApkUrlInput.trim()
      }
      val isActiveUrlValid = when (selectedSourceType) {
        ApkDownloadSourceType.GITHUB_RELEASES -> AppUpdateValidator.isValidGitHubReleaseApkUrl(activeUrl)
        ApkDownloadSourceType.EXTERNAL_HTTPS -> AppUpdateValidator.isValidExternalApkUrl(activeUrl)
      }
      val previewHost = AppUpdateValidator.extractDownloadHost(activeUrl)
      val detectedType = AppUpdateValidator.detectDownloadSourceType(activeUrl)

      Card(
        modifier = Modifier.fillMaxWidth(),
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
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.Link,
              contentDescription = null,
              tint = colorScheme.primary
            )
            Text(
              text = "APK Download Source",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            FilterChip(
              selected = selectedSourceType == ApkDownloadSourceType.GITHUB_RELEASES,
              onClick = {
                selectedSourceType = ApkDownloadSourceType.GITHUB_RELEASES
                localValidationError = null
              },
              label = { Text("GitHub Releases") },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_update_source_github")
            )
            FilterChip(
              selected = selectedSourceType == ApkDownloadSourceType.EXTERNAL_HTTPS,
              onClick = {
                selectedSourceType = ApkDownloadSourceType.EXTERNAL_HTTPS
                localValidationError = null
              },
              label = { Text("External HTTPS URL") },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_update_source_external")
            )
          }

          if (selectedSourceType == ApkDownloadSourceType.GITHUB_RELEASES) {
            OutlinedTextField(
              value = apkDownloadUrlInput,
              onValueChange = {
                apkDownloadUrlInput = it
                localValidationError = null
              },
              label = { Text("GitHub Releases APK URL *") },
              placeholder = { Text("https://github.com/owner/repo/releases/download/v1.2.0/app.apk") },
              trailingIcon = {
                if (apkDownloadUrlInput.isNotEmpty()) {
                  IconButton(
                    onClick = {
                      apkDownloadUrlInput = ""
                      localValidationError = null
                    },
                    modifier = Modifier.testTag("admin_update_clear_github_url_btn")
                  ) {
                    Icon(
                      imageVector = Icons.Default.Clear,
                      contentDescription = "Clear GitHub Releases URL"
                    )
                  }
                }
              },
              supportingText = {
                val trimmed = apkDownloadUrlInput.trim()
                if (trimmed.isNotEmpty() && !AppUpdateValidator.isValidGitHubReleaseApkUrl(trimmed)) {
                  Text(
                    text = "Must be an HTTPS GitHub Releases .apk URL",
                    color = colorScheme.error
                  )
                }
              },
              isError = apkDownloadUrlInput.isNotBlank() &&
                !AppUpdateValidator.isValidGitHubReleaseApkUrl(apkDownloadUrlInput),
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_update_apk_url_input")
            )
          } else {
            OutlinedTextField(
              value = externalApkUrlInput,
              onValueChange = {
                externalApkUrlInput = it
                localValidationError = null
              },
              label = { Text("External HTTPS APK Download URL *") },
              placeholder = { Text("https://cdn.example.com/releases/nursing-library-v1.3.0.apk") },
              trailingIcon = {
                if (externalApkUrlInput.isNotEmpty()) {
                  IconButton(
                    onClick = {
                      externalApkUrlInput = ""
                      localValidationError = null
                    },
                    modifier = Modifier.testTag("admin_update_clear_external_url_btn")
                  ) {
                    Icon(
                      imageVector = Icons.Default.Clear,
                      contentDescription = "Clear External APK URL"
                    )
                  }
                }
              },
              supportingText = {
                val trimmed = externalApkUrlInput.trim()
                if (trimmed.isNotEmpty() && !AppUpdateValidator.isValidExternalApkUrl(trimmed)) {
                  Text(
                    text = "Must be a valid HTTPS URL (no HTTP, localhost, credentials, whitespace, or bare domain)",
                    color = colorScheme.error
                  )
                } else {
                  Text(
                    text = "No GitHub metadata required. Supports direct HTTPS APK links from CDNs or cloud mirrors.",
                    color = colorScheme.onSurfaceVariant
                  )
                }
              },
              isError = externalApkUrlInput.isNotBlank() &&
                !AppUpdateValidator.isValidExternalApkUrl(externalApkUrlInput),
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_update_external_url_input")
            )
          }

          // Live Download Source Preview Card
          val previewContainerColor = when {
            activeUrl.isEmpty() -> colorScheme.surfaceVariant.copy(alpha = 0.5f)
            isActiveUrlValid -> colorScheme.primaryContainer.copy(alpha = 0.35f)
            else -> colorScheme.errorContainer.copy(alpha = 0.55f)
          }
          val previewContentColor = when {
            activeUrl.isEmpty() -> colorScheme.onSurfaceVariant
            isActiveUrlValid -> colorScheme.onSurface
            else -> colorScheme.onErrorContainer
          }
          Surface(
            color = previewContainerColor,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
              1.dp,
              when {
                activeUrl.isEmpty() -> colorScheme.outlineVariant
                isActiveUrlValid -> colorScheme.primary.copy(alpha = 0.45f)
                else -> colorScheme.error.copy(alpha = 0.5f)
              }
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_update_source_preview")
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                Icon(
                  imageVector = when {
                    activeUrl.isEmpty() -> Icons.Default.Info
                    isActiveUrlValid -> Icons.Default.CheckCircle
                    else -> Icons.Default.ErrorOutline
                  },
                  contentDescription = null,
                  tint = when {
                    activeUrl.isEmpty() -> colorScheme.onSurfaceVariant
                    isActiveUrlValid -> colorScheme.primary
                    else -> colorScheme.error
                  },
                  modifier = Modifier.size(16.dp)
                )
                Text(
                  text = when {
                    activeUrl.isEmpty() -> "Download Source Preview • No URL entered"
                    isActiveUrlValid -> "Download Source Preview • Ready (${detectedType?.label ?: selectedSourceType.label})"
                    else -> "Download Source Preview • Invalid URL"
                  },
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = previewContentColor
                )
              }
              if (activeUrl.isNotEmpty()) {
                Text(
                  text = "Host: ${previewHost ?: "Invalid host"}",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Medium,
                  color = previewContentColor
                )
                Text(
                  text = activeUrl,
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = FontFamily.Monospace,
                  color = previewContentColor.copy(alpha = 0.9f)
                )
              } else {
                Text(
                  text = "Enter a ${selectedSourceType.label} link above to preview the destination before publishing.",
                  style = MaterialTheme.typography.labelSmall,
                  color = previewContentColor
                )
              }
              if (selectedSourceType == ApkDownloadSourceType.EXTERNAL_HTTPS && isActiveUrlValid) {
                Text(
                  text = "Note: External links are stored in /app_config/android_update with mandatory SHA-256 verification. Student-app external download handling is part of Phase 2.",
                  style = MaterialTheme.typography.labelSmall,
                  color = colorScheme.onSurfaceVariant
                )
              }
            }
          }

          OutlinedTextField(
            value = apkSha256Input,
            onValueChange = {
              apkSha256Input = it.trim()
              localValidationError = null
            },
            label = { Text("APK SHA-256 Checksum (64 hex chars) *") },
            placeholder = { Text("64-character lowercase/uppercase SHA-256 hex") },
            supportingText = {
              val len = apkSha256Input.trim().length
              Text(
                text = if (len == 0) {
                  "Required to cryptographically verify the APK before installation"
                } else if (AppUpdateValidator.isValidSha256(apkSha256Input)) {
                  "Valid 64-character SHA-256 digest"
                } else {
                  "$len / 64 valid hexadecimal characters"
                },
                color = if (len > 0 && !AppUpdateValidator.isValidSha256(apkSha256Input)) {
                  colorScheme.error
                } else {
                  colorScheme.onSurfaceVariant
                }
              )
            },
            isError = apkSha256Input.isNotBlank() && !AppUpdateValidator.isValidSha256(apkSha256Input),
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_update_sha256_input")
          )
        }
      }
    }

    // 5. Update Title & Release Notes Card
    item(key = "app_update_notes_card") {
      Card(
        modifier = Modifier.fillMaxWidth(),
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
          OutlinedTextField(
            value = updateTitleInput,
            onValueChange = {
              updateTitleInput = it
              localValidationError = null
            },
            label = { Text("Update Title *") },
            placeholder = { Text("New Update Available") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_update_title_input")
          )

          OutlinedTextField(
            value = releaseNotesInput,
            onValueChange = {
              releaseNotesInput = it
              localValidationError = null
            },
            label = { Text("Release Notes (What's New)") },
            placeholder = { Text("• New clinical syllabus updates\n• Faster PDF offline reader") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_update_notes_input")
          )
        }
      }
    }

    // 6. Rollout Policy & Publish Card
    item(key = "app_update_policy_card") {
      Card(
        modifier = Modifier.fillMaxWidth(),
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
          // Toggle: Enable Update Detection
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Enable Update Detection",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface
              )
              Text(
                text = "When disabled, users will not receive update prompts.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
            }
            Switch(
              checked = isUpdateEnabledInput,
              onCheckedChange = { isUpdateEnabledInput = it },
              modifier = Modifier.testTag("admin_update_enabled_switch")
            )
          }

          // Toggle: Mandatory / Force Update
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Mandatory Update (Force Update)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (forceUpdateInput) colorScheme.error else colorScheme.onSurface
              )
              Text(
                text = "Hides the 'Later' button for all versions older than Latest Version Code. Versions below Min Supported Code are always required.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
            }
            Switch(
              checked = forceUpdateInput,
              onCheckedChange = { forceUpdateInput = it },
              modifier = Modifier.testTag("admin_update_force_switch")
            )
          }

          if (localValidationError != null) {
            Surface(
              color = colorScheme.errorContainer,
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_update_validation_error")
            ) {
              Text(
                text = localValidationError ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onErrorContainer,
                modifier = Modifier.padding(10.dp)
              )
            }
          }

          Spacer(modifier = Modifier.height(4.dp))

          Button(
            onClick = {
              val latestCode = latestVersionCodeInput.toIntOrNull()
              val minCode = minSupportedVersionCodeInput.toIntOrNull()
              val expectedBytes = expectedSizeMbInput.trim().takeIf { it.isNotEmpty() }?.let { mbStr ->
                val parsedMb = mbStr.toDoubleOrNull()
                if (parsedMb == null || parsedMb < 0.0) {
                  localValidationError = "Expected APK size must be a valid non-negative number in MB."
                  return@Button
                }
                (parsedMb * 1024.0 * 1024.0).toLong()
              }

              if (latestCode == null || latestCode < 1) {
                localValidationError = "Enter a valid positive integer for Latest Version Code."
                return@Button
              }
              if (minCode == null || minCode < 1) {
                localValidationError = "Enter a valid positive integer for Minimum Supported Version Code."
                return@Button
              }

              val resolvedDownloadUrl = when (selectedSourceType) {
                ApkDownloadSourceType.GITHUB_RELEASES -> apkDownloadUrlInput.trim()
                ApkDownloadSourceType.EXTERNAL_HTTPS -> externalApkUrlInput.trim()
              }
              if (resolvedDownloadUrl.isEmpty()) {
                localValidationError = when (selectedSourceType) {
                  ApkDownloadSourceType.GITHUB_RELEASES ->
                    "GitHub Releases APK URL is required. Switch to External HTTPS URL if using another host."
                  ApkDownloadSourceType.EXTERNAL_HTTPS ->
                    "External HTTPS APK download URL is required."
                }
                return@Button
              }
              if (selectedSourceType == ApkDownloadSourceType.GITHUB_RELEASES &&
                !AppUpdateValidator.isValidGitHubReleaseApkUrl(resolvedDownloadUrl)
              ) {
                localValidationError =
                  "GitHub Releases URL must match https://github.com/<owner>/<repo>/releases/download/<tag>/<file>.apk."
                return@Button
              }
              if (selectedSourceType == ApkDownloadSourceType.EXTERNAL_HTTPS &&
                !AppUpdateValidator.isValidExternalApkUrl(resolvedDownloadUrl)
              ) {
                localValidationError =
                  "External download URL must be a valid HTTPS link (no HTTP, localhost, credentials, whitespace, or bare domain)."
                return@Button
              }

              val candidate = AppUpdateConfig(
                latestVersionCode = latestCode,
                latestVersionName = latestVersionNameInput.trim(),
                minimumSupportedVersionCode = minCode,
                apkDownloadUrl = resolvedDownloadUrl,
                apkSha256 = AppUpdateValidator.normalizeSha256(apkSha256Input),
                forceUpdate = forceUpdateInput,
                updateTitle = updateTitleInput.trim(),
                releaseNotes = releaseNotesInput.trim(),
                isUpdateEnabled = isUpdateEnabledInput,
                expectedApkSizeBytes = expectedBytes
              )

              val validation = AppUpdateValidator.validateConfig(candidate)
              if (!validation.isValid) {
                localValidationError = validation.primaryError ?: "Please correct the highlighted fields."
                return@Button
              }

              localValidationError = null
              isPublishing = true
              scope.launch {
                val res = onPublishConfig(candidate)
                isPublishing = false
                if (res.isSuccess) {
                  onFeedback(
                    "Published Android update v${candidate.latestVersionName} (Code ${candidate.latestVersionCode}) to /app_config/android_update.",
                    false
                  )
                } else {
                  val err = res.exceptionOrNull()?.message ?: "Failed to publish update metadata."
                  localValidationError = err
                  onFeedback(err, true)
                }
              }
            },
            enabled = !isPublishing,
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_update_publish_btn"),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = colorScheme.primary)
          ) {
            if (isPublishing) {
              CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = colorScheme.onPrimary
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text("Publishing Update...")
            } else {
              Icon(
                imageVector = Icons.Default.CloudUpload,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text("Publish Update to Firestore", fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }
  }
}
