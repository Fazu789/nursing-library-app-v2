import test from "node:test";
import assert from "node:assert/strict";
import { createRegistrationEmailHandler } from "../src/index.js";

const PROJECT_ID = "nursing-library-79f9f";
const ADMIN_EMAIL = "indobond345@gmail.com";

function makeFirestoreUserDoc({
  uid,
  fullName,
  email,
  role,
  course,
  semesterOrYear,
  institution,
  registrationDateTime,
  registeredAtMillis,
  isActive = true
}) {
  return {
    name: `projects/${PROJECT_ID}/databases/(default)/documents/users/${uid}`,
    fields: {
      id: { stringValue: uid },
      fullName: { stringValue: fullName },
      email: { stringValue: email },
      role: { stringValue: role },
      course: { stringValue: course },
      semesterOrYear: { integerValue: String(semesterOrYear) },
      institution: { stringValue: institution },
      registrationDateTime: { stringValue: registrationDateTime },
      registeredAtMillis: { integerValue: String(registeredAtMillis) },
      isActive: { booleanValue: isActive }
    }
  };
}

function createMockRuntime({ users = {}, initialNotifications = {}, emailFailCount = 0, nowMs = 1_760_000_000_000 } = {}) {
  const notifStore = new Map(Object.entries(initialNotifications));
  const sentEmails = [];
  let remainingEmailFailures = emailFailCount;
  let updateCounter = 1;

  const fetchImpl = async (url, init = {}) => {
    const method = (init.method || "GET").toUpperCase();
    const urlStr = String(url);

    // Mock Firestore /users/{uid} GET
    const userMatch = urlStr.match(/\/documents\/users\/([^/?]+)$/);
    if (userMatch && method === "GET") {
      const uid = decodeURIComponent(userMatch[1]);
      if (!users[uid]) {
        return new Response(JSON.stringify({ error: { code: 404, message: "NOT_FOUND" } }), { status: 404 });
      }
      return new Response(JSON.stringify(users[uid]), { status: 200 });
    }

    // Mock Firestore /admin_notifications create (atomic documentId=...)
    const createNotifMatch = urlStr.match(/\/documents\/admin_notifications\?documentId=([^&]+)$/);
    if (createNotifMatch && method === "POST") {
      const docId = decodeURIComponent(createNotifMatch[1]);
      if (notifStore.has(docId)) {
        return new Response(JSON.stringify({ error: { code: 409, status: "ALREADY_EXISTS" } }), { status: 409 });
      }
      const parsed = JSON.parse(init.body);
      const saved = {
        ...parsed,
        name: `projects/${PROJECT_ID}/databases/(default)/documents/admin_notifications/${docId}`,
        updateTime: `2026-11-18T12:00:0${updateCounter++}.000000Z`
      };
      notifStore.set(docId, saved);
      return new Response(JSON.stringify(saved), { status: 200 });
    }

    // Mock Firestore /admin_notifications/{docId} GET & PATCH
    const notifMatch = urlStr.match(/\/documents\/admin_notifications\/([^/?]+)(\?.*)?$/);
    if (notifMatch) {
      const docId = decodeURIComponent(notifMatch[1]);
      if (method === "GET") {
        if (!notifStore.has(docId)) {
          return new Response(JSON.stringify({ error: { code: 404 } }), { status: 404 });
        }
        return new Response(JSON.stringify(notifStore.get(docId)), { status: 200 });
      }
      if (method === "PATCH") {
        const existing = notifStore.get(docId);
        const expectedUpdateTime = new URL(urlStr).searchParams.get("currentDocument.updateTime");
        if (expectedUpdateTime && existing && existing.updateTime !== expectedUpdateTime) {
          return new Response(JSON.stringify({ error: { code: 412, status: "FAILED_PRECONDITION" } }), { status: 412 });
        }
        const parsed = JSON.parse(init.body);
        const saved = {
          ...parsed,
          name: `projects/${PROJECT_ID}/databases/(default)/documents/admin_notifications/${docId}`,
          updateTime: `2026-11-18T12:00:0${updateCounter++}.000000Z`
        };
        notifStore.set(docId, saved);
        return new Response(JSON.stringify(saved), { status: 200 });
      }
    }

    // Mock Brevo Transactional Email API
    if (urlStr === "https://api.brevo.com/v3/smtp/email" && method === "POST") {
      if (remainingEmailFailures > 0) {
        remainingEmailFailures -= 1;
        return new Response(JSON.stringify({ code: "temporarily_unavailable", message: "Brevo upstream timeout" }), { status: 503 });
      }
      const payload = JSON.parse(init.body);
      sentEmails.push(payload);
      return new Response(JSON.stringify({ messageId: `<msg-${sentEmails.length}@brevo.test>` }), { status: 201 });
    }

    return new Response(`Unhandled mock URL: ${method} ${urlStr}`, { status: 500 });
  };

  const handler = createRegistrationEmailHandler({
    fetchImpl,
    verifyIdTokenImpl: async (token) => {
      if (!token.startsWith("valid-token-")) {
        throw new Error("Invalid JWT signature");
      }
      const [, , uid, email] = token.split("|");
      return { sub: uid, email, aud: PROJECT_ID };
    },
    getServiceAccessTokenImpl: async () => "mock-sa-access-token",
    nowMsImpl: () => nowMs
  });

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    ADMIN_EMAIL_RECIPIENT: ADMIN_EMAIL,
    EMAIL_PROVIDER: "brevo",
    EMAIL_FROM_NAME: "Nursing Library",
    EMAIL_FROM_ADDRESS: "notifications@nursinglibrary.edu",
    EMAIL_API_KEY: "xkeysib-test-secret-key",
    FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({
      client_email: "firebase-adminsdk@nursing-library-79f9f.iam.gserviceaccount.com",
      private_key: "mock"
    })
  };

  return { handler, env, sentEmails, notifStore };
}

