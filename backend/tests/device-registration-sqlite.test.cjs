const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;
const worker = require("../.test-build/index.js").default;

const {
  createRegistrationChallenge,
  completeRegistration,
  RegistrationError,
} = require("../.test-build/security/device-registration-service.js");

const NOW = 1_800_000_000;
const ENCRYPTION_KEY = Buffer.alloc(32, 71).toString("base64url");
const MIGRATIONS = path.join(__dirname, "..", "migrations");

function createDb() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  for (const file of fs.readdirSync(MIGRATIONS).filter(x => /^\d+_.*\.sql$/.test(x)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(MIGRATIONS, file), "utf8"));
  }
  function statement(sql) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) ?? null; },
      async run() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
      _sql: sql,
      _values: () => values,
    };
  }
  const db = {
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
    sqlite,
    close() { sqlite.close(); },
  };
  return db;
}
async function hash(value) {
  return Buffer.from(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value))).toString("base64url");
}
async function seedAccount(db, suffix = "one", createdAt = NOW) {
  const accountId = "account-registration-" + suffix;
  db.sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)"
  ).run(accountId, "TTRREG" + suffix.toUpperCase().padEnd(8, "0").slice(0, 8), "Registration Test", createdAt, createdAt);
  const attemptId = crypto.randomUUID();
  db.sqlite.prepare(
    "INSERT INTO native_login_attempts (id,polling_secret_hash,pkce_challenge,status,account_id,created_at,expires_at,verified_at,consumed_at) " +
    "VALUES (?,?,?,'CONSUMED',?,?,?, ?,?)"
  ).run(attemptId, "polling-hash-" + suffix, "pkce-challenge-" + suffix, accountId, createdAt, createdAt + 600, createdAt + 1, createdAt + 2);
  const bootstrap = Buffer.alloc(32, suffix.charCodeAt(0) + 10).toString("base64url");
  const bootstrapId = crypto.randomUUID();
  db.sqlite.prepare(
    "INSERT INTO native_bootstrap_credentials (id,login_attempt_id,account_id,credential_hash,created_at,expires_at,consumed_at) " +
    "VALUES (?,?,?,?,?,?,NULL)"
  ).run(bootstrapId, attemptId, accountId, await hash(bootstrap), createdAt + 2, createdAt + 62);
  return { accountId, bootstrap, bootstrapId };
}
async function makeSignedInput(bootstrap, challenge, keyPair, publicKeyJwk, idempotencyKey = Buffer.alloc(16, 5).toString("base64url"), timestamp = NOW + 3) {
  const canonicalJwk = { kty: "EC", crv: "P-256", x: publicKeyJwk.x, y: publicKeyJwk.y };
  const thumbprint = await hash(JSON.stringify({ crv: "P-256", kty: "EC", x: canonicalJwk.x, y: canonicalJwk.y }));
  const signed = JSON.stringify([
    "TikTokReader device registration v1",
    challenge.challengeId,
    challenge.challenge,
    thumbprint,
    "ANDROID",
    "Test Android",
    "1.0.0",
    timestamp,
    idempotencyKey,
  ]);
  const signature = Buffer.from(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, keyPair.privateKey, new TextEncoder().encode(signed),
  )).toString("base64url");
  return {
    bootstrapCredential: bootstrap,
    challengeId: challenge.challengeId,
    challenge: challenge.challenge,
    publicKey: canonicalJwk,
    platform: "ANDROID",
    label: "Test Android",
    appVersion: "1.0.0",
    timestamp,
    idempotencyKey,
    signature,
  };
}
async function setup(db, suffix) {
  const account = await seedAccount(db, suffix);
  const challenge = await createRegistrationChallenge(db, account.bootstrap, NOW + 2);
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const jwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const input = await makeSignedInput(account.bootstrap, challenge, pair, jwk);
  return { ...account, challenge, pair, jwk, input };
}
function count(db, table, accountId) {
  if (accountId) return Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM " + table + " WHERE account_id=?").get(accountId).n);
  return Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM " + table).get().n);
}

