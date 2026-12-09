/**
 * Account-recovery lifecycle transitions.
 *
 * This service is internal-only. Callers must supply an account identity that
 * has already been verified by Discord reauthentication or a consumed recovery
 * code. No public route is enabled by this module.
 */
export interface RecoveryLifecycleStatement {
  bind(...values: unknown[]): RecoveryLifecycleStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
}

export interface RecoveryLifecycleDatabase {
  prepare(query: string): RecoveryLifecycleStatement;
  batch(
    statements: RecoveryLifecycleStatement[],
  ): Promise<{ success?: boolean; meta?: { changes?: number } }[]>;
}

export type RecoveryRiskLevel = "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";
export type RecoveryVerificationMethod = "DISCORD_REAUTH" | "RECOVERY_CODE";

export interface RecoveryCodeConsumptionProof {
  codeHash: string;
  keyVersion: number;
}
export interface StartRecoveryInput {
  accountId: string;
  oldDeviceId: string;
  verificationMethod: RecoveryVerificationMethod;
  riskLevel: RecoveryRiskLevel;
  reasonCode: string;
  recoveryCodeProof?: RecoveryCodeConsumptionProof;
}

export interface StartedRecovery {
  recoveryId: string;
  status: "PENDING_WAIT" | "MANUAL_REVIEW" | "FROZEN";
  requestedAt: number;
  waitUntil: number | null;
}

export class RecoveryLifecycleError extends Error {
  constructor(readonly code:
    | "INVALID_INPUT"
    | "RECOVERY_NOT_AVAILABLE"
    | "RECOVERY_ALREADY_ACTIVE"
    | "RECOVERY_START_FAILED") {
    super(code);
    this.name = "RecoveryLifecycleError";
  }
}

const ACTIVE_RECOVERY_STATES = [
  "REQUESTED", "IDENTITY_VERIFICATION", "PENDING_WAIT",
  "MANUAL_REVIEW", "APPROVED", "FROZEN",
] as const;
const DAY_SECONDS = 86_400;

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const buffer = new ArrayBuffer(bytes.byteLength);
  new Uint8Array(buffer).set(bytes);
  return buffer;
}

async function digestPayload(value: string): Promise<string> {
  const bytes = new TextEncoder().encode(value);
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", toArrayBuffer(bytes)));
  return base64Url(digest);
}

function validateInput(input: StartRecoveryInput, nowSeconds: number): void {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0 ||
      typeof input.accountId !== "string" || input.accountId.length < 1 || input.accountId.length > 128 ||
      typeof input.oldDeviceId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(input.oldDeviceId) ||
      !["DISCORD_REAUTH", "RECOVERY_CODE"].includes(input.verificationMethod) ||
      !["LOW", "MEDIUM", "HIGH", "CRITICAL"].includes(input.riskLevel) ||
      typeof input.reasonCode !== "string" || !/^[A-Z][A-Z0-9_]{2,63}$/.test(input.reasonCode) ||
      (input.recoveryCodeProof !== undefined &&
       (input.verificationMethod !== "RECOVERY_CODE" ||
        !/^[A-Za-z0-9_-]{43}$/.test(input.recoveryCodeProof.codeHash) ||
        !Number.isSafeInteger(input.recoveryCodeProof.keyVersion) ||
        input.recoveryCodeProof.keyVersion < 1))) {
    throw new RecoveryLifecycleError("INVALID_INPUT");
  }
}

function targetStatus(risk: RecoveryRiskLevel): StartedRecovery["status"] {
  if (risk === "HIGH") return "MANUAL_REVIEW";
  if (risk === "CRITICAL") return "FROZEN";
  return "PENDING_WAIT";
}

/**
 * Starts recovery only for an active account and one of its active devices.
 * The old device, keys, sessions and leases are restricted/revoked atomically.
 * Low/medium risk enters the mandatory 24-hour wait; high risk goes to manual
 * review and critical risk is frozen. Notifications are queued, not delivered.
 */
