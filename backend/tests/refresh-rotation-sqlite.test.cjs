const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const pathModule = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { issueOpaqueSessionToken } = require("../.test-build/security/session-tokens.js");
const { rotateRefreshToken } = require("../.test-build/security/refresh-rotation-service.js");
const { reserveDeviceRequestNonce } = require("../.test-build/security/nonce-store.js");

const NOW = 1_800_000_000;
const ENCRYPTION_KEY = Buffer.alloc(32, 41).toString("base64url");
const KEY_THUMBPRINT = "sqlite-integration-key-thumbprint-0001";
const MIGRATIONS_DIR = pathModule.join(__dirname, "..", "migrations");

function createD1Sqlite() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");

  for (const name of fs.readdirSync(MIGRATIONS_DIR).filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(pathModule.join(MIGRATIONS_DIR, name), "utf8"));
  }

  function statement(sql) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() {
        return sqlite.prepare(sql).get(...values) ?? null;
      },
      async run() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
      _sql: sql,
      _values: () => values,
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
    close() { sqlite.close(); },
    raw: sqlite,
  };
  return database;
}

async function seedSession(database, token) {
  database.raw.prepare(
    "INSERT INTO accounts (id, ttr_id, public_alias, status, created_at, updated_at) VALUES (?, ?, ?, 'ACTIVE', ?, ?)"
  ).run("account-sqlite", "TTRSQLITE01", "SQLite account", NOW, NOW);

  database.raw.prepare(
    `INSERT INTO devices
      (id, account_id, public_key_jwk, key_thumbprint, platform, linked_at, last_seen_at, revoked_at, status)
     VALUES (?, ?, ?, ?, 'ANDROID', ?, ?, NULL, 'ACTIVE')`
  ).run("device-sqlite", "account-sqlite", "{}", KEY_THUMBPRINT, NOW, NOW);

  database.raw.prepare(
    `INSERT INTO device_key_history
      (id, device_id, key_thumbprint, public_key_jwk, status, created_at, activated_at)
     VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)`
  ).run("key-sqlite", "device-sqlite", KEY_THUMBPRINT, "{}", NOW, NOW);

  database.raw.prepare(
    `INSERT INTO session_families
      (id, account_id, device_id, created_at, last_activity_at, idle_expires_at,
       absolute_expires_at, revoked_at, revocation_reason)
     VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL)`
  ).run("family-sqlite", "account-sqlite", "device-sqlite", NOW, NOW, NOW + 30 * 86400, NOW + 90 * 86400);

  database.raw.prepare(
    `INSERT INTO auth_sessions
      (id, account_id, device_id, refresh_token_hash, created_at, expires_at,
       last_rotated_at, revoked_at, replaced_by_session_id, family_id, generation,
       parent_session_id, consumed_at, rotation_id, revocation_reason,
       absolute_expires_at, access_token_hash, access_expires_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, 0, NULL, NULL, NULL, NULL, ?, NULL, NULL)`
  ).run("session-sqlite-0", "account-sqlite", "device-sqlite", token.tokenHash,
    NOW, NOW + 30 * 86400, NOW, "family-sqlite", NOW + 90 * 86400);
}

function idem(seed) {
  return Buffer.alloc(16, seed).toString("base64url");
}

test("real SQLite migrations support a committed rotation and exact idempotent retry", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  const first = await rotateRefreshToken(db, initial.token, idem(1), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW);
  assert.equal(first.ok, true);
  assert.equal(first.replayed, false);
  if (!first.ok) return;

  const old = db.raw.prepare("SELECT consumed_at, replaced_by_session_id FROM auth_sessions WHERE id = ?").get("session-sqlite-0");
  assert.equal(old.consumed_at, NOW);
  assert.equal(old.replaced_by_session_id, first.session.sessionId);

  const generations = db.raw.prepare(
    "SELECT generation, consumed_at FROM auth_sessions WHERE family_id = ? ORDER BY generation"
  ).all("family-sqlite");
  assert.deepEqual(generations.map(x => x.generation), [0, 1]);
  assert.equal(generations.filter(x => x.consumed_at === null).length, 1);

  const retry = await rotateRefreshToken(db, initial.token, idem(1), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW + 1);
  assert.deepEqual(retry, { ok: true, session: first.session, replayed: true });
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM auth_sessions WHERE family_id = ?").get("family-sqlite").count, 2);
});

