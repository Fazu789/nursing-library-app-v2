package com.example.data.model

enum class BookType(val label: String) {
  TEXTBOOK("Textbook"),
  REFERENCE_BOOK("Reference Book"),
  QUESTION_PAPER("Previous Year Question Paper")
}

enum class BookOrigin(val label: String) {
  INDIAN("Indian Edition"),
  INTERNATIONAL("International Edition")
}

data class Book(
  val id: String,
  val title: String,
  val author: String,
  val edition: String,
  val categoryId: String,
  val categoryName: String,
  val publisher: String,
  val year: String,
  val pages: Int,
  val isbn: String,
  val description: String,
  val bookType: BookType = BookType.TEXTBOOK,
  val origin: BookOrigin = BookOrigin.INDIAN,
  val semesters: List<Int> = listOf(1),
  val isRecommended: Boolean = true,
  val integratedModules: List<String> = emptyList(),
  val isPdfReady: Boolean = true,
  val isFeatured: Boolean = false,
  val isRecentlyAdded: Boolean = false,
  val readCount: Int = 0,
  val badgeText: String? = null,
  val primaryColorHex: Long = 0xFF00695CL,
  val secondaryColorHex: Long = 0xFF004D40L,
  val tableOfContents: List<String> = emptyList(),
  val samplePages: List<PdfPageContent> = emptyList(),
  val pdfUrl: String? = null,
  val sourceLabel: String? = null,
  val fileSize: String? = null,
  val sourceType: com.example.data.BookSourceType = com.example.data.BookSourceType.CATALOG,
  val sourceUrl: String? = null,
  val driveFileId: String? = null,
  val fileFormat: String = "PDF",
  val language: String = "English",
  val verificationStatus: com.example.data.PdfVerificationStatus = com.example.data.PdfVerificationStatus.UNVERIFIED,
  val createdAtMillis: Long? = null,
  val updatedAtMillis: Long? = null,
  val createdBy: String? = null,
  val isActive: Boolean = true,
  val universityId: String? = null,
  val universityName: String? = null,
  val pyqSubjectId: String? = null,
  val pyqSubjectName: String? = null
) {
  /** True when the book is linked to a Google Drive PDF with an extracted file ID. */
  val isGoogleDriveBook: Boolean
    get() = sourceType == com.example.data.BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank()

  /**
   * Resolves the direct HTTPS PDF access URL for in-app viewing and downloading.
   * For Google Drive books, returns `https://drive.google.com/uc?export=download&id={driveFileId}`.
   * For direct PDF books, returns `pdfUrl`.
   */
  val resolvedPdfAccessUrl: String?
    get() = when {
      !driveFileId.isNullOrBlank() -> com.example.data.GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
      !pdfUrl.isNullOrBlank() &&
        com.example.data.ResearchPdfHelper.isValidPdfUrl(pdfUrl) -> pdfUrl
      !sourceUrl.isNullOrBlank() &&
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).isValidFormat ->
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).directDownloadUrl
      else -> null
    }

  /** True only for genuine direct PDF URLs (including Google Drive) supported by the in-app PDF reader. */
  val hasDirectPdfUrl: Boolean
    get() = resolvedPdfAccessUrl != null

  /** True when this book supports in-app PDF downloading into offline storage. */
  val supportsInAppPdfDownload: Boolean
    get() = resolvedPdfAccessUrl != null

  /**
   * Resolves a validated external HTTPS URL for opening the book in an external browser or viewer.
   * Mirrors the Syllabus section's priority (`sourceUrl` -> Google Drive share URL -> `pdfUrl`),
   * strictly enforcing HTTPS and valid domain host checks while rejecting placeholders,
   * whitespace, cleartext HTTP, and non-HTTPS schemes.
   */
  val resolvedExternalReadUrl: String?
    get() {
      com.example.data.ResearchPdfHelper.validateCloudPdfUrl(sourceUrl).getOrNull()?.let { return it }

      val trimmedDriveId = driveFileId?.trim().orEmpty()
      if (trimmedDriveId.isNotEmpty()) {
        val driveShareUrl = com.example.data.GoogleDriveLinkHelper.buildNormalizedShareUrl(trimmedDriveId)
        if (com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(driveShareUrl).isValidFormat) {
          return driveShareUrl
        }
      }

      com.example.data.ResearchPdfHelper.validateCloudPdfUrl(pdfUrl).getOrNull()?.let { return it }

      return null
    }

  /** True when this book has a validated external HTTPS link that can be opened outside the app. */
  val hasValidExternalReadUrl: Boolean
    get() = resolvedExternalReadUrl != null

  /** True when this Firebase resource represents a Previous Year Question Paper. */
  val isPreviousYearQuestionPaper: Boolean
    get() = bookType == BookType.QUESTION_PAPER ||
      categoryId.equals("inc_pyq", ignoreCase = true) ||
      categoryId.equals("pyq", ignoreCase = true) ||
      categoryName.contains("Previous Year Question Paper", ignoreCase = true) ||
      categoryName.contains("Question Paper", ignoreCase = true)

  /** True only when this record is an active published PYQ backed by a genuine direct/Google Drive PDF URL. */
  val isPublishedQuestionPaperPdf: Boolean
    get() = isActive && isPreviousYearQuestionPaper && hasDirectPdfUrl
}

