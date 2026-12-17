// The page list (built from the .mdx files at build time) and lazy loaders: each page is its own chunk.
import { lazy, type ComponentType, type LazyExoticComponent } from "react";
import pages from "virtual:adera-pages";
import { buildNav } from "./nav.ts";
import type { PageMeta } from "./types.ts";

type MdxModule = { default: ComponentType<Record<string, unknown>> };

const loaders = import.meta.glob<MdxModule>("../content/**/*.mdx");

export const allPages: PageMeta[] = pages;
export const pageByRoute = new Map(allPages.map((p) => [p.route, p]));
export const nav = buildNav(allPages);

const cache = new Map<string, LazyExoticComponent<ComponentType<Record<string, unknown>>>>();

export function pageComponent(page: PageMeta) {
  let c = cache.get(page.file);
  if (!c) {
    const loader = loaders[`../content/${page.file}`];
    c = lazy(loader ?? (() => Promise.reject(new Error(`No page file ${page.file}`))));
    cache.set(page.file, c);
  }
  return c;
}

/** Starts downloading a page's chunk (on hover / focus of a link) so the click feels instant. */
export function preloadRoute(route: string): void {
  const page = pageByRoute.get(route.split("#")[0]);
  if (!page) return;
  const loader = loaders[`../content/${page.file}`];
  if (loader) void loader().catch(() => undefined);
}
