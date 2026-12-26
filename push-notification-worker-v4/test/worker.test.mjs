/**
 * Nursing Library Push Notification Worker V4 — Isolated Unit & Integration Tests
 *
 * Uses Node.js built-in test runner (`node:test`) with in-memory mocked JWKS,
 * Google OAuth2, Firestore REST API, and FCM HTTP v1 API.
 * Makes ZERO real network calls, ZERO production Firebase/Firestore calls,
 * and ZERO real FCM sends.
 */

import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import { readFileSync } from "node:fs";

import defaultWorkerExport, { createPushWorkerV4 } from "../src/index.js";
import { base64UrlEncodeBytes, base64UrlEncodeString, createAuthCache } from "../src/auth.js";
import {
  createFirestoreClient,
  createSubrequestTracker,
  encodeFirestoreFields,
  firestoreTimestamp,
  parseFirestoreFields,
} from "../src/firestore.js";
import { ensurePublicationCampaign, STALE_PROCESSING_TIMEOUT_MS } from "../src/campaigns.js";
import {
  evaluatePublicationNotificationEligibility,
  normalizeActionUrl,
  sanitizeError,
} from "../src/validation.js";

const PROJECT_ID = "nursing-library-79f9f";
const TEST_KID = "test-firebase-jwk-kid-1";
const TEST_ACCESS_TOKEN = "mock-google-oauth-access-token-secret-12345";

/**
 * Generates ephemeral RS256 keypairs in memory for:
 * 1) Mock Firebase ID token signing + JWKS public key verification
 * 2) Mock Service Account PKCS8 private key for Google OAuth2 assertion signing
 */
async function createTestKeyMaterial() {
  const idTokenPair = await webcrypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const publicJwk = await webcrypto.subtle.exportKey("jwk", idTokenPair.publicKey);
  publicJwk.kid = TEST_KID;
  publicJwk.alg = "RS256";
  publicJwk.use = "sig";

  const saPair = await webcrypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const pkcs8 = await webcrypto.subtle.exportKey("pkcs8", saPair.privateKey);
  const pkcs8B64 = Buffer.from(pkcs8).toString("base64");
  const pemLines = pkcs8B64.match(/.{1,64}/g).join("\n");
  const serviceAccountPem = `-----BEGIN PRIVATE KEY-----\n${pemLines}\n-----END PRIVATE KEY-----\n`;

  async function signFirebaseIdToken({
    uid = "admin_1",
    email = "admin@nursinglibrary.test",
    aud = PROJECT_ID,
    iss = `https://securetoken.google.com/${PROJECT_ID}`,
    expOffsetSec = 3600,
    iatOffsetSec = -60,
    kid = TEST_KID,
    nowSec = Math.floor(Date.now() / 1000),
  } = {}) {
    const header = base64UrlEncodeString(JSON.stringify({ alg: "RS256", typ: "JWT", kid }));
    const payload = base64UrlEncodeString(
      JSON.stringify({
        aud,
        iss,
        sub: uid,
        user_id: uid,
        email,
        auth_time: nowSec - 120,
        iat: nowSec + iatOffsetSec,
        exp: nowSec + expOffsetSec,
      })
    );
    const signingInput = `${header}.${payload}`;
    const sig = await webcrypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      idTokenPair.privateKey,
      new TextEncoder().encode(signingInput)
    );
    return `${signingInput}.${base64UrlEncodeBytes(new Uint8Array(sig))}`;
  }

  const serviceAccountJson = JSON.stringify({
    type: "service_account",
    project_id: PROJECT_ID,
    client_email: "mock-sa@nursing-library-79f9f.iam.gserviceaccount.com",
    private_key: serviceAccountPem,
  });

  return {
    publicJwk,
    serviceAccountPem,
    serviceAccountJson,
    signFirebaseIdToken,
  };
}

/**
 * In-memory mock backend simulating JWKS, Google OAuth2, Firestore REST API, and FCM HTTP v1.
 */
function createMockBackend({
  publicJwk,
  nowMs = () => Date.now(),
  users = [],
  settingsByUid = {},
  tokensByUid = {},
  inboxByKey = {},
  campaigns = {},
  hooks = {},
} = {}) {
  let versionCounter = 1;
  const docs = new Map();
  const fcmCalls = [];
  const logEntries = [];
  let firestoreSubrequests = 0;
  let fcmSubrequests = 0;

  const docPrefix = `projects/${PROJECT_ID}/databases/(default)/documents`;

  function putDoc(relativePath, plainObj, customUpdateTime = null) {
    const updateTime = customUpdateTime || new Date(nowMs() + versionCounter * 10).toISOString();
    versionCounter += 1;
    docs.set(relativePath, {
      name: `${docPrefix}/${relativePath}`,
      fields: encodeFirestoreFields(plainObj),
      createTime: updateTime,
      updateTime,
    });
  }

  for (const user of users) {
    const { id, ...rest } = user;
    putDoc(`users/${id}`, rest);
  }
  for (const [uid, settings] of Object.entries(settingsByUid)) {
    putDoc(`users/${uid}/notification_settings/preferences`, settings);
  }
  for (const [uid, tokenList] of Object.entries(tokensByUid)) {
    for (const t of tokenList) {
      putDoc(`users/${uid}/fcm_tokens/${t.tokenId}`, {
        tokenId: t.tokenId,
        token: t.token,
        platform: t.platform || "ANDROID",
        isActive: t.isActive !== false,
      });
    }
  }
  for (const [key, inbox] of Object.entries(inboxByKey)) {
    putDoc(key, inbox);
  }
  for (const [campaignId, camp] of Object.entries(campaigns)) {
    putDoc(`notification_campaigns/${campaignId}`, camp);
  }

  function makeJsonResp(obj, status = 200, headers = {}) {
    return new Response(JSON.stringify(obj), {
      status,
      headers: { "Content-Type": "application/json", ...headers },
    });
  }

  const logger = {
    log: (line) => logEntries.push({ level: "info", line }),
    warn: (line) => logEntries.push({ level: "warn", line }),
    error: (line) => logEntries.push({ level: "error", line }),
  };

  async function fetchImpl(urlStr, options = {}) {
    const url = new URL(urlStr);
    const method = (options.method || "GET").toUpperCase();

    // 1. Firebase JWKS
    if (url.hostname === "www.googleapis.com" && url.pathname.includes("jwk")) {
      return makeJsonResp({ keys: [publicJwk] }, 200, { "Cache-Control": "public, max-age=300" });
    }

    // 2. Google OAuth2 Token Exchange
    if (url.hostname === "oauth2.googleapis.com" && url.pathname === "/token") {
      if (hooks.onOAuth) {
        const override = await hooks.onOAuth(url, options);
        if (override) return override;
      }
      return makeJsonResp({ access_token: TEST_ACCESS_TOKEN, expires_in: 3600, token_type: "Bearer" }, 200);
    }

    // 3. FCM HTTP v1 Send
    if (url.hostname === "fcm.googleapis.com" && url.pathname.endsWith("/messages:send")) {
      fcmSubrequests += 1;
      const body = JSON.parse(options.body || "{}");
      fcmCalls.push(body);
      if (hooks.onFcmSend) {
        const override = await hooks.onFcmSend(body, fcmCalls.length);
        if (override) return override;
      }
      return makeJsonResp({ name: `projects/${PROJECT_ID}/messages/msg_${fcmCalls.length}` }, 200);
    }

    // 4. Firestore REST API
    if (url.hostname === "firestore.googleapis.com") {
      firestoreSubrequests += 1;
      const docsMarker = `/v1/${docPrefix}`;

      // :batchGet
      if (url.pathname === `${docsMarker}:batchGet` && method === "POST") {
        if (hooks.onBatchGet) {
          const override = await hooks.onBatchGet(url, options);
          if (override) return override;
        }
        const reqBody = JSON.parse(options.body || "{}");
        const results = (reqBody.documents || []).map((fullName) => {
          const rel = fullName.replace(`${docPrefix}/`, "");
          const found = docs.get(rel);
          return found ? { found } : { missing: fullName };
        });
        return makeJsonResp(results, 200);
      }

      // :commit
      if (url.pathname === `${docsMarker}:commit` && method === "POST") {
        if (hooks.onCommit) {
          const override = await hooks.onCommit(url, options);
          if (override) return override;
        }
        const reqBody = JSON.parse(options.body || "{}");
        const writes = Array.isArray(reqBody.writes) ? reqBody.writes : [];
        const writeResults = [];

        for (const w of writes) {
          if (w.delete) {
            const rel = w.delete.replace(`${docPrefix}/`, "");
            docs.delete(rel);
            writeResults.push({});
          } else if (w.update) {
            const rel = w.update.name.replace(`${docPrefix}/`, "");
            const existing = docs.get(rel);
            if (w.currentDocument?.exists === false && existing) {
              return makeJsonResp(
                { error: { code: 409, status: "ALREADY_EXISTS", message: `Document ${rel} already exists` } },
                409
              );
            }
            const nextFields = existing ? { ...existing.fields } : {};
            const incomingFields = w.update.fields || {};
            if (w.updateMask?.fieldPaths) {
              for (const fp of w.updateMask.fieldPaths) {
                if (fp in incomingFields) nextFields[fp] = incomingFields[fp];
              }
            } else {
              Object.assign(nextFields, incomingFields);
            }
            const nextUpdateTime = new Date(nowMs() + versionCounter * 10).toISOString();
            versionCounter += 1;
            docs.set(rel, {
              name: w.update.name,
              fields: nextFields,
              createTime: existing?.createTime || nextUpdateTime,
              updateTime: nextUpdateTime,
            });
            writeResults.push({ updateTime: nextUpdateTime });
          }
        }
        return makeJsonResp({ writeResults }, 200);
      }

      const relPath = decodeURIComponent(url.pathname.slice(`${docsMarker}/`.length));

      // List /users with pagination
      if (relPath === "users" && method === "GET") {
        if (hooks.onListUsers) {
          const override = await hooks.onListUsers(url, options);
          if (override) return override;
        }
        const pageSize = Number.parseInt(url.searchParams.get("pageSize") || "50", 10);
        const offset = Number.parseInt(url.searchParams.get("pageToken") || "0", 10) || 0;
        const allUserDocs = Array.from(docs.entries())
          .filter(([k]) => /^users\/[^/]+$/.test(k))
          .sort(([a], [b]) => a.localeCompare(b))
          .map(([, v]) => v);
        const slice = allUserDocs.slice(offset, offset + pageSize);
        const nextOffset = offset + slice.length;
        const respBody = { documents: slice };
        if (nextOffset < allUserDocs.length) {
          respBody.nextPageToken = String(nextOffset);
        }
        return makeJsonResp(respBody, 200);
      }

      // List /users/{uid}/fcm_tokens
      const tokenListMatch = relPath.match(/^users\/([^/]+)\/fcm_tokens$/);
      if (tokenListMatch && method === "GET") {
        const uid = tokenListMatch[1];
        if (hooks.onListTokens) {
          const override = await hooks.onListTokens(uid, url, options);
          if (override) return override;
        }
        const prefix = `users/${uid}/fcm_tokens/`;
        const tokenDocs = Array.from(docs.entries())
          .filter(([k]) => k.startsWith(prefix))
          .sort(([a], [b]) => a.localeCompare(b))
          .map(([, v]) => v);
        return makeJsonResp({ documents: tokenDocs }, 200);
      }

      // GET single document
      if (method === "GET") {
        if (hooks.onGetDoc) {
          const override = await hooks.onGetDoc(relPath, url, options);
          if (override) return override;
        }
        const found = docs.get(relPath);
        if (!found) {
          return makeJsonResp({ error: { code: 404, status: "NOT_FOUND", message: `Not found: ${relPath}` } }, 404);
        }
        return makeJsonResp(found, 200);
      }

      // PATCH single document (createIfAbsent or masked update with optional updateTime precondition)
      if (method === "PATCH") {
        const reqBody = JSON.parse(options.body || "{}");
        if (hooks.onPatchDoc) {
          const override = await hooks.onPatchDoc(relPath, reqBody, url, options);
          if (override) return override;
        }
        const existing = docs.get(relPath);
        const existsPrecondition = url.searchParams.get("currentDocument.exists");
        const expectedUpdateTime = url.searchParams.get("currentDocument.updateTime");

        if (existsPrecondition === "false" && existing) {
          return makeJsonResp(
            { error: { code: 409, status: "ALREADY_EXISTS", message: `Document ${relPath} already exists` } },
            409
          );
        }
        if (expectedUpdateTime && (!existing || existing.updateTime !== expectedUpdateTime)) {
          return makeJsonResp(
            { error: { code: 412, status: "FAILED_PRECONDITION", message: "Document updateTime mismatch" } },
            412
          );
        }

        const maskPaths = url.searchParams.getAll("updateMask.fieldPaths");
        const nextFields = existing ? { ...existing.fields } : {};
        const incomingFields = reqBody.fields || {};
        if (maskPaths.length > 0) {
          for (const fp of maskPaths) {
            if (fp in incomingFields) {
              nextFields[fp] = incomingFields[fp];
            }
          }
        } else {
          Object.assign(nextFields, incomingFields);
        }

        const nextUpdateTime = new Date(nowMs() + versionCounter * 10).toISOString();
        versionCounter += 1;
        const saved = {
          name: `${docPrefix}/${relPath}`,
          fields: nextFields,
          createTime: existing?.createTime || nextUpdateTime,
          updateTime: nextUpdateTime,
        };
        docs.set(relPath, saved);
        return makeJsonResp(saved, 200);
      }
    }

    throw new Error(`Unexpected unmocked fetch URL: ${method} ${urlStr}`);
  }

  function getDocData(relativePath) {
    const d = docs.get(relativePath);
    return d ? parseFirestoreFields(d.fields) : null;
  }

  return {
    docs,
    fcmCalls,
    logEntries,
    logger,
    fetchImpl,
    getDocData,
    putDoc,
    getSubrequestCounts: () => ({ firestoreSubrequests, fcmSubrequests }),
  };
}

