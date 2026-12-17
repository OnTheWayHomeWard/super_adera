import { ChevronDown } from "lucide-react";
import { useEffect, useState } from "react";
import type { Heading } from "../lib/types.ts";

/** Id of the last heading scrolled past (the one being read). */
function useScrollSpy(ids: string[]): string | undefined {
  const [active, setActive] = useState<string | undefined>(ids[0]);
  useEffect(() => {
    if (ids.length === 0) return;
    let frame = 0;
    const update = () => {
      frame = 0;
      let current: string | undefined = ids[0];
      for (const id of ids) {
        const el = document.getElementById(id);
        if (el && el.getBoundingClientRect().top < 130) current = id;
      }
      // At the very bottom, the last heading is the one being read.
      if (window.innerHeight + window.scrollY >= document.documentElement.scrollHeight - 4) current = ids[ids.length - 1];
      setActive(current);
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener("scroll", onScroll, { passive: true });
    window.addEventListener("resize", onScroll);
    const t = window.setTimeout(update, 400); // after the page chunk renders
    return () => {
      window.removeEventListener("scroll", onScroll);
      window.removeEventListener("resize", onScroll);
      window.clearTimeout(t);
      if (frame) cancelAnimationFrame(frame);
    };
  }, [ids.join("|")]); // eslint-disable-line react-hooks/exhaustive-deps
  return active;
}

function TocList({ toc, active }: { toc: Heading[]; active?: string }) {
  return (
    <ul className="toc-list">
      {toc.map((h) => (
        <li key={h.id} className={h.depth === 3 ? "toc-sub" : undefined}>
          <a href={`#${h.id}`} className={active === h.id ? "active" : undefined} aria-current={active === h.id ? "location" : undefined}>
            {h.text}
          </a>
        </li>
      ))}
    </ul>
  );
}

export function TocRail({ toc }: { toc: Heading[] }) {
  const active = useScrollSpy(toc.map((h) => h.id));
  return (
    <aside className="toc-rail">
      {toc.length > 0 && (
        <nav className="toc" aria-label="On this page">
          <p className="toc-title">On this page</p>
          <TocList toc={toc} active={active} />
        </nav>
      )}
    </aside>
  );
}

/** Small screens: a collapsible "On this page" above the content. */
export function TocMobile({ toc }: { toc: Heading[] }) {
  if (toc.length < 2) return null;
  return (
    <details className="toc-mobile">
      <summary>
        On this page <ChevronDown size={16} aria-hidden className="toc-mobile-chevron" />
      </summary>
      <nav aria-label="On this page">
        <TocList toc={toc} />
      </nav>
    </details>
  );
}
