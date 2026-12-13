import { Alert, Button, Card, Col, Empty, List, Row, Space, Statistic, Typography } from "antd";
import { Link, useNavigate } from "react-router";
import { useMe } from "../auth/MeContext";
import { AppLogo, AppName, ErrorBox, PageHeader, RoleTag, StatusTag } from "../components/common";
import { companyName } from "../components/PortalLayout";
import { fill, label, s } from "../i18n";
import { canAnywhere } from "../lib/abilities";
import { normalizeDocuments, openSlots, slotName } from "../lib/documents";
import { formatDate, formatMoney, formatTime, i18nText } from "../lib/format";
import { useApiQuery } from "../lib/hooks";
import { normalizeSummary } from "../lib/money";
import { payloadSummary } from "../lib/requests";
import type { BalanceRow, ChangeRequest, MoneySummary, Paged } from "../lib/types";

export function HomePage() {
  const { me } = useMe();
  const moneyAllowed = canAnywhere(me, "money.read");
  return (
    <>
      <PageHeader title={companyName(me.partner.company)} sub={me.partner.company.tradeName && me.partner.company.legalName !== me.partner.company.tradeName ? me.partner.company.legalName : undefined} />
      <Space direction="vertical" size="large" style={{ width: "100%" }}>
        <KycCard />
        <AppsCard />
        {moneyAllowed ? <MoneyCards /> : null}
        <OpenRequests />
      </Space>
    </>
  );
}

function KycCard() {
  const { me } = useMe();
  const status = me.partner.kycStatus;
  const docs = useApiQuery<unknown>(["documents"], "documents", undefined, { enabled: status !== "VERIFIED" });
  const missing = me.partner.kycMissing?.length ? me.partner.kycMissing : docs.data ? openSlots(normalizeDocuments(docs.data)).map(slotName) : [];
  const text = status === "VERIFIED" ? s.home.kycVerified : status === "REJECTED" ? s.home.kycRejected : s.home.kycPending;
  return (
    <Alert
      type={status === "VERIFIED" ? "success" : status === "REJECTED" ? "error" : "warning"}
      showIcon
      message={
        <Space wrap>
          <strong>{s.home.kyc}:</strong>
          <StatusTag status={status} />
          <span>{text}</span>
        </Space>
      }
      description={
        status === "VERIFIED" ? undefined : (
          <>
            {me.partner.kycNote ? <div>{me.partner.kycNote}</div> : null}
            {missing.length ? <div>{fill(s.home.kycMissing, { list: missing.join(", ") })}</div> : null}
            <Link to="/company">{s.home.kycGo}</Link>
          </>
        )
      }
    />
  );
}

export function AppsCard() {
  const { me } = useMe();
  const navigate = useNavigate();
  return (
    <Card title={s.home.apps}>
      {me.apps.length === 0 ? (
        <Empty description={s.home.noApps} />
      ) : (
        <List
          dataSource={me.apps}
          renderItem={(app) => (
            <List.Item
              actions={[
                <Button key="open" onClick={() => navigate(`/apps/${app.appId}`)}>
                  {s.apps.open}
                </Button>,
              ]}
            >
              <List.Item.Meta
                avatar={<AppLogo url={app.logoUrl} name={i18nText(app.name) || app.slug} />}
                title={<Link to={`/apps/${app.appId}`}>{i18nText(app.name) || app.slug}</Link>}
                description={
                  <Space wrap>
                    <StatusTag status={app.status} />
                    <span className="muted">{s.home.yourRole}:</span>
                    <RoleTag role={app.role} />
                  </Space>
                }
              />
            </List.Item>
          )}
        />
      )}
    </Card>
  );
}

export function BalanceCards({ rows }: { rows: BalanceRow[] }) {
  return (
    <Row gutter={[16, 16]}>
      {rows.map((r) => (
        <Col key={`${r.appId ?? "all"}-${r.currency}`} xs={24} md={12} xl={8}>
          <Card className="money-card" title={r.currency} size="small">
            <Row gutter={[8, 8]}>
              <Col span={24}>
                <Statistic title={s.home.available} value={formatMoney(r.available, r.currency)} />
              </Col>
              <Col xs={12}>
                <Statistic title={s.home.pending} value={formatMoney(r.pending, r.currency)} valueStyle={{ fontSize: 16 }} />
                <div className="muted" style={{ fontSize: 12 }}>
                  {fill(s.home.pendingNext, { date: r.nextReleaseAt ? formatDate(r.nextReleaseAt) : "-" })}
                </div>
              </Col>
              <Col xs={12}>
                <Statistic title={s.home.inWithdrawal} value={formatMoney(r.reserved, r.currency)} valueStyle={{ fontSize: 16 }} />
              </Col>
            </Row>
          </Card>
        </Col>
      ))}
    </Row>
  );
}

function MoneyCards() {
  const q = useApiQuery<unknown>(["money", "summary"], "money/summary");
  const summary: MoneySummary | undefined = q.data !== undefined ? normalizeSummary(q.data) : undefined;
  return (
    <Card
      title={s.home.money}
      extra={
        <Link to="/money">
          {s.home.seeAll}
        </Link>
      }
    >
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} compact />
      ) : !summary ? (
        <Typography.Text type="secondary">{s.common.loading}</Typography.Text>
      ) : summary.totals.length === 0 ? (
        <Empty description={s.common.noData} />
      ) : (
        <>
          <BalanceCards rows={summary.totals} />
          <ThisMonth summary={summary} />
        </>
      )}
    </Card>
  );
}

function ThisMonth({ summary }: { summary: MoneySummary }) {
  const m = summary.thisMonth;
  if (!m || typeof m !== "object") return null;
  const entries: [string, { count: number; net: number }][] =
    "count" in m && typeof (m as { count: unknown }).count === "number"
      ? [[(m as { currency?: string }).currency ?? summary.totals[0]?.currency ?? "", m as { count: number; net: number }]]
      : (Object.entries(m) as [string, { count: number; net: number }][]);
  if (!entries.length) return null;
  return (
    <Typography.Paragraph style={{ marginTop: 12, marginBottom: 0 }}>
      <strong>{s.home.thisMonth}:</strong>{" "}
      {entries.map(([cur, v]) => fill(s.home.thisMonthLine, { count: v.count, net: cur ? formatMoney(v.net, cur) : String(v.net) })).join(" · ")}
    </Typography.Paragraph>
  );
}

function OpenRequests() {
  const q = useApiQuery<Paged<ChangeRequest> | ChangeRequest[]>(["requests", "open"], "requests", { status: "PENDING" });
  const rows = Array.isArray(q.data) ? q.data : (q.data?.items ?? []);
  return (
    <Card title={s.home.openRequests} extra={<Link to="/requests">{s.home.seeAll}</Link>}>
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} compact />
      ) : (
        <List
          loading={q.isPending}
          dataSource={rows.slice(0, 8)}
          locale={{ emptyText: s.home.noOpenRequests }}
          renderItem={(r) => (
            <List.Item>
              <List.Item.Meta
                title={<Link to={`/requests/${r.id}`}>{label(s.requests.types, r.type)}</Link>}
                description={
                  <Space wrap>
                    <AppName appId={r.appId} />
                    <span className="muted">{payloadSummary(r.type, r.payload)}</span>
                    <span className="muted">{formatTime(r.createdAt)}</span>
                  </Space>
                }
              />
              <StatusTag status={r.status} />
            </List.Item>
          )}
        />
      )}
    </Card>
  );
}

