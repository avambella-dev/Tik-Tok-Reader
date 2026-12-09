const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { createRecoveryDeviceChallenge } = require("../.test-build/security/recovery-device-registration-service.js");
const { handleRecoveryDeviceCompletionRoute } = require("../.test-build/security/recovery-device-routes.js");
const NOW = Math.floor(Date.now() / 1000);
const ACCOUNT = "http-recovery-device-owner";
const OLD_DEVICE = "11111111-1111-4111-8111-111111111111";
const RECOVERY = "22222222-2222-4222-8222-222222222222";
const HOST = "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PEPPER = "recovery-device-http-route-pepper-more-than-thirty-two-bytes";
const ENCRYPTION_KEY = Buffer.alloc(32, 73).toString("base64url");

function createDb() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys=ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const file of fs.readdirSync(migrations).filter(x => /^\d+_.*\.sql$/.test(x)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, file), "utf8"));
  }
  const db = {
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() { return sqlite.prepare(sql).get(...values) ?? null; },
        async run() {
          const result = sqlite.prepare(sql).run(...values);
          return { success: true, meta: { changes: Number(result.changes) } };
        },
        _sql: sql, _values: () => values,
      };
    },
    async batch(statements) {
      sqlite.exec("BEGIN IMMEDIATE");
      try {
        const results = statements.map(item => {
          const result = sqlite.prepare(item._sql).run(...item._values());
          return { success: true, meta: { changes: Number(result.changes) } };
        });
        sqlite.exec("COMMIT");
        return results;
      } catch (error) { sqlite.exec("ROLLBACK"); throw error; }
    },
    sqlite, close: () => sqlite.close(),
  };
  return db;
}
async function setup(t) {
  const db = createDb(); t.after(() => db.close());
  const requestedAt = NOW - 90_000;
  db.sqlite.prepare("INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,'Owner','ACTIVE',?,?)")
    .run(ACCOUNT, "TTRHTTPRECOVERY", requestedAt, requestedAt);
  db.sqlite.prepare("INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) VALUES (?,?,'{}','old-key','ANDROID','Lost','1.0.0',?,?,NULL,'PENDING_RECOVERY')")
    .run(OLD_DEVICE, ACCOUNT, requestedAt, requestedAt);
  db.sqlite.prepare("INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at,revoked_at) VALUES ('old-history',?,'old-key','{}','REVOKED',?,?,?)")
    .run(OLD_DEVICE, requestedAt, requestedAt, requestedAt);
  db.sqlite.prepare("INSERT INTO account_recoveries (recovery_id,account_id,requested_at,status,reason_code,old_device_id,new_device_id,verification_method,wait_until,risk_level,reviewed_by_account_id,completed_at,cancelled_at) VALUES (?,?,?,'REQUESTED','TEST',?,NULL,'RECOVERY_CODE',NULL,'MEDIUM',NULL,NULL,NULL)")
    .run(RECOVERY, ACCOUNT, requestedAt, OLD_DEVICE);
  db.sqlite.prepare("UPDATE account_recoveries SET status='PENDING_WAIT',wait_until=? WHERE recovery_id=?")
    .run(requestedAt + 86400, RECOVERY);
  db.sqlite.prepare("INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES ('recovery-reviewer','TTRREVIEWER','Reviewer','ACTIVE',?,?)")
    .run(requestedAt, requestedAt);
  db.sqlite.prepare("INSERT INTO admin_role_assignments (id,account_id,role,assigned_at,revoked_at,reason_code) VALUES ('reviewer-role','recovery-reviewer','SECURITY_ADMIN',?,NULL,'TEST')")
    .run(requestedAt);
  db.sqlite.prepare("UPDATE account_recoveries SET status='APPROVED',reviewed_by_account_id='recovery-reviewer',reason_code='TEST_APPROVED' WHERE recovery_id=?")
    .run(RECOVERY);
  const challenge = await createRecoveryDeviceChallenge(db, RECOVERY, ACCOUNT, NOW);
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const exported = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const publicKey = { kty: "EC", crv: "P-256", x: exported.x, y: exported.y };
  const thumbprint = Buffer.from(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify({
    crv: "P-256", kty: "EC", x: publicKey.x, y: publicKey.y,
  })))).toString("base64url");
  const idempotencyKey = Buffer.alloc(16, 9).toString("base64url");
  const signed = JSON.stringify([
    "TikTokReader recovery device registration v1", RECOVERY, challenge.challengeId,
    challenge.challenge, thumbprint, "ANDROID", "Replacement Android", "1.0.0", NOW, idempotencyKey,
  ]);
  const signature = Buffer.from(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, pair.privateKey, new TextEncoder().encode(signed),
  )).toString("base64url");
  const body = {
    recoveryId: RECOVERY, challengeId: challenge.challengeId, challenge: challenge.challenge,
    publicKey, platform: "ANDROID", label: "Replacement Android", appVersion: "1.0.0",
    timestamp: NOW, idempotencyKey, signature,
  };
  return { db, body };
}
function env(db, enabled = "true") {
  return {
    APP_ENV: "staging", ACCOUNT_RECOVERY_DEVICE_ENDPOINT_ENABLED: enabled,
    DEVICE_RATE_LIMIT_PEPPER: PEPPER, SESSION_IDEMPOTENCY_ENCRYPTION_KEY: ENCRYPTION_KEY, DB: db,
  };
}
function request(body) {
  return new Request(HOST + "/v1/account-recovery/device/complete", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "192.0.2.90" },
    body: JSON.stringify(body),
  });
}

test("HTTP completion verifies new-device proof and atomically returns fresh session credentials", async t => {
  const { db, body } = await setup(t);
  const response = await handleRecoveryDeviceCompletionRoute(request(body), env(db), "request-http-recovery");
  assert.equal(response.status, 200, await response.clone().text());
  const result = await response.json();
  assert.equal(result.result, "completed");
  assert.ok(result.deviceId);
  assert.ok(result.accessToken);
  assert.ok(result.refreshToken);
  assert.equal(db.sqlite.prepare("SELECT status FROM account_recoveries WHERE recovery_id=?").get(RECOVERY).status, "COMPLETED");
  assert.equal(db.sqlite.prepare("SELECT status FROM devices WHERE id=?").get(result.deviceId).status, "ACTIVE");
});

test("HTTP completion rejects malformed or tampered proof without consuming the challenge", async t => {
  const { db, body } = await setup(t);
  const response = await handleRecoveryDeviceCompletionRoute(request({ ...body, signature: "A".repeat(86) }), env(db), "request-http-invalid");
  assert.equal(response.status, 401);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(body.challengeId).consumed_at, null);
  assert.equal(db.sqlite.prepare("SELECT status FROM account_recoveries WHERE recovery_id=?").get(RECOVERY).status, "APPROVED");
});

test("HTTP completion stays hidden while its feature flag is disabled", async t => {
  const { db, body } = await setup(t);
  const response = await handleRecoveryDeviceCompletionRoute(request(body), env(db, "false"), "request-http-disabled");
  assert.equal(response.status, 404);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(body.challengeId).consumed_at, null);
});
