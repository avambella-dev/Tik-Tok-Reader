#!/usr/bin/env python3
"""Validate D1-compatible SQL migrations against an in-memory SQLite database."""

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
    "auth_sessions",
    "invitations",
    "guest_relationships",
    "guest_replacement_periods",
    "recovery_codes",
    "provider_events",
    "audit_events",
    "admin_role_assignments",
    "admin_action_approvals",
    "security_incidents",
    "oauth_transactions",
    "oauth_rate_limits",
}
missing = required - tables
if missing:
    print(f"Missing required tables: {', '.join(sorted(missing))}", file=sys.stderr)
    sys.exit(1)

print(f"Validated {len(MIGRATIONS)} migration(s) and {len(required)} required tables.")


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


insert_account("acct-owner", "TTR-OWNER01")
insert_account("acct-guest-a", "TTR-GUEST001")
insert_account("acct-guest-b", "TTR-GUEST002")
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

connection.execute(
    """INSERT INTO guest_relationships
       (id, principal_account_id, guest_account_id, status, activated_at)
       VALUES ('guest-rel-1', 'acct-owner', 'acct-guest-a', 'ACTIVE', 1)"""
)
expect_constraint_failure(
    "principal cannot have two active guests",
    """INSERT INTO guest_relationships
       (id, principal_account_id, guest_account_id, status, activated_at)
       VALUES ('guest-rel-2', 'acct-owner', 'acct-guest-b', 'ACTIVE', 1)""",
)
expect_constraint_failure(
    "guest cannot belong to two active principals",
    """INSERT INTO guest_relationships
       (id, principal_account_id, guest_account_id, status, activated_at)
       VALUES ('guest-rel-3', 'acct-principal-b', 'acct-guest-a', 'ACTIVE', 1)""",
)

connection.execute(
    """INSERT INTO invitations
       (id, principal_account_id, invitee_ttr_id, token_hash, status, created_at, expires_at)
       VALUES ('invite-1', 'acct-owner', 'TTR-GUEST002', 'hash-1', 'PENDING', 1, 2)"""
)
expect_constraint_failure(
    "principal cannot have two pending invitations",
    """INSERT INTO invitations
       (id, principal_account_id, invitee_ttr_id, token_hash, status, created_at, expires_at)
       VALUES ('invite-2', 'acct-owner', 'TTR-OTHER001', 'hash-2', 'PENDING', 1, 2)""",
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

print("All migration constraint behavior checks passed.")
