import { Alert, Button, Card, Col, Form, InputNumber, Row, Space, Spin, Switch, Table, Tag, Typography } from "antd";
import { Link } from "react-router";
import { useState } from "react";
import { applyApiError, ConfirmButton, ErrorAlert, PageHeading, RoleGate, Time, useCan } from "../../components/common";
import { api } from "../../lib/client";
import { useApiQuery } from "../../lib/hooks";
import { useAppLookup } from "../../lib/lookups";
import { appFeesByApp, appPaymentTab, formToSettings, METHODS, settingsToForm, type PaymentSettingsForm } from "../../lib/money";
import { CURRENCIES, type AppFeeOverride, type PaymentSettings } from "../../lib/types";

/** The apps that do not pay the general fee, each linked to its Payment tab (where the fee is changed). */
function AppsWithOwnFee() {
  const q = useApiQuery<{ items: AppFeeOverride[] }>(["app-fees"], "money/app-fees");
  const apps = useAppLookup();
  const rows = appFeesByApp(q.data?.items);
  return (
    <Card size="small" title="Apps with their own fee" style={{ marginBottom: 12 }} data-testid="apps-own-fee-card">
      <ErrorAlert error={q.error} title="Could not load the apps' own fees" />
      <Table
        size="small"
        rowKey="appId"
        loading={q.isLoading}
        pagination={false}
        dataSource={rows}
        locale={{ emptyText: "None: every app pays the general fee." }}
        columns={[
          { title: "App", render: (_, r) => <Link to={appPaymentTab(r.appId)}>{apps.nameOf(r.appId)}</Link> },
          { title: "Own fee", dataIndex: "fees" },
          { title: "Changed", render: (_, r) => <Time value={r.updatedAt} /> },
        ]}
      />
    </Card>
  );
}

