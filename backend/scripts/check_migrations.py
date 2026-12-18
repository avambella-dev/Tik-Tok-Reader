#!/usr/bin/env python3
"""Validate D1-compatible SQL migrations and critical constraints in SQLite."""

from pathlib import Path
import sqlite3
import sys

ROOT = Path(__file__).resolve().parents[1]
MIGRATIONS = sorted((ROOT / "migrations").glob("*.sql"))

if not MIGRATIONS:
    print("No SQL migrations found.", file=sys.stderr)
    sys.exit(1)

connection = sqlite3.connect(":memory:")
connection.execute("PRAGMA foreign_keys = ON")

for migration in MIGRATIONS:
    print(f"Checking {migration.name}")
    try:
        connection.executescript(migration.read_text(encoding="utf-8"))
    except sqlite3.Error as error:
        print(f"Migration failed: {migration.name}: {error}", file=sys.stderr)
        sys.exit(1)

tables = {
    row[0]
    for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE type = 'table'"
    )
}
required = {
    "accounts",
    "external_identities",
    "memberships",
    "membership_permissions",
    "devices",
    "device_key_history",
    "device_challenges",
    "auth_sessions",
    "session_families",
    "refresh_rotation_requests",
    "used_nonces",
    "idempotency_records",
    "invitations",
    "guest_relationships",
    "guest_replacement_periods",
    "recovery_codes",
    "account_recoveries",
    "account_security_notification_preferences",
    "recovery_notifications",
    "membership_policy_versions",
    "lease_issuance_records",
    "signing_key_registry",
    "provider_events",
    "oauth_transactions",
    "oauth_rate_limits",
    "native_login_attempts",
    "native_bootstrap_credentials",
    "device_registration_requests",
    "audit_events",
    "admin_role_assignments",
    "admin_action_approvals",
    "admin_safe_mode",
    "security_incidents",
    "security_event_outbox",
    "security_notification_delivery_attempts",
    "account_deletion_requests",
    "data_erasure_jobs",
    "security_admin_delivery_review_audit",
    "security_delivery_review_proposals",
    "security_delivery_review_resolutions",
}
missing = required - tables
if missing:
    print(f"Missing required tables: {', '.join(sorted(missing))}", file=sys.stderr)
    sys.exit(1)

print(f"Validated {len(MIGRATIONS)} migration(s) and {len(required)} required tables.")

# Keep the pending-invitation invariant explicit and independently inspectable.
if connection.execute(
    "SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='trg_guest_invitation_single_pending'"
).fetchone() is None:
    print("Missing single-pending-guest-invitation lifecycle guard.", file=sys.stderr)
    sys.exit(1)
print("Validated single-pending-guest-invitation lifecycle guard.")

required_guest_guards = {
    "trg_guest_max_one_active_insert",
    "trg_guest_max_one_active_update",
    "trg_guest_invitation_single_pending",
    "trg_guest_invitation_single_pending_update",
    "trg_guest_relationship_reactivation_authorized",
    "trg_guest_relationship_revocation_terminal",
    "trg_guest_invitation_identity_immutable",
    "trg_guest_invitation_status_transition",
    "trg_guest_invitation_response_immutable",
}
existing_guest_guards = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE type='trigger' AND name IN ("
        + ",".join("?" for _ in required_guest_guards)
        + ")",
        tuple(sorted(required_guest_guards)),
    )
}
if required_guest_guards - existing_guest_guards:
    print(
        "Missing single-guest lifecycle guards: "
        + ", ".join(sorted(required_guest_guards - existing_guest_guards)),
        file=sys.stderr,
    )
    sys.exit(1)
print("Validated single-active-guest and single-pending-invitation insert/update guards.")


def expect_constraint_failure(label, statement, parameters=()):
    try:
        connection.execute(statement, parameters)
    except sqlite3.IntegrityError:
        print(f"Verified constraint: {label}")
        return
    print(f"Expected constraint did not reject invalid data: {label}", file=sys.stderr)
    sys.exit(1)


def insert_account(account_id, ttr_id):
    connection.execute(
        """INSERT INTO accounts
           (id, ttr_id, public_alias, created_at, updated_at)
           VALUES (?, ?, ?, 1, 1)""",
        (account_id, ttr_id, account_id),
    )


