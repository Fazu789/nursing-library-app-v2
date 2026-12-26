/**
 * Nursing Library Push Notification Worker V4 — Campaign Lifecycle & Orchestration
 *
 * Pure Web Standards JavaScript (Cloudflare Workers runtime compatible).
 * Enforces:
 * - Explicit campaign state machine transitions
 * - Optimistic PROCESSING lock via Firestore currentDocument.updateTime
 * - 90-second stale PROCESSING recovery (strictly honored for legacy & V4 campaigns)
 * - Android v1.2 compatible continuation (HTTP 200 + QUEUED/PARTIAL_FAILURE +
 *   deliveryOutcome: BATCH_CONTINUATION_REQUIRED + hasMore: true, completed: false)
 * - HTTP 202 reserved strictly for genuine active-processing contention/deduplication
 * - Pre-FCM inbox & inFlightTokenIds intent checkpoint + prompt post-FCM checkpoint
 *   (conservative anti-duplicate policy: uncertain tokens are never blindly resent)
 * - Strict Cloudflare Free Tier subrequest accounting with mandatory 2-subrequest
 *   finalization reserve (1 primary PATCH + 1 bounded transient retry)
 * - Preserved createdAt timestamp for Admin Campaign History ordering
 */

import {
  encodeFirestoreFields,
  FINALIZATION_PATCH_RESERVE,
  firestoreTimestamp,
  parseCampaignRecord,
  parseTimestampMs,
} from "./firestore.js";
import {
  deduplicateFcmTokens,
  isUserEligibleForCampaign,
  isUserPreEligibleForCampaign,
  sliceUsersAfterUid,
} from "./recipients.js";
import {
  evaluatePublicationNotificationEligibility,
  logEvent,
  normalizeActionUrl,
  sanitizeError,
  WORKER_VERSION,
} from "./validation.js";

export const STALE_PROCESSING_TIMEOUT_MS = 90_000;
export const USERS_PAGE_SIZE = 25; // 25 users * 2 docs (settings + inbox) = 50 docs in one :batchGet
export const MICRO_BATCH_MAX_USERS = 4; // Prompt checkpoint flush cadence per micro-batch
export const FINALIZATION_RESERVE_SUBREQUESTS = FINALIZATION_PATCH_RESERVE; // 2 (1 PATCH + 1 retry)

export const CAMPAIGN_STATUS = Object.freeze({
  QUEUED: "QUEUED",
  PROCESSING: "PROCESSING",
  ACCEPTED_BY_FCM: "ACCEPTED_BY_FCM",
  PARTIAL_FAILURE: "PARTIAL_FAILURE",
  FAILED: "FAILED",
  BACKEND_NOT_CONFIGURED: "BACKEND_NOT_CONFIGURED",
});

export const VALID_STATUS_TRANSITIONS = Object.freeze({
  QUEUED: new Set(["PROCESSING", "FAILED"]),
  BACKEND_NOT_CONFIGURED: new Set(["PROCESSING", "FAILED"]),
  FAILED: new Set(["PROCESSING"]),
  PARTIAL_FAILURE: new Set(["PROCESSING"]),
  PROCESSING: new Set(["PROCESSING", "ACCEPTED_BY_FCM", "PARTIAL_FAILURE", "FAILED", "QUEUED"]),
  ACCEPTED_BY_FCM: new Set([]),
});

export function isValidStatusTransition(fromStatus, toStatus, { isStaleProcessing = false } = {}) {
  const from = String(fromStatus || "").trim().toUpperCase();
  const to = String(toStatus || "").trim().toUpperCase();
  if (!VALID_STATUS_TRANSITIONS[from]) return false;
  if (from === "PROCESSING" && to === "PROCESSING") {
    return Boolean(isStaleProcessing);
  }
  return VALID_STATUS_TRANSITIONS[from].has(to);
}

/**
 * Idempotently creates a Firestore campaign document for an eligible automatic
 * resource publication event (BOOK, PREVIOUS_YEAR_PAPER, SYLLABUS, RESEARCH_PAPER).
 */
export async function ensurePublicationCampaign({
  firestoreClient,
  publicationEvent,
  createdByUid,
  createdByName = "Administrator",
  nowMs = () => Date.now(),
}) {
  const eligibility = evaluatePublicationNotificationEligibility(publicationEvent);
  if (!eligibility.eligible) {
    return {
      ok: false,
      skipped: true,
      reason: eligibility.reason,
      campaign: null,
    };
  }

  const spec = eligibility.campaignSpec;
  const campaignPath = `notification_campaigns/${encodeURIComponent(spec.id)}`;

  const existing = await firestoreClient.getDocument(campaignPath);
  if (existing.ok) {
    return {
      ok: true,
      created: false,
      duplicate: true,
      reason: "CAMPAIGN_ALREADY_EXISTS",
      campaign: parseCampaignRecord(spec.id, existing.data, existing.updateTime),
    };
  }
  if (!existing.notFound) {
    return {
      ok: false,
      retryable: Boolean(existing.retryable),
      status: existing.retryable ? 503 : 502,
      error: `Failed to check existing campaign: ${existing.error}`,
    };
  }

  const nowIso = new Date(nowMs()).toISOString();
  const createFields = {
    id: spec.id,
    eventKey: spec.eventKey,
    title: spec.title,
    body: spec.body,
    category: spec.category,
    resourceType: spec.resourceType,
    targetMode: spec.targetMode,
    audienceType: spec.audienceType,
    targetSemesters: spec.targetSemesters,
    contentId: spec.contentId,
    contentTitle: spec.contentTitle,
    universityId: spec.universityId,
    isAutomatic: true,
    createdByUid: String(createdByUid || ""),
    createdByName: String(createdByName || "Administrator"),
    status: CAMPAIGN_STATUS.QUEUED,
    targetUserCount: 0,
    inboxWrittenCount: 0,
    fcmAcceptedCount: 0,
    fcmFailedCount: 0,
    fcmPermanentFailedCount: 0,
    fcmTransientFailedCount: 0,
    fcmUncertainCount: 0,
    invalidTokensCleanedCount: 0,
    attemptCount: 0,
    batchCount: 0,
    hasMoreRecipients: false,
    batchInFlight: false,
    lastError: null,
    processedAt: null,
    workerVersion: WORKER_VERSION,
    createdAt: firestoreTimestamp(nowIso),
    updatedAt: firestoreTimestamp(nowIso),
  };

  const created = await firestoreClient.createDocumentIfAbsent(campaignPath, createFields);
  if (created.ok) {
    return {
      ok: true,
      created: true,
      duplicate: false,
      reason: "CREATED",
      campaign: parseCampaignRecord(spec.id, created.data, created.updateTime),
    };
  }

  if (created.alreadyExists) {
    const reread = await firestoreClient.getDocument(campaignPath);
    if (reread.ok) {
      return {
        ok: true,
        created: false,
        duplicate: true,
        reason: "CAMPAIGN_ALREADY_EXISTS",
        campaign: parseCampaignRecord(spec.id, reread.data, reread.updateTime),
      };
    }
  }

  return {
    ok: false,
    retryable: Boolean(created.retryable),
    status: created.retryable ? 503 : 502,
    error: `Failed to create publication campaign: ${created.error}`,
  };
}

