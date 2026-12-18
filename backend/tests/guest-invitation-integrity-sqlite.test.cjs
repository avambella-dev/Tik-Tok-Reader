const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");

function databaseWithMigrations() {
  const db = new DatabaseSync(":memory:");
  db.exec("PRAGMA foreign_keys = ON");
  const dir = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(dir).filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    db.exec(fs.readFileSync(path.join(dir, name), "utf8"));
  }
  return db;
}

function account(db, id, ttrId) {
  db.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,status,created_at,updated_at) VALUES (?,?,?,'ACTIVE',1,1)",
  ).run(id, ttrId, id);
}

function fullMembership(db, accountId, id = `membership-${accountId}`) {
  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,plan,status,valid_from,created_at,updated_at) VALUES (?,?,'DISCORD','FULL','ACTIVE',1,1,1)",
  ).run(id, accountId);
}

function invitation(db, id, hostId, guestTtrId, status = "ACCEPTED") {
  db.prepare(
    "INSERT INTO invitations (id,principal_account_id,invitee_ttr_id,token_hash,status,created_at,expires_at,responded_at) VALUES (?,?,?,?,'PENDING',1,86401,NULL)",
  ).run(id, hostId, guestTtrId, `hash-${id}`);
  if (status === "ACCEPTED") {
    db.prepare("UPDATE invitations SET status='ACCEPTED',responded_at=2 WHERE id=?").run(id);
  }
}

test("guest relationship records the accepted invitation that authorized it", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");

  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();

  assert.equal(
    db.prepare("SELECT invitation_id FROM guest_relationships WHERE id='rel-1'").get().invitation_id,
    "invite-1",
  );
  db.close();
});

test("guest relationship cannot be bound to a pending or mismatched invitation", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  account(db, "other-guest", "TTROTHER0001");
  account(db, "host-2", "TTRHOST0002");
  fullMembership(db, "host");
  fullMembership(db, "host-2");
  invitation(db, "pending", "host", "TTRGUEST0001", "PENDING");
  invitation(db, "wrong-target", "host-2", "TTROTHER0001");

  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-pending','host','guest','ACTIVE',2,'pending')",
  ).run(), /guest relationship invitation or host membership invalid/);

  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-wrong','host-2','guest','ACTIVE',2,'wrong-target')",
  ).run(), /guest relationship invitation or host membership invalid/);
  db.close();
});

test("one accepted invitation cannot authorize multiple guest relationships", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  account(db, "guest-2", "TTRGUEST0002");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  invitation(db, "invite-2", "host", "TTRGUEST0002");

  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();
  // Free the active-guest slot so this assertion specifically exercises the
  // independent one-invitation-to-one-relationship provenance constraint.
  db.prepare("UPDATE guest_relationships SET status='SUSPENDED' WHERE id='rel-1'").run();

  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-2','host','guest','ACTIVE',2,'invite-1')",
  ).run(), /(UNIQUE constraint failed|guest replacement counter must advance)/);
  db.close();
});

test("invitation provenance cannot be changed after relationship creation", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  invitation(db, "invite-2", "host", "TTRGUEST0001");

  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();

  assert.throws(() => db.prepare(
    "UPDATE guest_relationships SET invitation_id='invite-2' WHERE id='rel-1'",
  ).run(), /guest relationship invitation is immutable/);
  db.close();
});

test("deleting an invitation detaches provenance only through the declared foreign-key action", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");

  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();

  assert.throws(() => db.prepare(
    "UPDATE guest_relationships SET invitation_id=NULL WHERE id='rel-1'",
  ).run(), /guest relationship invitation is immutable/);

  db.prepare("DELETE FROM invitations WHERE id='invite-1'").run();
  assert.equal(
    db.prepare("SELECT invitation_id FROM guest_relationships WHERE id='rel-1'").get().invitation_id,
    null,
  );
  db.close();
});


