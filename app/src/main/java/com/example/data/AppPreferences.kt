package com.example.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeMode(val label: String) {
  SYSTEM("System Default"),
  LIGHT("Light"),
  DARK("Dark");

  /**
   * Resolves whether the app should render in Dark Theme for the given Android system mode.
   */
  fun resolveDarkTheme(isSystemInDarkTheme: Boolean): Boolean = when (this) {
    SYSTEM -> isSystemInDarkTheme
    LIGHT -> false
    DARK -> true
  }
}

/**
 * Thread-safe persistent preference store for Nursing Library.
 * Manages:
 * 1. App Theme (System Default / Light / Dark) with immediate reactive flow.
 * 2. Remember Login session preference and remembered UID/email metadata.
 *    NEVER stores plaintext passwords, refresh tokens, or ID tokens.
 */
object AppPreferences {
  private const val PREFS_NAME = "nursing_library_prefs"
  private const val KEY_THEME_MODE = "app_theme_mode"
  private const val KEY_REMEMBER_ME = "is_remember_me_enabled"
  private const val KEY_REMEMBERED_UID = "remembered_auth_uid"
  private const val KEY_REMEMBERED_EMAIL = "remembered_auth_email"
  private const val KEY_LAST_SIGN_IN_EMAIL = "last_sign_in_email"
  private const val KEY_DELIVERED_REG_NOTIFY_UIDS = "delivered_reg_notify_uids"
  private const val KEY_FAILED_REG_NOTIFY_UIDS = "failed_reg_notify_uids"
  private const val KEY_MAINT_HAS_CACHE = "maintenance_has_cache"
  private const val KEY_MAINT_ENABLED = "maintenance_is_enabled"
  private const val KEY_MAINT_TITLE = "maintenance_title"
  private const val KEY_MAINT_MESSAGE = "maintenance_message"
  private const val KEY_MAINT_EXPECTED_TIME = "maintenance_expected_time"
  private const val KEY_MAINT_CONFIRMED_AT = "maintenance_confirmed_at"

  @Volatile
  private var prefs: SharedPreferences? = null

  @Volatile
  private var boundAppContext: Context? = null

  private val _themeMode = MutableStateFlow(AppThemeMode.SYSTEM)
  val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

  private val _isRememberMeEnabled = MutableStateFlow(true)
  val isRememberMeEnabled: StateFlow<Boolean> = _isRememberMeEnabled.asStateFlow()

  fun init(context: Context) {
    val appContext = context.applicationContext
    synchronized(this) {
      if (prefs == null || boundAppContext !== appContext) {
        val p = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        boundAppContext = appContext
        reloadLocked(p)
      }
    }
  }

  private fun reloadLocked(p: SharedPreferences) {
    val savedThemeStr = p.getString(KEY_THEME_MODE, null)
    _themeMode.value = if (savedThemeStr.isNullOrBlank()) {
      AppThemeMode.SYSTEM
    } else {
      try {
        AppThemeMode.valueOf(savedThemeStr)
      } catch (_: Exception) {
        AppThemeMode.SYSTEM
      }
    }
    _isRememberMeEnabled.value = p.getBoolean(KEY_REMEMBER_ME, true)
  }

  /**
   * Re-reads the Remember Login preference directly from persistent storage if initialized,
   * keeping [isRememberMeEnabled] synchronized across cold starts and process restarts.
   */
  fun isRememberMeEnabledNow(): Boolean {
    val p = prefs
    if (p != null) {
      val persisted = p.getBoolean(KEY_REMEMBER_ME, true)
      if (_isRememberMeEnabled.value != persisted) {
        _isRememberMeEnabled.value = persisted
      }
      return persisted
    }
    return _isRememberMeEnabled.value
  }

  fun setThemeMode(mode: AppThemeMode) {
    synchronized(this) {
      _themeMode.value = mode
      prefs?.edit()?.putString(KEY_THEME_MODE, mode.name)?.commit()
    }
  }

