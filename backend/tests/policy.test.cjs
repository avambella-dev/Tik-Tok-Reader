const test = require("node:test");
const assert = require("node:assert/strict");
const { resolvePermissions, hasPermission } = require("../.test-build/domain/access-policy.js");
const { isLeaseLifetimeWithinPolicy, MAX_OFFLINE_LEASE_SECONDS } = require("../.test-build/domain/lease.js");

test("FREE keeps LIVE and local speech while protected features stay disabled", () => {
  const p = resolvePermissions("FREE");
  assert.equal(p["live.connect"], true);
  assert.equal(p["live.read_comments"], true);
  assert.equal(p["tts.piper"], true);
  assert.equal(p["tts.edge"], true);
  assert.equal(p["tts.external"], false);
  assert.equal(p["history.view"], false);
  assert.equal(p["dj_music.use"], false);
  assert.equal(p["automations.use"], false);
});

test("FULL enables paid features and GUEST cannot invite", () => {
  const full = resolvePermissions("FULL");
  const guest = resolvePermissions("GUEST");
  assert.equal(hasPermission(full, "invitations.manage"), true);
  assert.equal(hasPermission(guest, "history.view"), true);
  assert.equal(hasPermission(guest, "dj_music.use"), true);
  assert.equal(hasPermission(guest, "invitations.manage"), false);
});

test("CUSTOM permissions are strict booleans and default to FREE", () => {
  const custom = resolvePermissions("CUSTOM", {
    "history.view": true,
    "dj_music.use": 1,
    "tts.external": "true",
  });
  assert.equal(custom["history.view"], true);
  assert.equal(custom["dj_music.use"], false);
  assert.equal(custom["tts.external"], false);
  assert.equal(custom["live.connect"], true);
});

test("CUSTOM without verified permission data is rejected", () => {
  assert.throws(() => resolvePermissions("CUSTOM"), /must be loaded/);
});

test("lease lifetime is positive and never exceeds 24 hours", () => {
  assert.equal(isLeaseLifetimeWithinPolicy(100, 100 + MAX_OFFLINE_LEASE_SECONDS), true);
  assert.equal(isLeaseLifetimeWithinPolicy(100, 100 + MAX_OFFLINE_LEASE_SECONDS + 1), false);
  assert.equal(isLeaseLifetimeWithinPolicy(100, 100), false);
  assert.equal(isLeaseLifetimeWithinPolicy(100, 99), false);
});

test("lease timestamps must be safe integers", () => {
  assert.equal(isLeaseLifetimeWithinPolicy(1.5, 10), false);
  assert.equal(isLeaseLifetimeWithinPolicy(Number.MAX_SAFE_INTEGER + 1, 20), false);
});
