import { describe, expect, it } from "vitest";
import { approveText, bpsToPercent, formatMinor, formToSettings, majorToMinor, overviewOf, paysThroughStripe, percentToBps, settingsToForm, usableFromText } from "./money";
import type { PaymentSettings } from "./types";

describe("money helpers", () => {
  it("formats minor units", () => {
    expect(formatMinor(123456, "USD")).toBe("1,234.56 USD");
    expect(formatMinor(5, "ETB")).toBe("0.05 ETB");
    expect(formatMinor(0)).toBe("0.00");
    expect(formatMinor(null, "USD")).toBe("-");
  });
  it("converts between major and minor units and percent and basis points", () => {
    expect(majorToMinor("12.5")).toBe(1250);
    expect(majorToMinor(20)).toBe(2000);
    expect(majorToMinor("1,000.10")).toBe(100010);
    expect(majorToMinor("")).toBeNull();
    expect(majorToMinor("abc")).toBeNull();
    expect(bpsToPercent(500)).toBe(5);
    expect(percentToBps(2.75)).toBe(275);
    expect(percentToBps(null)).toBeNull();
  });
  it("round-trips payment settings; only a super admin changes the stop-all switch", () => {
    const s: PaymentSettings = { stripeEnabled: true, paymentsKillAll: false, holdDays: 7, feeBps: { USD: { card: 500 }, ETB: { card: 450 } }, minWithdrawalMinor: { USD: 2000, ETB: 50000 } };
    const f = settingsToForm(s);
    expect(f.fee.ETB?.card).toBe(4.5);
    expect(f.minWithdrawal.ETB).toBe(500);
    expect(formToSettings(f, s, false)).toEqual(s);
    expect(formToSettings({ ...f, paymentsKillAll: true }, s, false).paymentsKillAll).toBe(false);
    expect(formToSettings({ ...f, paymentsKillAll: true }, s, true).paymentsKillAll).toBe(true);
  });
  it("says what approving a withdrawal does", () => {
    const usd = { currency: "USD" as const, amount: 5000, payoutAccount: { kind: "STRIPE" } as never };
    const etb = { currency: "ETB" as const, amount: 60000, payoutAccount: { kind: "BANK" } as never };
    expect(paysThroughStripe(usd)).toBe(true);
    expect(paysThroughStripe(etb)).toBe(false);
    expect(approveText(usd)).toContain("pays 50.00 USD through Stripe now");
    expect(approveText(etb)).toContain("Mark paid");
  });
  it("says when a payout account can be used", () => {
    const now = new Date("2026-12-14T10:00:00Z");
    expect(usableFromText({ usableFrom: "2026-12-16T10:00:00Z", status: "APPROVED" }, now)).toMatch(/\(in 48 h\)$/);
    expect(usableFromText({ usableFrom: "2026-12-13T10:00:00Z", status: "APPROVED" }, now)).toMatch(/^usable since /);
    expect(usableFromText({ usableFrom: null, status: "PENDING_APPROVAL" }, now)).toContain("48 h");
  });
  it("reads the overview as a list or keyed by currency", () => {
    const keyed = overviewOf({ totals: { USD: { gross: 1000, fees: 50, net: 950, pending: 950, available: 0, reserved: 0, paidOut: 0 } }, apps: [{ appId: "a1", currency: "USD", lifetimeGross: 1000 }] });
    expect(keyed.totals[0]).toMatchObject({ currency: "USD", gross: 1000, fees: 50 });
    expect(keyed.apps[0]).toMatchObject({ appId: "a1", gross: 1000, net: 0 });
    expect(overviewOf({ totals: [{ currency: "ETB", lifetimeNet: 7 }] }).totals[0]).toMatchObject({ currency: "ETB", net: 7 });
    expect(overviewOf(null)).toEqual({ totals: [], apps: [] });
  });
});

describe("bank account number rules", async () => {
  const { accountNumberMatches, patternProblem } = await import("./money");
  it("checks the rule and a sample number", () => {
    expect(patternProblem("^1000\\d{9}$")).toBeNull();
    expect(patternProblem("")).toBeNull();
    expect(patternProblem("([0-9")).toBe("Not a valid regular expression.");
    expect(accountNumberMatches("^1000\\d{9}$", "1000123456789")).toBe(true);
    expect(accountNumberMatches("1000\\d{9}", "x1000123456789")).toBe(false);
    expect(accountNumberMatches("\\d{13}", "123")).toBe(false);
    expect(accountNumberMatches(null, "anything")).toBe(true);
  });
});
