// The MDX components every page can use without importing them (see README "Component cheat sheet").
import {
  ArrowRight,
  Bell,
  BookOpen,
  Code,
  CreditCard,
  FlaskConical,
  Info,
  Key,
  Lightbulb,
  Lock,
  OctagonAlert,
  Shield,
  TriangleAlert,
  Users,
  Wallet,
  Zap,
  type LucideIcon,
} from "lucide-react";
import {
  Children,
  cloneElement,
  isValidElement,
  useCallback,
  useId,
  useRef,
  useSyncExternalStore,
  type AnchorHTMLAttributes,
  type HTMLAttributes,
  type KeyboardEvent,
  type ReactElement,
  type ReactNode,
} from "react";
import { Link } from "react-router";
import { envValue, useEnv } from "../lib/env.tsx";
import { preloadRoute } from "../lib/pages.ts";
import { readStore, writeStore } from "../lib/storage.ts";
import { CodeBlock, type CodeBlockProps } from "./CodeBlock.tsx";
import { usePageTitle } from "./page-context.ts";

/* ---------- Callout ---------- */

const CALLOUT_ICONS: Record<string, LucideIcon> = {
  info: Info,
  tip: Lightbulb,
  warning: TriangleAlert,
  danger: OctagonAlert,
};
const CALLOUT_LABELS: Record<string, string> = { info: "Note", tip: "Tip", warning: "Warning", danger: "Important" };

export function Callout({
  type = "info",
  title,
  children,
}: {
  type?: "info" | "tip" | "warning" | "danger";
  title?: string;
  children?: ReactNode;
}) {
  const t = type in CALLOUT_ICONS ? type : "info";
  const Icon = CALLOUT_ICONS[t];
  return (
    <aside className={`callout callout-${t}`} role="note" aria-label={title ?? CALLOUT_LABELS[t]}>
      <Icon className="callout-icon" size={18} aria-hidden />
      <div className="callout-body">
        {title && <p className="callout-title">{title}</p>}
        {children}
      </div>
    </aside>
  );
}

/* ---------- Steps ---------- */

export function Steps({ children }: { children?: ReactNode }) {
  return <ol className="steps">{children}</ol>;
}

export function Step({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <li className="step">
      <p className="step-title">{title}</p>
      <div className="step-body">{children}</div>
    </li>
  );
}

/* ---------- CodeTabs (language remembered across the site) ---------- */

const LANG_KEY = "adera-dev-code-lang";
const LANG_EVENT = "adera-code-lang";

function subscribeLang(cb: () => void) {
  window.addEventListener(LANG_EVENT, cb);
  window.addEventListener("storage", cb);
  return () => {
    window.removeEventListener(LANG_EVENT, cb);
    window.removeEventListener("storage", cb);
  };
}

function useRememberedLang(): [string | null, (l: string) => void] {
  const lang = useSyncExternalStore(subscribeLang, () => readStore(LANG_KEY), () => null);
  const set = useCallback((l: string) => {
    writeStore(LANG_KEY, l);
    window.dispatchEvent(new Event(LANG_EVENT));
  }, []);
  return [lang, set];
}

function codeChildren(children: ReactNode): ReactElement<CodeBlockProps>[] {
  return Children.toArray(children).filter((c): c is ReactElement<CodeBlockProps> => isValidElement(c));
}

function blockLabel(el: ReactElement<CodeBlockProps>, i: number): string {
  return el.props["data-title"] ?? el.props["data-label"] ?? `Tab ${i + 1}`;
}

