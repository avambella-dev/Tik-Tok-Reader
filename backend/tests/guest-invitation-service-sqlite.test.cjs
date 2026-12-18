const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { handleGuestInvitationRoute } = require("../.test-build/security/guest-invitation-routes.js");

const {
  createGuestInvitation,
  listIncomingGuestInvitations,
  acceptGuestInvitation,
  rejectGuestInvitation,
  cancelGuestInvitation,
  revokeGuestRelationship,
  getGuestRelationship,
  GuestInvitationError,
} = require("../.test-build/security/guest-invitation-service.js");

function createD1() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys=ON");
  const dir = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(dir).filter(n => /^\d+_.*\.sql$/.test(n)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(dir, name), "utf8"));
  }
  function statement(sql) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) ?? null; },
      async all() { return { results: sqlite.prepare(sql).all(...values) }; },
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
    db: {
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
function seedAccount(sqlite, id, ttrId, alias) {
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',?,?)",
  ).run(id, ttrId, alias, Math.floor(Date.now()/1000)-100, Math.floor(Date.now()/1000)-100);
}
function seedFullHost(sqlite, hostId) {
  const now = Math.floor(Date.now()/1000);
  sqlite.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,provider_period_id,status,valid_from,valid_until,last_verified_at,provider_event_version,created_at,updated_at) " +
    "VALUES (?,?, 'DISCORD','123456789012345678','FULL','period-host-1','ACTIVE',?,NULL,?,0,?,?)",
  ).run("full-"+hostId, hostId, now-100, now-1, now-100, now-100);
  return { now, membershipId: "full-"+hostId, validFrom: now-100 };
}
async function createInitialGuest(db, hostId, guestTtrId, now) {
  const invitation = await createGuestInvitation(db, hostId, guestTtrId, now);
  return invitation;
}

test("only the addressed TTR account can discover and accept an invitation", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-1", "TTRHOST001", "Host");
  seedAccount(sqlite, "guest-1", "TTRGUEST001", "Guest");
  seedAccount(sqlite, "other-1", "TTROTHER001", "Other");
  seedFullHost(sqlite, "host-1");
  const invitation = await createInitialGuest(db, "host-1", "TTRGUEST001", Math.floor(Date.now()/1000));
  assert.equal((await listIncomingGuestInvitations(db, "guest-1")).length, 1);
  assert.equal((await listIncomingGuestInvitations(db, "other-1")).length, 0);
  await assert.rejects(
    acceptGuestInvitation(db, "other-1", invitation.invitationId),
    error => error instanceof GuestInvitationError && error.code === "INVITEE_MISMATCH",
  );
  const accepted = await acceptGuestInvitation(db, "guest-1", invitation.invitationId);
  assert.equal(accepted.replacedGuest, false);
  assert.ok(await getGuestRelationship(db, "host-1"));
  assert.equal(sqlite.prepare("SELECT status FROM memberships WHERE account_id='guest-1' AND plan='GUEST'").get().status, "ACTIVE");
  sqlite.close();
});

test("the current guest remains active until a replacement accepts; acceptance atomically revokes the old guest", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-2", "TTRHOST002", "Host Two");
  seedAccount(sqlite, "guest-2a", "TTRGUEST002", "Guest A");
  seedAccount(sqlite, "guest-2b", "TTRGUEST003", "Guest B");
  const { now } = seedFullHost(sqlite, "host-2");
  const first = await createGuestInvitation(db, "host-2", "TTRGUEST002", now);
  await acceptGuestInvitation(db, "guest-2a", first.invitationId, now+1);
  const second = await createGuestInvitation(db, "host-2", "TTRGUEST003", now+2);
  assert.equal(sqlite.prepare("SELECT status FROM guest_relationships WHERE guest_account_id='guest-2a'").get().status, "ACTIVE");
  const replaced = await acceptGuestInvitation(db, "guest-2b", second.invitationId, now+3);
  assert.equal(replaced.replacedGuest, true);
  assert.equal(sqlite.prepare("SELECT status FROM guest_relationships WHERE guest_account_id='guest-2a'").get().status, "REVOKED");
  assert.equal(sqlite.prepare("SELECT status FROM memberships WHERE account_id='guest-2a' AND plan='GUEST'").get().status, "REVOKED");
  assert.equal(sqlite.prepare("SELECT status FROM guest_relationships WHERE guest_account_id='guest-2b'").get().status, "ACTIVE");
  assert.equal(sqlite.prepare("SELECT replacements_used FROM guest_replacement_periods WHERE principal_account_id='host-2'").get().replacements_used, 1);
  sqlite.close();
});

