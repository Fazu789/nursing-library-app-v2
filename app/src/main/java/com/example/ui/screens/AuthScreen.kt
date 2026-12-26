package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillNode
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAutofill
import androidx.compose.ui.platform.LocalAutofillTree
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.data.AppPreferences
import com.example.data.CredentialRetrieveResult
import com.example.data.LocalPasswordCredentialBridge
import com.example.data.SavedPasswordCredential
import com.example.data.model.NursingCourseOption
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.AuthMode
import com.example.ui.NursingViewModel
import com.example.ui.components.NursingLogoImage
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun AuthScreen(
  viewModel: NursingViewModel,
  initialMode: AuthMode = AuthMode.LOGIN,
  prefilledUid: String? = null,
  prefilledEmail: String? = null,
  initialErrorMessage: String? = null,
  canRetrySessionRestore: Boolean = false,
  onRetrySessionRestore: (() -> Unit)? = null,
  waitForCredentialClear: Boolean = false,
  onDismiss: () -> Unit
) {
  var authMode by remember { mutableStateOf(initialMode) }
  val currentUser by viewModel.currentUser.collectAsState()
  val coroutineScope = rememberCoroutineScope()
  val context = LocalContext.current
  val focusManager = LocalFocusManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val credentialBridge = LocalPasswordCredentialBridge.current
  var isSubmitting by remember { mutableStateOf(false) }
  var isLoadingSavedCredential by remember { mutableStateOf(false) }
  var hasAttemptedAutoCredentialPrompt by rememberSaveable { mutableStateOf(false) }
  var credentialStatusMsg by remember { mutableStateOf<String?>(null) }
  var lastPickedCredential by remember { mutableStateOf<SavedPasswordCredential?>(null) }

  // Login Form States (prefills only non-sensitive last signed-in email; NEVER stores passwords)
  val rememberedLastEmail = remember { AppPreferences.getLastSignInEmail().orEmpty() }
  var loginEmail by remember {
    mutableStateOf(prefilledEmail?.takeIf { it.isNotBlank() } ?: rememberedLastEmail)
  }
  var loginPassword by remember { mutableStateOf("") }
  var loginPasswordVisible by remember { mutableStateOf(false) }
  var rememberSession by rememberSaveable { mutableStateOf(true) }
  var loginError by remember { mutableStateOf(initialErrorMessage) }
  var loginSuccessMsg by remember { mutableStateOf<String?>(null) }
  var missingProfileUid by remember { mutableStateOf(prefilledUid) }
  var missingProfileEmail by remember { mutableStateOf(prefilledEmail) }

  LaunchedEffect(initialErrorMessage) {
    if (initialErrorMessage != null) {
      loginError = initialErrorMessage
    }
  }

  // Register Form States (declared above login helper for ProfileNotFoundException prefill)
  var regRole by remember { mutableStateOf(UserRole.STUDENT) }
  var regFullName by remember { mutableStateOf("") }
  var regEmail by remember { mutableStateOf(prefilledEmail ?: "") }
  var regPassword by remember { mutableStateOf("") }
  var regConfirmPassword by remember { mutableStateOf("") }
  var regPasswordVisible by remember { mutableStateOf(false) }
  var regSelectedCourse by remember { mutableStateOf(NursingCourseOption.BSC_NURSING.label) }
  var courseDropdownExpanded by remember { mutableStateOf(false) }
  var regInstitution by remember { mutableStateOf("") }
  var regSemester by remember { mutableStateOf(1) }
  var regError by remember { mutableStateOf<String?>(null) }
  var regSuccessMsg by remember { mutableStateOf<String?>(null) }

  val noSavedAccountsText = stringResource(R.string.no_saved_accounts_found)
  val providerUnavailableText = stringResource(R.string.credential_provider_unavailable)

  suspend fun performEmailPasswordLogin(
    emailToUse: String,
    passwordToUse: String,
    fromCredentialPicker: Boolean
  ) {
    isSubmitting = true
    loginError = null
    loginSuccessMsg = null
    credentialStatusMsg = null
    val trimmedEmail = emailToUse.trim()
    try {
      val matchesPickedCredential = fromCredentialPicker || (
        lastPickedCredential != null &&
          lastPickedCredential!!.email.equals(trimmedEmail, ignoreCase = true) &&
          lastPickedCredential!!.password == passwordToUse
        )
      val res = viewModel.loginSuspend(
        email = trimmedEmail,
        pass = passwordToUse,
        remember = rememberSession,
        onBeforeNavigate = { verifiedAccount ->
          if (!matchesPickedCredential && passwordToUse.isNotBlank()) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            credentialBridge.savePassword(
              activityContext = context,
              email = verifiedAccount.email.ifBlank { trimmedEmail },
              password = passwordToUse
            )
          }
        }
      )
      if (res.isSuccess) {
        loginPassword = ""
        lastPickedCredential = null
        loginSuccessMsg = "Welcome back, ${res.getOrNull()?.fullName}!"
        onDismiss()
      } else {
        val ex = res.exceptionOrNull()
        if (ex is com.example.data.ProfileNotFoundException) {
          missingProfileUid = ex.uid
          missingProfileEmail = ex.email
          regEmail = ex.email
          if (regFullName.isBlank()) {
            regFullName = ex.email.substringBefore("@").replace(".", " ")
              .replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString() }
          }
          authMode = AuthMode.COMPLETE_PROFILE
        } else {
          val errorMsg = ex?.message ?: "Login failed"
          if (errorMsg.contains("deactivated", ignoreCase = true) ||
            errorMsg.contains("disabled", ignoreCase = true)
          ) {
            lastPickedCredential = null
            loginPassword = ""
          }
          loginError = errorMsg
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      loginError = e.message ?: "An unexpected error occurred during login."
    } finally {
      isSubmitting = false
    }
  }

  suspend fun requestSavedCredentials(userInitiated: Boolean) {
    if (isLoadingSavedCredential || isSubmitting) return
    isLoadingSavedCredential = true
    if (userInitiated) {
      loginError = null
      credentialStatusMsg = null
    }
    try {
      when (val result = credentialBridge.getSavedPassword(context)) {
        is CredentialRetrieveResult.Success -> {
          val cred = result.credential
          loginEmail = cred.email
          loginPassword = cred.password
          lastPickedCredential = cred
          isLoadingSavedCredential = false
          performEmailPasswordLogin(
            emailToUse = cred.email,
            passwordToUse = cred.password,
            fromCredentialPicker = true
          )
        }
        is CredentialRetrieveResult.Cancelled -> {
          if (userInitiated) {
            credentialStatusMsg = null
          }
        }
        is CredentialRetrieveResult.NoCredentials -> {
          if (userInitiated) {
            credentialStatusMsg = noSavedAccountsText
          }
        }
        is CredentialRetrieveResult.ProviderUnavailable -> {
          if (userInitiated) {
            credentialStatusMsg = providerUnavailableText
          }
        }
        is CredentialRetrieveResult.Error -> {
          if (userInitiated) {
            credentialStatusMsg = result.message
          }
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } finally {
      isLoadingSavedCredential = false
    }
  }

  LaunchedEffect(authMode, waitForCredentialClear) {
    if (
      authMode == AuthMode.LOGIN &&
      !waitForCredentialClear &&
      !hasAttemptedAutoCredentialPrompt &&
      prefilledEmail.isNullOrBlank() &&
      initialErrorMessage == null &&
      loginPassword.isBlank()
    ) {
      hasAttemptedAutoCredentialPrompt = true
      requestSavedCredentials(userInitiated = false)
    }
  }

  // Forgot Password Dialog
  var showForgotPasswordDialog by remember { mutableStateOf(false) }
  var resetEmail by remember { mutableStateOf("") }
  var resetMessage by remember { mutableStateOf<String?>(null) }
  var resetError by remember { mutableStateOf<String?>(null) }
  var isSendingReset by remember { mutableStateOf(false) }

  // Security Architecture Sheet
  var showSecuritySheet by remember { mutableStateOf(false) }

  // Intercept system back button: return to LOGIN if on sub-screens; only dismiss if user is authenticated
  BackHandler(enabled = authMode == AuthMode.COMPLETE_PROFILE || authMode == AuthMode.REGISTER || currentUser != null) {
    if (authMode == AuthMode.COMPLETE_PROFILE || authMode == AuthMode.REGISTER) {
      authMode = AuthMode.LOGIN
      loginError = null
      regError = null
    } else if (currentUser != null) {
      onDismiss()
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NursingLogoImage(modifier = Modifier.size(26.dp), showFullBranding = false)
            Text(
              when (authMode) {
                AuthMode.LOGIN -> "Sign In to Nursing Library"
                AuthMode.COMPLETE_PROFILE -> "Complete Cloud Profile"
                else -> "Student & Educator Registration"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f)
            )
          }
        },
        navigationIcon = {
          if (currentUser != null) {
            IconButton(onClick = onDismiss, modifier = Modifier.testTag("auth_back_btn")) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          } else if (authMode == AuthMode.COMPLETE_PROFILE || authMode == AuthMode.REGISTER) {
            IconButton(
              onClick = {
                authMode = AuthMode.LOGIN
                loginError = null
                regError = null
              },
              modifier = Modifier.testTag("auth_back_btn")
            ) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Sign In")
            }
          }
        },
        actions = {
          IconButton(onClick = { showSecuritySheet = true }) {
            Icon(Icons.Outlined.Security, contentDescription = "Security Rules", tint = MaterialTheme.colorScheme.primary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.surface
        )
      )
    }
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 12.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      // Branding Header with New Application Logo
      NursingLogoImage(
        modifier = Modifier
          .fillMaxWidth()
          .height(96.dp)
          .padding(horizontal = 16.dp),
        showFullBranding = true
      )

      Spacer(modifier = Modifier.height(10.dp))
      Text(
        text = "Nursing Library Hub",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.ExtraBold,
        color = NavyDarkText,
        textAlign = TextAlign.Center
      )
      Text(
        text = "Indian Nursing Council (INC) Digital Education Network",
        style = MaterialTheme.typography.bodySmall,
        color = TealPrimary,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center
      )

      Spacer(modifier = Modifier.height(14.dp))

      // Backend Status Notice Banner
      Surface(
        modifier = Modifier.fillMaxWidth(),
        color = TealPrimary.copy(alpha = 0.08f),
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, TealPrimary.copy(alpha = 0.3f))
      ) {
        Row(
          modifier = Modifier.padding(12.dp),
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            Icons.Default.VerifiedUser,
            contentDescription = null,
            tint = TealPrimary,
            modifier = Modifier.size(20.dp)
          )
          Column {
            Text(
              text = "Live Firebase Backend Connected",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = TealPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = "Connected to Firebase project: nursing-library-79f9f. Live Firebase Authentication and Cloud Firestore active with zero-trust student privacy partition.",
              style = MaterialTheme.typography.bodySmall,
              color = NavyDarkText,
              lineHeight = 16.sp
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(16.dp))

      // Tab switcher: Login vs Register
      if (authMode != AuthMode.COMPLETE_PROFILE) {
        TabRow(
          selectedTabIndex = if (authMode == AuthMode.LOGIN) 0 else 1,
          containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
          contentColor = TealPrimary,
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
        ) {
          Tab(
            selected = authMode == AuthMode.LOGIN,
            onClick = { authMode = AuthMode.LOGIN; loginError = null },
            text = { Text("Sign In", fontWeight = FontWeight.Bold) },
            modifier = Modifier.testTag("tab_login")
          )
          Tab(
            selected = authMode == AuthMode.REGISTER,
            onClick = { authMode = AuthMode.REGISTER; regError = null },
            text = { Text("Register", fontWeight = FontWeight.Bold) },
            modifier = Modifier.testTag("tab_register")
          )
        }
      }

      Spacer(modifier = Modifier.height(18.dp))

      // ================= LOGIN VIEW =================
      if (authMode == AuthMode.LOGIN) {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          elevation = CardDefaults.cardElevation(2.dp)
        ) {
          Column(modifier = Modifier.padding(18.dp)) {
            Text(
              text = "Welcome Back",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
            Text(
              text = "Sign in to access your personal INC curriculum notes, bookmarks, and reading history.",
              style = MaterialTheme.typography.bodySmall,
              color = SlateMutedText
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Email Field (with Android Autofill & Credential Manager support)
            OutlinedTextField(
              value = loginEmail,
              onValueChange = {
                loginEmail = it
                loginError = null
                credentialStatusMsg = null
              },
              label = { Text("Educational Email") },
              placeholder = { Text("scholar@nursing.edu") },
              leadingIcon = { Icon(Icons.Outlined.Email, contentDescription = null) },
              modifier = Modifier
                .fillMaxWidth()
                .autofillField(
                  autofillTypes = listOf(AutofillType.EmailAddress, AutofillType.Username),
                  onFill = { filled ->
                    loginEmail = filled
                    loginError = null
                    credentialStatusMsg = null
                  }
                )
                .testTag("login_email_input"),
              singleLine = true,
              keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false
              ),
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Password Field (with Android Autofill support)
            OutlinedTextField(
              value = loginPassword,
              onValueChange = {
                loginPassword = it
                loginError = null
                credentialStatusMsg = null
              },
              label = { Text("Password") },
              leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
              trailingIcon = {
                IconButton(onClick = { loginPasswordVisible = !loginPasswordVisible }) {
                  Icon(
                    if (loginPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = "Toggle password visibility"
                  )
                }
              },
              visualTransformation = if (loginPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
              modifier = Modifier
                .fillMaxWidth()
                .autofillField(
                  autofillTypes = listOf(AutofillType.Password),
                  onFill = { filled ->
                    loginPassword = filled
                    loginError = null
                    credentialStatusMsg = null
                  }
                )
                .testTag("login_password_input"),
              singleLine = true,
              keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false
              ),
              keyboardActions = KeyboardActions(
                onDone = {
                  if (!isSubmitting && !isLoadingSavedCredential) {
                    coroutineScope.launch {
                      performEmailPasswordLogin(
                        emailToUse = loginEmail,
                        passwordToUse = loginPassword,
                        fromCredentialPicker = false
                      )
                    }
                  }
                }
              ),
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(8.dp))

            FlowRow(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .clickable { rememberSession = !rememberSession }
              ) {
                Checkbox(
                  checked = rememberSession,
                  onCheckedChange = { rememberSession = it },
                  colors = CheckboxDefaults.colors(checkedColor = TealPrimary),
                  modifier = Modifier.testTag("login_remember_checkbox")
                )
                Text("Remember session", style = MaterialTheme.typography.bodySmall)
              }

              TextButton(
                onClick = {
                  resetEmail = loginEmail
                  resetError = null
                  resetMessage = null
                  showForgotPasswordDialog = true
                },
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("forgot_password_btn")
              ) {
                Text("Forgot Password?", style = MaterialTheme.typography.labelMedium, color = TealPrimary)
              }
            }

            AnimatedVisibility(visible = loginError != null) {
              val isAccountDisabledError = loginError?.let {
                it.contains("deactivated", ignoreCase = true) || it.contains("disabled", ignoreCase = true)
              } == true
              Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(vertical = 6.dp)
                  .testTag(if (isAccountDisabledError) "auth_account_disabled_banner" else "login_error_message")
              ) {
                Column(modifier = Modifier.padding(10.dp)) {
                  Row(
                    verticalAlignment = Alignment.Top,
                    modifier = if (isAccountDisabledError) Modifier.testTag("login_error_message") else Modifier
                  ) {
                    Icon(
                      imageVector = if (isAccountDisabledError) Icons.Default.Block else Icons.Default.ErrorOutline,
                      contentDescription = if (isAccountDisabledError) "Account disabled" else "Sign-in error",
                      tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                      if (isAccountDisabledError) {
                        Text(
                          text = "Account Disabled",
                          color = MaterialTheme.colorScheme.onErrorContainer,
                          style = MaterialTheme.typography.labelLarge,
                          fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                      }
                      Text(
                        loginError ?: "",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall
                      )
                    }
                  }
                  if (canRetrySessionRestore && onRetrySessionRestore != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                      onClick = onRetrySessionRestore,
                      enabled = !isSubmitting && !isLoadingSavedCredential,
                      modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("retry_session_restore_btn"),
                      shape = RoundedCornerShape(8.dp)
                    ) {
                      Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                      Spacer(modifier = Modifier.width(8.dp))
                      Text(
                        text = stringResource(R.string.retry_session_restore),
                        fontWeight = FontWeight.Bold
                      )
                    }
                  }
                }
              }
            }

            AnimatedVisibility(visible = credentialStatusMsg != null) {
              Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(vertical = 6.dp)
                  .testTag("credential_status_banner")
              ) {
                Row(
                  modifier = Modifier.padding(10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Icon(
                    Icons.Outlined.Key,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                  )
                  Text(
                    text = credentialStatusMsg ?: "",
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    style = MaterialTheme.typography.bodySmall
                  )
                }
              }
            }

            AnimatedVisibility(visible = loginSuccessMsg != null) {
              Surface(
                color = SageAccent.copy(alpha = 0.15f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
              ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                  Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SageAccent)
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(loginSuccessMsg ?: "", color = TealPrimary, style = MaterialTheme.typography.bodySmall)
                }
              }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Button(
              onClick = {
                coroutineScope.launch {
                  performEmailPasswordLogin(
                    emailToUse = loginEmail,
                    passwordToUse = loginPassword,
                    fromCredentialPicker = false
                  )
                }
              },
              enabled = !isSubmitting && !isLoadingSavedCredential,
              modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("login_submit_btn"),
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
              shape = RoundedCornerShape(10.dp)
            ) {
              if (isSubmitting) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Signing In...", fontWeight = FontWeight.Bold, fontSize = 16.sp)
              } else {
                Icon(Icons.Default.Login, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Sign In", fontWeight = FontWeight.Bold, fontSize = 16.sp)
              }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedButton(
              onClick = {
                coroutineScope.launch {
                  requestSavedCredentials(userInitiated = true)
                }
              },
              enabled = !isSubmitting && !isLoadingSavedCredential,
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("login_saved_credentials_btn"),
              shape = RoundedCornerShape(10.dp),
              border = androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
              )
            ) {
              if (isLoadingSavedCredential) {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = stringResource(R.string.checking_saved_accounts),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold
                )
              } else {
                Icon(
                  imageVector = Icons.Default.Key,
                  contentDescription = stringResource(R.string.saved_accounts_subtitle),
                  modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = stringResource(R.string.use_saved_account),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold
                )
              }
            }
          }
        }
      }

      // ================= REGISTER VIEW =================
      if (authMode == AuthMode.REGISTER) {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          elevation = CardDefaults.cardElevation(2.dp)
        ) {
          Column(modifier = Modifier.padding(18.dp)) {
            Text(
              text = "Create Student / Educator Account",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
            Text(
              text = "Get private bookmarks, customized semester curriculum tracking, and reading progress.",
              style = MaterialTheme.typography.bodySmall,
              color = SlateMutedText
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Full Name
            OutlinedTextField(
              value = regFullName,
              onValueChange = { regFullName = it; regError = null },
              label = { Text("Full Name *") },
              placeholder = { Text("e.g. Faizan Magray") },
              leadingIcon = { Icon(Icons.Outlined.Person, contentDescription = null) },
              modifier = Modifier
                .fillMaxWidth()
                .autofillField(
                  autofillTypes = listOf(AutofillType.PersonFullName),
                  onFill = { filled -> regFullName = filled; regError = null }
                )
                .testTag("reg_name_input"),
              singleLine = true,
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Email Address
            OutlinedTextField(
              value = regEmail,
              onValueChange = { regEmail = it; regError = null },
              label = { Text("Email Address *") },
              placeholder = { Text("scholar@college.edu") },
              leadingIcon = { Icon(Icons.Outlined.Email, contentDescription = null) },
              modifier = Modifier
                .fillMaxWidth()
                .autofillField(
                  autofillTypes = listOf(AutofillType.NewUsername, AutofillType.EmailAddress),
                  onFill = { filled -> regEmail = filled; regError = null }
                )
                .testTag("reg_email_input"),
              singleLine = true,
              keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false
              ),
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Password
            OutlinedTextField(
              value = regPassword,
              onValueChange = { regPassword = it; regError = null },
              label = { Text("Password (min 6 characters) *") },
              leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
              visualTransformation = if (regPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
              trailingIcon = {
                IconButton(onClick = { regPasswordVisible = !regPasswordVisible }) {
                  Icon(if (regPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                }
              },
              modifier = Modifier
                .fillMaxWidth()
                .autofillField(
                  autofillTypes = listOf(AutofillType.NewPassword),
                  onFill = { filled -> regPassword = filled; regError = null }
                )
                .testTag("reg_password_input"),
              singleLine = true,
              keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false
              ),
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Confirm Password
            OutlinedTextField(
              value = regConfirmPassword,
              onValueChange = { regConfirmPassword = it; regError = null },
              label = { Text("Confirm Password *") },
              leadingIcon = { Icon(Icons.Outlined.LockReset, contentDescription = null) },
              visualTransformation = PasswordVisualTransformation(),
              modifier = Modifier
                .fillMaxWidth()
                .autofillField(
                  autofillTypes = listOf(AutofillType.NewPassword),
                  onFill = { filled -> regConfirmPassword = filled; regError = null }
                )
                .testTag("reg_confirm_password_input"),
              singleLine = true,
              keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false
              ),
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Role Selection (Student or Teacher/Educator)
            Text(
              text = "Account Role *",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
            FlowRow(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              FilterChip(
                selected = regRole == UserRole.STUDENT,
                onClick = {
                  regRole = UserRole.STUDENT
                  regSelectedCourse = NursingCourseOption.BSC_NURSING.label
                },
                label = { Text("Student", fontWeight = FontWeight.Bold) },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Default.School,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                  )
                },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = TealPrimary,
                  selectedLabelColor = Color.White,
                  selectedLeadingIconColor = Color.White
                ),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("reg_role_student_chip")
              )
              FilterChip(
                selected = regRole == UserRole.TEACHER,
                onClick = {
                  regRole = UserRole.TEACHER
                  regSelectedCourse = "Nursing Faculty & Instruction"
                },
                label = { Text("Teacher/Educator", fontWeight = FontWeight.Bold) },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                  )
                },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = Color(0xFF1565C0),
                  selectedLabelColor = Color.White,
                  selectedLeadingIconColor = Color.White
                ),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("reg_role_teacher_chip")
              )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Nursing Course / Specialty Dropdown
            ExposedDropdownMenuBox(
              expanded = courseDropdownExpanded,
              onExpandedChange = { courseDropdownExpanded = it },
              modifier = Modifier.fillMaxWidth()
            ) {
              OutlinedTextField(
                value = regSelectedCourse,
                onValueChange = {},
                readOnly = true,
                label = {
                  Text(if (regRole == UserRole.TEACHER) "Department / Teaching Specialty *" else "Nursing Course / Program *")
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = courseDropdownExpanded) },
                modifier = Modifier.menuAnchor().fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
              )
              ExposedDropdownMenu(
                expanded = courseDropdownExpanded,
                onDismissRequest = { courseDropdownExpanded = false }
              ) {
                if (regRole == UserRole.TEACHER) {
                  listOf(
                    "Nursing Foundation & Fundamentals",
                    "Adult Health (Medical-Surgical) Nursing",
                    "Child Health / Paediatric Nursing",
                    "Community Health Nursing & Epidemiology",
                    "Mental Health / Psychiatry Nursing",
                    "Midwifery & Obstetric Nursing",
                    "Nursing Research & Statistics",
                    "Nursing Management & Leadership"
                  ).forEach { spec ->
                    DropdownMenuItem(
                      text = { Text(spec) },
                      onClick = {
                        regSelectedCourse = spec
                        courseDropdownExpanded = false
                      }
                    )
                  }
                } else {
                  NursingCourseOption.values().forEach { option ->
                    DropdownMenuItem(
                      text = { Text(option.label) },
                      onClick = {
                        regSelectedCourse = option.label
                        courseDropdownExpanded = false
                      }
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // College or Institution (optional)
            OutlinedTextField(
              value = regInstitution,
              onValueChange = { regInstitution = it },
              label = { Text("College or Institution (Optional)") },
              placeholder = { Text("e.g. Government College of Nursing") },
              leadingIcon = { Icon(Icons.Outlined.School, contentDescription = null) },
              modifier = Modifier.fillMaxWidth().testTag("reg_institution_input"),
              singleLine = true,
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Semester of study
            Text(
              text = "Year / Current Semester: Semester $regSemester",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              (1..8).forEach { sem ->
                FilterChip(
                  selected = regSemester == sem,
                  onClick = { regSemester = sem },
                  label = { Text("Semester $sem", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = TealPrimary,
                    selectedLabelColor = Color.White
                  ),
                  modifier = Modifier.testTag("reg_sem_chip_$sem")
                )
              }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Email verification badge
            Surface(
              color = SkyAccent.copy(alpha = 0.1f),
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = NavySecondary, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  "Account data and study progress are strictly isolated per user UID in Cloud Firestore.",
                  style = MaterialTheme.typography.labelSmall,
                  color = NavyDarkText
                )
              }
            }

            AnimatedVisibility(visible = regError != null) {
              Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
              ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                  Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(regError ?: "", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                }
              }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Button(
              onClick = {
                coroutineScope.launch {
                  isSubmitting = true
                  regError = null
                  regSuccessMsg = null
                  try {
                    val passwordSnapshot = regPassword
                    val res = viewModel.registerUserSuspend(
                      fullName = regFullName,
                      email = regEmail,
                      pass = passwordSnapshot,
                      confirmPass = regConfirmPassword,
                      course = regSelectedCourse,
                      institution = regInstitution,
                      semesterOrYear = regSemester,
                      role = regRole,
                      onBeforeNavigate = { verifiedAccount ->
                        if (passwordSnapshot.isNotBlank()) {
                          focusManager.clearFocus(force = true)
                          keyboardController?.hide()
                          credentialBridge.savePassword(
                            activityContext = context,
                            email = verifiedAccount.email.ifBlank { regEmail.trim() },
                            password = passwordSnapshot
                          )
                        }
                      }
                    )
                    if (res.isSuccess) {
                      regPassword = ""
                      regConfirmPassword = ""
                      regSuccessMsg = "Registration successful! Logged in as ${res.getOrNull()?.fullName}."
                      onDismiss()
                    } else {
                      regError = res.exceptionOrNull()?.message ?: "Registration failed"
                    }
                  } catch (ce: CancellationException) {
                    throw ce
                  } catch (e: Exception) {
                    regError = e.message ?: "An unexpected error occurred during registration."
                  } finally {
                    isSubmitting = false
                  }
                }
              },
              enabled = !isSubmitting,
              modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("register_submit_btn"),
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
              shape = RoundedCornerShape(10.dp)
            ) {
              if (isSubmitting) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Registering...", fontWeight = FontWeight.Bold, fontSize = 16.sp)
              } else {
                Icon(Icons.Default.PersonAdd, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Complete Registration", fontWeight = FontWeight.Bold, fontSize = 16.sp)
              }
            }
          }
        }
      }

      // ================= COMPLETE PROFILE VIEW (EXISTING AUTH USER) =================
      if (authMode == AuthMode.COMPLETE_PROFILE) {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          elevation = CardDefaults.cardElevation(2.dp)
        ) {
          Column(modifier = Modifier.padding(18.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = TealPrimary)
              Text(
                text = "Activate Cloud Profile",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = NavyDarkText
              )
            }
            Text(
              text = "Your Firebase Authentication account is verified. Enter your details to create your secure zero-trust student/educator record.",
              style = MaterialTheme.typography.bodySmall,
              color = SlateMutedText
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Verified Identity Box
            Surface(
              color = SkyAccent.copy(alpha = 0.12f),
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Column(modifier = Modifier.padding(10.dp)) {
                Text(
                  text = "AUTHENTICATED IDENTITY",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = NavySecondary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                  text = "Email: ${missingProfileEmail ?: regEmail}",
                  style = MaterialTheme.typography.bodySmall,
                  fontWeight = FontWeight.SemiBold,
                  color = NavyDarkText
                )
                if (!missingProfileUid.isNullOrBlank()) {
                  Text(
                    text = "UID: $missingProfileUid",
                    style = MaterialTheme.typography.labelSmall,
                    color = SlateMutedText
                  )
                }
              }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Full Name
            OutlinedTextField(
              value = regFullName,
              onValueChange = { regFullName = it; regError = null },
              label = { Text("Full Name *") },
              placeholder = { Text("e.g. Faizan Magray") },
              leadingIcon = { Icon(Icons.Outlined.Person, contentDescription = null) },
              modifier = Modifier.fillMaxWidth().testTag("complete_profile_name_input"),
              singleLine = true,
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Role selection
            Text(
              text = "Account Role:",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
            FlowRow(
              modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              FilterChip(
                selected = regRole == UserRole.STUDENT,
                onClick = {
                  regRole = UserRole.STUDENT
                  regSelectedCourse = NursingCourseOption.BSC_NURSING.label
                },
                label = { Text("Student", fontWeight = FontWeight.Bold) },
                leadingIcon = {
                  Icon(imageVector = Icons.Default.School, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = TealPrimary,
                  selectedLabelColor = Color.White,
                  selectedLeadingIconColor = Color.White
                ),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("complete_role_student_chip")
              )
              FilterChip(
                selected = regRole == UserRole.TEACHER,
                onClick = {
                  regRole = UserRole.TEACHER
                  regSelectedCourse = "Nursing Faculty & Instruction"
                },
                label = { Text("Teacher/Educator", fontWeight = FontWeight.Bold) },
                leadingIcon = {
                  Icon(imageVector = Icons.Default.Person, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = Color(0xFF1565C0),
                  selectedLabelColor = Color.White,
                  selectedLeadingIconColor = Color.White
                ),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("complete_role_teacher_chip")
              )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Program / Specialty
            ExposedDropdownMenuBox(
              expanded = courseDropdownExpanded,
              onExpandedChange = { courseDropdownExpanded = it },
              modifier = Modifier.fillMaxWidth()
            ) {
              OutlinedTextField(
                value = regSelectedCourse,
                onValueChange = {},
                readOnly = true,
                label = {
                  Text(if (regRole == UserRole.TEACHER) "Department / Teaching Specialty *" else "Nursing Course / Program *")
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = courseDropdownExpanded) },
                modifier = Modifier.menuAnchor().fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
              )
              ExposedDropdownMenu(
                expanded = courseDropdownExpanded,
                onDismissRequest = { courseDropdownExpanded = false }
              ) {
                if (regRole == UserRole.TEACHER) {
                  listOf(
                    "Nursing Foundation & Fundamentals",
                    "Adult Health (Medical-Surgical) Nursing",
                    "Child Health / Paediatric Nursing",
                    "Community Health Nursing & Epidemiology",
                    "Mental Health / Psychiatry Nursing",
                    "Midwifery & Obstetric Nursing",
                    "Nursing Research & Statistics",
                    "Nursing Management & Leadership"
                  ).forEach { spec ->
                    DropdownMenuItem(
                      text = { Text(spec) },
                      onClick = {
                        regSelectedCourse = spec
                        courseDropdownExpanded = false
                      }
                    )
                  }
                } else {
                  NursingCourseOption.values().forEach { option ->
                    DropdownMenuItem(
                      text = { Text(option.label) },
                      onClick = {
                        regSelectedCourse = option.label
                        courseDropdownExpanded = false
                      }
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Institution
            OutlinedTextField(
              value = regInstitution,
              onValueChange = { regInstitution = it },
              label = { Text("College or Institution (Optional)") },
              placeholder = { Text("e.g. Government College of Nursing") },
              leadingIcon = { Icon(Icons.Outlined.School, contentDescription = null) },
              modifier = Modifier.fillMaxWidth(),
              singleLine = true,
              shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Semester
            Text(
              text = "Year / Current Semester: Semester $regSemester",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              (1..8).forEach { sem ->
                FilterChip(
                  selected = regSemester == sem,
                  onClick = { regSemester = sem },
                  label = { Text("Semester $sem", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = TealPrimary,
                    selectedLabelColor = Color.White
                  ),
                  modifier = Modifier.testTag("complete_sem_chip_$sem")
                )
              }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (!regError.isNullOrBlank()) {
              Surface(
                color = RoseAlert.copy(alpha = 0.1f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
              ) {
                Row(
                  modifier = Modifier.padding(10.dp),
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Icon(Icons.Default.Error, contentDescription = null, tint = RoseAlert, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(regError ?: "", color = RoseAlert, style = MaterialTheme.typography.bodySmall)
                }
              }
              Spacer(modifier = Modifier.height(12.dp))
            }

            // Submit Button
            Button(
              onClick = {
                if (regFullName.isBlank()) {
                  regError = "Please enter your full name."
                  return@Button
                }
                coroutineScope.launch {
                  isSubmitting = true
                  regError = null
                  try {
                    val passwordSnapshot = loginPassword
                    val result = viewModel.completeMissingProfile(
                      fullName = regFullName.trim(),
                      course = regSelectedCourse,
                      institution = regInstitution.trim(),
                      semesterOrYear = regSemester,
                      role = regRole,
                      remember = rememberSession,
                      onBeforeNavigate = { verifiedAccount ->
                        if (passwordSnapshot.isNotBlank()) {
                          focusManager.clearFocus(force = true)
                          keyboardController?.hide()
                          credentialBridge.savePassword(
                            activityContext = context,
                            email = verifiedAccount.email.ifBlank { missingProfileEmail ?: regEmail.trim() },
                            password = passwordSnapshot
                          )
                        }
                      }
                    )
                    if (result.isSuccess) {
                      loginPassword = ""
                      onDismiss()
                    } else {
                      regError = result.exceptionOrNull()?.message ?: "Failed to save profile."
                    }
                  } catch (e: Exception) {
                    regError = e.message ?: "Failed to save profile."
                  } finally {
                    isSubmitting = false
                  }
                }
              },
              enabled = !isSubmitting,
              modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("complete_profile_submit_btn"),
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
              shape = RoundedCornerShape(10.dp)
            ) {
              if (isSubmitting) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Activating Profile...", fontWeight = FontWeight.Bold, fontSize = 16.sp)
              } else {
                Icon(Icons.Default.CheckCircle, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Save & Activate Profile", fontWeight = FontWeight.Bold, fontSize = 16.sp)
              }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Switch back to login
            OutlinedButton(
              onClick = {
                authMode = AuthMode.LOGIN
                regError = null
              },
              modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
              shape = RoundedCornerShape(10.dp)
            ) {
              Text("Back to Sign In", color = NavySecondary)
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(24.dp))
    }
  }

  // ================= FORGOT PASSWORD DIALOG =================
  if (showForgotPasswordDialog) {
    Dialog(onDismissRequest = { if (!isSendingReset) showForgotPasswordDialog = false }) {
      Card(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp)
          .testTag("forgot_password_dialog"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
      ) {
        Column(modifier = Modifier.padding(18.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.LockReset, contentDescription = null, tint = TealPrimary)
            Text("Reset Password", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
          }
          Spacer(modifier = Modifier.height(8.dp))
          Text(
            "Enter your registered email address to receive a Firebase password reset email. Works for Student, Educator, and Administrator accounts.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )

          Spacer(modifier = Modifier.height(14.dp))

          OutlinedTextField(
            value = resetEmail,
            onValueChange = {
              resetEmail = it
              resetError = null
            },
            label = { Text("Account Email") },
            placeholder = { Text("scholar@nursing.edu") },
            leadingIcon = { Icon(Icons.Outlined.Email, contentDescription = null) },
            modifier = Modifier
              .fillMaxWidth()
              .autofillField(
                autofillTypes = listOf(AutofillType.EmailAddress),
                onFill = { filled -> resetEmail = filled; resetError = null }
              )
              .testTag("reset_email_input"),
            enabled = !isSendingReset,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Email,
              imeAction = ImeAction.Done,
              autoCorrectEnabled = false
            ),
            shape = RoundedCornerShape(10.dp)
          )

          AnimatedVisibility(visible = resetError != null) {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .testTag("reset_error_message")
            ) {
              Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Text(
                  text = resetError ?: "",
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  style = MaterialTheme.typography.bodySmall
                )
              }
            }
          }

          AnimatedVisibility(visible = resetMessage != null) {
            Surface(
              color = SageAccent.copy(alpha = 0.15f),
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .testTag("reset_success_message")
            ) {
              Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SageAccent, modifier = Modifier.size(18.dp))
                Text(
                  text = resetMessage ?: "",
                  color = TealPrimary,
                  style = MaterialTheme.typography.bodySmall
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(16.dp))

          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            TextButton(
              onClick = { showForgotPasswordDialog = false },
              enabled = !isSendingReset,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("reset_back_to_login_btn")
            ) {
              Text("Back to Sign In")
            }
            Button(
              onClick = {
                coroutineScope.launch {
                  isSendingReset = true
                  resetError = null
                  resetMessage = null
                  try {
                    val res = viewModel.requestPasswordResetSuspend(resetEmail)
                    if (res.isSuccess) {
                      resetMessage = res.getOrNull()
                    } else {
                      resetError = res.exceptionOrNull()?.message ?: "Reset request failed. Please try again."
                    }
                  } catch (e: Exception) {
                    resetError = e.message ?: "Unable to process password reset request."
                  } finally {
                    isSendingReset = false
                  }
                }
              },
              enabled = !isSendingReset,
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("reset_send_btn")
            ) {
              if (isSendingReset) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Sending...")
              } else {
                Text("Send Reset Link")
              }
            }
          }
        }
      }
    }
  }

  // ================= SECURITY ARCHITECTURE SHEET =================
  if (showSecuritySheet) {
    ModalBottomSheet(
      onDismissRequest = { showSecuritySheet = false }
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 20.dp, vertical = 8.dp)
          .verticalScroll(rememberScrollState())
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Icon(Icons.Default.Security, contentDescription = null, tint = TealPrimary)
          Text(
            text = "Zero-Trust Firebase & Security Architecture",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = NavyDarkText
          )
        }
        Spacer(modifier = Modifier.height(10.dp))

        Text(
          text = "The application implements the 8 Pillars of Hardened Security Rules to prevent cross-account data leakage:",
          style = MaterialTheme.typography.bodySmall,
          color = SlateMutedText
        )

        Spacer(modifier = Modifier.height(12.dp))

        listOf(
          "1. Strict User Isolation" to "Bookmarks, reading progress, and quiz history are partitioned under /users/{userId}/... paths and restricted with request.auth.uid == userId.",
          "2. Role-Based Access Control" to "Three distinct tiers (Student, Teacher, Administrator). Administrator privilege can NEVER be assigned during public registration.",
          "3. Teacher Submissions" to "Teachers can submit curriculum guides and notes to /pendingResources, which require administrative verification before publishing.",
          "4. Administrator Safeguards" to "Only verified administrators can approve resources, modify INC curriculum catalogs, and promote user roles.",
          "5. Zero Plaintext Passwords" to "Authentication is delegated to Firebase Auth tokens and salted hashes. No raw passwords are saved in database documents."
        ).forEach { (title, desc) ->
          Surface(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(8.dp)
          ) {
            Column(modifier = Modifier.padding(10.dp)) {
              Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium, color = TealPrimary)
              Text(desc, style = MaterialTheme.typography.bodySmall, color = NavyDarkText)
            }
          }
        }

        Spacer(modifier = Modifier.height(24.dp))
      }
    }
  }
}

/**
 * Attaches Android Autofill semantics and bounding box registration to Jetpack Compose text fields
 * so Google Password Manager and Android Autofill providers recognize email, username, and password fields.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.autofillField(
  autofillTypes: List<AutofillType>,
  onFill: (String) -> Unit
): Modifier {
  val currentOnFill by rememberUpdatedState(onFill)
  val autofill = LocalAutofill.current
  val autofillTree = LocalAutofillTree.current
  val autofillNode = remember(autofillTypes) {
    AutofillNode(
      autofillTypes = autofillTypes,
      onFill = { filledValue -> currentOnFill(filledValue) }
    )
  }

  var wasFocused by remember { mutableStateOf(false) }

  DisposableEffect(autofillTree, autofillNode) {
    autofillTree += autofillNode
    onDispose {
      autofillTree.children.remove(autofillNode.id)
    }
  }

  return this
    .onGloballyPositioned { coordinates ->
      autofillNode.boundingBox = coordinates.boundsInWindow()
    }
    .onFocusChanged { focusState ->
      // OutlinedTextField delegates focus to its inner BasicTextField, so focusState.hasFocus
      // (not focusState.isFocused) is true when the user taps into the field.
      val nowFocused = focusState.hasFocus
      if (nowFocused != wasFocused) {
        wasFocused = nowFocused
        autofill?.let { manager ->
          if (nowFocused) {
            manager.requestAutofillForNode(autofillNode)
          } else {
            manager.cancelAutofillForNode(autofillNode)
          }
        }
      }
    }
}
