/**
 * Nursing Library - Push Notification Dispatch Worker (FCM HTTP v1 + Firestore REST)
 *
 * Compatible with Firebase Spark (Free) Plan — requires NO Firebase Blaze upgrade
 * and NO Firebase Cloud Functions billing. Runs on Cloudflare Workers Free Tier
 * within the strict 50-subrequest / 10 ms CPU per-invocation budget.
 *
 * Security & Reliability Guarantees:
 * 1. Cryptographically verifies caller's Firebase Auth ID Token (RS256 against Google JWKs)
 *    for project `nursing-library-79f9f`. Rejects unauthenticated/forged requests (HTTP 401).
 * 2. Reads authoritative caller profile from Cloud Firestore `/users/{uid}` using a Firebase
 *    Service Account OAuth2 token and requires active ADMIN role. Non-admins get HTTP 403.
 * 3. Reads authoritative campaign from `/notification_campaigns/{campaignId}` and enforces
 *    all audience, semester (1..8), teacher subscription, and per-user category preferences
 *    server-side.
 * 4. Pre-filters users by active status, normalized role, audienceType, and student semester
 *    BEFORE batch-fetching per-user notification preferences via Firestore `:batchGet`.
 * 5. Tracks outbound Firestore, Firebase Auth/OAuth, and FCM HTTP v1 subrequests against a
 *    safe per-invocation budget (< 50 Free Plan cap) using bounded concurrency and persists
 *    durable cursor checkpoints (`continuationPageToken`, `continuationLastUid`, `hasMoreRecipients`)
 *    plus cumulative counters on `/notification_campaigns/{campaignId}` when continuation is needed.
 * 6. Guarantees deterministic inbox delivery by writing `/users/{uid}/notifications/{campaignId}`
 *    via atomic `:commit` (`currentDocument: { exists: false }`) and tracks per-recipient /
 *    per-token push dispatch state (`pushDispatchStatus`, `sentTokenIds`) to prevent duplicate
 *    FCM sends across retries and continuation batches.
 * 7. Enforces 90-second `PROCESSING` stale recovery with optimistic locking
 *    (`currentDocument.updateTime`) and deduplicates active `< 90s` `PROCESSING` runs.
 * 8. Automatically deletes invalid/unregistered FCM device tokens (`UNREGISTERED` or
 *    token `INVALID_ARGUMENT`) via batched `:commit` and reports honest campaign statuses
 *    (never marks `ACCEPTED_BY_FCM` without actual FCM acceptance; distinguishes 0 recipients
 *    from 0 active tokens while remaining 100% compatible with Android models and firestore.rules).
 *
 * Zero external npm dependencies. Pure Web Standards (fetch, crypto.subtle).
 */

const DEFAULT_PROJECT_ID = "nursing-library-79f9f";
const WORKER_REVISION = "v3-phase4d";
const PROCESSING_STALE_MS = 90 * 1000;
const CLOUDFLARE_FREE_SUBREQUEST_LIMIT = 50;
const DEFAULT_SAFE_SUBREQUEST_LIMIT = 40;
const RESERVED_FINALIZATION_SUBREQUESTS = 4;
const FINALIZATION_PATCH_RESERVE = 2;
const DEFAULT_USER_PAGE_SIZE = 50;
const MAX_USER_PAGE_SIZE = 100;
const BATCH_GET_CHUNK_SIZE = 100;
const COMMIT_CHUNK_SIZE = 450;
const DEFAULT_DELETE_BATCH_SIZE = 200;
const MAX_DELETE_BATCH_SIZE = 400;
const MAX_FCM_CONCURRENCY = 2;

const FIREBASE_JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const GOOGLE_API_SCOPES = [
  "https://www.googleapis.com/auth/datastore",
  "https://www.googleapis.com/auth/firebase.messaging"
].join(" ");

const ADMIN_ROLES = new Set(["ADMIN", "Administrator"]);
const STUDENT_ROLES = new Set(["STUDENT", "Student"]);
const TEACHER_ROLES = new Set(["TEACHER", "Teacher/Educator"]);

const CATEGORY_CHANNELS = {
  NEW_BOOK: "nursing_books_v2",
  NEW_SYLLABUS: "nursing_syllabus_v2",
  NEW_RESEARCH_PAPER: "nursing_research_v2",
  NEW_PYQ_PAPER: "nursing_pyq_v2",
  ANNOUNCEMENT: "nursing_announcements"
};

const CATEGORY_TOGGLE_FIELD = {
  NEW_BOOK: "booksEnabled",
  NEW_SYLLABUS: "syllabusEnabled",
  NEW_RESEARCH_PAPER: "researchPapersEnabled",
  NEW_PYQ_PAPER: "previousYearPapersEnabled",
  ANNOUNCEMENT: "announcementsEnabled"
};

const RETRYABLE_CAMPAIGN_STATUSES = new Set([
  "QUEUED",
  "FAILED",
  "PARTIAL_FAILURE",
  "BACKEND_NOT_CONFIGURED"
]);

// Module-level caches (per Worker isolate)
let cachedJwks = null;
let cachedJwksExpiryMs = 0;
let cachedServiceToken = null;
let cachedServiceTokenExpiryMs = 0;

/**
 * Factory allowing clean dependency injection in Node.js unit tests.
 */
