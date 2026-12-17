// Builds the search documents (one per page intro and per h2/h3 section) from the parsed pages.
import type { SearchDoc } from "../src/lib/types.ts";
import type { ParsedPage } from "./content.ts";

const MAX_TEXT = 1500;

export function buildSearchDocs(pages: ParsedPage[]): SearchDoc[] {
  const docs: SearchDoc[] = [];
  for (const p of pages) {
    if (p.meta.hidden) continue;
    p.sections.forEach((s, i) => {
      const text = (i === 0 ? `${p.meta.description} ${s.text}` : s.text).trim().slice(0, MAX_TEXT);
      if (i > 0 && !s.heading) return;
      docs.push({
        id: `${p.meta.route}#${s.anchor}`,
        route: p.meta.route,
        anchor: s.anchor,
        section: p.meta.section,
        pageTitle: p.meta.title,
        heading: s.heading,
        text,
      });
    });
  }
  return docs;
}

/** MiniSearch options shared by the build (tests) and the browser so both index the same way. */
export const SEARCH_FIELDS = ["pageTitle", "heading", "text"] as const;
