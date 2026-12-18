const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { resolveOrCreateDiscordAccount } = require("../.test-build/identity/discord-account-service.js");
const {
  syncDiscordMembership,
  DiscordMembershipSyncError,
} = require("../.test-build/identity/discord-membership-sync.js");

const NOW = 1_800_000_000;
const SUBJECT = "123456789012345678";

function createD1Sqlite() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const dir = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(dir).filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(dir, name), "utf8"));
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
  return {
    sqlite,
    database: {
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
    },
  };
}

test("a verified Discord identity remains FREE without the paid role", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const result = await syncDiscordMembership(database, account.accountId, SUBJECT, false, NOW + 1);

  assert.equal(result.plan, "FREE");
  assert.equal(result.changed, true);
  const rows = sqlite.prepare(
    "SELECT id,provider,provider_subject,plan,status FROM memberships WHERE account_id=?",
  ).all(account.accountId);
  assert.equal(rows.length, 1);
  assert.equal(rows[0].provider, "DISCORD");
  assert.equal(rows[0].provider_subject, SUBJECT);
  assert.equal(rows[0].plan, "FREE");
  assert.equal(rows[0].status, "ACTIVE");
});

test("only a server-confirmed Discord role upgrades FREE to FULL", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const free = await syncDiscordMembership(database, account.accountId, SUBJECT, false, NOW + 1);
  const full = await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 2);

  assert.equal(full.plan, "FULL");
  assert.equal(full.membershipId, free.membershipId);
  assert.equal(full.changed, true);
  const row = sqlite.prepare(
    "SELECT plan,status,last_verified_at FROM memberships WHERE id=?",
  ).get(full.membershipId);
  assert.equal(row.plan, "FULL");
  assert.equal(row.status, "ACTIVE");
  assert.equal(row.last_verified_at, NOW + 2);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM memberships WHERE account_id=? AND provider='DISCORD' AND plan IN ('FREE','FULL') AND status='ACTIVE'",
  ).get(account.accountId).n), 1);
});

test("a later verified role loss downgrades FULL to FREE without deleting identity", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const full = await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 1);
  const free = await syncDiscordMembership(database, account.accountId, SUBJECT, false, NOW + 2);

  assert.equal(free.plan, "FREE");
  assert.equal(free.membershipId, full.membershipId);
  assert.equal(free.changed, true);
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM accounts").get().n), 1);
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM external_identities").get().n), 1);
  assert.equal(sqlite.prepare("SELECT plan FROM memberships WHERE id=?").get(free.membershipId).plan, "FREE");
});

test("repeated identical role observations are idempotent", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const first = await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 1);
  const second = await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 2);

  assert.equal(first.membershipId, second.membershipId);
  assert.equal(second.plan, "FULL");
  assert.equal(second.changed, false);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM memberships WHERE account_id=? AND provider='DISCORD'",
  ).get(account.accountId).n), 1);
});

test("Discord FULL replacement period remains stable and rotates only after verified role loss and regain", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const first = await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 1);
  const firstPeriod = sqlite.prepare(
    "SELECT provider_period_id FROM memberships WHERE id=?",
  ).get(first.membershipId).provider_period_id;

  assert.equal(typeof firstPeriod, "string");
  assert.match(firstPeriod, /^DISCORD_ROLE_GRANT:/);

  await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 2);
  const repeatedPeriod = sqlite.prepare(
    "SELECT provider_period_id FROM memberships WHERE id=?",
  ).get(first.membershipId).provider_period_id;
  assert.equal(repeatedPeriod, firstPeriod);

  await syncDiscordMembership(database, account.accountId, SUBJECT, false, NOW + 3);
  assert.equal(sqlite.prepare(
    "SELECT provider_period_id FROM memberships WHERE id=?",
  ).get(first.membershipId).provider_period_id, null);

  await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 4);
  const renewedPeriod = sqlite.prepare(
    "SELECT provider_period_id FROM memberships WHERE id=?",
  ).get(first.membershipId).provider_period_id;
  assert.equal(typeof renewedPeriod, "string");
  assert.notEqual(renewedPeriod, firstPeriod);
  sqlite.close();
});

