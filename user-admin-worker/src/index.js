/**
 * Nursing Library — User Admin Cloudflare Worker (Free Tier, Spark Plan Compatible)
 *
 * Secure server-side endpoint for privileged user lifecycle operations that the
 * Firebase Client SDK cannot perform safely:
 *   1. POST /admin/users/set-status  -> Disable/enable Firebase Auth account, revoke
 *      refresh tokens on disable, and update Firestore /users/{uid}.isActive.
 *   2. POST /admin/users/delete      -> Safely delete user subcollections, Firebase Auth
 *      account, and Firestore /users/{uid} WITHOUT touching shared educational resources.
 *   3. GET  /health                  -> Service health check (no secrets exposed).
 *
 * Zero external dependencies. Uses standard Web APIs (fetch, crypto.subtle).
 * Never store service account credentials in the Android client.
 */

const DEFAULT_PROJECT_ID = "nursing-library-79f9f";
const GOOGLE_JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token";
const MAX_JSON_BODY_BYTES = 4096;
const UID_REGEX = /^[A-Za-z0-9_-]{4,128}$/;
const USER_SUBCOLLECTIONS = ["notifications", "fcm_tokens", "notification_settings"];
const ADMIN_ROLES = new Set(["ADMIN", "Administrator"]);
const MAX_FREE_TIER_SUBREQUESTS = 44;
const FINAL_DELETE_RESERVE = 3;
const DELETE_LIST_PAGE_SIZE = 300;
const DELETE_COMMIT_BATCH_SIZE = 300;
const MAX_TRANSIENT_RETRIES = 1;
const MAX_SUBCOLLECTION_PASSES = 25;
const RETRYABLE_HTTP_STATUSES = new Set([408, 429, 500, 502, 503, 504]);

function isProtectedAdminRole(role) {
  return ADMIN_ROLES.has(String(role || "").trim());
}

function createSubrequestBudget(max = MAX_FREE_TIER_SUBREQUESTS) {
  let used = 0;
  return {
    get used() {
      return used;
    },
    get remaining() {
      return Math.max(0, max - used);
    },
    canSpend(cost = 1, reserve = 0) {
      return used + cost + reserve <= max;
    },
    spend(cost = 1) {
      if (used + cost > max) {
        const err = new Error("Subrequest budget exhausted before completing operation.");
        err.code = "SUBREQUEST_BUDGET_EXHAUSTED";
        err.retryable = true;
        throw err;
      }
      used += cost;
    }
  };
}

function createBudgetedFetch(baseFetch, budget) {
  return async (url, init) => {
    budget.spend(1);
    return baseFetch(url, init);
  };
}

function isRetryableError(err) {
  if (!err) return false;
  if (err.code === "SUBREQUEST_BUDGET_EXHAUSTED") return false;
  return Boolean(err.retryable || err.name === "TypeError");
}

async function fetchWithTransientRetry(budgetedFetch, budget, url, init, { reserve = 0, maxRetries = MAX_TRANSIENT_RETRIES } = {}) {
  let attempt = 0;
  while (true) {
    if (!budget.canSpend(1, reserve)) {
      const err = new Error("Subrequest budget exhausted before completing operation.");
      err.code = "SUBREQUEST_BUDGET_EXHAUSTED";
      err.retryable = true;
      throw err;
    }
    try {
      const res = await budgetedFetch(url, init);
      if (res.ok || !RETRYABLE_HTTP_STATUSES.has(res.status) || attempt >= maxRetries || !budget.canSpend(1, reserve)) {
        return res;
      }
      // Consume body so runtime can release connection before retry.
      await res.text().catch(() => "");
      attempt += 1;
    } catch (err) {
      if (!isRetryableError(err) || attempt >= maxRetries || !budget.canSpend(1, reserve)) {
        throw err;
      }
      attempt += 1;
    }
  }
}

let cachedServiceToken = null;
let cachedServiceTokenExpiry = 0;
let cachedJwks = null;
let cachedJwksExpiry = 0;

function jsonResponse(body, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      ...extraHeaders
    }
  });
}

