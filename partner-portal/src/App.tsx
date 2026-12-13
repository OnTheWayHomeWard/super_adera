import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { App as AntApp, ConfigProvider } from "antd";
import { BrowserRouter, Navigate, Route, Routes } from "react-router";
import { AuthEvents, RequireSession, useMe } from "./auth/MeContext";
import { LoginPage } from "./pages/Login";

const queryClient = new QueryClient({ defaultOptions: { queries: { refetchOnWindowFocus: false, retry: false } } });

function Placeholder() {
  const { me } = useMe();
  return <div style={{ padding: 24 }}>{me.partner.company.legalName}</div>;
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
              <Route
                path="/*"
                element={
                  <RequireSession>
                    <Routes>
                      <Route index element={<Placeholder />} />
                      <Route path="*" element={<Navigate to="/" replace />} />
                    </Routes>
                  </RequireSession>
                }
              />
            </Routes>
          </AntApp>
        </ConfigProvider>
      </QueryClientProvider>
    </BrowserRouter>
  );
}
