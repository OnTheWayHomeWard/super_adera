import { Alert, Button, Card, Col, Descriptions, Empty, Input, Row, Space, Spin, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { Link, useParams } from "react-router";
import { ConfirmButton, ErrorAlert, FieldRow, Json, PageHeading, RoleGate, StatusTag, Time } from "../../components/common";
import { api } from "../../lib/client";
import { useApiQuery, useRefreshKeys } from "../../lib/hooks";
import { useAppLookup, usePartnerLookup } from "../../lib/lookups";
import { describeRequest, requestTypeLabel, type RequestChange } from "../../lib/partners";
import type { ActivitySettings, AppDetail, CapabilityInfo, PartnerRequest } from "../../lib/types";

const DECLINE = { label: "Reason (the partner reads this)", minLength: 3, required: true, maxLength: 500 };
const APPROVE = { label: "Note (optional, the partner reads this)", minLength: 3, required: false, maxLength: 500 };

export function PartnerRequestShowPage() {
  const { id = "" } = useParams();
  const refresh = useRefreshKeys();
  const q = useApiQuery<PartnerRequest>(["partner-request", id], `partner-requests/${id}`);
  const r = q.data;
  const appId = r?.appId ?? "";
  const detail = useApiQuery<AppDetail>(["app", appId], `apps/${appId}`, undefined, { enabled: !!appId });
  const activity = useApiQuery<ActivitySettings>(["activity-settings", appId], `apps/${appId}/activity-settings`, undefined, { enabled: !!appId && r?.type === "ACTIVITY_SETTINGS" });
  const catalog = useApiQuery<CapabilityInfo[]>(["capabilities"], "capabilities", undefined, { enabled: r?.type === "CAPABILITY_GRANT" || r?.type === "CAPABILITY_REVOKE" });
  const apps = useAppLookup();
  const partners = usePartnerLookup();

  if (q.isLoading) return <Spin />;
  if (q.error || !r) {
    return (
      <div>
        <ErrorAlert error={q.error} title="Could not load the request" />
        <Link to="/partner-requests">Back to the requests</Link>
      </div>
    );
  }
  const reload = () => refresh(["partner-request", id], ["partner-requests"], ["partner", r.partnerId], ["partners"], ["app", appId], ["activity-settings", appId]);
  const capabilityLabel = Object.fromEntries((catalog.data ?? []).map((c) => [c.key, c.label]));
  const described = describeRequest(r, { detail: detail.data, activity: activity.data, capabilityLabel });
  const pending = r.status === "PENDING";

  const decide = async (action: "approve" | "decline", text: string) => {
    await api(`partner-requests/${r.id}/${action}`, { method: "POST", body: action === "approve" ? { note: text || null } : { reason: text } });
    await reload();
  };

  return (
    <div style={{ maxWidth: 1100 }}>
      <PageHeading
        title={
          <Space wrap>
            <span>{described.title}</span>
            <StatusTag value={r.status} />
          </Space>
        }
        subtitle={
          <span>
            <Link to={`/partners/${r.partnerId}?tab=requests`}>{partners.nameOf(r.partnerId, r.partnerName)}</Link> · app <Link to={`/apps/${r.appId}`}>{apps.nameOf(r.appId)}</Link> · asked by{" "}
            {r.createdBy?.name ?? "?"} <Time value={r.createdAt} />
          </span>
        }
        extra={<Link to="/partner-requests">All requests</Link>}
      />
      <Row gutter={[12, 12]}>
        <Col xs={24} lg={14}>
          <Card size="small" title={requestTypeLabel(r.type)} style={{ marginBottom: 12 }}>
            {r.message && (
              <FieldRow label="Partner's message">
                <span style={{ whiteSpace: "pre-wrap" }}>{r.message}</span>
              </FieldRow>
            )}
            {described.purpose && (
              <div style={{ margin: "8px 0" }}>
                <Typography.Text strong>Purpose users will read</Typography.Text>
                {(["en", "am", "om"] as const).map((l) => (
                  <FieldRow key={l} label={l === "en" ? "English" : l === "am" ? "Amharic" : "Afaan Oromo"}>
                    {described.purpose?.[l] ? <span style={{ whiteSpace: "pre-wrap" }}>{described.purpose[l]}</span> : <Typography.Text type="secondary">(none)</Typography.Text>}
                  </FieldRow>
                ))}
              </div>
            )}
            <ErrorAlert error={detail.error} title="Could not read the app's current settings (the Current column shows ?)" />
            <Changes rows={described.changes} decided={!pending} />
            <ShowJson value={r.payload} />
          </Card>
          <Card size="small" title="Decision">
            {pending ? (
              <RoleGate ability="write" fallback={<Typography.Text type="secondary">Waiting for an admin to approve or decline.</Typography.Text>}>
                <Typography.Paragraph type="secondary">Approving applies the change to the app now, exactly as shown above. If it cannot be applied, the request stays pending and you see why.</Typography.Paragraph>
                <Space wrap>
                  <ConfirmButton
                    label="Approve and apply"
                    size="middle"
                    type="primary"
                    title="Approve this request?"
                    okText="Approve and apply"
                    description={`${described.title}. The change is applied to ${apps.nameOf(r.appId)} at once and written to the audit log.`}
                    reason={APPROVE}
                    onConfirm={(note) => decide("approve", note)}
                  />
                  <ConfirmButton label="Decline" size="middle" danger title="Decline this request?" okText="Decline" description="Nothing changes on the app. The partner sees your reason." reason={DECLINE} onConfirm={(reason) => decide("decline", reason)} />
                </Space>
              </RoleGate>
            ) : (
              <Descriptions size="small" column={1}>
                <Descriptions.Item label="Status">
                  <StatusTag value={r.status} />
                </Descriptions.Item>
                <Descriptions.Item label="When">
                  <Time value={r.decidedAt} />
                </Descriptions.Item>
                <Descriptions.Item label="By">{r.status === "CANCELLED" ? "the partner" : r.decidedBy ?? "-"}</Descriptions.Item>
                <Descriptions.Item label={r.status === "DECLINED" ? "Reason" : "Note"}>{r.decisionReason || "-"}</Descriptions.Item>
              </Descriptions>
            )}
          </Card>
        </Col>
        <Col xs={24} lg={10}>
          <Thread request={r} onSent={() => refresh(["partner-request", id])} />
        </Col>
      </Row>
    </div>
  );
}

function Changes({ rows, decided }: { rows: RequestChange[]; decided: boolean }) {
  if (!rows.length) return <Empty description="The request has no values." />;
  return (
    <>
      {decided && <Alert type="info" showIcon style={{ margin: "8px 0" }} message="This request is decided. The Current column shows the app as it is now, which may already include this change." />}
      <Table<RequestChange>
        size="small"
        rowKey="label"
        pagination={false}
        dataSource={rows}
        style={{ marginTop: 8 }}
        columns={[
          { title: "Setting", dataIndex: "label", width: 180 },
          { title: "Current", render: (_, c) => <span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{c.before}</span> },
          {
            title: "Requested",
            render: (_, c) => (
              <span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
                {c.changed ? <Typography.Text strong>{c.after}</Typography.Text> : c.after}
                {c.changed ? null : (
                  <Tag style={{ marginInlineStart: 6 }} color="default">
                    same
                  </Tag>
                )}
              </span>
            ),
          },
        ]}
      />
    </>
  );
}

function ShowJson({ value }: { value: unknown }) {
  const [open, setOpen] = useState(false);
  return (
    <div style={{ marginTop: 8 }}>
      <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setOpen((v) => !v)} aria-expanded={open}>
        {open ? "Hide the request's JSON" : "Show the request's JSON"}
      </Button>
      {open && <Json value={value} maxHeight={260} />}
    </div>
  );
}

