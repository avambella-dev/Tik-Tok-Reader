const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { issueOpaqueSessionToken } = require("../.test-build/security/session-tokens.js");
const { rotateRefreshToken } = require("../.test-build/security/refresh-rotation-service.js");

const now = 1_800_000_000;
const encryptionKey = Buffer.alloc(32, 11).toString("base64url");

function makeDb(initialRefresh) {
  const state = {
    family: {
      id: "family-1", account_id: "account-1", device_id: "device-1",
      idle_expires_at: now + 30 * 86400, absolute_expires_at: now + 90 * 86400,
      revoked_at: null,
    },
    device: { status: "ACTIVE", revoked_at: null },
    account: { status: "ACTIVE" },
    sessions: new Map(),
    requests: new Map(),
    incidents: [],
    incidentDedupeKeys: new Set(),
    audits: [],
  };
  state.sessions.set("session-0", {
    id: "session-0", family_id: "family-1", account_id: "account-1",
    device_id: "device-1", device_key_thumbprint: "registered-key-thumbprint-0001", generation: 0, refresh_token_hash: initialRefresh.tokenHash,
    consumed_at: null, rotation_id: null, replaced_by_session_id: null,
    revoked_at: null, expires_at: now + 30 * 86400,
  });

  function statement(query) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() {
        if (query.includes("FROM auth_sessions s") && query.includes("WHERE s.refresh_token_hash")) {
          const s = [...state.sessions.values()].find(x => x.refresh_token_hash === values[0]);
          if (!s) return null;
          return {
            id: s.id, family_id: s.family_id, account_id: s.account_id, device_id: s.device_id,
            device_key_thumbprint: "registered-key-thumbprint-0001",
            generation: s.generation, consumed_at: s.consumed_at, rotation_id: s.rotation_id,
            revoked_at: s.revoked_at, session_expires_at: s.expires_at,
            family_revoked_at: state.family.revoked_at, idle_expires_at: state.family.idle_expires_at,
            absolute_expires_at: state.family.absolute_expires_at, device_status: state.device.status,
            device_revoked_at: state.device.revoked_at, account_status: state.account.status,
          };
        }
        if (query.includes("FROM refresh_rotation_requests")) {
          if (query.includes("WHERE id = ?")) return state.requests.get(values[0]) || null;
          return state.requests.get(state.family.id + ":" + values[1]) || null;
        }
        if (query.includes("SELECT consumed_at, rotation_id FROM auth_sessions")) {
          const s = state.sessions.get(values[0]);
          return s ? { consumed_at: s.consumed_at, rotation_id: s.rotation_id } : null;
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
      const results = [];
      for (const item of statements) {
        const q = item._query;
        const v = item._values();
        let changes = 1;
        if (q.startsWith("DELETE FROM refresh_rotation_requests")) {
          for (const [key, request] of state.requests) {
            if (request.family_id === v[0] && request.expires_at <= v[1]) state.requests.delete(key);
          }
        } else if (q.includes("INSERT OR IGNORE INTO refresh_rotation_requests")) {
          const key = state.family.id + ":" + v[2];
          if (state.requests.has(key)) changes = 0;
          else {
            const request = { id: v[0], family_id: v[1], idempotency_key_hash: v[2],
              request_digest: v[3], resulting_session_id: null, response_ciphertext: null,
              status: "PROCESSING", created_at: v[4], expires_at: v[5] };
            state.requests.set(key, request);
            state.requests.set(request.id, request);
          }
        } else if (q.includes("UPDATE auth_sessions") && q.includes("SET consumed_at")) {
          const s = state.sessions.get(v[2]);
          if (!s || s.family_id !== v[3] || s.refresh_token_hash !== v[4] ||
              s.consumed_at !== null || s.revoked_at !== null || s.expires_at <= v[5] ||
              state.family.revoked_at !== null || state.device.status !== "ACTIVE" ||
              state.account.status !== "ACTIVE") changes = 0;
          else { s.consumed_at = v[0]; s.rotation_id = v[1]; }
        } else if (q.includes("UPDATE auth_sessions") && q.includes("SET replaced_by_session_id")) {
          const s = state.sessions.get(v[1]);
          const child = state.sessions.get(v[5]);
          if (!s || !child || s.consumed_at !== v[3] || s.rotation_id !== v[4] ||
              child.parent_session_id !== v[7] || s.replaced_by_session_id !== null) changes = 0;
          else s.replaced_by_session_id = v[0];
        } else if (q.includes("INSERT INTO auth_sessions")) {
          const old = state.sessions.get(v[13]);
          if (!old || old.family_id !== v[14] || old.consumed_at !== v[15] ||
              old.rotation_id !== v[16] || old.replaced_by_session_id !== null ||
              state.family.revoked_at !== null || state.device.status !== "ACTIVE" ||
              state.account.status !== "ACTIVE") changes = 0;
          else {
            state.sessions.set(v[0], {
              id: v[0], account_id: v[1], device_id: v[2], refresh_token_hash: v[3],
              created_at: v[4], expires_at: v[5], last_rotated_at: v[6], family_id: v[7],
              generation: v[8], parent_session_id: v[9], absolute_expires_at: v[10],
              access_token_hash: v[11], access_expires_at: v[12],
              consumed_at: null, rotation_id: null, replaced_by_session_id: null, revoked_at: null,
            });
          }
        } else if (q.includes("UPDATE session_families") && q.includes("last_activity_at")) {
          if (state.sessions.has(v[3])) state.family.idle_expires_at = v[1];
          else changes = 0;
        } else if (q.includes("UPDATE refresh_rotation_requests") && q.includes("resulting_session_id")) {
          const request = state.requests.get(v[2]);
          if (request && state.sessions.has(v[4])) {
            request.resulting_session_id = v[0]; request.response_ciphertext = v[1]; request.status = "COMPLETED";
          } else changes = 0;
        } else if (q.includes("UPDATE session_families") && q.includes("COALESCE(revoked_at")) {
          state.family.revoked_at ??= v[0];
        } else if (q.includes("UPDATE auth_sessions") && q.includes("COALESCE(revoked_at")) {
          for (const s of state.sessions.values()) if (s.family_id === v[1]) s.revoked_at ??= v[0];
        } else if (q.includes("INTO security_incidents")) {
          if (state.incidentDedupeKeys.has(v[1])) changes = 0;
          else { state.incidentDedupeKeys.add(v[1]); state.incidents.push(v[0]); }
        } else if (q.includes("INSERT INTO audit_events")) {
          state.audits.push(v[0]);
        } else if (q.includes("SET status = 'FAILED'")) {
          const request = state.requests.get(v[0]);
          if (request) request.status = "FAILED";
        }
        results.push({ success: true, meta: { changes } });
      }
      return results;
    },
  };
}

