package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.DriveAccessibilityResult
import com.example.data.GoogleDriveLinkHelper
import com.example.data.PdfVerificationStatus
import com.example.data.ResearchPaperInput
import com.example.data.ResearchPdfHelper
import com.example.data.model.NursingCategory
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.ui.theme.AmberAlert
import com.example.ui.theme.RoseAlert
import com.example.ui.theme.SageAccent
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminResearchPaperDialog(
  existingPaper: ResearchPaper?,
  categories: List<NursingCategory>,
  onSavePaper: suspend (ResearchPaperInput) -> Result<ResearchPaper>,
  onSaved: (ResearchPaper, Boolean) -> Unit,
  onDismiss: () -> Unit,
  onVerifyDriveLink: suspend (String) -> DriveAccessibilityResult = {
    GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(it)
  }
) {
  val scope = rememberCoroutineScope()
  val isEdit = existingPaper != null

  var title by remember(existingPaper?.id) { mutableStateOf(existingPaper?.title ?: "") }
  var authors by remember(existingPaper?.id) { mutableStateOf(existingPaper?.authors ?: "") }
  var yearText by remember(existingPaper?.id) {
    mutableStateOf((existingPaper?.publicationYear ?: 2025).toString())
  }
  var journal by remember(existingPaper?.id) { mutableStateOf(existingPaper?.journal ?: "") }
  var subject by remember(existingPaper?.id) {
    mutableStateOf(
      existingPaper?.subject ?: categories.firstOrNull()?.name ?: "Medical-Surgical Nursing"
    )
  }
  var subjectMenuExpanded by remember { mutableStateOf(false) }
  var researchType by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.researchType ?: ResearchType.ORIGINAL_STUDY)
  }
  var evidenceLevel by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.evidenceLevel ?: "Level II (Clinical Research)")
  }
  var abstractText by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.abstractText ?: "")
  }
  var keywordsText by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.keywords?.joinToString(", ") ?: "")
  }
  var keyFindingsText by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.keyFindings?.joinToString("\n") ?: "")
  }
  var clinicalImplication by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.clinicalImplication ?: "")
  }
  var doi by remember(existingPaper?.id) { mutableStateOf(existingPaper?.doi ?: "") }
  var language by remember(existingPaper?.id) { mutableStateOf(existingPaper?.language ?: "English") }
  var pdfUrl by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.sourceUrl ?: existingPaper?.pdfUrl ?: "")
  }
  var status by remember(existingPaper?.id) {
    mutableStateOf(existingPaper?.status ?: ResearchPaperStatus.DRAFT)
  }

  var isSaving by remember { mutableStateOf(false) }
  var isVerifyingDrive by remember { mutableStateOf(false) }
  var liveDriveCheck by remember(existingPaper?.id) { mutableStateOf<DriveAccessibilityResult?>(null) }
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
      if (existingPaper != null && existingPaper.driveFileId == parsedDrive.driveFileId) {
        existingPaper.verificationStatus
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
    pdfUrl.isNotBlank() && (ResearchPdfHelper.isLikelyDirectPdfUrl(pdfUrl) || parsedDrive.isValidFormat)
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
        .testTag("admin_research_paper_dialog"),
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
              imageVector = Icons.Default.Science,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary
            )
            Column {
              Text(
                text = if (isEdit) "Edit Research Paper" else "Add Research Paper",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
              Text(
                text = "Stored in Cloud Firestore (/research_papers)",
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

        // Scrollable form fields
        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          OutlinedTextField(
            value = title,
            onValueChange = { title = it; validationError = null },
            label = { Text("Paper Title *") },
            placeholder = { Text("e.g., Early Sepsis Screening Protocol in ICU") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_title_input"),
            singleLine = false,
            maxLines = 3
          )

          OutlinedTextField(
            value = authors,
            onValueChange = { authors = it; validationError = null },
            label = { Text("Author(s) *") },
            placeholder = { Text("e.g., Dr. A. Kapoor, RN PhD; S. Nair, MSN") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_authors_input"),
            singleLine = true
          )

          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackYearJournal = maxWidth < 340.dp
            if (stackYearJournal) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                OutlinedTextField(
                  value = yearText,
                  onValueChange = { input ->
                    if (input.length <= 4 && input.all { it.isDigit() }) {
                      yearText = input
                      validationError = null
                    }
                  },
                  label = { Text("Year *") },
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_paper_year_input"),
                  singleLine = true
                )

                OutlinedTextField(
                  value = journal,
                  onValueChange = { journal = it; validationError = null },
                  label = { Text("Journal Name *") },
                  placeholder = { Text("e.g., Indian Journal of Nursing") },
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_paper_journal_input"),
                  singleLine = true
                )
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                OutlinedTextField(
                  value = yearText,
                  onValueChange = { input ->
                    if (input.length <= 4 && input.all { it.isDigit() }) {
                      yearText = input
                      validationError = null
                    }
                  },
                  label = { Text("Year *") },
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                  modifier = Modifier
                    .weight(0.38f)
                    .testTag("admin_paper_year_input"),
                  singleLine = true
                )

                OutlinedTextField(
                  value = journal,
                  onValueChange = { journal = it; validationError = null },
                  label = { Text("Journal Name *") },
                  placeholder = { Text("e.g., Indian Journal of Nursing") },
                  modifier = Modifier
                    .weight(0.62f)
                    .testTag("admin_paper_journal_input"),
                  singleLine = true
                )
              }
            }
          }

          // Nursing Subject / Category (editable + quick dropdown from INC categories)
          ExposedDropdownMenuBox(
            expanded = subjectMenuExpanded,
            onExpandedChange = { subjectMenuExpanded = it },
            modifier = Modifier.fillMaxWidth()
          ) {
            OutlinedTextField(
              value = subject,
              onValueChange = { subject = it; validationError = null },
              label = { Text("Nursing Subject / Category *") },
              trailingIcon = {
                IconButton(
                  onClick = { subjectMenuExpanded = !subjectMenuExpanded },
                  modifier = Modifier.testTag("admin_paper_subject_dropdown_btn")
                ) {
                  Icon(
                    imageVector = if (subjectMenuExpanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                    contentDescription = "Select INC Nursing Subject"
                  )
                }
              },
              modifier = Modifier
                .menuAnchor()
                .fillMaxWidth()
                .testTag("admin_paper_subject_input"),
              singleLine = true
            )
            ExposedDropdownMenu(
              expanded = subjectMenuExpanded,
              onDismissRequest = { subjectMenuExpanded = false },
              modifier = Modifier.heightIn(max = 260.dp)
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

          // Research Type selector
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "Study Type",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              ResearchType.values().forEach { typeOption ->
                FilterChip(
                  selected = researchType == typeOption,
                  onClick = { researchType = typeOption },
                  label = { Text(typeOption.label) },
                  modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
              }
            }
          }

          OutlinedTextField(
            value = evidenceLevel,
            onValueChange = { evidenceLevel = it },
            label = { Text("Evidence Level") },
            placeholder = { Text("e.g., Level I (Meta-Analysis / RCT)") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_evidence_input"),
            singleLine = true
          )

          OutlinedTextField(
            value = abstractText,
            onValueChange = { abstractText = it; validationError = null },
            label = { Text("Abstract *") },
            placeholder = { Text("Summarize methodology, sample, and primary clinical results...") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_abstract_input"),
            minLines = 3,
            maxLines = 6
          )

          OutlinedTextField(
            value = keywordsText,
            onValueChange = { keywordsText = it; validationError = null },
            label = { Text("Keywords (comma-separated) *") },
            placeholder = { Text("e.g., sepsis, ICU nursing, triage, bundle") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_keywords_input"),
            singleLine = true
          )

          OutlinedTextField(
            value = keyFindingsText,
            onValueChange = { keyFindingsText = it },
            label = { Text("Key Findings (optional, one per line)") },
            placeholder = { Text("Enter key measurable findings on separate lines...") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_findings_input"),
            minLines = 2,
            maxLines = 4
          )

          OutlinedTextField(
            value = clinicalImplication,
            onValueChange = { clinicalImplication = it },
            label = { Text("Clinical Implications (optional)") },
            placeholder = { Text("How nurses apply these findings at the bedside...") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_implications_input"),
            minLines = 2,
            maxLines = 4
          )

          OutlinedTextField(
            value = doi,
            onValueChange = { doi = it },
            label = { Text("DOI (optional)") },
            placeholder = { Text("e.g., 10.1016/j.ijnurstu.2025.104821") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_doi_input"),
            singleLine = true
          )

          OutlinedTextField(
            value = language,
            onValueChange = { language = it },
            label = { Text("Language") },
            placeholder = { Text("English") },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("admin_paper_language_input"),
            singleLine = true
          )

          // Google Drive Public PDF Link / HTTPS PDF URL Card with live accessibility test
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
                  .testTag("admin_paper_pdf_url_input"),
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
                    .testTag("admin_paper_drive_status")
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
                        modifier = Modifier.testTag("admin_paper_drive_file_id_label")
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
                    pdfHintText = "Valid HTTPS URL. Ensure it returns raw PDF bytes for in-app reading and offline downloads."
                    pdfHintColor = AmberAlert
                  }
                  else -> {
                    pdfHintText = "Valid HTTPS PDF link — Read PDF and Download PDF will be enabled for Students."
                    pdfHintColor = SageAccent
                  }
                }
                Text(
                  text = pdfHintText,
                  style = MaterialTheme.typography.labelSmall,
                  color = pdfHintColor,
                  modifier = Modifier.testTag("admin_paper_pdf_url_hint")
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
                  .testTag("admin_paper_verify_drive_btn"),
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
                ResearchPaperStatus.DRAFT to "Draft (Admin only)",
                ResearchPaperStatus.PUBLISHED to "Published (Visible to all)"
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
                        .testTag("admin_paper_status_${option.name}"),
                      shape = RoundedCornerShape(10.dp),
                      color = if (selected) {
                        if (option == ResearchPaperStatus.PUBLISHED) SageAccent.copy(alpha = 0.14f)
                        else AmberAlert.copy(alpha = 0.14f)
                      } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                      },
                      border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) {
                          if (option == ResearchPaperStatus.PUBLISHED) SageAccent else AmberAlert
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
                        .testTag("admin_paper_status_${option.name}"),
                      shape = RoundedCornerShape(10.dp),
                      color = if (selected) {
                        if (option == ResearchPaperStatus.PUBLISHED) SageAccent.copy(alpha = 0.14f)
                        else AmberAlert.copy(alpha = 0.14f)
                      } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                      },
                      border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) {
                          if (option == ResearchPaperStatus.PUBLISHED) SageAccent else AmberAlert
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
              .testTag("admin_paper_dialog_error")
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
              val parsedYear = yearText.trim().toIntOrNull()
              if (parsedYear == null || parsedYear !in 1900..2100) {
                validationError = "Publication year must be a 4-digit year between 1900 and 2100."
                return@Button
              }
              val parsedKeywords = keywordsText
                .split(',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
              val parsedFindings = keyFindingsText
                .split('\n')
                .map { it.trim().removePrefix("•").trim() }
                .filter { it.isNotEmpty() }

              val input = ResearchPaperInput(
                id = existingPaper?.id,
                title = title,
                authors = authors,
                publicationYear = parsedYear,
                journal = journal,
                abstractText = abstractText,
                keywords = parsedKeywords,
                doi = doi,
                pdfUrl = pdfUrl.trim().ifEmpty { null },
                subject = subject,
                status = status,
                researchType = researchType,
                evidenceLevel = evidenceLevel,
                keyFindings = parsedFindings,
                clinicalImplication = clinicalImplication,
                sourceUrl = pdfUrl.trim().ifEmpty { null },
                language = language.trim().ifBlank { "English" },
                verificationStatus = effectiveVerificationStatus
              )
              isSaving = true
              validationError = null
              scope.launch {
                val res = try {
                  onSavePaper(input)
                } finally {
                  isSaving = false
                }
                if (res.isSuccess) {
                  onSaved(res.getOrThrow(), isEdit)
                } else {
                  validationError = res.exceptionOrNull()?.message
                    ?: "Failed to save research paper to Cloud Firestore."
                }
              }
            },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("admin_save_research_paper_btn")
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
                if (isEdit) "Save Changes" else "Save Paper",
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
