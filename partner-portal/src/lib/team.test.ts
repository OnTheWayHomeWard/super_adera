import { describe, expect, it } from "vitest";
import { accessProblem, memberIdOf, memberStatus, phoneProblem, teamList } from "./team";

describe("team helpers", () => {
  it("access needs at least one app, a role each, each app once", () => {
    expect(accessProblem([])).toMatch(/at least one/);
    expect(accessProblem([{ appId: "a" }])).toBe("Required");
    expect(accessProblem([{ appId: "a", role: "VIEWER" }, { appId: "a", role: "FINANCE" }])).toMatch(/once/);
    expect(accessProblem([{ appId: "a", role: "VIEWER" }, { appId: "b", role: "FINANCE" }])).toBeNull();
  });
  it("phone is optional but must look international", () => {
    expect(phoneProblem("")).toBeNull();
    expect(phoneProblem("+251 911 234 567")).toBeNull();
    expect(phoneProblem("0911234567")).not.toBeNull();
  });
  it("a member is invited until the first sign-in", () => {
    expect(memberStatus({ name: "", email: "", role: "MEMBER", access: [] })).toBe("INVITED");
    expect(memberStatus({ name: "", email: "", role: "MEMBER", access: [], lastSignInAt: "2026-12-01" })).toBe("ACTIVE");
    expect(memberStatus({ name: "", email: "", role: "MEMBER", access: [], status: "REMOVED" })).toBe("REMOVED");
  });
  it("member ids and list shapes", () => {
    expect(memberIdOf({ memberId: "m", name: "", email: "", role: "MEMBER", access: [] })).toBe("m");
    expect(memberIdOf({ id: "i", name: "", email: "", role: "MEMBER", access: [] })).toBe("i");
    expect(teamList({ members: [{ id: "1" }] })).toHaveLength(1);
    expect(teamList(undefined)).toEqual([]);
  });
});
