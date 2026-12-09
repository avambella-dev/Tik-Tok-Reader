const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  createNativeLoginAttempt,
  verifyNativeLoginAttempt,
  verifyNativeLoginAttemptFromOAuth,
  cancelNativeLoginAttempt,
  getNativeLoginAttemptStatus,
  finalizeNativeLoginAttempt,
  consumeNativeBootstrapCredential,
  NativeLoginError,
} = require("../.test-build/security/native-login-service.js");

const NOW = 1_800_000_000;
const MIGRATIONS_DIR = path.join(__dirname, "..", "migrations");

function base64Url(bytes) {
  return Buffer.from(bytes).toString("base64url");
}

function randomSecret() {
  return base64Url(webcrypto.getRandomValues(new Uint8Array(32)));
}

async function challengeFor(verifier) {
  const digest = await webcrypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier));
  return base64Url(new Uint8Array(digest));
}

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

function insertActiveAccount(sqlite, accountId = "account-native-test") {
  sqlite.prepare(
    `INSERT INTO accounts
      (id, ttr_id, public_alias, status, created_at, updated_at)
     VALUES (?, ?, ?, 'ACTIVE', ?, ?)`,
  ).run(accountId, "TTR-NATIVE-TEST01", "Usuario-Test", NOW, NOW);
  return accountId;
}

async function setupVerifiedAttempt(database, accountId) {
  const pollingSecret = randomSecret();
  const verifier = randomSecret();
  const challenge = await challengeFor(verifier);
  const attempt = await createNativeLoginAttempt(database, pollingSecret, challenge, NOW);
  assert.equal(await verifyNativeLoginAttempt(
    database, attempt.attemptId, pollingSecret, accountId, NOW + 1,
  ), true);
  return { ...attempt, pollingSecret, verifier };
}

function count(sqlite, table) {
  return Number(sqlite.prepare(`SELECT COUNT(*) AS count FROM ${table}`).get().count);
}

test("creates a ten-minute attempt and stores only the polling-secret digest", async () => {
  const { sqlite, database } = createD1Sqlite();
  const pollingSecret = randomSecret();
  const verifier = randomSecret();
  const challenge = await challengeFor(verifier);
  const attempt = await createNativeLoginAttempt(database, pollingSecret, challenge, NOW);

  assert.match(attempt.attemptId, /^[0-9a-f-]{36}$/i);
  assert.equal(attempt.expiresAt, NOW + 600);
  const row = sqlite.prepare("SELECT * FROM native_login_attempts WHERE id = ?").get(attempt.attemptId);
  assert.equal(row.status, "PENDING");
  assert.equal(row.polling_secret_hash === pollingSecret, false);
  assert.equal(row.pkce_challenge, challenge);
  assert.equal(row.account_id, null);
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 0);
});

test("rejects malformed polling secrets and PKCE challenges", async () => {
  const { sqlite, database } = createD1Sqlite();
  await assert.rejects(
    createNativeLoginAttempt(database, "short", "short", NOW),
    error => error instanceof NativeLoginError && error.code === "INVALID_INPUT",
  );
  assert.equal(count(sqlite, "native_login_attempts"), 0);
});

test("only the holder of the polling secret can observe and verify the attempt", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const pollingSecret = randomSecret();
  const verifier = randomSecret();
  const challenge = await challengeFor(verifier);
  const attempt = await createNativeLoginAttempt(database, pollingSecret, challenge, NOW);

  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, randomSecret(), NOW + 1,
  ), null);
  assert.equal(await verifyNativeLoginAttempt(
    database, attempt.attemptId, randomSecret(), accountId, NOW + 1,
  ), false);
  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, pollingSecret, NOW + 1,
  ), "PENDING");
  assert.equal(await verifyNativeLoginAttempt(
    database, attempt.attemptId, pollingSecret, accountId, NOW + 2,
  ), true);
  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, pollingSecret, NOW + 2,
  ), "VERIFIED");
});

