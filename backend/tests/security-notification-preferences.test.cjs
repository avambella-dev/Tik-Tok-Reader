const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  getSecurityNotificationPreferences,
  setDiscordDmConsent,
  SecurityNotificationPreferenceError,
} = require("../.test-build/security/security-notification-preferences.js");

function createDatabase() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(migrations)
    .filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, name), "utf8"));
  }
  const wrap = (sql) => {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) ?? null; },
      async run() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
    };
  };
  const database = {
    prepare(sql) { return wrap(sql); },
    async batch(statements) {
      const results = [];
      for (const statement of statements) {
        const result = await statement.run();
        results.push(result);
      }
      return results;
    },
  };
  return { sqlite, database };
}

function seedAccount(sqlite, accountId, ttrId) {
  sqlite.prepare(
    `INSERT INTO accounts (id,ttr_id,public_alias,created_at,updated_at)
     VALUES (?,?,?,100,100)`,
  ).run(accountId, ttrId, "Usuario");
}

test("missing preference is opt-out and does not create a row", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "consent-default", "TTRCONSENT001");
  const preference = await getSecurityNotificationPreferences(database, "consent-default");
  assert.deepEqual(preference, {
    discordDmEnabled: false,
    consentVersion: null,
    consentedAt: null,
    revokedAt: null,
    updatedAt: null,
  });
  assert.equal(sqlite.prepare(
    "SELECT COUNT(*) AS count FROM account_security_notification_preferences",
  ).get().count, 0);
});

test("opt-in stores versioned consent and an audit record atomically", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "consent-opt-in", "TTRCONSENT002");
  const preference = await setDiscordDmConsent(database, "consent-opt-in", true, 200);
  assert.equal(preference.discordDmEnabled, true);
  assert.equal(preference.consentVersion, 1);
  assert.equal(preference.consentedAt, 200);
  assert.equal(preference.revokedAt, null);
  const audit = sqlite.prepare(
    "SELECT action, reason_code, metadata_json FROM audit_events WHERE target_account_id=?",
  ).get("consent-opt-in");
  assert.equal(audit.action, "SECURITY_NOTIFICATION_DISCORD_DM_CONSENT_GRANTED");
  assert.equal(audit.reason_code, "USER_OPTED_IN");
  assert.deepEqual(JSON.parse(audit.metadata_json), { channel: "DISCORD_DM", consentVersion: 1 });
});

test("revocation immediately disables DM consent and preserves consent evidence", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "consent-revoke", "TTRCONSENT003");
  await setDiscordDmConsent(database, "consent-revoke", true, 200);
  const revoked = await setDiscordDmConsent(database, "consent-revoke", false, 300);
  assert.equal(revoked.discordDmEnabled, false);
  assert.equal(revoked.consentVersion, 1);
  assert.equal(revoked.consentedAt, 200);
  assert.equal(revoked.revokedAt, 300);
  const audits = sqlite.prepare(
    "SELECT action FROM audit_events WHERE target_account_id=? ORDER BY created_at",
  ).all("consent-revoke");
  assert.deepEqual(audits.map(row => row.action), [
    "SECURITY_NOTIFICATION_DISCORD_DM_CONSENT_GRANTED",
    "SECURITY_NOTIFICATION_DISCORD_DM_CONSENT_REVOKED",
  ]);
});

test("re-consent creates a fresh consent timestamp and clears revocation", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "consent-cycle", "TTRCONSENT004");
  await setDiscordDmConsent(database, "consent-cycle", true, 200);
  await setDiscordDmConsent(database, "consent-cycle", false, 300);
  const enabled = await setDiscordDmConsent(database, "consent-cycle", true, 400);
  assert.equal(enabled.discordDmEnabled, true);
  assert.equal(enabled.consentedAt, 400);
  assert.equal(enabled.revokedAt, null);
});

test("inactive or missing account cannot change notification preferences", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "consent-inactive", "TTRCONSENT005");
  sqlite.prepare("UPDATE accounts SET status='SUSPENDED' WHERE id=?").run("consent-inactive");
  await assert.rejects(
    setDiscordDmConsent(database, "consent-inactive", true, 200),
    error => error instanceof SecurityNotificationPreferenceError && error.code === "ACCOUNT_NOT_ACTIVE",
  );
  await assert.rejects(
    getSecurityNotificationPreferences(database, "missing-consent-account"),
    error => error instanceof SecurityNotificationPreferenceError && error.code === "ACCOUNT_NOT_ACTIVE",
  );
});

test("database constraints reject enabling Discord DMs without explicit consent", () => {
  const { sqlite } = createDatabase();
  seedAccount(sqlite, "consent-constraint", "TTRCONSENT006");
  assert.throws(() => sqlite.prepare(
    `INSERT INTO account_security_notification_preferences
      (account_id, discord_dm_enabled, updated_at)
     VALUES ('consent-constraint', 1, 200)`,
  ).run(), /CHECK constraint failed/);
});
