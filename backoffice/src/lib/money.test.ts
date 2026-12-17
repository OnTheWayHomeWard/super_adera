import { describe, expect, it } from "vitest";
import { appFeeBody, appFeesByApp, appPaymentTab, approveText, bpsToPercent, feePercentProblem, feeRows, percentText, formatMinor, formToSettings, majorToMinor, overviewOf, paymentPayoutText, payoutText, paysThroughStripe, percentToBps, settingsToForm, usableFromText } from "./money";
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
    const s: PaymentSettings = { stripeEnabled: true, paymentsKillAll: false, holdDays: 7, feeBps: { USD: { card: 500 }, ETB: { card: 450 } }, minWithdrawalMinor: { USD: 2000, ETB: 50000 }, autoPayout: { USD: true, ETB: false } };
    const f = settingsToForm(s);
    expect(f.autoPayout).toEqual({ USD: true, ETB: false });
    expect(settingsToForm({ ...s, autoPayout: undefined }).autoPayout).toEqual({ USD: true, ETB: true }); // on unless switched off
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
    expect(overviewOf(null)).toEqual({ totals: [], apps: [], payouts: { autoPending: 0, autoPendingManual: 0, autoFailed: 0, manualRequested: 0, manualApproved: 0 } });
    expect(overviewOf({ payouts: { autoFailed: 2, autoPendingManual: 1 } }).payouts).toMatchObject({ autoFailed: 2, autoPendingManual: 1, autoPending: 0 });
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

describe("per-app fees", () => {
  it("writes basis points as a percent", () => {
    expect(percentText(450)).toBe("4.5%");
    expect(percentText(500)).toBe("5%");
    expect(percentText(325)).toBe("3.25%");
    expect(percentText(0)).toBe("0%");
    expect(percentText(null)).toBe("-");
  });
  it("lists every currency and method with the general fee, the app's own and the one used", () => {
    const rows = feeRows({ general: { USD: { card: 500 }, ETB: { card: 500 } }, overrides: { USD: { card: 450 } }, effective: { USD: { card: 450 }, ETB: { card: 500 } } });
    expect(rows.map((r) => [r.currency, r.method, r.generalBps, r.ownBps, r.effectiveBps])).toEqual([
      ["USD", "card", 500, 450, 450],
      ["ETB", "card", 500, null, 500],
    ]);
    expect(feeRows(null).every((r) => r.ownBps === null && r.generalBps === null)).toBe(true);
    // an own fee of 0% is an own fee, not "none"
    expect(feeRows({ general: { USD: { card: 500 } }, overrides: { USD: { card: 0 } }, effective: {} })[0].effectiveBps).toBe(0);
  });
  it("checks a fee in percent before it is sent", () => {
    expect(feePercentProblem(4.5)).toBeNull();
    expect(feePercentProblem(0)).toBeNull();
    expect(feePercentProblem(50)).toBeNull();
    expect(feePercentProblem(4.25)).toBeNull();
    expect(feePercentProblem(null)).toMatch(/Enter/);
    expect(feePercentProblem(50.01)).toMatch(/0% to 50%/);
    expect(feePercentProblem(-1)).toMatch(/0% to 50%/);
    expect(feePercentProblem(4.125)).toMatch(/two decimals/);
    expect(appFeeBody("USD", "card", 4.5)).toEqual({ feeBps: { USD: { card: 450 } } });
    expect(appFeeBody("ETB", "card", 0.07)).toEqual({ feeBps: { ETB: { card: 7 } } });
  });
  it("groups the apps with their own fee and links to the app's Payment tab", () => {
    const grouped = appFeesByApp([
      { appId: "a1", currency: "ETB", method: "card", feeBps: 300, updatedAt: "2026-12-01T00:00:00Z", updatedBy: null },
      { appId: "a1", currency: "USD", method: "card", feeBps: 450, updatedAt: "2026-12-02T00:00:00Z", updatedBy: null },
      { appId: "a2", currency: "USD", method: "card", feeBps: 0, updatedAt: "2026-12-03T00:00:00Z", updatedBy: null },
    ]);
    expect(grouped).toEqual([
      { appId: "a1", fees: "ETB card 3%, USD card 4.5%", updatedAt: "2026-12-02T00:00:00Z" },
      { appId: "a2", fees: "USD card 0%", updatedAt: "2026-12-03T00:00:00Z" },
    ]);
    expect(appFeesByApp(undefined)).toEqual([]);
    expect(appPaymentTab("a1")).toBe("/apps/a1?tab=payment");
  });
  it("says where an automatic payout stands", () => {
    const base = { kind: "AUTO" as const, currency: "USD" as const, failureReason: null, nextAttemptAt: null };
    expect(payoutText({ ...base, status: "PAID", provider: "stripe", reference: "tr_1" })).toBe("Transferred to Stripe tr_1");
    expect(payoutText({ ...base, currency: "ETB", status: "PAID", provider: "placeholder", reference: "FT1" })).toBe("Paid (reference FT1)");
    expect(payoutText({ ...base, currency: "ETB", status: "PENDING_MANUAL", provider: "placeholder", reference: null })).toContain("pay by hand");
    expect(payoutText({ ...base, status: "FAILED", provider: "stripe", reference: null, failureReason: "balance_insufficient: x", nextAttemptAt: "2026-12-17T12:00:00Z" })).toBe(
      "Failed: balance_insufficient: x (tried again automatically)",
    );
    expect(payoutText({ ...base, status: "FAILED", provider: "stripe", reference: null, failureReason: "x" })).toContain("press Retry");
    expect(paymentPayoutText({ status: "SUCCEEDED", currency: "USD", payoutStatus: null, payout: null })).toBe("Not paid out yet (in the app's balance)");
    expect(paymentPayoutText({ status: "SUCCEEDED", currency: "USD", payoutStatus: "PAID", payout: { id: "w", status: "PAID", provider: "stripe", amount: 950, reference: "tr_9", paidAt: null, failureReason: null, transferred: true } })).toBe(
      "Transferred to Stripe tr_9",
    );
    expect(paymentPayoutText({ status: "FAILED", currency: "USD", payoutStatus: null, payout: null })).toBe("-");
  });
});
