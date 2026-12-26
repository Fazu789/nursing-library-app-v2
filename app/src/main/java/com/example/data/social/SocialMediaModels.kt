package com.example.data.social

import androidx.annotation.Keep
import java.net.URI
import java.util.Locale

/**
 * Supported official Nursing Library social media platforms for "Connect With Us".
 */
enum class SocialMediaPlatform(
  val id: String,
  val displayName: String,
  val acceptedDomainsHint: String,
  val nativePackages: List<String>
) {
  INSTAGRAM(
    id = "instagram",
    displayName = "Instagram",
    acceptedDomainsHint = "Official HTTPS link on instagram.com",
    nativePackages = listOf("com.instagram.android")
  ),
  WHATSAPP(
    id = "whatsapp",
    displayName = "WhatsApp Channel",
    acceptedDomainsHint = "Official HTTPS WhatsApp Channel link on whatsapp.com/channel/",
    nativePackages = listOf("com.whatsapp", "com.whatsapp.w4b")
  )
}

/**
 * Resolved social media link entry ready for display and launch.
 */
data class SocialMediaLinkItem(
  val platform: SocialMediaPlatform,
  val url: String,
  val isEnabled: Boolean
)

/**
 * Cloud-backed configuration stored at `/app_config/social_media`.
 * Defaults are strictly empty and disabled — no fake or placeholder links are ever pre-populated.
 */
@Keep
data class SocialMediaConfig(
  val instagramUrl: String = "",
  val instagramEnabled: Boolean = false,
  val whatsappUrl: String = "",
  val whatsappEnabled: Boolean = false,
  val updatedBy: String? = null,
  val updatedAtMillis: Long? = null
) {
  fun urlFor(platform: SocialMediaPlatform): String = when (platform) {
    SocialMediaPlatform.INSTAGRAM -> instagramUrl
    SocialMediaPlatform.WHATSAPP -> whatsappUrl
  }

  fun isEnabled(platform: SocialMediaPlatform): Boolean = when (platform) {
    SocialMediaPlatform.INSTAGRAM -> instagramEnabled
    SocialMediaPlatform.WHATSAPP -> whatsappEnabled
  }

  /**
   * Returns only platforms that are explicitly enabled AND contain a valid HTTPS URL
   * on an official platform domain. Missing or disabled links are strictly hidden.
   */
  fun visibleLinks(): List<SocialMediaLinkItem> {
    return SocialMediaPlatform.entries.mapNotNull { platform ->
      val trimmed = urlFor(platform).trim()
      val enabled = isEnabled(platform)
      if (enabled && SocialMediaUrlValidator.validateUrl(platform, trimmed, allowEmpty = false).isValid) {
        SocialMediaLinkItem(platform = platform, url = trimmed, isEnabled = true)
      } else {
        null
      }
    }
  }

  fun hasAnyVisibleLink(): Boolean = visibleLinks().isNotEmpty()

  fun withPlatformUpdated(
    platform: SocialMediaPlatform,
    url: String,
    enabled: Boolean
  ): SocialMediaConfig {
    val cleanUrl = url.trim()
    return when (platform) {
      SocialMediaPlatform.INSTAGRAM -> copy(instagramUrl = cleanUrl, instagramEnabled = enabled)
      SocialMediaPlatform.WHATSAPP -> copy(whatsappUrl = cleanUrl, whatsappEnabled = enabled)
    }
  }

  fun withPlatformRemoved(platform: SocialMediaPlatform): SocialMediaConfig {
    return withPlatformUpdated(platform = platform, url = "", enabled = false)
  }
}

/**
 * Validation result for a single URL or full [SocialMediaConfig].
 */
data class SocialMediaValidationResult(
  val isValid: Boolean,
  val errors: List<String> = emptyList()
) {
  val primaryError: String? get() = errors.firstOrNull()
}

/**
 * Strict HTTPS and official platform domain validator aligned 1:1 with `firestore.rules`
 * for `/app_config/social_media`.
 */
object SocialMediaUrlValidator {

  private const val MAX_URL_LENGTH = 500

