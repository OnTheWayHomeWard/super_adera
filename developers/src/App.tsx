import { MDXProvider } from "@mdx-js/react";
import { lazy, Suspense, useCallback, useEffect, useState } from "react";
import { Route, Routes } from "react-router";
import { DocPage, HomePage, NotFound } from "./layout/Pages.tsx";
import { NavDrawer } from "./layout/Sidebar.tsx";
import { TopBar } from "./layout/TopBar.tsx";
import { allPages } from "./lib/pages.ts";
import { mdxComponents } from "./mdx/components.tsx";

const SearchDialog = lazy(() => import("./search/SearchDialog.tsx"));

function isTyping(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null;
  if (!el) return false;
  const tag = el.tagName;
  return tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || el.isContentEditable;
}

export function App() {
  const [searchOpen, setSearchOpen] = useState(false);
  const [menuOpen, setMenuOpen] = useState(false);
  const openSearch = useCallback(() => setSearchOpen(true), []);
  const closeMenu = useCallback(() => setMenuOpen(false), []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.key === "k" || e.key === "K") && (e.metaKey || e.ctrlKey)) {
        e.preventDefault();
        setSearchOpen((o) => !o);
      } else if (e.key === "/" && !e.metaKey && !e.ctrlKey && !e.altKey && !isTyping(e.target)) {
        e.preventDefault();
        setSearchOpen(true);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  return (
    <MDXProvider components={mdxComponents}>
      <a className="skip-link" href="#main">
        Skip to content
      </a>
      <TopBar onSearch={openSearch} onMenu={() => setMenuOpen(true)} menuOpen={menuOpen} />
      <NavDrawer open={menuOpen} onClose={closeMenu} />
      <Routes>
        {allPages.map((p) => (
          <Route
            key={p.route}
            path={p.route}
            element={p.route === "/" ? <HomePage key={p.route} page={p} /> : <DocPage key={p.route} page={p} />}
          />
        ))}
        <Route path="*" element={<NotFound onSearch={openSearch} />} />
      </Routes>
      <footer className="site-footer">
        <p>
          Adera Developers. Guides and API reference for partners who build mini apps for the Adera super app.
        </p>
      </footer>
      {searchOpen && (
        <Suspense fallback={null}>
          <SearchDialog onClose={() => setSearchOpen(false)} />
        </Suspense>
      )}
    </MDXProvider>
  );
}