function corsHeaders(request, env) {
  const origin = request.headers.get("Origin");
  if (!origin) return {};
  const allowlist = String(env.ALLOWED_ORIGINS || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  if (allowlist.includes(origin)) {
    return {
      "Access-Control-Allow-Origin": origin,
      "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
      "Access-Control-Allow-Headers": "Authorization, Content-Type",
      "Vary": "Origin"
    };
  }
  return {};
}

function base64UrlEncode(input) {
  const bytes = input instanceof Uint8Array ? input : new TextEncoder().encode(input);
  let binary = "";
  for (let i = 0; i < bytes.length; i += 1) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function base64UrlDecodeToBytes(str) {
  const normalized = str.replace(/-/g, "+").replace(/_/g, "/");
  const pad = normalized.length % 4 === 0 ? "" : "=".repeat(4 - (normalized.length % 4));
  const binary = atob(normalized + pad);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function pemToArrayBuffer(pem) {
  const cleaned = pem
    .replace(/-----BEGIN [A-Z ]+-----/g, "")
    .replace(/-----END [A-Z ]+-----/g, "")
    .replace(/\s+/g, "");
  const binary = atob(cleaned);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes.buffer;
}

function parseServiceAccount(env) {
  const raw = env.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (!raw || typeof raw !== "string") {
    throw new Error("Server misconfiguration: FIREBASE_SERVICE_ACCOUNT_JSON secret is not set.");
  }
  const parsed = typeof raw === "string" ? JSON.parse(raw) : raw;
  if (!parsed.client_email || !parsed.private_key) {
    throw new Error("Server misconfiguration: FIREBASE_SERVICE_ACCOUNT_JSON is missing client_email or private_key.");
  }
  return parsed;
}

export function resetCachesForTest() {
  cachedServiceToken = null;
  cachedServiceTokenExpiry = 0;
  cachedJwks = null;
  cachedJwksExpiry = 0;
}

async function getServiceAccountAccessToken(env, fetchImpl = fetch) {
  const nowSec = Math.floor(Date.now() / 1000);
  if (cachedServiceToken && cachedServiceTokenExpiry - 60 > nowSec) {
    return cachedServiceToken;
  }
  const sa = parseServiceAccount(env);
  const header = base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = base64UrlEncode(
    JSON.stringify({
      iss: sa.client_email,
      scope: "https://www.googleapis.com/auth/datastore https://www.googleapis.com/auth/identitytoolkit https://www.googleapis.com/auth/firebase",
      aud: GOOGLE_TOKEN_URL,
      exp: nowSec + 3600,
      iat: nowSec
    })
  );
  const signingInput = `${header}.${claim}`;
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToArrayBuffer(sa.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"]
  );
  const sig = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    key,
    new TextEncoder().encode(signingInput)
  );
  const jwt = `${signingInput}.${base64UrlEncode(new Uint8Array(sig))}`;

  const tokenRes = await fetchImpl(GOOGLE_TOKEN_URL, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${encodeURIComponent(jwt)}`
  });
  if (!tokenRes.ok) {
    throw new Error(`Failed to obtain Firebase access token (HTTP ${tokenRes.status}).`);
  }
  const tokenJson = await tokenRes.json();
  if (!tokenJson.access_token) {
    throw new Error("OAuth2 token response missing access_token.");
  }
  cachedServiceToken = tokenJson.access_token;
  cachedServiceTokenExpiry = nowSec + Number(tokenJson.expires_in || 3600);
  return cachedServiceToken;
}

async function getGoogleJwks(fetchImpl = fetch) {
  const nowSec = Math.floor(Date.now() / 1000);
  if (cachedJwks && cachedJwksExpiry > nowSec) {
    return cachedJwks;
  }
  const res = await fetchImpl(GOOGLE_JWKS_URL);
  if (!res.ok) {
    throw new Error(`Unable to fetch Firebase public keys (HTTP ${res.status}).`);
  }
  const body = await res.json();
  if (!Array.isArray(body.keys)) {
    throw new Error("Invalid JWKS payload from Google.");
  }
  cachedJwks = body.keys;
  cachedJwksExpiry = nowSec + 3600;
  return cachedJwks;
}

async function verifyFirebaseIdToken(idToken, projectId, fetchImpl = fetch) {
  if (!idToken || typeof idToken !== "string") {
    return { ok: false, status: 401, error: "Missing Firebase ID token." };
  }
  const parts = idToken.split(".");
  if (parts.length !== 3) {
    return { ok: false, status: 401, error: "Malformed Firebase ID token." };
  }
  let header;
  let payload;
  try {
    header = JSON.parse(new TextDecoder().decode(base64UrlDecodeToBytes(parts[0])));
    payload = JSON.parse(new TextDecoder().decode(base64UrlDecodeToBytes(parts[1])));
  } catch {
    return { ok: false, status: 401, error: "Unable to decode Firebase ID token." };
  }
  if (header.alg !== "RS256" || !header.kid) {
    return { ok: false, status: 401, error: "Unsupported ID token signing algorithm." };
  }
  const nowSec = Math.floor(Date.now() / 1000);
  if (payload.iss !== `https://securetoken.google.com/${projectId}`) {
    return { ok: false, status: 401, error: "Invalid ID token issuer." };
  }
  if (payload.aud !== projectId) {
    return { ok: false, status: 401, error: "Invalid ID token audience." };
  }
  if (typeof payload.exp !== "number" || payload.exp <= nowSec) {
    return { ok: false, status: 401, error: "Firebase ID token has expired. Please sign in again." };
  }
  if (typeof payload.iat !== "number" || payload.iat > nowSec + 300) {
    return { ok: false, status: 401, error: "Invalid ID token issued-at timestamp." };
  }
  if (!payload.sub || typeof payload.sub !== "string" || !UID_REGEX.test(payload.sub)) {
    return { ok: false, status: 401, error: "Invalid ID token subject UID." };
  }

  const keys = await getGoogleJwks(fetchImpl);
  const jwk = keys.find((k) => k.kid === header.kid);
  if (!jwk) {
    return { ok: false, status: 401, error: "Unknown ID token signing key." };
  }
  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    jwk,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"]
  );
  const signedBytes = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
  const signatureBytes = base64UrlDecodeToBytes(parts[2]);
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    signatureBytes,
    signedBytes
  );
  if (!valid) {
    return { ok: false, status: 401, error: "Invalid Firebase ID token signature." };
  }
  return { ok: true, uid: payload.sub, email: payload.email || null };
}