test("expired invitations cannot be accepted and are transitioned to EXPIRED", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-3", "TTRHOST003", "Host Three");
  seedAccount(sqlite, "guest-3", "TTRGUEST004", "Guest Three");
  const { now } = seedFullHost(sqlite, "host-3");
  const invitation = await createGuestInvitation(db, "host-3", "TTRGUEST004", now);
  await assert.rejects(
    acceptGuestInvitation(db, "guest-3", invitation.invitationId, invitation.expiresAt),
    error => error instanceof GuestInvitationError && error.code === "INVITATION_EXPIRED",
  );
  assert.equal(sqlite.prepare("SELECT status FROM invitations WHERE id=?").get(invitation.invitationId).status, "EXPIRED");
  sqlite.close();
});

test("a host without active FULL membership cannot create or revoke guest access", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-4", "TTRHOST004", "Host Four");
  await assert.rejects(
    createGuestInvitation(db, "host-4", "TTRGUEST005"),
    error => error instanceof GuestInvitationError && error.code === "HOST_NOT_FULL",
  );
  await assert.rejects(
    revokeGuestRelationship(db, "host-4"),
    error => error instanceof GuestInvitationError && error.code === "HOST_NOT_FULL",
  );
  sqlite.close();
});

test("host can cancel pending invite and revoke active guest", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-5", "TTRHOST005", "Host Five");
  seedAccount(sqlite, "guest-5", "TTRGUEST006", "Guest Five");
  const { now } = seedFullHost(sqlite, "host-5");
  const invitation = await createGuestInvitation(db, "host-5", "TTRGUEST006", now);
  assert.equal(await cancelGuestInvitation(db, "host-5", invitation.invitationId, now+1), true);
  assert.equal(sqlite.prepare("SELECT status FROM invitations WHERE id=?").get(invitation.invitationId).status, "CANCELLED");
  const second = await createGuestInvitation(db, "host-5", "TTRGUEST006", now+2);
  await acceptGuestInvitation(db, "guest-5", second.invitationId, now+3);
  assert.equal(await revokeGuestRelationship(db, "host-5", now+4), true);
  assert.equal(sqlite.prepare("SELECT status FROM memberships WHERE account_id='guest-5' AND plan='GUEST'").get().status, "REVOKED");
  sqlite.close();
});

test("removing a guest does not reset replacement usage in the same FULL provider period", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-removed", "TTRHOST007", "Host Seven");
  seedAccount(sqlite, "guest-removed-a", "TTRGUEST009", "Guest A");
  seedAccount(sqlite, "guest-removed-b", "TTRGUEST010", "Guest B");
  const { now } = seedFullHost(sqlite, "host-removed");
  const first = await createGuestInvitation(db, "host-removed", "TTRGUEST009", now);
  await acceptGuestInvitation(db, "guest-removed-a", first.invitationId, now+1);
  assert.equal(await revokeGuestRelationship(db, "host-removed", now+2), true);
  const next = await createGuestInvitation(db, "host-removed", "TTRGUEST010", now+3);
  assert.equal(next.isReplacement, true);
  await acceptGuestInvitation(db, "guest-removed-b", next.invitationId, now+4);
  assert.equal(sqlite.prepare("SELECT replacements_used FROM guest_replacement_periods WHERE principal_account_id='host-removed'").get().replacements_used, 1);
  assert.equal(sqlite.prepare("SELECT COUNT(*) AS n FROM guest_relationships WHERE principal_account_id='host-removed' AND status='ACTIVE'").get().n, 1);
  sqlite.close();
});

