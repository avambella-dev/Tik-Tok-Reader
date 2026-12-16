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

function invitation(db, id, hostId, guestTtrId, status = "ACCEPTED") {
  db.prepare(
    "INSERT INTO invitations (id,principal_account_id,invitee_ttr_id,token_hash,status,created_at,expires_at,responded_at) VALUES (?,?,? ,? ,?,1,86401,2)",
  ).run(id, hostId, guestTtrId, `hash-${id}`, status);
}

test("guest relationship records the accepted invitation that authorized it", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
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
  invitation(db, "pending", "host", "TTRGUEST0001", "PENDING");
  invitation(db, "wrong-target", "host", "TTROTHER0001");

  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-pending','host','guest','ACTIVE',2,'pending')",
  ).run(), /guest relationship invitation mismatch/);

  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-wrong','host','guest','ACTIVE',2,'wrong-target')",
  ).run(), /guest relationship invitation mismatch/);
  db.close();
});

test("one accepted invitation cannot authorize multiple guest relationships", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
  account(db, "guest-2", "TTRGUEST0002");
  invitation(db, "invite-1", "host", "TTRGUEST0001");
  invitation(db, "invite-2", "host", "TTRGUEST0002");

  db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-1','host','guest','ACTIVE',2,'invite-1')",
  ).run();

  assert.throws(() => db.prepare(
    "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) VALUES ('rel-2','host','guest-2','ACTIVE',2,'invite-1')",
  ).run(), /UNIQUE constraint failed/);
  db.close();
});

test("invitation provenance cannot be changed after relationship creation", () => {
  const db = databaseWithMigrations();
  account(db, "host", "TTRHOST0001");
  account(db, "guest", "TTRGUEST0001");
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