export function createPushNotificationHandler(deps = {}) {
  const rawFetchImpl = deps.fetchImpl || ((url, init) => fetch(url, init));
  const nowMsImpl = deps.nowMsImpl || (() => Date.now());
  const maxSubrequestsPerInvocation = clampInt(
    deps.maxSubrequestsPerInvocation ?? DEFAULT_SAFE_SUBREQUEST_LIMIT,
    10,
    CLOUDFLARE_FREE_SUBREQUEST_LIMIT - 2
  );
  const userPageSize = clampInt(
    deps.userPageSize ?? DEFAULT_USER_PAGE_SIZE,
    1,
    MAX_USER_PAGE_SIZE
  );
  const maxFcmConcurrency = clampInt(
    deps.maxFcmConcurrency ?? MAX_FCM_CONCURRENCY,
    1,
    4
  );
  const deleteBatchSize = clampInt(
    deps.deleteBatchSize ?? DEFAULT_DELETE_BATCH_SIZE,
    1,
    MAX_DELETE_BATCH_SIZE
  );

  return {
    async fetch(request, env = {}) {
      const url = new URL(request.url);
      const projectId = (env.FIREBASE_PROJECT_ID || DEFAULT_PROJECT_ID).trim();

      // 1. Health endpoint (GET / or /health)
      if (request.method === "GET") {
        if (url.pathname === "/" || url.pathname === "/health") {
          return jsonResponse(200, {
            status: "healthy",
            service: "Nursing Library Push Notification Worker",
            revision: WORKER_REVISION,
            project: projectId,
            database: "(default)",
            configured: Boolean(env.FIREBASE_SERVICE_ACCOUNT_JSON),
            subrequestBudget: maxSubrequestsPerInvocation,
            freePlanSubrequestCap: CLOUDFLARE_FREE_SUBREQUEST_LIMIT,
            timestamp: new Date(nowMsImpl()).toISOString()
          });
        }
        return jsonResponse(404, {
          ok: false,
          status: "NOT_FOUND",
          code: "ENDPOINT_NOT_FOUND",
          operation: "route_lookup",
          path: url.pathname,
          projectId,
          database: "(default)",
          error: "Endpoint not found."
        });
      }

      // 2. Dispatch / Delete endpoints must be POST /, POST /dispatch-campaign, or POST /delete-campaign
      if (request.method !== "POST") {
        return jsonResponse(405, { ok: false, error: "Method Not Allowed" });
      }
      const isDeleteRoute = url.pathname === "/delete-campaign";
      if (url.pathname !== "/" && url.pathname !== "/dispatch-campaign" && !isDeleteRoute) {
        return jsonResponse(404, {
          ok: false,
          status: "NOT_FOUND",
          code: "ENDPOINT_NOT_FOUND",
          operation: "route_lookup",
          path: url.pathname,
          projectId,
          database: "(default)",
          error: "Endpoint not found."
        });
      }

      // Per-invocation subrequest tracker covering JWKS, OAuth, Firestore, and FCM calls.
      const tracker = createSubrequestTracker(rawFetchImpl, maxSubrequestsPerInvocation);
      const verifyIdTokenImpl =
        deps.verifyIdTokenImpl ||
        ((token, projId) => verifyFirebaseIdToken(token, projId, tracker.fetch, nowMsImpl));
      const getServiceAccessTokenImpl =
        deps.getServiceAccessTokenImpl ||
        ((workerEnv) => getGoogleServiceAccountAccessToken(workerEnv, tracker.fetch, nowMsImpl));

      // 3. Extract and cryptographically verify Firebase Auth ID Token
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

      const callerUid = String(verifiedClaims?.sub || "").trim();
      if (!callerUid || !/^[A-Za-z0-9_-]{3,128}$/.test(callerUid)) {
        return jsonResponse(401, {
          ok: false,
          status: "UNAUTHORIZED",
          error: "Verified token missing valid UID."
        });
      }

      // 4. Parse & validate request body
      let campaignId = "";
      let isRetry = false;
      try {
        const rawBody = await request.text();
        if (rawBody.length > 16384) {
          return jsonResponse(413, { ok: false, error: "Payload Too Large" });
        }
        const parsed = JSON.parse(rawBody || "{}");
        campaignId = String(parsed?.campaignId || "").trim();
        isRetry = Boolean(parsed?.retry);
      } catch {
        return jsonResponse(400, { ok: false, error: "Invalid JSON payload." });
      }

      if (!/^[A-Za-z0-9_-]{3,128}$/.test(campaignId)) {
        return jsonResponse(400, {
          ok: false,
          error: "Invalid or missing campaignId."
        });
      }

      // 5. Ensure Firebase Service Account secret is configured
      if (!env.FIREBASE_SERVICE_ACCOUNT_JSON) {
        return jsonResponse(503, {
          ok: false,
          status: "BACKEND_NOT_CONFIGURED",
          error: "FIREBASE_SERVICE_ACCOUNT_JSON secret is not configured on Worker."
        });
      }

      // 6. Mint OAuth2 access token with Firestore + FCM scopes
      let serviceAccessToken;
      try {
        serviceAccessToken = await getServiceAccessTokenImpl(env);
      } catch (err) {
        return jsonResponse(503, {
          ok: false,
          status: "AUTH_ERROR",
          error: `Unable to authenticate with Firebase Admin APIs: ${sanitizeError(err?.message)}`
        });
      }

      const docRootPath = `projects/${projectId}/databases/(default)/documents`;
      const firestoreBase = `https://firestore.googleapis.com/v1/${docRootPath}`;
      const fcmSendUrl = `https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`;

      // 7. Verify caller is an active verified Administrator in /users/{callerUid}
      let callerRes;
      try {
        callerRes = await tracker.fetch(`${firestoreBase}/users/${encodeURIComponent(callerUid)}`, {
          method: "GET",
          headers: { Authorization: `Bearer ${serviceAccessToken}` }
        });
      } catch (err) {
        logDiagnostic("error", "caller_profile_fetch_error", {
          campaignId,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          error: sanitizeError(err?.message)
        }, nowMsImpl);
        return jsonResponse(503, {
          ok: false,
          retryable: true,
          status: "FIRESTORE_ERROR",
          error: `Network error verifying administrator profile: ${sanitizeError(err?.message)}`
        });
      }

      if (callerRes.status === 404) {
        return jsonResponse(403, {
          ok: false,
          status: "FORBIDDEN",
          error: "Caller profile not found."
        });
      }
      if (!callerRes.ok) {
        return jsonResponse(503, {
          ok: false,
          retryable: isRetryableHttpStatus(callerRes.status),
          status: "FIRESTORE_ERROR",
          error: `Failed to verify administrator profile (HTTP ${callerRes.status}).`
        });
      }

      const callerDoc = await callerRes.json();
      const callerRole = getStringField(callerDoc, "role");
      const callerIsActive = getBoolField(callerDoc, "isActive", false);
      if (!callerIsActive || !ADMIN_ROLES.has(callerRole)) {
        return jsonResponse(403, {
          ok: false,
          status: "FORBIDDEN",
          error: isDeleteRoute
            ? "Only active verified Administrators can delete push notification campaigns."
            : "Only active verified Administrators can dispatch push notification campaigns."
        });
      }

      if (isDeleteRoute) {
        return handleDeleteCampaignRequest({
          campaignId,
          projectId,
          docRootPath,
          firestoreBase,
          serviceAccessToken,
          env,
          tracker,
          deleteBatchSize,
          nowMsImpl
        });
      }

      // 8. Fetch authoritative campaign document from /notification_campaigns/{campaignId}
      const serviceAccountMatchesProject = getServiceAccountProjectMatch(env, projectId);
      const campaignDocumentPath = `notification_campaigns/${campaignId}`;
      const campaignFirestorePath = `${docRootPath}/${campaignDocumentPath}`;
      const campaignUrl = `${firestoreBase}/notification_campaigns/${encodeURIComponent(campaignId)}`;
      let campaignRes;
      try {
        campaignRes = await tracker.fetch(campaignUrl, {
          method: "GET",
          headers: { Authorization: `Bearer ${serviceAccessToken}` }
        });
      } catch (err) {
        logDiagnostic("error", "campaign_fetch_error", {
          campaignId,
          documentPath: campaignDocumentPath,
          projectId,
          database: "(default)",
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          error: sanitizeError(err?.message)
        }, nowMsImpl);
        return jsonResponse(503, {
          ok: false,
          retryable: true,
          status: "FIRESTORE_ERROR",
          campaignId,
          documentPath: campaignDocumentPath,
          projectId,
          database: "(default)",
          collection: "notification_campaigns",
          operation: "lookup_campaign",
          error: `Network error loading campaign: ${sanitizeError(err?.message)}`
        });
      }

      if (campaignRes.status === 404) {
        const fsErr = await readFirestoreErrorInfo(campaignRes);
        const msgLower = fsErr.errorMessage.toLowerCase();
        const isInfraNotFound = !msgLower.includes("/documents/") && (
          /the database .* does not exist/.test(msgLower) ||
          /project\s+['"`]?[a-z0-9-]+['"`]?\s+(was\s+)?not found/.test(msgLower)
        );
        const code = isInfraNotFound ? "FIRESTORE_RESOURCE_NOT_FOUND" : "CAMPAIGN_NOT_FOUND";
        logDiagnostic("warn", isInfraNotFound ? "campaign_firestore_resource_not_found" : "campaign_not_found", {
          campaignId,
          documentPath: campaignDocumentPath,
          firestorePath: campaignFirestorePath,
          projectId,
          database: "(default)",
          collection: "notification_campaigns",
          operation: "lookup_campaign",
          code,
          upstreamStatus: 404,
          firestoreErrorStatus: fsErr.errorStatus,
          serviceAccountMatchesProject,
          upstreamMessage: fsErr.errorMessage,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit
        }, nowMsImpl);
        return jsonResponse(404, {
          ok: false,
          status: "NOT_FOUND",
          code,
          campaignId,
          documentPath: campaignDocumentPath,
          firestorePath: campaignFirestorePath,
          projectId,
          database: "(default)",
          collection: "notification_campaigns",
          operation: "lookup_campaign",
          upstreamStatus: 404,
          firestoreErrorStatus: fsErr.errorStatus,
          serviceAccountMatchesProject,
          error: isInfraNotFound
            ? `Firestore database or project not found: ${fsErr.errorMessage}`
            : "Notification campaign not found."
        });
      }
      if (campaignRes.status === 403) {
        const fsErr = await readFirestoreErrorInfo(campaignRes);
        logDiagnostic("error", "campaign_fetch_permission_denied", {
          campaignId,
          documentPath: campaignDocumentPath,
          projectId,
          database: "(default)",
          collection: "notification_campaigns",
          operation: "lookup_campaign",
          upstreamStatus: 403,
          firestoreErrorStatus: fsErr.errorStatus,
          serviceAccountMatchesProject,
          upstreamMessage: fsErr.errorMessage,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit
        }, nowMsImpl);
        return jsonResponse(403, {
          ok: false,
          retryable: false,
          status: "FORBIDDEN",
          code: "FIRESTORE_PERMISSION_DENIED",
          campaignId,
          documentPath: campaignDocumentPath,
          firestorePath: campaignFirestorePath,
          projectId,
          database: "(default)",
          collection: "notification_campaigns",
          operation: "lookup_campaign",
          upstreamStatus: 403,
          firestoreErrorStatus: fsErr.errorStatus,
          serviceAccountMatchesProject,
          error: `Firestore denied access loading campaign (HTTP 403, ${fsErr.errorStatus}): ${fsErr.errorMessage}`
        });
      }
      if (!campaignRes.ok) {
        const fsErr = await readFirestoreErrorInfo(campaignRes);
        return jsonResponse(503, {
          ok: false,
          retryable: isRetryableHttpStatus(campaignRes.status),
          status: "FIRESTORE_ERROR",
          campaignId,
          documentPath: campaignDocumentPath,
          projectId,
          database: "(default)",
          collection: "notification_campaigns",
          operation: "lookup_campaign",
          upstreamStatus: campaignRes.status,
          firestoreErrorStatus: fsErr.errorStatus,
          error: `Failed loading campaign (HTTP ${campaignRes.status}).`
        });
      }

      const campaignDoc = await campaignRes.json();
      const campaign = parseCampaignDoc(campaignDoc, campaignId);
      const nowMs = nowMsImpl();
      const nowIso = new Date(nowMs).toISOString();

      // 9. Strict idempotency & stale lock guard
      if (campaign.status === "ACCEPTED_BY_FCM") {
        return jsonResponse(200, {
          ok: true,
          deduplicated: true,
          completed: true,
          hasMore: false,
          campaignId,
          status: "ACCEPTED_BY_FCM",
          deliveryOutcome: campaign.deliveryOutcome || "ACCEPTED_BY_FCM",
          targetUserCount: campaign.targetUserCount,
          inboxWrittenCount: campaign.inboxWrittenCount,
          fcmAcceptedCount: campaign.fcmAcceptedCount,
          fcmFailedCount: campaign.fcmFailedCount,
          invalidTokensCleanedCount: campaign.invalidTokensCleanedCount,
          attemptCount: campaign.attemptCount,
          batchCount: campaign.batchCount,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          message: "Campaign was already accepted by FCM; duplicate dispatch prevented."
        });
      }

      if (campaign.status === "PROCESSING" && (nowMs - campaign.updatedAtMs) < PROCESSING_STALE_MS) {
        return jsonResponse(202, {
          ok: true,
          deduplicated: true,
          completed: false,
          hasMore: campaign.hasMoreRecipients,
          campaignId,
          status: "PROCESSING",
          deliveryOutcome: campaign.deliveryOutcome || "PROCESSING",
          targetUserCount: campaign.targetUserCount,
          inboxWrittenCount: campaign.inboxWrittenCount,
          fcmAcceptedCount: campaign.fcmAcceptedCount,
          fcmFailedCount: campaign.fcmFailedCount,
          invalidTokensCleanedCount: campaign.invalidTokensCleanedCount,
          attemptCount: campaign.attemptCount,
          batchCount: campaign.batchCount,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          message: "Campaign is currently being processed."
        });
      }

      if (campaign.status === "DELETING") {
        return jsonResponse(409, {
          ok: false,
          status: "DELETING",
          code: "CAMPAIGN_DELETING",
          campaignId,
          error: "Campaign is being deleted and cannot be dispatched."
        });
      }

      const isStaleProcessingRecovery = campaign.status === "PROCESSING" && (nowMs - campaign.updatedAtMs) >= PROCESSING_STALE_MS;
      if (!RETRYABLE_CAMPAIGN_STATUSES.has(campaign.status) && !isStaleProcessingRecovery) {
        return jsonResponse(409, {
          ok: false,
          status: campaign.status,
          error: `Campaign in status ${campaign.status} cannot be dispatched.`
        });
      }

      // Acquire optimistic PROCESSING lock using updateTime precondition
      const nextAttemptCount = campaign.attemptCount + 1;
      const nextBatchCount = campaign.batchCount + 1;
      const lockFields = {
        fields: {
          status: { stringValue: "PROCESSING" },
          attemptCount: { integerValue: String(nextAttemptCount) },
          batchCount: { integerValue: String(nextBatchCount) },
          lastError: { stringValue: "" },
          updatedAt: { timestampValue: nowIso }
        }
      };
      const lockMask = [
        "status",
        "attemptCount",
        "batchCount",
        "lastError",
        "updatedAt"
      ].map((f) => `updateMask.fieldPaths=${f}`).join("&");
      const lockUrl = campaignDoc.updateTime
        ? `${campaignUrl}?${lockMask}&currentDocument.updateTime=${encodeURIComponent(campaignDoc.updateTime)}`
        : `${campaignUrl}?${lockMask}&currentDocument.exists=true`;

      let lockRes;
      try {
        lockRes = await tracker.fetch(lockUrl, {
          method: "PATCH",
          headers: {
            Authorization: `Bearer ${serviceAccessToken}`,
            "Content-Type": "application/json"
          },
          body: JSON.stringify(lockFields)
        });
      } catch (err) {
        logDiagnostic("error", "campaign_lock_network_error", {
          campaignId,
          previousStatus: campaign.status,
          attemptCount: campaign.attemptCount,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          error: sanitizeError(err?.message)
        }, nowMsImpl);
        return jsonResponse(503, {
          ok: false,
          retryable: true,
          status: "FIRESTORE_ERROR",
          error: `Network error locking campaign for processing: ${sanitizeError(err?.message)}`
        });
      }

      if (lockRes.status === 404) {
        return jsonResponse(404, {
          ok: false,
          status: "NOT_FOUND",
          code: "CAMPAIGN_NOT_FOUND",
          campaignId,
          projectId,
          database: "(default)",
          documentPath: campaignDocumentPath,
          error: "Notification campaign was deleted before dispatch could start."
        });
      }
      if (lockRes.status === 409 || lockRes.status === 412) {
        logDiagnostic("info", "campaign_lock_contention_deduplicated", {
          campaignId,
          httpStatus: lockRes.status,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit
        }, nowMsImpl);
        return jsonResponse(202, {
          ok: true,
          deduplicated: true,
          completed: false,
          hasMore: campaign.hasMoreRecipients,
          campaignId,
          status: "PROCESSING",
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          message: "Concurrent dispatch already acquired the lock."
        });
      }
      if (!lockRes.ok) {
        logDiagnostic("error", "campaign_lock_failed", {
          campaignId,
          httpStatus: lockRes.status,
          previousStatus: campaign.status,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit
        }, nowMsImpl);
        return jsonResponse(503, {
          ok: false,
          retryable: isRetryableHttpStatus(lockRes.status),
          status: "FIRESTORE_ERROR",
          error: `Failed to lock campaign for processing (HTTP ${lockRes.status}).`
        });
      }

      logDiagnostic(
        "info",
        isStaleProcessingRecovery ? "campaign_stale_recovery_started" : "campaign_lock_acquired",
        {
          campaignId,
          category: campaign.category,
          previousStatus: campaign.status,
          isRetry,
          isStaleProcessingRecovery,
          isResumingContinuation: Boolean(campaign.hasMoreRecipients),
          attemptCount: nextAttemptCount,
          batchCount: nextBatchCount,
          staleAgeMs: campaign.status === "PROCESSING" ? Math.max(0, nowMs - campaign.updatedAtMs) : 0,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit
        },
        nowMsImpl
      );

      // 10. Bounded, subrequest-safe pagination & batch fan-out
      const isResumingContinuation = Boolean(campaign.hasMoreRecipients);
      let currentPageToken = isResumingContinuation ? campaign.continuationPageToken : "";
      let resumeAfterUid = isResumingContinuation ? campaign.continuationLastUid : "";
      let lastSafeCursorUid = resumeAfterUid;

      let targetUserCount = campaign.targetUserCount;
      let inboxWrittenCount = campaign.inboxWrittenCount;
      let fcmAcceptedCount = campaign.fcmAcceptedCount;
      let fcmFailedCount = isResumingContinuation ? campaign.fcmFailedCount : 0;
      let fcmPermanentFailedCount = isResumingContinuation ? campaign.fcmPermanentFailedCount : 0;
      let fcmTransientFailedCount = isResumingContinuation ? campaign.fcmTransientFailedCount : 0;
      let invalidTokensCleanedCount = campaign.invalidTokensCleanedCount;

      let passEligibleCount = 0;
      let passInboxPresentCount = 0;
      let passObservedAcceptedTokens = 0;
      let tokenLookupFailedCount = 0;
      let inboxWriteFailedCount = 0;
      let inboxUpdateFailedCount = 0;
      let inboxWriteError = "";
      let firstError = "";
      let pausedDueToBudget = false;
      let resumePageToken = "";
      let resumeLastUid = "";

      const recipientUidSet = new Set();
      const inboxWrittenUidSet = new Set();
      const fcmTargetUidSet = new Set();

      const seenRawTokens = new Set();
      const pendingInboxUpdates = [];
      const pendingTokenDeletes = [];
      const channelId = CATEGORY_CHANNELS[campaign.category] || CATEGORY_CHANNELS.ANNOUNCEMENT;
      const canSpendKeepingFinalPatch = (needed = 1) => tracker.canSpend(needed + FINALIZATION_PATCH_RESERVE);

      const persistFinalOrErrorResponse = async ({
        targetStatus,
        deliveryOutcome,
        fcmDeliveryStatus = "PENDING",
        inboxPersistenceStatus = "NONE",
        hasMoreRecipients,
        continuationPageToken,
        continuationLastUid,
        lastErrorValue,
        responseOk,
        completed,
        nextCursor,
        summaryMessage,
        errorField,
        phase
      }) => {
        const recipientDiagnostics = await buildRecipientUidDiagnostics({
          recipientUidSet,
          inboxWrittenUidSet,
          fcmTargetUidSet
        });
        const completedIso = new Date(nowMsImpl()).toISOString();
        const patchResult = await updateCampaignState({
          fetchImpl: tracker.fetch,
          canSpendRetry: () => tracker.canSpend(1),
          campaignId,
          campaignUrl,
          serviceAccessToken,
          status: targetStatus,
          deliveryOutcome,
          fcmDeliveryStatus,
          inboxPersistenceStatus,
          targetUserCount,
          inboxWrittenCount,
          inboxWriteFailedCount,
          inboxUpdateFailedCount,
          fcmAcceptedCount,
          fcmFailedCount,
          fcmPermanentFailedCount,
          fcmTransientFailedCount,
          invalidTokensCleanedCount,
          attemptCount: nextAttemptCount,
          batchCount: nextBatchCount,
          hasMoreRecipients,
          continuationPageToken,
          continuationLastUid,
          recipientUidHashes: recipientDiagnostics.recipientUidHashes,
          inboxWrittenUidHashes: recipientDiagnostics.inboxWrittenUidHashes,
          fcmTargetUidHashes: recipientDiagnostics.fcmTargetUidHashes,
          recipientDiagTruncated: recipientDiagnostics.recipientDiagTruncated,
          uidSetsAligned: recipientDiagnostics.uidSetsAligned,
          lastError: lastErrorValue,
          nowIso: completedIso,
          nowMsImpl,
          subrequestsUsedProvider: () => tracker.used,
          subrequestBudget: tracker.limit
        });

        if (!patchResult.ok) {
          if (patchResult.deleted) {
            return jsonResponse(409, {
              ok: false,
              completed: false,
              hasMore: false,
              deleted: true,
              retryable: false,
              campaignId,
              status: "NOT_FOUND",
              code: "CAMPAIGN_NOT_FOUND",
              subrequestsUsed: tracker.used,
              subrequestBudget: tracker.limit,
              error: patchResult.error || "Campaign was deleted during dispatch; status was not recreated."
            });
          }
          const failureHttpStatus = patchResult.retryable ? 503 : 502;
          logDiagnostic("error", "campaign_finalization_failed", {
            campaignId,
            phase,
            attemptedStatus: targetStatus,
            deliveryOutcome,
            fcmDeliveryStatus,
            inboxPersistenceStatus,
            firestoreHttpStatus: patchResult.httpStatus,
            responseHttpStatus: failureHttpStatus,
            retryable: patchResult.retryable,
            patchAttempts: patchResult.attempts,
            attemptCount: nextAttemptCount,
            batchCount: nextBatchCount,
            targetUserCount,
            inboxWrittenCount,
            inboxWriteFailedCount,
            inboxUpdateFailedCount,
            fcmAcceptedCount,
            fcmFailedCount,
            uidSetsAligned: recipientDiagnostics.uidSetsAligned,
            subrequestsUsed: tracker.used,
            subrequestBudget: tracker.limit,
            error: patchResult.error
          }, nowMsImpl);

          return jsonResponse(failureHttpStatus, {
            ok: false,
            completed: false,
            hasMore: Boolean(hasMoreRecipients),
            finalizationFailed: true,
            retryable: patchResult.retryable,
            campaignId,
            status: "PROCESSING",
            attemptedStatus: targetStatus,
            deliveryOutcome: "FINALIZATION_FAILED",
            fcmDeliveryStatus,
            inboxPersistenceStatus,
            targetUserCount,
            inboxWrittenCount,
            inboxWriteFailedCount,
            inboxUpdateFailedCount,
            fcmAcceptedCount,
            fcmFailedCount,
            invalidTokensCleanedCount,
            attemptCount: nextAttemptCount,
            batchCount: nextBatchCount,
            uidSetsAligned: recipientDiagnostics.uidSetsAligned,
            subrequestsUsed: tracker.used,
            subrequestBudget: tracker.limit,
            error: patchResult.error
          });
        }

        logDiagnostic(
          phase === "error_recovery" ? "warn" : "info",
          phase === "error_recovery" ? "campaign_dispatch_error_persisted" : "campaign_finalized",
          {
            campaignId,
            phase,
            status: targetStatus,
            deliveryOutcome,
            fcmDeliveryStatus,
            inboxPersistenceStatus,
            hasMore: Boolean(hasMoreRecipients),
            attemptCount: nextAttemptCount,
            batchCount: nextBatchCount,
            targetUserCount,
            inboxWrittenCount,
            inboxWriteFailedCount,
            inboxUpdateFailedCount,
            fcmAcceptedCount,
            fcmFailedCount,
            invalidTokensCleanedCount,
            tokenLookupFailedCount,
            recipientUidHashCount: recipientDiagnostics.recipientUidHashes.length,
            inboxWrittenUidHashCount: recipientDiagnostics.inboxWrittenUidHashes.length,
            fcmTargetUidHashCount: recipientDiagnostics.fcmTargetUidHashes.length,
            uidSetsAligned: recipientDiagnostics.uidSetsAligned,
            hasActionUrl: Boolean(normalizeActionUrl(campaign.actionUrl)),
            subrequestsUsed: tracker.used,
            subrequestBudget: tracker.limit,
            ...(errorField ? { error: sanitizeError(errorField) } : {})
          },
          nowMsImpl
        );

        const body = {
          ok: responseOk,
          completed,
          hasMore: Boolean(hasMoreRecipients),
          campaignId,
          status: targetStatus,
          deliveryOutcome,
          fcmDeliveryStatus,
          inboxPersistenceStatus,
          targetUserCount,
          inboxWrittenCount,
          inboxWriteFailedCount,
          inboxUpdateFailedCount,
          fcmAcceptedCount,
          fcmFailedCount,
          fcmPermanentFailedCount,
          fcmTransientFailedCount,
          invalidTokensCleanedCount,
          attemptCount: nextAttemptCount,
          batchCount: nextBatchCount,
          recipientUidHashes: recipientDiagnostics.recipientUidHashes,
          inboxWrittenUidHashes: recipientDiagnostics.inboxWrittenUidHashes,
          fcmTargetUidHashes: recipientDiagnostics.fcmTargetUidHashes,
          recipientDiagTruncated: recipientDiagnostics.recipientDiagTruncated,
          uidSetsAligned: recipientDiagnostics.uidSetsAligned,
          lastError: lastErrorValue || "",
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit
        };
        if (nextCursor !== undefined) {
          body.nextCursor = nextCursor;
        }
        if (summaryMessage) {
          body.message = summaryMessage;
        }
        if (errorField) {
          body.error = errorField;
        }
        return jsonResponse(200, body);
      };

      try {
        while (true) {
          // Ensure enough budget remains to list a page + process settings/inbox + finalization.
          if (!tracker.canSpend(RESERVED_FINALIZATION_SUBREQUESTS + 4)) {
            pausedDueToBudget = true;
            resumePageToken = currentPageToken;
            resumeLastUid = lastSafeCursorUid;
            break;
          }

          const page = await listUsersPage({
            firestoreBase,
            serviceAccessToken,
            pageToken: currentPageToken,
            pageSize: userPageSize,
            fetchImpl: tracker.fetch
          });

          let pageCandidates = page.users;
          if (resumeAfterUid) {
            pageCandidates = sliceUsersAfterUid(pageCandidates, resumeAfterUid);
          }

          // Task 1: Filter strictly by isActive, normalized role, audienceType, and student semester BEFORE settings lookup
          const preEligibleUsers = pageCandidates.filter((user) =>
            isUserPreEligibleForCampaign(user, normalizeUserRole(user.rawRole), campaign)
          );

          if (preEligibleUsers.length > 0) {
            // Batch-fetch notification preferences via Firestore :batchGet (1 subrequest per 100 users)
            const settingsMap = await batchGetUserNotificationSettings({
              firestoreBase,
              docRootPath,
              uids: preEligibleUsers.map((u) => u.uid),
              serviceAccessToken,
              fetchImpl: tracker.fetch
            });

            const eligibleUsers = preEligibleUsers.filter((user) => {
              const normalizedRole = normalizeUserRole(user.rawRole);
              const settings = settingsMap.get(user.uid) || defaultNotificationSettings();
              return isUserEligibleForCampaign(user, normalizedRole, campaign, settings);
            });

            if (eligibleUsers.length > 0) {
              passEligibleCount += eligibleUsers.length;
              for (const user of eligibleUsers) {
                recipientUidSet.add(user.uid);
              }

              // Batch-check existing inbox docs & persisted push state via :batchGet (1 subrequest per 100 users)
              const inboxStateByUid = await batchGetExistingInboxDocs({
                firestoreBase,
                docRootPath,
                uids: eligibleUsers.map((u) => u.uid),
                campaignId: campaign.id,
                serviceAccessToken,
                fetchImpl: tracker.fetch
              });

              const missingInboxUids = [];
              for (const user of eligibleUsers) {
                if (!inboxStateByUid.get(user.uid)?.exists) {
                  missingInboxUids.push(user.uid);
                }
              }

              if (missingInboxUids.length > 0) {
                const createResult = await commitMissingInboxDocs({
                  firestoreBase,
                  docRootPath,
                  uids: missingInboxUids,
                  campaign,
                  nowIso,
                  serviceAccessToken,
                  fetchImpl: tracker.fetch,
                  inboxStateByUid,
                  canSpend: canSpendKeepingFinalPatch
                });
                inboxWrittenCount += createResult.createdCount;
                targetUserCount += createResult.createdCount;
                inboxWriteFailedCount += createResult.failedCount;
                if (createResult.firstError) {
                  if (!inboxWriteError) inboxWriteError = createResult.firstError;
                  if (!firstError) firstError = createResult.firstError;
                }
              }

              for (const user of eligibleUsers) {
                if (inboxStateByUid.get(user.uid)?.exists) {
                  passInboxPresentCount += 1;
                  inboxWrittenUidSet.add(user.uid);
                }
              }

              let lastCompletedUidOnPage = resumeAfterUid;
              for (const user of eligibleUsers) {
                const inboxState = inboxStateByUid.get(user.uid) || {
                  exists: false,
                  pushDispatchStatus: "PENDING",
                  sentTokenIds: []
                };

                // Honor previously completed per-recipient dispatch state
                if (inboxState.pushDispatchStatus === "ACCEPTED") {
                  passObservedAcceptedTokens += Math.max(1, (inboxState.sentTokenIds || []).length);
                  lastCompletedUidOnPage = user.uid;
                  lastSafeCursorUid = user.uid;
                  continue;
                }

                // During multi-batch continuation or partial retries where other users already accepted,
                // do not re-spend subrequests scanning NO_TOKENS users unless retrying a 0-accept campaign.
                const shouldSkipNoTokens =
                  inboxState.pushDispatchStatus === "NO_TOKENS" &&
                  (isResumingContinuation || campaign.fcmAcceptedCount > 0 || (!isRetry && campaign.attemptCount === 0));
                if (shouldSkipNoTokens) {
                  lastCompletedUidOnPage = user.uid;
                  lastSafeCursorUid = user.uid;
                  continue;
                }

                // Need budget for at least GET fcm_tokens + 1 FCM send + reserved finalization commits/PATCH
                if (!tracker.canSpend(RESERVED_FINALIZATION_SUBREQUESTS + 2)) {
                  pausedDueToBudget = true;
                  resumePageToken = currentPageToken;
                  resumeLastUid = lastCompletedUidOnPage;
                  lastSafeCursorUid = lastCompletedUidOnPage;
                  break;
                }

                const tokenFetch = await listActiveUserFcmTokens(
                  firestoreBase,
                  user.uid,
                  serviceAccessToken,
                  tracker.fetch
                );

                const sentSet = new Set(inboxState.sentTokenIds || []);

                if (!tokenFetch.ok) {
                  tokenLookupFailedCount += 1;
                  if (!firstError && tokenFetch.errorMessage) {
                    firstError = tokenFetch.errorMessage;
                  }
                  passObservedAcceptedTokens += sentSet.size;
                  // Keep inbox status retryable (never falsely classify as NO_TOKENS on Firestore error)
                  if (inboxState.exists && inboxState.pushDispatchStatus === "NO_TOKENS") {
                    pendingInboxUpdates.push({
                      uid: user.uid,
                      pushDispatchStatus: sentSet.size > 0 ? "PARTIAL" : "PENDING",
                      sentTokenIds: [...sentSet]
                    });
                  }
                  lastCompletedUidOnPage = user.uid;
                  lastSafeCursorUid = user.uid;
                  continue;
                }

                const tokenRecords = tokenFetch.tokens;
                for (const rec of tokenRecords) {
                  if (sentSet.has(rec.tokenId)) {
                    seenRawTokens.add(rec.token);
                  }
                }
                const remainingTokens = [];
                for (const rec of tokenRecords) {
                  if (sentSet.has(rec.tokenId)) continue;
                  if (seenRawTokens.has(rec.token)) continue;
                  seenRawTokens.add(rec.token);
                  remainingTokens.push(rec);
                }

                if (tokenRecords.length === 0) {
                  passObservedAcceptedTokens += sentSet.size;
                  if (inboxState.exists) {
                    const nextStatus = sentSet.size > 0 ? "ACCEPTED" : "NO_TOKENS";
                    if (inboxState.pushDispatchStatus !== nextStatus) {
                      pendingInboxUpdates.push({
                        uid: user.uid,
                        pushDispatchStatus: nextStatus,
                        sentTokenIds: [...sentSet]
                      });
                    }
                  }
                  lastCompletedUidOnPage = user.uid;
                  lastSafeCursorUid = user.uid;
                  continue;
                }

                if (remainingTokens.length === 0) {
                  passObservedAcceptedTokens += sentSet.size;
                  if (inboxState.exists && inboxState.pushDispatchStatus !== "ACCEPTED") {
                    pendingInboxUpdates.push({
                      uid: user.uid,
                      pushDispatchStatus: "ACCEPTED",
                      sentTokenIds: [...sentSet]
                    });
                  }
                  lastCompletedUidOnPage = user.uid;
                  lastSafeCursorUid = user.uid;
                  continue;
                }

                let userTransientFailCount = 0;
                let userInvalidDeletedCount = 0;
                let hitBudgetMidUser = false;

                for (let idx = 0; idx < remainingTokens.length; ) {
                  const availableForFcm = tracker.remaining() - RESERVED_FINALIZATION_SUBREQUESTS;
                  if (availableForFcm <= 0) {
                    hitBudgetMidUser = true;
                    break;
                  }

                  const chunkSize = Math.min(
                    maxFcmConcurrency,
                    availableForFcm,
                    remainingTokens.length - idx
                  );
                  const chunk = remainingTokens.slice(idx, idx + chunkSize);
                  idx += chunkSize;

                  const selectedUid = user.uid;
                  fcmTargetUidSet.add(selectedUid);

                  const chunkResults = await Promise.all(
                    chunk.map(async (tokenRec) => {
                      const fcmResult = await sendFcmV1Notification({
                        fcmSendUrl,
                        serviceAccessToken,
                        token: tokenRec.token,
                        uid: selectedUid,
                        campaign,
                        channelId,
                        fetchImpl: tracker.fetch
                      });
                      return { tokenRec, fcmResult };
                    })
                  );

                  for (const { tokenRec, fcmResult } of chunkResults) {
                    if (fcmResult.accepted) {
                      fcmAcceptedCount += 1;
                      sentSet.add(tokenRec.tokenId);
                    } else {
                      fcmFailedCount += 1;
                      if (!firstError && fcmResult.errorMessage) {
                        firstError = fcmResult.errorMessage;
                      }
                      if (fcmResult.shouldDeleteToken) {
                        fcmPermanentFailedCount += 1;
                        userInvalidDeletedCount += 1;
                        pendingTokenDeletes.push({ uid: user.uid, tokenId: tokenRec.tokenId });
                      } else if (fcmResult.permanent) {
                        fcmPermanentFailedCount += 1;
                        userTransientFailCount += 1;
                      } else {
                        fcmTransientFailedCount += 1;
                        userTransientFailCount += 1;
                      }
                    }
                  }
                }

                passObservedAcceptedTokens += sentSet.size;

                if (hitBudgetMidUser) {
                  if (inboxState.exists) {
                    pendingInboxUpdates.push({
                      uid: user.uid,
                      pushDispatchStatus: sentSet.size > 0 ? "PARTIAL" : "PENDING",
                      sentTokenIds: [...sentSet]
                    });
                  }
                  pausedDueToBudget = true;
                  resumePageToken = currentPageToken;
                  resumeLastUid = lastCompletedUidOnPage;
                  lastSafeCursorUid = lastCompletedUidOnPage;
                  break;
                }

                let nextUserStatus;
                if (userTransientFailCount === 0 && userInvalidDeletedCount === 0) {
                  nextUserStatus = "ACCEPTED";
                } else if (sentSet.size > 0) {
                  nextUserStatus = "PARTIAL";
                } else {
                  nextUserStatus = "FAILED";
                }

                if (inboxState.exists) {
                  pendingInboxUpdates.push({
                    uid: user.uid,
                    pushDispatchStatus: nextUserStatus,
                    sentTokenIds: [...sentSet]
                  });
                }

                lastCompletedUidOnPage = user.uid;
                lastSafeCursorUid = user.uid;

                // Flush accumulated token deletes / state writes periodically if queues grow large & budget allows
                if (
                  (pendingInboxUpdates.length >= 25 || pendingTokenDeletes.length >= 25) &&
                  tracker.canSpend(RESERVED_FINALIZATION_SUBREQUESTS + 2)
                ) {
                  const flushRes = await flushPostPushUpdates({
                    firestoreBase,
                    docRootPath,
                    campaignId: campaign.id,
                    pendingInboxUpdates,
                    pendingTokenDeletes,
                    nowIso: new Date(nowMsImpl()).toISOString(),
                    serviceAccessToken,
                    fetchImpl: tracker.fetch,
                    canSpend: canSpendKeepingFinalPatch,
                    nowMsImpl
                  });
                  invalidTokensCleanedCount += flushRes.tokensDeletedCount;
                  inboxUpdateFailedCount += flushRes.inboxUpdateFailedCount;
                  if (flushRes.firstError) {
                    if (flushRes.inboxUpdateFailedCount > 0 && !inboxWriteError) {
                      inboxWriteError = flushRes.firstError;
                    }
                    if (!firstError) firstError = flushRes.firstError;
                  }
                }
              }
            }
          }

          if (pausedDueToBudget) {
            break;
          }

          // Finished this entire page cleanly: advance page cursor and durably flush page updates
          resumeAfterUid = "";
          lastSafeCursorUid = "";
          if (pendingInboxUpdates.length > 0 || pendingTokenDeletes.length > 0) {
            const flushRes = await flushPostPushUpdates({
              firestoreBase,
              docRootPath,
              campaignId: campaign.id,
              pendingInboxUpdates,
              pendingTokenDeletes,
              nowIso: new Date(nowMsImpl()).toISOString(),
              serviceAccessToken,
              fetchImpl: tracker.fetch,
              canSpend: canSpendKeepingFinalPatch,
              nowMsImpl
            });
            invalidTokensCleanedCount += flushRes.tokensDeletedCount;
            inboxUpdateFailedCount += flushRes.inboxUpdateFailedCount;
            if (flushRes.firstError) {
              if (flushRes.inboxUpdateFailedCount > 0 && !inboxWriteError) {
                inboxWriteError = flushRes.firstError;
              }
              if (!firstError) firstError = flushRes.firstError;
            }
          }

          if (!page.nextPageToken) {
            break;
          }
          currentPageToken = page.nextPageToken;
        }

        // Flush any trailing inbox status updates & invalid token deletes after loop exit (always keeping final PATCH reserve)
        if (pendingInboxUpdates.length > 0 || pendingTokenDeletes.length > 0) {
          const flushRes = await flushPostPushUpdates({
            firestoreBase,
            docRootPath,
            campaignId: campaign.id,
            pendingInboxUpdates,
            pendingTokenDeletes,
            nowIso: new Date(nowMsImpl()).toISOString(),
            serviceAccessToken,
            fetchImpl: tracker.fetch,
            canSpend: canSpendKeepingFinalPatch,
            nowMsImpl
          });
          invalidTokensCleanedCount += flushRes.tokensDeletedCount;
          inboxUpdateFailedCount += flushRes.inboxUpdateFailedCount;
          if (flushRes.firstError) {
            if (flushRes.inboxUpdateFailedCount > 0 && !inboxWriteError) {
              inboxWriteError = flushRes.firstError;
            }
            if (!firstError) firstError = flushRes.firstError;
          }
        }

        // If a complete pass ran from page 1 to end, self-heal counts against observed eligible users & verified inbox docs
        if (!isResumingContinuation && !pausedDueToBudget) {
          targetUserCount = Math.max(targetUserCount, passEligibleCount);
          inboxWrittenCount = Math.max(inboxWrittenCount, passInboxPresentCount);
          fcmAcceptedCount = Math.max(fcmAcceptedCount, passObservedAcceptedTokens);
        }

        // Separate FCM delivery status from inbox persistence status
        const hasInboxFailure = inboxWriteFailedCount > 0 || inboxUpdateFailedCount > 0;
        const inboxPersistenceStatus = hasInboxFailure
          ? (inboxWrittenCount > 0 ? "PARTIAL" : "FAILED")
          : (inboxWrittenCount > 0 ? "CONFIRMED" : "NONE");

        let fcmDeliveryStatus;
        if (pausedDueToBudget) {
          fcmDeliveryStatus = "PENDING";
        } else if (targetUserCount === 0 && passEligibleCount === 0) {
          fcmDeliveryStatus = "NO_ELIGIBLE_RECIPIENTS";
        } else if (fcmAcceptedCount > 0 && fcmFailedCount === 0 && tokenLookupFailedCount === 0) {
          fcmDeliveryStatus = "ACCEPTED_BY_FCM";
        } else if (tokenLookupFailedCount > 0 && fcmAcceptedCount === 0 && fcmFailedCount === 0) {
          fcmDeliveryStatus = "TOKEN_LOOKUP_FAILED";
        } else if (fcmAcceptedCount === 0 && fcmFailedCount === 0) {
          fcmDeliveryStatus = "NO_ACTIVE_TOKENS";
        } else if (fcmAcceptedCount > 0) {
          fcmDeliveryStatus = "PARTIAL_FAILURE";
        } else {
          fcmDeliveryStatus = "FCM_ALL_FAILED";
        }

        // 11. Compute honest final status (NEVER claims physical device "DELIVERED",
        //     NEVER marks "ACCEPTED_BY_FCM" unless fcmAcceptedCount > 0 AND inbox persistence succeeded)
        let finalStatus;
        let deliveryOutcome;
        let summaryMessage;
        let nextCursor = null;

        if (pausedDueToBudget) {
          finalStatus = (fcmFailedCount > 0 || tokenLookupFailedCount > 0 || hasInboxFailure) ? "PARTIAL_FAILURE" : "QUEUED";
          deliveryOutcome = "BATCH_CONTINUATION_REQUIRED";
          nextCursor = {
            pageToken: resumePageToken,
            lastProcessedUid: resumeLastUid
          };
          summaryMessage =
            `Processed batch #${nextBatchCount} safely within Free Plan subrequest budget ` +
            `(${fcmAcceptedCount} FCM accepted, ${fcmFailedCount} failed, ${inboxWrittenCount} inbox saved` +
            `${hasInboxFailure ? `, ${inboxWriteFailedCount} write failed, ${inboxUpdateFailedCount} checkpoint failed` : ""}). ` +
            "More recipients remain; dispatch continuation to complete.";
        } else if (hasInboxFailure) {
          const failureOutcome = inboxWriteFailedCount > 0 ? "INBOX_WRITE_FAILED" : "INBOX_CHECKPOINT_FAILED";
          finalStatus = (fcmAcceptedCount > 0 || inboxWrittenCount > 0) ? "PARTIAL_FAILURE" : "FAILED";
          deliveryOutcome = failureOutcome;
          summaryMessage = inboxWriteError || firstError ||
            `Inbox persistence failed (confirmed=${inboxWrittenCount}, writeFailed=${inboxWriteFailedCount}, checkpointFailed=${inboxUpdateFailedCount}, fcmStatus=${fcmDeliveryStatus}).`;
        } else if (targetUserCount === 0) {
          finalStatus = "FAILED";
          deliveryOutcome = "NO_ELIGIBLE_RECIPIENTS";
          summaryMessage = "No eligible active recipients matched the selected targeting and notification preferences.";
        } else if (fcmAcceptedCount > 0 && fcmFailedCount === 0 && tokenLookupFailedCount === 0) {
          finalStatus = "ACCEPTED_BY_FCM";
          deliveryOutcome = "ACCEPTED_BY_FCM";
          summaryMessage = `Accepted by FCM for ${fcmAcceptedCount} device token(s) across ${targetUserCount} eligible recipient(s).`;
        } else if (tokenLookupFailedCount > 0 && fcmAcceptedCount === 0 && fcmFailedCount === 0) {
          finalStatus = inboxWrittenCount > 0 ? "PARTIAL_FAILURE" : "FAILED";
          deliveryOutcome = "TOKEN_LOOKUP_FAILED";
          summaryMessage = firstError || `Failed reading FCM device tokens for ${tokenLookupFailedCount} recipient(s); retry safely.`;
        } else if (fcmAcceptedCount === 0 && fcmFailedCount === 0) {
          finalStatus = inboxWrittenCount > 0 ? "PARTIAL_FAILURE" : "FAILED";
          deliveryOutcome = "NO_ACTIVE_TOKENS";
          summaryMessage =
            `Saved in-app notification for ${targetUserCount} recipient(s), ` +
            "but 0 active FCM device tokens were registered; no push notification accepted by FCM.";
        } else if (fcmAcceptedCount > 0 && (fcmFailedCount > 0 || tokenLookupFailedCount > 0)) {
          finalStatus = "PARTIAL_FAILURE";
          deliveryOutcome = "PARTIAL_FAILURE";
          summaryMessage =
            `FCM accepted ${fcmAcceptedCount} token(s), failed ${fcmFailedCount} token(s), ` +
            `cleaned ${invalidTokensCleanedCount} invalid token(s).`;
        } else {
          finalStatus = "FAILED";
          deliveryOutcome = "FCM_ALL_FAILED";
          summaryMessage = firstError || `FCM rejected all ${fcmFailedCount} device token(s).`;
        }

        return await persistFinalOrErrorResponse({
          targetStatus: finalStatus,
          deliveryOutcome,
          fcmDeliveryStatus,
          inboxPersistenceStatus,
          hasMoreRecipients: pausedDueToBudget,
          continuationPageToken: pausedDueToBudget ? resumePageToken : "",
          continuationLastUid: pausedDueToBudget ? resumeLastUid : "",
          lastErrorValue:
            finalStatus === "ACCEPTED_BY_FCM"
              ? ""
              : finalStatus === "QUEUED" && pausedDueToBudget
                ? (firstError ? sanitizeError(firstError) : "")
                : sanitizeError(inboxWriteError || firstError || summaryMessage),
          responseOk: pausedDueToBudget ? !hasInboxFailure : finalStatus !== "FAILED",
          completed: !pausedDueToBudget,
          nextCursor,
          summaryMessage,
          errorField: undefined,
          phase: pausedDueToBudget ? "batch_pause" : "normal_finalization"
        });
      } catch (err) {
        const safeErr = sanitizeError(err?.message);
        if (!firstError) firstError = safeErr;

        logDiagnostic("error", "campaign_dispatch_exception", {
          campaignId,
          attemptCount: nextAttemptCount,
          batchCount: nextBatchCount,
          targetUserCount,
          inboxWrittenCount,
          fcmAcceptedCount,
          fcmFailedCount,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          error: safeErr
        }, nowMsImpl);

        // Best-effort flush of any already completed work before persisting error status (always keep final PATCH reserve)
        if ((pendingInboxUpdates.length > 0 || pendingTokenDeletes.length > 0) && canSpendKeepingFinalPatch(1)) {
          try {
            const flushRes = await flushPostPushUpdates({
              firestoreBase,
              docRootPath,
              campaignId: campaign.id,
              pendingInboxUpdates,
              pendingTokenDeletes,
              nowIso: new Date(nowMsImpl()).toISOString(),
              serviceAccessToken,
              fetchImpl: tracker.fetch,
              canSpend: canSpendKeepingFinalPatch,
              nowMsImpl
            });
            invalidTokensCleanedCount += flushRes.tokensDeletedCount;
            inboxUpdateFailedCount += flushRes.inboxUpdateFailedCount;
          } catch (flushErr) {
            logDiagnostic("warn", "campaign_error_recovery_flush_failed", {
              campaignId,
              error: sanitizeError(flushErr?.message)
            }, nowMsImpl);
          }
        }

        const errorStatus = fcmAcceptedCount > 0 ? "PARTIAL_FAILURE" : "FAILED";
        const persistedCursorUid = resumeLastUid || lastSafeCursorUid || "";
        const hasMoreOnError = Boolean(currentPageToken || persistedCursorUid);
        const errorInboxPersistence = (inboxWriteFailedCount > 0 || inboxUpdateFailedCount > 0)
          ? (inboxWrittenCount > 0 ? "PARTIAL" : "FAILED")
          : (inboxWrittenCount > 0 ? "CONFIRMED" : "NONE");
        const errorFcmStatus = fcmAcceptedCount > 0 ? "PARTIAL_FAILURE" : "PENDING";

        return await persistFinalOrErrorResponse({
          targetStatus: errorStatus,
          deliveryOutcome: errorStatus,
          fcmDeliveryStatus: errorFcmStatus,
          inboxPersistenceStatus: errorInboxPersistence,
          hasMoreRecipients: hasMoreOnError,
          continuationPageToken: currentPageToken || "",
          continuationLastUid: persistedCursorUid,
          lastErrorValue: safeErr,
          responseOk: false,
          completed: false,
          nextCursor: undefined,
          summaryMessage: undefined,
          errorField: safeErr,
          phase: "error_recovery"
        });
      }
    }
  };
}

export default createPushNotificationHandler();

// -----------------------------------------------------------------------------
// SUBREQUEST BUDGET TRACKER (CLOUDFLARE FREE PLAN GUARD)
// -----------------------------------------------------------------------------

function createSubrequestTracker(rawFetchImpl, limit) {
  let used = 0;
  return {
    get used() {
      return used;
    },
    get limit() {
      return limit;
    },
    remaining() {
      return Math.max(0, limit - used);
    },
    canSpend(needed = 1) {
      return used + needed <= limit;
    },
    async fetch(url, init) {
      used += 1;
      return rawFetchImpl(url, init);
    }
  };
}

function clampInt(value, min, max) {
  const num = Number(value);
  if (!Number.isFinite(num)) return min;
  return Math.max(min, Math.min(max, Math.trunc(num)));
}

function sliceUsersAfterUid(users, resumeAfterUid) {
  if (!resumeAfterUid) return users;
  const idx = users.findIndex((u) => u.uid === resumeAfterUid);
  if (idx >= 0) {
    return users.slice(idx + 1);
  }
  return users.filter((u) => u.uid > resumeAfterUid);
}

// -----------------------------------------------------------------------------
// SERVER-SIDE TARGETING & PREFERENCE ENGINE (1:1 MIRROR OF ANDROID ENGINE)
// -----------------------------------------------------------------------------

export function isUserPreEligibleForCampaign(user, normalizedRole, campaign) {
  if (!user || !user.isActive) return false;
  if (normalizedRole !== "STUDENT" && normalizedRole !== "TEACHER") return false;

  const targetSemesters = new Set(
    (campaign.targetSemesters || []).map(Number).filter((s) => Number.isInteger(s) && s >= 1 && s <= 8)
  );
  const studentSemester = normalizeValidSemester(user.semesterOrYear);

  switch (campaign.audienceType) {
    case "ALL_STUDENTS_AND_TEACHERS":
      return true;
    case "STUDENTS_ONLY":
      return normalizedRole === "STUDENT";
    case "TEACHERS_ONLY":
      return normalizedRole === "TEACHER";
    case "SELECTED_SEMESTER_STUDENTS":
      if (targetSemesters.size === 0) return false;
      return normalizedRole === "STUDENT" && studentSemester !== null && targetSemesters.has(studentSemester);
    case "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS":
      if (targetSemesters.size === 0) return false;
      if (normalizedRole === "STUDENT") {
        return studentSemester !== null && targetSemesters.has(studentSemester);
      }
      // Teachers require settings.subscribedSemesters evaluation
      return normalizedRole === "TEACHER";
    default:
      return false;
  }
}

export function isUserEligibleForCampaign(user, normalizedRole, campaign, settings) {
  if (!isUserPreEligibleForCampaign(user, normalizedRole, campaign)) return false;
  if (!settings?.masterEnabled) return false;

  const toggleField = CATEGORY_TOGGLE_FIELD[campaign.category] || "announcementsEnabled";
  if (settings[toggleField] === false) return false;

  if (campaign.audienceType !== "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS" || normalizedRole !== "TEACHER") {
    return true;
  }

  const targetSemesters = new Set(
    (campaign.targetSemesters || []).map(Number).filter((s) => Number.isInteger(s) && s >= 1 && s <= 8)
  );
  const teacherSubscribed = new Set(
    (settings.subscribedSemesters || []).map(Number).filter((s) => Number.isInteger(s) && s >= 1 && s <= 8)
  );

  if (teacherSubscribed.size === 0) return true;
  for (const sem of teacherSubscribed) {
    if (targetSemesters.has(sem)) return true;
  }
  return false;
}

function normalizeUserRole(rawRole) {
  if (STUDENT_ROLES.has(rawRole)) return "STUDENT";
  if (TEACHER_ROLES.has(rawRole)) return "TEACHER";
  if (ADMIN_ROLES.has(rawRole)) return "ADMIN";
  return "";
}

function defaultNotificationSettings() {
  return {
    masterEnabled: true,
    booksEnabled: true,
    syllabusEnabled: true,
    researchPapersEnabled: true,
    previousYearPapersEnabled: true,
    announcementsEnabled: true,
    subscribedSemesters: []
  };
}

// -----------------------------------------------------------------------------
// FIRESTORE REST HELPERS (BATCHED READS & COMMITS)
// -----------------------------------------------------------------------------

async function listUsersPage({ firestoreBase, serviceAccessToken, pageToken, pageSize, fetchImpl }) {
  const params = [`pageSize=${pageSize}`];
  if (pageToken) {
    params.push(`pageToken=${encodeURIComponent(pageToken)}`);
  }
  const res = await fetchImpl(`${firestoreBase}/users?${params.join("&")}`, {
    method: "GET",
    headers: { Authorization: `Bearer ${serviceAccessToken}` }
  });
  if (!res.ok) {
    throw new Error(`Failed listing /users (HTTP ${res.status}).`);
  }
  const json = await res.json();
  const docs = Array.isArray(json?.documents) ? json.documents : [];
  const users = [];
  for (const doc of docs) {
    const uid = extractDocId(doc.name);
    if (!uid) continue;
    users.push({
      uid,
      rawRole: getStringField(doc, "role"),
      semesterOrYear: getValidSemesterField(doc, "semesterOrYear"),
      isActive: getBoolField(doc, "isActive", true)
    });
  }
  return {
    users,
    nextPageToken: json?.nextPageToken || ""
  };
}

async function batchGetDocumentsByPaths({ firestoreBase, docPaths, serviceAccessToken, fetchImpl }) {
  const foundByPath = new Map();
  for (let i = 0; i < docPaths.length; i += BATCH_GET_CHUNK_SIZE) {
    const chunk = docPaths.slice(i, i + BATCH_GET_CHUNK_SIZE);
    const res = await fetchImpl(`${firestoreBase}:batchGet`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${serviceAccessToken}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ documents: chunk })
    });
    if (!res.ok) {
      throw new Error(`Firestore batchGet failed (HTTP ${res.status}).`);
    }
    const entries = await res.json();
    if (Array.isArray(entries)) {
      for (const entry of entries) {
        if (entry?.found?.name) {
          foundByPath.set(entry.found.name, entry.found);
        }
      }
    }
  }
  return foundByPath;
}

