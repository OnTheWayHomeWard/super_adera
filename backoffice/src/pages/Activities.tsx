import { useInfiniteQuery } from "@tanstack/react-query";
import { Alert, Button, Card, Col, Empty, Rate, Row, Segmented, Select, Space, Spin, Steps, Tag, Typography } from "antd";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { KillActivitiesButton } from "../components/ActivityKill";
import { ConfirmButton, ErrorAlert, Json, PageHeading, RoleGate, StatusTag, Time } from "../components/common";
import { cardPreview, reportPage } from "../lib/activities";
import { api, apiRequest } from "../lib/client";
import { appLabel, shortId } from "../lib/format";
import { useApiQuery, useRefreshKeys } from "../lib/hooks";
import type { ActivityGlobal, ActivityReport, AppView } from "../lib/types";

const REASON = { label: "Reason (staff only, written to the audit log)", minLength: 3, required: true, maxLength: 300 };
const NOTE = { label: "Note (optional, staff only)", minLength: 3, required: false, maxLength: 500 };
const STATUS_FILTERS = [
  { value: "OPEN", label: "Open" },
  { value: "ACTIONED", label: "Actioned" },
  { value: "DISMISSED", label: "Dismissed" },
  { value: "ANY", label: "All" },
];

/**
 * One page for activities across all apps: the global switch on top, the users' reports of cards below.
 * Each app's own settings, kill switch and dropped-card counts stay on the app's Activities tab.
 */
export function ActivitiesPage() {
  return (
    <div>
      <PageHeading title="Activities" subtitle="Cards that mini apps show in the super app's Activity tab" />
      <Typography.Paragraph type="secondary" style={{ maxWidth: 900 }}>
        Each app's activities are switched on, limited and killed on its own page (Mini apps, the app, then the Activities tab). Here you have the switch for every app at once and the cards
        users reported.
      </Typography.Paragraph>
      <GlobalSwitch />
      <Reports />
    </div>
  );
}

/** The global kill, as one compact bar. Everyone sees it; only a super admin can flip it. */
function GlobalSwitch() {
  const global = useApiQuery<ActivityGlobal>(["activity-global"], "activity-settings/global");
  const refresh = useRefreshKeys();
  const set = async (killAll: boolean, reason: string) => {
    await api("activity-settings/global", { method: "PUT", body: { killAll, reason } });
    await refresh(["activity-global"]);
  };
  const g = global.data;
  if (global.error) return <ErrorAlert error={global.error} title="Could not load the global switch" />;
  if (!g) return <Spin style={{ display: "block", margin: "12px 0" }} />;

  const changed = g.updatedAt ? (
    <Typography.Text type="secondary" style={{ fontSize: 12 }}>
      Changed <Time value={g.updatedAt} />
      {g.reason ? <> &middot; reason: {g.reason}</> : null}
    </Typography.Text>
  ) : null;
  const action = (
    <RoleGate ability="activities.global" fallback={<Typography.Text type="secondary">Only a super admin can change this.</Typography.Text>}>
      {g.killAll ? (
        <ConfirmButton
          label="Turn all activities back on"
          size="middle"
          type="primary"
          title="Turn activities back on for every app?"
          okText="Turn back on"
          description="Phones show cards again at their next refresh, from apps whose own settings allow it. Apps killed one by one stay killed."
          reason={REASON}
          onConfirm={(reason) => set(false, reason)}
        />
      ) : (
        <ConfirmButton
          label="Stop all activities"
          size="middle"
          danger
          title="Stop activities for every app?"
          okText="Stop all activities"
          description={
            <Alert
              type="error"
              showIcon
              message="Every phone hides the whole Activity tab at its next refresh (usually within a minute). Use it for an incident that is not limited to one app. Each app's settings are kept."
            />
          }
          reason={REASON}
          onConfirm={(reason) => set(true, reason)}
        />
      )}
    </RoleGate>
  );
  return (
    <Alert
      type={g.killAll ? "error" : "success"}
      showIcon
      style={{ marginBottom: 20, maxWidth: 1100 }}
      message={
        g.killAll ? (
          <span>
            <Tag color="red">ALL KILLED</Tag> Activities are stopped for every app. Phones hide every card.
          </span>
        ) : (
          "Activities run normally. Each app follows its own settings."
        )
      }
      description={changed}
      action={<div style={{ alignSelf: "center" }}>{action}</div>}
    />
  );
}

