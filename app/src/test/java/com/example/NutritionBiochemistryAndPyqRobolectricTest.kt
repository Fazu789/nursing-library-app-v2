package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.BookSourceType
import com.example.data.GoogleDriveLinkHelper
import com.example.data.MockDataProvider
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.PyqCatalog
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
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PreviousYearQuestionPapersScreen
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
class NutritionBiochemistryAndPyqRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun legacyNutritionBook(
    id: String = "book_legacy_nutri_01",
    title: String = "Applied Nutrition and Dietetics for Nurses",
    driveFileId: String = "1LegacyNutritionDriveId000001",
    isActive: Boolean = true
  ): Book = Book(
    id = id,
    title = title,
    author = "I. Clement",
    edition = "3rd Edition",
    categoryId = "inc_nutri",
    categoryName = "Applied Nutrition and Dietetics",
    publisher = "Jaypee Brothers",
    year = "2024",
    pages = 340,
    isbn = "978-9354651100",
    description = "Legacy Applied Nutrition textbook with Google Drive PDF.",
    bookType = BookType.TEXTBOOK,
    origin = BookOrigin.INDIAN,
    semesters = listOf(2),
    isRecommended = true,
    isPdfReady = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = driveFileId,
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    isActive = isActive
  )

  private fun legacyBiochemistryBook(
    id: String = "book_legacy_biochem_01",
    title: String = "Harbans Lal Biochemistry for B.Sc Nursing",
    driveFileId: String = "1LegacyBiochemDriveId00000002",
    isActive: Boolean = true
  ): Book = Book(
    id = id,
    title = title,
    author = "Harbans Lal",
    edition = "5th Edition",
    categoryId = "inc_biochem",
    categoryName = "Applied Biochemistry",
    publisher = "CBS Publishers",
    year = "2024",
    pages = 290,
    isbn = "978-9389261200",
    description = "Legacy Applied Biochemistry textbook with Google Drive PDF.",
    bookType = BookType.TEXTBOOK,
    origin = BookOrigin.INDIAN,
    semesters = listOf(2),
    isRecommended = true,
    isPdfReady = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = driveFileId,
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    isActive = isActive
  )

  private fun combinedNutriBiochemBook(
    id: String = "book_combined_nutri_biochem_01",
    title: String = "Integrated Nutrition & Biochemistry Manual",
    driveFileId: String = "1CombinedNutriBiochemId000003",
    isActive: Boolean = true
  ): Book = Book(
    id = id,
    title = title,
    author = "Dr. Meena Kumari",
    edition = "1st Edition",
    categoryId = SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID,
    categoryName = SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_NAME,
    publisher = "INC Nursing Series",
    year = "2026",
    pages = 410,
    isbn = "978-9399000100",
    description = "Combined Semester 2 Nutrition & Biochemistry textbook.",
    bookType = BookType.REFERENCE_BOOK,
    origin = BookOrigin.INDIAN,
    semesters = listOf(2),
    isRecommended = true,
    isPdfReady = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = driveFileId,
    sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveFileId),
    pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    isActive = isActive
  )

  private fun publishedQuestionPaperPdf(
    id: String,
    title: String,
    universityId: String = PyqCatalog.UNIVERSITY_KASHMIR_ID,
    universityName: String = "University of Kashmir",
    semester: Int,
    pyqSubjectId: String = "pyq_s1_anatomy_physiology",
    pyqSubjectName: String = "Anatomy and Physiology",
    year: String = "2025",
    categoryId: String = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
    categoryName: String = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME,
    isActive: Boolean = true,
    includePdfUrl: Boolean = true
  ): Book {
    val driveId = "1PyqDriveFileId${id.takeLast(8)}"
    return Book(
      id = id,
      title = title,
      author = "University Examination Board",
      edition = "$year Paper",
      categoryId = categoryId,
      categoryName = categoryName,
      publisher = universityName,
      year = year,
      pages = 12,
      isbn = "PYQ-$id",
      description = "Official Semester $semester previous year question paper PDF.",
      bookType = BookType.QUESTION_PAPER,
      origin = BookOrigin.INDIAN,
      semesters = listOf(semester),
      isRecommended = false,
      isPdfReady = includePdfUrl,
      sourceType = if (includePdfUrl) BookSourceType.GOOGLE_DRIVE else BookSourceType.CATALOG,
      driveFileId = if (includePdfUrl) driveId else null,
      sourceUrl = if (includePdfUrl) GoogleDriveLinkHelper.buildNormalizedShareUrl(driveId) else null,
      pdfUrl = if (includePdfUrl) GoogleDriveLinkHelper.buildDirectDownloadUrl(driveId) else null,
      verificationStatus = if (includePdfUrl) PdfVerificationStatus.PDF_VERIFIED else PdfVerificationStatus.UNVERIFIED,
      isActive = isActive,
      universityId = universityId,
      universityName = universityName,
      pyqSubjectId = pyqSubjectId,
      pyqSubjectName = pyqSubjectName
    )
  }

  // ------------------------------------------------------------------
  // 1. COMBINED NUTRITION & BIOCHEMISTRY — SINGLE CARD & SEMESTER 2
  // ------------------------------------------------------------------

  @Test
  fun `combined Nutrition and Biochemistry appears once in Library with Semester 2 and zero duplicate cards`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    val categories = viewModel.categories.value
    assertEquals("Default INC subjects should be 20 after combining Nutrition & Biochemistry", 20, categories.size)

    val nutriBiochemCards = categories.filter { SubjectCategoryCatalog.isNutritionOrBiochemistryCategory(it) }
    assertEquals("Combined Nutrition & Biochemistry category must appear exactly once", 1, nutriBiochemCards.size)

    val combined = nutriBiochemCards.first()
    assertEquals(SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID, combined.id)
    assertEquals("Nutrition & Biochemistry", combined.name)
    assertEquals("NUTR 140 / BIOC 135", combined.code)
    assertEquals(listOf(2), combined.semesters)
    assertTrue(categories.none { it.id == "inc_nutri" || it.id == "inc_biochem" })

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
    composeTestRule.onNodeWithTag("subjects_list")
      .performScrollToNode(hasTestTag("category_card_${SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID}"))
    composeTestRule.onAllNodesWithTag("category_card_${SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID}")
      .assertCountEquals(1)
    composeTestRule.onNodeWithTag("category_card_inc_nutri").assertDoesNotExist()
    composeTestRule.onNodeWithTag("category_card_inc_biochem").assertDoesNotExist()
    composeTestRule.onNodeWithText("Nutrition & Biochemistry").assertIsDisplayed()
    composeTestRule.onNodeWithText("NUTR 140 / BIOC 135").assertIsDisplayed()
  }

  // ------------------------------------------------------------------
  // 2. NON-DESTRUCTIVE FIRESTORE LEGACY CATEGORY CONSOLIDATION
  // ------------------------------------------------------------------

  @Test
  fun `legacy Firestore Nutrition and Biochemistry category docs consolidate into one card without deleting records`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)

    val legacyFirestoreCategories = listOf(
      NursingCategory(
        id = "inc_biochem",
        name = "Applied Biochemistry",
        code = "BIOC 135",
        iconName = "Science",
        description = "Legacy Biochemistry doc",
        semesters = listOf(2),
        bookCount = 9,
        colorHex = 0xFF0369A1L
      ),
      NursingCategory(
        id = "inc_nutri",
        name = "Applied Nutrition and Dietetics",
        code = "NUTR 140",
        iconName = "LocalDining",
        description = "Legacy Nutrition doc",
        semesters = listOf(2),
        bookCount = 14,
        colorHex = 0xFF15803DL
      ),
      MockDataProvider.categories.first { it.id == "inc_found" }
    )

    repo.applyCloudCategories(legacyFirestoreCategories)

    val visible = repo.categories.value
    assertEquals("Two legacy Nutrition/Biochemistry docs + 1 unrelated subject must consolidate to 2 cards", 2, visible.size)
    val combined = visible.first()
    assertEquals(SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID, combined.id)
    assertEquals("Nutrition & Biochemistry", combined.name)
    assertEquals("NUTR 140 / BIOC 135", combined.code)
    assertEquals(listOf(2), combined.semesters)
    assertEquals("Static legacy counts must be ignored when Firestore /books is empty", 0, combined.bookCount)
    assertEquals("inc_found", visible[1].id)
  }

  @Test
  fun `Nutrition and Biochemistry shows clean empty state when no published books exist`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    repo.applyCloudBooks(emptyList())
    val viewModel = NursingViewModel(repo)

    val combined = repo.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID }
    assertEquals(0, combined.bookCount)

    composeTestRule.setContent {
      MyApplicationTheme {
        SubjectDetailScreen(
          categoryId = SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID,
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

    composeTestRule.onAllNodesWithText("Nutrition & Biochemistry").assertCountEquals(2)
    composeTestRule.onNodeWithText("Recommended INC Textbooks (0)").assertIsDisplayed()
    composeTestRule.onNodeWithText("No recommended textbooks flagged yet.").assertIsDisplayed()
  }

  // ------------------------------------------------------------------
  // 3. LEGACY BOOKS, DEDUPLICATION, REAL COUNTS, SEARCH & BOOKMARKS
  // ------------------------------------------------------------------

  @Test
  fun `combined Nutrition and Biochemistry shows legacy Nutrition legacy Biochemistry and new books deduplicated with real counts and search`() = runTest {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val nutriBook = legacyNutritionBook()
    val biochemBook = legacyBiochemistryBook()
    val combinedBook = combinedNutriBiochemBook()
    val unpublishedNutri = legacyNutritionBook(
      id = "book_nutri_unpublished",
      title = "Draft Unpublished Nutrition Notes",
      isActive = false
    )

    // Include duplicate ID copy + unpublished draft to verify strict ID deduplication & published-only counting
    repo.applyCloudBooks(listOf(nutriBook, biochemBook, combinedBook, nutriBook.copy(), unpublishedNutri))

    val combinedCategory = repo.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID }
    assertEquals("Combined Nutrition & Biochemistry count must be 3 unique published books", 3, combinedCategory.bookCount)

    val viewModel = NursingViewModel(repo)

    // Global search matches combined name, legacy names, and legacy course codes
    viewModel.setSearchFilter(SearchFilterType.BOOKS)
    viewModel.setSearchQuery("Nutrition & Biochemistry")
    val combinedHits = viewModel.searchResults.first { it.size == 3 }
    assertTrue(combinedHits.any { it.id == nutriBook.id })
    assertTrue(combinedHits.any { it.id == biochemBook.id })
    assertTrue(combinedHits.any { it.id == combinedBook.id })

    viewModel.setSearchQuery("BIOC 135")
    val biochemCodeHits = viewModel.searchResults.first { it.size == 3 }
    assertEquals(3, biochemCodeHits.map { it.id }.distinct().size)

    // Legacy categoryId navigation resolves cleanly to Nutrition & Biochemistry and renders all 3 books
    composeTestRule.setContent {
      MyApplicationTheme {
        SubjectDetailScreen(
          categoryId = "inc_nutri",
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

    composeTestRule.onAllNodesWithText("Nutrition & Biochemistry").assertCountEquals(2) // TopBar + Overview Card
    composeTestRule.onNodeWithText("Recommended INC Textbooks (3)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("subject_detail_list").performScrollToNode(hasText(nutriBook.title))
    composeTestRule.onAllNodesWithText(nutriBook.title).assertCountEquals(1)
    composeTestRule.onNodeWithTag("subject_detail_list").performScrollToNode(hasText(biochemBook.title))
    composeTestRule.onAllNodesWithText(biochemBook.title).assertCountEquals(1)
    composeTestRule.onNodeWithTag("subject_detail_list").performScrollToNode(hasText(combinedBook.title))
    composeTestRule.onAllNodesWithText(combinedBook.title).assertCountEquals(1)
    composeTestRule.onAllNodesWithText(unpublishedNutri.title).assertCountEquals(0)

    // Preserve Google Drive direct PDF links intact on legacy records
    assertTrue(nutriBook.hasDirectPdfUrl)
    assertTrue(biochemBook.hasDirectPdfUrl)
  }

  @Test
  fun `admin approval of legacy Biochemistry resource assigns to combined Nutrition and Biochemistry`() = runTest {
    val pendingBiochem = PendingResource(
      id = "pending_biochem_01",
      title = "Satyanarayana Biochemistry Review",
      author = "U. Satyanarayana",
      fileSize = "24 MB",
      detectedFrom = "Faculty Submission",
      suggestedCategory = "Applied Biochemistry",
      assignedSemesters = listOf(2),
      botDetectedDate = "2026-11-25",
      extractedCaption = "Semester 2 Applied Biochemistry reference",
      status = ResourceApprovalStatus.PENDING,
      submittedByRole = UserRole.TEACHER,
      submittedByName = "Faculty Contributor"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPendingResources = listOf(pendingBiochem)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    val approved = viewModel.approvePendingResourceSuspend(
      resourceId = pendingBiochem.id,
      categoryId = null,
      semesters = listOf(2)
    ).getOrThrow()

    assertEquals(SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID, approved.categoryId)
    assertEquals("Nutrition & Biochemistry", approved.categoryName)
    assertEquals(1, viewModel.categories.value.first { it.id == SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID }.bookCount)
  }

  // ------------------------------------------------------------------
  // 4. PYQ CATALOG STRUCTURE — 3 UNIVERSITIES, SEMESTERS 1–7, EXACT SUBJECTS
  // ------------------------------------------------------------------

  @Test
  fun `PyqCatalog defines only the 3 universities Semesters 1 to 7 and exact assigned subjects with zero Semester 8 or extra subjects`() {
    assertEquals(
      listOf(
        "University of Jammu",
        "University of Kashmir",
        "IUST (Islamic University of Science & Technology)"
      ),
      PyqCatalog.universities.map { it.name }
    )

    // Semesters 1–7 only; never Semester 8
    assertEquals((1..7).toList(), PyqCatalog.semesters)
    assertTrue("Semester 8 must have zero PYQ subjects", PyqCatalog.subjectsForSemester(8).isEmpty())

    // Verify exact assigned subjects per semester
    val expectedBySemester = mapOf(
      1 to listOf("Anatomy and Physiology", "Sociology and Psychology"),
      2 to listOf("Biochemistry and Nutrition", "Nursing Foundation"),
      3 to listOf("Medical Surgical Nursing-I", "Microbiology and Infection Control"),
      4 to listOf("Pharmacology, Pathology and Genetics", "Medical Surgical Nursing-II"),
      5 to listOf("Community Health Nursing-I", "Nursing Education"),
      6 to listOf("Mental Health Nursing", "Child Health Nursing", "Nursing Management and Leadership"),
      7 to listOf("Obstetrics and Gynaecology", "Community Health Nursing-II", "Nursing Research and Statistics")
    )

    expectedBySemester.forEach { (sem, expectedNames) ->
      assertEquals(
        "Semester $sem must contain ONLY its exact assigned PYQ subjects",
        expectedNames,
        PyqCatalog.subjectsForSemester(sem).map { it.name }
      )
    }

    assertEquals(
      expectedBySemester.values.sumOf { it.size },
      PyqCatalog.subjects.size
    )
  }

  // ------------------------------------------------------------------
  // 5. HOME SCREEN — PREVIOUS YEAR QUESTION PAPERS SECTION
  // ------------------------------------------------------------------

  @Test
  fun `home screen displays Previous Year Question Papers with the 3 universities empty state and genuine published Firebase PDFs only`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    repo.applyCloudBooks(emptyList())
    val viewModel = NursingViewModel(repo)
    var openedUniversityId: String? = "__unset__"

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        HomeScreen(
          viewModel = viewModel,
          onNavigateToTab = {},
          onOpenBook = {},
          onOpenCategory = {},
          onStartQuiz = {},
          onOpenProcedure = {},
          onOpenSearch = {},
          onOpenQuestionPapers = { uniId -> openedUniversityId = uniId }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Scroll to Previous Year Question Papers section on Home screen
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_pyq_section_header"))
    composeTestRule.onNodeWithTag("home_pyq_section_header").assertIsDisplayed()
    composeTestRule.onNodeWithText("Previous Year Question Papers").assertIsDisplayed()

    // Verify empty state appears when no published PDF PYQs exist
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_empty_pyq_card"))
    composeTestRule.onNodeWithTag("home_empty_pyq_card").assertIsDisplayed()

    // Verify all 3 universities render on Home and tapping opens that university
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_pyq_university_row"))
    composeTestRule.onNodeWithTag("home_pyq_university_${PyqCatalog.UNIVERSITY_JAMMU_ID}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_pyq_university_row")
      .performScrollToNode(hasTestTag("home_pyq_university_${PyqCatalog.UNIVERSITY_IUST_ID}"))
    composeTestRule.onNodeWithTag("home_pyq_university_${PyqCatalog.UNIVERSITY_IUST_ID}")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals(PyqCatalog.UNIVERSITY_IUST_ID, openedUniversityId)

    // Inject genuine published PDF PYQ + unpublished PYQ + non-PDF announcement PYQ
    val genuinePyq = publishedQuestionPaperPdf(
      id = "pyq_ku_s2_biochem_2025",
      title = "University of Kashmir Biochemistry & Nutrition 2025 Paper",
      universityId = PyqCatalog.UNIVERSITY_KASHMIR_ID,
      universityName = "University of Kashmir",
      semester = 2,
      pyqSubjectId = "pyq_s2_biochemistry_nutrition",
      pyqSubjectName = "Biochemistry and Nutrition",
      year = "2025",
      isActive = true,
      includePdfUrl = true
    )
    val unpublishedPyq = publishedQuestionPaperPdf(
      id = "pyq_ku_s2_draft",
      title = "Draft Unpublished PYQ",
      universityId = PyqCatalog.UNIVERSITY_KASHMIR_ID,
      universityName = "University of Kashmir",
      semester = 2,
      pyqSubjectId = "pyq_s2_biochemistry_nutrition",
      pyqSubjectName = "Biochemistry and Nutrition",
      isActive = false,
      includePdfUrl = true
    )
    val nonPdfPyq = publishedQuestionPaperPdf(
      id = "pyq_ku_s2_nopdf",
      title = "Catalog Only Non-PDF PYQ",
      universityId = PyqCatalog.UNIVERSITY_KASHMIR_ID,
      universityName = "University of Kashmir",
      semester = 2,
      pyqSubjectId = "pyq_s2_biochemistry_nutrition",
      pyqSubjectName = "Biochemistry and Nutrition",
      isActive = true,
      includePdfUrl = false
    )
    repo.applyCloudBooks(listOf(genuinePyq, unpublishedPyq, nonPdfPyq))
    composeTestRule.waitForIdle()

    // Empty state disappears; ONLY the genuine published PDF PYQ renders
    composeTestRule.onNodeWithTag("home_empty_pyq_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_pyq_card_${genuinePyq.id}"))
    composeTestRule.onNodeWithTag("home_pyq_card_${genuinePyq.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_pyq_card_${unpublishedPyq.id}").assertDoesNotExist()
    composeTestRule.onNodeWithTag("home_pyq_card_${nonPdfPyq.id}").assertDoesNotExist()
  }

  // ------------------------------------------------------------------
  // 6. FULL PYQ DRILL-DOWN: UNIVERSITY -> SEMESTER -> SUBJECT -> PDF PAPERS
  // ------------------------------------------------------------------

  @Test
  fun `PreviousYearQuestionPapersScreen drills down University to Semester 1 to 7 to Subject to genuine PDF Papers with empty states`() {
    val repo = NursingRepository(useCloudBackend = true, initialUsers = TestFixtures.defaultTestUsers)
    val kuSem4PharmaPaper = publishedQuestionPaperPdf(
      id = "pyq_ku_s4_pharma_2024",
      title = "KU Pharmacology, Pathology and Genetics 2024 Paper",
      universityId = PyqCatalog.UNIVERSITY_KASHMIR_ID,
      universityName = "University of Kashmir",
      semester = 4,
      pyqSubjectId = "pyq_s4_pharmacology_pathology_genetics",
      pyqSubjectName = "Pharmacology, Pathology and Genetics",
      year = "2024",
      categoryId = "inc_pharma",
      categoryName = "Pharmacology I and II"
    )
    val juSem4PharmaPaper = publishedQuestionPaperPdf(
      id = "pyq_ju_s4_pharma_2024",
      title = "JU Pharmacology, Pathology and Genetics 2024 Paper",
      universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
      universityName = "University of Jammu",
      semester = 4,
      pyqSubjectId = "pyq_s4_pharmacology_pathology_genetics",
      pyqSubjectName = "Pharmacology, Pathology and Genetics",
      year = "2024"
    )
    val unpublishedKuPaper = publishedQuestionPaperPdf(
      id = "pyq_ku_s4_hidden",
      title = "Hidden Draft Paper",
      universityId = PyqCatalog.UNIVERSITY_KASHMIR_ID,
      universityName = "University of Kashmir",
      semester = 4,
      pyqSubjectId = "pyq_s4_pharmacology_pathology_genetics",
      pyqSubjectName = "Pharmacology, Pathology and Genetics",
      isActive = false,
      includePdfUrl = true
    )
    val nonPdfKuPaper = publishedQuestionPaperPdf(
      id = "pyq_ku_s4_non_pdf",
      title = "Non-PDF Announcement",
      universityId = PyqCatalog.UNIVERSITY_KASHMIR_ID,
      universityName = "University of Kashmir",
      semester = 4,
      pyqSubjectId = "pyq_s4_pharmacology_pathology_genetics",
      pyqSubjectName = "Pharmacology, Pathology and Genetics",
      isActive = true,
      includePdfUrl = false
    )
    repo.applyCloudBooks(listOf(kuSem4PharmaPaper, kuSem4PharmaPaper.copy(), juSem4PharmaPaper, unpublishedKuPaper, nonPdfKuPaper))

    val viewModel = NursingViewModel(repo)
    var openedPdfId: String? = null

    composeTestRule.setContent {
      MyApplicationTheme {
        PreviousYearQuestionPapersScreen(
          initialUniversityId = null,
          viewModel = viewModel,
          onBackClick = {},
          onReadPdf = { id -> openedPdfId = id }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Step 1: University list shows all 3 universities
    composeTestRule.onNodeWithTag("pyq_university_card_${PyqCatalog.UNIVERSITY_JAMMU_ID}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pyq_university_card_${PyqCatalog.UNIVERSITY_KASHMIR_ID}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pyq_university_list")
      .performScrollToNode(hasTestTag("pyq_university_card_${PyqCatalog.UNIVERSITY_IUST_ID}"))
    composeTestRule.onNodeWithTag("pyq_university_card_${PyqCatalog.UNIVERSITY_IUST_ID}").assertIsDisplayed()

    // Tap University of Kashmir -> Step 2: Semesters 1–7 ONLY (no Semester 8)
    composeTestRule.onNodeWithTag("pyq_university_list")
      .performScrollToNode(hasTestTag("pyq_university_card_${PyqCatalog.UNIVERSITY_KASHMIR_ID}"))
    composeTestRule.onNodeWithTag("pyq_university_card_${PyqCatalog.UNIVERSITY_KASHMIR_ID}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_semester_card_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pyq_semester_list").performScrollToNode(hasTestTag("pyq_semester_card_7"))
    composeTestRule.onNodeWithTag("pyq_semester_card_7").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pyq_semester_card_8").assertDoesNotExist()

    // Tap Semester 4 -> Step 3: ONLY the 2 assigned Semester 4 subjects
    composeTestRule.onNodeWithTag("pyq_semester_list").performScrollToNode(hasTestTag("pyq_semester_card_4"))
    composeTestRule.onNodeWithTag("pyq_semester_card_4").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_subject_header").assertTextEquals("Semester 4 Subjects (2)")
    composeTestRule.onNodeWithTag("pyq_subject_card_pyq_s4_pharmacology_pathology_genetics").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pyq_subject_card_pyq_s4_msn_2").assertIsDisplayed()

    // Tap Pharmacology, Pathology and Genetics -> Step 4: ONLY genuine published KU PDF paper
    composeTestRule.onNodeWithTag("pyq_subject_card_pyq_s4_pharmacology_pathology_genetics").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_papers_header").assertTextEquals("Published PDF Papers (1)")
    composeTestRule.onNodeWithTag("pyq_paper_card_${kuSem4PharmaPaper.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pyq_paper_card_${juSem4PharmaPaper.id}").assertDoesNotExist()
    composeTestRule.onNodeWithTag("pyq_paper_card_${unpublishedKuPaper.id}").assertDoesNotExist()
    composeTestRule.onNodeWithTag("pyq_paper_card_${nonPdfKuPaper.id}").assertDoesNotExist()

    // Tap Read PDF -> opens native PDF reader with Google Drive PDF paper
    composeTestRule.onNodeWithTag("pyq_read_pdf_${kuSem4PharmaPaper.id}").performClick()
    composeTestRule.waitForIdle()
    assertEquals(kuSem4PharmaPaper.id, openedPdfId)

    // Step back to Subject list -> select Medical Surgical Nursing-II (no papers) -> clean empty state
    composeTestRule.onNodeWithTag("pyq_back_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_subject_card_pyq_s4_msn_2").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_papers_header").assertTextEquals("Published PDF Papers (0)")
    composeTestRule.onNodeWithTag("pyq_empty_state").assertIsDisplayed()
    composeTestRule.onNodeWithText("No question papers published yet").assertIsDisplayed()
  }
}
