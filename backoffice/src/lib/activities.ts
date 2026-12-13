/** Activities (cards in the super app's Activity tab): wording and small pure helpers for the staff screens. */
import { ACTIVITY_TYPES, type ActivityDrop, type ActivityReport, type ActivitySettings, type ActivityType } from "./types";

/** One line per card type, shown next to its checkbox. */
export const ACTIVITY_TYPE_HELP: Record<ActivityType, string> = {
  info: "A message with an optional button that opens the mini app. Nothing to answer.",
  yes_no: "A question with exactly two answers, for example Yes and No.",
  choice: "Pick one of 2 to 6 buttons.",
  dropdown: "Pick one of 2 to 20 options from a list, then press the button.",
  multi_choice: "Tick several of 2 to 10 options.",
  rating: "3 to 5 stars, with an optional comment.",
  text: "A short written answer (at most 500 characters).",
  status: "Progress in 2 to 8 steps, for example an order on its way. Nothing to answer.",
};

/** Why the phone refused to show a card (the reasons phones count in POST /api/v1/activity-drops). */
export const DROP_REASON_HELP: Record<string, string> = {
  type_not_allowed: "The card type is not approved for this app.",
  expiry_too_long: "The card stays longer than the max hours.",
  too_large: "The card is bigger than the max card size.",
  over_max_cards: "The feed sent more cards than the max cards.",
  invalid_card: "The card breaks the card format (missing or wrong fields).",
  feed_error: "The feed answered with an error.",
  feed_timeout: "The feed did not answer within 1.5 seconds.",
};

/** The numbers staff may set, with the ranges the server accepts. */
export const ACTIVITY_LIMITS = {
  maxCards: { min: 1, max: 10, label: "Max cards", help: "How many cards of this app one user sees at a time (1 to 10)." },
  maxHours: { min: 1, max: 720, label: "Max hours", help: "How long one card may stay, in hours (1 to 720). A card that asks for longer is not shown." },
  minRefreshSeconds: { min: 30, max: 3600, label: "Min refresh (seconds)", help: "The phone asks the feed at most this often (30 to 3600)." },
  maxCardBytes: { min: 512, max: 8192, label: "Max card size (bytes)", help: "The largest card JSON the phone accepts (512 to 8192)." },
} as const;

export type ActivityLimitKey = keyof typeof ACTIVITY_LIMITS;

export const ACTIVITY_DEFAULTS = { enabled: false, allowedTypes: [] as ActivityType[], maxCards: 3, maxHours: 24, minRefreshSeconds: 120, maxCardBytes: 4096 };

export type ActivityState = "OFF" | "ON" | "KILLED";

/** KILLED wins over everything; otherwise the enabled switch decides. No settings saved = OFF. */
export function activityState(settings: Pick<ActivitySettings, "enabled" | "killed"> | null | undefined): ActivityState {
  if (!settings) return "OFF";
  if (settings.killed) return "KILLED";
  return settings.enabled ? "ON" : "OFF";
}

/** Feed and answer URL rule (same as the entry URL): https, or http only for localhost and 127.0.0.1; at most 500 characters. Empty = none. */
export function activityUrlProblem(value: string | null | undefined): string | null {
  const url = (value ?? "").trim();
  if (!url) return null;
  if (url.length > 500) return "At most 500 characters.";
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    return "Not a valid URL: it needs https:// and a host.";
  }
  if (!parsed.hostname) return "The URL needs a host.";
  if (parsed.username || parsed.password) return "No user name or password in the URL.";
  const local = parsed.hostname === "localhost" || parsed.hostname === "127.0.0.1";
  if (parsed.protocol === "https:") return null;
  if (parsed.protocol === "http:" && local) return null;
  return "Must start with https:// (http:// is accepted only for localhost and 127.0.0.1).";
}

export interface ActivityFormValues {
  enabled: boolean;
  allowedTypes: ActivityType[];
  maxCards: number | null;
  maxHours: number | null;
  minRefreshSeconds: number | null;
  maxCardBytes: number | null;
  feedUrl: string | null;
  answerUrl: string | null;
}

/** The form's starting values: the saved settings, or the defaults. */
export function activityFormValues(s: ActivitySettings | null | undefined): ActivityFormValues {
  return {
    enabled: s?.enabled ?? ACTIVITY_DEFAULTS.enabled,
    allowedTypes: s?.allowedTypes ?? ACTIVITY_DEFAULTS.allowedTypes,
    maxCards: s?.maxCards ?? ACTIVITY_DEFAULTS.maxCards,
    maxHours: s?.maxHours ?? ACTIVITY_DEFAULTS.maxHours,
    minRefreshSeconds: s?.minRefreshSeconds ?? ACTIVITY_DEFAULTS.minRefreshSeconds,
    maxCardBytes: s?.maxCardBytes ?? ACTIVITY_DEFAULTS.maxCardBytes,
    feedUrl: s?.feedUrl ?? "",
    answerUrl: s?.answerUrl ?? "",
  };
}

