package com.example.data.notifications

import android.content.Intent
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class NotificationCategory(
  val key: String,
  val label: String,
  val shortLabel: String,
  val channelId: String,
  val channelName: String,
  val channelDescription: String,
  val legacyChannelId: String? = null
) {
  NEW_BOOK(
    key = "NEW_BOOK",
    label = "Books",
    shortLabel = "Book",
    channelId = "nursing_books_v2",
    channelName = "New Nursing Books",
    channelDescription = "High-priority alerts when new INC nursing textbooks or references are published.",
    legacyChannelId = "nursing_books"
  ),
  NEW_SYLLABUS(
    key = "NEW_SYLLABUS",
    label = "Syllabus",
    shortLabel = "Syllabus",
    channelId = "nursing_syllabus_v2",
    channelName = "Syllabus Updates",
    channelDescription = "High-priority alerts when updated B.Sc., M.Sc., or NP nursing syllabi are published.",
    legacyChannelId = "nursing_syllabus"
  ),
  NEW_RESEARCH_PAPER(
    key = "NEW_RESEARCH_PAPER",
    label = "Research Papers",
    shortLabel = "Research",
    channelId = "nursing_research_v2",
    channelName = "Research Papers",
    channelDescription = "High-priority alerts when peer-reviewed nursing research papers are published.",
    legacyChannelId = "nursing_research"
  ),
  NEW_PYQ_PAPER(
    key = "NEW_PYQ_PAPER",
    label = "Previous Year Papers",
    shortLabel = "PYQ Paper",
    channelId = "nursing_pyq_v2",
    channelName = "Previous Year Papers",
    channelDescription = "High-priority alerts when new university previous year question papers are published.",
    legacyChannelId = "nursing_pyq"
  ),
  ANNOUNCEMENT(
    key = "ANNOUNCEMENT",
    label = "Admin Announcements",
    shortLabel = "Announcement",
    channelId = "nursing_announcements",
    channelName = "Admin Announcements",
    channelDescription = "Important institutional announcements from Nursing Library administrators.",
    legacyChannelId = null
  );

  companion object {
    fun fromKey(raw: String?): NotificationCategory {
      if (raw.isNullOrBlank()) return ANNOUNCEMENT
      return values().firstOrNull {
        it.key.equals(raw.trim(), ignoreCase = true) ||
          it.name.equals(raw.trim(), ignoreCase = true)
      } ?: ANNOUNCEMENT
    }
  }
}

enum class NotificationTargetMode(val key: String, val label: String) {
  ALL_USERS("ALL_USERS", "All Users"),
  SEMESTER_WISE("SEMESTER_WISE", "Semester-Wise");

  companion object {
    fun fromKey(raw: String?): NotificationTargetMode {
      return values().firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: ALL_USERS
    }
  }
}

enum class NotificationAudienceType(val key: String, val label: String, val requiresSemesters: Boolean) {
  ALL_STUDENTS_AND_TEACHERS("ALL_STUDENTS_AND_TEACHERS", "All Students & Teachers", false),
  STUDENTS_ONLY("STUDENTS_ONLY", "Students Only", false),
  TEACHERS_ONLY("TEACHERS_ONLY", "Teachers Only", false),
  SELECTED_SEMESTER_STUDENTS("SELECTED_SEMESTER_STUDENTS", "Selected Semester Students", true),
  SELECTED_SEMESTER_STUDENTS_AND_TEACHERS(
    "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS",
    "Selected Semester Students & Teachers",
    true
  );

  companion object {
    fun fromKey(raw: String?): NotificationAudienceType {
      return values().firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) }
        ?: ALL_STUDENTS_AND_TEACHERS
    }
  }
}

/**
 * Honest campaign lifecycle states.
 * Never reports "DELIVERED" merely because FCM accepted a send request.
 */
enum class NotificationCampaignStatus(val key: String, val label: String) {
  QUEUED("QUEUED", "Queued"),
  PROCESSING("PROCESSING", "Processing"),
  ACCEPTED_BY_FCM("ACCEPTED_BY_FCM", "Accepted by FCM"),
  PARTIAL_FAILURE("PARTIAL_FAILURE", "Partial Failure"),
  FAILED("FAILED", "Failed"),
  BACKEND_NOT_CONFIGURED("BACKEND_NOT_CONFIGURED", "Awaiting Backend Dispatch"),
  DELETING("DELETING", "Deleting");

