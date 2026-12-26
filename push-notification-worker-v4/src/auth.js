/**
 * Nursing Library Push Notification Worker V4 — Authentication & Authorization
 *
 * Pure Web Standards JavaScript (Cloudflare Workers runtime compatible).
 * - Verifies Firebase Auth ID tokens cryptographically (RS256 via Google JWKS)
 * - Verifies active ADMIN role authoritatively from Firestore /users/{uid}
 * - Mints Google Service Account OAuth2 access tokens for Firestore & FCM HTTP v1
 * - Never logs private keys, bearer tokens, assertions, or access tokens
 */

import { sanitizeError } from "./validation.js";

const FIREBASE_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const GOOGLE_OAUTH_SCOPES = [
  "https://www.googleapis.com/auth/firebase.messaging",
  "https://www.googleapis.com/auth/datastore",
].join(" ");

export const ACTIVE_ADMIN_ROLES = Object.freeze(["ADMIN", "ADMINISTRATOR"]);

export function createAuthCache() {
  return {
    jwks: null,
    jwksExpiresAtMs: 0,
    serviceAccountToken: null,
    serviceAccountTokenExpiresAtMs: 0,
    serviceAccountCacheKey: null,
  };
}

export function extractBearerToken(request) {
  const header = request.headers.get("Authorization") || request.headers.get("authorization") || "";
  const match = header.match(/^Bearer\s+([^\s]+)$/i);
  if (!match || !match[1]) {
    return null;
  }
  return match[1].trim();
}

export function parseServiceAccount(env) {
  const raw = env?.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (!raw || typeof raw !== "string" || !raw.trim()) {
    throw new Error("Worker misconfiguration: FIREBASE_SERVICE_ACCOUNT_JSON secret is not configured.");
  }

  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch {
    throw new Error("Worker misconfiguration: FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON.");
  }

  const clientEmail = typeof parsed?.client_email === "string" ? parsed.client_email.trim() : "";
  const privateKey = typeof parsed?.private_key === "string" ? parsed.private_key : "";
  const projectId = String(env?.FIREBASE_PROJECT_ID || parsed?.project_id || "").trim();

  if (!clientEmail || !privateKey || !projectId) {
    throw new Error(
      "Worker misconfiguration: service account JSON must contain client_email, private_key, and project_id."
    );
  }

  return {
    clientEmail,
    privateKey,
    projectId,
  };
}

export function isWorkerConfigured(env) {
  try {
    parseServiceAccount(env);
    return true;
  } catch {
    return false;
  }
}

/**
 * Verifies a Firebase Auth ID token using RS256 and Google's published JWKS.
 */