test("PKCE finalization issues one opaque bootstrap credential with a 60-second TTL", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const attempt = await setupVerifiedAttempt(database, accountId);
  const result = await finalizeNativeLoginAttempt(
    database, attempt.attemptId, attempt.pollingSecret, attempt.verifier, NOW + 2,
  );

  assert.match(result.bootstrapCredential, /^[A-Za-z0-9_-]{43}$/);
  assert.equal(result.expiresAt, NOW + 62);
  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, attempt.pollingSecret, NOW + 2,
  ), "CONSUMED");

  const stored = sqlite.prepare(
    "SELECT credential_hash, expires_at, consumed_at FROM native_bootstrap_credentials WHERE login_attempt_id = ?",
  ).get(attempt.attemptId);
  assert.notEqual(stored.credential_hash, result.bootstrapCredential);
  assert.equal(stored.expires_at, result.expiresAt);
  assert.equal(stored.consumed_at, null);
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 1);
});

test("rejects a wrong PKCE verifier without consuming the verified attempt", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const attempt = await setupVerifiedAttempt(database, accountId);

  await assert.rejects(
    finalizeNativeLoginAttempt(database, attempt.attemptId, attempt.pollingSecret, randomSecret(), NOW + 2),
    error => error instanceof NativeLoginError && error.code === "PKCE_VERIFICATION_FAILED",
  );
  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, attempt.pollingSecret, NOW + 2,
  ), "VERIFIED");
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 0);
});

test("bootstrap credential is consumed exactly once", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const attempt = await setupVerifiedAttempt(database, accountId);
  const result = await finalizeNativeLoginAttempt(
    database, attempt.attemptId, attempt.pollingSecret, attempt.verifier, NOW + 2,
  );

  assert.deepEqual(
    await consumeNativeBootstrapCredential(database, result.bootstrapCredential, NOW + 3),
    { accountId },
  );
  assert.equal(await consumeNativeBootstrapCredential(
    database, result.bootstrapCredential, NOW + 4,
  ), null);
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 1);
});

test("expired attempts cannot be verified or finalized", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const pollingSecret = randomSecret();
  const verifier = randomSecret();
  const attempt = await createNativeLoginAttempt(
    database, pollingSecret, await challengeFor(verifier), NOW,
  );

  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, pollingSecret, NOW + 601,
  ), "EXPIRED");
  assert.equal(await verifyNativeLoginAttempt(
    database, attempt.attemptId, pollingSecret, accountId, NOW + 601,
  ), false);
  assert.equal(sqlite.prepare(
    "SELECT status FROM native_login_attempts WHERE id = ?",
  ).get(attempt.attemptId).status, "EXPIRED");
});

test("suspended accounts cannot verify or consume a bootstrap credential", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const attempt = await setupVerifiedAttempt(database, accountId);
  sqlite.prepare("UPDATE accounts SET status = 'SUSPENDED' WHERE id = ?").run(accountId);

  await assert.rejects(
    finalizeNativeLoginAttempt(database, attempt.attemptId, attempt.pollingSecret, attempt.verifier, NOW + 2),
    error => error instanceof NativeLoginError && error.code === "BOOTSTRAP_ISSUANCE_FAILED",
  );
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 0);
});

test("concurrent finalization can issue at most one bootstrap credential", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const attempt = await setupVerifiedAttempt(database, accountId);

  const results = await Promise.allSettled([
    finalizeNativeLoginAttempt(database, attempt.attemptId, attempt.pollingSecret, attempt.verifier, NOW + 2),
    finalizeNativeLoginAttempt(database, attempt.attemptId, attempt.pollingSecret, attempt.verifier, NOW + 2),
  ]);

  assert.equal(results.filter(result => result.status === "fulfilled").length, 1);
  assert.equal(results.filter(result => result.status === "rejected").length, 1);
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 1);
  assert.equal(sqlite.prepare(
    "SELECT status FROM native_login_attempts WHERE id = ?",
  ).get(attempt.attemptId).status, "CONSUMED");
});