test("database rejects a replacement activation unless the provider-period counter was advanced", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-guard", "TTRHOST008", "Host Guard");
  seedAccount(sqlite, "guest-guard-a", "TTRGUEST011", "Guest A");
  seedAccount(sqlite, "guest-guard-b", "TTRGUEST012", "Guest B");
  const { now } = seedFullHost(sqlite, "host-guard");
  const first = await createGuestInvitation(db, "host-guard", "TTRGUEST011", now);
  await acceptGuestInvitation(db, "guest-guard-a", first.invitationId, now+1);
  await revokeGuestRelationship(db, "host-guard", now+2);
  const replacement = await createGuestInvitation(db, "host-guard", "TTRGUEST012", now+3);
  sqlite.prepare("UPDATE invitations SET status='ACCEPTED',invitee_account_id='guest-guard-b',responded_at=? WHERE id=?")
    .run(now+4, replacement.invitationId);
  assert.throws(() => sqlite.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) " +
    "VALUES ('guard-rel-new','host-guard','guest-guard-b','ACTIVE',?,?)",
  ).run(now+4, replacement.invitationId), /guest replacement counter must advance/);
  assert.equal(sqlite.prepare("SELECT COUNT(*) AS n FROM guest_relationships WHERE principal_account_id='host-guard' AND status='ACTIVE'").get().n, 0);
  sqlite.close();
});

test("replacement allowance is capped at four per FULL provider period", async () => {
  const { sqlite, db } = createD1();
  seedAccount(sqlite, "host-6", "TTRHOST006", "Host Six");
  seedAccount(sqlite, "guest-6a", "TTRGUEST007", "Guest A");
  const { now, validFrom } = seedFullHost(sqlite, "host-6");
  const initial = await createGuestInvitation(db, "host-6", "TTRGUEST007", now);
  await acceptGuestInvitation(db, "guest-6a", initial.invitationId, now+1);
  sqlite.prepare(
    "INSERT INTO guest_replacement_periods (id,principal_account_id,provider_period_id,replacements_used,period_started_at,period_ends_at,updated_at) VALUES ('period-6','host-6','period-host-1',0,?,NULL,?)",
  ).run(validFrom, now+2);
  for (let i=0;i<4;i++) {
    sqlite.prepare("UPDATE guest_replacement_periods SET replacements_used=?,updated_at=? WHERE id='period-6'")
      .run(i+1, now+3+i);
  }
  await assert.rejects(
    createGuestInvitation(db, "host-6", "TTRGUEST008", now+10),
    error => error instanceof GuestInvitationError && error.code === "REPLACEMENT_LIMIT_REACHED",
  );
  sqlite.close();
});

test("guest HTTP routes remain disabled unless explicitly enabled in staging", async () => {
  const request = new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/guest/invitations", {
    method: "GET",
  });
  const disabled = await handleGuestInvitationRoute(request, {
    APP_ENV: "staging", GUEST_INVITATION_ENDPOINT_ENABLED: "false",
  }, "request-test");
  assert.equal(disabled.status, 404);
  const wrongEnvironment = await handleGuestInvitationRoute(request, {
    APP_ENV: "production", GUEST_INVITATION_ENDPOINT_ENABLED: "true",
  }, "request-test");
  assert.equal(wrongEnvironment.status, 404);
});

test("guest HTTP routes reject unknown methods and query-string variants before authentication", async () => {
  const unknownMethod = new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/guest/invitations", {
    method: "PUT",
  });
  const unknown = await handleGuestInvitationRoute(unknownMethod, {
    APP_ENV: "staging", GUEST_INVITATION_ENDPOINT_ENABLED: "true",
    DEVICE_RATE_LIMIT_PEPPER: "p".repeat(32),
    DB: {},
  }, "request-test");
  assert.equal(unknown.status, 404);

  const query = new Request("https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/guest/invitations?unexpected=1", {
    method: "GET",
  });
  const queryResponse = await handleGuestInvitationRoute(query, {
    APP_ENV: "staging", GUEST_INVITATION_ENDPOINT_ENABLED: "true",
    DEVICE_RATE_LIMIT_PEPPER: "p".repeat(32),
    DB: {},
  }, "request-test");
  assert.equal(queryResponse.status, 404);
});
