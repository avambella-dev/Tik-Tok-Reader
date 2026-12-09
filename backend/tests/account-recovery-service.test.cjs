const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  startAccountRecovery,
  cancelAccountRecovery,
  approveAccountRecovery,
  RecoveryLifecycleError,
} = require("../.test-build/security/account-recovery-service.js");

const ACCOUNT_ID = "account-recovery-lifecycle-1";
const DEVICE_ID = "11111111-1111-4111-8111-111111111111";

function createDatabase() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(migrations)
    .filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, name), "utf8"));
  }

  const database = {
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() { return sqlite.prepare(sql).get(...values) ?? null; },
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
  };
  return { sqlite, database };
}

function seedAccountAndDevice(sqlite, {
  accountId = ACCOUNT_ID,
  deviceId = DEVICE_ID,
  accountStatus = "ACTIVE",
  deviceStatus = "ACTIVE",
} = {}) {
  sqlite.prepare(
    `INSERT INTO accounts
      (id, ttr_id, public_alias, searchable, status, created_at, updated_at)
     VALUES (?, 'TTRRECOVERY1', 'Usuario-Recovery', 0, ?, 100, 100)`,
  ).run(accountId, accountStatus);
  sqlite.prepare(
    `INSERT INTO devices
      (id, account_id, public_key_jwk, key_thumbprint, platform, linked_at,
       last_seen_at, revoked_at, status)
     VALUES (?, ?, '{}', 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA', 'ANDROID', 100, 100, NULL, ?)`,
  ).run(deviceId, accountId, deviceStatus);
  if (accountStatus !== "ACTIVE" || deviceStatus !== "ACTIVE") return;
  sqlite.prepare(
    `INSERT INTO device_key_history
      (id, device_id, key_thumbprint, public_key_jwk, status, created_at, activated_at)
     VALUES (?, ?, 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA', '{}', 'ACTIVE', 100, 100)`,
  ).run("key-history-" + deviceId, deviceId);
  sqlite.prepare(
    `INSERT INTO auth_sessions
      (id, account_id, device_id, refresh_token_hash, created_at, expires_at,
       last_rotated_at, family_id, generation, absolute_expires_at,
       access_token_hash, access_expires_at)
     VALUES (?, ?, ?, ?, 100, 10000, 100, ?, 0, 90000, ?, 1000)`,
  ).run("session-" + deviceId, accountId, deviceId, "refresh-hash-" + deviceId, "family-" + deviceId, "access-hash-" + deviceId);
  sqlite.prepare(
    `INSERT INTO session_families
      (id, account_id, device_id, created_at, last_activity_at,
       idle_expires_at, absolute_expires_at)
     VALUES (?, ?, ?, 100, 100, 10000, 90000)`,
  ).run("family-" + deviceId, accountId, deviceId);
  sqlite.prepare(
    `INSERT INTO memberships
      (id, account_id, provider, provider_subject, plan, status, valid_from,
       valid_until, last_verified_at, provider_event_version, created_at, updated_at)
     VALUES (?, ?, 'DISCORD', '12345678901234567', 'FREE', 'ACTIVE', 100,
             NULL, 100, 0, 100, 100)`,
  ).run('membership-' + deviceId, accountId);
  sqlite.prepare(
    `INSERT INTO signing_key_registry
      (kid, environment, algorithm, public_jwk, status, valid_from,
       valid_until, revoked_at, root_signature, created_at)
     VALUES ('staging-key-1', 'staging', 'ES256', '{}', 'ACTIVE', 0,
             NULL, NULL, 'test-root-signature', 0)`,
  ).run();
  sqlite.prepare(
    `INSERT INTO lease_issuance_records
      (lease_id, account_id, device_id, policy_version, signing_key_id,
       lease_digest, issued_at, expires_at, revoked_at, environment,
       session_id, membership_id, membership_type, device_key_thumbprint)
     VALUES (?, ?, ?, 1, 'staging-key-1', ?, 100, 500, NULL, 'staging',
             ?, ?, 'FREE', 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA')`,
  ).run('lease-' + deviceId, accountId, deviceId, 'lease-digest-' + deviceId,
        'session-' + deviceId, 'membership-' + deviceId);
}

