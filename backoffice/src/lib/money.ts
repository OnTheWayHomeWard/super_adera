/** Money screens (payment-service): amounts, fees, withdrawals and settings as staff read them. Amounts are in minor units (cents, santim). */
import dayjs from "dayjs";
import { i18nText } from "./format";
import { CURRENCIES, type AppFeeOverride, type AppFees, type Currency, type MoneyAppTotals, type MoneyOverview, type MoneyTotals, type Payment, type PaymentSettings, type PayoutAccount, type PayoutQueueCounts, type Withdrawal, type WithdrawalStatus } from "./types";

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

/** 450 -> "4.5%", 500 -> "5%", 0 -> "0%"; "-" when unknown. */
export function percentText(bps: number | null | undefined): string {
  if (bps === null || bps === undefined || Number.isNaN(Number(bps))) return "-";
  return `${Number((Number(bps) / 100).toFixed(2))}%`;
}

/** One line of an app's fee table: a currency and method, the general fee and the app's own one (null = uses the general fee). */
export interface FeeRow {
  key: string;
  currency: Currency;
  method: string;
  methodLabel: string;
  generalBps: number | null;
  ownBps: number | null;
  effectiveBps: number | null;
}

export function feeRows(fees: AppFees | null | undefined): FeeRow[] {
  const rows: FeeRow[] = [];
  for (const c of CURRENCIES) {
    for (const m of METHODS) {
      const generalBps = fees?.general?.[c]?.[m.key] ?? null;
      const ownBps = fees?.overrides?.[c]?.[m.key] ?? null;
      rows.push({ key: `${c}-${m.key}`, currency: c, method: m.key, methodLabel: m.label, generalBps, ownBps, effectiveBps: fees?.effective?.[c]?.[m.key] ?? ownBps ?? generalBps });
    }
  }
  return rows;
}

/** Why a fee in percent cannot be saved (null = fine): 0 to 50%, at most two decimals (whole basis points). */
export function feePercentProblem(percent: number | string | null | undefined): string | null {
  if (percent === null || percent === undefined || percent === "") return "Enter the fee in percent.";
  const n = Number(percent);
  if (!Number.isFinite(n)) return "Enter a number.";
  if (n < 0 || n > 50) return "The fee must be from 0% to 50%.";
  if (Math.abs(n * 100 - Math.round(n * 100)) > 1e-6) return "At most two decimals (for example 4.25).";
  return null;
}

/** The PUT money/apps/{appId}/fees body for one currency and method. */
export function appFeeBody(currency: Currency, method: string, percent: number): { feeBps: Record<string, Record<string, number>> } {
  return { feeBps: { [currency]: { [method]: Math.round(percent * 100) } } };
}

/** money/app-fees grouped per app ("USD card 4.5%, ETB card 3%"), in the order the server sent them. */
export function appFeesByApp(items: AppFeeOverride[] | null | undefined): { appId: string; fees: string; updatedAt: string | null }[] {
  const out = new Map<string, { appId: string; parts: string[]; updatedAt: string | null }>();
  for (const i of items ?? []) {
    const e = out.get(i.appId) ?? { appId: i.appId, parts: [], updatedAt: null };
    const label = METHODS.find((m) => m.key === i.method)?.label.toLowerCase() ?? i.method;
    e.parts.push(`${i.currency} ${label} ${percentText(i.feeBps)}`);
    if (i.updatedAt && (!e.updatedAt || i.updatedAt > e.updatedAt)) e.updatedAt = i.updatedAt;
    out.set(i.appId, e);
  }
  return [...out.values()].map((e) => ({ appId: e.appId, fees: e.parts.join(", "), updatedAt: e.updatedAt }));
}

/** Where an app's money is shown in the backoffice: the Payment tab of the app's page. */
export function appPaymentTab(appId: string): string {
  return `/apps/${appId}?tab=payment`;
}

export interface PaymentSettingsForm {
  stripeEnabled: boolean;
  paymentsKillAll: boolean;
  holdDays: number;
  /** "USD.card" -> percent */
  fee: Partial<Record<Currency, Record<string, number | null>>>;
  /** major units */
  minWithdrawal: Partial<Record<Currency, number | null>>;
  autoPayout: Partial<Record<Currency, boolean>>;
}

export function settingsToForm(s: PaymentSettings): PaymentSettingsForm {
  const fee: PaymentSettingsForm["fee"] = {};
  const minWithdrawal: PaymentSettingsForm["minWithdrawal"] = {};
  const autoPayout: PaymentSettingsForm["autoPayout"] = {};
  for (const c of CURRENCIES) {
    fee[c] = Object.fromEntries(METHODS.map((m) => [m.key, bpsToPercent(s.feeBps?.[c]?.[m.key])]));
    minWithdrawal[c] = minorToMajor(s.minWithdrawalMinor?.[c]);
    autoPayout[c] = s.autoPayout?.[c] !== false;
  }
  return { stripeEnabled: !!s.stripeEnabled, paymentsKillAll: !!s.paymentsKillAll, holdDays: s.holdDays, fee, minWithdrawal, autoPayout };
}

