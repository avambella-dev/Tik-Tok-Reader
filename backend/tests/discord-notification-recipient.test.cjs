const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const {
  resolveDiscordDmRecipient,
  DiscordRecipientResolutionError,
} = require("../.test-build/security/discord-notification-recipient.js");

function createDatabase() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(migrations)
    .filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, name), "utf8"));
  }
  const database = {
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() { return sqlite.prepare(sql).get(...values) ?? null; },
      };
    },
  };
  return { sqlite, database };
}

function seedAccount(sqlite, accountId, discordId, status = "ACTIVE") {
  sqlite.prepare(
    `INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at)
     VALUES (?,?,? ,?,100,100)`,
  ).run(accountId, "TTR" + accountId.replace(/[^a-z0-9]/gi, "").padEnd(8, "0").slice(0, 12),
    "Cuenta", status);
  if (discordId) {
    sqlite.prepare(
      `INSERT INTO external_identities
        (id,account_id,provider,provider_subject,linked_at,verified_at,unlinked_at)
       VALUES (?,?, 'DISCORD', ?,100,100,NULL)`,
    ).run("identity-" + accountId, accountId, discordId);
  }
}

function grantConsent(sqlite, accountId, consentedAt = 200) {
  sqlite.prepare(
    `INSERT INTO account_security_notification_preferences
      (account_id,discord_dm_enabled,discord_dm_consent_version,
       discord_dm_consented_at,discord_dm_revoked_at,updated_at)
     VALUES (?,1,1,?,NULL,?)`,
  ).run(accountId, consentedAt, consentedAt);
}

test("no consent row suppresses Discord delivery", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "acct-no-consent", "12345678901234567");
  const result = await resolveDiscordDmRecipient(database, "acct-no-consent", 300);
  assert.equal(result.recipient, null);
  assert.equal(result.suppressedReason, "DISCORD_DM_CONSENT_NOT_GRANTED");
});

test("only active verified linked Discord identity with current consent resolves", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "acct-consented", "12345678901234567");
  grantConsent(sqlite, "acct-consented", 200);
  const result = await resolveDiscordDmRecipient(database, "acct-consented", 300);
  assert.deepEqual(result, {
    recipient: {
      recipientId: "12345678901234567",
      accountId: "acct-consented",
      consentVersion: 1,
    },
    suppressedReason: null,
  });
});

test("revoked consent suppresses delivery even when identity remains linked", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "acct-revoked", "12345678901234568");
  grantConsent(sqlite, "acct-revoked", 200);
  sqlite.prepare(
    `UPDATE account_security_notification_preferences
        SET discord_dm_enabled=0, discord_dm_revoked_at=250, updated_at=250
      WHERE account_id=?`,
  ).run("acct-revoked");
  const result = await resolveDiscordDmRecipient(database, "acct-revoked", 300);
  assert.equal(result.recipient, null);
  assert.equal(result.suppressedReason, "DISCORD_DM_CONSENT_NOT_GRANTED");
});

test("unlinked Discord identity cannot be used as recipient", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "acct-unlinked", "12345678901234569");
  grantConsent(sqlite, "acct-unlinked", 200);
  sqlite.prepare("UPDATE external_identities SET unlinked_at=250 WHERE account_id=?")
    .run("acct-unlinked");
  const result = await resolveDiscordDmRecipient(database, "acct-unlinked", 300);
  assert.equal(result.recipient, null);
  assert.equal(result.suppressedReason, "DISCORD_IDENTITY_NOT_LINKED");
});

test("suspended account cannot receive Discord security DMs", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "acct-suspended", "12345678901234570", "SUSPENDED");
  grantConsent(sqlite, "acct-suspended", 200);
  const result = await resolveDiscordDmRecipient(database, "acct-suspended", 300);
  assert.equal(result.recipient, null);
  assert.equal(result.suppressedReason, "ACCOUNT_NOT_ACTIVE");
});

test("consent timestamp in the future is not valid yet", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "acct-future-consent", "12345678901234571");
  grantConsent(sqlite, "acct-future-consent", 400);
  const result = await resolveDiscordDmRecipient(database, "acct-future-consent", 300);
  assert.equal(result.recipient, null);
  assert.equal(result.suppressedReason, "DISCORD_DM_CONSENT_NOT_GRANTED");
});

test("invalid account or time input is rejected", async () => {
  const { database } = createDatabase();
  await assert.rejects(
    resolveDiscordDmRecipient(database, "", 300),
    error => error instanceof DiscordRecipientResolutionError &&
      error.code === "INVALID_DISCORD_RECIPIENT_INPUT",
  );
  await assert.rejects(
    resolveDiscordDmRecipient(database, "acct-valid", 0),
    error => error instanceof DiscordRecipientResolutionError &&
      error.code === "INVALID_DISCORD_RECIPIENT_INPUT",
  );
});
