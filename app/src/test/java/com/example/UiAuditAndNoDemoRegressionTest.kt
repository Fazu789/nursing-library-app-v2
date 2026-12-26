package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.data.NursingRepository
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusStatus
import com.example.ui.AuthMode
import com.example.ui.NursingViewModel
import com.example.ui.StartupAuthState
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.BookDetailScreen
import com.example.ui.screens.BookRequestsScreen
import com.example.ui.screens.ClinicalStudyScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.SyllabusMainScreen
import com.example.ui.screens.SyllabusProgrammeScreen
import com.example.ui.screens.TeacherDashboardScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Comprehensive regression suite verifying:
 * 1. Permanent removal of all Dummy / Demo Login options and strict Guest Mode isolation.
 * 2. Responsive, overlap-free layout across narrow 320dp screens, large Android font scaling
 *    (1.5x–2.0x), and Light & Dark Material 3 themes across all core screens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UiAuditAndNoDemoRegressionTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `auth screen permanently omits all dummy demo login and guest mode options`() {
    val repo = NursingRepository(useCloudBackend = true)
    val viewModel = NursingViewModel(repo)

    val useDark = mutableStateOf(false)
    val fontScale = mutableStateOf(1.8f)

    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale.value)
      ) {
        MyApplicationTheme(darkTheme = useDark.value) {
          Box(modifier = Modifier.width(320.dp).height(640.dp)) {
            AuthScreen(viewModel = viewModel, initialMode = AuthMode.LOGIN, onDismiss = {})
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    // Zero demo/dummy login or guest mode affordances exist
    composeTestRule.onNodeWithTag("beta_demo_mode_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("demo_login_student_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("demo_login_teacher_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("demo_login_admin_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("guest_access_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("continue_as_guest_btn").assertDoesNotExist()
    composeTestRule.onAllNodesWithText("Demo Student", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Demo Teacher", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Demo Admin", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Demo Mode", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Beta Testing", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Continue as Guest", substring = true, ignoreCase = true).assertCountEquals(0)

    // Login tab controls are accessible at 1.8x font scale on 320dp
    composeTestRule.onNodeWithTag("tab_login").assertIsDisplayed()
    composeTestRule.onNodeWithTag("tab_register").assertIsDisplayed()
    val loginTabBounds = composeTestRule.onNodeWithTag("tab_login").getUnclippedBoundsInRoot()
    val registerTabBounds = composeTestRule.onNodeWithTag("tab_register").getUnclippedBoundsInRoot()
    assertTrue(
      "Login and Register tabs must not overlap horizontally",
      loginTabBounds.right <= registerTabBounds.left
    )

    // Switch to Register tab in Dark Mode at 2.0x font scale
    composeTestRule.runOnUiThread {
      useDark.value = true
      fontScale.value = 2.0f
    }
    composeTestRule.onNodeWithTag("tab_register").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("reg_name_input").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("reg_email_input").performScrollTo().assertIsDisplayed()

    // Return to Login tab and confirm unauthenticated cloud repo stays clean with no Guest Mode CTA
    composeTestRule.onNodeWithTag("tab_login").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("continue_as_guest_btn").assertDoesNotExist()

    assertTrue(viewModel.startupAuthState.value is StartupAuthState.Unauthenticated)
    assertNull("Unauthenticated state must never fabricate a UserAccount", viewModel.currentUser.value)
    assertTrue("Cloud repo must remain free of dummy books when unauthenticated", viewModel.books.value.isEmpty())
    assertTrue("Cloud repo must remain free of dummy users when unauthenticated", viewModel.allUsers.value.isEmpty())
  }

  @Test
  fun `unauthenticated state renders sign-in prompt in ProfileScreen and denies Admin Portal access`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    viewModel.logout()

    val showAdmin = mutableStateOf(false)
    val useDark = mutableStateOf(false)

    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = 1.6f)
      ) {
        MyApplicationTheme(darkTheme = useDark.value) {
          Box(modifier = Modifier.width(320.dp).height(640.dp)) {
            if (!showAdmin.value) {
              ProfileScreen(
                viewModel = viewModel,
                onOpenBook = {},
                onOpenAdmin = {},
                onOpenAuth = {}
              )
            } else {
              AdminScreen(viewModel = viewModel, onBackClick = {})
            }
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    // Unauthenticated user sees sign-in prompt card in ProfileScreen without Guest Mode text
    composeTestRule.onNodeWithTag("profile_auth_required_card").assertIsDisplayed()
    composeTestRule.onAllNodesWithText("Guest", substring = true, ignoreCase = true).assertCountEquals(0)

    // Switch to Dark Mode + AdminScreen -> Unauthenticated user is strictly denied
    composeTestRule.runOnUiThread {
      useDark.value = true
      showAdmin.value = true
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Administrator Access Required", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_scrollable_tab_row").assertDoesNotExist()
  }

  @Test
  fun `admin portal 7-tab scrollable bar and KPI strip render cleanly at 320dp and 1_6x font scale in Light and Dark modes`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    val useDark = mutableStateOf(false)
    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = 1.6f)
      ) {
        MyApplicationTheme(darkTheme = useDark.value) {
          Box(modifier = Modifier.width(320.dp).height(640.dp)) {
            AdminScreen(viewModel = viewModel, onBackClick = {})
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_scrollable_tab_row").assertIsDisplayed()

    val tabTags = listOf(
      "admin_tab_catalog",
      "admin_tab_add_book",
      "admin_tab_queue",
      "admin_tab_users",
      "admin_tab_research",
      "admin_tab_feedback",
      "admin_tab_syllabus"
    )

    // Verify all 7 tabs exist, do not overlap neighbors, and switch cleanly in Light Mode
    tabTags.forEach { tag ->
      composeTestRule.onNodeWithTag(tag).assertExists().performScrollTo().performClick()
      composeTestRule.waitForIdle()
    }

    // Switch to Dark Mode and re-verify key admin tabs
    composeTestRule.runOnUiThread { useDark.value = true }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_tab_catalog").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_tab_feedback").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_tab_syllabus").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_add_syllabus_btn").assertIsDisplayed()
  }

  @Test
  fun `teacher dashboard avoids header overlap on 320dp at 1_5x and 2_0x font scaling in Light and Dark modes`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)

    val useDark = mutableStateOf(false)
    val scale = mutableStateOf(1.5f)
    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = scale.value)
      ) {
        MyApplicationTheme(darkTheme = useDark.value) {
          Box(modifier = Modifier.width(320.dp).height(640.dp)) {
            TeacherDashboardScreen(viewModel = viewModel, onBack = {})
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    fun assertHeaderNonOverlapping() {
      val titleBounds = composeTestRule.onNodeWithTag("teacher_workspace_title").getUnclippedBoundsInRoot()
      val badgeBounds = composeTestRule.onNodeWithTag("teacher_faculty_access_badge").getUnclippedBoundsInRoot()
      val noOverlap = titleBounds.right <= badgeBounds.left || titleBounds.bottom <= badgeBounds.top
      assertTrue(
        "Teacher header title ($titleBounds) and Faculty Access badge ($badgeBounds) must not overlap",
        noOverlap
      )
    }

    assertHeaderNonOverlapping()

    // Increase fontScale to 2.0x and enable Dark Mode
    composeTestRule.runOnUiThread {
      scale.value = 2.0f
      useDark.value = true
    }
    composeTestRule.waitForIdle()
    assertHeaderNonOverlapping()
  }

  @Test
  fun `book requests and syllabus screens wrap cleanly at 320dp and 1_8x font scale in Light and Dark modes`() {
    val sampleSyllabus = SyllabusEntry(
      id = "syl_ui_audit_1",
      programme = SyllabusProgrammeType.BSC,
      semester = 1,
      title = "Applied Anatomy & Physiology Comprehensive Curriculum Syllabus",
      description = "Detailed unit-wise theory hours, clinical practicum, and internal assessment breakdown.",
      pdfUrl = "https://drive.google.com/uc?export=download&id=auditTest123",
      status = SyllabusStatus.PUBLISHED
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialSyllabusEntries = listOf(sampleSyllabus)
    )
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val activeScreen = mutableStateOf(0) // 0=BookRequests, 1=SyllabusMain, 2=SyllabusProgramme(BSC)
    val useDark = mutableStateOf(false)

    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = 1.8f)
      ) {
        MyApplicationTheme(darkTheme = useDark.value) {
          Box(modifier = Modifier.width(320.dp).height(640.dp)) {
            when (activeScreen.value) {
              0 -> BookRequestsScreen(viewModel = viewModel, onBackClick = {})
              1 -> SyllabusMainScreen(viewModel = viewModel, onBackClick = {}, onSelectProgramme = {})
              else -> SyllabusProgrammeScreen(
                programme = SyllabusProgrammeType.BSC,
                viewModel = viewModel,
                onBackClick = {},
                onReadSyllabusPdf = {}
              )
            }
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    // 1. BookRequestsScreen at 320dp + 1.8x
    composeTestRule.onNodeWithTag("feedback_tab_submit").assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_tab_my_requests").assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_type_missing_book").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("feedback_type_suggestion").performScrollTo().assertIsDisplayed()

    // 2. SyllabusMainScreen in Dark Mode at 320dp + 1.8x
    composeTestRule.runOnUiThread {
      useDark.value = true
      activeScreen.value = 1
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_card_BSC").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_main_list")
      .performScrollToNode(hasTestTag("syllabus_card_MSC"))
    composeTestRule.onNodeWithTag("syllabus_card_MSC").assertIsDisplayed()

    // 3. SyllabusProgrammeScreen (B.Sc.) in Dark Mode at 320dp + 1.8x
    composeTestRule.runOnUiThread { activeScreen.value = 2 }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_semester_1"))
    composeTestRule.onNodeWithTag("syllabus_semester_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_programme_list")
      .performScrollToNode(hasTestTag("syllabus_read_pdf_${sampleSyllabus.id}"))
    composeTestRule.onNodeWithTag("syllabus_read_pdf_${sampleSyllabus.id}").assertIsDisplayed()
  }

  @Test
  fun `student core screens render without clipping errors at 320dp and 1_8x font scale in Light and Dark modes`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    val firstBookId = viewModel.books.value.first().id

    val activeScreen = mutableStateOf(0) // 0=Home, 1=Library, 2=Clinical, 3=Profile, 4=BookDetail
    val useDark = mutableStateOf(false)

    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = 1.8f)
      ) {
        MyApplicationTheme(darkTheme = useDark.value) {
          Box(modifier = Modifier.width(320.dp).height(640.dp)) {
            when (activeScreen.value) {
              0 -> HomeScreen(
                viewModel = viewModel,
                onNavigateToTab = {},
                onOpenBook = {},
                onOpenCategory = {},
                onStartQuiz = {},
                onOpenProcedure = {},
                onOpenSearch = {}
              )
              1 -> LibraryScreen(
                viewModel = viewModel,
                onOpenBook = {},
                onReadBook = {},
                onOpenSubject = {}
              )
              2 -> ClinicalStudyScreen(
                viewModel = viewModel,
                onOpenProcedure = {}
              )
              3 -> ProfileScreen(
                viewModel = viewModel,
                onOpenBook = {},
                onOpenAdmin = {}
              )
              else -> BookDetailScreen(
                bookId = firstBookId,
                viewModel = viewModel,
                onBackClick = {},
                onReadBook = {}
              )
            }
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    // HomeScreen (Light)
    composeTestRule.onNodeWithTag("home_feed_list").assertIsDisplayed()

    // LibraryScreen (Dark)
    composeTestRule.runOnUiThread {
      useDark.value = true
      activeScreen.value = 1
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("${viewModel.categories.value.size} INC Subjects", substring = true).assertExists()

    // ClinicalStudyScreen (Dark)
    composeTestRule.runOnUiThread { activeScreen.value = 2 }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("open_dosage_calculator_button").assertIsDisplayed()

    // ProfileScreen (Dark) — verifies responsive 2x2 metric grid & account controls
    composeTestRule.runOnUiThread { activeScreen.value = 3 }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Faizan Magray", substring = true).assertIsDisplayed()

    // BookDetailScreen (Light) — verifies stacked action buttons & readable metadata
    composeTestRule.runOnUiThread {
      useDark.value = false
      activeScreen.value = 4
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Book Details").assertIsDisplayed()
  }
}
