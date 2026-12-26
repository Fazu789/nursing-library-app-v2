/**
 * Targeted Firestore Emulator Rules Tests for Notification Campaign Retries
 *
 * Tests /notification_campaigns/{campaignId} and isValidNotificationCampaignRetryUpdate()
 * against the local Cloud Firestore Emulator (127.0.0.1:8085).
 *
 * Run with:
 *   FIRESTORE_EMULATOR_HOST="127.0.0.1:8085" node --test firestore.notification-retry.test.cjs
 */

const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds
} = require("@firebase/rules-unit-testing");
const fbCompat = require(
  require.resolve("firebase/compat/app", {
    paths: [require.resolve("@firebase/rules-unit-testing")]
  })
);
require(
  require.resolve("firebase/compat/firestore", {
    paths: [require.resolve("@firebase/rules-unit-testing")]
  })
);
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const [EMULATOR_HOST, EMULATOR_PORT_STR] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const EMULATOR_PORT = parseInt(EMULATOR_PORT_STR, 10);

const serverTimestamp = () => fbCompat.firestore.FieldValue.serverTimestamp();
const makePastTimestamp = (msAgo) =>
  fbCompat.firestore.Timestamp.fromMillis(Date.now() - msAgo);

let testEnv;
let adminDb;
let registryAdminDb;
let studentDb;
let teacherDb;
let deactivatedAdminDb;
let demotedClaimAdminDb;
let unauthDb;

function makeCampaignDoc(campaignId, createdByUid, overrides = {}) {
  return {
    id: campaignId,
    eventKey: campaignId,
    title: "New Semester 3 Pharmacology Book Published",
    body: "Applied Pharmacology for B.Sc. Nursing Semester 3 is now live.",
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
  };
}

async function seedUsersAndCampaigns() {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();

    await db.collection("users").doc("admin_superuser").set({
      id: "admin_superuser",
      email: "admin@nursinglibrary.org",
      fullName: "Super Admin",
      role: "ADMIN",
      isActive: true
    });

    await db.collection("users").doc("admin_registry_only").set({
      id: "admin_registry_only",
      email: "registry.admin@nursinglibrary.org",
      fullName: "Registry Admin",
      role: "Administrator",
      isActive: true
    });

    await db.collection("users").doc("student_faizan").set({
      id: "student_faizan",
      email: "faizan@nursinglibrary.org",
      fullName: "Faizan Student",
      role: "STUDENT",
      isActive: true
    });

    await db.collection("users").doc("teacher_priyanka").set({
      id: "teacher_priyanka",
      email: "priyanka@nursinglibrary.org",
      fullName: "Priyanka Teacher",
      role: "TEACHER",
      isActive: true
    });

    await db.collection("users").doc("deactivated_admin").set({
      id: "deactivated_admin",
      email: "former.admin@nursinglibrary.org",
      fullName: "Former Admin",
      role: "ADMIN",
      isActive: false
    });

    await db.collection("admins").doc("demoted_claim_admin").set({
      authorized: true,
      role: "ADMIN"
    });
    await db.collection("users").doc("demoted_claim_admin").set({
      id: "demoted_claim_admin",
      email: "demoted.admin@nursinglibrary.org",
      fullName: "Demoted Admin",
      role: "STUDENT",
      isActive: true
    });

    await db.collection("notification_campaigns").doc("camp_failed").set(
      makeCampaignDoc("camp_failed", "admin_superuser", {
        status: "FAILED",
        attemptCount: 1,
        lastError: "FCM HTTP 503"
      })
    );

    await db.collection("notification_campaigns").doc("camp_partial").set(
      makeCampaignDoc("camp_partial", "admin_superuser", {
        status: "PARTIAL_FAILURE",
        targetUserCount: 5,
        inboxWrittenCount: 5,
        fcmAcceptedCount: 3,
        fcmFailedCount: 2,
        attemptCount: 1,
        lastError: "2 tokens failed"
      })
    );

    await db.collection("notification_campaigns").doc("camp_backend_missing").set(
      makeCampaignDoc("camp_backend_missing", "admin_superuser", {
        status: "BACKEND_NOT_CONFIGURED",
        isAutomatic: false,
        category: "ANNOUNCEMENT",
        targetMode: "ALL_USERS",
        audienceType: "ALL_STUDENTS_AND_TEACHERS",
        targetSemesters: [],
        contentId: null
      })
    );

    await db.collection("notification_campaigns").doc("camp_processing_active").set(
      makeCampaignDoc("camp_processing_active", "admin_superuser", {
        status: "PROCESSING",
        attemptCount: 1,
        updatedAt: makePastTimestamp(10 * 1000) // 10s ago (< 90s PROCESSING_STALE_MS)
      })
    );

    await db.collection("notification_campaigns").doc("camp_processing_stale").set(
      makeCampaignDoc("camp_processing_stale", "admin_superuser", {
        status: "PROCESSING",
        attemptCount: 1,
        updatedAt: makePastTimestamp(5 * 60 * 1000) // 5m ago (>= 90s PROCESSING_STALE_MS)
      })
    );

    await db.collection("notification_campaigns").doc("camp_accepted").set(
      makeCampaignDoc("camp_accepted", "admin_superuser", {
        status: "ACCEPTED_BY_FCM",
        targetUserCount: 4,
        inboxWrittenCount: 4,
        fcmAcceptedCount: 4,
        attemptCount: 1
      })
    );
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

  adminDb = testEnv
    .authenticatedContext("admin_superuser", {
      email: "admin@nursinglibrary.org",
      admin: true
    })
    .firestore();
  registryAdminDb = testEnv
    .authenticatedContext("admin_registry_only", {
      email: "registry.admin@nursinglibrary.org"
    })
    .firestore();
  studentDb = testEnv
    .authenticatedContext("student_faizan", {
      email: "faizan@nursinglibrary.org"
    })
    .firestore();
  teacherDb = testEnv
    .authenticatedContext("teacher_priyanka", {
      email: "priyanka@nursinglibrary.org"
    })
    .firestore();
  deactivatedAdminDb = testEnv
    .authenticatedContext("deactivated_admin", {
      email: "former.admin@nursinglibrary.org"
    })
    .firestore();
  demotedClaimAdminDb = testEnv
    .authenticatedContext("demoted_claim_admin", {
      email: "demoted.admin@nursinglibrary.org",
      admin: true
    })
    .firestore();
  unauthDb = testEnv.unauthenticatedContext().firestore();
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  await testEnv.clearFirestore();
  await seedUsersAndCampaigns();
});

