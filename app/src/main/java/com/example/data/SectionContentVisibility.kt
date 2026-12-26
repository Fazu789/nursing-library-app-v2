package com.example.data

import com.example.data.model.Book
import com.example.data.model.ClinicalSkillVideo
import com.example.data.model.PreviousYearPaper
import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.SyllabusEntry
import com.example.data.model.SyllabusProgrammeType

/**
 * Unified UI visibility state for any Firebase-backed content section or subsection.
 *
 * Contract:
 * - [HasContent]: At least one genuinely published, student-visible resource exists.
 *   Coming Soon banners and empty placeholders MUST be hidden.
 * - [Loading]: Cloud Firestore data is still loading and no published content has arrived yet.
 *   Coming Soon banners MUST NOT be shown (prevents cold-start flicker).
 * - [Error]: Cloud Firestore read/sync failed and no published content is cached.
 *   Coming Soon banners MUST NOT be shown; render an explicit error + retry state instead.
 * - [Empty]: Data loaded cleanly with zero genuinely published resources for this exact section.
 *   This is the ONLY state where Coming Soon banners or empty-section placeholders may appear.
 */
sealed interface SectionContentState {
  data object Loading : SectionContentState
  data class Error(val message: String) : SectionContentState
  data object Empty : SectionContentState
  data class HasContent(val publishedCount: Int) : SectionContentState
}

/**
 * Pure, single-source-of-truth resolver for dynamic Coming Soon visibility across all
 * Nursing Library sections and subsections.
 *
 * Strictly applies student-visible publication rules so drafts, verified-but-unpublished PYQs,
 * inactive books, sample reference entries, and pending resources never hide a Coming Soon banner.
 */
object SectionContentVisibility {

  fun resolveState(
    publishedCount: Int,
    isLoading: Boolean,
    errorMessage: String?
  ): SectionContentState {
    if (publishedCount > 0) {
      return SectionContentState.HasContent(publishedCount)
    }
    if (isLoading) {
      return SectionContentState.Loading
    }
    val trimmedError = errorMessage?.trim().orEmpty()
    if (trimmedError.isNotEmpty()) {
      return SectionContentState.Error(trimmedError)
    }
    return SectionContentState.Empty
  }

  fun shouldShowComingSoon(
    publishedCount: Int,
    isLoading: Boolean,
    errorMessage: String?
  ): Boolean = resolveState(publishedCount, isLoading, errorMessage) is SectionContentState.Empty

  // --- Books (/books) ---

  /** Genuine published books (active, deduplicated; excludes inactive/rejected/pending items). */
  fun publishedBooks(books: List<Book>): List<Book> {
    return SubjectCategoryCatalog.filterPublishedBooks(books)
  }

  fun publishedBooksForSemester(books: List<Book>, semester: Int): List<Book> {
    return publishedBooks(books).filter { it.semesters.contains(semester) }
  }

  // --- Previous Year Question Papers (/previous_year_papers + active legacy PYQ /books) ---

  /**
   * Genuine published PYQ PDFs visible to students (status == PUBLISHED with valid PDF,
   * mapped to a recognized university and B.Sc. Nursing semester 1..7).
   * Strictly excludes DRAFT, VERIFIED (unpublished), non-PDF, and inactive items.
   */
  fun publishedPyqPapers(
    previousYearPapers: List<PreviousYearPaper>,
    books: List<Book>
  ): List<Book> {
    val merged = PyqCatalog.mergePublishedPapers(previousYearPapers, books)
    return PyqCatalog.publishedQuestionPapers(merged).filter { paper ->
      PyqCatalog.resolveUniversityForBook(paper) != null &&
        paper.semesters.any { it in 1..7 }
    }
  }

  fun publishedPyqPapersForUniversity(
    mergedPyqBooks: List<Book>,
    universityId: String
  ): List<Book> {
    return PyqCatalog.filterPapersForUniversity(mergedPyqBooks, universityId)
  }

  fun publishedPyqPapersForSemester(
    mergedPyqBooks: List<Book>,
    universityId: String,
    semester: Int
  ): List<Book> {
    return PyqCatalog.filterPapersForUniversitySemester(mergedPyqBooks, universityId, semester)
  }

