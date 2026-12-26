/**
 * Nursing Library Push Notification Worker V4 — Validation, Normalization & Logging
 *
 * Pure Web Standards JavaScript (Cloudflare Workers runtime compatible).
 * Centralizes strict request validation, semester normalization, automatic
 * publication eligibility checks, secret redaction, and structured logging.
 */

export const WORKER_VERSION = "v4";
export const WORKER_SERVICE_NAME = "nursing-library-push-v4";
export const MAX_REQUEST_BODY_BYTES = 16 * 1024;
export const CAMPAIGN_ID_REGEX = /^[A-Za-z0-9_-]{3,128}$/;

export const VALID_CATEGORIES = Object.freeze([
  "NEW_BOOK",
  "NEW_SYLLABUS",
  "NEW_RESEARCH_PAPER",
  "NEW_PYQ_PAPER",
  "ANNOUNCEMENT",
]);

export const VALID_TARGET_MODES = Object.freeze([
  "ALL_USERS",
  "SEMESTER_WISE",
]);

export const VALID_AUDIENCE_TYPES = Object.freeze([
  "ALL_STUDENTS_AND_TEACHERS",
  "STUDENTS_ONLY",
  "TEACHERS_ONLY",
  "SELECTED_SEMESTER_STUDENTS",
  "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS",
]);

export const RESOURCE_TYPE_TO_CATEGORY = Object.freeze({
  BOOK: "NEW_BOOK",
  NEW_BOOK: "NEW_BOOK",
  SYLLABUS: "NEW_SYLLABUS",
  NEW_SYLLABUS: "NEW_SYLLABUS",
  RESEARCH_PAPER: "NEW_RESEARCH_PAPER",
  NEW_RESEARCH_PAPER: "NEW_RESEARCH_PAPER",
  PREVIOUS_YEAR_PAPER: "NEW_PYQ_PAPER",
  PYQ: "NEW_PYQ_PAPER",
  NEW_PYQ_PAPER: "NEW_PYQ_PAPER",
  ANNOUNCEMENT: "ANNOUNCEMENT",
});

export const CATEGORY_TO_RESOURCE_TYPE = Object.freeze({
  NEW_BOOK: "BOOK",
  NEW_SYLLABUS: "SYLLABUS",
  NEW_RESEARCH_PAPER: "RESEARCH_PAPER",
  NEW_PYQ_PAPER: "PREVIOUS_YEAR_PAPER",
  ANNOUNCEMENT: "ANNOUNCEMENT",
});

export const CATEGORY_TO_CAMPAIGN_PREFIX = Object.freeze({
  NEW_BOOK: "pub_book_",
  NEW_SYLLABUS: "pub_syllabus_",
  NEW_RESEARCH_PAPER: "pub_research_",
  NEW_PYQ_PAPER: "pub_pyq_",
});

export const CATEGORY_TO_DEEP_LINK_ROUTE = Object.freeze({
  NEW_BOOK: "books",
  NEW_SYLLABUS: "syllabus",
  NEW_RESEARCH_PAPER: "research",
  NEW_PYQ_PAPER: "pyq",
  ANNOUNCEMENT: "notifications",
});

/**
 * Redacts credentials, tokens, PEM keys, and sensitive query/form fields
 * so secrets can never leak into logs or HTTP responses.
 */
export function sanitizeError(value, maxLen = 400) {
  let raw = "";
  if (value instanceof Error) {
    raw = value.message || value.name || "Unknown error";
  } else if (typeof value === "string") {
    raw = value;
  } else if (value != null) {
    try {
      raw = JSON.stringify(value);
    } catch {
      raw = String(value);
    }
  }

  return raw
    .replace(/-----BEGIN [A-Z0-9 ]+-----[\s\S]*?-----END [A-Z0-9 ]+-----/gi, "[REDACTED_PRIVATE_KEY]")
    .replace(/Bearer\s+[A-Za-z0-9\-._~+/]+=*/gi, "Bearer [REDACTED]")
    .replace(/("?(?:private_key|access_token|id_token|refresh_token|client_secret|service_account|authorization|token)"?\s*[:=]\s*)"?[^",\s}&]+"?/gi, '$1"[REDACTED]"')
    .replace(/(assertion|access_token|id_token|refresh_token|key|token)=[^&\s]+/gi, "$1=[REDACTED]")
    .replace(/eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/g, "[REDACTED_JWT]")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, maxLen);
}