function makeBaseCampaign(overrides = {}) {
  const createdIso = "2026-12-01T10:00:00.000Z";
  return {
    id: "camp_default_01",
    eventKey: "camp_default_01",
    title: "Nursing Announcement",
    body: "Important update for nursing learners.",
    category: "ANNOUNCEMENT",
    targetMode: "ALL_USERS",
    audienceType: "ALL_STUDENTS_AND_TEACHERS",
    targetSemesters: [],
    contentId: null,
    contentTitle: null,
    universityId: null,
    isAutomatic: false,
    createdByUid: "admin_1",
    createdByName: "Dr. Admin",
    status: "QUEUED",
    targetUserCount: 0,
    inboxWrittenCount: 0,
    fcmAcceptedCount: 0,
    fcmFailedCount: 0,
    invalidTokensCleanedCount: 0,
    attemptCount: 0,
    batchCount: 0,
    hasMoreRecipients: false,
    lastError: null,
    processedAt: null,
    createdAt: firestoreTimestamp(createdIso),
    updatedAt: firestoreTimestamp(createdIso),
    ...overrides,
  };
}

let sharedKeys;
test.before(async () => {
  sharedKeys = await createTestKeyMaterial();
});

function createEnv(overrides = {}) {
  return {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIREBASE_SERVICE_ACCOUNT_JSON: sharedKeys.serviceAccountJson,
    MAX_SUBREQUESTS_PER_INVOCATION: "40",
    ...overrides,
  };
}

// ============================================================================
// 1. Unauthorized requests rejected (401)
// ============================================================================
test("1. Unauthorized requests rejected on /dispatch-campaign and /campaign-status", async () => {
  const mock = createMockBackend({ publicJwk: sharedKeys.publicJwk });
  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const env = createEnv();

  // Missing Authorization header
  const r1 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_1" }),
    }),
    env
  );
  assert.equal(r1.status, 401);

  // Expired Firebase ID token
  const expiredToken = await sharedKeys.signFirebaseIdToken({ expOffsetSec: -120 });
  const r2 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${expiredToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ campaignId: "camp_1" }),
    }),
    env
  );
  assert.equal(r2.status, 401);

  // Wrong audience
  const wrongAudToken = await sharedKeys.signFirebaseIdToken({ aud: "other-project" });
  const r3 = await worker.fetch(
    new Request("https://v4.example.workers.dev/campaign-status?campaignId=camp_1", {
      method: "GET",
      headers: { Authorization: `Bearer ${wrongAudToken}` },
    }),
    env
  );
  assert.equal(r3.status, 401);

  // Tampered signature
  const validToken = await sharedKeys.signFirebaseIdToken();
  const tamperedToken = `${validToken.slice(0, -4)}AAAA`;
  const r4 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${tamperedToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ campaignId: "camp_1" }),
    }),
    env
  );
  assert.equal(r4.status, 401);
  assert.equal(mock.fcmCalls.length, 0);
});

// ============================================================================
// 2. Non-admin requests rejected (403)
// ============================================================================
test("2. Non-admin and inactive-admin requests rejected with 403", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "student_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
      { id: "teacher_1", role: "TEACHER", isActive: true },
      { id: "admin_inactive", role: "ADMIN", isActive: false },
    ],
    campaigns: { camp_sec: makeBaseCampaign({ id: "camp_sec" }) },
  });
  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const env = createEnv();

  for (const uid of ["student_1", "teacher_1", "admin_inactive", "ghost_uid"]) {
    const token = await sharedKeys.signFirebaseIdToken({ uid });
    const resp = await worker.fetch(
      new Request("https://v4.example.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${token}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ campaignId: "camp_sec" }),
      }),
      env
    );
    assert.equal(resp.status, 403, `Expected 403 for uid=${uid}`);
  }
  assert.equal(mock.fcmCalls.length, 0);
});

// ============================================================================
// 3 & 9 & 15. Valid admin accepted, FCM success accounting, status persisted
// ============================================================================
test("3, 9, 15. Valid admin request accepted with honest FCM success accounting and persisted status", async () => {
  let clock = Date.parse("2026-12-05T12:00:00.000Z");
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    nowMs: () => clock,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true, name: "Chief Admin" },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
      { id: "tea_1", role: "TEACHER", isActive: true },
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_stu_1", token: "fcm_token_student_0000000001" }],
      tea_1: [{ tokenId: "tok_tea_1", token: "fcm_token_teacher_0000000001" }],
    },
    campaigns: {
      camp_ok: makeBaseCampaign({ id: "camp_ok", eventKey: "camp_ok" }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    nowMs: () => clock,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(clock / 1000),
  });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ campaignId: "camp_ok", retry: false }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.ok, true);
  assert.equal(body.completed, true);
  assert.equal(body.hasMore, false);
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.deliveryOutcome, "FCM_ACCEPTED");
  assert.equal(body.targetUserCount, 2);
  assert.equal(body.inboxWrittenCount, 2);
  assert.equal(body.fcmAcceptedCount, 2);
  assert.equal(body.fcmFailedCount, 0);
  assert.equal(body.attemptCount, 1);
  assert.equal(body.batchCount, 1);
  assert.match(body.message, /Accepted by FCM/i);
  assert.doesNotMatch(body.message, /guaranteed.*delivered/i);

  // Verify persisted Firestore document
  const persisted = mock.getDocData("notification_campaigns/camp_ok");
  assert.equal(persisted.status, "ACCEPTED_BY_FCM");
  assert.equal(persisted.batchInFlight, false);
  assert.equal(persisted.workerVersion, "v4");
  assert.equal(persisted.fcmAcceptedCount, 2);
  assert.ok(persisted.processedAt);
  assert.equal(persisted.createdAt, "2026-12-01T10:00:00.000Z");

  // Verify deterministic user inbox documents
  assert.equal(mock.getDocData("users/stu_1/notifications/camp_ok")?.pushDispatchStatus, "ACCEPTED");
  assert.equal(mock.getDocData("users/tea_1/notifications/camp_ok")?.pushDispatchStatus, "ACCEPTED");
});

// ============================================================================
// 4. Missing campaign rejected (404)
// ============================================================================
test("4. Missing campaign rejected with 404 and zero FCM calls", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [{ id: "admin_1", role: "ADMIN", isActive: true }],
  });
  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ campaignId: "does_not_exist_99" }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 404);
  const body = await resp.json();
  assert.equal(body.ok, false);
  assert.equal(body.code, "CAMPAIGN_NOT_FOUND");
  assert.equal(mock.fcmCalls.length, 0);
});

// ============================================================================
// 5. Firestore write failure handled (NEVER returns HTTP 200 on final PATCH fail)
// ============================================================================
test("5. Firestore finalization PATCH failure retries once and returns 503 (never 200)", async () => {
  let campaignPatchCount = 0;
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_student_0000000001" }],
    },
    campaigns: {
      camp_fail_patch: makeBaseCampaign({ id: "camp_fail_patch" }),
    },
    hooks: {
      onPatchDoc: async (relPath) => {
        if (relPath === "notification_campaigns/camp_fail_patch") {
          campaignPatchCount += 1;
          // 1st PATCH = PROCESSING lock (allow), 2nd & 3rd PATCH = finalization (fail 503)
          if (campaignPatchCount >= 2) {
            return new Response(
              JSON.stringify({ error: { code: 503, status: "UNAVAILABLE", message: "Backend unavailable" } }),
              { status: 503, headers: { "Content-Type": "application/json" } }
            );
          }
        }
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ campaignId: "camp_fail_patch" }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 503);
  assert.equal(campaignPatchCount, 3, "Expected 1 lock PATCH + 2 finalization attempts (initial + 1 bounded retry)");
  const body = await resp.json();
  assert.equal(body.ok, false);
  assert.equal(body.finalizationFailed, true);
  assert.equal(body.retryable, true);
  assert.equal(body.code, "FINALIZATION_PERSISTENCE_FAILED");
});

// ============================================================================
// 6. Semester 1 targeting excludes Semester 2
// ============================================================================
test("6. Semester 1 targeting includes Semester 1 students and subscribed teachers, excludes Semester 2", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_sem1_int", role: "STUDENT", isActive: true, semesterOrYear: 1 },
      { id: "stu_sem1_str", role: "STUDENT", isActive: true, semesterOrYear: "Semester 1" },
      { id: "stu_sem2", role: "STUDENT", isActive: true, semesterOrYear: 2 },
      { id: "tea_sem1", role: "TEACHER", isActive: true },
      { id: "tea_sem2_only", role: "TEACHER", isActive: true },
      { id: "tea_all", role: "TEACHER", isActive: true },
    ],
    settingsByUid: {
      tea_sem1: { masterEnabled: true, previousYearPapersEnabled: true, subscribedSemesters: [1, 3] },
      tea_sem2_only: { masterEnabled: true, previousYearPapersEnabled: true, subscribedSemesters: [2] },
      tea_all: { masterEnabled: true, previousYearPapersEnabled: true, subscribedSemesters: [] },
    },
    tokensByUid: {
      stu_sem1_int: [{ tokenId: "t1", token: "fcm_token_stu_sem1_int_00001" }],
      stu_sem1_str: [{ tokenId: "t2", token: "fcm_token_stu_sem1_str_00002" }],
      stu_sem2: [{ tokenId: "t3", token: "fcm_token_stu_sem2_000000003" }],
      tea_sem1: [{ tokenId: "t4", token: "fcm_token_tea_sem1_000000004" }],
      tea_sem2_only: [{ tokenId: "t5", token: "fcm_token_tea_sem2_000000005" }],
      tea_all: [{ tokenId: "t6", token: "fcm_token_tea_all_0000000006" }],
    },
    campaigns: {
      pub_pyq_sem1: makeBaseCampaign({
        id: "pub_pyq_sem1",
        category: "NEW_PYQ_PAPER",
        targetMode: "SEMESTER_WISE",
        audienceType: "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS",
        targetSemesters: [1],
        isAutomatic: true,
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "pub_pyq_sem1" }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.targetUserCount, 4);

  const sentTargetUids = mock.fcmCalls.map((c) => c.message.data.targetUid).sort();
  assert.deepEqual(sentTargetUids, ["stu_sem1_int", "stu_sem1_str", "tea_all", "tea_sem1"]);
});