async function batchGetUserNotificationSettings({
  firestoreBase,
  docRootPath,
  uids,
  serviceAccessToken,
  fetchImpl
}) {
  const settingsMap = new Map();
  if (uids.length === 0) return settingsMap;

  const pathsByUid = uids.map((uid) => ({
    uid,
    path: `${docRootPath}/users/${uid}/notification_settings/preferences`
  }));

  try {
    const foundByPath = await batchGetDocumentsByPaths({
      firestoreBase,
      docPaths: pathsByUid.map((p) => p.path),
      serviceAccessToken,
      fetchImpl
    });

    for (const { uid, path } of pathsByUid) {
      const doc = foundByPath.get(path);
      if (!doc) {
        settingsMap.set(uid, defaultNotificationSettings());
      } else {
        settingsMap.set(uid, {
          masterEnabled: getBoolField(doc, "masterEnabled", true),
          booksEnabled: getBoolField(doc, "booksEnabled", true),
          syllabusEnabled: getBoolField(doc, "syllabusEnabled", true),
          researchPapersEnabled: getBoolField(doc, "researchPapersEnabled", true),
          previousYearPapersEnabled: getBoolField(doc, "previousYearPapersEnabled", true),
          announcementsEnabled: getBoolField(doc, "announcementsEnabled", true),
          subscribedSemesters: getIntArrayField(doc, "subscribedSemesters")
        });
      }
    }
  } catch {
    for (const uid of uids) {
      settingsMap.set(uid, defaultNotificationSettings());
    }
  }

  return settingsMap;
}