/**
 * Formats a safe, authoritative read-only campaign status response for GET /campaign-status.
 */
export async function getCampaignStatus({ campaignId, firestoreClient, nowMs = () => Date.now() }) {
  const campaignPath = `notification_campaigns/${encodeURIComponent(campaignId)}`;
  const lookup = await firestoreClient.getDocument(campaignPath);

  if (!lookup.ok) {
    if (lookup.notFound) {
      return {
        httpStatus: 404,
        body: {
          ok: false,
          error: "Campaign not found.",
          code: "CAMPAIGN_NOT_FOUND",
          campaignId,
          workerVersion: WORKER_VERSION,
        },
      };
    }
    return {
      httpStatus: lookup.retryable ? 503 : 502,
      body: {
        ok: false,
        retryable: Boolean(lookup.retryable),
        error: `Failed to read campaign status: ${lookup.error}`,
        code: "FIRESTORE_READ_FAILED",
        campaignId,
        workerVersion: WORKER_VERSION,
      },
    };
  }

  const campaign = parseCampaignRecord(campaignId, lookup.data, lookup.updateTime);
  const updatedAtMs = parseTimestampMs(campaign.updatedAt) ?? parseTimestampMs(campaign.createdAt);
  const isStaleProcessing =
    campaign.status === CAMPAIGN_STATUS.PROCESSING &&
    updatedAtMs !== null &&
    nowMs() - updatedAtMs >= STALE_PROCESSING_TIMEOUT_MS;

  return {
    httpStatus: 200,
    body: {
      ok: true,
      workerVersion: WORKER_VERSION,
      campaignId: campaign.id,
      eventKey: campaign.eventKey,
      title: campaign.title,
      category: campaign.category,
      resourceType: campaign.resourceType,
      targetMode: campaign.targetMode,
      audienceType: campaign.audienceType,
      targetSemesters: campaign.targetSemesters,
      isAutomatic: campaign.isAutomatic,
      status: campaign.status,
      deliveryOutcome: campaign.deliveryOutcome,
      completed:
        !campaign.hasMoreRecipients && campaign.status !== CAMPAIGN_STATUS.PROCESSING,
      hasMore: campaign.hasMoreRecipients,
      isStaleProcessing,
      targetUserCount: campaign.targetUserCount,
      inboxWrittenCount: campaign.inboxWrittenCount,
      fcmAcceptedCount: campaign.fcmAcceptedCount,
      fcmFailedCount: campaign.fcmFailedCount,
      fcmPermanentFailedCount: campaign.fcmPermanentFailedCount,
      fcmTransientFailedCount: campaign.fcmTransientFailedCount,
      fcmUncertainCount: campaign.fcmUncertainCount,
      invalidTokensCleanedCount: campaign.invalidTokensCleanedCount,
      attemptCount: campaign.attemptCount,
      batchCount: campaign.batchCount,
      nextCursor: {
        pageToken: campaign.continuationPageToken,
        lastProcessedUid: campaign.continuationLastUid,
      },
      lastError: campaign.lastError,
      createdAt: campaign.createdAt,
      updatedAt: campaign.updatedAt,
      processedAt: campaign.processedAt,
    },
  };
}

function parseTokenIdSet(rawArray) {
  return new Set(
    Array.isArray(rawArray)
      ? rawArray.filter((t) => typeof t === "string" && t.trim().length > 0).map((t) => t.trim())
      : []
  );
}

/**
 * Dispatches one bounded batch of a Firestore notification campaign with:
 * - Android v1.2 clean continuation contract (HTTP 200 + QUEUED/PARTIAL_FAILURE + BATCH_CONTINUATION_REQUIRED)
 * - HTTP 202 strictly reserved for active PROCESSING lock contention / deduplication
 * - Pre-FCM inbox & inFlightTokenIds intent checkpoint + prompt post-FCM checkpoint
 * - Strict subrequest budget accounting with guaranteed 2-subrequest finalization reserve
 */
