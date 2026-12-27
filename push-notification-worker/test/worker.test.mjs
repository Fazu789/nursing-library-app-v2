import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";
import {
  createPushNotificationHandler,
  hashUidShort,
  isUserEligibleForCampaign,
  isUserPreEligibleForCampaign,
  normalizeActionUrl
} from "../src/index.js";

const PROJECT_ID = "nursing-library-79f9f";
const DOC_ROOT = `projects/${PROJECT_ID}/databases/(default)/documents`;

function makeFirestoreUserDoc(uid, {
  role,
  semesterOrYear = 1,
  isActive = true,
  omitSemester = false,
  rawSemesterField = undefined
}) {
  const fields = {
    id: { stringValue: uid },
    role: { stringValue: role },
    isActive: { booleanValue: isActive }
  };
  if (rawSemesterField !== undefined) {
    fields.semesterOrYear = rawSemesterField;
  } else if (!omitSemester) {
    fields.semesterOrYear = { integerValue: String(semesterOrYear) };
  }
  return {
    name: `${DOC_ROOT}/users/${uid}`,
    fields
  };
}

function makeCampaignDoc(campaignId, overrides = {}) {
  return {
    name: `${DOC_ROOT}/notification_campaigns/${campaignId}`,
    updateTime: overrides.updateTime || "2026-11-28T01:00:00.000Z",
    fields: {
      id: { stringValue: campaignId },
      eventKey: { stringValue: overrides.eventKey || campaignId },
      title: { stringValue: overrides.title || "New Nursing Book Published" },
      body: { stringValue: overrides.body || "Applied Pharmacology for Sem 3 & 4 is now available." },
      category: { stringValue: overrides.category || "NEW_BOOK" },
      targetMode: { stringValue: overrides.targetMode || "SEMESTER_WISE" },
      audienceType: { stringValue: overrides.audienceType || "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS" },
      targetSemesters: {
        arrayValue: {
          values: (overrides.targetSemesters ?? [3, 4]).map((s) => ({ integerValue: String(s) }))
        }
      },
      contentId: { stringValue: overrides.contentId || "book_pharm_3" },
      contentTitle: { stringValue: overrides.contentTitle || "Applied Pharmacology" },
      universityId: { stringValue: overrides.universityId || "" },
      status: { stringValue: overrides.status || "QUEUED" },
      deliveryOutcome: { stringValue: overrides.deliveryOutcome || "" },
      targetUserCount: { integerValue: String(overrides.targetUserCount || 0) },
      inboxWrittenCount: { integerValue: String(overrides.inboxWrittenCount || 0) },
      fcmAcceptedCount: { integerValue: String(overrides.fcmAcceptedCount || 0) },
      fcmFailedCount: { integerValue: String(overrides.fcmFailedCount || 0) },
      invalidTokensCleanedCount: { integerValue: String(overrides.invalidTokensCleanedCount || 0) },
      attemptCount: { integerValue: String(overrides.attemptCount || 0) },
      batchCount: { integerValue: String(overrides.batchCount || 0) },
      hasMoreRecipients: { booleanValue: Boolean(overrides.hasMoreRecipients) },
      continuationPageToken: { stringValue: overrides.continuationPageToken || "" },
      continuationLastUid: { stringValue: overrides.continuationLastUid || "" },
      lastError: { stringValue: overrides.lastError || "" },
      updatedAt: { timestampValue: overrides.updatedAt || "2026-11-28T01:00:00.000Z" }
    }
  };
}

function makeSettingsDoc(settings = {}) {
  const fields = {
    masterEnabled: { booleanValue: settings.masterEnabled ?? true },
    booksEnabled: { booleanValue: settings.booksEnabled ?? true },
    syllabusEnabled: { booleanValue: settings.syllabusEnabled ?? true },
    researchPapersEnabled: { booleanValue: settings.researchPapersEnabled ?? true },
    previousYearPapersEnabled: { booleanValue: settings.previousYearPapersEnabled ?? true },
    announcementsEnabled: { booleanValue: settings.announcementsEnabled ?? true }
  };
  if (Array.isArray(settings.subscribedSemesters)) {
    fields.subscribedSemesters = {
      arrayValue: {
        values: settings.subscribedSemesters.map((s) => ({ integerValue: String(s) }))
      }
    };
  }
  return { fields };
}

/**
 * Full in-memory Firestore REST + FCM HTTP v1 harness supporting:
 * - `/users?pageSize=...&pageToken=...`
 * - `:batchGet` & `:commit` (including `currentDocument.exists`, `updateMask`, `delete`)
 * - Optimistic locking on `/notification_campaigns/{id}` (`currentDocument.updateTime`)
 * - Detailed call/subrequest telemetry for verifying Free Plan constraints
 */
function createMockFirebaseEnvironment({
  users = [],
  settingsByUid = {},
  tokensByUid = {},
  campaigns = {},
  fcmResponder = null,
  simulateLockRaceOnCall = false,
  campaignGetResponder = null,
  campaignPatchResponder = null,
  usersListResponder = null,
  fcmTokensResponder = null,
  commitResponder = null
} = {}) {
  const state = {
    usersById: new Map(users.map((u) => [u.uid, makeFirestoreUserDoc(u.uid, u)])),
    orderedUsers: users.map((u) => makeFirestoreUserDoc(u.uid, u)),
    settingsDocs: new Map(
      Object.entries(settingsByUid).map(([uid, s]) => [
        `${DOC_ROOT}/users/${uid}/notification_settings/preferences`,
        {
          name: `${DOC_ROOT}/users/${uid}/notification_settings/preferences`,
          ...makeSettingsDoc(s)
        }
      ])
    ),
    inboxDocs: new Map(),
    tokensByUid: new Map(
      Object.entries(tokensByUid).map(([uid, list]) => [
        uid,
        list.map((t) => ({ ...t }))
      ])
    ),
    campaigns: new Map(Object.entries(campaigns)),
    telemetry: {
      totalFetchCalls: 0,
      settingsBatchGetUids: [],
      fcmSentByToken: [],
      fcmSentByUid: new Map(),
      deletedTokenPaths: [],
      campaignPatchStatuses: [],
      campaignFinalPatchAttempts: 0
    }
  };

  let clockCounter = 1;
  let lockRaceInjected = false;

  const fetchImpl = async (url, init = {}) => {
    state.telemetry.totalFetchCalls += 1;
    const method = init.method || "GET";
    const parsedUrl = new URL(url);
    const pathname = parsedUrl.pathname;

    // 1. User lookup GET /users/{uid}
    const userMatch = pathname.match(/\/documents\/users\/([^/]+)$/);
    if (method === "GET" && userMatch && !pathname.endsWith("/documents/users")) {
      const uid = decodeURIComponent(userMatch[1]);
      const doc = state.usersById.get(uid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response("Not found", { status: 404 });
    }

    // 2. Campaign GET
    const campMatch = pathname.match(/\/documents\/notification_campaigns\/([^/]+)$/);
    if (method === "GET" && campMatch) {
      const cid = decodeURIComponent(campMatch[1]);
      if (campaignGetResponder) {
        const customRes = await campaignGetResponder({ campaignId: cid, url, init });
        if (customRes) return customRes;
      }
      const doc = state.campaigns.get(cid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response("Not found", { status: 404 });
    }

    // 3. Campaign PATCH with optimistic updateTime precondition
    if (method === "PATCH" && campMatch) {
      const cid = decodeURIComponent(campMatch[1]);
      const existing = state.campaigns.get(cid);
      if (!existing) return new Response("Not found", { status: 404 });

      const body = JSON.parse(init.body || "{}");
      const targetStatus = body.fields?.status?.stringValue || "";
      const isLockPatch = Boolean(parsedUrl.searchParams.get("currentDocument.updateTime")) ||
        (targetStatus === "PROCESSING" && !body.fields?.deliveryOutcome);
      if (!isLockPatch) {
        state.telemetry.campaignFinalPatchAttempts += 1;
      }

      if (campaignPatchResponder) {
        const customRes = await campaignPatchResponder({
          campaignId: cid,
          isLockPatch,
          targetStatus,
          body,
          attemptNumber: state.telemetry.campaignFinalPatchAttempts,
          url,
          init
        });
        if (customRes) return customRes;
      }

      if (simulateLockRaceOnCall && !lockRaceInjected) {
        lockRaceInjected = true;
        return new Response(JSON.stringify({ error: { code: 412, status: "FAILED_PRECONDITION" } }), { status: 412 });
      }

      const expectedUpdateTime = parsedUrl.searchParams.get("currentDocument.updateTime");
      if (expectedUpdateTime && existing.updateTime !== expectedUpdateTime) {
        return new Response(JSON.stringify({ error: { code: 412, status: "FAILED_PRECONDITION" } }), { status: 412 });
      }

      const updated = {
        ...existing,
        updateTime: `2026-11-28T01:10:${String(clockCounter++).padStart(2, "0")}.000Z`,
        fields: {
          ...existing.fields,
          ...(body.fields || {})
        }
      };
      state.campaigns.set(cid, updated);
      if (targetStatus) {
        state.telemetry.campaignPatchStatuses.push(targetStatus);
      }
      return new Response(JSON.stringify(updated), { status: 200 });
    }

    // 4. Paginated GET /documents/users
    if (method === "GET" && pathname.endsWith("/documents/users")) {
      const pageSize = Number(parsedUrl.searchParams.get("pageSize") || 50);
      const tokenStr = parsedUrl.searchParams.get("pageToken") || "0";
      if (usersListResponder) {
        const customRes = await usersListResponder({ pageSize, pageToken: parsedUrl.searchParams.get("pageToken") || "", url, init });
        if (customRes) return customRes;
      }
      const offset = tokenStr ? Number(tokenStr.replace(/^offset_/, "")) || 0 : 0;
      const slice = state.orderedUsers.slice(offset, offset + pageSize);
      const nextOffset = offset + slice.length;
      const nextPageToken = nextOffset < state.orderedUsers.length ? `offset_${nextOffset}` : undefined;
      return new Response(
        JSON.stringify({
          documents: slice,
          ...(nextPageToken ? { nextPageToken } : {})
        }),
        { status: 200 }
      );
    }

    // 5. BatchGet POST :batchGet
    if (method === "POST" && pathname.endsWith("/documents:batchGet")) {
      const body = JSON.parse(init.body || "{}");
      const docPaths = Array.isArray(body.documents) ? body.documents : [];
      const results = docPaths.map((docPath) => {
        if (docPath.includes("/notification_settings/preferences")) {
          const m = docPath.match(/\/users\/([^/]+)\/notification_settings/);
          if (m) state.telemetry.settingsBatchGetUids.push(m[1]);
          const found = state.settingsDocs.get(docPath);
          return found ? { found } : { missing: docPath };
        }
        if (docPath.includes("/notifications/")) {
          const found = state.inboxDocs.get(docPath);
          return found ? { found } : { missing: docPath };
        }
        return { missing: docPath };
      });
      return new Response(JSON.stringify(results), { status: 200 });
    }

    // 6. Atomic Commit POST :commit
    if (method === "POST" && pathname.endsWith("/documents:commit")) {
      const body = JSON.parse(init.body || "{}");
      const writes = Array.isArray(body.writes) ? body.writes : [];
      if (commitResponder) {
        const customRes = await commitResponder({ writes, body, url, init });
        if (customRes) return customRes;
      }

      // Validate preconditions before applying atomically
      for (const write of writes) {
        if (write.update && write.currentDocument?.exists === false) {
          if (state.inboxDocs.has(write.update.name)) {
            return new Response(JSON.stringify({ error: { code: 409, status: "ALREADY_EXISTS" } }), { status: 409 });
          }
        }
        if (write.update && write.currentDocument?.exists === true) {
          if (!state.inboxDocs.has(write.update.name)) {
            return new Response(JSON.stringify({ error: { code: 404, status: "NOT_FOUND" } }), { status: 404 });
          }
        }
      }

      for (const write of writes) {
        if (write.update) {
          const name = write.update.name;
          const prev = state.inboxDocs.get(name);
          const mergedFields = {
            ...(prev?.fields || {}),
            ...(write.update.fields || {})
          };
          state.inboxDocs.set(name, { name, fields: mergedFields });
        } else if (write.delete) {
          const tokenPath = write.delete;
          state.telemetry.deletedTokenPaths.push(tokenPath);
          const m = tokenPath.match(/\/users\/([^/]+)\/fcm_tokens\/([^/]+)$/);
          if (m) {
            const [, uid, tokenId] = m;
            const list = state.tokensByUid.get(uid) || [];
            state.tokensByUid.set(
              uid,
              list.filter((t) => t.tokenId !== tokenId)
            );
          }
        }
      }
      return new Response(
        JSON.stringify({
          writeResults: writes.map((w) =>
            w.update ? { updateTime: "2026-12-26T12:00:00.000Z" } : {}
          )
        }),
        { status: 200 }
      );
    }

    // 7. List user active FCM tokens GET /users/{uid}/fcm_tokens
    const fcmTokensMatch = pathname.match(/\/users\/([^/]+)\/fcm_tokens$/);
    if (method === "GET" && fcmTokensMatch) {
      const uid = decodeURIComponent(fcmTokensMatch[1]);
      if (fcmTokensResponder) {
        const customRes = await fcmTokensResponder({ uid, url, init });
        if (customRes) return customRes;
      }
      const recs = state.tokensByUid.get(uid) || [];
      return new Response(
        JSON.stringify({
          documents: recs.map((r) => ({
            name: `${DOC_ROOT}/users/${uid}/fcm_tokens/${r.tokenId}`,
            fields: {
              token: { stringValue: r.token },
              isActive: { booleanValue: r.isActive ?? true }
            }
          }))
        }),
        { status: 200 }
      );
    }

    // 8. Send FCM HTTP v1 POST /messages:send
    if (method === "POST" && pathname.endsWith("/messages:send")) {
      const payload = JSON.parse(init.body || "{}");
      const token = payload.message.token;
      const targetUid = payload.message.data.targetUid;
      state.telemetry.fcmSentByToken.push(token);
      state.telemetry.fcmSentByUid.set(
        targetUid,
        (state.telemetry.fcmSentByUid.get(targetUid) || 0) + 1
      );

      if (fcmResponder) {
        return fcmResponder({ token, targetUid, payload });
      }
      return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/msg_1` }), { status: 200 });
    }

    throw new Error(`Unexpected fetch: ${method} ${url}`);
  };

  return { state, fetchImpl };
}

test("GET /health reports healthy status, configuration state, and subrequest budget", async () => {
  const handler = createPushNotificationHandler();
  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/health", { method: "GET" }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.status, "healthy");
  assert.equal(body.configured, true);
  assert.equal(body.project, PROJECT_ID);
  assert.equal(body.freePlanSubrequestCap, 50);
  assert.ok(body.subrequestBudget <= 48);
});

test("POST /dispatch-campaign rejects missing Authorization header (401) and non-admin callers (403)", async () => {
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "student_1", email: "student@nursing.org" }),
    getServiceAccessTokenImpl: async () => "fake-google-token",
    fetchImpl: async (url) => {
      if (url.endsWith("/users/student_1")) {
        return new Response(JSON.stringify(makeFirestoreUserDoc("student_1", { role: "STUDENT" })), { status: 200 });
      }
      return new Response("not found", { status: 404 });
    }
  });

  const res401 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      body: JSON.stringify({ campaignId: "pub_book_1" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res401.status, 401);

  const res403 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-student-token" },
      body: JSON.stringify({ campaignId: "pub_book_1" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res403.status, 403);
});

test("Server-side targeting & pre-filter enforce roles, semesters 1-8, teacher subscriptions, and preferences", () => {
  const sem3Campaign = {
    category: "NEW_BOOK",
    audienceType: "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS",
    targetSemesters: [3, 4]
  };
  const allEnabled = {
    masterEnabled: true,
    booksEnabled: true,
    syllabusEnabled: true,
    researchPapersEnabled: true,
    previousYearPapersEnabled: true,
    announcementsEnabled: true,
    subscribedSemesters: []
  };

  assert.equal(isUserPreEligibleForCampaign({ isActive: true, semesterOrYear: 1 }, "STUDENT", sem3Campaign), false);
  assert.equal(isUserPreEligibleForCampaign({ isActive: true, semesterOrYear: 3 }, "STUDENT", sem3Campaign), true);
  assert.equal(isUserPreEligibleForCampaign({ isActive: true, semesterOrYear: 1 }, "TEACHER", sem3Campaign), true);
  assert.equal(isUserPreEligibleForCampaign({ isActive: false, semesterOrYear: 3 }, "STUDENT", sem3Campaign), false);

  assert.equal(isUserEligibleForCampaign({ isActive: true, semesterOrYear: 3 }, "STUDENT", sem3Campaign, allEnabled), true);
  assert.equal(isUserEligibleForCampaign({ isActive: true, semesterOrYear: 1 }, "STUDENT", sem3Campaign, allEnabled), false);
  assert.equal(isUserEligibleForCampaign({ isActive: false, semesterOrYear: 3 }, "STUDENT", sem3Campaign, allEnabled), false);
  assert.equal(isUserEligibleForCampaign({ isActive: true, semesterOrYear: 3 }, "STUDENT", sem3Campaign, { ...allEnabled, booksEnabled: false }), false);
  assert.equal(isUserEligibleForCampaign({ isActive: true, semesterOrYear: 3 }, "STUDENT", sem3Campaign, { ...allEnabled, masterEnabled: false }), false);
  assert.equal(isUserEligibleForCampaign({ isActive: true, semesterOrYear: 1 }, "TEACHER", sem3Campaign, allEnabled), true);
  assert.equal(isUserEligibleForCampaign({ isActive: true, semesterOrYear: 1 }, "TEACHER", sem3Campaign, { ...allEnabled, subscribedSemesters: [4, 5] }), true);
  assert.equal(isUserEligibleForCampaign({ isActive: true, semesterOrYear: 1 }, "TEACHER", sem3Campaign, { ...allEnabled, subscribedSemesters: [7, 8] }), false);
  assert.equal(
    isUserEligibleForCampaign({ isActive: true, semesterOrYear: 3 }, "TEACHER", { ...sem3Campaign, audienceType: "SELECTED_SEMESTER_STUDENTS" }, allEnabled),
    false
  );
});

test("Task 1 & Small Campaign: pre-filters skipped users before batchGet settings, cleans UNREGISTERED tokens, and promotes on clean retry", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_inactive", role: "STUDENT", semesterOrYear: 3, isActive: false },
      { uid: "stu_sem1", role: "STUDENT", semesterOrYear: 1, isActive: true },
      { uid: "stu_sem3", role: "STUDENT", semesterOrYear: 3, isActive: true },
      { uid: "stu_opted_out", role: "STUDENT", semesterOrYear: 3, isActive: true },
      { uid: "teacher_sub4", role: "TEACHER", semesterOrYear: 1, isActive: true },
      { uid: "teacher_sub8", role: "TEACHER", semesterOrYear: 1, isActive: true }
    ],
    settingsByUid: {
      stu_opted_out: { masterEnabled: true, booksEnabled: false },
      teacher_sub4: { masterEnabled: true, booksEnabled: true, subscribedSemesters: [4] },
      teacher_sub8: { masterEnabled: true, booksEnabled: true, subscribedSemesters: [8] }
    },
    tokensByUid: {
      stu_sem3: [
        { tokenId: "tok_valid_1", token: "fcm_token_valid_student_device_1234567890" },
        { tokenId: "tok_stale_2", token: "fcm_token_stale_unregistered_1234567890" }
      ],
      teacher_sub4: [
        { tokenId: "tok_teacher_1", token: "fcm_token_valid_teacher_device_1234567890" }
      ]
    },
    campaigns: {
      pub_book_pharm_3: makeCampaignDoc("pub_book_pharm_3")
    },
    fcmResponder: ({ token }) => {
      if (token.includes("stale_unregistered")) {
        return new Response(
          JSON.stringify({
            error: {
              code: 404,
              status: "NOT_FOUND",
              message: "Requested entity was not found.",
              details: [{ errorCode: "UNREGISTERED" }]
            }
          }),
          { status: 404 }
        );
      }
      return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/ok` }), { status: 200 });
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => Date.parse("2026-11-28T01:10:00Z"),
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_book_pharm_3", retry: false })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.status, "PARTIAL_FAILURE");
  assert.equal(body.completed, true);
  assert.equal(body.hasMore, false);
  assert.equal(body.targetUserCount, 2);
  assert.equal(body.inboxWrittenCount, 2);
  assert.equal(body.fcmAcceptedCount, 2);
  assert.equal(body.fcmFailedCount, 1);
  assert.equal(body.invalidTokensCleanedCount, 1);
  assert.ok(body.subrequestsUsed <= 40);

  // Task 1 verification: wrong-semester (stu_sem1), inactive (stu_inactive), and admin (admin_1)
  // MUST NOT trigger notification_settings fetches!
  assert.deepEqual(
    state.telemetry.settingsBatchGetUids.sort(),
    ["stu_opted_out", "stu_sem3", "teacher_sub4", "teacher_sub8"]
  );
  assert.equal(state.telemetry.deletedTokenPaths.length, 1);
  assert.ok(state.telemetry.deletedTokenPaths[0].endsWith("/users/stu_sem3/fcm_tokens/tok_stale_2"));
  assert.equal(state.inboxDocs.size, 2);

  // Admin resets PARTIAL_FAILURE -> QUEUED and retries: must NOT duplicate push to stu_sem3/tok_valid_1 or teacher_sub4!
  const storedCamp = state.campaigns.get("pub_book_pharm_3");
  storedCamp.fields.status = { stringValue: "QUEUED" };
  const fcmCallsBeforeRetry = state.telemetry.fcmSentByToken.length;

  const retryRes = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_book_pharm_3", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const retryBody = await retryRes.json();
  assert.equal(retryRes.status, 200);
  assert.equal(retryBody.status, "ACCEPTED_BY_FCM");
  assert.equal(retryBody.fcmAcceptedCount, 2);
  assert.equal(retryBody.fcmFailedCount, 0);
  assert.equal(state.telemetry.fcmSentByToken.length, fcmCallsBeforeRetry);
});