test("real SQLite registration atomically consumes bootstrap/challenge and creates active device plus generation-zero session", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await setup(db, "one");
  const result = await completeRegistration(db, ENCRYPTION_KEY, state.input, NOW + 3);

  assert.match(result.deviceId, /^[0-9a-f-]{36}$/i);
  assert.equal(result.accessExpiresAt, NOW + 603);
  assert.equal(result.refreshIdleExpiresAt, NOW + 3 + 30 * 86400);
  assert.equal(result.absoluteExpiresAt, NOW + 3 + 90 * 86400);
  assert.equal(count(db, "devices", state.accountId), 1);
  assert.equal(count(db, "device_key_history"), 1);
  assert.equal(count(db, "session_families"), 1);
  assert.equal(count(db, "auth_sessions"), 1);
  assert.equal(count(db, "device_registration_requests", state.accountId), 1);

  const bootstrap = db.sqlite.prepare("SELECT consumed_at FROM native_bootstrap_credentials WHERE id=?").get(state.bootstrapId);
  const challenge = db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(state.challenge.challengeId);
  assert.equal(bootstrap.consumed_at, NOW + 3);
  assert.equal(challenge.consumed_at, NOW + 3);
  const device = db.sqlite.prepare("SELECT status,platform,key_thumbprint FROM devices WHERE id=?").get(result.deviceId);
  assert.equal(device.status, "ACTIVE");
  assert.equal(device.platform, "ANDROID");
  assert.equal(device.key_thumbprint.length, 43);
  const session = db.sqlite.prepare("SELECT generation,access_token_hash,refresh_token_hash FROM auth_sessions WHERE id=?").get(result.sessionId);
  assert.equal(session.generation, 0);
  assert.notEqual(session.access_token_hash, result.accessToken);
  assert.notEqual(session.refresh_token_hash, result.refreshToken);
  const stored = db.sqlite.prepare("SELECT response_ciphertext FROM device_registration_requests WHERE account_id=?").get(state.accountId);
  assert.ok(stored.response_ciphertext.startsWith("v1."));
  assert.equal(stored.response_ciphertext.includes(result.accessToken), false);
  assert.equal(stored.response_ciphertext.includes(result.refreshToken), false);
});

test("exact idempotent retry decrypts the original response and never creates a second device/session", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await setup(db, "two");
  const first = await completeRegistration(db, ENCRYPTION_KEY, state.input, NOW + 3);
  const retry = await completeRegistration(db, ENCRYPTION_KEY, state.input, NOW + 4);
  assert.deepEqual(retry, first);
  assert.equal(count(db, "devices", state.accountId), 1);
  assert.equal(count(db, "auth_sessions"), 1);
});

test("invalid ECDSA proof cannot consume the bootstrap or challenge", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await setup(db, "three");
  const bad = { ...state.input, signature: Buffer.alloc(64, 1).toString("base64url") };
  await assert.rejects(
    completeRegistration(db, ENCRYPTION_KEY, bad, NOW + 3),
    error => error instanceof RegistrationError && error.code === "INVALID_PROOF",
  );
  assert.equal(count(db, "devices", state.accountId), 0);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM native_bootstrap_credentials WHERE id=?").get(state.bootstrapId).consumed_at, null);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(state.challenge.challengeId).consumed_at, null);
});

test("tampered challenge, stale timestamp and a substituted public key are rejected", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await setup(db, "four");
  await assert.rejects(completeRegistration(db, ENCRYPTION_KEY,
    { ...state.input, challenge: Buffer.alloc(32, 9).toString("base64url") }, NOW + 3),
    error => error instanceof RegistrationError && error.code === "INVALID_PROOF");
  await assert.rejects(completeRegistration(db, ENCRYPTION_KEY,
    { ...state.input, timestamp: NOW - 500 }, NOW + 3),
    error => error instanceof RegistrationError && error.code === "INVALID_PROOF");
  const other = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const otherJwk = await crypto.subtle.exportKey("jwk", other.publicKey);
  await assert.rejects(completeRegistration(db, ENCRYPTION_KEY,
    { ...state.input, publicKey: { kty: "EC", crv: "P-256", x: otherJwk.x, y: otherJwk.y } }, NOW + 3),
    error => error instanceof RegistrationError && error.code === "INVALID_PROOF");
  assert.equal(count(db, "devices", state.accountId), 0);
});

