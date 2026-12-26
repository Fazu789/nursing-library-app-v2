package com.example

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.autofill.Autofill
import androidx.compose.ui.autofill.AutofillNode
import androidx.compose.ui.autofill.AutofillTree
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.platform.LocalAutofill
import androidx.compose.ui.platform.LocalAutofillTree
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.AndroidPasswordCredentialBridge
import com.example.data.AppPreferences
import com.example.data.CredentialRetrieveResult
import com.example.data.CredentialSaveResult
import com.example.data.LocalPasswordCredentialBridge
import com.example.data.NursingRepository
import com.example.data.PasswordCredentialBridge
import com.example.data.SavedPasswordCredential
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.AuthMode
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.StartupAuthState
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GooglePasswordManagerRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    AppPreferences.resetAllForTesting(context)
  }

  /**
   * Simulates a device Credential Provider (e.g. Google Password Manager) storing multiple
   * role accounts (Student, Teacher, Admin) without bypassing Firebase authentication.
   */
  private class FakeMultiAccountCredentialBridge(
    var saveBehavior: CredentialSaveResult = CredentialSaveResult.Saved,
    var forceUnavailable: Boolean = false
  ) : PasswordCredentialBridge {
    val savedStore = linkedMapOf<String, String>()
    val saveAttempts = mutableListOf<String>()
    val getAttempts = mutableListOf<Int>()
    var clearSessionCalls = 0
    var nextPickedEmail: String? = null
    var cancelNextGet = false

    override suspend fun getSavedPassword(activityContext: Context): CredentialRetrieveResult {
      getAttempts.add(savedStore.size)
      if (forceUnavailable) return CredentialRetrieveResult.ProviderUnavailable
      if (cancelNextGet) {
        cancelNextGet = false
        return CredentialRetrieveResult.Cancelled
      }
      if (savedStore.isEmpty()) return CredentialRetrieveResult.NoCredentials

      val targetEmail = nextPickedEmail ?: savedStore.keys.first()
      val password = savedStore[targetEmail] ?: return CredentialRetrieveResult.NoCredentials
      return CredentialRetrieveResult.Success(SavedPasswordCredential(targetEmail, password))
    }

    override suspend fun savePassword(
      activityContext: Context,
      email: String,
      password: String
    ): CredentialSaveResult {
      saveAttempts.add(email.trim().lowercase())
      if (forceUnavailable) return CredentialSaveResult.ProviderUnavailable
      return when (saveBehavior) {
        CredentialSaveResult.Saved -> {
          savedStore[email.trim().lowercase()] = password
          CredentialSaveResult.Saved
        }
        else -> saveBehavior
      }
    }

    override suspend fun clearCredentialSession(appContext: Context) {
      clearSessionCalls++
    }
  }

  /**
   * Enforces strict email + password verification before calling NursingRepository.login()
   * and applyAuthenticatedNavigation(), ensuring autofilled credentials cannot bypass auth.
   */
  private class VerifiedAuthTestViewModel(
    private val repo: NursingRepository,
    private val validPasswords: MutableMap<String, String>
  ) : NursingViewModel(repo) {
    val verifiedLoginEmails = mutableListOf<String>()

    override suspend fun loginSuspend(
      email: String,
      pass: String,
      remember: Boolean,
      onBeforeNavigate: (suspend (UserAccount) -> Unit)?
    ): Result<UserAccount> {
      val cleanEmail = email.trim().lowercase()
      val expectedPass = validPasswords[cleanEmail]
      if (expectedPass == null || expectedPass != pass) {
        return Result.failure(IllegalArgumentException("Invalid email address or password."))
      }
      val res = repo.login(cleanEmail, pass, remember)
      if (res.isSuccess) {
        val account = res.getOrThrow()
        verifiedLoginEmails.add(account.email)
        AppPreferences.setRememberMe(
          enabled = remember,
          uid = if (remember) account.id else null,
          email = if (remember) account.email else null
        )
        onBeforeNavigate?.invoke(account)
        applyAuthenticatedNavigation(account)
      }
      return res
    }

    override suspend fun registerUserSuspend(
      fullName: String,
      email: String,
      pass: String,
      confirmPass: String,
      course: String,
      institution: String,
      semesterOrYear: Int,
      role: UserRole,
      remember: Boolean,
      onBeforeNavigate: (suspend (UserAccount) -> Unit)?
    ): Result<UserAccount> {
      val res = repo.registerUser(
        fullName, email, pass, confirmPass, course, institution, semesterOrYear, role
      )
      if (res.isSuccess) {
        val account = res.getOrThrow()
        validPasswords[account.email.trim().lowercase()] = pass
        AppPreferences.setRememberMe(
          enabled = remember,
          uid = if (remember) account.id else null,
          email = if (remember) account.email else null
        )
        AppPreferences.saveLastSignInEmail(account.email)
        onBeforeNavigate?.invoke(account)
        applyAuthenticatedNavigation(account)
      }
      return res
    }
  }

  @Test
  fun `multi-account save switch and autofill verification across Student Teacher and Admin`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    AppPreferences.init(context)

    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val passwords = mutableMapOf(
      "faizan@nursing.edu" to "StudentPass#123",
      "rajesh.kumar@nursing.edu" to "TeacherPass#456",
      "admin@nursinglibrary.org" to "AdminPass#789"
    )
    val viewModel = VerifiedAuthTestViewModel(repo, passwords)
    val fakeBridge = FakeMultiAccountCredentialBridge()
    fakeBridge.cancelNextGet = true // Initial auto-prompt cancelled so user enters Student manually

    composeTestRule.setContent {
      MyApplicationTheme {
        CompositionLocalProvider(LocalPasswordCredentialBridge provides fakeBridge) {
          val dest by viewModel.currentDestination.collectAsState()
          val startupState by viewModel.startupAuthState.collectAsState()
          if (startupState is StartupAuthState.Authenticated && dest !is ScreenDestination.Auth) {
            // Authenticated placeholder representing Main/Admin destination
            androidx.compose.material3.Text(
              text = "ACTIVE:${viewModel.currentUser.collectAsState().value?.role?.name}:${dest::class.simpleName}"
            )
          } else {
            AuthScreen(
              viewModel = viewModel,
              initialMode = AuthMode.LOGIN,
              onDismiss = {
                if (viewModel.currentDestination.value is ScreenDestination.Auth) {
                  viewModel.navigateBack()
                }
              }
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    // 1. Login with Student account manually and save password
    composeTestRule.onNodeWithTag("login_email_input").performTextReplacement("faizan@nursing.edu")
    composeTestRule.onNodeWithTag("login_password_input").performTextReplacement("StudentPass#123")
    composeTestRule.onNodeWithTag("login_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.STUDENT, viewModel.currentUser.value?.role)
    assertEquals("StudentPass#123", fakeBridge.savedStore["faizan@nursing.edu"])
    assertEquals(1, fakeBridge.saveAttempts.size)
    // Verify AppPreferences never stores plaintext password
    val rawPrefs = context.getSharedPreferences("nursing_library_prefs", Context.MODE_PRIVATE).all
    assertFalse(rawPrefs.values.any { it.toString().contains("StudentPass#123") })

    // 2. Switch to Teacher account manually and save Teacher password
    fakeBridge.cancelNextGet = true
    viewModel.navigateTo(ScreenDestination.Auth(AuthMode.LOGIN))
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("login_email_input").performTextReplacement("rajesh.kumar@nursing.edu")
    composeTestRule.onNodeWithTag("login_password_input").performTextReplacement("TeacherPass#456")
    composeTestRule.onNodeWithTag("login_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.TEACHER, viewModel.currentUser.value?.role)
    assertEquals("TeacherPass#456", fakeBridge.savedStore["rajesh.kumar@nursing.edu"])
    assertEquals(2, fakeBridge.savedStore.size)

    // 3. Switch back to Student by selecting Student from saved accounts
    fakeBridge.nextPickedEmail = "faizan@nursing.edu"
    viewModel.navigateTo(ScreenDestination.Auth(AuthMode.LOGIN))
    composeTestRule.waitForIdle()

    // Auto-prompt selected faizan@nursing.edu, verified with Auth, and signed in without re-saving identical password
    assertEquals(UserRole.STUDENT, viewModel.currentUser.value?.role)
    assertEquals("faizan@nursing.edu", viewModel.verifiedLoginEmails.last())
    assertEquals(2, fakeBridge.saveAttempts.size)

    // 4. Save Admin credentials and verify Admin role & isolation when switching back to Student
    fakeBridge.cancelNextGet = true
    viewModel.navigateTo(ScreenDestination.Auth(AuthMode.LOGIN))
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("login_email_input").performTextReplacement("admin@nursinglibrary.org")
    composeTestRule.onNodeWithTag("login_password_input").performTextReplacement("AdminPass#789")
    composeTestRule.onNodeWithTag("login_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.ADMIN, viewModel.currentUser.value?.role)
    assertEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)
    assertEquals(3, fakeBridge.savedStore.size)

    // Switch back to Student via explicit saved account picker button
    fakeBridge.nextPickedEmail = "faizan@nursing.edu"
    viewModel.navigateTo(ScreenDestination.Auth(AuthMode.LOGIN))
    composeTestRule.waitForIdle()

    assertEquals(UserRole.STUDENT, viewModel.currentUser.value?.role)
    assertNotEquals(ScreenDestination.AdminDashboard, viewModel.currentDestination.value)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
  }

  @Test
  fun `autofilled stale credentials must still fail Firebase verification and allow saving updated password`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val passwords = mutableMapOf("faizan@nursing.edu" to "UpdatedNewPass#99")
    val viewModel = VerifiedAuthTestViewModel(repo, passwords)
    val fakeBridge = FakeMultiAccountCredentialBridge().apply {
      savedStore["faizan@nursing.edu"] = "StaleOldPass#01"
      nextPickedEmail = "faizan@nursing.edu"
      cancelNextGet = true // Wait for explicit tap on saved account button
    }

    composeTestRule.setContent {
      MyApplicationTheme {
        CompositionLocalProvider(LocalPasswordCredentialBridge provides fakeBridge) {
          AuthScreen(viewModel = viewModel, initialMode = AuthMode.LOGIN, onDismiss = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    // Explicit click on "Use Saved Account" returns stale password -> must NOT bypass authentication
    composeTestRule.onNodeWithTag("login_saved_credentials_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertNull("Stale saved credential must not authenticate", viewModel.currentUser.value)
    composeTestRule.onNodeWithTag("login_error_message").assertIsDisplayed()

    // User types new password and signs in -> savePassword offers to update Google Password Manager
    composeTestRule.onNodeWithTag("login_password_input").performTextReplacement("UpdatedNewPass#99")
    composeTestRule.onNodeWithTag("login_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.STUDENT, viewModel.currentUser.value?.role)
    assertEquals("UpdatedNewPass#99", fakeBridge.savedStore["faizan@nursing.edu"])
  }

  @Test
  fun `declining password save unavailable provider and guest mode are handled gracefully`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val passwords = mutableMapOf("faizan@nursing.edu" to "StudentPass#123")
    val viewModel = VerifiedAuthTestViewModel(repo, passwords)
    val fakeBridge = FakeMultiAccountCredentialBridge(
      saveBehavior = CredentialSaveResult.Cancelled,
      forceUnavailable = true
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        CompositionLocalProvider(LocalPasswordCredentialBridge provides fakeBridge) {
          AuthScreen(viewModel = viewModel, initialMode = AuthMode.LOGIN, onDismiss = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    // Initial silent unavailable provider check does not show an error banner
    composeTestRule.onNodeWithTag("credential_status_banner").assertDoesNotExist()

    // User explicitly taps Use Saved Account -> shows helpful fallback banner without blocking login
    composeTestRule.onNodeWithTag("login_saved_credentials_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("credential_status_banner").assertIsDisplayed()

    // User declines saving or provider is unavailable -> manual login still succeeds cleanly
    fakeBridge.forceUnavailable = false
    composeTestRule.onNodeWithTag("login_email_input").performTextReplacement("faizan@nursing.edu")
    composeTestRule.onNodeWithTag("login_password_input").performTextReplacement("StudentPass#123")
    composeTestRule.onNodeWithTag("login_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.STUDENT, viewModel.currentUser.value?.role)
    assertTrue("Declined save must not store password in bridge", fakeBridge.savedStore.isEmpty())

    // Logout leaves user Unauthenticated with zero Demo or Guest Mode buttons and no extra credential saves
    viewModel.logout()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("demo_login_student_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("continue_as_guest_btn").assertDoesNotExist()

    assertTrue(viewModel.startupAuthState.value is StartupAuthState.Unauthenticated)
    assertNull(viewModel.currentUser.value)
    assertEquals(1, fakeBridge.saveAttempts.size) // Unchanged from the manual login above
  }

  @OptIn(ExperimentalComposeUiApi::class)
  @Test
  fun `login and register fields expose Compose Autofill nodes for Android Password Manager`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    val fakeBridge = FakeMultiAccountCredentialBridge()
    val customAutofillTree = AutofillTree()

    composeTestRule.setContent {
      MyApplicationTheme {
        CompositionLocalProvider(
          LocalPasswordCredentialBridge provides fakeBridge,
          LocalAutofillTree provides customAutofillTree
        ) {
          AuthScreen(viewModel = viewModel, initialMode = AuthMode.LOGIN, onDismiss = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    val loginTypes = customAutofillTree.children.values.flatMap { it.autofillTypes }.toSet()
    assertTrue("Login email must declare EmailAddress autofill", loginTypes.contains(AutofillType.EmailAddress))
    assertTrue("Login email must declare Username autofill", loginTypes.contains(AutofillType.Username))
    assertTrue("Login password must declare Password autofill", loginTypes.contains(AutofillType.Password))

    // Simulate Android Autofill framework filling login email and password nodes
    val emailNode = customAutofillTree.children.values.first { it.autofillTypes.contains(AutofillType.EmailAddress) }
    val passwordNode = customAutofillTree.children.values.first { it.autofillTypes.contains(AutofillType.Password) }
    composeTestRule.runOnUiThread {
      customAutofillTree.performAutofill(emailNode.id, "faizan@nursing.edu")
      customAutofillTree.performAutofill(passwordNode.id, "AutofillPass#1")
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("login_email_input").assertTextContains("faizan@nursing.edu")

    // Switch to Register tab and confirm NewUsername / NewPassword autofill nodes
    composeTestRule.onNodeWithTag("tab_register").performClick()
    composeTestRule.waitForIdle()

    val regTypes = customAutofillTree.children.values.flatMap { it.autofillTypes }.toSet()
    assertTrue("Register name must declare PersonFullName", regTypes.contains(AutofillType.PersonFullName))
    assertTrue("Register email must declare NewUsername", regTypes.contains(AutofillType.NewUsername))
    assertTrue("Register password must declare NewPassword", regTypes.contains(AutofillType.NewPassword))
  }

  @Test
  fun `AndroidPasswordCredentialBridge degrades gracefully without provider or active Activity on SDK 36`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = AndroidPasswordCredentialBridge()

    val retrieveResult = bridge.getSavedPassword(context)
    assertTrue(
      "Expected graceful ProviderUnavailable/NoCredentials without Activity or provider, got $retrieveResult",
      retrieveResult is CredentialRetrieveResult.ProviderUnavailable ||
        retrieveResult is CredentialRetrieveResult.NoCredentials
    )

    val saveResult = bridge.savePassword(context, "faizan@nursing.edu", "SecretPass#123")
    assertTrue(
      "Expected graceful ProviderUnavailable without Activity or provider, got $saveResult",
      saveResult is CredentialSaveResult.ProviderUnavailable
    )

    val blankSave = bridge.savePassword(context, "   ", "SecretPass#123")
    assertEquals(CredentialSaveResult.Cancelled, blankSave)

    // clearCredentialSession should never throw when unconfigured
    bridge.clearCredentialSession(context)
  }

  @Test
  fun `after logout login remembers last email preserves password manager credentials and waits for credential clear`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val passwords = mutableMapOf("faizan@nursing.edu" to "StudentPass#123")
    val viewModel = VerifiedAuthTestViewModel(repo, passwords)
    val fakeBridge = FakeMultiAccountCredentialBridge().apply {
      savedStore["faizan@nursing.edu"] = "StudentPass#123"
      cancelNextGet = true // User dismisses picker after logout so we can inspect prefilled email
    }

    // 1. User signs in and then explicitly logs out
    assertTrue(repo.login("faizan@nursing.edu", "StudentPass#123", remember = true).isSuccess)
    assertEquals("faizan@nursing.edu", AppPreferences.getLastSignInEmail())

    viewModel.logout()
    assertFalse("Remember Me session must be cleared on logout", AppPreferences.isRememberMeEnabledNow())
    assertNull("Remembered UID must be cleared on logout", AppPreferences.getRememberedUid())
    assertNull("Remembered session email must be cleared on logout", AppPreferences.getRememberedEmail())
    assertEquals(
      "Last signed-in email must still be remembered for Login prefill after logout",
      "faizan@nursing.edu",
      AppPreferences.getLastSignInEmail()
    )
    assertEquals(
      "Saved credentials in Android password manager must remain intact after logout",
      "StudentPass#123",
      fakeBridge.savedStore["faizan@nursing.edu"]
    )
    val rawPrefs = context.getSharedPreferences("nursing_library_prefs", Context.MODE_PRIVATE).all
    assertFalse(
      "SharedPreferences must never contain plaintext passwords",
      rawPrefs.values.any { it.toString().contains("StudentPass#123") }
    )

    // 2. Render AuthScreen while clearCredentialSession is still running -> must NOT race getSavedPassword
    val clearingState = mutableStateOf(true)
    composeTestRule.setContent {
      MyApplicationTheme {
        CompositionLocalProvider(LocalPasswordCredentialBridge provides fakeBridge) {
          AuthScreen(
            viewModel = viewModel,
            initialMode = AuthMode.LOGIN,
            waitForCredentialClear = clearingState.value,
            onDismiss = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("login_email_input").assertTextContains("faizan@nursing.edu")
    assertEquals("Must wait for clearCredentialSession before calling getSavedPassword", 0, fakeBridge.getAttempts.size)

    // 3. Once clearCredentialSession completes, auto-prompt fires cleanly even though email is prefilled
    clearingState.value = false
    composeTestRule.waitForIdle()

    assertEquals("Auto-prompt should invoke Credential Manager after clear completes", 1, fakeBridge.getAttempts.size)
    composeTestRule.onNodeWithTag("login_email_input").assertTextContains("faizan@nursing.edu")

    // 4. Tapping Use Saved Account picks the preserved credential and authenticates
    fakeBridge.nextPickedEmail = "faizan@nursing.edu"
    composeTestRule.onNodeWithTag("login_saved_credentials_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.STUDENT, viewModel.currentUser.value?.role)
    assertEquals("faizan@nursing.edu", viewModel.verifiedLoginEmails.last())
  }

  @OptIn(ExperimentalComposeUiApi::class)
  @Test
  fun `focusing login email and password fields triggers Android Autofill requestAutofillForNode`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    val fakeBridge = FakeMultiAccountCredentialBridge().apply { forceUnavailable = true }
    val customAutofillTree = AutofillTree()
    val requestedNodes = mutableListOf<AutofillNode>()
    val canceledNodes = mutableListOf<AutofillNode>()
    val recordingAutofill = object : Autofill {
      override fun requestAutofillForNode(autofillNode: AutofillNode) {
        requestedNodes.add(autofillNode)
      }

      override fun cancelAutofillForNode(autofillNode: AutofillNode) {
        canceledNodes.add(autofillNode)
      }
    }

    composeTestRule.setContent {
      MyApplicationTheme {
        CompositionLocalProvider(
          LocalPasswordCredentialBridge provides fakeBridge,
          LocalAutofill provides recordingAutofill,
          LocalAutofillTree provides customAutofillTree
        ) {
          AuthScreen(viewModel = viewModel, initialMode = AuthMode.LOGIN, onDismiss = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    assertTrue("No spurious autofill requests before focus", requestedNodes.isEmpty())

    // Tap email OutlinedTextField -> inner BasicTextField gets focus -> hasFocus triggers requestAutofillForNode
    composeTestRule.onNodeWithTag("login_email_input").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertTrue(
      "Focusing email OutlinedTextField must request Autofill for EmailAddress/Username node",
      requestedNodes.any { it.autofillTypes.contains(AutofillType.EmailAddress) }
    )

    // Tap password OutlinedTextField -> cancels email autofill and requests password autofill
    composeTestRule.onNodeWithTag("login_password_input").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertTrue(
      "Leaving email field must cancel its Autofill node",
      canceledNodes.any { it.autofillTypes.contains(AutofillType.EmailAddress) }
    )
    assertTrue(
      "Focusing password OutlinedTextField must request Autofill for Password node",
      requestedNodes.any { it.autofillTypes.contains(AutofillType.Password) }
    )
  }

  @Test
  fun `registration offers native Save Password and unavailable provider never blocks login or shows misleading save banner`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val passwords = mutableMapOf<String, String>()
    val viewModel = VerifiedAuthTestViewModel(repo, passwords)
    val fakeBridge = FakeMultiAccountCredentialBridge()

    composeTestRule.setContent {
      MyApplicationTheme {
        CompositionLocalProvider(LocalPasswordCredentialBridge provides fakeBridge) {
          AuthScreen(viewModel = viewModel, initialMode = AuthMode.REGISTER, onDismiss = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("reg_name_input").performTextReplacement("Dr. Meera Iyer")
    composeTestRule.onNodeWithTag("reg_email_input").performTextReplacement("meera.iyer@nursing.edu")
    composeTestRule.onNodeWithTag("reg_password_input").performTextReplacement("EducatorPass#2026")
    composeTestRule.onNodeWithTag("reg_confirm_password_input").performTextReplacement("EducatorPass#2026")
    composeTestRule.onNodeWithTag("reg_role_teacher_chip").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("register_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.TEACHER, viewModel.currentUser.value?.role)
    assertEquals("EducatorPass#2026", fakeBridge.savedStore["meera.iyer@nursing.edu"])
    assertEquals("meera.iyer@nursing.edu", AppPreferences.getLastSignInEmail())

    val rawPrefs = context.getSharedPreferences("nursing_library_prefs", Context.MODE_PRIVATE).all
    assertFalse(rawPrefs.values.any { it.toString().contains("EducatorPass#2026") })

    // Verify manual login succeeds cleanly when Google Password Manager is unavailable,
    // with no misleading "password saved" message.
    viewModel.logout()
    composeTestRule.waitForIdle()
    fakeBridge.forceUnavailable = true
    composeTestRule.onNodeWithTag("tab_login").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("login_email_input").performScrollTo().performTextReplacement("meera.iyer@nursing.edu")
    composeTestRule.onNodeWithTag("login_password_input").performScrollTo().performTextReplacement("EducatorPass#2026")
    composeTestRule.onNodeWithTag("login_submit_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    assertEquals(UserRole.TEACHER, viewModel.currentUser.value?.role)
    composeTestRule.onAllNodesWithText("Password saved", substring = true, ignoreCase = true)
      .assertCountEquals(0)
  }

  @Test
  fun `manifest omits broken unhosted asset_statements and preserves unique Nursing Library applicationId`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appInfo = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
    assertFalse(
      "Unhosted 404 asset_statements meta-data should not be declared for native app-scoped password saving",
      appInfo.metaData?.containsKey("asset_statements") == true
    )
    assertEquals("com.aistudio.nursinglibrary.qjxv", BuildConfig.APPLICATION_ID)
  }
}
