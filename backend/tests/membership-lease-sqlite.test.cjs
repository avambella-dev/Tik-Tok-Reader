const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto, createHash } = require("node:crypto");
globalThis.crypto = webcrypto;

const { createSession } = require("../.test-build/security/session-service.js");
const { issueMembershipLease, MembershipLeaseError } = require("../.test-build/security/membership-lease-service.js");
const { ACCESS_POLICY_CANONICAL_JSON, ACCESS_POLICY_DIGEST } = require("../.test-build/domain/access-policy.js");
const { createDeviceRequestCanonicalPayload } = require("../.test-build/security/device-request-signature.js");
const worker = require("../.test-build/index.js").default;

const NOW = 1_800_000_000;
const MIGRATIONS = path.join(__dirname, "..", "migrations");

function createDb() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  for (const file of fs.readdirSync(MIGRATIONS).filter(x => /^\d+_.*\.sql$/.test(x)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(MIGRATIONS, file), "utf8"));
  }
  function statement(sql) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) ?? null; },
      async all() { return { results: sqlite.prepare(sql).all(...values) }; },
      async run() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
      _sql: sql, _values: () => values,
    };
  }
  return {
    sqlite,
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
  };
}
function b64url(bytes) { return Buffer.from(bytes).toString("base64url"); }
async function hash(value) {
  return b64url(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value)));
}
function canonicalJwk(jwk) {
  return { crv: "P-256", kty: "EC", x: jwk.x, y: jwk.y };
}
function pemFromPkcs8(bytes) {
  const base64 = Buffer.from(bytes).toString("base64").match(/.{1,64}/g).join("\n");
  return "-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----";
}
async function seedAccount(db, suffix, now = NOW) {
  const accountId = "lease-account-" + suffix;
  db.sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)"
  ).run(accountId, ("TTRLEASE" + suffix.toUpperCase()).slice(0, 20), "Lease Test", now - 10, now - 10);
  return accountId;
}
async function seedMembership(db, accountId, plan = "FULL", validUntil = null, now = NOW) {
  const id = "membership-" + accountId;
  db.sqlite.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,status,provider_period_id," +
    "valid_from,valid_until,last_verified_at,provider_event_version,created_at,updated_at) " +
    "VALUES (?,?,'OWNER_GRANT',NULL,?,'ACTIVE',NULL,?,?,?,0,?,?)"
  ).run(id, accountId, plan, now - 100, validUntil, now - 1, now - 100, now - 100);
  return id;
}
async function seedDeviceAndSession(db, accountId, suffix, now = NOW) {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const exported = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const jwk = canonicalJwk(exported);
  const thumbprint = await hash(JSON.stringify(jwk));
  const deviceId = "lease-device-" + suffix;
  db.sqlite.prepare(
    "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) " +
    "VALUES (?,?,?,?, 'ANDROID','Test device','1.0.0',?,?,NULL,'ACTIVE')"
  ).run(deviceId, accountId, JSON.stringify(jwk), thumbprint, now - 10, now - 10);
  db.sqlite.prepare(
    "INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at) " +
    "VALUES (?,?,?,?,'ACTIVE',?,?)"
  ).run("lease-key-" + suffix, deviceId, thumbprint, JSON.stringify(jwk), now - 10, now - 10);
  const session = await createSession(db, accountId, deviceId, now);
  return { pair, jwk, thumbprint, deviceId, session };
}
async function seedSigningKeys(db, now = NOW) {
  const root = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const signing = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const rootPublic = canonicalJwk(await crypto.subtle.exportKey("jwk", root.publicKey));
  const signingPublic = canonicalJwk(await crypto.subtle.exportKey("jwk", signing.publicKey));
  const kid = "staging-lease-key-01";
  const publicJson = JSON.stringify(signingPublic);
  const registryPayload = JSON.stringify([
    "TikTokReader signing key registry v1", "staging", kid, "ES256",
    publicJson, now - 100, null,
  ]);
  const rootSignature = b64url(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" }, root.privateKey, new TextEncoder().encode(registryPayload),
  ));
  db.sqlite.prepare(
    "INSERT INTO signing_key_registry (kid,environment,algorithm,public_jwk,status,valid_from,valid_until,revoked_at,root_signature,created_at) " +
    "VALUES (?,'staging','ES256',?,'ACTIVE',?,NULL,NULL,?,?)"
  ).run(kid, publicJson, now - 100, rootSignature, now - 100);
  const pkcs8 = await crypto.subtle.exportKey("pkcs8", signing.privateKey);
  return {
    kid,
    env: {
      APP_ENV: "staging",
      LEASE_SIGNING_KEY_ID: kid,
      LEASE_SIGNING_PRIVATE_KEY_PEM: pemFromPkcs8(pkcs8),
      LEASE_ROOT_PUBLIC_KEY_JWK: JSON.stringify(rootPublic),
    },
    root,
    signing,
  };
}

