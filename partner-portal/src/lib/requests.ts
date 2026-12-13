import { fill, s } from "../i18n";
import { splitList, toMinor } from "./format";
import type { RequestType } from "./types";

/** Every kind of change a partner can ask for, in the order the "New request" form lists them. */
export const REQUEST_TYPES: RequestType[] = [
  "CAPABILITY_GRANT",
  "CAPABILITY_REVOKE",
  "NOTIFICATION_LIMITS",
  "ACTIVITY_SETTINGS",
  "PAYMENT_SETTINGS",
  "APP_URLS",
  "APP_IPS",
  "LISTING",
  "STATUS",
];

export const CHANNELS = ["IN_APP", "SMS", "EMAIL"];
export const ACTIVITY_TYPES = ["info", "yes_no", "choice", "dropdown", "multi_choice", "rating", "text", "status"];
/** Ranges the registry accepts for activity settings (same rules as the staff endpoint). */
export const ACTIVITY_RANGES: Record<string, [number, number]> = {
  maxCards: [1, 10],
  maxHours: [1, 720],
  minRefreshSeconds: [30, 3600],
  maxCardBytes: [512, 8192],
};
export const STATUS_TARGETS = ["LIVE", "PAUSED"];

/* ---------- field checks (null = fine, else the message) ---------- */

export function httpsProblem(value: string | null | undefined): string | null {
  const v = (value ?? "").trim();
  if (!v) return null;
  let url: URL;
  try {
    url = new URL(v);
  } catch {
    return s.requests.validation.https;
  }
  if (url.username || url.password || !url.hostname) return s.requests.validation.https;
  if (url.protocol === "https:") return null;
  if (url.protocol === "http:" && (url.hostname === "localhost" || url.hostname === "127.0.0.1")) return null;
  return s.requests.validation.https;
}

export function originProblem(value: string): string | null {
  const v = value.trim();
  if (httpsProblem(v)) return s.requests.validation.origin;
  const url = new URL(v);
  if ((url.pathname && url.pathname !== "/") || url.search || url.hash || v.endsWith("/")) return s.requests.validation.origin;
  return null;
}