  private val INSTAGRAM_HOSTS = setOf("instagram.com", "www.instagram.com", "m.instagram.com")
  private val WHATSAPP_HOSTS = setOf("whatsapp.com", "www.whatsapp.com")

  // Regexes mirrored 1:1 with firestore.rules helper functions
  private val INSTAGRAM_REGEX = Regex("""^https://(www\.|m\.)?instagram\.com/[^\s?#]+(\?[^\s]*)?$""")
  private val WHATSAPP_CHANNEL_REGEX = Regex("""^https://(www\.)?whatsapp\.com/channel/[^\s?#]+(\?[^\s]*)?$""")

  fun validateUrl(
    platform: SocialMediaPlatform,
    rawUrl: String?,
    allowEmpty: Boolean = true
  ): SocialMediaValidationResult {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) {
      return if (allowEmpty) {
        SocialMediaValidationResult(isValid = true)
      } else {
        SocialMediaValidationResult(
          isValid = false,
          errors = listOf("Please enter an official ${platform.displayName} HTTPS link.")
        )
      }
    }

    if (trimmed.length > MAX_URL_LENGTH) {
      return SocialMediaValidationResult(
        isValid = false,
        errors = listOf("${platform.displayName} link must be $MAX_URL_LENGTH characters or fewer.")
      )
    }

    if (trimmed.any { it.isWhitespace() }) {
      return SocialMediaValidationResult(
        isValid = false,
        errors = listOf("${platform.displayName} link must not contain spaces.")
      )
    }

    if (!trimmed.startsWith("https://")) {
      return SocialMediaValidationResult(
        isValid = false,
        errors = listOf("${platform.displayName} link must start with https://.")
      )
    }

    val uri = runCatching { URI(trimmed) }.getOrNull()
      ?: return SocialMediaValidationResult(
        isValid = false,
        errors = listOf("${platform.displayName} link is not a valid HTTPS URL.")
      )

    if (uri.scheme != "https" || uri.userInfo != null || uri.port != -1) {
      return SocialMediaValidationResult(
        isValid = false,
        errors = listOf("${platform.displayName} link must be a standard official HTTPS URL.")
      )
    }

    val host = uri.host?.lowercase(Locale.ROOT)
      ?: return SocialMediaValidationResult(
        isValid = false,
        errors = listOf("${platform.displayName} link must include an official domain.")
      )

    val path = uri.rawPath.orEmpty()

    return when (platform) {
      SocialMediaPlatform.INSTAGRAM -> {
        val cleanPath = path.trim('/')
        if (host !in INSTAGRAM_HOSTS || cleanPath.isEmpty() || !INSTAGRAM_REGEX.matches(trimmed)) {
          SocialMediaValidationResult(
            isValid = false,
            errors = listOf("Enter a valid official Instagram HTTPS link on instagram.com.")
          )
        } else {
          SocialMediaValidationResult(isValid = true)
        }
      }

      SocialMediaPlatform.WHATSAPP -> {
        val channelSegment = path.removePrefix("/channel/").trim('/')
        if (
          host !in WHATSAPP_HOSTS ||
          !path.startsWith("/channel/") ||
          channelSegment.isEmpty() ||
          !WHATSAPP_CHANNEL_REGEX.matches(trimmed)
        ) {
          SocialMediaValidationResult(
            isValid = false,
            errors = listOf("Enter a valid official WhatsApp Channel HTTPS link on whatsapp.com/channel/.")
          )
        } else {
          SocialMediaValidationResult(isValid = true)
        }
      }
    }
  }

  fun validateConfig(config: SocialMediaConfig): SocialMediaValidationResult {
    val errors = mutableListOf<String>()

    SocialMediaPlatform.entries.forEach { platform ->
      val url = config.urlFor(platform).trim()
      val enabled = config.isEnabled(platform)
      if (enabled && url.isEmpty()) {
        errors.add("Cannot enable ${platform.displayName} without a valid official HTTPS link.")
      } else if (url.isNotEmpty()) {
        val res = validateUrl(platform, url, allowEmpty = false)
        if (!res.isValid) {
          errors.addAll(res.errors)
        }
      }
    }

    return SocialMediaValidationResult(isValid = errors.isEmpty(), errors = errors)
  }
}
