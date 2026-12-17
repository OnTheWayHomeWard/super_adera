// Search dialog (Ctrl/Cmd+K or "/"). Loaded on first use, together with the index, so pages stay light.
import { CornerDownLeft, FileText, Hash, Search } from "lucide-react";
import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import { useNavigate } from "react-router";
import docs from "virtual:adera-search";
import { nav } from "../lib/pages.ts";
import { createIndex, search, type SearchHit } from "../lib/search.ts";

const index = createIndex(docs);

function highlight(text: string, terms: string[]): ReactNode {
  if (!text || terms.length === 0) return text;
  const escaped = terms.filter(Boolean).map((t) => t.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"));
  if (escaped.length === 0) return text;
  const re = new RegExp(`(${escaped.join("|")})`, "gi");
  return text.split(re).map((part, i) => (i % 2 === 1 ? <mark key={i}>{part}</mark> : part));
}

export default function SearchDialog({ onClose }: { onClose: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const [query, setQuery] = useState("");
  const [selected, setSelected] = useState(0);
  const navigate = useNavigate();
  const id = useId();

  useEffect(() => {
    const d = ref.current;
    if (d && !d.open) d.showModal();
    inputRef.current?.focus();
  }, []);

  const groups = useMemo(() => search(index, query), [query]);
  const flat: SearchHit[] = useMemo(() => groups.flatMap((g) => g.hits), [groups]);

  useEffect(() => setSelected(0), [query]);
  useEffect(() => {
    listRef.current?.querySelector<HTMLElement>('[aria-selected="true"]')?.scrollIntoView({ block: "nearest" });
  }, [selected]);

  const go = (hit: SearchHit) => {
    onClose();
    navigate(hit.route + (hit.anchor ? `#${hit.anchor}` : ""));
  };

  const onKey = (e: KeyboardEvent) => {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      setSelected((s) => Math.min(flat.length - 1, s + 1));
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setSelected((s) => Math.max(0, s - 1));
    } else if (e.key === "Enter" && flat[selected]) {
      e.preventDefault();
      go(flat[selected]);
    }
  };

  let n = -1;
  return (
    <dialog
      ref={ref}
      className="search-dialog"
      aria-label="Search the documentation"
      onClose={onClose}
      onClick={(e) => {
        if (e.target === ref.current) onClose();
      }}
    >
      <div className="search-panel">
        <div className="search-input-row">
          <Search size={18} aria-hidden />
          <input
            ref={inputRef}
            type="search"
            role="combobox"
            aria-expanded={flat.length > 0}
            aria-controls={`${id}-list`}
            aria-activedescendant={flat[selected] ? `${id}-opt-${selected}` : undefined}
            aria-autocomplete="list"
            placeholder="Search guides, endpoints, errors…"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={onKey}
            autoComplete="off"
            spellCheck={false}
          />
          <button type="button" className="search-esc" onClick={onClose} aria-label="Close search">
            Esc
          </button>
        </div>

        <div className="search-results" ref={listRef} id={`${id}-list`} role="listbox" aria-label="Results">
          {query.trim() === "" && (
            <div className="search-empty">
              <p className="search-group-label">Sections</p>
              <ul className="search-sections">
                {nav.sections.map((s) => (
                  <li key={s.slug}>
                    <button type="button" onClick={() => go({ id: s.slug, route: s.href, anchor: "", pageTitle: s.label, heading: "", snippet: "", terms: [] })}>
                      {s.label}
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          )}
          {query.trim() !== "" && flat.length === 0 && (
            <p className="search-none">
              No results for “{query.trim()}”. Try another word, an endpoint path or an error code.
            </p>
          )}
          {groups.map((g) => (
            <div key={g.section} role="group" aria-labelledby={`${id}-g-${g.section || "home"}`}>
              <p className="search-group-label" id={`${id}-g-${g.section || "home"}`}>
                {g.label}
              </p>
              {g.hits.map((h) => {
                n += 1;
                const i = n;
                return (
                  <div
                    key={h.id}
                    id={`${id}-opt-${i}`}
                    role="option"
                    aria-selected={i === selected}
                    className="search-hit"
                    onMouseMove={() => setSelected(i)}
                    onClick={() => go(h)}
                  >
                    <span className="search-hit-icon" aria-hidden>
                      {h.heading ? <Hash size={16} /> : <FileText size={16} />}
                    </span>
                    <span className="search-hit-main">
                      <span className="search-hit-title">{highlight(h.heading || h.pageTitle, h.terms)}</span>
                      {h.heading && <span className="search-hit-page">{h.pageTitle}</span>}
                      {h.snippet && <span className="search-hit-snippet">{highlight(h.snippet, h.terms)}</span>}
                    </span>
                    <CornerDownLeft className="search-hit-enter" size={14} aria-hidden />
                  </div>
                );
              })}
            </div>
          ))}
        </div>
        <div className="search-foot" aria-hidden>
          <span>
            <kbd>↑</kbd> <kbd>↓</kbd> to move
          </span>
          <span>
            <kbd>Enter</kbd> to open
          </span>
          <span>
            <kbd>Esc</kbd> to close
          </span>
        </div>
      </div>
    </dialog>
  );
}
