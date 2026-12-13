import { describe, expect, it } from "vitest";
import { statementLines } from "../pages/money/StatementTab";
import { timelineOf } from "../pages/money/TransactionDetail";

describe("statement", () => {
  it("reads a list or {items, openingBalance} and adds the running balance", () => {
    const a = statementLines([{ at: "1", amount: 500 }, { at: "2", amount: -200 }]);
    expect(a.lines.map((l) => l.balance)).toEqual([500, 300]);
    const b = statementLines({ openingBalance: 1000, items: [{ at: "1", credit: 50 }, { at: "2", debit: 25 }] });
    expect(b.opening).toBe(1000);
    expect(b.lines.map((l) => l.balance)).toEqual([1050, 1025]);
    expect(statementLines(null).lines).toEqual([]);
  });
});

describe("transaction timeline", () => {
  const base = { paymentId: "p", appId: "a", orderRef: "o", currency: "USD" as const, amount: 1, fee: 0, net: 1, status: "SUCCEEDED", createdAt: "2026-12-01T10:00:00Z" };
  it("uses the server's timeline", () => {
    expect(timelineOf({ ...base, timeline: [{ at: "x", status: "SUCCEEDED" }, { at: "y", event: "Webhook", note: "ok" }] })).toEqual([
      { at: "x", text: "Succeeded" },
      { at: "y", text: "Webhook - ok" },
    ]);
  });
  it("builds one from the dates otherwise", () => {
    expect(timelineOf({ ...base, paidAt: "b", availableAt: "c" }).map((e) => e.at)).toEqual(["2026-12-01T10:00:00Z", "b", "c"]);
  });
});
