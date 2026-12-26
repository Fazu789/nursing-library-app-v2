package com.example.data

import com.example.data.model.*

object MockDataProvider {

  val categories: List<NursingCategory> = listOf(
    SubjectCategoryCatalog.combinedAnatomyPhysiologyCategory(bookCount = 0),
    NursingCategory(
      id = "inc_socio",
      name = "Applied Sociology",
      code = "SOCI 115",
      iconName = "Public",
      description = "Social stratification, family dynamics, cultural practices, caste/class and healthcare disparities in India",
      semesters = listOf(1),
      bookCount = 0,
      colorHex = 0xFF0D9488L,
      keyCompetencies = listOf("Social impact on health", "Indian rural/urban sociology", "Social problems & rehabilitation")
    ),
    NursingCategory(
      id = "inc_psycho",
      name = "Applied Psychology",
      code = "PSYC 120",
      iconName = "Psychology",
      description = "Human behavior, cognitive learning, personality, stress coping mechanisms & psychological assessment",
      semesters = listOf(1),
      bookCount = 0,
      colorHex = 0xFF9333EAL,
      keyCompetencies = listOf("Therapeutic patient rapport", "Stress coping & defense mechanisms", "Psychological testing")
    ),
    NursingCategory(
      id = "inc_found",
      name = "Nursing Foundation I and II",
      code = "N-NF(I&II) 125/130",
      iconName = "School",
      description = "Core nursing practice, vital signs, aseptic technique, first aid, BCLS & holistic patient care",
      semesters = listOf(1, 2),
      bookCount = 0,
      colorHex = 0xFF00695CL,
      integratedModules = listOf("First Aid", "Basic Cardiopulmonary Life Support (BCLS)", "Health Assessment"),
      keyCompetencies = listOf("Standard aseptic precautions", "Vital signs monitoring", "BCLS CPR protocol", "Health assessment")
    ),
    SubjectCategoryCatalog.combinedNutritionBiochemistryCategory(bookCount = 0),
    NursingCategory(
      id = "inc_pharma",
      name = "Pharmacology I and II",
      code = "PHAR 205/210",
      iconName = "Medication",
      description = "Pharmacokinetics, pharmacodynamics, clinical drug classes, safe titration & prescribing fundamentals",
      semesters = listOf(3, 4),
      bookCount = 0,
      colorHex = 0xFF059669L,
      integratedModules = listOf("Fundamentals of Prescribing"),
      keyCompetencies = listOf("Safe medication administration", "Nurse prescribing principles", "High-alert drug calculations")
    ),
    NursingCategory(
      id = "inc_patho",
      name = "Pathology I and II and Genetics",
      code = "PATH 215/220",
      iconName = "Coronavirus",
      description = "General and systemic pathology, clinical hematology, oncopathology and chromosomal genetic syndromes",
      semesters = listOf(3, 4),
      bookCount = 0,
      colorHex = 0xFFBE123CL,
      keyCompetencies = listOf("Pathophysiology of cellular injury", "Biopsy & lab test interpretation", "Genetic counseling")
    ),
    NursingCategory(
      id = "inc_micro",
      name = "Applied Microbiology and Infection Control",
      code = "MICR 225",
      iconName = "Security",
      description = "Medical bacteriology, virology, immunology, biomedical waste (BMW) rules & hospital infection safety",
      semesters = listOf(3),
      bookCount = 0,
      colorHex = 0xFF2563EBL,
      integratedModules = listOf("Hospital Infection Control & Safety"),
      keyCompetencies = listOf("BMW management protocols", "Hospital-acquired infection control", "Antimicrobial stewardship")
    ),
    NursingCategory(
      id = "inc_adult",
      name = "Adult Health (Medical-Surgical) Nursing I and II",
      code = "N-AHN(I&II) 230/235",
      iconName = "LocalHospital",
      description = "Comprehensive adult medical, surgical, oncology, critical care, perioperative, BCLS & geriatric nursing",
      semesters = listOf(3, 4),
      bookCount = 0,
      colorHex = 0xFF0284C7L,
      integratedModules = listOf("Basic Cardiopulmonary Life Support (BCLS)", "Geriatric Nursing", "Palliative Care"),
      keyCompetencies = listOf("Perioperative surgical care", "Critical care & ICU hemodynamic triage", "Geriatric assessment")
    ),
    NursingCategory(
      id = "inc_child",
      name = "Child Health Nursing I and II (Paediatrics)",
      code = "N-CHN(I&II) 305/310",
      iconName = "ChildCare",
      description = "Neonatal growth, IMNCI, newborn resuscitation, pediatric illness management & pediatric life support",
      semesters = listOf(5, 6),
      bookCount = 0,
      colorHex = 0xFFF59E0BL,
      integratedModules = listOf("Essential Newborn Care (ENBC)", "Facility-Based Newborn Care (FBNBC)", "IMNCI", "Paediatric Life Support (PLS)"),
      keyCompetencies = listOf("IMNCI clinical guidelines", "Neonatal resuscitation (NRP)", "Pediatric developmental milestones")
    ),
    NursingCategory(
      id = "inc_comm",
      name = "Community Health Nursing I and II",
      code = "N-COM(I&II) 315/320",
      iconName = "Groups",
      description = "Primary healthcare, national health programs, epidemiology, family health records & environmental health",
      semesters = listOf(5, 7),
      bookCount = 0,
      colorHex = 0xFF16A34AL,
      integratedModules = listOf("Environmental Science and Epidemiology"),
      keyCompetencies = listOf("Epidemiological surveillance", "National Immunization Schedule (NIS)", "Sub-center / PHC management")
    ),
    NursingCategory(
      id = "inc_mental",
      name = "Mental Health Nursing I and II (Psychiatry)",
      code = "N-MHN(I&II) 325/330",
      iconName = "PsychologyAlt",
      description = "Psychiatric assessments, therapeutic communication, de-escalation, psychopharmacology & Mental Healthcare Act",
      semesters = listOf(5, 6),
      bookCount = 0,
      colorHex = 0xFFE11D48L,
      keyCompetencies = listOf("Mental status examination (MSE)", "Suicide risk mitigation", "De-escalation protocols")
    ),
    NursingCategory(
      id = "inc_obg",
      name = "Midwifery / Obstetrics and Gynaecology (OBG) Nursing I and II",
      code = "N-MID(I&II) 335/340",
      iconName = "PregnantWoman",
      description = "Antenatal, intranatal, postnatal care, partograph, high-risk obstetrics, SBA & Safe Delivery App",
      semesters = listOf(6, 7),
      bookCount = 0,
      colorHex = 0xFF8B5CF6L,
      integratedModules = listOf("Safe Delivery App", "Skilled Birth Attendant (SBA) Modules"),
      keyCompetencies = listOf("Active management of 3rd stage of labor", "Partograph plotting", "Postpartum hemorrhage (PPH) bundle")
    ),
    NursingCategory(
      id = "inc_res",
      name = "Nursing Research and Statistics",
      code = "N-RES 405",
      iconName = "BarChart",
      description = "Quantitative/qualitative designs, sampling, biostatistics, data collection & evidence-based practice",
      semesters = listOf(7),
      bookCount = 0,
      colorHex = 0xFF4F46E5L,
      keyCompetencies = listOf("Research proposal formulation", "Biostatistical analysis", "EBP clinical appraisal")
    ),
    NursingCategory(
      id = "inc_edu",
      name = "Educational Technology and Nursing Education",
      code = "N-EDU 345",
      iconName = "AutoStories",
      description = "Curriculum design, teaching methodologies, audiovisual aids, OSCE and clinical student evaluation",
      semesters = listOf(5),
      bookCount = 0,
      colorHex = 0xFF0891B2L,
      keyCompetencies = listOf("OSCE station designing", "Lesson plan preparation", "Clinical competency assessment")
    ),
    NursingCategory(
      id = "inc_mgmt",
      name = "Nursing Management and Leadership",
      code = "N-MGT 350",
      iconName = "ManageAccounts",
      description = "Ward management, duty rosters, patient acuity, NABH quality standards, delegation & conflict resolution",
      semesters = listOf(6),
      bookCount = 0,
      colorHex = 0xFF475569L,
      keyCompetencies = listOf("Nurse staffing formulas", "NABH accreditation audits", "Hospital ward governance")
    ),
    NursingCategory(
      id = "inc_eng",
      name = "Communicative English",
      code = "ENGL 101",
      iconName = "RecordVoiceOver",
      description = "Medical terminology, nursing documentation, nurse-patient interaction & clinical handover communication",
      semesters = listOf(1),
      bookCount = 0,
      colorHex = 0xFF0284C7L,
      keyCompetencies = listOf("ISBAR clinical handover", "Medical record charting", "Professional therapeutic dialogue")
    ),
    NursingCategory(
      id = "inc_info",
      name = "Health/Nursing Informatics and Technology",
      code = "INFO 145",
      iconName = "LaptopMac",
      description = "Electronic health records (EHR), telemedicine, hospital information systems (HIS) & digital health ethics",
      semesters = listOf(2),
      bookCount = 0,
      colorHex = 0xFF059669L,
      keyCompetencies = listOf("EHR documentation systems", "Digital health security & patient privacy", "Tele-nursing")
    ),
    NursingCategory(
      id = "inc_ethics",
      name = "Professionalism, Professional Values and Ethics, including Bioethics",
      code = "PROF 240",
      iconName = "Gavel",
      description = "INC code of ethics, patient rights, legal accountability, informed consent, DNR and bioethical dilemmas",
      semesters = listOf(4),
      bookCount = 0,
      colorHex = 0xFF6B7280L,
      keyCompetencies = listOf("INC Code of Professional Conduct", "Informed consent legalities", "Bioethics in end-of-life care")
    ),
    NursingCategory(
      id = "inc_forensic",
      name = "Introduction to Forensic Nursing and Indian Laws",
      code = "FORE 355",
      iconName = "Policy",
      description = "Forensic wound assessment, chain of custody, POCSO, medico-legal cases (MLC) and domestic violence laws",
      semesters = listOf(5),
      bookCount = 0,
      colorHex = 0xFFDC2626L,
      keyCompetencies = listOf("MLC documentation & chain of custody", "POCSO & Indian penal provisions", "Forensic rape kit preservation")
    )
  )

  // Production catalog data is loaded exclusively from Cloud Firestore; no dummy/sample datasets are bundled.
  val sampleBooks: List<Book> = emptyList()

  val researchPapers: List<ResearchPaper> = emptyList()

  val studyMaterials: List<StudyMaterial> = emptyList()

  val clinicalProcedures: List<ClinicalProcedure> = emptyList()

  val carePlans: List<NursingCarePlan> = emptyList()

  val drugs: List<DrugInfo> = emptyList()

  val mcqQuestions: List<McqQuestion> = emptyList()

  val pendingResources: List<PendingResource> = emptyList()
}
