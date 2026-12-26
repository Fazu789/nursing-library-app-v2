package com.example.data

import com.example.data.model.Book

/**
 * Single source of truth for the Previous Year Question Papers (PYQ) hierarchy:
 * Home -> Previous Year Papers -> University -> Semester (1–7) -> Subject -> PDF Papers.
 *
 * Prepared for future admin uploads into the existing Firestore `/books` collection
 * (`bookType = "QUESTION_PAPER"`, `isActive = true`, `universityId`, `semesters`, `pyqSubjectId`,
 * and a valid direct HTTPS or Google Drive PDF link) without requiring Firestore rules changes.
 */
data class PyqUniversity(
  val id: String,
  val name: String,
  val shortName: String,
  val location: String,
  val aliases: Set<String> = emptySet()
)

data class PyqSubject(
  val id: String,
  val name: String,
  val semester: Int,
  val aliases: Set<String> = emptySet(),
  val linkedCategoryIds: Set<String> = emptySet()
)

object PyqCatalog {

  const val UNIVERSITY_JAMMU_ID = "university_of_jammu"
  const val UNIVERSITY_KASHMIR_ID = "university_of_kashmir"
  const val UNIVERSITY_IUST_ID = "iust"

  /** Exactly 3 supported universities. */
  val universities: List<PyqUniversity> = listOf(
    PyqUniversity(
      id = UNIVERSITY_JAMMU_ID,
      name = "University of Jammu",
      shortName = "University of Jammu",
      location = "Jammu, J&K",
      aliases = setOf(
        "university_of_jammu",
        "university of jammu",
        "jammu university",
        "ju",
        "u Jammu"
      )
    ),
    PyqUniversity(
      id = UNIVERSITY_KASHMIR_ID,
      name = "University of Kashmir",
      shortName = "University of Kashmir",
      location = "Srinagar, J&K",
      aliases = setOf(
        "university_of_kashmir",
        "university of kashmir",
        "kashmir university",
        "ku"
      )
    ),
    PyqUniversity(
      id = UNIVERSITY_IUST_ID,
      name = "IUST (Islamic University of Science & Technology)",
      shortName = "IUST",
      location = "Awantipora, J&K",
      aliases = setOf(
        "iust",
        "islamic university of science & technology",
        "islamic university of science and technology",
        "iust (islamic university of science & technology)",
        "iust awantipora"
      )
    )
  )

  /** Only Semesters 1 through 7 are defined for PYQ papers (no Semester 8). */
  val semesters: List<Int> = (1..7).toList()

