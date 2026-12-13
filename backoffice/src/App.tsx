import {
  AuditOutlined,
  BankOutlined,
  BellOutlined,
  ShopOutlined,
  DashboardOutlined,
  AppstoreOutlined,
  FlagOutlined,
  PictureOutlined,
  SettingOutlined,
  TeamOutlined,
  ThunderboltOutlined,
  UserOutlined,
} from "@ant-design/icons";
import { Authenticated, Refine } from "@refinedev/core";
import { ThemedLayout, useNotificationProvider } from "@refinedev/antd";
import routerProvider, { CatchAllNavigate, DocumentTitleHandler, UnsavedChangesNotifier } from "@refinedev/react-router";
import { QueryClient } from "@tanstack/react-query";
import { App as AntApp, ConfigProvider, Spin } from "antd";
import { lazy, Suspense, useEffect } from "react";
import { BrowserRouter, Navigate, Outlet, Route, Routes, useNavigate } from "react-router";
import { accessControlProvider } from "./auth/accessControl";
import { authProvider } from "./auth/authProvider";
import { setLoginNotice } from "./auth/notice";
import { AppHeader } from "./components/AppHeader";
import { RequestsMenuIcon } from "./components/RequestsMenuIcon";
import { dataProvider } from "./dataProvider";
import { onAuthEvent } from "./lib/client";
import { setIdentity } from "./lib/identity";
import { clearSession, getSession, saveSession } from "./lib/session";
import { AppCreatePage } from "./pages/apps/AppCreate";
import { AppListPage } from "./pages/apps/AppList";
import { AppShowPage } from "./pages/apps/AppShow";
import { ActivitiesPage } from "./pages/Activities";
import { AuditPage } from "./pages/Audit";
import { BannerCreatePage, BannerEditPage } from "./pages/banners/BannerEdit";
import { BannerListPage } from "./pages/banners/BannerList";
import { DashboardPage } from "./pages/Dashboard";
import { LoginPage } from "./pages/Login";
import { ModerationPage } from "./pages/Moderation";
import { NotificationShowPage } from "./pages/notifications/NotificationShow";
import { NotificationsPage } from "./pages/notifications/Notifications";
import { StaffPage } from "./pages/Staff";
import { SystemPage } from "./pages/System";
import { UserShowPage } from "./pages/users/UserShow";
import { UsersPage } from "./pages/users/Users";

// Partner and money screens load on first use (keeps the main bundle small)
const BanksPage = lazy(() => import("./pages/money/Banks").then((m) => ({ default: m.BanksPage })));
const MoneyOverviewPage = lazy(() => import("./pages/money/MoneyOverview").then((m) => ({ default: m.MoneyOverviewPage })));
const PaymentListPage = lazy(() => import("./pages/money/Payments").then((m) => ({ default: m.PaymentListPage })));
const PaymentShowPage = lazy(() => import("./pages/money/Payments").then((m) => ({ default: m.PaymentShowPage })));
const PaymentSettingsPage = lazy(() => import("./pages/money/PaymentSettings").then((m) => ({ default: m.PaymentSettingsPage })));
const PayoutAccountsPage = lazy(() => import("./pages/money/PayoutAccounts").then((m) => ({ default: m.PayoutAccountsPage })));
const WithdrawalsPage = lazy(() => import("./pages/money/Withdrawals").then((m) => ({ default: m.WithdrawalsPage })));
const PartnerRequestListPage = lazy(() => import("./pages/partnerRequests/RequestList").then((m) => ({ default: m.PartnerRequestListPage })));
const PartnerRequestShowPage = lazy(() => import("./pages/partnerRequests/RequestShow").then((m) => ({ default: m.PartnerRequestShowPage })));
const DocumentTypesPage = lazy(() => import("./pages/partners/DocumentTypes").then((m) => ({ default: m.DocumentTypesPage })));
const PartnerCreatePage = lazy(() => import("./pages/partners/PartnerCreate").then((m) => ({ default: m.PartnerCreatePage })));
const PartnerListPage = lazy(() => import("./pages/partners/PartnerList").then((m) => ({ default: m.PartnerListPage })));
const PartnerShowPage = lazy(() => import("./pages/partners/PartnerShow").then((m) => ({ default: m.PartnerShowPage })));

const queryClient = new QueryClient({ defaultOptions: { queries: { refetchOnWindowFocus: false, retry: false } } });

/** Reacts to "your session is no good" answers from any API call: back to the right sign-in step. */
function AuthEvents() {
  const navigate = useNavigate();
  useEffect(
    () =>
      onAuthEvent((event) => {
        setIdentity(null);
        if (event.type === "unauthorized") {
          setLoginNotice({ kind: "info", text: "Your session ended. Sign in again." });
        } else if (event.type === "not_staff") {
          setLoginNotice({ kind: "error", text: "This account is not an active staff member of the dashboard." });
        } else {
          const session = getSession();
          if (session) saveSession({ ...session, aal: "aal1" });
          setLoginNotice({ kind: "warning", text: "The authenticator-app step is required. Enter your authenticator code." });
        }
        if (event.type !== "mfa_required") clearSession();
        navigate("/login", { replace: true });
      }),
    [navigate],
  );
  return null;
}

const icon = (node: React.ReactNode) => node;

