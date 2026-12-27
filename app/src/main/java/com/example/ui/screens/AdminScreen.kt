package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.BookSourceType
import com.example.data.DriveAccessibilityResult
import com.example.data.GoogleDriveLinkHelper
import com.example.data.PdfVerificationStatus
import com.example.data.SubjectCategoryCatalog
import com.example.data.model.*
import com.example.ui.NursingViewModel
import com.example.ui.components.NursingLogoImage
import com.example.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminScreen(
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  onOpenPdf: (String) -> Unit = {},
  onVerifyPyqDriveLink: (suspend (String) -> DriveAccessibilityResult)? = null,
  onVerifyClinicalVideoLink: (suspend (String) -> com.example.data.DriveVideoAccessibilityResult)? = null,
  onVerifyCompetitiveDriveLink: (suspend (String) -> DriveAccessibilityResult)? = null
) {
  val books by viewModel.books.collectAsState()
  val categories by viewModel.categories.collectAsState()
  val pendingResources by viewModel.pendingResources.collectAsState()
  val researchPapers by viewModel.researchPapers.collectAsState()
  val sampleResearchPapers by viewModel.sampleResearchPapers.collectAsState()
  val isLoadingResearchPapers by viewModel.isLoadingResearchPapers.collectAsState()
  val researchPapersError by viewModel.researchPapersError.collectAsState()
  val syllabusEntries by viewModel.syllabusEntries.collectAsState()
  val isLoadingSyllabus by viewModel.isLoadingSyllabus.collectAsState()
  val syllabusError by viewModel.syllabusError.collectAsState()
  val previousYearPapers by viewModel.previousYearPapers.collectAsState()
  val isLoadingPreviousYearPapers by viewModel.isLoadingPreviousYearPapers.collectAsState()
  val previousYearPapersError by viewModel.previousYearPapersError.collectAsState()
  val clinicalSkillVideos by viewModel.clinicalSkillVideos.collectAsState()
  val competitiveBooks by viewModel.competitiveBooks.collectAsState()
  val bookDownloadStates by viewModel.bookDownloadStates.collectAsState()
  val userFeedback by viewModel.userFeedback.collectAsState()
  val isLoadingUserFeedback by viewModel.isLoadingUserFeedback.collectAsState()
  val userFeedbackError by viewModel.userFeedbackError.collectAsState()
  val allUsers by viewModel.allUsers.collectAsState()
  val currentUser by viewModel.currentUser.collectAsState()
  val adminNotifications by viewModel.adminNotificationLogs.collectAsState()
  val isLoadingAdminUsers by viewModel.isLoadingAdminUsers.collectAsState()
  val adminUsersError by viewModel.adminUsersError.collectAsState()
  val isLoadingPendingQueue by viewModel.isLoadingPendingQueue.collectAsState()
  val pendingQueueError by viewModel.pendingQueueError.collectAsState()
  val publishedUpdateConfig by viewModel.publishedUpdateConfig.collectAsState()
  val isLoadingUpdateConfig by viewModel.isLoadingUpdateConfig.collectAsState()
  val updateConfigError by viewModel.updateConfigError.collectAsState()
  val notificationCampaigns by viewModel.notificationCampaigns.collectAsState()
  val isLoadingNotificationCampaigns by viewModel.isLoadingNotificationCampaigns.collectAsState()
  val notificationCampaignsError by viewModel.notificationCampaignsError.collectAsState()
  val lastAutoNotificationEvent by viewModel.lastAutoNotificationEvent.collectAsState()
  val autoNotificationFailures by viewModel.autoNotificationFailures.collectAsState()
  val isRecoveringStrandedCampaigns by viewModel.isRecoveringStrandedCampaigns.collectAsState()
  val socialMediaConfig by viewModel.socialMediaConfig.collectAsState()
  val isLoadingSocialMediaConfig by viewModel.isLoadingSocialMediaConfig.collectAsState()
  val socialMediaConfigError by viewModel.socialMediaConfigError.collectAsState()
  val maintenanceState by viewModel.maintenanceState.collectAsState()
  val context = LocalContext.current
  val isVerifiedActiveAdmin = currentUser?.role == UserRole.ADMIN && currentUser?.isActive == true

  val pendingCount = pendingResources.count { it.status == ResourceApprovalStatus.PENDING }
  val approvedCount = pendingResources.count { it.status == ResourceApprovalStatus.APPROVED }
  val rejectedCount = pendingResources.count { it.status == ResourceApprovalStatus.REJECTED }
  val openFeedbackCount = userFeedback.count {
    it.status == FeedbackStatus.PENDING || it.status == FeedbackStatus.REVIEWED || it.status == FeedbackStatus.APPROVED
  }

  val coroutineScope = rememberCoroutineScope()

  LaunchedEffect(currentUser?.id, currentUser?.role, currentUser?.isActive) {
    if (currentUser?.role == UserRole.ADMIN && currentUser?.isActive == true) {
      viewModel.refreshAdminData()
      viewModel.refreshPublishedUpdateConfig()
      viewModel.refreshNotificationCampaigns(forceTokenRefresh = false)
      viewModel.refreshClinicalSkills()
      viewModel.refreshCompetitiveBooks()
      viewModel.refreshCompetitiveExamCategories()
      viewModel.refreshSocialMediaConfig()
      viewModel.refreshMaintenanceStatus()
    }
  }

  var adminTab by remember { mutableStateOf(0) } // 0: Catalog Table, 1: Add New Book, 2: Review Queue, 3: Registered Users
  var searchQuery by remember { mutableStateOf("") }
  var userSearchQuery by remember { mutableStateOf("") }
  var selectedRoleFilter by remember { mutableStateOf<UserRole?>(null) }
  var selectedActiveFilter by remember { mutableStateOf<Boolean?>(null) } // null: All, true: Active, false: Inactive
  var userSortOption by remember { mutableStateOf(0) } // 0: Newest First, 1: Oldest First, 2: Name A-Z
  var selectedQueueStatus by remember { mutableStateOf(ResourceApprovalStatus.PENDING) }
  var showEmailNotificationsDialog by remember { mutableStateOf(false) }

  var actionFeedbackMessage by remember { mutableStateOf<String?>(null) }
  var actionFeedbackIsError by remember { mutableStateOf(false) }

  var editingBook by remember { mutableStateOf<Book?>(null) }
  var pendingDeleteBook by remember { mutableStateOf<Book?>(null) }
  var isDeletingBook by remember { mutableStateOf(false) }
  var deleteBookError by remember { mutableStateOf<String?>(null) }
  var isSavingNewBook by remember { mutableStateOf(false) }
  var showAddBookSuccessDialog by remember { mutableStateOf(false) }

  var roleEditUser by remember { mutableStateOf<UserAccount?>(null) }
  var selectedNewRole by remember { mutableStateOf(UserRole.STUDENT) }
  var showRoleDialog by remember { mutableStateOf(false) }
  var isUpdatingRole by remember { mutableStateOf(false) }
  var roleDialogError by remember { mutableStateOf<String?>(null) }
  var togglingStatusUserId by remember { mutableStateOf<String?>(null) }
  var usersPage by remember { mutableStateOf(0) }
  var viewingUserDetails by remember { mutableStateOf<UserAccount?>(null) }
  var pendingStatusUser by remember { mutableStateOf<Pair<UserAccount, Boolean>?>(null) }
  var isSubmittingStatusChange by remember { mutableStateOf(false) }
  var statusDialogError by remember { mutableStateOf<String?>(null) }
  var pendingDeleteUser by remember { mutableStateOf<UserAccount?>(null) }
  var isDeletingUserAccount by remember { mutableStateOf(false) }
  var deleteUserDialogError by remember { mutableStateOf<String?>(null) }

  // Review Queue approval & rejection dialog states
  var approvingPendingResource by remember { mutableStateOf<PendingResource?>(null) }
  var approvalTitle by remember { mutableStateOf("") }
  var approvalAuthor by remember { mutableStateOf("") }
  var approvalCategoryId by remember { mutableStateOf("") }
  var approvalSemesters by remember { mutableStateOf(setOf(1)) }
  var approvalCategoryDropdown by remember { mutableStateOf(false) }
  var approvalNotes by remember { mutableStateOf("Approved & published to library catalog") }
  var rejectingPendingResource by remember { mutableStateOf<PendingResource?>(null) }
  var rejectionReason by remember { mutableStateOf("Rejected: Content not aligned with INC curriculum or duplicate") }
  var isProcessingReviewAction by remember { mutableStateOf(false) }
  var reviewDialogError by remember { mutableStateOf<String?>(null) }

  // Add Book Form state (Google Drive PDF & INC metadata)
  var newTitle by remember { mutableStateOf("") }
  var newAuthor by remember { mutableStateOf("") }
  var newEdition by remember { mutableStateOf("1st Edition (INC Aligned)") }
  var newPublisher by remember { mutableStateOf("Nursing Library Hub") }
  var newYear by remember { mutableStateOf("2025") }
  var newPages by remember { mutableStateOf("450") }
  var newIsbn by remember { mutableStateOf("") }
  var newCategoryId by remember { mutableStateOf(categories.firstOrNull()?.id ?: "inc_found") }
  var newBookType by remember { mutableStateOf(BookType.TEXTBOOK) }
  var newOrigin by remember { mutableStateOf(BookOrigin.INDIAN) }
  var newIsRecommended by remember { mutableStateOf(true) }
  var newSelectedSemesters by remember { mutableStateOf(setOf(1)) }
  var newDescription by remember { mutableStateOf("") }
  var newLanguage by remember { mutableStateOf("English") }
  var newDriveLink by remember { mutableStateOf("") }
  var isVerifyingDriveLink by remember { mutableStateOf(false) }
  var liveDriveCheckResult by remember { mutableStateOf<DriveAccessibilityResult?>(null) }
  var bookSourceFilter by remember { mutableStateOf<BookSourceType?>(null) }
  var categoryDropdownExpanded by remember { mutableStateOf(false) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NursingLogoImage(modifier = Modifier.size(28.dp), showFullBranding = false)
            Column(modifier = Modifier.weight(1f)) {
              Text(
                "Admin Portal",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Text(
                "INC B.Sc Nursing Curriculum Catalog",
                style = MaterialTheme.typography.labelSmall,
                color = AmberAlert,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier.testTag("admin_back_button")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Exit Admin")
          }
        },
        actions = {
          if (currentUser?.role == UserRole.ADMIN) {
            IconButton(
              onClick = {
                coroutineScope.launch {
                  val res = viewModel.refreshAdminData()
                  if (res.isSuccess) {
                    actionFeedbackIsError = false
                    actionFeedbackMessage = "Synced live users & review queue from Cloud Firestore."
                  } else {
                    actionFeedbackIsError = true
                    actionFeedbackMessage = res.exceptionOrNull()?.message ?: "Failed to refresh Firestore data."
                  }
                }
              },
              modifier = Modifier.testTag("admin_refresh_button")
            ) {
              Icon(Icons.Default.Refresh, contentDescription = "Refresh Admin Data")
            }
          }
        }
      )
    }
  ) { innerPadding ->
    if (!isVerifiedActiveAdmin) {
      Column(
        modifier = modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .padding(innerPadding)
          .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
      ) {
        Box(
          modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.errorContainer),
          contentAlignment = Alignment.Center
        ) {
          Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.size(36.dp)
          )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
          text = "Administrator Access Required",
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
          textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
          text = "The Registered Users directory, role management, and catalog approval queue are restricted to verified institutional administrators.\n\nCurrent user: ${currentUser?.fullName ?: "Unauthenticated User"} (${currentUser?.role?.label ?: "Unauthenticated"}).",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))
        OutlinedButton(
          onClick = onBackClick,
          shape = RoundedCornerShape(10.dp)
        ) {
          Text("Back to Home")
        }
      }
    } else {
      val studentTotal = allUsers.count { it.role == UserRole.STUDENT }
      val educatorTotal = allUsers.count { it.role == UserRole.TEACHER }
      val adminTotal = allUsers.count { it.role == UserRole.ADMIN }

      val density = LocalDensity.current
      var adminViewportHeightDp by remember { mutableStateOf(800.dp) }
      val isCompactViewport = adminViewportHeightDp < 540.dp

      Column(
        modifier = modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .padding(innerPadding)
          .onSizeChanged { size ->
            adminViewportHeightDp = with(density) { size.height.toDp() }
          }
      ) {
      // Cloud Firestore Status Banner
      Surface(
        color = TealPrimary.copy(alpha = 0.10f),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("admin_live_mode_banner")
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Icon(
            imageVector = Icons.Default.AdminPanelSettings,
            contentDescription = null,
            tint = TealPrimary,
            modifier = Modifier.size(16.dp)
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = if (com.example.data.FirebaseConfig.firestore != null) {
              "Live Cloud Firestore Admin Portal • nursing-library-79f9f"
            } else {
              "Admin Portal (Local Mode) • ${categories.size} INC Subjects"
            },
            style = MaterialTheme.typography.labelSmall,
            color = TealPrimary,
            fontWeight = FontWeight.Bold
          )
        }
      }

      if (maintenanceState.isEffectiveMaintenanceOn) {
        Surface(
          color = AmberAlert.copy(alpha = 0.16f),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("admin_active_maintenance_banner"),
          shape = RoundedCornerShape(8.dp),
          border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.5f))
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.Engineering,
              contentDescription = null,
              tint = AmberAlert,
              modifier = Modifier.size(16.dp)
            )
            Text(
              text = "Maintenance Mode is ACTIVE — Admin Portal remains accessible.",
              style = MaterialTheme.typography.labelSmall,
              color = AmberAlert,
              fontWeight = FontWeight.Bold
            )
          }
        }
      }

      // Live Action Feedback Banner (never truncates messages or collides with Dismiss)
      actionFeedbackMessage?.let { msg ->
        val feedbackColor = if (actionFeedbackIsError) RoseAlert else SageAccent
        Surface(
          color = feedbackColor.copy(alpha = 0.14f),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("admin_action_feedback_banner"),
          shape = RoundedCornerShape(10.dp),
          border = BorderStroke(1.dp, feedbackColor.copy(alpha = 0.45f))
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = if (actionFeedbackIsError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
              contentDescription = null,
              tint = feedbackColor,
              modifier = Modifier
                .padding(top = 12.dp)
                .size(18.dp)
            )
            Text(
              text = msg,
              style = MaterialTheme.typography.bodySmall,
              color = feedbackColor,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier
                .weight(1f)
                .padding(vertical = 10.dp)
                .testTag("admin_action_feedback_text")
            )
            IconButton(
              onClick = { actionFeedbackMessage = null },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("admin_action_feedback_dismiss")
            ) {
              Icon(
                Icons.Default.Close,
                contentDescription = "Dismiss",
                tint = feedbackColor,
                modifier = Modifier.size(18.dp)
              )
            }
          }
        }
      }

      // Automatic Push Notification Dispatch Status / Error Banner
      // Uses structured header + full-width wrapping message + dedicated action row to prevent
      // text/button overlap or truncation on compact widths and large font scales.
      lastAutoNotificationEvent?.let { notifEvent ->
        val accentColor = if (notifEvent.isError) RoseAlert else SageAccent
        Surface(
          color = accentColor.copy(alpha = 0.14f),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("admin_auto_notif_feedback_banner"),
          shape = RoundedCornerShape(10.dp),
          border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f))
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.Top,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = if (notifEvent.isError) Icons.Default.NotificationsOff else Icons.Default.NotificationsActive,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier
                  .padding(top = 13.dp)
                  .size(18.dp)
              )
              Text(
                text = if (notifEvent.isError) {
                  "Auto Push Notification Issue (${notifEvent.category.label})"
                } else {
                  "Auto Push Notification Dispatched (${notifEvent.category.label})"
                },
                style = MaterialTheme.typography.labelLarge,
                color = accentColor,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                  .weight(1f)
                  .padding(top = 12.dp)
                  .testTag("admin_auto_notif_title")
              )
              IconButton(
                onClick = { viewModel.clearLastAutoNotificationEvent() },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("admin_auto_notif_dismiss_btn")
              ) {
                Icon(
                  Icons.Default.Close,
                  contentDescription = "Dismiss notification status",
                  tint = accentColor,
                  modifier = Modifier.size(18.dp)
                )
              }
            }

            Text(
              text = notifEvent.message,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp)
                .testTag("admin_auto_notif_message")
            )

            if (notifEvent.isError && adminTab != 9) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(top = 4.dp, end = 8.dp),
                horizontalArrangement = Arrangement.End
              ) {
                OutlinedButton(
                  onClick = { adminTab = 9 },
                  border = BorderStroke(1.dp, accentColor.copy(alpha = 0.65f)),
                  colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor),
                  shape = RoundedCornerShape(8.dp),
                  contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_auto_notif_open_notifications_btn")
                ) {
                  Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = "Notifications",
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                  )
                }
              }
            }
          }
        }
      }

      // Dashboard Statistics KPI Strip (Reflects real Firestore counts; yields height on compact screens with active banners)
      if (!isCompactViewport || (actionFeedbackMessage == null && lastAutoNotificationEvent == null)) {
        LazyRow(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
          contentPadding = PaddingValues(horizontal = 16.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          item { AdminKpiCard("${allUsers.size}", "Total Users", Modifier.widthIn(min = 84.dp), MaterialTheme.colorScheme.onSurface) }
          item { AdminKpiCard("$studentTotal", "Students", Modifier.widthIn(min = 84.dp), TealPrimary) }
          item { AdminKpiCard("$educatorTotal", "Educators", Modifier.widthIn(min = 84.dp), MaterialTheme.colorScheme.secondary) }
          item { AdminKpiCard("$adminTotal", "Admins", Modifier.widthIn(min = 84.dp), MaterialTheme.colorScheme.tertiary) }
          item { AdminKpiCard("$pendingCount", "Pending", Modifier.widthIn(min = 84.dp), if (pendingCount > 0) AmberAlert else SageAccent) }
          item { AdminKpiCard("$approvedCount", "Approved", Modifier.widthIn(min = 84.dp), SageAccent) }
          item { AdminKpiCard("$rejectedCount", "Rejected", Modifier.widthIn(min = 84.dp), RoseAlert) }
          item { AdminKpiCard("${books.size}", "Books", Modifier.widthIn(min = 84.dp), TealPrimary) }
          item {
            AdminKpiCard(
              value = "${researchPapers.size}",
              label = "Research",
              modifier = Modifier.widthIn(min = 84.dp).testTag("admin_kpi_research"),
              valueColor = MaterialTheme.colorScheme.primary
            )
          }
          item {
            AdminKpiCard(
              value = "${userFeedback.size}",
              label = "Suggestions",
              modifier = Modifier.widthIn(min = 84.dp).testTag("admin_kpi_feedback"),
              valueColor = TealPrimary
            )
          }
          item {
            AdminKpiCard(
              value = "${syllabusEntries.size}",
              label = "Syllabus",
              modifier = Modifier.widthIn(min = 84.dp).testTag("admin_kpi_syllabus"),
              valueColor = MaterialTheme.colorScheme.secondary
            )
          }
          item {
            AdminKpiCard(
              value = "${previousYearPapers.size}",
              label = "PYQ Papers",
              modifier = Modifier.widthIn(min = 84.dp).testTag("admin_kpi_pyq"),
              valueColor = TealPrimary
            )
          }
          item {
            AdminKpiCard(
              value = "${clinicalSkillVideos.size}",
              label = "Clinical Videos",
              modifier = Modifier.widthIn(min = 96.dp).testTag("admin_kpi_clinical_skills"),
              valueColor = MaterialTheme.colorScheme.primary
            )
          }
          item {
            AdminKpiCard(
              value = "${competitiveBooks.size}",
              label = "Competitive",
              modifier = Modifier.widthIn(min = 96.dp).testTag("admin_kpi_competitive_books"),
              valueColor = AmberAlert
            )
          }
        }
      }

      // Admin Navigation Tabs (ScrollableTabRow prevents crowding/clipping across sections)
      ScrollableTabRow(
        selectedTabIndex = adminTab,
        edgePadding = 12.dp,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = TealPrimary,
        modifier = Modifier.testTag("admin_scrollable_tab_row")
      ) {
        listOf(
          Triple(0, "Manage Books", "admin_tab_catalog"),
          Triple(1, "Add Book", "admin_tab_add_book"),
          Triple(2, "Queue ($pendingCount)", "admin_tab_queue"),
          Triple(3, "Users (${allUsers.size})", "admin_tab_users"),
          Triple(4, "Research", "admin_tab_research"),
          Triple(5, "Suggestions ($openFeedbackCount)", "admin_tab_feedback"),
          Triple(6, "Syllabus", "admin_tab_syllabus"),
          Triple(7, "PYQ Papers", "admin_tab_pyq"),
          Triple(8, "App Update", "admin_tab_app_update"),
          Triple(
            9,
            if (autoNotificationFailures.isNotEmpty()) {
              "Notifications (${autoNotificationFailures.size})"
            } else {
              "Notifications"
            },
            "admin_tab_notifications"
          ),
          Triple(10, "Clinical Skills", "admin_tab_clinical_skills"),
          Triple(11, "Social Links", "admin_tab_social_media"),
          Triple(12, "Maintenance", "admin_tab_maintenance"),
          Triple(13, "Competitive Books", "admin_tab_competitive_books")
        ).forEach { (index, label, tag) ->
          val selected = adminTab == index
          Tab(
            selected = selected,
            onClick = { adminTab = index },
            selectedContentColor = TealPrimary,
            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag(tag),
            text = {
              Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false
              )
            }
          )
        }
      }

      if (adminTab == 0) {
        // Manage Books: View All Books, Add New Book, Edit Book, Delete Book, Manage Book Links
        Column(modifier = Modifier.fillMaxSize()) {
          val currentFontScale = LocalDensity.current.fontScale
          BoxWithConstraints(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 6.dp)
          ) {
            val stackSearchAndAdd = maxWidth < 360.dp || currentFontScale >= 1.4f
            if (stackSearchAndAdd) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                OutlinedTextField(
                  value = searchQuery,
                  onValueChange = { searchQuery = it },
                  placeholder = { Text("Search books or Drive links...", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                  leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                  modifier = Modifier.fillMaxWidth(),
                  shape = RoundedCornerShape(10.dp),
                  singleLine = true
                )
                Button(
                  onClick = { adminTab = 1 },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_quick_add_book_btn"),
                  shape = RoundedCornerShape(10.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                  Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Add Book", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                OutlinedTextField(
                  value = searchQuery,
                  onValueChange = { searchQuery = it },
                  placeholder = { Text("Search books or Drive links...", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                  leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                  modifier = Modifier.weight(1f),
                  shape = RoundedCornerShape(10.dp),
                  singleLine = true
                )
                Button(
                  onClick = { adminTab = 1 },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_quick_add_book_btn"),
                  shape = RoundedCornerShape(10.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                  Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Add Book", maxLines = 1, fontWeight = FontWeight.Bold)
                }
              }
            }
          }

          if (books.isNotEmpty()) {
            // Source filter chips for Manage Book Links
            LazyRow(
              contentPadding = PaddingValues(horizontal = 16.dp),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier.padding(bottom = 6.dp)
            ) {
              item {
                FilterChip(
                  selected = bookSourceFilter == null,
                  onClick = { bookSourceFilter = null },
                  label = { Text("All Books (${books.size})") },
                  modifier = Modifier.testTag("admin_books_filter_all")
                )
              }
              item {
                val gdriveCount = books.count { it.sourceType == BookSourceType.GOOGLE_DRIVE }
                FilterChip(
                  selected = bookSourceFilter == BookSourceType.GOOGLE_DRIVE,
                  onClick = {
                    bookSourceFilter = if (bookSourceFilter == BookSourceType.GOOGLE_DRIVE) null else BookSourceType.GOOGLE_DRIVE
                  },
                  label = { Text("Google Drive Links ($gdriveCount)") },
                  modifier = Modifier.testTag("admin_books_filter_gdrive")
                )
              }
            }
          }

          val filtered = books.filter { book ->
            val matchesSource = when (bookSourceFilter) {
              null -> true
              BookSourceType.GOOGLE_DRIVE -> book.sourceType == BookSourceType.GOOGLE_DRIVE
              BookSourceType.CATALOG -> book.sourceType == BookSourceType.CATALOG
            }
            val matchesQuery = searchQuery.isBlank() ||
              SubjectCategoryCatalog.bookMatchesSearchQuery(book, searchQuery) ||
              (book.driveFileId?.contains(searchQuery, ignoreCase = true) == true)
            matchesSource && matchesQuery
          }

          if (filtered.isEmpty()) {
            Box(
              modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .testTag("admin_empty_catalog_state"),
              contentAlignment = Alignment.Center
            ) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                  Icons.AutoMirrored.Filled.MenuBook,
                  contentDescription = null,
                  modifier = Modifier.size(36.dp),
                  tint = MaterialTheme.colorScheme.outline
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                  text = if (books.isEmpty()) "No books in Cloud Firestore catalog" else "No matching books found",
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                  text = if (books.isEmpty()) "Tap Add Book to add a Google Drive PDF book, or approve resources from the Review Queue." else "Try adjusting your search keywords or source filter.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  textAlign = TextAlign.Center
                )
              }
            }
          } else {
            LazyColumn(
              modifier = Modifier.fillMaxSize(),
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              items(filtered, key = { it.id }) { book ->
                Card(
                  modifier = Modifier.fillMaxWidth(),
                  shape = RoundedCornerShape(10.dp),
                  colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                  border = CardDefaults.outlinedCardBorder()
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                      ) {
                        Surface(
                          color = if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
                            TealPrimary.copy(alpha = 0.14f)
                          } else {
                            MaterialTheme.colorScheme.primaryContainer
                          },
                          shape = RoundedCornerShape(4.dp)
                        ) {
                          Text(
                            text = if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
                              "Google Drive PDF"
                            } else {
                              book.bookType.label
                            },
                            color = if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
                              TealPrimary
                            } else {
                              MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                          )
                        }

                        if (book.sourceType == BookSourceType.GOOGLE_DRIVE) {
                          val verifiedColor = when (book.verificationStatus) {
                            PdfVerificationStatus.PDF_VERIFIED -> SageAccent
                            PdfVerificationStatus.ACCESS_DENIED,
                            PdfVerificationStatus.LINK_NOT_FOUND,
                            PdfVerificationStatus.DOWNLOAD_RESTRICTED,
                            PdfVerificationStatus.INVALID_LINK,
                            PdfVerificationStatus.UNSUPPORTED_RESPONSE -> RoseAlert
                            PdfVerificationStatus.QUOTA_EXCEEDED,
                            PdfVerificationStatus.TEMPORARY_ERROR -> AmberAlert
                            else -> AmberAlert
                          }
                          Surface(
                            color = verifiedColor.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(4.dp)
                          ) {
                            Text(
                              text = book.verificationStatus.label,
                              color = verifiedColor,
                              style = MaterialTheme.typography.labelSmall,
                              fontWeight = FontWeight.SemiBold,
                              modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                          }
                        } else {
                          Surface(
                            color = if (book.origin == BookOrigin.INDIAN) SageAccent.copy(alpha = 0.12f) else SkyAccent.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(4.dp)
                          ) {
                            Text(
                              text = book.origin.label,
                              color = if (book.origin == BookOrigin.INDIAN) SageAccent else SkyAccent,
                              style = MaterialTheme.typography.labelSmall,
                              modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                          }
                        }
                      }

                      Spacer(modifier = Modifier.height(3.dp))

                      Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                      )
                      Text(
                        text = "${book.author} • ${book.language} • ${book.fileFormat}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                      Text(
                        text = "${book.categoryName} • Sem ${book.semesters.joinToString(", ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TealPrimary
                      )
                      if (!book.driveFileId.isNullOrBlank()) {
                        Text(
                          text = "Drive ID: ${book.driveFileId}",
                          style = MaterialTheme.typography.labelSmall,
                          color = MaterialTheme.colorScheme.outline,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis
                        )
                      }
                    }

                    IconButton(
                      onClick = { editingBook = book },
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("admin_edit_book_${book.id}")
                    ) {
                      Icon(Icons.Default.Edit, contentDescription = "Edit Book & Link", tint = TealPrimary)
                    }

                    IconButton(
                      onClick = {
                        pendingDeleteBook = book
                        deleteBookError = null
                      },
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("admin_delete_book_${book.id}")
                    ) {
                      Icon(Icons.Default.Delete, contentDescription = "Delete Book", tint = RoseAlert)
                    }
                  }
                }
              }
            }
          }
        }
      } else if (adminTab == 1) {
        // Add New Book Form (Google Drive Public Share Link + INC Curriculum Metadata)
        val selectedCategory = categories.find { it.id == newCategoryId } ?: categories.first()
        val parsedDrive = remember(newDriveLink) { GoogleDriveLinkHelper.parseGoogleDriveLink(newDriveLink) }
        val matchingLiveCheck = liveDriveCheckResult?.takeIf {
          parsedDrive.isValidFormat && it.driveFileId == parsedDrive.driveFileId
        }
        val effectiveVerificationStatus = when {
          newDriveLink.isBlank() -> PdfVerificationStatus.UNVERIFIED
          !parsedDrive.isValidFormat -> PdfVerificationStatus.INVALID_LINK
          isVerifyingDriveLink -> PdfVerificationStatus.ACCESSIBILITY_PENDING
          matchingLiveCheck != null -> matchingLiveCheck.status
          else -> PdfVerificationStatus.LINK_FORMAT_VALID
        }

        LazyColumn(
          modifier = Modifier
            .fillMaxSize()
            .testTag("admin_add_book_form_list"),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          item {
            Text(
              text = "Add New Book (Google Drive PDF)",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = "Paste a public Google Drive PDF share link from any Google Drive storage account. Students never need to sign in to Drive.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }

          // 1. Book Title (required) & Author Name
          item {
            OutlinedTextField(
              value = newTitle,
              onValueChange = { newTitle = it },
              label = { Text("Book Title *") },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_book_title_input"),
              singleLine = true
            )
          }

          item {
            OutlinedTextField(
              value = newAuthor,
              onValueChange = { newAuthor = it },
              label = { Text("Author Name") },
              placeholder = { Text("e.g., Potter & Perry / INC Nursing Faculty") },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_book_author_input"),
              singleLine = true
            )
          }

          // 2. Subject / INC Category Selection Dropdown (required)
          item {
            Text("Subject / INC Category *", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            ExposedDropdownMenuBox(
              expanded = categoryDropdownExpanded,
              onExpandedChange = { categoryDropdownExpanded = !categoryDropdownExpanded },
              modifier = Modifier.fillMaxWidth()
            ) {
              OutlinedTextField(
                value = "${selectedCategory.code} - ${selectedCategory.name}",
                onValueChange = {},
                readOnly = true,
                label = { Text("Select INC Subject") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryDropdownExpanded) },
                modifier = Modifier.menuAnchor().fillMaxWidth()
              )
              ExposedDropdownMenu(
                expanded = categoryDropdownExpanded,
                onDismissRequest = { categoryDropdownExpanded = false }
              ) {
                categories.forEach { cat ->
                  DropdownMenuItem(
                    text = {
                      Column {
                        Text("${cat.code} - ${cat.name}", fontWeight = FontWeight.Bold)
                        Text("Sem ${cat.semesters.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                      }
                    },
                    onClick = {
                      newCategoryId = cat.id
                      newSelectedSemesters = cat.semesters.toSet()
                      categoryDropdownExpanded = false
                    }
                  )
                }
              }
            }
          }

          // 3. Semesters 1 to 8 Multi-select
          item {
            Text("Assigned Semesters (1 to 8):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              for (sem in 1..8) {
                val isSelected = newSelectedSemesters.contains(sem)
                item {
                  FilterChip(
                    selected = isSelected,
                    onClick = {
                      newSelectedSemesters = if (isSelected) {
                        if (newSelectedSemesters.size > 1) newSelectedSemesters - sem else newSelectedSemesters
                      } else {
                        newSelectedSemesters + sem
                      }
                    },
                    label = { Text("Sem $sem") },
                    modifier = Modifier.testTag("admin_add_sem_chip_$sem")
                  )
                }
              }
            }
          }

          // 4. Google Drive Public Share Link (required) + Live Validation
          item {
            Card(
              shape = RoundedCornerShape(12.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Text(
                  text = "Google Drive Public Share Link *",
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                  value = newDriveLink,
                  onValueChange = {
                    newDriveLink = it
                    liveDriveCheckResult = null
                  },
                  label = { Text("Paste Google Drive PDF Link") },
                  placeholder = { Text("https://drive.google.com/file/d/FILE_ID/view?usp=sharing") },
                  isError = newDriveLink.isNotBlank() && !parsedDrive.isValidFormat,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_drive_link_input"),
                  singleLine = true
                )

                if (newDriveLink.isNotBlank()) {
                  val badgeColor = when (effectiveVerificationStatus) {
                    PdfVerificationStatus.PDF_VERIFIED -> SageAccent
                    PdfVerificationStatus.LINK_FORMAT_VALID,
                    PdfVerificationStatus.ACCESSIBILITY_PENDING,
                    PdfVerificationStatus.QUOTA_EXCEEDED,
                    PdfVerificationStatus.TEMPORARY_ERROR -> AmberAlert
                    else -> RoseAlert
                  }
                  Surface(
                    color = badgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("admin_drive_validation_status")
                  ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                      Text(
                        text = effectiveVerificationStatus.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor
                      )
                      Text(
                        text = matchingLiveCheck?.message ?: parsedDrive.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                      )
                      if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
                        Text(
                          text = "Extracted Drive File ID: ${parsedDrive.driveFileId}",
                          style = MaterialTheme.typography.labelSmall,
                          fontWeight = FontWeight.SemiBold,
                          color = TealPrimary,
                          modifier = Modifier.testTag("admin_drive_file_id_label")
                        )
                      }
                    }
                  }
                }

                OutlinedButton(
                  onClick = {
                    if (isVerifyingDriveLink) return@OutlinedButton
                    if (parsedDrive.isValidFormat) {
                      isVerifyingDriveLink = true
                      val urlToVerify = newDriveLink
                      coroutineScope.launch {
                        try {
                          val res = GoogleDriveLinkHelper.runSafeDriveVerification(urlToVerify) {
                            viewModel.verifyGoogleDriveLink(it)
                          }
                          liveDriveCheckResult = res
                        } catch (ce: CancellationException) {
                          throw ce
                        } catch (e: Exception) {
                          liveDriveCheckResult = com.example.data.DriveAccessibilityResult(
                            status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
                            message = "Verification failed: ${e.localizedMessage ?: "Unexpected error. Please retry."}",
                            driveFileId = parsedDrive.driveFileId,
                            normalizedShareUrl = parsedDrive.normalizedShareUrl,
                            directDownloadUrl = parsedDrive.directDownloadUrl,
                            classification = com.example.data.DriveResponseClassification.NETWORK_ERROR
                          )
                        } finally {
                          isVerifyingDriveLink = false
                        }
                      }
                    }
                  },
                  enabled = parsedDrive.isValidFormat && !isVerifyingDriveLink,
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_verify_drive_link_btn"),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  if (isVerifyingDriveLink) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Checking File Accessibility...")
                  } else {
                    Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Test & Verify PDF Accessibility")
                  }
                }
              }
            }
          }

          // 5. File Format (PDF) & Language (Optional)
          item {
            val formFontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
              if (maxWidth < 340.dp || formFontScale >= 1.4f) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  OutlinedTextField(
                    value = "PDF",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("File Format") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                  )
                  OutlinedTextField(
                    value = newLanguage,
                    onValueChange = { newLanguage = it },
                    label = { Text("Language (Optional)") },
                    placeholder = { Text("English") },
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("admin_book_language_input"),
                    singleLine = true
                  )
                }
              } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  OutlinedTextField(
                    value = "PDF",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("File Format") },
                    modifier = Modifier.weight(0.7f),
                    singleLine = true
                  )
                  OutlinedTextField(
                    value = newLanguage,
                    onValueChange = { newLanguage = it },
                    label = { Text("Language (Optional)") },
                    placeholder = { Text("English") },
                    modifier = Modifier
                      .weight(1.3f)
                      .testTag("admin_book_language_input"),
                    singleLine = true
                  )
                }
              }
            }
          }

          // 6. Book Description
          item {
            OutlinedTextField(
              value = newDescription,
              onValueChange = { newDescription = it },
              label = { Text("Book Description") },
              placeholder = { Text("Curriculum overview, chapters, and clinical scope...") },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_book_description_input"),
              minLines = 3
            )
          }

          // 7. Book Type, Origin & Optional Academic Metadata
          item {
            Column(
              modifier = Modifier.fillMaxWidth(),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Text("Book Type & Edition:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                BookType.values().forEach { bType ->
                  FilterChip(
                    selected = newBookType == bType,
                    onClick = { newBookType = bType },
                    label = { Text(bType.label) }
                  )
                }
                BookOrigin.values().forEach { bOrig ->
                  FilterChip(
                    selected = newOrigin == bOrig,
                    onClick = { newOrigin = bOrig },
                    label = { Text(bOrig.label) }
                  )
                }
              }
            }
          }

          item {
            val formFontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
              if (maxWidth < 340.dp || formFontScale >= 1.4f) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  OutlinedTextField(
                    value = newEdition,
                    onValueChange = { newEdition = it },
                    label = { Text("Edition") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                  )
                  OutlinedTextField(
                    value = newYear,
                    onValueChange = { newYear = it },
                    label = { Text("Year") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                  )
                }
              } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  OutlinedTextField(
                    value = newEdition,
                    onValueChange = { newEdition = it },
                    label = { Text("Edition") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                  )
                  OutlinedTextField(
                    value = newYear,
                    onValueChange = { newYear = it },
                    label = { Text("Year") },
                    modifier = Modifier.weight(0.7f),
                    singleLine = true
                  )
                }
              }
            }
          }

          item {
            val formFontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
              if (maxWidth < 340.dp || formFontScale >= 1.4f) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  OutlinedTextField(
                    value = newPublisher,
                    onValueChange = { newPublisher = it },
                    label = { Text("Publisher") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                  )
                  OutlinedTextField(
                    value = newPages,
                    onValueChange = { newPages = it },
                    label = { Text("Pages") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                  )
                }
              } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  OutlinedTextField(
                    value = newPublisher,
                    onValueChange = { newPublisher = it },
                    label = { Text("Publisher") },
                    modifier = Modifier.weight(1.2f),
                    singleLine = true
                  )
                  OutlinedTextField(
                    value = newPages,
                    onValueChange = { newPages = it },
                    label = { Text("Pages") },
                    modifier = Modifier.weight(0.7f),
                    singleLine = true
                  )
                }
              }
            }
          }

          item {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier
                .fillMaxWidth()
                .clickable { newIsRecommended = !newIsRecommended }
                .padding(vertical = 4.dp)
            ) {
              Checkbox(checked = newIsRecommended, onCheckedChange = { newIsRecommended = it })
              Spacer(modifier = Modifier.width(6.dp))
              Text("Flag as INC Recommended Textbook", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
          }

          item {
            Spacer(modifier = Modifier.height(6.dp))
            val canSave = newTitle.isNotBlank() && parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()
            Button(
              onClick = {
                if (canSave && !isSavingNewBook) {
                  val cat = categories.find { it.id == newCategoryId } ?: categories.first()
                  val now = System.currentTimeMillis()
                  val fileId = parsedDrive.driveFileId!!
                  val fileSizeLabel = matchingLiveCheck?.contentLengthBytes
                    ?.takeIf { it > 0L }
                    ?.let { com.example.data.BookDownloadManager.formatFileSize(it) }
                  val createdBook = Book(
                    id = "b_gdrive_${now}_${(100..999).random()}",
                    title = newTitle.trim(),
                    author = newAuthor.trim().ifBlank { "Nursing Faculty" },
                    edition = newEdition.trim().ifBlank { "Digital Edition" },
                    categoryId = cat.id,
                    categoryName = cat.name,
                    publisher = newPublisher.trim().ifBlank { "Nursing Library Hub" },
                    year = newYear.trim().ifBlank { "2025" },
                    pages = newPages.toIntOrNull() ?: 450,
                    isbn = newIsbn.trim().ifBlank { "GDRIVE-${fileId.take(8)}" },
                    description = newDescription.trim().ifBlank { "Nursing curriculum textbook aligned with Indian Nursing Council guidelines." },
                    bookType = newBookType,
                    origin = newOrigin,
                    semesters = newSelectedSemesters.toList().sorted(),
                    isRecommended = newIsRecommended,
                    isPdfReady = true,
                    isFeatured = true,
                    isRecentlyAdded = true,
                    readCount = 0,
                    badgeText = if (newIsRecommended) "INC Recommended" else "Google Drive PDF",
                    primaryColorHex = cat.colorHex,
                    secondaryColorHex = 0xFF004D40L,
                    pdfUrl = parsedDrive.directDownloadUrl,
                    sourceLabel = "Google Drive PDF",
                    fileSize = fileSizeLabel,
                    sourceType = BookSourceType.GOOGLE_DRIVE,
                    sourceUrl = parsedDrive.normalizedShareUrl,
                    driveFileId = fileId,
                    fileFormat = "PDF",
                    language = newLanguage.trim().ifBlank { "English" },
                    verificationStatus = effectiveVerificationStatus,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                    createdBy = currentUser?.id,
                    isActive = true
                  )
                  isSavingNewBook = true
                  coroutineScope.launch {
                    val saveResult = try {
                      viewModel.addBookSuspend(createdBook)
                    } finally {
                      isSavingNewBook = false
                    }
                    saveResult
                      .onSuccess { saved ->
                        showAddBookSuccessDialog = true
                        actionFeedbackMessage = "Book \"${saved.title}\" published to catalog."
                        actionFeedbackIsError = false
                        newTitle = ""
                        newAuthor = ""
                        newDescription = ""
                        newDriveLink = ""
                        newIsbn = ""
                        newLanguage = "English"
                        liveDriveCheckResult = null
                        adminTab = 0
                      }
                      .onFailure { err ->
                        actionFeedbackMessage = err.message ?: "Unable to add book."
                        actionFeedbackIsError = true
                      }
                  }
                }
              },
              enabled = canSave && !isSavingNewBook,
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_save_book_button"),
              shape = RoundedCornerShape(10.dp),
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
            ) {
              if (isSavingNewBook) {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  strokeWidth = 2.dp,
                  color = Color.White
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Publishing Book...", fontWeight = FontWeight.Bold)
              } else {
                Text("Save & Publish to INC Catalog", fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      } else if (adminTab == 2) {
        // Review Queue (Educator Submissions)
        val displayedQueueItems = pendingResources.filter { it.status == selectedQueueStatus }

        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("admin_queue_list"),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          item {
            Card(
              shape = RoundedCornerShape(12.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                  Box(
                    modifier = Modifier
                      .size(40.dp)
                      .clip(CircleShape)
                      .background(Color(0xFF0088CC).copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                  ) {
                    Icon(Icons.Default.Send, contentDescription = null, tint = Color(0xFF0088CC), modifier = Modifier.size(20.dp))
                  }
                  Spacer(modifier = Modifier.width(12.dp))
                  Column {
                    Text("Resource Approval Queue", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Educator Submissions", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                  }
                }
                IconButton(
                  onClick = {
                    coroutineScope.launch { viewModel.refreshAdminData() }
                  },
                  modifier = Modifier.testTag("queue_refresh_btn")
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = "Refresh Queue")
                }
              }
            }
          }

          // Status Filter Chips: Pending Approval shows ONLY PENDING resources
          item {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              FilterChip(
                selected = selectedQueueStatus == ResourceApprovalStatus.PENDING,
                onClick = { selectedQueueStatus = ResourceApprovalStatus.PENDING },
                label = { Text("Pending ($pendingCount)", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = AmberAlert,
                  selectedLabelColor = Color.White
                ),
                modifier = Modifier.testTag("queue_filter_pending")
              )
              FilterChip(
                selected = selectedQueueStatus == ResourceApprovalStatus.APPROVED,
                onClick = { selectedQueueStatus = ResourceApprovalStatus.APPROVED },
                label = { Text("Approved ($approvedCount)", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = SageAccent,
                  selectedLabelColor = Color.White
                ),
                modifier = Modifier.testTag("queue_filter_approved")
              )
              FilterChip(
                selected = selectedQueueStatus == ResourceApprovalStatus.REJECTED,
                onClick = { selectedQueueStatus = ResourceApprovalStatus.REJECTED },
                label = { Text("Rejected ($rejectedCount)", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = RoseAlert,
                  selectedLabelColor = Color.White
                ),
                modifier = Modifier.testTag("queue_filter_rejected")
              )
            }
          }

          pendingQueueError?.let { errorMsg ->
            item {
              Card(
                modifier = Modifier.fillMaxWidth().testTag("queue_error_card"),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = RoseAlert.copy(alpha = 0.10f)),
                border = BorderStroke(1.dp, RoseAlert.copy(alpha = 0.35f))
              ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  Text("Firestore Review Queue Error", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = RoseAlert)
                  Text(errorMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                  OutlinedButton(
                    onClick = { coroutineScope.launch { viewModel.refreshAdminData() } }
                  ) {
                    Text("Retry Loading Queue")
                  }
                }
              }
            }
          }

          if (isLoadingPendingQueue && displayedQueueItems.isEmpty()) {
            item {
              Box(
                modifier = Modifier.fillMaxWidth().padding(32.dp),
                contentAlignment = Alignment.Center
              ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                  CircularProgressIndicator(color = TealPrimary)
                  Spacer(modifier = Modifier.height(10.dp))
                  Text("Loading review queue from Cloud Firestore...", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
              }
            }
          } else if (displayedQueueItems.isEmpty()) {
            item {
              Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = CardDefaults.outlinedCardBorder()
              ) {
                Column(
                  modifier = Modifier.fillMaxWidth().padding(24.dp),
                  horizontalAlignment = Alignment.CenterHorizontally
                ) {
                  Icon(Icons.Default.DoneAll, contentDescription = null, tint = SageAccent, modifier = Modifier.size(36.dp))
                  Spacer(modifier = Modifier.height(8.dp))
                  Text(
                    text = when (selectedQueueStatus) {
                      ResourceApprovalStatus.PENDING -> "Pending Approval Queue is Empty"
                      ResourceApprovalStatus.APPROVED -> "No Approved Submissions Yet"
                      ResourceApprovalStatus.REJECTED -> "No Rejected Submissions"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                  )
                  Text(
                    text = when (selectedQueueStatus) {
                      ResourceApprovalStatus.PENDING -> "All community and educator submissions have been reviewed."
                      ResourceApprovalStatus.APPROVED -> "Approved resources appear here and in the INC Books catalog."
                      ResourceApprovalStatus.REJECTED -> "Rejected submissions are archived here and excluded from Pending Approval."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                  )
                }
              }
            }
          }

          items(displayedQueueItems, key = { it.id }) { pending ->
            Card(
              modifier = Modifier.fillMaxWidth().testTag("pending_card_${pending.id}"),
              shape = RoundedCornerShape(12.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Surface(
                    color = when (pending.status) {
                      ResourceApprovalStatus.PENDING -> AmberAlert.copy(alpha = 0.15f)
                      ResourceApprovalStatus.APPROVED -> SageAccent.copy(alpha = 0.15f)
                      ResourceApprovalStatus.REJECTED -> RoseAlert.copy(alpha = 0.15f)
                    },
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = pending.status.name,
                      color = when (pending.status) {
                        ResourceApprovalStatus.PENDING -> AmberAlert
                        ResourceApprovalStatus.APPROVED -> SageAccent
                        ResourceApprovalStatus.REJECTED -> RoseAlert
                      },
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                  Text(
                    text = "${pending.fileFormat} • ${pending.fileSize}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                  )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                  text = pending.title,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold
                )

                Text(
                  text = "Author: ${pending.author} • Target Subject: ${pending.suggestedCategory}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                  text = if (pending.assignedSemesters.isEmpty()) "Assigned Semesters: Unassigned (Select during approval)" else "Assigned Semesters: Sem ${pending.assignedSemesters.joinToString(", ")}",
                  style = MaterialTheme.typography.labelSmall,
                  color = if (pending.assignedSemesters.isEmpty()) RoseAlert else TealPrimary,
                  fontWeight = FontWeight.SemiBold
                )

                Text(
                  text = "Detected: ${pending.botDetectedDate} via ${pending.detectedFrom}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.outline
                )

                Spacer(modifier = Modifier.height(6.dp))

                Surface(
                  color = MaterialTheme.colorScheme.surfaceVariant,
                  shape = RoundedCornerShape(6.dp),
                  modifier = Modifier.fillMaxWidth()
                ) {
                  Text(
                    text = pending.extractedCaption.ifBlank { "No description provided." },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp)
                  )
                }

                if (pending.status == ResourceApprovalStatus.PENDING) {
                  Spacer(modifier = Modifier.height(10.dp))
                  BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    if (maxWidth < 320.dp) {
                      Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                      ) {
                        OutlinedButton(
                          onClick = {
                            reviewDialogError = null
                            rejectingPendingResource = pending
                            rejectionReason = "Rejected: Content not aligned with INC curriculum or duplicate"
                          },
                          modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("reject_btn_${pending.id}"),
                          shape = RoundedCornerShape(8.dp)
                        ) {
                          Icon(Icons.Default.Close, contentDescription = null, tint = RoseAlert, modifier = Modifier.size(16.dp))
                          Spacer(modifier = Modifier.width(4.dp))
                          Text("Reject", color = RoseAlert, maxLines = 1, textAlign = TextAlign.Center)
                        }

                        Button(
                          onClick = {
                            reviewDialogError = null
                            approvingPendingResource = pending
                            approvalTitle = pending.title
                            approvalAuthor = pending.author
                            val matched = SubjectCategoryCatalog.resolveCategory(
                              categories = categories,
                              suggestedName = pending.suggestedCategory
                            )
                            approvalCategoryId = matched?.id ?: categories.firstOrNull()?.id ?: "inc_found"
                            approvalSemesters = pending.assignedSemesters.toSet().ifEmpty { setOf(1) }
                            approvalNotes = "Approved & published to library catalog"
                          },
                          modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("approve_btn_${pending.id}"),
                          shape = RoundedCornerShape(8.dp),
                          colors = ButtonDefaults.buttonColors(containerColor = SageAccent)
                        ) {
                          Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                          Spacer(modifier = Modifier.width(4.dp))
                          Text("Approve & Publish", maxLines = 2, textAlign = TextAlign.Center)
                        }
                      }
                    } else {
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                      ) {
                        OutlinedButton(
                          onClick = {
                            reviewDialogError = null
                            rejectingPendingResource = pending
                            rejectionReason = "Rejected: Content not aligned with INC curriculum or duplicate"
                          },
                          modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("reject_btn_${pending.id}"),
                          shape = RoundedCornerShape(8.dp)
                        ) {
                          Icon(Icons.Default.Close, contentDescription = null, tint = RoseAlert, modifier = Modifier.size(16.dp))
                          Spacer(modifier = Modifier.width(4.dp))
                          Text("Reject", color = RoseAlert, maxLines = 1, textAlign = TextAlign.Center)
                        }

                        Button(
                          onClick = {
                            reviewDialogError = null
                            approvingPendingResource = pending
                            approvalTitle = pending.title
                            approvalAuthor = pending.author
                            val matched = SubjectCategoryCatalog.resolveCategory(
                              categories = categories,
                              suggestedName = pending.suggestedCategory
                            )
                            approvalCategoryId = matched?.id ?: categories.firstOrNull()?.id ?: "inc_found"
                            approvalSemesters = pending.assignedSemesters.toSet().ifEmpty { setOf(1) }
                            approvalNotes = "Approved & published to library catalog"
                          },
                          modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("approve_btn_${pending.id}"),
                          shape = RoundedCornerShape(8.dp),
                          colors = ButtonDefaults.buttonColors(containerColor = SageAccent)
                        ) {
                          Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                          Spacer(modifier = Modifier.width(4.dp))
                          Text("Approve & Publish", maxLines = 2, textAlign = TextAlign.Center)
                        }
                      }
                    }
                  }
                } else if (pending.reviewNotes != null) {
                  Spacer(modifier = Modifier.height(6.dp))
                  Text(
                    text = "Review Note: ${pending.reviewNotes}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (pending.status == ResourceApprovalStatus.REJECTED) RoseAlert else SageAccent,
                    fontWeight = FontWeight.Bold
                  )
                }
              }
            }
          }
        }
      } else if (adminTab == 4) {
        AdminResearchPapersSection(
          researchPapers = researchPapers,
          sampleResearchPapers = sampleResearchPapers,
          categories = categories,
          isLoading = isLoadingResearchPapers,
          errorMessage = researchPapersError,
          onRefresh = {
            coroutineScope.launch {
              val res = viewModel.refreshResearchPapers()
              if (res.isFailure) {
                actionFeedbackIsError = true
                actionFeedbackMessage = res.exceptionOrNull()?.message ?: "Failed to refresh research papers."
              }
            }
          },
          onSavePaper = { input -> viewModel.saveResearchPaperSuspend(input) },
          onSetStatus = { paperId, newStatus ->
            viewModel.setResearchPaperStatusSuspend(paperId, newStatus)
          },
          onDeletePaper = { paperId -> viewModel.deleteResearchPaperSuspend(paperId, context) },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          },
          onVerifyDriveLink = { url -> viewModel.verifyGoogleDriveLink(url) }
        )
      } else if (adminTab == 5) {
        val usersById = remember(allUsers) { allUsers.associateBy { it.id } }
        AdminFeedbackSection(
          feedbackList = userFeedback,
          isLoading = isLoadingUserFeedback,
          errorMessage = userFeedbackError,
          onRefresh = {
            coroutineScope.launch {
              val res = viewModel.refreshUserFeedback()
              if (res.isFailure) {
                actionFeedbackIsError = true
                actionFeedbackMessage = res.exceptionOrNull()?.message ?: "Failed to refresh suggestions."
              }
            }
          },
          onUpdateStatus = { feedbackId, newStatus, remarks ->
            viewModel.updateUserFeedbackStatusSuspend(feedbackId, newStatus, remarks)
          },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          },
          usersById = usersById,
          isVerifiedAdmin = isVerifiedActiveAdmin
        )
      } else if (adminTab == 6) {
        AdminSyllabusSection(
          syllabusEntries = syllabusEntries,
          isLoading = isLoadingSyllabus,
          errorMessage = syllabusError,
          onRefresh = {
            coroutineScope.launch {
              val res = viewModel.refreshSyllabus()
              if (res.isFailure) {
                actionFeedbackIsError = true
                actionFeedbackMessage = res.exceptionOrNull()?.message ?: "Failed to refresh syllabus."
              }
            }
          },
          onSaveEntry = { input -> viewModel.saveSyllabusEntrySuspend(input) },
          onSetStatus = { syllabusId, newStatus ->
            viewModel.setSyllabusStatusSuspend(syllabusId, newStatus)
          },
          onDeleteEntry = { syllabusId -> viewModel.deleteSyllabusEntrySuspend(syllabusId, context) },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          },
          categories = categories,
          onVerifyDriveLink = { url -> viewModel.verifyGoogleDriveLink(url) }
        )
      } else if (adminTab == 7) {
        AdminPyqPapersSection(
          papers = previousYearPapers,
          isLoading = isLoadingPreviousYearPapers,
          errorMessage = previousYearPapersError,
          isVerifiedAdmin = isVerifiedActiveAdmin,
          downloadStates = bookDownloadStates,
          onRefresh = {
            coroutineScope.launch {
              val res = viewModel.refreshPreviousYearPapers()
              if (res.isFailure) {
                actionFeedbackIsError = true
                actionFeedbackMessage = res.exceptionOrNull()?.message ?: "Failed to refresh previous year papers."
              }
            }
          },
          onSavePaper = { input -> viewModel.savePreviousYearPaperSuspend(input) },
          onSetStatus = { paperId, newStatus ->
            viewModel.setPreviousYearPaperStatusSuspend(paperId, newStatus)
          },
          onDeletePaper = { paperId -> viewModel.deletePreviousYearPaperSuspend(paperId, context) },
          onOpenPdf = onOpenPdf,
          onDownloadPdf = { paper ->
            viewModel.startBookDownload(context, paper.toReadableBook())
          },
          onCancelDownload = { paperId -> viewModel.cancelBookDownload(paperId) },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          },
          onVerifyDriveLink = { url ->
            onVerifyPyqDriveLink?.invoke(url) ?: viewModel.verifyGoogleDriveLink(url)
          }
        )
      } else if (adminTab == 8) {
        AdminAppUpdateSection(
          publishedConfig = publishedUpdateConfig,
          isLoading = isLoadingUpdateConfig,
          errorMessage = updateConfigError,
          isVerifiedAdmin = isVerifiedActiveAdmin,
          onRefresh = {
            coroutineScope.launch {
              val res = viewModel.refreshPublishedUpdateConfig()
              if (res.isFailure) {
                actionFeedbackIsError = true
                actionFeedbackMessage = res.exceptionOrNull()?.message ?: "Failed to refresh update metadata."
              }
            }
          },
          onPublishConfig = { cfg -> viewModel.publishAppUpdateConfig(cfg) },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          }
        )
      } else if (adminTab == 9) {
        AdminNotificationManagementSection(
          campaigns = notificationCampaigns,
          isLoading = isLoadingNotificationCampaigns,
          errorMessage = notificationCampaignsError,
          isVerifiedAdmin = isVerifiedActiveAdmin,
          onRefresh = { viewModel.refreshNotificationCampaigns(forceTokenRefresh = true) },
          onSendManualCampaign = { title, body, category, targetMode, audienceType, targetSemesters ->
            viewModel.createManualNotificationCampaignSuspend(
              title = title,
              body = body,
              category = category,
              targetMode = targetMode,
              audienceType = audienceType,
              targetSemesters = targetSemesters
            )
          },
          onSendManualCampaignWithUrl = { title, body, category, targetMode, audienceType, targetSemesters, actionUrl ->
            viewModel.createManualNotificationCampaignSuspend(
              title = title,
              body = body,
              category = category,
              targetMode = targetMode,
              audienceType = audienceType,
              targetSemesters = targetSemesters,
              actionUrl = actionUrl
            )
          },
          onRetryCampaign = { campaignId ->
            viewModel.retryNotificationCampaignSuspend(campaignId)
          },
          onDeleteCampaign = { campaignId, onProgress ->
            viewModel.deleteNotificationCampaignSuspend(campaignId, onProgress = onProgress)
          },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          },
          autoNotificationFailures = autoNotificationFailures,
          lastAutoNotificationEvent = lastAutoNotificationEvent,
          isRecoveringStranded = isRecoveringStrandedCampaigns,
          onRetryAutoNotificationIssue = { campaignId ->
            viewModel.retryAutoNotificationIssueSuspend(campaignId)
          },
          onRecoverStrandedCampaigns = {
            viewModel.recoverStrandedQueuedCampaignsSuspend(includeFailedAutomatic = true)
          },
          onDismissAutoFailure = { campaignId ->
            viewModel.dismissAutoNotificationFailure(campaignId)
          }
        )
      } else if (adminTab == 10) {
        AdminClinicalSkillsSection(
          viewModel = viewModel,
          onActionMessage = { message ->
            actionFeedbackIsError = isAdminErrorFeedbackMessage(message)
            actionFeedbackMessage = message
          },
          onVerifyVideoLink = { url ->
            onVerifyClinicalVideoLink?.invoke(url) ?: viewModel.verifyGoogleDriveVideoLink(url)
          }
        )
      } else if (adminTab == 11) {
        AdminSocialMediaSection(
          config = socialMediaConfig,
          isLoading = isLoadingSocialMediaConfig,
          errorMessage = socialMediaConfigError,
          isVerifiedAdmin = isVerifiedActiveAdmin,
          onRefresh = {
            coroutineScope.launch {
              val res = viewModel.refreshSocialMediaConfig()
              if (res.isFailure) {
                actionFeedbackIsError = true
                actionFeedbackMessage = res.exceptionOrNull()?.message ?: "Failed to refresh social media links."
              }
            }
          },
          onSavePlatform = { platform, url, enabled ->
            viewModel.saveSocialMediaPlatform(platform, url, enabled)
          },
          onRemovePlatform = { platform ->
            viewModel.removeSocialMediaPlatform(platform)
          },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          }
        )
      } else if (adminTab == 12) {
        AdminMaintenanceSection(
          maintenanceState = maintenanceState,
          isVerifiedAdmin = isVerifiedActiveAdmin,
          onRefresh = {
            coroutineScope.launch {
              val updated = viewModel.refreshMaintenanceStatus()
              if (updated.isNetworkError) {
                actionFeedbackIsError = true
                actionFeedbackMessage = updated.lastErrorMessage ?: "Unable to refresh Maintenance Mode status."
              }
            }
          },
          onSaveConfig = { cfg ->
            viewModel.saveMaintenanceConfig(cfg)
          },
          onFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          }
        )
      } else if (adminTab == 13) {
        AdminCompetitiveBooksSection(
          viewModel = viewModel,
          onOpenPdf = onOpenPdf,
          onActionMessage = { message ->
            actionFeedbackIsError = isAdminErrorFeedbackMessage(message)
            actionFeedbackMessage = message
          },
          onActionFeedback = { message, isError ->
            actionFeedbackIsError = isError
            actionFeedbackMessage = message
          },
          onVerifyDriveLink = { url ->
            onVerifyCompetitiveDriveLink?.invoke(url) ?: viewModel.verifyGoogleDriveLink(url)
          }
        )
      } else {
        // Tab 3: Dedicated Registered Users Section (Single LazyColumn so user list is always scrollable & visible)
        val studentCount = allUsers.count { it.role == UserRole.STUDENT }
        val teacherCount = allUsers.count { it.role == UserRole.TEACHER }
        val adminCount = allUsers.count { it.role == UserRole.ADMIN }
        val activeCount = allUsers.count { it.isActive }
        val inactiveCount = allUsers.count { !it.isActive }

        val roleFilteredUsers = if (selectedRoleFilter != null) {
          allUsers.filter { it.role == selectedRoleFilter }
        } else {
          allUsers
        }

        val statusFilteredUsers = if (selectedActiveFilter != null) {
          roleFilteredUsers.filter { it.isActive == selectedActiveFilter }
        } else {
          roleFilteredUsers
        }

        val searchFilteredUsers = statusFilteredUsers.filter {
          userSearchQuery.isBlank() ||
            it.fullName.contains(userSearchQuery, ignoreCase = true) ||
            it.email.contains(userSearchQuery, ignoreCase = true) ||
            it.institution.contains(userSearchQuery, ignoreCase = true) ||
            it.course.contains(userSearchQuery, ignoreCase = true) ||
            it.role.label.contains(userSearchQuery, ignoreCase = true)
        }

        val sortedUsers = when (userSortOption) {
          0 -> searchFilteredUsers.sortedByDescending { it.registeredAtMillis }
          1 -> searchFilteredUsers.sortedBy { it.registeredAtMillis }
          else -> searchFilteredUsers.sortedBy { it.fullName.lowercase() }
        }

        val usersPageSize = 20
        val totalUserPages = if (sortedUsers.isEmpty()) 1 else ((sortedUsers.size - 1) / usersPageSize) + 1
        LaunchedEffect(userSearchQuery, selectedRoleFilter, selectedActiveFilter, userSortOption) {
          usersPage = 0
        }
        val safeUsersPage = usersPage.coerceIn(0, (totalUserPages - 1).coerceAtLeast(0))
        val pageStartIndex = safeUsersPage * usersPageSize
        val pageEndIndex = (pageStartIndex + usersPageSize).coerceAtMost(sortedUsers.size)
        val pagedUsers = if (sortedUsers.isEmpty()) emptyList() else sortedUsers.subList(pageStartIndex, pageEndIndex)
        val isUserAdminBackendConfigured = viewModel.isUserAdminBackendConfigured

        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("admin_users_list"),
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          // Automatic Email Notification Status Card
          item {
            Card(
              modifier = Modifier.fillMaxWidth(),
              shape = RoundedCornerShape(12.dp),
              colors = CardDefaults.cardColors(containerColor = TealPrimary.copy(alpha = 0.08f)),
              border = BorderStroke(1.dp, TealPrimary.copy(alpha = 0.25f))
            ) {
              FlowRow(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Row(
                  modifier = Modifier.weight(1f, fill = false),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Box(
                    modifier = Modifier
                      .size(36.dp)
                      .clip(CircleShape)
                      .background(TealPrimary),
                    contentAlignment = Alignment.Center
                  ) {
                    Icon(Icons.Default.Email, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                  }
                  Column {
                    Text(
                      text = "Admin Email Alerts Active",
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.Bold,
                      color = NavyDarkText
                    )
                    Text(
                      text = "Recipient: indobond345@gmail.com (${adminNotifications.size} logs)",
                      style = MaterialTheme.typography.bodySmall,
                      color = TealPrimary,
                      fontWeight = FontWeight.SemiBold
                    )
                  }
                }

                Button(
                  onClick = { showEmailNotificationsDialog = true },
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                  modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("view_email_logs_btn")
                ) {
                  Text("View Alerts", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
              }
            }
          }

          // Search Registered Users + Refresh
          item {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              OutlinedTextField(
                value = userSearchQuery,
                onValueChange = { userSearchQuery = it },
                placeholder = { Text("Search by name or email...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                  if (userSearchQuery.isNotBlank()) {
                    IconButton(onClick = { userSearchQuery = "" }) {
                      Icon(Icons.Default.Clear, contentDescription = "Clear search")
                    }
                  }
                },
                modifier = Modifier.weight(1f).testTag("user_search_input"),
                shape = RoundedCornerShape(10.dp),
                singleLine = true
              )
              FilledTonalIconButton(
                onClick = { coroutineScope.launch { viewModel.refreshAdminData() } },
                enabled = !isLoadingAdminUsers,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).testTag("refresh_users_btn")
              ) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh users")
              }
            }
          }

          // Registered Users Stats Summary
          item {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Surface(
                modifier = Modifier.weight(1f),
                color = NavySecondary.copy(alpha = 0.08f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, NavySecondary.copy(alpha = 0.15f))
              ) {
                Column(modifier = Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                  Text("${allUsers.size}", fontWeight = FontWeight.Bold, color = NavySecondary, fontSize = 16.sp)
                  Text("Total", style = MaterialTheme.typography.labelSmall, color = NavyDarkText)
                }
              }

              Surface(
                modifier = Modifier.weight(1f),
                color = TealPrimary.copy(alpha = 0.1f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, TealPrimary.copy(alpha = 0.2f))
              ) {
                Column(modifier = Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                  Text("$studentCount", fontWeight = FontWeight.Bold, color = TealPrimary, fontSize = 16.sp)
                  Text("Students", style = MaterialTheme.typography.labelSmall, color = NavyDarkText)
                }
              }

              Surface(
                modifier = Modifier.weight(1f),
                color = Color(0xFF1565C0).copy(alpha = 0.1f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFF1565C0).copy(alpha = 0.2f))
              ) {
                Column(modifier = Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                  Text("$teacherCount", fontWeight = FontWeight.Bold, color = Color(0xFF1565C0), fontSize = 16.sp)
                  Text("Educators", style = MaterialTheme.typography.labelSmall, color = NavyDarkText)
                }
              }

              Surface(
                modifier = Modifier.weight(1f),
                color = Color(0xFF880E4F).copy(alpha = 0.1f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFF880E4F).copy(alpha = 0.2f))
              ) {
                Column(modifier = Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                  Text("$adminCount", fontWeight = FontWeight.Bold, color = Color(0xFF880E4F), fontSize = 16.sp)
                  Text("Admins", style = MaterialTheme.typography.labelSmall, color = NavyDarkText)
                }
              }
            }
          }

          // Filter by Role Chips
          item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                text = "Filter by Role:",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = SlateMutedText
              )
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                FilterChip(
                  selected = selectedRoleFilter == null,
                  onClick = { selectedRoleFilter = null },
                  label = { Text("All (${allUsers.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = NavySecondary,
                    selectedLabelColor = Color.White
                  ),
                  modifier = Modifier.testTag("filter_role_all")
                )
                FilterChip(
                  selected = selectedRoleFilter == UserRole.STUDENT,
                  onClick = { selectedRoleFilter = if (selectedRoleFilter == UserRole.STUDENT) null else UserRole.STUDENT },
                  label = { Text("Students ($studentCount)", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = TealPrimary,
                    selectedLabelColor = Color.White
                  ),
                  modifier = Modifier.testTag("filter_role_students")
                )
                FilterChip(
                  selected = selectedRoleFilter == UserRole.TEACHER,
                  onClick = { selectedRoleFilter = if (selectedRoleFilter == UserRole.TEACHER) null else UserRole.TEACHER },
                  label = { Text("Educators ($teacherCount)", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color(0xFF1565C0),
                    selectedLabelColor = Color.White
                  ),
                  modifier = Modifier.testTag("filter_role_teachers")
                )
                FilterChip(
                  selected = selectedRoleFilter == UserRole.ADMIN,
                  onClick = { selectedRoleFilter = if (selectedRoleFilter == UserRole.ADMIN) null else UserRole.ADMIN },
                  label = { Text("Admins ($adminCount)", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color(0xFF880E4F),
                    selectedLabelColor = Color.White
                  ),
                  modifier = Modifier.testTag("filter_role_admins")
                )
              }

              // Filter by Active / Inactive & Sort
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                FilterChip(
                  selected = selectedActiveFilter == null,
                  onClick = { selectedActiveFilter = null },
                  label = { Text("All Status", fontSize = 11.sp) },
                  modifier = Modifier.testTag("filter_status_all")
                )
                FilterChip(
                  selected = selectedActiveFilter == true,
                  onClick = { selectedActiveFilter = if (selectedActiveFilter == true) null else true },
                  label = { Text("Active ($activeCount)", fontSize = 11.sp) },
                  modifier = Modifier.testTag("filter_status_active")
                )
                FilterChip(
                  selected = selectedActiveFilter == false,
                  onClick = { selectedActiveFilter = if (selectedActiveFilter == false) null else false },
                  label = { Text("Disabled ($inactiveCount)", fontSize = 11.sp) },
                  modifier = Modifier.testTag("filter_status_inactive")
                )
                FilterChip(
                  selected = userSortOption == 0,
                  onClick = { userSortOption = 0 },
                  label = { Text("Newest", fontSize = 11.sp) },
                  modifier = Modifier.testTag("sort_newest")
                )
                FilterChip(
                  selected = userSortOption == 1,
                  onClick = { userSortOption = 1 },
                  label = { Text("Oldest", fontSize = 11.sp) },
                  modifier = Modifier.testTag("sort_oldest")
                )
                FilterChip(
                  selected = userSortOption == 2,
                  onClick = { userSortOption = 2 },
                  label = { Text("Name A-Z", fontSize = 11.sp) },
                  modifier = Modifier.testTag("sort_name")
                )
              }
            }
          }

          // Firestore Permission / Network Error Banner
          adminUsersError?.let { errorMsg ->
            item {
              Card(
                modifier = Modifier.fillMaxWidth().testTag("users_error_card"),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = RoseAlert.copy(alpha = 0.10f)),
                border = BorderStroke(1.dp, RoseAlert.copy(alpha = 0.35f))
              ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = RoseAlert, modifier = Modifier.size(18.dp))
                    Text("Firestore Users Query Error", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = RoseAlert)
                  }
                  Text(errorMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                  OutlinedButton(
                    onClick = { coroutineScope.launch { viewModel.refreshAdminData() } }
                  ) {
                    Text("Retry Loading Users")
                  }
                }
              }
            }
          }

          if (isLoadingAdminUsers && sortedUsers.isEmpty()) {
            item {
              Box(
                modifier = Modifier.fillMaxWidth().padding(32.dp),
                contentAlignment = Alignment.Center
              ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                  CircularProgressIndicator(color = TealPrimary)
                  Spacer(modifier = Modifier.height(10.dp))
                  Text("Loading registered users from Cloud Firestore...", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
              }
            }
          } else if (sortedUsers.isEmpty()) {
            item {
              Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = CardDefaults.outlinedCardBorder()
              ) {
                Column(
                  modifier = Modifier.fillMaxWidth().padding(24.dp),
                  horizontalAlignment = Alignment.CenterHorizontally
                ) {
                  Icon(Icons.Default.Group, contentDescription = null, tint = SlateMutedText, modifier = Modifier.size(32.dp))
                  Spacer(modifier = Modifier.height(8.dp))
                  Text(
                    text = if (allUsers.isEmpty()) {
                      "No registered user profiles loaded from Firestore."
                    } else {
                      "No registered users match your search and filter criteria."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = SlateMutedText,
                    textAlign = TextAlign.Center
                  )
                }
              }
            }
          } else {
            items(pagedUsers, key = { it.id }) { u ->
              val isSelfUser = currentUser?.id == u.id
              val isProtectedAdmin = u.role == UserRole.ADMIN
              Card(
                modifier = Modifier.fillMaxWidth().testTag("user_card_${u.id}"),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(2.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
              ) {
                Column(modifier = Modifier.padding(14.dp)) {
                  // Top row: Avatar, Name, Email, Course, Semester, Institution, Role badge, Status badge
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                  ) {
                    Row(
                      modifier = Modifier.weight(1f),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                      Box(
                        modifier = Modifier
                          .size(44.dp)
                          .clip(CircleShape)
                          .background(Color(u.role.badgeColorHex).copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                      ) {
                        Text(
                          text = u.fullName.ifBlank { u.email }.take(1).uppercase(),
                          fontWeight = FontWeight.Bold,
                          color = Color(u.role.badgeColorHex),
                          fontSize = 18.sp
                        )
                      }

                      Column(modifier = Modifier.weight(1f)) {
                        Text(
                          text = u.fullName.ifBlank { "Unnamed User" },
                          style = MaterialTheme.typography.titleMedium,
                          fontWeight = FontWeight.Bold,
                          color = NavyDarkText
                        )
                        Text(
                          text = u.email,
                          style = MaterialTheme.typography.bodySmall,
                          color = SlateMutedText
                        )
                        Text(
                          text = "${u.course} • Sem/Year ${u.semesterOrYear}",
                          style = MaterialTheme.typography.labelSmall,
                          color = TealPrimary,
                          maxLines = 2,
                          overflow = TextOverflow.Ellipsis
                        )
                        Text(
                          text = u.institution,
                          style = MaterialTheme.typography.labelSmall,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                          maxLines = 2,
                          overflow = TextOverflow.Ellipsis
                        )
                      }
                    }

                    Column(horizontalAlignment = Alignment.End) {
                      Surface(
                        color = Color(u.role.badgeColorHex),
                        shape = RoundedCornerShape(4.dp)
                      ) {
                        Text(
                          text = u.role.label,
                          color = Color.White,
                          fontSize = 10.sp,
                          fontWeight = FontWeight.Bold,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                      }
                      Spacer(modifier = Modifier.height(4.dp))
                      Surface(
                        color = if (u.isActive) SageAccent.copy(alpha = 0.15f) else RoseAlert.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(4.dp)
                      ) {
                        Text(
                          text = if (u.isActive) "Active" else "Disabled",
                          fontSize = 10.sp,
                          fontWeight = FontWeight.Bold,
                          color = if (u.isActive) SageAccent else RoseAlert,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                      if (isSelfUser || isProtectedAdmin) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                          color = AmberAlert.copy(alpha = 0.14f),
                          shape = RoundedCornerShape(4.dp)
                        ) {
                          Text(
                            text = if (isSelfUser) "Your Account" else "Protected",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = AmberAlert,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                          )
                        }
                      }
                    }
                  }

                  Spacer(modifier = Modifier.height(10.dp))

                  // Registration Date & Time Row
                  Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                      verticalAlignment = Alignment.CenterVertically
                    ) {
                      Icon(
                        imageVector = Icons.Default.CalendarToday,
                        contentDescription = null,
                        tint = NavySecondary,
                        modifier = Modifier.size(14.dp)
                      )
                      Spacer(modifier = Modifier.width(6.dp))
                      Text(
                        text = "Registered: ${u.registrationDateTime.ifBlank { u.joinedDate.ifBlank { "Recorded in Firestore" } }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = NavyDarkText,
                        fontWeight = FontWeight.SemiBold
                      )
                    }
                  }

                  Spacer(modifier = Modifier.height(10.dp))

                  // Action buttons: View Details, Disable/Enable, Manage Role, Permanent Delete
                  FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                  ) {
                    OutlinedButton(
                      onClick = { viewingUserDetails = u },
                      shape = RoundedCornerShape(8.dp),
                      contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                      modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("view_user_details_${u.id}")
                    ) {
                      Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(16.dp))
                      Spacer(modifier = Modifier.width(4.dp))
                      Text("Details", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }

                    val isTogglingThis = togglingStatusUserId == u.id
                    val canToggleStatus = !isSelfUser && !isProtectedAdmin
                    OutlinedButton(
                      enabled = !isTogglingThis && canToggleStatus,
                      onClick = {
                        statusDialogError = null
                        pendingStatusUser = u to !u.isActive
                      },
                      shape = RoundedCornerShape(8.dp),
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                      modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("toggle_active_${u.id}")
                    ) {
                      if (isTogglingThis) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                      } else {
                        Icon(
                          imageVector = if (u.isActive) Icons.Default.Block else Icons.Default.CheckCircle,
                          contentDescription = null,
                          tint = if (!canToggleStatus) {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                          } else if (u.isActive) {
                            RoseAlert
                          } else {
                            SageAccent
                          },
                          modifier = Modifier.size(16.dp)
                        )
                      }
                      Spacer(modifier = Modifier.width(4.dp))
                      Text(
                        text = if (u.isActive) "Disable" else "Enable",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (!canToggleStatus) {
                          MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        } else if (u.isActive) {
                          RoseAlert
                        } else {
                          SageAccent
                        },
                        fontWeight = FontWeight.Bold
                      )
                    }

                    Button(
                      onClick = {
                        roleEditUser = u
                        selectedNewRole = u.role
                        roleDialogError = null
                        showRoleDialog = true
                      },
                      shape = RoundedCornerShape(8.dp),
                      colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                      modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("change_role_btn_${u.id}")
                    ) {
                      Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                      Spacer(modifier = Modifier.width(4.dp))
                      Text("Manage Role", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }

                    if (!isSelfUser && !isProtectedAdmin) {
                      IconButton(
                        onClick = {
                          deleteUserDialogError = null
                          pendingDeleteUser = u
                        },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).testTag("delete_user_btn_${u.id}")
                      ) {
                        Icon(
                          imageVector = Icons.Default.DeleteForever,
                          contentDescription = "Delete account permanently",
                          tint = RoseAlert
                        )
                      }
                    }
                  }
                }
              }
            }

            if (sortedUsers.size > usersPageSize) {
              item {
                Surface(
                  modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("users_pagination_bar"),
                  shape = RoundedCornerShape(10.dp),
                  color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                  ) {
                    TextButton(
                      enabled = safeUsersPage > 0,
                      onClick = { usersPage = (safeUsersPage - 1).coerceAtLeast(0) },
                      modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("users_prev_page_btn")
                    ) {
                      Text("Previous")
                    }
                    Text(
                      text = "Showing ${pageStartIndex + 1}–$pageEndIndex of ${sortedUsers.size} • Page ${safeUsersPage + 1}/$totalUserPages",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.SemiBold,
                      color = MaterialTheme.colorScheme.onSurface
                    )
                    TextButton(
                      enabled = safeUsersPage < totalUserPages - 1,
                      onClick = { usersPage = (safeUsersPage + 1).coerceAtMost(totalUserPages - 1) },
                      modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("users_next_page_btn")
                    ) {
                      Text("Next")
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

  // Edit Book & Manage Book Links Dialog
  pendingDeleteBook?.let { target ->
    AlertDialog(
      onDismissRequest = {
        if (!isDeletingBook) {
          pendingDeleteBook = null
          deleteBookError = null
        }
      },
      modifier = Modifier.testTag("admin_confirm_delete_book_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.DeleteForever,
          contentDescription = null,
          tint = RoseAlert
        )
      },
      title = { Text("Delete Book?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            "Permanently delete \"${target.title}\" by ${target.author} from the library catalog? This removes the Firestore record (your file in Google Drive is unaffected)."
          )
          if (isDeletingBook) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.testTag("admin_delete_book_progress")
            ) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
              Text(
                text = "Deleting from Cloud Firestore and verifying removal…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
          if (!deleteBookError.isNullOrBlank()) {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth().testTag("admin_delete_book_error")
            ) {
              Text(
                text = deleteBookError.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(10.dp)
              )
            }
          }
        }
      },
      confirmButton = {
        Button(
          enabled = !isDeletingBook,
          onClick = {
            val targetId = target.id
            val targetTitle = target.title
            isDeletingBook = true
            deleteBookError = null
            coroutineScope.launch {
              viewModel.deleteBookSuspend(targetId, context).fold(
                onSuccess = {
                  isDeletingBook = false
                  deleteBookError = null
                  pendingDeleteBook = null
                  actionFeedbackIsError = false
                  actionFeedbackMessage = "Deleted \"$targetTitle\" from the library catalog."
                },
                onFailure = { err ->
                  isDeletingBook = false
                  val msg = err.message ?: "Unable to delete book. Please tap Retry."
                  deleteBookError = msg
                  actionFeedbackIsError = true
                  actionFeedbackMessage = msg
                }
              )
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_confirm_delete_book_btn")
        ) {
          if (isDeletingBook) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onError
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Deleting…")
          } else {
            Text(if (deleteBookError != null) "Retry Delete" else "Delete Permanently")
          }
        }
      },
      dismissButton = {
        TextButton(
          enabled = !isDeletingBook,
          onClick = {
            pendingDeleteBook = null
            deleteBookError = null
          },
          modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
          Text("Cancel")
        }
      }
    )
  }

  editingBook?.let { b ->
    var editTitle by remember(b.id) { mutableStateOf(b.title) }
    var editAuthor by remember(b.id) { mutableStateOf(b.author) }
    var editCategoryId by remember(b.id) {
      mutableStateOf(
        SubjectCategoryCatalog.resolveCategory(categories, b.categoryId, b.categoryName)?.id ?: b.categoryId
      )
    }
    var editCategoryExpanded by remember(b.id) { mutableStateOf(false) }
    var editSemesters by remember(b.id) { mutableStateOf(b.semesters.toSet().ifEmpty { setOf(1) }) }
    var editEdition by remember(b.id) { mutableStateOf(b.edition) }
    var editPublisher by remember(b.id) { mutableStateOf(b.publisher) }
    var editIsbn by remember(b.id) { mutableStateOf(b.isbn) }
    var editLanguage by remember(b.id) { mutableStateOf(b.language) }
    var editBookType by remember(b.id) { mutableStateOf(b.bookType) }
    var editOrigin by remember(b.id) { mutableStateOf(b.origin) }
    var editIsRecommended by remember(b.id) { mutableStateOf(b.isRecommended) }
    var editDesc by remember(b.id) { mutableStateOf(b.description) }
    var editDriveLink by remember(b.id) {
      mutableStateOf(
        b.sourceUrl ?: b.driveFileId?.let { GoogleDriveLinkHelper.buildNormalizedShareUrl(it) } ?: ""
      )
    }
    var isVerifyingEditLink by remember(b.id) { mutableStateOf(false) }
    var isSavingBookEdit by remember(b.id) { mutableStateOf(false) }
    var editDriveCheck by remember(b.id) { mutableStateOf<DriveAccessibilityResult?>(null) }

    val editParsedDrive = remember(editDriveLink) {
      if (editDriveLink.isBlank()) null else GoogleDriveLinkHelper.parseGoogleDriveLink(editDriveLink)
    }
    val selectedEditCat = SubjectCategoryCatalog.resolveCategory(categories, editCategoryId, b.categoryName)
      ?: categories.firstOrNull()

    Dialog(onDismissRequest = { if (!isSavingBookEdit) editingBook = null }) {
      Card(
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
      ) {
        LazyColumn(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          item {
            Text("Edit Book & Manage Links", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
          }

          item {
            OutlinedTextField(
              value = editTitle,
              onValueChange = { editTitle = it },
              label = { Text("Book Title *") },
              modifier = Modifier.fillMaxWidth()
            )
          }

          item {
            OutlinedTextField(
              value = editAuthor,
              onValueChange = { editAuthor = it },
              label = { Text("Author") },
              modifier = Modifier.fillMaxWidth()
            )
          }

          if (selectedEditCat != null) {
            item {
              ExposedDropdownMenuBox(
                expanded = editCategoryExpanded,
                onExpandedChange = { editCategoryExpanded = !editCategoryExpanded },
                modifier = Modifier.fillMaxWidth()
              ) {
                OutlinedTextField(
                  value = "${selectedEditCat.code} - ${selectedEditCat.name}",
                  onValueChange = {},
                  readOnly = true,
                  label = { Text("Subject / Category") },
                  trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = editCategoryExpanded) },
                  modifier = Modifier.menuAnchor().fillMaxWidth()
                )
                ExposedDropdownMenu(
                  expanded = editCategoryExpanded,
                  onDismissRequest = { editCategoryExpanded = false }
                ) {
                  categories.forEach { cat ->
                    DropdownMenuItem(
                      text = { Text("${cat.code} - ${cat.name}") },
                      onClick = {
                        editCategoryId = cat.id
                        editCategoryExpanded = false
                      }
                    )
                  }
                }
              }
            }
          }

          item {
            Text("Assigned Semesters:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              for (sem in 1..8) {
                val isSelected = editSemesters.contains(sem)
                item {
                  FilterChip(
                    selected = isSelected,
                    onClick = {
                      editSemesters = if (isSelected) {
                        if (editSemesters.size > 1) editSemesters - sem else editSemesters
                      } else {
                        editSemesters + sem
                      }
                    },
                    label = { Text("Sem $sem") }
                  )
                }
              }
            }
          }

          // Manage Google Drive PDF Link
          run {
            item {
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                  value = editDriveLink,
                  onValueChange = {
                    editDriveLink = it
                    editDriveCheck = null
                  },
                  label = { Text("Google Drive Public Share Link") },
                  isError = editParsedDrive != null && !editParsedDrive.isValidFormat,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_edit_drive_link_input"),
                  singleLine = true
                )
                if (editParsedDrive != null) {
                  val statusToDisplay = editDriveCheck?.takeIf { it.driveFileId == editParsedDrive.driveFileId }?.status
                    ?: editParsedDrive.status
                  Text(
                    text = "${statusToDisplay.label}: ${editDriveCheck?.message ?: editParsedDrive.message}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (statusToDisplay == PdfVerificationStatus.PDF_VERIFIED) SageAccent
                    else if (editParsedDrive.isValidFormat) AmberAlert
                    else RoseAlert
                  )
                }
                if (editParsedDrive?.isValidFormat == true) {
                  OutlinedButton(
                    onClick = {
                      if (isVerifyingEditLink) return@OutlinedButton
                      isVerifyingEditLink = true
                      val urlToVerify = editDriveLink
                      coroutineScope.launch {
                        try {
                          editDriveCheck = GoogleDriveLinkHelper.runSafeDriveVerification(urlToVerify) {
                            viewModel.verifyGoogleDriveLink(it)
                          }
                        } catch (ce: CancellationException) {
                          throw ce
                        } catch (e: Exception) {
                          editDriveCheck = com.example.data.DriveAccessibilityResult(
                            status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
                            message = "Verification failed: ${e.localizedMessage ?: "Unexpected error. Please retry."}",
                            driveFileId = editParsedDrive.driveFileId,
                            normalizedShareUrl = editParsedDrive.normalizedShareUrl,
                            directDownloadUrl = editParsedDrive.directDownloadUrl,
                            classification = com.example.data.DriveResponseClassification.NETWORK_ERROR
                          )
                        } finally {
                          isVerifyingEditLink = false
                        }
                      }
                    },
                    enabled = !isVerifyingEditLink,
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("admin_edit_verify_drive_btn")
                  ) {
                    Text(if (isVerifyingEditLink) "Testing Accessibility..." else "Test & Verify Drive PDF Link")
                  }
                }
              }
            }
          }

          item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(
                value = editEdition,
                onValueChange = { editEdition = it },
                label = { Text("Edition") },
                modifier = Modifier.weight(1f)
              )
              OutlinedTextField(
                value = editLanguage,
                onValueChange = { editLanguage = it },
                label = { Text("Language") },
                modifier = Modifier.weight(1f)
              )
            }
          }

          item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(
                value = editPublisher,
                onValueChange = { editPublisher = it },
                label = { Text("Publisher") },
                modifier = Modifier.weight(1f)
              )
              OutlinedTextField(
                value = editIsbn,
                onValueChange = { editIsbn = it },
                label = { Text("ISBN") },
                modifier = Modifier.weight(1f)
              )
            }
          }

          item {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              BookType.values().forEach { bType ->
                FilterChip(
                  selected = editBookType == bType,
                  onClick = { editBookType = bType },
                  label = { Text(bType.label) }
                )
              }
            }
          }

          item {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Checkbox(checked = editIsRecommended, onCheckedChange = { editIsRecommended = it })
              Spacer(modifier = Modifier.width(6.dp))
              Text("INC Recommended")
            }
          }

          item {
            OutlinedTextField(
              value = editDesc,
              onValueChange = { editDesc = it },
              label = { Text("Description") },
              modifier = Modifier.fillMaxWidth(),
              minLines = 2
            )
          }

          item {
            val linkIsValidOrUnchanged = editDriveLink.isBlank() || (editParsedDrive?.isValidFormat == true)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
              TextButton(
                onClick = { editingBook = null },
                enabled = !isSavingBookEdit
              ) {
                Text("Cancel")
              }
              Spacer(modifier = Modifier.width(8.dp))
              Button(
                onClick = {
                  if (isSavingBookEdit) return@Button
                  val targetCat = selectedEditCat
                  val updatedBook = if (editParsedDrive != null && editParsedDrive.isValidFormat) {
                    val checkedStatus = editDriveCheck?.takeIf { it.driveFileId == editParsedDrive.driveFileId }?.status
                      ?: if (editParsedDrive.driveFileId == b.driveFileId) b.verificationStatus else PdfVerificationStatus.LINK_FORMAT_VALID
                    b.copy(
                      title = editTitle.trim(),
                      author = editAuthor.trim().ifBlank { "Nursing Faculty" },
                      categoryId = targetCat?.id ?: b.categoryId,
                      categoryName = targetCat?.name ?: b.categoryName,
                      semesters = editSemesters.toList().sorted(),
                      edition = editEdition,
                      publisher = editPublisher,
                      isbn = editIsbn,
                      language = editLanguage.trim().ifBlank { "English" },
                      bookType = editBookType,
                      origin = editOrigin,
                      isRecommended = editIsRecommended,
                      description = editDesc,
                      sourceType = BookSourceType.GOOGLE_DRIVE,
                      sourceUrl = editParsedDrive.normalizedShareUrl,
                      driveFileId = editParsedDrive.driveFileId,
                      pdfUrl = editParsedDrive.directDownloadUrl,
                      verificationStatus = checkedStatus
                    )
                  } else {
                    b.copy(
                      title = editTitle.trim(),
                      author = editAuthor.trim().ifBlank { "Nursing Faculty" },
                      categoryId = targetCat?.id ?: b.categoryId,
                      categoryName = targetCat?.name ?: b.categoryName,
                      semesters = editSemesters.toList().sorted(),
                      edition = editEdition,
                      publisher = editPublisher,
                      isbn = editIsbn,
                      language = editLanguage.trim().ifBlank { "English" },
                      bookType = editBookType,
                      origin = editOrigin,
                      isRecommended = editIsRecommended,
                      description = editDesc
                    )
                  }
                  isSavingBookEdit = true
                  coroutineScope.launch {
                    val updateResult = try {
                      viewModel.updateBookSuspend(updatedBook)
                    } finally {
                      isSavingBookEdit = false
                    }
                    updateResult
                      .onSuccess {
                        actionFeedbackMessage = "Book \"${it.title}\" updated."
                        actionFeedbackIsError = false
                        editingBook = null
                      }
                      .onFailure { err ->
                        actionFeedbackMessage = err.message ?: "Unable to update book."
                        actionFeedbackIsError = true
                      }
                  }
                },
                enabled = editTitle.isNotBlank() && linkIsValidOrUnchanged && !isSavingBookEdit,
                colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
              ) {
                Text(if (isSavingBookEdit) "Saving..." else "Save Changes")
              }
            }
          }
        }
      }
    }
  }

  // Role Change Confirmation Dialog
  if (showRoleDialog && roleEditUser != null) {
    val u = roleEditUser!!
    val activeAdminsCount = allUsers.count { it.role == UserRole.ADMIN && it.isActive }
    val isDemotingLastAdmin = u.role == UserRole.ADMIN && selectedNewRole != UserRole.ADMIN && activeAdminsCount <= 1
    val isSelfDemoting = u.id == currentUser?.id && u.role == UserRole.ADMIN && selectedNewRole != UserRole.ADMIN

    Dialog(onDismissRequest = { if (!isUpdatingRole) showRoleDialog = false }) {
      Card(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
      ) {
        Column(
          modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
        ) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Security, contentDescription = null, tint = TealPrimary)
            Text("Manage Account Role", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
          }

          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = "${u.fullName} (${u.email})",
            style = MaterialTheme.typography.bodySmall,
            color = SlateMutedText
          )
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = "Current Role: ${u.role.label}  →  New Role: ${selectedNewRole.label}",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = TealPrimary
          )

          Spacer(modifier = Modifier.height(12.dp))

          listOf(
            UserRole.STUDENT to "Student (Learner access, private bookmarks & scores)",
            UserRole.TEACHER to "Teacher/Educator (Can submit educational modules for approval)",
            UserRole.ADMIN to "Administrator (Full catalog, resource approval, and user roles)"
          ).forEach { (role, desc) ->
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag("role_option_${role.name}")
                .clickable(enabled = !isUpdatingRole) {
                  selectedNewRole = role
                  roleDialogError = null
                },
              shape = RoundedCornerShape(8.dp),
              color = if (selectedNewRole == role) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
              border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (selectedNewRole == role) TealPrimary else Color.Transparent
              )
            ) {
              Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                RadioButton(
                  selected = selectedNewRole == role,
                  onClick = {
                    if (!isUpdatingRole) {
                      selectedNewRole = role
                      roleDialogError = null
                    }
                  },
                  colors = RadioButtonDefaults.colors(selectedColor = TealPrimary)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                  Text(role.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                  Text(desc, style = MaterialTheme.typography.bodySmall, color = SlateMutedText)
                }
              }
            }
          }

          if (isDemotingLastAdmin || isSelfDemoting) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
              text = if (isDemotingLastAdmin) {
                "Protected: Cannot demote the last active Administrator."
              } else {
                "Protected: Administrators cannot demote their own active session."
              },
              style = MaterialTheme.typography.labelSmall,
              color = RoseAlert,
              fontWeight = FontWeight.SemiBold
            )
          } else if (u.role == UserRole.ADMIN && selectedNewRole != UserRole.ADMIN) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
              text = "Demotion Notice: Firestore rules immediately revoke Administrator access when the user's /users/{uid} role is changed to Student or Teacher.",
              style = MaterialTheme.typography.labelSmall,
              color = AmberAlert,
              fontWeight = FontWeight.SemiBold
            )
          } else if (selectedNewRole == UserRole.ADMIN && u.role != UserRole.ADMIN) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
              text = "Confirmation: Granting Administrator role allows full user and catalog management.",
              style = MaterialTheme.typography.labelSmall,
              color = AmberAlert,
              fontWeight = FontWeight.SemiBold
            )
          }

          roleDialogError?.let { err ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(err, style = MaterialTheme.typography.labelSmall, color = RoseAlert, fontWeight = FontWeight.SemiBold)
          }

          Spacer(modifier = Modifier.height(16.dp))

          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
              enabled = !isUpdatingRole,
              onClick = { showRoleDialog = false }
            ) {
              Text("Cancel")
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
              enabled = !isUpdatingRole && selectedNewRole != u.role && !isDemotingLastAdmin && !isSelfDemoting,
              onClick = {
                isUpdatingRole = true
                roleDialogError = null
                coroutineScope.launch {
                  val res = viewModel.updateUserRoleSuspend(u.id, selectedNewRole)
                  isUpdatingRole = false
                  if (res.isSuccess) {
                    val updated = res.getOrThrow()
                    actionFeedbackIsError = false
                    actionFeedbackMessage = "Updated ${updated.fullName} role to ${updated.role.label}."
                    showRoleDialog = false
                  } else {
                    roleDialogError = res.exceptionOrNull()?.message ?: "Failed to update user role."
                  }
                }
              },
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
              modifier = Modifier.testTag("confirm_role_change_btn")
            ) {
              if (isUpdatingRole) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Saving...")
              } else {
                Text("Confirm & Apply")
              }
            }
          }
        }
      }
    }
  }

  // User Profile Details, Status Confirmation, and Permanent Delete Dialogs
  viewingUserDetails?.let { selectedUser ->
    val latestUser = allUsers.find { it.id == selectedUser.id } ?: selectedUser
    UserProfileDetailsDialog(
      user = latestUser,
      isSelf = currentUser?.id == latestUser.id,
      isProtectedAdmin = latestUser.role == UserRole.ADMIN,
      onDismiss = { viewingUserDetails = null },
      onManageRole = {
        viewingUserDetails = null
        roleEditUser = latestUser
        selectedNewRole = latestUser.role
        roleDialogError = null
        showRoleDialog = true
      },
      onToggleStatus = {
        if (currentUser?.id != latestUser.id && latestUser.role != UserRole.ADMIN) {
          viewingUserDetails = null
          statusDialogError = null
          pendingStatusUser = latestUser to !latestUser.isActive
        }
      },
      onDeleteAccount = {
        if (currentUser?.id != latestUser.id && latestUser.role != UserRole.ADMIN) {
          viewingUserDetails = null
          deleteUserDialogError = null
          pendingDeleteUser = latestUser
        }
      }
    )
  }

  pendingStatusUser?.let { (targetUser, enableAccount) ->
    ConfirmUserStatusDialog(
      user = targetUser,
      enableAccount = enableAccount,
      isBackendConfigured = viewModel.isUserAdminBackendConfigured,
      isSubmitting = isSubmittingStatusChange,
      errorMessage = statusDialogError,
      onDismiss = {
        pendingStatusUser = null
        statusDialogError = null
      },
      onConfirm = {
        isSubmittingStatusChange = true
        togglingStatusUserId = targetUser.id
        statusDialogError = null
        coroutineScope.launch {
          val res = viewModel.setUserAccountEnabledSuspend(targetUser.id, enableAccount)
          isSubmittingStatusChange = false
          togglingStatusUserId = null
          if (res.isSuccess) {
            val updated = res.getOrThrow()
            actionFeedbackIsError = false
            actionFeedbackMessage = "${updated.fullName} is now ${if (updated.isActive) "Active" else "Disabled"}."
            pendingStatusUser = null
          } else {
            statusDialogError = res.exceptionOrNull()?.message ?: "Failed to update account status."
          }
        }
      }
    )
  }

  pendingDeleteUser?.let { targetUser ->
    ConfirmDeleteUserDialog(
      user = targetUser,
      isBackendConfigured = viewModel.isUserAdminBackendConfigured,
      isDeleting = isDeletingUserAccount,
      errorMessage = deleteUserDialogError,
      onDismiss = {
        pendingDeleteUser = null
        deleteUserDialogError = null
      },
      onConfirmDelete = {
        isDeletingUserAccount = true
        deleteUserDialogError = null
        coroutineScope.launch {
          val res = viewModel.deleteUserAccountPermanentlySuspend(targetUser.id)
          isDeletingUserAccount = false
          if (res.isSuccess) {
            actionFeedbackIsError = false
            actionFeedbackMessage = "Permanently deleted ${targetUser.fullName}'s account. Shared library resources were untouched."
            pendingDeleteUser = null
          } else {
            deleteUserDialogError = res.exceptionOrNull()?.message ?: "Failed to permanently delete account."
          }
        }
      }
    )
  }

  // Email Notifications Dialog for Admin
  if (showEmailNotificationsDialog) {
    Dialog(onDismissRequest = { showEmailNotificationsDialog = false }) {
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
      ) {
        Column(modifier = Modifier.padding(18.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(Icons.Default.Email, contentDescription = null, tint = TealPrimary)
            Text(
              "Admin Email Alerts",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
          }

          Spacer(modifier = Modifier.height(4.dp))
          Text(
            "Recipient: indobond345@gmail.com",
            style = MaterialTheme.typography.labelSmall,
            color = TealPrimary,
            fontWeight = FontWeight.SemiBold
          )

          Spacer(modifier = Modifier.height(12.dp))

          if (adminNotifications.isEmpty()) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
              contentAlignment = Alignment.Center
            ) {
              Text(
                "No registration notification emails triggered yet.",
                style = MaterialTheme.typography.bodySmall,
                color = SlateMutedText,
                textAlign = TextAlign.Center
              )
            }
          } else {
            LazyColumn(
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 340.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              items(adminNotifications) { notif ->
                Surface(
                  color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                  shape = RoundedCornerShape(8.dp),
                  modifier = Modifier.fillMaxWidth()
                ) {
                  Column(modifier = Modifier.padding(10.dp)) {
                    FlowRow(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                      Text(
                        notif.subject,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = NavyDarkText
                      )
                      Surface(
                        color = SageAccent.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(4.dp)
                      ) {
                        Text(
                          "Dispatched",
                          style = MaterialTheme.typography.labelSmall,
                          color = SageAccent,
                          fontWeight = FontWeight.Bold,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                      "To: ${notif.recipientEmail}",
                      style = MaterialTheme.typography.bodySmall,
                      color = SlateMutedText,
                      fontSize = 11.sp
                    )
                    Text(
                      "User: ${notif.userName} (${notif.userEmail})",
                      style = MaterialTheme.typography.bodySmall,
                      color = NavyDarkText,
                      fontSize = 11.sp
                    )
                    Text(
                      "Role: ${notif.userRole} • ${notif.registrationDateTime}",
                      style = MaterialTheme.typography.labelSmall,
                      color = TealPrimary
                    )
                  }
                }
              }
            }
          }

          Spacer(modifier = Modifier.height(14.dp))

          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
              onClick = { showEmailNotificationsDialog = false },
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
            ) {
              Text("Close")
            }
          }
        }
      }
    }
  }

  // Pending Resource Approval Dialog (Admin edits metadata & selects Category and Semesters 1..8)
  approvingPendingResource?.let { res ->
    val selectedCategoryObj = SubjectCategoryCatalog.resolveCategory(categories, approvalCategoryId)
      ?: categories.firstOrNull()

    Dialog(onDismissRequest = { if (!isProcessingReviewAction) approvingPendingResource = null }) {
      Card(
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
      ) {
        Column(
          modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              "Approve & Publish to Catalog",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.weight(1f)
            )
            IconButton(
              enabled = !isProcessingReviewAction,
              onClick = { approvingPendingResource = null }
            ) {
              Icon(Icons.Default.Close, contentDescription = "Close")
            }
          }

          Text(
            text = "Source: ${res.detectedFrom} • ${res.fileSize}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )

          // Editable Book Title & Author
          OutlinedTextField(
            value = approvalTitle,
            onValueChange = { approvalTitle = it },
            label = { Text("Book Title *", fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth().testTag("approval_title_input"),
            singleLine = true,
            shape = RoundedCornerShape(8.dp)
          )

          OutlinedTextField(
            value = approvalAuthor,
            onValueChange = { approvalAuthor = it },
            label = { Text("Author / Publisher", fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth().testTag("approval_author_input"),
            singleLine = true,
            shape = RoundedCornerShape(8.dp)
          )

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

          // Subject Category Selection
          Text(
            text = "Select INC Subject Category *",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold
          )

          Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
              onClick = { approvalCategoryDropdown = true },
              modifier = Modifier.fillMaxWidth().testTag("approval_category_selector"),
              shape = RoundedCornerShape(8.dp)
            ) {
              Text(
                text = selectedCategoryObj?.name ?: "Choose INC Subject Category",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }

            DropdownMenu(
              expanded = approvalCategoryDropdown,
              onDismissRequest = { approvalCategoryDropdown = false },
              modifier = Modifier.fillMaxWidth(0.85f).heightIn(max = 280.dp)
            ) {
              categories.forEach { cat ->
                DropdownMenuItem(
                  text = { Text(cat.name, style = MaterialTheme.typography.bodySmall) },
                  onClick = {
                    approvalCategoryId = cat.id
                    approvalCategoryDropdown = false
                  }
                )
              }
            }
          }

          // Assigned Semesters (1..8)
          Text(
            text = "Assigned Semesters (INC Curriculum): Sem ${approvalSemesters.sorted().joinToString(", ")}",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold
          )

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            (1..8).forEach { sem ->
              val isSelected = approvalSemesters.contains(sem)
              FilterChip(
                selected = isSelected,
                onClick = {
                  approvalSemesters = if (isSelected) {
                    if (approvalSemesters.size > 1) approvalSemesters - sem else approvalSemesters
                  } else {
                    approvalSemesters + sem
                  }
                },
                label = { Text("Sem $sem", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = TealPrimary,
                  selectedLabelColor = Color.White
                )
              )
            }
          }

          // Optional Review / Approval Notes
          OutlinedTextField(
            value = approvalNotes,
            onValueChange = { approvalNotes = it },
            label = { Text("Approval Notes / Citation", fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(8.dp)
          )

          reviewDialogError?.let { err ->
            Text(err, style = MaterialTheme.typography.labelSmall, color = RoseAlert, fontWeight = FontWeight.SemiBold)
          }

          Spacer(modifier = Modifier.height(4.dp))

          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
              enabled = !isProcessingReviewAction,
              onClick = { approvingPendingResource = null },
              modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
              shape = RoundedCornerShape(8.dp)
            ) {
              Text("Cancel")
            }

            Button(
              enabled = !isProcessingReviewAction && approvalTitle.isNotBlank(),
              onClick = {
                isProcessingReviewAction = true
                reviewDialogError = null
                coroutineScope.launch {
                  val approveRes = try {
                    viewModel.approvePendingResourceSuspend(
                      resourceId = res.id,
                      categoryId = approvalCategoryId,
                      semesters = approvalSemesters.toList(),
                      notes = approvalNotes,
                      editedTitle = approvalTitle,
                      editedAuthor = approvalAuthor
                    )
                  } finally {
                    isProcessingReviewAction = false
                  }
                  if (approveRes.isSuccess) {
                    val published = approveRes.getOrThrow()
                    actionFeedbackIsError = false
                    actionFeedbackMessage = "Approved & published \"${published.title}\" to ${published.categoryName}."
                    approvingPendingResource = null
                  } else {
                    reviewDialogError = approveRes.exceptionOrNull()?.message ?: "Failed to approve resource in Firestore."
                  }
                }
              },
              modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("confirm_approve_btn"),
              colors = ButtonDefaults.buttonColors(containerColor = SageAccent),
              shape = RoundedCornerShape(8.dp)
            ) {
              if (isProcessingReviewAction) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Publishing...")
              } else {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Publish Now")
              }
            }
          }
        }
      }
    }
  }

  // Pending Resource Rejection Dialog
  rejectingPendingResource?.let { res ->
    Dialog(onDismissRequest = { if (!isProcessingReviewAction) rejectingPendingResource = null }) {
      Card(
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
      ) {
        Column(
          modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              "Reject Submission",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = RoseAlert,
              modifier = Modifier.weight(1f)
            )
            IconButton(
              enabled = !isProcessingReviewAction,
              onClick = { rejectingPendingResource = null }
            ) {
              Icon(Icons.Default.Close, contentDescription = "Close")
            }
          }

          Text(
            text = res.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
          )

          OutlinedTextField(
            value = rejectionReason,
            onValueChange = { rejectionReason = it },
            label = { Text("Rejection Reason", fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp)
          )

          // Quick reason suggestions
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            listOf(
              "Duplicate Edition",
              "Low Quality Scan",
              "Not Relevant to INC Nursing",
              "Incomplete Pages"
            ).forEach { reasonOption ->
              AssistChip(
                onClick = { rejectionReason = reasonOption },
                label = { Text(reasonOption, fontSize = 11.sp) }
              )
            }
          }

          reviewDialogError?.let { err ->
            Text(err, style = MaterialTheme.typography.labelSmall, color = RoseAlert, fontWeight = FontWeight.SemiBold)
          }

          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
              enabled = !isProcessingReviewAction,
              onClick = { rejectingPendingResource = null },
              modifier = Modifier.weight(1f),
              shape = RoundedCornerShape(8.dp)
            ) {
              Text("Cancel")
            }

            Button(
              enabled = !isProcessingReviewAction,
              onClick = {
                isProcessingReviewAction = true
                reviewDialogError = null
                coroutineScope.launch {
                  val result = try {
                    viewModel.rejectPendingResourceSuspend(res.id, rejectionReason)
                  } finally {
                    isProcessingReviewAction = false
                  }
                  if (result.isSuccess) {
                    actionFeedbackIsError = false
                    actionFeedbackMessage = "Rejected \"${res.title}\" and removed from Pending Approval."
                    rejectingPendingResource = null
                  } else {
                    reviewDialogError = result.exceptionOrNull()?.message ?: "Failed to reject submission in Firestore."
                  }
                }
              },
              modifier = Modifier.weight(1f).testTag("confirm_reject_btn"),
              colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
              shape = RoundedCornerShape(8.dp)
            ) {
              if (isProcessingReviewAction) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Saving...")
              } else {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Confirm Reject")
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun AdminKpiCard(
  value: String,
  label: String,
  modifier: Modifier = Modifier,
  valueColor: Color = TealPrimary
) {
  Card(
    modifier = modifier,
    shape = RoundedCornerShape(10.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      Text(
        text = value,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = valueColor,
        maxLines = 1,
        softWrap = false
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

private fun isAdminErrorFeedbackMessage(message: String): Boolean {
  return message.contains("fail", ignoreCase = true) ||
    message.contains("error", ignoreCase = true) ||
    message.contains("denied", ignoreCase = true) ||
    message.contains("unable", ignoreCase = true) ||
    message.contains("only verified", ignoreCase = true) ||
    message.contains("timed out", ignoreCase = true) ||
    message.contains("timeout", ignoreCase = true) ||
    message.contains("could not confirm", ignoreCase = true) ||
    message.contains("still present", ignoreCase = true) ||
    message.contains("blocked", ignoreCase = true) ||
    message.contains("expired", ignoreCase = true) ||
    message.contains("duplicate", ignoreCase = true) ||
    message.contains("mismatch", ignoreCase = true) ||
    message.contains("not found", ignoreCase = true) ||
    message.contains("invalid", ignoreCase = true) ||
    message.contains("waiting for", ignoreCase = true) ||
    message.contains("unconfirmed", ignoreCase = true) ||
    message.contains("not confirmed", ignoreCase = true) ||
    message.contains("still running", ignoreCase = true)
}