async function batchGetExistingInboxDocs({
  firestoreBase,
  docRootPath,
  uids,
  campaignId,
  serviceAccessToken,
  fetchImpl
}) {
  const result = new Map();
  if (uids.length === 0) return result;

  const pathsByUid = uids.map((uid) => ({
    uid,
    path: `${docRootPath}/users/${uid}/notifications/${campaignId}`
  }));

  const foundByPath = await batchGetDocumentsByPaths({
    firestoreBase,
    docPaths: pathsByUid.map((p) => p.path),
    serviceAccessToken,
    fetchImpl
  });

  for (const { uid, path } of pathsByUid) {
    const doc = foundByPath.get(path);
    if (!doc) {
      result.set(uid, {
        exists: false,
        pushDispatchStatus: "PENDING",
        sentTokenIds: []
      });
    } else {
      result.set(uid, {
        exists: true,
        pushDispatchStatus: getStringField(doc, "pushDispatchStatus") || "PENDING",
        sentTokenIds: getStringArrayField(doc, "sentTokenIds")
      });
    }
  }
  return result;
}

function buildInboxFields(campaign, nowIso) {
  const fields = {
    id: { stringValue: campaign.id },
    campaignId: { stringValue: campaign.id },
    title: { stringValue: campaign.title },
    body: { stringValue: campaign.body },
    category: { stringValue: campaign.category },
    targetSemesters: {
      arrayValue: {
        values: (campaign.targetSemesters || []).map((s) => ({ integerValue: String(s) }))
      }
    },
    isRead: { booleanValue: false },
    createdAt: { timestampValue: nowIso },
    pushDispatchStatus: { stringValue: "PENDING" },
    sentTokenIds: { arrayValue: { values: [] } }
  };
  if (campaign.contentId) fields.contentId = { stringValue: campaign.contentId };
  if (campaign.contentTitle) fields.contentTitle = { stringValue: campaign.contentTitle };
  if (campaign.universityId) fields.universityId = { stringValue: campaign.universityId };
  const safeActionUrl = normalizeActionUrl(campaign.actionUrl);
  if (safeActionUrl) fields.actionUrl = { stringValue: safeActionUrl };
  return fields;
}

