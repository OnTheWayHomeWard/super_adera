import { LockOutlined } from "@ant-design/icons";
import { Alert, Avatar, Button, Empty, Result, Spin, Tag, Typography } from "antd";
import type { ReactNode } from "react";
import { useMe } from "../auth/MeContext";
import { label, s } from "../i18n";
import { ApiError, describeError, isForbidden } from "../lib/errors";
import { formatMoney, i18nText } from "../lib/format";

export function PageHeader({ title, extra, sub }: { title: ReactNode; extra?: ReactNode; sub?: ReactNode }) {
  return (
    <div className="page-header">
      <div>
        <Typography.Title level={2}>{title}</Typography.Title>
        {sub ? <Typography.Text type="secondary">{sub}</Typography.Text> : null}
      </div>
      {extra ? <div>{extra}</div> : null}
    </div>
  );
}

const COLORS: Record<string, string> = {
  LIVE: "green",
  ACTIVE: "green",
  VERIFIED: "green",
  APPROVED: "green",
  PAID: "green",
  SUCCEEDED: "green",
  GRANTED: "green",
  VISIBLE: "green",
  DRAFT: "default",
  PAUSED: "orange",
  PENDING: "gold",
  REQUESTED: "gold",
  PENDING_APPROVAL: "gold",
  PENDING_REVIEW: "gold",
  PROCESSING: "gold",
  NEEDS_STRIPE_ONBOARDING: "orange",
  INVITED: "blue",
  OPEN: "gold",
  KILLED: "red",
  SUSPENDED: "red",
  REJECTED: "red",
  DECLINED: "red",
  FAILED: "red",
  DENIED: "red",
  DISABLED: "default",
  CANCELLED: "default",
  NOT_GRANTED: "default",
  NOT_ASKED: "default",
  HIDDEN: "default",
};

export function StatusTag({ status }: { status: string | null | undefined }) {
  if (!status) return <Tag>-</Tag>;
  return <Tag color={COLORS[status] ?? "default"}>{label(s.status, status)}</Tag>;
}

export function RoleTag({ role }: { role: string | null | undefined }) {
  return <Tag color={role === "OWNER" ? "purple" : "blue"}>{label(s.roles, role)}</Tag>;
}

export function Money({ minor, currency, strong }: { minor: number | null | undefined; currency: string; strong?: boolean }) {
  const text = formatMoney(minor, currency);
  return strong ? <strong style={{ whiteSpace: "nowrap" }}>{text}</strong> : <span style={{ whiteSpace: "nowrap" }}>{text}</span>;
}

/** An app's display name from /me (the id when the member cannot see it). */
export function useAppName(): (appId: string | null | undefined) => string {
  const { me } = useMe();
  return (appId) => {
    if (!appId) return "-";
    const app = me.apps.find((a) => a.appId === appId);
    return app ? i18nText(app.name) || app.slug : appId.slice(0, 8);
  };
}

export function AppName({ appId }: { appId: string | null | undefined }) {
  return <>{useAppName()(appId)}</>;
}

export function AppLogo({ url, name, size = 32 }: { url?: string | null; name: string; size?: number }) {
  return url ? <Avatar shape="square" size={size} src={url} alt="" /> : <Avatar shape="square" size={size}>{name.slice(0, 1).toUpperCase()}</Avatar>;
}

/** A calm "not for your role" notice, used for hidden screens and 403 answers. */
export function Forbidden({ text = s.common.forbidden }: { text?: string }) {
  return <Result icon={<LockOutlined />} status="info" title={s.common.forbiddenTitle} subTitle={text} />;
}

/** Shows an API error: 403 as a calm notice, anything else as an error with a retry. */
export function ErrorBox({ error, retry, compact }: { error: unknown; retry?: () => void; compact?: boolean }) {
  if (isForbidden(error)) {
    return compact ? <Alert type="info" showIcon icon={<LockOutlined />} message={s.common.forbidden} /> : <Forbidden />;
  }
  return (
    <Alert
      type="error"
      showIcon
      message={describeError(error)}
      description={error instanceof ApiError && Object.keys(error.fields).length ? Object.entries(error.fields).map(([k, v]) => `${k}: ${v}`).join("; ") : undefined}
      action={
        retry ? (
          <Button size="small" onClick={retry}>
            {s.common.retry}
          </Button>
        ) : undefined
      }
    />
  );
}

/** Loading / error / content in one place for a query. */
export function Loadable<T>({ q, children, compact }: { q: { isPending: boolean; isError: boolean; error: unknown; data: T | undefined; refetch: () => unknown }; children: (data: T) => ReactNode; compact?: boolean }) {
  if (q.isPending) return <Spin style={{ display: "block", margin: 24 }} />;
  if (q.isError) return <ErrorBox error={q.error} retry={() => q.refetch()} compact={compact} />;
  if (q.data === undefined || q.data === null) return <Empty description={s.common.noData} />;
  return <>{children(q.data)}</>;
}

export function LoadMore({ hasMore, loading, onClick }: { hasMore: boolean; loading: boolean; onClick: () => void }) {
  if (!hasMore) return null;
  return (
    <div style={{ textAlign: "center", marginTop: 12 }}>
      <Button onClick={onClick} loading={loading}>
        {s.common.loadMore}
      </Button>
    </div>
  );
}

/** A label and its value on one line, wrapping on small screens. */
export function Field({ name, children }: { name: ReactNode; children: ReactNode }) {
  return (
    <div style={{ display: "flex", flexWrap: "wrap", gap: 8, marginBottom: 6 }}>
      <span className="muted" style={{ minWidth: 160 }}>
        {name}
      </span>
      <span className="wrap-anywhere">{children}</span>
    </div>
  );
}

export function ListText({ items }: { items: string[] | null | undefined }) {
  if (!items || !items.length) return <span className="muted">{s.common.none}</span>;
  return (
    <span>
      {items.map((i) => (
        <Tag key={i} style={{ marginBottom: 4 }}>
          {i}
        </Tag>
      ))}
    </span>
  );
}