test("new invitations require a verified active FULL host and a maximum 24-hour lifetime", () => {
  const db = databaseWithMigrations();
  account(db, "free-host", "TTRFREE0001");
  account(db, "guest", "TTRGUEST0001");
  assert.throws(() => invitation(db, "free-invite", "free-host", "TTRGUEST0001", "PENDING"),
    /guest invitation requires active FULL host/);

  account(db, "full-host", "TTRFULL0001");
  fullMembership(db, "full-host");
  assert.throws(() => db.prepare(
    "INSERT INTO invitations (id,principal_account_id,invitee_ttr_id,token_hash,status,created_at,expires_at) VALUES ('long','full-host','TTRGUEST0001','hash-long','PENDING',1,86402)",
  ).run(), /guest invitation expiry outside policy/);
  db.close();
});

test("acceptance rejects expired invitations and hosts who lost FULL before acceptance", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  account(db, "host-2", "TTRHOST0002");
  fullMembership(db, "host");
  fullMembership(db, "host-2");
  invitation(db, "expired", "host", "TTRGUEST0001", "PENDING");
  assert.throws(() => db.prepare(
    "UPDATE invitations SET status='ACCEPTED',responded_at=86402 WHERE id='expired'",
  ).run(), /guest invitation is expired/);

  invitation(db, "lost-role", "host-2", "TTRGUEST0001", "PENDING");
  db.prepare("UPDATE memberships SET status='REVOKED' WHERE account_id='host-2'").run();
  assert.throws(() => db.prepare(
    "UPDATE invitations SET status='ACCEPTED',responded_at=3 WHERE id='lost-role'",
  ).run(), /guest invitation host is not FULL/);
  db.close();
});

test("new guest relationships cannot bypass invitation provenance or active FULL host checks", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at) VALUES ('unbound','host','guest','ACTIVE',3)",
  ).run(), /requires invitation provenance/);

  db.prepare("UPDATE memberships SET status='REVOKED' WHERE account_id='host'").run();
  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('invalid','host','guest','ACTIVE',3,'invite-1')",
  ).run(), /invitation or host membership invalid/);
  db.close();
});

test("active GUEST membership cannot be issued without an active FULL host relationship", () => {
  const db = databaseWithMigrations();
  account(db, "guest", "TTRGUEST0001");
  assert.throws(() => db.prepare(
    "INSERT INTO memberships (id,account_id,provider,plan,status,valid_from,created_at,updated_at) VALUES ('guest-membership','guest','DISCORD','GUEST','ACTIVE',1,1,1)",
  ).run(), /requires active FULL host relationship/);
  db.close();
});


test("accepted invitation can authorize exactly one active guest membership", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");

  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();
  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,plan,status,valid_from,created_at,updated_at) VALUES ('guest-membership','guest','OWNER_GRANT','GUEST','ACTIVE',2,2,2)",
  ).run();

  assert.equal(
    db.prepare("SELECT COUNT(*) AS count FROM memberships WHERE account_id='guest' AND plan='GUEST' AND status='ACTIVE'").get().count,
    1,
  );
  db.close();
});


test("suspended guest relationship cannot be reactivated after host loses FULL", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();

  db.prepare("UPDATE guest_relationships SET status='SUSPENDED' WHERE id='rel-1'").run();
  db.prepare("UPDATE memberships SET status='REVOKED' WHERE account_id='host'").run();

  assert.throws(() => db.prepare(
    "UPDATE guest_relationships SET status='ACTIVE',activated_at=3 WHERE id='rel-1'",
  ).run(), /reactivation requires accepted invitation and active FULL host/);
  assert.equal(
    db.prepare("SELECT status FROM guest_relationships WHERE id='rel-1'").get().status,
    "SUSPENDED",
  );
  db.close();
});

test("revoked guest relationship cannot be reactivated after host regains FULL", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();

  db.prepare("UPDATE guest_relationships SET status='REVOKED',revoked_at=3 WHERE id='rel-1'").run();
  db.prepare("UPDATE memberships SET status='REVOKED' WHERE account_id='host'").run();
  db.prepare("UPDATE memberships SET status='ACTIVE' WHERE account_id='host'").run();

  assert.throws(() => db.prepare(
    "UPDATE guest_relationships SET status='ACTIVE',activated_at=4 WHERE id='rel-1'",
  ).run(), /revoked guest relationship is terminal/);
  assert.equal(
    db.prepare("SELECT status FROM guest_relationships WHERE id='rel-1'").get().status,
    "REVOKED",
  );
  db.close();
});

