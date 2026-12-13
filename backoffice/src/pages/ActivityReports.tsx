import { useInfiniteQuery } from "@tanstack/react-query";
import { Button, Card, Col, Rate, Row, Select, Space, Steps, Table, Tag, Typography } from "antd";
import { Link, useSearchParams } from "react-router";
import { KillActivitiesButton } from "../components/ActivityKill";
import { ConfirmButton, ErrorAlert, Json, LongText, PageHeading, RoleGate, StatusTag, Time } from "../components/common";
import { cardPreview, reportPage } from "../lib/activities";
import { api, apiRequest } from "../lib/client";
import { appLabel, shortId } from "../lib/format";
import { useApiQuery } from "../lib/hooks";
import { ACTIVITY_REPORT_STATUSES, type ActivityReport, type AppView } from "../lib/types";

const NOTE = { label: "Note (optional, staff only)", minLength: 3, required: false, maxLength: 500 };

/** User reports of single activity cards, with a copy of the card as the phone showed it. Kept 90 days. */
export function ActivityReportsPage() {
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
    <div>
      <PageHeading title="Activity reports" subtitle="Cards that users reported from their Activity tab" />
      <Typography.Paragraph type="secondary">
        Each report keeps a copy of the card as the user saw it (open a row to see it). Reports are deleted after 90 days. If an app sends harmful cards, kill its activities: phones drop its
        cards at their next refresh. ACTIONED = you did something about it. DISMISSED = no action needed.
      </Typography.Paragraph>
      <Space style={{ marginBottom: 12 }} wrap>
        <Select
          aria-label="Status"
          style={{ width: 160 }}
          value={status}
          options={[...ACTIVITY_REPORT_STATUSES.map((s) => ({ value: s })), { value: "ANY", label: "Any status" }]}
          onChange={(v) => setFilter("status", v)}
        />
        <Select
          aria-label="App"
          allowClear
          showSearch
          optionFilterProp="label"
          placeholder="Any app"
          style={{ width: 280 }}
          value={appId}
          loading={apps.isLoading}
          options={(apps.data ?? []).map((a) => ({ value: a.id, label: appLabel(a, a.id) }))}
          onChange={(v) => setFilter("appId", v)}
        />
      </Space>
      <ErrorAlert error={reports.error} title="Could not load the reports" />
      <Table<ActivityReport>
        rowKey="id"
        size="small"
        loading={reports.isLoading}
        pagination={false}
        scroll={{ x: "max-content" }}
        dataSource={rows}
        locale={{ emptyText: status === "OPEN" ? "No open reports." : "No reports match." }}
        expandable={{ expandedRowRender: (r) => <ReportedCard report={r} />, rowExpandable: () => true }}
        columns={[
          { title: "Reported", className: "nowrap", render: (_, r) => <Time value={r.createdAt} /> },
          { title: "App", render: (_, r) => <Link to={`/apps/${r.appId}?tab=activities`}>{r.appSlug ?? nameOf(r.appId)}</Link> },
          { title: "Card", render: (_, r) => <code>{r.cardId}</code> },
          { title: "Reason", dataIndex: "reason", render: (v) => <Tag>{v}</Tag> },
          { title: "User's note", dataIndex: "note", render: (v) => <LongText value={v} empty="(none)" /> },
          { title: "By user", render: (_, r) => <Link to={`/users/${r.userId}`}>{shortId(r.userId)}</Link> },
          { title: "Status", render: (_, r) => <StatusTag value={r.status} /> },
          { title: "Resolved", render: (_, r) => (r.resolvedAt ? <Time value={r.resolvedAt} /> : "-") },
          { title: "Staff note", dataIndex: "resolutionNote", render: (v) => <LongText value={v} empty="-" /> },
          {
            title: "",
            fixed: "right" as const,
            render: (_, r) => (
              <RoleGate ability="write">
                <Space>
                  {r.status !== "ACTIONED" && (
                    <ConfirmButton
                      label="Mark actioned"
                      type="primary"
                      title="Mark this report as actioned?"
                      description="Use this when you acted on it, for example killed the app's activities or asked the partner to fix the card."
                      reason={NOTE}
                      onConfirm={(note) => resolve(r, "ACTIONED", note)}
                    />
                  )}
                  {r.status !== "DISMISSED" && (
                    <ConfirmButton
                      label="Dismiss"
                      title="Dismiss this report?"
                      description="Marks it as needing no action."
                      reason={NOTE}
                      onConfirm={(note) => resolve(r, "DISMISSED", note)}
                    />
                  )}
                  <KillActivitiesButton appId={r.appId} appName={r.appSlug ?? nameOf(r.appId)} label="Kill this app's activities" size="small" />
                </Space>
              </RoleGate>
            ),
          },
        ]}
      />
      {reports.hasNextPage && (
        <div style={{ marginTop: 12 }}>
          <Button onClick={() => reports.fetchNextPage()} loading={reports.isFetchingNextPage}>
            Load more
          </Button>
        </div>
      )}
    </div>
  );
}

/** The reported card drawn simply (text only: no remote images are loaded), next to its raw JSON. */
function ReportedCard({ report }: { report: ActivityReport }) {
  const c = cardPreview(report.card);
  return (
    <Row gutter={16}>
      <Col xs={24} md={10}>
        <Card size="small" title={c.title || <Typography.Text type="secondary">(no title)</Typography.Text>} extra={<Tag>{c.type}</Tag>} style={{ maxWidth: 380 }}>
          {c.body && <Typography.Paragraph style={{ whiteSpace: "pre-wrap" }}>{c.body}</Typography.Paragraph>}
          {c.image && (
            <Typography.Paragraph type="secondary">
              Image (not loaded here): <code>{c.image}</code>
            </Typography.Paragraph>
          )}
          {c.options.length > 0 && (
            <Space direction="vertical" size={4} style={{ width: "100%", marginBottom: 8 }}>
              {c.type === "dropdown" && <Typography.Text type="secondary">{c.placeholder || "Choose one"}:</Typography.Text>}
              {c.options.map((o, i) => (
                <Tag key={`${i}-${o}`} style={{ whiteSpace: "normal" }}>
                  {c.type === "multi_choice" ? "[ ] " : ""}
                  {o}
                </Tag>
              ))}
            </Space>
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
          {c.type === "text" && <Typography.Text type="secondary">Text box: {c.placeholder || "(no placeholder)"}</Typography.Text>}
          {c.button && (
            <div style={{ marginTop: 8 }}>
              <Button size="small" disabled>
                {c.button}
              </Button>
            </div>
          )}
          {c.answer && (
            <Typography.Paragraph style={{ marginTop: 8, marginBottom: 0 }}>
              <Typography.Text strong>Answer: </Typography.Text>
              {c.answer}
            </Typography.Paragraph>
          )}
          {c.expiresAt && (
            <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 0 }}>
              Expires <Time value={c.expiresAt} />
            </Typography.Paragraph>
          )}
        </Card>
      </Col>
      <Col xs={24} md={14}>
        <Typography.Text strong>Card JSON as reported</Typography.Text>
        <Json value={report.card} />
      </Col>
    </Row>
  );
}
