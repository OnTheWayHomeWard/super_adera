import { s } from "../i18n";
import type { AppRole, TeamMember } from "./types";

export function memberIdOf(m: TeamMember): string {
  return m.memberId ?? m.id ?? "";
}

/** The access rows of the member form: at least one, each app once, a role for each. null = fine. */
export function accessProblem(rows: { appId?: string; role?: AppRole }[] | undefined): string | null {
  const filled = (rows ?? []).filter((r) => r && (r.appId || r.role));
  if (!filled.length) return s.team.noAccess;
  if (filled.some((r) => !r.appId || !r.role)) return s.requests.validation.required;
  const ids = filled.map((r) => r.appId);
  if (new Set(ids).size !== ids.length) return "Each app only once";
  return null;
}

/** Loose phone check: + and 8 to 15 digits (spaces allowed while typing). Empty is fine (optional). */
export function phoneProblem(value: string | undefined): string | null {
  const v = (value ?? "").replace(/[\s-]/g, "");
  if (!v) return null;
  return /^\+\d{8,15}$/.test(v) ? null : s.team.phoneHint;
}

/** INVITED until the first sign-in (the server's status wins when it sends one). */
export function memberStatus(m: TeamMember): string {
  return m.status ?? (m.lastSignInAt ? "ACTIVE" : "INVITED");
}

export function teamList(raw: unknown): TeamMember[] {
  if (Array.isArray(raw)) return raw as TeamMember[];
  const body = (raw ?? {}) as { items?: unknown; members?: unknown };
  const list = body.items ?? body.members;
  return Array.isArray(list) ? (list as TeamMember[]) : [];
}