test("1. Successful new STUDENT registration delivers exactly 1 email with all required fields and no sensitive data", async () => {
  const nowMs = 1_760_000_000_000;
  const { handler, env, sentEmails, notifStore } = createMockRuntime({
    nowMs,
    users: {
      uid_student_1: makeFirestoreUserDoc({
        uid: "uid_student_1",
        fullName: "Aarav Sharma",
        email: "aarav.sharma@nursing.edu",
        role: "STUDENT",
        course: "B.Sc. Nursing (INC Curriculum)",
        semesterOrYear: 3,
        institution: "AIIMS College of Nursing",
        registrationDateTime: "18 November 2026, 02:15 PM",
        registeredAtMillis: nowMs - 5_000
      })
    }
  });

  const req = new Request("https://notify.example.workers.dev/notify-registration", {
    method: "POST",
    headers: {
      "Authorization": "Bearer valid-token-|ok|uid_student_1|aarav.sharma@nursing.edu",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ uid: "uid_student_1" })
  });

  const res = await handler.fetch(req, env);
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.ok, true);
  assert.equal(json.status, "DELIVERED");
  assert.equal(json.deduplicated, false);
  assert.equal(json.notificationId, "reg_uid_student_1");

  assert.equal(sentEmails.length, 1);
  const email = sentEmails[0];
  assert.equal(email.to[0].email, ADMIN_EMAIL);
  assert.match(email.textContent, /Aarav Sharma/);
  assert.match(email.textContent, /aarav\.sharma@nursing\.edu/);
  assert.match(email.textContent, /Role: Student/);
  assert.match(email.textContent, /Course: B\.Sc\. Nursing \(INC Curriculum\)/);
  assert.match(email.textContent, /Semester \/ Year: Semester 3/);
  assert.match(email.textContent, /Institution: AIIMS College of Nursing/);
  assert.match(email.textContent, /18 November 2026, 02:15 PM/);
  // Must NEVER include tokens or API keys
  assert.doesNotMatch(email.textContent, /valid-token-/);
  assert.doesNotMatch(email.textContent, /xkeysib-/);
  assert.doesNotMatch(email.htmlContent, /valid-token-/);

  const stored = notifStore.get("reg_uid_student_1");
  assert.equal(stored.fields.status.stringValue, "DELIVERED");
  assert.equal(stored.fields.attemptCount.integerValue, "1");
});

