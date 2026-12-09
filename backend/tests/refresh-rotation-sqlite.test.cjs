const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const pathModule = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { issueOpaqueSessionToken } = require("../.test-build/security/session-tokens.js");
const { rotateRefreshToken } = require("../.test-build/security/refresh-rotation-service.js");
const { reserveDeviceRequestNonce } = require("../.test-build/security/nonce-store.js");
const { createDeviceRequestCanonicalPayload } = require("../.test-build/security/device-request-signature.js");
const worker = require("../.test-build/index.js").default;

const NOW = 1_800_000_000;
const ENCRYPTION_KEY = Buffer.alloc(32, 41).toString("base64url");
const KEY_THUMBPRINT = "sqlite-integration-key-thumbprint-0001";
const MIGRATIONS_DIR = pathModule.join(__dirname, "..", "migrations");

function createD1Sqlite() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");

  for (const name of fs.readdirSync(MIGRATIONS_DIR).filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(pathModule.join(MIGRATIONS_DIR, name), "utf8"));
  }

  function statement(sql) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() {
        return sqlite.prepare(sql).get(...values) ?? null;
      },
      async run() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
      _sql: sql,
      _values: () => values,
    };
  }

  const database = {
    prepare: statement,
    async batch(statements) {
      sqlite.exec("BEGIN IMMEDIATE");
      try {
        const results = statements.map(item => {
          const result = sqlite.prepare(item._sql).run(...item._values());
          return { success: true, meta: { changes: Number(result.changes) } };
        });
        sqlite.exec("COMMIT");
        return results;
      } catch (error) {
        sqlite.exec("ROLLBACK");
        throw error;
      }
    },
    close() { sqlite.close(); },
    raw: sqlite,
  };
  return database;
}

async function seedSession(database, token, publicKeyJwk = {}, thumbprint = KEY_THUMBPRINT) {
  database.raw.prepare(
    "INSERT INTO accounts (id, ttr_id, public_alias, status, created_at, updated_at) VALUES (?, ?, ?, 'ACTIVE', ?, ?)"
  ).run("account-sqlite", "TTRSQLITE01", "SQLite account", NOW, NOW);

  database.raw.prepare(
    `INSERT INTO devices
      (id, account_id, public_key_jwk, key_thumbprint, platform, linked_at, last_seen_at, revoked_at, status)
     VALUES (?, ?, ?, ?, 'ANDROID', ?, ?, NULL, 'ACTIVE')`
  ).run("device-sqlite", "account-sqlite", JSON.stringify(publicKeyJwk), thumbprint, NOW, NOW);

  database.raw.prepare(
    `INSERT INTO device_key_history
      (id, device_id, key_thumbprint, public_key_jwk, status, created_at, activated_at)
     VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)`
  ).run("key-sqlite", "device-sqlite", thumbprint, JSON.stringify(publicKeyJwk), NOW, NOW);

  database.raw.prepare(
    `INSERT INTO session_families
      (id, account_id, device_id, created_at, last_activity_at, idle_expires_at,
       absolute_expires_at, revoked_at, revocation_reason)
     VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL)`
  ).run("family-sqlite", "account-sqlite", "device-sqlite", NOW, NOW, NOW + 30 * 86400, NOW + 90 * 86400);

  database.raw.prepare(
    `INSERT INTO auth_sessions
      (id, account_id, device_id, refresh_token_hash, created_at, expires_at,
       last_rotated_at, revoked_at, replaced_by_session_id, family_id, generation,
       parent_session_id, consumed_at, rotation_id, revocation_reason,
       absolute_expires_at, access_token_hash, access_expires_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, 0, NULL, NULL, NULL, NULL, ?, NULL, NULL)`
  ).run("session-sqlite-0", "account-sqlite", "device-sqlite", token.tokenHash,
    NOW, NOW + 30 * 86400, NOW, "family-sqlite", NOW + 90 * 86400);
}

function idem(seed) {
  return Buffer.alloc(16, seed).toString("base64url");
}