def insert_device(device_id, account_id):
    connection.execute(
        """INSERT INTO devices
           (id, account_id, public_key_jwk, key_thumbprint, platform,
            linked_at, last_seen_at)
           VALUES (?, ?, '{}', ?, 'ANDROID', 1, 1)""",
        (device_id, account_id, f"thumb-{device_id}"),
    )


insert_account("acct-owner", "TTR-OWNER01")
insert_account("acct-guest-a", "TTR-GUEST001")
insert_account("acct-guest-b", "TTR-GUEST002")
insert_account("acct-guest-c", "TTR-GUEST003")
insert_account("acct-principal-b", "TTR-PRINCIPAL2")

# These checks run only against the in-memory SQLite database.
expect_constraint_failure(
    "account status rejects unknown values",
    """INSERT INTO accounts
       (id, ttr_id, public_alias, status, created_at, updated_at)
       VALUES ('acct-invalid', 'TTR-INVALID01', 'invalid', 'ROOT', 1, 1)""",
)
expect_constraint_failure(
    "account TTR ID length is bounded",
    """INSERT INTO accounts
       (id, ttr_id, public_alias, created_at, updated_at)
       VALUES ('acct-short', 'short', 'invalid', 1, 1)""",
)

connection.execute(
    """INSERT INTO external_identities
       (id, account_id, provider, provider_subject, linked_at, verified_at)
       VALUES ('identity-1', 'acct-owner', 'DISCORD', 'discord-user-1', 1, 1)"""
)
expect_constraint_failure(
    "provider identity cannot be linked to two accounts",
    """INSERT INTO external_identities
       (id, account_id, provider, provider_subject, linked_at, verified_at)
       VALUES ('identity-2', 'acct-guest-a', 'DISCORD', 'discord-user-1', 1, 1)""",
)

# Guest relationships require an accepted invitation and an active FULL host.
connection.execute(
    """INSERT INTO memberships
       (id, account_id, provider, provider_period_id, plan, status, valid_from, created_at, updated_at)
       VALUES ('owner-full-membership', 'acct-owner', 'OWNER_GRANT', 'owner-period-1', 'FULL', 'ACTIVE', 1, 1, 1)"""
)
connection.execute(
    """INSERT INTO invitations
       (id, principal_account_id, invitee_account_id, token_hash, status, created_at, expires_at)
       VALUES ('guest-invite-1', 'acct-owner', 'acct-guest-a', 'guest-hash-1', 'PENDING', 1, 86401)"""
)
connection.execute(
    "UPDATE invitations SET status = 'ACCEPTED', responded_at = 2 WHERE id = 'guest-invite-1'"
)
connection.execute(
    """INSERT INTO guest_relationships
       (id, principal_account_id, guest_account_id, status, activated_at, invitation_id)
       VALUES ('guest-rel-1', 'acct-owner', 'acct-guest-a', 'ACTIVE', 2, 'guest-invite-1')"""
)
connection.execute(
    """INSERT INTO invitations
       (id, principal_account_id, invitee_ttr_id, token_hash, status, created_at, expires_at)
       VALUES ('pending-invite-1', 'acct-owner', 'TTR-GUEST002', 'pending-hash-1', 'PENDING', 3, 86403)"""
)
expect_constraint_failure(
    "principal cannot have more than one pending invitation",
    """INSERT INTO invitations
       (id, principal_account_id, invitee_ttr_id, token_hash, status, created_at, expires_at)
       VALUES ('pending-invite-2', 'acct-owner', 'TTR-GUEST003', 'pending-hash-2', 'PENDING', 3, 86403)""",
)
connection.execute(
    "UPDATE invitations SET status = 'ACCEPTED', responded_at = 4 WHERE id = 'pending-invite-1'"
)
expect_constraint_failure(
    "principal cannot have more than one active guest",
    """INSERT INTO guest_relationships
       (id, principal_account_id, guest_account_id, status, activated_at, invitation_id)
       VALUES ('guest-rel-2', 'acct-owner', 'acct-guest-b', 'ACTIVE', 4, 'pending-invite-1')""",
)
connection.execute(
    "UPDATE guest_relationships SET status = 'SUSPENDED' WHERE id = 'guest-rel-1'"
)
connection.execute(
    """INSERT INTO guest_replacement_periods
       (id, principal_account_id, provider_period_id, replacements_used,
        period_started_at, period_ends_at, updated_at)
       VALUES ('owner-period-counter', 'acct-owner', 'owner-period-1', 0, 1, NULL, 4)"""
)
connection.execute(
    """UPDATE guest_replacement_periods
       SET replacements_used = 1, updated_at = 5
       WHERE id = 'owner-period-counter'"""
)
connection.execute(
    """INSERT INTO guest_relationships
       (id, principal_account_id, guest_account_id, status, activated_at, invitation_id)
       VALUES ('guest-rel-2', 'acct-owner', 'acct-guest-b', 'ACTIVE', 4, 'pending-invite-1')"""
)
expect_constraint_failure(
    "principal cannot reactivate a second active guest",
    "UPDATE guest_relationships SET status = 'ACTIVE' WHERE id = 'guest-rel-1'",
)
connection.execute(
    """INSERT INTO invitations
       (id, principal_account_id, invitee_ttr_id, token_hash, status, created_at, expires_at)
       VALUES ('pending-invite-3', 'acct-owner', 'TTR-GUEST003', 'pending-hash-3', 'PENDING', 5, 86405)"""
)
expect_constraint_failure(
    "principal cannot reactivate a second pending invitation",
    "UPDATE invitations SET status = 'PENDING', responded_at = NULL WHERE id = 'guest-invite-1'",
)
# Device cap: two active installations are allowed, a third is rejected.
insert_device("device-1", "acct-owner")
insert_device("device-2", "acct-owner")
expect_constraint_failure(
    "account cannot have more than two active devices",
    """INSERT INTO devices
       (id, account_id, public_key_jwk, key_thumbprint, platform, linked_at, last_seen_at)
       VALUES ('device-3', 'acct-owner', '{}', 'thumb-device-3', 'ANDROID', 1, 1)""",
)

