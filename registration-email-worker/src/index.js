/**
 * Nursing Library - New User Registration Email Notification Worker
 *
 * Compatible with Firebase Spark (Free) Plan — requires NO Firebase Blaze upgrade
 * and NO Firebase Cloud Functions billing. Runs on Cloudflare Workers Free Tier.
 *
 * Security & Reliability Guarantees:
 * 1. Cryptographically verifies caller's Firebase Auth ID Token (RS256 against Google JWKs)
 *    for project `nursing-library-79f9f`. Rejects unauthenticated/forged requests (HTTP 401).
 * 2. Reads authoritative user profile directly from Cloud Firestore `/users/{uid}` using
 *    a Firebase Service Account OAuth2 token (never trusts client-supplied profile fields).
 * 3. Only sends emails for active newly registered STUDENT or TEACHER accounts.
 * 4. Strictly enforces at-most-once email delivery per UID via deterministic Firestore
 *    document `/admin_notifications/reg_{uid}` with atomic create + optimistic retry lock.
 * 5. Records delivery status (IN_PROGRESS / DELIVERED / FAILED), attemptCount, and sanitized
 *    failure details in `/admin_notifications/reg_{uid}` while keeping firestore.rules locked
 *    (`allow write: if false;` for all clients).
 * 6. Supports safe retry when previous delivery failed, without ever duplicating DELIVERED UIDs.
 * 7. Never includes passwords, ID tokens, API keys, or sensitive credentials in emails or logs.
 *
 * Zero external npm dependencies. Pure Web Standards (fetch, crypto.subtle).
 */

const DEFAULT_PROJECT_ID = "nursing-library-79f9f";
const DEFAULT_EMAIL_PROVIDER = "brevo";
const DEFAULT_FROM_NAME = "Nursing Library";
const DEFAULT_MAX_AGE_HOURS = 24;
const IN_PROGRESS_STALE_MS = 60 * 1000;
const FIREBASE_JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const FIRESTORE_SCOPE = "https://www.googleapis.com/auth/datastore";

const ALLOWED_PUBLIC_ROLES = new Set([
  "STUDENT",
  "TEACHER",
  "Student",
  "Teacher/Educator"
]);

// Module-level caches (per Worker isolate)
let cachedJwks = null;
let cachedJwksExpiryMs = 0;
let cachedServiceToken = null;
let cachedServiceTokenExpiryMs = 0;

/**
 * Factory allowing dependency injection in unit tests while keeping default runtime zero-config.
 */
