import { Tooltip } from "antd";
import { s } from "../i18n";
import { percent } from "../lib/format";

/** One stacked bar per capability: allowed / denied / not asked, with the numbers on hover and below. */
export function ConsentBar({ granted, denied, notAsked }: { granted: number; denied: number; notAsked: number }) {
  const total = granted + denied + notAsked;
  const parts = [
    { key: "granted", value: granted, color: "#0b6e4f", label: s.apps.users.granted },
    { key: "denied", value: denied, color: "#cf1322", label: s.apps.users.denied },
    { key: "notAsked", value: notAsked, color: "#d9d9d9", label: s.apps.users.notAsked },
  ];
  return (
    <div>
      <div style={{ display: "flex", height: 12, borderRadius: 6, overflow: "hidden", background: "#f0f0f0" }} role="img" aria-label={parts.map((p) => `${p.label} ${p.value}`).join(", ")}>
        {parts.map((p) =>
          p.value > 0 ? (
            <Tooltip key={p.key} title={`${p.label}: ${p.value} (${percent(p.value, total)}%)`}>
              <div style={{ width: `${percent(p.value, total)}%`, background: p.color }} />
            </Tooltip>
          ) : null,
        )}
      </div>
      <div className="muted" style={{ fontSize: 12, marginTop: 2 }}>
        {parts.map((p) => `${p.label} ${p.value}`).join(" · ")}
      </div>
    </div>
  );
}
