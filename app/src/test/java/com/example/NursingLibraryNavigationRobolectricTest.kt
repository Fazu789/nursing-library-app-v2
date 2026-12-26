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
import com.example.data.ClinicalSpecialty
import com.example.data.GoogleDriveLinkHelper
import com.example.data.GoogleDriveVideoHelper
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.PyqCatalog
import com.example.data.VideoVerificationStatus
import com.example.data.model.ClinicalSkillStatus
import com.example.data.model.ClinicalSkillVideo
import com.example.data.model.PreviousYearPaper
import com.example.data.model.PreviousYearPaperStatus
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.ui.MainTab
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.SearchFilterType
import com.example.ui.screens.ClinicalSkillDetailScreen
import com.example.ui.screens.ClinicalSkillsHomeScreen
import com.example.ui.screens.ClinicalSpecialtyVideosScreen
import com.example.ui.screens.GlobalSearchScreen
import com.example.ui.screens.PreviousYearQuestionPapersScreen
import com.example.ui.screens.ResearchScreen
import com.example.ui.screens.SyllabusMainScreen
import com.example.ui.screens.SyllabusProgrammeScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class NursingLibraryNavigationRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val sampleUniversity = PyqCatalog.universities.first()
  private val sampleSem3Subject = PyqCatalog.subjectsForSemester(3).first()

  private fun createSeededViewModel(): NursingViewModel {
    val pyqPapers = (1..8).map { idx ->
      val padded = idx.toString().padStart(2, '0')
      val driveId = "1PyqNavTestDriveId0000$padded"
      PreviousYearPaper(
        id = "pyq_sem3_$padded",
        universityId = sampleUniversity.id,
        universityName = sampleUniversity.name,
        semester = 3,
        subjectId = sampleSem3Subject.id,
        subjectName = sampleSem3Subject.name,
        examYear = 2017 + idx,
        title = "${sampleSem3Subject.name} Exam Paper ${2017 + idx}",
        sourceType = BookSourceType.GOOGLE_DRIVE,
        sourceUrl = GoogleDriveLinkHelper.buildNormalizedShareUrl(driveId),
        pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl(driveId),
        driveFileId = driveId,
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
        status = PreviousYearPaperStatus.PUBLISHED
      )
    }

    val syllabusEntries = listOf(
      SyllabusEntry(
        id = "syl_msc_medsurg_1",
        programme = SyllabusProgrammeType.MSC,
        academicYear = 1,
        specialty = "Medical-Surgical Nursing",
        title = "M.Sc. Medical-Surgical Nursing Year 1 Syllabus",
        description = "INC M.Sc. Medical-Surgical Nursing curriculum.",
        pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1SylMscMedSurg00000001"),
        sourceType = BookSourceType.GOOGLE_DRIVE,
        driveFileId = "1SylMscMedSurg00000001",
        status = SyllabusStatus.PUBLISHED,
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED
      ),
      SyllabusEntry(
        id = "syl_msc_psych_1",
        programme = SyllabusProgrammeType.MSC,
        academicYear = 1,
        specialty = "Psychiatric / Mental Health Nursing",
        title = "M.Sc. Psychiatric Nursing Core Syllabus",
        description = "Mental health and psychiatric nursing M.Sc. syllabus.",
        pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1SylMscPsych0000000001"),
        sourceType = BookSourceType.GOOGLE_DRIVE,
        driveFileId = "1SylMscPsych0000000001",
        status = SyllabusStatus.PUBLISHED,
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED
      )
    )

    val researchPapers = listOf(
      ResearchPaper(
        id = "rp_sepsis_01",
        title = "Early Sepsis Bundle Nursing Outcomes",
        authors = "Dr. Meera Sharma et al.",
        publicationYear = 2024,
        researchType = ResearchType.SYSTEMATIC_REVIEW,
        subject = "Medical-Surgical Nursing",
        journal = "Indian Journal of Nursing Studies",
        abstractText = "Systematic review of nurse-led early sepsis triage protocols.",
        pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1ResearchSepsis0000001"),
        sourceType = BookSourceType.GOOGLE_DRIVE,
        driveFileId = "1ResearchSepsis0000001",
        status = ResearchPaperStatus.PUBLISHED,
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED
      ),
      ResearchPaper(
        id = "rp_maternal_02",
        title = "Antenatal Anemia Prevention Trial",
        authors = "Prof. Anita Verma",
        publicationYear = 2023,
        researchType = ResearchType.ORIGINAL_STUDY,
        subject = "Community Health Nursing",
        journal = "Journal of Community Health Nursing",
        abstractText = "Randomized trial evaluating iron supplementation counseling.",
        pdfUrl = GoogleDriveLinkHelper.buildDirectDownloadUrl("1ResearchMaternal00002"),
        sourceType = BookSourceType.GOOGLE_DRIVE,
        driveFileId = "1ResearchMaternal00002",
        status = ResearchPaperStatus.PUBLISHED,
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED
      )
    )

    val clinicalVideos = listOf(
      ClinicalSkillVideo(
        id = "skill_comm_01",
        title = "Cold Chain Vaccine Carrier Preparation",
        specialty = ClinicalSpecialty.COMMUNITY_HEALTH.id,
        procedureCategory = "Immunization & Cold Chain",
        procedureName = "Cold Chain Packing",
        description = "Step-by-step demonstration of conditioning ice packs for immunization clinics.",
        learningObjectives = listOf("Condition ice packs safely", "Verify VVM stage"),
        precautions = "Never place freeze-sensitive vaccines directly against unconditioned ice packs.",
        semesters = listOf(5, 7),
        sourceType = GoogleDriveVideoHelper.SOURCE_TYPE_GOOGLE_DRIVE,
        sourceUrl = GoogleDriveVideoHelper.buildNormalizedShareUrl("1SkillCommVideo0000001"),
        driveFileId = "1SkillCommVideo0000001",
        verificationStatus = VideoVerificationStatus.ACCESSIBLE,
        status = ClinicalSkillStatus.PUBLISHED
      )
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPreviousYearPapers = pyqPapers,
      initialSyllabusEntries = syllabusEntries,
      initialResearchPapers = researchPapers,
      initialClinicalSkillVideos = clinicalVideos
    )
    val loginRes = repo.login(TestFixtures.testStudent.email, "student123", remember = true)
    assertTrue("Student login should succeed", loginRes.isSuccess)
    return NursingViewModel(repo)
  }

  /**
   * Mirrors MainActivity's `when (destination)` composition swap and `BackHandler` wiring
   * so originating screens genuinely leave and re-enter composition on push/pop.
   */
  @Composable
  private fun NavigationTestHost(viewModel: NursingViewModel) {
    val destination by viewModel.currentDestination.collectAsState()
    val currentTab by viewModel.currentTab.collectAsState()

    BackHandler(enabled = destination !is ScreenDestination.Main) {
      viewModel.navigateBack()
    }

    Box(modifier = Modifier.fillMaxSize()) {
      when (val dest = destination) {
        is ScreenDestination.Main -> {
          when (currentTab) {
            MainTab.RESEARCH -> ResearchScreen(
              viewModel = viewModel,
              onReadPaperPdf = { paper ->
                viewModel.navigateTo(ScreenDestination.ResearchPdfReader(paper.id))
              }
            )
            MainTab.CLINICAL_STUDY -> ClinicalSkillsHomeScreen(
              viewModel = viewModel,
              onSelectSpecialty = { spec ->
                viewModel.navigateTo(ScreenDestination.ClinicalSkillsSpecialty(spec.id))
              },
              onOpenSkillDetail = { skillId ->
                viewModel.navigateTo(ScreenDestination.ClinicalSkillDetail(skillId))
              }
            )
            else -> Box(modifier = Modifier.fillMaxSize().testTag("root_tab_${currentTab.name}"))
          }
        }

        is ScreenDestination.PreviousYearQuestionPapers -> {
          PreviousYearQuestionPapersScreen(
            initialUniversityId = dest.initialUniversityId,
            viewModel = viewModel,
            onBackClick = { viewModel.navigateBack() },
            onReadPdf = { bookId -> viewModel.navigateTo(ScreenDestination.PdfReader(bookId)) }
          )
        }

        is ScreenDestination.Syllabus -> {
          SyllabusMainScreen(
            viewModel = viewModel,
            onBackClick = { viewModel.navigateBack() },
            onSelectProgramme = { prog ->
              viewModel.navigateTo(ScreenDestination.SyllabusProgramme(prog))
            }
          )
        }

        is ScreenDestination.SyllabusProgramme -> {
          SyllabusProgrammeScreen(
            programme = dest.programme,
            viewModel = viewModel,
            onBackClick = { viewModel.navigateBack() },
            onReadSyllabusPdf = { entry ->
              viewModel.navigateTo(ScreenDestination.SyllabusPdfReader(entry.id))
            }
          )
        }

        is ScreenDestination.ClinicalSkillsSpecialty -> {
          ClinicalSpecialtyVideosScreen(
            specialtyId = dest.specialtyId,
            viewModel = viewModel,
            onBackClick = { viewModel.navigateBack() },
            onOpenSkillDetail = { skillId ->
              viewModel.navigateTo(ScreenDestination.ClinicalSkillDetail(skillId))
            }
          )
        }

        is ScreenDestination.ClinicalSkillDetail -> {
          ClinicalSkillDetailScreen(
            skillId = dest.skillId,
            viewModel = viewModel,
            onBackClick = { viewModel.navigateBack() },
            onWatchVideo = { skillId ->
              viewModel.navigateTo(ScreenDestination.ClinicalSkillVideoPlayer(skillId))
            }
          )
        }

        is ScreenDestination.GlobalSearch -> {
          GlobalSearchScreen(
            viewModel = viewModel,
            onBackClick = { viewModel.navigateBack() },
            onNavigateToDestination = { target -> viewModel.navigateTo(target) }
          )
        }

        is ScreenDestination.PdfReader -> MockReaderScreen(
          tag = "mock_book_pdf_reader_${dest.bookId}",
          onBack = { viewModel.navigateBack() }
        )

        is ScreenDestination.ResearchPdfReader -> MockReaderScreen(
          tag = "mock_research_pdf_reader_${dest.paperId}",
          onBack = { viewModel.navigateBack() }
        )

        is ScreenDestination.SyllabusPdfReader -> MockReaderScreen(
          tag = "mock_syllabus_pdf_reader_${dest.syllabusId}",
          onBack = { viewModel.navigateBack() }
        )

        is ScreenDestination.ClinicalSkillVideoPlayer -> MockReaderScreen(
          tag = "mock_clinical_video_player_${dest.skillId}",
          onBack = { viewModel.navigateBack() }
        )

        else -> Unit
      }
    }
  }

  @Composable
  private fun MockReaderScreen(tag: String, onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().testTag(tag)) {
      Button(
        onClick = onBack,
        modifier = Modifier.testTag("mock_reader_toolbar_back")
      ) {
        Text("Back")
      }
    }
  }

  @Test
  fun `PYQ nested navigation preserves university semester subject and scroll across PDF Back and steps back cleanly`() {
    val viewModel = createSeededViewModel()

    composeTestRule.setContent {
      MyApplicationTheme {
        NavigationTestHost(viewModel)
      }
    }

    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.PreviousYearQuestionPapers(sampleUniversity.id))
    }
    composeTestRule.waitForIdle()

    // Select Semester 3 -> Subject -> scroll papers list -> open PDF
    composeTestRule.onNodeWithTag("pyq_semester_list")
      .performScrollToNode(hasTestTag("pyq_semester_card_3"))
    composeTestRule.onNodeWithTag("pyq_semester_card_3").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pyq_subject_list")
      .performScrollToNode(hasTestTag("pyq_subject_card_${sampleSem3Subject.id}"))
    composeTestRule.onNodeWithTag("pyq_subject_card_${sampleSem3Subject.id}").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pyq_papers_list").performScrollToIndex(3)
    composeTestRule.waitForIdle()
    val savedScrollBeforePdf = viewModel.pyqNavigationState.value
      .papersScrollFor(sampleUniversity.id, 3, sampleSem3Subject.id).firstVisibleItemIndex
    assertTrue("Expected scrolled papers index > 0, was $savedScrollBeforePdf", savedScrollBeforePdf > 0)

    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.PdfReader("pyq_sem3_04"))
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("mock_book_pdf_reader_pyq_sem3_04").assertExists()

    // Toolbar Back from PDF -> restores exact university, semester 3, subject, and scroll position
    composeTestRule.onNodeWithTag("mock_reader_toolbar_back").performClick()
    composeTestRule.waitForIdle()

    assertEquals(sampleUniversity.id, viewModel.pyqNavigationState.value.selectedUniversityId)
    assertEquals(3, viewModel.pyqNavigationState.value.selectedSemester)
    assertEquals(sampleSem3Subject.id, viewModel.pyqNavigationState.value.selectedSubjectId)
    assertEquals(
      savedScrollBeforePdf,
      viewModel.pyqNavigationState.value.papersScrollFor(sampleUniversity.id, 3, sampleSem3Subject.id).firstVisibleItemIndex
    )

    // Repeated toolbar Back steps cleanly: Subject -> Semester -> University -> Main
    composeTestRule.onNodeWithTag("pyq_back_btn").performClick()
    composeTestRule.waitForIdle()
    assertNull(viewModel.pyqNavigationState.value.selectedSubjectId)
    assertEquals(3, viewModel.pyqNavigationState.value.selectedSemester)

    composeTestRule.onNodeWithTag("pyq_back_btn").performClick()
    composeTestRule.waitForIdle()
    assertNull(viewModel.pyqNavigationState.value.selectedSemester)
    assertEquals(sampleUniversity.id, viewModel.pyqNavigationState.value.selectedUniversityId)

    composeTestRule.onNodeWithTag("pyq_back_btn").performClick()
    composeTestRule.waitForIdle()
    assertNull(viewModel.pyqNavigationState.value.selectedUniversityId)
    composeTestRule.onNodeWithTag("pyq_university_list").assertExists()

    // Final Back exits PYQ back to Main without bouncing back into initialUniversityId
    composeTestRule.onNodeWithTag("pyq_back_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
  }

  @Test
  fun `Syllabus MSc specialty selection survives SyllabusPdfReader toolbar Back and system Back`() {
    val viewModel = createSeededViewModel()

    composeTestRule.setContent {
      MyApplicationTheme {
        NavigationTestHost(viewModel)
      }
    }

    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.Syllabus)
      viewModel.navigateTo(ScreenDestination.SyllabusProgramme(SyllabusProgrammeType.MSC))
    }
    composeTestRule.waitForIdle()

    // Select Medical-Surgical Nursing specialty chip (index 1 in MSC_RECOGNIZED_SPECIALTIES)
    composeTestRule.onNodeWithTag("syllabus_msc_spec_1").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(
      "Medical-Surgical Nursing",
      viewModel.syllabusNavigationState.value.selectedSpecialtyFor(SyllabusProgrammeType.MSC)
    )

    // Open syllabus PDF -> toolbar Back -> verify M.Sc. specialty preserved
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.SyllabusPdfReader("syl_msc_medsurg_1"))
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("mock_syllabus_pdf_reader_syl_msc_medsurg_1").assertExists()

    composeTestRule.onNodeWithTag("mock_reader_toolbar_back").performClick()
    composeTestRule.waitForIdle()

    assertEquals(
      ScreenDestination.SyllabusProgramme(SyllabusProgrammeType.MSC),
      viewModel.currentDestination.value
    )
    assertEquals(
      "Medical-Surgical Nursing",
      viewModel.syllabusNavigationState.value.selectedSpecialtyFor(SyllabusProgrammeType.MSC)
    )

    // Re-open PDF -> system Back -> still on M.Sc. Medical-Surgical Nursing -> Back to Syllabus -> Back to Main
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.SyllabusPdfReader("syl_msc_medsurg_1"))
    }
    composeTestRule.waitForIdle()

    composeTestRule.runOnIdle {
      assertTrue(viewModel.navigateBack())
    }
    composeTestRule.waitForIdle()
    assertEquals(
      "Medical-Surgical Nursing",
      viewModel.syllabusNavigationState.value.selectedSpecialtyFor(SyllabusProgrammeType.MSC)
    )

    composeTestRule.onNodeWithTag("syllabus_programme_back_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Syllabus, viewModel.currentDestination.value)

    composeTestRule.runOnIdle {
      assertTrue(viewModel.navigateBack())
    }
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
  }

  @Test
  fun `Research PDF Back restores originating Research Paper Detail dialog and preserves filters`() {
    val viewModel = createSeededViewModel()
    viewModel.selectTab(MainTab.RESEARCH)

    composeTestRule.setContent {
      MyApplicationTheme {
        NavigationTestHost(viewModel)
      }
    }

    // Apply research filter and open detail dialog
    composeTestRule.runOnIdle {
      viewModel.setResearchSelectedType(ResearchType.SYSTEMATIC_REVIEW)
      viewModel.setResearchSelectedYear(2024)
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("research_card_rp_sepsis_01").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("research_paper_detail_dialog").assertExists()

    // Launch PDF from inside the Detail dialog
    composeTestRule.onNodeWithTag("research_detail_read_pdf_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.ResearchPdfReader("rp_sepsis_01"), viewModel.currentDestination.value)
    composeTestRule.onNodeWithTag("mock_research_pdf_reader_rp_sepsis_01").assertExists()

    // Toolbar Back from Research PDF -> restores ResearchPaperDetailDialog AND filters
    composeTestRule.onNodeWithTag("mock_reader_toolbar_back").performClick()
    composeTestRule.waitForIdle()

    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertEquals(MainTab.RESEARCH, viewModel.currentTab.value)
    assertEquals(ResearchType.SYSTEMATIC_REVIEW, viewModel.researchNavigationState.value.selectedType)
    assertEquals(2024, viewModel.researchNavigationState.value.selectedYear)
    assertEquals("rp_sepsis_01", viewModel.researchNavigationState.value.activeDetailPaperId)
    composeTestRule.onNodeWithTag("research_paper_detail_dialog").assertExists()

    // Dismiss dialog -> stays on filtered ResearchScreen
    composeTestRule.onNodeWithTag("research_detail_top_close_btn").performClick()
    composeTestRule.waitForIdle()
    assertNull(viewModel.researchNavigationState.value.activeDetailPaperId)
    composeTestRule.onNodeWithTag("research_paper_detail_dialog").assertDoesNotExist()
    composeTestRule.onNodeWithTag("research_card_rp_sepsis_01").assertExists()

    // Direct Read In-App from list card -> Back returns to list WITHOUT opening Detail dialog
    composeTestRule.onNodeWithTag("research_card_read_pdf_rp_sepsis_01").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.ResearchPdfReader("rp_sepsis_01"), viewModel.currentDestination.value)

    composeTestRule.runOnIdle {
      assertTrue(viewModel.navigateBack())
    }
    composeTestRule.waitForIdle()
    assertNull(viewModel.researchNavigationState.value.activeDetailPaperId)
    composeTestRule.onNodeWithTag("research_paper_detail_dialog").assertDoesNotExist()
  }

  @Test
  fun `Clinical Skills nested navigation preserves specialty filters across detail and video player Back`() {
    val viewModel = createSeededViewModel()
    viewModel.selectTab(MainTab.CLINICAL_STUDY)

    composeTestRule.setContent {
      MyApplicationTheme {
        NavigationTestHost(viewModel)
      }
    }

    // Open Community Health specialty
    composeTestRule.onNodeWithTag("clinical_skills_home_list")
      .performScrollToNode(hasTestTag("clinical_specialty_card_${ClinicalSpecialty.COMMUNITY_HEALTH.id}"))
    composeTestRule.onNodeWithTag("clinical_specialty_card_${ClinicalSpecialty.COMMUNITY_HEALTH.id}").performClick()
    composeTestRule.waitForIdle()

    // Select Semester 5 and Procedure Category filter
    composeTestRule.runOnIdle {
      viewModel.setClinicalSpecialtySemester(ClinicalSpecialty.COMMUNITY_HEALTH.id, 5)
      viewModel.setClinicalSpecialtyCategory(ClinicalSpecialty.COMMUNITY_HEALTH.id, "Immunization & Cold Chain")
    }
    composeTestRule.waitForIdle()

    // Drill into Skill Detail -> Video Player
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToNode(hasTestTag("clinical_skill_card_skill_comm_01"))
    composeTestRule.onNodeWithTag("clinical_skill_card_skill_comm_01").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.ClinicalSkillDetail("skill_comm_01"), viewModel.currentDestination.value)

    composeTestRule.onNodeWithTag("clinical_watch_video_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.ClinicalSkillVideoPlayer("skill_comm_01"), viewModel.currentDestination.value)

    // Back #1 (toolbar Back from Player) -> ClinicalSkillDetail
    composeTestRule.onNodeWithTag("mock_reader_toolbar_back").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.ClinicalSkillDetail("skill_comm_01"), viewModel.currentDestination.value)

    // Back #2 (toolbar Back from Detail) -> ClinicalSpecialtyVideosScreen with preserved Semester 5 & category
    composeTestRule.onNodeWithTag("clinical_detail_back_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals(
      ScreenDestination.ClinicalSkillsSpecialty(ClinicalSpecialty.COMMUNITY_HEALTH.id),
      viewModel.currentDestination.value
    )
    val restoredSpecialtyState = viewModel.clinicalSkillsNavigationState.value
      .specialtyStateFor(ClinicalSpecialty.COMMUNITY_HEALTH.id)
    assertEquals(5, restoredSpecialtyState.selectedSemester)
    assertEquals("Immunization & Cold Chain", restoredSpecialtyState.selectedCategory)

    // Back #3 (toolbar Back from Specialty) -> ClinicalSkillsHomeScreen (MainTab.CLINICAL_STUDY)
    composeTestRule.onNodeWithTag("clinical_specialty_back_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertEquals(MainTab.CLINICAL_STUDY, viewModel.currentTab.value)
  }

  @Test
  fun `Global Search navigates Research PDF and preselects MSc Syllabus specialty while preventing duplicates`() {
    val viewModel = createSeededViewModel()

    composeTestRule.setContent {
      MyApplicationTheme {
        NavigationTestHost(viewModel)
      }
    }

    // Open GlobalSearch and verify duplicate navigateTo does not duplicate stack entries
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.GlobalSearch)
      viewModel.navigateTo(ScreenDestination.GlobalSearch)
    }
    composeTestRule.waitForIdle()
    assertEquals(1, viewModel.navigationStack.value.size)

    // 1. Search Research Paper -> opens ResearchPdfReader (not Main) -> Back returns to GlobalSearch
    composeTestRule.runOnIdle {
      viewModel.setSearchFilter(SearchFilterType.RESEARCH)
      viewModel.setSearchQuery("Sepsis")
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("search_result_rp_sepsis_01").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.ResearchPdfReader("rp_sepsis_01"), viewModel.currentDestination.value)

    // Verify duplicate PDF navigateTo is ignored
    composeTestRule.runOnIdle {
      viewModel.navigateTo(ScreenDestination.ResearchPdfReader("rp_sepsis_01"))
    }
    assertEquals(2, viewModel.navigationStack.value.size)

    composeTestRule.onNodeWithTag("mock_reader_toolbar_back").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.GlobalSearch, viewModel.currentDestination.value)
    assertEquals("Sepsis", viewModel.searchQuery.value)
    assertEquals(SearchFilterType.RESEARCH, viewModel.searchFilter.value)

    // 2. Search M.Sc. Syllabus -> opens SyllabusProgramme(MSC) with Psychiatric specialty preselected
    composeTestRule.runOnIdle {
      viewModel.setSearchFilter(SearchFilterType.SYLLABUS)
      viewModel.setSearchQuery("Psychiatric")
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("search_result_syl_msc_psych_1").performClick()
    composeTestRule.waitForIdle()
    assertEquals(
      ScreenDestination.SyllabusProgramme(SyllabusProgrammeType.MSC, "Psychiatric / Mental Health Nursing"),
      viewModel.currentDestination.value
    )
    assertEquals(
      "Psychiatric / Mental Health Nursing",
      viewModel.syllabusNavigationState.value.selectedSpecialtyFor(SyllabusProgrammeType.MSC)
    )
    composeTestRule.onNodeWithText("M.Sc. Psychiatric Nursing Core Syllabus").assertExists()

    // Back from SyllabusProgramme returns to GlobalSearch with query & filter preserved
    composeTestRule.onNodeWithTag("syllabus_programme_back_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.GlobalSearch, viewModel.currentDestination.value)
    assertEquals("Psychiatric", viewModel.searchQuery.value)
    assertEquals(SearchFilterType.SYLLABUS, viewModel.searchFilter.value)

    // Back from GlobalSearch returns to Main; repeated Back on empty stack returns false cleanly
    composeTestRule.onNodeWithTag("search_screen_back_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertFalse(viewModel.navigateBack())
  }
}