export function createRegistrationEmailHandler(deps = {}) {
  const fetchImpl = deps.fetchImpl || ((url, init) => fetch(url, init));
  const verifyIdTokenImpl = deps.verifyIdTokenImpl || ((token, projectId) => verifyFirebaseIdToken(token, projectId, fetchImpl));
  const getServiceAccessTokenImpl = deps.getServiceAccessTokenImpl || ((env) => getGoogleServiceAccountAccessToken(env, fetchImpl));
  const nowMsImpl = deps.nowMsImpl || (() => Date.now());

  return {
    async fetch(request, env = {}) {
      const url = new URL(request.url);
      const projectId = (env.FIREBASE_PROJECT_ID || DEFAULT_PROJECT_ID).trim();
      const recipientEmail = String(env.ADMIN_EMAIL_RECIPIENT || "").trim();

      // 1. Health check endpoint (GET / or /health)
      if (request.method === "GET") {
        if (url.pathname === "/" || url.pathname === "/health") {
          const emailConfigured = Boolean(env.EMAIL_API_KEY && env.EMAIL_FROM_ADDRESS);
          const firebaseConfigured = Boolean(env.FIREBASE_SERVICE_ACCOUNT_JSON);
          const recipientConfigured = Boolean(recipientEmail);
          return jsonResponse(200, {
            status: "healthy",
            service: "Nursing Library Registration Email Worker",
            project: projectId,
            recipientConfigured,
            emailProvider: (env.EMAIL_PROVIDER || DEFAULT_EMAIL_PROVIDER).toLowerCase(),
            configured: emailConfigured && firebaseConfigured && recipientConfigured,
            timestamp: new Date(nowMsImpl()).toISOString()
          });
        }
        return jsonResponse(404, { ok: false, error: "Not Found" });
      }

      // 2. Notification endpoint must be POST /notify-registration (or POST /)
      if (request.method !== "POST") {
        return jsonResponse(405, { ok: false, error: "Method Not Allowed" });
      }
      if (url.pathname !== "/" && url.pathname !== "/notify-registration") {
        return jsonResponse(404, { ok: false, error: "Not Found" });
      }

      // 3. Extract and cryptographically verify Firebase ID Token from Authorization header
      const authHeader = request.headers.get("authorization") || "";
      if (!authHeader.startsWith("Bearer ")) {
        return jsonResponse(401, {
          ok: false,
          status: "UNAUTHORIZED",
          error: "Missing Bearer Firebase ID token."
        });
      }
      const idToken = authHeader.slice("Bearer ".length).trim();
      if (!idToken) {
        return jsonResponse(401, {
          ok: false,
          status: "UNAUTHORIZED",
          error: "Empty Firebase ID token."
        });
      }

      let verifiedClaims;
      try {
        verifiedClaims = await verifyIdTokenImpl(idToken, projectId);
      } catch (err) {
        return jsonResponse(401, {
          ok: false,
          status: "UNAUTHORIZED",
          error: `Invalid Firebase ID token: ${sanitizeError(err?.message)}`
        });
      }

      const verifiedUid = String(verifiedClaims?.sub || "").trim();
      const verifiedEmail = String(verifiedClaims?.email || "").trim();
      if (!verifiedUid || !/^[A-Za-z0-9_-]{3,128}$/.test(verifiedUid)) {
        return jsonResponse(401, {
          ok: false,
          status: "UNAUTHORIZED",
          error: "Verified token missing valid UID."
        });
      }

      // Optional body check: if client sends { uid }, ensure it matches verified token UID
      try {
        const contentLength = request.headers.get("content-length");
        if (contentLength && parseInt(contentLength, 10) > 16384) {
          return jsonResponse(413, { ok: false, error: "Payload Too Large" });
        }
        const rawBody = await request.text();
        if (rawBody.length > 16384) {
          return jsonResponse(413, { ok: false, error: "Payload Too Large" });
        }
        if (rawBody.trim().length > 0) {
          const parsedBody = JSON.parse(rawBody);
          if (parsedBody && parsedBody.uid && String(parsedBody.uid).trim() !== verifiedUid) {
            return jsonResponse(403, {
              ok: false,
              status: "FORBIDDEN",
              error: "Request UID does not match authenticated Firebase UID."
            });
          }
        }
      } catch {
        return jsonResponse(400, { ok: false, error: "Invalid JSON payload." });
      }

      // 4. Verify required server secrets and configuration are set
      if (!recipientEmail) {
        return jsonResponse(503, {
          ok: false,
          status: "UNCONFIGURED",
          retryable: true,
          error: "ADMIN_EMAIL_RECIPIENT is not configured."
        });
      }
      if (!env.FIREBASE_SERVICE_ACCOUNT_JSON) {
        return jsonResponse(503, {
          ok: false,
          status: "UNCONFIGURED",
          retryable: true,
          error: "FIREBASE_SERVICE_ACCOUNT_JSON secret is not configured."
        });
      }

      // 5. Mint Google OAuth2 access token for Cloud Firestore REST API
      let serviceAccessToken;
      try {
        serviceAccessToken = await getServiceAccessTokenImpl(env);
      } catch (err) {
        return jsonResponse(503, {
          ok: false,
          status: "AUTH_ERROR",
          retryable: true,
          error: `Unable to authenticate with Firestore: ${sanitizeError(err?.message)}`
        });
      }

      const firestoreBase = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents`;

      // 6. Read authoritative user profile directly from Firestore /users/{uid}
      const userDocRes = await fetchImpl(`${firestoreBase}/users/${encodeURIComponent(verifiedUid)}`, {
        method: "GET",
        headers: {
          "Authorization": `Bearer ${serviceAccessToken}`
        }
      });

      if (userDocRes.status === 404) {
        return jsonResponse(404, {
          ok: false,
          status: "PROFILE_NOT_FOUND",
          retryable: false,
          error: "Firestore user profile does not exist yet."
        });
      }
      if (!userDocRes.ok) {
        return jsonResponse(503, {
          ok: false,
          status: "FIRESTORE_ERROR",
          retryable: true,
          error: `Firestore profile lookup failed (HTTP ${userDocRes.status}).`
        });
      }

      const userDocJson = await userDocRes.json();
      const userProfile = extractUserProfile(userDocJson, verifiedUid, verifiedEmail);

      // Verify profile is active and is a public STUDENT or TEACHER registration
      if (!userProfile.isActive) {
        return jsonResponse(403, {
          ok: false,
          status: "INACTIVE_ACCOUNT",
          retryable: false,
          error: "Account is not active."
        });
      }

      if (!ALLOWED_PUBLIC_ROLES.has(userProfile.rawRole)) {
        return jsonResponse(403, {
          ok: false,
          status: "ROLE_NOT_ELIGIBLE",
          retryable: false,
          error: "Registration email notifications only apply to new Student and Teacher accounts."
        });
      }

      // Ensure verified token email matches Firestore email (if token carries an email)
      if (verifiedEmail && userProfile.email && verifiedEmail.toLowerCase() !== userProfile.email.toLowerCase()) {
        return jsonResponse(403, {
          ok: false,
          status: "EMAIL_MISMATCH",
          retryable: false,
          error: "Authenticated token email does not match Firestore profile email."
        });
      }

      // 7. Deterministic deduplication & safe retry lock on /admin_notifications/reg_{uid}
      const notificationId = `reg_${verifiedUid}`;
      const notifDocUrl = `${firestoreBase}/admin_notifications/${encodeURIComponent(notificationId)}`;
      const nowMs = nowMsImpl();
      const nowIso = new Date(nowMs).toISOString();
      const maxAgeHours = parseFloat(env.MAX_REGISTRATION_AGE_HOURS || String(DEFAULT_MAX_AGE_HOURS));
      const maxAgeMs = (Number.isFinite(maxAgeHours) && maxAgeHours > 0 ? maxAgeHours : DEFAULT_MAX_AGE_HOURS) * 3600 * 1000;

      const emailPayload = buildNotificationContent(userProfile, recipientEmail, nowIso);
      let attemptCount = 1;

      const initialDoc = buildNotificationFirestoreDoc({
        notificationId,
        uid: verifiedUid,
        recipient: recipientEmail,
        subject: emailPayload.subject,
        userProfile,
        body: emailPayload.textBody,
        status: "IN_PROGRESS",
        deliveryStatus: "Sending email to " + recipientEmail,
        attemptCount: 1,
        nowMs,
        nowIso,
        lastError: "",
        providerMessageId: ""
      });

      // Attempt atomic create (documentId=reg_{uid}) -> guarantees single owner on concurrent calls
      const createRes = await fetchImpl(
        `${firestoreBase}/admin_notifications?documentId=${encodeURIComponent(notificationId)}`,
        {
          method: "POST",
          headers: {
            "Authorization": `Bearer ${serviceAccessToken}`,
            "Content-Type": "application/json"
          },
          body: JSON.stringify(initialDoc)
        }
      );

      if (createRes.status === 409) {
        // Notification record already exists for this UID -> inspect state for dedup vs safe retry
        const existingRes = await fetchImpl(notifDocUrl, {
          method: "GET",
          headers: {
            "Authorization": `Bearer ${serviceAccessToken}`
          }
        });

        if (!existingRes.ok) {
          return jsonResponse(503, {
            ok: false,
            status: "DEDUP_LOOKUP_FAILED",
            retryable: true,
            error: `Failed to verify existing notification state (HTTP ${existingRes.status}).`
          });
        }

        const existingDoc = await existingRes.json();
        const existingStatus = getStringField(existingDoc, "status") || "UNKNOWN";
        const existingUpdatedAtMs = getIntField(existingDoc, "updatedAtMillis") || 0;
        const existingAttempts = getIntField(existingDoc, "attemptCount") || 1;
        const existingMsgId = getStringField(existingDoc, "providerMessageId") || null;

        // Already delivered -> strictly NEVER send a duplicate email!
        if (existingStatus === "DELIVERED") {
          return jsonResponse(200, {
            ok: true,
            status: "ALREADY_DELIVERED",
            deduplicated: true,
            notificationId,
            providerMessageId: existingMsgId
          });
        }

        // Another request is actively sending right now -> deduplicate cleanly
        if (existingStatus === "IN_PROGRESS" && (nowMs - existingUpdatedAtMs) < IN_PROGRESS_STALE_MS) {
          return jsonResponse(202, {
            ok: true,
            status: "IN_PROGRESS",
            deduplicated: true,
            notificationId
          });
        }

        // Previous attempt FAILED (or stale IN_PROGRESS) -> acquire optimistic retry lock using updateTime precondition
        attemptCount = existingAttempts + 1;
        const updateTime = existingDoc.updateTime;
        const retryLockDoc = buildNotificationFirestoreDoc({
          notificationId,
          uid: verifiedUid,
          recipient: recipientEmail,
          subject: emailPayload.subject,
          userProfile,
          body: emailPayload.textBody,
          status: "IN_PROGRESS",
          deliveryStatus: `Retrying email delivery (attempt ${attemptCount})`,
          attemptCount,
          nowMs,
          nowIso,
          lastError: "",
          providerMessageId: ""
        });

        const patchLockUrl = updateTime
          ? `${notifDocUrl}?currentDocument.updateTime=${encodeURIComponent(updateTime)}`
          : notifDocUrl;

        const lockRes = await fetchImpl(patchLockUrl, {
          method: "PATCH",
          headers: {
            "Authorization": `Bearer ${serviceAccessToken}`,
            "Content-Type": "application/json"
          },
          body: JSON.stringify(retryLockDoc)
        });

        if (lockRes.status === 409 || lockRes.status === 412) {
          // Concurrent retry beat us to the lock
          return jsonResponse(202, {
            ok: true,
            status: "IN_PROGRESS",
            deduplicated: true,
            notificationId
          });
        }
        if (!lockRes.ok) {
          return jsonResponse(503, {
            ok: false,
            status: "RETRY_LOCK_FAILED",
            retryable: true,
            error: `Failed to acquire retry lock (HTTP ${lockRes.status}).`
          });
        }
      } else if (createRes.status !== 200 && createRes.status !== 201) {
        return jsonResponse(503, {
          ok: false,
          status: "FIRESTORE_WRITE_FAILED",
          retryable: true,
          error: `Failed to create notification lock (HTTP ${createRes.status}).`
        });
      } else {
        // Brand-new notification document created — verify account freshness to prevent old existing users
        // from triggering a fake "new registration" email long after registration (e.g., on manual replay).
        if (userProfile.registeredAtMillis > 0 && (nowMs - userProfile.registeredAtMillis) > maxAgeMs) {
          const skippedDoc = buildNotificationFirestoreDoc({
            notificationId,
            uid: verifiedUid,
            recipient: recipientEmail,
            subject: emailPayload.subject,
            userProfile,
            body: emailPayload.textBody,
            status: "SKIPPED_STALE",
            deliveryStatus: "Skipped (Existing Account)",
            attemptCount,
            nowMs,
            nowIso,
            lastError: "Account registration timestamp exceeds new-registration freshness window.",
            providerMessageId: ""
          });
          await fetchImpl(notifDocUrl, {
            method: "PATCH",
            headers: {
              "Authorization": `Bearer ${serviceAccessToken}`,
              "Content-Type": "application/json"
            },
            body: JSON.stringify(skippedDoc)
          });
          return jsonResponse(200, {
            ok: true,
            status: "SKIPPED_STALE",
            deduplicated: true,
            notificationId
          });
        }
      }

      // 8. Check email provider configuration before attempting delivery
      if (!env.EMAIL_API_KEY || !env.EMAIL_FROM_ADDRESS) {
        const unconfiguredErr = "Email provider secrets (EMAIL_API_KEY / EMAIL_FROM_ADDRESS) are not configured on Worker.";
        await writeFinalNotificationStatus({
          fetchImpl,
          notifDocUrl,
          serviceAccessToken,
          notificationId,
          uid: verifiedUid,
          recipient: recipientEmail,
          subject: emailPayload.subject,
          userProfile,
          body: emailPayload.textBody,
          status: "FAILED",
          deliveryStatus: "Not Configured (Worker Email Secrets Missing)",
          attemptCount,
          nowMs: nowMsImpl(),
          nowIso: new Date(nowMsImpl()).toISOString(),
          lastError: unconfiguredErr,
          providerMessageId: ""
        });
        return jsonResponse(503, {
          ok: false,
          status: "UNCONFIGURED",
          retryable: true,
          notificationId,
          error: unconfiguredErr
        });
      }

      // 9. Deliver transactional email via configured free-tier HTTPS provider (Brevo or Resend)
      try {
        const provider = (env.EMAIL_PROVIDER || DEFAULT_EMAIL_PROVIDER).trim().toLowerCase();
        const sendResult = await sendEmailViaProvider({
          fetchImpl,
          provider,
          apiKey: env.EMAIL_API_KEY,
          fromAddress: env.EMAIL_FROM_ADDRESS,
          fromName: env.EMAIL_FROM_NAME || DEFAULT_FROM_NAME,
          toAddress: recipientEmail,
          subject: emailPayload.subject,
          textBody: emailPayload.textBody,
          htmlBody: emailPayload.htmlBody
        });

        const deliveredMs = nowMsImpl();
        const deliveredIso = new Date(deliveredMs).toISOString();

        await writeFinalNotificationStatus({
          fetchImpl,
          notifDocUrl,
          serviceAccessToken,
          notificationId,
          uid: verifiedUid,
          recipient: recipientEmail,
          subject: emailPayload.subject,
          userProfile,
          body: emailPayload.textBody,
          status: "DELIVERED",
          deliveryStatus: `Delivered to ${recipientEmail}`,
          attemptCount,
          nowMs: deliveredMs,
          nowIso: deliveredIso,
          lastError: "",
          providerMessageId: sendResult.messageId || ""
        });

        return jsonResponse(200, {
          ok: true,
          status: "DELIVERED",
          deduplicated: false,
          notificationId,
          provider,
          providerMessageId: sendResult.messageId || null,
          attemptCount
        });
      } catch (sendErr) {
        const failedMs = nowMsImpl();
        const failedIso = new Date(failedMs).toISOString();
        const safeErr = sanitizeError(sendErr?.message);

        await writeFinalNotificationStatus({
          fetchImpl,
          notifDocUrl,
          serviceAccessToken,
          notificationId,
          uid: verifiedUid,
          recipient: recipientEmail,
          subject: emailPayload.subject,
          userProfile,
          body: emailPayload.textBody,
          status: "FAILED",
          deliveryStatus: "Delivery Failed (Retryable)",
          attemptCount,
          nowMs: failedMs,
          nowIso: failedIso,
          lastError: safeErr,
          providerMessageId: ""
        });

        return jsonResponse(502, {
          ok: false,
          status: "FAILED",
          retryable: true,
          notificationId,
          attemptCount,
          error: safeErr
        });
      }
    }
  };
}

export default createRegistrationEmailHandler();

// -----------------------------------------------------------------------------
// EMAIL DELIVERY PROVIDERS (FREE TIER HTTPS APIS — NO SMTP SOCKETS NEEDED)
// -----------------------------------------------------------------------------

async function sendEmailViaProvider({
  fetchImpl,
  provider,
  apiKey,
  fromAddress,
  fromName,
  toAddress,
  subject,
  textBody,
  htmlBody
}) {
  if (provider === "resend") {
    const res = await fetchImpl("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        "Authorization": `Bearer ${apiKey}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({
        from: `${fromName} <${fromAddress}>`,
        to: [toAddress],
        subject,
        text: textBody,
        html: htmlBody
      })
    });

    if (!res.ok) {
      const errText = await res.text();
      throw new Error(`Resend API error (HTTP ${res.status}): ${errText.slice(0, 200)}`);
    }
    const data = await res.json();
    return { messageId: data?.id || "" };
  }

  // Default: Brevo (formerly Sendinblue) — 300 free emails/day, supports single verified Gmail sender
  if (provider === "brevo") {
    const res = await fetchImpl("https://api.brevo.com/v3/smtp/email", {
      method: "POST",
      headers: {
        "api-key": apiKey,
        "Content-Type": "application/json",
        "Accept": "application/json"
      },
      body: JSON.stringify({
        sender: { name: fromName, email: fromAddress },
        to: [{ email: toAddress, name: "Nursing Library Administrator" }],
        subject,
        textContent: textBody,
        htmlContent: htmlBody
      })
    });

    if (!res.ok) {
      const errText = await res.text();
      throw new Error(`Brevo API error (HTTP ${res.status}): ${errText.slice(0, 200)}`);
    }
    const data = await res.json();
    return { messageId: data?.messageId || "" };
  }

  throw new Error(`Unsupported EMAIL_PROVIDER: ${provider}`);
}

