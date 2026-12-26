package com.example.data.notifications

import android.util.Log
import com.example.data.AppPreferences
import com.example.data.FirebaseConfig
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles Firebase Cloud Messaging token refreshes and incoming foreground/background
 * push notifications for Nursing Library.
 *
 * Safety rules:
 * - Never binds tokens or displays private notifications when signed out / in guest state.
 * - Deduplicates repeated messages using deterministic campaignId / messageId.
 * - Attaches deep-link extras so tapping any notification opens the relevant content screen.
 */
class NursingFirebaseMessagingService : FirebaseMessagingService() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onNewToken(token: String) {
    super.onNewToken(token)
    AppPreferences.init(applicationContext)
    FcmTokenManager.init(applicationContext)
    FirebaseConfig.initialize(applicationContext)

    val activeUid = FirebaseConfig.auth?.currentUser?.uid
    if (activeUid.isNullOrBlank()) {
      Log.i(TAG, "FCM token refreshed while unauthenticated; deferring registration until sign-in.")
      return
    }

    serviceScope.launch {
      FcmTokenManager.syncCurrentDeviceTokenForUser(uid = activeUid, explicitToken = token)
    }
  }

  override fun onMessageReceived(message: RemoteMessage) {
    super.onMessageReceived(message)
    AppPreferences.init(applicationContext)
    FcmTokenManager.init(applicationContext)
    FirebaseConfig.initialize(applicationContext)

    // Never expose private push notifications to logged-out or guest sessions.
    val activeUid = FirebaseConfig.auth?.currentUser?.uid
    if (activeUid.isNullOrBlank()) {
      Log.w(TAG, "Ignoring incoming push notification because no authenticated user is signed in.")
      return
    }

    val data = message.data
    val targetUid = data["targetUid"]?.trim()
    if (!targetUid.isNullOrBlank() && targetUid != activeUid) {
      Log.w(TAG, "Ignoring push notification targeted to a different account (account-switch safety).")
      return
    }

    val category = NotificationCategory.fromKey(data["category"])
    val contentTitle = data["contentTitle"]?.trim()?.takeIf { it.isNotEmpty() }
    val rawTitle = data["title"]?.trim()?.takeIf { it.isNotEmpty() }
      ?: message.notification?.title?.trim()?.takeIf { it.isNotEmpty() }
    val rawBody = data["body"]?.trim()?.takeIf { it.isNotEmpty() }
      ?: message.notification?.body?.trim()?.takeIf { it.isNotEmpty() }

    val title = if (category == NotificationCategory.ANNOUNCEMENT) {
      rawTitle ?: "Nursing Library"
    } else if (contentTitle != null && (rawTitle == null || !rawTitle.contains(contentTitle, ignoreCase = true))) {
      "New ${category.shortLabel}: $contentTitle"
    } else {
      rawTitle ?: "New ${category.shortLabel} Published"
    }

    val body = if (category == NotificationCategory.ANNOUNCEMENT) {
      rawBody ?: "Important update from Nursing Library."
    } else {
      rawBody ?: if (contentTitle != null) {
        "$contentTitle is now available in Nursing Library."
      } else {
        "New ${category.label.lowercase()} update available in Nursing Library."
      }
    }

    val campaignId = data["campaignId"]?.trim()?.takeIf { it.isNotEmpty() }
    val notificationId = data["notificationId"]?.trim()?.takeIf { it.isNotEmpty() } ?: campaignId
    val contentId = data["contentId"]?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedContentTitle = contentTitle ?: title
    val universityId = data["universityId"]?.trim()?.takeIf { it.isNotEmpty() }
    val actionUrl = NotificationLinkValidator.sanitizeInput(data["actionUrl"]).takeIf { it.isNotEmpty() }
    val dedupeKey = campaignId ?: notificationId ?: message.messageId ?: "${category.key}_${title.hashCode()}"

    val deepLink = NotificationDeepLink(
      category = category,
      contentId = contentId,
      contentTitle = resolvedContentTitle,
      universityId = universityId,
      campaignId = campaignId,
      notificationId = notificationId,
      messageBody = body,
      targetUid = targetUid?.takeIf { it.isNotEmpty() },
      actionUrl = actionUrl
    )

    NotificationChannelManager.showNotification(
      context = applicationContext,
      title = title,
      body = body,
      deepLink = deepLink,
      dedupeKey = dedupeKey
    )
  }

  companion object {
    private const val TAG = "NursingFcmService"
  }
}
