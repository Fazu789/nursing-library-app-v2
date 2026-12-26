/**
 * Official Firebase Firestore Emulator Security Rules Test Suite
 *
 * Runs against the actual Firestore Emulator Suite using @firebase/rules-unit-testing.
 * Tests the complete firestore.rules file across all authenticated & unauthenticated identities:
 * 1. Removed Telegram Bot Identities (must be denied all ingestion/admin operations)
 * 2. Student (student_faizan)
 * 3. Teacher/Educator (teacher_priyanka)
 * 4. Verified Administrator (admin_superuser)
 * 5. Unauthenticated Visitor
 */

const { initializeTestEnvironment, assertFails, assertSucceeds } = require("@firebase/rules-unit-testing");
const fbCompat = require(require.resolve("firebase/compat/app", { paths: [require.resolve("@firebase/rules-unit-testing")] }));
require(require.resolve("firebase/compat/firestore", { paths: [require.resolve("@firebase/rules-unit-testing")] }));
const fs = require("fs");

const serverTimestamp = () => fbCompat.firestore.FieldValue.serverTimestamp();

let testEnv;

const VALID_EDUCATOR_PENDING_POST = {
  id: "edu_pending_1001",
  title: "Clinical Nursing Skills & Techniques 10th Ed",
  author: "Prof. Priyanka S.",
  suggestedCategory: "Nursing Foundation I and II",
  assignedSemesters: [1, 2],
  detectedFrom: "Faculty Curriculum Portal",
  botDetectedDate: "Nov 12, 2026",
  fileFormat: "PDF (Textbook)",
  fileSize: "65.4 MB",
  extractedCaption: "Essential nursing clinical procedures textbook for Semester 1 and Semester 2.",
  status: "PENDING",
  submittedByRole: "TEACHER",
  submittedByName: "Prof. Priyanka S."
};

const LEGACY_TELEGRAM_POST = {
  id: "tg_bscnbooks_1500",
  title: "Legacy Telegram Post",
  author: "Removed Telegram Source",
  suggestedCategory: "Nursing Foundation I and II",
  assignedSemesters: [1, 2],
  detectedFrom: "Legacy Telegram Channel",
  botDetectedDate: "Nov 12, 2026",
  fileFormat: "PDF",
  fileSize: "12.0 MB",
  extractedCaption: "Should always be denied after Telegram removal.",
  status: "PENDING",
  submittedByRole: "COMMUNITY",
  submittedByName: "Removed Bot"
};