test("rotates once and returns the identical response for a same-key retry", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const key = Buffer.alloc(16, 3).toString("base64url");
  const first = await rotateRefreshToken(db, initial.token, key, "device-1", "registered-key-thumbprint-0001", encryptionKey, now);
  assert.equal(first.ok, true);
  assert.equal(first.replayed, false);
  if (!first.ok) return;
  assert.equal(db.state.sessions.size, 2);
  assert.equal(db.state.sessions.get("session-0").consumed_at, now);
  const retry = await rotateRefreshToken(db, initial.token, key, "device-1", "registered-key-thumbprint-0001", encryptionKey, now + 1);
  assert.deepEqual(retry, { ok: true, session: first.session, replayed: true });
  assert.equal(db.state.sessions.size, 2);
});

test("refresh reuse with a different idempotency key revokes only the family and records an incident", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const first = await rotateRefreshToken(db, initial.token, Buffer.alloc(16, 4).toString("base64url"), "device-1", "registered-key-thumbprint-0001", encryptionKey, now);
  assert.equal(first.ok, true);
  const replay = await rotateRefreshToken(db, initial.token, Buffer.alloc(16, 5).toString("base64url"), "device-1", "registered-key-thumbprint-0001", encryptionKey, now + 1);
  assert.deepEqual(replay, { ok: false, reason: "REPLAY_DETECTED" });
  assert.equal(db.state.family.revoked_at, now + 1);
  assert.ok([...db.state.sessions.values()].every(s => s.revoked_at === now + 1));
  assert.equal(db.state.incidents.length, 1);
  assert.equal(db.state.audits.length, 1);
  const originalKey = Buffer.alloc(16, 4).toString("base64url");
  const retryAfterRevocation = await rotateRefreshToken(db, initial.token, originalKey, "device-1", "registered-key-thumbprint-0001", encryptionKey, now + 2);
  assert.deepEqual(retryAfterRevocation, { ok: false, reason: "REVOKED" });
});