# Session family generations must be unique.
connection.execute(
    """INSERT INTO auth_sessions
       (id, account_id, device_id, refresh_token_hash, created_at,
        expires_at, last_rotated_at, family_id, generation, absolute_expires_at)
       VALUES ('session-1', 'acct-owner', 'device-1', 'refresh-hash-1',
               1, 100, 1, 'family-1', 0, 100)"""
)
expect_constraint_failure(
    "session family cannot contain duplicate generations",
    """INSERT INTO auth_sessions
       (id, account_id, device_id, refresh_token_hash, created_at,
        expires_at, last_rotated_at, family_id, generation, absolute_expires_at)
       VALUES ('session-2', 'acct-owner', 'device-1', 'refresh-hash-2',
               1, 100, 1, 'family-1', 0, 100)""",
)

# Access tokens are unique, short-lived credentials associated with a generation.
connection.execute(
    """UPDATE auth_sessions
       SET access_token_hash = 'access-hash-1', access_expires_at = 50
       WHERE id = 'session-1'"""
)
expect_constraint_failure(
    "access token hashes cannot be reused",
    """INSERT INTO auth_sessions
       (id, account_id, device_id, refresh_token_hash, created_at,
        expires_at, last_rotated_at, family_id, generation, absolute_expires_at,
        access_token_hash, access_expires_at)
       VALUES ('session-access-duplicate', 'acct-owner', 'device-2',
               'refresh-hash-access-duplicate', 1, 100, 1, 'family-2', 0, 100,
               'access-hash-1', 50)""",
)

