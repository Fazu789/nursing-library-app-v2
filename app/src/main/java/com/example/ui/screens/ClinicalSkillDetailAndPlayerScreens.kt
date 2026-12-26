package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.GoogleDriveVideoHelper
import com.example.data.VideoVerificationStatus
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.components.ExternalOpenActionButton
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Procedure Detail screen for a Clinical Skills Video.
 * Displays specialty, procedure category, procedure name, semesters, full description,
 * learning objectives, optional precautions, and honest video actions:
 * 1. "Watch Video" (in-app Google Drive preview player)
 * 2. "Open in Google Drive" (external browser / Drive app fallback)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClinicalSkillDetailScreen(
  skillId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onWatchVideo: (String) -> Unit
) {
  val context = LocalContext.current
  val allVideos by viewModel.clinicalSkillVideos.collectAsStateWithLifecycle()
  val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
  val clinicalNavState by viewModel.clinicalSkillsNavigationState.collectAsStateWithLifecycle()
  val isVerifiedAdmin = currentUser?.role == UserRole.ADMIN && currentUser?.isActive == true

  val video = remember(allVideos, skillId, isVerifiedAdmin) {
    allVideos.firstOrNull { it.id == skillId && (isVerifiedAdmin || it.isPublished) }
  }

  var externalOpenError by remember { mutableStateOf<String?>(null) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = video?.procedureName ?: "Clinical Procedure",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("clinical_detail_back_button")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back"
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.surface
        )
      )
    }
  ) { innerPadding ->
    if (video == null) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding)
          .padding(24.dp),
        contentAlignment = Alignment.Center
      ) {
        ClinicalEmptyStateCard(
          title = "Clinical skill video unavailable",
          subtitle = "This procedure video may have been unpublished or removed by an administrator.",
          actionLabel = "Go Back",
          onAction = onBackClick,
          testTagName = "clinical_detail_not_found"
        )
      }
      return@Scaffold
    }

    val specialty = video.specialtyEnum
    val hasValidLink = video.hasValidDriveLink

    val normalizedSkillId = skillId.trim()
    val savedDetailScroll = clinicalNavState.skillDetailScrollFor(normalizedSkillId)
    val detailListState = key(normalizedSkillId) {
      rememberLazyListState(
        initialFirstVisibleItemIndex = savedDetailScroll.firstVisibleItemIndex,
        initialFirstVisibleItemScrollOffset = savedDetailScroll.firstVisibleItemScrollOffset
      )
    }
    LaunchedEffect(detailListState, normalizedSkillId) {
      snapshotFlow {
        detailListState.firstVisibleItemIndex to detailListState.firstVisibleItemScrollOffset
      }
        .distinctUntilChanged()
        .collect { (index, offset) ->
          viewModel.saveClinicalSkillDetailScroll(normalizedSkillId, index, offset)
        }
    }
    DisposableEffect(detailListState, normalizedSkillId) {
      onDispose {
        viewModel.saveClinicalSkillDetailScroll(
          normalizedSkillId,
          detailListState.firstVisibleItemIndex,
          detailListState.firstVisibleItemScrollOffset
        )
      }
    }

    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .background(MaterialTheme.colorScheme.background)
        .testTag("clinical_skill_detail_screen"),
      contentAlignment = Alignment.TopCenter
    ) {
      LazyColumn(
        state = detailListState,
        modifier = Modifier
          .fillMaxSize()
          .widthIn(max = 840.dp)
          .testTag("clinical_skill_detail_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
      ) {
        // Header Card
        item {
          Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier.padding(18.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                if (specialty != null) {
                  Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                  ) {
                    Text(
                      text = specialty.displayName,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.SemiBold,
                      color = MaterialTheme.colorScheme.onPrimaryContainer,
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                  }
                }
                if (!video.isPublished) {
                  Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                  ) {
                    Text(
                      text = "DRAFT",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = MaterialTheme.colorScheme.onTertiaryContainer,
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                  }
                }
              }

              Text(
                text = video.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )

              Text(
                text = "Procedure: ${video.procedureName}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
              )

              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                  Text(
                    text = video.procedureCategory,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                  )
                }
                if (video.semesters.isNotEmpty()) {
                  Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                  ) {
                    Text(
                      text = "Semester ${video.semesters.joinToString(", ")}",
                      style = MaterialTheme.typography.labelMedium,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                  }
                }
              }

              // Video Source & Verification Status indicator
              VideoStatusRow(status = video.verificationStatus, hasValidLink = hasValidLink)

              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

              // Primary Watch Video Button
              Button(
                onClick = { onWatchVideo(video.id) },
                enabled = hasValidLink,
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 52.dp)
                  .testTag("clinical_watch_video_button"),
                shape = RoundedCornerShape(14.dp)
              ) {
                Icon(
                  imageVector = Icons.Rounded.PlayCircleFilled,
                  contentDescription = null,
                  modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = if (hasValidLink) "Watch Video In-App" else "Video Link Unavailable",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold
                )
              }

              // Secondary "Open in Google Drive" Fallback Button
              ExternalOpenActionButton(
                label = "Open in Google Drive",
                enabled = hasValidLink,
                onClick = {
                  externalOpenError = null
                  val result = GoogleDriveVideoHelper.openInGoogleDrive(context, video.resolvedShareUrl ?: video.sourceUrl)
                  if (result.isFailure) {
                    externalOpenError = result.exceptionOrNull()?.message
                      ?: "Unable to open this video in Google Drive."
                  }
                },
                modifier = Modifier.testTag("clinical_open_in_drive_button")
              )

              if (!externalOpenError.isNullOrBlank()) {
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = MaterialTheme.colorScheme.errorContainer,
                  modifier = Modifier.fillMaxWidth()
                ) {
                  Text(
                    text = externalOpenError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp)
                  )
                }
              }
            }
          }
        }

        // Description Card
        if (video.description.isNotBlank()) {
          item {
            Card(
              shape = RoundedCornerShape(16.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier.fillMaxWidth()
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                  )
                  Text(
                    text = "Procedure Overview",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                }
                Text(
                  text = video.description,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        }

        // Learning Objectives Card
        if (video.learningObjectives.isNotEmpty()) {
          item {
            Card(
              shape = RoundedCornerShape(16.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("clinical_detail_objectives_card")
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Checklist,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                  )
                  Text(
                    text = "Learning Objectives",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                }
                video.learningObjectives.forEachIndexed { idx, obj ->
                  Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                  ) {
                    Text(
                      text = "${idx + 1}.",
                      style = MaterialTheme.typography.bodyMedium,
                      fontWeight = FontWeight.Bold,
                      color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                      text = obj,
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      modifier = Modifier.weight(1f)
                    )
                  }
                }
              }
            }
          }
        }

        // Optional Precautions Alert Card
        if (video.precautions.isNotBlank()) {
          item {
            Card(
              shape = RoundedCornerShape(16.dp),
              colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
              ),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("clinical_detail_precautions_card")
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                  )
                  Text(
                    text = "Clinical Precautions & Safety",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                  )
                }
                Text(
                  text = video.precautions,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onErrorContainer
                )
              }
            }
          }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
      }
    }
  }
}