test("two active device limit is enforced before issuing a registration challenge", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await seedAccount(db, "five");
  for (let i = 0; i < 2; i++) {
    db.sqlite.prepare(
      "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,linked_at,last_seen_at,revoked_at,status) " +
      "VALUES (?,?, '{}',?,'ANDROID',?,?,NULL,'ACTIVE')"
    ).run("device-cap-" + i, state.accountId, "thumbprint-cap-" + i, NOW, NOW);
  }
  await assert.rejects(createRegistrationChallenge(db, state.bootstrap, NOW + 3),
    error => error instanceof RegistrationError && error.code === "DEVICE_LIMIT_REACHED");
});

test("database failure rolls back bootstrap/challenge consumption and all device/session inserts", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await setup(db, "six");
  db.sqlite.exec("CREATE TRIGGER reject_first_auth_session BEFORE INSERT ON auth_sessions " +
    "WHEN NEW.generation=0 BEGIN SELECT RAISE(ABORT,'forced_initial_session_failure'); END");
  await assert.rejects(completeRegistration(db, ENCRYPTION_KEY, state.input, NOW + 3),
    error => error instanceof RegistrationError && error.code === "REGISTRATION_FAILED");
  assert.equal(count(db, "devices", state.accountId), 0);
  assert.equal(count(db, "device_key_history"), 0);
  assert.equal(count(db, "session_families"), 0);
  assert.equal(count(db, "auth_sessions"), 0);
  assert.equal(count(db, "device_registration_requests", state.accountId), 0);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM native_bootstrap_credentials WHERE id=?").get(state.bootstrapId).consumed_at, null);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(state.challenge.challengeId).consumed_at, null);
});

test("zero-row auth session insert aborts the entire registration batch", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await setup(db, "zero-row");
  const originalBatch = db.batch.bind(db);
  db.batch = async statements => {
    db.sqlite.exec("BEGIN IMMEDIATE");
    try {
      const results = statements.map((item, index) => {
        // Simulate a conditional D1 statement succeeding with zero affected rows.
        if (index === 6) return { success: true, meta: { changes: 0 } };
        const result = db.sqlite.prepare(item._sql).run(...item._values());
        return { success: true, meta: { changes: Number(result.changes) } };
      });
      db.sqlite.exec("COMMIT");
      return results;
    } catch (error) {
      db.sqlite.exec("ROLLBACK");
      throw error;
    }
  };

  await assert.rejects(
    completeRegistration(db, ENCRYPTION_KEY, state.input, NOW + 3),
    error => error instanceof RegistrationError && error.code === "REGISTRATION_FAILED",
  );
  assert.equal(count(db, "devices", state.accountId), 0);
  assert.equal(count(db, "device_key_history"), 0);
  assert.equal(count(db, "session_families"), 0);
  assert.equal(count(db, "auth_sessions"), 0);
  assert.equal(count(db, "device_registration_requests", state.accountId), 0);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM native_bootstrap_credentials WHERE id=?")
    .get(state.bootstrapId).consumed_at, null);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?")
    .get(state.challenge.challengeId).consumed_at, null);
  db.batch = originalBatch;
});

test("completed registration fails closed if response ciphertext is modified", async t => {
  const db = createDb(); t.after(() => db.close());
  const state = await setup(db, "seven");
  await completeRegistration(db, ENCRYPTION_KEY, state.input, NOW + 3);
  db.sqlite.prepare("UPDATE device_registration_requests SET response_ciphertext='v1.AA.AA' WHERE account_id=?").run(state.accountId);
  await assert.rejects(completeRegistration(db, ENCRYPTION_KEY, state.input, NOW + 4),
    error => error instanceof RegistrationError && error.code === "REGISTRATION_FAILED");
});


