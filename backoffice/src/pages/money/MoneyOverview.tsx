import { Card, Col, Empty, Row, Select, Space, Statistic, Table, Typography } from "antd";
import { Link, useSearchParams } from "react-router";
import { ErrorAlert, PageHeading } from "../../components/common";
import { useApiQuery } from "../../lib/hooks";
import { useAppLookup, usePartnerLookup } from "../../lib/lookups";
import { appPaymentTab, formatMinor, overviewOf } from "../../lib/money";
import type { MoneyAppTotals, MoneyTotals } from "../../lib/types";

const LINES: { key: keyof Omit<MoneyTotals, "currency">; label: string; help: string }[] = [
  { key: "gross", label: "Gross", help: "Everything users paid" },
  { key: "fees", label: "Fees", help: "Adera's fee" },
  { key: "net", label: "Net", help: "Gross minus fees: the partners' money" },
  { key: "pending", label: "Pending", help: "Still in the holding period" },
  { key: "available", label: "Available", help: "Partners can ask to withdraw it" },
  { key: "reserved", label: "Reserved", help: "In a withdrawal not paid yet" },
  { key: "paidOut", label: "Paid out", help: "Sent to partners" },
];

export function MoneyOverviewPage() {
  const [params, setParams] = useSearchParams();
  const partnerId = params.get("partnerId") ?? undefined;
  const q = useApiQuery<unknown>(["money-overview"], "money/overview");
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  const data = overviewOf(q.data);
  const partnerApps = partnerId ? new Set(partners.partners.find((p) => p.id === partnerId)?.apps?.map((a) => a.appId) ?? []) : null;
  const appRows = partnerApps ? data.apps.filter((a) => a.partnerId === partnerId || partnerApps.has(a.appId)) : data.apps;
  const partnerOf = (r: MoneyAppTotals) => r.partnerId ?? partners.partners.find((p) => p.apps?.some((a) => a.appId === r.appId))?.id ?? null;

  return (
    <div>
      <PageHeading title="Money" subtitle="Card payments to mini apps, Adera's fees and what partners can withdraw. Card payments run through Stripe (test mode for now)." />
      <ErrorAlert error={q.error} title="Could not load the money overview" />
      <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
        {data.totals.map((t) => (
          <Col key={t.currency} xs={24} xl={12}>
            <Card size="small" title={`All apps · ${t.currency}`} data-testid={`money-total-${t.currency}`}>
              <Row gutter={[12, 12]}>
                {LINES.map((l) => (
                  <Col key={l.key} xs={12} sm={8} md={6}>
                    <Statistic title={<span title={l.help}>{l.label}</span>} value={formatMinor(t[l.key])} suffix={<span style={{ fontSize: 12 }}>{t.currency}</span>} valueStyle={{ fontSize: 18 }} />
                  </Col>
                ))}
              </Row>
            </Card>
          </Col>
        ))}
        {!q.isLoading && !q.error && data.totals.length === 0 && (
          <Col span={24}>
            <Empty description="No payments yet." />
          </Col>
        )}
      </Row>
      <Space wrap style={{ marginBottom: 8, justifyContent: "space-between", width: "100%" }}>
        <Typography.Title level={4} style={{ margin: 0 }}>
          Per app
        </Typography.Title>
        <Select
          aria-label="Partner"
          allowClear
          showSearch
          optionFilterProp="label"
          placeholder="All partners"
          style={{ width: 240 }}
          value={partnerId}
          options={partners.options}
          onChange={(v) => setParams(v ? { partnerId: v } : {}, { replace: true })}
        />
      </Space>
      <Table<MoneyAppTotals>
        size="small"
        rowKey={(r) => `${r.appId}-${r.currency}`}
        loading={q.isLoading}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        dataSource={appRows}
        scroll={{ x: "max-content" }}
        columns={[
          { title: "App", render: (_, r) => <Link to={appPaymentTab(r.appId)}>{apps.nameOf(r.appId)}</Link> },
          {
            title: "Partner",
            render: (_, r) => {
              const id = partnerOf(r);
              return id ? <Link to={`/partners/${id}?tab=money`}>{partners.nameOf(id)}</Link> : <Typography.Text type="secondary">none</Typography.Text>;
            },
          },
          { title: "Currency", dataIndex: "currency" },
          ...LINES.map((l) => ({ title: l.label, align: "right" as const, render: (_: unknown, r: MoneyAppTotals) => formatMinor(r[l.key]) })),
          { title: "", render: (_, r) => <Link to={`/money/payments?appId=${r.appId}&currency=${r.currency}`}>Payments</Link> },
        ]}
      />
    </div>
  );
}
