const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  DiscordDmNotificationProvider,
} = require("../.test-build/security/discord-dm-notification-provider.js");
const {
  SecurityNotificationDeliveryError,
} = require("../.test-build/security/security-event-outbox.js");

const ACCOUNT = "account-123";
const RECOVERY = "recovery-123";
const DISCORD_ID = "123456789012345678";
const TOKEN = "test-token-never-log";

function event() {
  return {
    id: "outbox-event-123",
    eventType: "ACCOUNT_RECOVERY_STARTED",
    aggregateId: RECOVERY,
    payloadDigest: "opaque-digest",
    attempts: 1,
  };
}

function database(options = {}) {
  let recipientLookups = 0;
  return {
    get recipientLookups() { return recipientLookups; },
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() {
          if (sql.includes("FROM account_recoveries")) {
            return values[0] === RECOVERY ? { account_id: ACCOUNT } : null;
          }
          if (sql.includes("FROM accounts WHERE id = ?")) {
            return { id: ACCOUNT, status: "ACTIVE" };
          }
          if (sql.includes("FROM external_identities e")) {
            recipientLookups += 1;
            const revoked = options.revokeOnSecondLookup && recipientLookups >= 2;
            return {
              account_id: ACCOUNT,
              provider_subject: DISCORD_ID,
              discord_dm_enabled: revoked || options.consent === false ? 0 : 1,
              discord_dm_consent_version: 1,
              discord_dm_consented_at: 1,
              discord_dm_revoked_at: revoked ? 200 : null,
            };
          }
          throw new Error("UNEXPECTED_QUERY");
        },
      };
    },
  };
}

function jsonResponse(status, value, headers = {}) {
  return new Response(JSON.stringify(value), {
    status,
    headers: { "content-type": "application/json", ...headers },
  });
}

test("provider remains closed without explicit enable flag and bot token", async () => {
  let calls = 0;
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "false",
    botToken: TOKEN,
    fetcher: async () => { calls += 1; return jsonResponse(200, { id: DISCORD_ID }); },
  });
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "PROVIDER_UNAVAILABLE" && error.retryable,
  );
  assert.equal(calls, 0);
});

test("opted-out recipient is suppressed before any Discord request", async () => {
  let calls = 0;
  const provider = new DiscordDmNotificationProvider(database({ consent: false }), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async () => { calls += 1; return jsonResponse(200, { id: DISCORD_ID }); },
  });
  const result = await provider.deliver(event(), event().id);
  assert.equal(result.providerReference, "suppressed-DISCORD_DM_CONSENT_NOT_GRANTED");
  assert.equal(calls, 0);
});

test("sends only fixed security copy and enforces a stable Discord nonce", async () => {
  const calls = [];
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async (url, init) => {
      calls.push({ url, init, body: JSON.parse(init.body) });
      return calls.length === 1
        ? jsonResponse(200, { id: "234567890123456789" })
        : jsonResponse(200, { id: "345678901234567890" });
    },
  });
  const result = await provider.deliver(event(), event().id);
  assert.equal(calls.length, 2);
  assert.equal(calls[0].url, "https://discord.com/api/v10/users/@me/channels");
  assert.equal(calls[0].body.recipient_id, DISCORD_ID);
  assert.equal(calls[1].url, "https://discord.com/api/v10/channels/234567890123456789/messages");
  assert.equal(calls[1].body.enforce_nonce, true);
  assert.equal(calls[1].body.nonce.length, 25);
  assert.deepEqual(calls[1].body.allowed_mentions, { parse: [] });
  assert.match(calls[1].body.content, /^Tik Tok Reader:/);
  assert.equal(result.providerReference, "discord-message:345678901234567890");
  assert.equal(calls[0].init.headers.authorization, `Bot ${TOKEN}`);
});

test("rechecks consent after opening the DM and suppresses a newly revoked recipient", async () => {
  let calls = 0;
  const db = database({ revokeOnSecondLookup: true });
  const provider = new DiscordDmNotificationProvider(db, {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async () => { calls += 1; return jsonResponse(200, { id: "234567890123456789" }); },
  });
  const result = await provider.deliver(event(), event().id);
  assert.equal(db.recipientLookups, 2);
  assert.equal(calls, 1);
  assert.equal(result.providerReference, "suppressed-DISCORD_DM_CONSENT_NOT_GRANTED");
});

test("honors Discord retry_after for outbox scheduling", async () => {
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async () => jsonResponse(429, { retry_after: 12.5 }, { "retry-after": "12.5" }),
  });
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "PROVIDER_RATE_LIMITED" && error.retryAfterSeconds === 13,
  );
});

test("permanent Discord rejection is not retried and never exposes token", async () => {
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async () => jsonResponse(403, { message: "private details" }),
  });
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "PROVIDER_REJECTED" && error.retryable === false &&
      !error.message.includes(TOKEN) && !error.message.includes("private details"),
  );
});

test("rejects unknown event types without making provider requests", async () => {
  let calls = 0;
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async () => { calls += 1; return jsonResponse(200, { id: DISCORD_ID }); },
  });
  await assert.rejects(
    provider.deliver({ ...event(), eventType: "UNTRUSTED_TEXT" }, event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "PROVIDER_REJECTED",
  );
  assert.equal(calls, 0);
});

test("network timeout is classified as retryable without exposing provider details", async () => {
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async () => { throw new DOMException("private timeout detail", "TimeoutError"); },
  });
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "PROVIDER_TIMEOUT" && error.retryable &&
      !error.message.includes("private timeout detail"),
  );
});

test("Discord server errors are retryable", async () => {
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async () => jsonResponse(503, { message: "internal provider details" }),
  });
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "PROVIDER_UNAVAILABLE" && error.retryable &&
      !error.message.includes("internal provider details"),
  );
});

test("retries use the same deterministic nonce for the same outbox id", async () => {
  const nonces = [];
  const provider = new DiscordDmNotificationProvider(database(), {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async (url, init) => {
      if (url.endsWith("/messages")) nonces.push(JSON.parse(init.body).nonce);
      return url.endsWith("/channels")
        ? jsonResponse(200, { id: "234567890123456789" })
        : jsonResponse(200, { id: "345678901234567890" });
    },
  });
  await provider.deliver(event(), event().id);
  await provider.deliver(event(), event().id);
  assert.equal(nonces.length, 2);
  assert.equal(nonces[0], nonces[1]);
});
