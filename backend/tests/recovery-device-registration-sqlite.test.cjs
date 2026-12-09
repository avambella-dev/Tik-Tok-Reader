const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  createRecoveryDeviceChallenge,
  completeRecoveryDeviceRegistration,
  RecoveryDeviceError,
} = require("../.test-build/security/recovery-device-registration-service.js");

const NOW = 1_800_000_000;
const ACCOUNT = "recovery-device-account";
const OLD_DEVICE = "11111111-1111-4111-8111-111111111111";
const RECOVERY = "22222222-2222-4222-8222-222222222222";
const ENCRYPTION_KEY = Buffer.alloc(32, 73).toString("base64url");
const MIGRATIONS = path.join(__dirname, "..", "migrations");

function createDb() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  for (const file of fs.readdirSync(MIGRATIONS).filter(x => /^\d+_.*\.sql$/.test(x)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(MIGRATIONS, file), "utf8"));
  }
  const db = {
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() { return sqlite.prepare(sql).get(...values) ?? null; },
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

function seedApprovedRecovery(sqlite) {
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,'Recovery Owner','ACTIVE',?,?)"
  ).run(ACCOUNT, "TTRRECOVERY01", NOW, NOW);
  sqlite.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) " +
    "VALUES (?,?,'{}','old-key-thumbprint','ANDROID','Old phone','1.0.0',?,?,NULL,'PENDING_RECOVERY')"
  ).run(OLD_DEVICE, ACCOUNT, NOW, NOW);
  sqlite.prepare(
    "INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at,revoked_at) " +
    "VALUES ('old-key-history',?,'old-key-thumbprint','{}','REVOKED',?,?,?)"
  ).run(OLD_DEVICE, NOW, NOW, NOW);
  sqlite.prepare(
    "INSERT INTO session_families (id,account_id,device_id,created_at,last_activity_at,idle_expires_at,absolute_expires_at,revoked_at,revocation_reason) " +
    "VALUES ('old-family',?,?,?, ?,?,?,?, 'ACCOUNT_RECOVERY')"
  ).run(ACCOUNT, OLD_DEVICE, NOW, NOW, NOW + 10000, NOW + 90000, NOW);
  sqlite.prepare(
    "INSERT INTO auth_sessions (id,account_id,device_id,refresh_token_hash,created_at,expires_at,last_rotated_at,revoked_at,family_id,generation,absolute_expires_at,access_token_hash,access_expires_at,revocation_reason) " +
    "VALUES ('old-session',?,?, 'old-refresh-hash',?,?,?,?,'old-family',0,?,'old-access-hash',?,'ACCOUNT_RECOVERY')"
  ).run(ACCOUNT, OLD_DEVICE, NOW, NOW + 10000, NOW, NOW, NOW + 90000, NOW + 1000);
  sqlite.prepare(
    "INSERT INTO account_recoveries (recovery_id,account_id,requested_at,status,reason_code,old_device_id,new_device_id,verification_method,wait_until,risk_level,reviewed_by_account_id,completed_at,cancelled_at) " +
    "VALUES (?, ?, ?, 'REQUESTED','TEST_RECOVERY',?,NULL,'RECOVERY_CODE',NULL,'MEDIUM',NULL,NULL,NULL)"
  ).run(RECOVERY, ACCOUNT, NOW, OLD_DEVICE);
  sqlite.prepare(
    "UPDATE account_recoveries SET status='PENDING_WAIT',wait_until=? WHERE recovery_id=?"
  ).run(NOW + 86400, RECOVERY);
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES ('recovery-admin','TTRADMIN001','Recovery Admin','ACTIVE',?,?)"
  ).run(NOW, NOW);
  sqlite.prepare(
    "INSERT INTO admin_role_assignments (id,account_id,role,assigned_at,revoked_at,reason_code) VALUES ('recovery-admin-role','recovery-admin','SECURITY_ADMIN',?,NULL,'TEST')"
  ).run(NOW);
  sqlite.prepare(
    "UPDATE account_recoveries SET status='APPROVED',reviewed_by_account_id='recovery-admin',reason_code='TEST_APPROVED' WHERE recovery_id=?"
  ).run(RECOVERY);
}

