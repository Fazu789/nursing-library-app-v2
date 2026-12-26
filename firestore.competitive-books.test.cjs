const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const [EMULATOR_HOST, EMULATOR_PORT_STR] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const EMULATOR_PORT = parseInt(EMULATOR_PORT_STR, 10);

const ADMIN_UID = "admin_comp_active";
const INACTIVE_ADMIN_UID = "admin_comp_inactive";
const STUDENT_UID = "student_comp_active";
const TEACHER_UID = "teacher_comp_active";
const DEACTIVATED_STUDENT_UID = "student_comp_deactivated";

let testEnv;

function pastDate(offsetMs = 5000) {
  return new Date(Date.now() - offsetMs);
}

function futureDate(offsetMs = 60000) {
  return new Date(Date.now() + offsetMs);
}

function makeCompetitiveBookPayload(bookId, adminUid, overrides = {}) {
  const now = pastDate(2000);
  const status = overrides.status || "PUBLISHED";
  const isPublished =
    typeof overrides.isPublished === "boolean"
      ? overrides.isPublished
      : status === "PUBLISHED";
  return {
    id: bookId,
    title: "Target High Nursing Competitive Guide",
    author: "Muthuvenkatachalam S",
    edition: "7th Edition",
    publisher: "CBS Publishers",
    description: "Comprehensive nursing competitive exam preparation guide.",
    coverImageUrl: "https://drive.google.com/uc?export=view&id=1CoverImageId123456",
    driveUrl: "https://drive.google.com/file/d/1CompetitivePdfId123456/view?usp=sharing",
    driveFileId: "1CompetitivePdfId123456",
    examCategoryIds: ["aiims_norcet", "nclex_rn"],
    verificationStatus: "PDF_VERIFIED",
    status,
    isPublished,
    createdBy: adminUid,
    updatedBy: adminUid,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function makeExamCategoryPayload(categoryId, adminUid, overrides = {}) {
  const now = pastDate(2000);
  return {
    id: categoryId,
    name: "JIPMER Nursing Officer",
    shortLabel: "JIPMER",
    description: "JIPMER Nursing Officer examination prep",
    sortOrder: 50,
    isDefault: false,
    isActive: true,
    createdBy: adminUid,
    updatedBy: adminUid,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

async function seedUsersAndBaselineDocs() {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(ADMIN_UID).set({
      id: ADMIN_UID,
      email: "admin@nursinglibrary.org",
      fullName: "Verified Admin",
      role: "ADMIN",
      isActive: true,
    });
    await db.collection("users").doc(INACTIVE_ADMIN_UID).set({
      id: INACTIVE_ADMIN_UID,
      email: "inactive.admin@nursinglibrary.org",
      fullName: "Inactive Admin",
      role: "ADMIN",
      isActive: false,
    });
    await db.collection("users").doc(STUDENT_UID).set({
      id: STUDENT_UID,
      email: "student@nursinglibrary.org",
      fullName: "Active Student",
      role: "STUDENT",
      isActive: true,
    });
    await db.collection("users").doc(TEACHER_UID).set({
      id: TEACHER_UID,
      email: "teacher@nursinglibrary.org",
      fullName: "Active Teacher",
      role: "TEACHER",
      isActive: true,
    });
    await db.collection("users").doc(DEACTIVATED_STUDENT_UID).set({
      id: DEACTIVATED_STUDENT_UID,
      email: "deactivated@nursinglibrary.org",
      fullName: "Deactivated Student",
      role: "STUDENT",
      isActive: false,
    });

    await db
      .collection("competitive_books")
      .doc("comp_book_pub_1")
      .set(makeCompetitiveBookPayload("comp_book_pub_1", ADMIN_UID, { status: "PUBLISHED" }));

    await db
      .collection("competitive_books")
      .doc("comp_book_draft_1")
      .set(makeCompetitiveBookPayload("comp_book_draft_1", ADMIN_UID, { status: "DRAFT" }));

    await db
      .collection("competitive_exam_categories")
      .doc("aiims_norcet")
      .set(
        makeExamCategoryPayload("aiims_norcet", ADMIN_UID, {
          name: "AIIMS NORCET",
          shortLabel: "NORCET",
          isDefault: true,
          sortOrder: 1,
        })
      );

    await db
      .collection("competitive_exam_categories")
      .doc("jipmer_custom")
      .set(makeExamCategoryPayload("jipmer_custom", ADMIN_UID, { isDefault: false }));
  });
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: EMULATOR_HOST,
      port: EMULATOR_PORT,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
    await seedUsersAndBaselineDocs();
  }
});

test("Students and Teachers can query and read PUBLISHED competitive books (exact Kotlin query)", async () => {
  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  const teacherDb = testEnv.authenticatedContext(TEACHER_UID).firestore();

  await assertSucceeds(
    studentDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
  await assertSucceeds(
    teacherDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
  await assertSucceeds(studentDb.collection("competitive_books").doc("comp_book_pub_1").get());
  await assertSucceeds(teacherDb.collection("competitive_books").doc("comp_book_pub_1").get());
});

test("Students and Teachers can query PUBLISHED competitive books even when collection is empty", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("competitive_books").doc("comp_book_pub_1").delete();
    await db.collection("competitive_books").doc("comp_book_draft_1").delete();
  });

  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  await assertSucceeds(
    studentDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
});

