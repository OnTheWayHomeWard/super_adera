import { fill, s } from "../i18n";
import { formatMoney } from "./format";
import type { BalanceRow, Currency, FeeMap, KycStatus, MoneySummary, PayoutAccount, Transaction, Withdrawal } from "./types";

/** The contract's defaults; the server's values win when the summary carries them. */
export const DEFAULT_MIN_WITHDRAWAL: Record<Currency, number> = { USD: 2000, ETB: 50000 };

function num(v: unknown): number {
  return typeof v === "number" && Number.isFinite(v) ? v : 0;
}

function row(raw: Record<string, unknown>): BalanceRow {
  return {
    appId: (raw.appId as string | null | undefined) ?? null,
    currency: raw.currency as Currency,
    pending: num(raw.pending),
    available: num(raw.available),
    reserved: num(raw.reserved),
    lifetimeGross: num(raw.lifetimeGross),
    lifetimeFees: num(raw.lifetimeFees),
    lifetimeNet: num(raw.lifetimeNet),
    lifetimePaidOut: num(raw.lifetimePaidOut),
    nextReleaseAt: (raw.nextReleaseAt as string | null | undefined) ?? null,
    feeBps: typeof raw.feeBps === "number" ? raw.feeBps : null,
  };
}

/** Adds rows of the same currency (for totals when the server only sends per-app rows). */
export function totalsByCurrency(rows: BalanceRow[]): BalanceRow[] {
  const out = new Map<string, BalanceRow>();
  for (const r of rows) {
    const t = out.get(r.currency) ?? { appId: null, currency: r.currency, pending: 0, available: 0, reserved: 0, lifetimeGross: 0, lifetimeFees: 0, lifetimeNet: 0, lifetimePaidOut: 0, nextReleaseAt: null };
    t.pending += r.pending;
    t.available += r.available;
    t.reserved += r.reserved;
    t.lifetimeGross = (t.lifetimeGross ?? 0) + (r.lifetimeGross ?? 0);
    t.lifetimeFees = (t.lifetimeFees ?? 0) + (r.lifetimeFees ?? 0);
    t.lifetimeNet = (t.lifetimeNet ?? 0) + (r.lifetimeNet ?? 0);
    t.lifetimePaidOut = (t.lifetimePaidOut ?? 0) + (r.lifetimePaidOut ?? 0);
    if (r.nextReleaseAt && (!t.nextReleaseAt || r.nextReleaseAt < t.nextReleaseAt)) t.nextReleaseAt = r.nextReleaseAt;
    out.set(r.currency, t);
  }
  return [...out.values()].sort((a, b) => a.currency.localeCompare(b.currency));
}

/**
 * GET /money/summary in whatever of the accepted shapes it comes: {apps, totals, thisMonth}, {items}, or a bare array where
 * rows without appId are totals. Totals are computed when missing.
 */
export function normalizeSummary(raw: unknown): MoneySummary {
  let rows: Record<string, unknown>[] = [];
  let totals: Record<string, unknown>[] | null = null;
  let thisMonth: MoneySummary["thisMonth"] = null;
  let minWithdrawalMinor: MoneySummary["minWithdrawalMinor"];
  let fees: MoneySummary["fees"];
  let autoPayout: MoneySummary["autoPayout"];
  if (Array.isArray(raw)) {
    rows = raw as Record<string, unknown>[];
  } else if (raw && typeof raw === "object") {
    const body = raw as Record<string, unknown>;
    const list = body.apps ?? body.items ?? body.perApp ?? body.rows;
    if (Array.isArray(list)) rows = list as Record<string, unknown>[];
    const t = body.totals ?? body.total;
    if (Array.isArray(t)) totals = t as Record<string, unknown>[];
    thisMonth = (body.thisMonth as MoneySummary["thisMonth"]) ?? null;
    minWithdrawalMinor = body.minWithdrawalMinor as MoneySummary["minWithdrawalMinor"];
    if (body.fees && typeof body.fees === "object" && !Array.isArray(body.fees)) fees = body.fees as MoneySummary["fees"];
    if (body.autoPayout && typeof body.autoPayout === "object") autoPayout = body.autoPayout as MoneySummary["autoPayout"];
  }
  const perApp = rows.filter((r) => r.appId).map(row);
  const totalRows = totals ? totals.map(row) : rows.some((r) => !r.appId) ? rows.filter((r) => !r.appId).map(row) : totalsByCurrency(perApp);
  return { apps: perApp, totals: totalRows, thisMonth, minWithdrawalMinor, fees, autoPayout };
}