# Only one unconsumed refresh generation may be current in a family.
expect_constraint_failure(
    "session family cannot have two current refresh generations",
    """INSERT INTO auth_sessions
       (id, account_id, device_id, refresh_token_hash, created_at,
        expires_at, last_rotated_at, family_id, generation, absolute_expires_at)
       VALUES ('session-current-duplicate', 'acct-owner', 'device-1',
               'refresh-hash-current-duplicate', 2, 100, 2, 'family-1', 1, 100)""",
)
connection.execute(
    "UPDATE auth_sessions SET consumed_at = 2 WHERE id = 'session-1'"
)
connection.execute(
    """INSERT INTO auth_sessions
       (id, account_id, device_id, refresh_token_hash, created_at,
        expires_at, last_rotated_at, family_id, generation, absolute_expires_at)
       VALUES ('session-2', 'acct-owner', 'device-1', 'refresh-hash-2',
               2, 100, 2, 'family-1', 1, 100)"""
)
expect_constraint_failure(
    "session generations must be contiguous",
    """INSERT INTO auth_sessions
       (id, account_id, device_id, refresh_token_hash, created_at,
        expires_at, last_rotated_at, family_id, generation, absolute_expires_at)
       VALUES ('session-generation-gap', 'acct-owner', 'device-1',
               'refresh-hash-gap', 3, 100, 3, 'family-1', 3, 100)""",
)

connection.execute(
    """INSERT INTO session_families
       (id, account_id, device_id, created_at, last_activity_at,
        idle_expires_at, absolute_expires_at)
       VALUES ('family-bound', 'acct-owner', 'device-1', 1, 1, 100, 100)"""
)
expect_constraint_failure(
    "session generation must match family account and device",
    """INSERT INTO auth_sessions
       (id, account_id, device_id, refresh_token_hash, created_at,
        expires_at, last_rotated_at, family_id, generation, absolute_expires_at)
       VALUES ('session-wrong-device', 'acct-owner', 'device-2',
               'refresh-hash-wrong-device', 2, 100, 2, 'family-bound', 0, 100)""",
)

connection.execute(
    """INSERT INTO admin_role_assignments
       (id, account_id, role, assigned_at, reason_code)
       VALUES ('owner-role-1', 'acct-owner', 'OWNER', 1, 'bootstrap')"""
)
expect_constraint_failure(
    "only one active OWNER exists",
    """INSERT INTO admin_role_assignments
       (id, account_id, role, assigned_at, reason_code)
       VALUES ('owner-role-2', 'acct-guest-a', 'OWNER', 1, 'invalid-second-owner')""",
)

# A revoked OWNER no longer occupies the singleton active-owner slot.
connection.execute(
    "UPDATE admin_role_assignments SET revoked_at = 2 WHERE id = 'owner-role-1'"
)
connection.execute(
    """INSERT INTO admin_role_assignments
       (id, account_id, role, assigned_at, reason_code)
       VALUES ('owner-role-2', 'acct-guest-a', 'OWNER', 3, 'successor-owner')"""
)

# An account cannot hold two active identities for the same provider.
expect_constraint_failure(
    "account cannot have two active identities for one provider",
    """INSERT INTO external_identities
       (id, account_id, provider, provider_subject, linked_at, verified_at)
       VALUES ('identity-3', 'acct-owner', 'DISCORD', 'discord-user-3', 2, 2)""",
)

# Session replay alerts are deduplicated by session family.
connection.execute(
    """INSERT INTO security_incidents
       (id, dedupe_key, severity, status, source, summary, opened_at)
       VALUES ('incident-replay-1', 'SESSION_REFRESH_REPLAY:family-1',
               'HIGH', 'OPEN', 'SESSION_REFRESH', 'Replay detected', 1)"""
)
expect_constraint_failure(
    "session replay incident dedupe key is unique",
    """INSERT INTO security_incidents
       (id, dedupe_key, severity, status, source, summary, opened_at)
       VALUES ('incident-replay-2', 'SESSION_REFRESH_REPLAY:family-1',
               'HIGH', 'OPEN', 'SESSION_REFRESH', 'Replay detected again', 2)""",
)

print("All migration constraint behavior checks passed.")