data class PdfPageContent(
  val pageNumber: Int,
  val chapterTitle: String,
  val sectionHeader: String,
  val contentParagraphs: List<String>,
  val clinicalAlert: String? = null,
  val keyPoints: List<String> = emptyList(),
  val medicalTable: List<Pair<String, String>> = emptyList()
)

data class NursingCategory(
  val id: String,
  val name: String,
  val code: String,
  val iconName: String,
  val description: String,
  val semesters: List<Int>,
  val bookCount: Int,
  val colorHex: Long,
  val integratedModules: List<String> = emptyList(),
  val keyCompetencies: List<String> = emptyList()
)

enum class ResearchType(val label: String) {
  SYSTEMATIC_REVIEW("Systematic Review"),
  ORIGINAL_STUDY("Original Study"),
  CLINICAL_TRIAL("Clinical Trial"),
  LITERATURE_REVIEW("Literature Review"),
  CASE_STUDY("Case Study"),
  EVIDENCE_BASED_PRACTICE("EBP Guideline"),
  THESIS_DISSERTATION("Thesis & Dissertation")
}

enum class ResearchPaperStatus(val label: String) {
  DRAFT("Draft"),
  PUBLISHED("Published")
}

enum class OfflineDocumentType(
  val label: String,
  val pluralLabel: String,
  val keyPrefix: String
) {
  BOOK("Book", "Books", ""),
  RESEARCH_PAPER("Research Paper", "Research Papers", "research__"),
  SYLLABUS("Syllabus", "Syllabus", "syllabus__"),
  COMPETITIVE_BOOK("Competitive Book", "Competitive Books", "competitive_book__");

  companion object {
    fun fromString(raw: String?): OfflineDocumentType {
      if (raw.isNullOrBlank()) return BOOK
      return values().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: BOOK
    }
  }
}

