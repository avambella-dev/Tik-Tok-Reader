const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  proposeSecurityDeliveryResolution,
  approveSecurityDeliveryResolution,
  DeliveryReviewWorkflowError,
} = require("../.test-build/security/security-delivery-review-workflow.js");

function createDatabase() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(migrations)
    .filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, name), "utf8"));
  }
  let batchQueue = Promise.resolve();
  const database = {
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() { return sqlite.prepare(sql).get(...values) ?? null; },
        async run() {
          const result = sqlite.prepare(sql).run(...values);
          return { success: true, meta: { changes: Number(result.changes) } };
        },
      };
    },
    batch(statements) {
      const runBatch = batchQueue.then(() => {
        sqlite.exec("BEGIN");
        try {
          const results = statements.map(statement => statement.runSync());
          sqlite.exec("COMMIT");
          return results;
        } catch (error) {
          sqlite.exec("ROLLBACK");
          throw error;
        }
      });
      batchQueue = runBatch.then(() => undefined, () => undefined);
      return runBatch;
    },
  };
  // D1 batches execute prepared statements; this adapter exposes the same
  // synchronous SQLite operation behind the promise-shaped test contract.
  const originalPrepare = database.prepare.bind(database);
  database.prepare = sql => {
    const statement = originalPrepare(sql);
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) ?? null; },
      async run() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
      runSync() {
        const result = sqlite.prepare(sql).run(...values);
        return { success: true, meta: { changes: Number(result.changes) } };
      },
    };
  };
  return { sqlite, database };
}

function seedAdmin(sqlite, id, role) {
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,created_at,updated_at) VALUES (?, ?, ?, 1, 1)",
  ).run(id, "TTR-"+id, id);
  sqlite.prepare(
    "INSERT INTO admin_role_assignments (id,account_id,role,assigned_at,reason_code) VALUES (?, ?, ?, 1, 'TEST')",
  ).run("role-"+id, id, role);
}

function seedReviewCase(sqlite, id, state = "DEAD_LETTER") {
  sqlite.prepare(
    "INSERT INTO security_event_outbox (id,event_type,aggregate_id,payload_digest,created_at,published_at,attempts) VALUES (?, 'ACCOUNT_RECOVERY_STARTED', 'opaque', 'digest', 10, NULL, 3)",
  ).run(id);
  if (state === "DEAD_LETTER") {
    sqlite.prepare(
      "UPDATE security_event_outbox SET delivery_status='DEAD_LETTER', last_error_code='DELIVERY_OUTCOME_UNKNOWN' WHERE id=?",
    ).run(id);
  } else {
    sqlite.prepare(
      "UPDATE security_event_outbox SET delivery_status='PROCESSING', lock_token=?, locked_until=500 WHERE id=?",
    ).run("lock-"+id, id);
    sqlite.prepare(
      "INSERT INTO security_notification_delivery_attempts (outbox_id,status,nonce,channel_id,created_at,updated_at,send_started_at,error_code) VALUES (?, 'UNKNOWN', ?, '234567890123456789', 10, 20, 10, 'DELIVERY_OUTCOME_UNKNOWN')",
    ).run(id, "nonce-"+id);
  }
}

