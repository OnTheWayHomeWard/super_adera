import { Breadcrumb, Space, Tabs } from "antd";
import { Link, useParams, useSearchParams } from "react-router";
import { useMe } from "../../auth/MeContext";
import { AppLogo, Forbidden, PageHeader, RoleTag, StatusTag } from "../../components/common";
import { RequestsTable } from "../../components/RequestsTable";
import { s } from "../../i18n";
import { can } from "../../lib/abilities";
import { pickTab, visibleTabs, type AppTab } from "../../lib/appTabs";
import { i18nText } from "../../lib/format";
import { AppMoneyTab } from "./AppMoneyTab";
import { CapabilitiesTab } from "./CapabilitiesTab";
import { LimitsTab } from "./LimitsTab";
import { OverviewTab } from "./OverviewTab";
import { ReportsTab, ReviewsTab } from "./FeedbackTabs";
import { UsersTab } from "./UsersTab";

export function AppDetailPage() {
  const { appId = "" } = useParams();
  const { me } = useMe();
  const [params, setParams] = useSearchParams();
  const app = me.apps.find((a) => a.appId === appId);
  if (!app) return <Forbidden />;
  const tabs = visibleTabs(can(me, appId, "money.read"));
  const tab = pickTab(params.get("tab"), tabs);
  const name = i18nText(app.name) || app.slug;

  const content: Record<AppTab, React.ReactNode> = {
    overview: <OverviewTab appId={appId} />,
    capabilities: <CapabilitiesTab appId={appId} />,
    limits: <LimitsTab appId={appId} />,
    users: <UsersTab appId={appId} />,
    reviews: <ReviewsTab appId={appId} />,
    reports: <ReportsTab appId={appId} />,
    requests: <RequestsTable appId={appId} />,
    money: <AppMoneyTab appId={appId} />,
  };

  return (
    <>
      <Breadcrumb style={{ marginBottom: 8 }} items={[{ title: <Link to="/apps">{s.apps.title}</Link> }, { title: name }]} />
      <PageHeader
        title={
          <Space>
            <AppLogo url={app.logoUrl} name={name} size={40} />
            {name}
          </Space>
        }
        sub={
          <Space wrap>
            <StatusTag status={app.status} />
            <span>{s.home.yourRole}:</span>
            <RoleTag role={app.role} />
          </Space>
        }
      />
      <Tabs
        activeKey={tab}
        onChange={(key) => setParams({ tab: key }, { replace: true })}
        items={tabs.map((key) => ({ key, label: s.apps.tabs[key], children: tab === key ? content[key] : null }))}
      />
    </>
  );
}
