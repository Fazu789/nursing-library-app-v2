package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.BookSourceType
import com.example.data.GoogleDriveLinkHelper
import com.example.data.MockDataProvider
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.SubjectCategoryCatalog
import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.data.model.PendingResource
import com.example.data.model.ResourceApprovalStatus
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryRealBookCountsRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun sampleBook(
    id: String,
    title: String,
    categoryId: String,
    categoryName: String,
    semesters: List<Int> = listOf(1),
    isActive: Boolean = true
  ): Book = Book(
    id = id,
    title = title,
    author = "INC Nursing Author",
    edition = "1st Edition",
    categoryId = categoryId,
    categoryName = categoryName,
    publisher = "Nursing Press",
    year = "2026",
    pages = 320,
    isbn = "INC-$id",
    description = "Verified curriculum textbook.",
    bookType = BookType.TEXTBOOK,
    origin = BookOrigin.INDIAN,
    semesters = semesters,
    isRecommended = true,
    isPdfReady = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = "1DriveFileIdFor$id",
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl("1DriveFileIdFor$id"),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1DriveFileIdFor$id"),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    isActive = isActive
  )

  @Test
  fun `no hardcoded dummy counts remain in MockDataProvider and empty Firestore catalog shows 0 books and resources`() {
    assertTrue(
      "All static MockDataProvider categories must have bookCount == 0 (no dummy numbers)",
      MockDataProvider.categories.all { it.bookCount == 0 }
    )

    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    repo.applyCloudBooks(emptyList())

    assertEquals("Library subject total must remain 20", 20, repo.categories.value.size)
    assertTrue(
      "Every subject must have count 0 when Firestore /books has no published books",
      repo.categories.value.all { it.bookCount == 0 }
    )

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.SUBJECTS
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("20 INC Subjects").assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("category_book_count_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}", useUnmergedTree = true)
      .assertTextEquals("0 books & resources")
    composeTestRule
      .onNodeWithTag("category_book_count_inc_socio", useUnmergedTree = true)
      .assertTextEquals("0 books & resources")
  }

  @Test
  fun `one published book shows 1 while unpublished and duplicate books are excluded`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val publishedSocio = sampleBook(
      id = "book_socio_1",
      title = "Applied Sociology for Nurses",
      categoryId = "inc_socio",
      categoryName = "Applied Sociology",
      isActive = true
    )
    val duplicateSocio = publishedSocio.copy() // Duplicate Firestore document ID
    val unpublishedSocio = sampleBook(
      id = "book_socio_draft",
      title = "Unpublished Sociology Draft",
      categoryId = "inc_socio",
      categoryName = "Applied Sociology",
      isActive = false
    )

    repo.applyCloudBooks(listOf(publishedSocio, duplicateSocio, unpublishedSocio))

    val socio = repo.categories.value.first { it.id == "inc_socio" }
    val psycho = repo.categories.value.first { it.id == "inc_psycho" }
    assertEquals("Published sociology book must count as 1 (excluding duplicate & unpublished)", 1, socio.bookCount)
    assertEquals("Empty psychology category must remain 0", 0, psycho.bookCount)

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.SUBJECTS
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule
      .onNodeWithTag("category_book_count_inc_socio", useUnmergedTree = true)
      .assertTextEquals("1 books & resources")
    composeTestRule
      .onNodeWithTag("subjects_list")
      .performScrollToNode(hasTestTag("category_card_inc_psycho"))
    composeTestRule
      .onNodeWithTag("category_book_count_inc_psycho", useUnmergedTree = true)
      .assertTextEquals("0 books & resources")
  }

  @Test
  fun `combined Applied Anatomy and Applied Physiology counts both legacy subjects and new books without duplicates or unpublished items`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val legacyAnat = sampleBook(
      id = "doc_anat_1",
      title = "BD Chaurasia Applied Anatomy",
      categoryId = "inc_anat",
      categoryName = "Applied Anatomy",
      isActive = true
    )
    val legacyPhysio = sampleBook(
      id = "doc_physio_1",
      title = "Sembulingam Applied Physiology",
      categoryId = "inc_physio",
      categoryName = "Applied Physiology",
      isActive = true
    )
    val combinedBook = sampleBook(
      id = "doc_combined_1",
      title = "Tortora Combined Anatomy and Physiology",
      categoryId = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
      categoryName = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME,
      isActive = true
    )
    val unpublishedAnat = sampleBook(
      id = "doc_anat_unpublished",
      title = "Hidden Anatomy Draft",
      categoryId = "inc_anat",
      categoryName = "Applied Anatomy",
      isActive = false
    )

    repo.applyCloudBooks(
      listOf(legacyAnat, legacyPhysio, combinedBook, legacyAnat.copy(), unpublishedAnat)
    )

    val combined = repo.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID }
    assertEquals("Combined category must count 3 unique published books across legacy & combined IDs", 3, combined.bookCount)

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.SUBJECTS
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule
      .onNodeWithTag("category_book_count_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}", useUnmergedTree = true)
      .assertTextEquals("3 books & resources")
  }

  @Test
  fun `counts update automatically when Admin adds approves edits category unpublishes and deletes books`() = runTest {
    val pendingPhysio = PendingResource(
      id = "pending_physio_count_1",
      title = "Guyton Physiology Review",
      author = "John Hall",
      fileSize = "20 MB",
      detectedFrom = "Faculty Submission",
      suggestedCategory = "Applied Physiology",
      assignedSemesters = listOf(1),
      botDetectedDate = "2026-11-24",
      extractedCaption = "Sem 1 Physiology PDF",
      status = ResourceApprovalStatus.PENDING,
      submittedByRole = UserRole.TEACHER,
      submittedByName = "Faculty Contributor"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPendingResources = listOf(pendingPhysio)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    // Clear sample books to start from clean 0 counts
    repo.books.value.map { it.id }.forEach { assertTrue(repo.deleteBook(it).isSuccess) }
    assertTrue(repo.categories.value.all { it.bookCount == 0 })

    // 1. Admin adds a book to Applied Sociology -> count becomes 1
    val added = viewModel.addBook(
      sampleBook(
        id = "admin_added_socio_1",
        title = "Community Sociology Nursing",
        categoryId = "inc_socio",
        categoryName = "Applied Sociology"
      )
    ).getOrThrow()
    assertEquals(1, viewModel.categories.value.first { it.id == "inc_socio" }.bookCount)

    // 2. Admin approves pending Applied Physiology resource -> combined Anatomy & Physiology count becomes 1
    val approved = viewModel.approvePendingResourceSuspend(
      resourceId = pendingPhysio.id,
      categoryId = null,
      semesters = listOf(1)
    ).getOrThrow()
    assertEquals(1, viewModel.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID }.bookCount)

    // 3. Admin moves Sociology book to combined Anatomy & Physiology -> Sociology = 0, Combined = 2
    assertTrue(
      viewModel.updateBook(
        added.copy(
          categoryId = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
          categoryName = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME
        )
      ).isSuccess
    )
    assertEquals(0, viewModel.categories.value.first { it.id == "inc_socio" }.bookCount)
    assertEquals(2, viewModel.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID }.bookCount)

    // 4. Admin unpublishes the moved book (isActive = false) -> Combined drops to 1
    assertTrue(
      viewModel.updateBook(
        added.copy(
          categoryId = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
          categoryName = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME,
          isActive = false
        )
      ).isSuccess
    )
    assertEquals(1, viewModel.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID }.bookCount)

    // 5. Admin deletes the approved book -> Combined drops to 0
    assertTrue(viewModel.deleteBook(approved.id).isSuccess)
    assertEquals(0, viewModel.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID }.bookCount)
  }

  @Test
  fun `library shows loading state while fetching and error unavailable state when Firebase fails instead of fake numbers`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    // 1. Loading state while fetching counts
    repo.markCloudBooksLoading()
    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.SUBJECTS
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("library_counts_loading").assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("category_book_count_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}", useUnmergedTree = true)
      .assertTextEquals("Loading book count...")

    // 2. Firebase error / unavailable state (never displays fake counts)
    repo.markCloudBooksError("Firestore network error")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("library_counts_error_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("library_counts_retry_btn").assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("category_book_count_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}", useUnmergedTree = true)
      .assertTextEquals("Book count unavailable")

    // 3. Recovery once Firestore snapshot delivers real published books
    repo.applyCloudBooks(
      listOf(
        sampleBook(
          id = "doc_recovered_anat",
          title = "Recovered Anatomy Textbook",
          categoryId = "inc_anat",
          categoryName = "Applied Anatomy"
        )
      )
    )
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("library_counts_loading").assertDoesNotExist()
    composeTestRule.onNodeWithTag("library_counts_error_banner").assertDoesNotExist()
    composeTestRule
      .onNodeWithTag("category_book_count_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}", useUnmergedTree = true)
      .assertTextEquals("1 books & resources")
    composeTestRule
      .onNodeWithTag("category_book_count_inc_socio", useUnmergedTree = true)
      .assertTextEquals("0 books & resources")
  }
}
