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
}
missing = required - tables
if missing:
    print(f"Missing required tables: {', '.join(sorted(missing))}", file=sys.stderr)
    sys.exit(1)

print(f"Validated {len(MIGRATIONS)} migration(s) and {len(required)} required tables.")
