package com.example.data

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Centralized Firebase Service Configuration for Nursing Library.
 * Connected to Firebase project: nursing-library-79f9f
 */
object FirebaseConfig {
  const val TAG = "NursingFirebase"

  val API_KEY: String = BuildConfig.FIREBASE_API_KEY.ifEmpty { "AIzaSyCtJvqOrus5fPwYqr5uppwqyKxcvx2bFck" }
  const val AUTH_DOMAIN = "nursing-library-79f9f.firebaseapp.com"
  const val PROJECT_ID = "nursing-library-79f9f"
  const val MESSAGING_SENDER_ID = "394426677732"
  const val APP_ID = "1:394426677732:android:0ff13196b35a2ca876eff1"
  const val WEB_APP_ID = "1:394426677732:web:0ff13196b35a2ca876eff1"
  const val IS_PDF_STORAGE_CONFIGURED = false
  const val PDF_STORAGE_STATUS_MESSAGE =
    "PDF file upload is disabled: Firebase Cloud Storage is not active on the free Spark Plan. Remove the PDF attachment to submit curriculum metadata for Admin review, or configure a free supported storage backend."

  /**
   * Public HTTPS URL for the free-tier Cloudflare Worker (`/registration-email-worker`)
   * that verifies Firebase ID Tokens and sends new-user registration Gmail notifications
   * to the configured administrator recipient (`ADMIN_EMAIL_RECIPIENT`).
   *
   * Contains NO secrets or API keys. Leave blank until the Worker is deployed via Wrangler,
   * then set to e.g. "https://nursing-library-registration-email.<subdomain>.workers.dev/notify-registration".
   */
  const val REGISTRATION_NOTIFICATION_ENDPOINT: String = ""

  fun isRegistrationNotificationConfigured(): Boolean =
    REGISTRATION_NOTIFICATION_ENDPOINT.startsWith("https://")

  /**
   * Public HTTPS URL for the free-tier Cloudflare Worker (`/push-notification-worker`)
   * that verifies Admin Firebase ID Tokens, evaluates targeting & preferences server-side,
   * writes per-user inbox records, and dispatches pushes via FCM HTTP v1 API.
   *
   * Contains ZERO secrets or service account credentials.
   */
  const val PUSH_NOTIFICATION_DISPATCH_ENDPOINT: String =
    "https://holy-dust-67cdnursing-library-push.indobond345.workers.dev/dispatch-campaign"

  fun isPushNotificationDispatchConfigured(): Boolean =
    PUSH_NOTIFICATION_DISPATCH_ENDPOINT.startsWith("https://")

  @Volatile
  private var isInitialized = false

  @Volatile
  private var hasAttemptedInit = false

  @Volatile
  private var appContextRef: Context? = null

  @androidx.annotation.VisibleForTesting
  internal var initializerOverride: ((Context, FirebaseOptions) -> Unit)? = null

  fun hasAttemptedInitialization(): Boolean = hasAttemptedInit

  internal fun getApplicationContext(): Context? = appContextRef

  fun isReady(): Boolean {
    val ctx = appContextRef ?: return isInitialized
    return isInitialized && (initializerOverride != null || hasDefaultFirebaseApp(ctx))
  }

  private fun hasDefaultFirebaseApp(context: Context): Boolean {
    return try {
      FirebaseApp.getApps(context).isNotEmpty()
    } catch (_: Exception) {
      false
    }
  }

