import {
  AppstoreOutlined,
  BankOutlined,
  FileTextOutlined,
  HomeOutlined,
  LogoutOutlined,
  SafetyOutlined,
  ShopOutlined,
  TeamOutlined,
  UserOutlined,
} from "@ant-design/icons";
import { Alert, Button, Drawer, Grid, Layout, Menu, Space, Typography } from "antd";
import { useState, type ReactNode } from "react";
import { useLocation, useNavigate } from "react-router";
import { useMe } from "../auth/MeContext";
import { fill, s } from "../i18n";
import { canAnywhere, isOwner, isSuspended } from "../lib/abilities";
import { i18nText } from "../lib/format";
import { RoleTag } from "./common";

/** Which menu entry a path belongs to ("/apps/123/users" -> "/apps"). */
export function menuKeyFor(pathname: string): string {
  const first = pathname.split("/").filter(Boolean)[0];
  return first ? `/${first}` : "/";
}

export function PortalLayout({ children }: { children: ReactNode }) {
  const { me, signOut } = useMe();
  const navigate = useNavigate();
  const location = useLocation();
  const screens = Grid.useBreakpoint();
  const mobile = !screens.lg;
  const [drawer, setDrawer] = useState(false);
  const company = me.partner.company.tradeName || me.partner.company.legalName || "";

  const items = [
    { key: "/", icon: <HomeOutlined />, label: s.nav.home },
    {
      key: "/apps",
      icon: <AppstoreOutlined />,
      label: s.nav.apps,
    },
    { key: "/requests", icon: <FileTextOutlined />, label: s.nav.requests },
    canAnywhere(me, "money.read") || isOwner(me) ? { key: "/money", icon: <BankOutlined />, label: s.nav.money } : null,
    isOwner(me) ? { key: "/team", icon: <TeamOutlined />, label: s.nav.team } : null,
    { key: "/company", icon: <ShopOutlined />, label: s.nav.company },
    { key: "/security", icon: <SafetyOutlined />, label: s.nav.security },
  ].filter(Boolean) as { key: string; icon: ReactNode; label: string }[];

  const menu = (
    <Menu
      mode="inline"
      selectedKeys={[menuKeyFor(location.pathname)]}
      items={items}
      onClick={(e) => {
        setDrawer(false);
        navigate(e.key);
      }}
      style={{ borderInlineEnd: 0 }}
    />
  );

  return (
    <Layout style={{ minHeight: "100vh" }}>
      {!mobile && (
        <Layout.Sider width={230} theme="light" style={{ borderRight: "1px solid #f0f0f0" }}>
          <div style={{ padding: "16px 20px" }}>
            <Typography.Text strong style={{ fontSize: 16 }}>
              {s.appName}
            </Typography.Text>
            <div className="muted wrap-anywhere" style={{ fontSize: 13 }}>
              {company}
            </div>
          </div>
          {menu}
        </Layout.Sider>
      )}
      <Layout>
        <Layout.Header style={{ background: "#fff", padding: "0 16px", display: "flex", alignItems: "center", justifyContent: "space-between", borderBottom: "1px solid #f0f0f0" }}>
          <Space>
            {mobile && (
              <Button aria-label="Menu" onClick={() => setDrawer(true)}>
                ☰
              </Button>
            )}
            {mobile && <Typography.Text strong>{company}</Typography.Text>}
          </Space>
          <Space size="middle">
            <span title={fill(s.nav.signedInAs, { email: me.member.email })}>
              <UserOutlined /> {mobile ? null : <span>{me.member.name || me.member.email}</span>}{" "}
              {me.member.role === "OWNER" ? <RoleTag role="OWNER" /> : null}
            </span>
            <Button icon={<LogoutOutlined />} onClick={signOut}>
              {mobile ? null : s.nav.signOut}
            </Button>
          </Space>
        </Layout.Header>
        <Layout.Content>
          <div className="portal-content">
            {isSuspended(me) && <Alert type="error" showIcon style={{ marginBottom: 16 }} message={s.home.companySuspended} />}
            {children}
          </div>
        </Layout.Content>
      </Layout>
      <Drawer open={drawer} onClose={() => setDrawer(false)} placement="left" width={260} title={s.appName}>
        {menu}
      </Drawer>
    </Layout>
  );
}

/** Small helper so pages can show the company name the same way. */
export function companyName(company: { tradeName?: string | null; legalName?: string | null } | null | undefined): string {
  return i18nText(company?.tradeName ?? "") || company?.legalName || "";
}
