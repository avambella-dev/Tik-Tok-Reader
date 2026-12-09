const test = require("node:test");
const assert = require("node:assert/strict");
const worker = require("../.test-build/index.js").default;

test("health endpoint is public, minimal, and non-cacheable", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/health"));
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.equal(response.headers.get("x-content-type-options"), "nosniff");
  const body = await response.json();
  assert.equal(body.status, "ok");
  assert.equal(body.service, "tik-tok-reader-membership-api");
  assert.ok(typeof body.requestId === "string" && body.requestId.length > 0);
});

test("business API routes remain closed until security controls exist", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/v1/membership"));
  assert.equal(response.status, 501);
  assert.equal((await response.json()).error.code, "NOT_IMPLEMENTED");
});

test("unknown routes do not expose implementation details", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/internal"));
  assert.equal(response.status, 404);
  assert.equal((await response.json()).error.code, "NOT_FOUND");
});
