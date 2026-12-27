package com.example

import android.app.Application
import com.example.data.BookDownloadManager
import com.example.data.NursingRepository
import com.example.data.ReadingProgressSyncController
import com.example.data.model.Book
import com.example.data.notifications.FcmTokenManager
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushNotificationRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirestoreWriteQuotaReductionRobolectricTest {

  private lateinit var app: Application

  private val sampleBook = Book(
    id = "b_quota_1",
    title = "Medical Surgical Nursing",
    author = "Brunner & Suddarth",
    edition = "15th",
    categoryId = "cat_msn",
    categoryName = "Medical-Surgical",
    publisher = "Wolters Kluwer",
    year = "2024",
    pages = 120,
    isbn = "978-0-00-000000-1",
    description = "Test textbook for write quota reduction."
  )

  private class FakeTokenBackend : FcmTokenManager.TokenFirestoreBackend {
    val setCount = AtomicInteger(0)
    val deleteCount = AtomicInteger(0)
    val deletedTokenIds = mutableListOf<String>()
    val writtenTokenIds = mutableListOf<String>()
    val writtenVersions = mutableListOf<String>()

    override suspend fun setToken(uid: String, tokenId: String, payload: Map<String, Any>) {
      setCount.incrementAndGet()
      writtenTokenIds.add(tokenId)
      writtenVersions.add(payload["appVersionName"] as? String ?: "")
    }

    override suspend fun deleteToken(uid: String, tokenId: String) {
      deleteCount.incrementAndGet()
      deletedTokenIds.add(tokenId)
    }
  }

  @Before
  fun setUp() {
    app = RuntimeEnvironment.getApplication()
    BookDownloadManager.init(app)
    FcmTokenManager.init(app)
    FcmTokenManager.clearCachedBinding()
    FcmTokenManager.tokenBackendOverride = null
    FcmTokenManager.authUidProviderOverride = null
    FcmTokenManager.appVersionProvider = { "1.3" }
  }

  @After
  fun tearDown() {
    FcmTokenManager.clearCachedBinding()
    FcmTokenManager.tokenBackendOverride = null
    FcmTokenManager.authUidProviderOverride = null
    FcmTokenManager.appVersionProvider = { BuildConfig.VERSION_NAME.take(40) }
  }

  @Test
  fun readingProgress_scrollingWithinSinglePage_producesZeroWrites() {
    val controller = ReadingProgressSyncController()
    var writes = 0

    controller.onInitialPageLoaded(page = 1)
    // Simulate hundreds of scroll frames on page 1 over 2 minutes
    var t = 0L
    repeat(120) {
      controller.onPageObserved(page = 1, nowMs = t)
      if (controller.tryCommitScheduled(t) != null) writes++
      t += 1_000L
    }
    if (controller.flushOnExitOrBackground(currentPage = 1, nowMs = t) != null) writes++

    assertEquals("Scrolling within one page must never write to Firestore", 0, writes)
  }

  @Test
  fun readingProgress_requiresTenSecondStayAndRespectsSixtySecondThrottle() {
    val controller = ReadingProgressSyncController()
    val writtenPages = mutableListOf<Int>()

    controller.onInitialPageLoaded(page = 1)

    // Move to page 2 at t = 1s and scroll within page 2 at t = 5s (must NOT reset 10s timer)
    assertTrue(controller.onPageObserved(page = 2, nowMs = 1_000L))
    controller.onPageObserved(page = 2, nowMs = 5_000L)
    assertEquals(6_000L, controller.delayUntilNextEligibleWriteMs(nowMs = 5_000L))
    assertNull(controller.tryCommitScheduled(nowMs = 10_999L))

    // Reaches 10s at t = 11s -> 1 write
    val firstCommit = controller.tryCommitScheduled(nowMs = 11_000L)
    assertEquals(2, firstCommit)
    writtenPages.add(firstCommit!!)

    // Rapidly browse pages 3, 4, 5 within the next 60s window -> 0 additional writes during reading
    controller.onPageObserved(page = 3, nowMs = 20_000L)
    assertNull(controller.tryCommitScheduled(nowMs = 35_000L))
    controller.onPageObserved(page = 4, nowMs = 40_000L)
    assertNull(controller.tryCommitScheduled(nowMs = 55_000L))
    controller.onPageObserved(page = 5, nowMs = 60_000L)
    assertNull(controller.tryCommitScheduled(nowMs = 70_999L))

    // At t = 71s (60s after previous write AND 11s on page 5) -> 1 write
    val secondCommit = controller.tryCommitScheduled(nowMs = 71_000L)
    assertEquals(5, secondCommit)
    writtenPages.add(secondCommit!!)

    assertEquals(listOf(2, 5), writtenPages)
  }

  @Test
  fun readingProgress_flushOnBackgroundOrClose_writesChangedPageOnlyOnce() {
    val controller = ReadingProgressSyncController()
    controller.onInitialPageLoaded(page = 1)

    // User jumps to page 4 and backgrounds after 2s -> flush immediately
    controller.onPageObserved(page = 4, nowMs = 1_000L)
    assertEquals(4, controller.flushOnExitOrBackground(currentPage = 4, nowMs = 3_000L))
    // Subsequent onDispose on the same page 4 -> 0 extra writes
    assertNull(controller.flushOnExitOrBackground(currentPage = 4, nowMs = 4_000L))

    // Returning to already-synced page 4 after visiting page 5 briefly -> cancels pending write
    controller.onPageObserved(page = 5, nowMs = 10_000L)
    controller.onPageObserved(page = 4, nowMs = 12_000L)
    assertNull(controller.delayUntilNextEligibleWriteMs(nowMs = 12_000L))
    assertNull(controller.flushOnExitOrBackground(currentPage = 4, nowMs = 15_000L))
  }

  @Test
  fun fcmTokenManager_appRestartWithSameTokenAndVersion_producesZeroWrites() = runBlocking {
    val backend = FakeTokenBackend()
    val token = "fcm_token_stable_1234567890_abcdef"
    FcmTokenManager.tokenBackendOverride = backend
    FcmTokenManager.authUidProviderOverride = { "uid_student_1" }
    FcmTokenManager.appVersionProvider = { "1.3" }

    val first = FcmTokenManager.syncCurrentDeviceTokenForUser("uid_student_1", explicitToken = token)
    assertTrue(first.isSuccess)
    assertEquals(1, backend.setCount.get())

    // Simulate app process restart: re-init SharedPreferences cache
    FcmTokenManager.init(app)
    val restart = FcmTokenManager.syncCurrentDeviceTokenForUser("uid_student_1", explicitToken = token)
    assertTrue(restart.isSuccess)
    assertEquals("App restart with unchanged uid/token/version must do 0 writes", 1, backend.setCount.get())
    assertEquals(0, backend.deleteCount.get())
  }

  @Test
  fun fcmTokenManager_versionChangeRotationAndLogout_writeWhenExpected() = runBlocking {
    val backend = FakeTokenBackend()
    val tokenV1 = "fcm_token_first_1234567890_abcdef"
    val tokenV2 = "fcm_token_rotated_9876543210_ghijkl"
    FcmTokenManager.tokenBackendOverride = backend
    FcmTokenManager.authUidProviderOverride = { "uid_student_1" }
    FcmTokenManager.appVersionProvider = { "1.3" }

    // Initial register
    assertTrue(FcmTokenManager.syncCurrentDeviceTokenForUser("uid_student_1", explicitToken = tokenV1).isSuccess)
    assertEquals(1, backend.setCount.get())

    // App version upgraded -> writes once
    FcmTokenManager.appVersionProvider = { "1.4" }
    assertTrue(FcmTokenManager.syncCurrentDeviceTokenForUser("uid_student_1", explicitToken = tokenV1).isSuccess)
    assertEquals(2, backend.setCount.get())
    assertEquals("1.4", backend.writtenVersions.last())

    // onNewToken rotation -> deletes superseded token and writes new token
    assertTrue(FcmTokenManager.syncCurrentDeviceTokenForUser("uid_student_1", explicitToken = tokenV2).isSuccess)
    assertEquals(1, backend.deleteCount.get())
    assertEquals(FcmTokenManager.computeTokenId(tokenV1), backend.deletedTokenIds.single())
    assertEquals(3, backend.setCount.get())

    // Logout clears cache -> next login with same token writes again
    assertTrue(FcmTokenManager.unbindDeviceTokenForUser("uid_student_1"))
    assertEquals(2, backend.deleteCount.get())
    assertNull(FcmTokenManager.getCachedToken())
    assertNull(FcmTokenManager.getLastBoundUid())
    assertNull(FcmTokenManager.getLastAppVersion())

    assertTrue(FcmTokenManager.syncCurrentDeviceTokenForUser("uid_student_1", explicitToken = tokenV2).isSuccess)
    assertEquals(4, backend.setCount.get())
  }

  @Test
  fun syncUserProfileAndReadingProgress_deduplicatesUnchangedPayloadsAndRespectsLocalOnlyFlag() {
    val writeCount = AtomicInteger(0)
    var failNextWrite = false
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(TestFixtures.testStudent),
      initialBooks = listOf(sampleBook)
    )
    repo.userProfileWriteBackendForTesting = { _, _ ->
      if (failNextWrite) {
        failNextWrite = false
        throw RuntimeException("Simulated transient quota error")
      }
      writeCount.incrementAndGet()
    }

    val login = repo.login(TestFixtures.testStudent.email, "password")
    assertTrue(login.isSuccess)

    // Local-only update -> 0 Firestore writes, but updates local last-read page
    repo.updateReadingProgress(sampleBook.id, page = 3, total = sampleBook.pages, syncToCloud = false)
    assertEquals(0, writeCount.get())
    assertEquals(3, BookDownloadManager.getLastReadPage(sampleBook.id))

    // First cloud sync of page 3 -> 1 write
    repo.updateReadingProgress(sampleBook.id, page = 3, total = sampleBook.pages, syncToCloud = true)
    assertEquals(1, writeCount.get())

    // Repeating same page 3 -> 0 additional writes
    repo.updateReadingProgress(sampleBook.id, page = 3, total = sampleBook.pages, syncToCloud = true)
    assertEquals(1, writeCount.get())

    // Calling syncUserProfileToFirestore directly with unchanged account -> 0 additional writes
    val current = repo.currentUser.value
    assertNotNull(current)
    repo.syncUserProfileToFirestore(current!!)
    assertEquals(1, writeCount.get())

    // Changing page to 4 when write fails -> cache rolls back so retry succeeds
    failNextWrite = true
    repo.updateReadingProgress(sampleBook.id, page = 4, total = sampleBook.pages, syncToCloud = true)
    assertEquals(1, writeCount.get())

    repo.updateReadingProgress(sampleBook.id, page = 4, total = sampleBook.pages, syncToCloud = true)
    assertEquals(2, writeCount.get())
  }

  @Test
  fun pushNotificationAutoRecovery_afterAppRestart_neverRetriesOldCampaigns() {
    val freshRepo = PushNotificationRepository(
      useCloudBackend = false,
      currentUserProvider = { null }
    )
    val now = 1_000_000_000L
    val staleCampaign = NotificationCampaign(
      id = "cmp_old_restart",
      eventKey = "evt_old_restart",
      title = "Old Announcement",
      body = "Should never auto-retry after restart",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      status = NotificationCampaignStatus.PROCESSING,
      isAutomatic = true,
      hasMoreRecipients = true,
      updatedAtMillis = now - 600_000L
    )

    val recoverable = freshRepo.findAutoRecoverableEnrolledCampaignIds(
      campaigns = listOf(staleCampaign),
      nowMillis = now
    )
    assertTrue("Fresh repository after restart must not auto-recover historical campaigns", recoverable.isEmpty())
  }
}
