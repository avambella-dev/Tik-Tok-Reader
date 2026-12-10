/**
 * Two-person administrative adjudication for ambiguous security deliveries.
 *
 * Resolutions are append-only evidence records. This service never modifies
 * the outbox or provider ledger and never triggers another delivery.
 */
export interface DeliveryReviewWorkflowStatement {
  bind(...values: unknown[]): DeliveryReviewWorkflowStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
export interface DeliveryReviewWorkflowDatabase {
  prepare(query: string): DeliveryReviewWorkflowStatement;
  batch<T = { success?: boolean; meta?: { changes?: number } }>(statements: DeliveryReviewWorkflowStatement[]): Promise<T[]>;
}
export type DeliveryReviewResolution = "CONFIRMED_SENT" | "CLOSED_UNDELIVERED";
export type DeliveryReviewReason =
  | "PROVIDER_MESSAGE_VERIFIED"
  | "NO_MESSAGE_FOUND_AFTER_REVIEW"
  | "MANUAL_REVIEW_COMPLETE";

export class DeliveryReviewWorkflowError extends Error {
  constructor(readonly code:
    | "ADMIN_REQUIRED"
    | "INVALID_REVIEW_INPUT"
    | "REVIEW_CASE_NOT_FOUND"
    | "REVIEW_CASE_NOT_ELIGIBLE"
    | "REVIEW_PROPOSAL_CONFLICT"
    | "REVIEW_PROPOSAL_EXPIRED"
    | "REVIEW_PROPOSAL_INTEGRITY_FAILED"
    | "SECOND_ADMIN_REQUIRED"
    | "REVIEW_DECISION_CONFLICT"
  ) {
    super(code);
    this.name = "DeliveryReviewWorkflowError";
  }
}
interface ProposalRow {
  id: string;
  outbox_id: string;
  resolution: DeliveryReviewResolution;
  provider_message_id: string | null;
  reason_code: DeliveryReviewReason;
  action_digest: string;
  requested_by_account_id: string;
  status: "PENDING" | "EXECUTED" | "REJECTED" | "EXPIRED";
  created_at: number;
  expires_at: number;
  decided_by_account_id: string | null;
  decided_at: number | null;
  executed_at: number | null;
}

const REASONS = new Set<DeliveryReviewReason>([
  "PROVIDER_MESSAGE_VERIFIED",
  "NO_MESSAGE_FOUND_AFTER_REVIEW",
  "MANUAL_REVIEW_COMPLETE",
]);
const SNOWFLAKE = /^\d{17,20}$/;
const PROPOSAL_TTL_SECONDS = 900;

function validIdentifier(value: unknown): value is string {
  return typeof value === "string" && value.length >= 1 && value.length <= 128;
}
function assertTime(value: number): void {
  if (!Number.isSafeInteger(value) || value <= 0) {
    throw new DeliveryReviewWorkflowError("INVALID_REVIEW_INPUT");
  }
}
async function actionDigest(input: {
  proposalId: string;
  outboxId: string;
  resolution: DeliveryReviewResolution;
  providerMessageId: string | null;
  reasonCode: DeliveryReviewReason;
  requestedByAccountId: string;
  createdAt: number;
  expiresAt: number;
}): Promise<string> {
  const canonical = JSON.stringify([
    1, input.proposalId, input.outboxId, input.resolution,
    input.providerMessageId, input.reasonCode, input.requestedByAccountId,
    input.createdAt, input.expiresAt,
  ]);
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(canonical));
  return Array.from(new Uint8Array(digest))
    .map(value => value.toString(16).padStart(2, "0")).join("");
}

