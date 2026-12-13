import { describe, expect, it } from "vitest";
import { abilitiesFor, appsWith, can, canAnywhere, canManageCompany, isOwner, ROLE_ABILITIES } from "./abilities";
import type { AppRole, Me } from "./types";

function me(role: "OWNER" | "MEMBER", apps: [string, AppRole][], abilities?: Record<string, string[]>): Me {
  return {
    member: { id: "m", name: "N", email: "n@x.co", role },
    partner: { id: "p", company: { legalName: "Co" }, status: "ACTIVE", kycStatus: "PENDING" },
    apps: apps.map(([appId, r]) => ({ appId, slug: appId, name: appId, status: "LIVE", role: r })),
    abilities,
  };
}

describe("role abilities (contract table)", () => {
  it("matches the contract per role", () => {
    expect(ROLE_ABILITIES.MANAGER).toEqual(["config.read", "requests.write", "money.read"]);
    expect(ROLE_ABILITIES.DEVELOPER).not.toContain("money.read");
    expect(ROLE_ABILITIES.FINANCE).toContain("withdrawals.write");
    expect(ROLE_ABILITIES.FINANCE).not.toContain("requests.write");
    expect(ROLE_ABILITIES.VIEWER).toEqual(["config.read", "money.read"]);
    expect(ROLE_ABILITIES.OWNER).toContain("payouts.manage");
  });

  it("derives abilities from the app role when /me sends none", () => {
    const m = me("MEMBER", [["a1", "DEVELOPER"], ["a2", "FINANCE"]]);
    expect(can(m, "a1", "requests.write")).toBe(true);
    expect(can(m, "a1", "money.read")).toBe(false);
    expect(can(m, "a2", "withdrawals.write")).toBe(true);
    expect(can(m, "a3", "config.read")).toBe(false);
    expect(appsWith(m, "money.read")).toEqual(["a2"]);
    expect(canAnywhere(m, "payouts.manage")).toBe(false);
  });

  it("uses the server's list when present (and understands a few name variants)", () => {
    const m = me("MEMBER", [["a1", "VIEWER"]], { a1: ["config.read", "requests.create", "unknown.thing"] });
    expect([...abilitiesFor(m, "a1")].sort()).toEqual(["config.read", "requests.write"]);
    expect(can(m, "a1", "money.read")).toBe(false);
  });

  it("an owner can do everything on every app, and manage the company", () => {
    const m = me("OWNER", [["a1", "OWNER"]]);
    expect(can(m, "a1", "payouts.manage")).toBe(true);
    expect(isOwner(m)).toBe(true);
    expect(canManageCompany(m)).toBe(true);
    expect(canManageCompany(me("MEMBER", [["a1", "MANAGER"]]))).toBe(false);
  });

  it("no member, no abilities", () => {
    expect(abilitiesFor(null, "a").size).toBe(0);
    expect(appsWith(undefined, "config.read")).toEqual([]);
  });
});
