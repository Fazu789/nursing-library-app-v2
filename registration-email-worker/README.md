# Nursing Library — Registration Email Notification Worker

Free-tier, server-side Gmail notification worker for **new Student and Teacher registrations** in the **Nursing Library** Android application.

- **Firebase Project:** `nursing-library-79f9f` (**Spark / Free Plan** — no Blaze upgrade required)
- **Admin Notification Recipient:** Configured via `ADMIN_EMAIL_RECIPIENT` (required Wrangler secret/variable)
- **Server Compute:** Cloudflare Workers Free Tier (100,000 requests/day)
- **Email Provider:** Brevo Free Tier (300 emails/day, supports single verified Gmail sender without a custom domain) or Resend Free Tier (3,000 emails/month with a verified domain)

## Security Architecture

1. **Zero secrets in the Android APK or repository.** The Android app only calls the public Worker HTTPS URL with the newly registered user's short-lived Firebase ID Token (`Authorization: Bearer <idToken>`).
2. **Cryptographic Firebase ID Token verification.** The Worker validates the RS256 signature against Google's official public JWKs (`securetoken@system.gserviceaccount.com`), `aud`, `iss`, and `exp`.
3. **Authoritative Firestore verification.** The Worker reads `/users/{uid}` directly from Cloud Firestore (never trusting client-submitted profile fields) and verifies the account is active and has role `STUDENT` or `TEACHER`.
4. **At-most-once delivery & safe retries.** Uses deterministic Firestore document `/admin_notifications/reg_{uid}` with atomic creation (`documentId=reg_{uid}`) and optimistic concurrency locks (`currentDocument.updateTime`) for retrying `FAILED` deliveries without ever sending duplicate emails for `DELIVERED` UIDs.
5. **Strict Firestore security rules preserved.** `/admin_notifications` remains `allow read: if isAdmin(); allow write: if false;` for all clients.

## Administrator Setup Steps

### 1. Create a Free Brevo Account & Verify Sender
1. Sign up for a free account at [https://www.brevo.com](https://www.brevo.com) (Free plan: 300 transactional emails/day).
2. Under **Senders, Domains & Dedicated IPs -> Senders**, add and verify your sender email address (for example, `<admin-email>` or your institutional email).
3. Under **SMTP & API -> API Keys**, generate a new **API Key** (`xkeysib-...`).

*(Optional alternative: if you own a custom domain and prefer Resend, set `EMAIL_PROVIDER = "resend"` in `wrangler.toml`, verify your domain in Resend, and generate a Resend API key `re_...`.)*

### 2. Generate a Firebase Service Account Key (Free on Spark Plan)
1. Open [Firebase Console](https://console.firebase.google.com) -> Project **nursing-library-79f9f** -> **Project Settings** -> **Service accounts**.
2. Click **Generate new private key** and download the JSON file.
3. Keep this file private — **never commit it to Git or place it inside `app/`**.

### 3. Deploy the Cloudflare Worker (Free Tier)
```bash
cd registration-email-worker
npx wrangler login

# Configure encrypted Worker secrets (stored only in Cloudflare's encrypted secret store)
npx wrangler secret put ADMIN_EMAIL_RECIPIENT
npx wrangler secret put EMAIL_API_KEY
npx wrangler secret put EMAIL_FROM_ADDRESS
npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_JSON

# Deploy the Worker
npx wrangler deploy
```

Note the deployed HTTPS URL printed by Wrangler, e.g.:
`https://nursing-library-registration-email.<your-subdomain>.workers.dev`

Verify health:
```bash
curl https://nursing-library-registration-email.<your-subdomain>.workers.dev/health
```
Confirm `"configured": true` in the JSON response.

### 4. Configure the Public Worker URL in Android
Update `REGISTRATION_NOTIFICATION_ENDPOINT` in:
`app/src/main/java/com/example/data/FirebaseConfig.kt`
```kotlin
const val REGISTRATION_NOTIFICATION_ENDPOINT: String =
  "https://nursing-library-registration-email.<your-subdomain>.workers.dev/notify-registration"
```
*(This URL is public and contains no secrets; unauthorized requests are rejected with HTTP 401 by the Worker.)*

### 5. Run a Live End-to-End Verification
1. Build and install the Android app.
2. Register a brand-new test Student or Teacher account.
3. Confirm one email arrives at your configured `ADMIN_EMAIL_RECIPIENT` address containing Name, Email, Role, Course, Semester/Year, Institution, and Registration Date/Time (and zero passwords or tokens).
4. Confirm `/admin_notifications/reg_<uid>` in Cloud Firestore shows `status: "DELIVERED"`.

## Running Local Worker Unit Tests
```bash
npm test
```
