import { fill, s } from "../i18n";

/**
 * "May I ask for a sign-in code for this address?" asked BEFORE Kratos is told to send one (POST /public/v1/login-codes/check).
 * The server's per-address limit drops codes silently; asking first keeps the screen honest. The check counts requests for any
 * address the same way, so it never reveals whether an account exists.
 */
export interface CodeAllowance {
  allowed: boolean;
  limitPerHour: number;
  limitPerDay: number;
  remainingThisHour: number;
  remainingToday: number;
  retryAfterSeconds: number;
}

type Fetcher = (input: string, init?: RequestInit) => Promise<Response>;

/** Returns null when the check itself could not be answered (then sign-in simply goes on: the server still enforces the limit). */
export async function checkCodeAllowance(identifier: string, fetcher: Fetcher = (...a) => fetch(...a)): Promise<CodeAllowance | null> {
  try {
    const res = await fetcher("/public/v1/login-codes/check", {
      method: "POST",
      headers: { "content-type": "application/json", accept: "application/json" },
      body: JSON.stringify({ identifier }),
    });
    if (res.status !== 200 && res.status !== 429) return null;
    const body = (await res.json()) as Partial<CodeAllowance>;
    if (typeof body.limitPerHour !== "number") return null;
    return {
      allowed: res.status === 200,
      limitPerHour: body.limitPerHour,
      limitPerDay: body.limitPerDay ?? 0,
      remainingThisHour: body.remainingThisHour ?? 0,
      remainingToday: body.remainingToday ?? 0,
      retryAfterSeconds: body.retryAfterSeconds ?? 0,
    };
  } catch {
    return null;
  }
}

/** "about 12 minutes", "1 hour 5 minutes", "45 seconds" */
export function waitText(seconds: number): string {
  if (seconds < 90) return `${Math.max(1, Math.round(seconds))} seconds`;
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return `${minutes} minutes`;
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return m === 0 ? `${h} hour${h === 1 ? "" : "s"}` : `${h} hour${h === 1 ? "" : "s"} ${m} minutes`;
}

export function refusedText(a: CodeAllowance): string {
  return fill(s.login.refused, { perHour: a.limitPerHour, perDay: a.limitPerDay, wait: waitText(a.retryAfterSeconds) });
}

export function sentText(email: string, a: CodeAllowance | null): string {
  const limit = a ? fill(s.login.sentLimit, { perHour: a.limitPerHour, left: a.remainingThisHour }) : "";
  return fill(s.login.sent, { email }) + s.login.sentTail + limit;
}
