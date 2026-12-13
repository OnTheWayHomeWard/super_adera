import { describe, expect, it } from "vitest";
import { statementLines } from "../pages/money/StatementTab";
import { timelineOf } from "../pages/money/TransactionDetail";

describe("statement", () => {
  it("reads payment-service's ledger lines (changes + balances per account)", () => {
    const st = statementLines({
      opening: { pending: 0, available: 100, reserved: 0, paidOut: 0, total: 100 },
      lines: [
        { at: "1", kind: "PAYMENT_SUCCEEDED", orderRef: "o-1", changes: { pending: 950 }, balances: { pending: 950, available: 100, reserved: 0, paidOut: 0, total: 1050 } },
        { at: "2", kind: "HOLD_RELEASED", changes: { pending: -950, available: 950 }, balances: { pending: 0, available: 1050, reserved: 0, paidOut: 0, total: 1050 } },
      ],
      closing: { pending: 0, available: 1050, reserved: 0, paidOut: 0, total: 1050 },
    });
    expect(st.opening.available).toBe(100);
    expect(st.lines.map((l) => l.balances.available)).toEqual([100, 1050]);
    expect(st.lines[0].reference).toBe("o-1");
    expect(st.closing.total).toBe(1050);
  });
  it("reads a simple list and adds the running balance", () => {
    const a = statementLines([{ at: "1", amount: 500 }, { at: "2", amount: -200 }]);
    expect(a.lines.map((l) => l.balances.available)).toEqual([500, 300]);
    const b = statementLines({ openingBalance: 1000, items: [{ at: "1", credit: 50 }, { at: "2", debit: 25 }] });
    expect(b.opening.available).toBe(1000);
    expect(b.lines.map((l) => l.balances.total)).toEqual([1050, 1025]);
    expect(statementLines(null).lines).toEqual([]);
  });
});

describe("transaction timeline", () => {
  const base = { paymentId: "p", appId: "a", orderRef: "o", currency: "USD" as const, amount: 1, fee: 0, net: 1, status: "SUCCEEDED", createdAt: "2026-12-01T10:00:00Z" };
  it("uses the server's timeline", () => {
    expect(timelineOf({ ...base, timeline: [{ at: "x", type: "SUCCEEDED" }, { at: "y", event: "Webhook", note: "ok" }, { at: "z", type: "AVAILABLE_FROM" }] })).toEqual([
      { at: "x", text: "Succeeded" },
      { at: "y", text: "Webhook - ok" },
      { at: "z", text: "Available from" },
    ]);
  });
  it("builds one from the dates otherwise", () => {
    expect(timelineOf({ ...base, paidAt: "b", availableAt: "c" }).map((e) => e.at)).toEqual(["2026-12-01T10:00:00Z", "b", "c"]);
  });
});