test("Verified active Admin can retry FAILED, PARTIAL_FAILURE, and BACKEND_NOT_CONFIGURED campaigns to QUEUED", async () => {
  for (const id of ["camp_failed", "camp_partial", "camp_backend_missing"]) {
    await assertSucceeds(
      adminDb.collection("notification_campaigns").doc(id).update({
        status: "QUEUED",
        updatedAt: serverTimestamp()
      })
    );
  }

  // Also verify manual announcement creation + retry path remains intact for active Admin
  await assertSucceeds(
    registryAdminDb.collection("notification_campaigns").doc("manual_ann_1").set(
      makeCampaignDoc("manual_ann_1", "admin_registry_only", {
        category: "ANNOUNCEMENT",
        targetMode: "ALL_USERS",
        audienceType: "ALL_STUDENTS_AND_TEACHERS",
        targetSemesters: [],
        contentId: null,
        isAutomatic: false,
        status: "BACKEND_NOT_CONFIGURED"
      })
    )
  );
  await assertSucceeds(
    registryAdminDb.collection("notification_campaigns").doc("manual_ann_1").update({
      status: "QUEUED",
      updatedAt: serverTimestamp()
    })
  );
});

test("Active PROCESSING retry and ACCEPTED_BY_FCM -> QUEUED reset are strictly DENIED for clients", async () => {
  await assertFails(
    adminDb.collection("notification_campaigns").doc("camp_processing_active").update({
      status: "QUEUED",
      updatedAt: serverTimestamp()
    })
  );

  await assertFails(
    adminDb.collection("notification_campaigns").doc("camp_accepted").update({
      status: "QUEUED",
      updatedAt: serverTimestamp()
    })
  );
});