function parseFirestoreField(field) {
  if (!field || typeof field !== "object") return undefined;
  if ("stringValue" in field) return field.stringValue;
  if ("booleanValue" in field) return field.booleanValue;
  if ("integerValue" in field) return Number(field.integerValue);
  if ("doubleValue" in field) return Number(field.doubleValue);
  if ("nullValue" in field) return null;
  return undefined;
}

function firestoreDocBaseUrl(projectId, docPath) {
  return `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/databases/(default)/documents/${docPath}`;
}

function firestoreCommitUrl(projectId) {
  return `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/databases/(default)/documents:commit`;
}

async function getFirestoreUserDoc(projectId, uid, accessToken, fetchImpl = fetch) {
  const res = await fetchImpl(firestoreDocBaseUrl(projectId, `users/${encodeURIComponent(uid)}`), {
    method: "GET",
    headers: { Authorization: `Bearer ${accessToken}` }
  });
  if (res.status === 404) return null;
  if (!res.ok) {
    throw new Error(`Failed reading Firestore user profile (HTTP ${res.status}).`);
  }
  const doc = await res.json();
  const fields = doc.fields || {};
  return {
    exists: true,
    id: parseFirestoreField(fields.id) || uid,
    role: parseFirestoreField(fields.role) || "",
    isActive: parseFirestoreField(fields.isActive) === true,
    email: parseFirestoreField(fields.email) || ""
  };
}

async function patchFirestoreUserActive(projectId, uid, isActive, accessToken, fetchImpl = fetch) {
  const url = `${firestoreDocBaseUrl(projectId, `users/${encodeURIComponent(uid)}`)}?updateMask.fieldPaths=isActive`;
  const res = await fetchImpl(url, {
    method: "PATCH",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      fields: {
        isActive: { booleanValue: Boolean(isActive) }
      }
    })
  });
  if (!res.ok) {
    const errText = await res.text().catch(() => "");
    throw new Error(`Failed updating Firestore /users/${uid}.isActive (HTTP ${res.status}): ${errText.slice(0, 200)}`);
  }
  return true;
}

function validatePrivateSubcollectionDocName(docName, projectId, uid, subcollection) {
  if (!docName || typeof docName !== "string") return null;
  const expectedPrefix = `projects/${projectId}/databases/(default)/documents/users/${uid}/${subcollection}/`;
  if (!docName.startsWith(expectedPrefix)) {
    throw new Error(`Refused unexpected document path outside /users/${uid}/${subcollection}.`);
  }
  const docId = docName.slice(expectedPrefix.length);
  if (!docId || docId.includes("/") || docId.includes("\\") || docId === "." || docId === "..") {
    throw new Error(`Refused invalid document ID in /users/${uid}/${subcollection}.`);
  }
  return docName;
}