  /**
   * Exact semester-wise PYQ subjects shared across all three universities.
   * No extra subjects and no Semester 8 subjects are added.
   */
  val subjects: List<PyqSubject> = listOf(
    // Semester 1
    PyqSubject(
      id = "pyq_s1_anatomy_physiology",
      name = "Anatomy and Physiology",
      semester = 1,
      aliases = setOf(
        "anatomy and physiology",
        "anatomy & physiology",
        "applied anatomy and applied physiology",
        "applied anatomy",
        "applied physiology"
      ),
      linkedCategoryIds = setOf(
        SubjectCategoryCatalog.COMBINED_ANAT_PHYSIO_ID,
        SubjectCategoryCatalog.LEGACY_ANATOMY_ID,
        SubjectCategoryCatalog.LEGACY_PHYSIOLOGY_ID
      )
    ),
    PyqSubject(
      id = "pyq_s1_sociology_psychology",
      name = "Sociology and Psychology",
      semester = 1,
      aliases = setOf(
        "sociology and psychology",
        "sociology & psychology",
        "applied sociology and applied psychology",
        "applied sociology",
        "applied psychology"
      ),
      linkedCategoryIds = setOf("inc_socio", "inc_psycho")
    ),

    // Semester 2
    PyqSubject(
      id = "pyq_s2_biochemistry_nutrition",
      name = "Biochemistry and Nutrition",
      semester = 2,
      aliases = setOf(
        "biochemistry and nutrition",
        "biochemistry & nutrition",
        "nutrition & biochemistry",
        "nutrition and biochemistry",
        "applied biochemistry",
        "applied nutrition and dietetics"
      ),
      linkedCategoryIds = setOf(
        SubjectCategoryCatalog.COMBINED_NUTRI_BIOCHEM_ID,
        SubjectCategoryCatalog.LEGACY_BIOCHEMISTRY_ID,
        SubjectCategoryCatalog.LEGACY_NUTRITION_ID
      )
    ),
    PyqSubject(
      id = "pyq_s2_nursing_foundation",
      name = "Nursing Foundation",
      semester = 2,
      aliases = setOf(
        "nursing foundation",
        "nursing foundations",
        "nursing foundations i and ii",
        "nursing foundation i",
        "nursing foundation ii"
      ),
      linkedCategoryIds = setOf("inc_found")
    ),

    // Semester 3
    PyqSubject(
      id = "pyq_s3_msn_1",
      name = "Medical Surgical Nursing-I",
      semester = 3,
      aliases = setOf(
        "medical surgical nursing-i",
        "medical surgical nursing i",
        "medical surgical nursing 1",
        "medical-surgical nursing-i",
        "adult health nursing i",
        "adult health nursing i (medical-surgical nursing i)"
      ),
      linkedCategoryIds = setOf("inc_adult1")
    ),
    PyqSubject(
      id = "pyq_s3_microbiology_infection_control",
      name = "Microbiology and Infection Control",
      semester = 3,
      aliases = setOf(
        "microbiology and infection control",
        "microbiology & infection control",
        "applied microbiology and infection control",
        "applied microbiology and infection control including safety",
        "microbiology"
      ),
      linkedCategoryIds = setOf("inc_micro")
    ),

    // Semester 4
    PyqSubject(
      id = "pyq_s4_pharmacology_pathology_genetics",
      name = "Pharmacology, Pathology and Genetics",
      semester = 4,
      aliases = setOf(
        "pharmacology, pathology and genetics",
        "pharmacology pathology and genetics",
        "pharmacology, pathology & genetics",
        "pharmacology i and ii",
        "pathology i and ii and genetics",
        "pharmacology",
        "pathology and genetics"
      ),
      linkedCategoryIds = setOf("inc_pharma", "inc_patho")
    ),
    PyqSubject(
      id = "pyq_s4_msn_2",
      name = "Medical Surgical Nursing-II",
      semester = 4,
      aliases = setOf(
        "medical surgical nursing-ii",
        "medical surgical nursing ii",
        "medical surgical nursing 2",
        "medical-surgical nursing-ii",
        "adult health nursing ii",
        "adult health nursing ii (medical-surgical nursing ii)"
      ),
      linkedCategoryIds = setOf("inc_adult2")
    ),

    // Semester 5
    PyqSubject(
      id = "pyq_s5_chn_1",
      name = "Community Health Nursing-I",
      semester = 5,
      aliases = setOf(
        "community health nursing-i",
        "community health nursing i",
        "community health nursing 1",
        "community health nursing i including environmental science and epidemiology"
      ),
      linkedCategoryIds = setOf("inc_comm1")
    ),
    PyqSubject(
      id = "pyq_s5_nursing_education",
      name = "Nursing Education",
      semester = 5,
      aliases = setOf(
        "nursing education",
        "educational technology / nursing education",
        "educational technology"
      ),
      linkedCategoryIds = setOf("inc_edu")
    ),

    // Semester 6
    PyqSubject(
      id = "pyq_s6_mental_health_nursing",
      name = "Mental Health Nursing",
      semester = 6,
      aliases = setOf(
        "mental health nursing",
        "mental health nursing i and ii",
        "psychiatric nursing"
      ),
      linkedCategoryIds = setOf("inc_mental")
    ),
    PyqSubject(
      id = "pyq_s6_child_health_nursing",
      name = "Child Health Nursing",
      semester = 6,
      aliases = setOf(
        "child health nursing",
        "child health nursing i and ii",
        "child health nursing i and ii (paediatrics)",
        "paediatric nursing",
        "pediatric nursing"
      ),
      linkedCategoryIds = setOf("inc_child")
    ),
    PyqSubject(
      id = "pyq_s6_nursing_management_leadership",
      name = "Nursing Management and Leadership",
      semester = 6,
      aliases = setOf(
        "nursing management and leadership",
        "nursing management & leadership",
        "nursing management"
      ),
      linkedCategoryIds = setOf("inc_mgmt")
    ),

    // Semester 7
    PyqSubject(
      id = "pyq_s7_obg",
      name = "Obstetrics and Gynaecology",
      semester = 7,
      aliases = setOf(
        "obstetrics and gynaecology",
        "obstetrics & gynaecology",
        "obstetrics and gynecology",
        "midwifery / obstetrics and gynaecology (obg) nursing i and ii",
        "obg nursing",
        "midwifery"
      ),
      linkedCategoryIds = setOf("inc_obg")
    ),
    PyqSubject(
      id = "pyq_s7_chn_2",
      name = "Community Health Nursing-II",
      semester = 7,
      aliases = setOf(
        "community health nursing-ii",
        "community health nursing ii",
        "community health nursing 2"
      ),
      linkedCategoryIds = setOf("inc_comm2")
    ),
    PyqSubject(
      id = "pyq_s7_nursing_research_statistics",
      name = "Nursing Research and Statistics",
      semester = 7,
      aliases = setOf(
        "nursing research and statistics",
        "nursing research & statistics",
        "introduction to nursing research and statistics"
      ),
      linkedCategoryIds = setOf("inc_res")
    )
  )