data class ResearchPaper(
  val id: String,
  val title: String,
  val authors: String,
  val publicationYear: Int,
  val researchType: ResearchType = ResearchType.ORIGINAL_STUDY,
  val subject: String,
  val journal: String,
  val doi: String = "",
  val evidenceLevel: String = "Level II (Clinical Research)",
  val abstractText: String,
  val keyFindings: List<String> = emptyList(),
  val clinicalImplication: String = "",
  val pdfUrl: String? = null,
  val keywords: List<String> = emptyList(),
  val status: ResearchPaperStatus = ResearchPaperStatus.PUBLISHED,
  val createdBy: String = "",
  val createdAtMillis: Long? = null,
  val updatedAtMillis: Long? = null,
  val isSampleReference: Boolean = false,
  val sourceType: com.example.data.BookSourceType = com.example.data.BookSourceType.CATALOG,
  val sourceUrl: String? = null,
  val driveFileId: String? = null,
  val language: String = "English",
  val verificationStatus: com.example.data.PdfVerificationStatus = com.example.data.PdfVerificationStatus.UNVERIFIED
) {
  /** True when the paper is linked to a Google Drive PDF with an extracted file ID. */
  val isGoogleDriveDocument: Boolean
    get() = sourceType == com.example.data.BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank()

  /**
   * Resolves the direct HTTPS/file/content PDF access URL for in-app viewing and downloading.
   * For Google Drive links, resolves `https://drive.google.com/uc?export=download&id={driveFileId}`.
   */
  val resolvedPdfAccessUrl: String?
    get() = when {
      !driveFileId.isNullOrBlank() ->
        com.example.data.GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
      !pdfUrl.isNullOrBlank() &&
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(pdfUrl).isValidFormat ->
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(pdfUrl).directDownloadUrl
      !pdfUrl.isNullOrBlank() &&
        com.example.data.ResearchPdfHelper.isValidPdfUrl(pdfUrl) -> pdfUrl
      !sourceUrl.isNullOrBlank() &&
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).isValidFormat ->
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).directDownloadUrl
      else -> null
    }

  val hasValidPdf: Boolean
    get() = resolvedPdfAccessUrl != null

  /** Research papers are strictly read-only in-app and do not support offline downloading. */
  val supportsInAppPdfDownload: Boolean
    get() = false

  val isPublished: Boolean
    get() = status == ResearchPaperStatus.PUBLISHED

  /** Isolated offline/reader storage key so Research Papers never collide with Books or Syllabus IDs. */
  val offlineStorageKey: String
    get() = com.example.data.BookDownloadManager.storageKey(OfflineDocumentType.RESEARCH_PAPER, id)

  /** Adapts this research paper for the shared native in-app PDF reader and download engine. */
  fun toReaderBook(): Book = Book(
    id = offlineStorageKey,
    title = title,
    author = authors.ifBlank { "Nursing Research Author" },
    edition = researchType.label,
    categoryId = "research_${researchType.name.lowercase()}",
    categoryName = subject.ifBlank { researchType.label },
    publisher = journal.ifBlank { "Nursing Research" },
    year = publicationYear.toString(),
    pages = 0,
    isbn = doi,
    description = abstractText,
    semesters = emptyList(),
    isPdfReady = hasValidPdf,
    pdfUrl = resolvedPdfAccessUrl,
    sourceType = if (isGoogleDriveDocument || (!sourceUrl.isNullOrBlank() && com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).isValidFormat)) {
      com.example.data.BookSourceType.GOOGLE_DRIVE
    } else {
      sourceType
    },
    sourceUrl = sourceUrl ?: pdfUrl,
    driveFileId = driveFileId,
    fileFormat = "PDF",
    language = language.ifBlank { "English" },
    verificationStatus = verificationStatus,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    createdBy = createdBy
  )
}

enum class StudyMaterialType(val label: String) {
  NURSING_NOTE("Nursing Notes"),
  LECTURE_SLIDES("Lecture PPT"),
  EXAM_PAPER("Previous-Year Exam"),
  ASSIGNMENT("Clinical Assignment"),
  STUDY_GUIDE("Study Guide"),
  QUESTION_BANK("Question Bank")
}

data class StudyMaterial(
  val id: String,
  val title: String,
  val subject: String,
  val type: StudyMaterialType,
  val semester: String,
  val fileFormat: String,
  val fileSize: String,
  val description: String,
  val downloadCount: Int = 0,
  val summaryPoints: List<String> = emptyList()
)

data class ProcedureStep(
  val stepNumber: Int,
  val action: String,
  val rationale: String,
  val safetyAlert: String? = null
)