export function CodeTabs({ children }: { children?: ReactNode }) {
  const blocks = codeChildren(children);
  const labels = blocks.map(blockLabel);
  const [remembered, setRemembered] = useRememberedLang();
  const active = Math.max(0, remembered ? labels.indexOf(remembered) : 0);
  const id = useId();
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  if (blocks.length === 0) return null;

  const onKey = (e: KeyboardEvent) => {
    let next = -1;
    if (e.key === "ArrowRight") next = (active + 1) % blocks.length;
    else if (e.key === "ArrowLeft") next = (active - 1 + blocks.length) % blocks.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = blocks.length - 1;
    if (next >= 0) {
      e.preventDefault();
      setRemembered(labels[next]);
      tabRefs.current[next]?.focus();
    }
  };

  const tabs = (
    <div className="code-tabs" role="tablist" aria-label="Code language" onKeyDown={onKey}>
      {labels.map((l, i) => (
        <button
          key={l + i}
          ref={(el) => {
            tabRefs.current[i] = el;
          }}
          type="button"
          role="tab"
          id={`${id}-tab-${i}`}
          aria-selected={i === active}
          aria-controls={`${id}-panel`}
          tabIndex={i === active ? 0 : -1}
          className="code-tab"
          onClick={() => setRemembered(l)}
        >
          {l}
        </button>
      ))}
    </div>
  );

  return (
    <div className="code-tabs-wrap" role="tabpanel" id={`${id}-panel`} aria-labelledby={`${id}-tab-${active}`}>
      {cloneElement(blocks[active], { header: tabs, key: active })}
    </div>
  );
}

/* ---------- Endpoint ---------- */

function PathText({ path }: { path: string }) {
  const parts = path.split(/(\{[^}]+\}|:[A-Za-z_]+)/g).filter(Boolean);
  return (
    <>
      {parts.map((p, i) =>
        /^(\{[^}]+\}|:[A-Za-z_]+)$/.test(p) ? (
          <span key={i} className="path-param">
            {p}
          </span>
        ) : (
          p
        ),
      )}
    </>
  );
}

export function MethodPill({ method }: { method: string }) {
  const m = method.toUpperCase();
  return <span className={`method method-${m.toLowerCase()}`}>{m}</span>;
}

export function Endpoint({ method, path, auth }: { method: string; path: string; auth?: string }) {
  return (
    <div className="endpoint">
      <div className="endpoint-line">
        <MethodPill method={method} />
        <code className="endpoint-path">
          <PathText path={path} />
        </code>
      </div>
      {auth && (
        <div className="endpoint-auth">
          <Lock size={14} aria-hidden />
          <span>
            <span className="endpoint-auth-label">Auth:</span> {auth}
          </span>
        </div>
      )}
    </div>
  );
}

/* ---------- Exchange (request + response side by side) ---------- */

function statusTone(status?: string): string {
  if (!status) return "gray";
  const n = parseInt(status, 10);
  if (n >= 200 && n < 300) return "green";
  if (n >= 300 && n < 400) return "blue";
  if (n >= 400 && n < 500) return "amber";
  if (n >= 500) return "red";
  return "gray";
}

export function Exchange({ title, status, children }: { title?: string; status?: string | number; children?: ReactNode }) {
  const blocks = codeChildren(children);
  const [req, res, ...rest] = blocks;
  const s = status === undefined ? undefined : String(status);
  return (
    <figure className="exchange">
      {title && <figcaption className="exchange-title">{title}</figcaption>}
      <div className="exchange-grid">
        {req &&
          cloneElement(req, {
            header: (
              <span className="code-title">
                Request{req.props["data-title"] ? <span className="code-subtitle"> · {req.props["data-title"]}</span> : null}
              </span>
            ),
          })}
        {res &&
          cloneElement(res, {
            header: (
              <span className="code-title">
                Response
                {s && <Badge tone={statusTone(s)}>{s}</Badge>}
                {res.props["data-title"] ? <span className="code-subtitle"> · {res.props["data-title"]}</span> : null}
              </span>
            ),
          })}
      </div>
      {rest}
    </figure>
  );
}

/* ---------- Params, Badge ---------- */

export function Params({ children }: { children?: ReactNode }) {
  return <div className="params">{children}</div>;
}

export function Badge({ tone = "gray", children }: { tone?: string; children?: ReactNode }) {
  const t = ["green", "blue", "amber", "red", "gray", "purple"].includes(tone) ? tone : "gray";
  return <span className={`badge badge-${t}`}>{children}</span>;
}

/* ---------- Cards ---------- */

const CARD_ICONS: Record<string, LucideIcon> = {
  key: Key,
  bell: Bell,
  card: CreditCard,
  bolt: Zap,
  shield: Shield,
  code: Code,
  users: Users,
  wallet: Wallet,
  flask: FlaskConical,
  book: BookOpen,
};

export function Cards({ children }: { children?: ReactNode }) {
  return <div className="cards">{children}</div>;
}

