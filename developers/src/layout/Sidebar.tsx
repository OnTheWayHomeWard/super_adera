import { X } from "lucide-react";
import { useEffect, useRef } from "react";
import { Link, useLocation } from "react-router";
import type { NavSection } from "../lib/nav.ts";
import { nav, preloadRoute } from "../lib/pages.ts";
import { currentSection, LogoMark } from "./TopBar.tsx";

export function SectionPages({ section, current }: { section: NavSection; current: string }) {
  return (
    <>
      {section.groups.map((g, gi) => (
        <div className="side-group" key={g.label ?? `g${gi}`}>
          {g.label && <p className="side-group-label">{g.label}</p>}
          <ul>
            {g.pages.map((p) => (
              <li key={p.route}>
                <Link
                  to={p.route}
                  className={`side-link${p.route === current ? " active" : ""}`}
                  aria-current={p.route === current ? "page" : undefined}
                  onMouseEnter={() => preloadRoute(p.route)}
                >
                  {p.title}
                </Link>
              </li>
            ))}
          </ul>
        </div>
      ))}
    </>
  );
}

export function Sidebar({ section, current }: { section?: NavSection; current: string }) {
  if (!section) return <aside className="sidebar" aria-hidden />;
  return (
    <aside className="sidebar">
      <nav className="sidebar-inner" aria-label={`${section.label} pages`}>
        <p className="side-section-label">{section.label}</p>
        <SectionPages section={section} current={current} />
      </nav>
    </aside>
  );
}

/** Mobile navigation: every section, with the current section's pages open. */
export function NavDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const { pathname } = useLocation();
  const route = pathname.replace(/\/+$/, "") || "/";
  const active = currentSection(pathname);

  useEffect(() => {
    const d = ref.current;
    if (!d) return;
    if (open && !d.open) d.showModal();
    if (!open && d.open) d.close();
  }, [open]);

  // Close when the user navigates.
  useEffect(() => {
    onClose();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pathname]);

  return (
    <dialog
      ref={ref}
      id="nav-drawer"
      className="drawer"
      aria-label="Navigation"
      onClose={onClose}
      onClick={(e) => {
        if (e.target === ref.current) onClose();
      }}
    >
      <div className="drawer-panel">
        <div className="drawer-head">
          <Link to="/" className="logo" onClick={onClose}>
            <LogoMark />
            <span className="logo-name">Adera</span>
            <span className="logo-sub">Developers</span>
          </Link>
          <button type="button" className="icon-btn" aria-label="Close navigation" onClick={onClose}>
            <X size={20} aria-hidden />
          </button>
        </div>
        <nav aria-label="All sections" className="drawer-nav">
          {nav.sections.map((s) => (
            <div key={s.slug} className={`drawer-section${s.slug === active ? " open" : ""}`}>
              <Link to={s.href} className="drawer-section-link" aria-current={s.slug === active ? "true" : undefined}>
                {s.label}
              </Link>
              {s.slug === active && (
                <div className="drawer-pages">
                  <SectionPages section={s} current={route} />
                </div>
              )}
            </div>
          ))}
        </nav>
      </div>
    </dialog>
  );
}