data class ClinicalProcedure(
  val id: String,
  val title: String,
  val category: String,
  val overview: String,
  val indications: List<String>,
  val contraindications: List<String>,
  val requiredEquipment: List<String>,
  val steps: List<ProcedureStep>,
  val postProcedureCare: List<String>,
  val documentationRequirements: List<String>
)

data class CarePlanIntervention(
  val intervention: String,
  val rationale: String,
  val frequency: String
)

data class NursingCarePlan(
  val id: String,
  val conditionName: String,
  val nandaDiagnosis: String,
  val relatedTo: String,
  val asEvidencedBy: String,
  val expectedOutcomes: List<String>,
  val interventions: List<CarePlanIntervention>,
  val evaluation: String
)

data class DrugInfo(
  val id: String,
  val genericName: String,
  val brandNames: List<String>,
  val classification: String,
  val mechanismOfAction: String,
  val typicalAdultDosage: String,
  val administrationRoutes: String,
  val indications: List<String>,
  val adverseEffects: List<String>,
  val blackBoxWarning: String? = null,
  val nursingConsiderations: List<String>
)

data class McqQuestion(
  val id: String,
  val subject: String,
  val question: String,
  val options: List<String>,
  val correctOptionIndex: Int,
  val explanation: String,
  val textbookReference: String,
  val difficulty: String = "Medium"
)

data class QuizHistoryItem(
  val id: String,
  val subject: String,
  val totalQuestions: Int,
  val correctAnswers: Int,
  val scorePercent: Int,
  val dateFormatted: String
)

data class ReadingHistoryItem(
  val bookId: String,
  val bookTitle: String,
  val author: String,
  val categoryName: String,
  val lastPageRead: Int,
  val totalPages: Int,
  val progressPercent: Int
)

enum class UserRole(val label: String, val badgeColorHex: Long) {
  STUDENT("Student", 0xFF00695CL),
  TEACHER("Teacher/Educator", 0xFF1565C0L),
  ADMIN("Administrator", 0xFF880E4FL),
  COMMUNITY("Community Contributor", 0xFF4E342EL)
}

enum class NursingCourseOption(val label: String) {
  BSC_NURSING("B.Sc. Nursing (4-Year / 8-Semester INC)"),
  GNM("General Nursing & Midwifery (GNM)"),
  POST_BASIC("Post Basic B.Sc. Nursing"),
  MSC_NURSING("M.Sc. Nursing"),
  FACULTY("Nursing Faculty & Clinical Instruction")
}

data class UserAccount(
  val id: String,
  val email: String,
  val fullName: String,
  val role: UserRole,
  val course: String,
  val institution: String,
  val semesterOrYear: Int,
  val isEmailVerified: Boolean = true,
  val joinedDate: String = "",
  val registrationDateTime: String = "",
  val registeredAtMillis: Long = System.currentTimeMillis(),
  val bookmarkedBookIds: Set<String> = emptySet(),
  val savedPaperIds: Set<String> = emptySet(),
  val savedMaterialIds: Set<String> = emptySet(),
  val readingHistory: List<ReadingHistoryItem> = emptyList(),
  val quizHistory: List<QuizHistoryItem> = emptyList(),
  val solvedMcqCount: Int = 0,
  val studyStreakDays: Int = 0,
  val hoursLogged: Double = 0.0,
  val isActive: Boolean = true,
  val photoUrl: String? = null
)

data class AdminNotificationLog(
  val id: String,
  val recipient: String = "indobond345@gmail.com",
  val subject: String = "New User Registration - Nursing Library",
  val userName: String,
  val userEmail: String,
  val userRole: String,
  val registrationDate: String,
  val timestampMillis: Long = System.currentTimeMillis(),
  val deliveryStatus: String = "Pending Server Email Delivery",
  val body: String = "",
  val uid: String = "",
  val course: String = "",
  val semesterOrYear: Int = 1,
  val institution: String = "",
  val status: String = "PENDING",
  val attemptCount: Int = 1,
  val lastError: String? = null,
  val deduplicated: Boolean = false
) {
  val recipientEmail: String get() = recipient
  val registrationDateTime: String get() = registrationDate
}

