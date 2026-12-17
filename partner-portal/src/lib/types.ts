/** Shapes of the partner API answers (partner-service and payment-service). Optional where the contract leaves it open. */
export type Lang = "en" | "am" | "om";
export type I18n = Partial<Record<Lang, string>>;
export type Currency = "USD" | "ETB";
export const CURRENCIES: Currency[] = ["USD", "ETB"];

export type AppRole = "OWNER" | "MANAGER" | "DEVELOPER" | "FINANCE" | "VIEWER";
export const MEMBER_ROLES: Exclude<AppRole, "OWNER">[] = ["MANAGER", "DEVELOPER", "FINANCE", "VIEWER"];
export type KycStatus = "PENDING" | "VERIFIED" | "REJECTED";
export type AppStatus = "DRAFT" | "LIVE" | "PAUSED" | "KILLED";

export interface Company {
  legalName?: string | null;
  tradeName?: string | null;
  country?: string | null;
  registrationNumber?: string | null;
  taxId?: string | null;
  address?: string | null;
  website?: string | null;
  email?: string | null;
  phone?: string | null;
}

export interface MeApp {
  appId: string;
  slug: string;
  name: string | I18n;
  logoUrl?: string | null;
  status: AppStatus | string;
  role: AppRole;
}

export interface Me {
  member: { id: string; name: string; email: string; phone?: string | null; role: "OWNER" | "MEMBER" };
  partner: { id: string; company: Company; status: "ACTIVE" | "SUSPENDED"; kycStatus: KycStatus; kycNote?: string | null; kycMissing?: string[] };
  apps: MeApp[];
  abilities?: Record<string, string[]>;
}

export interface Paged<T> {
  items: T[];
  nextCursor?: string | null;
}

export interface Environment {
  environment: string;
  allowedCidrs?: string[];
  allowedIps?: string[];
  callbackUrl?: string | null;
  active?: boolean;
}

export interface NotificationLimit {
  channel: string;
  maxPerUserPerDay: number | null;
  maxPerDay: number | null;
  maxDistinctUsersPerDay: number | null;
  maxTotal: number | null;
  /** Today's usage when the server knows it (null = not available). */
  usedToday?: number | null;
}

export interface NotificationUsage {
  channel: string;
  today?: number;
  distinctUsersToday?: number;
  lifetime?: number;
}

export interface ActivitySettings {
  enabled: boolean;
  allowedTypes: string[];
  maxCards: number;
  maxHours: number;
  minRefreshSeconds: number;
  maxCardBytes: number;
  feedUrl: string | null;
  answerUrl: string | null;
  killed?: boolean;
}

export interface PaymentSettings {
  allowedCurrencies: string[];
  minAmountMinor: number | null;
  maxAmountMinor: number | null;
}

export interface AppConfig {
  appId: string;
  slug?: string;
  status: AppStatus | string;
  listing?: { name?: string | I18n; description?: string | I18n; category?: string | string[] | null; languages?: string[]; logoUrl?: string | null };
  entryUrl?: string | null;
  allowedOrigins?: string[];
  allowedIps?: string[];
  callbackUrl?: string | null;
  environments?: Environment[];
  /** The environment this deployment runs (DEV or PROD); its row is the one in use. */
  environment?: string;
  notificationLimits?: NotificationLimit[];
  notificationUsage?: NotificationUsage[];
  activitySettings?: ActivitySettings | null;
  paymentSettings?: PaymentSettings | null;
}

export interface Capability {
  key: string;
  label: string;
  group: string;
  state: "GRANTED" | "NOT_GRANTED" | string;
  purpose?: I18n | null;
  sensitive?: boolean;
}

export interface UserStats {
  total: number;
  active7d: number;
  active30d: number;
  newLast30d: number;
  byCapability: { key: string; granted: number; denied: number; notAsked: number }[];
}

