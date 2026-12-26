import test from "node:test";
import assert from "node:assert/strict";
import { handleRequest, resetCachesForTest } from "../src/index.js";

function makeFirestoreUser(uid, role, isActive) {
  return {
    name: `projects/nursing-library-79f9f/databases/(default)/documents/users/${uid}`,
    fields: {
      id: { stringValue: uid },
      role: { stringValue: role },
      isActive: { booleanValue: isActive },
      email: { stringValue: `${uid}@example.com` }
    }
  };
}

function makeSubcollectionDocs(uid, subcollection, count) {
  return Array.from({ length: count }, (_, i) => ({
    name: `projects/nursing-library-79f9f/databases/(default)/documents/users/${uid}/${subcollection}/doc_${i}`
  }));
}

function makeFakeFetch({
  users = {},
  subcollections = {},
  failOn = null,
  skipActualCommitDelete = false
} = {}) {
  const calls = [];
  const impl = async (url, init = {}) => {
    const method = (init.method || "GET").toUpperCase();
    const bodyText = typeof init.body === "string" ? init.body : "";
    const callIndex = calls.length;
    calls.push({ url, method, body: bodyText });

    if (failOn) {
      const custom = failOn(url, method, bodyText, callIndex);
      if (custom instanceof Response) {
        return custom;
      }
      if (custom === true) {
        return new Response(JSON.stringify({ error: { message: "SIMULATED_FAILURE" } }), { status: 500 });
      }
    }

    // Firestore REST batch :commit delete
    if (url.includes("/documents:commit") && method === "POST") {
      const parsed = JSON.parse(bodyText || "{}");
      const writes = Array.isArray(parsed.writes) ? parsed.writes : [];
      const writeResults = [];
      for (const write of writes) {
        const target = write?.delete;
        if (target && !skipActualCommitDelete) {
          for (const key of Object.keys(subcollections)) {
            subcollections[key] = (subcollections[key] || []).filter((d) => d.name !== target);
          }
        }
        writeResults.push({ updateTime: "2026-12-25T00:00:00Z" });
      }
      return new Response(JSON.stringify({ writeResults }), { status: 200 });
    }

    // Firestore user document GET / PATCH / DELETE
    const userDocMatch = url.match(/\/documents\/users\/([^/?]+)(?:\?.*)?$/);
    if (userDocMatch) {
      const uid = decodeURIComponent(userDocMatch[1]);
      if (method === "GET") {
        const u = users[uid];
        return u ? new Response(JSON.stringify(u), { status: 200 }) : new Response("Not found", { status: 404 });
      }
      if (method === "PATCH") {
        if (!users[uid]) return new Response("Not found", { status: 404 });
        const parsed = JSON.parse(bodyText);
        users[uid].fields.isActive = parsed.fields.isActive;
        return new Response(JSON.stringify(users[uid]), { status: 200 });
      }
      if (method === "DELETE") {
        if (!users[uid]) return new Response("Not found", { status: 404 });
        delete users[uid];
        return new Response("{}", { status: 200 });
      }
    }

    // Subcollection list (respects pageSize query parameter)
    const subListMatch = url.match(/\/documents\/users\/([^/]+)\/([^/?]+)(?:\?(.*))?$/);
    if (subListMatch && method === "GET") {
      const key = `${decodeURIComponent(subListMatch[1])}/${subListMatch[2]}`;
      const params = new URLSearchParams(subListMatch[3] || "");
      const pageSize = Number(params.get("pageSize") || 100);
      const allDocs = subcollections[key] || [];
      const page = allDocs.slice(0, pageSize);
      return new Response(
        JSON.stringify({
          documents: page,
          ...(allDocs.length > pageSize ? { nextPageToken: "has_more" } : {})
        }),
        { status: 200 }
      );
    }

    // Identity Toolkit accounts:update / accounts:delete
    if (url.includes("/accounts:update") && method === "POST") {
      return new Response(JSON.stringify({ localId: JSON.parse(bodyText).localId }), { status: 200 });
    }
    if (url.includes("/accounts:delete") && method === "POST") {
      return new Response(JSON.stringify({}), { status: 200 });
    }

    return new Response(`Unhandled mock: ${method} ${url}`, { status: 404 });
  };
  return { impl, calls };
}