  fun findUniversityById(universityId: String?): PyqUniversity? {
    val token = normalize(universityId)
    if (token.isEmpty()) return null
    return universities.firstOrNull { uni ->
      normalize(uni.id) == token ||
        normalize(uni.name) == token ||
        uni.aliases.any { normalize(it) == token }
    }
  }

  fun subjectsForSemester(semester: Int): List<PyqSubject> {
    if (semester !in 1..7) return emptyList()
    return subjects.filter { it.semester == semester }
  }

  fun findSubjectById(subjectId: String?): PyqSubject? {
    val token = normalize(subjectId)
    if (token.isEmpty()) return null
    return subjects.firstOrNull { normalize(it.id) == token }
  }

  private fun normalize(value: String?): String {
    return value
      ?.trim()
      ?.lowercase()
      ?.replace(Regex("\\s+"), " ")
      .orEmpty()
  }

  /**
   * Combines published records from the dedicated `previous_year_papers` collection with any
   * existing legacy published PYQ documents from `/books`, deduplicated by stable document ID.
   * Unpublished/DRAFT records and records without valid PDF links are strictly excluded.
   */
  fun mergePublishedPapers(
    previousYearPapers: List<com.example.data.model.PreviousYearPaper>,
    legacyBooks: List<Book>
  ): List<Book> {
    val dedicatedPublished = previousYearPapers
      .filter { it.isPublished && it.hasValidPdf }
      .map { it.toReadableBook() }
    val legacyPublished = publishedQuestionPapers(legacyBooks)
    return SubjectCategoryCatalog.deduplicateBooks(dedicatedPublished + legacyPublished)
  }

  /**
   * Returns all genuine published Firebase PYQ PDF records (active, marked as Question Paper,
   * backed by a valid direct HTTPS or Google Drive PDF URL, deduplicated by document ID).
   */
  fun publishedQuestionPapers(books: List<Book>): List<Book> {
    return SubjectCategoryCatalog.filterPublishedBooks(books)
      .filter { it.isPublishedQuestionPaperPdf }
  }

