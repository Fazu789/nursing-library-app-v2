package com.example

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.NursingRepository
import com.example.ui.MainTab
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.screens.ComingSoonScreen
import com.example.ui.screens.ComingSoonSection
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ComingSoonBannerRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `all three Coming Soon banner drawables are bundled offline with exact 3 to 1 aspect ratio`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bannerIds = listOf(
      R.drawable.coming_soon_research_papers,
      R.drawable.coming_soon_clinical_skills,
      R.drawable.coming_soon_syllabus
    )

    bannerIds.forEach { resId ->
      val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeResource(context.resources, resId, opts)
      assertTrue("Banner resource $resId must decode offline with positive width", opts.outWidth > 0)
      assertTrue("Banner resource $resId must decode offline with positive height", opts.outHeight > 0)
      val ratio = opts.outWidth.toFloat() / opts.outHeight.toFloat()
      assertEquals("Banner resource $resId must preserve original 3:1 aspect ratio", 3.0f, ratio, 0.02f)
    }
  }

  @Test
  fun `tapping Clinical Skills, Research Papers, and Syllabus on Home open live screens`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(viewModel.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        NursingLibraryApp(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    // 1. Clinical Skills card on Home -> Live Clinical Skills Video Library tab
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_explore_clinical"))
    composeTestRule.onNodeWithTag("home_explore_clinical").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(MainTab.CLINICAL_STUDY, viewModel.currentTab.value)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    composeTestRule.onNodeWithTag("clinical_skills_home_screen").assertIsDisplayed()
    viewModel.selectTab(MainTab.HOME)
    composeTestRule.waitForIdle()

    // 2. Research Papers card on Home -> Live ResearchScreen tab
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_explore_research"))
    composeTestRule.onNodeWithTag("home_explore_research").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(MainTab.RESEARCH, viewModel.currentTab.value)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    composeTestRule.onNodeWithTag("research_search_field").assertIsDisplayed()
    viewModel.selectTab(MainTab.HOME)
    composeTestRule.waitForIdle()

    // 3. Syllabus card on Home -> Live SyllabusMainScreen
    composeTestRule.onNodeWithTag("home_feed_list")
      .performScrollToNode(hasTestTag("home_explore_syllabus"))
    composeTestRule.onNodeWithTag("home_explore_syllabus").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Syllabus, viewModel.currentDestination.value)
    composeTestRule.onNodeWithTag("syllabus_main_list").assertIsDisplayed()
    composeTestRule.onNodeWithTag("syllabus_back_btn").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
  }

  @Test
  fun `bottom navigation Clinical, Research, and Library tabs open live screens`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = false) {
        NursingLibraryApp(viewModel = viewModel)
      }
    }
    composeTestRule.waitForIdle()

    // Tap Clinical bottom nav tab -> Live Clinical Skills Video Library
    composeTestRule.onNodeWithTag("nav_tab_CLINICAL_STUDY").performClick()
    composeTestRule.waitForIdle()
    assertEquals(MainTab.CLINICAL_STUDY, viewModel.currentTab.value)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    composeTestRule.onNodeWithTag("clinical_skills_home_screen").assertIsDisplayed()

    // Tap Research bottom nav tab -> Live Research Papers screen
    composeTestRule.onNodeWithTag("nav_tab_RESEARCH").performClick()
    composeTestRule.waitForIdle()
    assertEquals(MainTab.RESEARCH, viewModel.currentTab.value)
    composeTestRule.onNodeWithTag("research_search_field").assertIsDisplayed()

    // Verify Books Catalog (Library) tab still works normally
    composeTestRule.onNodeWithTag("nav_tab_LIBRARY").performClick()
    composeTestRule.waitForIdle()
    assertEquals(MainTab.LIBRARY, viewModel.currentTab.value)
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)
    composeTestRule.onNodeWithTag("coming_soon_banner_clinical_skills").assertDoesNotExist()
  }

  @Test
  fun `ComingSoonScreen preserves exact aspect ratio in both Light and Dark modes without distortion`() {
    val darkModeState = androidx.compose.runtime.mutableStateOf(false)
    val sectionState = androidx.compose.runtime.mutableStateOf(ComingSoonSection.RESEARCH_PAPERS)
    var backCount = 0

    composeTestRule.setContent {
      MyApplicationTheme(darkTheme = darkModeState.value) {
        ComingSoonScreen(
          section = sectionState.value,
          onBackClick = { backCount++ }
        )
      }
    }

    listOf(false, true).forEach { isDark ->
      ComingSoonSection.values().forEach { section ->
        darkModeState.value = isDark
        sectionState.value = section
        composeTestRule.waitForIdle()

        val bannerNode = composeTestRule
          .onNodeWithTag("coming_soon_banner_${section.testTagSuffix}")
          .assertIsDisplayed()
        val bounds = bannerNode.fetchSemanticsNode().boundsInRoot
        assertTrue("Banner rendered width must be positive", bounds.width > 0f)
        assertTrue("Banner rendered height must be positive", bounds.height > 0f)
        val renderedRatio = bounds.width / bounds.height
        assertTrue(
          "Rendered banner aspect ratio ($renderedRatio) for ${section.name} (dark=$isDark) must preserve 3:1 ratio",
          abs(renderedRatio - 3.0f) < 0.1f
        )

        val beforeBack = backCount
        composeTestRule.onNodeWithTag("coming_soon_back_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals("Back button must invoke onBackClick", beforeBack + 1, backCount)
      }
    }
  }

  @Test
  fun `ComingSoon banners are blocked when unauthenticated and accessible to Students, Teachers, and Admins without extra permissions`() {
    val repo = NursingRepository(useCloudBackend = false, initialUsers = TestFixtures.defaultTestUsers)
    val viewModel = NursingViewModel(repo)

    // Unauthenticated users cannot navigate to protected ComingSoon screens
    viewModel.navigateTo(ScreenDestination.ComingSoon(ComingSoonSection.RESEARCH_PAPERS))
    assertEquals(ScreenDestination.Main, viewModel.currentDestination.value)

    // Student
    assertTrue(repo.login(TestFixtures.testStudent.email, "studentPass123").isSuccess)
    viewModel.navigateTo(ScreenDestination.ComingSoon(ComingSoonSection.CLINICAL_SKILLS))
    assertEquals(ScreenDestination.ComingSoon(ComingSoonSection.CLINICAL_SKILLS), viewModel.currentDestination.value)
    assertTrue(viewModel.navigateBack())

    // Teacher
    repo.logout()
    assertTrue(repo.login(TestFixtures.testTeacher.email, "teacherPass123").isSuccess)
    viewModel.navigateTo(ScreenDestination.ComingSoon(ComingSoonSection.SYLLABUS))
    assertEquals(ScreenDestination.ComingSoon(ComingSoonSection.SYLLABUS), viewModel.currentDestination.value)
    assertTrue(viewModel.navigateBack())

    // Admin
    repo.logout()
    assertTrue(repo.login(TestFixtures.testAdmin.email, "adminPass123").isSuccess)
    viewModel.navigateTo(ScreenDestination.ComingSoon(ComingSoonSection.RESEARCH_PAPERS))
    assertEquals(ScreenDestination.ComingSoon(ComingSoonSection.RESEARCH_PAPERS), viewModel.currentDestination.value)
    assertTrue(viewModel.navigateBack())
  }
}
