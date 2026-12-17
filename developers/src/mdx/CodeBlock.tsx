// Every fenced code block: a header (title or language, or tabs given by CodeTabs / Exchange), copy and wrap buttons.
import { Check, Copy, WrapText } from "lucide-react";
import { useRef, useState, type CSSProperties, type ReactNode } from "react";
import { copyText } from "../lib/clipboard.ts";

export interface CodeBlockProps {
  "data-title"?: string;
  "data-label"?: string;
  "data-lang"?: string;
  "data-wrap"?: string;
  className?: string;
  style?: CSSProperties;
  children?: ReactNode;
  /** Replaces the title in the header (CodeTabs puts its tab list here). */
  header?: ReactNode;
}

export function CopyButton({ getText, label = "Copy code" }: { getText: () => string; label?: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <button
      type="button"
      className="icon-btn icon-btn-sm"
      aria-label={copied ? "Copied" : label}
      title={copied ? "Copied" : label}
      onClick={async () => {
        if (await copyText(getText())) {
          setCopied(true);
          window.setTimeout(() => setCopied(false), 1600);
        }
      }}
    >
      {copied ? <Check size={15} aria-hidden /> : <Copy size={15} aria-hidden />}
      <span className="sr-only" aria-live="polite">
        {copied ? "Copied" : ""}
      </span>
    </button>
  );
}

export function CodeBlock(props: CodeBlockProps) {
  const { className, style, children, header } = props;
  const label = props["data-label"] ?? props["data-title"] ?? "";
  const [wrap, setWrap] = useState(props["data-wrap"] === "true");
  const preRef = useRef<HTMLPreElement>(null);
  const isShiki = className?.includes("shiki");

  return (
    <div className="code-block" data-lang={props["data-lang"]}>
      <div className="code-head">
        <div className="code-head-left">{header ?? <span className="code-title">{label}</span>}</div>
        <div className="code-actions">
          <button
            type="button"
            className="icon-btn icon-btn-sm"
            aria-pressed={wrap}
            aria-label="Wrap long lines"
            title={wrap ? "Do not wrap lines" : "Wrap long lines"}
            onClick={() => setWrap((w) => !w)}
          >
            <WrapText size={15} aria-hidden />
          </button>
          <CopyButton getText={() => (preRef.current?.textContent ?? "").replace(/\n$/, "")} />
        </div>
      </div>
      <pre
        ref={preRef}
        className={[isShiki ? className : "shiki", wrap ? "wrap" : ""].filter(Boolean).join(" ")}
        style={style}
        tabIndex={0}
        aria-label={label ? `${label} code` : "Code"}
      >
        {children}
      </pre>
    </div>
  );
}