  val isRetryable: Boolean
    get() = this == QUEUED ||
      this == FAILED ||
      this == PARTIAL_FAILURE ||
      this == BACKEND_NOT_CONFIGURED

  companion object {
    fun fromKey(raw: String?): NotificationCampaignStatus {
      return values().firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: QUEUED
    }
  }
}

data class AutoNotificationDispatchEvent(
  val id: Long = System.currentTimeMillis(),
  val campaignId: String,
  val category: NotificationCategory,
  val contentTitle: String,
  val status: NotificationCampaignStatus?,
  val message: String,
  val isError: Boolean
)

data class AutoNotificationFailure(
  val campaignId: String,
  val category: NotificationCategory,
  val contentId: String? = null,
  val contentTitle: String,
  val status: NotificationCampaignStatus? = null,
  val errorMessage: String,
  val occurredAtMillis: Long = System.currentTimeMillis(),
  val hasPendingPayloadRetry: Boolean = false
)

data class NotificationDeepLink(
  val category: NotificationCategory,
  val contentId: String? = null,
  val contentTitle: String? = null,
  val universityId: String? = null,
  val campaignId: String? = null,
  val notificationId: String? = null,
  val messageBody: String? = null,
  val targetUid: String? = null,
  val actionUrl: String? = null
) {
  companion object {
    const val EXTRA_CATEGORY = "nursing_notif_category"
    const val EXTRA_CONTENT_ID = "nursing_notif_content_id"
    const val EXTRA_CONTENT_TITLE = "nursing_notif_content_title"
    const val EXTRA_UNIVERSITY_ID = "nursing_notif_university_id"
    const val EXTRA_CAMPAIGN_ID = "nursing_notif_campaign_id"
    const val EXTRA_NOTIFICATION_ID = "nursing_notif_id"
    const val EXTRA_MESSAGE_BODY = "nursing_notif_body"
    const val EXTRA_TARGET_UID = "nursing_notif_target_uid"
    const val EXTRA_ACTION_URL = "nursing_notif_action_url"

    private fun Intent.readStringExtraCompat(vararg keys: String): String? {
      for (key in keys) {
        val value = getStringExtra(key) ?: extras?.getString(key)
        val trimmed = value?.trim()
        if (!trimmed.isNullOrEmpty()) return trimmed
      }
      return null
    }

    fun fromIntent(intent: Intent?): NotificationDeepLink? {
      if (intent == null) return null
      val rawCategory = intent.readStringExtraCompat(EXTRA_CATEGORY, "category")
      val actionUrl = NotificationLinkValidator.sanitizeInput(
        intent.readStringExtraCompat(EXTRA_ACTION_URL, "actionUrl")
      ).takeIf { it.isNotEmpty() }
      if (rawCategory == null && actionUrl == null) return null
      val contentId = intent.readStringExtraCompat(EXTRA_CONTENT_ID, "contentId")
      val contentTitle = intent.readStringExtraCompat(EXTRA_CONTENT_TITLE, "contentTitle", "title")
      val universityId = intent.readStringExtraCompat(EXTRA_UNIVERSITY_ID, "universityId")
      val campaignId = intent.readStringExtraCompat(EXTRA_CAMPAIGN_ID, "campaignId")
      val notificationId = intent.readStringExtraCompat(EXTRA_NOTIFICATION_ID, "notificationId") ?: campaignId
      val body = intent.readStringExtraCompat(EXTRA_MESSAGE_BODY, "body")
      val targetUid = intent.readStringExtraCompat(EXTRA_TARGET_UID, "targetUid")

      return NotificationDeepLink(
        category = NotificationCategory.fromKey(rawCategory),
        contentId = contentId,
        contentTitle = contentTitle,
        universityId = universityId,
        campaignId = campaignId,
        notificationId = notificationId,
        messageBody = body,
        targetUid = targetUid,
        actionUrl = actionUrl
      )
    }

    fun writeToIntent(intent: Intent, deepLink: NotificationDeepLink) {
      intent.putExtra(EXTRA_CATEGORY, deepLink.category.key)
      deepLink.contentId?.let { intent.putExtra(EXTRA_CONTENT_ID, it) }
      deepLink.contentTitle?.let { intent.putExtra(EXTRA_CONTENT_TITLE, it) }
      deepLink.universityId?.let { intent.putExtra(EXTRA_UNIVERSITY_ID, it) }
      deepLink.campaignId?.let { intent.putExtra(EXTRA_CAMPAIGN_ID, it) }
      deepLink.notificationId?.let { intent.putExtra(EXTRA_NOTIFICATION_ID, it) }
      deepLink.messageBody?.let { intent.putExtra(EXTRA_MESSAGE_BODY, it) }
      deepLink.targetUid?.let { intent.putExtra(EXTRA_TARGET_UID, it) }
      NotificationLinkValidator.sanitizeInput(deepLink.actionUrl).takeIf { it.isNotEmpty() }?.let {
        intent.putExtra(EXTRA_ACTION_URL, it)
      }
    }

    fun clearFromIntent(intent: Intent?) {
      if (intent == null) return
      listOf(
        EXTRA_CATEGORY, EXTRA_CONTENT_ID, EXTRA_CONTENT_TITLE,
        EXTRA_UNIVERSITY_ID, EXTRA_CAMPAIGN_ID, EXTRA_NOTIFICATION_ID, EXTRA_MESSAGE_BODY,
        EXTRA_TARGET_UID, EXTRA_ACTION_URL,
        "category", "contentId", "contentTitle", "universityId", "campaignId",
        "notificationId", "body", "targetUid", "actionUrl"
      ).forEach { intent.removeExtra(it) }
    }
  }
}