async function verifyCommitWriteResults(res, expectedCount, operationLabel) {
  let json;
  try {
    json = await res.json();
  } catch {
    return {
      confirmedIndices: [],
      failedIndices: Array.from({ length: expectedCount }, (_, idx) => idx),
      error: `${operationLabel} returned HTTP ${res.status} with invalid or empty JSON body.`
    };
  }

  const writeResults = json?.writeResults;
  if (!Array.isArray(writeResults)) {
    return {
      confirmedIndices: [],
      failedIndices: Array.from({ length: expectedCount }, (_, idx) => idx),
      error: `${operationLabel} returned HTTP ${res.status} without Firestore writeResults array.`
    };
  }

  const confirmedIndices = [];
  const failedIndices = [];
  for (let i = 0; i < expectedCount; i++) {
    const entry = writeResults[i];
    const hasUpdateTime = Boolean(
      entry &&
      typeof entry === "object" &&
      typeof entry.updateTime === "string" &&
      entry.updateTime.trim().length > 0
    );
    if (hasUpdateTime) {
      confirmedIndices.push(i);
    } else {
      failedIndices.push(i);
    }
  }

  const error = failedIndices.length > 0
    ? `${operationLabel} write verification failed (${confirmedIndices.length}/${expectedCount} confirmed with updateTime; HTTP ${res.status}).`
    : "";

  return { confirmedIndices, failedIndices, error };
}

async function commitMissingInboxDocs({
  firestoreBase,
  docRootPath,
  uids,
  campaign,
  nowIso,
  serviceAccessToken,
  fetchImpl,
  inboxStateByUid,
  canSpend = () => true
}) {
  let createdCount = 0;
  let failedCount = 0;
  let firstError = "";

  for (let i = 0; i < uids.length; i += COMMIT_CHUNK_SIZE) {
    const chunk = uids.slice(i, i + COMMIT_CHUNK_SIZE);
    if (!canSpend(1)) {
      failedCount += chunk.length;
      if (!firstError) {
        firstError = "Subrequest budget reserved for finalization before creating remaining inbox docs.";
      }
      break;
    }

    const writes = chunk.map((uid) => ({
      update: {
        name: `${docRootPath}/users/${uid}/notifications/${campaign.id}`,
        fields: buildInboxFields(campaign, nowIso)
      },
      currentDocument: { exists: false }
    }));

    let res;
    try {
      res = await fetchImpl(`${firestoreBase}:commit`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${serviceAccessToken}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ writes })
      });
    } catch (err) {
      failedCount += chunk.length;
      if (!firstError) {
        firstError = `Network error batch writing inbox notifications: ${sanitizeError(err?.message)}`;
      }
      continue;
    }

    if (res.ok) {
      const verification = await verifyCommitWriteResults(res, chunk.length, "Inbox batch create");
      createdCount += verification.confirmedIndices.length;
      failedCount += verification.failedIndices.length;
      for (const idx of verification.confirmedIndices) {
        inboxStateByUid.set(chunk[idx], {
          exists: true,
          pushDispatchStatus: "PENDING",
          sentTokenIds: []
        });
      }
      if (verification.error && !firstError) {
        firstError = verification.error;
      }
    } else if (res.status === 409 || res.status === 412) {
      if (!canSpend(2)) {
        failedCount += chunk.length;
        if (!firstError) {
          firstError = "Inbox precondition race deferred to protect campaign finalization budget.";
        }
        break;
      }
      // Rare race where one doc appeared between batchGet and commit: re-sync states & create remaining individually
      const refreshed = await batchGetExistingInboxDocs({
        firestoreBase,
        docRootPath,
        uids: chunk,
        campaignId: campaign.id,
        serviceAccessToken,
        fetchImpl
      });
      const stillMissing = [];
      for (const uid of chunk) {
        const state = refreshed.get(uid);
        inboxStateByUid.set(uid, state);
        if (!state?.exists) stillMissing.push(uid);
      }
      if (stillMissing.length > 0 && canSpend(1)) {
        const retryWrites = stillMissing.map((uid) => ({
          update: {
            name: `${docRootPath}/users/${uid}/notifications/${campaign.id}`,
            fields: buildInboxFields(campaign, nowIso)
          },
          currentDocument: { exists: false }
        }));
        try {
          const retryRes = await fetchImpl(`${firestoreBase}:commit`, {
            method: "POST",
            headers: {
              Authorization: `Bearer ${serviceAccessToken}`,
              "Content-Type": "application/json"
            },
            body: JSON.stringify({ writes: retryWrites })
          });
          if (retryRes.ok) {
            const verification = await verifyCommitWriteResults(
              retryRes,
              stillMissing.length,
              "Inbox batch create retry"
            );
            createdCount += verification.confirmedIndices.length;
            failedCount += verification.failedIndices.length;
            for (const idx of verification.confirmedIndices) {
              inboxStateByUid.set(stillMissing[idx], {
                exists: true,
                pushDispatchStatus: "PENDING",
                sentTokenIds: []
              });
            }
            if (verification.error && !firstError) {
              firstError = verification.error;
            }
          } else {
            failedCount += stillMissing.length;
            if (!firstError) {
              firstError = `Inbox batch create precondition race (HTTP ${retryRes.status}).`;
            }
          }
        } catch (err) {
          failedCount += stillMissing.length;
          if (!firstError) {
            firstError = `Network error retrying inbox batch create: ${sanitizeError(err?.message)}`;
          }
        }
      } else if (stillMissing.length > 0) {
        failedCount += stillMissing.length;
        if (!firstError) {
          firstError = "Subrequest budget exhausted before retrying missing inbox docs.";
        }
      }
    } else {
      failedCount += chunk.length;
      if (!firstError) {
        firstError = `Failed batch writing inbox notifications (HTTP ${res.status}).`;
      }
    }
  }

  return { createdCount, failedCount, firstError };
}