test("real SQLite migrations support a committed rotation and exact idempotent retry", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  const first = await rotateRefreshToken(db, initial.token, idem(1), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW);
  assert.equal(first.ok, true);
  assert.equal(first.replayed, false);
  if (!first.ok) return;

  const old = db.raw.prepare("SELECT consumed_at, replaced_by_session_id FROM auth_sessions WHERE id = ?").get("session-sqlite-0");
  assert.equal(old.consumed_at, NOW);
  assert.equal(old.replaced_by_session_id, first.session.sessionId);

  const generations = db.raw.prepare(
    "SELECT generation, consumed_at FROM auth_sessions WHERE family_id = ? ORDER BY generation"
  ).all("family-sqlite");
  assert.deepEqual(generations.map(x => x.generation), [0, 1]);
  assert.equal(generations.filter(x => x.consumed_at === null).length, 1);

  const retry = await rotateRefreshToken(db, initial.token, idem(1), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW + 1);
  assert.deepEqual(retry, { ok: true, session: first.session, replayed: true });
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM auth_sessions WHERE family_id = ?").get("family-sqlite").count, 2);
});

test("real SQLite transaction rolls back the consumed generation if insertion fails", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  db.raw.exec(`CREATE TRIGGER reject_generation_one
    BEFORE INSERT ON auth_sessions
    WHEN NEW.family_id = 'family-sqlite' AND NEW.generation = 1
    BEGIN SELECT RAISE(ABORT, 'forced_generation_insert_failure'); END;`);

  await assert.rejects(
    rotateRefreshToken(db, initial.token, idem(2), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW),
    /forced_generation_insert_failure/,
  );

  const old = db.raw.prepare("SELECT consumed_at, rotation_id FROM auth_sessions WHERE id = ?").get("session-sqlite-0");
  assert.equal(old.consumed_at, null);
  assert.equal(old.rotation_id, null);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM auth_sessions WHERE family_id = ?").get("family-sqlite").count, 1);
  assert.equal(db.raw.prepare("SELECT idle_expires_at FROM session_families WHERE id = ?").get("family-sqlite").idle_expires_at, NOW + 30 * 86400);
});

test("real SQLite concurrent reuse cannot leave two active generations and creates one incident", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  const results = await Promise.all([
    rotateRefreshToken(db, initial.token, idem(3), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW),
    rotateRefreshToken(db, initial.token, idem(4), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW),
  ]);

  const family = db.raw.prepare("SELECT revoked_at FROM session_families WHERE id = ?").get("family-sqlite");
  assert.equal(family.revoked_at, NOW);
  const sessions = db.raw.prepare("SELECT consumed_at, revoked_at FROM auth_sessions WHERE family_id = ?").all("family-sqlite");
  assert.equal(sessions.filter(x => x.consumed_at === null && x.revoked_at === null).length, 0);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM security_incidents WHERE dedupe_key = ?")
    .get("SESSION_REFRESH_REPLAY:family-sqlite").count, 1);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM audit_events WHERE action = 'SESSION_REFRESH_REPLAY_DETECTED'")
    .get().count, 1);
  assert.ok(results.some(x => x.ok));
  assert.ok(results.some(x => !x.ok && x.reason === "REPLAY_DETECTED"));
});

test("real SQLite nonce reservation prunes only expired rows for the same device", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  db.raw.prepare(
    "INSERT INTO used_nonces (id, device_id, nonce_hash, request_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)"
  ).run("expired-own", "device-sqlite", "expiredhash", "expired-request", NOW - 600, NOW - 1);
  db.raw.prepare(
    "INSERT INTO used_nonces (id, device_id, nonce_hash, request_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)"
  ).run("unexpired-own", "device-sqlite", "unexpiredhash", "unexpired-request", NOW - 30, NOW + 60);

  const verified = { deviceId: "device-sqlite", nonce: "new-nonce-value-which-is-long-enough", requestId: "request-sqlite-1" };
  const reserved = await reserveDeviceRequestNonce(db, verified, KEY_THUMBPRINT, NOW);
  assert.equal(reserved.reserved, true);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM used_nonces WHERE id = 'expired-own'").get().count, 0);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM used_nonces WHERE id = 'unexpired-own'").get().count, 1);

  const replay = await reserveDeviceRequestNonce(db, verified, KEY_THUMBPRINT, NOW);
  assert.deepEqual(replay, { reserved: false, reason: "REPLAY" });
});


