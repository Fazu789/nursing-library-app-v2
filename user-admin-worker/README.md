# Nursing Library — User Admin Worker (Free Tier)

Standalone Cloudflare Worker that handles privileged Firebase Authentication operations for the **Nursing Library** Android app on the **free Firebase Spark Plan** (no Blaze plan required).

> This worker is completely separate from `push-notification-worker/`. Do not deploy or embed any service-account keys inside the Android app.

## Endpoints

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/health` | Health check (`configured` boolean only, never exposes secrets) |
| `POST` | `/admin/users/set-status` | Verifies active `ADMIN` ID token, blocks self-disable & Admin-target disable, updates Firebase Auth `disabled` + revokes refresh tokens on disable, and syncs Firestore `/users/{uid}.isActive`. |
| `POST` | `/admin/users/delete` | Verifies active `ADMIN` ID token, blocks self-delete & Admin-target delete, disables Auth first, deletes private subcollections (`notifications`, `fcm_tokens`, `notification_settings`), deletes Firebase Auth account, and deletes `/users/{uid}`. Shared educational collections are never touched. |

## Required Secret (Set via Wrangler CLI — Never Commit)

```bash
cd user-admin-worker
wrangler secret put FIREBASE_SERVICE_ACCOUNT_JSON
wrangler deploy
```

After deploying, set the deployed HTTPS base URL in `app/src/main/java/com/example/data/admin/UserAdminBackendClient.kt` (`DEFAULT_USER_ADMIN_WORKER_URL`) or inject via your build pipeline.

## Local Tests

```bash
node --test test/worker.test.mjs
```
