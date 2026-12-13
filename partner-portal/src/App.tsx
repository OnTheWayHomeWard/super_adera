import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { App as AntApp, ConfigProvider } from "antd";
import { BrowserRouter, Navigate, Route, Routes } from "react-router";
import { AuthEvents, RequireSession } from "./auth/MeContext";
import { PortalLayout } from "./components/PortalLayout";
import { AppDetailPage } from "./pages/app/AppDetail";
import { AppListPage } from "./pages/app/AppList";
import { HomePage } from "./pages/Home";
import { CompanyPage } from "./pages/Company";
import { LoginPage } from "./pages/Login";
import { SecurityPage } from "./pages/Security";
import { TeamPage } from "./pages/Team";
import { MoneyPage } from "./pages/money/MoneyPage";
import { TransactionDetailPage } from "./pages/money/TransactionDetail";
import { NewRequestPage } from "./pages/requests/NewRequest";
import { RequestDetailPage } from "./pages/requests/RequestDetail";
import { RequestsPage } from "./pages/requests/RequestsPage";

const queryClient = new QueryClient({ defaultOptions: { queries: { refetchOnWindowFocus: false, retry: false } } });

function Protected() {
  return (
    <RequireSession>
      <PortalLayout>
        <Routes>
          <Route index element={<HomePage />} />
          <Route path="apps" element={<AppListPage />} />
          <Route path="apps/:appId" element={<AppDetailPage />} />
          <Route path="requests" element={<RequestsPage />} />
          <Route path="requests/new" element={<NewRequestPage />} />
          <Route path="requests/:id" element={<RequestDetailPage />} />
          <Route path="money/transactions/:paymentId" element={<TransactionDetailPage />} />
          <Route path="money/*" element={<MoneyPage />} />
          <Route path="team" element={<TeamPage />} />
          <Route path="company" element={<CompanyPage />} />
          <Route path="security" element={<SecurityPage />} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </PortalLayout>
    </RequireSession>
  );
}

export function App() {
  return (
    <BrowserRouter basename="/partners">
      <QueryClientProvider client={queryClient}>
        <ConfigProvider theme={{ token: { colorPrimary: "#0b6e4f" } }}>
          <AntApp>
            <AuthEvents />
            <Routes>
              <Route path="/login" element={<LoginPage />} />
              <Route path="/*" element={<Protected />} />
            </Routes>
          </AntApp>
        </ConfigProvider>
      </QueryClientProvider>
    </BrowserRouter>
  );
}
