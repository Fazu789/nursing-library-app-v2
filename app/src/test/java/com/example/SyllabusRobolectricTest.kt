package com.example

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.NonDirectPdfResponseException
import com.example.data.NursingRepository
import com.example.data.PdfPageDocument
import com.example.data.ResearchPdfDownloadResult
import com.example.data.ResearchPdfHelper
import com.example.data.SyllabusInput
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.data.model.UserRole
import com.example.ui.MainTab
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.SearchFilterType
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.ClinicalStudyScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SubjectDetailScreen
import com.example.ui.screens.SyllabusMainScreen
import com.example.ui.screens.SyllabusPdfReaderScreen
import com.example.ui.screens.SyllabusProgrammeScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyllabusRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun createValidPdfFile(dir: File, fileName: String): File {
    val file = File(dir, fileName)
    val minimalPdf = """
      %PDF-1.4
      1 0 obj
      << /Type /Catalog /Pages 2 0 R >>
      endobj
      2 0 obj
      << /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>
      endobj
      3 0 obj
      << /Type /Page /Parent 2 0 R /MediaBox [0 0 300 420] >>
      endobj
      4 0 obj
      << /Type /Page /Parent 2 0 R /MediaBox [0 0 300 420] >>
      endobj
      trailer
      << /Root 1 0 R >>
      %%EOF
    """.trimIndent()
    FileOutputStream(file).use { out ->
      out.write(minimalPdf.toByteArray(Charsets.ISO_8859_1))
    }
    return file
  }

  @Test
  fun `home dashboard replaces Study Notes with Syllabus while preserving Nursing Books, Research, Clinical Skills, and Drug Guide`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    var openedSyllabusCount = 0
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
          onOpenBookRequests = {},
          onOpenSyllabus = { openedSyllabusCount += 1 }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Study Notes removed; Syllabus card and QuickPill present alongside preserved categories
    composeTestRule.onAllNodesWithText("Study Notes", substring = false).assertCountEquals(0)
    composeTestRule.onNodeWithText("Nursing Books").assertIsDisplayed()
    composeTestRule.onNodeWithText("Research Papers").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_explore_syllabus"))
    composeTestRule.onNodeWithTag("home_explore_syllabus").assertIsDisplayed()
    composeTestRule.onNodeWithText("Clinical Skills").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasText("Drug Guide"))
    composeTestRule.onNodeWithText("Drug Guide").assertIsDisplayed()

    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_explore_syllabus"))
    composeTestRule.onNodeWithTag("home_explore_syllabus").performClick()
    composeTestRule.waitForIdle()
    assertEquals(1, openedSyllabusCount)
  }

  @Test
  fun `clinical study screen removes Study Materials tab while keeping Procedures, Care Plans, Drug Directory, and Dosage Calculator`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ClinicalStudyScreen(
          viewModel = viewModel,
          onOpenProcedure = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    assertEquals("Clinical", MainTab.CLINICAL_STUDY.title)
    composeTestRule.onAllNodesWithText("Study Materials", substring = false).assertCountEquals(0)
    composeTestRule.onNodeWithText("Procedures (${repo.procedures.value.size})").assertIsDisplayed()
    composeTestRule.onNodeWithText("Care Plans (${repo.carePlans.value.size})").assertIsDisplayed()
    composeTestRule.onNodeWithText("Drug Directory (${repo.drugs.value.size})").assertIsDisplayed()
    composeTestRule.onNodeWithTag("open_dosage_calculator_button").assertIsDisplayed()
  }

  @Test
  fun `subject detail screen removes Study Notes tab and search filter uses Syllabus`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        SubjectDetailScreen(
          categoryId = repo.categories.value.first().id,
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

    composeTestRule.onAllNodesWithText("Study Notes", substring = false).assertCountEquals(0)
    assertFalse(SearchFilterType.values().any { it.name == "STUDY_NOTES" })
    assertTrue(SearchFilterType.values().any { it == SearchFilterType.SYLLABUS })
  }

  @Test
  fun `syllabus main screen renders exactly three programme categories in light and dark modes with zero dummy PDFs`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    // Initially zero dummy syllabus entries exist
    assertTrue(viewModel.syllabusEntries.value.isEmpty())

    val selectedProgrammes = mutableListOf<SyllabusProgrammeType>()
    val useDarkTheme = mutableStateOf(false)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = useDarkTheme.value) {
        SyllabusMainScreen(
          viewModel = viewModel,
          onBackClick = {},
          onSelectProgramme = { selectedProgrammes.add(it) }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("syllabus_card_BSC").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_card_MSC").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_NP"))
    composeTestRule.onNodeWithTag("syllabus_card_NP").assertIsDisplayed()
    composeTestRule.onNodeWithText("B.Sc. Nursing").assertIsDisplayed()
    composeTestRule.onNodeWithText("M.Sc. Nursing").assertIsDisplayed()
    composeTestRule.onNodeWithText("Nursing Practitioner (NP)").assertIsDisplayed()

    // Switch to Dark Mode and verify cards remain intact and clickable
    composeTestRule.runOnUiThread { useDarkTheme.value = true }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_BSC"))
    composeTestRule.onNodeWithTag("syllabus_card_BSC").performClick()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_MSC"))
    composeTestRule.onNodeWithTag("syllabus_card_MSC").performClick()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_NP"))
    composeTestRule.onNodeWithTag("syllabus_card_NP").performClick()
    composeTestRule.waitForIdle()

    assertEquals(
      listOf(SyllabusProgrammeType.BSC, SyllabusProgrammeType.MSC, SyllabusProgrammeType.NP),
      selectedProgrammes
    )
  }

  @Test
  fun `bsc shows all 8 semesters, msc groups by year and specialty, and np remains neutral without fake INC claims`() {
    val entries = listOf(
      SyllabusEntry(
        id = "syl_bsc_s8",
        programme = SyllabusProgrammeType.BSC,
        semester = 8,
        title = "Midwifery & Internship Curriculum",
        description = "Clinical rotation requirements",
        pdfUrl = "https://drive.google.com/uc?export=download&id=bsc8pdf",
        status = SyllabusStatus.PUBLISHED
      ),
      SyllabusEntry(
        id = "syl_bsc_draft_s1",
        programme = SyllabusProgrammeType.BSC,
        semester = 1,
        title = "Hidden Draft BSc Syllabus",
        status = SyllabusStatus.DRAFT
      ),
      SyllabusEntry(
        id = "syl_msc_y1",
        programme = SyllabusProgrammeType.MSC,
        academicYear = 1,
        specialty = "Medical-Surgical Nursing",
        title = "Advanced Concepts in Nursing Practice",
        status = SyllabusStatus.PUBLISHED
      ),
      SyllabusEntry(
        id = "syl_msc_y2",
        programme = SyllabusProgrammeType.MSC,
        academicYear = 2,
        specialty = "Community Health Nursing",
        title = "Epidemiology & Primary Healthcare Administration",
        status = SyllabusStatus.PUBLISHED
      )
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = entries
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    // 1. Check B.Sc. Nursing shows Semester 1 .. Semester 8 and hides DRAFT entry
    val programmeState = mutableStateOf(SyllabusProgrammeType.BSC)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        SyllabusProgrammeScreen(
          programme = programmeState.value,
          viewModel = viewModel,
          onBackClick = {},
          onReadSyllabusPdf = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onAllNodesWithText("Hidden Draft BSc Syllabus", substring = false).assertCountEquals(0)
    (1..8).forEach { sem ->
      composeTestRule.onNodeWithTag("syllabus_programme_list")
        .performScrollToNode(hasTestTag("syllabus_semester_$sem"))
      composeTestRule.onNodeWithTag("syllabus_semester_$sem").assertIsDisplayed()
    }
    composeTestRule.onNodeWithText("Midwifery & Internship Curriculum").assertIsDisplayed()

    // 2. Check M.Sc. Nursing displays First Year and Second Year organized by specialization
    composeTestRule.runOnUiThread { programmeState.value = SyllabusProgrammeType.MSC }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_year_1").assertIsDisplayed()
    composeTestRule.onNodeWithText("First Year").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_year_2"))
    composeTestRule.onNodeWithTag("syllabus_year_2").assertIsDisplayed()
    composeTestRule.onNodeWithText("Second Year").assertIsDisplayed()
    composeTestRule.onNodeWithText("Epidemiology & Primary Healthcare Administration").assertIsDisplayed()

    // 3. Check NP screen contains zero unverified INC-approved claims and renders Coming Soon banner
    composeTestRule.runOnUiThread { programmeState.value = SyllabusProgrammeType.NP }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_np_coming_soon_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_np_coming_soon_badge").assertIsDisplayed()
    composeTestRule.onAllNodesWithText("INC-approved", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("INC Approved", substring = true, ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `non-admin users cannot create edit publish or delete syllabus entries`() = runTest {
    val existing = SyllabusEntry(
      id = "syl_existing_pub",
      programme = SyllabusProgrammeType.BSC,
      semester = 2,
      title = "Existing B.Sc. Semester 2 Syllabus",
      status = SyllabusStatus.PUBLISHED
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(existing)
    )

    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }
    val teacher = repo.allUsers.value.first { it.role == UserRole.TEACHER }
    val sampleInput = SyllabusInput(
      programme = SyllabusProgrammeType.BSC,
      semester = 1,
      title = "Unauthorized Syllabus",
      status = SyllabusStatus.PUBLISHED
    )

    // Unauthenticated denied
    assertTrue(repo.saveSyllabusEntrySuspend(sampleInput).exceptionOrNull() is SecurityException)

    // Student denied
    assertTrue(repo.login(student.email, "studentPass123").isSuccess)
    assertTrue(repo.saveSyllabusEntrySuspend(sampleInput).exceptionOrNull() is SecurityException)
    assertTrue(repo.setSyllabusStatusSuspend(existing.id, SyllabusStatus.DRAFT).exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteSyllabusEntrySuspend(existing.id).exceptionOrNull() is SecurityException)

    // Teacher denied
    repo.logout()
    assertTrue(repo.login(teacher.email, "teacherPass123").isSuccess)
    assertTrue(repo.saveSyllabusEntrySuspend(sampleInput).exceptionOrNull() is SecurityException)
    assertTrue(repo.setSyllabusStatusSuspend(existing.id, SyllabusStatus.DRAFT).exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteSyllabusEntrySuspend(existing.id).exceptionOrNull() is SecurityException)
  }

  @Test
  fun `admin creates edits publishes unpublishes with confirmation and deletes syllabus entries via Admin Portal`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }
    composeTestRule.waitForIdle()

    // Open Syllabus tab in Admin Portal
    composeTestRule.onNodeWithTag("admin_tab_syllabus").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_add_syllabus_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_syllabus_list")
      .performScrollToNode(hasTestTag("admin_syllabus_empty_state"))
    composeTestRule.onNodeWithTag("admin_syllabus_empty_state").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_syllabus_list")
      .performScrollToNode(hasTestTag("admin_add_syllabus_btn"))

    // 1. Add Syllabus Dialog (NP track with Google Drive download URL, Draft)
    composeTestRule.onNodeWithTag("admin_add_syllabus_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_syllabus_dialog").assertIsDisplayed()

    // Switch to NP programme and enter required specialty + title + Google Drive download link
    composeTestRule.onNodeWithTag("admin_syllabus_prog_NP").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_syllabus_specialty_input")
      .performScrollTo()
      .performTextInput("Critical Care NP Track")
    composeTestRule.onNodeWithTag("admin_syllabus_term_input")
      .performScrollTo()
      .performTextInput("Year 1")
    composeTestRule.onNodeWithTag("admin_syllabus_title_input")
      .performScrollTo()
      .performTextInput("NP Critical Care Curriculum")
    composeTestRule.onNodeWithTag("admin_syllabus_description_input")
      .performScrollTo()
      .performTextInput("Core acute care modules and practicum hours")

    // Invalid http:// URL rejected inline
    composeTestRule.onNodeWithTag("admin_syllabus_pdf_url_input")
      .performScrollTo()
      .performTextInput("http://insecure.example.org/np.pdf")
    composeTestRule.onNodeWithTag("admin_save_syllabus_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_syllabus_dialog_error").assertIsDisplayed()

    // Replace with valid Google Drive direct download link
    composeTestRule.onNodeWithTag("admin_syllabus_pdf_url_input")
      .performScrollTo()
      .performTextReplacement("https://drive.google.com/uc?export=download&id=1AbCdEfGhIjK")
    composeTestRule.onNodeWithTag("admin_save_syllabus_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_syllabus_dialog").assertDoesNotExist()

    val saved = viewModel.syllabusEntries.value.firstOrNull { it.title == "NP Critical Care Curriculum" }
    assertNotNull(saved)
    assertEquals(SyllabusStatus.DRAFT, saved!!.status)
    assertEquals(SyllabusProgrammeType.NP, saved.programme)
    assertTrue(ResearchPdfHelper.isGoogleDriveDownloadUrl(saved.pdfUrl))

    // 2. Publish -> Confirm Unpublish -> Edit -> Delete
    composeTestRule.onNodeWithTag("admin_syllabus_list")
      .performScrollToNode(hasTestTag("admin_syllabus_footer_spacer"))
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_toggle_publish_syllabus_${saved.id}")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals(SyllabusStatus.PUBLISHED, viewModel.syllabusEntries.value.first { it.id == saved.id }.status)

    composeTestRule.onNodeWithTag("admin_syllabus_list")
      .performScrollToNode(hasTestTag("admin_syllabus_footer_spacer"))
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_toggle_publish_syllabus_${saved.id}")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_confirm_unpublish_syllabus_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_confirm_unpublish_syllabus_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(SyllabusStatus.DRAFT, viewModel.syllabusEntries.value.first { it.id == saved.id }.status)

    // Edit title
    composeTestRule.onNodeWithTag("admin_syllabus_list")
      .performScrollToNode(hasTestTag("admin_syllabus_footer_spacer"))
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_edit_syllabus_${saved.id}")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_syllabus_title_input")
      .performScrollTo()
      .performTextReplacement("NP Critical Care Revised Curriculum")
    composeTestRule.onNodeWithTag("admin_save_syllabus_btn").performClick()
    composeTestRule.waitForIdle()
    assertEquals(
      "NP Critical Care Revised Curriculum",
      viewModel.syllabusEntries.value.first { it.id == saved.id }.title
    )

    // Delete entry
    composeTestRule.onNodeWithTag("admin_syllabus_list")
      .performScrollToNode(hasTestTag("admin_syllabus_footer_spacer"))
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_delete_syllabus_${saved.id}")
      .assertIsDisplayed()
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_confirm_delete_syllabus_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_confirm_delete_syllabus_btn").performClick()
    composeTestRule.waitForIdle()
    assertTrue(viewModel.syllabusEntries.value.none { it.id == saved.id })
  }

  @Test
  fun `syllabus Read PDF navigates to in-app SyllabusPdfReader without launching ACTION_VIEW, while Download PDF and Open Externally work explicitly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val gdriveEntry = SyllabusEntry(
      id = "syl_gdrive_1",
      programme = SyllabusProgrammeType.BSC,
      semester = 1,
      title = "B.Sc. Semester 1 Nursing Foundation Syllabus",
      description = "Updated semester 1 modules",
      pdfUrl = "https://drive.google.com/uc?export=download&id=sampleGdrive123",
      status = SyllabusStatus.PUBLISHED
    )
    assertTrue(ResearchPdfHelper.isGoogleDriveDownloadUrl(gdriveEntry.pdfUrl))

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(gdriveEntry)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val appShadow = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    appShadow.clearNextStartedActivities()

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        SyllabusProgrammeScreen(
          programme = SyllabusProgrammeType.BSC,
          viewModel = viewModel,
          onBackClick = {},
          onReadSyllabusPdf = { entry ->
            viewModel.navigateTo(ScreenDestination.SyllabusPdfReader(entry.id))
          }
        )
      }
    }
    composeTestRule.waitForIdle()

    // 1. Clicking Read PDF navigates to SyllabusPdfReader and fires ZERO external Intents
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_read_pdf_${gdriveEntry.id}"))
    composeTestRule.onNodeWithTag("syllabus_read_pdf_${gdriveEntry.id}").performClick()
    composeTestRule.waitForIdle()

    assertEquals(
      ScreenDestination.SyllabusPdfReader(gdriveEntry.id),
      viewModel.currentDestination.value
    )
    assertNull(
      "Tapping Read PDF on Syllabus must NEVER launch an external ACTION_VIEW Intent",
      appShadow.nextStartedActivity
    )

    // 2. Test Download PDF via DownloadManager
    val dmShadow = shadowOf(context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
    val dlResult = ResearchPdfHelper.downloadSyllabusPdf(context, gdriveEntry)
    assertTrue(dlResult is ResearchPdfDownloadResult.Started)
    val started = dlResult as ResearchPdfDownloadResult.Started
    val dmRequest = dmShadow.getRequest(started.downloadId)
    assertNotNull(dmRequest)
    assertTrue(
      started.destinationDescription.contains(Environment.DIRECTORY_DOWNLOADS, ignoreCase = true) ||
        started.destinationDescription.contains("Downloads", ignoreCase = true)
    )

    // 3. Explicit Open Externally button DOES fire ACTION_VIEW Intent
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_open_external_${gdriveEntry.id}"))
    composeTestRule.onNodeWithTag("syllabus_open_external_${gdriveEntry.id}").performClick()
    composeTestRule.waitForIdle()
    val launchedIntent = appShadow.nextStartedActivity
    assertNotNull("Explicit Open Externally must launch ACTION_VIEW Intent", launchedIntent)
    assertEquals(Intent.ACTION_VIEW, launchedIntent.action)
    assertEquals(Uri.parse(gdriveEntry.pdfUrl), launchedIntent.data)
  }

  @Test
  fun `syllabus reader shows in-app error and Retry without auto-opening external viewer, then renders page on retry`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val samplePdf = createValidPdfFile(context.cacheDir, "bsc_sem1_syllabus.pdf")
    val gdriveEntry = SyllabusEntry(
      id = "syl_gdrive_reader",
      programme = SyllabusProgrammeType.BSC,
      semester = 1,
      title = "B.Sc. Semester 1 Nursing Foundation Syllabus",
      description = "Updated semester 1 modules",
      pdfUrl = "https://drive.google.com/uc?export=download&id=sampleGdriveReader",
      status = SyllabusStatus.PUBLISHED
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(gdriveEntry)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val appShadow = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    appShadow.clearNextStartedActivities()

    val fetchAttempt = AtomicInteger(0)
    val fakeDoc = object : PdfPageDocument {
      override val pageCount: Int = 2
      override fun renderPage(pageIndex: Int, zoomLevel: Float): Bitmap =
        Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
      override fun close() {}
    }

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        SyllabusPdfReaderScreen(
          syllabusId = gdriveEntry.id,
          viewModel = viewModel,
          onBackClick = {},
          pdfDocumentOpener = { Result.success(fakeDoc) },
          pdfFetcher = { _, _, _ ->
            if (fetchAttempt.incrementAndGet() == 1) {
              Result.failure(
                NonDirectPdfResponseException("The link returned HTML instead of a PDF file.")
              )
            } else {
              Result.success(samplePdf)
            }
          }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("syllabus_reader_error_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_reader_retry_btn").assertIsDisplayed()
    assertNull(
      "SyllabusPdfReaderScreen must never auto-open external viewer on fetch failure",
      appShadow.nextStartedActivity
    )

    // Tap Retry -> second fetch succeeds and renders in-app PdfRenderer surface
    composeTestRule.onNodeWithTag("syllabus_reader_retry_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000L) {
      composeTestRule.onAllNodesWithTag("syllabus_reader_viewport")
        .fetchSemanticsNodes()
        .isNotEmpty()
    }

    assertEquals(2, fetchAttempt.get())
    composeTestRule.onNodeWithTag("syllabus_reader_viewport").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_reader_page_surface").assertIsDisplayed()
    assertNull(appShadow.nextStartedActivity)
  }

  @Test
  fun `nursing practitioner syllabus shows Coming Soon banner in light and dark mode, hides unavailable content, disables actions, and preserves BSc and MSc`() {
    val entries = listOf(
      SyllabusEntry(
        id = "syl_bsc_live_1",
        programme = SyllabusProgrammeType.BSC,
        semester = 1,
        title = "B.Sc. Nursing Semester 1 Live Curriculum",
        pdfUrl = "https://drive.google.com/uc?export=download&id=bscLive1",
        status = SyllabusStatus.PUBLISHED
      ),
      SyllabusEntry(
        id = "syl_msc_live_1",
        programme = SyllabusProgrammeType.MSC,
        academicYear = 1,
        specialty = "Medical-Surgical Nursing",
        title = "M.Sc. Nursing Year 1 Live Curriculum",
        pdfUrl = "https://drive.google.com/uc?export=download&id=mscLive1",
        status = SyllabusStatus.PUBLISHED
      ),
      SyllabusEntry(
        id = "syl_np_unavailable_1",
        programme = SyllabusProgrammeType.NP,
        specialty = "Critical Care NP",
        termLabel = "Year 1",
        title = "NP Critical Care Draft Syllabus",
        description = "Draft NP syllabus must remain hidden behind Coming Soon until published",
        pdfUrl = "https://drive.google.com/uc?export=download&id=npHidden1",
        status = SyllabusStatus.DRAFT
      )
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = entries
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val useDarkTheme = mutableStateOf(false)
    val currentView = mutableStateOf("MAIN")
    val openedEntries = mutableListOf<String>()

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = useDarkTheme.value) {
        when (currentView.value) {
          "MAIN" -> SyllabusMainScreen(
            viewModel = viewModel,
            onBackClick = {},
            onSelectProgramme = { prog -> currentView.value = prog.name }
          )
          "NP" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.NP,
            viewModel = viewModel,
            onBackClick = { currentView.value = "MAIN" },
            onReadSyllabusPdf = { openedEntries.add(it.id) }
          )
          "BSC" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.BSC,
            viewModel = viewModel,
            onBackClick = { currentView.value = "MAIN" },
            onReadSyllabusPdf = { openedEntries.add(it.id) }
          )
          "MSC" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.MSC,
            viewModel = viewModel,
            onBackClick = { currentView.value = "MAIN" },
            onReadSyllabusPdf = { openedEntries.add(it.id) }
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // 1. SyllabusMainScreen keeps NP section visible with Coming Soon badge while B.Sc. and M.Sc. show published counts
    composeTestRule.onNodeWithTag("syllabus_card_BSC").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_card_MSC").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_NP"))
    composeTestRule.onNodeWithTag("syllabus_card_NP")
      .assertIsDisplayed()
      .assertTextContains("Coming Soon")
    composeTestRule.onNodeWithTag("syllabus_card_np_coming_soon_badge", useUnmergedTree = true)
      .assertIsDisplayed()

    // Tap NP card -> opens NP section with Coming Soon banner
    composeTestRule.onNodeWithTag("syllabus_card_NP").performClick()
    composeTestRule.waitForIdle()

    // 2. Verify Light & Dark Mode rendering, hidden unavailable NP content, and disabled actions
    listOf(false, true).forEach { isDark ->
      composeTestRule.runOnUiThread { useDarkTheme.value = isDark }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("syllabus_programme_list")
        .performScrollToNode(hasTestTag("syllabus_np_coming_soon_banner"))
      composeTestRule.onNodeWithTag("syllabus_np_coming_soon_banner").assertIsDisplayed()
      composeTestRule.onNodeWithTag("syllabus_np_coming_soon_image").assertIsDisplayed()
      composeTestRule.onNodeWithTag("syllabus_np_coming_soon_badge").assertIsDisplayed()
      composeTestRule.onNodeWithText("Coming Soon").assertIsDisplayed()

      // Draft / unpublished NP syllabus content is completely hidden
      composeTestRule.onAllNodesWithText("NP Critical Care Draft Syllabus", substring = true)
        .assertCountEquals(0)
      composeTestRule.onAllNodesWithTag("syllabus_entry_card_syl_np_unavailable_1")
        .assertCountEquals(0)
      composeTestRule.onAllNodesWithTag("syllabus_read_pdf_syl_np_unavailable_1")
        .assertCountEquals(0)
      composeTestRule.onAllNodesWithTag("syllabus_download_pdf_syl_np_unavailable_1")
        .assertCountEquals(0)
      composeTestRule.onAllNodesWithTag("syllabus_open_external_syl_np_unavailable_1")
        .assertCountEquals(0)

      // Open/Download buttons are explicitly disabled
      composeTestRule.onNodeWithTag("syllabus_programme_list")
        .performScrollToNode(hasTestTag("syllabus_np_unavailable_actions_card"))
      composeTestRule.onNodeWithTag("syllabus_np_open_disabled")
        .assertIsDisplayed()
        .assertIsNotEnabled()
      composeTestRule.onNodeWithTag("syllabus_np_download_disabled")
        .assertIsDisplayed()
        .assertIsNotEnabled()
    }
    assertTrue("No NP syllabus PDF should be opened", openedEntries.isEmpty())

    // 3. Verify B.Sc. Nursing syllabus remains completely unaffected and interactive
    composeTestRule.runOnUiThread {
      useDarkTheme.value = false
      currentView.value = "BSC"
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_read_pdf_syl_bsc_live_1"))
    composeTestRule.onNodeWithTag("syllabus_read_pdf_syl_bsc_live_1")
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals(listOf("syl_bsc_live_1"), openedEntries)

    // 4. Verify M.Sc. Nursing syllabus remains completely unaffected and interactive
    composeTestRule.runOnUiThread { currentView.value = "MSC" }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_read_pdf_syl_msc_live_1"))
    composeTestRule.onNodeWithTag("syllabus_read_pdf_syl_msc_live_1")
      .assertIsDisplayed()
      .assertIsEnabled()
  }

  @Test
  fun `direct navigation to SyllabusPdfReaderScreen for an unpublished NP syllabus entry blocks fetch and shows Coming Soon unavailable state`() {
    val npEntry = SyllabusEntry(
      id = "syl_np_direct_1",
      programme = SyllabusProgrammeType.NP,
      specialty = "Emergency NP",
      title = "NP Emergency Curriculum",
      pdfUrl = "https://drive.google.com/uc?export=download&id=npDirect1",
      status = SyllabusStatus.DRAFT
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(npEntry)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val fetchCalls = AtomicInteger(0)
    var backClicks = 0

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = true) {
        SyllabusPdfReaderScreen(
          syllabusId = npEntry.id,
          viewModel = viewModel,
          onBackClick = { backClicks += 1 },
          pdfFetcher = { _, _, _ ->
            fetchCalls.incrementAndGet()
            Result.failure(IllegalStateException("Should not fetch unpublished NP syllabus PDF"))
          }
        )
      }
    }
    composeTestRule.waitForIdle()

    assertEquals("Direct unpublished NP syllabus reader must never fetch PDF", 0, fetchCalls.get())
    composeTestRule.onNodeWithTag("syllabus_reader_pdf_unavailable").assertIsDisplayed()
    composeTestRule.onNodeWithText("Coming Soon").assertIsDisplayed()
    composeTestRule.onNodeWithText("Return to Syllabus").performClick()
    composeTestRule.waitForIdle()
    assertEquals(1, backClicks)
  }

  @Test
  fun `msc and np coming soon banners appear only inside their respective syllabus sections and not on main syllabus screen`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val currentView = mutableStateOf("MAIN")

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        when (currentView.value) {
          "MAIN" -> SyllabusMainScreen(
            viewModel = viewModel,
            onBackClick = {},
            onSelectProgramme = { prog -> currentView.value = prog.name }
          )
          "MSC" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.MSC,
            viewModel = viewModel,
            onBackClick = { currentView.value = "MAIN" },
            onReadSyllabusPdf = {}
          )
          "NP" -> SyllabusProgrammeScreen(
            programme = SyllabusProgrammeType.NP,
            viewModel = viewModel,
            onBackClick = { currentView.value = "MAIN" },
            onReadSyllabusPdf = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // Main Syllabus screen shows navigation cards only — zero M.Sc. or NP promotional banners
    composeTestRule.onNodeWithTag("syllabus_card_MSC").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_NP"))
    composeTestRule.onNodeWithTag("syllabus_card_NP").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("syllabus_main_msc_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("syllabus_main_np_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("syllabus_msc_coming_soon_banner").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("syllabus_np_coming_soon_banner").assertCountEquals(0)

    // Opening M.Sc. Nursing section shows only the M.Sc. Nursing banner
    composeTestRule.onNodeWithTag("syllabus_card_MSC").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_msc_coming_soon_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("syllabus_np_coming_soon_banner").assertCountEquals(0)

    // Returning to Main and opening Nursing Practitioner section shows only the NP banner
    composeTestRule.onNodeWithTag("syllabus_programme_back_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_NP"))
    composeTestRule.onNodeWithTag("syllabus_card_NP").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_np_coming_soon_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("syllabus_msc_coming_soon_banner").assertCountEquals(0)
  }
}
