const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const worker = require("../.test-build/index.js").default;
const { createSession } = require("../.test-build/security/session-service.js");
const { createDeviceRequestCanonicalPayload } = require("../.test-build/security/device-request-signature.js");
const MIGRATIONS = path.join(__dirname, "..", "migrations");
const HOST = "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PEPPER = "independent-recovery-code-issuance-pepper-longer-than-32-bytes";
const KEY = Buffer.alloc(32, 73);
const KEY_B64 = KEY.toString("base64url");

function createDb() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys=ON");
  for (const file of fs.readdirSync(MIGRATIONS).filter(x => /^\d+_.*\.sql$/.test(x)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(MIGRATIONS, file), "utf8"));
  }
  function prepare(sql) {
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
    raw: sqlite, prepare,
    async batch(statements) {
      sqlite.exec("BEGIN IMMEDIATE");
      try {
        const results = statements.map(statement => {
          const result = sqlite.prepare(statement._sql).run(...statement._values());
          return { success: true, meta: { changes: Number(result.changes) } };
        });
        sqlite.exec("COMMIT");
        return results;
      } catch (error) { sqlite.exec("ROLLBACK"); throw error; }
    },
    close() { sqlite.close(); },
  };
}
function b64url(bytes) { return Buffer.from(bytes).toString("base64url"); }
async function setup(t) {
  const db = createDb(); t.after(() => db.close());
  const now = Math.floor(Date.now() / 1000);
  const accountId = "recovery-code-issue-owner";
  db.raw.prepare("INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,'Recovery Owner','ACTIVE',?,?)")
    .run(accountId, "TTRISSUEOWNER01", now - 100, now - 100);
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const exported = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const jwk = { crv: "P-256", kty: "EC", x: exported.x, y: exported.y };
  const thumbprint = b64url(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(jwk))));
  const deviceId = crypto.randomUUID();
  db.raw.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) VALUES (?,?,?,?,'ANDROID','Primary','1.0.0',?,?,NULL,'ACTIVE')"
  ).run(deviceId, accountId, JSON.stringify(jwk), thumbprint, now - 20, now - 10);
  db.raw.prepare(
    "INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at) VALUES (?,?,?,?,'ACTIVE',?,?)"
  ).run(crypto.randomUUID(), deviceId, thumbprint, JSON.stringify(jwk), now - 20, now - 20);
  const session = await createSession(db, accountId, deviceId, now);
  return { db, accountId, device: { id: deviceId, pair }, session };
}
async function signedRequest(device, accessToken, nonceByte, overrides = {}) {
  const pathName = "/v1/recovery-codes/issue";
  const body = new Uint8Array();
  const timestamp = Math.floor(Date.now() / 1000);
  const requestId = crypto.randomUUID();
  const nonce = b64url(new Uint8Array(16).fill(nonceByte));
  const canonical = await createDeviceRequestCanonicalPayload({
    method: "POST", pathAndQuery: pathName, body, timestamp, nonce, requestId, deviceId: device.id,
  });
  const signature = b64url(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, device.pair.privateKey, new TextEncoder().encode(canonical),
  ));
  const headers = {
    authorization: "Bearer " + accessToken,
    "content-type": "application/json",
    "x-ttr-device-id": device.id,
    "x-ttr-timestamp": String(timestamp),
    "x-ttr-nonce": nonce,
    "x-ttr-request-id": requestId,
    "x-ttr-signature": signature,
    "CF-Connecting-IP": "192.0.2.55",
    ...overrides,
  };
  return new Request(HOST + pathName, { method: "POST", headers });
}
function env(db, enabled = "true") {
  return {
    APP_ENV: "staging",
    RECOVERY_CODE_ISSUANCE_ENDPOINT_ENABLED: enabled,
    DEVICE_RATE_LIMIT_PEPPER: PEPPER,
    RECOVERY_CODE_HMAC_CURRENT_VERSION: "1",
    RECOVERY_CODE_HMAC_KEY_V1: KEY_B64,
    DB: db,
  };
}

test("signed active device and live session receive ten one-time codes; only HMAC verifiers persist", async t => {
  const { db, accountId, device, session } = await setup(t);
  const request = await signedRequest(device, session.accessToken, 1);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 200, await response.clone().text());
  const result = await response.json();
  assert.equal(result.codes.length, 10);
  assert.equal(result.count, 10);
  assert.equal(result.keyVersion, 1);
  assert.equal(new Set(result.codes).size, 10);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM recovery_codes WHERE account_id=?").get(accountId).n, 10);
  const stored = db.raw.prepare("SELECT code_hash FROM recovery_codes WHERE account_id=?").all(accountId);
  assert.ok(stored.every(row => !result.codes.includes(row.code_hash)));
  const secondRequest = await signedRequest(device, session.accessToken, 2);
  const secondResponse = await worker.fetch(secondRequest, env(db));
  assert.equal(secondResponse.status, 200, await secondResponse.clone().text());
  const regenerated = await secondResponse.json();
  assert.equal(regenerated.codes.length, 10);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM recovery_codes WHERE account_id=? AND invalidated_at IS NOT NULL").get(accountId).n, 10);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM recovery_codes WHERE account_id=? AND invalidated_at IS NULL").get(accountId).n, 10);
  const thirdRequest = await signedRequest(device, session.accessToken, 3);
  const thirdResponse = await worker.fetch(thirdRequest, env(db));
  assert.equal(thirdResponse.status, 429, await thirdResponse.clone().text());
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM recovery_codes WHERE account_id=?").get(accountId).n, 20);
});

test("invalid or missing session cannot issue codes", async t => {
  const { db, device } = await setup(t);
  const request = await signedRequest(device, "A".repeat(43), 3);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 401);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM recovery_codes").get().n, 0);
});

test("signature from an unregistered key cannot issue codes", async t => {
  const { db, device, session } = await setup(t);
  const attacker = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const original = device.pair;
  device.pair = attacker;
  const request = await signedRequest(device, session.accessToken, 4);
  device.pair = original;
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 401);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM recovery_codes").get().n, 0);
});

test("endpoint remains hidden until its explicit Staging flag is enabled", async t => {
  const { db, device, session } = await setup(t);
  const request = await signedRequest(device, session.accessToken, 5);
  const response = await worker.fetch(request, env(db, "false"));
  assert.equal(response.status, 404);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM recovery_codes").get().n, 0);
});