test("legacy active FULL memberships receive one stable replacement period on verification", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const full = await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 1);
  sqlite.prepare("UPDATE memberships SET provider_period_id=NULL WHERE id=?").run(full.membershipId);

  await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 2);
  const firstBackfill = sqlite.prepare(
    "SELECT provider_period_id FROM memberships WHERE id=?",
  ).get(full.membershipId).provider_period_id;
  assert.equal(typeof firstBackfill, "string");
  assert.match(firstBackfill, /^DISCORD_ROLE_GRANT:/);

  await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 3);
  const secondBackfill = sqlite.prepare(
    "SELECT provider_period_id FROM memberships WHERE id=?",
  ).get(full.membershipId).provider_period_id;
  assert.equal(secondBackfill, firstBackfill);
  sqlite.close();
});

test("membership synchronization refuses unknown or inactive accounts", async () => {
  const { database } = createD1Sqlite();
  await assert.rejects(
    syncDiscordMembership(database, "missing-account", SUBJECT, true, NOW),
    error => error instanceof DiscordMembershipSyncError && error.code === "ACCOUNT_UNAVAILABLE",
  );
  await assert.rejects(
    syncDiscordMembership(database, "missing-account", "invalid", true, NOW),
    error => error instanceof DiscordMembershipSyncError && error.code === "INVALID_INPUT",
  );
});

test("a verified downgrade revokes outstanding FULL lease records atomically", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const full = await syncDiscordMembership(database, account.accountId, SUBJECT, true, NOW + 1);
  const deviceId = "device-membership-test";
  const sessionId = "session-membership-test";
  const thumbprint = "a".repeat(43);

  sqlite.exec("DROP TRIGGER trg_lease_issuance_integrity");
  sqlite.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,linked_at,last_seen_at) " +
    "VALUES (?,?,?,?,'ANDROID',?,?)",
  ).run(deviceId, account.accountId, "{}", thumbprint, NOW, NOW);
  sqlite.prepare(
    "INSERT INTO auth_sessions (id,account_id,device_id,refresh_token_hash,created_at,expires_at,last_rotated_at) " +
    "VALUES (?,?,?,?,?,?,?)",
  ).run(sessionId, account.accountId, deviceId, "refresh-hash-membership-test", NOW, NOW + 86400, NOW);
  sqlite.prepare(
    "INSERT INTO lease_issuance_records " +
    "(lease_id,account_id,device_id,policy_version,signing_key_id,lease_digest,issued_at,expires_at,revoked_at," +
    "environment,session_id,membership_id,membership_type,device_key_thumbprint,revocation_reason) " +
    "VALUES (?,?,?,?,?,?,?,?,NULL,'staging',?,?, 'FULL',?,NULL)",
  ).run(
    "lease-membership-test", account.accountId, deviceId, 1, "test-kid",
    "lease-digest-membership-test", NOW + 1, NOW + 3600, sessionId, full.membershipId, thumbprint,
  );

  await syncDiscordMembership(database, account.accountId, SUBJECT, false, NOW + 2);
  const lease = sqlite.prepare(
    "SELECT revoked_at,revocation_reason FROM lease_issuance_records WHERE lease_id=?",
  ).get("lease-membership-test");
  assert.equal(lease.revoked_at, NOW + 2);
  assert.equal(lease.revocation_reason, "DISCORD_MEMBERSHIP_CHANGED");
});


