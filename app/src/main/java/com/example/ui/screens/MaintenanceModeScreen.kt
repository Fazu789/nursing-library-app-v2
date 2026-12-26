package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AppPreferences
import com.example.data.maintenance.MaintenanceState
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.components.NursingLogoImage
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.launch

/**
 * Full-screen Under Maintenance page displayed to Students, Teachers, and Guests
 * whenever Admin-controlled Maintenance Mode is active.
 *
 * Security & UX guarantees:
 * - Consumes hardware Back press so users cannot navigate back into open PDF readers, downloads, or library tabs.
 * - Preserves all local downloads and user data untouched while blocking access until server confirms OFF.
 * - Provides Retry / Check Status distinguishing network errors from confirmed OFF.
 * - Keeps Administrator Login accessible so verified admins can sign in and enter Admin Portal.
 */
@Composable
fun MaintenanceModeScreen(
  maintenanceState: MaintenanceState,
  currentUser: UserAccount?,
  onRetryCheckStatus: () -> Unit,
  onAdminSignIn: suspend (email: String, password: String) -> Result<UserAccount>,
  onSignOut: () -> Unit,
  modifier: Modifier = Modifier
) {
  // Block hardware back button so non-admin users cannot return to open screens or PDF readers
  BackHandler(enabled = true) { }

  val colorScheme = MaterialTheme.colorScheme
  val config = maintenanceState.config
  val expectedTime = config.resolvedExpectedCompletionTime
  val scope = rememberCoroutineScope()

  var showAdminLoginDialog by remember { mutableStateOf(false) }

  Surface(
    modifier = modifier
      .fillMaxSize()
      .testTag("maintenance_mode_screen"),
    color = colorScheme.background
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .windowInsetsPadding(WindowInsets.systemBars)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 28.dp)
        .widthIn(max = 560.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      NursingLogoImage(
        modifier = Modifier.size(48.dp),
        showFullBranding = false
      )

      Spacer(modifier = Modifier.height(16.dp))

      Box(
        modifier = Modifier
          .size(88.dp)
          .clip(CircleShape)
          .background(AmberAlert.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = Icons.Default.Engineering,
          contentDescription = stringResource(R.string.maintenance_default_title),
          tint = AmberAlert,
          modifier = Modifier.size(44.dp)
        )
      }

      Spacer(modifier = Modifier.height(20.dp))

      Surface(
        shape = RoundedCornerShape(20.dp),
        color = AmberAlert.copy(alpha = 0.15f)
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Icon(
            imageVector = Icons.Default.Construction,
            contentDescription = null,
            tint = AmberAlert,
            modifier = Modifier.size(16.dp)
          )
          Text(
            text = "Scheduled Maintenance",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = AmberAlert
          )
        }
      }

      Spacer(modifier = Modifier.height(14.dp))

      Text(
        text = config.resolvedTitle,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = colorScheme.onBackground,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag("maintenance_screen_title")
      )

      Spacer(modifier = Modifier.height(12.dp))

      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        border = BorderStroke(1.dp, colorScheme.outlineVariant)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(18.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Text(
            text = config.resolvedMessage,
            style = MaterialTheme.typography.bodyLarge,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("maintenance_screen_message")
          )

          if (expectedTime != null) {
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .testTag("maintenance_expected_time_card"),
              shape = RoundedCornerShape(12.dp),
              color = colorScheme.primaryContainer.copy(alpha = 0.55f)
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
              ) {
                Icon(
                  imageVector = Icons.Default.Schedule,
                  contentDescription = stringResource(R.string.maintenance_expected_time_label),
                  tint = colorScheme.onPrimaryContainer,
                  modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.Start) {
                  Text(
                    text = stringResource(R.string.maintenance_expected_time_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                  )
                  Text(
                    text = expectedTime,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onPrimaryContainer,
                    modifier = Modifier.testTag("maintenance_expected_time_value")
                  )
                }
              }
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.VerifiedUser,
              contentDescription = null,
              tint = TealPrimary,
              modifier = Modifier.size(18.dp)
            )
            Text(
              text = stringResource(R.string.maintenance_offline_note),
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onSurfaceVariant
            )
          }
        }
      }

      if (maintenanceState.isNetworkError) {
        Spacer(modifier = Modifier.height(14.dp))
        Surface(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("maintenance_network_error_banner"),
          shape = RoundedCornerShape(12.dp),
          color = colorScheme.errorContainer,
          border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.35f))
        ) {
          Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Icon(
              imageVector = Icons.Default.WifiOff,
              contentDescription = null,
              tint = colorScheme.onErrorContainer,
              modifier = Modifier.size(20.dp)
            )
            Text(
              text = maintenanceState.lastErrorMessage
                ?: stringResource(R.string.maintenance_network_error_banner),
              style = MaterialTheme.typography.bodySmall,
              color = colorScheme.onErrorContainer
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(22.dp))

      Button(
        onClick = onRetryCheckStatus,
        enabled = !maintenanceState.isChecking,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 52.dp)
          .testTag("maintenance_retry_button")
      ) {
        if (maintenanceState.isChecking) {
          CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = colorScheme.onPrimary
          )
          Spacer(modifier = Modifier.width(10.dp))
          Text(
            text = stringResource(R.string.maintenance_checking_status),
            fontWeight = FontWeight.Bold
          )
        } else {
          Icon(
            imageVector = Icons.Default.Refresh,
            contentDescription = null,
            modifier = Modifier.size(20.dp)
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = stringResource(R.string.maintenance_retry_action),
            fontWeight = FontWeight.Bold
          )
        }
      }

      Spacer(modifier = Modifier.height(12.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        OutlinedButton(
          onClick = { showAdminLoginDialog = true },
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("maintenance_admin_login_button")
        ) {
          Icon(
            imageVector = Icons.Default.AdminPanelSettings,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = if (currentUser == null) {
              stringResource(R.string.maintenance_admin_login_action)
            } else {
              stringResource(R.string.maintenance_switch_admin_action)
            },
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
          )
        }

        if (currentUser != null) {
          TextButton(
            onClick = onSignOut,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("maintenance_sign_out_button")
          ) {
            Text(
              text = stringResource(R.string.maintenance_sign_out_action),
              color = colorScheme.error,
              fontWeight = FontWeight.SemiBold
            )
          }
        }
      }
    }
  }

  if (showAdminLoginDialog) {
    AdminMaintenanceLoginDialog(
      onDismiss = { showAdminLoginDialog = false },
      onSubmit = { email, password ->
        scope.launch {
          // Handled inside dialog state
        }
      },
      onAdminSignIn = onAdminSignIn
    )
  }
}