test("Students and Teachers are DENIED reading DRAFT books, DRAFT queries, and unfiltered queries", async () => {
  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  const teacherDb = testEnv.authenticatedContext(TEACHER_UID).firestore();

  await assertFails(studentDb.collection("competitive_books").doc("comp_book_draft_1").get());
  await assertFails(teacherDb.collection("competitive_books").doc("comp_book_draft_1").get());
  await assertFails(studentDb.collection("competitive_books").get());
  await assertFails(teacherDb.collection("competitive_books").get());
  await assertFails(
    studentDb.collection("competitive_books").where("status", "==", "DRAFT").get()
  );
});

test("Unauthenticated visitors and deactivated accounts are DENIED reading competitive books", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const deactivatedDb = testEnv.authenticatedContext(DEACTIVATED_STUDENT_UID).firestore();
  const inactiveAdminDb = testEnv.authenticatedContext(INACTIVE_ADMIN_UID).firestore();

  await assertFails(
    unauthDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
  await assertFails(unauthDb.collection("competitive_books").doc("comp_book_pub_1").get());

  await assertFails(
    deactivatedDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
  await assertFails(deactivatedDb.collection("competitive_books").doc("comp_book_pub_1").get());

  await assertFails(inactiveAdminDb.collection("competitive_books").get());
  await assertFails(
    inactiveAdminDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
});

test("Unauthorized users (Student, Teacher, Unauthenticated, Inactive Admin) are DENIED all writes", async () => {
  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  const teacherDb = testEnv.authenticatedContext(TEACHER_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const inactiveAdminDb = testEnv.authenticatedContext(INACTIVE_ADMIN_UID).firestore();

  for (const [uid, db] of [
    [STUDENT_UID, studentDb],
    [TEACHER_UID, teacherDb],
    ["anon", unauthDb],
    [INACTIVE_ADMIN_UID, inactiveAdminDb],
  ]) {
    await assertFails(
      db
        .collection("competitive_books")
        .doc("comp_book_unauth")
        .set(makeCompetitiveBookPayload("comp_book_unauth", uid))
    );
    await assertFails(
      db.collection("competitive_books").doc("comp_book_pub_1").update({
        title: "Tampered Title",
        updatedBy: uid,
        updatedAt: pastDate(1000),
      })
    );
    await assertFails(db.collection("competitive_books").doc("comp_book_pub_1").delete());
  }
});

test("Verified active Admin can read all books, create DRAFT/PUBLISHED, publish via partial update, edit, and delete", async () => {
  const adminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();

  // Admin unfiltered list & draft read
  await assertSucceeds(adminDb.collection("competitive_books").get());
  await assertSucceeds(adminDb.collection("competitive_books").doc("comp_book_draft_1").get());

  // Create valid DRAFT (direct HTTPS PDF URL with empty driveFileId & empty coverImageUrl)
  await assertSucceeds(
    adminDb.collection("competitive_books").doc("comp_book_new_1").set(
      makeCompetitiveBookPayload("comp_book_new_1", ADMIN_UID, {
        status: "DRAFT",
        isPublished: false,
        coverImageUrl: "",
        driveUrl: "https://example.org/pdfs/norcet-guide.pdf",
        driveFileId: "",
      })
    )
  );

  // Publish via exact partial update from NursingRepository.setCompetitiveBookStatusSuspend
  await assertSucceeds(
    adminDb.collection("competitive_books").doc("comp_book_new_1").update({
      status: "PUBLISHED",
      isPublished: true,
      updatedBy: ADMIN_UID,
      updatedAt: pastDate(500),
    })
  );

  // Student can now read the newly published book
  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  await assertSucceeds(studentDb.collection("competitive_books").doc("comp_book_new_1").get());

  // Admin unpublishes via partial update
  await assertSucceeds(
    adminDb.collection("competitive_books").doc("comp_book_new_1").update({
      status: "DRAFT",
      isPublished: false,
      updatedBy: ADMIN_UID,
      updatedAt: pastDate(200),
    })
  );

  // Student can no longer read unpublished book
  await assertFails(studentDb.collection("competitive_books").doc("comp_book_new_1").get());

  // Admin deletes book
  await assertSucceeds(adminDb.collection("competitive_books").doc("comp_book_new_1").delete());
});

test("Admin schema validation rejects inconsistent status/isPublished, invalid fields, forged UIDs, future timestamps, and immutable field tampering", async () => {
  const adminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();

  // Inconsistent status vs isPublished
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_1").set(
      makeCompetitiveBookPayload("bad_1", ADMIN_UID, {
        status: "PUBLISHED",
        isPublished: false,
      })
    )
  );
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_2").set(
      makeCompetitiveBookPayload("bad_2", ADMIN_UID, {
        status: "DRAFT",
        isPublished: true,
      })
    )
  );

  // Missing required title / empty examCategoryIds / non-HTTPS driveUrl / extra field
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_3").set(
      makeCompetitiveBookPayload("bad_3", ADMIN_UID, { title: "Hi" })
    )
  );
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_4").set(
      makeCompetitiveBookPayload("bad_4", ADMIN_UID, { examCategoryIds: [] })
    )
  );
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_5").set(
      makeCompetitiveBookPayload("bad_5", ADMIN_UID, {
        driveUrl: "http://insecure.example.com/file.pdf",
      })
    )
  );
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_6").set({
      ...makeCompetitiveBookPayload("bad_6", ADMIN_UID),
      unexpectedField: "blocked",
    })
  );

  // Forged createdBy / future timestamp
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_7").set(
      makeCompetitiveBookPayload("bad_7", ADMIN_UID, { createdBy: STUDENT_UID })
    )
  );
  await assertFails(
    adminDb.collection("competitive_books").doc("bad_8").set(
      makeCompetitiveBookPayload("bad_8", ADMIN_UID, { updatedAt: futureDate() })
    )
  );

  // Immutable createdAt / createdBy mutation on update
  await assertFails(
    adminDb.collection("competitive_books").doc("comp_book_pub_1").update({
      createdAt: pastDate(100),
      updatedBy: ADMIN_UID,
      updatedAt: pastDate(100),
    })
  );
  await assertFails(
    adminDb.collection("competitive_books").doc("comp_book_pub_1").update({
      createdBy: TEACHER_UID,
      updatedBy: ADMIN_UID,
      updatedAt: pastDate(100),
    })
  );
});

