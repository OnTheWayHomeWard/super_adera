import { Card, Descriptions, Select, Space, Spin, Table, Timeline, Typography } from "antd";
import { Link, useNavigate, useParams, useSearchParams } from "react-router";
import { CopyButton, ErrorAlert, LoadMore, Mono, PageHeading, StatusTag, Time } from "../../components/common";
import { i18nText } from "../../lib/format";
import { useApiQuery, useCursorList } from "../../lib/hooks";
import { useAppLookup, usePartnerLookup } from "../../lib/lookups";
import { appPaymentTab, formatMinor, paymentPayoutText, percentText } from "../../lib/money";
import { CURRENCIES, PAYMENT_STATUSES, type Payment } from "../../lib/types";

function cardText(p: Pick<Payment, "method" | "cardBrand" | "cardLast4">): string {
  if (p.cardLast4) return `${p.cardBrand ?? "card"} •••• ${p.cardLast4}`;
  return p.method ?? "-";
}

export function PaymentListPage() {
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const appId = params.get("appId") ?? undefined;
  const currency = params.get("currency") ?? undefined;
  const status = params.get("status") ?? undefined;
  const partnerId = params.get("partnerId") ?? undefined;
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  const list = useCursorList<Payment>(["payments", "list"], "payments", { appId, currency, status, partnerId });
  // the server filters by app; a partner filter it may not know is also applied here
  const partnerApps = partnerId ? new Set(partners.partners.find((p) => p.id === partnerId)?.apps?.map((a) => a.appId) ?? []) : null;
  const rows = partnerApps ? list.rows.filter((r) => r.partnerId === partnerId || partnerApps.has(r.appId)) : list.rows;
  const setFilter = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };

  return (
    <div>
      <PageHeading title="Payments" subtitle="Card payments users made to mini apps. Each payment's net (after Adera's fee) is paid out to the partner automatically as soon as it succeeds. Click an app for its own payments, fee and balances." />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select aria-label="App" allowClear showSearch optionFilterProp="label" placeholder="All apps" style={{ width: 240 }} value={appId} options={apps.options} onChange={(v) => setFilter("appId", v)} />
        <Select aria-label="Partner" allowClear showSearch optionFilterProp="label" placeholder="All partners" style={{ width: 220 }} value={partnerId} options={partners.options} onChange={(v) => setFilter("partnerId", v)} />
        <Select aria-label="Currency" allowClear placeholder="Any currency" style={{ width: 140 }} value={currency} options={CURRENCIES.map((c) => ({ value: c, label: c }))} onChange={(v) => setFilter("currency", v)} />
        <Select aria-label="Status" allowClear placeholder="Any status" style={{ width: 180 }} value={status} options={PAYMENT_STATUSES.map((s) => ({ value: s, label: s }))} onChange={(v) => setFilter("status", v)} />
      </Space>
      <ErrorAlert error={list.error} title="Could not load the payments" />
      <Table<Payment>
        size="small"
        rowKey="paymentId"
        loading={list.isLoading}
        pagination={false}
        dataSource={rows}
        scroll={{ x: "max-content" }}
        onRow={(r) => ({ onDoubleClick: () => navigate(`/money/payments/${r.paymentId}`) })}
        locale={{ emptyText: "No payments match these filters." }}
        columns={[
          { title: "Created", render: (_, r) => <Link to={`/money/payments/${r.paymentId}`}><Time value={r.createdAt} /></Link> },
          { title: "App", render: (_, r) => <Link to={appPaymentTab(r.appId)} title="The app's payments, fee and money">{apps.nameOf(r.appId)}</Link> },
          { title: "Order", render: (_, r) => <Mono>{r.orderRef}</Mono> },
          { title: "Amount", align: "right", render: (_, r) => formatMinor(r.amount, r.currency) },
          {
            title: "Fee",
            align: "right",
            render: (_, r) => (
              <span>
                {formatMinor(r.fee, r.currency)}
                {typeof r.feeBps === "number" && <Typography.Text type="secondary"> ({percentText(r.feeBps)})</Typography.Text>}
              </span>
            ),
          },
          { title: "Net", align: "right", render: (_, r) => formatMinor(r.net, r.currency) },
          { title: "Status", render: (_, r) => <StatusTag value={r.status} /> },
          { title: "Paid with", render: (_, r) => cardText(r) },
          { title: "Paid", render: (_, r) => <Time value={r.paidAt} /> },
          { title: "Payout", render: (_, r) => paymentPayoutText(r) },
        ]}
      />
      <LoadMore hasNextPage={!!list.hasNextPage} isFetchingNextPage={list.isFetchingNextPage} fetchNextPage={list.fetchNextPage} />
    </div>
  );
}