function makeDeps(fakeFetch, callerUid = "admin_1", tokenOk = true, extra = {}) {
  return {
    fetch: fakeFetch.impl,
    getAccessToken: async () => "mock-service-access-token",
    verifyIdToken: async () =>
      tokenOk ? { ok: true, uid: callerUid } : { ok: false, status: 401, error: "Invalid token." },
    ...extra
  };
}

test("GET /health reports status without exposing secrets", async () => {
  resetCachesForTest();
  const res = await handleRequest(
    new Request("https://user-admin.example.com/health", { method: "GET" }),
    { FIREBASE_PROJECT_ID: "nursing-library-79f9f", FIREBASE_SERVICE_ACCOUNT_JSON: "secret" }
  );
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.status, "healthy");
  assert.equal(json.configured, true);
  assert.equal(JSON.stringify(json).includes("secret"), false);
});

test("rejects non-admin and inactive-admin callers", async () => {
  const users = {
    student_1: makeFirestoreUser("student_1", "STUDENT", true),
    admin_inactive: makeFirestoreUser("admin_inactive", "ADMIN", false),
    student_2: makeFirestoreUser("student_2", "STUDENT", true)
  };
  const fake = makeFakeFetch({ users });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  const r1 = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/set-status", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_2", enabled: false })
    }),
    env,
    makeDeps(fake, "student_1")
  );
  assert.equal(r1.status, 403);

  const r2 = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/set-status", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_2", enabled: false })
    }),
    env,
    makeDeps(fake, "admin_inactive")
  );
  assert.equal(r2.status, 403);
});

test("blocks self-disable, self-enable, self-delete, and ADMIN/Administrator enable/disable/delete", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    admin_2: makeFirestoreUser("admin_2", "ADMIN", true),
    admin_disabled: makeFirestoreUser("admin_disabled", "Administrator", false)
  };
  const fake = makeFakeFetch({ users });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };
  const deps = makeDeps(fake, "admin_1");

  const requests = [
    ["/admin/users/set-status", { targetUid: "admin_1", enabled: false }],
    ["/admin/users/set-status", { targetUid: "admin_1", enabled: true }],
    ["/admin/users/delete", { targetUid: "admin_1", confirmPermanentDelete: true }],
    ["/admin/users/set-status", { targetUid: "admin_2", enabled: false }],
    ["/admin/users/set-status", { targetUid: "admin_disabled", enabled: true }],
    ["/admin/users/set-status", { targetUid: "admin_disabled", enabled: false }],
    ["/admin/users/delete", { targetUid: "admin_2", confirmPermanentDelete: true }],
    ["/admin/users/delete", { targetUid: "admin_disabled", confirmPermanentDelete: true }]
  ];

  for (const [path, body] of requests) {
    const res = await handleRequest(
      new Request(`https://user-admin.example.com${path}`, {
        method: "POST",
        headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
        body: JSON.stringify(body)
      }),
      env,
      deps
    );
    assert.equal(res.status, 403, `Expected 403 for ${path} ${JSON.stringify(body)}`);
  }
  assert.equal(users.admin_disabled.fields.isActive.booleanValue, false);
  assert.ok(users.admin_1);
  assert.ok(users.admin_2);
});

test("disables and re-enables student account in both Auth and Firestore", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_2: makeFirestoreUser("student_2", "STUDENT", true)
  };
  const fake = makeFakeFetch({ users });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };
  const deps = makeDeps(fake, "admin_1");

  const disableRes = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/set-status", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_2", enabled: false })
    }),
    env,
    deps
  );
  assert.equal(disableRes.status, 200);
  const disableJson = await disableRes.json();
  assert.equal(disableJson.authDisabled, true);
  assert.equal(disableJson.tokensRevoked, true);
  assert.equal(users.student_2.fields.isActive.booleanValue, false);

  const enableRes = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/set-status", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_2", enabled: true })
    }),
    env,
    deps
  );
  assert.equal(enableRes.status, 200);
  assert.equal(users.student_2.fields.isActive.booleanValue, true);
});