// -----------------------------------------------------------------------------
// NOTIFICATION PAYLOAD FORMATTING (NEVER INCLUDES PASSWORDS OR TOKENS)
// -----------------------------------------------------------------------------

export function buildNotificationContent(profile, recipientEmail, fallbackIso) {
  const roleLabel = normalizeRoleLabel(profile.rawRole);
  const semesterLabel = formatSemesterLabel(profile.semesterOrYear);
  const institutionLabel = profile.institution || "Not provided";
  const courseLabel = profile.course || "Not specified";
  const regDate = profile.registrationDateTime || fallbackIso;

  const subject = `New User Registration - Nursing Library (${roleLabel})`;

  const textBody = [
    "A new user has registered on the Nursing Library platform.",
    "",
    `Full Name: ${profile.fullName}`,
    `Registered Email: ${profile.email}`,
    `Role: ${roleLabel}`,
    `Course: ${courseLabel}`,
    `Semester / Year: ${semesterLabel}`,
    `Institution: ${institutionLabel}`,
    `Registration Date & Time: ${regDate}`,
    "",
    `Notification Recipient: ${recipientEmail}`,
    "Project: Nursing Library (nursing-library-79f9f)"
  ].join("\n");

  const htmlBody = `
    <div style="font-family: Arial, Helvetica, sans-serif; max-width: 600px; margin: 0 auto; border: 1px solid #d6e4e5; border-radius: 10px; overflow: hidden;">
      <div style="background-color: #0b4f6c; color: #ffffff; padding: 18px 24px;">
        <h2 style="margin: 0; font-size: 18px;">Nursing Library — New User Registration</h2>
      </div>
      <div style="padding: 20px 24px; color: #1b263b; line-height: 1.5;">
        <p style="margin-top: 0;">A new <strong>${escapeHtml(roleLabel)}</strong> account has completed registration and been saved to Cloud Firestore.</p>
        <table style="width: 100%; border-collapse: collapse; margin: 16px 0;">
          <tr><td style="padding: 8px; border-bottom: 1px solid #eef2f5; font-weight: bold; width: 40%;">Full Name</td><td style="padding: 8px; border-bottom: 1px solid #eef2f5;">${escapeHtml(profile.fullName)}</td></tr>
          <tr><td style="padding: 8px; border-bottom: 1px solid #eef2f5; font-weight: bold;">Registered Email</td><td style="padding: 8px; border-bottom: 1px solid #eef2f5;">${escapeHtml(profile.email)}</td></tr>
          <tr><td style="padding: 8px; border-bottom: 1px solid #eef2f5; font-weight: bold;">Role</td><td style="padding: 8px; border-bottom: 1px solid #eef2f5;">${escapeHtml(roleLabel)}</td></tr>
          <tr><td style="padding: 8px; border-bottom: 1px solid #eef2f5; font-weight: bold;">Course</td><td style="padding: 8px; border-bottom: 1px solid #eef2f5;">${escapeHtml(courseLabel)}</td></tr>
          <tr><td style="padding: 8px; border-bottom: 1px solid #eef2f5; font-weight: bold;">Semester / Year</td><td style="padding: 8px; border-bottom: 1px solid #eef2f5;">${escapeHtml(semesterLabel)}</td></tr>
          <tr><td style="padding: 8px; border-bottom: 1px solid #eef2f5; font-weight: bold;">Institution</td><td style="padding: 8px; border-bottom: 1px solid #eef2f5;">${escapeHtml(institutionLabel)}</td></tr>
          <tr><td style="padding: 8px; border-bottom: 1px solid #eef2f5; font-weight: bold;">Registration Date &amp; Time</td><td style="padding: 8px; border-bottom: 1px solid #eef2f5;">${escapeHtml(regDate)}</td></tr>
        </table>
        <p style="font-size: 12px; color: #5c6b73; margin-bottom: 0;">
          Sent automatically by Nursing Library Notification Service to ${escapeHtml(recipientEmail)}.
          No passwords or authentication tokens are included in this message.
        </p>
      </div>
    </div>
  `.trim();

  return { subject, textBody, htmlBody };
}

