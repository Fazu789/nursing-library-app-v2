package com.example.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.os.Build
import android.util.Log
import android.view.autofill.AutofillManager
import androidx.compose.runtime.compositionLocalOf
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialInterruptedException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * In-memory container for a credential returned transiently by Android Credential Manager.
 * Never persisted to SharedPreferences, DataStore, Room, Firestore, or logged.
 */
data class SavedPasswordCredential(
  val email: String,
  val password: String
)

sealed interface CredentialRetrieveResult {
  data class Success(val credential: SavedPasswordCredential) : CredentialRetrieveResult
  object Cancelled : CredentialRetrieveResult
  object NoCredentials : CredentialRetrieveResult
  object ProviderUnavailable : CredentialRetrieveResult
  data class Error(val message: String) : CredentialRetrieveResult
}

sealed interface CredentialSaveResult {
  object Saved : CredentialSaveResult
  object Cancelled : CredentialSaveResult
  object ProviderUnavailable : CredentialSaveResult
  data class Error(val message: String) : CredentialSaveResult
}

interface PasswordCredentialBridge {
  suspend fun getSavedPassword(activityContext: Context): CredentialRetrieveResult
  suspend fun savePassword(
    activityContext: Context,
    email: String,
    password: String
  ): CredentialSaveResult

  suspend fun clearCredentialSession(appContext: Context)
}

/**
 * Production AndroidX Credential Manager bridge for Google Password Manager & system providers.
 *
 * Compatibility:
 * - Android 14+ (API 34+): Uses platform CredentialManager + configured Credential Providers
 *   (Google Password Manager, third-party password managers) and enforces provider-level
 *   screen lock / biometric verification when enabled.
 * - Android 7.0–13 (API 24–33): Uses Google Play Services via
 *   androidx.credentials:credentials-play-services-auth.
 * - Devices without an active credential provider gracefully receive ProviderUnavailable without
 *   blocking manual Firebase Email/Password authentication.
 */
class AndroidPasswordCredentialBridge : PasswordCredentialBridge {

  companion object {
    private const val TAG = "NursingCredentialMgr"
    private const val ONE_TAP_AUTOFILL_CONFLICT_CODE = "28431"
  }

