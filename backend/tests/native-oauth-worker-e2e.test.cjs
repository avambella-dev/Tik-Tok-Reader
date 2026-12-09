const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const worker = require("../.test-build/index.js").default;

const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const NOW = Math.floor(Date.now() / 1000);
const DISCORD_SUBJECT = "123456789012345678";
const ACCESS_TOKEN = "discord-provider-access-token-test-only";
const REQUIRED_ROLE = "987654321098765432";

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

function makeRequest(pathname, body, headers = {}, method = "POST") {
  return new Request(`https://${HOST}${pathname}`, {
    method,
    headers: {
      ...(body === undefined ? {} : { "content-type": "application/json" }),
      "cf-connecting-ip": "203.0.113.20",
      ...headers,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

test("Worker completes native Discord OAuth, creates one FREE identity, and hands off PKCE bootstrap", async () => {
  const { sqlite, database } = createD1Sqlite();
  const env = {
    APP_ENV: "staging",
    DB: database,
    DISCORD_CLIENT_ID: "discord-client-id-test",
    DISCORD_CLIENT_SECRET: "discord-client-secret-test",
    DISCORD_GUILD_ID: "123456789012345678",
    DISCORD_REQUIRED_ROLE_ID: REQUIRED_ROLE,
  };
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (input, init = {}) => {
    const url = String(input);
    calls.push({ url, method: init.method ?? "GET" });
    if (url === "https://discord.com/api/v10/oauth2/token" && init.method === "POST") {
      return Response.json({
        access_token: ACCESS_TOKEN,
        token_type: "Bearer",
        expires_in: 300,
        scope: "identify guilds.members.read",
      });
    }
    if (url === "https://discord.com/api/v10/users/@me") {
      return Response.json({ id: DISCORD_SUBJECT });
    }
    if (url.includes("/users/@me/guilds/") && url.endsWith("/member")) {
      return Response.json({ roles: [REQUIRED_ROLE] });
    }
    if (url === "https://discord.com/api/v10/oauth2/token/revoke") {
      return new Response(null, { status: 200 });
    }
    throw new Error("Unexpected external request: " + url);
  };

  try {
    const pollingSecret = token();
    const pkceVerifier = token();
    const start = await worker.fetch(makeRequest("/v1/auth/native/start", {
      pollingSecret,
      pkceChallenge: await challenge(pkceVerifier),
    }), env);
    assert.equal(start.status, 201);
    const startBody = await start.json();
    assert.equal(start.headers.get("cache-control"), "no-store");

    // The native app opens this URL in the system browser. The browser, not
    // the app HTTP client, receives the OAuth binding cookie.
    const browserStart = await worker.fetch(new Request(startBody.authorizationUrl, {
      method: "GET",
      headers: { "cf-connecting-ip": "203.0.113.20" },
    }), env);
    assert.equal(browserStart.status, 302);
    const cookie = browserStart.headers.get("set-cookie").split(";")[0];
    const discordAuthorize = new URL(browserStart.headers.get("location"));
    assert.equal(discordAuthorize.hostname, "discord.com");
    assert.equal(discordAuthorize.searchParams.get("code_challenge_method"), "S256");
    const state = discordAuthorize.searchParams.get("state");

    const callbackUrl = new URL(`https://${HOST}/v1/auth/discord/callback`);
    callbackUrl.searchParams.set("code", "mock-discord-authorization-code");
    callbackUrl.searchParams.set("state", state);
    callbackUrl.searchParams.set("iss", "https://discord.com");
    const callback = await worker.fetch(new Request(callbackUrl, {
      method: "GET",
      headers: { cookie, "cf-connecting-ip": "203.0.113.20" },
    }), env);
    assert.equal(callback.status, 200);
    assert.match(await callback.text(), /Discord verificado/);
    assert.equal(callback.headers.get("cache-control"), "no-store");

    assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM accounts").get().n), 1);
    assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM external_identities").get().n), 1);
    assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM memberships").get().n), 1);
    const identity = sqlite.prepare(
      "SELECT provider, provider_subject FROM external_identities",
    ).get();
    assert.equal(identity.provider, "DISCORD");
    assert.equal(identity.provider_subject, DISCORD_SUBJECT);
    const membership = sqlite.prepare("SELECT plan, status FROM memberships").get();
    assert.equal(membership.plan, "FREE");
    assert.equal(membership.status, "ACTIVE");
    assert.equal(sqlite.prepare(
      "SELECT status FROM native_login_attempts WHERE id = ?",
    ).get(startBody.attemptId).status, "VERIFIED");

    const poll = await worker.fetch(makeRequest("/v1/auth/native/status", {
      attemptId: startBody.attemptId, pollingSecret,
    }), env);
    assert.equal(poll.status, 200);
    assert.equal((await poll.json()).status, "VERIFIED");

    const finalize = await worker.fetch(makeRequest("/v1/auth/native/finalize", {
      attemptId: startBody.attemptId, pollingSecret, pkceVerifier,
    }), env);
    assert.equal(finalize.status, 200);
    const bootstrap = await finalize.json();
    assert.match(bootstrap.bootstrapCredential, /^[A-Za-z0-9_-]{43}$/);
    assert.equal(JSON.stringify(bootstrap).includes(DISCORD_SUBJECT), false);
    assert.equal(JSON.stringify(bootstrap).includes(ACCESS_TOKEN), false);

    // Provider tokens are never written to D1; only OAuth verifier ciphertext
    // and first-party identity/session handoff metadata are persisted.
    const allText = sqlite.prepare(
      "SELECT code_verifier_ciphertext FROM oauth_transactions",
    ).all().map(row => row.code_verifier_ciphertext).join("|");
    assert.equal(allText.includes(ACCESS_TOKEN), false);
    assert.equal(calls.filter(call => call.url === "https://discord.com/api/v10/oauth2/token/revoke").length, 1);

    const replay = await worker.fetch(new Request(callbackUrl, {
      method: "GET",
      headers: { cookie, "cf-connecting-ip": "203.0.113.20" },
    }), env);
    assert.equal(replay.status, 400);
    assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM accounts").get().n), 1);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("Worker refuses to create an account when Discord role verification fails", async () => {
  const { sqlite, database } = createD1Sqlite();
  const env = {
    APP_ENV: "staging",
    DB: database,
    DISCORD_CLIENT_ID: "discord-client-id-test",
    DISCORD_CLIENT_SECRET: "discord-client-secret-test",
    DISCORD_GUILD_ID: "123456789012345678",
    DISCORD_REQUIRED_ROLE_ID: REQUIRED_ROLE,
  };
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async input => {
    const url = String(input);
    if (url === "https://discord.com/api/v10/oauth2/token") {
      return Response.json({
        access_token: ACCESS_TOKEN,
        token_type: "Bearer",
        expires_in: 300,
        scope: "identify guilds.members.read",
      });
    }
    if (url === "https://discord.com/api/v10/users/@me") {
      return Response.json({ id: DISCORD_SUBJECT });
    }
    if (url.includes("/member")) return Response.json({ roles: ["wrong-role"] });
    if (url.endsWith("/token/revoke")) return new Response(null, { status: 200 });
    throw new Error("Unexpected external request: " + url);
  };

  try {
    const pollingSecret = token();
    const pkceVerifier = token();
    const start = await worker.fetch(makeRequest("/v1/auth/native/start", {
      pollingSecret, pkceChallenge: await challenge(pkceVerifier),
    }), env);
    const startBody = await start.json();
    const browserStart = await worker.fetch(new Request(startBody.authorizationUrl, {
      method: "GET", headers: { "cf-connecting-ip": "203.0.113.21" },
    }), env);
    const cookie = browserStart.headers.get("set-cookie").split(";")[0];
    const authorize = new URL(browserStart.headers.get("location"));
    const callbackUrl = new URL(`https://${HOST}/v1/auth/discord/callback`);
    callbackUrl.searchParams.set("code", "mock-code");
    callbackUrl.searchParams.set("state", authorize.searchParams.get("state"));
    callbackUrl.searchParams.set("iss", "https://discord.com");

    const callback = await worker.fetch(new Request(callbackUrl, {
      method: "GET", headers: { cookie, "cf-connecting-ip": "203.0.113.21" },
    }), env);
    assert.equal(callback.status, 403);
    assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM accounts").get().n), 0);
    assert.equal(sqlite.prepare(
      "SELECT status FROM native_login_attempts WHERE id = ?",
    ).get(startBody.attemptId).status, "PENDING");
  } finally {
    globalThis.fetch = originalFetch;
  }
});