test("pending invitation identity cannot be redirected or its expiry extended", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  account(db, "other-guest", "TTROTHER0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001", "PENDING");

  assert.throws(() => db.prepare(
    "UPDATE invitations SET invitee_ttr_id='TTROTHER0001' WHERE id='invite-1'",
  ).run(), /guest invitation identity is immutable/);
  assert.throws(() => db.prepare(
    "UPDATE invitations SET token_hash='replacement-token' WHERE id='invite-1'",
  ).run(), /guest invitation identity is immutable/);
  assert.throws(() => db.prepare(
    "UPDATE invitations SET expires_at=172801 WHERE id='invite-1'",
  ).run(), /guest invitation identity is immutable/);
  db.close();
});

test("pending TTR-ID invitation may bind only its matching active account on acceptance", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  account(db, "other-guest", "TTROTHER0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001", "PENDING");

  assert.throws(() => db.prepare(
    "UPDATE invitations SET invitee_account_id='other-guest',status='ACCEPTED',responded_at=2 WHERE id='invite-1'",
  ).run(), /guest invitation identity is immutable/);
  db.prepare(
    "UPDATE invitations SET invitee_account_id='guest',status='ACCEPTED',responded_at=2 WHERE id='invite-1'",
  ).run();
  assert.equal(
    db.prepare("SELECT invitee_account_id,status FROM invitations WHERE id='invite-1'").get().invitee_account_id,
    "guest",
  );
  db.close();
});

test("terminal invitation states and response timestamps cannot be rewritten", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001", "PENDING");

  db.prepare(
    "UPDATE invitations SET status='REJECTED',responded_at=2 WHERE id='invite-1'",
  ).run();
  assert.throws(() => db.prepare(
    "UPDATE invitations SET status='PENDING',responded_at=NULL WHERE id='invite-1'",
  ).run(), /guest invitation (terminal status|response time) is immutable/);
  assert.throws(() => db.prepare(
    "UPDATE invitations SET responded_at=3 WHERE id='invite-1'",
  ).run(), /guest invitation response time is immutable/);
  db.close();
});


test("an account cannot hold duplicate active GUEST memberships", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();

  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,plan,status,valid_from,created_at,updated_at) VALUES ('guest-membership-1','guest','OWNER_GRANT','GUEST','ACTIVE',2,2,2)",
  ).run();
  assert.throws(() => db.prepare(
    "INSERT INTO memberships (id,account_id,provider,plan,status,valid_from,created_at,updated_at) VALUES ('guest-membership-2','guest','OWNER_GRANT','GUEST','ACTIVE',2,2,2)",
  ).run(), /UNIQUE constraint failed: memberships.account_id/);

  assert.equal(
    db.prepare("SELECT COUNT(*) AS count FROM memberships WHERE account_id='guest' AND plan='GUEST' AND status='ACTIVE'").get().count,
    1,
  );
  db.close();
});


test("revoking a guest relationship also revokes its active guest membership", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();
  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,plan,status,valid_from,created_at,updated_at) VALUES ('guest-membership','guest','OWNER_GRANT','GUEST','ACTIVE',2,2,2)",
  ).run();

  db.prepare("UPDATE guest_relationships SET status='REVOKED',revoked_at=3 WHERE id='rel-1'").run();
  assert.equal(
    db.prepare("SELECT status FROM memberships WHERE id='guest-membership'").get().status,
    "REVOKED",
  );
  db.close();
});

test("suspending a guest relationship also suspends its active guest membership", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  fullMembership(db, "host");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();
  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,plan,status,valid_from,created_at,updated_at) VALUES ('guest-membership','guest','OWNER_GRANT','GUEST','ACTIVE',2,2,2)",
  ).run();

  db.prepare("UPDATE guest_relationships SET status='SUSPENDED',suspended_at=3 WHERE id='rel-1'").run();
  const suspendedMembership = db.prepare(
    "SELECT status,updated_at FROM memberships WHERE id='guest-membership'",
  ).get();
  assert.equal(suspendedMembership.status, "SUSPENDED");
  assert.ok(suspendedMembership.updated_at > 3,
    "derived membership timestamp must use the actual termination time, not historical activation time");
  db.close();
});