test("only the server-side consumed OAuth handoff can verify by attempt ID", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const pollingSecret = randomSecret();
  const verifier = randomSecret();
  const attempt = await createNativeLoginAttempt(
    database, pollingSecret, await challengeFor(verifier), NOW,
  );

  assert.equal(await verifyNativeLoginAttemptFromOAuth(
    database, attempt.attemptId, accountId, NOW + 1,
  ), true);
  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, pollingSecret, NOW + 2,
  ), "VERIFIED");
  assert.equal(await verifyNativeLoginAttemptFromOAuth(
    database, attempt.attemptId, accountId, NOW + 3,
  ), false);
});

test("OAuth callback cannot verify a cancelled or expired native attempt", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const pollingSecret = randomSecret();
  const verifier = randomSecret();
  const attempt = await createNativeLoginAttempt(
    database, pollingSecret, await challengeFor(verifier), NOW,
  );
  assert.equal(await cancelNativeLoginAttempt(
    database, attempt.attemptId, pollingSecret, NOW + 1,
  ), true);
  assert.equal(await verifyNativeLoginAttemptFromOAuth(
    database, attempt.attemptId, accountId, NOW + 2,
  ), false);

  const expired = await createNativeLoginAttempt(
    database, randomSecret(), await challengeFor(randomSecret()), NOW,
  );
  assert.equal(await verifyNativeLoginAttemptFromOAuth(
    database, expired.attemptId, accountId, NOW + 601,
  ), false);
});

test("holder can cancel a pending attempt and it cannot be revived", async () => {
  const { sqlite, database } = createD1Sqlite();
  const pollingSecret = randomSecret();
  const verifier = randomSecret();
  const attempt = await createNativeLoginAttempt(
    database, pollingSecret, await challengeFor(verifier), NOW,
  );

  assert.equal(await cancelNativeLoginAttempt(
    database, attempt.attemptId, pollingSecret, NOW + 1,
  ), true);
  assert.equal(await getNativeLoginAttemptStatus(
    database, attempt.attemptId, pollingSecret, NOW + 2,
  ), "CANCELLED");
  assert.throws(
    () => sqlite.prepare(
      "UPDATE native_login_attempts SET status = 'PENDING' WHERE id = ?",
    ).run(attempt.attemptId),
    /invalid_native_login_state_transition/,
  );
});

test("account deletion cascades native attempts, bootstrap credentials and linked OAuth transactions", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const attempt = await setupVerifiedAttempt(database, accountId);
  const finalized = await finalizeNativeLoginAttempt(
    database, attempt.attemptId, attempt.pollingSecret, attempt.verifier, NOW + 2,
  );

  sqlite.prepare(
    `INSERT INTO oauth_transactions
      (id, provider, state_hash, browser_binding_hash, code_verifier_ciphertext,
       created_at, expires_at, consumed_at, login_attempt_id)
     VALUES ('oauth-native-test', 'DISCORD', 'state-hash', 'binding-hash',
             'encrypted-verifier', ?, ?, NULL, ?)`,
  ).run(NOW, NOW + 600, attempt.attemptId);
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 1);
  assert.ok(finalized.bootstrapCredential);

  sqlite.prepare("DELETE FROM accounts WHERE id = ?").run(accountId);
  assert.equal(count(sqlite, "native_login_attempts"), 0);
  assert.equal(count(sqlite, "native_bootstrap_credentials"), 0);
  assert.equal(count(sqlite, "oauth_transactions"), 0);
});

test("bootstrap credentials expire and cannot be consumed after account suspension", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = insertActiveAccount(sqlite);
  const attempt = await setupVerifiedAttempt(database, accountId);
  const result = await finalizeNativeLoginAttempt(
    database, attempt.attemptId, attempt.pollingSecret, attempt.verifier, NOW + 2,
  );

  assert.equal(await consumeNativeBootstrapCredential(
    database, result.bootstrapCredential, result.expiresAt,
  ), null);

  const second = await setupVerifiedAttempt(database, accountId);
  const result2 = await finalizeNativeLoginAttempt(
    database, second.attemptId, second.pollingSecret, second.verifier, NOW + 2,
  );
  sqlite.prepare("UPDATE accounts SET status = 'SUSPENDED' WHERE id = ?").run(accountId);
  assert.equal(await consumeNativeBootstrapCredential(
    database, result2.bootstrapCredential, NOW + 3,
  ), null);
});
