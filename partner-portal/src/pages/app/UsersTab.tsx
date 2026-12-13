import { Alert, Card, Col, Row, Space, Statistic, Table, Tag } from "antd";
import { ConsentBar } from "../../components/ConsentBar";
import { ErrorBox, LoadMore, Loadable } from "../../components/common";
import { label, s } from "../../i18n";
import { formatTime } from "../../lib/format";
import { useApiQuery, usePagedQuery } from "../../lib/hooks";
import type { AppUser, UserStats } from "../../lib/types";
import { useCapabilities } from "./CapabilitiesTab";

const CONSENT_COLOR: Record<string, string> = { GRANTED: "green", DENIED: "red", NOT_ASKED: "default" };

export function UsersTab({ appId }: { appId: string }) {
  const u = s.apps.users;
  const stats = useApiQuery<UserStats>(["apps", appId, "users", "stats"], `apps/${appId}/users/stats`);
  const caps = useCapabilities(appId);
  const users = usePagedQuery<AppUser>(["apps", appId, "users", "list"], `apps/${appId}/users`);
  const capLabel = (key: string) => caps.data?.find((c) => c.key === key)?.label ?? key;
  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Alert type="info" showIcon message={u.privacy} />
      <Loadable q={stats}>
        {(st) => (
          <>
            <Row gutter={[16, 16]}>
              {[
                [u.total, st.total],
                [u.active7d, st.active7d],
                [u.active30d, st.active30d],
                [u.new30d, st.newLast30d],
              ].map(([title, value]) => (
                <Col key={String(title)} xs={12} md={6}>
                  <Card size="small">
                    <Statistic title={title} value={Number(value ?? 0)} />
                  </Card>
                </Col>
              ))}
            </Row>
            <Card title={u.consents} style={{ marginTop: 16 }}>
              {(st.byCapability ?? []).length === 0 ? (
                <span className="muted">{s.common.noData}</span>
              ) : (
                (st.byCapability ?? []).map((c) => (
                  <div key={c.key} style={{ marginBottom: 12 }}>
                    <div>
                      <strong>{capLabel(c.key)}</strong> <span className="muted">{c.key}</span>
                    </div>
                    <ConsentBar granted={c.granted} denied={c.denied} notAsked={c.notAsked} />
                  </div>
                ))
              )}
            </Card>
          </>
        )}
      </Loadable>
      {users.isError ? (
        <ErrorBox error={users.error} retry={() => users.refetch()} compact />
      ) : (
        <Card>
          <Table<AppUser>
            rowKey="alias"
            loading={users.isPending}
            dataSource={users.items}
            pagination={false}
            scroll={{ x: true }}
            columns={[
              { title: u.alias, dataIndex: "alias", render: (v: string) => <code>{v}</code> },
              { title: u.firstOpened, dataIndex: "firstOpenedAt", render: formatTime, responsive: ["md"] },
              { title: u.lastOpened, dataIndex: "lastOpenedAt", render: formatTime },
              {
                title: u.consentsCol,
                render: (_, r) => (
                  <Space wrap size={4}>
                    {Object.entries(r.consents ?? {}).map(([key, state]) => (
                      <Tag key={key} color={CONSENT_COLOR[state] ?? "default"} title={label(s.status, state)}>
                        {key}: {label(s.status, state)}
                      </Tag>
                    ))}
                  </Space>
                ),
              },
            ]}
          />
          <LoadMore hasMore={Boolean(users.hasNextPage)} loading={users.isFetchingNextPage} onClick={() => users.fetchNextPage()} />
        </Card>
      )}
    </Space>
  );
}