test("Task 2 & 3: >50 recipients (75 users across pages) completes via bounded continuation batches without exceeding 50 subrequests or duplicating FCM sends", async () => {
  const users = [{ uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true }];
  const tokensByUid = {};
  for (let i = 1; i <= 75; i++) {
    const uid = `stu_${String(i).padStart(3, "0")}`;
    users.push({ uid, role: "STUDENT", semesterOrYear: 5, isActive: true });
    tokensByUid[uid] = [{ tokenId: `tok_${uid}`, token: `fcm_token_valid_device_${uid}_123456` }];
  }

  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users,
    tokensByUid,
    campaigns: {
      pub_pyq_sem5: makeCampaignDoc("pub_pyq_sem5", {
        title: "New PYQ Paper: Sem 5 OBG",
        category: "NEW_PYQ_PAPER",
        targetSemesters: [5]
      })
    }
  });

  let nowMs = Date.parse("2026-11-28T02:00:00Z");
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => nowMs,
    maxSubrequestsPerInvocation: 34,
    userPageSize: 25,
    fetchImpl
  });

  const batches = [];
  let safetyLoop = 0;
  let lastResult = null;
  while (safetyLoop < 20) {
    safetyLoop += 1;
    nowMs += 1000;
    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-admin-token" },
        body: JSON.stringify({ campaignId: "pub_pyq_sem5", retry: safetyLoop > 1 })
      }),
      { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    batches.push(body);
    assert.ok(body.subrequestsUsed <= 34, `Batch ${safetyLoop} exceeded safe budget: ${body.subrequestsUsed}`);
    assert.ok(body.subrequestsUsed < 50, "Must stay strictly under Free Plan 50 subrequest limit");
    lastResult = body;
    if (!body.hasMore) break;
  }

  assert.ok(batches.length >= 4, `Expected multi-batch continuation across 75 recipients, got ${batches.length} batch(es)`);
  assert.equal(batches[0].hasMore, true);
  assert.equal(batches[0].completed, false);
  assert.equal(batches[0].status, "QUEUED");
  assert.equal(batches[0].deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");

  assert.equal(lastResult.completed, true);
  assert.equal(lastResult.hasMore, false);
  assert.equal(lastResult.status, "ACCEPTED_BY_FCM");
  assert.equal(lastResult.targetUserCount, 75);
  assert.equal(lastResult.inboxWrittenCount, 75);
  assert.equal(lastResult.fcmAcceptedCount, 75);
  assert.equal(lastResult.fcmFailedCount, 0);

  // Every single recipient received EXACTLY 1 inbox doc and EXACTLY 1 FCM push
  assert.equal(state.inboxDocs.size, 75);
  assert.equal(state.telemetry.fcmSentByToken.length, 75);
  for (let i = 1; i <= 75; i++) {
    const uid = `stu_${String(i).padStart(3, "0")}`;
    assert.equal(state.telemetry.fcmSentByUid.get(uid), 1, `Expected exactly 1 push for ${uid}`);
  }
});

test("Task 1: Semester filtering scans 80 wrong-semester/inactive users across pages without settings lookups for skipped users", async () => {
  const users = [{ uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true }];
  const tokensByUid = {};
  for (let i = 1; i <= 80; i++) {
    users.push({
      uid: `skip_stu_${i}`,
      role: i % 10 === 0 ? "ADMIN" : "STUDENT",
      semesterOrYear: (i % 6) + 1, // Semesters 1..6 (none in 8!)
      isActive: i % 7 !== 0
    });
  }
  users.push({ uid: "target_sem8_1", role: "STUDENT", semesterOrYear: 8, isActive: true });
  users.push({ uid: "target_sem8_2", role: "STUDENT", semesterOrYear: 8, isActive: true });
  tokensByUid.target_sem8_1 = [{ tokenId: "tok_s8_1", token: "fcm_token_valid_sem8_device_12345678" }];
  tokensByUid.target_sem8_2 = [{ tokenId: "tok_s8_2", token: "fcm_token_valid_sem8_device_22345678" }];

  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users,
    tokensByUid,
    campaigns: {
      pub_syllabus_sem8: makeCampaignDoc("pub_syllabus_sem8", {
        category: "NEW_SYLLABUS",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [8]
      })
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    userPageSize: 30,
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_syllabus_sem8" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body = await res.json();
  assert.equal(res.status, 200);
  assert.equal(body.completed, true);
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.targetUserCount, 2);
  assert.equal(body.fcmAcceptedCount, 2);
  assert.ok(body.subrequestsUsed < 20, `Expected minimal subrequests, used ${body.subrequestsUsed}`);
  assert.deepEqual(state.telemetry.settingsBatchGetUids.sort(), ["target_sem8_1", "target_sem8_2"]);
});

test("Task 6: All-user targeting & manual announcement regression across all categories and roles", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 1, isActive: true },
      { uid: "stu_6", role: "STUDENT", semesterOrYear: 6, isActive: true },
      { uid: "teacher_1", role: "TEACHER", semesterOrYear: 1, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_valid_allusers_stu1_123456" }],
      stu_6: [{ tokenId: "tok_2", token: "fcm_token_valid_allusers_stu6_123456" }],
      teacher_1: [{ tokenId: "tok_3", token: "fcm_token_valid_allusers_tch1_123456" }]
    },
    campaigns: {
      manual_173000_1: makeCampaignDoc("manual_173000_1", {
        title: "Exam Schedule Update",
        body: "Revised clinical practical dates published.",
        category: "ANNOUNCEMENT",
        targetMode: "ALL_USERS",
        audienceType: "ALL_STUDENTS_AND_TEACHERS",
        targetSemesters: [],
        contentId: "",
        contentTitle: ""
      })
    },
    fcmResponder: ({ payload }) => {
      assert.equal(payload.message.android.notification.channel_id, "nursing_announcements");
      return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/ann` }), { status: 200 });
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_173000_1" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body = await res.json();
  assert.equal(res.status, 200);
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.targetUserCount, 3);
  assert.equal(body.inboxWrittenCount, 3);
  assert.equal(body.fcmAcceptedCount, 3);
  assert.equal(state.inboxDocs.size, 3);
});

test("Task 3 & Multiple Tokens: transient failure or budget pause mid-user only retries unsent tokens without duplicate sends", async () => {
  let failToken2 = true;
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_multi", role: "STUDENT", semesterOrYear: 2, isActive: true }
    ],
    tokensByUid: {
      stu_multi: [
        { tokenId: "tok_a", token: "fcm_token_multi_device_A_1234567890" },
        { tokenId: "tok_b", token: "fcm_token_multi_device_B_1234567890" },
        { tokenId: "tok_c", token: "fcm_token_multi_device_C_1234567890" }
      ]
    },
    campaigns: {
      pub_research_1: makeCampaignDoc("pub_research_1", {
        category: "NEW_RESEARCH_PAPER",
        targetSemesters: [2]
      })
    },
    fcmResponder: ({ token }) => {
      if (failToken2 && token.includes("device_B")) {
        return new Response(JSON.stringify({ error: { code: 503, status: "UNAVAILABLE", message: "Transient" } }), { status: 503 });
      }
      return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/ok` }), { status: 200 });
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  // Attempt 1: tok_a & tok_c succeed, tok_b fails transiently
  const res1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_research_1" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body1 = await res1.json();
  assert.equal(body1.status, "PARTIAL_FAILURE");
  assert.equal(body1.fcmAcceptedCount, 2);
  assert.equal(body1.fcmFailedCount, 1);
  assert.equal(body1.invalidTokensCleanedCount, 0);

  // Verify transient 503 did NOT delete tok_b, and inbox checkpoint saved sentTokenIds = [tok_a, tok_c]
  assert.equal(state.tokensByUid.get("stu_multi").length, 3);
  const inboxDoc = state.inboxDocs.get(`${DOC_ROOT}/users/stu_multi/notifications/pub_research_1`);
  assert.equal(inboxDoc.fields.pushDispatchStatus.stringValue, "PARTIAL");
  assert.deepEqual(
    inboxDoc.fields.sentTokenIds.arrayValue.values.map((v) => v.stringValue).sort(),
    ["tok_a", "tok_c"]
  );

  // Attempt 2: Admin retries once tok_b recovers -> MUST send ONLY to tok_b!
  failToken2 = false;
  state.telemetry.fcmSentByToken.length = 0;
  state.campaigns.get("pub_research_1").fields.status = { stringValue: "QUEUED" };

  const res2 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_research_1", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body2 = await res2.json();
  assert.equal(body2.status, "ACCEPTED_BY_FCM");
  assert.equal(body2.fcmAcceptedCount, 3);
  assert.equal(body2.fcmFailedCount, 0);
  assert.deepEqual(state.telemetry.fcmSentByToken, ["fcm_token_multi_device_B_1234567890"]);
});