/** The PUT body. `keepKill` keeps the stored stop-all switch (only a super admin may change it). */
export function formToSettings(f: PaymentSettingsForm, current: Pick<PaymentSettings, "paymentsKillAll">, mayKill: boolean): Omit<PaymentSettings, "updatedAt" | "updatedBy"> {
  const feeBps: PaymentSettings["feeBps"] = {};
  const minWithdrawalMinor: PaymentSettings["minWithdrawalMinor"] = {};
  const autoPayout: NonNullable<PaymentSettings["autoPayout"]> = {};
  for (const c of CURRENCIES) {
    autoPayout[c] = f.autoPayout?.[c] !== false;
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
    autoPayout,
  };
}

/** Tabs of the payouts queue and what each one asks the server for (status and kind: AUTO = automatic payouts). */
export const WITHDRAWAL_TABS: { key: string; label: string; status: WithdrawalStatus | undefined; kind?: "AUTO" | "MANUAL" }[] = [
  { key: "to-pay", label: "To pay by hand (ETB)", status: "PENDING_MANUAL", kind: "AUTO" },
  { key: "failed", label: "Failed", status: "FAILED", kind: "AUTO" },
  { key: "pending", label: "Requests", status: "REQUESTED" },
  { key: "approved", label: "Approved", status: "APPROVED" },
  { key: "sending", label: "Being sent", status: "PENDING", kind: "AUTO" },
  { key: "paid", label: "Paid", status: "PAID" },
  { key: "automatic", label: "All automatic", status: undefined, kind: "AUTO" },
  { key: "rejected", label: "Rejected", status: "REJECTED" },
  { key: "all", label: "All", status: undefined },
];

/** A payout in one line, for staff: "Transferred to Stripe tr_1", "Paid by hand (FT123)", "Waiting for staff to pay by hand" ... */
export function payoutText(w: Pick<Withdrawal, "status" | "kind" | "provider" | "reference" | "failureReason" | "nextAttemptAt" | "currency">): string {
  const ref = w.reference ? ` ${w.reference}` : "";
  const auto = w.kind === "AUTO";
  switch (w.status) {
    case "PAID":
      if (w.provider === "stripe" || (!auto && w.currency === "USD" && w.reference?.startsWith("tr_"))) return `Transferred to Stripe${ref}`;
      return w.reference ? `Paid (reference ${w.reference})` : "Paid";
    case "PENDING":
      return w.failureReason ? `Being sent, ${w.failureReason}` : "Being sent";
    case "PENDING_MANUAL":
      return "Waiting for staff to pay by hand, then Mark paid";
    case "FAILED":
      return `Failed: ${w.failureReason ?? "no reason given"}${auto ? (w.nextAttemptAt ? " (tried again automatically)" : " (not retried automatically: press Retry)") : ""}`;
    case "REQUESTED":
      return "Asked by the partner: approve or reject";
    case "APPROVED":
      return "Approved: send the bank transfer, then Mark paid";
    case "REJECTED":
      return "Rejected: the money went back to the app's balance";
    case "CANCELLED":
      return auto ? `Cancelled${w.failureReason ? `: ${w.failureReason}` : ""}` : "Cancelled by the partner";
    default:
      return w.status;
  }
}

/** A payment's automatic payout in one line ("Transferred to Stripe tr_1", "Not paid out yet", ...). */
export function paymentPayoutText(p: Pick<Payment, "status" | "payoutStatus" | "payout" | "currency">): string {
  if (p.status !== "SUCCEEDED") return "-";
  if (p.payoutStatus === "WITHDRAWN_BY_HAND") return "Paid out with a withdrawal";
  if (!p.payout) return "Not paid out yet (in the app's balance)";
  return payoutText({ status: p.payout.status, kind: "AUTO", provider: p.payout.provider, reference: p.payout.reference, failureReason: p.payout.failureReason, nextAttemptAt: null, currency: p.currency });
}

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

/** "Stripe ****1234" or "CBE ****6789 (Abebe Kebede)". */
export function accountText(a: PayoutAccount | null | undefined): string {
  if (!a) return "-";
  if (a.kind === "STRIPE") return `Stripe${a.accountMasked ? ` ${a.accountMasked}` : ""}`;
  const bank = a.bank ? (typeof a.bank.name === "string" ? a.bank.name : i18nText(a.bank.name)) : "bank";
  return `${bank} ${a.accountMasked ?? ""}${a.accountHolder ? ` (${a.accountHolder})` : ""}`.trim();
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
  const q = (o.payouts ?? {}) as Record<string, unknown>;
  const payouts: PayoutQueueCounts = {
    autoPending: num(q, "autoPending"),
    autoPendingManual: num(q, "autoPendingManual"),
    autoFailed: num(q, "autoFailed"),
    manualRequested: num(q, "manualRequested"),
    manualApproved: num(q, "manualApproved"),
  };
  return { totals, apps, payouts };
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