export async function proposeSecurityDeliveryResolution(
  database: DeliveryReviewWorkflowDatabase,
  input: {
    outboxId: string;
    requestedByAccountId: string;
    resolution: DeliveryReviewResolution;
    providerMessageId?: string | null;
    reasonCode: DeliveryReviewReason;
    nowSeconds?: number;
  },
): Promise<{ proposalId: string; expiresAt: number }> {
  const now = input.nowSeconds ?? Math.floor(Date.now() / 1000);
  assertTime(now);
  const providerMessageId = input.providerMessageId ?? null;
  if (!validIdentifier(input.outboxId) || !validIdentifier(input.requestedByAccountId) ||
      !REASONS.has(input.reasonCode) ||
      (input.resolution !== "CONFIRMED_SENT" && input.resolution !== "CLOSED_UNDELIVERED") ||
      (input.resolution === "CONFIRMED_SENT" && !SNOWFLAKE.test(providerMessageId ?? "")) ||
      (input.resolution === "CLOSED_UNDELIVERED" && providerMessageId !== null) ||
      (input.resolution === "CONFIRMED_SENT" && input.reasonCode !== "PROVIDER_MESSAGE_VERIFIED") ||
      (input.resolution === "CLOSED_UNDELIVERED" && input.reasonCode === "PROVIDER_MESSAGE_VERIFIED")) {
    throw new DeliveryReviewWorkflowError("INVALID_REVIEW_INPUT");
  }

  const proposalId = crypto.randomUUID();
  if (now > Number.MAX_SAFE_INTEGER - PROPOSAL_TTL_SECONDS) {
    throw new DeliveryReviewWorkflowError("INVALID_REVIEW_INPUT");
  }
  const expiresAt = now + PROPOSAL_TTL_SECONDS;
  const digest = await actionDigest({
    proposalId, outboxId: input.outboxId, resolution: input.resolution,
    providerMessageId, reasonCode: input.reasonCode,
    requestedByAccountId: input.requestedByAccountId,
    createdAt: now, expiresAt,
  });

  let results: Array<{ success?: boolean; meta?: { changes?: number } }>;
  try {
    results = await database.batch([
    database.prepare(
      `UPDATE security_delivery_review_proposals
          SET status = 'EXPIRED'
        WHERE outbox_id = ? AND status = 'PENDING' AND expires_at <= ?`,
    ).bind(input.outboxId, now),
    database.prepare(
      `INSERT INTO security_delivery_review_proposals
        (id, outbox_id, resolution, provider_message_id, reason_code,
         action_digest, requested_by_account_id, status, created_at, expires_at)
       SELECT ?, o.id, ?, ?, ?, ?, ?, 'PENDING', ?, ?
         FROM security_event_outbox o
        WHERE o.id = ?
          AND (o.delivery_status = 'DEAD_LETTER' OR EXISTS (
            SELECT 1 FROM security_notification_delivery_attempts d
             WHERE d.outbox_id = o.id AND d.status = 'UNKNOWN'
          ))
          AND NOT EXISTS (
            SELECT 1 FROM security_delivery_review_resolutions x
             WHERE x.outbox_id = o.id
          )
          AND EXISTS (
            SELECT 1 FROM accounts a
            JOIN admin_role_assignments r ON r.account_id = a.id
             WHERE a.id = ? AND a.status = 'ACTIVE'
               AND r.role IN ('OWNER', 'SECURITY_ADMIN') AND r.revoked_at IS NULL
          )`,
    ).bind(
      proposalId, input.resolution, providerMessageId, input.reasonCode,
      digest, input.requestedByAccountId, now, expiresAt,
      input.outboxId, input.requestedByAccountId,
    ),
    ]);
  } catch (error) {
    if (error instanceof Error && /unique constraint/i.test(error.message)) {
      throw new DeliveryReviewWorkflowError("REVIEW_PROPOSAL_CONFLICT");
    }
    throw error;
  }
  if (results.some(result => result?.success === false)) {
    throw new Error("DELIVERY_REVIEW_PROPOSAL_WRITE_FAILED");
  }
  if (results[1]?.meta?.changes !== 1) {
    const admin = await database.prepare(
      `SELECT a.id FROM accounts a JOIN admin_role_assignments r ON r.account_id = a.id
        WHERE a.id = ? AND a.status = 'ACTIVE'
          AND r.role IN ('OWNER', 'SECURITY_ADMIN') AND r.revoked_at IS NULL LIMIT 1`,
    ).bind(input.requestedByAccountId).first<{ id: string }>();
    if (!admin) throw new DeliveryReviewWorkflowError("ADMIN_REQUIRED");
    const eligible = await database.prepare(
      `SELECT o.id FROM security_event_outbox o
        WHERE o.id = ? AND (o.delivery_status = 'DEAD_LETTER' OR EXISTS (
          SELECT 1 FROM security_notification_delivery_attempts d
           WHERE d.outbox_id = o.id AND d.status = 'UNKNOWN'
        )) AND NOT EXISTS (
          SELECT 1 FROM security_delivery_review_resolutions x WHERE x.outbox_id = o.id
        )`,
    ).bind(input.outboxId).first<{ id: string }>();
    if (!eligible) throw new DeliveryReviewWorkflowError("REVIEW_CASE_NOT_ELIGIBLE");
    throw new DeliveryReviewWorkflowError("REVIEW_PROPOSAL_CONFLICT");
  }
  return { proposalId, expiresAt };
}