  fun initialize(context: Context): Boolean {
    val appContext = context.applicationContext
    appContextRef = appContext
    hasAttemptedInit = true
    AppPreferences.init(appContext)
    BookDownloadManager.init(appContext)
    if (isInitialized && (initializerOverride != null || hasDefaultFirebaseApp(appContext))) {
      return true
    }
    return synchronized(this) {
      if (isInitialized && (initializerOverride != null || hasDefaultFirebaseApp(appContext))) {
        return@synchronized true
      }
      try {
        val override = initializerOverride
        if (override != null) {
          val options = buildFirebaseOptions()
          override(appContext, options)
          isInitialized = true
          true
        } else if (FirebaseApp.getApps(appContext).isEmpty()) {
          val options = buildFirebaseOptions()
          FirebaseApp.initializeApp(appContext, options)
          val ready = hasDefaultFirebaseApp(appContext)
          isInitialized = ready
          if (ready) {
            Log.i(TAG, "Firebase initialized (Spark Plan: Auth & Firestore) for project $PROJECT_ID")
          } else {
            Log.w(TAG, "Firebase initializeApp returned without registering a default app; retry enabled.")
          }
          ready
        } else {
          Log.i(TAG, "Firebase default app already initialized for project $PROJECT_ID")
          isInitialized = true
          true
        }
      } catch (e: Exception) {
        // Never mark isInitialized = true on failure so Activity startup or Retry can recover.
        isInitialized = false
        Log.w(TAG, "Firebase initialization failed (retryable): ${e.message}")
        false
      }
    }
  }

  /**
   * Retries Firebase initialization using the previously captured applicationContext if an earlier
   * cold-start attempt failed. Returns false without side effects if initialize(context) was never called.
   */
  fun ensureInitialized(): Boolean {
    val ctx = appContextRef ?: return isInitialized
    if (isInitialized && (initializerOverride != null || hasDefaultFirebaseApp(ctx))) {
      return true
    }
    return initialize(ctx)
  }

  private fun buildFirebaseOptions(): FirebaseOptions =
    FirebaseOptions.Builder()
      .setApiKey(API_KEY)
      .setApplicationId(APP_ID)
      .setProjectId(PROJECT_ID)
      .setGcmSenderId(MESSAGING_SENDER_ID)
      .build()

  @androidx.annotation.VisibleForTesting
  internal fun resetForTesting(context: Context? = null) {
    synchronized(this) {
      isInitialized = false
      hasAttemptedInit = false
      appContextRef = null
      initializerOverride = null
      if (context != null) {
        try {
          FirebaseApp.getApps(context).forEach { app ->
            try { app.delete() } catch (_: Exception) {}
          }
        } catch (_: Exception) {}
      }
    }
  }

  val auth: FirebaseAuth?
    get() = try {
      if (!isInitialized && appContextRef != null) {
        ensureInitialized()
      }
      FirebaseAuth.getInstance()
    } catch (e: Exception) {
      Log.w(TAG, "FirebaseAuth instance deferred: ${e.message}")
      null
    }

  val firestore: FirebaseFirestore?
    get() = try {
      if (!isInitialized && appContextRef != null) {
        ensureInitialized()
      }
      FirebaseFirestore.getInstance()
    } catch (e: Exception) {
      Log.w(TAG, "FirebaseFirestore instance deferred: ${e.message}")
      null
    }

  fun getRequiredFirestore(): FirebaseFirestore {
    return firestore ?: throw IllegalStateException("Cloud Firestore is not initialized or unavailable for project $PROJECT_ID.")
  }

  fun getRequiredAuth(): FirebaseAuth {
    return auth ?: throw IllegalStateException("Firebase Authentication is not initialized or unavailable for project $PROJECT_ID.")
  }
}

/**
 * Lightweight coroutine extension for Google Tasks without additional dependencies.
 */
suspend fun <T> com.google.android.gms.tasks.Task<T>.awaitResult(): T =
  kotlinx.coroutines.suspendCancellableCoroutine { cont ->
    if (isComplete) {
      val e = exception
      if (e != null) {
        if (cont.isActive) cont.resumeWith(Result.failure(e))
      } else if (isCanceled) {
        cont.cancel()
      } else {
        if (cont.isActive) cont.resumeWith(Result.success(result))
      }
      return@suspendCancellableCoroutine
    }
    addOnSuccessListener {
      if (cont.isActive) cont.resumeWith(Result.success(it))
    }
    addOnFailureListener {
      if (cont.isActive) cont.resumeWith(Result.failure(it))
    }
    addOnCanceledListener {
      cont.cancel()
    }
  }



