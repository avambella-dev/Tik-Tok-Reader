/**
 * Durable, at-least-once security-event delivery.
 *
 * The outbox contains only opaque aggregate IDs and a digest, never recovery
 * codes, OAuth tokens, comments, email addresses, or provider credentials.
 * Provider adapters MUST honor idempotencyKey because a timeout after remote
 * acceptance is indistinguishable from a failed delivery.
 */
export interface SecurityOutboxStatement {
  bind(...values: unknown[]): SecurityOutboxStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}

export interface SecurityOutboxDatabase {
  prepare(query: string): SecurityOutboxStatement;
}

export interface SecurityOutboxEvent {
  id: string;
  eventType: string;
  aggregateId: string;
  payloadDigest: string;
  attempts: number;
}

export interface SecurityNotificationProvider {
  deliver(event: SecurityOutboxEvent, idempotencyKey: string): Promise<{
    providerReference?: string;
  }>;
}

export class SecurityNotificationDeliveryError extends Error {
  constructor(
    readonly code: "PROVIDER_UNAVAILABLE" | "PROVIDER_TIMEOUT" |
      "PROVIDER_RATE_LIMITED" | "PROVIDER_REJECTED" | "INVALID_PROVIDER_RESPONSE" | "DELIVERY_IN_PROGRESS" |
      "DELIVERY_OUTCOME_UNKNOWN",
    readonly retryable: boolean,
    readonly retryAfterSeconds?: number,
  ) {
    super(code);
    this.name = "SecurityNotificationDeliveryError";
  }
}

export interface ProcessSecurityOutboxInput {
  database: SecurityOutboxDatabase;
  provider: SecurityNotificationProvider;
  nowSeconds?: number;
  batchSize?: number;
  leaseSeconds?: number;
  maxAttempts?: number;
  random?: () => number;
}

export interface ProcessSecurityOutboxResult {
  claimed: number;
  delivered: number;
  retried: number;
  deadLettered: number;
}

interface ClaimedOutboxRow {
  id: string;
  event_type: string;
  aggregate_id: string;
  payload_digest: string;
  attempts: number;
}

const MAX_BATCH_SIZE = 25;
const MAX_ATTEMPTS = 8;
const MAX_LEASE_SECONDS = 300;
const MAX_PROVIDER_REFERENCE_LENGTH = 200;

function boundedInteger(value: number | undefined, fallback: number, min: number, max: number): number {
  return Number.isSafeInteger(value) ? Math.min(max, Math.max(min, value as number)) : fallback;
}

function retryDelaySeconds(attempt: number, random: () => number): number {
  const base = Math.min(21_600, 30 * (2 ** Math.max(0, attempt - 1)));
  const sample = random();
  const jitter = Number.isFinite(sample) ? Math.min(1, Math.max(0, sample)) : 0;
  return Math.min(21_600, Math.floor(base * (0.75 + jitter * 0.5)));
}

function safeProviderReference(value: unknown): string | null {
  if (value === undefined || value === null) return null;
  if (typeof value !== "string" || value.length < 1 ||
      value.length > MAX_PROVIDER_REFERENCE_LENGTH ||
      !/^[A-Za-z0-9._:-]+$/.test(value)) {
    throw new SecurityNotificationDeliveryError("INVALID_PROVIDER_RESPONSE", false);
  }
  return value;
}

function safeErrorCode(error: unknown): SecurityNotificationDeliveryError["code"] {
  if (error instanceof SecurityNotificationDeliveryError) return error.code;
  return "PROVIDER_UNAVAILABLE";
}

function isRetryable(error: unknown): boolean {
  return error instanceof SecurityNotificationDeliveryError ? error.retryable : true;
}

/**
 * Claims a bounded batch atomically, then delivers outside the D1 operation.
 * Delivery is at-least-once; the stable outbox ID is the provider idempotency
 * key. Expired PROCESSING leases can be reclaimed after worker crashes.
 */
