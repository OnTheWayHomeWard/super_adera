// Highlights fenced code at build time with shiki (light + dark themes as CSS variables) and keeps the fence's meta:
//   ```json title="Response 200" {2,4}
// becomes <pre data-title="Response 200" data-lang="json"> with lines 2 and 4 marked, which the site's CodeBlock
// component renders with a title bar, a copy button and a wrap toggle.
import type { Element, ElementContent, Root } from "hast";
import { bundledLanguages, createHighlighter, type Highlighter } from "shiki";
import { visit } from "unist-util-visit";

export const LIGHT_THEME = "github-light";
export const DARK_THEME = "github-dark-dimmed";

const ALIASES: Record<string, string> = {
  sh: "bash",
  shell: "bash",
  zsh: "bash",
  console: "bash",
  curl: "bash",
  js: "javascript",
  node: "javascript",
  ts: "typescript",
  py: "python",
  kt: "kotlin",
  yml: "yaml",
  env: "dotenv",
  txt: "text",
  plaintext: "text",
  plain: "text",
};

/** Language label shown when a block has no title. */
const LABELS: Record<string, string> = {
  bash: "Terminal",
  javascript: "JavaScript",
  typescript: "TypeScript",
  python: "Python",
  json: "JSON",
  http: "HTTP",
  kotlin: "Kotlin",
  dart: "Dart",
  swift: "Swift",
  yaml: "YAML",
  html: "HTML",
  css: "CSS",
  jsx: "JSX",
  tsx: "TSX",
  java: "Java",
  sql: "SQL",
  text: "",
};

export interface CodeMeta {
  title?: string;
  highlight: Set<number>;
  wrap: boolean;
}

/** Parses `title="x" {1,3-5} wrap` from a fence's meta string. */
export function parseMeta(meta: string | undefined | null): CodeMeta {
  const out: CodeMeta = { highlight: new Set(), wrap: false };
  if (!meta) return out;
  const t = meta.match(/title=(?:"([^"]*)"|'([^']*)'|(\S+))/);
  if (t) out.title = t[1] ?? t[2] ?? t[3];
  const rest = meta.replace(/title=(?:"[^"]*"|'[^']*'|\S+)/, "");
  const h = rest.match(/\{([\d,\s-]+)\}/);
  if (h) {
    for (const part of h[1].split(",")) {
      const [a, b] = part.trim().split("-").map((n) => parseInt(n, 10));
      if (Number.isNaN(a)) continue;
      for (let i = a; i <= (Number.isNaN(b) || b === undefined ? a : b); i++) out.highlight.add(i);
    }
  }
  if (/(^|\s)wrap(\s|$)/.test(rest)) out.wrap = true;
  return out;
}

export function normalizeLang(lang: string | undefined): string {
  const l = (lang ?? "text").toLowerCase();
  const n = ALIASES[l] ?? l;
  return n === "text" || n in bundledLanguages ? n : "text";
}

const PRELOAD = [
  "bash", "json", "jsonc", "http", "javascript", "typescript", "jsx", "tsx", "python", "kotlin", "dart", "swift",
  "java", "yaml", "html", "css", "xml", "diff", "ini", "sql", "dotenv", "markdown",
];

let highlighter: Promise<Highlighter> | undefined;
function getHighlighter(): Promise<Highlighter> {
  highlighter ??= createHighlighter({ themes: [LIGHT_THEME, DARK_THEME], langs: PRELOAD });
  return highlighter;
}

function textOf(node: ElementContent | Element): string {
  if (node.type === "text") return node.value;
  if (node.type === "element") return node.children.map(textOf).join("");
  return "";
}

export default function rehypeCode() {
  return async (tree: Root) => {
    const targets: { pre: Element; code: Element }[] = [];
    visit(tree, "element", (node: Element) => {
      if (node.tagName !== "pre") return;
      const code = node.children.find((c): c is Element => c.type === "element" && c.tagName === "code");
      if (code) targets.push({ pre: node, code });
    });
    if (targets.length === 0) return;
    const hl = await getHighlighter();

    for (const { pre, code } of targets) {
      const classes = (code.properties?.className as string[] | undefined) ?? [];
      const rawLang = classes.find((c) => c.startsWith("language-"))?.slice("language-".length);
      const lang = normalizeLang(rawLang);
      if (lang !== "text" && !hl.getLoadedLanguages().includes(lang)) {
        // eslint-disable-next-line @typescript-eslint/no-explicit-any
        await hl.loadLanguage(lang as any);
      }
      const meta = parseMeta((code.data as { meta?: string } | undefined)?.meta);
      const source = textOf(code).replace(/\n$/, "");
      const out = hl.codeToHast(source, {
        lang,
        themes: { light: LIGHT_THEME, dark: DARK_THEME },
        defaultColor: false,
        transformers: [
          {
            line(node, line) {
              if (meta.highlight.has(line)) this.addClassToHast(node, "hl");
            },
          },
        ],
      });
      const newPre = out.children.find((c): c is Element => c.type === "element" && c.tagName === "pre");
      if (!newPre) continue;
      pre.properties = {
        ...newPre.properties,
        dataLang: rawLang ?? "text",
        dataLabel: meta.title ?? LABELS[lang] ?? rawLang ?? "",
        ...(meta.title ? { dataTitle: meta.title } : {}),
        ...(meta.wrap ? { dataWrap: "true" } : {}),
      };
      delete pre.properties.tabindex;
      delete pre.properties.tabIndex;
      pre.children = newPre.children;
    }
  };
}
