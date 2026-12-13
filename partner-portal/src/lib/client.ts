import { ApiError, toApiError } from "./errors";
import { clearSession, getToken } from "./session";

/** Everything is same-origin: the gateway serves this portal and the API (dev: the Vite proxy does the same). */
export const PARTNER_BASE = "/partner/api/v1";

export type Query = Record<string, string | number | boolean | null | undefined>;

export interface RequestOptions {
  method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
  query?: Query;
  body?: unknown;
  form?: FormData;
  signal?: AbortSignal;
  headers?: Record<string, string>;
  /** Skip the global "go to sign-in" reaction (used by the sign-in screens themselves). */
  quiet?: boolean;
}

/** What the app shell does when the gateway says the session is no good (forward-auth answers 401 with a reason). */
export type AuthEvent = { type: "unauthorized" } | { type: "aal2_required" } | { type: "not_partner" } | { type: "suspended" };
type Listener = (event: AuthEvent) => void;
const listeners = new Set<Listener>();

export function onAuthEvent(listener: Listener): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function emit(event: AuthEvent): void {
  listeners.forEach((l) => l(event));
}

export function buildUrl(path: string, query?: Query): string {
  const url = path.startsWith("http") || path.startsWith("/") ? path : `${PARTNER_BASE}/${path}`;
  if (!query) return url;
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null && value !== "") params.set(key, String(value));
  }
  const text = params.toString();
  return text ? `${url}${url.includes("?") ? "&" : "?"}${text}` : url;
}

/** Tells the app shell about 401 answers. A 403 is NOT a session problem (the role may not do it): screens handle it. */
export function reactToAuthFailure(error: ApiError): void {
  if (error.status !== 401) return;
  if (error.code === "aal2_required") {
    emit({ type: "aal2_required" });
    return;
  }
  clearSession();
  if (error.code === "not_partner") emit({ type: "not_partner" });
  else if (error.code === "suspended") emit({ type: "suspended" });
  else emit({ type: "unauthorized" });
}

function headersFor(options: RequestOptions, json: boolean): Record<string, string> {
  const headers: Record<string, string> = { Accept: "application/json", ...(options.headers ?? {}) };
  const token = getToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  if (json) headers["Content-Type"] = "application/json";
  return headers;
}

async function send(path: string, options: RequestOptions): Promise<Response> {
  let body: BodyInit | undefined;
  const json = !options.form && options.body !== undefined;
  if (options.form) body = options.form;
  else if (json) body = JSON.stringify(options.body);
  try {
    return await fetch(buildUrl(path, options.query), { method: options.method ?? "GET", headers: headersFor(options, json), body, signal: options.signal });
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === "AbortError") throw cause;
    throw new ApiError(0, "network_error");
  }
}

async function failed(response: Response, options: RequestOptions): Promise<never> {
  const error = toApiError(response.status, await response.text());
  if (!options.quiet) reactToAuthFailure(error);
  throw error;
}

export async function api<T = unknown>(path: string, options: RequestOptions = {}): Promise<T> {
  const response = await send(path, options);
  if (!response.ok) return failed(response, options);
  const text = await response.text();
  if (!text) return null as T;
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new ApiError(response.status, "server_error");
  }
}

/** A file answer (CSV export, document): the body as a Blob and the name the server suggests. */
export async function apiBlob(path: string, options: RequestOptions = {}): Promise<{ blob: Blob; filename: string | null; contentType: string }> {
  const response = await send(path, options);
  if (!response.ok) return failed(response, options);
  const disposition = response.headers.get("Content-Disposition") ?? "";
  const match = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition);
  return { blob: await response.blob(), filename: match ? decodeURIComponent(match[1]) : null, contentType: response.headers.get("Content-Type") ?? "" };
}
