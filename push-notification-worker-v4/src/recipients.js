/**
 * Nursing Library Push Notification Worker V4 — Recipient Targeting & Deduplication
 *
 * Pure Web Standards JavaScript (Cloudflare Workers runtime compatible).
 * Mirrors Android `NotificationTargetingEngine` rules on the server:
 * - Excludes inactive users and non-recipient roles (Admins do not receive student/teacher fan-out)
 * - Normalizes student semester values (`1..8`)
 * - Supports ALL_USERS and SEMESTER_WISE targeting
 * - Enforces user masterEnabled, category opt-outs, and teacher subscribedSemesters
 * - Deduplicates users across pages and FCM tokens by both tokenId and raw token value
 */

import { normalizeSemesterValue, normalizeSemesters } from "./validation.js";

export function normalizeUserRole(rawRole) {
  const normalized = String(rawRole || "").trim().toUpperCase();
  if (normalized === "STUDENT") return "STUDENT";
  if (
    normalized === "TEACHER" ||
    normalized === "TEACHER/EDUCATOR" ||
    normalized === "EDUCATOR"
  ) {
    return "TEACHER";
  }
  if (normalized === "ADMIN" || normalized === "ADMINISTRATOR") {
    return "ADMIN";
  }
  return "UNKNOWN";
}

export function normalizeUserNotificationSettings(rawSettings) {
  const s = rawSettings && typeof rawSettings === "object" ? rawSettings : {};
  return {
    masterEnabled: s.masterEnabled !== false,
    booksEnabled: s.booksEnabled !== false,
    syllabusEnabled: s.syllabusEnabled !== false,
    researchPapersEnabled: s.researchPapersEnabled !== false,
    previousYearPapersEnabled: s.previousYearPapersEnabled !== false,
    announcementsEnabled: s.announcementsEnabled !== false,
    subscribedSemesters: normalizeSemesters(s.subscribedSemesters || []),
  };
}

export function isCategoryEnabledInSettings(category, settings) {
  if (!settings.masterEnabled) return false;
  switch (category) {
    case "NEW_BOOK":
      return settings.booksEnabled;
    case "NEW_SYLLABUS":
      return settings.syllabusEnabled;
    case "NEW_RESEARCH_PAPER":
      return settings.researchPapersEnabled;
    case "NEW_PYQ_PAPER":
      return settings.previousYearPapersEnabled;
    case "ANNOUNCEMENT":
      return settings.announcementsEnabled;
    default:
      return true;
  }
}

/**
 * Coarse pre-filter using only the /users/{uid} profile before fetching
 * per-user notification_settings and inbox checkpoints.
 */
export function isUserPreEligibleForCampaign(user, campaign) {
  if (!user || typeof user !== "object" || !user.id) return false;
  if (user.isActive === false) return false;

  const role = normalizeUserRole(user.role);
  if (role !== "STUDENT" && role !== "TEACHER") {
    return false;
  }

  const targetSemesters = normalizeSemesters(campaign.targetSemesters || []);
  const audienceType = String(campaign.audienceType || "").trim().toUpperCase();
  const targetMode = String(campaign.targetMode || "").trim().toUpperCase();

  if (audienceType === "STUDENTS_ONLY") {
    if (role !== "STUDENT") return false;
    if (targetMode === "SEMESTER_WISE" && targetSemesters.length > 0) {
      const userSem = normalizeSemesterValue(user.semesterOrYear);
      return userSem !== null && targetSemesters.includes(userSem);
    }
    return true;
  }

  if (audienceType === "TEACHERS_ONLY") {
    return role === "TEACHER";
  }

  if (audienceType === "SELECTED_SEMESTER_STUDENTS") {
    if (role !== "STUDENT") return false;
    if (targetSemesters.length === 0) return false;
    const userSem = normalizeSemesterValue(user.semesterOrYear);
    return userSem !== null && targetSemesters.includes(userSem);
  }

  if (
    audienceType === "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS" ||
    (targetMode === "SEMESTER_WISE" && targetSemesters.length > 0)
  ) {
    if (targetSemesters.length === 0) return false;
    if (role === "STUDENT") {
      const userSem = normalizeSemesterValue(user.semesterOrYear);
      return userSem !== null && targetSemesters.includes(userSem);
    }
    // Teachers are further checked against settings.subscribedSemesters in isUserEligibleForCampaign
    return role === "TEACHER";
  }

  // ALL_USERS / ALL_STUDENTS_AND_TEACHERS
  return true;
}

/**
 * Full server-side recipient eligibility check incorporating user notification settings.
 */
export function isUserEligibleForCampaign(user, campaign, rawSettings) {
  if (!isUserPreEligibleForCampaign(user, campaign)) {
    return false;
  }

  const settings = normalizeUserNotificationSettings(rawSettings);
  if (!isCategoryEnabledInSettings(campaign.category, settings)) {
    return false;
  }

  const role = normalizeUserRole(user.role);
  const targetSemesters = normalizeSemesters(campaign.targetSemesters || []);
  const audienceType = String(campaign.audienceType || "").trim().toUpperCase();
  const targetMode = String(campaign.targetMode || "").trim().toUpperCase();

  const isSemesterScoped =
    audienceType === "SELECTED_SEMESTER_STUDENTS" ||
    audienceType === "SELECTED_SEMESTER_STUDENTS_AND_TEACHERS" ||
    (targetMode === "SEMESTER_WISE" && targetSemesters.length > 0);

  if (role === "TEACHER" && isSemesterScoped && targetSemesters.length > 0) {
    // Empty subscribedSemesters means teacher subscribes to all semesters (parity with Android).
    if (settings.subscribedSemesters.length > 0) {
      const hasOverlap = settings.subscribedSemesters.some((sem) =>
        targetSemesters.includes(sem)
      );
      if (!hasOverlap) return false;
    }
  }

  return true;
}

/**
 * Slices a page of users after `lastProcessedUid` to resume cleanly mid-page
 * without reprocessing earlier users in the same Firestore page.
 */
export function sliceUsersAfterUid(users, lastProcessedUid) {
  if (!Array.isArray(users) || users.length === 0) return [];
  if (!lastProcessedUid) return users;
  const idx = users.findIndex((u) => u && u.id === lastProcessedUid);
  if (idx === -1) {
    return users;
  }
  return users.slice(idx + 1);
}

/**
 * Deduplicates active FCM tokens for a recipient by both `tokenId` and raw `token` string,
 * and filters out tokens already accepted in prior retries or earlier in the same batch.
 */
export function deduplicateFcmTokens(
  tokens,
  alreadySentTokenIds = new Set(),
  seenGlobalTokens = new Set()
) {
  if (!Array.isArray(tokens) || tokens.length === 0) return [];
  const seenLocalTokenIds = new Set();
  const seenLocalTokenStrings = new Set();
  const deduped = [];

  for (const item of tokens) {
    if (!item || typeof item !== "object") continue;
    const tokenId = typeof item.tokenId === "string" ? item.tokenId.trim() : "";
    const token = typeof item.token === "string" ? item.token.trim() : "";
    if (!tokenId || token.length < 20) continue;
    if (alreadySentTokenIds.has(tokenId)) continue;
    if (seenLocalTokenIds.has(tokenId)) continue;
    if (seenLocalTokenStrings.has(token)) continue;
    if (seenGlobalTokens.has(token)) continue;

    seenLocalTokenIds.add(tokenId);
    seenLocalTokenStrings.add(token);
    deduped.push({
      tokenId,
      token,
      platform: item.platform || "ANDROID",
      docName: item.docName || null,
    });
  }

  return deduped;
}
