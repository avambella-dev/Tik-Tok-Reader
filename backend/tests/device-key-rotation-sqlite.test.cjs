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
async function seedAccount(db) {
  const id = "device-key-rotation-account";
  const now = Math.floor(Date.now() / 1000);
  db.raw.prepare("INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)")
    .run(id, "TTRKEYROTATION01", "Key Rotation Test", now - 100, now - 100);
  return id;
}
async function seedDevice(db, accountId) {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const exported = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const jwk = { crv: "P-256", kty: "EC", x: exported.x, y: exported.y };
  const thumbprint = b64url(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(jwk))));
  const id = crypto.randomUUID();
  const now = Math.floor(Date.now() / 1000);
  db.raw.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) " +
    "VALUES (?,?,?,?,'ANDROID','Rotation test','1.0.0',?,?,NULL,'ACTIVE')"
  ).run(id, accountId, JSON.stringify(jwk), thumbprint, now - 20, now - 10);
  db.raw.prepare(
    "INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at) " +
    "VALUES (?,?,?,?,'ACTIVE',?,?)"
  ).run(crypto.randomUUID(), id, thumbprint, JSON.stringify(jwk), now - 20, now - 20);
  const session = await createSession(db, accountId, id, now);
  return { id, pair, jwk, thumbprint, session };
}
async function seedLease(db, accountId, device) {
  const now = Math.floor(Date.now() / 1000);
  const membershipId = crypto.randomUUID();
  const signingKeyId = "rotation-test-signing-key";
  db.raw.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,status,valid_from,valid_until,last_verified_at,provider_event_version,created_at,updated_at) " +
    "VALUES (?,?,'OWNER_GRANT',NULL,'FREE','ACTIVE',?,NULL,?,0,?,?)"
  ).run(membershipId, accountId, now - 10, now, now - 10, now - 10);
  const publicJwk = JSON.stringify({ kty: "EC", crv: "P-256", x: "A".repeat(43), y: "B".repeat(43) });
  db.raw.prepare(
    "INSERT INTO signing_key_registry (kid,environment,algorithm,public_jwk,status,valid_from,valid_until,revoked_at,root_signature,created_at) " +
    "VALUES (?,'staging','ES256',?,'ACTIVE',?,?,NULL,'test-root-signature',?)"
  ).run(signingKeyId, publicJwk, now - 10, now + 3600, now - 10);
  const leaseId = crypto.randomUUID();
  db.raw.prepare(
    "INSERT INTO lease_issuance_records (lease_id,account_id,device_id,policy_version,signing_key_id,lease_digest,issued_at,expires_at,revoked_at,environment,session_id,membership_id,membership_type,device_key_thumbprint,revocation_reason) " +
    "VALUES (?,?,?,?,?,?,?, ?,NULL,'staging',?,?,'FREE',?,NULL)"
  ).run(leaseId, accountId, device.id, 1, signingKeyId,
    b64url(crypto.getRandomValues(new Uint8Array(32))), now, now + 300,
    device.session.sessionId, membershipId, device.thumbprint);
  return leaseId;
}
async function signedRequest(device, pathName, bodyText, nonceByte) {
  const body = new TextEncoder().encode(bodyText);
  const timestamp = Math.floor(Date.now() / 1000);
  const requestId = crypto.randomUUID();
  const nonce = b64url(new Uint8Array(16).fill(nonceByte));
  const canonical = await createDeviceRequestCanonicalPayload({
    method: "POST", pathAndQuery: pathName, body, timestamp, nonce, requestId, deviceId: device.id,
  });
  const signature = b64url(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, device.pair.privateKey, new TextEncoder().encode(canonical),
  ));
  return new Request(HOST + pathName, {
    method: "POST",
    headers: {
      authorization: "Bearer " + device.session.accessToken,
      "content-type": "application/json",
      "content-length": String(body.byteLength),
      "x-ttr-device-id": device.id,
      "x-ttr-timestamp": String(timestamp),
      "x-ttr-nonce": nonce,
      "x-ttr-request-id": requestId,
      "x-ttr-signature": signature,
    },
    body: bodyText,
  });
}
function env(db, enabled = "true") {
  return {
    APP_ENV: "staging",
    DEVICE_KEY_ROTATION_ENDPOINT_ENABLED: enabled,
    DEVICE_RATE_LIMIT_PEPPER: "independent-device-key-rotation-pepper-longer-than-32-bytes",
    DB: db,
  };
}
async function getChallenge(db, device, nonceByte = 1) {
  const request = await signedRequest(device, "/v1/devices/key-rotation/challenge", "{}", nonceByte);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 201, await response.clone().text());
  return response.json();
}
async function prepareRotation(device, challenge) {
  const nextPair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const exported = await crypto.subtle.exportKey("jwk", nextPair.publicKey);
  const publicKey = { crv: "P-256", kty: "EC", x: exported.x, y: exported.y };
  const thumbprint = b64url(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(publicKey))));
  const timestamp = Math.floor(Date.now() / 1000);
  const idempotencyKey = b64url(crypto.getRandomValues(new Uint8Array(24)));
  const proofPayload = JSON.stringify([
    "TikTokReader device key rotation v1", device.id, challenge.challengeId, challenge.challenge,
    thumbprint, timestamp, idempotencyKey,
  ]);
  const proof = b64url(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, nextPair.privateKey, new TextEncoder().encode(proofPayload),
  ));
  const body = JSON.stringify({
    challengeId: challenge.challengeId, challenge: challenge.challenge, publicKey,
    timestamp, idempotencyKey, proof,
  });
  return { nextPair, thumbprint, body };
}