/** Users' reports of single cards, newest first, as a list of readable cards (no wide table). Kept 90 days. */
function Reports() {
  const [params, setParams] = useSearchParams();
  const status = params.get("status") ?? "OPEN";
  const appId = params.get("appId") ?? undefined;
  const apps = useApiQuery<AppView[]>(["apps"], "apps");
  const appById = new Map((apps.data ?? []).map((a) => [a.id, a]));
  const nameOf = (id: string) => appLabel(appById.get(id), shortId(id));

  const reports = useInfiniteQuery({
    queryKey: ["bo", "activity-reports", status, appId ?? ""],
    initialPageParam: null as string | null,
    queryFn: async ({ pageParam, signal }) =>
      reportPage((await apiRequest<unknown>("activity-reports", { query: { status: status === "ANY" ? undefined : status, appId, cursor: pageParam ?? undefined }, signal })).data),
    getNextPageParam: (last) => last.nextCursor,
  });
  const rows = reports.data?.pages.flatMap((p) => p.items) ?? [];

  const setFilter = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };
  const resolve = async (r: ActivityReport, next: "DISMISSED" | "ACTIONED", note: string) => {
    await api(`activity-reports/${r.id}/resolve`, { method: "POST", body: { status: next, note: note || null } });
    await reports.refetch();
  };

  return (
    <section aria-labelledby="reports-title" style={{ maxWidth: 1100 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap", marginBottom: 8 }}>
        <Typography.Title level={4} id="reports-title" style={{ margin: 0 }}>
          Reported cards
        </Typography.Title>
        <Space wrap>
          <Segmented aria-label="Status" value={status} options={STATUS_FILTERS} onChange={(v) => setFilter("status", String(v))} />
          <Select
            aria-label="App"
            allowClear
            showSearch
            optionFilterProp="label"
            placeholder="All apps"
            style={{ width: 240 }}
            value={appId}
            loading={apps.isLoading}
            options={(apps.data ?? []).map((a) => ({ value: a.id, label: appLabel(a, a.id) }))}
            onChange={(v) => setFilter("appId", v)}
          />
        </Space>
      </div>
      <Typography.Paragraph type="secondary">
        A report keeps a copy of the card exactly as the user saw it, but never who reported it. Reports are deleted after 90 days. <b>Actioned</b>: you did something about it.{" "}
        <b>Dismissed</b>: no action needed. If an app keeps sending harmful cards, kill its activities.
      </Typography.Paragraph>
      <ErrorAlert error={reports.error} title="Could not load the reports" />
      {reports.isLoading && <Spin style={{ display: "block", margin: "24px auto" }} />}
      {!reports.isLoading && rows.length === 0 && !reports.error && (
        <Empty description={status === "OPEN" ? "No open reports. Nothing needs you." : "No reports match these filters."} style={{ margin: "32px 0" }} />
      )}
      <Space direction="vertical" size={12} style={{ width: "100%" }}>
        {rows.map((r) => (
          <ReportItem key={r.id} report={r} appName={r.appSlug ?? nameOf(r.appId)} onResolve={(next, note) => resolve(r, next, note)} />
        ))}
      </Space>
      {reports.hasNextPage && (
        <div style={{ marginTop: 12, textAlign: "center" }}>
          <Button onClick={() => reports.fetchNextPage()} loading={reports.isFetchingNextPage}>
            Load more
          </Button>
        </div>
      )}
    </section>
  );
}

function ReportItem({ report: r, appName, onResolve }: { report: ActivityReport; appName: string; onResolve: (next: "DISMISSED" | "ACTIONED", note: string) => Promise<void> }) {
  const [showJson, setShowJson] = useState(false);
  return (
    <Card size="small" data-testid="activity-report">
      <Row gutter={[20, 12]}>
        <Col xs={24} md={10}>
          <CardPreview card={r.card} />
        </Col>
        <Col xs={24} md={14} style={{ minWidth: 0 }}>
          <Space size={[6, 6]} wrap style={{ marginBottom: 8 }}>
            <Tag color="orange">{r.reason}</Tag>
            <StatusTag value={r.status} />
            <Link to={`/apps/${r.appId}?tab=activities`}>{appName}</Link>
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              reported <Time value={r.createdAt} />
            </Typography.Text>
          </Space>
          <Field label="Card id">
            <Typography.Text code copyable style={{ wordBreak: "break-all" }}>
              {r.cardId}
            </Typography.Text>
          </Field>
          <Field label="User's note">{r.note ? <span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{r.note}</span> : <Typography.Text type="secondary">(none)</Typography.Text>}</Field>
          {r.resolvedAt && (
            <Field label="Resolved">
              <Time value={r.resolvedAt} />
              {r.resolutionNote ? <span style={{ overflowWrap: "anywhere" }}> &middot; {r.resolutionNote}</span> : null}
            </Field>
          )}
          <RoleGate ability="write">
            <Space wrap style={{ marginTop: 10 }}>
              {r.status !== "ACTIONED" && (
                <ConfirmButton
                  label="Mark actioned"
                  type="primary"
                  title="Mark this report as actioned?"
                  description="Use this when you acted on it, for example killed the app's activities or asked the partner to fix the card."
                  reason={NOTE}
                  onConfirm={(note) => onResolve("ACTIONED", note)}
                />
              )}
              {r.status !== "DISMISSED" && (
                <ConfirmButton label="Dismiss" title="Dismiss this report?" description="Marks it as needing no action." reason={NOTE} onConfirm={(note) => onResolve("DISMISSED", note)} />
              )}
              <KillActivitiesButton appId={r.appId} appName={appName} label="Kill this app's activities" size="small" />
            </Space>
          </RoleGate>
          <div style={{ marginTop: 8 }}>
            <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setShowJson((v) => !v)} aria-expanded={showJson}>
              {showJson ? "Hide the card's JSON" : "Show the card's JSON"}
            </Button>
            {showJson && <Json value={r.card} maxHeight={260} />}
          </div>
        </Col>
      </Row>
    </Card>
  );
}

