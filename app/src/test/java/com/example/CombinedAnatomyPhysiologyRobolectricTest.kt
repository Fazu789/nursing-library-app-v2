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
import com.example.data.model.NursingCategory
import com.example.data.model.PendingResource
import com.example.data.model.ResourceApprovalStatus
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.SearchFilterType
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SubjectDetailScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CombinedAnatomyPhysiologyRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun legacyAnatomyDriveBook(
    id: String = "book_legacy_anat_01",
    title: String = "BD Chaurasia Human Anatomy for Nursing",
    driveFileId: String = "1LegacyAnatomyDriveFileId00001"
  ): Book = Book(
    id = id,
    title = title,
    author = "BD Chaurasia",
    edition = "9th Edition",
    categoryId = "inc_anat",
    categoryName = "Applied Anatomy",
    publisher = "CBS Publishers",
    year = "2024",
    pages = 410,
    isbn = "978-9354660011",
    description = "Legacy Applied Anatomy textbook with Google Drive PDF.",
    bookType = BookType.TEXTBOOK,
    origin = BookOrigin.INDIAN,
    semesters = listOf(1),
    isRecommended = true,
    isPdfReady = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = driveFileId,
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED
  )

  private fun legacyPhysiologyDriveBook(
    id: String = "book_legacy_physio_01",
    title: String = "Sembulingam Essentials of Medical Physiology",
    driveFileId: String = "1LegacyPhysioDriveFileId000002"
  ): Book = Book(
    id = id,
    title = title,
    author = "K. Sembulingam",
    edition = "8th Edition",
    categoryId = "inc_physio",
    categoryName = "Applied Physiology",
    publisher = "Jaypee Brothers",
    year = "2024",
    pages = 520,
    isbn = "978-9352706012",
    description = "Legacy Applied Physiology textbook with Google Drive PDF.",
    bookType = BookType.TEXTBOOK,
    origin = BookOrigin.INDIAN,
    semesters = listOf(1),
    isRecommended = true,
    isPdfReady = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = driveFileId,
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED
  )

  private fun combinedAnatPhysioDriveBook(
    id: String = "book_combined_anat_physio_01",
    title: String = "Tortora Principles of Anatomy and Physiology",
    driveFileId: String = "1CombinedAnatPhysioFileId00003"
  ): Book = Book(
    id = id,
    title = title,
    author = "Gerard J. Tortora",
    edition = "16th Edition",
    categoryId = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
    categoryName = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME,
    publisher = "Wiley",
    year = "2025",
    pages = 1248,
    isbn = "978-1119662686",
    description = "Combined Applied Anatomy and Applied Physiology textbook.",
    bookType = BookType.REFERENCE_BOOK,
    origin = BookOrigin.INTERNATIONAL,
    semesters = listOf(1),
    isRecommended = true,
    isPdfReady = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = driveFileId,
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED
  )

  private fun pharmacologyTestBook(
    id: String = "book_test_pharma_01"
  ): Book = Book(
    id = id,
    title = "Essentials of Pharmacology for Nurses",
    author = "K.D. Tripathi",
    edition = "8th Edition",
    categoryId = "inc_pharma",
    categoryName = "Pharmacology I and II",
    publisher = "Jaypee Brothers",
    year = "2024",
    pages = 612,
    isbn = "978-9352704996",
    description = "Semester 3 pharmacology textbook fixture.",
    bookType = BookType.TEXTBOOK,
    origin = BookOrigin.INDIAN,
    semesters = listOf(3),
    isRecommended = true,
    isPdfReady = true
  )

  // ------------------------------------------------------------------
  // 1. COMBINED SUBJECT APPEARS ONCE, SEMESTER 1, DYNAMIC COUNT
  // ------------------------------------------------------------------

  @Test
  fun `combined subject appears once in Library and Home with preserved codes Semester 1 and dynamic subject count`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    val categories = viewModel.categories.value
    assertEquals("Default INC subjects should be 20 after combining Anatomy & Physiology and Nutrition & Biochemistry", 20, categories.size)

    val anatPhysioCards = categories.filter { SubjectCategoryCatalog.isAnatomyOrPhysiologyCategory(it) }
    assertEquals("Combined Anatomy & Physiology category must appear exactly once", 1, anatPhysioCards.size)

    val combined = anatPhysioCards.first()
    assertEquals(SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID, combined.id)
    assertEquals("Applied Anatomy and Applied Physiology", combined.name)
    assertEquals("ANAT 105 / PHYS 110", combined.code)
    assertEquals(listOf(1), combined.semesters)

    // Verify no separate legacy cards exist in visible categories
    assertTrue(categories.none { it.id == "inc_anat" || it.id == "inc_physio" })

    // Verify LibraryScreen UI renders ONE combined card and dynamic count "20 INC Subjects"
    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("20 INC Subjects").assertIsDisplayed()
    composeTestRule.onNodeWithText("INC Revised B.Sc Nursing Subjects (20)").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("category_card_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}")
      .assertCountEquals(1)
    composeTestRule.onNodeWithTag("category_card_inc_anat").assertDoesNotExist()
    composeTestRule.onNodeWithTag("category_card_inc_physio").assertDoesNotExist()
    composeTestRule.onNodeWithText("Applied Anatomy and Applied Physiology").assertIsDisplayed()
    composeTestRule.onNodeWithText("ANAT 105 / PHYS 110").assertIsDisplayed()
  }

  @Test
  fun `home screen displays dynamic subject count matching actual visible categories`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        HomeScreen(
          viewModel = viewModel,
          onNavigateToTab = {},
          onOpenBook = {},
          onOpenCategory = {},
          onStartQuiz = {},
          onOpenProcedure = {},
          onOpenSearch = {},
          onOpenBookRequests = {},
          onOpenSyllabus = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasText("All 20 Subjects", substring = true))
    composeTestRule.onNodeWithText("All 20 Subjects").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasText("View All 20 INC Curriculum Subjects & Semesters"))
    composeTestRule.onNodeWithText("View All 20 INC Curriculum Subjects & Semesters").assertIsDisplayed()
  }

  // ------------------------------------------------------------------
  // 2. FIRESTORE LEGACY CATEGORY CONSOLIDATION (NON-DESTRUCTIVE)
  // ------------------------------------------------------------------

  @Test
  fun `cloud Firestore legacy Anatomy and Physiology categories consolidate into one Semester 1 card without deleting data`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)

    // Simulate Firestore /categories snapshot still holding separate legacy inc_anat & inc_physio documents
    val legacyFirestoreCategories = listOf(
      NursingCategory(
        id = "inc_anat",
        name = "Applied Anatomy",
        code = "ANAT 105",
        iconName = "AccessibilityNew",
        description = "Legacy Anatomy doc",
        semesters = listOf(1),
        bookCount = 12,
        colorHex = 0xFFB91C1CL
      ),
      NursingCategory(
        id = "inc_physio",
        name = "Applied Physiology",
        code = "PHYS 110",
        iconName = "Healing",
        description = "Legacy Physiology doc",
        semesters = listOf(1),
        bookCount = 15,
        colorHex = 0xFFC2410CL
      ),
      MockDataProvider.categories.first { it.id == "inc_found" },
      MockDataProvider.categories.first { it.id == "inc_pharma" }
    )

    repo.applyCloudCategories(legacyFirestoreCategories)

    val visible = repo.categories.value
    assertEquals("Two legacy docs + 2 unrelated subjects must consolidate to 3 visible cards", 3, visible.size)
    val combined = visible.first()
    assertEquals(SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID, combined.id)
    assertEquals("Applied Anatomy and Applied Physiology", combined.name)
    assertEquals("ANAT 105 / PHYS 110", combined.code)
    assertEquals(listOf(1), combined.semesters)
    assertEquals("Static legacy bookCount fields must be ignored when no published books exist", 0, combined.bookCount)
    // Unrelated subjects preserved intact
    assertEquals("inc_found", visible[1].id)
    assertEquals("inc_pharma", visible[2].id)
  }

  // ------------------------------------------------------------------
  // 3. BOTH ORIGINAL CATEGORIES' BOOKS ACCESSIBLE + DEDUPLICATED BY ID
  // ------------------------------------------------------------------

  @Test
  fun `combined subject displays legacy Anatomy legacy Physiology and new combined books with strict document ID deduplication`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val anatBook = legacyAnatomyDriveBook()
    val physioBook = legacyPhysiologyDriveBook()
    val combinedBook = combinedAnatPhysioDriveBook()
    val unrelatedBook = pharmacologyTestBook()

    // Inject duplicate copy of anatBook with same stable document ID to verify deduplication
    repo.applyCloudBooks(listOf(anatBook, physioBook, combinedBook, anatBook.copy(), unrelatedBook))

    assertEquals("Repository must deduplicate books by stable ID", 4, repo.books.value.size)

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        SubjectDetailScreen(
          categoryId = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
          viewModel = viewModel,
          onBackClick = {},
          onOpenBook = {},
          onReadBook = {},
          onStartQuiz = {},
          onOpenProcedure = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // All three Anatomy / Physiology books appear once (scroll LazyColumn for items below viewport); unrelated book excluded
    composeTestRule.onNodeWithText("Recommended INC Textbooks (3)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("subject_detail_list").performScrollToNode(hasText(anatBook.title))
    composeTestRule.onAllNodesWithText(anatBook.title).assertCountEquals(1)
    composeTestRule.onNodeWithTag("subject_detail_list").performScrollToNode(hasText(physioBook.title))
    composeTestRule.onAllNodesWithText(physioBook.title).assertCountEquals(1)
    composeTestRule.onNodeWithTag("subject_detail_list").performScrollToNode(hasText(combinedBook.title))
    composeTestRule.onAllNodesWithText(combinedBook.title).assertCountEquals(1)
    composeTestRule.onAllNodesWithText(unrelatedBook.title).assertCountEquals(0)

    // Verify existing Google Drive PDF links remain completely valid on legacy books
    assertTrue(anatBook.hasDirectPdfUrl)
    assertTrue(anatBook.supportsInAppPdfDownload)
    assertEquals(
      "https://drive.google.com/uc?export=download&id=1LegacyAnatomyDriveFileId00001",
      anatBook.resolvedPdfAccessUrl
    )
    assertTrue(physioBook.hasDirectPdfUrl)
    assertTrue(physioBook.supportsInAppPdfDownload)
    assertEquals(
      "https://drive.google.com/uc?export=download&id=1LegacyPhysioDriveFileId000002",
      physioBook.resolvedPdfAccessUrl
    )
  }

  @Test
  fun `navigating to SubjectDetailScreen with legacy inc_anat or inc_physio categoryId resolves cleanly to combined subject`() {
    val anatBook = legacyAnatomyDriveBook()
    val physioBook = legacyPhysiologyDriveBook()
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(anatBook, physioBook)
    )
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        SubjectDetailScreen(
          categoryId = "inc_physio",
          viewModel = viewModel,
          onBackClick = {},
          onOpenBook = {},
          onReadBook = {},
          onStartQuiz = {},
          onOpenProcedure = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Resolves to combined subject and shows both legacy books (inc_anat & inc_physio)
    composeTestRule.onAllNodesWithText("Applied Anatomy and Applied Physiology").assertCountEquals(2) // TopBar + Overview Card
    composeTestRule.onNodeWithTag("subject_detail_list")
      .performScrollToNode(hasText(anatBook.title))
    composeTestRule.onNodeWithText(anatBook.title).assertExists()
    composeTestRule.onNodeWithTag("subject_detail_list")
      .performScrollToNode(hasText(physioBook.title))
    composeTestRule.onNodeWithText(physioBook.title).assertExists()
  }

  // ------------------------------------------------------------------
  // 4. SEARCH & SEMESTER 1 FILTERS
  // ------------------------------------------------------------------

  @Test
  fun `library search and Semester 1 filter find combined subject and both legacy Anatomy and Physiology books`() = runTest {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val anatBook = legacyAnatomyDriveBook()
    val physioBook = legacyPhysiologyDriveBook()
    val combinedBook = combinedAnatPhysioDriveBook()
    val sem3Book = pharmacologyTestBook()
    repo.applyCloudBooks(listOf(anatBook, physioBook, combinedBook, sem3Book))

    val viewModel = NursingViewModel(repo)

    // Global search for combined name finds legacy Anatomy, legacy Physiology, and combined books
    viewModel.setSearchFilter(SearchFilterType.BOOKS)
    viewModel.setSearchQuery("Applied Anatomy and Applied Physiology")
    val combinedHits = viewModel.searchResults.first { it.size == 3 }
    assertTrue(combinedHits.any { it.id == anatBook.id })
    assertTrue(combinedHits.any { it.id == physioBook.id })
    assertTrue(combinedHits.any { it.id == combinedBook.id })
    assertFalse(combinedHits.any { it.id == sem3Book.id })

    // Global search for legacy code "PHYS 110" finds Anatomy/Physiology books without duplicates
    viewModel.setSearchQuery("PHYS 110")
    val codeHits = viewModel.searchResults.first { it.size == 3 }
    assertEquals(3, codeHits.map { it.id }.distinct().size)

    // UI verification: LibraryScreen Semester 1 tab + All Books combined category chip + Search
    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.SEMESTERS
        )
      }
    }
    composeTestRule.waitForIdle()

    // Semester 1 is selected by default and displays the single combined subject card
    composeTestRule.onAllNodesWithTag("category_card_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}")
      .assertCountEquals(1)
    composeTestRule.onNodeWithTag("category_card_inc_anat").assertDoesNotExist()
    composeTestRule.onNodeWithTag("category_card_inc_physio").assertDoesNotExist()

    // Switch to All Books tab and select the combined category filter chip
    composeTestRule.onNodeWithTag("library_mode_ALL_BOOKS").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("library_category_chip_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}")
      .performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Digital Nursing Books (3)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("all_books_list").performScrollToNode(hasText(combinedBook.title))
    composeTestRule.onNodeWithText(combinedBook.title).assertExists()
    composeTestRule.onNodeWithTag("all_books_list").performScrollToNode(hasText(anatBook.title))
    composeTestRule.onNodeWithText(anatBook.title).assertExists()
    composeTestRule.onNodeWithTag("all_books_list").performScrollToNode(hasText(physioBook.title))
    composeTestRule.onNodeWithText(physioBook.title).assertExists()
    composeTestRule.onAllNodesWithText(sem3Book.title).assertCountEquals(0)
  }

  // ------------------------------------------------------------------
  // 5. ADMIN BOOK PUBLISHING & PENDING APPROVAL TO COMBINED CATEGORY
  // ------------------------------------------------------------------

  @Test
  fun `admin can publish new books and approve legacy suggestions into combined Applied Anatomy and Applied Physiology category`() = runTest {
    val pendingPhysio = PendingResource(
      id = "pending_physio_01",
      title = "Guyton and Hall Textbook of Medical Physiology",
      author = "John E. Hall",
      fileSize = "38 MB",
      detectedFrom = "Faculty Submission",
      suggestedCategory = "Applied Physiology",
      assignedSemesters = listOf(1),
      botDetectedDate = "2026-11-24",
      extractedCaption = "Essential Physiology textbook for Semester 1 B.Sc Nursing",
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

    // 1. Admin publishes a new Google Drive book assigned directly to combined category
    val newBook = combinedAnatPhysioDriveBook(id = "book_admin_combined_99")
    val addRes = viewModel.addBook(newBook)
    assertTrue(addRes.isSuccess)
    val published = addRes.getOrThrow()
    assertEquals(SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID, published.categoryId)
    assertEquals("Applied Anatomy and Applied Physiology", published.categoryName)
    assertTrue(viewModel.books.value.any { it.id == "book_admin_combined_99" })

    // 2. Admin approves a pending educator resource with legacy suggestedCategory "Applied Physiology"
    val approveRes = viewModel.approvePendingResourceSuspend(
      resourceId = pendingPhysio.id,
      categoryId = null,
      semesters = listOf(1)
    )
    assertTrue(approveRes.isSuccess)
    val approvedBook = approveRes.getOrThrow()
    assertEquals(SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID, approvedBook.categoryId)
    assertEquals("Applied Anatomy and Applied Physiology", approvedBook.categoryName)

    // 3. AdminScreen shows dynamic 20 INC Subjects and combined category in dropdown
    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(
          viewModel = viewModel,
          onBackClick = {}
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("20 INC Subjects", substring = true).assertExists()
  }

  // ------------------------------------------------------------------
  // 6. EXISTING STUDENT BOOKMARKS REMAIN VALID
  // ------------------------------------------------------------------

  @Test
  fun `existing student bookmarks for legacy Anatomy and Physiology books remain valid and toggle cleanly`() {
    val anatBook = legacyAnatomyDriveBook(id = "book_legacy_anat_bm")
    val physioBook = legacyPhysiologyDriveBook(id = "book_legacy_physio_bm")
    val studentWithLegacyBookmarks = TestFixtures.testStudent.copy(
      bookmarkedBookIds = setOf(anatBook.id, physioBook.id)
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(studentWithLegacyBookmarks),
      initialBooks = listOf(anatBook, physioBook)
    )
    val viewModel = NursingViewModel(repo)

    assertTrue(repo.login(studentWithLegacyBookmarks.email, "studentPass123").isSuccess)

    val combinedCat = repo.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID }
    val combinedBooks = SubjectCategoryCatalog.filterBooksForCategory(repo.books.value, combinedCat)

    // Both bookmarked legacy books resolve cleanly in the combined category
    val bookmarkedIds = viewModel.studentProfile.value.bookmarkedBookIds
    assertTrue("Legacy Anatomy bookmark must remain valid", bookmarkedIds.contains(anatBook.id))
    assertTrue("Legacy Physiology bookmark must remain valid", bookmarkedIds.contains(physioBook.id))
    assertTrue(combinedBooks.any { it.id == anatBook.id && it.categoryId == "inc_anat" })
    assertTrue(combinedBooks.any { it.id == physioBook.id && it.categoryId == "inc_physio" })

    // Toggling bookmark on legacy Physiology book continues working
    viewModel.toggleBookBookmark(physioBook.id)
    assertFalse(viewModel.studentProfile.value.bookmarkedBookIds.contains(physioBook.id))
    assertTrue(viewModel.studentProfile.value.bookmarkedBookIds.contains(anatBook.id))
  }

  // ------------------------------------------------------------------
  // 7. SEMESTER 1 FILTER ISOLATION & SUBJECT SEARCH QUERIES
  // ------------------------------------------------------------------

  @Test
  fun `semester 1 filter shows legacy Anatomy and Physiology books even after selecting another category in All Books and subject search finds single combined card`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val anatBook = legacyAnatomyDriveBook()
    val physioBook = legacyPhysiologyDriveBook()
    val combinedBook = combinedAnatPhysioDriveBook()
    val sem3Book = pharmacologyTestBook()
    repo.applyCloudBooks(listOf(anatBook, physioBook, combinedBook, sem3Book))

    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = viewModel,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          selectedCategoryInitial = "inc_pharma",
          initialBrowseMode = LibraryBrowseMode.SUBJECTS
        )
      }
    }
    composeTestRule.waitForIdle()

    // Searching by legacy "Applied Physiology" or "Applied Anatomy" or combined name finds strictly 1 combined card
    listOf("Applied Anatomy", "Applied Physiology", "Applied Anatomy and Applied Physiology", "PHYS 110", "ANAT 105")
      .forEach { query ->
        composeTestRule.onNodeWithTag("library_search_input").performTextReplacement(query)
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("category_card_${SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID}")
          .assertCountEquals(1)
        composeTestRule.onNodeWithTag("category_card_inc_anat").assertDoesNotExist()
        composeTestRule.onNodeWithTag("category_card_inc_physio").assertDoesNotExist()
      }

    // Clear search and switch to Browse by Semester (Semester 1)
    composeTestRule.onNodeWithTag("library_search_input").performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("library_mode_SEMESTERS").performClick()
    composeTestRule.waitForIdle()

    // Semester 1 must show all 3 Anatomy/Physiology books without being hidden by the All Books Pharmacology filter
    composeTestRule.onNodeWithTag("semester_books_list")
      .performScrollToNode(hasText("Semester I Textbooks & Guides (3)"))
    composeTestRule.onNodeWithText("Semester I Textbooks & Guides (3)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("semester_books_list")
      .performScrollToNode(hasText(anatBook.title))
    composeTestRule.onNodeWithText(anatBook.title).assertIsDisplayed()
    composeTestRule.onNodeWithTag("semester_books_list")
      .performScrollToNode(hasText(physioBook.title))
    composeTestRule.onNodeWithText(physioBook.title).assertIsDisplayed()
    composeTestRule.onNodeWithTag("semester_books_list")
      .performScrollToNode(hasText(combinedBook.title))
    composeTestRule.onNodeWithText(combinedBook.title).assertIsDisplayed()

    // Switching to All Books still honors the active Pharmacology filter (1 book)
    composeTestRule.onNodeWithTag("library_mode_ALL_BOOKS").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Digital Nursing Books (1)").assertIsDisplayed()
  }
}