test("rejects idempotency-key reuse with a different refresh generation", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const key = Buffer.alloc(16, 6).toString("base64url");
  const first = await rotateRefreshToken(db, initial.token, key, "device-1", "registered-key-thumbprint-0001", encryptionKey, now);
  assert.equal(first.ok, true);
  if (!first.ok) return;
  const conflict = await rotateRefreshToken(db, first.session.refreshToken, key, "device-1", "registered-key-thumbprint-0001", encryptionKey, now + 1);
  assert.deepEqual(conflict, { ok: false, reason: "IDEMPOTENCY_CONFLICT" });
});


test("concurrent use of one refresh token with different keys cannot create two active generations", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const [left, right] = await Promise.all([
    rotateRefreshToken(db, initial.token, Buffer.alloc(16, 21).toString("base64url"), "device-1", "registered-key-thumbprint-0001", encryptionKey, now),
    rotateRefreshToken(db, initial.token, Buffer.alloc(16, 22).toString("base64url"), "device-1", "registered-key-thumbprint-0001", encryptionKey, now),
  ]);
  assert.equal(db.state.sessions.size, 2);
  assert.ok([left, right].some(result => !result.ok && result.reason === "REPLAY_DETECTED"));
  assert.equal(db.state.family.revoked_at, now);
  assert.ok([...db.state.sessions.values()].every(session => session.revoked_at === now));
  assert.equal(db.state.incidents.length, 1);
});

test("rejects refresh when the account or device is no longer active", async () => {
  const inactiveAccountToken = await issueOpaqueSessionToken();
  const inactiveAccountDb = makeDb(inactiveAccountToken);
  inactiveAccountDb.state.account.status = "SUSPENDED";
  assert.deepEqual(
    await rotateRefreshToken(inactiveAccountDb, inactiveAccountToken.token, Buffer.alloc(16, 23).toString("base64url"), "device-1", "registered-key-thumbprint-0001", encryptionKey, now),
    { ok: false, reason: "REVOKED" },
  );

  const inactiveDeviceToken = await issueOpaqueSessionToken();
  const inactiveDeviceDb = makeDb(inactiveDeviceToken);
  inactiveDeviceDb.state.device.status = "SUSPENDED";
  assert.deepEqual(
    await rotateRefreshToken(inactiveDeviceDb, inactiveDeviceToken.token, Buffer.alloc(16, 24).toString("base64url"), "device-1", "registered-key-thumbprint-0001", encryptionKey, now),
    { ok: false, reason: "REVOKED" },
  );
});

test("rejects an expired refresh family without creating a generation", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  db.state.family.idle_expires_at = now;
  const result = await rotateRefreshToken(
    db, initial.token, Buffer.alloc(16, 25).toString("base64url"), "device-1", "registered-key-thumbprint-0001", encryptionKey, now,
  );
  assert.deepEqual(result, { ok: false, reason: "EXPIRED" });
  assert.equal(db.state.sessions.size, 1);
});

test("rejects malformed idempotency keys before touching session state", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const result = await rotateRefreshToken(db, initial.token, "not-a-random-key", "device-1", "registered-key-thumbprint-0001", encryptionKey, now);
  assert.deepEqual(result, { ok: false, reason: "INVALID" });
  assert.equal(db.state.sessions.size, 1);
});


test("a refresh token cannot be rotated using a different device identity", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const result = await rotateRefreshToken(
    db, initial.token, Buffer.alloc(16, 26).toString("base64url"),
    "another-device", encryptionKey, now,
  );
  assert.deepEqual(result, { ok: false, reason: "INVALID" });
  assert.equal(db.state.sessions.size, 1);
});


test("does not return cached rotation credentials after the session family expires", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const key = Buffer.alloc(16, 27).toString("base64url");
  const first = await rotateRefreshToken(db, initial.token, key, "device-1", "registered-key-thumbprint-0001", encryptionKey, now);
  assert.equal(first.ok, true);
  db.state.family.idle_expires_at = now + 1;
  const retry = await rotateRefreshToken(db, initial.token, key, "device-1", "registered-key-thumbprint-0001", encryptionKey, now + 2);
  assert.deepEqual(retry, { ok: false, reason: "EXPIRED" });
  assert.equal(db.state.sessions.size, 2);
});


test("rejects refresh rotation when the presented device key thumbprint differs", async () => {
  const initial = await issueOpaqueSessionToken();
  const db = makeDb(initial);
  const result = await rotateRefreshToken(
    db, initial.token, Buffer.alloc(16, 28).toString("base64url"),
    "device-1", "different-registered-key-thumbprint", encryptionKey, now,
  );
  assert.deepEqual(result, { ok: false, reason: "INVALID" });
  assert.equal(db.state.sessions.size, 1);
});