test("Task 2 & 3: Mid-user budget interruption across multiple tokens pauses safely and continues remaining tokens without duplication", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_heavy", role: "STUDENT", semesterOrYear: 3, isActive: true },
      { uid: "stu_next", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_heavy: [
        { tokenId: "tok_1", token: "fcm_token_heavy_device_1_1234567890" },
        { tokenId: "tok_2", token: "fcm_token_heavy_device_2_1234567890" },
        { tokenId: "tok_3", token: "fcm_token_heavy_device_3_1234567890" },
        { tokenId: "tok_4", token: "fcm_token_heavy_device_4_1234567890" }
      ],
      stu_next: [
        { tokenId: "tok_n1", token: "fcm_token_next_device_1_1234567890" }
      ]
    },
    campaigns: {
      pub_mid_user_split: makeCampaignDoc("pub_mid_user_split", {
        targetSemesters: [3]
      })
    }
  });

  // With maxSubrequestsPerInvocation = 14 & reserved = 4 (10 usable):
  // Caller GET (1) + Camp GET (2) + Lock PATCH (3) + Users GET (4) + batchGetSettings (5)
  // + batchGetInboxes (6) + commitInboxes (7) + GET stu_heavy tokens (8)
  // Leaves 10 - 8 = 2 usable FCM sends on stu_heavy on Batch 1 while preserving
  // inbox checkpoint flush + token cleanup + 2 final PATCH attempts!
  let nowMs = Date.parse("2026-11-28T04:00:00Z");
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => nowMs,
    maxSubrequestsPerInvocation: 14,
    maxFcmConcurrency: 1,
    fetchImpl
  });

  const res1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_mid_user_split" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body1 = await res1.json();
  assert.equal(body1.hasMore, true);
  assert.equal(body1.status, "QUEUED");
  assert.equal(body1.fcmAcceptedCount, 2);
  assert.ok(body1.subrequestsUsed <= 14);

  // Batch 2 continues stu_heavy remaining 2 tokens, pauses before stu_next (budget=13), Batch 3 finishes stu_next
  const handlerBatch2 = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => nowMs + 2000,
    maxSubrequestsPerInvocation: 20,
    maxFcmConcurrency: 2,
    fetchImpl
  });

  const res2 = await handlerBatch2.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_mid_user_split", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body2 = await res2.json();
  assert.equal(body2.completed, true);
  assert.equal(body2.hasMore, false);
  assert.equal(body2.status, "ACCEPTED_BY_FCM");
  assert.equal(body2.fcmAcceptedCount, 5);
  assert.equal(body2.fcmFailedCount, 0);

  // Verify every token was sent EXACTLY once across the entire multi-batch run
  assert.equal(state.telemetry.fcmSentByUid.get("stu_heavy"), 4);
  assert.equal(state.telemetry.fcmSentByUid.get("stu_next"), 1);
  assert.equal(new Set(state.telemetry.fcmSentByToken).size, 5);
  assert.equal(state.telemetry.fcmSentByToken.length, 5);
});

test("Task 5: Zero recipients NEVER marks ACCEPTED_BY_FCM (reports FAILED + NO_ELIGIBLE_RECIPIENTS)", async () => {
  const { fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 1, isActive: true }
    ],
    campaigns: {
      pub_book_empty: makeCampaignDoc("pub_book_empty", { targetSemesters: [7] })
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_book_empty" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body = await res.json();
  assert.equal(res.status, 200);
  assert.notEqual(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.status, "FAILED");
  assert.equal(body.deliveryOutcome, "NO_ELIGIBLE_RECIPIENTS");
  assert.equal(body.targetUserCount, 0);
  assert.equal(body.inboxWrittenCount, 0);
  assert.equal(body.fcmAcceptedCount, 0);
});

test("Task 5: Zero active tokens writes inbox docs, NEVER marks ACCEPTED_BY_FCM, and distinguishes NO_ACTIVE_TOKENS; recovers on retry once token is added", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_no_tok_1", role: "STUDENT", semesterOrYear: 3, isActive: true },
      { uid: "stu_no_tok_2", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {},
    campaigns: {
      pub_book_notokens: makeCampaignDoc("pub_book_notokens", { targetSemesters: [3] })
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_book_notokens" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body1 = await res1.json();
  assert.equal(res1.status, 200);
  assert.notEqual(body1.status, "ACCEPTED_BY_FCM");
  assert.equal(body1.status, "PARTIAL_FAILURE");
  assert.equal(body1.deliveryOutcome, "NO_ACTIVE_TOKENS");
  assert.equal(body1.targetUserCount, 2);
  assert.equal(body1.inboxWrittenCount, 2);
  assert.equal(body1.fcmAcceptedCount, 0);

  // User 1 later registers device token and admin retries -> re-checks NO_TOKENS and succeeds!
  state.tokensByUid.set("stu_no_tok_1", [
    { tokenId: "tok_new_1", token: "fcm_token_newly_registered_1234567890" }
  ]);
  state.campaigns.get("pub_book_notokens").fields.status = { stringValue: "QUEUED" };

  const res2 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_book_notokens", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  const body2 = await res2.json();
  assert.equal(body2.status, "ACCEPTED_BY_FCM");
  assert.equal(body2.fcmAcceptedCount, 1);
  assert.equal(body2.fcmFailedCount, 0);
});

test("Task 4: Active PROCESSING (<90s) deduplicates, stale PROCESSING (>=90s) recovers from saved cursor without duplicate FCM sends, and 412 lock race deduplicates", async () => {
  const baseTime = Date.parse("2026-11-28T03:00:00Z");
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 4, isActive: true },
      { uid: "stu_2", role: "STUDENT", semesterOrYear: 4, isActive: true },
      { uid: "stu_3", role: "STUDENT", semesterOrYear: 4, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "t1", token: "fcm_token_stale_test_user1_1234567890" }],
      stu_2: [{ tokenId: "t2", token: "fcm_token_stale_test_user2_1234567890" }],
      stu_3: [{ tokenId: "t3", token: "fcm_token_stale_test_user3_1234567890" }]
    },
    campaigns: {
      pub_stale_1: makeCampaignDoc("pub_stale_1", {
        status: "PROCESSING",
        targetSemesters: [4],
        updatedAt: new Date(baseTime - 30_000).toISOString(), // 30s < 90s active
        targetUserCount: 3,
        inboxWrittenCount: 3,
        fcmAcceptedCount: 1,
        hasMoreRecipients: true,
        continuationLastUid: "stu_1",
        attemptCount: 1,
        batchCount: 1
      })
    }
  });

  // Pre-seed stu_1 already delivered before crash
  state.inboxDocs.set(`${DOC_ROOT}/users/stu_1/notifications/pub_stale_1`, {
    name: `${DOC_ROOT}/users/stu_1/notifications/pub_stale_1`,
    fields: {
      id: { stringValue: "pub_stale_1" },
      pushDispatchStatus: { stringValue: "ACCEPTED" },
      sentTokenIds: { arrayValue: { values: [{ stringValue: "t1" }] } }
    }
  });

  let currentNowMs = baseTime;
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => currentNowMs,
    fetchImpl
  });

  // 1. Active PROCESSING (30s < 90s) -> HTTP 202 deduplicated
  const activeRes = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_stale_1" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(activeRes.status, 202);
  const activeBody = await activeRes.json();
  assert.equal(activeBody.deduplicated, true);
  assert.equal(activeBody.status, "PROCESSING");
  assert.equal(state.telemetry.fcmSentByToken.length, 0);

  // 2. Advance clock past 90s threshold -> stale recovery resumes from stu_1, skipping stu_1 & sending ONLY stu_2 + stu_3
  currentNowMs = baseTime + 65_000; // 95s elapsed since updatedAt
  const recoverRes = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_stale_1", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(recoverRes.status, 200);
  const recoverBody = await recoverRes.json();
  assert.equal(recoverBody.status, "ACCEPTED_BY_FCM");
  assert.equal(recoverBody.fcmAcceptedCount, 3);
  assert.equal(recoverBody.attemptCount, 2);
  assert.equal(state.telemetry.fcmSentByUid.get("stu_1") || 0, 0);
  assert.equal(state.telemetry.fcmSentByUid.get("stu_2"), 1);
  assert.equal(state.telemetry.fcmSentByUid.get("stu_3"), 1);

  // 3. Optimistic lock 412 race returns 202 deduplicated without double execution
  const raceEnv = createMockFirebaseEnvironment({
    users: [{ uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true }],
    campaigns: { pub_race: makeCampaignDoc("pub_race") },
    simulateLockRaceOnCall: true
  });
  const raceHandler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl: raceEnv.fetchImpl
  });
  const raceRes = await raceHandler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_race" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(raceRes.status, 202);
  const raceBody = await raceRes.json();
  assert.equal(raceBody.deduplicated, true);
  assert.equal(raceBody.status, "PROCESSING");
});

test("Idempotency: already ACCEPTED_BY_FCM campaign is skipped without scanning users or resending FCM", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_valid_device_1234567890" }]
    },
    campaigns: {
      pub_book_done: makeCampaignDoc("pub_book_done", {
        status: "ACCEPTED_BY_FCM",
        deliveryOutcome: "ACCEPTED_BY_FCM",
        targetUserCount: 5,
        inboxWrittenCount: 5,
        fcmAcceptedCount: 4
      })
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_book_done", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.deduplicated, true);
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(state.telemetry.fcmSentByToken.length, 0);
  assert.equal(state.telemetry.settingsBatchGetUids.length, 0);
});

// -----------------------------------------------------------------------------
// PHASE 3 RELIABILITY TESTS
// -----------------------------------------------------------------------------

test("Phase 3: Persistent Firestore 503 on final campaign PATCH retries once, NEVER returns HTTP 200, and returns retryable HTTP 503", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_phase3_patch503_1234567890" }]
    },
    campaigns: {
      pub_patch_fail_503: makeCampaignDoc("pub_patch_fail_503", { targetSemesters: [3] })
    },
    campaignPatchResponder: ({ isLockPatch }) => {
      if (!isLockPatch) {
        return new Response(JSON.stringify({ error: { code: 503, message: "Firestore backend unavailable" } }), { status: 503 });
      }
      return null;
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => Date.parse("2026-12-05T10:00:00Z"),
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_patch_fail_503" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  // Must NEVER return HTTP 200 when final Firestore status PATCH fails
  assert.equal(res.status, 503);
  const body = await res.json();
  assert.equal(body.ok, false);
  assert.equal(body.completed, false);
  assert.equal(body.finalizationFailed, true);
  assert.equal(body.retryable, true);
  assert.equal(body.status, "PROCESSING");
  assert.equal(body.attemptedStatus, "ACCEPTED_BY_FCM");
  assert.equal(body.deliveryOutcome, "FINALIZATION_FAILED");
  assert.equal(body.fcmAcceptedCount, 1);
  assert.match(body.error, /Firestore HTTP 503/);
  // Verify bounded 1-retry occurred (2 total final PATCH attempts)
  assert.equal(state.telemetry.campaignFinalPatchAttempts, 2);
  // Firestore campaign remains PROCESSING because final PATCH failed
  assert.equal(state.campaigns.get("pub_patch_fail_503").fields.status.stringValue, "PROCESSING");
  // Inbox checkpoint was durably persisted before final PATCH failed (prevents duplicate sends on recovery)
  const inboxDoc = state.inboxDocs.get(`${DOC_ROOT}/users/stu_1/notifications/pub_patch_fail_503`);
  assert.equal(inboxDoc.fields.pushDispatchStatus.stringValue, "ACCEPTED");
});

test("Phase 3: Single transient 503 on final campaign PATCH recovers via bounded 1-retry and returns HTTP 200", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_phase3_retry_ok_1234567890" }]
    },
    campaigns: {
      pub_patch_retry_ok: makeCampaignDoc("pub_patch_retry_ok", { targetSemesters: [3] })
    },
    campaignPatchResponder: ({ isLockPatch, attemptNumber }) => {
      if (!isLockPatch && attemptNumber === 1) {
        return new Response("Service Unavailable", { status: 503 });
      }
      return null;
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_patch_retry_ok" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.ok, true);
  assert.equal(body.completed, true);
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.fcmAcceptedCount, 1);
  assert.equal(state.telemetry.campaignFinalPatchAttempts, 2);
  assert.equal(state.campaigns.get("pub_patch_retry_ok").fields.status.stringValue, "ACCEPTED_BY_FCM");
});

test("Phase 3: Non-retryable Firestore 403 on final campaign PATCH does not retry, NEVER returns HTTP 200, and returns HTTP 502", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_phase3_patch403_1234567890" }]
    },
    campaigns: {
      pub_patch_fail_403: makeCampaignDoc("pub_patch_fail_403", { targetSemesters: [3] })
    },
    campaignPatchResponder: ({ isLockPatch }) => {
      if (!isLockPatch) {
        return new Response(JSON.stringify({ error: { code: 403, message: "PERMISSION_DENIED" } }), { status: 403 });
      }
      return null;
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_patch_fail_403" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 502);
  const body = await res.json();
  assert.equal(body.ok, false);
  assert.equal(body.finalizationFailed, true);
  assert.equal(body.retryable, false);
  assert.equal(body.status, "PROCESSING");
  assert.equal(body.attemptedStatus, "ACCEPTED_BY_FCM");
  assert.equal(state.telemetry.campaignFinalPatchAttempts, 1);
});

test("Phase 3: Zero-recipient campaign final PATCH failure returns HTTP 503 (never 200) and recovers cleanly on stale retry", async () => {
  let failFinalPatch = true;
  const baseTime = Date.parse("2026-12-05T11:00:00Z");
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_sem1", role: "STUDENT", semesterOrYear: 1, isActive: true }
    ],
    campaigns: {
      pub_zero_patch_fail: makeCampaignDoc("pub_zero_patch_fail", {
        category: "NEW_PYQ_PAPER",
        targetSemesters: [6]
      })
    },
    campaignPatchResponder: ({ isLockPatch }) => {
      if (!isLockPatch && failFinalPatch) {
        return new Response("Backend Error", { status: 503 });
      }
      return null;
    }
  });

  let nowMs = baseTime;
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => nowMs,
    fetchImpl
  });

  // Attempt 1: 0 recipients found, but final PATCH fails -> HTTP 503, Firestore stays PROCESSING (0/0/0/0)
  const res1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_zero_patch_fail" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res1.status, 503);
  const body1 = await res1.json();
  assert.equal(body1.finalizationFailed, true);
  assert.equal(body1.retryable, true);
  assert.equal(body1.attemptedStatus, "FAILED");
  assert.equal(body1.targetUserCount, 0);
  assert.equal(state.campaigns.get("pub_zero_patch_fail").fields.status.stringValue, "PROCESSING");

  // Attempt 2: >90s later Firestore recovers -> stale PROCESSING recovery transitions cleanly to FAILED/NO_ELIGIBLE_RECIPIENTS
  failFinalPatch = false;
  nowMs = baseTime + 95_000;
  const res2 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_zero_patch_fail", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res2.status, 200);
  const body2 = await res2.json();
  assert.equal(body2.status, "FAILED");
  assert.equal(body2.deliveryOutcome, "NO_ELIGIBLE_RECIPIENTS");
  assert.equal(body2.attemptCount, 2);
  assert.equal(state.campaigns.get("pub_zero_patch_fail").fields.status.stringValue, "FAILED");
});

test("Phase 3: Transient network failures during dispatch and error-recovery PATCH are handled without misleading HTTP 200", async () => {
  // Subcase A: listUsersPage throws network error, error-recovery PATCH succeeds -> Firestore cleanly leaves PROCESSING
  const envA = createMockFirebaseEnvironment({
    users: [{ uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true }],
    campaigns: {
      pub_net_err_a: makeCampaignDoc("pub_net_err_a", { targetSemesters: [3] })
    },
    usersListResponder: () => {
      throw new TypeError("fetch failed: ECONNRESET");
    }
  });
  const handlerA = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl: envA.fetchImpl
  });

  const resA = await handlerA.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_net_err_a" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(resA.status, 200);
  const bodyA = await resA.json();
  assert.equal(bodyA.ok, false);
  assert.equal(bodyA.status, "FAILED");
  assert.match(bodyA.error, /ECONNRESET/);
  assert.equal(envA.state.campaigns.get("pub_net_err_a").fields.status.stringValue, "FAILED");

  // Subcase B: listUsersPage throws AND error-recovery PATCH also throws -> returns HTTP 503 (never 200)
  const envB = createMockFirebaseEnvironment({
    users: [{ uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true }],
    campaigns: {
      pub_net_err_b: makeCampaignDoc("pub_net_err_b", { targetSemesters: [3] })
    },
    usersListResponder: () => {
      throw new TypeError("fetch failed: upstream timeout");
    },
    campaignPatchResponder: ({ isLockPatch }) => {
      if (!isLockPatch) {
        throw new TypeError("fetch failed: socket hang up");
      }
      return null;
    }
  });
  const handlerB = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl: envB.fetchImpl
  });

  const resB = await handlerB.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_net_err_b" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(resB.status, 503);
  const bodyB = await resB.json();
  assert.equal(bodyB.ok, false);
  assert.equal(bodyB.finalizationFailed, true);
  assert.equal(bodyB.retryable, true);
  assert.equal(bodyB.status, "PROCESSING");
  assert.equal(bodyB.attemptedStatus, "FAILED");

  // Subcase C: Pre-lock network error on campaign GET returns retryable HTTP 503 cleanly
  const envC = createMockFirebaseEnvironment({
    users: [{ uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true }],
    campaigns: {
      pub_net_err_c: makeCampaignDoc("pub_net_err_c")
    },
    campaignGetResponder: () => {
      throw new TypeError("fetch failed: DNS error");
    }
  });
  const handlerC = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl: envC.fetchImpl
  });
  const resC = await handlerC.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_net_err_c" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(resC.status, 503);
  const bodyC = await resC.json();
  assert.equal(bodyC.ok, false);
  assert.equal(bodyC.retryable, true);
  assert.equal(bodyC.status, "FIRESTORE_ERROR");
});

