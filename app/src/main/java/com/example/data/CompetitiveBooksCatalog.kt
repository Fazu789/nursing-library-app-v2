package com.example.data

import com.example.data.model.Book
import com.example.data.model.BookOrigin
import com.example.data.model.BookType
import com.example.data.model.OfflineDocumentType

/**
 * Publication workflow status for Competitive Exam Preparation Books.
 * Only PUBLISHED books are visible to students and teachers.
 */
enum class CompetitiveBookStatus(val label: String) {
  DRAFT("Draft"),
  PUBLISHED("Published");

  companion object {
    fun fromString(raw: String?): CompetitiveBookStatus {
      if (raw.isNullOrBlank()) return DRAFT
      return values().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: DRAFT
    }
  }
}

/**
 * Dynamic Competitive Exam Category.
 * Seeded with 9 official nursing competitive exam categories and extensible by verified admins
 * via Cloud Firestore (`/competitive_exam_categories`) without requiring an APK update.
 */
data class CompetitiveExamCategory(
  val id: String,
  val name: String,
  val shortLabel: String = name,
  val description: String = "",
  val sortOrder: Int = 100,
  val isDefault: Boolean = false,
  val isActive: Boolean = true,
  val createdBy: String = "",
  val createdAtMillis: Long = 0L,
  val updatedAtMillis: Long = 0L
)

/**
 * Nursing Competitive Examination Preparation Book stored in Firestore `/competitive_books/{bookId}`.
 * Completely separated from the semester-based INC B.Sc. Nursing `/books` catalog.
 */
data class CompetitiveBook(
  val id: String,
  val title: String,
  val author: String,
  val edition: String = "",
  val publisher: String = "",
  val description: String = "",
  val coverImageUrl: String? = null,
  val driveUrl: String = "",
  val driveFileId: String? = null,
  val examCategoryIds: List<String> = emptyList(),
  val verificationStatus: PdfVerificationStatus = PdfVerificationStatus.UNVERIFIED,
  val status: CompetitiveBookStatus = CompetitiveBookStatus.DRAFT,
  val isPublishedFlag: Boolean = status == CompetitiveBookStatus.PUBLISHED,
  val createdAtMillis: Long = 0L,
  val updatedAtMillis: Long = 0L,
  val createdBy: String = "",
  val updatedBy: String = ""
) {
  val isPublished: Boolean
    get() = status == CompetitiveBookStatus.PUBLISHED && isPublishedFlag

  val isDraft: Boolean
    get() = !isPublished

  /** True when Firestore `status` and `isPublished` fields disagree (e.g. legacy or console edit). */
  val hasStatusConsistencyMismatch: Boolean
    get() = (status == CompetitiveBookStatus.PUBLISHED) != isPublishedFlag

  /** True when the Firestore document ID matches firestore.rules `isValidCompetitiveBookId`. */
  val hasValidDocumentId: Boolean
    get() = CompetitiveBooksCatalog.isValidDocumentId(id)

  val resolvedDriveFileId: String?
    get() = driveFileId?.trim()?.takeIf { it.isNotEmpty() }
      ?: GoogleDriveLinkHelper.parseGoogleDriveLink(driveUrl).driveFileId

  val isGoogleDriveDocument: Boolean
    get() = !resolvedDriveFileId.isNullOrBlank()

  /** Direct HTTPS PDF download/read URL for the shared in-app PDF reader and download engine. */
  val resolvedPdfAccessUrl: String?
    get() {
      val fileId = resolvedDriveFileId
      if (!fileId.isNullOrBlank()) {
        return GoogleDriveLinkHelper.buildDirectDownloadUrl(fileId)
      }
      val trimmed = driveUrl.trim()
      if (trimmed.isNotEmpty() && ResearchPdfHelper.isValidPdfUrl(trimmed)) {
        return trimmed
      }
      return null
    }

  val hasValidPdf: Boolean
    get() = resolvedPdfAccessUrl != null

  val isPdfVerified: Boolean
    get() = verificationStatus == PdfVerificationStatus.PDF_VERIFIED && hasValidPdf

  val supportsInAppPdfDownload: Boolean
    get() = hasValidPdf

  /** Validated external HTTPS URL for "Read External" (Google Drive view URL or verified HTTPS PDF). */
  val resolvedExternalReadUrl: String?
    get() {
      val fileId = resolvedDriveFileId
      if (!fileId.isNullOrBlank()) {
        return GoogleDriveLinkHelper.buildNormalizedShareUrl(fileId)
      }
      return ResearchPdfHelper.validateCloudPdfUrl(driveUrl).getOrNull()
    }

  /** Normalized cover image URL (supports direct HTTPS images and public Google Drive image share links). */
  val resolvedCoverImageUrl: String?
    get() = CompetitiveBooksCatalog.resolveCoverImageUrl(coverImageUrl)

  /** Isolated offline/reader storage key so Competitive Books never collide with Books or Syllabus. */
  val offlineStorageKey: String
    get() = BookDownloadManager.storageKey(OfflineDocumentType.COMPETITIVE_BOOK, id)

  /**
   * Adapts this competitive book for the shared native in-app PDF reader (`PdfReaderScreen`)
   * and secure `BookDownloadManager` without ever adding it to the semester Books catalog.
   */
  fun toReaderBook(categories: List<CompetitiveExamCategory> = CompetitiveBooksCatalog.defaultCategories): Book {
    val categorySummary = CompetitiveBooksCatalog.resolveCategoryNames(examCategoryIds, categories)
      .joinToString(" • ")
      .ifBlank { "Competitive Exams" }
    val palette = CompetitiveBooksCatalog.coverPaletteForId(id)
    return Book(
      id = offlineStorageKey,
      title = title,
      author = author,
      edition = edition.trim().ifBlank { "Competitive Edition" },
      categoryId = examCategoryIds.firstOrNull() ?: CompetitiveBooksCatalog.CAT_OTHER_COMPETITIVE,
      categoryName = categorySummary,
      publisher = publisher.trim().ifBlank { "Competitive Nursing Prep" },
      year = edition.trim().ifBlank { "Exam Prep" },
      pages = 0,
      isbn = resolvedDriveFileId?.take(12) ?: id,
      description = description,
      bookType = BookType.REFERENCE_BOOK,
      origin = BookOrigin.INDIAN,
      semesters = emptyList(),
      primaryColorHex = palette.first,
      secondaryColorHex = palette.second,
      isPdfReady = hasValidPdf,
      pdfUrl = resolvedPdfAccessUrl,
      sourceType = if (isGoogleDriveDocument) BookSourceType.GOOGLE_DRIVE else BookSourceType.CATALOG,
      sourceUrl = driveUrl.trim().ifBlank { resolvedPdfAccessUrl },
      driveFileId = resolvedDriveFileId,
      fileFormat = "PDF",
      language = "English",
      verificationStatus = verificationStatus,
      createdAtMillis = createdAtMillis,
      updatedAtMillis = updatedAtMillis,
      createdBy = createdBy,
      isActive = isPublished
    )
  }
}

