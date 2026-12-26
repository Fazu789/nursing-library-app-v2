package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.*
import com.example.ui.components.AppUpdateDialog
import com.example.ui.components.DosageCalculatorDialog
import com.example.ui.components.NotificationSheet
import com.example.ui.components.NursingHeader
import com.example.ui.components.NursingLogoImage
import com.example.ui.screens.*
import com.example.data.notifications.NotificationChannelManager
import com.example.data.notifications.NotificationDeepLink
import com.example.data.notifications.NotificationLinkOpenResult
import com.example.data.notifications.NotificationLinkOpener
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  private val incomingDeepLinkState = mutableStateOf<NotificationDeepLink?>(null)

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    NotificationDeepLink.fromIntent(intent)?.let { deepLink ->
      incomingDeepLinkState.value = deepLink
      NotificationDeepLink.clearFromIntent(intent)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    // Capture any notification tap deep-link payload cleanly
    NotificationDeepLink.fromIntent(intent)?.let { deepLink ->
      incomingDeepLinkState.value = deepLink
      NotificationDeepLink.clearFromIntent(intent)
    }

    // Guard against the Android Package Installer "Open" duplicate-task bug when an APK
    // is installed from WhatsApp, Telegram, or a File Manager and then reopened from the Launcher.
    if (!isTaskRoot &&
      intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true &&
      intent?.action == Intent.ACTION_MAIN
    ) {
      finish()
      return
    }

    com.example.data.FirebaseConfig.initialize(applicationContext)
    enableEdgeToEdge()
    setContent {
      val viewModel: NursingViewModel = viewModel()
      val themeMode by viewModel.themeMode.collectAsState()
      val systemInDarkTheme = isSystemInDarkTheme()
      val isDark = themeMode.resolveDarkTheme(systemInDarkTheme)

      DisposableEffect(isDark) {
        enableEdgeToEdge(
          statusBarStyle = if (isDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(
              android.graphics.Color.TRANSPARENT,
              android.graphics.Color.TRANSPARENT
            )
          },
          navigationBarStyle = if (isDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(
              android.graphics.Color.TRANSPARENT,
              android.graphics.Color.TRANSPARENT
            )
          }
        )
        onDispose {}
      }

      MyApplicationTheme(darkTheme = isDark) {
        val startupState by viewModel.startupAuthState.collectAsState()
        val credentialBridge = com.example.data.LocalPasswordCredentialBridge.current
        val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
        var wasAuthenticated by rememberSaveable { mutableStateOf(false) }
        var isClearingCredentialSession by remember { mutableStateOf(false) }

        LaunchedEffect(startupState) {
          when (startupState) {
            is StartupAuthState.Authenticated -> {
              wasAuthenticated = true
              isClearingCredentialSession = false
            }
            is StartupAuthState.Unauthenticated -> {
              if (wasAuthenticated) {
                wasAuthenticated = false
                isClearingCredentialSession = true
                try {
                  credentialBridge.clearCredentialSession(appContext)
                } finally {
                  isClearingCredentialSession = false
                }
              }
            }
            else -> Unit
          }
        }

        var isSplashFinished by rememberSaveable { mutableStateOf(false) }
        val appUpdateState by viewModel.appUpdateUiState.collectAsState()
        val lifecycleOwner = LocalLifecycleOwner.current

        val maintenanceState by viewModel.maintenanceState.collectAsState()
        val isMaintenanceBlocking by viewModel.isMaintenanceBlockingCurrentUser.collectAsState()
        val currentUser by viewModel.currentUser.collectAsState()
        val rootCoroutineScope = rememberCoroutineScope()

        // Trigger automatic update check once splash completes and Maintenance Mode is not blocking
        LaunchedEffect(isSplashFinished, isMaintenanceBlocking) {
          if (isSplashFinished && !isMaintenanceBlocking) {
            viewModel.checkForAppUpdate(appContext)
          }
        }

        // Forward any notification tap deep-link to ViewModel (deferred until authenticated if signed out)
        val pendingIntentDeepLink by incomingDeepLinkState
        LaunchedEffect(pendingIntentDeepLink) {
          val link = pendingIntentDeepLink ?: return@LaunchedEffect
          incomingDeepLinkState.value = null
          viewModel.queueNotificationDeepLink(link)
        }

        LaunchedEffect(startupState, isMaintenanceBlocking) {
          if (startupState is StartupAuthState.Authenticated && !isMaintenanceBlocking) {
            viewModel.consumePendingNotificationDeepLinkIfAuthenticated()
          }
        }

        // Continue verified APK install and re-sync maintenance status safely when Activity resumes
        DisposableEffect(lifecycleOwner) {
          val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
              viewModel.onResumeAfterInstallPermission(appContext)
              viewModel.ensureMaintenanceSyncOnResume()
              viewModel.ensureActiveUserStatusOnResume()
            }
          }
          lifecycleOwner.lifecycle.addObserver(observer)
          onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
          }
        }

        if (!isSplashFinished || startupState is StartupAuthState.Checking) {
          OpeningSplashScreen(
            onSplashFinished = { isSplashFinished = true }
          )
        } else if (isMaintenanceBlocking) {
          MaintenanceModeScreen(
            maintenanceState = maintenanceState,
            currentUser = currentUser,
            onRetryCheckStatus = {
              rootCoroutineScope.launch {
                viewModel.refreshMaintenanceStatus()
              }
            },
            onAdminSignIn = { email, password ->
              viewModel.loginAsAdminDuringMaintenance(email, password)
            },
            onSignOut = {
              viewModel.logout()
            }
          )
        } else {
          when (val state = startupState) {
            is StartupAuthState.Authenticated -> {
              NursingLibraryApp(viewModel = viewModel)
            }
            is StartupAuthState.MissingProfile -> {
              AuthScreen(
                viewModel = viewModel,
                initialMode = AuthMode.COMPLETE_PROFILE,
                prefilledUid = state.uid,
                prefilledEmail = state.email,
                onDismiss = {
                  viewModel.setUnauthenticated()
                }
              )
            }
            is StartupAuthState.Unauthenticated -> {
              AuthScreen(
                viewModel = viewModel,
                initialMode = AuthMode.LOGIN,
                initialErrorMessage = state.errorMessage,
                canRetrySessionRestore = state.canRetrySessionRestore,
                onRetrySessionRestore = { viewModel.checkSessionOnStartup() },
                waitForCredentialClear = isClearingCredentialSession,
                onDismiss = {
                  // Root authentication screen; no-op when unauthenticated
                }
              )
            }
            is StartupAuthState.Checking -> {
              // Covered by the splash check above
            }
          }

          AppUpdateDialog(
            state = appUpdateState,
            onUpdateNow = { viewModel.startAppUpdateDownload(appContext) },
            onLater = { viewModel.dismissOptionalAppUpdate() },
            onCancelDownload = { viewModel.cancelAppUpdateDownload(appContext) },
            onInstallVerifiedApk = { viewModel.launchVerifiedApkInstall(appContext) },
            onRecheckUpdate = { viewModel.checkForAppUpdate(appContext, forceCheck = true) }
          )
        }
      }
    }
  }
}

