package com.example

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppPreferences
import com.example.data.AuthTokenCheckResult
import com.example.data.FirebaseConfig
import com.example.data.NursingRepository
import com.example.data.PersistedAuthUser
import com.example.data.ProfileFetchResult
import com.example.data.StartupSessionBackend
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.StartupAuthState
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RememberLoginSessionPersistenceRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var appContext: Context

  /**
   * Deterministic fake simulating FirebaseAuth disk persistence + Cloud Firestore SERVER/CACHE reads
   * across app restarts, force-stops, device reboots, offline boots, and account revocations.
   */
  private class FakeStartupSessionBackend(
    var persistedUser: PersistedAuthUser? = null,
    var hydrationDelayMs: Long = 0L,
    var tokenCheckBehavior: (forceRefresh: Boolean) -> AuthTokenCheckResult = { AuthTokenCheckResult.Valid },
    var serverProfileBehavior: (uid: String) -> ProfileFetchResult = { ProfileFetchResult.NotFound },
    var cacheProfileBehavior: (uid: String) -> ProfileFetchResult = {
      ProfileFetchResult.TransientError("OFFLINE_CACHE_MISS", "No locally cached profile available while offline.")
    }
  ) : StartupSessionBackend {
    var signOutCalls: Int = 0
    var waitForHydrationCalls: Int = 0
    var forceRefreshCalls: Int = 0
    var serverFetchCalls: Int = 0
    var cacheFetchCalls: Int = 0

    override suspend fun resolveCurrentUser(waitForHydration: Boolean): PersistedAuthUser? {
      if (waitForHydration) {
        waitForHydrationCalls++
        if (hydrationDelayMs > 0L) {
          delay(hydrationDelayMs)
        }
      }
      return persistedUser
    }

    override suspend fun verifyAuthToken(forceRefresh: Boolean): AuthTokenCheckResult {
      if (forceRefresh) forceRefreshCalls++
      return tokenCheckBehavior(forceRefresh)
    }

    override suspend fun fetchUserProfile(uid: String, preferCacheOnly: Boolean): ProfileFetchResult {
      return if (preferCacheOnly) {
        cacheFetchCalls++
        cacheProfileBehavior(uid)
      } else {
        serverFetchCalls++
        serverProfileBehavior(uid)
      }
    }

    override fun signOut() {
      signOutCalls++
      persistedUser = null
    }
  }

  private fun sampleStudent(isActive: Boolean = true): UserAccount = UserAccount(
    id = "uid_student_persist_01",
    fullName = "Ananya Verma",
    email = "ananya.verma@nursingcollege.edu",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing (4-Year / 8-Semester INC)",
    institution = "AIIMS College of Nursing",
    semesterOrYear = 4,
    isActive = isActive,
    bookmarkedBookIds = setOf("b12", "b19"),
    solvedMcqCount = 42
  )

  private fun sampleTeacher(isActive: Boolean = true): UserAccount = UserAccount(
    id = "uid_teacher_persist_02",
    fullName = "Prof. Kavita Nair",
    email = "kavita.nair@nursingcollege.edu",
    role = UserRole.TEACHER,
    course = "Nursing Faculty & Clinical Instruction",
    institution = "CMC College of Nursing",
    semesterOrYear = 1,
    isActive = isActive
  )

  private fun sampleAdmin(isActive: Boolean = true): UserAccount = UserAccount(
    id = "uid_admin_persist_03",
    fullName = "Dr. Rajeshwar Rao",
    email = "admin.rao@nursingcollege.edu",
    role = UserRole.ADMIN,
    course = "Nursing Administration",
    institution = "Nursing Library Administration",
    semesterOrYear = 1,
    isActive = isActive
  )

  @Before
  fun setUp() {
    appContext = ApplicationProvider.getApplicationContext()
    FirebaseConfig.resetForTesting(appContext)
    AppPreferences.resetAllForTesting(appContext)
  }

  @After
  fun tearDown() {
    FirebaseConfig.resetForTesting(appContext)
    AppPreferences.resetAllForTesting(appContext)
  }

  // ------------------------------------------------------------------
  // 1. REMEMBER LOGIN ENABLED: APP RESTART, FORCE-STOP, DEVICE REBOOT
  // ------------------------------------------------------------------

  @Test
  fun `remember login enabled persists synchronously across app restart force-stop and device reboot for student`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      hydrationDelayMs = 25L,
      serverProfileBehavior = { uid ->
        if (uid == student.id) ProfileFetchResult.Found(student, fromCache = false)
        else ProfileFetchResult.NotFound
      }
    )

    // Initial login commits Remember Login = true synchronously
    AppPreferences.setRememberMe(enabled = true, uid = student.id, email = student.email)
    assertTrue(AppPreferences.isRememberMeEnabledNow())
    assertEquals(student.id, AppPreferences.getRememberedUid())

    // Simulate process death (app close / force-stop / device reboot)
    AppPreferences.simulateProcessRestartForTesting(appContext)
    assertTrue("Remember Me flag must survive cold restart", AppPreferences.isRememberMeEnabledNow())
    assertEquals(student.id, AppPreferences.getRememberedUid())

    // Cold startup with new repository + ViewModel
    val repoAfterRestart = NursingRepository(
      useCloudBackend = false,
      startupSessionBackendOverride = backend
    )
    val result = repoAfterRestart.checkStartupSession()

    assertTrue("Expected Authenticated startup result, got $result", result is NursingRepository.StartupSessionResult.Authenticated)
    val restored = (result as NursingRepository.StartupSessionResult.Authenticated).account
    assertEquals(student.id, restored.id)
    assertEquals(student.fullName, restored.fullName)
    assertEquals(setOf("b12", "b19"), restored.bookmarkedBookIds)
    assertEquals(42, restored.solvedMcqCount)
    assertEquals(0, backend.signOutCalls)
    assertEquals("Should await AuthState hydration when remembered UID exists", 1, backend.waitForHydrationCalls)
    assertEquals(student.id, repoAfterRestart.currentUser.value?.id)
  }

  @Test
  fun `remember login enabled restores admin directly to AdminDashboard and teacher to Main`() {
    val admin = sampleAdmin()
    val adminBackend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(admin.id, admin.email),
      serverProfileBehavior = { ProfileFetchResult.Found(admin, fromCache = false) }
    )
    AppPreferences.setRememberMe(true, admin.id, admin.email)
    AppPreferences.simulateProcessRestartForTesting(appContext)

    val adminRepo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = adminBackend)
    val adminVm = NursingViewModel(adminRepo)
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      adminVm.startupAuthState.value is StartupAuthState.Authenticated
    }

    assertEquals(UserRole.ADMIN, (adminVm.startupAuthState.value as StartupAuthState.Authenticated).user.role)
    assertEquals(ScreenDestination.AdminDashboard, adminVm.currentDestination.value)

    // Now test Teacher restore
    val teacher = sampleTeacher()
    val teacherBackend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(teacher.id, teacher.email),
      serverProfileBehavior = { ProfileFetchResult.Found(teacher, fromCache = false) }
    )
    AppPreferences.setRememberMe(true, teacher.id, teacher.email)
    AppPreferences.simulateProcessRestartForTesting(appContext)

    val teacherRepo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = teacherBackend)
    val teacherVm = NursingViewModel(teacherRepo)
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      teacherVm.startupAuthState.value is StartupAuthState.Authenticated
    }

    assertEquals(UserRole.TEACHER, (teacherVm.startupAuthState.value as StartupAuthState.Authenticated).user.role)
    assertEquals(ScreenDestination.Main, teacherVm.currentDestination.value)
  }

  @Test
  fun `logout followed by login with remember enabled re-enables durable persistence across restart`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      serverProfileBehavior = { ProfileFetchResult.Found(student, fromCache = false) }
    )

    val initialRepo = NursingRepository(useCloudBackend = false, initialUsers = listOf(student))
    val initialVm = NursingViewModel(initialRepo)
    initialVm.logout()
    assertFalse("Logout clears Remember Me", AppPreferences.isRememberMeEnabledNow())

    // Later user signs in with Remember Login enabled
    val loginRes = initialRepo.login(student.email, "studentPass123", remember = true)
    assertTrue(loginRes.isSuccess)
    assertTrue("Login must flip Remember Me back to true on disk", AppPreferences.isRememberMeEnabledNow())
    assertEquals(student.id, AppPreferences.getRememberedUid())

    // Simulate closing and reopening app
    AppPreferences.simulateProcessRestartForTesting(appContext)
    val nextRepo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val startupResult = nextRepo.checkStartupSession()
    assertTrue(startupResult is NursingRepository.StartupSessionResult.Authenticated)
    assertEquals(student.id, (startupResult as NursingRepository.StartupSessionResult.Authenticated).account.id)
  }

  // ------------------------------------------------------------------
  // 2. REMEMBER LOGIN DISABLED
  // ------------------------------------------------------------------

  @Test
  fun `remember login disabled signs out persisted Firebase session on next app launch`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      serverProfileBehavior = { ProfileFetchResult.Found(student, fromCache = false) }
    )

    // User explicitly unchecked Remember Login
    AppPreferences.setRememberMe(enabled = false, uid = student.id, email = student.email)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull("UID must not be stored when Remember Me is disabled", AppPreferences.getRememberedUid())

    // Simulate process restart
    AppPreferences.simulateProcessRestartForTesting(appContext)
    assertFalse(AppPreferences.isRememberMeEnabledNow())

    val repoAfterRestart = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repoAfterRestart.checkStartupSession()

    assertTrue("Must resolve to Unauthenticated when Remember Login is disabled", result is NursingRepository.StartupSessionResult.Unauthenticated)
    assertEquals("Must explicitly sign out lingering FirebaseAuth session", 1, backend.signOutCalls)
    assertNull(backend.persistedUser)
    assertNull(repoAfterRestart.currentUser.value)
  }

  // ------------------------------------------------------------------
  // 3. EXPLICIT LOGOUT & UNAUTHENTICATED PROTECTION
  // ------------------------------------------------------------------

  @Test
  fun `explicit logout clears FirebaseAuth Remember Login preferences and prevents auto-login on restart`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      serverProfileBehavior = { ProfileFetchResult.Found(student, fromCache = false) }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val vm = NursingViewModel(repo)
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Authenticated
    }

    // Explicit logout
    vm.logout()
    assertEquals(1, backend.signOutCalls)
    assertNull(backend.persistedUser)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull(AppPreferences.getRememberedUid())
    assertNull(AppPreferences.getRememberedEmail())
    assertNull(repo.currentUser.value)
    assertTrue(vm.startupAuthState.value is StartupAuthState.Unauthenticated)

    // Simulate process restart -> must NOT auto-login
    AppPreferences.simulateProcessRestartForTesting(appContext)
    val restartRepo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val restartResult = restartRepo.checkStartupSession()
    assertTrue(restartResult is NursingRepository.StartupSessionResult.Unauthenticated)
    assertNull(restartRepo.currentUser.value)
  }

  @Test
  fun `fresh install never auto-logs in and blocks protected navigation when unauthenticated`() = runBlocking {
    val emptyBackend = FakeStartupSessionBackend(persistedUser = null)

    // 1. Fresh APK install (clean SharedPreferences, no FirebaseAuth user)
    val freshRepo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = emptyBackend)
    val freshResult = freshRepo.checkStartupSession()
    assertTrue(freshResult is NursingRepository.StartupSessionResult.Unauthenticated)
    assertNull(freshRepo.currentUser.value)

    // 2. Unauthenticated ViewModel cannot navigate to protected destinations
    val vm = NursingViewModel(freshRepo)
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Unauthenticated
    }
    vm.navigateTo(ScreenDestination.AdminDashboard)
    vm.navigateTo(ScreenDestination.BookDetail("b12"))
    vm.navigateTo(ScreenDestination.Syllabus)
    assertEquals(ScreenDestination.Main, vm.currentDestination.value)
    assertTrue(vm.startupAuthState.value is StartupAuthState.Unauthenticated)
    assertNull(vm.currentUser.value)
  }

  // ------------------------------------------------------------------
  // 4. APK UPDATE WITHOUT CLEARING DATA & UID CONSISTENCY
  // ------------------------------------------------------------------

  @Test
  fun `in-place APK update preserving app data restores existing session including legacy prefs without remembered UID`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      serverProfileBehavior = { ProfileFetchResult.Found(student, fromCache = false) }
    )

    // Simulate legacy install before remembered_auth_uid key existed (is_remember_me_enabled defaults true)
    assertTrue(AppPreferences.isRememberMeEnabledNow())
    assertNull(AppPreferences.getRememberedUid())

    val updatedAppRepo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val res = updatedAppRepo.checkStartupSession()

    assertTrue("Legacy APK update with valid FirebaseAuth user must restore cleanly", res is NursingRepository.StartupSessionResult.Authenticated)
    assertEquals(student.id, AppPreferences.getRememberedUid())
    assertEquals(student.email, AppPreferences.getRememberedEmail())
  }

  @Test
  fun `mismatched remembered UID vs FirebaseAuth UID safely resets session`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser("different_uid_999", "other@nursingcollege.edu"),
      serverProfileBehavior = { ProfileFetchResult.Found(student, fromCache = false) }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue(result is NursingRepository.StartupSessionResult.Unauthenticated)
    assertEquals(1, backend.signOutCalls)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull(AppPreferences.getRememberedUid())
  }

  // ------------------------------------------------------------------
  // 5. DEACTIVATED ACCOUNT PROTECTION (SERVER, CACHE, AUTH TOKEN, LIVE)
  // ------------------------------------------------------------------

  @Test
  fun `deactivated account on server is blocked on startup restore and signed out`() = runBlocking {
    val disabledStudent = sampleStudent(isActive = false)
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(disabledStudent.id, disabledStudent.email),
      serverProfileBehavior = { ProfileFetchResult.Found(disabledStudent, fromCache = false) }
    )

    AppPreferences.setRememberMe(true, disabledStudent.id, disabledStudent.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue(result is NursingRepository.StartupSessionResult.Error)
    val err = result as NursingRepository.StartupSessionResult.Error
    assertTrue(err.message.contains("deactivated", ignoreCase = true))
    assertFalse("Deactivated account must not offer Retry", err.isRecoverableNetworkError)
    assertEquals(1, backend.signOutCalls)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull(repo.currentUser.value)
  }

  @Test
  fun `deactivated account in offline cache is blocked on startup restore`() = runBlocking {
    val disabledStudent = sampleStudent(isActive = false)
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(disabledStudent.id, disabledStudent.email),
      tokenCheckBehavior = { AuthTokenCheckResult.TransientNetworkError("Offline") },
      cacheProfileBehavior = { ProfileFetchResult.Found(disabledStudent, fromCache = true) }
    )

    AppPreferences.setRememberMe(true, disabledStudent.id, disabledStudent.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue(result is NursingRepository.StartupSessionResult.Error)
    assertFalse((result as NursingRepository.StartupSessionResult.Error).isRecoverableNetworkError)
    assertEquals(1, backend.signOutCalls)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull(repo.currentUser.value)
  }

  @Test
  fun `firebase auth disabled user token immediately revokes remembered session`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      tokenCheckBehavior = {
        AuthTokenCheckResult.InvalidAccount("This account has been deactivated by an administrator.")
      }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue(result is NursingRepository.StartupSessionResult.Error)
    assertFalse((result as NursingRepository.StartupSessionResult.Error).isRecoverableNetworkError)
    assertEquals(1, backend.signOutCalls)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull(repo.currentUser.value)
  }

  @Test
  fun `live mid-session account deactivation immediately signs out active ViewModel session`() {
    val student = sampleStudent(isActive = true)
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      serverProfileBehavior = { ProfileFetchResult.Found(student, fromCache = false) }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val vm = NursingViewModel(repo)
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Authenticated
    }

    // Admin deactivates account while user is active (snapshot listener triggers revocation)
    repo.revokeSessionForDeactivation("This account has been deactivated by an administrator.")

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Unauthenticated
    }

    val state = vm.startupAuthState.value as StartupAuthState.Unauthenticated
    assertTrue(state.errorMessage?.contains("deactivated", ignoreCase = true) == true)
    assertFalse(state.canRetrySessionRestore)
    assertEquals(1, backend.signOutCalls)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull(vm.currentUser.value)
  }

  // ------------------------------------------------------------------
  // 6. FIREBASE AUTH FAILURES & OFFLINE RESILIENCE (NO UNINTENDED LOGOUT)
  // ------------------------------------------------------------------

  @Test
  fun `initial permission denied on stale token recovers automatically via forced token refresh`() = runBlocking {
    val student = sampleStudent()
    var attempt = 0
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      tokenCheckBehavior = { AuthTokenCheckResult.Valid },
      serverProfileBehavior = {
        attempt++
        if (attempt == 1) {
          ProfileFetchResult.PermissionOrAuthError("PERMISSION_DENIED", "Stale token")
        } else {
          ProfileFetchResult.Found(student, fromCache = false)
        }
      }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue("Forced token refresh must recover stale-token PERMISSION_DENIED", result is NursingRepository.StartupSessionResult.Authenticated)
    assertEquals(1, backend.forceRefreshCalls)
    assertEquals(2, backend.serverFetchCalls)
    assertEquals(0, backend.signOutCalls)
    assertTrue(AppPreferences.isRememberMeEnabledNow())
  }

  @Test
  fun `offline startup restores active session from Firestore cache without signing out`() = runBlocking {
    val student = sampleStudent(isActive = true)
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      tokenCheckBehavior = { AuthTokenCheckResult.TransientNetworkError("Offline") },
      cacheProfileBehavior = { ProfileFetchResult.Found(student, fromCache = true) }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue("Offline launch with warm cache must restore session", result is NursingRepository.StartupSessionResult.Authenticated)
    assertEquals(student.id, (result as NursingRepository.StartupSessionResult.Authenticated).account.id)
    assertEquals(0, backend.signOutCalls)
    assertEquals(1, backend.cacheFetchCalls)
    assertTrue(AppPreferences.isRememberMeEnabledNow())
  }

  @Test
  fun `offline startup without cached profile preserves FirebaseAuth session and allows one-tap Retry on AuthScreen`() {
    val student = sampleStudent(isActive = true)
    var isOnline = false
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      tokenCheckBehavior = {
        if (isOnline) AuthTokenCheckResult.Valid
        else AuthTokenCheckResult.TransientNetworkError("Airplane mode")
      },
      serverProfileBehavior = {
        if (isOnline) ProfileFetchResult.Found(student, fromCache = false)
        else ProfileFetchResult.TransientError("UNAVAILABLE", "Offline")
      },
      cacheProfileBehavior = {
        ProfileFetchResult.TransientError("OFFLINE_CACHE_MISS", "No cached profile")
      }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val vm = NursingViewModel(repo)

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Unauthenticated
    }

    val offlineState = vm.startupAuthState.value as StartupAuthState.Unauthenticated
    assertTrue("Transient offline error must expose canRetrySessionRestore", offlineState.canRetrySessionRestore)
    assertEquals("Must NEVER sign out FirebaseAuth on transient offline failure", 0, backend.signOutCalls)
    assertNotNull("Persisted FirebaseAuth user must remain intact", backend.persistedUser)
    assertTrue("Remember Me preference must remain intact", AppPreferences.isRememberMeEnabledNow())
    assertEquals(student.id, AppPreferences.getRememberedUid())

    // Render AuthScreen with Retry Saved Session button and verify one-tap recovery when network returns
    composeTestRule.setContent {
      MyApplicationTheme {
        AuthScreen(
          viewModel = vm,
          onDismiss = {},
          initialErrorMessage = offlineState.errorMessage,
          canRetrySessionRestore = offlineState.canRetrySessionRestore,
          onRetrySessionRestore = { vm.checkSessionOnStartup() }
        )
      }
    }
    composeTestRule.waitForIdle()

    isOnline = true
    composeTestRule.onNodeWithTag("retry_session_restore_btn")
      .performScrollTo()
      .assertIsDisplayed()
      .performClick()

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Authenticated
    }
    assertEquals(student.id, (vm.startupAuthState.value as StartupAuthState.Authenticated).user.id)
  }

  // ------------------------------------------------------------------
  // 7. SECURITY & MANIFEST / CONFIG INTEGRITY
  // ------------------------------------------------------------------

  @Test
  fun `shared preferences never store plaintext passwords or auth tokens`() {
    val secretPassword = "SuperSecretNursingPassword!2026"
    val student = sampleStudent()
    val repo = NursingRepository(useCloudBackend = false, initialUsers = listOf(student))

    assertTrue(repo.login(student.email, secretPassword, remember = true).isSuccess)

    val rawPrefs = appContext.getSharedPreferences("nursing_library_prefs", Context.MODE_PRIVATE).all
    val serializedEntries = rawPrefs.entries.joinToString(" | ") { "${it.key}=${it.value}" }

    assertFalse("Plaintext password must NEVER appear in SharedPreferences", serializedEntries.contains(secretPassword))
    assertFalse("Password key must NEVER appear in SharedPreferences", rawPrefs.keys.any { it.contains("password", ignoreCase = true) })
    assertFalse("Auth token key must NEVER appear in SharedPreferences", rawPrefs.keys.any { it.contains("token", ignoreCase = true) })
    assertEquals(true, rawPrefs["is_remember_me_enabled"])
    assertEquals(student.id, rawPrefs["remembered_auth_uid"])
  }

  @Test
  fun `application manifest registers NursingLibraryApplication and Firebase project ID matches nursing-library-79f9f`() {
    val appInfo = appContext.packageManager.getApplicationInfo(appContext.packageName, PackageManager.GET_META_DATA)
    assertEquals(NursingLibraryApplication::class.java.name, appInfo.className)
    assertEquals("nursing-library-79f9f", FirebaseConfig.PROJECT_ID)
  }

  // ------------------------------------------------------------------
  // 8. RETRYABLE FIREBASE INIT, HYDRATION & CONCURRENT STARTUP GUARDS
  // ------------------------------------------------------------------

  @Test
  fun `failed FirebaseConfig initialization stays retryable and succeeds on subsequent ensureInitialized`() {
    var attempts = 0
    FirebaseConfig.initializerOverride = { _, options ->
      attempts++
      assertEquals("nursing-library-79f9f", options.projectId)
      if (attempts == 1) {
        throw IllegalStateException("Simulated cold-start Firebase init failure")
      }
    }

    val firstAttempt = FirebaseConfig.initialize(appContext)
    assertFalse("First failed attempt must return false", firstAttempt)
    assertTrue("Initialization attempt flag must be recorded", FirebaseConfig.hasAttemptedInitialization())
    assertFalse("Failed init must NOT lock FirebaseConfig as ready", FirebaseConfig.isReady())

    val retryAttempt = FirebaseConfig.ensureInitialized()
    assertTrue("Subsequent retry must succeed", retryAttempt)
    assertTrue("FirebaseConfig must report ready after retry", FirebaseConfig.isReady())
    assertEquals(2, attempts)
  }

  @Test
  fun `failed Firebase initialization with remembered session returns recoverable Retry instead of permanent logout`() = runBlocking {
    val student = sampleStudent()
    AppPreferences.setRememberMe(true, student.id, student.email)

    FirebaseConfig.initializerOverride = { _, _ ->
      throw IllegalStateException("Simulated transient Firebase boot failure")
    }
    assertFalse(FirebaseConfig.initialize(appContext))

    val repo = NursingRepository()
    val result = repo.checkStartupSession()

    assertTrue("Expected recoverable Error rather than silent Unauthenticated, got $result", result is NursingRepository.StartupSessionResult.Error)
    val err = result as NursingRepository.StartupSessionResult.Error
    assertTrue("Init failure with remembered session must allow Retry", err.isRecoverableNetworkError)
    assertTrue("Remember Me preference must remain preserved for Retry", AppPreferences.isRememberMeEnabledNow())
    assertEquals(student.id, AppPreferences.getRememberedUid())
  }

  @Test
  fun `cold start hydration waits for auth settlement even without legacy remembered UID and beyond 1_5s`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      hydrationDelayMs = 1_650L,
      serverProfileBehavior = { ProfileFetchResult.Found(student, fromCache = false) }
    )

    // Remember Me enabled (default true), no remembered_auth_uid stored yet
    assertTrue(AppPreferences.isRememberMeEnabledNow())
    assertNull(AppPreferences.getRememberedUid())

    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue("Must restore valid session even after >1.5s cold hydration without legacy UID", result is NursingRepository.StartupSessionResult.Authenticated)
    assertEquals(1, backend.waitForHydrationCalls)
    assertEquals(0, backend.signOutCalls)
    assertEquals(student.id, AppPreferences.getRememberedUid())
  }

  @Test
  fun `transient Firestore UNAVAILABLE error with cache miss never signs out and allows Retry`() = runBlocking {
    val student = sampleStudent()
    val backend = FakeStartupSessionBackend(
      persistedUser = PersistedAuthUser(student.id, student.email),
      tokenCheckBehavior = { AuthTokenCheckResult.Valid },
      serverProfileBehavior = { ProfileFetchResult.TransientError("UNAVAILABLE", "Temporary Firestore outage") },
      cacheProfileBehavior = { ProfileFetchResult.TransientError("OFFLINE_CACHE_MISS", "Empty local cache") }
    )

    AppPreferences.setRememberMe(true, student.id, student.email)
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val result = repo.checkStartupSession()

    assertTrue(result is NursingRepository.StartupSessionResult.Error)
    assertTrue((result as NursingRepository.StartupSessionResult.Error).isRecoverableNetworkError)
    assertEquals("Temporary Firestore error must never sign out FirebaseAuth", 0, backend.signOutCalls)
    assertNotNull(backend.persistedUser)
    assertTrue(AppPreferences.isRememberMeEnabledNow())
    assertEquals(student.id, AppPreferences.getRememberedUid())
  }
}
