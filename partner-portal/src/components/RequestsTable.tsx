import { PlusOutlined } from "@ant-design/icons";
import { Button, Select, Space, Table } from "antd";
import { useState } from "react";
import { Link, useNavigate } from "react-router";
import { useMe } from "../auth/MeContext";
import { label, s } from "../i18n";
import { appsWith, can, isSuspended } from "../lib/abilities";
import { formatTime } from "../lib/format";
import { usePagedQuery } from "../lib/hooks";
import { newRequestLink, payloadSummary, REQUEST_TYPES } from "../lib/requests";
import type { ChangeRequest } from "../lib/types";
import { AppName, ErrorBox, LoadMore, StatusTag, useAppName } from "./common";

const STATUSES = ["PENDING", "APPROVED", "DECLINED", "CANCELLED"];

/** The change requests list with filters. With appId: only that app (the app's Requests tab). */
export function RequestsTable({ appId }: { appId?: string }) {
  const { me } = useMe();
  const navigate = useNavigate();
  const appName = useAppName();
  const [status, setStatus] = useState<string | undefined>();
  const [type, setType] = useState<string | undefined>();
  const [app, setApp] = useState<string | undefined>(appId);
  const q = usePagedQuery<ChangeRequest>(["requests", "list"], "requests", { appId: appId ?? app, status, type });
  const canCreate = (appId ? can(me, appId, "requests.write") : appsWith(me, "requests.write").length > 0) && !isSuspended(me);
  return (
    <>
      <Space wrap style={{ marginBottom: 12, width: "100%", justifyContent: "space-between" }}>
        <Space wrap>
          {!appId && (
            <Select
              allowClear
              placeholder={s.common.allApps}
              style={{ minWidth: 200 }}
              value={app}
              onChange={setApp}
              options={me.apps.map((a) => ({ value: a.appId, label: appName(a.appId) }))}
              aria-label={s.common.app}
            />
          )}
          <Select allowClear placeholder={s.common.status} style={{ minWidth: 150 }} value={status} onChange={setStatus} options={STATUSES.map((v) => ({ value: v, label: label(s.status, v) }))} aria-label={s.common.status} />
          <Select allowClear placeholder={s.requests.type} style={{ minWidth: 200 }} value={type} onChange={setType} options={REQUEST_TYPES.map((v) => ({ value: v, label: label(s.requests.types, v) }))} aria-label={s.requests.type} />
        </Space>
        {canCreate && (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate(appId ? newRequestLink(appId) : "/requests/new")}>
            {s.requests.newRequest}
          </Button>
        )}
      </Space>
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} />
      ) : (
        <>
          <Table<ChangeRequest>
            rowKey="id"
            loading={q.isPending}
            dataSource={type ? q.items.filter((r) => r.type === type) : q.items}
            pagination={false}
            scroll={{ x: true }}
            onRow={(r) => ({ onClick: () => navigate(`/requests/${r.id}`), style: { cursor: "pointer" } })}
            columns={[
              { title: s.requests.created, dataIndex: "createdAt", render: formatTime },
              ...(appId ? [] : [{ title: s.common.app, dataIndex: "appId", render: (v: string) => <AppName appId={v} /> }]),
              { title: s.requests.type, dataIndex: "type", render: (v: string, r: ChangeRequest) => <Link to={`/requests/${r.id}`}>{label(s.requests.types, v)}</Link> },
              { title: s.requests.change, render: (_: unknown, r: ChangeRequest) => <span className="muted">{payloadSummary(r.type, r.payload)}</span>, responsive: ["md"] },
              { title: s.requests.createdBy, render: (_: unknown, r: ChangeRequest) => r.createdBy?.name ?? "-", responsive: ["lg"] },
              { title: s.common.status, dataIndex: "status", render: (v: string) => <StatusTag status={v} /> },
            ]}
          />
          <LoadMore hasMore={Boolean(q.hasNextPage)} loading={q.isFetchingNextPage} onClick={() => q.fetchNextPage()} />
        </>
      )}
    </>
  );
}