test("Phase 3: Transient Firestore 503 on listActiveUserFcmTokens reports TOKEN_LOOKUP_FAILED instead of NO_ACTIVE_TOKENS and recovers on retry", async () => {
  let failTokenLookup = true;
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_phase3_toklookup_1234567890" }]
    },
    campaigns: {
      pub_tok_lookup_fail: makeCampaignDoc("pub_tok_lookup_fail", { targetSemesters: [3] })
    },
    fcmTokensResponder: () => {
      if (failTokenLookup) {
        return new Response("Unavailable", { status: 503 });
      }
      return null;
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_tok_lookup_fail" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res1.status, 200);
  const body1 = await res1.json();
  assert.equal(body1.status, "PARTIAL_FAILURE");
  assert.equal(body1.deliveryOutcome, "TOKEN_LOOKUP_FAILED");
  assert.equal(body1.inboxWrittenCount, 1);
  assert.equal(body1.fcmAcceptedCount, 0);
  // Inbox must stay PENDING (never falsely marked NO_TOKENS)
  const inboxDoc = state.inboxDocs.get(`${DOC_ROOT}/users/stu_1/notifications/pub_tok_lookup_fail`);
  assert.equal(inboxDoc.fields.pushDispatchStatus.stringValue, "PENDING");

  // Retry once Firestore recovers -> sends push cleanly without duplicating inbox doc
  failTokenLookup = false;
  const res2 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_tok_lookup_fail", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res2.status, 200);
  const body2 = await res2.json();
  assert.equal(body2.status, "ACCEPTED_BY_FCM");
  assert.equal(body2.fcmAcceptedCount, 1);
  assert.equal(state.telemetry.fcmSentByUid.get("stu_1"), 1);
});

test("Phase 3: First-attempt stale PROCESSING (attemptCount=1, 0/0/0/0) recovers safely without duplicate FCM and self-heals prior checkpoint counts", async () => {
  const baseTime = Date.parse("2026-12-05T12:00:00Z");
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 4, isActive: true },
      { uid: "stu_2", role: "STUDENT", semesterOrYear: 4, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_first_attempt_u1_1234567890" }],
      stu_2: [{ tokenId: "tok_2", token: "fcm_token_first_attempt_u2_1234567890" }]
    },
    campaigns: {
      pub_first_attempt_stuck: makeCampaignDoc("pub_first_attempt_stuck", {
        category: "NEW_PYQ_PAPER",
        status: "PROCESSING",
        targetSemesters: [4],
        attemptCount: 1,
        batchCount: 1,
        targetUserCount: 0,
        inboxWrittenCount: 0,
        fcmAcceptedCount: 0,
        fcmFailedCount: 0,
        hasMoreRecipients: false,
        updatedAt: new Date(baseTime - 120_000).toISOString() // 120s stale
      })
    }
  });

  // Simulate attempt 1 having already delivered & checkpointed stu_1 before crashing prior to campaign PATCH
  state.inboxDocs.set(`${DOC_ROOT}/users/stu_1/notifications/pub_first_attempt_stuck`, {
    name: `${DOC_ROOT}/users/stu_1/notifications/pub_first_attempt_stuck`,
    fields: {
      id: { stringValue: "pub_first_attempt_stuck" },
      pushDispatchStatus: { stringValue: "ACCEPTED" },
      sentTokenIds: { arrayValue: { values: [{ stringValue: "tok_1" }] } }
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => baseTime,
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_first_attempt_stuck", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.completed, true);
  assert.equal(body.hasMore, false);
  assert.equal(body.attemptCount, 2);
  // Self-healed counts include both stu_1 (from prior checkpoint) and stu_2 (delivered on recovery)
  assert.equal(body.targetUserCount, 2);
  assert.equal(body.inboxWrittenCount, 2);
  assert.equal(body.fcmAcceptedCount, 2);
  assert.equal(body.fcmFailedCount, 0);
  // Zero duplicate FCM sends to stu_1; exactly 1 send to stu_2
  assert.equal(state.telemetry.fcmSentByUid.get("stu_1") || 0, 0);
  assert.equal(state.telemetry.fcmSentByUid.get("stu_2"), 1);
  assert.equal(state.campaigns.get("pub_first_attempt_stuck").fields.status.stringValue, "ACCEPTED_BY_FCM");
});

test("Phase 3: Finalization budget reserve guarantees final PATCH runs even when flush encounters commit errors, and diagnostic logs redact credentials", async () => {
  const capturedLogs = [];
  const origError = console.error;
  const origWarn = console.warn;
  const origLog = console.log;
  console.error = (...args) => capturedLogs.push(args.join(" "));
  console.warn = (...args) => capturedLogs.push(args.join(" "));
  console.log = (...args) => capturedLogs.push(args.join(" "));

  try {
    const { state, fetchImpl } = createMockFirebaseEnvironment({
      users: [
        { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
        { uid: "stu_1", role: "STUDENT", semesterOrYear: 3, isActive: true }
      ],
      tokensByUid: {
        stu_1: [{ tokenId: "tok_1", token: "fcm_token_phase3_redact_1234567890" }]
      },
      campaigns: {
        pub_flush_err_redact: makeCampaignDoc("pub_flush_err_redact", { targetSemesters: [3] })
      },
      commitResponder: ({ writes }) => {
        // Fail only checkpoint flush writes (exists === true) with a simulated secret-bearing error message
        if (writes.some((w) => w.currentDocument?.exists === true)) {
          throw new Error(
            'Upstream rejected Bearer eyJhbGciOiJSUzI1NiJ9.secret.sig with access_token="ya29.supersecret" and assertion=header.payload.sig'
          );
        }
        return null;
      }
    });

    const handler = createPushNotificationHandler({
      verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
      getServiceAccessTokenImpl: async () => "mock-sa-token",
      maxSubrequestsPerInvocation: 14,
      fetchImpl
    });

    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer super-secret-admin-jwt" },
        body: JSON.stringify({ campaignId: "pub_flush_err_redact" })
      }),
      { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );

    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.status, "PARTIAL_FAILURE");
    assert.equal(body.fcmDeliveryStatus, "ACCEPTED_BY_FCM");
    assert.equal(body.inboxPersistenceStatus, "PARTIAL");
    assert.equal(body.inboxUpdateFailedCount, 1);
    assert.ok((body.lastError || "").length > 0, "Expected non-empty redacted lastError on checkpoint flush failure");
    assert.equal(body.lastError.includes("eyJhbGciOiJSUzI1NiJ9"), false);
    assert.equal(body.lastError.includes("ya29.supersecret"), false);
    assert.equal(body.lastError.includes("header.payload.sig"), false);
    assert.ok(body.subrequestsUsed <= 14);
    assert.equal(state.campaigns.get("pub_flush_err_redact").fields.status.stringValue, "PARTIAL_FAILURE");
    assert.equal(state.campaigns.get("pub_flush_err_redact").fields.fcmDeliveryStatus.stringValue, "ACCEPTED_BY_FCM");
    assert.equal(state.campaigns.get("pub_flush_err_redact").fields.inboxPersistenceStatus.stringValue, "PARTIAL");

    // Verify structured diagnostic logs were emitted and contain zero raw credentials/tokens
    const allLogs = capturedLogs.join("\n");
    assert.ok(allLogs.includes("[PushWorker]"), "Expected structured [PushWorker] diagnostic logs");
    assert.ok(allLogs.includes("campaign_flush_warning"), "Expected flush warning log event");
    assert.ok(allLogs.includes("campaign_finalized"), "Expected finalization log event");
    assert.equal(allLogs.includes("eyJhbGciOiJSUzI1NiJ9"), false, "Must never log Bearer tokens");
    assert.equal(allLogs.includes("ya29.supersecret"), false, "Must never log access_token values");
    assert.equal(allLogs.includes("header.payload.sig"), false, "Must never log JWT assertion values");
    assert.equal(allLogs.includes("super-secret-admin-jwt"), false, "Must never log caller ID token");
  } finally {
    console.error = origError;
    console.warn = origWarn;
    console.log = origLog;
  }
});

// =============================================================================
// PHASE 4B REGRESSION TESTS (FINALIZATION BUDGET, SEMESTER TARGETING, REVISION)
// =============================================================================

test("Phase 4B: GET /health exposes non-secret revision v3-phase4d and never leaks credentials", async () => {
  const fakeServiceAccount = JSON.stringify({
    client_email: "firebase-adminsdk-secret@nursing-library-79f9f.iam.gserviceaccount.com",
    private_key: "-----BEGIN PRIVATE KEY-----\nSUPER_SECRET_KEY_MATERIAL\n-----END PRIVATE KEY-----"
  });
  const handler = createPushNotificationHandler();
  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/health", {
      method: "GET"
    }),
    {
      FIREBASE_PROJECT_ID: PROJECT_ID,
      FIREBASE_SERVICE_ACCOUNT_JSON: fakeServiceAccount
    }
  );
  assert.equal(res.status, 200);
  const rawText = await res.text();
  const body = JSON.parse(rawText);
  assert.equal(body.status, "healthy");
  assert.equal(body.revision, "v3-phase4d");
  assert.equal(body.configured, true);
  assert.equal(body.project, PROJECT_ID);
  assert.equal(body.subrequestBudget, 40);
  assert.equal(body.freePlanSubrequestCap, 50);
  assert.equal(rawText.includes("SUPER_SECRET_KEY_MATERIAL"), false);
  assert.equal(rawText.includes("firebase-adminsdk-secret"), false);
  assert.equal(rawText.includes("private_key"), false);
});

test("Phase 4B: Tight subrequest budget preserves inbox checkpoint, cleans invalid tokens, and retries transient final PATCH 503 within cap", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_tight", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_tight: [
        { tokenId: "tok_ok_1", token: "fcm_token_phase4b_ok_1_1234567890" },
        { tokenId: "tok_bad_2", token: "fcm_token_phase4b_bad_2_1234567890" },
        { tokenId: "tok_rem_3", token: "fcm_token_phase4b_rem_3_1234567890" }
      ]
    },
    campaigns: {
      pub_p4b_tight_retry: makeCampaignDoc("pub_p4b_tight_retry", {
        targetSemesters: [3]
      })
    },
    fcmResponder: ({ token }) => {
      if (token.includes("bad_2")) {
        return new Response(
          JSON.stringify({
            error: {
              code: 404,
              status: "NOT_FOUND",
              message: "Requested entity was not found.",
              details: [{ errorCode: "UNREGISTERED" }]
            }
          }),
          { status: 404 }
        );
      }
      return new Response(JSON.stringify({ name: "projects/nursing-library-79f9f/messages/ok" }), { status: 200 });
    },
    campaignPatchResponder: ({ isLockPatch, attemptNumber }) => {
      if (!isLockPatch && attemptNumber === 1) {
        return new Response(JSON.stringify({ error: { code: 503, message: "Firestore transient outage" } }), {
          status: 503
        });
      }
      return null;
    }
  });

  // Budget = 14 with RESERVED_FINALIZATION_SUBREQUESTS = 4 & FINALIZATION_PATCH_RESERVE = 2:
  // Pre-FCM = 8 -> availableForFcm = (14 - 8) - 4 = 2 sends (tok_ok_1 + tok_bad_2).
  // Remaining = 4 -> inbox checkpoint (1) + invalid token delete (1) + PATCH attempt 1 (503) + PATCH retry attempt 2 (200) = 4!
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    maxSubrequestsPerInvocation: 14,
    maxFcmConcurrency: 1,
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_p4b_tight_retry" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(state.telemetry.campaignFinalPatchAttempts, 2, "Must execute bounded 1-retry on transient 503");
  assert.equal(body.subrequestsUsed, 14, "Exact tight budget utilized without overrun");
  assert.ok(body.subrequestsUsed <= body.subrequestBudget);
  assert.equal(body.hasMore, true);
  assert.equal(body.completed, false);
  assert.equal(body.status, "PARTIAL_FAILURE");
  assert.equal(body.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");
  assert.equal(body.fcmAcceptedCount, 1);
  assert.equal(body.fcmFailedCount, 1);
  assert.equal(body.invalidTokensCleanedCount, 1, "Invalid token cleanup must complete inside reserved budget");
  assert.equal(state.telemetry.deletedTokenPaths.length, 1);

  // Verify inbox checkpoint persisted sentTokenIds so continuation does NOT re-send tok_ok_1
  const inboxDoc = state.inboxDocs.get(`${DOC_ROOT}/users/stu_tight/notifications/pub_p4b_tight_retry`);
  assert.ok(inboxDoc);
  assert.equal(inboxDoc.fields.pushDispatchStatus.stringValue, "PARTIAL");
  const persistedSentIds = inboxDoc.fields.sentTokenIds.arrayValue.values.map((v) => v.stringValue);
  assert.deepEqual(persistedSentIds, ["tok_ok_1"]);
});

test("Phase 4B: Permanent final PATCH failure under tight budget does not retry, returns HTTP 502 (never 200), and respects budget cap", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 2, isActive: true }
    ],
    tokensByUid: {
      stu_1: [
        { tokenId: "tok_1", token: "fcm_token_phase4b_perm_1_1234567890" },
        { tokenId: "tok_2", token: "fcm_token_phase4b_perm_2_1234567890" },
        { tokenId: "tok_3", token: "fcm_token_phase4b_perm_3_1234567890" }
      ]
    },
    campaigns: {
      pub_p4b_perm_patch: makeCampaignDoc("pub_p4b_perm_patch", { targetSemesters: [2] })
    },
    campaignPatchResponder: ({ isLockPatch }) => {
      if (!isLockPatch) {
        return new Response(JSON.stringify({ error: { code: 403, message: "PERMISSION_DENIED" } }), {
          status: 403
        });
      }
      return null;
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    maxSubrequestsPerInvocation: 14,
    maxFcmConcurrency: 1,
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_p4b_perm_patch" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 502);
  const body = await res.json();
  assert.equal(body.ok, false);
  assert.equal(body.completed, false);
  assert.equal(body.finalizationFailed, true);
  assert.equal(body.retryable, false);
  assert.equal(body.status, "PROCESSING");
  assert.equal(body.deliveryOutcome, "FINALIZATION_FAILED");
  assert.equal(state.telemetry.campaignFinalPatchAttempts, 1, "Permanent 403 must not retry");
  assert.ok(body.subrequestsUsed <= 14);
});

test("Phase 4B: Active (<90s) PROCESSING deduplicates with HTTP 202 and stale (>=90s) PROCESSING recovers even with transient final PATCH 503", async () => {
  const lockedIso = "2026-12-05T10:00:00.000Z";
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 4, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_phase4b_lock_1_1234567890" }]
    },
    campaigns: {
      pub_p4b_lock_recovery: makeCampaignDoc("pub_p4b_lock_recovery", {
        status: "PROCESSING",
        targetSemesters: [4],
        attemptCount: 1,
        batchCount: 1,
        updatedAt: lockedIso
      })
    },
    campaignPatchResponder: ({ isLockPatch, attemptNumber }) => {
      if (!isLockPatch && attemptNumber === 1) {
        return new Response("Transient 503", { status: 503 });
      }
      return null;
    }
  });

  // 1. Active lock (45s < 90s) -> HTTP 202 deduplicated
  const activeHandler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => Date.parse(lockedIso) + 45_000,
    fetchImpl
  });

  const activeRes = await activeHandler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_p4b_lock_recovery", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(activeRes.status, 202);
  const activeBody = await activeRes.json();
  assert.equal(activeBody.deduplicated, true);
  assert.equal(activeBody.completed, false);
  assert.equal(activeBody.status, "PROCESSING");
  assert.equal(state.telemetry.fcmSentByToken.length, 0);

  // 2. Stale lock (95s >= 90s) -> recovers, survives transient final PATCH 503 via retry, reaches ACCEPTED_BY_FCM
  const staleHandler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => Date.parse(lockedIso) + 95_000,
    fetchImpl
  });

  const staleRes = await staleHandler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_p4b_lock_recovery", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(staleRes.status, 200);
  const staleBody = await staleRes.json();
  assert.equal(staleBody.completed, true);
  assert.equal(staleBody.hasMore, false);
  assert.equal(staleBody.status, "ACCEPTED_BY_FCM");
  assert.equal(staleBody.fcmAcceptedCount, 1);
  assert.equal(state.telemetry.campaignFinalPatchAttempts, 2);
});

