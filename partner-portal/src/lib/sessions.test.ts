import { describe, expect, it } from "vitest";
import { isCurrent, sessionDevice, shortAgent } from "./sessions";

describe("sessions", () => {
  it("finds the current session by flag or id", () => {
    expect(isCurrent({ id: "a", current: false }, "a")).toBe(false);
    expect(isCurrent({ id: "a" }, "a")).toBe(true);
    expect(isCurrent({ id: "a" }, undefined)).toBe(false);
  });
  it("reads the device from the session or its first device", () => {
    expect(sessionDevice({ id: "a", devices: [{ ipAddress: "1.2.3.4", userAgent: "UA" }] })).toEqual({ userAgent: "UA", ip: "1.2.3.4" });
    expect(sessionDevice({ id: "a" })).toEqual({ userAgent: "-", ip: "-" });
  });
  it("names browsers", () => {
    expect(shortAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")).toBe("Chrome on Windows");
    expect(shortAgent("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Version/17.0 Mobile/15E148 Safari/604.1")).toBe("Safari on iOS");
    expect(shortAgent("-")).toBe("-");
  });
});
