import { Segmented, Select, Space, Table, Typography } from "antd";
import { Link, useNavigate, useSearchParams } from "react-router";
import { ErrorAlert, LoadMore, PageHeading, StatusTag, Time } from "../../components/common";
import { useCursorList } from "../../lib/hooks";
import { useAppLookup, usePartnerLookup } from "../../lib/lookups";
import { describeRequest, REQUEST_STATUS_FILTERS, requestTypeLabel } from "../../lib/partners";
import { PARTNER_REQUEST_TYPES, type PartnerRequest } from "../../lib/types";

/** Requests table used by the queue and by a partner's Requests tab. */
export function RequestTable({ status, type, partnerId, appId, showPartner = true }: { status: string; type?: string; partnerId?: string; appId?: string; showPartner?: boolean }) {
  const navigate = useNavigate();
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  const list = useCursorList<PartnerRequest>(["partner-requests", "list"], "partner-requests", { status, type, partnerId, appId });
  return (
    <div>
      <ErrorAlert error={list.error} title="Could not load the requests" />
      <Table<PartnerRequest>
        size="small"
        rowKey="id"
        loading={list.isLoading}
        pagination={false}
        dataSource={list.rows}
        scroll={{ x: "max-content" }}
        onRow={(r) => ({ onDoubleClick: () => navigate(`/partner-requests/${r.id}`) })}
        locale={{ emptyText: status === "PENDING" ? "No pending requests. Nothing needs you." : "No requests match these filters." }}
        columns={[
          {
            title: "Request",
            render: (_, r) => (
              <div style={{ maxWidth: 420 }}>
                <Link to={`/partner-requests/${r.id}`}>{describeRequest(r).title}</Link>
                {r.message && (
                  <div>
                    <Typography.Text type="secondary" ellipsis style={{ fontSize: 12, maxWidth: 400 }}>
                      {r.message}
                    </Typography.Text>
                  </div>
                )}
              </div>
            ),
          },
          { title: "Type", render: (_, r) => requestTypeLabel(r.type) },
          { title: "Status", render: (_, r) => <StatusTag value={r.status} /> },
          ...(showPartner ? [{ title: "Partner", render: (_: unknown, r: PartnerRequest) => <Link to={`/partners/${r.partnerId}?tab=requests`}>{partners.nameOf(r.partnerId, r.partnerName)}</Link> }] : []),
          { title: "App", render: (_, r) => <Link to={`/apps/${r.appId}`}>{apps.nameOf(r.appId)}</Link> },
          { title: "Asked by", render: (_, r) => r.createdBy?.name ?? "-" },
          { title: "Messages", render: (_, r) => r.messages?.length ?? 0 },
          { title: "Asked", render: (_, r) => <Time value={r.createdAt} /> },
          { title: "Decided", render: (_, r) => <Time value={r.decidedAt} /> },
        ]}
      />
      <LoadMore hasNextPage={!!list.hasNextPage} isFetchingNextPage={list.isFetchingNextPage} fetchNextPage={list.fetchNextPage} />
    </div>
  );
}

export function PartnerRequestListPage() {
  const [params, setParams] = useSearchParams();
  const status = params.get("status") ?? "PENDING";
  const type = params.get("type") ?? undefined;
  const partnerId = params.get("partnerId") ?? undefined;
  const appId = params.get("appId") ?? undefined;
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  const setFilter = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };
  return (
    <div>
      <PageHeading title="Partner requests" subtitle="Changes partners asked for on their mini apps. Approving applies the change at once." />
      <Space wrap style={{ marginBottom: 12 }}>
        <Segmented aria-label="Status" value={status} options={REQUEST_STATUS_FILTERS} onChange={(v) => setFilter("status", String(v))} />
        <Select aria-label="Type" allowClear placeholder="Any type" style={{ width: 220 }} value={type} options={PARTNER_REQUEST_TYPES.map((t) => ({ value: t, label: requestTypeLabel(t) }))} onChange={(v) => setFilter("type", v)} />
        <Select aria-label="Partner" allowClear showSearch optionFilterProp="label" placeholder="All partners" style={{ width: 220 }} value={partnerId} loading={partners.loading} options={partners.options} onChange={(v) => setFilter("partnerId", v)} />
        <Select aria-label="App" allowClear showSearch optionFilterProp="label" placeholder="All apps" style={{ width: 240 }} value={appId} loading={apps.loading} options={apps.options} onChange={(v) => setFilter("appId", v)} />
      </Space>
      <RequestTable status={status} type={type} partnerId={partnerId} appId={appId} />
    </div>
  );
}
