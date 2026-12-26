/**
 * Nursing Library Push Notification Worker V4 — Entrypoint & HTTP Router
 *
 * Pure Web Standards JavaScript (Cloudflare Workers runtime compatible).
 * Independent replacement worker (`nursing-library-push-v4`) designed to run
 * alongside the existing production worker without touching it.
 *
 * Endpoints:
 * - GET  /health           -> Service metadata only (zero secrets)
 * - POST /dispatch-campaign -> Verified active Admin only; bounded FCM dispatch
 * - GET  /campaign-status   -> Verified active Admin only; authoritative status & counts
 */

import {
  createAuthCache,
  extractBearerToken,
  getGoogleAccessToken,
  isWorkerConfigured,
  parseServiceAccount,
  verifyAuthoritativeAdmin,
  verifyFirebaseIdToken,
} from "./auth.js";
import { dispatchCampaign, getCampaignStatus } from "./campaigns.js";
import { sendFcmV1Notification } from "./fcm.js";
import {
  createFirestoreClient,
  createSubrequestTracker,
  resolveSubrequestBudget,
} from "./firestore.js";
import {
  extractCampaignStatusId,
  logEvent,
  readJsonBodyWithLimit,
  sanitizeError,
  validateDispatchRequestBody,
  WORKER_SERVICE_NAME,
  WORKER_VERSION,
} from "./validation.js";

const BASE_SECURITY_HEADERS = Object.freeze({
  "Content-Type": "application/json; charset=utf-8",
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "no-referrer",
});

function jsonResponse(payload, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      ...BASE_SECURITY_HEADERS,
      ...extraHeaders,
    },
  });
}

/**
 * Factory allowing clean dependency injection for isolated unit tests while
 * defaulting to standard Cloudflare Workers Web APIs in production.
 */
