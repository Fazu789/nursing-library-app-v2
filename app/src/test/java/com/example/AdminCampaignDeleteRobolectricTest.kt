package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.CampaignContinuationScheduler
import com.example.data.notifications.HttpPushNotificationDispatcher
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.PushCampaignDeleteResult
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.data.notifications.PushNotificationRepository
import com.example.ui.screens.AdminNotificationManagementSection
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdminCampaignDeleteRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val adminUser = UserAccount(
    id = "admin_1",
    email = "admin@nursing.org",
    fullName = "Admin User",
    role = UserRole.ADMIN,
    course = "Admin",
    institution = "Nursing Library",
    semesterOrYear = 1,
    isActive = true
  )

  private val studentUser = UserAccount(
    id = "student_1",
    email = "student@nursing.org",
    fullName = "Student User",
    role = UserRole.STUDENT,
    course = "B.Sc.",
    institution = "Nursing Library",
    semesterOrYear = 2,
    isActive = true
  )

  private class RecordingContinuationScheduler : CampaignContinuationScheduler {
    val cancelled = mutableListOf<String>()
    override fun scheduleContinuation(campaignId: String, initialDelayMs: Long, replaceExisting: Boolean) = Unit
    override fun cancelContinuation(campaignId: String) {
      cancelled.add(campaignId)
    }
  }

  private fun makeCampaign(
    id: String,
    status: NotificationCampaignStatus,
    updatedAtMillis: Long = System.currentTimeMillis(),
    deleteDeletedCount: Int = 0,
    deleteLastError: String? = null
  ) = NotificationCampaign(
    id = id,
    eventKey = "evt_$id",
    title = "Campaign $id",
    body = "Body for $id",
    category = NotificationCategory.ANNOUNCEMENT,
    status = status,
    updatedAtMillis = updatedAtMillis,
    deleteDeletedCount = deleteDeletedCount,
    deleteLastError = deleteLastError
  )

  @Test
  fun resolveDeleteEndpointUrl_mapsDispatchEndpointToDeleteEndpoint() {
    assertEquals(
      "https://holy-dust-67cdnursing-library-push.indobond345.workers.dev/delete-campaign",
      HttpPushNotificationDispatcher.resolveDeleteEndpointUrl(
        "https://holy-dust-67cdnursing-library-push.indobond345.workers.dev/dispatch-campaign"
      )
    )
    assertEquals(
      "https://example.workers.dev/delete-campaign",
      HttpPushNotificationDispatcher.resolveDeleteEndpointUrl("https://example.workers.dev/")
    )
  }

  @Test
  fun deleteCampaignSuspend_rejectsNonAdminAndAllProcessingCampaigns() = runBlocking {
    val scheduler = RecordingContinuationScheduler()
    val deletedCalls = mutableListOf<String>()
    val dispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(campaignId: String, firebaseIdToken: String?, isRetry: Boolean) =
        PushCampaignDispatchResult.NotConfigured("unused")

      override suspend fun deleteCampaign(campaignId: String, firebaseIdToken: String?): PushCampaignDeleteResult {
        deletedCalls.add(campaignId)
        return PushCampaignDeleteResult.Deleted(campaignId, deletedInboxCount = 0)
      }
    }

    var activeUser: UserAccount = studentUser
    val repo = PushNotificationRepository(
      useCloudBackend = true,
      dispatcher = dispatcher,
      currentUserProvider = { activeUser },
      authUidProvider = { activeUser.id },
      idTokenProvider = { "valid-token" },
      continuationScheduler = scheduler
    )
    val now = 1_700_000_500_000L
    repo.applyRemoteCampaignSnapshots(
      listOf(
        makeCampaign("cmp_active_proc", NotificationCampaignStatus.PROCESSING, updatedAtMillis = now - 5_000L),
        makeCampaign("cmp_stale_proc", NotificationCampaignStatus.PROCESSING, updatedAtMillis = now - 300_000L)
      )
    )

    // Non-admin blocked
    assertTrue(repo.deleteCampaignSuspend("cmp_active_proc").isFailure)
    assertTrue(deletedCalls.isEmpty())

    // Active admin blocked on active AND stale PROCESSING
    activeUser = adminUser
    assertTrue(repo.deleteCampaignSuspend("cmp_active_proc").isFailure)
    assertTrue(repo.deleteCampaignSuspend("cmp_stale_proc").isFailure)
    assertTrue(deletedCalls.isEmpty())
    assertTrue(scheduler.cancelled.isEmpty())
  }

  @Test
  fun deleteCampaignSuspend_cancelsAutoRecoveryAndLoopsMultiBatchToCompletion() = runBlocking {
    val scheduler = RecordingContinuationScheduler()
    val responses = ArrayDeque(
      listOf(
        PushCampaignDeleteResult.InProgress("cmp_multi", deletedInboxCount = 200, batchesExecuted = 1),
        PushCampaignDeleteResult.InProgress("cmp_multi", deletedInboxCount = 400, batchesExecuted = 1),
        PushCampaignDeleteResult.Deleted("cmp_multi", deletedInboxCount = 450, batchesExecuted = 1)
      )
    )
    val dispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(campaignId: String, firebaseIdToken: String?, isRetry: Boolean) =
        PushCampaignDispatchResult.NotConfigured("unused")

      override suspend fun deleteCampaign(campaignId: String, firebaseIdToken: String?): PushCampaignDeleteResult =
        responses.removeFirst()
    }

    val repo = PushNotificationRepository(
      useCloudBackend = true,
      dispatcher = dispatcher,
      currentUserProvider = { adminUser },
      authUidProvider = { adminUser.id },
      idTokenProvider = { "valid-token" },
      continuationScheduler = scheduler
    )
    repo.enrollDurableAutoCampaign("cmp_multi")
    repo.applyRemoteCampaignSnapshots(listOf(makeCampaign("cmp_multi", NotificationCampaignStatus.PARTIAL_FAILURE)))

    val progressCounts = mutableListOf<Int>()
    val res = repo.deleteCampaignSuspend("cmp_multi") { progressCounts.add(it) }
    assertTrue(res.isSuccess)
    assertEquals(450, res.getOrThrow().deletedInboxCount)
    assertEquals(listOf(200, 400, 450), progressCounts)
    assertTrue(scheduler.cancelled.contains("cmp_multi"))
    assertFalse(repo.isDurableAutoEnrolled("cmp_multi"))
    assertTrue(repo.campaigns.value.none { it.id == "cmp_multi" })
  }

  @Test
  fun deleteCampaignSuspend_partialFailureKeepsDeletingStateAndPreventsAutoRecoveryOrRetry() = runBlocking {
    val scheduler = RecordingContinuationScheduler()
    val dispatcher = object : PushNotificationDispatcher {
      override suspend fun dispatchCampaign(campaignId: String, firebaseIdToken: String?, isRetry: Boolean) =
        PushCampaignDispatchResult.NotConfigured("unused")

      override suspend fun deleteCampaign(campaignId: String, firebaseIdToken: String?): PushCampaignDeleteResult {
        return PushCampaignDeleteResult.Failed(
          errorMessage = "Transient Firestore error",
          retryable = true,
          httpStatusCode = 503,
          deletedInboxCount = 120,
          inDeletingState = true
        )
      }
    }

    val repo = PushNotificationRepository(
      useCloudBackend = true,
      dispatcher = dispatcher,
      currentUserProvider = { adminUser },
      authUidProvider = { adminUser.id },
      idTokenProvider = { "valid-token" },
      continuationScheduler = scheduler
    )
    repo.enrollDurableAutoCampaign("cmp_partial_del")
    repo.applyRemoteCampaignSnapshots(listOf(makeCampaign("cmp_partial_del", NotificationCampaignStatus.ACCEPTED_BY_FCM)))

    val res = repo.deleteCampaignSuspend("cmp_partial_del")
    assertTrue(res.isFailure)
    val updated = repo.campaigns.value.single { it.id == "cmp_partial_del" }
    assertEquals(NotificationCampaignStatus.DELETING, updated.status)
    assertEquals(120, updated.deleteDeletedCount)
    assertTrue(repo.retryCampaignSuspend("cmp_partial_del").isFailure)
    assertTrue(repo.findAutoRecoverableEnrolledCampaignIds(listOf(updated)).isEmpty())
  }

  @Test
  fun adminNotificationUi_disablesProcessingDeleteAndRequiresConfirmationDialog() {
    val now = 1_700_000_500_000L
    val deletedIds = mutableListOf<String>()
    val campaigns = listOf(
      makeCampaign("cmp_q", NotificationCampaignStatus.QUEUED, updatedAtMillis = now),
      makeCampaign("cmp_proc_stale", NotificationCampaignStatus.PROCESSING, updatedAtMillis = now - 300_000L)
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = campaigns,
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
          onRetryCampaign = { Result.failure(UnsupportedOperationException()) },
          onFeedback = { _, _ -> },
          nowMillisProvider = { now },
          onDeleteCampaign = { id, _ ->
            deletedIds.add(id)
            Result.success(PushCampaignDeleteResult.Deleted(id, deletedInboxCount = 0))
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_notif_list").performScrollToKey("cmp_proc_stale")
    composeTestRule.onNodeWithTag("admin_notif_delete_cmp_proc_stale").performScrollTo().assertIsNotEnabled()

    composeTestRule.onNodeWithTag("admin_notif_list").performScrollToKey("cmp_q")
    composeTestRule.onNodeWithTag("admin_notif_delete_cmp_q").performScrollTo().assertIsEnabled().performClick()
    composeTestRule.onNodeWithTag("admin_notif_delete_dialog").assertIsDisplayed()

    // Cancel keeps campaign untouched
    composeTestRule.onNodeWithTag("admin_notif_cancel_delete_btn").performClick()
    assertTrue(deletedIds.isEmpty())

    // Confirm triggers deletion
    composeTestRule.onNodeWithTag("admin_notif_list").performScrollToKey("cmp_q")
    composeTestRule.onNodeWithTag("admin_notif_delete_cmp_q").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("admin_notif_confirm_delete_btn").performClick()
    composeTestRule.waitUntil(3_000) { deletedIds.contains("cmp_q") }
    assertEquals(listOf("cmp_q"), deletedIds)
  }

  @Test
  fun adminNotificationUi_showsResumeDeleteAndProgressDetailsForDeletingCampaign() {
    val now = 1_700_000_500_000L
    val campaigns = listOf(
      makeCampaign(
        id = "cmp_del_paused",
        status = NotificationCampaignStatus.DELETING,
        updatedAtMillis = now,
        deleteDeletedCount = 120,
        deleteLastError = "Missing index"
      )
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = campaigns,
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
          onRetryCampaign = { Result.failure(UnsupportedOperationException()) },
          onFeedback = { _, _ -> },
          nowMillisProvider = { now },
          onDeleteCampaign = { id, _ ->
            Result.success(PushCampaignDeleteResult.Deleted(id, deletedInboxCount = 120))
          }
        )
      }
    }

    composeTestRule.onNodeWithTag("admin_notif_list").performScrollToKey("cmp_del_paused")
    composeTestRule.onNodeWithText("Resume Delete").assertIsDisplayed()
    composeTestRule.onNodeWithText("Delete Detail: Missing index").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_notif_delete_cmp_del_paused").performScrollTo().assertIsEnabled()
  }
}