data class StudentProfile(
  val studentName: String = "",
  val role: String = "",
  val institution: String = "",
  val studentId: String = "",
  val currentSemester: Int = 1,
  val studyStreakDays: Int = 0,
  val hoursLogged: Double = 0.0,
  val booksReadCount: Int = 0,
  val solvedMcqCount: Int = 0,
  val averageScorePercent: Int = 0,
  val bookmarkedBookIds: Set<String> = emptySet(),
  val savedPaperIds: Set<String> = emptySet(),
  val savedMaterialIds: Set<String> = emptySet(),
  val readingHistory: List<ReadingHistoryItem> = emptyList(),
  val quizHistory: List<QuizHistoryItem> = emptyList(),
  val photoUrl: String? = null
)

enum class ResourceApprovalStatus {
  PENDING,
  APPROVED,
  REJECTED
}

data class PendingResource(
  val id: String,
  val title: String,
  val author: String,
  val suggestedCategory: String,
  val assignedSemesters: List<Int> = listOf(1),
  val detectedFrom: String = "Educator Submission",
  val botDetectedDate: String,
  val fileFormat: String = "PDF (Electronic Edition)",
  val fileSize: String,
  val extractedCaption: String,
  val status: ResourceApprovalStatus = ResourceApprovalStatus.PENDING,
  val reviewNotes: String? = null,
  val submittedByRole: UserRole = UserRole.TEACHER,
  val submittedByName: String = "Educator Contributor"
)

enum class FeedbackType(val label: String) {
  MISSING_BOOK("Book Request"),
  SUGGESTION("General Suggestion")
}

enum class FeedbackStatus(val label: String) {
  PENDING("Pending"),
  REVIEWED("Reviewed"),
  APPROVED("Approved"),
  REJECTED("Rejected"),
  RESOLVED("Resolved")
}

enum class SuggestionCategory(val label: String) {
  APP_IMPROVEMENT("App Improvement"),
  FEATURE_REQUEST("Feature Request"),
  CONTENT_IMPROVEMENT("Content Improvement"),
  FEEDBACK("Feedback"),
  OTHER("Other")
}

data class UserFeedback(
  val id: String,
  val type: FeedbackType,
  val title: String,
  val author: String? = null,
  val subject: String? = null,
  val semester: Int? = null,
  val category: String? = null,
  val description: String = "",
  val submittedByUid: String,
  val submittedByName: String,
  val submittedByEmail: String? = null,
  val submittedByRole: UserRole,
  val status: FeedbackStatus = FeedbackStatus.PENDING,
  val adminRemarks: String? = null,
  val createdAtMillis: Long? = null,
  val updatedAtMillis: Long? = null
)

enum class SyllabusProgrammeType(
  val label: String,
  val shortLabel: String,
  val subtitle: String
) {
  BSC(
    label = "B.Sc. Nursing",
    shortLabel = "B.Sc.",
    subtitle = "8 Semesters • Semester 1 to Semester 8"
  ),
  MSC(
    label = "M.Sc. Nursing",
    shortLabel = "M.Sc.",
    subtitle = "First Year & Second Year • By Specialization"
  ),
  NP(
    label = "Nursing Practitioner (NP)",
    shortLabel = "NP",
    subtitle = "Configurable Specialty & Programme Structure"
  )
}

enum class SyllabusStatus(val label: String) {
  DRAFT("Draft"),
  PUBLISHED("Published")
}

object SyllabusConstants {
  val MSC_RECOGNIZED_SPECIALTIES = listOf(
    "General / Core",
    "Medical-Surgical Nursing",
    "Obstetrics & Gynaecological Nursing",
    "Child Health (Paediatric) Nursing",
    "Mental Health (Psychiatric) Nursing",
    "Community Health Nursing"
  )
}

