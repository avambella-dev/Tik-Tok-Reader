/**
 * Canonical server-side feature policy.
 *
 * Callers must derive the plan from verified backend state. Never pass a plan
 * supplied by Android or trust this catalog as a replacement for membership
 * verification. GUEST inherits FULL feature access but cannot invite members.
 */

export const ACCESS_PLANS = ["FREE", "FULL", "GUEST", "CUSTOM"] as const;
export type AccessPlan = (typeof ACCESS_PLANS)[number];

export const PERMISSIONS = [
  "live.connect",
  "live.read_comments",
  "tts.piper",
  "tts.edge",
  "tts.external",
  "panel.statistics",
  "history.view",
  "dj_music.use",
  "automations.use",
  "invitations.manage",
] as const;

export type Permission = (typeof PERMISSIONS)[number];
export type PermissionSet = Readonly<Record<Permission, boolean>>;

/** Canonical catalog hashed into membership_policy_versions.policy_digest. */
export const ACCESS_POLICY_CANONICAL_JSON = JSON.stringify({
  schema: "ttr-access-policy-v1",
  plans: {
    FREE: {
      "live.connect": true,
      "live.read_comments": true,
      "tts.piper": true,
      "tts.edge": true,
      "tts.external": false,
      "panel.statistics": true,
      "history.view": false,
      "dj_music.use": false,
      "automations.use": false,
      "invitations.manage": false,
    },
    FULL: {
      "live.connect": true,
      "live.read_comments": true,
      "tts.piper": true,
      "tts.edge": true,
      "tts.external": true,
      "panel.statistics": true,
      "history.view": true,
      "dj_music.use": true,
      "automations.use": true,
      "invitations.manage": true,
    },
    GUEST: {
      "live.connect": true,
      "live.read_comments": true,
      "tts.piper": true,
      "tts.edge": true,
      "tts.external": true,
      "panel.statistics": true,
      "history.view": true,
      "dj_music.use": true,
      "automations.use": true,
      "invitations.manage": false,
    },
  },
  CUSTOM: { base: "FREE", permissions_source: "membership_permissions" },
});
export const ACCESS_POLICY_DIGEST = "_b9H68pVqQq5C83Y0NYlpv-vkfOqBI4ep9-goGja8U8";

const FREE_PERMISSIONS: PermissionSet = Object.freeze({
  "live.connect": true,
  "live.read_comments": true,
  "tts.piper": true,
  "tts.edge": true,
  "tts.external": false,
  "panel.statistics": true,
  "history.view": false,
  "dj_music.use": false,
  "automations.use": false,
  "invitations.manage": false,
});

const FULL_PERMISSIONS: PermissionSet = Object.freeze({
  "live.connect": true,
  "live.read_comments": true,
  "tts.piper": true,
  "tts.edge": true,
  "tts.external": true,
  "panel.statistics": true,
  "history.view": true,
  "dj_music.use": true,
  "automations.use": true,
  "invitations.manage": true,
});

const GUEST_PERMISSIONS: PermissionSet = Object.freeze({
  ...FULL_PERMISSIONS,
  "invitations.manage": false,
});

export function resolvePermissions(
  verifiedPlan: AccessPlan,
  customPermissions?: Partial<Record<Permission, boolean>>,
): PermissionSet {
  switch (verifiedPlan) {
    case "FREE":
      return FREE_PERMISSIONS;
    case "FULL":
      return FULL_PERMISSIONS;
    case "GUEST":
      return GUEST_PERMISSIONS;
    case "CUSTOM":
      if (!customPermissions) {
        throw new Error("CUSTOM permissions must be loaded from verified backend policy.");
      }
      const merged = { ...FREE_PERMISSIONS, ...customPermissions };
      return Object.freeze(
        Object.fromEntries(
          PERMISSIONS.map((permission) => [permission, merged[permission] === true]),
        ) as Record<Permission, boolean>,
      );
    default: {
      const unreachable: never = verifiedPlan;
      throw new Error(`Unsupported access plan: ${String(unreachable)}`);
    }
  }
}

export function hasPermission(
  permissions: PermissionSet,
  permission: Permission,
): boolean {
  return permissions[permission] === true;
}