/**
 * Recursively sanitizes structured log payloads before emitting JSON logs.
 */
function sanitizeLogValue(value, keyName = "") {
  const lowerKey = String(keyName || "").toLowerCase();
  if (
    lowerKey.includes("secret") ||
    lowerKey.includes("private_key") ||
    lowerKey.includes("privatekey") ||
    lowerKey.includes("authorization") ||
    lowerKey.includes("access_token") ||
    lowerKey.includes("accesstoken") ||
    lowerKey.includes("id_token") ||
    lowerKey.includes("idtoken") ||
    lowerKey.includes("fcmtoken") ||
    lowerKey === "token" ||
    lowerKey === "assertion"
  ) {
    return "[REDACTED]";
  }
  if (typeof value === "string") {
    return sanitizeError(value, 300);
  }
  if (Array.isArray(value)) {
    return value.slice(0, 25).map((item) => sanitizeLogValue(item));
  }
  if (value && typeof value === "object") {
    const out = {};
    for (const [k, v] of Object.entries(value)) {
      out[k] = sanitizeLogValue(v, k);
    }
    return out;
  }
  return value;
}

/**
 * Emits a structured, secret-safe JSON log line.
 */
export function logEvent(level, event, details = {}, logger = console) {
  const entry = {
    ts: new Date().toISOString(),
    service: WORKER_SERVICE_NAME,
    version: WORKER_VERSION,
    level,
    event,
    ...sanitizeLogValue(details),
  };
  const serialized = JSON.stringify(entry);
  if (level === "error" && typeof logger.error === "function") {
    logger.error(serialized);
  } else if (level === "warn" && typeof logger.warn === "function") {
    logger.warn(serialized);
  } else if (typeof logger.log === "function") {
    logger.log(serialized);
  }
}

export function isValidCampaignId(campaignId) {
  return typeof campaignId === "string" && CAMPAIGN_ID_REGEX.test(campaignId);
}

export function sanitizeIdentifierForCampaignId(rawId, maxLen = 96) {
  const cleaned = String(rawId || "")
    .trim()
    .replace(/[^A-Za-z0-9_-]+/g, "_")
    .replace(/_+/g, "_")
    .replace(/^_+|_+$/g, "")
    .slice(0, maxLen);
  return cleaned;
}

/**
 * Normalizes a single semester value (integer or numeric string like "1" or "Semester 3")
 * to an integer in 1..8, or null if invalid.
 */
