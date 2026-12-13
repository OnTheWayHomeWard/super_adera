import { describe, expect, it } from "vitest";
import { buildPayload, httpsProblem, isIpOrCidr, limitValue, newRequestLink, originProblem, payloadSummary, purposeProblem } from "./requests";

describe("field checks", () => {
  it("https URLs (http only for localhost)", () => {
    expect(httpsProblem("https://app.example.com/start")).toBeNull();
    expect(httpsProblem("http://localhost:5173/")).toBeNull();
    expect(httpsProblem("http://example.com")).not.toBeNull();
    expect(httpsProblem("https://user:pw@example.com")).not.toBeNull();
    expect(httpsProblem("not a url")).not.toBeNull();
    expect(httpsProblem("")).toBeNull();
  });
  it("origins have no path", () => {
    expect(originProblem("https://app.example.com")).toBeNull();
    expect(originProblem("https://app.example.com:8443")).toBeNull();
    expect(originProblem("https://app.example.com/x")).not.toBeNull();
    expect(originProblem("https://app.example.com/")).not.toBeNull();
  });
  it("IP addresses and ranges", () => {
    for (const ok of ["203.0.113.10", "198.51.100.0/24", "0.0.0.0/0", "2001:db8::1", "2001:db8::/32", "::1", "::ffff:192.0.2.1", "1:2:3:4:5:6:7:8"]) expect(isIpOrCidr(ok), ok).toBe(true);
    for (const bad of ["256.1.1.1", "1.2.3", "10.0.0.0/33", "2001:db8::/129", "1::2::3", "abc", "1.2.3.4/x", "1:2:3:4:5:6:7:8:9", "01.2.3.4", ""]) expect(isIpOrCidr(bad), bad).toBe(false);
  });
  it("purpose text length", () => {
    expect(purposeProblem("", true)).toBe("Required");
    expect(purposeProblem("", false)).toBeNull();
    expect(purposeProblem("abcd", false)).toMatch(/5 to 200/);
    expect(purposeProblem("x".repeat(201), true)).toMatch(/5 to 200/);
  });
  it("limit numbers: empty is unlimited, words are invalid", () => {
    expect(limitValue("")).toBeNull();
    expect(limitValue("0")).toBe(0);
    expect(limitValue("12")).toBe(12);
    expect(limitValue("1.5")).toBeNaN();
    expect(limitValue("-1")).toBeNaN();
  });
});

