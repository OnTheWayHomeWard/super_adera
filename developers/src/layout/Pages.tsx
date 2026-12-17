import { ArrowLeft, ArrowRight, Search } from "lucide-react";
import { Component, Suspense, useEffect, useLayoutEffect, type ReactNode } from "react";
import { Link, useLocation } from "react-router";
import { prevNext } from "../lib/nav.ts";
import { nav, pageComponent, preloadRoute } from "../lib/pages.ts";
import { sectionLabel } from "../lib/sections.ts";
import type { PageMeta } from "../lib/types.ts";
import { PageTitleContext } from "../mdx/page-context.ts";
import { Sidebar } from "./Sidebar.tsx";
import { TocMobile, TocRail } from "./Toc.tsx";

const SITE = "Adera Developers";

function useDocumentTitle(title?: string) {
  useEffect(() => {
    document.title = title ? `${title} · ${SITE}` : SITE;
  }, [title]);
}

/** Scrolls to the #anchor (once the page chunk has rendered) or to the top on a new page. */
function ScrollOnArrive() {
  const { pathname, hash } = useLocation();
  useLayoutEffect(() => {
    if (hash) {
      const el = document.getElementById(decodeURIComponent(hash.slice(1)));
      if (el) {
        el.scrollIntoView();
        return;
      }
    }
    window.scrollTo(0, 0);
  }, [pathname, hash]);
  return null;
}

class PageErrorBoundary extends Component<{ children: ReactNode; resetKey: string }, { error?: Error }> {
  state: { error?: Error } = {};
  static getDerivedStateFromError(error: Error) {
    return { error };
  }
  componentDidUpdate(prev: { resetKey: string }) {
    if (prev.resetKey !== this.props.resetKey && this.state.error) this.setState({ error: undefined });
  }
  render() {
    if (this.state.error) {
      return (
        <div className="callout callout-warning" role="alert">
          <div className="callout-body">
            <p className="callout-title">This page could not be loaded.</p>
            <p>The site may have been updated. Reload to get the latest version.</p>
            <p>
              <button type="button" className="btn" onClick={() => window.location.reload()}>
                Reload
              </button>
            </p>
          </div>
        </div>
      );
    }
    return this.props.children;
  }
}

function PageSkeleton() {
  return (
    <div className="skeleton" aria-busy="true" aria-label="Loading">
      <div />
      <div />
      <div />
    </div>
  );
}

function PrevNext({ route }: { route: string }) {
  const { prev, next } = prevNext(nav, route);
  if (!prev && !next) return null;
  return (
    <nav className="prev-next" aria-label="Previous and next page">
      {prev ? (
        <Link to={prev.route} className="pn pn-prev" onMouseEnter={() => preloadRoute(prev.route)}>
          <span className="pn-label">
            <ArrowLeft size={14} aria-hidden /> Previous
          </span>
          <span className="pn-title">{prev.title}</span>
        </Link>
      ) : (
        <span />
      )}
      {next && (
        <Link to={next.route} className="pn pn-next" onMouseEnter={() => preloadRoute(next.route)}>
          <span className="pn-label">
            Next <ArrowRight size={14} aria-hidden />
          </span>
          <span className="pn-title">{next.title}</span>
        </Link>
      )}
    </nav>
  );
}

export function DocPage({ page }: { page: PageMeta }) {
  const Content = pageComponent(page);
  const section = nav.sections.find((s) => s.slug === page.section);
  useDocumentTitle(page.title);
  return (
    <div className="doc-layout">
      <Sidebar section={section} current={page.route} />
      <main id="main" className="doc-main" tabIndex={-1}>
        <article className="prose">
          <header className="page-header">
            {page.section && <p className="page-eyebrow">{section?.label ?? sectionLabel(page.section)}</p>}
            <h1>{page.title}</h1>
            {page.description && <p className="page-lead">{page.description}</p>}
          </header>
          <TocMobile toc={page.toc} />
          <PageTitleContext.Provider value={page.title}>
            <PageErrorBoundary resetKey={page.route}>
              <Suspense fallback={<PageSkeleton />}>
                <Content />
                <ScrollOnArrive />
              </Suspense>
            </PageErrorBoundary>
          </PageTitleContext.Provider>
        </article>
        <PrevNext route={page.route} />
      </main>
      <TocRail toc={page.toc} />
    </div>
  );
}

export function HomePage({ page }: { page: PageMeta }) {
  const Content = pageComponent(page);
  useDocumentTitle(undefined);
  return (
    <main id="main" className="home-main" tabIndex={-1}>
      <article className="prose prose-home">
        <PageTitleContext.Provider value={page.title}>
          <PageErrorBoundary resetKey={page.route}>
            <Suspense fallback={<PageSkeleton />}>
              <Content />
              <ScrollOnArrive />
            </Suspense>
          </PageErrorBoundary>
        </PageTitleContext.Provider>
      </article>
    </main>
  );
}

export function NotFound({ onSearch }: { onSearch: () => void }) {
  const { pathname } = useLocation();
  useDocumentTitle("Page not found");
  return (
    <main id="main" className="home-main" tabIndex={-1}>
      <div className="not-found">
        <p className="not-found-code">404</p>
        <h1>This page does not exist</h1>
        <p className="page-lead">
          Nothing lives at <code>{pathname}</code>. It may have moved. Search for it, or start from a section below.
        </p>
        <div className="not-found-actions">
          <button type="button" className="btn btn-primary" onClick={onSearch}>
            <Search size={16} aria-hidden /> Search the docs
          </button>
          <Link to="/" className="btn">
            Go to the home page
          </Link>
        </div>
        <ul className="not-found-sections">
          {nav.sections.map((s) => (
            <li key={s.slug}>
              <Link to={s.href}>{s.label}</Link>
            </li>
          ))}
        </ul>
      </div>
    </main>
  );
}
