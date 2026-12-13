import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Result, Spin } from "antd";
import { createContext, useCallback, useContext, useEffect, type ReactNode } from "react";
import { Navigate, useLocation, useNavigate } from "react-router";
import { s } from "../i18n";
import { api, onAuthEvent } from "../lib/client";
import { ApiError, describeError } from "../lib/errors";
import { kratos } from "../lib/kratos";
import { setLoginNotice } from "../lib/notice";
import { clearSession, getSession, getToken, saveSession } from "../lib/session";
import type { Me } from "../lib/types";

interface MeState {
  me: Me;
  refresh: () => Promise<unknown>;
  signOut: () => Promise<void>;
}

const MeContext = createContext<MeState | null>(null);

/** For tests and previews: provide a member without loading /me. */
export const MeProvider = MeContext.Provider;

export function useMe(): MeState {
  const value = useContext(MeContext);
  if (!value) throw new Error("useMe outside RequireSession");
  return value;
}

/** Ends the session: tells Kratos, forgets the token and every cached answer. */
export async function signOutNow(clearCache: () => void): Promise<void> {
  const token = getToken();
  clearSession();
  clearCache();
  if (token) await kratos.logout(token);
}

/** Reacts to "your session is no good" answers from any API call: back to the right sign-in step. */
export function AuthEvents() {
  const navigate = useNavigate();
  const client = useQueryClient();
  useEffect(
    () =>
      onAuthEvent((event) => {
        if (event.type === "aal2_required") {
          const session = getSession();
          if (session) saveSession({ ...session, aal: "aal1" });
          setLoginNotice({ kind: "warning", text: s.login.aal2Needed });
        } else if (event.type === "not_partner") {
          setLoginNotice({ kind: "error", text: s.login.notPartner });
        } else if (event.type === "suspended") {
          setLoginNotice({ kind: "error", text: s.login.suspended });
        } else {
          setLoginNotice({ kind: "info", text: s.login.sessionEnded });
        }
        client.clear();
        navigate("/login", { replace: true });
      }),
    [navigate, client],
  );
  return null;
}

/** Everything behind sign-in: needs an aal2 session and a readable /me. */
export function RequireSession({ children }: { children: ReactNode }) {
  const session = getSession();
  const location = useLocation();
  const client = useQueryClient();
  const navigate = useNavigate();
  const q = useQuery({
    queryKey: ["p", "me"],
    queryFn: () => api<Me>("me"),
    enabled: session?.aal === "aal2",
    staleTime: 30_000,
  });
  const signOut = useCallback(async () => {
    await signOutNow(() => client.clear());
    setLoginNotice({ kind: "info", text: s.login.signedOut });
    navigate("/login", { replace: true });
  }, [client, navigate]);

  if (!session || session.aal !== "aal2") {
    return <Navigate to="/login" replace state={{ from: location.pathname }} />;
  }
  if (q.isPending) {
    return (
      <div style={{ minHeight: "100vh", display: "flex", alignItems: "center", justifyContent: "center" }}>
        <Spin size="large" />
      </div>
    );
  }
  if (q.isError || !q.data) {
    const err = q.error;
    // 401 is handled by AuthEvents (redirect); anything else: say so and offer a retry, do not sign out
    return (
      <Result
        status="warning"
        title={describeError(err)}
        extra={[
          <Button key="retry" type="primary" onClick={() => q.refetch()}>
            {s.common.retry}
          </Button>,
          <Button key="out" onClick={signOut}>
            {s.nav.signOut}
          </Button>,
        ]}
      >
        {err instanceof ApiError && err.status === 403 ? <Alert type="info" message={s.common.forbidden} /> : null}
      </Result>
    );
  }
  return <MeContext.Provider value={{ me: q.data, refresh: q.refetch, signOut }}>{children}</MeContext.Provider>;
}
