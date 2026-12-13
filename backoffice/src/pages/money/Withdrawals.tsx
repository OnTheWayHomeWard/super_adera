import { Alert, Button, Input, Modal, Select, Space, Table, Tabs, Typography } from "antd";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { ConfirmButton, ErrorAlert, LoadMore, Mono, PageHeading, RoleGate, StatusTag, Time } from "../../components/common";
import { api } from "../../lib/client";
import { i18nText } from "../../lib/format";
import { useCursorList } from "../../lib/hooks";
import { useAppLookup, usePartnerLookup } from "../../lib/lookups";
import { approveText, formatMinor, paysThroughStripe, WITHDRAWAL_TABS } from "../../lib/money";
import { CURRENCIES, type PayoutAccount, type Withdrawal } from "../../lib/types";

const REJECT = { label: "Reason (the partner reads this)", minLength: 3, required: true, maxLength: 500 };
const NOTE = { label: "Note (optional)", minLength: 3, required: false, maxLength: 500 };

export function accountText(a: PayoutAccount | null | undefined): string {
  if (!a) return "-";
  if (a.kind === "STRIPE") return `Stripe${a.accountMasked ? ` ${a.accountMasked}` : ""}`;
  const bank = a.bank ? (typeof a.bank.name === "string" ? a.bank.name : i18nText(a.bank.name)) : "bank";
  return `${bank} ${a.accountMasked ?? ""}${a.accountHolder ? ` (${a.accountHolder})` : ""}`.trim();
}

export function WithdrawalsPage() {
  const [params, setParams] = useSearchParams();
  const tabKey = params.get("tab") ?? "pending";
  const tab = WITHDRAWAL_TABS.find((t) => t.key === tabKey) ?? WITHDRAWAL_TABS[0];
  const currency = params.get("currency") ?? undefined;
  const partnerId = params.get("partnerId") ?? undefined;
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  const list = useCursorList<Withdrawal>(["withdrawals", "list"], "withdrawals", { status: tab.status, currency, partnerId });
  const setFilter = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };
  const act = async (w: Withdrawal, action: "approve" | "reject" | "mark-paid", body: Record<string, unknown>) => {
    await api(`withdrawals/${w.id}/${action}`, { method: "POST", body });
    await list.refetch();
  };

  return (
    <div>
      <PageHeading title="Withdrawals" subtitle="Money partners asked to be paid out. Every withdrawal needs an admin's approval." />
      <Typography.Paragraph type="secondary" style={{ maxWidth: 900 }}>
        <b>USD</b> goes to the partner's Stripe account: approving pays it through Stripe at once. <b>ETB</b> goes to a bank account: approve it, send the money by bank transfer yourself,
        then press <b>Mark paid</b> with the bank's reference. Rejecting puts the money back in the app's available balance.
      </Typography.Paragraph>
      <Tabs activeKey={tab.key} onChange={(k) => setFilter("tab", k)} items={WITHDRAWAL_TABS.map((t) => ({ key: t.key, label: t.label }))} />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select aria-label="Currency" allowClear placeholder="Any currency" style={{ width: 140 }} value={currency} options={CURRENCIES.map((c) => ({ value: c, label: c }))} onChange={(v) => setFilter("currency", v)} />
        <Select aria-label="Partner" allowClear showSearch optionFilterProp="label" placeholder="All partners" style={{ width: 240 }} value={partnerId} options={partners.options} onChange={(v) => setFilter("partnerId", v)} />
      </Space>
      <ErrorAlert error={list.error} title="Could not load the withdrawals" />
      <Table<Withdrawal>
        size="small"
        rowKey="id"
        loading={list.isLoading}
        pagination={false}
        dataSource={list.rows}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: tab.key === "pending" ? "No withdrawals waiting. Nothing needs you." : "No withdrawals here." }}
        columns={[
          { title: "Asked", render: (_, w) => <Time value={w.requestedAt} /> },
          { title: "Amount", align: "right", render: (_, w) => <Typography.Text strong>{formatMinor(w.amount, w.currency)}</Typography.Text> },
          { title: "Partner", render: (_, w) => <Link to={`/partners/${w.partnerId}?tab=money`}>{partners.nameOf(w.partnerId, w.partnerName)}</Link> },
          { title: "App", render: (_, w) => <Link to={`/apps/${w.appId}`}>{apps.nameOf(w.appId)}</Link> },
          { title: "To", render: (_, w) => accountText(w.payoutAccount) },
          { title: "Status", render: (_, w) => <StatusTag value={w.status} /> },
          {
            title: "Notes",
            render: (_, w) => (
              <div style={{ maxWidth: 260, whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
                {w.requestedBy?.name && <div>By {w.requestedBy.name}</div>}
                {w.note && <div>Partner: {w.note}</div>}
                {w.rejectReason && <div>Rejected: {w.rejectReason}</div>}
                {w.decisionNote && <div>Staff: {w.decisionNote}</div>}
                {w.failureReason && <div>Failed: {w.failureReason}</div>}
                {w.transferId && (
                  <div>
                    Stripe transfer <Mono>{w.transferId}</Mono>
                  </div>
                )}
                {w.reference && (
                  <div>
                    Reference <Mono>{w.reference}</Mono>
                  </div>
                )}
              </div>
            ),
          },
          { title: "Decided", render: (_, w) => <Time value={w.decidedAt} /> },
          { title: "Paid", render: (_, w) => <Time value={w.paidAt} /> },
          {
            title: "",
            render: (_, w) => (
              <RoleGate ability="write">
                <Space size={4} wrap>
                  {w.status === "REQUESTED" && (
                    <>
                      <ConfirmButton
                        label={paysThroughStripe(w) ? "Approve and pay" : "Approve"}
                        type="primary"
                        title={`Approve ${formatMinor(w.amount, w.currency)} for ${partners.nameOf(w.partnerId, w.partnerName)}?`}
                        okText={paysThroughStripe(w) ? "Approve and pay through Stripe" : "Approve"}
                        description={<Alert type={paysThroughStripe(w) ? "warning" : "info"} showIcon message={approveText(w)} />}
                        reason={NOTE}
                        onConfirm={(note) => act(w, "approve", { note: note || null })}
                      />
                      <ConfirmButton label="Reject" danger title="Reject this withdrawal?" description="The money goes back to the app's available balance." reason={REJECT} onConfirm={(reason) => act(w, "reject", { reason })} />
                    </>
                  )}
                  {w.status === "APPROVED" && !paysThroughStripe(w) && <MarkPaidButton withdrawal={w} onDone={(reference, note) => act(w, "mark-paid", { reference, note: note || null })} />}
                </Space>
              </RoleGate>
            ),
          },
        ]}
      />
      <LoadMore hasNextPage={!!list.hasNextPage} isFetchingNextPage={list.isFetchingNextPage} fetchNextPage={list.fetchNextPage} />
    </div>
  );
}