data class NotificationCampaign(
  val id: String,
  val eventKey: String,
  val title: String,
  val body: String,
  val category: NotificationCategory,
  val targetMode: NotificationTargetMode = NotificationTargetMode.ALL_USERS,
  val audienceType: NotificationAudienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
  val targetSemesters: List<Int> = emptyList(),
  val contentId: String? = null,
  val contentTitle: String? = null,
  val universityId: String? = null,
  val actionUrl: String? = null,
  val isAutomatic: Boolean = false,
  val createdByUid: String = "",
  val createdByName: String = "",
  val status: NotificationCampaignStatus = NotificationCampaignStatus.QUEUED,
  val targetUserCount: Int = 0,
  val inboxWrittenCount: Int = 0,
  val fcmAcceptedCount: Int = 0,
  val fcmFailedCount: Int = 0,
  val invalidTokensCleanedCount: Int = 0,
  val attemptCount: Int = 0,
  val lastError: String? = null,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = System.currentTimeMillis(),
  val processedAtMillis: Long? = null,
  val deliveryOutcome: String? = null,
  val hasMoreRecipients: Boolean = false,
  val batchCount: Int = 0,
  val deleteDeletedCount: Int = 0,
  val deleteLastError: String? = null
) {
  val isContinuationPending: Boolean
    get() = hasMoreRecipients && status != NotificationCampaignStatus.ACCEPTED_BY_FCM

  val audienceSummary: String
    get() {
      val semSuffix = if (targetSemesters.isNotEmpty()) {
        " • Sem ${targetSemesters.sorted().joinToString(", ")}"
      } else {
        ""
      }
      return "${audienceType.label}$semSuffix"
    }

  fun isStaleProcessing(nowMillis: Long = System.currentTimeMillis(), staleThresholdMs: Long = 90_000L): Boolean {
    return status == NotificationCampaignStatus.PROCESSING &&
      (nowMillis - updatedAtMillis) >= staleThresholdMs
  }
}

data class UserInboxNotification(
  val id: String,
  val campaignId: String,
  val title: String,
  val body: String,
  val category: NotificationCategory,
  val contentId: String? = null,
  val contentTitle: String? = null,
  val universityId: String? = null,
  val targetSemesters: List<Int> = emptyList(),
  val actionUrl: String? = null,
  val isRead: Boolean = false,
  val readAtMillis: Long? = null,
  val isHidden: Boolean = false,
  val hiddenAtMillis: Long? = null,
  val createdAtMillis: Long = System.currentTimeMillis()
) {
  fun toDeepLink(): NotificationDeepLink = NotificationDeepLink(
    category = category,
    contentId = contentId,
    contentTitle = contentTitle ?: title,
    universityId = universityId,
    campaignId = campaignId,
    notificationId = id,
    messageBody = body,
    actionUrl = NotificationLinkValidator.sanitizeInput(actionUrl).takeIf { it.isNotEmpty() }
  )
}