/** The PUT body: types in the catalogue order (unknown ones dropped), trimmed URLs (empty = null), empty numbers = defaults. */
export function activitySettingsBody(v: ActivityFormValues) {
  const url = (u: string | null | undefined) => (u && u.trim() ? u.trim() : null);
  const chosen = new Set(v.allowedTypes ?? []);
  return {
    enabled: !!v.enabled,
    allowedTypes: ACTIVITY_TYPES.filter((t) => chosen.has(t)),
    maxCards: v.maxCards ?? ACTIVITY_DEFAULTS.maxCards,
    maxHours: v.maxHours ?? ACTIVITY_DEFAULTS.maxHours,
    minRefreshSeconds: v.minRefreshSeconds ?? ACTIVITY_DEFAULTS.minRefreshSeconds,
    maxCardBytes: v.maxCardBytes ?? ACTIVITY_DEFAULTS.maxCardBytes,
    feedUrl: url(v.feedUrl),
    answerUrl: url(v.answerUrl),
  };
}

/** Total dropped cards per reason, largest first. */
export function dropTotals(rows: ActivityDrop[] | null | undefined): { reason: string; count: number }[] {
  const totals = new Map<string, number>();
  for (const r of rows ?? []) totals.set(r.reason, (totals.get(r.reason) ?? 0) + (Number(r.count) || 0));
  return [...totals.entries()].map(([reason, count]) => ({ reason, count })).sort((a, b) => b.count - a.count || a.reason.localeCompare(b.reason));
}

/** One page of the report queue. The server may answer a plain list or `{items, nextCursor}`; both are read. */
export function reportPage(data: unknown): { items: ActivityReport[]; nextCursor: string | null } {
  if (Array.isArray(data)) return { items: data as ActivityReport[], nextCursor: null };
  if (data && typeof data === "object") {
    const o = data as Record<string, unknown>;
    const list = o.items ?? o.reports ?? o.data;
    const next = o.nextCursor ?? o.cursor ?? null;
    return { items: Array.isArray(list) ? (list as ActivityReport[]) : [], nextCursor: typeof next === "string" && next ? next : null };
  }
  return { items: [], nextCursor: null };
}

/** Card text is plain text or {en, am, om}: English first, then any other language. */
export function cardText(value: unknown): string {
  if (typeof value === "string") return value;
  if (typeof value === "number") return String(value);
  if (value && typeof value === "object" && !Array.isArray(value)) {
    const o = value as Record<string, unknown>;
    const pick = [o.en, o.am, o.om, ...Object.values(o)].find((v) => typeof v === "string" && v);
    return typeof pick === "string" ? pick : "";
  }
  return "";
}

export interface CardPreview {
  type: string;
  title: string;
  body: string;
  /** Option labels (yes_no, choice, dropdown, multi_choice). */
  options: string[];
  /** Status steps, with the current one marked. */
  steps: { label: string; current: boolean; done: boolean }[];
  stars: number | null;
  placeholder: string;
  button: string;
  image: string;
  /** The user's answer as one line, if the card has one. */
  answer: string;
  expiresAt: string;
}

/** What a reported card looked like, read defensively: the copy comes from a phone and may be incomplete. */
export function cardPreview(card: unknown): CardPreview {
  const c = (card && typeof card === "object" && !Array.isArray(card) ? card : {}) as Record<string, unknown>;
  const list = (v: unknown): Record<string, unknown>[] => (Array.isArray(v) ? v.filter((x): x is Record<string, unknown> => !!x && typeof x === "object") : []);
  const type = typeof c.type === "string" ? c.type : "unknown";
  const current = typeof c.current === "number" ? c.current : -1;
  const button = c.button && typeof c.button === "object" ? cardText((c.button as Record<string, unknown>).label) : "";
  const image = typeof c.image === "string" && c.image.startsWith("https://") ? c.image : "";
  let stars: number | null = null;
  if (type === "rating") stars = typeof c.stars === "number" && c.stars >= 3 && c.stars <= 5 ? c.stars : 5;
  return {
    type,
    title: cardText(c.title),
    body: cardText(c.body),
    options: list(c.options).map((o) => cardText(o.label) || cardText(o.value)),
    steps: list(c.steps).map((s, i) => ({ label: cardText(s.label), current: i === current, done: i < current })),
    stars,
    placeholder: cardText(c.placeholder),
    button,
    image,
    answer: answerText(c.answer),
    expiresAt: typeof c.expiresAt === "string" ? c.expiresAt : "",
  };
}

function answerText(answer: unknown): string {
  if (!answer || typeof answer !== "object") return "";
  const a = answer as Record<string, unknown>;
  if (typeof a.value === "string") return a.value;
  if (Array.isArray(a.values)) return a.values.map(String).join(", ");
  if (typeof a.stars === "number") return `${a.stars} stars${typeof a.comment === "string" && a.comment ? `: ${a.comment}` : ""}`;
  if (typeof a.text === "string") return a.text;
  return JSON.stringify(a);
}
