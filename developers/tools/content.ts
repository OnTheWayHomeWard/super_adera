// Reads the .mdx files under src/content (at build time, in Node) and extracts what navigation, search and the
// link checker need: frontmatter, headings with the ids rehype-slug gives them, links, and plain text per section.
import { readFileSync, readdirSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import GithubSlugger from "github-slugger";
import { toString } from "mdast-util-to-string";
import remarkFrontmatter from "remark-frontmatter";
import remarkGfm from "remark-gfm";
import remarkMdx from "remark-mdx";
import remarkParse from "remark-parse";
import { unified } from "unified";
import { parse as parseYaml } from "yaml";
import type { Heading, PageMeta } from "../src/lib/types.ts";

export interface PageLink {
  url: string;
  line: number;
}

export interface PageSectionText {
  heading: string;
  anchor: string;
  text: string;
}

export interface ParsedPage {
  meta: PageMeta;
  /** Every heading id on the page (all depths). */
  ids: string[];
  links: PageLink[];
  /** JSX elements used (<Callout>, <Steps> ...), to catch unknown components before they fail in the browser. */
  elements: { name: string; line: number }[];
  /** Intro text (heading "") then one entry per h2/h3. */
  sections: PageSectionText[];
  /** Problems with the file itself (missing frontmatter fields, parse errors). */
  problems: string[];
}

/** "payments/create.mdx" -> "/payments/create"; "payments/index.mdx" -> "/payments"; "index.mdx" -> "/". */
export function routeFromFile(file: string): string {
  const parts = file.replace(/\\/g, "/").replace(/\.mdx$/, "").split("/");
  if (parts[parts.length - 1] === "index") parts.pop();
  return "/" + parts.join("/");
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Node = any;

const processor = unified().use(remarkParse).use(remarkMdx).use(remarkFrontmatter).use(remarkGfm);

/** Attributes of components whose string value is worth searching (e.g. an Endpoint's path, a Card's title). */
const SEARCHABLE_ATTRS = new Set(["title", "path", "method", "name"]);

export function parsePage(file: string, source: string): ParsedPage {
  const route = routeFromFile(file);
  const segments = file.replace(/\\/g, "/").split("/");
  const section = segments.length > 1 ? segments[0] : "";
  const hidden = segments.some((s) => s.startsWith("_"));
  const problems: string[] = [];

  let tree: Node;
  try {
    tree = processor.parse(source);
  } catch (err) {
    const e = err as { message?: string; line?: number; place?: { line?: number } };
    const line = e.line ?? e.place?.line;
    problems.push(`MDX parse error${line ? ` at line ${line}` : ""}: ${e.message ?? String(err)}`);
    tree = { type: "root", children: [] };
  }

  // Frontmatter.
  let fm: Record<string, unknown> = {};
  const yamlNode = tree.children.find((n: Node) => n.type === "yaml");
  if (yamlNode) {
    try {
      const parsed = parseYaml(yamlNode.value);
      if (parsed && typeof parsed === "object") fm = parsed as Record<string, unknown>;
    } catch (err) {
      problems.push(`Invalid YAML frontmatter: ${(err as Error).message}`);
    }
  } else {
    problems.push("Missing frontmatter (--- title / description / order ---)");
  }
  const title = typeof fm.title === "string" && fm.title.trim() ? fm.title.trim() : "";
  if (!title) problems.push('Frontmatter needs a "title"');
  const description = typeof fm.description === "string" ? fm.description.trim() : "";
  const order = typeof fm.order === "number" ? fm.order : Number(fm.order ?? NaN);
  const group = typeof fm.group === "string" && fm.group.trim() ? fm.group.trim() : undefined;

  // Walk the tree in document order: heading ids, links, text per section.
  const slugger = new GithubSlugger();
  const headings: Heading[] = [];
  const links: PageLink[] = [];
  const elements: { name: string; line: number }[] = [];
  const sections: PageSectionText[] = [{ heading: "", anchor: "", text: "" }];
  const add = (text: string) => {
    if (text) sections[sections.length - 1].text += text + " ";
  };

  const walk = (node: Node) => {
    switch (node.type) {
      case "yaml":
      case "mdxjsEsm":
      case "mdxFlowExpression":
      case "mdxTextExpression":
      case "code":
        return;
      case "heading": {
        const text = toString(node).trim();
        const id = slugger.slug(text);
        headings.push({ depth: node.depth, text, id });
        if (node.depth === 2 || node.depth === 3) sections.push({ heading: text, anchor: id, text: "" });
        else add(text);
        // Links inside headings still count.
        for (const c of node.children ?? []) collectLinks(c);
        return;
      }
      case "text":
      case "inlineCode":
        add(node.value);
        return;
      case "link":
      case "definition":
        links.push({ url: node.url, line: node.position?.start?.line ?? 0 });
        break;
      case "mdxJsxFlowElement":
      case "mdxJsxTextElement":
        if (node.name) elements.push({ name: node.name, line: node.position?.start?.line ?? 0 });
        for (const attr of node.attributes ?? []) {
          if (attr.type !== "mdxJsxAttribute") continue;
          if (attr.name === "href" && typeof attr.value === "string") {
            links.push({ url: attr.value, line: node.position?.start?.line ?? 0 });
          }
          if (SEARCHABLE_ATTRS.has(attr.name) && typeof attr.value === "string") add(attr.value);
        }
        break;
    }
    for (const c of node.children ?? []) walk(c);
  };
  const collectLinks = (node: Node) => {
    if (node.type === "link") links.push({ url: node.url, line: node.position?.start?.line ?? 0 });
    for (const c of node.children ?? []) collectLinks(c);
  };
  walk(tree);

  for (const s of sections) s.text = s.text.replace(/\s+/g, " ").trim();

  return {
    meta: {
      file: file.replace(/\\/g, "/"),
      route,
      section,
      title: title || route,
      description,
      order: Number.isFinite(order) ? order : 1000,
      group,
      toc: headings.filter((h) => h.depth === 2 || h.depth === 3),
      hidden,
    },
    ids: headings.map((h) => h.id),
    links,
    elements,
    sections,
    problems,
  };
}

/** All .mdx files under dir, as paths relative to dir with forward slashes, sorted. */
export function listMdxFiles(dir: string): string[] {
  const out: string[] = [];
  const walk = (d: string) => {
    let entries: string[];
    try {
      entries = readdirSync(d);
    } catch {
      return;
    }
    for (const name of entries) {
      const full = join(d, name);
      const st = statSync(full);
      if (st.isDirectory()) walk(full);
      else if (name.endsWith(".mdx")) out.push(relative(dir, full).split(sep).join("/"));
    }
  };
  walk(dir);
  return out.sort();
}

export function loadPages(contentDir: string): ParsedPage[] {
  return listMdxFiles(contentDir).map((f) => parsePage(f, readFileSync(join(contentDir, f), "utf8")));
}
