package com.example.data.social

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log

/**
 * Safely launches validated social media URLs in their installed official Android app
 * (Instagram or WhatsApp) and automatically falls back to the user's browser
 * if the native app is not installed or cannot handle the link.
 */
object SocialMediaLinkHelper {
  private const val TAG = "SocialMediaLinkHelper"

  /**
   * Opens [url] for [platform] using an installed native app first, then browser fallback.
   * Refuses any URL that fails strict HTTPS + official platform domain validation.
   *
   * @return `true` if an Activity was launched cleanly, `false` otherwise.
   */
  fun openSocialLink(
    context: Context,
    platform: SocialMediaPlatform,
    url: String?
  ): Boolean {
    val cleanUrl = url?.trim().orEmpty()
    val validation = SocialMediaUrlValidator.validateUrl(platform, cleanUrl, allowEmpty = false)
    if (!validation.isValid) {
      Log.w(TAG, "Refused to open invalid ${platform.displayName} URL: $url")
      return false
    }

    val parsedUri = Uri.parse(cleanUrl)
    val needsNewTaskFlag = context !is Activity

    // 1. Try installed official platform app package(s) first
    val packageManager = context.packageManager
    for (packageName in platform.nativePackages) {
      val appIntent = Intent(Intent.ACTION_VIEW, parsedUri).apply {
        setPackage(packageName)
        if (needsNewTaskFlag) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      val resolved = try {
        appIntent.resolveActivity(packageManager) != null
      } catch (_: Exception) {
        false
      }
      if (resolved) {
        try {
          context.startActivity(appIntent)
          return true
        } catch (e: ActivityNotFoundException) {
          Log.w(TAG, "Native app $packageName could not handle ${platform.displayName} link: ${e.message}")
        } catch (e: SecurityException) {
          Log.w(TAG, "SecurityException launching $packageName for ${platform.displayName}: ${e.message}")
        }
      }
    }

    // 2. Fall back to standard browsable ACTION_VIEW (system browser / default handler)
    return try {
      val browserIntent = Intent(Intent.ACTION_VIEW, parsedUri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        if (needsNewTaskFlag) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(browserIntent)
      true
    } catch (e: ActivityNotFoundException) {
      Log.w(TAG, "No app or browser available to open ${platform.displayName} link ($cleanUrl): ${e.message}")
      false
    } catch (e: SecurityException) {
      Log.w(TAG, "SecurityException opening ${platform.displayName} link in browser: ${e.message}")
      false
    } catch (e: Exception) {
      Log.w(TAG, "Unexpected error opening ${platform.displayName} link ($cleanUrl): ${e.message}")
      false
    }
  }
}