test("Phase 4B: Strict Semester 1-8 targeting excludes missing/malformed semesterOrYear instead of defaulting to Semester 1", async () => {
  // 1. Direct pre-filter checks for malformed values
  const sem1Campaign = {
    category: "NEW_PYQ_PAPER",
    audienceType: "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS",
    targetSemesters: [1]
  };
  for (const invalidVal of [null, undefined, 0, -1, 9, 1.5, NaN, "", "1", "Semester 1", true, false]) {
    assert.equal(
      isUserPreEligibleForCampaign(
        { uid: "bad", isActive: true, semesterOrYear: invalidVal },
        "STUDENT",
        sem1Campaign
      ),
      false,
      `Expected invalid semesterOrYear=${String(invalidVal)} to fail closed`
    );
  }
  for (let sem = 1; sem <= 8; sem++) {
    assert.equal(
      isUserPreEligibleForCampaign(
        { uid: `valid_${sem}`, isActive: true, semesterOrYear: sem },
        "STUDENT",
        { category: "NEW_PYQ_PAPER", audienceType: "SELECTED_SEMESTER_STUDENTS", targetSemesters: [sem] }
      ),
      true,
      `Expected valid Semester ${sem} student to match`
    );
  }

  // 2. End-to-end dispatch across valid Sem 1..8 students, teachers, and malformed/missing student docs
  const users = [
    { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
    ...Array.from({ length: 8 }, (_, idx) => ({
      uid: `stu_sem_${idx + 1}`,
      role: "STUDENT",
      semesterOrYear: idx + 1,
      isActive: true
    })),
    { uid: "stu_missing", role: "STUDENT", omitSemester: true, isActive: true },
    { uid: "stu_null", role: "STUDENT", rawSemesterField: { nullValue: null }, isActive: true },
    { uid: "stu_zero", role: "STUDENT", rawSemesterField: { integerValue: "0" }, isActive: true },
    { uid: "stu_neg", role: "STUDENT", rawSemesterField: { integerValue: "-1" }, isActive: true },
    { uid: "stu_nine", role: "STUDENT", rawSemesterField: { integerValue: "9" }, isActive: true },
    { uid: "stu_float", role: "STUDENT", rawSemesterField: { doubleValue: 1.5 }, isActive: true },
    { uid: "stu_str_1", role: "STUDENT", rawSemesterField: { stringValue: "1" }, isActive: true },
    { uid: "stu_str_text", role: "STUDENT", rawSemesterField: { stringValue: "Semester 1" }, isActive: true },
    { uid: "stu_bool", role: "STUDENT", rawSemesterField: { booleanValue: true }, isActive: true },
    { uid: "teacher_sem1", role: "TEACHER", omitSemester: true, isActive: true },
    { uid: "teacher_sem2", role: "TEACHER", omitSemester: true, isActive: true }
  ];

  const tokensByUid = Object.fromEntries(
    users
      .filter((u) => u.uid !== "admin_1")
      .map((u) => [u.uid, [{ tokenId: `tok_${u.uid}`, token: `fcm_token_p4b_${u.uid}_1234567890` }]])
  );

  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users,
    settingsByUid: {
      teacher_sem1: { masterEnabled: true, previousYearPapersEnabled: true, subscribedSemesters: [1] },
      teacher_sem2: { masterEnabled: true, previousYearPapersEnabled: true, subscribedSemesters: [2] }
    },
    tokensByUid,
    campaigns: {
      pub_pyq_sem1: makeCampaignDoc("pub_pyq_sem1", {
        category: "NEW_PYQ_PAPER",
        audienceType: "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS",
        targetSemesters: [1]
      }),
      pub_pyq_sem8: makeCampaignDoc("pub_pyq_sem8", {
        category: "NEW_PYQ_PAPER",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [8]
      })
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  // Semester 1 PYQ: MUST reach ONLY stu_sem_1 and teacher_sem1 (never missing/malformed students or Sem 2..8)
  const resSem1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_pyq_sem1" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(resSem1.status, 200);
  const bodySem1 = await resSem1.json();
  assert.equal(bodySem1.status, "ACCEPTED_BY_FCM");
  assert.equal(bodySem1.targetUserCount, 2);
  assert.equal(bodySem1.fcmAcceptedCount, 2);
  assert.deepEqual([...state.telemetry.fcmSentByUid.keys()].sort(), ["stu_sem_1", "teacher_sem1"]);

  // Confirm malformed/missing students were pre-filtered BEFORE settings batchGet
  for (const badUid of [
    "stu_missing",
    "stu_null",
    "stu_zero",
    "stu_neg",
    "stu_nine",
    "stu_float",
    "stu_str_1",
    "stu_str_text",
    "stu_bool"
  ]) {
    assert.equal(
      state.telemetry.settingsBatchGetUids.includes(badUid),
      false,
      `Expected ${badUid} to be pre-filtered before settings lookup`
    );
  }

  // Semester 8 PYQ: MUST reach ONLY stu_sem_8
  const resSem8 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_pyq_sem8" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(resSem8.status, 200);
  const bodySem8 = await resSem8.json();
  assert.equal(bodySem8.status, "ACCEPTED_BY_FCM");
  assert.equal(bodySem8.targetUserCount, 1);
  assert.equal(bodySem8.fcmAcceptedCount, 1);
  assert.equal(state.telemetry.fcmSentByUid.get("stu_sem_8"), 1);
});

test("Phase 4B: Semester 1 campaign with only missing/invalid students reports honest NO_ELIGIBLE_RECIPIENTS", async () => {
  const { fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_missing", role: "STUDENT", omitSemester: true, isActive: true },
      { uid: "stu_zero", role: "STUDENT", rawSemesterField: { integerValue: "0" }, isActive: true }
    ],
    tokensByUid: {
      stu_missing: [{ tokenId: "tok_m", token: "fcm_token_missing_sem_1234567890" }],
      stu_zero: [{ tokenId: "tok_z", token: "fcm_token_zero_sem_1234567890" }]
    },
    campaigns: {
      pub_sem1_none: makeCampaignDoc("pub_sem1_none", {
        category: "NEW_BOOK",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [1]
      })
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_sem1_none" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );

  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.status, "FAILED");
  assert.equal(body.deliveryOutcome, "NO_ELIGIBLE_RECIPIENTS");
  assert.equal(body.targetUserCount, 0);
  assert.equal(body.fcmAcceptedCount, 0);
  assert.equal(body.completed, true);
  assert.equal(body.hasMore, false);
});

test("Phase 4B: All-user and manual announcements remain compatible and still reach missing-semester students", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_missing", role: "STUDENT", omitSemester: true, isActive: true },
      { uid: "stu_sem_5", role: "STUDENT", semesterOrYear: 5, isActive: true },
      { uid: "teacher_1", role: "TEACHER", omitSemester: true, isActive: true }
    ],
    tokensByUid: {
      stu_missing: [{ tokenId: "tok_m", token: "fcm_token_all_missing_1234567890" }],
      stu_sem_5: [{ tokenId: "tok_5", token: "fcm_token_all_sem5_1234567890" }],
      teacher_1: [{ tokenId: "tok_t", token: "fcm_token_all_teacher_1234567890" }]
    },
    campaigns: {
      manual_all_announcement: makeCampaignDoc("manual_all_announcement", {
        category: "ANNOUNCEMENT",
        targetMode: "ALL_USERS",
        audienceType: "ALL_STUDENTS_AND_TEACHERS",
        targetSemesters: []
      }),
      manual_students_only: makeCampaignDoc("manual_students_only", {
        category: "ANNOUNCEMENT",
        targetMode: "ALL_USERS",
        audienceType: "STUDENTS_ONLY",
        targetSemesters: []
      })
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const resAll = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_all_announcement" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(resAll.status, 200);
  const bodyAll = await resAll.json();
  assert.equal(bodyAll.status, "ACCEPTED_BY_FCM");
  assert.equal(bodyAll.targetUserCount, 3);
  assert.equal(bodyAll.fcmAcceptedCount, 3);
  assert.deepEqual([...state.telemetry.fcmSentByUid.keys()].sort(), ["stu_missing", "stu_sem_5", "teacher_1"]);

  const resStudents = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_students_only" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(resStudents.status, 200);
  const bodyStudents = await resStudents.json();
  assert.equal(bodyStudents.status, "ACCEPTED_BY_FCM");
  assert.equal(bodyStudents.targetUserCount, 2);
  assert.equal(bodyStudents.fcmAcceptedCount, 2);
});

test("Phase 4B: Android Phase 4A clean continuation contract (HTTP 200 QUEUED + BATCH_CONTINUATION_REQUIRED -> completion)", async () => {
  const users = [
    { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
    ...Array.from({ length: 5 }, (_, i) => ({
      uid: `stu_cont_${String(i + 1).padStart(2, "0")}`,
      role: "STUDENT",
      semesterOrYear: 6,
      isActive: true
    }))
  ];
  const tokensByUid = Object.fromEntries(
    users
      .filter((u) => u.uid !== "admin_1")
      .map((u) => [u.uid, [{ tokenId: `tok_${u.uid}`, token: `fcm_token_cont_${u.uid}_1234567890` }]])
  );

  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users,
    tokensByUid,
    campaigns: {
      pub_p4b_cont_contract: makeCampaignDoc("pub_p4b_cont_contract", {
        category: "NEW_SYLLABUS",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [6]
      })
    }
  });

  let nowMs = Date.parse("2026-12-05T12:00:00.000Z");
  // Batch 1: budget 15 -> pre-loop(3) + page(4) + 2 users(4) = 11, pauses with 4 remaining -> flush(1) + PATCH(1) = 13 <= 15
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    nowMsImpl: () => nowMs,
    maxSubrequestsPerInvocation: 15,
    maxFcmConcurrency: 1,
    fetchImpl
  });

  const res1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "pub_p4b_cont_contract" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res1.status, 200);
  const body1 = await res1.json();
  assert.equal(body1.ok, true);
  assert.equal(body1.status, "QUEUED");
  assert.equal(body1.hasMore, true);
  assert.equal(body1.completed, false);
  assert.equal(body1.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");
  assert.ok(body1.nextCursor);
  assert.ok(body1.fcmAcceptedCount >= 1 && body1.fcmAcceptedCount < 5);
  assert.ok(body1.subrequestsUsed <= 15);

  // Batch 2..N: resume with retry=true until completed
  let lastBody = body1;
  let guard = 0;
  while (lastBody.hasMore && guard < 5) {
    guard += 1;
    nowMs += 1000;
    const resNext = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-admin-token" },
        body: JSON.stringify({ campaignId: "pub_p4b_cont_contract", retry: true })
      }),
      { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );
    assert.equal(resNext.status, 200);
    lastBody = await resNext.json();
    assert.ok(lastBody.subrequestsUsed <= 15);
  }

  assert.equal(lastBody.completed, true);
  assert.equal(lastBody.hasMore, false);
  assert.equal(lastBody.status, "ACCEPTED_BY_FCM");
  assert.equal(lastBody.deliveryOutcome, "ACCEPTED_BY_FCM");
  assert.equal(lastBody.targetUserCount, 5);
  assert.equal(lastBody.fcmAcceptedCount, 5);
  assert.equal(state.telemetry.fcmSentByToken.length, 5, "Zero duplicate FCM sends across continuation batches");
});

// ============================================================================
// PRIORITY 2A: actionUrl validation, inbox + FCM forwarding, retry & dedup
// ============================================================================

test("Priority 2A (V3): normalizeActionUrl accepts safe HTTPS URLs and rejects unsafe schemes, credentials, whitespace, and invalid hostnames", () => {
  // Valid HTTPS URLs
  assert.equal(
    normalizeActionUrl("https://example.com/notice"),
    "https://example.com/notice"
  );
  assert.equal(
    normalizeActionUrl("https://drive.google.com/file/d/1AbCdEfGhIjK/view?usp=sharing"),
    "https://drive.google.com/file/d/1AbCdEfGhIjK/view?usp=sharing"
  );
  assert.equal(
    normalizeActionUrl("https://sub.nursing-college.edu.in:8443/path?a=1&b=2#top"),
    "https://sub.nursing-college.edu.in:8443/path?a=1&b=2#top"
  );

  // Absent / non-string / too long
  assert.equal(normalizeActionUrl(undefined), null);
  assert.equal(normalizeActionUrl(null), null);
  assert.equal(normalizeActionUrl(""), null);
  assert.equal(normalizeActionUrl(12345), null);
  assert.equal(normalizeActionUrl(`https://example.com/${"a".repeat(2000)}`), null);

  // Unsafe schemes
  assert.equal(normalizeActionUrl("http://example.com/notice"), null);
  assert.equal(normalizeActionUrl("HTTPS://example.com/notice"), null);
  assert.equal(normalizeActionUrl("javascript:alert(1)"), null);
  assert.equal(normalizeActionUrl("data:text/html,<script>alert(1)</script>"), null);
  assert.equal(normalizeActionUrl("intent://example.com/notice"), null);
  assert.equal(normalizeActionUrl("file:///etc/passwd"), null);

  // Embedded credentials & backslash authority tricks
  assert.equal(normalizeActionUrl("https://user:pass@example.com/notice"), null);
  assert.equal(normalizeActionUrl("https://user@example.com/notice"), null);
  assert.equal(normalizeActionUrl("https://@example.com/notice"), null);
  assert.equal(normalizeActionUrl("https://example.com\\@evil.com/notice"), null);

  // Whitespace & control characters
  assert.equal(normalizeActionUrl(" https://example.com/notice"), null);
  assert.equal(normalizeActionUrl("https://example.com/notice "), null);
  assert.equal(normalizeActionUrl("https://example.com/my notice"), null);
  assert.equal(normalizeActionUrl("https://example.com/a\nb"), null);
  assert.equal(normalizeActionUrl("https://example.com/a\tb"), null);
  assert.equal(normalizeActionUrl("https://example.com/a\u0000b"), null);

  // Invalid hostnames / localhost / IP literals
  assert.equal(normalizeActionUrl("https://invalid/notice"), null);
  assert.equal(normalizeActionUrl("https://localhost/notice"), null);
  assert.equal(normalizeActionUrl("https://api.localhost/notice"), null);
  assert.equal(normalizeActionUrl("https://-bad.com/notice"), null);
  assert.equal(normalizeActionUrl("https://bad-.com/notice"), null);
  assert.equal(normalizeActionUrl("https://bad..com/notice"), null);
  assert.equal(normalizeActionUrl("https://.example.com/notice"), null);
  assert.equal(normalizeActionUrl("https://example.com./notice"), null);
  assert.equal(normalizeActionUrl("https://127.0.0.1/notice"), null);
  assert.equal(normalizeActionUrl("https://[::1]/notice"), null);
});

