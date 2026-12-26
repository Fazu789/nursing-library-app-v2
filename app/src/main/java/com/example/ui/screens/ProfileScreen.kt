package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.AppThemeMode
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.components.ConnectWithUsSection
import com.example.ui.theme.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
  viewModel: NursingViewModel,
  onOpenBook: (String) -> Unit,
  onOpenResearchPaper: (String) -> Unit = {},
  onOpenAdmin: () -> Unit,
  onOpenTeacher: () -> Unit = {},
  onOpenBookRequests: () -> Unit = {},
  onOpenNotificationSettings: () -> Unit = {},
  onOpenAuth: () -> Unit = {},
  onOpenCompetitiveBook: (String) -> Unit = {},
  modifier: Modifier = Modifier
) {
  val profile by viewModel.studentProfile.collectAsState()
  val currentUser by viewModel.currentUser.collectAsState()
  val books by viewModel.books.collectAsState()
  val competitiveBooks by viewModel.competitiveBooks.collectAsState()
  val researchPapers by viewModel.researchPapers.collectAsState()
  val socialMediaConfig by viewModel.socialMediaConfig.collectAsState()
  val profileNavState by viewModel.profileNavigationState.collectAsState()

  val selectedTab = profileNavState.selectedTab // 0: Bookmarks & Saved, 1: Reading History, 2: MCQ Analytics
  var showSecuritySheet by remember { mutableStateOf(false) }

  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var showEditProfileDialog by remember { mutableStateOf(false) }
  var editFullName by remember { mutableStateOf("") }
  var editInstitution by remember { mutableStateOf("") }
  var editCourse by remember { mutableStateOf("") }
  var editSemester by remember { mutableStateOf(1) }
  var isSaving by remember { mutableStateOf(false) }
  var editErrorMessage by remember { mutableStateOf<String?>(null) }
  var editSuccessMessage by remember { mutableStateOf<String?>(null) }

  val bookmarkedBooks = remember(books, profile.bookmarkedBookIds) {
    books.filter { profile.bookmarkedBookIds.contains(it.id) }
  }

  val bookmarkedCompetitiveBooks = remember(competitiveBooks, profile.bookmarkedBookIds) {
    competitiveBooks.filter { it.isPublished && profile.bookmarkedBookIds.contains(it.id) }
  }

  val savedPapers = remember(researchPapers, profile.savedPaperIds) {
    researchPapers
      .filter { it.status == com.example.data.model.ResearchPaperStatus.PUBLISHED && !it.isSampleReference }
      .distinctBy { it.id }
      .filter { profile.savedPaperIds.contains(it.id) }
  }

  val userInitials = remember(currentUser) {
    val name = currentUser?.fullName ?: profile.studentName
    val parts = name.trim().split(" ").filter { it.isNotBlank() }
    if (parts.size >= 2) "${parts[0].take(1)}${parts[1].take(1)}".uppercase()
    else name.take(2).uppercase()
  }

  val profileListState = rememberLazyListState(
    initialFirstVisibleItemIndex = profileNavState.listScroll.firstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = profileNavState.listScroll.firstVisibleItemScrollOffset
  )
  LaunchedEffect(profileListState) {
    snapshotFlow {
      profileListState.firstVisibleItemIndex to profileListState.firstVisibleItemScrollOffset
    }
      .distinctUntilChanged()
      .collect { (index, offset) ->
        viewModel.saveProfileListScroll(index, offset)
      }
  }
  DisposableEffect(profileListState) {
    onDispose {
      viewModel.saveProfileListScroll(
        profileListState.firstVisibleItemIndex,
        profileListState.firstVisibleItemScrollOffset
      )
    }
  }

  LazyColumn(
    state = profileListState,
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .testTag("profile_lazy_column"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp)
  ) {
    // 1. Profile Header Card
    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
      ) {
        Column(modifier = Modifier.padding(18.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Box(
              modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(
                  Color(currentUser?.role?.badgeColorHex ?: TealPrimary.value.toLong())
                ),
              contentAlignment = Alignment.Center
            ) {
              Text(
                text = userInitials,
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
              )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Text(
                  text = currentUser?.fullName ?: "Account Sign-In Required",
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold
                )
                Surface(
                  color = Color(currentUser?.role?.badgeColorHex ?: TealPrimary.value.toLong()),
                  shape = RoundedCornerShape(4.dp)
                ) {
                  Text(
                    text = currentUser?.role?.label ?: "Unauthenticated",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                  )
                }
              }

              Text(
                text = if (currentUser != null) {
                  "${currentUser!!.course} • Sem ${currentUser!!.semesterOrYear}"
                } else {
                  "Authentication Required"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium
              )
              Text(
                text = if (currentUser != null) {
                  "${currentUser!!.institution} • ${currentUser!!.email}"
                } else {
                  "Sign in with your Nursing Library account to access textbooks, research papers, and syllabus."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }

          if (currentUser != null) {
            Spacer(modifier = Modifier.height(14.dp))

            // Edit Profile Action Button
            OutlinedButton(
              onClick = {
                editFullName = currentUser?.fullName ?: profile.studentName
                editInstitution = currentUser?.institution ?: profile.institution
                editCourse = currentUser?.course ?: "B.Sc. Nursing (4-Year / 8-Semester INC)"
                editSemester = currentUser?.semesterOrYear ?: profile.currentSemester
                editErrorMessage = null
                editSuccessMessage = null
                showEditProfileDialog = true
              },
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("profile_edit_profile_btn"),
              shape = RoundedCornerShape(10.dp),
              contentPadding = PaddingValues(vertical = 8.dp)
            ) {
              Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Edit Profile", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            }
          }

          Spacer(modifier = Modifier.height(14.dp))

          // 4 Metric Badges (responsive 2x2 grid on narrow/scaled screens, 4-up row on standard widths)
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth < 360.dp || LocalDensity.current.fontScale >= 1.4f) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  ProfileStatItem("${profile.studyStreakDays} Days", "Streak", Icons.Default.LocalFireDepartment, AmberAlert, Modifier.weight(1f))
                  ProfileStatItem("${profile.hoursLogged}h", "Logged", Icons.Default.Timer, TealPrimary, Modifier.weight(1f))
                }
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  ProfileStatItem("${profile.booksReadCount}", "Read Books", Icons.Default.AutoStories, MaterialTheme.colorScheme.secondary, Modifier.weight(1f))
                  ProfileStatItem("${profile.averageScorePercent}%", "Avg Score", Icons.Default.Grade, SageAccent, Modifier.weight(1f))
                }
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                ProfileStatItem("${profile.studyStreakDays} Days", "Streak", Icons.Default.LocalFireDepartment, AmberAlert, Modifier.weight(1f))
                ProfileStatItem("${profile.hoursLogged}h", "Logged", Icons.Default.Timer, TealPrimary, Modifier.weight(1f))
                ProfileStatItem("${profile.booksReadCount}", "Read Books", Icons.Default.AutoStories, MaterialTheme.colorScheme.secondary, Modifier.weight(1f))
                ProfileStatItem("${profile.averageScorePercent}%", "Avg Score", Icons.Default.Grade, SageAccent, Modifier.weight(1f))
              }
            }
          }
        }
      }
    }

    if (currentUser == null) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("profile_auth_required_card"),
          shape = RoundedCornerShape(14.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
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
                imageVector = Icons.Default.PersonAdd,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
              )
              Text(
                text = "Sign In or Create a Nursing Account",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
              )
            }
            Text(
              text = "Sign in with your Nursing Library account to access cloud bookmarks, reading progress, and book requests across sessions.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Button(
              onClick = onOpenAuth,
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("profile_auth_signin_btn"),
              shape = RoundedCornerShape(10.dp)
            ) {
              Icon(Icons.Default.Login, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("Sign In / Register", fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }

    // Book Requests & Suggestions Shortcut for authenticated Student & Teacher accounts
    if (currentUser?.role == UserRole.STUDENT || currentUser?.role == UserRole.TEACHER) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onOpenBookRequests() }
            .testTag("profile_book_requests_card"),
          colors = CardDefaults.cardColors(containerColor = TealPrimary.copy(alpha = 0.09f)),
          border = CardDefaults.outlinedCardBorder().copy(
            brush = androidx.compose.ui.graphics.SolidColor(TealPrimary.copy(alpha = 0.35f))
          )
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Icon(Icons.Default.Feedback, contentDescription = null, tint = TealPrimary, modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Book Requests & Suggestions",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Request missing INC nursing books, submit suggestions, and track admin status.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = TealPrimary)
          }
        }
      }

      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onOpenNotificationSettings() }
            .testTag("profile_notification_settings_card"),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = CardDefaults.outlinedCardBorder()
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = TealPrimary, modifier = Modifier.size(26.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Notification Settings",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Choose alerts for Books, Syllabus, Research, PYQ Papers & Announcements.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }

    // Role-specific Dashboards Shortcuts
    if (currentUser?.role == UserRole.TEACHER) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onOpenTeacher() }
            .testTag("profile_teacher_portal_card"),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)),
          border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)))
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Icon(Icons.Default.School, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Faculty Educator Workspace",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Explore the INC curriculum hub, request missing textbooks, and track admin responses.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
          }
        }
      }
    }

    if (currentUser?.role == UserRole.ADMIN) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onOpenAdmin() }
            .testTag("profile_admin_portal_card"),
          colors = CardDefaults.cardColors(containerColor = AmberAlert.copy(alpha = 0.1f)),
          border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(AmberAlert.copy(alpha = 0.4f)))
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = AmberAlert, modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Administrator Management Console",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
              )
              Text(
                text = "Manage INC curriculum, review submissions, and manage user roles & security.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = AmberAlert)
          }
        }
      }
    }

    // Account Actions Card
    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(1.dp)
      ) {
        Column(modifier = Modifier.padding(14.dp)) {
          Text(
            text = "Account & Privacy Management",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = NavyDarkText
          )
          Text(
            text = if (currentUser != null) {
              "Each student and teacher maintains an isolated private data sandbox."
            } else {
              "Authentication is required to access and sync your Nursing Library account."
            },
            style = MaterialTheme.typography.bodySmall,
            color = SlateMutedText
          )

          Spacer(modifier = Modifier.height(10.dp))

          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackAccountActions = maxWidth < 330.dp
            if (stackAccountActions) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                OutlinedButton(
                  onClick = onOpenAuth,
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("profile_switch_account_btn"),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Icon(Icons.Default.SwitchAccount, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = if (currentUser != null) "Switch / Sign In" else "Sign In",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }

                OutlinedButton(
                  onClick = { showSecuritySheet = true },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = "Security Rules",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                OutlinedButton(
                  onClick = onOpenAuth,
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("profile_switch_account_btn"),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Icon(Icons.Default.SwitchAccount, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(
                    text = if (currentUser != null) "Switch / Sign In" else "Sign In",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }

                OutlinedButton(
                  onClick = { showSecuritySheet = true },
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(
                    text = "Security Rules",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis
                  )
                }
              }
            }
          }

          Spacer(modifier = Modifier.height(12.dp))
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
          Spacer(modifier = Modifier.height(10.dp))

          // App Theme & Appearance Section
          val currentThemeMode by viewModel.themeMode.collectAsState()
          val systemInDarkTheme = isSystemInDarkTheme()
          Text(
            text = stringResource(R.string.theme_section_title),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
          )
          Text(
            text = stringResource(R.string.theme_section_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          if (currentThemeMode == AppThemeMode.SYSTEM) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = stringResource(
                if (systemInDarkTheme) R.string.theme_system_following_dark
                else R.string.theme_system_following_light
              ),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.testTag("theme_system_status_hint")
            )
          }
          Spacer(modifier = Modifier.height(8.dp))

          val themeChipColors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
          )
          val fontScale = LocalDensity.current.fontScale
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackThemeChips = maxWidth < 360.dp || fontScale > 1.2f
            if (stackThemeChips) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                FilterChip(
                  selected = currentThemeMode == AppThemeMode.SYSTEM,
                  onClick = { viewModel.setThemeMode(AppThemeMode.SYSTEM) },
                  label = {
                    Text(
                      stringResource(R.string.theme_option_system_default),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.SemiBold,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis
                    )
                  },
                  leadingIcon = {
                    Icon(Icons.Default.SettingsBrightness, contentDescription = null, modifier = Modifier.size(16.dp))
                  },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("theme_system_default_chip"),
                  colors = themeChipColors
                )

                FilterChip(
                  selected = currentThemeMode == AppThemeMode.LIGHT,
                  onClick = { viewModel.setThemeMode(AppThemeMode.LIGHT) },
                  label = {
                    Text(
                      stringResource(R.string.theme_option_light),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.SemiBold,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis
                    )
                  },
                  leadingIcon = {
                    Icon(Icons.Default.LightMode, contentDescription = null, modifier = Modifier.size(16.dp))
                  },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("theme_light_mode_chip"),
                  colors = themeChipColors
                )

                FilterChip(
                  selected = currentThemeMode == AppThemeMode.DARK,
                  onClick = { viewModel.setThemeMode(AppThemeMode.DARK) },
                  label = {
                    Text(
                      stringResource(R.string.theme_option_dark),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.SemiBold,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis
                    )
                  },
                  leadingIcon = {
                    Icon(Icons.Default.DarkMode, contentDescription = null, modifier = Modifier.size(16.dp))
                  },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("theme_dark_mode_chip"),
                  colors = themeChipColors
                )
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                FilterChip(
                  selected = currentThemeMode == AppThemeMode.SYSTEM,
                  onClick = { viewModel.setThemeMode(AppThemeMode.SYSTEM) },
                  label = {
                    Text(
                      stringResource(R.string.theme_option_system_default),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.SemiBold,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis
                    )
                  },
                  leadingIcon = {
                    Icon(Icons.Default.SettingsBrightness, contentDescription = null, modifier = Modifier.size(16.dp))
                  },
                  modifier = Modifier
                    .weight(1.35f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("theme_system_default_chip"),
                  colors = themeChipColors
                )

                FilterChip(
                  selected = currentThemeMode == AppThemeMode.LIGHT,
                  onClick = { viewModel.setThemeMode(AppThemeMode.LIGHT) },
                  label = {
                    Text(
                      stringResource(R.string.theme_option_light),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.SemiBold,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis
                    )
                  },
                  leadingIcon = {
                    Icon(Icons.Default.LightMode, contentDescription = null, modifier = Modifier.size(16.dp))
                  },
                  modifier = Modifier
                    .weight(0.95f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("theme_light_mode_chip"),
                  colors = themeChipColors
                )

                FilterChip(
                  selected = currentThemeMode == AppThemeMode.DARK,
                  onClick = { viewModel.setThemeMode(AppThemeMode.DARK) },
                  label = {
                    Text(
                      stringResource(R.string.theme_option_dark),
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.SemiBold,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis
                    )
                  },
                  leadingIcon = {
                    Icon(Icons.Default.DarkMode, contentDescription = null, modifier = Modifier.size(16.dp))
                  },
                  modifier = Modifier
                    .weight(0.95f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("theme_dark_mode_chip"),
                  colors = themeChipColors
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(12.dp))
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
          Spacer(modifier = Modifier.height(10.dp))

          if (currentUser != null) {
            Button(
              onClick = { viewModel.logout() },
              colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.85f)),
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("profile_logout_btn"),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(Icons.Default.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Sign Out of Session", fontWeight = FontWeight.Bold)
            }
          } else {
            Button(
              onClick = onOpenAuth,
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("profile_signin_btn"),
              shape = RoundedCornerShape(8.dp)
            ) {
              Icon(Icons.Default.Login, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Sign In / Create Account", fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }

    // Connect With Us (Settings section — dynamically fetched from /app_config/social_media)
    if (socialMediaConfig.hasAnyVisibleLink()) {
      item(key = "settings_connect_with_us_section") {
        ConnectWithUsSection(
          config = socialMediaConfig,
          sectionTagPrefix = "settings"
        )
      }
    }

    // Tabs for Personal Activity
    item {
      TabRow(
        selectedTabIndex = selectedTab,
        containerColor = Color.Transparent,
        contentColor = TealPrimary
      ) {
        Tab(
          selected = selectedTab == 0,
          onClick = { viewModel.setProfileSelectedTab(0) },
          text = {
            Text(
              "Saved (${bookmarkedBooks.size + bookmarkedCompetitiveBooks.size + savedPapers.size})",
              style = MaterialTheme.typography.labelMedium,
              maxLines = 2,
              textAlign = TextAlign.Center,
              overflow = TextOverflow.Ellipsis
            )
          }
        )
        Tab(
          selected = selectedTab == 1,
          onClick = { viewModel.setProfileSelectedTab(1) },
          text = {
            Text(
              "Reading (${profile.readingHistory.size})",
              style = MaterialTheme.typography.labelMedium,
              maxLines = 2,
              textAlign = TextAlign.Center,
              overflow = TextOverflow.Ellipsis
            )
          }
        )
        Tab(
          selected = selectedTab == 2,
          onClick = { viewModel.setProfileSelectedTab(2) },
          text = {
            Text(
              "MCQs (${profile.quizHistory.size})",
              style = MaterialTheme.typography.labelMedium,
              maxLines = 2,
              textAlign = TextAlign.Center,
              overflow = TextOverflow.Ellipsis
            )
          }
        )
      }
    }

    if (selectedTab == 0) {
      // Saved Resources (Books & Papers)
      if (bookmarkedBooks.isEmpty() && bookmarkedCompetitiveBooks.isEmpty() && savedPapers.isEmpty()) {
        item {
          Box(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center
          ) {
            Text("No saved bookmarks for this account yet.", color = MaterialTheme.colorScheme.outline)
          }
        }
      } else {
        if (bookmarkedCompetitiveBooks.isNotEmpty()) {
          item {
            Text("Saved Competitive Books (${bookmarkedCompetitiveBooks.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
          }
          items(bookmarkedCompetitiveBooks, key = { "saved_comp_${it.id}" }) { compBook ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onOpenCompetitiveBook(compBook.id) }
                .testTag("profile_saved_competitive_book_${compBook.id}"),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Box(
                  modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(AmberAlert.copy(alpha = 0.16f)),
                  contentAlignment = Alignment.Center
                ) {
                  Icon(Icons.Default.School, contentDescription = null, tint = AmberAlert)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    compBook.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text(
                    "${compBook.author} • ${compBook.edition}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                IconButton(
                  onClick = { viewModel.toggleBookBookmark(compBook.id) },
                  modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                  Icon(Icons.Default.Bookmark, contentDescription = "Remove Competitive Book Bookmark", tint = AmberAlert)
                }
              }
            }
          }
        }
        if (bookmarkedBooks.isNotEmpty()) {
          item {
            Text("Saved INC Textbooks (${bookmarkedBooks.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
          }
          items(bookmarkedBooks) { book ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onOpenBook(book.id) },
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Box(
                  modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                  contentAlignment = Alignment.Center
                ) {
                  Icon(Icons.Default.Book, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    book.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text("${book.author} • ${book.edition}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                  onClick = { viewModel.toggleBookBookmark(book.id) },
                  modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                  Icon(Icons.Default.Bookmark, contentDescription = "Remove Bookmark", tint = AmberAlert)
                }
              }
            }
          }
        }

        if (savedPapers.isNotEmpty()) {
          item {
            Spacer(modifier = Modifier.height(10.dp))
            Text("Saved Research Papers (${savedPapers.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
          }
          items(savedPapers) { paper ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = paper.hasValidPdf) { onOpenResearchPaper(paper.id) }
                .testTag("profile_saved_paper_${paper.id}"),
              shape = RoundedCornerShape(10.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Box(
                  modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF4F46E5).copy(alpha = 0.15f)),
                  contentAlignment = Alignment.Center
                ) {
                  Icon(Icons.Default.Science, contentDescription = null, tint = Color(0xFF4F46E5))
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    paper.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text(
                    "${paper.authors} (${paper.publicationYear})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                  if (paper.hasValidPdf) {
                    Text(
                      text = "Tap to Read In-App",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.primary,
                      fontWeight = FontWeight.Medium
                    )
                  }
                }
                IconButton(
                  onClick = { viewModel.togglePaperBookmark(paper.id) },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("profile_remove_saved_paper_${paper.id}")
                ) {
                  Icon(Icons.Default.Bookmark, contentDescription = "Remove Bookmark", tint = AmberAlert)
                }
              }
            }
          }
        }
      }
    } else if (selectedTab == 1) {
      // Reading History
      if (profile.readingHistory.isEmpty()) {
        item {
          Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("No reading activity logged for this account yet.", color = MaterialTheme.colorScheme.outline)
          }
        }
      } else {
        items(profile.readingHistory) { item ->
          Card(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .clickable { onOpenBook(item.bookId) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
          ) {
            Column(modifier = Modifier.padding(14.dp)) {
              Text(item.bookTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
              Text("${item.author} • ${item.categoryName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              Spacer(modifier = Modifier.height(8.dp))
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Text(
                  text = "Page ${item.lastPageRead} of ${item.totalPages}",
                  style = MaterialTheme.typography.labelSmall,
                  color = TealPrimary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f)
                )
                Text(
                  text = "${item.progressPercent}% Completed",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  maxLines = 1,
                  softWrap = false
                )
              }
              Spacer(modifier = Modifier.height(4.dp))
              LinearProgressIndicator(
                progress = { item.progressPercent / 100f },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = TealPrimary,
                trackColor = MaterialTheme.colorScheme.primaryContainer
              )
            }
          }
        }
      }
    } else {
      // MCQ Analytics
      if (profile.quizHistory.isEmpty()) {
        item {
          Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("No MCQ tests attempted on this account yet.", color = MaterialTheme.colorScheme.outline)
          }
        }
      } else {
        items(profile.quizHistory) { qh ->
          Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Box(
                modifier = Modifier
                  .size(44.dp)
                  .clip(CircleShape)
                  .background(if (qh.scorePercent >= 75) SageAccent.copy(alpha = 0.15f) else RoseAlert.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
              ) {
                Text(
                  text = "${qh.scorePercent}%",
                  fontWeight = FontWeight.Bold,
                  color = if (qh.scorePercent >= 75) SageAccent else RoseAlert
                )
              }
              Spacer(modifier = Modifier.width(12.dp))
              Column(modifier = Modifier.weight(1f)) {
                Text(qh.subject, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text("${qh.correctAnswers} / ${qh.totalQuestions} Correct • ${qh.dateFormatted}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
        }
      }
    }
  }

  // Security Architecture Sheet
  if (showSecuritySheet) {
    ModalBottomSheet(
      onDismissRequest = { showSecuritySheet = false }
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 20.dp, vertical = 8.dp)
          .verticalScroll(rememberScrollState())
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Icon(Icons.Default.Security, contentDescription = null, tint = TealPrimary)
          Text(
            text = "Firestore Security Rules & Data Privacy",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = NavyDarkText,
            modifier = Modifier.weight(1f)
          )
        }
        Spacer(modifier = Modifier.height(10.dp))

        Text(
          text = "Security rules enforce zero-trust account partitioning across all nursing scholars and faculty:",
          style = MaterialTheme.typography.bodySmall,
          color = SlateMutedText
        )

        Spacer(modifier = Modifier.height(12.dp))

        listOf(
          "Personal Subcollections" to "Paths under /users/{userId} enforce owner-only access (request.auth.uid == userId).",
          "Prevent Role Elevation" to "Registration enforces role != 'admin'. Role promotions can only be executed by administrators.",
          "Book Requests & Privacy" to "Student & teacher requests in /user_feedback are isolated per submitter UID and reviewed exclusively by administrators.",
          "Zero Password Storage" to "Authentication passwords are handled by Firebase Auth cryptography and never persisted in database documents."
        ).forEach { (title, desc) ->
          Surface(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(8.dp)
          ) {
            Column(modifier = Modifier.padding(10.dp)) {
              Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium, color = TealPrimary)
              Text(desc, style = MaterialTheme.typography.bodySmall, color = NavyDarkText)
            }
          }
        }

        Spacer(modifier = Modifier.height(24.dp))
      }
    }
  }

  // Edit Profile Modal Bottom Sheet
  if (showEditProfileDialog) {
    ModalBottomSheet(
      onDismissRequest = {
        if (!isSaving) showEditProfileDialog = false
      },
      containerColor = MaterialTheme.colorScheme.surface,
      tonalElevation = 6.dp
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .navigationBarsPadding()
          .imePadding()
          .padding(horizontal = 20.dp, vertical = 8.dp)
          .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
          ) {
            Icon(Icons.Default.Edit, contentDescription = null, tint = TealPrimary)
            Text(
              text = "Edit Profile",
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
          }
          IconButton(
            onClick = { if (!isSaving) showEditProfileDialog = false },
            enabled = !isSaving,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(Icons.Default.Close, contentDescription = "Close")
          }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Default Standard Avatar
        Box(
          modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(
              Color(currentUser?.role?.badgeColorHex ?: TealPrimary.value.toLong())
            ),
          contentAlignment = Alignment.Center
        ) {
          Text(
            text = userInitials,
            color = Color.White,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
          )
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = "Standard Profile Avatar",
          style = MaterialTheme.typography.labelSmall,
          color = SlateMutedText
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Full Name Field
        OutlinedTextField(
          value = editFullName,
          onValueChange = { editFullName = it },
          label = { Text("Full Name *") },
          modifier = Modifier.fillMaxWidth().testTag("edit_fullname_input"),
          singleLine = true,
          enabled = !isSaving,
          shape = RoundedCornerShape(10.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Institution / College Name Field
        OutlinedTextField(
          value = editInstitution,
          onValueChange = { editInstitution = it },
          label = { Text("College / Institution *") },
          modifier = Modifier.fillMaxWidth().testTag("edit_institution_input"),
          singleLine = true,
          enabled = !isSaving,
          shape = RoundedCornerShape(10.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Course Field
        OutlinedTextField(
          value = editCourse,
          onValueChange = { editCourse = it },
          label = { Text("Course / Department") },
          modifier = Modifier.fillMaxWidth().testTag("edit_course_input"),
          singleLine = true,
          enabled = !isSaving,
          shape = RoundedCornerShape(10.dp)
        )

        // Course Quick Suggestions
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          listOf(
            "B.Sc. Nursing (4-Year / 8-Semester INC)",
            "General Nursing & Midwifery (GNM)",
            "Post Basic B.Sc. Nursing",
            "M.Sc. Nursing",
            "Nursing Faculty & Instruction"
          ).forEach { courseOption ->
            AssistChip(
              onClick = { editCourse = courseOption },
              label = { Text(courseOption, style = MaterialTheme.typography.labelSmall) },
              enabled = !isSaving,
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
          }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Semester Selection: Show all 8 Semesters!
        Column(modifier = Modifier.fillMaxWidth()) {
          Text(
            text = "Semester / Year (INC Curriculum): Semester $editSemester",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = NavyDarkText
          )
          Spacer(modifier = Modifier.height(4.dp))
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            (1..8).forEach { sem ->
              FilterChip(
                selected = editSemester == sem,
                onClick = { editSemester = sem },
                label = { Text("Semester $sem", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) },
                enabled = !isSaving,
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = TealPrimary,
                  selectedLabelColor = Color.White
                ),
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("edit_sem_chip_$sem")
              )
            }
          }
        }

        // Security Notice: Role and Email are protected
        Spacer(modifier = Modifier.height(12.dp))
        Surface(
          color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier.fillMaxWidth()
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = SlateMutedText, modifier = Modifier.size(16.dp))
            Text(
              text = "Role (${currentUser?.role?.label ?: "Student"}) and Email (${currentUser?.email ?: ""}) are protected identity records and cannot be altered here.",
              style = MaterialTheme.typography.labelSmall,
              color = SlateMutedText
            )
          }
        }

        // Error / Success Feedback
        if (!editErrorMessage.isNullOrBlank()) {
          Spacer(modifier = Modifier.height(10.dp))
          Surface(
            color = RoseAlert.copy(alpha = 0.12f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("edit_profile_error_banner")
          ) {
            Text(
              text = editErrorMessage ?: "",
              color = RoseAlert,
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.Medium,
              modifier = Modifier.padding(10.dp)
            )
          }
        }

        if (!editSuccessMessage.isNullOrBlank()) {
          Spacer(modifier = Modifier.height(10.dp))
          Surface(
            color = SageAccent.copy(alpha = 0.15f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = editSuccessMessage ?: "",
              color = SageAccent,
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.padding(10.dp)
            )
          }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Action Buttons: Save Changes and Cancel
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          OutlinedButton(
            onClick = { showEditProfileDialog = false },
            enabled = !isSaving,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .testTag("cancel_edit_profile_btn")
          ) {
            Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis)
          }

          Button(
            onClick = {
              if (editFullName.isBlank()) {
                editErrorMessage = "Full name cannot be blank."
                return@Button
              }
              scope.launch {
                isSaving = true
                editErrorMessage = null
                editSuccessMessage = null
                try {
                  val result = viewModel.updateUserProfile(
                    fullName = editFullName.trim(),
                    institution = editInstitution.trim(),
                    course = editCourse.trim(),
                    semesterOrYear = editSemester
                  )

                  if (result.isSuccess) {
                    editSuccessMessage = "Profile updated successfully!"
                    kotlinx.coroutines.delay(500)
                    showEditProfileDialog = false
                  } else {
                    editErrorMessage = result.exceptionOrNull()?.message ?: "Failed to save profile changes"
                  }
                } catch (e: Exception) {
                  editErrorMessage = e.message ?: "An unexpected error occurred"
                } finally {
                  isSaving = false
                }
              }
            },
            enabled = !isSaving,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .testTag("save_edit_profile_btn")
          ) {
            if (isSaving) {
              CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text("Saving...")
            } else {
              Text(
                "Save Changes",
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        }

        Spacer(modifier = Modifier.height(24.dp))
      }
    }
  }
}

@Composable
fun ProfileStatItem(
  value: String,
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  color: Color,
  modifier: Modifier = Modifier
) {
  Column(
    modifier = modifier.padding(horizontal = 2.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Box(
      modifier = Modifier
        .size(36.dp)
        .clip(CircleShape)
        .background(color.copy(alpha = 0.12f)),
      contentAlignment = Alignment.Center
    ) {
      Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
    }
    Spacer(modifier = Modifier.height(4.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = TextSecondary,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center
    )
  }
}