export function PaymentShowPage() {
  const { id = "" } = useParams();
  const q = useApiQuery<Payment>(["payment", id], `payments/${id}`);
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  if (q.isLoading) return <Spin />;
  if (q.error || !q.data) {
    return (
      <div>
        <ErrorAlert error={q.error} title="Could not load the payment" />
        <Link to="/money/payments">Back to the payments</Link>
      </div>
    );
  }
  const p = q.data;
  return (
    <div style={{ maxWidth: 1000 }}>
      <PageHeading
        title={
          <Space>
            <span>{formatMinor(p.amount, p.currency)}</span>
            <StatusTag value={p.status} />
          </Space>
        }
        subtitle={
          <span>
            payment <Mono>{p.paymentId}</Mono> <CopyButton text={p.paymentId} />
          </span>
        }
        extra={<Link to="/money/payments">All payments</Link>}
      />
      <Card size="small" style={{ marginBottom: 12 }}>
        <Descriptions size="small" column={{ xs: 1, sm: 1, md: 1, lg: 2, xl: 2, xxl: 3 }} bordered>
          <Descriptions.Item label="App">
            <Link to={appPaymentTab(p.appId)}>{apps.nameOf(p.appId)}</Link>
          </Descriptions.Item>
          <Descriptions.Item label="Partner">{p.partnerId ? <Link to={`/partners/${p.partnerId}?tab=money`}>{partners.nameOf(p.partnerId)}</Link> : "-"}</Descriptions.Item>
          <Descriptions.Item label="Order reference">
            <Mono>{p.orderRef}</Mono>
          </Descriptions.Item>
          <Descriptions.Item label="Description">{i18nText(p.description) || "-"}</Descriptions.Item>
          <Descriptions.Item label="Amount">{formatMinor(p.amount, p.currency)}</Descriptions.Item>
          <Descriptions.Item label="Fee">
            {formatMinor(p.fee, p.currency)}
            {typeof p.feeBps === "number" && <Typography.Text type="secondary"> ({percentText(p.feeBps)}, fixed when the payment was created)</Typography.Text>}
          </Descriptions.Item>
          <Descriptions.Item label="Net to the app">{formatMinor(p.net, p.currency)}</Descriptions.Item>
          <Descriptions.Item label="Paid with">{cardText(p)}</Descriptions.Item>
          <Descriptions.Item label="Provider">
            {p.provider ?? "Stripe"} {(p.providerRef ?? p.providerIntentId) ? <Mono>{p.providerRef ?? p.providerIntentId}</Mono> : null}
          </Descriptions.Item>
          <Descriptions.Item label="User (app's alias)">{p.userAlias ? <Mono>{p.userAlias}</Mono> : "-"}</Descriptions.Item>
          <Descriptions.Item label="Created">
            <Time value={p.createdAt} />
          </Descriptions.Item>
          <Descriptions.Item label="Paid">
            <Time value={p.paidAt} />
          </Descriptions.Item>
          <Descriptions.Item label="Available from">
            <Time value={p.availableAt} />
          </Descriptions.Item>
          <Descriptions.Item label="Payout">
            {paymentPayoutText(p)}
            {p.withdrawalId && (
              <>
                {" · "}
                <Link to={`/money/withdrawals?tab=automatic&appId=${p.appId}`}>payout</Link> <Mono>{p.withdrawalId}</Mono>
              </>
            )}
          </Descriptions.Item>
          {p.providerChargeId && (
            <Descriptions.Item label="Stripe charge">
              <Mono>{p.providerChargeId}</Mono>
            </Descriptions.Item>
          )}
          {(p.failureReason || p.failureMessage || p.failureCode) && (
            <Descriptions.Item label="Why it failed">{[p.failureMessage ?? p.failureReason, p.failureCode].filter(Boolean).join(" · ")}</Descriptions.Item>
          )}
        </Descriptions>
      </Card>
      {p.timeline && p.timeline.length > 0 && (
        <Card size="small" title="Timeline">
          <Timeline
            items={p.timeline.map((t) => ({
              children: (
                <span>
                  <StatusTag value={t.status ?? t.type} /> <Time value={t.at} />
                  {t.note ? <Typography.Text type="secondary"> · {t.note}</Typography.Text> : null}
                </span>
              ),
            }))}
          />
        </Card>
      )}
    </div>
  );
}
