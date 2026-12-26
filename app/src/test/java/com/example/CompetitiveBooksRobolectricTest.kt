package com.example

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.BookDownloadManager
import com.example.data.BookPdfLoadResult
import com.example.data.CompetitiveBook
import com.example.data.CompetitiveBookInput
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveBooksCatalog
import com.example.data.NursingRepository
import com.example.data.OfflineFileCheck
import com.example.data.PdfVerificationStatus
import com.example.data.model.Book
import com.example.data.model.OfflineDocumentType
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationDeepLink
import com.example.data.notifications.NotificationEventIds
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.CompetitiveBookDetailScreen
import com.example.ui.screens.CompetitiveBooksScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PdfReaderScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CompetitiveBooksRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  private val adminUser = UserAccount(
    id = "admin_comp_1",
    fullName = "Admin Nursing",
    email = "admin.comp@nursing.edu",
    role = UserRole.ADMIN,
    institution = "Nursing Library",
    course = "Administration",
    semesterOrYear = 1,
    isActive = true
  )

  private val inactiveAdmin = adminUser.copy(
    id = "admin_inactive_1",
    email = "inactive.admin@nursing.edu",
    isActive = false
  )

  private val studentUser = UserAccount(
    id = "student_comp_1",
    fullName = "Amina Nurse",
    email = "amina@nursing.edu",
    role = UserRole.STUDENT,
    institution = "GMC Nursing College",
    course = "B.Sc. Nursing",
    semesterOrYear = 6,
    isActive = true
  )

  private val teacherUser = UserAccount(
    id = "teacher_comp_1",
    fullName = "Prof. Sharma",
    email = "sharma@nursing.edu",
    role = UserRole.TEACHER,
    institution = "GMC Nursing College",
    course = "Faculty",
    semesterOrYear = 1,
    isActive = true
  )

  private val allTestUsers = listOf(adminUser, inactiveAdmin, studentUser, teacherUser)

  private fun recordingDispatcher(recordedIds: MutableList<String>) = object : PushNotificationDispatcher {
    override suspend fun dispatchCampaign(
      campaignId: String,
      firebaseIdToken: String?,
      isRetry: Boolean
    ): PushCampaignDispatchResult {
      recordedIds += campaignId
      return PushCampaignDispatchResult.Processed(
        status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
        targetUserCount = 2,
        inboxWrittenCount = 2,
        fcmAcceptedCount = 2,
        fcmFailedCount = 0,
        invalidTokensCleanedCount = 0,
        batchCount = 1
      )
    }
  }

  private fun minimalValidPdfBytes(): ByteArray =
    "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Kids [] /Count 0 >> endobj\ntrailer << /Root 1 0 R >>\n%%EOF\n".toByteArray()

  private fun mockPdfClient(bytes: ByteArray = minimalValidPdfBytes()): OkHttpClient =
    OkHttpClient.Builder()
      .addInterceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .addHeader("Content-Type", "application/pdf")
          .body(bytes.toResponseBody("application/pdf".toMediaType()))
          .build()
      }
      .build()

  private fun sampleInput(
    title: String = "Target High NORCET Master Guide",
    author: String = "Muthuvenkatachalam S.",
    edition: String = "7th Edition",
    publisher: String = "CBS Publishers",
    description: String = "Comprehensive MCQ and rationale guide for AIIMS NORCET and ESIC exams.",
    coverImageUrl: String? = "https://example.com/covers/target-high.jpg",
    driveUrl: String = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz012345/view?usp=sharing",
    examCategoryIds: List<String> = listOf(
      CompetitiveBooksCatalog.CAT_AIIMS_NORCET,
      CompetitiveBooksCatalog.CAT_ESIC_OFFICER
    ),
    verificationStatus: PdfVerificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    status: CompetitiveBookStatus = CompetitiveBookStatus.DRAFT
  ) = CompetitiveBookInput(
    title = title,
    author = author,
    edition = edition,
    publisher = publisher,
    description = description,
    coverImageUrl = coverImageUrl,
    driveUrl = driveUrl,
    examCategoryIds = examCategoryIds,
    verificationStatus = verificationStatus,
    status = status
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    BookDownloadManager.init(context)
    BookDownloadManager.downloadedBooks.value.forEach { rec ->
      BookDownloadManager.deleteDownload(context, rec.bookId)
    }
  }

  @After
  fun tearDown() {
    BookDownloadManager.httpClientOverride = null
    BookDownloadManager.downloadedBooks.value.forEach { rec ->
      BookDownloadManager.deleteDownload(context, rec.bookId)
    }
  }

  // ---------------------------------------------------------------------------
  // 1, 2, 3, 11. Draft creation, student invisibility, publish, and Coming Soon
  // ---------------------------------------------------------------------------

  @Test
  fun `1-3 and 11 - draft stays hidden from students, publish reveals book and hides Coming Soon, unpublish restores Coming Soon`() = runTest {
    val dispatchedCampaigns = mutableListOf<String>()
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = allTestUsers,
      pushNotificationDispatcher = recordingDispatcher(dispatchedCampaigns)
    )
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)

    // 1. Admin creates a book as DRAFT
    val draftRes = repo.createCompetitiveBookSuspend(
      sampleInput(title = "PR Yadav Nursing Officer Draft", status = CompetitiveBookStatus.DRAFT),
      requestedId = "comp_book_draft_1"
    )
    assertTrue(draftRes.isSuccess)
    val draft = draftRes.getOrThrow()
    assertEquals(CompetitiveBookStatus.DRAFT, draft.status)
    assertFalse(draft.isPublished)
    repo.awaitPendingAutoNotifications()
    assertTrue("Draft creation must NOT trigger automatic push notifications", dispatchedCampaigns.isEmpty())

    // Switch to Student to inspect CompetitiveBooksScreen
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        CompetitiveBooksScreen(
          viewModel = vm,
          onBackClick = {},
          onOpenBookDetail = {},
          onReadBook = {}
        )
      }
    }

    // 2 & 11. Draft is invisible to students and Coming Soon IS displayed when zero published books exist
    composeTestRule.onNodeWithTag("competitive_books_coming_soon_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("competitive_book_card_comp_book_draft_1").assertCountEquals(0)

    // 3. Admin publishes the draft
    repo.switchAccount(adminUser.id)
    val publishRes = repo.setCompetitiveBookStatusSuspend(draft.id, CompetitiveBookStatus.PUBLISHED)
    assertTrue(publishRes.isSuccess)
    assertTrue(publishRes.getOrThrow().isPublished)
    repo.switchAccount(studentUser.id)
    composeTestRule.waitForIdle()

    // Published book appears immediately & Coming Soon banner disappears automatically
    composeTestRule.onAllNodesWithTag("competitive_books_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onNodeWithTag("competitive_book_card_comp_book_draft_1").assertIsDisplayed()

    // Unpublish back to draft -> Coming Soon banner restores cleanly
    repo.switchAccount(adminUser.id)
    assertTrue(repo.setCompetitiveBookStatusSuspend(draft.id, CompetitiveBookStatus.DRAFT).isSuccess)
    repo.switchAccount(studentUser.id)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("competitive_books_coming_soon_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("competitive_book_card_comp_book_draft_1").assertCountEquals(0)
  }

  @Test
  fun `11 - Loading and Error states never falsely display Coming Soon banner`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    repo.switchAccount(studentUser.id)
    repo.markCloudCompetitiveBooksLoading()
    val vm = NursingViewModel(repository = repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        CompetitiveBooksScreen(
          viewModel = vm,
          onBackClick = {},
          onOpenBookDetail = {},
          onReadBook = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("competitive_books_loading_state").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("competitive_books_coming_soon_banner").assertCountEquals(0)

    repo.markCloudCompetitiveBooksError("Firestore PERMISSION_DENIED on /competitive_books")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("competitive_books_error_state").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("competitive_books_coming_soon_banner").assertCountEquals(0)
  }

  // ---------------------------------------------------------------------------
  // 4 & 14. Strict separation from semester Books catalog & Home screen section
  // ---------------------------------------------------------------------------

  @Test
  fun `4 and 14 - published Competitive Books appear on Home and Competitive Books but NEVER mix into semester Books`() = runTest {
    val regularBook = Book(
      id = "inc_book_1",
      title = "Potter & Perry Fundamentals of Nursing",
      author = "Potter & Perry",
      edition = "3rd South Asia Edition",
      categoryId = "inc_found",
      categoryName = "Nursing Foundation I and II",
      publisher = "Elsevier",
      year = "2024",
      pages = 1200,
      isbn = "9780000001",
      description = "Core INC B.Sc. Nursing textbook.",
      semesters = listOf(1, 2),
      pdfUrl = "https://drive.google.com/uc?export=download&id=inc1",
      isActive = true
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = allTestUsers,
      initialBooks = listOf(regularBook)
    )
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    assertTrue(
      repo.createCompetitiveBookSuspend(
        sampleInput(title = "Saunders Comprehensive Review for NCLEX-RN", status = CompetitiveBookStatus.PUBLISHED),
        requestedId = "comp_book_nclex_1"
      ).isSuccess
    )
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    // Verify semester Books repository remains completely untouched
    assertEquals(1, vm.books.value.size)
    assertEquals("inc_book_1", vm.books.value.first().id)
    assertEquals(1, vm.competitiveBooks.value.size)

    // Verify HomeScreen shows Competitive Books card and Explore tile
    composeTestRule.setContent {
      MyApplicationTheme {
        HomeScreen(
          viewModel = vm,
          onNavigateToTab = {},
          onOpenBook = {},
          onOpenCategory = {},
          onStartQuiz = {},
          onOpenProcedure = {},
          onOpenSearch = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_explore_competitive_books"))
    composeTestRule.onNodeWithTag("home_explore_competitive_books").assertIsDisplayed()

    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_competitive_book_card_comp_book_nclex_1"))
    composeTestRule.onNodeWithTag("home_competitive_book_card_comp_book_nclex_1").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("home_competitive_books_coming_soon_card").assertCountEquals(0)
  }

  // ---------------------------------------------------------------------------
  // 5. Search, multi-category filters, and dynamic custom category extensibility
  // ---------------------------------------------------------------------------

  @Test
  fun `5 - search and exam category filters work including dynamically added custom exam categories`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)

    // Admin adds a new exam category dynamically without APK update
    val customCatRes = repo.saveCompetitiveExamCategorySuspend(
      name = "JIPMER Nursing Officer",
      shortLabel = "JIPMER",
      description = "JIPMER Puducherry Nursing Officer recruitment prep"
    )
    assertTrue(customCatRes.isSuccess)
    val jipmerCat = customCatRes.getOrThrow()

    assertTrue(
      repo.createCompetitiveBookSuspend(
        sampleInput(
          title = "AIIMS NORCET High-Yield Question Bank",
          author = "Dr. Neha Verma",
          examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET, jipmerCat.id),
          status = CompetitiveBookStatus.PUBLISHED
        ),
        requestedId = "comp_book_norcet_1"
      ).isSuccess
    )
    assertTrue(
      repo.createCompetitiveBookSuspend(
        sampleInput(
          title = "NCLEX-RN Clinical Judgment Review",
          author = "Linda Silvestri",
          examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_NCLEX_RN),
          status = CompetitiveBookStatus.PUBLISHED
        ),
        requestedId = "comp_book_nclex_2"
      ).isSuccess
    )

    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        CompetitiveBooksScreen(
          viewModel = vm,
          onBackClick = {},
          onOpenBookDetail = {},
          onReadBook = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("competitive_books_list")
      .performScrollToNode(hasTestTag("competitive_book_card_comp_book_norcet_1"))
    composeTestRule.onNodeWithTag("competitive_book_card_comp_book_norcet_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("competitive_books_list")
      .performScrollToNode(hasTestTag("competitive_book_card_comp_book_nclex_2"))
    composeTestRule.onNodeWithTag("competitive_book_card_comp_book_nclex_2").assertIsDisplayed()

    // Filter by NCLEX-RN category
    composeTestRule.onNodeWithTag("competitive_books_category_row")
      .performScrollToNode(hasTestTag("competitive_cat_chip_${CompetitiveBooksCatalog.CAT_NCLEX_RN}"))
    composeTestRule.onNodeWithTag("competitive_cat_chip_${CompetitiveBooksCatalog.CAT_NCLEX_RN}").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("competitive_book_card_comp_book_nclex_2").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("competitive_book_card_comp_book_norcet_1").assertCountEquals(0)

    // Filter by dynamically added JIPMER category
    composeTestRule.onNodeWithTag("competitive_books_category_row")
      .performScrollToNode(hasTestTag("competitive_cat_chip_${jipmerCat.id}"))
    composeTestRule.onNodeWithTag("competitive_cat_chip_${jipmerCat.id}").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("competitive_book_card_comp_book_norcet_1").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("competitive_book_card_comp_book_nclex_2").assertCountEquals(0)

    // Clear category filter and search by author
    composeTestRule.onNodeWithTag("competitive_books_category_row")
      .performScrollToNode(hasTestTag("competitive_cat_chip_ALL"))
    composeTestRule.onNodeWithTag("competitive_cat_chip_ALL").performClick()
    composeTestRule.onNodeWithTag("competitive_books_search_field").performTextInput("Silvestri")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("competitive_book_card_comp_book_nclex_2").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("competitive_book_card_comp_book_norcet_1").assertCountEquals(0)
  }

  // ---------------------------------------------------------------------------
  // 6, 7, 8, 9. Read In App, Download & Offline Reading, Read External, Bookmarks
  // ---------------------------------------------------------------------------

  @Test
  fun `6-9 - Read In App, Offline Download, Read External error handling, and Bookmarks work cleanly`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    val book = repo.createCompetitiveBookSuspend(
      sampleInput(
        title = "ESIC & DSSSB Nursing Officer Complete Guide",
        status = CompetitiveBookStatus.PUBLISHED
      ),
      requestedId = "comp_book_esic_1"
    ).getOrThrow()
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    // 7. Download PDF offline via BookDownloadManager with isolated COMPETITIVE_BOOK key
    val downloadRes = BookDownloadManager.downloadCompetitiveBookSuspend(
      context = context,
      book = book,
      categories = vm.competitiveExamCategories.value,
      client = mockPdfClient()
    )
    assertTrue("Offline competitive book download should succeed", downloadRes.isSuccess)
    val record = downloadRes.getOrThrow()
    assertEquals(OfflineDocumentType.COMPETITIVE_BOOK, record.documentType)
    assertEquals(book.offlineStorageKey, record.bookId)
    assertEquals(book.id, record.documentId)
    assertTrue(BookDownloadManager.checkOfflineFile(context, book.offlineStorageKey) is OfflineFileCheck.Valid)

    // Offline fetch resolves from local offline file with isOfflineCopy == true (zero network required)
    val offlineLoad = BookDownloadManager.fetchBookPdfForReading(
      context = context,
      book = book.toReaderBook(vm.competitiveExamCategories.value),
      client = OkHttpClient() // never hit because offline copy exists
    )
    assertTrue(offlineLoad is BookPdfLoadResult.Ready && offlineLoad.isOfflineCopy)

    // Verify Read In App, Read External (success + graceful error), and Bookmark in CompetitiveBookDetailScreen
    var openedReaderId: String? = null
    var externalAttemptedUrl: String? = null
    var shouldFailExternal = false

    composeTestRule.setContent {
      MyApplicationTheme {
        CompetitiveBookDetailScreen(
          bookId = book.id,
          viewModel = vm,
          onBackClick = {},
          onReadBook = { openedReaderId = it },
          externalOpener = { _, url ->
            externalAttemptedUrl = url
            if (shouldFailExternal) {
              Result.failure(IllegalStateException("No browser or PDF viewer app installed."))
            } else {
              Result.success(Unit)
            }
          }
        )
      }
    }

    // Offline badge & Read In App button
    composeTestRule.onNodeWithTag("competitive_detail_offline_badge").assertIsDisplayed()
    composeTestRule.onNodeWithTag("competitive_detail_scroll")
      .performScrollToNode(hasTestTag("competitive_read_in_app_btn"))
    composeTestRule.onNodeWithTag("competitive_read_in_app_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(book.offlineStorageKey, openedReaderId)

    // Read External success
    composeTestRule.onNodeWithTag("competitive_detail_scroll")
      .performScrollToNode(hasTestTag("competitive_read_external_btn"))
    composeTestRule.onNodeWithTag("competitive_read_external_btn").performClick()
    assertEquals(book.resolvedExternalReadUrl, externalAttemptedUrl)

    // Read External graceful failure (no crash, shows snackbar error)
    shouldFailExternal = true
    composeTestRule.onNodeWithTag("competitive_read_external_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("No browser or PDF viewer app installed.").assertIsDisplayed()

    // Bookmark toggle
    assertFalse(vm.studentProfile.value.bookmarkedBookIds.contains(book.id))
    composeTestRule.onNodeWithTag("competitive_detail_bookmark_btn").performClick()
    composeTestRule.waitForIdle()
    assertTrue(vm.studentProfile.value.bookmarkedBookIds.contains(book.id))
  }

  @Test
  fun `6 - PdfReaderScreen resolves Competitive Book cleanly by offlineStorageKey`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    val book = repo.createCompetitiveBookSuspend(
      sampleInput(title = "CHO Community Health Officer Compendium", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_cho_1"
    ).getOrThrow()
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    val tempPdf = File(context.cacheDir, "comp_test_reader.pdf").apply {
      writeBytes(minimalValidPdfBytes())
    }

    composeTestRule.setContent {
      MyApplicationTheme {
        PdfReaderScreen(
          bookId = book.offlineStorageKey,
          viewModel = vm,
          onBackClick = {},
          bookPdfFetcher = { _, _ -> BookPdfLoadResult.Ready(tempPdf, isOfflineCopy = true) }
        )
      }
    }

    // Should NOT render unavailable screen because Competitive Book resolved cleanly
    composeTestRule.onAllNodesWithTag("reader_pdf_unavailable").assertCountEquals(0)
  }

  @Test
  fun `7 - downloaded Competitive Book appears in My Downloads under Competitive filter`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    val book = repo.createCompetitiveBookSuspend(
      sampleInput(title = "RRB Nursing Superintendent Vault", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_rrb_1"
    ).getOrThrow()
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    assertTrue(
      BookDownloadManager.downloadCompetitiveBookSuspend(
        context = context,
        book = book,
        client = mockPdfClient()
      ).isSuccess
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        LibraryScreen(
          viewModel = vm,
          onOpenBook = {},
          onReadBook = {},
          onOpenSubject = {},
          initialBrowseMode = LibraryBrowseMode.MY_DOWNLOADS
        )
      }
    }

    composeTestRule.onNodeWithTag("offline_filter_COMPETITIVE_BOOK").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("offline_book_card_${book.offlineStorageKey}").assertIsDisplayed()
  }

  // ---------------------------------------------------------------------------
  // 10. Back navigation preserves Competitive Books screen, search, & filters
  // ---------------------------------------------------------------------------

  @Test
  fun `10 - back navigation from detail and PDF reader returns to Competitive Books with filters intact`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    val book = repo.createCompetitiveBookSuspend(
      sampleInput(title = "State Staff Nurse Booster", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_state_1"
    ).getOrThrow()
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    // Navigate Home -> CompetitiveBooks -> apply search & category -> CompetitiveBookDetail -> PdfReader
    vm.navigateTo(ScreenDestination.CompetitiveBooks)
    vm.setCompetitiveBooksSearchQuery("Booster")
    vm.setCompetitiveBooksSelectedCategory(CompetitiveBooksCatalog.CAT_AIIMS_NORCET)
    vm.setCompetitiveBooksOnlyBookmarked(true)
    vm.saveCompetitiveBooksListScroll(index = 3, offset = 42)

    vm.navigateTo(ScreenDestination.CompetitiveBookDetail(book.id))
    assertEquals(ScreenDestination.CompetitiveBookDetail(book.id), vm.currentDestination.value)

    vm.navigateTo(ScreenDestination.PdfReader(book.offlineStorageKey))
    assertEquals(ScreenDestination.PdfReader(book.offlineStorageKey), vm.currentDestination.value)

    // Back from PdfReader -> CompetitiveBookDetail
    assertTrue(vm.navigateBack())
    assertEquals(ScreenDestination.CompetitiveBookDetail(book.id), vm.currentDestination.value)

    // Back from CompetitiveBookDetail -> CompetitiveBooks with all filters & scroll intact
    assertTrue(vm.navigateBack())
    assertEquals(ScreenDestination.CompetitiveBooks, vm.currentDestination.value)
    val restored = vm.competitiveBooksNavigationState.value
    assertEquals("Booster", restored.searchQuery)
    assertEquals(CompetitiveBooksCatalog.CAT_AIIMS_NORCET, restored.selectedCategoryId)
    assertTrue(restored.onlyBookmarked)
    assertEquals(3, restored.listScroll.firstVisibleItemIndex)
    assertEquals(42, restored.listScroll.firstVisibleItemScrollOffset)

    // Back from CompetitiveBooks -> Main (Home)
    assertTrue(vm.navigateBack())
    assertEquals(ScreenDestination.Main, vm.currentDestination.value)
  }

  // ---------------------------------------------------------------------------
  // 12. Unauthorized writes denied (unauthenticated, student, teacher, inactive admin)
  // ---------------------------------------------------------------------------

  @Test
  fun `12 - unauthorized users cannot create, update, publish, delete Competitive Books or Exam Categories`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = allTestUsers)
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    val existing = repo.createCompetitiveBookSuspend(sampleInput(), requestedId = "comp_book_sec_1").getOrThrow()

    // Test Unauthenticated, Student, Teacher, and Inactive Admin
    val unauthorizedActors = listOf<String?>(null, studentUser.id, teacherUser.id, inactiveAdmin.id)
    for (actorId in unauthorizedActors) {
      if (actorId == null) {
        repo.logout()
      } else {
        repo.switchAccount(actorId)
      }

      val createRes = repo.createCompetitiveBookSuspend(sampleInput(title = "Unauthorized Attempt"))
      assertTrue("Create must fail for actor=$actorId", createRes.isFailure)
      assertTrue(createRes.exceptionOrNull() is SecurityException)

      val updateRes = repo.updateCompetitiveBookSuspend(existing.id, sampleInput(title = "Tampered Title"))
      assertTrue("Update must fail for actor=$actorId", updateRes.isFailure)
      assertTrue(updateRes.exceptionOrNull() is SecurityException)

      val statusRes = repo.setCompetitiveBookStatusSuspend(existing.id, CompetitiveBookStatus.PUBLISHED)
      assertTrue("Publish must fail for actor=$actorId", statusRes.isFailure)
      assertTrue(statusRes.exceptionOrNull() is SecurityException)

      val deleteRes = repo.deleteCompetitiveBookSuspend(existing.id)
      assertTrue("Delete must fail for actor=$actorId", deleteRes.isFailure)
      assertTrue(deleteRes.exceptionOrNull() is SecurityException)

      val catRes = repo.saveCompetitiveExamCategorySuspend(name = "Fake Category")
      assertTrue("Category write must fail for actor=$actorId", catRes.isFailure)
      assertTrue(catRes.exceptionOrNull() is SecurityException)
    }
  }

  // ---------------------------------------------------------------------------
  // 13 & 14. First-publish notification only, all-users targeting, & deep-linking
  // ---------------------------------------------------------------------------

  @Test
  fun `13 and 14 - auto notification triggers ONLY on first publish for all users, skips edits & drafts, and deep-links to CompetitiveBookDetail`() = runTest {
    val dispatchedIds = mutableListOf<String>()
    val regularBook = Book(
      id = "inc_book_deep_1",
      title = "Medical Surgical Nursing Textbook",
      author = "Brunner & Suddarth",
      edition = "15th Edition",
      categoryId = "inc_ahni",
      categoryName = "Adult Health Nursing I",
      publisher = "Wolters Kluwer",
      year = "2024",
      pages = 1500,
      isbn = "9780000002",
      description = "INC B.Sc. Nursing textbook.",
      semesters = listOf(3),
      pdfUrl = "https://drive.google.com/uc?export=download&id=inc2",
      isActive = true
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = allTestUsers,
      initialBooks = listOf(regularBook),
      pushNotificationDispatcher = recordingDispatcher(dispatchedIds)
    )
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)

    // Step A: Save Draft -> 0 campaigns
    val draft = repo.createCompetitiveBookSuspend(
      sampleInput(title = "NORCET Crash Revision Notes", status = CompetitiveBookStatus.DRAFT),
      requestedId = "comp_book_notif_1"
    ).getOrThrow()
    repo.awaitPendingAutoNotifications()
    assertEquals(0, dispatchedIds.size)

    // Step B: Edit Draft while staying Draft -> 0 campaigns
    assertTrue(
      repo.updateCompetitiveBookSuspend(
        draft.id,
        sampleInput(title = "NORCET Crash Revision Notes Revised", status = CompetitiveBookStatus.DRAFT)
      ).isSuccess
    )
    repo.awaitPendingAutoNotifications()
    assertEquals(0, dispatchedIds.size)

    // Step C: First Publish (DRAFT -> PUBLISHED) -> exactly 1 campaign for ALL_USERS
    val published = repo.setCompetitiveBookStatusSuspend(draft.id, CompetitiveBookStatus.PUBLISHED).getOrThrow()
    repo.awaitPendingAutoNotifications()
    val expectedCampaignId = NotificationEventIds.forCompetitiveBookPublication(published.id)
    assertEquals(listOf(expectedCampaignId), dispatchedIds)

    val campaign = repo.pushNotifications.campaigns.value.firstOrNull { it.id == expectedCampaignId }
    assertNotNull("Expected Competitive Book notification campaign to be recorded", campaign)
    assertEquals(NotificationCategory.NEW_BOOK, campaign!!.category)
    assertEquals(NotificationTargetMode.ALL_USERS, campaign.targetMode)
    assertEquals(NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS, campaign.audienceType)
    assertTrue(campaign.targetSemesters.isEmpty())
    assertEquals(published.id, campaign.contentId)
    assertTrue(campaign.title.contains(published.title))
    assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, campaign.status)

    // Step D: Ordinary metadata edit on already-published book -> NO second notification
    assertTrue(
      repo.updateCompetitiveBookSuspend(
        published.id,
        sampleInput(
          title = "NORCET Crash Revision Notes Updated Edition",
          edition = "8th Edition",
          status = CompetitiveBookStatus.PUBLISHED
        )
      ).isSuccess
    )
    repo.awaitPendingAutoNotifications()
    assertEquals("Metadata edit on published book must NOT emit duplicate notification", 1, dispatchedIds.size)

    // Step E: Unpublish and republish -> deterministic campaign ID prevents duplicate dispatch
    assertTrue(repo.setCompetitiveBookStatusSuspend(published.id, CompetitiveBookStatus.DRAFT).isSuccess)
    assertTrue(repo.setCompetitiveBookStatusSuspend(published.id, CompetitiveBookStatus.PUBLISHED).isSuccess)
    repo.awaitPendingAutoNotifications()
    assertEquals("Republishing must NOT emit duplicate notification", 1, dispatchedIds.size)

    // Step F: Deep-link routing opens CompetitiveBookDetail for competitive campaign and BookDetail for regular book
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    vm.openNotificationDeepLink(
      NotificationDeepLink(
        category = NotificationCategory.NEW_BOOK,
        contentId = published.id,
        campaignId = expectedCampaignId,
        notificationId = expectedCampaignId
      )
    )
    assertEquals(ScreenDestination.CompetitiveBookDetail(published.id), vm.currentDestination.value)

    // Regular semester textbook notification still routes to BookDetail (zero regression)
    vm.openNotificationDeepLink(
      NotificationDeepLink(
        category = NotificationCategory.NEW_BOOK,
        contentId = regularBook.id,
        campaignId = NotificationEventIds.forBookPublication(regularBook.id)
      )
    )
    assertEquals(ScreenDestination.BookDetail(regularBook.id), vm.currentDestination.value)
  }
}
