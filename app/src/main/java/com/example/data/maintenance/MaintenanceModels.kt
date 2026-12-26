package com.example.data.maintenance

import androidx.annotation.Keep

/**
 * Cloud-backed Maintenance Mode configuration stored at `/app_config/maintenance`.
 * Defaults strictly to OFF (`isEnabled = false`) when the document does not exist.
 */
@Keep
data class MaintenanceConfig(
  val isEnabled: Boolean = false,
  val title: String = DEFAULT_TITLE,
  val message: String = DEFAULT_MESSAGE,
  val expectedCompletionTime: String = "",
  val updatedBy: String? = null,
  val updatedAtMillis: Long? = null
) {
  companion object {
    const val DEFAULT_TITLE = "Under Maintenance"
    const val DEFAULT_MESSAGE =
      "Nursing Library is currently undergoing scheduled maintenance to improve your learning experience. Please check back soon."
    const val MAX_TITLE_LENGTH = 120
    const val MAX_MESSAGE_LENGTH = 1000
    const val MAX_EXPECTED_TIME_LENGTH = 120
  }

  val resolvedTitle: String
    get() = title.trim().ifEmpty { DEFAULT_TITLE }

  val resolvedMessage: String
    get() = message.trim().ifEmpty { DEFAULT_MESSAGE }

  val resolvedExpectedCompletionTime: String?
    get() = expectedCompletionTime.trim().takeIf { it.isNotEmpty() }
}

/**
 * Explicitly distinguishes confirmed server states, missing-config default OFF,
 * locally cached maintenance state, and network errors.
 */
enum class MaintenanceStatusSource {
  /** Fresh value confirmed directly by Cloud Firestore server. */
  SERVER_CONFIRMED,
  /** Server confirmed `/app_config/maintenance` does not exist; safely defaults to OFF. */
  CONFIG_MISSING_DEFAULT_OFF,
  /** Loaded from local persistent cache (e.g. cold offline launch before server responds). */
  LOCAL_CACHE,
  /** Server could not be reached; NOT treated as confirmed OFF. */
  NETWORK_ERROR
}

/**
 * Complete reactive UI/domain state for Maintenance Mode.
 *
 * Security & offline behavior:
 * - If server confirms `isEnabled == true`, [isEffectiveMaintenanceOn] is true and persisted locally.
 * - If the device then goes offline or restarts offline, [isEffectiveMaintenanceOn] REMAINS true
 *   (protecting cached/downloaded resources without deleting them) until the server confirms OFF.
 * - If `/app_config/maintenance` is confirmed missing on server, defaults to OFF.
 * - Network errors are surfaced via [statusSource] == [MaintenanceStatusSource.NETWORK_ERROR]
 *   and [lastErrorMessage], never silently mistaken for confirmed OFF.
 */
data class MaintenanceState(
  val config: MaintenanceConfig = MaintenanceConfig(),
  val statusSource: MaintenanceStatusSource = MaintenanceStatusSource.LOCAL_CACHE,
  val isChecking: Boolean = false,
  val lastErrorMessage: String? = null,
  val lastCheckedAtMillis: Long? = null,
  val hasConfirmedServerState: Boolean = false
) {
  val isEffectiveMaintenanceOn: Boolean
    get() = config.isEnabled

  val isNetworkError: Boolean
    get() = statusSource == MaintenanceStatusSource.NETWORK_ERROR
}

data class MaintenanceValidationResult(
  val isValid: Boolean,
  val errors: List<String> = emptyList()
) {
  val primaryError: String? get() = errors.firstOrNull()
}

/**
 * Strict validator aligned 1:1 with `isValidMaintenanceConfig()` in `firestore.rules`.
 */
object MaintenanceValidator {

  fun validate(config: MaintenanceConfig): MaintenanceValidationResult {
    val errors = mutableListOf<String>()
    val cleanTitle = config.title.trim()
    val cleanMessage = config.message.trim()
    val cleanExpected = config.expectedCompletionTime.trim()

    if (cleanTitle.isEmpty()) {
      errors.add("Maintenance title is required.")
    } else if (cleanTitle.length > MaintenanceConfig.MAX_TITLE_LENGTH) {
      errors.add("Maintenance title must be ${MaintenanceConfig.MAX_TITLE_LENGTH} characters or fewer.")
    }

    if (cleanMessage.isEmpty()) {
      errors.add("Maintenance message is required.")
    } else if (cleanMessage.length > MaintenanceConfig.MAX_MESSAGE_LENGTH) {
      errors.add("Maintenance message must be ${MaintenanceConfig.MAX_MESSAGE_LENGTH} characters or fewer.")
    }

    if (cleanExpected.length > MaintenanceConfig.MAX_EXPECTED_TIME_LENGTH) {
      errors.add("Expected completion time must be ${MaintenanceConfig.MAX_EXPECTED_TIME_LENGTH} characters or fewer.")
    }

    return MaintenanceValidationResult(isValid = errors.isEmpty(), errors = errors)
  }
}