enum class SyllabusProvenance(val label: String, val shortLabel: String) {
  UNSPECIFIED("Not Specified", "Source Unspecified"),
  OFFICIAL_INC("Official INC Syllabus", "Official INC"),
  UNIVERSITY_SPECIFIC("University-Specific Syllabus", "University Syllabus"),
  UNOFFICIAL_OUTLINE("Unofficial Study Outline", "Unofficial Outline");

  companion object {
    fun fromString(raw: String?): SyllabusProvenance {
      if (raw.isNullOrBlank()) return UNSPECIFIED
      return values().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: UNSPECIFIED
    }
  }
}

data class SyllabusEntry(
  val id: String = "",
  val programme: SyllabusProgrammeType = SyllabusProgrammeType.BSC,
  val semester: Int? = null,
  val academicYear: Int? = null,
  val specialty: String = "",
  val termLabel: String = "",
  val title: String = "",
  val description: String = "",
  val pdfUrl: String? = null,
  val status: SyllabusStatus = SyllabusStatus.DRAFT,
  val createdBy: String = "",
  val createdAtMillis: Long? = null,
  val updatedAtMillis: Long? = null,
  val course: String = "",
  val university: String = "",
  val academicSession: String = "",
  val semesters: List<Int> = emptyList(),
  val subject: String = "",
  val provenance: SyllabusProvenance = SyllabusProvenance.UNSPECIFIED,
  val language: String = "English",
  val sourceType: com.example.data.BookSourceType = com.example.data.BookSourceType.CATALOG,
  val sourceUrl: String? = null,
  val driveFileId: String? = null,
  val verificationStatus: com.example.data.PdfVerificationStatus = com.example.data.PdfVerificationStatus.UNVERIFIED
) {
  val effectiveSemesters: List<Int>
    get() = semesters.filter { it in 1..8 }.distinct().sorted()
      .ifEmpty { listOfNotNull(semester?.takeIf { it in 1..8 }) }

  val effectiveCourseLabel: String
    get() = course.trim().ifBlank { programme.label }

  val isGoogleDriveDocument: Boolean
    get() = sourceType == com.example.data.BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank()

  val resolvedPdfAccessUrl: String?
    get() = when {
      !driveFileId.isNullOrBlank() ->
        com.example.data.GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
      !pdfUrl.isNullOrBlank() &&
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(pdfUrl).isValidFormat ->
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(pdfUrl).directDownloadUrl
      !pdfUrl.isNullOrBlank() &&
        com.example.data.ResearchPdfHelper.isValidPdfUrl(pdfUrl) -> pdfUrl
      !sourceUrl.isNullOrBlank() &&
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).isValidFormat ->
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).directDownloadUrl
      else -> null
    }

  val hasValidPdf: Boolean
    get() = resolvedPdfAccessUrl != null

  val supportsInAppPdfDownload: Boolean
    get() = resolvedPdfAccessUrl != null

  val isPublished: Boolean
    get() = status == SyllabusStatus.PUBLISHED

  /** Isolated offline/reader storage key so Syllabus entries never collide with Books or Research Papers. */
  val offlineStorageKey: String
    get() = com.example.data.BookDownloadManager.storageKey(OfflineDocumentType.SYLLABUS, id)

  val periodLabel: String
    get() = when (programme) {
      SyllabusProgrammeType.BSC -> {
        val sems = effectiveSemesters
        when {
          sems.size > 1 -> "Semesters ${sems.joinToString(", ")}"
          sems.size == 1 -> "Semester ${sems.first()}"
          else -> "Semester ${semester ?: 1}"
        }
      }
      SyllabusProgrammeType.MSC -> if (academicYear == 2) "Second Year" else "First Year"
      SyllabusProgrammeType.NP -> termLabel.trim().ifBlank { "Configurable Programme" }
    }

  /** Adapts this syllabus entry for the shared native in-app PDF reader and download engine. */
  fun toReaderBook(): Book = Book(
    id = offlineStorageKey,
    title = title,
    author = university.trim().ifBlank { effectiveCourseLabel },
    edition = periodLabel,
    categoryId = "syllabus_${programme.name.lowercase()}",
    categoryName = subject.trim().ifBlank { effectiveCourseLabel },
    publisher = university.trim().ifBlank { provenance.shortLabel },
    year = academicSession.trim().ifBlank { periodLabel },
    pages = 0,
    isbn = "",
    description = description,
    semesters = effectiveSemesters,
    isPdfReady = hasValidPdf,
    pdfUrl = resolvedPdfAccessUrl,
    sourceType = if (isGoogleDriveDocument || (!sourceUrl.isNullOrBlank() && com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).isValidFormat)) {
      com.example.data.BookSourceType.GOOGLE_DRIVE
    } else {
      sourceType
    },
    sourceUrl = sourceUrl ?: pdfUrl,
    driveFileId = driveFileId,
    fileFormat = "PDF",
    language = language.ifBlank { "English" },
    verificationStatus = verificationStatus,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    createdBy = createdBy
  )
}