function input(overrides = {}) {
  return {
    accountId: ACCOUNT_ID,
    oldDeviceId: DEVICE_ID,
    verificationMethod: "DISCORD_REAUTH",
    riskLevel: "MEDIUM",
    reasonCode: "USER_REPORTED_LOST_DEVICE",
    ...overrides,
  };
}

test("low/medium-risk recovery atomically starts 24-hour wait and revokes old-device authority", async () => {
  const { sqlite, database } = createDatabase();
  seedAccountAndDevice(sqlite);
  const now = 1_800_000_000;
  const started = await startAccountRecovery(database, input(), now);

  assert.equal(started.status, "PENDING_WAIT");
  assert.equal(started.requestedAt, now);
  assert.equal(started.waitUntil, now + 86_400);
  assert.equal(sqlite.prepare(
    "SELECT status, wait_until FROM account_recoveries WHERE recovery_id = ?",
  ).get(started.recoveryId).status, "PENDING_WAIT");
  assert.equal(sqlite.prepare(
    "SELECT wait_until FROM account_recoveries WHERE recovery_id = ?",
  ).get(started.recoveryId).wait_until, now + 86_400);
  assert.equal(sqlite.prepare("SELECT status FROM devices WHERE id = ?").get(DEVICE_ID).status, "PENDING_RECOVERY");
  assert.equal(sqlite.prepare("SELECT status FROM device_key_history WHERE device_id = ?").get(DEVICE_ID).status, "REVOKED");

  const session = sqlite.prepare("SELECT revoked_at, revocation_reason FROM auth_sessions WHERE device_id = ?").get(DEVICE_ID);
  assert.equal(session.revoked_at, now);
  assert.equal(session.revocation_reason, "ACCOUNT_RECOVERY");
  const family = sqlite.prepare("SELECT revoked_at, revocation_reason FROM session_families WHERE device_id = ?").get(DEVICE_ID);
  assert.equal(family.revoked_at, now);
  assert.equal(family.revocation_reason, "ACCOUNT_RECOVERY");
  assert.equal(sqlite.prepare("SELECT revoked_at FROM lease_issuance_records WHERE device_id = ?").get(DEVICE_ID).revoked_at, now);

  const notification = sqlite.prepare(
    "SELECT channel, notification_type, status FROM recovery_notifications WHERE recovery_id = ?",
  ).get(started.recoveryId);
  assert.equal(notification.channel, "SECURITY_INBOX");
  assert.equal(notification.notification_type, "ACCOUNT_RECOVERY_STARTED");
  assert.equal(notification.status, "PENDING");
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM security_event_outbox WHERE aggregate_id = ?",
  ).get(started.recoveryId).n), 1);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM audit_events WHERE correlation_id = ? AND action = 'ACCOUNT_RECOVERY_STARTED'",
  ).get(started.recoveryId).n), 1);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM account_recovery_events WHERE recovery_id = ?",
  ).get(started.recoveryId).n), 2);
});

test("high risk requires manual review and critical risk freezes recovery without shortening safeguards", async () => {
  const high = createDatabase();
  seedAccountAndDevice(high.sqlite, {
    accountId: "account-high-risk",
    deviceId: "22222222-2222-4222-8222-222222222222",
  });
  const manual = await startAccountRecovery(high.database, input({
    accountId: "account-high-risk",
    oldDeviceId: "22222222-2222-4222-8222-222222222222",
    riskLevel: "HIGH",
  }), 1_800_000_100);
  assert.equal(manual.status, "MANUAL_REVIEW");
  assert.equal(manual.waitUntil, 1_800_000_100 + 86_400);

  const critical = createDatabase();
  seedAccountAndDevice(critical.sqlite, {
    accountId: "account-critical-risk",
    deviceId: "33333333-3333-4333-8333-333333333333",
  });
  const frozen = await startAccountRecovery(critical.database, input({
    accountId: "account-critical-risk",
    oldDeviceId: "33333333-3333-4333-8333-333333333333",
    riskLevel: "CRITICAL",
  }), 1_800_000_200);
  assert.equal(frozen.status, "FROZEN");
  assert.equal(frozen.waitUntil, 1_800_000_200 + 86_400);
  assert.equal(critical.sqlite.prepare(
    "SELECT status FROM devices WHERE id = ?",
  ).get("33333333-3333-4333-8333-333333333333").status, "PENDING_RECOVERY");
});