data class ClearAllNotificationsResult(
  val totalVisibleTargeted: Int,
  val clearedCount: Int,
  val failedCount: Int,
  val batchesCommitted: Int,
  val partialFailure: Boolean = false,
  val errorMessage: String? = null
) {
  val isCompleteSuccess: Boolean
    get() = !partialFailure && failedCount == 0
}

data class UserNotificationSettings(
  val masterEnabled: Boolean = true,
  val booksEnabled: Boolean = true,
  val syllabusEnabled: Boolean = true,
  val researchPapersEnabled: Boolean = true,
  val previousYearPapersEnabled: Boolean = true,
  val announcementsEnabled: Boolean = true,
  val subscribedSemesters: List<Int> = emptyList(),
  val updatedAtMillis: Long = System.currentTimeMillis()
) {
  fun isCategoryEnabled(category: NotificationCategory): Boolean {
    if (!masterEnabled) return false
    return when (category) {
      NotificationCategory.NEW_BOOK -> booksEnabled
      NotificationCategory.NEW_SYLLABUS -> syllabusEnabled
      NotificationCategory.NEW_RESEARCH_PAPER -> researchPapersEnabled
      NotificationCategory.NEW_PYQ_PAPER -> previousYearPapersEnabled
      NotificationCategory.ANNOUNCEMENT -> announcementsEnabled
    }
  }
}

