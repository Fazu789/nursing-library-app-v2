/**
 * Firestore Emulator Security Rules Tests for Per-User Notification Soft-Delete & Clear All
 *
 * Verifies `/users/{userId}/notifications/{notificationId}` rules against the local Cloud
 * Firestore Emulator (127.0.0.1:8085), matching exact Kotlin payloads & queries from
 * PushNotificationRepository.kt.
 *
 * Run with:
 *   FIRESTORE_EMULATOR_HOST="127.0.0.1:8085" node --test firestore.notification-inbox-hide.test.cjs
 */

const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const [EMULATOR_HOST, EMULATOR_PORT_STR] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const EMULATOR_PORT = parseInt(EMULATOR_PORT_STR, 10);

const pastDate = (msAgo = 2000) => new Date(Date.now() - msAgo);
const futureDate = (msAhead = 60_000) => new Date(Date.now() + msAhead);

let testEnv;
let studentADb;
let studentBDb;
let teacherDb;
let adminDb;
let deactivatedStudentDb;
let unauthDb;

/**
 * Mirrors a genuine Cloudflare V3 Worker inbox notification document
 * (note: legacy/Worker docs do NOT contain `isHidden` or `hiddenAt`).
 */
function makeLegacyWorkerNotificationDoc(campaignId, overrides = {}) {
  return {
    id: campaignId,
    campaignId,
    title: "New Semester 4 Book: Medical-Surgical Nursing",
    body: "Brunner & Suddarth reference is now available in Nursing Library.",
    category: "NEW_BOOK",
    contentId: "book_med_surg_1",
    contentTitle: "Medical-Surgical Nursing",
    universityId: "univ_aiims",
    targetSemesters: [4],
    isRead: false,
    readAt: null,
    pushDispatchStatus: "ACCEPTED",
    sentTokenIds: ["tok_hash_abc12345", "tok_hash_def67890"],
    lastPushAttemptAt: pastDate(15_000),
    createdAt: pastDate(30_000),
    ...overrides
  };
}

async function seedFixtureData() {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();

    await db.collection("users").doc("student_a").set({
      id: "student_a",
      email: "student.a@nursinglibrary.org",
      fullName: "Ananya Sharma",
      role: "STUDENT",
      isActive: true
    });

    await db.collection("users").doc("student_b").set({
      id: "student_b",
      email: "student.b@nursinglibrary.org",
      fullName: "Vikram Patel",
      role: "STUDENT",
      isActive: true
    });

    await db.collection("users").doc("teacher_1").set({
      id: "teacher_1",
      email: "teacher@nursinglibrary.org",
      fullName: "Prof. Sunita Menon",
      role: "TEACHER",
      isActive: true
    });

    await db.collection("users").doc("admin_1").set({
      id: "admin_1",
      email: "admin@nursinglibrary.org",
      fullName: "Super Admin",
      role: "ADMIN",
      isActive: true
    });

    await db.collection("users").doc("deactivated_student").set({
      id: "deactivated_student",
      email: "inactive@nursinglibrary.org",
      fullName: "Inactive Account",
      role: "STUDENT",
      isActive: false
    });

    // Student A: legacy unread doc (no isHidden/hiddenAt), legacy read doc (no isHidden/hiddenAt),
    // and an already-hidden doc
    const studentACol = db.collection("users").doc("student_a").collection("notifications");
    await studentACol.doc("camp_unread_1").set(
      makeLegacyWorkerNotificationDoc("camp_unread_1", {
        isRead: false,
        readAt: null,
        createdAt: pastDate(20_000)
      })
    );
    await studentACol.doc("camp_read_2").set(
      makeLegacyWorkerNotificationDoc("camp_read_2", {
        title: "Syllabus Updated",
        category: "NEW_SYLLABUS",
        isRead: true,
        readAt: pastDate(10_000),
        createdAt: pastDate(25_000)
      })
    );
    await studentACol.doc("camp_already_hidden_3").set(
      makeLegacyWorkerNotificationDoc("camp_already_hidden_3", {
        title: "Old Hidden Notice",
        category: "ANNOUNCEMENT",
        isRead: true,
        readAt: pastDate(40_000),
        isHidden: true,
        hiddenAt: pastDate(35_000),
        createdAt: pastDate(50_000)
      })
    );

    // Student B: unread legacy doc
    await db
      .collection("users")
      .doc("student_b")
      .collection("notifications")
      .doc("camp_unread_1")
      .set(makeLegacyWorkerNotificationDoc("camp_unread_1"));

    // Teacher & Admin personal notifications
    await db
      .collection("users")
      .doc("teacher_1")
      .collection("notifications")
      .doc("camp_teacher_1")
      .set(makeLegacyWorkerNotificationDoc("camp_teacher_1"));

    await db
      .collection("users")
      .doc("admin_1")
      .collection("notifications")
      .doc("camp_admin_personal_1")
      .set(makeLegacyWorkerNotificationDoc("camp_admin_personal_1"));

    // Deactivated student doc
    await db
      .collection("users")
      .doc("deactivated_student")
      .collection("notifications")
      .doc("camp_deactivated_1")
      .set(makeLegacyWorkerNotificationDoc("camp_deactivated_1"));
  });
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      host: EMULATOR_HOST,
      port: EMULATOR_PORT,
      rules
    }
  });

  studentADb = testEnv.authenticatedContext("student_a").firestore();
  studentBDb = testEnv.authenticatedContext("student_b").firestore();
  teacherDb = testEnv.authenticatedContext("teacher_1").firestore();
  adminDb = testEnv.authenticatedContext("admin_1").firestore();
  deactivatedStudentDb = testEnv.authenticatedContext("deactivated_student").firestore();
  unauthDb = testEnv.unauthenticatedContext().firestore();
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  await testEnv.clearFirestore();
  await seedFixtureData();
});