test("recovery cannot start for an inactive account or a non-active device", async () => {
  const inactive = createDatabase();
  seedAccountAndDevice(inactive.sqlite, { accountStatus: "SUSPENDED" });
  await assert.rejects(
    startAccountRecovery(inactive.database, input(), 1_800_000_300),
    error => error instanceof RecoveryLifecycleError && error.code === "RECOVERY_NOT_AVAILABLE",
  );
  assert.equal(Number(inactive.sqlite.prepare("SELECT COUNT(*) AS n FROM account_recoveries").get().n), 0);

  const revoked = createDatabase();
  seedAccountAndDevice(revoked.sqlite, { deviceStatus: "REVOKED" });
  await assert.rejects(
    startAccountRecovery(revoked.database, input(), 1_800_000_300),
    error => error instanceof RecoveryLifecycleError && error.code === "RECOVERY_NOT_AVAILABLE",
  );
  assert.equal(Number(revoked.sqlite.prepare("SELECT COUNT(*) AS n FROM account_recoveries").get().n), 0);
});

test("only one active recovery can exist per account under concurrent requests", async () => {
  const { sqlite, database } = createDatabase();
  seedAccountAndDevice(sqlite);
  const outcomes = await Promise.allSettled([
    startAccountRecovery(database, input(), 1_800_000_400),
    startAccountRecovery(database, input(), 1_800_000_401),
  ]);
  assert.equal(outcomes.filter(result => result.status === "fulfilled").length, 1);
  const rejected = outcomes.find(result => result.status === "rejected");
  assert.equal(rejected.reason instanceof RecoveryLifecycleError, true);
  assert.equal(rejected.reason.code, "RECOVERY_ALREADY_ACTIVE");
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM account_recoveries WHERE account_id = ? AND status IN ('REQUESTED','IDENTITY_VERIFICATION','PENDING_WAIT','MANUAL_REVIEW','APPROVED','FROZEN')",
  ).get(ACCOUNT_ID).n), 1);
});


test("only the reauthenticated owner can cancel recovery and the lost device stays restricted", async () => {
  const { sqlite, database } = createDatabase();
  seedAccountAndDevice(sqlite);
  const requestedAt = 1_800_000_500;
  const started = await startAccountRecovery(database, input(), requestedAt);

  assert.equal(await cancelAccountRecovery(
    database, started.recoveryId, "another-account", requestedAt + 10,
  ), false);
  assert.equal(sqlite.prepare(
    "SELECT status FROM account_recoveries WHERE recovery_id = ?",
  ).get(started.recoveryId).status, "PENDING_WAIT");

  const cancelledAt = requestedAt + 20;
  assert.equal(await cancelAccountRecovery(
    database, started.recoveryId, ACCOUNT_ID, cancelledAt,
  ), true);
  const recovery = sqlite.prepare(
    "SELECT status, cancelled_at, wait_until, reason_code FROM account_recoveries WHERE recovery_id = ?",
  ).get(started.recoveryId);
  assert.equal(recovery.status, "CANCELLED");
  assert.equal(recovery.cancelled_at, cancelledAt);
  assert.equal(recovery.wait_until, requestedAt + 86_400);
  assert.equal(recovery.reason_code, "USER_CANCELLED_RECOVERY");

  const device = sqlite.prepare("SELECT status FROM devices WHERE id = ?").get(DEVICE_ID);
  assert.equal(device.status, "PENDING_RECOVERY");
  assert.equal(sqlite.prepare(
    "SELECT status FROM device_key_history WHERE device_id = ?",
  ).get(DEVICE_ID).status, "REVOKED");

  const event = sqlite.prepare(
    "SELECT actor_type, actor_account_id, from_status, to_status FROM account_recovery_events WHERE recovery_id = ? AND to_status = 'CANCELLED'",
  ).get(started.recoveryId);
  assert.equal(event.actor_type, "ACCOUNT");
  assert.equal(event.actor_account_id, null);
  assert.equal(event.from_status, "PENDING_WAIT");

  const audit = sqlite.prepare(
    "SELECT actor_type, actor_id, action FROM audit_events WHERE correlation_id = ? AND action = 'ACCOUNT_RECOVERY_CANCELLED'",
  ).get(started.recoveryId);
  assert.equal(audit.actor_type, "USER");
  assert.equal(audit.actor_id, ACCOUNT_ID);
  assert.equal(audit.action, "ACCOUNT_RECOVERY_CANCELLED");
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM recovery_notifications WHERE recovery_id = ? AND notification_type = 'ACCOUNT_RECOVERY_CANCELLED'",
  ).get(started.recoveryId).n), 1);
  assert.equal(await cancelAccountRecovery(
    database, started.recoveryId, ACCOUNT_ID, cancelledAt + 1,
  ), false);
});


