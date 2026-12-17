/** Partner platform (companies, their people, documents and change requests): wording and small pure helpers for the staff screens. */
import { i18nText, limitText } from "./format";
import type {
  ActivitySettings,
  AppDetail,
  CursorPage,
  I18n,
  KycStatus,
  Partner,
  PartnerApp,
  PartnerCompany,
  PartnerRequest,
  PartnerRequestStatus,
  PartnerRequestType,
  PartnerRole,
} from "./types";

/** `{items, nextCursor}`, a bare array, or anything else (treated as empty). */
export function cursorPage<T>(data: unknown): CursorPage<T> {
  if (Array.isArray(data)) return { items: data as T[], nextCursor: null };
  if (data && typeof data === "object") {
    const o = data as Record<string, unknown>;
    const list = o.items ?? o.data;
    const next = o.nextCursor ?? o.cursor ?? null;
    return { items: Array.isArray(list) ? (list as T[]) : [], nextCursor: typeof next === "string" && next ? next : null };
  }
  return { items: [], nextCursor: null };
}

/** The name people know the company by: trade name first, then the legal name. */
export function partnerName(p: { company?: Partial<PartnerCompany> | null } | null | undefined, fallback = "-"): string {
  const c = p?.company;
  return c?.tradeName?.trim() || c?.legalName?.trim() || fallback;
}

export function partnerAppName(a: PartnerApp): string {
  const name = typeof a.name === "string" ? a.name : i18nText(a.name);
  return name && name !== a.slug ? `${name} (${a.slug})` : a.slug || a.appId;
}

export const KYC_HELP: Record<KycStatus, string> = {
  PENDING: "Not checked yet. The partner cannot withdraw money until KYC is verified.",
  VERIFIED: "Staff checked the company's documents. Payouts (automatic and withdrawals) are possible.",
  REJECTED: "The documents were not acceptable. Withdrawals stay blocked; the note tells the partner why.",
};

export const PARTNER_ROLE_HELP: Record<PartnerRole, string> = {
  OWNER: "The company owner: everything, on every app of the company.",
  MANAGER: "Reads everything and asks for changes. No money actions.",
  DEVELOPER: "Reads the app setup and asks for changes. Does not see money.",
  FINANCE: "Reads money and asks for withdrawals.",
  VIEWER: "Reads only.",
};

export const REQUEST_STATUS_FILTERS: { value: PartnerRequestStatus | "ANY"; label: string }[] = [
  { value: "PENDING", label: "Pending" },
  { value: "APPROVED", label: "Approved" },
  { value: "DECLINED", label: "Declined" },
  { value: "CANCELLED", label: "Cancelled" },
  { value: "ANY", label: "All" },
];

export const REQUEST_TYPE_LABEL: Record<PartnerRequestType, string> = {
  CAPABILITY_GRANT: "Grant a capability",
  CAPABILITY_REVOKE: "Remove a capability",
  NOTIFICATION_LIMITS: "Notification limits",
  ACTIVITY_SETTINGS: "Activity settings",
  PAYMENT_SETTINGS: "Payment settings",
  APP_URLS: "App addresses (URLs)",
  APP_IPS: "Allowed server IPs",
  LISTING: "Store listing",
  STATUS: "App status",
};

export function requestTypeLabel(type: string): string {
  return (REQUEST_TYPE_LABEL as Record<string, string>)[type] ?? type;
}

/** Company and owner fields as the "New partner" form holds them. */
export interface NewPartnerValues {
  legalName: string;
  tradeName?: string;
  country: string;
  registrationNumber?: string;
  taxId?: string;
  address?: string;
  website?: string;
  email?: string;
  phone?: string;
  ownerName: string;
  ownerEmail: string;
  ownerPhone?: string;
  ownerTitle?: string;
}

const COMPANY_KEYS = ["legalName", "tradeName", "country", "registrationNumber", "taxId", "address", "website", "email", "phone"] as const;

const clean = (v: string | null | undefined): string | undefined => {
  const t = (v ?? "").trim();
  return t ? t : undefined;
};

/** Company fields with empty optional ones left out, the country in capitals and the email in small letters. */
export function companyBody(values: Partial<Record<(typeof COMPANY_KEYS)[number], string | null>>): Partial<PartnerCompany> {
  const out: Record<string, string> = {};
  for (const key of COMPANY_KEYS) {
    const v = clean(values[key]);
    if (v !== undefined) out[key] = key === "country" ? v.toUpperCase() : key === "email" ? v.toLowerCase() : v;
  }
  return out as Partial<PartnerCompany>;
}

/** PATCH /partners/{id} body: only the fields that changed; an emptied field is sent as null (cleared). */
export function companyPatch(values: Partial<Record<(typeof COMPANY_KEYS)[number], string | null>>, current: Partial<PartnerCompany>): Record<string, string | null> {
  const next = companyBody(values) as Record<string, string>;
  const out: Record<string, string | null> = {};
  for (const key of COMPANY_KEYS) {
    const before = clean((current as Record<string, string | null | undefined>)[key] ?? null) ?? null;
    const after = next[key] ?? null;
    if (before !== after) out[key] = after;
  }
  return out;
}

