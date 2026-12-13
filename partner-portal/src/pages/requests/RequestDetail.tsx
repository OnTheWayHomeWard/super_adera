import { App, Alert, Breadcrumb, Button, Card, Col, Descriptions, Empty, Form, Input, Popconfirm, Row, Space } from "antd";
import { Link, useLocation, useParams } from "react-router";
import { useMe } from "../../auth/MeContext";
import { AppName, Loadable, PageHeader, StatusTag } from "../../components/common";
import { label, s } from "../../i18n";
import { can, isSuspended } from "../../lib/abilities";
import { describeError } from "../../lib/errors";
import { formatTime } from "../../lib/format";
import { useApiMutation, useApiQuery } from "../../lib/hooks";
import type { ChangeRequest } from "../../lib/types";

/** A payload value in words: lists joined, objects as "en: ...", null as "Not set" / "Unlimited". */
export function payloadValue(key: string, value: unknown): string {
  if (value === null || value === undefined || value === "") return /^max|Minor$/.test(key) ? s.common.unlimited : s.common.notSet;
  if (Array.isArray(value)) return value.length ? value.join(", ") : s.common.none;
  if (typeof value === "boolean") return value ? s.common.yes : s.common.no;
  if (typeof value === "object") return Object.entries(value as Record<string, unknown>).map(([k, v]) => `${k}: ${String(v)}`).join(" | ");
  return String(value);
}

export function RequestDetailPage() {
  const { id = "" } = useParams();
  const { me } = useMe();
  const { message } = App.useApp();
  const flash = (useLocation().state as { flash?: string } | null)?.flash;
  const [form] = Form.useForm<{ text: string }>();
  const q = useApiQuery<ChangeRequest>(["requests", "one", id], `requests/${id}`);
  const cancel = useApiMutation<ChangeRequest>(() => ({ path: `requests/${id}/cancel`, method: "POST" }), [["requests"]]);
  const send = useApiMutation<unknown, string>((text) => ({ path: `requests/${id}/messages`, method: "POST", body: { text } }), [["requests", "one", id]]);
  const r = s.requests;

  return (
    <>
      <Breadcrumb style={{ marginBottom: 8 }} items={[{ title: <Link to="/requests">{r.title}</Link> }, { title: r.detailTitle }]} />
      <Loadable q={q}>
        {(req) => {
          const mayWrite = can(me, req.appId, "requests.write") && !isSuspended(me);
          return (
            <>
              <PageHeader
                title={label(r.types, req.type)}
                sub={
                  <Space wrap>
                    <StatusTag status={req.status} />
                    <AppName appId={req.appId} />
                  </Space>
                }
                extra={
                  mayWrite && req.status === "PENDING" ? (
                    <Popconfirm
                      title={r.cancelConfirm}
                      okText={r.cancelRequest}
                      cancelText={s.common.back}
                      onConfirm={() =>
                        cancel.mutateAsync().then(
                          () => message.success(r.cancelled),
                          (e) => message.error(describeError(e)),
                        )
                      }
                    >
                      <Button danger loading={cancel.isPending}>
                        {r.cancelRequest}
                      </Button>
                    </Popconfirm>
                  ) : null
                }
              />
              {flash ? <Alert type="success" showIcon closable style={{ marginBottom: 16 }} message={flash} /> : null}
              {req.status === "DECLINED" && req.decisionReason ? <Alert type="error" showIcon style={{ marginBottom: 16 }} message={r.decisionReason} description={req.decisionReason} /> : null}
              <Row gutter={[16, 16]}>
                <Col xs={24} lg={12}>
                  <Card title={r.change}>
                    <Descriptions column={1} size="small" bordered>
                      {Object.entries(req.payload ?? {}).map(([k, v]) => (
                        <Descriptions.Item key={k} label={k}>
                          <span className="wrap-anywhere">{payloadValue(k, v)}</span>
                        </Descriptions.Item>
                      ))}
                    </Descriptions>
                    {req.message ? (
                      <p style={{ marginTop: 12 }}>
                        <strong>{r.message}:</strong> {req.message}
                      </p>
                    ) : null}
                  </Card>
                </Col>
                <Col xs={24} lg={12}>
                  <Card title={r.decision}>
                    <Descriptions column={1} size="small">
                      <Descriptions.Item label={s.common.status}>
                        <StatusTag status={req.status} />
                      </Descriptions.Item>
                      <Descriptions.Item label={r.created}>{formatTime(req.createdAt)}</Descriptions.Item>
                      <Descriptions.Item label={r.createdBy}>{req.createdBy?.name ?? "-"}</Descriptions.Item>
                      <Descriptions.Item label={r.decidedAt}>{formatTime(req.decidedAt)}</Descriptions.Item>
                      <Descriptions.Item label={r.decisionReason}>{req.decisionReason || "-"}</Descriptions.Item>
                    </Descriptions>
                  </Card>
                </Col>
                <Col span={24}>
                  <Card title={r.thread}>
                    {(req.messages ?? []).length === 0 ? (
                      <Empty description={r.noMessages} image={Empty.PRESENTED_IMAGE_SIMPLE} />
                    ) : (
                      (req.messages ?? []).map((m, i) => (
                        <div key={i} className={`thread-item ${m.from === "STAFF" ? "staff" : "partner"}`}>
                          <div className="muted" style={{ fontSize: 12 }}>
                            {m.from === "STAFF" ? r.fromStaff : (m.name ?? r.fromPartner)} · {formatTime(m.at)}
                          </div>
                          <div style={{ whiteSpace: "pre-wrap" }}>{m.text}</div>
                        </div>
                      ))
                    )}
                    {mayWrite ? (
                      <Form
                        form={form}
                        layout="vertical"
                        style={{ marginTop: 12 }}
                        onFinish={(v) =>
                          send.mutateAsync(v.text.trim()).then(
                            () => form.resetFields(),
                            (e) => message.error(describeError(e)),
                          )
                        }
                      >
                        <Form.Item name="text" label={r.writeMessage} rules={[{ required: true, whitespace: true, message: s.requests.validation.required }]}>
                          <Input.TextArea rows={3} maxLength={2000} />
                        </Form.Item>
                        <Button htmlType="submit" loading={send.isPending}>
                          {s.common.send}
                        </Button>
                      </Form>
                    ) : null}
                  </Card>
                </Col>
              </Row>
            </>
          );
        }}
      </Loadable>
    </>
  );
}