// ============================================================================
// 7. All-user targeting works (respecting active status and opt-outs)
// ============================================================================
test("7. All-user targeting reaches active students & teachers across semesters while respecting opt-outs", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
      { id: "stu_6", role: "STUDENT", isActive: true, semesterOrYear: 6 },
      { id: "stu_inactive", role: "STUDENT", isActive: false, semesterOrYear: 2 },
      { id: "stu_opted_out", role: "STUDENT", isActive: true, semesterOrYear: 4 },
      { id: "tea_1", role: "Teacher/Educator", isActive: true },
    ],
    settingsByUid: {
      stu_opted_out: { masterEnabled: true, announcementsEnabled: false },
    },
    tokensByUid: {
      stu_1: [{ tokenId: "t1", token: "fcm_token_all_stu_1_00000001" }],
      stu_6: [{ tokenId: "t2", token: "fcm_token_all_stu_6_00000002" }],
      stu_inactive: [{ tokenId: "t3", token: "fcm_token_all_inactive_00003" }],
      stu_opted_out: [{ tokenId: "t4", token: "fcm_token_all_optout_0000004" }],
      tea_1: [{ tokenId: "t5", token: "fcm_token_all_tea_1_00000005" }],
    },
    campaigns: {
      camp_all: makeBaseCampaign({
        id: "camp_all",
        category: "ANNOUNCEMENT",
        targetMode: "ALL_USERS",
        audienceType: "ALL_STUDENTS_AND_TEACHERS",
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_all" }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.targetUserCount, 3);
  assert.deepEqual(
    mock.fcmCalls.map((c) => c.message.data.targetUid).sort(),
    ["stu_1", "stu_6", "tea_1"]
  );
});

// ============================================================================
// 8. Duplicate campaign dispatch prevented
// ============================================================================
test("8. Duplicate dispatch prevented for ACCEPTED_BY_FCM, active PROCESSING, lock race, and duplicate tokens", async () => {
  const now = Date.parse("2026-12-05T12:00:00.000Z");
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    nowMs: () => now,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: {
      stu_1: [
        { tokenId: "tok_a", token: "fcm_duplicate_token_value_123456" },
        { tokenId: "tok_b", token: "fcm_duplicate_token_value_123456" }, // same raw token
      ],
    },
    campaigns: {
      camp_dup_ok: makeBaseCampaign({ id: "camp_dup_ok" }),
      camp_active_proc: makeBaseCampaign({
        id: "camp_active_proc",
        status: "PROCESSING",
        batchInFlight: true,
        updatedAt: firestoreTimestamp(new Date(now - 20_000).toISOString()),
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    nowMs: () => now,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(now / 1000),
  });

  // First dispatch sends exactly once despite duplicate raw token doc
  const first = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_dup_ok" }),
    }),
    createEnv()
  );
  assert.equal(first.status, 200);
  assert.equal(mock.fcmCalls.length, 1);

  // Second dispatch on ACCEPTED_BY_FCM is deduplicated with zero additional FCM calls
  const second = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_dup_ok", retry: true }),
    }),
    createEnv()
  );
  assert.equal(second.status, 200);
  const secondBody = await second.json();
  assert.equal(secondBody.deduplicated, true);
  assert.equal(mock.fcmCalls.length, 1);

  // Active PROCESSING (<90s) returns 202 deduplicated
  const activeProc = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_active_proc" }),
    }),
    createEnv()
  );
  assert.equal(activeProc.status, 202);
  const procBody = await activeProc.json();
  assert.equal(procBody.deduplicated, true);
  assert.equal(mock.fcmCalls.length, 1);
});

// ============================================================================
// 10. Partial FCM failure accounting & idempotent retry of unsent tokens only
// ============================================================================
test("10. Partial FCM failure recorded as PARTIAL_FAILURE and retry sends only unsent token", async () => {
  let failSecondToken = true;
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: {
      stu_1: [
        { tokenId: "tok_good", token: "fcm_token_good_device_000001" },
        { tokenId: "tok_flaky", token: "fcm_token_flaky_device_00002" },
      ],
    },
    campaigns: { camp_partial: makeBaseCampaign({ id: "camp_partial" }) },
    hooks: {
      onFcmSend: async (payload) => {
        if (payload.message.token === "fcm_token_flaky_device_00002" && failSecondToken) {
          return new Response(
            JSON.stringify({
              error: {
                code: 503,
                status: "UNAVAILABLE",
                message: "FCM temporarily unavailable",
                details: [{ errorCode: "UNAVAILABLE" }],
              },
            }),
            { status: 503, headers: { "Content-Type": "application/json" } }
          );
        }
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // Attempt 1 -> PARTIAL_FAILURE (1 accepted, 1 transient failed)
  const r1 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_partial" }),
    }),
    createEnv()
  );
  assert.equal(r1.status, 200);
  const b1 = await r1.json();
  assert.equal(b1.status, "PARTIAL_FAILURE");
  assert.equal(b1.deliveryOutcome, "FCM_PARTIAL_ACCEPTED");
  assert.equal(b1.fcmAcceptedCount, 1);
  assert.equal(b1.fcmFailedCount, 1);
  assert.equal(b1.fcmTransientFailedCount, 1);
  assert.equal(b1.invalidTokensCleanedCount, 0);
  assert.equal(mock.fcmCalls.length, 2);

  // Attempt 2 -> flaky token now succeeds; tok_good MUST NOT be sent again
  failSecondToken = false;
  const r2 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_partial", retry: true }),
    }),
    createEnv()
  );
  assert.equal(r2.status, 200);
  const b2 = await r2.json();
  assert.equal(b2.status, "ACCEPTED_BY_FCM");
  assert.equal(b2.fcmAcceptedCount, 2);
  assert.equal(b2.fcmFailedCount, 0);
  assert.equal(mock.fcmCalls.length, 3, "Retry must only call FCM for the 1 previously unsent token");
  assert.equal(mock.fcmCalls[2].message.token, "fcm_token_flaky_device_00002");
});

// ============================================================================
// 11. Complete FCM failure accounting
// ============================================================================
test("11. Complete FCM failure marks campaign FAILED (FCM_ALL_FAILED), never ACCEPTED_BY_FCM", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_all_fail_000000001" }],
    },
    campaigns: { camp_all_fail: makeBaseCampaign({ id: "camp_all_fail" }) },
    hooks: {
      onFcmSend: async () =>
        new Response(
          JSON.stringify({
            error: {
              code: 500,
              status: "INTERNAL",
              message: "Internal FCM error",
              details: [{ errorCode: "INTERNAL" }],
            },
          }),
          { status: 500, headers: { "Content-Type": "application/json" } }
        ),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_all_fail" }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.ok, false);
  assert.equal(body.status, "FAILED");
  assert.equal(body.deliveryOutcome, "FCM_ALL_FAILED");
  assert.equal(body.fcmAcceptedCount, 0);
  assert.equal(body.fcmFailedCount, 1);
  // Transient error must NOT delete the token
  assert.ok(mock.getDocData("users/stu_1/fcm_tokens/tok_1"));
});

// ============================================================================
// 12. Invalid / unregistered token cleanup
// ============================================================================
test("12. Invalid and UNREGISTERED tokens are deleted from Firestore while valid/transient tokens remain", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: {
      stu_1: [
        { tokenId: "tok_valid", token: "fcm_token_valid_device_00001" },
        { tokenId: "tok_unreg", token: "fcm_token_unregistered_00002" },
        { tokenId: "tok_badarg", token: "fcm_token_invalid_arg_000003" },
      ],
    },
    campaigns: { camp_clean: makeBaseCampaign({ id: "camp_clean" }) },
    hooks: {
      onFcmSend: async (payload) => {
        if (payload.message.token === "fcm_token_unregistered_00002") {
          return new Response(
            JSON.stringify({
              error: {
                code: 404,
                status: "NOT_FOUND",
                message: "Requested entity was not found.",
                details: [{ errorCode: "UNREGISTERED" }],
              },
            }),
            { status: 404, headers: { "Content-Type": "application/json" } }
          );
        }
        if (payload.message.token === "fcm_token_invalid_arg_000003") {
          return new Response(
            JSON.stringify({
              error: {
                code: 400,
                status: "INVALID_ARGUMENT",
                message: "The registration token is not a valid FCM registration token",
                details: [{ errorCode: "INVALID_ARGUMENT" }],
              },
            }),
            { status: 400, headers: { "Content-Type": "application/json" } }
          );
        }
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_clean" }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.status, "PARTIAL_FAILURE");
  assert.equal(body.fcmAcceptedCount, 1);
  assert.equal(body.fcmFailedCount, 2);
  assert.equal(body.fcmPermanentFailedCount, 2);
  assert.equal(body.invalidTokensCleanedCount, 2);

  assert.ok(mock.getDocData("users/stu_1/fcm_tokens/tok_valid"), "Valid token must stay");
  assert.equal(mock.getDocData("users/stu_1/fcm_tokens/tok_unreg"), null, "UNREGISTERED token must be deleted");
  assert.equal(mock.getDocData("users/stu_1/fcm_tokens/tok_badarg"), null, "Invalid token must be deleted");
});

// ============================================================================
// 13. Retryable error handling (transient final PATCH recovery, token lookup failure, stale 90s recovery)
// ============================================================================
test("13. Retryable error handling: single transient final PATCH recovers, token lookup failure is never masked, stale >90s PROCESSING recovers", async () => {
  // 13a. Single transient 503 on final PATCH recovers on bounded retry
  let patchCount = 0;
  let now = Date.parse("2026-12-05T14:00:00.000Z");
  const mock1 = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    nowMs: () => now,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "t1", token: "fcm_token_recover_0000000001" }] },
    campaigns: {
      camp_stale_recover: makeBaseCampaign({
        id: "camp_stale_recover",
        status: "PROCESSING",
        batchInFlight: true,
        updatedAt: firestoreTimestamp(new Date(now - STALE_PROCESSING_TIMEOUT_MS - 5000).toISOString()),
      }),
    },
    hooks: {
      onPatchDoc: async (relPath) => {
        if (relPath === "notification_campaigns/camp_stale_recover") {
          patchCount += 1;
          if (patchCount === 2) {
            return new Response(
              JSON.stringify({ error: { code: 503, status: "UNAVAILABLE", message: "Transient glitch" } }),
              { status: 503, headers: { "Content-Type": "application/json" } }
            );
          }
        }
        return null;
      },
    },
  });

  const worker1 = createPushWorkerV4({
    fetchImpl: mock1.fetchImpl,
    cryptoImpl: webcrypto,
    nowMs: () => now,
    logger: mock1.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(now / 1000),
  });

  const r1 = await worker1.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_stale_recover", retry: true }),
    }),
    createEnv()
  );
  assert.equal(r1.status, 200);
  const b1 = await r1.json();
  assert.equal(b1.status, "ACCEPTED_BY_FCM");
  assert.equal(patchCount, 3, "Lock + failed final PATCH + succeeded retry final PATCH");

  // 13b. Token lookup 503 failure is explicitly reported as TOKEN_LOOKUP_FAILED (never silent NO_ACTIVE_TOKENS)
  const mock2 = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    campaigns: { camp_tok_err: makeBaseCampaign({ id: "camp_tok_err" }) },
    hooks: {
      onListTokens: async () =>
        new Response(
          JSON.stringify({ error: { code: 503, status: "UNAVAILABLE", message: "Firestore read unavailable" } }),
          { status: 503, headers: { "Content-Type": "application/json" } }
        ),
    },
  });

  const worker2 = createPushWorkerV4({
    fetchImpl: mock2.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock2.logger,
    sleepImpl: async () => {},
  });

  const adminTokenNow = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });
  const r2 = await worker2.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminTokenNow}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_tok_err" }),
    }),
    createEnv()
  );
  assert.equal(r2.status, 200);
  const b2 = await r2.json();
  assert.equal(b2.status, "FAILED");
  assert.equal(b2.deliveryOutcome, "TOKEN_LOOKUP_FAILED");
});

