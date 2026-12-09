const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { startAccountRecovery } = require("../.test-build/security/account-recovery-service.js");
const {
  performDiscordRecoveryAction,
  DiscordRecoveryActionError,
} = require("../.test-build/security/discord-recovery-action.js");

function createDatabase() {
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
  };
  return { db, sqlite, close: () => sqlite.close() };
}
async function setup(t) {
  const { db, sqlite, close } = createDatabase();
  t.after(close);
  const accountId = "discord-recovery-owner";
  const discordId = "12345678901234567";
  const deviceId = "11111111-1111-4111-8111-111111111111";
  const now = 1_800_000_000;
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,'Owner','ACTIVE',?,?)",
  ).run(accountId, "TTRDISCORDOWNER", now, now);
  sqlite.prepare(
    "INSERT INTO external_identities (id,account_id,provider,provider_subject,linked_at,verified_at,unlinked_at) VALUES (?,?,'DISCORD',?,?,?,NULL)",
  ).run(crypto.randomUUID(), accountId, discordId, now, now);
  sqlite.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) VALUES (?,?,'{}','owner-key','ANDROID','Lost','1.0.0',?,?,NULL,'ACTIVE')",
  ).run(deviceId, accountId, now, now);
  const started = await startAccountRecovery(db, {
    accountId, oldDeviceId: deviceId, verificationMethod: "DISCORD_REAUTH",
    riskLevel: "MEDIUM", reasonCode: "USER_REPORTED_LOST_DEVICE",
  }, now);
  return { db, sqlite, accountId, discordId, recoveryId: started.recoveryId, now };
}

test("only the linked Discord identity can read recovery status", async t => {
  const { db, accountId, discordId, recoveryId, now } = await setup(t);
  const result = await performDiscordRecoveryAction(db, recoveryId, "STATUS", discordId, now + 10);
  assert.equal(result.recoveryId, recoveryId);
  assert.equal(result.status, "PENDING_WAIT");
  assert.equal(result.waitUntil, now + 86_400);
  assert.equal(result.oldDeviceRestricted, true);
  await assert.rejects(
    performDiscordRecoveryAction(db, recoveryId, "STATUS", "12345678901234568", now + 10),
    error => error instanceof DiscordRecoveryActionError && error.code === "DISCORD_IDENTITY_NOT_LINKED",
  );
});

test("fresh Discord reauthentication cancels recovery but never restores the lost device", async t => {
  const { db, sqlite, accountId, discordId, recoveryId, now } = await setup(t);
  const result = await performDiscordRecoveryAction(db, recoveryId, "CANCEL", discordId, now + 20);
  assert.equal(result.status, "CANCELLED");
  assert.equal(result.cancelled, true);
  assert.equal(result.oldDeviceRestricted, true);
  assert.equal(sqlite.prepare("SELECT status FROM devices WHERE account_id=?").get(accountId).status, "PENDING_RECOVERY");
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM audit_events WHERE correlation_id=? AND action='ACCOUNT_RECOVERY_CANCELLED'").get(recoveryId).n), 1);
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM recovery_notifications WHERE recovery_id=? AND notification_type='ACCOUNT_RECOVERY_CANCELLED'").get(recoveryId).n), 1);
});

test("a Discord identity that was unlinked cannot cancel an account recovery", async t => {
  const { db, sqlite, accountId, discordId, recoveryId, now } = await setup(t);
  sqlite.prepare("UPDATE external_identities SET unlinked_at=? WHERE provider='DISCORD' AND provider_subject=?").run(now + 1, discordId);
  await assert.rejects(
    performDiscordRecoveryAction(db, recoveryId, "CANCEL", discordId, now + 20),
    error => error instanceof DiscordRecoveryActionError && error.code === "DISCORD_IDENTITY_NOT_LINKED",
  );
  assert.equal(sqlite.prepare("SELECT status FROM account_recoveries WHERE recovery_id=?").get(recoveryId).status, "PENDING_WAIT");
});

test("repeated cancellation is idempotently reported without duplicate audit or notifications", async t => {
  const { db, sqlite, recoveryId, discordId, now } = await setup(t);
  const first = await performDiscordRecoveryAction(db, recoveryId, "CANCEL", discordId, now + 20);
  const second = await performDiscordRecoveryAction(db, recoveryId, "CANCEL", discordId, now + 30);
  assert.equal(first.cancelled, true);
  assert.equal(second.cancelled, false);
  assert.equal(second.status, "CANCELLED");
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM audit_events WHERE correlation_id=? AND action='ACCOUNT_RECOVERY_CANCELLED'").get(recoveryId).n), 1);
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM recovery_notifications WHERE recovery_id=? AND notification_type='ACCOUNT_RECOVERY_CANCELLED'").get(recoveryId).n), 1);
});

test("Discord reauthentication issues a new-device challenge only after approval and the full wait", async t => {
  const { db, sqlite, discordId, recoveryId, now } = await setup(t);
  sqlite.prepare("UPDATE account_recoveries SET status='APPROVED',reason_code='TEST_APPROVED' WHERE recovery_id=?")
    .run(recoveryId);
  const result = await performDiscordRecoveryAction(db, recoveryId, "CHALLENGE", discordId, now + 86400);
  assert.equal(result.action, "CHALLENGE");
  assert.equal(result.status, "APPROVED");
  assert.ok(result.challengeId);
  assert.equal(result.challenge.length, 43);
  assert.equal(result.expiresAt, now + 86400 + 120);
  const stored = sqlite.prepare("SELECT purpose,recovery_id,consumed_at FROM device_challenges WHERE id=?").get(result.challengeId);
  assert.equal(stored.purpose, "RECOVERY");
  assert.equal(stored.recovery_id, recoveryId);
  assert.equal(stored.consumed_at, null);
});
