/** One readable line for an audit entry's details column (the expanded row still shows the full JSON). */

const limit = (v: unknown): string => (v === null || v === undefined ? "unlimited" : String(v));

const quoted = (v: unknown): string => (typeof v === "string" && v.trim() ? `"${v.trim()}"` : "no reason given");

export function summariseAudit(action: string, meta: Record<string, unknown>): string {
  if (action === "limit.set") {
    // new entries have real fields; entries written before 2026-10-26 were converted by a migration
    return `${String(meta.channel ?? "?")}: per user per day ${limit(meta.maxPerUserPerDay)}, per day ${limit(meta.maxPerDay)}, distinct users per day ${limit(meta.maxDistinctUsersPerDay)}, total ${limit(meta.maxTotal)}`;
  }
  if (action === "payment.set") {
    const currencies = Array.isArray(meta.currencies) ? meta.currencies.join(", ") : "none";
    const range = `${meta.minAmountMinor ?? "no minimum"} to ${meta.maxAmountMinor ?? "no maximum"}`;
    return `currencies ${currencies || "none"}, hold ${meta.allowHold ? "allowed" : "off"}, amount ${range}`;
  }
  if (action === "capability.set") {
    const say = (p: unknown): string => {
      const o = (p ?? {}) as Record<string, string>;
      return o.en ? `"${o.en}"` : "no purpose text";
    };
    // entries written before 2026-11-04 carry only capability and state
    if (!("purpose" in meta)) return `${String(meta.capability)}: ${String(meta.state)}`;
    const was = meta.previousState ? `was ${String(meta.previousState)}, ${say(meta.previousPurpose)}` : "new";
    const now = say(meta.purpose);
    return `${String(meta.capability)}: ${String(meta.state)}, ${now === "no purpose text" ? now : `purpose ${now}`} (${was})`;
  }
  if (action === "activities.set") {
    const types = Array.isArray(meta.allowedTypes) && meta.allowedTypes.length ? meta.allowedTypes.join(", ") : "none";
    return `${meta.enabled ? "on" : "off"}, types ${types}, max ${meta.maxCards ?? "?"} cards, ${meta.maxHours ?? "?"} hours, refresh at least ${meta.minRefreshSeconds ?? "?"} s, ${meta.maxCardBytes ?? "?"} bytes per card`;
  }
  if (action === "activities.kill") return `killed: ${quoted(meta.reason)}`;
  if (action === "activities.unkill") return `back on: ${quoted(meta.reason)}`;
  if (action === "activities.global_kill") {
    return `${meta.killAll ? "all activities stopped" : "all activities back on"}: ${quoted(meta.reason)}`;
  }
  const partner = summarisePartnerMoney(action, meta);
  if (partner !== null) return partner;
  const text = Object.entries(meta)
    .map(([k, v]) => `${k}=${typeof v === "object" ? JSON.stringify(v) : String(v)}`)
    .join(" ");
  return text.length > 90 ? `${text.slice(0, 90)}...` : text;
}

const str = (v: unknown): string | null => (typeof v === "string" && v.trim() ? v.trim() : typeof v === "number" ? String(v) : null);
const enName = (v: unknown): string | null => (v && typeof v === "object" ? str((v as Record<string, unknown>).en) : str(v));
/** 123456 + "USD" -> "1234.56 USD" (amounts are minor units). */
const money = (amount: unknown, currency: unknown): string => (typeof amount === "number" ? `${(amount / 100).toFixed(2)}${str(currency) ? ` ${str(currency)}` : ""}` : "an amount");
/** 450 basis points -> "4.5%". */
const pct = (bps: unknown): string => (typeof bps === "number" ? `${Number((bps / 100).toFixed(2))}%` : "?");
const withNote = (head: string, note: unknown): string => (str(note) ? `${head}: "${str(note)}"` : head);

