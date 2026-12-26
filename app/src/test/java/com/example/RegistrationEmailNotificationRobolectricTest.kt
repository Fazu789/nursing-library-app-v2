package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppPreferences
import com.example.data.HttpRegistrationNotificationDispatcher
import com.example.data.NursingRepository
import com.example.data.RegistrationNotificationDispatcher
import com.example.data.RegistrationNotificationPayload
import com.example.data.RegistrationNotificationResult
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RegistrationEmailNotificationRobolectricTest {

  private class FakeRegistrationNotificationDispatcher(
    private val behavior: (RegistrationNotificationPayload, Int) -> RegistrationNotificationResult = { payload, _ ->
      RegistrationNotificationResult.Delivered(
        notificationId = payload.notificationId,
        deduplicated = false,
        providerMessageId = "msg-${payload.uid}"
      )
    }
  ) : RegistrationNotificationDispatcher {
    val dispatchedPayloads = mutableListOf<RegistrationNotificationPayload>()
    var callCount: Int = 0

    override suspend fun notifyNewRegistration(
      payload: RegistrationNotificationPayload,
      firebaseIdToken: String?
    ): RegistrationNotificationResult {
      callCount += 1
      dispatchedPayloads.add(payload)
      return behavior(payload, callCount)
    }
  }

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    AppPreferences.init(context)
    AppPreferences.clearRegistrationNotificationStateForTesting()
  }

  @Test
  fun `1 successful new student registration dispatches exactly one notification with all required fields and no sensitive credentials`() {
    val fakeDispatcher = FakeRegistrationNotificationDispatcher()
    val repo = NursingRepository(
      useCloudBackend = false,
      registrationNotificationDispatcher = fakeDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )

    val secretPassword = "SuperSecretPassword!99"
    val regResult = repo.registerUser(
      fullName = "Ananya Verma",
      email = "ananya.verma@nursing.edu",
      pass = secretPassword,
      confirmPass = secretPassword,
      course = "B.Sc. Nursing (INC Curriculum)",
      institution = "AIIMS College of Nursing",
      semesterOrYear = 3,
      requestedRole = UserRole.STUDENT
    )

    assertTrue("Student registration must succeed", regResult.isSuccess)
    val account = regResult.getOrThrow()

    assertEquals("Must dispatch exactly 1 notification", 1, fakeDispatcher.callCount)
    val payload = fakeDispatcher.dispatchedPayloads.single()
    assertEquals(account.id, payload.uid)
    assertEquals("Ananya Verma", payload.fullName)
    assertEquals("ananya.verma@nursing.edu", payload.email)
    assertEquals("Student", payload.roleLabel)
    assertEquals("B.Sc. Nursing (INC Curriculum)", payload.course)
    assertEquals(3, payload.semesterOrYear)
    assertEquals("Semester 3", payload.formattedSemesterOrYear)
    assertEquals("AIIMS College of Nursing", payload.institution)
    assertTrue(payload.registrationDateTime.isNotBlank())
    assertEquals("indobond345@gmail.com", payload.recipientEmail)

    val summaryBody = payload.buildSummaryBody()
    assertTrue(summaryBody.contains("Ananya Verma"))
    assertTrue(summaryBody.contains("ananya.verma@nursing.edu"))
    assertTrue(summaryBody.contains("Student"))
    assertTrue(summaryBody.contains("B.Sc. Nursing (INC Curriculum)"))
    assertTrue(summaryBody.contains("Semester 3"))
    assertTrue(summaryBody.contains("AIIMS College of Nursing"))
    assertTrue(summaryBody.contains(payload.registrationDateTime))
    assertFalse("Notification body must never contain password", summaryBody.contains(secretPassword))

    val log = repo.adminNotificationLogs.value.firstOrNull { it.uid == account.id }
    assertNotNull(log)
    assertEquals("DELIVERED", log?.status)
    assertEquals("reg_${account.id}", log?.id)
    assertTrue(AppPreferences.isRegistrationNotificationDelivered(account.id))
  }

  @Test
  fun `2 successful new teacher registration dispatches exactly one notification with teacher role`() {
    val fakeDispatcher = FakeRegistrationNotificationDispatcher()
    val repo = NursingRepository(
      useCloudBackend = false,
      registrationNotificationDispatcher = fakeDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )

    val regResult = repo.registerUser(
      fullName = "Prof. Rajeshwari Nair",
      email = "rajeshwari.nair@nursingedu.org",
      pass = "TeacherPass#2026",
      confirmPass = "TeacherPass#2026",
      course = "M.Sc. Medical-Surgical Nursing",
      institution = "CMC Vellore College of Nursing",
      semesterOrYear = 1,
      requestedRole = UserRole.TEACHER
    )

    assertTrue("Teacher registration must succeed", regResult.isSuccess)
    assertEquals(1, fakeDispatcher.callCount)
    val payload = fakeDispatcher.dispatchedPayloads.single()
    assertEquals("Teacher/Educator", payload.roleLabel)
    assertEquals("Prof. Rajeshwari Nair", payload.fullName)
    assertEquals("CMC Vellore College of Nursing", payload.institution)
    assertEquals("indobond345@gmail.com", payload.recipientEmail)
  }

  @Test
  fun `3 existing user login sends zero registration email notifications`() {
    val existingStudent = UserAccount(
      id = "uid_existing_login_1",
      email = "existing.student@nursing.edu",
      fullName = "Existing Scholar",
      role = UserRole.STUDENT,
      course = "B.Sc. Nursing",
      institution = "Government Nursing College",
      semesterOrYear = 4,
      isActive = true
    )
    val fakeDispatcher = FakeRegistrationNotificationDispatcher()
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(existingStudent),
      registrationNotificationDispatcher = fakeDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )

    val loginRes = repo.login("existing.student@nursing.edu", "password123")
    assertTrue("Existing user login should succeed", loginRes.isSuccess)
    assertEquals("Existing user login must trigger 0 email notifications", 0, fakeDispatcher.callCount)
    assertTrue(repo.adminNotificationLogs.value.isEmpty())
  }

  @Test
  fun `4 unauthenticated startup and logout send zero registration email notifications`() {
    val fakeDispatcher = FakeRegistrationNotificationDispatcher()
    val repo = NursingRepository(
      useCloudBackend = false,
      registrationNotificationDispatcher = fakeDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )
    val viewModel = NursingViewModel(repo)

    viewModel.logout()

    assertTrue(viewModel.startupAuthState.value is com.example.ui.StartupAuthState.Unauthenticated)
    assertEquals("Unauthenticated/logout flow must trigger 0 email notifications", 0, fakeDispatcher.callCount)
    assertTrue(repo.adminNotificationLogs.value.isEmpty())
  }

  @Test
  fun `5 profile update sends zero registration email notifications`() = runBlocking {
    val existingStudent = UserAccount(
      id = "uid_profile_edit_1",
      email = "scholar.edit@nursing.edu",
      fullName = "Original Name",
      role = UserRole.STUDENT,
      course = "B.Sc. Nursing",
      institution = "Nursing Institute",
      semesterOrYear = 2,
      isActive = true
    )
    val fakeDispatcher = FakeRegistrationNotificationDispatcher()
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(existingStudent),
      registrationNotificationDispatcher = fakeDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )

    assertTrue(repo.login("scholar.edit@nursing.edu", "password123").isSuccess)

    val updateRes = repo.updateUserProfile(
      fullName = "Updated Scholar Name",
      institution = "Updated College of Nursing",
      course = "B.Sc. Nursing (INC Revised)",
      semesterOrYear = 5
    )

    assertTrue("Profile update must succeed", updateRes.isSuccess)
    assertEquals("Profile update must trigger 0 registration email notifications", 0, fakeDispatcher.callCount)
  }

  @Test
  fun `6 duplicate registration and retry prevention sends at most one email per UID`() = runBlocking {
    val fakeDispatcher = FakeRegistrationNotificationDispatcher()
    val repo = NursingRepository(
      useCloudBackend = false,
      registrationNotificationDispatcher = fakeDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )

    val firstReg = repo.registerUser(
      fullName = "Priya Menon",
      email = "priya.menon@nursing.edu",
      pass = "pass123456",
      confirmPass = "pass123456",
      course = "B.Sc. Nursing",
      institution = "Kerala Nursing College",
      semesterOrYear = 6,
      requestedRole = UserRole.STUDENT
    )
    assertTrue(firstReg.isSuccess)
    val uid = firstReg.getOrThrow().id
    assertEquals(1, fakeDispatcher.callCount)

    // Duplicate registration attempt for same email is rejected and sends 0 additional emails
    val duplicateReg = repo.registerUser(
      fullName = "Priya Menon",
      email = "priya.menon@nursing.edu",
      pass = "pass123456",
      confirmPass = "pass123456",
      course = "B.Sc. Nursing",
      institution = "Kerala Nursing College",
      semesterOrYear = 6,
      requestedRole = UserRole.STUDENT
    )
    assertTrue(duplicateReg.isFailure)
    assertEquals(1, fakeDispatcher.callCount)

    // Explicit retry after DELIVERED must be deduplicated cleanly with 0 additional calls
    val redundantRetry = repo.retryRegistrationNotificationSuspend(uid)
    assertTrue(redundantRetry is RegistrationNotificationResult.Delivered)
    assertTrue((redundantRetry as RegistrationNotificationResult.Delivered).deduplicated)
    assertEquals("Already-delivered UID must never be dispatched twice", 1, fakeDispatcher.callCount)
  }

  @Test
  fun `7 email delivery failure does not block registration and supports safe retry without duplicates`() = runBlocking {
    val fakeDispatcher = FakeRegistrationNotificationDispatcher { payload, attempt ->
      if (attempt == 1) {
        RegistrationNotificationResult.Failed("Temporary 503 email provider outage", retryable = true)
      } else {
        RegistrationNotificationResult.Delivered(
          notificationId = payload.notificationId,
          deduplicated = false,
          providerMessageId = "msg-retry-ok"
        )
      }
    }
    val repo = NursingRepository(
      useCloudBackend = false,
      registrationNotificationDispatcher = fakeDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )

    // Registration MUST still succeed even when email provider fails
    val regResult = repo.registerUser(
      fullName = "Rohan Kulkarni",
      email = "rohan.k@nursing.edu",
      pass = "securePass99",
      confirmPass = "securePass99",
      course = "B.Sc. Nursing",
      institution = "Pune College of Nursing",
      semesterOrYear = 4,
      requestedRole = UserRole.STUDENT
    )
    assertTrue("Registration must NEVER fail when email delivery fails", regResult.isSuccess)
    val uid = regResult.getOrThrow().id
    assertEquals(1, fakeDispatcher.callCount)

    val failedLog = repo.adminNotificationLogs.value.first { it.uid == uid }
    assertEquals("FAILED", failedLog.status)
    assertTrue(failedLog.lastError?.contains("503") == true)
    assertTrue(AppPreferences.getPendingRetryRegistrationUids().contains(uid))
    assertFalse(AppPreferences.isRegistrationNotificationDelivered(uid))

    // Safe retry succeeds and transitions FAILED -> DELIVERED
    val retryResult = repo.retryRegistrationNotificationSuspend(uid)
    assertTrue(retryResult is RegistrationNotificationResult.Delivered)
    assertEquals(2, fakeDispatcher.callCount)

    val deliveredLog = repo.adminNotificationLogs.value.first { it.uid == uid }
    assertEquals("DELIVERED", deliveredLog.status)
    assertEquals(2, deliveredLog.attemptCount)
    assertTrue(AppPreferences.isRegistrationNotificationDelivered(uid))
    assertFalse(AppPreferences.getPendingRetryRegistrationUids().contains(uid))

    // Another retry after DELIVERED is safely ignored (zero duplicates)
    val thirdAttempt = repo.retryRegistrationNotificationSuspend(uid)
    assertTrue(thirdAttempt is RegistrationNotificationResult.Delivered)
    assertTrue((thirdAttempt as RegistrationNotificationResult.Delivered).deduplicated)
    assertEquals(2, fakeDispatcher.callCount)
  }

  @Test
  fun `8 unconfigured server endpoint never blocks registration and honestly reports NOT_CONFIGURED`() {
    val unconfiguredDispatcher = HttpRegistrationNotificationDispatcher(
      endpointUrlProvider = { "" }
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      registrationNotificationDispatcher = unconfiguredDispatcher,
      notificationCoroutineDispatcher = Dispatchers.Unconfined
    )

    val regResult = repo.registerUser(
      fullName = "Sneha Patel",
      email = "sneha.patel@nursing.edu",
      pass = "pass123456",
      confirmPass = "pass123456",
      course = "B.Sc. Nursing",
      institution = "Gujarat Nursing College",
      semesterOrYear = 2,
      requestedRole = UserRole.STUDENT
    )

    assertTrue("Registration must succeed when email worker endpoint is unconfigured", regResult.isSuccess)
    val uid = regResult.getOrThrow().id
    val log = repo.adminNotificationLogs.value.first { it.uid == uid }
    assertEquals("NOT_CONFIGURED", log.status)
    assertFalse("Must never falsely mark unconfigured delivery as delivered", AppPreferences.isRegistrationNotificationDelivered(uid))
  }
}
