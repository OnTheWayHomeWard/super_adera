import { describe, expect, it } from "vitest";
import { parsePage } from "./content.ts";
import { checkLinks } from "./links.ts";

const target = parsePage(
  "payments/create.mdx",
  `---
title: Create a payment
description: x
order: 1
---

## Errors

## Errors
`,
);

function check(body: string, extraPages = [target]) {
  const page = parsePage("guide/page.mdx", `---\ntitle: Page\ndescription: x\norder: 1\n---\n\n## Here\n\n${body}\n`);
  return checkLinks([page, ...extraPages], { staticFiles: new Set(["/favicon.svg"]) }).map((p) => p.message);
}

describe("checkLinks", () => {
  it("accepts good page links, anchors, numbered duplicate anchors, same-page anchors and static files", () => {
    expect(
      check("[a](/payments/create) [b](/payments/create#errors) [c](/payments/create#errors-1) [d](#here) [e](/favicon.svg) [f](/payments/create/)"),
    ).toEqual([]);
  });

  it("ignores external links", () => {
    expect(check("[a](https://example.com/x) [b](mailto:a@b.c)")).toEqual([]);
  });

  it("reports a missing page", () => {
    expect(check("[a](/payments/nope)")).toEqual(["Broken link (no page at this address): /payments/nope"]);
  });

  it("reports a missing anchor on another page and on the same page", () => {
    const msgs = check("[a](/payments/create#nope) [b](#nowhere)");
    expect(msgs).toHaveLength(2);
    expect(msgs[0]).toMatch(/No heading with id "nope" on \/payments\/create/);
    expect(msgs[1]).toMatch(/No heading with id "nowhere" on this page/);
  });

  it("reports relative links", () => {
    expect(check("[a](create)")[0]).toMatch(/Relative link/);
  });

  it("checks Card hrefs too, with their line numbers", () => {
    const page = parsePage("x/y.mdx", '---\ntitle: Y\n---\n\n<Card title="T" href="/missing" />\n');
    const problems = checkLinks([page]);
    expect(problems).toEqual([{ file: "src/content/x/y.mdx", line: 5, message: "Broken link (no page at this address): /missing" }]);
  });

  it("reports links from published pages to hidden pages", () => {
    const hidden = parsePage("_demo/index.mdx", "---\ntitle: Demo\n---\n");
    expect(check("[a](/_demo)", [hidden])[0]).toMatch(/hidden page/);
  });

  it("reports frontmatter problems", () => {
    const page = parsePage("x/y.mdx", "no frontmatter");
    expect(checkLinks([page]).map((p) => p.message).join()).toMatch(/Missing frontmatter/);
  });
});

describe("component check", () => {
  it("reports unknown components and forbidden raw HTML, accepts the site's components", () => {
    const page = parsePage(
      "x/y.mdx",
      '---\ntitle: Y\n---\n\n<Callout type="tip">ok</Callout>\n\n<Tabs>no</Tabs>\n\n<script>alert(1)</script>\n',
    );
    expect(checkLinks([page]).map((p) => [p.line, p.message.split(" (")[0]])).toEqual([
      [7, "Unknown component <Tabs>"],
      [9, "Raw <script> is not allowed in pages"],
    ]);
  });
});