export type ConsentState = "GRANTED" | "DENIED" | "NOT_ASKED";
export interface AppUser {
  alias: string;
  firstOpenedAt?: string | null;
  lastOpenedAt?: string | null;
  consents: Record<string, ConsentState>;
}

export interface Review {
  id: string;
  rating: number;
  text?: string | null;
  createdAt: string;
  status?: string;
  alias?: string | null;
}

export interface ReviewPage extends Paged<Review> {
  average?: number | null;
  count?: number;
}

export interface AppReport {
  id: string;
  kind: "APP" | "ACTIVITY_CARD" | string;
  reason: string;
  note?: string | null;
  status: string;
  createdAt: string;
}

export type RequestType =
  | "CAPABILITY_GRANT"
  | "CAPABILITY_REVOKE"
  | "NOTIFICATION_LIMITS"
  | "ACTIVITY_SETTINGS"
  | "PAYMENT_SETTINGS"
  | "APP_URLS"
  | "APP_IPS"
  | "LISTING"
  | "STATUS";
export type RequestStatus = "PENDING" | "APPROVED" | "DECLINED" | "CANCELLED";

export interface ChangeRequest {
  id: string;
  partnerId: string;
  appId: string;
  type: RequestType;
  payload: Record<string, unknown>;
  status: RequestStatus;
  message?: string | null;
  decisionReason?: string | null;
  decidedBy?: string | null;
  decidedAt?: string | null;
  createdBy?: { memberId: string; name: string } | null;
  createdAt: string;
  messages?: { from: "PARTNER" | "STAFF"; name?: string | null; text: string; at: string }[];
}

export interface TeamMember {
  memberId?: string;
  id?: string;
  name: string;
  email: string;
  phone?: string | null;
  role: "OWNER" | "MEMBER";
  status?: string;
  access: { appId: string; role: AppRole }[];
  invitedAt?: string | null;
  lastSignInAt?: string | null;
}

export interface DocumentSlot {
  id: string;
  title?: string | null;
  documentType?: { id: string; name: I18n | string } | null;
  note?: string | null;
  requestNote?: string | null;
  status?: string;
  requestedAt?: string | null;
}

export interface PartnerDocument {
  id: string;
  title: string;
  documentType?: { id: string; name: I18n | string } | null;
  status: string;
  reviewNote?: string | null;
  uploadedAt?: string | null;
  createdAt?: string | null;
  uploadedBy?: string | { name?: string } | null;
  contentType?: string | null;
  size?: number | null;
  sizeBytes?: number | null;
  hasFile?: boolean;
  fileName?: string | null;
  requestNote?: string | null;
  requestId?: string | null;
}

export interface Session {
  id: string;
  current?: boolean;
  authenticatedAt?: string | null;
  createdAt?: string | null;
  expiresAt?: string | null;
  ipAddress?: string | null;
  userAgent?: string | null;
  devices?: { ipAddress?: string | null; userAgent?: string | null; location?: string | null }[];
}

export interface AuditEntry {
  id: string;
  at?: string;
  createdAt?: string;
  actor?: { memberId?: string; name?: string | null; email?: string | null } | null;
  actorName?: string | null;
  memberName?: string | null;
  memberId?: string | null;
  action: string;
  targetType?: string | null;
  targetId?: string | null;
  appId?: string | null;
  meta?: Record<string, unknown> | null;
}

/* ---------- money ---------- */

export interface BalanceRow {
  appId?: string | null;
  currency: Currency;
  pending: number;
  available: number;
  reserved: number;
  lifetimeGross?: number;
  lifetimeFees?: number;
  lifetimeNet?: number;
  lifetimePaidOut?: number;
  nextReleaseAt?: string | null;
  /** Adera's card fee for this app's NEW payments in this currency, in basis points (450 = 4.5%). */
  feeBps?: number | null;
}

/** Fee in basis points per currency and payment method: {USD: {card: 450}}. */
export type FeeMap = Partial<Record<Currency, Record<string, number>>>;

