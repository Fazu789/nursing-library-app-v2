package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.ui.draw.clip
import com.example.ui.theme.RoseAlert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.components.ConnectWithUsSection
import com.example.ui.components.NursingLogoImage

private data class TeacherDashboardTabItem(
  val title: String,
  val icon: ImageVector,
  val testTag: String
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TeacherDashboardScreen(
  viewModel: NursingViewModel,
  onBack: () -> Unit,
  onOpenNotifications: () -> Unit = { viewModel.navigateTo(ScreenDestination.Notifications) }
) {
  val currentUser by viewModel.currentUser.collectAsState()
  val categories by viewModel.categories.collectAsState()
  val unreadNotificationCount by viewModel.unreadPushNotificationCount.collectAsState()
  val socialMediaConfig by viewModel.socialMediaConfig.collectAsState()

  var selectedTab by remember { mutableStateOf(0) } // 0: Book Requests & Suggestions, 1: Curriculum Hub

  val tabs = remember {
    listOf(
      TeacherDashboardTabItem("Book Requests", Icons.Default.Feedback, "tab_teacher_requests"),
      TeacherDashboardTabItem("Curriculum Hub", Icons.AutoMirrored.Filled.MenuBook, "tab_teacher_curriculum")
    )
  }

  Scaffold(
    topBar = {
      Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
        modifier = Modifier
          .fillMaxWidth()
          .windowInsetsPadding(WindowInsets.statusBars)
      ) {
        BoxWithConstraints(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
        ) {
          val isCompactHeader = maxWidth < 380.dp
          val subtitleText = listOfNotNull(
            currentUser?.fullName?.takeIf { it.isNotBlank() },
            currentUser?.institution?.takeIf { it.isNotBlank() }
          ).joinToString(" • ").ifBlank { "Nursing Faculty Portal" }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            IconButton(
              onClick = onBack,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("teacher_back_btn")
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onSurface
              )
            }

            NursingLogoImage(
              modifier = Modifier.size(if (isCompactHeader) 24.dp else 28.dp),
              showFullBranding = false
            )

            Column(
              modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
              Text(
                text = "Faculty Educator Workspace",
                style = if (isCompactHeader) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("teacher_workspace_title")
              )
              if (isCompactHeader) {
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                  Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.testTag("teacher_faculty_access_badge")
                  ) {
                    Text(
                      text = "Faculty Access",
                      color = MaterialTheme.colorScheme.onSecondaryContainer,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      maxLines = 1,
                      softWrap = false,
                      modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                  }
                }
              } else {
                Text(
                  text = subtitleText,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.primary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }

            // Notification Bell with Unread Badge
            Box {
              IconButton(
                onClick = onOpenNotifications,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("teacher_notification_btn")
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
                    .padding(horizontal = 4.dp)
                    .testTag("teacher_notification_badge"),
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

            if (!isCompactHeader) {
              Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .padding(end = 8.dp)
                  .testTag("teacher_faculty_access_badge")
              ) {
                Text(
                  text = "Faculty Access",
                  color = MaterialTheme.colorScheme.onSecondaryContainer,
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  maxLines = 1,
                  softWrap = false,
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                )
              }
            }
          }
        }
      }
    }
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(padding)
    ) {
      // Equal-Width 2-Tab Bar: Book Requests & Curriculum Hub
      BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val isCompactTabs = maxWidth < 360.dp

        TabRow(
          selectedTabIndex = selectedTab,
          containerColor = MaterialTheme.colorScheme.surface,
          contentColor = MaterialTheme.colorScheme.primary
        ) {
          tabs.forEachIndexed { index, tabItem ->
            val isSelected = selectedTab == index
            Tab(
              selected = isSelected,
              onClick = { selectedTab = index },
              selectedContentColor = MaterialTheme.colorScheme.primary,
              unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier
                .defaultMinSize(minHeight = 64.dp)
                .testTag(tabItem.testTag)
            ) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Icon(
                  imageVector = tabItem.icon,
                  contentDescription = null,
                  modifier = Modifier.size(20.dp)
                )
                Text(
                  text = tabItem.title,
                  style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = if (isCompactTabs) 11.sp else 12.sp,
                    lineHeight = if (isCompactTabs) 14.sp else 16.sp
                  ),
                  fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                  textAlign = TextAlign.Center,
                  maxLines = 2,
                  softWrap = true,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }
          }
        }
      }

      when (selectedTab) {
        0 -> {
          // ================= BOOK REQUESTS & SUGGESTIONS =================
          BookRequestsContent(
            viewModel = viewModel,
            modifier = Modifier.fillMaxSize()
          )
        }

        else -> {
          // ================= CURRICULUM HUB =================
          LazyColumn(
            modifier = Modifier
              .fillMaxSize()
              .windowInsetsPadding(WindowInsets.navigationBars)
              .testTag("teacher_curriculum_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            item {
              Text(
                text = "INC B.Sc. Nursing 2020 Curriculum Framework",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Official semester allocation and competency-based syllabus references.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
              Spacer(modifier = Modifier.height(6.dp))
            }

            items(categories, key = { it.id }) { cat ->
              Card(
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable { viewModel.navigateTo(ScreenDestination.SubjectDetail(cat.id)) },
                shape = RoundedCornerShape(10.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                      Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(4.dp)
                      ) {
                        Text(
                          text = cat.code,
                          style = MaterialTheme.typography.labelSmall,
                          fontWeight = FontWeight.Bold,
                          color = MaterialTheme.colorScheme.onPrimaryContainer,
                          modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                      }
                      Text(
                        text = cat.name,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                      )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                      text = cat.description,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                      horizontalArrangement = Arrangement.spacedBy(4.dp),
                      verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                      cat.semesters.forEach { s ->
                        Surface(
                          color = MaterialTheme.colorScheme.primaryContainer,
                          shape = RoundedCornerShape(4.dp)
                        ) {
                          Text(
                            text = "Sem $s",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                          )
                        }
                      }
                    }
                  }

                  Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = "Open ${cat.name}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }

            if (socialMediaConfig.hasAnyVisibleLink()) {
              item(key = "teacher_connect_with_us_section") {
                Spacer(modifier = Modifier.height(6.dp))
                ConnectWithUsSection(
                  config = socialMediaConfig,
                  sectionTagPrefix = "teacher"
                )
              }
            }
          }
        }
      }
    }
  }
}
