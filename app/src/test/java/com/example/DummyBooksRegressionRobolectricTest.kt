package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.data.MockDataProvider
import com.example.data.NursingRepository
import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.data.model.StudentProfile
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.ClinicalStudyScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.PdfReaderScreen
import com.example.ui.screens.ResearchScreen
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
class DummyBooksRegressionRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val formerDummyBookIds = setOf(
    "b1", "b2", "b3", "b4", "b5", "b6", "b7", "b7_ref", "b8", "b9", "b10", "b11", "b12", "b13", "b14"
  )

  @Test
  fun `production MockDataProvider and NursingRepository contain zero dummy data while preserving 20 INC subjects`() {
    // Genuine INC curriculum subject catalog preserved with zero placeholder counts
    assertEquals(20, MockDataProvider.categories.size)
    assertTrue(
      "All INC subjects must initialize with 0 placeholder book counts",
      MockDataProvider.categories.all { it.bookCount == 0 }
    )

    // All former dummy/sample lists must be empty
    assertTrue(MockDataProvider.sampleBooks.isEmpty())
    assertTrue(MockDataProvider.researchPapers.isEmpty())
    assertTrue(MockDataProvider.studyMaterials.isEmpty())
    assertTrue(MockDataProvider.clinicalProcedures.isEmpty())
    assertTrue(MockDataProvider.carePlans.isEmpty())
    assertTrue(MockDataProvider.drugs.isEmpty())
    assertTrue(MockDataProvider.mcqQuestions.isEmpty())
    assertTrue(MockDataProvider.pendingResources.isEmpty())

    // Default StudentProfile must contain zero fake names, streaks, hours, or bookmarks
    val defaultProfile = StudentProfile()
    assertEquals("", defaultProfile.studentName)
    assertEquals(0, defaultProfile.studyStreakDays)
    assertEquals(0.0, defaultProfile.hoursLogged, 0.001)
    assertEquals(0, defaultProfile.booksReadCount)
    assertEquals(0, defaultProfile.solvedMcqCount)
    assertEquals(0, defaultProfile.averageScorePercent)
    assertTrue(defaultProfile.bookmarkedBookIds.isEmpty())
    assertTrue(defaultProfile.savedPaperIds.isEmpty())
    assertTrue(defaultProfile.savedMaterialIds.isEmpty())

    // Fresh NursingRepository in both cloud and local modes starts with zero dummy content
    listOf(true, false).forEach { cloudMode ->
      val repo = NursingRepository(useCloudBackend = cloudMode)
      assertEquals(20, repo.categories.value.size)
      assertTrue(repo.books.value.isEmpty())
      assertTrue(repo.researchPapers.value.isEmpty())
      assertTrue(repo.sampleResearchPapers.value.isEmpty())
      assertTrue(repo.syllabusEntries.value.isEmpty())
      assertTrue(repo.studyMaterials.value.isEmpty())
      assertTrue(repo.procedures.value.isEmpty())
      assertTrue(repo.carePlans.value.isEmpty())
      assertTrue(repo.drugs.value.isEmpty())
      assertTrue(repo.mcqs.value.isEmpty())
      assertTrue(repo.pendingResources.value.isEmpty())
      assertTrue(repo.notifications.value.isEmpty())
    }
  }

  @Test
  fun `cloud backend never seeds sampleBooks on startup and never re-injects deleted dummy IDs`() {
    val repo = NursingRepository(useCloudBackend = true)

    // 1. Fresh startup in cloud mode must contain ZERO sampleBooks
    assertTrue("Cloud catalog must start empty before Firestore sync", repo.books.value.isEmpty())
    assertTrue("No former dummy IDs should exist on startup", repo.books.value.none { it.id in formerDummyBookIds })

    // 2. Cloud Firestore emits 1 genuine admin-approved book (all dummy books absent/deleted in Firestore)
    val genuineBook = Book(
      id = "book_fac_custom_001",
      title = "Approved Clinical Obstetrics Handbook",
      author = "Prof. Anita Verma",
      edition = "2nd Edition",
      categoryId = "inc_obg",
      categoryName = "Midwifery / Obstetrics and Gynaecology (OBG) Nursing I and II",
      publisher = "Faculty Education Series",
      year = "2026",
      pages = 310,
      isbn = "INC-9001",
      description = "Verified faculty-approved clinical obstetrics guide.",
      bookType = BookType.TEXTBOOK,
      origin = BookOrigin.INDIAN,
      semesters = listOf(6, 7),
      isRecommended = true,
      isPdfReady = true,
      isFeatured = false,
      isRecentlyAdded = true
    )
    repo.applyCloudBooks(listOf(genuineBook))

    assertEquals(1, repo.books.value.size)
    assertEquals("book_fac_custom_001", repo.books.value.single().id)
    assertTrue(
      "Deleted/missing dummy book IDs must NEVER be merged back into Firestore snapshot",
      repo.books.value.none { it.id in formerDummyBookIds }
    )

    // 3. Even if Cloud Firestore later emits an empty catalog (all dummy & test books deleted),
    // local state must clear to empty rather than retaining stale or sample books
    repo.applyCloudBooks(emptyList())
    assertTrue("Empty Firestore snapshot must clear catalog to emptyList()", repo.books.value.isEmpty())

    // 4. Simulated app restart (new NursingRepository instance in cloud mode) stays free of sampleBooks
    val restartedRepo = NursingRepository(useCloudBackend = true)
    assertTrue(restartedRepo.books.value.isEmpty())
  }

  @Test
  fun `unauthenticated cloud backend never injects dummy books or dummy users and logout stays clean`() = runTest {
    val repo = NursingRepository(useCloudBackend = true)
    val viewModel = NursingViewModel(repo)

    assertTrue(repo.books.value.isEmpty())
    assertTrue(repo.allUsers.value.isEmpty())

    // Unauthenticated state keeps currentUser null and injects ZERO dummy books/users
    assertNull(viewModel.currentUser.value)
    assertTrue("Unauthenticated cloud mode must never seed sampleBooks", repo.books.value.isEmpty())
    assertTrue(repo.books.value.none { it.id in formerDummyBookIds })
    assertTrue("Unauthenticated cloud mode must never seed dummy users", repo.allUsers.value.isEmpty())

    // Direct local login is permanently rejected when cloud backend is active
    val directLogin = repo.login("admin@nursinglibrary.org", "adminPass123")
    assertTrue(directLogin.isFailure)
    assertTrue(directLogin.exceptionOrNull() is SecurityException)

    // Logout keeps zero dummy books and zero dummy users
    viewModel.logout()
    assertNull(viewModel.currentUser.value)
    assertTrue(repo.books.value.isEmpty())
    assertTrue(repo.books.value.none { it.id in formerDummyBookIds })
  }

  @Test
  fun `home screen hides fake metrics, displays empty states cleanly, and shows genuine approved books when present`() {
    val repo = NursingRepository(useCloudBackend = true)
    repo.applyCloudBooks(emptyList())
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        HomeScreen(
          viewModel = viewModel,
          onNavigateToTab = {},
          onOpenBook = {},
          onOpenCategory = {},
          onStartQuiz = {},
          onOpenProcedure = {},
          onOpenSearch = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Former hardcoded fake hero metrics must never appear
    composeTestRule.onNodeWithText("88%").assertDoesNotExist()
    composeTestRule.onNodeWithText("64h").assertDoesNotExist()
    composeTestRule.onNodeWithText("Faizan Magray", substring = true).assertDoesNotExist()

    // Clean empty states for books, clinical procedures, and research papers
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_empty_books_card"))
    composeTestRule.onNodeWithTag("home_empty_books_card").assertIsDisplayed()
    composeTestRule.onNodeWithText("No approved textbooks published in catalog yet.").assertIsDisplayed()

    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_empty_clinical_card"))
    composeTestRule.onNodeWithTag("home_empty_clinical_card").assertIsDisplayed()

    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_empty_research_card"))
    composeTestRule.onNodeWithTag("home_empty_research_card").assertIsDisplayed()

    // Genuine approved book (even with isFeatured = false) surfaces cleanly without any dummy books
    val genuineApproved = Book(
      id = "book_approved_peads_1",
      title = "Genuine Pediatrics Care Guide",
      author = "Dr. Kavita Rao",
      edition = "1st Edition",
      categoryId = "inc_child",
      categoryName = "Child Health Nursing I and II (Paediatrics)",
      publisher = "Faculty Education Series",
      year = "2026",
      pages = 240,
      isbn = "INC-4421",
      description = "Approved pediatric nursing resource.",
      bookType = BookType.TEXTBOOK,
      origin = BookOrigin.INDIAN,
      semesters = listOf(5, 6),
      isRecommended = true,
      isPdfReady = true,
      isFeatured = false,
      isRecentlyAdded = true
    )
    repo.applyCloudBooks(listOf(genuineApproved))
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("home_empty_books_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasText("Genuine Pediatrics Care Guide", substring = true))
    composeTestRule.onNodeWithText("Genuine Pediatrics Care Guide", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Potter & Perry", substring = true).assertDoesNotExist()
  }

  @Test
  fun `clinical study and research screens render clean empty states when no published data exists`() {
    val repo = NursingRepository(useCloudBackend = true)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ClinicalStudyScreen(
          viewModel = viewModel,
          onOpenProcedure = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("clinical_empty_procedures").assertIsDisplayed()
    composeTestRule.onNodeWithText("Care Plans (0)").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("clinical_empty_care_plans").assertIsDisplayed()
    composeTestRule.onNodeWithText("Drug Directory (0)").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("clinical_empty_drugs").assertIsDisplayed()
  }

  @Test
  fun `research screen displays clean empty state without bundled sample reference entries`() {
    val repo = NursingRepository(useCloudBackend = true)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ResearchScreen(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("research_empty_state").assertIsDisplayed()
    composeTestRule.onNodeWithTag("research_sample_section_header").assertDoesNotExist()
    composeTestRule.onNodeWithText("Sample Reference", substring = true).assertDoesNotExist()
  }

  @Test
  fun `pdf reader shows unavailable state instead of fabricating chapter text when book has no pdf`() {
    val bookWithoutPdf = Book(
      id = "book_no_pdf_01",
      title = "Clinical Nursing Reference Without PDF",
      author = "Dr. S. Nair",
      edition = "1st Edition",
      categoryId = "inc_found",
      categoryName = "Nursing Foundations I and II",
      publisher = "INC Press",
      year = "2026",
      pages = 200,
      isbn = "INC-1010",
      description = "Record pending PDF attachment.",
      bookType = BookType.TEXTBOOK,
      origin = BookOrigin.INDIAN,
      semesters = listOf(1),
      isRecommended = true,
      isPdfReady = false,
      pdfUrl = null
    )
    val repo = NursingRepository(useCloudBackend = true)
    repo.applyCloudBooks(listOf(bookWithoutPdf))
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        PdfReaderScreen(
          bookId = bookWithoutPdf.id,
          viewModel = viewModel,
          onBackClick = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("reader_pdf_unavailable").assertIsDisplayed()
    composeTestRule.onNodeWithText("PDF not available").assertIsDisplayed()
    composeTestRule.onNodeWithText("Chapter 1: Clinical Orientation & Nursing Concepts").assertDoesNotExist()
  }

  @Test
  fun `admin catalog shows empty state when no genuine cloud books remain`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    composeTestRule.waitForIdle()
    assertTrue(viewModel.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_tab_catalog").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_empty_catalog_state").assertIsDisplayed()
  }
}