/**
 * Validated input payload used by verified Admins when creating or editing a Competitive Book.
 */
data class CompetitiveBookInput(
  val title: String,
  val author: String,
  val edition: String,
  val publisher: String = "",
  val description: String = "",
  val coverImageUrl: String? = null,
  val driveUrl: String,
  val examCategoryIds: List<String>,
  val verificationStatus: PdfVerificationStatus = PdfVerificationStatus.UNVERIFIED,
  val status: CompetitiveBookStatus = CompetitiveBookStatus.DRAFT
)

object CompetitiveBooksCatalog {
  const val CAT_AIIMS_NORCET = "aiims_norcet"
  const val CAT_NCLEX_RN = "nclex_rn"
  const val CAT_AIIMS_ENTRANCE = "aiims_nursing_entrance"
  const val CAT_ESIC_OFFICER = "esic_nursing_officer"
  const val CAT_DSSSB_NURSING = "dsssb_nursing"
  const val CAT_RRB_SUPERINTENDENT = "rrb_nursing_superintendent"
  const val CAT_CHO = "cho_community_health_officer"
  const val CAT_STATE_RECRUITMENT = "state_nursing_recruitment"
  const val CAT_OTHER_COMPETITIVE = "other_nursing_competitive"

  /** Nine initial competitive nursing exam categories shipped as defaults and extensible via Firestore. */
  val defaultCategories: List<CompetitiveExamCategory> = listOf(
    CompetitiveExamCategory(
      id = CAT_AIIMS_NORCET,
      name = "AIIMS NORCET",
      shortLabel = "AIIMS NORCET",
      description = "Nursing Officer Recruitment Common Eligibility Test preparation.",
      sortOrder = 1,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_NCLEX_RN,
      name = "NCLEX-RN",
      shortLabel = "NCLEX-RN",
      description = "National Council Licensure Examination for Registered Nurses.",
      sortOrder = 2,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_AIIMS_ENTRANCE,
      name = "AIIMS Nursing Entrance",
      shortLabel = "AIIMS Entrance",
      description = "B.Sc. & M.Sc. Nursing entrance preparation for AIIMS institutes.",
      sortOrder = 3,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_ESIC_OFFICER,
      name = "ESIC Nursing Officer",
      shortLabel = "ESIC Officer",
      description = "Employees' State Insurance Corporation Nursing Officer exam guides.",
      sortOrder = 4,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_DSSSB_NURSING,
      name = "DSSSB Nursing",
      shortLabel = "DSSSB",
      description = "Delhi Subordinate Services Selection Board Nursing Officer preparation.",
      sortOrder = 5,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_RRB_SUPERINTENDENT,
      name = "RRB Nursing Superintendent",
      shortLabel = "RRB Nursing",
      description = "Railway Recruitment Board Nursing Superintendent study guides.",
      sortOrder = 6,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_CHO,
      name = "CHO / Community Health Officer",
      shortLabel = "CHO",
      description = "Community Health Officer recruitment & NHM bridge exam prep.",
      sortOrder = 7,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_STATE_RECRUITMENT,
      name = "State Nursing Recruitment Exams",
      shortLabel = "State Exams",
      description = "State staff nurse, JKSSB, UPPSC, KPSC, and state PSC nursing exams.",
      sortOrder = 8,
      isDefault = true,
      isActive = true
    ),
    CompetitiveExamCategory(
      id = CAT_OTHER_COMPETITIVE,
      name = "Other Nursing Competitive Exams",
      shortLabel = "Other Exams",
      description = "JIPMER, PGIMER, BHU, MNS, and general nursing competitive exam guides.",
      sortOrder = 9,
      isDefault = true,
      isActive = true
    )
  )

