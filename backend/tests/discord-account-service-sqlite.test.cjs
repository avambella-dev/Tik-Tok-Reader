const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  resolveOrCreateDiscordAccount,
  IdentityResolutionError,
} = require("../.test-build/identity/discord-account-service.js");

const NOW = 1_800_000_000;
const MIGRATIONS_DIR = path.join(__dirname, "..", "migrations");

function createD1Sqlite() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  for (const name of fs.readdirSync(MIGRATIONS_DIR)
    .filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(MIGRATIONS_DIR, name), "utf8"));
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

function count(sqlite, table) {
  return Number(sqlite.prepare(`SELECT COUNT(*) AS count FROM ${table}`).get().count);
}

test("creates one active account, Discord identity and FREE membership", async () => {
  const { sqlite, database } = createD1Sqlite();
  const result = await resolveOrCreateDiscordAccount(database, "12345678901234567", NOW);

  assert.equal(result.created, true);
  assert.ok(result.accountId);
  assert.match(result.ttrId, /^[A-Za-z0-9_-]{22}$/);
  assert.match(result.publicAlias, /^Usuario-[A-Za-z0-9_-]{8}$/);
  assert.equal(count(sqlite, "accounts"), 1);
  assert.equal(count(sqlite, "external_identities"), 1);
  assert.equal(count(sqlite, "memberships"), 1);
  const membership = sqlite.prepare(
    "SELECT plan, status FROM memberships WHERE account_id = ?",
  ).get(result.accountId);
  assert.equal(membership.plan, "FREE");
  assert.equal(membership.status, "ACTIVE");
  assert.equal(
    sqlite.prepare("SELECT provider_subject FROM external_identities WHERE account_id = ?").get(result.accountId).provider_subject,
    "12345678901234567",
  );
});

test("repeated verified callback resolves the same account without duplicating rows", async () => {
  const { sqlite, database } = createD1Sqlite();
  const first = await resolveOrCreateDiscordAccount(database, "12345678901234567", NOW);
  const second = await resolveOrCreateDiscordAccount(database, "12345678901234567", NOW + 1);

  assert.equal(second.created, false);
  assert.equal(second.accountId, first.accountId);
  assert.equal(second.ttrId, first.ttrId);
  assert.equal(count(sqlite, "accounts"), 1);
  assert.equal(count(sqlite, "external_identities"), 1);
  assert.equal(count(sqlite, "memberships"), 1);
});

test("concurrent callbacks for the same Discord subject create only one account", async () => {
  const { sqlite, database } = createD1Sqlite();
  const results = await Promise.all([
    resolveOrCreateDiscordAccount(database, "12345678901234567", NOW),
    resolveOrCreateDiscordAccount(database, "12345678901234567", NOW),
    resolveOrCreateDiscordAccount(database, "12345678901234567", NOW),
  ]);

  assert.equal(new Set(results.map(result => result.accountId)).size, 1);
  assert.equal(count(sqlite, "accounts"), 1);
  assert.equal(count(sqlite, "external_identities"), 1);
  assert.equal(count(sqlite, "memberships"), 1);
});

test("different Discord subjects resolve to different accounts", async () => {
  const { sqlite, database } = createD1Sqlite();
  const first = await resolveOrCreateDiscordAccount(database, "12345678901234567", NOW);
  const second = await resolveOrCreateDiscordAccount(database, "22345678901234567", NOW);

  assert.notEqual(first.accountId, second.accountId);
  assert.notEqual(first.ttrId, second.ttrId);
  assert.equal(count(sqlite, "accounts"), 2);
  assert.equal(count(sqlite, "external_identities"), 2);
  assert.equal(count(sqlite, "memberships"), 2);
});

test("suspended account cannot sign in through its existing Discord identity", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, "12345678901234567", NOW);
  sqlite.prepare("UPDATE accounts SET status = 'SUSPENDED' WHERE id = ?").run(account.accountId);

  await assert.rejects(
    resolveOrCreateDiscordAccount(database, "12345678901234567", NOW + 1),
    error => error instanceof IdentityResolutionError && error.code === "ACCOUNT_INACTIVE",
  );
  assert.equal(count(sqlite, "accounts"), 1);
});

test("unlinked Discord identity is not silently re-created or reassigned", async () => {
  const { sqlite, database } = createD1Sqlite();
  const account = await resolveOrCreateDiscordAccount(database, "12345678901234567", NOW);
  sqlite.prepare("UPDATE external_identities SET unlinked_at = ? WHERE account_id = ?")
    .run(NOW + 1, account.accountId);

  await assert.rejects(
    resolveOrCreateDiscordAccount(database, "12345678901234567", NOW + 2),
    error => error instanceof IdentityResolutionError && error.code === "IDENTITY_UNLINKED",
  );
  assert.equal(count(sqlite, "accounts"), 1);
  assert.equal(count(sqlite, "external_identities"), 1);
});

test("membership insert failure rolls back account and identity creation", async () => {
  const { sqlite, database } = createD1Sqlite();
  sqlite.exec(`CREATE TRIGGER fail_membership_insert BEFORE INSERT ON memberships
    BEGIN SELECT RAISE(ABORT, 'forced_membership_failure'); END`);

  await assert.rejects(
    resolveOrCreateDiscordAccount(database, "12345678901234567", NOW),
    error => error instanceof IdentityResolutionError && error.code === "ACCOUNT_RESOLUTION_FAILED",
  );
  assert.equal(count(sqlite, "accounts"), 0);
  assert.equal(count(sqlite, "external_identities"), 0);
  assert.equal(count(sqlite, "memberships"), 0);
});

test("rejects empty, malformed or unverified-looking provider subjects", async () => {
  const { sqlite, database } = createD1Sqlite();
  for (const subject of ["", "123", "1234567890123456", "123456789012345678901", "discord-user"]) {
    await assert.rejects(
      resolveOrCreateDiscordAccount(database, subject, NOW),
      error => error instanceof IdentityResolutionError && error.code === "INVALID_PROVIDER_SUBJECT",
    );
  }
  assert.equal(count(sqlite, "accounts"), 0);
  assert.equal(count(sqlite, "external_identities"), 0);
});

test("does not expose provider subject in the resolved account object", async () => {
  const { database } = createD1Sqlite();
  const result = await resolveOrCreateDiscordAccount(database, "12345678901234567", NOW);
  assert.deepEqual(Object.keys(result).sort(), ["accountId", "created", "publicAlias", "ttrId"]);
  assert.equal(JSON.stringify(result).includes("12345678901234567"), false);
});
