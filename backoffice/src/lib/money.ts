/** Money screens (payment-service): amounts, fees, withdrawals and settings as staff read them. Amounts are in minor units (cents, santim). */
import dayjs from "dayjs";
import { CURRENCIES, type Currency, type MoneyAppTotals, type MoneyOverview, type MoneyTotals, type PaymentSettings, type PayoutAccount, type Withdrawal, type WithdrawalStatus } from "./types";

/** 123456 USD -> "1,234.56 USD". Both currencies have two decimals. */
export function formatMinor(minor: number | null | undefined, currency?: string | null): string {
  if (minor === null || minor === undefined || Number.isNaN(Number(minor))) return "-";
  const n = Number(minor) / 100;
  const text = n.toLocaleString("en-US", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  return currency ? `${text} ${currency}` : text;
}

/** "12.5" or 12.5 -> 1250. Null for an empty or unreadable value. */
export function majorToMinor(value: string | number | null | undefined): number | null {
  if (value === null || value === undefined || value === "") return null;
  const n = typeof value === "number" ? value : Number(String(value).replace(/,/g, "").trim());
  if (!Number.isFinite(n)) return null;
  return Math.round(n * 100);
}

export function minorToMajor(minor: number | null | undefined): number | null {
  return minor === null || minor === undefined ? null : Number(minor) / 100;
}

/** 500 basis points = 5 %. */
export function bpsToPercent(bps: number | null | undefined): number | null {
  return bps === null || bps === undefined ? null : Number(bps) / 100;
}

export function percentToBps(percent: number | null | undefined): number | null {
  return percent === null || percent === undefined || Number.isNaN(Number(percent)) ? null : Math.round(Number(percent) * 100);
}

/** Payment methods staff set a fee for. Card only for now (Apple Pay / Google Pay come later, through the same card payment). */
export const METHODS = [{ key: "card", label: "Card" }];

export interface PaymentSettingsForm {
  stripeEnabled: boolean;
  paymentsKillAll: boolean;
  holdDays: number;
  /** "USD.card" -> percent */
  fee: Partial<Record<Currency, Record<string, number | null>>>;
  /** major units */
  minWithdrawal: Partial<Record<Currency, number | null>>;
}

export function settingsToForm(s: PaymentSettings): PaymentSettingsForm {
  const fee: PaymentSettingsForm["fee"] = {};
  const minWithdrawal: PaymentSettingsForm["minWithdrawal"] = {};
  for (const c of CURRENCIES) {
    fee[c] = Object.fromEntries(METHODS.map((m) => [m.key, bpsToPercent(s.feeBps?.[c]?.[m.key])]));
    minWithdrawal[c] = minorToMajor(s.minWithdrawalMinor?.[c]);
  }
  return { stripeEnabled: !!s.stripeEnabled, paymentsKillAll: !!s.paymentsKillAll, holdDays: s.holdDays, fee, minWithdrawal };
}

/** The PUT body. `keepKill` keeps the stored stop-all switch (only a super admin may change it). */
export function formToSettings(f: PaymentSettingsForm, current: Pick<PaymentSettings, "paymentsKillAll">, mayKill: boolean): Omit<PaymentSettings, "updatedAt" | "updatedBy"> {
  const feeBps: PaymentSettings["feeBps"] = {};
  const minWithdrawalMinor: PaymentSettings["minWithdrawalMinor"] = {};
  for (const c of CURRENCIES) {
    const methods: Record<string, number> = {};
    for (const m of METHODS) {
      const bps = percentToBps(f.fee?.[c]?.[m.key] ?? null);
      if (bps !== null) methods[m.key] = bps;
    }
    feeBps[c] = methods;
    const min = majorToMinor(f.minWithdrawal?.[c] ?? null);
    if (min !== null) minWithdrawalMinor[c] = min;
  }
  return {
    stripeEnabled: !!f.stripeEnabled,
    paymentsKillAll: mayKill ? !!f.paymentsKillAll : !!current.paymentsKillAll,
    holdDays: Number(f.holdDays),
    feeBps,
    minWithdrawalMinor,
  };
}

/** Tabs of the withdrawals queue and the status each one asks the server for. */
export const WITHDRAWAL_TABS: { key: string; label: string; status: WithdrawalStatus | undefined }[] = [
  { key: "pending", label: "Pending", status: "REQUESTED" },
  { key: "approved", label: "Approved", status: "APPROVED" },
  { key: "paid", label: "Paid", status: "PAID" },
  { key: "rejected", label: "Rejected", status: "REJECTED" },
  { key: "all", label: "All", status: undefined },
];

/** Pays through Stripe when approved: USD to a Stripe (connected) account. */
export function paysThroughStripe(w: Pick<Withdrawal, "currency" | "payoutAccount">): boolean {
  return w.currency === "USD" && (w.payoutAccount?.kind ?? "STRIPE") === "STRIPE";
}

/** What "Approve" does for this withdrawal, said before staff press it. */
export function approveText(w: Pick<Withdrawal, "currency" | "payoutAccount" | "amount">): string {
  const amount = formatMinor(w.amount, w.currency);
  if (paysThroughStripe(w)) {
    return `Approving pays ${amount} through Stripe now: the money is sent to the partner's Stripe account and the withdrawal becomes Paid. This cannot be undone here.`;
  }
  return `Approving does not move money: send ${amount} by bank transfer yourself, then press "Mark paid" with the bank's reference.`;
}

/** When a payout account can be used (48 h after an approved change). */
export function usableFromText(a: Pick<PayoutAccount, "usableFrom" | "status">, now: Date = new Date()): string {
  if (!a.usableFrom) return a.status === "APPROVED" ? "usable now" : "after approval (48 h later for a changed account)";
  const at = dayjs(a.usableFrom);
  if (!at.isValid()) return String(a.usableFrom);
  const ms = at.valueOf() - now.getTime();
  if (ms <= 0) return `usable since ${at.format("YYYY-MM-DD HH:mm")}`;
  const hours = Math.ceil(ms / 3_600_000);
  return `usable from ${at.format("YYYY-MM-DD HH:mm")} (in ${hours} h)`;
}

const num = (o: Record<string, unknown>, ...keys: string[]): number => {
  for (const k of keys) if (typeof o[k] === "number") return o[k] as number;
  return 0;
};

function totalsOf(o: Record<string, unknown>, currency?: string): MoneyTotals {
  return {
    currency: (String(o.currency ?? currency ?? "?") as Currency),
    gross: num(o, "gross", "lifetimeGross"),
    fees: num(o, "fees", "fee", "lifetimeFees"),
    net: num(o, "net", "lifetimeNet"),
    pending: num(o, "pending"),
    available: num(o, "available"),
    reserved: num(o, "reserved"),
    paidOut: num(o, "paidOut", "lifetimePaidOut"),
  };
}

/**
 * GET /money/overview in one shape: totals as a list per currency (the server may send a list or an object keyed by
 * currency) and one row per app and currency.
 */
export function overviewOf(data: unknown): MoneyOverview {
  const o = (data && typeof data === "object" ? data : {}) as Record<string, unknown>;
  const rawTotals = o.totals ?? o.currencies ?? [];
  const totals: MoneyTotals[] = Array.isArray(rawTotals)
    ? rawTotals.map((t) => totalsOf((t ?? {}) as Record<string, unknown>))
    : Object.entries(rawTotals as Record<string, unknown>).map(([c, t]) => totalsOf((t ?? {}) as Record<string, unknown>, c));
  const rawApps = o.apps ?? o.perApp ?? [];
  const apps: MoneyAppTotals[] = Array.isArray(rawApps)
    ? rawApps.map((a) => {
        const r = (a ?? {}) as Record<string, unknown>;
        return { ...totalsOf(r), appId: String(r.appId ?? ""), partnerId: (r.partnerId as string | null | undefined) ?? null };
      })
    : [];
  return { totals, apps };
}

/** A bank's account number rule must be a working regular expression (empty = any number). */
export function patternProblem(pattern: string | null | undefined): string | null {
  const p = (pattern ?? "").trim();
  if (!p) return null;
  if (p.length > 200) return "At most 200 characters.";
  try {
    new RegExp(p);
    return null;
  } catch {
    return "Not a valid regular expression.";
  }
}

/** Whether a sample account number passes the bank's rule (whole number must match). */
export function accountNumberMatches(pattern: string | null | undefined, sample: string): boolean {
  const p = (pattern ?? "").trim();
  if (!p) return true;
  try {
    return new RegExp(`^(?:${p.replace(/^\^/, "").replace(/\$$/, "")})$`).test(sample.trim());
  } catch {
    return false;
  }
}