async function flushPostPushUpdates({
  firestoreBase,
  docRootPath,
  campaignId,
  pendingInboxUpdates,
  pendingTokenDeletes,
  nowIso,
  serviceAccessToken,
  fetchImpl,
  canSpend = () => true,
  nowMsImpl = Date.now
}) {
  let tokensDeletedCount = 0;
  let inboxFlushedCount = 0;
  let inboxUpdateFailedCount = 0;
  let firstError = "";

  // Deduplicate pending inbox updates by UID keeping latest status/tokens (always flush BEFORE token deletes)
  if (pendingInboxUpdates.length > 0) {
    const latestByUid = new Map();
    for (const item of pendingInboxUpdates) {
      latestByUid.set(item.uid, item);
    }
    const updates = [...latestByUid.values()];
    pendingInboxUpdates.length = 0;

    for (let i = 0; i < updates.length; i += COMMIT_CHUNK_SIZE) {
      const chunk = updates.slice(i, i + COMMIT_CHUNK_SIZE);
      if (!canSpend(1)) {
        const msg = "Skipped inbox checkpoint flush chunk to preserve final campaign status update budget.";
        inboxUpdateFailedCount += updates.length - i;
        if (!firstError) firstError = msg;
        logDiagnostic("warn", "campaign_flush_warning", {
          campaignId,
          flushType: "inbox_checkpoint",
          skippedCount: updates.length - i,
          error: msg
        }, nowMsImpl);
        break;
      }

      const writes = chunk.map((item) => ({
        update: {
          name: `${docRootPath}/users/${item.uid}/notifications/${campaignId}`,
          fields: {
            pushDispatchStatus: { stringValue: item.pushDispatchStatus },
            sentTokenIds: {
              arrayValue: {
                values: (item.sentTokenIds || []).map((tid) => ({ stringValue: tid }))
              }
            },
            lastPushAttemptAt: { timestampValue: nowIso }
          }
        },
        updateMask: {
          fieldPaths: ["pushDispatchStatus", "sentTokenIds", "lastPushAttemptAt"]
        },
        currentDocument: { exists: true }
      }));

      try {
        const res = await fetchImpl(`${firestoreBase}:commit`, {
          method: "POST",
          headers: {
            Authorization: `Bearer ${serviceAccessToken}`,
            "Content-Type": "application/json"
          },
          body: JSON.stringify({ writes })
        });
        if (res.ok) {
          const verification = await verifyCommitWriteResults(
            res,
            chunk.length,
            "Inbox post-push checkpoint"
          );
          inboxFlushedCount += verification.confirmedIndices.length;
          inboxUpdateFailedCount += verification.failedIndices.length;
          if (verification.error) {
            if (!firstError) firstError = verification.error;
            logDiagnostic("warn", "campaign_flush_warning", {
              campaignId,
              flushType: "inbox_checkpoint",
              httpStatus: res.status,
              chunkSize: chunk.length,
              confirmedCount: verification.confirmedIndices.length,
              failedCount: verification.failedIndices.length,
              error: verification.error
            }, nowMsImpl);
          }
        } else {
          const msg = `Failed persisting inbox push status checkpoint (HTTP ${res.status}).`;
          inboxUpdateFailedCount += chunk.length;
          if (!firstError) firstError = msg;
          logDiagnostic("warn", "campaign_flush_warning", {
            campaignId,
            flushType: "inbox_checkpoint",
            httpStatus: res.status,
            chunkSize: chunk.length,
            error: msg
          }, nowMsImpl);
        }
      } catch (err) {
        const msg = `Network error persisting inbox checkpoint: ${sanitizeError(err?.message)}`;
        inboxUpdateFailedCount += chunk.length;
        if (!firstError) firstError = msg;
        logDiagnostic("warn", "campaign_flush_warning", {
          campaignId,
          flushType: "inbox_checkpoint",
          chunkSize: chunk.length,
          error: msg
        }, nowMsImpl);
      }
    }
  }

  // Deduplicate token deletions (secondary priority; never starve final campaign PATCH)
  if (pendingTokenDeletes.length > 0) {
    const seenPaths = new Set();
    const uniqueDeletes = [];
    for (const item of pendingTokenDeletes) {
      const docPath = `${docRootPath}/users/${item.uid}/fcm_tokens/${item.tokenId}`;
      if (!seenPaths.has(docPath)) {
        seenPaths.add(docPath);
        uniqueDeletes.push(docPath);
      }
    }
    pendingTokenDeletes.length = 0;

    for (let i = 0; i < uniqueDeletes.length; i += COMMIT_CHUNK_SIZE) {
      const chunk = uniqueDeletes.slice(i, i + COMMIT_CHUNK_SIZE);
      if (!canSpend(1)) {
        const msg = "Deferred invalid FCM token cleanup to preserve final campaign status update budget.";
        logDiagnostic("warn", "campaign_flush_warning", {
          campaignId,
          flushType: "token_cleanup",
          deferredCount: uniqueDeletes.length - i,
          error: msg
        }, nowMsImpl);
        break;
      }

      const writes = chunk.map((docPath) => ({ delete: docPath }));
      try {
        const res = await fetchImpl(`${firestoreBase}:commit`, {
          method: "POST",
          headers: {
            Authorization: `Bearer ${serviceAccessToken}`,
            "Content-Type": "application/json"
          },
          body: JSON.stringify({ writes })
        });
        if (res.ok) {
          tokensDeletedCount += chunk.length;
        } else {
          const msg = `Failed cleaning invalid FCM tokens (HTTP ${res.status}).`;
          if (!firstError) firstError = msg;
          logDiagnostic("warn", "campaign_flush_warning", {
            campaignId,
            flushType: "token_cleanup",
            httpStatus: res.status,
            chunkSize: chunk.length,
            error: msg
          }, nowMsImpl);
        }
      } catch (err) {
        const msg = `Network error cleaning invalid FCM tokens: ${sanitizeError(err?.message)}`;
        if (!firstError) firstError = msg;
        logDiagnostic("warn", "campaign_flush_warning", {
          campaignId,
          flushType: "token_cleanup",
          chunkSize: chunk.length,
          error: msg
        }, nowMsImpl);
      }
    }
  }

  return { tokensDeletedCount, inboxFlushedCount, inboxUpdateFailedCount, firstError };
}

async function listActiveUserFcmTokens(firestoreBase, uid, serviceAccessToken, fetchImpl) {
  try {
    const res = await fetchImpl(
      `${firestoreBase}/users/${encodeURIComponent(uid)}/fcm_tokens?pageSize=50`,
      {
        method: "GET",
        headers: { Authorization: `Bearer ${serviceAccessToken}` }
      }
    );
    if (!res.ok) {
      return {
        ok: false,
        httpStatus: res.status,
        retryable: isRetryableHttpStatus(res.status),
        tokens: [],
        errorMessage: `Failed loading FCM device tokens (HTTP ${res.status}).`
      };
    }
    const json = await res.json();
    const docs = Array.isArray(json?.documents) ? json.documents : [];
    const tokens = docs
      .map((doc) => ({
        tokenId: extractDocId(doc.name),
        token: getStringField(doc, "token"),
        isActive: getBoolField(doc, "isActive", true)
      }))
      .filter((rec) => rec.tokenId && rec.isActive && rec.token.length >= 20);
    return {
      ok: true,
      httpStatus: res.status,
      retryable: false,
      tokens,
      errorMessage: ""
    };
  } catch (err) {
    return {
      ok: false,
      httpStatus: 0,
      retryable: true,
      tokens: [],
      errorMessage: `Network error loading FCM device tokens: ${sanitizeError(err?.message)}`
    };
  }
}

async function updateCampaignState({
  fetchImpl,
  canSpendRetry = () => false,
  campaignId = "",
  campaignUrl,
  serviceAccessToken,
  status,
  deliveryOutcome,
  fcmDeliveryStatus = "PENDING",
  inboxPersistenceStatus = "NONE",
  targetUserCount,
  inboxWrittenCount,
  inboxWriteFailedCount = 0,
  inboxUpdateFailedCount = 0,
  fcmAcceptedCount,
  fcmFailedCount,
  fcmPermanentFailedCount = 0,
  fcmTransientFailedCount = 0,
  invalidTokensCleanedCount,
  attemptCount,
  batchCount,
  hasMoreRecipients,
  continuationPageToken,
  continuationLastUid,
  recipientUidHashes = [],
  inboxWrittenUidHashes = [],
  fcmTargetUidHashes = [],
  recipientDiagTruncated = false,
  uidSetsAligned = true,
  lastError,
  nowIso,
  nowMsImpl = Date.now,
  subrequestsUsedProvider = null,
  subrequestBudget = DEFAULT_SAFE_SUBREQUEST_LIMIT
}) {
  const maskFields = [
    "status",
    "deliveryOutcome",
    "fcmDeliveryStatus",
    "inboxPersistenceStatus",
    "targetUserCount",
    "inboxWrittenCount",
    "inboxWriteFailedCount",
    "inboxUpdateFailedCount",
    "fcmAcceptedCount",
    "fcmFailedCount",
    "fcmPermanentFailedCount",
    "fcmTransientFailedCount",
    "invalidTokensCleanedCount",
    "attemptCount",
    "batchCount",
    "hasMoreRecipients",
    "continuationPageToken",
    "continuationLastUid",
    "recipientUidHashes",
    "inboxWrittenUidHashes",
    "fcmTargetUidHashes",
    "recipientDiagTruncated",
    "uidSetsAligned",
    "lastError",
    "updatedAt",
    "processedAt"
  ];
  const maskParams = maskFields.map((p) => `updateMask.fieldPaths=${p}`).join("&");

  const payload = {
    fields: {
      status: { stringValue: status },
      deliveryOutcome: { stringValue: deliveryOutcome || status },
      fcmDeliveryStatus: { stringValue: fcmDeliveryStatus },
      inboxPersistenceStatus: { stringValue: inboxPersistenceStatus },
      targetUserCount: { integerValue: String(targetUserCount) },
      inboxWrittenCount: { integerValue: String(inboxWrittenCount) },
      inboxWriteFailedCount: { integerValue: String(inboxWriteFailedCount) },
      inboxUpdateFailedCount: { integerValue: String(inboxUpdateFailedCount) },
      fcmAcceptedCount: { integerValue: String(fcmAcceptedCount) },
      fcmFailedCount: { integerValue: String(fcmFailedCount) },
      fcmPermanentFailedCount: { integerValue: String(fcmPermanentFailedCount) },
      fcmTransientFailedCount: { integerValue: String(fcmTransientFailedCount) },
      invalidTokensCleanedCount: { integerValue: String(invalidTokensCleanedCount) },
      attemptCount: { integerValue: String(attemptCount) },
      batchCount: { integerValue: String(batchCount) },
      hasMoreRecipients: { booleanValue: Boolean(hasMoreRecipients) },
      continuationPageToken: { stringValue: continuationPageToken || "" },
      continuationLastUid: { stringValue: continuationLastUid || "" },
      recipientUidHashes: { arrayValue: { values: recipientUidHashes.map((h) => ({ stringValue: h })) } },
      inboxWrittenUidHashes: { arrayValue: { values: inboxWrittenUidHashes.map((h) => ({ stringValue: h })) } },
      fcmTargetUidHashes: { arrayValue: { values: fcmTargetUidHashes.map((h) => ({ stringValue: h })) } },
      recipientDiagTruncated: { booleanValue: Boolean(recipientDiagTruncated) },
      uidSetsAligned: { booleanValue: Boolean(uidSetsAligned) },
      lastError: { stringValue: lastError || "" },
      updatedAt: { timestampValue: nowIso },
      processedAt: { timestampValue: nowIso }
    }
  };

  const requestUrl = `${campaignUrl}?${maskParams}&currentDocument.exists=true`;
  const requestBody = JSON.stringify(payload);
  let attempts = 0;
  let lastHttpStatus = 0;
  let lastRetryable = true;
  let lastErrMsg = "Failed persisting final campaign status.";

  while (attempts < 2) {
    attempts += 1;
    try {
      const res = await fetchImpl(requestUrl, {
        method: "PATCH",
        headers: {
          Authorization: `Bearer ${serviceAccessToken}`,
          "Content-Type": "application/json"
        },
        body: requestBody
      });

      if (res && res.ok) {
        return {
          ok: true,
          httpStatus: res.status,
          retryable: false,
          attempts,
          error: ""
        };
      }

      lastHttpStatus = res?.status || 0;
      const isMissingPrecondition = lastHttpStatus === 404 || lastHttpStatus === 412;
      lastRetryable = isMissingPrecondition ? false : (lastHttpStatus === 0 || isRetryableHttpStatus(lastHttpStatus));
      let bodySnippet = "";
      try {
        const rawText = (await res.text()).trim();
        if (rawText) {
          bodySnippet = sanitizeError(rawText);
        }
      } catch {
        // Ignore body read failures on error responses
      }
      lastErrMsg = sanitizeError(
        isMissingPrecondition
          ? `Campaign no longer exists during finalization (Firestore HTTP ${lastHttpStatus}); refusing to recreate.`
          : `Failed persisting final campaign status ${status} (Firestore HTTP ${lastHttpStatus || "UNKNOWN"})${bodySnippet ? `: ${bodySnippet}` : ""}`
      );
      if (isMissingPrecondition) {
        return {
          ok: false,
          deleted: true,
          httpStatus: lastHttpStatus,
          retryable: false,
          attempts,
          error: lastErrMsg
        };
      }
    } catch (err) {
      lastHttpStatus = 0;
      lastRetryable = true;
      lastErrMsg = sanitizeError(
        `Network/runtime error persisting final campaign status ${status}: ${err?.message || "Unknown error"}`
      );
    }

    if (attempts === 1 && lastRetryable && canSpendRetry()) {
      logDiagnostic("warn", "campaign_finalization_patch_retry", {
        campaignId,
        attemptedStatus: status,
        firestoreHttpStatus: lastHttpStatus,
        attemptCount,
        batchCount,
        subrequestsUsed: subrequestsUsedProvider ? subrequestsUsedProvider() : undefined,
        subrequestBudget,
        error: lastErrMsg
      }, nowMsImpl);
      continue;
    }

    break;
  }

  return {
    ok: false,
    deleted: false,
    httpStatus: lastHttpStatus,
    retryable: lastRetryable,
    attempts,
    error: lastErrMsg
  };
}

