// Checks internal links (/section/page and /section/page#anchor, #anchor, Card hrefs) against the real pages and
// heading ids, plus each page's own problems (frontmatter, parse errors). Used by `npm run build`.
import type { ParsedPage } from "./content.ts";

export interface LinkProblem {
  file: string;
  line: number;
  message: string;
}

export interface CheckOptions {
  /** Files served from public/ ("/favicon.svg"), which are valid link targets too. */
  staticFiles?: Set<string>;
}

/** Components the site provides to every page (src/mdx/components.tsx). */
export const KNOWN_COMPONENTS = new Set([
  "Callout", "Steps", "Step", "CodeTabs", "Endpoint", "Exchange", "Params", "Badge", "Cards", "Card", "Flow",
  "Placeholder", "Hero",
]);
/** Raw HTML that pages must not use. */
const FORBIDDEN_HTML = new Set(["script", "style", "iframe", "object", "embed", "form"]);

const EXTERNAL = /^[a-z][a-z0-9+.-]*:/i; // http:, https:, mailto:, tel: ...

export function checkLinks(pages: ParsedPage[], opts: CheckOptions = {}): LinkProblem[] {
  const problems: LinkProblem[] = [];
  const byRoute = new Map(pages.map((p) => [p.meta.route, p]));
  const statics = opts.staticFiles ?? new Set<string>();

  for (const page of pages) {
    const file = `src/content/${page.meta.file}`;
    for (const msg of page.problems) problems.push({ file, line: 0, message: msg });

    for (const { name, line } of page.elements) {
      if (/^[A-Z]/.test(name) && !KNOWN_COMPONENTS.has(name)) {
        problems.push({ file, line, message: `Unknown component <${name}> (available: ${[...KNOWN_COMPONENTS].join(", ")})` });
      } else if (FORBIDDEN_HTML.has(name.toLowerCase())) {
        problems.push({ file, line, message: `Raw <${name}> is not allowed in pages` });
      }
    }

    for (const { url, line } of page.links) {
      const fail = (message: string) => problems.push({ file, line, message: `${message}: ${url}` });
      if (!url) {
        fail("Empty link");
        continue;
      }
      if (EXTERNAL.test(url) || url.startsWith("//")) continue;

      if (url.startsWith("#")) {
        const anchor = decodeURIComponent(url.slice(1));
        if (!page.ids.includes(anchor)) fail(`No heading with id "${anchor}" on this page`);
        continue;
      }
      if (!url.startsWith("/")) {
        fail("Relative link: write it from the site root, e.g. /payments/overview");
        continue;
      }

      const [pathAndQuery, hash] = url.split("#", 2);
      const path = pathAndQuery.split("?")[0];
      const route = path.length > 1 ? path.replace(/\/+$/, "") : "/";
      if (statics.has(path)) continue;
      const target = byRoute.get(route);
      if (!target) {
        fail("Broken link (no page at this address)");
        continue;
      }
      if (target.meta.hidden && !page.meta.hidden) {
        fail("Link to a hidden page (folders starting with _ are not published in navigation)");
        continue;
      }
      if (hash !== undefined && hash !== "") {
        const anchor = decodeURIComponent(hash);
        if (!target.ids.includes(anchor)) {
          fail(`No heading with id "${anchor}" on ${route} (ids: ${target.ids.slice(0, 12).join(", ") || "none"})`);
        }
      }
    }
  }
  return problems;
}