describe("request payloads", () => {
  it("capability grant needs a capability and an English purpose", () => {
    expect(buildPayload("CAPABILITY_GRANT", {}).errors).toMatchObject({ capability: "Required", purposeEn: "Required" });
    const ok = buildPayload("CAPABILITY_GRANT", { capability: "location.coarse", purposeEn: "Show shops near you.", purposeAm: "", purposeOm: " Gabaa " });
    expect(ok.errors).toEqual({});
    expect(ok.payload).toEqual({ capability: "location.coarse", purpose: { en: "Show shops near you.", om: "Gabaa" } });
  });

  it("notification limits: empty = null (unlimited)", () => {
    const b = buildPayload("NOTIFICATION_LIMITS", { channel: "SMS", maxPerUserPerDay: "2", maxPerDay: "", maxDistinctUsersPerDay: "0", maxTotal: "x" });
    expect(b.errors).toEqual({ maxTotal: "Use a whole number, 0 or more" });
    expect(b.payload).toMatchObject({ channel: "SMS", maxPerUserPerDay: 2, maxPerDay: null, maxDistinctUsersPerDay: 0 });
  });

  it("activity settings: ranges and https URLs; never the kill switch", () => {
    const b = buildPayload("ACTIVITY_SETTINGS", { enabled: true, allowedTypes: ["info"], maxCards: "11", maxHours: "24", minRefreshSeconds: "", feedUrl: "http://x.com", answerUrl: "" });
    expect(b.errors).toEqual({ maxCards: "Use a whole number from 1 to 10", feedUrl: expect.stringMatching(/https/) });
    expect(b.payload).not.toHaveProperty("killed");
    expect(b.payload).not.toHaveProperty("minRefreshSeconds");
    expect(b.payload.answerUrl).toBeNull();
  });

  it("payment settings: amounts in minor units, min <= max, at least one currency", () => {
    expect(buildPayload("PAYMENT_SETTINGS", { allowedCurrencies: [] }).errors.allowedCurrencies).toBeDefined();
    const b = buildPayload("PAYMENT_SETTINGS", { allowedCurrencies: ["ETB"], minAmount: "10", maxAmount: "5000.50" });
    expect(b.errors).toEqual({});
    expect(b.payload).toEqual({ allowedCurrencies: ["ETB"], minAmountMinor: 1000, maxAmountMinor: 500050 });
    expect(buildPayload("PAYMENT_SETTINGS", { allowedCurrencies: ["USD"], minAmount: "10", maxAmount: "5" }).errors.maxAmount).toMatch(/minimum/);
    expect(buildPayload("PAYMENT_SETTINGS", { allowedCurrencies: ["USD"], minAmount: "1.234" }).errors.minAmount).toBeDefined();
  });

  it("URLs: only what is filled in, at least one", () => {
    expect(buildPayload("APP_URLS", {}).errors.entryUrl).toMatch(/at least one/);
    const b = buildPayload("APP_URLS", { callbackUrl: "https://api.example.com/cb", allowedOrigins: "https://a.example.com\nhttps://b.example.com" });
    expect(b.errors).toEqual({});
    expect(b.payload).toEqual({ callbackUrl: "https://api.example.com/cb", allowedOrigins: ["https://a.example.com", "https://b.example.com"] });
    expect(buildPayload("APP_URLS", { allowedOrigins: "https://a.example.com/path" }).errors.allowedOrigins).toMatch(/a.example.com\/path/);
  });

  it("IPs: one per line, each checked", () => {
    expect(buildPayload("APP_IPS", { allowedIps: "" }).errors.allowedIps).toBe("Required");
    expect(buildPayload("APP_IPS", { allowedIps: "1.2.3.4\nnope" }).errors.allowedIps).toMatch(/nope/);
    expect(buildPayload("APP_IPS", { allowedIps: "1.2.3.4\n10.0.0.0/8" }).payload).toEqual({ allowedIps: ["1.2.3.4", "10.0.0.0/8"] });
  });

  it("listing and status", () => {
    expect(buildPayload("LISTING", {}).errors.nameEn).toBeDefined();
    const current = { name: { en: "Shop", am: "ሱቅ" }, description: { en: "Old" }, category: "shopping" };
    const same = { nameEn: "Shop", nameAm: "ሱቅ", descriptionEn: "Old", category: "shopping" };
    expect(buildPayload("LISTING", same, current).errors.nameEn).toMatch(/at least one/);
    expect(buildPayload("LISTING", { ...same, descriptionEn: "New text", descriptionOm: "Haaraa" }, current).payload).toEqual({ description: { en: "New text", om: "Haaraa" } });
    expect(buildPayload("LISTING", { ...same, nameEn: "" , nameAm: "ሱቅ" }, current).errors.nameEn).toBe("Required");
    expect(buildPayload("LISTING", { ...same, category: "" }, current).payload).toEqual({ category: null });
    expect(buildPayload("LISTING", { nameEn: "x".repeat(101) }).errors.nameEn).toMatch(/100/);
    expect(buildPayload("STATUS", { target: "KILLED" }).errors.target).toBeDefined();
    expect(buildPayload("STATUS", { target: "PAUSED" }).payload).toEqual({ target: "PAUSED" });
  });

  it("summaries and links", () => {
    expect(payloadSummary("CAPABILITY_GRANT", { capability: "notify.sms" })).toBe("notify.sms");
    expect(payloadSummary("APP_IPS", { allowedIps: ["a", "b"] })).toBe("2 IP(s)");
    expect(payloadSummary("STATUS", null)).toBe("");
    expect(newRequestLink("app1", "CAPABILITY_GRANT", { capability: "pay.request" })).toBe("/requests/new?appId=app1&type=CAPABILITY_GRANT&capability=pay.request");
  });
});