const IPV4 = /^(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(\.(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}$/;

function isIpv6(v: string): boolean {
  if (!v.includes(":")) return false;
  const halves = v.split("::");
  if (halves.length > 2) return false;
  let count = 0;
  const groups = halves.map((h) => (h === "" ? [] : h.split(":")));
  const all = groups.flat();
  for (let i = 0; i < all.length; i++) {
    const g = all[i];
    if (i === all.length - 1 && IPV4.test(g)) {
      count += 2;
    } else if (/^[0-9a-fA-F]{1,4}$/.test(g)) {
      count += 1;
    } else {
      return false;
    }
  }
  return halves.length === 2 ? count < 8 : count === 8;
}

/** An IPv4/IPv6 address, or a CIDR range (/0-32 for IPv4, /0-128 for IPv6). */
export function isIpOrCidr(value: string): boolean {
  const v = value.trim();
  const [addr, prefix, extra] = v.split("/");
  if (extra !== undefined || !addr) return false;
  const v4 = IPV4.test(addr);
  const v6 = !v4 && isIpv6(addr);
  if (!v4 && !v6) return false;
  if (prefix === undefined) return true;
  if (!/^\d{1,3}$/.test(prefix)) return false;
  return Number(prefix) <= (v4 ? 32 : 128);
}

export function ipListProblem(text: string): string | null {
  const bad = splitList(text).find((v) => !isIpOrCidr(v));
  return bad ? fill(s.requests.validation.ip, { value: bad }) : null;
}

export function purposeProblem(value: string | undefined, required: boolean): string | null {
  const v = (value ?? "").trim();
  if (!v) return required ? s.requests.validation.required : null;
  return v.length < 5 || v.length > 200 ? s.requests.validation.purposeLength : null;
}

/** "" -> null (unlimited), "12" -> 12, anything else -> NaN (invalid). */
export function limitValue(text: string | number | null | undefined): number | null {
  if (text === null || text === undefined) return null;
  const v = String(text).trim();
  if (!v) return null;
  return /^\d+$/.test(v) ? Number(v) : Number.NaN;
}

/* ---------- form values -> request payload ---------- */

export type FormValues = Record<string, unknown>;

function str(v: unknown): string {
  return typeof v === "string" ? v.trim() : v === null || v === undefined ? "" : String(v).trim();
}

export interface Built {
  payload: Record<string, unknown>;
  errors: Record<string, string>;
}

/**
 * Turns the "New request" form into the payload the server expects for this type, and collects the problems to show
 * next to each field. The server checks again with the staff rules; this only catches the obvious ones early.
 * `current` (LISTING only): the listing as it is now ({name, description, category}), so unchanged parts are not sent.
 */
function sortKeys(o: Record<string, string>): Record<string, string> {
  return Object.fromEntries(Object.entries(o).filter(([, x]) => x).sort(([a], [b]) => a.localeCompare(b)));
}

export function buildPayload(type: RequestType, v: FormValues, current?: Record<string, unknown>): Built {
  const errors: Record<string, string> = {};
  const payload: Record<string, unknown> = {};
  const req = s.requests.validation;
  switch (type) {
    case "CAPABILITY_GRANT": {
      if (!str(v.capability)) errors.capability = req.required;
      payload.capability = str(v.capability);
      const purpose: Record<string, string> = {};
      for (const [lang, field, required] of [["en", "purposeEn", true], ["am", "purposeAm", false], ["om", "purposeOm", false]] as const) {
        const problem = purposeProblem(str(v[field]), required);
        if (problem) errors[field] = problem;
        if (str(v[field])) purpose[lang] = str(v[field]);
      }
      payload.purpose = purpose;
      break;
    }
    case "CAPABILITY_REVOKE":
      if (!str(v.capability)) errors.capability = req.required;
      payload.capability = str(v.capability);
      break;
    case "NOTIFICATION_LIMITS": {
      if (!str(v.channel)) errors.channel = req.required;
      payload.channel = str(v.channel);
      for (const field of ["maxPerUserPerDay", "maxPerDay", "maxDistinctUsersPerDay", "maxTotal"]) {
        const n = limitValue(v[field] as string);
        if (Number.isNaN(n)) errors[field] = req.wholeNumber;
        payload[field] = n;
      }
      break;
    }
    case "ACTIVITY_SETTINGS": {
      payload.enabled = Boolean(v.enabled);
      payload.allowedTypes = Array.isArray(v.allowedTypes) ? v.allowedTypes : [];
      for (const [field, [min, max]] of Object.entries(ACTIVITY_RANGES)) {
        const n = limitValue(v[field] as string);
        if (n === null) continue;
        if (Number.isNaN(n) || n < min || n > max) errors[field] = fill(req.range, { min, max });
        payload[field] = n;
      }
      for (const field of ["feedUrl", "answerUrl"]) {
        const problem = httpsProblem(str(v[field]));
        if (problem) errors[field] = problem;
        payload[field] = str(v[field]) || null;
      }
      break;
    }
    case "PAYMENT_SETTINGS": {
      const currencies = Array.isArray(v.allowedCurrencies) ? (v.allowedCurrencies as string[]) : [];
      if (!currencies.length) errors.allowedCurrencies = req.pickCurrency;
      payload.allowedCurrencies = currencies;
      const cur = currencies[0] ?? "USD";
      const min = str(v.minAmount) ? toMinor(str(v.minAmount), cur) : null;
      const max = str(v.maxAmount) ? toMinor(str(v.maxAmount), cur) : null;
      if (str(v.minAmount) && min === null) errors.minAmount = req.amount;
      if (str(v.maxAmount) && max === null) errors.maxAmount = req.amount;
      if (min !== null && max !== null && min > max) errors.maxAmount = req.minMax;
      payload.minAmountMinor = min;
      payload.maxAmountMinor = max;
      break;
    }
    case "APP_URLS": {
      for (const field of ["entryUrl", "callbackUrl"]) {
        if (!str(v[field])) continue;
        const problem = httpsProblem(str(v[field]));
        if (problem) errors[field] = problem;
        payload[field] = str(v[field]);
      }
      if (str(v.allowedOrigins)) {
        const origins = splitList(str(v.allowedOrigins));
        const bad = origins.find((o) => originProblem(o));
        if (bad) errors.allowedOrigins = `${s.requests.validation.origin}: ${bad}`;
        payload.allowedOrigins = origins;
      }
      if (!Object.keys(payload).length && !Object.keys(errors).length) errors.entryUrl = req.nothingChanged;
      break;
    }
    case "APP_IPS": {
      const ips = splitList(str(v.allowedIps));
      if (!ips.length) errors.allowedIps = req.required;
      else {
        const problem = ipListProblem(str(v.allowedIps));
        if (problem) errors.allowedIps = problem;
      }
      payload.allowedIps = ips;
      break;
    }
    case "LISTING": {
      // name and description are {en, am, om} (English required); only the parts that differ from the current listing are sent
      const cur = current ?? {};
      for (const [field, max] of [["name", 100], ["description", 1000]] as const) {
        const value: Record<string, string> = {};
        for (const lang of ["En", "Am", "Om"]) {
          const text = str(v[`${field}${lang}`]);
          if (text.length > max) errors[`${field}${lang}`] = fill(req.tooLong, { max });
          if (text) value[lang.toLowerCase()] = text;
        }
        const was = (cur[field] ?? {}) as Record<string, string>;
        const changed = JSON.stringify(sortKeys(value)) !== JSON.stringify(sortKeys(was));
        if (!changed) continue;
        if (!value.en) errors[`${field}En`] = req.required;
        payload[field] = value;
      }
      const category = str(v.category);
      if (category.length > 40) errors.category = fill(req.tooLong, { max: 40 });
      if (category !== str(cur.category)) payload.category = category || null;
      if (!Object.keys(payload).length && !Object.keys(errors).length) errors.nameEn = req.nothingChanged;
      break;
    }
    case "STATUS":
      if (!STATUS_TARGETS.includes(str(v.target))) errors.target = req.required;
      payload.target = str(v.target);
      break;
  }
  return { payload, errors };
}

/** A short one-line summary of a request's payload for tables ("notify.sms", "SMS: 100/day", "LIVE"). */
export function payloadSummary(type: RequestType | string, payload: Record<string, unknown> | null | undefined): string {
  const p = payload ?? {};
  switch (type) {
    case "CAPABILITY_GRANT":
    case "CAPABILITY_REVOKE":
      return String(p.capability ?? "");
    case "NOTIFICATION_LIMITS":
      return `${p.channel ?? ""}`;
    case "PAYMENT_SETTINGS":
      return Array.isArray(p.allowedCurrencies) ? p.allowedCurrencies.join(", ") : "";
    case "APP_IPS":
      return Array.isArray(p.allowedIps) ? `${p.allowedIps.length} IP(s)` : "";
    case "STATUS":
      return String(p.target ?? "");
    case "APP_URLS":
    case "LISTING":
      return Object.keys(p).join(", ");
    default:
      return "";
  }
}

/** The address of the "New request" form, filled in for one app and type (and e.g. the capability). */
export function newRequestLink(appId: string, type?: RequestType, extra: Record<string, string> = {}): string {
  const q = new URLSearchParams({ appId, ...(type ? { type } : {}), ...extra });
  return `/requests/new?${q.toString()}`;
}
