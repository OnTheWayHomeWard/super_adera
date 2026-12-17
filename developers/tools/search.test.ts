import { describe, expect, it } from "vitest";
import { createIndex, search, snippet } from "../src/lib/search.ts";
import { parsePage } from "./content.ts";
import { buildSearchDocs } from "./search.ts";

const pages = [
  parsePage(
    "payments/create.mdx",
    `---
title: Create a payment
description: Ask Adera to take money from a user.
order: 10
---

Intro about payments.

## Request

Send POST /v1/payments with an amount.

## Errors

amount_too_small means the amount is below the minimum.
`,
  ),
  parsePage(
    "notifications/send.mdx",
    `---
title: Send a notification
description: Reach a user.
order: 1
---

## Errors

Too many notifications gives rate_limited.
`,
  ),
  parsePage("_demo/index.mdx", "---\ntitle: Demo\n---\n\n## Errors\n\nhidden amount\n"),
];

describe("buildSearchDocs", () => {
  const docs = buildSearchDocs(pages);

  it("makes one document for the intro and one per h2/h3, skipping hidden pages", () => {
    expect(docs.map((d) => d.id)).toEqual([
      "/payments/create#",
      "/payments/create#request",
      "/payments/create#errors",
      "/notifications/send#",
      "/notifications/send#errors",
    ]);
  });

  it("puts the description in the intro document", () => {
    expect(docs[0].text).toContain("Ask Adera to take money");
    expect(docs[1]).toMatchObject({ heading: "Request", anchor: "request", pageTitle: "Create a payment", section: "payments" });
  });

  it("finds headings and text, grouped by section", () => {
    const ms = createIndex(docs);
    const groups = search(ms, "errors");
    expect(groups.map((g) => g.section).sort()).toEqual(["notifications", "payments"]);
    expect(groups.find((g) => g.section === "payments")?.label).toBe("Payments");

    const hit = search(ms, "amount_too_small")[0].hits[0];
    expect(hit.route).toBe("/payments/create");
    expect(hit.anchor).toBe("errors");
  });

  it("matches prefixes and returns nothing for an empty query", () => {
    const ms = createIndex(docs);
    expect(search(ms, "notif").length).toBeGreaterThan(0);
    expect(search(ms, "   ")).toEqual([]);
  });
});

describe("snippet", () => {
  it("cuts around the first match", () => {
    const text = "a ".repeat(100) + "needle " + "b ".repeat(100);
    const s = snippet(text, ["needle"]);
    expect(s).toContain("needle");
    expect(s.startsWith("…")).toBe(true);
    expect(s.length).toBeLessThan(150);
  });
});