export async function verifyFirebaseIdToken(
  idToken,
  projectId,
  {
    fetchImpl = fetch,
    cryptoImpl = crypto,
    nowMs = () => Date.now(),
    cache = createAuthCache(),
  } = {}
) {
  if (!idToken || typeof idToken !== "string") {
    return { ok: false, status: 401, error: "Missing Firebase Auth ID token." };
  }

  const parts = idToken.split(".");
  if (parts.length !== 3) {
    return { ok: false, status: 401, error: "Malformed Firebase Auth ID token." };
  }

  let header;
  let payload;
  try {
    header = JSON.parse(base64UrlDecodeToString(parts[0]));
    payload = JSON.parse(base64UrlDecodeToString(parts[1]));
  } catch {
    return { ok: false, status: 401, error: "Invalid Firebase Auth ID token encoding." };
  }

  if (header?.alg !== "RS256" || typeof header?.kid !== "string" || !header.kid.trim()) {
    return { ok: false, status: 401, error: "Unsupported Firebase Auth ID token algorithm or missing key ID." };
  }

  const nowSec = Math.floor(nowMs() / 1000);
  const expectedIssuer = `https://securetoken.google.com/${projectId}`;

  if (payload?.aud !== projectId) {
    return { ok: false, status: 401, error: "Firebase ID token audience mismatch." };
  }
  if (payload?.iss !== expectedIssuer) {
    return { ok: false, status: 401, error: "Firebase ID token issuer mismatch." };
  }
  if (typeof payload?.sub !== "string" || payload.sub.trim().length === 0 || payload.sub.length > 128) {
    return { ok: false, status: 401, error: "Firebase ID token subject (uid) is invalid." };
  }
  if (typeof payload?.exp !== "number" || payload.exp <= nowSec - 30) {
    return { ok: false, status: 401, error: "Firebase ID token has expired." };
  }
  if (typeof payload?.iat !== "number" || payload.iat > nowSec + 300) {
    return { ok: false, status: 401, error: "Firebase ID token issued-at time is invalid." };
  }
  if (payload?.auth_time !== undefined && (typeof payload.auth_time !== "number" || payload.auth_time > nowSec + 300)) {
    return { ok: false, status: 401, error: "Firebase ID token auth_time is invalid." };
  }

  let jwk;
  try {
    jwk = await getJwksKey(header.kid, { fetchImpl, nowMs, cache });
  } catch (err) {
    return {
      ok: false,
      status: 503,
      retryable: true,
      error: `Unable to fetch Firebase public signing keys: ${sanitizeError(err, 160)}`,
    };
  }

  if (!jwk) {
    return { ok: false, status: 401, error: "Firebase ID token signing key not recognized." };
  }

  try {
    const publicKey = await cryptoImpl.subtle.importKey(
      "jwk",
      jwk,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"]
    );
    const signedBytes = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
    const signatureBytes = base64UrlDecodeToBytes(parts[2]);
    const valid = await cryptoImpl.subtle.verify(
      "RSASSA-PKCS1-v1_5",
      publicKey,
      signatureBytes,
      signedBytes
    );
    if (!valid) {
      return { ok: false, status: 401, error: "Invalid Firebase ID token signature." };
    }
  } catch {
    return { ok: false, status: 401, error: "Firebase ID token signature verification failed." };
  }

  return {
    ok: true,
    uid: payload.sub,
    email: typeof payload.email === "string" ? payload.email : null,
  };
}

/**
 * Authoritatively verifies that the authenticated uid exists in Firestore /users/{uid}
 * with an active ADMIN role. Never trusts client-supplied headers or claims alone.
 */
export async function verifyAuthoritativeAdmin(uid, firestoreClient) {
  if (!uid || typeof uid !== "string") {
    return { ok: false, status: 401, error: "Authenticated user ID is missing." };
  }

  const userLookup = await firestoreClient.getDocument(`users/${encodeURIComponent(uid)}`);
  if (!userLookup.ok) {
    if (userLookup.notFound) {
      return {
        ok: false,
        status: 403,
        error: "Forbidden: caller user profile does not exist.",
      };
    }
    return {
      ok: false,
      status: userLookup.retryable ? 503 : 502,
      retryable: Boolean(userLookup.retryable),
      error: `Unable to verify administrator profile: ${sanitizeError(userLookup.error, 160)}`,
    };
  }

  const role = String(userLookup.data?.role || "").trim().toUpperCase();
  const isActive = userLookup.data?.isActive;

  if (!ACTIVE_ADMIN_ROLES.includes(role)) {
    return {
      ok: false,
      status: 403,
      error: "Forbidden: only verified Administrators may access push notification endpoints.",
    };
  }
  if (isActive !== true) {
    return {
      ok: false,
      status: 403,
      error: "Forbidden: administrator account is inactive.",
    };
  }

  return {
    ok: true,
    uid,
    role,
    name:
      (typeof userLookup.data?.fullName === "string" && userLookup.data.fullName.trim()) ||
      (typeof userLookup.data?.name === "string" && userLookup.data.name.trim()) ||
      "Administrator",
  };
}

/**
 * Mints (or returns cached) Google OAuth2 access token using Service Account RS256 JWT.
 */
