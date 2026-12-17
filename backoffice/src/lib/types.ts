/** Shapes of the admin API answers (see docs/src/08b-staff-api.html). Only the fields the screens use. */
export type Lang = "en" | "am" | "om";
export const LANGS: Lang[] = ["en", "am", "om"];
export type I18n = Partial<Record<Lang, string>>;
export type AppStatus = "DRAFT" | "LIVE" | "PAUSED" | "KILLED";
export const APP_STATUSES: AppStatus[] = ["DRAFT", "LIVE", "PAUSED", "KILLED"];
/** An app can store settings for both; a deployment is exactly one of them (ADERA_ENV) and only that one is active there. */
export type Environment = "DEV" | "PROD";
export const ENVIRONMENTS: Environment[] = ["DEV", "PROD"];

export interface SystemInfo {
  environment: Environment;
}
export type Channel = "SMS" | "EMAIL" | "IN_APP";
export const CHANNELS: Channel[] = ["SMS", "EMAIL", "IN_APP"];

export interface Publisher {
  name: string | null;
  legalName: string | null;
  supportEmail: string | null;
  supportPhone: string | null;
  website: string | null;
}

export interface AppView {
  id: string;
  slug: string;
  name: I18n;
  description: I18n;
  logoImageId: string | null;
  logoUrl: string | null;
  brandColor: string | null;
  categories: string[];
  markets: string[];
  publisher: Publisher;
  entryUrl: string | null;
  allowedOrigins: string[];
  status: AppStatus;
  priority: number;
  ratingAvg: number;
  ratingCount: number;
  extra: Record<string, unknown>;
  /** The owning partner company, when the server includes it. */
  partnerId?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface KeyView {
  keyId: string;
  environment: Environment;
  algorithm: string;
  fingerprint: string;
  label: string | null;
  status: string;
  expiresAt: string | null;
  createdAt: string;
  revokedAt: string | null;
}

export interface CapabilityRow {
  capability: string;
  state: "GRANTED" | "DENIED" | "SUSPENDED";
  purpose: I18n | null;
  updatedAt: string;
}

export interface LimitRow {
  channel: Channel;
  maxPerUserPerDay: number | null;
  maxPerDay: number | null;
  maxDistinctUsersPerDay: number | null;
  maxTotal: number | null;
}

export interface EnvironmentRow {
  environment: Environment;
  allowedCidrs: string[];
  /** Where consent callbacks are sent in this environment; null = none. */
  callbackUrl: string | null;
}

export interface PaymentRow {
  allowedCurrencies: string[];
  allowHold: boolean;
  minAmountMinor: number | null;
  maxAmountMinor: number | null;
}

export interface AppDetail {
  app: AppView;
  capabilities: CapabilityRow[];
  payment: PaymentRow | null;
  notificationLimits: LimitRow[];
  environments: EnvironmentRow[];
  keys: KeyView[];
  /** The app's activity settings when the server includes them (it may not: the Activities tab reads its own path). */
  activitySettings?: ActivitySettings | null;
  /** The partner company that owns the app, when the server includes it. */
  partner?: { id: string; name?: string | null; legalName?: string | null } | null;
}

/** Card types a mini app can show in the Activity tab (docs/src/17-activities.html, section 14). */
export type ActivityType = "info" | "yes_no" | "choice" | "dropdown" | "multi_choice" | "rating" | "text" | "status";
export const ACTIVITY_TYPES: ActivityType[] = ["info", "yes_no", "choice", "dropdown", "multi_choice", "rating", "text", "status"];

/** GET /apps/{appId}/activity-settings (defaults when nothing is saved yet). */
export interface ActivitySettings {
  appId: string;
  enabled: boolean;
  allowedTypes: ActivityType[];
  maxCards: number;
  maxHours: number;
  minRefreshSeconds: number;
  maxCardBytes: number;
  feedUrl: string | null;
  answerUrl: string | null;
  killed: boolean;
  killReason: string | null;
  killedAt: string | null;
  killedBy: string | null;
  updatedAt: string | null;
}

/** GET /activity-settings/global: the switch that stops every app's activities at once. */
export interface ActivityGlobal {
  killAll: boolean;
  reason: string | null;
  updatedAt: string | null;
  updatedBy: string | null;
}

export type ActivityReportStatus = "OPEN" | "DISMISSED" | "ACTIONED";
export const ACTIVITY_REPORT_STATUSES: ActivityReportStatus[] = ["OPEN", "DISMISSED", "ACTIONED"];

/** A user's report of one card, with a copy of the card as the phone showed it. */
export interface ActivityReport {
  id: string;
  appId: string;
  appSlug?: string;
  /** Who reported is never returned: staff see the card, not the person. */
  cardId: string;
  reason: "SPAM" | "MISLEADING" | "OFFENSIVE" | "SCAM" | "OTHER";
  note: string | null;
  card: Record<string, unknown> | null;
  status: ActivityReportStatus;
  resolutionNote: string | null;
  resolvedBy: string | null;
  resolvedAt: string | null;
  createdAt: string;
}

/** One line of GET /apps/{appId}/activity-drops: cards phones refused to show, counted per day and reason. */
export interface ActivityDrop {
  day: string;
  reason: string;
  count: number;
}

export interface CapabilityInfo {
  key: string;
  description: string;
  label: string;
  defaultPurpose: string;
  purposeRequired: boolean;
}

export interface TemplateParam {
  name: string;
  maxLength: number;
  required: boolean;
  allowLinks: boolean;
}

export interface Template {
  id: string;
  appId: string;
  code: string;
  kind: "DIRECT" | "IN_APP";
  category: "TRANSACTIONAL" | "REMINDER" | "PROMOTIONAL";
  params: TemplateParam[];
  content: Partial<Record<Lang, Partial<Record<"title" | "body" | "sms" | "emailSubject" | "emailHtml", string>>>>;
  active: boolean;
  validFrom: string | null;
  expiresAt: string | null;
  version: number;
  usableNow: boolean;
  unusableReason: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface NotificationRow {
  id: string;
  appId?: string;
  externalId: string;
  environment: Environment;
  status: string;
  channel: string;
  reason: string | null;
  attempts: number;
  kind: string;
  createdAt: string;
  completedAt: string | null;
}

export interface NotificationDetail extends NotificationRow {
  appId: string;
  templateId: string;
  templateVersion: number;
  nextAttemptAt: string | null;
  expiresAt: string | null;
  attemptLog: { channel: string; provider: string; outcome: string; errorCode: string | null; at: string }[];
  callbacks: { status: string; attempts: number; lastHttpStatus: number | null; lastError: string | null; nextAttemptAt: string | null }[];
}

export interface UsageRow {
  channel: Channel;
  lifetime: number;
  today: number;
  distinctUsersToday: number;
}

export interface Review {
  id: string;
  appId: string;
  appSlug?: string;
  userId: string;
  rating: number;
  comment: string | null;
  status: "VISIBLE" | "HIDDEN";
  /** Staff-only note on the last hide/restore. */
  moderationReason?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface Report {
  id: string;
  appId: string;
  appSlug?: string;
  userId: string;
  reason: string;
  details: string | null;
  status: "OPEN" | "REVIEWED" | "DISMISSED";
  handledBy: string | null;
  handledAt: string | null;
  /** Staff-only note on the last handling or reopening. */
  handlingReason?: string | null;
  createdAt: string;
}

export interface AuditEvent {
  id: string;
  actorId: string | null;
  actorEmail?: string | null;
  actorRole: string | null;
  action: string;
  targetType: string | null;
  targetId: string | null;
  /** The mini app the entry is about (its keys, reviews, reports and templates included); null for staff or user changes. */
  appId?: string | null;
  meta: Record<string, unknown>;
  ip: string | null;
  at: string;
}

export interface StaffMember {
  id: string;
  email: string;
  role: "VIEWER" | "ADMIN" | "SUPER_ADMIN";
  status: "ACTIVE" | "DISABLED";
  bootstrap?: boolean;
  createdBy?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface UserSummary {
  id: string;
  email: string | null;
  phone: string | null;
  firstName: string | null;
  lastName: string | null;
  status: "ACTIVE" | "SUSPENDED" | "DELETED";
  market: string;
  language: string;
  verificationTier: string;
  createdAt: string;
  lastSeenAt: string | null;
}

export interface UserDetail extends UserSummary {
  masked: boolean;
  gender: string | null;
  dateOfBirth: string | null;
  timezone: string;
  avatarImageId: string | null;
  location: { countryCode: string | null; region: string | null; city: string | null; hasPreciseLocation: boolean; updatedAt: string | null } | null;
  termsAcceptedVersion: string | null;
  termsAcceptedAt: string | null;
  deletedAt: string | null;
  updatedAt: string;
  extra: Record<string, unknown> | null;
  extraKeys?: string[];
  devices: { active: number; total: number; platforms: string[] };
  aliasCount: number;
  mutePreferences: { appId: string; muteInApp: boolean; muteSms: boolean; muteEmail: boolean; updatedAt: string | null }[];
}

export interface DashboardData {
  apps: Record<AppStatus, number> & { total: number };
  reports: { open: number; total: number };
  reviews: { total: number; hidden: number; last7Days: number };
  staff: { active: number; disabled: number };
  draftApps: { id: string; slug: string; name: I18n; missingForLive: string[] }[];
}

export interface NotificationStats {
  total: number;
  last24h: { total: number; byStatus: Record<string, number> };
  byStatus: Record<string, number>;
  byChannel: Record<string, number>;
}

export interface UserStats {
  total: number;
  active: number;
  suspended: number;
  deleted: number;
  createdLast7Days: number;
}

/* ---------- Partner platform (partner-service, /admin/api/v1/partners...) ---------- */

export type PartnerStatus = "ACTIVE" | "SUSPENDED";
export const PARTNER_STATUSES: PartnerStatus[] = ["ACTIVE", "SUSPENDED"];
export type KycStatus = "PENDING" | "VERIFIED" | "REJECTED";
export const KYC_STATUSES: KycStatus[] = ["PENDING", "VERIFIED", "REJECTED"];

/** A list page from the newer services: `{items, nextCursor}` (nextCursor null on the last page). */
export interface CursorPage<T> {
  items: T[];
  nextCursor: string | null;
}

export interface PartnerCompany {
  legalName: string;
  tradeName?: string | null;
  /** ISO 3166-1 alpha-2, for example ET. */
  country: string;
  registrationNumber?: string | null;
  taxId?: string | null;
  address?: string | null;
  website?: string | null;
  email?: string | null;
  phone?: string | null;
}

export interface PartnerOwner {
  memberId: string;
  name: string;
  email: string;
  phone: string | null;
  title: string | null;
  invitedAt: string | null;
  lastSignInAt: string | null;
}

export interface PartnerApp {
  appId: string;
  slug: string;
  name: I18n | string;
}

export interface Partner {
  id: string;
  status: PartnerStatus;
  /** The reason given for the last suspend or unsuspend. */
  statusReason?: string | null;
  kycStatus: KycStatus;
  kycNote: string | null;
  company: PartnerCompany;
  owner: PartnerOwner | null;
  apps: PartnerApp[];
  memberCount: number;
  openRequests: number;
  createdAt: string;
  updatedAt: string;
}

/** Roles a partner's person can have for one app (OWNER is the company owner: every app). */
export type PartnerRole = "OWNER" | "MANAGER" | "DEVELOPER" | "FINANCE" | "VIEWER";

export interface PartnerMember {
  /** partner-service answers memberId; id kept for older answers. */
  memberId?: string;
  id?: string;
  title?: string | null;
  name: string;
  email: string;
  phone?: string | null;
  /** OWNER for the company owner, MEMBER for everyone the owner added. */
  role: "OWNER" | "MEMBER";
  status?: string;
  access: { appId: string; role: PartnerRole }[];
  invitedAt?: string | null;
  lastSignInAt?: string | null;
  createdAt?: string;
}

export type DocumentStatus = "REQUESTED" | "UPLOADED" | "APPROVED" | "REJECTED";

export interface PartnerDocument {
  id: string;
  title: string | null;
  documentTypeId: string | null;
  documentType?: { id: string; name: I18n } | null;
  status: DocumentStatus;
  /** Staff's note when requesting (partner-service: requestNote). */
  requestNote?: string | null;
  note?: string | null;
  hasFile?: boolean;
  /** Staff's note when approving or rejecting. */
  reviewNote?: string | null;
  fileName?: string | null;
  contentType?: string | null;
  sizeBytes?: number | null;
  /** Who uploaded the file: "STAFF" or "PARTNER" (or {kind, name}). */
  uploadedBy?: string | { kind?: string; name?: string | null } | null;
  uploadedAt?: string | null;
  requestedAt?: string | null;
  reviewedAt?: string | null;
  createdAt?: string;
}

export interface DocumentType {
  id: string;
  name: I18n;
  description: string | null;
  active: boolean;
  createdAt?: string;
  updatedAt?: string;
}

export type PartnerRequestType =
  | "CAPABILITY_GRANT"
  | "CAPABILITY_REVOKE"
  | "NOTIFICATION_LIMITS"
  | "ACTIVITY_SETTINGS"
  | "PAYMENT_SETTINGS"
  | "APP_URLS"
  | "APP_IPS"
  | "LISTING"
  | "STATUS";
export const PARTNER_REQUEST_TYPES: PartnerRequestType[] = [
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
export type PartnerRequestStatus = "PENDING" | "APPROVED" | "DECLINED" | "CANCELLED";

export interface PartnerRequestMessage {
  from: "PARTNER" | "STAFF";
  name: string | null;
  text: string;
  at: string;
}

export interface PartnerRequest {
  id: string;
  partnerId: string;
  /** Some answers include the company name so lists need not look it up. */
  partnerName?: string | null;
  appId: string;
  type: PartnerRequestType;
  payload: Record<string, unknown>;
  status: PartnerRequestStatus;
  message: string | null;
  decisionReason: string | null;
  decidedBy: string | null;
  decidedAt: string | null;
  createdBy: { memberId: string; name: string } | null;
  createdAt: string;
  messages: PartnerRequestMessage[];
}

/* ---------- Money (payment-service) ---------- */

export type Currency = "USD" | "ETB";
export const CURRENCIES: Currency[] = ["USD", "ETB"];

export interface MoneyTotals {
  currency: Currency;
  gross: number;
  fees: number;
  net: number;
  pending: number;
  available: number;
  reserved: number;
  paidOut: number;
}

export interface MoneyAppTotals extends MoneyTotals {
  appId: string;
  partnerId?: string | null;
}

/** What needs staff in the payouts queue (counts). */
export interface PayoutQueueCounts {
  autoPending: number;
  autoPendingManual: number;
  autoFailed: number;
  manualRequested: number;
  manualApproved: number;
}

export interface MoneyOverview {
  totals: MoneyTotals[];
  apps: MoneyAppTotals[];
  payouts: PayoutQueueCounts;
}

export type PaymentStatus = "CREATED" | "PROCESSING" | "REQUIRES_ACTION" | "SUCCEEDED" | "FAILED" | "EXPIRED" | "REFUNDED";
export const PAYMENT_STATUSES: PaymentStatus[] = ["CREATED", "PROCESSING", "REQUIRES_ACTION", "SUCCEEDED", "FAILED", "EXPIRED"];

export interface Payment {
  paymentId: string;
  appId: string;
  partnerId?: string | null;
  orderRef: string;
  userAlias?: string | null;
  description?: I18n | null;
  method: string | null;
  cardBrand: string | null;
  cardLast4: string | null;
  currency: Currency;
  amount: number;
  /** The fee rate frozen on the payment when it was created (basis points: 450 = 4.5%). */
  feeBps?: number | null;
  fee: number | null;
  net: number | null;
  status: PaymentStatus;
  provider?: string | null;
  providerRef?: string | null;
  failureReason?: string | null;
  failureCode?: string | null;
  failureMessage?: string | null;
  providerIntentId?: string | null;
  createdAt: string;
  paidAt: string | null;
  availableAt: string | null;
  releasedAt?: string | null;
  /** The automatic payout carrying this payment's net (null: none yet). */
  withdrawalId: string | null;
  /** PAID | PENDING | PENDING_MANUAL | FAILED | REJECTED | CANCELLED, WITHDRAWN_BY_HAND (no payout: the money left by a manual withdrawal), or null. */
  payoutStatus?: string | null;
  payout?: PaymentPayout | null;
  providerChargeId?: string | null;
  /** payment-service sends {type, at}; {status, at, note} is read too. */
  timeline?: { type?: string; status?: string; at: string; note?: string | null }[];
}

/** A payment's automatic payout as the payment lists show it. */
export interface PaymentPayout {
  id: string;
  status: WithdrawalStatus;
  provider: string | null;
  amount: number | null;
  /** Stripe transfer id (tr_...) or the bank reference. */
  reference: string | null;
  paidAt: string | null;
  failureReason: string | null;
  /** Sent to the partner's Stripe account. */
  transferred: boolean;
}

export type PayoutAccountStatus = "PENDING_APPROVAL" | "APPROVED" | "REJECTED" | "NEEDS_STRIPE_ONBOARDING" | "DISABLED";
export const PAYOUT_ACCOUNT_STATUSES: PayoutAccountStatus[] = ["PENDING_APPROVAL", "APPROVED", "REJECTED", "NEEDS_STRIPE_ONBOARDING", "DISABLED"];

export interface PayoutAccount {
  id: string;
  partnerId: string;
  partnerName?: string | null;
  currency: Currency;
  kind: "STRIPE" | "BANK";
  bank: { id: string; name: I18n | string } | null;
  accountMasked: string | null;
  accountHolder: string | null;
  status: PayoutAccountStatus;
  usableFrom: string | null;
  isDefault: boolean;
  rejectReason?: string | null;
  /** Why it has this status (rejection reason, Stripe onboarding state, ...). */
  statusNote?: string | null;
  usableNow?: boolean;
  createdAt?: string;
  stripe?: { accountId: string; detailsSubmitted: boolean; payoutsEnabled: boolean; transfersStatus?: string | null; transfersActive?: boolean } | null;
  stripeAccountId?: string | null;
}

/** PENDING / PENDING_MANUAL are automatic payouts only (being sent / waiting for staff to pay by hand). */
export type WithdrawalStatus = "REQUESTED" | "APPROVED" | "PENDING" | "PENDING_MANUAL" | "PAID" | "REJECTED" | "FAILED" | "CANCELLED";

export interface Withdrawal {
  id: string;
  /** MANUAL: a partner's request; AUTO: made by Adera when a payment succeeded. */
  kind?: "MANUAL" | "AUTO";
  /** AUTO: the payment it pays out. */
  paymentId?: string | null;
  /** AUTO: stripe, or the local provider (placeholder = staff pay by hand). */
  provider?: string | null;
  attempts?: number;
  nextAttemptAt?: string | null;
  transferred?: boolean;
  partnerId: string;
  partnerName?: string | null;
  appId: string;
  currency: Currency;
  amount: number;
  payoutAccount: PayoutAccount | null;
  status: WithdrawalStatus;
  note: string | null;
  rejectReason: string | null;
  decisionNote?: string | null;
  failureReason?: string | null;
  transferId?: string | null;
  reference: string | null;
  requestedBy: { memberId: string; name: string } | null;
  requestedAt: string;
  decidedBy: string | null;
  decidedAt: string | null;
  paidAt: string | null;
}

export interface Bank {
  id: string;
  code: string;
  name: { en: string; am?: string | null };
  accountNumberPattern: string | null;
  accountNumberHint: string | null;
  visible: boolean;
  logoUrl?: string | null;
}

export interface PaymentSettings {
  stripeEnabled: boolean;
  paymentsKillAll: boolean;
  holdDays: number;
  /** Fee in basis points per currency and method: 500 = 5%. */
  feeBps: Partial<Record<Currency, Record<string, number>>>;
  minWithdrawalMinor: Partial<Record<Currency, number>>;
  /** Pay each payment's net out automatically when it succeeds, per currency (default on). */
  autoPayout?: Partial<Record<Currency, boolean>>;
  updatedAt?: string | null;
  updatedBy?: string | null;
}

/** Fee in basis points per currency and payment method: {USD: {card: 500}}. */
export type FeeMap = Partial<Record<Currency, Record<string, number>>>;

/** One app's fees: the general fee, the app's own fees (only where Adera set one) and what its new payments get. */
export interface AppFees {
  general: FeeMap;
  overrides: FeeMap;
  effective: FeeMap;
}

export interface AppMoneyBalance {
  currency: Currency;
  pending: number;
  available: number;
  /** In a withdrawal not paid yet. */
  reserved: number;
  paidOut: number;
  lifetimeGross: number;
  lifetimeFees: number;
  lifetimeNet: number;
  nextReleaseAt?: string | null;
}

/** GET money/apps/{appId}. */
export interface AppMoney {
  appId: string;
  fees: AppFees;
  balances: AppMoneyBalance[];
  counts: { payments: number; succeeded: number; failed: number };
}

/** GET money/app-fees: one item per app, currency and method that has its own fee. */
export interface AppFeeOverride {
  appId: string;
  currency: Currency;
  method: string;
  feeBps: number;
  updatedAt: string;
  updatedBy: string | null;
}