async function runTestSuite() {
  const [host, portStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
  const rules = fs.readFileSync("firestore.rules", "utf8");

  testEnv = await initializeTestEnvironment({
    projectId: "demo-nursing-library-rules-test",
    firestore: {
      host,
      port: parseInt(portStr, 10),
      rules
    }
  });

  console.log("\n=======================================================");
  console.log("   FIREBASE FIRESTORE EMULATOR SECURITY RULES SUITE    ");
  console.log("=======================================================\n");

  let passed = 0;
  let failed = 0;

  async function expectSuccess(description, promiseFn) {
    try {
      await assertSucceeds(promiseFn());
      console.log(`  [PASS] ${description}`);
      passed++;
    } catch (err) {
      console.error(`  [FAIL] ${description} -> ${err.message}`);
      failed++;
    }
  }

  async function expectFailure(description, promiseFn) {
    try {
      await assertFails(promiseFn());
      console.log(`  [PASS] ${description}`);
      passed++;
    } catch (err) {
      console.error(`  [FAIL] ${description} -> Expected permission denied but operation succeeded!`);
      failed++;
    }
  }

  // Set up initial database state using admin context
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();

    // 1. Existing verified administrator document
    await db.collection("admins").doc("admin_superuser").set({
      authorized: true,
      role: "ADMIN"
    });

    // 2. Existing verified admin profile
    await db.collection("users").doc("admin_superuser").set({
      id: "admin_superuser",
      email: "admin@nursinglibrary.org",
      fullName: "Super Admin",
      role: "ADMIN",
      isActive: true
    });

    // 2b. Legacy fixture with /admins/{uid} + active ADMIN /users/{uid} (NO custom claim)
    await db.collection("admins").doc("admin_registry_only").set({
      authorized: true,
      role: "ADMIN"
    });
    await db.collection("users").doc("admin_registry_only").set({
      id: "admin_registry_only",
      email: "registry.admin@nursinglibrary.org",
      fullName: "Legacy Registry Admin",
      role: "ADMIN",
      isActive: true
    });

    // 2c. Verified active administrator with Firebase Auth custom claim admin:true + active ADMIN /users/{uid} (NO /admins doc)
    await db.collection("users").doc("admin_claim_only").set({
      id: "admin_claim_only",
      email: "claim.admin@nursinglibrary.org",
      fullName: "Claim Verified Admin",
      role: "ADMIN",
      isActive: true
    });

    // 2d. Active profile-verified ADMIN matching magrayfazu46@gmail.com (NO custom claim, NO /admins doc)
    await db.collection("users").doc("admin_users_only").set({
      id: "admin_users_only",
      email: "magrayfazu46@gmail.com",
      fullName: "Faisal Admin",
      role: "ADMIN",
      isActive: true
    });

    // 2e. Active profile-verified 'Administrator' role variant (NO custom claim, NO /admins doc)
    await db.collection("users").doc("admin_label_role").set({
      id: "admin_label_role",
      email: "label.admin@nursinglibrary.org",
      fullName: "Label Role Admin",
      role: "Administrator",
      isActive: true
    });

    // 2f. Custom claim + /admins/{uid} WITHOUT /users/{uid} profile (must remain DENIED)
    await db.collection("admins").doc("claim_no_profile_admin").set({
      authorized: true,
      role: "ADMIN"
    });

    // 3. Existing student profile
    await db.collection("users").doc("student_faizan").set({
      id: "student_faizan",
      email: "faizan@nursinglibrary.org",
      fullName: "Faizan M.",
      role: "STUDENT",
      isActive: true
    });

    // 4. Existing educator profile
    await db.collection("users").doc("teacher_priyanka").set({
      id: "teacher_priyanka",
      email: "priyanka@nursinglibrary.org",
      fullName: "Priyanka S.",
      role: "TEACHER",
      isActive: true
    });

    // 5. Existing published book
    await db.collection("books").doc("book_anatomy_1").set({
      title: "Gray's Anatomy for Students",
      author: "Richard Drake",
      categoryId: "cat_anatomy",
      downloadUrl: "https://example.com/anatomy.pdf"
    });

    // 6. Existing category
    await db.collection("categories").doc("cat_anatomy").set({
      name: "Applied Anatomy and Applied Physiology"
    });

    // 7. Existing pending, approved, and rejected educator resources in review queue
    await db.collection("pending_resources").doc("edu_pending_1001").set({
      ...VALID_EDUCATOR_PENDING_POST,
      id: "edu_pending_1001",
      status: "PENDING"
    });
    await db.collection("pending_resources").doc("edu_pending_1002").set({
      ...VALID_EDUCATOR_PENDING_POST,
      id: "edu_pending_1002",
      status: "APPROVED",
      reviewNotes: "Previously approved"
    });
    await db.collection("pending_resources").doc("edu_pending_1003").set({
      ...VALID_EDUCATOR_PENDING_POST,
      id: "edu_pending_1003",
      status: "REJECTED",
      reviewNotes: "Duplicate resource"
    });
  });

  // Contexts
  const botContext = testEnv.authenticatedContext("0m4SI0iXkYNTKGCGBYqBVGcpZP42", {
    email: "telegram-bot@nursinglibrary.internal"
  });
  const placeholderBotContext = testEnv.authenticatedContext("telegram-ingestion-bot", {
    email: "telegram-bot@nursinglibrary.internal"
  });
  const studentContext = testEnv.authenticatedContext("student_faizan", {
    email: "faizan@nursinglibrary.org"
  });
  const teacherContext = testEnv.authenticatedContext("teacher_priyanka", {
    email: "priyanka@nursinglibrary.org"
  });
  const adminContext = testEnv.authenticatedContext("admin_superuser", {
    email: "admin@nursinglibrary.org",
    admin: true
  });
  const registryAdminContext = testEnv.authenticatedContext("admin_registry_only", {
    email: "registry.admin@nursinglibrary.org"
  });
  const claimAdminContext = testEnv.authenticatedContext("admin_claim_only", {
    email: "claim.admin@nursinglibrary.org",
    admin: true
  });
  const usersOnlyAdminContext = testEnv.authenticatedContext("admin_users_only", {
    email: "magrayfazu46@gmail.com"
  });
  const labelRoleAdminContext = testEnv.authenticatedContext("admin_label_role", {
    email: "label.admin@nursinglibrary.org"
  });
  const claimNoProfileAdminContext = testEnv.authenticatedContext("claim_no_profile_admin", {
    email: "no.profile.admin@nursinglibrary.org",
    admin: true
  });
  const unauthContext = testEnv.unauthenticatedContext();

  const botDb = botContext.firestore();
  const placeholderBotDb = placeholderBotContext.firestore();
  const studentDb = studentContext.firestore();
  const teacherDb = teacherContext.firestore();
  const adminDb = adminContext.firestore();
  const registryAdminDb = registryAdminContext.firestore();
  const claimAdminDb = claimAdminContext.firestore();
  const usersOnlyAdminDb = usersOnlyAdminContext.firestore();
  const labelRoleAdminDb = labelRoleAdminContext.firestore();
  const claimNoProfileAdminDb = claimNoProfileAdminContext.firestore();
  const unauthDb = unauthContext.firestore();

  // -------------------------------------------------------------------------
  // TEST SUITE 1: REMOVED TELEGRAM INGESTION IDENTITIES (MUST BE DENIED)
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 1: Removed Telegram Ingestion Identities Security ---");

  await expectFailure("Removed Telegram bot UID cannot create legacy COMMUNITY /pending_resources posts", () => {
    return botDb.collection("pending_resources").doc("tg_bscnbooks_1500").set(LEGACY_TELEGRAM_POST);
  });

  await expectFailure("Removed Telegram bot UID cannot create educator /pending_resources posts without TEACHER profile", () => {
    return botDb.collection("pending_resources").doc("edu_bot_spoof").set({
      ...VALID_EDUCATOR_PENDING_POST,
      id: "edu_bot_spoof"
    });
  });

  await expectFailure("Placeholder UID 'telegram-ingestion-bot' cannot create /pending_resources posts", () => {
    return placeholderBotDb.collection("pending_resources").doc("tg_bscnbooks_1509").set({
      ...LEGACY_TELEGRAM_POST,
      id: "tg_bscnbooks_1509"
    });
  });

  await expectFailure("Removed Telegram bot UID cannot create /admins/{attackerUid} document (privilege escalation)", () => {
    return botDb.collection("admins").doc("attacker_uid").set({ authorized: true });
  });

  await expectFailure("Removed Telegram bot UID cannot create /users/{attackerUid} with ADMIN role", () => {
    return botDb.collection("users").doc("attacker_uid").set({
      id: "attacker_uid",
      email: "attacker@nursinglibrary.org",
      fullName: "Attacker Escalation",
      role: "ADMIN",
      isActive: true
    });
  });

  await expectFailure("Removed Telegram bot UID cannot publish directly to /books/{id}", () => {
    return botDb.collection("books").doc("malicious_unreviewed_book").set({
      title: "Malicious Textbook",
      downloadUrl: "https://evil.site/malware.pdf"
    });
  });

  await expectFailure("Removed Telegram bot UID cannot create /categories/{id}", () => {
    return botDb.collection("categories").doc("fake_category").set({ name: "Fake Category" });
  });

  await expectFailure("Removed Telegram bot UID cannot create /admin_notifications/{id}", () => {
    return botDb.collection("admin_notifications").doc("fake_alert").set({ alert: "Fake Alert" });
  });

  await expectFailure("Removed Telegram bot UID cannot read, update, or delete /pending_resources", async () => {
    await assertFails(botDb.collection("pending_resources").doc("edu_pending_1001").get());
    await assertFails(botDb.collection("pending_resources").doc("edu_pending_1001").update({ status: "APPROVED" }));
    return botDb.collection("pending_resources").doc("edu_pending_1001").delete();
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 2: STUDENT IDENTITY
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 2: Student Identity Security ---");

  await expectSuccess("Student reads public book catalog", () => {
    return studentDb.collection("books").doc("book_anatomy_1").get();
  });

  await expectSuccess("Student reads curriculum categories", () => {
    return studentDb.collection("categories").doc("cat_anatomy").get();
  });

  await expectSuccess("Student reads their own profile", () => {
    return studentDb.collection("users").doc("student_faizan").get();
  });

  await expectFailure("Student cannot read another student's profile", () => {
    return studentDb.collection("users").doc("teacher_priyanka").get();
  });

  await expectFailure("Student cannot write to /books (catalog tampering)", () => {
    return studentDb.collection("books").doc("student_hack_book").set({ title: "Hack" });
  });

  await expectFailure("Student cannot write to /admins (admin escalation)", () => {
    return studentDb.collection("admins").doc("student_faizan").set({ authorized: true });
  });

  await expectFailure("Student cannot read /pending_resources document", () => {
    return studentDb.collection("pending_resources").doc("edu_pending_1001").get();
  });

  await expectFailure("Student cannot list /pending_resources collection (review queue)", () => {
    return studentDb.collection("pending_resources").get();
  });

  await expectFailure("Student cannot list filtered /pending_resources (status == PENDING)", () => {
    return studentDb.collection("pending_resources").where("status", "==", "PENDING").get();
  });

  await expectFailure("Student cannot forge pending resource submissions (COMMUNITY or TEACHER role)", () => {
    return studentDb.collection("pending_resources").doc("tg_bscnbooks_1505").set(LEGACY_TELEGRAM_POST);
  });

  await expectFailure("Student cannot self-promote to ADMIN role", () => {
    return studentDb.collection("users").doc("student_faizan").update({ role: "ADMIN" });
  });

  await expectFailure("Student cannot self-promote to TEACHER role", () => {
    return studentDb.collection("users").doc("student_faizan").update({ role: "TEACHER" });
  });

  await expectFailure("Student cannot bypass self-update allowlist by mixing fullName + role", () => {
    return studentDb.collection("users").doc("student_faizan").update({
      fullName: "Faizan M. Updated",
      role: "ADMIN"
    });
  });

  await expectFailure("Student cannot bypass self-update allowlist by mixing bookmarkedBookIds + isActive", () => {
    return studentDb.collection("users").doc("student_faizan").update({
      bookmarkedBookIds: ["b1"],
      isActive: false
    });
  });

  await expectSuccess("Student can update allowed self-profile fields (fullName, semesterOrYear, bookmarkedBookIds)", () => {
    return studentDb.collection("users").doc("student_faizan").update({
      fullName: "Faizan Magray",
      semesterOrYear: 5,
      bookmarkedBookIds: ["b1", "b2"]
    });
  });

  await expectFailure("Student cannot modify their own isActive status", () => {
    return studentDb.collection("users").doc("student_faizan").update({ isActive: false });
  });

  // Public registration schema checks (preserving registration while blocking ADMIN creation)
  const newStudentCtx = testEnv.authenticatedContext("new_student_uid", {
    email: "new.student@nursing.edu"
  });
  const newStudentDb = newStudentCtx.firestore();

  const validRegistrationPayload = {
    id: "new_student_uid",
    email: "new.student@nursing.edu",
    fullName: "Amina Begum",
    role: "STUDENT",
    course: "B.Sc. Nursing (INC Curriculum)",
    institution: "College of Nursing",
    semesterOrYear: 1,
    isEmailVerified: true,
    joinedDate: "14 Nov 2026",
    registrationDateTime: "14 November 2026, 09:00 AM",
    registeredAtMillis: 1794646800000,
    bookmarkedBookIds: [],
    savedPaperIds: [],
    savedMaterialIds: [],
    readingHistory: [],
    quizHistory: [],
    solvedMcqCount: 0,
    studyStreakDays: 1,
    hoursLogged: 0.5,
    isActive: true
  };

  await expectFailure("Public registration cannot create /users/{uid} with ADMIN role", () => {
    return newStudentDb.collection("users").doc("new_student_uid").set({
      ...validRegistrationPayload,
      role: "ADMIN"
    });
  });

  await expectSuccess("Valid STUDENT registration matching buildUserMap schema succeeds", () => {
    return newStudentDb.collection("users").doc("new_student_uid").set(validRegistrationPayload);
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 3: TEACHER / EDUCATOR IDENTITY
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 3: Teacher / Educator Identity Security ---");

  await expectSuccess("Teacher submits valid curriculum material for review", () => {
    return teacherDb.collection("pending_resources").doc("edu_submission_101").set({
      id: "edu_submission_101",
      title: "Critical Care Nursing Lecture Slides",
      author: "Prof. Priyanka S.",
      suggestedCategory: "Adult Health (Medical-Surgical) Nursing I and II",
      assignedSemesters: [5, 6],
      detectedFrom: "Faculty Curriculum Portal",
      botDetectedDate: "Nov 12, 2026",
      fileFormat: "PPT (Lecture Slides)",
      fileSize: "12.0 MB",
      extractedCaption: "Advanced ICU monitoring clinical pearls.",
      status: "PENDING",
      submittedByRole: "TEACHER"
    });
  });

  await expectFailure("Teacher cannot spoof legacy COMMUNITY role pending submissions", () => {
    return teacherDb.collection("pending_resources").doc("tg_bscnbooks_1506").set({
      ...LEGACY_TELEGRAM_POST,
      id: "tg_bscnbooks_1506"
    });
  });

  await expectFailure("Teacher cannot publish directly to /books without admin approval", () => {
    return teacherDb.collection("books").doc("direct_teacher_book").set({ title: "Direct Book" });
  });

  await expectFailure("Teacher cannot create /admins document", () => {
    return teacherDb.collection("admins").doc("teacher_priyanka").set({ authorized: true });
  });

  await expectFailure("Teacher cannot submit material with empty assignedSemesters (preserves educator validation)", () => {
    return teacherDb.collection("pending_resources").doc("edu_submission_empty").set({
      id: "edu_submission_empty",
      title: "Teaching Module Without Semesters",
      author: "Prof. Priyanka S.",
      suggestedCategory: "Adult Health (Medical-Surgical) Nursing I and II",
      assignedSemesters: [],
      detectedFrom: "Faculty Curriculum Portal",
      botDetectedDate: "Nov 12, 2026",
      fileFormat: "PPT (Lecture Slides)",
      fileSize: "12.0 MB",
      extractedCaption: "Teaching notes with missing semester requirement.",
      status: "PENDING",
      submittedByRole: "TEACHER"
    });
  });

  await expectFailure("Teacher cannot read the admin /pending_resources queue document", () => {
    return teacherDb.collection("pending_resources").doc("edu_pending_1001").get();
  });

  await expectFailure("Teacher cannot list the admin /pending_resources collection (other users' pending resources)", () => {
    return teacherDb.collection("pending_resources").get();
  });

  await expectFailure("Teacher cannot list filtered /pending_resources (status == PENDING)", () => {
    return teacherDb.collection("pending_resources").where("status", "==", "PENDING").get();
  });

  await expectFailure("Teacher cannot self-promote to ADMIN role", () => {
    return teacherDb.collection("users").doc("teacher_priyanka").update({ role: "ADMIN" });
  });

  await expectFailure("Teacher cannot assign ADMIN role to a student", () => {
    return teacherDb.collection("users").doc("student_faizan").update({ role: "ADMIN" });
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 4: VERIFIED ADMINISTRATOR IDENTITY
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 4: Verified Administrator Identity ---");

  await expectSuccess("Admin reads pending review queue document", () => {
    return adminDb.collection("pending_resources").doc("edu_pending_1001").get();
  });

  await expectSuccess("Admin lists entire /pending_resources collection (unfiltered query used by app)", () => {
    return adminDb.collection("pending_resources").get();
  });

  await expectSuccess("Admin lists PENDING, APPROVED, and REJECTED resources via filtered queries", async () => {
    await adminDb.collection("pending_resources").where("status", "==", "PENDING").get();
    await adminDb.collection("pending_resources").where("status", "==", "APPROVED").get();
    return adminDb.collection("pending_resources").where("status", "==", "REJECTED").get();
  });

  await expectSuccess("Registry-verified active ADMIN (/admins.authorized==true + active /users ADMIN, no custom claim) lists /users collection", () => {
    return registryAdminDb.collection("users").get();
  });

  await expectSuccess("Claim-verified active ADMIN (token.admin==true + active /users ADMIN, no /admins doc) lists /users collection", () => {
    return claimAdminDb.collection("users").get();
  });

  await expectSuccess("Registry-verified active ADMIN lists /pending_resources collection with PENDING, APPROVED, and REJECTED items", async () => {
    const snap = await registryAdminDb.collection("pending_resources").get();
    const statuses = new Set(snap.docs.map((d) => d.data().status));
    if (!statuses.has("PENDING") || !statuses.has("APPROVED") || !statuses.has("REJECTED")) {
      throw new Error(`Expected PENDING, APPROVED, and REJECTED in queue snapshot, got: ${Array.from(statuses).join(", ")}`);
    }
    return snap;
  });

  await expectSuccess("Registry-verified active ADMIN reads pending, approved, and rejected resources", async () => {
    await registryAdminDb.collection("pending_resources").doc("edu_pending_1001").get();
    const approvedSnap = await registryAdminDb.collection("pending_resources").where("status", "==", "APPROVED").get();
    const rejectedSnap = await registryAdminDb.collection("pending_resources").where("status", "==", "REJECTED").get();
    if (approvedSnap.empty || rejectedSnap.empty) {
      throw new Error("Expected non-empty APPROVED and REJECTED filtered query results");
    }
    return rejectedSnap;
  });

  await expectSuccess("Registry-verified active ADMIN runs atomic approval write (publish /books + update pending_resources to APPROVED)", async () => {
    const batch = registryAdminDb.batch();
    batch.set(registryAdminDb.collection("books").doc("book_edu_1001"), {
      id: "book_edu_1001",
      title: "Clinical Nursing Skills & Techniques 10th Ed",
      author: "Prof. Priyanka S.",
      categoryId: "cat_anatomy",
      semesters: [1, 2],
      isPdfReady: true
    });
    batch.update(registryAdminDb.collection("pending_resources").doc("edu_pending_1001"), {
      status: "APPROVED",
      reviewNotes: "Verified INC syllabus compliance by Registry Admin",
      approvedByUid: "admin_registry_only"
    });
    return batch.commit();
  });

  await expectSuccess("Registry-verified active ADMIN rejects educator submission without publishing to /books", () => {
    return registryAdminDb.collection("pending_resources").doc("edu_submission_101").update({
      status: "REJECTED",
      reviewNotes: "Rejected during admin review",
      rejectedByUid: "admin_registry_only"
    });
  });

  await expectSuccess("Profile-verified active ADMIN (magrayfazu46@gmail.com, NO custom claim, NO /admins doc) lists /users, manages queue, books, categories & roles", async () => {
    await assertSucceeds(usersOnlyAdminDb.collection("users").get());
    await assertSucceeds(usersOnlyAdminDb.collection("pending_resources").get());
    await assertSucceeds(usersOnlyAdminDb.collection("books").doc("book_profile_admin").set({ title: "Verified Nursing Pharmacology" }));
    await assertSucceeds(usersOnlyAdminDb.collection("categories").doc("cat_profile_admin").set({ name: "Pharmacology I and II" }));
    return labelRoleAdminDb.collection("users").get();
  });

  await expectFailure("Claim + /admins without /users ADMIN profile is DENIED admin access, and /admins/{uid} stays locked for all clients", async () => {
    await assertFails(claimNoProfileAdminDb.collection("users").get());
    await assertFails(claimNoProfileAdminDb.collection("pending_resources").get());
    await assertFails(adminDb.collection("admins").doc("admin_superuser").get());
    await assertFails(usersOnlyAdminDb.collection("admins").doc("admin_users_only").set({ authorized: true }));
    return usersOnlyAdminDb.collection("admins").get();
  });

  await expectSuccess("Admin publishes approved book to /books", () => {
    return adminDb.collection("books").doc("book_approved_1001").set({
      title: "Approved Nursing Textbook",
      author: "Faculty Contributor",
      categoryId: "cat_anatomy",
      downloadUrl: "https://drive.google.com/file/d/1ApprovedBookPdfId123/view"
    });
  });

  await expectSuccess("Admin creates new curriculum category in /categories", () => {
    return adminDb.collection("categories").doc("cat_psych").set({
      name: "Mental Health (Psychiatric) Nursing I and II"
    });
  });

  await expectSuccess("Admin reads all user profiles for verification", () => {
    return adminDb.collection("users").doc("student_faizan").get();
  });

  await expectSuccess("Admin updates user role (STUDENT -> TEACHER)", () => {
    return adminDb.collection("users").doc("student_faizan").update({ role: "TEACHER" });
  });

  await expectSuccess("Admin promotes teacher to ADMIN and can demote another admin", async () => {
    await adminDb.collection("users").doc("teacher_priyanka").update({ role: "ADMIN" });
    return adminDb.collection("users").doc("teacher_priyanka").update({ role: "TEACHER" });
  });

  await expectFailure("Admin cannot self-demote to protect against removing last admin", () => {
    return adminDb.collection("users").doc("admin_superuser").update({ role: "STUDENT" });
  });

  await expectFailure("Admin cannot self-deactivate their active admin session", () => {
    return adminDb.collection("users").doc("admin_superuser").update({ isActive: false });
  });

  await expectFailure("Admin cannot disable another active ADMIN or Administrator account directly", async () => {
    await assertFails(adminDb.collection("users").doc("admin_registry_only").update({ isActive: false }));
    await assertFails(adminDb.collection("users").doc("admin_label_role").update({ isActive: false }));
    await assertFails(adminDb.collection("users").doc("admin_label_role").update({ role: "STUDENT", isActive: false }));
    return adminDb.collection("users").doc("admin_registry_only").update({ role: "STUDENT", isActive: false });
  });

  await expectSuccess("Admin updates student active status (isActive: false), disabled student can read own profile only, then admin re-enables (isActive: true)", async () => {
    await assertSucceeds(adminDb.collection("users").doc("student_faizan").update({ isActive: false }));
    await assertSucceeds(studentDb.collection("users").doc("student_faizan").get());
    await assertFails(studentDb.collection("users").doc("student_faizan").update({ fullName: "Blocked While Disabled" }));
    await assertFails(studentDb.collection("users").doc("student_faizan").collection("notifications").get());
    await assertSucceeds(adminDb.collection("users").doc("student_faizan").update({ isActive: true }));
    await assertSucceeds(studentDb.collection("users").doc("student_faizan").update({ fullName: "Faizan Re-enabled" }));
    return adminDb.collection("users").doc("student_faizan").update({ isActive: false });
  });

  await expectFailure("Admin cannot alter immutable user email address", () => {
    return adminDb.collection("users").doc("student_faizan").update({ email: "tampered@hacker.io" });
  });

  await expectFailure("Admin cannot modify another user's profile fields like fullName", () => {
    return adminDb.collection("users").doc("student_faizan").update({ fullName: "Tampered Name" });
  });

  await expectFailure("Admin cannot delete /users/{userId} document (prevents bypassing last-admin/self-demotion checks)", () => {
    return adminDb.collection("users").doc("student_faizan").delete();
  });

  // Deactivated Admin check: even if /admins/{uid}.authorized == true, isActive == false must revoke access
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("admins").doc("deactivated_admin").set({
      authorized: true,
      role: "ADMIN"
    });
    await db.collection("users").doc("deactivated_admin").set({
      id: "deactivated_admin",
      email: "former.admin@nursinglibrary.org",
      fullName: "Former Admin",
      role: "ADMIN",
      isActive: false
    });
    await db.collection("users").doc("deactivated_administrator").set({
      id: "deactivated_administrator",
      email: "former.administrator@nursinglibrary.org",
      fullName: "Former Administrator",
      role: "Administrator",
      isActive: false
    });
  });

  const deactivatedAdminDb = testEnv.authenticatedContext("deactivated_admin", {
    email: "former.admin@nursinglibrary.org"
  }).firestore();
  const deactivatedAdministratorDb = testEnv.authenticatedContext("deactivated_administrator", {
    email: "former.administrator@nursinglibrary.org"
  }).firestore();

  await expectFailure("Deactivated admin (isActive: false) cannot read /pending_resources document", () => {
    return deactivatedAdminDb.collection("pending_resources").doc("edu_pending_1001").get();
  });

  await expectFailure("Deactivated admin (isActive: false) cannot list /pending_resources collection", () => {
    return deactivatedAdminDb.collection("pending_resources").get();
  });

  await expectFailure("Deactivated admin (isActive: false) cannot update user roles", () => {
    return deactivatedAdminDb.collection("users").doc("student_faizan").update({ role: "ADMIN" });
  });

  await expectFailure("Disabled ADMIN cannot be re-enabled through client-side Firestore updates", async () => {
    await assertFails(adminDb.collection("users").doc("deactivated_admin").update({ isActive: true }));
    await assertFails(adminDb.collection("users").doc("deactivated_admin").update({ role: "STUDENT", isActive: true }));
    return deactivatedAdminDb.collection("users").doc("deactivated_admin").update({ isActive: true });
  });

  await expectFailure("Disabled Administrator receives identical protection and cannot be re-enabled through Firestore", async () => {
    await assertFails(adminDb.collection("users").doc("deactivated_administrator").update({ isActive: true }));
    await assertFails(adminDb.collection("users").doc("deactivated_administrator").update({ role: "STUDENT", isActive: true }));
    return deactivatedAdministratorDb.collection("users").doc("deactivated_administrator").update({ isActive: true });
  });

  await expectFailure("Unauthorized users cannot modify account isActive status", async () => {
    await assertFails(unauthDb.collection("users").doc("student_faizan").update({ isActive: true }));
    await assertFails(studentDb.collection("users").doc("student_faizan").update({ isActive: true }));
    await assertFails(teacherDb.collection("users").doc("student_faizan").update({ isActive: true }));
    return deactivatedAdminDb.collection("users").doc("student_faizan").update({ isActive: true });
  });

  // Demoted /admins/{uid} + Custom Claim admin check:
  // If /users/{uid}.role is demoted to STUDENT while /admins/{uid}.authorized == true and token.admin == true remain,
  // hasNoDemotedUserRole() must immediately deny all Firestore admin operations.
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("admins").doc("demoted_claim_admin").set({
      authorized: true,
      role: "ADMIN"
    });
    await db.collection("users").doc("demoted_claim_admin").set({
      id: "demoted_claim_admin",
      email: "demoted.admin@nursinglibrary.org",
      fullName: "Demoted Claim Admin",
      role: "STUDENT",
      isActive: true
    });
  });

  const demotedClaimAdminDb = testEnv.authenticatedContext("demoted_claim_admin", {
    email: "demoted.admin@nursinglibrary.org",
    admin: true
  }).firestore();

  await expectFailure("Demoted /admins + custom-claim admin cannot read /pending_resources document", () => {
    return demotedClaimAdminDb.collection("pending_resources").doc("edu_pending_1001").get();
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot list /pending_resources collection", () => {
    return demotedClaimAdminDb.collection("pending_resources").get();
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot write to /books", () => {
    return demotedClaimAdminDb.collection("books").doc("book_demoted_write").set({ title: "Unauthorized" });
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot self-promote back to ADMIN", () => {
    return demotedClaimAdminDb.collection("users").doc("demoted_claim_admin").update({ role: "ADMIN" });
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot change another user's role", () => {
    return demotedClaimAdminDb.collection("users").doc("student_faizan").update({ role: "ADMIN" });
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 5: UNAUTHENTICATED VISITOR
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 5: Unauthenticated Visitor Security ---");

  await expectSuccess("Unauthenticated visitor reads public /books catalog", () => {
    return unauthDb.collection("books").doc("book_anatomy_1").get();
  });

  await expectSuccess("Unauthenticated visitor reads public /categories", () => {
    return unauthDb.collection("categories").doc("cat_anatomy").get();
  });

  await expectFailure("Unauthenticated visitor cannot read /users profiles", () => {
    return unauthDb.collection("users").doc("student_faizan").get();
  });

  await expectFailure("Unauthenticated visitor cannot update user role", () => {
    return unauthDb.collection("users").doc("student_faizan").update({ role: "ADMIN" });
  });

  await expectFailure("Unauthenticated visitor cannot write to /books", () => {
    return unauthDb.collection("books").doc("anon_book").set({ title: "Spam" });
  });

  await expectFailure("Unauthenticated visitor cannot list or write to /pending_resources", async () => {
    await assertFails(unauthDb.collection("pending_resources").get());
    return unauthDb.collection("pending_resources").doc("edu_anon_9999").set(LEGACY_TELEGRAM_POST);
  });

  await expectFailure("Admin cannot delete /pending_resources (audit trail preserved with allow delete: if false)", () => {
    return adminDb.collection("pending_resources").doc("edu_pending_1001").delete();
  });

  await expectFailure("Registry-verified active ADMIN cannot delete /pending_resources", () => {
    return registryAdminDb.collection("pending_resources").doc("edu_pending_1002").delete();
  });

  await expectFailure("Unauthenticated visitor cannot write to /admins", () => {
    return unauthDb.collection("admins").doc("anon_hacker").set({ authorized: true });
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 6: ADMIN RESEARCH PAPERS MANAGEMENT (/research_papers/{paperId})
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 6: Research Papers Management & Publication Security ---");

  // Restore student_faizan to active STUDENT (Suite 4 tested role/deactivation transitions on this fixture)
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("users").doc("student_faizan").update({
      role: "STUDENT",
      isActive: true
    });
  });

  const makeValidPaper = (paperId, overrides = {}) => ({
    id: paperId,
    title: "Nurse-Led Early Warning Scoring in Telemetry Units",
    authors: "Sharma, R., Nair, P.",
    publicationYear: 2025,
    researchType: "ORIGINAL_STUDY",
    subject: "Adult Health (Medical-Surgical) Nursing I and II",
    journal: "Indian Journal of Nursing Research",
    doi: "10.1000/ijnr.2025.44",
    evidenceLevel: "Level II (Prospective Cohort)",
    abstractText: "Prospective cohort study evaluating early nurse-led rapid response escalation.",
    keywords: ["early warning", "sepsis", "telemetry"],
    keyFindings: ["Reduced unplanned ICU transfers by 28%."],
    clinicalImplication: "Integrate standardized NEWS2 vitals scoring during shift handoff.",
    pdfUrl: "https://journals.example.org/open/news2-2025.pdf",
    status: "DRAFT",
    createdBy: "admin_registry_only",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Registry-verified active ADMIN creates a DRAFT research paper with server timestamps and valid HTTPS PDF URL", () => {
    return registryAdminDb.collection("research_papers").doc("rp_draft_1").set(
      makeValidPaper("rp_draft_1", { status: "DRAFT", createdBy: "admin_registry_only" })
    );
  });

  await expectSuccess("Verified superuser ADMIN creates a PUBLISHED research paper without PDF (pdfUrl: null)", () => {
    return adminDb.collection("research_papers").doc("rp_pub_nopdf").set(
      makeValidPaper("rp_pub_nopdf", {
        title: "Structured Pain Assessment in Postoperative Pediatric Care",
        doi: null,
        pdfUrl: null,
        status: "PUBLISHED",
        createdBy: "admin_superuser"
      })
    );
  });

  await expectFailure("Admin cannot forge createdBy with another UID when creating a paper", () => {
    return adminDb.collection("research_papers").doc("rp_forged_creator").set(
      makeValidPaper("rp_forged_creator", { createdBy: "student_faizan" })
    );
  });

  await expectFailure("Admin cannot save invalid non-HTTPS PDF URL (http://)", () => {
    return adminDb.collection("research_papers").doc("rp_bad_url").set(
      makeValidPaper("rp_bad_url", { pdfUrl: "http://insecure.example.org/paper.pdf", createdBy: "admin_superuser" })
    );
  });

  await expectFailure("Admin cannot save invalid javascript: PDF URL", () => {
    return adminDb.collection("research_papers").doc("rp_xss_url").set(
      makeValidPaper("rp_xss_url", { pdfUrl: "javascript:alert(1)", createdBy: "admin_superuser" })
    );
  });

  await expectFailure("Admin cannot save unsupported publication status", () => {
    return adminDb.collection("research_papers").doc("rp_bad_status").set(
      makeValidPaper("rp_bad_status", { status: "ARCHIVED", createdBy: "admin_superuser" })
    );
  });

  await expectSuccess("Admin lists ALL /research_papers (including DRAFTs and PUBLISHED)", async () => {
    const snap = await registryAdminDb.collection("research_papers").get();
    const statuses = new Set(snap.docs.map((d) => d.data().status));
    if (!statuses.has("DRAFT") || !statuses.has("PUBLISHED")) {
      throw new Error(`Expected both DRAFT and PUBLISHED for Admin list, got: ${Array.from(statuses).join(", ")}`);
    }
    return snap;
  });

  // Student & Teacher visibility checks BEFORE rp_draft_1 is published
  await expectSuccess("Student reads PUBLISHED research paper document", () => {
    return studentDb.collection("research_papers").doc("rp_pub_nopdf").get();
  });

  await expectSuccess("Student queries /research_papers with status == PUBLISHED filter", async () => {
    const snap = await studentDb.collection("research_papers").where("status", "==", "PUBLISHED").get();
    if (snap.docs.some((d) => d.data().status !== "PUBLISHED")) {
      throw new Error("Non-published document leaked into Student query");
    }
    return snap;
  });

  await expectSuccess("Teacher queries /research_papers with status == PUBLISHED filter", () => {
    return teacherDb.collection("research_papers").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student cannot read a DRAFT research paper directly", () => {
    return studentDb.collection("research_papers").doc("rp_draft_1").get();
  });

  await expectFailure("Teacher cannot read a DRAFT research paper directly", () => {
    return teacherDb.collection("research_papers").doc("rp_draft_1").get();
  });

  await expectFailure("Student cannot run unfiltered /research_papers list query (draft protection)", () => {
    return studentDb.collection("research_papers").get();
  });

  await expectFailure("Teacher cannot run unfiltered /research_papers list query (draft protection)", () => {
    return teacherDb.collection("research_papers").get();
  });

  await expectFailure("Student cannot query DRAFT /research_papers", () => {
    return studentDb.collection("research_papers").where("status", "==", "DRAFT").get();
  });

  await expectFailure("Unauthenticated visitor cannot read or list even PUBLISHED /research_papers", async () => {
    await assertFails(unauthDb.collection("research_papers").doc("rp_pub_nopdf").get());
    return unauthDb.collection("research_papers").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student cannot create, update, or delete research papers", async () => {
    await assertFails(studentDb.collection("research_papers").doc("rp_student_create").set(
      makeValidPaper("rp_student_create", { status: "PUBLISHED", createdBy: "student_faizan" })
    ));
    await assertFails(studentDb.collection("research_papers").doc("rp_pub_nopdf").update({
      title: "Tampered",
      updatedAt: serverTimestamp()
    }));
    return studentDb.collection("research_papers").doc("rp_pub_nopdf").delete();
  });

  await expectFailure("Teacher cannot create, update, or delete research papers", async () => {
    await assertFails(teacherDb.collection("research_papers").doc("rp_teacher_create").set(
      makeValidPaper("rp_teacher_create", { status: "PUBLISHED", createdBy: "teacher_priyanka" })
    ));
    await assertFails(teacherDb.collection("research_papers").doc("rp_pub_nopdf").update({
      status: "DRAFT",
      updatedAt: serverTimestamp()
    }));
    return teacherDb.collection("research_papers").doc("rp_draft_1").delete();
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot create or manage research papers", () => {
    return demotedClaimAdminDb.collection("research_papers").doc("rp_demoted_create").set(
      makeValidPaper("rp_demoted_create", { createdBy: "demoted_claim_admin" })
    );
  });

  await expectSuccess("Profile-verified ADMIN (magrayfazu46@gmail.com, NO custom claim, NO /admins doc) lists DRAFT+PUBLISHED & creates/deletes /research_papers", async () => {
    await assertSucceeds(usersOnlyAdminDb.collection("research_papers").get());
    await assertSucceeds(usersOnlyAdminDb.collection("research_papers").doc("rp_users_only").set(
      makeValidPaper("rp_users_only", { createdBy: "admin_users_only" })
    ));
    return usersOnlyAdminDb.collection("research_papers").doc("rp_users_only").delete();
  });

  // Admin edits, publishes, unpublishes, and protects immutable createdBy / createdAt
  await expectSuccess("Admin updates research paper metadata and publishes DRAFT -> PUBLISHED", async () => {
    await registryAdminDb.collection("research_papers").doc("rp_draft_1").update({
      title: "Nurse-Led Early Warning Scoring in Telemetry Units (Revised)",
      status: "PUBLISHED",
      updatedAt: serverTimestamp()
    });
    return studentDb.collection("research_papers").doc("rp_draft_1").get();
  });

  await expectSuccess("Admin unpublishes PUBLISHED -> DRAFT and Student immediately loses read access", async () => {
    await registryAdminDb.collection("research_papers").doc("rp_draft_1").update({
      status: "DRAFT",
      updatedAt: serverTimestamp()
    });
    return assertFails(studentDb.collection("research_papers").doc("rp_draft_1").get());
  });

  await expectFailure("Admin cannot tamper with immutable createdBy on existing research paper", () => {
    return adminDb.collection("research_papers").doc("rp_draft_1").update({
      createdBy: "admin_superuser",
      updatedAt: serverTimestamp()
    });
  });

  await expectFailure("Admin cannot tamper with immutable createdAt on existing research paper", () => {
    return registryAdminDb.collection("research_papers").doc("rp_draft_1").update({
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    });
  });

  await expectSuccess("Admin removes a research paper cleanly", () => {
    return registryAdminDb.collection("research_papers").doc("rp_draft_1").delete();
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 7: BOOK REQUESTS & SUGGESTIONS (/user_feedback/{feedbackId})
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 7: Book Requests & Suggestions (/user_feedback) Security ---");

  const makeValidMissingBookFeedback = (feedbackId, uid, role, name, overrides = {}) => ({
    id: feedbackId,
    type: "MISSING_BOOK",
    title: "Textbook of Pediatric Nursing (Parul Datta)",
    author: "Parul Datta",
    subject: "Child Health Nursing I and II (Paediatrics)",
    semester: 4,
    category: null,
    description: "Requested for Semester 4 Paediatrics clinical rotation.",
    submittedByUid: uid,
    submittedByName: name,
    submittedByRole: role,
    status: "PENDING",
    adminRemarks: null,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  const makeValidSuggestionFeedback = (feedbackId, uid, role, name, overrides = {}) => ({
    id: feedbackId,
    type: "SUGGESTION",
    title: "Add OSCE Checklist Practice Timer",
    author: null,
    subject: null,
    semester: null,
    category: "App Improvement",
    description: "Include a bedside procedure countdown timer for OSCE revision.",
    submittedByUid: uid,
    submittedByName: name,
    submittedByRole: role,
    status: "PENDING",
    adminRemarks: null,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Student submits a valid Missing Book request", () => {
    return studentDb.collection("user_feedback").doc("uf_student_book_1").set(
      makeValidMissingBookFeedback("uf_student_book_1", "student_faizan", "STUDENT", "Faizan M.")
    );
  });

  await expectSuccess("Teacher submits a valid App Improvement Suggestion", () => {
    return teacherDb.collection("user_feedback").doc("uf_teacher_sug_1").set(
      makeValidSuggestionFeedback("uf_teacher_sug_1", "teacher_priyanka", "TEACHER", "Priyanka S.")
    );
  });

  await expectSuccess("Student queries and reads their own /user_feedback records", async () => {
    await studentDb.collection("user_feedback").doc("uf_student_book_1").get();
    const snap = await studentDb.collection("user_feedback").where("submittedByUid", "==", "student_faizan").get();
    if (snap.empty) {
      throw new Error("Expected student to see their own submitted feedback record");
    }
    return snap;
  });

  await expectFailure("Student cannot read Teacher's /user_feedback record", () => {
    return studentDb.collection("user_feedback").doc("uf_teacher_sug_1").get();
  });

  await expectFailure("Student cannot list all /user_feedback without submittedByUid == auth.uid filter", () => {
    return studentDb.collection("user_feedback").get();
  });

  await expectFailure("Student cannot spoof another user's submittedByUid", () => {
    return studentDb.collection("user_feedback").doc("uf_spoof_uid").set(
      makeValidMissingBookFeedback("uf_spoof_uid", "teacher_priyanka", "STUDENT", "Faizan M.")
    );
  });

  await expectFailure("Student cannot claim TEACHER role in submittedByRole", () => {
    return studentDb.collection("user_feedback").doc("uf_spoof_role").set(
      makeValidMissingBookFeedback("uf_spoof_role", "student_faizan", "TEACHER", "Faizan M.")
    );
  });

  await expectFailure("Student cannot create /user_feedback pre-marked RESOLVED or with adminRemarks", async () => {
    await assertFails(studentDb.collection("user_feedback").doc("uf_bad_status").set(
      makeValidMissingBookFeedback("uf_bad_status", "student_faizan", "STUDENT", "Faizan M.", { status: "RESOLVED" })
    ));
    return studentDb.collection("user_feedback").doc("uf_bad_remarks").set(
      makeValidMissingBookFeedback("uf_bad_remarks", "student_faizan", "STUDENT", "Faizan M.", { adminRemarks: "Pre-approved" })
    );
  });

  await expectFailure("Student cannot submit Missing Book with invalid semester 9 or Suggestion without description", async () => {
    await assertFails(studentDb.collection("user_feedback").doc("uf_bad_sem").set(
      makeValidMissingBookFeedback("uf_bad_sem", "student_faizan", "STUDENT", "Faizan M.", { semester: 9 })
    ));
    return studentDb.collection("user_feedback").doc("uf_empty_desc").set(
      makeValidSuggestionFeedback("uf_empty_desc", "student_faizan", "STUDENT", "Faizan M.", { description: "" })
    );
  });

  await expectFailure("Admin account cannot submit Student/Teacher user_feedback directly", () => {
    return adminDb.collection("user_feedback").doc("uf_admin_create").set(
      makeValidMissingBookFeedback("uf_admin_create", "admin_superuser", "STUDENT", "Super Admin")
    );
  });

  await expectFailure("Student and Teacher cannot update status/adminRemarks or delete /user_feedback", async () => {
    await assertFails(studentDb.collection("user_feedback").doc("uf_student_book_1").update({
      status: "RESOLVED",
      updatedAt: serverTimestamp()
    }));
    await assertFails(teacherDb.collection("user_feedback").doc("uf_teacher_sug_1").update({
      adminRemarks: "Self-resolved",
      updatedAt: serverTimestamp()
    }));
    return studentDb.collection("user_feedback").doc("uf_student_book_1").delete();
  });

  await expectFailure("Unauthenticated visitor cannot read or write /user_feedback", async () => {
    await assertFails(unauthDb.collection("user_feedback").doc("uf_student_book_1").get());
    return unauthDb.collection("user_feedback").doc("uf_unauth_1").set(
      makeValidMissingBookFeedback("uf_unauth_1", "anon", "STUDENT", "Anon")
    );
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot list or update /user_feedback", async () => {
    await assertFails(demotedClaimAdminDb.collection("user_feedback").get());
    return demotedClaimAdminDb.collection("user_feedback").doc("uf_student_book_1").update({
      status: "RESOLVED",
      updatedAt: serverTimestamp()
    });
  });

  await expectSuccess("Profile-verified ADMIN (magrayfazu46@gmail.com, NO custom claim, NO /admins doc) lists all /user_feedback and updates status", async () => {
    await assertSucceeds(usersOnlyAdminDb.collection("user_feedback").get());
    return usersOnlyAdminDb.collection("user_feedback").doc("uf_student_book_1").update({
      status: "UNDER_REVIEW",
      updatedAt: serverTimestamp()
    });
  });

  await expectSuccess("Registry-verified active ADMIN lists all /user_feedback and updates status + adminRemarks", async () => {
    const snap = await registryAdminDb.collection("user_feedback").get();
    if (snap.size < 2) {
      throw new Error(`Expected >= 2 user_feedback docs for Admin, got ${snap.size}`);
    }
    return registryAdminDb.collection("user_feedback").doc("uf_student_book_1").update({
      status: "RESOLVED",
      adminRemarks: "Added to upcoming Q4 nursing textbook acquisition list.",
      updatedAt: serverTimestamp()
    });
  });

  await expectSuccess("Student & Teacher submit with matching submittedByEmail and Feature Request / Feedback categories", async () => {
    await assertSucceeds(studentDb.collection("user_feedback").doc("uf_student_email_1").set(
      makeValidMissingBookFeedback("uf_student_email_1", "student_faizan", "STUDENT", "Faizan M.", {
        submittedByEmail: "faizan@nursinglibrary.org"
      })
    ));
    await assertSucceeds(teacherDb.collection("user_feedback").doc("uf_teacher_feat_1").set(
      makeValidSuggestionFeedback("uf_teacher_feat_1", "teacher_priyanka", "TEACHER", "Priyanka S.", {
        category: "Feature Request",
        submittedByEmail: "priyanka@nursinglibrary.org"
      })
    ));
    return studentDb.collection("user_feedback").doc("uf_student_fb_1").set(
      makeValidSuggestionFeedback("uf_student_fb_1", "student_faizan", "STUDENT", "Faizan M.", {
        category: "Feedback",
        submittedByEmail: "faizan@nursinglibrary.org"
      })
    );
  });

  await expectFailure("Student cannot spoof another user's submittedByEmail in /user_feedback", () => {
    return studentDb.collection("user_feedback").doc("uf_spoof_email").set(
      makeValidMissingBookFeedback("uf_spoof_email", "student_faizan", "STUDENT", "Faizan M.", {
        submittedByEmail: "priyanka@nursinglibrary.org"
      })
    );
  });

  await expectSuccess("Verified ADMIN updates status across REVIEWED, APPROVED, REJECTED, RESOLVED and submitter reads reply", async () => {
    await assertSucceeds(registryAdminDb.collection("user_feedback").doc("uf_teacher_feat_1").update({
      status: "REVIEWED",
      adminRemarks: "Reviewed by Nursing Library academic team.",
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(registryAdminDb.collection("user_feedback").doc("uf_teacher_feat_1").update({
      status: "APPROVED",
      adminRemarks: "Approved for the upcoming semester release.",
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(registryAdminDb.collection("user_feedback").doc("uf_student_fb_1").update({
      status: "REJECTED",
      adminRemarks: "Duplicate of an existing feature already in the library.",
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(registryAdminDb.collection("user_feedback").doc("uf_teacher_feat_1").update({
      status: "RESOLVED",
      adminRemarks: "Approved for the upcoming semester release.",
      updatedAt: serverTimestamp()
    }));
    const teacherDoc = await assertSucceeds(teacherDb.collection("user_feedback").doc("uf_teacher_feat_1").get());
    const data = teacherDoc.data();
    if (!data || data.status !== "RESOLVED" || data.adminRemarks !== "Approved for the upcoming semester release.") {
      throw new Error(`Expected Teacher to read RESOLVED status and admin reply, got ${JSON.stringify(data)}`);
    }
    return teacherDoc;
  });

  await expectFailure("Teacher cannot read Student's /user_feedback record", () => {
    return teacherDb.collection("user_feedback").doc("uf_student_email_1").get();
  });

  await expectFailure("Admin cannot alter immutable title, submittedByUid, or createdAt when updating /user_feedback", async () => {
    await assertFails(adminDb.collection("user_feedback").doc("uf_student_book_1").update({
      title: "Tampered Title",
      status: "UNDER_REVIEW",
      updatedAt: serverTimestamp()
    }));
    return adminDb.collection("user_feedback").doc("uf_student_book_1").update({
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    });
  });

  await expectFailure("Admin cannot delete /user_feedback (audit trail preserved)", () => {
    return adminDb.collection("user_feedback").doc("uf_student_book_1").delete();
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 8: SYLLABUS MANAGEMENT (/syllabus/{syllabusId})
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 8: Syllabus Management & Visibility Security ---");

  const makeValidBscSyllabus = (syllabusId, overrides = {}) => ({
    id: syllabusId,
    programme: "BSC",
    semester: 1,
    academicYear: null,
    specialty: "",
    termLabel: "",
    title: "B.Sc. Nursing Semester 1 Applied Anatomy Syllabus",
    description: "Revised syllabus modules covering foundational nursing subjects.",
    pdfUrl: "https://drive.google.com/uc?export=download&id=sampleSyllabusFile123",
    status: "DRAFT",
    createdBy: "admin_registry_only",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  const makeValidMscSyllabus = (syllabusId, overrides = {}) => ({
    id: syllabusId,
    programme: "MSC",
    semester: null,
    academicYear: 1,
    specialty: "Medical-Surgical Nursing",
    termLabel: "",
    title: "M.Sc. Nursing First Year Medical-Surgical Nursing Syllabus",
    description: "Advanced clinical nursing specialization syllabus.",
    pdfUrl: "https://nursing.example.org/syllabus/msc-medsurg-yr1.pdf",
    status: "PUBLISHED",
    createdBy: "admin_superuser",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  const makeValidNpSyllabus = (syllabusId, overrides = {}) => ({
    id: syllabusId,
    programme: "NP",
    semester: null,
    academicYear: null,
    specialty: "Critical Care Nursing Track",
    termLabel: "Year 1",
    title: "Nursing Practitioner Critical Care Track Syllabus",
    description: "Institution-configured specialty track.",
    pdfUrl: null,
    status: "PUBLISHED",
    createdBy: "admin_superuser",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Registry-verified active ADMIN creates DRAFT B.Sc. Semester 1 syllabus with Google Drive download URL", () => {
    return registryAdminDb.collection("syllabus").doc("syl_bsc_draft_1").set(
      makeValidBscSyllabus("syl_bsc_draft_1", { createdBy: "admin_registry_only" })
    );
  });

  await expectSuccess("Verified superuser ADMIN creates PUBLISHED M.Sc. First Year and NP syllabus entries", async () => {
    await assertSucceeds(adminDb.collection("syllabus").doc("syl_msc_pub_1").set(
      makeValidMscSyllabus("syl_msc_pub_1")
    ));
    return adminDb.collection("syllabus").doc("syl_np_pub_1").set(
      makeValidNpSyllabus("syl_np_pub_1")
    );
  });

  await expectFailure("Admin cannot save B.Sc. syllabus with invalid semester (9 or 0)", async () => {
    await assertFails(adminDb.collection("syllabus").doc("syl_bad_sem9").set(
      makeValidBscSyllabus("syl_bad_sem9", { semester: 9, createdBy: "admin_superuser" })
    ));
    return adminDb.collection("syllabus").doc("syl_bad_sem0").set(
      makeValidBscSyllabus("syl_bad_sem0", { semester: 0, createdBy: "admin_superuser" })
    );
  });

  await expectFailure("Admin cannot save M.Sc. syllabus with invalid academicYear (3)", () => {
    return adminDb.collection("syllabus").doc("syl_bad_year").set(
      makeValidMscSyllabus("syl_bad_year", { academicYear: 3 })
    );
  });

  await expectFailure("Admin cannot save NP syllabus without specialty name", () => {
    return adminDb.collection("syllabus").doc("syl_np_nospec").set(
      makeValidNpSyllabus("syl_np_nospec", { specialty: "" })
    );
  });

  await expectFailure("Admin cannot save syllabus with unsupported programme or insecure http:// URL", async () => {
    await assertFails(adminDb.collection("syllabus").doc("syl_bad_prog").set(
      makeValidBscSyllabus("syl_bad_prog", { programme: "GNM", createdBy: "admin_superuser" })
    ));
    return adminDb.collection("syllabus").doc("syl_bad_http").set(
      makeValidBscSyllabus("syl_bad_http", {
        pdfUrl: "http://insecure.example.org/syllabus.pdf",
        createdBy: "admin_superuser"
      })
    );
  });

  await expectFailure("Admin cannot forge createdBy with another UID when creating syllabus", () => {
    return adminDb.collection("syllabus").doc("syl_forged_uid").set(
      makeValidBscSyllabus("syl_forged_uid", { createdBy: "student_faizan" })
    );
  });

  await expectSuccess("Admin lists ALL /syllabus entries (both DRAFT and PUBLISHED)", async () => {
    const snap = await registryAdminDb.collection("syllabus").get();
    const statuses = new Set(snap.docs.map((d) => d.data().status));
    if (!statuses.has("DRAFT") || !statuses.has("PUBLISHED")) {
      throw new Error(`Expected DRAFT and PUBLISHED syllabus entries for Admin, got: ${Array.from(statuses).join(", ")}`);
    }
    return snap;
  });

  await expectSuccess("Student reads PUBLISHED syllabus entry and queries status == PUBLISHED", async () => {
    await assertSucceeds(studentDb.collection("syllabus").doc("syl_msc_pub_1").get());
    const snap = await studentDb.collection("syllabus").where("status", "==", "PUBLISHED").get();
    if (snap.docs.some((d) => d.data().status !== "PUBLISHED")) {
      throw new Error("Non-published syllabus leaked into Student query");
    }
    return snap;
  });

  await expectSuccess("Teacher queries PUBLISHED /syllabus entries", () => {
    return teacherDb.collection("syllabus").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student and Teacher cannot read DRAFT syllabus entry directly", async () => {
    await assertFails(studentDb.collection("syllabus").doc("syl_bsc_draft_1").get());
    return teacherDb.collection("syllabus").doc("syl_bsc_draft_1").get();
  });

  await expectFailure("Student and Teacher cannot run unfiltered /syllabus query or query DRAFT", async () => {
    await assertFails(studentDb.collection("syllabus").get());
    await assertFails(teacherDb.collection("syllabus").get());
    return studentDb.collection("syllabus").where("status", "==", "DRAFT").get();
  });

  await expectFailure("Unauthenticated visitor cannot read or list even PUBLISHED /syllabus", async () => {
    await assertFails(unauthDb.collection("syllabus").doc("syl_msc_pub_1").get());
    return unauthDb.collection("syllabus").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student and Teacher cannot create, update, or delete /syllabus entries", async () => {
    await assertFails(studentDb.collection("syllabus").doc("syl_stu_create").set(
      makeValidBscSyllabus("syl_stu_create", { status: "PUBLISHED", createdBy: "student_faizan" })
    ));
    await assertFails(teacherDb.collection("syllabus").doc("syl_msc_pub_1").update({
      title: "Tampered by Teacher",
      updatedAt: serverTimestamp()
    }));
    return studentDb.collection("syllabus").doc("syl_msc_pub_1").delete();
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot create, list, or delete /syllabus", async () => {
    await assertFails(demotedClaimAdminDb.collection("syllabus").get());
    await assertFails(demotedClaimAdminDb.collection("syllabus").doc("syl_demoted").set(
      makeValidBscSyllabus("syl_demoted", { createdBy: "demoted_claim_admin" })
    ));
    return demotedClaimAdminDb.collection("syllabus").doc("syl_msc_pub_1").delete();
  });

  await expectSuccess("Profile-verified ADMIN (magrayfazu46@gmail.com, NO custom claim, NO /admins doc) lists all /syllabus & creates/deletes syllabus", async () => {
    await assertSucceeds(usersOnlyAdminDb.collection("syllabus").get());
    await assertSucceeds(usersOnlyAdminDb.collection("syllabus").doc("syl_users_only").set(
      makeValidBscSyllabus("syl_users_only", { createdBy: "admin_users_only" })
    ));
    return usersOnlyAdminDb.collection("syllabus").doc("syl_users_only").delete();
  });

  await expectSuccess("Admin edits, publishes, unpublishes, and deletes a syllabus entry while preserving createdBy/createdAt", async () => {
    await assertSucceeds(registryAdminDb.collection("syllabus").doc("syl_bsc_draft_1").update({
      title: "B.Sc. Nursing Semester 1 Updated Syllabus",
      status: "PUBLISHED",
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(studentDb.collection("syllabus").doc("syl_bsc_draft_1").get());
    await assertSucceeds(adminDb.collection("syllabus").doc("syl_bsc_draft_1").update({
      status: "DRAFT",
      updatedAt: serverTimestamp()
    }));
    await assertFails(studentDb.collection("syllabus").doc("syl_bsc_draft_1").get());
    return registryAdminDb.collection("syllabus").doc("syl_bsc_draft_1").delete();
  });

  await expectFailure("Admin cannot alter immutable createdBy or createdAt during syllabus update", async () => {
    await assertFails(adminDb.collection("syllabus").doc("syl_msc_pub_1").update({
      createdBy: "student_faizan",
      updatedAt: serverTimestamp()
    }));
    return adminDb.collection("syllabus").doc("syl_msc_pub_1").update({
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    });
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 9: CROSS-USER DENIAL, INACTIVE ACCOUNTS, ADMIN NOTIFICATIONS & DEFAULT DENY
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 9: Cross-User, Inactive Accounts, Notifications & Default Deny ---");

  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();

    await db.collection("admin_notifications").doc("notif_1").set({
      id: "notif_1",
      title: "New Pending Queue Item",
      type: "SYSTEM"
    });

    await db.collection("users").doc("student_two").set({
      id: "student_two",
      email: "ayesha@nursinglibrary.org",
      fullName: "Ayesha K.",
      role: "STUDENT",
      isActive: true
    });

    await db.collection("users").doc("inactive_student").set({
      id: "inactive_student",
      email: "inactive.student@nursinglibrary.org",
      fullName: "Inactive Student",
      role: "STUDENT",
      isActive: false
    });

    await db.collection("users").doc("inactive_teacher").set({
      id: "inactive_teacher",
      email: "inactive.teacher@nursinglibrary.org",
      fullName: "Inactive Teacher",
      role: "TEACHER",
      isActive: false
    });

    await db.collection("user_feedback").doc("uf_inactive_student_prev").set({
      id: "uf_inactive_student_prev",
      type: "SUGGESTION",
      title: "Prior Suggestion Before Deactivation",
      author: null,
      subject: null,
      semester: null,
      category: "Other",
      description: "Submitted when account was active.",
      submittedByUid: "inactive_student",
      submittedByName: "Inactive Student",
      submittedByRole: "STUDENT",
      status: "PENDING",
      adminRemarks: null,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    });
  });

  const studentTwoDb = testEnv.authenticatedContext("student_two", {
    email: "ayesha@nursinglibrary.org"
  }).firestore();
  const inactiveStudentDb = testEnv.authenticatedContext("inactive_student", {
    email: "inactive.student@nursinglibrary.org"
  }).firestore();
  const inactiveTeacherDb = testEnv.authenticatedContext("inactive_teacher", {
    email: "inactive.teacher@nursinglibrary.org"
  }).firestore();

  // Admin notifications & remaining demoted/unauthorized admin collection checks
  await expectSuccess("Profile-verified active admins read /admin_notifications", async () => {
    await assertSucceeds(adminDb.collection("admin_notifications").doc("notif_1").get());
    await assertSucceeds(usersOnlyAdminDb.collection("admin_notifications").get());
    await assertSucceeds(claimAdminDb.collection("admin_notifications").get());
    return registryAdminDb.collection("admin_notifications").get();
  });

  await expectFailure("Admin, Student, Teacher, Claim-Without-Profile, Deactivated/Demoted Admin & Unauth cannot write or unauthorizedly read /admin_notifications", async () => {
    await assertFails(adminDb.collection("admin_notifications").doc("notif_client").set({ title: "Forged" }));
    await assertFails(claimNoProfileAdminDb.collection("admin_notifications").doc("notif_1").get());
    await assertFails(studentDb.collection("admin_notifications").doc("notif_1").get());
    await assertFails(teacherDb.collection("admin_notifications").doc("notif_1").get());
    await assertFails(deactivatedAdminDb.collection("admin_notifications").doc("notif_1").get());
    await assertFails(demotedClaimAdminDb.collection("admin_notifications").doc("notif_1").get());
    return unauthDb.collection("admin_notifications").doc("notif_1").get();
  });

  await expectFailure("Demoted /admins + custom-claim admin cannot write /categories", () => {
    return demotedClaimAdminDb.collection("categories").doc("cat_demoted").set({ name: "Demoted" });
  });

  // Cross-user access denial across /users and /user_feedback
  await expectFailure("Student and Teacher cannot list /users or update another user's profile", async () => {
    await assertFails(studentDb.collection("users").get());
    await assertFails(teacherDb.collection("users").get());
    await assertFails(studentDb.collection("users").doc("teacher_priyanka").update({ fullName: "Hacked" }));
    return teacherDb.collection("users").doc("student_faizan").get();
  });

  await expectFailure("Cross-user /user_feedback denial: Student Two & Teacher cannot read or query Student One's feedback", async () => {
    await assertFails(studentTwoDb.collection("user_feedback").doc("uf_student_book_1").get());
    await assertFails(studentTwoDb.collection("user_feedback").where("submittedByUid", "==", "student_faizan").get());
    await assertFails(teacherDb.collection("user_feedback").doc("uf_student_book_1").get());
    return teacherDb.collection("user_feedback").where("submittedByUid", "==", "student_faizan").get();
  });

  await expectFailure("Cross-user /user_feedback denial: Student cannot query Teacher's feedback or update uf_teacher_sug_1", async () => {
    await assertFails(studentDb.collection("user_feedback").where("submittedByUid", "==", "teacher_priyanka").get());
    return studentDb.collection("user_feedback").doc("uf_teacher_sug_1").update({
      status: "RESOLVED",
      updatedAt: serverTimestamp()
    });
  });

  // Inactive account (isActive: false) denial for Student, Teacher, and Deactivated Admin
  await expectFailure("Inactive Student (isActive: false) cannot read/list PUBLISHED /syllabus or /research_papers", async () => {
    await assertFails(inactiveStudentDb.collection("syllabus").doc("syl_msc_pub_1").get());
    await assertFails(inactiveStudentDb.collection("syllabus").where("status", "==", "PUBLISHED").get());
    await assertFails(inactiveStudentDb.collection("research_papers").doc("rp_pub_nopdf").get());
    return inactiveStudentDb.collection("research_papers").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Inactive Student (isActive: false) cannot read/list own or create /user_feedback or update own /users profile", async () => {
    await assertFails(inactiveStudentDb.collection("user_feedback").doc("uf_inactive_student_prev").get());
    await assertFails(inactiveStudentDb.collection("user_feedback").where("submittedByUid", "==", "inactive_student").get());
    await assertFails(inactiveStudentDb.collection("user_feedback").doc("uf_inact_stu").set(
      makeValidSuggestionFeedback("uf_inact_stu", "inactive_student", "STUDENT", "Inactive Student")
    ));
    return inactiveStudentDb.collection("users").doc("inactive_student").update({ fullName: "Reactivated?" });
  });

  await expectFailure("Inactive Teacher (isActive: false) cannot read/list /syllabus, /research_papers, submit /user_feedback or /pending_resources, or update own profile", async () => {
    await assertFails(inactiveTeacherDb.collection("syllabus").where("status", "==", "PUBLISHED").get());
    await assertFails(inactiveTeacherDb.collection("research_papers").where("status", "==", "PUBLISHED").get());
    await assertFails(inactiveTeacherDb.collection("user_feedback").doc("uf_inact_tea").set(
      makeValidMissingBookFeedback("uf_inact_tea", "inactive_teacher", "TEACHER", "Inactive Teacher")
    ));
    await assertFails(inactiveTeacherDb.collection("pending_resources").doc("edu_inact_tea").set({
      id: "edu_inact_tea",
      title: "Inactive Submission",
      author: "Inactive Teacher",
      suggestedCategory: "Applied Anatomy",
      assignedSemesters: [1],
      extractedCaption: "Blocked",
      status: "PENDING",
      submittedByRole: "TEACHER"
    }));
    return inactiveTeacherDb.collection("users").doc("inactive_teacher").update({ fullName: "Changed" });
  });

  await expectFailure("Deactivated Admin (isActive: false) cannot read/write /syllabus, /user_feedback, /research_papers, or /books", async () => {
    await assertFails(deactivatedAdminDb.collection("syllabus").get());
    await assertFails(deactivatedAdminDb.collection("syllabus").doc("syl_msc_pub_1").delete());
    await assertFails(deactivatedAdminDb.collection("user_feedback").get());
    await assertFails(deactivatedAdminDb.collection("user_feedback").doc("uf_teacher_sug_1").update({
      status: "RESOLVED",
      updatedAt: serverTimestamp()
    }));
    await assertFails(deactivatedAdminDb.collection("research_papers").get());
    return deactivatedAdminDb.collection("books").doc("book_deactivated_admin").set({ title: "Blocked" });
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 10 (PHASE 3): CATALOG /books & /categories CREATE, UPDATE, DELETE ENFORCEMENT
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 10 (Phase 3): Catalog Create / Update / Delete Security ---");

  await expectSuccess("Verified active Admin can create, update, and delete a Google Drive book in /books", async () => {
    const ref = adminDb.collection("books").doc("book_phase3_drive_1");
    await assertSucceeds(ref.set({
      id: "book_phase3_drive_1",
      title: "Phase 3 Pharmacology Textbook",
      author: "Dr. A. Sharma",
      categoryId: "cat_anatomy",
      semesters: [3, 4],
      sourceType: "GOOGLE_DRIVE",
      driveFileId: "1Phase3TestDriveFileId00001",
      fileFormat: "PDF",
      isActive: true
    }));
    await assertSucceeds(ref.update({
      title: "Phase 3 Pharmacology Textbook (2nd Ed)",
      verificationStatus: "PDF_VERIFIED"
    }));
    return ref.delete();
  });

  await expectSuccess("Verified active Admin can create, update, and delete a category in /categories", async () => {
    const ref = adminDb.collection("categories").doc("cat_phase3_temp");
    await assertSucceeds(ref.set({ id: "cat_phase3_temp", name: "Clinical Nursing Skills" }));
    await assertSucceeds(ref.update({ name: "Clinical Nursing Skills (Updated)" }));
    return ref.delete();
  });

  await expectFailure("Student cannot create, update, or delete /books or /categories", async () => {
    await assertFails(studentDb.collection("books").doc("book_student_create").set({ title: "Blocked" }));
    await assertFails(studentDb.collection("books").doc("book_anatomy_1").update({ title: "Tampered" }));
    await assertFails(studentDb.collection("books").doc("book_anatomy_1").delete());
    await assertFails(studentDb.collection("categories").doc("cat_anatomy").update({ name: "Tampered" }));
    return studentDb.collection("categories").doc("cat_anatomy").delete();
  });

  await expectFailure("Teacher cannot create, update, or delete /books or /categories", async () => {
    await assertFails(teacherDb.collection("books").doc("book_teacher_create").set({ title: "Blocked" }));
    await assertFails(teacherDb.collection("books").doc("book_anatomy_1").update({ title: "Tampered" }));
    await assertFails(teacherDb.collection("books").doc("book_anatomy_1").delete());
    await assertFails(teacherDb.collection("categories").doc("cat_anatomy").update({ name: "Tampered" }));
    return teacherDb.collection("categories").doc("cat_anatomy").delete();
  });

  await expectFailure("Unauthenticated Guest cannot create, update, or delete /books or /categories", async () => {
    await assertFails(unauthDb.collection("books").doc("book_guest_create").set({ title: "Blocked" }));
    await assertFails(unauthDb.collection("books").doc("book_anatomy_1").update({ title: "Tampered" }));
    await assertFails(unauthDb.collection("books").doc("book_anatomy_1").delete());
    await assertFails(unauthDb.collection("categories").doc("cat_anatomy").update({ name: "Tampered" }));
    return unauthDb.collection("categories").doc("cat_anatomy").delete();
  });

  await expectFailure("Deactivated Admin (isActive: false) cannot create, update, or delete /books or /categories", async () => {
    await assertFails(deactivatedAdminDb.collection("books").doc("book_deact_create").set({ title: "Blocked" }));
    await assertFails(deactivatedAdminDb.collection("books").doc("book_anatomy_1").update({ title: "Tampered" }));
    await assertFails(deactivatedAdminDb.collection("books").doc("book_anatomy_1").delete());
    return deactivatedAdminDb.collection("categories").doc("cat_anatomy").delete();
  });

  // -------------------------------------------------------------------------
  // TEST SUITE 11 (PHASE 3): GOOGLE DRIVE RESEARCH PAPERS & SYLLABUS SCHEMA + RBAC
  // -------------------------------------------------------------------------
  console.log("\n--- Suite 11 (Phase 3): Google Drive Research Papers & Syllabus Security ---");

  await expectSuccess("Verified active Admin creates & updates Google Drive Research Paper with driveFileId, language, and verificationStatus", async () => {
    const ref = adminDb.collection("research_papers").doc("rp_drive_phase3_1");
    await assertSucceeds(ref.set({
      id: "rp_drive_phase3_1",
      title: "Nurse-Led Sepsis Bundle Compliance in Rural ICUs",
      authors: "Dr. M. Rao, R. Verma",
      publicationYear: 2025,
      researchType: "ORIGINAL_STUDY",
      subject: "Adult Health Nursing (Medical Surgical)",
      journal: "Indian Journal of Critical Care Nursing",
      doi: "10.1234/ijccn.2025.004",
      evidenceLevel: "Level II",
      abstractText: "Prospective cohort evaluating sepsis bundle adherence across nursing shifts.",
      keywords: ["Sepsis", "ICU", "Nursing"],
      keyFindings: ["Early lactate draw improved by 34%"],
      clinicalImplication: "Embed sepsis screening prompts in bedside handoff.",
      pdfUrl: "https://drive.google.com/uc?export=download&id=1DriveResearchPdfFileId12345",
      sourceType: "GOOGLE_DRIVE",
      sourceUrl: "https://drive.google.com/file/d/1DriveResearchPdfFileId12345/view?usp=sharing",
      driveFileId: "1DriveResearchPdfFileId12345",
      language: "English",
      verificationStatus: "PDF_VERIFIED",
      isPublished: true,
      status: "PUBLISHED",
      createdBy: "admin_superuser",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(studentDb.collection("research_papers").doc("rp_drive_phase3_1").get());
    await assertSucceeds(ref.update({
      status: "DRAFT",
      isPublished: false,
      updatedAt: serverTimestamp()
    }));
    await assertFails(studentDb.collection("research_papers").doc("rp_drive_phase3_1").get());
    return ref.delete();
  });

  await expectSuccess("Verified active Admin creates & updates multi-semester Google Drive Syllabus with provenance & university metadata", async () => {
    const ref = adminDb.collection("syllabus").doc("syl_drive_phase3_1");
    await assertSucceeds(ref.set({
      id: "syl_drive_phase3_1",
      programme: "BSC",
      semester: 3,
      semesters: [3, 4],
      academicYear: null,
      specialty: "",
      termLabel: "",
      course: "B.Sc. Nursing",
      university: "Rajiv Gandhi University of Health Sciences",
      academicSession: "2025-2026",
      subject: "Pharmacology I & II",
      provenance: "UNIVERSITY_SPECIFIC",
      language: "English",
      title: "B.Sc. Nursing Semesters 3 & 4 Pharmacology Syllabus",
      description: "Combined semester syllabus for Pharmacology I and II.",
      pdfUrl: "https://drive.google.com/uc?export=download&id=1DriveSyllabusPdfFileId67890",
      sourceType: "GOOGLE_DRIVE",
      sourceUrl: "https://drive.google.com/file/d/1DriveSyllabusPdfFileId67890/view?usp=sharing",
      driveFileId: "1DriveSyllabusPdfFileId67890",
      verificationStatus: "LINK_FORMAT_VALID",
      isPublished: true,
      status: "PUBLISHED",
      createdBy: "admin_superuser",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(studentDb.collection("syllabus").doc("syl_drive_phase3_1").get());
    await assertSucceeds(teacherDb.collection("syllabus").doc("syl_drive_phase3_1").get());
    await assertSucceeds(ref.update({
      provenance: "OFFICIAL_INC",
      verificationStatus: "PDF_VERIFIED",
      updatedAt: serverTimestamp()
    }));
    return ref.delete();
  });

  await expectFailure("Admin cannot write invalid verificationStatus, invalid provenance, or insecure sourceUrl to /research_papers or /syllabus", async () => {
    await assertFails(adminDb.collection("research_papers").doc("rp_bad_verif").set({
      id: "rp_bad_verif",
      title: "Invalid Verification Paper",
      authors: "Author",
      publicationYear: 2025,
      researchType: "ORIGINAL_STUDY",
      subject: "Anatomy",
      journal: "Nursing Journal",
      doi: "",
      evidenceLevel: "Level II",
      abstractText: "Abstract",
      keywords: [],
      keyFindings: [],
      clinicalImplication: "",
      pdfUrl: "https://drive.google.com/uc?export=download&id=1DriveResearchPdfFileId12345",
      sourceType: "GOOGLE_DRIVE",
      sourceUrl: "http://insecure.drive.example.com/file",
      verificationStatus: "BOGUS_STATUS",
      status: "DRAFT",
      createdBy: "admin_superuser",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    }));
    return adminDb.collection("syllabus").doc("syl_bad_prov").set({
      id: "syl_bad_prov",
      programme: "BSC",
      semester: 1,
      semesters: [1],
      academicYear: null,
      specialty: "",
      termLabel: "",
      provenance: "FAKE_OFFICIAL",
      title: "Bad Provenance Syllabus",
      description: "",
      pdfUrl: "https://drive.google.com/uc?export=download&id=1DriveSyllabusPdfFileId67890",
      status: "DRAFT",
      createdBy: "admin_superuser",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    });
  });

  await expectFailure("Non-admin (Student, Teacher, Unauthenticated) cannot create Google Drive Research Papers or Syllabus", async () => {
    await assertFails(studentDb.collection("research_papers").doc("rp_stu_drive").set({
      id: "rp_stu_drive",
      title: "Unauthorized Paper",
      authors: "Student",
      publicationYear: 2025,
      researchType: "ORIGINAL_STUDY",
      subject: "Anatomy",
      journal: "Journal",
      doi: "",
      evidenceLevel: "Level III",
      abstractText: "Blocked",
      keywords: [],
      keyFindings: [],
      clinicalImplication: "",
      sourceType: "GOOGLE_DRIVE",
      driveFileId: "1DriveResearchPdfFileId12345",
      status: "PUBLISHED",
      createdBy: "student_faizan",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    }));
    return teacherDb.collection("syllabus").doc("syl_tea_drive").set({
      id: "syl_tea_drive",
      programme: "BSC",
      semester: 1,
      semesters: [1],
      academicYear: null,
      specialty: "",
      termLabel: "",
      sourceType: "GOOGLE_DRIVE",
      driveFileId: "1DriveSyllabusPdfFileId67890",
      title: "Unauthorized Syllabus",
      description: "",
      status: "PUBLISHED",
      createdBy: "teacher_priyanka",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    });
  });

  await expectSuccess("Admin creates & edits B.Sc. Syllabus covering all Semesters 1..8 and exact max field lengths (course=150, university=200, academicSession=80)", async () => {
    const ref = adminDb.collection("syllabus").doc("syl_phase3_max_bounds");
    await assertSucceeds(ref.set({
      id: "syl_phase3_max_bounds",
      programme: "BSC",
      semester: 1,
      semesters: [1, 2, 3, 4, 5, 6, 7, 8],
      academicYear: null,
      specialty: "",
      termLabel: "",
      course: "C".repeat(150),
      university: "U".repeat(200),
      academicSession: "S".repeat(80),
      subject: "Nursing Foundation I and II",
      provenance: "OFFICIAL_INC",
      language: "English",
      title: "B.Sc. Nursing Complete Semesters 1-8 INC Syllabus",
      description: "Full 8-semester syllabus covering all B.Sc. Nursing semesters.",
      pdfUrl: "https://drive.google.com/uc?export=download&id=1DriveSyllabusMaxBounds12345",
      sourceType: "GOOGLE_DRIVE",
      sourceUrl: "https://drive.google.com/file/d/1DriveSyllabusMaxBounds12345/view?usp=sharing",
      driveFileId: "1DriveSyllabusMaxBounds12345",
      verificationStatus: "PDF_VERIFIED",
      isPublished: true,
      status: "PUBLISHED",
      createdBy: "admin_superuser",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(studentDb.collection("syllabus").doc("syl_phase3_max_bounds").get());
    await assertSucceeds(teacherDb.collection("syllabus").doc("syl_phase3_max_bounds").get());
    await assertSucceeds(ref.update({
      semester: 8,
      semesters: [7, 8],
      updatedAt: serverTimestamp()
    }));
    return ref.delete();
  });

  await expectFailure("Admin cannot write invalid syllabus semesters list values (0, 9, mixed invalid, or non-int strings)", async () => {
    const base = {
      programme: "BSC",
      semester: 1,
      academicYear: null,
      specialty: "",
      termLabel: "",
      title: "Invalid Semesters Syllabus",
      description: "",
      status: "DRAFT",
      createdBy: "admin_superuser",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    };
    await assertFails(adminDb.collection("syllabus").doc("syl_bad_sems_0").set({ ...base, id: "syl_bad_sems_0", semesters: [0] }));
    await assertFails(adminDb.collection("syllabus").doc("syl_bad_sems_9").set({ ...base, id: "syl_bad_sems_9", semesters: [1, 9] }));
    await assertFails(adminDb.collection("syllabus").doc("syl_bad_sems_str").set({ ...base, id: "syl_bad_sems_str", semesters: ["1", "2"] }));
    return adminDb.collection("syllabus").doc("syl_bad_sems_over8").set({ ...base, id: "syl_bad_sems_over8", semesters: [1, 2, 3, 4, 5, 6, 7, 8, 1] });
  });

  await expectFailure("Admin cannot exceed max lengths for syllabus course (>150), academicSession (>80), or university (>200)", async () => {
    const base = {
      programme: "BSC",
      semester: 1,
      semesters: [1],
      academicYear: null,
      specialty: "",
      termLabel: "",
      title: "Overlength Field Syllabus",
      description: "",
      status: "DRAFT",
      createdBy: "admin_superuser",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    };
    await assertFails(adminDb.collection("syllabus").doc("syl_course_151").set({ ...base, id: "syl_course_151", course: "C".repeat(151) }));
    await assertFails(adminDb.collection("syllabus").doc("syl_session_81").set({ ...base, id: "syl_session_81", academicSession: "S".repeat(81) }));
    return adminDb.collection("syllabus").doc("syl_univ_201").set({ ...base, id: "syl_univ_201", university: "U".repeat(201) });
  });

  // ---------------------------------------------------------------------------
  // SECTION 9: IN-APP ANDROID UPDATE CONFIG (/app_config/android_update)
  // ---------------------------------------------------------------------------
  console.log("\n--- Testing /app_config/android_update Security Rules ---");

  const VALID_UPDATE_CONFIG = {
    latestVersionCode: 3,
    latestVersionName: "1.2.0",
    minimumSupportedVersionCode: 2,
    apkDownloadUrl: "https://github.com/nursing-library/android-app/releases/download/v1.2.0/nursing-library-v1.2.0.apk",
    apkSha256: "a".repeat(64),
    forceUpdate: false,
    updateTitle: "Nursing Library v1.2.0 Available",
    releaseNotes: "Improved PDF reader and new clinical study guides.",
    isUpdateEnabled: true,
    expectedApkSizeBytes: 24500000,
    updatedBy: "admin_superuser",
    updatedAt: serverTimestamp()
  };

  await expectSuccess("Verified Admin can publish valid /app_config/android_update metadata", () =>
    adminDb.collection("app_config").doc("android_update").set(VALID_UPDATE_CONFIG)
  );

  await expectSuccess("Unauthenticated / Guest user can get /app_config/android_update", () =>
    unauthDb.collection("app_config").doc("android_update").get()
  );

  await expectSuccess("Student can get /app_config/android_update", () =>
    studentDb.collection("app_config").doc("android_update").get()
  );

  await expectSuccess("Teacher/Educator can get /app_config/android_update", () =>
    teacherDb.collection("app_config").doc("android_update").get()
  );

  await expectFailure("Guest, Student, and Teacher cannot write /app_config/android_update", async () => {
    await assertFails(unauthDb.collection("app_config").doc("android_update").set(VALID_UPDATE_CONFIG));
    await assertFails(studentDb.collection("app_config").doc("android_update").update({ forceUpdate: true }));
    return teacherDb.collection("app_config").doc("android_update").update({ isUpdateEnabled: false });
  });

  await expectSuccess("Admin can publish safe external HTTPS APK URLs (direct APK, query string, and explicit :443)", async () => {
    await assertSucceeds(adminDb.collection("app_config").doc("android_update").set({
      ...VALID_UPDATE_CONFIG,
      apkDownloadUrl: "https://cdn.nursinglibrary.org/releases/nursing-library-v1.3.0.apk"
    }));
    await assertSucceeds(adminDb.collection("app_config").doc("android_update").set({
      ...VALID_UPDATE_CONFIG,
      apkDownloadUrl: "https://downloads.example.org/files/latest?alt=media"
    }));
    return adminDb.collection("app_config").doc("android_update").set({
      ...VALID_UPDATE_CONFIG,
      apkDownloadUrl: "https://releases.nursing.edu:443/v2/nursing.apk"
    });
  });

  await expectFailure("Admin cannot publish cleartext/unsafe schemes, private/loopback hosts, non-443 ports, credentials, traversal, bare/query-only paths, invalid SHA-256, or inverted version bounds", async () => {
    const ref = adminDb.collection("app_config").doc("android_update");
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "http://github.com/nursing-library/android-app/releases/download/v1.2.0/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "http://cdn.nursinglibrary.org/releases/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "ftp://cdn.nursinglibrary.org/releases/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "javascript:alert(1)" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://user:pass@cdn.nursinglibrary.org/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://localhost/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://sub.LOCALHOST/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://127.0.0.1/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://0.0.0.0/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://0.1.2.3/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://10.0.0.5/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://192.168.1.10/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://172.16.0.1/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://169.254.169.254/latest/meta-data" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://cdn.nursinglibrary.org:8443/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://cdn.nursinglibrary.org/releases/../secret.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://cdn.nursinglibrary.org/" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://cdn.nursinglibrary.org/?alt=media" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://intranet/app.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkDownloadUrl: "https://cdn.nursinglibrary.org/app v2.apk" }));
    await assertFails(ref.set({ ...VALID_UPDATE_CONFIG, apkSha256: "not-a-valid-sha256" }));
    return ref.set({ ...VALID_UPDATE_CONFIG, minimumSupportedVersionCode: 5, latestVersionCode: 3 });
  });

  await expectFailure("Nobody (including Admin) can delete /app_config/android_update", () =>
    adminDb.collection("app_config").doc("android_update").delete()
  );

  // ---------------------------------------------------------------------------
  // SECTION 10: PUSH NOTIFICATION SYSTEM SECURITY RULES
  //   - /notification_campaigns/{campaignId}
  //   - /users/{userId}/notifications/{notificationId}
  //   - /users/{userId}/fcm_tokens/{tokenId}
  //   - /users/{userId}/notification_settings/preferences
  // ---------------------------------------------------------------------------
  console.log("\n--- Testing Push Notification System Security Rules ---");

  const makeValidCampaign = (campaignId, createdByUid, overrides = {}) => ({
    id: campaignId,
    eventKey: campaignId,
    title: "New Semester 3 Pharmacology Book Published",
    body: "Applied Pharmacology for B.Sc. Nursing Semester 3 is now live in the library.",
    category: "NEW_BOOK",
    targetMode: "SEMESTER_WISE",
    audienceType: "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS",
    targetSemesters: [3],
    contentId: "book_pharm_3",
    contentTitle: "Applied Pharmacology",
    universityId: null,
    isAutomatic: true,
    createdByUid,
    createdByName: "Super Admin",
    status: "QUEUED",
    targetUserCount: 0,
    inboxWrittenCount: 0,
    fcmAcceptedCount: 0,
    fcmFailedCount: 0,
    invalidTokensCleanedCount: 0,
    attemptCount: 0,
    lastError: null,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Verified active Admin creates and reads a valid QUEUED notification campaign (including orderBy createdAt desc limit 100)", async () => {
    await assertSucceeds(
      adminDb.collection("notification_campaigns").doc("pub_book_pharm_3").set(
        makeValidCampaign("pub_book_pharm_3", "admin_superuser")
      )
    );
    await assertSucceeds(
      registryAdminDb.collection("notification_campaigns").doc("pub_book_pharm_3").get()
    );
    await assertSucceeds(
      adminDb.collection("notification_campaigns").get()
    );
    return adminDb
      .collection("notification_campaigns")
      .orderBy("createdAt", "desc")
      .limit(100)
      .get();
  });

  await expectFailure("Admin cannot forge ACCEPTED_BY_FCM status, nonzero delivery counters, invalid semester, or mismatched createdByUid on campaign create", async () => {
    await assertFails(
      adminDb.collection("notification_campaigns").doc("camp_forged_status").set(
        makeValidCampaign("camp_forged_status", "admin_superuser", { status: "ACCEPTED_BY_FCM" })
      )
    );
    await assertFails(
      adminDb.collection("notification_campaigns").doc("camp_forged_count").set(
        makeValidCampaign("camp_forged_count", "admin_superuser", { fcmAcceptedCount: 5 })
      )
    );
    await assertFails(
      adminDb.collection("notification_campaigns").doc("camp_empty_sems").set(
        makeValidCampaign("camp_empty_sems", "admin_superuser", {
          audienceType: "SELECTED_SEMESTER_STUDENTS",
          targetSemesters: []
        })
      )
    );
    await assertFails(
      adminDb.collection("notification_campaigns").doc("camp_bad_sem9").set(
        makeValidCampaign("camp_bad_sem9", "admin_superuser", { targetSemesters: [9] })
      )
    );
    await assertFails(
      adminDb.collection("notification_campaigns").doc("camp_forged_processed_at").set(
        makeValidCampaign("camp_forged_processed_at", "admin_superuser", { processedAt: serverTimestamp() })
      )
    );
    return adminDb.collection("notification_campaigns").doc("camp_bad_creator").set(
      makeValidCampaign("camp_bad_creator", "student_faizan")
    );
  });

  await expectSuccess("Admin can create notification campaigns with valid optional actionUrl (HTTPS website, Drive link, or null)", async () => {
    await assertSucceeds(
      adminDb.collection("notification_campaigns").doc("camp_action_https").set(
        makeValidCampaign("camp_action_https", "admin_superuser", {
          actionUrl: "https://www.nursinglibrary.org/notices/exam-schedule#spring"
        })
      )
    );
    await assertSucceeds(
      adminDb.collection("notification_campaigns").doc("camp_action_drive").set(
        makeValidCampaign("camp_action_drive", "admin_superuser", {
          actionUrl: "https://drive.google.com/file/d/1NoticePdfFileId12345/view?usp=sharing"
        })
      )
    );
    await assertSucceeds(
      adminDb.collection("notification_campaigns").doc("camp_action_share_google").set(
        makeValidCampaign("camp_action_share_google", "admin_superuser", {
          actionUrl: "https://share.google/1AW6WdRlF5Y6yPxqk"
        })
      )
    );
    return adminDb.collection("notification_campaigns").doc("camp_action_null").set(
      makeValidCampaign("camp_action_null", "admin_superuser", { actionUrl: null })
    );
  });

  await expectFailure("Admin cannot create notification campaigns with invalid actionUrl or removed imageUrl field", async () => {
    const col = adminDb.collection("notification_campaigns");
    await assertFails(col.doc("camp_bad_http").set(makeValidCampaign("camp_bad_http", "admin_superuser", { actionUrl: "http://example.com/notice" })));
    await assertFails(col.doc("camp_bad_js").set(makeValidCampaign("camp_bad_js", "admin_superuser", { actionUrl: "javascript:alert(1)" })));
    await assertFails(col.doc("camp_bad_empty").set(makeValidCampaign("camp_bad_empty", "admin_superuser", { actionUrl: "" })));
    await assertFails(col.doc("camp_bad_nodot").set(makeValidCampaign("camp_bad_nodot", "admin_superuser", { actionUrl: "https://localhost/notice" })));
    await assertFails(col.doc("camp_bad_space").set(makeValidCampaign("camp_bad_space", "admin_superuser", { actionUrl: "https://example.com/my notice" })));
    await assertFails(col.doc("camp_bad_creds").set(makeValidCampaign("camp_bad_creds", "admin_superuser", { actionUrl: "https://user:pass@example.com/notice" })));
    await assertFails(col.doc("camp_bad_long").set(makeValidCampaign("camp_bad_long", "admin_superuser", { actionUrl: "https://example.com/" + "a".repeat(2000) })));
    return col.doc("camp_legacy_img").set(makeValidCampaign("camp_legacy_img", "admin_superuser", { imageUrl: "https://example.com/banner.png" }));
  });

  await expectSuccess("Admin can safely retry a FAILED/BACKEND_NOT_CONFIGURED campaign by transitioning status back to QUEUED", async () => {
    await assertSucceeds(
      adminDb.collection("notification_campaigns").doc("camp_retry_1").set(
        makeValidCampaign("camp_retry_1", "admin_superuser", { status: "BACKEND_NOT_CONFIGURED" })
      )
    );
    return adminDb.collection("notification_campaigns").doc("camp_retry_1").update({
      status: "QUEUED",
      updatedAt: serverTimestamp()
    });
  });

  await expectFailure("Admin cannot delete campaigns or arbitrarily modify title/counters on campaign update", async () => {
    await assertFails(
      adminDb.collection("notification_campaigns").doc("pub_book_pharm_3").update({
        title: "Tampered Title",
        updatedAt: serverTimestamp()
      })
    );
    return adminDb.collection("notification_campaigns").doc("pub_book_pharm_3").delete();
  });

  await expectFailure("Student, Teacher, Deactivated Admin, and Guest cannot read or create /notification_campaigns", async () => {
    await assertFails(studentDb.collection("notification_campaigns").doc("pub_book_pharm_3").get());
    await assertFails(teacherDb.collection("notification_campaigns").get());
    await assertFails(deactivatedAdminDb.collection("notification_campaigns").get());
    await assertFails(unauthDb.collection("notification_campaigns").get());
    await assertFails(
      studentDb.collection("notification_campaigns").doc("camp_stu").set(
        makeValidCampaign("camp_stu", "student_faizan")
      )
    );
    return teacherDb.collection("notification_campaigns").doc("camp_tea").set(
      makeValidCampaign("camp_tea", "teacher_priyanka")
    );
  });

  // Seed backend-written user inbox notification (Worker uses Admin SDK / bypasses rules)
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("users").doc("student_faizan").collection("notifications").doc("pub_book_pharm_3").set({
      id: "pub_book_pharm_3",
      campaignId: "pub_book_pharm_3",
      title: "New Semester 3 Pharmacology Book Published",
      body: "Applied Pharmacology for B.Sc. Nursing Semester 3 is now live in the library.",
      category: "NEW_BOOK",
      contentId: "book_pharm_3",
      contentTitle: "Applied Pharmacology",
      targetSemesters: [3],
      isRead: false,
      createdAt: serverTimestamp()
    });
  });

  await expectSuccess("Student reads own /users/{uid}/notifications and marks own notification as read", async () => {
    const notifRef = studentDb.collection("users").doc("student_faizan").collection("notifications").doc("pub_book_pharm_3");
    await assertSucceeds(notifRef.get());
    await assertSucceeds(studentDb.collection("users").doc("student_faizan").collection("notifications").get());
    return notifRef.update({
      isRead: true,
      readAt: serverTimestamp()
    });
  });

  await expectFailure("Student cannot forge new inbox notifications, tamper title/body, revert isRead to false, or delete own notification", async () => {
    const colRef = studentDb.collection("users").doc("student_faizan").collection("notifications");
    await assertFails(colRef.doc("forged_notif").set({
      id: "forged_notif",
      campaignId: "forged_notif",
      title: "Forged",
      body: "Forged",
      category: "ANNOUNCEMENT",
      isRead: false,
      createdAt: serverTimestamp()
    }));
    await assertFails(colRef.doc("pub_book_pharm_3").update({
      title: "Tampered",
      isRead: true,
      readAt: serverTimestamp()
    }));
    await assertFails(colRef.doc("pub_book_pharm_3").update({
      isRead: false,
      readAt: serverTimestamp()
    }));
    return colRef.doc("pub_book_pharm_3").delete();
  });

  await expectFailure("Other users, Teachers, Inactive Students, and Guests cannot read or modify Student's private notifications", async () => {
    const targetPath = (db) => db.collection("users").doc("student_faizan").collection("notifications").doc("pub_book_pharm_3");
    await assertFails(studentTwoDb.collection("users").doc("student_faizan").collection("notifications").get());
    await assertFails(targetPath(teacherDb).get());
    await assertFails(targetPath(unauthDb).get());
    await assertFails(targetPath(studentTwoDb).update({ isRead: true, readAt: serverTimestamp() }));
    return inactiveStudentDb.collection("users").doc("inactive_student").collection("notifications").get();
  });

  // FCM Device Tokens: /users/{userId}/fcm_tokens/{tokenId}
  const validTokenDoc = (tokenId) => ({
    tokenId,
    token: "fcm_valid_device_registration_token_sample_9876543210",
    platform: "ANDROID",
    deviceModel: "Google Pixel 8",
    appVersionName: "1.1.0",
    isActive: true,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp()
  });

  await expectSuccess("Active Student registers, reads, updates, and deletes (on logout) their own FCM token", async () => {
    const tokenRef = studentDb.collection("users").doc("student_faizan").collection("fcm_tokens").doc("tok_pixel8_abcd1234");
    await assertSucceeds(tokenRef.set(validTokenDoc("tok_pixel8_abcd1234")));
    await assertSucceeds(tokenRef.get());
    await assertSucceeds(tokenRef.update({
      isActive: false,
      updatedAt: serverTimestamp()
    }));
    return tokenRef.delete();
  });

  await expectFailure("Cross-user, Guest, and invalid FCM token schema writes are strictly denied", async () => {
    const studentTokenRef = studentDb.collection("users").doc("student_faizan").collection("fcm_tokens").doc("tok_pixel8_second12");
    await assertSucceeds(studentTokenRef.set(validTokenDoc("tok_pixel8_second12")));
    await assertFails(teacherDb.collection("users").doc("student_faizan").collection("fcm_tokens").get());
    await assertFails(studentTwoDb.collection("users").doc("student_faizan").collection("fcm_tokens").doc("tok_pixel8_second12").get());
    await assertFails(unauthDb.collection("users").doc("student_faizan").collection("fcm_tokens").doc("tok_pixel8_second12").get());
    await assertFails(studentTwoDb.collection("users").doc("student_faizan").collection("fcm_tokens").doc("tok_pixel8_second12").delete());
    return studentDb.collection("users").doc("student_faizan").collection("fcm_tokens").doc("tok_short_bad123").set({
      ...validTokenDoc("tok_short_bad123"),
      token: "too_short"
    });
  });

  // Notification Settings: /users/{userId}/notification_settings/preferences
  const validPrefs = (overrides = {}) => ({
    masterEnabled: true,
    booksEnabled: true,
    syllabusEnabled: true,
    researchPapersEnabled: false,
    previousYearPapersEnabled: true,
    announcementsEnabled: true,
    subscribedSemesters: [2, 4, 6],
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Active Teacher saves and reads own /notification_settings/preferences with subscribedSemesters", async () => {
    const prefRef = teacherDb.collection("users").doc("teacher_priyanka").collection("notification_settings").doc("preferences");
    await assertSucceeds(prefRef.set(validPrefs()));
    return prefRef.get();
  });

  await expectFailure("User cannot write arbitrary doc IDs, invalid semester 9, delete preferences, or access another user's preferences", async () => {
    await assertFails(
      teacherDb.collection("users").doc("teacher_priyanka").collection("notification_settings").doc("other_doc").set(validPrefs())
    );
    await assertFails(
      teacherDb.collection("users").doc("teacher_priyanka").collection("notification_settings").doc("preferences").set(
        validPrefs({ subscribedSemesters: [1, 9] })
      )
    );
    await assertFails(
      teacherDb.collection("users").doc("teacher_priyanka").collection("notification_settings").doc("preferences").delete()
    );
    await assertFails(
      studentDb.collection("users").doc("teacher_priyanka").collection("notification_settings").doc("preferences").get()
    );
    return unauthDb.collection("users").doc("teacher_priyanka").collection("notification_settings").doc("preferences").get();
  });

  // ---------------------------------------------------------------------------
  // SECTION 11: PREVIOUS YEAR QUESTION PAPERS (/previous_year_papers/{paperId})
  //   - Supports Semesters 1..8 across university_of_jammu, university_of_kashmir, iust
  // ---------------------------------------------------------------------------
  console.log("\n--- Testing /previous_year_papers Security Rules (Semesters 1-8) ---");

  const makeValidPyq = (paperId, createdByUid, overrides = {}) => ({
    id: paperId,
    universityId: "university_of_kashmir",
    universityName: "University of Kashmir",
    semester: 1,
    subjectId: "sem1_anatomy_physiology",
    subjectName: "Applied Anatomy & Applied Physiology",
    examYear: 2025,
    title: "B.Sc. Nursing Sem 1 Applied Anatomy & Physiology 2025",
    sourceType: "GOOGLE_DRIVE",
    sourceUrl: "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz/view?usp=sharing",
    pdfUrl: "https://drive.google.com/uc?export=download&id=1AbCdEfGhIjKlMnOpQrStUvWxYz",
    driveFileId: "1AbCdEfGhIjKlMnOpQrStUvWxYz",
    verificationStatus: "PDF_VERIFIED",
    status: "DRAFT",
    isPublished: false,
    createdBy: createdByUid,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Verified active Admin creates DRAFT, VERIFIED, and PUBLISHED PYQ papers across Semesters 1, 7, and 8", async () => {
    await assertSucceeds(
      adminDb.collection("previous_year_papers").doc("pyq_uok_s1_2025").set(
        makeValidPyq("pyq_uok_s1_2025", "admin_superuser", {
          semester: 1,
          verificationStatus: "LINK_FORMAT_VALID",
          status: "DRAFT",
          isPublished: false
        })
      )
    );
    await assertSucceeds(
      adminDb.collection("previous_year_papers").doc("pyq_uok_s2_verified_2025").set(
        makeValidPyq("pyq_uok_s2_verified_2025", "admin_superuser", {
          semester: 2,
          verificationStatus: "PDF_VERIFIED",
          status: "VERIFIED",
          isPublished: false
        })
      )
    );
    await assertSucceeds(
      adminDb.collection("previous_year_papers").doc("pyq_uj_s7_2025").set(
        makeValidPyq("pyq_uj_s7_2025", "admin_superuser", {
          universityId: "university_of_jammu",
          universityName: "University of Jammu",
          semester: 7,
          verificationStatus: "PDF_VERIFIED",
          status: "PUBLISHED",
          isPublished: true
        })
      )
    );
    return adminDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").set(
      makeValidPyq("pyq_iust_s8_2025", "admin_superuser", {
        universityId: "iust",
        universityName: "IUST",
        semester: 8,
        verificationStatus: "PDF_VERIFIED",
        status: "PUBLISHED",
        isPublished: true
      })
    );
  });

  await expectSuccess("Admin transitions PYQ through DRAFT -> VERIFIED -> PUBLISHED -> DRAFT while preserving immutable createdBy/createdAt and deletes PYQ paper", async () => {
    const ref = adminDb.collection("previous_year_papers").doc("pyq_uok_s1_2025");
    // Step 1: Verify draft paper (DRAFT -> VERIFIED, stays admin-only)
    await assertSucceeds(ref.update({
      verificationStatus: "PDF_VERIFIED",
      status: "VERIFIED",
      isPublished: false,
      updatedAt: serverTimestamp()
    }));
    // Step 2: Publish verified paper (VERIFIED -> PUBLISHED)
    await assertSucceeds(ref.update({
      status: "PUBLISHED",
      isPublished: true,
      updatedAt: serverTimestamp()
    }));
    // Step 3: Unpublish back to DRAFT
    await assertSucceeds(ref.update({
      status: "DRAFT",
      isPublished: false,
      updatedAt: serverTimestamp()
    }));
    const tempRef = adminDb.collection("previous_year_papers").doc("pyq_temp_delete_s8");
    await assertSucceeds(tempRef.set(makeValidPyq("pyq_temp_delete_s8", "admin_superuser", { semester: 8 })));
    return tempRef.delete();
  });

  await expectFailure("Admin cannot skip VERIFIED (DRAFT -> PUBLISHED directly) or mark VERIFIED/PUBLISHED without PDF_VERIFIED", async () => {
    const draftRef = adminDb.collection("previous_year_papers").doc("pyq_uok_s1_2025");
    // Direct DRAFT -> PUBLISHED update must fail
    await assertFails(draftRef.update({
      verificationStatus: "PDF_VERIFIED",
      status: "PUBLISHED",
      isPublished: true,
      updatedAt: serverTimestamp()
    }));
    // Marking VERIFIED without PDF_VERIFIED must fail
    await assertFails(
      adminDb.collection("previous_year_papers").doc("pyq_bad_verified").set(
        makeValidPyq("pyq_bad_verified", "admin_superuser", {
          verificationStatus: "LINK_FORMAT_VALID",
          status: "VERIFIED",
          isPublished: false
        })
      )
    );
    // Marking VERIFIED with isPublished=true must fail
    await assertFails(
      adminDb.collection("previous_year_papers").doc("pyq_bad_verified_pub").set(
        makeValidPyq("pyq_bad_verified_pub", "admin_superuser", {
          verificationStatus: "PDF_VERIFIED",
          status: "VERIFIED",
          isPublished: true
        })
      )
    );
    // Publishing without PDF_VERIFIED must fail
    return adminDb.collection("previous_year_papers").doc("pyq_bad_unverified_pub").set(
      makeValidPyq("pyq_bad_unverified_pub", "admin_superuser", {
        verificationStatus: "UNVERIFIED",
        status: "PUBLISHED",
        isPublished: true
      })
    );
  });

  await expectSuccess("Active Student and Teacher read and query PUBLISHED PYQ papers (including Semester 8)", async () => {
    await assertSucceeds(studentDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").get());
    await assertSucceeds(teacherDb.collection("previous_year_papers").doc("pyq_uj_s7_2025").get());
    await assertSucceeds(studentDb.collection("previous_year_papers").where("status", "==", "PUBLISHED").get());
    return teacherDb.collection("previous_year_papers").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student, Teacher, Deactivated User, and Guest cannot read DRAFT or VERIFIED PYQ papers or run unfiltered list queries", async () => {
    await assertFails(studentDb.collection("previous_year_papers").doc("pyq_uok_s1_2025").get());
    await assertFails(teacherDb.collection("previous_year_papers").doc("pyq_uok_s1_2025").get());
    await assertFails(studentDb.collection("previous_year_papers").doc("pyq_uok_s2_verified_2025").get());
    await assertFails(teacherDb.collection("previous_year_papers").doc("pyq_uok_s2_verified_2025").get());
    await assertFails(studentDb.collection("previous_year_papers").where("status", "==", "VERIFIED").get());
    await assertFails(studentDb.collection("previous_year_papers").get());
    await assertFails(teacherDb.collection("previous_year_papers").get());
    await assertFails(inactiveStudentDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").get());
    await assertFails(unauthDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").get());
    return unauthDb.collection("previous_year_papers").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student, Teacher, Deactivated Admin, and Guest cannot create, update, or delete PYQ papers", async () => {
    await assertFails(studentDb.collection("previous_year_papers").doc("pyq_stu_bad").set(makeValidPyq("pyq_stu_bad", "student_faizan")));
    await assertFails(teacherDb.collection("previous_year_papers").doc("pyq_tea_bad").set(makeValidPyq("pyq_tea_bad", "teacher_priyanka")));
    await assertFails(deactivatedAdminDb.collection("previous_year_papers").doc("pyq_deact_bad").set(makeValidPyq("pyq_deact_bad", "deactivated_admin")));
    await assertFails(studentDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").update({ title: "Tampered", updatedAt: serverTimestamp() }));
    return teacherDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").delete();
  });

  await expectFailure("Admin cannot write invalid PYQ semester (0 or 9), unknown university, non-HTTPS URL, or forged createdBy", async () => {
    await assertFails(adminDb.collection("previous_year_papers").doc("pyq_bad_s0").set(makeValidPyq("pyq_bad_s0", "admin_superuser", { semester: 0 })));
    await assertFails(adminDb.collection("previous_year_papers").doc("pyq_bad_s9").set(makeValidPyq("pyq_bad_s9", "admin_superuser", { semester: 9 })));
    await assertFails(adminDb.collection("previous_year_papers").doc("pyq_bad_uni").set(makeValidPyq("pyq_bad_uni", "admin_superuser", { universityId: "unknown_uni" })));
    await assertFails(adminDb.collection("previous_year_papers").doc("pyq_bad_http").set(makeValidPyq("pyq_bad_http", "admin_superuser", { pdfUrl: "http://insecure.example.com/paper.pdf" })));
    await assertFails(adminDb.collection("previous_year_papers").doc("pyq_bad_creator").set(makeValidPyq("pyq_bad_creator", "student_faizan")));
    return adminDb.collection("previous_year_papers").doc("pyq_uok_s1_2025").update({ createdBy: "student_faizan", updatedAt: serverTimestamp() });
  });

  // ==================== 12. CLINICAL SKILLS VIDEO LIBRARY (/clinical_skills) ====================
  console.log("\n--- 12. Clinical Skills Video Library (/clinical_skills) ---");

  const makeValidClinicalSkill = (id, createdBy, overrides = {}) => ({
    id,
    title: "Peripheral IV Cannulation Demonstration",
    specialty: "medical_surgical_nursing",
    procedureCategory: "IV Therapy & Venipuncture",
    procedureName: "Peripheral IV Cannulation",
    description: "Step-by-step aseptic peripheral intravenous cannulation technique for adult medical-surgical nursing care.",
    learningObjectives: [
      "Identify appropriate peripheral venipuncture sites",
      "Demonstrate sterile preparation and tourniquet application"
    ],
    precautions: "Verify patient allergies, maintain strict asepsis, and avoid limbs with AV fistulas.",
    semesters: [3, 4],
    sourceType: "GOOGLE_DRIVE",
    sourceUrl: "https://drive.google.com/file/d/1ClinicalSkillVideoId12345/view?usp=sharing",
    driveFileId: "1ClinicalSkillVideoId12345",
    verificationStatus: "ACCESSIBLE",
    status: "DRAFT",
    createdBy,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Admin creates valid DRAFT and PUBLISHED clinical skills videos across all 6 specialties", async () => {
    const specialties = [
      "nursing_foundation",
      "medical_surgical_nursing",
      "community_health_nursing",
      "child_health_nursing",
      "mental_health_nursing",
      "obstetrics_gynaecology_nursing"
    ];
    for (let i = 0; i < specialties.length; i++) {
      const spec = specialties[i];
      const docId = `csk_pub_${i + 1}`;
      await assertSucceeds(
        adminDb.collection("clinical_skills").doc(docId).set(
          makeValidClinicalSkill(docId, "admin_superuser", {
            specialty: spec,
            status: "PUBLISHED",
            semesters: [i + 1, 8]
          })
        )
      );
    }
    return adminDb.collection("clinical_skills").doc("csk_draft_1").set(
      makeValidClinicalSkill("csk_draft_1", "admin_superuser", {
        specialty: "nursing_foundation",
        status: "DRAFT"
      })
    );
  });

  await expectSuccess("Admin reads both DRAFT and PUBLISHED clinical skills videos, updates status/fields, and deletes", async () => {
    await assertSucceeds(adminDb.collection("clinical_skills").get());
    await assertSucceeds(adminDb.collection("clinical_skills").doc("csk_draft_1").get());
    const ref = adminDb.collection("clinical_skills").doc("csk_draft_1");
    await assertSucceeds(ref.update({
      status: "PUBLISHED",
      title: "Updated Hand Hygiene Procedure",
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(ref.update({
      status: "DRAFT",
      updatedAt: serverTimestamp()
    }));
    const tempRef = adminDb.collection("clinical_skills").doc("csk_temp_delete");
    await assertSucceeds(tempRef.set(makeValidClinicalSkill("csk_temp_delete", "admin_superuser")));
    return tempRef.delete();
  });

  await expectSuccess("Active Student and Teacher can read and query PUBLISHED clinical skills videos", async () => {
    await assertSucceeds(studentDb.collection("clinical_skills").doc("csk_pub_1").get());
    await assertSucceeds(teacherDb.collection("clinical_skills").doc("csk_pub_6").get());
    await assertSucceeds(studentDb.collection("clinical_skills").where("status", "==", "PUBLISHED").get());
    return teacherDb.collection("clinical_skills").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student, Teacher, Deactivated User, and Guest cannot read DRAFT clinical skills videos or run unfiltered list queries", async () => {
    await assertFails(studentDb.collection("clinical_skills").doc("csk_draft_1").get());
    await assertFails(teacherDb.collection("clinical_skills").doc("csk_draft_1").get());
    await assertFails(studentDb.collection("clinical_skills").get());
    await assertFails(teacherDb.collection("clinical_skills").get());
    await assertFails(inactiveStudentDb.collection("clinical_skills").doc("csk_pub_1").get());
    await assertFails(unauthDb.collection("clinical_skills").doc("csk_pub_1").get());
    return unauthDb.collection("clinical_skills").where("status", "==", "PUBLISHED").get();
  });

  await expectFailure("Student, Teacher, Deactivated Admin, and Guest cannot create, update, or delete clinical skills videos", async () => {
    await assertFails(studentDb.collection("clinical_skills").doc("csk_stu_bad").set(makeValidClinicalSkill("csk_stu_bad", "student_faizan")));
    await assertFails(teacherDb.collection("clinical_skills").doc("csk_tea_bad").set(makeValidClinicalSkill("csk_tea_bad", "teacher_priyanka")));
    await assertFails(deactivatedAdminDb.collection("clinical_skills").doc("csk_deact_bad").set(makeValidClinicalSkill("csk_deact_bad", "deactivated_admin")));
    await assertFails(unauthDb.collection("clinical_skills").doc("csk_guest_bad").set(makeValidClinicalSkill("csk_guest_bad", "guest")));
    await assertFails(studentDb.collection("clinical_skills").doc("csk_pub_1").update({ title: "Tampered", updatedAt: serverTimestamp() }));
    await assertFails(teacherDb.collection("clinical_skills").doc("csk_pub_1").update({ status: "DRAFT", updatedAt: serverTimestamp() }));
    return teacherDb.collection("clinical_skills").doc("csk_pub_1").delete();
  });

  await expectFailure("Admin cannot write invalid specialty, invalid semesters, non-Drive/non-HTTPS URL, forged createdBy, or mutate createdBy", async () => {
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_spec").set(makeValidClinicalSkill("csk_bad_spec", "admin_superuser", { specialty: "cardiology_unknown" })));
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_sem0").set(makeValidClinicalSkill("csk_bad_sem0", "admin_superuser", { semesters: [0] })));
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_sem9").set(makeValidClinicalSkill("csk_bad_sem9", "admin_superuser", { semesters: [9] })));
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_sem_empty").set(makeValidClinicalSkill("csk_bad_sem_empty", "admin_superuser", { semesters: [] })));
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_url").set(makeValidClinicalSkill("csk_bad_url", "admin_superuser", { sourceUrl: "https://example.com/video.mp4" })));
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_http").set(makeValidClinicalSkill("csk_bad_http", "admin_superuser", { sourceUrl: "http://drive.google.com/file/d/1ClinicalSkillVideoId12345/view" })));
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_source").set(makeValidClinicalSkill("csk_bad_source", "admin_superuser", { sourceType: "FIREBASE_STORAGE" })));
    await assertFails(adminDb.collection("clinical_skills").doc("csk_bad_creator").set(makeValidClinicalSkill("csk_bad_creator", "student_faizan")));
    return adminDb.collection("clinical_skills").doc("csk_draft_1").update({ createdBy: "student_faizan", updatedAt: serverTimestamp() });
  });

  // -------------------------------------------------------------------------
  // SECTION 10B: SOCIAL MEDIA LINKS (/app_config/social_media)
  // -------------------------------------------------------------------------
  console.log("\n--- 10B. Social Media Links (/app_config/social_media) ---");

  const makeValidSocialMediaConfig = (uid, overrides = {}) => ({
    instagramUrl: "https://www.instagram.com/nursinglibrary_test?igsh=abc123",
    instagramEnabled: true,
    whatsappUrl: "https://whatsapp.com/channel/0029VaTestChannel12345",
    whatsappEnabled: true,
    updatedBy: uid,
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Admin, Student, Teacher, and Guest can read /app_config/social_media before document exists without PERMISSION_DENIED", async () => {
    await assertSucceeds(adminDb.collection("app_config").doc("social_media").get());
    await assertSucceeds(studentDb.collection("app_config").doc("social_media").get());
    await assertSucceeds(teacherDb.collection("app_config").doc("social_media").get());
    return unauthDb.collection("app_config").doc("social_media").get();
  });

  await expectSuccess("Admin can create single-channel config, update via set() and update(), disable, and clear links on /app_config/social_media", async () => {
    const ref = adminDb.collection("app_config").doc("social_media");
    // First-time Admin Portal save with only Instagram set and WhatsApp empty/disabled
    await assertSucceeds(ref.set({
      instagramUrl: "https://www.instagram.com/nursinglibrary_test/",
      instagramEnabled: true,
      whatsappUrl: "",
      whatsappEnabled: false,
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    }));
    // Full config update with all 3 channels (including query string)
    await assertSucceeds(ref.set(makeValidSocialMediaConfig("admin_superuser")));
    // Partial update disabling WhatsApp
    await assertSucceeds(ref.update({
      whatsappEnabled: false,
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    }));
    // Clearing/removing WhatsApp link
    return ref.set(makeValidSocialMediaConfig("admin_superuser", {
      whatsappUrl: "",
      whatsappEnabled: false
    }));
  });

  await expectSuccess("Public/Guest, Active Student, Active Teacher, and Admin can read /app_config/social_media after creation", async () => {
    await assertSucceeds(unauthDb.collection("app_config").doc("social_media").get());
    await assertSucceeds(studentDb.collection("app_config").doc("social_media").get());
    await assertSucceeds(teacherDb.collection("app_config").doc("social_media").get());
    return adminDb.collection("app_config").doc("social_media").get();
  });

  await expectFailure("Student, Teacher, Deactivated Admin, and Unauthenticated Guest cannot create, update, list, or delete /app_config/social_media", async () => {
    await assertFails(studentDb.collection("app_config").doc("social_media").set(makeValidSocialMediaConfig("student_faizan")));
    await assertFails(studentDb.collection("app_config").doc("social_media").update({ instagramEnabled: false, updatedBy: "student_faizan", updatedAt: serverTimestamp() }));
    await assertFails(teacherDb.collection("app_config").doc("social_media").set(makeValidSocialMediaConfig("teacher_priyanka")));
    await assertFails(deactivatedAdminDb.collection("app_config").doc("social_media").set(makeValidSocialMediaConfig("deactivated_admin")));
    await assertFails(unauthDb.collection("app_config").doc("social_media").set(makeValidSocialMediaConfig("guest")));
    await assertFails(studentDb.collection("app_config").get());
    await assertFails(unauthDb.collection("app_config").get());
    return adminDb.collection("app_config").doc("social_media").delete();
  });

  await expectFailure("Admin cannot write non-HTTPS URLs, unofficial domains, enabled empty links, forged updatedBy, removed Telegram fields, or extra fields to /app_config/social_media", async () => {
    const ref = adminDb.collection("app_config").doc("social_media");
    await assertFails(ref.set(makeValidSocialMediaConfig("admin_superuser", { instagramUrl: "http://instagram.com/nursinglibrary_test" })));
    await assertFails(ref.set(makeValidSocialMediaConfig("admin_superuser", { instagramUrl: "https://evil-instagram.com/nursinglibrary_test" })));
    await assertFails(ref.set(makeValidSocialMediaConfig("admin_superuser", { whatsappUrl: "https://whatsapp.com/notachannel/12345" })));
    await assertFails(ref.set(makeValidSocialMediaConfig("admin_superuser", { telegramUrl: "https://t.me/nursinglibrary_test", telegramEnabled: true })));
    await assertFails(ref.set(makeValidSocialMediaConfig("admin_superuser", { instagramUrl: "", instagramEnabled: true })));
    await assertFails(ref.set(makeValidSocialMediaConfig("student_faizan")));
    return ref.set({ ...makeValidSocialMediaConfig("admin_superuser"), extraField: "not_allowed" });
  });

  // -------------------------------------------------------------------------
  // SECTION 10C: MAINTENANCE MODE (/app_config/maintenance) & ENFORCEMENT
  // -------------------------------------------------------------------------
  console.log("\n--- 10C. Maintenance Mode (/app_config/maintenance) & Enforcement ---");

  const makeValidMaintenanceConfig = (uid, overrides = {}) => ({
    isEnabled: false,
    title: "Under Maintenance",
    message: "Scheduled server maintenance is in progress. Normal service will resume shortly.",
    expectedCompletionTime: "Today at 6:00 PM IST",
    updatedBy: uid,
    updatedAt: serverTimestamp(),
    ...overrides
  });

  await expectSuccess("Missing /app_config/maintenance defaults OFF: Admin, Student, Teacher, and Guest can read status and existing resource access works", async () => {
    await assertSucceeds(adminDb.collection("app_config").doc("maintenance").get());
    await assertSucceeds(studentDb.collection("app_config").doc("maintenance").get());
    await assertSucceeds(teacherDb.collection("app_config").doc("maintenance").get());
    await assertSucceeds(unauthDb.collection("app_config").doc("maintenance").get());
    await assertSucceeds(studentDb.collection("books").doc("book_anatomy_1").get());
    return teacherDb.collection("clinical_skills").doc("csk_pub_1").get();
  });

  await expectFailure("Student, Teacher, Deactivated Admin, and Guest cannot modify /app_config/maintenance, and no client can delete it", async () => {
    await assertFails(studentDb.collection("app_config").doc("maintenance").set(makeValidMaintenanceConfig("student_faizan", { isEnabled: true })));
    await assertFails(teacherDb.collection("app_config").doc("maintenance").set(makeValidMaintenanceConfig("teacher_priyanka", { isEnabled: true })));
    await assertFails(deactivatedAdminDb.collection("app_config").doc("maintenance").set(makeValidMaintenanceConfig("deactivated_admin", { isEnabled: true })));
    await assertFails(unauthDb.collection("app_config").doc("maintenance").set(makeValidMaintenanceConfig("guest", { isEnabled: true })));
    await assertFails(studentDb.collection("app_config").get());
    await assertFails(unauthDb.collection("app_config").get());
    return adminDb.collection("app_config").doc("maintenance").delete();
  });

  await expectFailure("Admin cannot write invalid maintenance schema (empty title/message, forged updatedBy, extra field)", async () => {
    const ref = adminDb.collection("app_config").doc("maintenance");
    await assertFails(ref.set(makeValidMaintenanceConfig("admin_superuser", { title: "" })));
    await assertFails(ref.set(makeValidMaintenanceConfig("admin_superuser", { message: "" })));
    await assertFails(ref.set(makeValidMaintenanceConfig("student_faizan", { isEnabled: true })));
    return ref.set({ ...makeValidMaintenanceConfig("admin_superuser"), extraField: "invalid" });
  });

  await expectSuccess("Verified active Admin enables Maintenance Mode ON via /app_config/maintenance", async () => {
    return adminDb.collection("app_config").doc("maintenance").set(
      makeValidMaintenanceConfig("admin_superuser", { isEnabled: true })
    );
  });

  await expectFailure("Maintenance ON: Student, Teacher, and Guest are DENIED reads on Books, Categories, Research, Syllabus, PYQ, Clinical Skills, and User Feedback, and DENIED self-updates/feedback creates", async () => {
    // Books & Categories
    await assertFails(studentDb.collection("books").doc("book_anatomy_1").get());
    await assertFails(teacherDb.collection("books").doc("book_anatomy_1").get());
    await assertFails(unauthDb.collection("books").doc("book_anatomy_1").get());
    await assertFails(studentDb.collection("categories").doc("cat_anatomy").get());
    // Research Papers
    await assertFails(studentDb.collection("research_papers").doc("rp_pub_nopdf").get());
    await assertFails(teacherDb.collection("research_papers").where("status", "==", "PUBLISHED").get());
    // Syllabus
    await assertFails(studentDb.collection("syllabus").doc("syl_msc_pub_1").get());
    await assertFails(teacherDb.collection("syllabus").where("status", "==", "PUBLISHED").get());
    // Previous Year Papers
    await assertFails(studentDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").get());
    await assertFails(teacherDb.collection("previous_year_papers").where("status", "==", "PUBLISHED").get());
    // Clinical Skills
    await assertFails(studentDb.collection("clinical_skills").doc("csk_pub_1").get());
    await assertFails(teacherDb.collection("clinical_skills").where("status", "==", "PUBLISHED").get());
    // User Feedback & Profile self-update
    await assertFails(studentDb.collection("user_feedback").where("submittedByUid", "==", "student_faizan").get());
    return studentDb.collection("users").doc("student_faizan").update({ fullName: "Changed During Maintenance" });
  });

  await expectSuccess("Maintenance ON: Status document, necessary auth/profile self-reads, and ALL Verified Admin operations remain accessible", async () => {
    // Users & guests can still read /app_config/maintenance to detect restoration
    await assertSucceeds(studentDb.collection("app_config").doc("maintenance").get());
    await assertSucceeds(teacherDb.collection("app_config").doc("maintenance").get());
    await assertSucceeds(unauthDb.collection("app_config").doc("maintenance").get());
    // Necessary auth/profile self-read preserved
    await assertSucceeds(studentDb.collection("users").doc("student_faizan").get());
    await assertSucceeds(teacherDb.collection("users").doc("teacher_priyanka").get());
    // Verified Active Admin retains full access across all collections & management features
    await assertSucceeds(adminDb.collection("users").doc("admin_superuser").get());
    await assertSucceeds(adminDb.collection("users").get());
    await assertSucceeds(adminDb.collection("books").doc("book_anatomy_1").get());
    await assertSucceeds(adminDb.collection("categories").doc("cat_anatomy").get());
    await assertSucceeds(adminDb.collection("research_papers").doc("rp_pub_nopdf").get());
    await assertSucceeds(adminDb.collection("syllabus").doc("syl_msc_pub_1").get());
    await assertSucceeds(adminDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").get());
    await assertSucceeds(adminDb.collection("clinical_skills").doc("csk_pub_1").get());
    await assertSucceeds(adminDb.collection("app_config").doc("social_media").get());
    return adminDb.collection("app_config").doc("maintenance").get();
  });

  await expectSuccess("Admin turns Maintenance Mode OFF and exact Student/Teacher/Guest permissions are restored", async () => {
    await assertSucceeds(
      adminDb.collection("app_config").doc("maintenance").set(
        makeValidMaintenanceConfig("admin_superuser", { isEnabled: false, expectedCompletionTime: "" })
      )
    );
    await assertSucceeds(studentDb.collection("books").doc("book_anatomy_1").get());
    await assertSucceeds(unauthDb.collection("books").doc("book_anatomy_1").get());
    await assertSucceeds(studentDb.collection("categories").doc("cat_anatomy").get());
    await assertSucceeds(studentDb.collection("research_papers").doc("rp_pub_nopdf").get());
    await assertSucceeds(studentDb.collection("syllabus").doc("syl_msc_pub_1").get());
    await assertSucceeds(studentDb.collection("previous_year_papers").doc("pyq_iust_s8_2025").get());
    await assertSucceeds(studentDb.collection("clinical_skills").doc("csk_pub_1").get());
    await assertSucceeds(teacherDb.collection("clinical_skills").where("status", "==", "PUBLISHED").get());
    await assertSucceeds(studentDb.collection("user_feedback").where("submittedByUid", "==", "student_faizan").get());
    return studentDb.collection("users").doc("student_faizan").update({ fullName: "Faizan Student Restored" });
  });

  console.log("\n--- 12B. Competitive Books (/competitive_books) ---");

  function makeValidCompetitiveBook(id, adminUid, overrides = {}) {
    const ts = serverTimestamp();
    const status = overrides.status || "DRAFT";
    const isPublished = overrides.isPublished !== undefined
      ? overrides.isPublished
      : (status === "PUBLISHED");
    return {
      id,
      title: "Target High Nursing Competitive Guide",
      author: "Muthuvenkatachalam S",
      edition: "6th Edition",
      publisher: "CBS Publishers",
      description: "Comprehensive nursing officer exam preparation book.",
      coverImageUrl: "",
      driveUrl: "https://drive.google.com/file/d/1CompBookSampleId12345/view",
      driveFileId: "1CompBookSampleId12345",
      examCategoryIds: ["aiims_norcet"],
      verificationStatus: "PDF_VERIFIED",
      status,
      isPublished,
      createdBy: adminUid,
      updatedBy: adminUid,
      createdAt: ts,
      updatedAt: ts,
      ...overrides
    };
  }

  await expectSuccess("Admin creates new Competitive Book as DRAFT and reads it", async () => {
    const ref = adminDb.collection("competitive_books").doc("comp_book_draft_1");
    await assertSucceeds(ref.set(makeValidCompetitiveBook("comp_book_draft_1", "admin_superuser", {
      status: "DRAFT",
      isPublished: false
    })));
    const snap = await assertSucceeds(ref.get());
    if (snap.data().status !== "DRAFT" || snap.data().isPublished !== false) {
      throw new Error("Expected DRAFT competitive book");
    }
    return assertSucceeds(adminDb.collection("competitive_books").get());
  });

  await expectSuccess("Admin creates new Competitive Book directly as PUBLISHED (including uppercase HTTPS cover/drive URL)", async () => {
    return adminDb.collection("competitive_books").doc("comp_book_pub_1").set(
      makeValidCompetitiveBook("comp_book_pub_1", "admin_superuser", {
        status: "PUBLISHED",
        isPublished: true,
        coverImageUrl: "HTTPS://example.com/covers/comp_book_1.jpg",
        driveUrl: "HTTPS://drive.google.com/file/d/1CompBookPubId1234567/view"
      })
    );
  });

  await expectSuccess("Admin edits existing Competitive Book while preserving immutable id, createdBy, and createdAt", async () => {
    return adminDb.collection("competitive_books").doc("comp_book_draft_1").update({
      title: "Target High Nursing Competitive Guide (Updated)",
      edition: "7th Edition",
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    });
  });

  await expectSuccess("Student and Teacher can read and query ONLY PUBLISHED Competitive Books", async () => {
    await assertSucceeds(studentDb.collection("competitive_books").doc("comp_book_pub_1").get());
    await assertSucceeds(teacherDb.collection("competitive_books").doc("comp_book_pub_1").get());
    await assertSucceeds(studentDb.collection("competitive_books").where("status", "==", "PUBLISHED").get());
    return assertSucceeds(teacherDb.collection("competitive_books").where("status", "==", "PUBLISHED").get());
  });

  await expectFailure("Student, Teacher, Guest, and Deactivated Admin are DENIED draft and unfiltered reads on /competitive_books", async () => {
    await assertFails(studentDb.collection("competitive_books").doc("comp_book_draft_1").get());
    await assertFails(teacherDb.collection("competitive_books").doc("comp_book_draft_1").get());
    await assertFails(studentDb.collection("competitive_books").get());
    await assertFails(teacherDb.collection("competitive_books").get());
    await assertFails(studentDb.collection("competitive_books").where("status", "==", "DRAFT").get());
    await assertFails(unauthDb.collection("competitive_books").doc("comp_book_pub_1").get());
    return deactivatedAdminDb.collection("competitive_books").doc("comp_book_pub_1").get();
  });

  await expectSuccess("Admin publishes a DRAFT Competitive Book, making it readable to Students and Teachers", async () => {
    await assertSucceeds(adminDb.collection("competitive_books").doc("comp_book_draft_1").update({
      status: "PUBLISHED",
      isPublished: true,
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    }));
    await assertSucceeds(studentDb.collection("competitive_books").doc("comp_book_draft_1").get());
    return assertSucceeds(teacherDb.collection("competitive_books").doc("comp_book_draft_1").get());
  });

  await expectSuccess("Admin unpublishes a PUBLISHED Competitive Book back to DRAFT and hides it from Students and Teachers", async () => {
    await assertSucceeds(adminDb.collection("competitive_books").doc("comp_book_draft_1").update({
      status: "DRAFT",
      isPublished: false,
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    }));
    await assertFails(studentDb.collection("competitive_books").doc("comp_book_draft_1").get());
    return assertFails(teacherDb.collection("competitive_books").doc("comp_book_draft_1").get());
  });

  await expectFailure("Unauthorized users (Student, Teacher, Guest, Deactivated Admin) cannot create, edit, or delete Competitive Books", async () => {
    await assertFails(studentDb.collection("competitive_books").doc("comp_book_hack_1").set(
      makeValidCompetitiveBook("comp_book_hack_1", "student_faizan", { status: "PUBLISHED", isPublished: true })
    ));
    await assertFails(teacherDb.collection("competitive_books").doc("comp_book_hack_2").set(
      makeValidCompetitiveBook("comp_book_hack_2", "teacher_priyanka", { status: "PUBLISHED", isPublished: true })
    ));
    await assertFails(unauthDb.collection("competitive_books").doc("comp_book_hack_3").set(
      makeValidCompetitiveBook("comp_book_hack_3", "guest", { status: "PUBLISHED", isPublished: true })
    ));
    await assertFails(studentDb.collection("competitive_books").doc("comp_book_pub_1").update({
      title: "Tampered",
      updatedBy: "student_faizan",
      updatedAt: serverTimestamp()
    }));
    await assertFails(teacherDb.collection("competitive_books").doc("comp_book_pub_1").delete());
    await assertFails(studentDb.collection("competitive_books").doc("comp_book_pub_1").delete());
    return deactivatedAdminDb.collection("competitive_books").doc("comp_book_pub_1").delete();
  });

  await expectFailure("Admin cannot write mismatched IDs, inconsistent status/isPublished, mutated immutable fields, invalid URLs, or invalid IDs to /competitive_books", async () => {
    // Document ID mismatch with path
    await assertFails(adminDb.collection("competitive_books").doc("comp_book_mismatch_a").set(
      makeValidCompetitiveBook("comp_book_mismatch_b", "admin_superuser")
    ));
    // Invalid doc ID format
    await assertFails(adminDb.collection("competitive_books").doc("ab").set(
      makeValidCompetitiveBook("ab", "admin_superuser")
    ));
    await assertFails(adminDb.collection("competitive_books").doc("bad.id").set(
      makeValidCompetitiveBook("bad.id", "admin_superuser")
    ));
    // status/isPublished mismatch
    await assertFails(adminDb.collection("competitive_books").doc("comp_book_bad_flag").set(
      makeValidCompetitiveBook("comp_book_bad_flag", "admin_superuser", { status: "PUBLISHED", isPublished: false })
    ));
    await assertFails(adminDb.collection("competitive_books").doc("comp_book_draft_1").update({
      status: "DRAFT",
      isPublished: true,
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    }));
    // Mutating immutable id or createdBy on update
    await assertFails(adminDb.collection("competitive_books").doc("comp_book_draft_1").update({
      id: "comp_book_other_id",
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    }));
    await assertFails(adminDb.collection("competitive_books").doc("comp_book_draft_1").update({
      createdBy: "admin_registry_only",
      updatedBy: "admin_superuser",
      updatedAt: serverTimestamp()
    }));
    // Non-HTTPS driveUrl & empty examCategoryIds
    await assertFails(adminDb.collection("competitive_books").doc("comp_book_http").set(
      makeValidCompetitiveBook("comp_book_http", "admin_superuser", { driveUrl: "http://example.com/book.pdf" })
    ));
    await assertFails(adminDb.collection("competitive_books").doc("comp_book_nocat").set(
      makeValidCompetitiveBook("comp_book_nocat", "admin_superuser", { examCategoryIds: [] })
    ));
    // Invalid ID on delete
    return adminDb.collection("competitive_books").doc("bad.id").delete();
  });

  await expectSuccess("Admin deletes Competitive Books cleanly", async () => {
    await assertSucceeds(adminDb.collection("competitive_books").doc("comp_book_draft_1").delete());
    return assertSucceeds(adminDb.collection("competitive_books").doc("comp_book_pub_1").delete());
  });

  // Default deny on unmapped collections
  await expectFailure("Default deny rejects reads and writes on unmapped collections for Admin, Student, and Unauthenticated visitor", async () => {
    await assertFails(adminDb.collection("unmapped_collection").doc("doc_1").get());
    await assertFails(adminDb.collection("unmapped_collection").doc("doc_1").set({ test: true }));
    await assertFails(studentDb.collection("unmapped_collection").doc("doc_1").get());
    return unauthDb.collection("unmapped_collection").doc("doc_1").get();
  });

  // Cleanup
  await testEnv.cleanup();

  console.log("\n=======================================================");
  console.log(`EMULATOR RULES TEST RESULTS: ${passed} PASSED, ${failed} FAILED (TOTAL: ${passed + failed})`);
  console.log("=======================================================\n");

  if (failed > 0) {
    process.exit(1);
  }
}

runTestSuite().catch((err) => {
  console.error("FATAL SUITE ERROR:", err);
  process.exit(1);
});
