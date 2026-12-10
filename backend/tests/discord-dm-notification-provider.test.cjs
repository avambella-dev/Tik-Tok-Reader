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
  const ledger = new Map();
  return {
    ledger,
    get recipientLookups() { return recipientLookups; },
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() {
          if (sql.includes("FROM security_notification_delivery_attempts")) {
            return ledger.get(values[0]) ?? null;
          }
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
        async run() {
          if (sql.includes("INSERT OR IGNORE INTO security_notification_delivery_attempts")) {
            const [id, nonce, createdAt, updatedAt] = values;
            if (!ledger.has(id)) ledger.set(id, {
              status: "PREPARED", nonce, channel_id: null, message_id: null,
              error_code: null, created_at: createdAt, updated_at: updatedAt,
              send_started_at: null,
            });
            return { success: true, meta: { changes: 1 } };
          }
          if (sql.includes("UPDATE security_notification_delivery_attempts")) {
            const id = values[values.length - 1];
            const row = ledger.get(id);
            const next = sql.match(/SET status = '([A-Z_]+)'/);
            if (!row || !next) return { success: true, meta: { changes: 0 } };
            const status = next[1];
            if (status === "SENDING") {
              [row.channel_id, row.send_started_at, row.updated_at] = values;
            } else if (status === "SENT") {
              [row.message_id, row.updated_at] = values;
            } else if (status === "PREPARED" && values.length === 3) {
              [row.error_code, row.updated_at] = values;
              row.channel_id = null;
              row.send_started_at = null;
            } else if (status === "UNKNOWN" && sql.includes("STALE_SEND_OUTCOME_UNKNOWN")) {
              row.error_code = "STALE_SEND_OUTCOME_UNKNOWN";
              row.updated_at = values[0];
            } else {
              [row.error_code, row.updated_at] = values;
            }
            row.status = status;
            return { success: true, meta: { changes: 1 } };
          }
          throw new Error("UNEXPECTED_RUN");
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
  const replay = await provider.deliver(event(), event().id);
  assert.equal(nonces.length, 1);
  assert.equal(nonces[0].length, 25);
  assert.equal(replay.providerReference, "discord-message:345678901234567890");
});

test("long-lived ledger returns the confirmed message without another Discord send", async () => {
  const db = database();
  const requests = [];
  const provider = new DiscordDmNotificationProvider(db, {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async (url, init) => {
      requests.push(url);
      return url.endsWith("/channels")
        ? jsonResponse(200, { id: "234567890123456789" })
        : jsonResponse(200, { id: "345678901234567890" });
    },
  });
  await provider.deliver(event(), event().id);
  await provider.deliver(event(), event().id);
  assert.equal(requests.filter(url => url.endsWith("/messages")).length, 1);
  assert.equal(db.ledger.get(event().id).status, "SENT");
});

test("ambiguous message timeout is recorded UNKNOWN and never resent", async () => {
  const db = database();
  let messageCalls = 0;
  const provider = new DiscordDmNotificationProvider(db, {
    enabled: "true",
    botToken: TOKEN,
    fetcher: async url => {
      if (url.endsWith("/channels")) return jsonResponse(200, { id: "234567890123456789" });
      messageCalls += 1;
      throw new DOMException("connection lost after request", "TimeoutError");
    },
  });
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "DELIVERY_OUTCOME_UNKNOWN" && !error.retryable,
  );
  assert.equal(db.ledger.get(event().id).status, "UNKNOWN");
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "DELIVERY_OUTCOME_UNKNOWN" && !error.retryable,
  );
  assert.equal(messageCalls, 1);
});

test("a live SENDING ledger entry blocks a concurrent second send", async () => {
  const db = database();
  let release;
  let signalStarted;
  const gate = new Promise(resolve => { release = resolve; });
  const started = new Promise(resolve => { signalStarted = resolve; });
  let messageCalls = 0;
  const provider = new DiscordDmNotificationProvider(db, {
    enabled: "true",
    botToken: TOKEN,
    nowSeconds: () => 500,
    fetcher: async url => {
      if (url.endsWith("/channels")) return jsonResponse(200, { id: "234567890123456789" });
      messageCalls += 1;
      signalStarted();
      await gate;
      return jsonResponse(200, { id: "345678901234567890" });
    },
  });
  const first = provider.deliver(event(), event().id);
  await started;
  assert.equal(db.ledger.get(event().id).status, "SENDING");
  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "DELIVERY_IN_PROGRESS" && error.retryable,
  );
  assert.equal(messageCalls, 1);
  release();
  await first;
  assert.equal(db.ledger.get(event().id).status, "SENT");
});

async function nonceFor(id) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(id));
  return Array.from(new Uint8Array(digest))
    .map(value => value.toString(16).padStart(2, "0"))
    .join("")
    .slice(0, 25);
}

test("stale SENDING ledger is terminalized as UNKNOWN and never resent", async () => {
  const db = database();
  db.ledger.set(event().id, {
    status: "SENDING",
    nonce: await nonceFor(event().id),
    channel_id: "234567890123456789",
    message_id: null,
    error_code: null,
    created_at: 100,
    updated_at: 100,
    send_started_at: 100,
  });
  let providerCalls = 0;
  const provider = new DiscordDmNotificationProvider(db, {
    enabled: "true",
    botToken: TOKEN,
    nowSeconds: () => 1_000,
    fetcher: async () => {
      providerCalls += 1;
      return jsonResponse(200, { id: "345678901234567890" });
    },
  });

  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "DELIVERY_OUTCOME_UNKNOWN" && !error.retryable,
  );
  assert.equal(db.ledger.get(event().id).status, "UNKNOWN");
  assert.equal(db.ledger.get(event().id).error_code, "STALE_SEND_OUTCOME_UNKNOWN");
  assert.equal(providerCalls, 0);

  await assert.rejects(
    provider.deliver(event(), event().id),
    error => error instanceof SecurityNotificationDeliveryError &&
      error.code === "DELIVERY_OUTCOME_UNKNOWN" && !error.retryable,
  );
  assert.equal(providerCalls, 0);
});