function normalizeRoleLabel(rawRole) {
  if (rawRole === "TEACHER" || rawRole === "Teacher/Educator") return "Teacher/Educator";
  return "Student";
}

function formatSemesterLabel(semesterOrYear) {
  const num = Number(semesterOrYear);
  if (Number.isInteger(num) && num >= 1 && num <= 8) {
    return `Semester ${num}`;
  }
  return "Not specified";
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

// -----------------------------------------------------------------------------
// FIRESTORE DOCUMENT HELPERS
// -----------------------------------------------------------------------------

function extractUserProfile(docJson, verifiedUid, fallbackEmail) {
  return {
    uid: verifiedUid,
    fullName: getStringField(docJson, "fullName") || "New Nursing User",
    email: getStringField(docJson, "email") || fallbackEmail || "",
    rawRole: getStringField(docJson, "role") || "",
    course: getStringField(docJson, "course") || "",
    semesterOrYear: getIntField(docJson, "semesterOrYear") || 1,
    institution: getStringField(docJson, "institution") || "",
    registrationDateTime: getStringField(docJson, "registrationDateTime") || getStringField(docJson, "joinedDate") || "",
    registeredAtMillis: getIntField(docJson, "registeredAtMillis") || 0,
    isActive: getBoolField(docJson, "isActive", true)
  };
}

function buildNotificationFirestoreDoc({
  notificationId,
  uid,
  recipient,
  subject,
  userProfile,
  body,
  status,
  deliveryStatus,
  attemptCount,
  nowMs,
  nowIso,
  lastError,
  providerMessageId
}) {
  return {
    fields: {
      id: { stringValue: notificationId },
      uid: { stringValue: uid },
      recipient: { stringValue: recipient },
      subject: { stringValue: subject },
      userName: { stringValue: userProfile.fullName },
      userEmail: { stringValue: userProfile.email },
      userRole: { stringValue: normalizeRoleLabel(userProfile.rawRole) },
      course: { stringValue: userProfile.course || "" },
      semesterOrYear: { integerValue: String(userProfile.semesterOrYear || 1) },
      institution: { stringValue: userProfile.institution || "" },
      registrationDate: { stringValue: userProfile.registrationDateTime || nowIso },
      timestampMillis: { integerValue: String(nowMs) },
      updatedAtMillis: { integerValue: String(nowMs) },
      status: { stringValue: status },
      deliveryStatus: { stringValue: deliveryStatus },
      attemptCount: { integerValue: String(attemptCount) },
      lastError: { stringValue: lastError || "" },
      providerMessageId: { stringValue: providerMessageId || "" },
      body: { stringValue: body }
    }
  };
}

async function writeFinalNotificationStatus(params) {
  const doc = buildNotificationFirestoreDoc(params);
  try {
    await params.fetchImpl(params.notifDocUrl, {
      method: "PATCH",
      headers: {
        "Authorization": `Bearer ${params.serviceAccessToken}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify(doc)
    });
  } catch (err) {
    console.error("[Firestore] Failed persisting final notification status:", sanitizeError(err?.message));
  }
}

function getStringField(doc, name) {
  return doc?.fields?.[name]?.stringValue ?? "";
}

function getIntField(doc, name) {
  const val = doc?.fields?.[name]?.integerValue ?? doc?.fields?.[name]?.doubleValue;
  if (val === undefined || val === null) return 0;
  const parsed = Number(val);
  return Number.isFinite(parsed) ? parsed : 0;
}

function getBoolField(doc, name, defaultVal) {
  const v = doc?.fields?.[name]?.booleanValue;
  return typeof v === "boolean" ? v : defaultVal;
}

// -----------------------------------------------------------------------------
// FIREBASE ID TOKEN CRYPTOGRAPHIC VERIFICATION (RS256 AGAINST GOOGLE JWKS)
// -----------------------------------------------------------------------------

export async function verifyFirebaseIdToken(idToken, projectId, fetchImpl = fetch) {
  const parts = idToken.split(".");
  if (parts.length !== 3) {
    throw new Error("Malformed JWT format.");
  }

  const [headerB64, payloadB64, sigB64] = parts;
  const header = JSON.parse(decodeBase64UrlToString(headerB64));
  const payload = JSON.parse(decodeBase64UrlToString(payloadB64));

  if (header.alg !== "RS256" || !header.kid) {
    throw new Error("Unsupported JWT algorithm or missing kid.");
  }

  const nowSec = Math.floor(Date.now() / 1000);
  const expectedIssuer = `https://securetoken.google.com/${projectId}`;

  if (payload.aud !== projectId) {
    throw new Error("Token audience mismatch.");
  }
  if (payload.iss !== expectedIssuer) {
    throw new Error("Token issuer mismatch.");
  }
  if (typeof payload.exp !== "number" || payload.exp <= nowSec) {
    throw new Error("Token has expired.");
  }
  if (typeof payload.iat !== "number" || payload.iat > nowSec + 300) {
    throw new Error("Token issued-at timestamp is invalid.");
  }
  if (!payload.sub || typeof payload.sub !== "string") {
    throw new Error("Token missing subject UID.");
  }

  const jwks = await getFirebaseJwks(fetchImpl);
  const matchingKey = jwks.find((k) => k.kid === header.kid);
  if (!matchingKey) {
    throw new Error("No matching Firebase public signing key found.");
  }

  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    matchingKey,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"]
  );

  const signedBytes = new TextEncoder().encode(`${headerB64}.${payloadB64}`);
  const signatureBytes = decodeBase64UrlToBytes(sigB64);

  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    signatureBytes,
    signedBytes
  );
  if (!valid) {
    throw new Error("JWT cryptographic signature verification failed.");
  }

  return payload;
}

async function getFirebaseJwks(fetchImpl) {
  const nowMs = Date.now();
  if (cachedJwks && cachedJwksExpiryMs > nowMs) {
    return cachedJwks;
  }

  const res = await fetchImpl(FIREBASE_JWKS_URL, { method: "GET" });
  if (!res.ok) {
    throw new Error(`Failed fetching Firebase JWKs (HTTP ${res.status}).`);
  }

  const data = await res.json();
  if (!Array.isArray(data?.keys) || data.keys.length === 0) {
    throw new Error("Firebase JWKs response contained no keys.");
  }

  const cacheControl = res.headers.get("cache-control") || "";
  const maxAgeMatch = cacheControl.match(/max-age=(\d+)/i);
  const ttlSec = maxAgeMatch ? Math.min(parseInt(maxAgeMatch[1], 10), 21600) : 3600;

  cachedJwks = data.keys;
  cachedJwksExpiryMs = nowMs + ttlSec * 1000;
  return cachedJwks;
}

// -----------------------------------------------------------------------------
// GOOGLE SERVICE ACCOUNT OAUTH2 TOKEN MINTING (WEB CRYPTO RS256, ZERO DEPS)
// -----------------------------------------------------------------------------

async function getGoogleServiceAccountAccessToken(env, fetchImpl) {
  const nowMs = Date.now();
  if (cachedServiceToken && cachedServiceTokenExpiryMs > nowMs + 120_000) {
    return cachedServiceToken;
  }

  let sa;
  try {
    sa = typeof env.FIREBASE_SERVICE_ACCOUNT_JSON === "string"
      ? JSON.parse(env.FIREBASE_SERVICE_ACCOUNT_JSON)
      : env.FIREBASE_SERVICE_ACCOUNT_JSON;
  } catch {
    throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON.");
  }

  if (!sa?.client_email || !sa?.private_key) {
    throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON missing client_email or private_key.");
  }

  const iat = Math.floor(nowMs / 1000);
  const exp = iat + 3600;

  const headerB64 = encodeBase64Url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claimB64 = encodeBase64Url(
    JSON.stringify({
      iss: sa.client_email,
      scope: FIRESTORE_SCOPE,
      aud: GOOGLE_OAUTH_TOKEN_URL,
      iat,
      exp
    })
  );

  const signingInput = `${headerB64}.${claimB64}`;
  const privateKey = await importPkcs8PrivateKey(sa.private_key);
  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    privateKey,
    new TextEncoder().encode(signingInput)
  );
  const assertion = `${signingInput}.${encodeBytesBase64Url(new Uint8Array(signature))}`;

  const tokenRes = await fetchImpl(GOOGLE_OAUTH_TOKEN_URL, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:jwt-bearer")}&assertion=${encodeURIComponent(assertion)}`
  });

  if (!tokenRes.ok) {
    const errText = await tokenRes.text();
    throw new Error(`OAuth token exchange failed (HTTP ${tokenRes.status}): ${errText.slice(0, 150)}`);
  }

  const tokenData = await tokenRes.json();
  if (!tokenData?.access_token) {
    throw new Error("OAuth token response missing access_token.");
  }

  cachedServiceToken = tokenData.access_token;
  cachedServiceTokenExpiryMs = nowMs + ((Number(tokenData.expires_in) || 3600) * 1000);
  return cachedServiceToken;
}

async function importPkcs8PrivateKey(pem) {
  const stripped = pem
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  const binary = atob(stripped);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return crypto.subtle.importKey(
    "pkcs8",
    bytes.buffer,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"]
  );
}

// -----------------------------------------------------------------------------
// BASE64URL & UTILITY HELPERS
// -----------------------------------------------------------------------------

function encodeBase64Url(str) {
  return encodeBytesBase64Url(new TextEncoder().encode(str));
}

function encodeBytesBase64Url(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function decodeBase64UrlToBytes(b64url) {
  const padded = b64url.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (b64url.length % 4)) % 4);
  const binary = atob(padded);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function decodeBase64UrlToString(b64url) {
  return new TextDecoder().decode(decodeBase64UrlToBytes(b64url));
}

function sanitizeError(msg) {
  return String(msg || "Unknown error")
    .replace(/Bearer\s+[A-Za-z0-9._-]+/gi, "Bearer [REDACTED]")
    .replace(/xkeysib-[A-Za-z0-9-]+/gi, "[REDACTED_KEY]")
    .replace(/re_[A-Za-z0-9_]+/gi, "[REDACTED_KEY]")
    .slice(0, 300);
}

function jsonResponse(status, body) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Cache-Control": "no-store"
    }
  });
}