test("Worker staging routes complete a signed registration end-to-end and reject other hosts", async t => {
  const db = createDb(); t.after(() => db.close());
  const routeNow = Math.floor(Date.now() / 1000);
  const state = await seedAccount(db, "http", routeNow - 2);
  const env = {
    APP_ENV: "staging",
    DEVICE_REGISTRATION_ENDPOINT_ENABLED: "true",
    DEVICE_RATE_LIMIT_PEPPER: "device-registration-http-rate-limit-pepper",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: ENCRYPTION_KEY,
    DB: db,
  };
  const base = "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev";
  const challengeRequest = new Request(base + "/v1/devices/register/challenge", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "192.0.2.10" },
    body: JSON.stringify({ bootstrapCredential: state.bootstrap }),
  });
  const challengeResponse = await worker.fetch(challengeRequest, env);
  assert.equal(challengeResponse.status, 201);
  const challenge = await challengeResponse.json();
  assert.equal(typeof challenge.challenge, "string");
  assert.equal(challenge.expiresAt > Math.floor(Date.now() / 1000), true);

  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const jwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const input = await makeSignedInput(
    state.bootstrap,
    challenge,
    pair,
    jwk,
    Buffer.alloc(16, 22).toString("base64url"),
    Math.floor(Date.now() / 1000),
  );
  const completeRequest = new Request(base + "/v1/devices/register/complete", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "192.0.2.10" },
    body: JSON.stringify(input),
  });
  const completeResponse = await worker.fetch(completeRequest, env);
  const completeBody = await completeResponse.clone().json();
  assert.equal(completeResponse.status, 201, JSON.stringify(completeBody));
  const completed = await completeResponse.json();
  assert.match(completed.deviceId, /^[0-9a-f-]{36}$/i);
  assert.match(completed.accessToken, /^[A-Za-z0-9_-]{43}$/);
  assert.match(completed.refreshToken, /^[A-Za-z0-9_-]{43}$/);
  assert.equal(completeResponse.headers.get("cache-control"), "no-store");
  assert.equal(count(db, "devices", state.accountId), 1);
  assert.equal(count(db, "auth_sessions"), 1);

  const wrongHost = new Request("https://example.com/v1/devices/register/challenge", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ bootstrapCredential: state.bootstrap }),
  });
  assert.equal((await worker.fetch(wrongHost, env)).status, 404);
});

test("Worker registration route rejects duplicate top-level and nested JWK keys", async t => {
  const db = createDb(); t.after(() => db.close());
  const env = {
    APP_ENV: "staging",
    DEVICE_REGISTRATION_ENDPOINT_ENABLED: "true",
    DEVICE_RATE_LIMIT_PEPPER: "device-registration-json-rate-limit-pepper",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: ENCRYPTION_KEY,
    DB: db,
  };
  const url = "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/devices/register/complete";
  const duplicateTop = new Request(url, {
    method: "POST", headers: { "content-type": "application/json" },
    body: '{"bootstrapCredential":"' + "A".repeat(43) + '","bootstrapCredential":"' + "B".repeat(43) + '"}',
  });
  assert.equal((await worker.fetch(duplicateTop, env)).status, 400);

  const duplicateNested = new Request(url, {
    method: "POST", headers: { "content-type": "application/json" },
    body: '{"bootstrapCredential":"' + "A".repeat(43) + '","challengeId":"00000000-0000-4000-8000-000000000001",' +
      '"challenge":"' + "C".repeat(43) + '","publicKey":{"kty":"EC","crv":"P-256","x":"' + "D".repeat(43) +
      '","y":"' + "E".repeat(43) + '","x":"' + "F".repeat(43) + '"},"platform":"ANDROID","label":"Phone",' +
      '"appVersion":"1.0.0","timestamp":1800000000,"idempotencyKey":"' + Buffer.alloc(16, 1).toString("base64url") +
      '","signature":"' + "G".repeat(86) + '"}',
  });
  assert.equal((await worker.fetch(duplicateNested, env)).status, 400);
});
