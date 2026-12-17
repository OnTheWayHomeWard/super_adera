import { Alert, Button, Card, Checkbox, Col, Empty, Form, InputNumber, Row, Select, Space, Statistic, Switch, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { Link, useNavigate } from "react-router";
import { applyApiError, ConfirmButton, ErrorAlert, LoadMore, Mono, RoleGate, StatusTag, Time, useCan } from "../../../components/common";
import { api } from "../../../lib/client";
import { useApiQuery, useCursorList, useRefreshKeys } from "../../../lib/hooks";
import { accountText, appFeeBody, feePercentProblem, feeRows, formatMinor, paymentPayoutText, payoutText, percentText, type FeeRow } from "../../../lib/money";
import { CURRENCIES, PAYMENT_STATUSES, type AppMoney, type AppMoneyBalance, type Payment, type Withdrawal } from "../../../lib/types";
import type { TabProps } from "./types";

interface Values {
  allowedCurrencies: string[];
  allowHold: boolean;
  minAmountMinor: number | null;
  maxAmountMinor: number | null;
}

/** One mini app's payments, top to bottom: its settings, its fee, its money, its transactions and its withdrawals. */
export function PaymentTab({ detail, reload }: TabProps) {
  const appId = detail.app.id;
  const money = useApiQuery<AppMoney>(["app-money", appId], `money/apps/${appId}`);
  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <SettingsCard detail={detail} reload={reload} />
      <FeesCard appId={appId} money={money.data} loading={money.isLoading} error={money.error} />
      <MoneyCard money={money.data} loading={money.isLoading} error={money.error} />
      <TransactionsCard appId={appId} />
      <WithdrawalsCard appId={appId} />
    </Space>
  );
}

