package com.example.data.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import java.util.Collections

/**
 * Manages Android NotificationChannels (API 26+), Android 13+ permission checks,
 * duplicate event suppression, and posting tap-to-open deep-link notifications.
 */
object NotificationChannelManager {
  private const val MAX_RECENT_IDS = 150
  private val recentDisplayedIds: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

  fun ensureChannelsCreated(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    NotificationCategory.values().forEach { category ->
      // Clean up deprecated v1 channels that were created with IMPORTANCE_DEFAULT so upgraded
      // devices do not retain stale duplicate channels alongside the v2 high-importance channels.
      category.legacyChannelId?.let { legacyId ->
        if (manager.getNotificationChannel(legacyId) != null) {
          manager.deleteNotificationChannel(legacyId)
        }
      }
      // Only create the channel if it does not exist yet so user-controlled channel settings
      // (muting, sound, or importance overrides in Android OS settings) are always respected.
      if (manager.getNotificationChannel(category.channelId) == null) {
        val channel = NotificationChannel(
          category.channelId,
          category.channelName,
          NotificationManager.IMPORTANCE_HIGH
        ).apply {
          description = category.channelDescription
          enableVibration(true)
          enableLights(true)
          setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
      }
    }
  }

  fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS
      ) == PackageManager.PERMISSION_GRANTED
    } else {
      NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
  }

  fun requiresRuntimePermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

  /**
   * Checks whether [dedupeKey] has already been displayed in this process session.
   * Returns true if this is a brand-new notification that should be displayed.
   */
  fun recordAndCheckShouldDisplay(dedupeKey: String): Boolean {
    val normalized = dedupeKey.trim()
    if (normalized.isEmpty()) return true
    synchronized(recentDisplayedIds) {
      if (recentDisplayedIds.contains(normalized)) return false
      if (recentDisplayedIds.size >= MAX_RECENT_IDS) {
        val iterator = recentDisplayedIds.iterator()
        if (iterator.hasNext()) {
          iterator.next()
          iterator.remove()
        }
      }
      recentDisplayedIds.add(normalized)
      return true
    }
  }

  fun clearDedupeCache() {
    synchronized(recentDisplayedIds) {
      recentDisplayedIds.clear()
    }
  }

  /**
   * Displays an Android system notification with deep-link extras targeting [MainActivity].
   * Returns true if posted, false if suppressed as duplicate or permission is missing.
   */
  fun showNotification(
    context: Context,
    title: String,
    body: String,
    deepLink: NotificationDeepLink,
    dedupeKey: String = deepLink.campaignId ?: deepLink.notificationId ?: "${deepLink.category.key}_${title.hashCode()}"
  ): Boolean {
    ensureChannelsCreated(context)
    if (!hasNotificationPermission(context)) {
      return false
    }
    if (!recordAndCheckShouldDisplay(dedupeKey)) {
      return false
    }

    val intent = Intent(context, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      NotificationDeepLink.writeToIntent(this, deepLink)
    }

    val requestCode = dedupeKey.hashCode()
    val pendingIntentFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    val pendingIntent = PendingIntent.getActivity(context, requestCode, intent, pendingIntentFlags)

    val displayTitle = title.trim().ifBlank {
      deepLink.contentTitle?.trim()?.takeIf { it.isNotEmpty() } ?: "Nursing Library"
    }
    val displayBody = body.trim().ifBlank {
      deepLink.contentTitle?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { "$it is now available in Nursing Library." }
        ?: "New curriculum update available."
    }

    val notification = NotificationCompat.Builder(context, deepLink.category.channelId)
      .setSmallIcon(R.drawable.nursing_symbol)
      .setContentTitle(displayTitle)
      .setContentText(displayBody)
      .setStyle(
        NotificationCompat.BigTextStyle()
          .setBigContentTitle(displayTitle)
          .bigText(displayBody)
      )
      .setAutoCancel(true)
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setDefaults(NotificationCompat.DEFAULT_ALL)
      .setContentIntent(pendingIntent)
      .build()

    return try {
      NotificationManagerCompat.from(context).notify(requestCode, notification)
      true
    } catch (_: SecurityException) {
      false
    } catch (_: Exception) {
      false
    }
  }

  /** Cancels all displayed notifications on logout/account switch so previous user alerts never linger. */
  fun cancelAllNotifications(context: Context?) {
    if (context == null) return
    try {
      NotificationManagerCompat.from(context).cancelAll()
    } catch (_: Exception) {
    }
    clearDedupeCache()
  }
}
