import { s } from "../i18n";

/** One error type for everything the API can answer, built from the services' `{"error": code, "fields": {...}}` shape. */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly fields: Record<string, string>;
  readonly details: Record<string, unknown>;

  constructor(status: number, code: string, fields: Record<string, string> = {}, details: Record<string, unknown> = {}) {
    super(messageFor(status, code, details));
    this.name = "ApiError";
    this.status = status;
    this.code = code;
    this.fields = fields;
    this.details = details;
  }

  /** 403 for "your role may not": screens show a calm notice instead of a red error. */
  get forbidden(): boolean {
    return this.status === 403;
  }
}

function messageFor(status: number, code: string, details: Record<string, unknown>): string {
  const known = s.errors[code];
  if (known) return known;
  if (typeof details.message === "string" && details.message) return details.message;
  if (status === 403) return s.errors.forbidden;
  return code || s.errors.generic;
}

export function describeError(error: unknown): string {
  if (error instanceof Error) return error.message;
  if (error && typeof error === "object" && "message" in error) return String((error as { message: unknown }).message);
  return s.errors.generic;
}

export function isForbidden(error: unknown): boolean {
  return error instanceof ApiError && error.status === 403;
}

/**
 * Turns an HTTP answer into an ApiError. Handles our JSON shape, plain-HTML answers from the gateway (the 429 page,
 * 502/503/504 when a service is down) and empty bodies.
 */
export function toApiError(status: number, text: string): ApiError {
  let json: unknown = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = null;
  }
  if (status === 429) return new ApiError(429, "rate_limited");
  if (json && typeof json === "object" && !Array.isArray(json)) {
    const body = json as Record<string, unknown>;
    if (typeof body.error === "string") {
      const fields: Record<string, string> = {};
      const details: Record<string, unknown> = {};
      for (const [key, value] of Object.entries(body)) {
        if (key === "error") continue;
        if (key === "fields" && value && typeof value === "object") {
          for (const [field, message] of Object.entries(value as Record<string, unknown>)) fields[field] = String(message);
        } else {
          details[key] = value;
        }
      }
      return new ApiError(status, body.error, fields, details);
    }
  }
  if (status === 401) return new ApiError(401, "unauthorized");
  if (status === 403) return new ApiError(403, "forbidden");
  if (status === 404) return new ApiError(404, "not_found");
  if (status === 502 || status === 503 || status === 504) return new ApiError(status, "service_unavailable");
  return new ApiError(status, status >= 500 ? "server_error" : "invalid_request");
}

/**
 * Field errors for a form, from validation_failed. Keys can be dotted paths such as `payload.entryUrl`; the form shows
 * each message next to its input (the prefix is dropped when asked), anything without an input is returned in `rest`.
 */
export function splitFieldErrors(error: unknown, knownFields: readonly string[], prefix = ""): { byField: Record<string, string>; rest: string[] } {
  const byField: Record<string, string> = {};
  const rest: string[] = [];
  if (error instanceof ApiError) {
    for (const [raw, message] of Object.entries(error.fields)) {
      const field = prefix && raw.startsWith(prefix) ? raw.slice(prefix.length) : raw;
      if (knownFields.includes(field)) byField[field] = message;
      else rest.push(`${field}: ${message}`);
    }
  }
  return { byField, rest };
}