data class FcmDeviceTokenRecord(
  val tokenId: String,
  val token: String,
  val platform: String = "ANDROID",
  val deviceModel: String = "",
  val appVersionName: String = "",
  val isActive: Boolean = true,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Deterministic publication event ID builder ensuring idempotent automatic notifications.
 * Repeated edits or retries for the same published resource map to the exact same campaignId.
 */
object NotificationEventIds {
  private fun sanitizeId(raw: String): String {
    return raw.trim()
      .replace(Regex("[^A-Za-z0-9_-]"), "_")
      .ifBlank { "unknown" }
  }

  fun forBookPublication(bookId: String): String = "pub_book_${sanitizeId(bookId)}"
  fun forCompetitiveBookPublication(bookId: String): String = "pub_comp_book_${sanitizeId(bookId)}"
  fun forSyllabusPublication(syllabusId: String): String = "pub_syllabus_${sanitizeId(syllabusId)}"
  fun forResearchPaperPublication(paperId: String): String = "pub_research_${sanitizeId(paperId)}"
  fun forPyqPublication(paperId: String): String = "pub_pyq_${sanitizeId(paperId)}"
  fun forManualAnnouncement(timestampMillis: Long, suffix: Int): String =
    "manual_${timestampMillis}_$suffix"

  fun isCompetitiveBookCampaign(campaignId: String?): Boolean =
    campaignId?.trim()?.startsWith("pub_comp_book_", ignoreCase = true) == true
}

/**
 * Authoritative recipient targeting & preference evaluation logic.
 * Mirrors the exact server-side Cloudflare Worker targeting rules 1:1.
 */
object NotificationTargetingEngine {
  fun isUserEligible(
    user: UserAccount,
    campaign: NotificationCampaign,
    settings: UserNotificationSettings = UserNotificationSettings()
  ): Boolean {
    if (!user.isActive) return false
    if (user.role != UserRole.STUDENT && user.role != UserRole.TEACHER) return false
    if (!settings.isCategoryEnabled(campaign.category)) return false

    val normalizedSemesters = campaign.targetSemesters.filter { it in 1..8 }.toSet()
    val teacherSubscribed = settings.subscribedSemesters.filter { it in 1..8 }.toSet()

    return when (campaign.audienceType) {
      NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS -> true
      NotificationAudienceType.STUDENTS_ONLY -> user.role == UserRole.STUDENT
      NotificationAudienceType.TEACHERS_ONLY -> user.role == UserRole.TEACHER
      NotificationAudienceType.SELECTED_SEMESTER_STUDENTS -> {
        if (normalizedSemesters.isEmpty()) return false
        user.role == UserRole.STUDENT && user.semesterOrYear in normalizedSemesters
      }
      NotificationAudienceType.SELECTED_SEMESTER_STUDENTS_AND_TEACHERS -> {
        if (normalizedSemesters.isEmpty()) return false
        when (user.role) {
          UserRole.STUDENT -> user.semesterOrYear in normalizedSemesters
          UserRole.TEACHER -> {
            // Teachers receive semester-specific alerts via explicit admin targeting
            // (when they have not narrowed subscribedSemesters) OR when their subscribed semesters match.
            teacherSubscribed.isEmpty() || teacherSubscribed.any { it in normalizedSemesters }
          }
          else -> false
        }
      }
    }
  }
}

/**
 * Pure JVM validator for optional HTTPS action URLs attached to manual push notifications.
 */
object NotificationLinkValidator {
  const val MAX_URL_LENGTH = 2000

  private fun isInvisibleFormatCodePoint(cp: Int): Boolean {
    return Character.getType(cp) == Character.FORMAT.toInt() ||
      cp == 0x034F || cp == 0x115F || cp == 0x1160 || cp == 0x180E ||
      cp in 0x200B..0x200F || cp in 0x2060..0x2064 ||
      cp == 0x2800 || cp == 0x3164 || cp == 0xFEFF || cp == 0xFFA0 ||
      cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF
  }

  private fun isLineBreakCodePoint(cp: Int): Boolean {
    return cp == 0x000A || cp == 0x000D || cp == 0x0085 || cp == 0x2028 || cp == 0x2029
  }

  private fun isEdgeTrimCodePoint(cp: Int): Boolean {
    return Character.isWhitespace(cp) || Character.isSpaceChar(cp) ||
      cp <= 0x20 || isLineBreakCodePoint(cp)
  }

  private fun describeSpaceCodePoint(cp: Int): String {
    return when (cp) {
      0x0020 -> "space"
      0x0009 -> "tab"
      0x00A0 -> "non-breaking space"
      0x202F -> "narrow no-break space"
      0x3000 -> "full-width space"
      else -> "space U+${"%04X".format(cp)}"
    }
  }

  private fun unicodeCategoryName(cp: Int): String {
    return when (Character.getType(cp)) {
      Character.FORMAT.toInt() -> "Cf"
      Character.CONTROL.toInt() -> "Cc"
      Character.SPACE_SEPARATOR.toInt() -> "Zs"
      Character.LINE_SEPARATOR.toInt() -> "Zl"
      Character.PARAGRAPH_SEPARATOR.toInt() -> "Zp"
      Character.NON_SPACING_MARK.toInt() -> "Mn"
      Character.UNASSIGNED.toInt() -> "Cn"
      else -> "Other"
    }
  }

  /**
   * Produces a safe, privacy-preserving diagnostic summary containing only string lengths
   * and code points/categories of whitespace, control, invisible, or non-ASCII characters.
   * Never includes the actual URL text, credentials, path, or query parameters.
   */
  fun describeInputCodePoints(rawUrl: String?): String {
    if (rawUrl == null) return "raw=null"
    val cleaned = sanitizeInput(rawUrl)
    val specials = mutableListOf<String>()
    var i = 0
    var cpIndex = 0
    while (i < rawUrl.length && specials.size < 20) {
      val cp = rawUrl.codePointAt(i)
      val isSpecial = cp > 0x7E || cp <= 0x20 || isInvisibleFormatCodePoint(cp) ||
        isLineBreakCodePoint(cp) || Character.isWhitespace(cp) || Character.isSpaceChar(cp)
      if (isSpecial) {
        specials += "${cpIndex + 1}:U+${"%04X".format(cp)}(${unicodeCategoryName(cp)})"
      }
      i += Character.charCount(cp)
      cpIndex++
    }
    return "rawLen=${rawUrl.length}, cleanedLen=${cleaned.length}, special=$specials"
  }

  /**
   * Strips invisible Unicode format characters (zero-width spaces, BOM, bidi markers, soft hyphens,
   * supplementary tag/variation-selector characters) that Android Share sheets and keyboards often
   * attach to copied URLs, and trims leading/trailing ASCII/Unicode whitespace (including NBSP
   * `\u00A0` and narrow spaces `\u202F`) and line breaks.
   * Preserves internal characters so genuine internal spaces/line breaks remain detectable and rejected.
   */
  fun sanitizeInput(rawUrl: String?): String {
    if (rawUrl.isNullOrEmpty()) return ""
    val withoutFormatChars = buildString(rawUrl.length) {
      var i = 0
      while (i < rawUrl.length) {
        val cp = rawUrl.codePointAt(i)
        val charCount = Character.charCount(cp)
        if (!isInvisibleFormatCodePoint(cp)) {
          append(rawUrl, i, i + charCount)
        }
        i += charCount
      }
    }
    var start = 0
    var end = withoutFormatChars.length
    while (start < end) {
      val cp = withoutFormatChars.codePointAt(start)
      if (!isEdgeTrimCodePoint(cp)) break
      start += Character.charCount(cp)
    }
    while (end > start) {
      val cp = withoutFormatChars.codePointBefore(end)
      if (!isEdgeTrimCodePoint(cp)) break
      end -= Character.charCount(cp)
    }
    return withoutFormatChars.substring(start, end)
  }

  fun validateOptionalHttpsUrl(
    rawUrl: String?,
    fieldLabel: String = "URL"
  ): Result<String?> {
    val cleaned = sanitizeInput(rawUrl)
    if (cleaned.isEmpty()) return Result.success(null)

    if (cleaned.length > MAX_URL_LENGTH) {
      return Result.failure(
        IllegalArgumentException("$fieldLabel must be $MAX_URL_LENGTH characters or fewer.")
      )
    }

    var idx = 0
    var cpPos = 0
    while (idx < cleaned.length) {
      val cp = cleaned.codePointAt(idx)
      if (isLineBreakCodePoint(cp)) {
        return Result.failure(
          IllegalArgumentException("$fieldLabel cannot contain line breaks (at character ${cpPos + 1}).")
        )
      }
      if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
        val label = describeSpaceCodePoint(cp)
        return Result.failure(
          IllegalArgumentException("$fieldLabel cannot contain spaces or line breaks ($label at character ${cpPos + 1}).")
        )
      }
      if (Character.isISOControl(cp)) {
        return Result.failure(
          IllegalArgumentException("$fieldLabel contains invalid control characters (U+${"%04X".format(cp)} at character ${cpPos + 1}).")
        )
      }
      idx += Character.charCount(cp)
      cpPos++
    }

    val normalized = when {
      cleaned.startsWith("https://", ignoreCase = true) -> "https://" + cleaned.substring(8)
      cleaned.startsWith("http://", ignoreCase = true) -> {
        return Result.failure(
          IllegalArgumentException("$fieldLabel must start with https:// (insecure http:// links are not allowed).")
        )
      }
      else -> {
        return Result.failure(
          IllegalArgumentException("$fieldLabel must be a valid https:// web address.")
        )
      }
    }

    val afterScheme = normalized.substring(8)
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
    val authority = if (authorityEnd == -1) afterScheme else afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty() || authority.contains('@') || authority.contains('\\')) {
      return Result.failure(
        IllegalArgumentException("Enter a valid https:// $fieldLabel without embedded credentials.")
      )
    }

    val parsed = normalized.toHttpUrlOrNull()
      ?: return Result.failure(
        IllegalArgumentException("Enter a valid https:// $fieldLabel (for example, https://example.com/notice).")
      )
    val host = parsed.host
    val lowerHost = host.lowercase()
    if (!parsed.isHttps ||
      parsed.username.isNotEmpty() ||
      parsed.password.isNotEmpty() ||
      host.isBlank() ||
      lowerHost == "localhost" ||
      lowerHost.endsWith(".localhost") ||
      host.startsWith('[') ||
      host.endsWith(']') ||
      !host.contains('.') ||
      host.startsWith('.') ||
      host.endsWith('.') ||
      host.contains("..")
    ) {
      return Result.failure(
        IllegalArgumentException("Enter a valid https:// $fieldLabel with a full domain name.")
      )
    }
    return Result.success(normalized)
  }
}