export async function startAccountRecovery(
  database: RecoveryLifecycleDatabase,
  input: StartRecoveryInput,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<StartedRecovery> {
  validateInput(input, nowSeconds);
  const recoveryId = crypto.randomUUID();
  const status = targetStatus(input.riskLevel);
  // Every path retains the 24-hour floor; review/freeze may extend it, never skip it.
  const waitUntil = nowSeconds + DAY_SECONDS;
  const notificationId = crypto.randomUUID();
  const outboxId = crypto.randomUUID();
  const auditId = crypto.randomUUID();
  const payloadDigest = await digestPayload(JSON.stringify({
    event: "ACCOUNT_RECOVERY_STARTED",
    recoveryId,
    accountId: input.accountId,
    status,
    requestedAt: nowSeconds,
  }));

  const statements = [
    ...(input.recoveryCodeProof ? [database.prepare(
      `UPDATE recovery_codes SET used_at = ?
        WHERE account_id = ? AND code_hash = ? AND verifier_key_version = ?
          AND used_at IS NULL AND invalidated_at IS NULL
          AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE')
          AND EXISTS (SELECT 1 FROM devices WHERE id = ? AND account_id = ? AND status = 'ACTIVE')
          AND NOT EXISTS (SELECT 1 FROM account_recoveries WHERE account_id = ?
            AND status IN ('REQUESTED','IDENTITY_VERIFICATION','PENDING_WAIT','MANUAL_REVIEW','APPROVED','FROZEN'))
       RETURNING account_id`,
    ).bind(nowSeconds, input.accountId, input.recoveryCodeProof.codeHash,
      input.recoveryCodeProof.keyVersion, input.accountId, input.oldDeviceId,
      input.accountId, input.accountId)] : []),
    database.prepare(
      `INSERT INTO account_recoveries
        (recovery_id, account_id, requested_at, status, reason_code,
         old_device_id, new_device_id, verification_method, wait_until,
         risk_level, reviewed_by_account_id, completed_at, cancelled_at)
       SELECT ?, a.id, ?, 'REQUESTED', ?, d.id, NULL, ?, NULL, ?, NULL, NULL, NULL
         FROM accounts a
         JOIN devices d ON d.account_id = a.id
        WHERE a.id = ? AND a.status = 'ACTIVE'
          AND d.id = ? AND d.status = 'ACTIVE'
          AND (? IS NULL OR EXISTS (
            SELECT 1 FROM recovery_codes rc
             WHERE rc.account_id = a.id AND rc.code_hash = ?
               AND rc.verifier_key_version = ? AND rc.used_at = ?
          ))
          AND NOT EXISTS (
            SELECT 1 FROM account_recoveries r
             WHERE r.account_id = a.id AND r.status IN (
               'REQUESTED', 'IDENTITY_VERIFICATION', 'PENDING_WAIT',
               'MANUAL_REVIEW', 'APPROVED', 'FROZEN'
             )
          )`,
    ).bind(
      recoveryId, nowSeconds, input.reasonCode, input.verificationMethod,
      input.riskLevel, input.accountId, input.oldDeviceId,
      input.recoveryCodeProof?.codeHash ?? null,
      input.recoveryCodeProof?.codeHash ?? null,
      input.recoveryCodeProof?.keyVersion ?? null,
      nowSeconds,
    ),
    database.prepare(
      `UPDATE account_recoveries
          SET status = ?, wait_until = ?
        WHERE recovery_id = ? AND account_id = ? AND status = 'REQUESTED'`,
    ).bind(status, waitUntil, recoveryId, input.accountId),
    database.prepare(
      `UPDATE devices SET status = 'PENDING_RECOVERY'
        WHERE id = ? AND account_id = ? AND status = 'ACTIVE'
          AND EXISTS (
            SELECT 1 FROM account_recoveries
             WHERE recovery_id = ? AND account_id = ? AND status = ?
          )`,
    ).bind(input.oldDeviceId, input.accountId, recoveryId, input.accountId, status),
    database.prepare(
      `UPDATE device_key_history SET status = 'REVOKED', revoked_at = ?
        WHERE device_id = ? AND status = 'ACTIVE'
          AND EXISTS (SELECT 1 FROM account_recoveries WHERE recovery_id = ? AND status = ?)`,
    ).bind(nowSeconds, input.oldDeviceId, recoveryId, status),
    database.prepare(
      `UPDATE auth_sessions SET revoked_at = ?, revocation_reason = 'ACCOUNT_RECOVERY'
        WHERE account_id = ? AND device_id = ? AND revoked_at IS NULL
          AND EXISTS (SELECT 1 FROM account_recoveries WHERE recovery_id = ? AND status = ?)`,
    ).bind(nowSeconds, input.accountId, input.oldDeviceId, recoveryId, status),
    database.prepare(
      `UPDATE session_families SET revoked_at = ?, revocation_reason = 'ACCOUNT_RECOVERY'
        WHERE account_id = ? AND device_id = ? AND revoked_at IS NULL
          AND EXISTS (SELECT 1 FROM account_recoveries WHERE recovery_id = ? AND status = ?)`,
    ).bind(nowSeconds, input.accountId, input.oldDeviceId, recoveryId, status),
    database.prepare(
      `UPDATE lease_issuance_records SET revoked_at = ?
        WHERE account_id = ? AND device_id = ? AND revoked_at IS NULL
          AND EXISTS (SELECT 1 FROM account_recoveries WHERE recovery_id = ? AND status = ?)`,
    ).bind(nowSeconds, input.accountId, input.oldDeviceId, recoveryId, status),
    database.prepare(
      `INSERT INTO recovery_notifications
        (id, recovery_id, channel, notification_type, status, created_at, sent_at, provider_reference)
       SELECT ?, recovery_id, 'SECURITY_INBOX', 'ACCOUNT_RECOVERY_STARTED',
              'PENDING', ?, NULL, NULL
         FROM account_recoveries WHERE recovery_id = ? AND status = ?`,
    ).bind(notificationId, nowSeconds, recoveryId, status),
    database.prepare(
      `INSERT INTO security_event_outbox
        (id, event_type, aggregate_id, payload_digest, created_at, published_at, attempts)
       SELECT ?, 'ACCOUNT_RECOVERY_STARTED', recovery_id, ?, ?, NULL, 0
         FROM account_recoveries WHERE recovery_id = ? AND status = ?`,
    ).bind(outboxId, payloadDigest, nowSeconds, recoveryId, status),
    database.prepare(
      `INSERT INTO audit_events
        (id, actor_type, actor_id, target_account_id, action, result,
         reason_code, correlation_id, created_at, metadata_json)
       SELECT ?, 'SYSTEM', NULL, account_id, 'ACCOUNT_RECOVERY_STARTED', 'SUCCESS',
              ?, recovery_id, ?, ?
         FROM account_recoveries WHERE recovery_id = ? AND status = ?`,
    ).bind(
      auditId, input.reasonCode, nowSeconds,
      JSON.stringify({
        oldDeviceId: input.oldDeviceId,
        verificationMethod: input.verificationMethod,
        riskLevel: input.riskLevel,
        status,
        waitUntil,
      }),
      recoveryId, status,
    ),
  ];

  let results: { success?: boolean; meta?: { changes?: number } }[];
  try {
    results = await database.batch(statements);
  } catch {
    const active = await database.prepare(
      `SELECT recovery_id FROM account_recoveries
        WHERE account_id = ? AND status IN (${ACTIVE_RECOVERY_STATES.map(() => "?").join(",")})
        LIMIT 1`,
    ).bind(input.accountId, ...ACTIVE_RECOVERY_STATES).first<{ recovery_id: string }>();
    if (active) throw new RecoveryLifecycleError("RECOVERY_ALREADY_ACTIVE");
    throw new RecoveryLifecycleError("RECOVERY_START_FAILED");
  }

  const requiredChanges = input.recoveryCodeProof
    ? [0, 1, 2, 3, 8, 9, 10]
    : [0, 1, 2, 7, 8, 9];
  if (!Array.isArray(results) || results.length !== statements.length ||
      results.some(result => result?.success === false) ||
      requiredChanges.some(index => results[index]?.meta?.changes !== 1)) {
    const active = await database.prepare(
      `SELECT recovery_id FROM account_recoveries
        WHERE account_id = ? AND status IN (${ACTIVE_RECOVERY_STATES.map(() => "?").join(",")})
        LIMIT 1`,
    ).bind(input.accountId, ...ACTIVE_RECOVERY_STATES).first<{ recovery_id: string }>();
    if (active) throw new RecoveryLifecycleError("RECOVERY_ALREADY_ACTIVE");
    throw new RecoveryLifecycleError("RECOVERY_NOT_AVAILABLE");
  }

  return { recoveryId, status, requestedAt: nowSeconds, waitUntil };
}


/**
 * Cancels an active recovery after the caller has reauthenticated the account
 * owner. The reported-lost device stays restricted: cancellation never
 * reactivates its revoked key, sessions, or leases.
 */
export async function cancelAccountRecovery(
  database: RecoveryLifecycleDatabase,
  recoveryId: string,
  verifiedAccountId: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0 ||
      typeof recoveryId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(recoveryId) ||
      typeof verifiedAccountId !== "string" || verifiedAccountId.length < 1 ||
      verifiedAccountId.length > 128) {
    throw new RecoveryLifecycleError("INVALID_INPUT");
  }

  const auditId = crypto.randomUUID();
  const notificationId = crypto.randomUUID();
  const outboxId = crypto.randomUUID();
  const payloadDigest = await digestPayload(JSON.stringify({
    event: "ACCOUNT_RECOVERY_CANCELLED",
    recoveryId,
    accountId: verifiedAccountId,
    cancelledAt: nowSeconds,
  }));
  const activeStates = ACTIVE_RECOVERY_STATES.map(() => "?").join(",");
  const statements = [
    database.prepare(
      `UPDATE account_recoveries
          SET status = 'CANCELLED', cancelled_at = ?, reason_code = 'USER_CANCELLED_RECOVERY'
        WHERE recovery_id = ? AND account_id = ?
          AND status IN (${activeStates})
          AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE')`,
    ).bind(nowSeconds, recoveryId, verifiedAccountId, ...ACTIVE_RECOVERY_STATES, verifiedAccountId),
    database.prepare(
      `INSERT INTO audit_events
        (id, actor_type, actor_id, target_account_id, action, result,
         reason_code, correlation_id, created_at, metadata_json)
       SELECT ?, 'USER', ?, account_id, 'ACCOUNT_RECOVERY_CANCELLED', 'SUCCESS',
              'USER_CANCELLED_RECOVERY', recovery_id, ?, '{}'
         FROM account_recoveries r
        WHERE r.recovery_id = ? AND r.account_id = ? AND r.status = 'CANCELLED'
          AND r.cancelled_at = ?
          AND NOT EXISTS (SELECT 1 FROM audit_events e
            WHERE e.correlation_id = r.recovery_id AND e.action = 'ACCOUNT_RECOVERY_CANCELLED')`,
    ).bind(auditId, verifiedAccountId, nowSeconds, recoveryId, verifiedAccountId, nowSeconds),
    database.prepare(
      `INSERT INTO security_event_outbox
        (id, event_type, aggregate_id, payload_digest, created_at, published_at, attempts)
       SELECT ?, 'ACCOUNT_RECOVERY_CANCELLED', recovery_id, ?, ?, NULL, 0
         FROM account_recoveries r
        WHERE r.recovery_id = ? AND r.account_id = ? AND r.status = 'CANCELLED'
          AND r.cancelled_at = ?
          AND NOT EXISTS (SELECT 1 FROM security_event_outbox o
            WHERE o.aggregate_id = r.recovery_id AND o.event_type = 'ACCOUNT_RECOVERY_CANCELLED')`,
    ).bind(outboxId, payloadDigest, nowSeconds, recoveryId, verifiedAccountId, nowSeconds),
    database.prepare(
      `INSERT INTO recovery_notifications
        (id, recovery_id, channel, notification_type, status, created_at, sent_at, provider_reference)
       SELECT ?, recovery_id, 'SECURITY_INBOX', 'ACCOUNT_RECOVERY_CANCELLED',
              'PENDING', ?, NULL, NULL
         FROM account_recoveries r
        WHERE r.recovery_id = ? AND r.account_id = ? AND r.status = 'CANCELLED'
          AND r.cancelled_at = ?
          AND NOT EXISTS (SELECT 1 FROM recovery_notifications n
            WHERE n.recovery_id = r.recovery_id AND n.notification_type = 'ACCOUNT_RECOVERY_CANCELLED')`,
    ).bind(notificationId, nowSeconds, recoveryId, verifiedAccountId, nowSeconds),
  ];

  let results: { success?: boolean; meta?: { changes?: number } }[];
  try {
    results = await database.batch(statements);
  } catch {
    throw new RecoveryLifecycleError("RECOVERY_START_FAILED");
  }
  if (!Array.isArray(results) || results.length !== statements.length ||
      results.some(result => result?.success === false)) {
    throw new RecoveryLifecycleError("RECOVERY_START_FAILED");
  }
  if (results[0]?.meta?.changes !== 1) return false;
  if ([1, 2, 3].some(index => results[index]?.meta?.changes !== 1)) {
    throw new RecoveryLifecycleError("RECOVERY_START_FAILED");
  }
  return true;
}