// ============================================================================
// 14. Cursor continuation across >50 recipients strictly under Free Tier cap
// ============================================================================
test("14. Cursor continuation delivers to 60 recipients across multiple batches (<50 subrequests/invocation) with zero duplicates", async () => {
  const users = [{ id: "admin_1", role: "ADMIN", isActive: true }];
  const tokensByUid = {};
  for (let i = 1; i <= 60; i += 1) {
    const uid = `student_${String(i).padStart(3, "0")}`;
    users.push({ id: uid, role: "STUDENT", isActive: true, semesterOrYear: 1 });
    tokensByUid[uid] = [{ tokenId: `tok_${i}`, token: `fcm_cursor_token_${String(i).padStart(6, "0")}` }];
  }

  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users,
    tokensByUid,
    campaigns: {
      camp_large: makeBaseCampaign({
        id: "camp_large",
        targetMode: "SEMESTER_WISE",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [1],
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });
  const env = createEnv({ MAX_SUBREQUESTS_PER_INVOCATION: "36" });

  let invocations = 0;
  let lastBody = null;
  while (invocations < 25) {
    invocations += 1;
    const resp = await worker.fetch(
      new Request("https://v4.example.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ campaignId: "camp_large", retry: invocations > 1 }),
      }),
      env
    );
    lastBody = await resp.json();
    assert.ok(
      lastBody.subrequestsUsed <= 36 && lastBody.subrequestsUsed < 50,
      `Subrequests per invocation must stay <= 36 and < 50 (got ${lastBody.subrequestsUsed})`
    );
    assert.equal(resp.status, 200, "Clean continuation and completion must both return HTTP 200 for Android v1.2");
    if (!lastBody.hasMore) {
      assert.equal(lastBody.completed, true);
      break;
    }
    assert.equal(lastBody.completed, false);
    assert.equal(lastBody.deduplicated, false);
    assert.equal(lastBody.status, "QUEUED");
    assert.equal(lastBody.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");
    const persistedMid = mock.getDocData("notification_campaigns/camp_large");
    assert.equal(persistedMid.status, "QUEUED");
    assert.equal(persistedMid.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");
    assert.equal(persistedMid.batchInFlight, false);
    assert.equal(persistedMid.hasMoreRecipients, true);
  }

  assert.ok(invocations >= 3, `Expected multi-batch cursor continuation, ran ${invocations} batch(es)`);
  assert.equal(lastBody.status, "ACCEPTED_BY_FCM");
  assert.equal(lastBody.targetUserCount, 60);
  assert.equal(lastBody.inboxWrittenCount, 60);
  assert.equal(lastBody.fcmAcceptedCount, 60);
  assert.equal(lastBody.fcmFailedCount, 0);
  assert.equal(mock.fcmCalls.length, 60, "Must send exactly once per recipient with zero duplicates");
  const uniqueTargetUids = new Set(mock.fcmCalls.map((c) => c.message.data.targetUid));
  assert.equal(uniqueTargetUids.size, 60);
});

// ============================================================================
// 16 & 17. Automatic PYQ campaign metadata & preserved createdAt timestamp
// ============================================================================
test("16, 17. Automatic PYQ publication creates exact metadata, deep-link payload, and preserves createdAt for Campaign History", async () => {
  let clock = Date.parse("2026-12-05T09:00:00.000Z");
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    nowMs: () => clock,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "tok_1", token: "fcm_token_pyq_student_000001" }] },
  });

  const fsClient = createFirestoreClient({
    projectId: PROJECT_ID,
    accessToken: TEST_ACCESS_TOKEN,
    fetchImpl: mock.fetchImpl,
    subrequestTracker: createSubrequestTracker(40),
    sleepImpl: async () => {},
  });

  const created = await ensurePublicationCampaign({
    firestoreClient: fsClient,
    publicationEvent: {
      resourceType: "PREVIOUS_YEAR_PAPER",
      resourceId: "ruhs_2025_anatomy_sem1",
      title: "Anatomy & Physiology 2025",
      status: "PUBLISHED",
      previousStatus: "VERIFIED",
      wasAlreadyPublished: false,
      publishSucceeded: true,
      targetSemesters: [1],
      universityId: "uni_ruhs",
      universityName: "RUHS",
    },
    createdByUid: "admin_1",
    createdByName: "Dr. Admin",
    nowMs: () => clock,
  });

  assert.equal(created.ok, true);
  assert.equal(created.created, true);
  assert.equal(created.campaign.id, "pub_pyq_ruhs_2025_anatomy_sem1");
  assert.equal(created.campaign.category, "NEW_PYQ_PAPER");
  assert.equal(created.campaign.isAutomatic, true);
  assert.deepEqual(created.campaign.targetSemesters, [1]);
  assert.equal(created.campaign.createdAt, "2026-12-05T09:00:00.000Z");

  // Advance clock by 5 minutes before dispatch to verify createdAt stays untouched while updatedAt/processedAt advance
  clock = Date.parse("2026-12-05T09:05:00.000Z");
  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    nowMs: () => clock,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(clock / 1000),
  });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "pub_pyq_ruhs_2025_anatomy_sem1" }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.status, "ACCEPTED_BY_FCM");
  assert.equal(body.createdAt, "2026-12-05T09:00:00.000Z", "createdAt must remain unchanged");
  assert.equal(body.updatedAt, "2026-12-05T09:05:00.000Z");
  assert.equal(body.processedAt, "2026-12-05T09:05:00.000Z");

  // Verify FCM deep-link payload & Android channel
  assert.equal(mock.fcmCalls.length, 1);
  const sentMsg = mock.fcmCalls[0].message;
  assert.equal(sentMsg.android.notification.channel_id, "nursing_pyq_v2");
  assert.equal(sentMsg.android.notification.tag, "pub_pyq_ruhs_2025_anatomy_sem1");
  assert.equal(sentMsg.data.category, "NEW_PYQ_PAPER");
  assert.equal(sentMsg.data.resourceType, "PREVIOUS_YEAR_PAPER");
  assert.equal(sentMsg.data.deepLinkRoute, "pyq");
  assert.equal(sentMsg.data.contentId, "ruhs_2025_anatomy_sem1");
  assert.equal(sentMsg.data.contentTitle, "Anatomy & Physiology 2025");
  assert.equal(sentMsg.data.universityId, "uni_ruhs");
  assert.equal(sentMsg.data.targetUid, "stu_1");
});

// ============================================================================
// 18 & 19. No notification for draft/verify/failed, and no duplicate republish
// ============================================================================
test("18, 19. Draft, verify-only, failed publish, and duplicate republish are rejected without creating/overwriting campaigns", async () => {
  const draftCheck = evaluatePublicationNotificationEligibility({
    resourceType: "BOOK",
    resourceId: "book_draft_1",
    title: "Fundamentals Draft",
    status: "DRAFT",
    publishSucceeded: true,
    targetSemesters: [1],
  });
  assert.equal(draftCheck.eligible, false);
  assert.equal(draftCheck.reason, "DRAFT_RESOURCE_EXCLUDED");

  const verifyOnlyCheck = evaluatePublicationNotificationEligibility({
    resourceType: "PREVIOUS_YEAR_PAPER",
    resourceId: "pyq_verify_1",
    title: "Verified Only PYQ",
    status: "VERIFIED",
    publishSucceeded: true,
    targetSemesters: [2],
  });
  assert.equal(verifyOnlyCheck.eligible, false);
  assert.equal(verifyOnlyCheck.reason, "VERIFY_ONLY_ACTION_EXCLUDED");

  const failedPubCheck = evaluatePublicationNotificationEligibility({
    resourceType: "SYLLABUS",
    resourceId: "syl_fail_1",
    title: "Failed Upload Syllabus",
    status: "PUBLISHED",
    publishSucceeded: false,
    targetSemesters: [1],
  });
  assert.equal(failedPubCheck.eligible, false);
  assert.equal(failedPubCheck.reason, "PUBLICATION_FAILED");

  const republishCheck = evaluatePublicationNotificationEligibility({
    resourceType: "RESEARCH_PAPER",
    resourceId: "res_1",
    title: "Already Published Paper",
    status: "PUBLISHED",
    previousStatus: "PUBLISHED",
    wasAlreadyPublished: true,
    publishSucceeded: true,
  });
  assert.equal(republishCheck.eligible, false);
  assert.equal(republishCheck.reason, "DUPLICATE_REPUBLISH_EXCLUDED");

  // Second ensurePublicationCampaign call for an already-existing campaign does not overwrite createdAt
  let clock = Date.parse("2026-12-05T10:00:00.000Z");
  const mock = createMockBackend({ publicJwk: sharedKeys.publicJwk, nowMs: () => clock });
  const fsClient = createFirestoreClient({
    projectId: PROJECT_ID,
    accessToken: TEST_ACCESS_TOKEN,
    fetchImpl: mock.fetchImpl,
    subrequestTracker: createSubrequestTracker(40),
    sleepImpl: async () => {},
  });

  const pubEvent = {
    resourceType: "BOOK",
    resourceId: "book_101",
    title: "Medical Surgical Nursing",
    status: "PUBLISHED",
    previousStatus: "DRAFT",
    wasAlreadyPublished: false,
    publishSucceeded: true,
    targetSemesters: [3],
  };

  const first = await ensurePublicationCampaign({
    firestoreClient: fsClient,
    publicationEvent: pubEvent,
    createdByUid: "admin_1",
    nowMs: () => clock,
  });
  assert.equal(first.created, true);

  clock = Date.parse("2026-12-05T11:30:00.000Z");
  const second = await ensurePublicationCampaign({
    firestoreClient: fsClient,
    publicationEvent: pubEvent,
    createdByUid: "admin_1",
    nowMs: () => clock,
  });
  assert.equal(second.ok, true);
  assert.equal(second.created, false);
  assert.equal(second.duplicate, true);
  assert.equal(second.campaign.createdAt, "2026-12-05T10:00:00.000Z");
});