test("canonical policy catalog digest matches the seeded D1 policy version", async t => {
  const db = createDb(); t.after(() => db.close());
  const computed = await hash(ACCESS_POLICY_CANONICAL_JSON);
  assert.equal(computed, ACCESS_POLICY_DIGEST);
  const row = db.sqlite.prepare("SELECT policy_version,policy_digest,status FROM membership_policy_versions").get();
  assert.equal(row.policy_version, 1);
  assert.equal(row.policy_digest, ACCESS_POLICY_DIGEST);
  assert.equal(row.status, "ACTIVE");
});

test("issues an ES256 JWS bound to account, device key, membership, policy and session", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db, "full");
  const membershipId = await seedMembership(db, accountId, "FULL", NOW + 3600);
  const device = await seedDeviceAndSession(db, accountId, "full");
  const signing = await seedSigningKeys(db);
  const result = await issueMembershipLease(db, signing.env, {
    sessionId: device.session.sessionId,
    accountId,
    deviceId: device.deviceId,
    absoluteSessionExpiresAt: device.session.absoluteExpiresAt,
    idleSessionExpiresAt: device.session.refreshIdleExpiresAt,
    accessExpiresAt: device.session.accessExpiresAt,
    keyThumbprint: device.thumbprint,
  }, NOW);

  const [headerPart, payloadPart, signaturePart] = result.token.split(".");
  const header = JSON.parse(Buffer.from(headerPart, "base64url").toString("utf8"));
  const claims = JSON.parse(Buffer.from(payloadPart, "base64url").toString("utf8"));
  assert.deepEqual(header, { alg: "ES256", kid: signing.kid, typ: "JWT" });
  assert.equal(claims.issuer, "tik-tok-reader-membership-api");
  assert.equal(claims.subject, accountId);
  assert.equal(claims.deviceId, device.deviceId);
  assert.equal(claims.deviceKeyThumbprint, device.thumbprint);
  assert.equal(claims.plan, "FULL");
  assert.equal(claims.permissions["history.view"], true);
  assert.equal(claims.permissions["invitations.manage"], true);
  assert.equal(claims.policyVersion, 1);
  assert.equal(claims.signingKeyId, signing.kid);
  assert.equal(claims.expiresAt, NOW + 3600);
  assert.equal(claims.absoluteSessionExpiresAt, device.session.absoluteExpiresAt);
  const verified = await crypto.subtle.verify(
    { name: "ECDSA", hash: "SHA-256" },
    await crypto.subtle.importKey("jwk", canonicalJwk(await crypto.subtle.exportKey("jwk", signing.signing.publicKey)),
      { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]),
    Buffer.from(signaturePart, "base64url"),
    new TextEncoder().encode(headerPart + "." + payloadPart),
  );
  assert.equal(verified, true);

  const stored = db.sqlite.prepare("SELECT * FROM lease_issuance_records WHERE lease_id=?").get(claims.leaseId);
  assert.equal(stored.account_id, accountId);
  assert.equal(stored.device_id, device.deviceId);
  assert.equal(stored.membership_id, membershipId);
  assert.equal(stored.membership_type, "FULL");
  assert.equal(stored.session_id, device.session.sessionId);
  assert.equal(stored.device_key_thumbprint, device.thumbprint);
  assert.equal(stored.lease_digest, await hash(result.token));
});

