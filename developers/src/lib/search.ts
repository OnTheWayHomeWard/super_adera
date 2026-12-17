// Client search: a MiniSearch index over the build-time documents, results grouped by section.
import MiniSearch, { type SearchResult } from "minisearch";
import { SECTIONS, sectionLabel } from "./sections.ts";
import type { SearchDoc } from "./types.ts";

export interface SearchHit {
  id: string;
  route: string;
  anchor: string;
  pageTitle: string;
  heading: string;
  snippet: string;
  terms: string[];
}

export interface SearchGroup {
  section: string;
  label: string;
  hits: SearchHit[];
}

export function createIndex(docs: SearchDoc[]): MiniSearch<SearchDoc> {
  const ms = new MiniSearch<SearchDoc>({
    fields: ["pageTitle", "heading", "text"],
    storeFields: ["route", "anchor", "section", "pageTitle", "heading", "text"],
    searchOptions: { boost: { pageTitle: 3, heading: 2 }, prefix: true, fuzzy: 0.15 },
  });
  ms.addAll(docs);
  return ms;
}

/** ~140 characters of text around the first matched term. */
export function snippet(text: string, terms: string[], size = 140): string {
  if (!text) return "";
  const lower = text.toLowerCase();
  let at = -1;
  for (const t of terms) {
    const i = lower.indexOf(t.toLowerCase());
    if (i >= 0 && (at < 0 || i < at)) at = i;
  }
  if (at < 0) return text.length > size ? text.slice(0, size).trimEnd() + "…" : text;
  const start = Math.max(0, at - 40);
  const end = Math.min(text.length, start + size);
  return (start > 0 ? "…" : "") + text.slice(start, end).trim() + (end < text.length ? "…" : "");
}

export function search(ms: MiniSearch<SearchDoc>, query: string, limit = 24): SearchGroup[] {
  const q = query.trim();
  if (!q) return [];
  let results: SearchResult[] = ms.search(q, { combineWith: "AND" });
  if (results.length === 0) results = ms.search(q, { combineWith: "OR" });
  results = results.slice(0, limit);

  const groups = new Map<string, SearchGroup>();
  for (const r of results) {
    const section = (r.section as string) ?? "";
    let g = groups.get(section);
    if (!g) {
      g = { section, label: section ? sectionLabel(section) : "Home", hits: [] };
      groups.set(section, g);
    }
    g.hits.push({
      id: String(r.id),
      route: r.route as string,
      anchor: r.anchor as string,
      pageTitle: r.pageTitle as string,
      heading: r.heading as string,
      snippet: snippet(r.text as string, r.terms),
      terms: r.terms,
    });
  }
  return [...groups.values()];
}

/** Sections in site order, for stable display of suggestions. */
export const SECTION_ORDER = SECTIONS.map((s) => s.slug);