export function Card({ title, href, icon, children }: { title: string; href?: string; icon?: string; children?: ReactNode }) {
  const Icon = icon ? CARD_ICONS[icon] : undefined;
  const body = (
    <>
      {Icon && (
        <span className="card-icon" aria-hidden>
          <Icon size={18} />
        </span>
      )}
      <span className="card-title">
        {title}
        {href && <ArrowRight className="card-arrow" size={16} aria-hidden />}
      </span>
      {children && <span className="card-text">{children}</span>}
    </>
  );
  if (!href) return <div className="card">{body}</div>;
  if (href.startsWith("/"))
    return (
      <Link className="card card-link" to={href} onMouseEnter={() => preloadRoute(href)} onFocus={() => preloadRoute(href)}>
        {body}
      </Link>
    );
  return (
    <a className="card card-link" href={href} target="_blank" rel="noreferrer noopener">
      {body}
    </a>
  );
}

/* ---------- Flow ---------- */

export function Flow({ steps }: { steps: string[] }) {
  return (
    <ol className="flow" aria-label="Flow">
      {steps.map((s, i) => (
        <li key={i} className="flow-step">
          <span className="flow-box">{s}</span>
          {i < steps.length - 1 && <ArrowRight className="flow-arrow" size={18} aria-label="then" />}
        </li>
      ))}
    </ol>
  );
}

/* ---------- Placeholder ---------- */

export function Placeholder({ name }: { name: string }) {
  const { env } = useEnv();
  const value = envValue(env, name);
  return (
    <code className="placeholder" title={`$${name}`}>
      {value ?? `$${name}`}
    </code>
  );
}

/* ---------- Home page hero (home page only) ---------- */

export function Hero({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <header className="hero">
      <p className="hero-eyebrow">Adera Developers</p>
      <h1 className="hero-title">{title}</h1>
      <div className="hero-text">{children}</div>
    </header>
  );
}

/* ---------- Markdown element overrides ---------- */

function headingText(children: ReactNode): string {
  return Children.toArray(children)
    .map((c) => (typeof c === "string" || typeof c === "number" ? String(c) : isValidElement(c) ? headingText((c.props as { children?: ReactNode }).children) : ""))
    .join("");
}

function makeHeading(Tag: "h2" | "h3" | "h4") {
  return function AnchoredHeading({ id, children, ...rest }: HTMLAttributes<HTMLHeadingElement>) {
    return (
      <Tag id={id} {...rest} className="anchored">
        {children}
        {id && (
          <a className="anchor" href={`#${id}`} aria-label={`Link to "${headingText(children)}"`}>
            #
          </a>
        )}
      </Tag>
    );
  };
}

/** A leading "# Title" that repeats the frontmatter title is dropped (the page header already shows it). */
function H1({ children, ...rest }: HTMLAttributes<HTMLHeadingElement>) {
  const title = usePageTitle();
  if (title && headingText(children).trim() === title) return null;
  return (
    <h2 {...rest} className="anchored h1-in-body">
      {children}
    </h2>
  );
}

function A({ href = "", children, ...rest }: AnchorHTMLAttributes<HTMLAnchorElement>) {
  if (href.startsWith("/") && !href.startsWith("//")) {
    return (
      <Link to={href} onMouseEnter={() => preloadRoute(href)} onFocus={() => preloadRoute(href)} {...rest}>
        {children}
      </Link>
    );
  }
  if (href.startsWith("#")) return <a href={href} {...rest}>{children}</a>;
  return (
    <a href={href} target="_blank" rel="noreferrer noopener" {...rest}>
      {children}
    </a>
  );
}

function Table(props: HTMLAttributes<HTMLTableElement>) {
  return (
    <div className="table-wrap" tabIndex={0} role="region" aria-label="Table">
      <table {...props} />
    </div>
  );
}

export const mdxComponents = {
  Callout,
  Steps,
  Step,
  CodeTabs,
  Endpoint,
  Exchange,
  Params,
  Badge,
  Cards,
  Card,
  Flow,
  Placeholder,
  Hero,
  pre: CodeBlock,
  h1: H1,
  h2: makeHeading("h2"),
  h3: makeHeading("h3"),
  h4: makeHeading("h4"),
  a: A,
  table: Table,
};
