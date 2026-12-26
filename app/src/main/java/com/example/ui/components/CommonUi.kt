package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.BookDownloadState
import com.example.data.BookDownloadStatus
import com.example.data.BookDownloadManager
import com.example.data.BookSourceType
import com.example.data.LibraryNotification
import com.example.data.PdfVerificationStatus
import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.example.R
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.NursingCategory
import com.example.data.model.UserRole
import com.example.ui.theme.*

@Composable
fun NursingLogoImage(
  modifier: Modifier = Modifier,
  showFullBranding: Boolean = false
) {
  val imageRes = if (showFullBranding) R.drawable.nursing_library_logo else R.drawable.nursing_symbol
  Image(
    painter = painterResource(id = imageRes),
    contentDescription = "Nursing Library Logo",
    modifier = modifier,
    contentScale = ContentScale.Fit
  )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NursingHeader(
  title: String = "Nursing Library",
  subtitle: String? = "Digital Education Platform",
  onSearchClick: () -> Unit,
  onNotificationClick: () -> Unit,
  unreadNotificationCount: Int = 2,
  onAdminToggle: () -> Unit,
  isAdminActive: Boolean = false,
  showBackButton: Boolean = false,
  onBackClick: () -> Unit = {},
  onAuthClick: () -> Unit = {},
  currentUserName: String? = null,
  currentUserRole: UserRole? = null
) {
  Surface(
    modifier = Modifier.fillMaxWidth(),
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 2.dp,
    shadowElevation = 1.dp
  ) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
      val isCompact = maxWidth < 380.dp
      val showAdminControls = isAdminActive && currentUserRole == UserRole.ADMIN
      val hideLogoForNarrowAdminBar = !showBackButton && showAdminControls && maxWidth < 350.dp
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .statusBarsPadding()
          .padding(horizontal = if (isCompact) 8.dp else 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.weight(1f)
        ) {
          if (showBackButton) {
            IconButton(
              onClick = onBackClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("header_back_button")
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.primary
              )
            }
            Spacer(modifier = Modifier.width(4.dp))
          } else if (!hideLogoForNarrowAdminBar) {
            NursingLogoImage(
              modifier = Modifier
                .size(if (isCompact) 30.dp else 40.dp)
                .clip(RoundedCornerShape(8.dp)),
              showFullBranding = false
            )
            Spacer(modifier = Modifier.width(if (isCompact) 6.dp else 10.dp))
          }

          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = title,
              style = if (isCompact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null || showAdminControls) {
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
              ) {
                if (subtitle != null) {
                  Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                }
                if (showAdminControls) {
                  Surface(
                    color = AmberAlert.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = "ADMIN",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = AmberAlert,
                      maxLines = 1,
                      softWrap = false,
                      modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                  }
                }
              }
            }
          }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
          // Global Search Action
          IconButton(
            onClick = onSearchClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("header_search_button")
          ) {
            Icon(
              imageVector = Icons.Default.Search,
              contentDescription = "Search Library",
              tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }

          // Notification Bell with Badge
          Box {
            IconButton(
              onClick = onNotificationClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("header_notification_button")
            ) {
              Icon(
                imageVector = Icons.Outlined.Notifications,
                contentDescription = "Notifications",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            if (unreadNotificationCount > 0) {
              Box(
                modifier = Modifier
                  .align(Alignment.TopEnd)
                  .offset(x = (-4).dp, y = 4.dp)
                  .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                  .clip(CircleShape)
                  .background(RoseAlert)
                  .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
              ) {
                Text(
                  text = if (unreadNotificationCount > 99) "99+" else unreadNotificationCount.toString(),
                  color = Color.White,
                  fontSize = 10.sp,
                  fontWeight = FontWeight.Bold,
                  maxLines = 1,
                  softWrap = false
                )
              }
            }
          }

          // Admin Portal Quick Action Button (verified Admin accounts only)
          if (isAdminActive && currentUserRole == UserRole.ADMIN) {
            IconButton(
              onClick = onAdminToggle,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("header_admin_button")
            ) {
              Icon(
                imageVector = Icons.Filled.AdminPanelSettings,
                contentDescription = "Admin Dashboard",
                tint = AmberAlert
              )
            }
          }

          // User Account / Switcher Action
          IconButton(
            onClick = onAuthClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("header_auth_button")
          ) {
            Box(
              modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(
                  Color(currentUserRole?.badgeColorHex ?: TealPrimary.value.toLong()).copy(alpha = 0.2f)
                ),
              contentAlignment = Alignment.Center
            ) {
              Text(
                text = currentUserName?.take(1)?.uppercase() ?: if (currentUserRole == null) "G" else "U",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelSmall,
                color = Color(currentUserRole?.badgeColorHex ?: TealPrimary.value.toLong()),
                maxLines = 1,
                softWrap = false
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun BookCoverCard(
  book: Book,
  modifier: Modifier = Modifier,
  onBookClick: () -> Unit,
  onBookmarkClick: () -> Unit,
  isBookmarked: Boolean
) {
  Card(
    modifier = modifier
      .width(165.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable { onBookClick() }
      .testTag("book_card_${book.id}"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    shape = RoundedCornerShape(12.dp)
  ) {
    Column {
      // Visual Book Cover with medical theme styling
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 130.dp)
          .background(
            Brush.verticalGradient(
              colors = listOf(Color(book.primaryColorHex), Color(book.secondaryColorHex))
            )
          )
          .padding(8.dp)
      ) {
        // Book Spine & Details
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 114.dp)
            .padding(end = 36.dp, bottom = if (book.badgeText != null) 22.dp else 0.dp),
          verticalArrangement = Arrangement.SpaceBetween
        ) {
          Surface(
            color = Color.Black.copy(alpha = 0.3f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = book.edition,
              color = Color.White,
              fontSize = 9.sp,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
          }

          Spacer(modifier = Modifier.height(6.dp))

          Text(
            text = book.title,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )

          Spacer(modifier = Modifier.height(4.dp))

          Text(
            text = book.author,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 9.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }

        // Bookmark action icon
        IconButton(
          onClick = onBookmarkClick,
          modifier = Modifier
            .align(Alignment.TopEnd)
            .minimumInteractiveComponentSize()
            .testTag("bookmark_button_${book.id}")
        ) {
          Icon(
            imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
            contentDescription = if (isBookmarked) "Remove Bookmark" else "Bookmark",
            tint = if (isBookmarked) AmberAlert else Color.White,
            modifier = Modifier.size(20.dp)
          )
        }

        if (book.badgeText != null) {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.align(Alignment.BottomEnd)
          ) {
            Text(
              text = book.badgeText,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              fontSize = 8.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
          }
        }
      }

      // Metadata section
      Column(modifier = Modifier.padding(10.dp)) {
        Text(
          text = book.title,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = book.author,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(6.dp))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Surface(
            color = SageAccent.copy(alpha = 0.12f),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.weight(1f, fill = false)
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
              Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = SageAccent,
                modifier = Modifier.size(10.dp)
              )
              Spacer(modifier = Modifier.width(3.dp))
              Text(
                text = "PDF Ready",
                color = SageAccent,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }

          Spacer(modifier = Modifier.weight(1f))

          Text(
            text = "${book.pages} p.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookDetailedCard(
  book: Book,
  onReadBook: () -> Unit,
  onViewDetails: () -> Unit,
  onBookmarkClick: () -> Unit,
  isBookmarked: Boolean,
  modifier: Modifier = Modifier,
  downloadState: BookDownloadState? = null,
  onDownloadClick: (() -> Unit)? = null,
  onCancelDownload: (() -> Unit)? = null,
  onReadOffline: (() -> Unit)? = null
) {
  Card(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(12.dp))
      .clickable { onViewDetails() }
      .testTag("book_detailed_card_${book.id}"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(modifier = Modifier.padding(14.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
      ) {
        // Book Cover Artwork
        Box(
          modifier = Modifier
            .width(82.dp)
            .height(115.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
              Brush.verticalGradient(
                colors = listOf(Color(book.primaryColorHex), Color(book.secondaryColorHex))
              )
            )
            .padding(6.dp),
          contentAlignment = Alignment.Center
        ) {
          Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
          ) {
            Surface(
              color = Color.Black.copy(alpha = 0.35f),
              shape = RoundedCornerShape(3.dp)
            ) {
              Text(
                text = book.edition,
                color = Color.White,
                fontSize = 7.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp)
              )
            }
            Text(
              text = book.title,
              color = Color.White,
              fontSize = 9.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = if (book.origin == BookOrigin.INDIAN) "INDIAN" else "INT'L",
              color = Color.White.copy(alpha = 0.85f),
              fontSize = 7.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        }

        // Details
        Column(modifier = Modifier.weight(1f)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
          ) {
            FlowRow(
              modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Surface(
                color = if (book.bookType == BookType.TEXTBOOK) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(4.dp)
              ) {
                Text(
                  text = book.bookType.label,
                  color = if (book.bookType == BookType.TEXTBOOK) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
              }

              Surface(
                color = if (book.origin == BookOrigin.INDIAN) SageAccent.copy(alpha = 0.12f) else SkyAccent.copy(alpha = 0.12f),
                shape = RoundedCornerShape(4.dp)
              ) {
                Text(
                  text = book.origin.label,
                  color = if (book.origin == BookOrigin.INDIAN) SageAccent else SkyAccent,
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.SemiBold,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
              }
            }

            IconButton(
              onClick = onBookmarkClick,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("bookmark_btn_${book.id}")
            ) {
              Icon(
                imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                contentDescription = "Bookmark",
                tint = if (isBookmarked) AmberAlert else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(18.dp)
              )
            }
          }

          Spacer(modifier = Modifier.height(4.dp))

          Text(
            text = book.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )

          Text(
            text = "By ${book.author}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )

          Text(
            text = "${book.publisher} • ${book.edition} (${book.year})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )

          Text(
            text = "Subject: ${book.categoryName}",
            style = MaterialTheme.typography.labelSmall,
            color = TealPrimary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      Spacer(modifier = Modifier.height(10.dp))

      // Semesters & Badges row
      val dlStatus = downloadState?.status ?: BookDownloadStatus.NOT_DOWNLOADED
      val isDownloaded = dlStatus == BookDownloadStatus.DOWNLOADED
      val isDownloading = dlStatus == BookDownloadStatus.DOWNLOADING
      val isDownloadFailed = dlStatus == BookDownloadStatus.FAILED
      val canDownload = book.supportsInAppPdfDownload && onDownloadClick != null

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        if (isDownloaded) {
          Surface(
            color = SageAccent.copy(alpha = 0.16f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Icon(Icons.Default.OfflinePin, contentDescription = null, tint = SageAccent, modifier = Modifier.size(11.dp))
              Spacer(modifier = Modifier.width(3.dp))
              Text("Downloaded • Offline Ready", color = SageAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
          }
        } else if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
          Surface(
            color = TealPrimary.copy(alpha = 0.12f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Icon(Icons.Default.PictureAsPdf, contentDescription = null, tint = TealPrimary, modifier = Modifier.size(11.dp))
              Spacer(modifier = Modifier.width(3.dp))
              Text(
                text = if (book.verificationStatus == PdfVerificationStatus.PDF_VERIFIED) "Google Drive • PDF Verified" else "Google Drive PDF",
                color = TealPrimary,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
              )
            }
          }
        } else {
          Surface(
            color = SageAccent.copy(alpha = 0.12f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SageAccent, modifier = Modifier.size(11.dp))
              Spacer(modifier = Modifier.width(3.dp))
              Text("PDF Ready", color = SageAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
          }
        }

        val semText = if (book.semesters.isNotEmpty()) "Sem ${book.semesters.joinToString(", ")}" else ""
        if (semText.isNotEmpty()) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = semText,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
            )
          }
        }
      }

      // Live Download Progress or Failure Notice
      val hasPreservedOfflineCopy = isDownloadFailed && (downloadState?.hasExistingOfflineCopy == true)
      if (isDownloading && downloadState != null) {
        Spacer(modifier = Modifier.height(8.dp))
        Column(modifier = Modifier.fillMaxWidth()) {
          val pct = downloadState.progressPercent
          if (pct != null && downloadState.totalBytes > 0L) {
            LinearProgressIndicator(
              progress = { downloadState.progress.coerceIn(0f, 1f) },
              modifier = Modifier.fillMaxWidth(),
              color = TealPrimary
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
              text = "Downloading $pct% (${BookDownloadManager.formatFileSize(downloadState.downloadedBytes)} / ${BookDownloadManager.formatFileSize(downloadState.totalBytes)})",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("download_progress_label_${book.id}")
            )
          } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = TealPrimary)
            Spacer(modifier = Modifier.height(3.dp))
            Text(
              text = "Downloading PDF (${BookDownloadManager.formatFileSize(downloadState.downloadedBytes)} downloaded)...",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("download_progress_label_${book.id}")
            )
          }
        }
      } else if (isDownloadFailed && !downloadState?.errorMessage.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = downloadState?.errorMessage.orEmpty(),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.error,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.testTag("download_error_label_${book.id}")
        )
      }

      Spacer(modifier = Modifier.height(10.dp))

      // Action Buttons: Downloaded -> Details + Read Offline;
      // Failed replacement with preserved copy -> Retry + Read Offline;
      // Downloadable PDF -> Read Book + Download / Cancel / Retry
      BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackActions = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.4f
        if (stackActions) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            if (isDownloaded) {
              OutlinedButton(
                onClick = onViewDetails,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_view_details_${book.id}")
              ) {
                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Details", style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center)
              }
              Button(
                onClick = { (onReadOffline ?: onReadBook).invoke() },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SageAccent),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_read_offline_${book.id}")
              ) {
                Icon(Icons.Default.OfflinePin, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Read Offline", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center)
              }
            } else if (hasPreservedOfflineCopy) {
              Button(
                onClick = { (onReadOffline ?: onReadBook).invoke() },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SageAccent),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_read_offline_${book.id}")
              ) {
                Icon(Icons.Default.OfflinePin, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Read Offline", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center)
              }
              if (canDownload) {
                OutlinedButton(
                  onClick = { onDownloadClick?.invoke() },
                  shape = RoundedCornerShape(8.dp),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_download_book_${book.id}")
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Retry", style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center)
                }
              }
            } else {
              Button(
                onClick = onReadBook,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_read_book_${book.id}")
              ) {
                Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Read Book", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center)
              }
              if (canDownload) {
                if (isDownloading) {
                  OutlinedButton(
                    onClick = { onCancelDownload?.invoke() },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("btn_cancel_download_${book.id}")
                  ) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cancel", style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center)
                  }
                } else {
                  OutlinedButton(
                    onClick = { onDownloadClick?.invoke() },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("btn_download_book_${book.id}")
                  ) {
                    Icon(if (isDownloadFailed) Icons.Default.Refresh else Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isDownloadFailed) "Retry" else "Download", style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center)
                  }
                }
              } else {
                OutlinedButton(
                  onClick = onViewDetails,
                  shape = RoundedCornerShape(8.dp),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_view_details_${book.id}")
                ) {
                  Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Details", style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center)
                }
              }
            }
          }
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            if (isDownloaded) {
              OutlinedButton(
                onClick = onViewDetails,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .weight(1f)
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_view_details_${book.id}")
              ) {
                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Details", style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
              }
              Button(
                onClick = { (onReadOffline ?: onReadBook).invoke() },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SageAccent),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .weight(1.2f)
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_read_offline_${book.id}")
              ) {
                Icon(Icons.Default.OfflinePin, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Read Offline", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
              }
            } else if (hasPreservedOfflineCopy) {
              if (canDownload) {
                OutlinedButton(
                  onClick = { onDownloadClick?.invoke() },
                  shape = RoundedCornerShape(8.dp),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_download_book_${book.id}")
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Retry", style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                }
              }
              Button(
                onClick = { (onReadOffline ?: onReadBook).invoke() },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SageAccent),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .weight(1.2f)
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_read_offline_${book.id}")
              ) {
                Icon(Icons.Default.OfflinePin, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Read Offline", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
              }
            } else {
              if (canDownload) {
                if (isDownloading) {
                  OutlinedButton(
                    onClick = { onCancelDownload?.invoke() },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                      .weight(1f)
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("btn_cancel_download_${book.id}")
                  ) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Cancel", style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                  }
                } else {
                  OutlinedButton(
                    onClick = { onDownloadClick?.invoke() },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                      .weight(1f)
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("btn_download_book_${book.id}")
                  ) {
                    Icon(if (isDownloadFailed) Icons.Default.Refresh else Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isDownloadFailed) "Retry" else "Download", style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                  }
                }
              } else {
                OutlinedButton(
                  onClick = onViewDetails,
                  shape = RoundedCornerShape(8.dp),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_view_details_${book.id}")
                ) {
                  Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(15.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Details", style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                }
              }

              Button(
                onClick = onReadBook,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                  .weight(1.1f)
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("btn_read_book_${book.id}")
              ) {
                Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Read Book", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
              }
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryCard(
  category: NursingCategory,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  isCountLoading: Boolean = false,
  isCountUnavailable: Boolean = false
) {
  val iconVector = getCategoryIcon(category.iconName)

  Card(
    modifier = modifier
      .clip(RoundedCornerShape(12.dp))
      .clickable { onClick() }
      .testTag("category_card_${category.id}"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    shape = RoundedCornerShape(12.dp),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Box(
        modifier = Modifier
          .size(46.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(Color(category.colorHex).copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = iconVector,
          contentDescription = category.name,
          tint = Color(category.colorHex),
          modifier = Modifier.size(24.dp)
        )
      }

      Spacer(modifier = Modifier.width(12.dp))

      Column(modifier = Modifier.weight(1f)) {
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          Text(
            text = category.code,
            style = MaterialTheme.typography.labelSmall,
            color = Color(category.colorHex),
            fontWeight = FontWeight.Bold
          )
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(
              text = if (category.semesters.isNotEmpty()) "Semester ${category.semesters.joinToString(", ")}" else "INC Core",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
            )
          }
        }

        Spacer(modifier = Modifier.height(2.dp))

        Text(
          text = category.name,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )

        val countLabel = when {
          isCountLoading -> "Loading book count..."
          isCountUnavailable -> "Book count unavailable"
          else -> "${category.bookCount} books & resources"
        }
        Text(
          text = countLabel,
          style = MaterialTheme.typography.bodyMedium,
          color = if (isCountUnavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.testTag("category_book_count_${category.id}")
        )

        if (category.integratedModules.isNotEmpty()) {
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = "Integrated: ${category.integratedModules.joinToString(", ")}",
            style = MaterialTheme.typography.labelSmall,
            color = TealPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      Icon(
        imageVector = Icons.Default.ChevronRight,
        contentDescription = "Open Category",
        tint = MaterialTheme.colorScheme.outline,
        modifier = Modifier.size(20.dp)
      )
    }
  }
}

fun getCategoryIcon(iconName: String): ImageVector {
  return when (iconName) {
    "School" -> Icons.Default.School
    "Healing" -> Icons.Default.Healing
    "Public" -> Icons.Default.Public
    "ChildCare" -> Icons.Default.ChildCare
    "PregnantWoman" -> Icons.Default.PregnantWoman
    "Psychology", "PsychologyAlt" -> Icons.Default.Psychology
    "BarChart" -> Icons.Default.BarChart
    "AutoStories" -> Icons.Default.AutoStories
    "ManageAccounts" -> Icons.Default.ManageAccounts
    "AccessibilityNew" -> Icons.Default.AccessibilityNew
    "Medication" -> Icons.Default.Medication
    "Restaurant" -> Icons.Default.Restaurant
    "Biotech" -> Icons.Default.Biotech
    "Coronavirus" -> Icons.Default.Coronavirus
    "Security" -> Icons.Default.Security
    "LocalHospital" -> Icons.Default.LocalHospital
    "Groups" -> Icons.Default.Groups
    "RecordVoiceOver" -> Icons.Default.RecordVoiceOver
    "LaptopMac" -> Icons.Default.LaptopMac
    "Gavel" -> Icons.Default.Gavel
    "Policy" -> Icons.Default.Policy
    else -> Icons.AutoMirrored.Filled.MenuBook
  }
}

@Composable
fun NotificationSheet(
  notifications: List<LibraryNotification>,
  onDismiss: () -> Unit
) {
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.92f)
        .widthIn(max = 520.dp)
        .heightIn(max = 640.dp),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      Column(
        modifier = Modifier
          .padding(18.dp)
          .verticalScroll(rememberScrollState())
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
          ) {
            Icon(
              imageVector = Icons.Default.Notifications,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "Notifications & Alerts",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold
            )
          }

          IconButton(
            onClick = onDismiss,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(imageVector = Icons.Default.Close, contentDescription = "Close")
          }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (notifications.isEmpty()) {
          Text(
            text = "No new notifications",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        } else {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            notifications.forEach { item ->
              Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
              ) {
                Column(modifier = Modifier.padding(12.dp)) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                  ) {
                    Text(
                      text = item.title,
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                      color = MaterialTheme.colorScheme.primary,
                      modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text(
                      text = item.time,
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.outline
                    )
                  }
                  Spacer(modifier = Modifier.height(4.dp))
                  Text(
                    text = item.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                }
              }
            }
          }
        }

        Spacer(modifier = Modifier.height(16.dp))
        Button(
          onClick = onDismiss,
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
          shape = RoundedCornerShape(8.dp)
        ) {
          Text("Done")
        }
      }
    }
  }
}

@Composable
fun DosageCalculatorDialog(
  onDismiss: () -> Unit
) {
  var calcType by remember { mutableStateOf(0) } // 0: IV Flow Rate, 1: Desired/Have Tablet
  // IV Flow inputs
  var volumeMl by remember { mutableStateOf("1000") }
  var hours by remember { mutableStateOf("8") }
  var dropFactor by remember { mutableStateOf("15") } // gtt/mL

  // Tablet inputs
  var desiredDose by remember { mutableStateOf("500") }
  var haveDose by remember { mutableStateOf("250") }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.94f)
        .widthIn(max = 520.dp)
        .heightIn(max = 680.dp),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      Column(
        modifier = Modifier
          .padding(18.dp)
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
          ) {
            Icon(
              imageVector = Icons.Default.Calculate,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "Clinical Dosage Calculator",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold
            )
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(Icons.Default.Close, contentDescription = "Close")
          }
        }

        Surface(
          color = AmberAlert.copy(alpha = 0.1f),
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.padding(vertical = 8.dp)
        ) {
          Text(
            text = "Always double-check calculations with a second registered nurse per institutional safety protocol.",
            style = MaterialTheme.typography.labelSmall,
            color = AmberAlert,
            modifier = Modifier.padding(8.dp)
          )
        }

        TabRow(selectedTabIndex = calcType) {
          Tab(
            selected = calcType == 0,
            onClick = { calcType = 0 },
            text = {
              Text(
                "IV Flow Rate",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                textAlign = TextAlign.Center
              )
            }
          )
          Tab(
            selected = calcType == 1,
            onClick = { calcType = 1 },
            text = {
              Text(
                "Tablet / Liquid Dose",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                textAlign = TextAlign.Center
              )
            }
          )
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (calcType == 0) {
          // IV Flow calculation
          OutlinedTextField(
            value = volumeMl,
            onValueChange = { volumeMl = it },
            label = { Text("Total Volume (mL)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
          )
          Spacer(modifier = Modifier.height(8.dp))
          OutlinedTextField(
            value = hours,
            onValueChange = { hours = it },
            label = { Text("Infusion Time (Hours)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
          )
          Spacer(modifier = Modifier.height(8.dp))
          OutlinedTextField(
            value = dropFactor,
            onValueChange = { dropFactor = it },
            label = { Text("Drop Factor (gtt/mL)") },
            supportingText = { Text("Standard tubing: 15 or 20 macro, 60 microdrip") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
          )

          Spacer(modifier = Modifier.height(14.dp))

          val vol = volumeMl.toFloatOrNull() ?: 0f
          val hr = hours.toFloatOrNull() ?: 1f
          val df = dropFactor.toFloatOrNull() ?: 15f
          val mlPerHour = if (hr > 0) vol / hr else 0f
          val gttPerMin = if (hr > 0) (vol * df) / (hr * 60f) else 0f

          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(modifier = Modifier.padding(12.dp)) {
              Text(
                text = "Calculated Infusion Rates:",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
              )
              Spacer(modifier = Modifier.height(4.dp))
              Text(
                text = "• Infusion Pump: %.1f mL/hour".format(mlPerHour),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.SemiBold
              )
              Text(
                text = "• Gravity Drip: %.0f gtt/minute (drops/min)".format(gttPerMin),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.Bold
              )
            }
          }
        } else {
          // Desired over have
          OutlinedTextField(
            value = desiredDose,
            onValueChange = { desiredDose = it },
            label = { Text("Desired Dose (D)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
          )
          Spacer(modifier = Modifier.height(8.dp))
          OutlinedTextField(
            value = haveDose,
            onValueChange = { haveDose = it },
            label = { Text("Dose on Hand / Have (H)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
          )

          Spacer(modifier = Modifier.height(14.dp))

          val d = desiredDose.toFloatOrNull() ?: 0f
          val h = haveDose.toFloatOrNull() ?: 1f
          val resultDose = if (h > 0) d / h else 0f

          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(modifier = Modifier.padding(12.dp)) {
              Text(
                text = "Formula: Desired / Have × Quantity",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
              )
              Spacer(modifier = Modifier.height(4.dp))
              Text(
                text = "Administer: %.2f tablet(s) or unit(s)".format(resultDose),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.Bold
              )
            }
          }
        }

        Spacer(modifier = Modifier.height(16.dp))
        Button(
          onClick = onDismiss,
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
          shape = RoundedCornerShape(8.dp)
        ) {
          Text("Done")
        }
      }
    }
  }
}

/**
 * Shared external-link TextButton matching the Syllabus section's Open Externally design.
 * Automatically adapts to Light and Dark Mode using Material 3 primary TextButton styling
 * while maintaining a minimum 48.dp interactive touch target.
 */
@Composable
fun ExternalOpenActionButton(
  label: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true
) {
  TextButton(
    onClick = onClick,
    enabled = enabled,
    modifier = modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 48.dp)
  ) {
    Icon(
      imageVector = Icons.AutoMirrored.Filled.OpenInNew,
      contentDescription = null,
      modifier = Modifier.size(16.dp)
    )
    Spacer(modifier = Modifier.width(6.dp))
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      maxLines = 2,
      textAlign = TextAlign.Center,
      overflow = TextOverflow.Ellipsis
    )
  }
}
