import { describe, expect, it } from "vitest";
import { pickTab, visibleTabs } from "./appTabs";

describe("app tabs", () => {
  it("hides Money without money.read", () => {
    expect(visibleTabs(false)).not.toContain("money");
    expect(visibleTabs(true)).toContain("money");
    expect(visibleTabs(false)).toHaveLength(7);
  });
  it("falls back to Overview for unknown or hidden tabs", () => {
    expect(pickTab("users", visibleTabs(false))).toBe("users");
    expect(pickTab("money", visibleTabs(false))).toBe("overview");
    expect(pickTab("nope", visibleTabs(true))).toBe("overview");
    expect(pickTab(null, visibleTabs(true))).toBe("overview");
  });
});