/** A payment's payout in one short phrase ("Transferred to Stripe", "Not paid out yet (in your balance)" ...); "-" before it succeeded. */
export function payoutPhrase(tx: Pick<Transaction, "status" | "payoutStatus" | "payout">): string {
  const p = s.money.payout;
  if (tx.status !== "SUCCEEDED") return "-";
  if (tx.payoutStatus === "WITHDRAWN_BY_HAND") return p.byHand;
  return payoutStatusPhrase(tx.payout?.status ?? tx.payoutStatus ?? null, tx.payout?.provider ?? null, tx.payout?.transferred);
}

/** One payout's status in plain words (automatic payouts and requests). */
export function payoutStatusPhrase(status: string | null, provider: string | null | undefined, transferred?: boolean): string {
  const p = s.money.payout;
  switch (status) {
    case null:
      return p.notYet;
    case "PAID":
      return transferred || provider === "stripe" ? p.transferred : p.paid;
    case "PENDING":
      return p.sending;
    case "PENDING_MANUAL":
      return p.manual;
    case "FAILED":
      return p.failed;
    case "REJECTED":
      return p.rejected;
    case "CANCELLED":
      return p.cancelled;
    default:
      return status;
  }
}

/** A payout row's line: the phrase plus the reference (Stripe transfer id or bank reference) when there is one. */
export function withdrawalPhrase(w: Pick<Withdrawal, "status" | "provider" | "transferred" | "reference" | "kind">): string {
  if (w.kind !== "AUTO" && w.status !== "PAID") return "";
  const text = payoutStatusPhrase(w.status, w.provider, w.transferred || (w.status === "PAID" && (w.reference ?? "").startsWith("tr_")));
  return w.reference ? `${text} (${w.reference})` : text;
}

/**
 * Where a currency's money goes now, in a sentence for the Balances page: paid out automatically to the default account, or why
 * it waits (KYC, no approved account, a changed account's 48 hours, payouts paused by Adera).
 */
export function autoPayoutLine(summary: MoneySummary | undefined, accounts: PayoutAccount[], currency: Currency, kycStatus: KycStatus | undefined, now: Date = new Date()): string {
  const m = s.money;
  if (summary?.autoPayout && summary.autoPayout[currency] === false) return fill(m.autoOff, { currency });
  if (kycStatus !== "VERIFIED") return m.autoKyc;
  const def = accounts.find((a) => a.currency === currency && a.isDefault && a.status === "APPROVED");
  if (!def) return fill(m.autoNoAccount, { currency });
  if (!isUsable(def, now)) return fill(m.autoWaiting, { currency, date: new Date(def.usableFrom as string).toLocaleString() });
  const name = def.kind === "STRIPE" ? `Stripe${def.accountMasked ? ` ${def.accountMasked}` : ""}` : `${def.accountMasked ?? ""}`.trim() || "your bank account";
  return fill(m.autoOn, { currency, account: name });
}

/** 450 -> "4.5%", 500 -> "5%"; "-" when unknown. */
export function feePercent(bps: number | null | undefined): string {
  if (typeof bps !== "number" || !Number.isFinite(bps)) return "-";
  return `${Number((bps / 100).toFixed(2))}%`;
}

/**
 * Adera's fee on this app's new payments, one line per currency (card): from the summary's fees, else from the app's balance
 * rows. `currencies` limits it (for example to the app's allowed currencies). Empty when the server sent none.
 */
export function appFeeLines(summary: MoneySummary | undefined, appId: string, currencies?: string[]): { currency: string; method: string; bps: number }[] {
  const fees: FeeMap | undefined = summary?.fees?.[appId];
  const out: { currency: string; method: string; bps: number }[] = [];
  if (fees) {
    for (const [currency, methods] of Object.entries(fees)) {
      for (const [method, bps] of Object.entries(methods ?? {})) if (typeof bps === "number") out.push({ currency, method, bps });
    }
  } else {
    for (const r of summary?.apps ?? []) if (r.appId === appId && typeof r.feeBps === "number") out.push({ currency: r.currency, method: "card", bps: r.feeBps });
  }
  return out.filter((l) => !currencies || currencies.length === 0 || currencies.includes(l.currency)).sort((a, b) => a.currency.localeCompare(b.currency));
}

/** "USD 4.5%, ETB 5%" (card), or null when there is nothing to say. */
export function appFeeText(summary: MoneySummary | undefined, appId: string, currencies?: string[]): string | null {
  const lines = appFeeLines(summary, appId, currencies);
  if (!lines.length) return null;
  return lines.map((l) => `${l.currency} ${feePercent(l.bps)}${l.method === "card" ? "" : ` (${l.method})`}`).join(", ");
}

