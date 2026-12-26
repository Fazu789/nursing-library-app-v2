package com.example.data

import com.example.data.model.ClinicalSkillStatus
import com.example.data.model.ClinicalSkillVideo

/**
 * The six core nursing clinical specialties for the Clinical Skills Video Library.
 * [id] values are stable Firestore identifiers enforced by firestore.rules.
 */
enum class ClinicalSpecialty(
  val id: String,
  val displayName: String,
  val shortName: String,
  val subtitle: String,
  val procedureCategories: List<String>
) {
  NURSING_FOUNDATION(
    id = "nursing_foundation",
    displayName = "Nursing Foundation",
    shortName = "Foundation",
    subtitle = "Core bedside assessment, hygiene, asepsis & basic procedures",
    procedureCategories = listOf(
      "Vital Signs & Assessment",
      "Hygiene & Comfort",
      "Infection Control & Asepsis",
      "Medication Administration",
      "Fluid, Electrolytes & Elimination",
      "Wound Care & Bandaging",
      "Other Foundation Procedures"
    )
  ),
  MEDICAL_SURGICAL(
    id = "medical_surgical_nursing",
    displayName = "Medical Surgical Nursing",
    shortName = "Med-Surg",
    subtitle = "Adult acute care, IV therapy, airway, perioperative & ICU skills",
    procedureCategories = listOf(
      "IV Therapy & Venipuncture",
      "Airway & Respiratory Care",
      "Perioperative & Surgical Care",
      "Cardiac & Critical Care",
      "GI & Enteral Procedures",
      "Catheterization & Renal Care",
      "Other Medical-Surgical Procedures"
    )
  ),
  COMMUNITY_HEALTH(
    id = "community_health_nursing",
    displayName = "Community Health Nursing",
    shortName = "Community",
    subtitle = "Home visiting, bag technique, immunization & field screening",
    procedureCategories = listOf(
      "Home Visiting & Bag Technique",
      "Immunization & Cold Chain",
      "Maternal & Child Field Care",
      "Epidemiology & Health Screening",
      "First Aid & Disaster Triage",
      "Health Education & Counseling",
      "Other Community Procedures"
    )
  ),
  CHILD_HEALTH(
    id = "child_health_nursing",
    displayName = "Child Health Nursing (Pediatrics)",
    shortName = "Pediatrics",
    subtitle = "Neonatal care, pediatric assessment, dosing & emergency skills",
    procedureCategories = listOf(
      "Neonatal Care & Resuscitation",
      "Pediatric Assessment & Growth",
      "Pediatric Medication & IV Therapy",
      "Phototherapy & Incubator Care",
      "Pediatric Respiratory & Feeding",
      "Pediatric Emergency Skills",
      "Other Pediatric Procedures"
    )
  ),
  MENTAL_HEALTH(
    id = "mental_health_nursing",
    displayName = "Mental Health Nursing (Psychiatry)",
    shortName = "Psychiatry",
    subtitle = "Mental status examination, therapeutic communication & crisis care",
    procedureCategories = listOf(
      "Mental Status Examination (MSE)",
      "Therapeutic Communication",
      "Crisis Intervention & De-escalation",
      "ECT Nursing Care & Preparation",
      "Psychopharmacology Monitoring",
      "Group & Behavioral Therapies",
      "Other Psychiatric Procedures"
    )
  ),
  OBSTETRICS_GYNAECOLOGY(
    id = "obstetrics_gynaecology_nursing",
    displayName = "Obstetrics and Gynaecology Nursing (OBG)",
    shortName = "OBG",
    subtitle = "Antenatal assessment, partograph, delivery & postnatal care",
    procedureCategories = listOf(
      "Antenatal Assessment & Leopold's",
      "Intranatal & Partograph Monitoring",
      "Conducting Normal Delivery",
      "Postnatal & Episiotomy Care",
      "Newborn Immediate Care",
      "Gynaecological Procedures",
      "Other OBG Procedures"
    )
  );

  companion object {
    val allSpecialties: List<ClinicalSpecialty> = values().toList()
    val validIds: Set<String> = values().map { it.id }.toSet()

    fun fromId(raw: String?): ClinicalSpecialty? {
      if (raw.isNullOrBlank()) return null
      val clean = raw.trim()
      return values().firstOrNull {
        it.id.equals(clean, ignoreCase = true) ||
          it.name.equals(clean, ignoreCase = true) ||
          it.displayName.equals(clean, ignoreCase = true)
      }
    }
  }
}

/**
 * Pure filtering and sorting helpers for Clinical Skills Videos.
 * Contains zero hardcoded or sample clinical videos.
 */
object ClinicalSkillsCatalog {
  val semesters: List<Int> = (1..8).toList()

  fun categoriesForSpecialty(specialty: ClinicalSpecialty, existingVideos: List<ClinicalSkillVideo> = emptyList()): List<String> {
    val customCategories = existingVideos
      .filter { it.specialty == specialty.id }
      .map { it.procedureCategory.trim() }
      .filter { it.isNotEmpty() }
    return (specialty.procedureCategories + customCategories).distinct()
  }

  fun filterVideos(
    videos: List<ClinicalSkillVideo>,
    specialtyId: String? = null,
    semester: Int? = null,
    procedureCategory: String? = null,
    status: ClinicalSkillStatus? = null,
    searchQuery: String = ""
  ): List<ClinicalSkillVideo> {
    val q = searchQuery.trim()
    return videos.filter { video ->
      val matchesSpecialty = specialtyId.isNullOrBlank() || video.specialty == specialtyId
      val matchesSemester = semester == null || video.semesters.contains(semester)
      val matchesCategory = procedureCategory.isNullOrBlank() ||
        video.procedureCategory.equals(procedureCategory.trim(), ignoreCase = true)
      val matchesStatus = status == null || video.status == status
      val matchesQuery = q.isEmpty() ||
        video.title.contains(q, ignoreCase = true) ||
        video.procedureName.contains(q, ignoreCase = true) ||
        video.procedureCategory.contains(q, ignoreCase = true) ||
        video.description.contains(q, ignoreCase = true) ||
        video.learningObjectives.any { it.contains(q, ignoreCase = true) } ||
        video.precautions.contains(q, ignoreCase = true) ||
        (ClinicalSpecialty.fromId(video.specialty)?.displayName?.contains(q, ignoreCase = true) == true)
      matchesSpecialty && matchesSemester && matchesCategory && matchesStatus && matchesQuery
    }
  }

  fun publishedCountForSpecialty(videos: List<ClinicalSkillVideo>, specialty: ClinicalSpecialty): Int {
    return videos.count { it.specialty == specialty.id && it.isPublished }
  }
}