async function makeInput(challenge, pair, jwk, idempotencyKey = Buffer.alloc(16, 9).toString("base64url"), timestamp = NOW + 86401) {
  const publicKey = { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y };
  const keyThumbprint = Buffer.from(await crypto.subtle.digest(
    "SHA-256", new TextEncoder().encode(JSON.stringify({
      crv: "P-256", kty: "EC", x: publicKey.x, y: publicKey.y,
    })),
  )).toString("base64url");
  const signed = JSON.stringify([
    "TikTokReader recovery device registration v1", RECOVERY,
    challenge.challengeId, challenge.challenge, keyThumbprint,
    "ANDROID", "Replacement Android", "1.0.0", timestamp, idempotencyKey,
  ]);
  const signature = Buffer.from(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, pair.privateKey, new TextEncoder().encode(signed),
  )).toString("base64url");
  return {
    recoveryId: RECOVERY, challengeId: challenge.challengeId,
    challenge: challenge.challenge, publicKey, platform: "ANDROID",
    label: "Replacement Android", appVersion: "1.0.0", timestamp,
    idempotencyKey, signature,
  };
}

async function setup(t) {
  const db = createDb();
  t.after(() => db.close());
  seedApprovedRecovery(db.sqlite);
  const challenge = await createRecoveryDeviceChallenge(db, RECOVERY, ACCOUNT, NOW + 86400);
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const jwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const input = await makeInput(challenge, pair, jwk);
  return { db, challenge, pair, jwk, input };
}

test("approved recovery atomically revokes old authority and activates one cryptographic replacement device", async t => {
  const { db, input } = await setup(t);
  const result = await completeRecoveryDeviceRegistration(db, ENCRYPTION_KEY, input, NOW + 86401);

  assert.equal(db.sqlite.prepare("SELECT status,revoked_at FROM devices WHERE id=?").get(OLD_DEVICE).status, "REVOKED");
  assert.equal(db.sqlite.prepare("SELECT status FROM device_key_history WHERE device_id=?").get(OLD_DEVICE).status, "REVOKED");
  assert.ok(db.sqlite.prepare("SELECT revoked_at FROM session_families WHERE id='old-family'").get().revoked_at);
  assert.ok(db.sqlite.prepare("SELECT revoked_at FROM auth_sessions WHERE id='old-session'").get().revoked_at);

  const device = db.sqlite.prepare("SELECT status,key_thumbprint FROM devices WHERE id=?").get(result.deviceId);
  assert.equal(device.status, "ACTIVE");
  assert.equal(device.key_thumbprint.length, 43);
  assert.equal(db.sqlite.prepare("SELECT status FROM device_key_history WHERE device_id=?").get(result.deviceId).status, "ACTIVE");
  assert.equal(db.sqlite.prepare("SELECT generation FROM auth_sessions WHERE id=?").get(result.sessionId).generation, 0);

  const recovery = db.sqlite.prepare("SELECT status,new_device_id,completed_at FROM account_recoveries WHERE recovery_id=?").get(RECOVERY);
  assert.equal(recovery.status, "COMPLETED");
  assert.equal(recovery.new_device_id, result.deviceId);
  assert.equal(recovery.completed_at, NOW + 86401);
  const lifecycleEvent = db.sqlite.prepare(
    "SELECT actor_type,actor_account_id,from_status,to_status FROM account_recovery_events WHERE recovery_id=? AND to_status='COMPLETED'"
  ).get(RECOVERY);
  assert.equal(lifecycleEvent.actor_type, "SYSTEM");
  assert.equal(lifecycleEvent.actor_account_id, null);
  assert.equal(lifecycleEvent.from_status, "APPROVED");
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM audit_events WHERE correlation_id=? AND action='ACCOUNT_RECOVERY_COMPLETED'").get(RECOVERY).n), 1);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM security_event_outbox WHERE aggregate_id=? AND event_type='ACCOUNT_RECOVERY_COMPLETED'").get(RECOVERY).n), 1);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM recovery_notifications WHERE recovery_id=? AND notification_type='ACCOUNT_RECOVERY_COMPLETED' AND status='PENDING'").get(RECOVERY).n), 1);
  const stored = db.sqlite.prepare("SELECT response_ciphertext FROM recovery_device_registration_requests WHERE recovery_id=?").get(RECOVERY);
  assert.ok(stored.response_ciphertext.startsWith("v1."));
  assert.equal(stored.response_ciphertext.includes(result.accessToken), false);
  assert.equal(stored.response_ciphertext.includes(result.refreshToken), false);
});