enum class PreviousYearPaperStatus(val label: String) {
  DRAFT("Draft"),
  VERIFIED("Verified"),
  PUBLISHED("Published")
}

data class PreviousYearPaper(
  val id: String,
  val universityId: String,
  val universityName: String,
  val semester: Int,
  val subjectId: String,
  val subjectName: String,
  val examYear: Int,
  val title: String,
  val sourceType: com.example.data.BookSourceType = com.example.data.BookSourceType.GOOGLE_DRIVE,
  val sourceUrl: String = "",
  val pdfUrl: String? = null,
  val driveFileId: String? = null,
  val verificationStatus: com.example.data.PdfVerificationStatus = com.example.data.PdfVerificationStatus.UNVERIFIED,
  val status: PreviousYearPaperStatus = PreviousYearPaperStatus.DRAFT,
  val createdBy: String = "",
  val createdAtMillis: Long = 0L,
  val updatedAtMillis: Long = 0L
) {
  val isDraft: Boolean
    get() = status == PreviousYearPaperStatus.DRAFT

  val isVerified: Boolean
    get() = status == PreviousYearPaperStatus.VERIFIED

  val isPublished: Boolean
    get() = status == PreviousYearPaperStatus.PUBLISHED

  val isGoogleDriveDocument: Boolean
    get() = sourceType == com.example.data.BookSourceType.GOOGLE_DRIVE && !driveFileId.isNullOrBlank()

  val resolvedPdfAccessUrl: String?
    get() = when {
      !driveFileId.isNullOrBlank() ->
        com.example.data.GoogleDriveLinkHelper.buildDirectDownloadUrl(driveFileId)
      !pdfUrl.isNullOrBlank() &&
        com.example.data.ResearchPdfHelper.isValidPdfUrl(pdfUrl) -> pdfUrl
      sourceUrl.isNotBlank() &&
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).isValidFormat ->
        com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).directDownloadUrl
      else -> null
    }

  val hasValidPdf: Boolean
    get() = resolvedPdfAccessUrl != null

  val isPdfVerified: Boolean
    get() = verificationStatus == com.example.data.PdfVerificationStatus.PDF_VERIFIED && hasValidPdf

  val canBePublished: Boolean
    get() = status == PreviousYearPaperStatus.VERIFIED && isPdfVerified

  /** Adapts this PYQ record for the shared native in-app PDF reader and offline download manager. */
  fun toReadableBook(): Book = Book(
    id = id,
    title = title,
    author = universityName,
    edition = "Semester $semester • $examYear Exam",
    categoryId = subjectId,
    categoryName = subjectName,
    publisher = universityName,
    year = examYear.toString(),
    pages = 0,
    isbn = "PYQ-$id",
    description = "$universityName • Semester $semester • $subjectName ($examYear Previous Year Question Paper)",
    bookType = BookType.QUESTION_PAPER,
    origin = BookOrigin.INDIAN,
    semesters = listOf(semester),
    isRecommended = false,
    isPdfReady = hasValidPdf,
    pdfUrl = resolvedPdfAccessUrl,
    sourceType = if (isGoogleDriveDocument || com.example.data.GoogleDriveLinkHelper.parseGoogleDriveLink(sourceUrl).isValidFormat) {
      com.example.data.BookSourceType.GOOGLE_DRIVE
    } else {
      sourceType
    },
    sourceUrl = sourceUrl.ifBlank { resolvedPdfAccessUrl },
    driveFileId = driveFileId,
    fileFormat = "PDF",
    language = "English",
    verificationStatus = verificationStatus,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    createdBy = createdBy,
    isActive = isPublished,
    universityId = universityId,
    universityName = universityName,
    pyqSubjectId = subjectId,
    pyqSubjectName = subjectName
  )
}

