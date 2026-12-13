import { describe, expect, it } from "vitest";
import {
  ACTIVITY_TYPE_HELP,
  activityFormValues,
  activitySettingsBody,
  activityState,
  activityUrlProblem,
  cardPreview,
  cardText,
  dropTotals,
  reportPage,
} from "./activities";
import { ACTIVITY_TYPES, type ActivitySettings } from "./types";

const saved: ActivitySettings = {
  appId: "a1",
  enabled: true,
  allowedTypes: ["dropdown", "yes_no"],
  maxCards: 5,
  maxHours: 48,
  minRefreshSeconds: 300,
  maxCardBytes: 2048,
  feedUrl: "https://rides.example/feed",
  answerUrl: null,
  killed: false,
  killReason: null,
  killedAt: null,
  killedBy: null,
  updatedAt: "2026-12-13T10:00:00Z",
};

describe("activity state", () => {
  it("is OFF with no settings, ON when enabled, and KILLED wins over enabled", () => {
    expect(activityState(null)).toBe("OFF");
    expect(activityState({ enabled: false, killed: false })).toBe("OFF");
    expect(activityState({ enabled: true, killed: false })).toBe("ON");
    expect(activityState({ enabled: true, killed: true })).toBe("KILLED");
    expect(activityState({ enabled: false, killed: true })).toBe("KILLED");
  });
  it("has a one-line explanation for each of the eight types", () => {
    expect(ACTIVITY_TYPES).toHaveLength(8);
    for (const t of ACTIVITY_TYPES) expect(ACTIVITY_TYPE_HELP[t].length).toBeGreaterThan(10);
  });
});

describe("feed and answer URLs", () => {
  it("accepts https, and http only for localhost and 127.0.0.1; empty means none", () => {
    expect(activityUrlProblem("")).toBeNull();
    expect(activityUrlProblem(null)).toBeNull();
    expect(activityUrlProblem("https://rides.example/adera/feed")).toBeNull();
    expect(activityUrlProblem("http://localhost:8080/feed")).toBeNull();
    expect(activityUrlProblem("http://127.0.0.1/feed")).toBeNull();
    expect(activityUrlProblem("http://rides.example/feed")).toMatch(/https/);
    expect(activityUrlProblem("ftp://rides.example/feed")).toMatch(/https/);
    expect(activityUrlProblem("rides.example/feed")).toMatch(/valid URL/);
    expect(activityUrlProblem("https://user:pw@rides.example/feed")).toMatch(/password/);
    expect(activityUrlProblem(`https://rides.example/${"a".repeat(500)}`)).toMatch(/500/);
  });
});

describe("settings form", () => {
  it("starts from the saved values, or from the defaults", () => {
    expect(activityFormValues(saved)).toMatchObject({ enabled: true, maxCards: 5, feedUrl: "https://rides.example/feed", answerUrl: "" });
    expect(activityFormValues(null)).toEqual({ enabled: false, allowedTypes: [], maxCards: 3, maxHours: 24, minRefreshSeconds: 120, maxCardBytes: 4096, feedUrl: "", answerUrl: "" });
  });
  it("sends types in catalogue order, trimmed URLs, null for empty URLs and defaults for empty numbers", () => {
    expect(
      activitySettingsBody({
        enabled: true,
        allowedTypes: ["rating", "yes_no", "bogus" as never],
        maxCards: null,
        maxHours: 12,
        minRefreshSeconds: 60,
        maxCardBytes: 1024,
        feedUrl: "  https://x.example/feed ",
        answerUrl: " ",
      }),
    ).toEqual({ enabled: true, allowedTypes: ["yes_no", "rating"], maxCards: 3, maxHours: 12, minRefreshSeconds: 60, maxCardBytes: 1024, feedUrl: "https://x.example/feed", answerUrl: null });
  });
});

describe("dropped cards", () => {
  it("adds up each reason over the days, largest first", () => {
    expect(
      dropTotals([
        { day: "2026-12-12", reason: "too_large", count: 2 },
        { day: "2026-12-12", reason: "expiry_too_long", count: 30 },
        { day: "2026-12-13", reason: "too_large", count: 5 },
      ]),
    ).toEqual([
      { reason: "expiry_too_long", count: 30 },
      { reason: "too_large", count: 7 },
    ]);
    expect(dropTotals(undefined)).toEqual([]);
  });
});

describe("report pages", () => {
  it("reads a plain list or {items, nextCursor}", () => {
    expect(reportPage([{ id: "r1" }])).toEqual({ items: [{ id: "r1" }], nextCursor: null });
    expect(reportPage({ items: [{ id: "r2" }], nextCursor: "c2" })).toEqual({ items: [{ id: "r2" }], nextCursor: "c2" });
    expect(reportPage({ items: [], nextCursor: "" })).toEqual({ items: [], nextCursor: null });
    expect(reportPage(null)).toEqual({ items: [], nextCursor: null });
  });
});

describe("card preview", () => {
  it("reads text or {en, am, om}, English first", () => {
    expect(cardText("Hi")).toBe("Hi");
    expect(cardText({ am: "ሰላም", en: "Hello" })).toBe("Hello");
    expect(cardText({ om: "Akkam" })).toBe("Akkam");
    expect(cardText(null)).toBe("");
  });
  it("shows a dropdown's options and the answer", () => {
    const p = cardPreview({
      id: "pickup-881",
      type: "dropdown",
      title: { en: "Pick your pickup time" },
      options: [
        { value: "09", label: "9:00" },
        { value: "11", label: { en: "11:00" } },
      ],
      placeholder: "Choose a time",
      answer: { value: "11" },
      expiresAt: "2026-12-14T06:00:00Z",
    });
    expect(p).toMatchObject({ type: "dropdown", title: "Pick your pickup time", options: ["9:00", "11:00"], placeholder: "Choose a time", answer: "11", expiresAt: "2026-12-14T06:00:00Z" });
  });
  it("marks status steps before, at and after the current one", () => {
    const p = cardPreview({ type: "status", title: "Your order", steps: [{ label: "Placed" }, { label: "On its way" }, { label: "Delivered" }], current: 1, button: { label: "Track", path: "/o/1" } });
    expect(p.steps).toEqual([
      { label: "Placed", current: false, done: true },
      { label: "On its way", current: true, done: false },
      { label: "Delivered", current: false, done: false },
    ]);
    expect(p.button).toBe("Track");
  });
  it("reads rating, multi_choice and text answers, and keeps only https images", () => {
    expect(cardPreview({ type: "rating", stars: 4, answer: { stars: 3, comment: "ok" } })).toMatchObject({ stars: 4, answer: "3 stars: ok" });
    expect(cardPreview({ type: "rating" }).stars).toBe(5);
    expect(cardPreview({ type: "multi_choice", answer: { values: ["a", "b"] } }).answer).toBe("a, b");
    expect(cardPreview({ type: "text", answer: { text: "Thanks" } }).answer).toBe("Thanks");
    expect(cardPreview({ type: "info", image: "http://tracker.example/x.png" }).image).toBe("");
    expect(cardPreview({ type: "info", image: "https://cdn.example/x.png" }).image).toBe("https://cdn.example/x.png");
  });
  it("does not break on a broken copy", () => {
    expect(cardPreview(null)).toMatchObject({ type: "unknown", title: "", options: [], steps: [], stars: null });
    expect(cardPreview({ options: "nope", steps: [null, 3] })).toMatchObject({ options: [], steps: [] });
  });
});
