import { afterEach, describe, expect, it, vi } from "vitest";
import { companyOf } from "../pages/Company";
import { openDocument } from "./download";

describe("document download", () => {
  afterEach(() => vi.unstubAllGlobals());
  it("opens the short-lived link when the server answers JSON {url}", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(JSON.stringify({ url: "https://files.example/x?sig=1" }), { status: 200, headers: { "Content-Type": "application/json" } })));
    const open = vi.spyOn(window, "open").mockReturnValue(null);
    await openDocument("documents/d1/download", "doc");
    expect(open).toHaveBeenCalledWith("https://files.example/x?sig=1", "_blank", "noopener,noreferrer");
    const init = (fetch as unknown as ReturnType<typeof vi.fn>).mock.calls[0][1];
    expect(init.headers.Accept).toMatch(/application\/json/);
  });
});

describe("company answer", () => {
  it("reads both shapes", () => {
    expect(companyOf({ company: { legalName: "A" }, kycStatus: "VERIFIED" })).toEqual({ company: { legalName: "A" }, kycStatus: "VERIFIED", kycNote: undefined });
    expect(companyOf({ legalName: "B" }).company.legalName).toBe("B");
  });
});