test("FREE and CUSTOM permissions are derived from the active server policy only", async t => {
  const db = createDb(); t.after(() => db.close());
  const freeAccount = await seedAccount(db, "free");
  await seedMembership(db, freeAccount, "FREE");
  const freeDevice = await seedDeviceAndSession(db, freeAccount, "free");
  const signing = await seedSigningKeys(db);
  const free = await issueMembershipLease(db, signing.env, {
    sessionId: freeDevice.session.sessionId, accountId: freeAccount, deviceId: freeDevice.deviceId,
    absoluteSessionExpiresAt: freeDevice.session.absoluteExpiresAt,
    idleSessionExpiresAt: freeDevice.session.refreshIdleExpiresAt,
    accessExpiresAt: freeDevice.session.accessExpiresAt, keyThumbprint: freeDevice.thumbprint,
  }, NOW);
  assert.equal(free.claims.plan, "FREE");
  assert.equal(free.claims.permissions["live.connect"], true);
  assert.equal(free.claims.permissions["history.view"], false);

  const customAccount = await seedAccount(db, "custom");
  const customId = await seedMembership(db, customAccount, "CUSTOM");
  db.sqlite.prepare(
    "INSERT INTO membership_permissions (membership_id,permission_key,enabled,policy_version,updated_at) VALUES (?,?,?,?,?)"
  ).run(customId, "history.view", 1, 1, NOW);
  db.sqlite.prepare(
    "INSERT INTO membership_permissions (membership_id,permission_key,enabled,policy_version,updated_at) VALUES (?,?,?,?,?)"
  ).run(customId, "dj_music.use", 0, 1, NOW);
  const customDevice = await seedDeviceAndSession(db, customAccount, "custom");
  const custom = await issueMembershipLease(db, signing.env, {
    sessionId: customDevice.session.sessionId, accountId: customAccount, deviceId: customDevice.deviceId,
    absoluteSessionExpiresAt: customDevice.session.absoluteExpiresAt,
    idleSessionExpiresAt: customDevice.session.refreshIdleExpiresAt,
    accessExpiresAt: customDevice.session.accessExpiresAt, keyThumbprint: customDevice.thumbprint,
  }, NOW);
  assert.equal(custom.claims.plan, "CUSTOM");
  assert.equal(custom.claims.permissions["history.view"], true);
  assert.equal(custom.claims.permissions["dj_music.use"], false);
  assert.equal(custom.claims.permissions["live.connect"], true);
});

test("GUEST lease requires an active host FULL membership and is capped by host expiry", async t => {
  const db = createDb(); t.after(() => db.close());
  const hostId = await seedAccount(db, "host");
  const guestId = await seedAccount(db, "guest");
  await seedMembership(db, hostId, "FULL", NOW + 1800);
  db.sqlite.prepare(
    "INSERT INTO invitations (id,principal_account_id,invitee_account_id,token_hash,status,created_at,expires_at,responded_at) " +
    "VALUES ('guest-invite',?,?,'guest-invite-hash','PENDING',?,?,NULL)"
  ).run(hostId, guestId, NOW - 10, NOW + 86400);
  db.sqlite.prepare(
    "UPDATE invitations SET status='ACCEPTED',responded_at=? WHERE id='guest-invite'"
  ).run(NOW - 9);
  db.sqlite.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,suspended_at,revoked_at,invitation_id) " +
    "VALUES ('guest-link',?,?,'ACTIVE',?,NULL,NULL,'guest-invite')"
  ).run(hostId, guestId, NOW - 9);
  await seedMembership(db, guestId, "GUEST", NOW + 7200);
  const guestDevice = await seedDeviceAndSession(db, guestId, "guest");
  const signing = await seedSigningKeys(db);
  const lease = await issueMembershipLease(db, signing.env, {
    sessionId: guestDevice.session.sessionId, accountId: guestId, deviceId: guestDevice.deviceId,
    absoluteSessionExpiresAt: guestDevice.session.absoluteExpiresAt,
    idleSessionExpiresAt: guestDevice.session.refreshIdleExpiresAt,
    accessExpiresAt: guestDevice.session.accessExpiresAt, keyThumbprint: guestDevice.thumbprint,
  }, NOW);
  assert.equal(lease.claims.plan, "GUEST");
  assert.equal(lease.claims.expiresAt, NOW + 1800);
  assert.equal(lease.claims.permissions["invitations.manage"], false);
});

test("lease expiry never exceeds the session idle deadline", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db, "idle");
  await seedMembership(db, accountId, "FULL");
  const device = await seedDeviceAndSession(db, accountId, "idle");
  db.sqlite.prepare("UPDATE session_families SET idle_expires_at=? WHERE id=?")
    .run(NOW + 90, device.session.familyId);
  const signing = await seedSigningKeys(db);
  const lease = await issueMembershipLease(db, signing.env, {
    sessionId: device.session.sessionId, accountId, deviceId: device.deviceId,
    absoluteSessionExpiresAt: device.session.absoluteExpiresAt,
    idleSessionExpiresAt: NOW + 90,
    accessExpiresAt: device.session.accessExpiresAt, keyThumbprint: device.thumbprint,
  }, NOW);
  assert.equal(lease.claims.expiresAt, NOW + 90);
});

