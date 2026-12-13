import { describe, expect, it } from "vitest";
import { appsTakenByOthers, badgeCount, companyBody, companyPatch, cursorPage, describeRequest, newPartnerBody, partnerAppName, partnerName, requestTypeLabel, valueText } from "./partners";
import type { AppDetail } from "./types";

const detail = {
  app: { id: "a1", slug: "ride", name: { en: "Ride" }, description: { en: "Rides" }, categories: ["transport"], entryUrl: "https://ride.example/app", allowedOrigins: ["https://ride.example"], status: "LIVE" },
  capabilities: [{ capability: "location.fine", state: "GRANTED", purpose: { en: "Find a driver near you." }, updatedAt: "" }],
  payment: { allowedCurrencies: ["ETB"], allowHold: false, minAmountMinor: 100, maxAmountMinor: null },
  notificationLimits: [{ channel: "SMS", maxPerUserPerDay: 3, maxPerDay: 100, maxDistinctUsersPerDay: null, maxTotal: 1000 }],
  environments: [
    { environment: "DEV", allowedCidrs: ["10.0.0.0/8"], callbackUrl: null },
    { environment: "PROD", allowedCidrs: ["203.0.113.4/32"], callbackUrl: "https://ride.example/cb" },
  ],
  keys: [],
} as unknown as AppDetail;

describe("partner helpers", () => {
  it("reads cursor pages and bare arrays", () => {
    expect(cursorPage({ items: [1, 2], nextCursor: "c2" })).toEqual({ items: [1, 2], nextCursor: "c2" });
    expect(cursorPage({ items: [1], nextCursor: null })).toEqual({ items: [1], nextCursor: null });
    expect(cursorPage([3])).toEqual({ items: [3], nextCursor: null });
    expect(cursorPage(null)).toEqual({ items: [], nextCursor: null });
  });
  it("names the company by trade name, then legal name", () => {
    expect(partnerName({ company: { legalName: "Ride Fix PLC", tradeName: "RideFix" } })).toBe("RideFix");
    expect(partnerName({ company: { legalName: "Ride Fix PLC", tradeName: " " } })).toBe("Ride Fix PLC");
    expect(partnerName(null)).toBe("-");
    expect(partnerAppName({ appId: "a1", slug: "ride", name: { en: "Ride" } })).toBe("Ride (ride)");
    expect(partnerAppName({ appId: "a1", slug: "ride", name: "ride" })).toBe("ride");
  });
  it("builds the new partner body without empty fields", () => {
    expect(
      newPartnerBody({ legalName: " Ride Fix PLC ", tradeName: "", country: "et", email: "Info@RideFix.ET", ownerName: "Abebe", ownerEmail: " Abebe@RideFix.et ", ownerPhone: "", ownerTitle: "CEO" }),
    ).toEqual({ company: { legalName: "Ride Fix PLC", country: "ET", email: "info@ridefix.et" }, owner: { name: "Abebe", email: "abebe@ridefix.et", title: "CEO" } });
    expect(companyBody({ website: "https://x.et", address: null })).toEqual({ website: "https://x.et" });
    // an edit sends only what changed, and an emptied field as null
    expect(companyPatch({ legalName: "Ride Fix PLC", country: "et", website: "", phone: "+251911" }, { legalName: "Ride Fix PLC", country: "ET", website: "https://x.et", phone: null })).toEqual({
      website: null,
      phone: "+251911",
    });
  });
  it("says values in words", () => {
    expect(valueText(null)).toBe("(none)");
    expect(valueText([])).toBe("(none)");
    expect(valueText(["a", "b"])).toBe("a, b");
    expect(valueText(true)).toBe("on");
    expect(valueText({ en: "Hi", am: "" })).toBe("en: Hi");
    expect(requestTypeLabel("APP_IPS")).toBe("Allowed server IPs");
    expect(requestTypeLabel("NEW_THING")).toBe("NEW_THING");
  });
  it("menu badge and app ownership", () => {
    expect(badgeCount(0, false)).toBeNull();
    expect(badgeCount(3, false)).toBe("3");
    expect(badgeCount(3, true)).toBe("9+");
    expect(badgeCount(12, false)).toBe("9+");
    expect([...appsTakenByOthers([{ id: "p1", apps: [{ appId: "a1", slug: "", name: "" }] }, { id: "p2", apps: [{ appId: "a2", slug: "", name: "" }] }], "p1")]).toEqual(["a2"]);
  });
});

