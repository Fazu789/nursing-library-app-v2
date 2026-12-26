# Nursing Library — Free-Tier Push Notification Worker (FCM HTTP v1)

This Cloudflare Worker dispatches **Firebase Cloud Messaging (FCM) HTTP v1** push notifications and writes deterministic per-user inbox records (`/users/{uid}/notifications/{campaignId}`) for Firebase project **`nursing-library-79f9f`** without requiring a paid Firebase Blaze upgrade.

## Free-Tier Architecture
- **Firebase Spark Plan (Free)**: Authentication, Cloud Firestore, Firebase Cloud Messaging (HTTP v1 API).
- **Cloudflare Workers Free Tier**: 100,000 requests/day free, zero npm dependencies, native WebCrypto RS256 verification and Google Service Account OAuth2 token minting.

## Security Guarantees
1. Verifies the caller's Firebase Auth ID Token (RS256 against Google JWKs for `nursing-library-79f9f`).
2. Confirms in Cloud Firestore `/users/{uid}` that the caller is an active verified `ADMIN`.
3. Enforces audience, semester (`1..8`), teacher subscription, and per-user notification preferences server-side.
4. Writes deterministic inbox documents (`/users/{uid}/notifications/{campaignId}`) using atomic create (`409` deduplicates automatically).
5. Automatically deletes `UNREGISTERED` / invalid FCM tokens from `/users/{uid}/fcm_tokens/{tokenId}`.
6. Never embeds credentials in Android code or Git.

## Deployment Steps
1. Install Cloudflare Wrangler CLI (if not installed):
   ```bash
   npm install -g wrangler
   wrangler login
   ```
2. In Firebase Console (`nursing-library-79f9f`), open **Project Settings → Service accounts → Generate new private key** (JSON).
   Ensure the service account has Cloud Firestore access and Firebase Cloud Messaging API access (the default Firebase Admin SDK service account includes both).
3. Set the encrypted secret in Cloudflare Workers:
   ```bash
   cd push-notification-worker
   wrangler secret put FIREBASE_SERVICE_ACCOUNT_JSON < path/to/service-account.json
   ```
4. Deploy the Worker:
   ```bash
   wrangler deploy
   ```
5. Copy the deployed HTTPS Worker URL (for example, `https://nursing-library-push-notifications.<your-subdomain>.workers.dev/dispatch-campaign`) into `FirebaseConfig.PUSH_NOTIFICATION_DISPATCH_ENDPOINT` in `app/src/main/java/com/example/data/FirebaseConfig.kt` and rebuild the Android APK.

## Local Unit Tests
```bash
cd push-notification-worker
npm test
```