test("Priority 2A (V3): valid HTTPS actionUrl reaches inbox and FCM data payload; imageUrl is never forwarded", async () => {
  const validUrl = "https://nursing.example.org/announcements/exam-2026?sem=3";
  const camp = makeCampaignDoc("manual_action_url_ok", {
    title: "Exam Notice",
    body: "Tap to view the official circular.",
    category: "ANNOUNCEMENT",
    targetMode: "ALL_USERS",
    audienceType: "ALL_STUDENTS_AND_TEACHERS",
    targetSemesters: [],
    contentId: "",
    contentTitle: ""
  });
  camp.fields.actionUrl = { stringValue: validUrl };
  camp.fields.imageUrl = { stringValue: "https://cdn.example.org/should-never-forward.png" };

  const fcmPayloads = [];
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 3, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_action_url_v3_0000000001" }]
    },
    campaigns: { manual_action_url_ok: camp },
    fcmResponder: ({ payload }) => {
      fcmPayloads.push(payload);
      return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/m1` }), { status: 200 });
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_action_url_ok" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.status, "ACCEPTED_BY_FCM");

  const inboxDoc = state.inboxDocs.get(`${DOC_ROOT}/users/stu_1/notifications/manual_action_url_ok`);
  assert.equal(inboxDoc.fields.actionUrl?.stringValue, validUrl);
  assert.equal(inboxDoc.fields.imageUrl, undefined, "imageUrl must never be written to inbox");

  assert.equal(fcmPayloads.length, 1);
  assert.equal(fcmPayloads[0].message.data.actionUrl, validUrl);
  assert.equal(fcmPayloads[0].message.data.imageUrl, undefined, "imageUrl must never be sent in FCM data");
});

test("Priority 2A (V3): missing or invalid actionUrl omits actionUrl from inbox and FCM data payload", async () => {
  const cases = [
    { name: "missing", value: undefined },
    { name: "http", value: "http://example.com/notice" },
    { name: "credentials", value: "https://admin:secret@example.com/notice" },
    { name: "whitespace", value: "https://example.com/has space" },
    { name: "invalid_host", value: "https://localhost/internal" }
  ];

  for (const tc of cases) {
    const cid = `manual_action_${tc.name}`;
    const camp = makeCampaignDoc(cid, {
      category: "ANNOUNCEMENT",
      targetMode: "ALL_USERS",
      audienceType: "ALL_STUDENTS_AND_TEACHERS",
      targetSemesters: []
    });
    if (tc.value !== undefined) {
      camp.fields.actionUrl = { stringValue: tc.value };
    }

    const fcmPayloads = [];
    const { state, fetchImpl } = createMockFirebaseEnvironment({
      users: [
        { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
        { uid: "stu_1", role: "STUDENT", semesterOrYear: 1, isActive: true }
      ],
      tokensByUid: {
        stu_1: [{ tokenId: "tok_1", token: "fcm_token_invalid_url_v3_000000001" }]
      },
      campaigns: { [cid]: camp },
      fcmResponder: ({ payload }) => {
        fcmPayloads.push(payload);
        return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/m1` }), { status: 200 });
      }
    });

    const handler = createPushNotificationHandler({
      verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
      getServiceAccessTokenImpl: async () => "mock-sa-token",
      fetchImpl
    });

    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-admin-token" },
        body: JSON.stringify({ campaignId: cid })
      }),
      { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );
    assert.equal(res.status, 200, `Case ${tc.name}`);

    const inboxDoc = state.inboxDocs.get(`${DOC_ROOT}/users/stu_1/notifications/${cid}`);
    assert.equal("actionUrl" in inboxDoc.fields, false, `Case ${tc.name}: inbox must omit actionUrl`);
    assert.equal(fcmPayloads.length, 1, `Case ${tc.name}`);
    assert.equal("actionUrl" in fcmPayloads[0].message.data, false, `Case ${tc.name}: FCM data must omit actionUrl`);
  }
});

test("Priority 2A (V3): retry and duplicate dispatch preserve actionUrl without inconsistency", async () => {
  const validUrl = "https://example.edu/circulars/retry-check";
  const camp = makeCampaignDoc("manual_action_retry_v3", {
    category: "ANNOUNCEMENT",
    targetMode: "ALL_USERS",
    audienceType: "ALL_STUDENTS_AND_TEACHERS",
    targetSemesters: []
  });
  camp.fields.actionUrl = { stringValue: validUrl };

  let failFirstSend = true;
  const fcmPayloads = [];
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 2, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_retry_action_v3_00000001" }]
    },
    campaigns: { manual_action_retry_v3: camp },
    fcmResponder: ({ payload }) => {
      fcmPayloads.push(payload);
      if (failFirstSend) {
        failFirstSend = false;
        return new Response(
          JSON.stringify({ error: { code: 503, status: "UNAVAILABLE", message: "Transient" } }),
          { status: 503 }
        );
      }
      return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/ok` }), { status: 200 });
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  // 1st attempt fails transiently -> inbox already has actionUrl
  const r1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_action_retry_v3" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(r1.status, 200);
  const inboxAfterFail = state.inboxDocs.get(`${DOC_ROOT}/users/stu_1/notifications/manual_action_retry_v3`);
  assert.equal(inboxAfterFail.fields.actionUrl?.stringValue, validUrl);
  assert.equal(fcmPayloads[0].message.data.actionUrl, validUrl);

  // Admin retries after failure -> inbox keeps actionUrl AND retried FCM message keeps actionUrl
  state.campaigns.get("manual_action_retry_v3").fields.status = { stringValue: "QUEUED" };
  const r2 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_action_retry_v3", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(r2.status, 200);
  const b2 = await r2.json();
  assert.equal(b2.status, "ACCEPTED_BY_FCM");
  const inboxAfterRetry = state.inboxDocs.get(`${DOC_ROOT}/users/stu_1/notifications/manual_action_retry_v3`);
  assert.equal(inboxAfterRetry.fields.actionUrl?.stringValue, validUrl);
  assert.equal(fcmPayloads.length, 2);
  assert.equal(fcmPayloads[1].message.data.actionUrl, validUrl);

  // Duplicate dispatch after completion -> deduplicated, no extra FCM send, inbox unchanged
  const r3 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_action_retry_v3", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(r3.status, 200);
  const b3 = await r3.json();
  assert.equal(b3.deduplicated, true);
  assert.equal(fcmPayloads.length, 2);
  const inboxAfterDup = state.inboxDocs.get(`${DOC_ROOT}/users/stu_1/notifications/manual_action_retry_v3`);
  assert.equal(inboxAfterDup.fields.actionUrl?.stringValue, validUrl);
});

test("V3 deduplicates duplicate raw FCM tokens, classifies permanent vs transient failures, and retries cleanly without duplicates", async () => {
  const sharedRawToken = "fcm_shared_raw_token_00000000000001";
  const validSecondToken = "fcm_valid_second_token_000000000002";
  const unregToken = "fcm_unreg_bad_token_000000000000003";
  const transientToken = "fcm_transient_token_000000000000004";
  const camp = makeCampaignDoc("manual_partial_dedup_v3", {
    category: "ANNOUNCEMENT",
    targetMode: "SEMESTER_WISE",
    audienceType: "SELECTED_SEMESTER_STUDENTS",
    targetSemesters: [2]
  });

  let failTransientOnce = true;
  const sentTokens = [];
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 2, isActive: true }
    ],
    tokensByUid: {
      stu_1: [
        { tokenId: "tok_dup_a", token: sharedRawToken },
        { tokenId: "tok_dup_b", token: sharedRawToken }, // exact duplicate raw token
        { tokenId: "tok_valid_2", token: validSecondToken },
        { tokenId: "tok_unreg", token: unregToken },
        { tokenId: "tok_transient", token: transientToken }
      ]
    },
    campaigns: { manual_partial_dedup_v3: camp },
    fcmResponder: ({ token }) => {
      sentTokens.push(token);
      if (token === unregToken) {
        return new Response(
          JSON.stringify({
            error: {
              code: 404,
              status: "NOT_FOUND",
              message: "Requested entity was not found.",
              details: [{ errorCode: "UNREGISTERED" }]
            }
          }),
          { status: 404 }
        );
      }
      if (token === transientToken && failTransientOnce) {
        failTransientOnce = false;
        return new Response(
          JSON.stringify({ error: { code: 503, status: "UNAVAILABLE", message: "Backend unavailable" } }),
          { status: 503 }
        );
      }
      return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/ok` }), { status: 200 });
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    maxFcmConcurrency: 1,
    fetchImpl
  });

  // Attempt 1: sends 4 unique tokens (sharedRawToken sent once, not twice)
  const r1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_partial_dedup_v3" })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(r1.status, 200);
  const b1 = await r1.json();
  assert.equal(b1.status, "PARTIAL_FAILURE");
  assert.equal(b1.targetUserCount, 1);
  assert.equal(b1.inboxWrittenCount, 1);
  assert.equal(b1.fcmAcceptedCount, 2);
  assert.equal(b1.fcmFailedCount, 2);
  assert.equal(b1.fcmPermanentFailedCount, 1);
  assert.equal(b1.fcmTransientFailedCount, 1);
  assert.equal(b1.invalidTokensCleanedCount, 1);
  assert.equal(sentTokens.filter((t) => t === sharedRawToken).length, 1, "Duplicate raw token must only be sent once");

  // Attempt 2 (retry): only retries transientToken; accepted tokens & inbox are preserved without duplicates
  const r2 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "manual_partial_dedup_v3", retry: true })
    }),
    { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(r2.status, 200);
  const b2 = await r2.json();
  assert.equal(b2.status, "ACCEPTED_BY_FCM");
  assert.equal(b2.targetUserCount, 1);
  assert.equal(b2.inboxWrittenCount, 1);
  assert.equal(b2.fcmAcceptedCount, 3);
  assert.equal(b2.fcmFailedCount, 0);
  assert.equal(b2.fcmPermanentFailedCount, 0);
  assert.equal(b2.fcmTransientFailedCount, 0);
  assert.equal(b2.invalidTokensCleanedCount, 1);
  assert.equal(sentTokens.length, 5, "Retry must send only the 1 transient token (4 + 1 = 5)");
  assert.equal(sentTokens[4], transientToken);
  assert.equal(state.inboxDocs.size, 1, "Must not create duplicate inbox notifications");
});

test("V3 preserves share.google actionUrl for manual_1798283612753_3343 path, post-push flush, FCM data, and safe log", async () => {
  const cid = "manual_1798283612753_3343";
  const shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk";
  const camp = makeCampaignDoc(cid, {
    category: "ANNOUNCEMENT",
    targetMode: "ALL_USERS",
    audienceType: "STUDENTS_ONLY",
    targetSemesters: []
  });
  camp.fields.actionUrl = { stringValue: shareUrl };

  const fcmPayloads = [];
  const capturedLogs = [];
  const origLog = console.log;
  console.log = (...args) => capturedLogs.push(args.join(" "));

  try {
    const { state, fetchImpl } = createMockFirebaseEnvironment({
      users: [
        { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
        { uid: "target_stu_1", role: "STUDENT", semesterOrYear: 2, isActive: true }
      ],
      tokensByUid: {
        target_stu_1: [{ tokenId: "tok_share_1", token: "fcm_token_manual_1798283612753_3343" }]
      },
      campaigns: { [cid]: camp },
      fcmResponder: ({ payload }) => {
        fcmPayloads.push(payload);
        return new Response(JSON.stringify({ name: `projects/${PROJECT_ID}/messages/m_share` }), { status: 200 });
      }
    });

    const handler = createPushNotificationHandler({
      verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
      getServiceAccessTokenImpl: async () => "mock-sa-token",
      fetchImpl
    });

    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-admin-token" },
        body: JSON.stringify({ campaignId: cid })
      }),
      { FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.status, "ACCEPTED_BY_FCM");
    assert.equal(body.targetUserCount, 1);
    assert.equal(body.inboxWrittenCount, 1);
    assert.equal(body.fcmAcceptedCount, 1);
    assert.equal(body.lastError || "", "");

    const expectedPath = `${DOC_ROOT}/users/target_stu_1/notifications/${cid}`;
    const inboxDoc = state.inboxDocs.get(expectedPath);
    assert.ok(inboxDoc, `Expected inbox doc at ${expectedPath}`);
    assert.equal(inboxDoc.fields.actionUrl?.stringValue, shareUrl);
    assert.equal(inboxDoc.fields.pushDispatchStatus?.stringValue, "ACCEPTED");

    assert.equal(fcmPayloads.length, 1);
    assert.equal(fcmPayloads[0].message.data.actionUrl, shareUrl);

    const finalizedLog = capturedLogs.find((line) => line.includes("campaign_finalized") && line.includes(cid));
    assert.ok(finalizedLog, "Expected campaign_finalized diagnostic log");
    const jsonPayload = finalizedLog.replace(/^\[PushWorker\]\s*/, "");
    const parsedLog = JSON.parse(jsonPayload);
    assert.equal(parsedLog.hasActionUrl, true);
    assert.equal(finalizedLog.includes(shareUrl), false, "Diagnostic log must never leak the raw URL");
  } finally {
    console.log = origLog;
  }
});

// =============================================================================
// RELIABILITY REGRESSION TESTS (404 DIAGNOSTICS, COMMIT VERIFICATION, UID AUDIT)
// =============================================================================

test("Reliability: unknown route returns structured ENDPOINT_NOT_FOUND while missing campaign returns CAMPAIGN_NOT_FOUND with diagnostics", async () => {
  const { fetchImpl } = createMockFirebaseEnvironment({
    users: [{ uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true }],
    campaigns: {}
  });
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  // 1. Unknown route -> ENDPOINT_NOT_FOUND
  const unknownRes = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/wrong-path", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "camp_missing" })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(unknownRes.status, 404);
  const unknownBody = await unknownRes.json();
  assert.equal(unknownBody.code, "ENDPOINT_NOT_FOUND");
  assert.equal(unknownBody.operation, "route_lookup");
  assert.equal(unknownBody.path, "/wrong-path");
  assert.equal(unknownBody.projectId, PROJECT_ID);
  assert.equal(unknownBody.database, "(default)");

  // 2. Missing campaign -> CAMPAIGN_NOT_FOUND
  const missingRes = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "camp_missing_xyz" })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(missingRes.status, 404);
  const missingBody = await missingRes.json();
  assert.equal(missingBody.code, "CAMPAIGN_NOT_FOUND");
  assert.equal(missingBody.campaignId, "camp_missing_xyz");
  assert.equal(missingBody.projectId, PROJECT_ID);
  assert.equal(missingBody.database, "(default)");
  assert.equal(missingBody.collection, "notification_campaigns");
  assert.equal(missingBody.operation, "lookup_campaign");

  // 3. Health check includes database
  const healthRes = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/health", { method: "GET" }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(healthRes.status, 200);
  const healthBody = await healthRes.json();
  assert.equal(healthBody.database, "(default)");
});

test("Reliability: wrong FIREBASE_PROJECT_ID surfaces mismatched projectId in CAMPAIGN_NOT_FOUND", async () => {
  const wrongProject = "wrong-firebase-project";
  const observedUrls = [];
  const fetchImpl = async (url, init = {}) => {
    observedUrls.push(String(url));
    if (String(url).includes(`/projects/${wrongProject}/databases/(default)/documents/users/admin_1`)) {
      return new Response(
        JSON.stringify({
          name: `projects/${wrongProject}/databases/(default)/documents/users/admin_1`,
          fields: { id: { stringValue: "admin_1" }, role: { stringValue: "ADMIN" }, isActive: { booleanValue: true } }
        }),
        { status: 200 }
      );
    }
    return new Response("Not found", { status: 404 });
  };

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "camp_real_1" })
    }),
    { FIREBASE_PROJECT_ID: wrongProject, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res.status, 404);
  const body = await res.json();
  assert.equal(body.code, "CAMPAIGN_NOT_FOUND");
  assert.equal(body.projectId, wrongProject);
  assert.equal(body.database, "(default)");
  assert.equal(body.collection, "notification_campaigns");
  assert.ok(observedUrls.some((u) => u.includes(`/projects/${wrongProject}/databases/(default)/documents/notification_campaigns/camp_real_1`)));
});

test("Reliability: incomplete writeResults on HTTP 200 does not count unverified inbox writes or report ACCEPTED_BY_FCM", async () => {
  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_1", role: "STUDENT", semesterOrYear: 2, isActive: true },
      { uid: "stu_2", role: "STUDENT", semesterOrYear: 2, isActive: true }
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "t1", token: "fcm_token_incomplete_1_123456789" }],
      stu_2: [{ tokenId: "t2", token: "fcm_token_incomplete_2_123456789" }]
    },
    campaigns: {
      camp_incomplete_wr: makeCampaignDoc("camp_incomplete_wr", { targetSemesters: [2] })
    },
    commitResponder: ({ writes }) => {
      const isCreate = writes.some((w) => w.currentDocument?.exists === false);
      if (isCreate && writes.length === 2) {
        // Persist only first doc and return only 1 writeResult despite HTTP 200
        state.inboxDocs.set(writes[0].update.name, { name: writes[0].update.name, fields: writes[0].update.fields });
        return new Response(
          JSON.stringify({ writeResults: [{ updateTime: "2026-12-26T12:00:00.000Z" }] }),
          { status: 200 }
        );
      }
      return null;
    }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "camp_incomplete_wr" })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.inboxWrittenCount, 1);
  assert.equal(body.inboxWriteFailedCount, 1);
  assert.equal(body.inboxPersistenceStatus, "PARTIAL");
  assert.notEqual(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.status, "PARTIAL_FAILURE");
  assert.ok((body.lastError || "").length > 0, "Expected preserved inbox write error");
});