// ============================================================================
// 20. Secrets never exposed in logs or HTTP responses
// ============================================================================
test("20. Secrets, private keys, JWTs, and access tokens are never exposed in /health, error responses, or logs", async () => {
  const secretNeedle = "SUPER_SECRET_PRIVATE_KEY_BODY_99999";
  const leakedErrorMsg =
    `Upstream failure Bearer eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiJ9.sig1234567890 ` +
    `-----BEGIN PRIVATE KEY-----\n${secretNeedle}\n-----END PRIVATE KEY----- ` +
    `assertion=secret_jwt_assertion&access_token=ya29.secret_oauth_token`;

  const redacted = sanitizeError(leakedErrorMsg);
  assert.equal(redacted.includes(secretNeedle), false);
  assert.equal(redacted.includes("ya29.secret_oauth_token"), false);
  assert.equal(redacted.includes("secret_jwt_assertion"), false);
  assert.equal(redacted.includes("eyJhbGciOiJSUzI1NiJ9"), false);

  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [{ id: "admin_1", role: "ADMIN", isActive: true }],
    campaigns: { camp_leak: makeBaseCampaign({ id: "camp_leak" }) },
    hooks: {
      onListUsers: async () =>
        new Response(
          JSON.stringify({ error: { code: 500, message: leakedErrorMsg } }),
          { status: 500, headers: { "Content-Type": "application/json" } }
        ),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const env = createEnv();

  // /health reveals zero secret fields or private key material
  const healthResp = await worker.fetch(new Request("https://v4.example.workers.dev/health"), env);
  assert.equal(healthResp.status, 200);
  const healthText = await healthResp.text();
  assert.equal(healthText.includes("PRIVATE KEY"), false);
  assert.equal(healthText.includes("FIREBASE_SERVICE_ACCOUNT_JSON"), false);
  assert.equal(healthText.includes("client_email"), false);
  const healthJson = JSON.parse(healthText);
  assert.equal(healthJson.version, "v4");
  assert.equal(healthJson.configured, true);

  // Trigger error path and verify neither HTTP response nor structured logs leak secrets
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });
  const dispatchResp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_leak" }),
    }),
    env
  );
  const dispatchText = await dispatchResp.text();
  assert.equal(dispatchText.includes(secretNeedle), false);
  assert.equal(dispatchText.includes("ya29.secret_oauth_token"), false);
  assert.equal(dispatchText.includes("secret_jwt_assertion"), false);

  const allLogs = mock.logEntries.map((e) => e.line).join("\n");
  assert.equal(allLogs.includes(secretNeedle), false);
  assert.equal(allLogs.includes("ya29.secret_oauth_token"), false);
  assert.equal(allLogs.includes("secret_jwt_assertion"), false);
  assert.equal(allLogs.includes(TEST_ACCESS_TOKEN), false);
});

// ============================================================================
// 21. No false success response (zero recipients / zero active tokens)
// ============================================================================
test("21. Zero eligible recipients returns FAILED (NO_ELIGIBLE_RECIPIENTS) and zero tokens returns PARTIAL_FAILURE (NO_ACTIVE_TOKENS)", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_no_tok", role: "STUDENT", isActive: true, semesterOrYear: 5 },
    ],
    tokensByUid: {},
    campaigns: {
      camp_zero_users: makeBaseCampaign({
        id: "camp_zero_users",
        targetMode: "SEMESTER_WISE",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [8],
      }),
      camp_no_tokens: makeBaseCampaign({
        id: "camp_no_tokens",
        targetMode: "SEMESTER_WISE",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [5],
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // Zero eligible recipients -> FAILED / NO_ELIGIBLE_RECIPIENTS
  const rZero = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_zero_users" }),
    }),
    createEnv()
  );
  const bZero = await rZero.json();
  assert.equal(bZero.ok, false);
  assert.equal(bZero.status, "FAILED");
  assert.equal(bZero.deliveryOutcome, "NO_ELIGIBLE_RECIPIENTS");

  // Eligible recipient with zero active FCM tokens -> PARTIAL_FAILURE / NO_ACTIVE_TOKENS
  const rNoTok = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_no_tokens" }),
    }),
    createEnv()
  );
  const bNoTok = await rNoTok.json();
  assert.equal(bNoTok.status, "PARTIAL_FAILURE");
  assert.equal(bNoTok.deliveryOutcome, "NO_ACTIVE_TOKENS");
  assert.equal(bNoTok.targetUserCount, 1);
  assert.equal(bNoTok.inboxWrittenCount, 1);
  assert.equal(bNoTok.fcmAcceptedCount, 0);
});

// ============================================================================
// 22. Campaign status endpoint authorization & response validation
// ============================================================================
test("22. GET /campaign-status enforces active Admin auth and returns authoritative status, counts, and timestamps", async () => {
  const now = Date.parse("2026-12-05T15:00:00.000Z");
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    nowMs: () => now,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    campaigns: {
      camp_status_1: makeBaseCampaign({
        id: "camp_status_1",
        status: "PROCESSING",
        deliveryOutcome: "IN_PROGRESS",
        targetUserCount: 25,
        inboxWrittenCount: 25,
        fcmAcceptedCount: 22,
        fcmFailedCount: 3,
        attemptCount: 1,
        batchCount: 1,
        hasMoreRecipients: true,
        continuationPageToken: "25",
        continuationLastUid: "student_025",
        updatedAt: firestoreTimestamp(new Date(now - 120_000).toISOString()),
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    nowMs: () => now,
    logger: mock.logger,
    authCache: createAuthCache(),
    sleepImpl: async () => {},
  });
  const env = createEnv();

  // Unauthenticated -> 401
  const unauth = await worker.fetch(
    new Request("https://v4.example.workers.dev/campaign-status?campaignId=camp_status_1"),
    env
  );
  assert.equal(unauth.status, 401);

  // Student -> 403
  const stuToken = await sharedKeys.signFirebaseIdToken({
    uid: "stu_1",
    nowSec: Math.floor(now / 1000),
  });
  const forbidden = await worker.fetch(
    new Request("https://v4.example.workers.dev/campaign-status?campaignId=camp_status_1", {
      headers: { Authorization: `Bearer ${stuToken}` },
    }),
    env
  );
  assert.equal(forbidden.status, 403);

  // Admin -> invalid campaignId -> 400
  const adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(now / 1000),
  });
  const badId = await worker.fetch(
    new Request("https://v4.example.workers.dev/campaign-status?campaignId=../evil", {
      headers: { Authorization: `Bearer ${adminToken}` },
    }),
    env
  );
  assert.equal(badId.status, 400);

  // Admin -> missing campaign -> 404
  const missing = await worker.fetch(
    new Request("https://v4.example.workers.dev/campaign-status?campaignId=missing_campaign_99", {
      headers: { Authorization: `Bearer ${adminToken}` },
    }),
    env
  );
  assert.equal(missing.status, 404);

  // Admin -> valid query parameter -> 200
  const okQuery = await worker.fetch(
    new Request("https://v4.example.workers.dev/campaign-status?campaignId=camp_status_1", {
      headers: { Authorization: `Bearer ${adminToken}` },
    }),
    env
  );
  assert.equal(okQuery.status, 200);
  const statusBody = await okQuery.json();
  assert.equal(statusBody.ok, true);
  assert.equal(statusBody.workerVersion, "v4");
  assert.equal(statusBody.campaignId, "camp_status_1");
  assert.equal(statusBody.status, "PROCESSING");
  assert.equal(statusBody.isStaleProcessing, true);
  assert.equal(statusBody.hasMore, true);
  assert.equal(statusBody.fcmAcceptedCount, 22);
  assert.equal(statusBody.fcmFailedCount, 3);
  assert.deepEqual(statusBody.nextCursor, { pageToken: "25", lastProcessedUid: "student_025" });

  // Admin -> path parameter form /campaign-status/<id> -> 200
  const okPath = await worker.fetch(
    new Request("https://v4.example.workers.dev/campaign-status/camp_status_1", {
      headers: { Authorization: `Bearer ${adminToken}` },
    }),
    env
  );
  assert.equal(okPath.status, 200);
});

// ============================================================================
// 23. Optimistic lock race (412) returns 202 deduplicated with zero FCM calls
// ============================================================================
test("23. Optimistic lock race (412 precondition failed) returns 202 deduplicated without sending FCM", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "t1", token: "fcm_token_race_000000000001" }] },
    campaigns: { camp_race: makeBaseCampaign({ id: "camp_race" }) },
    hooks: {
      onPatchDoc: async (relPath) => {
        if (relPath === "notification_campaigns/camp_race") {
          return new Response(
            JSON.stringify({ error: { code: 412, status: "FAILED_PRECONDITION", message: "updateTime mismatch" } }),
            { status: 412, headers: { "Content-Type": "application/json" } }
          );
        }
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_race" }),
    }),
    createEnv()
  );
  assert.equal(resp.status, 202);
  const body = await resp.json();
  assert.equal(body.deduplicated, true);
  assert.equal(mock.fcmCalls.length, 0);
});

// ============================================================================
// 24. Non-retryable final PATCH (403 -> 502) and inbox :commit failure never report false success
// ============================================================================
test("24. Non-retryable finalization 403 returns 502 without retry, and inbox :commit failure never reports ACCEPTED_BY_FCM", async () => {
  let finalAttempts = 0;
  const mock502 = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "t1", token: "fcm_token_502_0000000000001" }] },
    campaigns: { camp_502: makeBaseCampaign({ id: "camp_502" }) },
    hooks: {
      onPatchDoc: async (relPath) => {
        if (relPath === "notification_campaigns/camp_502") {
          finalAttempts += 1;
          if (finalAttempts >= 2) {
            return new Response(
              JSON.stringify({ error: { code: 403, status: "PERMISSION_DENIED", message: "Permission denied" } }),
              { status: 403, headers: { "Content-Type": "application/json" } }
            );
          }
        }
        return null;
      },
    },
  });

  const worker502 = createPushWorkerV4({
    fetchImpl: mock502.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock502.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp502 = await worker502.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_502" }),
    }),
    createEnv()
  );
  assert.equal(resp502.status, 502);
  assert.equal(finalAttempts, 2, "Non-retryable 403 must not waste a retry");
  const body502 = await resp502.json();
  assert.equal(body502.ok, false);
  assert.equal(body502.finalizationFailed, true);
  assert.equal(body502.retryable, false);

  // Pre-FCM inbox :commit failure must abort BEFORE any FCM send -> FAILED (INBOX_COMMIT_FAILED)
  const mockCommitFail = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "t1", token: "fcm_token_commit_fail_000001" }] },
    campaigns: { camp_commit_fail: makeBaseCampaign({ id: "camp_commit_fail" }) },
    hooks: {
      onCommit: async () =>
        new Response(
          JSON.stringify({ error: { code: 500, status: "INTERNAL", message: "Commit failed" } }),
          { status: 500, headers: { "Content-Type": "application/json" } }
        ),
    },
  });

  const workerCommit = createPushWorkerV4({
    fetchImpl: mockCommitFail.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mockCommitFail.logger,
    sleepImpl: async () => {},
  });
  const respCommit = await workerCommit.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_commit_fail" }),
    }),
    createEnv()
  );
  assert.equal(respCommit.status, 200);
  const bodyCommit = await respCommit.json();
  assert.equal(bodyCommit.status, "FAILED");
  assert.equal(bodyCommit.deliveryOutcome, "INBOX_COMMIT_FAILED");
  assert.equal(mockCommitFail.fcmCalls.length, 0, "Pre-FCM commit failure must send ZERO FCM messages");
});