test("two distinct active administrators must approve a resolution; outbox and ledger remain unchanged", async () => {
  const { sqlite, database } = createDatabase();
  seedAdmin(sqlite, "requester", "OWNER");
  seedAdmin(sqlite, "approver", "SECURITY_ADMIN");
  seedReviewCase(sqlite, "review-unknown", "UNKNOWN");

  const proposal = await proposeSecurityDeliveryResolution(database, {
    outboxId: "review-unknown",
    requestedByAccountId: "requester",
    resolution: "CONFIRMED_SENT",
    providerMessageId: "234567890123456789",
    reasonCode: "PROVIDER_MESSAGE_VERIFIED",
    nowSeconds: 100,
  });
  assert.equal(proposal.expiresAt, 1000);

  await assert.rejects(
    approveSecurityDeliveryResolution(database, {
      proposalId: proposal.proposalId,
      approvedByAccountId: "requester",
      nowSeconds: 110,
    }),
    error => error instanceof DeliveryReviewWorkflowError &&
      error.code === "SECOND_ADMIN_REQUIRED",
  );

  const result = await approveSecurityDeliveryResolution(database, {
    proposalId: proposal.proposalId,
    approvedByAccountId: "approver",
    nowSeconds: 120,
  });
  assert.equal(result.outboxId, "review-unknown");
  assert.equal(result.resolution, "CONFIRMED_SENT");

  const resolution = sqlite.prepare(
    "SELECT * FROM security_delivery_review_resolutions WHERE proposal_id=?",
  ).get(proposal.proposalId);
  assert.equal(resolution.requested_by_account_id, "requester");
  assert.equal(resolution.approved_by_account_id, "approver");
  assert.equal(resolution.provider_message_id, "234567890123456789");

  assert.equal(sqlite.prepare(
    "SELECT delivery_status FROM security_event_outbox WHERE id='review-unknown'",
  ).get().delivery_status, "PROCESSING");
  assert.equal(sqlite.prepare(
    "SELECT status FROM security_notification_delivery_attempts WHERE outbox_id='review-unknown'",
  ).get().status, "UNKNOWN");

  await assert.rejects(
    approveSecurityDeliveryResolution(database, {
      proposalId: proposal.proposalId,
      approvedByAccountId: "approver",
      nowSeconds: 130,
    }),
    error => error instanceof DeliveryReviewWorkflowError &&
      error.code === "REVIEW_DECISION_CONFLICT",
  );
});

test("only active OWNER and SECURITY_ADMIN may propose and invalid evidence is rejected", async () => {
  const { sqlite, database } = createDatabase();
  seedAdmin(sqlite, "support-user", "SUPPORT");
  seedAdmin(sqlite, "owner-user", "OWNER");
  seedReviewCase(sqlite, "review-dead");

  await assert.rejects(
    proposeSecurityDeliveryResolution(database, {
      outboxId: "review-dead",
      requestedByAccountId: "support-user",
      resolution: "CLOSED_UNDELIVERED",
      reasonCode: "NO_MESSAGE_FOUND_AFTER_REVIEW",
      nowSeconds: 100,
    }),
    error => error instanceof DeliveryReviewWorkflowError && error.code === "ADMIN_REQUIRED",
  );

  await assert.rejects(
    proposeSecurityDeliveryResolution(database, {
      outboxId: "review-dead",
      requestedByAccountId: "owner-user",
      resolution: "CONFIRMED_SENT",
      providerMessageId: "not-a-snowflake",
      reasonCode: "PROVIDER_MESSAGE_VERIFIED",
      nowSeconds: 100,
    }),
    error => error instanceof DeliveryReviewWorkflowError && error.code === "INVALID_REVIEW_INPUT",
  );

  await assert.rejects(
    proposeSecurityDeliveryResolution(database, {
      outboxId: "missing-case",
      requestedByAccountId: "owner-user",
      resolution: "CLOSED_UNDELIVERED",
      reasonCode: "NO_MESSAGE_FOUND_AFTER_REVIEW",
      nowSeconds: 100,
    }),
    error => error instanceof DeliveryReviewWorkflowError && error.code === "REVIEW_CASE_NOT_ELIGIBLE",
  );
});

test("only one pending proposal may exist for an outbox event", async () => {
  const { sqlite, database } = createDatabase();
  seedAdmin(sqlite, "owner-pending", "OWNER");
  seedReviewCase(sqlite, "review-pending");

  await proposeSecurityDeliveryResolution(database, {
    outboxId: "review-pending",
    requestedByAccountId: "owner-pending",
    resolution: "CLOSED_UNDELIVERED",
    reasonCode: "NO_MESSAGE_FOUND_AFTER_REVIEW",
    nowSeconds: 100,
  });
  await assert.rejects(
    proposeSecurityDeliveryResolution(database, {
      outboxId: "review-pending",
      requestedByAccountId: "owner-pending",
      resolution: "CLOSED_UNDELIVERED",
      reasonCode: "MANUAL_REVIEW_COMPLETE",
      nowSeconds: 101,
    }),
    error => error instanceof DeliveryReviewWorkflowError && error.code === "REVIEW_PROPOSAL_CONFLICT",
  );
});