export function createPushWorkerV4({
  fetchImpl = (...args) => fetch(...args),
  cryptoImpl = crypto,
  nowMs = () => Date.now(),
  sleepImpl,
  logger = console,
  authCache = createAuthCache(),
} = {}) {
  async function authenticateActiveAdmin(request, env, tracker) {
    const idToken = extractBearerToken(request);
    if (!idToken) {
      return {
        ok: false,
        response: jsonResponse(
          {
            ok: false,
            code: "UNAUTHORIZED",
            error: "Missing or malformed Authorization Bearer token.",
            workerVersion: WORKER_VERSION,
          },
          401
        ),
      };
    }

    let serviceAccount;
    try {
      serviceAccount = parseServiceAccount(env);
    } catch (configErr) {
      logEvent("error", "worker_misconfigured", { error: sanitizeError(configErr, 180) }, logger);
      return {
        ok: false,
        response: jsonResponse(
          {
            ok: false,
            code: "WORKER_NOT_CONFIGURED",
            error: "Push notification worker credentials are not properly configured.",
            workerVersion: WORKER_VERSION,
          },
          500
        ),
      };
    }

    const trackedFetch = tracker.wrapFetch(fetchImpl);

    const tokenResult = await verifyFirebaseIdToken(idToken, serviceAccount.projectId, {
      fetchImpl: trackedFetch,
      cryptoImpl,
      nowMs,
      cache: authCache,
    });
    if (!tokenResult.ok) {
      return {
        ok: false,
        response: jsonResponse(
          {
            ok: false,
            code: tokenResult.status === 503 ? "AUTH_VERIFICATION_UNAVAILABLE" : "UNAUTHORIZED",
            retryable: Boolean(tokenResult.retryable),
            error: tokenResult.error,
            workerVersion: WORKER_VERSION,
          },
          tokenResult.status || 401
        ),
      };
    }

    let googleAccessToken;
    try {
      googleAccessToken = await getGoogleAccessToken(serviceAccount, {
        fetchImpl: trackedFetch,
        cryptoImpl,
        nowMs,
        cache: authCache,
      });
    } catch (oauthErr) {
      logEvent(
        "error",
        "google_oauth_failed",
        { error: sanitizeError(oauthErr, 180) },
        logger
      );
      return {
        ok: false,
        response: jsonResponse(
          {
            ok: false,
            retryable: true,
            code: "SERVICE_AUTH_FAILED",
            error: "Unable to authenticate backend service account.",
            workerVersion: WORKER_VERSION,
          },
          503
        ),
      };
    }

    const firestoreClient = createFirestoreClient({
      projectId: serviceAccount.projectId,
      accessToken: googleAccessToken,
      fetchImpl: trackedFetch,
      subrequestTracker: tracker,
      sleepImpl,
    });

    const adminCheck = await verifyAuthoritativeAdmin(tokenResult.uid, firestoreClient);
    if (!adminCheck.ok) {
      return {
        ok: false,
        response: jsonResponse(
          {
            ok: false,
            code: adminCheck.status === 403 ? "FORBIDDEN" : "ADMIN_VERIFICATION_FAILED",
            retryable: Boolean(adminCheck.retryable),
            error: adminCheck.error,
            workerVersion: WORKER_VERSION,
          },
          adminCheck.status || 403
        ),
      };
    }

    return {
      ok: true,
      adminUser: adminCheck,
      serviceAccount,
      googleAccessToken,
      firestoreClient,
    };
  }

  return {
    async fetch(request, env = {}) {
      try {
        const url = new URL(request.url);
        const pathname = url.pathname.replace(/\/+$/, "") || "/";
        const method = request.method.toUpperCase();

        // 1. GET /health (and GET /) — zero secrets exposed.
        if (pathname === "/health" || pathname === "/") {
          if (method !== "GET") {
            return jsonResponse(
              {
                ok: false,
                code: "METHOD_NOT_ALLOWED",
                error: "Method not allowed. Use GET /health.",
                workerVersion: WORKER_VERSION,
              },
              405,
              { Allow: "GET" }
            );
          }

          return jsonResponse(
            {
              ok: true,
              status: "healthy",
              service: WORKER_SERVICE_NAME,
              version: WORKER_VERSION,
              project: String(env?.FIREBASE_PROJECT_ID || "nursing-library-79f9f"),
              configured: isWorkerConfigured(env),
              endpoints: ["/health", "/dispatch-campaign", "/campaign-status"],
              subrequestBudget: resolveSubrequestBudget(env),
              timestamp: new Date(nowMs()).toISOString(),
            },
            200
          );
        }

        // 2. POST /dispatch-campaign
        if (pathname === "/dispatch-campaign") {
          if (method !== "POST") {
            return jsonResponse(
              {
                ok: false,
                code: "METHOD_NOT_ALLOWED",
                error: "Method not allowed. Use POST /dispatch-campaign.",
                workerVersion: WORKER_VERSION,
              },
              405,
              { Allow: "POST" }
            );
          }

          const tracker = createSubrequestTracker(resolveSubrequestBudget(env));
          const auth = await authenticateActiveAdmin(request, env, tracker);
          if (!auth.ok) {
            return auth.response;
          }

          const parsedBody = await readJsonBodyWithLimit(request);
          if (!parsedBody.ok) {
            return jsonResponse(
              {
                ok: false,
                code: "INVALID_REQUEST",
                error: parsedBody.error,
                workerVersion: WORKER_VERSION,
              },
              parsedBody.status
            );
          }

          const validated = validateDispatchRequestBody(parsedBody.body);
          if (!validated.ok) {
            return jsonResponse(
              {
                ok: false,
                code: "INVALID_REQUEST",
                error: validated.error,
                workerVersion: WORKER_VERSION,
              },
              400
            );
          }

          const result = await dispatchCampaign({
            campaignId: validated.value.campaignId,
            retry: validated.value.retry,
            adminUser: auth.adminUser,
            firestoreClient: auth.firestoreClient,
            sendFcm: ({ token, campaign, targetUid }) =>
              sendFcmV1Notification({
                projectId: auth.serviceAccount.projectId,
                accessToken: auth.googleAccessToken,
                token,
                campaign,
                targetUid,
                fetchImpl,
                subrequestTracker: tracker,
              }),
            nowMs,
            logger,
          });

          return jsonResponse(result.body, result.httpStatus);
        }

        // 3. GET /campaign-status (?campaignId=... or /campaign-status/<id>)
        if (pathname === "/campaign-status" || pathname.startsWith("/campaign-status/")) {
          if (method !== "GET") {
            return jsonResponse(
              {
                ok: false,
                code: "METHOD_NOT_ALLOWED",
                error: "Method not allowed. Use GET /campaign-status?campaignId=<id>.",
                workerVersion: WORKER_VERSION,
              },
              405,
              { Allow: "GET" }
            );
          }

          const tracker = createSubrequestTracker(resolveSubrequestBudget(env));
          const auth = await authenticateActiveAdmin(request, env, tracker);
          if (!auth.ok) {
            return auth.response;
          }

          const extracted = extractCampaignStatusId(url);
          if (!extracted.ok) {
            return jsonResponse(
              {
                ok: false,
                code: "INVALID_REQUEST",
                error: extracted.error,
                workerVersion: WORKER_VERSION,
              },
              400
            );
          }

          const result = await getCampaignStatus({
            campaignId: extracted.campaignId,
            firestoreClient: auth.firestoreClient,
            nowMs,
          });

          return jsonResponse(result.body, result.httpStatus);
        }

        return jsonResponse(
          {
            ok: false,
            code: "NOT_FOUND",
            error: "Endpoint not found.",
            workerVersion: WORKER_VERSION,
          },
          404
        );
      } catch (err) {
        logEvent(
          "error",
          "unhandled_worker_error",
          { error: sanitizeError(err, 220) },
          logger
        );
        return jsonResponse(
          {
            ok: false,
            code: "INTERNAL_ERROR",
            retryable: true,
            error: "An unexpected internal error occurred.",
            workerVersion: WORKER_VERSION,
          },
          500
        );
      }
    },
  };
}

export default createPushWorkerV4();
