import { describe, expect, it } from "vitest";
import { summariseAudit } from "./auditSummary";

describe("audit details", () => {
  it("shows limits in words, null as unlimited", () => {
    expect(summariseAudit("limit.set", { channel: "SMS", maxPerUserPerDay: 3, maxPerDay: 100, maxDistinctUsersPerDay: null, maxTotal: 1000 })).toBe(
      "SMS: per user per day 3, per day 100, distinct users per day unlimited, total 1000",
    );
  });
  it("shows payment settings in words", () => {
    expect(summariseAudit("payment.set", { currencies: ["ETB", "USD"], allowHold: true, minAmountMinor: 100, maxAmountMinor: null })).toBe(
      "currencies ETB, USD, hold allowed, amount 100 to no maximum",
    );
  });
  it("shows a capability change with the purpose users will read and what it replaced", () => {
    expect(
      summariseAudit("capability.set", { capability: "location.fine", state: "GRANTED", purpose: { en: "Find the closest driver." }, previousState: "GRANTED", previousPurpose: { en: "Find a driver near you." } }),
    ).toBe('location.fine: GRANTED, purpose "Find the closest driver." (was GRANTED, "Find a driver near you.")');
    expect(summariseAudit("capability.set", { capability: "notify.sms", state: "GRANTED", purpose: {}, previousState: null, previousPurpose: null })).toBe("notify.sms: GRANTED, no purpose text (new)");
    // entries written before the purpose was recorded still read well
    expect(summariseAudit("capability.set", { capability: "notify.sms", state: "SUSPENDED" })).toBe("notify.sms: SUSPENDED");
  });
  it("shows activity settings in words", () => {
    expect(
      summariseAudit("activities.set", { enabled: true, allowedTypes: ["yes_no", "dropdown"], maxCards: 3, maxHours: 24, minRefreshSeconds: 120, maxCardBytes: 4096, feedUrl: "https://x.example/feed" }),
    ).toBe("on, types yes_no, dropdown, max 3 cards, 24 hours, refresh at least 120 s, 4096 bytes per card");
    expect(summariseAudit("activities.set", { enabled: false, allowedTypes: [], maxCards: 1, maxHours: 1, minRefreshSeconds: 30, maxCardBytes: 512 })).toBe(
      "off, types none, max 1 cards, 1 hours, refresh at least 30 s, 512 bytes per card",
    );
  });
  it("shows the activity kill switches with their reason", () => {
    expect(summariseAudit("activities.kill", { reason: "misleading payment request" })).toBe('killed: "misleading payment request"');
    expect(summariseAudit("activities.unkill", { reason: "fixed, reviewed" })).toBe('back on: "fixed, reviewed"');
    expect(summariseAudit("activities.unkill", {})).toBe("back on: no reason given");
    expect(summariseAudit("activities.global_kill", { killAll: true, reason: "incident 42" })).toBe('all activities stopped: "incident 42"');
    expect(summariseAudit("activities.global_kill", { killAll: false, reason: "over" })).toBe('all activities back on: "over"');
  });
  it("falls back to key=value and shortens long text", () => {
    expect(summariseAudit("app.status", { from: "DRAFT", to: "LIVE" })).toBe("from=DRAFT to=LIVE");
    expect(summariseAudit("x", { a: "y".repeat(200) }).endsWith("...")).toBe(true);
  });
});