/** Platform-wide payment settings (one app's currencies and limits stay on the app's Payment tab). */
export function PaymentSettingsPage() {
  const canWrite = useCan("write");
  const q = useApiQuery<PaymentSettings>(["payment-settings"], "payment-settings");
  const [form] = Form.useForm<PaymentSettingsForm>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState(false);

  if (q.isLoading) return <Spin />;
  if (q.error || !q.data) return <ErrorAlert error={q.error} title="Could not load the payment settings" />;
  const s = q.data;

  const put = async (body: Omit<PaymentSettings, "updatedAt" | "updatedBy">) => {
    await api("payment-settings", { method: "PUT", body });
    await q.refetch();
  };
  const submit = async (values: PaymentSettingsForm) => {
    setBusy(true);
    setError(null);
    setSaved(false);
    try {
      await put(formToSettings(values, s, false));
      setSaved(true);
    } catch (e) {
      setError(e);
      applyApiError(form, e);
    } finally {
      setBusy(false);
    }
  };
  const setKill = (killAll: boolean) => put({ ...formToSettings(settingsToForm(s), s, false), paymentsKillAll: killAll });

  return (
    <div style={{ maxWidth: 900 }}>
      <PageHeading title="Payment settings" subtitle="For every app. Each app's currencies, amount limits and (if it has one) its own fee are on the app's Payment tab." />
      <Alert
        type={s.paymentsKillAll ? "error" : "success"}
        showIcon
        style={{ marginBottom: 16 }}
        message={
          s.paymentsKillAll ? (
            <span>
              <Tag color="red">ALL STOPPED</Tag> Every new payment is refused, for every app.
            </span>
          ) : (
            "Payments run normally."
          )
        }
        description={
          s.updatedAt ? (
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              Settings changed <Time value={s.updatedAt} />
              {s.updatedBy ? ` by ${s.updatedBy}` : ""}
            </Typography.Text>
          ) : undefined
        }
        action={
          <div style={{ alignSelf: "center" }}>
            <RoleGate ability="payments.killall" fallback={<Typography.Text type="secondary">Only a super admin can stop all payments.</Typography.Text>}>
              {s.paymentsKillAll ? (
                <ConfirmButton label="Restart payments" size="middle" type="primary" title="Restart payments for every app?" okText="Restart payments" description="Apps can create payments again (each still needs Stripe on and its own settings)." onConfirm={() => setKill(false)} />
              ) : (
                <ConfirmButton
                  label="Stop all payments"
                  size="middle"
                  danger
                  title="Stop every payment?"
                  okText="Stop all payments"
                  description={<Alert type="error" showIcon message="Every app's new payments are refused at once, and users cannot pay anything still open. Payments already paid and withdrawals are not touched. Use it for an incident." />}
                  onConfirm={() => setKill(true)}
                />
              )}
            </RoleGate>
          </div>
        }
      />
      <ErrorAlert error={error} title="Could not save" />
      <Form form={form} layout="vertical" disabled={!canWrite} onFinish={submit} initialValues={settingsToForm(s)}>
        <Card size="small" title="Card payments (Stripe)" style={{ marginBottom: 12 }}>
          <Form.Item name="stripeEnabled" valuePropName="checked" extra="Off: card payments are refused for every app. Stripe runs in test mode for now." style={{ marginBottom: 0 }}>
            <Switch checkedChildren="Stripe on" unCheckedChildren="Stripe off" />
          </Form.Item>
        </Card>
        <Card size="small" title="Automatic payouts" style={{ marginBottom: 12 }} data-testid="auto-payout-card">
          <Typography.Paragraph type="secondary">
            On: when a payment succeeds, Adera keeps its fee and pays the rest to the partner at once: <b>USD</b> as a Stripe transfer to the partner's Stripe account, <b>ETB</b> through the
            local payout provider (none connected yet: each ETB payout waits in Money &gt; Payouts for you to pay by hand). A partner without an approved payout account keeps the money in
            the app's balance until one is approved, then it is paid out automatically. Off: the money stays in the app's balance and partners withdraw it by request (with the holding
            period below). Turning it back on pays out what has piled up.
          </Typography.Paragraph>
          <Row gutter={12}>
            {CURRENCIES.map((c) => (
              <Col key={c} xs={24} sm={12}>
                <Form.Item label={c} name={["autoPayout", c]} valuePropName="checked" style={{ marginBottom: 0 }}>
                  <Switch checkedChildren="automatic" unCheckedChildren="off" aria-label={`Automatic payouts ${c}`} />
                </Form.Item>
              </Col>
            ))}
          </Row>
        </Card>
        <Card size="small" title="Holding period (manual withdrawals only)" style={{ marginBottom: 12 }}>
          <Form.Item
            label="Days a payment stays pending before it can be withdrawn by request"
            name="holdDays"
            extra="Only for money partners withdraw by request (automatic payouts have no holding period). Gives time for refunds and card disputes. Changing it affects payments from now on."
            rules={[{ required: true, message: "Enter the number of days" }]}
          >
            <InputNumber min={0} max={90} precision={0} addonAfter="days" style={{ width: 180 }} />
          </Form.Item>
        </Card>
        <Card size="small" title="General fee (all mini apps)" style={{ marginBottom: 12 }} data-testid="general-fee-card">
          <Typography.Paragraph type="secondary">
            Adera's fee: a percentage of each payment, per currency and payment method, for every mini app that has no fee of its own. An app can have its own fee: set it on the app's{" "}
            <b>Payment</b> tab. A payment keeps the fee it was created with, so a change applies to new payments only.
          </Typography.Paragraph>
          <Row gutter={12}>
            {CURRENCIES.map((c) =>
              METHODS.map((m) => (
                <Col key={`${c}-${m.key}`} xs={24} sm={12}>
                  <Form.Item label={`${c} · ${m.label}`} name={["fee", c, m.key]} rules={[{ required: true, message: "Enter the fee" }]}>
                    <InputNumber min={0} max={50} step={0.1} precision={2} addonAfter="%" style={{ width: 180 }} />
                  </Form.Item>
                </Col>
              )),
            )}
          </Row>
        </Card>
        <AppsWithOwnFee />
        <Card size="small" title="Minimum withdrawal (by request)" style={{ marginBottom: 12 }}>
          <Row gutter={12}>
            {CURRENCIES.map((c) => (
              <Col key={c} xs={24} sm={12}>
                <Form.Item label={c} name={["minWithdrawal", c]} rules={[{ required: true, message: "Enter the minimum" }]}>
                  <InputNumber min={0.01} precision={2} addonAfter={c} style={{ width: 220 }} />
                </Form.Item>
              </Col>
            ))}
          </Row>
        </Card>
        <RoleGate ability="write" fallback={<Typography.Text type="secondary">Your role can view these settings but not change them.</Typography.Text>}>
          <Space>
            <Button type="primary" htmlType="submit" loading={busy}>
              Save payment settings
            </Button>
            {saved && <Typography.Text type="success">Saved</Typography.Text>}
          </Space>
        </RoleGate>
      </Form>
    </div>
  );
}
