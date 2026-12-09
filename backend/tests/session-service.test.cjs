const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  createSession,
  authenticateAccessToken,
  revokeSessionFamily,
} = require("../.test-build/security/session-service.js");

function makeDb() {
  const state = { accountStatus: "ACTIVE", families: new Map(), sessions: new Map(), device: { id: "device-1", account_id: "account-1", status: "ACTIVE", revoked_at: null } };
  function statement(query) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() {
        if (query.includes("SELECT id FROM auth_sessions WHERE id = ?")) {
          const row = state.sessions.get(values[0]);
          return row && row.family_id === values[1] ? { id: row.id } : null;
        }
        if (query.includes("SELECT id FROM session_families WHERE id = ?")) {
          const row = state.families.get(values[0]);
          return row && row.revoked_at === null ? { id: row.id } : null;
        }
        if (query.includes("FROM auth_sessions s")) {
          const row = [...state.sessions.values()].find((item) => item.access_token_hash === values[0]);
          if (!row) return null;
          const family = state.families.get(row.family_id);
          return {
            session_id: row.id, family_id: row.family_id, account_id: row.account_id,
            device_id: row.device_id, access_expires_at: row.access_expires_at,
            session_revoked_at: row.revoked_at, family_revoked_at: family.revoked_at,
            idle_expires_at: family.idle_expires_at, absolute_expires_at: family.absolute_expires_at,
            device_status: state.device.status, device_revoked_at: state.device.revoked_at,
            account_status: state.accountStatus ?? "ACTIVE",
          };
        }
        return null;
      },
      async run() { return { success: true, meta: { changes: 1 } }; },
      _query: query, _values: () => values,
    };
  }
  return {
    state,
    prepare: statement,
    async batch(statements) {
      for (const item of statements) {
        const q = item._query;
        const v = item._values();
        if (q.includes("INSERT INTO session_families")) {
          if (state.device.status !== "ACTIVE" || state.device.revoked_at !== null ||
              state.device.id !== v[7] || state.device.account_id !== v[8]) {
            throw new Error("device_not_active");
          }
          state.families.set(v[0], {
            id: v[0], account_id: v[1], device_id: v[2], created_at: v[3],
            last_activity_at: v[4], idle_expires_at: v[5], absolute_expires_at: v[6],
            revoked_at: null,
          });
        } else if (q.includes("INSERT INTO auth_sessions")) {
          if (!state.families.has(v[11])) throw new Error("family_not_created");
          state.sessions.set(v[0], {
            id: v[0], account_id: v[1], device_id: v[2], refresh_token_hash: v[3],
            family_id: v[7], access_token_hash: v[9], access_expires_at: v[10],
            revoked_at: null,
          });
        } else if (q.includes("UPDATE session_families")) {
          const family = state.families.get(v[2]);
          if (family) { family.revoked_at = v[0]; family.revocation_reason = v[1]; }
        } else if (q.includes("UPDATE auth_sessions")) {
          for (const session of state.sessions.values()) {
            if (session.family_id === v[2]) { session.revoked_at = v[0]; session.revocation_reason = v[1]; }
          }
        }
      }
      return statements.map(() => ({ success: true, meta: { changes: 1 } }));
    },
  };
}

test("creates a family and initial generation atomically and returns raw tokens only once", async () => {
  const db = makeDb();
  const now = 1_800_000_000;
  const created = await createSession(db, "account-1", "device-1", now);
  assert.equal(db.state.families.size, 1);
  assert.equal(db.state.sessions.size, 1);
  const stored = [...db.state.sessions.values()][0];
  assert.equal(stored.refresh_token_hash.length, 43);
  assert.equal(stored.access_token_hash.length, 43);
  assert.notEqual(stored.refresh_token_hash, created.refreshToken);
  assert.notEqual(stored.access_token_hash, created.accessToken);
  assert.equal(created.accessExpiresAt, now + 600);
  assert.equal(created.refreshIdleExpiresAt, now + 30 * 86400);
  assert.equal(created.absoluteExpiresAt, now + 90 * 86400);
});

test("authenticates only an active, unexpired access token bound to an active device", async () => {
  const db = makeDb();
  const created = await createSession(db, "account-1", "device-1", 1_800_000_000);
  const valid = await authenticateAccessToken(db, created.accessToken, 1_800_000_100);
  assert.equal(valid.authenticated, true);
  if (valid.authenticated) {
    assert.equal(valid.accountId, "account-1");
    assert.equal(valid.deviceId, "device-1");
  }
  assert.deepEqual(
    await authenticateAccessToken(db, created.accessToken, created.accessExpiresAt),
    { authenticated: false, reason: "EXPIRED" },
  );
  assert.deepEqual(
    await authenticateAccessToken(db, "malformed", 1_800_000_100),
    { authenticated: false, reason: "INVALID" },
  );
});

test("revokes only the selected session family and all its generations", async () => {
  const db = makeDb();
  const first = await createSession(db, "account-1", "device-1", 1_800_000_000);
  const second = await createSession(db, "account-1", "device-1", 1_800_000_001);
  assert.equal(await revokeSessionFamily(db, first.familyId, "SECURITY_REPLAY", 1_800_000_010), true);
  assert.deepEqual(
    await authenticateAccessToken(db, first.accessToken, 1_800_000_011),
    { authenticated: false, reason: "REVOKED" },
  );
  assert.equal((await authenticateAccessToken(db, second.accessToken, 1_800_000_011)).authenticated, true);
});

test("rejects access tokens when the account is no longer active", async () => {
  const db = makeDb();
  const created = await createSession(db, "account-1", "device-1", 1_800_000_000);
  db.state.accountStatus = "SUSPENDED";
  assert.deepEqual(
    await authenticateAccessToken(db, created.accessToken, 1_800_000_100),
    { authenticated: false, reason: "REVOKED" },
  );
});

test("does not create a session for an inactive account", async () => {
  const db = makeDb();
  db.state.accountStatus = "SUSPENDED";
  // The fake enforces the same account-state predicate as the D1 INSERT...SELECT.
  const originalBatch = db.batch.bind(db);
  db.batch = async (statements) => {
    if (db.state.accountStatus !== "ACTIVE") throw new Error("account_not_active");
    return originalBatch(statements);
  };
  await assert.rejects(
    createSession(db, "account-1", "device-1", 1_800_000_000),
    /account_not_active/,
  );
});