/** POST /partners body. */
export function newPartnerBody(v: NewPartnerValues): { company: Partial<PartnerCompany>; owner: { name: string; email: string; phone?: string; title?: string } } {
  const owner: { name: string; email: string; phone?: string; title?: string } = { name: v.ownerName.trim(), email: v.ownerEmail.trim().toLowerCase() };
  const phone = clean(v.ownerPhone);
  const title = clean(v.ownerTitle);
  if (phone) owner.phone = phone;
  if (title) owner.title = title;
  return { company: companyBody(v), owner };
}

/** The server's field names (company.legalName, owner.email) mapped onto the form's. */
export const NEW_PARTNER_FIELD_MAP: Record<string, string> = {
  ...Object.fromEntries(COMPANY_KEYS.map((k) => [`company.${k}`, k])),
  "owner.name": "ownerName",
  "owner.email": "ownerEmail",
  "owner.phone": "ownerPhone",
  "owner.title": "ownerTitle",
};

/* ---------- change requests in readable form ---------- */

/** One value in plain words: lists joined, null as "(none)", {en, am} as "en: .., am: ..". */
export function valueText(v: unknown): string {
  if (v === null || v === undefined || v === "") return "(none)";
  if (Array.isArray(v)) return v.length ? v.map((x) => valueText(x)).join(", ") : "(none)";
  if (typeof v === "boolean") return v ? "on" : "off";
  if (typeof v === "object") {
    const entries = Object.entries(v as Record<string, unknown>).filter(([, x]) => x !== null && x !== undefined && x !== "");
    return entries.length ? entries.map(([k, x]) => `${k}: ${valueText(x)}`).join("; ") : "(none)";
  }
  return String(v);
}

export interface RequestChange {
  label: string;
  before: string;
  after: string;
  changed: boolean;
}

export interface RequestDescription {
  /** "Grant a capability: location.fine" */
  title: string;
  /** Before/after rows ("before" is "?" when the app's current setup could not be read). */
  changes: RequestChange[];
  /** The text users will read for a capability request, per language. */
  purpose?: I18n;
}

export interface RequestContext {
  detail?: AppDetail | null;
  activity?: ActivitySettings | null;
  /** Capability key -> label, from GET capabilities. */
  capabilityLabel?: Record<string, string>;
}

const UNKNOWN = "?";

function row(label: string, before: unknown, after: unknown, known: boolean, fmt: (v: unknown) => string = valueText): RequestChange {
  const b = known ? fmt(before) : UNKNOWN;
  const a = fmt(after);
  return { label, before: b, after: a, changed: b !== a };
}

const has = (o: Record<string, unknown>, k: string) => Object.prototype.hasOwnProperty.call(o, k);

/** Per environment ("DEV: x; PROD: y") unless the request names one environment. */
function perEnvironment(detail: AppDetail | null | undefined, env: unknown, pick: (e: AppDetail["environments"][number]) => unknown): unknown {
  if (!detail) return undefined;
  const list = detail.environments ?? [];
  if (typeof env === "string" && env) return pick(list.find((e) => e.environment === env) ?? { environment: env as "DEV", allowedCidrs: [], callbackUrl: null });
  if (list.length === 0) return null;
  return list.map((e) => `${e.environment}: ${valueText(pick(e))}`).join("; ");
}