test("/competitive_exam_categories: active users read, only active Admin manages, default categories cannot be deleted", async () => {
  const adminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  const teacherDb = testEnv.authenticatedContext(TEACHER_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const deactivatedDb = testEnv.authenticatedContext(DEACTIVATED_STUDENT_UID).firestore();

  // Authorized reads
  await assertSucceeds(studentDb.collection("competitive_exam_categories").get());
  await assertSucceeds(teacherDb.collection("competitive_exam_categories").get());
  await assertSucceeds(adminDb.collection("competitive_exam_categories").get());

  // Denied reads
  await assertFails(unauthDb.collection("competitive_exam_categories").get());
  await assertFails(deactivatedDb.collection("competitive_exam_categories").get());

  // Denied non-admin writes
  await assertFails(
    studentDb
      .collection("competitive_exam_categories")
      .doc("hacked_cat")
      .set(makeExamCategoryPayload("hacked_cat", STUDENT_UID))
  );

  // Admin creates, updates with merge (preserving createdAt), deletes custom category
  await assertSucceeds(
    adminDb
      .collection("competitive_exam_categories")
      .doc("pgimer_exam")
      .set(makeExamCategoryPayload("pgimer_exam", ADMIN_UID, { name: "PGIMER Nursing" }))
  );
  await assertSucceeds(
    adminDb
      .collection("competitive_exam_categories")
      .doc("pgimer_exam")
      .set(
        {
          id: "pgimer_exam",
          name: "PGIMER Chandigarh Nursing",
          shortLabel: "PGIMER",
          description: "Updated description",
          sortOrder: 51,
          isDefault: false,
          isActive: true,
          createdBy: ADMIN_UID,
          updatedBy: ADMIN_UID,
          updatedAt: pastDate(200),
        },
        { merge: true }
      )
  );
  await assertSucceeds(
    adminDb.collection("competitive_exam_categories").doc("pgimer_exam").delete()
  );

  // Default exam category cannot be deleted
  await assertFails(
    adminDb.collection("competitive_exam_categories").doc("aiims_norcet").delete()
  );
});

test("Maintenance Mode blocks Student/Teacher reads on Competitive Books & Categories while preserving Admin access", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("app_config").doc("maintenance").set({
      isEnabled: true,
      title: "Scheduled Maintenance",
      message: "Updating library servers.",
      expectedCompletionTime: "",
      updatedBy: ADMIN_UID,
      updatedAt: pastDate(1000),
    });
  });

  const adminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  const teacherDb = testEnv.authenticatedContext(TEACHER_UID).firestore();

  await assertFails(
    studentDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
  await assertFails(
    teacherDb.collection("competitive_books").where("status", "==", "PUBLISHED").get()
  );
  await assertFails(studentDb.collection("competitive_exam_categories").get());

  await assertSucceeds(adminDb.collection("competitive_books").get());
  await assertSucceeds(adminDb.collection("competitive_exam_categories").get());
});

test("Default-deny catch-all remains enforced for unmapped collections", async () => {
  const adminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const studentDb = testEnv.authenticatedContext(STUDENT_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  await assertFails(adminDb.collection("unmapped_secret").doc("x").get());
  await assertFails(adminDb.collection("unmapped_secret").doc("x").set({ ok: true }));
  await assertFails(studentDb.collection("unmapped_secret").doc("x").get());
  await assertFails(unauthDb.collection("unmapped_secret").doc("x").get());
});
