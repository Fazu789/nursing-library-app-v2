package com.example.data

import com.example.data.model.Book
import com.example.data.model.NursingCategory

/**
 * Single source of truth for INC curriculum subject category consolidation and
 * backward-compatible mapping between legacy Anatomy / Physiology records and the
 * combined "Applied Anatomy and Applied Physiology" subject category, as well as
 * legacy Nutrition / Biochemistry records and the combined "Nutrition & Biochemistry" subject.
 *
 * Guarantees:
 * - Existing Firestore /categories and /books documents are never deleted or auto-mutated.
 * - Legacy books with categoryId/categoryName referencing Applied Anatomy or Applied Physiology
 *   are transparently surfaced under the combined Semester 1 category.
 * - Legacy books with categoryId/categoryName referencing Applied Nutrition / Dietetics or
 *   Applied Biochemistry are transparently surfaced under the combined Semester 2 category.
 * - Books are always deduplicated by their stable Firestore document ID.
 */
object SubjectCategoryCatalog {

  const val COMBINED_ANAT_PHYSIO_ID = "inc_anat_physio"
  const val COMBINED_ANAT_PHYSIO_NAME = "Applied Anatomy and Applied Physiology"
  const val COMBINED_ANAT_PHYSIO_CODE = "ANAT 105 / PHYS 110"

  const val LEGACY_ANATOMY_ID = "inc_anat"
  const val LEGACY_PHYSIOLOGY_ID = "inc_physio"
  const val LEGACY_ANATOMY_CODE = "ANAT 105"
  const val LEGACY_PHYSIOLOGY_CODE = "PHYS 110"

  const val COMBINED_NUTRI_BIOCHEM_ID = "inc_nutri_biochem"
  const val COMBINED_NUTRI_BIOCHEM_NAME = "Nutrition & Biochemistry"
  const val COMBINED_NUTRI_BIOCHEM_CODE = "NUTR 140 / BIOC 135"

  const val LEGACY_NUTRITION_ID = "inc_nutri"
  const val LEGACY_BIOCHEMISTRY_ID = "inc_biochem"
  const val LEGACY_NUTRITION_CODE = "NUTR 140"
  const val LEGACY_BIOCHEMISTRY_CODE = "BIOC 135"

  private val LEGACY_ANAT_PHYSIO_IDS: Set<String> = setOf(
    COMBINED_ANAT_PHYSIO_ID,
    LEGACY_ANATOMY_ID,
    LEGACY_PHYSIOLOGY_ID,
    "inc_anatomy",
    "inc_physiology",
    "cat_anatomy",
    "cat_physiology",
    "cat_anat_physio",
    "anatomy",
    "physiology",
    "applied_anatomy",
    "applied_physiology",
    "applied_anatomy_and_physiology",
    "applied_anatomy_and_applied_physiology"
  )

  private val LEGACY_ANAT_PHYSIO_NORMALIZED_NAMES: Set<String> = setOf(
    "applied anatomy",
    "applied physiology",
    "anatomy",
    "physiology",
    "applied anatomy and physiology",
    "applied anatomy & physiology",
    "applied anatomy and applied physiology",
    "applied anatomy & applied physiology",
    "anatomy and physiology",
    "anatomy & physiology",
    "human anatomy",
    "human physiology",
    "human anatomy and physiology",
    "human anatomy & physiology"
  )

  private val LEGACY_NUTRI_BIOCHEM_IDS: Set<String> = setOf(
    COMBINED_NUTRI_BIOCHEM_ID,
    "inc_biochem_nutri",
    LEGACY_NUTRITION_ID,
    LEGACY_BIOCHEMISTRY_ID,
    "inc_nutrition",
    "inc_biochemistry",
    "cat_nutrition",
    "cat_biochemistry",
    "cat_nutri_biochem",
    "cat_biochem_nutri",
    "nutrition",
    "biochemistry",
    "applied_nutrition",
    "applied_nutrition_and_dietetics",
    "applied_biochemistry",
    "nutrition_and_biochemistry",
    "nutrition_biochemistry",
    "biochemistry_and_nutrition"
  )