test("Single Delete: authenticated owner can soft-delete legacy unread and already-read docs without isHidden/hiddenAt", async () => {
  const col = studentADb.collection("users").doc("student_a").collection("notifications");

  // 1. Legacy UNREAD doc (matches PushNotificationRepository.buildSoftDeletePayload(alreadyRead = false))
  await assertSucceeds(
    col.doc("camp_unread_1").update({
      isHidden: true,
      hiddenAt: pastDate(1000),
      isRead: true,
      readAt: pastDate(1000)
    })
  );

  const unreadAfter = (await col.doc("camp_unread_1").get()).data();
  assert.equal(unreadAfter.isHidden, true);
  assert.equal(unreadAfter.isRead, true);
  assert.equal(unreadAfter.campaignId, "camp_unread_1");
  assert.equal(unreadAfter.pushDispatchStatus, "ACCEPTED");
  assert.deepEqual(unreadAfter.sentTokenIds, ["tok_hash_abc12345", "tok_hash_def67890"]);

  // 2. Legacy ALREADY-READ doc (matches buildSoftDeletePayload(alreadyRead = true))
  await assertSucceeds(
    col.doc("camp_read_2").update({
      isHidden: true,
      hiddenAt: pastDate(1000)
    })
  );

  // 3. Stale-client race case: doc already has isRead == true on server, client sends 4-field payload
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc("student_a")
      .collection("notifications")
      .doc("camp_read_stale_race")
      .set(
        makeLegacyWorkerNotificationDoc("camp_read_stale_race", {
          isRead: true,
          readAt: pastDate(12_000)
        })
      );
  });
  await assertSucceeds(
    col.doc("camp_read_stale_race").update({
      isHidden: true,
      hiddenAt: pastDate(1000),
      isRead: true,
      readAt: pastDate(1000)
    })
  );
});