export function minimumFor(summary: MoneySummary | undefined, currency: Currency): number {
  return summary?.minWithdrawalMinor?.[currency] ?? DEFAULT_MIN_WITHDRAWAL[currency];
}

export function balanceFor(summary: MoneySummary | undefined, appId: string, currency: Currency): BalanceRow | undefined {
  return summary?.apps.find((r) => r.appId === appId && r.currency === currency);
}

/** An account withdrawals can go to right now: APPROVED and past its 48 h waiting time. */
export function isUsable(account: PayoutAccount, now: Date = new Date()): boolean {
  if (account.status !== "APPROVED") return false;
  if (typeof account.usableNow === "boolean" && !account.usableFrom) return account.usableNow;
  return !account.usableFrom || new Date(account.usableFrom).getTime() <= now.getTime();
}

export function usableAccounts(accounts: PayoutAccount[], currency: Currency, now: Date = new Date()): PayoutAccount[] {
  return accounts.filter((a) => a.currency === currency && isUsable(a, now)).sort((a, b) => Number(b.isDefault) - Number(a.isDefault));
}

/** Why a withdrawal in this currency cannot be asked for now (null = it can). Shown before the form, in plain words. */
export function withdrawalBlocker(kycStatus: KycStatus | undefined, accounts: PayoutAccount[], currency: Currency, now: Date = new Date()): string | null {
  if (kycStatus !== "VERIFIED") return s.money.withdrawals.kycBlocked;
  if (usableAccounts(accounts, currency, now).length) return null;
  const waiting = accounts
    .filter((a) => a.currency === currency && a.status === "APPROVED" && a.usableFrom)
    .sort((a, b) => String(a.usableFrom).localeCompare(String(b.usableFrom)))[0];
  if (waiting) return fill(s.money.withdrawals.accountWaiting, { currency, date: new Date(waiting.usableFrom as string).toLocaleString() });
  return fill(s.money.withdrawals.noAccount, { currency });
}

/** Checks a withdrawal amount (minor units) against available and the minimum. null = fine. */
export function amountProblem(amount: number | null, available: number, minimum: number, currency: Currency): string | null {
  if (amount === null || amount <= 0) return s.money.withdrawals.notPositive;
  if (amount < minimum) return fill(s.money.withdrawals.belowMinimum, { amount: formatMoney(minimum, currency) });
  if (amount > available) return fill(s.money.withdrawals.aboveAvailable, { amount: formatMoney(available, currency) });
  return null;
}

/** Running balance for statement lines when the server did not send one (credit +, debit -; or a signed amount). */
export function withRunningBalance<T extends { credit?: number; debit?: number; amount?: number; balance?: number }>(lines: T[], opening = 0): (T & { balance: number })[] {
  let balance = opening;
  return lines.map((l) => {
    if (typeof l.balance === "number") {
      balance = l.balance;
      return { ...l, balance };
    }
    const delta = typeof l.credit === "number" || typeof l.debit === "number" ? (l.credit ?? 0) - (l.debit ?? 0) : (l.amount ?? 0);
    balance += delta;
    return { ...l, balance };
  });
}

/**
 * This month's net per currency, whatever shape it comes in: {count, net: {USD, ETB}} (payment-service: amounts per
 * currency, one count for all), {count, net, currency}, or {USD: {count, net}, ETB: {...}}.
 */
export function thisMonthLines(m: unknown, fallbackCurrency = ""): { count: number | null; perCurrency: { currency: string; net: number }[] } {
  if (!m || typeof m !== "object") return { count: null, perCurrency: [] };
  const o = m as Record<string, unknown>;
  if (o.net && typeof o.net === "object") {
    const nets = Object.entries(o.net as Record<string, unknown>).filter(([, v]) => typeof v === "number") as [string, number][];
    return { count: typeof o.count === "number" ? o.count : null, perCurrency: nets.map(([currency, net]) => ({ currency, net })) };
  }
  if (typeof o.net === "number") {
    return { count: typeof o.count === "number" ? o.count : null, perCurrency: [{ currency: String(o.currency ?? fallbackCurrency), net: o.net }] };
  }
  const entries = Object.entries(o).filter(([, v]) => v && typeof v === "object" && typeof (v as { net?: unknown }).net === "number") as [string, { count?: number; net: number }][];
  const count = entries.reduce((sum, [, v]) => sum + (v.count ?? 0), 0);
  return { count: entries.length ? count : null, perCurrency: entries.map(([currency, v]) => ({ currency, net: v.net })) };
}