function Thread({ request: r, onSent }: { request: PartnerRequest; onSent: () => Promise<unknown> }) {
  const [text, setText] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const send = async () => {
    setBusy(true);
    setError(null);
    try {
      await api(`partner-requests/${r.id}/messages`, { method: "POST", body: { text: text.trim() } });
      setText("");
      await onSent();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };
  const messages = r.messages ?? [];
  return (
    <Card size="small" title={`Messages (${messages.length})`}>
      {messages.length === 0 && <Typography.Paragraph type="secondary">No messages yet. Ask the partner a question here before you decide.</Typography.Paragraph>}
      <Space direction="vertical" size={8} style={{ width: "100%" }} aria-label="Messages">
        {messages.map((m, i) => (
          <div
            key={`${m.at}-${i}`}
            data-testid="request-message"
            style={{
              padding: 8,
              borderRadius: 8,
              background: m.from === "STAFF" ? "rgba(22,119,255,0.08)" : "rgba(128,128,128,0.08)",
              marginInlineStart: m.from === "STAFF" ? 24 : 0,
              marginInlineEnd: m.from === "STAFF" ? 0 : 24,
            }}
          >
            <div style={{ fontSize: 12 }}>
              <Tag color={m.from === "STAFF" ? "blue" : "default"}>{m.from === "STAFF" ? "Adera" : "Partner"}</Tag>
              {m.name ?? ""} · <Time value={m.at} />
            </div>
            <div style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere", marginTop: 4 }}>{m.text}</div>
          </div>
        ))}
      </Space>
      <RoleGate ability="write">
        <div style={{ marginTop: 12 }}>
          <ErrorAlert error={error} title="Could not send" />
          <Input.TextArea aria-label="Reply" rows={3} value={text} maxLength={2000} showCount onChange={(e) => setText(e.target.value)} placeholder="Write to the partner" />
          <Button type="primary" style={{ marginTop: 8 }} disabled={!text.trim()} loading={busy} onClick={send}>
            Send reply
          </Button>
        </div>
      </RoleGate>
    </Card>
  );
}