// -----------------------------------------------------------------------------
// FCM HTTP V1 DISPATCHER
// -----------------------------------------------------------------------------

async function sendFcmV1Notification({
  fcmSendUrl,
  serviceAccessToken,
  token,
  uid,
  campaign,
  channelId,
  fetchImpl
}) {
  const safeActionUrl = normalizeActionUrl(campaign.actionUrl);
  const fcmData = {
    campaignId: campaign.id,
    notificationId: campaign.id,
    category: campaign.category,
    contentId: campaign.contentId || "",
    contentTitle: campaign.contentTitle || campaign.title,
    universityId: campaign.universityId || "",
    targetUid: uid,
    title: campaign.title,
    body: campaign.body
  };
  if (safeActionUrl) {
    fcmData.actionUrl = safeActionUrl;
  }

  const messagePayload = {
    message: {
      token,
      notification: {
        title: campaign.title,
        body: campaign.body
      },
      android: {
        priority: "high",
        notification: {
          channel_id: channelId,
          tag: campaign.id
        }
      },
      data: fcmData
    }
  };

  try {
    const res = await fetchImpl(fcmSendUrl, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${serviceAccessToken}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify(messagePayload)
    });

    if (res.ok) {
      return { accepted: true, shouldDeleteToken: false, errorMessage: "" };
    }

    const rawErr = await res.text();
    let fcmErrorCode = "";
    let fcmStatus = "";
    let fcmMessage = rawErr.slice(0, 200);
    try {
      const parsed = JSON.parse(rawErr);
      fcmStatus = String(parsed?.error?.status || "");
      fcmMessage = String(parsed?.error?.message || fcmMessage);
      const details = Array.isArray(parsed?.error?.details) ? parsed.error.details : [];
      for (const detail of details) {
        if (detail?.errorCode) {
          fcmErrorCode = String(detail.errorCode);
          break;
        }
      }
    } catch {
      // keep raw text fallback
    }

    const isUnregistered =
      fcmErrorCode === "UNREGISTERED" ||
      res.status === 404 ||
      fcmStatus === "NOT_FOUND";
    const isInvalidToken =
      (fcmErrorCode === "INVALID_ARGUMENT" || fcmStatus === "INVALID_ARGUMENT") &&
      /registration token|not a valid FCM/i.test(fcmMessage);

    const isTransient =
      fcmErrorCode === "UNAVAILABLE" ||
      fcmErrorCode === "INTERNAL" ||
      fcmErrorCode === "QUOTA_EXCEEDED" ||
      fcmStatus === "UNAVAILABLE" ||
      fcmStatus === "INTERNAL" ||
      fcmStatus === "RESOURCE_EXHAUSTED" ||
      res.status === 408 ||
      res.status === 429 ||
      (res.status >= 500 && res.status <= 599);

    return {
      accepted: false,
      permanent: isUnregistered || isInvalidToken || !isTransient,
      shouldDeleteToken: isUnregistered || isInvalidToken,
      errorMessage: `FCM HTTP ${res.status} (${fcmErrorCode || fcmStatus || "ERROR"}): ${sanitizeError(fcmMessage)}`
    };
  } catch (err) {
    return {
      accepted: false,
      permanent: false,
      shouldDeleteToken: false,
      errorMessage: `FCM network error: ${sanitizeError(err?.message)}`
    };
  }
}

// -----------------------------------------------------------------------------
// FIRESTORE FIELD PARSERS
// -----------------------------------------------------------------------------

const MAX_ACTION_URL_LENGTH = 2000;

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

function parseCampaignDoc(doc, campaignId) {
  const updatedIso = doc?.fields?.updatedAt?.timestampValue || doc?.updateTime || "";
  const updatedIntRaw = doc?.fields?.updatedAt?.integerValue ?? doc?.fields?.updatedAt?.doubleValue;
  const parsedIsoMs = updatedIso ? Date.parse(updatedIso) : NaN;
  const parsedIntMs = updatedIntRaw !== undefined && updatedIntRaw !== null ? Number(updatedIntRaw) : NaN;
  const updatedAtMs = Number.isFinite(parsedIsoMs)
    ? parsedIsoMs
    : Number.isFinite(parsedIntMs)
      ? parsedIntMs
      : 0;

  return {
    id: getStringField(doc, "id") || campaignId,
    eventKey: getStringField(doc, "eventKey") || campaignId,
    title: getStringField(doc, "title") || "Nursing Library Notification",
    body: getStringField(doc, "body") || "",
    category: getStringField(doc, "category") || "ANNOUNCEMENT",
    targetMode: getStringField(doc, "targetMode") || "ALL_USERS",
    audienceType: getStringField(doc, "audienceType") || "ALL_STUDENTS_AND_TEACHERS",
    targetSemesters: getIntArrayField(doc, "targetSemesters"),
    contentId: getStringField(doc, "contentId") || "",
    contentTitle: getStringField(doc, "contentTitle") || "",
    universityId: getStringField(doc, "universityId") || "",
    actionUrl: normalizeActionUrl(getStringField(doc, "actionUrl")),
    status: getStringField(doc, "status") || "QUEUED",
    deliveryOutcome: getStringField(doc, "deliveryOutcome") || "",
    targetUserCount: getIntField(doc, "targetUserCount"),
    inboxWrittenCount: getIntField(doc, "inboxWrittenCount"),
    fcmAcceptedCount: getIntField(doc, "fcmAcceptedCount"),
    fcmFailedCount: getIntField(doc, "fcmFailedCount"),
    fcmPermanentFailedCount: getIntField(doc, "fcmPermanentFailedCount"),
    fcmTransientFailedCount: getIntField(doc, "fcmTransientFailedCount"),
    invalidTokensCleanedCount: getIntField(doc, "invalidTokensCleanedCount"),
    attemptCount: getIntField(doc, "attemptCount"),
    batchCount: getIntField(doc, "batchCount"),
    hasMoreRecipients: getBoolField(doc, "hasMoreRecipients", false),
    continuationPageToken: getStringField(doc, "continuationPageToken") || "",
    continuationLastUid: getStringField(doc, "continuationLastUid") || "",
    deleteDeletedCount: getIntField(doc, "deleteDeletedCount"),
    deleteLastError: getStringField(doc, "deleteLastError") || "",
    updatedAtMs
  };
}