// ============================================================================
// 25. BLOCKER 1: Android v1.2 PushDispatchClient / ContinuationWork contract (QUEUED & PARTIAL_FAILURE)
// ============================================================================
test("25. Android v1.2 continuation contract matches PushDispatchClient.kt for clean QUEUED and PARTIAL_FAILURE pauses", async () => {
  const users = [{ id: "admin_1", role: "ADMIN", isActive: true }];
  const tokensByUid = {};
  for (let i = 1; i <= 10; i += 1) {
    const uid = `stu_v12_${String(i).padStart(2, "0")}`;
    users.push({ id: uid, role: "STUDENT", isActive: true, semesterOrYear: 1 });
    tokensByUid[uid] = [{ tokenId: `tok_${i}`, token: `fcm_v12_contract_token_${String(i).padStart(4, "0")}` }];
  }

  let failFirstToken = true;
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users,
    tokensByUid,
    campaigns: {
      camp_v12_partial: makeBaseCampaign({
        id: "camp_v12_partial",
        targetMode: "SEMESTER_WISE",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [1],
      }),
    },
    hooks: {
      onFcmSend: async (payload) => {
        if (failFirstToken && payload.message.token === "fcm_v12_contract_token_0001") {
          failFirstToken = false;
          return new Response(
            JSON.stringify({
              error: { code: 503, status: "UNAVAILABLE", message: "Transient FCM error", details: [{ errorCode: "UNAVAILABLE" }] },
            }),
            { status: 503, headers: { "Content-Type": "application/json" } }
          );
        }
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // Mirror exact Android PushDispatchClient.kt classification logic (lines 33-41)
  function classifyLikeAndroidV12(httpStatus, body) {
    const status = body.status;
    const isBatchContinuationRequired =
      Boolean(body.hasMore) && status !== "PROCESSING" && status !== "ACCEPTED_BY_FCM";
    const isCleanBatchPause =
      isBatchContinuationRequired &&
      (body.deliveryOutcome === "BATCH_CONTINUATION_REQUIRED" || (Boolean(body.ok) && status !== "FAILED"));
    const isActiveProcessingDeduplicated = httpStatus === 202 || status === "PROCESSING";
    return { isBatchContinuationRequired, isCleanBatchPause, isActiveProcessingDeduplicated };
  }

  // Batch 1 pauses with PARTIAL_FAILURE due to token 1 transient error
  const r1 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_v12_partial" }),
    }),
    createEnv({ MAX_SUBREQUESTS_PER_INVOCATION: "18" })
  );
  assert.equal(r1.status, 200);
  const b1 = await r1.json();
  assert.equal(b1.hasMore, true);
  assert.equal(b1.completed, false);
  assert.equal(b1.status, "PARTIAL_FAILURE");
  assert.equal(b1.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");

  const c1 = classifyLikeAndroidV12(r1.status, b1);
  assert.equal(c1.isBatchContinuationRequired, true);
  assert.equal(c1.isCleanBatchPause, true);
  assert.equal(c1.isActiveProcessingDeduplicated, false);

  const fsDoc1 = mock.getDocData("notification_campaigns/camp_v12_partial");
  assert.equal(fsDoc1.status, "PARTIAL_FAILURE", "Firestore status must match response status");
  assert.equal(fsDoc1.batchInFlight, false);
  assert.equal(fsDoc1.hasMoreRecipients, true);
});

// ============================================================================
// 26. BLOCKER 2: Pre-FCM inbox checkpoint executes BEFORE FCM, and 409 aborts with 0 FCM sends
// ============================================================================
test("26. Inbox intent checkpoint with inFlightTokenIds commits BEFORE FCM, and 409 conflict sends ZERO FCM", async () => {
  const callOrder = [];
  let preCommitPayload = null;
  let postCommitPayload = null;

  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "tok_order_1", token: "fcm_token_order_check_000001" }] },
    campaigns: { camp_order: makeBaseCampaign({ id: "camp_order" }) },
    hooks: {
      onCommit: async (_url, options) => {
        const body = JSON.parse(options.body || "{}");
        const firstWrite = body.writes?.[0];
        const hasExistsFalse = firstWrite?.currentDocument?.exists === false;
        if (hasExistsFalse) {
          callOrder.push("PRE_FCM_COMMIT");
          preCommitPayload = firstWrite;
        } else {
          callOrder.push("POST_FCM_COMMIT");
          postCommitPayload = firstWrite;
        }
        return null;
      },
      onFcmSend: async () => {
        callOrder.push("FCM_SEND");
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_order" }),
    }),
    createEnv()
  );
  assert.equal(resp.status, 200);
  assert.deepEqual(callOrder, ["PRE_FCM_COMMIT", "FCM_SEND", "POST_FCM_COMMIT"]);

  const preFields = parseFirestoreFields(preCommitPayload.update.fields);
  assert.equal(preFields.pushDispatchStatus, "DISPATCHING");
  assert.deepEqual(preFields.inFlightTokenIds, ["tok_order_1"]);

  // Post-FCM commit must use updateMask ONLY (no exists: false precondition)
  assert.equal(postCommitPayload.currentDocument, undefined);
  assert.ok(Array.isArray(postCommitPayload.updateMask?.fieldPaths));
  const postFields = parseFirestoreFields(postCommitPayload.update.fields);
  assert.equal(postFields.pushDispatchStatus, "ACCEPTED");
  assert.deepEqual(postFields.sentTokenIds, ["tok_order_1"]);
  assert.deepEqual(postFields.inFlightTokenIds, []);

  // 26b: Pre-FCM 409 conflict aborts with ZERO FCM sends and clean pause
  const mockConflict = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "tok_c", token: "fcm_token_conflict_000000001" }] },
    campaigns: { camp_conflict: makeBaseCampaign({ id: "camp_conflict" }) },
    hooks: {
      onCommit: async () =>
        new Response(
          JSON.stringify({ error: { code: 409, status: "ALREADY_EXISTS", message: "Inbox already exists" } }),
          { status: 409, headers: { "Content-Type": "application/json" } }
        ),
    },
  });
  const workerConflict = createPushWorkerV4({
    fetchImpl: mockConflict.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mockConflict.logger,
    sleepImpl: async () => {},
  });
  const rConf = await workerConflict.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_conflict" }),
    }),
    createEnv()
  );
  assert.equal(rConf.status, 200);
  const bConf = await rConf.json();
  assert.equal(bConf.hasMore, true);
  assert.equal(bConf.status, "QUEUED");
  assert.equal(bConf.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");
  assert.equal(mockConflict.fcmCalls.length, 0, "409 pre-commit conflict must make ZERO FCM calls");
});

// ============================================================================
// 27. BLOCKER 2: Post-FCM :commit failure leaves inFlightTokenIds durable so retry never duplicates
// ============================================================================
test("27. Post-FCM :commit failure preserves inFlightTokenIds so retry sends ZERO duplicate FCM messages", async () => {
  let commitCallCount = 0;
  let failPostCommit = true;
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "tok_post_fail", token: "fcm_token_post_commit_fail_1" }] },
    campaigns: { camp_post_fail: makeBaseCampaign({ id: "camp_post_fail" }) },
    hooks: {
      onCommit: async () => {
        commitCallCount += 1;
        // 1st commit is Pre-FCM (succeeds), 2nd commit is Post-FCM (fails 500)
        if (failPostCommit && commitCallCount === 2) {
          return new Response(
            JSON.stringify({ error: { code: 500, status: "INTERNAL", message: "Post-FCM commit failed" } }),
            { status: 500, headers: { "Content-Type": "application/json" } }
          );
        }
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // Run 1: Pre-FCM succeeds, FCM succeeds, Post-FCM fails -> PARTIAL_FAILURE / INBOX_COMMIT_FAILED
  const r1 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_post_fail" }),
    }),
    createEnv()
  );
  assert.equal(r1.status, 200);
  const b1 = await r1.json();
  assert.equal(b1.status, "PARTIAL_FAILURE");
  assert.equal(b1.deliveryOutcome, "INBOX_COMMIT_FAILED");
  assert.equal(mock.fcmCalls.length, 1);

  const inboxAfterFail = mock.getDocData("users/stu_1/notifications/camp_post_fail");
  assert.equal(inboxAfterFail.pushDispatchStatus, "DISPATCHING");
  assert.deepEqual(inboxAfterFail.inFlightTokenIds, ["tok_post_fail"]);

  // Run 2: Retry MUST NOT resend tok_post_fail (0 additional FCM calls) and must mark UNCERTAIN_OUTCOME
  failPostCommit = false;
  const r2 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_post_fail", retry: true }),
    }),
    createEnv()
  );
  assert.equal(r2.status, 200);
  const b2 = await r2.json();
  assert.equal(mock.fcmCalls.length, 1, "Retry after post-FCM commit failure must NOT duplicate FCM send");
  assert.equal(b2.deliveryOutcome, "UNCERTAIN_OUTCOME");
  assert.equal(b2.fcmUncertainCount, 1);
  assert.notEqual(b2.status, "ACCEPTED_BY_FCM");

  const inboxAfterRecovery = mock.getDocData("users/stu_1/notifications/camp_post_fail");
  assert.deepEqual(inboxAfterRecovery.inFlightTokenIds, []);
  assert.deepEqual(inboxAfterRecovery.uncertainTokenIds, ["tok_post_fail"]);
  assert.equal(inboxAfterRecovery.pushDispatchStatus, "UNCERTAIN");
});

// ============================================================================
// 28. BLOCKER 2: Worker crash between FCM send and post-FCM checkpoint (conservative recovery vs confirmed retryable)
// ============================================================================
test("28. Crash between FCM acceptance and post-FCM checkpoint skips inFlight tokens (no duplicate) while retrying confirmed retryable tokens", async () => {
  const now = Date.parse("2026-12-05T16:00:00.000Z");
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    nowMs: () => now,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
      { id: "stu_2", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: {
      stu_1: [
        { tokenId: "tok_crashed", token: "fcm_token_crashed_inflight_1" },
        { tokenId: "tok_fresh", token: "fcm_token_fresh_unsent_00002" },
      ],
      stu_2: [{ tokenId: "tok_retryable", token: "fcm_token_confirmed_retry_03" }],
    },
    inboxByKey: {
      "users/stu_1/notifications/camp_crash": {
        id: "camp_crash",
        campaignId: "camp_crash",
        pushDispatchStatus: "DISPATCHING",
        sentTokenIds: [],
        inFlightTokenIds: ["tok_crashed"],
        retryableFailedTokenIds: [],
        uncertainTokenIds: [],
      },
      "users/stu_2/notifications/camp_crash": {
        id: "camp_crash",
        campaignId: "camp_crash",
        pushDispatchStatus: "FAILED",
        sentTokenIds: [],
        inFlightTokenIds: [],
        retryableFailedTokenIds: ["tok_retryable"],
        uncertainTokenIds: [],
      },
    },
    campaigns: {
      camp_crash: makeBaseCampaign({
        id: "camp_crash",
        status: "PROCESSING",
        batchInFlight: true,
        updatedAt: firestoreTimestamp(new Date(now - STALE_PROCESSING_TIMEOUT_MS - 10_000).toISOString()),
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    nowMs: () => now,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(now / 1000),
  });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_crash", retry: true }),
    }),
    createEnv()
  );

  assert.equal(resp.status, 200);
  const body = await resp.json();
  const sentTokens = mock.fcmCalls.map((c) => c.message.token).sort();
  assert.deepEqual(
    sentTokens,
    ["fcm_token_confirmed_retry_03", "fcm_token_fresh_unsent_00002"],
    "Must NEVER resend crashed in-flight token, while still sending fresh & confirmed retryable tokens"
  );
  assert.equal(body.status, "PARTIAL_FAILURE");
  assert.equal(body.deliveryOutcome, "UNCERTAIN_OUTCOME");
  assert.equal(body.fcmAcceptedCount, 2);
  assert.equal(body.fcmUncertainCount, 1);

  const stu1Inbox = mock.getDocData("users/stu_1/notifications/camp_crash");
  assert.deepEqual(stu1Inbox.inFlightTokenIds, []);
  assert.deepEqual(stu1Inbox.uncertainTokenIds, ["tok_crashed"]);
  assert.deepEqual(stu1Inbox.sentTokenIds, ["tok_fresh"]);
  assert.equal(stu1Inbox.pushDispatchStatus, "PARTIAL");

  const stu2Inbox = mock.getDocData("users/stu_2/notifications/camp_crash");
  assert.equal(stu2Inbox.pushDispatchStatus, "ACCEPTED");
  assert.deepEqual(stu2Inbox.retryableFailedTokenIds, []);
  assert.deepEqual(stu2Inbox.sentTokenIds, ["tok_retryable"]);
});