async function signedRefreshRequest(privateKey, bodyText, nonceSeed, options = {}) {
  const body = new TextEncoder().encode(bodyText);
  const timestamp = options.timestamp ?? Math.floor(Date.now() / 1000);
  const deviceId = options.deviceId ?? "device-sqlite";
  const nonce = Buffer.alloc(16, nonceSeed).toString("base64url");
  const requestId = crypto.randomUUID();
  const pathAndQuery = "/v1/sessions/refresh";
  const canonical = await createDeviceRequestCanonicalPayload({
    method: "POST", pathAndQuery, body, timestamp, nonce, requestId, deviceId,
  });
  let signature = Buffer.from(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" },
    privateKey,
    new TextEncoder().encode(canonical),
  )).toString("base64url");
  if (options.corruptSignature) {
    signature = (signature[0] === "A" ? "B" : "A") + signature.slice(1);
  }
  return new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev" + pathAndQuery, {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "x-ttr-device-id": deviceId,
      "x-ttr-timestamp": String(timestamp),
      "x-ttr-nonce": nonce,
      "x-ttr-request-id": requestId,
      "x-ttr-signature": signature,
    },
    body: bodyText,
  });
}

test("signed HTTP refresh performs ECDSA, nonce, rate limit and SQLite rotation end-to-end", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const keyPair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const publicKeyJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
  delete publicKeyJwk.key_ops;
  delete publicKeyJwk.ext;
  delete publicKeyJwk.alg;
  delete publicKeyJwk.use;
  const thumbprint = "end-to-end-key-thumbprint-00000001";
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial, publicKeyJwk, thumbprint);

  const encryptionKey = ENCRYPTION_KEY;
  const rateLimitPepper = "independent-device-rate-limit-pepper-for-integration";
  const env = {
    APP_ENV: "staging",
    SESSION_REFRESH_ENDPOINT_ENABLED: "true",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: encryptionKey,
    DEVICE_RATE_LIMIT_PEPPER: rateLimitPepper,
    DB: db,
  };
  const idempotencyKey = idem(31);
  const bodyText = JSON.stringify({ refreshToken: initial.token, idempotencyKey });

  const firstRequest = await signedRefreshRequest(keyPair.privateKey, bodyText, 31);
  const firstResponse = await worker.fetch(firstRequest, env);
  assert.equal(firstResponse.status, 200);
  const firstBody = await firstResponse.json();
  assert.equal(firstBody.replayed, false);
  assert.equal(firstBody.session.tokenType, "Bearer");
  assert.equal(typeof firstBody.session.accessToken, "string");
  assert.equal(typeof firstBody.session.refreshToken, "string");
  assert.equal(firstResponse.headers.get("cache-control"), "no-store");

  const retryRequest = await signedRefreshRequest(keyPair.privateKey, bodyText, 32);
  const retryResponse = await worker.fetch(retryRequest, env);
  assert.equal(retryResponse.status, 200);
  const retryBody = await retryResponse.json();
  assert.equal(retryBody.replayed, true);
  assert.deepEqual(retryBody.session, firstBody.session);

  const replayBody = JSON.stringify({ refreshToken: initial.token, idempotencyKey: idem(32) });
  const replayRequest = await signedRefreshRequest(keyPair.privateKey, replayBody, 33);
  const replayResponse = await worker.fetch(replayRequest, env);
  assert.equal(replayResponse.status, 401);
  assert.equal((await replayResponse.json()).error.code, "REFRESH_REPLAY_DETECTED");
  assert.ok(db.raw.prepare("SELECT revoked_at FROM session_families WHERE id = ?")
    .get("family-sqlite").revoked_at !== null);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM security_incidents WHERE dedupe_key = ?")
    .get("SESSION_REFRESH_REPLAY:family-sqlite").count, 1);
});


