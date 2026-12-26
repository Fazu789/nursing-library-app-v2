package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.data.ClinicalSpecialty
import com.example.data.NursingRepository
import com.example.data.PyqCatalog
import com.example.data.SectionContentState
import com.example.data.SectionContentVisibility
import com.example.data.model.Book
import com.example.data.model.BookType
import com.example.data.model.ClinicalSkillStatus
import com.example.data.model.ClinicalSkillVideo
import com.example.data.model.PendingResource
import com.example.data.model.PreviousYearPaper
import com.example.data.model.PreviousYearPaperStatus
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResourceApprovalStatus
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.ui.NursingViewModel
import com.example.ui.screens.ClinicalSkillsHomeScreen
import com.example.ui.screens.ClinicalSpecialtyVideosScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryBrowseMode
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PreviousYearQuestionPapersScreen
import com.example.ui.screens.ResearchScreen
import com.example.ui.screens.SyllabusMainScreen
import com.example.ui.screens.SyllabusPdfReaderScreen
import com.example.ui.screens.SyllabusProgrammeScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DynamicComingSoonBannerRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun samplePublishedPyq(
    id: String = "pyq_pub_1",
    universityId: String = PyqCatalog.UNIVERSITY_JAMMU_ID,
    semester: Int = 2,
    subjectId: String = "pyq_s2_biochemistry_nutrition",
    subjectName: String = "Biochemistry and Nutrition",
    status: PreviousYearPaperStatus = PreviousYearPaperStatus.PUBLISHED
  ) = PreviousYearPaper(
    id = id,
    title = "University of Jammu Sem $semester Exam Paper ($id)",
    universityId = universityId,
    universityName = PyqCatalog.findUniversityById(universityId)?.name ?: "University of Jammu",
    semester = semester,
    subjectId = subjectId,
    subjectName = subjectName,
    examYear = 2024,
    pdfUrl = "https://drive.google.com/uc?export=download&id=$id",
    status = status
  )

  private fun sampleSyllabus(
    id: String,
    programme: SyllabusProgrammeType,
    semester: Int? = null,
    academicYear: Int? = null,
    specialty: String = "",
    status: SyllabusStatus = SyllabusStatus.PUBLISHED
  ) = SyllabusEntry(
    id = id,
    programme = programme,
    semester = semester,
    semesters = semester?.let { listOf(it) } ?: emptyList(),
    academicYear = academicYear,
    specialty = specialty,
    title = "${programme.label} Syllabus ($id)",
    pdfUrl = "https://drive.google.com/uc?export=download&id=$id",
    status = status
  )

  private fun sampleResearchPaper(
    id: String = "res_pub_1",
    status: ResearchPaperStatus = ResearchPaperStatus.PUBLISHED,
    isSample: Boolean = false
  ) = ResearchPaper(
    id = id,
    title = "Evidence-Based Nursing Protocol ($id)",
    authors = "Dr. A. Nurse",
    journal = "Indian Journal of Nursing",
    publicationYear = 2025,
    subject = "Medical-Surgical Nursing",
    abstractText = "Clinical findings on patient outcomes.",
    pdfUrl = "https://drive.google.com/uc?export=download&id=$id",
    status = status,
    isSampleReference = isSample
  )

  private fun sampleClinicalVideo(
    id: String,
    specialty: ClinicalSpecialty = ClinicalSpecialty.NURSING_FOUNDATION,
    procedureCategory: String = "Vital Signs",
    semester: Int = 1,
    status: ClinicalSkillStatus = ClinicalSkillStatus.PUBLISHED
  ) = ClinicalSkillVideo(
    id = id,
    title = "Clinical Procedure ($id)",
    specialty = specialty.id,
    procedureCategory = procedureCategory,
    procedureName = "Clinical Procedure ($id)",
    description = "Step-by-step clinical demonstration.",
    semesters = listOf(semester),
    sourceUrl = "https://drive.google.com/file/d/$id/view",
    driveFileId = id,
    status = status
  )

  private fun sampleBook(
    id: String,
    semester: Int,
    isActive: Boolean = true
  ) = Book(
    id = id,
    title = "Nursing Textbook Sem $semester ($id)",
    author = "INC Editorial Board",
    edition = "2nd Edition",
    categoryId = "inc_found",
    categoryName = "Nursing Foundation I and II",
    publisher = "INC Press",
    year = "2025",
    pages = 320,
    isbn = "978-0000000001",
    description = "Approved nursing curriculum textbook.",
    semesters = listOf(semester),
    pdfUrl = "https://drive.google.com/uc?export=download&id=$id",
    isActive = isActive
  )

  // ---------------------------------------------------------------------------
  // 0. Pure Unit Contract for SectionContentVisibility
  // ---------------------------------------------------------------------------

  @Test
  fun `SectionContentVisibility enforces strict Loading Error Empty HasContent rules`() {
    assertEquals(SectionContentState.Empty, SectionContentVisibility.resolveState(0, false, null))
    assertTrue(SectionContentVisibility.shouldShowComingSoon(0, false, null))

    // Never Coming Soon while loading
    assertEquals(SectionContentState.Loading, SectionContentVisibility.resolveState(0, true, null))
    assertFalse(SectionContentVisibility.shouldShowComingSoon(0, true, null))

    // Never Coming Soon on Firestore error
    assertTrue(SectionContentVisibility.resolveState(0, false, "PERMISSION_DENIED") is SectionContentState.Error)
    assertFalse(SectionContentVisibility.shouldShowComingSoon(0, false, "PERMISSION_DENIED"))

    // Content always wins over empty/loading/error
    assertEquals(SectionContentState.HasContent(2), SectionContentVisibility.resolveState(2, false, null))
    assertEquals(SectionContentState.HasContent(2), SectionContentVisibility.resolveState(2, true, null))
    assertEquals(SectionContentState.HasContent(2), SectionContentVisibility.resolveState(2, false, "Transient error"))
    assertFalse(SectionContentVisibility.shouldShowComingSoon(2, false, null))
  }

  // ---------------------------------------------------------------------------
  // 1, 2, 3 & 6: PYQ Dynamic Coming Soon (Empty -> Draft/Verified stays -> First Published hides -> Removed restores)
  // ---------------------------------------------------------------------------

  @Test
  fun `HomeScreen and PYQ Screen show Coming Soon when empty or only draft-verified, hide on first published PYQ, and restore on removal`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val activeView = mutableStateOf("HOME")
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        if (activeView.value == "HOME") {
          HomeScreen(
            viewModel = viewModel,
            onNavigateToTab = {},
            onOpenBook = {},
            onOpenCategory = {},
            onStartQuiz = {},
            onOpenProcedure = {},
            onOpenSearch = {}
          )
        } else {
          PreviousYearQuestionPapersScreen(
            viewModel = viewModel,
            onBackClick = {},
            onReadPdf = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // Test 1: Empty section shows Coming Soon on Home
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_pyq_coming_soon_banner"))
    composeTestRule.onNodeWithTag("home_pyq_coming_soon_banner").assertIsDisplayed()

    // Test 3: DRAFT and VERIFIED (unpublished) PYQs do NOT hide Coming Soon
    composeTestRule.runOnUiThread {
      repo.applyCloudPreviousYearPapers(
        listOf(
          samplePublishedPyq(id = "pyq_draft_1", status = PreviousYearPaperStatus.DRAFT),
          samplePublishedPyq(id = "pyq_verified_1", status = PreviousYearPaperStatus.VERIFIED)
        )
      )
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("home_pyq_coming_soon_banner").assertIsDisplayed()

    // Also verify on PYQ Screen
    composeTestRule.runOnUiThread { activeView.value = "PYQ" }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_screen_coming_soon_banner").assertIsDisplayed()

    // Test 2: First published PYQ automatically hides Coming Soon on both PYQ Screen and HomeScreen
    composeTestRule.runOnUiThread {
      repo.applyCloudPreviousYearPapers(
        listOf(samplePublishedPyq(id = "pyq_live_1", semester = 2, status = PreviousYearPaperStatus.PUBLISHED))
      )
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("pyq_screen_coming_soon_banner").assertCountEquals(0)

    composeTestRule.runOnUiThread { activeView.value = "HOME" }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("home_pyq_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_pyq_card_pyq_live_1"))
    composeTestRule.onNodeWithTag("home_pyq_card_pyq_live_1").assertIsDisplayed()

    // Test 6: Removing final published PYQ automatically restores Coming Soon
    composeTestRule.runOnUiThread {
      repo.applyCloudPreviousYearPapers(emptyList())
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_pyq_coming_soon_banner"))
    composeTestRule.onNodeWithTag("home_pyq_coming_soon_banner").assertIsDisplayed()
  }

  // ---------------------------------------------------------------------------
  // 1, 2, 3 & 6: Syllabus (NP & M.Sc.) Dynamic Coming Soon + NP PDF Reader Unblocked When Published
  // ---------------------------------------------------------------------------

  @Test
  fun `NP and MSc Syllabus Coming Soon badges and banners disappear dynamically on first published entry and restore when removed`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(
        sampleSyllabus("syl_np_draft", SyllabusProgrammeType.NP, specialty = "Critical Care NP", status = SyllabusStatus.DRAFT),
        sampleSyllabus("syl_msc_draft", SyllabusProgrammeType.MSC, academicYear = 1, specialty = "Medical-Surgical Nursing", status = SyllabusStatus.DRAFT)
      )
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val viewMode = mutableStateOf("MAIN")
    val openedPdfIds = mutableListOf<String>()

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        when (viewMode.value) {
          "MAIN" -> SyllabusMainScreen(
            viewModel = viewModel,
            onBackClick = {},
            onSelectProgramme = { viewMode.value = it.name }
          )
          "NP" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.NP,
            viewModel = viewModel,
            onBackClick = { viewMode.value = "MAIN" },
            onReadSyllabusPdf = { openedPdfIds.add(it.id) }
          )
          "MSC" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.MSC,
            viewModel = viewModel,
            onBackClick = { viewMode.value = "MAIN" },
            onReadSyllabusPdf = { openedPdfIds.add(it.id) }
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // Draft-only -> NP Coming Soon badge still shown on SyllabusMainScreen
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_NP"))
    composeTestRule.onNodeWithTag("syllabus_card_np_coming_soon_badge", useUnmergedTree = true)
      .assertIsDisplayed()

    // Draft-only -> M.Sc. banner shown inside M.Sc. section, NP banner shown inside NP section
    composeTestRule.runOnUiThread { viewMode.value = "MSC" }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_msc_coming_soon_banner").assertIsDisplayed()

    composeTestRule.runOnUiThread { viewMode.value = "NP" }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_np_coming_soon_banner").assertIsDisplayed()

    // Publish first valid NP syllabus -> NP Coming Soon banner & badge disappear immediately, while M.Sc. stays Coming Soon!
    val publishedNp = sampleSyllabus("syl_np_pub_1", SyllabusProgrammeType.NP, specialty = "Critical Care NP", status = SyllabusStatus.PUBLISHED)
    composeTestRule.runOnUiThread {
      repo.applyCloudSyllabusEntries(listOf(publishedNp))
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("syllabus_np_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onNodeWithTag("syllabus_entry_card_syl_np_pub_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_read_pdf_syl_np_pub_1").performClick()
    composeTestRule.waitForIdle()
    assertEquals(listOf("syl_np_pub_1"), openedPdfIds)

    // Main screen NP card no longer shows Coming Soon badge (shows "1 published syllabus")
    composeTestRule.runOnUiThread { viewMode.value = "MAIN" }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("syllabus_card_np_coming_soon_badge", useUnmergedTree = true)
      .assertCountEquals(0)

    // M.Sc. remains unaffected (independent section isolation)
    composeTestRule.runOnUiThread { viewMode.value = "MSC" }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_msc_coming_soon_banner").assertIsDisplayed()

    // Removing the final published NP syllabus restores Coming Soon
    composeTestRule.runOnUiThread {
      repo.applyCloudSyllabusEntries(emptyList())
      viewMode.value = "NP"
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_np_coming_soon_banner").assertIsDisplayed()
  }

  @Test
  fun `published NP syllabus entry opens in SyllabusPdfReaderScreen instead of being blocked by hardcoded Coming Soon`() {
    val publishedNp = sampleSyllabus("syl_np_reader_live", SyllabusProgrammeType.NP, specialty = "Emergency NP", status = SyllabusStatus.PUBLISHED)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(publishedNp)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val fetchCalls = AtomicInteger(0)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        SyllabusPdfReaderScreen(
          syllabusId = publishedNp.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfFetcher = { _, _, _ ->
            fetchCalls.incrementAndGet()
            Result.failure(IllegalStateException("Simulated fetch attempt"))
          }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Fetch was attempted (no longer blocked by hardcoded Coming Soon)
    assertTrue("Published NP syllabus PDF must not be hardcoded-blocked", fetchCalls.get() >= 1)
    composeTestRule.onAllNodesWithTag("syllabus_reader_pdf_unavailable").assertCountEquals(0)
  }

  // ---------------------------------------------------------------------------
  // 4. Semester Isolation (Semester 2 upload does NOT affect Semester 3)
  // ---------------------------------------------------------------------------

  @Test
  fun `uploading to Semester 2 hides Semester 2 Coming Soon without affecting Semester 3 in Syllabus, PYQ, and Library`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(
        sampleBook("book_sem2_active", semester = 2, isActive = true),
        sampleBook("book_sem3_inactive", semester = 3, isActive = false)
      ),
      initialPendingResources = listOf(
        PendingResource(
          id = "edu_pending_sem3",
          title = "Pending Educator Book Sem 3",
          author = "Faculty Contributor",
          suggestedCategory = "Pharmacology",
          assignedSemesters = listOf(3),
          botDetectedDate = "2026-01-10",
          fileSize = "12 MB",
          extractedCaption = "Pending Semester 3 Pharmacology PDF",
          status = ResourceApprovalStatus.PENDING
        )
      ),
      initialSyllabusEntries = listOf(
        sampleSyllabus("syl_bsc_sem2", SyllabusProgrammeType.BSC, semester = 2, status = SyllabusStatus.PUBLISHED),
        sampleSyllabus("syl_bsc_sem3_draft", SyllabusProgrammeType.BSC, semester = 3, status = SyllabusStatus.DRAFT)
      ),
      initialPreviousYearPapers = listOf(
        samplePublishedPyq(
          id = "pyq_sem2_pub",
          universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
          semester = 2,
          subjectId = "pyq_s2_biochemistry_nutrition",
          subjectName = "Biochemistry and Nutrition",
          status = PreviousYearPaperStatus.PUBLISHED
        ),
        samplePublishedPyq(
          id = "pyq_sem3_draft",
          universityId = PyqCatalog.UNIVERSITY_JAMMU_ID,
          semester = 3,
          subjectId = "pyq_s3_microbiology_infection_control",
          subjectName = "Microbiology and Infection Control",
          status = PreviousYearPaperStatus.DRAFT
        )
      )
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val mode = mutableStateOf("SYLLABUS_BSC")
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        when (mode.value) {
          "SYLLABUS_BSC" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.BSC,
            viewModel = viewModel,
            onBackClick = {},
            onReadSyllabusPdf = {}
          )
          "PYQ" -> PreviousYearQuestionPapersScreen(
            viewModel = viewModel,
            onBackClick = {},
            onReadPdf = {}
          )
          "LIBRARY" -> LibraryScreen(
            viewModel = viewModel,
            onOpenBook = {},
            onReadBook = {},
            onOpenSubject = {},
            initialBrowseMode = LibraryBrowseMode.SEMESTERS
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // 1. B.Sc. Syllabus: Semester 2 has no Coming Soon; Semester 3 keeps Coming Soon
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_semester_2"))
    composeTestRule.onAllNodesWithTag("syllabus_bsc_sem_2_coming_soon").assertCountEquals(0)
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_semester_3"))
    composeTestRule.onNodeWithTag("syllabus_bsc_sem_3_coming_soon").assertIsDisplayed()

    // 2. PYQ: Jammu Sem 2 hides Coming Soon; Jammu Sem 3 independently shows Coming Soon
    composeTestRule.runOnUiThread {
      mode.value = "PYQ"
      viewModel.selectPyqUniversity(PyqCatalog.UNIVERSITY_JAMMU_ID)
      viewModel.selectPyqSemester(2)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("pyq_semester_coming_soon_banner_${PyqCatalog.UNIVERSITY_JAMMU_ID}_2").assertCountEquals(0)

    composeTestRule.runOnUiThread {
      viewModel.selectPyqSemester(3)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_semester_coming_soon_banner_${PyqCatalog.UNIVERSITY_JAMMU_ID}_3").assertIsDisplayed()

    // 3. Library Books: Sem 2 active book hides Sem 2 Coming Soon; Sem 3 (only inactive + pending educator) keeps Coming Soon
    composeTestRule.runOnUiThread {
      viewModel.setLibrarySelectedSemester(2)
      mode.value = "LIBRARY"
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("library_semester_2_coming_soon").assertCountEquals(0)

    composeTestRule.runOnUiThread {
      viewModel.setLibrarySelectedSemester(3)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("semester_books_list")
      .performScrollToNode(hasTestTag("library_semester_3_coming_soon"))
    composeTestRule.onNodeWithTag("library_semester_3_coming_soon").assertIsDisplayed()
  }

  // ---------------------------------------------------------------------------
  // 5. Clinical Skills Subsection Isolation (Specialty, Category, Semester) + Removal Restores Coming Soon
  // ---------------------------------------------------------------------------

  @Test
  fun `Clinical Skills isolates Coming Soon independently by specialty, procedure category, and semester`() {
    val pubVitalSem1 = sampleClinicalVideo(
      id = "cs_nf_vital_s1",
      specialty = ClinicalSpecialty.NURSING_FOUNDATION,
      procedureCategory = "Vital Signs",
      semester = 1,
      status = ClinicalSkillStatus.PUBLISHED
    )
    val draftMsn = sampleClinicalVideo(
      id = "cs_msn_draft",
      specialty = ClinicalSpecialty.MEDICAL_SURGICAL,
      procedureCategory = "IV Therapy",
      semester = 3,
      status = ClinicalSkillStatus.DRAFT
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialClinicalSkillVideos = listOf(pubVitalSem1, draftMsn)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val screenMode = mutableStateOf("HOME")
    val activeSpecialty = mutableStateOf(ClinicalSpecialty.NURSING_FOUNDATION.id)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        if (screenMode.value == "HOME") {
          ClinicalSkillsHomeScreen(
            viewModel = viewModel,
            onSelectSpecialty = {
              activeSpecialty.value = it.id
              screenMode.value = "SPECIALTY"
            },
            onOpenSkillDetail = {}
          )
        } else {
          ClinicalSpecialtyVideosScreen(
            specialtyId = activeSpecialty.value,
            viewModel = viewModel,
            onBackClick = { screenMode.value = "HOME" },
            onOpenSkillDetail = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // Home: Overall library Coming Soon hidden; Nursing Foundation hides Coming Soon, Medical-Surgical (draft only) keeps Coming Soon!
    composeTestRule.onAllNodesWithTag("clinical_skills_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("clinical_specialty_coming_soon_${ClinicalSpecialty.NURSING_FOUNDATION.id}")
      .assertCountEquals(0)
    composeTestRule.onNodeWithTag("clinical_skills_home_list")
      .performScrollToNode(hasTestTag("clinical_specialty_card_${ClinicalSpecialty.MEDICAL_SURGICAL.id}"))
    composeTestRule.onNodeWithTag("clinical_specialty_coming_soon_${ClinicalSpecialty.MEDICAL_SURGICAL.id}", useUnmergedTree = true)
      .assertIsDisplayed()

    // Inside Nursing Foundation: Sem 1 shows video (no Coming Soon); Sem 3 independently shows Coming Soon!
    composeTestRule.runOnUiThread {
      activeSpecialty.value = ClinicalSpecialty.NURSING_FOUNDATION.id
      screenMode.value = "SPECIALTY"
      viewModel.setClinicalSpecialtySemester(ClinicalSpecialty.NURSING_FOUNDATION.id, 1)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("clinical_specialty_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToNode(hasTestTag("clinical_skill_card_cs_nf_vital_s1"))
    composeTestRule.onNodeWithTag("clinical_skill_card_cs_nf_vital_s1").assertIsDisplayed()

    // Switching to another subsection (Sem 3 or different category) independently shows Coming Soon
    composeTestRule.runOnUiThread {
      viewModel.setClinicalSpecialtySemester(ClinicalSpecialty.NURSING_FOUNDATION.id, 3)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToNode(hasTestTag("clinical_specialty_coming_soon_banner"))
    composeTestRule.onNodeWithTag("clinical_specialty_coming_soon_banner").assertIsDisplayed()

    // Removing the final published video restores overall Clinical Skills Coming Soon
    composeTestRule.runOnUiThread {
      repo.applyCloudClinicalSkillVideos(emptyList())
      screenMode.value = "HOME"
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("clinical_skills_home_list")
      .performScrollToNode(hasTestTag("clinical_skills_library_empty_notice"))
    composeTestRule.onNodeWithTag("clinical_skills_coming_soon_banner", useUnmergedTree = true).assertIsDisplayed()
  }

  // ---------------------------------------------------------------------------
  // 7. Loading and Firestore Errors NEVER Incorrectly Show Coming Soon
  // ---------------------------------------------------------------------------

  @Test
  fun `Loading and Firestore error states never show Coming Soon banners across Research, Syllabus, PYQ, and Clinical Skills`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val activeScreen = mutableStateOf("RESEARCH")
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        when (activeScreen.value) {
          "RESEARCH" -> ResearchScreen(viewModel = viewModel)
          "SYLLABUS_NP" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.NP,
            viewModel = viewModel,
            onBackClick = {},
            onReadSyllabusPdf = {}
          )
          "SYLLABUS_MSC" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.MSC,
            viewModel = viewModel,
            onBackClick = {},
            onReadSyllabusPdf = {}
          )
          "PYQ" -> PreviousYearQuestionPapersScreen(
            viewModel = viewModel,
            onBackClick = {},
            onReadPdf = {}
          )
          "CLINICAL" -> ClinicalSpecialtyVideosScreen(
            specialtyId = ClinicalSpecialty.MEDICAL_SURGICAL.id,
            viewModel = viewModel,
            onBackClick = {},
            onOpenSkillDetail = {}
          )
        }
      }
    }

    // --- RESEARCH: Loading & Error never show Coming Soon ---
    composeTestRule.runOnUiThread { repo.markCloudResearchPapersLoading() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_loading_state").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("research_coming_soon_banner").assertCountEquals(0)

    composeTestRule.runOnUiThread { repo.markCloudResearchPapersError("Firestore unavailable") }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_error_state").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("research_coming_soon_banner").assertCountEquals(0)

    // Clean empty -> Coming Soon appears; draft/sample -> stays Coming Soon; published -> hides Coming Soon
    composeTestRule.runOnUiThread {
      repo.applyCloudResearchPapers(
        listOf(
          sampleResearchPaper("res_draft", status = ResearchPaperStatus.DRAFT),
          sampleResearchPaper("res_sample", status = ResearchPaperStatus.PUBLISHED, isSample = true)
        )
      )
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_coming_soon_banner").assertIsDisplayed()

    composeTestRule.runOnUiThread {
      repo.applyCloudResearchPapers(listOf(sampleResearchPaper("res_live", status = ResearchPaperStatus.PUBLISHED)))
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("research_coming_soon_banner").assertCountEquals(0)

    // --- SYLLABUS NP & M.Sc.: Loading & Error never show Coming Soon ---
    composeTestRule.runOnUiThread {
      activeScreen.value = "SYLLABUS_NP"
      repo.markCloudSyllabusLoading()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_np_loading_state").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("syllabus_np_coming_soon_banner").assertCountEquals(0)

    composeTestRule.runOnUiThread { repo.markCloudSyllabusError("Network timeout") }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_error_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("syllabus_np_coming_soon_banner").assertCountEquals(0)

    composeTestRule.runOnUiThread { activeScreen.value = "SYLLABUS_MSC" }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_error_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("syllabus_msc_coming_soon_banner").assertCountEquals(0)

    // --- PYQ: Loading & Error never show Coming Soon ---
    composeTestRule.runOnUiThread {
      activeScreen.value = "PYQ"
      repo.markCloudPreviousYearPapersLoading()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("pyq_screen_coming_soon_banner").assertCountEquals(0)

    composeTestRule.runOnUiThread { repo.markCloudPreviousYearPapersError("PERMISSION_DENIED") }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pyq_error_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("pyq_screen_coming_soon_banner").assertCountEquals(0)

    // --- CLINICAL SKILLS: Loading & Error never show Coming Soon ---
    composeTestRule.runOnUiThread {
      activeScreen.value = "CLINICAL"
      repo.markCloudClinicalSkillsLoading()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onAllNodesWithTag("clinical_specialty_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("clinical_specialty_empty_state").assertCountEquals(0)

    composeTestRule.runOnUiThread { repo.markCloudClinicalSkillsError("Firestore read failed") }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToNode(hasTestTag("clinical_skills_error_banner"))
    composeTestRule.onNodeWithTag("clinical_skills_error_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("clinical_specialty_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("clinical_specialty_empty_state").assertCountEquals(0)
  }

  // ---------------------------------------------------------------------------
  // 8. Student and Teacher Role Visibility Parity
  // ---------------------------------------------------------------------------

  @Test
  fun `Student and Teacher accounts both observe identical dynamic Coming Soon visibility and draft exclusion`() {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(
        sampleSyllabus("syl_np_draft_role", SyllabusProgrammeType.NP, status = SyllabusStatus.DRAFT)
      )
    )
    val viewModel = NursingViewModel(repo)

    val useDarkTheme = mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = useDarkTheme.value) {
        SyllabusProgrammeScreen(
          programme = SyllabusProgrammeType.NP,
          viewModel = viewModel,
          onBackClick = {},
          onReadSyllabusPdf = {}
        )
      }
    }

    // Verify for both Student (Light) and Teacher (Dark)
    listOf(
      Triple(TestFixtures.testStudent.email, "studentPass123", false),
      Triple(TestFixtures.testTeacher.email, "teacherPass123", true)
    ).forEach { (email, password, dark) ->
      composeTestRule.runOnUiThread {
        repo.applyCloudSyllabusEntries(
          listOf(sampleSyllabus("syl_np_draft_role", SyllabusProgrammeType.NP, status = SyllabusStatus.DRAFT))
        )
        assertTrue(viewModel.login(email, password).isSuccess)
        useDarkTheme.value = dark
      }
      composeTestRule.waitForIdle()

      // Draft excluded -> Coming Soon shown
      composeTestRule.onNodeWithTag("syllabus_np_coming_soon_banner").assertIsDisplayed()

      // Publish valid NP syllabus -> Coming Soon disappears for both Student and Teacher
      composeTestRule.runOnUiThread {
        repo.applyCloudSyllabusEntries(
          listOf(sampleSyllabus("syl_np_pub_role", SyllabusProgrammeType.NP, specialty = "Primary Care NP", status = SyllabusStatus.PUBLISHED))
        )
      }
      composeTestRule.waitForIdle()
      composeTestRule.onAllNodesWithTag("syllabus_np_coming_soon_banner").assertCountEquals(0)
      composeTestRule.onNodeWithTag("syllabus_entry_card_syl_np_pub_role").assertIsDisplayed()
    }
  }
}