test("Stale PROCESSING cannot be reset by client (PROCESSING -> QUEUED denied); server-side Worker recovery succeeds and locks out future client retries", async () => {
  // Even when updatedAt is > 90s old, Android/client does not perform PROCESSING -> QUEUED in Firestore;
  // rules must continue denying client PROCESSING updates (no unrestricted or client-timestamped reset).
  await assertFails(
    adminDb.collection("notification_campaigns").doc("camp_processing_stale").update({
      status: "QUEUED",
      updatedAt: serverTimestamp()
    })
  );

  // Simulate trusted Cloudflare Push Worker (Service Account) performing server-side stale recovery:
  // acquires PROCESSING lock (attemptCount + 1) and finalizes to ACCEPTED_BY_FCM.
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const serverDb = context.firestore();
    const ref = serverDb.collection("notification_campaigns").doc("camp_processing_stale");
    await ref.update({
      status: "PROCESSING",
      attemptCount: 2,
      lastError: "",
      updatedAt: serverTimestamp()
    });
    await ref.update({
      status: "ACCEPTED_BY_FCM",
      targetUserCount: 3,
      inboxWrittenCount: 3,
      fcmAcceptedCount: 3,
      fcmFailedCount: 0,
      attemptCount: 2,
      lastError: "",
      updatedAt: serverTimestamp(),
      processedAt: serverTimestamp()
    });
  });

  const snap = await adminDb.collection("notification_campaigns").doc("camp_processing_stale").get();
  assert.equal(snap.data().status, "ACCEPTED_BY_FCM");
  assert.equal(snap.data().attemptCount, 2);

  // Once finalized by the Worker, client retry stays denied.
  await assertFails(
    adminDb.collection("notification_campaigns").doc("camp_processing_stale").update({
      status: "QUEUED",
      updatedAt: serverTimestamp()
    })
  );
});

test("Unauthorized users (Student, Teacher, Deactivated Admin, Demoted Claim Admin, Unauthenticated) cannot retry campaigns", async () => {
  for (const unauthorizedDb of [
    studentDb,
    teacherDb,
    deactivatedAdminDb,
    demotedClaimAdminDb,
    unauthDb
  ]) {
    await assertFails(
      unauthorizedDb.collection("notification_campaigns").doc("camp_failed").update({
        status: "QUEUED",
        updatedAt: serverTimestamp()
      })
    );
    await assertFails(
      unauthorizedDb.collection("notification_campaigns").doc("camp_partial").update({
        status: "QUEUED",
        updatedAt: serverTimestamp()
      })
    );
    await assertFails(
      unauthorizedDb.collection("notification_campaigns").doc("camp_backend_missing").update({
        status: "QUEUED",
        updatedAt: serverTimestamp()
      })
    );
  }
});

test("Even verified active Admin cannot tamper with content, recipients, counters, creator metadata, or invalid statuses on retry", async () => {
  const failedRef = adminDb.collection("notification_campaigns").doc("camp_failed");

  // Content tampering
  await assertFails(
    failedRef.update({
      status: "QUEUED",
      title: "Tampered Title",
      updatedAt: serverTimestamp()
    })
  );
  await assertFails(
    failedRef.update({
      status: "QUEUED",
      body: "Tampered Body",
      updatedAt: serverTimestamp()
    })
  );

  // Recipient / targeting tampering
  await assertFails(
    failedRef.update({
      status: "QUEUED",
      targetMode: "ALL_USERS",
      audienceType: "ALL_STUDENTS_AND_TEACHERS",
      targetSemesters: [],
      updatedAt: serverTimestamp()
    })
  );
  await assertFails(
    failedRef.update({
      status: "QUEUED",
      targetSemesters: [1, 2, 3, 4],
      updatedAt: serverTimestamp()
    })
  );

  // Telemetry / creator tampering / direct ACCEPTED_BY_FCM spoofing / deletion
  await assertFails(
    failedRef.update({
      status: "QUEUED",
      fcmAcceptedCount: 99,
      updatedAt: serverTimestamp()
    })
  );
  await assertFails(
    failedRef.update({
      status: "QUEUED",
      createdByUid: "teacher_priyanka",
      updatedAt: serverTimestamp()
    })
  );
  await assertFails(
    failedRef.update({
      status: "ACCEPTED_BY_FCM",
      updatedAt: serverTimestamp()
    })
  );
  await assertFails(failedRef.delete());
});