  private val defaultCategoryMap: Map<String, CompetitiveExamCategory> =
    defaultCategories.associateBy { it.id }

  /**
   * Merges Firestore-managed categories over the 9 defaults so new admin categories appear
   * immediately without an APK update while preserving defaults when Firestore has not yet overridden them.
   */
  fun mergeCategories(cloudCategories: List<CompetitiveExamCategory>): List<CompetitiveExamCategory> {
    val merged = LinkedHashMap<String, CompetitiveExamCategory>()
    defaultCategories.forEach { merged[it.id] = it }
    cloudCategories.forEach { cat ->
      val cleanId = cat.id.trim()
      if (cleanId.isNotEmpty()) {
        val defaultEntry = defaultCategoryMap[cleanId]
        merged[cleanId] = cat.copy(
          id = cleanId,
          isDefault = defaultEntry != null || cat.isDefault
        )
      }
    }
    return merged.values.sortedWith(
      compareBy<CompetitiveExamCategory> { !it.isActive }
        .thenBy { it.sortOrder }
        .thenBy { it.name.lowercase() }
    )
  }

  fun activeCategories(categories: List<CompetitiveExamCategory>): List<CompetitiveExamCategory> {
    return mergeCategories(categories).filter { it.isActive }
  }

  fun resolveCategoryNames(
    categoryIds: List<String>,
    categories: List<CompetitiveExamCategory> = defaultCategories
  ): List<String> {
    val lookup = mergeCategories(categories).associateBy { it.id }
    return categoryIds
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
      .map { id -> lookup[id]?.name ?: id.replace('_', ' ').replaceFirstChar { it.uppercase() } }
  }

  fun sanitizeCategoryId(rawName: String): String {
    val slug = rawName.trim()
      .lowercase()
      .replace(Regex("[^a-z0-9]+"), "_")
      .trim('_')
      .take(48)
    return if (slug.length >= 3) slug else "exam_cat_${slug.ifBlank { "custom" }}"
  }

  private val VALID_DOC_ID_REGEX = Regex("^[a-zA-Z0-9_-]{3,128}$")

  fun isValidDocumentId(docId: String): Boolean {
    return VALID_DOC_ID_REGEX.matches(docId.trim())
  }

  /** Normalizes an uppercase HTTPS:// scheme prefix to lowercase https:// for strict Firestore rules parity. */
  fun normalizeHttpsScheme(url: String): String {
    val trimmed = url.trim()
    return if (trimmed.startsWith("https://", ignoreCase = true)) {
      "https://" + trimmed.substring(8)
    } else {
      trimmed
    }
  }

  /**
   * Identifies distinct Firestore document IDs that represent the same logical competitive book
   * (matching normalized title, author, edition, and Google Drive file ID or normalized drive URL).
   * Used only to surface non-destructive warning badges in Admin Portal; never auto-deletes records.
   */
  fun findPotentialDuplicateIds(books: List<CompetitiveBook>): Set<String> {
    val uniqueBooks = books.distinctBy { it.id }
    val groups = mutableMapOf<String, MutableList<String>>()
    uniqueBooks.forEach { book ->
      val titleKey = book.title.trim().lowercase().replace(Regex("\\s+"), " ")
      val authorKey = book.author.trim().lowercase().replace(Regex("\\s+"), " ")
      val editionKey = book.edition.trim().lowercase().replace(Regex("\\s+"), " ")
      val pdfKey = book.resolvedDriveFileId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        ?: normalizeHttpsScheme(book.driveUrl).lowercase()
      if (titleKey.isNotEmpty() && pdfKey.isNotEmpty()) {
        val signature = "$titleKey|$authorKey|$editionKey|$pdfKey"
        groups.getOrPut(signature) { mutableListOf() }.add(book.id)
      }
    }
    return groups.values
      .filter { it.size > 1 }
      .flatten()
      .toSet()
  }