  /**
   * Synchronously commits the Remember Login preference to disk so immediate force-stop,
   * task dismissal (e.g. launching from WhatsApp/Telegram installer), or device reboot
   * never loses the user's choice.
   *
   * Security: Only persists the boolean preference and non-sensitive UID/email identifiers.
   * Passwords and authentication tokens are NEVER stored here.
   */
  fun setRememberMe(enabled: Boolean, uid: String? = null, email: String? = null) {
    val cleanUid = uid?.trim()?.takeIf { it.isNotBlank() }
    val cleanEmail = email?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
    synchronized(this) {
      _isRememberMeEnabled.value = enabled
      prefs?.edit()?.apply {
        putBoolean(KEY_REMEMBER_ME, enabled)
        if (enabled && cleanUid != null) {
          putString(KEY_REMEMBERED_UID, cleanUid)
          if (cleanEmail != null) {
            putString(KEY_REMEMBERED_EMAIL, cleanEmail)
          } else {
            remove(KEY_REMEMBERED_EMAIL)
          }
        } else {
          remove(KEY_REMEMBERED_UID)
          remove(KEY_REMEMBERED_EMAIL)
        }
        if (cleanEmail != null) {
          putString(KEY_LAST_SIGN_IN_EMAIL, cleanEmail)
        }
      }?.commit()
    }
  }

  /**
   * Remembers the user's last signed-in email identifier so the Login screen can prefill it
   * after logout without storing any password, refresh token, or session grant.
   */
  fun saveLastSignInEmail(email: String?) {
    val cleanEmail = email?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return
    synchronized(this) {
      prefs?.edit()?.putString(KEY_LAST_SIGN_IN_EMAIL, cleanEmail)?.commit()
    }
  }

  fun getLastSignInEmail(): String? {
    return prefs?.getString(KEY_LAST_SIGN_IN_EMAIL, null)?.takeIf { it.isNotBlank() }
  }

  fun getRememberedUid(): String? {
    return prefs?.getString(KEY_REMEMBERED_UID, null)?.takeIf { it.isNotBlank() }
  }

  fun getRememberedEmail(): String? {
    return prefs?.getString(KEY_REMEMBERED_EMAIL, null)?.takeIf { it.isNotBlank() }
  }

  /**
   * Synchronously clears remembered session state on explicit logout or account deactivation.
   * Preserves [KEY_LAST_SIGN_IN_EMAIL] so the user's email can still be prefilled on the Login
   * screen (never stores passwords or auto-login tokens).
   */
  fun clearSession() {
    synchronized(this) {
      _isRememberMeEnabled.value = false
      prefs?.edit()?.apply {
        putBoolean(KEY_REMEMBER_ME, false)
        remove(KEY_REMEMBERED_UID)
        remove(KEY_REMEMBERED_EMAIL)
      }?.commit()
    }
  }

  fun isRegistrationNotificationDelivered(uid: String): Boolean {
    if (uid.isBlank()) return false
    val delivered = prefs?.getStringSet(KEY_DELIVERED_REG_NOTIFY_UIDS, emptySet()) ?: emptySet()
    return delivered.contains(uid)
  }

  fun markRegistrationNotificationDelivered(uid: String) {
    if (uid.isBlank()) return
    val p = prefs ?: return
    val delivered = p.getStringSet(KEY_DELIVERED_REG_NOTIFY_UIDS, emptySet())?.toMutableSet() ?: mutableSetOf()
    val failed = p.getStringSet(KEY_FAILED_REG_NOTIFY_UIDS, emptySet())?.toMutableSet() ?: mutableSetOf()
    delivered.add(uid)
    failed.remove(uid)
    p.edit()
      .putStringSet(KEY_DELIVERED_REG_NOTIFY_UIDS, delivered)
      .putStringSet(KEY_FAILED_REG_NOTIFY_UIDS, failed)
      .apply()
  }

  fun markRegistrationNotificationFailed(uid: String) {
    if (uid.isBlank()) return
    val p = prefs ?: return
    val delivered = p.getStringSet(KEY_DELIVERED_REG_NOTIFY_UIDS, emptySet()) ?: emptySet()
    if (delivered.contains(uid)) return
    val failed = p.getStringSet(KEY_FAILED_REG_NOTIFY_UIDS, emptySet())?.toMutableSet() ?: mutableSetOf()
    failed.add(uid)
    p.edit()
      .putStringSet(KEY_FAILED_REG_NOTIFY_UIDS, failed)
      .apply()
  }