test("recovery approval requires active OWNER/SECURITY_ADMIN and the full 24-hour wait", async () => {
  const { sqlite, database } = createDatabase();
  seedAccountAndDevice(sqlite);
  sqlite.prepare(
    `INSERT INTO accounts
      (id, ttr_id, public_alias, searchable, status, created_at, updated_at)
     VALUES ('security-reviewer', 'TTRADMIN001', 'Security Reviewer', 0, 'ACTIVE', 100, 100)`,
  ).run();
  sqlite.prepare(
    `INSERT INTO admin_role_assignments
      (id, account_id, role, assigned_by_account_id, assigned_at, revoked_at, reason_code)
     VALUES ('admin-role-1', ?, 'SECURITY_ADMIN', NULL, 100, NULL, 'TEST_SETUP')`,
  ).run("security-reviewer");

  const requestedAt = 1_800_000_600;
  const started = await startAccountRecovery(database, input({ riskLevel: "HIGH" }), requestedAt);
  const approval = {
    recoveryId: started.recoveryId,
    reviewerAccountId: "security-reviewer",
    reasonCode: "IDENTITY_REVIEW_PASSED",
  };

  assert.equal(await approveAccountRecovery(database, approval, requestedAt + 86_399), false);
  assert.equal(sqlite.prepare(
    "SELECT status FROM account_recoveries WHERE recovery_id = ?",
  ).get(started.recoveryId).status, "MANUAL_REVIEW");

  assert.equal(await approveAccountRecovery(database, {
    ...approval, reviewerAccountId: ACCOUNT_ID,
  }, requestedAt + 86_400), false);

  assert.equal(await approveAccountRecovery(database, approval, requestedAt + 86_400), true);
  const recovery = sqlite.prepare(
    "SELECT status, reviewed_by_account_id, wait_until FROM account_recoveries WHERE recovery_id = ?",
  ).get(started.recoveryId);
  assert.equal(recovery.status, "APPROVED");
  assert.equal(recovery.reviewed_by_account_id, "security-reviewer");
  assert.equal(recovery.wait_until, requestedAt + 86_400);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM audit_events WHERE correlation_id = ? AND action = 'ACCOUNT_RECOVERY_APPROVED'",
  ).get(started.recoveryId).n), 1);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM security_event_outbox WHERE aggregate_id = ? AND event_type = 'ACCOUNT_RECOVERY_APPROVED'",
  ).get(started.recoveryId).n), 1);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM recovery_notifications WHERE recovery_id = ? AND notification_type = 'ACCOUNT_RECOVERY_APPROVED'",
  ).get(started.recoveryId).n), 1);
  assert.equal(await approveAccountRecovery(database, approval, requestedAt + 86_401), false);
});

test("critical frozen recovery cannot be approved through the ordinary review path", async () => {
  const { sqlite, database } = createDatabase();
  seedAccountAndDevice(sqlite);
  sqlite.prepare(
    `INSERT INTO accounts
      (id, ttr_id, public_alias, searchable, status, created_at, updated_at)
     VALUES ('security-owner', 'TTRADMIN002', 'Security Owner', 0, 'ACTIVE', 100, 100)`,
  ).run();
  sqlite.prepare(
    `INSERT INTO admin_role_assignments
      (id, account_id, role, assigned_by_account_id, assigned_at, revoked_at, reason_code)
     VALUES ('owner-role-1', 'security-owner', 'OWNER', NULL, 100, NULL, 'TEST_SETUP')`,
  ).run();
  const requestedAt = 1_800_000_700;
  const frozen = await startAccountRecovery(database, input({ riskLevel: "CRITICAL" }), requestedAt);
  assert.equal(await approveAccountRecovery(database, {
    recoveryId: frozen.recoveryId,
    reviewerAccountId: "security-owner",
    reasonCode: "REVIEW_PASSED",
  }, requestedAt + 86_400), false);
  assert.equal(sqlite.prepare(
    "SELECT status FROM account_recoveries WHERE recovery_id = ?",
  ).get(frozen.recoveryId).status, "FROZEN");
});
