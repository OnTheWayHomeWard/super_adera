import { Alert, Card, List, Rate, Space, Statistic, Table } from "antd";
import { ErrorBox, LoadMore, StatusTag } from "../../components/common";
import { fill, label, s } from "../../i18n";
import { formatTime } from "../../lib/format";
import { usePagedQuery } from "../../lib/hooks";
import type { AppReport, Review } from "../../lib/types";

export function ReviewsTab({ appId }: { appId: string }) {
  const r = s.apps.reviews;
  const q = usePagedQuery<Review, { average?: number | null; count?: number }>(["apps", appId, "reviews"], `apps/${appId}/reviews`);
  if (q.isError) return <ErrorBox error={q.error} retry={() => q.refetch()} />;
  const average = q.extra.average ?? null;
  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Card size="small">
        <Space size="large" wrap>
          <Statistic title={r.average} value={average === null ? "-" : average.toFixed(1)} />
          <Rate disabled allowHalf value={average ?? 0} />
          <span className="muted">{fill(r.count, { count: q.extra.count ?? q.items.length })}</span>
        </Space>
      </Card>
      <Card>
        <List
          loading={q.isPending}
          dataSource={q.items}
          locale={{ emptyText: r.none }}
          renderItem={(item) => (
            <List.Item extra={item.status && item.status !== "VISIBLE" ? <StatusTag status={item.status} /> : null}>
              <List.Item.Meta
                title={
                  <Space wrap>
                    <Rate disabled value={item.rating} style={{ fontSize: 14 }} />
                    {item.alias ? <code>{item.alias}</code> : null}
                    <span className="muted">{formatTime(item.createdAt)}</span>
                  </Space>
                }
                description={item.text || null}
              />
            </List.Item>
          )}
        />
        <LoadMore hasMore={Boolean(q.hasNextPage)} loading={q.isFetchingNextPage} onClick={() => q.fetchNextPage()} />
      </Card>
    </Space>
  );
}

export function ReportsTab({ appId }: { appId: string }) {
  const r = s.apps.reports;
  const q = usePagedQuery<AppReport>(["apps", appId, "reports"], `apps/${appId}/reports`);
  if (q.isError) return <ErrorBox error={q.error} retry={() => q.refetch()} />;
  return (
    <>
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={r.intro} />
      <Table<AppReport>
        rowKey="id"
        loading={q.isPending}
        dataSource={q.items}
        pagination={false}
        scroll={{ x: true }}
        columns={[
          { title: s.common.date, dataIndex: "createdAt", render: formatTime },
          { title: r.kind, dataIndex: "kind", render: (v: string) => label(r.kinds, v) },
          { title: r.reason, dataIndex: "reason" },
          { title: r.note, dataIndex: "note", render: (v: string | null) => v || "-" },
          { title: s.common.status, dataIndex: "status", render: (v: string) => <StatusTag status={v} /> },
        ]}
      />
      <LoadMore hasMore={Boolean(q.hasNextPage)} loading={q.isFetchingNextPage} onClick={() => q.fetchNextPage()} />
    </>
  );
}