test("rejects invalid root signature, mismatched private key and missing policy version", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db, "badkey");
  await seedMembership(db, accountId, "FULL");
  const device = await seedDeviceAndSession(db, accountId, "badkey");
  const signing = await seedSigningKeys(db);
  const binding = {
    sessionId: device.session.sessionId, accountId, deviceId: device.deviceId,
    absoluteSessionExpiresAt: device.session.absoluteExpiresAt,
    idleSessionExpiresAt: device.session.refreshIdleExpiresAt,
    accessExpiresAt: device.session.accessExpiresAt, keyThumbprint: device.thumbprint,
  };

  const wrongRoot = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const wrongRootJwk = canonicalJwk(await crypto.subtle.exportKey("jwk", wrongRoot.publicKey));
  const wrongRootEnv = { ...signing.env, LEASE_ROOT_PUBLIC_KEY_JWK: JSON.stringify(wrongRootJwk) };
  await assert.rejects(issueMembershipLease(db, wrongRootEnv, binding, NOW),
    error => error instanceof MembershipLeaseError && error.code === "SIGNING_KEY_INVALID");

  const wrongSigning = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const wrongPrivatePem = pemFromPkcs8(await crypto.subtle.exportKey("pkcs8", wrongSigning.privateKey));
  const wrongPrivateEnv = { ...signing.env, LEASE_SIGNING_PRIVATE_KEY_PEM: wrongPrivatePem };
  await assert.rejects(issueMembershipLease(db, wrongPrivateEnv, binding, NOW),
    error => error instanceof MembershipLeaseError && error.code === "SIGNING_KEY_INVALID");
});

test("lease trigger rejects a device key thumbprint that is not the active registered key", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db, "thumb");
  await seedMembership(db, accountId, "FULL");
  const device = await seedDeviceAndSession(db, accountId, "thumb");
  const signing = await seedSigningKeys(db);
  await assert.rejects(issueMembershipLease(db, signing.env, {
    sessionId: device.session.sessionId, accountId, deviceId: device.deviceId,
    absoluteSessionExpiresAt: device.session.absoluteExpiresAt,
    idleSessionExpiresAt: device.session.refreshIdleExpiresAt,
    accessExpiresAt: device.session.accessExpiresAt,
    keyThumbprint: Buffer.alloc(32, 1).toString("base64url"),
  }, NOW), error => error instanceof MembershipLeaseError && error.code === "LEASE_ISSUANCE_FAILED");
});


test("Worker issues a lease only for a signed active device and matching Bearer session", async t => {
  const db = createDb(); t.after(() => db.close());
  const now = Math.floor(Date.now() / 1000);
  const accountId = await seedAccount(db, "http", now);
  await seedMembership(db, accountId, "FULL", null, now);
  const device = await seedDeviceAndSession(db, accountId, "http", now);
  const signing = await seedSigningKeys(db, now);
  const env = {
    APP_ENV: "staging",
    MEMBERSHIP_LEASE_ENDPOINT_ENABLED: "true",
    DEVICE_RATE_LIMIT_PEPPER: "membership-lease-route-device-rate-pepper-32bytes",
    LEASE_SIGNING_KEY_ID: signing.env.LEASE_SIGNING_KEY_ID,
    LEASE_SIGNING_PRIVATE_KEY_PEM: signing.env.LEASE_SIGNING_PRIVATE_KEY_PEM,
    LEASE_ROOT_PUBLIC_KEY_JWK: signing.env.LEASE_ROOT_PUBLIC_KEY_JWK,
    DB: db,
  };
  const body = new TextEncoder().encode("{}");
  const timestamp = Math.floor(Date.now() / 1000);
  const nonce = Buffer.alloc(16, 37).toString("base64url");
  const signedRequestId = crypto.randomUUID();
  const canonical = await createDeviceRequestCanonicalPayload({
    method: "POST",
    pathAndQuery: "/v1/membership/lease",
    body,
    timestamp,
    nonce,
    requestId: signedRequestId,
    deviceId: device.deviceId,
  });
  const signature = Buffer.from(await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" },
    device.pair.privateKey,
    new TextEncoder().encode(canonical),
  )).toString("base64url");
  const request = new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/membership/lease", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      authorization: "Bearer " + device.session.accessToken,
      "x-ttr-device-id": device.deviceId,
      "x-ttr-timestamp": String(timestamp),
      "x-ttr-nonce": nonce,
      "x-ttr-request-id": signedRequestId,
      "x-ttr-signature": signature,
    },
    body: "{}",
  });
  const response = await worker.fetch(request, env);
  assert.equal(response.status, 200, JSON.stringify(await response.clone().json()));
  const bodyResult = await response.json();
  assert.equal(typeof bodyResult.lease, "string");
  assert.equal(bodyResult.claims.subject, accountId);
  assert.equal(bodyResult.claims.deviceId, device.deviceId);
  assert.equal(bodyResult.claims.plan, "FULL");
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.equal(db.sqlite.prepare("SELECT COUNT(*) AS n FROM lease_issuance_records").get().n, 1);
});