test("real SQLite transaction rolls back the consumed generation if insertion fails", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  db.raw.exec(`CREATE TRIGGER reject_generation_one
    BEFORE INSERT ON auth_sessions
    WHEN NEW.family_id = 'family-sqlite' AND NEW.generation = 1
    BEGIN SELECT RAISE(ABORT, 'forced_generation_insert_failure'); END;`);

  await assert.rejects(
    rotateRefreshToken(db, initial.token, idem(2), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW),
    /forced_generation_insert_failure/,
  );

  const old = db.raw.prepare("SELECT consumed_at, rotation_id FROM auth_sessions WHERE id = ?").get("session-sqlite-0");
  assert.equal(old.consumed_at, null);
  assert.equal(old.rotation_id, null);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM auth_sessions WHERE family_id = ?").get("family-sqlite").count, 1);
  assert.equal(db.raw.prepare("SELECT idle_expires_at FROM session_families WHERE id = ?").get("family-sqlite").idle_expires_at, NOW + 30 * 86400);
});

test("real SQLite concurrent reuse cannot leave two active generations and creates one incident", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  const results = await Promise.all([
    rotateRefreshToken(db, initial.token, idem(3), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW),
    rotateRefreshToken(db, initial.token, idem(4), "device-sqlite", KEY_THUMBPRINT, ENCRYPTION_KEY, NOW),
  ]);

  const family = db.raw.prepare("SELECT revoked_at FROM session_families WHERE id = ?").get("family-sqlite");
  assert.equal(family.revoked_at, NOW);
  const sessions = db.raw.prepare("SELECT consumed_at, revoked_at FROM auth_sessions WHERE family_id = ?").all("family-sqlite");
  assert.equal(sessions.filter(x => x.consumed_at === null && x.revoked_at === null).length, 0);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM security_incidents WHERE dedupe_key = ?")
    .get("SESSION_REFRESH_REPLAY:family-sqlite").count, 1);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM audit_events WHERE action = 'SESSION_REFRESH_REPLAY_DETECTED'")
    .get().count, 1);
  assert.ok(results.some(x => x.ok));
  assert.ok(results.some(x => !x.ok && x.reason === "REPLAY_DETECTED"));
});

test("real SQLite nonce reservation prunes only expired rows for the same device", async t => {
  const db = createD1Sqlite();
  t.after(() => db.close());
  const initial = await issueOpaqueSessionToken();
  await seedSession(db, initial);

  db.raw.prepare(
    "INSERT INTO used_nonces (id, device_id, nonce_hash, request_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)"
  ).run("expired-own", "device-sqlite", "expiredhash", "expired-request", NOW - 600, NOW - 1);
  db.raw.prepare(
    "INSERT INTO used_nonces (id, device_id, nonce_hash, request_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)"
  ).run("unexpired-own", "device-sqlite", "unexpiredhash", "unexpired-request", NOW - 30, NOW + 60);

  const verified = { deviceId: "device-sqlite", nonce: "new-nonce-value-which-is-long-enough", requestId: "request-sqlite-1" };
  const reserved = await reserveDeviceRequestNonce(db, verified, KEY_THUMBPRINT, NOW);
  assert.equal(reserved.reserved, true);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM used_nonces WHERE id = 'expired-own'").get().count, 0);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS count FROM used_nonces WHERE id = 'unexpired-own'").get().count, 1);

  const replay = await reserveDeviceRequestNonce(db, verified, KEY_THUMBPRINT, NOW);
  assert.deepEqual(replay, { reserved: false, reason: "REPLAY" });
});