test("top-level Worker rejects a forged ECDSA signature without consuming a nonce", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const keyPair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const publicKeyJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
  delete publicKeyJwk.key_ops; delete publicKeyJwk.ext; delete publicKeyJwk.alg; delete publicKeyJwk.use;
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial, publicKeyJwk, "forged-signature-key-thumbprint");
  const env = {
    APP_ENV: "staging", SESSION_REFRESH_ENDPOINT_ENABLED: "true",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: ENCRYPTION_KEY,
    DEVICE_RATE_LIMIT_PEPPER: "independent-device-rate-limit-pepper-for-integration",
    DB: db,
  };
  const body = JSON.stringify({ refreshToken: initial.token, idempotencyKey: idem(41) });
  const request = await signedRefreshRequest(keyPair.privateKey, body, 41, { corruptSignature: true });
  const response = await worker.fetch(request, env);
  assert.equal(response.status, 401);
  assert.equal((await response.json()).error.code, "DEVICE_AUTHENTICATION_FAILED");
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM used_nonces").get().count, 0);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM oauth_rate_limits").get().count, 0);
});

test("top-level Worker rejects stale signed timestamps and inactive devices", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const keyPair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const publicKeyJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
  delete publicKeyJwk.key_ops; delete publicKeyJwk.ext; delete publicKeyJwk.alg; delete publicKeyJwk.use;
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial, publicKeyJwk, "stale-device-key-thumbprint");
  const env = {
    APP_ENV: "staging", SESSION_REFRESH_ENDPOINT_ENABLED: "true",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: ENCRYPTION_KEY,
    DEVICE_RATE_LIMIT_PEPPER: "independent-device-rate-limit-pepper-for-integration",
    DB: db,
  };
  const body = JSON.stringify({ refreshToken: initial.token, idempotencyKey: idem(42) });
  const stale = await signedRefreshRequest(keyPair.privateKey, body, 42, {
    timestamp: Math.floor(Date.now() / 1000) - 180,
  });
  const staleResponse = await worker.fetch(stale, env);
  assert.equal(staleResponse.status, 401);
  assert.equal((await staleResponse.json()).error.code, "DEVICE_AUTHENTICATION_FAILED");
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM used_nonces").get().count, 0);

  db.raw.prepare("UPDATE devices SET status = 'REVOKED', revoked_at = ? WHERE id = ?")
    .run(Math.floor(Date.now() / 1000), "device-sqlite");
  const inactive = await signedRefreshRequest(keyPair.privateKey, body, 43);
  const inactiveResponse = await worker.fetch(inactive, env);
  assert.equal(inactiveResponse.status, 403);
  assert.equal((await inactiveResponse.json()).error.code, "DEVICE_INACTIVE");
});

test("top-level Worker enforces the per-device limit and returns Retry-After", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const keyPair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const publicKeyJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
  delete publicKeyJwk.key_ops; delete publicKeyJwk.ext; delete publicKeyJwk.alg; delete publicKeyJwk.use;
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial, publicKeyJwk, "rate-limit-key-thumbprint");
  const env = {
    APP_ENV: "staging", SESSION_REFRESH_ENDPOINT_ENABLED: "true",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: ENCRYPTION_KEY,
    DEVICE_RATE_LIMIT_PEPPER: "independent-device-rate-limit-pepper-for-integration",
    DB: db,
  };
  const invalidButWellFormedBody = JSON.stringify({
    refreshToken: "Z".repeat(43), idempotencyKey: idem(44),
  });
  let lastResponse;
  for (let i = 0; i < 11; i++) {
    const request = await signedRefreshRequest(keyPair.privateKey, invalidButWellFormedBody, 50 + i);
    lastResponse = await worker.fetch(request, env);
    if (i < 10) assert.equal(lastResponse.status, 401);
  }
  assert.equal(lastResponse.status, 429);
  assert.equal((await lastResponse.json()).error.code, "RATE_LIMITED");
  const retryAfter = Number(lastResponse.headers.get("retry-after"));
  assert.ok(Number.isInteger(retryAfter) && retryAfter >= 1 && retryAfter <= 60);
});

