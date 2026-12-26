/**
 * Nursing Library Push Notification Worker V4 — FCM HTTP v1 Delivery Client
 *
 * Pure Web Standards JavaScript (Cloudflare Workers runtime compatible).
 * - Maps categories to exact Android NotificationChannel IDs
 * - Populates deep-link & account-safety `data` fields matching NursingFirebaseMessagingService
 * - Distinguishes FCM acceptance from end-device delivery (honest semantics)
 * - Classifies permanent/invalid registration tokens vs retryable transient failures
 */

import {
  CATEGORY_TO_DEEP_LINK_ROUTE,
  CATEGORY_TO_RESOURCE_TYPE,
  normalizeActionUrl,
  sanitizeError,
} from "./validation.js";

export const CATEGORY_TO_ANDROID_CHANNEL = Object.freeze({
  NEW_BOOK: "nursing_books_v2",
  NEW_SYLLABUS: "nursing_syllabus_v2",
  NEW_RESEARCH_PAPER: "nursing_research_v2",
  NEW_PYQ_PAPER: "nursing_pyq_v2",
  ANNOUNCEMENT: "nursing_announcements",
});

export function getAndroidChannelId(category) {
  return CATEGORY_TO_ANDROID_CHANNEL[category] || "nursing_announcements";
}

/**
 * Builds an FCM HTTP v1 message payload compatible with NursingFirebaseMessagingService.kt.
 * All `data` values are strictly strings as required by FCM HTTP v1.
 */
export function buildFcmV1Message({ token, campaign, targetUid }) {
  const channelId = getAndroidChannelId(campaign.category);
  const resourceType = campaign.resourceType || CATEGORY_TO_RESOURCE_TYPE[campaign.category] || "ANNOUNCEMENT";
  const deepLinkRoute = CATEGORY_TO_DEEP_LINK_ROUTE[campaign.category] || "notifications";
  const safeActionUrl = normalizeActionUrl(campaign.actionUrl);

  const data = {
    campaignId: String(campaign.id),
    notificationId: String(campaign.id),
    category: String(campaign.category || "ANNOUNCEMENT"),
    resourceType: String(resourceType),
    deepLinkRoute: String(deepLinkRoute),
    contentId: String(campaign.contentId || ""),
    contentTitle: String(campaign.contentTitle || ""),
    universityId: String(campaign.universityId || ""),
    targetUid: String(targetUid || ""),
    title: String(campaign.title || ""),
    body: String(campaign.body || ""),
  };
  if (safeActionUrl) {
    data.actionUrl = safeActionUrl;
  }

  return {
    message: {
      token,
      notification: {
        title: String(campaign.title || "Nursing Library"),
        body: String(campaign.body || ""),
      },
      android: {
        priority: "high",
        notification: {
          channel_id: channelId,
          tag: String(campaign.id),
        },
      },
      data,
    },
  };
}

/**
 * Classifies an FCM HTTP v1 error response into permanent vs retryable and
 * whether the registration token should be deleted from Firestore.
 */
export function classifyFcmError(httpStatus, errorJson, fallbackText = "") {
  const fcmError = errorJson?.error || {};
  const details = Array.isArray(fcmError.details) ? fcmError.details : [];
  const fcmErrorCode = details.find((d) => typeof d?.errorCode === "string")?.errorCode || "";
  const statusCode = String(fcmError.status || "").toUpperCase();
  const rawMessage = String(fcmError.message || fallbackText || `FCM HTTP ${httpStatus}`);
  const lowerMsg = rawMessage.toLowerCase();

  // Permanent invalid/unregistered token -> safe to delete from /fcm_tokens
  const isUnregistered =
    fcmErrorCode === "UNREGISTERED" ||
    statusCode === "NOT_FOUND" ||
    httpStatus === 404;

  const isInvalidTokenArg =
    (fcmErrorCode === "INVALID_ARGUMENT" || statusCode === "INVALID_ARGUMENT" || httpStatus === 400) &&
    (lowerMsg.includes("not a valid fcm registration token") ||
      lowerMsg.includes("registration token") ||
      lowerMsg.includes("invalid registration"));

  if (isUnregistered || isInvalidTokenArg) {
    return {
      accepted: false,
      permanent: true,
      retryable: false,
      shouldDeleteToken: true,
      errorCode: fcmErrorCode || statusCode || `HTTP_${httpStatus}`,
      errorMessage: sanitizeError(rawMessage, 220),
    };
  }

  // Transient/retryable FCM service or quota errors -> DO NOT delete token
  const isTransient =
    fcmErrorCode === "UNAVAILABLE" ||
    fcmErrorCode === "INTERNAL" ||
    fcmErrorCode === "QUOTA_EXCEEDED" ||
    statusCode === "UNAVAILABLE" ||
    statusCode === "INTERNAL" ||
    statusCode === "RESOURCE_EXHAUSTED" ||
    httpStatus === 408 ||
    httpStatus === 429 ||
    (httpStatus >= 500 && httpStatus <= 599);

  if (isTransient) {
    return {
      accepted: false,
      permanent: false,
      retryable: true,
      shouldDeleteToken: false,
      errorCode: fcmErrorCode || statusCode || `HTTP_${httpStatus}`,
      errorMessage: sanitizeError(rawMessage, 220),
    };
  }

  // Sender/auth/project mismatch or other permanent non-token errors -> DO NOT delete token
  return {
    accepted: false,
    permanent: true,
    retryable: false,
    shouldDeleteToken: false,
    errorCode: fcmErrorCode || statusCode || `HTTP_${httpStatus}`,
    errorMessage: sanitizeError(rawMessage, 220),
  };
}

/**
 * Sends one FCM HTTP v1 notification message.
 * Note: HTTP 200 confirms acceptance by FCM only — not guaranteed end-device delivery.
 */
export async function sendFcmV1Notification({
  projectId,
  accessToken,
  token,
  campaign,
  targetUid,
  fetchImpl = fetch,
  subrequestTracker,
}) {
  const effectiveFetch = subrequestTracker
    ? subrequestTracker.wrapFetch(fetchImpl)
    : fetchImpl;

  const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`;
  const payload = buildFcmV1Message({ token, campaign, targetUid });

  let resp;
  try {
    resp = await effectiveFetch(endpoint, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    });
  } catch (err) {
    return {
      accepted: false,
      permanent: false,
      retryable: true,
      shouldDeleteToken: false,
      errorCode: "NETWORK_ERROR",
      errorMessage: sanitizeError(err, 220) || "Network error contacting FCM",
    };
  }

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

  if (resp.ok) {
    return {
      accepted: true,
      permanent: false,
      retryable: false,
      shouldDeleteToken: false,
      fcmMessageName: typeof json?.name === "string" ? json.name : null,
    };
  }

  return classifyFcmError(resp.status, json, bodyText);
}
