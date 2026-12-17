/** One heading of a page, as rehype-slug will id it. */
export interface Heading {
  depth: number;
  text: string;
  id: string;
}

/** What the site knows about one .mdx page without loading it (built at build time from the files). */
export interface PageMeta {
  /** Path under src/content, e.g. "payments/index.mdx". */
  file: string;
  /** "/", "/payments", "/payments/create-a-payment". */
  route: string;
  /** Section slug ("" for the home page). */
  section: string;
  title: string;
  description: string;
  order: number;
  group?: string;
  /** h2 and h3 only (for "On this page"). */
  toc: Heading[];
  /** Pages under a folder or file starting with "_" are routed but left out of navigation and search. */
  hidden: boolean;
}

/** One searchable chunk: a page's intro or one of its h2/h3 sections. */
export interface SearchDoc {
  id: string;
  route: string;
  anchor: string;
  section: string;
  pageTitle: string;
  heading: string;
  text: string;
}