test("Clear All: exact Kotlin pagination query + WriteBatch hides all legacy docs and updates unread count for student, teacher, and admin", async () => {
  const studentCol = studentADb.collection("users").doc("student_a").collection("notifications");

  // Exact Clear All query from PushNotificationRepository.clearAllNotificationsSuspend
  const pageSnap = await assertSucceeds(studentCol.orderBy("__name__").limit(400).get());
  const visibleDocs = pageSnap.docs.filter((d) => d.data().isHidden !== true);
  assert.equal(visibleDocs.length, 2);

  const batch = studentADb.batch();
  for (const docSnap of visibleDocs) {
    const alreadyRead = docSnap.data().isRead === true;
    const payload = alreadyRead
      ? { isHidden: true, hiddenAt: pastDate(1000) }
      : { isHidden: true, hiddenAt: pastDate(1000), isRead: true, readAt: pastDate(1000) };
    batch.update(docSnap.ref, payload);
  }
  await assertSucceeds(batch.commit());

  // Exact inbox listener query from PushNotificationRepository.attachUserInboxListener
  const listenerSnap = await assertSucceeds(
    studentCol.orderBy("createdAt", "desc").limit(200).get()
  );
  const visibleAfter = listenerSnap.docs.filter((d) => d.data().isHidden !== true);
  const unreadAfter = visibleAfter.filter((d) => d.data().isRead !== true);
  assert.equal(visibleAfter.length, 0);
  assert.equal(unreadAfter.length, 0);

  // Teacher and Admin can hide/clear their own personal inbox notifications too
  await assertSucceeds(
    teacherDb
      .collection("users")
      .doc("teacher_1")
      .collection("notifications")
      .doc("camp_teacher_1")
      .update({
        isHidden: true,
        hiddenAt: pastDate(1000),
        isRead: true,
        readAt: pastDate(1000)
      })
  );

  await assertSucceeds(
    adminDb
      .collection("users")
      .doc("admin_1")
      .collection("notifications")
      .doc("camp_admin_personal_1")
      .update({
        isHidden: true,
        hiddenAt: pastDate(1000),
        isRead: true,
        readAt: pastDate(1000)
      })
  );
});

test("Existing Mark Read flow remains intact and cannot mark unread", async () => {
  const ref = studentADb
    .collection("users")
    .doc("student_a")
    .collection("notifications")
    .doc("camp_unread_1");

  await assertSucceeds(
    ref.update({
      isRead: true,
      readAt: pastDate(1000)
    })
  );

  await assertFails(
    ref.update({
      isRead: false,
      readAt: pastDate(500)
    })
  );
});

test("Protected server/delivery metadata cannot be altered during hide or read updates", async () => {
  const ref = studentADb
    .collection("users")
    .doc("student_a")
    .collection("notifications")
    .doc("camp_unread_1");

  const validHide = {
    isHidden: true,
    hiddenAt: pastDate(1000),
    isRead: true,
    readAt: pastDate(1000)
  };

  const tamperedPayloads = [
    { ...validHide, campaignId: "spoofed_campaign" },
    { ...validHide, pushDispatchStatus: "PENDING" },
    { ...validHide, sentTokenIds: [] },
    { ...validHide, lastPushAttemptAt: pastDate(500) },
    { ...validHide, title: "Tampered Title" },
    { ...validHide, body: "Tampered Body" },
    { ...validHide, category: "ANNOUNCEMENT" },
    { ...validHide, contentId: "other_book" },
    { ...validHide, contentTitle: "Other Book" },
    { ...validHide, universityId: "other_univ" },
    { ...validHide, targetSemesters: [1, 2, 3] },
    { ...validHide, createdAt: pastDate(500) },
    { ...validHide, recipientUid: "student_b" },
    { ...validHide, extraUntrustedField: "injected" }
  ];

  for (const payload of tamperedPayloads) {
    await assertFails(ref.update(payload));
  }
});