export async function dispatchCampaign({
  campaignId,
  retry = false,
  adminUser,
  firestoreClient,
  sendFcm,
  nowMs = () => Date.now(),
  logger = console,
}) {
  const campaignPath = `notification_campaigns/${encodeURIComponent(campaignId)}`;
  const tracker = firestoreClient.subrequestTracker;

  // 1. Verify campaign document exists before dispatch.
  const lookup = await firestoreClient.getDocument(campaignPath);
  if (!lookup.ok) {
    if (lookup.notFound) {
      return {
        httpStatus: 404,
        body: {
          ok: false,
          completed: false,
          campaignId,
          code: "CAMPAIGN_NOT_FOUND",
          error: "Campaign document does not exist in Firestore.",
          workerVersion: WORKER_VERSION,
          subrequestsUsed: tracker.used,
          subrequestBudget: tracker.limit,
        },
      };
    }
    return {
      httpStatus: lookup.retryable ? 503 : 502,
      body: {
        ok: false,
        completed: false,
        retryable: Boolean(lookup.retryable),
        campaignId,
        code: "FIRESTORE_READ_FAILED",
        error: `Failed to load campaign from Firestore: ${lookup.error}`,
        workerVersion: WORKER_VERSION,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
      },
    };
  }

  const campaign = parseCampaignRecord(campaignId, lookup.data, lookup.updateTime);
  const now = nowMs();
  const nowIso = new Date(now).toISOString();

  // 2. Idempotency & active PROCESSING lock guards.
  if (campaign.status === CAMPAIGN_STATUS.ACCEPTED_BY_FCM) {
    return {
      httpStatus: 200,
      body: buildDispatchResponseBody({
        ok: true,
        completed: true,
        hasMore: false,
        deduplicated: true,
        campaign,
        message: "Campaign was already accepted by FCM; duplicate dispatch skipped.",
        tracker,
      }),
    };
  }

  // Strictly enforce 90s active PROCESSING lock for ALL campaigns (both V4 and legacy campaigns
  // lacking batchInFlight). Clean batch pauses persist QUEUED or PARTIAL_FAILURE, never PROCESSING.
  const updatedAtMs = parseTimestampMs(campaign.updatedAt) ?? parseTimestampMs(campaign.createdAt);
  const processingAgeMs = updatedAtMs !== null ? Math.max(0, now - updatedAtMs) : STALE_PROCESSING_TIMEOUT_MS;
  const isStaleProcessing =
    campaign.status === CAMPAIGN_STATUS.PROCESSING && processingAgeMs >= STALE_PROCESSING_TIMEOUT_MS;

  if (campaign.status === CAMPAIGN_STATUS.PROCESSING && !isStaleProcessing) {
    return {
      httpStatus: 202,
      body: buildDispatchResponseBody({
        ok: true,
        completed: false,
        hasMore: campaign.hasMoreRecipients,
        deduplicated: true,
        campaign,
        message: "Campaign is currently being processed by another invocation.",
        tracker,
      }),
    };
  }

  // 3. Validate state machine transition into PROCESSING.
  if (!isValidStatusTransition(campaign.status, CAMPAIGN_STATUS.PROCESSING, { isStaleProcessing })) {
    return {
      httpStatus: 409,
      body: {
        ok: false,
        completed: false,
        campaignId: campaign.id,
        status: campaign.status,
        code: "INVALID_STATE_TRANSITION",
        error: `Cannot transition campaign from ${campaign.status} to PROCESSING.`,
        workerVersion: WORKER_VERSION,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
      },
    };
  }

  // Ensure sufficient subrequests exist for lock PATCH + finalization reserve before acquiring lock.
  if (!tracker.canSpend(1, FINALIZATION_RESERVE_SUBREQUESTS)) {
    return {
      httpStatus: 503,
      body: {
        ok: false,
        completed: false,
        retryable: true,
        campaignId: campaign.id,
        status: campaign.status,
        code: "INSUFFICIENT_SUBREQUEST_BUDGET",
        error: "Insufficient subrequest budget remaining to acquire lock and finalize safely.",
        workerVersion: WORKER_VERSION,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
      },
    };
  }

  // Determine whether this invocation is resuming a paused continuation batch.
  // Checking batchCount > 0 in addition to cursor fields handles mid-user pauses on the first user of page 1.
  const resumingCursor = Boolean(
    campaign.hasMoreRecipients &&
      (campaign.continuationPageToken || campaign.continuationLastUid || campaign.batchCount > 0)
  );

  const nextAttemptCount = resumingCursor ? Math.max(1, campaign.attemptCount) : campaign.attemptCount + 1;
  const nextBatchCount = campaign.batchCount + 1;

  // 4. Acquire optimistic PROCESSING lock using currentDocument.updateTime.
  // Never overwrite createdAt (preserves Admin Campaign History descending order).
  const lockPatch = await firestoreClient.patchDocument(
    campaignPath,
    {
      status: CAMPAIGN_STATUS.PROCESSING,
      batchInFlight: true,
      attemptCount: nextAttemptCount,
      updatedAt: firestoreTimestamp(nowIso),
      lastError: null,
      workerVersion: WORKER_VERSION,
    },
    { expectedUpdateTime: campaign.updateTime }
  );

  if (!lockPatch.ok) {
    if (lockPatch.preconditionFailed) {
      return {
        httpStatus: 202,
        body: buildDispatchResponseBody({
          ok: true,
          completed: false,
          hasMore: campaign.hasMoreRecipients,
          deduplicated: true,
          campaign: { ...campaign, status: CAMPAIGN_STATUS.PROCESSING },
          message: "Campaign lock was acquired concurrently by another invocation.",
          tracker,
        }),
      };
    }

    logEvent(
      "error",
      "campaign_lock_failed",
      {
        campaignId,
        httpStatus: lockPatch.status,
        retryable: Boolean(lockPatch.retryable),
        error: lockPatch.error,
      },
      logger
    );

    return {
      httpStatus: lockPatch.retryable ? 503 : 502,
      body: {
        ok: false,
        completed: false,
        retryable: Boolean(lockPatch.retryable),
        campaignId,
        status: campaign.status,
        code: "LOCK_ACQUISITION_FAILED",
        error: `Failed to acquire PROCESSING lock in Firestore: ${lockPatch.error}`,
        workerVersion: WORKER_VERSION,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
      },
    };
  }

  // Cumulative counters across continuation batches; fresh authoritative pass on full retry.
  let totalTargetUsers = resumingCursor ? campaign.targetUserCount : 0;
  let totalInboxWritten = resumingCursor ? campaign.inboxWrittenCount : 0;
  let totalFcmAccepted = resumingCursor ? campaign.fcmAcceptedCount : 0;
  let totalFcmFailed = resumingCursor ? campaign.fcmFailedCount : 0;
  let totalFcmPermanentFailed = resumingCursor ? campaign.fcmPermanentFailedCount : 0;
  let totalFcmTransientFailed = resumingCursor ? campaign.fcmTransientFailedCount : 0;
  let totalFcmUncertain = resumingCursor ? campaign.fcmUncertainCount : 0;
  let totalInvalidTokensCleaned = campaign.invalidTokensCleanedCount;

  let currentPageToken = resumingCursor ? campaign.continuationPageToken : null;
  let resumeAfterUid = resumingCursor ? campaign.continuationLastUid : null;
  let hasMore = false;
  let nextCursorPageToken = null;
  let nextCursorLastUid = null;

  let fatalScanError = null;
  let batchCommitError = null;
  let tokenLookupFailures = 0;
  let lastRecipientError = null;

  const seenUids = new Set();
  const seenGlobalTokens = new Set();

  /**
   * Executes one micro-batch with strict pre-FCM & post-FCM durable checkpoints:
   * 1) Pre-FCM Intent Commit: persists inbox creation + inFlightTokenIds BEFORE any FCM send.
   *    If this commit fails (including 409 conflict), aborts with ZERO FCM sends.
   * 2) FCM Fan-Out: sends planned tokens while guarding post-commit + finalization reserve.
   * 3) Post-FCM Checkpoint Commit: persists confirmed sentTokenIds / retryableFailedTokenIds /
   *    cleared inFlightTokenIds via updateMask ONLY (cannot suffer duplicate-create 409).
   * 4) Best-Effort Invalid Token Cleanup Commit: separate commit only if budget permits.
   */
  async function executeMicroBatch(entries) {
    if (entries.length === 0) {
      return { ok: true, committedLastUid: null, abortedForConflict: false };
    }

    const batchNowIso = new Date(nowMs()).toISOString();
    const preCommitWrites = [];
    let plannedFcmCount = 0;

    for (const entry of entries) {
      plannedFcmCount += entry.tokensToSendNow.length;
      const inboxDocName = firestoreClient.documentName(entry.inboxPath);
      const plannedIds = entry.tokensToSendNow.map((t) => t.tokenId);
      const initialDispatchStatus =
        plannedIds.length > 0
          ? "DISPATCHING"
          : entry.preDispatchStatus;

      if (!entry.existingInbox) {
        const safeActionUrl = normalizeActionUrl(campaign.actionUrl);
        const inboxDocData = {
          id: campaign.id,
          campaignId: campaign.id,
          title: campaign.title,
          body: campaign.body,
          category: campaign.category,
          contentId: campaign.contentId,
          contentTitle: campaign.contentTitle,
          universityId: campaign.universityId,
          targetSemesters: campaign.targetSemesters,
          isRead: false,
          readAt: null,
          createdAt: firestoreTimestamp(batchNowIso),
          pushDispatchStatus: initialDispatchStatus,
          sentTokenIds: Array.from(entry.alreadySentTokenIds),
          inFlightTokenIds: plannedIds,
          retryableFailedTokenIds: Array.from(entry.retryableFailedTokenIds),
          uncertainTokenIds: Array.from(entry.uncertainTokenIds),
          lastPushAttemptAt: firestoreTimestamp(batchNowIso),
        };
        if (safeActionUrl) {
          inboxDocData.actionUrl = safeActionUrl;
        }
        preCommitWrites.push({
          currentDocument: { exists: false },
          update: {
            name: inboxDocName,
            fields: encodeFirestoreFields(inboxDocData),
          },
        });
      } else {
        preCommitWrites.push({
          updateMask: {
            fieldPaths: [
              "pushDispatchStatus",
              "inFlightTokenIds",
              "uncertainTokenIds",
              "retryableFailedTokenIds",
              "lastPushAttemptAt",
            ],
          },
          update: {
            name: inboxDocName,
            fields: encodeFirestoreFields({
              pushDispatchStatus: initialDispatchStatus,
              inFlightTokenIds: plannedIds,
              uncertainTokenIds: Array.from(entry.uncertainTokenIds),
              retryableFailedTokenIds: Array.from(entry.retryableFailedTokenIds),
              lastPushAttemptAt: firestoreTimestamp(batchNowIso),
            }),
          },
        });
      }
    }

    // Strict pre-flight budget check before Pre-FCM Intent Commit.
    const requiredForBatch =
      1 + (plannedFcmCount > 0 ? plannedFcmCount + 1 : 0);
    if (!tracker.canSpend(requiredForBatch, FINALIZATION_RESERVE_SUBREQUESTS)) {
      return { ok: false, budgetExhaustedBeforeSend: true, committedLastUid: null };
    }

    const preCommitRes = await firestoreClient.commitWrites(preCommitWrites);
    if (!preCommitRes.ok) {
      if (preCommitRes.preconditionFailed) {
        // Avoid duplicate FCM on concurrent inbox create conflict: pause so next pass reads fresh state.
        logEvent(
          "warn",
          "pre_fcm_inbox_conflict",
          { campaignId, error: preCommitRes.error },
          logger
        );
        return { ok: false, abortedForConflict: true, committedLastUid: null };
      }
      batchCommitError = preCommitRes.error || `Pre-FCM inbox :commit HTTP ${preCommitRes.status}`;
      logEvent(
        "error",
        "pre_fcm_commit_failed",
        { campaignId, writeCount: preCommitWrites.length, error: batchCommitError },
        logger
      );
      return { ok: false, abortedForConflict: false, committedLastUid: null };
    }

    // Pre-FCM commit succeeded: count newly created/visited recipients cleanly without double-counting.
    for (const entry of entries) {
      if (!entry.existingInbox) {
        totalTargetUsers += 1;
        totalInboxWritten += 1;
      } else if (!resumingCursor) {
        totalTargetUsers += 1;
        totalInboxWritten += 1;
        totalFcmAccepted += entry.alreadySentTokenIds.size;
      }
      if (entry.newlyUncertainCount > 0) {
        totalFcmUncertain += entry.newlyUncertainCount;
      }
      if (entry.tokenLookupFailed) {
        tokenLookupFailures += 1;
        totalFcmFailed += 1;
        if (entry.tokenLookupRetryable) {
          totalFcmTransientFailed += 1;
        } else {
          totalFcmPermanentFailed += 1;
        }
        lastRecipientError = entry.tokenLookupError;
      }
    }

    // If no FCM sends are needed in this micro-batch (e.g. NO_TOKENS / token lookup failed / uncertain-only),
    // the Pre-FCM commit already persisted their authoritative status.
    if (plannedFcmCount === 0) {
      const lastCompleted = entries[entries.length - 1]?.user?.id || null;
      return { ok: true, committedLastUid: lastCompleted, abortedForConflict: false };
    }

    // Step 2: Execute FCM sends for planned tokens in this micro-batch.
    const postCommitWrites = [];
    const tokenDeleteWrites = [];
    let lastCompletedUid = null;

    for (const entry of entries) {
      if (entry.tokensToSendNow.length === 0) {
        if (!entry.isTruncatedUser) {
          lastCompletedUid = entry.user.id;
        }
        continue;
      }

      const updatedSent = new Set(entry.alreadySentTokenIds);
      const updatedRetryable = new Set(entry.retryableFailedTokenIds);
      const updatedUncertain = new Set(entry.uncertainTokenIds);
      let recipientAccepted = 0;
      let recipientPermanentFailed = 0;
      let recipientTransientFailed = 0;
      let interruptedForBudget = false;

      for (const tokenRec of entry.tokensToSendNow) {
        // Always guard 1 subrequest for Post-FCM commit + FINALIZATION_RESERVE_SUBREQUESTS (2).
        if (!tracker.canSpend(1, 1 + FINALIZATION_RESERVE_SUBREQUESTS)) {
          interruptedForBudget = true;
          break;
        }

        seenGlobalTokens.add(tokenRec.token);
        const sendRes = await sendFcm({
          token: tokenRec.token,
          campaign,
          targetUid: entry.user.id,
        });

        if (sendRes.accepted) {
          recipientAccepted += 1;
          totalFcmAccepted += 1;
          updatedSent.add(tokenRec.tokenId);
          updatedRetryable.delete(tokenRec.tokenId);
        } else {
          totalFcmFailed += 1;
          lastRecipientError = `${sendRes.errorCode}: ${sendRes.errorMessage}`;
          if (sendRes.permanent) {
            recipientPermanentFailed += 1;
            totalFcmPermanentFailed += 1;
            updatedRetryable.delete(tokenRec.tokenId);
            if (sendRes.shouldDeleteToken) {
              const tokenDocName =
                tokenRec.docName ||
                firestoreClient.documentName(
                  `users/${encodeURIComponent(entry.user.id)}/fcm_tokens/${encodeURIComponent(tokenRec.tokenId)}`
                );
              tokenDeleteWrites.push({ delete: tokenDocName });
            }
          } else {
            recipientTransientFailed += 1;
            totalFcmTransientFailed += 1;
            updatedRetryable.add(tokenRec.tokenId);
          }
        }
      }

      const postNowIso = new Date(nowMs()).toISOString();
      const totalFailedForRecipient = recipientPermanentFailed + recipientTransientFailed;
      let finalRecipientStatus;

      if (entry.isTruncatedUser || interruptedForBudget) {
        finalRecipientStatus = updatedSent.size > 0 ? "PARTIAL" : "PENDING";
      } else if (updatedUncertain.size > 0) {
        finalRecipientStatus = updatedSent.size > 0 ? "PARTIAL" : "UNCERTAIN";
      } else if (recipientAccepted > 0 && totalFailedForRecipient === 0 && updatedRetryable.size === 0) {
        finalRecipientStatus = "ACCEPTED";
      } else if (updatedSent.size > 0) {
        finalRecipientStatus = "PARTIAL";
      } else {
        finalRecipientStatus = "FAILED";
      }

      const inboxDocName = firestoreClient.documentName(entry.inboxPath);
      postCommitWrites.push({
        updateMask: {
          fieldPaths: [
            "pushDispatchStatus",
            "sentTokenIds",
            "inFlightTokenIds",
            "retryableFailedTokenIds",
            "uncertainTokenIds",
            "lastPushAttemptAt",
          ],
        },
        update: {
          name: inboxDocName,
          fields: encodeFirestoreFields({
            pushDispatchStatus: finalRecipientStatus,
            sentTokenIds: Array.from(updatedSent),
            inFlightTokenIds: [],
            retryableFailedTokenIds: Array.from(updatedRetryable),
            uncertainTokenIds: Array.from(updatedUncertain),
            lastPushAttemptAt: firestoreTimestamp(postNowIso),
          }),
        },
      });

      if (!entry.isTruncatedUser && !interruptedForBudget) {
        lastCompletedUid = entry.user.id;
      }
    }

    // Step 3: Promptly commit Post-FCM checkpoints (updateMask only — cannot conflict with duplicate creates).
    if (postCommitWrites.length > 0) {
      if (!tracker.canSpend(1, FINALIZATION_RESERVE_SUBREQUESTS)) {
        batchCommitError = "Insufficient subrequest budget to commit post-FCM checkpoints.";
        return { ok: false, abortedForConflict: false, committedLastUid: null };
      }
      const postCommitRes = await firestoreClient.commitWrites(postCommitWrites);
      if (!postCommitRes.ok) {
        batchCommitError = postCommitRes.error || `Post-FCM checkpoint :commit HTTP ${postCommitRes.status}`;
        logEvent(
          "error",
          "post_fcm_commit_failed",
          { campaignId, writeCount: postCommitWrites.length, error: batchCommitError },
          logger
        );
        // NOTE: Because Pre-FCM Intent Commit persisted inFlightTokenIds before sendFcm ran,
        // a future recovery will conservatively avoid duplicate FCM sends for these tokens.
        return { ok: false, abortedForConflict: false, committedLastUid: null };
      }
    }

    // Step 4: Separate best-effort invalid token cleanup commit (never risks rolling back inbox checkpoints
    // and never erodes the 2-subrequest finalization reserve).
    if (tokenDeleteWrites.length > 0 && tracker.canSpend(1, FINALIZATION_RESERVE_SUBREQUESTS)) {
      const deleteRes = await firestoreClient.commitWrites(tokenDeleteWrites);
      if (deleteRes.ok) {
        totalInvalidTokensCleaned += tokenDeleteWrites.length;
      } else {
        logEvent(
          "warn",
          "invalid_token_cleanup_failed",
          { campaignId, deleteCount: tokenDeleteWrites.length, error: deleteRes.error },
          logger
        );
      }
    }

    return { ok: true, committedLastUid: lastCompletedUid, abortedForConflict: false };
  }

  try {
    // 5. Paginated recipient scan & micro-batched FCM dispatch strictly honoring subrequest budget.
    let keepScanning = true;
    while (keepScanning) {
      // Need 2 subrequests for listUsersPage + :batchGet while preserving FINALIZATION_RESERVE_SUBREQUESTS (2).
      if (!tracker.canSpend(2, FINALIZATION_RESERVE_SUBREQUESTS)) {
        hasMore = true;
        nextCursorPageToken = currentPageToken;
        nextCursorLastUid = resumeAfterUid;
        break;
      }

      const pageRes = await firestoreClient.listUsersPage({
        pageSize: USERS_PAGE_SIZE,
        pageToken: currentPageToken,
      });

      if (!pageRes.ok) {
        fatalScanError = pageRes.error || `Firestore /users list HTTP ${pageRes.status}`;
        logEvent(
          "error",
          "users_list_failed",
          { campaignId, error: fatalScanError, retryable: Boolean(pageRes.retryable) },
          logger
        );
        break;
      }

      const pageUsers = sliceUsersAfterUid(pageRes.users, resumeAfterUid);
      const preEligible = [];
      for (const user of pageUsers) {
        if (!user?.id || seenUids.has(user.id)) continue;
        seenUids.add(user.id);
        if (isUserPreEligibleForCampaign(user, campaign)) {
          preEligible.push(user);
        }
      }

      let batchLookup = { found: new Map(), missing: new Set() };
      if (preEligible.length > 0) {
        const paths = [];
        for (const u of preEligible) {
          paths.push(`users/${encodeURIComponent(u.id)}/notification_settings/preferences`);
          paths.push(`users/${encodeURIComponent(u.id)}/notifications/${encodeURIComponent(campaign.id)}`);
        }
        const bgRes = await firestoreClient.batchGetDocuments(paths);
        if (!bgRes.ok) {
          fatalScanError = bgRes.error || `Firestore :batchGet HTTP ${bgRes.status}`;
          logEvent(
            "error",
            "batch_get_failed",
            { campaignId, error: fatalScanError, retryable: Boolean(bgRes.retryable) },
            logger
          );
          break;
        }
        batchLookup = bgRes;
      }

      let pausedMidPage = false;
      let lastCompletedUidInPage = resumeAfterUid;
      let currentMicroBatch = [];
      let plannedFcmInMicroBatch = 0;

      async function flushCurrentMicroBatch() {
        if (currentMicroBatch.length === 0) return { ok: true };
        const toRun = currentMicroBatch;
        currentMicroBatch = [];
        plannedFcmInMicroBatch = 0;
        const res = await executeMicroBatch(toRun);
        if (res.ok && res.committedLastUid) {
          lastCompletedUidInPage = res.committedLastUid;
        }
        return res;
      }

      for (const user of preEligible) {
        const settingsPath = `users/${encodeURIComponent(user.id)}/notification_settings/preferences`;
        const inboxPath = `users/${encodeURIComponent(user.id)}/notifications/${encodeURIComponent(campaign.id)}`;

        const rawSettings = batchLookup.found.get(settingsPath)?.data || null;
        if (!isUserEligibleForCampaign(user, campaign, rawSettings)) {
          if (currentMicroBatch.length === 0) {
            lastCompletedUidInPage = user.id;
          }
          continue;
        }

        const existingInbox = batchLookup.found.get(inboxPath)?.data || null;
        const alreadySentTokenIds = parseTokenIdSet(existingInbox?.sentTokenIds);
        const priorInFlightTokenIds = parseTokenIdSet(existingInbox?.inFlightTokenIds);
        const priorUncertainTokenIds = parseTokenIdSet(existingInbox?.uncertainTokenIds);
        const priorRetryableTokenIds = parseTokenIdSet(existingInbox?.retryableFailedTokenIds);

        // Conservative anti-duplicate policy:
        // Any token left in inFlightTokenIds from a crashed/interrupted invocation is NEVER blindly resent.
        const combinedUncertainTokenIds = new Set([...priorUncertainTokenIds, ...priorInFlightTokenIds]);
        let newlyUncertainCount = 0;
        for (const tid of priorInFlightTokenIds) {
          if (!priorUncertainTokenIds.has(tid)) {
            newlyUncertainCount += 1;
          }
        }

        // Skip already-ACCEPTED recipients (zero FCM calls; reconcile counters on fresh retry).
        if (
          existingInbox &&
          existingInbox.pushDispatchStatus === "ACCEPTED" &&
          priorInFlightTokenIds.size === 0
        ) {
          if (!resumingCursor) {
            totalTargetUsers += 1;
            totalInboxWritten += 1;
            totalFcmAccepted += Math.max(1, alreadySentTokenIds.size);
          }
          if (currentMicroBatch.length === 0) {
            lastCompletedUidInPage = user.id;
          }
          continue;
        }

        // Check budget before calling listActiveUserFcmTokens(user.id):
        // Must have room for:
        //   1 (this user's token list) + 1 (pre-FCM commit) + (plannedFcmInMicroBatch + 1) + 1 (post-FCM commit)
        //   while strictly keeping FINALIZATION_RESERVE_SUBREQUESTS (2) untouched!
        const neededWithThisUser = 1 + 1 + (plannedFcmInMicroBatch + 1) + 1;
        if (!tracker.canSpend(neededWithThisUser, FINALIZATION_RESERVE_SUBREQUESTS)) {
          // Execute any already-assembled micro-batch first (already proven to fit within budget).
          if (currentMicroBatch.length > 0) {
            const flushRes = await flushCurrentMicroBatch();
            if (!flushRes.ok) {
              if (flushRes.abortedForConflict) {
                hasMore = true;
                nextCursorPageToken = currentPageToken;
                nextCursorLastUid = lastCompletedUidInPage;
              }
              pausedMidPage = true;
              break;
            }
          }
          // Re-check whether this user fits now in a fresh micro-batch of size 1.
          if (!tracker.canSpend(4, FINALIZATION_RESERVE_SUBREQUESTS)) {
            hasMore = true;
            nextCursorPageToken = currentPageToken;
            nextCursorLastUid = lastCompletedUidInPage;
            pausedMidPage = true;
            break;
          }
        }

        const tokenLookup = await firestoreClient.listActiveUserFcmTokens(user.id);
        let tokensToSendNow = [];
        let isTruncatedUser = false;
        let preDispatchStatus = "NO_TOKENS";

        if (!tokenLookup.ok) {
          preDispatchStatus = alreadySentTokenIds.size > 0 ? "PARTIAL" : "FAILED";
        } else {
          // Exclude already-sent tokens AND uncertain/in-flight tokens so duplicates are prevented.
          const excludedTokenIds = new Set([...alreadySentTokenIds, ...combinedUncertainTokenIds]);
          const unsentTokens = deduplicateFcmTokens(
            tokenLookup.tokens,
            excludedTokenIds,
            seenGlobalTokens
          );

          if (unsentTokens.length === 0) {
            if (combinedUncertainTokenIds.size > 0) {
              preDispatchStatus = alreadySentTokenIds.size > 0 ? "PARTIAL" : "UNCERTAIN";
            } else if (alreadySentTokenIds.size > 0) {
              preDispatchStatus = "ACCEPTED";
            } else {
              preDispatchStatus = "NO_TOKENS";
            }
          } else {
            // Compute exact remaining FCM slots while keeping 1 preCommit + 1 postCommit + FINALIZATION_RESERVE (2).
            const maxAvailableForFcm = Math.max(
              0,
              tracker.remaining(FINALIZATION_RESERVE_SUBREQUESTS) - 2 - plannedFcmInMicroBatch
            );
            tokensToSendNow = unsentTokens.slice(0, maxAvailableForFcm);
            isTruncatedUser = tokensToSendNow.length < unsentTokens.length;
            preDispatchStatus = "DISPATCHING";
          }
        }

        currentMicroBatch.push({
          user,
          inboxPath,
          existingInbox,
          alreadySentTokenIds,
          retryableFailedTokenIds: priorRetryableTokenIds,
          uncertainTokenIds: combinedUncertainTokenIds,
          newlyUncertainCount:
            newlyUncertainCount +
            (!resumingCursor && priorInFlightTokenIds.size === 0 ? priorUncertainTokenIds.size : 0),
          tokensToSendNow,
          isTruncatedUser,
          preDispatchStatus,
          tokenLookupFailed: !tokenLookup.ok,
          tokenLookupRetryable: Boolean(tokenLookup.retryable),
          tokenLookupError: !tokenLookup.ok
            ? `Token lookup failed for recipient: ${tokenLookup.error}`
            : null,
        });
        plannedFcmInMicroBatch += tokensToSendNow.length;

        const shouldFlushNow =
          isTruncatedUser ||
          currentMicroBatch.length >= MICRO_BATCH_MAX_USERS ||
          !tracker.canSpend(1 + 1 + (plannedFcmInMicroBatch + 1) + 1, FINALIZATION_RESERVE_SUBREQUESTS);

        if (shouldFlushNow) {
          const flushRes = await flushCurrentMicroBatch();
          if (!flushRes.ok) {
            if (flushRes.abortedForConflict || flushRes.budgetExhaustedBeforeSend) {
              hasMore = true;
              nextCursorPageToken = currentPageToken;
              nextCursorLastUid = lastCompletedUidInPage;
            }
            pausedMidPage = true;
            break;
          }
          if (isTruncatedUser) {
            // Pause at the previous completed UID so this user is revisited for its remaining tokens.
            hasMore = true;
            nextCursorPageToken = currentPageToken;
            nextCursorLastUid = lastCompletedUidInPage;
            pausedMidPage = true;
            break;
          }
        }
      }

      // Flush any trailing entries assembled on this page before advancing to next page.
      if (!pausedMidPage && currentMicroBatch.length > 0) {
        const flushRes = await flushCurrentMicroBatch();
        if (!flushRes.ok) {
          if (flushRes.abortedForConflict || flushRes.budgetExhaustedBeforeSend) {
            hasMore = true;
            nextCursorPageToken = currentPageToken;
            nextCursorLastUid = lastCompletedUidInPage;
          }
          pausedMidPage = true;
        }
      }

      if (pausedMidPage || batchCommitError) {
        break;
      }

      if (pageRes.nextPageToken) {
        currentPageToken = pageRes.nextPageToken;
        resumeAfterUid = null;
      } else {
        keepScanning = false;
      }
    }
  } catch (unexpectedErr) {
    fatalScanError = sanitizeError(unexpectedErr, 260) || "Unexpected error during campaign dispatch";
    logEvent("error", "campaign_dispatch_exception", { campaignId, error: fatalScanError }, logger);
  }

  // 6. Compute authoritative final campaign status & delivery outcome.
  const finishNowIso = new Date(nowMs()).toISOString();
  let finalStatus;
  let deliveryOutcome;
  let finalError = null;
  let processedAtField = null;

  if (fatalScanError) {
    finalStatus = totalFcmAccepted > 0 ? CAMPAIGN_STATUS.PARTIAL_FAILURE : CAMPAIGN_STATUS.FAILED;
    deliveryOutcome = "RECIPIENT_SCAN_FAILED";
    finalError = sanitizeError(fatalScanError, 450);
    hasMore = false;
    nextCursorPageToken = null;
    nextCursorLastUid = null;
    processedAtField = firestoreTimestamp(finishNowIso);
  } else if (hasMore) {
    // BLOCKER 1 FIX: Android v1.2 clean continuation contract!
    // Persist QUEUED (or PARTIAL_FAILURE if errors/uncertainty occurred) + BATCH_CONTINUATION_REQUIRED
    // and return HTTP 200 with hasMore: true, completed: false.
    const hasBatchIssues =
      totalFcmFailed > 0 ||
      tokenLookupFailures > 0 ||
      totalFcmUncertain > 0 ||
      Boolean(batchCommitError);
    finalStatus = hasBatchIssues ? CAMPAIGN_STATUS.PARTIAL_FAILURE : CAMPAIGN_STATUS.QUEUED;
    deliveryOutcome = "BATCH_CONTINUATION_REQUIRED";
    finalError = batchCommitError
      ? sanitizeError(batchCommitError, 450)
      : lastRecipientError
        ? sanitizeError(lastRecipientError, 450)
        : null;
    processedAtField = null;
  } else {
    nextCursorPageToken = null;
    nextCursorLastUid = null;
    processedAtField = firestoreTimestamp(finishNowIso);

    if (batchCommitError) {
      finalStatus = totalFcmAccepted > 0 ? CAMPAIGN_STATUS.PARTIAL_FAILURE : CAMPAIGN_STATUS.FAILED;
      deliveryOutcome = "INBOX_COMMIT_FAILED";
      finalError = sanitizeError(batchCommitError, 450);
    } else if (totalTargetUsers === 0) {
      finalStatus = CAMPAIGN_STATUS.FAILED;
      deliveryOutcome = "NO_ELIGIBLE_RECIPIENTS";
      finalError = "No active eligible recipients matched campaign targeting and preferences.";
    } else if (tokenLookupFailures > 0) {
      finalStatus = totalFcmAccepted > 0 ? CAMPAIGN_STATUS.PARTIAL_FAILURE : CAMPAIGN_STATUS.FAILED;
      deliveryOutcome = "TOKEN_LOOKUP_FAILED";
      finalError = sanitizeError(
        lastRecipientError || `Token lookup failed for ${tokenLookupFailures} recipient(s).`,
        450
      );
    } else if (totalFcmUncertain > 0) {
      finalStatus = totalFcmAccepted > 0 ? CAMPAIGN_STATUS.PARTIAL_FAILURE : CAMPAIGN_STATUS.FAILED;
      deliveryOutcome = "UNCERTAIN_OUTCOME";
      finalError =
        `${totalFcmUncertain} token(s) had uncertain delivery state from a prior interrupted attempt ` +
        "and were conservatively skipped to prevent duplicate notifications.";
    } else if (totalFcmAccepted === 0 && totalFcmFailed === 0) {
      finalStatus = CAMPAIGN_STATUS.PARTIAL_FAILURE;
      deliveryOutcome = "NO_ACTIVE_TOKENS";
      finalError = "Inbox notifications saved, but no active FCM tokens were registered for eligible recipients.";
    } else if (totalFcmAccepted === 0 && totalFcmFailed > 0) {
      finalStatus = CAMPAIGN_STATUS.FAILED;
      deliveryOutcome = "FCM_ALL_FAILED";
      finalError = sanitizeError(lastRecipientError || "FCM rejected all send attempts.", 450);
    } else if (totalFcmAccepted > 0 && totalFcmFailed > 0) {
      finalStatus = CAMPAIGN_STATUS.PARTIAL_FAILURE;
      deliveryOutcome = "FCM_PARTIAL_ACCEPTED";
      finalError = sanitizeError(
        lastRecipientError || `FCM accepted ${totalFcmAccepted} message(s), failed ${totalFcmFailed}.`,
        450
      );
    } else {
      finalStatus = CAMPAIGN_STATUS.ACCEPTED_BY_FCM;
      deliveryOutcome = "FCM_ACCEPTED";
      finalError = null;
    }
  }

  // Reconcile counters cleanly (non-negative integers, consistent totals).
  const reconciledCounts = {
    targetUserCount: Math.max(0, totalTargetUsers),
    inboxWrittenCount: Math.max(0, totalInboxWritten),
    fcmAcceptedCount: Math.max(0, totalFcmAccepted),
    fcmFailedCount: Math.max(0, totalFcmFailed),
    fcmPermanentFailedCount: Math.max(0, totalFcmPermanentFailed),
    fcmTransientFailedCount: Math.max(0, totalFcmTransientFailed),
    fcmUncertainCount: Math.max(0, totalFcmUncertain),
    invalidTokensCleanedCount: Math.max(0, totalInvalidTokensCleaned),
    attemptCount: nextAttemptCount,
    batchCount: nextBatchCount,
  };

  // 7. Persist final campaign state in Firestore with strict response.ok verification
  // and bounded 1-retry for transient finalization failures. Never touch `createdAt`.
  const finalPatchFields = {
    status: finalStatus,
    batchInFlight: false,
    deliveryOutcome,
    ...reconciledCounts,
    hasMoreRecipients: Boolean(hasMore),
    continuationPageToken: hasMore ? nextCursorPageToken : null,
    continuationLastUid: hasMore ? nextCursorLastUid : null,
    lastError: finalError,
    updatedAt: firestoreTimestamp(finishNowIso),
    processedAt: processedAtField,
    workerVersion: WORKER_VERSION,
  };

  const finalPatch = await firestoreClient.patchDocument(campaignPath, finalPatchFields, {
    retryOnceOnTransient: true,
  });

  if (!finalPatch.ok) {
    // CRITICAL RELIABILITY RULE: NEVER return HTTP 200 when Firestore finalization fails!
    const failureHttpStatus = finalPatch.retryable ? 503 : 502;
    logEvent(
      "error",
      "campaign_finalization_failed",
      {
        campaignId,
        intendedStatus: finalStatus,
        firestoreHttpStatus: finalPatch.status,
        attempts: finalPatch.attempts,
        retryable: Boolean(finalPatch.retryable),
        error: finalPatch.error,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
      },
      logger
    );

    return {
      httpStatus: failureHttpStatus,
      body: {
        ok: false,
        completed: false,
        hasMore: Boolean(hasMore),
        deduplicated: false,
        finalizationFailed: true,
        retryable: Boolean(finalPatch.retryable),
        campaignId: campaign.id,
        intendedStatus: finalStatus,
        status: CAMPAIGN_STATUS.PROCESSING,
        deliveryOutcome: "FINALIZATION_WRITE_FAILED",
        ...reconciledCounts,
        nextCursor: {
          pageToken: hasMore ? nextCursorPageToken : null,
          lastProcessedUid: hasMore ? nextCursorLastUid : null,
        },
        code: "FINALIZATION_PERSISTENCE_FAILED",
        error: `Failed to persist final campaign status in Firestore: ${finalPatch.error}`,
        workerVersion: WORKER_VERSION,
        subrequestsUsed: tracker.used,
        subrequestBudget: tracker.limit,
        subrequestBreakdown: tracker.breakdown,
      },
    };
  }

  const updatedCampaign = {
    ...campaign,
    ...reconciledCounts,
    status: finalStatus,
    deliveryOutcome,
    hasMoreRecipients: Boolean(hasMore),
    continuationPageToken: hasMore ? nextCursorPageToken : null,
    continuationLastUid: hasMore ? nextCursorLastUid : null,
    lastError: finalError,
    updatedAt: finishNowIso,
    processedAt: hasMore ? null : finishNowIso,
  };

  const responseMessage = buildHonestStatusMessage({
    finalStatus,
    deliveryOutcome,
    hasMore,
    reconciledCounts,
    finalError,
    retry,
    adminUid: adminUser?.uid,
  });

  logEvent(
    finalStatus === CAMPAIGN_STATUS.FAILED ? "warn" : "info",
    "campaign_batch_persisted",
    {
      campaignId: campaign.id,
      status: finalStatus,
      deliveryOutcome,
      hasMore: Boolean(hasMore),
      targetUserCount: reconciledCounts.targetUserCount,
      fcmAcceptedCount: reconciledCounts.fcmAcceptedCount,
      fcmFailedCount: reconciledCounts.fcmFailedCount,
      fcmUncertainCount: reconciledCounts.fcmUncertainCount,
      invalidTokensCleanedCount: reconciledCounts.invalidTokensCleanedCount,
      batchCount: reconciledCounts.batchCount,
      subrequestsUsed: tracker.used,
      subrequestBudget: tracker.limit,
    },
    logger
  );

  // HTTP 200 for both completed campaigns AND clean continuation batches (matching Android v1.2).
  // HTTP 202 is reserved strictly for genuine active-processing contention / deduplication above.
  return {
    httpStatus: 200,
    body: buildDispatchResponseBody({
      ok: hasMore ? true : finalStatus !== CAMPAIGN_STATUS.FAILED,
      completed: !hasMore,
      hasMore: Boolean(hasMore),
      deduplicated: false,
      campaign: updatedCampaign,
      message: responseMessage,
      tracker,
    }),
  };
}