# Security outbox delivery must retain the legacy event fields and add a complete
# lease/retry state machine. These checks fail closed if a future migration drops it.
outbox_columns = {
    row[1] for row in connection.execute(
        "PRAGMA table_info(security_event_outbox)"
    )
}
required_outbox_columns = {
    "id", "event_type", "aggregate_id", "payload_digest", "created_at",
    "published_at", "attempts", "delivery_status", "next_attempt_at",
    "locked_until", "lock_token", "delivered_at", "last_error_code",
    "provider_reference",
}
missing_outbox_columns = required_outbox_columns - outbox_columns
if missing_outbox_columns:
    print(
        "Missing security outbox delivery columns: "
        + ", ".join(sorted(missing_outbox_columns)),
        file=sys.stderr,
    )
    sys.exit(1)

required_outbox_objects = {
    "idx_security_outbox_delivery_due",
    "idx_security_outbox_lock_token",
    "trg_security_outbox_payload_immutable",
    "trg_security_outbox_terminal_state",
    "trg_security_outbox_delivery_consistency",
}
existing_outbox_objects = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE name IN ("
        + ",".join("?" for _ in required_outbox_objects)
        + ")",
        tuple(sorted(required_outbox_objects)),
    )
}
missing_outbox_objects = required_outbox_objects - existing_outbox_objects
if missing_outbox_objects:
    print(
        "Missing security outbox indexes/triggers: "
        + ", ".join(sorted(missing_outbox_objects)),
        file=sys.stderr,
    )
    sys.exit(1)

print("Validated durable security outbox delivery columns, indexes and triggers.")


notification_columns = {
    row[1] for row in connection.execute(
        "PRAGMA table_info(recovery_notifications)"
    )
}
if "read_at" not in notification_columns:
    print("Missing recovery notification read marker.", file=sys.stderr)
    sys.exit(1)
notification_objects = {
    "idx_recovery_notifications_inbox",
    "trg_recovery_notification_read_once",
    "trg_recovery_notification_read_monotonic",
}
existing_notification_objects = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE name IN ("
        + ",".join("?" for _ in notification_objects)
        + ")",
        tuple(sorted(notification_objects)),
    )
}
if notification_objects - existing_notification_objects:
    print("Missing security inbox index/trigger.", file=sys.stderr)
    sys.exit(1)
print("Validated authenticated security inbox read marker and guards.")


# Optional Discord security DMs must remain opt-in and revocable.
preference_columns = {
    row[1] for row in connection.execute(
        "PRAGMA table_info(account_security_notification_preferences)"
    )
}
required_preference_columns = {
    "account_id", "discord_dm_enabled", "discord_dm_consent_version",
    "discord_dm_consented_at", "discord_dm_revoked_at", "updated_at",
}
if required_preference_columns - preference_columns:
    print("Missing security notification consent columns.", file=sys.stderr)
    sys.exit(1)

preference_objects = {
    "idx_security_notification_discord_opt_in",
    "trg_security_notification_consent_version",
}
existing_preference_objects = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE name IN ("
        + ",".join("?" for _ in preference_objects)
        + ")",
        tuple(sorted(preference_objects)),
    )
}
if preference_objects - existing_preference_objects:
    print("Missing security notification consent index/trigger.", file=sys.stderr)
    sys.exit(1)

expect_constraint_failure(
    "Discord DMs cannot be enabled without explicit versioned consent",
    """INSERT INTO account_security_notification_preferences
       (account_id, discord_dm_enabled, updated_at)
       VALUES ('acct-owner', 1, 10)""",
)
print("Validated opt-in-by-default-off Discord security notification consent.")


# External delivery attempts retain a durable idempotency state independent of
# Discord's short nonce window. Ambiguous sends are terminal UNKNOWN, never resent.
delivery_columns = {
    row[1] for row in connection.execute(
        "PRAGMA table_info(security_notification_delivery_attempts)"
    )
}
required_delivery_columns = {
    "outbox_id", "status", "nonce", "channel_id", "message_id",
    "error_code", "created_at", "updated_at", "send_started_at",
}
if required_delivery_columns - delivery_columns:
    print("Missing durable security delivery ledger columns.", file=sys.stderr)
    sys.exit(1)

delivery_objects = {
    "idx_security_delivery_attempts_status",
    "trg_security_delivery_attempt_identity_immutable",
    "trg_security_delivery_attempt_terminal",
    "trg_security_delivery_attempt_transition",
}
existing_delivery_objects = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE name IN ("
        + ",".join("?" for _ in delivery_objects)
        + ")",
        tuple(sorted(delivery_objects)),
    )
}
if delivery_objects - existing_delivery_objects:
    print("Missing durable security delivery ledger guards.", file=sys.stderr)
    sys.exit(1)

