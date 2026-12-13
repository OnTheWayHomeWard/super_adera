import { LogoutOutlined, SafetyOutlined } from "@ant-design/icons";
import { useQuery } from "@tanstack/react-query";
import { Alert, App, Button, Card, Form, Modal, Popconfirm, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { useMe } from "../auth/MeContext";
import { AppName, ErrorBox, LoadMore, PageHeader } from "../components/common";
import { s } from "../i18n";
import { isOwner } from "../lib/abilities";
import { api } from "../lib/client";
import { describeError } from "../lib/errors";
import { formatTime } from "../lib/format";
import { useApiQuery, usePagedQuery } from "../lib/hooks";
import { kratos, kratosErrorText } from "../lib/kratos";
import { getToken } from "../lib/session";
import { isCurrent, sessionDevice, shortAgent } from "../lib/sessions";
import type { AuditEntry, Session } from "../lib/types";
import { listOf } from "./money/PayoutAccountsTab";
import { CodeInput, EnrolmentBox, enrolmentFor } from "./Login";

export function SecurityPage() {
  const { me } = useMe();
  return (
    <>
      <PageHeader title={s.security.title} />
      <Space direction="vertical" size="large" style={{ width: "100%" }}>
        <Sessions />
        <Authenticator />
        {isOwner(me) ? <ActivityLog /> : null}
      </Space>
    </>
  );
}

function Sessions() {
  const { message } = App.useApp();
  const q = useApiQuery<unknown>(["me", "sessions"], "me/sessions");
  const current = useQuery({ queryKey: ["kratos", "whoami"], queryFn: () => kratos.whoami(getToken() ?? ""), staleTime: 60_000 });
  const [busy, setBusy] = useState<string | null>(null);
  const sessions = listOf<Session>(q.data);
  const currentId = current.data?.sessionId;
  const others = sessions.filter((sn) => !isCurrent(sn, currentId));
  const sec = s.security;

  const signOut = async (ids: string[]) => {
    setBusy(ids.length > 1 ? "all" : ids[0]);
    try {
      for (const id of ids) await api(`me/sessions/${encodeURIComponent(id)}`, { method: "DELETE" });
      message.success(sec.signedOutOthers);
    } catch (e) {
      message.error(describeError(e));
    } finally {
      setBusy(null);
      void q.refetch();
    }
  };

  return (
    <Card
      title={sec.sessions}
      extra={
        others.length ? (
          <Popconfirm title={sec.signOutOthers + "?"} okText={s.common.confirm} cancelText={s.common.cancel} onConfirm={() => signOut(others.map((o) => o.id))}>
            <Button icon={<LogoutOutlined />} loading={busy === "all"}>
              {sec.signOutOthers}
            </Button>
          </Popconfirm>
        ) : null
      }
    >
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} compact />
      ) : (
        <Table<Session>
          rowKey="id"
          loading={q.isPending}
          dataSource={sessions}
          pagination={false}
          scroll={{ x: true }}
          columns={[
            {
              title: sec.device,
              render: (_, sn) => (
                <Space>
                  <span title={sessionDevice(sn).userAgent}>{shortAgent(sessionDevice(sn).userAgent)}</span>
                  {isCurrent(sn, currentId) ? <Tag color="green">{sec.thisDevice}</Tag> : null}
                </Space>
              ),
            },
            { title: sec.ip, render: (_, sn) => sessionDevice(sn).ip, responsive: ["md"] },
            { title: sec.signedInAt, render: (_, sn) => formatTime(sn.authenticatedAt ?? sn.createdAt) },
            { title: sec.expiresAt, dataIndex: "expiresAt", render: formatTime, responsive: ["lg"] },
            {
              title: "",
              render: (_, sn) =>
                isCurrent(sn, currentId) ? null : (
                  <Button size="small" loading={busy === sn.id} onClick={() => signOut([sn.id])}>
                    {sec.signOutSession}
                  </Button>
                ),
            },
          ]}
        />
      )}
    </Card>
  );
}

type Stage = { kind: "idle" } | { kind: "enrol"; flowId: string; secret: string; uri: string; qr: string } | { kind: "done" };

function Authenticator() {
  const { me } = useMe();
  const [stage, setStage] = useState<Stage>({ kind: "idle" });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const sec = s.security;
  const token = getToken() ?? "";

  const start = () =>
    Modal.confirm({
      title: sec.resetAuthenticator,
      content: sec.resetConfirm,
      okText: s.common.confirm,
      cancelText: s.common.cancel,
      onOk: async () => {
        setError(null);
        setBusy(true);
        try {
          await kratos.unlinkAuthenticator(token);
          const e = await enrolmentFor(await kratos.startEnrolment(token), me.member.email);
          setStage({ kind: "enrol", ...e });
        } catch (e) {
          setError(kratosErrorText(e));
        } finally {
          setBusy(false);
        }
      },
    });

  const confirm = async (v: { code: string }) => {
    if (stage.kind !== "enrol") return;
    setBusy(true);
    setError(null);
    try {
      await kratos.confirmEnrolment(token, stage.flowId, v.code.trim());
      setStage({ kind: "done" });
    } catch (e) {
      setError(kratosErrorText(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card title={sec.authenticator}>
      <Typography.Paragraph>{sec.authenticatorIntro}</Typography.Paragraph>
      {error ? <Alert type="error" showIcon style={{ marginBottom: 12 }} message={error} /> : null}
      {stage.kind === "idle" && (
        <Button icon={<SafetyOutlined />} loading={busy} onClick={start}>
          {sec.resetAuthenticator}
        </Button>
      )}
      {stage.kind === "enrol" && (
        <Form layout="vertical" onFinish={confirm} requiredMark={false} style={{ maxWidth: 420 }}>
          <EnrolmentBox enrolment={stage} intro={sec.resetScan} />
          <CodeInput label={s.login.authenticatorCodeLabel} />
          <Button type="primary" htmlType="submit" loading={busy}>
            {s.common.confirm}
          </Button>
        </Form>
      )}
      {stage.kind === "done" && <Alert type="success" showIcon message={sec.resetDone} />}
    </Card>
  );
}

function ActivityLog() {
  const q = usePagedQuery<AuditEntry>(["audit"], "audit");
  const sec = s.security;
  return (
    <Card title={sec.activity}>
      <Typography.Paragraph type="secondary">{sec.activityIntro}</Typography.Paragraph>
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} compact />
      ) : (
        <>
          <Table<AuditEntry>
            rowKey="id"
            loading={q.isPending}
            dataSource={q.items}
            pagination={false}
            scroll={{ x: true }}
            columns={[
              { title: sec.when, render: (_, e) => formatTime(e.at ?? e.createdAt) },
              { title: sec.who, render: (_, e) => e.memberName ?? e.actor?.name ?? e.actorName ?? e.actor?.email ?? "-" },
              { title: sec.action, dataIndex: "action", render: (v: string) => <code>{v}</code> },
              {
                title: sec.target,
                render: (_, e) => (e.appId ? <AppName appId={e.appId} /> : e.targetType ? `${e.targetType}${e.targetId ? ` ${e.targetId.slice(0, 8)}` : ""}` : "-"),
                responsive: ["md"],
              },
            ]}
          />
          <LoadMore hasMore={Boolean(q.hasNextPage)} loading={q.isFetchingNextPage} onClick={() => q.fetchNextPage()} />
        </>
      )}
    </Card>
  );
}
