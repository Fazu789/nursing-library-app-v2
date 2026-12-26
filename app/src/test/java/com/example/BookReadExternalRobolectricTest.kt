package com.example

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.BookSourceType
import com.example.data.GoogleDriveLinkHelper
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.model.Book
import com.example.ui.NursingViewModel
import com.example.ui.screens.BookDetailScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BookReadExternalRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun createBook(
    id: String,
    title: String = "Fundamentals of Nursing",
    sourceType: BookSourceType = BookSourceType.CATALOG,
    sourceUrl: String? = null,
    driveFileId: String? = null,
    pdfUrl: String? = null
  ): Book = Book(
    id = id,
    title = title,
    author = "Potter & Perry",
    edition = "11th Ed",
    categoryId = "inc_found",
    categoryName = "Nursing Foundations",
    publisher = "Elsevier",
    year = "2024",
    pages = 1200,
    isbn = "978-0323810340",
    description = "Core nursing textbook.",
    semesters = listOf(1, 2),
    sourceType = sourceType,
    sourceUrl = sourceUrl,
    driveFileId = driveFileId,
    pdfUrl = pdfUrl,
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED
  )

  @Test
  fun `resolvedExternalReadUrl validates Google Drive and HTTPS links while rejecting invalid URLs`() {
    val driveId = "1ReadExtDriveBookId000001"
    val driveShare = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveId)
    val driveBook = createBook(
      id = "book_drive",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      sourceUrl = driveShare,
      driveFileId = driveId,
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveId)
    )
    assertEquals(driveShare, driveBook.resolvedExternalReadUrl)
    assertTrue(driveBook.hasValidExternalReadUrl)

    val driveIdOnlyBook = createBook(
      id = "book_drive_id_only",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      driveFileId = driveId
    )
    assertEquals(driveShare, driveIdOnlyBook.resolvedExternalReadUrl)

    val directHttpsBook = createBook(
      id = "book_https",
      pdfUrl = "https://library.nursingedu.org/textbooks/medsurg.pdf"
    )
    assertEquals(
      "https://library.nursingedu.org/textbooks/medsurg.pdf",
      directHttpsBook.resolvedExternalReadUrl
    )

    // Invalid, insecure, placeholder, whitespace, or empty URLs must resolve to null
    val invalidCandidates = listOf(
      createBook(id = "book_empty"),
      createBook(id = "book_http", pdfUrl = "http://insecure.example.com/book.pdf"),
      createBook(id = "book_js", sourceUrl = "javascript:alert(1)"),
      createBook(id = "book_file", pdfUrl = "file:///sdcard/Download/book.pdf"),
      createBook(id = "book_placeholder", pdfUrl = "n/a", sourceUrl = "unavailable"),
      createBook(id = "book_spaces", sourceUrl = "https://example.com/my book.pdf")
    )
    invalidCandidates.forEach { invalidBook ->
      assertNull(
        "Expected null resolvedExternalReadUrl for ${invalidBook.id}",
        invalidBook.resolvedExternalReadUrl
      )
      assertFalse(
        "Expected hasValidExternalReadUrl=false for ${invalidBook.id}",
        invalidBook.hasValidExternalReadUrl
      )
    }
  }

  @Test
  fun `BookDetailScreen shows Read External for Google Drive book and launches ACTION_VIEW while keeping existing actions`() {
    val driveId = "1BookDetailDriveExt000001"
    val expectedShareUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveId)
    val driveBook = createBook(
      id = "book_drive_detail",
      title = "Brunner Medical-Surgical Nursing",
      sourceType = BookSourceType.GOOGLE_DRIVE,
      sourceUrl = expectedShareUrl,
      driveFileId = driveId,
      pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveId)
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(driveBook)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    var readInAppClicked = false
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        BookDetailScreen(
          bookId = driveBook.id,
          viewModel = viewModel,
          onBackClick = {},
          onReadBook = { readInAppClicked = true }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Verify all expected actions are visible
    composeTestRule.onNodeWithTag("book_detail_read_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_download_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_bookmark_action").assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_read_external_button")
      .performScrollTo()
      .assertIsDisplayed()
      .assertTextContains("Read External")

    // Tap Read External -> launches ACTION_VIEW with Google Drive share URL
    composeTestRule.onNodeWithTag("book_detail_read_external_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertFalse("Read External must not invoke in-app reader callback", readInAppClicked)
    val app = ApplicationProvider.getApplicationContext<Application>()
    val startedIntent = Shadows.shadowOf(app).nextStartedActivity
    assertNotNull("Expected ACTION_VIEW intent for Read External", startedIntent)
    assertEquals(Intent.ACTION_VIEW, startedIntent.action)
    assertEquals(expectedShareUrl, startedIntent.dataString)

    // Verify existing Bookmark and Read In-App remain functional
    composeTestRule.onNodeWithTag("book_detail_bookmark_action").performClick()
    composeTestRule.waitForIdle()
    assertTrue(viewModel.studentProfile.value.bookmarkedBookIds.contains(driveBook.id))

    composeTestRule.onNodeWithTag("book_detail_read_button").performClick()
    composeTestRule.waitForIdle()
    assertTrue(readInAppClicked)
  }

  @Test
  fun `BookDetailScreen supports direct HTTPS book links in Dark Mode`() {
    val httpsUrl = "https://nursing.edu.org/pdfs/community_health.pdf"
    val httpsBook = createBook(
      id = "book_https_dark",
      title = "Community Health Nursing",
      pdfUrl = httpsUrl
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(httpsBook)
    )
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        BookDetailScreen(
          bookId = httpsBook.id,
          viewModel = viewModel,
          onBackClick = {},
          onReadBook = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("book_detail_read_external_button")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()

    val app = ApplicationProvider.getApplicationContext<Application>()
    val startedIntent = Shadows.shadowOf(app).nextStartedActivity
    assertNotNull(startedIntent)
    assertEquals(Intent.ACTION_VIEW, startedIntent.action)
    assertEquals(httpsUrl, startedIntent.dataString)
  }

  @Test
  fun `BookDetailScreen hides Read External button when book has no valid HTTPS URL`() {
    val noUrlBook = createBook(
      id = "book_no_external_url",
      title = "Offline Reference Manual",
      sourceUrl = "http://insecure.example.com/manual.pdf",
      pdfUrl = "n/a"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(noUrlBook)
    )
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        BookDetailScreen(
          bookId = noUrlBook.id,
          viewModel = viewModel,
          onBackClick = {},
          onReadBook = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("book_detail_read_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_bookmark_action").assertIsDisplayed()
    composeTestRule.onNodeWithTag("book_detail_read_external_button").assertDoesNotExist()
  }

  @Test
  fun `BookDetailScreen handles missing browser app gracefully with Snackbar and no crash`() {
    val httpsBook = createBook(
      id = "book_missing_browser",
      title = "Pediatric Nursing",
      pdfUrl = "https://nursing.edu.org/pdfs/pediatrics.pdf"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(httpsBook)
    )
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      val baseContext = LocalContext.current
      val noBrowserContext = object : ContextWrapper(baseContext) {
        override fun startActivity(intent: Intent?) {
          throw ActivityNotFoundException("No browser installed")
        }
      }
      CompositionLocalProvider(LocalContext provides noBrowserContext) {
        MyApplicationTheme(darkTheme = false) {
          BookDetailScreen(
            bookId = httpsBook.id,
            viewModel = viewModel,
            onBackClick = {},
            onReadBook = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("book_detail_read_external_button")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(
      "No PDF reader or web browser is installed to open this document."
    ).assertIsDisplayed()
  }
}
