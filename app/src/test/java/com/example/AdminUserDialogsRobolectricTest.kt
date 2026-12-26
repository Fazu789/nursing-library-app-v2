package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.screens.ConfirmDeleteUserDialog
import com.example.ui.screens.UserProfileDetailsDialog
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class AdminUserDialogsRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `delete user dialog requires DELETE shows backend warning and preserves error state`() {
    val target = UserAccount(
      id = "student_err_1",
      fullName = "Error Test Student",
      email = "err@nursinglibrary.org",
      course = "B.Sc. Nursing",
      semesterOrYear = 1,
      institution = "Test College",
      role = UserRole.STUDENT,
      isActive = true
    )
    var deleteInvoked = false

    composeTestRule.setContent {
      MyApplicationTheme {
        ConfirmDeleteUserDialog(
          user = target,
          isBackendConfigured = false,
          isDeleting = false,
          errorMessage = "Backend delete failed",
          onDismiss = {},
          onConfirmDelete = { deleteInvoked = true }
        )
      }
    }

    composeTestRule.onNodeWithTag("confirm_delete_user_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("delete_backend_missing_warning").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_delete_user_error").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_delete_user_btn").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("confirm_delete_user_input").performTextInput("DELETE")
    composeTestRule.onNodeWithTag("confirm_delete_user_btn").assertIsEnabled().performClick()
    assertTrue(deleteInvoked)
  }

  @Test
  fun `profile details dialog disables destructive actions for self and privileged admins`() {
    composeTestRule.setContent {
      MyApplicationTheme {
        UserProfileDetailsDialog(
          user = TestFixtures.testAdmin,
          isSelf = true,
          isProtectedAdmin = true,
          onDismiss = {},
          onManageRole = {},
          onToggleStatus = {},
          onDeleteAccount = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("user_details_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("details_toggle_status_btn").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("details_delete_user_btn").assertIsNotEnabled()
  }
}
