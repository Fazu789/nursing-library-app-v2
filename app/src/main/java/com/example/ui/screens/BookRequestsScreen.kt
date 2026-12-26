package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.*
import com.example.ui.NursingViewModel
import com.example.ui.theme.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookRequestsScreen(
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  BackHandler(onBack = onBackClick)

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "Book Requests & Suggestions",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = "Request missing textbooks or suggest improvements",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("book_requests_back_btn")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back"
            )
          }
        },
        actions = {
          val scope = rememberCoroutineScope()
          IconButton(
            onClick = { scope.launch { viewModel.refreshUserFeedback() } },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("book_requests_refresh_btn")
          ) {
            Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = "Refresh Requests"
            )
          }
        }
      )
    }
  ) { innerPadding ->
    BookRequestsContent(
      viewModel = viewModel,
      modifier = modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(innerPadding)
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BookRequestsContent(
  viewModel: NursingViewModel,
  modifier: Modifier = Modifier
) {
  val currentUser by viewModel.currentUser.collectAsState()
  val categories by viewModel.categories.collectAsState()
  val allFeedback by viewModel.userFeedback.collectAsState()
  val isLoading by viewModel.isLoadingUserFeedback.collectAsState()
  val feedbackError by viewModel.userFeedbackError.collectAsState()

  val coroutineScope = rememberCoroutineScope()

  LaunchedEffect(currentUser?.id, currentUser?.role) {
    if (currentUser != null && (currentUser?.role == UserRole.STUDENT || currentUser?.role == UserRole.TEACHER)) {
      viewModel.refreshUserFeedback()
    }
  }

  val myRequests = remember(allFeedback, currentUser?.id) {
    val uid = currentUser?.id ?: return@remember emptyList()
    allFeedback.filter { it.submittedByUid == uid }
      .sortedByDescending { it.updatedAtMillis ?: it.createdAtMillis ?: 0L }
  }

  var activeSection by remember { mutableStateOf(0) } // 0 = New Request Form, 1 = My Requests
  var selectedType by remember { mutableStateOf(FeedbackType.MISSING_BOOK) }

  // Form fields
  var titleInput by remember { mutableStateOf("") }
  var authorInput by remember { mutableStateOf("") }
  var selectedSubject by remember {
    mutableStateOf(categories.firstOrNull()?.name ?: "Nursing Foundation I and II")
  }
  LaunchedEffect(categories) {
    if (categories.isNotEmpty() && categories.none { it.name == selectedSubject } && selectedSubject != "Other Nursing Subject") {
      selectedSubject = categories.first().name
    }
  }
  var subjectDropdownExpanded by remember { mutableStateOf(false) }
  var selectedSemester by remember { mutableStateOf<Int?>(null) }
  var selectedSuggestionCategory by remember { mutableStateOf(SuggestionCategory.APP_IMPROVEMENT) }
  var descriptionInput by remember { mutableStateOf("") }

  var isSubmitting by remember { mutableStateOf(false) }
  var formError by remember { mutableStateOf<String?>(null) }
  var formSuccessMessage by remember { mutableStateOf<String?>(null) }

  val isAuthorizedSubmitter = currentUser != null &&
    currentUser?.isActive == true &&
    (currentUser?.role == UserRole.STUDENT || currentUser?.role == UserRole.TEACHER)

  if (!isAuthorizedSubmitter) {
    Box(
      modifier = modifier
        .fillMaxSize()
        .padding(24.dp),
      contentAlignment = Alignment.Center
    ) {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
      ) {
        Column(
          modifier = Modifier.padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Outlined.Feedback,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(44.dp)
          )
          Text(
            text = "Student & Teacher Requests",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
          )
          Text(
            text = if (currentUser?.role == UserRole.ADMIN) {
              "Administrators review and respond to requests inside Admin Portal → Student & Teacher Suggestions."
            } else {
              "Please sign in with an active Student or Teacher account to submit book requests and suggestions."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
          )
        }
      }
    }
    return
  }

  Column(modifier = modifier.fillMaxSize()) {
    // Sub-section switcher: Submit Request | My Requests (N)
    Surface(
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 1.dp,
      modifier = Modifier.fillMaxWidth()
    ) {
      BoxWithConstraints(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 10.dp)
      ) {
        val stackSwitcher = maxWidth < 340.dp
        if (stackSwitcher) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            FilterChip(
              selected = activeSection == 0,
              onClick = { activeSection = 0 },
              label = {
                Text(
                  text = "Submit Request",
                  fontWeight = FontWeight.Bold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              },
              leadingIcon = {
                Icon(
                  imageVector = Icons.Default.EditNote,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp)
                )
              },
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("feedback_tab_submit"),
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
              )
            )
            FilterChip(
              selected = activeSection == 1,
              onClick = { activeSection = 1 },
              label = {
                Text(
                  text = "My Requests (${myRequests.size})",
                  fontWeight = FontWeight.Bold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              },
              leadingIcon = {
                Icon(
                  imageVector = Icons.Default.TrackChanges,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp)
                )
              },
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("feedback_tab_my_requests"),
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
              )
            )
          }
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            FilterChip(
              selected = activeSection == 0,
              onClick = { activeSection = 0 },
              label = {
                Text(
                  text = "Submit Request",
                  fontWeight = FontWeight.Bold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              },
              leadingIcon = {
                Icon(
                  imageVector = Icons.Default.EditNote,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp)
                )
              },
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("feedback_tab_submit"),
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
              )
            )

            FilterChip(
              selected = activeSection == 1,
              onClick = { activeSection = 1 },
              label = {
                Text(
                  text = "My Requests (${myRequests.size})",
                  fontWeight = FontWeight.Bold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              },
              leadingIcon = {
                Icon(
                  imageVector = Icons.Default.TrackChanges,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp)
                )
              },
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("feedback_tab_my_requests"),
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
              )
            )
          }
        }
      }
    }

    if (activeSection == 0) {
      // ================= REQUEST & SUGGESTION FORM =================
      Column(
        modifier = Modifier
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .imePadding()
          .windowInsetsPadding(WindowInsets.navigationBars)
          .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
      ) {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 680.dp),
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        ) {
          Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Box(
                modifier = Modifier
                  .size(40.dp)
                  .clip(CircleShape)
                  .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
              ) {
                Icon(
                  imageVector = if (selectedType == FeedbackType.MISSING_BOOK) {
                    Icons.AutoMirrored.Filled.MenuBook
                  } else {
                    Icons.Default.Lightbulb
                  },
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
              }
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Book Requests & Suggestions",
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = "Request missing INC nursing books or share feedback with administrators.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }

            // Type Selector: Missing Book vs Suggestion
            Text(
              text = "Request Type *",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
              val stackTypes = maxWidth < 320.dp
              if (stackTypes) {
                Column(
                  modifier = Modifier.fillMaxWidth(),
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  FilterChip(
                    selected = selectedType == FeedbackType.MISSING_BOOK,
                    enabled = !isSubmitting,
                    onClick = {
                      selectedType = FeedbackType.MISSING_BOOK
                      formError = null
                      formSuccessMessage = null
                    },
                    label = { Text("Missing Book", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                      Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("feedback_type_missing_book"),
                    colors = FilterChipDefaults.filterChipColors(
                      selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                      selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                      selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                  )
                  FilterChip(
                    selected = selectedType == FeedbackType.SUGGESTION,
                    enabled = !isSubmitting,
                    onClick = {
                      selectedType = FeedbackType.SUGGESTION
                      formError = null
                      formSuccessMessage = null
                    },
                    label = { Text("Suggestion", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                      Icon(Icons.Default.Lightbulb, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier
                      .fillMaxWidth()
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("feedback_type_suggestion"),
                    colors = FilterChipDefaults.filterChipColors(
                      selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                      selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                      selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                  )
                }
              } else {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  FilterChip(
                    selected = selectedType == FeedbackType.MISSING_BOOK,
                    enabled = !isSubmitting,
                    onClick = {
                      selectedType = FeedbackType.MISSING_BOOK
                      formError = null
                      formSuccessMessage = null
                    },
                    label = { Text("Missing Book", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                      Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier
                      .weight(1f)
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("feedback_type_missing_book"),
                    colors = FilterChipDefaults.filterChipColors(
                      selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                      selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                      selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                  )

                  FilterChip(
                    selected = selectedType == FeedbackType.SUGGESTION,
                    enabled = !isSubmitting,
                    onClick = {
                      selectedType = FeedbackType.SUGGESTION
                      formError = null
                      formSuccessMessage = null
                    },
                    label = { Text("Suggestion", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                      Icon(Icons.Default.Lightbulb, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier
                      .weight(1f)
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("feedback_type_suggestion"),
                    colors = FilterChipDefaults.filterChipColors(
                      selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                      selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                      selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                  )
                }
              }
            }

            // Title input
            OutlinedTextField(
              value = titleInput,
              onValueChange = {
                titleInput = it
                formError = null
                formSuccessMessage = null
              },
              label = {
                Text(
                  if (selectedType == FeedbackType.MISSING_BOOK) "Book Title *" else "Suggestion Title *"
                )
              },
              placeholder = {
                Text(
                  if (selectedType == FeedbackType.MISSING_BOOK) {
                    "e.g. Textbook of Pediatric Nursing (Parul Datta)"
                  } else {
                    "e.g. Add OSCE skills timer or semester bookmarks filter"
                  }
                )
              },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("feedback_title_input"),
              singleLine = true,
              enabled = !isSubmitting,
              shape = RoundedCornerShape(10.dp)
            )

            if (selectedType == FeedbackType.MISSING_BOOK) {
              // Author (Optional)
              OutlinedTextField(
                value = authorInput,
                onValueChange = {
                  authorInput = it
                  formError = null
                },
                label = { Text("Author (Optional)") },
                placeholder = { Text("e.g. Parul Datta, B.T. Basavanthappa") },
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("feedback_author_input"),
                singleLine = true,
                enabled = !isSubmitting,
                shape = RoundedCornerShape(10.dp)
              )

              // INC Nursing Subject (Required)
              ExposedDropdownMenuBox(
                expanded = subjectDropdownExpanded,
                onExpandedChange = { if (!isSubmitting) subjectDropdownExpanded = it },
                modifier = Modifier.fillMaxWidth()
              ) {
                OutlinedTextField(
                  value = selectedSubject,
                  onValueChange = {},
                  readOnly = true,
                  label = { Text("INC Nursing Subject *") },
                  trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = subjectDropdownExpanded)
                  },
                  modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = !isSubmitting)
                    .fillMaxWidth()
                    .testTag("feedback_subject_dropdown"),
                  shape = RoundedCornerShape(10.dp)
                )
                ExposedDropdownMenu(
                  expanded = subjectDropdownExpanded,
                  onDismissRequest = { subjectDropdownExpanded = false }
                ) {
                  categories.forEach { cat ->
                    DropdownMenuItem(
                      text = { Text("${cat.code} - ${cat.name}") },
                      onClick = {
                        selectedSubject = cat.name
                        subjectDropdownExpanded = false
                        formError = null
                      }
                    )
                  }
                  DropdownMenuItem(
                    text = { Text("Other Nursing Subject") },
                    onClick = {
                      selectedSubject = "Other Nursing Subject"
                      subjectDropdownExpanded = false
                      formError = null
                    }
                  )
                }
              }

              // Semester (1-8, Optional)
              Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                  text = "Semester (1–8, Optional)${selectedSemester?.let { " • Selected: Sem $it" } ?: " • Not selected"}",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  (1..8).forEach { sem ->
                    val isSelected = selectedSemester == sem
                    FilterChip(
                      selected = isSelected,
                      enabled = !isSubmitting,
                      onClick = {
                        selectedSemester = if (isSelected) null else sem
                      },
                      label = {
                        Text("Sem $sem", fontWeight = FontWeight.Bold)
                      },
                      modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("feedback_semester_chip_$sem"),
                      colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                      )
                    )
                  }
                }
              }
            } else {
              // Suggestion Category
              Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                  text = "Category *",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  SuggestionCategory.values().forEach { cat ->
                    val isSelected = selectedSuggestionCategory == cat
                    FilterChip(
                      selected = isSelected,
                      enabled = !isSubmitting,
                      onClick = {
                        selectedSuggestionCategory = cat
                        formError = null
                      },
                      label = { Text(cat.label, fontWeight = FontWeight.SemiBold) },
                      modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("feedback_category_${cat.name}"),
                      colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                      )
                    )
                  }
                }
              }
            }

            // Description / Additional details
            OutlinedTextField(
              value = descriptionInput,
              onValueChange = {
                descriptionInput = it
                formError = null
                formSuccessMessage = null
              },
              label = {
                Text(
                  if (selectedType == FeedbackType.MISSING_BOOK) {
                    "Additional Details (Optional)"
                  } else {
                    "Description *"
                  }
                )
              },
              placeholder = {
                Text(
                  if (selectedType == FeedbackType.MISSING_BOOK) {
                    "Edition, publisher, or specific chapters needed (optional)."
                  } else {
                    "Describe your suggestion clearly so administrators can review it."
                  }
                )
              },
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 104.dp)
                .testTag("feedback_description_input"),
              minLines = 3,
              maxLines = 6,
              enabled = !isSubmitting,
              shape = RoundedCornerShape(10.dp)
            )

            AnimatedVisibility(visible = formError != null) {
              Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("feedback_error_banner")
              ) {
                Row(
                  modifier = Modifier.padding(10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp)
                  )
                  Text(
                    text = formError ?: "",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                  )
                }
              }
            }

            AnimatedVisibility(visible = formSuccessMessage != null) {
              Surface(
                color = SageAccent.copy(alpha = 0.14f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, SageAccent.copy(alpha = 0.45f)),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("feedback_success_banner")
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
                      imageVector = Icons.Default.CheckCircle,
                      contentDescription = null,
                      tint = SageAccent,
                      modifier = Modifier.size(18.dp)
                    )
                    Text(
                      text = formSuccessMessage ?: "",
                      color = SageAccent,
                      style = MaterialTheme.typography.bodySmall,
                      fontWeight = FontWeight.Bold
                    )
                  }
                  TextButton(
                    onClick = { activeSection = 1 },
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("feedback_view_my_requests_btn")
                  ) {
                    Text("Track Status in My Requests", fontWeight = FontWeight.Bold)
                  }
                }
              }
            }

            Button(
              onClick = {
                if (isSubmitting) return@Button
                if (titleInput.isBlank()) {
                  formError = if (selectedType == FeedbackType.MISSING_BOOK) {
                    "Book title is required."
                  } else {
                    "Suggestion title is required."
                  }
                  return@Button
                }
                if (selectedType == FeedbackType.MISSING_BOOK && selectedSubject.isBlank()) {
                  formError = "INC Nursing subject is required."
                  return@Button
                }
                if (selectedType == FeedbackType.SUGGESTION && descriptionInput.isBlank()) {
                  formError = "Please enter a description for your suggestion."
                  return@Button
                }

                isSubmitting = true
                formError = null
                formSuccessMessage = null
                coroutineScope.launch {
                  val res = viewModel.submitUserFeedbackSuspend(
                    type = selectedType,
                    title = titleInput,
                    author = if (selectedType == FeedbackType.MISSING_BOOK) authorInput else null,
                    subject = if (selectedType == FeedbackType.MISSING_BOOK) selectedSubject else null,
                    semester = if (selectedType == FeedbackType.MISSING_BOOK) selectedSemester else null,
                    category = if (selectedType == FeedbackType.SUGGESTION) selectedSuggestionCategory.label else null,
                    description = descriptionInput
                  )
                  isSubmitting = false
                  if (res.isSuccess) {
                    val saved = res.getOrThrow()
                    formSuccessMessage = "Submitted \"${saved.title}\" (${saved.status.label})."
                    titleInput = ""
                    authorInput = ""
                    selectedSemester = null
                    descriptionInput = ""
                  } else {
                    formError = res.exceptionOrNull()?.message
                      ?: "Failed to submit request. Please try again."
                  }
                }
              },
              enabled = !isSubmitting,
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("feedback_submit_btn"),
              shape = RoundedCornerShape(10.dp)
            ) {
              if (isSubmitting) {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  color = MaterialTheme.colorScheme.onPrimary,
                  strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Submitting...", fontWeight = FontWeight.Bold)
              } else {
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.Send,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = if (selectedType == FeedbackType.MISSING_BOOK) {
                    "Submit Book Request"
                  } else {
                    "Submit Suggestion"
                  },
                  fontWeight = FontWeight.Bold
                )
              }
            }
          }
        }
      }
    } else {
      // ================= MY REQUESTS TRACKING LIST =================
      LazyColumn(
        modifier = Modifier
          .fillMaxSize()
          .windowInsetsPadding(WindowInsets.navigationBars)
          .testTag("my_feedback_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        feedbackError?.let { err ->
          item {
            Card(
              modifier = Modifier.fillMaxWidth().testTag("my_feedback_error_card"),
              shape = RoundedCornerShape(12.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
              Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Text(
                  text = "Unable to sync your requests",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                  text = err,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer
                )
                OutlinedButton(
                  onClick = { coroutineScope.launch { viewModel.refreshUserFeedback() } },
                  modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                  Text("Retry")
                }
              }
            }
          }
        }

        if (isLoading && myRequests.isEmpty()) {
          item {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(32.dp),
              contentAlignment = Alignment.Center
            ) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                  text = "Loading your requests...",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        } else if (myRequests.isEmpty()) {
          item {
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .testTag("my_feedback_empty_state"),
              color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
              shape = RoundedCornerShape(14.dp),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
              Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Icon(
                  imageVector = Icons.Outlined.Inbox,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(44.dp)
                )
                Text(
                  text = "No requests or suggestions yet",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = "Request a missing INC textbook or submit an app improvement idea to track its status here.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  textAlign = TextAlign.Center
                )
                Button(
                  onClick = { activeSection = 0 },
                  modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                  Text("Create Request")
                }
              }
            }
          }
        } else {
          items(myRequests, key = { it.id }) { fb ->
            UserFeedbackItemCard(feedback = fb)
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserFeedbackItemCard(
  feedback: UserFeedback
) {
  val (statusBg, statusFg) = feedbackStatusColors(feedback.status)
  val formattedDate = remember(feedback.createdAtMillis) {
    feedback.createdAtMillis?.let { millis ->
      SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(millis))
    } ?: "Submitted"
  }

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("feedback_card_${feedback.id}"),
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          shape = RoundedCornerShape(6.dp)
        ) {
          Text(
            text = feedback.type.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }

        Surface(
          color = statusBg,
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.testTag("feedback_status_badge_${feedback.id}")
        ) {
          Text(
            text = feedback.status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = statusFg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }
      }

      Text(
        text = feedback.title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
      )

      if (feedback.type == FeedbackType.MISSING_BOOK) {
        val metaParts = buildList {
          feedback.subject?.let { add(it) }
          feedback.author?.let { add("Author: $it") }
          feedback.semester?.let { add("Sem $it") }
        }
        if (metaParts.isNotEmpty()) {
          Text(
            text = metaParts.joinToString(" • "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium
          )
        }
      } else {
        feedback.category?.let { cat ->
          Text(
            text = "Category: $cat",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium
          )
        }
      }

      if (feedback.description.isNotBlank()) {
        Text(
          text = feedback.description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }

      Text(
        text = "Submitted: $formattedDate",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )

      if (!feedback.adminRemarks.isNullOrBlank()) {
        val replyUpdatedLabel = remember(feedback.updatedAtMillis) {
          feedback.updatedAtMillis?.let { millis ->
            SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(millis))
          }
        }
        Surface(
          color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("feedback_admin_remarks_${feedback.id}")
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = "Administrator Reply",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
              )
              if (replyUpdatedLabel != null) {
                Text(
                  text = replyUpdatedLabel,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                )
              }
            }
            Text(
              text = feedback.adminRemarks,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onPrimaryContainer
            )
          }
        }
      }

      if (feedback.status == FeedbackStatus.RESOLVED) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.testTag("feedback_resolved_indicator_${feedback.id}")
        ) {
          Icon(
            imageVector = Icons.Default.TaskAlt,
            contentDescription = null,
            tint = SageAccent,
            modifier = Modifier.size(16.dp)
          )
          Text(
            text = "Marked as Resolved by Administrator",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = SageAccent
          )
        }
      }
    }
  }
}

@Composable
internal fun feedbackStatusColors(status: FeedbackStatus): Pair<Color, Color> {
  return when (status) {
    FeedbackStatus.PENDING -> AmberAlert.copy(alpha = 0.16f) to AmberAlert
    FeedbackStatus.REVIEWED -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    FeedbackStatus.APPROVED -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    FeedbackStatus.REJECTED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    FeedbackStatus.RESOLVED -> SageAccent.copy(alpha = 0.16f) to SageAccent
  }
}
