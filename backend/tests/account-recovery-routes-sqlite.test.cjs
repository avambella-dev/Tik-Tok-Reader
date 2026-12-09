const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { issueRecoveryCodes } = require("../.test-build/security/recovery-code-service.js");
const { handleAccountRecoveryRoute } = require("../.test-build/security/account-recovery-routes.js");

const ACCOUNT = "recovery-route-account";
const DEVICE = "11111111-1111-4111-8111-111111111111";
const KEY = new Uint8Array(32).fill(41);
const KEY_B64 = Buffer.from(KEY).toString("base64url");
const PEPPER = "rate-limit-pepper-for-recovery-route-tests-32-bytes";

function createDatabase() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(migrations).filter(x => /^\d+_.*\.sql$/.test(x)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, name), "utf8"));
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
        _sql: sql,
        _values: () => values,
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
async function setup(t) {
  const db = createDatabase();
  t.after(() => db.close());
  const now = Math.floor(Date.now() / 1000) - 10;
  db.sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,'Recovery Owner','ACTIVE',?,?)"
  ).run(ACCOUNT, "TTRROUTE01", now, now);
  db.sqlite.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) " +
    "VALUES (?,?,'{}','old-key-thumbprint','ANDROID','Lost phone','1.0.0',?,?,NULL,'ACTIVE')"
  ).run(DEVICE, ACCOUNT, now, now);
  const keyRing = { currentVersion: 1, keys: { 1: KEY } };
  const issued = await issueRecoveryCodes(db, ACCOUNT, keyRing, now);
  return { db, keyRing, code: issued.codes[0] };
}
function env(db, enabled = "true") {
  return {
    APP_ENV: "staging",
    ACCOUNT_RECOVERY_ENDPOINT_ENABLED: enabled,
    DEVICE_RATE_LIMIT_PEPPER: PEPPER,
    RECOVERY_CODE_HMAC_CURRENT_VERSION: "1",
    RECOVERY_CODE_HMAC_KEY_V1: KEY_B64,
    DB: db,
  };
}
function request(code, device = DEVICE) {
  return new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/account-recovery/start", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "CF-Connecting-IP": "192.0.2.10",
    },
    body: JSON.stringify({ recoveryCode: code, oldDeviceId: device }),
  });
}

test("recovery initiation consumes the code and starts manual review in one D1 batch", async t => {
  const { db, keyRing, code } = await setup(t);
  const response = await handleAccountRecoveryRoute(request(code), env(db), "request-1");
  assert.equal(response.status, 202);
  const body = await response.json();
  assert.equal(body.status, "MANUAL_REVIEW");
  assert.equal(body.waitUntil - body.requestedAt, 86400);

  const recovery = db.sqlite.prepare("SELECT * FROM account_recoveries WHERE recovery_id=?").get(body.recoveryId);
  assert.equal(recovery.account_id, ACCOUNT);
  assert.equal(recovery.old_device_id, DEVICE);
  assert.equal(recovery.verification_method, "RECOVERY_CODE");
  assert.equal(recovery.risk_level, "HIGH");
  assert.equal(recovery.reason_code, "RECOVERY_CODE_VERIFIED");
  assert.equal(db.sqlite.prepare("SELECT status FROM devices WHERE id=?").get(DEVICE).status, "PENDING_RECOVERY");
  assert.ok(db.sqlite.prepare("SELECT used_at FROM recovery_codes WHERE account_id=? AND used_at IS NOT NULL").get(ACCOUNT));
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM recovery_notifications WHERE recovery_id=?").get(body.recoveryId).n), 1);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM security_event_outbox WHERE aggregate_id=?").get(body.recoveryId).n), 1);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM audit_events WHERE correlation_id=?").get(body.recoveryId).n), 1);
});

test("a wrong device does not consume a valid recovery code", async t => {
  const { db, code } = await setup(t);
  const wrongDevice = "22222222-2222-4222-8222-222222222222";
  const response = await handleAccountRecoveryRoute(request(code, wrongDevice), env(db), "request-2");
  assert.equal(response.status, 409);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM recovery_codes WHERE account_id=? AND used_at IS NOT NULL").get(ACCOUNT).n), 0);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM account_recoveries WHERE account_id=?").get(ACCOUNT).n), 0);
});

test("a consumed recovery code cannot be replayed", async t => {
  const { db, code } = await setup(t);
  const first = await handleAccountRecoveryRoute(request(code), env(db), "request-3");
  assert.equal(first.status, 202);
  const replay = await handleAccountRecoveryRoute(request(code), env(db), "request-4");
  assert.equal(replay.status, 409);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM account_recoveries WHERE account_id=?").get(ACCOUNT).n), 1);
});

test("the recovery route stays hidden unless the staging feature flag is enabled", async t => {
  const { db, code } = await setup(t);
  const response = await handleAccountRecoveryRoute(request(code), env(db, "false"), "request-5");
  assert.equal(response.status, 404);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM recovery_codes WHERE account_id=? AND used_at IS NOT NULL").get(ACCOUNT).n), 0);
});
