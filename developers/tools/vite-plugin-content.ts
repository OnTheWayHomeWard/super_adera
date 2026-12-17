// Vite plugin: exposes the page list (virtual:adera-pages) and the search documents (virtual:adera-search),
// both built from the .mdx files under src/content, and reloads the browser in dev when a page is added or changed.
import { join } from "node:path";
import type { Plugin, ViteDevServer } from "vite";
import { loadPages } from "./content.ts";
import { buildSearchDocs } from "./search.ts";

const PAGES_ID = "virtual:adera-pages";
const SEARCH_ID = "virtual:adera-search";
const RESOLVED = new Map([
  [PAGES_ID, "\0" + PAGES_ID],
  [SEARCH_ID, "\0" + SEARCH_ID],
]);

export default function contentPlugin(root: string): Plugin {
  const contentDir = join(root, "src", "content");
  let isBuild = false;
  let server: ViteDevServer | undefined;

  let cached: ReturnType<typeof loadPages> | undefined;
  const load = () => {
    // A build reads the files once; dev reads them again after every change.
    if (isBuild && cached) return cached;
    const pages = loadPages(contentDir);
    cached = pages;
    const broken = pages.filter((p) => p.problems.some((m) => m.startsWith("MDX parse error")));
    if (broken.length > 0) {
      const lines = broken.map((p) => `src/content/${p.meta.file}: ${p.problems.join("; ")}`).join("\n");
      if (isBuild) throw new Error(`Cannot parse:\n${lines}`);
      server?.config.logger.warn(lines);
    }
    return pages;
  };

  return {
    name: "adera-content",
    configResolved(config) {
      isBuild = config.command === "build";
    },
    configureServer(s) {
      server = s;
      const onChange = (file: string) => {
        if (!file.startsWith(contentDir) || !file.endsWith(".mdx")) return;
        for (const id of RESOLVED.values()) {
          const mod = s.moduleGraph.getModuleById(id);
          if (mod) s.moduleGraph.invalidateModule(mod);
        }
        s.ws.send({ type: "full-reload" });
      };
      s.watcher.on("add", onChange);
      s.watcher.on("unlink", onChange);
      s.watcher.on("change", onChange);
    },
    resolveId(id) {
      return RESOLVED.get(id);
    },
    load(id) {
      if (id === RESOLVED.get(PAGES_ID)) {
        const pages = load().map((p) => p.meta);
        return `export default ${JSON.stringify(pages)};`;
      }
      if (id === RESOLVED.get(SEARCH_ID)) {
        return `export default ${JSON.stringify(buildSearchDocs(load()))};`;
      }
      return undefined;
    },
  };
}
