/**
 * Actions available after a fresh Discord OAuth identity check for recovery.
 * Provider subject is obtained only from the verified Discord callback.
 */
import { cancelAccountRecovery } from "./account-recovery-service";
import { createRecoveryDeviceChallenge, type RecoveryDeviceDatabase } from "./recovery-device-registration-service";
import type { RecoveryLifecycleDatabase } from "./account-recovery-service";

interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
}
export interface DiscordRecoveryDatabase extends RecoveryDeviceDatabase {}
export type DiscordRecoveryAction = "STATUS" | "CANCEL" | "CHALLENGE";
export interface DiscordRecoveryStatusResult {
  action: "STATUS" | "CANCEL";
  recoveryId: string;
  status: string;
  requestedAt: number;
  waitUntil: number | null;
  cancelledAt: number | null;
  completedAt: number | null;
  oldDeviceRestricted: boolean;
  cancelled?: boolean;
}
export interface DiscordRecoveryChallengeResult {
  action: "CHALLENGE";
  recoveryId: string;
  status: "APPROVED";
  challengeId: string;
  challenge: string;
  expiresAt: number;
}
export type DiscordRecoveryResult = DiscordRecoveryStatusResult | DiscordRecoveryChallengeResult;
export class DiscordRecoveryActionError extends Error {
  constructor(readonly code:
    | "INVALID_INPUT"
    | "DISCORD_IDENTITY_NOT_LINKED"
    | "RECOVERY_NOT_AVAILABLE"
    | "RECOVERY_ACTION_FAILED") {
    super(code);
    this.name = "DiscordRecoveryActionError";
  }
}
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export async function performDiscordRecoveryAction(
  db: DiscordRecoveryDatabase,
  recoveryId: string,
  action: DiscordRecoveryAction,
  verifiedDiscordSubject: string,
  now = Math.floor(Date.now() / 1000),
): Promise<DiscordRecoveryResult> {
  if (!UUID.test(recoveryId) || !["STATUS", "CANCEL"].includes(action) ||
      !/^\d{17,20}$/.test(verifiedDiscordSubject) ||
      !Number.isSafeInteger(now) || now <= 0) {
    throw new DiscordRecoveryActionError("INVALID_INPUT");
  }

  const owner = await db.prepare(
    "SELECT e.account_id FROM external_identities e JOIN accounts a ON a.id=e.account_id " +
    "WHERE e.provider='DISCORD' AND e.provider_subject=? AND e.unlinked_at IS NULL AND a.status='ACTIVE' LIMIT 1",
  ).bind(verifiedDiscordSubject).first<{ account_id: string }>();
  if (!owner) throw new DiscordRecoveryActionError("DISCORD_IDENTITY_NOT_LINKED");

  if (action === "CHALLENGE") {
    try {
      const challenge = await createRecoveryDeviceChallenge(db, recoveryId, owner.account_id, now);
      return {
        recoveryId, status: "APPROVED", requestedAt: 0, waitUntil: null,
        cancelledAt: null, completedAt: null, oldDeviceRestricted: true,
        challengeId: challenge.challengeId, challenge: challenge.challenge,
        expiresAt: challenge.expiresAt,
      };
    } catch {
      throw new DiscordRecoveryActionError("RECOVERY_NOT_AVAILABLE");
    }
  }

  if (action === "CANCEL") {
    const cancelled = await cancelAccountRecovery(db as unknown as RecoveryLifecycleDatabase, recoveryId, owner.account_id, now);
    if (!cancelled) {
      const existing = await db.prepare(
        "SELECT status,requested_at,wait_until,cancelled_at,completed_at,old_device_id " +
        "FROM account_recoveries WHERE recovery_id=? AND account_id=?",
      ).bind(recoveryId, owner.account_id).first<{
        status: string; requested_at: number; wait_until: number | null;
        cancelled_at: number | null; completed_at: number | null; old_device_id: string | null;
      }>();
      if (!existing || existing.status !== "CANCELLED") {
        throw new DiscordRecoveryActionError("RECOVERY_NOT_AVAILABLE");
      }
      return {
        recoveryId, status: existing.status, requestedAt: existing.requested_at,
        waitUntil: existing.wait_until, cancelledAt: existing.cancelled_at,
        completedAt: existing.completed_at, oldDeviceRestricted: Boolean(existing.old_device_id),
        cancelled: false,
      };
    }
  }

  const recovery = await db.prepare(
    "SELECT status,requested_at,wait_until,cancelled_at,completed_at,old_device_id " +
    "FROM account_recoveries WHERE recovery_id=? AND account_id=?",
  ).bind(recoveryId, owner.account_id).first<{
    status: string; requested_at: number; wait_until: number | null;
    cancelled_at: number | null; completed_at: number | null; old_device_id: string | null;
  }>();
  if (!recovery) throw new DiscordRecoveryActionError("RECOVERY_NOT_AVAILABLE");
  return {
    recoveryId, status: recovery.status, requestedAt: recovery.requested_at,
    waitUntil: recovery.wait_until, cancelledAt: recovery.cancelled_at,
    completedAt: recovery.completed_at, oldDeviceRestricted: Boolean(recovery.old_device_id),
    ...(action === "CANCEL" ? { cancelled: recovery.status === "CANCELLED" } : {}),
  };
}
