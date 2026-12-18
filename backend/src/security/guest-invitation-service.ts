/**
 * Guest invitation lifecycle. All authority is derived from the authenticated
 * account ID supplied by the HTTP boundary; plans and target account IDs from
 * clients are never trusted.
 */
interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
interface BatchResult { success?: boolean; meta?: { changes?: number } }
export interface GuestInvitationDatabase {
  prepare(query: string): Statement;
  batch<T = BatchResult>(statements: Statement[]): Promise<T[]>;
}
export type GuestInvitationErrorCode =
  | "INVALID_INPUT" | "ACCOUNT_UNAVAILABLE" | "HOST_NOT_FULL"
  | "INVITATION_NOT_FOUND" | "INVITATION_EXPIRED" | "INVITATION_NOT_PENDING"
  | "INVITEE_MISMATCH" | "ACTIVE_GUEST_EXISTS" | "REPLACEMENT_LIMIT_REACHED"
  | "REPLACEMENT_PERIOD_UNAVAILABLE" | "GUEST_ALREADY_LINKED"
  | "INVITATION_WRITE_FAILED" | "GUEST_ACCEPTANCE_FAILED" | "GUEST_REVOCATION_FAILED";
export class GuestInvitationError extends Error {
  constructor(readonly code: GuestInvitationErrorCode) {
    super(code);
    this.name = "GuestInvitationError";
  }
}
interface FullMembership {
  id: string;
  provider_period_id: string | null;
  valid_from: number;
  valid_until: number | null;
}
interface InvitationRow {
  id: string;
  principal_account_id: string;
  invitee_account_id: string | null;
  invitee_ttr_id: string | null;
  status: string;
  created_at: number;
  expires_at: number;
}
interface ActiveGuestRow { id: string; guest_account_id: string }
const TTR_ID = /^[A-Za-z0-9_-]{8,32}$/;