function Field({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div style={{ display: "flex", gap: 8, marginBottom: 4, minWidth: 0 }}>
      <Typography.Text type="secondary" style={{ flex: "none", width: 96 }}>
        {label}
      </Typography.Text>
      <div style={{ minWidth: 0, flex: 1 }}>{children}</div>
    </div>
  );
}

/** The reported card drawn like a phone card, text only (remote images are not loaded from a report). */
function CardPreview({ card }: { card: unknown }) {
  const c = cardPreview(card);
  return (
    <div
      style={{ border: "1px solid rgba(128,128,128,0.25)", borderRadius: 14, padding: 12, background: "rgba(128,128,128,0.04)", overflowWrap: "anywhere" }}
      aria-label="The reported card"
    >
      <div style={{ display: "flex", justifyContent: "space-between", gap: 8, marginBottom: 4 }}>
        <Typography.Text strong style={{ fontSize: 15 }}>
          {c.title || <Typography.Text type="secondary">(no title)</Typography.Text>}
        </Typography.Text>
        <Tag style={{ marginInlineEnd: 0, height: "fit-content" }}>{c.type}</Tag>
      </div>
      {c.body && (
        <Typography.Paragraph type="secondary" style={{ whiteSpace: "pre-wrap", marginBottom: 8 }}>
          {c.body}
        </Typography.Paragraph>
      )}
      {c.image && (
        <Typography.Paragraph type="secondary" style={{ fontSize: 12, marginBottom: 8 }}>
          Image (not loaded here): <code>{c.image}</code>
        </Typography.Paragraph>
      )}
      {c.options.length > 0 && (
        <div style={{ display: "flex", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
          {c.type === "dropdown" && (
            <Typography.Text type="secondary" style={{ width: "100%", fontSize: 12 }}>
              {c.placeholder || "Choose one"}:
            </Typography.Text>
          )}
          {c.options.map((o, i) => (
            <Tag key={`${i}-${o}`} style={{ whiteSpace: "normal", marginInlineEnd: 0 }}>
              {c.type === "multi_choice" ? "☐ " : ""}
              {o}
            </Tag>
          ))}
        </div>
      )}
      {c.steps.length > 0 && (
        <Steps
          size="small"
          direction="vertical"
          current={Math.max(0, c.steps.findIndex((s) => s.current))}
          items={c.steps.map((s) => ({ title: s.label }))}
          style={{ marginBottom: 8 }}
        />
      )}
      {c.stars !== null && <Rate disabled count={c.stars} value={0} style={{ display: "block", marginBottom: 8 }} />}
      {c.type === "text" && (
        <Typography.Text type="secondary" style={{ display: "block", marginBottom: 8 }}>
          Text box: {c.placeholder || "(no placeholder)"}
        </Typography.Text>
      )}
      {c.button && (
        <Button size="small" disabled style={{ marginBottom: 8 }}>
          {c.button}
        </Button>
      )}
      {c.answer && (
        <div style={{ marginBottom: 4 }}>
          <Typography.Text strong>Answer: </Typography.Text>
          {c.answer}
        </div>
      )}
      {c.expiresAt && (
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          Expires <Time value={c.expiresAt} />
        </Typography.Text>
      )}
    </div>
  );
}
