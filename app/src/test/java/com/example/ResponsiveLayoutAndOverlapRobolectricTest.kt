package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.BookDownloadManager
import com.example.data.CompetitiveBookInput
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveBooksCatalog
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.ui.NursingViewModel
import com.example.ui.components.NursingHeader
import com.example.ui.screens.AdminScreen
import com.example.ui.screens.BookDetailScreen
import com.example.ui.screens.CompetitiveBookDetailScreen
import com.example.ui.screens.CompetitiveBooksScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.NotificationHistoryScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.ReaderBottomPageNavigation
import com.example.ui.screens.ReaderZoomAndThemeToolbar
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResponsiveLayoutAndOverlapRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context

  private val adminUser = UserAccount(
    id = "admin_resp_1",
    fullName = "Dr. Rajeshwari Devi",
    email = "admin.resp@nursing.edu",
    role = UserRole.ADMIN,
    institution = "AIIMS Nursing Institute",
    course = "Administration",
    semesterOrYear = 1,
    isActive = true
  )

  private val studentUser = UserAccount(
    id = "student_resp_1",
    fullName = "Amina Siddiqui",
    email = "amina.resp@nursing.edu",
    role = UserRole.STUDENT,
    institution = "Government Medical College Nursing",
    course = "B.Sc. Nursing",
    semesterOrYear = 6,
    isActive = true
  )

  private val failingDispatcher = object : PushNotificationDispatcher {
    override suspend fun dispatchCampaign(
      campaignId: String,
      firebaseIdToken: String?,
      isRetry: Boolean
    ): PushCampaignDispatchResult = PushCampaignDispatchResult.Failed(
      errorMessage = "Automatic notification queued for Target High NORCET Master Guide 8th Edition — Push worker returned HTTP 502 while delivering to enrolled students.",
      retryable = true,
      httpStatusCode = 502
    )
  }

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    BookDownloadManager.init(context)
  }

  @After
  fun tearDown() {
    BookDownloadManager.httpClientOverride = null
  }

  private fun SemanticsNodeInteraction.rectInDp(): Rect {
    val dpRect = getBoundsInRoot()
    return Rect(
      left = dpRect.left.value,
      top = dpRect.top.value,
      right = dpRect.right.value,
      bottom = dpRect.bottom.value
    )
  }

  private fun assertWithinViewportWidth(node: SemanticsNodeInteraction, viewportWidth: Dp, label: String) {
    val rect = node.rectInDp()
    val maxAllowed = viewportWidth.value + 1.5f
    assertTrue(
      "$label overflows viewport width ${viewportWidth.value}dp: bounds=$rect",
      rect.left >= -1.5f && rect.right <= maxAllowed && rect.width > 0f && rect.height > 0f
    )
  }

  private fun assertNoOverlap(a: Rect, b: Rect, labelA: String, labelB: String) {
    val horizontalOverlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
    val verticalOverlap = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    val overlaps = horizontalOverlap > 1.0f && verticalOverlap > 1.0f
    assertTrue(
      "Expected zero overlap between $labelA ($a) and $labelB ($b), but overlapped by ${horizontalOverlap}dp x ${verticalOverlap}dp",
      !overlaps
    )
  }

  @Test
  fun `admin auto-notification banner has zero overlap across 320dp 360dp 393dp 600dp and 1x 1_5x 2x font scales`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser, studentUser),
      pushNotificationDispatcher = failingDispatcher
    )
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)

    val createRes = repo.createCompetitiveBookSuspend(
      CompetitiveBookInput(
        title = "Target High NORCET & AIIMS Comprehensive Master Question Bank",
        author = "Muthuvenkatachalam S. & Editorial Board",
        edition = "8th Revised Edition",
        publisher = "CBS Publishers & Distributors Pvt. Ltd.",
        description = "High-yield nursing competitive examination preparation guide with rationales and clinical scenarios.",
        driveUrl = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz012345/view?usp=sharing",
        examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
        verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
        status = CompetitiveBookStatus.PUBLISHED
      ),
      requestedId = "comp_resp_banner_1"
    )
    assertTrue(createRes.isSuccess)
    repo.awaitPendingAutoNotifications()

    val vm = NursingViewModel(repository = repo)
    val configs = listOf(
      Triple(320.dp, 1.0f, false),
      Triple(320.dp, 2.0f, true),
      Triple(360.dp, 1.5f, false),
      Triple(393.dp, 2.0f, true),
      Triple(600.dp, 1.5f, false)
    )

    var activeConfig by mutableStateOf(configs.first())

    composeTestRule.setContent {
      val (width, fontScale, darkTheme) = activeConfig
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
        MyApplicationTheme(darkTheme = darkTheme, dynamicColor = false) {
          Box(modifier = Modifier.width(width).fillMaxHeight()) {
            AdminScreen(viewModel = vm, onBackClick = {})
          }
        }
      }
    }

    configs.forEach { cfg ->
      activeConfig = cfg
      composeTestRule.waitForIdle()
      val (width, fontScale, darkTheme) = cfg

      val banner = composeTestRule.onNodeWithTag("admin_auto_notif_feedback_banner").assertIsDisplayed()
      val title = composeTestRule.onNodeWithTag("admin_auto_notif_title").assertIsDisplayed()
      val message = composeTestRule.onNodeWithTag("admin_auto_notif_message").assertIsDisplayed()
      val dismissBtn = composeTestRule.onNodeWithTag("admin_auto_notif_dismiss_btn").assertIsDisplayed()
      val openBtn = composeTestRule.onNodeWithTag("admin_auto_notif_open_notifications_btn").assertIsDisplayed()

      val tagPrefix = "[${width.value.toInt()}dp / ${fontScale}x / dark=$darkTheme]"
      assertWithinViewportWidth(banner, width, "$tagPrefix banner")
      assertWithinViewportWidth(title, width, "$tagPrefix title")
      assertWithinViewportWidth(message, width, "$tagPrefix message")
      assertWithinViewportWidth(dismissBtn, width, "$tagPrefix dismissBtn")
      assertWithinViewportWidth(openBtn, width, "$tagPrefix openBtn")

      val titleRect = title.rectInDp()
      val messageRect = message.rectInDp()
      val dismissRect = dismissBtn.rectInDp()
      val openRect = openBtn.rectInDp()

      assertNoOverlap(titleRect, dismissRect, "$tagPrefix title", "dismissBtn")
      assertNoOverlap(titleRect, messageRect, "$tagPrefix title", "message")
      assertNoOverlap(messageRect, dismissRect, "$tagPrefix message", "dismissBtn")
      assertNoOverlap(messageRect, openRect, "$tagPrefix message", "openBtn")
      assertNoOverlap(dismissRect, openRect, "$tagPrefix dismissBtn", "openBtn")
    }
  }

  @Test
  fun `competitive books list has zero overlap at 320dp 2x font scale dark theme`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser, studentUser),
      pushNotificationDispatcher = failingDispatcher
    )
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    assertTrue(
      repo.createCompetitiveBookSuspend(
        CompetitiveBookInput(
          title = "PR Yadav Comprehensive Nursing Officer Recruitment Examination Master Guide",
          author = "P. R. Yadav & Senior Nursing Faculty",
          edition = "6th Updated Edition",
          publisher = "NM Publishers India",
          description = "Complete theory and solved MCQs for AIIMS NORCET, ESIC, DSSSB, RRB, and CHO examinations.",
          driveUrl = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz012345/view?usp=sharing",
          examCategoryIds = listOf(
            CompetitiveBooksCatalog.CAT_AIIMS_NORCET,
            CompetitiveBooksCatalog.CAT_ESIC_OFFICER
          ),
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = CompetitiveBookStatus.PUBLISHED
        ),
        requestedId = "comp_resp_1"
      ).isSuccess
    )
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    val viewportWidth = 320.dp
    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        MyApplicationTheme(darkTheme = true, dynamicColor = false) {
          Box(modifier = Modifier.width(viewportWidth).fillMaxHeight()) {
            CompetitiveBooksScreen(
              viewModel = vm,
              onBackClick = {},
              onOpenBookDetail = {},
              onReadBook = {}
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    val card = composeTestRule.onNodeWithTag("competitive_book_card_comp_resp_1").assertIsDisplayed()
    val bookmarkBtn = composeTestRule.onNodeWithTag("competitive_book_bookmark_comp_resp_1").assertIsDisplayed()
    val quickReadBtn = composeTestRule.onNodeWithTag("competitive_card_quick_read_comp_resp_1")
      .performScrollTo()
      .assertIsDisplayed()

    assertWithinViewportWidth(card, viewportWidth, "competitive_book_card")
    assertWithinViewportWidth(bookmarkBtn, viewportWidth, "competitive_book_bookmark")
    assertWithinViewportWidth(quickReadBtn, viewportWidth, "competitive_card_quick_read")
    assertNoOverlap(bookmarkBtn.rectInDp(), quickReadBtn.rectInDp(), "bookmarkBtn", "quickReadBtn")
  }

  @Test
  fun `competitive book detail stacks cleanly with zero overlap at 320dp 2x font scale dark theme`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser, studentUser),
      pushNotificationDispatcher = failingDispatcher
    )
    assertTrue(repo.login(adminUser.email, "AdminPassword123!").isSuccess)
    assertTrue(
      repo.createCompetitiveBookSuspend(
        CompetitiveBookInput(
          title = "PR Yadav Comprehensive Nursing Officer Recruitment Examination Master Guide",
          author = "P. R. Yadav & Senior Nursing Faculty",
          edition = "6th Updated Edition",
          publisher = "NM Publishers India",
          description = "Complete theory and solved MCQs for AIIMS NORCET, ESIC, DSSSB, RRB, and CHO examinations.",
          driveUrl = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz012345/view?usp=sharing",
          examCategoryIds = listOf(
            CompetitiveBooksCatalog.CAT_AIIMS_NORCET,
            CompetitiveBooksCatalog.CAT_ESIC_OFFICER
          ),
          verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
          status = CompetitiveBookStatus.PUBLISHED
        ),
        requestedId = "comp_resp_detail_1"
      ).isSuccess
    )
    repo.switchAccount(studentUser.id)
    val vm = NursingViewModel(repository = repo)

    val viewportWidth = 320.dp
    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        MyApplicationTheme(darkTheme = true, dynamicColor = false) {
          Box(modifier = Modifier.width(viewportWidth).fillMaxHeight()) {
            CompetitiveBookDetailScreen(
              bookId = "comp_resp_detail_1",
              viewModel = vm,
              onBackClick = {},
              onReadBook = {}
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("competitive_detail_scroll")
      .performScrollToNode(hasTestTag("competitive_read_in_app_btn"))
    val detailReadBtn = composeTestRule.onNodeWithTag("competitive_read_in_app_btn").assertIsDisplayed()
    composeTestRule.onNodeWithTag("competitive_detail_scroll")
      .performScrollToNode(hasTestTag("competitive_read_external_btn"))
    val detailExternalBtn = composeTestRule.onNodeWithTag("competitive_read_external_btn").assertIsDisplayed()

    assertWithinViewportWidth(detailReadBtn, viewportWidth, "competitive_read_in_app_btn")
    assertWithinViewportWidth(detailExternalBtn, viewportWidth, "competitive_read_external_btn")
    assertNoOverlap(detailReadBtn.rectInDp(), detailExternalBtn.rectInDp(), "detailReadBtn", "detailExternalBtn")
  }

  @Test
  fun `pdf reader zoom toolbar and bottom navigation have zero overlap at 320dp 2x font scale`() {
    val viewportWidth = 320.dp
    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        MyApplicationTheme(darkTheme = false, dynamicColor = false) {
          Box(modifier = Modifier.width(viewportWidth)) {
            Column {
              ReaderZoomAndThemeToolbar(
                zoomLevel = 1.25f,
                readerTheme = 1,
                onAdjustZoom = {},
                onSelectTheme = {}
              )
              ReaderBottomPageNavigation(
                currentPage = 14,
                totalPages = 320,
                onPageChange = {}
              )
            }
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    val zoomOut = composeTestRule.onNodeWithTag("reader_zoom_out_button").assertIsDisplayed()
    val zoomLabel = composeTestRule.onNodeWithTag("reader_zoom_label").assertIsDisplayed()
    val zoomIn = composeTestRule.onNodeWithTag("reader_zoom_in_button").assertIsDisplayed()
    val theme0 = composeTestRule.onNodeWithTag("reader_theme_dot_0").assertIsDisplayed()
    val theme2 = composeTestRule.onNodeWithTag("reader_theme_dot_2").assertIsDisplayed()
    val pageLabel = composeTestRule.onNodeWithTag("reader_page_label").assertIsDisplayed()
    val prevBtn = composeTestRule.onNodeWithTag("reader_prev_button").assertIsDisplayed()
    val nextBtn = composeTestRule.onNodeWithTag("reader_next_button").assertIsDisplayed()

    assertWithinViewportWidth(zoomOut, viewportWidth, "zoomOut")
    assertWithinViewportWidth(zoomLabel, viewportWidth, "zoomLabel")
    assertWithinViewportWidth(zoomIn, viewportWidth, "zoomIn")
    assertWithinViewportWidth(theme0, viewportWidth, "theme0")
    assertWithinViewportWidth(theme2, viewportWidth, "theme2")
    assertWithinViewportWidth(pageLabel, viewportWidth, "pageLabel")
    assertWithinViewportWidth(prevBtn, viewportWidth, "prevBtn")
    assertWithinViewportWidth(nextBtn, viewportWidth, "nextBtn")

    assertNoOverlap(zoomIn.rectInDp(), theme0.rectInDp(), "zoomIn", "theme0")
    assertNoOverlap(pageLabel.rectInDp(), prevBtn.rectInDp(), "pageLabel", "prevBtn")
    assertNoOverlap(pageLabel.rectInDp(), nextBtn.rectInDp(), "pageLabel", "nextBtn")
    assertNoOverlap(prevBtn.rectInDp(), nextBtn.rectInDp(), "prevBtn", "nextBtn")
  }

  @Test
  fun `nursing header with admin controls stays within 320dp without overlapping icons at 2x font scale`() {
    val viewportWidth = 320.dp
    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        MyApplicationTheme(darkTheme = false, dynamicColor = false) {
          Box(modifier = Modifier.width(viewportWidth)) {
            NursingHeader(
              title = "Nursing Library",
              subtitle = "Home",
              onSearchClick = {},
              onNotificationClick = {},
              unreadNotificationCount = 12,
              onAdminToggle = {},
              isAdminActive = true,
              onAuthClick = {},
              currentUserName = "Dr. Rajeshwari",
              currentUserRole = UserRole.ADMIN
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    val searchBtn = composeTestRule.onNodeWithTag("header_search_button").assertIsDisplayed()
    val notifBtn = composeTestRule.onNodeWithTag("header_notification_button").assertIsDisplayed()
    val adminBtn = composeTestRule.onNodeWithTag("header_admin_button").assertIsDisplayed()
    val authBtn = composeTestRule.onNodeWithTag("header_auth_button").assertIsDisplayed()

    assertWithinViewportWidth(searchBtn, viewportWidth, "header_search_button")
    assertWithinViewportWidth(notifBtn, viewportWidth, "header_notification_button")
    assertWithinViewportWidth(adminBtn, viewportWidth, "header_admin_button")
    assertWithinViewportWidth(authBtn, viewportWidth, "header_auth_button")

    assertNoOverlap(searchBtn.rectInDp(), notifBtn.rectInDp(), "searchBtn", "notifBtn")
    assertNoOverlap(notifBtn.rectInDp(), adminBtn.rectInDp(), "notifBtn", "adminBtn")
    assertNoOverlap(adminBtn.rectInDp(), authBtn.rectInDp(), "adminBtn", "authBtn")
  }

  @Test
  fun `home profile notifications and book detail render within 320dp at 2x font scale without overflow`() = runTest {
    val repo = NursingRepository(
      useCloudBackend = false,
      initialUsers = listOf(adminUser, studentUser)
    )
    assertTrue(repo.login(studentUser.email, "StudentPass123!").isSuccess)
    val vm = NursingViewModel(repository = repo)
    val viewportWidth = 320.dp
    val firstBookId = vm.books.value.firstOrNull()?.id

    var activeScreen by mutableStateOf("HOME")

    composeTestRule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        MyApplicationTheme(darkTheme = activeScreen != "NOTIF", dynamicColor = false) {
          Box(modifier = Modifier.width(viewportWidth).fillMaxHeight()) {
            when (activeScreen) {
              "HOME" -> HomeScreen(
                viewModel = vm,
                onNavigateToTab = {},
                onOpenBook = {},
                onOpenCategory = {},
                onStartQuiz = {},
                onOpenProcedure = {},
                onOpenSearch = {},
                onOpenCompetitiveBooks = {},
                onOpenQuestionPapers = {},
                onOpenSyllabus = {}
              )
              "PROFILE" -> ProfileScreen(
                viewModel = vm,
                onOpenBook = {},
                onOpenAdmin = {}
              )
              "NOTIF" -> NotificationHistoryScreen(
                viewModel = vm,
                onBackClick = {},
                onOpenSettings = {}
              )
              "BOOK_DETAIL" -> if (firstBookId != null) {
                BookDetailScreen(
                  bookId = firstBookId,
                  viewModel = vm,
                  onBackClick = {},
                  onReadBook = {}
                )
              }
            }
          }
        }
      }
    }

    // 1. HomeScreen
    composeTestRule.waitForIdle()
    val homeList = composeTestRule.onNodeWithTag("home_feed_list").assertIsDisplayed()
    assertWithinViewportWidth(homeList, viewportWidth, "home_feed_list")

    // 2. ProfileScreen
    activeScreen = "PROFILE"
    composeTestRule.waitForIdle()
    val profileList = composeTestRule.onNodeWithTag("profile_lazy_column").assertIsDisplayed()
    assertWithinViewportWidth(profileList, viewportWidth, "profile_lazy_column")
    val editProfileBtn = composeTestRule.onNodeWithTag("profile_edit_profile_btn")
      .performScrollTo()
      .assertIsDisplayed()
    assertWithinViewportWidth(editProfileBtn, viewportWidth, "profile_edit_profile_btn")

    // 3. NotificationHistoryScreen
    activeScreen = "NOTIF"
    composeTestRule.waitForIdle()
    val notifList = composeTestRule.onNodeWithTag("notifications_history_list").assertIsDisplayed()
    assertWithinViewportWidth(notifList, viewportWidth, "notifications_history_list")

    // 4. BookDetailScreen
    if (firstBookId != null) {
      activeScreen = "BOOK_DETAIL"
      composeTestRule.waitForIdle()
      val detailList = composeTestRule.onNodeWithTag("book_detail_list").assertIsDisplayed()
      assertWithinViewportWidth(detailList, viewportWidth, "book_detail_list")
    }
  }
}