// ============================================================================
// 29. BLOCKER 2: Mid-user cursor continuation on first user of page 1 & exact counter reconciliation
// ============================================================================
test("29. Mid-user cursor continuation on first user of page 1 delivers all 6 tokens once with zero counter inflation", async () => {
  const sixTokens = [];
  for (let i = 1; i <= 6; i += 1) {
    sixTokens.push({ tokenId: `tok_multi_${i}`, token: `fcm_multi_device_token_0000${i}` });
  }

  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_multi", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_multi: sixTokens },
    campaigns: { camp_mid_user: makeBaseCampaign({ id: "camp_mid_user" }) },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });
  const env = createEnv({ MAX_SUBREQUESTS_PER_INVOCATION: "16" });

  let batchNum = 0;
  let lastBody = null;
  while (batchNum < 10) {
    batchNum += 1;
    const resp = await worker.fetch(
      new Request("https://v4.example.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ campaignId: "camp_mid_user", retry: batchNum > 1 }),
      }),
      env
    );
    assert.equal(resp.status, 200);
    lastBody = await resp.json();
    assert.ok(lastBody.subrequestsUsed <= 16, `Used ${lastBody.subrequestsUsed} > 16`);
    if (!lastBody.hasMore) break;
    assert.equal(lastBody.status, "QUEUED");
    assert.equal(lastBody.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");
  }

  assert.ok(batchNum >= 2, `Expected mid-user split across >= 2 batches, ran ${batchNum}`);
  assert.equal(lastBody.status, "ACCEPTED_BY_FCM");
  assert.equal(lastBody.targetUserCount, 1, "targetUserCount must NOT inflate across mid-user continuation");
  assert.equal(lastBody.inboxWrittenCount, 1, "inboxWrittenCount must NOT inflate across mid-user continuation");
  assert.equal(lastBody.fcmAcceptedCount, 6);
  assert.equal(lastBody.fcmFailedCount, 0);
  assert.equal(mock.fcmCalls.length, 6, "All 6 tokens must be sent exactly once");
  assert.equal(new Set(mock.fcmCalls.map((c) => c.message.token)).size, 6);
});

// ============================================================================
// 30. BLOCKER 2: Legacy PROCESSING lock (no batchInFlight field) respects 90s timeout
// ============================================================================
test("30. Legacy PROCESSING campaign lacking batchInFlight enforces 90s lock (HTTP 202) and recovers safely after 90s", async () => {
  let clock = Date.parse("2026-12-05T17:00:00.000Z");
  const legacyCampaign = makeBaseCampaign({
    id: "camp_legacy_proc",
    status: "PROCESSING",
    hasMoreRecipients: true,
    updatedAt: firestoreTimestamp(new Date(clock - 30_000).toISOString()), // 30s ago (< 90s)
  });
  delete legacyCampaign.batchInFlight; // Simulate pre-V4 legacy campaign document

  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    nowMs: () => clock,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "tok_leg", token: "fcm_token_legacy_lock_000001" }] },
    campaigns: { camp_legacy_proc: legacyCampaign },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    nowMs: () => clock,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  let adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(clock / 1000),
  });

  // At 30s (< 90s), MUST return HTTP 202 deduplicated with 0 FCM calls
  const rActive = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_legacy_proc" }),
    }),
    createEnv()
  );
  assert.equal(rActive.status, 202);
  const bActive = await rActive.json();
  assert.equal(bActive.deduplicated, true);
  assert.equal(mock.fcmCalls.length, 0);

  // Advance clock +70s (total 100s >= 90s) -> recovers safely
  clock += 70_000;
  adminToken = await sharedKeys.signFirebaseIdToken({
    uid: "admin_1",
    nowSec: Math.floor(clock / 1000),
  });
  const rRecovered = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_legacy_proc", retry: true }),
    }),
    createEnv()
  );
  assert.equal(rRecovered.status, 200);
  const bRecovered = await rRecovered.json();
  assert.equal(bRecovered.status, "ACCEPTED_BY_FCM");
  assert.equal(mock.fcmCalls.length, 1);
});

// ============================================================================
// 31. BLOCKER 3: Cold-start auth subrequests counted accurately + Free Tier cap clamping
// ============================================================================
test("31. Cold-start JWKS & OAuth2 fetches are counted in shared subrequest tracker and budget is clamped below 50", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "tok_cold", token: "fcm_token_cold_start_0000001" }] },
    campaigns: { camp_cold: makeBaseCampaign({ id: "camp_cold" }) },
  });

  let rawFetchCount = 0;
  const spyingFetch = async (url, opts) => {
    rawFetchCount += 1;
    return mock.fetchImpl(url, opts);
  };

  // Fresh cold auth cache (zero cached JWKS or OAuth token)
  const worker = createPushWorkerV4({
    fetchImpl: spyingFetch,
    cryptoImpl: webcrypto,
    authCache: createAuthCache(),
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // Deliberately configure >50 to confirm Free Tier safety clamp to 44
  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_cold" }),
    }),
    createEnv({ MAX_SUBREQUESTS_PER_INVOCATION: "60" })
  );
  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.subrequestBudget, 44, "Budget must clamp to MAX_FREE_TIER_SUBREQUEST_BUDGET (44)");
  assert.equal(body.subrequestBreakdown.auth, 2, "Cold start must account for 1 JWKS + 1 OAuth2 fetch");
  assert.equal(
    body.subrequestsUsed,
    rawFetchCount,
    `Tracked subrequests (${body.subrequestsUsed}) must equal actual outbound fetch count (${rawFetchCount})`
  );
  assert.ok(rawFetchCount < 50);
});

// ============================================================================
// 32. BLOCKER 3 & 4: Mid-loop micro-batch flush budget strictly respected per invocation
// ============================================================================
test("32. Mid-loop micro-batch flushes strictly respect subrequest budget on every invocation", async () => {
  const users = [{ id: "admin_1", role: "ADMIN", isActive: true }];
  const tokensByUid = {};
  for (let i = 1; i <= 15; i += 1) {
    const uid = `stu_mid_${String(i).padStart(2, "0")}`;
    users.push({ id: uid, role: "STUDENT", isActive: true, semesterOrYear: 1 });
    tokensByUid[uid] = [{ tokenId: `tok_${i}`, token: `fcm_mid_flush_token_${String(i).padStart(6, "0")}` }];
  }

  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users,
    tokensByUid,
    campaigns: { camp_mid_flush: makeBaseCampaign({ id: "camp_mid_flush" }) },
  });

  let fetchCallsThisInvocation = 0;
  const spyingFetch = async (url, opts) => {
    fetchCallsThisInvocation += 1;
    return mock.fetchImpl(url, opts);
  };

  const worker = createPushWorkerV4({
    fetchImpl: spyingFetch,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });
  const env = createEnv({ MAX_SUBREQUESTS_PER_INVOCATION: "24" });

  let batches = 0;
  let lastBody = null;
  while (batches < 12) {
    batches += 1;
    fetchCallsThisInvocation = 0;
    const resp = await worker.fetch(
      new Request("https://v4.example.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ campaignId: "camp_mid_flush", retry: batches > 1 }),
      }),
      env
    );
    assert.equal(resp.status, 200);
    lastBody = await resp.json();
    assert.equal(lastBody.subrequestsUsed, fetchCallsThisInvocation);
    assert.ok(
      fetchCallsThisInvocation <= 24,
      `Batch ${batches} used ${fetchCallsThisInvocation} subrequests, exceeding budget 24`
    );
    if (!lastBody.hasMore) break;
  }

  assert.equal(lastBody.status, "ACCEPTED_BY_FCM");
  assert.equal(lastBody.fcmAcceptedCount, 15);
  assert.equal(mock.fcmCalls.length, 15);
});

// ============================================================================
// 33. BLOCKER 4: Finalization 2-subrequest reserve guarantees transient final PATCH retry succeeds at boundary
// ============================================================================
test("33. Reserved 2-subrequest finalization budget guarantees transient 503 final PATCH retry succeeds at tight budget boundary", async () => {
  const users = [{ id: "admin_1", role: "ADMIN", isActive: true }];
  const tokensByUid = {};
  for (let i = 1; i <= 10; i += 1) {
    const uid = `stu_res_${String(i).padStart(2, "0")}`;
    users.push({ id: uid, role: "STUDENT", isActive: true, semesterOrYear: 1 });
    tokensByUid[uid] = [{ tokenId: `tok_${i}`, token: `fcm_reserve_token_${String(i).padStart(8, "0")}` }];
  }

  let campPatchNum = 0;
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users,
    tokensByUid,
    campaigns: { camp_reserve: makeBaseCampaign({ id: "camp_reserve" }) },
    hooks: {
      onPatchDoc: async (relPath) => {
        if (relPath === "notification_campaigns/camp_reserve") {
          campPatchNum += 1;
          // 1st PATCH = PROCESSING lock, 2nd PATCH = 1st finalization attempt (transient 503), 3rd = retry (200)
          if (campPatchNum === 2) {
            return new Response(
              JSON.stringify({ error: { code: 503, status: "UNAVAILABLE", message: "Transient final PATCH 503" } }),
              { status: 503, headers: { "Content-Type": "application/json" } }
            );
          }
        }
        return null;
      },
    },
  });

  let rawFetches = 0;
  const spyingFetch = async (url, opts) => {
    rawFetches += 1;
    return mock.fetchImpl(url, opts);
  };

  const worker = createPushWorkerV4({
    fetchImpl: spyingFetch,
    cryptoImpl: webcrypto,
    authCache: createAuthCache(),
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // Tight budget of 18 with cold start + 10 users forces pause right at budget boundary,
  // yet the 2-subrequest finalization reserve MUST still allow 1st PATCH (503) + retry PATCH (200)!
  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_reserve" }),
    }),
    createEnv({ MAX_SUBREQUESTS_PER_INVOCATION: "18" })
  );
  assert.equal(resp.status, 200);
  assert.equal(campPatchNum, 3, "Expected lock PATCH + failed final PATCH + succeeded reserved retry PATCH");
  const body = await resp.json();
  assert.equal(body.hasMore, true);
  assert.equal(body.status, "QUEUED");
  assert.equal(body.deliveryOutcome, "BATCH_CONTINUATION_REQUIRED");
  assert.equal(body.subrequestsUsed, rawFetches);
  assert.ok(rawFetches <= 18, `Raw fetches (${rawFetches}) exceeded tight budget 18`);
});

