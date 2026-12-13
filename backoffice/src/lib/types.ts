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
