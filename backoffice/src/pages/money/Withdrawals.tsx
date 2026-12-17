import { Alert, Button, Input, Modal, Select, Space, Table, Tabs, Typography } from "antd";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { ConfirmButton, ErrorAlert, LoadMore, Mono, PageHeading, RoleGate, StatusTag, Time } from "../../components/common";
import { api } from "../../lib/client";
import { useCursorList } from "../../lib/hooks";
import { useAppLookup, usePartnerLookup } from "../../lib/lookups";
import { accountText, appPaymentTab, approveText, formatMinor, payoutText, paysThroughStripe, WITHDRAWAL_TABS } from "../../lib/money";
import { CURRENCIES, type Withdrawal } from "../../lib/types";

const REJECT = { label: "Reason (the partner reads this)", minLength: 3, required: true, maxLength: 500 };
const NOTE = { label: "Note (optional)", minLength: 3, required: false, maxLength: 500 };

export function WithdrawalsPage() {
  const [params, setParams] = useSearchParams();
  const tabKey = params.get("tab") ?? "to-pay";
  const tab = WITHDRAWAL_TABS.find((t) => t.key === tabKey) ?? WITHDRAWAL_TABS[0];
  const currency = params.get("currency") ?? undefined;
  const partnerId = params.get("partnerId") ?? undefined;
  const appId = params.get("appId") ?? undefined;
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  const list = useCursorList<Withdrawal>(["withdrawals", "list"], "withdrawals", { status: tab.status, kind: tab.kind, currency, partnerId, appId });
  const setFilter = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };
  const act = async (w: Withdrawal, action: "approve" | "reject" | "mark-paid" | "retry", body: Record<string, unknown>) => {
    await api(`withdrawals/${w.id}/${action}`, { method: "POST", body });
    await list.refetch();
  };

  return (
    <div>
      <PageHeading title="Payouts" subtitle="Money going to partners. Payouts are automatic: each payment's net is paid out as soon as the payment succeeds." />
      <Typography.Paragraph type="secondary" style={{ maxWidth: 900 }}>
        <b>Automatic, USD</b>: transferred to the partner's Stripe account at once (the Stripe transfer id is shown); Stripe then pays their bank. If Stripe refuses, the payout is{" "}
        <b>Failed</b> with Stripe's message, the money stays in the app's balance and it is tried again automatically; <b>Retry</b> sends it now. <b>Automatic, ETB</b>: no local payout
        provider is connected yet, so each one waits in <b>To pay by hand</b>: send the bank transfer yourself, then press <b>Mark paid</b> with the bank's reference (or reject it: the
        money goes back to the app's balance). <b>Requests</b> are manual withdrawals partners can still ask for (the fallback): approve or reject them.
      </Typography.Paragraph>
      <Tabs activeKey={tab.key} onChange={(k) => setFilter("tab", k)} items={WITHDRAWAL_TABS.map((t) => ({ key: t.key, label: t.label }))} />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select aria-label="Currency" allowClear placeholder="Any currency" style={{ width: 140 }} value={currency} options={CURRENCIES.map((c) => ({ value: c, label: c }))} onChange={(v) => setFilter("currency", v)} />
        <Select aria-label="Partner" allowClear showSearch optionFilterProp="label" placeholder="All partners" style={{ width: 240 }} value={partnerId} options={partners.options} onChange={(v) => setFilter("partnerId", v)} />
        <Select aria-label="App" allowClear showSearch optionFilterProp="label" placeholder="All apps" style={{ width: 240 }} value={appId} options={apps.options} onChange={(v) => setFilter("appId", v)} />
      </Space>
      <ErrorAlert error={list.error} title="Could not load the withdrawals" />
      <Table<Withdrawal>
        size="small"
        rowKey="id"
        loading={list.isLoading}
        pagination={false}
        dataSource={list.rows}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: ["to-pay", "failed", "pending"].includes(tab.key) ? "Nothing waiting. Nothing needs you." : "No payouts here." }}
        columns={[
          { title: "Created", render: (_, w) => <Time value={w.requestedAt} /> },
          {
            title: "Kind",
            render: (_, w) =>
              w.kind === "AUTO" ? (
                <span title={w.paymentId ? `Payment ${w.paymentId}` : undefined}>
                  Automatic{w.paymentId && <> · <Link to={`/money/payments/${w.paymentId}`}>payment</Link></>}
                </span>
              ) : (
                "Request"
              ),
          },
          { title: "Amount", align: "right", render: (_, w) => <Typography.Text strong>{formatMinor(w.amount, w.currency)}</Typography.Text> },
          { title: "Partner", render: (_, w) => <Link to={`/partners/${w.partnerId}?tab=money`}>{partners.nameOf(w.partnerId, w.partnerName)}</Link> },
          { title: "App", render: (_, w) => <Link to={appPaymentTab(w.appId)}>{apps.nameOf(w.appId)}</Link> },
          { title: "To", render: (_, w) => accountText(w.payoutAccount) },
          { title: "Status", render: (_, w) => <StatusTag value={w.status} /> },
          {
            title: "Notes",
            render: (_, w) => (
              <div style={{ maxWidth: 320, whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
                {w.kind === "AUTO" && <div data-testid="payout-text">{payoutText(w)}</div>}
                {w.kind !== "AUTO" && w.requestedBy?.name && <div>By {w.requestedBy.name}</div>}
                {w.note && <div>Partner: {w.note}</div>}
                {w.rejectReason && <div>Rejected: {w.rejectReason}</div>}
                {w.decisionNote && <div>Staff: {w.decisionNote}</div>}
                {w.kind !== "AUTO" && w.failureReason && <div>Failed: {w.failureReason}</div>}
                {w.transferId && (
                  <div>
                    Stripe transfer <Mono>{w.transferId}</Mono>
                  </div>
                )}
                {w.reference && (
                  <div>
                    {w.provider === "stripe" || w.reference.startsWith("tr_") ? "Stripe transfer" : "Reference"} <Mono>{w.reference}</Mono>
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
                  {((w.status === "APPROVED" && !paysThroughStripe(w)) || w.status === "PENDING_MANUAL") && (
                    <MarkPaidButton withdrawal={w} onDone={(reference, note) => act(w, "mark-paid", { reference, note: note || null })} />
                  )}
                  {w.status === "PENDING_MANUAL" && (
                    <ConfirmButton label="Reject" danger title="Reject this payout?" description="Could not pay it: the money goes back to the app's available balance (the partner can withdraw it)." reason={REJECT} onConfirm={(reason) => act(w, "reject", { reason })} />
                  )}
                  {w.kind === "AUTO" && w.status === "FAILED" && (
                    <ConfirmButton label="Retry" type="primary" title={`Send ${formatMinor(w.amount, w.currency)} again now?`} okText="Retry now" description="Tries the payout again at once (Stripe transfer or the local provider)." onConfirm={() => act(w, "retry", {})} />
                  )}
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