@Composable
fun NursingLibraryApp(
  viewModel: NursingViewModel = viewModel()
) {
  val currentTab by viewModel.currentTab.collectAsState()
  val destination by viewModel.currentDestination.collectAsState()
  val showNotifications by viewModel.showNotificationSheet.collectAsState()
  val notifications by viewModel.notifications.collectAsState()
  val unreadPushCount by viewModel.unreadPushNotificationCount.collectAsState()
  val activeAnnouncement by viewModel.activeAnnouncementDialog.collectAsState()
  val unavailableDeepLinkMsg by viewModel.deepLinkUnavailableMessage.collectAsState()
  val pendingExternalNotifUrl by viewModel.pendingExternalNotificationUrl.collectAsState()
  val notificationLinkError by viewModel.notificationLinkErrorMessage.collectAsState()
  val currentUser by viewModel.currentUser.collectAsState()
  val maintenanceState by viewModel.maintenanceState.collectAsState()
  val isMaintenanceBlocking by viewModel.isMaintenanceBlockingCurrentUser.collectAsState()
  val appCoroutineScope = rememberCoroutineScope()
  val context = androidx.compose.ui.platform.LocalContext.current

  LaunchedEffect(pendingExternalNotifUrl) {
    val req = pendingExternalNotifUrl ?: return@LaunchedEffect
    val consumed = viewModel.takePendingExternalNotificationUrl(req.eventId) ?: return@LaunchedEffect
    when (val result = NotificationLinkOpener.launchValidatedUrl(context, consumed.url)) {
      is NotificationLinkOpenResult.InvalidUrl -> viewModel.reportNotificationLinkError(result.reason)
      is NotificationLinkOpenResult.UnavailableApp -> viewModel.reportNotificationLinkError(result.reason)
      else -> Unit
    }
  }

  // Enforce Maintenance Mode gate for students, teachers, and guests (Admins bypass completely)
  if (isMaintenanceBlocking) {
    MaintenanceModeScreen(
      maintenanceState = maintenanceState,
      currentUser = currentUser,
      onRetryCheckStatus = {
        appCoroutineScope.launch {
          viewModel.refreshMaintenanceStatus()
        }
      },
      onAdminSignIn = { email, password ->
        viewModel.loginAsAdminDuringMaintenance(email, password)
      },
      onSignOut = {
        viewModel.logout()
      }
    )
    return
  }

  // Enforce authentication gate: unauthenticated or deactivated users cannot access protected screens.
  val activeUser = currentUser
  if (activeUser == null || !activeUser.isActive) {
    AuthScreen(
      viewModel = viewModel,
      initialMode = AuthMode.LOGIN,
      onDismiss = {}
    )
    return
  }

  // Request Android 13+ runtime notification permission once when an authenticated user enters the app
  var requestedOsNotifPermission by rememberSaveable { mutableStateOf(false) }
  val notifPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { _ -> }
  LaunchedEffect(currentUser?.id) {
    if (!requestedOsNotifPermission &&
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      !NotificationChannelManager.hasNotificationPermission(context)
    ) {
      requestedOsNotifPermission = true
      notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  // Handle system back navigation
  BackHandler(enabled = destination !is ScreenDestination.Main) {
    viewModel.navigateBack()
  }

  if (showNotifications) {
    NotificationSheet(
      notifications = notifications,
      onDismiss = { viewModel.toggleNotificationSheet(false) }
    )
  }

  activeAnnouncement?.let { announcement ->
    val safeActionUrl = remember(announcement) {
      viewModel.resolveValidatedActionUrl(announcement)
    }
    AlertDialog(
      onDismissRequest = { viewModel.dismissAnnouncementDialog() },
      modifier = Modifier.testTag("notification_announcement_dialog"),
      title = {
        Text(
          text = announcement.contentTitle ?: "Admin Announcement",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold
        )
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = announcement.messageBody ?: "Important institutional update from Nursing Library.",
            style = MaterialTheme.typography.bodyMedium
          )
          if (safeActionUrl != null) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("notification_announcement_url")
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null,
                tint = TealPrimary,
                modifier = Modifier.size(16.dp)
              )
              Text(
                text = safeActionUrl,
                style = MaterialTheme.typography.labelMedium,
                color = TealPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        }
      },
      confirmButton = {
        if (safeActionUrl != null) {
          Button(
            onClick = {
              viewModel.openAnnouncementActionUrl(announcement)
              viewModel.dismissAnnouncementDialog()
            },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("notification_announcement_open_link_btn")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.OpenInNew,
              contentDescription = null,
              modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Open Link")
          }
        } else {
          Button(
            onClick = { viewModel.dismissAnnouncementDialog() },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("notification_announcement_close_btn")
          ) {
            Text("Close")
          }
        }
      },
      dismissButton = if (safeActionUrl != null) {
        {
          TextButton(
            onClick = { viewModel.dismissAnnouncementDialog() },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("notification_announcement_close_btn")
          ) {
            Text("Close")
          }
        }
      } else {
        null
      }
    )
  }

  unavailableDeepLinkMsg?.let { msg ->
    AlertDialog(
      onDismissRequest = { viewModel.dismissDeepLinkUnavailableMessage() },
      modifier = Modifier.testTag("notification_content_unavailable_dialog"),
      title = { Text("Content Unavailable") },
      text = { Text(msg) },
      confirmButton = {
        Button(
          onClick = { viewModel.dismissDeepLinkUnavailableMessage() },
          modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
          Text("OK")
        }
      }
    )
  }

  if (destination !is ScreenDestination.Notifications) {
    notificationLinkError?.let { errMsg ->
      AlertDialog(
        onDismissRequest = { viewModel.dismissNotificationLinkError() },
        modifier = Modifier.testTag("notification_link_error_dialog"),
        title = { Text("Unable to Open Link") },
        text = { Text(errMsg) },
        confirmButton = {
          Button(
            onClick = { viewModel.dismissNotificationLinkError() },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          ) {
            Text("OK")
          }
        }
      )
    }
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    val isWideScreen = maxWidth > 680.dp

    Row(modifier = Modifier.fillMaxSize()) {
      // Responsive Side NavigationRail on Tablets/Wide Screens
      if (isWideScreen && destination is ScreenDestination.Main) {
        NavigationRail(
          modifier = Modifier.fillMaxHeight(),
          containerColor = MaterialTheme.colorScheme.surface,
          header = {
            NursingLogoImage(
              modifier = Modifier
                .padding(vertical = 12.dp)
                .size(36.dp),
              showFullBranding = false
            )
          }
        ) {
          MainTab.values().forEach { tab ->
            val icon = getTabIcon(tab)
            NavigationRailItem(
              selected = currentTab == tab,
              onClick = { viewModel.selectTab(tab) },
              icon = { Icon(icon, contentDescription = tab.title) },
              label = {
                Text(
                  text = tab.title,
                  maxLines = 1,
                  softWrap = false,
                  overflow = TextOverflow.Ellipsis
                )
              },
              modifier = Modifier.testTag("nav_rail_${tab.name}"),
              colors = NavigationRailItemDefaults.colors(
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                selectedTextColor = MaterialTheme.colorScheme.primary,
                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
              )
            )
          }
        }
      }

      // Main Content Area
      Scaffold(
        modifier = Modifier.weight(1f),
        contentWindowInsets = if (destination is ScreenDestination.Main) {
          ScaffoldDefaults.contentWindowInsets
        } else {
          WindowInsets(0, 0, 0, 0)
        },
        topBar = {
          if (destination is ScreenDestination.Main) {
            NursingHeader(
              title = "Nursing Library",
              subtitle = currentTab.title,
              onSearchClick = { viewModel.navigateTo(ScreenDestination.GlobalSearch) },
              onNotificationClick = { viewModel.navigateTo(ScreenDestination.Notifications) },
              unreadNotificationCount = unreadPushCount,
              onAdminToggle = {
                if (currentUser?.role == com.example.data.model.UserRole.ADMIN && currentUser?.isActive == true) {
                  viewModel.navigateTo(ScreenDestination.AdminDashboard)
                }
              },
              isAdminActive = currentUser?.role == com.example.data.model.UserRole.ADMIN && currentUser?.isActive == true,
              onAuthClick = { viewModel.navigateTo(ScreenDestination.Auth(AuthMode.LOGIN)) },
              currentUserName = currentUser?.fullName,
              currentUserRole = currentUser?.role
            )
          }
        },
        bottomBar = {
          if (!isWideScreen && destination is ScreenDestination.Main) {
            NavigationBar(
              containerColor = MaterialTheme.colorScheme.surface,
              tonalElevation = 3.dp,
              windowInsets = NavigationBarDefaults.windowInsets,
              modifier = Modifier.testTag("bottom_nav_bar")
            ) {
              MainTab.values().forEach { tab ->
                val (selectedIcon, unselectedIcon) = getTabIconPair(tab)
                val isSelected = currentTab == tab
                NavigationBarItem(
                  selected = isSelected,
                  onClick = { viewModel.selectTab(tab) },
                  icon = {
                    Icon(
                      imageVector = if (isSelected) selectedIcon else unselectedIcon,
                      contentDescription = tab.title
                    )
                  },
                  label = {
                    Text(
                      text = tab.title,
                      style = MaterialTheme.typography.labelSmall,
                      maxLines = 1,
                      softWrap = false,
                      overflow = TextOverflow.Ellipsis
                    )
                  },
                  modifier = Modifier.testTag("nav_tab_${tab.name}"),
                  colors = NavigationBarItemDefaults.colors(
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                )
              }
            }
          }
        }
      ) { innerPadding ->
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
        ) {
          // Display active screen based on destination
          when (val dest = destination) {
            is ScreenDestination.Main -> {
              when (currentTab) {
                MainTab.HOME -> {
                  HomeScreen(
                    viewModel = viewModel,
                    onNavigateToTab = { tab -> viewModel.selectTab(tab) },
                    onOpenBook = { viewModel.navigateTo(ScreenDestination.BookDetail(it)) },
                    onOpenCategory = { viewModel.navigateTo(ScreenDestination.SubjectDetail(it)) },
                    onStartQuiz = { viewModel.startQuiz(it) },
                    onOpenProcedure = { viewModel.navigateTo(ScreenDestination.ProcedureDetail(it)) },
                    onOpenSearch = { viewModel.navigateTo(ScreenDestination.GlobalSearch) },
                    onOpenBookRequests = { viewModel.navigateTo(ScreenDestination.BookRequests) },
                    onOpenSyllabus = { viewModel.navigateTo(ScreenDestination.Syllabus) },
                    onOpenQuestionPapers = { universityId ->
                      viewModel.navigateTo(ScreenDestination.PreviousYearQuestionPapers(universityId))
                    },
                    onOpenCompetitiveBooks = {
                      viewModel.navigateTo(ScreenDestination.CompetitiveBooks)
                    },
                    onOpenCompetitiveBookDetail = { bookId ->
                      viewModel.navigateTo(ScreenDestination.CompetitiveBookDetail(bookId))
                    }
                  )
                }

                MainTab.LIBRARY -> {
                  LibraryScreen(
                    viewModel = viewModel,
                    onOpenBook = { viewModel.navigateTo(ScreenDestination.BookDetail(it)) },
                    onReadBook = { viewModel.navigateTo(ScreenDestination.PdfReader(it)) },
                    onOpenSubject = { viewModel.navigateTo(ScreenDestination.SubjectDetail(it)) },
                    onReadResearchPaper = { viewModel.navigateTo(ScreenDestination.ResearchPdfReader(it)) },
                    onReadSyllabus = { viewModel.navigateTo(ScreenDestination.SyllabusPdfReader(it)) }
                  )
                }

                MainTab.RESEARCH -> {
                  ResearchScreen(
                    viewModel = viewModel,
                    onReadPaperPdf = { paper ->
                      viewModel.navigateTo(ScreenDestination.ResearchPdfReader(paper.id))
                    }
                  )
                }

                MainTab.CLINICAL_STUDY -> {
                  ClinicalSkillsHomeScreen(
                    viewModel = viewModel,
                    onSelectSpecialty = { specialty ->
                      viewModel.navigateTo(ScreenDestination.ClinicalSkillsSpecialty(specialty.id))
                    },
                    onOpenSkillDetail = { skillId ->
                      viewModel.navigateTo(ScreenDestination.ClinicalSkillDetail(skillId))
                    }
                  )
                }

                MainTab.PROFILE -> {
                  ProfileScreen(
                    viewModel = viewModel,
                    onOpenBook = { viewModel.navigateTo(ScreenDestination.BookDetail(it)) },
                    onOpenResearchPaper = { viewModel.navigateTo(ScreenDestination.ResearchPdfReader(it)) },
                    onOpenAdmin = { viewModel.navigateTo(ScreenDestination.AdminDashboard) },
                    onOpenTeacher = { viewModel.navigateTo(ScreenDestination.TeacherDashboard) },
                    onOpenBookRequests = { viewModel.navigateTo(ScreenDestination.BookRequests) },
                    onOpenNotificationSettings = { viewModel.navigateTo(ScreenDestination.NotificationSettings) },
                    onOpenAuth = { viewModel.navigateTo(ScreenDestination.Auth(AuthMode.LOGIN)) },
                    onOpenCompetitiveBook = { bookId ->
                      viewModel.navigateTo(ScreenDestination.CompetitiveBookDetail(bookId))
                    }
                  )
                }
              }
            }

            is ScreenDestination.BookDetail -> {
              BookDetailScreen(
                bookId = dest.bookId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onReadBook = { viewModel.navigateTo(ScreenDestination.PdfReader(it)) }
              )
            }

            is ScreenDestination.PdfReader -> {
              PdfReaderScreen(
                bookId = dest.bookId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.ResearchPdfReader -> {
              Log.i("ResearchPdfNav", "MainActivity composing ResearchPaperPdfReaderScreen paperId=${dest.paperId}")
              ResearchPaperPdfReaderScreen(
                paperId = dest.paperId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.ComingSoon -> {
              ComingSoonScreen(
                section = dest.section,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.Syllabus -> {
              SyllabusMainScreen(
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onSelectProgramme = { programme ->
                  viewModel.navigateTo(ScreenDestination.SyllabusProgramme(programme))
                }
              )
            }

            is ScreenDestination.SyllabusProgramme -> {
              SyllabusProgrammeScreen(
                programme = dest.programme,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onReadSyllabusPdf = { entry ->
                  viewModel.navigateTo(ScreenDestination.SyllabusPdfReader(entry.id))
                }
              )
            }

            is ScreenDestination.SyllabusPdfReader -> {
              Log.i("SyllabusPdfNav", "MainActivity composing SyllabusPdfReaderScreen syllabusId=${dest.syllabusId}")
              SyllabusPdfReaderScreen(
                syllabusId = dest.syllabusId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.PreviousYearQuestionPapers -> {
              PreviousYearQuestionPapersScreen(
                initialUniversityId = dest.initialUniversityId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onReadPdf = { bookId ->
                  viewModel.navigateTo(ScreenDestination.PdfReader(bookId))
                }
              )
            }

            is ScreenDestination.ClinicalSkillsSpecialty -> {
              ClinicalSpecialtyVideosScreen(
                specialtyId = dest.specialtyId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onOpenSkillDetail = { skillId ->
                  viewModel.navigateTo(ScreenDestination.ClinicalSkillDetail(skillId))
                }
              )
            }

            is ScreenDestination.ClinicalSkillDetail -> {
              ClinicalSkillDetailScreen(
                skillId = dest.skillId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onWatchVideo = { skillId ->
                  viewModel.navigateTo(ScreenDestination.ClinicalSkillVideoPlayer(skillId))
                }
              )
            }

            is ScreenDestination.ClinicalSkillVideoPlayer -> {
              ClinicalSkillVideoPlayerScreen(
                skillId = dest.skillId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.CompetitiveBooks -> {
              CompetitiveBooksScreen(
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onOpenBookDetail = { bookId ->
                  viewModel.navigateTo(ScreenDestination.CompetitiveBookDetail(bookId))
                },
                onReadBook = { readerBookId ->
                  viewModel.navigateTo(ScreenDestination.PdfReader(readerBookId))
                }
              )
            }

            is ScreenDestination.CompetitiveBookDetail -> {
              CompetitiveBookDetailScreen(
                bookId = dest.bookId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onReadBook = { readerBookId ->
                  viewModel.navigateTo(ScreenDestination.PdfReader(readerBookId))
                }
              )
            }

            is ScreenDestination.SubjectDetail -> {
              SubjectDetailScreen(
                categoryId = dest.categoryId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onOpenBook = { viewModel.navigateTo(ScreenDestination.BookDetail(it)) },
                onReadBook = { viewModel.navigateTo(ScreenDestination.PdfReader(it)) },
                onStartQuiz = { viewModel.startQuiz(it) },
                onOpenProcedure = { viewModel.navigateTo(ScreenDestination.ProcedureDetail(it)) }
              )
            }

            is ScreenDestination.CategoryBooks -> {
              SubjectDetailScreen(
                categoryId = dest.categoryId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onOpenBook = { viewModel.navigateTo(ScreenDestination.BookDetail(it)) },
                onReadBook = { viewModel.navigateTo(ScreenDestination.PdfReader(it)) },
                onStartQuiz = { viewModel.startQuiz(it) },
                onOpenProcedure = { viewModel.navigateTo(ScreenDestination.ProcedureDetail(it)) }
              )
            }

            is ScreenDestination.ProcedureDetail -> {
              ProcedureDetailScreen(
                procedureId = dest.procedureId,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.CarePlanDetail -> {
              // Shown inside ClinicalStudyScreen dialog
            }

            is ScreenDestination.DrugDetail -> {
              // Shown inside ClinicalStudyScreen dialog
            }

            is ScreenDestination.QuizActive -> {
              McqActiveScreen(
                subject = dest.subject,
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.QuizResultView -> {
              QuizResultScreen(
                subject = dest.subject,
                total = dest.total,
                correct = dest.correct,
                answers = dest.answers,
                viewModel = viewModel,
                onBackToStudy = {
                  viewModel.selectTab(MainTab.CLINICAL_STUDY)
                },
                onRetake = {
                  viewModel.startQuiz(dest.subject)
                }
              )
            }

            is ScreenDestination.GlobalSearch -> {
              GlobalSearchScreen(
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onNavigateToDestination = { target ->
                  viewModel.navigateTo(target)
                }
              )
            }

            is ScreenDestination.AdminDashboard -> {
              AdminScreen(
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onOpenPdf = { bookId ->
                  viewModel.navigateTo(ScreenDestination.PdfReader(bookId))
                }
              )
            }

            is ScreenDestination.TeacherDashboard -> {
              TeacherDashboardScreen(
                viewModel = viewModel,
                onBack = { viewModel.navigateBack() },
                onOpenNotifications = { viewModel.navigateTo(ScreenDestination.Notifications) }
              )
            }

            is ScreenDestination.BookRequests -> {
              BookRequestsScreen(
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.Notifications -> {
              NotificationHistoryScreen(
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() },
                onOpenSettings = { viewModel.navigateTo(ScreenDestination.NotificationSettings) }
              )
            }

            is ScreenDestination.NotificationSettings -> {
              NotificationSettingsScreen(
                viewModel = viewModel,
                onBackClick = { viewModel.navigateBack() }
              )
            }

            is ScreenDestination.Auth -> {
              AuthScreen(
                viewModel = viewModel,
                initialMode = dest.initialMode,
                onDismiss = {
                  if (viewModel.currentDestination.value is ScreenDestination.Auth) {
                    viewModel.navigateBack()
                  }
                }
              )
            }
          }
        }
      }
    }
  }
}

fun getTabIcon(tab: MainTab): ImageVector {
  return when (tab) {
    MainTab.HOME -> Icons.Default.Home
    MainTab.LIBRARY -> Icons.Default.MenuBook
    MainTab.RESEARCH -> Icons.Default.Science
    MainTab.CLINICAL_STUDY -> Icons.Default.Healing
    MainTab.PROFILE -> Icons.Default.Person
  }
}

fun getTabIconPair(tab: MainTab): Pair<ImageVector, ImageVector> {
  return when (tab) {
    MainTab.HOME -> Pair(Icons.Filled.Home, Icons.Outlined.Home)
    MainTab.LIBRARY -> Pair(Icons.Filled.MenuBook, Icons.Outlined.MenuBook)
    MainTab.RESEARCH -> Pair(Icons.Filled.Science, Icons.Outlined.Science)
    MainTab.CLINICAL_STUDY -> Pair(Icons.Filled.Healing, Icons.Outlined.Healing)
    MainTab.PROFILE -> Pair(Icons.Filled.Person, Icons.Outlined.Person)
  }
}