export async function getGoogleAccessToken(
  serviceAccount,
  {
    fetchImpl = fetch,
    cryptoImpl = crypto,
    nowMs = () => Date.now(),
    cache = createAuthCache(),
  } = {}
) {
  const now = nowMs();
  const cacheKey = `${serviceAccount.projectId}:${serviceAccount.clientEmail}`;
  if (
    cache.serviceAccountToken &&
    cache.serviceAccountCacheKey === cacheKey &&
    now < cache.serviceAccountTokenExpiresAtMs - 60_000
  ) {
    return cache.serviceAccountToken;
  }

  const iat = Math.floor(now / 1000);
  const exp = iat + 3600;
  const headerB64 = base64UrlEncodeString(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claimB64 = base64UrlEncodeString(
    JSON.stringify({
      iss: serviceAccount.clientEmail,
      scope: GOOGLE_OAUTH_SCOPES,
      aud: GOOGLE_OAUTH_TOKEN_URL,
      iat,
      exp,
    })
  );

  const signingInput = `${headerB64}.${claimB64}`;
  const privateKey = await importPkcs8PrivateKey(serviceAccount.privateKey, cryptoImpl);
  const sigBuffer = await cryptoImpl.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    privateKey,
    new TextEncoder().encode(signingInput)
  );
  const assertion = `${signingInput}.${base64UrlEncodeBytes(new Uint8Array(sigBuffer))}`;

  const tokenResp = await fetchImpl(GOOGLE_OAUTH_TOKEN_URL, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${encodeURIComponent(assertion)}`,
  });

  if (!tokenResp.ok) {
    throw new Error(`Google OAuth token exchange failed with HTTP ${tokenResp.status}.`);
  }

  let tokenJson;
  try {
    tokenJson = await tokenResp.json();
  } catch {
    throw new Error("Google OAuth token exchange returned invalid JSON.");
  }

  if (typeof tokenJson?.access_token !== "string" || !tokenJson.access_token) {
    throw new Error("Google OAuth token exchange response omitted access_token.");
  }

  const expiresInSec = Number(tokenJson.expires_in) || 3600;
  cache.serviceAccountToken = tokenJson.access_token;
  cache.serviceAccountCacheKey = cacheKey;
  cache.serviceAccountTokenExpiresAtMs = now + expiresInSec * 1000;
  return cache.serviceAccountToken;
}

async function getJwksKey(kid, { fetchImpl, nowMs, cache }) {
  const now = nowMs();
  if (cache.jwks && now < cache.jwksExpiresAtMs) {
    const cached = cache.jwks.find((k) => k.kid === kid);
    if (cached) return cached;
  }

  const resp = await fetchImpl(FIREBASE_JWKS_URL, { method: "GET" });
  if (!resp.ok) {
    throw new Error(`JWKS HTTP ${resp.status}`);
  }
  const body = await resp.json();
  const keys = Array.isArray(body?.keys) ? body.keys : [];
  const cacheControl = resp.headers?.get?.("cache-control") || "";
  const maxAgeMatch = cacheControl.match(/max-age=(\d+)/i);
  const ttlSec = maxAgeMatch ? Math.min(Math.max(Number(maxAgeMatch[1]), 60), 3600) : 300;
  cache.jwks = keys;
  cache.jwksExpiresAtMs = now + ttlSec * 1000;
  return keys.find((k) => k.kid === kid) || null;
}

async function importPkcs8PrivateKey(pem, cryptoImpl) {
  const normalized = String(pem || "").replace(/\\n/g, "\n");
  const base64Body = normalized
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  if (!base64Body) {
    throw new Error("Service account private_key is empty or malformed.");
  }
  const binaryStr = atob(base64Body);
  const bytes = new Uint8Array(binaryStr.length);
  for (let i = 0; i < binaryStr.length; i += 1) {
    bytes[i] = binaryStr.charCodeAt(i);
  }
  return cryptoImpl.subtle.importKey(
    "pkcs8",
    bytes.buffer,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"]
  );
}

export function base64UrlEncodeBytes(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i += 1) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export function base64UrlEncodeString(str) {
  return base64UrlEncodeBytes(new TextEncoder().encode(str));
}

export function base64UrlDecodeToBytes(input) {
  const padded = String(input)
    .replace(/-/g, "+")
    .replace(/_/g, "/")
    .padEnd(Math.ceil(String(input).length / 4) * 4, "=");
  const binary = atob(padded);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    out[i] = binary.charCodeAt(i);
  }
  return out;
}

export function base64UrlDecodeToString(input) {
  return new TextDecoder().decode(base64UrlDecodeToBytes(input));
}