export interface MoneySummary {
  apps: BalanceRow[];
  /** Per app id: the fee its new payments get (the app's own fee when Adera set one, else the general fee). */
  fees?: Record<string, FeeMap>;
  totals: BalanceRow[];
  thisMonth?: { count: number; gross: number; fees: number; net: number; currency?: Currency } | Record<string, { count: number; gross: number; fees: number; net: number }> | null;
  minWithdrawalMinor?: Partial<Record<Currency, number>>;
  /** Whether each currency's money is paid out automatically when a payment succeeds (Adera's switch; default on). */
  autoPayout?: Partial<Record<Currency, boolean>>;
}

export interface Transaction {
  paymentId: string;
  appId: string;
  orderRef: string;
  method?: string | null;
  cardBrand?: string | null;
  cardLast4?: string | null;
  currency: Currency;
  amount: number;
  fee: number;
  net: number;
  status: string;
  createdAt: string;
  paidAt?: string | null;
  availableAt?: string | null;
  /** The automatic payout carrying this payment's net. */
  withdrawalId?: string | null;
  /** PAID | PENDING | PENDING_MANUAL | FAILED | REJECTED | CANCELLED, WITHDRAWN_BY_HAND, or null (not paid out yet). */
  payoutStatus?: string | null;
  payout?: { id: string; status: string; provider?: string | null; amount?: number | null; reference?: string | null; paidAt?: string | null; failureReason?: string | null; transferred?: boolean } | null;
  description?: I18n | null;
  timeline?: { at: string; type?: string; status?: string; event?: string; note?: string | null }[];
}

export interface StatementLine {
  id?: string;
  at: string;
  kind?: string;
  description?: string | null;
  reference?: string | null;
  amount?: number;
  credit?: number;
  debit?: number;
  balance?: number;
  paymentId?: string | null;
  withdrawalId?: string | null;
}

export interface Bank {
  id: string;
  code: string;
  name: I18n | string;
  logoUrl?: string | null;
  accountNumberPattern?: string | null;
  accountNumberHint?: string | null;
}

export type PayoutStatus = "PENDING_APPROVAL" | "APPROVED" | "REJECTED" | "NEEDS_STRIPE_ONBOARDING" | "DISABLED";
export interface PayoutAccount {
  id: string;
  partnerId?: string;
  currency: Currency;
  kind: "STRIPE" | "BANK";
  bank?: { id: string; name: I18n | string } | null;
  accountMasked?: string | null;
  accountHolder?: string | null;
  status: PayoutStatus | string;
  usableFrom?: string | null;
  isDefault: boolean;
  rejectReason?: string | null;
  /** Staff's note on approval or rejection. */
  statusNote?: string | null;
  /** The server's own "usable right now" (APPROVED and past usableFrom). */
  usableNow?: boolean;
  stripe?: { accountId?: string; detailsSubmitted?: boolean; payoutsEnabled?: boolean; transfersStatus?: string | null; transfersActive?: boolean } | null;
}

export type WithdrawalStatus = "REQUESTED" | "APPROVED" | "PENDING" | "PENDING_MANUAL" | "PAID" | "REJECTED" | "FAILED" | "CANCELLED";
export interface Withdrawal {
  id: string;
  /** AUTO: paid out automatically when a payment succeeded; MANUAL: a withdrawal you asked for. */
  kind?: "AUTO" | "MANUAL";
  paymentId?: string | null;
  provider?: string | null;
  transferred?: boolean;
  partnerId?: string;
  appId: string;
  currency: Currency;
  amount: number;
  payoutAccount?: PayoutAccount | null;
  status: WithdrawalStatus | string;
  note?: string | null;
  rejectReason?: string | null;
  failureReason?: string | null;
  reference?: string | null;
  requestedBy?: { memberId: string; name: string } | null;
  requestedAt: string;
  decidedBy?: string | null;
  decidedAt?: string | null;
  paidAt?: string | null;
}