function SettingsCard({ detail, reload }: TabProps) {
  const canWrite = useCan("write");
  const [form] = Form.useForm<Values>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState(false);
  const p = detail.payment;

  const submit = async (values: Values) => {
    setBusy(true);
    setError(null);
    setSaved(false);
    try {
      await api(`apps/${detail.app.id}/payment-settings`, {
        method: "PUT",
        body: { allowedCurrencies: values.allowedCurrencies, allowHold: !!values.allowHold, minAmountMinor: values.minAmountMinor ?? null, maxAmountMinor: values.maxAmountMinor ?? null },
      });
      await reload();
      setSaved(true);
    } catch (e) {
      setError(e);
      applyApiError(form, e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card title="Payment settings" size="small" data-testid="payment-settings-card">
      <Typography.Paragraph type="secondary">
        Which currencies this app may take and the amount limits of one payment. Amounts are in minor units (cents / santim): 1000 = 10.00.
      </Typography.Paragraph>
      {!p && <Alert type="warning" showIcon style={{ marginBottom: 12 }} message="No payment settings saved yet: the app cannot take payments until a currency is allowed." />}
      <ErrorAlert error={error} />
      <Form
        form={form}
        layout="vertical"
        disabled={!canWrite}
        onFinish={submit}
        style={{ maxWidth: 640 }}
        initialValues={{ allowedCurrencies: p?.allowedCurrencies ?? [], allowHold: p?.allowHold ?? false, minAmountMinor: p?.minAmountMinor ?? null, maxAmountMinor: p?.maxAmountMinor ?? null }}
      >
        <Form.Item label="Allowed currencies" name="allowedCurrencies">
          <Checkbox.Group options={["ETB", "USD"]} />
        </Form.Item>
        <Form.Item label="Allow holds (reserve now, charge later)" name="allowHold" valuePropName="checked">
          <Switch />
        </Form.Item>
        <Space size="large" align="start" wrap>
          <Form.Item label="Minimum amount (minor units)" name="minAmountMinor" extra="Empty = no minimum.">
            <InputNumber min={0} precision={0} style={{ width: 200 }} />
          </Form.Item>
          <Form.Item label="Maximum amount (minor units)" name="maxAmountMinor" extra="Empty = no maximum.">
            <InputNumber min={0} precision={0} style={{ width: 200 }} />
          </Form.Item>
        </Space>
        <RoleGate ability="write">
          <Space>
            <Button type="primary" htmlType="submit" loading={busy}>
              Save payment settings
            </Button>
            {saved && <Typography.Text type="success">Saved</Typography.Text>}
          </Space>
        </RoleGate>
      </Form>
    </Card>
  );
}

function FeeInput({ appId, row }: { appId: string; row: FeeRow }) {
  const refresh = useRefreshKeys();
  const [value, setValue] = useState<number | null>(row.ownBps !== null ? row.ownBps / 100 : null);
  const [problem, setProblem] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const save = async () => {
    const p = feePercentProblem(value);
    setProblem(p);
    setError(null);
    if (p || value === null) return;
    setBusy(true);
    try {
      await api(`money/apps/${appId}/fees`, { method: "PUT", body: appFeeBody(row.currency, row.method, value) });
      await refresh(["app-money", appId], ["app-fees"]);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <div>
      <Space.Compact>
        <InputNumber
          aria-label={`${row.currency} ${row.methodLabel} fee for this app`}
          step={0.25}
          precision={2}
          addonAfter="%"
          placeholder={row.generalBps !== null ? String(row.generalBps / 100) : undefined}
          value={value}
          onChange={(v) => {
            setValue(v);
            setProblem(null);
          }}
          onPressEnter={save}
          style={{ width: 140 }}
        />
        <Button onClick={save} loading={busy} disabled={value === null || (row.ownBps !== null && Math.round(value * 100) === row.ownBps)}>
          Save
        </Button>
      </Space.Compact>
      {problem && <div><Typography.Text type="danger">{problem}</Typography.Text></div>}
      <ErrorAlert error={error} title="Could not save the fee" />
    </div>
  );
}

function FeesCard({ appId, money, loading, error }: { appId: string; money: AppMoney | undefined; loading: boolean; error: unknown }) {
  const canWrite = useCan("write");
  const refresh = useRefreshKeys();
  const rows = feeRows(money?.fees);
  const clear = async (r: FeeRow) => {
    await api(`money/apps/${appId}/fees/${r.currency}/${r.method}`, { method: "DELETE" });
    await refresh(["app-money", appId], ["app-fees"]);
  };
  return (
    <Card title="Fees for this app" size="small" data-testid="app-fees-card">
      <Typography.Paragraph type="secondary">
        Adera's fee on each payment. By default the app pays the <Link to="/money/settings">general fee</Link> (the same for all mini apps); set a fee here to give this app its own. A new fee applies to
        payments created from now on: a payment keeps the fee it was created with.
      </Typography.Paragraph>
      <ErrorAlert error={error} title="Could not load this app's fees" />
      <Table<FeeRow>
        size="small"
        rowKey="key"
        loading={loading}
        pagination={false}
        dataSource={money ? rows : []}
        scroll={{ x: "max-content" }}
        columns={[
          { title: "Currency", dataIndex: "currency" },
          { title: "Method", dataIndex: "methodLabel" },
          { title: "General fee", render: (_, r) => percentText(r.generalBps) },
          {
            title: "This app's fee",
            render: (_, r) =>
              canWrite ? (
                <FeeInput key={`${r.key}-${r.ownBps}`} appId={appId} row={r} />
              ) : r.ownBps !== null ? (
                percentText(r.ownBps)
              ) : (
                <Typography.Text type="secondary">none</Typography.Text>
              ),
          },
          {
            title: "Used for new payments",
            render: (_, r) => (
              <Space>
                <Typography.Text strong>{percentText(r.effectiveBps)}</Typography.Text>
                {r.ownBps !== null ? <Tag color="orange">Own fee</Tag> : <Tag>General</Tag>}
              </Space>
            ),
          },
          {
            title: "",
            render: (_, r) =>
              r.ownBps !== null ? (
                <RoleGate ability="write">
                  <ConfirmButton
                    label="Use general"
                    title={`Use the general fee for ${r.currency} ${r.methodLabel.toLowerCase()}?`}
                    okText="Use general"
                    description={`New ${r.currency} payments of this app will pay ${percentText(r.generalBps)} instead of ${percentText(r.ownBps)}.`}
                    onConfirm={() => clear(r)}
                  />
                </RoleGate>
              ) : null,
          },
        ]}
      />
      {!canWrite && <Typography.Text type="secondary">Your role can view the fees but not change them.</Typography.Text>}
    </Card>
  );
}

const BALANCE_LINES: { key: keyof Omit<AppMoneyBalance, "currency" | "nextReleaseAt">; label: string; help: string }[] = [
  { key: "available", label: "Available", help: "The partner can ask to withdraw it" },
  { key: "pending", label: "Pending", help: "Still in the holding period" },
  { key: "reserved", label: "In withdrawal", help: "Asked for, not paid yet" },
  { key: "paidOut", label: "Paid out", help: "Sent to the partner" },
];
const LIFETIME_LINES: { key: "lifetimeGross" | "lifetimeFees" | "lifetimeNet"; label: string; help: string }[] = [
  { key: "lifetimeGross", label: "Gross (all time)", help: "Everything users paid this app" },
  { key: "lifetimeFees", label: "Fees (all time)", help: "Adera's fees on it" },
  { key: "lifetimeNet", label: "Net (all time)", help: "Gross minus fees: the partner's money" },
];

function MoneyCard({ money, loading, error }: { money: AppMoney | undefined; loading: boolean; error: unknown }) {
  return (
    <Card title="Money" size="small" loading={loading} data-testid="app-money-card">
      <ErrorAlert error={error} title="Could not load this app's money" />
      <Typography.Paragraph type="secondary">
        Payouts are automatic: each payment's net goes to the partner as soon as it succeeds (USD to their Stripe account, ETB to their bank). Money stays here as a balance only while
        the partner has no approved payout account, automatic payouts are switched off for the currency, or a payout failed.
      </Typography.Paragraph>
      {money && (
        <>
          <Row gutter={[12, 12]} style={{ marginBottom: 12 }}>
            <Col xs={8} md={4}>
              <Statistic title="Payments" value={money.counts.payments} valueStyle={{ fontSize: 18 }} />
            </Col>
            <Col xs={8} md={4}>
              <Statistic title="Succeeded" value={money.counts.succeeded} valueStyle={{ fontSize: 18 }} />
            </Col>
            <Col xs={8} md={4}>
              <Statistic title="Failed or expired" value={money.counts.failed} valueStyle={{ fontSize: 18 }} />
            </Col>
          </Row>
          {money.balances.length === 0 ? (
            <Empty description="No money yet: no payment of this app has succeeded." />
          ) : (
            <Row gutter={[12, 12]}>
              {money.balances.map((b) => (
                <Col key={b.currency} xs={24} xl={12}>
                  <Card size="small" type="inner" title={b.currency} data-testid={`app-balance-${b.currency}`}>
                    <Row gutter={[12, 12]}>
                      {BALANCE_LINES.map((l) => (
                        <Col key={l.key} xs={12} sm={6}>
                          <Statistic title={<span title={l.help}>{l.label}</span>} value={formatMinor(b[l.key])} suffix={<span style={{ fontSize: 12 }}>{b.currency}</span>} valueStyle={{ fontSize: 16 }} />
                        </Col>
                      ))}
                      {LIFETIME_LINES.map((l) => (
                        <Col key={l.key} xs={12} sm={8}>
                          <Statistic title={<span title={l.help}>{l.label}</span>} value={formatMinor(b[l.key])} suffix={<span style={{ fontSize: 12 }}>{b.currency}</span>} valueStyle={{ fontSize: 14 }} />
                        </Col>
                      ))}
                    </Row>
                    {b.nextReleaseAt && (
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        Next pending money becomes available <Time value={b.nextReleaseAt} />
                      </Typography.Text>
                    )}
                  </Card>
                </Col>
              ))}
            </Row>
          )}
        </>
      )}
    </Card>
  );
}

function cardText(p: Pick<Payment, "method" | "cardBrand" | "cardLast4">): string {
  if (p.cardLast4) return `${p.cardBrand ?? "card"} •••• ${p.cardLast4}`;
  return p.method ?? "-";
}

function TransactionsCard({ appId }: { appId: string }) {
  const navigate = useNavigate();
  const [status, setStatus] = useState<string | undefined>();
  const [currency, setCurrency] = useState<string | undefined>();
  const list = useCursorList<Payment>(["payments", "list"], "payments", { appId, status, currency, limit: 20 });
  return (
    <Card
      title="Transactions"
      size="small"
      data-testid="app-transactions-card"
      extra={<Link to={`/money/payments?appId=${appId}`}>Open in Payments</Link>}
    >
      <Space wrap style={{ marginBottom: 12 }}>
        <Select aria-label="Status" allowClear placeholder="Any status" style={{ width: 180 }} value={status} options={PAYMENT_STATUSES.map((s) => ({ value: s, label: s }))} onChange={setStatus} />
        <Select aria-label="Currency" allowClear placeholder="Any currency" style={{ width: 140 }} value={currency} options={CURRENCIES.map((c) => ({ value: c, label: c }))} onChange={setCurrency} />
      </Space>
      <ErrorAlert error={list.error} title="Could not load the payments" />
      <Table<Payment>
        size="small"
        rowKey="paymentId"
        loading={list.isLoading}
        pagination={false}
        dataSource={list.rows}
        scroll={{ x: "max-content" }}
        onRow={(r) => ({ onClick: () => navigate(`/money/payments/${r.paymentId}`), style: { cursor: "pointer" } })}
        locale={{ emptyText: "No payments match these filters." }}
        columns={[
          { title: "Date", render: (_, r) => <Link to={`/money/payments/${r.paymentId}`} onClick={(e) => e.stopPropagation()}><Time value={r.createdAt} /></Link> },
          { title: "Order", render: (_, r) => <Mono>{r.orderRef}</Mono> },
          { title: "User (alias)", render: (_, r) => (r.userAlias ? <Mono>{r.userAlias}</Mono> : "-") },
          { title: "Paid with", render: (_, r) => cardText(r) },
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
          { title: "Payout", render: (_, r) => <span style={{ whiteSpace: "normal" }}>{paymentPayoutText(r)}</span> },
        ]}
      />
      <LoadMore hasNextPage={!!list.hasNextPage} isFetchingNextPage={list.isFetchingNextPage} fetchNextPage={list.fetchNextPage} />
    </Card>
  );
}

function WithdrawalsCard({ appId }: { appId: string }) {
  const list = useCursorList<Withdrawal>(["withdrawals", "list"], "withdrawals", { appId, limit: 20 });
  return (
    <Card
      title="Payouts"
      size="small"
      data-testid="app-withdrawals-card"
      extra={<Link to={`/money/withdrawals?tab=all&appId=${appId}`}>Open the payouts queue</Link>}
    >
      <ErrorAlert error={list.error} title="Could not load the payouts" />
      <Table<Withdrawal>
        size="small"
        rowKey="id"
        loading={list.isLoading}
        pagination={false}
        dataSource={list.rows}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: "Nothing paid out for this app yet." }}
        columns={[
          { title: "Created", render: (_, w) => <Time value={w.requestedAt} /> },
          { title: "Kind", render: (_, w) => (w.kind === "AUTO" ? "Automatic" : "Request") },
          { title: "Amount", align: "right", render: (_, w) => <Typography.Text strong>{formatMinor(w.amount, w.currency)}</Typography.Text> },
          { title: "To", render: (_, w) => accountText(w.payoutAccount) },
          { title: "Status", render: (_, w) => <StatusTag value={w.status} /> },
          { title: "Where it stands", render: (_, w) => <span style={{ whiteSpace: "normal", display: "inline-block", maxWidth: 320 }}>{payoutText(w)}</span> },
          { title: "Decided", render: (_, w) => <Time value={w.decidedAt} /> },
          { title: "Paid", render: (_, w) => <Time value={w.paidAt} /> },
        ]}
      />
      <LoadMore hasNextPage={!!list.hasNextPage} isFetchingNextPage={list.isFetchingNextPage} fetchNextPage={list.fetchNextPage} />
    </Card>
  );
}