async function deleteUserSubcollection(projectId, uid, subcollection, accessToken, fetchImpl, budget) {
  let deletedCount = 0;
  let lastBatchSignature = "";
  const basePath = `users/${encodeURIComponent(uid)}/${subcollection}`;
  const commitUrl = firestoreCommitUrl(projectId);

  for (let pass = 0; pass < MAX_SUBCOLLECTION_PASSES; pass += 1) {
    if (!budget.canSpend(1, FINAL_DELETE_RESERVE)) {
      const err = new Error(`Subrequest budget reached while draining /users/${uid}/${subcollection}.`);
      err.code = "SUBREQUEST_BUDGET_EXHAUSTED";
      err.retryable = true;
      err.deletedCount = deletedCount;
      throw err;
    }

    let listRes;
    try {
      listRes = await fetchWithTransientRetry(
        fetchImpl,
        budget,
        `${firestoreDocBaseUrl(projectId, basePath)}?pageSize=${DELETE_LIST_PAGE_SIZE}`,
        {
          method: "GET",
          headers: { Authorization: `Bearer ${accessToken}` }
        },
        { reserve: FINAL_DELETE_RESERVE }
      );
    } catch (err) {
      err.deletedCount = deletedCount;
      throw err;
    }

    if (listRes.status === 404) {
      return deletedCount;
    }
    if (!listRes.ok) {
      const err = new Error(`Failed listing /users/${uid}/${subcollection} (HTTP ${listRes.status}).`);
      err.retryable = RETRYABLE_HTTP_STATUSES.has(listRes.status);
      err.deletedCount = deletedCount;
      throw err;
    }

    const listJson = await listRes.json().catch(() => ({}));
    const docs = Array.isArray(listJson.documents) ? listJson.documents : [];
    if (docs.length === 0) {
      return deletedCount;
    }

    const validDocNames = [];
    for (const doc of docs) {
      const safeName = validatePrivateSubcollectionDocName(doc?.name, projectId, uid, subcollection);
      if (safeName) {
        validDocNames.push(safeName);
      }
    }
    if (validDocNames.length === 0) {
      return deletedCount;
    }

    const batchSignature = validDocNames.join("\n");
    if (batchSignature === lastBatchSignature) {
      const err = new Error(`Subcollection deletion stalled in /users/${uid}/${subcollection}: documents remained after commit.`);
      err.retryable = true;
      err.deletedCount = deletedCount;
      throw err;
    }
    lastBatchSignature = batchSignature;

    for (let i = 0; i < validDocNames.length; i += DELETE_COMMIT_BATCH_SIZE) {
      const chunk = validDocNames.slice(i, i + DELETE_COMMIT_BATCH_SIZE);
      if (!budget.canSpend(1, FINAL_DELETE_RESERVE)) {
        const err = new Error(`Subrequest budget reached before committing batch delete in /users/${uid}/${subcollection}.`);
        err.code = "SUBREQUEST_BUDGET_EXHAUSTED";
        err.retryable = true;
        err.deletedCount = deletedCount;
        throw err;
      }

      let commitRes;
      try {
        commitRes = await fetchWithTransientRetry(
          fetchImpl,
          budget,
          commitUrl,
          {
            method: "POST",
            headers: {
              Authorization: `Bearer ${accessToken}`,
              "Content-Type": "application/json"
            },
            body: JSON.stringify({
              writes: chunk.map((name) => ({ delete: name }))
            })
          },
          { reserve: FINAL_DELETE_RESERVE }
        );
      } catch (err) {
        err.deletedCount = deletedCount;
        throw err;
      }

      if (!commitRes.ok) {
        const errText = await commitRes.text().catch(() => "");
        const err = new Error(
          `Failed batch deleting /users/${uid}/${subcollection} (HTTP ${commitRes.status}): ${errText.slice(0, 160)}`
        );
        err.retryable = RETRYABLE_HTTP_STATUSES.has(commitRes.status);
        err.deletedCount = deletedCount;
        throw err;
      }

      const commitJson = await commitRes.json().catch(() => ({}));
      if (Array.isArray(commitJson.writeResults) && commitJson.writeResults.length !== chunk.length) {
        const err = new Error(
          `Batch delete result count mismatch in /users/${uid}/${subcollection}: expected ${chunk.length}, got ${commitJson.writeResults.length}.`
        );
        err.retryable = true;
        err.deletedCount = deletedCount;
        throw err;
      }

      deletedCount += chunk.length;
    }
  }

  const err = new Error(`Subcollection deletion paused after ${MAX_SUBCOLLECTION_PASSES} bounded passes in /users/${uid}/${subcollection}.`);
  err.code = "SUBREQUEST_BUDGET_EXHAUSTED";
  err.retryable = true;
  err.deletedCount = deletedCount;
  throw err;
}