  private fun cancelActiveAutofillSession(activity: Activity) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      try {
        activity.getSystemService(AutofillManager::class.java)?.cancel()
      } catch (e: Exception) {
        Log.w(TAG, "Unable to clear pending Autofill session before credential save: ${e.javaClass.simpleName}")
      }
    }
  }

  override suspend fun getSavedPassword(activityContext: Context): CredentialRetrieveResult {
    val activity = activityContext.findActivity()
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
      Log.w(TAG, "Skipping Credential Manager retrieval: no active foreground Activity.")
      return CredentialRetrieveResult.ProviderUnavailable
    }

    val credentialManager = try {
      CredentialManager.create(activity.applicationContext)
    } catch (e: Exception) {
      Log.w(TAG, "CredentialManager unavailable on this device: ${e.javaClass.simpleName}")
      return CredentialRetrieveResult.ProviderUnavailable
    }

    // Wrap foreground Activity in MutableContextWrapper as recommended by Android docs
    // to prevent Activity memory leaks across configuration changes.
    val uiContext = MutableContextWrapper(activity)

    val getPasswordOption = GetPasswordOption(
      allowedUserIds = emptySet(),
      isAutoSelectAllowed = false // Always present chooser so multi-account switching stays explicit
    )
    val request = GetCredentialRequest.Builder()
      .addCredentialOption(getPasswordOption)
      .build()

    return try {
      val response = credentialManager.getCredential(
        context = uiContext,
        request = request
      )
      when (val credential = response.credential) {
        is PasswordCredential -> {
          val cleanEmail = credential.id.trim()
          val retrievedPassword = credential.password
          if (cleanEmail.isBlank() || retrievedPassword.isBlank()) {
            Log.w(TAG, "Credential provider returned an incomplete password credential.")
            CredentialRetrieveResult.Error(
              "The selected saved credential is incomplete. Please enter your email and password."
            )
          } else {
            Log.i(TAG, "Retrieved saved password credential for Firebase verification.")
            CredentialRetrieveResult.Success(
              SavedPasswordCredential(
                email = cleanEmail,
                password = retrievedPassword
              )
            )
          }
        }
        else -> {
          Log.w(TAG, "Unsupported credential type returned: ${credential.type}")
          CredentialRetrieveResult.Error(
            "Unsupported credential type returned. Please sign in with email and password."
          )
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: GetCredentialCancellationException) {
      Log.i(TAG, "User dismissed Credential Manager saved account selector.")
      CredentialRetrieveResult.Cancelled
    } catch (_: NoCredentialException) {
      Log.i(TAG, "No saved password credentials available in provider.")
      CredentialRetrieveResult.NoCredentials
    } catch (e: GetCredentialProviderConfigurationException) {
      Log.w(TAG, "Credential provider not configured: ${e.message}")
      CredentialRetrieveResult.ProviderUnavailable
    } catch (e: GetCredentialUnsupportedException) {
      Log.w(TAG, "Credential Manager getCredential unsupported on this device: ${e.message}")
      CredentialRetrieveResult.ProviderUnavailable
    } catch (e: GetCredentialInterruptedException) {
      Log.w(TAG, "Credential Manager getCredential interrupted: ${e.message}")
      CredentialRetrieveResult.Error(
        "Credential selection was interrupted. Please try again or enter your password manually."
      )
    } catch (e: GetCredentialException) {
      Log.w(TAG, "Credential Manager getCredential error [${e.type}]: ${e.message}")
      CredentialRetrieveResult.Error(
        e.errorMessage?.toString()?.takeIf { it.isNotBlank() }
          ?: "Unable to load saved credentials right now. You can still sign in manually."
      )
    } catch (e: SecurityException) {
      Log.w(TAG, "Credential provider security exception: ${e.message}")
      CredentialRetrieveResult.ProviderUnavailable
    } catch (e: Exception) {
      Log.w(TAG, "Unexpected Credential Manager retrieval error: ${e.javaClass.simpleName}")
      CredentialRetrieveResult.ProviderUnavailable
    }
  }

  override suspend fun savePassword(
    activityContext: Context,
    email: String,
    password: String
  ): CredentialSaveResult {
    val cleanEmail = email.trim().lowercase()
    if (cleanEmail.isBlank() || password.isBlank()) {
      return CredentialSaveResult.Cancelled
    }

    val activity = activityContext.findActivity()
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
      Log.w(TAG, "Skipping credential save: no active foreground Activity.")
      return CredentialSaveResult.ProviderUnavailable
    }

    val credentialManager = try {
      CredentialManager.create(activity.applicationContext)
    } catch (e: Exception) {
      Log.w(TAG, "CredentialManager unavailable for saving: ${e.javaClass.simpleName}")
      return CredentialSaveResult.ProviderUnavailable
    }

    // Cancel any open legacy Compose Autofill session before invoking Credential Manager save.
    // On Android 8–13, an active Autofill session causes Play Services One Tap to abort with
    // error 16: [28431] ("Skipping password saving since the user is likely prompted with Android Autofill"),
    // preventing the native Save Password prompt from appearing.
    cancelActiveAutofillSession(activity)

    val uiContext = MutableContextWrapper(activity)
    val createPasswordRequest = CreatePasswordRequest(
      id = cleanEmail,
      password = password
    )

    return try {
      credentialManager.createCredential(
        context = uiContext,
        request = createPasswordRequest
      )
      Log.i(TAG, "Password credential save confirmed by system credential provider.")
      CredentialSaveResult.Saved
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: CreateCredentialCancellationException) {
      Log.i(TAG, "User declined saving password to credential provider.")
      CredentialSaveResult.Cancelled
    } catch (e: CreateCredentialNoCreateOptionException) {
      Log.w(TAG, "No credential provider save option available: ${e.message}")
      CredentialSaveResult.ProviderUnavailable
    } catch (e: CreateCredentialProviderConfigurationException) {
      Log.w(TAG, "Credential provider not configured for saving: ${e.message}")
      CredentialSaveResult.ProviderUnavailable
    } catch (e: CreateCredentialUnsupportedException) {
      Log.w(TAG, "Credential saving unsupported on this device: ${e.message}")
      CredentialSaveResult.ProviderUnavailable
    } catch (e: CreateCredentialInterruptedException) {
      Log.w(TAG, "Credential save interrupted: ${e.message}")
      CredentialSaveResult.Cancelled
    } catch (e: CreateCredentialUnknownException) {
      val msg = e.message.orEmpty()
      if (msg.contains(ONE_TAP_AUTOFILL_CONFLICT_CODE)) {
        Log.i(TAG, "Play Services delegated password save to Android Autofill [$ONE_TAP_AUTOFILL_CONFLICT_CODE].")
        CredentialSaveResult.Cancelled
      } else {
        Log.w(TAG, "Credential save unknown error [${e.type}]: $msg")
        CredentialSaveResult.Error(
          e.errorMessage?.toString()?.takeIf { it.isNotBlank() }
            ?: "Could not save credentials to password manager."
        )
      }
    } catch (e: CreateCredentialException) {
      Log.w(TAG, "Credential save failed [${e.type}]: ${e.message}")
      CredentialSaveResult.Error(
        e.errorMessage?.toString()?.takeIf { it.isNotBlank() }
          ?: "Could not save credentials to password manager."
      )
    } catch (e: SecurityException) {
      Log.w(TAG, "Credential provider save security error: ${e.message}")
      CredentialSaveResult.ProviderUnavailable
    } catch (e: Exception) {
      Log.w(TAG, "Unexpected Credential Manager save error: ${e.javaClass.simpleName}")
      CredentialSaveResult.ProviderUnavailable
    }
  }

  override suspend fun clearCredentialSession(appContext: Context) {
    try {
      val credentialManager = CredentialManager.create(appContext.applicationContext)
      withTimeoutOrNull(2_000L) {
        credentialManager.clearCredentialState(ClearCredentialStateRequest())
      }
      Log.i(TAG, "Credential provider active session state cleared on sign-out.")
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: ClearCredentialException) {
      // Provider may not support clearCredentialState or is not configured; safe to ignore.
    } catch (e: Exception) {
      Log.w(TAG, "Clear credential state notice: ${e.javaClass.simpleName}")
    }
  }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext?.findActivity()
  else -> null
}

val LocalPasswordCredentialBridge = compositionLocalOf<PasswordCredentialBridge> {
  AndroidPasswordCredentialBridge()
}