@Composable
private fun VideoStatusRow(
  status: VideoVerificationStatus,
  hasValidLink: Boolean
) {
  val (icon, tint, label) = when {
    !hasValidLink -> Triple(Icons.Rounded.ErrorOutline, MaterialTheme.colorScheme.error, "Invalid or Missing Google Drive Link")
    status == VideoVerificationStatus.ACCESSIBLE -> Triple(Icons.Rounded.Verified, MaterialTheme.colorScheme.primary, "Google Drive Video • Checked Accessible")
    status == VideoVerificationStatus.PRIVATE_OR_RESTRICTED -> Triple(Icons.Rounded.Lock, MaterialTheme.colorScheme.error, "Google Drive Video • May Require Permission")
    status == VideoVerificationStatus.NOT_FOUND -> Triple(Icons.Rounded.BrokenImage, MaterialTheme.colorScheme.error, "Google Drive Video • File Not Found")
    status == VideoVerificationStatus.QUOTA_OR_RATE_LIMITED -> Triple(Icons.Rounded.HourglassBottom, MaterialTheme.colorScheme.error, "Google Drive Video • Playback Quota Limited")
    status == VideoVerificationStatus.UNAVAILABLE -> Triple(Icons.Rounded.WarningAmber, MaterialTheme.colorScheme.error, "Google Drive Video • Preview Unavailable")
    else -> Triple(Icons.Rounded.CloudQueue, MaterialTheme.colorScheme.onSurfaceVariant, "Hosted on Google Drive • Link Format Valid")
  }
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp)
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = tint,
      modifier = Modifier.size(16.dp)
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = tint,
      fontWeight = FontWeight.Medium
    )
  }
}

