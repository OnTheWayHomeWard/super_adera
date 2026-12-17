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
  it("shows partner changes in words", () => {
    expect(summariseAudit("partner.create", { legalName: "Ride Fix PLC", tradeName: "RideFix", ownerEmail: "o@ridefix.et" })).toBe('new partner "RideFix", owner o@ridefix.et invited');
    expect(summariseAudit("partner.suspend", { reason: "unpaid fees" })).toBe('suspended: "unpaid fees"');
    expect(summariseAudit("partner.unsuspend", {})).toBe("active again: no reason given");
    expect(summariseAudit("partner.kyc", { status: "VERIFIED", previousStatus: "PENDING", note: "licence checked" })).toBe('KYC VERIFIED (was PENDING): "licence checked"');
    expect(summariseAudit("partner.kyc", { status: "REJECTED" })).toBe("KYC REJECTED");
    expect(summariseAudit("partner.kyc", { from: "PENDING", to: "VERIFIED", note: null })).toBe("KYC VERIFIED (was PENDING)");
    expect(summariseAudit("partner.owner_change", { newOwnerEmail: "n@x.et", newOwnerMemberId: "m2" })).toBe("owner is now n@x.et");
    expect(summariseAudit("partner.update", { fields: ["website"] })).toBe("company details changed: website");
    expect(summariseAudit("partner.owner_change", { email: "new@x.et", previousEmail: "old@x.et" })).toBe("owner is now new@x.et (was old@x.et)");
    expect(summariseAudit("partner.app_link", { appId: "a1", appSlug: "ride" })).toBe("app ride linked");
    expect(summariseAudit("partner.app_unlink", { appId: "a1" })).toBe("app a1 unlinked");
    expect(summariseAudit("partner.update", { changed: ["address", "phone"] })).toBe("company details changed: address, phone");
    expect(summariseAudit("partner.document_upload", { title: "Trade licence" })).toBe('document uploaded: "Trade licence"');
    expect(summariseAudit("partner.document_request", { documentType: { en: "TIN certificate" }, note: "a clear scan" })).toBe('document requested: TIN certificate: "a clear scan"');
    expect(summariseAudit("partner.document_review", { title: "Licence", status: "REJECTED", note: "expired" })).toBe('document "Licence" REJECTED: "expired"');
    expect(summariseAudit("document_type.set", { name: { en: "Trade licence" }, active: false })).toBe('document type "Trade licence": inactive');
  });
  it("shows partner request decisions with their reason", () => {
    expect(summariseAudit("partner_request.approve", { type: "CAPABILITY_GRANT" })).toBe("CAPABILITY_GRANT approved and applied");
    expect(summariseAudit("partner_request.approve", { type: "STATUS", note: "ok" })).toBe('STATUS approved and applied: "ok"');
    expect(summariseAudit("partner_request.decline", { type: "APP_IPS", reason: "range too wide" })).toBe('APP_IPS declined: "range too wide"');
  });
  it("shows money actions with amounts in major units", () => {
    expect(summariseAudit("withdrawal.approve", { amount: 250000, currency: "USD", transferId: "tr_1" })).toBe("withdrawal of 2500.00 USD approved, paid by Stripe transfer tr_1");
    expect(summariseAudit("withdrawal.reject", { amount: 50000, currency: "ETB", reason: "KYC expired" })).toBe('withdrawal of 500.00 ETB rejected: "KYC expired"');
    expect(summariseAudit("withdrawal.mark_paid", { amount: 50000, currency: "ETB", reference: "CBE-123" })).toBe("withdrawal of 500.00 ETB paid, bank reference CBE-123");
    expect(summariseAudit("withdrawal.request", { amount: 2500, currency: "USD", note: "December" })).toBe('partner asked to withdraw 25.00 USD: "December"');
    expect(summariseAudit("payout_account.add", { currency: "ETB", kind: "BANK" })).toBe("partner added a ETB BANK payout account");
    expect(summariseAudit("payout_account.approve", { currency: "ETB", kind: "BANK", usableFrom: "2026-12-16T10:00:00Z" })).toBe("payout account ETB BANK approved, usable from 2026-12-16T10:00:00Z");
    expect(summariseAudit("payout_account.reject", { currency: "USD", kind: "STRIPE", reason: "name mismatch" })).toBe('payout account USD STRIPE rejected: "name mismatch"');
    expect(summariseAudit("bank.create", { code: "CBE", name: { en: "Commercial Bank of Ethiopia" }, visible: true })).toBe('bank CBE "Commercial Bank of Ethiopia", visible to partners');
    expect(summariseAudit("payment_settings.set", { stripeEnabled: true, paymentsKillAll: false, holdDays: 7, feeBps: { USD: { card: 500 } }, minWithdrawalMinor: { ETB: 50000 } })).toBe(
      "Stripe on, payments running, hold 7 days, USD card fee 5%, minimum withdrawal 500.00 ETB",
    );
    expect(
      summariseAudit("payment_settings.set", {
        before: { stripeEnabled: true, paymentsKillAll: false, holdDays: 7, feeBps: { USD: { card: 500 } }, minWithdrawalMinor: { USD: 2000 } },
        after: { stripeEnabled: true, paymentsKillAll: false, holdDays: 10, feeBps: { USD: { card: 500 } }, minWithdrawalMinor: { USD: 2000 } },
      }),
    ).toBe("hold 10 days");
    expect(summariseAudit("bank.update", { before: { code: "CBE", visible: true }, after: { code: "CBE", name: { en: "CBE" }, visible: false } })).toBe('bank CBE "CBE", hidden from partners');
    expect(summariseAudit("payment_fee.app_set", { appId: "a1", feeBps: { USD: { card: 450 } }, before: {}, general: { USD: { card: 500 }, ETB: { card: 500 } } })).toBe(
      "app's own fee set: USD card 4.5% (general 5%)",
    );
    expect(summariseAudit("payment_fee.app_set", { feeBps: { USD: { card: 0 }, ETB: { card: 325 } } })).toBe("app's own fee set: USD card 0%, ETB card 3.25%");
    expect(summariseAudit("payment_fee.app_clear", { appId: "a1", currency: "USD", method: "card", before: 450, general: 500 })).toBe(
      "app's own fee USD card 4.5% removed: back to the general fee 5%",
    );
    expect(summariseAudit("payment_fee.app_clear", { currency: "ETB", method: "card" })).toBe("app's own fee ETB card removed: back to the general fee");
    expect(summariseAudit("payment_settings.kill", { paymentsKillAll: true, reason: "incident" })).toBe('ALL PAYMENTS STOPPED: "incident"');
  });
  it("falls back to key=value and shortens long text", () => {
    expect(summariseAudit("app.status", { from: "DRAFT", to: "LIVE" })).toBe("from=DRAFT to=LIVE");
    expect(summariseAudit("x", { a: "y".repeat(200) }).endsWith("...")).toBe(true);
  });
});