export function normalizeSemesterValue(raw) {
  if (typeof raw === "number" && Number.isInteger(raw)) {
    return raw >= 1 && raw <= 8 ? raw : null;
  }
  if (typeof raw === "string") {
    const trimmed = raw.trim();
    if (!trimmed) return null;
    if (/^[1-8]$/.test(trimmed)) {
      return Number.parseInt(trimmed, 10);
    }
    const semMatch = trimmed.match(/^(?:sem(?:ester)?\s*[-:#]?\s*)([1-8])$/i);
    if (semMatch) {
      return Number.parseInt(semMatch[1], 10);
    }
  }
  return null;
}

/**
 * Normalizes a list of semesters to sorted unique integers in 1..8.
 */
export function normalizeSemesters(values) {
  if (!Array.isArray(values)) return [];
  const seen = new Set();
  for (const raw of values) {
    const sem = normalizeSemesterValue(raw);
    if (sem !== null) {
      seen.add(sem);
    }
  }
  return Array.from(seen).sort((a, b) => a - b);
}

export function normalizeCategory(raw) {
  const key = String(raw || "").trim().toUpperCase();
  if (RESOURCE_TYPE_TO_CATEGORY[key]) {
    return RESOURCE_TYPE_TO_CATEGORY[key];
  }
  return null;
}

export function normalizeTargetMode(raw, targetSemesters = []) {
  const key = String(raw || "").trim().toUpperCase();
  if (VALID_TARGET_MODES.includes(key)) {
    return key;
  }
  return targetSemesters.length > 0 ? "SEMESTER_WISE" : "ALL_USERS";
}

export function normalizeAudienceType(raw, targetMode = "ALL_USERS") {
  const key = String(raw || "").trim().toUpperCase();
  if (VALID_AUDIENCE_TYPES.includes(key)) {
    return key;
  }
  return targetMode === "SEMESTER_WISE"
    ? "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS"
    : "ALL_STUDENTS_AND_TEACHERS";
}

export const MAX_ACTION_URL_LENGTH = 2000;

/**
 * Validates an optional notification action URL as a safe HTTPS URL.
 * Rejects non-HTTPS schemes, whitespace, control characters, embedded credentials,
 * backslashes in authority, localhost, IP literals, and invalid hostnames.
 */
export function normalizeActionUrl(raw) {
  if (typeof raw !== "string") return null;
  if (raw.length === 0 || raw.length > MAX_ACTION_URL_LENGTH) return null;
  if (/\s/.test(raw) || /[\u0000-\u001F\u007F]/.test(raw)) return null;
  if (!raw.startsWith("https://")) return null;

  const afterScheme = raw.slice("https://".length);
  const authorityEnd = afterScheme.search(/[/?#]/);
  const authority = authorityEnd === -1 ? afterScheme : afterScheme.slice(0, authorityEnd);
  if (!authority || authority.includes("@") || authority.includes("\\")) return null;

  let parsed;
  try {
    parsed = new URL(raw);
  } catch {
    return null;
  }

  if (parsed.protocol !== "https:") return null;
  if (parsed.username || parsed.password) return null;

  const hostname = parsed.hostname;
  if (!hostname) return null;
  const lowerHost = hostname.toLowerCase();
  if (lowerHost === "localhost" || lowerHost.endsWith(".localhost")) return null;
  if (hostname.startsWith("[") || hostname.endsWith("]")) return null;
  if (!hostname.includes(".") || hostname.startsWith(".") || hostname.endsWith(".") || hostname.includes("..")) {
    return null;
  }
  const labels = hostname.split(".");
  for (const label of labels) {
    if (!label || label.length > 63 || !/^[A-Za-z0-9-]+$/.test(label) || label.startsWith("-") || label.endsWith("-")) {
      return null;
    }
  }
  if (/^\d+$/.test(labels[labels.length - 1])) return null;

  return raw;
}

/**
 * Safely parses JSON request body with strict byte-size enforcement.
 */
export async function readJsonBodyWithLimit(request, maxBytes = MAX_REQUEST_BODY_BYTES) {
  const contentLengthHeader = request.headers.get("content-length");
  if (contentLengthHeader !== null) {
    const parsedLen = Number.parseInt(contentLengthHeader, 10);
    if (!Number.isFinite(parsedLen) || parsedLen < 0 || parsedLen > maxBytes) {
      return {
        ok: false,
        status: 413,
        error: `Request body exceeds maximum allowed size (${maxBytes} bytes).`,
      };
    }
  }

  let rawText = "";
  try {
    rawText = await request.text();
  } catch {
    return {
      ok: false,
      status: 400,
      error: "Unable to read request body.",
    };
  }

  const byteLen = new TextEncoder().encode(rawText).byteLength;
  if (byteLen > maxBytes) {
    return {
      ok: false,
      status: 413,
      error: `Request body exceeds maximum allowed size (${maxBytes} bytes).`,
    };
  }

  if (!rawText.trim()) {
    return {
      ok: false,
      status: 400,
      error: "Request body is required and must be valid JSON.",
    };
  }

  try {
    const parsed = JSON.parse(rawText);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return {
        ok: false,
        status: 400,
        error: "Request body must be a JSON object.",
      };
    }
    return { ok: true, body: parsed };
  } catch {
    return {
      ok: false,
      status: 400,
      error: "Invalid JSON request body.",
    };
  }
}

/**
 * Validates POST /dispatch-campaign request body.
 */
export function validateDispatchRequestBody(body) {
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return { ok: false, error: "Request body must be a JSON object." };
  }

  const campaignId = typeof body.campaignId === "string" ? body.campaignId.trim() : "";
  if (!isValidCampaignId(campaignId)) {
    return {
      ok: false,
      error: "campaignId is required and must match ^[A-Za-z0-9_-]{3,128}$.",
    };
  }

  if (body.retry !== undefined && typeof body.retry !== "boolean") {
    return {
      ok: false,
      error: "retry must be a boolean when provided.",
    };
  }

  return {
    ok: true,
    value: {
      campaignId,
      retry: Boolean(body.retry),
    },
  };
}

/**
 * Validates GET /campaign-status campaignId from query parameter or path segment.
 */
export function extractCampaignStatusId(url) {
  const queryId = url.searchParams.get("campaignId");
  if (queryId !== null) {
    const trimmed = queryId.trim();
    if (!isValidCampaignId(trimmed)) {
      return {
        ok: false,
        error: "campaignId query parameter must match ^[A-Za-z0-9_-]{3,128}$.",
      };
    }
    return { ok: true, campaignId: trimmed };
  }

  const pathname = url.pathname.replace(/\/+$/, "");
  if (pathname.startsWith("/campaign-status/")) {
    const segment = decodeURIComponent(pathname.slice("/campaign-status/".length)).trim();
    if (!isValidCampaignId(segment)) {
      return {
        ok: false,
        error: "campaignId path parameter must match ^[A-Za-z0-9_-]{3,128}$.",
      };
    }
    return { ok: true, campaignId: segment };
  }

  return {
    ok: false,
    error: "campaignId is required via ?campaignId=<id> or /campaign-status/<id>.",
  };
}

/**
 * Evaluates whether a resource publication event is eligible to create/dispatch
 * an automatic notification campaign.
 *
 * Enforces:
 * - Only supported resource types (BOOK, PREVIOUS_YEAR_PAPER, SYLLABUS, RESEARCH_PAPER)
 * - Publication must have succeeded (`publishSucceeded !== false`)
 * - Drafts (`DRAFT`), verify-only states (`VERIFIED`), and inactive items are rejected
 * - Unchanged republishing (`wasAlreadyPublished === true` or `previousStatus === "PUBLISHED"`) is rejected
 * - Deterministic campaign ID prevents duplicate automatic notifications
 */
export function evaluatePublicationNotificationEligibility(event) {
  if (!event || typeof event !== "object") {
    return { eligible: false, reason: "INVALID_PUBLICATION_EVENT" };
  }

  const category = normalizeCategory(event.resourceType || event.category);
  if (!category || category === "ANNOUNCEMENT") {
    return { eligible: false, reason: "UNSUPPORTED_RESOURCE_TYPE" };
  }

  if (event.publishSucceeded === false) {
    return { eligible: false, reason: "PUBLICATION_FAILED" };
  }

  const normalizedStatus = String(event.status || "PUBLISHED").trim().toUpperCase();
  if (normalizedStatus === "DRAFT") {
    return { eligible: false, reason: "DRAFT_RESOURCE_EXCLUDED" };
  }
  if (normalizedStatus === "VERIFIED") {
    return { eligible: false, reason: "VERIFY_ONLY_ACTION_EXCLUDED" };
  }
  if (normalizedStatus !== "PUBLISHED") {
    return { eligible: false, reason: "RESOURCE_NOT_PUBLISHED" };
  }

  if (event.isActive === false) {
    return { eligible: false, reason: "INACTIVE_RESOURCE_EXCLUDED" };
  }

  const prevStatus = String(event.previousStatus || "").trim().toUpperCase();
  if (event.wasAlreadyPublished === true || prevStatus === "PUBLISHED") {
    return { eligible: false, reason: "DUPLICATE_REPUBLISH_EXCLUDED" };
  }

  const sanitizedResourceId = sanitizeIdentifierForCampaignId(event.resourceId);
  if (!sanitizedResourceId) {
    return { eligible: false, reason: "MISSING_RESOURCE_ID" };
  }

  const prefix = CATEGORY_TO_CAMPAIGN_PREFIX[category];
  const campaignId = `${prefix}${sanitizedResourceId}`.slice(0, 128);
  if (!isValidCampaignId(campaignId)) {
    return { eligible: false, reason: "INVALID_DERIVED_CAMPAIGN_ID" };
  }

  const contentTitle = String(event.contentTitle || event.title || "").trim().slice(0, 200);
  if (!contentTitle) {
    return { eligible: false, reason: "MISSING_RESOURCE_TITLE" };
  }

  const semestersInput = Array.isArray(event.targetSemesters)
    ? event.targetSemesters
    : event.semester != null
      ? [event.semester]
      : [];
  const targetSemesters = normalizeSemesters(semestersInput);
  const targetMode = targetSemesters.length > 0 ? "SEMESTER_WISE" : "ALL_USERS";
  const audienceType = targetMode === "SEMESTER_WISE"
    ? "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS"
    : "ALL_STUDENTS_AND_TEACHERS";

  const resourceType = CATEGORY_TO_RESOURCE_TYPE[category];
  const defaultTitle = buildDefaultAutomaticTitle(category, targetSemesters);
  const title = String(event.notificationTitle || defaultTitle).trim().slice(0, 140);
  const body = String(
    event.notificationBody ||
      buildDefaultAutomaticBody(category, contentTitle, targetSemesters, event.universityName)
  )
    .trim()
    .slice(0, 1000);

  return {
    eligible: true,
    reason: "ELIGIBLE",
    campaignSpec: {
      id: campaignId,
      eventKey: campaignId,
      title,
      body,
      category,
      resourceType,
      targetMode,
      audienceType,
      targetSemesters,
      contentId: String(event.resourceId).trim().slice(0, 128),
      contentTitle,
      universityId: event.universityId ? String(event.universityId).trim().slice(0, 128) : null,
      deepLinkRoute: CATEGORY_TO_DEEP_LINK_ROUTE[category],
      isAutomatic: true,
    },
  };
}

function buildDefaultAutomaticTitle(category, targetSemesters) {
  const semSuffix = targetSemesters.length === 1 ? ` (Sem ${targetSemesters[0]})` : "";
  switch (category) {
    case "NEW_BOOK":
      return `New Nursing Book Published${semSuffix}`;
    case "NEW_PYQ_PAPER":
      return `New PYQ Paper Published${semSuffix}`;
    case "NEW_SYLLABUS":
      return `New Syllabus Published${semSuffix}`;
    case "NEW_RESEARCH_PAPER":
      return "New Research Paper Published";
    default:
      return "New Nursing Library Update";
  }
}

function buildDefaultAutomaticBody(category, contentTitle, targetSemesters, universityName) {
  const semText =
    targetSemesters.length > 0
      ? ` for Semester ${targetSemesters.join(", ")}`
      : "";
  const uniText = universityName ? ` (${String(universityName).trim()})` : "";
  switch (category) {
    case "NEW_BOOK":
      return `"${contentTitle}" is now available in Books${semText}.`;
    case "NEW_PYQ_PAPER":
      return `"${contentTitle}"${uniText} is now available in Previous Year Papers${semText}.`;
    case "NEW_SYLLABUS":
      return `"${contentTitle}"${uniText} syllabus is now available${semText}.`;
    case "NEW_RESEARCH_PAPER":
      return `"${contentTitle}" is now available in Research Papers.`;
    default:
      return `"${contentTitle}" is now available in Nursing Library.`;
  }
}
