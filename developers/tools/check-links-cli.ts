// `npm run check-links` (and the first step of `npm run build`): fails on broken internal links and anchors.
import { readdirSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { loadPages } from "./content.ts";
import { checkLinks } from "./links.ts";

const root = fileURLToPath(new URL("..", import.meta.url));
const contentDir = join(root, "src", "content");
const publicDir = join(root, "public");

function listFiles(dir: string): string[] {
  const out: string[] = [];
  const walk = (d: string) => {
    let names: string[] = [];
    try {
      names = readdirSync(d);
    } catch {
      return;
    }
    for (const n of names) {
      const f = join(d, n);
      if (statSync(f).isDirectory()) walk(f);
      else out.push("/" + relative(dir, f).split(sep).join("/"));
    }
  };
  walk(dir);
  return out;
}

const pages = loadPages(contentDir);
const problems = checkLinks(pages, { staticFiles: new Set(listFiles(publicDir)) });
if (problems.length > 0) {
  console.error(`\nLink check: ${problems.length} problem(s) in ${pages.length} page(s)\n`);
  for (const p of problems) console.error(`  ${p.file}${p.line ? `:${p.line}` : ""}  ${p.message}`);
  console.error("");
  process.exit(1);
}
const links = pages.reduce((n, p) => n + p.links.length, 0);
console.log(`Link check: ${pages.length} pages, ${links} links, all good.`);
