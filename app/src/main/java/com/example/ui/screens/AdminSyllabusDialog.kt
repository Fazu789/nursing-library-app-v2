package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.DriveAccessibilityResult
import com.example.data.GoogleDriveLinkHelper
import com.example.data.PdfVerificationStatus
import com.example.data.ResearchPdfHelper
import com.example.data.SyllabusInput
import com.example.data.model.NursingCategory
import com.example.data.model.SyllabusConstants
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType
import com.example.data.model.SyllabusProvenance
import com.example.data.model.SyllabusStatus
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminSyllabusDialog(
  existingEntry: SyllabusEntry?,
  onSaveEntry: suspend (SyllabusInput) -> Result<SyllabusEntry>,
  onSaved: (SyllabusEntry, Boolean) -> Unit,
  onDismiss: () -> Unit,
  categories: List<NursingCategory> = emptyList(),
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult = {
    GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(it)
  }
) {
  val scope = rememberCoroutineScope()
  val isEdit = existingEntry != null

  var programme by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.programme ?: SyllabusProgrammeType.BSC)
  }
  var selectedSemesters by remember(existingEntry?.id) {
    mutableStateOf(
      existingEntry?.effectiveSemesters?.toSet()?.ifEmpty { setOf(existingEntry.semester ?: 1) } ?: setOf(1)
    )
  }
  var multiSemesterMode by remember(existingEntry?.id) {
    mutableStateOf((existingEntry?.effectiveSemesters?.size ?: 0) > 1)
  }
  var academicYear by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.academicYear ?: 1)
  }
  var specialty by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.specialty ?: "")
  }
  var mscSpecMenuExpanded by remember { mutableStateOf(false) }
  var termLabel by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.termLabel ?: "")
  }
  var course by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.course ?: "")
  }
  var university by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.university ?: "")
  }
  var academicSession by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.academicSession ?: "")
  }
  var subject by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.subject ?: "")
  }
  var subjectMenuExpanded by remember { mutableStateOf(false) }
  var provenance by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.provenance ?: SyllabusProvenance.UNSPECIFIED)
  }
  var language by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.language ?: "English")
  }
  var title by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.title ?: "")
  }
  var description by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.description ?: "")
  }
  var pdfUrl by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.sourceUrl ?: existingEntry?.pdfUrl ?: "")
  }
  var status by remember(existingEntry?.id) {
    mutableStateOf(existingEntry?.status ?: SyllabusStatus.DRAFT)
  }

  var isSaving by remember { mutableStateOf(false) }
  var isVerifyingDrive by remember { mutableStateOf(false) }
  var liveDriveCheck by remember(existingEntry?.id) { mutableStateOf<DriveAccessibilityResult?>(null) }
  var validationError by remember { mutableStateOf<String?>(null) }

  val parsedDrive = remember(pdfUrl) { GoogleDriveLinkHelper.parseGoogleDriveLink(pdfUrl) }
  val looksLikeDrive = remember(pdfUrl) {
    pdfUrl.contains("drive.google.com", ignoreCase = true) ||
      pdfUrl.contains("drive.usercontent.google.com", ignoreCase = true) ||
      pdfUrl.contains("docs.google.com", ignoreCase = true)
  }
  val matchingLiveCheck = liveDriveCheck?.takeIf {
    parsedDrive.isValidFormat && it.driveFileId == parsedDrive.driveFileId
  }
  val effectiveVerificationStatus = when {
    pdfUrl.isBlank() -> PdfVerificationStatus.UNVERIFIED
    looksLikeDrive && !parsedDrive.isValidFormat -> PdfVerificationStatus.INVALID_LINK
    isVerifyingDrive -> PdfVerificationStatus.ACCESSIBILITY_PENDING
    matchingLiveCheck != null -> matchingLiveCheck.status
    parsedDrive.isValidFormat -> {
      if (existingEntry != null && existingEntry.driveFileId == parsedDrive.driveFileId) {
        existingEntry.verificationStatus
      } else {
        PdfVerificationStatus.LINK_FORMAT_VALID
      }
    }
    else -> PdfVerificationStatus.UNVERIFIED
  }

  val pdfUrlValidation = remember(pdfUrl) {
    ResearchPdfHelper.validateCloudPdfUrl(pdfUrl)
  }
  val pdfUrlIsDirect = remember(pdfUrl) {
    pdfUrl.isNotBlank() && (
      ResearchPdfHelper.isLikelyDirectPdfUrl(pdfUrl) ||
        ResearchPdfHelper.isGoogleDriveDownloadUrl(pdfUrl) ||
        parsedDrive.isValidFormat
      )
  }

  Dialog(
    onDismissRequest = { if (!isSaving) onDismiss() },
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.94f)
        .widthIn(max = 560.dp)
        .heightIn(max = 680.dp)
        .testTag("admin_syllabus_dialog"),
      shape = RoundedCornerShape(18.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        // Header
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
          ) {
            Icon(
              imageVector = Icons.Default.School,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary
            )
            Column {
              Text(
                text = if (isEdit) "Edit Syllabus Entry" else "Add Syllabus Entry",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Stored in Cloud Firestore (/syllabus)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
          IconButton(
            enabled = !isSaving,
            onClick = onDismiss,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(Icons.Default.Close, contentDescription = "Close dialog")
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          // Programme selector
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "Nursing Programme *",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              SyllabusProgrammeType.values().forEach { option ->
                FilterChip(
                  selected = programme == option,
                  onClick = {
                    if (!isSaving) {
                      programme = option
                      validationError = null
                      if (option == SyllabusProgrammeType.MSC && specialty.isBlank()) {
                        specialty = SyllabusConstants.MSC_RECOGNIZED_SPECIALTIES.first()
                      }
                    }
                  },
                  label = { Text(option.label, style = MaterialTheme.typography.labelMedium) },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_syllabus_prog_${option.name}")
                )
              }
            }
          }

          // Programme-specific structure fields
          when (programme) {
            SyllabusProgrammeType.BSC -> {
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Text(
                    text = if (multiSemesterMode) "Semesters (Select 1–8) *" else "Semester (1 to 8) *",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                  )
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                      text = "Multi-Sem",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Switch(
                      checked = multiSemesterMode,
                      onCheckedChange = { enabled ->
                        multiSemesterMode = enabled
                        if (!enabled && selectedSemesters.size > 1) {
                          selectedSemesters = setOf(selectedSemesters.min())
                        }
                      },
                      modifier = Modifier.testTag("admin_syllabus_multi_sem_toggle")
                    )
                  }
                }
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  (1..8).forEach { sem ->
                    val isSelected = selectedSemesters.contains(sem)
                    FilterChip(
                      selected = isSelected,
                      onClick = {
                        if (!isSaving) {
                          selectedSemesters = if (multiSemesterMode) {
                            if (isSelected) {
                              if (selectedSemesters.size > 1) selectedSemesters - sem else selectedSemesters
                            } else {
                              selectedSemesters + sem
                            }
                          } else {
                            setOf(sem)
                          }
                          validationError = null
                        }
                      },
                      label = { Text("Sem $sem", style = MaterialTheme.typography.labelMedium) },
                      modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("admin_syllabus_sem_$sem")
                    )
                  }
                }
              }
            }

            SyllabusProgrammeType.MSC -> {
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                  text = "Academic Year *",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  listOf(1 to "First Year", 2 to "Second Year").forEach { (yr, label) ->
                    FilterChip(
                      selected = academicYear == yr,
                      onClick = {
                        if (!isSaving) {
                          academicYear = yr
                          validationError = null
                        }
                      },
                      label = { Text(label) },
                      modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("admin_syllabus_year_$yr")
                    )
                  }
                }
              }

              ExposedDropdownMenuBox(
                expanded = mscSpecMenuExpanded,
                onExpandedChange = { mscSpecMenuExpanded = it },
                modifier = Modifier.fillMaxWidth()
              ) {
                OutlinedTextField(
                  value = specialty,
                  onValueChange = { specialty = it; validationError = null },
                  label = { Text("M.Sc. Specialization (optional)") },
                  placeholder = { Text("e.g., Medical-Surgical Nursing") },
                  trailingIcon = {
                    IconButton(
                      onClick = { mscSpecMenuExpanded = !mscSpecMenuExpanded },
                      modifier = Modifier.testTag("admin_syllabus_specialty_dropdown_btn")
                    ) {
                      Icon(
                        imageVector = if (mscSpecMenuExpanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                        contentDescription = "Select Specialization"
                      )
                    }
                  },
                  modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryEditable, enabled = true)
                    .fillMaxWidth()
                    .testTag("admin_syllabus_specialty_input"),
                  singleLine = true
                )
                ExposedDropdownMenu(
                  expanded = mscSpecMenuExpanded,
                  onDismissRequest = { mscSpecMenuExpanded = false },
                  modifier = Modifier.heightIn(max = 260.dp)
                ) {
                  SyllabusConstants.MSC_RECOGNIZED_SPECIALTIES.forEach { spec ->
                    DropdownMenuItem(
                      text = { Text(spec, style = MaterialTheme.typography.bodySmall) },
                      onClick = {
                        specialty = spec
                        mscSpecMenuExpanded = false
                      }
                    )
                  }
                }
              }
            }

            SyllabusProgrammeType.NP -> {
              OutlinedTextField(
                value = specialty,
                onValueChange = { specialty = it; validationError = null },
                label = { Text("Specialty / Programme Name *") },
                placeholder = { Text("Enter institution-configured specialty or track") },
                supportingText = {
                  Text("Configurable structure for institutional or specialty tracks.")
                },
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("admin_syllabus_specialty_input"),
                singleLine = true
              )

              OutlinedTextField(
                value = termLabel,
                onValueChange = { termLabel = it; validationError = null },
                label = { Text("Year / Term / Level (optional)") },
                placeholder = { Text("e.g., Year 1, Term 2, Core Module") },
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("admin_syllabus_term_input"),
                singleLine = true
              )
            }
          }

          OutlinedTextField(
            value = title,
            onValueChange = { title = it; validationError = null },
            label = { Text("Syllabus Title *") },
            placeholder = { Text("e.g., Applied Anatomy & Physiology Syllabus") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_syllabus_title_input"),
            singleLine = false,
            maxLines = 2
          )

          OutlinedTextField(
            value = course,
            onValueChange = { course = it },
            label = { Text("Course / Programme Label (optional)") },
            placeholder = { Text(programme.label) },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_syllabus_course_input"),
            singleLine = true
          )

          OutlinedTextField(
            value = university,
            onValueChange = { university = it },
            label = { Text("University / Institution (optional)") },
            placeholder = { Text("e.g., INC / RGUHS / MUHS / AIIMS") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_syllabus_university_input"),
            singleLine = true
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            OutlinedTextField(
              value = academicSession,
              onValueChange = { academicSession = it },
              label = { Text("Academic Session") },
              placeholder = { Text("2025–2026") },
              modifier = Modifier
                .weight(1f)
                .testTag("admin_syllabus_session_input"),
              singleLine = true
            )
            OutlinedTextField(
              value = language,
              onValueChange = { language = it },
              label = { Text("Language") },
              placeholder = { Text("English") },
              modifier = Modifier
                .weight(1f)
                .testTag("admin_syllabus_language_input"),
              singleLine = true
            )
          }

          if (categories.isNotEmpty()) {
            ExposedDropdownMenuBox(
              expanded = subjectMenuExpanded,
              onExpandedChange = { subjectMenuExpanded = it },
              modifier = Modifier.fillMaxWidth()
            ) {
              OutlinedTextField(
                value = subject,
                onValueChange = { subject = it },
                label = { Text("Subject / INC Category (optional)") },
                placeholder = { Text("e.g., Nursing Foundation I and II") },
                trailingIcon = {
                  IconButton(
                    onClick = { subjectMenuExpanded = !subjectMenuExpanded },
                    modifier = Modifier.testTag("admin_syllabus_subject_dropdown_btn")
                  ) {
                    Icon(
                      imageVector = if (subjectMenuExpanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                      contentDescription = "Select INC Subject"
                    )
                  }
                },
                modifier = Modifier
                  .menuAnchor(MenuAnchorType.PrimaryEditable, enabled = true)
                  .fillMaxWidth()
                  .testTag("admin_syllabus_subject_input"),
                singleLine = true
              )
              ExposedDropdownMenu(
                expanded = subjectMenuExpanded,
                onDismissRequest = { subjectMenuExpanded = false },
                modifier = Modifier.heightIn(max = 240.dp)
              ) {
                categories.forEach { cat ->
                  DropdownMenuItem(
                    text = { Text(cat.name, style = MaterialTheme.typography.bodySmall) },
                    onClick = {
                      subject = cat.name
                      subjectMenuExpanded = false
                    }
                  )
                }
              }
            }
          } else {
            OutlinedTextField(
              value = subject,
              onValueChange = { subject = it },
              label = { Text("Subject / Category (optional)") },
              placeholder = { Text("e.g., Applied Anatomy & Physiology") },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_syllabus_subject_input"),
              singleLine = true
            )
          }

          // Provenance selector — never auto-labels as official without admin selection
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "Syllabus Source / Provenance",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = "Explicitly mark whether this PDF is an official INC syllabus, university-specific syllabus, or unofficial study outline.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              SyllabusProvenance.values().forEach { option ->
                FilterChip(
                  selected = provenance == option,
                  onClick = { if (!isSaving) provenance = option },
                  label = { Text(option.label) },
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("admin_syllabus_provenance_${option.name}")
                )
              }
            }
          }

          OutlinedTextField(
            value = description,
            onValueChange = { description = it; validationError = null },
            label = { Text("Syllabus Description (optional)") },
            placeholder = { Text("Optional summary of units, hours, or curriculum notes...") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_syllabus_description_input"),
            minLines = 2,
            maxLines = 5
          )

          // Google Drive Public PDF Link Card with live accessibility test
          Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            ),
            border = CardDefaults.outlinedCardBorder()
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Text(
                text = "Google Drive Public PDF Link / HTTPS PDF URL",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              OutlinedTextField(
                value = pdfUrl,
                onValueChange = {
                  pdfUrl = it
                  liveDriveCheck = null
                  validationError = null
                },
                label = { Text("Google Drive Share Link or HTTPS PDF URL") },
                placeholder = { Text("https://drive.google.com/file/d/FILE_ID/view?usp=sharing") },
                isError = pdfUrl.isNotBlank() && (
                  (looksLikeDrive && !parsedDrive.isValidFormat) ||
                    (!looksLikeDrive && pdfUrlValidation.isFailure)
                  ),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("admin_syllabus_pdf_url_input"),
                singleLine = true
              )

              if (looksLikeDrive && pdfUrl.isNotBlank()) {
                val badgeColor = when (effectiveVerificationStatus) {
                  PdfVerificationStatus.PDF_VERIFIED -> SageAccent
                  PdfVerificationStatus.LINK_FORMAT_VALID,
                  PdfVerificationStatus.ACCESSIBILITY_PENDING,
                  PdfVerificationStatus.QUOTA_EXCEEDED,
                  PdfVerificationStatus.TEMPORARY_ERROR -> AmberAlert
                  else -> RoseAlert
                }
                Surface(
                  color = badgeColor.copy(alpha = 0.14f),
                  shape = RoundedCornerShape(8.dp),
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_syllabus_drive_status")
                ) {
                  Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                  ) {
                    Text(
                      text = effectiveVerificationStatus.label,
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                      color = badgeColor
                    )
                    Text(
                      text = matchingLiveCheck?.message ?: parsedDrive.message,
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
                      Text(
                        text = "Extracted Drive File ID: ${parsedDrive.driveFileId}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = TealPrimary,
                        modifier = Modifier.testTag("admin_syllabus_drive_file_id_label")
                      )
                    }
                  }
                }
              } else {
                val pdfHintText: String
                val pdfHintColor: Color
                when {
                  pdfUrl.isBlank() -> {
                    pdfHintText = "Paste a public Google Drive PDF share link or direct HTTPS PDF URL for in-app reading and offline download."
                    pdfHintColor = MaterialTheme.colorScheme.onSurfaceVariant
                  }
                  pdfUrlValidation.isFailure -> {
                    pdfHintText = pdfUrlValidation.exceptionOrNull()?.message ?: "Invalid PDF URL."
                    pdfHintColor = MaterialTheme.colorScheme.error
                  }
                  !pdfUrlIsDirect -> {
                    pdfHintText = "Valid HTTPS URL. Ensure it serves raw PDF bytes for in-app reading and offline download."
                    pdfHintColor = AmberAlert
                  }
                  else -> {
                    pdfHintText = "Valid HTTPS PDF link — Read PDF and Download PDF will be enabled for Students and Teachers."
                    pdfHintColor = SageAccent
                  }
                }
                Text(
                  text = pdfHintText,
                  style = MaterialTheme.typography.labelSmall,
                  color = pdfHintColor,
                  modifier = Modifier.testTag("admin_syllabus_pdf_url_hint")
                )
              }

              OutlinedButton(
                onClick = {
                  if (isVerifyingDrive) return@OutlinedButton
                  if (parsedDrive.isValidFormat) {
                    isVerifyingDrive = true
                    val urlToVerify = pdfUrl
                    scope.launch {
                      try {
                        val res = GoogleDriveLinkHelper.runSafeDriveVerification(urlToVerify) {
                          onVerifyDriveLink(it)
                        }
                        liveDriveCheck = res
                      } catch (ce: CancellationException) {
                        throw ce
                      } catch (e: Exception) {
                        liveDriveCheck = DriveAccessibilityResult(
                          status = PdfVerificationStatus.ACCESSIBILITY_PENDING,
                          message = "Verification failed: ${e.localizedMessage ?: "Unexpected error. Please retry."}",
                          driveFileId = parsedDrive.driveFileId,
                          normalizedShareUrl = parsedDrive.normalizedShareUrl,
                          directDownloadUrl = parsedDrive.directDownloadUrl,
                          classification = com.example.data.DriveResponseClassification.NETWORK_ERROR
                        )
                      } finally {
                        isVerifyingDrive = false
                      }
                    }
                  }
                },
                enabled = parsedDrive.isValidFormat && !isVerifyingDrive && !isSaving,
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("admin_syllabus_verify_drive_btn"),
                shape = RoundedCornerShape(8.dp)
              ) {
                if (isVerifyingDrive) {
                  CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                  Spacer(modifier = Modifier.width(8.dp))
                  Text("Checking File Accessibility...")
                } else {
                  Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Test & Verify PDF Accessibility")
                }
              }
            }
          }

          // Publication status selector
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "Publication Status",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurface
            )
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
              val stackStatus = maxWidth < 360.dp
              val statusOptions = listOf(
                SyllabusStatus.DRAFT to "Draft (Admin only)",
                SyllabusStatus.PUBLISHED to "Published (Visible to all)"
              )
              if (stackStatus) {
                Column(
                  modifier = Modifier.fillMaxWidth(),
                  verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  statusOptions.forEach { (option, label) ->
                    val selected = status == option
                    Surface(
                      modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("admin_syllabus_status_${option.name}"),
                      shape = RoundedCornerShape(10.dp),
                      color = if (selected) {
                        if (option == SyllabusStatus.PUBLISHED) SageAccent.copy(alpha = 0.14f)
                        else AmberAlert.copy(alpha = 0.14f)
                      } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                      },
                      border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) {
                          if (option == SyllabusStatus.PUBLISHED) SageAccent else AmberAlert
                        } else {
                          MaterialTheme.colorScheme.outlineVariant
                        }
                      ),
                      onClick = { if (!isSaving) status = option }
                    ) {
                      Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                      ) {
                        RadioButton(
                          selected = selected,
                          onClick = { if (!isSaving) status = option }
                        )
                        Text(
                          text = label,
                          style = MaterialTheme.typography.labelMedium,
                          fontWeight = FontWeight.Bold,
                          color = MaterialTheme.colorScheme.onSurface
                        )
                      }
                    }
                  }
                }
              } else {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  statusOptions.forEach { (option, label) ->
                    val selected = status == option
                    Surface(
                      modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("admin_syllabus_status_${option.name}"),
                      shape = RoundedCornerShape(10.dp),
                      color = if (selected) {
                        if (option == SyllabusStatus.PUBLISHED) SageAccent.copy(alpha = 0.14f)
                        else AmberAlert.copy(alpha = 0.14f)
                      } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                      },
                      border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) {
                          if (option == SyllabusStatus.PUBLISHED) SageAccent else AmberAlert
                        } else {
                          MaterialTheme.colorScheme.outlineVariant
                        }
                      ),
                      onClick = { if (!isSaving) status = option }
                    ) {
                      Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                      ) {
                        RadioButton(
                          selected = selected,
                          onClick = { if (!isSaving) status = option }
                        )
                        Text(
                          text = label,
                          style = MaterialTheme.typography.labelSmall,
                          fontWeight = FontWeight.Bold,
                          color = MaterialTheme.colorScheme.onSurface
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }

        validationError?.let { err ->
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 18.dp, vertical = 6.dp)
              .testTag("admin_syllabus_dialog_error")
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp)
              )
              Text(
                text = err,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                fontWeight = FontWeight.SemiBold
              )
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Footer action buttons
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.End,
          verticalAlignment = Alignment.CenterVertically
        ) {
          TextButton(
            enabled = !isSaving,
            onClick = onDismiss,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          ) {
            Text(
              "Cancel",
              maxLines = 2,
              textAlign = TextAlign.Center,
              overflow = TextOverflow.Ellipsis
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
          Button(
            enabled = !isSaving,
            onClick = {
              val sortedSems = if (programme == SyllabusProgrammeType.BSC) {
                selectedSemesters.sorted()
              } else {
                emptyList()
              }
              val input = SyllabusInput(
                id = existingEntry?.id,
                programme = programme,
                semester = sortedSems.firstOrNull(),
                academicYear = if (programme == SyllabusProgrammeType.MSC) academicYear else null,
                specialty = if (programme == SyllabusProgrammeType.BSC) "" else specialty.trim(),
                termLabel = if (programme == SyllabusProgrammeType.NP) termLabel.trim() else "",
                title = title,
                description = description,
                pdfUrl = pdfUrl.trim().ifEmpty { null },
                status = status,
                course = course.trim(),
                university = university.trim(),
                academicSession = academicSession.trim(),
                semesters = sortedSems,
                subject = subject.trim(),
                provenance = provenance,
                language = language.trim().ifBlank { "English" },
                sourceUrl = pdfUrl.trim().ifEmpty { null },
                verificationStatus = effectiveVerificationStatus
              )
              isSaving = true
              validationError = null
              scope.launch {
                val res = try {
                  onSaveEntry(input)
                } finally {
                  isSaving = false
                }
                if (res.isSuccess) {
                  onSaved(res.getOrThrow(), isEdit)
                } else {
                  validationError = res.exceptionOrNull()?.message
                    ?: "Failed to save syllabus entry to Cloud Firestore."
                }
              }
            },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_save_syllabus_btn")
          ) {
            if (isSaving) {
              CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text("Saving...", maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
              Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                if (isEdit) "Save Changes" else "Save Syllabus",
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        }
      }
    }
  }
}
