package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.social.SocialMediaConfig
import com.example.data.social.SocialMediaLinkHelper
import com.example.data.social.SocialMediaPlatform
import com.example.data.social.SocialMediaUrlValidator
import com.example.ui.components.ConnectWithUsSection
import com.example.ui.components.SocialPlatformIconBadge
import com.example.ui.components.localizedTitle
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

/**
 * Verified-Admin-only Social Media Links management section inside Admin Portal.
 * Reads and updates `/app_config/social_media` dynamically without requiring an APK update.
 */
@Composable
fun AdminSocialMediaSection(
  config: SocialMediaConfig,
  isLoading: Boolean,
  errorMessage: String?,
  isVerifiedAdmin: Boolean,
  onRefresh: () -> Unit,
  onSavePlatform: suspend (SocialMediaPlatform, String, Boolean) -> Result<SocialMediaConfig>,
  onRemovePlatform: suspend (SocialMediaPlatform) -> Result<SocialMediaConfig>,
  onFeedback: (message: String, isError: Boolean) -> Unit,
  modifier: Modifier = Modifier
) {
  val colorScheme = MaterialTheme.colorScheme
  val scope = rememberCoroutineScope()
  val context = LocalContext.current

  if (!isVerifiedAdmin) {
    Surface(
      modifier = modifier
        .fillMaxWidth()
        .padding(16.dp)
        .testTag("admin_social_unauthorized"),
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
          text = stringResource(R.string.admin_social_unauthorized),
          style = MaterialTheme.typography.bodyMedium,
          color = colorScheme.onErrorContainer
        )
      }
    }
    return
  }

  val activeCount = remember(config) { config.visibleLinks().size }
  var busyPlatform by remember { mutableStateOf<SocialMediaPlatform?>(null) }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("admin_social_media_list"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // 1. Header & Cloud Sync Status Card
    item(key = "social_header_card") {
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_social_header_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        border = BorderStroke(1.dp, colorScheme.outlineVariant)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.admin_social_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface
              )
              Text(
                text = stringResource(R.string.admin_social_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
            }
            IconButton(
              onClick = onRefresh,
              enabled = !isLoading && busyPlatform == null,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("admin_social_refresh_btn")
            ) {
              if (isLoading) {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  strokeWidth = 2.dp,
                  color = TealPrimary
                )
              } else {
                Icon(
                  imageVector = Icons.Default.Refresh,
                  contentDescription = "Refresh Social Media Links",
                  tint = colorScheme.primary
                )
              }
            }
          }

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Surface(
              shape = RoundedCornerShape(20.dp),
              color = if (activeCount > 0) SageAccent.copy(alpha = 0.14f) else colorScheme.surfaceVariant
            ) {
              Text(
                text = "$activeCount of ${SocialMediaPlatform.entries.size} channels active",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (activeCount > 0) SageAccent else colorScheme.onSurfaceVariant,
                modifier = Modifier
                  .padding(horizontal = 10.dp, vertical = 4.dp)
                  .testTag("admin_social_active_count")
              )
            }
          }

          errorMessage?.let { err ->
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.error,
              modifier = Modifier.testTag("admin_social_sync_error")
            )
          }
        }
      }
    }

    // 2. Per-Platform Configuration Cards (Instagram, WhatsApp Channel)
    SocialMediaPlatform.entries.forEach { platform ->
      item(key = "social_platform_${platform.id}") {
        AdminSocialPlatformCard(
          platform = platform,
          savedUrl = config.urlFor(platform),
          savedEnabled = config.isEnabled(platform),
          isBusy = busyPlatform == platform,
          anyBusy = busyPlatform != null,
          onSave = { url, enabled ->
            scope.launch {
              busyPlatform = platform
              val res = onSavePlatform(platform, url, enabled)
              busyPlatform = null
              res.onSuccess {
                val statusLabel = if (enabled) "enabled" else "saved (disabled)"
                onFeedback("${platform.displayName} link $statusLabel.", false)
              }.onFailure { err ->
                onFeedback(err.message ?: "Failed saving ${platform.displayName} link.", true)
              }
            }
          },
          onRemove = {
            scope.launch {
              busyPlatform = platform
              val res = onRemovePlatform(platform)
              busyPlatform = null
              res.onSuccess {
                onFeedback("${platform.displayName} link removed and hidden from users.", false)
              }.onFailure { err ->
                onFeedback(err.message ?: "Failed removing ${platform.displayName} link.", true)
              }
            }
          },
          onTestOpen = { url ->
            val opened = SocialMediaLinkHelper.openSocialLink(context, platform, url)
            if (!opened) {
              onFeedback("Unable to open ${platform.displayName} link on this device.", true)
            }
          }
        )
      }
    }

    // 3. Live Preview for Student/Teacher Dashboard & Settings
    item(key = "social_live_preview") {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Text(
          text = stringResource(R.string.admin_social_preview_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = colorScheme.onSurface
        )

        if (config.hasAnyVisibleLink()) {
          ConnectWithUsSection(
            config = config,
            sectionTagPrefix = "admin_preview"
          )
        } else {
          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_social_preview_hidden_card"),
            shape = RoundedCornerShape(12.dp),
            color = colorScheme.surfaceVariant.copy(alpha = 0.5f),
            border = BorderStroke(1.dp, colorScheme.outlineVariant)
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Icon(
                imageVector = Icons.Default.VisibilityOff,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
              )
              Text(
                text = stringResource(R.string.admin_social_preview_hidden),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AdminSocialPlatformCard(
  platform: SocialMediaPlatform,
  savedUrl: String,
  savedEnabled: Boolean,
  isBusy: Boolean,
  anyBusy: Boolean,
  onSave: (url: String, enabled: Boolean) -> Unit,
  onRemove: () -> Unit,
  onTestOpen: (url: String) -> Unit
) {
  val colorScheme = MaterialTheme.colorScheme
  val title = platform.localizedTitle()

  var urlInput by remember(platform, savedUrl) { mutableStateOf(savedUrl) }
  var enabledInput by remember(platform, savedEnabled, savedUrl) { mutableStateOf(savedEnabled) }
  var localError by remember(platform, savedUrl, savedEnabled) { mutableStateOf<String?>(null) }

  val trimmedInput = urlInput.trim()
  val hasSavedLink = savedUrl.isNotBlank()
  val isLiveActive = savedEnabled && savedUrl.isNotBlank() &&
    SocialMediaUrlValidator.validateUrl(platform, savedUrl, allowEmpty = false).isValid

  val statusText = when {
    isLiveActive -> stringResource(R.string.admin_social_status_active)
    hasSavedLink -> stringResource(R.string.admin_social_status_disabled)
    else -> stringResource(R.string.admin_social_status_not_set)
  }
  val statusBg = when {
    isLiveActive -> SageAccent.copy(alpha = 0.16f)
    hasSavedLink -> colorScheme.secondaryContainer
    else -> colorScheme.surfaceVariant
  }
  val statusFg = when {
    isLiveActive -> SageAccent
    hasSavedLink -> colorScheme.onSecondaryContainer
    else -> colorScheme.onSurfaceVariant
  }

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("admin_social_card_${platform.id}"),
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
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        SocialPlatformIconBadge(platform = platform, size = 40.dp, iconSize = 21.dp)

        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = platform.acceptedDomainsHint,
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
        }

        Surface(
          shape = RoundedCornerShape(8.dp),
          color = statusBg
        ) {
          Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = statusFg,
            modifier = Modifier
              .padding(horizontal = 8.dp, vertical = 4.dp)
              .testTag("admin_social_status_${platform.id}")
          )
        }
      }

      OutlinedTextField(
        value = urlInput,
        onValueChange = { updated ->
          urlInput = updated
          localError = null
          if (updated.isBlank()) {
            enabledInput = false
          }
        },
        label = { Text("$title HTTPS URL") },
        placeholder = { Text(platform.acceptedDomainsHint) },
        singleLine = true,
        isError = localError != null,
        keyboardOptions = KeyboardOptions(
          keyboardType = KeyboardType.Uri,
          imeAction = ImeAction.Done
        ),
        supportingText = {
          val err = localError
          if (err != null) {
            Text(
              text = err,
              color = colorScheme.error,
              modifier = Modifier.testTag("admin_social_error_${platform.id}")
            )
          } else {
            Text(platform.acceptedDomainsHint)
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_social_input_${platform.id}")
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Text(
          text = stringResource(R.string.admin_social_enable_label),
          style = MaterialTheme.typography.bodyMedium,
          color = colorScheme.onSurface,
          modifier = Modifier.weight(1f)
        )
        Switch(
          checked = enabledInput,
          onCheckedChange = { checked ->
            if (checked && urlInput.trim().isEmpty()) {
              localError = "Enter a valid official $title HTTPS link before enabling."
              enabledInput = false
            } else {
              localError = null
              enabledInput = checked
            }
          },
          enabled = !anyBusy,
          modifier = Modifier
            .semantics { contentDescription = "Enable or disable $title link" }
            .testTag("admin_social_switch_${platform.id}")
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Button(
          onClick = {
            if (enabledInput && trimmedInput.isEmpty()) {
              localError = "Enter a valid official $title HTTPS link before enabling."
              return@Button
            }
            if (trimmedInput.isNotEmpty()) {
              val validation = SocialMediaUrlValidator.validateUrl(platform, trimmedInput, allowEmpty = false)
              if (!validation.isValid) {
                localError = validation.primaryError
                return@Button
              }
            }
            localError = null
            onSave(trimmedInput, enabledInput && trimmedInput.isNotEmpty())
          },
          enabled = !anyBusy,
          shape = RoundedCornerShape(10.dp),
          colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_social_save_${platform.id}")
        ) {
          if (isBusy) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onPrimary
            )
            Spacer(modifier = Modifier.width(6.dp))
          } else {
            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
          }
          Text(
            text = stringResource(R.string.admin_social_save_action),
            fontWeight = FontWeight.Bold
          )
        }

        if (hasSavedLink) {
          OutlinedButton(
            onClick = {
              localError = null
              urlInput = ""
              enabledInput = false
              onRemove()
            },
            enabled = !anyBusy,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colorScheme.error),
            border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.5f)),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_social_remove_${platform.id}")
          ) {
            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.admin_social_remove_action), fontWeight = FontWeight.SemiBold)
          }
        }

        if (trimmedInput.isNotEmpty() && SocialMediaUrlValidator.validateUrl(platform, trimmedInput, allowEmpty = false).isValid) {
          IconButton(
            onClick = { onTestOpen(trimmedInput) },
            enabled = !anyBusy,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("admin_social_test_${platform.id}")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.OpenInNew,
              contentDescription = stringResource(R.string.admin_social_test_action),
              tint = colorScheme.primary
            )
          }
        }
      }
    }
  }
}
