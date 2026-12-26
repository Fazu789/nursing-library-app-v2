package com.example

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.BookSourceType
import com.example.data.GoogleDriveLinkHelper
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.SubjectCategoryCatalog
import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.BookDetailScreen
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SubjectDetailScreen
import com.example.ui.screens.SubjectSection
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class BooksBackNavigationRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun createViewModelWithCommunityHealthAndAnatomyBooks(): NursingViewModel {
    val seededBooks = buildList {
      // Anatomy book in Semester 1
      add(
        Book(
          id = "book_anat_01",
          title = "Applied Anatomy Core Textbook",
          author = "B.D. Chaurasia",
          edition = "9th Edition",
          categoryId = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
          categoryName = SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME,
          publisher = "CBS Publishers",
          year = "2024",
          pages = 420,
          isbn = "978-9354660101",
          description = "Anatomy textbook for Semester 1.",
          bookType = BookType.TEXTBOOK,
          origin = BookOrigin.INDIAN,
          semesters = listOf(1),
          isRecommended = true,
          isPdfReady = true,
          sourceType = BookSourceType.GOOGLE_DRIVE,
          driveFileId = "1AnatTestFileId00000001",
          sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl("1AnatTestFileId00000001"),
          pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1AnatTestFileId00000001"),
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED
        )
      )

      // 10 Community Health Nursing books (Semesters 5 & 7) so the list is genuinely scrollable
      for (idx in 1..10) {
        val padded = idx.toString().padStart(2, '0')
        val driveId = "1CommHealthDriveFileId00$padded"
        add(
          Book(
            id = "book_comm_$padded",
            title = "Community Health Nursing Guide Volume $padded",
            author = "K. Park & BT Basavanthappa",
            edition = "${idx}th Edition",
            categoryId = "inc_comm",
            categoryName = "Community Health Nursing I and II",
            publisher = "Jaypee Brothers",
            year = (2016 + idx).toString(),
            pages = 380 + idx * 10,
            isbn = "978-93527070$padded",
            description = "Community Health Nursing volume $padded covering epidemiology and national health programs.",
            bookType = BookType.TEXTBOOK,
            origin = BookOrigin.INDIAN,
            semesters = listOf(5, 7),
            isRecommended = true,
            isPdfReady = true,
            sourceType = BookSourceType.GOOGLE_DRIVE,
            driveFileId = driveId,
            sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveId),
            pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveId),
            verificationStatus = PdfVerificationStatus.PDF_VERIFIED
          )
        )
      }
    }

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = seededBooks
    )

    // Log in as active student for student Books back-navigation flows
    val studentLoginRes = repo.login(TestFixtures.testStudent.email, "student123", remember = true)
    assertTrue("Student login should succeed in local test repo", studentLoginRes.isSuccess)

    return NursingViewModel(repo)
  }

  /**
   * Minimal navigation host mirroring MainActivity's `when (destination)` composition replacement
   * (so LibraryScreen / SubjectDetailScreen truly leave composition on push and re-enter on pop)
   * and supporting both toolbar Back and Android system Back via `BackHandler`.
   */
  @Composable
  private fun BooksNavigationTestHost(viewModel: NursingViewModel) {
    val destination by viewModel.currentDestination.collectAsState()

    BackHandler(enabled = destination !is ScreenDestination.Main) {
      viewModel.navigateBack()
    }

    Box(modifier = Modifier.fillMaxSize()) {
      when (val dest = destination) {
        is ScreenDestination.Main -> {
          LibraryScreen(
            viewModel = viewModel,
            onOpenBook = { viewModel.navigateTo(ScreenDestination.BookDetail(it)) },
            onReadBook = { viewModel.navigateTo(ScreenDestination.PdfReader(it)) },
            onOpenSubject = { viewModel.navigateTo(ScreenDestination.SubjectDetail(it)) }
          )
        }

        is ScreenDestination.SubjectDetail -> {
          SubjectDetailScreen(
            categoryId = dest.categoryId,
            viewModel = viewModel,
            onBackClick = { viewModel.navigateBack() },
            onOpenBook = { viewModel.navigateTo(ScreenDestination.BookDetail(it)) },
            onReadBook = { viewModel.navigateTo(ScreenDestination.PdfReader(it)) },
            onStartQuiz = {},
            onOpenProcedure = {}
          )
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
          // Lightweight stand-in for PdfReader toolbar Back without triggering real network PDF downloads
          Column(modifier = Modifier.fillMaxSize().testTag("mock_pdf_reader_${dest.bookId}")) {
            Button(
              onClick = { viewModel.navigateBack() },
              modifier = Modifier.testTag("pdf_toolbar_back")
            ) {
              Text("Back from PDF")
            }
          }
        }

        else -> Unit
      }
    }
  }

  @Test
  fun `exiting book and PDF from Community Health Nursing in All Books restores category and scroll position`() {
    val viewModel = createViewModelWithCommunityHealthAndAnatomyBooks()

    composeTestRule.setContent {
      MyApplicationTheme {
        BooksNavigationTestHost(viewModel)
      }
    }

    // 1. Switch to All Books and select Community Health Nursing category chip
    composeTestRule.onNodeWithTag("library_mode_ALL_BOOKS").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("library_category_chips_row")
      .performScrollToKey("inc_comm")
    composeTestRule.onNodeWithTag("library_category_chip_inc_comm").performClick()
    composeTestRule.waitForIdle()

    assertEquals(LibraryBrowseMode.ALL_BOOKS, viewModel.libraryNavigationState.value.browseMode)
    assertEquals("inc_comm", viewModel.libraryNavigationState.value.selectedCategoryId)

    // 2. Scroll the Community Health Nursing book list down to an item below the fold
    composeTestRule.onNodeWithTag("all_books_list").performScrollToIndex(5)
    composeTestRule.waitForIdle()
    val savedIndexBeforeOpen = viewModel.libraryNavigationState.value.allBooksScrollFor("inc_comm").firstVisibleItemIndex
    assertTrue("Expected scrolled index > 0 before opening book, was $savedIndexBeforeOpen", savedIndexBeforeOpen > 0)

    // 3. Open BookDetail -> PdfReader directly from Community Health Nursing
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.BookDetail("book_comm_05"))
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("book_detail_back_button").assertExists()

    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.PdfReader("book_comm_05"))
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("mock_pdf_reader_book_comm_05").assertExists()

    // 4. Exit PDF via toolbar Back -> returns to BookDetail
    composeTestRule.onNodeWithTag("pdf_toolbar_back").performClick()
    composeTestRule.waitForIdle()
    assertTrue(viewModel.currentDestination.value is ScreenDestination.BookDetail)

    // 5. Exit BookDetail via toolbar Back -> restores LibraryScreen on ALL_BOOKS + Community Health Nursing (NOT Anatomy)
    composeTestRule.onNodeWithTag("book_detail_back_button").performClick()
    composeTestRule.waitForIdle()

    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertEquals(LibraryBrowseMode.ALL_BOOKS, viewModel.libraryNavigationState.value.browseMode)
    assertEquals("inc_comm", viewModel.libraryNavigationState.value.selectedCategoryId)
    assertEquals(
      savedIndexBeforeOpen,
      viewModel.libraryNavigationState.value.allBooksScrollFor("inc_comm").firstVisibleItemIndex
    )
    composeTestRule.onNodeWithTag("all_books_list").assertExists()
    composeTestRule.onNodeWithText("Applied Anatomy Core Textbook").assertDoesNotExist()

    // 6. Re-open PDF directly and exit via Android system Back (navigateBack) -> still restores Community Health Nursing & scroll
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.PdfReader("book_comm_05"))
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("mock_pdf_reader_book_comm_05").assertExists()

    composeTestRule.runOnIdle {
      assertTrue(viewModel.navigateBack())
    }
    composeTestRule.waitForIdle()

    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertEquals(LibraryBrowseMode.ALL_BOOKS, viewModel.libraryNavigationState.value.browseMode)
    assertEquals("inc_comm", viewModel.libraryNavigationState.value.selectedCategoryId)
    assertEquals(
      savedIndexBeforeOpen,
      viewModel.libraryNavigationState.value.allBooksScrollFor("inc_comm").firstVisibleItemIndex
    )
  }

  @Test
  fun `exiting book from Semester 5 restores Semester 5 selection and scroll position instead of Semester 1 Anatomy`() {
    val viewModel = createViewModelWithCommunityHealthAndAnatomyBooks()

    composeTestRule.setContent {
      MyApplicationTheme {
        BooksNavigationTestHost(viewModel)
      }
    }

    // 1. Switch to Browse by Semester and choose Semester V
    composeTestRule.onNodeWithTag("library_mode_SEMESTERS").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("semester_chips_row").performScrollToIndex(4)
    composeTestRule.onNodeWithTag("sem_chip_5").performClick()
    composeTestRule.waitForIdle()

    assertEquals(LibraryBrowseMode.SEMESTERS, viewModel.libraryNavigationState.value.browseMode)
    assertEquals(5, viewModel.libraryNavigationState.value.selectedSemester)
    composeTestRule.onNodeWithText("Semester V Curriculum Courses").assertExists()

    // 2. Scroll the Semester 5 list down
    composeTestRule.onNodeWithTag("semester_books_list").performScrollToIndex(5)
    composeTestRule.waitForIdle()
    val savedSem5Index = viewModel.libraryNavigationState.value.semesterScrollFor(5).firstVisibleItemIndex
    assertTrue("Expected scrolled index > 0 in Semester 5 list, was $savedSem5Index", savedSem5Index > 0)

    // 3. Open a Semester 5 Community Health book & PDF, then press Back twice
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.BookDetail("book_comm_04"))
      viewModel.navigateTo(ScreenDestination.PdfReader("book_comm_04"))
    }
    composeTestRule.waitForIdle()

    // Toolbar Back from PDF
    composeTestRule.onNodeWithTag("pdf_toolbar_back").performClick()
    composeTestRule.waitForIdle()
    // System Back from BookDetail
    composeTestRule.runOnIdle {
      assertTrue(viewModel.navigateBack())
    }
    composeTestRule.waitForIdle()

    // 4. Verify Semester V (not Semester I / Anatomy) and scroll position are restored
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertEquals(LibraryBrowseMode.SEMESTERS, viewModel.libraryNavigationState.value.browseMode)
    assertEquals(5, viewModel.libraryNavigationState.value.selectedSemester)
    assertEquals(
      savedSem5Index,
      viewModel.libraryNavigationState.value.semesterScrollFor(5).firstVisibleItemIndex
    )
    composeTestRule.onNodeWithText("Semester V Curriculum Courses").assertExists()
    composeTestRule.onNodeWithText("Semester I Curriculum Courses").assertDoesNotExist()
  }

  @Test
  fun `exiting book from Community Health Nursing SubjectDetail restores SubjectDetail section scroll and Subjects list scroll`() {
    val viewModel = createViewModelWithCommunityHealthAndAnatomyBooks()

    composeTestRule.setContent {
      MyApplicationTheme {
        BooksNavigationTestHost(viewModel)
      }
    }

    // 1. In default SUBJECTS mode, scroll down to Community Health Nursing and open it
    composeTestRule.onNodeWithTag("subjects_list").performScrollToKey("inc_comm")
    composeTestRule.waitForIdle()
    val savedSubjectsIndex = viewModel.libraryNavigationState.value.subjectsListScroll.firstVisibleItemIndex
    assertTrue("Expected subjects_list scroll index > 0, was $savedSubjectsIndex", savedSubjectsIndex > 0)

    composeTestRule.onNodeWithText("Community Health Nursing I and II").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.SubjectDetail("inc_comm"), viewModel.currentDestination.value)

    // 2. Switch SubjectDetail section tab to INDIAN and scroll down
    composeTestRule.onNodeWithTag("subject_section_tab_INDIAN").performClick()
    composeTestRule.waitForIdle()
    assertEquals(SubjectSection.INDIAN, viewModel.subjectDetailStates.value["inc_comm"]?.selectedSection)

    composeTestRule.onNodeWithTag("subject_detail_list").performScrollToIndex(5)
    composeTestRule.waitForIdle()
    val savedSubjectDetailIndex = viewModel.subjectDetailStates.value["inc_comm"]
      ?.scrollFor(SubjectSection.INDIAN)?.firstVisibleItemIndex ?: 0
    assertTrue("Expected subject_detail_list scroll index > 0, was $savedSubjectDetailIndex", savedSubjectDetailIndex > 0)

    // 3. Navigate into BookDetail -> PdfReader
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.BookDetail("book_comm_03"))
      viewModel.navigateTo(ScreenDestination.PdfReader("book_comm_03"))
    }
    composeTestRule.waitForIdle()

    // 4. Back #1 (toolbar Back from PDF) -> BookDetail
    composeTestRule.onNodeWithTag("pdf_toolbar_back").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.BookDetail("book_comm_03"), viewModel.currentDestination.value)

    // 5. Back #2 (system Back from BookDetail) -> SubjectDetail for Community Health Nursing (NOT Anatomy) with INDIAN tab + scroll
    composeTestRule.runOnIdle {
      assertTrue(viewModel.navigateBack())
    }
    composeTestRule.waitForIdle()

    assertEquals(ScreenDestination.SubjectDetail("inc_comm"), viewModel.currentDestination.value)
    composeTestRule.onAllNodesWithText("Community Health Nursing I and II").onFirst().assertExists()
    assertEquals(SubjectSection.INDIAN, viewModel.subjectDetailStates.value["inc_comm"]?.selectedSection)
    assertEquals(
      savedSubjectDetailIndex,
      viewModel.subjectDetailStates.value["inc_comm"]?.scrollFor(SubjectSection.INDIAN)?.firstVisibleItemIndex
    )

    // 6. Back #3 (toolbar Back from SubjectDetail) -> LibraryScreen SUBJECTS mode with preserved subjects_list scroll
    composeTestRule.onNodeWithTag("subject_detail_back").performClick()
    composeTestRule.waitForIdle()

    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertEquals(LibraryBrowseMode.SUBJECTS, viewModel.libraryNavigationState.value.browseMode)
    assertEquals(
      savedSubjectsIndex,
      viewModel.libraryNavigationState.value.subjectsListScroll.firstVisibleItemIndex
    )
  }

  @Test
  fun `SubjectDetailScreen resolves Community Health Nursing by name or code without falling back to Anatomy`() {
    val viewModel = createViewModelWithCommunityHealthAndAnatomyBooks()

    composeTestRule.setContent {
      MyApplicationTheme {
        SubjectDetailScreen(
          categoryId = "Community Health Nursing I and II",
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
    composeTestRule.onAllNodesWithText("Community Health Nursing I and II").onFirst().assertExists()
    composeTestRule.onNodeWithText(SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_NAME).assertDoesNotExist()
  }
}