test("Reliability: HTTP 200 commit with invalid JSON or missing updateTime is treated as inbox write failure", async () => {
  for (const scenario of [
    { name: "invalid_json", body: "<html>not-json</html>" },
    { name: "missing_write_results", body: JSON.stringify({}) },
    { name: "missing_update_time", body: JSON.stringify({ writeResults: [{}] }) }
  ]) {
    const { state, fetchImpl } = createMockFirebaseEnvironment({
      users: [
        { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
        { uid: "stu_fail", role: "STUDENT", semesterOrYear: 2, isActive: true }
      ],
      tokensByUid: {
        stu_fail: [{ tokenId: "tf1", token: `fcm_token_${scenario.name}_123456` }]
      },
      campaigns: {
        [`camp_${scenario.name}`]: makeCampaignDoc(`camp_${scenario.name}`, { targetSemesters: [2] })
      },
      commitResponder: ({ writes }) => {
        if (writes.some((w) => w.currentDocument?.exists === false)) {
          return new Response(scenario.body, { status: 200 });
        }
        return null;
      }
    });

    const handler = createPushNotificationHandler({
      verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
      getServiceAccessTokenImpl: async () => "mock-sa-token",
      fetchImpl
    });

    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-admin-token" },
        body: JSON.stringify({ campaignId: `camp_${scenario.name}` })
      }),
      { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );
    assert.equal(res.status, 200, scenario.name);
    const body = await res.json();
    assert.equal(body.inboxWrittenCount, 0, `${scenario.name}: must not count unverified write`);
    assert.equal(body.inboxWriteFailedCount, 1, `${scenario.name}: must record failure`);
    assert.equal(body.inboxPersistenceStatus, "FAILED", scenario.name);
    assert.notEqual(body.status, "ACCEPTED_BY_FCM", scenario.name);
    assert.ok((body.lastError || "").length > 0, `${scenario.name}: must preserve lastError`);
    assert.equal(state.inboxDocs.size, 0, `${scenario.name}: mock store must not contain doc`);
  }
});

test("Reliability: post-push inbox checkpoint HTTP 500 or missing updateTime is surfaced, never hidden", async () => {
  for (const mode of ["http_500", "missing_update_time"]) {
    const { fetchImpl } = createMockFirebaseEnvironment({
      users: [
        { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
        { uid: "stu_cp", role: "STUDENT", semesterOrYear: 2, isActive: true }
      ],
      tokensByUid: {
        stu_cp: [{ tokenId: "tcp1", token: `fcm_token_cp_${mode}_123456` }]
      },
      campaigns: {
        [`camp_cp_${mode}`]: makeCampaignDoc(`camp_cp_${mode}`, { targetSemesters: [2] })
      },
      commitResponder: ({ writes }) => {
        if (writes.some((w) => w.currentDocument?.exists === true)) {
          if (mode === "http_500") {
            return new Response(JSON.stringify({ error: { code: 500, message: "Internal error" } }), { status: 500 });
          }
          return new Response(JSON.stringify({ writeResults: [{}] }), { status: 200 });
        }
        return null;
      }
    });

    const handler = createPushNotificationHandler({
      verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
      getServiceAccessTokenImpl: async () => "mock-sa-token",
      fetchImpl
    });

    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-admin-token" },
        body: JSON.stringify({ campaignId: `camp_cp_${mode}` })
      }),
      { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );
    assert.equal(res.status, 200, mode);
    const body = await res.json();
    assert.equal(body.fcmDeliveryStatus, "ACCEPTED_BY_FCM", mode);
    assert.equal(body.inboxPersistenceStatus, "PARTIAL", mode);
    assert.equal(body.inboxUpdateFailedCount, 1, mode);
    assert.equal(body.status, "PARTIAL_FAILURE", mode);
    assert.ok((body.lastError || "").length > 0, `${mode}: lastError must not be cleared`);
  }
});

test("Reliability: recipient UID hash diagnostics align across recipient, inbox, and FCM without leaking raw UID", async () => {
  const rawUid = "sensitive_student_uid_987654321";
  const expectedHash = await hashUidShort(rawUid);
  assert.equal(expectedHash.length, 8);
  assert.match(expectedHash, /^[0-9a-f]{8}$/);

  const capturedLogs = [];
  const origLog = console.log;
  console.log = (...args) => capturedLogs.push(args.join(" "));
  try {
    const { state, fetchImpl } = createMockFirebaseEnvironment({
      users: [
        { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
        { uid: rawUid, role: "STUDENT", semesterOrYear: 2, isActive: true }
      ],
      tokensByUid: {
        [rawUid]: [{ tokenId: "t_uid_1", token: "fcm_token_uid_hash_check_12345" }]
      },
      campaigns: {
        camp_uid_hash: makeCampaignDoc("camp_uid_hash", { targetSemesters: [2] })
      }
    });

    const handler = createPushNotificationHandler({
      verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
      getServiceAccessTokenImpl: async () => "mock-sa-token",
      fetchImpl
    });

    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-admin-token" },
        body: JSON.stringify({ campaignId: "camp_uid_hash" })
      }),
      { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.status, "ACCEPTED_BY_FCM");
    assert.equal(body.uidSetsAligned, true);
    assert.deepEqual(body.recipientUidHashes, [expectedHash]);
    assert.deepEqual(body.inboxWrittenUidHashes, [expectedHash]);
    assert.deepEqual(body.fcmTargetUidHashes, [expectedHash]);

    const campFields = state.campaigns.get("camp_uid_hash").fields;
    assert.equal(campFields.uidSetsAligned.booleanValue, true);
    assert.equal(campFields.recipientUidHashes.arrayValue.values[0].stringValue, expectedHash);
    assert.equal(campFields.inboxWrittenUidHashes.arrayValue.values[0].stringValue, expectedHash);
    assert.equal(campFields.fcmTargetUidHashes.arrayValue.values[0].stringValue, expectedHash);

    const responseText = JSON.stringify(body);
    const logsText = capturedLogs.join("\n");
    assert.equal(responseText.includes(rawUid), false, "Response must not leak raw UID");
    assert.equal(logsText.includes(rawUid), false, "Logs must not leak raw UID");
  } finally {
    console.log = origLog;
  }
});

test("Reliability: duplicate retries preserve a single inbox document with actionUrl intact", async () => {
  const shareUrl = "https://share.google/1AW6WdRlF5Y6yPxqk";
  const cid = "camp_retry_idempotent";
  const camp = makeCampaignDoc(cid, { targetSemesters: [2] });
  camp.fields.actionUrl = { stringValue: shareUrl };

  const { state, fetchImpl } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_idem", role: "STUDENT", semesterOrYear: 2, isActive: true }
    ],
    tokensByUid: {
      stu_idem: [{ tokenId: "t_idem", token: "fcm_token_idempotent_retry_12345" }]
    },
    campaigns: { [cid]: camp }
  });

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const first = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: cid, retry: false })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(first.status, 200);
  const firstBody = await first.json();
  assert.equal(firstBody.status, "ACCEPTED_BY_FCM");
  assert.equal(state.inboxDocs.size, 1);

  const second = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: cid, retry: true })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: "{}" }
  );
  assert.equal(second.status, 200);
  assert.equal(state.inboxDocs.size, 1);
  const doc = state.inboxDocs.get(`${DOC_ROOT}/users/stu_idem/notifications/${cid}`);
  assert.ok(doc);
  assert.equal(doc.fields.actionUrl?.stringValue, shareUrl);
});

test("Retry diagnostics: Worker reads exact existing Firestore campaign document path", async () => {
  const observedUrls = [];
  const cid = "manual_1798300000000_4242";
  const { fetchImpl: baseFetch } = createMockFirebaseEnvironment({
    users: [
      { uid: "admin_1", role: "ADMIN", semesterOrYear: 1, isActive: true },
      { uid: "stu_retry_1", role: "STUDENT", semesterOrYear: 2, isActive: true }
    ],
    tokensByUid: {
      stu_retry_1: [{ tokenId: "t1", token: "fcm_token_retry_exact_path_123456" }]
    },
    campaigns: {
      [cid]: makeCampaignDoc(cid, { title: "test", status: "QUEUED", targetSemesters: [2] })
    }
  });
  const fetchImpl = async (url, init = {}) => {
    observedUrls.push(String(url));
    return baseFetch(url, init);
  };
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: `  ${cid}  `, retry: true })
    }),
    {
      FIREBASE_PROJECT_ID: PROJECT_ID,
      FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({ project_id: PROJECT_ID, client_email: "svc@nursing-library-79f9f.iam.gserviceaccount.com" })
    }
  );

  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.campaignId, cid);
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.ok(
    observedUrls.includes(`https://firestore.googleapis.com/v1/projects/${PROJECT_ID}/databases/(default)/documents/notification_campaigns/${cid}`),
    `Expected exact campaign GET path; observed: ${observedUrls.join(", ")}`
  );
});

test("Retry diagnostics: Worker distinguishes genuine CAMPAIGN_NOT_FOUND, infra 404, and mismatched service account project without leaking credentials", async () => {
  const cid = "manual_missing_diag_1";
  const makeEnvFetch = (status, bodyObj) => async (url) => {
    if (String(url).includes(`/projects/${PROJECT_ID}/databases/(default)/documents/users/admin_1`)) {
      return new Response(
        JSON.stringify({
          name: `projects/${PROJECT_ID}/databases/(default)/documents/users/admin_1`,
          fields: { id: { stringValue: "admin_1" }, role: { stringValue: "ADMIN" }, isActive: { booleanValue: true } }
        }),
        { status: 200 }
      );
    }
    return new Response(JSON.stringify(bodyObj), { status });
  };

  // 1. Genuine missing document with mismatched service account project_id
  const h1 = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl: makeEnvFetch(404, { error: { code: 404, status: "NOT_FOUND", message: `Document projects/${PROJECT_ID}/databases/(default)/documents/notification_campaigns/${cid} not found.` } })
  });
  const res1 = await h1.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: cid, retry: true })
    }),
    {
      FIREBASE_PROJECT_ID: PROJECT_ID,
      FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({
        project_id: "other-project",
        client_email: "secret-sa@other-project.iam.gserviceaccount.com",
        private_key: "PRIVATE_KEY_MUST_NOT_LEAK"
      })
    }
  );
  assert.equal(res1.status, 404);
  const raw1 = await res1.text();
  const body1 = JSON.parse(raw1);
  assert.equal(body1.code, "CAMPAIGN_NOT_FOUND");
  assert.equal(body1.campaignId, cid);
  assert.equal(body1.documentPath, `notification_campaigns/${cid}`);
  assert.equal(body1.firestorePath, `projects/${PROJECT_ID}/databases/(default)/documents/notification_campaigns/${cid}`);
  assert.equal(body1.upstreamStatus, 404);
  assert.equal(body1.firestoreErrorStatus, "NOT_FOUND");
  assert.equal(body1.serviceAccountMatchesProject, false);
  assert.ok(!raw1.includes("secret-sa@other-project.iam.gserviceaccount.com"));
  assert.ok(!raw1.includes("PRIVATE_KEY_MUST_NOT_LEAK"));

  // 2. Database/project missing 404 -> FIRESTORE_RESOURCE_NOT_FOUND
  const h2 = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl: makeEnvFetch(404, { error: { code: 404, status: "NOT_FOUND", message: "The database (default) does not exist for project nursing-library-79f9f" } })
  });
  const res2 = await h2.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: cid, retry: true })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({ project_id: PROJECT_ID }) }
  );
  assert.equal(res2.status, 404);
  const body2 = await res2.json();
  assert.equal(body2.code, "FIRESTORE_RESOURCE_NOT_FOUND");
  assert.equal(body2.serviceAccountMatchesProject, true);
});

test("Retry diagnostics: Firestore 403 PERMISSION_DENIED returns HTTP 403 FIRESTORE_PERMISSION_DENIED distinctly from 404", async () => {
  const cid = "manual_perm_403";
  const fetchImpl = async (url) => {
    if (String(url).includes(`/projects/${PROJECT_ID}/databases/(default)/documents/users/admin_1`)) {
      return new Response(
        JSON.stringify({
          name: `projects/${PROJECT_ID}/databases/(default)/documents/users/admin_1`,
          fields: { id: { stringValue: "admin_1" }, role: { stringValue: "ADMIN" }, isActive: { booleanValue: true } }
        }),
        { status: 200 }
      );
    }
    return new Response(
      JSON.stringify({
        error: {
          code: 403,
          status: "PERMISSION_DENIED",
          message: "Missing or insufficient permissions for admin@nursing.org uid=raw_uid_403 Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig"
        }
      }),
      { status: 403 }
    );
  };
  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: cid, retry: true })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({ project_id: PROJECT_ID }) }
  );
  assert.equal(res.status, 403);
  const raw = await res.text();
  const body = JSON.parse(raw);
  assert.equal(body.code, "FIRESTORE_PERMISSION_DENIED");
  assert.equal(body.retryable, false);
  assert.equal(body.upstreamStatus, 403);
  assert.equal(body.firestoreErrorStatus, "PERMISSION_DENIED");
  assert.equal(body.campaignId, cid);
  assert.ok(!raw.includes("admin@nursing.org"));
  assert.ok(!raw.includes("raw_uid_403"));
  assert.ok(!raw.includes("eyJhbGciOiJIUzI1NiJ9.payload.sig"));
});

// -----------------------------------------------------------------------------
// POST /delete-campaign & Anti-Recreation Regression Tests (v3-phase4d)
// -----------------------------------------------------------------------------

