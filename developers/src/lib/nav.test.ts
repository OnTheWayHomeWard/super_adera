import { describe, expect, it } from "vitest";
import { buildNav, groupPages, normalizeRoute, prevNext } from "./nav.ts";
import type { PageMeta } from "./types.ts";

function page(route: string, order: number, extra: Partial<PageMeta> = {}): PageMeta {
  const parts = route.split("/").filter(Boolean);
  return {
    file: (parts.length ? parts.join("/") : "index") + ".mdx",
    route,
    section: parts.length > 0 ? parts[0] : "",
    title: extra.title ?? route,
    description: "",
    order,
    toc: [],
    hidden: false,
    ...extra,
  };
}

describe("groupPages", () => {
  it("sorts by order and keeps ungrouped pages before and between groups in order", () => {
    const groups = groupPages([
      page("/payments/refunds", 40, { group: "Advanced" }),
      page("/payments", 1),
      page("/payments/create", 10, { group: "Basics" }),
      page("/payments/callbacks", 20, { group: "Basics" }),
      page("/payments/limits", 30),
    ]);
    expect(groups.map((g) => [g.label, g.pages.map((p) => p.route)])).toEqual([
      [undefined, ["/payments"]],
      ["Basics", ["/payments/create", "/payments/callbacks"]],
      [undefined, ["/payments/limits"]],
      ["Advanced", ["/payments/refunds"]],
    ]);
  });

  it("merges a group's pages even when other pages sit between them", () => {
    const groups = groupPages([
      page("/a/x", 1, { group: "G" }),
      page("/a/y", 2),
      page("/a/z", 3, { group: "G" }),
    ]);
    expect(groups.map((g) => g.label)).toEqual(["G", undefined]);
    expect(groups[0].pages.map((p) => p.route)).toEqual(["/a/x", "/a/z"]);
  });

  it("puts the section index first on an order tie", () => {
    const groups = groupPages([page("/a/b", 1, { title: "A" }), page("/a", 1, { title: "Z" })]);
    expect(groups[0].pages.map((p) => p.route)).toEqual(["/a", "/a/b"]);
  });
});

describe("buildNav", () => {
  const pages = [
    page("/", 0),
    page("/payments", 1, { title: "Payments" }),
    page("/payments/create", 2),
    page("/get-started", 1),
    page("/get-started/quickstart", 2),
    page("/_demo", 1, { hidden: true, section: "_demo" }),
    page("/zzz-extra/one", 1),
  ];
  const nav = buildNav(pages);

  it("orders sections as in the contract, skips empty ones and hidden pages, appends unknown folders", () => {
    expect(nav.sections.map((s) => s.slug)).toEqual(["get-started", "payments", "zzz-extra"]);
    expect(nav.sections[1].label).toBe("Payments");
  });

  it("points each section tab at its first page", () => {
    expect(nav.sections.find((s) => s.slug === "payments")?.href).toBe("/payments");
  });

  it("builds the reading order without the home page and hidden pages", () => {
    expect(nav.flat.map((p) => p.route)).toEqual([
      "/get-started",
      "/get-started/quickstart",
      "/payments",
      "/payments/create",
      "/zzz-extra/one",
    ]);
  });

  it("gives previous and next across sections", () => {
    const pn = prevNext(nav, "/get-started/quickstart");
    expect(pn.prev?.route).toBe("/get-started");
    expect(pn.next?.route).toBe("/payments");
    expect(prevNext(nav, "/get-started").prev).toBeUndefined();
    expect(prevNext(nav, "/").next).toBeUndefined();
  });
});

describe("normalizeRoute", () => {
  it("drops trailing slashes", () => {
    expect(normalizeRoute("/payments/")).toBe("/payments");
    expect(normalizeRoute("/")).toBe("/");
    expect(normalizeRoute("")).toBe("/");
  });
});