export async function approveSecurityDeliveryResolution(
  database: DeliveryReviewWorkflowDatabase,
  input: {
    proposalId: string;
    approvedByAccountId: string;
    nowSeconds?: number;
  },
): Promise<{ resolutionId: string; outboxId: string; resolution: DeliveryReviewResolution }> {
  const now = input.nowSeconds ?? Math.floor(Date.now() / 1000);
  assertTime(now);
  if (!validIdentifier(input.proposalId) || !validIdentifier(input.approvedByAccountId)) {
    throw new DeliveryReviewWorkflowError("INVALID_REVIEW_INPUT");
  }
  const proposal = await database.prepare(
    "SELECT * FROM security_delivery_review_proposals WHERE id = ? LIMIT 1",
  ).bind(input.proposalId).first<ProposalRow>();
  if (!proposal) throw new DeliveryReviewWorkflowError("REVIEW_CASE_NOT_FOUND");
  if (proposal.status !== "PENDING") {
    throw new DeliveryReviewWorkflowError("REVIEW_DECISION_CONFLICT");
  }
  if (proposal.expires_at <= now) {
    const expired = await database.prepare(
      `UPDATE security_delivery_review_proposals SET status = 'EXPIRED'
        WHERE id = ? AND status = 'PENDING' AND expires_at <= ?`,
    ).bind(proposal.id, now).run();
    if (expired.success === false) throw new Error("DELIVERY_REVIEW_EXPIRY_WRITE_FAILED");
    throw new DeliveryReviewWorkflowError("REVIEW_PROPOSAL_EXPIRED");
  }
  if (proposal.requested_by_account_id === input.approvedByAccountId) {
    throw new DeliveryReviewWorkflowError("SECOND_ADMIN_REQUIRED");
  }
  const expectedDigest = await actionDigest({
    proposalId: proposal.id,
    outboxId: proposal.outbox_id,
    resolution: proposal.resolution,
    providerMessageId: proposal.provider_message_id,
    reasonCode: proposal.reason_code,
    requestedByAccountId: proposal.requested_by_account_id,
    createdAt: proposal.created_at,
    expiresAt: proposal.expires_at,
  });
  if (expectedDigest !== proposal.action_digest) {
    throw new DeliveryReviewWorkflowError("REVIEW_PROPOSAL_INTEGRITY_FAILED");
  }

  const resolutionId = crypto.randomUUID();
  const results = await database.batch([
    database.prepare(
      `UPDATE security_delivery_review_proposals
          SET status = 'EXECUTED', decided_by_account_id = ?,
              decided_at = ?, executed_at = ?
        WHERE id = ? AND status = 'PENDING' AND expires_at > ?
          AND requested_by_account_id <> ? AND action_digest = ?
          AND EXISTS (
            SELECT 1 FROM accounts a JOIN admin_role_assignments r ON r.account_id = a.id
             WHERE a.id = security_delivery_review_proposals.requested_by_account_id
               AND a.status = 'ACTIVE'
               AND r.role IN ('OWNER', 'SECURITY_ADMIN') AND r.revoked_at IS NULL
          )
          AND EXISTS (
            SELECT 1 FROM accounts a JOIN admin_role_assignments r ON r.account_id = a.id
             WHERE a.id = ? AND a.status = 'ACTIVE'
               AND r.role IN ('OWNER', 'SECURITY_ADMIN') AND r.revoked_at IS NULL
          )
          AND NOT EXISTS (
            SELECT 1 FROM security_delivery_review_resolutions x
             WHERE x.outbox_id = security_delivery_review_proposals.outbox_id
          )`,
    ).bind(
      input.approvedByAccountId, now, now, proposal.id, now,
      input.approvedByAccountId, expectedDigest, input.approvedByAccountId,
    ),
    database.prepare(
      `INSERT INTO security_delivery_review_resolutions
        (id, proposal_id, outbox_id, resolution, provider_message_id,
         reason_code, action_digest, requested_by_account_id,
         approved_by_account_id, requested_at, approved_at, recorded_at)
       SELECT ?, id, outbox_id, resolution, provider_message_id,
              reason_code, action_digest, requested_by_account_id,
              decided_by_account_id, created_at, decided_at, executed_at
         FROM security_delivery_review_proposals
        WHERE id = ? AND status = 'EXECUTED'
          AND decided_by_account_id = ? AND decided_at = ?
          AND action_digest = ?
          AND NOT EXISTS (
            SELECT 1 FROM security_delivery_review_resolutions x
             WHERE x.outbox_id = security_delivery_review_proposals.outbox_id
          )`,
    ).bind(resolutionId, proposal.id, input.approvedByAccountId, now, expectedDigest),
  ]);
  if (results.some(result => result?.success === false)) {
    throw new Error("DELIVERY_REVIEW_APPROVAL_WRITE_FAILED");
  }
  if (results[0]?.meta?.changes !== 1 || results[1]?.meta?.changes !== 1) {
    throw new DeliveryReviewWorkflowError("REVIEW_DECISION_CONFLICT");
  }
  return {
    resolutionId,
    outboxId: proposal.outbox_id,
    resolution: proposal.resolution,
  };
}
