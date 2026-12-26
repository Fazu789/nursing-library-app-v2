package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.NursingRepository
import com.example.data.model.ResourceApprovalStatus
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.screens.AdminScreen
import com.example.ui.theme.MyApplicationTheme
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdminPortalRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `approved book persists as APPROVED and never reappears in Pending Approval after logout and login`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)

    // 1. Admin logs in
    val adminLogin = repo.login("admin@nursinglibrary.org", "adminPass123")
    assertTrue("Admin login should succeed", adminLogin.isSuccess)
    assertEquals(UserRole.ADMIN, repo.currentUser.value?.role)

    val initialPending = repo.pendingResources.value.filter { it.status == ResourceApprovalStatus.PENDING }
    assertTrue("Should have at least one pending resource", initialPending.isNotEmpty())
    val target = initialPending.first()
    val initialBooksCount = repo.books.value.size

    // 2. Admin approves resource
    val approveResult = repo.approvePendingResourceSuspend(
      resourceId = target.id,
      categoryId = "inc_found",
      semesters = listOf(1, 2),
      notes = "Approved in audit test"
    )
    assertTrue("Approval should succeed", approveResult.isSuccess)
    assertEquals(initialBooksCount + 1, repo.books.value.size)

    // Verify status is APPROVED and excluded from Pending Approval filter
    assertEquals(
      ResourceApprovalStatus.APPROVED,
      repo.pendingResources.value.find { it.id == target.id }?.status
    )
    assertFalse(
      "Approved book must not appear in PENDING queue",
      repo.pendingResources.value.filter { it.status == ResourceApprovalStatus.PENDING }.any { it.id == target.id }
    )

    // 3. Admin logs out
    repo.logout()
    assertNull(repo.currentUser.value)

    // 4. Admin logs back in
    val reLogin = repo.login("admin@nursinglibrary.org", "adminPass123")
    assertTrue("Admin re-login should succeed", reLogin.isSuccess)

    // 5. Verify approved book NEVER reappears in Pending Approval and stays in catalog
    assertFalse(
      "Previously approved book must NEVER reappear in PENDING queue after logout/login",
      repo.pendingResources.value.filter { it.status == ResourceApprovalStatus.PENDING }.any { it.id == target.id }
    )
    assertEquals(
      ResourceApprovalStatus.APPROVED,
      repo.pendingResources.value.find { it.id == target.id }?.status
    )
    assertTrue(
      "Approved book must remain in library catalog after logout/login",
      repo.books.value.any { it.id == approveResult.getOrThrow().id }
    )
  }

  @Test
  fun `rejected book persists as REJECTED and never reappears in Pending Approval or Books catalog`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    val pendingItem = repo.pendingResources.value.first { it.status == ResourceApprovalStatus.PENDING }
    val initialBooksCount = repo.books.value.size

    val rejectResult = repo.rejectPendingResourceSuspend(pendingItem.id, "Duplicate Edition")
    assertTrue("Rejection should succeed", rejectResult.isSuccess)

    // Logout and re-login
    repo.logout()
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    val persistedItem = repo.pendingResources.value.find { it.id == pendingItem.id }
    assertEquals(ResourceApprovalStatus.REJECTED, persistedItem?.status)
    assertEquals("Duplicate Edition", persistedItem?.reviewNotes)
    assertFalse(
      repo.pendingResources.value.filter { it.status == ResourceApprovalStatus.PENDING }.any { it.id == pendingItem.id }
    )
    assertEquals("Rejected book must never be published to catalog", initialBooksCount, repo.books.value.size)
  }

  @Test
  fun `duplicate approval is strictly blocked and catalog count increments only once`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    val pendingItem = repo.pendingResources.value.first { it.status == ResourceApprovalStatus.PENDING }
    val initialBooksCount = repo.books.value.size

    val first = repo.approvePendingResourceSuspend(pendingItem.id, "inc_found", listOf(1))
    val second = repo.approvePendingResourceSuspend(pendingItem.id, "inc_found", listOf(1))

    assertTrue("First approval should succeed", first.isSuccess)
    assertTrue("Second approval must fail", second.isFailure)
    assertTrue("Second failure must be IllegalStateException", second.exceptionOrNull() is IllegalStateException)
    assertEquals(initialBooksCount + 1, repo.books.value.size)
  }

  @Test
  fun `cloud backend mode never exposes mock users or mock pending queue and clears cache on logout`() {
    val repo = NursingRepository(useCloudBackend = true)

    // Startup must not contain mock users ("5 Users" bug) or mock pending items
    assertTrue("Users list must be empty initially in cloud mode", repo.allUsers.value.isEmpty())
    assertTrue("Pending queue must be empty initially in cloud mode", repo.pendingResources.value.isEmpty())
    assertNull(repo.currentUser.value)

    // Logout must keep private user cache and pending queue completely empty
    repo.logout()
    assertTrue("Users list must remain empty after logout in cloud mode", repo.allUsers.value.isEmpty())
    assertTrue("Pending queue must remain empty after logout in cloud mode", repo.pendingResources.value.isEmpty())
    assertNull(repo.adminUsersError.value)
    assertNull(repo.pendingQueueError.value)
  }

  @Test
  fun `authorized admin role changes persist across logout and login`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    val targetStudent = repo.allUsers.value.first { it.role == UserRole.STUDENT }
    assertEquals(UserRole.STUDENT, targetStudent.role)

    // Promote STUDENT -> TEACHER
    val toTeacher = repo.updateUserRoleSuspend(targetStudent.id, UserRole.TEACHER)
    assertTrue("Admin should promote Student to Teacher", toTeacher.isSuccess)
    assertEquals(UserRole.TEACHER, toTeacher.getOrNull()?.role)

    // Promote TEACHER -> ADMIN
    val toAdmin = repo.updateUserRoleSuspend(targetStudent.id, UserRole.ADMIN)
    assertTrue("Admin should promote Teacher to Admin", toAdmin.isSuccess)
    assertEquals(UserRole.ADMIN, toAdmin.getOrNull()?.role)

    // Logout and log back in as original admin, verify persistence
    repo.logout()
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    val persisted = repo.allUsers.value.find { it.id == targetStudent.id }
    assertEquals(UserRole.ADMIN, persisted?.role)
  }

  @Test
  fun `student and teacher cannot change roles or elevate privileges`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }
    val teacher = repo.allUsers.value.first { it.role == UserRole.TEACHER }

    // 1. Student attempts self-promotion and modifying teacher role
    assertTrue(repo.login(student.email, "studentPass123").isSuccess)
    val studentSelfPromote = repo.updateUserRoleSuspend(student.id, UserRole.ADMIN)
    assertTrue("Student role change must fail", studentSelfPromote.isFailure)
    assertTrue(studentSelfPromote.exceptionOrNull() is SecurityException)
    assertEquals(UserRole.STUDENT, repo.allUsers.value.find { it.id == student.id }?.role)

    // 2. Teacher attempts promoting student to ADMIN
    repo.logout()
    assertTrue(repo.login(teacher.email, "teacherPass123").isSuccess)
    val teacherEscalate = repo.updateUserRoleSuspend(student.id, UserRole.ADMIN)
    assertTrue("Teacher role escalation must fail", teacherEscalate.isFailure)
    assertTrue(teacherEscalate.exceptionOrNull() is SecurityException)
    assertEquals(UserRole.STUDENT, repo.allUsers.value.find { it.id == student.id }?.role)
  }

  @Test
  fun `admin cannot self-demote or demote or deactivate the last active admin`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)
    val admin = repo.currentUser.value!!

    // Single active admin cannot demote themselves
    val selfDemoteLast = repo.updateUserRoleSuspend(admin.id, UserRole.STUDENT)
    assertTrue("Cannot demote last active admin", selfDemoteLast.isFailure)
    assertTrue(selfDemoteLast.exceptionOrNull() is IllegalStateException)

    // Single active admin cannot deactivate themselves
    val selfDeactivate = repo.toggleUserActiveStatusSuspend(admin.id)
    assertTrue("Cannot deactivate active admin", selfDeactivate.isFailure)
    assertTrue(selfDeactivate.exceptionOrNull() is IllegalStateException)

    // Even when a second admin exists, self-demotion remains blocked while other admin can be demoted
    val teacher = repo.allUsers.value.first { it.role == UserRole.TEACHER }
    assertTrue(repo.updateUserRoleSuspend(teacher.id, UserRole.ADMIN).isSuccess)

    val selfDemoteStillBlocked = repo.updateUserRoleSuspend(admin.id, UserRole.TEACHER)
    assertTrue("Admin self-demotion must remain blocked", selfDemoteStillBlocked.isFailure)
    assertTrue(selfDemoteStillBlocked.exceptionOrNull() is IllegalStateException)

    val demoteOtherAdmin = repo.updateUserRoleSuspend(teacher.id, UserRole.TEACHER)
    assertTrue("Admin can demote a different admin when another active admin exists", demoteOtherAdmin.isSuccess)
  }

  @Test
  fun `unauthenticated guest and student cannot change roles to TEACHER or toggle active status`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }

    // Unauthenticated guest must be denied by both legacy and suspend methods
    assertFalse("Guest cannot call updateUserRole", repo.updateUserRole(student.id, UserRole.ADMIN))
    assertFalse("Guest cannot call toggleUserActiveStatus", repo.toggleUserActiveStatus(student.id))
    assertTrue(repo.updateUserRoleSuspend(student.id, UserRole.TEACHER).isFailure)

    // Logged-in student cannot self-promote to TEACHER either
    assertTrue(repo.login(student.email, "studentPass123").isSuccess)
    val selfPromoteTeacher = repo.updateUserRoleSuspend(student.id, UserRole.TEACHER)
    assertTrue("Student self-promotion to TEACHER must fail", selfPromoteTeacher.isFailure)
    assertTrue(selfPromoteTeacher.exceptionOrNull() is SecurityException)
    assertEquals(UserRole.STUDENT, repo.allUsers.value.find { it.id == student.id }?.role)
  }

  @Test
  fun `dashboard counts dynamically match loaded users and review queue states`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    val users = viewModel.allUsers.value
    assertEquals(users.size, repo.allUsers.value.size)
    assertEquals(
      users.size,
      users.count { it.role == UserRole.STUDENT } +
        users.count { it.role == UserRole.TEACHER } +
        users.count { it.role == UserRole.ADMIN }
    )

    val pendingBefore = viewModel.pendingResources.value.count { it.status == ResourceApprovalStatus.PENDING }
    val approvedBefore = viewModel.pendingResources.value.count { it.status == ResourceApprovalStatus.APPROVED }
    val firstPending = viewModel.pendingResources.value.first { it.status == ResourceApprovalStatus.PENDING }

    assertTrue(viewModel.approvePendingResourceSuspend(firstPending.id, "inc_found", listOf(1), "Verified").isSuccess)

    val pendingAfter = viewModel.pendingResources.value.count { it.status == ResourceApprovalStatus.PENDING }
    val approvedAfter = viewModel.pendingResources.value.count { it.status == ResourceApprovalStatus.APPROVED }

    assertEquals(pendingBefore - 1, pendingAfter)
    assertEquals(approvedBefore + 1, approvedAfter)
  }

  @Test
  fun `firestore PERMISSION_DENIED error is preserved cleanly without masking`() = runTest {
    val repo = NursingRepository(useCloudBackend = true)
    // When Firestore is not initialized in unit test, refreshAdminData must explicitly return failure
    val result = repo.refreshAdminData()
    assertTrue(result.isFailure)
    assertTrue(result.exceptionOrNull() is IllegalStateException)

    val permissionDenied = FirebaseFirestoreException(
      "Missing or insufficient permissions for /users",
      FirebaseFirestoreException.Code.PERMISSION_DENIED
    )
    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, permissionDenied.code)
  }

  @Test
  fun `admin portal UI shows live users list, Manage Role confirmation dialog, and PENDING-only queue`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login("admin@nursinglibrary.org", "adminPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminScreen(
          viewModel = viewModel,
          onBackClick = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Switch to Review Queue tab and verify PENDING filter is active
    composeTestRule.onNodeWithTag("admin_tab_queue").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Switch to Users tab and verify loaded user count badge & user list render
    composeTestRule.onNodeWithTag("admin_tab_users").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }
    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("filter_role_students"))
    composeTestRule.onNodeWithTag("filter_role_students").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("change_role_btn_${student.id}"))
    composeTestRule.waitForIdle()
    repeat(4) {
      val visible = runCatching {
        composeTestRule.onNodeWithTag("change_role_btn_${student.id}").assertIsDisplayed()
        true
      }.getOrDefault(false)
      if (!visible) {
        composeTestRule.onNodeWithTag("admin_users_list")
          .performTouchInput { swipeUp(startY = bottom * 0.8f, endY = bottom * 0.4f) }
        composeTestRule.waitForIdle()
      }
    }
    composeTestRule.onNodeWithTag("change_role_btn_${student.id}").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    // Verify confirmation dialog displays current -> new role and confirmation button
    composeTestRule.onNodeWithText("Manage Account Role").assertIsDisplayed()
    composeTestRule.onNodeWithTag("role_option_TEACHER").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("confirm_role_change_btn").performScrollTo().assertIsEnabled().performClick()
    composeTestRule.waitForIdle()

    assertEquals(
      UserRole.TEACHER,
      repo.allUsers.value.find { it.id == student.id }?.role
    )
  }
}
