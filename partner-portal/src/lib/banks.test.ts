import { describe, expect, it } from "vitest";
import { accountLabel, listOf } from "../pages/money/PayoutAccountsTab";
import { accountNumberMatches, cleanAccountNumber } from "./banks";

describe("bank account numbers", () => {
  it("the whole number must match the bank's pattern", () => {
    expect(accountNumberMatches("\\d{13}", "1000123456789")).toBe(true);
    expect(accountNumberMatches("^\\d{13}$", "1000123456789")).toBe(true);
    expect(accountNumberMatches("\\d{13}", "10001234567890")).toBe(false);
    expect(accountNumberMatches("\\d{10}|\\d{13}", "1234567890")).toBe(true);
    expect(accountNumberMatches("\\d{13}", "")).toBe(false);
  });
  it("no pattern or a broken one does not block (the server checks again)", () => {
    expect(accountNumberMatches(null, "123")).toBe(true);
    expect(accountNumberMatches("([", "123")).toBe(true);
  });
  it("spaces and dashes are dropped", () => {
    expect(cleanAccountNumber("1000 1234-5678")).toBe("100012345678");
  });
});

describe("payout account helpers", () => {
  it("reads a list or {items}", () => {
    expect(listOf([1, 2])).toEqual([1, 2]);
    expect(listOf({ items: [3] })).toEqual([3]);
    expect(listOf(null)).toEqual([]);
  });
  it("labels accounts", () => {
    expect(accountLabel({ id: "1", currency: "ETB", kind: "BANK", bank: { id: "b", name: { en: "CBE" } }, accountMasked: "****6789", status: "APPROVED", isDefault: false })).toBe("CBE ****6789");
    expect(accountLabel({ id: "2", currency: "USD", kind: "STRIPE", status: "APPROVED", isDefault: true })).toBe("Stripe");
  });
});
