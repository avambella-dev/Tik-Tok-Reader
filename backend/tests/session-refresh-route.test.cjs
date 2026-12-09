const test = require("node:test");
const assert = require("node:assert/strict");
const { handleSessionRefresh } = require("../.test-build/security/session-refresh-route.js");

const requestId = "refresh-http-test";

function env(overrides = {}) {
  return {
    APP_ENV: "staging",
    SESSION_REFRESH_ENDPOINT_ENABLED: "true",
    SESSION_IDEMPOTENCY_ENCRYPTION_KEY: "A".repeat(43),
    DEVICE_RATE_LIMIT_PEPPER: "test-device-rate-limit-pepper-with-more-than-32-bytes",
    DB: { prepare() { throw new Error("DB must not be touched by malformed requests"); } },
    ...overrides,
  };
}

function req(body, headers = {}) {
  return new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/sessions/refresh", {
    method: "POST",
    headers: { "content-type": "application/json", ...headers },
    body,
  });
}

test("refresh route remains unavailable unless the explicit Staging feature flag is enabled", async () => {
  const response = await handleSessionRefresh(
    req("{}"),
    env({ SESSION_REFRESH_ENDPOINT_ENABLED: "false" }),
    requestId,
  );
  assert.equal(response.status, 404);
  assert.equal(response.headers.get("cache-control"), "no-store");
});

test("refresh route rejects non-JSON content types before authentication", async () => {
  const response = await handleSessionRefresh(
    req("{}", { "content-type": "text/plain" }),
    env(),
    requestId,
  );
  assert.equal(response.status, 400);
  assert.equal((await response.json()).error.code, "UNSUPPORTED_MEDIA_TYPE");
});

test("refresh route rejects duplicate JSON credential keys", async () => {
  const token = "A".repeat(43);
  const idem = "B".repeat(22);
  const body = `{"refreshToken":"${token}","refreshToken":"${token}","idempotencyKey":"${idem}"}`;
  const response = await handleSessionRefresh(req(body), env(), requestId);
  assert.equal(response.status, 400);
  assert.equal((await response.json()).error.code, "INVALID_BODY");
});

test("refresh route rejects escaped duplicate credential keys", async () => {
  const token = "A".repeat(43);
  const idem = "B".repeat(22);
  const body = String.raw`{"refreshToken":"${token}","refresh\u0054oken":"${token}","idempotencyKey":"${idem}"}`;
  const response = await handleSessionRefresh(req(body), env(), requestId);
  assert.equal(response.status, 400);
  assert.equal((await response.json()).error.code, "INVALID_BODY");
});
test("refresh route rejects unknown JSON fields and malformed credentials", async () => {
  const body = JSON.stringify({
    refreshToken: "not-a-token",
    idempotencyKey: "B".repeat(22),
    extra: true,
  });
  const response = await handleSessionRefresh(req(body), env(), requestId);
  assert.equal(response.status, 400);
  assert.equal((await response.json()).error.code, "INVALID_BODY");
});

test("refresh route enforces the request body size limit", async () => {
  const response = await handleSessionRefresh(req(" ".repeat(4097)), env(), requestId);
  assert.equal(response.status, 400);
  assert.equal((await response.json()).error.code, "INVALID_BODY");
});

test("refresh route rejects requests without the signed device headers", async () => {
  const body = JSON.stringify({
    refreshToken: "A".repeat(43),
    idempotencyKey: "B".repeat(22),
  });
  const response = await handleSessionRefresh(req(body), env(), requestId);
  assert.equal(response.status, 400);
  assert.equal((await response.json()).error.code, "INVALID_DEVICE_REQUEST");
});
