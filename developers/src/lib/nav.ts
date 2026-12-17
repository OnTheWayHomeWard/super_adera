// Builds the site navigation from page metadata: section tabs, each section's sidebar (pages grouped by the
// frontmatter `group`), and the flat reading order used for previous / next links.
import { SECTIONS } from "./sections.ts";
import type { PageMeta } from "./types.ts";

export interface NavGroup {
  /** Undefined for pages without a group (shown without a label). */
  label?: string;
  pages: PageMeta[];
}

export interface NavSection {
  slug: string;
  label: string;
  /** Where the section tab points: the section's first page. */
  href: string;
  groups: NavGroup[];
}

export interface Nav {
  sections: NavSection[];
  /** Every visible page except the home page, in reading order. */
  flat: PageMeta[];
}

function comparePages(a: PageMeta, b: PageMeta): number {
  if (a.order !== b.order) return a.order - b.order;
  // A section's index page comes first on a tie.
  const ai = a.route.split("/").length;
  const bi = b.route.split("/").length;
  if (ai !== bi) return ai - bi;
  return a.title.localeCompare(b.title);
}

export function groupPages(pages: PageMeta[]): NavGroup[] {
  const sorted = [...pages].sort(comparePages);
  const groups: (NavGroup & { first: number })[] = [];
  const byLabel = new Map<string, NavGroup & { first: number }>();
  sorted.forEach((p, i) => {
    if (p.group) {
      let g = byLabel.get(p.group);
      if (!g) {
        g = { label: p.group, pages: [], first: i };
        byLabel.set(p.group, g);
        groups.push(g);
      }
      g.pages.push(p);
    } else {
      const last = groups[groups.length - 1];
      if (last && last.label === undefined) last.pages.push(p);
      else groups.push({ label: undefined, pages: [p], first: i });
    }
  });
  return groups.map(({ label, pages: ps }) => (label === undefined ? { pages: ps } : { label, pages: ps }));
}

export function buildNav(pages: PageMeta[]): Nav {
  const visible = pages.filter((p) => !p.hidden && p.section !== "");
  const known = SECTIONS.map((s) => s.slug);
  const extra = [...new Set(visible.map((p) => p.section))].filter((s) => !known.includes(s)).sort();
  const order = [...SECTIONS, ...extra.map((slug) => ({ slug, label: slug }))];

  const sections: NavSection[] = [];
  const flat: PageMeta[] = [];
  for (const s of order) {
    const inSection = visible.filter((p) => p.section === s.slug);
    if (inSection.length === 0) continue;
    const groups = groupPages(inSection);
    const ordered = groups.flatMap((g) => g.pages);
    flat.push(...ordered);
    sections.push({ slug: s.slug, label: s.label, href: ordered[0].route, groups });
  }
  return { sections, flat };
}

export function prevNext(nav: Nav, route: string): { prev?: PageMeta; next?: PageMeta } {
  const i = nav.flat.findIndex((p) => p.route === route);
  if (i < 0) return {};
  return { prev: nav.flat[i - 1], next: nav.flat[i + 1] };
}

/** Normalises a location pathname to a page route ("/payments/" -> "/payments"). */
export function normalizeRoute(pathname: string): string {
  const p = decodeURI(pathname).replace(/\/+$/, "");
  return p === "" ? "/" : p;
}
