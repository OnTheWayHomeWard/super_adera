import { BankOutlined, DeleteOutlined, LinkOutlined, StarOutlined } from "@ant-design/icons";
import { useQueryClient } from "@tanstack/react-query";
import { Alert, App, Button, Card, Form, Input, Modal, Popconfirm, Select, Space, Table, Tag } from "antd";
import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import { useMe } from "../../auth/MeContext";
import { ErrorBox, StatusTag } from "../../components/common";
import { fill, label, s } from "../../i18n";
import { isOwner, isSuspended } from "../../lib/abilities";
import { accountNumberMatches, cleanAccountNumber } from "../../lib/banks";
import { api } from "../../lib/client";
import { ApiError, describeError } from "../../lib/errors";
import { formatTime, i18nText } from "../../lib/format";
import { useApiMutation, useApiQuery } from "../../lib/hooks";
import { isUsable } from "../../lib/money";
import type { Bank, PayoutAccount } from "../../lib/types";

export function listOf<T>(raw: unknown): T[] {
  if (Array.isArray(raw)) return raw as T[];
  const items = (raw as { items?: unknown } | null)?.items;
  return Array.isArray(items) ? (items as T[]) : [];
}

export function usePayoutAccounts() {
  const q = useApiQuery<unknown>(["money", "payout-accounts"], "money/payout-accounts");
  return { ...q, accounts: listOf<PayoutAccount>(q.data) };
}

export function accountLabel(a: PayoutAccount): string {
  if (a.kind === "STRIPE") return `Stripe${a.accountMasked ? ` ${a.accountMasked}` : ""}`;
  return [i18nText(a.bank?.name ?? ""), a.accountMasked].filter(Boolean).join(" ");
}

/** Starts (or continues) Stripe Connect onboarding for USD and leaves for Stripe. */
async function goToStripe(): Promise<void> {
  const r = await api<{ onboardingUrl?: string }>("money/payout-accounts/stripe", { method: "POST", body: { currency: "USD" } });
  if (!r?.onboardingUrl) throw new ApiError(502, "stripe_unavailable");
  window.location.assign(r.onboardingUrl);
}

export function PayoutAccountsTab() {
  const { me } = useMe();
  const { message } = App.useApp();
  const client = useQueryClient();
  const [params, setParams] = useSearchParams();
  const q = usePayoutAccounts();
  const owner = isOwner(me) && !isSuspended(me);
  const [bankOpen, setBankOpen] = useState(false);
  const [stripeBusy, setStripeBusy] = useState(false);
  const [notice, setNotice] = useState<{ type: "success" | "warning"; text: string } | null>(null);
  const handledReturn = useRef(false);
  const a = s.money.accounts;

  const setDefault = useApiMutation<PayoutAccount, string>((id) => ({ path: `money/payout-accounts/${id}`, method: "PATCH", body: { isDefault: true } }), [["money", "payout-accounts"]]);
  const remove = useApiMutation<unknown, string>((id) => ({ path: `money/payout-accounts/${id}`, method: "DELETE" }), [["money", "payout-accounts"]]);

  // back from Stripe: ask payment-service to re-read the connected account, then show the new state
  useEffect(() => {
    const stripe = params.get("stripe");
    const id = params.get("id");
    if (!stripe || handledReturn.current) return;
    handledReturn.current = true;
    const done = () => {
      setParams({}, { replace: true });
      return client.invalidateQueries({ queryKey: ["p", "money", "payout-accounts"] });
    };
    if (stripe === "refresh") {
      setNotice({ type: "warning", text: a.stripeRefresh });
      void done();
      return;
    }
    setNotice({ type: "success", text: a.stripeBack });
    if (id) {
      api(`money/payout-accounts/${encodeURIComponent(id)}/refresh`).catch(() => undefined).finally(done);
    } else {
      void done();
    }
  }, [params, setParams, client, a.stripeBack, a.stripeRefresh]);

  const stripe = async () => {
    setStripeBusy(true);
    try {
      message.loading(a.stripeRedirect);
      await goToStripe();
    } catch (e) {
      message.destroy();
      message.error(describeError(e));
      setStripeBusy(false);
    }
  };

  const hasUsd = q.accounts.some((x) => x.kind === "STRIPE" && x.status !== "DISABLED" && x.status !== "REJECTED");

  return (
    <Card>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={a.intro} />
      {notice ? <Alert type={notice.type} showIcon closable style={{ marginBottom: 12 }} message={notice.text} onClose={() => setNotice(null)} /> : null}
      {owner ? (
        <Space wrap style={{ marginBottom: 12 }}>
          <Button type="primary" icon={<BankOutlined />} onClick={() => setBankOpen(true)}>
            {a.addBank}
          </Button>
          {!hasUsd && (
            <Button icon={<LinkOutlined />} loading={stripeBusy} onClick={stripe}>
              {a.connectStripe}
            </Button>
          )}
        </Space>
      ) : (
        <Alert type="info" style={{ marginBottom: 12 }} message={a.ownerOnly} />
      )}
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} />
      ) : (
        <Table<PayoutAccount>
          rowKey="id"
          loading={q.isPending}
          dataSource={q.accounts}
          pagination={false}
          scroll={{ x: true }}
          columns={[
            { title: s.common.currency, dataIndex: "currency" },
            { title: a.kind, dataIndex: "kind", render: (v: string) => label(a.kinds, v) },
            {
              title: a.accountNumber,
              render: (_, r) => (
                <Space>
                  {accountLabel(r)}
                  {r.isDefault ? <Tag color="blue">{a.isDefault}</Tag> : null}
                </Space>
              ),
            },
            { title: a.accountHolder, dataIndex: "accountHolder", render: (v: string | null) => v || "-", responsive: ["md"] },
            {
              title: s.common.status,
              render: (_, r) => (
                <Space direction="vertical" size={0}>
                  <StatusTag status={r.status} />
                  {r.kind === "STRIPE" && r.status !== "REJECTED" && r.status !== "DISABLED" ? (
                    <span className="muted">{r.stripe?.transfersActive || r.stripe?.transfersStatus === "active" ? a.transfersActive : a.transfersPending}</span>
                  ) : null}
                  {r.rejectReason || r.statusNote ? <span className="muted">{r.rejectReason ?? r.statusNote}</span> : null}
                </Space>
              ),
            },
            {
              title: a.usableFrom,
              render: (_, r) => (r.status !== "APPROVED" ? "-" : isUsable(r) ? a.usableNow : formatTime(r.usableFrom)),
            },
            {
              title: "",
              render: (_, r) =>
                owner ? (
                  <Space wrap>
                    {r.kind === "STRIPE" && r.status === "NEEDS_STRIPE_ONBOARDING" ? (
                      <Button size="small" type="primary" loading={stripeBusy} onClick={stripe}>
                        {a.continueStripe}
                      </Button>
                    ) : null}
                    {!r.isDefault && r.status === "APPROVED" ? (
                      <Button size="small" icon={<StarOutlined />} onClick={() => setDefault.mutateAsync(r.id).catch((e) => message.error(describeError(e)))}>
                        {a.setDefault}
                      </Button>
                    ) : null}
                    <Popconfirm
                      title={a.removeConfirm}
                      okText={s.common.remove}
                      cancelText={s.common.cancel}
                      onConfirm={() =>
                        remove.mutateAsync(r.id).then(
                          () => message.success(a.removed),
                          (e) => message.error(describeError(e)),
                        )
                      }
                    >
                      <Button size="small" danger icon={<DeleteOutlined />} aria-label={s.common.remove} />
                    </Popconfirm>
                  </Space>
                ) : null,
            },
          ]}
        />
      )}
      {bankOpen ? <BankAccountModal onClose={() => setBankOpen(false)} /> : null}
    </Card>
  );
}