connection.execute(
    """INSERT INTO security_event_outbox
       (id, event_type, aggregate_id, payload_digest, created_at)
       VALUES ('ledger-test-outbox', 'ACCOUNT_RECOVERY_STARTED',
               'recovery-test', 'digest', 10)"""
)
connection.execute(
    """INSERT INTO security_notification_delivery_attempts
       (outbox_id, status, nonce, created_at, updated_at)
       VALUES ('ledger-test-outbox', 'PREPARED', 'stable-nonce', 10, 10)"""
)
expect_constraint_failure(
    "security delivery nonce cannot be changed",
    """UPDATE security_notification_delivery_attempts
       SET nonce = 'changed' WHERE outbox_id = 'ledger-test-outbox'""",
)
connection.execute(
    """UPDATE security_notification_delivery_attempts
       SET status = 'SENDING', channel_id = '123456789012345678',
           send_started_at = 11, updated_at = 11
       WHERE outbox_id = 'ledger-test-outbox'"""
)
connection.execute(
    """UPDATE security_notification_delivery_attempts
       SET status = 'UNKNOWN', error_code = 'PROVIDER_TIMEOUT', updated_at = 12
       WHERE outbox_id = 'ledger-test-outbox'"""
)
expect_constraint_failure(
    "ambiguous external delivery cannot be retried",
    """UPDATE security_notification_delivery_attempts
       SET status = 'PREPARED', updated_at = 13
       WHERE outbox_id = 'ledger-test-outbox'""",
)
print("Validated durable external delivery ledger and no-resend terminal states.")


# Privileged delivery-review access is recorded in a dedicated append-only table.
audit_objects = {
    "idx_security_admin_delivery_review_audit_actor",
    "trg_security_admin_delivery_review_audit_no_update",
    "trg_security_admin_delivery_review_audit_no_delete",
}
existing_audit_objects = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE name IN (?, ?, ?)",
        tuple(sorted(audit_objects)),
    )
}
if audit_objects - existing_audit_objects:
    print("Missing append-only administrative delivery audit guards.", file=sys.stderr)
    sys.exit(1)

connection.execute(
    """INSERT INTO security_admin_delivery_review_audit
       (id, actor_account_id, action, result, correlation_id, created_at, result_count)
       VALUES ('delivery-audit-test', 'acct-owner', 'SECURITY_DELIVERY_REVIEW_LIST',
               'SUCCESS', 'correlation-test', 10, 0)"""
)
expect_constraint_failure(
    "administrative delivery audit cannot be modified",
    "UPDATE security_admin_delivery_review_audit SET result = 'DENIED' WHERE id = 'delivery-audit-test'",
)
expect_constraint_failure(
    "administrative delivery audit cannot be deleted",
    "DELETE FROM security_admin_delivery_review_audit WHERE id = 'delivery-audit-test'",
)
print("Validated append-only administrative delivery-review audit trail.")


# Two-person adjudication must preserve a distinct requester and approver,
# enforce a single final resolution per outbox event, and keep evidence immutable.
review_objects = {
    "idx_security_delivery_one_pending_proposal",
    "idx_security_delivery_proposals_expiry",
    "idx_security_delivery_resolutions_recorded",
    "trg_security_delivery_proposal_identity_immutable",
    "trg_security_delivery_proposal_transition",
    "trg_security_delivery_proposal_terminal",
    "trg_security_delivery_proposal_no_delete",
    "trg_security_delivery_resolution_no_update",
    "trg_security_delivery_resolution_no_delete",
}
existing_review_objects = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE type IN ('index', 'trigger') AND name IN ("
        + ",".join("?" for _ in review_objects)
        + ")",
        tuple(sorted(review_objects)),
    )
}
if review_objects - existing_review_objects:
    print("Missing two-person delivery review guards.", file=sys.stderr)
    sys.exit(1)