function identityToolkitBase(projectId) {
  return `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(projectId)}`;
}

async function updateFirebaseAuthDisabled(projectId, uid, disabled, accessToken, fetchImpl = fetch) {
  const payload = {
    localId: uid,
    disableUser: Boolean(disabled)
  };
  if (disabled) {
    // Revoke existing refresh tokens immediately upon account disablement.
    payload.validSince = String(Math.floor(Date.now() / 1000));
  }
  const res = await fetchImpl(`${identityToolkitBase(projectId)}/accounts:update`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify(payload)
  });
  if (!res.ok) {
    const errText = await res.text().catch(() => "");
    throw new Error(`Firebase Auth accounts:update failed (HTTP ${res.status}): ${errText.slice(0, 200)}`);
  }
  return res.json().catch(() => ({}));
}

async function readJsonBody(request) {
  const text = await request.text();
  if (text.length > MAX_JSON_BODY_BYTES) {
    return { ok: false, status: 413, error: "Request body too large." };
  }
  try {
    const data = JSON.parse(text || "{}");
    if (!data || typeof data !== "object" || Array.isArray(data)) {
      return { ok: false, status: 400, error: "Request body must be a JSON object." };
    }
    return { ok: true, data };
  } catch {
    return { ok: false, status: 400, error: "Invalid JSON payload." };
  }
}

async function authorizeActiveAdmin(request, projectId, accessToken, deps) {
  const authHeader = request.headers.get("Authorization") || "";
  if (!authHeader.startsWith("Bearer ")) {
    return { ok: false, status: 401, error: "Missing Bearer authorization token." };
  }
  const idToken = authHeader.slice(7).trim();
  const verifyFn = deps.verifyIdToken || ((tok, pid) => verifyFirebaseIdToken(tok, pid, deps.fetch));
  const verified = await verifyFn(idToken, projectId);
  if (!verified.ok) {
    return verified;
  }
  const callerProfile = await getFirestoreUserDoc(projectId, verified.uid, accessToken, deps.fetch);
  if (!callerProfile || !callerProfile.isActive || !isProtectedAdminRole(callerProfile.role)) {
    return {
      ok: false,
      status: 403,
      error: "Access denied: Only verified active Administrators can manage user accounts."
    };
  }
  return { ok: true, uid: verified.uid, profile: callerProfile };
}