data class PreviousYearPaperInput(
  val id: String? = null,
  val universityId: String,
  val semester: Int,
  val subjectId: String,
  val examYear: Int,
  val title: String,
  val googleDriveLink: String,
  val verificationStatus: com.example.data.PdfVerificationStatus = com.example.data.PdfVerificationStatus.UNVERIFIED,
  val status: PreviousYearPaperStatus = PreviousYearPaperStatus.DRAFT
)

enum class ClinicalSkillStatus(val label: String) {
  DRAFT("Draft"),
  PUBLISHED("Published")
}

data class ClinicalSkillVideo(
  val id: String,
  val title: String,
  val specialty: String,
  val procedureCategory: String,
  val procedureName: String,
  val description: String,
  val learningObjectives: List<String> = emptyList(),
  val precautions: String = "",
  val semesters: List<Int> = emptyList(),
  val sourceType: String = com.example.data.GoogleDriveVideoHelper.SOURCE_TYPE_GOOGLE_DRIVE,
  val sourceUrl: String = "",
  val driveFileId: String = "",
  val verificationStatus: com.example.data.VideoVerificationStatus = com.example.data.VideoVerificationStatus.UNVERIFIED,
  val status: ClinicalSkillStatus = ClinicalSkillStatus.DRAFT,
  val createdBy: String = "",
  val createdAtMillis: Long = 0L,
  val updatedAtMillis: Long = 0L
) {
  val isPublished: Boolean
    get() = status == ClinicalSkillStatus.PUBLISHED

  val specialtyEnum: com.example.data.ClinicalSpecialty?
    get() = com.example.data.ClinicalSpecialty.fromId(specialty)

  val resolvedDriveFileId: String?
    get() = driveFileId.trim().takeIf { it.isNotEmpty() }
      ?: com.example.data.GoogleDriveVideoHelper.parseGoogleDriveVideoLink(sourceUrl).driveFileId

  val resolvedPreviewUrl: String?
    get() = resolvedDriveFileId?.let { com.example.data.GoogleDriveVideoHelper.buildPreviewEmbedUrl(it) }

  val resolvedShareUrl: String?
    get() = resolvedDriveFileId?.let { com.example.data.GoogleDriveVideoHelper.buildNormalizedShareUrl(it) }
      ?: sourceUrl.trim().takeIf {
        com.example.data.GoogleDriveVideoHelper.parseGoogleDriveVideoLink(it).isValidFormat
      }

  val hasValidDriveLink: Boolean
    get() = !resolvedDriveFileId.isNullOrBlank() && !resolvedPreviewUrl.isNullOrBlank()
}

data class ClinicalSkillVideoInput(
  val id: String? = null,
  val title: String,
  val specialty: String,
  val procedureCategory: String,
  val procedureName: String,
  val description: String,
  val learningObjectives: List<String> = emptyList(),
  val precautions: String = "",
  val semesters: List<Int> = listOf(1),
  val googleDriveLink: String,
  val verificationStatus: com.example.data.VideoVerificationStatus = com.example.data.VideoVerificationStatus.UNVERIFIED,
  val status: ClinicalSkillStatus = ClinicalSkillStatus.DRAFT
)