function MarkPaidButton({ withdrawal: w, onDone }: { withdrawal: Withdrawal; onDone: (reference: string, note: string) => Promise<unknown> }) {
  const [open, setOpen] = useState(false);
  const [reference, setReference] = useState("");
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const close = () => {
    setOpen(false);
    setReference("");
    setNote("");
    setError(null);
  };
  const run = async () => {
    setBusy(true);
    setError(null);
    try {
      await onDone(reference.trim(), note.trim());
      close();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <>
      <Button size="small" type="primary" onClick={() => setOpen(true)}>
        Mark paid
      </Button>
      <Modal
        open={open}
        title={`Mark ${formatMinor(w.amount, w.currency)} as paid?`}
        onCancel={close}
        onOk={run}
        okText="Mark paid"
        okButtonProps={{ loading: busy, disabled: reference.trim().length < 3 }}
        maskClosable={false}
        destroyOnHidden
      >
        <Typography.Paragraph>
          Only after the bank transfer to <b>{accountText(w.payoutAccount)}</b> went through. The partner sees the reference.
        </Typography.Paragraph>
        <div style={{ marginBottom: 4 }}>Bank reference (required)</div>
        <Input aria-label="Bank reference" value={reference} maxLength={100} onChange={(e) => setReference(e.target.value)} placeholder="For example FT2634812345" />
        <div style={{ margin: "12px 0 4px" }}>Note (optional)</div>
        <Input.TextArea aria-label="Note" rows={2} value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} />
        <div style={{ marginTop: 8 }}>
          <ErrorAlert error={error} />
        </div>
      </Modal>
    </>
  );
}
