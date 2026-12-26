package com.example

import com.example.data.BookSourceType
import com.example.data.ClinicalSpecialty
import com.example.data.CompetitiveBook
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveExamCategory
import com.example.data.FirestoreResourceDeleteBackend
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.ResourceDeletionException
import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.data.model.ClinicalSkillStatus
import com.example.data.model.ClinicalSkillVideo
import com.example.data.model.PreviousYearPaper
import com.example.data.model.PreviousYearPaperStatus
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResourceDeletionReliabilityRobolectricTest {

  private class FakeDeleteBackend(
    var deleteBehavior: suspend (collection: String, docId: String) -> Unit = { _, _ -> },
    var existsBehavior: suspend (collection: String, docId: String) -> Boolean = { _, _ -> false },
    var refreshTokenResult: Boolean = true
  ) : FirestoreResourceDeleteBackend {
    val deleteCalls = mutableListOf<Pair<String, String>>()
    val verifyCalls = mutableListOf<Pair<String, String>>()
    var tokenRefreshCount = 0

    override suspend fun deleteDocument(collection: String, docId: String) {
      deleteCalls.add(collection to docId)
      deleteBehavior(collection, docId)
    }

    override suspend fun documentExistsOnServer(collection: String, docId: String): Boolean {
      verifyCalls.add(collection to docId)
      return existsBehavior(collection, docId)
    }

    override suspend fun refreshAuthToken(): Boolean {
      tokenRefreshCount += 1
      return refreshTokenResult
    }
  }

  private fun adminUser(bookmarkedBookIds: Set<String> = emptySet(), savedPaperIds: Set<String> = emptySet()): UserAccount {
    return UserAccount(
      id = "admin_uid_1",
      email = "admin@nursing.edu",
      fullName = "Admin Nurse",
      role = UserRole.ADMIN,
      course = "M.Sc. Nursing",
      institution = "Nursing College",
      semesterOrYear = 1,
      isActive = true,
      bookmarkedBookIds = bookmarkedBookIds,
      savedPaperIds = savedPaperIds
    )
  }

  private fun studentUser(): UserAccount {
    return UserAccount(
      id = "student_uid_1",
      email = "student@nursing.edu",
      fullName = "Student Nurse",
      role = UserRole.STUDENT,
      course = "B.Sc. Nursing",
      institution = "Nursing College",
      semesterOrYear = 1,
      isActive = true
    )
  }

  private fun sampleBook(id: String = "book_1") = Book(
    id = id,
    title = "Anatomy Textbook",
    author = "B.D. Chaurasia",
    edition = "8th",
    categoryId = "cat_anatomy",
    categoryName = "Applied Anatomy & Physiology",
    publisher = "CBS",
    year = "2024",
    pages = 400,
    isbn = "978-0000000000",
    description = "Textbook",
    bookType = BookType.TEXTBOOK,
    origin = BookOrigin.INDIAN,
    semesters = listOf(1),
    isRecommended = true,
    sourceType = BookSourceType.GOOGLE_DRIVE,
    driveFileId = "1ABCDEFGH12345678",
    pdfUrl = "https://drive.google.com/file/d/1ABCDEFGH12345678/view",
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED
  )

  private fun sampleCompetitiveBook(id: String = "comp_large_1") = CompetitiveBook(
    id = id,
    title = "Large NORCET Master Guide",
    author = "Test Author",
    edition = "5th",
    driveUrl = "https://drive.google.com/file/d/1COMPBOOK123456789/view",
    driveFileId = "1COMPBOOK123456789",
    examCategoryIds = listOf("aiims_norcet"),
    verificationStatus = PdfVerificationStatus.UNVERIFIED,
    status = CompetitiveBookStatus.DRAFT,
    isPublishedFlag = false
  )

  private fun sampleResearchPaper(id: String = "paper_1") = ResearchPaper(
    id = id,
    title = "Hand Hygiene Study",
    authors = "A. Nurse",
    publicationYear = 2024,
    journal = "IJN",
    abstractText = "Abstract",
    keywords = listOf("hygiene"),
    subject = "Fundamentals",
    status = ResearchPaperStatus.DRAFT
  )

  private fun sampleSyllabus(id: String = "syl_1") = SyllabusEntry(
    id = id,
    programme = SyllabusProgrammeType.BSC,
    semester = 1,
    title = "B.Sc Sem 1 Syllabus",
    status = SyllabusStatus.DRAFT
  )

  private fun samplePyq(id: String = "pyq_1") = PreviousYearPaper(
    id = id,
    title = "Anatomy 2023 Paper",
    universityId = "ruhhs",
    universityName = "RUHS",
    semester = 1,
    subjectId = "anatomy_physiology",
    subjectName = "Applied Anatomy & Physiology",
    examYear = 2023,
    pdfUrl = "https://drive.google.com/file/d/1PYQPAPER12345678/view",
    driveFileId = "1PYQPAPER12345678",
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    status = PreviousYearPaperStatus.DRAFT
  )

  private fun sampleClinicalSkill(id: String = "skill_1") = ClinicalSkillVideo(
    id = id,
    title = "IV Cannulation",
    specialty = ClinicalSpecialty.NURSING_FOUNDATION.id,
    procedureCategory = "Medication Administration",
    procedureName = "IV Cannulation",
    description = "Demo",
    semesters = listOf(1),
    sourceUrl = "https://drive.google.com/file/d/1CLINICAL12345678/view",
    driveFileId = "1CLINICAL12345678",
    status = ClinicalSkillStatus.DRAFT
  )

  private fun sampleCustomCategory(id: String = "custom_jipmer") = CompetitiveExamCategory(
    id = id,
    name = "JIPMER Nursing Officer",
    shortLabel = "JIPMER",
    description = "Custom exam",
    sortOrder = 99,
    isDefault = false,
    isActive = true
  )

  private fun createAdminRepo(
    bookmarkedBookIds: Set<String> = emptySet(),
    savedPaperIds: Set<String> = emptySet(),
    nowMillis: () -> Long = { 1_000_000L }
  ): NursingRepository {
    val admin = adminUser(bookmarkedBookIds = bookmarkedBookIds, savedPaperIds = savedPaperIds)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(admin, studentUser()),
      initialBooks = listOf(sampleBook()),
      initialCompetitiveBooks = listOf(sampleCompetitiveBook()),
      initialResearchPapers = listOf(sampleResearchPaper()),
      initialSyllabusEntries = listOf(sampleSyllabus()),
      initialPreviousYearPapers = listOf(samplePyq()),
      initialClinicalSkillVideos = listOf(sampleClinicalSkill()),
      initialCompetitiveExamCategories = listOf(sampleCustomCategory()),
      nowMillisProvider = nowMillis
    )
    assertTrue(repo.login(admin.email, "AdminPassword123!").isSuccess)
    return repo
  }

  @Test
  fun `competitive book delete timeout confirms deletion when server shows document is gone`() = runBlocking {
    val repo = createAdminRepo(bookmarkedBookIds = setOf("comp_large_1"))
    repo.deleteResourceTimeoutMs = 80L
    repo.deleteVerifyTimeoutMs = 500L
    val fake = FakeDeleteBackend(
      deleteBehavior = { _, _ -> delay(500L) },
      existsBehavior = { _, _ -> false }
    )
    repo.deleteBackendOverride = fake

    val result = repo.deleteCompetitiveBookSuspend("comp_large_1")

    assertTrue("Expected success when server confirms document no longer exists", result.isSuccess)
    assertEquals(listOf("competitive_books" to "comp_large_1"), fake.deleteCalls)
    assertEquals(listOf("competitive_books" to "comp_large_1"), fake.verifyCalls)
    assertTrue(repo.competitiveBooks.value.none { it.id == "comp_large_1" })
    assertFalse(repo.studentProfile.value.bookmarkedBookIds.contains("comp_large_1"))
  }

  @Test
  fun `competitive book delete timeout fails clearly keeps item and succeeds on retry`() = runBlocking {
    val repo = createAdminRepo()
    repo.deleteResourceTimeoutMs = 80L
    repo.deleteVerifyTimeoutMs = 500L
    var shouldTimeout = true
    var docExistsOnServer = true
    val fake = FakeDeleteBackend(
      deleteBehavior = { _, _ ->
        if (shouldTimeout) {
          delay(500L)
        } else {
          docExistsOnServer = false
        }
      },
      existsBehavior = { _, _ -> docExistsOnServer }
    )
    repo.deleteBackendOverride = fake

    val firstAttempt = repo.deleteCompetitiveBookSuspend("comp_large_1")
    assertTrue(firstAttempt.isFailure)
    val err = firstAttempt.exceptionOrNull()
    assertTrue(err is ResourceDeletionException)
    assertTrue((err as ResourceDeletionException).isRetryable)
    assertFalse(
      "Should never expose raw Kotlin TimeoutCancellationException message",
      err.message.orEmpty().contains("Timed out waiting for 15000 ms")
    )
    assertTrue("Book must remain visible until deletion is confirmed", repo.competitiveBooks.value.any { it.id == "comp_large_1" })

    // Retry succeeds and Source.SERVER confirms deletion
    shouldTimeout = false
    val retryAttempt = repo.deleteCompetitiveBookSuspend("comp_large_1")
    assertTrue(retryAttempt.isSuccess)
    assertTrue(repo.competitiveBooks.value.none { it.id == "comp_large_1" })
    assertEquals(2, fake.deleteCalls.size)
    assertEquals(2, fake.verifyCalls.size)
  }

  @Test
  fun `competitive book delete fails loudly when Source SERVER still shows document exists after delete`() = runBlocking {
    val repo = createAdminRepo()
    val fake = FakeDeleteBackend(
      deleteBehavior = { _, _ -> Unit }, // delete() returns without throwing, but doc still exists on server!
      existsBehavior = { _, _ -> true }
    )
    repo.deleteBackendOverride = fake

    val result = repo.deleteCompetitiveBookSuspend("comp_large_1")

    assertTrue("Must not report success when Source.SERVER still sees the document", result.isFailure)
    assertTrue(result.exceptionOrNull() is ResourceDeletionException)
    assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("/competitive_books/comp_large_1"))
    assertEquals(listOf("competitive_books" to "comp_large_1"), fake.verifyCalls)
    assertTrue("Book must remain in UI state until server confirms removal", repo.competitiveBooks.value.any { it.id == "comp_large_1" })
  }

  @Test
  fun `competitive book delete fails loudly when post-delete Source SERVER verification throws`() = runBlocking {
    val repo = createAdminRepo()
    val fake = FakeDeleteBackend(
      deleteBehavior = { _, _ -> Unit },
      existsBehavior = { _, _ ->
        throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE)
      }
    )
    repo.deleteBackendOverride = fake

    val result = repo.deleteCompetitiveBookSuspend("comp_large_1")

    assertTrue("Must fail when post-delete Source.SERVER verification cannot complete", result.isFailure)
    assertTrue(result.exceptionOrNull() is ResourceDeletionException)
    assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Source.SERVER verification failed"))
    assertTrue(repo.competitiveBooks.value.any { it.id == "comp_large_1" })
  }

  @Test
  fun `delete timeout with failed server verification never claims fake success`() = runBlocking {
    val repo = createAdminRepo()
    repo.deleteResourceTimeoutMs = 80L
    repo.deleteVerifyTimeoutMs = 80L
    repo.deleteBackendOverride = FakeDeleteBackend(
      deleteBehavior = { _, _ -> delay(500L) },
      existsBehavior = { _, _ ->
        delay(500L)
        false
      }
    )

    val result = repo.deleteCompetitiveBookSuspend("comp_large_1")

    assertTrue(result.isFailure)
    assertTrue(result.exceptionOrNull() is ResourceDeletionException)
    assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Could not confirm"))
    assertTrue(repo.competitiveBooks.value.any { it.id == "comp_large_1" })
  }

  @Test
  fun `permission denied refreshes auth token once and retries delete`() = runBlocking {
    val repo = createAdminRepo()
    var attempts = 0
    val fake = FakeDeleteBackend(
      deleteBehavior = { _, _ ->
        attempts += 1
        if (attempts == 1) {
          throw FirebaseFirestoreException("Token expired", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        }
      },
      refreshTokenResult = true
    )
    repo.deleteBackendOverride = fake

    val result = repo.deleteCompetitiveBookSuspend("comp_large_1")

    assertTrue(result.isSuccess)
    assertEquals(1, fake.tokenRefreshCount)
    assertEquals(2, fake.deleteCalls.size)
    assertTrue(repo.competitiveBooks.value.none { it.id == "comp_large_1" })
  }

  @Test
  fun `deleteBookSuspend waits for firestore failure instead of reporting fake success`() = runBlocking {
    val repo = createAdminRepo()
    repo.deleteBackendOverride = FakeDeleteBackend(
      deleteBehavior = { _, _ ->
        throw FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
      },
      refreshTokenResult = false
    )

    val result = repo.deleteBookSuspend("book_1")

    assertTrue(result.isFailure)
    assertTrue(repo.books.value.any { it.id == "book_1" })
  }

  @Test
  fun `all resource categories delete exact collection path and document id`() = runBlocking {
    val repo = createAdminRepo(savedPaperIds = setOf("paper_1"))
    val fake = FakeDeleteBackend()
    repo.deleteBackendOverride = fake

    assertTrue(repo.deleteBookSuspend("book_1").isSuccess)
    assertTrue(repo.deleteCompetitiveBookSuspend("comp_large_1").isSuccess)
    assertTrue(repo.deleteResearchPaperSuspend("paper_1").isSuccess)
    assertTrue(repo.deleteSyllabusEntrySuspend("syl_1").isSuccess)
    assertTrue(repo.deletePreviousYearPaperSuspend("pyq_1").isSuccess)
    assertTrue(repo.deleteClinicalSkillVideoSuspend("skill_1").isSuccess)
    assertTrue(repo.deleteCompetitiveExamCategorySuspend("custom_jipmer").isSuccess)

    assertEquals(
      listOf(
        "books" to "book_1",
        "competitive_books" to "comp_large_1",
        "research_papers" to "paper_1",
        "syllabus" to "syl_1",
        "previous_year_papers" to "pyq_1",
        "clinical_skills" to "skill_1",
        "competitive_exam_categories" to "custom_jipmer"
      ),
      fake.deleteCalls
    )
    assertTrue(repo.books.value.isEmpty())
    assertTrue(repo.competitiveBooks.value.isEmpty())
    assertTrue(repo.researchPapers.value.isEmpty())
    assertTrue(repo.syllabusEntries.value.isEmpty())
    assertTrue(repo.previousYearPapers.value.isEmpty())
    assertTrue(repo.clinicalSkillVideos.value.isEmpty())
    assertTrue(repo.competitiveExamCategories.value.none { it.id == "custom_jipmer" })
    assertFalse(repo.studentProfile.value.savedPaperIds.contains("paper_1"))
  }

  @Test
  fun `stale cached snapshot cannot resurrect confirmed deleted resource`() = runBlocking {
    var clock = 1_000_000L
    val repo = createAdminRepo(nowMillis = { clock })
    repo.deleteBackendOverride = FakeDeleteBackend()

    val deletedBook = sampleCompetitiveBook("comp_large_1")
    val otherBook = sampleCompetitiveBook("comp_other_2")
    assertTrue(repo.deleteCompetitiveBookSuspend(deletedBook.id).isSuccess)

    // Stale cache snapshot still contains comp_large_1 -> must be suppressed
    val filteredCache = repo.filterConfirmedDeleted(
      collection = NursingRepository.COLLECTION_COMPETITIVE_BOOKS,
      items = listOf(deletedBook, otherBook),
      isFromCache = true,
      idSelector = { it.id }
    )
    assertEquals(listOf("comp_other_2"), filteredCache.map { it.id })

    // Server snapshot moments later still carrying it (in-flight race) -> suppressed
    clock += 2_000L
    val filteredRace = repo.filterConfirmedDeleted(
      collection = NursingRepository.COLLECTION_COMPETITIVE_BOOKS,
      items = listOf(deletedBook, otherBook),
      isFromCache = false,
      idSelector = { it.id }
    )
    assertEquals(listOf("comp_other_2"), filteredRace.map { it.id })

    // Authoritative server snapshot AFTER race window with recreated ID -> server truth wins
    clock += 20_000L
    val filteredRecreated = repo.filterConfirmedDeleted(
      collection = NursingRepository.COLLECTION_COMPETITIVE_BOOKS,
      items = listOf(deletedBook, otherBook),
      isFromCache = false,
      idSelector = { it.id }
    )
    assertEquals(listOf("comp_large_1", "comp_other_2"), filteredRecreated.map { it.id })
  }

  @Test
  fun `non admin cannot delete any resource`() = runBlocking {
    val repo = createAdminRepo()
    val fake = FakeDeleteBackend()
    repo.deleteBackendOverride = fake
    repo.logout()
    assertTrue(repo.login("student@nursing.edu", "StudentPassword123!").isSuccess)

    assertTrue(repo.deleteBookSuspend("book_1").exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteCompetitiveBookSuspend("comp_large_1").exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteResearchPaperSuspend("paper_1").exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteSyllabusEntrySuspend("syl_1").exceptionOrNull() is SecurityException)
    assertTrue(repo.deletePreviousYearPaperSuspend("pyq_1").exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteClinicalSkillVideoSuspend("skill_1").exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteCompetitiveExamCategorySuspend("custom_jipmer").exceptionOrNull() is SecurityException)
    assertTrue("No Firestore delete calls should ever occur for non-admins", fake.deleteCalls.isEmpty())
  }
}