function buildHonestStatusMessage({ finalStatus, deliveryOutcome, hasMore, reconciledCounts, finalError }) {
  if (hasMore) {
    return (
      `Batch ${reconciledCounts.batchCount} processed safely within budget ` +
      `(${reconciledCounts.fcmAcceptedCount} accepted by FCM so far); continuation required for remaining recipients.`
    );
  }
  if (finalStatus === CAMPAIGN_STATUS.ACCEPTED_BY_FCM) {
    return (
      `Accepted by FCM for ${reconciledCounts.fcmAcceptedCount} token(s) across ` +
      `${reconciledCounts.targetUserCount} eligible recipient(s). ` +
      "Note: FCM acceptance does not guarantee offline device delivery."
    );
  }
  if (finalError) {
    return finalError;
  }
  return `Campaign completed with status ${finalStatus} (${deliveryOutcome}).`;
}

function buildDispatchResponseBody({
  ok,
  completed,
  hasMore,
  deduplicated,
  campaign,
  message,
  tracker,
}) {
  return {
    ok: Boolean(ok),
    completed: Boolean(completed),
    hasMore: Boolean(hasMore),
    deduplicated: Boolean(deduplicated),
    workerVersion: WORKER_VERSION,
    campaignId: campaign.id,
    status: campaign.status,
    deliveryOutcome: campaign.deliveryOutcome,
    targetUserCount: campaign.targetUserCount,
    inboxWrittenCount: campaign.inboxWrittenCount,
    fcmAcceptedCount: campaign.fcmAcceptedCount,
    fcmFailedCount: campaign.fcmFailedCount,
    fcmPermanentFailedCount: campaign.fcmPermanentFailedCount || 0,
    fcmTransientFailedCount: campaign.fcmTransientFailedCount || 0,
    fcmUncertainCount: campaign.fcmUncertainCount || 0,
    invalidTokensCleanedCount: campaign.invalidTokensCleanedCount,
    attemptCount: campaign.attemptCount,
    batchCount: campaign.batchCount,
    nextCursor: {
      pageToken: hasMore ? campaign.continuationPageToken : null,
      lastProcessedUid: hasMore ? campaign.continuationLastUid : null,
    },
    createdAt: campaign.createdAt,
    updatedAt: campaign.updatedAt,
    processedAt: campaign.processedAt,
    message,
    subrequestsUsed: tracker.used,
    subrequestBudget: tracker.limit,
    subrequestBreakdown: tracker.breakdown,
  };
}
