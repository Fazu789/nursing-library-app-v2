/**
 * Nursing Library Push Notification Worker V4 — Firestore REST Client & Subrequest Budget Tracker
 *
 * Pure Web Standards JavaScript (Cloudflare Workers runtime compatible).
 * - Tracks EVERY external fetch (JWKS, OAuth2, Firestore REST, FCM HTTP v1) in one shared tracker
 * - Enforces Cloudflare Workers Free Tier 50-subrequest limit with mandatory safety margin
 * - Checks response.ok on every Firestore read/write
 * - Supports bounded single retry on retryable finalization PATCH errors
 */

import {
  normalizeActionUrl,
  normalizeAudienceType,
  normalizeCategory,
  normalizeSemesters,
  normalizeTargetMode,
  sanitizeError,
} from "./validation.js";

export const CLOUDFLARE_FREE_PLAN_SUBREQUEST_LIMIT = 50;
export const DEFAULT_SUBREQUEST_BUDGET = 40;
export const MAX_FREE_TIER_SUBREQUEST_BUDGET = 44; // Always preserves >= 6-subrequest safety margin below 50
export const FINALIZATION_PATCH_RESERVE = 2; // 1 primary final PATCH + 1 bounded transient retry
export const FIRESTORE_RETRY_DELAY_MS = 120;

export function resolveSubrequestBudget(env) {
  const parsed = Number.parseInt(String(env?.MAX_SUBREQUESTS_PER_INVOCATION || ""), 10);
  if (Number.isFinite(parsed) && parsed >= 10) {
    return Math.min(parsed, MAX_FREE_TIER_SUBREQUEST_BUDGET);
  }
  return DEFAULT_SUBREQUEST_BUDGET;
}

/**
 * Shared per-invocation subrequest tracker covering ALL outbound fetch calls:
 * Firebase JWKS, Google OAuth2 token exchange, Firestore REST, and FCM HTTP v1.
 */
export function createSubrequestTracker(maxBudget = DEFAULT_SUBREQUEST_BUDGET) {
  const safeBudget = Math.min(
    Math.max(10, Number(maxBudget) || DEFAULT_SUBREQUEST_BUDGET),
    MAX_FREE_TIER_SUBREQUEST_BUDGET
  );
  let used = 0;
  const breakdown = {
    auth: 0,
    firestore: 0,
    fcm: 0,
    other: 0,
  };

  function classifyCategory(url) {
    const str = String(url || "");
    if (str.includes("googleapis.com/service_accounts") || str.includes("oauth2.googleapis.com")) {
      return "auth";
    }
    if (str.includes("firestore.googleapis.com")) {
      return "firestore";
    }
    if (str.includes("fcm.googleapis.com")) {
      return "fcm";
    }
    return "other";
  }

  const tracker = {
    get used() {
      return used;
    },
    get limit() {
      return safeBudget;
    },
    get freePlanCap() {
      return CLOUDFLARE_FREE_PLAN_SUBREQUEST_LIMIT;
    },
    get breakdown() {
      return { ...breakdown };
    },
    remaining(reserve = 0) {
      return Math.max(0, safeBudget - used - reserve);
    },
    canSpend(count = 1, reserve = 0) {
      return used + count + reserve <= safeBudget;
    },
    record(count = 1, category = "other") {
      used += count;
      if (category in breakdown) {
        breakdown[category] += count;
      } else {
        breakdown.other += count;
      }
      return used;
    },
    /**
     * Wraps a fetch implementation so every outbound HTTP call is counted once
     * in the shared budget and hard-guarded against exceeding Cloudflare's 50-subrequest limit.
     */
    wrapFetch(rawFetchImpl) {
      if (rawFetchImpl && rawFetchImpl.__trackedBy === tracker) {
        return rawFetchImpl;
      }
      const wrapped = async (input, init) => {
        if (used + 1 > CLOUDFLARE_FREE_PLAN_SUBREQUEST_LIMIT) {
          throw new Error(
            `Subrequest budget hard cap reached (${used}/${CLOUDFLARE_FREE_PLAN_SUBREQUEST_LIMIT}).`
          );
        }
        const url = typeof input === "string" ? input : input?.url || "";
        tracker.record(1, classifyCategory(url));
        return rawFetchImpl(input, init);
      };
      wrapped.__isTrackedFetch = true;
      wrapped.__trackedBy = tracker;
      return wrapped;
    },
  };

  return tracker;
}

