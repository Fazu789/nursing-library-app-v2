package com.example

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.NursingRepository
import com.example.data.model.ResourceApprovalStatus
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.StartupAuthState
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthDemoAdminRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `student teacher and admin logins work with isolated data and auto-open AdminDashboard for Admin`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    // 1. Student login
    val studentRes = viewModel.login(TestFixtures.testStudent.email, "studentPass123")
    assertTrue("Student login should succeed", studentRes.isSuccess)
    assertEquals(UserRole.STUDENT, viewModel.currentUser.value?.role)
    assertTrue(viewModel.startupAuthState.value is StartupAuthState.Authenticated)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)

    // Student bookmark mutation remains isolated
    viewModel.toggleBookBookmark("b12")
    assertTrue(viewModel.currentUser.value?.bookmarkedBookIds?.contains("b12") == true)

    // 2. Teacher/Educator login
    val teacherRes = viewModel.login(TestFixtures.testTeacher.email, "teacherPass123")
    assertTrue("Teacher login should succeed", teacherRes.isSuccess)
    assertEquals(UserRole.TEACHER, viewModel.currentUser.value?.role)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertFalse(
      "Teacher profile must not contain student b12 bookmark",
      viewModel.currentUser.value?.bookmarkedBookIds?.contains("b12") == true
    )

    // 3. Administrator automatically opens AdminDashboard and can manage data
    val adminRes = viewModel.login(TestFixtures.testAdmin.email, "adminPass123")
    assertTrue("Admin login should succeed", adminRes.isSuccess)
    assertEquals(UserRole.ADMIN, viewModel.currentUser.value?.role)
    assertEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)

    val refreshRes = viewModel.refreshAdminData()
    assertTrue("Refresh without Firestore must fail explicitly", refreshRes.isFailure)
    assertTrue(refreshRes.exceptionOrNull() is IllegalStateException)

    val pendingItem = viewModel.pendingResources.value.first { it.status == ResourceApprovalStatus.PENDING }
    assertTrue(viewModel.approvePendingResourceSuspend(pendingItem.id, "inc_found", listOf(1)).isSuccess)

    val targetStudent = viewModel.allUsers.value.first { it.role == UserRole.STUDENT }
    assertTrue(viewModel.updateUserRoleSuspend(targetStudent.id, UserRole.TEACHER).isSuccess)
    assertEquals(UserRole.TEACHER, viewModel.allUsers.value.find { it.id == targetStudent.id }?.role)
  }

  @Test
  fun `dummy demo login and guest mode buttons are permanently removed from AuthScreen and protected navigation is blocked`() {
    val repo = NursingRepository(useCloudBackend = true)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        AuthScreen(viewModel = viewModel, onDismiss = {})
      }
    }
    composeTestRule.waitForIdle()

    // All Demo / Dummy login and Guest Mode UI elements are permanently removed
    composeTestRule.onNodeWithTag("beta_demo_mode_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("demo_login_student_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("demo_login_teacher_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("demo_login_admin_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("guest_access_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("continue_as_guest_btn").assertDoesNotExist()
    composeTestRule.onAllNodesWithText("Demo Student", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Demo Teacher", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Demo Admin", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Beta Testing", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Continue as Guest", substring = true, ignoreCase = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithText("Guest Browsing", substring = true, ignoreCase = true).assertCountEquals(0)

    // Unauthenticated users cannot bypass authentication via direct navigation or tab switching
    viewModel.navigateTo(ScreenDestination.AdminDashboard)
    viewModel.navigateTo(ScreenDestination.BookDetail("b1"))
    viewModel.navigateTo(ScreenDestination.PdfReader("b1"))
    viewModel.navigateTo(ScreenDestination.Syllabus)
    viewModel.selectTab(com.example.ui.MainTab.LIBRARY)

    assertTrue(viewModel.startupAuthState.value is StartupAuthState.Unauthenticated)
    assertNull("Unauthenticated state must keep currentUser null", viewModel.currentUser.value)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    assertEquals(com.example.ui.MainTab.HOME, viewModel.currentTab.value)
    assertTrue("Unauthenticated state must never populate dummy users", viewModel.allUsers.value.isEmpty())
    assertTrue("Unauthenticated state must never populate dummy books in cloud mode", viewModel.books.value.isEmpty())
  }

  @Test
  fun `admin screen shows no demo mode banner and blocks unauthenticated access cleanly`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    viewModel.logout()

    val signedInAdmin = androidx.compose.runtime.mutableStateOf(false)
    composeTestRule.setContent {
      MyApplicationTheme {
        val currentUser by viewModel.currentUser.collectAsState()
        if (signedInAdmin.value && currentUser != null) {
          AdminScreen(viewModel = viewModel, onBackClick = { viewModel.navigateBack() })
        } else {
          AdminScreen(viewModel = viewModel, onBackClick = { viewModel.navigateBack() })
        }
      }
    }
    composeTestRule.waitForIdle()

    // Guest cannot access Admin Portal
    composeTestRule.onNodeWithText("Administrator Access Required", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_demo_mode_banner").assertDoesNotExist()

    // Verified Admin sees Admin Portal with zero demo banners
    composeTestRule.runOnUiThread {
      assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
      signedInAdmin.value = true
    }
    composeTestRule.waitForIdle()

    assertEquals(UserRole.ADMIN, viewModel.currentUser.value?.role)
    assertEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)
    composeTestRule.onNodeWithTag("admin_demo_mode_banner").assertDoesNotExist()
    composeTestRule.onNodeWithTag("admin_scrollable_tab_row").assertIsDisplayed()
  }

  @Test
  fun `cloud backend enforces Firebase-only auth and keeps zero mock data before and after logout`() = runTest {
    val repo = NursingRepository(useCloudBackend = true)
    val viewModel = NursingViewModel(repo)

    assertTrue(viewModel.allUsers.value.isEmpty())
    assertTrue(viewModel.pendingResources.value.isEmpty())
    assertTrue(viewModel.books.value.isEmpty())

    // Direct local login is rejected in cloud backend mode
    val blockedDirectLogin = repo.login(TestFixtures.testAdmin.email, "adminPass123")
    assertTrue(blockedDirectLogin.isFailure)
    assertTrue(blockedDirectLogin.exceptionOrNull() is SecurityException)
    assertNull(viewModel.currentUser.value)

    viewModel.logout()
    assertNull(viewModel.currentUser.value)
    assertTrue(viewModel.allUsers.value.isEmpty())
    assertTrue(viewModel.pendingResources.value.isEmpty())
    assertTrue(viewModel.startupAuthState.value is StartupAuthState.Unauthenticated)
  }

  @Test
  fun `verified admin auto-navigates to AdminDashboard across logout-login and no email auto-escalation exists`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    // 1. Registering with the admin's email address publicly MUST NOT grant ADMIN privileges
    val publicSignupAttempt = viewModel.registerUser(
      fullName = "Test Account",
      email = "magrayfazu46@gmail.com",
      pass = "password123",
      confirmPass = "password123",
      course = "B.Sc. Nursing",
      institution = "Nursing College",
      semesterOrYear = 4,
      role = UserRole.ADMIN
    )
    assertTrue(publicSignupAttempt.isSuccess)
    assertEquals(
      "Public registration must never elevate to ADMIN based on email or requested role",
      UserRole.STUDENT,
      publicSignupAttempt.getOrNull()?.role
    )
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)

    viewModel.logout()

    // 2. Verified Admin login auto-opens AdminDashboard and persists across logout/login
    val adminLogin1 = viewModel.login("admin@nursinglibrary.org", "adminPass123")
    assertTrue(adminLogin1.isSuccess)
    assertEquals(UserRole.ADMIN, viewModel.currentUser.value?.role)
    assertEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)

    // Back returns cleanly to Main
    assertTrue(viewModel.navigateBack())
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)

    // Logout and log back in -> opens AdminDashboard again
    viewModel.logout()
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)

    val adminLogin2 = viewModel.login("admin@nursinglibrary.org", "adminPass123")
    assertTrue(adminLogin2.isSuccess)
    assertEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)
  }

  @Test
  fun `forgot password validates email returns non-enumerating confirmation and preserves login flow`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    // Invalid emails are rejected clearly
    assertTrue(viewModel.requestPasswordResetSuspend("").isFailure)
    assertTrue(viewModel.requestPasswordResetSuspend("invalid-email").isFailure)

    // Both registered and unregistered emails return identical generic confirmation (no account enumeration)
    val registeredRes = viewModel.requestPasswordResetSuspend("admin@nursinglibrary.org")
    val unregisteredRes = viewModel.requestPasswordResetSuspend("nonexistent.user@nursing.edu")
    assertTrue(registeredRes.isSuccess)
    assertTrue(unregisteredRes.isSuccess)
    assertEquals(NursingRepository.GENERIC_PASSWORD_RESET_MESSAGE, registeredRes.getOrNull())
    assertEquals(registeredRes.getOrNull(), unregisteredRes.getOrNull())
    assertFalse(registeredRes.getOrNull()!!.contains("token", ignoreCase = true))

    // Cloud backend without FirebaseAuth returns explicit unavailability error
    val cloudRepoWithoutFirebase = NursingRepository(useCloudBackend = true)
    val cloudFailure = cloudRepoWithoutFirebase.requestPasswordResetSuspend("magrayfazu46@gmail.com")
    assertTrue(cloudFailure.isFailure)

    // UI dialog validation, submission, and Back to Sign In
    composeTestRule.setContent {
      MyApplicationTheme {
        AuthScreen(viewModel = viewModel, onDismiss = {})
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("forgot_password_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("forgot_password_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reset_email_input").performTextReplacement("bad-email")
    composeTestRule.onNodeWithTag("reset_send_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("reset_error_message").assertIsDisplayed()

    composeTestRule.onNodeWithTag("reset_email_input").performTextReplacement("magrayfazu46@gmail.com")
    composeTestRule.onNodeWithTag("reset_send_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("reset_success_message").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reset_back_to_login_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("forgot_password_dialog").assertDoesNotExist()
    composeTestRule.onNodeWithTag("login_submit_btn").assertExists()
  }

  @Test
  fun `NursingLibraryApp enforces authentication gate and redirects unauthenticated user to AuthScreen`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        NursingLibraryApp(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    // Unauthenticated user sees Sign In screen (and no Guest Mode button) instead of dashboard/bottom bar
    composeTestRule.onNodeWithTag("login_submit_btn").assertExists()
    composeTestRule.onNodeWithTag("continue_as_guest_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("bottom_nav_bar").assertDoesNotExist()

    // Signing in as Student unlocks the dashboard and navigation immediately
    composeTestRule.runOnUiThread {
      assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("bottom_nav_bar").assertExists()
  }

  @Test
  fun `top header hides Admin Panel icon for Student and Teacher and shows it only for verified Admin`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        NursingLibraryApp(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    // 1. Student dashboard: Admin Panel icon must be hidden; other header icons stay intact
    composeTestRule.runOnUiThread {
      assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("header_admin_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("header_search_button").assertExists()
    composeTestRule.onNodeWithTag("header_notification_button").assertExists()
    composeTestRule.onNodeWithTag("header_auth_button").assertExists()

    // 2. Teacher/Educator dashboard: Admin Panel icon must be hidden; other header icons stay intact
    composeTestRule.runOnUiThread {
      assertTrue(viewModel.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("header_admin_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("header_search_button").assertExists()
    composeTestRule.onNodeWithTag("header_notification_button").assertExists()
    composeTestRule.onNodeWithTag("header_auth_button").assertExists()

    // 3. Verified Admin account: auto-opens AdminDashboard; navigating back to Main header shows Admin icon and re-opens AdminDashboard
    composeTestRule.runOnUiThread {
      assertTrue(viewModel.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
    }
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)

    composeTestRule.runOnUiThread {
      viewModel.navigateBack()
    }
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)

    composeTestRule.onNodeWithTag("header_admin_button").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)
  }
}
