package com.example

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.data.CompetitiveBook
import com.example.data.CompetitiveBookInput
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveBooksCatalog
import com.example.data.DriveAccessibilityResult
import com.example.data.FirestoreCompetitiveBookWriteBackend
import com.example.data.FirestoreResourceDeleteBackend
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminCompetitiveBooksSection
import com.example.ui.screens.CompetitiveBooksScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.MyApplicationTheme
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CompetitiveBooksPublishingReliabilityRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private class FakeWriteBackend(
    var setBehavior: suspend (bookId: String, payload: Map<String, Any>) -> Unit = { _, _ -> },
    var updateBehavior: suspend (bookId: String, payload: Map<String, Any>) -> Unit = { _, _ -> },
    var fetchBehavior: suspend (bookId: String) -> CompetitiveBook? = { null },
    var refreshTokenResult: Boolean = true
  ) : FirestoreCompetitiveBookWriteBackend {
    val setCalls = mutableListOf<String>()
    val updateCalls = mutableListOf<String>()
    val fetchCalls = mutableListOf<String>()
    var tokenRefreshCount = 0

    override suspend fun setDocument(bookId: String, payload: Map<String, Any>) {
      setCalls += bookId
      setBehavior(bookId, payload)
    }

    override suspend fun updateDocument(bookId: String, payload: Map<String, Any>) {
      updateCalls += bookId
      updateBehavior(bookId, payload)
    }

    override suspend fun fetchServerBook(bookId: String): CompetitiveBook? {
      fetchCalls += bookId
      return fetchBehavior(bookId)
    }

    override suspend fun refreshAuthToken(): Boolean {
      tokenRefreshCount += 1
      return refreshTokenResult
    }
  }

  private class FakeDeleteBackend : FirestoreResourceDeleteBackend {
    override suspend fun deleteDocument(collection: String, docId: String) = Unit
    override suspend fun documentExistsOnServer(collection: String, docId: String): Boolean = false
    override suspend fun refreshAuthToken(): Boolean = true
  }

  private val adminUser = UserAccount(
    id = "admin_pub_1",
    fullName = "Admin Nursing",
    email = "admin.pub@nursing.edu",
    role = UserRole.ADMIN,
    institution = "Nursing Library",
    course = "Administration",
    semesterOrYear = 1,
    isActive = true
  )

  private val studentUser = UserAccount(
    id = "student_pub_1",
    fullName = "Student Nurse",
    email = "student.pub@nursing.edu",
    role = UserRole.STUDENT,
    institution = "Nursing College",
    course = "B.Sc. Nursing",
    semesterOrYear = 4,
    isActive = true
  )

  private fun sampleInput(
    title: String = "NORCET High-Yield Master Book",
    status: CompetitiveBookStatus = CompetitiveBookStatus.PUBLISHED
  ) = CompetitiveBookInput(
    title = title,
    author = "Dr. Ananya Rao",
    edition = "2nd Edition",
    publisher = "Nursing Press",
    description = "Comprehensive exam guide for nursing officers.",
    coverImageUrl = null,
    driveUrl = "https://drive.google.com/file/d/1PubTestFileId123456/view?usp=sharing",
    examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    status = status
  )

  private fun createRepo(
    initialBooks: List<CompetitiveBook> = emptyList(),
    nowMillis: () -> Long = { 2_000_000L }
  ): NursingRepository {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser, studentUser),
      initialCompetitiveBooks = initialBooks,
      nowMillisProvider = nowMillis
    )
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    return repo
  }

  @Test
  fun `deleting one book never suppresses publishing a new book on cache or server snapshots`() = runBlocking {
    val repo = createRepo()
    repo.deleteBackendOverride = FakeDeleteBackend()
    val deletedBook = repo.createCompetitiveBookSuspend(
      sampleInput(title = "Old Book To Delete", status = CompetitiveBookStatus.DRAFT),
      requestedId = "comp_book_deleted_1"
    ).getOrThrow()
    assertTrue(repo.deleteCompetitiveBookSuspend(deletedBook.id).isSuccess)

    val newBook = repo.createCompetitiveBookSuspend(
      sampleInput(title = "Brand New Published Book", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_new_2"
    ).getOrThrow()

    val cacheFiltered = repo.filterConfirmedDeleted(
      collection = NursingRepository.COLLECTION_COMPETITIVE_BOOKS,
      items = listOf(deletedBook, newBook),
      isFromCache = true,
      idSelector = { it.id }
    )
    assertEquals(listOf(newBook.id), cacheFiltered.map { it.id })

    val serverFiltered = repo.filterConfirmedDeleted(
      collection = NursingRepository.COLLECTION_COMPETITIVE_BOOKS,
      items = listOf(deletedBook, newBook),
      isFromCache = false,
      idSelector = { it.id }
    )
    assertEquals(listOf(newBook.id), serverFiltered.map { it.id })
  }

  @Test
  fun `recreating and publishing with a previously deleted ID clears tombstone immediately`() = runBlocking {
    val repo = createRepo()
    repo.deleteBackendOverride = FakeDeleteBackend()
    val original = repo.createCompetitiveBookSuspend(
      sampleInput(title = "First Draft Version", status = CompetitiveBookStatus.DRAFT),
      requestedId = "comp_book_reused_id"
    ).getOrThrow()
    assertTrue(repo.deleteCompetitiveBookSuspend(original.id).isSuccess)

    val recreated = repo.createCompetitiveBookSuspend(
      sampleInput(title = "Recreated Published Version", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_reused_id"
    ).getOrThrow()

    val cacheFiltered = repo.filterConfirmedDeleted(
      collection = NursingRepository.COLLECTION_COMPETITIVE_BOOKS,
      items = listOf(recreated),
      isFromCache = true,
      idSelector = { it.id }
    )
    assertEquals("Recreated book must not be suppressed by prior tombstone", listOf(recreated.id), cacheFiltered.map { it.id })
  }

  @Test
  fun `permission denied on publish refreshes auth token once and retries cleanly`() = runBlocking {
    val repo = createRepo()
    var attempts = 0
    val committedDocs = mutableMapOf<String, CompetitiveBook>()
    val fake = FakeWriteBackend(
      setBehavior = { id, payload ->
        attempts += 1
        if (attempts == 1) {
          throw FirebaseFirestoreException("Token expired", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        }
        committedDocs[id] = CompetitiveBook(
          id = id,
          title = payload["title"] as String,
          author = payload["author"] as String,
          edition = payload["edition"] as String,
          driveUrl = payload["driveUrl"] as String,
          status = CompetitiveBookStatus.fromString(payload["status"] as? String),
          isPublishedFlag = payload["isPublished"] as? Boolean ?: false,
          examCategoryIds = (payload["examCategoryIds"] as? List<*>)?.filterIsInstance<String>().orEmpty()
        )
      },
      fetchBehavior = { id -> committedDocs[id] },
      refreshTokenResult = true
    )
    repo.competitiveBookWriteBackendOverride = fake

    val result = repo.createCompetitiveBookSuspend(
      sampleInput(title = "Retry After Token Refresh", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_retry_token"
    )

    assertTrue(result.isSuccess)
    assertEquals(1, fake.tokenRefreshCount)
    assertEquals(2, fake.setCalls.size)
    assertTrue(result.getOrThrow().isPublished)
    assertTrue(repo.competitiveBooks.value.any { it.id == "comp_book_retry_token" && it.isPublished })
  }

  @Test
  fun `publish timeout confirms success when server already saved the published book`() = runBlocking {
    val repo = createRepo()
    repo.competitiveBookWriteTimeoutMs = 80L
    repo.competitiveBookWriteVerifyTimeoutMs = 500L
    val expected = CompetitiveBook(
      id = "comp_book_timeout_ok",
      title = "Slow Network Published Book",
      author = "Dr. Ananya Rao",
      edition = "2nd Edition",
      publisher = "Nursing Press",
      description = "Comprehensive exam guide for nursing officers.",
      driveUrl = "https://drive.google.com/file/d/1PubTestFileId123456/view?usp=sharing",
      driveFileId = "1PubTestFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.PUBLISHED,
      isPublishedFlag = true
    )
    val fake = FakeWriteBackend(
      setBehavior = { _, _ -> delay(500L) },
      fetchBehavior = { id -> if (id == expected.id) expected else null }
    )
    repo.competitiveBookWriteBackendOverride = fake

    val result = repo.createCompetitiveBookSuspend(
      sampleInput(title = expected.title, status = CompetitiveBookStatus.PUBLISHED),
      requestedId = expected.id
    )

    assertTrue(result.isSuccess)
    assertTrue(result.getOrThrow().isPublished)
    assertEquals(listOf(expected.id), fake.fetchCalls)
    assertTrue(repo.competitiveBooks.value.any { it.id == expected.id && it.isPublished })
  }

  @Test
  fun `publish timeout without server confirmation returns clear retryable error without clobbering read error state`() = runBlocking {
    val repo = createRepo()
    repo.competitiveBookWriteTimeoutMs = 80L
    repo.competitiveBookWriteVerifyTimeoutMs = 500L
    val fake = FakeWriteBackend(
      setBehavior = { _, _ -> delay(500L) },
      fetchBehavior = { null }
    )
    repo.competitiveBookWriteBackendOverride = fake

    val result = repo.createCompetitiveBookSuspend(
      sampleInput(title = "Unconfirmed Write Book", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_timeout_fail"
    )

    assertTrue(result.isFailure)
    val message = result.exceptionOrNull()?.message.orEmpty()
    assertTrue("Expected clear timeout guidance, got: $message", message.contains("Timed out"))
    assertFalse("Should not expose raw coroutine timeout message", message.contains("Timed out waiting for"))
    assertNull("Write failure must not clobber shared read error banner", repo.competitiveBooksError.value)
    assertTrue(repo.competitiveBooks.value.none { it.id == "comp_book_timeout_fail" })
  }

  @Test
  fun `draft to published toggle confirms via student CompetitiveBooksScreen visibility`() {
    runBlocking {
      val repo = createRepo()
      val draft = repo.createCompetitiveBookSuspend(
        sampleInput(title = "Draft Ready For Publish", status = CompetitiveBookStatus.DRAFT),
        requestedId = "comp_book_d2p_1"
      ).getOrThrow()

      val vm = NursingViewModel(repository = repo)
      repo.switchAccount(studentUser.id)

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

      composeTestRule.onNodeWithTag("competitive_books_coming_soon_banner").assertIsDisplayed()
      composeTestRule.onAllNodesWithTag("competitive_book_card_comp_book_d2p_1").assertCountEquals(0)

      repo.switchAccount(adminUser.id)
      val published = repo.setCompetitiveBookStatusSuspend(draft.id, CompetitiveBookStatus.PUBLISHED)
      assertTrue(published.isSuccess)
      assertTrue(published.getOrThrow().isPublished)

      repo.switchAccount(studentUser.id)
      composeTestRule.waitForIdle()
      composeTestRule.onAllNodesWithTag("competitive_books_coming_soon_banner").assertCountEquals(0)
      composeTestRule.onNodeWithTag("competitive_book_card_comp_book_d2p_1").assertIsDisplayed()
    }
  }

  @Test
  fun `admin editor dialog shows publish errors inline and succeeds on retry`() {
    val repo = createRepo()
    var failFirstWrite = true
    val committedDocs = mutableMapOf<String, CompetitiveBook>()
    val backend = FakeWriteBackend(
      setBehavior = { id, payload ->
        if (failFirstWrite) {
          failFirstWrite = false
          throw FirebaseFirestoreException("Temporary unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        committedDocs[id] = CompetitiveBook(
          id = id,
          title = payload["title"] as String,
          author = payload["author"] as String,
          edition = payload["edition"] as String,
          driveUrl = payload["driveUrl"] as String,
          status = CompetitiveBookStatus.fromString(payload["status"] as? String),
          isPublishedFlag = payload["isPublished"] as? Boolean ?: false,
          examCategoryIds = (payload["examCategoryIds"] as? List<*>)?.filterIsInstance<String>().orEmpty()
        )
      },
      fetchBehavior = { id -> committedDocs[id] }
    )
    repo.competitiveBookWriteBackendOverride = backend
    val vm = NursingViewModel(repository = repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminCompetitiveBooksSection(
          viewModel = vm,
          onOpenPdf = {},
          onActionMessage = {},
          onVerifyDriveLink = { url ->
            DriveAccessibilityResult(
              status = PdfVerificationStatus.PDF_VERIFIED,
              message = "Verified",
              driveFileId = "1PubTestFileId123456",
              normalizedShareUrl = url,
              directDownloadUrl = url
            )
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_add_competitive_book_btn").performClick()
    composeTestRule.onNodeWithTag("admin_comp_title_input").performTextInput("Inline Error Test Book")
    composeTestRule.onNodeWithTag("admin_comp_author_input").performScrollTo().performTextInput("Dr. Test Author")
    composeTestRule.onNodeWithTag("admin_comp_edition_input").performScrollTo().performTextInput("1st Edition")
    composeTestRule.onNodeWithTag("admin_comp_drive_url_input")
      .performScrollTo()
      .performTextInput("https://drive.google.com/file/d/1PubTestFileId123456/view?usp=sharing")

    composeTestRule.onNodeWithTag("admin_comp_publish_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      composeTestRule.onAllNodesWithTag("admin_comp_form_error").fetchSemanticsNodes().isNotEmpty()
    }

    // Error must appear visibly inside the modal dialog (not hidden behind it)
    composeTestRule.onNodeWithTag("admin_competitive_book_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_comp_form_error").assertIsDisplayed()
    composeTestRule.onNode(
      hasText("UNAVAILABLE", substring = true) and hasParent(hasTestTag("admin_comp_form_error")),
      useUnmergedTree = true
    ).assertIsDisplayed()

    // Retry publish succeeds, reuses the exact same doc ID, and closes dialog
    composeTestRule.onNodeWithTag("admin_comp_publish_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      composeTestRule.onAllNodesWithTag("admin_competitive_book_dialog").fetchSemanticsNodes().isEmpty()
    }
    composeTestRule.onAllNodesWithTag("admin_competitive_book_dialog").assertCountEquals(0)
    assertEquals("Retry must reuse the exact same doc ID to prevent duplicate books", 1, backend.setCalls.distinct().size)
    assertEquals(1, repo.competitiveBooks.value.size)
    assertTrue(repo.competitiveBooks.value.first().isPublished)
  }

  @Test
  fun `write fails explicitly when server readback is missing or status mismatches instead of faking success`() = runBlocking {
    val repo = createRepo()

    // 1. Server readback returns null (doc missing after write)
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(fetchBehavior = { null })
    val missingRes = repo.createCompetitiveBookSuspend(
      sampleInput(title = "Ghost Book Should Fail", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_ghost_1"
    )
    assertTrue("Missing server doc after write must fail", missingRes.isFailure)
    assertTrue(missingRes.exceptionOrNull()?.message.orEmpty().contains("not found", ignoreCase = true))
    assertTrue(repo.competitiveBooks.value.none { it.id == "comp_book_ghost_1" })

    // 2. Server readback returns mismatched DRAFT/isPublished=false when PUBLISHED was requested
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(
      fetchBehavior = { id ->
        CompetitiveBook(
          id = id,
          title = "Mismatch Book",
          author = "Dr. Ananya Rao",
          edition = "2nd Edition",
          driveUrl = "https://drive.google.com/file/d/1PubTestFileId123456/view?usp=sharing",
          status = CompetitiveBookStatus.DRAFT,
          isPublishedFlag = false,
          examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET)
        )
      }
    )
    val mismatchRes = repo.createCompetitiveBookSuspend(
      sampleInput(title = "Mismatch Book", status = CompetitiveBookStatus.PUBLISHED),
      requestedId = "comp_book_mismatch_1"
    )
    assertTrue("Server status mismatch must fail", mismatchRes.isFailure)
    assertTrue(mismatchRes.exceptionOrNull()?.message.orEmpty().contains("mismatch", ignoreCase = true))
    assertTrue(repo.competitiveBooks.value.none { it.id == "comp_book_mismatch_1" })
  }

  @Test
  fun `duplicate create guard and invalid document ID checks protect competitive books`() = runBlocking {
    val existing = CompetitiveBook(
      id = "comp_book_existing_1",
      title = "NORCET High-Yield Master Book",
      author = "Dr. Ananya Rao",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1PubTestFileId123456/view?usp=sharing",
      driveFileId = "1PubTestFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    val badIdBook = existing.copy(id = "bad.doc id!")
    val repo = createRepo(initialBooks = listOf(existing, badIdBook))

    val dupRes = repo.createCompetitiveBookSuspend(sampleInput(status = CompetitiveBookStatus.PUBLISHED))
    assertTrue("Exact duplicate create without requestedId must be rejected", dupRes.isFailure)
    assertTrue(dupRes.exceptionOrNull()?.message.orEmpty().contains("Duplicate", ignoreCase = true))

    val badEdit = repo.updateCompetitiveBookSuspend(badIdBook.id, sampleInput(title = "Edited Title"))
    assertTrue("Invalid doc ID edit must fail clearly", badEdit.isFailure)
    assertTrue(badEdit.exceptionOrNull()?.message.orEmpty().contains("invalid", ignoreCase = true))

    val badPublish = repo.setCompetitiveBookStatusSuspend(badIdBook.id, CompetitiveBookStatus.PUBLISHED)
    assertTrue("Invalid doc ID publish must fail clearly", badPublish.isFailure)

    val badDelete = repo.deleteCompetitiveBookSuspend(badIdBook.id)
    assertTrue("Invalid doc ID delete must fail clearly", badDelete.isFailure)
  }

  @Test
  fun `findPotentialDuplicateIds flags distinct doc IDs sharing same book and admin UI displays duplicate badge`() {
    val first = CompetitiveBook(
      id = "comp_dup_a",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view?usp=sharing",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.PUBLISHED,
      isPublishedFlag = true
    )
    val second = first.copy(id = "comp_dup_b", title = "  mission paricharika 2.0 vol-i  ")
    val unique = first.copy(
      id = "comp_unique_c",
      title = "ESIC Master Guide",
      driveUrl = "https://drive.google.com/file/d/1EsicUniqueFileId999/view?usp=sharing",
      driveFileId = "1EsicUniqueFileId999"
    )

    val flagged = CompetitiveBooksCatalog.findPotentialDuplicateIds(listOf(first, second, unique))
    assertEquals(setOf("comp_dup_a", "comp_dup_b"), flagged)

    val repo = createRepo(initialBooks = listOf(first, second, unique))
    val vm = NursingViewModel(repository = repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminCompetitiveBooksSection(
          viewModel = vm,
          onOpenPdf = {},
          onActionMessage = {},
          onVerifyDriveLink = { url ->
            DriveAccessibilityResult(
              status = PdfVerificationStatus.PDF_VERIFIED,
              message = "Verified",
              driveFileId = "1MissionFileId123456",
              normalizedShareUrl = url,
              directDownloadUrl = url
            )
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_competitive_books_section")
      .performScrollToNode(hasTestTag("admin_comp_book_card_comp_dup_a"))
    composeTestRule.onNodeWithTag("admin_comp_book_duplicate_comp_dup_a", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_competitive_books_section")
      .performScrollToNode(hasTestTag("admin_comp_book_card_comp_dup_b"))
    composeTestRule.onNodeWithTag("admin_comp_book_duplicate_comp_dup_b", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("admin_comp_book_duplicate_comp_unique_c", useUnmergedTree = true).assertCountEquals(0)
  }

  @Test
  fun `student HomeScreen displays published Mission Paricharika book hides draft and surfaces errors instead of Coming Soon`() {
    val published = CompetitiveBook(
      id = "comp_mission_pub",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view?usp=sharing",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.PUBLISHED,
      isPublishedFlag = true
    )
    val draft = published.copy(
      id = "comp_mission_draft",
      title = "Secret Draft Book",
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser, studentUser),
      initialCompetitiveBooks = listOf(published, draft)
    )
    assertTrue(repo.login(studentUser.email, "StudentPass123!").isSuccess)
    val vm = NursingViewModel(repository = repo)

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

    // Wait and verify published book is shown and draft is hidden
    composeTestRule.waitForIdle()
    assertTrue(vm.competitiveBooks.value.any { it.id == published.id && it.isPublished })
    assertTrue(com.example.data.SectionContentVisibility.publishedCompetitiveBooks(vm.competitiveBooks.value).none { it.id == draft.id })
    composeTestRule.onAllNodesWithTag("home_competitive_books_coming_soon_card").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("home_competitive_book_card_comp_mission_draft").assertCountEquals(0)
  }

  @Test
  fun `student HomeScreen error state never falls back to Coming Soon when competitive books load fails`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser, studentUser),
      initialCompetitiveBooks = emptyList()
    )
    assertTrue(repo.login(studentUser.email, "StudentPass123!").isSuccess)
    repo.markCloudCompetitiveBooksError("Access denied [PERMISSION_DENIED] while loading Competitive Books.")
    val vm = NursingViewModel(repository = repo)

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

    composeTestRule.waitForIdle()
    val state = com.example.data.SectionContentVisibility.resolveState(
      publishedCount = 0,
      isLoading = vm.isLoadingCompetitiveBooks.value,
      errorMessage = vm.competitiveBooksError.value
    )
    assertTrue(state is com.example.data.SectionContentState.Error)
    composeTestRule.onAllNodesWithTag("home_competitive_books_coming_soon_card").assertCountEquals(0)
  }

  @Test
  fun `publish and unpublish update status and isPublished atomically and preserve immutable fields`() = runBlocking {
    val draftBook = CompetitiveBook(
      id = "comp_mission_vol1",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      publisher = "Nursing Press",
      description = "Complete guide",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false,
      createdAtMillis = 123456789L,
      createdBy = adminUser.id
    )
    val serverDocs = mutableMapOf(draftBook.id to draftBook)
    val capturedPayloads = mutableListOf<Pair<String, Map<String, Any>>>()
    val fake = FakeWriteBackend(
      updateBehavior = { id, payload ->
        capturedPayloads += id to payload
        val current = serverDocs[id] ?: error("Missing doc $id")
        val nextStatus = CompetitiveBookStatus.fromString(payload["status"] as? String)
        serverDocs[id] = current.copy(
          title = payload["title"] as String,
          status = nextStatus,
          isPublishedFlag = payload["isPublished"] as Boolean,
          updatedBy = payload["updatedBy"] as String
        )
      },
      fetchBehavior = { id -> serverDocs[id] }
    )
    val repo = createRepo(initialBooks = listOf(draftBook))
    repo.competitiveBookWriteBackendOverride = fake

    // Draft -> Published
    val publishRes = repo.setCompetitiveBookStatusSuspend(draftBook.id, CompetitiveBookStatus.PUBLISHED)
    assertTrue("Publish must succeed when server confirms both fields", publishRes.isSuccess)
    val pubPayload = capturedPayloads.last()
    assertEquals(draftBook.id, pubPayload.first)
    assertEquals("PUBLISHED", pubPayload.second["status"])
    assertEquals(true, pubPayload.second["isPublished"])
    assertFalse("createdAt must be omitted on update", pubPayload.second.containsKey("createdAt"))
    assertFalse("createdBy must be omitted on update", pubPayload.second.containsKey("createdBy"))
    assertEquals(123456789L, publishRes.getOrThrow().createdAtMillis)
    assertEquals(adminUser.id, publishRes.getOrThrow().createdBy)
    assertTrue(repo.competitiveBooks.value.first { it.id == draftBook.id }.isPublished)

    // Published -> Draft
    val unpublishRes = repo.setCompetitiveBookStatusSuspend(draftBook.id, CompetitiveBookStatus.DRAFT)
    assertTrue("Unpublish must succeed when server confirms both fields", unpublishRes.isSuccess)
    val draftPayload = capturedPayloads.last()
    assertEquals(draftBook.id, draftPayload.first)
    assertEquals("DRAFT", draftPayload.second["status"])
    assertEquals(false, draftPayload.second["isPublished"])
    assertFalse(draftPayload.second.containsKey("createdAt"))
    assertFalse(draftPayload.second.containsKey("createdBy"))
    assertTrue(repo.competitiveBooks.value.first { it.id == draftBook.id }.isDraft)
  }

  @Test
  fun `edit existing book updates exact doc ID preserves immutable fields and rejects stale edited field on server`() = runBlocking {
    val existing = CompetitiveBook(
      id = "comp_edit_exact_1",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Old Author",
      edition = "1st Edition",
      publisher = "Old Publisher",
      description = "Old description",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false,
      createdAtMillis = 999888777L,
      createdBy = adminUser.id
    )
    val serverDocs = mutableMapOf(existing.id to existing)
    var simulateStaleAuthor = true
    val capturedUpdates = mutableListOf<Pair<String, Map<String, Any>>>()
    val fake = FakeWriteBackend(
      updateBehavior = { id, payload ->
        capturedUpdates += id to payload
        val current = serverDocs[id]!!
        serverDocs[id] = current.copy(
          title = payload["title"] as String,
          author = if (simulateStaleAuthor) current.author else payload["author"] as String,
          edition = payload["edition"] as String,
          publisher = payload["publisher"] as String,
          description = payload["description"] as String,
          coverImageUrl = (payload["coverImageUrl"] as? String)?.takeIf { it.isNotEmpty() },
          driveUrl = payload["driveUrl"] as String,
          driveFileId = (payload["driveFileId"] as? String)?.takeIf { it.isNotEmpty() },
          examCategoryIds = (payload["examCategoryIds"] as List<*>).filterIsInstance<String>(),
          verificationStatus = PdfVerificationStatus.fromString(payload["verificationStatus"] as? String),
          status = CompetitiveBookStatus.fromString(payload["status"] as? String),
          isPublishedFlag = payload["isPublished"] as Boolean,
          updatedBy = payload["updatedBy"] as String
        )
      },
      fetchBehavior = { id -> serverDocs[id] }
    )
    val repo = createRepo(initialBooks = listOf(existing))
    repo.competitiveBookWriteBackendOverride = fake

    val editInput = CompetitiveBookInput(
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Updated Faculty Team",
      edition = "3rd Edition",
      publisher = "Updated Press",
      description = "Updated description",
      driveUrl = existing.driveUrl,
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET, CompetitiveBooksCatalog.CAT_ESIC_OFFICER),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.PUBLISHED
    )

    // Stale author returned by Source.SERVER must FAIL loudly
    val staleResult = repo.updateCompetitiveBookSuspend(existing.id, editInput)
    assertTrue("Edit must fail when Source.SERVER returns stale author", staleResult.isFailure)
    assertTrue(
      "Mismatch error must name the stale field: ${staleResult.exceptionOrNull()?.message}",
      staleResult.exceptionOrNull()?.message.orEmpty().contains("author")
    )
    assertEquals(existing.id, capturedUpdates.last().first)
    assertFalse(capturedUpdates.last().second.containsKey("createdAt"))
    assertFalse(capturedUpdates.last().second.containsKey("createdBy"))

    // Once Source.SERVER returns all updated fields, Edit succeeds and preserves createdAt/createdBy
    simulateStaleAuthor = false
    val okResult = repo.updateCompetitiveBookSuspend(existing.id, editInput)
    assertTrue("Edit must succeed when Source.SERVER matches all edited fields", okResult.isSuccess)
    val saved = okResult.getOrThrow()
    assertEquals(existing.id, saved.id)
    assertEquals("Updated Faculty Team", saved.author)
    assertEquals("3rd Edition", saved.edition)
    assertEquals(CompetitiveBookStatus.PUBLISHED, saved.status)
    assertTrue(saved.isPublished)
    assertEquals(999888777L, saved.createdAtMillis)
    assertEquals(adminUser.id, saved.createdBy)
  }

  @Test
  fun `permission denied on publish keeps book DRAFT and surfaces error in Admin UI without reporting success`() {
    val draftBook = CompetitiveBook(
      id = "comp_mission_perm_denied",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    val repo = createRepo(initialBooks = listOf(draftBook))
    var updateCalls = 0
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(
      updateBehavior = { _, _ ->
        updateCalls += 1
        throw FirebaseFirestoreException("Missing or insufficient permissions.", FirebaseFirestoreException.Code.PERMISSION_DENIED)
      },
      fetchBehavior = { draftBook },
      refreshTokenResult = false
    )
    val vm = NursingViewModel(repository = repo)
    val messages = mutableListOf<String>()

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminCompetitiveBooksSection(
          viewModel = vm,
          onOpenPdf = {},
          onActionMessage = { messages += it },
          onVerifyDriveLink = { url ->
            DriveAccessibilityResult(
              status = PdfVerificationStatus.PDF_VERIFIED,
              message = "Verified",
              driveFileId = "1MissionFileId123456",
              normalizedShareUrl = url,
              directDownloadUrl = url
            )
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_competitive_books_section")
      .performScrollToNode(hasTestTag("admin_comp_book_card_${draftBook.id}"))
    composeTestRule.onNodeWithTag("admin_comp_book_toggle_status_${draftBook.id}")
      .performScrollTo()
      .performClick()
    val startMs = System.currentTimeMillis()
    while (messages.isEmpty() && System.currentTimeMillis() - startMs < 5_000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        .idleFor(50L, java.util.concurrent.TimeUnit.MILLISECONDS)
      Thread.sleep(15L)
    }
    composeTestRule.waitForIdle()

    assertEquals("Publish button must invoke backend update once (messages=$messages)", 1, updateCalls)
    assertTrue("Book must stay DRAFT locally on PERMISSION_DENIED", repo.competitiveBooks.value.first { it.id == draftBook.id }.isDraft)
    assertTrue("Must never emit Published success message", messages.none { it.startsWith("Published ") })
    assertTrue(
      "Must surface PERMISSION_DENIED error: $messages",
      messages.any { it.contains("PERMISSION_DENIED") && it.contains(draftBook.id) }
    )
  }

  @Test
  fun `server readback still DRAFT after publish fails loudly in repository and Admin UI`() {
    val draftBook = CompetitiveBook(
      id = "comp_mission_stale_draft",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    val repo = createRepo(initialBooks = listOf(draftBook))
    var updateCalls = 0
    // Simulate update() returning without exception while Source.SERVER still stores DRAFT / isPublished=false
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(
      updateBehavior = { _, _ ->
        updateCalls += 1
        /* no-op simulating unapplied/stale write */
      },
      fetchBehavior = { draftBook }
    )
    val vm = NursingViewModel(repository = repo)
    val messages = mutableListOf<String>()

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminCompetitiveBooksSection(
          viewModel = vm,
          onOpenPdf = {},
          onActionMessage = { messages += it },
          onVerifyDriveLink = { url ->
            DriveAccessibilityResult(
              status = PdfVerificationStatus.PDF_VERIFIED,
              message = "Verified",
              driveFileId = "1MissionFileId123456",
              normalizedShareUrl = url,
              directDownloadUrl = url
            )
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_competitive_books_section")
      .performScrollToNode(hasTestTag("admin_comp_book_card_${draftBook.id}"))
    composeTestRule.onNodeWithTag("admin_comp_book_toggle_status_${draftBook.id}")
      .performScrollTo()
      .performClick()
    val startMs = System.currentTimeMillis()
    while (messages.isEmpty() && System.currentTimeMillis() - startMs < 5_000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        .idleFor(50L, java.util.concurrent.TimeUnit.MILLISECONDS)
      Thread.sleep(15L)
    }
    composeTestRule.waitForIdle()

    assertEquals("Publish button must invoke backend update once (messages=$messages)", 1, updateCalls)
    assertTrue("Book must remain DRAFT when server readback is still DRAFT", repo.competitiveBooks.value.first { it.id == draftBook.id }.isDraft)
    assertTrue("Must never report Publish success when server still stores DRAFT", messages.none { it.startsWith("Published ") })
    assertTrue(
      "Must report verification mismatch: $messages",
      messages.any { it.contains("mismatch", ignoreCase = true) && it.contains("DRAFT") }
    )
  }

  @Test
  fun `production mode without Firestore never silently reports publish or edit success in memory`() = runBlocking {
    com.example.data.FirebaseConfig.resetForTesting()
    val draftBook = CompetitiveBook(
      id = "comp_mission_no_cloud",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    // useCloudBackend = null mirrors production NursingRepository() instantiation
    val repo = NursingRepository(
      useCloudBackend = null,
      initialUsers = listOf(adminUser),
      initialCompetitiveBooks = listOf(draftBook)
    )
    val userField = NursingRepository::class.java.getDeclaredField("_currentUser").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    (userField.get(repo) as kotlinx.coroutines.flow.MutableStateFlow<UserAccount?>).value = adminUser

    val pubRes = repo.setCompetitiveBookStatusSuspend(draftBook.id, CompetitiveBookStatus.PUBLISHED)
    assertTrue("Publish must fail loudly when Firestore is unavailable in production mode", pubRes.isFailure)
    assertTrue(
      "Error must mention Cloud Firestore is unavailable: ${pubRes.exceptionOrNull()?.message}",
      pubRes.exceptionOrNull()?.message.orEmpty().contains("unavailable", ignoreCase = true)
    )
    assertTrue("Local state must remain DRAFT", repo.competitiveBooks.value.first { it.id == draftBook.id }.isDraft)

    val editRes = repo.updateCompetitiveBookSuspend(
      draftBook.id,
      sampleInput(title = "Edited Title", status = CompetitiveBookStatus.PUBLISHED)
    )
    assertTrue("Edit must fail loudly when Firestore is unavailable in production mode", editRes.isFailure)
    assertTrue("Local state must remain unchanged", repo.competitiveBooks.value.first { it.id == draftBook.id }.title == draftBook.title)
  }

  @Test
  fun `slow write exceeding timeout is NOT cancelled keeps local DRAFT on timeout and syncs once server confirms`() = runBlocking {
    val draftBook = CompetitiveBook(
      id = "comp_mission_slow_write",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    assertTrue("Default write timeout must exceed 15s", createRepo().competitiveBookWriteTimeoutMs >= 30_000L)

    val serverDocs = mutableMapOf(draftBook.id to draftBook)
    val releaseWrite = kotlinx.coroutines.CompletableDeferred<Unit>()
    var writeCancelled = false
    var writeCompleted = false

    val repo = createRepo(initialBooks = listOf(draftBook))
    repo.competitiveBookWriteTimeoutMs = 150L
    repo.competitiveBookWriteVerifyTimeoutMs = 150L
    repo.competitiveBookVerifyMaxAttempts = 1
    repo.competitiveBookVerifyRetryDelayMs = 10L
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(
      updateBehavior = { id, payload ->
        try {
          releaseWrite.await()
          serverDocs[id] = draftBook.copy(
            status = CompetitiveBookStatus.fromString(payload["status"] as? String),
            isPublishedFlag = payload["isPublished"] as Boolean
          )
          writeCompleted = true
        } catch (ce: kotlinx.coroutines.CancellationException) {
          writeCancelled = true
          throw ce
        }
      },
      fetchBehavior = { id -> serverDocs[id] }
    )

    val res = repo.setCompetitiveBookStatusSuspend(draftBook.id, CompetitiveBookStatus.PUBLISHED)
    assertTrue("UI call must fail honestly on timeout", res.isFailure)
    val msg = res.exceptionOrNull()?.message.orEmpty()
    assertTrue("Error must include exact doc ID: $msg", msg.contains(draftBook.id))
    assertTrue("Error must mention publish operation: $msg", msg.contains("publish", ignoreCase = true))
    assertTrue("Error must state write was not cancelled: $msg", msg.contains("not cancelled", ignoreCase = true))
    assertTrue("Local UI state must stay DRAFT before confirmation", repo.competitiveBooks.value.first { it.id == draftBook.id }.isDraft)
    assertFalse("In-flight Firestore write must NOT be cancelled by UI timeout", writeCancelled)
    assertTrue("In-flight write must be tracked to avoid overlapping writes", repo.inFlightCompetitiveBookWriteIds.contains(draftBook.id))

    // Complete the delayed Firestore write and confirm background observer syncs true server state
    releaseWrite.complete(Unit)
    var waited = 0
    while (waited < 40 && !repo.competitiveBooks.value.first { it.id == draftBook.id }.isPublished) {
      delay(25L)
      waited++
    }
    assertTrue("Slow write must finish cleanly", writeCompleted)
    assertFalse("Slow write must never be cancelled", writeCancelled)
    assertTrue("Confirmed delayed server state must sync to repository", repo.competitiveBooks.value.first { it.id == draftBook.id }.isPublished)
    assertFalse("In-flight tracking must clear after completion", repo.inFlightCompetitiveBookWriteIds.contains(draftBook.id))
  }

  @Test
  fun `delayed server readback succeeds only after retry returns confirmed PUBLISHED and true`() = runBlocking {
    val draftBook = CompetitiveBook(
      id = "comp_mission_delayed_readback",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    var readAttempts = 0
    val repo = createRepo(initialBooks = listOf(draftBook))
    repo.competitiveBookVerifyMaxAttempts = 2
    repo.competitiveBookVerifyRetryDelayMs = 20L
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(
      updateBehavior = { _, _ -> /* committed slightly after read #1 */ },
      fetchBehavior = {
        readAttempts += 1
        if (readAttempts == 1) {
          draftBook // stale DRAFT on attempt 1
        } else {
          draftBook.copy(status = CompetitiveBookStatus.PUBLISHED, isPublishedFlag = true)
        }
      }
    )

    val res = repo.setCompetitiveBookStatusSuspend(draftBook.id, CompetitiveBookStatus.PUBLISHED)
    assertTrue("Must succeed after delayed Source.SERVER readback confirms PUBLISHED/true", res.isSuccess)
    assertEquals(2, readAttempts)
    assertTrue(res.getOrThrow().isPublished)
    assertTrue(repo.competitiveBooks.value.first { it.id == draftBook.id }.isPublished)
  }

  @Test
  fun `server readback timeout fails loudly keeps book DRAFT and reports explicit isError true to UI`() {
    val draftBook = CompetitiveBook(
      id = "comp_mission_readback_timeout",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    val repo = createRepo(initialBooks = listOf(draftBook))
    repo.competitiveBookWriteVerifyTimeoutMs = 100L
    repo.competitiveBookVerifyMaxAttempts = 2
    repo.competitiveBookVerifyRetryDelayMs = 10L
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(
      updateBehavior = { _, _ -> /* write returned */ },
      fetchBehavior = {
        delay(500L) // exceeds 100ms verification timeout
        draftBook.copy(status = CompetitiveBookStatus.PUBLISHED, isPublishedFlag = true)
      }
    )
    val vm = NursingViewModel(repository = repo)
    val feedback = mutableListOf<Pair<String, Boolean>>()

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminCompetitiveBooksSection(
          viewModel = vm,
          onOpenPdf = {},
          onActionFeedback = { msg, isError -> feedback += msg to isError },
          onVerifyDriveLink = { url ->
            DriveAccessibilityResult(
              status = PdfVerificationStatus.PDF_VERIFIED,
              message = "Verified",
              driveFileId = "1MissionFileId123456",
              normalizedShareUrl = url,
              directDownloadUrl = url
            )
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_competitive_books_section")
      .performScrollToNode(hasTestTag("admin_comp_book_card_${draftBook.id}"))
    composeTestRule.onNodeWithTag("admin_comp_book_toggle_status_${draftBook.id}")
      .performScrollTo()
      .performClick()
    val startMs = System.currentTimeMillis()
    while (feedback.isEmpty() && System.currentTimeMillis() - startMs < 5_000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        .idleFor(50L, java.util.concurrent.TimeUnit.MILLISECONDS)
      Thread.sleep(15L)
    }
    composeTestRule.waitForIdle()

    assertTrue("Expected feedback on readback timeout (got $feedback)", feedback.isNotEmpty())
    val (msg, isError) = feedback.last()
    assertTrue("Readback timeout MUST pass explicit isError = true (never green)", isError)
    assertTrue("Message must include exact doc ID: $msg", msg.contains(draftBook.id))
    assertTrue("Message must mention Source.SERVER/NOT confirmed: $msg", msg.contains("NOT confirmed", ignoreCase = true))
    assertTrue("Book must remain DRAFT until server confirms", repo.competitiveBooks.value.first { it.id == draftBook.id }.isDraft)
  }

  @Test
  fun `admin UI emits explicit isError false only after confirmed server state`() {
    val draftBook = CompetitiveBook(
      id = "comp_mission_confirmed_ui",
      title = "Mission Paricharika 2.0 Vol-I",
      author = "Nursing Faculty",
      edition = "2nd Edition",
      driveUrl = "https://drive.google.com/file/d/1MissionFileId123456/view",
      driveFileId = "1MissionFileId123456",
      examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
      verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
      status = CompetitiveBookStatus.DRAFT,
      isPublishedFlag = false
    )
    val serverDocs = mutableMapOf(draftBook.id to draftBook)
    var failFirst = true
    val repo = createRepo(initialBooks = listOf(draftBook))
    repo.competitiveBookWriteBackendOverride = FakeWriteBackend(
      updateBehavior = { id, payload ->
        if (failFirst) {
          failFirst = false
          throw FirebaseFirestoreException("Permission denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        }
        serverDocs[id] = draftBook.copy(
          status = CompetitiveBookStatus.fromString(payload["status"] as? String),
          isPublishedFlag = payload["isPublished"] as Boolean
        )
      },
      fetchBehavior = { id -> serverDocs[id] },
      refreshTokenResult = false
    )
    val vm = NursingViewModel(repository = repo)
    val feedback = mutableListOf<Pair<String, Boolean>>()

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminCompetitiveBooksSection(
          viewModel = vm,
          onOpenPdf = {},
          onActionFeedback = { msg, isError -> feedback += msg to isError },
          onVerifyDriveLink = { url ->
            DriveAccessibilityResult(
              status = PdfVerificationStatus.PDF_VERIFIED,
              message = "Verified",
              driveFileId = "1MissionFileId123456",
              normalizedShareUrl = url,
              directDownloadUrl = url
            )
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_competitive_books_section")
      .performScrollToNode(hasTestTag("admin_comp_book_card_${draftBook.id}"))
    composeTestRule.onNodeWithTag("admin_comp_book_toggle_status_${draftBook.id}")
      .performScrollTo()
      .performClick()
    val start1 = System.currentTimeMillis()
    while (feedback.isEmpty() && System.currentTimeMillis() - start1 < 5_000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        .idleFor(50L, java.util.concurrent.TimeUnit.MILLISECONDS)
      Thread.sleep(15L)
    }
    composeTestRule.waitForIdle()
    assertTrue("First failed Publish must emit feedback (got $feedback)", feedback.size >= 1)
    assertTrue("First failed Publish must emit isError = true", feedback[0].second)
    assertTrue("Book must stay DRAFT after failure", repo.competitiveBooks.value.first { it.id == draftBook.id }.isDraft)

    composeTestRule.onNodeWithTag("admin_comp_book_toggle_status_${draftBook.id}")
      .performScrollTo()
      .performClick()
    val start2 = System.currentTimeMillis()
    while (feedback.size < 2 && System.currentTimeMillis() - start2 < 5_000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        .idleFor(50L, java.util.concurrent.TimeUnit.MILLISECONDS)
      Thread.sleep(15L)
    }
    composeTestRule.waitForIdle()
    assertTrue("Confirmed Publish must emit second feedback (got $feedback)", feedback.size >= 2)
    assertFalse("Confirmed Publish must emit isError = false", feedback[1].second)
    assertTrue("Message must confirm Published: ${feedback[1].first}", feedback[1].first.startsWith("Published "))
    assertTrue("Book must now be PUBLISHED", repo.competitiveBooks.value.first { it.id == draftBook.id }.isPublished)
  }
}
