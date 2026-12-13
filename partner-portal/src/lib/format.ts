import dayjs from "dayjs";
import type { Currency, I18n } from "./types";

export function formatTime(value: string | null | undefined): string {
  if (!value) return "-";
  const d = dayjs(value);
  return d.isValid() ? d.format("YYYY-MM-DD HH:mm") : String(value);
}

export function formatDate(value: string | null | undefined): string {
  if (!value) return "-";
  const d = dayjs(value);
  return d.isValid() ? d.format("YYYY-MM-DD") : String(value);
}

export function shortId(id: string | null | undefined): string {
  return id ? id.slice(0, 8) : "-";
}

/** Text of a value that may be a plain string or {en, am, om}: English first, then any other language. */
export function i18nText(value: string | I18n | null | undefined): string {
  if (!value) return "";
  if (typeof value === "string") return value;
  return value.en ?? Object.values(value).find(Boolean) ?? "";
}

/** Digits after the decimal point per currency (both use cents / santim). */
export const DECIMALS: Record<string, number> = { USD: 2, ETB: 2 };

/** 123456 USD -> "USD 1,234.56". Amounts are always integers in minor units on the wire. */
export function formatMoney(minor: number | null | undefined, currency: Currency | string): string {
  if (minor === null || minor === undefined || Number.isNaN(minor)) return "-";
  const digits = DECIMALS[currency] ?? 2;
  const negative = minor < 0;
  const abs = Math.abs(Math.round(minor));
  const whole = Math.floor(abs / 10 ** digits);
  const frac = String(abs % 10 ** digits).padStart(digits, "0");
  const grouped = String(whole).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  return `${negative ? "-" : ""}${currency} ${grouped}${digits ? `.${frac}` : ""}`;
}

/**
 * "12", "12.5", "1,234.50" -> minor units (1250, ...). null when the text is not a valid amount (more decimals than the
 * currency has, letters, negative). Empty text -> null as well; callers decide whether empty is allowed.
 */
export function toMinor(text: string | number | null | undefined, currency: Currency | string): number | null {
  if (text === null || text === undefined) return null;
  const digits = DECIMALS[currency] ?? 2;
  const clean = String(text).trim().replace(/,/g, "");
  if (!clean) return null;
  const match = new RegExp(`^(\\d+)(?:\\.(\\d{1,${digits}}))?$`).exec(clean);
  if (!match) return null;
  const frac = (match[2] ?? "").padEnd(digits, "0");
  const value = Number(match[1]) * 10 ** digits + (frac ? Number(frac) : 0);
  return Number.isSafeInteger(value) ? value : null;
}

/** minor units -> "12.50" for an input field. */
export function fromMinor(minor: number | null | undefined, currency: Currency | string): string {
  if (minor === null || minor === undefined) return "";
  const digits = DECIMALS[currency] ?? 2;
  return (minor / 10 ** digits).toFixed(digits);
}

export function saveBlob(filename: string, blob: Blob): void {
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/** "a, b ,c" or one per line -> ["a","b","c"] (empty entries dropped). */
export function splitList(text: string | undefined | null): string[] {
  return (text ?? "").split(/[\n,]/).map((v) => v.trim()).filter(Boolean);
}

/** null = unlimited, 0 = none (the notification limit semantics). */
export function limitText(value: number | null | undefined, unlimited = "Unlimited"): string {
  if (value === null || value === undefined) return unlimited;
  return String(value);
}

export function percent(part: number, total: number): number {
  if (!total) return 0;
  return Math.round((part / total) * 1000) / 10;
}
