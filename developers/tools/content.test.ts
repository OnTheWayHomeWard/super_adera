import { describe, expect, it } from "vitest";
import { parsePage, routeFromFile } from "./content.ts";
import { parseMeta, normalizeLang } from "./rehype-code.ts";

describe("routeFromFile", () => {
  it("maps files to routes", () => {
    expect(routeFromFile("index.mdx")).toBe("/");
    expect(routeFromFile("payments/index.mdx")).toBe("/payments");
    expect(routeFromFile("payments/create-a-payment.mdx")).toBe("/payments/create-a-payment");
  });
});

describe("parsePage", () => {
  const src = `---
title: Send a notification
description: One sentence.
order: 30
group: Notifications
---

Intro with a [link](/payments#errors) and \`code\`.

## Request body

<Endpoint method="POST" path="/v1/notifications" auth="Signed" />

### Errors and limits

## Errors and limits

<Card title="Next" href="/testing" icon="flask">Go</Card>

\`\`\`json
{"secret": "not searchable"}
\`\`\`
`;
  const p = parsePage("notifications/send.mdx", src);

  it("reads frontmatter", () => {
    expect(p.meta).toMatchObject({
      route: "/notifications/send",
      section: "notifications",
      title: "Send a notification",
      description: "One sentence.",
      order: 30,
      group: "Notifications",
      hidden: false,
    });
    expect(p.problems).toEqual([]);
  });

  it("ids headings like rehype-slug, numbering duplicates", () => {
    expect(p.ids).toEqual(["request-body", "errors-and-limits", "errors-and-limits-1"]);
    expect(p.meta.toc.map((h) => h.depth)).toEqual([2, 3, 2]);
  });

  it("collects markdown links and component hrefs with lines", () => {
    expect(p.links).toEqual([
      { url: "/payments#errors", line: 8 },
      { url: "/testing", line: 18 },
    ]);
  });

  it("keeps component titles and paths in the text but not code blocks", () => {
    const all = p.sections.map((s) => s.text).join(" ");
    expect(all).toContain("/v1/notifications");
    expect(all).not.toContain("not searchable");
  });

  it("reports missing frontmatter and parse errors", () => {
    expect(parsePage("a/b.mdx", "# Hi").problems.join()).toMatch(/Missing frontmatter/);
    expect(parsePage("a/b.mdx", "---\ntitle: x\n---\n\n<Callout>").problems.join()).toMatch(/MDX parse error/);
  });

  it("hides pages under folders starting with _", () => {
    expect(parsePage("_demo/index.mdx", "---\ntitle: x\n---\n").meta.hidden).toBe(true);
  });
});

describe("code fence meta", () => {
  it("parses title, highlighted lines and wrap", () => {
    const m = parseMeta('title="Response 200" {2,4-5} wrap');
    expect(m.title).toBe("Response 200");
    expect([...m.highlight]).toEqual([2, 4, 5]);
    expect(m.wrap).toBe(true);
  });
  it("accepts no meta and maps language aliases", () => {
    expect(parseMeta(undefined).highlight.size).toBe(0);
    expect(normalizeLang("js")).toBe("javascript");
    expect(normalizeLang("sh")).toBe("bash");
    expect(normalizeLang("no-such-language")).toBe("text");
  });
});
