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
const PEPPER = "security-delivery-review-pepper-longer-than-32-bytes";

function createDb() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys=ON");
  for (const file of fs.readdirSync(MIGRATIONS).filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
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

function encode(bytes) { return Buffer.from(bytes).toString("base64url"); }

async function setup(t, role = "OWNER") {
  const db = createDb();
  t.after(() => db.close());
  const now = Math.floor(Date.now() / 1000);
  const accountId = "delivery-review-" + role.toLowerCase();
  db.raw.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)",
  ).run(accountId, "TTRREV" + role.slice(0, 6) + "01", "Delivery Reviewer", now - 100, now - 100);
  db.raw.prepare(
    "INSERT INTO admin_role_assignments (id,account_id,role,assigned_at,reason_code) VALUES (?,?,?,?,'TEST')",
  ).run("role-" + role, accountId, role, now - 50);

  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const exported = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const jwk = { crv: "P-256", kty: "EC", x: exported.x, y: exported.y };
  const thumbprint = encode(await crypto.subtle.digest(
    "SHA-256", new TextEncoder().encode(JSON.stringify(jwk)),
  ));
  const deviceId = crypto.randomUUID();
  db.raw.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) VALUES (?,?,?,?,'ANDROID','Primary','1.0.0',?,?,NULL,'ACTIVE')",
  ).run(deviceId, accountId, JSON.stringify(jwk), thumbprint, now - 20, now - 10);
  db.raw.prepare(
    "INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at) VALUES (?,?,?,?,'ACTIVE',?,?)",
  ).run(crypto.randomUUID(), deviceId, thumbprint, JSON.stringify(jwk), now - 20, now - 20);
  const session = await createSession(db, accountId, deviceId, now);
  return { db, accountId, device: { id: deviceId, pair }, session };
}

async function signedGet(device, accessToken, nonceByte = 1, signatureOverride) {
  const pathName = "/v1/admin/security-delivery-review";
  const body = new Uint8Array();
  const timestamp = Math.floor(Date.now() / 1000);
  const requestId = crypto.randomUUID();
  const nonce = encode(new Uint8Array(16).fill(nonceByte));
  const canonical = await createDeviceRequestCanonicalPayload({
    method: "GET", pathAndQuery: pathName, body, timestamp, nonce, requestId, deviceId: device.id,
  });
  const signature = signatureOverride ?? encode(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" },
    device.pair.privateKey,
    new TextEncoder().encode(canonical),
  ));
  return new Request(HOST + pathName, {
    method: "GET",
    headers: {
      authorization: "Bearer " + accessToken,
      "x-ttr-device-id": device.id,
      "x-ttr-timestamp": String(timestamp),
      "x-ttr-nonce": nonce,
      "x-ttr-request-id": requestId,
      "x-ttr-signature": signature,
    },
  });
}

function env(db, enabled = "true") {
  return {
    APP_ENV: "staging",
    SECURITY_DELIVERY_REVIEW_ENDPOINT_ENABLED: enabled,
    DEVICE_RATE_LIMIT_PEPPER: PEPPER,
    DB: db,
  };
}

function seedDeadLetter(sqlite) {
  sqlite.prepare(
    "INSERT INTO security_event_outbox (id,event_type,aggregate_id,payload_digest,created_at,published_at,attempts) VALUES ('dead-review-route','ACCOUNT_RECOVERY_STARTED','opaque-recovery','digest',100,NULL,8)",
  ).run();
  sqlite.prepare(
    "UPDATE security_event_outbox SET delivery_status='DEAD_LETTER',last_error_code='MAX_ATTEMPTS_EXCEEDED' WHERE id='dead-review-route'",
  ).run();
}

test("active OWNER reads unresolved delivery cases through signed device and live session", async t => {
  const { db, accountId, device, session } = await setup(t, "OWNER");
  seedDeadLetter(db.raw);
  const response = await worker.fetch(await signedGet(device, session.accessToken), env(db));
  assert.equal(response.status, 200, await response.clone().text());
  assert.equal(response.headers.get("cache-control"), "no-store");
  const result = await response.json();
  assert.equal(result.count, 1);
  assert.equal(result.items[0].outboxId, "dead-review-route");
  assert.equal(result.items[0].outboxStatus, "DEAD_LETTER");
  assert.equal(db.raw.prepare(
    "SELECT COUNT(*) AS count FROM security_admin_delivery_review_audit WHERE actor_account_id=? AND result='SUCCESS'",
  ).get(accountId).count, 1);
  assert.equal(db.raw.prepare(
    "SELECT delivery_status FROM security_event_outbox WHERE id='dead-review-route'",
  ).get().delivery_status, "DEAD_LETTER");
});

test("authenticated SUPPORT role is denied and the denial is immutably audited", async t => {
  const { db, accountId, device, session } = await setup(t, "SUPPORT");
  const response = await worker.fetch(await signedGet(device, session.accessToken), env(db));
  assert.equal(response.status, 403);
  assert.equal((await response.json()).error.code, "ADMIN_ROLE_REQUIRED");
  const audit = db.raw.prepare(
    "SELECT result,reason_code FROM security_admin_delivery_review_audit WHERE actor_account_id=?",
  ).get(accountId);
  assert.equal(audit.result, "DENIED");
  assert.equal(audit.reason_code, "ADMIN_ROLE_REQUIRED");
});

test("invalid device signature cannot access the review or create an audit record", async t => {
  const { db, accountId, device, session } = await setup(t, "SECURITY_ADMIN");
  const response = await worker.fetch(
    await signedGet(device, session.accessToken, 4, "A".repeat(86)),
    env(db),
  );
  assert.equal(response.status, 401);
  assert.equal(db.raw.prepare(
    "SELECT COUNT(*) AS count FROM security_admin_delivery_review_audit WHERE actor_account_id=?",
  ).get(accountId).count, 0);
});

test("review endpoint remains hidden when disabled or outside exact Staging host", async t => {
  const { db, device, session } = await setup(t, "OWNER");
  const disabled = await worker.fetch(
    await signedGet(device, session.accessToken, 5),
    env(db, "false"),
  );
  assert.equal(disabled.status, 404);
  const wrongHostRequest = await signedGet(device, session.accessToken, 6);
  const wrongHost = new Request(
    "https://api.example.test/v1/admin/security-delivery-review",
    { method: "GET", headers: wrongHostRequest.headers },
  );
  const denied = await worker.fetch(wrongHost, env(db));
  assert.equal(denied.status, 404);
  assert.equal(db.raw.prepare(
    "SELECT COUNT(*) AS count FROM security_admin_delivery_review_audit",
  ).get().count, 0);
});
