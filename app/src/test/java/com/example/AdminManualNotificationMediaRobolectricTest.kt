package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.NoOpCampaignContinuationScheduler
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationLinkOpener
import com.example.data.notifications.NotificationLinkValidator
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.data.notifications.PushNotificationRepository
import com.example.ui.screens.AdminNotificationManagementSection
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdminManualNotificationMediaRobolectricTest {

  @get:Rule
  val composeRule = createComposeRule()

  private fun adminUser(
    id: String = "admin_uid_1",
    isActive: Boolean = true,
    role: UserRole = UserRole.ADMIN
  ) = UserAccount(
    id = id,
    email = "admin@example.edu",
    fullName = "Admin Nursing",
    role = role,
    course = "M.Sc. Nursing",
    institution = "Nursing Library",
    semesterOrYear = 1,
    isActive = isActive
  )

  private class FakeCampaignBackend : PushNotificationRepository.FirestoreCampaignBackend {
    val createdPayloads = mutableListOf<Pair<String, Map<String, Any?>>>()
    private val storedCampaigns = mutableMapOf<String, NotificationCampaign>()

    override suspend fun getServerCampaign(campaignId: String): NotificationCampaign? =
      storedCampaigns[campaignId]

    override suspend fun listServerCampaigns(limit: Long): List<NotificationCampaign> =
      storedCampaigns.values.toList()

    override suspend fun setCampaign(campaignId: String, payload: Map<String, Any?>) {
      createdPayloads.add(campaignId to payload)
      storedCampaigns[campaignId] = NotificationCampaign(
        id = campaignId,
        eventKey = (payload["eventKey"] as? String).orEmpty(),
        title = (payload["title"] as? String).orEmpty(),
        body = (payload["body"] as? String).orEmpty(),
        category = com.example.data.notifications.NotificationCategory.fromKey(payload["category"] as? String),
        targetMode = com.example.data.notifications.NotificationTargetMode.fromKey(payload["targetMode"] as? String),
        audienceType = com.example.data.notifications.NotificationAudienceType.fromKey(payload["audienceType"] as? String),
        targetSemesters = (payload["targetSemesters"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }.orEmpty(),
        contentId = payload["contentId"] as? String,
        contentTitle = payload["contentTitle"] as? String,
        universityId = payload["universityId"] as? String,
        actionUrl = payload["actionUrl"] as? String,
        isAutomatic = payload["isAutomatic"] as? Boolean ?: false,
        createdByUid = (payload["createdByUid"] as? String).orEmpty(),
        createdByName = (payload["createdByName"] as? String).orEmpty(),
        status = NotificationCampaignStatus.fromKey(payload["status"] as? String)
      )
    }

    override suspend fun updateCampaignStatus(campaignId: String, updates: Map<String, Any>) {}

    override suspend fun refreshAuthToken(): Boolean = false
  }

  private fun successDispatcher() = object : PushNotificationDispatcher {
    override suspend fun dispatchCampaign(
      campaignId: String,
      firebaseIdToken: String?,
      isRetry: Boolean
    ): PushCampaignDispatchResult {
      return PushCampaignDispatchResult.Processed(
        status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
        targetUserCount = 12,
        inboxWrittenCount = 12,
        fcmAcceptedCount = 12,
        fcmFailedCount = 0,
        invalidTokensCleanedCount = 0,
        hasMore = false,
        batchCount = 1,
        deliveryOutcome = "ACCEPTED_BY_FCM"
      )
    }
  }

  private fun createRepo(
    user: UserAccount? = adminUser(),
    backend: FakeCampaignBackend
  ): PushNotificationRepository {
    return PushNotificationRepository(
      useCloudBackend = false,
      dispatcher = successDispatcher(),
      currentUserProvider = { user },
      authUidProvider = { user?.id },
      continuationScheduler = NoOpCampaignContinuationScheduler,
      idTokenProvider = { "fake_token" }
    ).also {
      it.campaignBackendOverride = backend
    }
  }

  @Test
  fun urlValidator_acceptsBlankAndValidHttps_rejectsUnsafeAndMalformed() {
    assertNull(NotificationLinkValidator.validateOptionalHttpsUrl(null).getOrThrow())
    assertNull(NotificationLinkValidator.validateOptionalHttpsUrl("").getOrThrow())
    assertNull(NotificationLinkValidator.validateOptionalHttpsUrl("   ").getOrThrow())
    assertNull(NotificationLinkValidator.validateOptionalHttpsUrl("\u200B\u00A0\n\uFEFF").getOrThrow())

    val valid = "https://nursing.example.edu/notices/sem-4?ref=push#top"
    assertEquals(valid, NotificationLinkValidator.validateOptionalHttpsUrl(valid).getOrThrow())

    // Physical-device regression: share.google link with share-sheet invisible chars / NBSP / line breaks
    val shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk"
    val dirtyVariants = listOf(
      shareUrl,
      "  $shareUrl  ",
      "$shareUrl\n",
      "$shareUrl\r\n",
      "\u200B $shareUrl",
      "$shareUrl \u200B",
      "\uFEFF\n$shareUrl\r\n\u200B",
      "\u00A0$shareUrl\u202F",
      "\u2060https://share.google/1AW6\u200BWdRlF5Y6yPxqk\u200F",
      "\u034Fhttps://share.google/1AW6\u180EWdRlF5Y6yPxqk\uFE0F",
      "\u2800$shareUrl\u3164",
      "\u0085$shareUrl\u2028",
      "Https://share.google/1AW6WdRlF5Y6yPxqk",
      "HTTPS://share.google/1AW6WdRlF5Y6yPxqk"
    )
    dirtyVariants.forEach { variant ->
      assertEquals(
        "Expected share.google variant to validate cleanly: ${variant.map { "U+%04X".format(it.code) }}",
        shareUrl,
        NotificationLinkValidator.validateOptionalHttpsUrl(variant, "Link URL").getOrThrow()
      )
    }

    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("http://example.com").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("http://share.google/1AW6WdRlF5Y6yPxqk").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("javascript:alert(1)").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("https://user:pass@share.google/1AW6WdRlF5Y6yPxqk").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("https://example.com/has space").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("https://share.google/1AW6 WdRlF5Y6yPxqk").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("https://share.google/1AW6\u00A0WdRlF5Y6yPxqk").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("https://a.com\nhttps://b.com").isFailure)
    val unicodeBreakErr = NotificationLinkValidator.validateOptionalHttpsUrl("https://a.com\u2028https://b.com", "Link URL")
    assertTrue(unicodeBreakErr.isFailure)
    assertTrue(unicodeBreakErr.exceptionOrNull()?.message.orEmpty().contains("line breaks", ignoreCase = true))
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("https://localhost/notice").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("https://..example.com/bad").isFailure)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl("not-a-url").isFailure)

    val tooLong = "https://example.com/" + "a".repeat(NotificationLinkValidator.MAX_URL_LENGTH)
    assertTrue(NotificationLinkValidator.validateOptionalHttpsUrl(tooLong).isFailure)
  }

  @Test
  fun adminNotificationUi_acceptsPastedShareGoogleUrlWithInvisibleCharsAndLineBreaks() {
    var capturedUrl: String? = null
    val savedCampaign = NotificationCampaign(
      id = "camp_share_1",
      eventKey = "camp_share_1",
      title = "Share Link Notice",
      body = "Tap to open resource.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = "https://share.google/1AW6WdRlF5Y6yPxqk",
      status = NotificationCampaignStatus.ACCEPTED_BY_FCM
    )

    composeRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = emptyList(),
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.success(savedCampaign) },
          onSendManualCampaignWithUrl = { _, _, _, _, _, _, actionUrl ->
            capturedUrl = actionUrl
            Result.success(savedCampaign.copy(actionUrl = actionUrl))
          },
          onRetryCampaign = { Result.success(savedCampaign) },
          onFeedback = { _, _ -> }
        )
      }
    }

    composeRule.onNodeWithTag("admin_notif_title_input").performScrollTo().performTextInput("Share Link Notice")
    composeRule.onNodeWithTag("admin_notif_body_input").performScrollTo().performTextInput("Tap to open resource.")
    composeRule.onNodeWithTag("admin_notif_url_input")
      .performScrollTo()
      .performTextInput("\u200B https://share.google/1AW6WdRlF5Y6yPxqk\r\n\uFEFF\u00A0")
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).assertDoesNotExist()
    composeRule.onNodeWithTag("admin_notif_preview_btn").performScrollTo().performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("admin_notif_preview_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_confirm_send_btn").performScrollTo().performClick()
    composeRule.waitForIdle()

    assertEquals("https://share.google/1AW6WdRlF5Y6yPxqk", capturedUrl)
  }

  @Test
  fun createManualCampaign_supportsTextOnlyAndTextPlusUrl_neverWritesImageUrl() = runBlocking {
    val backend = FakeCampaignBackend()
    val repo = createRepo(backend = backend)
    val expectedUrl = "https://nursing.example.edu/schedule"

    // 1. Text only -> actionUrl & imageUrl keys omitted for backward compatibility
    val textOnly = repo.createManualCampaignSuspend(
      title = "Text Only",
      body = "Basic notice",
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList()
    ).getOrThrow()
    assertNull(textOnly.actionUrl)
    assertFalse(backend.createdPayloads[0].second.containsKey("actionUrl"))
    assertFalse(backend.createdPayloads[0].second.containsKey("imageUrl"))

    // 2. Text + URL (All users / Students only)
    val withUrl = repo.createManualCampaignSuspend(
      title = "With Link",
      body = "Open schedule",
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.STUDENTS_ONLY,
      targetSemesters = emptyList(),
      actionUrl = "  $expectedUrl  "
    ).getOrThrow()
    assertEquals(expectedUrl, withUrl.actionUrl)
    assertEquals(expectedUrl, backend.createdPayloads[1].second["actionUrl"])
    assertFalse(backend.createdPayloads[1].second.containsKey("imageUrl"))

    // 3. Text + URL with semester-wise targeting preserved
    val semTargeted = repo.createManualCampaignSuspend(
      title = "Sem Exam Notice",
      body = "Check updated schedule",
      targetMode = NotificationTargetMode.SEMESTER_WISE,
      audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS,
      targetSemesters = listOf(6, 2, 4),
      actionUrl = expectedUrl
    ).getOrThrow()
    assertEquals(expectedUrl, semTargeted.actionUrl)
    assertEquals(listOf(2, 4, 6), semTargeted.targetSemesters)
    assertEquals(expectedUrl, backend.createdPayloads[2].second["actionUrl"])
    assertEquals(listOf(2, 4, 6), backend.createdPayloads[2].second["targetSemesters"])
    assertFalse(backend.createdPayloads[2].second.containsKey("imageUrl"))
  }

  @Test
  fun createManualCampaign_invalidUrlOrNonAdminFailsWithoutFirestoreWrite() = runBlocking {
    val backend = FakeCampaignBackend()
    val repo = createRepo(backend = backend)

    val invalidUrlRes = repo.createManualCampaignSuspend(
      title = "Bad URL",
      body = "Must reject http",
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList(),
      actionUrl = "http://insecure.example.com"
    )
    assertTrue(invalidUrlRes.isFailure)
    assertEquals(0, backend.createdPayloads.size)

    val studentRepo = createRepo(
      user = adminUser(role = UserRole.STUDENT),
      backend = backend
    )
    val nonAdminRes = studentRepo.createManualCampaignSuspend(
      title = "Student Attempt",
      body = "Blocked",
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
      targetSemesters = emptyList(),
      actionUrl = "https://nursing.example.edu/notice"
    )
    assertTrue(nonAdminRes.isFailure)
    assertEquals(0, backend.createdPayloads.size)
  }

  @Test
  fun adminNotificationUi_validatesUrl_previewsAndSendsUrl_preservesInputsOnError_noImageControls() {
    var capturedUrl: String? = "UNSET"
    var shouldFail = true
    val calls = AtomicInteger(0)

    composeRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = emptyList(),
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ ->
            error("Legacy callback should not be used when onSendManualCampaignWithUrl is provided")
          },
          onSendManualCampaignWithUrl = { title, _, _, _, _, _, actionUrl ->
            calls.incrementAndGet()
            capturedUrl = actionUrl
            if (shouldFail) {
              Result.failure(IllegalStateException("Network failure while saving campaign."))
            } else {
              Result.success(
                NotificationCampaign(
                  id = "camp_ok",
                  eventKey = "camp_ok",
                  title = title,
                  body = "Notice body",
                  category = NotificationCategory.ANNOUNCEMENT,
                  actionUrl = actionUrl,
                  status = NotificationCampaignStatus.ACCEPTED_BY_FCM
                )
              )
            }
          },
          onRetryCampaign = { Result.failure(IllegalStateException("unused")) },
          onFeedback = { _, _ -> }
        )
      }
    }

    // Confirm image picker controls are completely gone
    composeRule.onNodeWithTag("admin_notif_add_image_btn").assertDoesNotExist()
    composeRule.onNodeWithTag("admin_notif_image_preview_card").assertDoesNotExist()

    composeRule.onNodeWithTag("admin_notif_title_input").performScrollTo().performTextInput("Exam Update")
    composeRule.onNodeWithTag("admin_notif_body_input").performScrollTo().performTextInput("Check revised schedule.")
    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo().performTextInput("http://bad-link.example")

    composeRule.onNodeWithTag("admin_notif_preview_btn").performScrollTo().performClick()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_preview_dialog").assertDoesNotExist()

    // Clear and enter valid HTTPS URL
    composeRule.onNodeWithTag("admin_notif_clear_url_btn").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo().performTextInput("https://nursing.example.edu/exams")
    composeRule.waitForIdle()

    // First send fails -> form inputs preserved
    composeRule.onNodeWithTag("admin_notif_preview_btn").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_preview_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_preview_url", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_preview_image").assertDoesNotExist()
    composeRule.onNodeWithTag("admin_notif_confirm_send_btn").performScrollTo().performClick()
    composeRule.waitForIdle()

    assertEquals(1, calls.get())
    assertEquals("https://nursing.example.edu/exams", capturedUrl)
    composeRule.onNodeWithTag("admin_notif_form_error").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_title_input").performScrollTo().assertTextContains("Exam Update")

    // Second send succeeds -> fields cleared
    shouldFail = false
    composeRule.onNodeWithTag("admin_notif_preview_btn").performScrollTo().performClick()
    composeRule.onNodeWithTag("admin_notif_confirm_send_btn").performScrollTo().performClick()
    composeRule.waitForIdle()

    assertEquals(2, calls.get())
    composeRule.onNodeWithTag("admin_notif_title_input").performScrollTo().assertTextContains("")
  }

  @Test
  fun adminNotificationUi_campaignHistoryShowsUrlOnlyWhenPresentAndNeverImages() {
    val textCampaign = NotificationCampaign(
      id = "camp_text",
      eventKey = "camp_text",
      title = "Text Campaign",
      body = "Plain message",
      category = NotificationCategory.ANNOUNCEMENT,
      status = NotificationCampaignStatus.ACCEPTED_BY_FCM
    )
    val urlCampaign = NotificationCampaign(
      id = "camp_url",
      eventKey = "camp_url",
      title = "Link Campaign",
      body = "Message with HTTPS link",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = "https://nursing.example.edu/portal",
      status = NotificationCampaignStatus.ACCEPTED_BY_FCM
    )

    composeRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = listOf(urlCampaign, textCampaign),
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.success(textCampaign) },
          onRetryCampaign = { Result.success(textCampaign) },
          onFeedback = { _, _ -> }
        )
      }
    }

    composeRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_campaign_camp_url"))
    composeRule.onNodeWithTag("admin_notif_campaign_url_camp_url").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_campaign_image_camp_url").assertDoesNotExist()
    composeRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_campaign_camp_text"))
    composeRule.onNodeWithTag("admin_notif_campaign_url_camp_text").assertDoesNotExist()
  }

  @Test
  fun adminNotificationUi_surfacesLastErrorOnFailedOrQueuedDispatchAndExplainsMultiTokenCounts() {
    val feedbackEvents = mutableListOf<Pair<String, Boolean>>()
    val failedCampaign = NotificationCampaign(
      id = "camp_dispatch_404",
      eventKey = "camp_dispatch_404",
      title = "Semester 2 Notice",
      body = "Exam update",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.SEMESTER_WISE,
      audienceType = NotificationAudienceType.SELECTED_SEMESTER_STUDENTS,
      targetSemesters = listOf(2),
      status = NotificationCampaignStatus.FAILED,
      lastError = "Push notification Worker endpoint not found (HTTP 404)."
    )
    val partialMultiToken = NotificationCampaign(
      id = "camp_multi_tok",
      eventKey = "camp_multi_tok",
      title = "Multi Device Notice",
      body = "Sent to 84 users",
      category = NotificationCategory.ANNOUNCEMENT,
      status = NotificationCampaignStatus.PARTIAL_FAILURE,
      targetUserCount = 84,
      inboxWrittenCount = 84,
      fcmAcceptedCount = 115,
      fcmFailedCount = 2,
      invalidTokensCleanedCount = 2
    )

    composeRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = listOf(partialMultiToken),
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.success(failedCampaign) },
          onSendManualCampaignWithUrl = { _, _, _, _, _, _, _ -> Result.success(failedCampaign) },
          onRetryCampaign = { Result.success(failedCampaign) },
          onFeedback = { msg, isErr -> feedbackEvents += msg to isErr }
        )
      }
    }

    // Invalid internal space shows error, clearing and entering valid share.google clears reactively
    composeRule.onNodeWithTag("admin_notif_title_input").performScrollTo().performTextInput("Semester 2 Notice")
    composeRule.onNodeWithTag("admin_notif_body_input").performScrollTo().performTextInput("Exam update")
    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo().performTextInput("https://share.google/1AW6 WdRlF5Y6yPxqk")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

    composeRule.onNodeWithTag("admin_notif_clear_url_btn").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo().performTextInput("https://share.google/1AW6WdRlF5Y6yPxqk ")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).assertDoesNotExist()

    // Preview & confirm -> feedback banner includes exact dispatch error
    composeRule.onNodeWithTag("admin_notif_preview_btn").performScrollTo().performClick()
    composeRule.onNodeWithTag("admin_notif_confirm_send_btn").performScrollTo().performClick()
    composeRule.waitForIdle()

    assertTrue("Expected feedback event with error detail: $feedbackEvents", feedbackEvents.isNotEmpty())
    assertTrue("Expected isError=true on FAILED dispatch", feedbackEvents.last().second)
    assertTrue(
      "Expected exact HTTP 404 reason in feedback banner: ${feedbackEvents.last().first}",
      feedbackEvents.last().first.contains("HTTP 404")
    )

    // Campaign card shows explanatory multi-token & cleaned invalid token notes
    composeRule.onNodeWithTag("admin_notif_list")
      .performScrollToNode(hasTestTag("admin_notif_campaign_camp_multi_tok"))
    composeRule.onNodeWithText("Multiple registered devices/tokens per user", substring = true).assertIsDisplayed()
    composeRule.onNodeWithText("invalid/unregistered tokens that were cleaned", substring = true).assertIsDisplayed()
  }

  @Test
  fun urlValidator_handlesSupplementaryUnicode_exactDiagnostics_andOpenerParity() {
    val shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk"
    val supplementaryFormatChars = listOf(
      "\uD834\uDD73", // U+1D173 MUSICAL SYMBOL BEGIN BEAM (Cf)
      "\uDB40\uDC20", // U+E0020 TAG SPACE (Cf)
      "\uDB40\uDD00"  // U+E0100 VARIATION SELECTOR-17
    )
    supplementaryFormatChars.forEach { invis ->
      assertEquals(
        shareUrl,
        NotificationLinkValidator.validateOptionalHttpsUrl("${invis}https://share.google/${invis}1AW6WdRlF5Y6yPxqk$invis", "Link URL").getOrThrow()
      )
    }

    // Internal space/tab/NBSP report offending type and 1-based position without leaking URL
    val spaceErr = NotificationLinkValidator.validateOptionalHttpsUrl("https://share.google/1AW6 WdRlF5Y6yPxqk", "Link URL")
    assertTrue(spaceErr.isFailure)
    val spaceMsg = spaceErr.exceptionOrNull()?.message.orEmpty()
    assertTrue("Expected base message: $spaceMsg", spaceMsg.contains("cannot contain spaces or line breaks"))
    assertTrue("Expected space at character 26: $spaceMsg", spaceMsg.contains("space at character 26"))

    val nbspErr = NotificationLinkValidator.validateOptionalHttpsUrl("https://share.google/1AW6\u00A0WdRlF5Y6yPxqk", "Link URL")
    assertTrue(nbspErr.isFailure)
    assertTrue(nbspErr.exceptionOrNull()?.message.orEmpty().contains("non-breaking space at character 26"))

    val tabErr = NotificationLinkValidator.validateOptionalHttpsUrl("https://share.google/1AW6\tWdRlF5Y6yPxqk", "Link URL")
    assertTrue(tabErr.isFailure)
    assertTrue(tabErr.exceptionOrNull()?.message.orEmpty().contains("tab at character 26"))

    val credErr = NotificationLinkValidator.validateOptionalHttpsUrl("https://secretUser:secretPass@share.google/1AW6WdRlF5Y6yPxqk", "Link URL")
    assertTrue(credErr.isFailure)

    val summary = NotificationLinkValidator.describeInputCodePoints("https://secretUser:secretPass@share.google/1AW6 WdRlF5Y6yPxqk")
    assertFalse("Diagnostic summary must never leak credentials", summary.contains("secretPass"))
    assertFalse("Diagnostic summary must never leak URL host", summary.contains("share.google"))
    assertTrue("Diagnostic summary must record U+0020 space", summary.contains("U+0020"))

    // Opener delegates to the single centralized validator
    assertEquals(shareUrl, NotificationLinkOpener.validateForOpen("HTTPS://share.google/1AW6WdRlF5Y6yPxqk").getOrThrow())
    assertTrue(NotificationLinkOpener.validateForOpen("https://localhost/internal").isFailure)
    assertTrue(NotificationLinkOpener.validateForOpen("https://sub.localhost/internal").isFailure)
  }

  @Test
  fun adminNotificationUi_typingEditingPasteAndUniversityUrls_keepPreviewAndSubmitInSync() {
    val submittedUrls = mutableListOf<String?>()
    val savedCampaign = NotificationCampaign(
      id = "camp_sync_1",
      eventKey = "camp_sync_1",
      title = "University Circular",
      body = "Read notice.",
      category = NotificationCategory.ANNOUNCEMENT,
      status = NotificationCampaignStatus.ACCEPTED_BY_FCM
    )

    composeRule.setContent {
      MyApplicationTheme {
        AdminNotificationManagementSection(
          campaigns = emptyList(),
          isLoading = false,
          errorMessage = null,
          isVerifiedAdmin = true,
          onRefresh = {},
          onSendManualCampaign = { _, _, _, _, _, _ -> Result.success(savedCampaign) },
          onSendManualCampaignWithUrl = { _, _, _, _, _, _, actionUrl ->
            submittedUrls += actionUrl
            Result.success(savedCampaign.copy(actionUrl = actionUrl))
          },
          onRetryCampaign = { Result.success(savedCampaign) },
          onFeedback = { _, _ -> }
        )
      }
    }

    composeRule.onNodeWithTag("admin_notif_title_input").performScrollTo().performTextInput("University Circular")
    composeRule.onNodeWithTag("admin_notif_body_input").performScrollTo().performTextInput("Read notice.")

    // 1. Typing incrementally shows error until complete valid URL is entered, then clears immediately
    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo().performTextReplacement("https://")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo()
      .performTextReplacement("https://share.google/1AW6WdRlF5Y6yPxqk")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).assertDoesNotExist()

    // 2. Editing adds internal space -> error shows immediately -> removing space clears immediately
    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo()
      .performTextReplacement("https://share.google/1AW6 WdRlF5Y6yPxqk")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithText("space at character 26", substring = true, useUnmergedTree = true).assertIsDisplayed()

    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo()
      .performTextReplacement("  HTTPS://share.google/1AW6\uDB40\uDC20WdRlF5Y6yPxqk\u00A0\r\n")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).assertDoesNotExist()

    // 3. Preview shows exact normalized URL and Confirm & Send submits the exact same value
    composeRule.onNodeWithTag("admin_notif_preview_btn").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_preview_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_url_input").assertTextContains("https://share.google/1AW6WdRlF5Y6yPxqk")
    composeRule.onNodeWithTag("admin_notif_preview_url", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("admin_notif_confirm_send_btn").performScrollTo().performClick()
    composeRule.waitForIdle()

    assertEquals(listOf("https://share.google/1AW6WdRlF5Y6yPxqk"), submittedUrls)

    // 4. Valid HTTPS university URL with query/fragment submits cleanly
    val uniUrl = "https://www.indiannursingcouncil.org/notices/2026-exam.html?sem=4#schedule"
    composeRule.onNodeWithTag("admin_notif_title_input").performScrollTo().performTextInput("INC Exam Notice")
    composeRule.onNodeWithTag("admin_notif_body_input").performScrollTo().performTextInput("Official link.")
    composeRule.onNodeWithTag("admin_notif_url_input").performScrollTo().performTextReplacement("HTTPS://www.indiannursingcouncil.org/notices/2026-exam.html?sem=4#schedule")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("admin_notif_url_error", useUnmergedTree = true).assertDoesNotExist()
    composeRule.onNodeWithTag("admin_notif_preview_btn").performScrollTo().performClick()
    composeRule.onNodeWithTag("admin_notif_confirm_send_btn").performScrollTo().performClick()
    composeRule.waitForIdle()

    assertEquals(listOf("https://share.google/1AW6WdRlF5Y6yPxqk", uniUrl), submittedUrls)
  }
}