test("top-level Worker maps malformed JSON and database failures to safe HTTP errors", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const malformed = new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/sessions/refresh", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{not-json",
  });
  const env = {
    APP_ENV: "staging", SESSION_REFRESH_ENDPOINT_ENABLED: "true",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: ENCRYPTION_KEY,
    DEVICE_RATE_LIMIT_PEPPER: "independent-device-rate-limit-pepper-for-integration",
    DB: db,
  };
  const malformedResponse = await worker.fetch(malformed, env);
  assert.equal(malformedResponse.status, 400);
  assert.equal((await malformedResponse.json()).error.code, "INVALID_BODY");

  const failingEnv = { ...env, DB: { prepare() { throw new Error("synthetic database outage"); } } };
  const validShape = new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/sessions/refresh", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "x-ttr-device-id": "device-sqlite",
      "x-ttr-timestamp": String(Math.floor(Date.now() / 1000)),
      "x-ttr-nonce": Buffer.alloc(16, 99).toString("base64url"),
      "x-ttr-request-id": crypto.randomUUID(),
      "x-ttr-signature": "A".repeat(86),
    },
    body: JSON.stringify({ refreshToken: "A".repeat(43), idempotencyKey: idem(99) }),
  });
  const failureResponse = await worker.fetch(validShape, failingEnv);
  assert.equal(failureResponse.status, 503);
  assert.equal((await failureResponse.json()).error.code, "SERVICE_UNAVAILABLE");
  assert.equal(failureResponse.headers.get("cache-control"), "no-store");
});


test("refresh rotation fails closed if the device key is revoked before the atomic commit", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  let batchCount = 0;
  const racingDatabase = {
    prepare: db.prepare,
    async batch(statements) {
      batchCount += 1;
      // First batch reserves the idempotency key. Revoke the signing key
      // immediately before the second (rotation) transaction begins.
      if (batchCount === 2) {
        db.raw.prepare(
          "UPDATE device_key_history SET status = 'REVOKED', revoked_at = ? WHERE device_id = ? AND status = 'ACTIVE'"
        ).run(NOW, "device-sqlite");
      }
      return db.batch(statements);
    },
  };

  const result = await rotateRefreshToken(
    racingDatabase, initial.token, idem(61), "device-sqlite",
    KEY_THUMBPRINT, ENCRYPTION_KEY, NOW,
  );
  assert.deepEqual(result, { ok: false, reason: "EXPIRED" });

  const old = db.raw.prepare(
    "SELECT consumed_at, replaced_by_session_id FROM auth_sessions WHERE refresh_token_hash = ?"
  ).get(initial.tokenHash);
  assert.equal(old.consumed_at, null);
  assert.equal(old.replaced_by_session_id, null);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM auth_sessions WHERE family_id = ?")
    .get("family-sqlite").count, 1);
  assert.equal(db.raw.prepare("SELECT status FROM refresh_rotation_requests WHERE family_id = ?")
    .get("family-sqlite").status, "FAILED");
});

test("refresh rotation fails closed if the account is suspended before the atomic commit", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  let batchCount = 0;
  const racingDatabase = {
    prepare: db.prepare,
    async batch(statements) {
      batchCount += 1;
      if (batchCount === 2) {
        db.raw.prepare("UPDATE accounts SET status = 'SUSPENDED' WHERE id = ?")
          .run("account-sqlite");
      }
      return db.batch(statements);
    },
  };

  const result = await rotateRefreshToken(
    racingDatabase, initial.token, idem(62), "device-sqlite",
    KEY_THUMBPRINT, ENCRYPTION_KEY, NOW,
  );
  assert.deepEqual(result, { ok: false, reason: "EXPIRED" });

  const old = db.raw.prepare(
    "SELECT consumed_at, replaced_by_session_id FROM auth_sessions WHERE refresh_token_hash = ?"
  ).get(initial.tokenHash);
  assert.equal(old.consumed_at, null);
  assert.equal(old.replaced_by_session_id, null);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM auth_sessions WHERE family_id = ?")
    .get("family-sqlite").count, 1);
  assert.equal(db.raw.prepare("SELECT status FROM refresh_rotation_requests WHERE family_id = ?")
    .get("family-sqlite").status, "FAILED");
});