  fun publishedPyqPapersForSubject(
    mergedPyqBooks: List<Book>,
    universityId: String,
    semester: Int,
    subjectId: String
  ): List<Book> {
    return PyqCatalog.filterPapers(mergedPyqBooks, universityId, semester, subjectId)
  }

  // --- Syllabus (/syllabus) ---

  /** Genuine published syllabus entries for a specific programme (strictly status == PUBLISHED). */
  fun publishedSyllabusForProgramme(
    entries: List<SyllabusEntry>,
    programme: SyllabusProgrammeType
  ): List<SyllabusEntry> {
    return entries.filter { it.isPublished && it.programme == programme }
  }

  /** B.Sc. Nursing published syllabus entries for one specific semester (1..8). */
  fun publishedBscSyllabusForSemester(
    entries: List<SyllabusEntry>,
    semester: Int
  ): List<SyllabusEntry> {
    return entries.filter {
      it.isPublished &&
        it.programme == SyllabusProgrammeType.BSC &&
        it.effectiveSemesters.contains(semester)
    }
  }

  /** M.Sc. Nursing published syllabus entries scoped optionally by specialization and/or academic year (1..2). */
  fun publishedMscSyllabus(
    entries: List<SyllabusEntry>,
    specialty: String? = null,
    academicYear: Int? = null
  ): List<SyllabusEntry> {
    val normalizedSpec = specialty?.trim().orEmpty()
    return entries.filter { entry ->
      entry.isPublished &&
        entry.programme == SyllabusProgrammeType.MSC &&
        (normalizedSpec.isEmpty() || entry.specialty.equals(normalizedSpec, ignoreCase = true)) &&
        (academicYear == null || entry.academicYear == academicYear)
    }
  }

  /** Nursing Practitioner (NP) published syllabus entries scoped optionally by specialty. */
  fun publishedNpSyllabus(
    entries: List<SyllabusEntry>,
    specialty: String? = null
  ): List<SyllabusEntry> {
    val normalizedSpec = specialty?.trim().orEmpty()
    return entries.filter { entry ->
      entry.isPublished &&
        entry.programme == SyllabusProgrammeType.NP &&
        (normalizedSpec.isEmpty() || entry.specialty.equals(normalizedSpec, ignoreCase = true))
    }
  }

  // --- Research Papers (/research_papers) ---

  /** Genuine published research papers (strictly status == PUBLISHED and not a sample reference). */
  fun publishedResearchPapers(papers: List<ResearchPaper>): List<ResearchPaper> {
    return papers
      .filter { it.status == ResearchPaperStatus.PUBLISHED && !it.isSampleReference }
      .distinctBy { it.id }
  }

  // --- Clinical Skills (/clinical_skills) ---

  /**
   * Genuine published clinical skills videos (strictly status == PUBLISHED),
   * independently scoped by specialty, semester, and procedure category / content type.
   */
  fun publishedClinicalSkills(
    videos: List<ClinicalSkillVideo>,
    specialtyId: String? = null,
    semester: Int? = null,
    procedureCategory: String? = null
  ): List<ClinicalSkillVideo> {
    val published = videos.filter { it.isPublished }
    return ClinicalSkillsCatalog.filterVideos(
      videos = published,
      specialtyId = specialtyId,
      semester = semester,
      procedureCategory = procedureCategory
    )
  }

  // --- Competitive Books (/competitive_books) ---

  /**
   * Genuine published competitive exam preparation books (strictly status == PUBLISHED and isPublishedFlag == true),
   * optionally scoped to a specific exam category ID. Drafts are never included.
   */
  fun publishedCompetitiveBooks(
    books: List<CompetitiveBook>,
    categoryId: String? = null
  ): List<CompetitiveBook> {
    val normalizedCategory = categoryId?.trim().orEmpty()
    return books
      .filter { book ->
        book.isPublished &&
          (normalizedCategory.isEmpty() || book.examCategoryIds.any { it.equals(normalizedCategory, ignoreCase = true) })
      }
      .distinctBy { it.id }
  }
}
