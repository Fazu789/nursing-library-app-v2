package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.example.data.CompetitiveBook
import com.example.data.CompetitiveBookInput
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveBooksCatalog
import com.example.data.CompetitiveExamCategory
import com.example.data.DriveAccessibilityResult
import com.example.data.GoogleDriveLinkHelper
import com.example.data.PdfVerificationStatus
import com.example.ui.NursingViewModel
import com.example.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Dedicated Admin Portal management screen for Competitive Exam Preparation Books
 * (`/competitive_books`) and dynamic Exam Categories (`/competitive_exam_categories`).
 *
 * Strictly restricted to verified active administrators.
 * Supports Draft -> Published workflow, live Google Drive PDF verification, cover image URLs,
 * multi-category assignment, search/filter, delete confirmation, and dynamic category CRUD.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminCompetitiveBooksSection(
  viewModel: NursingViewModel,
  onOpenPdf: (String) -> Unit,
  onActionMessage: (String) -> Unit = {},
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult,
  modifier: Modifier = Modifier,
  onActionFeedback: ((String, Boolean) -> Unit)? = null
) {
  fun emitFeedback(message: String, isError: Boolean) {
    if (onActionFeedback != null) {
      onActionFeedback(message, isError)
    } else {
      onActionMessage(message)
    }
  }
  val allBooks by viewModel.competitiveBooks.collectAsState()
  val isLoading by viewModel.isLoadingCompetitiveBooks.collectAsState()
  val loadError by viewModel.competitiveBooksError.collectAsState()
  val allCategories by viewModel.competitiveExamCategories.collectAsState()
  val coroutineScope = rememberCoroutineScope()
  val context = LocalContext.current

  var searchQuery by remember { mutableStateOf("") }
  var statusFilter by remember { mutableStateOf<CompetitiveBookStatus?>(null) }
  var categoryFilterId by remember { mutableStateOf<String?>(null) }

  var showEditorDialog by remember { mutableStateOf(false) }
  var editingBook by remember { mutableStateOf<CompetitiveBook?>(null) }
  var pendingCreateBookId by remember { mutableStateOf<String?>(null) }
  var isSavingBook by remember { mutableStateOf(false) }
  var savingBookStatus by remember { mutableStateOf<CompetitiveBookStatus?>(null) }
  var editorSaveError by remember { mutableStateOf<String?>(null) }
  var actionErrorBanner by remember { mutableStateOf<String?>(null) }
  var togglingStatusBookId by remember { mutableStateOf<String?>(null) }
  var pendingDeleteBook by remember { mutableStateOf<CompetitiveBook?>(null) }
  var isDeletingBook by remember { mutableStateOf(false) }
  var deleteBookError by remember { mutableStateOf<String?>(null) }
  var showCategoriesDialog by remember { mutableStateOf(false) }
  var deletingCategoryId by remember { mutableStateOf<String?>(null) }
  var categoryActionError by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(Unit) {
    viewModel.refreshCompetitiveBooks()
    viewModel.refreshCompetitiveExamCategories()
  }

  val publishedCount = remember(allBooks) { allBooks.count { it.isPublished } }
  val draftCount = remember(allBooks) { allBooks.count { it.isDraft } }
  val activeCategories = remember(allCategories) { CompetitiveBooksCatalog.activeCategories(allCategories) }
  val potentialDuplicateIds = remember(allBooks) { CompetitiveBooksCatalog.findPotentialDuplicateIds(allBooks) }

  val filteredBooks = remember(allBooks, searchQuery, statusFilter, categoryFilterId, allCategories) {
    val q = searchQuery.trim()
    allBooks.filter { book ->
      val matchesStatus = when (statusFilter) {
        null -> true
        CompetitiveBookStatus.PUBLISHED -> book.isPublished
        CompetitiveBookStatus.DRAFT -> book.isDraft
      }
      val matchesCategory = categoryFilterId == null || book.examCategoryIds.contains(categoryFilterId)
      val matchesSearch = q.isEmpty() ||
        book.title.contains(q, ignoreCase = true) ||
        book.author.contains(q, ignoreCase = true) ||
        book.edition.contains(q, ignoreCase = true) ||
        book.publisher.contains(q, ignoreCase = true) ||
        CompetitiveBooksCatalog.resolveCategoryNames(book.examCategoryIds, allCategories)
          .any { it.contains(q, ignoreCase = true) }
      matchesStatus && matchesCategory && matchesSearch
    }
  }

  if (showEditorDialog) {
    AdminCompetitiveBookEditorDialog(
      existingBook = editingBook,
      availableCategories = activeCategories,
      isSaving = isSavingBook,
      savingStatus = savingBookStatus,
      externalError = editorSaveError,
      onClearExternalError = { editorSaveError = null },
      onVerifyDriveLink = onVerifyDriveLink,
      onDismiss = {
        if (!isSavingBook) {
          showEditorDialog = false
          editingBook = null
          pendingCreateBookId = null
          editorSaveError = null
        }
      },
      onSave = { input, existingId ->
        if (isSavingBook) return@AdminCompetitiveBookEditorDialog
        isSavingBook = true
        savingBookStatus = input.status
        editorSaveError = null
        actionErrorBanner = null
        val createRequestId = if (existingId == null) {
          pendingCreateBookId ?: "comp_book_${System.currentTimeMillis()}_${(1000..9999).random()}".also {
            pendingCreateBookId = it
          }
        } else {
          null
        }
        coroutineScope.launch {
          val result = try {
            if (existingId == null) {
              viewModel.createCompetitiveBookSuspend(input, requestedId = createRequestId)
            } else {
              viewModel.updateCompetitiveBookSuspend(existingId, input)
            }
          } catch (ce: CancellationException) {
            throw ce
          } catch (e: Exception) {
            Result.failure(e)
          } finally {
            isSavingBook = false
            savingBookStatus = null
          }
          result.fold(
            onSuccess = { saved ->
              val expectedPublished = input.status == CompetitiveBookStatus.PUBLISHED
              val confirmedMatches =
                (existingId == null || saved.id == existingId.trim()) &&
                  saved.status == input.status &&
                  saved.isPublishedFlag == expectedPublished &&
                  saved.isPublished == expectedPublished
              if (!confirmedMatches) {
                val msg = "Server confirmation mismatch for \"${saved.title}\" (ID: ${saved.id}): " +
                  "expected status=${input.status.name}/isPublished=$expectedPublished, " +
                  "got status=${saved.status.name}/isPublished=${saved.isPublishedFlag}."
                editorSaveError = msg
                actionErrorBanner = msg
                emitFeedback(msg, true)
                return@fold
              }
              editorSaveError = null
              actionErrorBanner = null
              showEditorDialog = false
              editingBook = null
              pendingCreateBookId = null
              val actionWord = if (saved.isPublished) "published" else "saved as draft"
              emitFeedback("Competitive book \"${saved.title}\" $actionWord successfully.", false)
            },
            onFailure = { err ->
              val msg = err.message ?: "Failed to save competitive book."
              editorSaveError = msg
              actionErrorBanner = msg
              emitFeedback(msg, true)
            }
          )
        }
      }
    )
  }

  pendingDeleteBook?.let { target ->
    AlertDialog(
      onDismissRequest = {
        if (!isDeletingBook) {
          pendingDeleteBook = null
          deleteBookError = null
        }
      },
      modifier = Modifier.testTag("admin_confirm_delete_comp_book_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.DeleteForever,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.error
        )
      },
      title = { Text("Delete Competitive Book?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            "Permanently delete \"${target.title}\" by ${target.author} from Competitive Books? This removes the Firestore record (your file in Google Drive is unaffected)."
          )
          if (isDeletingBook) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.testTag("admin_delete_comp_book_progress")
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
              modifier = Modifier.fillMaxWidth().testTag("admin_delete_comp_book_error")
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
            actionErrorBanner = null
            coroutineScope.launch {
              val deleteResult = try {
                viewModel.deleteCompetitiveBookSuspend(targetId, context)
              } catch (ce: CancellationException) {
                throw ce
              } catch (e: Exception) {
                Result.failure(e)
              } finally {
                isDeletingBook = false
              }
              deleteResult.fold(
                onSuccess = {
                  deleteBookError = null
                  actionErrorBanner = null
                  pendingDeleteBook = null
                  emitFeedback("Deleted \"$targetTitle\" from Competitive Books.", false)
                },
                onFailure = { err ->
                  val msg = err.message ?: "Failed to delete competitive book. Please tap Retry."
                  deleteBookError = msg
                  actionErrorBanner = msg
                  emitFeedback(msg, true)
                }
              )
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("admin_confirm_delete_comp_book_btn")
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

  if (showCategoriesDialog) {
    AdminCompetitiveCategoriesDialog(
      categories = allCategories,
      deletingCategoryId = deletingCategoryId,
      externalError = categoryActionError,
      onDismiss = {
        if (deletingCategoryId == null) {
          showCategoriesDialog = false
          categoryActionError = null
        }
      },
      onSaveCategory = { name, shortLabel, description, sortOrder, isActive, existingId ->
        categoryActionError = null
        coroutineScope.launch {
          viewModel.saveCompetitiveExamCategorySuspend(
            name = name,
            shortLabel = shortLabel,
            description = description,
            sortOrder = sortOrder,
            isActive = isActive,
            existingId = existingId
          ).fold(
            onSuccess = { saved ->
              emitFeedback("Saved exam category \"${saved.name}\".", false)
            },
            onFailure = { err ->
              val msg = err.message ?: "Failed saving exam category."
              categoryActionError = msg
              emitFeedback(msg, true)
            }
          )
        }
      },
      onDeleteCategory = { cat ->
        deletingCategoryId = cat.id
        categoryActionError = null
        coroutineScope.launch {
          viewModel.deleteCompetitiveExamCategorySuspend(cat.id).fold(
            onSuccess = {
              deletingCategoryId = null
              categoryActionError = null
              emitFeedback("Deleted custom category \"${cat.name}\".", false)
            },
            onFailure = { err ->
              deletingCategoryId = null
              val msg = err.message ?: "Failed deleting category. Please tap Retry."
              categoryActionError = msg
              emitFeedback(msg, true)
            }
          )
        }
      }
    )
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("admin_competitive_books_section"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // Header & Actions
    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
      ) {
        Column(
          modifier = Modifier.padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Manage Competitive Books",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = "Published: $publishedCount • Drafts: $draftCount • Exam Categories: ${activeCategories.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            IconButton(
              onClick = {
                coroutineScope.launch {
                  viewModel.refreshCompetitiveBooks()
                  viewModel.refreshCompetitiveExamCategories()
                }
              },
              modifier = Modifier.testTag("admin_comp_books_refresh_btn")
            ) {
              Icon(Icons.Default.Refresh, contentDescription = "Refresh Competitive Books")
            }
          }

          val headerFontScale = LocalDensity.current.fontScale
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth < 340.dp || headerFontScale >= 1.4f) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Button(
                  onClick = {
                    editingBook = null
                    pendingCreateBookId = null
                    editorSaveError = null
                    showEditorDialog = true
                  },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_add_competitive_book_btn"),
                  shape = RoundedCornerShape(10.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                  Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Add Book", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
                OutlinedButton(
                  onClick = { showCategoriesDialog = true },
                  modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_manage_comp_categories_btn"),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(Icons.Default.Category, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Exam Categories", fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                }
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Button(
                  onClick = {
                    editingBook = null
                    pendingCreateBookId = null
                    editorSaveError = null
                    showEditorDialog = true
                  },
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_add_competitive_book_btn"),
                  shape = RoundedCornerShape(10.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                  Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Add Book", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
                OutlinedButton(
                  onClick = { showCategoriesDialog = true },
                  modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_manage_comp_categories_btn"),
                  shape = RoundedCornerShape(10.dp)
                ) {
                  Icon(Icons.Default.Category, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Exam Categories", fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                }
              }
            }
          }
        }
      }
    }

    if (!loadError.isNullOrBlank()) {
      item {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_comp_books_error_banner")
        ) {
          Row(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = loadError.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f)
            )
            TextButton(
              onClick = {
                coroutineScope.launch {
                  viewModel.refreshCompetitiveBooks()
                  viewModel.refreshCompetitiveExamCategories()
                }
              },
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
              Text("Retry", fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }

    if (!actionErrorBanner.isNullOrBlank()) {
      item {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_comp_books_action_error_banner")
        ) {
          Row(
            modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = actionErrorBanner.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f)
            )
            IconButton(
              onClick = { actionErrorBanner = null },
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Dismiss error",
                tint = MaterialTheme.colorScheme.onErrorContainer
              )
            }
          }
        }
      }
    }

    // Search & Filters
    item {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = searchQuery,
          onValueChange = { searchQuery = it },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_comp_search_input"),
          placeholder = { Text("Search competitive books by title, author, exam…") },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
          trailingIcon = {
            if (searchQuery.isNotEmpty()) {
              IconButton(onClick = { searchQuery = "" }) {
                Icon(Icons.Default.Close, contentDescription = "Clear")
              }
            }
          },
          singleLine = true,
          shape = RoundedCornerShape(12.dp)
        )

        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          FilterChip(
            selected = statusFilter == null,
            onClick = { statusFilter = null },
            label = { Text("All (${allBooks.size})") },
            modifier = Modifier.testTag("admin_comp_status_all")
          )
          FilterChip(
            selected = statusFilter == CompetitiveBookStatus.PUBLISHED,
            onClick = {
              statusFilter = if (statusFilter == CompetitiveBookStatus.PUBLISHED) null else CompetitiveBookStatus.PUBLISHED
            },
            label = { Text("Published ($publishedCount)") },
            modifier = Modifier.testTag("admin_comp_status_published")
          )
          FilterChip(
            selected = statusFilter == CompetitiveBookStatus.DRAFT,
            onClick = {
              statusFilter = if (statusFilter == CompetitiveBookStatus.DRAFT) null else CompetitiveBookStatus.DRAFT
            },
            label = { Text("Draft ($draftCount)") },
            modifier = Modifier.testTag("admin_comp_status_draft")
          )
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          item {
            FilterChip(
              selected = categoryFilterId == null,
              onClick = { categoryFilterId = null },
              label = { Text("All Exams") }
            )
          }
          items(activeCategories, key = { it.id }) { cat ->
            FilterChip(
              selected = categoryFilterId == cat.id,
              onClick = { categoryFilterId = if (categoryFilterId == cat.id) null else cat.id },
              label = { Text(cat.shortLabel) }
            )
          }
        }
      }
    }

    if (isLoading && allBooks.isEmpty()) {
      item {
        Box(
          modifier = Modifier.fillMaxWidth().padding(32.dp),
          contentAlignment = Alignment.Center
        ) {
          CircularProgressIndicator(color = TealPrimary)
        }
      }
    } else if (filteredBooks.isEmpty()) {
      item {
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_comp_books_empty_card"),
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
        ) {
          Column(
            modifier = Modifier.padding(24.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Icon(Icons.Default.School, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
              text = if (allBooks.isEmpty()) "No competitive books added yet" else "No competitive books match the selected filters",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "Tap Add Book above to save a draft or publish your first nursing competitive exam guide.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    } else {
      items(filteredBooks, key = { it.id }) { book ->
        val catNames = remember(book.examCategoryIds, allCategories) {
          CompetitiveBooksCatalog.resolveCategoryNames(book.examCategoryIds, allCategories)
        }
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_comp_book_card_${book.id}"),
          shape = RoundedCornerShape(14.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalAlignment = Alignment.Top
            ) {
              CompetitiveBookCoverView(book = book, width = 56.dp, height = 80.dp, cornerRadius = 8.dp)
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Surface(
                    color = if (book.isPublished) SageAccent.copy(alpha = 0.16f) else AmberAlert.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp)
                  ) {
                    Text(
                      text = if (book.isPublished) "PUBLISHED" else "DRAFT",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = if (book.isPublished) SageAccent else AmberAlert,
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                  }
                  Surface(
                    color = if (book.isPdfVerified) TealPrimary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp)
                  ) {
                    Text(
                      text = book.verificationStatus.label,
                      style = MaterialTheme.typography.labelSmall,
                      color = if (book.isPdfVerified) TealPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                  if (book.hasStatusConsistencyMismatch) {
                    Surface(
                      color = MaterialTheme.colorScheme.errorContainer,
                      shape = RoundedCornerShape(6.dp),
                      modifier = Modifier.testTag("admin_comp_book_mismatch_${book.id}")
                    ) {
                      Text(
                        text = "Status mismatch",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                      )
                    }
                  }
                  if (!book.hasValidDocumentId) {
                    Surface(
                      color = MaterialTheme.colorScheme.errorContainer,
                      shape = RoundedCornerShape(6.dp),
                      modifier = Modifier.testTag("admin_comp_book_invalid_id_${book.id}")
                    ) {
                      Text(
                        text = "Invalid Doc ID",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                      )
                    }
                  }
                  if (book.id in potentialDuplicateIds) {
                    Surface(
                      color = AmberAlert.copy(alpha = 0.22f),
                      shape = RoundedCornerShape(6.dp),
                      modifier = Modifier.testTag("admin_comp_book_duplicate_${book.id}")
                    ) {
                      Text(
                        text = "Possible duplicate",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = AmberAlert,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                      )
                    }
                  }
                }
                Text(
                  text = book.title,
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
                Text(
                  text = buildString {
                    append("By ${book.author}")
                    if (book.edition.isNotBlank()) append(" • ${book.edition}")
                    if (book.publisher.isNotBlank()) append(" • ${book.publisher}")
                  },
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
                Text(
                  text = "ID: ${book.id}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                if (catNames.isNotEmpty()) {
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                  ) {
                    catNames.forEach { catName ->
                      Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(4.dp)
                      ) {
                        Text(
                          text = catName,
                          style = MaterialTheme.typography.labelSmall,
                          color = MaterialTheme.colorScheme.onPrimaryContainer,
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                      }
                    }
                  }
                }
              }
            }

            FlowRow(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              OutlinedButton(
                onClick = {
                  editingBook = book
                  pendingCreateBookId = null
                  editorSaveError = null
                  showEditorDialog = true
                },
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_comp_book_edit_${book.id}")
              ) {
                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Edit")
              }

              val isTogglingThis = togglingStatusBookId == book.id
              Button(
                enabled = togglingStatusBookId == null,
                onClick = {
                  val targetStatus = if (book.isPublished) CompetitiveBookStatus.DRAFT else CompetitiveBookStatus.PUBLISHED
                  togglingStatusBookId = book.id
                  actionErrorBanner = null
                  coroutineScope.launch {
                    val statusResult = try {
                      viewModel.setCompetitiveBookStatusSuspend(book.id, targetStatus)
                    } catch (ce: CancellationException) {
                      throw ce
                    } catch (e: Exception) {
                      Result.failure(e)
                    } finally {
                      togglingStatusBookId = null
                    }
                    statusResult.fold(
                      onSuccess = { updated ->
                        val expectedPublished = targetStatus == CompetitiveBookStatus.PUBLISHED
                        if (updated.id != book.id ||
                          updated.status != targetStatus ||
                          updated.isPublishedFlag != expectedPublished ||
                          updated.isPublished != expectedPublished
                        ) {
                          val msg = "Server confirmation mismatch for \"${updated.title}\" (ID: ${updated.id}): " +
                            "expected status=${targetStatus.name}/isPublished=$expectedPublished, " +
                            "got status=${updated.status.name}/isPublished=${updated.isPublishedFlag}."
                          actionErrorBanner = msg
                          emitFeedback(msg, true)
                          return@fold
                        }
                        actionErrorBanner = null
                        emitFeedback(
                          if (updated.isPublished) {
                            "Published \"${updated.title}\" to Competitive Books."
                          } else {
                            "Moved \"${updated.title}\" back to Draft."
                          },
                          false
                        )
                      },
                      onFailure = { err ->
                        val msg = err.message ?: "Failed updating book status."
                        actionErrorBanner = msg
                        emitFeedback(msg, true)
                      }
                    )
                  }
                },
                colors = ButtonDefaults.buttonColors(
                  containerColor = if (book.isPublished) AmberAlert else SageAccent
                ),
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_comp_book_toggle_status_${book.id}")
              ) {
                if (isTogglingThis) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                  )
                } else {
                  Icon(
                    imageVector = if (book.isPublished) Icons.Default.Unpublished else Icons.Default.Publish,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                  )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                  when {
                    isTogglingThis && book.isPublished -> "Unpublishing…"
                    isTogglingThis -> "Publishing…"
                    book.isPublished -> "Unpublish"
                    else -> "Publish"
                  }
                )
              }

              if (book.hasValidPdf) {
                OutlinedButton(
                  onClick = { onOpenPdf(book.offlineStorageKey) },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_comp_book_preview_${book.id}")
                ) {
                  Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Preview")
                }
              }

              OutlinedButton(
                onClick = {
                  deleteBookError = null
                  pendingDeleteBook = book
                },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_comp_book_delete_${book.id}")
              ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Delete")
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
private fun AdminCompetitiveBookEditorDialog(
  existingBook: CompetitiveBook?,
  availableCategories: List<CompetitiveExamCategory>,
  isSaving: Boolean,
  savingStatus: CompetitiveBookStatus?,
  externalError: String?,
  onClearExternalError: () -> Unit,
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult,
  onDismiss: () -> Unit,
  onSave: (CompetitiveBookInput, String?) -> Unit
) {
  val coroutineScope = rememberCoroutineScope()

  var title by remember(existingBook?.id) { mutableStateOf(existingBook?.title.orEmpty()) }
  var author by remember(existingBook?.id) { mutableStateOf(existingBook?.author.orEmpty()) }
  var edition by remember(existingBook?.id) { mutableStateOf(existingBook?.edition.orEmpty()) }
  var publisher by remember(existingBook?.id) { mutableStateOf(existingBook?.publisher.orEmpty()) }
  var description by remember(existingBook?.id) { mutableStateOf(existingBook?.description.orEmpty()) }
  var coverImageUrl by remember(existingBook?.id) { mutableStateOf(existingBook?.coverImageUrl.orEmpty()) }
  var driveUrl by remember(existingBook?.id) { mutableStateOf(existingBook?.driveUrl.orEmpty()) }
  var selectedCategoryIds by remember(existingBook?.id) {
    mutableStateOf(
      existingBook?.examCategoryIds?.toSet()
        ?: setOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET)
    )
  }
  var verificationStatus by remember(existingBook?.id) {
    mutableStateOf(existingBook?.verificationStatus ?: PdfVerificationStatus.UNVERIFIED)
  }
  var isVerifying by remember(existingBook?.id) { mutableStateOf(false) }
  var verificationFeedback by remember(existingBook?.id) { mutableStateOf<String?>(null) }
  var validationError by remember(existingBook?.id) { mutableStateOf<String?>(null) }

  val resolvedPreviewCover = remember(coverImageUrl) {
    CompetitiveBooksCatalog.resolveCoverImageUrl(coverImageUrl)
  }

  val displayedError = validationError?.takeIf { it.isNotBlank() }
    ?: externalError?.takeIf { it.isNotBlank() }

  AlertDialog(
    onDismissRequest = { if (!isSaving) onDismiss() },
    modifier = Modifier.testTag("admin_competitive_book_dialog"),
    title = {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = if (existingBook == null) "Add Competitive Book" else "Edit Competitive Book",
          fontWeight = FontWeight.Bold
        )
        if (existingBook != null) {
          Text(
            text = "ID: ${existingBook.id}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 520.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        if (!displayedError.isNullOrBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().testTag("admin_comp_form_error")
          ) {
            Text(
              text = displayedError,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(10.dp)
            )
          }
        }

        Column(
          modifier = Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {

        OutlinedTextField(
          value = title,
          onValueChange = { title = it; validationError = null },
          label = { Text("Book Title *") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_title_input")
        )

        OutlinedTextField(
          value = author,
          onValueChange = { author = it; validationError = null },
          label = { Text("Author *") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_author_input")
        )

        val dialogFontScale = LocalDensity.current.fontScale
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
          if (maxWidth < 300.dp || dialogFontScale >= 1.4f) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(
                value = edition,
                onValueChange = { edition = it; validationError = null },
                label = { Text("Edition *") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("admin_comp_edition_input")
              )
              OutlinedTextField(
                value = publisher,
                onValueChange = { publisher = it; validationError = null },
                label = { Text("Publisher") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("admin_comp_publisher_input")
              )
            }
          } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(
                value = edition,
                onValueChange = { edition = it; validationError = null },
                label = { Text("Edition *") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("admin_comp_edition_input")
              )
              OutlinedTextField(
                value = publisher,
                onValueChange = { publisher = it; validationError = null },
                label = { Text("Publisher") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("admin_comp_publisher_input")
              )
            }
          }
        }

        OutlinedTextField(
          value = description,
          onValueChange = { description = it; validationError = null },
          label = { Text("Description") },
          minLines = 2,
          maxLines = 4,
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_description_input")
        )

        // Cover Image URL + Live Preview
        OutlinedTextField(
          value = coverImageUrl,
          onValueChange = { coverImageUrl = it; validationError = null },
          label = { Text("Cover Image URL (Optional HTTPS / Drive)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_cover_url_input")
        )

        if (!resolvedPreviewCover.isNullOrBlank()) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Surface(
              modifier = Modifier.size(width = 48.dp, height = 66.dp).clip(RoundedCornerShape(6.dp)),
              shape = RoundedCornerShape(6.dp),
              tonalElevation = 1.dp
            ) {
              SubcomposeAsyncImage(
                model = resolvedPreviewCover,
                contentDescription = "Cover preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
              )
            }
            Text(
              text = "Cover preview ready",
              style = MaterialTheme.typography.labelSmall,
              color = TealPrimary
            )
          }
        }

        // Google Drive PDF Link + Live Verification
        OutlinedTextField(
          value = driveUrl,
          onValueChange = {
            driveUrl = it
            verificationStatus = PdfVerificationStatus.UNVERIFIED
            verificationFeedback = null
            validationError = null
          },
          label = { Text("Google Drive PDF Link *") },
          placeholder = { Text("https://drive.google.com/file/d/.../view") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_drive_url_input")
        )

        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          OutlinedButton(
            onClick = {
              if (isVerifying) return@OutlinedButton
              val trimmed = driveUrl.trim()
              if (trimmed.isEmpty()) {
                validationError = "Enter a Google Drive PDF link to verify."
                return@OutlinedButton
              }
              isVerifying = true
              verificationStatus = PdfVerificationStatus.ACCESSIBILITY_PENDING
              verificationFeedback = "Checking live PDF accessibility…"
              coroutineScope.launch {
                try {
                  val parsed = GoogleDriveLinkHelper.parseGoogleDriveLink(trimmed)
                  val result = GoogleDriveLinkHelper.runSafeDriveVerification(trimmed) {
                    onVerifyDriveLink(it)
                  }
                  verificationStatus = result.status
                  verificationFeedback = result.message
                  if (!parsed.isValidFormat && result.status == PdfVerificationStatus.INVALID_LINK) {
                    validationError = result.message
                  }
                } catch (ce: CancellationException) {
                  throw ce
                } catch (e: Exception) {
                  val msg = "Verification failed: ${e.localizedMessage ?: "Unexpected error. Please retry."}"
                  verificationStatus = PdfVerificationStatus.ACCESSIBILITY_PENDING
                  verificationFeedback = msg
                  validationError = msg
                } finally {
                  isVerifying = false
                }
              }
            },
            enabled = !isVerifying,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_comp_verify_pdf_btn")
          ) {
            if (isVerifying) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
              Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (isVerifying) "Verifying…" else "Verify PDF Link")
          }

          Surface(
            color = when (verificationStatus) {
              PdfVerificationStatus.PDF_VERIFIED -> SageAccent.copy(alpha = 0.16f)
              PdfVerificationStatus.ACCESS_DENIED,
              PdfVerificationStatus.UNSUPPORTED_RESPONSE,
              PdfVerificationStatus.DOWNLOAD_RESTRICTED,
              PdfVerificationStatus.LINK_NOT_FOUND,
              PdfVerificationStatus.INVALID_LINK -> MaterialTheme.colorScheme.errorContainer
              else -> MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.testTag("admin_comp_verification_badge")
          ) {
            Text(
              text = verificationStatus.label,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
            )
          }
        }

        if (!verificationFeedback.isNullOrBlank()) {
          Text(
            text = verificationFeedback.orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            color = if (verificationStatus == PdfVerificationStatus.PDF_VERIFIED) {
              SageAccent
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            }
          )
        }

        // Exam Categories Multi-Select
        Text(
          text = "Competitive Exam Categories * (Select one or more)",
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.Bold
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          availableCategories.forEach { cat ->
            val selected = selectedCategoryIds.contains(cat.id)
            FilterChip(
              selected = selected,
              onClick = {
                selectedCategoryIds = if (selected) {
                  selectedCategoryIds - cat.id
                } else {
                  selectedCategoryIds + cat.id
                }
                validationError = null
              },
              label = { Text(cat.shortLabel) },
              modifier = Modifier.testTag("admin_comp_form_cat_${cat.id}")
            )
          }
        }
        }
      }
    },
    confirmButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
          enabled = !isSaving,
          onClick = {
            onClearExternalError()
            val input = CompetitiveBookInput(
              title = title,
              author = author,
              edition = edition,
              publisher = publisher,
              description = description,
              coverImageUrl = coverImageUrl.takeIf { it.isNotBlank() },
              driveUrl = driveUrl,
              examCategoryIds = selectedCategoryIds.toList(),
              verificationStatus = verificationStatus,
              status = CompetitiveBookStatus.DRAFT
            )
            CompetitiveBooksCatalog.validateBookInput(input, availableCategories).fold(
              onSuccess = {
                validationError = null
                onSave(input, existingBook?.id)
              },
              onFailure = { err -> validationError = err.message }
            )
          },
          modifier = Modifier.testTag("admin_comp_save_draft_btn")
        ) {
          if (isSaving && savingStatus == CompetitiveBookStatus.DRAFT) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(modifier = Modifier.width(6.dp))
            Text("Saving…")
          } else {
            Text("Save Draft")
          }
        }

        Button(
          enabled = !isSaving,
          onClick = {
            onClearExternalError()
            val input = CompetitiveBookInput(
              title = title,
              author = author,
              edition = edition,
              publisher = publisher,
              description = description,
              coverImageUrl = coverImageUrl.takeIf { it.isNotBlank() },
              driveUrl = driveUrl,
              examCategoryIds = selectedCategoryIds.toList(),
              verificationStatus = verificationStatus,
              status = CompetitiveBookStatus.PUBLISHED
            )
            CompetitiveBooksCatalog.validateBookInput(input, availableCategories).fold(
              onSuccess = {
                validationError = null
                onSave(input, existingBook?.id)
              },
              onFailure = { err -> validationError = err.message }
            )
          },
          colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
          modifier = Modifier.testTag("admin_comp_publish_btn")
        ) {
          if (isSaving && savingStatus == CompetitiveBookStatus.PUBLISHED) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onPrimary
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (existingBook?.isPublished == true) "Saving…" else "Publishing…")
          } else {
            Text(if (existingBook?.isPublished == true) "Save Changes" else "Publish")
          }
        }
      }
    },
    dismissButton = {
      TextButton(
        enabled = !isSaving,
        onClick = onDismiss
      ) {
        Text("Cancel")
      }
    }
  )
}

