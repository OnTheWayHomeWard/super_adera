import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { api, apiBlob, buildUrl, onAuthEvent, type AuthEvent } from "./client";
import { ApiError } from "./errors";
import { getSession, resetSessionCacheForTests, saveSession } from "./session";

function respond(status: number, body: unknown, headers: Record<string, string> = {}) {
  return vi.fn().mockResolvedValue(new Response(typeof body === "string" ? body : JSON.stringify(body), { status, headers }));
}

describe("API client", () => {
  beforeEach(() => {
    sessionStorage.clear();
    resetSessionCacheForTests();
  });
  afterEach(() => vi.unstubAllGlobals());

  it("builds partner API paths and drops empty query values", () => {
    expect(buildUrl("me")).toBe("/partner/api/v1/me");
    expect(buildUrl("money/transactions", { appId: "a", q: "", status: null, cursor: undefined, n: 0 })).toBe("/partner/api/v1/money/transactions?appId=a&n=0");
    expect(buildUrl("/kratos/x")).toBe("/kratos/x");
  });

  it("sends the session token as a bearer token and JSON bodies", async () => {
    saveSession({ token: "tok", aal: "aal2" });
    const f = respond(200, { ok: true });
    vi.stubGlobal("fetch", f);
    expect(await api("requests", { method: "POST", body: { a: 1 } })).toEqual({ ok: true });
    const [url, init] = f.mock.calls[0];
    expect(url).toBe("/partner/api/v1/requests");
    expect(init.headers.Authorization).toBe("Bearer tok");
    expect(init.headers["Content-Type"]).toBe("application/json");
    expect(init.body).toBe('{"a":1}');
  });

  it("multipart uploads leave the content type to the browser", async () => {
    vi.stubGlobal("fetch", respond(201, { id: "d" }));
    const form = new FormData();
    form.set("title", "x");
    await api("documents", { method: "POST", form });
    const init = (fetch as unknown as ReturnType<typeof vi.fn>).mock.calls[0][1];
    expect(init.headers["Content-Type"]).toBeUndefined();
    expect(init.body).toBe(form);
  });

  it("401 clears the session and tells the shell; aal2_required keeps it", async () => {
    const events: AuthEvent[] = [];
    const off = onAuthEvent((e) => events.push(e));
    saveSession({ token: "tok", aal: "aal2" });
    vi.stubGlobal("fetch", respond(401, { error: "aal2_required" }));
    await expect(api("me")).rejects.toBeInstanceOf(ApiError);
    expect(getSession()).not.toBeNull();
    vi.stubGlobal("fetch", respond(401, { error: "not_signed_in" }));
    await expect(api("me")).rejects.toMatchObject({ status: 401 });
    expect(getSession()).toBeNull();
    expect(events).toEqual([{ type: "aal2_required" }, { type: "unauthorized" }]);
    off();
  });

  it("a 403 is not a session problem: no event, the session stays", async () => {
    const events: AuthEvent[] = [];
    const off = onAuthEvent((e) => events.push(e));
    saveSession({ token: "tok", aal: "aal2" });
    vi.stubGlobal("fetch", respond(403, { error: "forbidden" }));
    await expect(api("team")).rejects.toMatchObject({ status: 403 });
    expect(events).toEqual([]);
    expect(getSession()).not.toBeNull();
    off();
  });

  it("quiet requests do not trigger the shell", async () => {
    const events: AuthEvent[] = [];
    const off = onAuthEvent((e) => events.push(e));
    vi.stubGlobal("fetch", respond(401, { error: "suspended" }));
    await expect(api("me", { quiet: true })).rejects.toMatchObject({ code: "suspended" });
    expect(events).toEqual([]);
    off();
  });

  it("a network failure is a network_error", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("Failed to fetch")));
    await expect(api("me")).rejects.toMatchObject({ code: "network_error" });
  });

  it("an empty 204 body is null", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(null, { status: 204 })));
    expect(await api("requests/1/cancel", { method: "POST" })).toBeNull();
  });

  it("file answers come back as a blob with the server's file name", async () => {
    vi.stubGlobal("fetch", respond(200, "a,b\r\n", { "Content-Disposition": 'attachment; filename="tx.csv"', "Content-Type": "text/csv" }));
    const r = await apiBlob("money/transactions.csv");
    expect(r.filename).toBe("tx.csv");
    expect(await r.blob.text()).toBe("a,b\r\n");
  });
});
