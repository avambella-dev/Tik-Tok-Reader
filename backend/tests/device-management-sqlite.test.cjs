const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const worker = require("../.test-build/index.js").default;
const { createSession, authenticateAccessToken } = require("../.test-build/security/session-service.js");
const { createDeviceRequestCanonicalPayload } = require("../.test-build/security/device-request-signature.js");
const MIGRATIONS = path.join(__dirname, "..", "migrations");
const NOW = 1_800_000_000;
const HOST = "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev";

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
      async all() { return { results: sqlite.prepare(sql).all(...values) }; },
      async run() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
      _sql: sql,
      _values: () => values,
    };
  }
  return {
    raw: sqlite,
    prepare,
    async batch(statements) {
      sqlite.exec("BEGIN IMMEDIATE");
      try {
        const results = statements.map(statement => {
          const result = sqlite.prepare(statement._sql).run(...statement._values());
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
  };
}
function b64url(bytes) { return Buffer.from(bytes).toString("base64url"); }
async function seedAccount(db, suffix) {
  const id = "device-account-" + suffix;
  db.raw.prepare("INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)")
    .run(id, ("TTRDEVICE" + suffix.toUpperCase()).slice(0, 20), "Device Test", NOW - 100, NOW - 100);
  return id;
}
async function seedDevice(db, accountId, label) {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const exported = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const jwk = { crv: "P-256", kty: "EC", x: exported.x, y: exported.y };
  const thumbprint = b64url(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(jwk))));
  const id = crypto.randomUUID();
  db.raw.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) " +
    "VALUES (?,?,?,?,'ANDROID',?,?,?, ?,NULL,'ACTIVE')"
  ).run(id, accountId, JSON.stringify(jwk), thumbprint, label, "1.0.0", NOW - 20, NOW - 10);
  db.raw.prepare(
    "INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at) " +
    "VALUES (?,?,?,?,'ACTIVE',?,?)"
  ).run(crypto.randomUUID(), id, thumbprint, JSON.stringify(jwk), NOW - 20, NOW - 20);
  const session = await createSession(db, accountId, id, NOW);
  return { id, pair, session };
}
async function signedRequest(device, method, pathName, bodyText, accessToken, nonceByte) {
  const body = bodyText === null ? new Uint8Array() : new TextEncoder().encode(bodyText);
  const timestamp = Math.floor(Date.now() / 1000);
  const requestId = crypto.randomUUID();
  const nonce = b64url(new Uint8Array(16).fill(nonceByte));
  const canonical = await createDeviceRequestCanonicalPayload({
    method, pathAndQuery: pathName, body, timestamp, nonce, requestId, deviceId: device.id,
  });
  const signature = b64url(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, device.pair.privateKey, new TextEncoder().encode(canonical),
  ));
  const headers = {
    authorization: "Bearer " + accessToken,
    "x-ttr-device-id": device.id,
    "x-ttr-timestamp": String(timestamp),
    "x-ttr-nonce": nonce,
    "x-ttr-request-id": requestId,
    "x-ttr-signature": signature,
  };
  if (bodyText !== null) {
    headers["content-type"] = "application/json";
    headers["content-length"] = String(body.byteLength);
  }
  return new Request(HOST + pathName, { method, headers, body: bodyText });
}
function env(db) {
  return {
    APP_ENV: "staging",
    DEVICE_MANAGEMENT_ENDPOINT_ENABLED: "true",
    DEVICE_RATE_LIMIT_PEPPER: "independent-device-management-pepper-longer-than-32-bytes",
    DB: db,
  };
}

test("signed device inventory returns only devices belonging to the authenticated account", async t => {
  const db = createDb(); t.after(() => db.close());
  const account = await seedAccount(db, "owner");
  const other = await seedAccount(db, "other");
  const current = await seedDevice(db, account, "Current");
  await seedDevice(db, account, "Second");
  await seedDevice(db, other, "Foreign");
  const request = await signedRequest(current, "GET", "/v1/devices", null, current.session.accessToken, 1);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.equal(body.devices.length, 2);
  assert.ok(body.devices.every(item => item.label === "Current" || item.label === "Second"));
  assert.ok(body.devices.every(item => !("public_key_jwk" in item)));
});

test("revoking a device atomically disables its key, session families and refresh generations", async t => {
  const db = createDb(); t.after(() => db.close());
  const account = await seedAccount(db, "revoke");
  const current = await seedDevice(db, account, "Current");
  const target = await seedDevice(db, account, "Target");
  const pathName = "/v1/devices/" + target.id + "/revoke";
  const request = await signedRequest(current, "POST", pathName, "{}", current.session.accessToken, 2);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 200);
  assert.deepEqual(await response.json().then(x => ({ revoked: x.revoked, deviceId: x.deviceId })),
    { revoked: true, deviceId: target.id });
  assert.equal(db.raw.prepare("SELECT status FROM devices WHERE id=?").get(target.id).status, "REVOKED");
  assert.equal(db.raw.prepare("SELECT status FROM device_key_history WHERE device_id=?").get(target.id).status, "REVOKED");
  assert.equal(db.raw.prepare("SELECT revoked_at FROM session_families WHERE device_id=?").get(target.id).revoked_at, Math.floor(Date.now() / 1000));
  assert.ok(db.raw.prepare("SELECT revoked_at FROM auth_sessions WHERE device_id=?").get(target.id).revoked_at !== null);
  const access = await authenticateAccessToken(db, target.session.accessToken);
  assert.deepEqual(access, { authenticated: false, reason: "REVOKED" });
});

test("device revocation cannot target another account and reports no device existence", async t => {
  const db = createDb(); t.after(() => db.close());
  const owner = await seedAccount(db, "scope");
  const stranger = await seedAccount(db, "stranger");
  const current = await seedDevice(db, owner, "Owner");
  const foreign = await seedDevice(db, stranger, "Foreign");
  const pathName = "/v1/devices/" + foreign.id + "/revoke";
  const request = await signedRequest(current, "POST", pathName, "{}", current.session.accessToken, 3);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 404);
  assert.equal((await response.json()).error.code, "DEVICE_NOT_FOUND");
  assert.equal(db.raw.prepare("SELECT status FROM devices WHERE id=?").get(foreign.id).status, "ACTIVE");
});

test("device inventory and revocation remain closed until explicitly enabled", async t => {
  const db = createDb(); t.after(() => db.close());
  const account = await seedAccount(db, "closed");
  const current = await seedDevice(db, account, "Current");
  const request = await signedRequest(current, "GET", "/v1/devices", null, current.session.accessToken, 4);
  const response = await worker.fetch(request, { ...env(db), DEVICE_MANAGEMENT_ENDPOINT_ENABLED: "false" });
  assert.equal(response.status, 404);
  assert.equal((await response.json()).error.code, "NOT_FOUND");
});