function escapeRegExpLiteral(value) {
  return String(value).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function buildStrictInboxPathRegex(docRootPath, campaignId) {
  const rootPrefix = escapeRegExpLiteral(`${docRootPath}/users/`);
  const exactCampaignId = escapeRegExpLiteral(campaignId);
  return new RegExp(`^${rootPrefix}([A-Za-z0-9._-]{1,128})/notifications/${exactCampaignId}$`);
}

function isMissingIndexError(status, message) {
  if (status !== 400 && status !== 412) return false;
  const text = String(message || "").toLowerCase();
  return text.includes("index") || text.includes("collection_group") || text.includes("collection group");
}

async function checkpointDeletingCampaign({
  campaignUrl,
  serviceAccessToken,
  deletedInboxCount,
  deleteLastError,
  nowIso,
  tracker
}) {
  if (!tracker.canSpend(1)) return false;
  const mask = ["status", "deleteDeletedCount", "deleteLastError", "updatedAt"]
    .map((f) => `updateMask.fieldPaths=${f}`)
    .join("&");
  try {
    const res = await tracker.fetch(`${campaignUrl}?${mask}&currentDocument.exists=true`, {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${serviceAccessToken}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({
        fields: {
          status: { stringValue: "DELETING" },
          deleteDeletedCount: { integerValue: String(deletedInboxCount) },
          deleteLastError: { stringValue: sanitizeError(deleteLastError || "") },
          updatedAt: { timestampValue: nowIso }
        }
      })
    });
    return Boolean(res && res.ok);
  } catch {
    return false;
  }
}

async function handleDeleteCampaignRequest({
  campaignId,
  projectId,
  docRootPath,
  firestoreBase,
  serviceAccessToken,
  env,
  tracker,
  deleteBatchSize,
  nowMsImpl
}) {
  const serviceAccountMatchesProject = getServiceAccountProjectMatch(env, projectId);
  const campaignDocumentPath = `notification_campaigns/${campaignId}`;
  const campaignFirestorePath = `${docRootPath}/${campaignDocumentPath}`;
  const campaignUrl = `${firestoreBase}/notification_campaigns/${encodeURIComponent(campaignId)}`;

  // 1. Fetch authoritative campaign document
  let campaignRes;
  try {
    campaignRes = await tracker.fetch(campaignUrl, {
      method: "GET",
      headers: { Authorization: `Bearer ${serviceAccessToken}` }
    });
  } catch (err) {
    return jsonResponse(503, {
      ok: false,
      retryable: true,
      status: "FIRESTORE_ERROR",
      campaignId,
      projectId,
      database: "(default)",
      operation: "delete_lookup_campaign",
      error: `Network error loading campaign before delete: ${sanitizeError(err?.message)}`
    });
  }

  if (campaignRes.status === 404) {
    return jsonResponse(200, {
      ok: true,
      deleted: true,
      alreadyDeleted: true,
      completed: true,
      hasMore: false,
      campaignId,
      status: "DELETED",
      deletedInboxCount: 0,
      batchesExecuted: 0,
      subrequestsUsed: tracker.used,
      subrequestBudget: tracker.limit,
      message: "Campaign was already deleted."
    });
  }

  if (campaignRes.status === 403) {
    const fsErr = await readFirestoreErrorInfo(campaignRes);
    return jsonResponse(403, {
      ok: false,
      status: "FORBIDDEN",
      code: "FIRESTORE_PERMISSION_DENIED",
      campaignId,
      projectId,
      database: "(default)",
      documentPath: campaignDocumentPath,
      firestorePath: campaignFirestorePath,
      serviceAccountMatchesProject,
      upstreamStatus: campaignRes.status,
      firestoreErrorStatus: fsErr.errorStatus,
      error: "Worker service account lacks permission to read campaign for deletion."
    });
  }

  if (!campaignRes.ok) {
    const fsErr = await readFirestoreErrorInfo(campaignRes);
    return jsonResponse(503, {
      ok: false,
      retryable: isRetryableHttpStatus(campaignRes.status),
      status: "FIRESTORE_ERROR",
      campaignId,
      projectId,
      database: "(default)",
      upstreamStatus: campaignRes.status,
      firestoreErrorStatus: fsErr.errorStatus,
      error: `Failed loading campaign before delete (HTTP ${campaignRes.status}).`
    });
  }

  const campaignDoc = await campaignRes.json();
  const campaign = parseCampaignDoc(campaignDoc, campaignId);
  const nowIso = new Date(nowMsImpl()).toISOString();

  // 2. Strictly block deletion of ALL PROCESSING campaigns (active AND stale >= 90s)
  if (campaign.status === "PROCESSING") {
    return jsonResponse(409, {
      ok: false,
      status: "PROCESSING",
      code: "CAMPAIGN_PROCESSING",
      campaignId,
      retryable: false,
      subrequestsUsed: tracker.used,
      subrequestBudget: tracker.limit,
      error: "Campaign is currently PROCESSING and cannot be deleted. Wait for completion or recover stale processing first."
    });
  }

  let deletedInboxCount = campaign.status === "DELETING" ? Math.max(0, campaign.deleteDeletedCount || 0) : 0;

  // 3. Atomically transition non-DELETING campaign to DELETING so dispatch cannot race or recreate it
  if (campaign.status !== "DELETING") {
    const lockMask = ["status", "deleteDeletedCount", "deleteLastError", "updatedAt"]
      .map((f) => `updateMask.fieldPaths=${f}`)
      .join("&");
    const lockUrl = campaignDoc.updateTime
      ? `${campaignUrl}?${lockMask}&currentDocument.updateTime=${encodeURIComponent(campaignDoc.updateTime)}`
      : `${campaignUrl}?${lockMask}&currentDocument.exists=true`;

    let lockRes;
    try {
      lockRes = await tracker.fetch(lockUrl, {
        method: "PATCH",
        headers: {
          Authorization: `Bearer ${serviceAccessToken}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          fields: {
            status: { stringValue: "DELETING" },
            deleteDeletedCount: { integerValue: "0" },
            deleteLastError: { stringValue: "" },
            updatedAt: { timestampValue: nowIso }
          }
        })
      });
    } catch (err) {
      return jsonResponse(503, {
        ok: false,
        retryable: true,
        status: "FIRESTORE_ERROR",
        campaignId,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: `Network error locking campaign for deletion: ${sanitizeError(err?.message)}`
      });
    }

    if (lockRes.status === 404) {
      return jsonResponse(200, {
        ok: true,
        deleted: true,
        alreadyDeleted: true,
        completed: true,
        hasMore: false,
        campaignId,
        status: "DELETED",
        deletedInboxCount: 0,
        batchesExecuted: 0,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        message: "Campaign was already deleted."
      });
    }
    if (lockRes.status === 409 || lockRes.status === 412) {
      return jsonResponse(409, {
        ok: false,
        retryable: false,
        status: "CONFLICT",
        code: "CAMPAIGN_CONFLICT",
        campaignId,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: "Campaign state changed concurrently; please refresh and try again."
      });
    }
    if (!lockRes.ok) {
      return jsonResponse(503, {
        ok: false,
        retryable: isRetryableHttpStatus(lockRes.status),
        status: "FIRESTORE_ERROR",
        campaignId,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: `Failed locking campaign for deletion (HTTP ${lockRes.status}).`
      });
    }
  }

  // 4. ALWAYS run exact-campaignId collectionGroup query (never trust campaign counters)
  const allowedInboxPathRegex = buildStrictInboxPathRegex(docRootPath, campaignId);
  let batchesExecuted = 0;

  while (true) {
    // Keep at least 2 subrequests reserved to checkpoint DELETING state or DELETE the campaign doc
    if (!tracker.canSpend(3)) {
      const pauseIso = new Date(nowMsImpl()).toISOString();
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: "",
        nowIso: pauseIso,
        tracker
      });
      return jsonResponse(200, {
        ok: true,
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        message: `Deleted ${deletedInboxCount} inbox item(s); continuing remaining batches.`
      });
    }

    const queryBody = {
      structuredQuery: {
        from: [{ collectionId: "notifications", allDescendants: true }],
        where: {
          fieldFilter: {
            field: { fieldPath: "campaignId" },
            op: "EQUAL",
            value: { stringValue: campaignId }
          }
        },
        select: {
          fields: [{ fieldPath: "__name__" }]
        },
        limit: deleteBatchSize
      }
    };

    let queryRes;
    try {
      queryRes = await tracker.fetch(`${firestoreBase}:runQuery`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${serviceAccessToken}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify(queryBody)
      });
    } catch (err) {
      const errMsg = `Network error querying recipient inbox documents: ${sanitizeError(err?.message)}`;
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(503, {
        ok: false,
        retryable: true,
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    if (!queryRes.ok) {
      const fsErr = await readFirestoreErrorInfo(queryRes);
      const missingIdx = isMissingIndexError(queryRes.status, fsErr.errorMessage);
      const errMsg = missingIdx
        ? "Missing Firestore single-field collection group index on notifications.campaignId. Create the index in Firebase Console or deploy firestore.indexes.json, then resume delete."
        : `Failed querying inbox documents for campaign (HTTP ${queryRes.status}): ${sanitizeError(fsErr.errorMessage || fsErr.errorStatus || "Query error")}`;
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(missingIdx ? 503 : 503, {
        ok: false,
        retryable: !missingIdx && isRetryableHttpStatus(queryRes.status),
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        code: missingIdx ? "MISSING_COLLECTION_GROUP_INDEX" : "INBOX_QUERY_FAILED",
        upstreamStatus: queryRes.status,
        firestoreErrorStatus: fsErr.errorStatus,
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    let rows;
    try {
      const parsed = await queryRes.json();
      rows = Array.isArray(parsed) ? parsed : [];
    } catch {
      const errMsg = "Inbox query returned invalid JSON.";
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(503, {
        ok: false,
        retryable: true,
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    const docNames = [];
    let rejectedPathCount = 0;
    for (const row of rows) {
      const docName = row?.document?.name;
      if (!docName || typeof docName !== "string") continue;
      if (!allowedInboxPathRegex.test(docName)) {
        rejectedPathCount += 1;
        continue;
      }
      docNames.push(docName);
    }

    if (rejectedPathCount > 0) {
      const errMsg = `Safety abort: inbox query returned ${rejectedPathCount} unexpected document path(s) outside users/{uid}/notifications/${campaignId}. Refused to delete.`;
      logDiagnostic("warn", "campaign_delete_rejected_paths", {
        campaignId,
        rejectedPathCount,
        acceptedPathCount: docNames.length
      }, nowMsImpl);
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(500, {
        ok: false,
        retryable: false,
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        code: "UNEXPECTED_INBOX_PATH",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    // Query returned zero matching inbox documents -> safe to delete the campaign doc itself
    if (docNames.length === 0) {
      let delRes;
      try {
        delRes = await tracker.fetch(`${campaignUrl}?currentDocument.exists=true`, {
          method: "DELETE",
          headers: { Authorization: `Bearer ${serviceAccessToken}` }
        });
      } catch (err) {
        const errMsg = `Network error deleting campaign document: ${sanitizeError(err?.message)}`;
        await checkpointDeletingCampaign({
          campaignUrl,
          serviceAccessToken,
          deletedInboxCount,
          deleteLastError: errMsg,
          nowIso: new Date(nowMsImpl()).toISOString(),
          tracker
        });
        return jsonResponse(503, {
          ok: false,
          retryable: true,
          deleted: false,
          completed: false,
          hasMore: true,
          campaignId,
          status: "DELETING",
          deletedInboxCount,
          batchesExecuted,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          error: errMsg
        });
      }

      if (delRes.ok || delRes.status === 404) {
        logDiagnostic("info", "campaign_deleted", {
          campaignId,
          deletedInboxCount,
          batchesExecuted,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit
        }, nowMsImpl);
        return jsonResponse(200, {
          ok: true,
          deleted: true,
          completed: true,
          hasMore: false,
          campaignId,
          status: "DELETED",
          deletedInboxCount,
          batchesExecuted,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
          message: deletedInboxCount > 0
            ? `Deleted campaign and ${deletedInboxCount} recipient inbox notification(s).`
            : "Deleted campaign from history."
        });
      }

      const errMsg = `Failed deleting campaign document after clearing inboxes (HTTP ${delRes.status}).`;
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(503, {
        ok: false,
        retryable: isRetryableHttpStatus(delRes.status),
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    // Delete matched inbox documents in a single :commit call
    let commitRes;
    try {
      commitRes = await tracker.fetch(`${firestoreBase}:commit`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${serviceAccessToken}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          writes: docNames.map((name) => ({ delete: name }))
        })
      });
    } catch (err) {
      const errMsg = `Network error batch deleting inbox notifications: ${sanitizeError(err?.message)}`;
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(503, {
        ok: false,
        retryable: true,
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    if (!commitRes.ok) {
      const fsErr = await readFirestoreErrorInfo(commitRes);
      const errMsg = `Batch inbox delete failed (HTTP ${commitRes.status}): ${sanitizeError(fsErr.errorMessage || fsErr.errorStatus || "Commit error")}`;
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(503, {
        ok: false,
        retryable: isRetryableHttpStatus(commitRes.status),
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    let commitJson;
    try {
      commitJson = await commitRes.json();
    } catch {
      commitJson = null;
    }
    const writeResults = Array.isArray(commitJson?.writeResults) ? commitJson.writeResults : null;
    if (!writeResults || writeResults.length !== docNames.length) {
      const errMsg = `Batch inbox delete returned incomplete writeResults (${writeResults?.length ?? 0}/${docNames.length}).`;
      await checkpointDeletingCampaign({
        campaignUrl,
        serviceAccessToken,
        deletedInboxCount,
        deleteLastError: errMsg,
        nowIso: new Date(nowMsImpl()).toISOString(),
        tracker
      });
      return jsonResponse(503, {
        ok: false,
        retryable: true,
        deleted: false,
        completed: false,
        hasMore: true,
        campaignId,
        status: "DELETING",
        deletedInboxCount,
        batchesExecuted,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        error: errMsg
      });
    }

    deletedInboxCount += docNames.length;
    batchesExecuted += 1;
  }
}

function extractDocId(fullName) {
  if (!fullName || typeof fullName !== "string") return "";
  const parts = fullName.split("/");
  return parts[parts.length - 1] || "";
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

function normalizeValidSemester(raw) {
  if (typeof raw !== "number" || !Number.isInteger(raw)) return null;
  return raw >= 1 && raw <= 8 ? raw : null;
}

function getValidSemesterField(doc, name) {
  const field = doc?.fields?.[name];
  if (!field || typeof field !== "object") return null;
  if (typeof field.integerValue === "string" || typeof field.integerValue === "number") {
    const str = String(field.integerValue).trim();
    if (!/^[1-8]$/.test(str)) return null;
    return Number(str);
  }
  if (typeof field.doubleValue === "number") {
    return normalizeValidSemester(field.doubleValue);
  }
  return null;
}

function getBoolField(doc, name, defaultVal) {
  const v = doc?.fields?.[name]?.booleanValue;
  return typeof v === "boolean" ? v : defaultVal;
}

function getIntArrayField(doc, name) {
  const values = doc?.fields?.[name]?.arrayValue?.values;
  if (!Array.isArray(values)) return [];
  return values
    .map((entry) => Number(entry?.integerValue ?? entry?.doubleValue))
    .filter((n) => Number.isInteger(n));
}

function getStringArrayField(doc, name) {
  const values = doc?.fields?.[name]?.arrayValue?.values;
  if (!Array.isArray(values)) return [];
  return values
    .map((entry) => entry?.stringValue)
    .filter((s) => typeof s === "string" && s.length > 0);
}

// -----------------------------------------------------------------------------
// FIREBASE ID TOKEN VERIFICATION (RS256 AGAINST GOOGLE JWKS)
// -----------------------------------------------------------------------------

export async function verifyFirebaseIdToken(idToken, projectId, fetchImpl = fetch, nowMsImpl = Date.now) {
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

  const nowSec = Math.floor(nowMsImpl() / 1000);
  const expectedIssuer = `https://securetoken.google.com/${projectId}`;

  if (payload.aud !== projectId) throw new Error("Token audience mismatch.");
  if (payload.iss !== expectedIssuer) throw new Error("Token issuer mismatch.");
  if (typeof payload.exp !== "number" || payload.exp <= nowSec) throw new Error("Token has expired.");
  if (typeof payload.iat !== "number" || payload.iat > nowSec + 300) throw new Error("Token issued-at timestamp is invalid.");
  if (!payload.sub || typeof payload.sub !== "string") throw new Error("Token missing subject UID.");

  const jwks = await getFirebaseJwks(fetchImpl, nowMsImpl);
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

  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    decodeBase64UrlToBytes(sigB64),
    new TextEncoder().encode(`${headerB64}.${payloadB64}`)
  );
  if (!valid) {
    throw new Error("JWT cryptographic signature verification failed.");
  }

  return payload;
}

async function getFirebaseJwks(fetchImpl, nowMsImpl = Date.now) {
  const nowMs = nowMsImpl();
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
// GOOGLE SERVICE ACCOUNT OAUTH2 TOKEN MINTING (WEB CRYPTO RS256)
// -----------------------------------------------------------------------------

async function getGoogleServiceAccountAccessToken(env, fetchImpl, nowMsImpl = Date.now) {
  const nowMs = nowMsImpl();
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
      scope: GOOGLE_API_SCOPES,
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

const MAX_RECIPIENT_UID_HASHES = 20;

export async function hashUidShort(uid) {
  const raw = String(uid || "").trim();
  if (!raw) return "";
  const data = new TextEncoder().encode(raw);
  const digest = await crypto.subtle.digest("SHA-256", data);
  const bytes = new Uint8Array(digest);
  let hex = "";
  for (let i = 0; i < 4; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}

async function buildRecipientUidDiagnostics({
  recipientUidSet,
  inboxWrittenUidSet,
  fcmTargetUidSet
}) {
  let uidSetsAligned = true;
  for (const uid of fcmTargetUidSet) {
    if (!inboxWrittenUidSet.has(uid)) {
      uidSetsAligned = false;
      break;
    }
  }
  if (uidSetsAligned) {
    for (const uid of inboxWrittenUidSet) {
      if (!recipientUidSet.has(uid)) {
        uidSetsAligned = false;
        break;
      }
    }
  }

  const hashCapped = async (setObj) => {
    const arr = [...setObj];
    const sliced = arr.slice(0, MAX_RECIPIENT_UID_HASHES);
    const hashes = await Promise.all(sliced.map((uid) => hashUidShort(uid)));
    return {
      hashes: hashes.filter(Boolean),
      truncated: arr.length > MAX_RECIPIENT_UID_HASHES
    };
  };

  const rec = await hashCapped(recipientUidSet);
  const inb = await hashCapped(inboxWrittenUidSet);
  const fcm = await hashCapped(fcmTargetUidSet);

  return {
    recipientUidHashes: rec.hashes,
    inboxWrittenUidHashes: inb.hashes,
    fcmTargetUidHashes: fcm.hashes,
    recipientDiagTruncated: rec.truncated || inb.truncated || fcm.truncated,
    uidSetsAligned
  };
}

function isRetryableHttpStatus(status) {
  const code = Number(status);
  return code === 408 || code === 429 || (code >= 500 && code <= 599);
}

function logDiagnostic(level, event, details = {}, nowMsImpl = Date.now) {
  const entry = {
    ts: new Date(nowMsImpl()).toISOString(),
    level,
    event,
    ...details
  };
  const line = `[PushWorker] ${JSON.stringify(entry)}`;
  if (level === "error") {
    console.error(line);
  } else if (level === "warn") {
    console.warn(line);
  } else {
    console.log(line);
  }
}

function getServiceAccountProjectMatch(env, expectedProjectId) {
  try {
    const raw = env?.FIREBASE_SERVICE_ACCOUNT_JSON;
    if (!raw) return null;
    const sa = typeof raw === "string" ? JSON.parse(raw) : raw;
    const saProject = typeof sa?.project_id === "string" ? sa.project_id.trim() : "";
    if (!saProject) return null;
    return saProject === expectedProjectId;
  } catch {
    return null;
  }
}

async function readFirestoreErrorInfo(res) {
  try {
    const rawText = await res.text();
    if (!rawText) {
      return { errorStatus: "UNKNOWN", errorMessage: `HTTP ${res.status}` };
    }
    try {
      const parsed = JSON.parse(rawText);
      const errObj = parsed?.error || {};
      const status = typeof errObj.status === "string" && errObj.status.trim()
        ? errObj.status.trim().toUpperCase()
        : (res.status === 404 ? "NOT_FOUND" : res.status === 403 ? "PERMISSION_DENIED" : "UNKNOWN");
      const msg = sanitizeError(errObj.message || `HTTP ${res.status}`);
      return { errorStatus: status, errorMessage: msg };
    } catch {
      return {
        errorStatus: res.status === 404 ? "NOT_FOUND" : res.status === 403 ? "PERMISSION_DENIED" : "UNKNOWN",
        errorMessage: sanitizeError(rawText)
      };
    }
  } catch {
    return { errorStatus: "UNKNOWN", errorMessage: `HTTP ${res.status}` };
  }
}

function sanitizeError(msg) {
  return String(msg || "Unknown error")
    .replace(/-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----/gi, "[REDACTED_PRIVATE_KEY]")
    .replace(/Bearer\s+[A-Za-z0-9._~+/-]+=*/gi, "Bearer [REDACTED]")
    .replace(/\beyJ[A-Za-z0-9_-]*\.[A-Za-z0-9_-]*\.[A-Za-z0-9_-]*/g, "[REDACTED_JWT]")
    .replace(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g, "[REDACTED_EMAIL]")
    .replace(/assertion=[A-Za-z0-9._~%-]+/gi, "assertion=[REDACTED]")
    .replace(/"?(access_token|private_key|id_token|refresh_token|fcm_token|secret|password)"?\s*[:=]\s*"?[^",\s}]+"?/gi, "$1=[REDACTED]")
    .replace(/\b(uid|user_id|userId|createdByUid)\s*[:=]\s*("[^"]*"|'[^']*'|[^\s,;]+)/gi, "$1=[REDACTED_UID]")
    .replace(/[\r\n]+/g, " ")
    .trim()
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