  private val LEGACY_NUTRI_BIOCHEM_NORMALIZED_NAMES: Set<String> = setOf(
    "nutrition",
    "biochemistry",
    "applied nutrition",
    "applied biochemistry",
    "applied nutrition and dietetics",
    "applied nutrition & dietetics",
    "nutrition and dietetics",
    "nutrition & dietetics",
    "nutrition & biochemistry",
    "nutrition and biochemistry",
    "biochemistry & nutrition",
    "biochemistry and nutrition",
    "applied nutrition and applied biochemistry",
    "applied nutrition & applied biochemistry",
    "applied biochemistry and applied nutrition",
    "applied nutrition and dietetics / applied biochemistry",
    "applied biochemistry / applied nutrition and dietetics"
  )

  private fun normalizeToken(value: String?): String {
    return value
      ?.trim()
      ?.lowercase()
      ?.replace(Regex("\\s+"), " ")
      .orEmpty()
  }

  /**
   * Default canonical combined NursingCategory definition for Applied Anatomy and Applied Physiology.
   * Assigned to Semester 1 and preserves both original INC subject codes (ANAT 105 / PHYS 110).
   */
  fun combinedAnatomyPhysiologyCategory(
    code: String = COMBINED_ANAT_PHYSIO_CODE,
    bookCount: Int = 0
  ): NursingCategory {
    return NursingCategory(
      id = COMBINED_ANAT_PHYSIO_ID,
      name = COMBINED_ANAT_PHYSIO_NAME,
      code = code.ifBlank { COMBINED_ANAT_PHYSIO_CODE },
      iconName = "AccessibilityNew",
      description = "Gross and systemic applied anatomy alongside cardiovascular, respiratory, renal, endocrinological, and nervous system physiology for nurses",
      semesters = listOf(1),
      bookCount = bookCount.coerceAtLeast(0),
      colorHex = 0xFFB91C1CL,
      keyCompetencies = listOf(
        "Topographical anatomical landmarks & systemic organ structures",
        "Cellular organ function & homeostatic regulation",
        "Hemodynamics, gas exchange & clinical applied correlations"
      )
    )
  }

  /**
   * Default canonical combined NursingCategory definition for Nutrition & Biochemistry.
   * Assigned to Semester 2 and preserves both original INC subject codes (NUTR 140 / BIOC 135).
   */
  fun combinedNutritionBiochemistryCategory(
    code: String = COMBINED_NUTRI_BIOCHEM_CODE,
    bookCount: Int = 0
  ): NursingCategory {
    return NursingCategory(
      id = COMBINED_NUTRI_BIOCHEM_ID,
      name = COMBINED_NUTRI_BIOCHEM_NAME,
      code = code.ifBlank { COMBINED_NUTRI_BIOCHEM_CODE },
      iconName = "Biotech",
      description = "Applied nutrition, clinical dietetics, carbohydrate/lipid/protein metabolism, clinical enzymology, electrolyte balance, and diagnostic biomarkers",
      semesters = listOf(2),
      bookCount = bookCount.coerceAtLeast(0),
      colorHex = 0xFFD97706L,
      keyCompetencies = listOf(
        "Therapeutic diet planning & nutritional assessment",
        "Diagnostic biochemical tests & clinical enzymology",
        "Electrolyte, acid-base balance & enteral/parenteral feeding"
      )
    )
  }

  fun isAnatomyOrPhysiologyId(categoryId: String?): Boolean {
    val normalized = normalizeToken(categoryId)
    if (normalized.isEmpty()) return false
    return normalized in LEGACY_ANAT_PHYSIO_IDS
  }

  fun isAnatomyOrPhysiologyName(categoryName: String?): Boolean {
    val normalized = normalizeToken(categoryName)
    if (normalized.isEmpty()) return false
    return normalized in LEGACY_ANAT_PHYSIO_NORMALIZED_NAMES
  }

  fun isAnatomyOrPhysiologyCategory(categoryId: String?, categoryName: String? = null): Boolean {
    return isAnatomyOrPhysiologyId(categoryId) || isAnatomyOrPhysiologyName(categoryName)
  }

  fun isAnatomyOrPhysiologyCategory(category: NursingCategory): Boolean {
    return isAnatomyOrPhysiologyCategory(category.id, category.name)
  }

  fun isNutritionOrBiochemistryId(categoryId: String?): Boolean {
    val normalized = normalizeToken(categoryId)
    if (normalized.isEmpty()) return false
    return normalized in LEGACY_NUTRI_BIOCHEM_IDS
  }

  fun isNutritionOrBiochemistryName(categoryName: String?): Boolean {
    val normalized = normalizeToken(categoryName)
    if (normalized.isEmpty()) return false
    return normalized in LEGACY_NUTRI_BIOCHEM_NORMALIZED_NAMES
  }