test("verified FULL-to-FREE downgrade revokes the host guest, guest membership, and guest lease atomically", async () => {
  const { sqlite, database } = createD1Sqlite();
  const host = await resolveOrCreateDiscordAccount(database, SUBJECT, NOW);
  const full = await syncDiscordMembership(database, host.accountId, SUBJECT, true, NOW + 1);
  const guestId = "guest-account-membership-test";
  const guestTtrId = "TTRGUEST0001";
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)",
  ).run(guestId, guestTtrId, "Guest", NOW, NOW);
  sqlite.prepare(
    "INSERT INTO invitations (id,principal_account_id,invitee_account_id,token_hash,status,created_at,expires_at,responded_at) " +
    "VALUES ('guest-invitation-test',?,?,'guest-invitation-hash','PENDING',?,?,NULL)",
  ).run(host.accountId, guestId, NOW, NOW + 86400);
  sqlite.prepare(
    "UPDATE invitations SET status='ACCEPTED',responded_at=? WHERE id='guest-invitation-test'",
  ).run(NOW + 1);
  sqlite.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) " +
    "VALUES ('guest-relationship-test',?,?,'ACTIVE',?,'guest-invitation-test')",
  ).run(host.accountId, guestId, NOW + 1);
  sqlite.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,status,valid_from,valid_until,last_verified_at,provider_event_version,created_at,updated_at) " +
    "VALUES ('guest-membership-test',?, 'OWNER_GRANT',NULL,'GUEST','ACTIVE',?,NULL,NULL,0,?,?)",
  ).run(guestId, NOW + 1, NOW, NOW);

  const deviceId = "guest-device-membership-test";
  const sessionId = "guest-session-membership-test";
  const thumbprint = "b".repeat(43);
  sqlite.exec("DROP TRIGGER trg_lease_issuance_integrity");
  sqlite.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,linked_at,last_seen_at) " +
    "VALUES (?,?,?,?,'ANDROID',?,?)",
  ).run(deviceId, guestId, "{}", thumbprint, NOW, NOW);
  sqlite.prepare(
    "INSERT INTO auth_sessions (id,account_id,device_id,refresh_token_hash,created_at,expires_at,last_rotated_at) " +
    "VALUES (?,?,?,?,?,?,?)",
  ).run(sessionId, guestId, deviceId, "guest-refresh-hash", NOW, NOW + 86400, NOW);
  sqlite.prepare(
    "INSERT INTO lease_issuance_records " +
    "(lease_id,account_id,device_id,policy_version,signing_key_id,lease_digest,issued_at,expires_at,revoked_at," +
    "environment,session_id,membership_id,membership_type,device_key_thumbprint,revocation_reason) " +
    "VALUES (?,?,?,?,?,?,?,?,NULL,'staging',?,?, 'GUEST',?,NULL)",
  ).run(
    "guest-lease-test", guestId, deviceId, 1, "test-kid",
    "guest-lease-digest", NOW + 1, NOW + 3600, sessionId, "guest-membership-test", thumbprint,
  );

  await syncDiscordMembership(database, host.accountId, SUBJECT, false, NOW + 2);

  const relationship = sqlite.prepare(
    "SELECT status,revoked_at FROM guest_relationships WHERE id='guest-relationship-test'",
  ).get();
  assert.equal(relationship.status, "REVOKED");
  assert.equal(relationship.revoked_at, NOW + 2);
  const membership = sqlite.prepare(
    "SELECT plan,status FROM memberships WHERE id='guest-membership-test'",
  ).get();
  assert.equal(membership.plan, "GUEST");
  assert.equal(membership.status, "REVOKED");
  const lease = sqlite.prepare(
    "SELECT revoked_at,revocation_reason FROM lease_issuance_records WHERE lease_id='guest-lease-test'",
  ).get();
  assert.equal(lease.revoked_at, NOW + 2);
  assert.equal(lease.revocation_reason, "GUEST_HOST_MEMBERSHIP_CHANGED");
  assert.equal(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM guest_relationships WHERE principal_account_id=? AND status='ACTIVE'",
  ).get(host.accountId).n, 0);
});