/**
 * In-app Google Drive Video Preview player screen using Android WebView with the official
 * Google Drive embed preview URL (`https://drive.google.com/file/d/{fileId}/preview`).
 *
 * Strictly obeys Google Drive permissions and quotas (no bypasses) and always provides
 * an honest error state + "Open in Google Drive" fallback button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ClinicalSkillVideoPlayerScreen(
  skillId: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit
) {
  val context = LocalContext.current
  val allVideos by viewModel.clinicalSkillVideos.collectAsStateWithLifecycle()
  val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
  val isVerifiedAdmin = currentUser?.role == UserRole.ADMIN && currentUser?.isActive == true

  val video = remember(allVideos, skillId, isVerifiedAdmin) {
    allVideos.firstOrNull { it.id == skillId && (isVerifiedAdmin || it.isPublished) }
  }

  val previewUrl = video?.resolvedPreviewUrl
  val shareUrl = video?.resolvedShareUrl ?: video?.sourceUrl

  var isLoadingPage by remember(skillId) { mutableStateOf(true) }
  var playerError by remember(skillId) { mutableStateOf<String?>(null) }
  var externalOpenError by remember(skillId) { mutableStateOf<String?>(null) }
  var reloadTrigger by remember(skillId) { mutableIntStateOf(0) }
  var webViewRef by remember { mutableStateOf<WebView?>(null) }

  DisposableEffect(Unit) {
    onDispose {
      webViewRef?.let { wv ->
        runCatching {
          wv.stopLoading()
          wv.loadUrl("about:blank")
          wv.clearHistory()
          wv.removeAllViews()
          wv.destroy()
        }
      }
      webViewRef = null
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = video?.title ?: "Clinical Video Player",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            if (video != null) {
              Text(
                text = video.procedureName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("clinical_player_back_button")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back to Procedure Details"
            )
          }
        },
        actions = {
          if (!shareUrl.isNullOrBlank()) {
            IconButton(
              onClick = {
                externalOpenError = null
                val res = GoogleDriveVideoHelper.openInGoogleDrive(context, shareUrl)
                if (res.isFailure) {
                  externalOpenError = res.exceptionOrNull()?.message
                }
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("clinical_player_top_open_drive_button")
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = "Open in Google Drive"
              )
            }
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.surface
        )
      )
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .background(MaterialTheme.colorScheme.background)
        .testTag("clinical_video_player_screen")
    ) {
      if (video == null || previewUrl.isNullOrBlank()) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
          contentAlignment = Alignment.Center
        ) {
          ClinicalEmptyStateCard(
            title = "Video link unavailable",
            subtitle = "This clinical skill entry does not have a valid Google Drive video link configured.",
            actionLabel = "Go Back",
            onAction = onBackClick,
            testTagName = "clinical_player_invalid_link"
          )
        }
        return@Column
      }

      // Main Video Preview Stage
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f)
          .background(MaterialTheme.colorScheme.surfaceContainerLowest),
        contentAlignment = Alignment.Center
      ) {
        if (playerError == null) {
          key(previewUrl, reloadTrigger) {
            AndroidView(
              modifier = Modifier
                .fillMaxSize()
                .testTag("clinical_video_webview"),
              factory = { ctx ->
                WebView(ctx).apply {
                  layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                  )
                  settings.javaScriptEnabled = true
                  settings.domStorageEnabled = true
                  settings.mediaPlaybackRequiresUserGesture = false
                  settings.loadWithOverviewMode = true
                  settings.useWideViewPort = true
                  settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                  settings.allowFileAccess = false
                  settings.allowContentAccess = false
                  webChromeClient = WebChromeClient()
                  webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                      val lower = url.orEmpty().lowercase(Locale.US)
                      if (lower.contains("accounts.google.com") || lower.contains("servicelogin")) {
                        isLoadingPage = false
                        playerError = "This Google Drive video is private or requires Google sign-in permission. Ask an administrator to share it as 'Anyone with the link' (Viewer), or open it directly in Google Drive."
                        view?.stopLoading()
                        return
                      }
                      isLoadingPage = true
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                      isLoadingPage = false
                    }

                    override fun onReceivedError(
                      view: WebView?,
                      request: WebResourceRequest?,
                      error: WebResourceError?
                    ) {
                      if (request?.isForMainFrame == true) {
                        isLoadingPage = false
                        playerError = GoogleDriveVideoHelper.VIDEO_UNAVAILABLE_FALLBACK_MESSAGE
                      }
                    }

                    override fun onReceivedHttpError(
                      view: WebView?,
                      request: WebResourceRequest?,
                      errorResponse: WebResourceResponse?
                    ) {
                      if (request?.isForMainFrame == true) {
                        val statusCode = errorResponse?.statusCode ?: 500
                        isLoadingPage = false
                        playerError = when (statusCode) {
                          401, 403 -> "This Google Drive video is private or restricted (HTTP $statusCode). Try opening it in Google Drive or contact an administrator."
                          404, 410 -> "This clinical skills video was not found on Google Drive (HTTP $statusCode). It may have been deleted."
                          429 -> "Google Drive playback quota or rate limit was reached (HTTP 429). Please try again later or open in Google Drive."
                          else -> GoogleDriveVideoHelper.VIDEO_UNAVAILABLE_FALLBACK_MESSAGE
                        }
                      }
                    }

                    override fun onReceivedSslError(
                      view: WebView?,
                      handler: SslErrorHandler?,
                      error: SslError?
                    ) {
                      // Strictly never proceed past SSL errors
                      handler?.cancel()
                      isLoadingPage = false
                      playerError = "Secure HTTPS verification failed while loading Google Drive video preview."
                    }
                  }
                  webViewRef = this
                  loadUrl(previewUrl)
                }
              }
            )
          }

          if (isLoadingPage) {
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
              tonalElevation = 4.dp
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                Text(
                  text = "Loading Google Drive video preview…",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurface
                )
              }
            }
          }
        } else {
          // Honest Error Overlay with Retry + Open in Google Drive Fallback
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 520.dp)
              .padding(24.dp)
              .testTag("clinical_player_error_panel"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.PlayDisabled,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(48.dp)
            )
            Text(
              text = "In-App Playback Unavailable",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onBackground,
              textAlign = TextAlign.Center
            )
            Text(
              text = playerError.orEmpty(),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
            Row(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.padding(top = 4.dp)
            ) {
              OutlinedButton(
                onClick = {
                  playerError = null
                  isLoadingPage = true
                  reloadTrigger++
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("clinical_player_retry_button")
              ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Retry")
              }
              Button(
                onClick = {
                  externalOpenError = null
                  val res = GoogleDriveVideoHelper.openInGoogleDrive(context, shareUrl)
                  if (res.isFailure) {
                    externalOpenError = res.exceptionOrNull()?.message
                  }
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("clinical_player_error_open_drive_button")
              ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Open in Google Drive")
              }
            }
          }
        }
      }

      // Honest Footer Bar with Fallback Action
      Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Text(
            text = "Streaming via official Google Drive preview. If playback is slow, restricted, or still processing on Drive, use the fallback button below.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          if (!externalOpenError.isNullOrBlank()) {
            Text(
              text = externalOpenError.orEmpty(),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.error
            )
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            OutlinedButton(
              onClick = {
                playerError = null
                isLoadingPage = true
                reloadTrigger++
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("clinical_player_footer_reload_button")
            ) {
              Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Reload")
            }
            Box(modifier = Modifier.weight(1f)) {
              ExternalOpenActionButton(
                label = "Open in Google Drive",
                onClick = {
                  externalOpenError = null
                  val res = GoogleDriveVideoHelper.openInGoogleDrive(context, shareUrl)
                  if (res.isFailure) {
                    externalOpenError = res.exceptionOrNull()?.message
                  }
                },
                modifier = Modifier.testTag("clinical_player_footer_open_drive_button")
              )
            }
          }
        }
      }
    }
  }
}