export interface ApproveRecoveryInput {
  recoveryId: string;
  reviewerAccountId: string;
  reasonCode: string;
}

/**
 * Approves a recovery only after its immutable 24-hour floor has elapsed.
 * The reviewer must be an active OWNER or SECURITY_ADMIN. FROZEN recoveries
 * cannot be approved through this path and require a separate incident review.
 * Approval, audit, outbox and security-inbox notification are one D1 batch.
 */
export async function approveAccountRecovery(
  database: RecoveryLifecycleDatabase,
  input: ApproveRecoveryInput,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0 ||
      typeof input.recoveryId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(input.recoveryId) ||
      typeof input.reviewerAccountId !== "string" ||
      input.reviewerAccountId.length < 1 || input.reviewerAccountId.length > 128 ||
      typeof input.reasonCode !== "string" ||
      !/^[A-Z][A-Z0-9_]{2,63}$/.test(input.reasonCode)) {
    throw new RecoveryLifecycleError("INVALID_INPUT");
  }

  const auditId = crypto.randomUUID();
  const notificationId = crypto.randomUUID();
  const outboxId = crypto.randomUUID();
  const payloadDigest = await digestPayload(JSON.stringify({
    event: "ACCOUNT_RECOVERY_APPROVED",
    recoveryId: input.recoveryId,
    reviewerAccountId: input.reviewerAccountId,
    approvedAt: nowSeconds,
  }));
  const statements = [
    database.prepare(
      `UPDATE account_recoveries
          SET status = 'APPROVED', reviewed_by_account_id = ?, reason_code = ?
        WHERE recovery_id = ?
          AND status IN ('PENDING_WAIT', 'MANUAL_REVIEW')
          AND wait_until IS NOT NULL AND wait_until <= ?
          AND EXISTS (SELECT 1 FROM accounts
            WHERE id = account_recoveries.account_id AND status = 'ACTIVE')
          AND EXISTS (SELECT 1 FROM accounts
            WHERE id = ? AND status = 'ACTIVE')
          AND EXISTS (SELECT 1 FROM admin_role_assignments
            WHERE account_id = ? AND role IN ('OWNER', 'SECURITY_ADMIN')
              AND revoked_at IS NULL)`,
    ).bind(input.reviewerAccountId, input.reasonCode, input.recoveryId, nowSeconds,
      input.reviewerAccountId, input.reviewerAccountId),
    database.prepare(
      `INSERT INTO audit_events
        (id, actor_type, actor_id, target_account_id, action, result,
         reason_code, correlation_id, created_at, metadata_json)
       SELECT ?, 'ADMIN', ?, account_id, 'ACCOUNT_RECOVERY_APPROVED', 'SUCCESS',
              ?, recovery_id, ?, ?
         FROM account_recoveries
        WHERE recovery_id = ? AND status = 'APPROVED'
          AND reviewed_by_account_id = ? AND reason_code = ?
          AND NOT EXISTS (SELECT 1 FROM audit_events
            WHERE correlation_id = ? AND action = 'ACCOUNT_RECOVERY_APPROVED')`,
    ).bind(auditId, input.reviewerAccountId, input.reasonCode, nowSeconds,
      JSON.stringify({ approvedAt: nowSeconds }), input.recoveryId,
      input.reviewerAccountId, input.reasonCode, input.recoveryId),
    database.prepare(
      `INSERT INTO security_event_outbox
        (id, event_type, aggregate_id, payload_digest, created_at, published_at, attempts)
       SELECT ?, 'ACCOUNT_RECOVERY_APPROVED', recovery_id, ?, ?, NULL, 0
         FROM account_recoveries
        WHERE recovery_id = ? AND status = 'APPROVED'
          AND reviewed_by_account_id = ? AND reason_code = ?
          AND NOT EXISTS (SELECT 1 FROM security_event_outbox
            WHERE aggregate_id = ? AND event_type = 'ACCOUNT_RECOVERY_APPROVED')`,
    ).bind(outboxId, payloadDigest, nowSeconds, input.recoveryId,
      input.reviewerAccountId, input.reasonCode, input.recoveryId),
    database.prepare(
      `INSERT INTO recovery_notifications
        (id, recovery_id, channel, notification_type, status, created_at, sent_at, provider_reference)
       SELECT ?, recovery_id, 'SECURITY_INBOX', 'ACCOUNT_RECOVERY_APPROVED',
              'PENDING', ?, NULL, NULL
         FROM account_recoveries
        WHERE recovery_id = ? AND status = 'APPROVED'
          AND reviewed_by_account_id = ? AND reason_code = ?
          AND NOT EXISTS (SELECT 1 FROM recovery_notifications
            WHERE recovery_id = ? AND notification_type = 'ACCOUNT_RECOVERY_APPROVED')`,
    ).bind(notificationId, nowSeconds, input.recoveryId,
      input.reviewerAccountId, input.reasonCode, input.recoveryId),
  ];

  let results: { success?: boolean; meta?: { changes?: number } }[];
  try {
    results = await database.batch(statements);
  } catch {
    throw new RecoveryLifecycleError("RECOVERY_START_FAILED");
  }
  if (!Array.isArray(results) || results.length !== statements.length ||
      results.some(result => result?.success === false)) {
    throw new RecoveryLifecycleError("RECOVERY_START_FAILED");
  }
  return results[0]?.meta?.changes === 1 &&
    results.slice(1).every(result => result?.meta?.changes === 1);
}