  fun getPendingRetryRegistrationUids(): Set<String> {
    val failed = prefs?.getStringSet(KEY_FAILED_REG_NOTIFY_UIDS, emptySet()) ?: emptySet()
    val delivered = prefs?.getStringSet(KEY_DELIVERED_REG_NOTIFY_UIDS, emptySet()) ?: emptySet()
    return failed.filterNot { delivered.contains(it) }.toSet()
  }

  @androidx.annotation.VisibleForTesting
  fun clearRegistrationNotificationStateForTesting() {
    prefs?.edit()
      ?.remove(KEY_DELIVERED_REG_NOTIFY_UIDS)
      ?.remove(KEY_FAILED_REG_NOTIFY_UIDS)
      ?.commit()
  }

  /**
   * Simulates a cold process restart in unit/Robolectric tests by clearing in-memory state
   * and re-reading persisted SharedPreferences from disk.
   */
  @androidx.annotation.VisibleForTesting
  fun simulateProcessRestartForTesting(context: Context) {
    synchronized(this) {
      prefs = null
      boundAppContext = null
      _themeMode.value = AppThemeMode.SYSTEM
      _isRememberMeEnabled.value = true
    }
    init(context)
  }

  fun saveCachedMaintenanceConfig(
    isEnabled: Boolean,
    title: String,
    message: String,
    expectedCompletionTime: String,
    confirmedAtMillis: Long = System.currentTimeMillis()
  ) {
    synchronized(this) {
      prefs?.edit()?.apply {
        putBoolean(KEY_MAINT_HAS_CACHE, true)
        putBoolean(KEY_MAINT_ENABLED, isEnabled)
        putString(KEY_MAINT_TITLE, title)
        putString(KEY_MAINT_MESSAGE, message)
        putString(KEY_MAINT_EXPECTED_TIME, expectedCompletionTime)
        putLong(KEY_MAINT_CONFIRMED_AT, confirmedAtMillis)
      }?.commit()
    }
  }

  fun loadCachedMaintenanceConfig(): com.example.data.maintenance.MaintenanceConfig? {
    val p = prefs ?: return null
    if (!p.getBoolean(KEY_MAINT_HAS_CACHE, false)) return null
    return com.example.data.maintenance.MaintenanceConfig(
      isEnabled = p.getBoolean(KEY_MAINT_ENABLED, false),
      title = p.getString(KEY_MAINT_TITLE, com.example.data.maintenance.MaintenanceConfig.DEFAULT_TITLE)
        ?: com.example.data.maintenance.MaintenanceConfig.DEFAULT_TITLE,
      message = p.getString(KEY_MAINT_MESSAGE, com.example.data.maintenance.MaintenanceConfig.DEFAULT_MESSAGE)
        ?: com.example.data.maintenance.MaintenanceConfig.DEFAULT_MESSAGE,
      expectedCompletionTime = p.getString(KEY_MAINT_EXPECTED_TIME, "") ?: "",
      updatedAtMillis = p.getLong(KEY_MAINT_CONFIRMED_AT, 0L).takeIf { it > 0L }
    )
  }

  fun clearCachedMaintenanceConfig() {
    synchronized(this) {
      prefs?.edit()?.apply {
        remove(KEY_MAINT_HAS_CACHE)
        remove(KEY_MAINT_ENABLED)
        remove(KEY_MAINT_TITLE)
        remove(KEY_MAINT_MESSAGE)
        remove(KEY_MAINT_EXPECTED_TIME)
        remove(KEY_MAINT_CONFIRMED_AT)
      }?.commit()
    }
  }

  @androidx.annotation.VisibleForTesting
  fun resetAllForTesting(context: Context) {
    val appContext = context.applicationContext
    synchronized(this) {
      appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
      prefs = null
      boundAppContext = null
      _themeMode.value = AppThemeMode.SYSTEM
      _isRememberMeEnabled.value = true
    }
    init(appContext)
  }
}