function createDeleteTestEnv({
  callerRole = "ADMIN",
  callerActive = true,
  initialCampaign = null,
  inboxDocs = [],
  failQueryStatus = 0,
  failQueryMessage = "",
  failCommitOnCall = 0,
  unexpectedQueryPaths = null,
  deleteBatchSize = 200,
  maxSubrequestsPerInvocation = 40,
  nowMs = 1760000000000
} = {}) {
  const docRoot = `projects/${PROJECT_ID}/databases/(default)/documents`;
  const calls = [];
  const store = new Map();
  let commitCallCount = 0;

  if (initialCampaign) {
    store.set(`${docRoot}/notification_campaigns/${initialCampaign.id}`, {
      name: `${docRoot}/notification_campaigns/${initialCampaign.id}`,
      updateTime: initialCampaign.updateTime || new Date(nowMs - 10000).toISOString(),
      fields: {
        id: { stringValue: initialCampaign.id },
        status: { stringValue: initialCampaign.status || "QUEUED" },
        targetUserCount: { integerValue: String(initialCampaign.targetUserCount ?? 0) },
        inboxWrittenCount: { integerValue: String(initialCampaign.inboxWrittenCount ?? 0) },
        fcmAcceptedCount: { integerValue: String(initialCampaign.fcmAcceptedCount ?? 0) },
        deleteDeletedCount: { integerValue: String(initialCampaign.deleteDeletedCount ?? 0) },
        deleteLastError: { stringValue: initialCampaign.deleteLastError || "" },
        updatedAt: { timestampValue: initialCampaign.updatedAtIso || new Date(nowMs - 10000).toISOString() }
      }
    });
  }

  for (const item of inboxDocs) {
    const path = `${docRoot}/users/${item.uid}/notifications/${item.campaignId}`;
    store.set(path, {
      name: path,
      fields: {
        campaignId: { stringValue: item.campaignId }
      }
    });
  }

  const fetchImpl = async (rawUrl, init = {}) => {
    const url = String(rawUrl);
    const method = (init.method || "GET").toUpperCase();
    const bodyText = init.body ? String(init.body) : "";
    calls.push({ url, method, bodyText });

    // Caller admin profile check
    if (method === "GET" && url.includes("/users/")) {
      const uid = decodeURIComponent(url.split("/users/")[1].split("?")[0]);
      if (uid === "caller_uid") {
        return new Response(
          JSON.stringify({
            name: `${docRoot}/users/caller_uid`,
            fields: {
              role: { stringValue: callerRole },
              isActive: { booleanValue: callerActive }
            }
          }),
          { status: 200 }
        );
      }
      return new Response(JSON.stringify({ error: { code: 404, status: "NOT_FOUND" } }), { status: 404 });
    }

    // collectionGroup :runQuery
    if (method === "POST" && url.endsWith(":runQuery")) {
      if (failQueryStatus > 0) {
        return new Response(
          JSON.stringify({
            error: {
              code: failQueryStatus,
              status: failQueryStatus === 400 ? "FAILED_PRECONDITION" : "INTERNAL",
              message: failQueryMessage || "Query failed"
            }
          }),
          { status: failQueryStatus }
        );
      }
      const parsed = JSON.parse(bodyText);
      const q = parsed.structuredQuery || {};
      const campaignFilter = q?.where?.fieldFilter?.value?.stringValue || "";
      const limit = Number(q?.limit || 200);
      if (unexpectedQueryPaths) {
        return new Response(
          JSON.stringify(unexpectedQueryPaths.map((name) => ({ document: { name } }))),
          { status: 200 }
        );
      }
      const matched = [];
      for (const [docName, doc] of store.entries()) {
        if (!docName.includes("/notifications/")) continue;
        if (doc?.fields?.campaignId?.stringValue === campaignFilter) {
          matched.push({ document: { name: docName } });
        }
        if (matched.length >= limit) break;
      }
      return new Response(JSON.stringify(matched), { status: 200 });
    }

    // Batch delete :commit
    if (method === "POST" && url.endsWith(":commit")) {
      commitCallCount += 1;
      if (failCommitOnCall > 0 && commitCallCount === failCommitOnCall) {
        return new Response(
          JSON.stringify({
            error: { code: 503, status: "UNAVAILABLE", message: "Transient Firestore outage" }
          }),
          { status: 503 }
        );
      }
      const parsed = JSON.parse(bodyText);
      const writes = Array.isArray(parsed?.writes) ? parsed.writes : [];
      const writeResults = [];
      for (const w of writes) {
        if (w.delete) {
          store.delete(w.delete);
          writeResults.push({});
        } else {
          writeResults.push({ updateTime: new Date(nowMs).toISOString() });
        }
      }
      return new Response(JSON.stringify({ writeResults }), { status: 200 });
    }

    // Campaign GET / PATCH / DELETE
    if (url.includes("/notification_campaigns/")) {
      const idPart = decodeURIComponent(url.split("/notification_campaigns/")[1].split("?")[0]);
      const docPath = `${docRoot}/notification_campaigns/${idPart}`;
      const existing = store.get(docPath);

      if (method === "GET") {
        if (!existing) {
          return new Response(
            JSON.stringify({ error: { code: 404, status: "NOT_FOUND", message: `Document ${docPath} not found.` } }),
            { status: 404 }
          );
        }
        return new Response(JSON.stringify(existing), { status: 200 });
      }

      if (method === "PATCH") {
        if (!existing) {
          return new Response(
            JSON.stringify({ error: { code: 404, status: "NOT_FOUND", message: "Missing doc" } }),
            { status: 404 }
          );
        }
        const body = JSON.parse(bodyText);
        const merged = {
          ...existing,
          updateTime: new Date(nowMs + 1000).toISOString(),
          fields: { ...(existing.fields || {}), ...(body.fields || {}) }
        };
        store.set(docPath, merged);
        return new Response(JSON.stringify(merged), { status: 200 });
      }

      if (method === "DELETE") {
        if (!existing) {
          return new Response(
            JSON.stringify({ error: { code: 404, status: "NOT_FOUND" } }),
            { status: 404 }
          );
        }
        store.delete(docPath);
        return new Response(JSON.stringify({}), { status: 200 });
      }
    }

    return new Response(JSON.stringify({ error: { message: `Unhandled mock URL: ${method} ${url}` } }), { status: 500 });
  };

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "caller_uid" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl,
    nowMsImpl: () => nowMs,
    deleteBatchSize,
    maxSubrequestsPerInvocation
  });

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({ project_id: PROJECT_ID })
  };

  return { handler, env, store, calls, docRoot };
}

test("POST /delete-campaign rejects non-admin and inactive admin callers with 403", async () => {
  for (const cfg of [{ callerRole: "STUDENT", callerActive: true }, { callerRole: "ADMIN", callerActive: false }]) {
    const { handler, env, store, docRoot } = createDeleteTestEnv({
      ...cfg,
      initialCampaign: { id: "camp_guard", status: "QUEUED" }
    });
    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/delete-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-token" },
        body: JSON.stringify({ campaignId: "camp_guard" })
      }),
      env
    );
    assert.equal(res.status, 403);
    assert.ok(store.has(`${docRoot}/notification_campaigns/camp_guard`));
  }
});

test("POST /delete-campaign blocks ALL PROCESSING campaigns (active and stale >= 90s)", async () => {
  const nowMs = 1760000000000;
  for (const ageMs of [10_000, 300_000]) {
    const { handler, env, calls, store, docRoot } = createDeleteTestEnv({
      nowMs,
      initialCampaign: {
        id: "camp_proc",
        status: "PROCESSING",
        updatedAtIso: new Date(nowMs - ageMs).toISOString()
      }
    });
    const res = await handler.fetch(
      new Request("https://push.nursinglibrary.workers.dev/delete-campaign", {
        method: "POST",
        headers: { Authorization: "Bearer valid-token" },
        body: JSON.stringify({ campaignId: "camp_proc" })
      }),
      env
    );
    assert.equal(res.status, 409);
    const body = await res.json();
    assert.equal(body.code, "CAMPAIGN_PROCESSING");
    assert.equal(body.retryable, false);
    assert.ok(store.has(`${docRoot}/notification_campaigns/camp_proc`));
    assert.equal(calls.some((c) => c.url.endsWith(":runQuery")), false);
  }
});

test("POST /delete-campaign always runs exact collectionGroup query even for QUEUED with 0 counters", async () => {
  const { handler, env, store, calls, docRoot } = createDeleteTestEnv({
    initialCampaign: {
      id: "camp_hidden_inbox",
      status: "QUEUED",
      targetUserCount: 0,
      inboxWrittenCount: 0,
      fcmAcceptedCount: 0
    },
    inboxDocs: [
      { uid: "student_1", campaignId: "camp_hidden_inbox" },
      { uid: "student_2", campaignId: "camp_hidden_inbox" },
      { uid: "student_1", campaignId: "camp_other" }
    ]
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/delete-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-token" },
      body: JSON.stringify({ campaignId: "camp_hidden_inbox" })
    }),
    env
  );
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.ok, true);
  assert.equal(body.deleted, true);
  assert.equal(body.completed, true);
  assert.equal(body.deletedInboxCount, 2);

  // Verify exact collectionGroup filter & __name__ projection
  const queryCall = calls.find((c) => c.url.endsWith(":runQuery"));
  assert.ok(queryCall, "Expected :runQuery to be invoked even when counters are 0");
  const queryJson = JSON.parse(queryCall.bodyText);
  assert.equal(queryJson.structuredQuery.from[0].collectionId, "notifications");
  assert.equal(queryJson.structuredQuery.from[0].allDescendants, true);
  assert.equal(queryJson.structuredQuery.where.fieldFilter.field.fieldPath, "campaignId");
  assert.equal(queryJson.structuredQuery.where.fieldFilter.op, "EQUAL");
  assert.equal(queryJson.structuredQuery.where.fieldFilter.value.stringValue, "camp_hidden_inbox");
  assert.deepEqual(queryJson.structuredQuery.select.fields, [{ fieldPath: "__name__" }]);

  // Verify inbox docs deleted BEFORE campaign doc
  const commitIdx = calls.findIndex((c) => c.url.endsWith(":commit"));
  const deleteCampaignIdx = calls.findIndex((c) => c.method === "DELETE" && c.url.includes("/notification_campaigns/camp_hidden_inbox"));
  assert.ok(commitIdx >= 0 && deleteCampaignIdx > commitIdx);
  assert.ok(calls[deleteCampaignIdx].url.includes("currentDocument.exists=true"));

  // Other campaign inbox doc remains untouched
  assert.equal(store.has(`${docRoot}/users/student_1/notifications/camp_hidden_inbox`), false);
  assert.equal(store.has(`${docRoot}/users/student_2/notifications/camp_hidden_inbox`), false);
  assert.equal(store.has(`${docRoot}/notification_campaigns/camp_hidden_inbox`), false);
  assert.equal(store.has(`${docRoot}/users/student_1/notifications/camp_other`), true);
});

test("POST /delete-campaign aborts without deleting when query returns unexpected paths", async () => {
  const docRoot = `projects/${PROJECT_ID}/databases/(default)/documents`;
  const { handler, env, store, calls } = createDeleteTestEnv({
    initialCampaign: { id: "camp_safe", status: "SENT" },
    unexpectedQueryPaths: [
      `${docRoot}/users/student_1/notifications/camp_safe`,
      `${docRoot}/users/student_1/notifications/camp_WRONG`,
      `${docRoot}/other_collection/doc1`
    ]
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/delete-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-token" },
      body: JSON.stringify({ campaignId: "camp_safe" })
    }),
    env
  );
  assert.equal(res.status, 500);
  const body = await res.json();
  assert.equal(body.code, "UNEXPECTED_INBOX_PATH");
  assert.equal(body.status, "DELETING");
  assert.equal(calls.some((c) => c.url.endsWith(":commit")), false);
  assert.equal(calls.some((c) => c.method === "DELETE"), false);
  assert.equal(store.get(`${docRoot}/notification_campaigns/camp_safe`).fields.status.stringValue, "DELETING");
});

test("POST /delete-campaign checkpoints DELETING on partial :commit failure and resumes to completion", async () => {
  const { handler, env, store, docRoot } = createDeleteTestEnv({
    initialCampaign: { id: "camp_resume", status: "FAILED" },
    inboxDocs: [
      { uid: "u1", campaignId: "camp_resume" },
      { uid: "u2", campaignId: "camp_resume" },
      { uid: "u3", campaignId: "camp_resume" }
    ],
    deleteBatchSize: 1,
    failCommitOnCall: 2
  });

  // First call: deletes u1, fails committing u2, checkpoints DELETING with deleteDeletedCount=1
  const res1 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/delete-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-token" },
      body: JSON.stringify({ campaignId: "camp_resume" })
    }),
    env
  );
  assert.equal(res1.status, 503);
  const body1 = await res1.json();
  assert.equal(body1.status, "DELETING");
  assert.equal(body1.hasMore, true);
  assert.equal(body1.deletedInboxCount, 1);
  assert.equal(store.get(`${docRoot}/notification_campaigns/camp_resume`).fields.status.stringValue, "DELETING");
  assert.equal(store.get(`${docRoot}/notification_campaigns/camp_resume`).fields.deleteDeletedCount.integerValue, "1");

  // Second call resumes cleanly and deletes remaining 2 + campaign doc
  const res2 = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/delete-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-token" },
      body: JSON.stringify({ campaignId: "camp_resume" })
    }),
    env
  );
  assert.equal(res2.status, 200);
  const body2 = await res2.json();
  assert.equal(body2.ok, true);
  assert.equal(body2.deleted, true);
  assert.equal(body2.completed, true);
  assert.equal(body2.deletedInboxCount, 3);
  assert.equal(store.has(`${docRoot}/notification_campaigns/camp_resume`), false);
});

test("POST /delete-campaign reports MISSING_COLLECTION_GROUP_INDEX when Firestore requires index", async () => {
  const { handler, env, store, docRoot } = createDeleteTestEnv({
    initialCampaign: { id: "camp_idx", status: "SENT" },
    failQueryStatus: 400,
    failQueryMessage: "The query requires a COLLECTION_GROUP_ASC index for collection notifications and field campaignId."
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/delete-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-token" },
      body: JSON.stringify({ campaignId: "camp_idx" })
    }),
    env
  );
  assert.equal(res.status, 503);
  const body = await res.json();
  assert.equal(body.code, "MISSING_COLLECTION_GROUP_INDEX");
  assert.equal(body.retryable, false);
  assert.equal(body.status, "DELETING");
  assert.equal(store.get(`${docRoot}/notification_campaigns/camp_idx`).fields.status.stringValue, "DELETING");
});

test("POST /dispatch-campaign refuses DELETING campaigns with 409 CAMPAIGN_DELETING and zero PATCH calls", async () => {
  const { handler, env, calls } = createDeleteTestEnv({
    initialCampaign: { id: "camp_deleting", status: "DELETING" }
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-token" },
      body: JSON.stringify({ campaignId: "camp_deleting", retry: true })
    }),
    env
  );
  assert.equal(res.status, 409);
  const body = await res.json();
  assert.equal(body.code, "CAMPAIGN_DELETING");
  assert.equal(calls.some((c) => c.method === "PATCH"), false);
  assert.equal(calls.some((c) => c.url.endsWith(":commit")), false);
});

test("POST /dispatch-campaign never recreates campaign when finalization PATCH returns 404/412", async () => {
  const docRoot = `projects/${PROJECT_ID}/databases/(default)/documents`;
  const patchUrls = [];
  let patchCount = 0;

  const fetchImpl = async (rawUrl, init = {}) => {
    const url = String(rawUrl);
    const method = (init.method || "GET").toUpperCase();

    if (method === "GET" && url.includes("/users/admin_1")) {
      return new Response(
        JSON.stringify({
          name: `${docRoot}/users/admin_1`,
          fields: { role: { stringValue: "ADMIN" }, isActive: { booleanValue: true } }
        }),
        { status: 200 }
      );
    }
    if (method === "GET" && url.includes("/notification_campaigns/camp_gone")) {
      return new Response(
        JSON.stringify({
          name: `${docRoot}/notification_campaigns/camp_gone`,
          updateTime: "2026-01-01T00:00:00.000Z",
          fields: {
            id: { stringValue: "camp_gone" },
            title: { stringValue: "Deleted mid-flight" },
            body: { stringValue: "Body" },
            category: { stringValue: "ANNOUNCEMENT" },
            audienceType: { stringValue: "ALL_STUDENTS_AND_TEACHERS" },
            status: { stringValue: "QUEUED" }
          }
        }),
        { status: 200 }
      );
    }
    if (method === "PATCH" && url.includes("/notification_campaigns/camp_gone")) {
      patchUrls.push(url);
      patchCount += 1;
      if (patchCount === 1) {
        return new Response(JSON.stringify({ name: `${docRoot}/notification_campaigns/camp_gone` }), { status: 200 });
      }
      // Campaign deleted before finalization PATCH -> simulate 404
      return new Response(JSON.stringify({ error: { code: 404, status: "NOT_FOUND" } }), { status: 404 });
    }
    if (method === "GET" && url.includes("/users?pageSize=")) {
      return new Response(JSON.stringify({ documents: [] }), { status: 200 });
    }
    return new Response(JSON.stringify({ error: { message: `Unhandled ${method} ${url}` } }), { status: 500 });
  };

  const handler = createPushNotificationHandler({
    verifyIdTokenImpl: async () => ({ sub: "admin_1" }),
    getServiceAccessTokenImpl: async () => "mock-sa-token",
    fetchImpl
  });

  const res = await handler.fetch(
    new Request("https://push.nursinglibrary.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: "Bearer valid-admin-token" },
      body: JSON.stringify({ campaignId: "camp_gone" })
    }),
    { FIREBASE_PROJECT_ID: PROJECT_ID, FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({ project_id: PROJECT_ID }) }
  );
  assert.equal(res.status, 409);
  const body = await res.json();
  assert.equal(body.code, "CAMPAIGN_NOT_FOUND");
  assert.equal(body.retryable, false);
  // Lock + finalization PATCH both happened; finalization PATCH enforced currentDocument.exists=true and was NOT retried
  assert.equal(patchCount, 2);
  assert.ok(patchUrls[1].includes("currentDocument.exists=true"));
});