@Composable
private fun AdminMaintenanceLoginDialog(
  onDismiss: () -> Unit,
  onSubmit: (String, String) -> Unit,
  onAdminSignIn: suspend (email: String, password: String) -> Result<UserAccount>
) {
  val scope = rememberCoroutineScope()
  var email by remember { mutableStateOf(AppPreferences.getLastSignInEmail().orEmpty()) }
  var password by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var isSigningIn by remember { mutableStateOf(false) }
  var errorText by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = { if (!isSigningIn) onDismiss() },
    modifier = Modifier.testTag("maintenance_admin_login_dialog"),
    icon = {
      Icon(
        imageVector = Icons.Default.AdminPanelSettings,
        contentDescription = null,
        tint = TealPrimary
      )
    },
    title = {
      Text(
        text = stringResource(R.string.maintenance_admin_dialog_title),
        fontWeight = FontWeight.Bold
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text = stringResource(R.string.maintenance_admin_dialog_subtitle),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
          value = email,
          onValueChange = {
            email = it
            errorText = null
          },
          label = { Text("Admin Email") },
          singleLine = true,
          enabled = !isSigningIn,
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("maintenance_admin_email_input")
        )

        OutlinedTextField(
          value = password,
          onValueChange = {
            password = it
            errorText = null
          },
          label = { Text("Password") },
          singleLine = true,
          enabled = !isSigningIn,
          visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
          trailingIcon = {
            IconButton(
              onClick = { passwordVisible = !passwordVisible },
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(
                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                contentDescription = if (passwordVisible) "Hide password" else "Show password"
              )
            }
          },
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("maintenance_admin_password_input")
        )

        errorText?.let { err ->
          Text(
            text = err,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("maintenance_admin_login_error")
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val cleanEmail = email.trim()
          if (cleanEmail.isEmpty() || password.isBlank()) {
            errorText = "Enter your administrator email and password."
            return@Button
          }
          onSubmit(cleanEmail, password)
          scope.launch {
            isSigningIn = true
            errorText = null
            val res = onAdminSignIn(cleanEmail, password)
            isSigningIn = false
            res.onSuccess { account ->
              if (account.role == UserRole.ADMIN && account.isActive) {
                onDismiss()
              } else {
                errorText = "Access denied: Only verified active Administrators can sign in during Maintenance Mode."
              }
            }.onFailure { err ->
              errorText = err.message
                ?: "Unable to sign in. Only verified active Administrators can access the app during maintenance."
            }
          }
        },
        enabled = !isSigningIn,
        colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag("maintenance_admin_login_submit")
      ) {
        if (isSigningIn) {
          CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onPrimary
          )
          Spacer(modifier = Modifier.width(6.dp))
        }
        Text("Sign In as Admin", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        enabled = !isSigningIn,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
      ) {
        Text("Cancel")
      }
    }
  )
}