export function App() {
  return (
    <BrowserRouter basename="/backoffice">
      <ConfigProvider>
        <AntApp>
          <Refine
            dataProvider={dataProvider}
            authProvider={authProvider}
            accessControlProvider={accessControlProvider}
            routerProvider={routerProvider}
            notificationProvider={useNotificationProvider}
            options={{ syncWithLocation: false, warnWhenUnsavedChanges: false, disableTelemetry: true, reactQuery: { clientConfig: queryClient } }}
            resources={[
              { name: "dashboard", list: "/", meta: { label: "Dashboard", icon: icon(<DashboardOutlined />) } },
              { name: "apps", list: "/apps", create: "/apps/create", show: "/apps/:id", meta: { label: "Mini apps", icon: icon(<AppstoreOutlined />) } },
              { name: "partners", list: "/partners", create: "/partners/create", show: "/partners/:id", meta: { label: "Partners", icon: icon(<ShopOutlined />) } },
              { name: "partner-requests", list: "/partner-requests", show: "/partner-requests/:id", meta: { label: "Partner requests", icon: icon(<RequestsMenuIcon />) } },
              { name: "money", meta: { label: "Money", icon: icon(<BankOutlined />) } },
              { name: "money-overview", list: "/money", meta: { label: "Overview", parent: "money" } },
              { name: "payments", list: "/money/payments", show: "/money/payments/:id", meta: { label: "Payments", parent: "money" } },
              { name: "withdrawals", list: "/money/withdrawals", meta: { label: "Withdrawals", parent: "money" } },
              { name: "payout-accounts", list: "/money/payout-accounts", meta: { label: "Payout accounts", parent: "money" } },
              { name: "banks", list: "/money/banks", meta: { label: "Banks", parent: "money" } },
              { name: "payment-settings", list: "/money/settings", meta: { label: "Payment settings", parent: "money" } },
              { name: "banners", list: "/banners", create: "/banners/create", edit: "/banners/:id", meta: { label: "Banners", icon: icon(<PictureOutlined />) } },
              { name: "activities", list: "/activities", meta: { label: "Activities", icon: icon(<ThunderboltOutlined />) } },
              { name: "moderation", list: "/moderation", meta: { label: "Moderation", icon: icon(<FlagOutlined />) } },
              { name: "users", list: "/users", show: "/users/:id", meta: { label: "Users", icon: icon(<UserOutlined />) } },
              { name: "notifications", list: "/notifications", show: "/notifications/:id", meta: { label: "Notifications", icon: icon(<BellOutlined />) } },
              { name: "staff", list: "/staff", meta: { label: "Staff", icon: icon(<TeamOutlined />) } },
              { name: "audit", list: "/audit", meta: { label: "Audit log", icon: icon(<AuditOutlined />) } },
              { name: "system", list: "/system", meta: { label: "System", icon: icon(<SettingOutlined />) } },
              { name: "reviews", meta: { hide: true } },
              { name: "reports", meta: { hide: true } },
              { name: "templates", meta: { hide: true } },
            ]}
          >
            <AuthEvents />
            <Routes>
              <Route
                element={
                  <Authenticated key="protected" fallback={<CatchAllNavigate to="/login" />}>
                    <ThemedLayout Header={AppHeader} Title={({ collapsed }) => <strong>{collapsed ? "A" : "Adera Backoffice"}</strong>}>
                      <Suspense fallback={<Spin />}>
                        <Outlet />
                      </Suspense>
                    </ThemedLayout>
                  </Authenticated>
                }
              >
                <Route index element={<DashboardPage />} />
                <Route path="/apps">
                  <Route index element={<AppListPage />} />
                  <Route path="create" element={<AppCreatePage />} />
                  <Route path=":id" element={<AppShowPage />} />
                </Route>
                <Route path="/partners">
                  <Route index element={<PartnerListPage />} />
                  <Route path="create" element={<PartnerCreatePage />} />
                  <Route path="document-types" element={<DocumentTypesPage />} />
                  <Route path=":id" element={<PartnerShowPage />} />
                </Route>
                <Route path="/partner-requests">
                  <Route index element={<PartnerRequestListPage />} />
                  <Route path=":id" element={<PartnerRequestShowPage />} />
                </Route>
                <Route path="/money">
                  <Route index element={<MoneyOverviewPage />} />
                  <Route path="payments" element={<PaymentListPage />} />
                  <Route path="payments/:id" element={<PaymentShowPage />} />
                  <Route path="withdrawals" element={<WithdrawalsPage />} />
                  <Route path="payout-accounts" element={<PayoutAccountsPage />} />
                  <Route path="banks" element={<BanksPage />} />
                  <Route path="settings" element={<PaymentSettingsPage />} />
                </Route>
                <Route path="/banners">
                  <Route index element={<BannerListPage />} />
                  <Route path="create" element={<BannerCreatePage />} />
                  <Route path=":id" element={<BannerEditPage />} />
                </Route>
                <Route path="/activities" element={<ActivitiesPage />} />
                {/* reports used to have their own page; old links land on the merged one */}
                <Route path="/activity-reports" element={<Navigate to="/activities" replace />} />
                <Route path="/moderation" element={<ModerationPage />} />
                <Route path="/users">
                  <Route index element={<UsersPage />} />
                  <Route path=":id" element={<UserShowPage />} />
                </Route>
                <Route path="/notifications">
                  <Route index element={<NotificationsPage />} />
                  <Route path=":id" element={<NotificationShowPage />} />
                </Route>
                <Route path="/staff" element={<StaffPage />} />
                <Route path="/audit" element={<AuditPage />} />
                <Route path="/system" element={<SystemPage />} />
                <Route path="*" element={<Navigate to="/" replace />} />
              </Route>
              <Route path="/login" element={<LoginPage />} />
            </Routes>
            <UnsavedChangesNotifier />
            <DocumentTitleHandler handler={() => "Adera Backoffice"} />
          </Refine>
        </AntApp>
      </ConfigProvider>
    </BrowserRouter>
  );
}