export async function processSecurityEventOutbox(
  input: ProcessSecurityOutboxInput,
): Promise<ProcessSecurityOutboxResult> {
  const now = input.nowSeconds ?? Math.floor(Date.now() / 1000);
  if (!Number.isSafeInteger(now) || now <= 0) {
    throw new TypeError("INVALID_OUTBOX_TIME");
  }
  const batchSize = boundedInteger(input.batchSize, 10, 1, MAX_BATCH_SIZE);
  const leaseSeconds = boundedInteger(input.leaseSeconds, 90, 15, MAX_LEASE_SECONDS);
  const maxAttempts = boundedInteger(input.maxAttempts, MAX_ATTEMPTS, 1, 20);
  const random = input.random ?? Math.random;
  const lockToken = crypto.randomUUID();

  // Exhausted records are terminalized before selecting fresh work.
  await input.database.prepare(
    `UPDATE security_event_outbox
        SET delivery_status = 'DEAD_LETTER',
            lock_token = NULL,
            locked_until = NULL,
            last_error_code = COALESCE(last_error_code, 'MAX_ATTEMPTS_EXCEEDED')
      WHERE attempts >= ?
        AND next_attempt_at <= ?
        AND (delivery_status = 'PENDING'
          OR (delivery_status = 'PROCESSING' AND locked_until <= ?))`,
  ).bind(maxAttempts, now, now).run();

  const claim = await input.database.prepare(
    `UPDATE security_event_outbox
        SET delivery_status = 'PROCESSING',
            lock_token = ?,
            locked_until = ?,
            attempts = attempts + 1
      WHERE id IN (
        SELECT id FROM security_event_outbox
         WHERE attempts < ?
           AND next_attempt_at <= ?
           AND (delivery_status = 'PENDING'
             OR (delivery_status = 'PROCESSING' AND locked_until <= ?))
         ORDER BY created_at ASC, id ASC
         LIMIT ?
      )
        AND (delivery_status = 'PENDING'
          OR (delivery_status = 'PROCESSING' AND locked_until <= ?))`,
  ).bind(lockToken, now + leaseSeconds, maxAttempts, now, now, batchSize, now).run();

  if (claim.success === false) throw new Error("OUTBOX_CLAIM_FAILED");
  const selected = await input.database.prepare(
    `SELECT id, event_type, aggregate_id, payload_digest, attempts
       FROM security_event_outbox
      WHERE delivery_status = 'PROCESSING' AND lock_token = ?
      ORDER BY created_at ASC, id ASC`,
  ).bind(lockToken).all<ClaimedOutboxRow>();
  const rows = selected.results ?? [];
  const result: ProcessSecurityOutboxResult = {
    claimed: rows.length, delivered: 0, retried: 0, deadLettered: 0,
  };

  for (const row of rows) {
    const event: SecurityOutboxEvent = {
      id: row.id,
      eventType: row.event_type,
      aggregateId: row.aggregate_id,
      payloadDigest: row.payload_digest,
      attempts: row.attempts,
    };
    try {
      const response = await input.provider.deliver(event, row.id);
      const providerReference = safeProviderReference(response?.providerReference);
      const update = await input.database.prepare(
        `UPDATE security_event_outbox
            SET delivery_status = 'DELIVERED',
                delivered_at = ?,
                published_at = ?,
                provider_reference = ?,
                last_error_code = NULL,
                lock_token = NULL,
                locked_until = NULL
          WHERE id = ? AND delivery_status = 'PROCESSING' AND lock_token = ?`,
      ).bind(now, now, providerReference, row.id, lockToken).run();
      if (update.success === false || update.meta?.changes !== 1) {
        throw new Error("OUTBOX_DELIVERY_ACK_LOST");
      }
      result.delivered += 1;
    } catch (error) {
      const retryable = isRetryable(error);
      const deadLetter = !retryable || row.attempts >= maxAttempts;
      const providerDelay = error instanceof SecurityNotificationDeliveryError
        ? error.retryAfterSeconds : undefined;
      const boundedProviderDelay = Number.isSafeInteger(providerDelay)
        ? Math.min(21_600, Math.max(1, providerDelay as number)) : null;
      const nextAttempt = deadLetter ? now : now +
        (boundedProviderDelay ?? retryDelaySeconds(row.attempts, random));
      const errorCode = safeErrorCode(error);
      const update = await input.database.prepare(
        `UPDATE security_event_outbox
            SET delivery_status = ?,
                next_attempt_at = ?,
                last_error_code = ?,
                lock_token = NULL,
                locked_until = NULL
          WHERE id = ? AND delivery_status = 'PROCESSING' AND lock_token = ?`,
      ).bind(deadLetter ? "DEAD_LETTER" : "PENDING", nextAttempt,
        deadLetter && retryable ? "MAX_ATTEMPTS_EXCEEDED" : errorCode,
        row.id, lockToken).run();
      if (update.success === false || update.meta?.changes !== 1) {
        throw new Error("OUTBOX_FAILURE_ACK_LOST");
      }
      if (deadLetter) result.deadLettered += 1;
      else result.retried += 1;
    }
  }

  return result;
}