function BankAccountModal({ onClose }: { onClose: () => void }) {
  const { me } = useMe();
  const { message } = App.useApp();
  const [form] = Form.useForm<{ bankId: string; accountNumber: string; accountHolder: string }>();
  const banksQ = useApiQuery<unknown>(["money", "banks"], "money/banks");
  const banks = listOf<Bank>(banksQ.data);
  const bankId = Form.useWatch("bankId", form);
  const bank = banks.find((b) => b.id === bankId);
  const add = useApiMutation<PayoutAccount, { bankId: string; accountNumber: string; accountHolder: string }>(
    (body) => ({ path: "money/payout-accounts/bank", method: "POST", body: { currency: "ETB", ...body } }),
    [["money", "payout-accounts"]],
  );
  const [error, setError] = useState<string | null>(null);
  const a = s.money.accounts;

  const submit = async (v: { bankId: string; accountNumber: string; accountHolder: string }) => {
    setError(null);
    try {
      await add.mutateAsync({ bankId: v.bankId, accountNumber: cleanAccountNumber(v.accountNumber), accountHolder: v.accountHolder.trim() });
      message.success(a.added);
      onClose();
    } catch (e) {
      if (e instanceof ApiError && Object.keys(e.fields).length) {
        form.setFields(Object.entries(e.fields).filter(([k]) => ["bankId", "accountNumber", "accountHolder"].includes(k)).map(([name, msg]) => ({ name: name as "bankId", errors: [msg] })));
      }
      setError(describeError(e));
    }
  };

  return (
    <Modal open title={a.addBank} onCancel={onClose} onOk={() => form.submit()} okText={s.common.save} confirmLoading={add.isPending} destroyOnHidden>
      {banksQ.isError ? <ErrorBox error={banksQ.error} compact /> : null}
      {!banksQ.isPending && !banksQ.isError && banks.length === 0 ? <Alert type="warning" message={a.noBanks} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" onFinish={submit} requiredMark={false} initialValues={{ accountHolder: me.partner.company.legalName ?? "" }}>
        <Form.Item name="bankId" label={a.bank} rules={[{ required: true, message: s.requests.validation.required }]}>
          <Select
            loading={banksQ.isPending}
            showSearch
            optionFilterProp="label"
            options={banks.map((b) => ({ value: b.id, label: i18nText(b.name) || b.code }))}
            aria-label={a.bank}
          />
        </Form.Item>
        <Form.Item
          name="accountNumber"
          label={a.accountNumber}
          extra={bank?.accountNumberHint ? fill(a.patternHint, { hint: bank.accountNumberHint }) : undefined}
          dependencies={["bankId"]}
          rules={[
            { required: true, message: s.requests.validation.required },
            {
              validator: (_, value: string) =>
                !value || accountNumberMatches(bank?.accountNumberPattern, cleanAccountNumber(value)) ? Promise.resolve() : Promise.reject(new Error(a.patternMismatch)),
            },
          ]}
        >
          <Input inputMode="numeric" autoComplete="off" />
        </Form.Item>
        <Form.Item name="accountHolder" label={a.accountHolder} extra={a.accountHolderHint} rules={[{ required: true, whitespace: true, message: s.requests.validation.required }]}>
          <Input maxLength={120} />
        </Form.Item>
      </Form>
      {error ? <Alert type="error" showIcon message={error} /> : null}
    </Modal>
  );
}
