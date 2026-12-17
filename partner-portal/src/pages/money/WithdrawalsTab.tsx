import { PlusOutlined } from "@ant-design/icons";
import { Alert, App, Button, Card, Form, Input, Modal, Popconfirm, Select, Space, Table } from "antd";
import { useState } from "react";
import { useMe } from "../../auth/MeContext";
import { AppName, ErrorBox, LoadMore, Money, StatusTag, useAppName } from "../../components/common";
import { fill, label, s } from "../../i18n";
import { appsWith, can, isSuspended } from "../../lib/abilities";
import { ApiError, describeError } from "../../lib/errors";
import { formatMoney, formatTime, toMinor } from "../../lib/format";
import { useApiMutation, usePagedQuery } from "../../lib/hooks";
import { amountProblem, balanceFor, minimumFor, normalizeSummary, usableAccounts, withdrawalBlocker, withdrawalPhrase } from "../../lib/money";
import { CURRENCIES, type Currency, type Withdrawal } from "../../lib/types";
import { useMoneySummary } from "./BalancesTab";
import { accountLabel, usePayoutAccounts } from "./PayoutAccountsTab";

const STATUSES = ["PAID", "PENDING", "PENDING_MANUAL", "FAILED", "REQUESTED", "APPROVED", "REJECTED", "CANCELLED"];

export function WithdrawalsTab() {
  const { me } = useMe();
  const { message } = App.useApp();
  const appName = useAppName();
  const [appId, setAppId] = useState<string | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [open, setOpen] = useState(false);
  const q = usePagedQuery<Withdrawal>(["money", "withdrawals"], "money/withdrawals", { appId, status });
  const cancel = useApiMutation<Withdrawal, string>((id) => ({ path: `money/withdrawals/${id}/cancel`, method: "POST" }), [["money"]]);
  const w = s.money.withdrawals;
  const writer = appsWith(me, "withdrawals.write").length > 0 && !isSuspended(me);

  return (
    <Card>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={w.intro} description={w.approvalNote} />
      <Space wrap style={{ marginBottom: 12, width: "100%", justifyContent: "space-between" }}>
        <Space wrap>
          <Select allowClear placeholder={s.common.allApps} style={{ minWidth: 180 }} value={appId} onChange={setAppId} options={appsWith(me, "money.read").map((id) => ({ value: id, label: appName(id) }))} aria-label={s.common.app} />
          <Select allowClear placeholder={s.common.status} style={{ minWidth: 150 }} value={status} onChange={setStatus} options={STATUSES.map((v) => ({ value: v, label: label(s.status, v) }))} aria-label={s.common.status} />
        </Space>
        {writer ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {w.newButton}
          </Button>
        ) : null}
      </Space>
      {!writer ? <Alert type="info" style={{ marginBottom: 12 }} message={w.noRole} /> : null}
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} />
      ) : (
        <>
          <Table<Withdrawal>
            rowKey="id"
            loading={q.isPending}
            dataSource={q.items}
            pagination={false}
            scroll={{ x: true }}
            columns={[
              { title: w.requestedAt, dataIndex: "requestedAt", render: formatTime },
              { title: s.money.payout.kind, render: (_, r) => (r.kind === "AUTO" ? s.money.payout.kindAuto : s.money.payout.kindManual) },
              { title: s.common.app, dataIndex: "appId", render: (v: string) => <AppName appId={v} /> },
              { title: s.common.amount, render: (_, r) => <Money minor={r.amount} currency={r.currency} strong /> },
              { title: w.account, render: (_, r) => (r.payoutAccount ? accountLabel(r.payoutAccount) : "-"), responsive: ["md"] },
              {
                title: s.common.status,
                render: (_, r) => (
                  <Space direction="vertical" size={0}>
                    <StatusTag status={r.status} />
                    {withdrawalPhrase(r) ? <span>{withdrawalPhrase(r)}</span> : null}
                    {r.rejectReason || (r.kind !== "AUTO" && r.failureReason) ? <span className="muted">{r.rejectReason ?? r.failureReason}</span> : null}
                    {r.reference && !withdrawalPhrase(r) ? (
                      <span className="muted">
                        {w.reference}: {r.reference}
                      </span>
                    ) : null}
                  </Space>
                ),
              },
              { title: w.requestedBy, render: (_, r) => (r.kind === "AUTO" ? s.money.payout.kindAuto : r.requestedBy?.name ?? "-"), responsive: ["lg"] },
              {
                title: "",
                render: (_, r) =>
                  r.status === "REQUESTED" && can(me, r.appId, "withdrawals.write") && !isSuspended(me) ? (
                    <Popconfirm
                      title={w.cancelConfirm}
                      okText={w.cancel}
                      cancelText={s.common.back}
                      onConfirm={() =>
                        cancel.mutateAsync(r.id).then(
                          () => message.success(w.cancelled),
                          (e) => message.error(describeError(e)),
                        )
                      }
                    >
                      <Button size="small" danger>
                        {w.cancel}
                      </Button>
                    </Popconfirm>
                  ) : null,
              },
            ]}
          />
          <LoadMore hasMore={Boolean(q.hasNextPage)} loading={q.isFetchingNextPage} onClick={() => q.fetchNextPage()} />
        </>
      )}
      {open ? <WithdrawalModal onClose={() => setOpen(false)} /> : null}
    </Card>
  );
}