export function isRetryableHttpStatus(status) {
  return status === 408 || status === 429 || (status >= 500 && status <= 599);
}

/**
 * Creates a Firestore REST client scoped to one invocation & shared subrequest tracker.
 */
export function createFirestoreClient({
  projectId,
  accessToken,
  fetchImpl = fetch,
  subrequestTracker = createSubrequestTracker(),
  sleepImpl = defaultSleep,
}) {
  const docsBaseUrl = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/databases/(default)/documents`;
  const docNamePrefix = `projects/${projectId}/databases/(default)/documents`;
  const trackedFetch = subrequestTracker.wrapFetch(fetchImpl);

  async function requestJson(url, options = {}) {
    let resp;
    try {
      resp = await trackedFetch(url, {
        ...options,
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json",
          ...(options.headers || {}),
        },
      });
    } catch (err) {
      return {
        ok: false,
        status: 0,
        retryable: true,
        error: sanitizeError(err, 220) || "Network error contacting Firestore",
      };
    }

    const status = resp.status;
    let bodyText = "";
    try {
      bodyText = await resp.text();
    } catch {
      bodyText = "";
    }

    let json = null;
    if (bodyText) {
      try {
        json = JSON.parse(bodyText);
      } catch {
        json = null;
      }
    }

    if (!resp.ok) {
      const msg =
        json?.error?.message ||
        (Array.isArray(json) && json[0]?.error?.message) ||
        bodyText ||
        `Firestore HTTP ${status}`;
      return {
        ok: false,
        status,
        notFound: status === 404,
        preconditionFailed: status === 409 || status === 412,
        retryable: isRetryableHttpStatus(status),
        error: sanitizeError(msg, 260),
        rawError: json?.error || null,
      };
    }

    return { ok: true, status, json };
  }

  return {
    projectId,
    docNamePrefix,
    subrequestTracker,

    documentName(relativePath) {
      return `${docNamePrefix}/${relativePath.replace(/^\/+/, "")}`;
    },

    async getDocument(relativePath) {
      const res = await requestJson(`${docsBaseUrl}/${relativePath.replace(/^\/+/, "")}`, {
        method: "GET",
      });
      if (!res.ok) return res;
      return {
        ok: true,
        status: res.status,
        raw: res.json,
        data: parseFirestoreFields(res.json?.fields || {}),
        updateTime: res.json?.updateTime || null,
        createTime: res.json?.createTime || null,
        name: res.json?.name || null,
      };
    },

    /**
     * Creates a document only if it does not already exist (`currentDocument.exists=false`).
     * Never silently overwrites an existing campaign or inbox record.
     */
    async createDocumentIfAbsent(relativePath, fieldsObj) {
      const url = `${docsBaseUrl}/${relativePath.replace(/^\/+/, "")}?currentDocument.exists=false`;
      const res = await requestJson(url, {
        method: "PATCH",
        body: JSON.stringify({ fields: encodeFirestoreFields(fieldsObj) }),
      });
      if (!res.ok) {
        if (res.status === 409 || res.status === 412) {
          return { ok: false, alreadyExists: true, status: res.status, error: res.error };
        }
        return res;
      }
      return {
        ok: true,
        status: res.status,
        raw: res.json,
        data: parseFirestoreFields(res.json?.fields || {}),
        updateTime: res.json?.updateTime || null,
      };
    },

    /**
     * Patches specified fields on a Firestore document with strict response.ok checking.
     * Supports optimistic concurrency via `expectedUpdateTime` and bounded 1-retry for
     * confirmed retryable finalization failures when `retryOnceOnTransient` is true.
     */
    async patchDocument(
      relativePath,
      fieldsObj,
      {
        expectedUpdateTime = null,
        retryOnceOnTransient = false,
      } = {}
    ) {
      const fieldNames = Object.keys(fieldsObj);
      const params = new URLSearchParams();
      for (const field of fieldNames) {
        params.append("updateMask.fieldPaths", field);
      }
      if (expectedUpdateTime) {
        params.set("currentDocument.updateTime", expectedUpdateTime);
      }

      const url = `${docsBaseUrl}/${relativePath.replace(/^\/+/, "")}?${params.toString()}`;
      const body = JSON.stringify({ fields: encodeFirestoreFields(fieldsObj) });

      let attempt = 0;
      const maxAttempts = retryOnceOnTransient ? 2 : 1;
      let lastResult = null;

      while (attempt < maxAttempts) {
        attempt += 1;
        lastResult = await requestJson(url, { method: "PATCH", body });
        if (lastResult.ok) {
          return {
            ok: true,
            status: lastResult.status,
            attempts: attempt,
            raw: lastResult.json,
            data: parseFirestoreFields(lastResult.json?.fields || {}),
            updateTime: lastResult.json?.updateTime || null,
          };
        }
        if (
          attempt < maxAttempts &&
          lastResult.retryable &&
          !lastResult.preconditionFailed &&
          subrequestTracker.canSpend(1, 0)
        ) {
          await sleepImpl(FIRESTORE_RETRY_DELAY_MS);
          continue;
        }
        break;
      }

      return {
        ...lastResult,
        attempts: attempt,
      };
    },

    async listUsersPage({ pageSize = 50, pageToken = null } = {}) {
      const params = new URLSearchParams();
      params.set("pageSize", String(Math.min(Math.max(1, pageSize), 100)));
      if (pageToken) {
        params.set("pageToken", pageToken);
      }
      const res = await requestJson(`${docsBaseUrl}/users?${params.toString()}`, {
        method: "GET",
      });
      if (!res.ok) return res;

      const docs = Array.isArray(res.json?.documents) ? res.json.documents : [];
      const users = docs
        .map((doc) => {
          const id = extractDocId(doc?.name);
          if (!id) return null;
          return {
            id,
            ...parseFirestoreFields(doc.fields || {}),
          };
        })
        .filter(Boolean);

      return {
        ok: true,
        users,
        nextPageToken:
          typeof res.json?.nextPageToken === "string" && res.json.nextPageToken
            ? res.json.nextPageToken
            : null,
      };
    },

    /**
     * Fetches up to 100 documents in a single Firestore :batchGet subrequest.
     */
    async batchGetDocuments(relativePaths) {
      if (!Array.isArray(relativePaths) || relativePaths.length === 0) {
        return { ok: true, found: new Map(), missing: new Set() };
      }

      const documents = relativePaths.map((p) => this.documentName(p));
      const res = await requestJson(`${docsBaseUrl}:batchGet`, {
        method: "POST",
        body: JSON.stringify({ documents }),
      });
      if (!res.ok) return res;

      const found = new Map();
      const missing = new Set();
      const items = Array.isArray(res.json) ? res.json : [];
      for (const item of items) {
        if (item?.found?.name) {
          const rel = stripDocPrefix(item.found.name, docNamePrefix);
          found.set(rel, {
            raw: item.found,
            data: parseFirestoreFields(item.found.fields || {}),
            updateTime: item.found.updateTime || null,
          });
        } else if (item?.missing) {
          missing.add(stripDocPrefix(item.missing, docNamePrefix));
        }
      }

      return { ok: true, found, missing };
    },

    /**
     * Lists active FCM tokens for a user. Always returns a structured result
     * (`ok: false` on HTTP/network failure) instead of silently returning [].
     */
    async listActiveUserFcmTokens(uid) {
      const res = await requestJson(
        `${docsBaseUrl}/users/${encodeURIComponent(uid)}/fcm_tokens?pageSize=25`,
        { method: "GET" }
      );
      if (!res.ok) {
        return {
          ok: false,
          status: res.status,
          retryable: Boolean(res.retryable),
          error: res.error,
          tokens: [],
        };
      }

      const docs = Array.isArray(res.json?.documents) ? res.json.documents : [];
      const tokens = [];
      for (const doc of docs) {
        const tokenId = extractDocId(doc?.name);
        if (!tokenId) continue;
        const data = parseFirestoreFields(doc.fields || {});
        const tokenStr = typeof data.token === "string" ? data.token.trim() : "";
        if (data.isActive !== false && tokenStr.length >= 20) {
          tokens.push({
            tokenId,
            token: tokenStr,
            platform: typeof data.platform === "string" ? data.platform : "ANDROID",
            docName: doc.name,
          });
        }
      }

      return { ok: true, status: res.status, retryable: false, tokens };
    },

    /**
     * Commits batched Firestore writes (`:commit`) with explicit `res.ok` checking.
     */
    async commitWrites(writes) {
      if (!Array.isArray(writes) || writes.length === 0) {
        return { ok: true, status: 200, writeResults: [] };
      }
      const res = await requestJson(`${docsBaseUrl}:commit`, {
        method: "POST",
        body: JSON.stringify({ writes }),
      });
      if (!res.ok) return res;
      return {
        ok: true,
        status: res.status,
        writeResults: Array.isArray(res.json?.writeResults) ? res.json.writeResults : [],
      };
    },
  };
}

export function extractDocId(docName) {
  if (typeof docName !== "string" || !docName) return null;
  const parts = docName.split("/");
  return parts[parts.length - 1] || null;
}

function stripDocPrefix(fullName, prefix) {
  const marker = `${prefix}/`;
  return fullName.startsWith(marker) ? fullName.slice(marker.length) : fullName;
}

/**
 * Encodes plain JS values into Firestore REST typed values.
 * Use `{ __firestoreTimestamp: isoString }` to encode an explicit `timestampValue`.
 */
export function toFirestoreValue(val) {
  if (val === null || val === undefined) {
    return { nullValue: null };
  }
  if (typeof val === "object" && typeof val.__firestoreTimestamp === "string") {
    return { timestampValue: val.__firestoreTimestamp };
  }
  if (val instanceof Date) {
    return { timestampValue: val.toISOString() };
  }
  if (typeof val === "boolean") {
    return { booleanValue: val };
  }
  if (typeof val === "number") {
    if (Number.isInteger(val)) {
      return { integerValue: String(val) };
    }
    return { doubleValue: val };
  }
  if (typeof val === "string") {
    return { stringValue: val };
  }
  if (Array.isArray(val)) {
    return {
      arrayValue: {
        values: val.map((item) => toFirestoreValue(item)),
      },
    };
  }
  if (typeof val === "object") {
    return {
      mapValue: {
        fields: encodeFirestoreFields(val),
      },
    };
  }
  return { stringValue: String(val) };
}

export function firestoreTimestamp(isoString) {
  return { __firestoreTimestamp: isoString };
}

export function encodeFirestoreFields(obj) {
  const fields = {};
  for (const [k, v] of Object.entries(obj || {})) {
    if (v === undefined) continue;
    fields[k] = toFirestoreValue(v);
  }
  return fields;
}

export function fromFirestoreValue(val) {
  if (!val || typeof val !== "object") return null;
  if ("nullValue" in val) return null;
  if ("stringValue" in val) return val.stringValue;
  if ("booleanValue" in val) return Boolean(val.booleanValue);
  if ("integerValue" in val) return Number.parseInt(val.integerValue, 10);
  if ("doubleValue" in val) return Number(val.doubleValue);
  if ("timestampValue" in val) return val.timestampValue;
  if ("arrayValue" in val) {
    const vals = Array.isArray(val.arrayValue?.values) ? val.arrayValue.values : [];
    return vals.map((item) => fromFirestoreValue(item));
  }
  if ("mapValue" in val) {
    return parseFirestoreFields(val.mapValue?.fields || {});
  }
  return null;
}

export function parseFirestoreFields(fields) {
  const out = {};
  for (const [k, v] of Object.entries(fields || {})) {
    out[k] = fromFirestoreValue(v);
  }
  return out;
}

export function parseTimestampMs(raw) {
  if (typeof raw === "number" && Number.isFinite(raw)) {
    return raw;
  }
  if (typeof raw === "string" && raw.trim()) {
    const parsed = Date.parse(raw);
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
}

/**
 * Normalizes a Firestore campaign document into a consistent internal model
 * compatible with Android `PushNotificationRepository.parseCampaign()`.
 */
export function parseCampaignRecord(campaignId, docData, updateTime = null) {
  const targetSemesters = normalizeSemesters(docData?.targetSemesters || []);
  const category = normalizeCategory(docData?.category) || "ANNOUNCEMENT";
  const targetMode = normalizeTargetMode(docData?.targetMode, targetSemesters);
  const audienceType = normalizeAudienceType(docData?.audienceType, targetMode);

  return {
    id: campaignId,
    eventKey: typeof docData?.eventKey === "string" && docData.eventKey ? docData.eventKey : campaignId,
    title: typeof docData?.title === "string" ? docData.title : "",
    body: typeof docData?.body === "string" ? docData.body : "",
    category,
    resourceType: typeof docData?.resourceType === "string" ? docData.resourceType : null,
    targetMode,
    audienceType,
    targetSemesters,
    contentId: typeof docData?.contentId === "string" && docData.contentId ? docData.contentId : null,
    contentTitle: typeof docData?.contentTitle === "string" && docData.contentTitle ? docData.contentTitle : null,
    universityId: typeof docData?.universityId === "string" && docData.universityId ? docData.universityId : null,
    actionUrl: normalizeActionUrl(docData?.actionUrl),
    isAutomatic: Boolean(docData?.isAutomatic),
    createdByUid: typeof docData?.createdByUid === "string" ? docData.createdByUid : "",
    createdByName: typeof docData?.createdByName === "string" ? docData.createdByName : "Administrator",
    status: typeof docData?.status === "string" ? docData.status.trim().toUpperCase() : "QUEUED",
    deliveryOutcome: typeof docData?.deliveryOutcome === "string" ? docData.deliveryOutcome : null,
    targetUserCount: Math.max(0, Number(docData?.targetUserCount) || 0),
    inboxWrittenCount: Math.max(0, Number(docData?.inboxWrittenCount) || 0),
    fcmAcceptedCount: Math.max(0, Number(docData?.fcmAcceptedCount) || 0),
    fcmFailedCount: Math.max(0, Number(docData?.fcmFailedCount) || 0),
    fcmPermanentFailedCount: Math.max(0, Number(docData?.fcmPermanentFailedCount) || 0),
    fcmTransientFailedCount: Math.max(0, Number(docData?.fcmTransientFailedCount) || 0),
    fcmUncertainCount: Math.max(0, Number(docData?.fcmUncertainCount) || 0),
    invalidTokensCleanedCount: Math.max(0, Number(docData?.invalidTokensCleanedCount) || 0),
    attemptCount: Math.max(0, Number(docData?.attemptCount) || 0),
    batchCount: Math.max(0, Number(docData?.batchCount) || 0),
    hasMoreRecipients: Boolean(docData?.hasMoreRecipients),
    batchInFlight: docData?.batchInFlight === true,
    hasBatchInFlightField: typeof docData?.batchInFlight === "boolean",
    continuationPageToken:
      typeof docData?.continuationPageToken === "string" && docData.continuationPageToken
        ? docData.continuationPageToken
        : null,
    continuationLastUid:
      typeof docData?.continuationLastUid === "string" && docData.continuationLastUid
        ? docData.continuationLastUid
        : null,
    lastError: typeof docData?.lastError === "string" && docData.lastError ? docData.lastError : null,
    createdAt: typeof docData?.createdAt === "string" ? docData.createdAt : null,
    updatedAt: typeof docData?.updatedAt === "string" ? docData.updatedAt : null,
    processedAt: typeof docData?.processedAt === "string" ? docData.processedAt : null,
    workerVersion: typeof docData?.workerVersion === "string" ? docData.workerVersion : null,
    updateTime: updateTime || null,
  };
}

function defaultSleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
