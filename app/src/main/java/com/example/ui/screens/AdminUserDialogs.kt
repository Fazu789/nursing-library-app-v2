package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.ui.theme.*

@Composable
fun UserProfileDetailsDialog(
  user: UserAccount,
  isSelf: Boolean,
  isProtectedAdmin: Boolean,
  onDismiss: () -> Unit,
  onManageRole: () -> Unit,
  onToggleStatus: () -> Unit,
  onDeleteAccount: () -> Unit
) {
  Dialog(onDismissRequest = onDismiss) {
    Card(
      modifier = Modifier
        .fillMaxWidth()
        .testTag("user_details_dialog"),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      Column(
        modifier = Modifier
          .padding(18.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Box(
            modifier = Modifier
              .size(48.dp)
              .clip(CircleShape)
              .background(Color(user.role.badgeColorHex).copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
          ) {
            Text(
              text = user.fullName.ifBlank { user.email }.take(1).uppercase(),
              fontWeight = FontWeight.Bold,
              color = Color(user.role.badgeColorHex),
              fontSize = 20.sp
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = user.fullName.ifBlank { "Unnamed User" },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = NavyDarkText
            )
            Text(
              text = user.email,
              style = MaterialTheme.typography.bodySmall,
              color = SlateMutedText
            )
            Row(
              modifier = Modifier.padding(top = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Surface(
                color = Color(user.role.badgeColorHex),
                shape = RoundedCornerShape(4.dp)
              ) {
                Text(
                  text = user.role.label,
                  color = Color.White,
                  fontSize = 10.sp,
                  fontWeight = FontWeight.Bold,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
              }
              Surface(
                color = if (user.isActive) SageAccent.copy(alpha = 0.15f) else RoseAlert.copy(alpha = 0.15f),
                shape = RoundedCornerShape(4.dp)
              ) {
                Text(
                  text = if (user.isActive) "Active" else "Disabled",
                  color = if (user.isActive) SageAccent else RoseAlert,
                  fontSize = 10.sp,
                  fontWeight = FontWeight.Bold,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
              }
            }
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("close_user_details_btn")
          ) {
            Icon(Icons.Default.Close, contentDescription = "Close user details")
          }
        }

        if (isSelf || isProtectedAdmin) {
          Surface(
            color = AmberAlert.copy(alpha = 0.12f),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.Shield, contentDescription = null, tint = AmberAlert, modifier = Modifier.size(18.dp))
              Text(
                text = if (isSelf) {
                  "This is your active administrator account. Self-disable and self-delete are blocked."
                } else {
                  "Protected Administrator account. Direct enable/disable and deletion are blocked."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
              )
            }
          }
        }

        Surface(
          color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            UserDetailRow("User ID", user.id)
            UserDetailRow("Course", user.course.ifBlank { "Not specified" })
            UserDetailRow("Semester / Year", user.semesterOrYear.toString())
            UserDetailRow("Institution", user.institution.ifBlank { "Not specified" })
            UserDetailRow(
              "Registered",
              user.registrationDateTime.ifBlank { user.joinedDate.ifBlank { "Recorded in Firestore" } }
            )
            UserDetailRow("Bookmarked Books", user.bookmarkedBookIds.size.toString())
            UserDetailRow("Saved Papers", user.savedPaperIds.size.toString())
            UserDetailRow("Saved Materials", user.savedMaterialIds.size.toString())
            UserDetailRow("Solved MCQs", user.solvedMcqCount.toString())
            UserDetailRow("Study Streak", "${user.studyStreakDays} days")
            UserDetailRow("Hours Logged", String.format(java.util.Locale.US, "%.1f hrs", user.hoursLogged))
          }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Button(
              onClick = onManageRole,
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("details_manage_role_btn")
            ) {
              Text("Manage Role", fontWeight = FontWeight.Bold)
            }

            val canToggle = !isSelf && !isProtectedAdmin && user.role != UserRole.ADMIN
            OutlinedButton(
              enabled = canToggle,
              onClick = onToggleStatus,
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("details_toggle_status_btn")
            ) {
              Text(
                text = if (user.isActive) "Disable" else "Enable",
                color = if (!canToggle) {
                  MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                } else if (user.isActive) {
                  RoseAlert
                } else {
                  SageAccent
                },
                fontWeight = FontWeight.Bold
              )
            }
          }

          val canDelete = !isSelf && !isProtectedAdmin && user.role != UserRole.ADMIN
          OutlinedButton(
            enabled = canDelete,
            onClick = onDeleteAccount,
            border = BorderStroke(
              1.dp,
              if (canDelete) RoseAlert.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("details_delete_user_btn")
          ) {
            Icon(
              Icons.Default.DeleteForever,
              contentDescription = null,
              tint = if (canDelete) RoseAlert else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
              modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = if (canDelete) "Delete Account Permanently" else "Protected From Deletion",
              color = if (canDelete) RoseAlert else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
              fontWeight = FontWeight.Bold
            )
          }
        }
      }
    }
  }
}

@Composable
private fun UserDetailRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.Top
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = SlateMutedText,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.padding(end = 12.dp)
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurface,
      fontWeight = FontWeight.Medium
    )
  }
}

