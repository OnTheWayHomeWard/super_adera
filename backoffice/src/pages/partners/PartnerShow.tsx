import { Spin, Space, Tabs, Typography } from "antd";
import { Link, useParams, useSearchParams } from "react-router";
import { CopyButton, ErrorAlert, Mono, PageHeading, StatusTag } from "../../components/common";
import { useApiQuery, useRefreshKeys } from "../../lib/hooks";
import { partnerName } from "../../lib/partners";
import type { Partner } from "../../lib/types";
import { AppsTab } from "./tabs/AppsTab";
import { DocumentsTab } from "./tabs/DocumentsTab";
import { MembersTab } from "./tabs/MembersTab";
import { MoneyTab } from "./tabs/MoneyTab";
import { OverviewTab } from "./tabs/OverviewTab";
import { RequestsTab } from "./tabs/RequestsTab";

export function PartnerShowPage() {
  const { id = "" } = useParams();
  const [params, setParams] = useSearchParams();
  const refresh = useRefreshKeys();
  const q = useApiQuery<Partner>(["partner", id], `partners/${id}`);

  if (q.isLoading) return <Spin />;
  if (q.error || !q.data) {
    return (
      <div>
        <ErrorAlert error={q.error} title="Could not load the partner" />
        <Link to="/partners">Back to the list</Link>
      </div>
    );
  }
  const p = q.data;
  const reload = () => refresh(["partner", id], ["partners"], ["partner-documents", id], ["partner-members", id]);
  const tab = params.get("tab") ?? "overview";

  return (
    <div>
      <PageHeading
        title={
          <Space wrap>
            <span>{partnerName(p, p.id)}</span>
            <StatusTag value={p.status} />
            <Typography.Text type="secondary" style={{ fontSize: 14, fontWeight: "normal" }}>
              KYC
            </Typography.Text>
            <StatusTag value={p.kycStatus} />
          </Space>
        }
        subtitle={
          <span>
            {p.company?.legalName} · id <Mono>{p.id}</Mono> <CopyButton text={p.id} />
          </span>
        }
        extra={<Link to="/partners">All partners</Link>}
      />
      <Tabs
        activeKey={tab}
        onChange={(key) => setParams({ tab: key }, { replace: true })}
        destroyOnHidden
        items={[
          { key: "overview", label: "Overview", children: <OverviewTab partner={p} reload={reload} /> },
          { key: "apps", label: `Apps (${p.apps?.length ?? 0})`, children: <AppsTab partner={p} reload={reload} /> },
          { key: "members", label: "Members", children: <MembersTab partner={p} reload={reload} /> },
          { key: "documents", label: "Documents", children: <DocumentsTab partner={p} reload={reload} /> },
          { key: "requests", label: p.openRequests ? `Requests (${p.openRequests} open)` : "Requests", children: <RequestsTab partner={p} reload={reload} /> },
          { key: "money", label: "Money", children: <MoneyTab partner={p} reload={reload} /> },
        ]}
      />
    </div>
  );
}