  /**
   * Validates and normalizes an optional cover image URL.
   * Accepts direct HTTPS URLs or public Google Drive image share links (converted to direct view URL).
   */
  fun resolveCoverImageUrl(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(trimmed)
    if (parsedDrive.isValidFormat && !parsedDrive.driveFileId.isNullOrBlank()) {
      return "https://drive.google.com/uc?export=view&id=${parsedDrive.driveFileId}"
    }
    return ResearchPdfHelper.validateCloudPdfUrl(normalizeHttpsScheme(trimmed)).getOrNull()
  }

  fun validateCoverImageUrl(rawUrl: String?): Result<String?> {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return Result.success(null)
    if (!trimmed.startsWith("https://", ignoreCase = true)) {
      return Result.failure(IllegalArgumentException("Cover image URL must be a valid HTTPS link."))
    }
    if (trimmed.length > 2000 || trimmed.any { it.isWhitespace() }) {
      return Result.failure(IllegalArgumentException("Cover image URL contains invalid whitespace or exceeds 2000 characters."))
    }
    val resolved = resolveCoverImageUrl(trimmed)
      ?: return Result.failure(IllegalArgumentException("Enter a valid HTTPS image URL or Google Drive image link."))
    return Result.success(resolved)
  }

  /**
   * Validates required metadata and Google Drive / HTTPS PDF link before saving or publishing.
   */
  fun validateBookInput(
    input: CompetitiveBookInput,
    availableCategories: List<CompetitiveExamCategory> = defaultCategories
  ): Result<Unit> {
    val title = input.title.trim()
    val author = input.author.trim()
    val edition = input.edition.trim()
    val publisher = input.publisher.trim()
    val description = input.description.trim()
    val driveUrl = input.driveUrl.trim()

    if (title.length < 3 || title.length > 250) {
      return Result.failure(IllegalArgumentException("Book title must be between 3 and 250 characters."))
    }
    if (author.length < 2 || author.length > 200) {
      return Result.failure(IllegalArgumentException("Author name must be between 2 and 200 characters."))
    }
    if (edition.isEmpty() || edition.length > 100) {
      return Result.failure(IllegalArgumentException("Edition is required (max 100 characters)."))
    }
    if (publisher.length > 200) {
      return Result.failure(IllegalArgumentException("Publisher must be 200 characters or fewer."))
    }
    if (description.length > 3000) {
      return Result.failure(IllegalArgumentException("Description must be 3000 characters or fewer."))
    }

    val validCategoryIds = mergeCategories(availableCategories).map { it.id }.toSet()
    val normalizedCategories = input.examCategoryIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (normalizedCategories.isEmpty()) {
      return Result.failure(IllegalArgumentException("Select at least one competitive exam category."))
    }
    if (normalizedCategories.size > 12) {
      return Result.failure(IllegalArgumentException("A book can belong to at most 12 competitive exam categories."))
    }
    val unknown = normalizedCategories.firstOrNull { it !in validCategoryIds }
    if (unknown != null) {
      return Result.failure(IllegalArgumentException("Unknown competitive exam category: $unknown."))
    }

    validateCoverImageUrl(input.coverImageUrl).onFailure { return Result.failure(it) }

    if (driveUrl.isEmpty()) {
      return Result.failure(IllegalArgumentException("Google Drive PDF link is required."))
    }
    val parsedDrive = GoogleDriveLinkHelper.parseGoogleDriveLink(driveUrl)
    val isValidDirectPdf = ResearchPdfHelper.validateCloudPdfUrl(driveUrl).isSuccess
    if (!parsedDrive.isValidFormat && !isValidDirectPdf) {
      return Result.failure(
        IllegalArgumentException(
          parsedDrive.message.ifBlank { "Enter a valid Google Drive share link or direct HTTPS PDF URL." }
        )
      )
    }

    return Result.success(Unit)
  }

  private val coverPalettes: List<Pair<Long, Long>> = listOf(
    0xFF0F766EL to 0xFF115E59L,
    0xFF1D4ED8L to 0xFF1E3A8AL,
    0xFF6D28D9L to 0xFF4C1D95L,
    0xFFB45309L to 0xFF78350FL,
    0xFF0369A1L to 0xFF0C4A6EL,
    0xFF047857L to 0xFF064E3BL
  )

  fun coverPaletteForId(id: String): Pair<Long, Long> {
    val idx = (id.hashCode() and Int.MAX_VALUE) % coverPalettes.size
    return coverPalettes[idx]
  }
}
