package com.example

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.NursingRepository
import com.example.data.model.Book
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationDeepLink
import com.example.data.notifications.NotificationLinkOpenResult
import com.example.data.notifications.NotificationLinkOpener
import com.example.data.notifications.NotificationLinkValidator
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.UserInboxNotification
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.NotificationHistoryScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class NotificationLinkOpeningRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var app: Application

  @Before
  fun setUp() {
    app = ApplicationProvider.getApplicationContext()
    shadowOf(app).clearNextStartedActivities()
    NotificationLinkOpener.resetDeduplicatorForTesting()
  }

  private fun registerBrowserResolverFor(url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
      addCategory(Intent.CATEGORY_BROWSABLE)
    }
    val resolveInfo = ResolveInfo().apply {
      activityInfo = ActivityInfo().apply {
        packageName = "com.android.chrome"
        name = "com.google.android.apps.chrome.Main"
      }
    }
    @Suppress("DEPRECATION")
    shadowOf(app.packageManager).addResolveInfoForIntent(intent, resolveInfo)
  }

  @Test
  fun `validateForOpen accepts HTTPS website and Google Drive PDF links and rejects unsafe URLs`() {
    assertNull(NotificationLinkOpener.validateForOpen(null).getOrThrow())
    assertNull(NotificationLinkOpener.validateForOpen("").getOrThrow())
    assertNull(NotificationLinkOpener.validateForOpen("   ").getOrThrow())

    val websiteUrl = "https://www.indiannursingcouncil.org/notices/2026-exam.html"
    assertEquals(websiteUrl, NotificationLinkOpener.validateForOpen(websiteUrl).getOrThrow())
    assertFalse(NotificationLinkOpener.isGoogleDriveLink(websiteUrl))

    val driveUrl = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz123456/view?usp=sharing"
    assertEquals(driveUrl, NotificationLinkOpener.validateForOpen(driveUrl).getOrThrow())
    assertTrue(NotificationLinkOpener.isGoogleDriveLink(driveUrl))

    val docsUrl = "https://docs.google.com/document/d/1SampleDocId123456/edit"
    assertEquals(docsUrl, NotificationLinkOpener.validateForOpen(docsUrl).getOrThrow())
    assertTrue(NotificationLinkOpener.isGoogleDriveLink(docsUrl))

    val uppercaseScheme = "HTTPS://example.org/resource"
    assertEquals(
      "https://example.org/resource",
      NotificationLinkOpener.validateForOpen(uppercaseScheme).getOrThrow()
    )

    // Unsafe / invalid URLs must all fail validation
    val invalidUrls = listOf(
      "http://example.com/insecure",
      "javascript:alert(1)",
      "file:///sdcard/Download/secret.pdf",
      "content://com.example.provider/file",
      "intent://scan/#Intent;scheme=zxing;end",
      "data:text/html,<script>alert(1)</script>",
      "https://user:pass@example.com/notice",
      "https://example.com/path with spaces",
      "https://example.com/line\nbreak",
      "https://localhost/internal",
      "https://..example.com/bad",
      "not-a-valid-url",
      "https://example.com/" + "a".repeat(NotificationLinkValidator.MAX_URL_LENGTH)
    )
    invalidUrls.forEach { bad ->
      assertTrue(
        "Expected validation failure for '$bad'",
        NotificationLinkOpener.validateForOpen(bad).isFailure
      )
    }
  }

  @Test
  fun `tapping inbox notification with valid HTTPS URL opens browsable ACTION_VIEW and marks read`() = runTest {
    val targetUrl = "https://www.indiannursingcouncil.org/syllabus-update-2026"
    registerBrowserResolverFor(targetUrl)

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val item = UserInboxNotification(
      id = "notif_https_1",
      campaignId = "camp_https_1",
      title = "INC Syllabus Notice",
      body = "Tap to read the official INC circular.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = targetUrl,
      isRead = false
    )
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(TestFixtures.testStudent.id, listOf(item))

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        NotificationHistoryScreen(
          viewModel = viewModel,
          onBackClick = {},
          onOpenSettings = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notification_link_icon_${item.id}", useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithText("Tap to open link", useUnmergedTree = true).assertExists()

    composeTestRule.onNodeWithTag("notification_item_${item.id}").performClick()
    composeTestRule.waitForIdle()

    val launched = shadowOf(app).nextStartedActivity
    assertNotNull("Expected ACTION_VIEW intent for HTTPS notification link", launched)
    assertEquals(Intent.ACTION_VIEW, launched.action)
    assertEquals(targetUrl, launched.dataString)
    assertTrue(launched.hasCategory(Intent.CATEGORY_BROWSABLE))

    // Read status must still be updated & announcement dialog must NOT block external link
    assertTrue(repo.pushNotifications.inspectLocalInboxRecord(TestFixtures.testStudent.id, item.id)!!.isRead)
    assertNull(viewModel.activeAnnouncementDialog.value)
  }

  @Test
  fun `tapping notification with Google Drive PDF URL shows PDF hint and opens Drive link`() = runTest {
    val driveUrl = "https://drive.google.com/file/d/1NotifDrivePdfId00001/view?usp=sharing"
    registerBrowserResolverFor(driveUrl)

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val item = UserInboxNotification(
      id = "notif_drive_pdf_1",
      campaignId = "camp_drive_pdf_1",
      title = "Clinical Logbook PDF",
      body = "Download the updated Semester 4 clinical logbook.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = driveUrl,
      isRead = false
    )
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(TestFixtures.testStudent.id, listOf(item))

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        NotificationHistoryScreen(
          viewModel = viewModel,
          onBackClick = {},
          onOpenSettings = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Tap to open PDF link", useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithTag("notification_item_${item.id}").performClick()
    composeTestRule.waitForIdle()

    val launched = shadowOf(app).nextStartedActivity
    assertNotNull("Expected ACTION_VIEW intent for Google Drive PDF link", launched)
    assertEquals(Intent.ACTION_VIEW, launched.action)
    assertEquals(driveUrl, launched.dataString)
    assertTrue(launched.hasCategory(Intent.CATEGORY_BROWSABLE))
  }

  @Test
  fun `notification without actionUrl preserves existing announcement dialog and book navigation`() = runTest {
    val book = Book(
      id = "book_notif_fallback_1",
      title = "Foundations of Nursing",
      author = "Potter & Perry",
      edition = "11th Ed",
      categoryId = "inc_found",
      categoryName = "Nursing Foundations",
      publisher = "Elsevier",
      year = "2024",
      pages = 1000,
      isbn = "978-0-0000-0001-1",
      description = "Core textbook",
      semesters = listOf(1)
    )
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers,
      initialBooks = listOf(book)
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val viewModel = NursingViewModel(repo)

    // 1. Announcement without actionUrl opens in-app announcement dialog
    viewModel.openNotificationDeepLink(
      NotificationDeepLink(
        category = NotificationCategory.ANNOUNCEMENT,
        contentTitle = "Exam Schedule",
        messageBody = "Exams begin Monday.",
        campaignId = "camp_no_url_1",
        notificationId = "camp_no_url_1",
        actionUrl = null
      )
    )
    assertNotNull(viewModel.activeAnnouncementDialog.value)
    assertNull(viewModel.pendingExternalNotificationUrl.value)

    // 2. Book notification without actionUrl navigates to BookDetail
    viewModel.openNotificationDeepLink(
      NotificationDeepLink(
        category = NotificationCategory.NEW_BOOK,
        contentId = book.id,
        contentTitle = book.title,
        campaignId = "pub_book_${book.id}",
        notificationId = "pub_book_${book.id}",
        actionUrl = null
      )
    )
    assertEquals(ScreenDestination.BookDetail(book.id), viewModel.currentDestination.value)
    assertNull(viewModel.pendingExternalNotificationUrl.value)
  }

  @Test
  fun `invalid actionUrl shows graceful snackbar error and never launches an Intent`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val badItem = UserInboxNotification(
      id = "notif_bad_url_1",
      campaignId = "camp_bad_url_1",
      title = "Suspicious Link Notice",
      body = "Should never open insecure link.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = "http://insecure.example.com/bad",
      isRead = false
    )
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(TestFixtures.testStudent.id, listOf(badItem))

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        NotificationHistoryScreen(
          viewModel = viewModel,
          onBackClick = {},
          onOpenSettings = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notification_item_${badItem.id}").performClick()
    composeTestRule.waitForIdle()

    assertNull("Invalid URL must never launch an Activity", shadowOf(app).nextStartedActivity)
    composeTestRule.onNodeWithText(NotificationLinkOpener.MSG_INVALID_URL).assertIsDisplayed()
  }

  @Test
  fun `unavailable external app returns UnavailableApp gracefully without crashing`() {
    val orphanUrl = "https://no-browser-registered.example.org/notice"
    // Deliberately do NOT register a ResolveInfo handler for orphanUrl
    val result = NotificationLinkOpener.openNotificationUrl(
      context = app,
      rawUrl = orphanUrl,
      notificationKey = "notif_orphan_1",
      nowMillis = 1_000L
    )
    assertTrue(result is NotificationLinkOpenResult.UnavailableApp)
    assertEquals(NotificationLinkOpener.MSG_UNAVAILABLE_APP, (result as NotificationLinkOpenResult.UnavailableApp).reason)
    assertNull(shadowOf(app).nextStartedActivity)
  }

  @Test
  fun `duplicate notification taps within cooldown open URL only once and allow reopen afterwards`() {
    val url = "https://nursing.edu.org/circular/42"
    registerBrowserResolverFor(url)

    val first = NotificationLinkOpener.openNotificationUrl(
      context = app,
      rawUrl = url,
      notificationKey = "notif_dup_1",
      nowMillis = 10_000L
    )
    assertTrue(first is NotificationLinkOpenResult.Opened)
    assertNotNull(shadowOf(app).nextStartedActivity)

    // Duplicate tap 500ms later -> suppressed
    val second = NotificationLinkOpener.openNotificationUrl(
      context = app,
      rawUrl = url,
      notificationKey = "notif_dup_1",
      nowMillis = 10_500L
    )
    assertTrue(second is NotificationLinkOpenResult.DuplicateIgnored)
    assertNull("Duplicate tap must not launch a second Intent", shadowOf(app).nextStartedActivity)

    // Tap after cooldown window expires -> allowed again
    val third = NotificationLinkOpener.openNotificationUrl(
      context = app,
      rawUrl = url,
      notificationKey = "notif_dup_1",
      nowMillis = 10_000L + NotificationLinkOpener.DUPLICATE_TAP_WINDOW_MS + 100L
    )
    assertTrue(third is NotificationLinkOpenResult.Opened)
    assertNotNull(shadowOf(app).nextStartedActivity)
  }

  @Test
  fun `single shot atomic consumption prevents dual launch between collectors`() {
    val url = "https://nursing.edu.org/single-shot"
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    val viewModel = NursingViewModel(repo)

    viewModel.openNotificationDeepLink(
      NotificationDeepLink(
        category = NotificationCategory.ANNOUNCEMENT,
        contentTitle = "Single Shot",
        campaignId = "camp_single_1",
        notificationId = "camp_single_1",
        actionUrl = url
      )
    )
    val req = viewModel.pendingExternalNotificationUrl.value
    assertNotNull(req)
    val firstConsume = viewModel.takePendingExternalNotificationUrl(req!!.eventId)
    val secondConsume = viewModel.takePendingExternalNotificationUrl(req.eventId)
    assertNotNull(firstConsume)
    assertNull("Second collector must not re-consume the same event", secondConsume)
  }

  @Test
  fun `foreground and background FCM intent serialization preserves actionUrl and clears cleanly`() {
    val url = "https://drive.google.com/file/d/1FcmBgPdfId99999/view"

    // 1. Foreground NotificationChannelManager path (writeToIntent -> fromIntent -> clearFromIntent)
    val fgIntent = Intent()
    NotificationDeepLink.writeToIntent(
      fgIntent,
      NotificationDeepLink(
        category = NotificationCategory.ANNOUNCEMENT,
        contentTitle = "Urgent Circular",
        campaignId = "camp_fg_1",
        notificationId = "camp_fg_1",
        messageBody = "Please review.",
        actionUrl = url
      )
    )
    val parsedFg = NotificationDeepLink.fromIntent(fgIntent)
    assertNotNull(parsedFg)
    assertEquals(url, parsedFg!!.actionUrl)
    NotificationDeepLink.clearFromIntent(fgIntent)
    assertNull(NotificationDeepLink.fromIntent(fgIntent))

    // 2. Background FCM system tray intent containing raw data keys (including actionUrl-only fallback)
    val bgIntent = Intent().apply {
      putExtra("actionUrl", url)
      putExtra("campaignId", "camp_bg_1")
      putExtra("title", "Background Notice")
    }
    val parsedBg = NotificationDeepLink.fromIntent(bgIntent)
    assertNotNull(parsedBg)
    assertEquals(NotificationCategory.ANNOUNCEMENT, parsedBg!!.category)
    assertEquals(url, parsedBg.actionUrl)
    assertEquals("camp_bg_1", parsedBg.campaignId)
    NotificationDeepLink.clearFromIntent(bgIntent)
    assertNull(NotificationDeepLink.fromIntent(bgIntent))
  }

  @Test
  fun `campaign actionUrl propagates to local inbox and fallback lookup plus delete and clear all keep working`() = runTest {
    val url = "https://nursing.edu.org/campaign-resource"
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)

    val sent = repo.pushNotifications.createManualCampaignSuspend(
      title = "Resource Link Announcement",
      body = "Open the linked study guide.",
      category = NotificationCategory.ANNOUNCEMENT,
      targetMode = NotificationTargetMode.ALL_USERS,
      audienceType = NotificationAudienceType.STUDENTS_ONLY,
      targetSemesters = emptyList(),
      actionUrl = url
    )
    assertTrue(sent.isSuccess)
    val campaignId = sent.getOrThrow().id

    // Switch to Student and verify actionUrl arrived in inbox record
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    val inboxItem = repo.pushNotifications.userNotifications.value.first { it.campaignId == campaignId }
    assertEquals(url, inboxItem.actionUrl)

    // Delete single item and verify it disappears
    assertTrue(repo.pushNotifications.hideNotificationSuspend(inboxItem.id).isSuccess)
    assertTrue(repo.pushNotifications.userNotifications.value.none { it.id == inboxItem.id })

    // Seed two more items (one with actionUrl, one without) and verify Clear All still clears both
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(
      TestFixtures.testStudent.id,
      listOf(
        UserInboxNotification(
          id = "n_clear_1",
          campaignId = "c_clear_1",
          title = "Link 1",
          body = "Body 1",
          category = NotificationCategory.ANNOUNCEMENT,
          actionUrl = url
        ),
        UserInboxNotification(
          id = "n_clear_2",
          campaignId = "c_clear_2",
          title = "Plain 2",
          body = "Body 2",
          category = NotificationCategory.ANNOUNCEMENT
        )
      )
    )
    val clearRes = repo.pushNotifications.clearAllNotificationsSuspend()
    assertTrue(clearRes.isSuccess)
    assertTrue(clearRes.getOrThrow().isCompleteSuccess)
    assertTrue(repo.pushNotifications.userNotifications.value.isEmpty())
  }

  @Test
  fun `inbox card displays validated actionUrl and hides link row when absent or invalid`() = runTest {
    val shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk"
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    val validItem = UserInboxNotification(
      id = "notif_vis_valid",
      campaignId = "camp_vis_valid",
      title = "Test Notification",
      body = "Tap to open the shared link.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = "\u200B$shareUrl\u00A0"
    )
    val plainItem = UserInboxNotification(
      id = "notif_vis_plain",
      campaignId = "camp_vis_plain",
      title = "Plain Notice",
      body = "No link attached.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = null
    )
    val invalidItem = UserInboxNotification(
      id = "notif_vis_invalid",
      campaignId = "camp_vis_invalid",
      title = "Invalid Link Notice",
      body = "Insecure HTTP link.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = "http://insecure.example.com/notice"
    )
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(
      TestFixtures.testStudent.id,
      listOf(validItem, plainItem, invalidItem)
    )

    val viewModel = NursingViewModel(repo)
    composeTestRule.setContent {
      MyApplicationTheme {
        NotificationHistoryScreen(
          viewModel = viewModel,
          onBackClick = {},
          onOpenSettings = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notification_url_${validItem.id}", useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithText(shareUrl, useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithTag("notification_url_${plainItem.id}", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("notification_link_icon_${plainItem.id}", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("notification_url_${invalidItem.id}", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("notification_link_icon_${invalidItem.id}", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun `notification detail dialog shows Open Link for valid HTTPS, prevents duplicate taps, and hides for absent or invalid`() = runTest {
    val shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk"
    registerBrowserResolverFor(shareUrl)

    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    val viewModel = NursingViewModel(repo)

    composeTestRule.setContent {
      MyApplicationTheme {
        com.example.NursingLibraryApp(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    // 1. Valid HTTPS actionUrl shows URL & Open Link button; click launches ACTION_VIEW once
    val validLink = NotificationDeepLink(
      category = NotificationCategory.ANNOUNCEMENT,
      contentTitle = "Test Notification",
      messageBody = "Open the attached link.",
      campaignId = "camp_dlg_valid",
      notificationId = "camp_dlg_valid",
      actionUrl = shareUrl
    )
    composeTestRule.runOnIdle { viewModel.openNotificationDetailDialog(validLink) }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notification_announcement_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notification_announcement_url", useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithTag("notification_announcement_open_link_btn").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    val launched = shadowOf(app).nextStartedActivity
    assertNotNull("Expected ACTION_VIEW from detail dialog Open Link button", launched)
    assertEquals(Intent.ACTION_VIEW, launched.action)
    assertEquals(shareUrl, launched.dataString)
    assertTrue(launched.hasCategory(Intent.CATEGORY_BROWSABLE))
    assertNull(viewModel.activeAnnouncementDialog.value)

    // Duplicate immediate call within cooldown is suppressed
    viewModel.openAnnouncementActionUrl(validLink)
    assertNull("Duplicate Open Link trigger must be suppressed", viewModel.pendingExternalNotificationUrl.value)

    // 2. Absent actionUrl hides URL and Open Link button
    composeTestRule.runOnIdle {
      viewModel.openNotificationDetailDialog(
        NotificationDeepLink(
          category = NotificationCategory.ANNOUNCEMENT,
          contentTitle = "Plain Announcement",
          messageBody = "No URL.",
          campaignId = "camp_dlg_plain",
          notificationId = "camp_dlg_plain",
          actionUrl = null
        )
      )
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notification_announcement_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notification_announcement_url", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("notification_announcement_open_link_btn").assertDoesNotExist()
    composeTestRule.onNodeWithTag("notification_announcement_close_btn").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    // 3. Invalid HTTP actionUrl hides Open Link button safely
    composeTestRule.runOnIdle {
      viewModel.openNotificationDetailDialog(
        NotificationDeepLink(
          category = NotificationCategory.ANNOUNCEMENT,
          contentTitle = "Unsafe Announcement",
          messageBody = "Should hide HTTP link.",
          campaignId = "camp_dlg_http",
          notificationId = "camp_dlg_http",
          actionUrl = "http://insecure.example.com"
        )
      )
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("notification_announcement_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("notification_announcement_url", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("notification_announcement_open_link_btn").assertDoesNotExist()
  }

  @Test
  fun `foreground and background deep-link extras sanitize invisible characters around actionUrl`() {
    val shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk"
    val dirtyUrl = "\u200B\uFEFF $shareUrl\u00A0\r\n"

    val fgIntent = Intent()
    NotificationDeepLink.writeToIntent(
      fgIntent,
      NotificationDeepLink(
        category = NotificationCategory.ANNOUNCEMENT,
        campaignId = "camp_fg_dirty",
        notificationId = "camp_fg_dirty",
        actionUrl = dirtyUrl
      )
    )
    assertEquals(shareUrl, NotificationDeepLink.fromIntent(fgIntent)?.actionUrl)

    val bgIntent = Intent().apply {
      putExtra("actionUrl", dirtyUrl)
      putExtra("campaignId", "camp_bg_dirty")
      putExtra("title", "Test Notification")
    }
    assertEquals(shareUrl, NotificationDeepLink.fromIntent(bgIntent)?.actionUrl)
  }

  @Test
  fun `inbox actionUrl field inspection handles valid share_google, absent, null, and non-string safely`() = runTest {
    val shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk"
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = TestFixtures.defaultTestUsers
    )

    val validDiag = repo.pushNotifications.inspectAndSanitizeActionUrlField(hasField = true, rawValue = shareUrl)
    assertEquals(shareUrl, validDiag.sanitizedUrl)
    assertTrue(validDiag.hasField)
    assertEquals("string", validDiag.fieldType)
    assertTrue(validDiag.isValidHttps)

    val absentDiag = repo.pushNotifications.inspectAndSanitizeActionUrlField(hasField = false, rawValue = null)
    assertNull(absentDiag.sanitizedUrl)
    assertFalse(absentDiag.hasField)
    assertEquals("absent", absentDiag.fieldType)
    assertFalse(absentDiag.isValidHttps)

    val nullDiag = repo.pushNotifications.inspectAndSanitizeActionUrlField(hasField = true, rawValue = null)
    assertNull(nullDiag.sanitizedUrl)
    assertTrue(nullDiag.hasField)
    assertEquals("null", nullDiag.fieldType)
    assertFalse(nullDiag.isValidHttps)

    val badTypeDiag = repo.pushNotifications.inspectAndSanitizeActionUrlField(hasField = true, rawValue = 12345L)
    assertNull(badTypeDiag.sanitizedUrl)
    assertTrue(badTypeDiag.hasField)
    assertEquals("Long", badTypeDiag.fieldType)
    assertFalse(badTypeDiag.isValidHttps)

    val httpDiag = repo.pushNotifications.inspectAndSanitizeActionUrlField(hasField = true, rawValue = "http://insecure.example.com")
    assertEquals("http://insecure.example.com", httpDiag.sanitizedUrl)
    assertFalse(httpDiag.isValidHttps)

    // Verify exact campaignId mapping into UserInboxNotification -> DeepLink -> ViewModel display helper
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    val inboxItem = UserInboxNotification(
      id = "manual_1798283612753_3343",
      campaignId = "manual_1798283612753_3343",
      title = "Test Notification",
      body = "Open shared resource.",
      category = NotificationCategory.ANNOUNCEMENT,
      actionUrl = validDiag.sanitizedUrl
    )
    repo.pushNotifications.seedLocalInboxNotificationsForTesting(TestFixtures.testStudent.id, listOf(inboxItem))
    val viewModel = NursingViewModel(repo)
    assertEquals(shareUrl, viewModel.resolveValidatedActionUrl(inboxItem.toDeepLink()))
  }
}