test("guest replacement counter is bound to the exact active FULL provider period", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  const now = Math.floor(Date.now() / 1000);
  const startedAt = now - 10;
  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,provider_period_id,status,valid_from,valid_until,last_verified_at,created_at,updated_at) VALUES ('full-period','host','DISCORD','12345678901234567','FULL','DISCORD_ROLE_GRANT:full-period:period-1','ACTIVE',?,NULL,?,?,?)",
  ).run(startedAt, now, now, now);

  db.prepare(
    "INSERT INTO guest_replacement_periods (id,principal_account_id,provider_period_id,replacements_used,period_started_at,period_ends_at,updated_at) VALUES ('counter-1','host','DISCORD_ROLE_GRANT:full-period:period-1',0,?,NULL,?)",
  ).run(startedAt, now);

  db.prepare(
    "UPDATE guest_replacement_periods SET replacements_used=1,updated_at=? WHERE id='counter-1'",
  ).run(now + 1);
  assert.equal(
    db.prepare("SELECT replacements_used FROM guest_replacement_periods WHERE id='counter-1'").get().replacements_used,
    1,
  );
  assert.throws(() => db.prepare(
    "UPDATE guest_replacement_periods SET replacements_used=3,updated_at=? WHERE id='counter-1'",
  ).run(now + 2), /guest replacement counter transition invalid/);
  assert.throws(() => db.prepare(
    "UPDATE guest_replacement_periods SET replacements_used=0,updated_at=? WHERE id='counter-1'",
  ).run(now + 2), /guest replacement counter transition invalid/);
  db.close();
});

test("guest replacement counter cannot be created for an unrelated or inactive FULL period", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  const now = Math.floor(Date.now() / 1000);
  const startedAt = now - 10;
  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,provider_period_id,status,valid_from,valid_until,last_verified_at,created_at,updated_at) VALUES ('full-period','host','DISCORD','12345678901234567','FULL','DISCORD_ROLE_GRANT:full-period:period-1','ACTIVE',?,NULL,?,?,?)",
  ).run(startedAt, now, now, now);

  assert.throws(() => db.prepare(
    "INSERT INTO guest_replacement_periods (id,principal_account_id,provider_period_id,replacements_used,period_started_at,period_ends_at,updated_at) VALUES ('bad-counter','host','another-period',0,?,NULL,?)",
  ).run(startedAt, now), /guest replacement period is not bound to active FULL grant/);

  db.prepare("UPDATE memberships SET status='REVOKED' WHERE id='full-period'").run();
  assert.throws(() => db.prepare(
    "INSERT INTO guest_replacement_periods (id,principal_account_id,provider_period_id,replacements_used,period_started_at,period_ends_at,updated_at) VALUES ('inactive-counter','host','DISCORD_ROLE_GRANT:full-period:period-1',0,?,NULL,?)",
  ).run(startedAt, now), /guest replacement period is not bound to active FULL grant/);
  db.close();
});


test("active guest replacement counter cannot be deleted and reset", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  const now = Math.floor(Date.now() / 1000);
  const startedAt = now - 10;
  db.prepare(
    "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,provider_period_id,status,valid_from,valid_until,last_verified_at,created_at,updated_at) VALUES ('full-period','host','DISCORD','12345678901234567','FULL','DISCORD_ROLE_GRANT:full-period:period-1','ACTIVE',?,NULL,?,?,?)",
  ).run(startedAt, now, now, now);
  db.prepare(
    "INSERT INTO guest_replacement_periods (id,principal_account_id,provider_period_id,replacements_used,period_started_at,period_ends_at,updated_at) VALUES ('counter-1','host','DISCORD_ROLE_GRANT:full-period:period-1',0,?,NULL,?)",
  ).run(startedAt, now);

  assert.throws(() => db.prepare(
    "DELETE FROM guest_replacement_periods WHERE id='counter-1'",
  ).run(), /active guest replacement period is immutable/);
  assert.equal(
    db.prepare("SELECT COUNT(*) AS count FROM guest_replacement_periods WHERE id='counter-1'").get().count,
    1,
  );
  db.close();
});