  fun isNutritionOrBiochemistryCategory(categoryId: String?, categoryName: String? = null): Boolean {
    return isNutritionOrBiochemistryId(categoryId) || isNutritionOrBiochemistryName(categoryName)
  }

  fun isNutritionOrBiochemistryCategory(category: NursingCategory): Boolean {
    return isNutritionOrBiochemistryCategory(category.id, category.name)
  }

  /**
   * Returns the canonical visible category ID for any legacy or combined Anatomy/Physiology
   * or Nutrition/Biochemistry input, leaving all unrelated category IDs unchanged.
   */
  fun canonicalCategoryId(rawCategoryId: String?, rawCategoryName: String? = null): String {
    if (isAnatomyOrPhysiologyCategory(rawCategoryId, rawCategoryName)) {
      return COMBINED_ANAT_PHYSIO_ID
    }
    if (isNutritionOrBiochemistryCategory(rawCategoryId, rawCategoryName)) {
      return COMBINED_NUTRI_BIOCHEM_ID
    }
    return rawCategoryId?.trim().orEmpty()
  }

  /**
   * Returns the user-facing category display label, normalizing legacy Anatomy/Physiology and
   * Nutrition/Biochemistry names to their combined titles while leaving all other subjects unchanged.
   */
  fun displayCategoryName(rawCategoryId: String?, rawCategoryName: String?): String {
    if (isAnatomyOrPhysiologyCategory(rawCategoryId, rawCategoryName)) {
      return COMBINED_ANAT_PHYSIO_NAME
    }
    if (isNutritionOrBiochemistryCategory(rawCategoryId, rawCategoryName)) {
      return COMBINED_NUTRI_BIOCHEM_NAME
    }
    return rawCategoryName?.trim().orEmpty()
  }

  /**
   * Consolidates raw categories (from MockDataProvider or live Cloud Firestore /categories)
   * into the visible category list without deleting or modifying any Firestore document:
   * - Merges any legacy Applied Anatomy, Applied Physiology, or existing combined entries
   *   into ONE combined "Applied Anatomy and Applied Physiology" card assigned to Semester 1.
   * - Merges any legacy Applied Nutrition / Dietetics, Applied Biochemistry, or existing combined
   *   entries into ONE combined "Nutrition & Biochemistry" card assigned to Semester 2.
   * - Leaves all unrelated subjects untouched in their original order without duplicates.
   */
  fun consolidateCategories(rawCategories: List<NursingCategory>): List<NursingCategory> {
    if (rawCategories.isEmpty()) return emptyList()

    val matchingAnatPhysio = rawCategories.filter { isAnatomyOrPhysiologyCategory(it) }
    val combinedAnatPhysio = if (matchingAnatPhysio.isNotEmpty()) {
      buildConsolidatedAnatPhysioCategory(matchingAnatPhysio)
    } else {
      null
    }

    val matchingNutriBiochem = rawCategories.filter { isNutritionOrBiochemistryCategory(it) }
    val combinedNutriBiochem = if (matchingNutriBiochem.isNotEmpty()) {
      buildConsolidatedNutriBiochemCategory(matchingNutriBiochem)
    } else {
      null
    }

    val result = mutableListOf<NursingCategory>()
    val seenIds = mutableSetOf<String>()
    var anatPhysioInserted = false
    var nutriBiochemInserted = false

    for (cat in rawCategories) {
      when {
        isAnatomyOrPhysiologyCategory(cat) -> {
          if (!anatPhysioInserted && combinedAnatPhysio != null) {
            result.add(combinedAnatPhysio)
            seenIds.add(combinedAnatPhysio.id)
            anatPhysioInserted = true
          }
        }
        isNutritionOrBiochemistryCategory(cat) -> {
          if (!nutriBiochemInserted && combinedNutriBiochem != null) {
            result.add(combinedNutriBiochem)
            seenIds.add(combinedNutriBiochem.id)
            nutriBiochemInserted = true
          }
        }
        else -> {
          if (seenIds.add(cat.id)) {
            result.add(cat)
          }
        }
      }
    }

    return result
  }

