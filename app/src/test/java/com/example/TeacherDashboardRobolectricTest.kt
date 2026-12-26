package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.NursingRepository
import com.example.data.PdfAttachmentValidator
import com.example.data.PdfValidationResult
import com.example.data.model.FeedbackStatus
import com.example.data.model.FeedbackType
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.TeacherDashboardScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TeacherDashboardRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `header and two equal-width navigation tabs do not clip or overlap on 320dp narrow screen and remove submit resource`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        Box(modifier = Modifier.width(320.dp).height(640.dp)) {
          TeacherDashboardScreen(viewModel = viewModel, onBack = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    val titleNode = composeTestRule.onNodeWithTag("teacher_workspace_title")
    val badgeNode = composeTestRule.onNodeWithTag("teacher_faculty_access_badge")
    titleNode.assertIsDisplayed()
    badgeNode.assertIsDisplayed()

    val titleBounds = titleNode.getUnclippedBoundsInRoot()
    val badgeBounds = badgeNode.getUnclippedBoundsInRoot()
    val separatedHorizontally = titleBounds.right <= badgeBounds.left
    val separatedVertically = titleBounds.bottom <= badgeBounds.top
    assertTrue(
      "Title ($titleBounds) must not overlap Faculty Access badge ($badgeBounds)",
      separatedHorizontally || separatedVertically
    )

    // Verify 2 tabs exist, are displayed, and have equal width
    val tab0 = composeTestRule.onNodeWithTag("tab_teacher_requests")
    val tab1 = composeTestRule.onNodeWithTag("tab_teacher_curriculum")
    tab0.assertIsDisplayed()
    tab1.assertIsDisplayed()

    val b0 = tab0.getUnclippedBoundsInRoot()
    val b1 = tab1.getUnclippedBoundsInRoot()
    assertTrue("Tab 0 and Tab 1 width should be equal", abs((b0.right - b0.left).value - (b1.right - b1.left).value) <= 2f)

    // Verify removed teacher submission UI & copy no longer exist
    composeTestRule.onNodeWithTag("tab_teacher_submissions").assertDoesNotExist()
    composeTestRule.onNodeWithTag("tab_teacher_submit").assertDoesNotExist()
    composeTestRule.onNodeWithTag("sub_title_input").assertDoesNotExist()
    composeTestRule.onNodeWithTag("submit_material_btn").assertDoesNotExist()
    composeTestRule.onAllNodesWithText("Submit Book", substring = false, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Submit New Book", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Submit Resource", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("My Submissions", substring = true, ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `teacher dashboard renders book requests and curriculum hub cleanly in light and dark modes`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)

    val useDarkTheme = androidx.compose.runtime.mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = useDarkTheme.value) {
        TeacherDashboardScreen(viewModel = viewModel, onBack = {})
      }
    }
    composeTestRule.waitForIdle()

    // Tab 0: Book Requests & Suggestions form
    composeTestRule.onNodeWithTag("teacher_workspace_title").assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_type_missing_book").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_type_suggestion").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_title_input").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_subject_dropdown").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().assertIsDisplayed()

    // Submit a missing book request as Teacher directly from TeacherDashboardScreen
    composeTestRule.onNodeWithTag("feedback_title_input").performScrollTo()
      .performTextReplacement("Community Health Nursing Practice Manual")
    composeTestRule.onNodeWithTag("feedback_author_input").performScrollTo()
      .performTextReplacement("K. Park")
    composeTestRule.onNodeWithTag("feedback_semester_chip_5").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("feedback_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("feedback_success_banner").assertIsDisplayed()
    val created = viewModel.userFeedback.value.first {
      it.title == "Community Health Nursing Practice Manual"
    }
    assertEquals(FeedbackType.MISSING_BOOK, created.type)
    assertEquals(UserRole.TEACHER, created.submittedByRole)
    assertEquals(FeedbackStatus.PENDING, created.status)
    assertEquals(5, created.semester)

    // Switch to Dark Mode and Curriculum Hub tab
    composeTestRule.runOnUiThread { useDarkTheme.value = true }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("tab_teacher_curriculum").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("teacher_workspace_title").assertIsDisplayed()
    composeTestRule.onAllNodesWithText("INC B.Sc. Nursing 2020 Curriculum Framework", substring = true).onFirst().assertIsDisplayed()
  }

  @Test
  fun `pdf validator validates real PDF header, size, accessibility, and rejects invalid files`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    val validFile = File(context.cacheDir, "nursing_syllabus_valid.pdf")
    FileOutputStream(validFile).use { out ->
      out.write("%PDF-1.7\n%âãÏÓ\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".toByteArray(Charsets.ISO_8859_1))
    }
    val validResult = PdfAttachmentValidator.validatePdfUri(context, Uri.fromFile(validFile))
    assertTrue("Real %PDF- file should validate cleanly", validResult is PdfValidationResult.Valid)
    val attachment = (validResult as PdfValidationResult.Valid).attachment
    assertEquals("nursing_syllabus_valid.pdf", attachment.fileName)
    assertTrue(attachment.sizeBytes > 0L)
    assertTrue(attachment.isPdfSignatureVerified)

    val fakePdfFile = File(context.cacheDir, "fake_notes.pdf")
    FileOutputStream(fakePdfFile).use { out ->
      out.write("<html>Not really a PDF</html>".toByteArray())
    }
    val fakeResult = PdfAttachmentValidator.validatePdfUri(context, Uri.fromFile(fakePdfFile))
    assertTrue("File without %PDF- signature must be rejected", fakeResult is PdfValidationResult.Invalid)

    val emptyPdfFile = File(context.cacheDir, "empty.pdf")
    FileOutputStream(emptyPdfFile).use { /* 0 bytes */ }
    val emptyResult = PdfAttachmentValidator.validatePdfUri(context, Uri.fromFile(emptyPdfFile))
    assertTrue("0-byte PDF must be rejected", emptyResult is PdfValidationResult.Invalid)

    val oversizedResult = PdfAttachmentValidator.validatePdfUri(
      context = context,
      uri = Uri.fromFile(validFile),
      maxBytes = 10L
    )
    assertTrue("PDF exceeding maxBytes must be rejected", oversizedResult is PdfValidationResult.Invalid)

    val missingResult = PdfAttachmentValidator.validatePdfUri(
      context = context,
      uri = Uri.fromFile(File(context.cacheDir, "does_not_exist_123.pdf"))
    )
    assertTrue("Missing file URI must return Invalid", missingResult is PdfValidationResult.Invalid)

    val contentUri = Uri.parse("content://com.example.docs/document/42")
    val shadowResolver = shadowOf(context.contentResolver)
    shadowResolver.registerInputStream(
      contentUri,
      ByteArrayInputStream("%PDF-1.4\n%%EOF".toByteArray(Charsets.ISO_8859_1))
    )
    val contentResult = PdfAttachmentValidator.validatePdfUri(context, contentUri)
    assertTrue("Content URI with %PDF- stream should validate cleanly", contentResult is PdfValidationResult.Valid)

    validFile.delete()
    fakePdfFile.delete()
    emptyPdfFile.delete()
  }
}