test("rolls back Auth change and reports failure when Firestore PATCH fails", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_rb: makeFirestoreUser("student_rb", "STUDENT", true)
  };
  const fake = makeFakeFetch({
    users,
    failOn: (url, method) => method === "PATCH" && url.includes("student_rb")
  });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  const res = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/set-status", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_rb", enabled: false })
    }),
    env,
    makeDeps(fake, "admin_1")
  );
  assert.equal(res.status, 502);
  const json = await res.json();
  assert.equal(json.success, false);
  assert.equal(json.rollbackAttempted, true);
  assert.equal(json.rollbackSucceeded, true);
  assert.equal(users.student_rb.fields.isActive.booleanValue, true);
});

test("batches deletion of 472 private docs well under Cloudflare Free Tier subrequest limit", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_bulk: makeFirestoreUser("student_bulk", "STUDENT", true)
  };
  const subcollections = {
    "student_bulk/notifications": makeSubcollectionDocs("student_bulk", "notifications", 350),
    "student_bulk/fcm_tokens": makeSubcollectionDocs("student_bulk", "fcm_tokens", 120),
    "student_bulk/notification_settings": makeSubcollectionDocs("student_bulk", "notification_settings", 2)
  };
  const fake = makeFakeFetch({ users, subcollections });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  const res = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/delete", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_bulk", confirmPermanentDelete: true })
    }),
    env,
    makeDeps(fake, "admin_1")
  );
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.success, true);
  assert.equal(json.authDeleted, true);
  assert.equal(json.profileDeleted, true);
  assert.equal(json.deletedSubcollectionDocs, 472);
  assert.equal(json.sharedResourcesUntouched, true);
  assert.ok(json.subrequestsUsed < 20, `Expected <20 subrequests with :commit batching, got ${json.subrequestsUsed}`);
  assert.equal(subcollections["student_bulk/notifications"].length, 0);
  assert.equal(subcollections["student_bulk/fcm_tokens"].length, 0);
  assert.equal(subcollections["student_bulk/notification_settings"].length, 0);
  assert.equal(users.student_bulk, undefined);
  assert.equal(
    fake.calls.some((c) => c.url.includes("/books") || c.url.includes("/research_papers") || c.url.includes("/syllabus")),
    false
  );
});

test("retries transient batch :commit 503 failure once and completes deletion", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_retry: makeFirestoreUser("student_retry", "STUDENT", true)
  };
  const subcollections = {
    "student_retry/notifications": makeSubcollectionDocs("student_retry", "notifications", 5)
  };
  let commitAttempts = 0;
  const fake = makeFakeFetch({
    users,
    subcollections,
    failOn: (url) => {
      if (url.includes("/documents:commit")) {
        commitAttempts += 1;
        if (commitAttempts === 1) {
          return new Response(JSON.stringify({ error: { message: "UNAVAILABLE" } }), { status: 503 });
        }
      }
      return false;
    }
  });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  const res = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/delete", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_retry", confirmPermanentDelete: true })
    }),
    env,
    makeDeps(fake, "admin_1")
  );
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.success, true);
  assert.equal(commitAttempts, 2);
  assert.equal(json.deletedSubcollectionDocs, 5);
  assert.equal(users.student_retry, undefined);
});