connection.execute(
    """INSERT INTO security_delivery_review_proposals
       (id, outbox_id, resolution, provider_message_id, reason_code, action_digest,
        requested_by_account_id, status, created_at, expires_at)
       VALUES ('review-proposal-test', 'ledger-test-outbox', 'CLOSED_UNDELIVERED',
               NULL, 'NO_MESSAGE_FOUND_AFTER_REVIEW', 'digest-test',
               'acct-owner', 'PENDING', 20, 920)"""
)
expect_constraint_failure(
    "delivery review cannot be approved by the requester",
    """UPDATE security_delivery_review_proposals
       SET status='EXECUTED', decided_by_account_id='acct-owner',
           decided_at=30, executed_at=30
       WHERE id='review-proposal-test'""",
)
connection.execute(
    """UPDATE security_delivery_review_proposals
       SET status='EXECUTED', decided_by_account_id='acct-guest-a',
           decided_at=30, executed_at=30
       WHERE id='review-proposal-test'"""
)
expect_constraint_failure(
    "executed delivery review proposal is terminal",
    """UPDATE security_delivery_review_proposals
       SET status='REJECTED' WHERE id='review-proposal-test'""",
)
connection.execute(
    """INSERT INTO security_delivery_review_resolutions
       (id, proposal_id, outbox_id, resolution, provider_message_id,
        reason_code, action_digest, requested_by_account_id,
        approved_by_account_id, requested_at, approved_at, recorded_at)
       VALUES ('review-resolution-test', 'review-proposal-test', 'ledger-test-outbox',
               'CLOSED_UNDELIVERED', NULL, 'NO_MESSAGE_FOUND_AFTER_REVIEW',
               'digest-test', 'acct-owner', 'acct-guest-a', 20, 30, 30)"""
)
expect_constraint_failure(
    "delivery review resolution evidence cannot be modified",
    """UPDATE security_delivery_review_resolutions
       SET reason_code='MANUAL_REVIEW_COMPLETE' WHERE id='review-resolution-test'""",
)
expect_constraint_failure(
    "delivery review resolution evidence cannot be deleted",
    """DELETE FROM security_delivery_review_resolutions WHERE id='review-resolution-test'""",
)
print("Validated independent two-person delivery adjudication and immutable resolutions.")


guest_membership_index = connection.execute(
    "SELECT 1 FROM sqlite_master WHERE type='index' "
    "AND name='idx_one_active_guest_membership_per_account'"
).fetchone()
if guest_membership_index is None:
    print("Missing one-active-GUEST-membership-per-account index.", file=sys.stderr)
    sys.exit(1)
print("Validated one active GUEST membership per account.")


guest_termination_cascade = connection.execute(
    "SELECT 1 FROM sqlite_master WHERE type='trigger' "
    "AND name='trg_guest_relationship_termination_cascades'"
).fetchone()
if guest_termination_cascade is None:
    print("Missing guest relationship termination cascade.", file=sys.stderr)
    sys.exit(1)
print("Validated guest relationship termination cascade.")


replacement_period_guards = {
    "trg_guest_replacement_period_insert_authorized",
    "trg_guest_replacement_period_update_integrity",
    "trg_guest_replacement_period_no_delete",
}
existing_replacement_period_guards = {
    row[0] for row in connection.execute(
        "SELECT name FROM sqlite_master WHERE type='trigger' AND name IN (?, ?, ?)",
        tuple(sorted(replacement_period_guards)),
    )
}
if replacement_period_guards - existing_replacement_period_guards:
    print(
        "Missing FULL-period-bound guest replacement counter guards: "
        + ", ".join(sorted(replacement_period_guards - existing_replacement_period_guards)),
        file=sys.stderr,
    )
    sys.exit(1)
print("Validated FULL-period-bound guest replacement counter guards.")\n
replacement_activation_guard = connection.execute(
    "SELECT 1 FROM sqlite_master WHERE type='trigger' "
    "AND name='trg_guest_relationship_invitation_insert'"
).fetchone()
if replacement_activation_guard is None:
    print("Missing guest replacement activation counter guard.", file=sys.stderr)
    sys.exit(1)
print("Validated replacement counter is required before guest relationship activation.")