export async function handleRequest(request, env = {}, deps = {}) {
  const maxSubrequests = Number.isInteger(deps.maxSubrequests) && deps.maxSubrequests > 0
    ? deps.maxSubrequests
    : MAX_FREE_TIER_SUBREQUESTS;
  const budget = createSubrequestBudget(maxSubrequests);
  const rawFetch = deps.fetch || fetch;
  const fetchImpl = createBudgetedFetch(rawFetch, budget);
  const projectId = env.FIREBASE_PROJECT_ID || DEFAULT_PROJECT_ID;
  const headers = corsHeaders(request, env);
  const url = new URL(request.url);

  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers });
  }

  if (request.method === "GET" && (url.pathname === "/" || url.pathname === "/health")) {
    return jsonResponse(
      {
        status: "healthy",
        service: "Nursing Library User Admin Worker",
        project: projectId,
        configured: Boolean(env.FIREBASE_SERVICE_ACCOUNT_JSON)
      },
      200,
      headers
    );
  }

  if (request.method !== "POST") {
    return jsonResponse({ error: "Method not allowed." }, 405, headers);
  }

  if (url.pathname !== "/admin/users/set-status" && url.pathname !== "/admin/users/delete") {
    return jsonResponse({ error: "Not found." }, 404, headers);
  }

  const parsedBody = await readJsonBody(request);
  if (!parsedBody.ok) {
    return jsonResponse({ error: parsedBody.error }, parsedBody.status, headers);
  }

  const targetUid = String(parsedBody.data.targetUid || "").trim();
  if (!UID_REGEX.test(targetUid)) {
    return jsonResponse({ error: "Invalid targetUid format." }, 400, headers);
  }

  let accessToken;
  try {
    accessToken = deps.getAccessToken
      ? await deps.getAccessToken(env)
      : await getServiceAccountAccessToken(env, fetchImpl);
  } catch (err) {
    return jsonResponse({ error: err.message || "Backend credential error." }, 500, headers);
  }

  const adminCheck = await authorizeActiveAdmin(request, projectId, accessToken, {
    ...deps,
    fetch: fetchImpl
  });
  if (!adminCheck.ok) {
    return jsonResponse({ error: adminCheck.error }, adminCheck.status, headers);
  }

  if (adminCheck.uid === targetUid) {
    return jsonResponse(
      { error: "Administrators cannot disable or delete their own active account." },
      403,
      headers
    );
  }

  let targetProfile;
  try {
    targetProfile = await getFirestoreUserDoc(projectId, targetUid, accessToken, fetchImpl);
  } catch (err) {
    return jsonResponse({ error: err.message }, 502, headers);
  }

  if (targetProfile && isProtectedAdminRole(targetProfile.role)) {
    return jsonResponse(
      { error: "Protected account: Privileged Administrator accounts cannot be enabled, disabled, or permanently deleted here." },
      403,
      headers
    );
  }

  if (url.pathname === "/admin/users/set-status") {
    if (typeof parsedBody.data.enabled !== "boolean") {
      return jsonResponse({ error: "Field 'enabled' must be a boolean." }, 400, headers);
    }
    const enabled = parsedBody.data.enabled;
    if (!targetProfile) {
      return jsonResponse({ error: `User profile ${targetUid} not found.` }, 404, headers);
    }

    try {
      await updateFirebaseAuthDisabled(projectId, targetUid, !enabled, accessToken, fetchImpl);
    } catch (err) {
      return jsonResponse(
        { error: `Failed updating Firebase Authentication status: ${err.message}`, stage: "auth_update" },
        502,
        headers
      );
    }

    try {
      await patchFirestoreUserActive(projectId, targetUid, enabled, accessToken, fetchImpl);
    } catch (err) {
      // Attempt best-effort rollback of Auth disabled flag so Auth and Firestore stay consistent.
      let rollbackAttempted = false;
      let rollbackSucceeded = false;
      if (budget.canSpend(1)) {
        rollbackAttempted = true;
        rollbackSucceeded = await updateFirebaseAuthDisabled(projectId, targetUid, enabled, accessToken, fetchImpl)
          .then(() => true)
          .catch(() => false);
      }
      return jsonResponse(
        {
          success: false,
          error: `Failed updating Firestore status (Auth change rollback ${rollbackAttempted ? (rollbackSucceeded ? "succeeded" : "failed") : "skipped due to budget"}): ${err.message}`,
          stage: "firestore_update",
          rollbackAttempted,
          rollbackSucceeded
        },
        502,
        headers
      );
    }

    return jsonResponse(
      {
        success: true,
        targetUid,
        enabled,
        authDisabled: !enabled,
        tokensRevoked: !enabled
      },
      200,
      headers
    );
  }

  // POST /admin/users/delete
  if (parsedBody.data.confirmPermanentDelete !== true) {
    return jsonResponse(
      { error: "Confirmation required: confirmPermanentDelete must be true." },
      400,
      headers
    );
  }

  let deletedSubcollectionDocs = 0;
  let authDisabledFirst = false;
  let authDeleted = false;
  let profileDeleted = false;
  let remainingSubcollections = [...USER_SUBCOLLECTIONS];

  try {
    // 1. Immediately disable Auth & revoke refresh tokens to lock out active sessions during cleanup.
    await updateFirebaseAuthDisabled(projectId, targetUid, true, accessToken, fetchImpl).catch((err) => {
      if (!String(err.message || "").includes("USER_NOT_FOUND")) {
        throw err;
      }
    });
    authDisabledFirst = true;

    // 2. Delete ONLY user-owned private subcollections (NEVER shared books/papers/PYQs/syllabus)
    // using bounded Firestore :commit batching inside Cloudflare Free Tier subrequest limits.
    for (let idx = 0; idx < USER_SUBCOLLECTIONS.length; idx += 1) {
      const sub = USER_SUBCOLLECTIONS[idx];
      try {
        deletedSubcollectionDocs += await deleteUserSubcollection(
          projectId,
          targetUid,
          sub,
          accessToken,
          fetchImpl,
          budget
        );
        remainingSubcollections = USER_SUBCOLLECTIONS.slice(idx + 1);
      } catch (subErr) {
        if (typeof subErr.deletedCount === "number") {
          deletedSubcollectionDocs += subErr.deletedCount;
        }
        throw subErr;
      }
    }

    // 3. Delete Firebase Authentication account (with bounded transient retry).
    const authDeleteCall = async () => {
      const res = await fetchWithTransientRetry(
        fetchImpl,
        budget,
        `${identityToolkitBase(projectId)}/accounts:delete`,
        {
          method: "POST",
          headers: {
            Authorization: `Bearer ${accessToken}`,
            "Content-Type": "application/json"
          },
          body: JSON.stringify({ localId: targetUid })
        },
        { reserve: 0 }
      );
      if (res.ok) {
        return { deleted: true, alreadyMissing: false };
      }
      const errBody = await res.json().catch(() => ({}));
      const errMsg = String(errBody?.error?.message || "");
      if (errMsg.includes("USER_NOT_FOUND")) {
        return { deleted: false, alreadyMissing: true };
      }
      const err = new Error(`Firebase Auth accounts:delete failed (HTTP ${res.status}): ${errMsg || "unknown error"}`);
      err.retryable = RETRYABLE_HTTP_STATUSES.has(res.status);
      throw err;
    };
    const authRes = await authDeleteCall();
    authDeleted = authRes.deleted || authRes.alreadyMissing;

    // 4. Delete Firestore /users/{uid} profile document last (with bounded transient retry).
    const profileDeleteRes = await fetchWithTransientRetry(
      fetchImpl,
      budget,
      firestoreDocBaseUrl(projectId, `users/${encodeURIComponent(targetUid)}`),
      {
        method: "DELETE",
        headers: { Authorization: `Bearer ${accessToken}` }
      },
      { reserve: 0 }
    );
    if (profileDeleteRes.status === 404) {
      profileDeleted = true;
    } else if (!profileDeleteRes.ok) {
      const errText = await profileDeleteRes.text().catch(() => "");
      const err = new Error(`Failed deleting Firestore /users/${targetUid} (HTTP ${profileDeleteRes.status}): ${errText.slice(0, 200)}`);
      err.retryable = RETRYABLE_HTTP_STATUSES.has(profileDeleteRes.status);
      throw err;
    } else {
      profileDeleted = true;
    }

    if (!authDeleted || !profileDeleted) {
      return jsonResponse(
        {
          success: false,
          incomplete: true,
          retryable: true,
          error: "Account deletion did not complete all required stages. Retry to finish cleanup.",
          targetUid,
          authDisabled: authDisabledFirst,
          authDeleted,
          profileDeleted,
          deletedSubcollectionDocs,
          remainingSubcollections,
          subrequestsUsed: budget.used
        },
        502,
        headers
      );
    }

    return jsonResponse(
      {
        success: true,
        targetUid,
        authDeleted,
        profileDeleted,
        deletedSubcollectionDocs,
        sharedResourcesUntouched: true,
        subrequestsUsed: budget.used
      },
      200,
      headers
    );
  } catch (err) {
    const isBudgetPause = err?.code === "SUBREQUEST_BUDGET_EXHAUSTED";
    const status = isBudgetPause ? 503 : 502;
    return jsonResponse(
      {
        success: false,
        incomplete: true,
        hasMore: isBudgetPause,
        retryable: Boolean(err?.retryable || isBudgetPause),
        error: isBudgetPause
          ? `Account deletion paused safely within worker subrequest budget; retry to continue cleanup. (${err.message})`
          : `Account deletion incomplete: ${err.message}`,
        targetUid,
        authDisabled: authDisabledFirst,
        authDeleted,
        profileDeleted,
        deletedSubcollectionDocs,
        remainingSubcollections,
        subrequestsUsed: budget.used
      },
      status,
      headers
    );
  }
}

export default {
  async fetch(request, env = {}) {
    return handleRequest(request, env);
  }
};
