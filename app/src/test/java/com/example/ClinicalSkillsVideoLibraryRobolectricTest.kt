package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.ClinicalSkillsCatalog
import com.example.data.ClinicalSpecialty
import com.example.data.DriveVideoAccessibilityResult
import com.example.data.GoogleDriveVideoHelper
import com.example.data.NursingRepository
import com.example.data.VideoVerificationStatus
import com.example.data.model.ClinicalSkillStatus
import com.example.data.model.ClinicalSkillVideo
import com.example.data.model.ClinicalSkillVideoInput
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminClinicalSkillsSection
import com.example.ui.screens.ClinicalSkillDetailScreen
import com.example.ui.screens.ClinicalSkillsHomeScreen
import com.example.ui.screens.ClinicalSpecialtyVideosScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClinicalSkillsVideoLibraryRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val validFileId = "1ClinicalVideoFileId_987654321"
  private val validShareUrl = "https://drive.google.com/file/d/$validFileId/view?usp=sharing"

  private fun makeSampleVideo(
    id: String,
    specialty: ClinicalSpecialty = ClinicalSpecialty.MEDICAL_SURGICAL,
    status: ClinicalSkillStatus = ClinicalSkillStatus.PUBLISHED,
    semesters: List<Int> = listOf(3, 4),
    category: String = "IV Therapy & Venipuncture",
    title: String = "Peripheral IV Cannulation Technique"
  ): ClinicalSkillVideo = ClinicalSkillVideo(
    id = id,
    title = title,
    specialty = specialty.id,
    procedureCategory = category,
    procedureName = "Peripheral IV Cannulation",
    description = "Step-by-step aseptic peripheral intravenous cannulation technique for adult medical-surgical patients.",
    learningObjectives = listOf(
      "Select an appropriate peripheral vein",
      "Maintain strict surgical asepsis throughout insertion"
    ),
    precautions = "Verify patient allergies and avoid extremities with arteriovenous fistulas or lymphedema.",
    semesters = semesters,
    sourceType = GoogleDriveVideoHelper.SOURCE_TYPE_GOOGLE_DRIVE,
    sourceUrl = validShareUrl,
    driveFileId = validFileId,
    verificationStatus = VideoVerificationStatus.ACCESSIBLE,
    status = status,
    createdBy = TestFixtures.testAdmin.id,
    createdAtMillis = 1_700_000_000_000L,
    updatedAtMillis = 1_700_000_100_000L
  )

  @Test
  fun `six required specialties are configured and repository starts with zero dummy clinical videos`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    assertTrue("Clinical Skills Video Library must start with zero dummy videos", repo.clinicalSkillVideos.value.isEmpty())

    val specialties = ClinicalSpecialty.allSpecialties
    assertEquals(6, specialties.size)
    assertEquals(
      listOf(
        "Nursing Foundation",
        "Medical Surgical Nursing",
        "Community Health Nursing",
        "Child Health Nursing (Pediatrics)",
        "Mental Health Nursing (Psychiatry)",
        "Obstetrics and Gynaecology Nursing (OBG)"
      ),
      specialties.map { it.displayName }
    )
    assertEquals(
      setOf(
        "nursing_foundation",
        "medical_surgical_nursing",
        "community_health_nursing",
        "child_health_nursing",
        "mental_health_nursing",
        "obstetrics_gynaecology_nursing"
      ),
      ClinicalSpecialty.validIds
    )
  }

  @Test
  fun `GoogleDriveVideoHelper parses supported Drive video URLs and never marks syntax alone as accessible`() {
    val validUrls = listOf(
      "https://drive.google.com/file/d/$validFileId/view?usp=sharing",
      "https://drive.google.com/file/d/$validFileId/preview",
      "https://drive.google.com/open?id=$validFileId",
      "https://drive.google.com/uc?id=$validFileId&export=download",
      "https://drive.usercontent.google.com/download?id=$validFileId"
    )
    validUrls.forEach { url ->
      val parsed = GoogleDriveVideoHelper.parseGoogleDriveVideoLink(url)
      assertTrue("URL should be valid: $url", parsed.isValidFormat)
      assertEquals(validFileId, parsed.driveFileId)
      assertEquals("https://drive.google.com/file/d/$validFileId/preview", parsed.previewEmbedUrl)
      assertEquals("https://drive.google.com/file/d/$validFileId/view?usp=sharing", parsed.normalizedShareUrl)
      assertEquals(
        "Syntax validation alone MUST NOT mark a video ACCESSIBLE",
        VideoVerificationStatus.LINK_FORMAT_VALID,
        parsed.status
      )
    }

    val invalidUrls = listOf(
      "",
      "   ",
      "http://drive.google.com/file/d/$validFileId/view",
      "https://youtube.com/watch?v=dQw4w9WgXcQ",
      "https://docs.google.com/document/d/$validFileId/edit",
      "https://docs.google.com/spreadsheets/d/$validFileId/edit",
      "https://drive.google.com/file/d/short/view",
      "https://drive.google.com/file/d/$validFileId/view with spaces"
    )
    invalidUrls.forEach { url ->
      val parsed = GoogleDriveVideoHelper.parseGoogleDriveVideoLink(url)
      assertFalse("URL must be rejected: $url", parsed.isValidFormat)
      assertEquals(VideoVerificationStatus.INVALID_LINK, parsed.status)
      assertNull(parsed.driveFileId)
    }
  }

  @Test
  fun `GoogleDriveVideoHelper honestly classifies private, deleted, quota-limited, processing, server-error, and public preview responses`() {
    // 1. Login redirect / Private
    val (privateStatus, _) = GoogleDriveVideoHelper.classifyDriveVideoPreviewResponse(
      httpCode = 200,
      finalUrl = "https://accounts.google.com/ServiceLogin?continue=https://drive.google.com",
      contentType = "text/html",
      bodySnippet = "<html>Sign in to continue</html>"
    )
    assertEquals(VideoVerificationStatus.PRIVATE_OR_RESTRICTED, privateStatus)

    val (forbiddenStatus, _) = GoogleDriveVideoHelper.classifyDriveVideoPreviewResponse(
      httpCode = 403,
      finalUrl = "https://drive.google.com/file/d/$validFileId/preview",
      contentType = "text/html",
      bodySnippet = "You need access"
    )
    assertEquals(VideoVerificationStatus.PRIVATE_OR_RESTRICTED, forbiddenStatus)

    // 2. Deleted / 404
    val (notFoundStatus, _) = GoogleDriveVideoHelper.classifyDriveVideoPreviewResponse(
      httpCode = 404,
      finalUrl = "https://drive.google.com/file/d/$validFileId/preview",
      contentType = "text/html",
      bodySnippet = "Sorry, the file you have requested does not exist."
    )
    assertEquals(VideoVerificationStatus.NOT_FOUND, notFoundStatus)

    // 3. Playback quota exceeded / 429
    val (quotaStatus, _) = GoogleDriveVideoHelper.classifyDriveVideoPreviewResponse(
      httpCode = 429,
      finalUrl = "https://drive.google.com/file/d/$validFileId/preview",
      contentType = "text/html",
      bodySnippet = "Unable to play this video at this time. The number of allowed playbacks has been exceeded."
    )
    assertEquals(VideoVerificationStatus.QUOTA_OR_RATE_LIMITED, quotaStatus)

    // 4. Still processing / Unavailable
    val (processingStatus, _) = GoogleDriveVideoHelper.classifyDriveVideoPreviewResponse(
      httpCode = 200,
      finalUrl = "https://drive.google.com/file/d/$validFileId/preview",
      contentType = "text/html",
      bodySnippet = "We're processing this video. Please check back later."
    )
    assertEquals(VideoVerificationStatus.UNAVAILABLE, processingStatus)

    // 5. Temporary 5xx
    val (serverErrStatus, _) = GoogleDriveVideoHelper.classifyDriveVideoPreviewResponse(
      httpCode = 503,
      finalUrl = "https://drive.google.com/file/d/$validFileId/preview",
      contentType = "text/html",
      bodySnippet = "Service Unavailable"
    )
    assertEquals(VideoVerificationStatus.TEMPORARY_ERROR, serverErrStatus)

    // 6. Public Drive preview HTML 200
    val (okStatus, _) = GoogleDriveVideoHelper.classifyDriveVideoPreviewResponse(
      httpCode = 200,
      finalUrl = "https://drive.google.com/file/d/$validFileId/preview",
      contentType = "text/html; charset=utf-8",
      bodySnippet = "<html><title>IV Cannulation - Google Drive</title><div class=\"drive-viewer\"></div></html>"
    )
    assertEquals(VideoVerificationStatus.ACCESSIBLE, okStatus)
  }

  @Test
  fun `only verified active Admins can create, edit, publish, unpublish, and delete clinical skills videos`() = runBlocking {
    val deactivatedAdmin = TestFixtures.testAdmin.copy(
      id = "admin_deactivated",
      email = "inactive.admin@nursing.edu",
      fullName = "Inactive Admin",
      role = UserRole.ADMIN,
      isActive = false
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers + deactivatedAdmin
    )

    val validInput = ClinicalSkillVideoInput(
      title = "Sterile Glove Donning Technique",
      specialty = ClinicalSpecialty.NURSING_FOUNDATION.id,
      procedureCategory = "Infection Control & Asepsis",
      procedureName = "Open-Gloving Sterile Technique",
      description = "Demonstrates proper sterile gloving without contaminating the outer glove surfaces.",
      learningObjectives = listOf("Maintain sterile field", "Don sterile gloves aseptically"),
      precautions = "Discard gloves immediately if contamination occurs.",
      semesters = listOf(1, 2),
      googleDriveLink = validShareUrl,
      verificationStatus = VideoVerificationStatus.ACCESSIBLE,
      status = ClinicalSkillStatus.DRAFT
    )

    // 1. Unauthenticated rejected
    assertTrue(repo.saveClinicalSkillVideoSuspend(validInput).isFailure)

    // 2. Student rejected
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    assertTrue(repo.saveClinicalSkillVideoSuspend(validInput).isFailure)

    // 3. Teacher rejected
    repo.logout()
    assertTrue(repo.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    assertTrue(repo.saveClinicalSkillVideoSuspend(validInput).isFailure)

    // 4. Deactivated Admin rejected
    repo.logout()
    repo.switchAccount(deactivatedAdmin.id)
    assertTrue(repo.saveClinicalSkillVideoSuspend(validInput).isFailure)

    // 5. Verified active Admin creates Draft -> Edits -> Publishes -> Unpublishes -> Deletes
    repo.logout()
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    val createRes = repo.saveClinicalSkillVideoSuspend(validInput)
    assertTrue("Active admin must be able to create draft clinical video", createRes.isSuccess)
    val created = createRes.getOrThrow()
    assertEquals(ClinicalSkillStatus.DRAFT, created.status)
    assertEquals(validFileId, created.driveFileId)
    assertEquals(1, repo.clinicalSkillVideos.value.size)

    // Edit & Publish
    val publishRes = repo.setClinicalSkillStatusSuspend(created.id, ClinicalSkillStatus.PUBLISHED)
    assertTrue(publishRes.isSuccess)
    assertEquals(ClinicalSkillStatus.PUBLISHED, publishRes.getOrThrow().status)

    // Student cannot unpublish or delete
    repo.logout()
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    assertTrue(repo.setClinicalSkillStatusSuspend(created.id, ClinicalSkillStatus.DRAFT).isFailure)
    assertTrue(repo.deleteClinicalSkillVideoSuspend(created.id).isFailure)

    // Admin unpublishes and deletes
    repo.logout()
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
    assertTrue(repo.setClinicalSkillStatusSuspend(created.id, ClinicalSkillStatus.DRAFT).isSuccess)
    assertTrue(repo.deleteClinicalSkillVideoSuspend(created.id).isSuccess)
    assertTrue(repo.clinicalSkillVideos.value.isEmpty())

    // Validation rejects invalid specialty and non-Drive URL
    assertTrue(repo.saveClinicalSkillVideoSuspend(validInput.copy(specialty = "unknown_specialty")).isFailure)
    assertTrue(repo.saveClinicalSkillVideoSuspend(validInput.copy(googleDriveLink = "https://example.com/v.mp4")).isFailure)
    assertTrue(repo.saveClinicalSkillVideoSuspend(validInput.copy(semesters = emptyList())).isFailure)
  }

  @Test
  fun `Student ClinicalSkillsHomeScreen shows all six specialties with real published counts and hides Drafts`() {
    val publishedMedSurg = makeSampleVideo(
      id = "csk_pub_ms_1",
      specialty = ClinicalSpecialty.MEDICAL_SURGICAL,
      status = ClinicalSkillStatus.PUBLISHED
    )
    val draftMedSurg = makeSampleVideo(
      id = "csk_draft_ms_2",
      specialty = ClinicalSpecialty.MEDICAL_SURGICAL,
      status = ClinicalSkillStatus.DRAFT,
      title = "Unpublished Draft Procedure"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialClinicalSkillVideos = listOf(publishedMedSurg, draftMedSurg)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    var clickedSpecialty: ClinicalSpecialty? = null

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        ClinicalSkillsHomeScreen(
          viewModel = viewModel,
          onSelectSpecialty = { clickedSpecialty = it },
          onOpenSkillDetail = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Verify all 6 specialty cards exist and counts reflect ONLY PUBLISHED videos (draft ignored!)
    ClinicalSpecialty.allSpecialties.forEach { spec ->
      composeTestRule.onNodeWithTag("clinical_skills_home_list")
        .performScrollToNode(hasTestTag("clinical_specialty_card_${spec.id}"))
      composeTestRule.onNodeWithTag("clinical_specialty_card_${spec.id}", useUnmergedTree = true)
        .assertIsDisplayed()
    }

    composeTestRule.onNodeWithTag("clinical_skills_home_list")
      .performScrollToNode(hasTestTag("clinical_specialty_card_medical_surgical_nursing"))
    composeTestRule.onNodeWithTag("clinical_specialty_count_medical_surgical_nursing", useUnmergedTree = true)
      .assertTextEquals("1 Video")

    composeTestRule.onNodeWithTag("clinical_skills_home_list")
      .performScrollToNode(hasTestTag("clinical_specialty_card_nursing_foundation"))
    composeTestRule.onNodeWithTag("clinical_specialty_count_nursing_foundation", useUnmergedTree = true)
      .assertTextEquals("0 Videos")

    composeTestRule.onNodeWithTag("clinical_skills_home_list")
      .performScrollToNode(hasTestTag("clinical_specialty_card_medical_surgical_nursing"))
    composeTestRule.onNodeWithTag("clinical_specialty_card_medical_surgical_nursing")
      .performClick()
    assertEquals(ClinicalSpecialty.MEDICAL_SURGICAL, clickedSpecialty)
  }

  @Test
  fun `ClinicalSpecialtyVideosScreen filters by semester and search and ClinicalSkillDetailScreen shows objectives, precautions, and fallback action`() {
    val sem3Video = makeSampleVideo(
      id = "csk_ms_sem3",
      specialty = ClinicalSpecialty.MEDICAL_SURGICAL,
      semesters = listOf(3),
      title = "Peripheral IV Cannulation Technique"
    )
    val sem5Video = makeSampleVideo(
      id = "csk_ms_sem5",
      specialty = ClinicalSpecialty.MEDICAL_SURGICAL,
      semesters = listOf(5),
      category = "Airway & Respiratory Care",
      title = "Endotracheal Suctioning Procedure"
    )
    val draftVideo = makeSampleVideo(
      id = "csk_ms_draft",
      specialty = ClinicalSpecialty.MEDICAL_SURGICAL,
      status = ClinicalSkillStatus.DRAFT,
      semesters = listOf(3),
      title = "Hidden Draft Video"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialClinicalSkillVideos = listOf(sem3Video, sem5Video, draftVideo)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    var openedSkillId: String? = null
    var watchedSkillId: String? = null
    val showDetail = androidx.compose.runtime.mutableStateOf(false)
    val darkTheme = androidx.compose.runtime.mutableStateOf(false)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = darkTheme.value) {
        if (!showDetail.value) {
          ClinicalSpecialtyVideosScreen(
            specialtyId = ClinicalSpecialty.MEDICAL_SURGICAL.id,
            viewModel = viewModel,
            onBackClick = {},
            onOpenSkillDetail = {
              openedSkillId = it
              showDetail.value = true
            }
          )
        } else {
          ClinicalSkillDetailScreen(
            skillId = openedSkillId ?: sem3Video.id,
            viewModel = viewModel,
            onBackClick = { showDetail.value = false },
            onWatchVideo = { watchedSkillId = it }
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // Draft video must NOT be shown to student; both published videos are present in LazyColumn
    composeTestRule.onNodeWithTag("clinical_skill_card_csk_ms_draft").assertDoesNotExist()
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToNode(hasTestTag("clinical_skill_card_csk_ms_sem3"))
    composeTestRule.onNodeWithTag("clinical_skill_card_csk_ms_sem3").assertIsDisplayed()
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToNode(hasTestTag("clinical_skill_card_csk_ms_sem5"))
    composeTestRule.onNodeWithTag("clinical_skill_card_csk_ms_sem5").assertIsDisplayed()

    // Scroll back up to Semester 3 chip and filter -> only sem3Video visible
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToIndex(2)
    composeTestRule.onNodeWithTag("clinical_semester_chip_3").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("clinical_specialty_videos_list")
      .performScrollToNode(hasTestTag("clinical_skill_card_csk_ms_sem3"))
    composeTestRule.onNodeWithTag("clinical_skill_card_csk_ms_sem3").assertIsDisplayed()
    composeTestRule.onNodeWithTag("clinical_skill_card_csk_ms_sem5").assertDoesNotExist()

    // Open detail view (and verify Dark mode as well)
    composeTestRule.onNodeWithTag("clinical_skill_card_csk_ms_sem3").performClick()
    composeTestRule.waitForIdle()
    darkTheme.value = true
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("clinical_skill_detail_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("clinical_skill_detail_list")
      .performScrollToNode(hasTestTag("clinical_detail_objectives_card"))
    composeTestRule.onNodeWithTag("clinical_detail_objectives_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("clinical_skill_detail_list")
      .performScrollToNode(hasTestTag("clinical_detail_precautions_card"))
    composeTestRule.onNodeWithTag("clinical_detail_precautions_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("clinical_skill_detail_list")
      .performScrollToIndex(0)
    composeTestRule.onNodeWithTag("clinical_open_in_drive_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("clinical_watch_video_button").assertIsDisplayed().performClick()
    assertEquals("csk_ms_sem3", watchedSkillId)
  }

  @Test
  fun `AdminClinicalSkillsSection blocks Students and lets active Admins verify Drive links and publish videos`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    var lastMessage: String? = null
    var verifyCallCount = 0

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        AdminClinicalSkillsSection(
          viewModel = viewModel,
          onActionMessage = { lastMessage = it },
          onVerifyVideoLink = { raw ->
            verifyCallCount++
            val parsed = GoogleDriveVideoHelper.parseGoogleDriveVideoLink(raw)
            DriveVideoAccessibilityResult(
              status = VideoVerificationStatus.ACCESSIBLE,
              message = "Verified public video preview in test.",
              driveFileId = parsed.driveFileId,
              normalizedShareUrl = parsed.normalizedShareUrl,
              previewEmbedUrl = parsed.previewEmbedUrl,
              httpCode = 200
            )
          }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Student must be blocked by defense-in-depth admin guard
    composeTestRule.onNodeWithTag("admin_clinical_access_denied").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_clinical_add_button").assertDoesNotExist()

    // Switch to verified active Admin
    repo.logout()
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_clinical_skills_section").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_clinical_add_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_clinical_editor_dialog").assertIsDisplayed()

    // Fill form fields
    composeTestRule.onNodeWithTag("admin_clinical_title_input").performScrollTo()
      .performTextInput("Leopold Maneuvers Antenatal Assessment")
    composeTestRule.onNodeWithTag("admin_clinical_procedure_input").performScrollTo()
      .performTextInput("Leopold's Maneuvers")
    composeTestRule.onNodeWithTag("admin_clinical_description_input").performScrollTo()
      .performTextInput("Systematic four-step abdominal palpation technique to determine fetal presentation and position.")
    composeTestRule.onNodeWithTag("admin_clinical_drive_link_input").performScrollTo()
      .performTextInput(validShareUrl)

    // Verify dedicated video accessibility check button runs cleanly
    composeTestRule.onNodeWithTag("admin_clinical_check_link_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(1, verifyCallCount)

    // Publish video
    composeTestRule.onNodeWithTag("admin_clinical_publish_button").performClick()
    composeTestRule.waitForIdle()

    assertEquals(1, repo.clinicalSkillVideos.value.size)
    val saved = repo.clinicalSkillVideos.value.first()
    assertEquals(ClinicalSkillStatus.PUBLISHED, saved.status)
    assertEquals(VideoVerificationStatus.ACCESSIBLE, saved.verificationStatus)
    assertTrue(lastMessage?.contains("Published") == true)
  }
}