test("key rotation atomically replaces K1 with K2 and revokes its existing membership lease", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db);
  const device = await seedDevice(db, accountId);
  const leaseId = await seedLease(db, accountId, device);
  const challenge = await getChallenge(db, device);
  const next = await prepareRotation(device, challenge);
  const request = await signedRequest(device, "/v1/devices/key-rotation/complete", next.body, 2);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 200, await response.clone().text());
  const result = await response.json();
  assert.equal(result.deviceId, device.id);
  assert.equal(result.keyThumbprint, next.thumbprint);
  assert.equal(result.status, "ROTATED");

  const keys = db.raw.prepare("SELECT key_thumbprint,status FROM device_key_history WHERE device_id=? ORDER BY created_at")
    .all(device.id);
  assert.equal(keys.filter(x => x.status === "ACTIVE").length, 1);
  assert.equal(keys.find(x => x.key_thumbprint === device.thumbprint).status, "REPLACED");
  assert.equal(keys.find(x => x.key_thumbprint === next.thumbprint).status, "ACTIVE");
  const storedDevice = db.raw.prepare("SELECT key_thumbprint FROM devices WHERE id=?").get(device.id);
  assert.equal(storedDevice.key_thumbprint, next.thumbprint);
  assert.equal(db.raw.prepare("SELECT status FROM device_key_rotation_requests WHERE device_id=?").get(device.id).status, "COMPLETED");
  assert.equal(db.raw.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(challenge.challengeId).consumed_at !== null, true);
  assert.equal(db.raw.prepare("SELECT action FROM audit_events WHERE action='DEVICE_KEY_ROTATED'").get().action, "DEVICE_KEY_ROTATED");
  const lease = db.raw.prepare("SELECT revoked_at,revocation_reason FROM lease_issuance_records WHERE lease_id=?").get(leaseId);
  assert.notEqual(lease.revoked_at, null);
  assert.equal(lease.revocation_reason, "DEVICE_KEY_ROTATED");
});

test("completed rotation is idempotent when the client retries with K2 and a fresh request nonce", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db);
  const device = await seedDevice(db, accountId);
  const challenge = await getChallenge(db, device);
  const next = await prepareRotation(device, challenge);
  const first = await worker.fetch(
    await signedRequest(device, "/v1/devices/key-rotation/complete", next.body, 3), env(db));
  assert.equal(first.status, 200, await first.clone().text());

  const rotatedDevice = { ...device, pair: next.nextPair };
  const retry = await worker.fetch(
    await signedRequest(rotatedDevice, "/v1/devices/key-rotation/complete", next.body, 4), env(db));
  assert.equal(retry.status, 200, await retry.clone().text());
  assert.equal((await retry.json()).keyThumbprint, next.thumbprint);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM device_key_history WHERE device_id=?").get(device.id).n, 2);
  assert.equal(db.raw.prepare("SELECT COUNT(*) AS n FROM device_key_rotation_requests WHERE device_id=?").get(device.id).n, 1);
});

test("new-key proof failure leaves K1 active and does not consume challenge", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db);
  const device = await seedDevice(db, accountId);
  const challenge = await getChallenge(db, device);
  const next = await prepareRotation(device, challenge);
  const parsed = JSON.parse(next.body);
  parsed.proof = b64url(new Uint8Array(64).fill(7));
  const request = await signedRequest(device, "/v1/devices/key-rotation/complete", JSON.stringify(parsed), 5);
  const response = await worker.fetch(request, env(db));
  assert.equal(response.status, 401);
  assert.equal(db.raw.prepare("SELECT status FROM device_key_history WHERE device_id=?").get(device.id).status, "ACTIVE");
  assert.equal(db.raw.prepare("SELECT consumed_at FROM device_challenges WHERE id=?").get(challenge.challengeId).consumed_at, null);
});

test("key rotation endpoints remain disabled unless the staging feature flag is explicitly enabled", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db);
  const device = await seedDevice(db, accountId);
  const request = await signedRequest(device, "/v1/devices/key-rotation/challenge", "{}", 6);
  const response = await worker.fetch(request, env(db, "false"));
  assert.equal(response.status, 404);
});
