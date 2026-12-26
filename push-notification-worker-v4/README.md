# Nursing Library Push Notification Worker V4 (`nursing-library-push-v4`)

Independent replacement Cloudflare Worker for the **Nursing Library** Android application (`com.aistudio.nursinglibrary.qjxv`, Firebase project `nursing-library-79f9f`, Firebase Spark Free Plan).

This Worker is designed to run alongside the existing production Worker without modifying production code, Android configuration, Firestore rules, or historical campaigns until explicitly approved and cut over.

---

## 1. Architecture Overview

Pure Web Standards JavaScript (`fetch`, `crypto.subtle`, `Request`, `Response`, `URL`) with zero Node-only runtime dependencies, modularized under `src/`:

| Module | Responsibility |
| --- | --- |
| `src/index.js` | HTTP router (`GET /health`, `POST /dispatch-campaign`, `GET /campaign-status`), request guards, security headers, top-level error boundary. |
| `src/auth.js` | Firebase Auth ID token RS256 JWKS verification, authoritative Firestore `/users/{uid}` active `ADMIN` verification, Google OAuth2 Service Account JWT-bearer token minting with caching. |
| `src/validation.js` | Strict input/body/campaignId validation, semester normalization (`1..8`), automatic resource publication eligibility guard (`BOOK`, `PREVIOUS_YEAR_PAPER`, `SYLLABUS`, `RESEARCH_PAPER`), secret redaction, structured JSON logging. |
| `src/firestore.js` | Firestore REST client with strict `response.ok` checking, bounded 1-retry for transient finalization PATCH, `:batchGet`, `:commit`, pagination, and Cloudflare Free Tier subrequest budget tracking (`< 50` subrequests/invocation). |
| `src/campaigns.js` | Campaign lifecycle state machine (`QUEUED -> PROCESSING -> ACCEPTED_BY_FCM / PARTIAL_FAILURE / FAILED`), optimistic `currentDocument.updateTime` lock, `batchInFlight` concurrency guard, 90-second stale `PROCESSING` recovery, idempotent publication campaign creation helper, cursor continuation, strictly verified final status persistence. |
| `src/recipients.js` | Server-side recipient targeting & notification preference engine matching Android `NotificationTargetingEngine`, semester normalization, teacher `subscribedSemesters`, cross-page user deduplication, and token deduplication (`tokenId` + raw `token`). |
| `src/fcm.js` | FCM HTTP v1 sender, Android notification channel mapping (`nursing_books_v2`, `nursing_pyq_v2`, `nursing_syllabus_v2`, `nursing_research_v2`, `nursing_announcements`), deep-link `data` payload + `targetUid`, permanent vs transient failure classification, and invalid/unregistered token detection. |

---

## 2. API Endpoints

### `GET /health`
- **Auth:** Public (read-only health check; returns zero secrets or credentials).
- **Response (`200 OK`):** Service name, `version: "v4"`, Firebase project ID, `configured` boolean, endpoint list, configured `subrequestBudget`, and ISO timestamp.

### `POST /dispatch-campaign`
- **Auth:** `Authorization: Bearer <Firebase_ID_Token>` verified via Google JWKS + authoritative Firestore `/users/{uid}` check (`role in ['ADMIN', 'Administrator']` and `isActive === true`).
- **Request Body (JSON, max 16 KB):**
  ```json
  {
    "campaignId": "pub_pyq_sem1_anatomy_2025",
    "retry": false
  }
  ```
- **Responses:**
  - `200 OK` (completed): Campaign finished (`ACCEPTED_BY_FCM`, `PARTIAL_FAILURE`, or `FAILED` — persisted in Firestore) or deduplicated (`ACCEPTED_BY_FCM`).
  - `200 OK` (clean batch continuation — Android v1.2 compatible): `hasMore: true`, `completed: false`, `status: "QUEUED"` (or `"PARTIAL_FAILURE"` if errors/uncertainty occurred), `deliveryOutcome: "BATCH_CONTINUATION_REQUIRED"`, and `nextCursor`.
  - `202 Accepted` (contention only): Reserved exclusively for genuine active `PROCESSING` locks (`< 90s`, including legacy campaigns lacking `batchInFlight`) or concurrent `currentDocument.updateTime` lock races (`409`/`412`).
  - `400 Bad Request`: Invalid JSON or invalid `campaignId`.
  - `401 Unauthorized`: Missing, malformed, expired, or invalid Firebase ID token.
  - `403 Forbidden`: Authenticated user is not an active Administrator in Firestore.
  - `404 Not Found`: Campaign document does not exist in Firestore.
  - `502 Bad Gateway` / `503 Service Unavailable`: Upstream Firestore error or failed final campaign status persistence (Worker **never** returns HTTP 200 when Firestore final status write fails).

