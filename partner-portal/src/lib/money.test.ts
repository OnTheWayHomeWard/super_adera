import { describe, expect, it } from "vitest";
import { appFeeLines, appFeeText, autoPayoutLine, feePercent, payoutPhrase, thisMonthLines, amountProblem, isUsable, minimumFor, normalizeSummary, totalsByCurrency, usableAccounts, withdrawalBlocker, withdrawalPhrase, withRunningBalance } from "./money";
import type { PayoutAccount } from "./types";

const row = (appId: string | null, currency: "USD" | "ETB", available: number, pending = 0, reserved = 0, nextReleaseAt: string | null = null) => ({ appId, currency, available, pending, reserved, nextReleaseAt });

describe("money summary", () => {
  it("accepts {apps, totals, thisMonth}", () => {
    const s = normalizeSummary({ apps: [row("a", "USD", 100)], totals: [row(null, "USD", 100)], thisMonth: { count: 2, gross: 1, fees: 0, net: 1 }, minWithdrawalMinor: { USD: 3000 } });
    expect(s.apps).toHaveLength(1);
    expect(s.totals[0].available).toBe(100);
    expect(minimumFor(s, "USD")).toBe(3000);
    expect(minimumFor(s, "ETB")).toBe(50000);
  });

  it("computes totals from per-app rows (a bare array too), earliest release date wins", () => {
    const s = normalizeSummary([row("a", "USD", 100, 50, 0, "2026-12-20"), row("b", "USD", 1, 2, 3, "2026-12-18"), row("a", "ETB", 7)]);
    expect(s.totals).toHaveLength(2);
    const usd = s.totals.find((t) => t.currency === "USD")!;
    expect([usd.available, usd.pending, usd.reserved]).toEqual([101, 52, 3]);
    expect(usd.nextReleaseAt).toBe("2026-12-18");
    expect(minimumFor(undefined, "USD")).toBe(2000);
  });

  it("rows without appId in one list are the totals", () => {
    const s = normalizeSummary({ items: [row("a", "USD", 5), row(null, "USD", 5)] });
    expect(s.apps).toHaveLength(1);
    expect(s.totals).toHaveLength(1);
  });

  it("garbage gives an empty summary", () => {
    expect(normalizeSummary(null)).toMatchObject({ apps: [], totals: [] });
    expect(totalsByCurrency([])).toEqual([]);
  });
});

const account = (over: Partial<PayoutAccount>): PayoutAccount => ({ id: "x", currency: "USD", kind: "STRIPE", status: "APPROVED", isDefault: false, ...over });
const now = new Date("2026-12-14T12:00:00Z");

describe("withdrawal checks", () => {
  it("an account is usable once APPROVED and past usableFrom", () => {
    expect(isUsable(account({}), now)).toBe(true);
    expect(isUsable(account({ usableFrom: "2026-12-15T00:00:00Z" }), now)).toBe(false);
    expect(isUsable(account({ usableFrom: "2026-12-13T00:00:00Z" }), now)).toBe(true);
    expect(isUsable(account({ status: "PENDING_APPROVAL" }), now)).toBe(false);
  });

  it("usable accounts of the currency, default first", () => {
    const list = [account({ id: "1" }), account({ id: "2", isDefault: true }), account({ id: "3", currency: "ETB", kind: "BANK" })];
    expect(usableAccounts(list, "USD", now).map((a) => a.id)).toEqual(["2", "1"]);
  });

  it("explains why a withdrawal cannot be asked for", () => {
    expect(withdrawalBlocker("PENDING", [account({})], "USD", now)).toMatch(/KYC/);
    expect(withdrawalBlocker("VERIFIED", [], "ETB", now)).toMatch(/no approved payout account for ETB/);
    expect(withdrawalBlocker("VERIFIED", [account({ usableFrom: "2026-12-16T00:00:00Z" })], "USD", now)).toMatch(/can be used from/);
    expect(withdrawalBlocker("VERIFIED", [account({})], "USD", now)).toBeNull();
  });

  it("checks the amount against the minimum and what is available", () => {
    expect(amountProblem(null, 10000, 2000, "USD")).toMatch(/above 0/);
    expect(amountProblem(1999, 10000, 2000, "USD")).toMatch(/minimum withdrawal is USD 20.00/);
    expect(amountProblem(10001, 10000, 2000, "USD")).toMatch(/Only USD 100.00 is available/);
    expect(amountProblem(10000, 10000, 2000, "USD")).toBeNull();
  });
});

describe("statement running balance", () => {
  it("adds credits, subtracts debits, follows the server's balance when given", () => {
    const lines = withRunningBalance([{ credit: 100 }, { debit: 30 }, { amount: -10 }, { credit: 5, balance: 1000 }, { amount: 1 }], 0);
    expect(lines.map((l) => l.balance)).toEqual([100, 70, 60, 1000, 1001]);
  });
});

