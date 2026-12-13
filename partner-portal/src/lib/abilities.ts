import type { AppRole, Me } from "./types";

/**
 * What a member may do, per mini app. The server enforces it; the portal only hides what a role cannot do.
 * /me sends abilities per app; when it does not, they are derived from the app role with the contract's table.
 */
export type Ability = "config.read" | "requests.write" | "money.read" | "withdrawals.write" | "payouts.manage";

export const ROLE_ABILITIES: Record<AppRole, Ability[]> = {
  OWNER: ["config.read", "requests.write", "money.read", "withdrawals.write", "payouts.manage"],
  MANAGER: ["config.read", "requests.write", "money.read"],
  DEVELOPER: ["config.read", "requests.write"],
  FINANCE: ["config.read", "money.read", "withdrawals.write"],
  VIEWER: ["config.read", "money.read"],
};

/** Names the server might use for the same thing (kept tolerant so a small naming difference does not hide screens). */
const ALIASES: Record<string, Ability> = {
  "app.read": "config.read",
  "config.read": "config.read",
  "requests.write": "requests.write",
  "requests.create": "requests.write",
  "request.write": "requests.write",
  "money.read": "money.read",
  "withdrawals.write": "withdrawals.write",
  "withdrawals.request": "withdrawals.write",
  "withdrawal.write": "withdrawals.write",
  "payouts.manage": "payouts.manage",
  "payout_accounts.manage": "payouts.manage",
  "payout-accounts.manage": "payouts.manage",
};

export function isOwner(me: Me | null | undefined): boolean {
  return me?.member.role === "OWNER";
}

export function abilitiesFor(me: Me | null | undefined, appId: string): Set<Ability> {
  if (!me) return new Set();
  const app = me.apps.find((a) => a.appId === appId);
  const listed = me.abilities?.[appId];
  if (listed) {
    return new Set(listed.map((name) => ALIASES[name]).filter((a): a is Ability => Boolean(a)));
  }
  if (isOwner(me)) return new Set(ROLE_ABILITIES.OWNER);
  if (!app) return new Set();
  return new Set(ROLE_ABILITIES[app.role] ?? []);
}

export function can(me: Me | null | undefined, appId: string, ability: Ability): boolean {
  return abilitiesFor(me, appId).has(ability);
}

/** The apps on which the member has this ability. */
export function appsWith(me: Me | null | undefined, ability: Ability): string[] {
  if (!me) return [];
  return me.apps.filter((a) => can(me, a.appId, ability)).map((a) => a.appId);
}

export function canAnywhere(me: Me | null | undefined, ability: Ability): boolean {
  return appsWith(me, ability).length > 0;
}

/** Company-level things: team, company contact details, KYC uploads, payout accounts, the activity log. */
export function canManageCompany(me: Me | null | undefined): boolean {
  return isOwner(me);
}

/** The company is suspended: everything is read-only (the server refuses writes too). */
export function isSuspended(me: Me | null | undefined): boolean {
  return me?.partner.status === "SUSPENDED";
}