interface FormValues {
  appId?: string;
  currency: Currency;
  amount?: string;
  payoutAccountId?: string;
  note?: string;
}

function WithdrawalModal({ onClose }: { onClose: () => void }) {
  const { me } = useMe();
  const { message } = App.useApp();
  const appName = useAppName();
  const apps = appsWith(me, "withdrawals.write");
  const [form] = Form.useForm<FormValues>();
  const summaryQ = useMoneySummary();
  const accountsQ = usePayoutAccounts();
  const summary = summaryQ.data !== undefined ? normalizeSummary(summaryQ.data) : undefined;
  const appId = Form.useWatch("appId", form);
  const currency = (Form.useWatch("currency", form) ?? "USD") as Currency;
  const available = appId ? (balanceFor(summary, appId, currency)?.available ?? 0) : 0;
  const minimum = minimumFor(summary, currency);
  const blocker = accountsQ.isPending ? null : withdrawalBlocker(me.partner.kycStatus, accountsQ.accounts, currency);
  const accounts = usableAccounts(accountsQ.accounts, currency);
  const [error, setError] = useState<string | null>(null);
  const create = useApiMutation<Withdrawal, Record<string, unknown>>((body) => ({ path: "money/withdrawals", method: "POST", body }), [["money"]]);
  const w = s.money.withdrawals;

  const submit = async (v: FormValues) => {
    setError(null);
    const amount = toMinor(v.amount ?? "", currency);
    const problem = amountProblem(amount, available, minimum, currency);
    if (problem) {
      form.setFields([{ name: "amount", errors: [problem] }]);
      return;
    }
    try {
      await create.mutateAsync({ appId: v.appId, currency, amount, payoutAccountId: v.payoutAccountId, ...(v.note?.trim() ? { note: v.note.trim() } : {}) });
      message.success(w.submitted);
      onClose();
    } catch (e) {
      if (e instanceof ApiError && e.fields.amount) form.setFields([{ name: "amount", errors: [e.fields.amount] }]);
      setError(describeError(e));
    }
  };

  return (
    <Modal
      open
      title={w.newTitle}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={s.common.send}
      okButtonProps={{ disabled: Boolean(blocker) }}
      confirmLoading={create.isPending}
      destroyOnHidden
    >
      <Form
        form={form}
        layout="vertical"
        requiredMark={false}
        onFinish={submit}
        initialValues={{ appId: apps.length === 1 ? apps[0] : undefined, currency: "USD" }}
        onValuesChange={(changed) => {
          if ("currency" in changed) form.setFieldsValue({ payoutAccountId: undefined });
        }}
      >
        <Form.Item name="appId" label={s.common.app} rules={[{ required: true, message: s.requests.validation.required }]}>
          <Select options={apps.map((id) => ({ value: id, label: appName(id) }))} aria-label={s.common.app} />
        </Form.Item>
        <Form.Item name="currency" label={s.common.currency}>
          <Select options={CURRENCIES.map((c) => ({ value: c, label: c }))} aria-label={s.common.currency} />
        </Form.Item>
        {blocker ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={blocker} /> : null}
        <Form.Item
          name="payoutAccountId"
          label={w.account}
          rules={[{ required: true, message: s.requests.validation.required }]}
        >
          <Select disabled={Boolean(blocker)} options={accounts.map((a) => ({ value: a.id, label: accountLabel(a) }))} aria-label={w.account} />
        </Form.Item>
        <Form.Item
          name="amount"
          label={s.common.amount}
          rules={[{ required: true, message: s.requests.validation.required }]}
          extra={
            appId ? (
              <span>
                {fill(w.availableLine, { amount: formatMoney(available, currency) })} · {fill(w.minimumLine, { amount: formatMoney(minimum, currency) })}
              </span>
            ) : (
              fill(w.minimumLine, { amount: formatMoney(minimum, currency) })
            )
          }
        >
          <Input inputMode="decimal" prefix={currency} disabled={Boolean(blocker)} />
        </Form.Item>
        <Form.Item name="note" label={s.common.note} extra={w.noteHint}>
          <Input.TextArea rows={2} maxLength={500} />
        </Form.Item>
      </Form>
      {error ? <Alert type="error" showIcon message={error} /> : null}
    </Modal>
  );
}