describe("this month", () => {
  it("reads payment-service's maps per currency", () => {
    expect(thisMonthLines({ count: 3, gross: { USD: 10 }, fees: {}, net: { USD: 950, ETB: 100 } })).toEqual({ count: 3, perCurrency: [{ currency: "USD", net: 950 }, { currency: "ETB", net: 100 }] });
  });
  it("reads a single currency or a map of currencies", () => {
    expect(thisMonthLines({ count: 1, net: 5 }, "USD")).toEqual({ count: 1, perCurrency: [{ currency: "USD", net: 5 }] });
    expect(thisMonthLines({ USD: { count: 1, net: 5 }, ETB: { count: 2, net: 7 } })).toEqual({ count: 3, perCurrency: [{ currency: "USD", net: 5 }, { currency: "ETB", net: 7 }] });
    expect(thisMonthLines(null)).toEqual({ count: null, perCurrency: [] });
  });
});

describe("Adera's fee per app", () => {
  it("reads the effective fee from the summary", () => {
    const summary = normalizeSummary({
      apps: [{ ...row("a", "USD", 1), feeBps: 450 }, { ...row("a", "ETB", 1), feeBps: 500 }],
      fees: { a: { USD: { card: 450 }, ETB: { card: 500 } }, b: { USD: { card: 500 }, ETB: { card: 500 } } },
    });
    expect(summary.apps[0].feeBps).toBe(450);
    expect(appFeeText(summary, "a")).toBe("ETB 5%, USD 4.5%");
    expect(appFeeText(summary, "a", ["USD"])).toBe("USD 4.5%");
    expect(appFeeText(summary, "b", [])).toBe("ETB 5%, USD 5%");
    expect(appFeeText(summary, "c")).toBeNull();
    expect(appFeeText(undefined, "a")).toBeNull();
  });
  it("falls back to the balance rows when the summary has no fee map", () => {
    const summary = normalizeSummary({ apps: [{ ...row("a", "USD", 1), feeBps: 325 }] });
    expect(summary.fees).toBeUndefined();
    expect(appFeeLines(summary, "a")).toEqual([{ currency: "USD", method: "card", bps: 325 }]);
    expect(normalizeSummary({ apps: [row("a", "USD", 1)] }).apps[0].feeBps).toBeNull();
  });
  it("writes basis points as a percent", () => {
    expect(feePercent(450)).toBe("4.5%");
    expect(feePercent(500)).toBe("5%");
    expect(feePercent(0)).toBe("0%");
    expect(feePercent(null)).toBe("-");
  });
  it("explains automatic payouts", () => {
    const now = new Date("2026-12-14T12:00:00Z");
    const stripe = { id: "a", currency: "USD" as const, kind: "STRIPE" as const, status: "APPROVED", isDefault: true, accountMasked: "****7xQ2", usableFrom: "2026-12-01T00:00:00Z" };
    expect(autoPayoutLine(normalizeSummary({ apps: [], autoPayout: { USD: true } }), [stripe], "USD", "VERIFIED", now)).toBe("USD: paid out automatically to Stripe ****7xQ2.");
    expect(autoPayoutLine(normalizeSummary({ apps: [], autoPayout: { USD: false } }), [stripe], "USD", "VERIFIED", now)).toMatch(/paused/);
    expect(autoPayoutLine(undefined, [], "ETB", "VERIFIED", now)).toMatch(/no approved payout account for ETB/);
    expect(autoPayoutLine(undefined, [stripe], "USD", "PENDING", now)).toMatch(/KYC/);
    expect(autoPayoutLine(undefined, [{ ...stripe, usableFrom: "2026-12-16T00:00:00Z" }], "USD", "VERIFIED", now)).toMatch(/used from/);
    expect(payoutPhrase({ status: "SUCCEEDED", payoutStatus: "PAID", payout: { id: "w", status: "PAID", provider: "stripe", reference: "tr_1", transferred: true } })).toBe("Transferred to Stripe");
    expect(payoutPhrase({ status: "SUCCEEDED", payoutStatus: null, payout: null })).toBe("Not paid out yet (in your balance)");
    expect(payoutPhrase({ status: "SUCCEEDED", payoutStatus: "PENDING_MANUAL", payout: { id: "w", status: "PENDING_MANUAL", provider: "placeholder" } })).toMatch(/Adera/);
    expect(payoutPhrase({ status: "FAILED", payoutStatus: null, payout: null })).toBe("-");
    expect(withdrawalPhrase({ kind: "AUTO", status: "PAID", provider: "stripe", transferred: true, reference: "tr_9" })).toBe("Transferred to Stripe (tr_9)");
    expect(withdrawalPhrase({ kind: "MANUAL", status: "REQUESTED", provider: null, reference: null })).toBe("");
  });
});