/** partner.*, partner_request.*, document_type.set, withdrawal.*, payout_account.*, bank.*, payment_settings.*, payment_fee.*; null for anything else. */
function summarisePartnerMoney(action: string, m: Record<string, unknown>): string | null {
  const company = str(m.tradeName) ?? str(m.legalName) ?? str(m.name) ?? str(m.partnerName);
  switch (action) {
    case "partner.create": {
      const owner = str(m.ownerEmail) ?? str((m.owner as Record<string, unknown> | undefined)?.email);
      return `new partner${company ? ` "${company}"` : ""}${owner ? `, owner ${owner} invited` : ""}`;
    }
    case "partner.update": {
      const fields = Array.isArray(m.changed) ? m.changed : Array.isArray(m.fields) ? m.fields : Object.keys(m).filter((k) => k !== "partnerId");
      return fields.length ? `company details changed: ${fields.join(", ")}` : "company details changed";
    }
    case "partner.suspend":
      return `suspended: ${quoted(m.reason)}`;
    case "partner.unsuspend":
      return `active again: ${quoted(m.reason)}`;
    case "partner.kyc":
    {
      const to = str(m.to) ?? str(m.status) ?? "?";
      const from = str(m.from) ?? str(m.previousStatus);
      return withNote(`KYC ${to}${from && from !== to ? ` (was ${from})` : ""}`, m.note);
    }
    case "partner.owner_invite":
      return "owner's invitation sent again";
    case "partner.owner_change": {
      const to = str(m.email) ?? str(m.newOwnerEmail) ?? str(m.ownerEmail) ?? "?";
      const from = str(m.previousEmail) ?? str(m.oldOwnerEmail);
      return `owner is now ${to}${from ? ` (was ${from})` : ""}`;
    }
    case "partner.app_link":
      return `app ${str(m.appSlug) ?? str(m.slug) ?? str(m.appId) ?? "?"} linked`;
    case "partner.app_unlink":
      return `app ${str(m.appSlug) ?? str(m.slug) ?? str(m.appId) ?? "?"} unlinked`;
    case "partner.document_upload":
      return `document uploaded: ${str(m.title) ? `"${str(m.title)}"` : "untitled"}${str(m.documentType) ? ` (${str(m.documentType)})` : ""}`;
    case "partner.document_request":
      return withNote(`document requested: ${enName(m.documentType) ?? enName(m.documentTypeName) ?? str(m.documentTypeId) ?? "?"}`, m.note);
    case "partner.document_review":
      return withNote(`document ${str(m.title) ? `"${str(m.title)}" ` : ""}${str(m.status) ?? "?"}`, m.note);
    case "document_type.set":
      return `document type ${enName(m.name) ? `"${enName(m.name)}"` : "?"}: ${m.active === false ? "inactive" : "active"}`;
    case "partner_request.approve":
      return withNote(`${str(m.type) ?? "request"} approved and applied`, m.note);
    case "partner_request.decline":
      return `${str(m.type) ?? "request"} declined: ${quoted(m.reason)}`;
    case "withdrawal.approve":
      return withNote(`withdrawal of ${money(m.amount, m.currency)} approved${str(m.transferId) ? `, paid by Stripe transfer ${str(m.transferId)}` : ""}`, m.note);
    case "withdrawal.reject":
      return `withdrawal of ${money(m.amount, m.currency)} rejected: ${quoted(m.reason)}`;
    case "withdrawal.request":
      return withNote(`partner asked to withdraw ${money(m.amount, m.currency)}`, m.note);
    case "withdrawal.cancel":
      return `partner cancelled the withdrawal of ${money(m.amount, m.currency)}`;
    case "payout_account.add":
      return `partner added a ${str(m.currency) ?? ""} ${str(m.kind) ?? ""} payout account`.replace(/ +/g, " ");
    case "payout_account.default":
      return `partner made a ${str(m.currency) ?? ""} payout account the default`.replace(/ +/g, " ");
    case "payout_account.delete":
      return `partner removed a ${str(m.currency) ?? ""} payout account`.replace(/ +/g, " ");
    case "withdrawal.mark_paid":
      return `withdrawal of ${money(m.amount, m.currency)} paid, bank reference ${str(m.reference) ?? "?"}`;
    case "payout_account.approve":
      return withNote(`payout account ${str(m.currency) ?? ""} ${str(m.kind) ?? ""} approved${str(m.usableFrom) ? `, usable from ${str(m.usableFrom)}` : ""}`.replace(/ +/g, " "), m.note);
    case "payout_account.reject":
      return `payout account ${str(m.currency) ?? ""} ${str(m.kind) ?? ""} rejected: ${quoted(m.reason)}`.replace(/ +/g, " ");
    case "payment_fee.app_set": {
      // {appId, feeBps: {USD: {card: 450}}, before: {...}, general: {...}}
      const fee = (m.feeBps ?? {}) as Record<string, Record<string, number>>;
      const general = (m.general ?? {}) as Record<string, Record<string, number>>;
      const parts: string[] = [];
      for (const [c, methods] of Object.entries(fee)) {
        for (const [k, bps] of Object.entries(methods ?? {})) {
          const g = general[c]?.[k];
          parts.push(`${c} ${k} ${pct(bps)}${typeof g === "number" ? ` (general ${pct(g)})` : ""}`);
        }
      }
      return `app's own fee set: ${parts.join(", ") || "?"}`;
    }
    case "payment_fee.app_clear":
      return `app's own fee ${str(m.currency) ?? "?"} ${str(m.method) ?? ""}${typeof m.before === "number" ? ` ${pct(m.before)}` : ""} removed: back to the general fee${typeof m.general === "number" ? ` ${pct(m.general)}` : ""}`.replace(/ +/g, " ");
  }
  if (action.startsWith("bank.")) {
    // bank.update keeps {before, after}
    if (m.after && typeof m.after === "object") m = m.after as Record<string, unknown>;
    const visible = typeof m.visible === "boolean" ? (m.visible ? ", visible to partners" : ", hidden from partners") : "";
    return `bank ${str(m.code) ?? "?"}${enName(m.name) ? ` "${enName(m.name)}"` : ""}${visible}`;
  }
  if (action.startsWith("payment_settings.")) {
    // payment-service keeps {before, after}: name only what changed
    const before = m.before && typeof m.before === "object" ? (m.before as Record<string, unknown>) : null;
    const reason = m.reason;
    if (m.after && typeof m.after === "object") m = m.after as Record<string, unknown>;
    const changed = (k: string) => !before || JSON.stringify(before[k]) !== JSON.stringify(m[k]);
    if (before) m = Object.fromEntries(Object.entries(m).filter(([k]) => changed(k)));
    if (reason !== undefined) m = { ...m, reason };
    const parts: string[] = [];
    if (typeof m.stripeEnabled === "boolean") parts.push(`Stripe ${m.stripeEnabled ? "on" : "off"}`);
    if (typeof m.paymentsKillAll === "boolean") parts.push(m.paymentsKillAll ? "ALL PAYMENTS STOPPED" : "payments running");
    if (typeof m.holdDays === "number") parts.push(`hold ${m.holdDays} days`);
    const fee = m.feeBps as Record<string, Record<string, number>> | undefined;
    if (fee && typeof fee === "object") {
      for (const [c, methods] of Object.entries(fee)) for (const [k, bps] of Object.entries(methods ?? {})) parts.push(`${c} ${k} fee ${bps / 100}%`);
    }
    const min = m.minWithdrawalMinor as Record<string, number> | undefined;
    if (min && typeof min === "object") for (const [c, v] of Object.entries(min)) parts.push(`minimum withdrawal ${money(v, c)}`);
    const text = parts.join(", ");
    return str(m.reason) ? `${text}: "${str(m.reason)}"` : text || "payment settings changed";
  }
  return null;
}