  private fun buildConsolidatedAnatPhysioCategory(sources: List<NursingCategory>): NursingCategory {
    val codeParts = linkedSetOf<String>()
    sources.forEach { cat ->
      cat.code.split("/", "&", ",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach { codeParts.add(it) }
    }
    if (codeParts.none { it.contains("ANAT", ignoreCase = true) }) {
      codeParts.add(LEGACY_ANATOMY_CODE)
    }
    if (codeParts.none { it.contains("PHYS", ignoreCase = true) }) {
      codeParts.add(LEGACY_PHYSIOLOGY_CODE)
    }
    val orderedCodes = codeParts.sortedWith(
      compareBy<String> {
        when {
          it.contains("ANAT", ignoreCase = true) -> 0
          it.contains("PHYS", ignoreCase = true) -> 1
          else -> 2
        }
      }
    )
    val mergedCode = orderedCodes.joinToString(" / ").ifBlank { COMBINED_ANAT_PHYSIO_CODE }

    val mergedModules = sources.flatMap { it.integratedModules }.distinct()
    val mergedCompetencies = sources.flatMap { it.keyCompetencies }.distinct()
    val defaults = combinedAnatomyPhysiologyCategory(code = mergedCode, bookCount = 0)

    return defaults.copy(
      integratedModules = mergedModules,
      keyCompetencies = if (mergedCompetencies.isNotEmpty()) mergedCompetencies else defaults.keyCompetencies
    )
  }

  private fun buildConsolidatedNutriBiochemCategory(sources: List<NursingCategory>): NursingCategory {
    val codeParts = linkedSetOf<String>()
    sources.forEach { cat ->
      cat.code.split("/", "&", ",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach { codeParts.add(it) }
    }
    if (codeParts.none { it.contains("NUTR", ignoreCase = true) }) {
      codeParts.add(LEGACY_NUTRITION_CODE)
    }
    if (codeParts.none { it.contains("BIOC", ignoreCase = true) }) {
      codeParts.add(LEGACY_BIOCHEMISTRY_CODE)
    }
    val orderedCodes = codeParts.sortedWith(
      compareBy<String> {
        when {
          it.contains("NUTR", ignoreCase = true) -> 0
          it.contains("BIOC", ignoreCase = true) -> 1
          else -> 2
        }
      }
    )
    val mergedCode = orderedCodes.joinToString(" / ").ifBlank { COMBINED_NUTRI_BIOCHEM_CODE }

    val mergedModules = sources.flatMap { it.integratedModules }.distinct()
    val mergedCompetencies = sources.flatMap { it.keyCompetencies }.distinct()
    val defaults = combinedNutritionBiochemistryCategory(code = mergedCode, bookCount = 0)

    return defaults.copy(
      integratedModules = mergedModules,
      keyCompetencies = if (mergedCompetencies.isNotEmpty()) mergedCompetencies else defaults.keyCompetencies
    )
  }

  /**
   * Deduplicates books using their stable document ID while preserving order.
   */
  fun deduplicateBooks(books: List<Book>): List<Book> {
    if (books.size <= 1) return books
    return books.distinctBy { it.id }
  }

  /**
   * Returns published (active) books deduplicated by stable document ID.
   * Excludes unpublished/inactive books and prevents duplicate entries from being counted.
   */
  fun filterPublishedBooks(books: List<Book>): List<Book> {
    return deduplicateBooks(books).filter { it.isActive }
  }

  /**
   * Returns genuine published Firebase PDF Previous Year Question Papers for [semester] (1..8),
   * deduplicated by stable document ID and excluding unpublished or non-PDF records.
   */
  fun filterPublishedQuestionPapersForSemester(books: List<Book>, semester: Int): List<Book> {
    if (semester !in 1..8) return emptyList()
    return filterPublishedBooks(books).filter {
      it.isPublishedQuestionPaperPdf && it.semesters.contains(semester)
    }
  }

  /**
   * Returns a map of Semester (1..8) -> genuine published PDF Previous Year Question Paper count.
   */
  fun countPublishedQuestionPapersBySemester(books: List<Book>): Map<Int, Int> {
    val publishedPyqs = filterPublishedBooks(books).filter { it.isPublishedQuestionPaperPdf }
    return (1..8).associateWith { sem ->
      publishedPyqs.count { it.semesters.contains(sem) }
    }
  }

  /**
   * Checks whether [book] belongs to the selected category ID (and optional category name),
   * supporting legacy Anatomy / Physiology and Nutrition / Biochemistry books inside their
   * combined categories seamlessly.
   */
  fun bookMatchesCategoryId(
    book: Book,
    targetCategoryId: String,
    targetCategoryName: String? = null
  ): Boolean {
    if (targetCategoryId.equals("ALL", ignoreCase = true)) return true
    if (isAnatomyOrPhysiologyCategory(targetCategoryId, targetCategoryName)) {
      return isAnatomyOrPhysiologyCategory(book.categoryId, book.categoryName)
    }
    if (isNutritionOrBiochemistryCategory(targetCategoryId, targetCategoryName)) {
      return isNutritionOrBiochemistryCategory(book.categoryId, book.categoryName)
    }
    return book.categoryId.equals(targetCategoryId, ignoreCase = true) ||
      (!targetCategoryName.isNullOrBlank() && book.categoryName.equals(targetCategoryName, ignoreCase = true))
  }

  fun bookMatchesCategory(book: Book, category: NursingCategory): Boolean {
    return bookMatchesCategoryId(book, category.id, category.name)
  }

  /**
   * Returns all published books belonging to [category] (including legacy combined-category books),
   * deduplicated by stable document ID.
   */
  fun filterBooksForCategory(books: List<Book>, category: NursingCategory): List<Book> {
    return filterPublishedBooks(books).filter { bookMatchesCategory(it, category) }
  }

  /**
   * Counts unique published books belonging to [category] without duplicates.
   */
  fun countPublishedBooksForCategory(books: List<Book>, category: NursingCategory): Int {
    return filterBooksForCategory(books, category).size
  }

  /**
   * Recomputes real published book counts for every visible category from the live [books] list,
   * eliminating all hardcoded or stale category counters.
   */
  fun applyRealBookCounts(
    categories: List<NursingCategory>,
    books: List<Book>
  ): List<NursingCategory> {
    val publishedBooks = filterPublishedBooks(books)
    return categories.map { category ->
      val realCount = publishedBooks.count { bookMatchesCategory(it, category) }
      category.copy(bookCount = realCount)
    }
  }

  /**
   * Checks whether [book] belongs to [semester], ensuring legacy Anatomy/Physiology books
   * default to Semester 1 and legacy Nutrition/Biochemistry books default to Semester 2 when
   * semester metadata is missing.
   */
  fun bookMatchesSemester(book: Book, semester: Int): Boolean {
    if (book.semesters.contains(semester)) return true
    if (book.semesters.isNotEmpty()) return false
    return (semester == 1 && isAnatomyOrPhysiologyCategory(book.categoryId, book.categoryName)) ||
      (semester == 2 && isNutritionOrBiochemistryCategory(book.categoryId, book.categoryName))
  }

  /**
   * Checks whether [book] matches [rawQuery] across title, author, publisher, description,
   * original category name, and combined category titles & codes.
   */
  fun bookMatchesSearchQuery(book: Book, rawQuery: String): Boolean {
    val query = rawQuery.trim()
    if (query.isEmpty()) return true
    if (book.title.contains(query, ignoreCase = true) ||
      book.author.contains(query, ignoreCase = true) ||
      book.publisher.contains(query, ignoreCase = true) ||
      book.categoryName.contains(query, ignoreCase = true) ||
      book.description.contains(query, ignoreCase = true)
    ) {
      return true
    }
    if (isAnatomyOrPhysiologyCategory(book.categoryId, book.categoryName)) {
      return COMBINED_ANAT_PHYSIO_NAME.contains(query, ignoreCase = true) ||
        COMBINED_ANAT_PHYSIO_CODE.contains(query, ignoreCase = true) ||
        LEGACY_ANATOMY_CODE.contains(query, ignoreCase = true) ||
        LEGACY_PHYSIOLOGY_CODE.contains(query, ignoreCase = true) ||
        "Applied Anatomy & Physiology".contains(query, ignoreCase = true)
    }
    if (isNutritionOrBiochemistryCategory(book.categoryId, book.categoryName)) {
      return COMBINED_NUTRI_BIOCHEM_NAME.contains(query, ignoreCase = true) ||
        COMBINED_NUTRI_BIOCHEM_CODE.contains(query, ignoreCase = true) ||
        LEGACY_NUTRITION_CODE.contains(query, ignoreCase = true) ||
        LEGACY_BIOCHEMISTRY_CODE.contains(query, ignoreCase = true) ||
        "Nutrition and Biochemistry".contains(query, ignoreCase = true) ||
        "Applied Nutrition and Dietetics".contains(query, ignoreCase = true) ||
        "Applied Biochemistry".contains(query, ignoreCase = true)
    }
    return false
  }

  /**
   * Checks whether [category] matches [rawQuery] in Library subject search.
   */
  fun categoryMatchesSearchQuery(category: NursingCategory, rawQuery: String): Boolean {
    val query = rawQuery.trim()
    if (query.isEmpty()) return true
    if (category.name.contains(query, ignoreCase = true) ||
      category.code.contains(query, ignoreCase = true) ||
      category.description.contains(query, ignoreCase = true)
    ) {
      return true
    }
    if (isAnatomyOrPhysiologyCategory(category)) {
      return "Applied Anatomy & Physiology".contains(query, ignoreCase = true) ||
        LEGACY_ANATOMY_CODE.contains(query, ignoreCase = true) ||
        LEGACY_PHYSIOLOGY_CODE.contains(query, ignoreCase = true)
    }
    if (isNutritionOrBiochemistryCategory(category)) {
      return "Nutrition and Biochemistry".contains(query, ignoreCase = true) ||
        "Applied Nutrition and Dietetics".contains(query, ignoreCase = true) ||
        "Applied Biochemistry".contains(query, ignoreCase = true) ||
        LEGACY_NUTRITION_CODE.contains(query, ignoreCase = true) ||
        LEGACY_BIOCHEMISTRY_CODE.contains(query, ignoreCase = true)
    }
    return false
  }

  /**
   * Matches free-text subject labels (Research Papers, MCQs) against a [NursingCategory],
   * keeping legacy combined-subject items linked to their combined category.
   */
  fun subjectTextMatchesCategory(subjectText: String, category: NursingCategory): Boolean {
    val trimmed = subjectText.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.contains(category.name, ignoreCase = true) ||
      category.name.contains(trimmed, ignoreCase = true)
    ) {
      return true
    }
    if (isAnatomyOrPhysiologyCategory(category)) {
      val lower = trimmed.lowercase()
      return lower.contains("anatomy") || lower.contains("physiology")
    }
    if (isNutritionOrBiochemistryCategory(category)) {
      val lower = trimmed.lowercase()
      return lower.contains("nutrition") || lower.contains("dietetics") || lower.contains("biochemistry")
    }
    return false
  }

  /**
   * Resolves a category from [categories] by ID or suggested name, transparently mapping
   * legacy Anatomy/Physiology and Nutrition/Biochemistry IDs or names to their combined categories.
   */
  fun resolveCategory(
    categories: List<NursingCategory>,
    requestedCategoryId: String? = null,
    suggestedName: String? = null
  ): NursingCategory? {
    if (categories.isEmpty()) return null

    if (isAnatomyOrPhysiologyCategory(requestedCategoryId, suggestedName)) {
      return categories.find { it.id == COMBINED_ANAT_PHYSIO_ID }
        ?: categories.find { isAnatomyOrPhysiologyCategory(it) }
    }

    if (isNutritionOrBiochemistryCategory(requestedCategoryId, suggestedName)) {
      return categories.find { it.id == COMBINED_NUTRI_BIOCHEM_ID }
        ?: categories.find { isNutritionOrBiochemistryCategory(it) }
    }

    if (!requestedCategoryId.isNullOrBlank()) {
      categories.find { it.id.equals(requestedCategoryId.trim(), ignoreCase = true) }?.let { return it }
    }

    if (!suggestedName.isNullOrBlank()) {
      val cleanSuggestion = suggestedName.trim()
      if (cleanSuggestion.contains("anatomy", ignoreCase = true) ||
        cleanSuggestion.contains("physiology", ignoreCase = true)
      ) {
        categories.find { it.id == COMBINED_ANAT_PHYSIO_ID || isAnatomyOrPhysiologyCategory(it) }?.let { return it }
      }
      if (cleanSuggestion.contains("nutrition", ignoreCase = true) ||
        cleanSuggestion.contains("dietetics", ignoreCase = true) ||
        cleanSuggestion.contains("biochemistry", ignoreCase = true)
      ) {
        categories.find { it.id == COMBINED_NUTRI_BIOCHEM_ID || isNutritionOrBiochemistryCategory(it) }?.let { return it }
      }
      categories.find { it.name.equals(cleanSuggestion, ignoreCase = true) }?.let { return it }
      categories.find { it.name.contains(cleanSuggestion, ignoreCase = true) }?.let { return it }
    }

    return null
  }
}
