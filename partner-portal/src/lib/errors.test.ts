import { describe, expect, it } from "vitest";
import { ApiError, describeError, isForbidden, splitFieldErrors, toApiError } from "./errors";

describe("API errors", () => {
  it("reads the services' {error, fields} shape with a plain message", () => {
    const e = toApiError(400, JSON.stringify({ error: "validation_failed", fields: { "payload.entryUrl": "must be https" }, extra: 1 }));
    expect(e.code).toBe("validation_failed");
    expect(e.fields).toEqual({ "payload.entryUrl": "must be https" });
    expect(e.details).toEqual({ extra: 1 });
    expect(e.message).toMatch(/Fix the marked fields/);
  });
  it("forward-auth reasons keep their code", () => {
    expect(toApiError(401, JSON.stringify({ error: "aal2_required" })).code).toBe("aal2_required");
    expect(toApiError(401, JSON.stringify({ error: "suspended" })).message).toMatch(/suspended/);
  });
  it("gateway pages and empty bodies get a sensible code", () => {
    expect(toApiError(429, "<html>").code).toBe("rate_limited");
    expect(toApiError(502, "<html>").code).toBe("service_unavailable");
    expect(toApiError(401, "").code).toBe("unauthorized");
    expect(toApiError(500, "").code).toBe("server_error");
  });
  it("a 403 reads as 'your role does not allow this' whatever the code", () => {
    const e = toApiError(403, JSON.stringify({ error: "role_not_allowed_xyz" }));
    expect(isForbidden(e)).toBe(true);
    expect(e.message).toMatch(/role does not allow/);
    expect(isForbidden(new ApiError(404, "not_found"))).toBe(false);
  });
  it("an unknown code with a server message uses the message", () => {
    expect(toApiError(409, JSON.stringify({ error: "weird", message: "Plain text from server" })).message).toBe("Plain text from server");
  });
  it("splits field errors into known inputs and the rest, dropping a prefix", () => {
    const e = new ApiError(400, "validation_failed", { "payload.entryUrl": "bad", "payload.other": "x", message: "y" });
    expect(splitFieldErrors(e, ["entryUrl"], "payload.")).toEqual({ byField: { entryUrl: "bad" }, rest: ["other: x", "message: y"] });
  });
  it("describes anything", () => {
    expect(describeError(new Error("boom"))).toBe("boom");
    expect(describeError({ message: "m" })).toBe("m");
    expect(describeError(42)).toBe("Something went wrong.");
  });
});