/** What a partner's change request asks for, in words, with the app's current values next to the requested ones. */
export function describeRequest(req: Pick<PartnerRequest, "type" | "payload">, ctx: RequestContext = {}): RequestDescription {
  const p = (req.payload ?? {}) as Record<string, unknown>;
  const d = ctx.detail ?? null;
  const known = !!d;
  const label = requestTypeLabel(req.type);
  switch (req.type) {
    case "CAPABILITY_GRANT":
    case "CAPABILITY_REVOKE": {
      const key = String(p.capability ?? "?");
      const name = ctx.capabilityLabel?.[key];
      const current = d?.capabilities.find((c) => c.capability === key);
      const state = current ? current.state : "not granted";
      const changes = [row("State", state, req.type === "CAPABILITY_GRANT" ? "GRANTED" : "not granted", known)];
      if (req.type === "CAPABILITY_GRANT") changes.push(row("Purpose users read (English)", current?.purpose?.en ?? null, (p.purpose as I18n | undefined)?.en ?? null, known));
      return { title: `${label}: ${name ? `${name} (${key})` : key}`, changes, purpose: req.type === "CAPABILITY_GRANT" ? ((p.purpose as I18n) ?? {}) : undefined };
    }
    case "NOTIFICATION_LIMITS": {
      const channel = String(p.channel ?? "?");
      const current = d?.notificationLimits.find((l) => l.channel === channel);
      const lim = (v: unknown) => limitText(v as number | null | undefined);
      const fields: [string, string][] = [
        ["maxPerUserPerDay", "Per user per day"],
        ["maxPerDay", "Per day"],
        ["maxDistinctUsersPerDay", "Distinct users per day"],
        ["maxTotal", "Total"],
      ];
      return {
        title: `${label}: ${channel}`,
        changes: fields.filter(([k]) => has(p, k)).map(([k, l]) => row(l, current ? (current as unknown as Record<string, unknown>)[k] : null, p[k], known, lim)),
      };
    }
    case "ACTIVITY_SETTINGS": {
      const a = ctx.activity as unknown as Record<string, unknown> | null | undefined;
      const fields: [string, string][] = [
        ["enabled", "Activities on"],
        ["allowedTypes", "Card types"],
        ["maxCards", "Max cards"],
        ["maxHours", "Max hours"],
        ["minRefreshSeconds", "Min refresh (seconds)"],
        ["maxCardBytes", "Max card size (bytes)"],
        ["feedUrl", "Feed URL"],
        ["answerUrl", "Answer URL"],
      ];
      return { title: label, changes: fields.filter(([k]) => has(p, k)).map(([k, l]) => row(l, a?.[k], p[k], !!a)) };
    }
    case "PAYMENT_SETTINGS": {
      const cur = d?.payment ?? null;
      const fields: [string, string][] = [
        ["allowedCurrencies", "Currencies"],
        ["minAmountMinor", "Minimum amount (minor units)"],
        ["maxAmountMinor", "Maximum amount (minor units)"],
      ];
      return {
        title: label,
        changes: fields.filter(([k]) => has(p, k)).map(([k, l]) => row(l, cur ? (cur as unknown as Record<string, unknown>)[k] : k === "allowedCurrencies" ? [] : null, p[k], known)),
      };
    }
    case "APP_URLS": {
      const changes: RequestChange[] = [];
      if (has(p, "entryUrl")) changes.push(row("Entry URL", d?.app.entryUrl, p.entryUrl, known));
      if (has(p, "allowedOrigins")) changes.push(row("Allowed origins", d?.app.allowedOrigins, p.allowedOrigins, known));
      if (has(p, "callbackUrl")) changes.push(row("Callback URL", perEnvironment(d, p.environment, (e) => e.callbackUrl), p.callbackUrl, known));
      return { title: typeof p.environment === "string" ? `${label} (${p.environment})` : label, changes };
    }
    case "APP_IPS":
      return {
        title: typeof p.environment === "string" ? `${label} (${p.environment})` : label,
        changes: [row("Allowed IPs", perEnvironment(d, p.environment, (e) => e.allowedCidrs), p.allowedIps, known)],
      };
    case "LISTING": {
      const changes: RequestChange[] = [];
      if (has(p, "name")) changes.push(row("Name", d?.app.name, p.name, known));
      if (has(p, "description")) changes.push(row("Description", d?.app.description, p.description, known));
      if (has(p, "category")) changes.push(row("Category", d?.app.categories, p.category, known));
      return { title: label, changes };
    }
    case "STATUS":
      return { title: `${label}: set ${valueText(p.target)}`, changes: [row("Status", d?.app.status, p.target, known)] };
    default:
      return { title: label, changes: Object.entries(p).map(([k, v]) => row(k, undefined, v, false)) };
  }
}

/** The open-request count as the menu badge shows it: "9+" past 9, nothing for 0. */
export function badgeCount(n: number, more: boolean): string | null {
  if (n <= 0) return null;
  if (more || n > 9) return "9+";
  return String(n);
}

/** Every partner owns its apps alone: the app ids already linked to some OTHER partner. */
export function appsTakenByOthers(partners: Pick<Partner, "id" | "apps">[], partnerId: string): Set<string> {
  const taken = new Set<string>();
  for (const p of partners) if (p.id !== partnerId) for (const a of p.apps ?? []) taken.add(a.appId);
  return taken;
}

/** KYC files staff or the owner may upload: PDF, PNG or JPG, at most 10 MB. */
export const DOCUMENT_MAX_BYTES = 10 * 1024 * 1024;
const DOCUMENT_TYPES_OK = ["application/pdf", "image/png", "image/jpeg"];

export function documentFileProblem(file: { name: string; size: number; type?: string }): string | null {
  const ext = file.name.toLowerCase().split(".").pop() ?? "";
  const typeOk = file.type ? DOCUMENT_TYPES_OK.includes(file.type) : ["pdf", "png", "jpg", "jpeg"].includes(ext);
  if (!typeOk) return "Only PDF, PNG or JPG files.";
  if (file.size > DOCUMENT_MAX_BYTES) return "The file is larger than 10 MB.";
  if (file.size === 0) return "The file is empty.";
  return null;
}
