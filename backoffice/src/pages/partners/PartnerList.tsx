import { PlusOutlined } from "@ant-design/icons";
import { Badge, Button, Input, Select, Space, Table, Typography } from "antd";
import { Link, useNavigate, useSearchParams } from "react-router";
import { ErrorAlert, LoadMore, PageHeading, RoleGate, StatusTag, Time } from "../../components/common";
import { useCursorList } from "../../lib/hooks";
import { partnerAppName, partnerName } from "../../lib/partners";
import { KYC_STATUSES, PARTNER_STATUSES, type Partner } from "../../lib/types";

export function PartnerListPage() {
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const status = params.get("status") ?? undefined;
  const kycStatus = params.get("kyc") ?? undefined;
  const q = params.get("q") ?? undefined;
  const list = useCursorList<Partner>(["partners", "list"], "partners", { status, kycStatus, q });
  // the KYC filter is also applied here, in case the server does not filter by it
  const rows = kycStatus ? list.rows.filter((p) => p.kycStatus === kycStatus) : list.rows;

  const setFilter = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };

  return (
    <div>
      <PageHeading
        title="Partners"
        subtitle="Companies that run mini apps on Adera, with their owner, team, KYC documents and change requests"
        extra={
          <Space>
            <Button onClick={() => navigate("/partners/document-types")}>Document types</Button>
            <RoleGate ability="write">
              <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate("/partners/create")}>
                New partner
              </Button>
            </RoleGate>
          </Space>
        }
      />
      <Space style={{ marginBottom: 12 }} wrap>
        <Select aria-label="Status" allowClear placeholder="Any status" style={{ width: 160 }} value={status} options={PARTNER_STATUSES.map((s) => ({ value: s, label: s }))} onChange={(v) => setFilter("status", v)} />
        <Select aria-label="KYC" allowClear placeholder="Any KYC" style={{ width: 160 }} value={kycStatus} options={KYC_STATUSES.map((s) => ({ value: s, label: `KYC ${s}` }))} onChange={(v) => setFilter("kyc", v)} />
        <Input.Search
          aria-label="Search partners"
          allowClear
          placeholder="Search company, owner email, registration number"
          style={{ width: 360 }}
          defaultValue={q}
          onSearch={(v) => setFilter("q", v.trim() || undefined)}
        />
      </Space>
      <ErrorAlert error={list.error} title="Could not load the partners" />
      <Table<Partner>
        size="small"
        rowKey="id"
        loading={list.isLoading}
        dataSource={rows}
        pagination={false}
        scroll={{ x: "max-content" }}
        onRow={(r) => ({ onDoubleClick: () => navigate(`/partners/${r.id}`) })}
        locale={{ emptyText: q || status || kycStatus ? "No partners match these filters." : "No partners yet." }}
        columns={[
          {
            title: "Company",
            render: (_, p) => (
              <div>
                <Link to={`/partners/${p.id}`}>{partnerName(p, p.id)}</Link>
                {p.company?.tradeName && p.company.legalName !== p.company.tradeName && (
                  <div>
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                      {p.company.legalName}
                    </Typography.Text>
                  </div>
                )}
              </div>
            ),
          },
          { title: "Country", render: (_, p) => p.company?.country ?? "-" },
          { title: "Status", render: (_, p) => <StatusTag value={p.status} /> },
          { title: "KYC", render: (_, p) => <StatusTag value={p.kycStatus} /> },
          { title: "Owner", render: (_, p) => (p.owner ? `${p.owner.name} (${p.owner.email})` : "-") },
          { title: "Apps", render: (_, p) => (p.apps?.length ? p.apps.map(partnerAppName).join(", ") : <Typography.Text type="secondary">none</Typography.Text>) },
          { title: "People", render: (_, p) => p.memberCount ?? "-" },
          {
            title: "Open requests",
            render: (_, p) => (p.openRequests ? <Link to={`/partner-requests?partnerId=${p.id}`}><Badge count={p.openRequests} /></Link> : 0),
          },
          { title: "Created", render: (_, p) => <Time value={p.createdAt} /> },
        ]}
      />
      <LoadMore hasNextPage={!!list.hasNextPage} isFetchingNextPage={list.isFetchingNextPage} fetchNextPage={list.fetchNextPage} />
    </div>
  );
}
