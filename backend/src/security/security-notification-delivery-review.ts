/**
 * Read-only administrative view of unresolved security notification delivery.
 *
 * The caller must pass the account ID obtained from a verified server session.
 * This module never changes outbox or provider-ledger state and never resends.
 */
export interface SecurityDeliveryReviewStatement {
  bind(...values: unknown[]): SecurityDeliveryReviewStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
}

export interface SecurityDeliveryReviewDatabase {
  prepare(query: string): SecurityDeliveryReviewStatement;
}

export interface SecurityDeliveryReviewItem {
  outboxId: string;
  eventType: string;
  outboxStatus: "PENDING" | "PROCESSING" | "DEAD_LETTER";
  attempts: number;
  createdAt: number;
  outboxErrorCode: string | null;
  ledgerStatus: "UNKNOWN" | null;
  ledgerErrorCode: string | null;
  ledgerUpdatedAt: number | null;
}

export class SecurityDeliveryReviewAccessError extends Error {
  constructor() {
    super("SECURITY_DELIVERY_REVIEW_FORBIDDEN");
    this.name = "SecurityDeliveryReviewAccessError";
  }
}

/**
 * Lists only unresolved/terminal delivery metadata for OWNER and SECURITY_ADMIN.
 * actorAccountId must come from a verified auth session, never from request data.
 */
export async function listSecurityDeliveryReview(
  database: SecurityDeliveryReviewDatabase,
  actorAccountId: string,
  requestedLimit = 25,
): Promise<SecurityDeliveryReviewItem[]> {
  if (typeof actorAccountId !== "string" || actorAccountId.length < 1 ||
      actorAccountId.length > 128) {
    throw new SecurityDeliveryReviewAccessError();
  }
  const limit = Number.isSafeInteger(requestedLimit)
    ? Math.min(50, Math.max(1, requestedLimit))
    : 25;

  const authorized = await database.prepare(
    `SELECT a.id
       FROM accounts a
       JOIN admin_role_assignments r ON r.account_id = a.id
      WHERE a.id = ? AND a.status = 'ACTIVE'
        AND r.role IN ('OWNER', 'SECURITY_ADMIN')
        AND r.revoked_at IS NULL
      LIMIT 1`,
  ).bind(actorAccountId).first<{ id: string }>();
  if (!authorized) throw new SecurityDeliveryReviewAccessError();

  const result = await database.prepare(
    `SELECT o.id AS outbox_id, o.event_type, o.delivery_status,
            o.attempts, o.created_at, o.last_error_code,
            d.status AS ledger_status, d.error_code AS ledger_error_code,
            d.updated_at AS ledger_updated_at
       FROM security_event_outbox o
       LEFT JOIN security_notification_delivery_attempts d
         ON d.outbox_id = o.id
      WHERE o.delivery_status = 'DEAD_LETTER' OR d.status = 'UNKNOWN'
      ORDER BY o.created_at DESC, o.id ASC
      LIMIT ?`,
  ).bind(limit).all<{
    outbox_id: string;
    event_type: string;
    delivery_status: "PENDING" | "PROCESSING" | "DEAD_LETTER";
    attempts: number;
    created_at: number;
    last_error_code: string | null;
    ledger_status: string | null;
    ledger_error_code: string | null;
    ledger_updated_at: number | null;
  }>();

  return (result.results ?? []).map(row => ({
    outboxId: row.outbox_id,
    eventType: row.event_type,
    outboxStatus: row.delivery_status,
    attempts: row.attempts,
    createdAt: row.created_at,
    outboxErrorCode: row.last_error_code,
    ledgerStatus: row.ledger_status === "UNKNOWN" ? "UNKNOWN" as const : null,
    ledgerErrorCode: row.ledger_error_code,
    ledgerUpdatedAt: row.ledger_updated_at,
  }));
}
