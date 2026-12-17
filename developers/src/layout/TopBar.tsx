import { Menu, Moon, Search, Sun } from "lucide-react";
import { Link, NavLink, useLocation } from "react-router";
import { ENVIRONMENTS, useEnv, type EnvName } from "../lib/env.tsx";
import { nav, preloadRoute } from "../lib/pages.ts";
import { useTheme } from "../lib/theme.tsx";

export const isMac = typeof navigator !== "undefined" && /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent);

export function LogoMark() {
  return (
    <svg className="logo-mark" viewBox="0 0 32 32" width="28" height="28" aria-hidden>
      <rect width="32" height="32" rx="8" fill="var(--brand)" />
      <path d="M9 23 16 8l7 15M11.8 17.5h8.4" fill="none" stroke="#fff" strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function ThemeToggle() {
  const { theme, toggle } = useTheme();
  const dark = theme === "dark";
  return (
    <button
      type="button"
      className="icon-btn"
      onClick={toggle}
      aria-label={dark ? "Switch to light theme" : "Switch to dark theme"}
      title={dark ? "Light theme" : "Dark theme"}
    >
      {dark ? <Sun size={18} aria-hidden /> : <Moon size={18} aria-hidden />}
    </button>
  );
}

function EnvBadge() {
  const { env, setEnv } = useEnv();
  return (
    <label className={`env-badge env-${env}`} title="Which environment the values on these pages are for">
      <span className="env-dot" aria-hidden />
      <span className="sr-only">Environment</span>
      <select value={env} onChange={(e) => setEnv(e.target.value as EnvName)}>
        {(Object.keys(ENVIRONMENTS) as EnvName[]).map((k) => (
          <option key={k} value={k}>
            {ENVIRONMENTS[k].label}
            {k === "production" ? " (soon)" : ""}
          </option>
        ))}
      </select>
    </label>
  );
}

export function currentSection(pathname: string): string {
  return pathname.split("/").filter(Boolean)[0] ?? "";
}

export function TopBar({ onSearch, onMenu, menuOpen }: { onSearch: () => void; onMenu: () => void; menuOpen: boolean }) {
  const { pathname } = useLocation();
  const active = currentSection(pathname);
  return (
    <header className="topbar">
      <div className="topbar-row">
        <button
          type="button"
          className="icon-btn menu-btn"
          aria-label="Open navigation"
          aria-expanded={menuOpen}
          aria-controls="nav-drawer"
          onClick={onMenu}
        >
          <Menu size={20} aria-hidden />
        </button>
        <Link to="/" className="logo" aria-label="Adera Developers home">
          <LogoMark />
          <span className="logo-name">Adera</span>
          <span className="logo-sub">Developers</span>
        </Link>
        <button type="button" className="search-btn" onClick={onSearch} aria-label="Search the documentation" aria-keyshortcuts="Control+K Meta+K /">
          <Search size={16} aria-hidden />
          <span className="search-btn-text">Search docs…</span>
          <kbd className="search-kbd">{isMac ? "⌘K" : "Ctrl K"}</kbd>
        </button>
        <div className="topbar-actions">
          <EnvBadge />
          <ThemeToggle />
        </div>
      </div>
      <nav className="section-tabs" aria-label="Sections">
        <div className="section-tabs-inner">
          {nav.sections.map((s) => (
            <NavLink
              key={s.slug}
              to={s.href}
              className={() => `section-tab${active === s.slug ? " active" : ""}`}
              aria-current={active === s.slug ? "page" : undefined}
              onMouseEnter={() => preloadRoute(s.href)}
            >
              {s.label}
            </NavLink>
          ))}
        </div>
      </nav>
    </header>
  );
}