@Composable
fun ConfirmUserStatusDialog(
  user: UserAccount,
  enableAccount: Boolean,
  isBackendConfigured: Boolean,
  isSubmitting: Boolean,
  errorMessage: String?,
  onDismiss: () -> Unit,
  onConfirm: () -> Unit
) {
  AlertDialog(
    onDismissRequest = { if (!isSubmitting) onDismiss() },
    modifier = Modifier.testTag("confirm_user_status_dialog"),
    icon = {
      Icon(
        imageVector = if (enableAccount) Icons.Default.CheckCircle else Icons.Default.Block,
        contentDescription = null,
        tint = if (enableAccount) SageAccent else RoseAlert
      )
    },
    title = {
      Text(if (enableAccount) "Enable Account?" else "Disable Account?")
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = if (enableAccount) {
            "Restore access for ${user.fullName} (${user.email})? They will be able to sign in and access Nursing Library again."
          } else {
            "Disable ${user.fullName} (${user.email})? Active sessions are revoked immediately and sign-in is blocked until re-enabled."
          }
        )
        if (!isBackendConfigured && !enableAccount) {
          Surface(
            color = AmberAlert.copy(alpha = 0.12f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = "Note: Enforced immediately via Firestore rules and real-time session revocation. Deploy user-admin-worker to also disable the account inside Firebase Authentication.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.padding(8.dp)
            )
          }
        }
        if (!errorMessage.isNullOrBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().testTag("confirm_user_status_error")
          ) {
            Text(
              text = errorMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(8.dp)
            )
          }
        }
      }
    },
    confirmButton = {
      Button(
        enabled = !isSubmitting,
        onClick = onConfirm,
        colors = ButtonDefaults.buttonColors(
          containerColor = if (enableAccount) SageAccent else RoseAlert
        ),
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("confirm_user_status_btn")
      ) {
        if (isSubmitting) {
          CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
          Spacer(modifier = Modifier.width(6.dp))
          Text("Updating...")
        } else {
          Text(if (enableAccount) "Enable Account" else "Disable Account")
        }
      }
    },
    dismissButton = {
      TextButton(
        enabled = !isSubmitting,
        onClick = onDismiss,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
      ) {
        Text("Cancel")
      }
    }
  )
}

@Composable
fun ConfirmDeleteUserDialog(
  user: UserAccount,
  isBackendConfigured: Boolean,
  isDeleting: Boolean,
  errorMessage: String?,
  onDismiss: () -> Unit,
  onConfirmDelete: () -> Unit
) {
  var confirmText by remember(user.id) { mutableStateOf("") }
  val canConfirm = !isDeleting && confirmText.trim().equals("DELETE", ignoreCase = true)

  Dialog(
    onDismissRequest = { if (!isDeleting) onDismiss() },
    properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 24.dp)
        .widthIn(max = 480.dp)
        .testTag("confirm_delete_user_dialog"),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      Column(
        modifier = Modifier
          .padding(18.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(Icons.Default.DeleteForever, contentDescription = null, tint = RoseAlert)
          Text(
            text = "Delete User Account Permanently?",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
          )
        }
        Text(
          text = "This permanently deletes ${user.fullName} (${user.email}) from Firebase Authentication and removes their profile and private notification records. Published books, research papers, PYQs, syllabus, and shared resources are NEVER deleted.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!isBackendConfigured) {
          Surface(
            color = AmberAlert.copy(alpha = 0.14f),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, AmberAlert.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth().testTag("delete_backend_missing_warning")
          ) {
            Text(
              text = "Backend not deployed: Deploy user-admin-worker first so Firebase Authentication and Firestore records are deleted together safely. Partial client-only deletion is disabled.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.padding(10.dp)
            )
          }
        }
        Text(
          text = "Type DELETE to confirm",
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface
        )
        OutlinedTextField(
          value = confirmText,
          onValueChange = { confirmText = it },
          placeholder = { Text("DELETE") },
          singleLine = true,
          enabled = !isDeleting,
          modifier = Modifier.fillMaxWidth().testTag("confirm_delete_user_input")
        )
        if (!errorMessage.isNullOrBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().testTag("confirm_delete_user_error")
          ) {
            Text(
              text = errorMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(10.dp)
            )
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
          verticalAlignment = Alignment.CenterVertically
        ) {
          TextButton(
            enabled = !isDeleting,
            onClick = onDismiss,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          ) {
            Text("Cancel")
          }
          Spacer(modifier = Modifier.width(8.dp))
          Button(
            enabled = canConfirm,
            onClick = onConfirmDelete,
            colors = ButtonDefaults.buttonColors(containerColor = RoseAlert),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("confirm_delete_user_btn")
          ) {
            if (isDeleting) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
              Spacer(modifier = Modifier.width(6.dp))
              Text("Deleting...")
            } else {
              Text("Delete Permanently")
            }
          }
        }
      }
    }
  }
}