test("2. Successful new TEACHER registration delivers exactly 1 email with Teacher/Educator role", async () => {
  const nowMs = 1_760_000_000_000;
  const { handler, env, sentEmails } = createMockRuntime({
    nowMs,
    users: {
      uid_teacher_1: makeFirestoreUserDoc({
        uid: "uid_teacher_1",
        fullName: "Prof. Meera Nair",
        email: "meera.nair@nursingedu.org",
        role: "TEACHER",
        course: "M.Sc. Nursing Faculty",
        semesterOrYear: 1,
        institution: "CMC Vellore College of Nursing",
        registrationDateTime: "18 November 2026, 03:00 PM",
        registeredAtMillis: nowMs - 2_000
      })
    }
  });

  const req = new Request("https://notify.example.workers.dev/notify-registration", {
    method: "POST",
    headers: {
      "Authorization": "Bearer valid-token-|ok|uid_teacher_1|meera.nair@nursingedu.org",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ uid: "uid_teacher_1" })
  });

  const res = await handler.fetch(req, env);
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.status, "DELIVERED");
  assert.equal(sentEmails.length, 1);
  assert.match(sentEmails[0].subject, /Teacher\/Educator/);
  assert.match(sentEmails[0].textContent, /Role: Teacher\/Educator/);
  assert.match(sentEmails[0].textContent, /CMC Vellore College of Nursing/);
});

test("3. Duplicate registration / retry prevention guarantees at most 1 email per UID", async () => {
  const nowMs = 1_760_000_000_000;
  const { handler, env, sentEmails } = createMockRuntime({
    nowMs,
    users: {
      uid_dup_1: makeFirestoreUserDoc({
        uid: "uid_dup_1",
        fullName: "Riya Verma",
        email: "riya@nursing.edu",
        role: "STUDENT",
        course: "B.Sc. Nursing",
        semesterOrYear: 2,
        institution: "Delhi College of Nursing",
        registrationDateTime: "18 November 2026, 03:30 PM",
        registeredAtMillis: nowMs - 1_000
      })
    }
  });

  const makeReq = () =>
    new Request("https://notify.example.workers.dev/notify-registration", {
      method: "POST",
      headers: {
        "Authorization": "Bearer valid-token-|ok|uid_dup_1|riya@nursing.edu",
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ uid: "uid_dup_1" })
    });

  const firstRes = await handler.fetch(makeReq(), env);
  assert.equal(firstRes.status, 200);
  assert.equal((await firstRes.json()).deduplicated, false);

  const secondRes = await handler.fetch(makeReq(), env);
  assert.equal(secondRes.status, 200);
  const secondJson = await secondRes.json();
  assert.equal(secondJson.status, "ALREADY_DELIVERED");
  assert.equal(secondJson.deduplicated, true);

  assert.equal(sentEmails.length, 1, "Must send strictly 1 email even on repeated requests");
});

test("4. Email provider failure records FAILED status and allows safe retry without duplicate emails once delivered", async () => {
  const nowMs = 1_760_000_000_000;
  const { handler, env, sentEmails, notifStore } = createMockRuntime({
    nowMs,
    emailFailCount: 1,
    users: {
      uid_retry_1: makeFirestoreUserDoc({
        uid: "uid_retry_1",
        fullName: "Kabir Singh",
        email: "kabir@nursing.edu",
        role: "STUDENT",
        course: "B.Sc. Nursing",
        semesterOrYear: 5,
        institution: "PGIMER Chandigarh",
        registrationDateTime: "18 November 2026, 04:00 PM",
        registeredAtMillis: nowMs - 3_000
      })
    }
  });

  const makeReq = () =>
    new Request("https://notify.example.workers.dev/notify-registration", {
      method: "POST",
      headers: {
        "Authorization": "Bearer valid-token-|ok|uid_retry_1|kabir@nursing.edu",
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ uid: "uid_retry_1" })
    });

  // Attempt 1 fails upstream
  const failRes = await handler.fetch(makeReq(), env);
  assert.equal(failRes.status, 502);
  const failJson = await failRes.json();
  assert.equal(failJson.status, "FAILED");
  assert.equal(failJson.retryable, true);
  assert.equal(sentEmails.length, 0);
  assert.equal(notifStore.get("reg_uid_retry_1").fields.status.stringValue, "FAILED");
  assert.equal(notifStore.get("reg_uid_retry_1").fields.attemptCount.integerValue, "1");

  // Attempt 2 retries safely and succeeds
  const retryRes = await handler.fetch(makeReq(), env);
  assert.equal(retryRes.status, 200);
  const retryJson = await retryRes.json();
  assert.equal(retryJson.status, "DELIVERED");
  assert.equal(retryJson.attemptCount, 2);
  assert.equal(sentEmails.length, 1);
  assert.equal(notifStore.get("reg_uid_retry_1").fields.status.stringValue, "DELIVERED");

  // Attempt 3 after delivery is strictly deduplicated
  const postDeliveryRes = await handler.fetch(makeReq(), env);
  assert.equal(postDeliveryRes.status, 200);
  assert.equal((await postDeliveryRes.json()).status, "ALREADY_DELIVERED");
  assert.equal(sentEmails.length, 1);
});