// ============================================================================
// 34. Existing Android manual notification campaign compatibility
// ============================================================================
test("34. Existing Android manual notification formats (manual_*, STUDENTS_ONLY, TEACHERS_ONLY) work seamlessly", async () => {
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true, fullName: "Principal Admin" },
      { id: "stu_s2", role: "STUDENT", isActive: true, semesterOrYear: 2 },
      { id: "stu_s3", role: "STUDENT", isActive: true, semesterOrYear: 3 },
      { id: "tea_1", role: "TEACHER", isActive: true },
    ],
    tokensByUid: {
      stu_s2: [{ tokenId: "t_s2", token: "fcm_manual_student_sem2_0001" }],
      stu_s3: [{ tokenId: "t_s3", token: "fcm_manual_student_sem3_0002" }],
      tea_1: [{ tokenId: "t_t1", token: "fcm_manual_teacher_000000003" }],
    },
    campaigns: {
      manual_1764921600000_ab12cd: makeBaseCampaign({
        id: "manual_1764921600000_ab12cd",
        eventKey: "manual_1764921600000_ab12cd",
        title: "Clinical Posting Schedule",
        body: "Semester 2 students report at 8 AM.",
        category: "ANNOUNCEMENT",
        targetMode: "SEMESTER_WISE",
        audienceType: "SELECTED_SEMESTER_STUDENTS",
        targetSemesters: [2],
        isAutomatic: false,
      }),
      manual_1764921600001_ef34gh: makeBaseCampaign({
        id: "manual_1764921600001_ef34gh",
        eventKey: "manual_1764921600001_ef34gh",
        title: "Faculty Meeting",
        body: "Department meeting at 3 PM.",
        category: "ANNOUNCEMENT",
        targetMode: "ALL_USERS",
        audienceType: "TEACHERS_ONLY",
        targetSemesters: [],
        isAutomatic: false,
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // Semester 2 students only
  const rStu = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "manual_1764921600000_ab12cd" }),
    }),
    createEnv()
  );
  assert.equal(rStu.status, 200);
  const bStu = await rStu.json();
  assert.equal(bStu.status, "ACCEPTED_BY_FCM");
  assert.equal(bStu.targetUserCount, 1);
  assert.equal(mock.fcmCalls.length, 1);
  assert.equal(mock.fcmCalls[0].message.data.targetUid, "stu_s2");

  // Teachers only
  const rTea = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "manual_1764921600001_ef34gh" }),
    }),
    createEnv()
  );
  assert.equal(rTea.status, 200);
  const bTea = await rTea.json();
  assert.equal(bTea.status, "ACCEPTED_BY_FCM");
  assert.equal(bTea.targetUserCount, 1);
  assert.equal(mock.fcmCalls.length, 2);
  assert.equal(mock.fcmCalls[1].message.data.targetUid, "tea_1");
});

// ============================================================================
// 35. No automatic historical campaign recovery (no cron/queue/background sweeping)
// ============================================================================
test("35. Worker V4 has no cron/queue handlers and never touches untouched historical PROCESSING/QUEUED campaigns", async () => {
  // Verify wrangler.toml has no cron triggers, queues, or routes
  const wranglerToml = readFileSync(new URL("../wrangler.toml", import.meta.url), "utf8");
  assert.doesNotMatch(wranglerToml, /^\s*\[triggers\]/m, "wrangler.toml must not define [triggers]");
  assert.doesNotMatch(wranglerToml, /^\s*crons\s*=/m, "wrangler.toml must not define crons");
  assert.doesNotMatch(wranglerToml, /^\s*\[\[queues/m, "wrangler.toml must not define queues");
  assert.doesNotMatch(wranglerToml, /^\s*routes\s*=/m, "wrangler.toml must not override production routes");

  // Verify Worker export exposes only fetch (no scheduled or queue handlers)
  assert.equal(typeof defaultWorkerExport.fetch, "function");
  assert.equal(defaultWorkerExport.scheduled, undefined);
  assert.equal(defaultWorkerExport.queue, undefined);

  // Verify dispatching an explicit campaign never touches unrelated historical stuck campaigns
  const oldIso = "2026-12-01T08:00:00.000Z";
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
    ],
    tokensByUid: { stu_1: [{ tokenId: "t1", token: "fcm_token_explicit_only_0001" }] },
    campaigns: {
      camp_historical_stuck: makeBaseCampaign({
        id: "camp_historical_stuck",
        status: "PROCESSING",
        attemptCount: 1,
        createdAt: firestoreTimestamp(oldIso),
        updatedAt: firestoreTimestamp(oldIso),
      }),
      camp_explicit_target: makeBaseCampaign({
        id: "camp_explicit_target",
        status: "QUEUED",
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_explicit_target" }),
    }),
    createEnv()
  );
  assert.equal(resp.status, 200);
  assert.equal(mock.fcmCalls.length, 1);

  // Historical campaign MUST remain completely untouched
  const untouched = mock.getDocData("notification_campaigns/camp_historical_stuck");
  assert.equal(untouched.status, "PROCESSING");
  assert.equal(untouched.attemptCount, 1);
  assert.equal(untouched.updatedAt, oldIso);
  assert.equal(mock.getDocData("users/stu_1/notifications/camp_historical_stuck"), null);
});

// ============================================================================
// PRIORITY 2A: actionUrl validation, inbox + FCM forwarding, retry & dedup
// ============================================================================

test("Priority 2A (V4): normalizeActionUrl accepts safe HTTPS URLs and rejects unsafe schemes, credentials, whitespace, and invalid hostnames", () => {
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

test("Priority 2A (V4): valid HTTPS actionUrl reaches inbox and FCM data payload; imageUrl is never forwarded", async () => {
  const validUrl = "https://nursing.example.org/announcements/exam-2026?sem=3";
  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 3 },
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_action_url_v4_0000000001" }],
    },
    campaigns: {
      camp_action_url_ok: makeBaseCampaign({
        id: "camp_action_url_ok",
        actionUrl: validUrl,
        imageUrl: "https://cdn.example.org/should-never-forward.png",
      }),
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  const resp = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_action_url_ok" }),
    }),
    createEnv()
  );
  assert.equal(resp.status, 200);
  const body = await resp.json();
  assert.equal(body.status, "ACCEPTED_BY_FCM");

  const inbox = mock.getDocData("users/stu_1/notifications/camp_action_url_ok");
  assert.equal(inbox.actionUrl, validUrl);
  assert.equal("imageUrl" in inbox, false, "imageUrl must never be written to inbox");

  assert.equal(mock.fcmCalls.length, 1);
  assert.equal(mock.fcmCalls[0].message.data.actionUrl, validUrl);
  assert.equal("imageUrl" in mock.fcmCalls[0].message.data, false, "imageUrl must never be sent in FCM data");
});

test("Priority 2A (V4): missing or invalid actionUrl omits actionUrl from inbox and FCM data payload", async () => {
  const cases = [
    { name: "missing", value: undefined },
    { name: "http", value: "http://example.com/notice" },
    { name: "credentials", value: "https://admin:secret@example.com/notice" },
    { name: "whitespace", value: "https://example.com/has space" },
    { name: "invalid_host", value: "https://localhost/internal" },
  ];

  for (const tc of cases) {
    const cid = `camp_action_${tc.name}`;
    const campOverrides = { id: cid };
    if (tc.value !== undefined) {
      campOverrides.actionUrl = tc.value;
    }

    const mock = createMockBackend({
      publicJwk: sharedKeys.publicJwk,
      users: [
        { id: "admin_1", role: "ADMIN", isActive: true },
        { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 1 },
      ],
      tokensByUid: {
        stu_1: [{ tokenId: "tok_1", token: "fcm_token_invalid_url_v4_000000001" }],
      },
      campaigns: { [cid]: makeBaseCampaign(campOverrides) },
    });

    const worker = createPushWorkerV4({
      fetchImpl: mock.fetchImpl,
      cryptoImpl: webcrypto,
      logger: mock.logger,
      sleepImpl: async () => {},
    });
    const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

    const resp = await worker.fetch(
      new Request("https://v4.example.workers.dev/dispatch-campaign", {
        method: "POST",
        headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ campaignId: cid }),
      }),
      createEnv()
    );
    assert.equal(resp.status, 200, `Case ${tc.name}`);

    const inbox = mock.getDocData(`users/stu_1/notifications/${cid}`);
    assert.equal("actionUrl" in inbox, false, `Case ${tc.name}: inbox must omit actionUrl`);
    assert.equal(mock.fcmCalls.length, 1, `Case ${tc.name}`);
    assert.equal("actionUrl" in mock.fcmCalls[0].message.data, false, `Case ${tc.name}: FCM data must omit actionUrl`);
  }
});

test("Priority 2A (V4): retry and duplicate dispatch preserve actionUrl without inconsistency", async () => {
  const validUrl = "https://example.edu/circulars/retry-check";
  let failFirstSend = true;

  const mock = createMockBackend({
    publicJwk: sharedKeys.publicJwk,
    users: [
      { id: "admin_1", role: "ADMIN", isActive: true },
      { id: "stu_1", role: "STUDENT", isActive: true, semesterOrYear: 2 },
    ],
    tokensByUid: {
      stu_1: [{ tokenId: "tok_1", token: "fcm_token_retry_action_v4_00000001" }],
    },
    campaigns: {
      camp_action_retry_v4: makeBaseCampaign({
        id: "camp_action_retry_v4",
        actionUrl: validUrl,
      }),
    },
    hooks: {
      onFcmSend: async () => {
        if (failFirstSend) {
          failFirstSend = false;
          return new Response(
            JSON.stringify({
              error: {
                code: 503,
                status: "UNAVAILABLE",
                message: "Transient error",
                details: [{ errorCode: "UNAVAILABLE" }],
              },
            }),
            { status: 503, headers: { "Content-Type": "application/json" } }
          );
        }
        return null;
      },
    },
  });

  const worker = createPushWorkerV4({
    fetchImpl: mock.fetchImpl,
    cryptoImpl: webcrypto,
    logger: mock.logger,
    sleepImpl: async () => {},
  });
  const adminToken = await sharedKeys.signFirebaseIdToken({ uid: "admin_1" });

  // 1st attempt fails transiently -> inbox keeps actionUrl, FCM payload had actionUrl
  const r1 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_action_retry_v4" }),
    }),
    createEnv()
  );
  assert.equal(r1.status, 200);
  assert.equal(mock.getDocData("users/stu_1/notifications/camp_action_retry_v4").actionUrl, validUrl);
  assert.equal(mock.fcmCalls[0].message.data.actionUrl, validUrl);

  // Retry succeeds -> inbox still has actionUrl and retried FCM payload keeps actionUrl
  const r2 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_action_retry_v4", retry: true }),
    }),
    createEnv()
  );
  assert.equal(r2.status, 200);
  const b2 = await r2.json();
  assert.equal(b2.status, "ACCEPTED_BY_FCM");
  assert.equal(mock.getDocData("users/stu_1/notifications/camp_action_retry_v4").actionUrl, validUrl);
  assert.equal(mock.fcmCalls.length, 2);
  assert.equal(mock.fcmCalls[1].message.data.actionUrl, validUrl);

  // Duplicate dispatch after completion -> deduplicated, no extra FCM send, inbox unchanged
  const r3 = await worker.fetch(
    new Request("https://v4.example.workers.dev/dispatch-campaign", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ campaignId: "camp_action_retry_v4", retry: true }),
    }),
    createEnv()
  );
  assert.equal(r3.status, 200);
  const b3 = await r3.json();
  assert.equal(b3.deduplicated, true);
  assert.equal(mock.fcmCalls.length, 2);
  assert.equal(mock.getDocData("users/stu_1/notifications/camp_action_retry_v4").actionUrl, validUrl);
});