@Composable
private fun AdminCompetitiveCategoriesDialog(
  categories: List<CompetitiveExamCategory>,
  deletingCategoryId: String?,
  externalError: String?,
  onDismiss: () -> Unit,
  onSaveCategory: (String, String, String, Int, Boolean, String?) -> Unit,
  onDeleteCategory: (CompetitiveExamCategory) -> Unit
) {
  var newName by remember { mutableStateOf("") }
  var newShortLabel by remember { mutableStateOf("") }
  var newDescription by remember { mutableStateOf("") }
  var formError by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("admin_comp_categories_dialog"),
    title = { Text("Manage Exam Categories", fontWeight = FontWeight.Bold) },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 500.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Text(
          text = "Add or toggle competitive nursing exam categories dynamically via Cloud Firestore without requiring an APK update.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val shownError = formError ?: externalError
        if (!shownError.isNullOrBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = shownError,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(8.dp)
            )
          }
        }

        OutlinedTextField(
          value = newName,
          onValueChange = { newName = it; formError = null },
          label = { Text("New Exam Category Name") },
          placeholder = { Text("e.g., JIPMER Nursing Officer") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_new_cat_name_input")
        )
        OutlinedTextField(
          value = newShortLabel,
          onValueChange = { newShortLabel = it },
          label = { Text("Short Chip Label (Optional)") },
          placeholder = { Text("e.g., JIPMER") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_new_cat_short_input")
        )
        OutlinedTextField(
          value = newDescription,
          onValueChange = { newDescription = it },
          label = { Text("Description (Optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth()
        )
        Button(
          onClick = {
            if (newName.trim().length < 2) {
              formError = "Category name must be at least 2 characters."
              return@Button
            }
            onSaveCategory(
              newName.trim(),
              newShortLabel.trim(),
              newDescription.trim(),
              categories.size + 1,
              true,
              null
            )
            newName = ""
            newShortLabel = ""
            newDescription = ""
            formError = null
          },
          modifier = Modifier.fillMaxWidth().testTag("admin_comp_add_category_btn")
        ) {
          Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("Add Exam Category")
        }

        HorizontalDivider()

        categories.forEach { cat ->
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = cat.name,
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.SemiBold
                )
                Text(
                  text = if (cat.isDefault) "Default Category" else "Custom Category",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
              Switch(
                checked = cat.isActive,
                onCheckedChange = { checked ->
                  onSaveCategory(
                    cat.name,
                    cat.shortLabel,
                    cat.description,
                    cat.sortOrder,
                    checked,
                    cat.id
                  )
                },
                modifier = Modifier.testTag("admin_comp_cat_switch_${cat.id}")
              )
              if (!cat.isDefault) {
                IconButton(
                  enabled = deletingCategoryId == null,
                  onClick = { onDeleteCategory(cat) },
                  modifier = Modifier.testTag("admin_comp_cat_delete_${cat.id}")
                ) {
                  if (deletingCategoryId == cat.id) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                  } else {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete category", tint = MaterialTheme.colorScheme.error)
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text("Done")
      }
    }
  )
}