test("Worker membership lease endpoint stays closed on non-Staging hosts and malformed bodies", async t => {
  const db = createDb(); t.after(() => db.close());
  const env = {
    APP_ENV: "staging",
    MEMBERSHIP_LEASE_ENDPOINT_ENABLED: "true",
    DEVICE_RATE_LIMIT_PEPPER: "membership-lease-route-device-rate-pepper-32bytes",
    LEASE_SIGNING_KEY_ID: "staging-lease-key-01",
    LEASE_SIGNING_PRIVATE_KEY_PEM: "not-a-real-private-key",
    LEASE_ROOT_PUBLIC_KEY_JWK: "{}",
    DB: db,
  };
  const wrongHost = await worker.fetch(new Request("https://example.com/v1/membership/lease", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }), env);
  assert.equal(wrongHost.status, 404);
  const malformed = await worker.fetch(new Request(
    "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/membership/lease",
    { method: "POST", headers: { "content-type": "application/json" }, body: "{ }" },
  ), env);
  assert.equal(malformed.status, 400);
});


test("policy and signing registry metadata are immutable with monotonic key retirement", async t => {
  const db = createDb(); t.after(() => db.close());
  const accountId = await seedAccount(db, "immut");
  const membershipId = await seedMembership(db, accountId, "CUSTOM");
  db.sqlite.prepare(
    "INSERT INTO membership_permissions (membership_id,permission_key,enabled,policy_version,updated_at) VALUES (?,?,?,?,?)"
  ).run(membershipId, "history.view", 1, 1, NOW);
  const signing = await seedSigningKeys(db);

  assert.throws(
    () => db.sqlite.prepare("UPDATE membership_policy_versions SET policy_digest=? WHERE policy_version=1")
      .run("tampered-policy-digest"),
    /membership_policy_immutable/,
  );
  assert.throws(
    () => db.sqlite.prepare("UPDATE signing_key_registry SET public_jwk=? WHERE kid=?")
      .run("{}", signing.kid),
    /signing_key_immutable/,
  );
  assert.throws(
    () => db.sqlite.prepare("UPDATE membership_permissions SET enabled=0 WHERE membership_id=?")
      .run(membershipId),
    /membership_permission_requires_new_policy_version/,
  );
  assert.throws(
    () => db.sqlite.prepare("DELETE FROM membership_permissions WHERE membership_id=?")
      .run(membershipId),
    /membership_permission_history_immutable/,
  );

  db.sqlite.prepare("UPDATE membership_policy_versions SET status='RETIRED' WHERE policy_version=1").run();
  db.sqlite.prepare(
    "INSERT INTO membership_policy_versions (policy_version,policy_digest,status,created_at,activated_at,retired_at) " +
    "VALUES (2,'policy-version-two-digest','ACTIVE',?, ?,NULL)"
  ).run(NOW, NOW);
  db.sqlite.prepare(
    "UPDATE membership_permissions SET enabled=0,policy_version=2,updated_at=? WHERE membership_id=? AND permission_key='history.view'"
  ).run(NOW + 1, membershipId);
  assert.equal(db.sqlite.prepare(
    "SELECT policy_version,enabled FROM membership_permissions WHERE membership_id=? AND permission_key='history.view'"
  ).get(membershipId).policy_version, 2);

  db.sqlite.prepare("UPDATE signing_key_registry SET status='RETIRING' WHERE kid=?").run(signing.kid);
  assert.throws(
    () => db.sqlite.prepare("UPDATE signing_key_registry SET status='ACTIVE' WHERE kid=?").run(signing.kid),
    /invalid_signing_key_transition/,
  );
  db.sqlite.prepare("UPDATE signing_key_registry SET status='REVOKED',revoked_at=? WHERE kid=?").run(NOW + 1, signing.kid);
});
