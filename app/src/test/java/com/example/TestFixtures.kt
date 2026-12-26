package com.example

import com.example.data.model.ResearchPaper
import com.example.data.model.ResearchPaperStatus
import com.example.data.model.ResearchType
import com.example.data.model.UserAccount
import com.example.data.model.UserRole

/**
 * Strictly test-only user and research fixtures for local Robolectric unit tests
 * (`useCloudBackend = false`). Never bundled into `app/src/main`.
 */
object TestFixtures {

  val testStudent = UserAccount(
    id = "usr_student_faizan",
    email = "faizan@nursing.edu",
    fullName = "Faizan Magray",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing (4-Year / 8-Semester INC)",
    institution = "Government College of Nursing",
    semesterOrYear = 5,
    bookmarkedBookIds = setOf("b1", "b2"),
    savedPaperIds = setOf("rp1"),
    isActive = true
  )

  val testStudent2 = UserAccount(
    id = "usr_student_priyanka",
    email = "priyanka@nursing.edu",
    fullName = "Priyanka Sharma",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing (4-Year / 8-Semester INC)",
    institution = "AIIMS College of Nursing",
    semesterOrYear = 3,
    bookmarkedBookIds = setOf("b3"),
    isActive = true
  )

  val testTeacher = UserAccount(
    id = "usr_teacher_rajesh",
    email = "rajesh.kumar@nursing.edu",
    fullName = "Prof. Rajesh Kumar",
    role = UserRole.TEACHER,
    course = "Nursing Faculty & Clinical Instruction",
    institution = "College of Nursing & Health Sciences",
    semesterOrYear = 1,
    isActive = true
  )

  val testAdmin = UserAccount(
    id = "usr_admin_sarah",
    email = "admin@nursinglibrary.org",
    fullName = "Dr. Sarah Jenkins",
    role = UserRole.ADMIN,
    course = "Nursing Administration",
    institution = "Nursing Library Central",
    semesterOrYear = 1,
    isActive = true
  )

  val defaultTestUsers: List<UserAccount> = listOf(
    testStudent,
    testStudent2,
    testTeacher,
    testAdmin
  )

  val sampleManagedResearchPapers: List<ResearchPaper> = listOf(
    ResearchPaper(
      id = "test_rp_published",
      title = "Nurse-Driven Early Mobility Protocol in Post-Surgical ICU",
      authors = "Dr. M. Nair, RN PhD",
      publicationYear = 2025,
      researchType = ResearchType.CLINICAL_TRIAL,
      subject = "Adult Health (Medical-Surgical) Nursing I and II",
      journal = "Critical Care Nursing Quarterly",
      doi = "10.1097/ccnq.2025.101",
      evidenceLevel = "Level I (RCT)",
      abstractText = "Structured bedside mobility checklists reduced ICU length of stay.",
      keyFindings = listOf("Average ICU stay shortened by 1.6 days."),
      clinicalImplication = "Initiate passive range-of-motion within 24 hours post-op.",
      pdfUrl = "https://journals.example.org/icu/mobility_2025.pdf",
      keywords = listOf("mobility", "ICU", "nursing"),
      status = ResearchPaperStatus.PUBLISHED,
      createdBy = testAdmin.id,
      isSampleReference = false
    ),
    ResearchPaper(
      id = "test_rp_draft",
      title = "Draft Pediatric Pain Assessment Scale Validation",
      authors = "Dr. K. Iyer, MSN",
      publicationYear = 2025,
      researchType = ResearchType.ORIGINAL_STUDY,
      subject = "Child Health Nursing I and II (Paediatrics)",
      journal = "Pediatric Nursing Review",
      doi = "10.1097/pnr.2025.202",
      evidenceLevel = "Level II (Clinical Research)",
      abstractText = "Draft manuscript pending peer verification.",
      keyFindings = listOf("Inter-rater reliability alpha 0.91."),
      clinicalImplication = "Pending final approval before clinical rollout.",
      pdfUrl = null,
      keywords = listOf("pediatrics", "pain"),
      status = ResearchPaperStatus.DRAFT,
      createdBy = testAdmin.id,
      isSampleReference = false
    )
  )
}