describe("change requests in readable form", () => {
  it("a capability grant shows the purpose and the current state", () => {
    const d = describeRequest({ type: "CAPABILITY_GRANT", payload: { capability: "pay.request", purpose: { en: "Pay for rides.", am: "ክፍያ" } } }, { detail, capabilityLabel: { "pay.request": "Ask for payments" } });
    expect(d.title).toBe("Grant a capability: Ask for payments (pay.request)");
    expect(d.purpose).toEqual({ en: "Pay for rides.", am: "ክፍያ" });
    expect(d.changes[0]).toEqual({ label: "State", before: "not granted", after: "GRANTED", changed: true });
    expect(d.changes[1]).toMatchObject({ before: "(none)", after: "Pay for rides." });
  });
  it("a capability removal", () => {
    const d = describeRequest({ type: "CAPABILITY_REVOKE", payload: { capability: "location.fine" } }, { detail });
    expect(d.changes).toEqual([{ label: "State", before: "GRANTED", after: "not granted", changed: true }]);
  });
  it("limits before and after, only the fields asked for", () => {
    const d = describeRequest({ type: "NOTIFICATION_LIMITS", payload: { channel: "SMS", maxPerDay: 200, maxTotal: null } }, { detail });
    expect(d.title).toBe("Notification limits: SMS");
    expect(d.changes).toEqual([
      { label: "Per day", before: "100", after: "200", changed: true },
      { label: "Total", before: "1000", after: "unlimited", changed: true },
    ]);
  });
  it("payment settings, URLs, IPs, listing and status against the current app", () => {
    expect(describeRequest({ type: "PAYMENT_SETTINGS", payload: { allowedCurrencies: ["ETB", "USD"], minAmountMinor: 100, maxAmountMinor: 500000 } }, { detail }).changes).toEqual([
      { label: "Currencies", before: "ETB", after: "ETB, USD", changed: true },
      { label: "Minimum amount (minor units)", before: "100", after: "100", changed: false },
      { label: "Maximum amount (minor units)", before: "(none)", after: "500000", changed: true },
    ]);
    const urls = describeRequest({ type: "APP_URLS", payload: { entryUrl: "https://ride.example/v2", callbackUrl: "https://ride.example/cb2" } }, { detail });
    expect(urls.changes[0]).toMatchObject({ before: "https://ride.example/app", after: "https://ride.example/v2" });
    expect(urls.changes[1]).toMatchObject({ label: "Callback URL", before: "DEV: (none); PROD: https://ride.example/cb" });
    expect(describeRequest({ type: "APP_IPS", payload: { environment: "PROD", allowedIps: ["203.0.113.5/32"] } }, { detail }).changes[0]).toMatchObject({ before: "203.0.113.4/32", after: "203.0.113.5/32" });
    expect(describeRequest({ type: "LISTING", payload: { name: { en: "Ride Plus" } } }, { detail }).changes).toEqual([{ label: "Name", before: "en: Ride", after: "en: Ride Plus", changed: true }]);
    expect(describeRequest({ type: "STATUS", payload: { target: "PAUSED" } }, { detail })).toEqual({ title: "App status: set PAUSED", changes: [{ label: "Status", before: "LIVE", after: "PAUSED", changed: true }] });
  });
  it("activity settings use the separately read activity settings; unknown before is ?", () => {
    const req = { type: "ACTIVITY_SETTINGS" as const, payload: { enabled: true, maxCards: 5 } };
    expect(describeRequest(req, { activity: { enabled: false, maxCards: 3 } as never }).changes).toEqual([
      { label: "Activities on", before: "off", after: "on", changed: true },
      { label: "Max cards", before: "3", after: "5", changed: true },
    ]);
    expect(describeRequest(req).changes[0].before).toBe("?");
  });
});

describe("document files", () => {
  it("accepts pdf, png and jpg up to 10 MB", async () => {
    const { documentFileProblem } = await import("./partners");
    expect(documentFileProblem({ name: "a.pdf", size: 1000, type: "application/pdf" })).toBeNull();
    expect(documentFileProblem({ name: "a.JPG", size: 1000 })).toBeNull();
    expect(documentFileProblem({ name: "a.docx", size: 1000, type: "application/msword" })).toBe("Only PDF, PNG or JPG files.");
    expect(documentFileProblem({ name: "a.png", size: 11 * 1024 * 1024, type: "image/png" })).toBe("The file is larger than 10 MB.");
    expect(documentFileProblem({ name: "a.png", size: 0, type: "image/png" })).toBe("The file is empty.");
  });
});
