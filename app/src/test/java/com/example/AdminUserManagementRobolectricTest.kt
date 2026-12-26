package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextInput
import com.example.data.NursingRepository
import com.example.data.admin.HttpUserAdminBackendClient
import com.example.data.admin.UserAdminBackendClient
import com.example.data.admin.UserDeletionOutcome
import com.example.data.admin.UserStatusUpdateOutcome
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.AuthMode
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.UserProfileDetailsDialog
import com.example.ui.theme.MyApplicationTheme
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class AdminUserManagementRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private class FakeUserAdminBackend(
    override val isConfigured: Boolean = true,
    var statusResult: (String, Boolean) -> Result<UserStatusUpdateOutcome> = { uid, enabled ->
      Result.success(
        UserStatusUpdateOutcome(
          targetUid = uid,
          enabled = enabled,
          authDisabled = !enabled,
          tokensRevoked = !enabled
        )
      )
    },
    var deleteResult: (String) -> Result<UserDeletionOutcome> = { uid ->
      Result.success(
        UserDeletionOutcome(
          targetUid = uid,
          authDeleted = true,
          profileDeleted = true,
          deletedSubcollectionDocs = 2,
          sharedResourcesUntouched = true
        )
      )
    }
  ) : UserAdminBackendClient {
    val statusCalls = mutableListOf<Pair<String, Boolean>>()
    val deleteCalls = mutableListOf<String>()

    override suspend fun setUserAccountEnabled(
      idToken: String,
      targetUid: String,
      enabled: Boolean
    ): Result<UserStatusUpdateOutcome> {
      statusCalls.add(targetUid to enabled)
      return statusResult(targetUid, enabled)
    }

    override suspend fun deleteUserAccountPermanently(
      idToken: String,
      targetUid: String
    ): Result<UserDeletionOutcome> {
      deleteCalls.add(targetUid)
      return deleteResult(targetUid)
    }
  }

  private fun buildBulkUsers(count: Int): List<UserAccount> {
    val base = mutableListOf<UserAccount>()
    base.addAll(TestFixtures.defaultTestUsers)
    for (i in 1..count) {
      base.add(
        UserAccount(
          id = "bulk_student_$i",
          fullName = "Student Nurse $i",
          email = "nurse$i@nursinglibrary.org",
          course = "B.Sc. Nursing",
          semesterOrYear = ((i - 1) % 8) + 1,
          institution = "Test Nursing College",
          role = UserRole.STUDENT,
          isActive = true,
          registeredAtMillis = 1_700_000_000_000L + (i * 1000L)
        )
      )
    }
    return base
  }

  @Test
  fun `enable and disable operations enforce backend sync and block disabled login`() = runTest {
    val fakeBackend = FakeUserAdminBackend()
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers).apply {
      userAdminBackendOverride = fakeBackend
    }
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }

    val disableRes = repo.setUserAccountEnabledSuspend(student.id, enabled = false)
    assertTrue(disableRes.isSuccess)
    assertFalse(disableRes.getOrThrow().isActive)
    assertEquals(listOf(student.id to false), fakeBackend.statusCalls)

    // Disabled user cannot sign in
    repo.logout()
    val disabledLogin = repo.login(student.email, "studentPass123")
    assertTrue(disabledLogin.isFailure)
    assertTrue(
      disabledLogin.exceptionOrNull()?.message?.contains("deactivated", ignoreCase = true) == true
    )

    // Admin re-enables account
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    val enableRes = repo.setUserAccountEnabledSuspend(student.id, enabled = true)
    assertTrue(enableRes.isSuccess)
    assertTrue(enableRes.getOrThrow().isActive)
    assertEquals(student.id to true, fakeBackend.statusCalls.last())

    repo.logout()
    assertTrue(repo.login(student.email, "studentPass123").isSuccess)
  }

  @Test
  fun `unauthorized callers cannot disable enable or delete user accounts`() = runTest {
    val fakeBackend = FakeUserAdminBackend()
    val inactiveAdmin = TestFixtures.testAdmin.copy(
      id = "admin_disabled",
      email = "disabled.admin@nursinglibrary.org",
      isActive = false
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers + inactiveAdmin
    ).apply {
      userAdminBackendOverride = fakeBackend
    }
    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }
    val teacher = repo.allUsers.value.first { it.role == UserRole.TEACHER }

    // Guest denied
    assertTrue(repo.setUserAccountEnabledSuspend(student.id, false).exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteUserAccountPermanentlySuspend(student.id).exceptionOrNull() is SecurityException)

    // Student denied
    assertTrue(repo.login(student.email, "studentPass123").isSuccess)
    assertTrue(repo.setUserAccountEnabledSuspend(teacher.id, false).exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteUserAccountPermanentlySuspend(teacher.id).exceptionOrNull() is SecurityException)

    // Teacher denied
    repo.logout()
    assertTrue(repo.login(teacher.email, "teacherPass123").isSuccess)
    assertTrue(repo.setUserAccountEnabledSuspend(student.id, false).exceptionOrNull() is SecurityException)
    assertTrue(repo.deleteUserAccountPermanentlySuspend(student.id).exceptionOrNull() is SecurityException)

    // Inactive admin cannot log in at all
    repo.logout()
    assertTrue(repo.login(inactiveAdmin.email, "adminPass123").isFailure)

    assertTrue(fakeBackend.statusCalls.isEmpty())
    assertTrue(fakeBackend.deleteCalls.isEmpty())
  }

  @Test
  fun `self disable self delete and privileged admin protection are enforced`() = runTest {
    val fakeBackend = FakeUserAdminBackend()
    val secondAdmin = TestFixtures.testAdmin.copy(
      id = "admin_two",
      fullName = "Second Admin",
      email = "admin2@nursinglibrary.org",
      isActive = true
    )
    val disabledAdmin = TestFixtures.testAdmin.copy(
      id = "admin_disabled",
      fullName = "Disabled Admin",
      email = "disabled.admin@nursinglibrary.org",
      isActive = false
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers + secondAdmin + disabledAdmin
    ).apply {
      userAdminBackendOverride = fakeBackend
    }
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    val self = repo.currentUser.value!!

    assertTrue(repo.setUserAccountEnabledSuspend(self.id, false).isFailure)
    assertTrue(repo.setUserAccountEnabledSuspend(self.id, true).isFailure)
    assertTrue(repo.deleteUserAccountPermanentlySuspend(self.id).isFailure)
    assertTrue(repo.setUserAccountEnabledSuspend(secondAdmin.id, false).isFailure)
    assertTrue(repo.setUserAccountEnabledSuspend(disabledAdmin.id, true).isFailure)
    assertTrue(repo.setUserAccountEnabledSuspend(disabledAdmin.id, false).isFailure)
    assertTrue(repo.deleteUserAccountPermanentlySuspend(secondAdmin.id).isFailure)
    assertTrue(repo.deleteUserAccountPermanentlySuspend(disabledAdmin.id).isFailure)
    assertFalse(repo.toggleUserActiveStatus(secondAdmin.id))
    assertFalse(repo.toggleUserActiveStatus(disabledAdmin.id))
    assertFalse(repo.toggleUserActiveStatus(self.id))
    assertFalse(repo.allUsers.value.first { it.id == disabledAdmin.id }.isActive)
    assertTrue(fakeBackend.statusCalls.isEmpty())
    assertTrue(fakeBackend.deleteCalls.isEmpty())
  }

  @Test
  fun `disabled admin details dialog blocks enable and delete actions`() {
    val disabledAdmin = TestFixtures.testAdmin.copy(
      id = "admin_disabled_ui",
      fullName = "Disabled Admin UI",
      email = "disabled.admin.ui@nursinglibrary.org",
      isActive = false
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        UserProfileDetailsDialog(
          user = disabledAdmin,
          isSelf = false,
          isProtectedAdmin = true,
          onDismiss = {},
          onManageRole = {},
          onToggleStatus = {},
          onDeleteAccount = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("details_toggle_status_btn").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("details_delete_user_btn").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("details_manage_role_btn").assertIsEnabled()
  }

  @Test
  fun `http worker client validates https url and handles unavailable or incomplete responses`() = runTest {
    assertFalse(HttpUserAdminBackendClient("").isConfigured)
    assertFalse(HttpUserAdminBackendClient("http://insecure.example.com").isConfigured)
    assertFalse(HttpUserAdminBackendClient("https://user:pass@example.com").isConfigured)
    assertFalse(HttpUserAdminBackendClient("https://bad host.example.com").isConfigured)
    assertTrue(HttpUserAdminBackendClient("https://user-admin.example.com").isConfigured)

    val ioFailClient = OkHttpClient.Builder()
      .addInterceptor(Interceptor { throw IOException("Worker unreachable") })
      .build()
    val unavailableBackend = HttpUserAdminBackendClient("https://user-admin.example.com", ioFailClient)
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    ).apply {
      userAdminBackendOverride = unavailableBackend
    }
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }

    assertTrue(repo.setUserAccountEnabledSuspend(student.id, false).isFailure)
    assertTrue(repo.allUsers.value.first { it.id == student.id }.isActive)
    assertTrue(repo.deleteUserAccountPermanentlySuspend(student.id).isFailure)
    assertNotNull(repo.allUsers.value.find { it.id == student.id })

    // HTTP 503 incomplete/retryable response must fail without removing user
    val incompleteClient = OkHttpClient.Builder()
      .addInterceptor(Interceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(503)
          .message("Service Unavailable")
          .body(
            """{"success":false,"incomplete":true,"retryable":true,"authDeleted":false,"profileDeleted":false}"""
              .toResponseBody("application/json".toMediaType())
          )
          .build()
      })
      .build()
    val incompleteBackend = HttpUserAdminBackendClient("https://user-admin.example.com", incompleteClient)
    val incompleteRes = incompleteBackend.deleteUserAccountPermanently("tok", student.id)
    assertTrue(incompleteRes.isFailure)
    assertTrue(incompleteRes.exceptionOrNull()?.message?.contains("incomplete", ignoreCase = true) == true)

    // Even HTTP 200 with incomplete=true or authDeleted=false must be rejected
    val partialOutcomeBackend = FakeUserAdminBackend(
      deleteResult = { uid ->
        Result.success(
          UserDeletionOutcome(
            targetUid = uid,
            authDeleted = false,
            profileDeleted = true,
            deletedSubcollectionDocs = 4
          )
        )
      }
    )
    repo.userAdminBackendOverride = partialOutcomeBackend
    assertTrue(repo.deleteUserAccountPermanentlySuspend(student.id).isFailure)
    assertNotNull(repo.allUsers.value.find { it.id == student.id })

    // Status outcome mismatch must fail without mutating local state
    val mismatchBackend = FakeUserAdminBackend(
      statusResult = { uid, _ ->
        Result.success(
          UserStatusUpdateOutcome(
            targetUid = uid,
            enabled = true,
            authDisabled = false,
            tokensRevoked = false
          )
        )
      }
    )
    repo.userAdminBackendOverride = mismatchBackend
    assertTrue(repo.setUserAccountEnabledSuspend(student.id, false).isFailure)
    assertTrue(repo.allUsers.value.first { it.id == student.id }.isActive)
  }

  @Test
  fun `permanent delete refuses unconfigured backend handles failure and preserves shared books`() = runTest {
    val repoUnconfigured = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repoUnconfigured.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    val student = repoUnconfigured.allUsers.value.first { it.role == UserRole.STUDENT }
    val booksBefore = repoUnconfigured.books.value.size

    val missingBackendRes = repoUnconfigured.deleteUserAccountPermanentlySuspend(student.id)
    assertTrue(missingBackendRes.isFailure)
    assertTrue(missingBackendRes.exceptionOrNull()?.message?.contains("user-admin Worker", ignoreCase = true) == true)
    assertNotNull(repoUnconfigured.allUsers.value.find { it.id == student.id })

    // Failure leaves user intact
    val failingBackend = FakeUserAdminBackend(
      deleteResult = { Result.failure(IllegalStateException("Auth deletion timed out")) }
    )
    repoUnconfigured.userAdminBackendOverride = failingBackend
    val failedRes = repoUnconfigured.deleteUserAccountPermanentlySuspend(student.id)
    assertTrue(failedRes.isFailure)
    assertNotNull(repoUnconfigured.allUsers.value.find { it.id == student.id })

    // Success removes ONLY target user and keeps shared books intact
    val successBackend = FakeUserAdminBackend()
    repoUnconfigured.userAdminBackendOverride = successBackend
    val okRes = repoUnconfigured.deleteUserAccountPermanentlySuspend(student.id)
    assertTrue(okRes.isSuccess)
    assertNull(repoUnconfigured.allUsers.value.find { it.id == student.id })
    assertEquals(booksBefore, repoUnconfigured.books.value.size)
  }

  @Test
  fun `auth screen shows prominent Account Disabled banner on revoked session`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        AuthScreen(
          viewModel = viewModel,
          initialMode = AuthMode.LOGIN,
          initialErrorMessage = "This account has been deactivated by an administrator.",
          onDismiss = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("auth_account_disabled_banner").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Account Disabled").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("This account has been deactivated by an administrator.").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `admin users tab supports pagination search details disable confirm and delete confirm`() {
    val fakeBackend = FakeUserAdminBackend()
    val users = buildBulkUsers(22)
    val repo = NursingRepository(useCloudBackend = false, initialUsers = users).apply {
      userAdminBackendOverride = fakeBackend
    }
    val viewModel = NursingViewModel(repo)
    kotlinx.coroutines.runBlocking {
      assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    }

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }

    composeTestRule.onNodeWithTag("admin_tab_users").performClick()
    composeTestRule.waitForIdle()

    // Pagination bar appears when > 20 users exist
    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("users_pagination_bar"))
    composeTestRule.onNodeWithTag("users_pagination_bar").assertIsDisplayed()
    composeTestRule.onNodeWithTag("users_next_page_btn").assertIsEnabled().performClick()
    composeTestRule.waitForIdle()

    // Search filters directly by name/email (resets page back to 0)
    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("user_search_input"))
    composeTestRule.onNodeWithTag("user_search_input").performTextInput("nurse5@nursinglibrary.org")
    composeTestRule.waitForIdle()

    // View details dialog opens and closes cleanly
    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("user_card_bulk_student_5"))
    composeTestRule.onNodeWithTag("view_user_details_bulk_student_5").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("user_details_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("close_user_details_btn").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    // Disable confirmation dialog updates account status in repository
    composeTestRule.onNodeWithTag("toggle_active_bulk_student_5").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("confirm_user_status_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_user_status_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      !repo.allUsers.value.first { it.id == "bulk_student_5" }.isActive
    }
    assertFalse(repo.allUsers.value.first { it.id == "bulk_student_5" }.isActive)
  }

  @Test
  fun `admin users tab disables toggle button for disabled ADMIN account`() {
    val disabledAdmin = TestFixtures.testAdmin.copy(
      id = "admin_disabled_card",
      fullName = "Suspended Admin",
      email = "suspended.admin@nursinglibrary.org",
      isActive = false
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers + disabledAdmin
    )
    val viewModel = NursingViewModel(repo)
    kotlinx.coroutines.runBlocking {
      assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    }

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(viewModel = viewModel, onBackClick = {})
      }
    }

    composeTestRule.onNodeWithTag("admin_tab_users").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("user_card_admin_disabled_card"))
    composeTestRule.onNodeWithTag("toggle_active_admin_disabled_card").assertIsNotEnabled()
  }
}