test("pauses safely within subrequest budget and completes cleanly on retry", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_pause: makeFirestoreUser("student_pause", "STUDENT", true)
  };
  const subcollections = {
    "student_pause/notifications": makeSubcollectionDocs("student_pause", "notifications", 650),
    "student_pause/fcm_tokens": makeSubcollectionDocs("student_pause", "fcm_tokens", 2)
  };
  const fake = makeFakeFetch({ users, subcollections });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  // Tight budget forces pause before all 300-doc batches finish
  const firstRes = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/delete", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_pause", confirmPermanentDelete: true })
    }),
    env,
    makeDeps(fake, "admin_1", true, { maxSubrequests: 9 })
  );
  assert.equal(firstRes.status, 503);
  const firstJson = await firstRes.json();
  assert.equal(firstJson.success, false);
  assert.equal(firstJson.incomplete, true);
  assert.equal(firstJson.hasMore, true);
  assert.equal(firstJson.retryable, true);
  assert.equal(firstJson.authDeleted, false);
  assert.equal(firstJson.profileDeleted, false);
  assert.ok(firstJson.deletedSubcollectionDocs > 0);
  assert.ok(users.student_pause, "Profile must remain intact when subcollection deletion pauses");

  // Retrying with normal budget finishes remaining docs, Auth user, and profile
  const secondRes = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/delete", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_pause", confirmPermanentDelete: true })
    }),
    env,
    makeDeps(fake, "admin_1")
  );
  assert.equal(secondRes.status, 200);
  const secondJson = await secondRes.json();
  assert.equal(secondJson.success, true);
  assert.equal(secondJson.authDeleted, true);
  assert.equal(secondJson.profileDeleted, true);
  assert.equal(firstJson.deletedSubcollectionDocs + secondJson.deletedSubcollectionDocs, 652);
  assert.equal(users.student_pause, undefined);
});

test("refuses unexpected document paths outside target user's private subcollection", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_bad: makeFirestoreUser("student_bad", "STUDENT", true)
  };
  const subcollections = {
    "student_bad/notifications": [
      { name: "projects/nursing-library-79f9f/databases/(default)/documents/books/shared_book_1" }
    ]
  };
  const fake = makeFakeFetch({ users, subcollections });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  const res = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/delete", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_bad", confirmPermanentDelete: true })
    }),
    env,
    makeDeps(fake, "admin_1")
  );
  assert.equal(res.status, 502);
  const json = await res.json();
  assert.equal(json.success, false);
  assert.equal(json.incomplete, true);
  assert.equal(fake.calls.some((c) => c.url.includes("/documents:commit")), false);
  assert.ok(users.student_bad);
});

test("aborts cleanly if subcollection deletion stalls instead of looping indefinitely", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_stall: makeFirestoreUser("student_stall", "STUDENT", true)
  };
  const subcollections = {
    "student_stall/notifications": makeSubcollectionDocs("student_stall", "notifications", 2)
  };
  const fake = makeFakeFetch({ users, subcollections, skipActualCommitDelete: true });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  const res = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/delete", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_stall", confirmPermanentDelete: true })
    }),
    env,
    makeDeps(fake, "admin_1")
  );
  assert.equal(res.status, 502);
  const json = await res.json();
  assert.equal(json.success, false);
  assert.equal(json.incomplete, true);
  assert.equal(json.authDeleted, false);
  assert.equal(json.profileDeleted, false);
  assert.ok(users.student_stall);
});

test("reports partial failure cleanly if Firebase Auth deletion fails", async () => {
  const users = {
    admin_1: makeFirestoreUser("admin_1", "ADMIN", true),
    student_fail: makeFirestoreUser("student_fail", "STUDENT", true)
  };
  const fake = makeFakeFetch({
    users,
    failOn: (url) => url.includes("/accounts:delete")
  });
  const env = { FIREBASE_PROJECT_ID: "nursing-library-79f9f" };

  const res = await handleRequest(
    new Request("https://user-admin.example.com/admin/users/delete", {
      method: "POST",
      headers: { Authorization: "Bearer tok", "Content-Type": "application/json" },
      body: JSON.stringify({ targetUid: "student_fail", confirmPermanentDelete: true })
    }),
    env,
    makeDeps(fake, "admin_1")
  );
  assert.equal(res.status, 502);
  const json = await res.json();
  assert.equal(json.success, false);
  assert.equal(json.incomplete, true);
  assert.equal(json.retryable, true);
  assert.equal(json.authDeleted, false);
  assert.equal(json.profileDeleted, false);
  assert.ok(users.student_fail, "Profile doc must remain intact when Auth deletion fails");
});
