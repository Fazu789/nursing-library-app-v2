package com.example

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppPreferences
import com.example.data.AppThemeMode
import com.example.data.AuthTokenCheckResult
import com.example.data.CredentialRetrieveResult
import com.example.data.CredentialSaveResult
import com.example.data.FirebaseConfig
import com.example.data.LocalPasswordCredentialBridge
import com.example.data.NursingRepository
import com.example.data.PasswordCredentialBridge
import com.example.data.PersistedAuthUser
import com.example.data.ProfileFetchResult
import com.example.data.SavedPasswordCredential
import com.example.data.StartupSessionBackend
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.NursingViewModel
import com.example.ui.StartupAuthState
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudentAccountEnableDisableRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var appContext: Context

  private class FakeSessionBackend(
    var persistedUser: PersistedAuthUser? = null,
    var tokenCheckBehavior: (forceRefresh: Boolean) -> AuthTokenCheckResult = { AuthTokenCheckResult.Valid },
    var serverProfileBehavior: suspend (uid: String) -> ProfileFetchResult = { ProfileFetchResult.NotFound },
    var cacheProfileBehavior: (uid: String) -> ProfileFetchResult = {
      ProfileFetchResult.TransientError("OFFLINE_CACHE_MISS", "No cached profile")
    }
  ) : StartupSessionBackend {
    var signOutCalls: Int = 0
    var serverFetchCalls: Int = 0
    var forceRefreshCalls: Int = 0

    override suspend fun resolveCurrentUser(waitForHydration: Boolean): PersistedAuthUser? =
      persistedUser

    override suspend fun verifyAuthToken(forceRefresh: Boolean): AuthTokenCheckResult {
      if (forceRefresh) forceRefreshCalls++
      return tokenCheckBehavior(forceRefresh)
    }

    override suspend fun fetchUserProfile(uid: String, preferCacheOnly: Boolean): ProfileFetchResult {
      return if (preferCacheOnly) {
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

  private class FakeCredentialBridge(
    val savedStore: MutableMap<String, String> = linkedMapOf()
  ) : PasswordCredentialBridge {
    var getAttempts = 0
    var saveAttempts = 0

    override suspend fun getSavedPassword(activityContext: Context): CredentialRetrieveResult {
      getAttempts++
      val first = savedStore.entries.firstOrNull() ?: return CredentialRetrieveResult.NoCredentials
      return CredentialRetrieveResult.Success(SavedPasswordCredential(first.key, first.value))
    }

    override suspend fun savePassword(
      activityContext: Context,
      email: String,
      password: String
    ): CredentialSaveResult {
      saveAttempts++
      savedStore[email.trim().lowercase()] = password
      return CredentialSaveResult.Saved
    }

    override suspend fun clearCredentialSession(appContext: Context) = Unit
  }

  private fun student(
    id: String = "uid_student_01",
    email: String = "priya.sharma@nursingcollege.edu",
    name: String = "Priya Sharma",
    isActive: Boolean = true
  ) = UserAccount(
    id = id,
    fullName = name,
    email = email,
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing (INC Curriculum)",
    institution = "AIIMS College of Nursing",
    semesterOrYear = 3,
    isActive = isActive
  )

  private fun admin(
    id: String = "uid_admin_01",
    email: String = "admin@nursingcollege.edu",
    isActive: Boolean = true
  ) = UserAccount(
    id = id,
    fullName = "Dr. Rajeshwar Rao",
    email = email,
    role = UserRole.ADMIN,
    course = "Administration",
    institution = "Nursing Library",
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

  @Test
  fun `active student login and resume status verification succeed`() = runBlocking {
    val active = student(isActive = true)
    val backend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(active.id, active.email),
      serverProfileBehavior = { ProfileFetchResult.Found(active.copy(semesterOrYear = 4), fromCache = false) }
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(active),
      startupSessionBackendOverride = backend
    )

    val loginResult = repo.login(active.email, "pass1234", remember = true)
    assertTrue(loginResult.isSuccess)
    assertTrue(AppPreferences.isRememberMeEnabledNow())

    val allowed = repo.verifyActiveUserStatusOnResume()
    assertTrue(allowed)
    assertEquals(1, backend.serverFetchCalls)
    assertEquals(0, backend.signOutCalls)
    assertEquals(active.id, repo.currentUser.value?.id)
    assertEquals(4, repo.currentUser.value?.semesterOrYear)
  }

  @Test
  fun `disabled student login fails with ACCOUNT_DISABLED_MESSAGE and clears remember me`() = runBlocking {
    val disabled = student(isActive = false)
    val repo = NursingRepository(useCloudBackend = false, initialUsers = listOf(disabled))
    AppPreferences.setRememberMe(true, disabled.id, disabled.email)

    val result = repo.login(disabled.email, "pass1234", remember = true)
    assertTrue(result.isFailure)
    assertEquals(NursingRepository.ACCOUNT_DISABLED_MESSAGE, result.exceptionOrNull()?.message)
    assertNull(repo.currentUser.value)
  }

  @Test
  fun `active session disabled on server is revoked immediately and shows disabled banner`() {
    val active = student(isActive = true)
    val disabled = active.copy(isActive = false)
    var currentlyActive = true

    val backend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(active.id, active.email),
      serverProfileBehavior = {
        ProfileFetchResult.Found(if (currentlyActive) active else disabled, fromCache = false)
      }
    )

    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val vm = NursingViewModel(repo)
    AppPreferences.setRememberMe(true, active.id, active.email)

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Authenticated
    }

    // Admin disables the student account remotely
    currentlyActive = false
    val allowed = runBlocking { repo.verifyActiveUserStatusOnResume() }
    assertFalse(allowed)
    assertEquals(1, backend.signOutCalls)
    assertNull(repo.currentUser.value)
    assertFalse("Remember Login must be cleared on deactivation", AppPreferences.isRememberMeEnabledNow())

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Unauthenticated
    }
    val state = vm.startupAuthState.value as StartupAuthState.Unauthenticated
    assertEquals(NursingRepository.ACCOUNT_DISABLED_MESSAGE, state.errorMessage)
    assertFalse(state.canRetrySessionRestore)

    // Render AuthScreen with the revoked reason and confirm banner is shown
    composeTestRule.setContent {
      MyApplicationTheme {
        AuthScreen(
          viewModel = vm,
          initialErrorMessage = state.errorMessage,
          onDismiss = {}
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_account_disabled_banner").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `active session revoked by Firebase Auth token invalidation signs out and clears remember me`() = runBlocking {
    val active = student(isActive = true)
    var tokenRevoked = false
    val backend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(active.id, active.email),
      tokenCheckBehavior = {
        if (tokenRevoked) AuthTokenCheckResult.InvalidAccount(NursingRepository.ACCOUNT_DISABLED_MESSAGE)
        else AuthTokenCheckResult.Valid
      },
      serverProfileBehavior = { ProfileFetchResult.Found(active, fromCache = false) }
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(active),
      startupSessionBackendOverride = backend
    )
    assertTrue(repo.login(active.email, "pass1234", remember = true).isSuccess)
    AppPreferences.setRememberMe(true, active.id, active.email)

    tokenRevoked = true
    val allowed = repo.verifyActiveUserStatusOnResume()
    assertFalse(allowed)
    assertEquals(1, backend.signOutCalls)
    assertNull(repo.currentUser.value)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertEquals(NursingRepository.ACCOUNT_DISABLED_MESSAGE, repo.sessionRevokedReason.value)
  }

  @Test
  fun `re-enabled account logs in again without losing user preferences`() = runBlocking {
    val initial = student(isActive = true)
    val repo = NursingRepository(useCloudBackend = false, initialUsers = listOf(initial, admin()))
    AppPreferences.setThemeMode(AppThemeMode.DARK)

    assertTrue(repo.login(initial.email, "pass1234", remember = true).isSuccess)
    val lastEmailBeforeDisable = AppPreferences.getLastSignInEmail()
    assertEquals(initial.email, lastEmailBeforeDisable)

    // Switch to admin and disable student
    repo.logout()
    assertTrue(repo.login("admin@nursingcollege.edu", "adminPass1", remember = true).isSuccess)
    val disableResult = repo.setUserAccountEnabledSuspend(initial.id, enabled = false)
    assertTrue(disableResult.isSuccess)
    assertFalse(disableResult.getOrThrow().isActive)

    // Student cannot log in while disabled
    repo.logout()
    assertTrue(repo.login(initial.email, "pass1234", remember = true).isFailure)

    // Admin re-enables student
    assertTrue(repo.login("admin@nursingcollege.edu", "adminPass1", remember = true).isSuccess)
    val enableResult = repo.setUserAccountEnabledSuspend(initial.id, enabled = true)
    assertTrue(enableResult.isSuccess)
    assertTrue(enableResult.getOrThrow().isActive)

    // Student can log in again and user preferences remain intact
    repo.logout()
    val reLogin = repo.login(initial.email, "pass1234", remember = true)
    assertTrue(reLogin.isSuccess)
    assertEquals(initial.id, repo.currentUser.value?.id)
    assertEquals(AppThemeMode.DARK, AppPreferences.themeMode.value)
    assertEquals(initial.email, AppPreferences.getLastSignInEmail())
  }

  @Test
  fun `remember login after disablement cannot bypass restriction on cold startup`() = runBlocking {
    val disabled = student(isActive = false)
    val backend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(disabled.id, disabled.email),
      serverProfileBehavior = { ProfileFetchResult.Found(disabled, fromCache = false) }
    )
    AppPreferences.setRememberMe(true, disabled.id, disabled.email)

    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val startupResult = repo.checkStartupSession()

    assertTrue(startupResult is NursingRepository.StartupSessionResult.Error)
    val error = startupResult as NursingRepository.StartupSessionResult.Error
    assertEquals(NursingRepository.ACCOUNT_DISABLED_MESSAGE, error.message)
    assertFalse("Disabled account must not be treated as recoverable offline error", error.isRecoverableNetworkError)
    assertEquals(1, backend.signOutCalls)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
    assertNull(repo.currentUser.value)
  }

  @Test
  fun `credential picker does not auto-prompt when disabled error banner is already shown`() {
    val disabled = student(isActive = false)
    val repo = NursingRepository(useCloudBackend = false, initialUsers = listOf(disabled))
    val vm = NursingViewModel(repo)
    val fakeBridge = FakeCredentialBridge(mutableMapOf(disabled.email to "savedPass123"))

    composeTestRule.setContent {
      CompositionLocalProvider(LocalPasswordCredentialBridge provides fakeBridge) {
        MyApplicationTheme {
          AuthScreen(
            viewModel = vm,
            initialErrorMessage = NursingRepository.ACCOUNT_DISABLED_MESSAGE,
            onDismiss = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    assertEquals(
      "Auto-prompt must not fire over Account Disabled banner",
      0,
      fakeBridge.getAttempts
    )
    composeTestRule.onNodeWithTag("auth_account_disabled_banner").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `offline error during resume keeps active user signed in while cached disabled profile blocks startup`() = runBlocking {
    val active = student(isActive = true)
    val resumeBackend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(active.id, active.email),
      serverProfileBehavior = {
        ProfileFetchResult.TransientError("UNAVAILABLE", "Offline right now")
      }
    )
    val resumeRepo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(active),
      startupSessionBackendOverride = resumeBackend
    )
    assertTrue(resumeRepo.login(active.email, "pass1234", remember = true).isSuccess)
    assertTrue(resumeRepo.verifyActiveUserStatusOnResume())
    assertEquals(0, resumeBackend.signOutCalls)
    assertEquals(active.id, resumeRepo.currentUser.value?.id)

    // Meanwhile, a cached disabled profile during offline cold startup must be strictly blocked
    val disabled = active.copy(isActive = false)
    val offlineDisabledBackend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(disabled.id, disabled.email),
      tokenCheckBehavior = { AuthTokenCheckResult.TransientNetworkError("Offline") },
      cacheProfileBehavior = { ProfileFetchResult.Found(disabled, fromCache = true) }
    )
    AppPreferences.setRememberMe(true, disabled.id, disabled.email)
    val offlineRepo = NursingRepository(
      useCloudBackend = false,
      startupSessionBackendOverride = offlineDisabledBackend
    )
    val startupResult = offlineRepo.checkStartupSession()
    assertTrue(startupResult is NursingRepository.StartupSessionResult.Error)
    assertEquals(
      NursingRepository.ACCOUNT_DISABLED_MESSAGE,
      (startupResult as NursingRepository.StartupSessionResult.Error).message
    )
    assertEquals(1, offlineDisabledBackend.signOutCalls)
    assertFalse(AppPreferences.isRememberMeEnabledNow())
  }

  @Test
  fun `stale resume verification never revokes a newly signed in student session`() = runBlocking {
    val firstStudent = student(id = "uid_first", email = "first@nursingcollege.edu", isActive = true)
    val secondStudent = student(id = "uid_second", email = "second@nursingcollege.edu", isActive = true)

    val backend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(firstStudent.id, firstStudent.email),
      serverProfileBehavior = { uid ->
        if (uid == firstStudent.id) {
          delay(120L)
          ProfileFetchResult.Found(firstStudent.copy(isActive = false), fromCache = false)
        } else {
          ProfileFetchResult.Found(secondStudent, fromCache = false)
        }
      }
    )

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(firstStudent, secondStudent),
      startupSessionBackendOverride = backend
    )
    assertTrue(repo.login(firstStudent.email, "pass1234", remember = true).isSuccess)

    val staleJob = async { repo.verifyActiveUserStatusOnResume() }
    delay(25L)
    repo.logout()
    backend.persistedUser = PersistedAuthUser(secondStudent.id, secondStudent.email)
    assertTrue(repo.login(secondStudent.email, "pass1234", remember = true).isSuccess)

    val staleResult = staleJob.await()
    assertTrue("Stale check must abort cleanly without revoking newer session", staleResult)
    assertEquals(secondStudent.id, repo.currentUser.value?.id)
    assertNull(repo.sessionRevokedReason.value)
  }

  @Test
  fun `admin account cannot disable self or another admin account`() = runBlocking {
    val primaryAdmin = admin(id = "uid_admin_primary", email = "admin1@nursingcollege.edu")
    val secondaryAdmin = admin(id = "uid_admin_secondary", email = "admin2@nursingcollege.edu")
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(primaryAdmin, secondaryAdmin)
    )
    assertTrue(repo.login(primaryAdmin.email, "adminPass1", remember = true).isSuccess)

    val selfDisable = repo.setUserAccountEnabledSuspend(primaryAdmin.id, enabled = false)
    assertTrue(selfDisable.isFailure)
    assertTrue(repo.allUsers.value.firstOrNull { it.id == primaryAdmin.id }?.isActive == true)

    val otherAdminDisable = repo.setUserAccountEnabledSuspend(secondaryAdmin.id, enabled = false)
    assertTrue(otherAdminDisable.isFailure)
    assertTrue(repo.allUsers.value.firstOrNull { it.id == secondaryAdmin.id }?.isActive == true)
  }

  @Test
  fun `parseIsActiveValue handles malformed and non-boolean values safely`() {
    val repo = NursingRepository(useCloudBackend = false)

    assertTrue(repo.parseIsActiveValue(null))
    assertTrue(repo.parseIsActiveValue(true))
    assertFalse(repo.parseIsActiveValue(false))
    assertTrue(repo.parseIsActiveValue(1))
    assertFalse(repo.parseIsActiveValue(0))
    assertTrue(repo.parseIsActiveValue("active"))
    assertTrue(repo.parseIsActiveValue("enabled"))
    assertTrue(repo.parseIsActiveValue("true"))
    assertFalse(repo.parseIsActiveValue("disabled"))
    assertFalse(repo.parseIsActiveValue("inactive"))
    assertFalse(repo.parseIsActiveValue("deactivated"))
    assertFalse(repo.parseIsActiveValue("false"))
    assertFalse(repo.parseIsActiveValue("0"))
    // Unknown strings and arbitrary objects fail closed
    assertFalse(repo.parseIsActiveValue("unknown_status"))
    assertFalse(repo.parseIsActiveValue(mapOf("flag" to true)))
    assertFalse(repo.parseIsActiveValue(listOf(true)))
  }

  @Test
  fun `viewModel ensureActiveUserStatusOnResume triggers check and throttles rapid duplicates`() {
    val active = student(isActive = true)
    val backend = FakeSessionBackend(
      persistedUser = PersistedAuthUser(active.id, active.email),
      serverProfileBehavior = { ProfileFetchResult.Found(active, fromCache = false) }
    )
    val repo = NursingRepository(useCloudBackend = false, startupSessionBackendOverride = backend)
    val vm = NursingViewModel(repo)
    AppPreferences.setRememberMe(true, active.id, active.email)

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      vm.startupAuthState.value is StartupAuthState.Authenticated
    }
    val baselineFetches = backend.serverFetchCalls

    vm.ensureActiveUserStatusOnResume()
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      backend.serverFetchCalls >= baselineFetches + 1
    }
    assertEquals(baselineFetches + 1, backend.serverFetchCalls)

    // Immediate duplicate call should be throttled
    vm.ensureActiveUserStatusOnResume()
    composeTestRule.waitForIdle()
    assertEquals(baselineFetches + 1, backend.serverFetchCalls)

    // Forced call bypasses cooldown
    vm.ensureActiveUserStatusOnResume(force = true)
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      backend.serverFetchCalls >= baselineFetches + 2
    }
    assertEquals(baselineFetches + 2, backend.serverFetchCalls)
    assertNotNull(repo.currentUser.value)
  }
}
