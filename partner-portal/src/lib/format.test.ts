import { describe, expect, it } from "vitest";
import { formatMoney, fromMinor, i18nText, percent, splitList, toMinor } from "./format";

describe("money formatting", () => {
  it("shows minor units with the currency and grouping", () => {
    expect(formatMoney(123456, "USD")).toBe("USD 1,234.56");
    expect(formatMoney(5, "ETB")).toBe("ETB 0.05");
    expect(formatMoney(0, "ETB")).toBe("ETB 0.00");
    expect(formatMoney(-2500, "USD")).toBe("-USD 25.00");
    expect(formatMoney(null, "USD")).toBe("-");
    expect(formatMoney(100000000, "ETB")).toBe("ETB 1,000,000.00");
  });

  it("reads typed amounts into minor units", () => {
    expect(toMinor("12", "USD")).toBe(1200);
    expect(toMinor("12.5", "USD")).toBe(1250);
    expect(toMinor("1,234.05", "ETB")).toBe(123405);
    expect(toMinor(" 0.01 ", "USD")).toBe(1);
    expect(toMinor("12.345", "USD")).toBeNull();
    expect(toMinor("-1", "USD")).toBeNull();
    expect(toMinor("abc", "USD")).toBeNull();
    expect(toMinor("", "USD")).toBeNull();
    expect(toMinor(20, "USD")).toBe(2000);
  });

  it("round-trips for inputs", () => {
    expect(fromMinor(1250, "USD")).toBe("12.50");
    expect(fromMinor(null, "USD")).toBe("");
    expect(toMinor(fromMinor(99999, "ETB"), "ETB")).toBe(99999);
  });
});

describe("other helpers", () => {
  it("picks English text first", () => {
    expect(i18nText({ am: "ሀ", en: "A" })).toBe("A");
    expect(i18nText({ am: "ሀ" })).toBe("ሀ");
    expect(i18nText("plain")).toBe("plain");
    expect(i18nText(null)).toBe("");
  });
  it("splits lists on commas and lines", () => {
    expect(splitList("a, b\n c,,\n")).toEqual(["a", "b", "c"]);
  });
  it("percent is safe with zero", () => {
    expect(percent(1, 3)).toBe(33.3);
    expect(percent(1, 0)).toBe(0);
  });
});
