const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  ACCESS_TOKEN_TTL_SECONDS,
  REFRESH_IDLE_TTL_SECONDS,
  SESSION_ABSOLUTE_TTL_SECONDS,
  calculateSessionExpiry,
  issueOpaqueSessionToken,
  hashPresentedSessionToken,
  isSessionWithinLifetime,
} = require("../.test-build/security/session-tokens.js");

test("issues a cryptographically random 256-bit opaque token and stores only its digest", async () => {
  const issued = await issueOpaqueSessionToken();
  assert.match(issued.token, /^[A-Za-z0-9_-]{43}$/);
  assert.match(issued.tokenHash, /^[A-Za-z0-9_-]{43}$/);
  assert.notEqual(issued.token, issued.tokenHash);
  assert.equal(await hashPresentedSessionToken(issued.token), issued.tokenHash);
});

test("different token issuances produce independent credentials", async () => {
  const first = await issueOpaqueSessionToken();
  const second = await issueOpaqueSessionToken();
  assert.notEqual(first.token, second.token);
  assert.notEqual(first.tokenHash, second.tokenHash);
});

test("applies 10-minute access, 30-day idle and 90-day absolute limits", () => {
  const now = 1_800_000_000;
  const expiry = calculateSessionExpiry(now);
  assert.equal(expiry.accessExpiresAt, now + ACCESS_TOKEN_TTL_SECONDS);
  assert.equal(expiry.idleExpiresAt, now + REFRESH_IDLE_TTL_SECONDS);
  assert.equal(expiry.absoluteExpiresAt, now + SESSION_ABSOLUTE_TTL_SECONDS);
});

test("never extends idle expiry beyond the absolute session deadline", () => {
  const now = 1_800_000_000;
  const absolute = now + 60;
  const expiry = calculateSessionExpiry(now, absolute);
  assert.equal(expiry.accessExpiresAt, absolute);
  assert.equal(expiry.idleExpiresAt, absolute);
  assert.equal(expiry.absoluteExpiresAt, absolute);
});

test("rejects an absolute deadline beyond 90 days", () => {
  const now = 1_800_000_000;
  assert.throws(
    () => calculateSessionExpiry(now, now + SESSION_ABSOLUTE_TTL_SECONDS + 1),
    /90-day policy/,
  );
});

test("rejects malformed presented token formats", async () => {
  await assert.rejects(hashPresentedSessionToken("not-a-session-token"));
  await assert.rejects(hashPresentedSessionToken("A".repeat(42)));
});

test("session is valid only before both idle and absolute deadlines", () => {
  const now = 1_800_000_000;
  assert.equal(isSessionWithinLifetime(now, now + 30, now + 90), true);
  assert.equal(isSessionWithinLifetime(now + 30, now + 30, now + 90), false);
  assert.equal(isSessionWithinLifetime(now + 90, now + 100, now + 90), false);
  assert.equal(isSessionWithinLifetime(now, now + 100, now + 90), false);
});