test("expired proposals cannot be approved and become terminal", async () => {
  const { sqlite, database } = createDatabase();
  seedAdmin(sqlite, "owner-expire", "OWNER");
  seedAdmin(sqlite, "security-expire", "SECURITY_ADMIN");
  seedReviewCase(sqlite, "review-expire");

  const proposal = await proposeSecurityDeliveryResolution(database, {
    outboxId: "review-expire",
    requestedByAccountId: "owner-expire",
    resolution: "CLOSED_UNDELIVERED",
    reasonCode: "NO_MESSAGE_FOUND_AFTER_REVIEW",
    nowSeconds: 100,
  });
  await assert.rejects(
    approveSecurityDeliveryResolution(database, {
      proposalId: proposal.proposalId,
      approvedByAccountId: "security-expire",
      nowSeconds: 1000,
    }),
    error => error instanceof DeliveryReviewWorkflowError && error.code === "REVIEW_PROPOSAL_EXPIRED",
  );
  assert.equal(sqlite.prepare(
    "SELECT status FROM security_delivery_review_proposals WHERE id=?",
  ).get(proposal.proposalId).status, "EXPIRED");
  assert.equal(sqlite.prepare(
    "SELECT COUNT(*) AS count FROM security_delivery_review_resolutions",
  ).get().count, 0);
});

test("simultaneous independent approvals can create only one immutable resolution", async () => {
  const { sqlite, database } = createDatabase();
  seedAdmin(sqlite, "owner-race", "OWNER");
  seedAdmin(sqlite, "security-race-a", "SECURITY_ADMIN");
  seedAdmin(sqlite, "security-race-b", "SECURITY_ADMIN");
  seedReviewCase(sqlite, "review-race");

  const proposal = await proposeSecurityDeliveryResolution(database, {
    outboxId: "review-race",
    requestedByAccountId: "owner-race",
    resolution: "CLOSED_UNDELIVERED",
    reasonCode: "MANUAL_REVIEW_COMPLETE",
    nowSeconds: 100,
  });
  const decisions = await Promise.allSettled([
    approveSecurityDeliveryResolution(database, {
      proposalId: proposal.proposalId,
      approvedByAccountId: "security-race-a",
      nowSeconds: 110,
    }),
    approveSecurityDeliveryResolution(database, {
      proposalId: proposal.proposalId,
      approvedByAccountId: "security-race-b",
      nowSeconds: 110,
    }),
  ]);
  assert.equal(decisions.filter(item => item.status === "fulfilled").length, 1);
  assert.equal(decisions.filter(item => item.status === "rejected").length, 1);
  assert.equal(sqlite.prepare(
    "SELECT COUNT(*) AS count FROM security_delivery_review_resolutions WHERE outbox_id='review-race'",
  ).get().count, 1);
});
test("proposal evidence cannot be deleted before or after a decision", async () => {
  const { sqlite, database } = createDatabase();
  seedAdmin(sqlite, "owner-keep", "OWNER");
  seedAdmin(sqlite, "security-keep", "SECURITY_ADMIN");
  seedReviewCase(sqlite, "review-keep");

  const proposal = await proposeSecurityDeliveryResolution(database, {
    outboxId: "review-keep",
    requestedByAccountId: "owner-keep",
    resolution: "CLOSED_UNDELIVERED",
    reasonCode: "NO_MESSAGE_FOUND_AFTER_REVIEW",
    nowSeconds: 100,
  });
  assert.throws(
    () => sqlite.prepare("DELETE FROM security_delivery_review_proposals WHERE id=?").run(proposal.proposalId),
    /security_delivery_proposal_append_only/,
  );
  await approveSecurityDeliveryResolution(database, {
    proposalId: proposal.proposalId,
    approvedByAccountId: "security-keep",
    nowSeconds: 110,
  });
  assert.throws(
    () => sqlite.prepare("DELETE FROM security_delivery_review_proposals WHERE id=?").run(proposal.proposalId),
    /security_delivery_proposal_append_only/,
  );
});