### `GET /campaign-status`
- **Auth:** Same verified active Administrator requirement as `POST /dispatch-campaign`.
- **Query / Path:** `GET /campaign-status?campaignId=<id>` or `GET /campaign-status/<id>`.
- **Responses:** `200 OK` with authoritative status, delivery outcome, counters, timestamps (`createdAt`, `updatedAt`, `processedAt`), cursor state, `isStaleProcessing`, and `workerVersion`; `404` if missing; `401`/`403` on auth failures.

---

## 3. Firestore Compatibility & Crash-Recovery Uncertainty Policy

Compatible with existing `nursing-library-79f9f` collections and `firestore.rules`:
- `/users/{uid}` (read-only: `role`, `isActive`, `semesterOrYear`, `fullName`)
- `/users/{uid}/fcm_tokens/{tokenId}` (read + separate best-effort invalid/unregistered token cleanup via `:commit`)
- `/users/{uid}/notification_settings/preferences` (read via `:batchGet`)
- `/users/{uid}/notifications/{campaignId}` (pre-FCM intent commit + prompt post-FCM checkpoint fields: `pushDispatchStatus`, `sentTokenIds`, `inFlightTokenIds`, `retryableFailedTokenIds`, `uncertainTokenIds`, `lastPushAttemptAt`)
- `/notification_campaigns/{campaignId}` (preserves `createdAt` untouched for Admin Campaign History descending ordering; writes existing fields plus additive telemetry `workerVersion`, `batchInFlight`, `fcmPermanentFailedCount`, `fcmTransientFailedCount`, `fcmUncertainCount`)

### Firestore + FCM Uncertainty Window (Conservative Policy)
Cloud Firestore and FCM HTTP v1 cannot participate in a single cross-service atomic transaction. V4 minimizes and handles the remaining uncertainty window conservatively:
1. Before sending any FCM message in a micro-batch (up to 4 users), V4 commits inbox intent and `inFlightTokenIds` to Firestore. If this pre-FCM commit fails (or conflicts), zero FCM messages are sent.
2. After FCM calls complete, V4 promptly commits post-FCM outcomes via `updateMask` (moving confirmed accepts to `sentTokenIds`, confirmed transient failures to `retryableFailedTokenIds`, and clearing `inFlightTokenIds`).
3. **Remaining uncertainty window:** If the Worker crashes or the post-FCM `:commit` fails after FCM accepts a message, `inFlightTokenIds` remains set in Firestore. On recovery, V4 **never blindly resends** tokens found in `inFlightTokenIds` — it moves them to `uncertainTokenIds` and marks the campaign `PARTIAL_FAILURE`/`FAILED` with `deliveryOutcome: "UNCERTAIN_OUTCOME"` (prioritizing duplicate prevention without falsely claiming `ACCEPTED_BY_FCM`). Confirmed transient failures remain retryable.

### Cloudflare Free Tier Subrequest Accounting
- Every external `fetch` — Firebase JWKS, Google OAuth2 token exchange, Firestore REST, and FCM HTTP v1 — is routed through one shared `subrequestTracker.wrapFetch(...)`.
- Default budget is `40` (hard-capped at `44` max), always preserving a mandatory `>= 6`-subrequest margin below the Cloudflare Workers Free Plan 50-subrequest limit plus a `2`-subrequest finalization reserve (1 primary final `PATCH` + 1 bounded transient retry) that is never spent on recipient scans or flushes.

---

## 4. Required Secrets (Names Only)

Configure via Wrangler secrets **only when approved for deployment**:
- `FIREBASE_SERVICE_ACCOUNT_JSON` (Service Account JSON for `nursing-library-79f9f` with Firestore + FCM HTTP v1 permissions)

Non-secret configuration in `wrangler.toml`:
- `FIREBASE_PROJECT_ID = "nursing-library-79f9f"`
- `MAX_SUBREQUESTS_PER_INVOCATION = "40"`

---

## 5. Running Isolated Unit Tests

Tests run completely offline with mocked JWKS, Google OAuth, Firestore REST, and FCM HTTP v1 (zero real Firebase/FCM calls):

```bash
cd push-notification-worker-v4
npm test
```

---

## 6. Future Deployment Preparation (Do Not Execute Until Approved)

1. Review and approve Step 1 architecture and test results.
2. Deploy `nursing-library-push-v4` to its own `*.workers.dev` URL:
   ```bash
   cd push-notification-worker-v4
   npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_JSON
   npx wrangler deploy
   ```
3. Verify `GET https://<v4-worker-url>/health` returns `"version": "v4"` and `"configured": true`.
4. Test `GET /campaign-status` and `POST /dispatch-campaign` against a single test campaign before updating the Android app's Worker base URL in a subsequent step.
