const test = require("node:test");
const assert = require("node:assert/strict");
const workerModule = require("../.test-build/index.js");
const worker = workerModule.default;

function createD1Mock(options = {}) {
  const db = {
    transaction: null,
    rateCount: options.rateCount ?? 0,
    statements: [],
    prepare(query) {
      const statement = {
        values: [],
        bind(...values) { this.values = values; return this; },
        async first() {
          if (query.includes("INSERT INTO oauth_rate_limits")) {
            db.rateCount += 1;
            return { request_count: db.rateCount };
          }
          if (query.includes("SELECT code_verifier_ciphertext")) {
            return db.transaction ? { code_verifier_ciphertext: db.transaction.code_verifier_ciphertext } : null;
          }
          return null;
        },
        async run() {
          if (query.includes("INSERT INTO oauth_transactions")) {
            db.transaction = {
              state_hash: this.values[1],
              browser_binding_hash: this.values[2],
              code_verifier_ciphertext: this.values[3],
            };
          }
          if (query.includes("UPDATE oauth_transactions SET consumed_at")) {
            return { success: true, meta: { changes: db.transaction ? 1 : 0 } };
          }
          return { success: true, meta: { changes: 1 } };
        },
      };
      db.statements.push(query);
      return statement;
    },
  };
  return db;
}

function createEnv(db = createD1Mock()) {
  return {
    APP_ENV: "staging",
    DISCORD_CLIENT_ID: "12345678901234567",
    DISCORD_CLIENT_SECRET: "test-client-secret-not-real",
    DISCORD_GUILD_ID: "22345678901234567",
    DISCORD_REQUIRED_ROLE_ID: "32345678901234567",
    DB: db,
  };
}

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

test("Discord OAuth issuer validation is exact", () => {
  assert.equal(workerModule.isValidDiscordIssuer("https://discord.com"), true);
  assert.equal(workerModule.isValidDiscordIssuer("https://discord.com.attacker.test"), false);
  assert.equal(workerModule.isValidDiscordIssuer(null), false);
});

test("Discord role validation requires an exact string role ID", () => {
  assert.equal(workerModule.hasRequiredDiscordRole(["role-a", "role-required"], "role-required"), true);
  assert.equal(workerModule.hasRequiredDiscordRole(["role-a"], "role-required"), false);
  assert.equal(workerModule.hasRequiredDiscordRole(["role-required", 123], "role-required"), false);
  assert.equal(workerModule.hasRequiredDiscordRole("role-required", "role-required"), false);
});

test("Discord OAuth start creates a PKCE S256 request and a protected browser cookie", async () => {
  const db = createD1Mock();
  const response = await worker.fetch(
    new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/start"),
    createEnv(db),
  );
  assert.equal(response.status, 302);
  const authorize = new URL(response.headers.get("location"));
  assert.equal(authorize.origin + authorize.pathname, "https://discord.com/oauth2/authorize");
  assert.equal(authorize.searchParams.get("response_type"), "code");
  assert.equal(authorize.searchParams.get("scope"), "identify guilds.members.read");
  assert.equal(authorize.searchParams.get("code_challenge_method"), "S256");
  assert.match(authorize.searchParams.get("state"), /^[A-Za-z0-9_-]{43}$/);
  assert.match(authorize.searchParams.get("code_challenge"), /^[A-Za-z0-9_-]{43}$/);
  const cookie = response.headers.get("set-cookie");
  assert.match(cookie, /^__Host-ttr_oauth_bind=/);
  assert.match(cookie, /Secure/);
  assert.match(cookie, /HttpOnly/);
  assert.match(cookie, /SameSite=Lax/);
  assert.match(cookie, /Path=\//);
  assert.ok(db.transaction?.code_verifier_ciphertext);
});

test("Discord OAuth start throttles requests after the configured limit", async () => {
  const db = createD1Mock({ rateCount: 8 });
  const response = await worker.fetch(
    new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/start"),
    createEnv(db),
  );
  assert.equal(response.status, 429);
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.equal(db.transaction, null);
});

test("Discord OAuth callback consumes its transaction and never returns provider tokens", async () => {
  const db = createD1Mock();
  const env = createEnv(db);
  const originalFetch = global.fetch;
  const calls = [];
  global.fetch = async (url) => {
    const target = String(url);
    calls.push(target);
    if (target === "https://discord.com/api/v10/oauth2/token") {
      return Response.json({ access_token: "temporary-access-token", token_type: "Bearer", scope: "identify guilds.members.read", expires_in: 600 });
    }
    if (target === "https://discord.com/api/v10/users/@me") {
      return Response.json({ id: "42345678901234567" });
    }
    if (target.endsWith("/users/@me/guilds/22345678901234567/member")) {
      return Response.json({ roles: ["32345678901234567"] });
    }
    if (target === "https://discord.com/api/v10/oauth2/token/revoke") {
      return new Response(null, { status: 200 });
    }
    throw new Error(`Unexpected Discord request: ${target}`);
  };

  try {
    const start = await worker.fetch(
      new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/start"),
      env,
    );
    const authorize = new URL(start.headers.get("location"));
    const cookie = start.headers.get("set-cookie").split(";")[0];
    const callbackUrl = new URL("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback");
    callbackUrl.searchParams.set("code", "test-authorization-code");
    callbackUrl.searchParams.set("state", authorize.searchParams.get("state"));
    callbackUrl.searchParams.set("iss", "https://discord.com");
    const response = await worker.fetch(new Request(callbackUrl, { headers: { cookie } }), env);
    const body = await response.text();
    assert.equal(response.status, 200);
    assert.match(body, /Discord verificado correctamente/);
    assert.doesNotMatch(body, /temporary-access-token|test-authorization-code/);
    assert.match(response.headers.get("set-cookie"), /Max-Age=0/);
    assert.ok(calls.includes("https://discord.com/api/v10/oauth2/token/revoke"));
    assert.ok(db.statements.some((sql) => sql.includes("UPDATE oauth_transactions SET consumed_at")));
  } finally {
    global.fetch = originalFetch;
  }
});

test("Discord OAuth callback rejects a missing issuer before token exchange", async () => {
  const db = createD1Mock();
  const response = await worker.fetch(
    new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback?code=code&state=state"),
    createEnv(db),
  );
  assert.equal(response.status, 400);
  assert.equal(response.headers.get("set-cookie")?.includes("Max-Age=0"), true);
});
