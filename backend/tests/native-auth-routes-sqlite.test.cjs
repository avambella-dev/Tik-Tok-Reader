const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { handleNativeAuthRoute } = require("../.test-build/security/native-auth-routes.js");
const {
  verifyNativeLoginAttemptFromOAuth,
  consumeNativeBootstrapCredential,
} = require("../.test-build/security/native-login-service.js");

const NOW = Math.floor(Date.now() / 1000);
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const SECRET = "discord-client-secret-for-native-route-tests";

function token() {
  return Buffer.from(webcrypto.getRandomValues(new Uint8Array(32))).toString("base64url");
}

async function challenge(verifier) {
  return Buffer.from(await webcrypto.subtle.digest(
    "SHA-256", new TextEncoder().encode(verifier),
  )).toString("base64url");
}

function createD1Sqlite() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const dir = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(dir).filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(dir, name), "utf8"));
  }
  function statement(sql) {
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
    sqlite,
    database: {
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
    },
  };
}

function activeAccount(sqlite) {
  const id = "native-route-account";
  sqlite.prepare(
    `INSERT INTO accounts (id, ttr_id, public_alias, searchable, status, created_at, updated_at)
     VALUES (?, ?, ?, 0, 'ACTIVE', ?, ?)`,
  ).run(id, "TTR-NATIVE-ROUTE01", "Native-Test", NOW, NOW);
  return id;
}

function request(pathname, body, options = {}) {
  return new Request(`https://${options.host ?? HOST}${pathname}`, {
    method: options.method ?? "POST",
    headers: {
      "content-type": "application/json",
      "cf-connecting-ip": options.ip ?? "192.0.2.50",
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

async function call(database, pathname, body, options = {}) {
  return handleNativeAuthRoute(
    request(pathname, body, options),
    { APP_ENV: options.appEnv ?? "staging", DISCORD_CLIENT_SECRET: SECRET, DB: database },
    "request-native-test",
  );
}

test("native endpoints are hidden outside the exact Staging host and environment", async () => {
  const { database } = createD1Sqlite();
  const body = { pollingSecret: token(), pkceChallenge: token() };
  const wrongHost = await call(database, "/v1/auth/native/start", body, { host: "example.com" });
  assert.equal(wrongHost.status, 404);
  const wrongEnvironment = await call(database, "/v1/auth/native/start", body, { appEnv: "production" });
  assert.equal(wrongEnvironment.status, 404);
});

test("native start validates input and returns only attempt metadata and browser authorization URL", async () => {
  const { sqlite, database } = createD1Sqlite();
  const invalid = await call(database, "/v1/auth/native/start", { pollingSecret: "bad", pkceChallenge: "bad" });
  assert.equal(invalid.status, 400);
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM native_login_attempts").get().n), 0);

  const pollingSecret = token();
  const pkceVerifier = token();
  const response = await call(database, "/v1/auth/native/start", {
    pollingSecret,
    pkceChallenge: await challenge(pkceVerifier),
  });
  assert.equal(response.status, 201);
  const result = await response.json();
  assert.match(result.attemptId, /^[0-9a-f-]{36}$/i);
  assert.equal(result.expiresAt, Math.floor(Date.now() / 1000) + 600);
  const authUrl = new URL(result.authorizationUrl);
  assert.equal(authUrl.hostname, HOST);
  assert.equal(authUrl.pathname, "/v1/auth/discord/start");
  assert.equal(authUrl.searchParams.get("native_attempt"), result.attemptId);
  assert.equal(JSON.stringify(result).includes(pollingSecret), false);
  assert.equal(JSON.stringify(result).includes(pkceVerifier), false);
  assert.equal(sqlite.prepare(
    "SELECT polling_secret_hash FROM native_login_attempts WHERE id = ?",
  ).get(result.attemptId).polling_secret_hash === pollingSecret, false);
});

test("polling secret protects status and the native flow returns a one-time bootstrap credential", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = activeAccount(sqlite);
  const pollingSecret = token();
  const pkceVerifier = token();
  const start = await call(database, "/v1/auth/native/start", {
    pollingSecret,
    pkceChallenge: await challenge(pkceVerifier),
  });
  const { attemptId } = await start.json();

  const unauthorized = await call(database, "/v1/auth/native/status", {
    attemptId, pollingSecret: token(),
  });
  assert.equal(unauthorized.status, 404);

  assert.equal(await verifyNativeLoginAttemptFromOAuth(database, attemptId, accountId, NOW + 1), true);
  const status = await call(database, "/v1/auth/native/status", { attemptId, pollingSecret });
  assert.equal(status.status, 200);
  assert.deepEqual(await status.json(), { status: "VERIFIED", requestId: "request-native-test" });

  const finalized = await call(database, "/v1/auth/native/finalize", {
    attemptId, pollingSecret, pkceVerifier,
  });
  assert.equal(finalized.status, 200);
  const bootstrap = await finalized.json();
  assert.match(bootstrap.bootstrapCredential, /^[A-Za-z0-9_-]{43}$/);
  assert.equal(bootstrap.expiresAt, Math.floor(Date.now() / 1000) + 60);
  assert.equal(JSON.stringify(bootstrap).includes(pollingSecret), false);
  assert.equal(JSON.stringify(bootstrap).includes(pkceVerifier), false);

  assert.deepEqual(
    await consumeNativeBootstrapCredential(database, bootstrap.bootstrapCredential, NOW + 2),
    { accountId },
  );
  assert.equal(await consumeNativeBootstrapCredential(
    database, bootstrap.bootstrapCredential, NOW + 3,
  ), null);
});

test("native attempt cancellation is authenticated and prevents OAuth verification", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = activeAccount(sqlite);
  const pollingSecret = token();
  const start = await call(database, "/v1/auth/native/start", {
    pollingSecret,
    pkceChallenge: token(),
  });
  const { attemptId } = await start.json();

  const cancelled = await call(database, "/v1/auth/native/cancel", { attemptId, pollingSecret });
  assert.equal(cancelled.status, 200);
  assert.equal((await cancelled.json()).status, "CANCELLED");
  assert.equal(await verifyNativeLoginAttemptFromOAuth(database, attemptId, accountId, NOW + 1), false);
});

test("native start rate limit fails closed after five attempts per IP per minute", async () => {
  const { sqlite, database } = createD1Sqlite();
  const results = [];
  for (let index = 0; index < 6; index += 1) {
    results.push(await call(database, "/v1/auth/native/start", {
      pollingSecret: token(), pkceChallenge: token(),
    }, { ip: "198.51.100.10" }));
  }
  assert.deepEqual(results.map(result => result.status), [201, 201, 201, 201, 201, 429]);
  assert.equal(results[5].headers.get("retry-after"), "60");
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM native_login_attempts").get().n), 5);
});

test("strict body parser rejects duplicate keys, escaped JSON and unexpected fields", async () => {
  const { database } = createD1Sqlite();
  const duplicate = new Request(`https://${HOST}/v1/auth/native/start`, {
    method: "POST",
    headers: { "content-type": "application/json", "cf-connecting-ip": "192.0.2.99" },
    body: `{"pollingSecret":"${token()}","pollingSecret":"${token()}","pkceChallenge":"${token()}"}`,
  });
  assert.equal((await handleNativeAuthRoute(
    duplicate, { APP_ENV: "staging", DISCORD_CLIENT_SECRET: SECRET, DB: database }, "request-native-test",
  )).status, 400);

  const extra = await call(database, "/v1/auth/native/start", {
    pollingSecret: token(), pkceChallenge: token(), accountId: "attacker-controlled",
  });
  assert.equal(extra.status, 400);
});
