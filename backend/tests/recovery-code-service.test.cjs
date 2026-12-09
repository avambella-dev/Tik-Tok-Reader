const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  issueRecoveryCodes,
  consumeRecoveryCode,
  RecoveryCodeError,
} = require("../.test-build/security/recovery-code-service.js");

function createDatabase() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(migrations)
    .filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, name), "utf8"));
  }

  function statement(sql) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) ?? null; },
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
  };

  // Expose SQL metadata only to the in-memory test adapter.
  const prepare = database.prepare;
  database.prepare = sql => {
    const result = prepare(sql);
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) ?? null; },
      _sql: sql,
      _values: () => values,
    };
  };
  return { sqlite, database };
}

function addAccount(sqlite, id = "account-recovery-1", status = "ACTIVE") {
  sqlite.prepare(
    `INSERT INTO accounts (id, ttr_id, public_alias, searchable, status, created_at, updated_at)
     VALUES (?, 'TTR12345678', 'Usuario-Test', 0, ?, 100, 100)`,
  ).run(id, status);
}

function keyRing(version = 1, keys = {}) {
  const selected = new Uint8Array(32).fill(version + 10);
  return { currentVersion: version, keys: { ...keys, [version]: selected } };
}

test("issues exactly ten 128-bit codes and stores only versioned HMAC verifiers", async () => {
  const { sqlite, database } = createDatabase();
  addAccount(sqlite);
  const ring = keyRing();
  const issued = await issueRecoveryCodes(database, "account-recovery-1", ring, 200);

  assert.equal(issued.codes.length, 10);
  assert.equal(issued.keyVersion, 1);
  assert.equal(issued.issuedAt, 200);
  assert.equal(new Set(issued.codes).size, 10);
  for (const code of issued.codes) {
    assert.match(code, /^TTR-(?:[0-9A-HJKMNP-TV-Z]{5}-){4}[0-9A-HJKMNP-TV-Z]$/);
  }

  const rows = sqlite.prepare(
    "SELECT code_hash, verifier_key_version FROM recovery_codes ORDER BY created_at, id",
  ).all();
  assert.equal(rows.length, 10);
  assert.equal(rows.every(row => row.verifier_key_version === 1), true);
  for (const row of rows) {
    assert.equal(issued.codes.includes(row.code_hash), false);
    assert.match(row.code_hash, /^[A-Za-z0-9_-]{43}$/);
  }
});

test("a recovery code is consumed once and cannot be replayed", async () => {
  const { sqlite, database } = createDatabase();
  addAccount(sqlite);
  const issued = await issueRecoveryCodes(database, "account-recovery-1", keyRing(), 300);
  const first = await consumeRecoveryCode(database, issued.codes[0], keyRing(), 301);
  assert.deepEqual(first, { accountId: "account-recovery-1", keyVersion: 1 });
  assert.equal(await consumeRecoveryCode(database, issued.codes[0], keyRing(), 302), null);
  assert.equal(await consumeRecoveryCode(database, "not-a-recovery-code", keyRing(), 302), null);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM recovery_codes WHERE used_at = 301",
  ).get().n), 1);
});

test("regeneration invalidates every unused code from the previous batch", async () => {
  const { sqlite, database } = createDatabase();
  addAccount(sqlite);
  const ring = keyRing();
  const first = await issueRecoveryCodes(database, "account-recovery-1", ring, 400);
  await consumeRecoveryCode(database, first.codes[0], ring, 401);
  const second = await issueRecoveryCodes(database, "account-recovery-1", ring, 500);

  assert.equal(second.codes.length, 10);
  assert.equal(await consumeRecoveryCode(database, first.codes[1], ring, 501), null);
  assert.deepEqual(
    await consumeRecoveryCode(database, second.codes[0], ring, 501),
    { accountId: "account-recovery-1", keyVersion: 1 },
  );
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM recovery_codes WHERE invalidated_at = 500",
  ).get().n), 9);
  assert.equal(Number(sqlite.prepare(
    "SELECT COUNT(*) AS n FROM recovery_codes WHERE used_at = 401",
  ).get().n), 1);
});

test("versioned key ring continues verifying old codes while issuing with the new key", async () => {
  const { sqlite, database } = createDatabase();
  addAccount(sqlite);
  const oldKey = new Uint8Array(32).fill(11);
  const oldRing = { currentVersion: 1, keys: { 1: oldKey } };
  const oldBatch = await issueRecoveryCodes(database, "account-recovery-1", oldRing, 600);

  const newKey = new Uint8Array(32).fill(12);
  const rotatedRing = { currentVersion: 2, keys: { 1: oldKey, 2: newKey } };
  assert.deepEqual(
    await consumeRecoveryCode(database, oldBatch.codes[0], rotatedRing, 601),
    { accountId: "account-recovery-1", keyVersion: 1 },
  );
  const newBatch = await issueRecoveryCodes(database, "account-recovery-1", rotatedRing, 700);
  assert.equal(newBatch.keyVersion, 2);
  assert.deepEqual(
    await consumeRecoveryCode(database, newBatch.codes[0], rotatedRing, 701),
    { accountId: "account-recovery-1", keyVersion: 2 },
  );
});

test("recovery codes cannot be issued to an inactive account or without a valid key", async () => {
  const { sqlite, database } = createDatabase();
  addAccount(sqlite, "account-recovery-1", "SUSPENDED");

  await assert.rejects(
    issueRecoveryCodes(database, "account-recovery-1", keyRing(), 800),
    error => error instanceof RecoveryCodeError && error.code === "ACCOUNT_NOT_ACTIVE",
  );
  await assert.rejects(
    issueRecoveryCodes(database, "account-recovery-1", {
      currentVersion: 1, keys: { 1: new Uint8Array(16) },
    }, 800),
    error => error instanceof RecoveryCodeError && error.code === "KEY_CONFIGURATION_INVALID",
  );
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM recovery_codes").get().n), 0);
});
