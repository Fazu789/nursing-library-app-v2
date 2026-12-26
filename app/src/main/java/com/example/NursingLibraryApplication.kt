package com.example

import android.app.Application
import android.os.Build
import com.example.data.AppPreferences
import com.example.data.BookDownloadManager
import com.example.data.FirebaseConfig
import com.example.data.notifications.FcmTokenManager
import com.example.data.notifications.NotificationChannelManager

/**
 * Application entry point for Nursing Library Hub.
 *
 * Ensures [AppPreferences], [BookDownloadManager], [FcmTokenManager], [NotificationChannelManager],
 * and [FirebaseConfig] (FirebaseApp/Auth/Firestore) are initialized with [applicationContext]
 * at process birth — before any Activity or ViewModel runs — across cold launches, force-stops,
 * device reboots, and APK updates.
 */
class NursingLibraryApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    AppPreferences.init(applicationContext)
    BookDownloadManager.init(applicationContext)
    FcmTokenManager.init(applicationContext)
    NotificationChannelManager.ensureChannelsCreated(applicationContext)
    // Under Robolectric JVM tests, individual tests explicitly control FirebaseConfig initialization
    // so local-only tests keep deterministic offline repository defaults.
    if (!isRobolectricRuntime()) {
      FirebaseConfig.initialize(applicationContext)
    }
  }

  private fun isRobolectricRuntime(): Boolean {
    return Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
  }
}