function assertNow(now: number): void {
  if (!Number.isSafeInteger(now) || now <= 0) throw new GuestInvitationError("INVALID_INPUT");
}
function assertUuid(value: string): void {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value)) {
    throw new GuestInvitationError("INVALID_INPUT");
  }
}
async function sha256Base64Url(value: string): Promise<string> {
  const bytes = new TextEncoder().encode(value);
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  let binary = "";
  for (const byte of digest) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
function randomToken(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
async function requireActiveAccount(db: GuestInvitationDatabase, accountId: string): Promise<{ id: string; ttr_id: string }> {
  const account = await db.prepare(
    "SELECT id,ttr_id FROM accounts WHERE id=? AND status='ACTIVE'",
  ).bind(accountId).first<{ id: string; ttr_id: string }>();
  if (!account) throw new GuestInvitationError("ACCOUNT_UNAVAILABLE");
  return account;
}
async function requireFullMembership(db: GuestInvitationDatabase, accountId: string, now: number): Promise<FullMembership> {
  const membership = await db.prepare(
    "SELECT id,provider_period_id,valid_from,valid_until FROM memberships " +
    "WHERE account_id=? AND plan='FULL' AND status='ACTIVE' AND valid_from<=? " +
    "AND (valid_until IS NULL OR valid_until>?) ORDER BY valid_from DESC,created_at DESC LIMIT 1",
  ).bind(accountId, now, now).first<FullMembership>();
  if (!membership) throw new GuestInvitationError("HOST_NOT_FULL");
  return membership;
}
async function expirePending(db: GuestInvitationDatabase, invitationId: string, now: number): Promise<void> {
  await db.prepare(
    "UPDATE invitations SET status='EXPIRED',responded_at=? " +
    "WHERE id=? AND status='PENDING' AND expires_at<=?",
  ).bind(now, invitationId, now).run();
}
function assertBatch(results: BatchResult[], expectedChanges: number[]): void {
  if (!Array.isArray(results) || results.length !== expectedChanges.length ||
      results.some((result, index) => result?.success === false ||
        result?.meta?.changes !== expectedChanges[index])) {
    throw new GuestInvitationError("GUEST_ACCEPTANCE_FAILED");
  }
}
export interface CreatedGuestInvitation {
  invitationId: string;
  inviteeTtrId: string;
  expiresAt: number;
  isReplacement: boolean;
}
export interface IncomingGuestInvitation {
  invitationId: string;
  hostAlias: string;
  createdAt: number;
  expiresAt: number;
}
export interface GuestRelationshipSummary {
  relationshipId: string;
  accountId: string;
  publicAlias: string;
  activatedAt: number;
  status: "ACTIVE" | "SUSPENDED";
}

/** Create an in-app invitation addressed to a Tik Tok Reader ID, expiring in 24h. */
export async function createGuestInvitation(
  db: GuestInvitationDatabase,
  hostAccountId: string,
  inviteeTtrId: string,
  now = Math.floor(Date.now() / 1000),
): Promise<CreatedGuestInvitation> {
  assertNow(now);
  if (typeof hostAccountId !== "string" || hostAccountId.length < 1 ||
      typeof inviteeTtrId !== "string" || !TTR_ID.test(inviteeTtrId)) {
    throw new GuestInvitationError("INVALID_INPUT");
  }
  const host = await requireActiveAccount(db, hostAccountId);
  if (host.ttr_id.toLowerCase() === inviteeTtrId.toLowerCase()) {
    throw new GuestInvitationError("INVALID_INPUT");
  }
  const membership = await requireFullMembership(db, hostAccountId, now);
  await db.prepare(
    "UPDATE invitations SET status='EXPIRED',responded_at=? " +
    "WHERE principal_account_id=? AND status='PENDING' AND expires_at<=?",
  ).bind(now, hostAccountId, now).run();
  const pending = await db.prepare(
    "SELECT id FROM invitations WHERE principal_account_id=? AND status='PENDING' LIMIT 1",
  ).bind(hostAccountId).first<{ id: string }>();
  if (pending) throw new GuestInvitationError("INVITATION_NOT_PENDING");

  const activeGuest = await db.prepare(
    "SELECT id,guest_account_id FROM guest_relationships WHERE principal_account_id=? AND status='ACTIVE' LIMIT 1",
  ).bind(hostAccountId).first<ActiveGuestRow>();
  const priorGuest = await db.prepare(
    "SELECT id FROM guest_relationships WHERE principal_account_id=? AND activated_at>=? " +
    "AND (? IS NULL OR activated_at<?) LIMIT 1",
  ).bind(hostAccountId, membership.valid_from, membership.valid_until, membership.valid_until)
    .first<{ id: string }>();
  const replacementRequired = Boolean(activeGuest || priorGuest);
  if (replacementRequired) {
    if (!membership.provider_period_id) throw new GuestInvitationError("REPLACEMENT_PERIOD_UNAVAILABLE");
    const period = await db.prepare(
      "SELECT replacements_used FROM guest_replacement_periods " +
      "WHERE principal_account_id=? AND provider_period_id=?",
    ).bind(hostAccountId, membership.provider_period_id).first<{ replacements_used: number }>();
    if ((period?.replacements_used ?? 0) >= 4) {
      throw new GuestInvitationError("REPLACEMENT_LIMIT_REACHED");
    }
  }
  const existing = await db.prepare(
    "SELECT id FROM accounts WHERE ttr_id=? COLLATE NOCASE AND status='ACTIVE'",
  ).bind(inviteeTtrId).first<{ id: string }>();
  if (existing) {
    const prior = await db.prepare(
      "SELECT id FROM guest_relationships WHERE principal_account_id=? AND guest_account_id=? LIMIT 1",
    ).bind(hostAccountId, existing.id).first<{ id: string }>();
    if (prior) throw new GuestInvitationError("GUEST_ALREADY_LINKED");
  }

  const invitationId = crypto.randomUUID();
  const tokenHash = await sha256Base64Url(randomToken());
  const expiresAt = now + 86400;
  const inserted = await db.prepare(
    "INSERT INTO invitations (id,principal_account_id,invitee_ttr_id,token_hash,status,created_at,expires_at) " +
    "SELECT ?,?,?,?,'PENDING',?,? WHERE EXISTS (" +
    "SELECT 1 FROM memberships WHERE id=? AND account_id=? AND plan='FULL' AND status='ACTIVE' " +
    "AND valid_from<=? AND (valid_until IS NULL OR valid_until>?))",
  ).bind(invitationId, hostAccountId, inviteeTtrId, tokenHash, now, expiresAt,
    membership.id, hostAccountId, now, now).run();
  if (inserted.success === false || inserted.meta?.changes !== 1) {
    throw new GuestInvitationError("INVITATION_WRITE_FAILED");
  }
  return { invitationId, inviteeTtrId, expiresAt, isReplacement: replacementRequired };
}

/** List only invitations addressed to the authenticated account's own TTR ID. */
export async function listIncomingGuestInvitations(
  db: GuestInvitationDatabase,
  accountId: string,
  now = Math.floor(Date.now() / 1000),
): Promise<IncomingGuestInvitation[]> {
  assertNow(now);
  const account = await requireActiveAccount(db, accountId);
  await db.prepare(
    "UPDATE invitations SET status='EXPIRED',responded_at=? " +
    "WHERE invitee_ttr_id=? AND status='PENDING' AND expires_at<=?",
  ).bind(now, account.ttr_id, now).run();
  const result = await db.prepare(
    "SELECT i.id AS invitation_id,h.public_alias AS host_alias,i.created_at,i.expires_at " +
    "FROM invitations i JOIN accounts h ON h.id=i.principal_account_id " +
    "WHERE i.invitee_ttr_id=? AND i.status='PENDING' AND i.expires_at>? " +
    "AND h.status='ACTIVE' ORDER BY i.created_at DESC LIMIT 20",
  ).bind(account.ttr_id, now).all<IncomingGuestInvitation>();
  return result.results ?? [];
}

/**
 * Accept by opaque invitation UUID while authenticated as the exact TTR ID.
 * A replacement is performed only after acceptance and in one D1 batch:
 * old guest stays active if any guarded step fails.
 */
export async function acceptGuestInvitation(
  db: GuestInvitationDatabase,
  guestAccountId: string,
  invitationId: string,
  now = Math.floor(Date.now() / 1000),
): Promise<{ relationshipId: string; replacedGuest: boolean }> {
  assertNow(now);
  assertUuid(invitationId);
  const guest = await requireActiveAccount(db, guestAccountId);
  const invitation = await db.prepare(
    "SELECT id,principal_account_id,invitee_account_id,invitee_ttr_id,status,created_at,expires_at " +
    "FROM invitations WHERE id=?",
  ).bind(invitationId).first<InvitationRow>();
  if (!invitation) throw new GuestInvitationError("INVITATION_NOT_FOUND");
  if (invitation.status !== "PENDING") throw new GuestInvitationError("INVITATION_NOT_PENDING");
  if (invitation.expires_at <= now) {
    await expirePending(db, invitationId, now);
    throw new GuestInvitationError("INVITATION_EXPIRED");
  }
  if (invitation.invitee_account_id && invitation.invitee_account_id !== guestAccountId) {
    throw new GuestInvitationError("INVITEE_MISMATCH");
  }
  if (!invitation.invitee_account_id &&
      invitation.invitee_ttr_id?.toLowerCase() !== guest.ttr_id.toLowerCase()) {
    throw new GuestInvitationError("INVITEE_MISMATCH");
  }
  const hostMembership = await requireFullMembership(db, invitation.principal_account_id, now);
  const activeGuest = await db.prepare(
    "SELECT id,guest_account_id FROM guest_relationships WHERE principal_account_id=? AND status='ACTIVE' LIMIT 1",
  ).bind(invitation.principal_account_id).first<ActiveGuestRow>();
  const priorGuest = await db.prepare(
    "SELECT id FROM guest_relationships WHERE principal_account_id=? AND activated_at>=? " +
    "AND (? IS NULL OR activated_at<?) LIMIT 1",
  ).bind(invitation.principal_account_id, hostMembership.valid_from,
    hostMembership.valid_until, hostMembership.valid_until).first<{ id: string }>();
  const replacementRequired = Boolean(activeGuest || priorGuest);
  if (activeGuest?.guest_account_id === guestAccountId) {
    throw new GuestInvitationError("GUEST_ALREADY_LINKED");
  }
  const relationshipId = crypto.randomUUID();
  const membershipId = crypto.randomUUID();
  const statements: Statement[] = [
    db.prepare(
      "UPDATE invitations SET status='ACCEPTED',invitee_account_id=?,responded_at=? " +
      "WHERE id=? AND status='PENDING' AND expires_at>? " +
      "AND (invitee_account_id=? OR (invitee_account_id IS NULL AND invitee_ttr_id=?)) " +
      "AND EXISTS (SELECT 1 FROM accounts WHERE id=? AND status='ACTIVE') " +
      "AND EXISTS (SELECT 1 FROM memberships WHERE account_id=invitations.principal_account_id " +
      "AND plan='FULL' AND status='ACTIVE' AND valid_from<=? AND (valid_until IS NULL OR valid_until>?))",
    ).bind(guestAccountId, now, invitationId, now, guestAccountId, guest.ttr_id,
      guestAccountId, now, now),
  ];
  const expectedChanges: number[] = [1];
  let replacementCount = 0;
  let replacementPeriodId: string | null = null;
  if (replacementRequired) {
    if (!hostMembership.provider_period_id) throw new GuestInvitationError("REPLACEMENT_PERIOD_UNAVAILABLE");
    replacementPeriodId = crypto.randomUUID();
    const currentPeriod = await db.prepare(
      "SELECT id,replacements_used FROM guest_replacement_periods " +
      "WHERE principal_account_id=? AND provider_period_id=?",
    ).bind(invitation.principal_account_id, hostMembership.provider_period_id)
      .first<{ id: string; replacements_used: number }>();
    replacementCount = currentPeriod?.replacements_used ?? 0;
    if (replacementCount >= 4) throw new GuestInvitationError("REPLACEMENT_LIMIT_REACHED");
    const periodId = currentPeriod?.id ?? replacementPeriodId;
    statements.push(
      db.prepare(
        "INSERT INTO guest_replacement_periods " +
        "(id,principal_account_id,provider_period_id,replacements_used,period_started_at,period_ends_at,updated_at) " +
        "SELECT ?,?,?,0,?,?,? WHERE EXISTS (SELECT 1 FROM memberships WHERE id=? AND account_id=? " +
        "AND plan='FULL' AND status='ACTIVE' AND provider_period_id=? AND valid_from=? " +
        "AND valid_until IS ? AND valid_from<=? AND (valid_until IS NULL OR valid_until>?) " +
        "AND EXISTS (SELECT 1 FROM invitations WHERE id=? AND status='ACCEPTED' " +
        "AND invitee_account_id=? AND responded_at=?)) " +
        "ON CONFLICT(principal_account_id,provider_period_id) DO NOTHING",
      ).bind(periodId, invitation.principal_account_id, hostMembership.provider_period_id,
        hostMembership.valid_from, hostMembership.valid_until, now, hostMembership.id,
        invitation.principal_account_id, hostMembership.provider_period_id, hostMembership.valid_from,
        hostMembership.valid_until, now, now, invitationId, guestAccountId, now),
      db.prepare(
        "UPDATE guest_replacement_periods SET replacements_used=?,updated_at=? " +
        "WHERE id=? AND principal_account_id=? AND provider_period_id=? " +
        "AND replacements_used=? AND replacements_used<4" +
        (activeGuest ? " AND EXISTS (SELECT 1 FROM guest_relationships WHERE id=? AND status='ACTIVE')" : ""),
      ).bind(...(activeGuest
        ? [replacementCount + 1, now, periodId, invitation.principal_account_id,
            hostMembership.provider_period_id, replacementCount, activeGuest.id]
        : [replacementCount + 1, now, periodId, invitation.principal_account_id,
            hostMembership.provider_period_id, replacementCount])),
    );
    expectedChanges.push(currentPeriod ? 0 : 1, 1);
    if (activeGuest) {
      statements.push(
        db.prepare(
          "UPDATE guest_relationships SET status='REVOKED',revoked_at=? " +
          "WHERE id=? AND status='ACTIVE' AND EXISTS (SELECT 1 FROM guest_replacement_periods " +
          "WHERE id=? AND replacements_used=? AND principal_account_id=?)",
        ).bind(now, activeGuest.id, periodId, replacementCount + 1, invitation.principal_account_id),
      );
      expectedChanges.push(1);
    }
  }
  statements.push(
    db.prepare(
      "INSERT INTO guest_relationships (id,principal_account_id,guest_account_id,status,activated_at,invitation_id) " +
      "SELECT ?,?,?, 'ACTIVE',?,? WHERE EXISTS (SELECT 1 FROM invitations WHERE id=? AND status='ACCEPTED' " +
      "AND invitee_account_id=? AND responded_at=?)",
    ).bind(relationshipId, invitation.principal_account_id, guestAccountId, now,
      invitationId, invitationId, guestAccountId, now),
    db.prepare(
      "INSERT INTO memberships (id,account_id,provider,provider_subject,plan,status,valid_from,valid_until," +
      "last_verified_at,provider_event_version,created_at,updated_at) " +
      "SELECT ?,?,'OWNER_GRANT',NULL,'GUEST','ACTIVE',?,?,NULL,0,?,? " +
      "WHERE EXISTS (SELECT 1 FROM guest_relationships WHERE id=? AND status='ACTIVE' " +
      "AND guest_account_id=? AND principal_account_id=? )",
    ).bind(membershipId, guestAccountId, now, hostMembership.valid_until, now, now,
      relationshipId, guestAccountId, invitation.principal_account_id),
    db.prepare(
      "INSERT INTO audit_events (id,actor_type,actor_id,target_account_id,action,result,reason_code,correlation_id,created_at,metadata_json) " +
      "SELECT ?,'USER',?,?,'GUEST_INVITATION_ACCEPTED','SUCCESS',?,?,?,? " +
      "WHERE EXISTS (SELECT 1 FROM memberships WHERE id=? AND account_id=? AND plan='GUEST' AND status='ACTIVE')",
    ).bind(crypto.randomUUID(), guestAccountId, guestAccountId, "INVITATION_ACCEPTED",
      invitationId, now, JSON.stringify({ host_account_id: invitation.principal_account_id,
        relationship_id: relationshipId, replaced_guest: Boolean(activeGuest) }),
      membershipId, guestAccountId),
  );
  expectedChanges.push(1, 1, 1);
  try {
    const results = await db.batch(statements);
    assertBatch(results, expectedChanges);
    const persisted = await db.prepare(
      "SELECT id FROM guest_relationships WHERE id=? AND status='ACTIVE' AND guest_account_id=?",
    ).bind(relationshipId, guestAccountId).first<{ id: string }>();
    const membership = await db.prepare(
      "SELECT id FROM memberships WHERE id=? AND account_id=? AND plan='GUEST' AND status='ACTIVE'",
    ).bind(membershipId, guestAccountId).first<{ id: string }>();
    if (!persisted || !membership) throw new GuestInvitationError("GUEST_ACCEPTANCE_FAILED");
    return { relationshipId, replacedGuest: Boolean(activeGuest) };
  } catch (error) {
    if (error instanceof GuestInvitationError) throw error;
    throw new GuestInvitationError("GUEST_ACCEPTANCE_FAILED");
  }
}

/** Reject an invitation addressed to the authenticated account. */
export async function rejectGuestInvitation(
  db: GuestInvitationDatabase, guestAccountId: string, invitationId: string,
  now = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  assertNow(now); assertUuid(invitationId);
  const guest = await requireActiveAccount(db, guestAccountId);
  await expirePending(db, invitationId, now);
  const result = await db.prepare(
    "UPDATE invitations SET status='REJECTED',responded_at=? WHERE id=? AND status='PENDING' " +
    "AND expires_at>? AND invitee_ttr_id=? AND (invitee_account_id IS NULL OR invitee_account_id=?)",
  ).bind(now, invitationId, now, guest.ttr_id, guestAccountId).run();
  if (result.success === false) throw new GuestInvitationError("INVITATION_WRITE_FAILED");
  return result.meta?.changes === 1;
}

/** Cancel a pending invitation owned by the authenticated FULL host. */
export async function cancelGuestInvitation(
  db: GuestInvitationDatabase, hostAccountId: string, invitationId: string,
  now = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  assertNow(now); assertUuid(invitationId);
  await requireActiveAccount(db, hostAccountId);
  await expirePending(db, invitationId, now);
  const result = await db.prepare(
    "UPDATE invitations SET status='CANCELLED',responded_at=? " +
    "WHERE id=? AND principal_account_id=? AND status='PENDING' AND expires_at>?",
  ).bind(now, invitationId, hostAccountId, now).run();
  if (result.success === false) throw new GuestInvitationError("INVITATION_WRITE_FAILED");
  return result.meta?.changes === 1;
}

/** End the host's active guest relationship; DB triggers revoke guest membership and leases. */
export async function revokeGuestRelationship(
  db: GuestInvitationDatabase, hostAccountId: string, now = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  assertNow(now);
  await requireActiveAccount(db, hostAccountId);
  await requireFullMembership(db, hostAccountId, now);
  const result = await db.prepare(
    "UPDATE guest_relationships SET status='REVOKED',revoked_at=? " +
    "WHERE principal_account_id=? AND status='ACTIVE'",
  ).bind(now, hostAccountId).run();
  if (result.success === false) throw new GuestInvitationError("GUEST_REVOCATION_FAILED");
  return result.meta?.changes === 1;
}

/** Return the relationship visible to the authenticated account, never arbitrary account IDs. */
export async function getGuestRelationship(
  db: GuestInvitationDatabase, accountId: string,
): Promise<GuestRelationshipSummary | null> {
  await requireActiveAccount(db, accountId);
  const row = await db.prepare(
    "SELECT g.id AS relationship_id, " +
    "CASE WHEN g.principal_account_id=? THEN g.guest_account_id ELSE g.principal_account_id END AS related_account_id, " +
    "a.public_alias,g.activated_at,g.status " +
    "FROM guest_relationships g JOIN accounts a ON a.id=CASE " +
    "WHEN g.principal_account_id=? THEN g.guest_account_id ELSE g.principal_account_id END " +
    "WHERE (g.principal_account_id=? OR g.guest_account_id=?) AND g.status IN ('ACTIVE','SUSPENDED') " +
    "ORDER BY g.activated_at DESC LIMIT 1",
  ).bind(accountId, accountId, accountId, accountId).first<{
    relationship_id: string; related_account_id: string; public_alias: string;
    activated_at: number; status: "ACTIVE" | "SUSPENDED";
  }>();
  return row ? {
    relationshipId: row.relationship_id, accountId: row.related_account_id,
    publicAlias: row.public_alias, activatedAt: row.activated_at, status: row.status,
  } : null;
}
