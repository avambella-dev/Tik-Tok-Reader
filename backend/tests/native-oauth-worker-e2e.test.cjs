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

test("Worker completes native Discord OAuth, grants FULL only for the verified paid role, and hands off PKCE bootstrap", async () => {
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
    assert.equal(membership.plan, "FULL");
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

test("Worker allows FREE login when the paid Discord role is absent", async () => {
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
    assert.equal(callback.status, 200);
    assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM accounts").get().n), 1);
    const freeMembership = sqlite.prepare("SELECT plan,status FROM memberships").get();
    assert.equal(freeMembership.plan, "FREE");
    assert.equal(freeMembership.status, "ACTIVE");
    assert.equal(sqlite.prepare(
      "SELECT status FROM native_login_attempts WHERE id = ?",
    ).get(startBody.attemptId).status, "VERIFIED");
  } finally {
    globalThis.fetch = originalFetch;
  }
});


async function beginBrowserOAuth(env, ip = "203.0.113.30") {
  const start = await worker.fetch(new Request(`https://${HOST}/v1/auth/discord/start`, {
    method: "GET",
    headers: { "cf-connecting-ip": ip },
  }), env);
  assert.equal(start.status, 302);
  const cookie = start.headers.get("set-cookie").split(";")[0];
  const authorize = new URL(start.headers.get("location"));
  const callbackUrl = new URL(`https://${HOST}/v1/auth/discord/callback`);
  callbackUrl.searchParams.set("code", "mock-code");
  callbackUrl.searchParams.set("state", authorize.searchParams.get("state"));
  callbackUrl.searchParams.set("iss", "https://discord.com");
  return { cookie, callbackUrl };
}

function installDiscordSuccessMock() {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (input, init = {}) => {
    const url = String(input);
    calls.push({ url, method: init.method ?? "GET" });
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
    if (url.includes("/users/@me/guilds/") && url.endsWith("/member")) {
      return Response.json({ roles: [REQUIRED_ROLE] });
    }
    if (url === "https://discord.com/api/v10/oauth2/token/revoke") {
      return new Response(null, { status: 200 });
    }
    throw new Error("Unexpected external request: " + url);
  };
  return { originalFetch, calls };
}

test("OAuth rejects wrong browser binding and issuer without consuming the valid transaction", async () => {
  const { database } = createD1Sqlite();
  const env = {
    APP_ENV: "staging",
    DB: database,
    DISCORD_CLIENT_ID: "discord-client-id-test",
    DISCORD_CLIENT_SECRET: "discord-client-secret-test",
    DISCORD_GUILD_ID: "123456789012345678",
    DISCORD_REQUIRED_ROLE_ID: REQUIRED_ROLE,
  };
  const { cookie, callbackUrl } = await beginBrowserOAuth(env);
  const { originalFetch, calls } = installDiscordSuccessMock();

  try {
    const wrongCookie = await worker.fetch(new Request(callbackUrl, {
      method: "GET",
      headers: {
        cookie: "__Host-ttr_oauth_bind=" + token(),
        "cf-connecting-ip": "203.0.113.30",
      },
    }), env);
    assert.equal(wrongCookie.status, 400);
    assert.equal(calls.length, 0);

    const wrongIssuerUrl = new URL(callbackUrl);
    wrongIssuerUrl.searchParams.set("iss", "https://attacker.example");
    const wrongIssuer = await worker.fetch(new Request(wrongIssuerUrl, {
      method: "GET",
      headers: { cookie, "cf-connecting-ip": "203.0.113.30" },
    }), env);
    assert.equal(wrongIssuer.status, 400);
    assert.equal(calls.length, 0);

    const valid = await worker.fetch(new Request(callbackUrl, {
      method: "GET",
      headers: { cookie, "cf-connecting-ip": "203.0.113.30" },
    }), env);
    assert.equal(valid.status, 200);
    assert.equal(calls.filter(call => call.url.endsWith("/oauth2/token")).length, 1);

    const replay = await worker.fetch(new Request(callbackUrl, {
      method: "GET",
      headers: { cookie, "cf-connecting-ip": "203.0.113.30" },
    }), env);
    assert.equal(replay.status, 400);
    assert.equal(calls.filter(call => call.url.endsWith("/oauth2/token")).length, 1);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("OAuth callback rejects expired transactions before contacting Discord", async () => {
  const { sqlite, database } = createD1Sqlite();
  const env = {
    APP_ENV: "staging",
    DB: database,
    DISCORD_CLIENT_ID: "discord-client-id-test",
    DISCORD_CLIENT_SECRET: "discord-client-secret-test",
    DISCORD_GUILD_ID: "123456789012345678",
    DISCORD_REQUIRED_ROLE_ID: REQUIRED_ROLE,
  };
  const { cookie, callbackUrl } = await beginBrowserOAuth(env, "203.0.113.31");
  sqlite.prepare("UPDATE oauth_transactions SET created_at = 0, expires_at = 1").run();
  const originalFetch = globalThis.fetch;
  let discordCalls = 0;
  globalThis.fetch = async () => {
    discordCalls += 1;
    throw new Error("Discord must not be contacted for an expired transaction");
  };

  try {
    const callback = await worker.fetch(new Request(callbackUrl, {
      method: "GET",
      headers: { cookie, "cf-connecting-ip": "203.0.113.31" },
    }), env);
    assert.equal(callback.status, 400);
    assert.equal(discordCalls, 0);
    assert.equal(sqlite.prepare("SELECT consumed_at FROM oauth_transactions").get().consumed_at, null);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("OAuth start enforces the per-IP request limit", async () => {
  const { sqlite, database } = createD1Sqlite();
  const env = {
    APP_ENV: "staging",
    DB: database,
    DISCORD_CLIENT_ID: "discord-client-id-test",
    DISCORD_CLIENT_SECRET: "discord-client-secret-test",
    DISCORD_GUILD_ID: "123456789012345678",
    DISCORD_REQUIRED_ROLE_ID: REQUIRED_ROLE,
  };
  const request = () => new Request(`https://${HOST}/v1/auth/discord/start`, {
    method: "GET",
    headers: { "cf-connecting-ip": "203.0.113.32" },
  });

  const responses = [];
  for (let index = 0; index < 9; index += 1) {
    responses.push(await worker.fetch(request(), env));
  }
  assert.deepEqual(responses.slice(0, 8).map(response => response.status), Array(8).fill(302));
  assert.equal(responses[8].status, 429);
  assert.equal(Number(sqlite.prepare("SELECT COUNT(*) AS n FROM oauth_transactions").get().n), 8);
});

test("OAuth converts D1 rate-limit failures into a generic 503 without leaking details", async () => {
  const { database } = createD1Sqlite();
  const env = {
    APP_ENV: "staging",
    DB: {
      prepare(sql) {
        if (sql.includes("oauth_rate_limits")) throw new Error("private database diagnostic");
        return database.prepare(sql);
      },
      batch: statements => database.batch(statements),
    },
    DISCORD_CLIENT_ID: "discord-client-id-test",
    DISCORD_CLIENT_SECRET: "discord-client-secret-test",
    DISCORD_GUILD_ID: "123456789012345678",
    DISCORD_REQUIRED_ROLE_ID: REQUIRED_ROLE,
  };

  const response = await worker.fetch(new Request(`https://${HOST}/v1/auth/discord/start`, {
    method: "GET",
    headers: { "cf-connecting-ip": "203.0.113.33" },
  }), env);
  const body = await response.text();
  assert.equal(response.status, 503);
  assert.equal(body.includes("private database diagnostic"), false);
});


test("Discord role API outage never downgrades an existing FULL membership", async () => {
  const { sqlite, database } = createD1Sqlite();
  const accountId = "existing-full-account";
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)",
  ).run(accountId, "TTRFULLACCOUNT", "Existing Full", NOW - 100, NOW - 100);
  sqlite.prepare(
    "INSERT INTO external_identities (id,account_id,provider,provider_subject,linked_at,verified_at,unlinked_at) VALUES (?,?, 'DISCORD',?,?,?,NULL)",
  ).run("existing-discord-identity", accountId, DISCORD_SUBJECT, NOW - 100, NOW - 100);
  sqlite.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,status,valid_from,valid_until,last_verified_at,provider_event_version,created_at,updated_at) VALUES (?,?, 'DISCORD',?,'FULL','ACTIVE',?,NULL,?,0,?,?)",
  ).run("existing-full-membership", accountId, DISCORD_SUBJECT, NOW - 100, NOW - 100, NOW - 100, NOW - 100);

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
    if (url.includes("/users/@me/guilds/") && url.endsWith("/member")) {
      return Response.json({ message: "Discord temporarily unavailable" }, { status: 503 });
    }
    if (url.endsWith("/token/revoke")) return new Response(null, { status: 200 });
    throw new Error("Unexpected external request: " + url);
  };

  try {
    const pollingSecret = token();
    const pkceVerifier = token();
    const start = await worker.fetch(makeRequest("/v1/auth/native/start", {
      pollingSecret, pkceChallenge: await challenge(pkceVerifier),
    }), env);
    assert.equal(start.status, 201);
    const startBody = await start.json();
    const browserStart = await worker.fetch(new Request(startBody.authorizationUrl, {
      method: "GET", headers: { "cf-connecting-ip": "203.0.113.22" },
    }), env);
    assert.equal(browserStart.status, 302);
    const cookie = browserStart.headers.get("set-cookie").split(";")[0];
    const authorize = new URL(browserStart.headers.get("location"));
    const callbackUrl = new URL(`https://${HOST}/v1/auth/discord/callback`);
    callbackUrl.searchParams.set("code", "mock-code");
    callbackUrl.searchParams.set("state", authorize.searchParams.get("state"));
    callbackUrl.searchParams.set("iss", "https://discord.com");

    const callback = await worker.fetch(new Request(callbackUrl, {
      method: "GET", headers: { cookie, "cf-connecting-ip": "203.0.113.22" },
    }), env);
    assert.equal(callback.status, 502);
    const membership = sqlite.prepare(
      "SELECT plan,status,last_verified_at FROM memberships WHERE id='existing-full-membership'",
    ).get();
    assert.equal(membership.plan, "FULL");
    assert.equal(membership.status, "ACTIVE");
    assert.equal(membership.last_verified_at, NOW - 100);
    assert.equal(sqlite.prepare(
      "SELECT COUNT(*) AS n FROM lease_issuance_records WHERE revocation_reason='DISCORD_MEMBERSHIP_CHANGED'",
    ).get().n, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});