test("5. Rejects unauthenticated callers, missing Firestore profiles, ADMIN accounts, and stale existing users", async () => {
  const nowMs = 1_760_000_000_000;
  const { handler, env, sentEmails } = createMockRuntime({
    nowMs,
    users: {
      uid_admin_1: makeFirestoreUserDoc({
        uid: "uid_admin_1",
        fullName: "Library Admin",
        email: "admin@nursing.edu",
        role: "ADMIN",
        course: "Administration",
        semesterOrYear: 1,
        institution: "HQ",
        registrationDateTime: "18 November 2026, 01:00 PM",
        registeredAtMillis: nowMs - 1_000
      }),
      uid_old_user: makeFirestoreUserDoc({
        uid: "uid_old_user",
        fullName: "Existing Scholar",
        email: "existing@nursing.edu",
        role: "STUDENT",
        course: "B.Sc. Nursing",
        semesterOrYear: 7,
        institution: "Nursing College",
        registrationDateTime: "01 January 2025, 09:00 AM",
        registeredAtMillis: nowMs - (48 * 3600 * 1000) // 48h old
      })
    }
  });

  // Missing Authorization header -> 401
  const noAuthRes = await handler.fetch(
    new Request("https://notify.example.workers.dev/notify-registration", { method: "POST" }),
    env
  );
  assert.equal(noAuthRes.status, 401);

  // Invalid JWT -> 401
  const badJwtRes = await handler.fetch(
    new Request("https://notify.example.workers.dev/notify-registration", {
      method: "POST",
      headers: { "Authorization": "Bearer forged-token" }
    }),
    env
  );
  assert.equal(badJwtRes.status, 401);

  // Non-existent Firestore /users/{uid} -> 404
  const missingProfileRes = await handler.fetch(
    new Request("https://notify.example.workers.dev/notify-registration", {
      method: "POST",
      headers: { "Authorization": "Bearer valid-token-|ok|uid_ghost|ghost@nursing.edu" }
    }),
    env
  );
  assert.equal(missingProfileRes.status, 404);

  // ADMIN role -> 403
  const adminRes = await handler.fetch(
    new Request("https://notify.example.workers.dev/notify-registration", {
      method: "POST",
      headers: { "Authorization": "Bearer valid-token-|ok|uid_admin_1|admin@nursing.edu" }
    }),
    env
  );
  assert.equal(adminRes.status, 403);

  // Stale existing user (>24h old) -> skipped, 0 emails sent
  const oldUserRes = await handler.fetch(
    new Request("https://notify.example.workers.dev/notify-registration", {
      method: "POST",
      headers: { "Authorization": "Bearer valid-token-|ok|uid_old_user|existing@nursing.edu" }
    }),
    env
  );
  assert.equal(oldUserRes.status, 200);
  assert.equal((await oldUserRes.json()).status, "SKIPPED_STALE");

  assert.equal(sentEmails.length, 0, "Zero emails should be sent for unauthorized, admin, missing, or existing users");
});