test("Invalid hide mutations, unhiding, future timestamps, create, and physical delete are strictly DENIED", async () => {
  const col = studentADb.collection("users").doc("student_a").collection("notifications");
  const unreadRef = col.doc("camp_unread_1");
  const hiddenRef = col.doc("camp_already_hidden_3");

  // Physical delete forbidden (protects Cloudflare Worker deduplication)
  await assertFails(unreadRef.delete());

  // Forged client create forbidden
  await assertFails(
    col.doc("forged_doc").set(makeLegacyWorkerNotificationDoc("forged_doc"))
  );

  // Unhiding forbidden
  await assertFails(
    hiddenRef.update({
      isHidden: false,
      hiddenAt: pastDate(1000)
    })
  );

  // Setting isHidden without hiddenAt forbidden
  await assertFails(unreadRef.update({ isHidden: true }));

  // Setting hiddenAt without isHidden forbidden on legacy doc
  await assertFails(unreadRef.update({ hiddenAt: pastDate(1000) }));

  // Setting isRead = false while hiding forbidden
  await assertFails(
    unreadRef.update({
      isHidden: true,
      hiddenAt: pastDate(1000),
      isRead: false,
      readAt: pastDate(1000)
    })
  );

  // Setting isRead = true without valid readAt timestamp while hiding forbidden
  await assertFails(
    unreadRef.update({
      isHidden: true,
      hiddenAt: pastDate(1000),
      isRead: true
    })
  );

  // Future timestamps forbidden
  await assertFails(
    unreadRef.update({
      isHidden: true,
      hiddenAt: futureDate(60_000)
    })
  );
  await assertFails(
    unreadRef.update({
      isHidden: true,
      hiddenAt: pastDate(1000),
      isRead: true,
      readAt: futureDate(60_000)
    })
  );

  // Invalid types forbidden
  await assertFails(unreadRef.update({ isHidden: "true", hiddenAt: pastDate(1000) }));
  await assertFails(unreadRef.update({ isHidden: true, hiddenAt: "2026-12-06T00:00:00Z" }));
  await assertFails(unreadRef.update({ isHidden: true, hiddenAt: null }));
});

test("Ownership, deactivated account, and unauthenticated boundaries are strictly enforced", async () => {
  const validHide = {
    isHidden: true,
    hiddenAt: pastDate(1000),
    isRead: true,
    readAt: pastDate(1000)
  };

  // Student A cannot read or hide Student B's notification
  const studentBRefFromA = studentADb
    .collection("users")
    .doc("student_b")
    .collection("notifications")
    .doc("camp_unread_1");
  await assertFails(studentBRefFromA.get());
  await assertFails(studentBRefFromA.update(validHide));

  // Teacher cannot hide Student A's notification
  await assertFails(
    teacherDb
      .collection("users")
      .doc("student_a")
      .collection("notifications")
      .doc("camp_unread_1")
      .update(validHide)
  );

  // Even active Admin cannot read or hide another user's personal inbox notification
  const studentARefFromAdmin = adminDb
    .collection("users")
    .doc("student_a")
    .collection("notifications")
    .doc("camp_unread_1");
  await assertFails(studentARefFromAdmin.get());
  await assertFails(studentARefFromAdmin.update(validHide));

  // Deactivated user cannot read or hide even their own notification
  const deactivatedRef = deactivatedStudentDb
    .collection("users")
    .doc("deactivated_student")
    .collection("notifications")
    .doc("camp_deactivated_1");
  await assertFails(deactivatedRef.get());
  await assertFails(deactivatedRef.update(validHide));

  // Unauthenticated client cannot read or hide
  const unauthRef = unauthDb
    .collection("users")
    .doc("student_a")
    .collection("notifications")
    .doc("camp_unread_1");
  await assertFails(unauthRef.get());
  await assertFails(unauthRef.update(validHide));
});

test("Cloudflare Worker deduplication and recovery patches preserve user's hidden state", async () => {
  const ref = studentADb
    .collection("users")
    .doc("student_a")
    .collection("notifications")
    .doc("camp_unread_1");

  // Student hides notification
  await assertSucceeds(
    ref.update({
      isHidden: true,
      hiddenAt: pastDate(1000),
      isRead: true,
      readAt: pastDate(1000)
    })
  );

  // Simulate Cloudflare Worker V3 recovery reading doc & patching only push dispatch fields
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const serverRef = ctx
      .firestore()
      .collection("users")
      .doc("student_a")
      .collection("notifications")
      .doc("camp_unread_1");
    const beforePatch = (await serverRef.get()).data();
    assert.equal(beforePatch.pushDispatchStatus, "ACCEPTED");
    assert.deepEqual(beforePatch.sentTokenIds, ["tok_hash_abc12345", "tok_hash_def67890"]);

    await serverRef.update({
      pushDispatchStatus: "ACCEPTED",
      sentTokenIds: ["tok_hash_abc12345", "tok_hash_def67890"],
      lastPushAttemptAt: pastDate(500)
    });
  });

  // Hidden state remains intact after Worker patch
  const afterPatch = (await ref.get()).data();
  assert.equal(afterPatch.isHidden, true);
  assert.equal(afterPatch.isRead, true);
});
