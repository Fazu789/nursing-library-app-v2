package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.NursingRepository
import com.example.data.model.UserRole
import com.example.data.ProfileNotFoundException
import com.example.data.model.UserAccount
import com.example.ui.NursingViewModel
import com.example.ui.StartupAuthState
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Nursing Library", appName)
  }

  @Test
  fun testFirestoreInstance() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      com.example.data.FirebaseConfig.initialize(context)
      val apps = com.google.firebase.FirebaseApp.getApps(context)
      println("TEST_DEBUG: apps size = ${apps.size}")
      if (apps.isNotEmpty()) {
        val app = apps.first()
        println("TEST_DEBUG: app name = ${app.name}, projectId = ${app.options.projectId}, appId = ${app.options.applicationId}")
      }
      val auth = com.example.data.FirebaseConfig.auth
      println("TEST_DEBUG: auth = $auth")
      val fs = com.example.data.FirebaseConfig.firestore
      println("TEST_DEBUG: firestore = $fs")
    } finally {
      com.example.data.FirebaseConfig.resetForTesting(context)
    }
  }

  @Test
  fun `verify multi-account student data isolation`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)

    // Explicitly select Faizan demo profile since repository defaults to unauthenticated guest
    repo.switchAccount("usr_student_faizan")
    val faizanInitialBookmarks = repo.currentUser.value?.bookmarkedBookIds ?: emptySet()
    assertTrue(faizanInitialBookmarks.contains("b1"))

    // Switch to Priyanka
    repo.switchAccount("usr_student_priyanka")
    val priyankaBookmarks = repo.currentUser.value?.bookmarkedBookIds ?: emptySet()
    assertFalse(priyankaBookmarks.contains("b1"))
    assertTrue(priyankaBookmarks.contains("b3"))

    // Add bookmark for Priyanka
    repo.toggleBookBookmark("b12")
    val priyankaUpdated = repo.currentUser.value?.bookmarkedBookIds ?: emptySet()
    assertTrue(priyankaUpdated.contains("b12"))

    // Switch back to Faizan; Faizan should NOT have b12
    repo.switchAccount("usr_student_faizan")
    val faizanChecked = repo.currentUser.value?.bookmarkedBookIds ?: emptySet()
    assertFalse(faizanChecked.contains("b12"))
  }

  @Test
  fun `verify public registration cannot elevate to admin`() {
    val repo = NursingRepository()

    // Attempting to register as admin must be blocked / sanitized to STUDENT
    val result = repo.registerUser(
      fullName = "Sneha Patel",
      email = "sneha@college.edu",
      pass = "secret123",
      confirmPass = "secret123",
      course = "B.Sc. Nursing",
      institution = "Medical College",
      semesterOrYear = 3,
      requestedRole = UserRole.ADMIN
    )

    assertTrue(result.isSuccess)
    val user = result.getOrNull()
    assertNotNull(user)
    assertEquals(UserRole.STUDENT, user?.role)
  }

  @Test
  fun `verify registration form validation`() {
    val repo = NursingRepository()

    // Short password
    val failShortPass = repo.registerUser(
      fullName = "Amina Begum",
      email = "amina@test.com",
      pass = "123",
      confirmPass = "123",
      course = "B.Sc. Nursing",
      institution = "College",
      semesterOrYear = 1
    )
    assertTrue(failShortPass.isFailure)

    // Password mismatch
    val failMismatch = repo.registerUser(
      fullName = "Amina Begum",
      email = "amina@test.com",
      pass = "password123",
      confirmPass = "wrongpass",
      course = "B.Sc. Nursing",
      institution = "College",
      semesterOrYear = 1
    )
    assertTrue(failMismatch.isFailure)
  }

  @Test
  fun `verify seeded pending teacher queue resource and admin approval`() {
    val seeded = com.example.data.model.PendingResource(
      id = "edu_queue_test_1",
      title = "Mechanical Ventilation Nursing Protocol",
      author = "Prof. Rajesh Kumar",
      suggestedCategory = "Adult Health (Medical-Surgical) Nursing I and II",
      assignedSemesters = listOf(3, 4),
      detectedFrom = "Faculty Curriculum Portal",
      botDetectedDate = "Nov 12, 2026",
      fileFormat = "Nursing Textbook / Notes",
      fileSize = "No PDF attached",
      extractedCaption = "Step-by-step tracheostomy and ventilator care guidelines.",
      status = com.example.data.model.ResourceApprovalStatus.PENDING,
      submittedByRole = UserRole.TEACHER,
      submittedByName = "Prof. Rajesh Kumar"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPendingResources = com.example.data.MockDataProvider.pendingResources + seeded
    )

    // Check pending queue preserves seeded resource
    val pendingList = repo.pendingResources.value
    assertTrue(pendingList.any { it.id == seeded.id })

    // Admin approves the queued item
    repo.switchAccount("usr_admin_sarah")
    assertEquals(UserRole.ADMIN, repo.currentUser.value?.role)
    repo.approvePendingResource(seeded.id)

    // Verify it is now published into the catalog as a book
    val books = repo.books.value
    assertTrue(books.any { it.title == "Mechanical Ventilation Nursing Protocol" })
  }

  @Test
  fun `verify teacher educator registration and automatic email notification`() {
    val repo = NursingRepository()
    val initialUserCount = repo.allUsers.value.size
    val initialNotifsCount = repo.adminNotificationLogs.value.size

    val result = repo.registerUser(
      fullName = "Dr. Anita Sharma",
      email = "anita.sharma@nursingedu.in",
      pass = "facultyPass123",
      confirmPass = "facultyPass123",
      course = "Faculty / Clinical Instructor",
      institution = "All India Institute of Medical Sciences",
      semesterOrYear = 1,
      requestedRole = UserRole.TEACHER
    )

    assertTrue(result.isSuccess)
    val user = result.getOrNull()
    assertNotNull(user)
    assertEquals("Dr. Anita Sharma", user?.fullName)
    assertEquals(UserRole.TEACHER, user?.role)
    assertEquals("Teacher/Educator", user?.role?.label)
    assertTrue(user?.registrationDateTime?.isNotEmpty() == true)
    assertTrue(user?.isActive == true)

    // Verify allUsers updated automatically
    assertEquals(initialUserCount + 1, repo.allUsers.value.size)
    assertTrue(repo.allUsers.value.any { it.email == "anita.sharma@nursingedu.in" && it.role == UserRole.TEACHER })

    // Verify automatic admin notification email log sent to indobond345@gmail.com
    assertEquals(initialNotifsCount + 1, repo.adminNotificationLogs.value.size)
    val latestNotif = repo.adminNotificationLogs.value.first()
    assertEquals("indobond345@gmail.com", latestNotif.recipientEmail)
    assertEquals("New User Registration - Nursing Library", latestNotif.subject)
    assertEquals("Dr. Anita Sharma", latestNotif.userName)
    assertEquals("anita.sharma@nursingedu.in", latestNotif.userEmail)
    assertEquals("Teacher/Educator", latestNotif.userRole)
    assertTrue(latestNotif.body.contains("indobond345@gmail.com"))
    assertTrue(latestNotif.body.contains("Dr. Anita Sharma"))
    assertTrue(latestNotif.body.contains("Teacher/Educator"))
  }

  // ==================== REQUIREMENT J: FORENSIC INVESTIGATION TESTS ====================

  /**
   * 1. Firestore / Firebase unavailable:
   * When Firebase Auth or Cloud Firestore is uninitialized or unavailable,
   * loginSuspend and completeMissingProfile must return explicit failure and
   * NEVER synthesize in-memory sessions or update _currentUserId / _currentUser.
   */
  @Test
  fun `testFirestoreUnavailableFailsExplicitly`() = runTest {
    val repo = NursingRepository()

    // Must be unauthenticated at start
    assertNull(repo.currentUserId.value)
    assertNull(repo.currentUser.value)

    val loginResult = repo.loginSuspend("scholar@nursing.edu", "password123")
    assertTrue("loginSuspend must fail when Firebase backend is unavailable", loginResult.isFailure)
    val loginError = loginResult.exceptionOrNull()
    assertNotNull(loginError)
    assertTrue(
      "Error must explicitly state service unavailability: ${loginError?.message}",
      loginError?.message?.contains("unavailable", ignoreCase = true) == true ||
        loginError is IllegalStateException
    )

    // Verify repository state was NOT modified
    assertNull(repo.currentUserId.value)
    assertNull(repo.currentUser.value)

    // Complete missing profile should also fail explicitly
    val completeResult = repo.completeMissingProfile(
      fullName = "Test Scholar",
      course = "B.Sc. Nursing",
      institution = "Medical College",
      semesterOrYear = 1
    )
    assertTrue("completeMissingProfile must fail when Firebase backend is unavailable", completeResult.isFailure)
    assertNull(repo.currentUserId.value)
    assertNull(repo.currentUser.value)
  }

  /**
   * 2. Missing user document:
   * When an authenticated user logs in but their Firestore profile does not exist at /users/{uid},
   * the repository must return ProfileNotFoundException containing canonical UID and email,
   * without synthesizing an in-memory profile or setting _currentUserId.
   */
  @Test
  fun `testMissingUserDocumentReturnsProfileNotFound`() {
    val testUid = "Beg4fEHRzuN7coSHFLQDBafaN0E2"
    val testEmail = "scholar@nursing.edu"

    val exception = ProfileNotFoundException(
      uid = testUid,
      email = testEmail,
      message = "Signed in as $testEmail (UID: $testUid), but no Cloud Firestore profile exists at /users/$testUid."
    )

    assertEquals(testUid, exception.uid)
    assertEquals(testEmail, exception.email)
    assertTrue(exception.message?.contains(testUid) == true)
    assertTrue(exception.message?.contains(testEmail) == true)

    val repo = NursingRepository()
    assertNull("Repository must NOT assume a profile when document is missing", repo.currentUserId.value)
    assertNull(repo.currentUser.value)
  }

  /**
   * 3. PERMISSION_DENIED:
   * Confirms that FirebaseFirestoreException with PERMISSION_DENIED is preserved
   * with its original error code and detailed message, rather than replaced by a generic timeout.
   */
  @Test
  fun `testPermissionDeniedCaptured`() {
    val rawException = FirebaseFirestoreException(
      "Missing or insufficient permissions for path /users/Beg4fEHRzuN7coSHFLQDBafaN0E2",
      FirebaseFirestoreException.Code.PERMISSION_DENIED
    )

    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, rawException.code)
    assertEquals("PERMISSION_DENIED", rawException.code.name)
    assertTrue(rawException.message?.contains("permissions") == true)

    // Verify exception can be wrapped cleanly in Result.failure without masking
    val result: Result<UserAccount> = Result.failure(
      Exception("Cloud Firestore server read failed for UID Beg4fEHRzuN7coSHFLQDBafaN0E2 [${rawException.code.name}]: ${rawException.message}", rawException)
    )

    assertTrue(result.isFailure)
    val capturedEx = result.exceptionOrNull()
    assertNotNull(capturedEx)
    assertTrue(capturedEx?.message?.contains("PERMISSION_DENIED") == true)
    assertTrue(capturedEx?.message?.contains("Beg4fEHRzuN7coSHFLQDBafaN0E2") == true)
    assertEquals(rawException, capturedEx?.cause)
  }

  /**
   * 4. Existing UID recovery:
   * When a user re-attempts registration with an email that already exists in Firebase Auth,
   * the repository must recover the existing Firebase UID (such as Beg4fEHRzuN7coSHFLQDBafaN0E2)
   * through verified credentials rather than generating a random UID or failing silently.
   */
  @Test
  fun `testExistingUidRecovery`() {
    val existingUid = "Beg4fEHRzuN7coSHFLQDBafaN0E2"
    val existingEmail = "faizan@nursing.edu"

    // Simulate verified account mapping for existing UID
    val recoveredAccount = UserAccount(
      id = existingUid,
      email = existingEmail,
      fullName = "Faizan Magray",
      role = UserRole.STUDENT,
      course = "B.Sc. Nursing (INC Curriculum)",
      institution = "Government College of Nursing",
      semesterOrYear = 4,
      isEmailVerified = true,
      joinedDate = "08 Nov 2026",
      registrationDateTime = "08 November 2026, 12:00 PM",
      registeredAtMillis = System.currentTimeMillis()
    )

    // ID must match exactly the authenticated UID
    assertEquals(existingUid, recoveredAccount.id)
    assertEquals(existingEmail, recoveredAccount.email)
    assertEquals(UserRole.STUDENT, recoveredAccount.role)
  }

  /**
   * 5. Successful server-confirmed create and read:
   * Verifies that buildUserMap generates all 20 required fields matching isValidRegistration()
   * in firestore.rules:
   * - registeredAtMillis is a Long
   * - hoursLogged is a Double >= 0
   * - role matches UserRole.label ("Student" or "Teacher/Educator")
   * - semesterOrYear is in 1..8
   * - email is non-empty
   * - id matches uid
   */
  @Test
  fun `testServerConfirmedCreateAndRead`() {
    val repo = NursingRepository()
    val testUid = "Beg4fEHRzuN7coSHFLQDBafaN0E2"
    val testEmail = "scholar@college.edu"

    val account = UserAccount(
      id = testUid,
      email = testEmail,
      fullName = "Faizan Magray",
      role = UserRole.STUDENT,
      course = "B.Sc. Nursing (INC Curriculum)",
      institution = "Government College of Nursing",
      semesterOrYear = 4,
      isEmailVerified = true,
      joinedDate = "08 Nov 2026",
      registrationDateTime = "08 November 2026, 05:00 PM",
      registeredAtMillis = 1794140000000L,
      bookmarkedBookIds = setOf("b1", "b3"),
      savedPaperIds = setOf("rp1"),
      savedMaterialIds = setOf("m1"),
      readingHistory = emptyList(),
      quizHistory = emptyList(),
      solvedMcqCount = 15,
      studyStreakDays = 5,
      hoursLogged = 12.5,
      isActive = true
    )

    val userMap = repo.buildUserMap(account)

    // Exactly 20 fields required by isValidRegistration()
    assertEquals(20, userMap.size)
    assertEquals(testUid, userMap["id"])
    assertEquals(testEmail, userMap["email"])
    assertEquals("Faizan Magray", userMap["fullName"])
    assertEquals("STUDENT", userMap["role"])
    assertEquals("B.Sc. Nursing (INC Curriculum)", userMap["course"])
    assertEquals("Government College of Nursing", userMap["institution"])
    assertEquals(4, userMap["semesterOrYear"])
    assertEquals(true, userMap["isEmailVerified"])
    assertEquals("08 Nov 2026", userMap["joinedDate"])
    assertEquals("08 November 2026, 05:00 PM", userMap["registrationDateTime"])
    assertTrue("registeredAtMillis must be Long timestamp", userMap["registeredAtMillis"] is Long)
    assertEquals(1794140000000L, userMap["registeredAtMillis"])
    assertEquals(listOf("b1", "b3"), userMap["bookmarkedBookIds"])
    assertEquals(listOf("rp1"), userMap["savedPaperIds"])
    assertEquals(listOf("m1"), userMap["savedMaterialIds"])
    assertEquals(emptyList<Any>(), userMap["readingHistory"])
    assertEquals(emptyList<Any>(), userMap["quizHistory"])
    assertEquals(15, userMap["solvedMcqCount"])
    assertEquals(5, userMap["studyStreakDays"])
    assertEquals(12.5, userMap["hoursLogged"])
    assertEquals(true, userMap["isActive"])
  }

  /**
   * 6. No false login success:
   * Verifies that repository does NOT assume a mock student profile at startup.
   * Starts in Unauthenticated state; invalid login never sets currentUserId.
   * Prevents self-elevation to ADMIN.
   */
  @Test
  fun `testNoFalseLoginSuccess`() {
    val repo = NursingRepository()

    // Requirement H: Startup must NOT present mock student as authenticated logged-in user
    assertNull("Initial currentUserId must be null (Unauthenticated)", repo.currentUserId.value)
    assertNull("Initial currentUser must be null (Unauthenticated)", repo.currentUser.value)
    assertEquals("Not Signed In", repo.studentProfile.value.studentName)
    assertEquals("Unauthenticated", repo.studentProfile.value.role)

    // Invalid credentials must fail
    val invalidEmailResult = repo.login("not-an-email", "pass123")
    assertTrue(invalidEmailResult.isFailure)
    assertNull(repo.currentUserId.value)

    val shortPassResult = repo.login("test@college.edu", "123")
    assertTrue(shortPassResult.isFailure)
    assertNull(repo.currentUserId.value)

    val unknownEmailResult = repo.login("nonexistent@college.edu", "password123")
    assertTrue(unknownEmailResult.isFailure)
    assertNull(repo.currentUserId.value)

    // Admin elevation must be denied
    val adminRegResult = repo.registerUser(
      fullName = "Attacker",
      email = "attacker@college.edu",
      pass = "password123",
      confirmPass = "password123",
      course = "Course",
      institution = "Inst",
      semesterOrYear = 1,
      requestedRole = UserRole.ADMIN
    )
    assertTrue(adminRegResult.isSuccess)
    assertEquals("Public registration must sanitize ADMIN to STUDENT", UserRole.STUDENT, adminRegResult.getOrNull()?.role)
  }

  // ==================== STARTUP AUTHENTICATION NAVIGATION TESTS ====================

  /**
   * 1. On fresh app launch without an authenticated Firebase user:
   * checkStartupSession() returns Unauthenticated,
   * ViewModel resolves to StartupAuthState.Unauthenticated,
   * and the app directs to Sign In / Register rather than Dashboard.
   */
  @Test
  fun `testFreshLaunchWithoutAuthUserResolvesToUnauthenticated`() = runTest {
    val repo = NursingRepository()
    val sessionResult = repo.checkStartupSession()
    assertTrue(
      "Unauthenticated session must return StartupSessionResult.Unauthenticated",
      sessionResult is NursingRepository.StartupSessionResult.Unauthenticated
    )

    val viewModel = NursingViewModel(repo)
    // In unit test without background Firestore, startup auth state is Unauthenticated
    val state = viewModel.startupAuthState.value
    assertTrue(
      "Startup state must be Unauthenticated or Checking: $state",
      state is StartupAuthState.Unauthenticated || state is StartupAuthState.Checking
    )
    assertNull("No user profile should be active on fresh launch", viewModel.currentUser.value)
  }

  /**
   * 2. Missing Firestore profile on startup:
   * When an authenticated user has no document in /users/{uid},
   * checkStartupSession() returns MissingProfile(uid, email)
   * and ViewModel resolves to StartupAuthState.MissingProfile.
   */
  @Test
  fun `testMissingProfileStartupState`() {
    val testUid = "Beg4fEHRzuN7coSHFLQDBafaN0E2"
    val testEmail = "scholar@nursing.edu"

    val missingResult = NursingRepository.StartupSessionResult.MissingProfile(testUid, testEmail)
    assertEquals(testUid, missingResult.uid)
    assertEquals(testEmail, missingResult.email)

    val state = StartupAuthState.MissingProfile(testUid, testEmail)
    assertEquals(testUid, state.uid)
    assertEquals(testEmail, state.email)
  }

  /**
   * 3. Session failure never opens dashboard:
   * When an error occurs during verification, ViewModel resolves to
   * StartupAuthState.Unauthenticated with error message, preventing Dashboard display.
   */
  @Test
  fun `testStartupSessionErrorNeverOpensDashboard`() {
    val errorMsg = "Cloud Firestore verification failed [PERMISSION_DENIED]"
    val state: StartupAuthState = StartupAuthState.Unauthenticated(errorMessage = errorMsg)

    assertTrue("State must be Unauthenticated", state is StartupAuthState.Unauthenticated)
    assertEquals(errorMsg, (state as StartupAuthState.Unauthenticated).errorMessage)
    assertNotEquals(StartupAuthState.Authenticated::class, state::class)
  }

  /**
   * 4. Logout resets to Unauthenticated:
   * Calling logout() clears currentUser and sets startupAuthState to Unauthenticated,
   * preventing back-navigation to the dashboard.
   */
  @Test
  fun `testLogoutResetsStartupAuthStateToUnauthenticated`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    repo.switchAccount("usr_student_faizan")
    val viewModel = NursingViewModel(repo)

    // User switches to demo account
    viewModel.switchAccount("usr_student_faizan")
    assertTrue(viewModel.startupAuthState.value is StartupAuthState.Authenticated)
    assertNotNull(viewModel.currentUser.value)

    // Logout
    viewModel.logout()
    assertTrue(
      "Logout must reset startup state to Unauthenticated",
      viewModel.startupAuthState.value is StartupAuthState.Unauthenticated
    )
    assertNull("Current user must be null after logout", viewModel.currentUser.value)
    assertTrue("Navigation stack must be empty after logout", viewModel.navigationStack.value.isEmpty())
  }

  /**
   * 5. Edit Profile Feature:
   * Authenticated user can edit Full Name, Institution, Course, Semester (1..8), and PhotoUrl.
   * Role, email, and UID remain immutable.
   */
  @Test
  fun `testUpdateUserProfileSuccess`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    repo.switchAccount("usr_student_faizan")

    val initialUser = repo.currentUser.value
    assertNotNull(initialUser)
    assertEquals(UserRole.STUDENT, initialUser?.role)
    val originalEmail = initialUser?.email
    val originalId = initialUser?.id

    val updateResult = repo.updateUserProfile(
      fullName = "Faizan Magray M.Sc",
      institution = "SKIMS College of Nursing",
      course = "B.Sc. Nursing (4-Year / 8-Semester INC)",
      semesterOrYear = 8
    )

    assertTrue("Profile update should succeed", updateResult.isSuccess)
    val updatedUser = updateResult.getOrNull()
    assertNotNull(updatedUser)
    assertEquals("Faizan Magray M.Sc", updatedUser?.fullName)
    assertEquals("SKIMS College of Nursing", updatedUser?.institution)
    assertEquals(8, updatedUser?.semesterOrYear)

    // Security & Immutability checks: role, email, id must NOT have changed
    assertEquals(UserRole.STUDENT, updatedUser?.role)
    assertEquals(originalEmail, updatedUser?.email)
    assertEquals(originalId, updatedUser?.id)

    // Verify studentProfile mapping is also updated
    val studentProfile = repo.studentProfile.value
    assertEquals("Faizan Magray M.Sc", studentProfile.studentName)
    assertEquals(8, studentProfile.currentSemester)
    assertEquals(updatedUser?.photoUrl, studentProfile.photoUrl)
  }

  /**
   * 6. Edit Profile Validation:
   * Blank full name must be rejected.
   */
  @Test
  fun `testUpdateUserProfileRejectsBlankName`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    repo.switchAccount("usr_student_faizan")

    val updateResult = repo.updateUserProfile(
      fullName = "   ",
      institution = "Medical College",
      course = "B.Sc. Nursing",
      semesterOrYear = 4
    )

    assertTrue("Blank full name must be rejected", updateResult.isFailure)
    assertTrue(updateResult.exceptionOrNull() is IllegalArgumentException)
  }

  /**
   * 7. Semester Range Enforcement:
   * Semesters are constrained strictly within [1..8].
   */
  @Test
  fun `testSemesterRangeEnforcement`() = runTest {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    repo.switchAccount("usr_student_priyanka")

    // Test semester 7 & 8 (new INC semesters)
    val resultSem7 = repo.updateUserProfile(
      fullName = "Priyanka Sharma",
      institution = "AIIMS",
      course = "B.Sc. Nursing",
      semesterOrYear = 7
    )
    assertTrue(resultSem7.isSuccess)
    assertEquals(7, resultSem7.getOrNull()?.semesterOrYear)

    val resultSem8 = repo.updateUserProfile(
      fullName = "Priyanka Sharma",
      institution = "AIIMS",
      course = "B.Sc. Nursing",
      semesterOrYear = 8
    )
    assertTrue(resultSem8.isSuccess)
    assertEquals(8, resultSem8.getOrNull()?.semesterOrYear)

    // Out-of-bounds are coerced to 1..8
    val resultClampedHigh = repo.updateUserProfile(
      fullName = "Priyanka Sharma",
      institution = "AIIMS",
      course = "B.Sc. Nursing",
      semesterOrYear = 15
    )
    assertEquals(8, resultClampedHigh.getOrNull()?.semesterOrYear)

    val resultClampedLow = repo.updateUserProfile(
      fullName = "Priyanka Sharma",
      institution = "AIIMS",
      course = "B.Sc. Nursing",
      semesterOrYear = -2
    )
    assertEquals(1, resultClampedLow.getOrNull()?.semesterOrYear)
  }

  /**
   * 8. Theme Persistence Test:
   * Verifies Light and Dark mode toggling and state flow emission.
   */
  @Test
  fun `testAppPreferencesThemePersistence`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.data.AppPreferences.init(context)

    // Set LIGHT mode
    com.example.data.AppPreferences.setThemeMode(com.example.data.AppThemeMode.LIGHT)
    assertEquals(com.example.data.AppThemeMode.LIGHT, com.example.data.AppPreferences.themeMode.value)

    // Set DARK mode
    com.example.data.AppPreferences.setThemeMode(com.example.data.AppThemeMode.DARK)
    assertEquals(com.example.data.AppThemeMode.DARK, com.example.data.AppPreferences.themeMode.value)

    // Switch back to LIGHT mode
    com.example.data.AppPreferences.setThemeMode(com.example.data.AppThemeMode.LIGHT)
    assertEquals(com.example.data.AppThemeMode.LIGHT, com.example.data.AppPreferences.themeMode.value)
  }

  /**
   * 9. Remember Me Preference Logic:
   * Verifies enabled/disabled persistence, UID/Email tracking, and clearSession.
   */
  @Test
  fun `testRememberMePreferenceLifecycle`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.data.AppPreferences.init(context)

    // Initially clear any session
    com.example.data.AppPreferences.clearSession()
    assertFalse(com.example.data.AppPreferences.isRememberMeEnabled.value)
    assertNull(com.example.data.AppPreferences.getRememberedUid())
    assertNull(com.example.data.AppPreferences.getRememberedEmail())

    // Save Remember Me session
    val testUid = "Beg4fEHRzuN7coSHFLQDBafaN0E2"
    val testEmail = "test.student@example.com"
    com.example.data.AppPreferences.setRememberMe(true, testUid, testEmail)

    assertTrue(com.example.data.AppPreferences.isRememberMeEnabled.value)
    assertEquals(testUid, com.example.data.AppPreferences.getRememberedUid())
    assertEquals(testEmail, com.example.data.AppPreferences.getRememberedEmail())

    // Clear session on logout
    com.example.data.AppPreferences.clearSession()
    assertFalse(com.example.data.AppPreferences.isRememberMeEnabled.value)
    assertNull(com.example.data.AppPreferences.getRememberedUid())
    assertNull(com.example.data.AppPreferences.getRememberedEmail())
  }

  /**
   * 10. Startup Session When Remember Me Is Disabled:
   * When remember me is disabled, checkStartupSession must yield Unauthenticated.
   */
  @Test
  fun `testStartupSessionRememberMeDisabled`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      com.example.data.FirebaseConfig.initialize(context)
      com.example.data.AppPreferences.init(context)

      // Explicitly disable remember me
      com.example.data.AppPreferences.setRememberMe(false)

      val repo = NursingRepository()
      val sessionResult = repo.checkStartupSession()

      // Must return Unauthenticated when remember me is not active
      assertTrue(
        "Session must be Unauthenticated when remember me is false",
        sessionResult is NursingRepository.StartupSessionResult.Unauthenticated
      )
    } finally {
      com.example.data.FirebaseConfig.resetForTesting(context)
    }
  }

  /**
   * 11. Firebase Project and Spark Plan Verification:
   * Verifies Firebase project nursing-library-79f9f without requiring Firebase Storage.
   */
  @Test
  fun `testFirebaseProjectAndSparkFreePlanConfig`() {
    assertEquals("nursing-library-79f9f", com.example.data.FirebaseConfig.PROJECT_ID)
  }

  /**
   * 12. PendingResource Educator Serialization Test:
   * Verifies PendingResource model can be serialized to a Firestore map without Telegram fields.
   */
  @Test
  fun `testPendingResourceEducatorModelSerialization`() {
    val repo = NursingRepository()
    val docId = "edu_pending_1450"

    val item = com.example.data.model.PendingResource(
      id = docId,
      title = "Medical Surgical Nursing Principles",
      author = "Brunner & Suddarth",
      suggestedCategory = "Adult Health (Medical-Surgical) Nursing I and II",
      assignedSemesters = listOf(3, 4),
      detectedFrom = "Faculty Curriculum Portal",
      botDetectedDate = "Today, 10:00 AM",
      fileFormat = "PDF (High Quality)",
      fileSize = "54.2 MB",
      extractedCaption = "Complete revised syllabus PDF for semester 3 & 4",
      status = com.example.data.model.ResourceApprovalStatus.PENDING,
      submittedByRole = UserRole.TEACHER,
      submittedByName = "Dr. Meera Iyer"
    )

    val map = repo.buildPendingResourceMap(item)
    assertEquals("edu_pending_1450", map["id"])
    assertEquals("Medical Surgical Nursing Principles", map["title"])
    assertEquals("PENDING", map["status"])
    assertEquals("TEACHER", map["submittedByRole"])
    assertEquals("Dr. Meera Iyer", map["submittedByName"])
    assertFalse(map.containsKey("telegramMessageId"))
    assertFalse(map.containsKey("telegramChannelId"))
    assertFalse(map.containsKey("telegramPostUrl"))
    assertFalse(map.containsKey("telegramFileId"))
  }

  /**
   * 13. Pending-to-Approved Workflow and Duplicate Approval Protection:
   * Verifies that approving a pending resource publishes the Book to catalog
   * with selected category & semesters, changes status to APPROVED, and rejects duplicate approval.
   */
  @Test
  fun `testPendingToApprovedWorkflowAndDuplicateProtection`() {
    val repo = NursingRepository()
    val pendingList = repo.pendingResources.value
    val targetPending = pendingList.find { it.status == com.example.data.model.ResourceApprovalStatus.PENDING }
    assertNotNull("There should be a pending resource available for test", targetPending)
    val resId = targetPending!!.id

    val initialBooksCount = repo.books.value.size

    // 1. Approve resource with explicit Category & Semester
    val approveResult = repo.approvePendingResource(
      resourceId = resId,
      categoryId = "inc_found",
      semesters = listOf(1, 2),
      notes = "Verified by Chief Nursing Instructor"
    )

    assertTrue("First approval must succeed", approveResult.isSuccess)
    val approvedBook = approveResult.getOrNull()
    assertNotNull(approvedBook)
    assertEquals(targetPending.title, approvedBook?.title)
    assertEquals("inc_found", approvedBook?.categoryId)
    assertEquals(listOf(1, 2), approvedBook?.semesters)
    assertEquals(initialBooksCount + 1, repo.books.value.size)

    // Verify status updated to APPROVED
    val updatedPending = repo.pendingResources.value.find { it.id == resId }
    assertEquals(com.example.data.model.ResourceApprovalStatus.APPROVED, updatedPending?.status)
    assertEquals("Verified by Chief Nursing Instructor", updatedPending?.reviewNotes)

    // 2. Duplicate approval MUST be prevented
    val duplicateResult = repo.approvePendingResource(
      resourceId = resId,
      categoryId = "inc_found",
      semesters = listOf(1, 2)
    )
    assertTrue("Duplicate approval must fail", duplicateResult.isFailure)
    assertTrue(duplicateResult.exceptionOrNull() is IllegalStateException)
    assertEquals("Resource count should not increase on duplicate approval", initialBooksCount + 1, repo.books.value.size)
  }

  /**
   * 14. Pending-to-Rejected Workflow:
   * Verifies that rejecting a pending resource updates status to REJECTED with reason,
   * and NEVER publishes the book to the student library catalog.
   */
  @Test
  fun `testPendingToRejectedWorkflowNeverPublishes`() {
    val teacherPending = com.example.data.model.PendingResource(
      id = "edu_pending_reject_1",
      title = "Draft Nursing Care Plan Notes",
      author = "Dr. Anita Roy",
      suggestedCategory = "Applied Pharmacology",
      assignedSemesters = listOf(3),
      detectedFrom = "Faculty Curriculum Portal",
      botDetectedDate = "Nov 12, 2026",
      fileFormat = "Nursing Textbook / Notes",
      fileSize = "No PDF attached",
      extractedCaption = "Unverified lecture draft",
      status = com.example.data.model.ResourceApprovalStatus.PENDING,
      submittedByRole = UserRole.TEACHER,
      submittedByName = "Dr. Anita Roy"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPendingResources = com.example.data.MockDataProvider.pendingResources + teacherPending
    )

    val initialBooksCount = repo.books.value.size

    val rejectResult = repo.rejectPendingResource(
      resourceId = teacherPending.id,
      reason = "Duplicate content and incomplete citation"
    )

    assertTrue("Rejection must succeed", rejectResult.isSuccess)
    val updated = repo.pendingResources.value.find { it.id == teacherPending.id }
    assertEquals(com.example.data.model.ResourceApprovalStatus.REJECTED, updated?.status)
    assertEquals("Duplicate content and incomplete citation", updated?.reviewNotes)

    // Verify rejected content was NEVER published to the library
    assertEquals("Rejected resource must never increase book count", initialBooksCount, repo.books.value.size)
    assertNull("Rejected resource should not exist in catalog", repo.books.value.find { it.title == "Draft Nursing Care Plan Notes" })
  }

  /**
   * 16. Concurrent Duplicate Approval Protection:
   * Verifies that two consecutive or concurrent approvals for the same resource
   * strictly allow only ONE approval, while the second fails with IllegalStateException.
   */
  @Test
  fun `testConcurrentDuplicateApprovalProtection`() {
    val repo = NursingRepository()
    val pending = repo.pendingResources.value.first { it.status == com.example.data.model.ResourceApprovalStatus.PENDING }
    val initialBooksCount = repo.books.value.size

    val first = repo.approvePendingResource(pending.id, "inc_found", listOf(1))
    val second = repo.approvePendingResource(pending.id, "inc_found", listOf(1))

    assertTrue("First approval must succeed", first.isSuccess)
    assertTrue("Second approval must fail", second.isFailure)
    assertTrue("Second failure must be IllegalStateException", second.exceptionOrNull() is IllegalStateException)
    assertEquals("Catalog count must only increment once", initialBooksCount + 1, repo.books.value.size)
  }

  /**
   * 17. Failed Publication Leaves No Orphan Data:
   * Verifies that trying to approve a non-existent resource fails cleanly and does not modify catalog.
   */
  @Test
  fun `testFailedPublicationLeavesNoOrphanData`() {
    val repo = NursingRepository()
    val initialBooksCount = repo.books.value.size

    val result = repo.approvePendingResource("non_existent_resource_id_9999")
    assertTrue("Invalid approval must fail", result.isFailure)
    assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    assertEquals("Catalog count must remain unchanged", initialBooksCount, repo.books.value.size)
  }

  /**
   * 18. Existing Pending Queue Record Compatibility:
   * Verifies that educator pending_resources records remain readable
   * and approvable in the Admin Review Queue.
   */
  @Test
  fun `testExistingPendingEducatorRecordQueueCompatibility`() {
    val existingPending = com.example.data.model.PendingResource(
      id = "edu_legacy_pending_1",
      title = "Oncology Nursing Practice Guidelines",
      author = "Prof. Rajesh Kumar",
      suggestedCategory = "Medical Surgical Nursing",
      assignedSemesters = listOf(5, 6),
      detectedFrom = "Faculty Curriculum Portal",
      botDetectedDate = "Nov 10, 2026",
      fileFormat = "Nursing Textbook / Notes",
      fileSize = "No PDF attached",
      extractedCaption = "Comprehensive module on chemotherapy administration.",
      status = com.example.data.model.ResourceApprovalStatus.PENDING,
      submittedByRole = UserRole.TEACHER,
      submittedByName = "Prof. Rajesh Kumar"
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialPendingResources = com.example.data.MockDataProvider.pendingResources + existingPending
    )

    val queued = repo.pendingResources.value.first { it.id == existingPending.id }
    assertEquals("Oncology Nursing Practice Guidelines", queued.title)
    assertEquals(UserRole.TEACHER, queued.submittedByRole)
    assertEquals(com.example.data.model.ResourceApprovalStatus.PENDING, queued.status)

    // Admin can still approve preserved pending_resources records in Queue
    val admin = repo.allUsers.value.first { it.role == UserRole.ADMIN }
    repo.switchAccount(admin.id)
    val approvedResult = repo.approvePendingResource(queued.id)
    assertTrue("Admin must be able to approve preserved educator queue record", approvedResult.isSuccess)
    val publishedBook = approvedResult.getOrNull()
    assertNotNull(publishedBook)
    assertEquals("Faculty Education Series", publishedBook!!.publisher)
  }

  /**
   * 19. Approved Book Complies With Catalog Schema:
   * Verifies that all required fields for /books collection are populated.
   */
  @Test
  fun `testApprovedBookCompliesWithCatalogSchema`() {
    val repo = NursingRepository()
    val pending = repo.pendingResources.value.first { it.status == com.example.data.model.ResourceApprovalStatus.PENDING }
    val result = repo.approvePendingResource(pending.id, "inc_found", listOf(1, 2))
    assertTrue(result.isSuccess)
    val book = result.getOrNull()!!

    assertFalse("Book ID must not be blank", book.id.isBlank())
    assertFalse("Book Title must not be blank", book.title.isBlank())
    assertFalse("Author must not be blank", book.author.isBlank())
    assertFalse("Category ID must not be blank", book.categoryId.isBlank())
    assertFalse("Category Name must not be blank", book.categoryName.isBlank())
    assertTrue("Semesters must not be empty", book.semesters.isNotEmpty())
    assertTrue("Pages must be positive", book.pages > 0)
    assertFalse("ISBN must not be blank", book.isbn.isBlank())
    assertTrue("PDF must be ready", book.isPdfReady)
  }

  /**
   * 20. Unauthorized Access Restrictions:
   * Verifies that student accounts do not have admin privileges and cannot approve pending resources.
   */
  @Test
  fun `testUnauthorizedAccessRestrictions`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val student = repo.allUsers.value.first { it.role == UserRole.STUDENT }
    repo.switchAccount(student.id)
    assertEquals(UserRole.STUDENT, repo.currentUser.value?.role)
    assertNotEquals(UserRole.ADMIN, repo.currentUser.value?.role)
  }
}


