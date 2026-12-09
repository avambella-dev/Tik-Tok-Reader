import type { AccessPlan, Permission } from "./access-policy";

/**
 * Payload contract only. Signing, verification, device binding, expiry checks,
 * and anti-rollback validation must be implemented before issuing/accepting it.
 */
export interface MembershipLeaseClaims {
  issuer: "tik-tok-reader-membership-api";
  subject: string; // TTR account ID, not Discord ID
  deviceId: string;
  deviceKeyThumbprint: string;
  plan: AccessPlan;
  permissions: Readonly<Partial<Record<Permission, boolean>>>;
  issuedAt: number; // Unix seconds from server clock
  expiresAt: number; // Must not exceed issuedAt + 24h, membership and session deadlines
  absoluteSessionExpiresAt: number;
  policyVersion: number;
  leaseId: string;
  signingKeyId: string;
}

export const MAX_OFFLINE_LEASE_SECONDS = 24 * 60 * 60;

export function isLeaseLifetimeWithinPolicy(
  issuedAt: number,
  expiresAt: number,
): boolean {
  if (!Number.isSafeInteger(issuedAt) || !Number.isSafeInteger(expiresAt)) {
    return false;
  }
  const lifetime = expiresAt - issuedAt;
  return lifetime > 0 && lifetime <= MAX_OFFLINE_LEASE_SECONDS;
}