test("a bad proof or an early recovery cannot consume the challenge or alter device state", async t => {
  const { db, challenge, input } = await setup(t);
  await assert.rejects(
    createRecoveryDeviceChallenge(db, RECOVERY, ACCOUNT, NOW + 86399),
    error => error instanceof RecoveryDeviceError && error.code === "RECOVERY_NOT_APPROVED",
  );
  await assert.rejects(
    completeRecoveryDeviceRegistration(db, ENCRYPTION_KEY, { ...input, signature: Buffer.alloc(64, 1).toString("base64url") }, NOW + 86401),
    error => error instanceof RecoveryDeviceError && error.code === "INVALID_PROOF",
  );
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(challenge.challengeId).consumed_at, null);
  assert.equal(db.sqlite.prepare("SELECT status FROM account_recoveries WHERE recovery_id=?").get(RECOVERY).status, "APPROVED");
  assert.equal(db.sqlite.prepare("SELECT status FROM devices WHERE id=?").get(OLD_DEVICE).status, "PENDING_RECOVERY");
});

test("an exact retry returns the same credentials and cannot complete recovery twice", async t => {
  const { db, challenge, pair, jwk, input } = await setup(t);
  const first = await completeRecoveryDeviceRegistration(db, ENCRYPTION_KEY, input, NOW + 86401);
  const retry = await completeRecoveryDeviceRegistration(db, ENCRYPTION_KEY, input, NOW + 86402);
  assert.deepEqual(retry, first);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM devices WHERE account_id=?").get(ACCOUNT).n), 2);
  assert.equal(Number(db.sqlite.prepare("SELECT COUNT(*) AS n FROM auth_sessions WHERE account_id=? AND revoked_at IS NULL").get(ACCOUNT).n), 1);
  const secondRequest = await makeInput(
    challenge, pair, jwk, Buffer.alloc(16, 10).toString("base64url"), NOW + 86403,
  );
  await assert.rejects(
    completeRecoveryDeviceRegistration(db, ENCRYPTION_KEY, secondRequest, NOW + 86403),
    error => error instanceof RecoveryDeviceError && error.code === "CHALLENGE_NOT_AVAILABLE",
  );
});

test("expired recovery challenges can be replaced, but an unexpired challenge cannot be duplicated", async t => {
  const { db, challenge } = await setup(t);
  await assert.rejects(
    createRecoveryDeviceChallenge(db, RECOVERY, ACCOUNT, NOW + 86410),
    error => error instanceof RecoveryDeviceError && error.code === "CHALLENGE_NOT_AVAILABLE",
  );
  const renewedAt = NOW + 86400 + 121;
  const renewed = await createRecoveryDeviceChallenge(db, RECOVERY, ACCOUNT, renewedAt);
  assert.notEqual(renewed.challengeId, challenge.challengeId);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(challenge.challengeId).consumed_at, renewedAt);
  assert.equal(db.sqlite.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(renewed.challengeId).consumed_at, null);
});