  fun matchesUniversity(book: Book, university: PyqUniversity): Boolean {
    val candidates = listOfNotNull(
      book.universityId,
      book.universityName,
      book.publisher,
      book.sourceLabel
    ).map { normalize(it) }.filter { it.isNotEmpty() }

    if (candidates.isEmpty()) return false

    val accepted = buildSet {
      add(normalize(university.id))
      add(normalize(university.name))
      add(normalize(university.shortName))
      university.aliases.forEach { add(normalize(it)) }
    }

    return candidates.any { candidate ->
      candidate in accepted || when (university.id) {
        UNIVERSITY_JAMMU_ID -> candidate.contains("university of jammu") || candidate.contains("jammu university")
        UNIVERSITY_KASHMIR_ID -> candidate.contains("university of kashmir") || candidate.contains("kashmir university")
        UNIVERSITY_IUST_ID -> candidate == "iust" ||
          candidate.contains("iust") ||
          candidate.contains("islamic university of science")
        else -> false
      }
    }
  }

  fun matchesSemester(book: Book, semester: Int): Boolean {
    return semester in 1..7 && book.semesters.contains(semester)
  }

  fun matchesSubject(book: Book, subject: PyqSubject): Boolean {
    val rawPyqId = normalize(book.pyqSubjectId)
    if (rawPyqId.isNotEmpty()) {
      return rawPyqId == normalize(subject.id)
    }

    val nameCandidates = listOfNotNull(
      book.pyqSubjectName,
      book.categoryName
    ).map { normalize(it) }.filter { it.isNotEmpty() }

    val acceptedNames = buildSet {
      add(normalize(subject.name))
      subject.aliases.forEach { add(normalize(it)) }
    }

    if (nameCandidates.any { it in acceptedNames }) {
      return true
    }

    val rawCatId = normalize(book.categoryId)
    if (rawCatId.isNotEmpty() && subject.linkedCategoryIds.any { normalize(it) == rawCatId }) {
      return true
    }

    return false
  }

  fun resolveUniversityForBook(book: Book): PyqUniversity? {
    return universities.firstOrNull { matchesUniversity(book, it) }
  }

  fun filterPapersForUniversity(books: List<Book>, universityId: String): List<Book> {
    val university = findUniversityById(universityId) ?: return emptyList()
    return publishedQuestionPapers(books).filter { paper ->
      matchesUniversity(paper, university) &&
        paper.semesters.any { it in 1..7 } &&
        subjects.any { subj -> matchesSemester(paper, subj.semester) && matchesSubject(paper, subj) }
    }
  }

  fun filterPapersForUniversitySemester(
    books: List<Book>,
    universityId: String,
    semester: Int
  ): List<Book> {
    if (semester !in 1..7) return emptyList()
    val university = findUniversityById(universityId) ?: return emptyList()
    val allowedSubjects = subjectsForSemester(semester)
    return publishedQuestionPapers(books).filter { paper ->
      matchesUniversity(paper, university) &&
        matchesSemester(paper, semester) &&
        allowedSubjects.any { matchesSubject(paper, it) }
    }
  }

  fun filterPapers(
    books: List<Book>,
    universityId: String,
    semester: Int,
    subjectId: String
  ): List<Book> {
    if (semester !in 1..7) return emptyList()
    val university = findUniversityById(universityId) ?: return emptyList()
    val subject = subjectsForSemester(semester).firstOrNull { it.id == subjectId } ?: return emptyList()
    return publishedQuestionPapers(books).filter { paper ->
      matchesUniversity(paper, university) &&
        matchesSemester(paper, semester) &&
        matchesSubject(paper, subject)
    }
  }

  fun countPapersForUniversity(books: List<Book>, universityId: String): Int {
    return filterPapersForUniversity(books, universityId).size
  }

  fun countPapersForUniversitySemester(books: List<Book>, universityId: String, semester: Int): Int {
    return filterPapersForUniversitySemester(books, universityId, semester).size
  }

  fun countPapers(books: List<Book>, universityId: String, semester: Int, subjectId: String): Int {
    return filterPapers(books, universityId, semester, subjectId).size
  }
}
